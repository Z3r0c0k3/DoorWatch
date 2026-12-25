package dev.frontconsole.launcher

import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun WidgetPositionPicker(widget: WidgetEntity, existing: List<WidgetEntity>, onPick: (WidgetEntity) -> Unit) {
    val preview = remember(widget, existing) { placeWidget(widget, existing) }
    val original = remember(existing, widget.pageId, widget.id) {
        existing.filter { it.pageId == widget.pageId && it.id != widget.id }
    }
    val shape = RoundedCornerShape(12.dp)
    val height = 48.dp
    val gap = 4.dp
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text("위치", color = Tokens.subdued, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text(if (preview != null) "원하는 자리를 누르면 겹친 위젯이 옆으로 이동해요"
            else "이 자리에는 놓을 수 없어요. 위치나 크기를 바꿔 보세요.",
            color = if (preview != null) Tokens.subdued else Tokens.danger,
            fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
        BoxWithConstraints(Modifier.fillMaxWidth().height(height * GRID_ROWS)) {
            val width = maxWidth / GRID_COLS
            repeat(GRID_COLS * GRID_ROWS) { index ->
                Box(Modifier.offset(width * (index % GRID_COLS), height * (index / GRID_COLS))
                    .size(width - gap, height - gap).border(1.dp, Tokens.line, shape))
            }
            original.forEach { card ->
                key(card.id) {
                    val at = preview?.firstOrNull { it.id == card.id } ?: card
                    val pos = animateIntOffsetAsState(with(LocalDensity.current) {
                        IntOffset((width * at.col).roundToPx(), (height * at.row).roundToPx())
                    }, tween(165), label = "pickerPosition")
                    Box(Modifier.offset { pos.value }.size(width * at.width - gap, height * at.height - gap)
                        .background(if (at == card) Tokens.cardAlt else Tokens.tint, shape)
                        .border(1.dp, if (at == card) Tokens.line else Tokens.primary, shape),
                        contentAlignment = Alignment.Center) {
                        Pictogram(at.kind, Modifier.size(23.dp))
                    }
                }
            }
            Box(Modifier.offset(width * widget.col, height * widget.row)
                .size(width * widget.width - gap, height * widget.height - gap)
                .background(if (preview == null) Tokens.danger else Tokens.primary, shape),
                contentAlignment = Alignment.Center) {
                Text(if (preview == null) "×" else "+", color = Color.White, fontSize = 22.sp)
            }
            // Independent hit areas keep every cell of a large card selectable.
            repeat(GRID_COLS * GRID_ROWS) { index ->
                val col = index % GRID_COLS
                val row = index / GRID_COLS
                Box(Modifier.offset(width * col, height * row).size(width, height).clip(shape)
                    .semantics {
                        contentDescription = "${row + 1}행 ${col + 1}열"
                        selected = widget.col == col && widget.row == row
                    }.clickable { onPick(widget.atCell(col, row)) })
            }
        }
    }
}
