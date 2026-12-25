package dev.frontconsole.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.json.JSONObject
import java.time.LocalTime
import java.time.format.DateTimeFormatter

private data class StatusSnapshot(
    val memory: OpnMemory?,
    val uptime: String,
    val load: String,
    val wan: List<OpnWan>?,
    val gateways: List<OpnGateway>?,
    val issues: List<String>,
    val timestamp: String
)

private suspend fun readStatus(api: LabApi): StatusSnapshot = coroutineScope {
    val issues = mutableListOf<String>()
    suspend fun <T> section(label: String, privilege: String = OpnStatusData.DASHBOARD, read: suspend () -> T): T? = try {
        read()
    } catch (e: Exception) {
        issues += "$label · ${e.opnReadMessage(privilege)}"
        null
    }
    // Each sub-page has its own ACL. Missing an optional permission shouldn't
    // hide other readings or turn an unavailable metric into zero.
    val memory = async {
        section("메모리") {
            OpnStatusData.memory(api.get(OpnStatusData.RESOURCES))
                ?: throw LabException("사용량을 읽을 수 없어요.")
        }
    }
    val time = async { section("가동 시간") { api.get(OpnStatusData.TIME) } }
    val gateways = async {
        section("게이트웨이", "System: Gateways") { OpnStatusData.gateways(api.get(OpnStatusData.GATEWAYS)) }
    }
    val wan = async {
        section("WAN", "Status: Interfaces") {
            val response = api.get(OpnStatusData.INTERFACES)
            OpnStatusData.wan(response, gateways.await().orEmpty())
        }
    }
    val times = time.await()
    StatusSnapshot(memory.await(), times?.opnValue("uptime").orEmpty(), times?.opnValue("loadavg").orEmpty(),
        wan.await(), gateways.await(), issues.distinct(), LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")))
}

@Composable
internal fun OpnStatusPanel(api: LabApi) {
    var snapshot by remember(api) { mutableStateOf<StatusSnapshot?>(null) }
    var cpu by remember(api) { mutableStateOf<Int?>(null) }
    var cpuIssue by remember(api) { mutableStateOf<String?>(null) }
    var paused by remember(api) { mutableStateOf(false) }
    var retry by remember(api) { mutableIntStateOf(0) }
    var refreshing by remember(api) { mutableStateOf(false) }
    val running = labForeground() && !paused

    LaunchedEffect(api, running, retry) {
        if (!running) return@LaunchedEffect
        while (isActive) {
            refreshing = true
            try {
                snapshot = readStatus(api)
            } finally {
                refreshing = false
            }
            delay(10_000)
        }
    }
    LaunchedEffect(api, running, retry) {
        if (!running) return@LaunchedEffect
        cpu = null
        cpuIssue = null
        while (isActive) {
            var sampled = false
            try {
                api.stream(OpnStatusData.CPU) { event ->
                    if (event.isNotBlank()) {
                        val value = runCatching { OpnStatusData.cpu(JSONObject(event)) }.getOrNull()
                        if (value != null) withContext(Dispatchers.Main.immediate) {
                            sampled = true
                            cpu = value
                            cpuIssue = null
                        }
                    }
                }
                if (!sampled) throw LabException("사용률을 읽을 수 없어요.")
            } catch (e: Exception) {
                val message = e.opnReadMessage(OpnStatusData.DASHBOARD)
                cpu = null
                cpuIssue = message
                if (e is LabException && e.status in listOf(401, 403, 404)) break
            }
            // The appliance deliberately closes event streams at intervals.
            delay(if (cpuIssue == null) 1_000 else 15_000)
        }
    }

    val status = snapshot
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            LabCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        LabTitle("OPNsense")
                        LabHint(when {
                            paused -> "일시정지"
                            status == null -> "상태 확인 중"
                            else -> "${status.timestamp} 조회 · 10초 간격"
                        })
                    }
                    LabButton(if (paused) "계속 보기" else "일시정지") { paused = !paused }
                }
                if (refreshing && status == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OpnGauge("CPU", cpu, Modifier.weight(1f))
                    OpnGauge("메모리", status?.memory?.percent, Modifier.weight(1f))
                }
                status?.memory?.let { LabMetric("메모리", it.sizes) }
                status?.uptime?.takeIf { it.isNotBlank() }?.let { LabMetric("가동 시간", it) }
                status?.load?.takeIf { it.isNotBlank() }?.let { LabMetric("평균 부하", it) }
                val issues = status?.issues.orEmpty() + listOfNotNull(cpuIssue?.let { "CPU · $it" })
                if (issues.isNotEmpty()) LabError(issues.joinToString("\n")) {
                    paused = false
                    retry++
                }
            }
        }
        if (status?.wan?.isEmpty() == true) item {
            LabCard {
                LabTitle("인터넷 연결")
                LabHint("WAN 인터페이스나 기본 경로를 찾을 수 없어요.")
            }
        }
        items(status?.wan.orEmpty()) { wan ->
            LabCard {
                LabTitle("인터넷 연결 · ${wan.name}")
                LabMetric("링크 상태", wan.status.ifBlank { "확인 불가" })
                LabMetric("외부 IP · WAN", wan.ipv4.ifBlank { "IPv4 없음" })
                if (wan.ipv6.isNotEmpty()) LabMetric("IPv6", wan.ipv6)
                if (wan.link.isNotEmpty() && wan.link != "NONE") LabMetric("연결 방식", wan.link)
                if (wan.media.isNotEmpty()) LabMetric("링크 속도", wan.media)
                if (wan.behindNat) LabHint("WAN에 사설 또는 공유 주소가 할당됐어요. 인터넷에 보이는 공인 IP는 다를 수 있어요.")
            }
        }
        if (status?.gateways != null) item {
            LabCard {
                LabTitle("게이트웨이")
                if (status.gateways.isEmpty()) LabHint("사용 중인 게이트웨이가 없어요.")
                status.gateways.forEach { gw ->
                    val name = if (gw.primary) "${gw.name} · 기본" else gw.name
                    LabMetric(name, gw.status.ifBlank { "상태 미확인" })
                    val fields = listOf(gw.address, gw.delay.takeIf { it.isNotEmpty() }?.let { "지연 $it" },
                        gw.loss.takeIf { it.isNotEmpty() }?.let { "손실 $it" }).filterNotNull().filter { it.isNotEmpty() }
                    if (fields.isNotEmpty()) LabHint(fields.joinToString(" · "))
                }
            }
        }
    }
}

@Composable
private fun OpnGauge(label: String, percent: Int?, modifier: Modifier) {
    Column(modifier.background(Tokens.cardAlt, RoundedCornerShape(16.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, color = Tokens.subdued, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Text(percent?.let { "$it%" } ?: "—", color = Tokens.text, fontSize = 23.sp, fontWeight = FontWeight.Bold)
        val color = when {
            percent == null -> Tokens.line
            percent >= 90 -> Tokens.danger
            else -> Tokens.primary
        }
        Box(Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(8.dp)).background(Tokens.line)) {
            if (percent != null) Box(Modifier.fillMaxHeight().fillMaxWidth(percent / 100f).background(color))
        }
    }
}
