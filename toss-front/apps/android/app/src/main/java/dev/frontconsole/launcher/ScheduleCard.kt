package dev.frontconsole.launcher

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.*
import java.time.format.DateTimeFormatter

private val timeText = DateTimeFormatter.ofPattern("HH:mm")
private val syncText = DateTimeFormatter.ofPattern("M/d HH:mm")
internal fun updatedText(millis: Long): String =
    if (millis == 0L) "갱신 전" else Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(syncText)

internal fun LocalDate.label() = "${monthValue}월 ${dayOfMonth}일"
internal fun CalendarSource.ink() = runCatching { Color(android.graphics.Color.parseColor(color)) }
    .getOrDefault(Color(0xFF3182F6))

internal fun AgendaEvent.whenText(day: LocalDate): String {
    val zone = ZoneId.systemDefault()
    val local = start.atZone(zone)
    val endTime = end.atZone(zone)
    if (allDay) return "종일"
    val from = if (local.toLocalDate() < day) "이전부터" else local.format(timeText)
    return if (endTime.toLocalDate() > day) "$from ~" else "$from – ${endTime.format(timeText)}"
}

internal fun AgendaTask.dueText(today: LocalDate) = when (due) {
    null -> "기한 없음"
    today -> "오늘"
    today.plusDays(1) -> "내일"
    else -> due.label() + if (due < today) " · 기한 지남" else ""
}

@Composable
private fun Entry(title: String, label: String, color: Color, small: Boolean) {
    Row(Modifier.padding(vertical = if (small) 3.dp else 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Column(Modifier.padding(start = 9.dp)) {
            Text(title, color = Tokens.text, fontWeight = FontWeight.SemiBold, fontSize = if (small) 13.sp else 16.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(label, color = Tokens.subdued, fontSize = if (small) 11.sp else 13.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun ScheduleCard(kind: String, now: LocalDateTime, edit: Boolean) {
    val model = LocalSchedule.current
    val zone = ZoneId.systemDefault()
    val today = now.toLocalDate()
    val date = model?.date ?: today
    val feeds = model?.feeds.orEmpty()
    val connected = feeds.isNotEmpty()
    val tasks = model?.tasks.orEmpty()
    val events = model?.events.orEmpty()
    val agenda = remember(events, date, zone) { events.filter { it.overlapsDay(date, zone) } }
    val next = upcoming(events, now.atZone(zone).toInstant())
    val title = when (kind) {
        "agenda" -> if (date == today) "오늘 일정" else "${date.label()} 일정"
        "checklist" -> "할 일"
        "next" -> "다음 일정"
        else -> "캘린더"
    }
    val summary = when {
        model?.busy == true && !connected -> "불러오는 중"
        kind == "checklist" && model?.accounts.isNullOrEmpty() -> "Google Tasks 연결하기"
        !connected -> if (kind == "calendar_status") "캘린더 연결하기" else "캘린더 미연결"
        kind == "calendar_status" -> when {
            model?.busy == true -> "새로고침 중"
            model?.hasError == true -> "연결 확인하기"
            model?.device != null -> "기기 캘린더 설정"
            else -> "Google 계정 ${feeds.size}개"
        }
        kind == "checklist" -> when {
            tasks.isNotEmpty() -> tasks.first().title
            feeds.any { it.tasksError != null } -> "할 일 연결 확인"
            else -> "남은 할 일이 없어요"
        }
        kind == "agenda" && agenda.isNotEmpty() -> agenda.first().title
        kind == "next" && next != null -> next.title
        feeds.any { it.error != null } -> "캘린더 연결 확인"
        else -> "일정이 없어요"
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val tall = maxHeight >= 136.dp && maxWidth >= 130.dp
        val narrow = maxWidth < 130.dp
        val small = maxWidth < 205.dp || maxHeight < 98.dp
        val inset = when { narrow -> 6.dp; small -> 12.dp; else -> 20.dp }
        val icon = when { narrow -> (maxHeight * .4f).coerceAtMost(40.dp); small -> 36.dp; else -> 52.dp }
        val titleSize = when { narrow -> 12; small -> 16; else -> 20 }
        val list = tall && ((kind == "agenda" && agenda.isNotEmpty()) ||
            (kind == "checklist" && tasks.isNotEmpty()))
        val highlighted = (kind == "calendar_status" && !connected) ||
            (kind == "checklist" && model?.accounts.isNullOrEmpty())
        val extra = if (narrow) null else when {
            kind == "next" && next != null -> {
                val starts = next.start.atZone(zone)
                val day = starts.toLocalDate()
                val prefix = when {
                    day < today -> "진행 중"
                    day == today -> "오늘"
                    day == today.plusDays(1) -> "내일"
                    else -> day.label()
                }
                "$prefix " + if (next.allDay) "종일" else starts.format(timeText)
            }
            kind == "calendar_status" && connected && !small && model?.busy != true ->
                feeds.minOfOrNull { it.updated }?.takeIf { it > 0 }?.let { "${updatedText(it)} 갱신" }
            else -> null
        }
        val padding = if (extra != null && !tall) 10.dp else inset
        Row(Modifier.fillMaxSize().padding(horizontal = inset, vertical = padding),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center,
                horizontalAlignment = if (narrow) Alignment.CenterHorizontally else Alignment.Start) {
                if (narrow || tall && !list) {
                    Pictogram(kind, Modifier.size(icon), date.dayOfMonth)
                    if (tall) Spacer(Modifier.height(10.dp))
                }
                Text(title, color = Tokens.text, fontWeight = FontWeight.Bold,
                    fontSize = titleSize.sp, lineHeight = (titleSize + 5).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (list) {
                    Column(Modifier.padding(top = 6.dp).weight(1f).verticalScroll(rememberScrollState(), enabled = !edit)) {
                        if (kind == "agenda") agenda.take(12).forEach {
                            Entry(it.title, it.whenText(date), it.calendar.ink(), small)
                        } else tasks.take(12).forEach {
                            Entry(it.title, it.dueText(today), if (it.due?.isBefore(today) == true) Tokens.danger
                                else Tokens.accent, small)
                        }
                    }
                } else if (!narrow) {
                    Spacer(Modifier.height(if (small || extra != null) 3.dp else 6.dp))
                    Text(summary, color = if (highlighted) Tokens.accent else Tokens.subdued,
                        fontWeight = FontWeight.Medium, fontSize = if (small) 13.sp else 16.sp,
                        lineHeight = if (small) 17.sp else 20.sp,
                        maxLines = if (tall) 2 else 1, overflow = TextOverflow.Ellipsis)
                    if (extra != null && !small) Text(extra, fontSize = 13.sp, lineHeight = 17.sp, color = Tokens.accent,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (!narrow && !tall) Pictogram(kind, Modifier.size(icon), today.dayOfMonth)
        }
    }
}
