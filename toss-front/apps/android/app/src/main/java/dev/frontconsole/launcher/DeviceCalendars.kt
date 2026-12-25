package dev.frontconsole.launcher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Instances
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

// Blocking, opt-in alternative to OAuth for calendars already synced to Android.
internal fun deviceCalendarEvents(
    context: Context, start: LocalDate, endExclusive: LocalDate, zone: ZoneId
): Pair<List<CalendarSource>, List<AgendaEvent>> {
    require(start < endExclusive)
    if (context.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
        throw SecurityException("READ_CALENDAR required")
    }
    val resolver = context.contentResolver
    val sources = linkedMapOf<Long, CalendarSource>()
    val columns = arrayOf(Calendars._ID, Calendars.ACCOUNT_NAME, Calendars.ACCOUNT_TYPE,
        Calendars.CALENDAR_DISPLAY_NAME, Calendars.CALENDAR_COLOR, Calendars.IS_PRIMARY)
    val calendars = resolver.query(Calendars.CONTENT_URI, columns,
        "${Calendars.VISIBLE}=1 AND ${Calendars.DELETED}=0", null, null)
        ?: throw IOException("Calendar provider unavailable")
    calendars.use { rows ->
        while (rows.moveToNext()) {
            val id = rows.getLong(0)
            val account = if (rows.getString(2) == CalendarContract.ACCOUNT_TYPE_LOCAL) "이 기기"
                else rows.getString(1)?.takeIf { it.isNotBlank() } ?: "기기 캘린더"
            val label = rows.getString(3)?.takeIf { it.isNotBlank() } ?: "캘린더 $id"
            val color = if (rows.isNull(4)) "#3182F6"
                else String.format(Locale.ROOT, "#%06X", rows.getInt(4) and 0xffffff)
            sources[id] = CalendarSource(account, "device:$id", label, color,
                primary = rows.getInt(5) == 1, selected = true)
        }
    }
    if (sources.isEmpty()) return emptyList<CalendarSource>() to emptyList()

    val first = start.atStartOfDay(zone).toInstant()
    val last = endExclusive.atStartOfDay(zone).toInstant()
    // Instances expands recurrence. All-day midnight timestamps encode a UTC
    // calendar date, so include both UTC and device boundaries in this query.
    val from = minOf(first, start.atStartOfDay(ZoneOffset.UTC).toInstant())
    val until = maxOf(last, endExclusive.atStartOfDay(ZoneOffset.UTC).toInstant())
    val projection = arrayOf(Instances.CALENDAR_ID, Instances.EVENT_ID, Instances.TITLE,
        Instances.ALL_DAY, Instances.BEGIN, Instances.END, Instances.STATUS, Instances.SELF_ATTENDEE_STATUS)
    val instances = Instances.query(resolver, projection, from.toEpochMilli(), until.toEpochMilli())
        ?: throw IOException("Calendar instances unavailable")
    val events = mutableListOf<AgendaEvent>()
    instances.use { rows ->
        while (rows.moveToNext()) {
            val calendar = sources[rows.getLong(0)] ?: continue
            if (rows.getInt(6) == Instances.STATUS_CANCELED ||
                rows.getInt(7) == Attendees.ATTENDEE_STATUS_DECLINED) continue
            val allDay = rows.getInt(3) == 1
            fun instant(index: Int): Instant {
                val utc = Instant.ofEpochMilli(rows.getLong(index))
                if (!allDay) return utc
                return utc.atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(zone).toInstant()
            }
            val begin = instant(4)
            val end = instant(5)
            if (begin >= last || end <= first && begin < first) continue
            val id = "device:${rows.getLong(1)}:${rows.getLong(4)}"
            val title = rows.getString(2)?.takeIf { it.isNotBlank() } ?: "제목 없는 일정"
            events.add(AgendaEvent(calendar, id, title, begin, end, allDay))
        }
    }
    return sources.values.toList() to events.sortedBy { it.start }
}
