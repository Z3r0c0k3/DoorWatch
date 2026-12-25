package dev.frontconsole.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
internal fun OpnLogsPanel(api: LabApi) {
    var entries by remember(api) { mutableStateOf(emptyList<OpnLogEntry>()) }
    var paused by remember(api) { mutableStateOf(false) }
    var mode by remember(api) { mutableStateOf("연결 중") }
    var error by remember(api) { mutableStateOf<String?>(null) }
    var retry by remember(api) { mutableIntStateOf(0) }
    var query by remember(api) { mutableStateOf("") }
    var group by remember(api) { mutableStateOf("전체") }
    val running = labForeground() && !paused

    LaunchedEffect(api, running, retry) {
        if (!running) return@LaunchedEffect
        mode = "연결 중"
        error = null
        // A burst of events must not build an unbounded UI queue or recompose
        // the entire list per packet. The reader only enqueues parsed rows.
        val incoming = Channel<List<OpnLogEntry>>(200, BufferOverflow.DROP_OLDEST)
        val consumer = launch {
            val window = OpnLogWindow()
            window.merge(entries)
            for (batch in incoming) {
                window.merge(batch)
                delay(250)
                for (i in 1..200) window.merge(incoming.tryReceive().getOrNull() ?: break)
                entries = window.latest()
            }
        }
        try {
            var polls = 0
            while (isActive) {
                var snapshotIssue: String? = null
                try {
                    incoming.trySend(opnRecentLogs(api))
                    error = null
                } catch (e: Exception) {
                    snapshotIssue = e.opnReadMessage("Diagnostics: Logs: Firewall: Live View")
                }
                if (polls == 0) {
                    try {
                        opnWatchLogs(api, connected = {
                            mode = "실시간 수신 중"
                            error = null
                        }) { entry -> incoming.trySend(listOf(entry)) }
                        // OPNsense closes a healthy stream periodically. Refill
                        // from the snapshot to catch traffic during reconnect.
                        mode = "다시 연결 중"
                        delay(1_000)
                        continue
                    } catch (e: Exception) {
                        e.labMessage() // Propagate cancellation when leaving the tab.
                        polls = 10
                    }
                }
                if (snapshotIssue != null) {
                    mode = "연결 대기 중"
                    error = snapshotIssue
                    polls = 0
                    delay(15_000)
                } else {
                    mode = "최근 로그 · 3초 간격"
                    delay(3_000)
                    polls--
                }
            }
        } finally {
            consumer.cancel()
            incoming.cancel()
        }
    }

    val rows = remember(entries, group, query) {
        val needle = query.trim()
        entries.filter { it.matches(group, needle) }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            LabCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        LabTitle("방화벽 로그")
                        LabHint(if (paused) "일시정지" else mode)
                    }
                    LabButton(if (paused) "계속 보기" else "일시정지") { paused = !paused }
                }
                LabField(query, { query = it.take(128) }, "IP · 포트 · 인터페이스 · 규칙 검색")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("전체", "허용", "차단", "기타").forEach { name ->
                        WidgetChoice(name, name == group) { group = name }
                    }
                }
                LabHint("최근 ${entries.size}건 중 ${rows.size}건 · OPNsense에서 기록한 로그만 표시해요.")
                error?.let { LabError(it) {
                    paused = false
                    retry++
                } }
                if (rows.isEmpty() && entries.isNotEmpty()) LabHint("검색 조건에 맞는 로그가 없어요.")
            }
        }
        items(rows, key = { it.id }) { entry -> OpnLogRow(entry) }
    }
}

@Composable
private fun OpnLogRow(entry: OpnLogEntry) {
    val color = when (entry.category) {
        "허용" -> Tokens.success
        "차단" -> Tokens.danger
        else -> Tokens.accent
    }
    val action = if (entry.category == "기타") entry.action.uppercase() else entry.category
    val direction = when (entry.direction) {
        "in" -> "수신"
        "out" -> "송신"
        else -> entry.direction
    }
    LabCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(action, fontWeight = FontWeight.Bold, color = color, fontSize = 16.sp)
            Text(listOf(entry.nic, direction, entry.protocol).filter { it.isNotEmpty() }.joinToString(" · "),
                modifier = Modifier.weight(1f), color = Tokens.subdued, fontSize = 14.sp)
            LabHint(entry.time)
        }
        Text("${entry.source}  →  ${entry.destination}", color = Tokens.text, fontSize = 16.sp,
            lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
        val rule = listOf(entry.label, entry.reason).filter { it.isNotBlank() }.joinToString(" · ")
        if (rule.isNotEmpty()) LabHint(rule)
    }
}
