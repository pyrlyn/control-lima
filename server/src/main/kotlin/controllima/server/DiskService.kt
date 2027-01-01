package controllima.server

import controllima.server.backup.BackupService
import controllima.server.http.conflict
import controllima.server.http.notFound
import controllima.server.metrics.MetricsStore
import controllima.server.security.Secrets
import controllima.shared.CleanupRequest
import controllima.shared.CleanupResult
import controllima.shared.CleanupSuggestion
import controllima.shared.DiskReport
import controllima.shared.DockerDisk
import controllima.shared.PruneResult
import controllima.shared.Targets
import controllima.shared.Vm
import controllima.shared.VmDisk
import controllima.shared.VmRef
import controllima.shared.VmSource
import controllima.shared.VmStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.minutes

/**
 * Disk usage and reclaim suggestions (docs/plan/disk-cleanup.md). Every cleanup runs as a dry run
 * first; the real run needs the plan of that dry run and the suggestion's confirm word. Unused volumes are never deleted.
 */
class DiskService(
    private val backends: Backends,
    private val inventory: Inventory,
    private val stats: StatsCollector,
    private val metrics: MetricsStore,
    private val backups: BackupService,
) {
    private val disks = DiskInventory(backends.host, stats::latest)

    suspend fun report(): DiskReport = withContext(Dispatchers.IO) {
        val space = runCatching { backends.host.diskSpace(limaHomes().first()) }.getOrNull()
        val found = readDisks()
        val docker = coroutineScope {
            backends.colimaProfiles().map { profile ->
                async { runCatching { backends.docker(profile)?.systemDf(profile) }.getOrNull() }
            }.awaitAll().filterNotNull()
        }
        DiskReport(
            hostFreeBytes = space?.freeBytes,
            hostTotalBytes = space?.totalBytes,
            vms = found.vms.map { it.copy(containerNote = containerNote(it, docker)) },
            docker = docker,
            detached = found.detached,
            vmsAllocatedBytes = found.allocatedBytes,
            backupsBytes = backups.sizeBytes(),
            metricsBytes = metrics.sizeBytes(),
            suggestions = suggestions(docker),
        )
    }

    /** The disks of one VM, without the Docker calls of [report]. */
    suspend fun vmDisk(vm: Vm): VmDisk = withContext(Dispatchers.IO) {
        val disk = readDisks().vms.firstOrNull { it.target == vm.ref.targetId } ?: notFound("No VM ${vm.name}")
        // Colima lists no runtime for a stopped profile; its config still says which one it is.
        if (disk.runtime != null || vm.source != VmSource.COLIMA) disk else disk.copy(runtime = backends.colima().configuredRuntime(vm.name))
    }

    /** Free space on the volume of the VMs, or null when it cannot be read. */
    fun hostFreeBytes(): Long? = runCatching { backends.host.diskSpace(limaHomes().first()).freeBytes }.getOrNull()

    /** Each configured Lima home, the default one first, and the one Colima uses. */
    private fun limaHomes(): List<String> =
        (backends.limaProviders().map { backends.limaHomeDir(it.home) } + listOfNotNull(backends.colima().limaHome())).distinct()

    private fun readDisks() = disks.read(inventory.snapshot.value.vms, limaHomes())

    private fun containerNote(disk: VmDisk, docker: List<DockerDisk>): String? {
        if (disk.source != VmSource.COLIMA || docker.any { it.profile == disk.name }) return null
        val runtime = disk.runtime ?: return "Container disk use is not available: the runtime is unknown"
        return if (runtime.substringBefore('+') == "docker") "Container disk use is not available: Docker does not answer"
        else "Container disk use is not available for $runtime"
    }

    private fun suggestions(docker: List<DockerDisk>): List<CleanupSuggestion> {
        val out = mutableListOf<CleanupSuggestion>()
        for (d in docker) {
            val provider = backends.docker(d.profile) ?: continue
            runCatching { provider.pruneImages(dryRun = true) }.getOrNull()?.takeIf { it.images.isNotEmpty() }?.let {
                out += CleanupSuggestion("images:${d.profile}", "Dangling images (${d.profile})", it.bytes, it.images, confirm = PRUNE)
            }
            runCatching { provider.pruneContainers(dryRun = true) }.getOrNull()?.takeIf { it.images.isNotEmpty() }?.let {
                out += CleanupSuggestion("containers:${d.profile}", "Stopped containers (${d.profile})", it.bytes, it.images, confirm = PRUNE)
            }
            if (d.buildCacheBytes > 0) {
                out += CleanupSuggestion("build-cache:${d.profile}", "Build cache (${d.profile})", d.buildCacheBytes, confirm = PRUNE)
            }
            if (d.volumesBytes > 0) {
                out += CleanupSuggestion("volumes:${d.profile}", "Volumes (${d.profile})", d.volumesBytes, d.unusedVolumes,
                    note = "Volumes hold data; ControlLima lists those no container uses but never deletes them. Use docker volume rm yourself.")
            }
        }
        inventory.snapshot.value.vms.filter { it.status == VmStatus.RUNNING && it.sshConfigFile != null }.forEach { vm ->
            out += CleanupSuggestion("fstrim:${vm.ref.targetId}", "Trim free space in ${vm.name}", null,
                note = "Runs fstrim inside the guest so the sparse disk file can shrink.", confirm = vm.name)
        }
        oldBackups().takeIf { it.isNotEmpty() }?.let { list ->
            out += CleanupSuggestion("backups", "Old backups (keeping the newest $KEEP_BACKUPS)", list.sumOf { it.sizeBytes }, list.map { it.id }, confirm = DELETE)
        }
        orphanMetrics().takeIf { it.isNotEmpty() }?.let { list ->
            out += CleanupSuggestion("metrics", "History of removed VMs and containers", null, list.map(Targets::label), confirm = DELETE)
        }
        return out
    }

    private fun oldBackups() = backups.list().drop(KEEP_BACKUPS)

    private fun orphanMetrics(): List<String> {
        val snapshot = inventory.snapshot.value
        // A failed listing would make every VM look deleted.
        if (snapshot.errors.isNotEmpty()) return emptyList()
        val live = snapshot.vms.map { it.ref.targetId }.toSet()
        // Containers are left alone: a stopped Colima hides its containers without deleting them.
        return metrics.targets().filter { it.startsWith("vm:") && it !in live }
    }

    /** What one cleanup would do now. [scope] names what it touches; [run] does it and measures with [usedBytes]. */
    private class Cleanup(
        val confirm: String,
        val items: List<String>,
        val bytes: Long,
        val scope: List<String> = items,
        val usedBytes: suspend () -> Long?,
        val run: suspend () -> Outcome,
    )

    private class Outcome(val items: List<String>, val bytes: Long, val failed: List<String> = emptyList())

    private val cleanups = Mutex()

    /**
     * A dry run lists the scope and names it in [CleanupResult.plan]. The real run needs that name, looks at the
     * scope again and deletes nothing when it is another one. Real runs wait for each other.
     */
    suspend fun cleanup(request: CleanupRequest, dryRun: Boolean): CleanupResult = withContext(Dispatchers.IO) {
        if (dryRun) {
            val now = prepare(request.id)
            return@withContext CleanupResult(request.id, true, now.items, now.bytes, plan = planId(request.id, now))
        }
        cleanups.withLock {
            val now = prepare(request.id)
            if (request.confirmName != now.confirm) throw IllegalArgumentException("Type \"${now.confirm}\" to confirm")
            val approved = request.plan ?: throw IllegalArgumentException("Run the cleanup as a dry run first and send its plan")
            if (approved != planId(request.id, now)) conflict("What this cleanup would remove has changed. Nothing was deleted; run the preview again")
            val before = now.usedBytes()
            val done = now.run()
            val after = now.usedBytes()
            val freed = if (before == null || after == null) null else before - after
            CleanupResult(request.id, false, done.items, done.bytes, hostFreedBytes = freed, failed = done.failed)
        }
    }

    private fun planId(id: String, cleanup: Cleanup) = Secrets.sha256((listOf(id) + cleanup.scope.sorted()).joinToString("\n")).take(16)

    private suspend fun prepare(id: String): Cleanup {
        val kind = id.substringBefore(':')
        val arg = id.substringAfter(':', "")
        return when (kind) {
            "images", "containers", "build-cache" -> {
                val docker = backends.docker(arg) ?: notFound("Docker is not available for profile $arg")
                val used: suspend () -> Long? = { allocated(VmRef(VmSource.COLIMA, arg)) }
                fun prune(call: (Boolean) -> PruneResult) =
                    call(true).let { Cleanup(PRUNE, it.images, it.bytes, usedBytes = used) { call(false).let { r -> Outcome(r.images, r.bytes) } } }
                when (kind) {
                    "images" -> prune(docker::pruneImages)
                    "containers" -> prune(docker::pruneContainers)
                    else -> Cleanup(PRUNE, emptyList(), docker.systemDf(arg).buildCacheBytes, usedBytes = used) { Outcome(emptyList(), docker.pruneBuildCache()) }
                }
            }
            "fstrim" -> {
                val ref = Targets.parseVm(arg) ?: notFound("Unknown VM")
                val vm = inventory.find(ref) ?: notFound("No VM ${ref.name}")
                if (vm.status != VmStatus.RUNNING) conflict("${vm.name} is not running")
                val config = vm.sshConfigFile ?: conflict("${vm.name} has no SSH config")
                fun fstrim(options: String): List<String> {
                    val result = backends.guest.exec(config, backends.limaInstance(vm), "sudo -n fstrim $options", 5.minutes)
                    check(result.ok) { "fstrim failed (exit ${result.exitCode}); it must be installed and sudo must work without a password" }
                    return result.stdout.lines().filter { it.isNotBlank() }
                }
                // The dry run asks the guest too, so a guest without fstrim or sudo shows before anything runs.
                val planned = fstrim("-avn")
                Cleanup(vm.name, planned, 0, scope = planned.map { it.substringBefore(':') }, usedBytes = { allocated(ref) }) { Outcome(fstrim("-av"), 0) }
            }
            "backups" -> {
                val old = oldBackups()
                Cleanup(DELETE, old.map { it.id }, old.sumOf { it.sizeBytes }, usedBytes = { backups.sizeBytes() }) {
                    val errors = old.associateWith { b -> runCatching { backups.delete(b.id) }.exceptionOrNull() }
                    val (deleted, failed) = old.partition { errors[it] == null }
                    Outcome(deleted.map { it.id }, deleted.sumOf { it.sizeBytes }, failed.map { "${it.id}: ${errors[it]?.message ?: "could not be deleted"}" })
                }
            }
            "metrics" -> {
                val orphans = orphanMetrics()
                Cleanup(DELETE, orphans, 0, usedBytes = { metrics.sizeBytes() }) {
                    orphans.forEach(metrics::forget)
                    Outcome(orphans, 0)
                }
            }
            "volumes" -> conflict("Volumes are never deleted by ControlLima")
            else -> notFound("Unknown cleanup $id")
        }
    }

    /** What the disk files of a VM use on the host; null when that is not known. */
    private suspend fun allocated(ref: VmRef): Long? = inventory.find(ref)?.let { runCatching { vmDisk(it).allocatedBytes }.getOrNull() }

    companion object {
        const val PRUNE = "prune"
        const val DELETE = "delete"
        const val KEEP_BACKUPS = 5
    }
}
