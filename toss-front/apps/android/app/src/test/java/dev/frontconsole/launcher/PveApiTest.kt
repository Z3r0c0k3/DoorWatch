package dev.frontconsole.launcher

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PveApiTest {
    private class Fake : LabApi {
        override val origin = "https://pve.example.invalid:8006"
        val seen = mutableListOf<String>()
        val writes = mutableListOf<JSONObject>()
        val rows = JSONArray()
        val current = JSONObject().put("status", "running")
        val config = JSONObject().put("digest", "c".repeat(40)).put("memory", "current=2048")
            .put("cores", 2).put("sockets", 2)
        var taskId = "UPID:lab-1:00001111:11111111:99999999:qmreboot:100:admin@pve!portal:"
        var outcome = "OK"
        init {
            rows.put(JSONObject().put("type", "node").put("node", "lab-1").put("status", "online"))
            rows.put(JSONObject().put("type", "lxc").put("node", "lab-1").put("vmid", 201).put("status", "stopped"))
            rows.put(JSONObject().put("type", "qemu").put("node", "lab-1").put("vmid", "100")
                .put("name", "파일 & VM?").put("status", "running").put("cpu", 0.125).put("maxcpu", 4)
                .put("mem", 1_073_741_824L).put("maxmem", 8_589_934_592L).put("uptime", 999))
        }
        override suspend fun get(path: String, query: Map<String, String>): JSONObject {
            seen.add("GET $path")
            val result: Any = when {
                path == "/api2/json/cluster/resources" -> rows
                path.endsWith("/config") -> config
                path.endsWith("/status/current") -> current
                path == "/api2/json/nodes/lab-1/tasks/$taskId/status" ->
                    JSONObject().put("status", "stopped").put("exitstatus", outcome)
                else -> error("unexpected endpoint")
            }
            return JSONObject().put("data", result)
        }
        override suspend fun post(path: String, body: JSONObject): JSONObject {
            seen.add("POST $path")
            writes.add(body)
            return JSONObject().put("data", taskId)
        }
        override suspend fun put(path: String, body: JSONObject): JSONObject {
            seen.add("PUT $path")
            writes.add(body)
            return JSONObject().put("data", JSONObject.NULL)
        }
    }

    @Test fun inventoryHandlesNodesVmCtAndUnsafeRows() = runBlocking {
        val api = Fake()
        api.rows.put(JSONObject().put("type", "storage").put("node", "lab-1"))
        api.rows.put(JSONObject().put("type", "qemu").put("node", "../node").put("vmid", 108))
        api.rows.put(JSONObject().put("type", "qemu").put("node", "lab-1").put("vmid", "109/stop"))
        val cluster = pveCluster(api)
        assertTrue(cluster.nodes.single().online)
        val (vm, ct) = cluster.guests
        assertEquals(2, cluster.guests.size)
        assertEquals("lab-1/qemu/100", vm.key)
        assertEquals(8_589_934_592L, vm.maxMemory)
        assertTrue(vm.running)
        assertNull(ct.memory)
        assertTrue(ct.allows(PvePower.START))
        assertTrue(pveCheck(api).contains("VM 1대 · CT 1대"))
        assertTrue(api.writes.isEmpty())
    }

    @Test fun webViewerUrlsSeparateConsoleLoginFromApi() {
        val api = Fake()
        val (vm, ct) = runBlocking { pveCluster(api) }.guests
        assertEquals(api.origin + "/?console=kvm&novnc=1&resize=scale&vmid=100&node=lab-1&vmname=%ED%8C%8C%EC%9D%BC%20%26%20VM%3F",
            vm.consoleUrl(api.origin))
        assertTrue(vm.consoleUrl(api.origin, serial = true).contains("console=kvm&xtermjs=1&vmid=100&node=lab-1"))
        assertTrue(ct.consoleUrl(api.origin).contains("console=lxc&xtermjs=1&vmid=201&node=lab-1"))
        for (bad in listOf("https://user:pass@pve", "https://pve/?x=y", "http://host", "file:///tmp")) {
            assertThrows(IllegalArgumentException::class.java) { vm.consoleUrl(bad) }
        }
    }

    @Test fun powerChecksLiveStateAndWaitsForTask() = runBlocking {
        val api = Fake()
        val vm = pveCluster(api).guests.first()
        val result = pvePower(api, vm, PvePower.REBOOT)
        assertEquals(listOf("GET ${vm.base}/status/current", "POST ${vm.base}/status/reboot",
            "GET /api2/json/nodes/lab-1/tasks/${api.taskId}/status"), api.seen.takeLast(3))
        assertEquals(0, api.writes.single().length())
        assertTrue(result.contains("끝났어요"))
    }

    @Test fun wrongStateTemplateLockedAndOtherTargetNeverModifyPower() {
        val api = Fake()
        val vm = runBlocking { pveCluster(api) }.guests.first()
        for (guest in listOf(vm.copy(locked = true), vm.copy(template = true), vm.copy(status = "stopped"))) {
            assertThrows(LabException::class.java) { runBlocking { pvePower(api, guest, PvePower.STOP) } }
        }
        api.current.put("name", "replacement")
        assertThrows(LabException::class.java) { runBlocking { pvePower(api, vm, PvePower.REBOOT) } }
        api.current.remove("name")
        api.current.put("status", "stopped")
        assertThrows(LabException::class.java) { runBlocking { pvePower(api, vm, PvePower.SHUTDOWN) } }
        assertTrue(api.writes.isEmpty())
    }

    @Test fun malformedOrFailedTaskNeverClaimsSuccessOrReplays() {
        val api = Fake()
        val vm = runBlocking { pveCluster(api) }.guests.first()
        api.outcome = "failure"
        assertThrows(LabException::class.java) { runBlocking { pvePower(api, vm, PvePower.REBOOT) } }
        assertEquals(1, api.writes.size)
        api.taskId = "UPID:lab-1:../../:"
        val message = runBlocking { pvePower(api, vm, PvePower.SHUTDOWN) }
        assertTrue(message.contains("작업 내역"))
        assertEquals(2, api.writes.size)
        assertTrue(api.seen.none { ".." in it })
    }

    @Test fun vmChangesUseDigestAndUnchangedOptionsAreOmitted() {
        val api = Fake()
        val vm = runBlocking { pveCluster(api) }.guests.first()
        api.config.put("balloon", 1024).put("vcpus", 4)
        val config = runBlocking { pveConfig(api, vm) }
        assertEquals(2048, config.memory)
        assertEquals(2, config.sockets)
        assertThrows(LabException::class.java) { config.changes("1", "1024") }
        assertThrows(LabException::class.java) { config.changes("2", "256") }
        assertThrows(LabException::class.java) { config.changes("2", "2048") }
        assertThrows(LabException::class.java) { config.changes("", "4096") }
        runBlocking { pveUpdate(api, config, "2", "4096") }
        assertTrue("POST ${vm.base}/config" in api.seen)
        val sent = api.writes.single()
        assertEquals("c".repeat(40), sent.getString("digest"))
        assertEquals(4096, sent.getInt("memory"))
        assertEquals(2, sent.length())
    }

    @Test fun ctConfigUsesPutAndCanRemoveCoreLimit() = runBlocking {
        val api = Fake()
        api.config.put("memory", 512).remove("sockets")
        val ct = pveCluster(api).guests.last()
        val config = pveConfig(api, ct)
        pveUpdate(api, config, "", "1024")
        assertEquals("PUT ${ct.base}/config", api.seen.last())
        assertEquals("cores", api.writes.single().getString("delete"))
        assertEquals("c".repeat(40), api.writes.single().getString("digest"))
        assertEquals(1024, api.writes.single().getInt("memory"))
        api.current.put("status", "stopped")
        pvePower(api, ct, PvePower.START)
        assertTrue("POST ${ct.base}/status/start" in api.seen)
    }

    @Test fun missingDigestCannotOverwriteChanges() {
        val api = Fake()
        val vm = runBlocking { pveCluster(api) }.guests.first()
        api.config.remove("digest")
        assertThrows(LabException::class.java) { runBlocking { pveConfig(api, vm) } }
        assertTrue(api.writes.isEmpty())
    }
}
