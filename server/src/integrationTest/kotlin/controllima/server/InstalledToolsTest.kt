package controllima.server

import controllima.providers.colima.ColimaCliProvider
import controllima.providers.lima.LimactlProvider
import controllima.providers.process.CommandResult
import controllima.providers.process.CommandRunner
import controllima.providers.process.ProcessCommandRunner
import controllima.shared.TestedRange
import controllima.shared.ToolVersions
import controllima.shared.Vm
import controllima.shared.VmStatus
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration

/**
 * Reads the tools installed on this machine through the real providers, to find out whether a release still
 * answers in the form ControlLima expects. Opt-in: `./gradlew :server:integrationTest`; no other task runs it.
 * A tool that is not on the PATH is skipped.
 */
class InstalledToolsTest {
    /** Lets only commands through that read. Nothing here may start, stop or change a VM. */
    private class ReadOnlyRunner(private val inner: CommandRunner = ProcessCommandRunner()) : CommandRunner {
        override fun run(command: List<String>, timeout: Duration, env: Map<String, String>, stdin: String?, onLine: ((String) -> Unit)?): CommandResult {
            check(READS.any { command.take(it.size) == it }) { "not a known read-only command: $command" }
            return inner.run(command, timeout, env, stdin, onLine)
        }

        companion object {
            private val READS = listOf(
                listOf("limactl", "info"),
                listOf("limactl", "list", "--json"),
                listOf("colima", "--version"),
                listOf("colima", "list", "--json"),
                listOf("colima", "status", "--profile"),
            )
        }
    }

    private val runner = ReadOnlyRunner()

    private fun needs(tool: String) {
        val found = System.getenv("PATH").orEmpty().split(File.pathSeparator).any { it.isNotEmpty() && File(it, tool).canExecute() }
        assumeTrue(found, "$tool is not on the PATH")
    }

    /** Outside the range is not a failure: running this test on a new release is how the range gets wider. */
    private fun report(range: TestedRange, version: String?) {
        assertNotNull(version, "${range.tool} did not report its version in the known form")
        println(range.warning(version) ?: "${range.tool} $version is inside the tested range ($range)")
    }

    private fun checkFields(vms: List<Vm>) = vms.forEach { vm ->
        assertTrue(vm.status != VmStatus.UNKNOWN, "status of ${vm.name} is not one ControlLima knows")
        // The tools leave the size out for a broken VM.
        if (vm.status != VmStatus.BROKEN) assertTrue(vm.arch != null && vm.cpus != null && vm.memoryBytes != null && vm.diskBytes != null, "${vm.name} has no arch or size: $vm")
    }

    @Test
    fun `limactl answers in the form ControlLima reads`() {
        needs("limactl")
        val lima = LimactlProvider(runner)
        val info = lima.info()
        report(ToolVersions.LIMA, info.version)
        assertTrue(info.templates.isNotEmpty(), "limactl info lists no templates")
        val vms = lima.list()
        checkFields(vms)
        vms.forEach { assertNotNull(it.dir, "${it.name} has no directory") }
    }

    @Test
    fun `colima answers in the form ControlLima reads`() {
        needs("colima")
        val colima = ColimaCliProvider(runner)
        report(ToolVersions.COLIMA, colima.version())
        val profiles = colima.list()
        checkFields(profiles)
        profiles.filter { it.status == VmStatus.RUNNING }.forEach {
            assertNotNull(assertNotNull(colima.status(it.name), "no status of the running profile ${it.name}").runtime, "status of ${it.name} has no runtime")
        }
    }
}
