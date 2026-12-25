package dev.frontconsole.launcher

import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

internal data class OpnMemory(val usedBytes: Long, val totalBytes: Long) {
    val percent get() = (100.0 * usedBytes / totalBytes).roundToInt()
    val sizes get() = String.format(Locale.US, "%.1f / %.1f GiB", usedBytes / 1073741824.0, totalBytes / 1073741824.0)
}

internal data class OpnGateway(
    val name: String, val nic: String, val address: String, val status: String,
    val delay: String, val loss: String, val upstream: Boolean, val primary: Boolean
)

internal data class OpnWan(
    val name: String, val status: String, val ipv4: String, val ipv6: String,
    val link: String, val media: String
) {
    val behindNat: Boolean get() {
        val parts = ipv4.substringBefore('/').split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return false
        val (a, b) = parts
        return a == 10 || a == 172 && b in 16..31 || a == 192 && b == 168 || a == 100 && b in 64..127
    }
}

internal fun JSONObject.opnValue(vararg keys: String): String {
    for (key in keys) {
        val value = opt(key)
        if (value is String || value is Number) {
            val text = value.toString().trim().take(256)
            if (text.isNotEmpty() && text != "~" && text != "null") return text
        }
    }
    return ""
}

internal fun JSONObject.opnRows(): List<JSONObject> {
    val rows = optJSONArray("rows") ?: throw LabException("응답에서 목록을 찾을 수 없어요. OPNsense 버전을 확인해 주세요.")
    return List(rows.length()) { rows.optJSONObject(it) ?: throw LabException("목록의 형식을 확인할 수 없어요.") }
}

internal fun Throwable.opnReadMessage(privilege: String): String =
    if (this is LabException && status == 403) "OPNsense에서 ‘$privilege’ 권한을 확인해 주세요." else labMessage()

private fun JSONObject.flag(key: String): Boolean =
    optBoolean(key) || opnValue(key) == "1"

private fun JSONObject.firstAddress(v: Int): String {
    val primary = opnValue("addr$v")
    if (primary.isNotEmpty()) return primary
    val ips = optJSONArray("ipv$v") ?: return opnValue("ipv$v")
    return (0 until ips.length()).asSequence().map {
        ips.optJSONObject(it)?.opnValue("ipaddr", "address") ?: (ips.opt(it) as? String)?.take(128).orEmpty()
    }.firstOrNull { it.isNotBlank() } ?: ""
}

internal object OpnStatusData {
    const val DASHBOARD = "Lobby: Dashboard"
    const val SYSTEM = "/api/diagnostics/system/system_information"
    const val RESOURCES = "/api/diagnostics/system/system_resources"
    const val TIME = "/api/diagnostics/system/system_time"
    const val CPU = "/api/diagnostics/cpu_usage/stream"
    const val INTERFACES = "/api/interfaces/overview/interfaces_info"
    const val GATEWAYS = "/api/routing/settings/search_gateway"

    fun cpu(json: JSONObject): Int? {
        val value = json.opnValue("total").toDoubleOrNull()
            ?: json.opnValue("idle").toDoubleOrNull()?.let { 100.0 - it }
        // The individual CPU counters are rounded by OPNsense.
        return value?.takeIf { it in 0.0..102.0 }?.roundToInt()?.coerceAtMost(100)
    }

    fun memory(json: JSONObject): OpnMemory? {
        val memory = json.optJSONObject("memory") ?: return null
        fun bytes(key: String) = memory.opnValue(key).toLongOrNull()
            ?: memory.opnValue("${key}_frmt").toLongOrNull()?.times(1_048_576L)
        val total = bytes("total")?.takeIf { it > 0L } ?: return null
        val used = bytes("used")?.takeIf { it in 0L..total } ?: return null
        return OpnMemory(used, total)
    }

    fun gateways(json: JSONObject): List<OpnGateway> = json.opnRows().filterNot { it.flag("disabled") }.map { row ->
        OpnGateway(
            name = row.opnValue("name", "interface_descr", "interface"),
            nic = row.opnValue("interface").lowercase(),
            address = row.opnValue("gateway", "address"),
            status = if (row.flag("monitor_disable")) "모니터링 꺼짐" else row.opnValue("status"),
            delay = row.opnValue("delay", "rtt"), loss = row.opnValue("loss"),
            upstream = row.flag("upstream"), primary = row.flag("defaultgw")
        )
    }.sortedByDescending { it.primary }

    fun wan(json: JSONObject, gateways: List<OpnGateway>): List<OpnWan> {
        val upstream = gateways.filter { it.primary || it.upstream }.map { it.nic }.toSet()
        return json.opnRows().mapNotNull { row ->
            val id = row.opnValue("identifier").lowercase()
            val label = row.opnValue("description", "device")
            val isWan = id.startsWith("wan") || label.startsWith("WAN", ignoreCase = true)
            if (!isWan && (id.isEmpty() || id !in upstream)) return@mapNotNull null
            val state = when (val raw = row.opnValue("status")) {
                "up", "active", "running" -> "연결됨"
                "down", "no carrier" -> "연결 끊김"
                else -> raw
            }
            OpnWan(label.ifBlank { id.uppercase() }, state, row.firstAddress(4), row.firstAddress(6),
                row.opnValue("link_type", "link_typev6").uppercase(),
                row.opnValue("media", "cell_mode"))
        }
    }
}

internal suspend fun opnCheck(api: LabApi): String {
    val result = try {
        api.get(OpnStatusData.SYSTEM)
    } catch (e: LabException) {
        if (e.status == 403) throw LabException(e.opnReadMessage(OpnStatusData.DASHBOARD), 403)
        throw e
    }
    val host = result.opnValue("name")
    val version = (result.optJSONArray("versions")?.opt(0) as? String)?.trim()?.take(100).orEmpty()
    if (version.isBlank() && host.isBlank()) throw LabException("OPNsense 시스템 정보 응답을 확인할 수 없어요.")
    return listOf(host, version).filter { it.isNotEmpty() }.joinToString(" · ")
}
