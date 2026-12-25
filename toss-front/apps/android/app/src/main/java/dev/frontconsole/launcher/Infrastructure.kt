package dev.frontconsole.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal val LocalPortal = staticCompositionLocalOf<PortalHub?> { null }

@Composable
internal fun ToolShortcutCard(kind: String) {
    val terminal = kind == "nethunter_terminal"
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val vertical = maxWidth < 133.dp || maxHeight >= 136.dp
        val big = maxWidth > 214.dp
        val size = if (vertical) minOf(maxHeight * .47f, maxWidth * .65f, 68.dp)
            else if (big) 54.dp else 36.dp
        val label = if (terminal && maxWidth < 133.dp) "Terminal" else if (terminal) "NetHunter Terminal" else "NetHunter"
        val labelSize = if (maxWidth < 100.dp) 11.sp else 16.sp
        if (vertical) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Pictogram(kind, Modifier.size(size))
                Text(label,
                    Modifier.padding(top = 5.dp), fontWeight = FontWeight.SemiBold, color = Tokens.text,
                    fontSize = labelSize, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = if (big) 20.dp else 11.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Pictogram(kind, Modifier.size(size))
                Column(Modifier.weight(1f).padding(start = if (big) 15.dp else 9.dp)) {
                    Text("NetHunter", color = Tokens.text, fontSize = if (big) 20.sp else 15.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (terminal) Text("Terminal", color = Tokens.subdued, fontSize = if (big) 16.sp else 13.sp,
                        maxLines = 1, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

private val PortalClip.label get() = when (kind) {
    "text" -> "텍스트"
    "image" -> "이미지"
    else -> "파일 ${files.size}개"
}

private fun formatSize(size: Int): String = when {
    size >= 1_048_576 -> "%.1f MiB".format(size / 1048576.0)
    size >= 1024 -> "%.1f KiB".format(size / 1024.0)
    else -> "$size B"
}

@Composable
internal fun InfrastructureCard(kind: String, pc: PcState, edit: Boolean, actions: WidgetActions) {
    val portal = LocalPortal.current ?: return
    val state by portal.state.collectAsStateWithLifecycle()
    val clip = state.clip
    val selected = state.selected
    val title = when (kind) {
        "sync" -> "PC 동기화"
        "pc_controls" -> "미디어 · 볼륨"
        "clipboard" -> "클립보드"
        else -> "홈랩"
    }
    val detail = when (kind) {
        "sync" -> when {
            selected != null -> "${selected.name} 연결됨"
            state.pcs.isNotEmpty() -> "제어할 PC 선택"
            else -> pc.label
        }
        "pc_controls" -> state.feedback ?: when {
            selected == null -> "PC 연결하기"
            !selected.enabled -> "PC에서 제어 켜기"
            else -> selected.name
        }
        "clipboard" -> if (clip == null) "공유한 항목이 없어요" else "${clip.sender} · ${clip.label}"
        else -> "Proxmox · OPNsense"
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val tiny = maxWidth < 130.dp
        val iconSize = minOf(maxHeight * .45f, 46.dp)
        val tall = maxHeight >= 134.dp
        val horizontal = !tall && maxWidth >= 200.dp
        val large = maxWidth >= 222.dp && maxHeight >= 215.dp
        val media = kind == "pc_controls" && maxHeight >= 148.dp && !tiny
        val active = kind == "sync" && selected != null || kind == "clipboard" && clip != null
        if (tiny) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                Pictogram(kind, Modifier.size(iconSize))
                Text(title, color = Tokens.text, fontWeight = FontWeight.SemiBold,
                    fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            return@BoxWithConstraints
        }
        // Never guess which Mac to control when more than one is online. The dialog lists them all.
        val mac = if (kind == "sync" && maxWidth >= 144.dp &&
            maxHeight >= 80.dp + with(LocalDensity.current) { 63.sp.toDp() }) {
            state.pcs.singleOrNull { it.platform == "macos" }?.takeIf { it.display?.enabled == true }
        } else null
        val bigTitle = large && mac == null
        val headerIcon = large && media || horizontal || mac != null && maxWidth >= 190.dp
        val pad = when {
            mac != null -> if (large) 14.dp else 10.dp
            large -> 22.dp
            media -> 9.dp
            else -> 13.dp
        }
        Column(Modifier.fillMaxSize().padding(pad), verticalArrangement = Arrangement.Center) {
            if (!media && tall && mac == null) {
                Pictogram(kind, Modifier.size(if (large) 64.dp else 42.dp))
                Spacer(Modifier.height(if (large) 17.dp else 8.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, color = Tokens.text, fontWeight = FontWeight.Bold, maxLines = 1,
                        fontSize = if (bigTitle) 21.sp else 16.sp, lineHeight = if (bigTitle) 28.sp else 20.sp)
                    Row(Modifier.padding(top = if (bigTitle) 6.dp else 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (active) Box(Modifier.padding(end = 6.dp).size(7.dp).background(Tokens.success, CircleShape))
                        Text(detail, color = when {
                            active -> Tokens.success
                            kind == "sync" || media && state.feedback != null -> Tokens.accent
                            else -> Tokens.subdued
                        }, fontWeight = FontWeight.Medium, fontSize = if (bigTitle) 16.sp else 13.sp,
                            lineHeight = if (bigTitle) 22.sp else 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (headerIcon) Pictogram(kind, Modifier.size(42.dp))
            }
            if (media) {
                Spacer(Modifier.height(if (large) 16.dp else 5.dp))
                MediaButtons(state, portal, edit, if (large) 51 else 41, actions.enterEdit, actions.hub)
            } else if (large && kind == "sync" && state.pcs.size > 1) {
                Spacer(Modifier.height(if (mac == null) 14.dp else 8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.pcs.take(2).forEach { device ->
                        val chosen = device == selected
                        Box(Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                            .background(if (chosen) Tokens.tint else Tokens.cardAlt)
                            .then(if (edit) Modifier else Modifier.selectable(chosen) { portal.select(device.id) })
                            .padding(vertical = 10.dp, horizontal = 6.dp), contentAlignment = Alignment.Center) {
                            Text(device.name, color = if (chosen) Tokens.accent else Tokens.text,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                        }
                    }
                }
            }
            if (mac != null) {
                Spacer(Modifier.height(if (large) 12.dp else 7.dp))
                MacDisplayControl(mac, portal, compact = true, edit = edit)
            }
        }
    }
}

@Composable
internal fun PcSelector(state: PortalState, portal: PortalHub, showDisplays: Boolean = false) {
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (state.pcs.isEmpty()) {
            Text("PC에서 Front PORTAL을 열고 연결해 주세요.", color = Tokens.subdued, fontSize = 14.sp)
        } else {
            Text("미디어를 제어할 PC", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            state.pcs.forEach { device ->
                val chosen = device == state.selected
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(if (chosen) Tokens.tint else Tokens.cardAlt)
                    .selectable(chosen, role = Role.RadioButton) { portal.select(device.id) }.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Glyph(Symbol.PC, if (chosen) Tokens.accent else Tokens.subdued)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(device.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val platform = if (device.platform == "macos") "macOS" else "Windows"
                        val status = if (device.enabled) "제어 가능" else "미디어 제어 꺼짐"
                        Text("$platform · $status", fontSize = 13.sp, color = Tokens.subdued)
                    }
                    if (chosen) Glyph(Symbol.CHECK, Tokens.accent)
                }
            }
            if (showDisplays) state.pcs.filter { it.platform == "macos" }.forEach { mac ->
                Spacer(Modifier.height(6.dp))
                MacDisplayControl(mac, portal)
            }
        }
    }
}

@Composable
private fun MacDisplayControl(mac: PortalPc, portal: PortalHub, compact: Boolean = false, edit: Boolean = false) {
    val display = mac.display
    val pending = mac.change is DisplayChange.Pending
    val result = mac.change as? DisplayChange.Finished
    val status = when {
        pending -> "전환 중"
        result != null -> result.message
        display?.enabled == true && display.main == null && (display.builtin || display.right) -> "다른 화면"
        else -> null
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(if (compact) "Mac 주 화면" else "Mac 주 화면 · ${mac.name}", Modifier.weight(1f),
            color = Tokens.text, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontSize = if (compact) 13.sp else 17.sp, lineHeight = if (compact) 18.sp else 23.sp)
        if (status != null) Text(status, Modifier.padding(start = 4.dp), maxLines = 1,
            color = when (result?.success) { true -> Tokens.success; false -> Tokens.danger; null -> Tokens.accent },
            fontSize = if (compact) 12.sp else 14.sp, lineHeight = 18.sp)
    }
    if (display?.enabled == true) {
        Row(Modifier.fillMaxWidth().padding(top = if (compact) 5.dp else 3.dp)
            .background(Tokens.cardAlt, RoundedCornerShape(15.dp)).padding(3.dp).selectableGroup()) {
            MacScreen.entries.forEach { screen ->
                val chosen = display.main == screen
                val enabled = display.available(screen) && !pending
                Box(Modifier.weight(1f).height(if (compact) 40.dp else 48.dp).clip(RoundedCornerShape(12.dp))
                    .background(if (chosen) Tokens.primary else Color.Transparent)
                    .then(if (edit) Modifier else Modifier.selectable(chosen, enabled, Role.RadioButton) {
                        portal.switchDisplay(mac.id, screen)
                    }), contentAlignment = Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (chosen && !compact) Glyph(Symbol.CHECK, Color.White, Modifier.padding(end = 5.dp).size(16.dp))
                        Text(if (compact) screen.label else if (screen == MacScreen.BUILTIN) "MacBook 내장" else "오른쪽 모니터",
                            color = when {
                                chosen -> Color.White
                                enabled -> Tokens.text
                                else -> Tokens.subdued.copy(alpha = .62f)
                            }, fontWeight = FontWeight.SemiBold, fontSize = if (compact) 13.sp else 15.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
    if (!compact) {
        val hint = when {
            display == null -> "Mac에서 Front PORTAL을 최신 버전으로 업데이트해 주세요."
            !display.enabled -> "Mac 앱의 인프라 제어에서 ‘프론트2에서 전환 허용’을 켜 주세요."
            !display.builtin && !display.right -> "Mac에서 디스플레이 연결과 확장 모드 설정을 확인해 주세요."
            !display.right -> "외장 모니터를 연결하고 Mac 앱에서 오른쪽 모니터를 지정해 주세요."
            !display.builtin -> "MacBook을 열고 내장 화면을 켜 주세요."
            else -> "Mac의 주 화면만 바뀌어요. 모니터의 입력 소스는 그대로예요."
        }
        Text(hint, color = Tokens.subdued, fontSize = 13.sp, lineHeight = 19.sp)
    }
}

private data class MediaKey(val id: String, val label: String, val symbol: Symbol)
private val rows = listOf(
    listOf(MediaKey("previous", "이전 곡", Symbol.PREVIOUS), MediaKey("play_pause", "재생 또는 일시 정지", Symbol.PLAY_PAUSE),
        MediaKey("next", "다음 곡", Symbol.NEXT)),
    listOf(MediaKey("volume_down", "볼륨 줄이기", Symbol.QUIETER), MediaKey("mute", "음소거 전환", Symbol.MUTE),
        MediaKey("volume_up", "볼륨 높이기", Symbol.LOUDER))
)

@Composable
private fun MediaButtons(state: PortalState, portal: PortalHub, edit: Boolean, height: Int,
                         onLongPress: () -> Unit, onConnect: () -> Unit) {
    val pc = state.selected
    Column(verticalArrangement = Arrangement.spacedBy(if (height > 48) 8.dp else 4.dp)) {
        rows.forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (height > 48) 8.dp else 4.dp)) {
                row.forEach { key ->
                    val highlight = key.id == "play_pause" && pc?.enabled == true
                    Box(Modifier.weight(1f).height(height.dp).clip(RoundedCornerShape(15.dp))
                        .background(if (highlight) Tokens.primary else Tokens.cardAlt)
                        .then(if (edit) Modifier else Modifier.combinedClickable(role = Role.Button,
                            onLongClick = onLongPress, onClick = {
                                if (pc == null) onConnect() else portal.send(pc.id, key.id)
                            })), contentAlignment = Alignment.Center) {
                        Glyph(key.symbol, if (highlight) Color.White else if (pc?.enabled == true) Tokens.text else Tokens.subdued,
                            Modifier.size(if (height > 48) 24.dp else 21.dp), key.label)
                    }
                }
            }
        }
    }
}

@Composable
internal fun PortalDialog(panel: String, portal: PortalHub, state: PortalState, running: Boolean,
                          openHub: () -> Unit, onDismiss: () -> Unit) {
    val clip = state.clip
    if (panel == "pc_controls") {
        ConsoleDialog("미디어 · 볼륨", onDismiss) {
            if (running) item { PcSelector(state, portal) }
            item {
                MediaButtons(state, portal, false, 56, {}, openHub)
                Text(if (!running) "동기화 허브를 시작해 주세요." else state.feedback ?: "선택한 PC의 미디어 키를 제어해요.",
                    Modifier.padding(top = 14.dp),
                    color = Tokens.subdued, fontSize = 14.sp)
                TextButton(openHub) { Text("PC 동기화 설정", color = Tokens.accent) }
            }
        }
    } else {
        ConsoleDialog("클립보드", onDismiss) {
            item {
                Column(Modifier.fillMaxWidth().background(Tokens.tint, RoundedCornerShape(18.dp)).padding(16.dp)) {
                    Pictogram("clipboard", Modifier.size(46.dp))
                    Text(if (!running) "동기화 허브를 시작해 주세요" else clip?.let { "${it.sender} · ${it.label}" } ?: "공유한 항목이 없어요",
                        Modifier.padding(top = 10.dp), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    if (clip != null) {
                        val until = Instant.ofEpochMilli(clip.expiresAt).atZone(ZoneId.systemDefault())
                            .format(DateTimeFormatter.ofPattern("HH:mm"))
                        Text("${formatSize(clip.size)} · $until 자동 삭제", color = Tokens.subdued, fontSize = 14.sp)
                    }
                }
            }
            if (clip?.kind == "files") items(clip.files) { file ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text(file.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(formatSize(file.size), color = Tokens.subdued)
                }
            }
            if (clip != null) item {
                TextButton(onClick = { try { portal.clear(clip.id) } catch (_: PortalError) { /* already replaced */ } }) {
                    Text("허브에서 삭제", color = Tokens.danger)
                }
            }
            item {
                Text("PC 간 공유 방법", Modifier.padding(top = 14.dp), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text("한 PC에서 텍스트, 이미지 또는 파일을 복사하고 Front PORTAL에서 보내세요. 다른 PC에서 받은 뒤 원하는 곳에 붙여 넣을 수 있어요.",
                    Modifier.padding(vertical = 7.dp), color = Tokens.subdued, fontSize = 15.sp, lineHeight = 22.sp)
                Text("페어링한 모든 PC가 15분 동안 받을 수 있어요. 한 번에 파일 16개, 총 32 MiB까지 보낼 수 있어요.",
                    color = Tokens.subdued, fontSize = 14.sp, lineHeight = 21.sp)
                TextButton(openHub) { Text("PC 동기화 설정", color = Tokens.accent) }
            }
        }
    }
}
