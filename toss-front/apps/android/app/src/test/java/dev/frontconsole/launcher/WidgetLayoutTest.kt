package dev.frontconsole.launcher

import org.junit.Assert.*
import org.junit.Test

class WidgetLayoutTest {
    private val cells = List(20) { i ->
        WidgetEntity("app-$i", "tools", "shortcut", i % 4, i / 4, 1, 1, "package-$i")
    }
    private val tile = WidgetEntity("wide", "tools", "apps", 0, 0, 2, 1)
    private val legacy = listOf(
        WidgetEntity("status", "pc", "pc_status", 0, 0, 2, 1),
        WidgetEntity("target", "pc", "pc_target", 2, 0, 2, 1),
        WidgetEntity("media", "pc", "pc_controls", 0, 1, 2, 2),
        WidgetEntity("pcApps", "pc", "pc_apps", 2, 1, 2, 2),
        WidgetEntity("lab", "tools", "homelab", 2, 1, 2, 1),
        WidgetEntity("kali", "tools", "nethunter", 2, 0, 2, 1),
        WidgetEntity("homeStatus", "home", "pc_status", 2, 2, 2, 1)
    )

    private fun assertLayout(layout: List<WidgetEntity>) {
        assertEquals(layout.size, layout.distinctBy { it.id }.size)
        layout.groupBy { it.pageId }.values.forEach { page ->
            for (card in page) assertTrue(card.toString(), fits(card, page, 4, 5))
        }
    }

    @Test fun partialOverlapSlidesExistingCardSideways() {
        val blocker = tile.copy(col = 1)
        val result = requireNotNull(placeWidget(cells[1], listOf(blocker)))
        assertLayout(result)
        assertEquals(setOf(cells[1], blocker.copy(col = 2)), result.toSet())
    }

    @Test fun fullPageCanSwapButNotAdd() {
        val moved = cells.first().atCell(1, 0)
        val result = requireNotNull(placeWidget(moved, cells))
        assertLayout(result)
        assertTrue(moved in result)
        assertTrue(cells[1].atCell(0, 0) in result)
        assertNull(placeWidget(tile, cells))
        assertNull(suggestedPosition(tile, cells))
    }

    @Test fun resizeAtEdgeStaysInBoundsAndDisplacesCards() {
        val small = tile.copy(col = 3, row = 4, width = 1)
        val large = small.copy(width = 2, height = 2).atCell(small.col, small.row)
        assertEquals(tile.copy(col = 2, row = 3, height = 2), large)
        val result = requireNotNull(placeWidget(large, listOf(small, cells[14], cells[18])))
        assertLayout(result)
        assertTrue(large in result)
        assertEquals(3, result.size)
    }

    @Test fun fallsBackToMovingMultipleWidgetsWhenThereIsNoDirectVacancy() {
        val scattered = cells.filter { (it.row + it.col) % 2 == 0 }
        val big = tile.copy(height = 2)
        val target = requireNotNull(suggestedPosition(big, scattered))
        val result = requireNotNull(placeWidget(target, scattered))
        assertLayout(result)
        assertEquals(scattered.map { it.refId }.toSet(), result.mapNotNull { it.refId }.toSet())
        assertEquals(2, scattered.count { it !in result })
        assertEquals(result, placeWidget(target, scattered.reversed()))
    }

    @Test fun rejectsInvalidSizesAndImpossibleGeometriesEvenIfTotalAreaFits() {
        assertNull(placeWidget(tile.copy(col = 3), emptyList()))
        assertNull(placeWidget(tile.copy(row = -1), emptyList()))
        assertNull(placeWidget(tile.copy(height = 0), emptyList()))
        assertNull(placeWidget(cells[0].copy(width = 2), emptyList()))
        val packed = defaultInfrastructure()
        val extra = packed.first().copy(id = "fifth")
        assertNull(placeWidget(extra, packed))
        assertNull(suggestedPosition(extra, packed))
        // A 2x2 card straddling the centre cannot coexist with three more.
        assertNull(placeWidget(packed.first().atCell(1, 1), packed))
        assertLayout(packed)
    }

    @Test fun positionsAreDeterministicAndConfinedToOnePage() {
        val page = defaultInfrastructure()
        for (card in page) for (row in 0..3) for (col in 0..2) {
            val moved = card.atCell(col, row)
            val result = placeWidget(moved, cells + page)
            assertEquals(result?.toSet(), placeWidget(moved, page.reversed())?.toSet())
            if (result != null) {
                assertLayout(result)
                assertTrue(moved in result)
                assertEquals(page.map { it.id }.toSet(), result.map { it.id }.toSet())
            }
        }
    }

    @Test fun migratesOriginalLayoutAndPreservesCustomCardsAndOtherPages() {
        val shortcut = cells[8]
        val custom = cells[12].copy(pageId = "pc")
        val result = portalWidgets(legacy + shortcut + custom, hasPc = true, hasTools = true)
        assertLayout(result)
        assertTrue(shortcut in result)
        assertTrue(legacy.last() in result)
        assertTrue(legacy[5] in result)
        assertTrue(custom.copy(row = 4) in result)
        val terminal = result.single { it.kind == "nethunter_terminal" }
        assertEquals(legacy[4].copy(id = terminal.id, kind = "nethunter_terminal"), terminal)
        for (expected in defaultInfrastructure()) {
            val actual = result.single { it.kind == expected.kind }
            assertEquals(expected.copy(id = actual.id), actual)
        }
        assertEquals("lab", result.single { it.kind == "homelab" }.id)
        assertFalse(result.any { it.kind in listOf("pc_target", "pc_apps") })
        assertEquals(result.toSet(), portalWidgets(result, true, true).toSet())
    }

    @Test fun retainsShortcutsOnCrowdedCustomizedPage() {
        val extras = cells.takeLast(8).map { it.copy(pageId = "pc") }
        val result = portalWidgets(legacy + extras, true, true)
        assertLayout(result)
        assertTrue(result.map { it.refId }.containsAll(extras.map { it.refId }))
        assertTrue(result.map { it.kind }.containsAll(defaultInfrastructure().map { it.kind }))
        for (kind in listOf("sync", "homelab")) {
            val expected = defaultInfrastructure().single { it.kind == kind }
            val placed = result.single { it.kind == kind }
            assertEquals(expected.copy(id = placed.id), placed)
        }
    }

    @Test fun respectsDeletedPagesAndRetiresPcAppsOnCustomPages() {
        val custom = legacy[3].copy(pageId = "custom")
        val result = portalWidgets(listOf(legacy.last(), custom), false, false)
        assertEquals(listOf(legacy.last(), custom.copy(kind = "clipboard")), result)
    }
}
