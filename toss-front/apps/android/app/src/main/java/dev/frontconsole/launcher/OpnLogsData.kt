package dev.frontconsole.launcher

import org.json.JSONObject

internal data class OpnLogEntry(
    val id: String, val time: String, val action: String, val nic: String, val direction: String,
    val protocol: String, val source: String, val destination: String, val label: String, val reason: String
) {
    val category get() = when (action) {
        "pass" -> "허용"
        "block", "reject" -> "차단"
        else -> "기타"
    }

    fun matches(group: String, query: String): Boolean {
        if (group != "전체" && category != group) return false
        return query.isBlank() || listOf(nic, protocol, source, destination, label, reason, action, time)
            .any { it.contains(query, ignoreCase = true) }
    }
}

private fun JSONObject.logHost(key: String): String {
    val host = opnValue(key)
    val port = opnValue(key + "port")
    return when {
        host.isEmpty() -> "—"
        port.isEmpty() -> host
        ':' in host -> "[$host]:$port"
        else -> "$host:$port"
    }
}

internal fun opnLog(row: JSONObject): OpnLogEntry? {
    val action = row.opnValue("action").lowercase()
    if (action.isBlank()) return null
    val stamp = row.opnValue("__timestamp__", "timestamp", "time")
    val src = row.logHost("src")
    val dst = row.logHost("dst")
    val nic = row.opnValue("interface_name", "interface")
    val proto = row.opnValue("protoname", "proto", "protonum").uppercase()
    val direction = row.opnValue("dir")
    val id = row.opnValue("__digest__").ifBlank {
        listOf(stamp, action, src, dst, nic, direction, proto, row.opnValue("rid"), row.opnValue("id")).joinToString("|")
    }
    return OpnLogEntry(
        id, stamp.substringBefore('.').replace('T', ' '), action, nic, direction,
        proto, src, dst, row.opnValue("label"), row.opnValue("reason")
    )
}

// GET returns most recent first. A new SSE stream replays the last few events.
// Keep the original position of a repeated digest to avoid jumping on reconnect.
internal class OpnLogWindow(private val capacity: Int = 200) {
    private val entries = LinkedHashMap<String, OpnLogEntry>()

    fun merge(newestFirst: List<OpnLogEntry>) {
        for (entry in newestFirst.asReversed()) {
            if (entry.id in entries) continue
            entries[entry.id] = entry
            if (entries.size > capacity) entries.remove(entries.keys.first())
        }
    }

    fun latest(): List<OpnLogEntry> = entries.values.toList().asReversed()
}

internal suspend fun opnRecentLogs(api: LabApi): List<OpnLogEntry> {
    val response = api.get("/api/diagnostics/firewall/log", mapOf("limit" to "100"))
    val rows = response.opnRows()
    val entries = rows.mapNotNull(::opnLog)
    if (rows.isNotEmpty() && entries.isEmpty()) throw LabException("로그 항목의 형식을 확인할 수 없어요.")
    return entries
}

internal suspend fun opnWatchLogs(api: LabApi, connected: () -> Unit, append: (OpnLogEntry) -> Unit) {
    api.stream("/api/diagnostics/firewall/stream_log") { event ->
        if (event.isEmpty()) {
            connected()
        } else {
            val entry = opnLog(JSONObject(event)) ?: throw LabException("로그 항목의 형식을 확인할 수 없어요.")
            append(entry)
        }
    }
}
