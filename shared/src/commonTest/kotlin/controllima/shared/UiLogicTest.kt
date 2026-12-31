package controllima.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UiLogicTest {
    @Test
    fun formatsBytesWithExplicitUnits() {
        assertEquals("512 B", Format.bytes(512))
        assertEquals("1.0 KiB", Format.bytes(1024))
        assertEquals("8.0 GiB", Format.bytes(8L * 1024 * 1024 * 1024))
        assertEquals("1.5 GB", Format.bytes(1_500_000_000, SizeUnits.DECIMAL))
        assertEquals("—", Format.bytes(null))
        assertEquals("12.3 %", Format.percent(12.34))
    }

    @Test
    fun formatsTimestampsInUtc() {
        assertEquals("1970-01-01 00:00:00 UTC", Format.timestamp(0))
        assertEquals("2024-11-25 13:06:40 UTC", Format.timestamp(1_732_540_000_000))
        assertEquals("1h 1m", Format.duration(3_660_000))
    }

    @Test
    fun confirmNeedsExactName() {
        assertTrue(Confirm.matches("dev", "dev"))
        assertFalse(Confirm.matches("Dev", "dev"))
        assertFalse(Confirm.matches("", ""))
    }

    @Test
    fun diffFindsAddedAndRemovedLines() {
        val diff = LineDiff.diff("a\nb\nc", "a\nc\nd")
        assertEquals(
            listOf(DiffLine(DiffKind.SAME, "a"), DiffLine(DiffKind.REMOVED, "b"), DiffLine(DiffKind.SAME, "c"), DiffLine(DiffKind.ADDED, "d")),
            diff,
        )
    }

    @Test
    fun niceScaleCoversData() {
        val scale = ChartMath.niceScale(listOf(3.0, 87.0))
        assertEquals(0.0, scale.min)
        assertTrue(scale.max >= 87.0)
        assertEquals(scale.max, scale.ticks.last())
        assertEquals(100.0, ChartMath.niceScale(listOf(10.0), fixedMax = 100.0).max)
    }

    @Test
    fun segmentsBreakOnGaps() {
        val points = listOf(0L, 2_000L, 4_000L, 60_000L, 62_000L).map { MetricPoint(it, 1.0) }
        assertEquals(listOf(3, 2), ChartMath.segments(points, 10_000).map { it.size })
    }

    @Test
    fun vmTableFiltersSortsAndCounts() {
        val vms = listOf(
            Vm("b", VmSource.LIMA, VmStatus.RUNNING, cpus = 2),
            Vm("a", VmSource.COLIMA, VmStatus.STOPPED, cpus = 4),
            Vm("c", VmSource.LIMA, VmStatus.UNRESPONSIVE, ipAddresses = listOf("192.168.5.15")),
        )
        assertEquals(listOf("b", "c"), VmTable.filter(vms, "", VmSource.LIMA, null).map { it.name })
        assertEquals(listOf("c"), VmTable.filter(vms, "192.168", null, null).map { it.name })
        assertEquals(listOf("a", "b", "c"), VmTable.sort(vms, VmTable.SortKey.NAME).map { it.name })
        assertEquals(listOf("a", "b", "c"), VmTable.sort(vms, VmTable.SortKey.CPUS, descending = true).map { it.name })
        assertEquals(VmTable.Counts(1, 1, 1, 0), VmTable.counts(vms))
        assertFalse(VmTable.canStop(vms[2]))
        assertTrue(VmTable.canForceStop(vms[2]))
    }

    @Test
    fun sampleWindowKeepsCapacity() {
        val window = SampleWindow(3)
        repeat(5) { window.add(StatsSample("t", it.toLong())) }
        assertEquals(listOf(2L, 3L, 4L), window.samples().map { it.epochMillis })
    }

    @Test
    fun csvExport() {
        val csv = ChartMath.csv(listOf(MetricSeries("vm:lima/a", Metric.CPU, 2000, listOf(MetricPoint(1, 2.0, 3.0)))))
        assertEquals("target,metric,time_ms,avg,max,p95\nvm:lima/a,cpu,1,2.0,3.0,\n", csv)
    }

    @Test
    fun csvCellQuotesAndDefusesFormulas() {
        assertEquals("\"a,b\"", Format.csvCell("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", Format.csvCell("say \"hi\""))
        assertEquals("\"'=cmd()\"", Format.csvCell("=cmd()"))
    }

    @Test
    fun diskTextSaysWhatIsUnknown() {
        val gib = 1L shl 30
        val root = DiskFile(DiskRole.ROOT, "diffdisk", "/l/colima/diffdisk", 2 * gib, 20 * gib, 20 * gib)
        val data = DiskFile(DiskRole.DATA, "colima", "/l/_disks/colima/datadisk", null, 60 * gib, 60 * gib, listOf(DiskEvidence.CONFIG))
        assertEquals("root disk diffdisk: 2.0 GiB on disk, 20.0 GiB capacity", DiskText.file(root, SizeUnits.BINARY))
        assertEquals("data disk colima: unknown on disk, 60.0 GiB capacity", DiskText.file(data, SizeUnits.BINARY))
        assertTrue(DiskText.file(root.copy(sharedWith = listOf("b")), SizeUnits.BINARY).endsWith(", shared with b"))

        val vm = VmDisk("vm:colima/default", "default", VmSource.COLIMA, DiskLayout.SEPARATE_DATA, listOf(root, data))
        assertEquals("root filesystem use not available", DiskText.guest(vm, SizeUnits.BINARY))
        val seen = vm.copy(guestUsedBytes = gib, guestTotalBytes = 2 * gib, guestSampledAtMillis = 0)
        assertEquals("root filesystem 1.0 GiB of 2.0 GiB used", DiskText.guest(seen, SizeUnits.BINARY))
        assertTrue(DiskText.guest(seen.copy(guestStale = true), SizeUnits.BINARY).endsWith("(last seen 1970-01-01 00:00:00 UTC)"))
    }

    @Test
    fun deleteTextFollowsTheDiskLayout() {
        val gib = 1L shl 30
        val root = DiskFile(DiskRole.ROOT, "diffdisk", "/l/colima/diffdisk", 2 * gib, 20 * gib, 20 * gib)
        val data = DiskFile(DiskRole.DATA, "colima", "/l/_disks/colima/datadisk", 5 * gib, 60 * gib, 60 * gib)
        val single = VmDisk("vm:colima/default", "default", VmSource.COLIMA, DiskLayout.SINGLE_DISK, listOf(root))
        fun text(d: VmDisk) = DiskText.deleteEffects(d, SizeUnits.BINARY)

        assertEquals("Host space to be freed: up to 2.0 GiB", text(single)[0])
        assertTrue("its data are deleted" in text(single)[1])
        val separate = text(single.copy(layout = DiskLayout.SEPARATE_DATA, files = listOf(root, data)))
        assertEquals("Host space to be freed: up to 2.0 GiB", separate[0], "the kept data disk frees nothing")
        assertTrue(separate.none { "its data are deleted" in it })
        assertTrue(separate.any { "Data disk colima is kept: /l/_disks/colima/datadisk" in it })
        val unknown = text(single.copy(layout = DiskLayout.UNKNOWN, files = emptyList(), problems = listOf("why")))
        assertEquals("Host space to be freed: unknown", unknown[0])
        assertTrue("Everything in it may be lost" in unknown[1])
        assertEquals("why", unknown.last())
    }
}
