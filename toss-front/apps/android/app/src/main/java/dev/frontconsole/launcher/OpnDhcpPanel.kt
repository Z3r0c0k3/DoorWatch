package dev.frontconsole.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val DHCP_WARNING = "Dnsmasq와 방화벽 설정을 다시 불러와요. 대기 중인 다른 설정도 함께 적용될 수 있어요."
private val dhcpTime = DateTimeFormatter.ofPattern("MM.dd HH:mm")

private fun leaseTime(seconds: Long?) = when (seconds) {
    null -> "알 수 없음"
    0L -> "무제한"
    else -> runCatching { Instant.ofEpochSecond(seconds).atZone(ZoneId.systemDefault()).format(dhcpTime) }
        .getOrDefault("알 수 없음")
}

@Composable
internal fun OpnDhcpPanel(api: LabApi) {
    val leases = rememberOpnGrid(api, "Services: Dnsmasq DNS/DHCP: Settings", period = 5_000L) { opnLeases(api) }
    var dialog by remember(api) { mutableStateOf<OpnDhcpForm?>(null) }
    var query by remember(api) { mutableStateOf("") }
    val rows = leases.data.orEmpty().filter { row ->
        query.isBlank() || listOf(row.ip, row.mac, row.name, row.network, row.manufacturer)
            .any { it.contains(query.trim(), ignoreCase = true) }
    }
    LazyColumn(Modifier.fillMaxSize(), state = leases.scroll, contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            LabCard {
                LabTitle("Dnsmasq · DHCP 임대")
                LabHint("5초마다 갱신 · IPv4는 MAC 주소로 고정할 수 있어요.")
                leases.data?.let { LabMetric("표시 중", "${rows.size} / ${it.size}대") }
                OpnGridStatus(leases, api, OP_DHCP_APPLY, DHCP_WARNING)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LabButton("새로고침", Modifier.weight(1f), !leases.loading && !leases.saving) { leases.revision++ }
                    LabButton("IP 직접 예약", Modifier.weight(1f), leases.editable, primary = true) {
                        dialog = OpnDhcpForm("", "", "", null)
                    }
                }
                OpnWebButton("OPNsense에서 예약 관리", api.origin + "/ui/dnsmasq/settings#hosts", !leases.saving)
                LabField(query, { query = it }, "장치 이름, IP, MAC, 네트워크 검색")
                if (leases.data != null && rows.isEmpty()) {
                    LabHint(if (query.isBlank()) "현재 임대 내역이 없어요." else "일치하는 임대 내역이 없어요.")
                }
            }
        }
        items(rows) { lease ->
            LabCard {
                LabTitle(lease.name.ifEmpty { lease.ip })
                if (lease.name.isNotEmpty()) LabMetric("IP 주소", lease.ip)
                LabMetric("할당", if (lease.reserved) "고정" else "동적")
                if (lease.network.isNotEmpty()) LabMetric("네트워크", lease.network)
                if (lease.mac.isNotEmpty()) LabMetric("MAC 주소", lease.mac)
                if (lease.manufacturer.isNotEmpty()) LabMetric("제조사", lease.manufacturer)
                LabMetric("임대 만료", leaseTime(lease.expires))
                if (lease.canReserve) {
                    LabButton("고정 IP 예약", enabled = leases.editable) {
                        val form = OpnDhcpForm(lease.ip, lease.mac, lease.name.substringBefore('.'), lease)
                        dialog = if (form.error() == null) form else form.copy(name = "")
                    }
                }
            }
        }
    }
    dialog?.let { initial ->
        OpnDhcpDialog(initial, leases.editable, dismiss = { dialog = null }) { confirmed ->
            dialog = null
            leases.submit("${confirmed.ip} 예약을 적용했어요. 장치가 임대를 갱신하면 새 주소를 받아요.") {
                confirmed.commit(api)
            }
        }
    }
}

@Composable
private fun OpnDhcpDialog(initial: OpnDhcpForm, enabled: Boolean, dismiss: () -> Unit,
                          submit: (OpnDhcpForm) -> Unit) {
    var form by remember(initial) { mutableStateOf(initial) }
    var review by remember(initial) { mutableStateOf(false) }
    val error = form.error()
    if (!review) {
        ConsoleDialog("고정 IP 예약", dismiss, "내용 확인", enabled && error == null, { review = true }) {
            if (initial.lease == null) {
                item { LabField(form.mac, { form = form.copy(mac = it.trim()) }, "MAC 주소") }
            } else {
                item { LabMetric("MAC 주소", initial.mac) }
                item { LabMetric("현재 IP", initial.ip) }
            }
            item { LabField(form.ip, { form = form.copy(ip = it.trim()) }, "예약할 IPv4 주소") }
            item { LabField(form.name, { form = form.copy(name = it.trim()) }, "호스트 이름 (선택)") }
            item { LabHint("장치와 같은 서브넷에서 다른 장치가 사용하지 않는 주소를 입력해 주세요.") }
            if (error != null) item { LabHint(error) }
            if (!enabled) item { LabError("임대 목록을 불러온 후 다시 시도해 주세요.") }
        }
    } else {
        ConsoleDialog("이 주소를 예약할까요?", dismiss, "예약 및 적용", enabled && error == null, { submit(form) }) {
            if (form.name.isNotEmpty()) item { LabMetric("호스트 이름", form.name) }
            item { LabMetric("MAC 주소", form.mac) }
            item { LabMetric("고정 IP", form.ip) }
            item { LabHint("기존 임대는 유지되고 장치가 다음에 DHCP 요청을 보낼 때 적용돼요.") }
            item { LabHint(DHCP_WARNING) }
            if (!enabled) item { LabError("임대 목록을 불러온 후 다시 시도해 주세요.") }
            item { LabButton("다시 수정") { review = false } }
        }
    }
}
