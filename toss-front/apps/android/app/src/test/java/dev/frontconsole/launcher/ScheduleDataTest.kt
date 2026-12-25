package dev.frontconsole.launcher

import java.time.*
import org.junit.Assert.*
import org.junit.Test

class ScheduleDataTest {
    private val zone = ZoneId.of("Asia/Seoul")
    private val date = LocalDate.of(2026, 12, 15)
    private val start = date.atStartOfDay(zone).toInstant()
    private val main = CalendarSource("test", "1", "기본", "#123456", true, true)
    private val extra = main.copy(id = "2", primary = false, selected = false)
    private val event = AgendaEvent(main, "instance", "자정", start, start.plusSeconds(86400), true)
    private val old = AccountSchedule("test", listOf(main, extra), listOf(event),
        listOf(AgendaTask("test", "list", "내 할 일", "a", "등록", date),
            AgendaTask("test", "list", "내 할 일", "b", "일반", null)),
        setOf("1"), 123, 456)

    @Test fun twoAccountsRoundTripWithoutConflatingCalendarsWithTheSameId() {
        val source = main.copy(account = "second")
        val second = AccountSchedule("second", listOf(source), listOf(event.copy(calendar = source)))
        val both = listOf(old, second)
        val restored = decodeSchedule(encodeSchedule(both, zone), zone)
        assertEquals(both, restored)
        assertEquals(listOf("second"), restored.flatMap { it.visibleEvents() }.map { it.calendar.account })
    }

    @Test fun zoneChangeDropsEventInstantsButRetainsDateOnlyTasksAndFilters() {
        val cached = encodeSchedule(listOf(old), zone)
        assertEquals(old.copy(events = emptyList(), updated = 0),
            decodeSchedule(cached, ZoneId.of("Pacific/Honolulu")).single())
    }

    @Test fun overlapTreatsMidnightEndAsExclusiveAndKeepsPointEvents() {
        assertTrue(event.overlapsDay(date, zone))
        assertFalse(event.overlapsDay(date.plusDays(1), zone))
        assertTrue(event.copy(end = start).overlapsDay(date, zone))
        assertFalse(event.overlapsDay(date.minusDays(1), zone))
        assertTrue(event.copy(start = start.minusSeconds(10)).overlapsDay(date.minusDays(1), zone))
    }

    @Test fun keepManualChoicesAndDefaultNewCalendarsToProviderSelection() {
        val new = extra.copy(id = "added")
        assertEquals(setOf("1", "added"), mergeCalendarSelection(old, listOf(main, extra, new)))
        assertEquals(setOf("2"), mergeCalendarSelection(AccountSchedule("test"), listOf(main, extra)))
        assertTrue(mergeCalendarSelection(old, listOf(extra)).isEmpty())
    }

    @Test fun nextEventAndRangeCrossYearBoundary() {
        val future = event.copy(id = "next", start = start.plusSeconds(300), end = start.plusSeconds(360))
        assertEquals(future, upcoming(listOf(event, future), start.plusSeconds(8)))
        assertEquals(event, upcoming(listOf(event, future), start.plusSeconds(360)))
        assertNull(upcoming(listOf(event), event.end))
        assertEquals(LocalDate.of(2026,12,1) to LocalDate.of(2027,2,1), calendarRange(date))
    }
}
