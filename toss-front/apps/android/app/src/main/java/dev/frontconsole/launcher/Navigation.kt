package dev.frontconsole.launcher

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class Symbol(val path: String) {
    PREVIOUS("M5 5 V19 M19 5 L9 12 L19 19 Z"),
    PLAY_PAUSE("M3 5 L12 12 L3 19 Z M16 5 V19 M21 5 V19"),
    NEXT("M19 5 V19 M5 5 L15 12 L5 19 Z"),
    QUIETER("M5 12 H19"),
    MUTE("M3 9 H7 L12 5 V19 L7 15 H3 Z M16 10 L21 15 M16 15 L21 10"),
    LOUDER("M5 12 H19 M12 5 V19"),
    HOME("M3 11 Q3 9.5 4 8.7 L10.5 3.3 Q12 2 13.5 3.3 L20 8.7 Q21 9.5 21 11 V19 Q21 21 19 21 H15 V15 H9 V21 H5 Q3 21 3 19 Z"),
    NOTES("M5 3 H19 Q21 3 21 5 V14 L14 21 H5 Q3 21 3 19 V5 Q3 3 5 3 Z M14 21 V16 Q14 14 16 14 H21 M8 8 H16 M8 12 H11"),
    CALENDAR("M5 5 H19 Q21 5 21 7 V19 Q21 21 19 21 H5 Q3 21 3 19 V7 Q3 5 5 5 Z M3 10 H21 M8 3 V7 M16 3 V7 M8 15 H9 M13 15 H14"),
    PC("M4 4 H20 Q22 4 22 6 V15 Q22 17 20 17 H4 Q2 17 2 15 V6 Q2 4 4 4 Z M12 17 V21 M8 21 H16"),
    GRID("M4 3 H9 Q10 3 10 4 V9 Q10 10 9 10 H4 Q3 10 3 9 V4 Q3 3 4 3 Z M15 3 H20 Q21 3 21 4 V9 Q21 10 20 10 H15 Q14 10 14 9 V4 Q14 3 15 3 Z M4 14 H9 Q10 14 10 15 V20 Q10 21 9 21 H4 Q3 21 3 20 V15 Q3 14 4 14 Z M15 14 H20 Q21 14 21 15 V20 Q21 21 20 21 H15 Q14 21 14 20 V15 Q14 14 15 14 Z"),
    HUB("M2 9 Q12 0 22 9 M5.5 13 Q12 7 18.5 13 M9 16.5 Q12 14 15 16.5 M11.8 20 H12.2"),
    EDIT("M3 21 L4.4 15.4 L16 3.8 Q18 1.8 20.2 4 Q22.2 6 20.2 8 L8.6 19.6 Z M14 6 L18 10"),
    UPDATE("M12 3 V15 M6.5 9.5 L12 15 L17.5 9.5 M4 16 V19 Q4 21 6 21 H18 Q20 21 20 19 V16"),
    DOWN("M6 9 L12 15 L18 9"),
    CHECK("M4 12 L9.5 17.5 L20 6.5"),
    SHIELD("M12 2 L21 5 V10 Q21 18 12 22 Q3 18 3 10 V5 Z M8 12 L11 15 L16 9"),
    SYSTEM("M12 2 A10 10 0 1 0 12 22 A10 10 0 1 0 12 2 Z M12 2 V22"),
    LIGHT("M12 7 A5 5 0 1 0 12 17 A5 5 0 1 0 12 7 Z M12 1 V3 M12 21 V23 M1 12 H3 M21 12 H23 M4 4 L5.6 5.6 M18.4 18.4 L20 20 M4 20 L5.6 18.4 M18.4 5.6 L20 4"),
    DARK("M20.8 15.4 A9.5 9.5 0 0 1 8.6 3.2 A9.5 9.5 0 1 0 20.8 15.4 Z")
}

@Composable
internal fun Glyph(icon: Symbol, color: Color, modifier: Modifier = Modifier, label: String? = null) {
    val path = remember(icon) { PathParser().parsePathString(icon.path).toPath() }
    Canvas(modifier.size(24.dp).semantics { if (label != null) contentDescription = label }) {
        scale(size.minDimension / 24f, pivot = Offset.Zero) {
            drawPath(path, color, style = Stroke(2.15f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            if (icon == Symbol.SYSTEM) drawArc(color, -90f, 180f, true, Offset(2f, 2f), androidx.compose.ui.geometry.Size(20f, 20f))
        }
    }
}

private val Appearance.symbol get() = when (this) {
    Appearance.LIGHT -> Symbol.LIGHT
    Appearance.DARK -> Symbol.DARK
    Appearance.SYSTEM -> Symbol.SYSTEM
}

@Composable
internal fun ThemeDialog(selected: Appearance, onChange: (Appearance) -> Unit, keepScreenOn: Boolean,
                         onKeepScreenOn: (Boolean) -> Unit, onDismiss: () -> Unit) {
    ConsoleDialog("화면 테마", onDismiss, action = "완료") {
        item {
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Appearance.entries.forEach { mode ->
                    val active = selected == mode
                    val color = if (active) Tokens.accent else Tokens.text
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .background(if (active) Tokens.tint else Tokens.card)
                        .selectable(active, role = Role.RadioButton) { onChange(mode) }
                        .padding(horizontal = 16.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                        Glyph(mode.symbol, color)
                        Text(mode.label, Modifier.weight(1f).padding(horizontal = 14.dp),
                            color = color, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                        if (active) Glyph(Symbol.CHECK, Tokens.accent)
                    }
                }
            }
        }
        item {
            Spacer(Modifier.padding(top = 8.dp).fillMaxWidth().height(1.dp).background(Tokens.line))
            SettingSwitch("런처 화면 켜짐 유지", keepScreenOn, onKeepScreenOn)
            Text("잠금을 풀면 Front PORTAL이 보이는 동안 화면이 꺼지지 않아요.",
                color = Tokens.subdued, fontSize = 14.sp, lineHeight = 20.sp)
        }
    }
}

@Composable
internal fun Header(title: String, mode: Appearance, edit: Boolean, running: Boolean, compact: Boolean,
                    onPages: () -> Unit, onHub: () -> Unit, onTheme: () -> Unit, onEdit: () -> Unit,
                    updates: AppUpdates? = null) {
    Row(Modifier.fillMaxWidth().height(if (compact) 58.dp else 84.dp)
        .padding(horizontal = if (compact) 10.dp else 18.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Row(Modifier.clip(RoundedCornerShape(15.dp)).clickable(onClickLabel = "페이지 설정", onClick = onPages)
                .heightIn(min = 48.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontSize = if (compact) 23.sp else 30.sp, fontWeight = FontWeight.Bold,
                    letterSpacing = (-.8).sp, color = Tokens.text)
                Spacer(Modifier.width(5.dp))
                Glyph(Symbol.DOWN, Tokens.subdued, Modifier.size(20.dp))
            }
        }
        if (updates != null) UpdateButton(updates)
        TextButton(onClick = onHub, contentPadding = PaddingValues(horizontal = 10.dp)) {
            val color = if (running) Tokens.accent else Tokens.subdued
            Glyph(Symbol.HUB, color, Modifier.size(20.dp))
            Text("허브", Modifier.padding(start = 5.dp), color = color, fontSize = 15.sp)
        }
        IconButton(onTheme) { Glyph(mode.symbol, Tokens.subdued, label = "화면 테마") }
        if (edit) Button(onEdit, shape = RoundedCornerShape(14.dp), contentPadding = PaddingValues(horizontal = 14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Tokens.primary)) { Text("완료") }
        else IconButton(onEdit) { Glyph(Symbol.EDIT, Tokens.subdued, Modifier.size(22.dp), "위젯 편집") }
    }
}

@Composable
internal fun Navigation(pages: List<PageEntity>, current: Int, edit: Boolean, compact: Boolean,
                         onPage: (Int) -> Unit, onAdd: () -> Unit) {
    val scroll = rememberScrollState()
    val dots = rememberScrollState()
    LaunchedEffect(current, scroll.maxValue, dots.maxValue, pages.size) {
        val progress = current.toFloat() / pages.lastIndex.coerceAtLeast(1)
        if (scroll.maxValue in 1 until Int.MAX_VALUE) scroll.animateScrollTo((scroll.maxValue * progress).toInt())
        if (dots.maxValue in 1 until Int.MAX_VALUE) dots.animateScrollTo((dots.maxValue * progress).toInt())
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(Modifier.horizontalScroll(dots).height(if (compact) 30.dp else 48.dp),
            verticalAlignment = Alignment.CenterVertically) {
            pages.forEachIndexed { i, page ->
                Box(Modifier.width(24.dp).fillMaxHeight().clickable(onClickLabel = page.title) { onPage(i) },
                    contentAlignment = Alignment.Center) {
                    Box(Modifier.size(if (current == i) 9.dp else 7.dp)
                        .background(if (current == i) Tokens.primary else Tokens.subdued.copy(alpha = .32f), CircleShape))
                }
            }
        }
    }
    if (edit) {
        Button(onClick = onAdd, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)
            .height(if (compact) 46.dp else 56.dp), shape = RoundedCornerShape(17.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Tokens.primary)) {
            Text("위젯 추가", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth().background(Tokens.card, RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))) {
        val width = (maxWidth / pages.size.coerceAtLeast(1)).coerceAtLeast(64.dp)
        Row(Modifier.horizontalScroll(scroll).selectableGroup()) {
            pages.forEachIndexed { i, page ->
                val icon = when (page.id) {
                    "home" -> Symbol.HOME
                    "notes" -> Symbol.NOTES
                    "pc" -> Symbol.PC
                    "calendar" -> Symbol.CALENDAR
                    else -> Symbol.GRID
                }
                val color = if (i == current) Tokens.accent else Tokens.subdued
                Column(Modifier.width(width).height(if (compact) 60.dp else 78.dp)
                    .selectable(i == current, role = Role.Tab) { onPage(i) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center) {
                    Glyph(icon, color, Modifier.size(if (compact) 21.dp else 25.dp))
                    Spacer(Modifier.height(if (compact) 2.dp else 5.dp))
                    Text(page.title, fontSize = when {
                        page.id == "pc" && width < 72.dp -> 11.sp
                        compact -> 12.sp
                        else -> 13.sp
                    }, lineHeight = 17.sp, color = color,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
