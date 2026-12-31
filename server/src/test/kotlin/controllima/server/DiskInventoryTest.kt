package controllima.server

import controllima.providers.host.LocalHostProvider
import controllima.providers.process.CommandResult
import controllima.providers.process.ScriptedRunner
import controllima.server.http.Request
import controllima.server.http.Response
import controllima.shared.ApiJson
import controllima.shared.ApiRoutes
import controllima.shared.DiskEvidence
import controllima.shared.DiskLayout
import controllima.shared.DiskReport
import controllima.shared.DiskRole
import controllima.shared.Session
import controllima.shared.StatsSample
import controllima.shared.Vm
import controllima.shared.VmSource
import controllima.shared.VmStatus
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The inventory fixtures of docs/plan/disk-cleanup.md (DL-04): folders built here, never a real VM. */
class DiskInventoryTest {
    private val root = Files.createTempDirectory("cl-disks").toRealPath().toFile()
    private val lima = root.resolve("lima").apply { mkdirs() }
    private val samples = mutableMapOf<String, StatsSample>()

    /** Every file uses 8 blocks (4 KiB) on the host, whatever its length; other rules come first. */
    private val sizes = mutableListOf<Pair<String, CommandResult>>()
    private val now = 1_000_000_000L

    @AfterTest
    fun cleanup() {
        root.deleteRecursively()
    }

    private fun read(vararg vms: Vm, homes: List<File> = listOf(lima)): DiskInventory.Result {
        val runner = ScriptedRunner(sizes, fallback = ScriptedRunner.ok("8\n"))
        val result = DiskInventory(LocalHostProvider(runner, "Linux"), samples::get, { now }).read(vms.toList(), homes.map { it.path })
        assertTrue(runner.calls.all { it.first() == "stat" }, "the inventory starts nothing: ${runner.calls}")
        return result
    }

    private fun sparse(file: File, length: Long): File {
        file.parentFile.mkdirs()
        RandomAccessFile(file, "rw").use { it.setLength(length) }
        return file
    }

    private fun instance(name: String, yaml: String?, home: File = lima, files: Map<String, Long> = mapOf("basedisk" to 1_000_000, "diffdisk" to 20_000_000)): File {
        val dir = home.resolve(name).apply { mkdirs() }
        yaml?.let { dir.resolve("lima.yaml").writeText(it) }
        files.forEach { (file, length) -> sparse(dir.resolve(file), length) }
        return dir
    }

    private fun dataDisk(name: String, home: File = lima, length: Long = 60_000_000): File =
        sparse(home.resolve("_disks/$name/datadisk"), length)

    private fun lock(disk: String, instance: File, home: File = lima) {
        Files.createSymbolicLink(home.resolve("_disks/$disk/in_use_by").toPath(), instance.toPath())
    }

    private fun colima(name: String, dir: File, status: VmStatus = VmStatus.RUNNING, runtime: String? = "docker") =
        Vm(name, VmSource.COLIMA, status, dir = dir.path, runtime = runtime)

    @Test
    fun `a legacy single disk profile has no separate data`() {
        val dir = instance("colima", "vmType: vz\ndisk: 60GiB\nmounts: []\n")
        dir.resolve("lima-version").writeText("1.0.7\n")
        val disk = read(colima("default", dir)).vms.single()
        assertEquals(DiskLayout.SINGLE_DISK, disk.layout)
        assertEquals(listOf(DiskRole.BASE to "basedisk", DiskRole.ROOT to "diffdisk"), disk.files.map { it.role to it.name })
        assertEquals(8192, disk.allocatedBytes)
        assertEquals(21_000_000, disk.apparentBytes)
        assertEquals("1.0.7", disk.limaVersion)
        assertEquals(emptyList(), disk.problems)
    }

    @Test
    fun `a fresh profile has its own data disk whatever the runtime`() {
        for (runtime in listOf("docker", "containerd", "incus")) {
            val home = root.resolve("fresh-$runtime")
            val dir = instance("colima", "additionalDisks:\n    - name: colima\n      format: false\n      fsType: ext4\nvmType: vz\n", home)
            dataDisk("colima", home)
            lock("colima", dir, home)
            val result = read(colima("default", dir, runtime = runtime), homes = listOf(home))
            val disk = result.vms.single()
            assertEquals(DiskLayout.SEPARATE_DATA, disk.layout, runtime)
            val data = disk.files.last()
            assertEquals(DiskRole.DATA, data.role)
            assertEquals(home.resolve("_disks/colima/datadisk").path, data.path)
            assertEquals(listOf(DiskEvidence.CONFIG, DiskEvidence.LOCK), data.evidence)
            assertEquals(runtime, disk.runtime)
            assertEquals(3 * 4096L, disk.allocatedBytes)
            assertEquals(emptyList(), disk.problems)
            assertEquals(emptyList(), result.detached)
        }
    }

    @Test
    fun `an upgraded legacy profile keeps its real layout`() {
        // The VM was made before Colima 0.9 and started since then by newer tools: still one disk.
        val dir = instance("colima", "minimumLimaVersion: 1.1.0\ndisk: 60GiB\n", files = mapOf("basedisk" to 1_000_000, "diffdisk" to 20_000_000))
        dir.resolve("lima-version").writeText("0.23.2")
        // A disk with the very name Colima would use proves nothing on its own.
        dataDisk("colima")
        val result = read(colima("default", dir))
        assertEquals(DiskLayout.SINGLE_DISK, result.vms.single().layout)
        assertTrue(result.vms.single().files.none { it.role == DiskRole.DATA })
        assertEquals("colima", result.detached.single().disk.name)
        assertNull(result.detached.single().note)
    }

    @Test
    fun `an unreadable config gives an unknown layout`() {
        val broken = mapOf(
            "missing" to null,
            "empty" to "",
            "flow" to "{vmType: vz, additionalDisks: [data]}\n",
            "alias" to "additionalDisks: *disks\n",
            "nameless" to "additionalDisks:\n- format: true\n",
            "escaping" to "additionalDisks:\n- name: ../../secret\n",
            "twice" to "additionalDisks: []\nadditionalDisks:\n- data\n",
        )
        for ((name, yaml) in broken) {
            val disk = read(colima(name, instance("colima-$name", yaml), runtime = null)).vms.single()
            assertEquals(DiskLayout.UNKNOWN, disk.layout, name)
            assertEquals(1, disk.problems.size, name)
            assertEquals(listOf(DiskRole.BASE, DiskRole.ROOT), disk.files.map { it.role }, "the files that are there still show")
        }
        val gone = read(colima("gone", root.resolve("nowhere/colima-gone"))).vms.single()
        assertEquals(DiskLayout.UNKNOWN, gone.layout)
        assertNull(gone.allocatedBytes, "unknown, not zero")
    }

    @Test
    fun `the config reader knows the ways to write additional disks`() {
        fun names(yaml: String) = LimaDataDisks.parse(yaml).names
        assertEquals(emptyList(), names("vmType: vz\n"))
        assertEquals(emptyList(), names("# comment\nadditionalDisks: null # none\ncpus: 4\n"))
        assertEquals(emptyList(), names("cpus: 4\nadditionalDisks:\n# - name: example\nmemory: 4GiB\n"))
        assertEquals(listOf("a", "b"), names("additionalDisks: [a, b]\nx: 1\n"))
        assertEquals(listOf("a", "b.c"), names("additionalDisks:\n- \"a\"\n- 'b.c' # second\ncpus: 4\n"))
        assertEquals(listOf("a", "b"), names("additionalDisks:\n  - format: true\n    name: a\n    fsArgs:\n    - name: no\n  -\n    name: \"b\"\ncpus: 4\n"))
        assertNull(names("additionalDisks:\n- {name: a}\n"))
        // Text inside a script is not configuration.
        assertEquals(emptyList(), names("provision:\n- script: |\n    additionalDisks:\n    - name: fake\n"))
    }

    @Test
    fun `disks from the shared override file belong to every vm of the home`() {
        lima.resolve("_config").mkdirs()
        lima.resolve("_config/override.yaml").writeText("additionalDisks:\n- name: common\n")
        dataDisk("common")
        val dir = instance("dev", "additionalDisks:\n- name: own\n")
        dataDisk("own")
        val disk = read(Vm("dev", VmSource.LIMA, VmStatus.STOPPED, dir = dir.path)).vms.single()
        assertEquals(listOf("own", "common"), disk.files.filter { it.role == DiskRole.DATA }.map { it.name })
    }

    @Test
    fun `a stopped vm shows host sizes and marks guest numbers as old`() {
        val dir = instance("dev", "additionalDisks:\n- data\n")
        dataDisk("data")
        val stopped = Vm("dev", VmSource.LIMA, VmStatus.STOPPED, dir = dir.path)
        val never = read(stopped).vms.single()
        assertEquals(3 * 4096L, never.allocatedBytes)
        assertNull(never.guestUsedBytes)
        assertFalse(never.guestStale)
        // Lima takes the lock away on stop, so the config alone must link the disk.
        assertEquals(listOf(DiskEvidence.CONFIG), never.files.last().evidence)

        samples[stopped.ref.targetId] = StatsSample(stopped.ref.targetId, now - 1000, diskUsedBytes = 5, diskTotalBytes = 10)
        assertTrue(read(stopped).vms.single().guestStale)
        val running = stopped.copy(status = VmStatus.RUNNING)
        assertFalse(read(running).vms.single().guestStale)
        samples[stopped.ref.targetId] = StatsSample(stopped.ref.targetId, now - 3_600_000, diskUsedBytes = 5, diskTotalBytes = 10)
        assertTrue(read(running).vms.single().guestStale)
        assertEquals(now - 3_600_000, read(running).vms.single().guestSampledAtMillis)
    }

    @Test
    fun `detached disks are listed apart and say when that is not certain`() {
        dataDisk("orphan")
        dataDisk("gone-owner")
        lock("gone-owner", lima.resolve("deleted-vm"))
        dataDisk("hidden")
        instance("not-listed", "additionalDisks:\n- hidden\n")
        val dir = instance("dev", "cpus: 2\n")
        val vm = Vm("dev", VmSource.LIMA, VmStatus.RUNNING, dir = dir.path)

        val result = read(vm)
        assertEquals(listOf("gone-owner", "hidden", "orphan"), result.detached.map { it.disk.name })
        val notes = result.detached.associate { it.disk.name to it.note }
        assertNull(notes["orphan"])
        assertTrue("deleted-vm" in notes["gone-owner"]!! && "no longer exists" in notes["gone-owner"]!!)
        assertTrue("not-listed" in notes["hidden"]!!)
        assertEquals(lima.path, result.detached.first().limaHome)
        assertEquals(5 * 4096L, result.allocatedBytes, "detached disks count towards the total")
        assertEquals(DiskLayout.SINGLE_DISK, result.vms.single().layout)

        dir.resolve("lima.yaml").delete()
        assertTrue("dev" in read(vm).detached.first { it.disk.name == "orphan" }.note!!, "an unreadable config may be the owner")
    }

    @Test
    fun `profiles and homes do not take each other's disks`() {
        val other = root.resolve("custom home/_lima").apply { mkdirs() }
        val a = instance("colima", "additionalDisks:\n- name: colima\n")
        val b = instance("colima-work", "additionalDisks:\n- name: colima-work\n")
        val c = instance("colima", "cpus: 2\n", other)
        dataDisk("colima")
        dataDisk("colima-work")
        dataDisk("colima", other)
        val result = read(colima("default", a), colima("work", b), Vm("colima", VmSource.LIMA, VmStatus.STOPPED, home = other.path, dir = c.path))
        assertEquals(listOf(listOf("colima"), listOf("colima-work"), emptyList()), result.vms.map { vm -> vm.files.filter { it.role == DiskRole.DATA }.map { it.name } })
        assertTrue(result.vms.all { it.problems.isEmpty() })
        assertEquals(listOf(other.path), result.detached.map { it.limaHome })
        assertTrue(result.vms[0].files.last().path.startsWith(lima.path))
    }

    @Test
    fun `claims that contradict each other are reported`() {
        val a = instance("a", "additionalDisks:\n- data\n- lost\n")
        val b = instance("b", "additionalDisks:\n- data\n")
        val c = instance("c", "cpus: 1\n")
        dataDisk("data")
        lock("data", b)
        dataDisk("surprise")
        lock("surprise", c)
        val vms = listOf(a, b, c).map { Vm(it.name, VmSource.LIMA, VmStatus.RUNNING, dir = it.path) }
        val result = read(*vms.toTypedArray())
        val (va, vb, vc) = result.vms
        assertTrue(va.problems.any { "also listed by b" in it } && va.problems.any { "in use by b" in it } && va.problems.any { "lost" in it && "missing" in it })
        assertNull(va.allocatedBytes, "the missing disk makes the sum unknown")
        assertTrue(vb.problems.any { "also listed by a" in it })
        assertEquals(DiskLayout.UNKNOWN, vc.layout)
        assertEquals(listOf(DiskEvidence.LOCK), vc.files.last().evidence)
        assertEquals(listOf("b"), va.files.first { it.name == "data" }.sharedWith)
    }

    @Test
    fun `sparse files and shared bases are not counted twice`() {
        val a = instance("a", "cpus: 1\n", files = mapOf("basedisk" to 1_000_000, "diffdisk" to 20_000_000))
        val b = instance("b", "cpus: 1\n", files = mapOf("diffdisk" to 20_000_000))
        // A hard link to the same base, and the new file name as a link to the old one.
        Files.createLink(b.resolve("basedisk").toPath(), a.resolve("basedisk").toPath())
        Files.createSymbolicLink(b.resolve("disk").toPath(), File("diffdisk").toPath())
        sizes += "a/basedisk" to ScriptedRunner.ok("100\n")
        sizes += "b/basedisk" to ScriptedRunner.ok("100\n")
        val vms = listOf(a, b).map { Vm(it.name, VmSource.LIMA, VmStatus.STOPPED, dir = it.path) }
        val result = read(*vms.toTypedArray())
        assertEquals(listOf("basedisk", "diffdisk"), result.vms[1].files.map { it.name }, "one file under two names is one disk")
        assertEquals(listOf(51_200L + 4096, 51_200L + 4096), result.vms.map { it.allocatedBytes })
        assertEquals(listOf("b"), result.vms[0].files.first().sharedWith)
        assertEquals(51_200L + 2 * 4096, result.allocatedBytes)

        sizes.add(0, "b/diffdisk" to ScriptedRunner.fail())
        val unknown = read(*vms.toTypedArray())
        assertNull(unknown.vms[1].allocatedBytes)
        assertNull(unknown.allocatedBytes, "a sum without one part would look like a total")
        assertEquals(20_000_000, unknown.vms[1].files.last().apparentBytes)
    }

    @Test
    fun `capacity comes from the image header`() {
        val qcow2 = root.resolve("q").apply {
            writeBytes(ByteBuffer.allocate(512).put(byteArrayOf('Q'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 0xfb.toByte())).putInt(3).putLong(0).putInt(0).putInt(16).putLong(64_424_509_440).array())
        }
        assertEquals(64_424_509_440, DiskInventory.capacity(qcow2))
        assertEquals(20_000_000, DiskInventory.capacity(sparse(root.resolve("raw"), 20_000_000)))
        assertNull(DiskInventory.capacity(root.resolve("asif").apply { writeText("shdw and more") }))
        assertNull(DiskInventory.capacity(root.resolve("nothing")))
    }

    // ---------- through the API, with the server's own services ----------

    private val token = "launch-token-0123456789abcdef"

    private fun withServer(lines: List<String>, block: (ScriptedRunner, (String, String, String?) -> Response) -> Unit) {
        val runner = ScriptedRunner(
            listOf(
                "limactl list --json" to ScriptedRunner.ok(""),
                "colima list --json" to ScriptedRunner.ok(lines.joinToString("\n")),
                "stat " to ScriptedRunner.ok("8\n"),
            ),
        )
        val env = mapOf("COLIMA_HOME" to root.resolve("my colima").path)
        ControlLimaServer(ServerConfig(port = 8787, token = token), DataPaths(root.resolve("config"), root.resolve("data")), runner = runner, homeDir = root.path, env = env::get).use { server ->
            val api = Api(server.services)
            fun send(method: String, path: String, body: String?, headers: Map<String, String>) = runBlocking {
                api.handle(Request(method, path, emptyMap(), headers + ("Host" to "127.0.0.1:8787") + (ApiRoutes.TOKEN_HEADER to token), body?.encodeToByteArray() ?: ByteArray(0)))
            }
            val csrf = ApiJson.decodeFromString(Session.serializer(), send("GET", ApiRoutes.SESSION, null, emptyMap()).body).csrfToken
            runBlocking { server.services.inventory.refresh() }
            block(runner) { method, path, body -> send(method, path, body, mapOf(ApiRoutes.CSRF_HEADER to csrf)) }
        }
    }

    @Test
    fun `the report covers a custom colima home without starting a stopped profile`() {
        val home = root.resolve("my colima/_lima")
        instance("colima", "additionalDisks:\n- name: colima\n", home)
        instance("colima-k8s", "additionalDisks:\n- name: colima-k8s\n", home)
        listOf("colima", "colima-k8s", "left-over").forEach { dataDisk(it, home) }
        withServer(
            listOf(
                """{"name":"default","status":"Stopped","arch":"aarch64","cpus":2,"memory":1,"disk":1}""",
                """{"name":"k8s","status":"Stopped","arch":"aarch64","cpus":2,"memory":1,"disk":1,"runtime":"containerd+k3s"}""",
            ),
        ) { runner, call ->
            val response = call("GET", ApiRoutes.DISK, null)
            assertEquals(200, response.status, response.body)
            val report = ApiJson.decodeFromString(DiskReport.serializer(), response.body)
            assertEquals(listOf(DiskLayout.SEPARATE_DATA, DiskLayout.SEPARATE_DATA), report.vms.map { it.layout })
            assertEquals(listOf("left-over"), report.detached.map { it.disk.name })
            assertEquals(7 * 4096L, report.vmsAllocatedBytes)
            assertTrue("runtime is unknown" in report.vms[0].containerNote!!)
            assertTrue("containerd+k3s" in report.vms[1].containerNote!!)
            assertEquals(200, call("GET", "/api/vms/colima/default/disks", null).status)
            assertEquals(setOf("limactl list", "colima list", "stat"), runner.calls.map { c -> if (c[0] == "stat") "stat" else c.take(2).joinToString(" ") }.toSet())
        }
    }

    @Test
    fun `a colima profile is not deleted while its layout is unknown`() {
        val home = root.resolve("my colima/_lima")
        instance("colima-scratch", null, home)
        instance("colima-work", "additionalDisks:\n- name: colima-work\n", home)
        dataDisk("colima-work", home)
        withServer(listOf("""{"name":"scratch","status":"Stopped"}""", """{"name":"work","status":"Stopped"}""")) { runner, call ->
            val refused = call("DELETE", "/api/vms/colima/scratch", """{"confirmName":"scratch"}""")
            assertEquals(409, refused.status, refused.body)
            assertTrue("lima.yaml could not be read" in refused.body, refused.body)
            assertTrue(runner.calls.none { "delete" in it })

            assertEquals(202, call("DELETE", "/api/vms/colima/work", """{"confirmName":"work"}""").status)
            val until = System.currentTimeMillis() + 10_000
            while (runner.calls.toList().none { "delete" in it } && System.currentTimeMillis() < until) Thread.sleep(20)
            assertEquals(listOf("colima", "delete", "--force", "--profile", "work"), runner.calls.toList().single { "delete" in it })
        }
    }
}
