package dev.frontconsole.launcher

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OpnDhcpApiTest {
    private val api = OpnTestApi()
    private val leases = "/api/dnsmasq/leases/search"
    private val hosts = "/api/dnsmasq/settings/search_host"
    private val mac = "02:ff:00:00:00:01"
    private fun lease() = JSONObject().put("address", "192.0.2.40").put("hwaddr", mac.uppercase())
        .put("if_descr", "LAN").put("hostname", "book").put("expire", "1712345678")
        .put("client_id", "01:$mac")

    @Test fun parsesBothVersionsAndKeepsIpv6ReadOnly() = runBlocking {
        api.rows(leases, lease().put("is_reserved", "0"), lease().put("is_reserved", "1"),
            lease().put("is_reserved", JSONArray().put("hwaddr")), lease().put("address", "2001:db8::40"))
        val rows = opnLeases(api)
        assertEquals(listOf(true, false, false, false), rows.map { it.canReserve })
        assertEquals(listOf(false, true, true, false), rows.map { it.reserved })
        assertEquals("LAN", rows.first().network)
        assertEquals(1712345678L, rows.first().expires)
        assertEquals(mac, rows.first().mac)
    }

    @Test fun reservesByMacAfterCheckingLeasesAndHosts() = runBlocking {
        api.rows(leases, lease())
        api.rows(hosts, JSONObject().put("host", "dns-only").put("ip", "192.0.2.50"))
        val form = OpnDhcpForm("192.0.2.50", mac.uppercase().replace(':', '-'), "book", opnLeases(api).single())
        assertNull(form.commit(api).applyError)
        assertEquals(listOf("/api/dnsmasq/settings/add_host", "/api/dnsmasq/service/reconfigure"),
            api.writes.map { it.first })
        val host = api.writes.first().second.getJSONObject("host")
        assertEquals(mac, host.getString("hwaddr"))
        assertEquals("192.0.2.50", host.getString("ip"))
        assertEquals("book", host.getString("host"))
    }

    @Test fun staleLeaseAnotherDeviceAndMatchingClientIdPreventWrites() = runBlocking {
        api.rows(leases, lease())
        val draft = OpnDhcpForm("192.0.2.50", mac, "book", opnLeases(api).single())
        api.rows(hosts, JSONObject().put("client_id", "01:$mac").put("ip", "192.0.2.99"))
        assertTrue(runCatching { draft.commit(api) }.exceptionOrNull() is LabException)
        api.rows(hosts)
        api.rows(leases, lease(), lease().put("address", "192.0.2.50").put("hwaddr", "02:ff:00:00:00:02"))
        assertTrue(runCatching { draft.commit(api) }.exceptionOrNull() is LabException)
        api.rows(leases)
        assertTrue(runCatching { draft.commit(api) }.exceptionOrNull() is LabException)
        assertTrue(api.writes.isEmpty())
    }

    @Test fun manualReservationRejectsInvalidInputAndMultipleAddressConflicts() = runBlocking {
        val form = OpnDhcpForm("192.0.2.40", mac, "", null)
        assertNotNull(form.copy(mac = "ff:ff:ff:ff:ff:ff").error())
        assertNotNull(form.copy(mac = "00:00:00:00:00:00").error())
        assertNotNull(form.copy(name = "-book").error())
        assertNotNull(form.copy(ip = "127.0.0.1").error())
        api.rows(leases)
        api.rows(hosts, JSONObject().put("hwaddr", "02:ff:00:00:00:02")
            .put("ip", JSONArray().put("2001:db8::40").put("192.0.2.40")))
        assertTrue(runCatching { form.commit(api) }.exceptionOrNull() is LabException)
        api.rows(hosts, JSONObject().put("hwaddr", "02:ff:00:00:00:02,$mac"))
        assertTrue(runCatching { form.commit(api) }.exceptionOrNull() is LabException)
        assertTrue(api.writes.isEmpty())
    }
}
