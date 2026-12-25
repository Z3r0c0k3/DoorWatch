package dev.frontconsole.launcher

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

internal class OpnTestApi : LabApi {
    override val origin = "https://opn.invalid"
    val tables = mutableMapOf<String, JSONObject>()
    val writes = mutableListOf<Pair<String, JSONObject>>()
    var result = "saved"
    var status = "OK\n"

    fun rows(path: String, vararg rows: JSONObject) {
        tables[path] = JSONObject().put("total", rows.size).put("rows", JSONArray(rows.toList()))
    }

    override suspend fun get(path: String, query: Map<String, String>): JSONObject {
        assertEquals(mapOf("current" to "1", "rowCount" to "-1"), query)
        return tables.getValue(path)
    }

    override suspend fun post(path: String, body: JSONObject): JSONObject {
        writes.add(path to body)
        return if (path == OP_NAT_APPLY || path == OP_DHCP_APPLY) JSONObject().put("status", status)
        else JSONObject().put("result", result)
    }

    override suspend fun put(path: String, body: JSONObject): JSONObject = error(path)
}

class OpnNatApiTest {
    private val uuid = "a00d87a2-3774-436a-a702-e4a918227191"
    private val path = "/api/firewall/d_nat/search_rule"
    private val api = OpnTestApi()
    private val draft = OpnNatForm("tcp", "8443", "192.0.2.40", "443")
    private fun rule() = JSONObject().put("uuid", uuid).put("disabled", "0").put("interface", "wan")
        .put("protocol", "tcp").put("ipprotocol", "inet").put("source.network", "any")
        .put("destination.network", "wanip").put("destination.port", "8443")
        .put("target", "192.0.2.40").put("local-port", "443")

    @Test fun newRuleDoesNotGrantAccessByDefault() = runBlocking {
        api.rows(path)
        val result = OpnNatChange(OpnNatEdit.ADD, form = draft).commit(api)
        assertNull(result.applyError)
        assertEquals(listOf("/api/firewall/d_nat/add_rule", "/api/firewall/d_nat/apply"), api.writes.map { it.first })
        val rule = api.writes.first().second.getJSONObject("rule")
        assertEquals("wanip", rule.getJSONObject("destination").getString("network"))
        assertEquals("8443", rule.getJSONObject("destination").getString("port"))
        assertEquals("443", rule.getString("local-port"))
        assertEquals("any", rule.getJSONObject("source").getString("network"))
        assertEquals("", rule.getString("pass"))
        assertEquals("rule", draft.copy(registerRule = true).json().getJSONObject("rule").getString("pass"))
    }

    @Test fun usesDisabledFlagAndDoesNotRepeatWritesAfterFailedApply() = runBlocking {
        val active = rule()
        api.rows(path, active)
        val original = opnNatRules(api).single()
        assertEquals(draft, original.simpleForm())
        api.result = "Disabled"
        api.status = "failed"
        assertNotNull(OpnNatChange(OpnNatEdit.DISABLE, original).commit(api).applyError)
        api.status = "ok"
        assertNull(opnApply(api, OP_NAT_APPLY).applyError)
        assertEquals(listOf("/api/firewall/d_nat/toggle_rule/$uuid/1", OP_NAT_APPLY, OP_NAT_APPLY),
            api.writes.map { it.first })
        active.put("disabled", "1")
        api.result = "Enabled"
        OpnNatChange(OpnNatEdit.ENABLE, opnNatRules(api).single()).commit(api)
        assertEquals("/api/firewall/d_nat/toggle_rule/$uuid/0", api.writes[3].first)
    }

    @Test fun rejectsAutomaticRulesAndChangedDeletes() = runBlocking {
        val row = rule()
        api.rows(path, row, rule().put("uuid", "automatic_1"), rule().put("nordr", true))
        val rules = opnNatRules(api)
        assertFalse(rules[1].mutable)
        assertFalse(rules[2].mutable)
        row.put("target", "192.0.2.24")
        assertTrue(runCatching { OpnNatChange(OpnNatEdit.DELETE, rules.first()).commit(api) }
            .exceptionOrNull() is LabException)
        assertTrue(api.writes.isEmpty())
    }

    @Test fun updateOnlyTouchesRepresentedFieldsAndValidationFailureStopsApply() = runBlocking {
        api.rows(path, rule().put("disabled", "1"))
        val old = opnNatRules(api).single()
        api.result = "failed"
        val update = OpnNatChange(OpnNatEdit.UPDATE, old, draft.copy(internalPort = "8080"))
        assertTrue(runCatching { update.commit(api) }.exceptionOrNull() is LabException)
        val (endpoint, body) = api.writes.single()
        assertEquals("/api/firewall/d_nat/set_rule/$uuid", endpoint)
        assertFalse(body.getJSONObject("rule").has("disabled"))
        assertEquals("8080", body.getJSONObject("rule").getString("local-port"))
    }

    @Test fun rejectsDuplicateOrInvalidRulesAndTruncatedGrid() = runBlocking {
        api.rows(path, rule())
        assertNotNull(draft.copy(target = "300.0.0.1").error())
        assertNotNull(draft.copy(source = "192.0.2.12/0").error())
        assertNotNull(draft.copy(internalPort = "0").error())
        assertNotNull(draft.copy(external = "65536").error())
        assertTrue(runCatching { OpnNatChange(OpnNatEdit.ADD, form = draft).commit(api) }
            .exceptionOrNull() is LabException)
        api.tables.getValue(path).put("total", 2)
        assertTrue(runCatching { opnNatRules(api) }.exceptionOrNull() is LabException)
        assertTrue(api.writes.isEmpty())
    }
}
