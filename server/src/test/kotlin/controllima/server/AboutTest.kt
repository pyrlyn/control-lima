package controllima.server

import controllima.providers.process.CommandResult
import controllima.providers.process.ScriptedRunner
import controllima.server.http.Request
import controllima.shared.AboutInfo
import controllima.shared.ApiJson
import controllima.shared.ApiRoutes
import controllima.shared.SettingsResponse
import controllima.shared.TestedRange
import controllima.shared.ToolVersions
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AboutTest {
    private val dir = Files.createTempDirectory("cl-about").toFile()
    private val token = "launch-token-0123456789abcdef"

    @AfterTest
    fun cleanup() {
        dir.deleteRecursively()
    }

    /** What Settings → About receives when the tools answer like this. */
    private fun about(lima: CommandResult, colima: CommandResult): AboutInfo {
        val server = ControlLimaServer(
            ServerConfig(token = token),
            DataPaths(dir.resolve("config"), dir.resolve("data")),
            runner = ScriptedRunner(listOf("limactl info" to lima, "colima --version" to colima)),
            homeDir = dir.path,
        ).also { it.paths.ensure() }
        val response = server.use {
            runBlocking { Api(it.services).handle(Request("GET", ApiRoutes.SETTINGS, emptyMap(), mapOf("Host" to "127.0.0.1:8787", ApiRoutes.TOKEN_HEADER to token), ByteArray(0))) }
        }
        assertEquals(200, response.status, response.body)
        return ApiJson.decodeFromString(SettingsResponse.serializer(), response.body).about
    }

    private fun lima(version: String) = ScriptedRunner.ok("""{"version":"$version","templates":[]}""")
    private fun colima(version: String) = ScriptedRunner.ok("colima version $version\n")

    private fun TestedRange.newest() = "$newestMajor.$newestMinor.0"
    private fun TestedRange.next() = "$newestMajor.${newestMinor + 1}.0"

    @Test
    fun `versions inside the tested range are shown without a warning`() {
        for ((l, c) in listOf(
            ToolVersions.LIMA.oldest.toString() to ToolVersions.COLIMA.oldest.toString(),
            ToolVersions.LIMA.newest() to ToolVersions.COLIMA.newest(),
        )) {
            val about = about(lima(l), colima(c))
            assertEquals(l to c, about.limaVersion to about.colimaVersion)
            assertEquals(emptyList(), about.warnings)
        }
    }

    @Test
    fun `each tool outside its tested range gets its own warning`() {
        val newer = about(lima(ToolVersions.LIMA.next()), colima(ToolVersions.COLIMA.newest()))
        assertEquals(ToolVersions.LIMA.next(), newer.limaVersion)
        assertTrue(newer.warnings.single().startsWith("Lima ${ToolVersions.LIMA.next()} is newer than"), newer.warnings.toString())

        val both = about(lima("1.2.2"), colima("HEAD-1a2b3c4"))
        assertEquals("HEAD-1a2b3c4", both.colimaVersion)
        assertEquals(2, both.warnings.size, both.warnings.toString())
        assertTrue(both.warnings[0].startsWith("Lima 1.2.2 is older than"), both.warnings[0])
        assertTrue(both.warnings[1].startsWith("Colima HEAD-1a2b3c4 is not a release"), both.warnings[1])
    }

    @Test
    fun `a missing limactl is reported and a missing colima is not`() {
        val about = about(ScriptedRunner.fail("not found"), ScriptedRunner.fail("not found"))
        assertEquals(null to null, about.limaVersion to about.colimaVersion)
        assertTrue(about.warnings.single().startsWith("limactl was not found"), about.warnings.toString())
    }

    @Test
    fun `the versions the fixtures were made with are inside the range`() {
        val recorded = Regex("\"limaVersion\":\\s*\"([^\"]+)\"").findAll(javaClass.getResource("/limactl-list.ndjson")!!.readText()).map { it.groupValues[1] }.toSet()
        assertTrue(recorded.isNotEmpty())
        recorded.forEach { assertEquals(null, ToolVersions.LIMA.warning(it)) }
    }
}
