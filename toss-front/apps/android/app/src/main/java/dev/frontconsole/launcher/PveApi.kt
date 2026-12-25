package dev.frontconsole.launcher

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

private const val CLUSTER = "/api2/json/cluster/resources"
private val nodePattern = Regex("[A-Za-z0-9][A-Za-z0-9.-]{0,252}")
private val digestPattern = Regex("[a-fA-F0-9]{40}")
private val taskPattern = Regex("UPID:[A-Za-z0-9:@!_.~-]{1,512}:")

private fun JSONObject.field(key: String) = if (isNull(key)) "" else optString(key).trim()
private fun JSONObject.sizeOf(key: String) = optLong(key, -1L).takeIf { it >= 0L }
private fun JSONObject.load() = optDouble("cpu", -1.0).takeIf { it.isFinite() && it >= 0.0 }
private fun JSONObject.isTemplate() = field("template") in setOf("1", "true")
private fun JSONObject.data() = optJSONObject("data") ?: throw LabException("Proxmox 응답 형식을 확인해 주세요.")

internal data class PveNode(
    val name: String, val online: Boolean, val cpu: Double?, val memory: Long?, val maxMemory: Long?
)

internal enum class PvePower(val path: String, val label: String, val explanation: String) {
    START("start", "시작", "선택한 게스트를 부팅해요."),
    SHUTDOWN("shutdown", "종료", "게스트에 정상 종료를 요청해요. 실행 중인 서비스가 중단돼요."),
    REBOOT("reboot", "재시작", "재시작하는 동안 게스트의 서비스에 접속할 수 없어요."),
    STOP("stop", "강제 종료", "전원을 즉시 끕니다. 저장하지 않은 작업이 사라지고 파일이 손상될 수 있어요.")
}

internal data class PveGuest(
    val node: String, val type: String, val vmid: Int, val name: String, val status: String,
    val template: Boolean, val locked: Boolean, val cpu: Double?, val cpus: Int?,
    val memory: Long?, val maxMemory: Long?, val diskSize: Long?, val uptime: Long?,
    val received: Long?, val sent: Long?
) {
    init {
        require(nodePattern.matches(node) && ".." !in node && !node.endsWith('.'))
        require(type == "qemu" || type == "lxc")
        require(vmid in 100..999_999_999)
    }
    val key get() = "$node/$type/$vmid"
    val base get() = "/api2/json/nodes/$key"
    val vm get() = type == "qemu"
    val label get() = (if (vm) "VM " else "CT ") + vmid
    val running get() = status == "running"
    val editable get() = !locked && !template && (running || status == "stopped")
    fun allows(action: PvePower) = editable && if (action == PvePower.START) !running else running

    // These are PVE's own browser viewers. No Authorization header, API
    // token, session ticket or shell command is put into the external URL.
    fun consoleUrl(origin: String, serial: Boolean = false): String {
        val uri = URI(origin)
        require(uri.scheme == "https" && !uri.host.isNullOrEmpty() && uri.rawUserInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null && uri.path.isNullOrEmpty())
        val options = when {
            !vm -> "console=lxc&xtermjs=1"
            serial -> "console=kvm&xtermjs=1"
            else -> "console=kvm&novnc=1&resize=scale"
        }
        val title = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        return "$origin/?$options&vmid=$vmid&node=$node&vmname=$title"
    }
}

internal data class PveCluster(val nodes: List<PveNode>, val guests: List<PveGuest>)

internal suspend fun pveCluster(api: LabApi): PveCluster {
    val rows = api.get(CLUSTER).optJSONArray("data") ?: throw LabException("Proxmox 게스트 목록을 확인할 수 없어요.")
    val hosts = mutableListOf<PveNode>()
    val guests = mutableListOf<PveGuest>()
    repeat(rows.length()) { i ->
        val row = rows.optJSONObject(i) ?: return@repeat
        val node = row.field("node")
        if (!nodePattern.matches(node) || ".." in node || node.endsWith('.')) return@repeat
        val status = row.field("status")
        val type = row.field("type")
        when (type) {
            "node" -> hosts.add(PveNode(node, status == "online", row.load(), row.sizeOf("mem"), row.sizeOf("maxmem")))
            "qemu", "lxc" -> {
                val id = row.field("vmid").toIntOrNull()?.takeIf { it in 100..999_999_999 } ?: return@repeat
                guests.add(PveGuest(node, type, id, row.field("name"), status, row.isTemplate(),
                    row.field("lock").isNotEmpty(), row.load(), row.optInt("maxcpu").takeIf { it > 0 },
                    row.sizeOf("mem"), row.sizeOf("maxmem"), row.sizeOf("maxdisk"), row.sizeOf("uptime"),
                    row.sizeOf("netin"), row.sizeOf("netout")))
            }
        }
    }
    return PveCluster(hosts.sortedBy { it.name }, guests.distinctBy { it.key }.sortedBy { it.vmid })
}

internal suspend fun pveCheck(api: LabApi): String {
    val cluster = pveCluster(api)
    val count = cluster.guests.size
    return if (count == 0) "보이는 VM과 CT가 없어요. VM.Audit 권한을 확인해 주세요."
    else "VM ${cluster.guests.count { it.vm }}대 · CT ${cluster.guests.count { !it.vm }}대 · 실행 중 ${cluster.guests.count { it.running }}대"
}

internal data class PveConfig(
    val guest: PveGuest, val cores: Int?, val sockets: Int, val memory: Int,
    val digest: String, val balloon: Int, val onlineCpus: Int
) {
    // A blank CT core count is the PVE default (all CPUs). Never send an
    // unchanged option; users may have permission for just CPU or just RAM.
    fun changes(cpuText: String, ramText: String): JSONObject {
        val coresWanted = if (!guest.vm && cpuText.isBlank()) null
        else cpuText.toIntOrNull()?.takeIf { it > 0 && (guest.vm || it <= 8192) }
            ?: throw LabException("코어 수를 1 이상의 정수로 입력해 주세요.")
        val ram = ramText.toIntOrNull()?.takeIf { it >= 16 }
            ?: throw LabException("메모리를 16 MiB 이상의 정수로 입력해 주세요.")
        if (ram < balloon) throw LabException("최소 메모리 설정인 $balloon MiB 이상으로 입력해 주세요.")
        if (coresWanted != null && coresWanted.toLong() * sockets < onlineCpus) {
            throw LabException("현재 활성 vCPU ${onlineCpus}개보다 적게 지정할 수 없어요.")
        }
        val values = JSONObject().put("digest", digest)
        if (cores != coresWanted) {
            if (coresWanted == null) values.put("delete", "cores") else values.put("cores", coresWanted)
        }
        if (ram != memory) values.put("memory", ram)
        if (values.length() == 1) throw LabException("변경할 코어 수나 메모리를 입력해 주세요.")
        return values
    }
}

internal suspend fun pveConfig(api: LabApi, guest: PveGuest): PveConfig {
    val config = api.get("${guest.base}/config").data()
    if (!guest.editable || config.isTemplate() || config.field("lock").isNotEmpty()) {
        throw LabException("지금은 이 게스트의 설정을 변경할 수 없어요.")
    }
    val digest = config.field("digest")
    if (!digestPattern.matches(digest)) throw LabException("설정 버전을 확인할 수 없어 저장을 중단했어요.")
    fun integer(key: String, fallback: Int?): Int? {
        val raw = config.field(key)
        if (raw.isEmpty()) return fallback
        val value = if (key == "memory" && guest.vm) raw.removePrefix("current=") else raw
        return value.toIntOrNull()?.takeIf { it >= 0 }
            ?: throw LabException("복합 자원 설정은 Proxmox 관리 화면에서 변경해 주세요.")
    }
    return PveConfig(guest, integer("cores", if (guest.vm) 1 else null),
        integer("sockets", 1)!!, integer("memory", 512)!!, digest,
        integer("balloon", 0)!!, integer("vcpus", 0)!!)
}

// Proxmox POST returns a UPID. Never equate acceptance with completion or
// automatically replay a potentially disruptive request after a timeout.
private suspend fun pveResult(api: LabApi, guest: PveGuest, response: JSONObject, done: String): String {
    val id = response.field("data")
    val pending = "요청을 보냈어요. Proxmox 작업 내역에서 결과를 확인해 주세요."
    if (!taskPattern.matches(id) || !id.startsWith("UPID:${guest.node}:")) return pending
    repeat(8) {
        if (it > 0) delay(1_000)
        val task = try {
            api.get("/api2/json/nodes/${guest.node}/tasks/$id/status").data()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return pending
        }
        if (task.field("status") == "stopped") {
            if (task.field("exitstatus") != "OK") {
                throw LabException("작업이 정상 완료되지 않았어요. Proxmox 작업 내역을 확인해 주세요.")
            }
            return done
        }
    }
    return pending
}

internal suspend fun pvePower(api: LabApi, guest: PveGuest, action: PvePower): String {
    val current = api.get("${guest.base}/status/current").data()
    val name = current.field("name")
    if (!guest.allows(action) || guest.status != current.field("status") ||
        current.isTemplate() || current.field("lock").isNotEmpty() ||
        (guest.name.isNotEmpty() && name.isNotEmpty() && name != guest.name)) {
        throw LabException("게스트 상태가 바뀌었어요. 새로고침 후 다시 확인해 주세요.")
    }
    val result = api.post("${guest.base}/status/${action.path}")
    return pveResult(api, guest, result, "${guest.label} ${action.label} 작업이 끝났어요.")
}

internal suspend fun pveUpdate(api: LabApi, config: PveConfig, cpu: String, ram: String): String {
    val payload = config.changes(cpu, ram)
    val guest = config.guest
    val path = "${guest.base}/config"
    val done = "자원 설정을 저장했어요. 일부 변경은 전원을 끄고 다시 켜야 반영돼요."
    return if (guest.vm) {
        // The asynchronous QEMU API can handle memory and CPU hotplug.
        pveResult(api, guest, api.post(path, payload), done)
    } else {
        val result = api.put(path, payload)
        if (!result.has("data") || !result.isNull("data")) throw LabException("CT 설정 저장 결과를 확인할 수 없어요.")
        done
    }
}
