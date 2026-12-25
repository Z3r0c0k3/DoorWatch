package dev.frontconsole.launcher

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

private fun bytes(value: Long?): String {
    if (value == null) return "—"
    val units = listOf("B", "KiB", "MiB", "GiB", "TiB")
    var number = value.toDouble()
    var index = 0
    while (number >= 1024 && index < units.lastIndex) {
        number /= 1024.0
        index++
    }
    return String.format(Locale.ROOT, if (number % 1.0 == 0.0) "%.0f %s" else "%.1f %s", number, units[index])
}

private fun percent(cpu: Double?) = cpu?.let { "${(it * 100).roundToInt()}%" } ?: "—"
private fun duration(seconds: Long?) = when {
    seconds == null -> "—"
    seconds >= 86400 -> "${seconds / 86400}일 ${seconds / 3600 % 24}시간"
    seconds >= 3600 -> "${seconds / 3600}시간 ${seconds / 60 % 60}분"
    seconds >= 60 -> "${seconds / 60}분"
    else -> "${seconds}초"
}

private val PveGuest.title get() = name.ifEmpty { label }
private val PveGuest.stateLabel get() = when {
    template -> "템플릿"
    locked -> "작업 중"
    running -> "실행 중"
    status == "stopped" -> "꺼짐"
    status == "paused" -> "일시 정지"
    else -> "확인 필요"
}

private sealed class Change(val guest: PveGuest) {
    class Power(guest: PveGuest, val action: PvePower) : Change(guest)
    class Resize(val config: PveConfig, val cores: String, val memory: String) : Change(config.guest)
}

@Composable
internal fun PvePanel(api: LabApi, onBack: () -> Unit) {
    val foreground = labForeground()
    val scope = rememberCoroutineScope()
    var cluster by remember(api) { mutableStateOf<PveCluster?>(null) }
    var error by remember(api) { mutableStateOf<String?>(null) }
    var reload by remember(api) { mutableIntStateOf(0) }
    var selected by rememberSaveable(api.origin) { mutableStateOf<String?>(null) }
    val guest = cluster?.guests?.firstOrNull { it.key == selected }
    var busy by remember(api) { mutableStateOf(false) }
    var loading by remember(selected) { mutableStateOf(false) }
    var config by remember(selected) { mutableStateOf<PveConfig?>(null) }
    var confirm by remember(selected) { mutableStateOf<Change?>(null) }
    var notice by remember(selected) { mutableStateOf<String?>(null) }
    var failure by remember(selected) { mutableStateOf<String?>(null) }
    val browser = LocalUriHandler.current
    val overviewScroll = rememberLazyListState()
    val detailScroll = rememberLazyListState()

    fun openConsole(target: PveGuest, serial: Boolean = false) {
        try {
            browser.openUri(target.consoleUrl(api.origin, serial))
        } catch (_: Exception) {
            failure = "브라우저에서 콘솔을 열 수 없어요. 브라우저 설치 상태와 서버 주소를 확인해 주세요."
        }
    }

    LabBusy(busy)
    BackHandler {
        when {
            busy -> Unit
            selected != null -> selected = null
            else -> onBack()
        }
    }
    LaunchedEffect(api, foreground, reload, busy) {
        if (!foreground || busy) return@LaunchedEffect
        while (isActive) {
            try {
                cluster = pveCluster(api)
                error = null
            } catch (e: Exception) {
                error = e.labMessage()
                if (e is LabException && e.status in 400..499) break
            }
            delay(5_000)
        }
    }
    LaunchedEffect(api, selected, loading) {
        if (!loading || guest == null) return@LaunchedEffect
        try {
            config = pveConfig(api, guest)
        } catch (e: Exception) {
            failure = e.labMessage()
        } finally {
            loading = false
        }
    }

    val enabled = foreground && !busy && !loading && error == null
    val refresh = { reload++ ; Unit }
    LaunchedEffect(busy, notice, failure) {
        if (busy || notice != null || failure != null) detailScroll.scrollToItem(0)
    }
    LazyColumn(
        state = if (selected == null) overviewScroll else detailScroll,
        modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (selected != null) item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LabButton("‹ 목록", enabled = !busy) { selected = null }
                Spacer(Modifier.weight(1f))
                LabHint("Proxmox VE · 5초마다 갱신")
            }
        }
        error?.let { message -> item { LabError(message, refresh) } }
        if (cluster == null) {
            if (error == null) item { LinearProgressIndicator(Modifier.fillMaxWidth(), color = Tokens.primary) }
        } else if (selected == null) {
            val snapshot = checkNotNull(cluster)
            item {
                LabCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            LabTitle("Proxmox VE")
                            val guests = snapshot.guests.filterNot { it.template }
                            LabHint("실행 중 ${guests.count { it.running }}대 · 전체 ${guests.size}대")
                        }
                        LabButton("새로고침", onClick = refresh)
                    }
                    snapshot.nodes.forEach { node ->
                        PveHeading(node.name, node.online, if (node.online) "온라인" else "오프라인")
                        if (node.online) {
                            LabHint("CPU ${percent(node.cpu)}  ·  메모리 ${bytes(node.memory)} / ${bytes(node.maxMemory)}")
                        }
                    }
                }
            }
            if (snapshot.guests.isEmpty()) item {
                LabCard {
                    LabTitle("표시할 VM이나 CT가 없어요")
                    LabHint("게스트 목록을 보려면 API 토큰에 VM.Audit 권한이 필요해요.")
                }
            }
            items(snapshot.guests, key = { it.key }) { device ->
                LabCard(Modifier.clickable(onClickLabel = "${device.label} 상세 보기") {
                    selected = device.key
                    scope.launch { detailScroll.scrollToItem(0) }
                }) {
                    PveGuestHeader(device)
                    if (!device.template) PveUtilization(device)
                }
            }
        } else if (guest == null) {
            item { LabError("이 게스트가 목록에서 사라졌어요. 노드 이동이나 접근 권한을 확인해 주세요.", refresh) }
        } else {
            item {
                LabCard {
                    PveGuestHeader(guest)
                    PveUtilization(guest)
                    LabMetric("가상 CPU", guest.cpus?.let { "${it}개" } ?: "—")
                    LabMetric("디스크 용량", bytes(guest.diskSize))
                    LabMetric("가동 시간", duration(guest.uptime))
                    LabMetric("네트워크 수신 / 송신", "${bytes(guest.received)} / ${bytes(guest.sent)}")
                }
            }
            if (busy) item {
                LabCard {
                    LabTitle("작업 결과 확인 중")
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = Tokens.primary)
                }
            }
            failure?.let { message -> item { LabError(message) } }
            notice?.let { message -> item { LabCard { LabHint(message) } } }
            if (!guest.editable) {
                item { LabCard { LabHint("템플릿이나 잠긴 게스트, 상태를 알 수 없는 게스트는 제어할 수 없어요.") } }
            } else {
                item {
                    LabCard {
                        LabTitle("전원 관리")
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PvePower.entries.filter { guest.allows(it) }.forEach { action ->
                                LabButton(action.label, Modifier.weight(1f), enabled = enabled,
                                    primary = action == PvePower.START, danger = action == PvePower.STOP) {
                                    confirm = Change.Power(guest, action)
                                }
                            }
                        }
                    }
                }
                item {
                    LabCard {
                        LabTitle("게스트 관리")
                        LabButton(if (loading) "설정 불러오는 중" else "CPU · 메모리 변경",
                            Modifier.fillMaxWidth(), enabled = enabled) {
                            failure = null
                            notice = null
                            loading = true
                        }
                        LabButton(if (guest.vm) "VM 콘솔 열기 · noVNC" else "CT 셸 열기 · xterm.js",
                            Modifier.fillMaxWidth(), enabled = enabled && guest.running, primary = true) {
                            openConsole(guest)
                        }
                        if (guest.vm && guest.running) {
                            LabButton("시리얼 셸 열기 · xterm.js", Modifier.fillMaxWidth(), enabled = enabled) {
                                openConsole(guest, serial = true)
                            }
                            LabHint("시리얼 셸은 VM에 시리얼 포트와 로그인 터미널이 설정된 경우에만 사용할 수 있어요.")
                        }
                        LabHint(if (guest.running)
                            "기본 브라우저에서 Proxmox에 로그인해 주세요. 콘솔 접근에는 VM.Console 권한이 필요해요."
                            else "게스트를 시작하면 콘솔을 열 수 있어요.")
                    }
                }
            }
        }
    }

    config?.let { current ->
        PveResourceEditor(current, onDismiss = { config = null }) { pending ->
            config = null
            confirm = pending
        }
    }
    confirm?.let { pending ->
        val sameTarget = guest?.key == pending.guest.key && guest?.name == pending.guest.name &&
            guest?.status == pending.guest.status && guest?.editable == true
        PveConfirmation(pending, enabled && sameTarget, onDismiss = { confirm = null }) {
            if (busy || !sameTarget) return@PveConfirmation
            busy = true
            confirm = null
            notice = null
            failure = null
            scope.launch {
                try {
                    notice = when (pending) {
                        is Change.Power -> pvePower(api, pending.guest, pending.action)
                        is Change.Resize -> pveUpdate(api, pending.config, pending.cores, pending.memory)
                    }
                } catch (e: Exception) {
                    failure = e.labMessage()
                } finally {
                    busy = false
                }
            }
        }
    }
}

@Composable
private fun PveHeading(title: String, active: Boolean, status: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, Modifier.weight(1f), color = Tokens.text, fontWeight = FontWeight.Bold,
            fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val color = if (active) Tokens.success else Tokens.subdued
        Box(Modifier.size(7.dp).background(color, CircleShape))
        Text(status, color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun PveGuestHeader(device: PveGuest) {
    PveHeading(device.title, device.running && device.editable, device.stateLabel)
    LabHint("${device.label}  ·  ${device.node}")
}

@Composable
private fun PveUtilization(device: PveGuest) {
    LabHint("CPU ${percent(device.cpu)}  ·  메모리 ${bytes(device.memory)} / ${bytes(device.maxMemory)}")
    if (device.memory != null && device.maxMemory != null && device.maxMemory > 0) {
        LinearProgressIndicator(
            progress = { (device.memory.toFloat() / device.maxMemory).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(), color = Tokens.primary, trackColor = Tokens.cardAlt
        )
    }
}

@Composable
private fun PveResourceEditor(config: PveConfig, onDismiss: () -> Unit, onReview: (Change.Resize) -> Unit) {
    var cores by remember(config) { mutableStateOf(config.cores?.toString().orEmpty()) }
    var memory by remember(config) { mutableStateOf(config.memory.toString()) }
    var error by remember(config) { mutableStateOf<String?>(null) }
    val guest = config.guest
    ConsoleDialog("CPU · 메모리 변경", onDismiss, "변경 검토", onConfirm = {
        try {
            config.changes(cores, memory)
            onReview(Change.Resize(config, cores, memory))
        } catch (e: Exception) {
            error = e.labMessage()
        }
    }) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LabHint("${guest.label} · ${guest.title} · ${guest.node}")
                LabField(cores, { cores = it ; error = null },
                    if (guest.vm) "소켓당 코어 수" else "코어 수 제한", Modifier.fillMaxWidth(), number = true)
                LabHint(if (guest.vm) "현재 소켓 ${config.sockets}개에 같은 코어 수를 적용해요."
                    else "코어 수를 비우면 제한 없이 모든 코어를 사용해요.")
                LabField(memory, { memory = it ; error = null }, "메모리 (MiB)", Modifier.fillMaxWidth(), number = true)
                error?.let { Text(it, color = Tokens.danger, fontSize = 14.sp) }
            }
        }
    }
}

@Composable
private fun PveConfirmation(change: Change, enabled: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val guest = change.guest
    val action = if (change is Change.Power) change.action.label else "설정 저장"
    ConsoleDialog("${guest.label} $action", onDismiss, action, enabled, onConfirm) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LabMetric("게스트", guest.title)
                LabMetric("노드", guest.node)
                when (change) {
                    is Change.Power -> Text(change.action.explanation,
                        color = if (change.action == PvePower.STOP) Tokens.danger else Tokens.subdued)
                    is Change.Resize -> {
                        val config = change.config
                        val cores = change.cores.toIntOrNull()
                        if (config.cores != cores) {
                            val previous = config.cores?.let { it.toLong() * config.sockets } ?: "무제한"
                            val updated = cores?.let { it.toLong() * config.sockets } ?: "무제한"
                            LabMetric("전체 코어 수", "$previous → $updated")
                        }
                        if (config.memory != change.memory.toInt()) {
                            LabMetric("메모리", "${config.memory} → ${change.memory} MiB")
                        }
                        LabHint("실행 중인 게스트에도 즉시 적용될 수 있어요. 자원을 줄이면 서비스가 불안정해질 수 있어요.")
                    }
                }
                if (!enabled) Text("게스트의 현재 상태를 다시 확인해 주세요.", color = Tokens.danger)
            }
        }
    }
}
