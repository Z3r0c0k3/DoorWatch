package dev.frontconsole.launcher

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OpnStatusTest {
    private class Fake : LabApi {
        override val origin = "https://opn.example.invalid"
        var info = """{"name":"gw.lab","versions":["OPNsense 26.1-amd64","FreeBSD"]}"""
        var snapshot = """[{"__digest__":"b","action":"block"},{"__digest__":"a","action":"pass"}]"""
        override suspend fun get(path: String, query: Map<String, String>): JSONObject = when (path) {
            "/api/diagnostics/system/system_information" -> {
                assertTrue(query.isEmpty())
                labJson(info)
            }
            "/api/diagnostics/firewall/log" -> {
                assertEquals(mapOf("limit" to "100"), query)
                labJson(snapshot)
            }
            else -> error("Unexpected GET")
        }
        override suspend fun stream(path: String, onEvent: suspend (String) -> Unit) {
            assertEquals("/api/diagnostics/firewall/stream_log", path)
            onEvent("")
            onEvent("""{"__digest__":"b","action":"block"}""")
            onEvent("""{"__digest__":"c","action":"reject"}""")
        }
        override suspend fun post(path: String, body: JSONObject): JSONObject = error("Unexpected POST")
        override suspend fun put(path: String, body: JSONObject): JSONObject = error("Unexpected PUT")
    }

    @Test fun probeValidatesTheSystemInfoResponse() {
        val fake = Fake()
        assertEquals("gw.lab · OPNsense 26.1-amd64", runBlocking { opnCheck(fake) })
        fake.info = """{"result":"failed"}"""
        assertThrows(LabException::class.java) { runBlocking { opnCheck(fake) } }
    }

    @Test fun gaugesDistinguishZeroFromMissingOrInvalidReadings() {
        assertEquals(0, OpnStatusData.cpu(JSONObject("""{"total":0,"idle":100}""")))
        assertEquals(62, OpnStatusData.cpu(JSONObject("""{"idle":"38"}""")))
        assertEquals(100, OpnStatusData.cpu(JSONObject("""{"total":101}""")))
        assertNull(OpnStatusData.cpu(JSONObject("""{"total":-5}""")))
        assertNull(OpnStatusData.cpu(JSONObject()))
        val raw = JSONObject("""{"memory":{"total":"8589934592","used":5368709120}}""")
        val memory = requireNotNull(OpnStatusData.memory(raw))
        assertEquals(63, memory.percent)
        assertEquals("5.0 / 8.0 GiB", memory.sizes)
        val formatted = JSONObject("""{"memory":{"total_frmt":"8192","used_frmt":"5120"}}""")
        assertEquals(memory, OpnStatusData.memory(formatted))
        assertNull(OpnStatusData.memory(JSONObject("""{"memory":{"total":0,"used":0}}""")))
        assertNull(OpnStatusData.memory(JSONObject("""{"memory":{"total":100,"used":"N/A"}}""")))
        assertNull(OpnStatusData.memory(JSONObject("""{"memory":{"total":100,"used":101}}""")))
    }

    @Test fun statusIncludesAlternativeDefaultRouteAndHidesLanAddresses() {
        val gateways = OpnStatusData.gateways(JSONObject("""{"rows":[
            {"name":"backup","interface":"wan","upstream":true,"monitor_disable":"1","loss":"~"},
            {"name":"main","interface":"opt1","gateway":"203.0.113.1","defaultgw":true,
             "status":"Online","delay":"2 ms","loss":"0%"},
            {"name":"old","interface":"opt2","upstream":true,"disabled":"1"}
        ]}"""))
        assertEquals(listOf("main", "backup"), gateways.map { it.name })
        assertEquals("2 ms", gateways.first().delay)
        assertEquals("0%", gateways.first().loss)
        assertEquals("모니터링 꺼짐", gateways.last().status)
        assertEquals("", gateways.last().loss)
        val interfaces = JSONObject("""{"rows":[
            {"identifier":"wan","status":"up","addr4":"100.64.0.7/24","link_type":"dhcp"},
            {"identifier":"opt1","description":"ISP","ipv4":[{"ipaddr":"203.0.113.2/24"}],
             "addr6":"2001:db8::a/64","media":"1000baseT"},
            {"identifier":"opt2","addr4":"192.168.0.1/24"},
            {"identifier":"lan","addr4":"10.0.0.1/24"}
        ]}""")
        val wan = OpnStatusData.wan(interfaces, gateways)
        assertEquals(listOf("WAN", "ISP"), wan.map { it.name })
        assertTrue(wan.first().behindNat)
        assertEquals("DHCP", wan.first().link)
        assertFalse(wan.last().behindNat)
        assertEquals("203.0.113.2/24", wan.last().ipv4)
        assertEquals("2001:db8::a/64", wan.last().ipv6)
        assertEquals("WAN", OpnStatusData.wan(interfaces, emptyList()).single().name)
    }

    @Test fun logsFormatEndpointsAndFilterByRuleProtocolOrAction() {
        val row = JSONObject("""{"__timestamp__":"2026-01-02T03:04:05.200","action":"pass","dir":"in",
            "interface":"igb1","protoname":"tcp","src":"2001:db8::22","srcport":"51800",
            "dst":"2001:db8::3","dstport":443,"label":"lab HTTPS"}""")
        val entry = requireNotNull(opnLog(row))
        assertEquals("2026-01-02 03:04:05", entry.time)
        assertEquals("[2001:db8::22]:51800", entry.source)
        assertEquals("[2001:db8::3]:443", entry.destination)
        assertTrue(entry.matches("허용", "https"))
        assertTrue(entry.matches("전체", "TCP"))
        assertTrue(entry.matches("전체", "443"))
        assertFalse(entry.matches("차단", "443"))
        val other = requireNotNull(opnLog(row.put("action", "rdr").put("dst", "192.0.2.3")))
        assertEquals("192.0.2.3:443", other.destination)
        assertNotEquals(entry.id, other.id)
        assertTrue(other.matches("기타", "igB1"))
        assertNull(opnLog(JSONObject()))
    }

    @Test fun replayAndReconnectNeverDuplicateOrReorderExistingEvents() = runBlocking {
        val api = Fake()
        val window = OpnLogWindow(3)
        window.merge(opnRecentLogs(api))
        assertEquals(listOf("b", "a"), window.latest().map { it.id })
        var connected = false
        opnWatchLogs(api, { connected = true }) { window.merge(listOf(it)) }
        assertTrue(connected)
        assertTrue(window.latest().first().matches("차단", ""))
        assertEquals(listOf("c", "b", "a"), window.latest().map { it.id })
        api.snapshot = """[{"__digest__":"d","action":"pass"},{"__digest__":"b","action":"block"}]"""
        window.merge(opnRecentLogs(api))
        assertEquals(listOf("d", "c", "b"), window.latest().map { it.id })
    }

    @Test fun malformedResultsAreNotReportedAsEmptyLogs() {
        val api = Fake()
        api.snapshot = "[]"
        assertTrue(runBlocking { opnRecentLogs(api) }.isEmpty())
        for (bad in listOf("{}", "[null]", """[{"error":"unknown"}]""")) {
            api.snapshot = bad
            assertThrows(LabException::class.java) { runBlocking { opnRecentLogs(api) } }
        }
    }
}
