package controllima.server

import controllima.server.backup.Tar
import controllima.server.http.Request
import controllima.server.http.Router
import controllima.server.security.AccessControl
import controllima.server.security.AuditLog
import controllima.server.security.Principal
import controllima.server.security.Redactor
import controllima.server.security.TokenStore
import controllima.server.security.UserStore
import controllima.shared.ApiRoutes
import controllima.shared.Role
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SecurityTest {
    private val dir = Files.createTempDirectory("cl-sec").toFile()
    private val config = ServerConfig(port = 9000, token = "launch-token-0123456789")

    @Test
    fun `config refuses non-local hosts and short tokens`() {
        assertFailsWith<IllegalArgumentException> { ServerConfig(host = "0.0.0.0", token = "launch-token-0123456789") }
        assertFailsWith<IllegalArgumentException> { ServerConfig(token = "short") }
    }

    @Test
    fun `named tokens are stored hashed, verified and revoked`() {
        val store = TokenStore(dir.resolve("tokens.json"))
        val created = store.create("ci", Role.VIEWER, 30)
        assertFalse(created.token in dir.resolve("tokens.json").readText())
        assertEquals(Role.VIEWER, store.verify(created.token)?.role)
        assertNull(store.verify(created.token + "x"))
        assertTrue(store.revoke("ci"))
        assertNull(store.verify(created.token))
    }

    @Test
    fun `expired tokens stop working`() {
        var now = 1_000_000L
        val store = TokenStore(dir.resolve("t2.json")) { now }
        val created = store.create("short", Role.ADMIN, 1)
        assertNotNull(store.verify(created.token))
        now += 2 * 86_400_000L
        assertNull(store.verify(created.token))
    }

    @Test
    fun `host, origin, csrf and websocket-only query token`() {
        val access = AccessControl(config, TokenStore(dir.resolve("t3.json")), UserStore(dir.resolve("u.json")), { false })
        fun req(path: String, headers: Map<String, String>, query: Map<String, List<String>> = emptyMap(), method: String = "GET") =
            Request(method, path, query, headers)
        assertNull(access.checkHostAndOrigin(req("/api/vms", mapOf("Host" to "localhost:9000", "Origin" to "http://127.0.0.1:9000"))))
        assertNotNull(access.checkHostAndOrigin(req("/api/vms", mapOf("Host" to "attacker.test:9000"))))
        assertNotNull(access.checkHostAndOrigin(req("/api/vms", mapOf("Origin" to "http://127.0.0.1:9001"))))

        val q = mapOf("token" to listOf(config.token))
        assertNull(access.authenticate(req("/api/vms", emptyMap(), q)))
        assertEquals(Role.ADMIN, access.authenticate(req("/ws/stats", emptyMap(), q))?.role)

        val owner = access.authenticate(req("/api/vms", mapOf(ApiRoutes.TOKEN_HEADER to config.token)))!!
        val good = req("/api/x", mapOf(ApiRoutes.CSRF_HEADER to access.csrfToken(owner)), method = "POST")
        assertTrue(access.checkCsrf(good, owner))
        val other = Principal("token:x", Role.ADMIN, "token:x", Principal.Via.NAMED_TOKEN)
        assertFalse(access.checkCsrf(good, other))
        assertFalse(access.checkCsrf(req("/api/x", emptyMap(), method = "POST"), owner))
    }

    @Test
    fun `logins lock out after repeated failures`() {
        val users = UserStore(dir.resolve("u2.json"))
        users.create("alice", "correct horse battery", Role.OPERATOR)
        val access = AccessControl(config, TokenStore(dir.resolve("t4.json")), users, { true })
        assertNotNull(access.login("alice", "correct horse battery"))
        repeat(5) { assertNull(access.login("alice", "wrong password!")) }
        assertFailsWith<AccessControl.LockedOut> { access.login("alice", "correct horse battery") }
    }

    @Test
    fun `a session ends when its user is deleted and created again`() {
        var now = 1_000L
        val users = UserStore(dir.resolve("u3.json")) { now++ }
        users.create("bob", "correct horse battery", Role.ADMIN)
        val access = AccessControl(config, TokenStore(dir.resolve("t5.json")), users, { true }) { now }
        val (sid, _) = assertNotNull(access.login("bob", "correct horse battery"))
        fun request() = Request("GET", ApiRoutes.SESSION, headers = mapOf("Cookie" to "${ApiRoutes.SESSION_COOKIE}=$sid"))
        assertEquals("bob", access.authenticate(request())?.actor)
        // A password reset is a delete and a create; the old session must not carry over to the new account.
        assertTrue(users.delete("bob"))
        users.create("bob", "another long password", Role.VIEWER)
        assertNull(access.authenticate(request()))
    }

    @Test
    fun `a login drops the sessions that expired`() {
        var now = 1_000L
        val users = UserStore(dir.resolve("u4.json"))
        users.create("bob", "correct horse battery", Role.ADMIN)
        val access = AccessControl(config, TokenStore(dir.resolve("t6.json")), users, { true }) { now }
        fun login() = assertNotNull(access.login("bob", "correct horse battery")).first
        fun isSignedIn(sid: String) =
            access.authenticate(Request("GET", ApiRoutes.SESSION, headers = mapOf("Cookie" to "${ApiRoutes.SESSION_COOKIE}=$sid"))) != null
        val forgotten = login()
        now += AccessControl.SESSION_MILLIS / 2
        val active = login()
        now += AccessControl.SESSION_MILLIS / 2 + 1
        val latest = login()
        // Back to a time when all three were valid: only what is still stored can sign in.
        now -= AccessControl.SESSION_MILLIS / 2
        assertFalse(isSignedIn(forgotten), "the expired session is gone although nobody used it")
        assertTrue(isSignedIn(active) && isSignedIn(latest), "sessions that still run are kept")
    }

    @Test
    fun `audit log redacts secret params and filters by actor`() {
        val log = AuditLog(dir.resolve("audit.log"))
        log.record("owner", Role.ADMIN, "token.create", null, mapOf("name" to "ci", "password" to "hunter2hunter2"), "ok", 3)
        log.record("token:ci", Role.VIEWER, "vm.start", "vm:lima/dev", emptyMap(), "ok", 1)
        assertFalse("hunter2" in dir.resolve("audit.log").readText())
        assertEquals(listOf("vm.start"), log.query(actor = "token:ci").map { it.action })
    }

    @Test
    fun `redactor masks values and reports lines without the secret`() {
        val r = Redactor(emptyList())
        val text = "user: me\npassword: s3cretValue\nkey=ghp_abcdefghijklmnopqrstuvwxyz0123456789"
        val findings = r.scan(text)
        assertEquals(2, findings.size)
        assertTrue(findings.none { "s3cret" in it })
        val masked = r.redact(text)
        assertFalse("s3cretValue" in masked)
        assertTrue("password: ${Redactor.MASK}" in masked)
        assertFalse("ghp_" in masked)
    }

    @Test
    fun `tar round trip and unsafe names`() {
        val entries = listOf("manifest.json" to "{}".encodeToByteArray(), "lima/default/dev/lima.yaml" to "cpus: 2\n".encodeToByteArray())
        val read = Tar.readGzip(Tar.gzip(entries, 1_700_000_000).inputStream())
        assertEquals("cpus: 2\n", read.getValue("lima/default/dev/lima.yaml").decodeToString())
        assertFailsWith<IllegalArgumentException> { Tar.gzip(listOf("../etc/passwd" to ByteArray(1)), 0) }
        assertFailsWith<IllegalArgumentException> { Tar.readGzip(Tar.gzip(entries, 0).inputStream(), maxBytes = 3) }
    }

    @Test
    fun `router matches params and reports 405`() {
        val router = Router<String>()
        router.add("GET", "/api/vms/{source}/{name}", "vm")
        router.add("DELETE", "/api/vms/{source}/{name}", "delete")
        val m = router.match("GET", "/api/vms/lima/my%2Fvm")!!
        assertEquals("vm", m.value)
        assertEquals("my/vm", m.params["name"])
        assertEquals(false, router.match("POST", "/api/vms/lima/x")!!.methodAllowed)
        assertNull(router.match("GET", "/api/other"))
    }

    @Test
    fun `redactor masks prefixed keys and quoted values with spaces`() {
        val r = Redactor(emptyList())
        for (line in listOf(
            "db_password: hunter2secret",
            "MYSQL_ROOT_PASSWORD=hunter2secret",
            "GITHUB_TOKEN=abc12345",
            "api_key: \"abc def ghi\"",
            "token: 'quoted secret value'",
            "SECRET_KEY=hunter2secret",
            "DJANGO_SECRET_KEY: hunter2secret",
        )) {
            val masked = r.redact(line)
            assertFalse("hunter2secret" in masked || "abc12345" in masked || "abc def" in masked || "quoted secret" in masked, masked)
            assertTrue(Redactor.MASK in masked, masked)
            assertTrue(r.scan(line).isNotEmpty(), "not flagged: $line")
        }
        // Plain words that merely contain no secret key stay untouched.
        assertEquals("cpus: 4", r.redact("cpus: 4"))
    }

    @Test
    fun `redactor masks the whole private key block`() {
        val r = Redactor(emptyList())
        val text = "before\n-----BEGIN OPENSSH PRIVATE KEY-----\nb3BlbnNzaC1rZXktdjEAAAAA\nc2VjcmV0LWtleS1ib2R5\n-----END OPENSSH PRIVATE KEY-----\nafter"
        val masked = r.redact(text)
        assertFalse("b3BlbnNzaC" in masked, masked)
        assertFalse("c2VjcmV0" in masked, masked)
        assertTrue(masked.startsWith("before\n"), masked)
        assertTrue(masked.endsWith("\nafter"), masked)
        val unterminated = r.redact("-----BEGIN RSA PRIVATE KEY-----\nMIIEsecret\nmore")
        assertFalse("MIIEsecret" in unterminated || "more" in unterminated, unterminated)
        // An unquoted value right after the key: the block is still masked as a whole.
        val keyed = r.redact("private_key: -----BEGIN RSA PRIVATE KEY-----\n  MIIEsecret\n  -----END RSA PRIVATE KEY-----\nafter")
        assertFalse("MIIEsecret" in keyed, keyed)
        assertTrue(keyed.startsWith("private_key: ") && keyed.endsWith("\nafter"), keyed)
    }
}
