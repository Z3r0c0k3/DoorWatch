package dev.frontconsole.launcher

import org.junit.Assert.*
import org.junit.Test

class TaskPlacementTest {
    private val old = WidgetEntity("old-list", "notes", "checklist", 2, 2, 2, 2, refId = "keep-ref")
    private val preset = listOf(
        WidgetEntity("month", "calendar", "month", 0, 0, 2, 2),
        WidgetEntity("agenda", "calendar", "agenda", 2, 0, 2, 2),
        WidgetEntity("status", "calendar", "calendar_status", 0, 2, 2, 1)
    )
    private val filled = List(20) { i ->
        WidgetEntity("cell-$i", "calendar", "clock", i % 4, i / 4, 1, 1)
    }

    @Test fun defaultLayoutPreservesChecklistIdentityAndGeometry() {
        assertEquals(old.copy(pageId = "calendar"), taskPlacement(old, preset))
    }

    @Test fun editedLayoutKeepsAnAvailableCustomSizeAndPosition() {
        val small = old.copy(col = 3, row = 4, width = 1, height = 1)
        assertEquals(small.copy(pageId = "calendar"), taskPlacement(small, preset))
    }

    @Test fun conflictingCalendarCardRelocatesChecklistWithoutOverlapping() {
        val calendar = preset + WidgetEntity("extra", "calendar", "clock", 2, 2, 2, 1)
        val moved = requireNotNull(taskPlacement(old, calendar))
        assertEquals(old.copy(pageId = "calendar", col = 0, row = 3), moved)
        assertTrue(fits(moved, calendar, 4, 5))
    }

    @Test fun singleFreeCellShrinksSameChecklistIntoLastCorner() {
        val calendar = filled.dropLast(1)
        val moved = requireNotNull(taskPlacement(old, calendar))
        assertEquals(old.copy(pageId = "calendar", col = 3, row = 4, width = 1, height = 1), moved)
        assertTrue(fits(moved, calendar, 4, 5))
    }

    @Test fun fullCalendarCannotAcceptChecklist() {
        assertNull(taskPlacement(old, filled))
    }
}
