package dev.frontconsole.launcher

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream

class LabApiTest {
    private val pve = LabService.PVE
    private val opn = LabService.OPN

    @Test fun addressesRequireAnUnambiguousHttpsOrigin() {
        assertEquals("https://pve.lan:8006", labOrigin(pve, "PVE.lan"))
        assertEquals("https://pve.lan:443", labOrigin(pve, "https://pve.lan:443/"))
        assertEquals("https://firewall.lan", labOrigin(opn, "https://firewall.lan:443/"))
        assertEquals("https://[2001:db8::1]:8006", labOrigin(pve, "[2001:db8::1]"))
        for (bad in listOf("","http://lab","host:","host:0","server:65536",
            "host/other", "name@host", "https://a?url=b", "host#fragment", "srv%2flocal", "https://a\\b")) {
            assertThrows(LabException::class.java) { labOrigin(pve, bad) }
        }
    }

    @Test fun authorizationIsSeparateFromConsoleAndApiUrls() {
        val vm = LabProfile(pve,"https://host:8006","lab@pve!front","sample","")
        val fw = LabProfile(opn,"https://fw","key","secret","")
        assertEquals("PVEAPIToken=lab@pve!front=sample", vm.authorization())
        assertEquals("Basic a2V5OnNlY3JldA==", fw.authorization())
        assertFalse(vm.toString().contains("sample"))
        val url = labUrl(pve,vm.origin,"/api2/json/nodes/pve/tasks/UPID:abc:lab@pve!front:/status",mapOf("a" to "b&x=3"))
        assertEquals("a=b%26x%3D3",url.query)
        assertFalse(url.toString().contains("sample"))
        listOf("/api/test", "/api2/json/../status","/api2/json/test?url=x","//host/a","/api2/json/a%2Fb").forEach {
            assertThrows(LabException::class.java) { labUrl(pve,vm.origin,it,emptyMap()) }
        }
        assertThrows(LabException::class.java) { LabProfile(opn,"https://fw","key","bad\r\nHeader","") }
        assertThrows(LabException::class.java) { LabProfile(pve,"https://host:8006","root@pam","sample","") }
    }

    @Test fun savedSecretCannotMoveAcrossEndpointsCertificatesOrIdentities() {
        val saved = LabProfile(opn,"https://fw","test","secret","")
        assertEquals(saved.authorization(), labDraft(opn, "fw","","","",saved).authorization())
        for ((url, id, pin) in listOf(Triple("other","",""),Triple("fw","other",""),Triple("fw","","ab".repeat(32)))) {
            assertThrows(LabException::class.java) { labDraft(opn,url,id,"",pin,saved) }
        }
        assertEquals("0a".repeat(32),labPin(List(32) { "0A" }.joinToString(":")))
        for (bad in listOf("xyz","ab".repeat(31),":","gg".repeat(32)))
            assertThrows(LabException::class.java) { labPin(bad) }
    }

    @Test fun parsesOnlyTheOpnsenseCredentialFile() {
        assertEquals("k+/=" to "v==", opnKeyFile("\uFEFFkey=k+/=\r\nsecret=v==\r\n"))
        for (invalid in listOf("secret=x","key=1\nkey=2\nsecret=3","key=a\nsecret=b\nurl=c"))
            assertThrows(LabException::class.java) { opnKeyFile(invalid) }
    }

    @Test fun handlesArrayAndObjectBodiesAndBounds() {
        assertEquals(1,labJson("""[{"act":"pass"}]""").getJSONArray("rows").length())
        assertTrue(labJson("""{"data":null}""").isNull("data"))
        assertThrows(LabException::class.java) { labBytes(ByteArrayInputStream(ByteArray(9)), 8) }
        assertEquals(8,labBytes(ByteArrayInputStream(ByteArray(8)),8).size)
    }

    @Test fun streamDataIsFramedWithoutHeartbeats() = runBlocking {
        val events = mutableListOf<String>()
        labEvents(": ping\r\n\r\nevent: stat\ndata: one\ndata: two\n\ndata:three\r\n\r\ndata: partial"
            .reader().buffered()) { events.add(it) }
        assertEquals(listOf("one\ntwo","three"),events)
    }

    @Test fun errorsDoNotLeakRequestBodyOrSuppressCancellation() {
        assertFalse(IllegalArgumentException("sample secret").labMessage().contains("sample"))
        assertThrows(CancellationException::class.java) { CancellationException().labMessage() }
    }
}
