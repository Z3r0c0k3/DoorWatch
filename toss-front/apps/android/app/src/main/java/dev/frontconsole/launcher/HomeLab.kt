package dev.frontconsole.launcher

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private enum class LabTab(val label: String, val service: LabService? = null) {
    HOME("개요"), PVE("VM · CT", LabService.PVE), WAN("회선 상태", LabService.OPN),
    NAT("포트포워딩", LabService.OPN), DHCP("DHCP", LabService.OPN), LOGS("방화벽 로그", LabService.OPN)
}

internal suspend fun labCheck(service: LabService, api: LabApi) =
    if (service == LabService.PVE) pveCheck(api) else opnCheck(api)

@Composable
internal fun HomeLab(onExit: () -> Unit) {
    val context = LocalContext.current
    val vault = remember { LabVault(context.applicationContext) }
    val profiles = remember { mutableStateMapOf<LabService, LabProfile>() }
    val failures = remember { mutableStateMapOf<LabService, Boolean>() }
    var loaded by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf(LabTab.HOME) }
    var setup by rememberSaveable { mutableStateOf<LabService?>(null) }
    val busy = remember { mutableStateOf(false) }
    LaunchedEffect(vault) {
        for (service in LabService.entries) {
            val result = withContext(Dispatchers.IO) { runCatching { vault.load(service) } }
            result.getOrNull()?.let { profiles[service] = it }
            if (result.isFailure) failures[service] = true
        }
        loaded = true
    }
    val back: () -> Unit = {
        when {
            busy.value -> Unit
            setup != null -> setup = null
            tab != LabTab.HOME -> tab = LabTab.HOME
            else -> onExit()
        }
    }
    BackHandler(onBack = back)
    CompositionLocalProvider(LocalLabBusy provides busy) {
        Column(Modifier.fillMaxSize().background(Tokens.card).safeDrawingPadding()
            .background(Tokens.background).imePadding()) {
            Row(Modifier.fillMaxWidth().background(Tokens.card).height(62.dp).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(back, enabled = !busy.value) {
                    Glyph(Symbol.DOWN, Tokens.text, Modifier.rotate(90f), "뒤로")
                }
                Text(if (setup == null) "홈랩" else "홈랩 연결", Modifier.weight(1f),
                    color = Tokens.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                if (busy.value) {
                    CircularProgressIndicator(Modifier.padding(end = 18.dp).size(22.dp), strokeWidth = 2.dp)
                } else if (setup == null && loaded) {
                    TextButton({ setup = tab.service ?: LabService.PVE }) {
                        Glyph(Symbol.HUB, Tokens.accent, Modifier.size(19.dp))
                        Text("연결 설정", Modifier.padding(start = 6.dp), fontWeight = FontWeight.SemiBold, color = Tokens.accent)
                    }
                }
            }
            if (setup == null) {
                LabTabs(tab, !busy.value) { tab = it }
            } else {
                Row(Modifier.fillMaxWidth().background(Tokens.card).padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LabService.entries.forEach { target ->
                        LabButton(target.label, Modifier.weight(1f), enabled = !busy.value,
                            primary = setup == target) { setup = target }
                    }
                }
            }
            val service = setup ?: tab.service
            val profile = profiles[service]
            val client = remember(profile) { profile?.let { LabHttp(it) } }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    !loaded -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    service == null -> LabOverview(profiles, failures,
                        open = { tab = it }, settings = { setup = it })
                    setup != null || client == null -> key(service, profile) {
                        LabSetup(service, vault, profile, failures[service] == true) { next ->
                            if (next == null) profiles.remove(service) else profiles[service] = next
                            failures.remove(service)
                            setup = null
                            if (next == null) tab = LabTab.HOME
                            else if (service != tab.service)
                                tab = if (service == LabService.PVE) LabTab.PVE else LabTab.WAN
                        }
                    }
                    else -> key(tab, client) {
                        when (tab) {
                            LabTab.PVE -> PvePanel(client, back)
                            LabTab.WAN -> OpnStatusPanel(client)
                            LabTab.NAT -> OpnNatPanel(client)
                            LabTab.DHCP -> OpnDhcpPanel(client)
                            LabTab.LOGS -> OpnLogsPanel(client)
                            LabTab.HOME -> Unit
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LabTabs(selected: LabTab, enabled: Boolean, open: (LabTab) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().background(Tokens.card)) {
        val scroll = rememberScrollState()
        val width = (maxWidth / LabTab.entries.size).coerceAtLeast(82.dp)
        LaunchedEffect(selected, scroll.maxValue) {
            if (scroll.maxValue in 1 until Int.MAX_VALUE)
                scroll.animateScrollTo(scroll.maxValue * selected.ordinal / LabTab.entries.lastIndex)
        }
        Row(Modifier.horizontalScroll(scroll).selectableGroup()) {
            LabTab.entries.forEach { section ->
                val active = selected == section
                Box(Modifier.width(width).height(47.dp)
                    .selectable(active, enabled, Role.Tab) { open(section) }, contentAlignment = Alignment.Center) {
                    Text(section.label, color = if (active) Tokens.accent else Tokens.subdued, fontSize = 14.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
                    if (active) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth(.72f).height(3.dp)
                        .background(Tokens.primary, CircleShape))
                }
            }
        }
    }
}

@Composable
private fun LabOverview(profiles: Map<LabService, LabProfile>, failures: Map<LabService, Boolean>,
                        open: (LabTab) -> Unit, settings: (LabService) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LabService.entries.forEach { service ->
            item(key = service.name) {
                val profile = profiles[service]
                val pve = service == LabService.PVE
                val foreground = labForeground()
                var result by remember(profile) { mutableStateOf<String?>(null) }
                var error by remember(profile) { mutableStateOf<String?>(null) }
                LaunchedEffect(profile, foreground) {
                    if (profile == null || !foreground) return@LaunchedEffect
                    val api = LabHttp(profile)
                    while (isActive) {
                        try {
                            result = labCheck(service, api)
                            error = null
                        } catch (e: Exception) {
                            error = e.labMessage()
                            result = null
                            if (e is LabException && e.status in 400..499) break
                        }
                        delay(30_000)
                    }
                }
                LabCard {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Pictogram(if (pve) "sync" else "homelab", Modifier.size(50.dp))
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            LabTitle(service.label)
                            LabHint(if (pve) "가상화 서버" else "라우터 · 방화벽")
                        }
                        val status = when {
                            failures[service] == true -> "키 확인 필요"
                            profile == null -> "연결 전"
                            error != null -> "연결 확인"
                            result != null -> "연결됨"
                            else -> "확인 중"
                        }
                        val color = when {
                            error != null || failures[service] == true -> Tokens.danger
                            result != null -> Tokens.success
                            else -> Tokens.subdued
                        }
                        Text(status, Modifier.background(color.copy(.11f), CircleShape)
                            .padding(horizontal = 11.dp, vertical = 6.dp), color = color,
                            fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                    if (error != null) LabError(error!!)
                    else LabHint(result ?: if (pve) "VM과 CT의 자원, 전원 상태와 콘솔을 관리해요."
                        else "인터넷 연결, 포트포워딩과 IP 할당을 관리해요.")
                    if (profile == null || error != null) {
                        LabButton(if (profile == null) "연결하기" else "연결 설정", Modifier.fillMaxWidth(),
                            primary = pve && profile == null) { settings(service) }
                    }
                    if (profile != null) LabButton(if (pve) "VM · CT 보기" else "회선 상태 보기",
                        Modifier.fillMaxWidth()) { open(if (pve) LabTab.PVE else LabTab.WAN) }
                }
            }
        }
        item {
            LabCard {
                LabTitle("네트워크 관리")
                val shortcuts = listOf(
                    Triple(LabTab.NAT, "포트포워딩", "Destination NAT"),
                    Triple(LabTab.DHCP, "IP 할당", "Dnsmasq · 고정 IP"),
                    Triple(LabTab.LOGS, "방화벽 로그", "실시간 허용 및 차단 기록")
                )
                shortcuts.forEachIndexed { index, (tab, label, detail) ->
                    if (index > 0) HorizontalDivider(color = Tokens.line)
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { open(tab) }
                        .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(40.dp).background(Tokens.tint, CircleShape), contentAlignment = Alignment.Center) {
                            Glyph(listOf(Symbol.HUB, Symbol.PC, Symbol.NOTES)[index], Tokens.accent, Modifier.size(21.dp))
                        }
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(label, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Tokens.text)
                            LabHint(detail)
                        }
                        Glyph(Symbol.DOWN, Tokens.subdued, Modifier.size(18.dp).rotate(-90f))
                    }
                }
            }
        }
    }
}
