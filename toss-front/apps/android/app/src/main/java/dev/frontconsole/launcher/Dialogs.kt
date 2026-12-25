package dev.frontconsole.launcher

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow

private val controlShape = RoundedCornerShape(15.dp)

// Keep the actions in reach when the keyboard leaves only a short viewport.
@Composable
internal fun ConsoleDialog(
    title: String, onDismiss: () -> Unit,
    action: String = "닫기", enabled: Boolean = true,
    onConfirm: (() -> Unit)? = null,
    secure: Boolean = false,
    content: LazyListScope.() -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
        securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit
    )) {
        Surface(
            modifier = Modifier.safeDrawingPadding().imePadding().padding(16.dp)
                .widthIn(max = 464.dp).fillMaxWidth().heightIn(max = 690.dp),
            shape = RoundedCornerShape(28.dp), color = Tokens.card, contentColor = Tokens.text
        ) {
            Column {
                LazyColumn(
                    Modifier.fillMaxWidth().weight(1f, fill = false),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    item {
                        Text(title, Modifier.semantics { heading() }.padding(bottom = 12.dp),
                            fontSize = 23.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
                    }
                    content()
                }
                Row(Modifier.padding(start = 18.dp, end = 18.dp, top = 6.dp, bottom = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (onConfirm != null) {
                        Button(onDismiss, Modifier.weight(1f).heightIn(min = 52.dp), shape = controlShape,
                            colors = ButtonDefaults.buttonColors(containerColor = Tokens.cardAlt, contentColor = Tokens.text)) {
                            Text("취소", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        }
                    }
                    Button(onConfirm ?: onDismiss, Modifier.weight(if (onConfirm == null) 1f else 1.7f).heightIn(min = 52.dp),
                        enabled = enabled, shape = controlShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Tokens.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary)) {
                        Text(action, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    }
                }
            }
        }
    }
}

@Composable
internal fun Input(value: String, hint: String, modifier: Modifier, multiline: Boolean = false, onChange: (String) -> Unit) {
    TextField(value = value, onValueChange = onChange, modifier = modifier, shape = controlShape,
        singleLine = !multiline, minLines = if (multiline) 4 else 1, maxLines = if (multiline) 7 else 1,
        placeholder = { Text(hint, color = Tokens.subdued) },
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Tokens.cardAlt, unfocusedContainerColor = Tokens.cardAlt,
            focusedTextColor = Tokens.text, unfocusedTextColor = Tokens.text, cursorColor = Tokens.accent,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent
        ))
}

@Composable
internal fun SettingSwitch(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).clip(controlShape)
        .toggleable(value, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.Medium)
        Switch(checked = value, onCheckedChange = null, colors = SwitchDefaults.colors(
            checkedTrackColor = Tokens.primary, checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
            uncheckedTrackColor = Tokens.line, uncheckedBorderColor = Color.Transparent,
            uncheckedThumbColor = Tokens.card
        ))
    }
}

@Composable
internal fun NoteDialog(note: NoteEntity?, newNoteKind: String, onDismiss: () -> Unit, onSave: (String, Boolean, Boolean) -> Unit, onDelete: () -> Unit) {
    var body by rememberSaveable(note?.id) { mutableStateOf(note?.body ?: "") }
    var pinned by rememberSaveable(note?.id) { mutableStateOf(note?.pinned ?: (newNoteKind == "pinned")) }
    ConsoleDialog(if (note == null) "새 메모" else "메모 편집", onDismiss, "저장", body.isNotBlank(),
        onConfirm = { onSave(body, pinned, note?.checklist ?: false) }) {
        item { Input(body, "메모를 입력해 주세요", Modifier.fillMaxWidth(), multiline = true) { body = it } }
        item { SettingSwitch("홈에 고정", pinned) { pinned = it } }
        if (note != null) item {
            TextButton(onClick = onDelete, modifier = Modifier.fillMaxWidth()) {
                Text("메모 삭제", color = Tokens.danger, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun MoveButton(label: String, up: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val color = if (enabled) Tokens.subdued else Tokens.line
    IconButton(onClick, enabled = enabled, modifier = Modifier.semantics { contentDescription = label }) {
        Canvas(Modifier.size(20.dp)) {
            val side = size.height * if (up) 0.63f else 0.37f
            val tip = Offset(center.x, size.height - side)
            drawLine(color, Offset(size.width * .21f, side), tip, 2.dp.toPx(), StrokeCap.Round)
            drawLine(color, tip, Offset(size.width * .79f, side), 2.dp.toPx(), StrokeCap.Round)
        }
    }
}

@Composable
internal fun PageDialog(pages: List<PageEntity>, homePage: String, resumeLast: Boolean,
                       onDismiss: () -> Unit, onAdd: (String) -> Unit, onMove: (PageEntity, Int) -> Unit,
                       onRemove: (PageEntity) -> Unit, onHome: (String) -> Unit, onResume: (Boolean) -> Unit) {
    var newTitle by rememberSaveable { mutableStateOf("") }
    var pendingRemoval by remember { mutableStateOf<String?>(null) }
    ConsoleDialog("페이지 설정", onDismiss, action = "완료") {
        item { SettingSwitch("마지막 페이지로 복귀", resumeLast, onResume) }
        item {
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Tokens.line)
            Text("기본 페이지와 순서", color = Tokens.subdued, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        itemsIndexed(pages, key = { _, page -> page.id }) { index, page ->
            val isHome = homePage == page.id
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(controlShape)
                    .selectable(isHome, role = Role.RadioButton, onClick = { onHome(page.id) }),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(isHome, onClick = null, colors = RadioButtonDefaults.colors(
                        selectedColor = Tokens.accent, unselectedColor = Tokens.subdued))
                    Text(page.title, Modifier.padding(start = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (isHome) Tokens.accent else Tokens.text, fontWeight = FontWeight.SemiBold)
                }
                MoveButton("${page.title} 위로", up = true, enabled = index > 0) { onMove(page, -1) }
                MoveButton("${page.title} 아래로", up = false, enabled = index < pages.lastIndex) { onMove(page, 1) }
                if (pages.size > 1) TextButton(onClick = { pendingRemoval = page.id },
                    modifier = Modifier.width(50.dp), contentPadding = PaddingValues(0.dp)) {
                    Text("삭제", color = Tokens.subdued)
                }
            }
            if (pendingRemoval == page.id) {
                Column(Modifier.fillMaxWidth().background(Tokens.cardAlt, controlShape).padding(12.dp)) {
                    Text("‘${page.title}’ 페이지와 위젯을 삭제할까요?", fontWeight = FontWeight.SemiBold)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton({ pendingRemoval = null }) { Text("취소", color = Tokens.subdued) }
                        TextButton({ pendingRemoval = null; onRemove(page) }) { Text("삭제", color = Tokens.danger) }
                    }
                }
            }
        }
        item {
            Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Input(newTitle, "새 페이지 이름", Modifier.weight(1f)) { newTitle = it }
                TextButton(onClick = { onAdd(newTitle); newTitle = "" }, enabled = newTitle.isNotBlank()) { Text("추가") }
            }
        }
    }
}

private val widgetNames = listOf(
    "clock" to "시계 · 날씨", "pinned" to "고정 메모", "recent" to "최근 메모", "quick" to "빠른 메모",
    "checklist" to "Google 할 일", "month" to "달력", "agenda" to "일정", "calendar_status" to "캘린더 상태",
    "next" to "다음 일정", "character" to "캐릭터", "pc_status" to "PC 상태", "sync" to "PC 동기화",
    "pc_controls" to "미디어 · 볼륨", "clipboard" to "클립보드", "apps" to "설치 앱", "nethunter" to "NetHunter",
    "nethunter_terminal" to "NetHunter Terminal", "homelab" to "홈랩", "doorwatch" to "DoorWatch")

internal val widgetSizes = listOf(1 to 1, 2 to 1, 2 to 2, 1 to 2)

@Composable
internal fun RowScope.WidgetChoice(label: String, chosen: Boolean, shape: Pair<Int, Int>? = null,
                                  enabled: Boolean = true, onClick: () -> Unit) {
    val color = when { chosen -> Tokens.accent; enabled -> Tokens.text; else -> Tokens.subdued.copy(alpha = .42f) }
    Column(Modifier.weight(1f).clip(controlShape).background(if (chosen) Tokens.tint else Tokens.cardAlt)
        .selectable(chosen, enabled = enabled, role = Role.RadioButton, onClick = onClick)
        .heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        if (shape != null) {
            Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(12.dp * shape.first, 12.dp * shape.second)
                    .background(if (!chosen && enabled) Tokens.subdued else color, RoundedCornerShape(4.dp)))
            }
            Spacer(Modifier.height(4.dp))
        }
        Text(label, color = color, fontSize = 14.sp, fontWeight = if (chosen) FontWeight.Bold else FontWeight.Medium)
    }
}

@Composable
internal fun AddWidgetDialog(page: PageEntity, existing: List<WidgetEntity>, onDismiss: () -> Unit, onAdd: (WidgetEntity) -> Unit) {
    var pickApp by rememberSaveable { mutableStateOf(false) }
    if (pickApp) {
        AppShortcutPicker(existing, onDismiss = { pickApp = false }, onAdd = onAdd)
        return
    }
    var kind by rememberSaveable { mutableStateOf("clock") }
    var choosingKind by rememberSaveable { mutableStateOf(false) }
    var size by rememberSaveable { mutableIntStateOf(0) }
    val (width, height) = widgetSizes[size]
    val seed = remember(page.id, existing, size) {
        val widget = WidgetEntity(pageId = page.id, kind = kind, col = 0, row = 0, width = width, height = height)
        suggestedPosition(widget, existing) ?: widget
    }
    var position by remember(seed) { mutableStateOf(seed) }
    val target = position.copy(kind = kind)
    val valid = remember(target, existing) { placeWidget(target, existing) != null }
    if (choosingKind) {
        ConsoleDialog("위젯 종류", { choosingKind = false }) {
            items(widgetNames.filterNot { page.id == "notes" && it.first == "checklist" }.chunked(2)) { choices ->
                Row(Modifier.padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    choices.forEach { (id, label) ->
                        WidgetChoice(label, id == kind) {
                            kind = id
                            choosingKind = false
                        }
                    }
                    if (choices.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
        return
    }
    ConsoleDialog("위젯 추가", onDismiss, if (valid) "추가" else "공간 부족", valid,
        onConfirm = { onAdd(target) }) {
        if (page.id == "tools") item {
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp).clip(controlShape).background(Tokens.tint)
                .clickable { pickApp = true }.padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Pictogram("apps", Modifier.size(30.dp), 1)
                Text("앱 바로가기", Modifier.weight(1f).padding(start = 12.dp),
                    fontWeight = FontWeight.Bold, color = Tokens.accent)
                Text("1 × 1", color = Tokens.accent, fontWeight = FontWeight.SemiBold)
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(controlShape).background(Tokens.cardAlt)
                .clickable { choosingKind = true }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("종류", Modifier.weight(1f), color = Tokens.subdued, fontSize = 14.sp)
                Text(widgetNames.first { it.first == kind }.second, color = Tokens.text,
                    fontWeight = FontWeight.SemiBold, maxLines = 1)
                Glyph(Symbol.DOWN, Tokens.subdued, Modifier.padding(start = 8.dp).size(18.dp))
            }
            Text("크기", color = Tokens.subdued, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                widgetSizes.forEachIndexed { index, shape ->
                    WidgetChoice("${shape.first} × ${shape.second}", size == index, shape) { size = index }
                }
            }
        }
        item { WidgetPositionPicker(target, existing) { position = it } }
    }
}

@Composable
internal fun HubDialog(hub: HubServer, devicesFlow: Flow<List<PairedDeviceEntity>>, onDismiss: () -> Unit, onRevoke: (String) -> Unit) {
    var running by remember(hub) { mutableStateOf(hub.running) }
    var code by remember(hub) { mutableStateOf(if (hub.running) hub.currentCode() else "") }
    var failed by remember { mutableStateOf(false) }
    val devices by devicesFlow.collectAsState(initial = emptyList())
    val paired = devices.filterNot { it.revoked }
    LaunchedEffect(hub, running) {
        while (running) {
            delay(1_000)
            code = hub.currentCode()
        }
    }
    val portal by hub.portal.state.collectAsState()
    ConsoleDialog("PC 동기화", onDismiss) {
        if (running) item { PcSelector(portal, hub.portal, showDisplays = true) }
        item {
            Text("같은 네트워크나 VPN에서 연결해 주세요. 앱을 종료하면 동기화가 멈춰요.",
                fontSize = 14.sp, lineHeight = 21.sp, color = Tokens.subdued)
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(if (running) "허브 실행 중" else "허브 꺼짐", Modifier.weight(1f),
                    fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Button(onClick = {
                    if (running) {
                        hub.stop()
                        running = false
                        code = ""
                    } else {
                        running = hub.start()
                        failed = !running
                        code = if (running) hub.currentCode() else ""
                    }
                }, shape = controlShape, colors = ButtonDefaults.buttonColors(
                    containerColor = if (running) Tokens.cardAlt else Tokens.primary,
                    contentColor = if (running) Tokens.text else MaterialTheme.colorScheme.onPrimary
                )) { Text(if (running) "허브 중지" else "허브 시작", fontWeight = FontWeight.SemiBold) }
            }
            if (failed) Text("허브를 시작할 수 없어요. 포트 사용 여부를 확인해 주세요.", color = Tokens.danger)
        }
        if (running) {
            item {
                Column(Modifier.fillMaxWidth().background(Tokens.tint, RoundedCornerShape(18.dp)).padding(16.dp)) {
                    Text("일회용 코드", fontSize = 14.sp, color = Tokens.accent, fontWeight = FontWeight.SemiBold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SelectionContainer(Modifier.weight(1f)) {
                            Text(code, fontSize = 26.sp, lineHeight = 34.sp, letterSpacing = 1.sp,
                                color = Tokens.accent, fontWeight = FontWeight.Bold)
                        }
                        TextButton(onClick = { code = hub.rotateCode() }, contentPadding = PaddingValues(4.dp)) {
                            Text("새 코드 발급", color = Tokens.accent, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Text("5분마다 새 코드로 바뀌어요.", color = Tokens.subdued, fontSize = 13.sp)
                }
            }
            item {
                SelectionContainer {
                    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("프론트2 IP 주소", color = Tokens.subdued, fontSize = 14.sp)
                        Text(hub.address, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text("TLS 8443 · 인증서 8444", color = Tokens.subdued, fontSize = 13.sp)
                        Text("인증서 SHA-256 지문", Modifier.padding(top = 10.dp), color = Tokens.subdued, fontSize = 14.sp)
                        Text(hub.fingerprint, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 20.sp)
                    }
                }
            }
        }
        if (paired.isNotEmpty()) item {
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Tokens.line)
            Text("페어링한 기기", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        }
        items(paired, key = { it.deviceId }) { device ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val name = portal.pcs.firstOrNull { it.id == device.deviceId }?.name
                Text(listOfNotNull(name, device.deviceId.take(12)).joinToString(" · "),
                    Modifier.weight(1f), color = Tokens.subdued, maxLines = 2, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = { onRevoke(device.deviceId) }) { Text("연결 해제", color = Tokens.danger) }
            }
        }
    }
}
