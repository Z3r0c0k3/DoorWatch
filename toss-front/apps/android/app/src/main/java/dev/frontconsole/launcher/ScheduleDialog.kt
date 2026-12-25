package dev.frontconsole.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.ZoneId

@Composable
internal fun ScheduleDialog(model: ScheduleModel, page: String, onPage: (String) -> Unit, onDismiss: () -> Unit) {
    val tasks = page == "checklist"
    val settings = page == "calendar_status"
    val today = LocalDate.now()
    val zone = ZoneId.systemDefault()
    val day = model.date
    val events = model.events.filter { it.overlapsDay(day, zone) }
    val feeds = model.feeds
    val title = when {
        settings -> "캘린더 연결"
        tasks -> "Google 할 일"
        else -> "${day.label()} 일정"
    }
    ConsoleDialog(title, onDismiss) {
        item {
            Row(Modifier.padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WidgetChoice("일정", !settings && !tasks) { onPage("agenda") }
                WidgetChoice("할 일", tasks) { onPage("checklist") }
                WidgetChoice("연결 설정", settings) { onPage("calendar_status") }
            }
            if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 8.dp))
            model.notice?.let { Text(it, color = Tokens.danger, fontSize = 14.sp) }
        }
        if (feeds.isNotEmpty()) item {
            val time = (if (tasks) feeds.minOf { it.tasksUpdated } else feeds.minOf { it.updated })
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (time == 0L) "갱신 전" else "최근 갱신  ${updatedText(time)}",
                    Modifier.weight(1f), color = Tokens.subdued, fontSize = 14.sp)
                TextButton(model::refresh, enabled = !model.busy) { Text("새로고침") }
            }
            if (!settings) {
                val issues = feeds.mapNotNull { if (tasks) it.tasksError else it.error }.distinct()
                issues.forEach { Text(it, color = Tokens.danger, fontSize = 14.sp) }
                if (issues.isNotEmpty() && time > 0)
                    Text("이전에 받은 내용이 포함돼 있어요.", color = Tokens.subdued, fontSize = 14.sp)
            }
        }
        if (settings || !model.connected || tasks && model.accounts.isEmpty()) {
            item {
                Text(if (model.device != null)
                    "Google 계정을 연결하면 일정과 할 일을 해당 계정에서 읽어 와요. 기기 캘린더 연결은 해제돼요."
                    else "Google 계정 두 개까지 연결할 수 있어요. 이번 달과 다음 달 일정, 완료하지 않은 할 일을 읽기 전용으로 가져와요.",
                    color = Tokens.subdued, fontSize = 15.sp, lineHeight = 22.sp)
                if (model.accounts.size < 2) Button({ model.startGoogle() },
                    enabled = !model.busy, modifier = Modifier.fillMaxWidth().padding(top = 14.dp).heightIn(min = 52.dp),
                    shape = RoundedCornerShape(15.dp)) {
                    Text(if (model.accounts.isEmpty()) "Google 계정 연결" else "Google 계정 추가",
                        fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
                if (!tasks && !model.connected) {
                    TextButton(model::startDevice, enabled = !model.busy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text("기기에 동기화된 일정 보기")
                    }
                    Text("기기 캘린더는 읽기 권한이 필요해요. Google 할 일은 계정을 연결해야 볼 수 있어요.",
                        color = Tokens.subdued, fontSize = 14.sp, lineHeight = 20.sp)
                }
            }
        }
        if (settings) {
            for (feed in feeds) {
                val google = model.device == null
                val name = if (google) feed.name else null
                item {
                    HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Tokens.line)
                    Text(feed.name, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text("일정  ${updatedText(feed.updated)}" +
                        (if (google) "     할 일  ${updatedText(feed.tasksUpdated)}" else ""),
                        color = Tokens.subdued, fontSize = 13.sp)
                    listOfNotNull(feed.error, feed.tasksError).distinct().forEach {
                        Text(it, color = Tokens.danger, fontSize = 14.sp)
                    }
                    if (feed.calendars.isEmpty() && feed.error == null && !model.busy)
                        Text("표시할 캘린더가 없어요. 기기의 계정 동기화 설정을 확인해 주세요.",
                            fontSize = 14.sp, color = Tokens.subdued)
                    if (feed.calendars.size > 1) {
                        val allVisible = feed.calendars.none { it.id in feed.hidden }
                        TextButton({ model.setCalendar(name, null, !allVisible) }, enabled = !model.busy) {
                            Text(if (allVisible) "캘린더 모두 숨기기" else "캘린더 모두 표시")
                        }
                    }
                }
                items(feed.calendars) { source ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.padding(end = 10.dp).size(10.dp).background(source.ink(), CircleShape))
                        SettingSwitch(if (google) source.label else "${source.label} · ${source.account}",
                            source.id !in feed.hidden) { if (!model.busy) model.setCalendar(name, source.id, it) }
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        if (google) TextButton({ model.startGoogle(name) }, enabled = !model.busy) { Text("다시 연결") }
                        TextButton({ model.remove(name) }, enabled = !model.busy) {
                            Text("이 기기에서 연결 해제", color = Tokens.danger)
                        }
                    }
                }
            }
        } else if (tasks && model.accounts.isNotEmpty()) {
            if (model.tasks.isEmpty() && !model.busy && feeds.none { it.tasksError != null }) item {
                Text("남은 할 일이 없어요.", Modifier.padding(vertical = 16.dp), color = Tokens.subdued)
            }
            items(model.tasks) { task ->
                Column(Modifier.fillMaxWidth().padding(vertical = 9.dp)) {
                    Text(task.dueText(today), color = if (task.due?.isBefore(today) == true) Tokens.danger
                        else Tokens.accent, fontSize = 14.sp)
                    Text(task.title, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text("${task.listTitle} · ${task.account}", color = Tokens.subdued, fontSize = 13.sp)
                }
            }
        } else if (!tasks && model.connected) {
            item {
                val (first, last) = calendarRange(today)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton({ model.select(day.minusDays(1)) }, enabled = day > first) { Text("이전 날") }
                    TextButton({ model.select(today) }) { Text("오늘") }
                    TextButton({ model.select(day.plusDays(1)) }, enabled = day.plusDays(1) < last) { Text("다음 날") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val next = first.plusMonths(1)
                    WidgetChoice("${first.monthValue}월", day < next) { model.select(today) }
                    WidgetChoice("${next.monthValue}월", day >= next) { model.select(next) }
                }
                if (events.isEmpty() && !model.busy && feeds.none { it.error != null })
                    Text("이날은 일정이 없어요.", Modifier.padding(vertical = 18.dp), color = Tokens.subdued)
            }
            items(events) { event ->
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                    Box(Modifier.padding(top = 5.dp, end = 10.dp).size(10.dp)
                        .background(event.calendar.ink(), CircleShape))
                    Column {
                        Text(event.whenText(day), color = Tokens.accent, fontSize = 14.sp)
                        Text(event.title, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        Text("${event.calendar.label} · ${event.calendar.account}",
                            color = Tokens.subdued, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}
