package dev.frontconsole.launcher

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class AccountSchedule(
    val name: String,
    val calendars: List<CalendarSource> = emptyList(),
    val events: List<AgendaEvent> = emptyList(),
    val tasks: List<AgendaTask> = emptyList(),
    val hidden: Set<String> = emptySet(),
    val updated: Long = 0,
    val tasksUpdated: Long = 0,
    val error: String? = null,
    val tasksError: String? = null
) {
    fun visibleEvents() = events.filterNot { it.calendar.id in hidden }
}

internal fun AgendaEvent.overlapsDay(date: LocalDate, zone: ZoneId): Boolean {
    val from = date.atStartOfDay(zone).toInstant()
    val until = date.plusDays(1).atStartOfDay(zone).toInstant()
    return start < until && (end > from || start >= from)
}

internal fun upcoming(events: List<AgendaEvent>, now: Instant): AgendaEvent? =
    events.firstOrNull { it.start >= now } ?: events.firstOrNull { it.end > now }

// Follow the provider for new calendars while keeping this account's explicit choices.
internal fun mergeCalendarSelection(old: AccountSchedule, fresh: List<CalendarSource>): Set<String> {
    val known = old.calendars.map { it.id }.toSet()
    return fresh.filter { if (it.id in known) it.id in old.hidden else !it.primary && !it.selected }
        .map { it.id }.toSet()
}

// Persist only the view data needed by the launcher. Authorization tokens never enter this format.
internal fun encodeSchedule(accounts: List<AccountSchedule>, zone: ZoneId): String {
    val profiles = JSONArray()
    for (a in accounts) {
        val sources = JSONArray()
        for (c in a.calendars) sources.put(JSONObject().put("id", c.id).put("label", c.label)
            .put("color", c.color).put("primary", c.primary).put("selected", c.selected))
        val events = JSONArray()
        for (e in a.events) events.put(JSONObject().put("source", e.calendar.id).put("id", e.id)
            .put("title", e.title).put("start", e.start.toEpochMilli()).put("end", e.end.toEpochMilli())
            .put("day", e.allDay))
        val tasks = JSONArray()
        for (t in a.tasks) tasks.put(JSONObject().put("id", t.id).put("list", t.listId)
            .put("label", t.listTitle).put("title", t.title).put("due", t.due?.toString()))
        profiles.put(JSONObject().put("name", a.name).put("calendars", sources).put("events", events)
            .put("tasks", tasks).put("hidden", JSONArray(a.hidden.toList()))
            .put("updated", a.updated).put("tasksUpdated", a.tasksUpdated))
    }
    return JSONObject().put("zone", zone.id).put("accounts", profiles).toString()
}

private fun <T> JSONObject.objects(key: String, map: (JSONObject) -> T): List<T> {
    val array = getJSONArray(key)
    return List(array.length()) { map(array.getJSONObject(it)) }
}

internal fun decodeSchedule(text: String, zone: ZoneId): List<AccountSchedule> {
    val json = JSONObject(text)
    val sameZone = zone.id == json.getString("zone")
    return json.objects("accounts") { obj ->
        val name = obj.getString("name")
        val calendars = obj.objects("calendars") {
            CalendarSource(name, it.getString("id"), it.getString("label"), it.getString("color"),
                it.getBoolean("primary"), it.getBoolean("selected"))
        }
        val byId = calendars.associateBy { it.id }
        val events = if (!sameZone) emptyList() else obj.objects("events") {
            AgendaEvent(byId.getValue(it.getString("source")), it.getString("id"), it.getString("title"),
                Instant.ofEpochMilli(it.getLong("start")), Instant.ofEpochMilli(it.getLong("end")),
                it.getBoolean("day"))
        }
        val tasks = obj.objects("tasks") {
            AgendaTask(name, it.getString("list"), it.getString("label"), it.getString("id"),
                it.getString("title"), if (it.isNull("due")) null else LocalDate.parse(it.getString("due")))
        }
        val hidden = obj.getJSONArray("hidden")
        AccountSchedule(name, calendars, events, tasks, List(hidden.length()) { hidden.getString(it) }.toSet(),
            if (sameZone) obj.getLong("updated") else 0, obj.getLong("tasksUpdated"))
    }
}
