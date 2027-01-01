package controllima.server

import controllima.providers.host.HostProvider
import controllima.shared.DetachedDisk
import controllima.shared.DiskEvidence
import controllima.shared.DiskFile
import controllima.shared.DiskLayout
import controllima.shared.DiskRole
import controllima.shared.StatsSample
import controllima.shared.Vm
import controllima.shared.VmDisk
import controllima.shared.VmStatus
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/**
 * Which disk files belong to which VM (docs/plan/disk-cleanup.md, DL-01 and DL-02). It only reads files
 * and `stat`s them: it runs no `limactl` or `colima` command, so a stopped VM stays stopped.
 *
 * A data disk belongs to a VM only when the VM's own config lists it or when it holds that VM's lock.
 * Names prove nothing: Colima calls its data disk like the instance, but so can anybody else.
 */
class DiskInventory(
    private val host: HostProvider,
    private val latestSample: (target: String) -> StatsSample?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** [allocatedBytes] counts every file once, also one that several VMs share; null when a size is unknown. */
    class Result(val vms: List<VmDisk>, val detached: List<DetachedDisk>, val allocatedBytes: Long?)

    private class Instance(val name: String, val dir: File, val config: LimaDataDisks.Result)

    /** A disk below `_disks`. [lock] is the instance folder Lima noted while the disk is in use. */
    private class DataDisk(val name: String, val file: File, val lock: File?)

    private class LimaHome(val dir: File, val instances: List<Instance>, val disks: List<DataDisk>) {
        fun usersOf(disk: String) = instances.filter { i -> i.config.names?.contains(disk) == true }
    }

    private class Measured(val file: DiskFile, val key: Any)

    /** [limaHomes] are searched for detached disks in addition to the homes [vms] live in. */
    fun read(vms: List<Vm>, limaHomes: List<String>): Result {
        val dirs = vms.associateWith { vm -> vm.dir?.let { real(File(it)) } }
        // From the path as given: an instance folder may itself be a link to another place.
        val homeOf = vms.associateWith { vm -> vm.dir?.let { File(it).parentFile }?.let(::real) }
        val homes = (limaHomes.map { real(File(it)) } + homeOf.values.filterNotNull()).distinct().map(::readHome)
        val seen = HashMap<Any, Long?>()
        val owners = HashMap<Any, MutableSet<Vm>>()
        fun count(measured: Measured) { seen.putIfAbsent(measured.key, measured.file.allocatedBytes) }

        val read = vms.map { vm ->
            val dir = dirs[vm]
            val home = homes.firstOrNull { it.dir == homeOf[vm] }
            val files = mutableListOf<Measured>()
            val problems = mutableListOf<String>()
            val layout = if (dir == null || home == null || !dir.isDirectory) {
                problems += "The VM's folder was not found, so its disks are unknown"
                DiskLayout.UNKNOWN
            } else {
                files += rootFiles(dir)
                dataDisks(home, dir, files, problems)
            }
            files.forEach { count(it); owners.getOrPut(it.key) { mutableSetOf() } += vm }
            Triple(vm, files, problems to layout)
        }
        val vmDisks = read.map { (vm, files, state) ->
            val (problems, layout) = state
            val shared = files.map { m ->
                m.file.copy(sharedWith = owners.getValue(m.key).filter { it !== vm && dirs[it] != dirs[vm] }.map { it.name }.sorted())
            }
            val sample = latestSample(vm.ref.targetId)
            VmDisk(
                target = vm.ref.targetId,
                name = vm.name,
                source = vm.source,
                layout = layout,
                files = shared,
                allocatedBytes = shared.takeIf { it.isNotEmpty() }?.let { sum(it.map(DiskFile::allocatedBytes)) },
                apparentBytes = shared.takeIf { it.isNotEmpty() }?.let { sum(it.map(DiskFile::apparentBytes)) },
                runtime = vm.runtime,
                limaVersion = dirs[vm]?.let { smallText(File(it, "lima-version")) }?.trim()?.takeIf { it.isNotEmpty() },
                problems = problems,
                guestUsedBytes = sample?.diskUsedBytes,
                guestTotalBytes = sample?.diskTotalBytes,
                guestSampledAtMillis = sample?.takeIf { it.diskUsedBytes != null }?.epochMillis,
                guestStale = sample != null && (vm.status != VmStatus.RUNNING || clock() - sample.epochMillis > STALE_AFTER_MILLIS),
            )
        }
        val listed = dirs.values.filterNotNull().toSet()
        val detached = homes.flatMap { home ->
            home.disks.filter { d -> home.usersOf(d.name).none { it.dir in listed } && d.lock !in listed }.map { d ->
                val measured = measure(d.file, DiskRole.DATA, d.name)
                count(measured)
                DetachedDisk(home.dir.path, measured.file, whyUnsure(home, d))
            }
        }
        return Result(vmDisks, detached, sum(seen.values.toList()))
    }

    private fun readHome(dir: File): LimaHome {
        val children = dir.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith("_") && !it.name.startsWith(".") }
        // Lima merges both of these into every VM of the home when it loads the VM's config.
        val common = listOf("override.yaml", "default.yaml").map { File(dir, "_config/$it") }.filter { it.exists() }.map(::readConfig)
        val instances = children.map { child ->
            Instance(child.name, real(child), LimaDataDisks.merge(listOf(readConfig(File(child, "lima.yaml"))) + common))
        }
        val disks = File(dir, "_disks").listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }.map { d ->
            val lock = d.toPath().resolve("in_use_by")
            val holder = if (Files.isSymbolicLink(lock)) runCatching { real(d.toPath().resolve(Files.readSymbolicLink(lock)).toFile()) }.getOrNull() else null
            DataDisk(d.name, File(d, "datadisk"), holder)
        }
        return LimaHome(dir, instances, disks)
    }

    private fun readConfig(file: File): LimaDataDisks.Result {
        val text = smallText(file) ?: return LimaDataDisks.Result(null, "${file.name} could not be read, so the disk layout is unknown")
        return LimaDataDisks.parse(text, file.name)
    }

    /** Adds the data disks of the VM in [dir] to [files] and says what the config shows about the layout. */
    private fun dataDisks(home: LimaHome, dir: File, files: MutableList<Measured>, problems: MutableList<String>): DiskLayout {
        val config = home.instances.firstOrNull { it.dir == dir }?.config
            ?: LimaDataDisks.Result(null, "The VM's config was not found, so the disk layout is unknown")
        config.problem?.let { problems += it }
        val locked = home.disks.filter { it.lock == dir }.map { it.name }
        val configured = config.names.orEmpty()
        for (name in (configured + locked).distinct()) {
            val evidence = listOfNotNull(DiskEvidence.CONFIG.takeIf { name in configured }, DiskEvidence.LOCK.takeIf { name in locked })
            val disk = home.disks.firstOrNull { it.name == name }
            val measured = measure(disk?.file ?: File(home.dir, "_disks/$name/datadisk"), DiskRole.DATA, name)
            files += Measured(measured.file.copy(evidence = evidence), measured.key)
            if (disk == null || !disk.file.exists()) problems += "Data disk $name is configured but its file is missing"
            if (config.names != null && name !in configured) problems += "Data disk $name is locked by this VM but its config does not list it"
            home.usersOf(name).filter { it.dir != dir }.forEach { problems += "Data disk $name is also listed by ${it.name}" }
            disk?.lock?.takeIf { it != dir }?.let { problems += "Data disk $name is in use by ${it.name}" }
        }
        return when {
            config.names == null || !config.names.containsAll(locked) -> DiskLayout.UNKNOWN
            configured.isEmpty() -> DiskLayout.SINGLE_DISK
            else -> DiskLayout.SEPARATE_DATA
        }
    }

    private fun rootFiles(dir: File): List<Measured> =
        ROOT_FILES.mapNotNull { (name, role) -> File(dir, name).takeIf { it.isFile }?.let { measure(it, role, name) } }
            // A VM migrated by a newer Lima has the new name as a link to the old file.
            .distinctBy { it.key }

    /** Null when nothing claims the disk, so it is detached for sure. */
    private fun whyUnsure(home: LimaHome, disk: DataDisk): String? {
        val users = home.usersOf(disk.name)
        val unreadable = home.instances.filter { it.config.names == null }
        return when {
            users.isNotEmpty() -> "Listed by ${users.joinToString { it.name }}, which is not in the VM list"
            disk.lock != null && disk.lock.isDirectory -> "In use by ${disk.lock.name}, which is not in the VM list"
            disk.lock != null -> "Locked by ${disk.lock.name}, which no longer exists"
            unreadable.isNotEmpty() -> "May belong to ${unreadable.joinToString { it.name }}, whose config could not be read"
            else -> null
        }
    }

    private fun measure(file: File, role: DiskRole, name: String): Measured {
        // `stat` on a link would measure the link itself.
        val target = real(file)
        val size = if (target.isFile) host.fileSize(target.path) else null
        val key = runCatching { Files.readAttributes(target.toPath(), BasicFileAttributes::class.java).fileKey() }.getOrNull() ?: target.path
        return Measured(DiskFile(role, name, file.path, size?.allocatedBytes, size?.apparentBytes, capacity(target)), key)
    }

    private fun real(file: File): File = runCatching { file.toPath().toRealPath().toFile() }.getOrElse { file.absoluteFile.normalize() }

    private fun smallText(file: File): String? =
        runCatching { file.takeIf { it.isFile && it.length() <= MAX_TEXT }?.readText() }.getOrNull()

    private fun sum(sizes: List<Long?>): Long? = if (sizes.any { it == null }) null else sizes.sumOf { it ?: 0 }

    companion object {
        private const val MAX_TEXT = 1L shl 20
        private const val STALE_AFTER_MILLIS = 5 * 60_000L

        /** Lima 1.x and 2.0 use `basedisk` and `diffdisk`; newer versions use `disk`, `iso` and `image`. */
        private val ROOT_FILES = listOf(
            "basedisk" to DiskRole.BASE,
            "diffdisk" to DiskRole.ROOT,
            "disk" to DiskRole.ROOT,
            "iso" to DiskRole.BASE,
            "image" to DiskRole.BASE,
            "image.ipsw" to DiskRole.BASE,
        )

        /** The size the guest sees, from the file's header; null when the format is one this does not read. */
        fun capacity(file: File): Long? = runCatching {
            RandomAccessFile(file, "r").use { f ->
                val magic = ByteArray(4)
                if (f.read(magic) < magic.size) return f.length()
                when (String(magic, Charsets.ISO_8859_1)) {
                    "QFI\u00fb" -> { f.seek(24); f.readLong().takeIf { it >= 0 } }
                    // ASIF, VMDK and VHDX: sparse formats whose length is not the capacity.
                    "shdw", "KDMV", "vhdx" -> null
                    else -> f.length()
                }
            }
        }.getOrNull()
    }
}

/**
 * Reads the names under `additionalDisks` from a `lima.yaml`. No YAML library is approved for this project,
 * and the rest of the file (provision scripts, templates) is free text, so this looks at that one top-level
 * key only. Whatever it does not fully understand gives no names and a reason, never a guess.
 */
object LimaDataDisks {
    /** [names] is null when the config does not say for sure; then [problem] says why. */
    class Result(val names: List<String>?, val problem: String? = null)

    fun merge(parts: List<Result>): Result =
        parts.firstOrNull { it.names == null } ?: Result(parts.flatMap { it.names.orEmpty() }.distinct())

    fun parse(text: String, file: String = "lima.yaml"): Result {
        val lines = text.lines()
        fun unknown() = Result(null, "additionalDisks in $file has a form ControlLima cannot read, so the disk layout is unknown")
        val first = lines.firstOrNull { it.isNotBlank() && !it.startsWith("#") && it.trimEnd() != "---" }
        // An empty file or one top-level flow mapping is not something this can look a key up in.
        if (first == null || !TOP_KEY.containsMatchIn(first)) return Result(null, "$file could not be read, so the disk layout is unknown")
        val keys = lines.indices.filter { KEY.containsMatchIn(lines[it]) }
        if (keys.isEmpty()) return Result(emptyList())
        val at = keys.singleOrNull() ?: return unknown()
        val rest = lines[at].substringAfter(':').withoutComment()
        val names = when {
            rest in EMPTY -> emptyList()
            rest.isEmpty() -> block(lines.drop(at + 1))
            rest.startsWith("[") && rest.endsWith("]") && rest.none { it in "{}\"'" } -> rest.substring(1, rest.length - 1).split(',').map { scalar(it.trim()) }
            else -> null
        }
        if (names == null || names.any { it == null || !NAME.matches(it) }) return unknown()
        return Result(names.filterNotNull())
    }

    /** The items of a block sequence; an item is a name or a mapping with a `name` key. */
    private fun block(lines: List<String>): List<String?>? {
        val body = lines.filter { it.isNotBlank() && !it.trimStart().startsWith("#") }
            .takeWhile { it.startsWith(" ") || it.startsWith("- ") || it.trimEnd() == "-" }
        if (body.isEmpty()) return emptyList()
        if (body.any { '\t' in it.takeWhile(Char::isWhitespace) }) return null
        val indent = body.first().indent()
        val items = mutableListOf<MutableList<String>>()
        for (line in body) {
            when {
                line.indent() == indent && (line.trim() == "-" || line.trimStart().startsWith("- ")) ->
                    // The dash becomes a space, so the first key lines up with the others.
                    items += mutableListOf(line.replaceFirst('-', ' '))
                line.indent() > indent && items.isNotEmpty() -> items.last() += line
                else -> return null
            }
        }
        return items.map(::item)
    }

    private fun item(raw: List<String>): String? {
        val lines = raw.filter { it.withoutComment().isNotEmpty() }
        val first = lines.firstOrNull() ?: return null
        if (!ITEM_KEY.containsMatchIn(first)) return if (lines.size == 1) scalar(first.withoutComment()) else null
        val names = lines.filter { it.indent() == first.indent() && ITEM_NAME.containsMatchIn(it) }
        return names.singleOrNull()?.let { scalar(it.substringAfter(':').withoutComment()) }
    }

    private fun scalar(text: String): String? {
        val quote = text.firstOrNull()?.takeIf { it == '"' || it == '\'' } ?: return text.takeIf { it.isNotEmpty() && it !in EMPTY }
        return text.takeIf { it.length > 2 && it.last() == quote }?.let { it.substring(1, it.length - 1) }
    }

    private fun String.indent() = indexOfFirst { it != ' ' }

    private fun String.withoutComment() = replace(COMMENT, "").trim()

    private val EMPTY = setOf("[]", "null", "~")
    private val COMMENT = Regex("(^|\\s)#.*$")
    private val TOP_KEY = Regex("^[A-Za-z\"'][^:]*:(\\s|$)")
    private val KEY = Regex("^(additionalDisks|\"additionalDisks\"|'additionalDisks')\\s*:(\\s|$)")
    private val ITEM_KEY = Regex("^\\s*[A-Za-z\"'][A-Za-z\"']*\\s*:(\\s|$)")
    private val ITEM_NAME = Regex("^\\s*(name|\"name\"|'name')\\s*:(\\s|$)")

    /** Lima's own rule for identifiers. It also keeps a name from leaving the `_disks` folder. */
    private val NAME = Regex("[A-Za-z0-9]+(?:[._-][A-Za-z0-9]+)*")
}
