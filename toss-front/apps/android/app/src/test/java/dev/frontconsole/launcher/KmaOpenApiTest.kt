package dev.frontconsole.launcher

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.LocalDateTime

class KmaOpenApiTest {
    private fun observation(pty: Int = 0, t1h: String = "9.8") = kmaItems(200,
        """{"response":{"header":{"resultCode":"00"},"body":{"items":{"item":[
            {"category":"T1H","obsrValue":"$t1h"},{"category":"PTY","obsrValue":"$pty"}
        ]}}}}""")

    private fun row(hour: String, field: String, value: Any, date: String = "20260101") =
        JSONObject().put("fcstDate", date).put("fcstTime", hour).put("category", field).put("fcstValue", value)

    @Test fun plainAndEncodedFormsAreEncodedExactlyOnceAndRejectBadInput() {
        val encoded = "example%2B%2F%3D"
        assertEquals(encoded, encodeKmaKey(" example+/= "))
        assertEquals(encoded, encodeKmaKey(encoded))
        for (key in listOf("  ", "%", "key&nx=5", "%0A", "a%26b")) {
            val error = assertThrows(KmaKeyException::class.java) { encodeKmaKey(key) }
            assertNull(error.message)
            assertNull(error.cause)
        }
    }

    @Test fun distinguishesAccessDenialsFromQuotaAndServiceFailures() {
        assertThrows(KmaKeyException::class.java) { kmaItems(401, "Unauthorized") }
        assertThrows(KmaKeyException::class.java) { kmaItems(403, "") }
        assertThrows(KmaKeyException::class.java) {
            kmaItems(200, "<cmmMsgHeader><returnReasonCode>30</returnReasonCode></cmmMsgHeader>")
        }
        for (code in listOf(20, 31)) assertThrows(KmaKeyException::class.java) {
            kmaItems(200, """{"response":{"header":{"resultCode":"$code"}}}""")
        }
        for ((status, body) in listOf(503 to "failure", 302 to "", 429 to "", 200 to "not JSON",
            403 to "<returnReasonCode>22</returnReasonCode>")) {
            val error = assertThrows(IOException::class.java) { kmaItems(status, body) }
            assertFalse(error is KmaKeyException)
            assertNull(error.message)
        }
    }

    @Test fun immediatelyAfterMidnightUsesPriorYearButOnlyForecastsToday() {
        val now = LocalDateTime.of(2026, 1, 1, 0, 5)
        val result = readKmaForecast(now) { service, base ->
            assertEquals(LocalDateTime.of(2025, 12, 31, 23, 0), base)
            if (service == "getUltraSrtNcst") observation() else listOf(
                row("2300", "PTY", 3, "20251231"), row("0000", "SKY", "3"),
                row("0000", "POP", "15"), row("0700", "PTY", "1"), row("0700", "POP", 60),
                row("0600", "TMN", "-2.1"), row("1500", "TMX", "16.8"),
                row("0000", "POP", "100", "20260102"), row("0000", "PTY", 3, "20260102"))
        }
        assertTrue(result.usable(now))
        assertEquals(WeatherSource.DATA_GO_KR, result.source)
        assertFalse(result.daylight)
        assertEquals(Sky.MOSTLY, result.sky)
        assertEquals(10, result.temperature)
        assertEquals(-2, result.low)
        assertEquals(17, result.high)
        assertEquals(60, result.chance)
        assertEquals("오늘은 비가 올 것 같아요", result.message)
    }

    @Test fun delayedReportRetriesAndOnlyUsesMorningTemperaturesToFillGaps() {
        val calls = mutableListOf<Pair<String, Int>>()
        val result = readKmaForecast(LocalDateTime.of(2026, 1, 1, 11, 21)) { service, base ->
            calls += service to base.hour
            when {
                service == "getUltraSrtNcst" && base.hour == 11 ->
                    kmaItems(200, """{"response":{"header":{"resultCode":"03"}}}""")
                service == "getUltraSrtNcst" -> observation()
                base.hour == 2 -> listOf(row("0600", "TMN", 4), row("1500", "TMX", 15), row("1200", "POP", 95))
                else -> listOf(row("1000", "POP", 100), row("1000", "PTY", 3),
                    row("1200", "SKY", 4), row("1200", "PTY", 4), row("1200", "POP", 30),
                    row("1500", "TMX", 16), row("1700", "POP", -999))
            }
        }
        assertEquals(listOf("getUltraSrtNcst" to 11, "getUltraSrtNcst" to 10,
            "getVilageFcst" to 11, "getVilageFcst" to 2), calls)
        assertTrue(result.daylight)
        assertEquals(4, result.low)
        assertEquals(16, result.high)
        assertEquals(30, result.chance)
        assertEquals("오늘은 소나기가 올 수 있어요", result.message)
    }

    @Test fun finalHourAvoidsTomorrowOnlyRunAndAllowsUnavailableDailyValues() {
        val result = readKmaForecast(LocalDateTime.of(2026, 1, 1, 23, 55)) { service, base ->
            when {
                service == "getUltraSrtNcst" -> observation(6, "-0.6")
                base.hour == 2 -> throw IOException()
                else -> {
                    assertEquals(20, base.hour)
                    listOf(row("2300", "SKY", 1), row("2300", "TMX", -999),
                        row("0000", "POP", 100, "20260102"))
                }
            }
        }
        assertEquals(Sky.MIXED, result.sky)
        assertNull(result.low)
        assertNull(result.high)
        assertNull(result.chance)
        assertEquals(-1, result.temperature)
    }

    @Test fun missingObservationIsNotAnExtremeTemperature() {
        assertThrows(IOException::class.java) {
            readKmaForecast(LocalDateTime.of(2026, 1, 1, 2, 8)) { _, _ -> observation(t1h = "-999") }
        }
    }
}
