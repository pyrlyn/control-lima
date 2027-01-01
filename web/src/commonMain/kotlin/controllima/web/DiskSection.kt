package controllima.web

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import controllima.shared.DetachedDisk
import controllima.shared.DiskReport
import controllima.shared.DiskText
import controllima.shared.Format
import controllima.shared.SizeUnits
import controllima.shared.VmDisk

/** The disk inventory: host, every VM with its files, Docker's own numbers, and disks no VM uses. */
@Composable
fun DiskInventoryView(report: DiskReport, units: SizeUnits) {
    Labeled("Host free", "${Format.bytes(report.hostFreeBytes, units)} of ${Format.bytes(report.hostTotalBytes, units)}")
    Labeled("Backups", Format.bytes(report.backupsBytes, units))
    Labeled("All VM disks", "${Format.bytes(report.vmsAllocatedBytes, units)} on disk, shared files counted once")
    report.vms.forEach { VmDiskView(it, units) }
    report.docker.forEach { Labeled("Docker ${it.profile}", DiskText.docker(it, units)) }
    if (report.detached.isNotEmpty()) {
        Text("Disks no listed VM uses", Modifier.padding(top = 8.dp))
        report.detached.forEach { DetachedDiskView(it, units) }
    }
}

@Composable
private fun VmDiskView(d: VmDisk, units: SizeUnits) {
    Labeled(d.name, "${Format.bytes(d.allocatedBytes, units)} on disk, ${DiskText.layout(d.layout)}")
    Column(Modifier.padding(start = 160.dp, bottom = 4.dp)) {
        d.files.forEach { DiskNote(DiskText.file(it, units)) }
        DiskNote("Guest: ${DiskText.guest(d, units)}")
        d.containerNote?.let { DiskNote(it) }
        d.problems.forEach { DiskNote(it, isProblem = true) }
    }
}

@Composable
private fun DetachedDiskView(d: DetachedDisk, units: SizeUnits) {
    Labeled(d.disk.name, DiskText.sizes(d.disk.allocatedBytes, d.disk.capacityBytes, units))
    Column(Modifier.padding(start = 160.dp, bottom = 4.dp)) {
        DiskNote(d.disk.path)
        DiskNote(d.note ?: "Nothing uses this disk. ControlLima never deletes it.", isProblem = d.note != null)
    }
}

@Composable
private fun DiskNote(text: String, isProblem: Boolean = false) {
    val color = if (isProblem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    Text(text, style = MaterialTheme.typography.bodySmall, color = color)
}
