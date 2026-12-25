package dev.frontconsole.launcher

import kotlin.math.abs

internal const val GRID_COLS = 4
internal const val GRID_ROWS = 5
private const val CAPACITY = GRID_COLS * GRID_ROWS

internal fun WidgetEntity.atCell(col: Int, row: Int) = copy(
    col = col.coerceIn(0, GRID_COLS - width),
    row = row.coerceIn(0, GRID_ROWS - height)
)

private fun WidgetEntity.validSize() = width in 1..2 && height in 1..2 &&
    (kind != "shortcut" || width == 1 && height == 1)

private fun WidgetEntity.positions() = sequence {
    for (y in 0..GRID_ROWS - height)
        for (x in 0..GRID_COLS - width) yield(copy(col = x, row = y))
}

// Each bit is one occupied cell, from the top left to the bottom right.
private fun WidgetEntity.mask(): Int {
    val line = ((1 shl width) - 1) shl (row * GRID_COLS + col)
    return if (height == 1) line else line or (line shl GRID_COLS)
}

internal fun suggestedPosition(widget: WidgetEntity, all: List<WidgetEntity>): WidgetEntity? {
    if (!widget.validSize()) return null
    val others = all.filter { it.pageId == widget.pageId && it.id != widget.id }
    if (others.sumOf { it.width * it.height } + widget.width * widget.height > CAPACITY) return null
    return widget.positions().firstOrNull { fits(it, others, GRID_COLS, GRID_ROWS) }
        ?: widget.positions().firstOrNull { placeWidget(it, others) != null }
}

// The dragged, resized or added card stays at the exact requested cell. Never
// mutate the source layout, even when the proposed arrangement is impossible.
internal fun placeWidget(widget: WidgetEntity, all: List<WidgetEntity>): List<WidgetEntity>? {
    if (!widget.validSize() || widget != widget.atCell(widget.col, widget.row)) return null
    val others = all.filter { it.pageId == widget.pageId && it.id != widget.id }
    return packWidgets(listOf(widget), others)
}

private fun packWidgets(fixed: List<WidgetEntity>, others: List<WidgetEntity>): List<WidgetEntity>? {
    val locked = fixed.fold(0) { mask, widget -> mask or widget.mask() }
    if (others.any { !it.validSize() || it != it.atCell(it.col, it.row) } ||
        locked.countOneBits() + others.sumOf { it.width * it.height } > CAPACITY) return null
    val complete = others.fold(locked) { mask, widget -> mask or widget.mask() }
    if (complete.countOneBits() == locked.countOneBits() + others.sumOf { it.width * it.height }) {
        return fixed + others
    }

    // Larger rectangles have fewer possible placements. Within each size, move
    // the directly covered cards first and break ties independently of SQL order.
    val (large, singles) = others.sortedWith(
        compareByDescending<WidgetEntity> { it.width * it.height }
            .thenByDescending { it.mask() and locked != 0 }
            .thenBy { it.row }.thenBy { it.col }.thenBy { it.id }
    ).partition { it.width * it.height > 1 }
    fun near(origin: WidgetEntity) = compareBy<WidgetEntity>(
        { abs(it.col - origin.col) + abs(it.row - origin.row) },
        { abs(it.row - origin.row) }, // Prefer sliding sideways on ties.
        { it.row }, { it.col }
    )
    val choices = large.map { card ->
        card.positions().filter { it.mask() and locked == 0 }.sortedWith(near(card)).toList()
    }
    val result = fixed.toMutableList()
    // With a fixed order, the number of occupied cells identifies the depth.
    // Memoizing failed boards avoids retrying permutations of identical sizes.
    val failed = mutableSetOf<Int>()
    fun fill(index: Int, occupied: Int): Boolean {
        if (index == large.size) return true
        if (occupied in failed) return false
        for (next in choices[index]) {
            val cells = next.mask()
            if (occupied and cells != 0) continue
            result.add(next)
            if (fill(index + 1, occupied or cells)) return true
            result.removeAt(result.lastIndex)
        }
        failed.add(occupied)
        return false
    }
    if (!fill(0, locked)) return null

    // Unit cards can always fit at this point. Reserve all unaffected ones
    // before assigning displaced shortcuts the nearest remaining cells.
    var occupied = result.fold(0) { mask, widget -> mask or widget.mask() }
    val shifted = mutableListOf<WidgetEntity>()
    for (card in singles) {
        if (card.mask() and occupied == 0) {
            result.add(card)
            occupied = occupied or card.mask()
        } else shifted.add(card)
    }
    for (card in shifted) {
        val next = card.positions().filter { it.mask() and occupied == 0 }.minWithOrNull(near(card)) ?: return null
        result.add(next)
        occupied = occupied or next.mask()
    }
    return result
}

internal fun defaultInfrastructure() = listOf(
    WidgetEntity(pageId = "pc", kind = "sync", col = 0, row = 0, width = 2, height = 2),
    WidgetEntity(pageId = "pc", kind = "clipboard", col = 2, row = 0, width = 2, height = 2),
    WidgetEntity(pageId = "pc", kind = "pc_controls", col = 0, row = 2, width = 2, height = 2),
    WidgetEntity(pageId = "pc", kind = "homelab", col = 2, row = 2, width = 2, height = 2)
)

// First install and upgrade share the same placement rule. Do not reflow a
// customized page, replace an existing card, or recreate a removed widget.
internal fun doorWatchSlot(infrastructure: List<WidgetEntity>): WidgetEntity? {
    if (infrastructure.any { it.kind == "doorwatch" }) return null
    val card = WidgetEntity(pageId = "pc", kind = "doorwatch", col = 0, row = 0, width = 2, height = 1)
    return (card.positions() + card.copy(width = 1).positions())
        .firstOrNull { fits(it, infrastructure, GRID_COLS, GRID_ROWS) }
}

internal fun portalWidgets(
    widgets: List<WidgetEntity>, hasPc: Boolean, hasTools: Boolean
): List<WidgetEntity> {
    val oldLab = widgets.firstOrNull { it.pageId == "tools" && it.kind == "homelab" }
        ?.takeIf { hasPc && widgets.none { it.pageId == "pc" && it.kind == "homelab" } }
    val updated = widgets.filterNot { hasPc && it.pageId == "pc" }.map { widget ->
        when {
            widget == oldLab -> WidgetEntity(pageId = "tools", kind = "nethunter_terminal",
                col = widget.col, row = widget.row, width = widget.width, height = widget.height)
            widget.pageId == "tools" && widget.kind == "homelab" -> widget.copy(kind = "nethunter_terminal")
            else -> widget.replaceRetiredKind()
        }
    }.toMutableList()
    if (hasTools && updated.none { it.pageId == "tools" && it.kind == "nethunter_terminal" }) {
        val terminal = WidgetEntity(pageId = "tools", kind = "nethunter_terminal", col = 2, row = 1, width = 2, height = 1)
        val tools = updated.filter { it.pageId == "tools" }
        val card = when {
            fits(terminal, tools, GRID_COLS, GRID_ROWS) -> terminal
            else -> suggestedPosition(terminal, tools) ?: suggestedPosition(terminal.copy(width = 1), tools)
        }
        val planned = card?.let { placeWidget(it, tools) }
        if (planned != null) {
            updated.removeAll(tools.toSet())
            updated.addAll(planned)
        }
    }
    if (!hasPc) return updated

    val extras = widgets.filter { it.pageId == "pc" }.toMutableList()
    fun take(kind: String) = extras.firstOrNull { it.kind == kind }?.also { extras.remove(it) }
    val status = take("pc_status")
    val target = take("pc_target")
    val core = defaultInfrastructure().map { card ->
        val source = when (card.kind) {
            "sync" -> status ?: target ?: take("sync")
            "clipboard" -> take("pc_apps") ?: take("clipboard")
            "homelab" -> oldLab ?: take("homelab")
            else -> take(card.kind)
        }
        if (source == null) card else card.copy(id = source.id)
    }
    val custom = extras.map { it.replaceRetiredKind() }
    val standard = packWidgets(core, custom)
    if (standard != null) return updated + standard

    // Preserve every user-added card, even on a densely customized page.
    // Keep sync and homelab at 2x2 if reducing the other cards is enough.
    val compact = core.map {
        if (it.kind == "clipboard" || it.kind == "pc_controls") it.copy(height = 1) else it
    }
    packWidgets(compact, custom)?.let { return updated + it }
    // Reserve one cell per remaining preset, then try the largest sizes first.
    var current = custom
    for ((index, card) in core.withIndex()) {
        val available = CAPACITY - current.sumOf { it.width * it.height } - (core.lastIndex - index)
        for ((w, h) in listOf(2 to 2, 2 to 1, 1 to 2, 1 to 1)) {
            if (w * h > available && (w != 1 || h != 1)) continue
            val resized = card.copy(width = w, height = h)
            val next = placeWidget(resized, current)
                ?: suggestedPosition(resized, current)?.let { placeWidget(it, current) }
            if (next != null) {
                current = next
                break
            }
        }
    }
    return updated + current
}

private fun WidgetEntity.replaceRetiredKind() = when (kind) {
    "pc_apps" -> copy(kind = "clipboard")
    "pc_target" -> copy(kind = "sync")
    else -> this
}
