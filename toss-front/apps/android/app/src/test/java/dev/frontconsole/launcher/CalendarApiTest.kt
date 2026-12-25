package dev.frontconsole.launcher

import java.io.IOException
import java.net.URL
import java.security.cert.Certificate
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.net.ssl.HttpsURLConnection
import org.junit.Assert.*
import org.junit.Test

class CalendarApiTest {
    private val source = CalendarSource("work", "a+b/가@example.org", "업무", "#abcdef", true, true)
    private val seoul = ZoneId.of("Asia/Seoul")
    private val day = LocalDate.of(2026, 12, 15)
    private val requests = mutableListOf<Response>()

    private class Response(url: URL, val code: Int, val body: String) : HttpsURLConnection(url) {
        var closed = false
        override fun connect() {}
        override fun disconnect() { closed = true }
        override fun getResponseCode() = code
        override fun getInputStream() = body.byteInputStream()
        override fun usingProxy() = false
        override fun getCipherSuite() = ""
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }

    private fun client(vararg bodies: String, status: Int = 200): CalendarApi {
        val responses = bodies.iterator()
        return CalendarApi("sample-token", source.account) { address ->
            Response(address, status, responses.next()).also { requests.add(it) }
        }
    }

    @Test fun calendarPagesPreserveAccountLabelsColorAndSelectionWithoutExposingToken() {
        val api = client(
            """{"nextPageToken":"a+=/#"}""",
            """{"items":[
                {"id":"a+b/가@example.org","primary":true,"selected":true,"backgroundColor":"#abcdef",
                 "summary":"Primary","summaryOverride":"업무"},
                {"id":"b","summary":"공유","backgroundColor":"invalid"}
            ]}"""
        )
        val calendars = api.calendars()
        assertEquals(listOf(source, CalendarSource("work", "b", "공유", "#3182F6", false, false)), calendars)
        assertEquals(2, requests.size)
        assertTrue(requests.last().url.query.contains("pageToken=a%2B%3D%2F%23"))
        for (call in requests) {
            assertEquals("https", call.url.protocol)
            assertEquals("www.googleapis.com", call.url.host)
            assertEquals("/calendar/v3/users/me/calendarList", call.url.path)
            assertEquals("GET", call.requestMethod)
            assertFalse(call.url.toString().contains("sample-token"))
            assertEquals("Bearer sample-token", call.getRequestProperty("Authorization"))
            assertFalse(call.instanceFollowRedirects)
            assertFalse(call.useCaches)
            assertTrue(call.connectTimeout > 0 && call.readTimeout > 0)
            assertTrue(call.closed)
        }
    }

    @Test fun expandedEventsIncludeMovedInstancesAndRespectLocalHalfOpenDay() {
        val api = client(
            """{"nextPageToken":"next","items":[
                {"id":"meeting_1","status":"cancelled"},
                {"id":"meeting_2","summary":"변경된 회의",
                 "start":{"dateTime":"2026-12-14T23:00:00-0800"},
                 "end":{"dateTime":"2026-12-15T08:00:00Z"}},
                {"id":"before","start":{"date":"2026-12-14"},"end":{"date":"2026-12-15"}},
                {"id":"after","start":{"date":"2026-12-16"},"end":{"date":"2026-12-17"}}
            ]}""",
            """{"items":[
                {"id":"trip","start":{"date":"2026-12-14"},"end":{"date":"2026-12-16"}},
                {"id":"meeting_3","start":{"dateTime":"2026-12-15T09:45:00","timeZone":"Asia/Tokyo"},
                 "end":{"dateTime":"2026-12-15T10:00:00+09:00"}}
            ]}"""
        )
        val events = api.events(source, day, day.plusDays(1), seoul)
        assertEquals(listOf("trip","meeting_3","meeting_2"), events.map { it.id })
        assertTrue(events.first().allDay)
        assertEquals(Instant.parse("2026-12-13T15:00:00Z"), events.first().start)
        assertEquals(Instant.parse("2026-12-15T15:00:00Z"), events.first().end)
        assertFalse(events[1].allDay)
        assertEquals(Instant.parse("2026-12-15T00:45:00Z"), events[1].start)
        assertEquals(Instant.parse("2026-12-15T07:00:00Z"), events[2].start)
        assertEquals("변경된 회의", events[2].title)
        assertEquals(source, events[2].calendar)
        for (call in requests) {
            assertEquals("/calendar/v3/calendars/a%2Bb%2F%EA%B0%80%40example.org/events", call.url.path)
            assertTrue(call.url.query.contains("singleEvents=true"))
            assertTrue(call.url.query.contains("timeZone=Asia%2FSeoul"))
        }
    }

    @Test fun allDayDatesFollowLocalMidnightAcrossDaylightSaving() {
        val api = client("""{"items":[
            {"id":"one","start":{"date":"2026-03-08"},"end":{"date":"2026-03-09"}}
        ]}""")
        val sunday = LocalDate.of(2026, 3, 8)
        val event = api.events(source, sunday, sunday.plusDays(1), ZoneId.of("America/New_York")).single()
        assertEquals(23 * 3600L, event.end.epochSecond - event.start.epochSecond)
    }

    @Test fun taskListsAndTasksAreBothPagedAndDatesAreNeverTimeZoneConverted() {
        val api = client(
            """{"items":[{"id":"x/y","title":"업무"}],"nextPageToken":"lists"}""",
            """{"items":[
                {"id":"old","status":"completed"},
                {"id":"hidden","status":"needsAction","hidden":true},
                {"id":"removed","status":"needsAction","deleted":true},
                {"id":"someday","title":"나중에","status":"needsAction"}
            ],"nextPageToken":"more"}""",
            """{"items":[
                {"id":"draft","title":"초안","status":"needsAction","due":"2026-12-15T23:15:00-08:00"}
            ]}""",
            """{"items":[{"id":"y","title":"개인"}]}""",
            """{"items":[
                {"id":"draft","title":"운동","status":"needsAction","due":"2026-12-14T00:00:00Z"}
            ]}"""
        )
        assertEquals(listOf(
            AgendaTask("work","y","개인","draft","운동",day.minusDays(1)),
            AgendaTask("work","x/y","업무","draft","초안",day),
            AgendaTask("work","x/y","업무","someday","나중에",null)
        ), api.tasks())
        assertTrue(requests.all { it.url.host == "tasks.googleapis.com" })
        assertEquals("/tasks/v1/users/@me/lists", requests.first().url.path)
        assertEquals("/tasks/v1/lists/x%2Fy/tasks", requests[1].url.path)
        assertTrue(requests[1].url.query.contains("showCompleted=false"))
        assertTrue(requests[2].url.query.contains("pageToken=more"))
        assertTrue(requests[3].url.query.contains("pageToken=lists"))
    }

    @Test fun errorStatusSurvivesWithoutPrivateResponseBody() {
        for (status in listOf(302, 401, 403, 429, 503)) {
            val error = assertThrows(CalendarApiException::class.java) {
                client("private", status = status).calendars()
            }
            assertEquals(status, error.status)
            assertFalse(error.message.orEmpty().contains("private"))
            assertTrue(requests.last().closed)
        }
    }

    @Test fun rejectsRepeatedPageTokensAndMalformedPagesInsteadOfCachingPartialResults() {
        val loop = """{"nextPageToken":"same"}"""
        assertThrows(IOException::class.java) { client(loop, loop).calendars() }
        val failure = assertThrows(IOException::class.java) { client("private").calendars() }
        assertFalse(failure.message.orEmpty().contains("private"))
    }

    @Test fun cannotMixCalendarWithAnotherAccountsCredential() {
        assertThrows(IllegalArgumentException::class.java) {
            client().events(source.copy(account = "personal"), day, day.plusDays(1), seoul)
        }
        assertTrue(requests.isEmpty())
    }
}
