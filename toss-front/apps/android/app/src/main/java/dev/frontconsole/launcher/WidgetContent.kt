package dev.frontconsole.launcher

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.ZoneId

internal fun visibleNotes(kind: String, notes: List<NoteEntity>) = when (kind) {
    "pinned" -> notes.filter { it.pinned }
    else -> notes
}

@Composable
internal fun WidgetBody(kind: String, notes: List<NoteEntity>, pc: PcState, edit: Boolean, actions: WidgetActions) {
    val now by produceState(LocalDateTime.now()) {
        while (true) {
            value = LocalDateTime.now()
            delay(60_000L - System.currentTimeMillis() % 60_000L)
        }
    }
    when (kind) {
        "clock" -> ClockCard(now, edit)
        "character" -> HomeFigure(LocalFigure.current, Daypart.at(now.hour), edit, actions)
        "month" -> Month(now, edit, actions)
        "agenda", "calendar_status", "next", "checklist" -> ScheduleCard(kind, now, edit)
        "sync", "pc_controls", "clipboard", "homelab" -> InfrastructureCard(kind, pc, edit, actions)
        "doorwatch" -> DoorWatchCard()
        "nethunter", "nethunter_terminal" -> ToolShortcutCard(kind)
        else -> InfoCard(kind, pc, now.dayOfMonth, notes, edit, actions)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun InfoCard(kind: String, pc: PcState, day: Int, notes: List<NoteEntity>, edit: Boolean, actions: WidgetActions) {
    val (title, subtitle) = when (kind) {
        "pinned" -> "고정 메모" to "메모 고정하기"
        "recent" -> "최근 메모" to "새 메모 쓰기"
        "quick" -> "빠른 메모" to "새 메모 쓰기"
        "pc_status" -> "PC 연결" to pc.label
        "apps" -> "설치 앱" to "전체 앱 보기"
        else -> return
    }
    val isMemo = kind == "recent" || kind == "pinned"
    val shown = if (isMemo) visibleNotes(kind, notes) else emptyList()
    val isActive = kind == "pc_status" && pc == PcState.SYNCED
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val tall = maxHeight >= 136.dp && maxWidth >= 130.dp
        val narrow = maxWidth < 130.dp
        val small = maxWidth < 205.dp || maxHeight < 98.dp
        val inset = when { narrow -> 6.dp; small -> 12.dp; else -> 20.dp }
        val icon = when { narrow -> (maxHeight * .4f).coerceAtMost(40.dp); small -> 37.dp; else -> 54.dp }
        val titleSize = when { narrow -> 12; small -> 16; else -> 20 }
        val detailSize = if (small) 13 else 16
        if (narrow) {
            Column(Modifier.fillMaxSize().padding(inset), verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally) {
                Pictogram(kind, Modifier.size(icon), day)
                Text(title, fontSize = titleSize.sp, color = Tokens.text, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            }
            return@BoxWithConstraints
        }
        Column(Modifier.fillMaxSize().padding(inset), verticalArrangement = Arrangement.Center) {
            if (tall) {
                Pictogram(kind, Modifier.size(icon), day)
                Spacer(Modifier.height(10.dp))
            }
            Row(Modifier.fillMaxWidth().then(if (tall && shown.isNotEmpty()) Modifier.weight(1f) else Modifier),
                verticalAlignment = if (tall) Alignment.Top else Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, color = Tokens.text, fontWeight = FontWeight.Bold, fontSize = titleSize.sp,
                        lineHeight = (titleSize + 5).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(if (small) 3.dp else 6.dp))
                    if (shown.isEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isActive) Box(Modifier.padding(end = 6.dp).size(7.dp).background(Tokens.success, CircleShape))
                            Text(subtitle, color = when {
                                isActive -> Tokens.success
                                isMemo || kind == "quick" -> Tokens.accent
                                else -> Tokens.subdued
                            }, fontSize = detailSize.sp, lineHeight = (detailSize + 4).sp,
                                maxLines = if (tall) 2 else 1, overflow = TextOverflow.Ellipsis,
                                fontWeight = FontWeight.Medium)
                        }
                    } else {
                        Column(Modifier.verticalScroll(rememberScrollState(), enabled = !edit)) {
                            shown.forEach { note ->
                                Text(note.body, color = Tokens.subdued,
                                    fontSize = detailSize.sp, lineHeight = (detailSize + 4).sp,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth().then(if (edit) Modifier else Modifier.combinedClickable(
                                        onClick = { actions.editNote(note) }, onLongClick = actions.enterEdit
                                    )).padding(bottom = 7.dp))
                            }
                        }
                    }
                }
                if (!tall && shown.isEmpty()) Pictogram(kind, Modifier.size(icon), day)
            }
        }
    }
}

@Composable
private fun Month(now: LocalDateTime, edit: Boolean, actions: WidgetActions) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val today = now.toLocalDate()
        if (maxHeight < 140.dp || maxWidth < 140.dp) {
            Pictogram("month", Modifier.size(minOf(maxHeight, maxWidth) * .67f), today.dayOfMonth)
            return@BoxWithConstraints
        }
        val schedule = LocalSchedule.current
        val selected = schedule?.date ?: today
        val first = selected.withDayOfMonth(1).dayOfWeek.value % 7
        val zone = ZoneId.systemDefault()
        val events = schedule?.events.orEmpty()
        val marked = remember(events, selected.withDayOfMonth(1), zone) {
            (1..selected.lengthOfMonth()).filter { day ->
                events.any { it.overlapsDay(selected.withDayOfMonth(day), zone) }
            }.toSet()
        }
        val compact = maxWidth < 212.dp
        val font = if (compact) 11 else 14
        Column(Modifier.fillMaxSize().padding(if (compact) 9.dp else 16.dp)) {
            Text("${selected.year}년 ${selected.monthValue}월", fontWeight = FontWeight.Bold, color = Tokens.text,
                fontSize = if (compact) 15.sp else 20.sp)
            val weeks = (first + selected.lengthOfMonth() + 6) / 7
            for (row in -1 until weeks) {
                Row(Modifier.weight(1f)) {
                    for (col in 0..6) {
                        val day = 7 * row + col + 1 - first
                        val active = row >= 0 && day == selected.dayOfMonth
                        val valid = row >= 0 && day in 1..selected.lengthOfMonth()
                        val choice = if (valid && !edit) Modifier.combinedClickable(
                            onLongClick = actions.enterEdit,
                            onClick = { schedule?.select(selected.withDayOfMonth(day)) }
                        ) else Modifier
                        Box(Modifier.weight(1f).fillMaxHeight().then(choice), contentAlignment = Alignment.Center) {
                            if (valid && day in marked && !active) Box(Modifier.align(Alignment.BottomCenter)
                                .size(4.dp).background(Tokens.accent, CircleShape))
                            if (active) Box(Modifier.fillMaxHeight().aspectRatio(1f).background(Tokens.primary, CircleShape))
                            if (row < 0 || day in 1..selected.lengthOfMonth()) {
                                Text(if (row < 0) "일월화수목금토"[col].toString() else day.toString(), fontSize = font.sp,
                                    lineHeight = (font + 1).sp, color = when {
                                        active -> Color.White
                                        valid && selected.withDayOfMonth(day) == today -> Tokens.accent
                                        col == 0 -> Tokens.danger
                                        row < 0 -> Tokens.subdued
                                        else -> Tokens.text
                                    })
                            }
                        }
                    }
                }
            }
        }
    }
}
