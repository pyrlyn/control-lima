package controllima.server

import controllima.providers.process.CommandResult
import controllima.providers.process.CommandRunner
import controllima.providers.process.ScriptedRunner
import controllima.server.http.Request
import controllima.server.http.Response
import controllima.shared.ActionAccepted
import controllima.shared.ActionState
import controllima.shared.ActionStatus
import controllima.shared.ApiJson
import controllima.shared.ApiRoutes
import controllima.shared.CleanupRequest
import controllima.shared.CleanupResult
import controllima.shared.RemovalMode
import controllima.shared.RemovalPlan
import controllima.shared.RemovalPreview
import controllima.shared.RemoveVmRequest
import controllima.shared.Session
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

/** Removal modes and approved cleanups (docs/plan/disk-cleanup.md, DL-03 and DL-04) on folders built here, never a real VM. */
class VmRemovalTest {
    private val root = Files.createTempDirectory("cl-removal").toRealPath().toFile()
    private val colimaHome = root.resolve("my colima")
    private val colimaLima = colimaHome.resolve("_lima")
    private val limaHome = root.resolve(".lima")
    private val token = "launch-token-0123456789abcdef"

    /** What the listings say; tests change them to move a VM under the server's feet. */
    private val colimaVms = mutableListOf<String>()
    private val limaVms = mutableListOf<String>()

    /** What `delete` and other commands do to the folders; null leaves the answer to the script. */
    private var onRun: (List<String>) -> CommandResult? = { null }
    private val scripted = ScriptedRunner(listOf("stat " to ScriptedRunner.ok("8\n")))
    private val runner = object : CommandRunner by scripted {
        override fun run(command: List<String>, timeout: Duration, env: Map<String, String>, stdin: String?, onLine: ((String) -> Unit)?): CommandResult {
            val line = command.joinToString(" ")
            val own = when {
                "colima list --json" in line -> ScriptedRunner.ok(colimaVms.joinToString("\n"))
                "limactl list --json" in line -> ScriptedRunner.ok(limaVms.joinToString("\n"))
                else -> onRun(command)
            }
            val scriptedResult = scripted.run(command, timeout, env, stdin, onLine)
            return own ?: scriptedResult
        }
    }
    private val server = ControlLimaServer(
        ServerConfig(port = 8787, token = token),
        DataPaths(root.resolve("config"), root.resolve("data")),
        runner = runner,
        homeDir = root.path,
        env = mapOf("COLIMA_HOME" to colimaHome.path)::get,
    ).also { it.paths.ensure() }
    private val api = Api(server.services)
    private val csrf = ApiJson.decodeFromString(Session.serializer(), call("GET", ApiRoutes.SESSION, csrf = null).body).csrfToken

    @AfterTest
    fun cleanup() {
        server.close()
        root.deleteRecursively()
    }

    private fun call(method: String, path: String, body: String? = null, query: Map<String, List<String>> = emptyMap(), csrf: String? = this.csrf): Response = runBlocking {
        val headers = mapOf("Host" to "127.0.0.1:8787", ApiRoutes.TOKEN_HEADER to token) + listOfNotNull(csrf?.let { ApiRoutes.CSRF_HEADER to it })
        api.handle(Request(method, path, query, headers, body?.encodeToByteArray() ?: ByteArray(0)))
    }

    private fun sparse(file: File): File {
        file.parentFile.mkdirs()
        RandomAccessFile(file, "rw").use { it.setLength(1_000_000) }
        return file
    }

    private fun instance(home: File, name: String, yaml: String?): File {
        val dir = home.resolve(name).apply { mkdirs() }
        yaml?.let { dir.resolve("lima.yaml").writeText(it) }
        listOf("basedisk", "diffdisk").forEach { sparse(dir.resolve(it)) }
        return dir
    }

    private fun dataDisk(home: File, name: String) = sparse(home.resolve("_disks/$name/datadisk"))

    /** A stopped profile; [disks] are its additional disks, [config] its colima.yaml. */
    private fun profile(name: String, disks: List<String> = listOf("colima-$name"), yaml: String? = null, config: String? = DOCKER): File {
        colimaVms += """{"name":"$name","status":"Stopped"}"""
        disks.forEach { dataDisk(colimaLima, it) }
        config?.let { colimaHome.resolve(name).apply { mkdirs() }.resolve("colima.yaml").writeText(it) }
        return instance(colimaLima, "colima-$name", yaml ?: if (disks.isEmpty()) "cpus: 2\n" else "additionalDisks:\n" + disks.joinToString("") { "- name: $it\n" })
    }

    private fun limaVm(name: String, disks: List<String>): File {
        val dir = instance(limaHome, name, "additionalDisks: [${disks.joinToString()}]\n")
        disks.forEach { dataDisk(limaHome, it) }
        limaVms += """{"name":"$name","status":"Stopped","dir":"${dir.path}"}"""
        return dir
    }

    private fun refresh() = runBlocking { server.services.inventory.refresh() }

    private fun preview(vm: String): Map<RemovalMode, RemovalPlan> {
        refresh()
        val r = call("GET", "/api/vms/$vm/removal")
        assertEquals(200, r.status, r.body)
        return ApiJson.decodeFromString(RemovalPreview.serializer(), r.body).plans.associateBy { it.mode }
    }

    private fun remove(vm: String, plan: RemovalPlan, confirm: String = plan.confirm) =
        call("DELETE", "/api/vms/$vm", ApiJson.encodeToString(RemoveVmRequest.serializer(), RemoveVmRequest(confirm, plan.mode, plan.id)))

    private fun finished(accepted: Response): ActionStatus {
        assertEquals(202, accepted.status, accepted.body)
        val id = ApiJson.decodeFromString(ActionAccepted.serializer(), accepted.body).actionId
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until) {
            val status = ApiJson.decodeFromString(ActionStatus.serializer(), call("GET", "${ApiRoutes.ACTIONS}/$id").body)
            if (status.state != ActionState.RUNNING) return status
            Thread.sleep(20)
        }
        error("the action did not end")
    }

    private fun deletes() = scripted.calls.toList().filter { "delete" in it }

    /** Acts like the real tool: the instance goes, the data disk only with `--data`. */
    private fun colimaDelete(vm: String, dir: File, keepData: Boolean = false) {
        onRun = { c ->
            if ("delete" in c) {
                dir.deleteRecursively()
                if ("--data" in c && !keepData) colimaLima.resolve("_disks/colima-$vm").deleteRecursively()
                colimaVms.removeAll { "\"$vm\"" in it }
                ScriptedRunner.ok()
            } else null
        }
    }

    @Test
    fun `the preview names every path and starts nothing`() {
        val dir = profile("work")
        val data = colimaLima.resolve("_disks/colima-work/datadisk").path
        val plans = preview("colima/work")
        val keep = plans.getValue(RemovalMode.KEEP_DATA)
        val everything = plans.getValue(RemovalMode.EVERYTHING)
        val system = listOf("basedisk", "diffdisk").map { dir.resolve(it).path }
        assertEquals(listOf(null, null), listOf(keep.blocker, everything.blocker))
        assertEquals(system to listOf(data), keep.deletes.map { it.path } to keep.keeps.map { it.path })
        assertEquals(system + data to emptyList(), everything.deletes.map { it.path } to everything.keeps.map { it.path })
        assertEquals("work" to "work and its data", keep.confirm to everything.confirm)
        assertNotEquals(keep.id, everything.id)
        assertEquals(setOf("limactl", "colima", "stat"), scripted.calls.map { it[0] }.toSet())
        assertTrue(scripted.calls.all { it[0] == "stat" || it[1] == "list" }, "${scripted.calls}")
    }

    @Test
    fun `keeping the data deletes only the vm and reports what was measured`() {
        val dir = profile("work")
        val plan = preview("colima/work").getValue(RemovalMode.KEEP_DATA)
        colimaDelete("work", dir)
        val status = finished(remove("colima/work", plan))
        assertEquals(ActionState.SUCCEEDED, status.state, status.error)
        assertEquals(listOf(listOf("colima", "delete", "--force", "--profile", "work")), deletes())
        assertTrue("_disks/colima-work/datadisk" in status.result!! && "Deleted files used 8.0 KiB" in status.result!!, status.result)
        assertTrue(colimaLima.resolve("_disks/colima-work/datadisk").exists())
    }

    @Test
    fun `everything needs its own words and then deletes the data too`() {
        val dir = profile("work")
        val plans = preview("colima/work")
        val plan = plans.getValue(RemovalMode.EVERYTHING)
        assertEquals(400, remove("colima/work", plan, confirm = "work").status)
        assertEquals(400, call("DELETE", "/api/vms/colima/work", """{"confirmName":"work"}""").status, "no mode")
        assertEquals(400, call("DELETE", "/api/vms/colima/work", """{"confirmName":"work","mode":"KEEP_DATA"}""").status, "no preview")
        // The id of one mode is no approval of the other.
        assertEquals(409, remove("colima/work", plan.copy(id = plans.getValue(RemovalMode.KEEP_DATA).id)).status)
        assertEquals(emptyList(), deletes())
        colimaDelete("work", dir)
        val status = finished(remove("colima/work", plan))
        assertEquals(ActionState.SUCCEEDED, status.state, status.error)
        assertEquals(listOf(listOf("colima", "delete", "--force", "--data", "--profile", "work")), deletes())
    }

    @Test
    fun `a success that left the data is reported as a failure`() {
        val dir = profile("work")
        val plan = preview("colima/work").getValue(RemovalMode.EVERYTHING)
        colimaDelete("work", dir, keepData = true)
        val status = finished(remove("colima/work", plan))
        assertEquals(ActionState.FAILED, status.state)
        assertTrue("Still there: ${colimaLima.resolve("_disks/colima-work/datadisk").path}" in status.error!!, status.error)
        assertEquals(1, deletes().size, "nothing is tried again")
    }

    @Test
    fun `a lost data disk is reported although the tool says ok`() {
        val dir = profile("work")
        val plan = preview("colima/work").getValue(RemovalMode.KEEP_DATA)
        onRun = { c -> if ("delete" in c) { dir.deleteRecursively(); colimaLima.resolve("_disks").deleteRecursively(); ScriptedRunner.ok() } else null }
        val status = finished(remove("colima/work", plan))
        assertEquals(ActionState.FAILED, status.state)
        assertTrue("Gone although it should be kept" in status.error!!, status.error)
    }

    @Test
    fun `a partial failure says what is left`() {
        val dir = profile("work")
        val plan = preview("colima/work").getValue(RemovalMode.KEEP_DATA)
        onRun = { c -> if ("delete" in c) { dir.resolve("diffdisk").delete(); ScriptedRunner.fail("disk busy") } else null }
        val status = finished(remove("colima/work", plan))
        assertEquals(ActionState.FAILED, status.state)
        assertTrue("disk busy" in status.error!! && "Still there: ${dir.resolve("basedisk").path}" in status.error!!, status.error)
        assertTrue("diffdisk" !in status.error!! && "Deleted files used 4.0 KiB" in status.error!!, status.error)
    }

    @Test
    fun `a changed vm is not deleted`() {
        val dir = profile("work")
        val plan = preview("colima/work").getValue(RemovalMode.KEEP_DATA)
        fun refused(what: String) {
            val r = remove("colima/work", plan)
            assertEquals(409, r.status, "$what: ${r.body}")
            assertEquals(emptyList(), deletes(), what)
        }
        dataDisk(colimaLima, "second")
        dir.resolve("lima.yaml").writeText("additionalDisks:\n- name: colima-work\n- name: second\n")
        refused("one more disk")
        dir.resolve("lima.yaml").writeText("additionalDisks:\n- name: colima-work\n")
        // Same path, other file: the VM was deleted and made again.
        val disk = colimaLima.resolve("_disks/colima-work/datadisk")
        disk.renameTo(disk.resolveSibling("old"))
        sparse(disk)
        refused("another data disk")
        disk.delete()
        disk.resolveSibling("old").renameTo(disk)
        colimaVms[0] = """{"name":"work","status":"Running"}"""
        refresh()
        refused("started")
    }

    @Test
    fun `a vm that starts after the request is not deleted`() {
        profile("work")
        val plan = preview("colima/work").getValue(RemovalMode.KEEP_DATA)
        // The server still believes it is stopped; the action asks Colima again before it deletes.
        colimaVms[0] = """{"name":"work","status":"Running"}"""
        val status = finished(remove("colima/work", plan))
        assertEquals(ActionState.FAILED, status.state)
        assertTrue("Stop work" in status.error!!, status.error)
        assertEquals(emptyList(), deletes())
    }

    @Test
    fun `colima modes are only offered when it is certain where the data is`() {
        profile("lost", yaml = "additionalDisks: *disks\n")
        profile("single", disks = emptyList())
        profile("kube", config = DOCKER.replace("enabled: false", "enabled: true"))
        profile("noconfig", config = null)
        profile("extra", disks = listOf("colima-extra", "foreign"))
        fun blockers(name: String) = preview("colima/$name").let { it.getValue(RemovalMode.KEEP_DATA).blocker to it.getValue(RemovalMode.EVERYTHING).blocker }

        val (lostKeep, lostAll) = blockers("lost")
        assertTrue("not certain" in lostKeep!! && "not certain" in lostAll!!)
        val (singleKeep, singleAll) = blockers("single")
        assertTrue("no separate data disk" in singleKeep!!)
        assertNull(singleAll)
        val (kubeKeep, kubeAll) = blockers("kube")
        assertTrue("docker+k3s" in kubeKeep!!)
        assertNull(kubeAll)
        assertTrue("runtime is unknown" in blockers("noconfig").first!!)
        for (runtime in listOf("containerd", "incus")) {
            profile(runtime, config = DOCKER.replace("docker", runtime))
            assertEquals(null to null, blockers(runtime))
        }
        val (extraKeep, extraAll) = blockers("extra")
        assertNull(extraKeep)
        assertTrue("foreign" in extraAll!!)

        for (name in listOf("lost", "single")) {
            val r = remove("colima/$name", preview("colima/$name").getValue(RemovalMode.KEEP_DATA))
            assertEquals(409, r.status, r.body)
        }
        assertEquals(emptyList(), deletes())
    }

    @Test
    fun `lima never deletes a data disk`() {
        val dir = limaVm("dev", listOf("own"))
        limaVm("plain", emptyList())
        val plans = preview("lima/dev")
        assertTrue("limactl disk delete" in plans.getValue(RemovalMode.EVERYTHING).blocker!!)
        val plain = preview("lima/plain")
        assertNotNull(plain.getValue(RemovalMode.KEEP_DATA).blocker)
        assertNull(plain.getValue(RemovalMode.EVERYTHING).blocker)

        assertEquals(409, remove("lima/dev", plans.getValue(RemovalMode.EVERYTHING)).status)
        onRun = { c -> if ("delete" in c) { dir.deleteRecursively(); limaVms.removeAll { "\"dev\"" in it }; ScriptedRunner.ok() } else null }
        val status = finished(remove("lima/dev", plans.getValue(RemovalMode.KEEP_DATA)))
        assertEquals(ActionState.SUCCEEDED, status.state, status.error)
        assertTrue(deletes().single().let { it[0] == "limactl" && "disk" !in it }, "${deletes()}")
        assertTrue(limaHome.resolve("_disks/own/datadisk").exists())
    }

    // ---------- cleanups ----------

    private fun cleanup(request: CleanupRequest, dryRun: Boolean) =
        call("POST", ApiRoutes.CLEANUP, ApiJson.encodeToString(CleanupRequest.serializer(), request), mapOf("dryRun" to listOf("$dryRun")))

    private fun result(r: Response): CleanupResult {
        assertEquals(200, r.status, r.body)
        return ApiJson.decodeFromString(CleanupResult.serializer(), r.body)
    }

    private fun backups(count: Int) {
        // Real archives, so the service lists them itself.
        refresh()
        repeat(count) { assertTrue(call("POST", ApiRoutes.BACKUPS, "{}").status in 200..202); Thread.sleep(5) }
    }

    private fun archives() = root.resolve("data").walkTopDown().filter { it.name.endsWith(".tar.gz") }.toList()

    @Test
    fun `a cleanup runs only with the plan of its dry run`() {
        limaVm("dev", emptyList())
        backups(7)
        assertEquals(7, archives().size)
        val dry = result(cleanup(CleanupRequest("backups", ""), dryRun = true))
        assertEquals(2, dry.items.size)
        assertEquals(7, archives().size, "a dry run deletes nothing")

        assertEquals(400, cleanup(CleanupRequest("backups", "delete"), dryRun = false).status, "no plan")
        assertEquals(400, cleanup(CleanupRequest("backups", "yes", plan = dry.plan), dryRun = false).status, "wrong word")
        backups(1)
        assertEquals(409, cleanup(CleanupRequest("backups", "delete", plan = dry.plan), dryRun = false).status, "one more backup is old now")
        assertEquals(8, archives().size, "nothing was deleted")

        val again = result(cleanup(CleanupRequest("backups", ""), dryRun = true))
        val before = archives().sumOf { it.length() }
        val done = result(cleanup(CleanupRequest("backups", "delete", plan = again.plan), dryRun = false))
        assertEquals(again.items, done.items)
        assertEquals(5, archives().size)
        assertEquals(before - archives().sumOf { it.length() }, done.hostFreedBytes, "measured, not estimated")
    }

    @Test
    fun `fstrim asks the guest first and measures the files of the vm`() {
        val dir = limaVm("dev", emptyList())
        limaVms[0] = """{"name":"dev","status":"Running","dir":"${dir.path}","sshConfigFile":"${dir.path}/ssh.config"}"""
        dir.resolve("ssh.config").writeText("Host lima-dev\n")
        refresh()
        var blocks = 100
        onRun = { c ->
            val line = c.joinToString(" ")
            when {
                "fstrim -avn" in line -> ScriptedRunner.ok("/: 0 B (dry run) trimmed on /dev/vda1\n")
                "fstrim -av" in line -> { blocks = 60; ScriptedRunner.ok("/: 1 GiB trimmed on /dev/vda1\n") }
                c[0] == "stat" && "diffdisk" in line -> ScriptedRunner.ok("$blocks\n")
                else -> null
            }
        }
        val id = "fstrim:vm:lima/dev"
        val dry = result(cleanup(CleanupRequest(id, ""), dryRun = true))
        assertEquals(100, blocks)
        val done = result(cleanup(CleanupRequest(id, "dev", plan = dry.plan), dryRun = false))
        assertEquals(40 * 512L, done.hostFreedBytes)
        assertEquals(listOf("/: 1 GiB trimmed on /dev/vda1"), done.items)

        onRun = { c -> if ("fstrim" in c.joinToString(" ")) ScriptedRunner.fail("sudo: a password is required") else null }
        assertTrue(cleanup(CleanupRequest(id, ""), dryRun = true).status >= 400, "the preview already shows that it cannot work")
    }

    @Test
    fun `volumes and unknown disks are never cleaned up`() {
        assertEquals(409, cleanup(CleanupRequest("volumes:default", "delete", plan = "x"), dryRun = false).status)
        assertEquals(404, cleanup(CleanupRequest("detached:orphan", "delete", plan = "x"), dryRun = false).status)
    }

    private companion object {
        const val DOCKER = "cpu: 2\nruntime: docker\nkubernetes:\n  enabled: false\n"
    }
}
