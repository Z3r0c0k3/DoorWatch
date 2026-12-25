package dev.frontconsole.launcher

import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

internal enum class PcState(val label: String) {
    STOPPED("허브 꺼짐"), UNPAIRED("PC 페어링하기"), WAITING("동기화 대기 중"), SYNCED("동기화됨")
}

internal class WidgetActions(
    val enterEdit: () -> Unit = {},
    val editNote: (NoteEntity) -> Unit = {},
    val addNote: (String) -> Unit = {},
    val apps: () -> Unit = {},
    val weather: () -> Unit = {},
    val schedule: (String) -> Unit = {},
    val figure: () -> Unit = {},
    val studio: () -> Unit = {},
    val hub: () -> Unit = {},
    val infrastructure: (String) -> Unit = {},
    val save: (WidgetEntity) -> Unit = {},
    val remove: (String) -> Unit = {}
)

// Keep gestures keyed to the original card. Only the rendered positions move
// during a preview, so shifting neighbours never restarts pointer input.
@Stable
private class WidgetDrag {
    var active by mutableStateOf(false)
    var delta by mutableStateOf(Offset.Zero)
    var target by mutableStateOf<WidgetEntity?>(null)

    fun reset() {
        target = null
        delta = Offset.Zero
        active = false
    }
}

@Composable
internal fun ConsolePage(widgets: List<WidgetEntity>, notes: List<NoteEntity>, pc: PcState,
                        edit: Boolean, actions: WidgetActions) {
    var editingId by remember(edit) { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (edit) Text("끌어서 이동하고, 눌러서 크기를 바꾸거나 삭제해요",
            color = Tokens.subdued, fontSize = 14.sp, modifier = Modifier.padding(bottom = 6.dp))
        BoxWithConstraints(Modifier.fillMaxSize().padding(vertical = 5.dp)) {
            val compact = maxWidth < 440.dp || maxHeight < 440.dp
            val gap = if (compact) 9.dp else 14.dp
            val margin = if (compact) 14.dp else 20.dp
            // In landscape show the two halves side by side only if no card straddles the fold.
            val wide = !edit && maxWidth >= 610.dp && maxWidth > maxHeight * 1.55f &&
                widgets.any { it.row >= 2 } && widgets.none { it.row + it.height > 4 || (it.row == 1 && it.height > 1) }
            val columns = if (wide) 8 else GRID_COLS
            val rows = when {
                wide -> 2
                edit || widgets.any { it.row + it.height == GRID_ROWS } -> GRID_ROWS
                else -> 4
            }
            val cell = minOf((maxWidth - margin * 2 - gap * (columns - 1)) / columns, (maxHeight - gap * (rows - 1)) / rows)
                .coerceAtLeast(68.dp)
            val step = cell + gap
            val gridHeight = step * rows - gap
            val gridWidth = step * columns - gap
            val left = ((maxWidth - gridWidth) / 2).coerceAtLeast(0.dp)
            val top = ((maxHeight - gridHeight) * (if (wide) .43f else .26f)).coerceAtLeast(0.dp)
            val scroll = rememberScrollState()
            val drag = remember(widgets, edit, step) { WidgetDrag() }
            val target = drag.target
            val preview = remember(target, widgets) { target?.let { placeWidget(it, widgets) } }
            val layout = preview ?: widgets
            // Avoid bouncing back to the source before Room emits the committed
            // positions. If a concurrent change blocked the save, drop the preview.
            LaunchedEffect(drag, drag.active, target) {
                if (target != null && !drag.active) {
                    delay(650)
                    drag.reset()
                }
            }
            Box(Modifier.fillMaxSize().verticalScroll(scroll, enabled = maxHeight < gridHeight)) {
                Box(Modifier.offset(x = left, y = top).size(gridWidth, gridHeight)) {
                    if (edit) repeat(GRID_COLS * GRID_ROWS) { index ->
                        val col = index % GRID_COLS
                        val row = index / GRID_COLS
                        if (layout.none { col in it.col until it.col + it.width && row in it.row until it.row + it.height })
                            Box(Modifier.offset(x = step * col, y = step * row)
                                .size(cell).border(1.dp, Tokens.line, RoundedCornerShape(20.dp)))
                    }
                    if (target != null && drag.active) {
                        val color = if (preview == null) Tokens.danger else Tokens.primary
                        val shape = RoundedCornerShape(20.dp)
                        Box(Modifier.offset(step * target.col, step * target.row)
                            .size(step * target.width - gap, step * target.height - gap)
                            .background(color.copy(.12f), shape).border(2.dp, color, shape))
                    }
                    widgets.forEach { widget ->
                        key(widget.id) {
                            val visual = when {
                                wide && widget.row >= 2 -> widget.copy(col = widget.col + 4, row = widget.row - 2)
                                preview != null -> preview.first { it.id == widget.id }
                                else -> widget
                            }
                            WidgetCard(widget, visual, drag, target != null && preview == null,
                                widgets, notes, pc, edit, step, gap, actions) { editingId = widget.id }
                        }
                    }
                }
            }
            if (widgets.isEmpty()) Text("편집에서 위젯을 추가해 보세요", Modifier.align(Alignment.Center),
                color = Tokens.subdued)
        }
    }
    widgets.find { it.id == editingId }?.let { widget ->
        ConsoleDialog("위젯 편집", onDismiss = { editingId = null }) {
            item {
                Text("크기", color = Tokens.subdued, fontSize = 14.sp)
                Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val sizes = if (widget.kind == "shortcut") listOf(1 to 1) else widgetSizes
                    sizes.forEach { (w, h) ->
                        val resized = widget.copy(width = w, height = h).atCell(widget.col, widget.row)
                        val allowed = remember(resized, widgets) { placeWidget(resized, widgets) != null }
                        val current = resized == widget
                        WidgetChoice("$w × $h", current, w to h, enabled = allowed) {
                            actions.save(resized)
                            editingId = null
                        }
                    }
                }
                TextButton(onClick = { actions.remove(widget.id); editingId = null }, Modifier.fillMaxWidth()) {
                    Text("위젯 삭제", color = Tokens.danger, fontSize = 16.sp)
                }
            }
        }
    }
}

@Composable
private fun WidgetCard(widget: WidgetEntity, visual: WidgetEntity, drag: WidgetDrag, blocked: Boolean,
                       all: List<WidgetEntity>, notes: List<NoteEntity>, pc: PcState,
                       edit: Boolean, step: Dp, gap: Dp, actions: WidgetActions, onOptions: () -> Unit) {
    val stepPx = with(LocalDensity.current) { step.toPx() }
    val dragging = drag.active && drag.target?.id == widget.id
    val position = animateIntOffsetAsState(
        IntOffset((stepPx * visual.col).roundToInt(), (stepPx * visual.row).roundToInt()),
        animationSpec = tween(if (edit && !dragging) 165 else 0), label = "widgetPosition"
    )
    val dragModifier = if (!edit) Modifier else Modifier.pointerInput(widget, drag, stepPx) {
        detectDragGestures(
            onDragStart = {
                drag.delta = Offset.Zero
                drag.active = true
                drag.target = widget
            },
            onDragCancel = drag::reset,
            onDragEnd = {
                val moved = drag.target
                if (moved != null && moved != widget && placeWidget(moved, all) != null) {
                    drag.active = false
                    actions.save(moved)
                } else drag.reset()
            }
        ) { change, delta ->
            change.consume()
            drag.delta += delta
            drag.target = widget.atCell(widget.col + (drag.delta.x / stepPx).roundToInt(),
                widget.row + (drag.delta.y / stepPx).roundToInt())
        }
    }
    val shape = if (step < 105.dp) RoundedCornerShape(19.dp) else Tokens.cardShape
    val context = LocalContext.current
    val click: (() -> Unit)? = when {
        edit -> onOptions
        widget.kind == "shortcut" -> ({ launchShortcut(context, widget.refId) })
        widget.kind == "clock" -> actions.weather
        widget.kind in listOf("agenda", "calendar_status", "checklist", "month", "next") ->
            ({ actions.schedule(widget.kind) })
        widget.kind in listOf("pinned", "recent") -> ({
            visibleNotes(widget.kind, notes).firstOrNull()?.let(actions.editNote) ?: actions.addNote(widget.kind)
        })
        widget.kind == "quick" -> ({ actions.addNote("quick") })
        widget.kind == "apps" -> actions.apps
        widget.kind == "pc_status" -> actions.hub
        widget.kind in listOf("sync", "pc_controls", "clipboard", "homelab", "doorwatch", "nethunter", "nethunter_terminal") ->
            ({ actions.infrastructure(widget.kind) })
        else -> null
    }
    Box(Modifier.zIndex(if (dragging) 1f else 0f)
        .offset {
            if (dragging) IntOffset((stepPx * widget.col + drag.delta.x).roundToInt(),
                (stepPx * widget.row + drag.delta.y).roundToInt()) else position.value
        }
        .size(step * widget.width - gap, step * widget.height - gap)
        .clip(shape).background(Tokens.card)
        .then(if (edit) Modifier.border(2.dp, when {
            dragging && blocked -> Tokens.danger
            dragging -> Tokens.primary
            else -> Tokens.primary.copy(.35f)
        }, shape) else Modifier)
        .then(dragModifier)
        .then(if (!edit && widget.kind == "character") Modifier else Modifier.combinedClickable(
            onLongClick = actions.enterEdit, onClick = { click?.invoke() }))) {
        if (widget.kind == "shortcut") AppShortcutTile(widget.refId)
        else WidgetBody(widget.kind, notes, pc, edit, actions)
    }
}
