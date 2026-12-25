package dev.frontconsole.launcher

import org.junit.Assert.*
import org.junit.Test

class AppShortcutTest {
    private val app = "example.player/example.player.Player"
    private val other = "example.player/example.player.Library"

    @Test fun fillsFirstFreeToolsCellWithoutTouchingOtherPages() {
        val existing = listOf(
            WidgetEntity(pageId = "tools", kind = "apps", col = 0, row = 0, width = 2, height = 2),
            WidgetEntity(pageId = "tools", kind = "pc_status", col = 2, row = 0, width = 2, height = 1),
            WidgetEntity(pageId = "home", kind = "shortcut", col = 2, row = 1, width = 1, height = 1, refId = app)
        )
        val first = requireNotNull(ShortcutPlacement(existing).forComponent(app))
        assertEquals(WidgetEntity(first.id, "tools", "shortcut", 2, 1, 1, 1, app), first)
        val next = ShortcutPlacement(existing + first)
        assertFalse(next.full)
        assertNull(next.forComponent(app))
        assertNull(next.forComponent(" "))
        // Two launcher activities of the same package remain independently usable.
        val second = requireNotNull(next.forComponent(other))
        assertEquals(WidgetEntity(second.id, "tools", "shortcut", 3, 1, 1, 1, other), second)
        assertNotEquals(first.id, second.id)
    }

    @Test fun fullGridRejectsAdditionsUntilACellIsFreed() {
        val widgets = mutableListOf<WidgetEntity>()
        repeat(20) { index ->
            val tile = requireNotNull(ShortcutPlacement(widgets).forComponent("example.app/example.app.Main$index"))
            assertTrue(fits(tile, widgets, 4, 5))
            widgets.add(tile)
        }
        val full = ShortcutPlacement(widgets)
        assertTrue(full.full)
        assertNull(full.forComponent(app))
        val removed = widgets.removeAt(17)
        val replacement = requireNotNull(ShortcutPlacement(widgets).forComponent(app))
        assertEquals(removed.col to removed.row, replacement.col to replacement.row)
    }
}
