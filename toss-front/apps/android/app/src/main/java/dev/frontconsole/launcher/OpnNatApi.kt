package dev.frontconsole.launcher

import org.json.JSONObject

private const val DNAT = "/api/firewall/d_nat"
internal const val OP_NAT_APPLY = "$DNAT/apply"

// All three grids use the OPNsense search model. Never validate a change against
// a truncated list of rules or reservations.
internal suspend fun opnConfigRows(api: LabApi, path: String): List<JSONObject> {
    val result = api.get(path, mapOf("current" to "1", "rowCount" to "-1"))
    val rows = result.optJSONArray("rows") ?: throw LabException("OPNsense가 목록을 반환하지 않았어요. API 버전과 권한을 확인해 주세요.")
    if (result.optInt("total", rows.length()) > rows.length()) {
        throw LabException("목록이 일부만 도착했어요. 전체 목록을 확인한 뒤 다시 시도해 주세요.")
    }
    return List(rows.length()) { index ->
        rows.optJSONObject(index) ?: throw LabException("목록 형식이 올바르지 않아요.")
    }
}

internal fun JSONObject.opnField(name: String): String =
    if (isNull(name)) "" else optString(name).trim()

internal fun String.opnBoolean() = this == "1" || equals("true", true)

internal fun String.opnIPv4(): Boolean {
    val octets = split('.')
    if (octets.size != 4 || octets.any {
        it.length !in 1..3 || it.any { c -> c !in '0'..'9' } ||
            (it.length > 1 && it.startsWith('0')) || it.toInt() > 255
    }) return false
    return octets.first().toInt() in 1..223 && octets.first() != "127"
}

// Saving and applying are separate operations. A retry after a failed reload
// must never repeat the first write, especially add_host or add_rule.
internal data class OpnCommit(val applyError: String? = null)

internal suspend fun opnApply(api: LabApi, path: String): OpnCommit {
    return try {
        val status = api.post(path).opnField("status")
        if (status.equals("ok", true)) OpnCommit()
        else OpnCommit("저장됐지만 적용을 확인하지 못했어요. OPNsense에서 상태를 확인해 주세요.")
    } catch (error: Exception) {
        OpnCommit("저장됐지만 적용을 확인하지 못했어요. " + error.labMessage())
    }
}

internal suspend fun opnChange(
    api: LabApi, path: String, payload: JSONObject, expected: String, applyPath: String
): OpnCommit {
    val response = try {
        api.post(path, payload)
    } catch (error: Exception) {
        throw LabException("저장 여부를 확인할 수 없어요. 다시 시도하기 전에 목록을 확인해 주세요. " + error.labMessage())
    }
    if (!response.opnField("result").equals(expected, true)) {
        val invalid = response.optJSONObject("validations")?.keys()?.asSequence()?.mapNotNull { key ->
            when (key.substringAfterLast('.')) {
                "target", "ip" -> "IP 주소"
                "port", "local-port" -> "포트"
                "network" -> "주소 범위"
                "host" -> "호스트 이름"
                "hwaddr" -> "MAC 주소"
                "interface" -> "인터페이스"
                else -> null
            }
        }?.distinct()?.joinToString(", ")
        throw LabException(if (invalid.isNullOrEmpty()) "변경 결과를 확인하지 못했어요. 설정과 API 권한을 확인해 주세요."
            else "$invalid 항목을 확인해 주세요.")
    }
    return opnApply(api, applyPath)
}

private val opnUuid = Regex("[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}")

internal data class OpnNatRule(
    val id: String, val enabled: Boolean, val name: String, val protocol: String,
    val iface: String, val family: String, val source: String, val sourcePort: String,
    val destination: String, val external: String, val target: String, val internalPort: String,
    val pass: String, val noRedirect: Boolean, val negatedSource: Boolean, val negatedDest: Boolean
) {
    val mutable get() = opnUuid.matches(id) && !noRedirect
    val filterLabel get() = when (pass) {
        "rule" -> "연결된 자동 허용 규칙"
        "pass" -> "NAT에서 직접 허용"
        "" -> "방화벽 규칙 수동 관리"
        else -> "사용자 지정 방화벽 정책"
    }
    val summary get() = "${iface.uppercase().ifEmpty { "전체" }} · ${protocol.uppercase().ifEmpty { "ANY" }} · " +
        "${if (negatedDest) "!" else ""}${if (destination == "wanip") "WAN 주소" else destination.ifEmpty { "전체" }}" +
        ":${external.ifEmpty { "*" }} → " + if (noRedirect) "포워딩 제외" else
        "${target.ifEmpty { "미지정" }}:${internalPort.ifEmpty { external.ifEmpty { "*" } }}"
    val from get() = (if (negatedSource) "제외 " else "") +
        (if (source == "any" || source.isEmpty()) "모든 주소" else source) +
        if (sourcePort.isNotEmpty()) ":$sourcePort" else ""

    // Advanced rules remain intact. Only rewrite the fields the simple editor understands.
    fun simpleForm(): OpnNatForm? {
        if (!mutable || iface != "wan" || family != "inet" || destination != "wanip" ||
            negatedSource || negatedDest || sourcePort.isNotEmpty() || pass !in listOf("", "rule")) return null
        return OpnNatForm(protocol, external, target, internalPort.ifEmpty { external },
            source.takeUnless { it == "any" }.orEmpty(), name, pass == "rule")
            .takeIf { it.error() == null }
    }
}

internal suspend fun opnNatRules(api: LabApi): List<OpnNatRule> =
    opnConfigRows(api, "$DNAT/search_rule").map { row ->
        // search_rule flattens the nested source and destination in both 26.1 and 26.7.
        fun field(key: String) = row.opnField(key)
        OpnNatRule(field("uuid"), !field("disabled").opnBoolean(), field("descr"),
            field("protocol").lowercase(), field("interface"), field("ipprotocol"),
            field("source.network"), field("source.port"), field("destination.network"),
            field("destination.port"), field("target"), field("local-port"), field("pass"),
            field("nordr").opnBoolean(), field("source.not").opnBoolean(), field("destination.not").opnBoolean())
    }

private fun String.opnPort() = length in 1..5 && first() != '0' && all { it in '0'..'9' } && toInt() in 1..65535

internal data class OpnNatForm(
    val protocol: String = "tcp", val external: String = "", val target: String = "",
    val internalPort: String = "", val source: String = "", val name: String = "",
    val registerRule: Boolean = false
) {
    val summary get() = "WAN · ${protocol.uppercase()} · $external → $target:$internalPort"
    fun error(): String? = when {
        protocol !in listOf("tcp", "udp") -> "TCP 또는 UDP를 선택해 주세요."
        !external.opnPort() || !internalPort.opnPort() -> "포트는 1부터 65535까지 입력해 주세요."
        !target.opnIPv4() -> "전달할 장치의 IPv4 주소를 확인해 주세요."
        source.isNotEmpty() && !source.opnIPv4() -> "접속을 허용할 IPv4 주소 한 개를 입력해 주세요."
        name.length > 100 || name.any { it.isISOControl() } -> "설명은 한 줄로 100자까지 입력할 수 있어요."
        else -> null
    }

    fun json(): JSONObject {
        error()?.let { throw LabException(it) }
        val rule = JSONObject().put("interface", "wan").put("protocol", protocol).put("ipprotocol", "inet")
            .put("descr", name).put("target", target).put("local-port", internalPort)
            .put("source", JSONObject().put("network", source.ifBlank { "any" }))
            .put("destination", JSONObject().put("network", "wanip").put("port", external))
            .put("pass", if (registerRule) "rule" else "")
        return JSONObject().put("rule", rule)
    }
}

internal enum class OpnNatEdit(val label: String) {
    ADD("추가"), UPDATE("수정"), ENABLE("활성화"), DISABLE("비활성화"), DELETE("삭제")
}

internal data class OpnNatChange(
    val action: OpnNatEdit, val original: OpnNatRule? = null, val form: OpnNatForm? = null
) {
    suspend fun commit(api: LabApi): OpnCommit {
        val current = opnNatRules(api)
        val id = original?.id
        if (action != OpnNatEdit.ADD && (original == null || !original.mutable ||
                current.singleOrNull { it.id == id } != original)) {
            throw LabException("규칙이 변경됐거나 편집할 수 없어요. 새로고침 후 다시 확인해 주세요.")
        }
        val body = when (action) {
            OpnNatEdit.ADD, OpnNatEdit.UPDATE -> {
                if (action == OpnNatEdit.UPDATE && original?.simpleForm() == null) {
                    throw LabException("고급 규칙은 OPNsense에서 수정해 주세요.")
                }
                val edit = form ?: throw LabException("추가할 규칙을 확인해 주세요.")
                if (current.any {
                        it.id != id && !it.noRedirect && it.iface == "wan" && it.destination == "wanip" &&
                            it.external == edit.external && it.protocol in listOf("", "any", "tcp/udp", edit.protocol) &&
                            !it.negatedSource && (it.source in listOf("", "any", edit.source) || edit.source.isEmpty())
                    }) throw LabException("같은 WAN 포트를 사용하는 규칙이 있어요. 기존 규칙을 확인해 주세요.")
                edit.json()
            }
            else -> JSONObject()
        }
        val (path, expected) = when (action) {
            OpnNatEdit.ADD -> "add_rule" to "saved"
            OpnNatEdit.UPDATE -> "set_rule/$id" to "saved"
            OpnNatEdit.DELETE -> "del_rule/$id" to "deleted"
            // DNAT uses 'disabled', the inverse of the usual 'enabled' parameter.
            OpnNatEdit.ENABLE -> "toggle_rule/$id/0" to "Enabled"
            OpnNatEdit.DISABLE -> "toggle_rule/$id/1" to "Disabled"
        }
        return opnChange(api, "$DNAT/$path", body, expected, OP_NAT_APPLY)
    }
}
