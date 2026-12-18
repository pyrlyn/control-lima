package controllima.server

import controllima.providers.process.ScriptedRunner
import controllima.server.http.Request
import controllima.shared.ApiRoutes
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TemplateDeleteTest {
    private val token = "launch-token-0123456789abcdef"
    private val dir = Files.createTempDirectory("cl-tpl").toFile()
    private val server = ControlLimaServer(
        ServerConfig(port = 8787, token = token),
        DataPaths(dir.resolve("config"), dir.resolve("data")),
        runner = ScriptedRunner(),
        homeDir = dir.path,
    ).also { it.paths.ensure() }
    private val api = Api(server.services)

    @AfterTest
    fun cleanup() {
        server.close()
        dir.deleteRecursively()
    }

    private fun call(method: String, path: String): controllima.server.http.Response = runBlocking {
        val csrf = runBlocking {
            api.handle(Request("GET", ApiRoutes.SESSION, emptyMap(), mapOf("Host" to "127.0.0.1:8787", ApiRoutes.TOKEN_HEADER to token)))
        }.body.substringAfter("\"csrfToken\":\"").substringBefore('"')
        api.handle(
            Request(method, path, emptyMap(), mapOf("Host" to "127.0.0.1:8787", ApiRoutes.TOKEN_HEADER to token, ApiRoutes.CSRF_HEADER to csrf)),
        )
    }

    @Test
    fun `deleting a custom template never removes a file outside the templates directory`() {
        val victim = File(server.paths.dataDir.parentFile, "audit-victim.json").apply { writeText("keep me") }
        val evilId = "../../audit-victim"
        File(server.paths.templates, "planted.json").writeText(
            """{"id":"$evilId","name":"planted","base":"custom","description":"","builtIn":false}""",
        )
        val listed = call("GET", ApiRoutes.TEMPLATES)
        assertTrue(evilId in listed.body, listed.body)
        val r = call("DELETE", ApiRoutes.TEMPLATES + "/" + java.net.URLEncoder.encode(evilId, Charsets.UTF_8))
        assertTrue(victim.exists(), "a file outside the templates directory was deleted")
    }
}

class TemplateFileDeleteTest {
    private val dir = Files.createTempDirectory("cl-tpl2").toFile()
    private val server = ControlLimaServer(
        ServerConfig(port = 8787, token = "launch-token-0123456789abcdef"),
        DataPaths(dir.resolve("config"), dir.resolve("data")),
        runner = ScriptedRunner(),
        homeDir = dir.path,
    ).also { it.paths.ensure() }

    @AfterTest
    fun cleanup() {
        server.close()
        dir.deleteRecursively()
    }

    @Test
    fun `deleting a custom template removes the file that stores it even when the file name differs`() {
        val file = File(server.paths.templates, "renamed-copy.json")
        file.writeText("""{"id":"custom-abcd1234","name":"copy","base":"custom","description":"","builtIn":false}""")
        server.services.templates.delete("custom-abcd1234")
        assertFalse(file.exists(), "the template file is still listed after delete")
    }

    @Test
    fun `a normal custom template is deleted`() {
        val file = File(server.paths.templates, "custom-00001111.json")
        file.writeText("""{"id":"custom-00001111","name":"n","base":"custom","description":"","builtIn":false}""")
        server.services.templates.delete("custom-00001111")
        assertFalse(file.exists())
        assertTrue(server.services.templates.list().none { it.id == "custom-00001111" })
    }
}
