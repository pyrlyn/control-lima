package controllima.server

import controllima.providers.process.CommandResult
import controllima.server.http.conflict
import controllima.server.security.Secrets
import controllima.shared.DiskFile
import controllima.shared.DiskLayout
import controllima.shared.DiskRole
import controllima.shared.Format
import controllima.shared.RemovalMode
import controllima.shared.RemovalPlan
import controllima.shared.RemovalPreview
import controllima.shared.SizeUnits
import controllima.shared.Vm
import controllima.shared.VmDisk
import controllima.shared.VmRef
import controllima.shared.VmSource
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * Deleting a VM in two separate ways (docs/plan/disk-cleanup.md, DL-03): keep its data disk, or remove
 * everything. The preview changes nothing; the deletion runs only for the plan the user has seen.
 */
class VmRemoval(
    private val backends: Backends,
    private val inventory: Inventory,
    private val disks: DiskService,
) {
    suspend fun preview(vm: Vm): RemovalPreview {
        val disk = disks.vmDisk(vm)
        return RemovalPreview(disk, RemovalMode.entries.map { plan(vm, disk, it) })
    }

    private fun plan(vm: Vm, disk: VmDisk, mode: RemovalMode): RemovalPlan {
        val (data, system) = disk.files.partition { it.role == DiskRole.DATA }
        val colima = vm.source == VmSource.COLIMA
        // `colima delete --data` removes the data disk too. Nothing else ever does.
        val withData = colima && mode == RemovalMode.EVERYTHING && disk.layout == DiskLayout.SEPARATE_DATA
        return RemovalPlan(
            mode = mode,
            id = fingerprint(vm, disk, mode),
            confirm = if (mode == RemovalMode.KEEP_DATA) vm.name else "${vm.name} and its data",
            deletes = if (withData) system + data else system,
            keeps = if (withData) emptyList() else data,
            blocker = if (colima) colimaBlocker(vm, disk, mode, data) else limaBlocker(disk, mode),
        )
    }

    private fun limaBlocker(disk: VmDisk, mode: RemovalMode): String? = when (mode) {
        RemovalMode.KEEP_DATA -> keepBlocker(disk)
        RemovalMode.EVERYTHING ->
            if (disk.layout != DiskLayout.SEPARATE_DATA) null
            else "Lima keeps data disks when a VM is deleted. Delete the VM first, then use limactl disk delete yourself"
    }

    private fun colimaBlocker(vm: Vm, disk: VmDisk, mode: RemovalMode, data: List<DiskFile>): String? = when {
        disk.problems.isNotEmpty() ->
            "It is not certain which data would be lost: ${disk.problems.joinToString("; ")}. Use colima delete yourself if you are sure"
        mode == RemovalMode.KEEP_DATA -> keepBlocker(disk) ?: runtimeBlocker(disk.runtime)
        // `--data` deletes the disk named like the instance and no other one.
        data.any { it.name != backends.colima().limaInstance(vm.name) } ->
            "Colima would leave data disk ${data.first { it.name != backends.colima().limaInstance(vm.name) }.name} behind"
        else -> null
    }

    private fun keepBlocker(disk: VmDisk): String? = when {
        disk.problems.isNotEmpty() -> "It is not certain which data would be kept: ${disk.problems.joinToString("; ")}"
        disk.layout == DiskLayout.SEPARATE_DATA -> null
        disk.layout == DiskLayout.SINGLE_DISK -> "The VM has no separate data disk, so its data would be lost"
        else -> "The disk layout is unknown"
    }

    private fun runtimeBlocker(runtime: String?): String? = when {
        runtime == null -> "The container runtime is unknown, so it is not certain that the data disk holds all data"
        runtime in DATA_DISK_RUNTIMES -> null
        else -> "Not all data of $runtime is on the data disk"
    }

    /** Changes when anything the user decided on changes: state, runtime, layout, or one of the files. */
    private fun fingerprint(vm: Vm, disk: VmDisk, mode: RemovalMode): String {
        val files = disk.files.map { f ->
            val file = runCatching { Files.readAttributes(File(f.path).toPath(), BasicFileAttributes::class.java).fileKey() }.getOrNull()
            listOf(f.role, f.path, file, f.evidence, f.sharedWith)
        }
        val facts = listOf(mode, disk.target, vm.status, disk.runtime, disk.layout, disk.limaVersion, disk.problems, files)
        return Secrets.sha256(facts.joinToString("\n")).take(16)
    }

    /**
     * Deletes the VM if the plan is still [approved], then compares what is there with the plan. Throws when
     * the two differ, also when the command reports success; nothing is tried a second time.
     */
    suspend fun run(ref: VmRef, mode: RemovalMode, approved: String, allowed: (Vm) -> Unit): String {
        inventory.refresh()
        val vm = inventory.find(ref) ?: conflict("${ref.name} no longer exists")
        allowed(vm)
        val plan = preview(vm).plans.first { it.mode == mode }
        requireCurrent(plan, approved)
        val removed = plan.deletes.filter { present(it) }
        val kept = plan.keeps.filter { present(it) }
        val freeBefore = disks.hostFreeBytes()

        val lima = if (vm.source == VmSource.LIMA) backends.lima(vm.home) ?: conflict("Lima home is not configured") else null
        // A provider may throw when its command fails; what is left still has to be told.
        val result = runCatching {
            lima?.delete(vm.name) ?: backends.colima().delete(vm.name, withData = plan.deletes.any { it.role == DiskRole.DATA })
        }.getOrElse { e -> CommandResult(null, "", e.message ?: "delete failed", false) }

        runCatching { inventory.refresh() }
        val left = removed.filter { present(it) }
        val lost = kept.filterNot { present(it) }
        val freed = removed.filter { it !in left && it.sharedWith.isEmpty() }.map { it.allocatedBytes }
        val measured = measured(freed, freeBefore, disks.hostFreeBytes())
        if (!result.ok || left.isNotEmpty() || lost.isNotEmpty()) {
            val reason = when {
                result.timedOut -> "delete timed out"
                result.ok -> "delete reported success but did not match the plan"
                else -> result.stderr.lines().lastOrNull { it.isNotBlank() }?.take(300) ?: "delete failed (exit ${result.exitCode})"
            }
            throw IllegalStateException(
                listOfNotNull(
                    reason,
                    left.takeIf { it.isNotEmpty() }?.let { "Still there: ${paths(it)}" },
                    lost.takeIf { it.isNotEmpty() }?.let { "Gone although it should be kept: ${paths(it)}" },
                    measured,
                ).joinToString(". "),
            )
        }
        return listOfNotNull("${vm.name} deleted", kept.takeIf { it.isNotEmpty() }?.let { "Kept: ${paths(it)}" }, measured).joinToString(". ")
    }

    fun requireCurrent(plan: RemovalPlan, approved: String) {
        plan.blocker?.let { conflict("Not deleted. $it") }
        if (plan.id != approved) conflict("The VM or its disks changed after the preview. Nothing was deleted; look at the preview again")
    }

    private fun measured(freed: List<Long?>, before: Long?, after: Long?): String {
        val files = if (freed.any { it == null }) "unknown" else Format.bytes(freed.sumOf { it ?: 0 }, SizeUnits.BINARY)
        val host = if (before == null || after == null) "unknown" else "${Format.bytes(before, SizeUnits.BINARY)} before, ${Format.bytes(after, SizeUnits.BINARY)} after"
        return "Deleted files used $files; free on the host: $host"
    }

    private fun present(file: DiskFile) = Files.exists(File(file.path).toPath(), LinkOption.NOFOLLOW_LINKS)

    private fun paths(files: List<DiskFile>) = files.joinToString { it.path }

    companion object {
        /** Runtimes whose data Colima keeps on the separate disk. Kubernetes state is not among it. */
        private val DATA_DISK_RUNTIMES = setOf("docker", "containerd", "incus")
    }
}
