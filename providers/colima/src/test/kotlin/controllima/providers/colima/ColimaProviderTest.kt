package controllima.providers.colima

import controllima.providers.process.CommandResult
import controllima.providers.process.ScriptedRunner
import controllima.shared.VmSource
import controllima.shared.VmStatus
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ColimaProviderTest {
    private fun fixture(name: String) = javaClass.getResource("/$name")!!.readText()

    @Test
    fun parsesFixture() {
        val vms = ColimaJson.parseList(fixture("colima-list.ndjson"))
        assertEquals(2, vms.size)
        assertEquals(VmSource.COLIMA, vms[0].source)
        assertEquals(VmStatus.RUNNING, vms[0].status)
        assertEquals(listOf("192.168.106.2"), vms[0].ipAddresses)
        assertEquals("docker", vms[0].runtime)
        assertEquals(VmStatus.STOPPED, vms[1].status)
        assertEquals(emptyList(), vms[1].ipAddresses)
    }

    @Test
    fun parsesStatus() {
        val status = ColimaJson.parseStatus(fixture("colima-status.json"))
        assertEquals("/Users/me/.colima/default/docker.sock", status.dockerSocket)
        assertEquals(false, status.kubernetes)
    }

    @Test
    fun failureBecomesException() {
        assertFailsWith<ColimaException> { ColimaCliProvider(ScriptedRunner(fallback = ScriptedRunner.fail())).list() }
    }

    @Test
    fun versionAcceptsOnlyTheVersionLine() {
        fun version(result: CommandResult) = ColimaCliProvider(ScriptedRunner(listOf("colima --version" to result))).version()
        assertEquals("0.9.1", version(ScriptedRunner.ok("colima version 0.9.1\n")))
        assertEquals("0.8.0", version(ScriptedRunner.ok("colima version v0.8.0\n")))
        assertEquals("HEAD-1a2b3c4", version(ScriptedRunner.ok("colima version HEAD-1a2b3c4\n")))
        assertEquals(null, version(ScriptedRunner.ok("colima version \n")))
        assertEquals(null, version(ScriptedRunner.ok("colima version not known\n")))
        assertEquals(null, version(ScriptedRunner.ok("colima version 0.9.1\ngit commit: abc\n")))
        assertEquals(null, version(ScriptedRunner.fail("no such command")))
        assertEquals(null, version(ScriptedRunner.timeout))
    }

    @Test
    fun dockerSocketPath() {
        assertEquals("/h/.colima/default/docker.sock", ColimaCliProvider(ScriptedRunner(), home = "/h").dockerSocket("default"))
    }

    @Test
    fun actionsUseProfileFlag() {
        val runner = ScriptedRunner()
        val colima = ColimaCliProvider(runner, extraArgs = listOf("--verbose"))
        colima.start("work")
        colima.stop("work", force = true)
        colima.delete("work")
        colima.delete("work", withData = true)
        colima.probe("work")
        assertEquals(
            listOf(
                listOf("colima", "--verbose", "start", "--profile", "work"),
                listOf("colima", "--verbose", "stop", "--force", "--profile", "work"),
                listOf("colima", "--verbose", "delete", "--force", "--profile", "work"),
                listOf("colima", "--verbose", "delete", "--force", "--data", "--profile", "work"),
                listOf("colima", "--verbose", "ssh", "--profile", "work", "--", "true"),
            ),
            runner.calls,
        )
        assertFailsWith<ColimaException> { colima.delete("../x") }
    }

    @Test
    fun readsTheRuntimeOfAStoppedProfile() {
        fun runtime(yaml: String) = ColimaConfig.runtime(yaml)
        assertEquals("docker", runtime("# the runtime: none\nruntime: docker # default\n\nkubernetes:\n  # enabled: true\n  enabled: false\n  version: v1\ncpu: 2\n"))
        assertEquals("containerd+k3s", runtime("kubernetes:\n    enabled: true\nruntime: containerd\n"))
        // Everything that is not plain stays unknown, because a wrong answer could cost data.
        listOf(
            "",
            "runtime: docker\n",
            "kubernetes:\n  enabled: false\n",
            "runtime: docker\nruntime: incus\nkubernetes:\n  enabled: false\n",
            "runtime: *name\nkubernetes:\n  enabled: false\n",
            "runtime: docker\nkubernetes: {enabled: true}\n",
            "runtime: docker\nkubernetes:\n  enabled: maybe\n",
            "runtime: docker\nkubernetes:\n  other:\n    enabled: false\n",
        ).forEach { assertEquals(null, runtime(it), it) }
    }

    @Test
    fun discoversProfilesAndLimaInstances() {
        val home = Files.createTempDirectory("colima-home").toFile()
        listOf("default", "work").forEach { p -> home.resolve(".colima/$p").mkdirs(); home.resolve(".colima/$p/colima.yaml").writeText("cpu: 2\n") }
        home.resolve(".colima/_lima/colima-work").mkdirs()
        home.resolve(".colima/_lima/colima-work/ssh.config").writeText("Host lima-colima-work\n")
        val colima = ColimaCliProvider(ScriptedRunner(), home = home.path)
        assertEquals(listOf("default", "work"), colima.discoverProfiles())
        assertEquals("colima", colima.limaInstance("default"))
        assertTrue(colima.sshConfigFile("work")!!.endsWith("_lima/colima-work/ssh.config"))
        assertEquals(null, colima.sshConfigFile("default"))
        home.deleteRecursively()
    }

    @Test
    fun findsColimaHomeLikeColimaDoes() {
        val home = Files.createTempDirectory("colima-home").toFile()
        fun provider(vararg env: Pair<String, String>) = ColimaCliProvider(ScriptedRunner(), home = home.path, env = mapOf(*env)::get)
        val custom = home.resolve("custom").path
        val xdg = home.resolve("xdg").path

        assertEquals("${home.path}/.colima/_lima", provider().limaHome(), "macOS default when nothing exists yet")
        assertEquals("$xdg/colima/_lima", provider("XDG_CONFIG_HOME" to xdg).limaHome())
        assertEquals("${home.path}/.colima/_lima", provider("COLIMA_HOME" to custom).limaHome(), "a missing COLIMA_HOME is ignored")
        home.resolve(".config/colima").mkdirs()
        assertEquals("${home.path}/.config/colima/_lima", provider().limaHome())
        home.resolve(".colima").mkdirs()
        assertEquals("${home.path}/.colima/_lima", provider("XDG_CONFIG_HOME" to xdg).limaHome(), "~/.colima wins over XDG")

        home.resolve("custom/work").mkdirs()
        home.resolve("custom/work/colima.yaml").writeText("cpu: 2\n")
        home.resolve("custom/_lima/colima-work").mkdirs()
        val colima = provider("COLIMA_HOME" to custom)
        assertEquals(listOf("work"), colima.discoverProfiles())
        assertEquals("$custom/work/docker.sock", colima.dockerSocket("work"))
        assertEquals("$custom/_lima/colima-work", colima.instanceDir("work"))
        assertEquals("/elsewhere", provider("COLIMA_HOME" to custom, "LIMA_HOME" to "/elsewhere").limaHome())
        home.deleteRecursively()
    }
}
