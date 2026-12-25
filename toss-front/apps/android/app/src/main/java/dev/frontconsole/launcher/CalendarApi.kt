package dev.frontconsole.launcher

import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalQueries
import javax.net.ssl.HttpsURLConnection
import org.json.JSONException
import org.json.JSONObject

internal data class CalendarSource(
    val account: String, val id: String, val label: String, val color: String,
    val primary: Boolean, val selected: Boolean
)

internal data class AgendaEvent(
    val calendar: CalendarSource, val id: String, val title: String,
    val start: Instant, val end: Instant, val allDay: Boolean
)

internal data class AgendaTask(
    val account: String, val listId: String, val listTitle: String, val id: String,
    val title: String, val due: LocalDate?
)

internal class CalendarApiException(val status: Int) : IOException("Google API HTTP $status")

// Blocking, read-only calls. Each instance belongs to one account for one refresh.
internal class CalendarApi(
    private val token: String,
    private val account: String,
    private val open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection }
) {
    fun calendars(): List<CalendarSource> = buildList {
        pages(
            "$CALENDAR/users/me/calendarList?minAccessRole=reader&maxResults=250",
            "id,summary,summaryOverride,backgroundColor,primary,selected"
        ) { item ->
            val id = item.required("id")
            val label = item.text("summaryOverride") ?: item.text("summary") ?: id
            val color = item.text("backgroundColor")?.takeIf { COLOR.matches(it) } ?: "#3182F6"
            add(CalendarSource(account, id, label, color,
                item.optBoolean("primary"), item.optBoolean("selected")))
        }
    }

    fun events(
        calendar: CalendarSource, start: LocalDate, endExclusive: LocalDate,
        zone: ZoneId = ZoneId.systemDefault()
    ): List<AgendaEvent> {
        require(calendar.account == account && start < endExclusive)
        val first = start.atStartOfDay(zone).toInstant()
        val last = endExclusive.atStartOfDay(zone).toInstant()
        // Google filters all-day events in each calendar's zone. Cover midnight in
        // any zone, then keep only occurrences overlapping the device's dates.
        val from = start.atStartOfDay(ZoneOffset.MAX).toInstant()
        val until = endExclusive.atStartOfDay(ZoneOffset.MIN).toInstant()
        val path = "$CALENDAR/calendars/${encode(calendar.id)}/events" +
            "?singleEvents=true&orderBy=startTime&showDeleted=false&maxResults=250" +
            "&timeMin=${encode(from.toString())}&timeMax=${encode(until.toString())}" +
            "&timeZone=${encode(zone.id)}"
        val events = mutableListOf<AgendaEvent>()
        pages(path, "id,summary,status,start,end") { item ->
            if (item.text("status") == "cancelled") return@pages
            val startValue = item.getJSONObject("start")
            val begin = startValue.instant(zone)
            val end = item.getJSONObject("end").instant(zone)
            if (begin >= last || end <= first && begin < first) return@pages
            events.add(AgendaEvent(calendar, item.required("id"), item.text("summary") ?: "제목 없는 일정",
                begin, end, !startValue.isNull("date")))
        }
        return events.sortedBy { it.start }
    }

    fun tasks(): List<AgendaTask> {
        val tasks = mutableListOf<AgendaTask>()
        pages("$TASKS/users/@me/lists?maxResults=1000", "id,title") { list ->
            val listId = list.required("id")
            val listTitle = list.text("title") ?: "내 할 일"
            val path = "$TASKS/lists/${encode(listId)}/tasks?maxResults=100" +
                "&showCompleted=false&showDeleted=false&showHidden=false&showAssigned=true"
            pages(path, "id,title,status,due,deleted,hidden") task@{ item ->
                if (item.optBoolean("deleted") || item.optBoolean("hidden") ||
                    item.text("status") != "needsAction") return@task
                // Tasks v1 stores a calendar date even when serialized as a timestamp.
                val due = item.text("due")?.let { LocalDate.parse(it.substringBefore('T')) }
                tasks.add(AgendaTask(account, listId, listTitle, item.required("id"),
                    item.text("title") ?: "제목 없는 할 일", due))
            }
        }
        return tasks.sortedBy { it.due ?: LocalDate.MAX }
    }

    private fun JSONObject.instant(zone: ZoneId): Instant {
        text("date")?.let { return LocalDate.parse(it).atStartOfDay(zone).toInstant() }
        val dateTime = required("dateTime").replace(COMPACT_OFFSET, "$1:$2")
        val parsed = DateTimeFormatter.ISO_DATE_TIME.parse(dateTime)
        val local = LocalDateTime.from(parsed)
        val offset = parsed.query(TemporalQueries.offset())
        if (offset != null) return local.toInstant(offset)
        return local.atZone(text("timeZone")?.let { ZoneId.of(it) } ?: zone).toInstant()
    }

    private fun pages(path: String, fields: String, consume: (JSONObject) -> Unit) {
        val base = "$path&fields=" + encode("nextPageToken,items($fields)")
        var address = base
        val seen = mutableSetOf<String>()
        try {
            while (true) {
                val result = get(URL(address))
                if (result.has("items")) {
                    val items = result.getJSONArray("items")
                    for (i in 0 until items.length()) consume(items.getJSONObject(i))
                }
                val next = result.text("nextPageToken") ?: return
                if (!seen.add(next)) throw IOException("Repeated Google API page")
                address = "$base&pageToken=${encode(next)}"
            }
        } catch (_: JSONException) {
            // A parser exception may contain the response body.
            throw IOException("Invalid Google API response")
        } catch (_: DateTimeException) {
            throw IOException("Invalid Google API date")
        }
    }

    private fun get(url: URL): JSONObject {
        val connection = open(url)
        try {
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            if (status != 200) throw CalendarApiException(status)
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
        } finally {
            connection.disconnect()
        }
    }

    private fun JSONObject.text(key: String) = (opt(key) as? String)?.takeIf { it.isNotBlank() }
    private fun JSONObject.required(key: String) = text(key) ?: throw IOException("Missing Google API field")
    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private companion object {
        const val CALENDAR = "https://www.googleapis.com/calendar/v3"
        const val TASKS = "https://tasks.googleapis.com/tasks/v1"
        val COLOR = Regex("#[0-9a-fA-F]{6}")
        val COMPACT_OFFSET = Regex("([+-][0-9]{2})([0-9]{2})$")
    }
}
