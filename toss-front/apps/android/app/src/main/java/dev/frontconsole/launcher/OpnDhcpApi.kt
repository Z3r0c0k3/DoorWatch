package dev.frontconsole.launcher

import org.json.JSONArray
import org.json.JSONObject

private const val DNSMASQ = "/api/dnsmasq"
internal const val OP_DHCP_APPLY = "$DNSMASQ/service/reconfigure"

private fun String.normalMac() = trim().lowercase().replace('-', ':')
private fun String.unicastMac() = matches(Regex("(?:[0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}")) &&
    (substring(0, 2).toInt(16) and 1) == 0 && this != "00:00:00:00:00:00"

internal data class OpnLease(
    val ip: String, val mac: String, val name: String, val network: String,
    val expires: Long?, val manufacturer: String, val reserved: Boolean, val clientId: String
) {
    val canReserve get() = !reserved && ip.opnIPv4() && mac.unicastMac()
}

internal suspend fun opnLeases(api: LabApi): List<OpnLease> =
    opnConfigRows(api, "$DNSMASQ/leases/search").map { row ->
        // 26.1 uses 0/1. Recent firmware returns a list of matching reservation keys.
        val reserved = row.opnField("lease_type") == "static" || row.opnField("is_reserved").opnBoolean() ||
            (row.optJSONArray("is_reserved")?.length() ?: 0) > 0
        OpnLease(
            row.opnField("address"), row.opnField("hwaddr").normalMac(),
            row.opnField("hostname").takeUnless { it == "*" }.orEmpty(),
            row.opnField("if_descr").ifBlank { row.opnField("if_name") },
            row.opnField("expire").toLongOrNull(), row.opnField("mac_info"),
            reserved, row.opnField("client_id")
        )
    }

private fun JSONObject.opnValues(key: String): List<String> {
    val value = opt(key)
    return when (value) {
        is JSONArray -> List(value.length()) { i -> value.optString(i) }
        else -> opnField(key).split(',')
    }.map { it.trim() }.filter { it.isNotEmpty() }
}

internal data class OpnReservation(
    val ips: List<String>, val macs: List<String>, val name: String, val clientId: String
) {
    fun matches(lease: OpnLease): Boolean =
        lease.mac in macs || clientId != "*" && clientId.isNotEmpty() && clientId.equals(lease.clientId, true)
}

internal suspend fun opnReservations(api: LabApi): List<OpnReservation> =
    opnConfigRows(api, "$DNSMASQ/settings/search_host").mapNotNull { row ->
        val macs = row.opnValues("hwaddr").map { it.normalMac() }
        val clientId = row.opnField("client_id")
        if (macs.isEmpty() && clientId.isEmpty()) null // Ordinary DNS overrides are not DHCP reservations.
        else OpnReservation(row.opnValues("ip"), macs, row.opnField("host"), clientId)
    }

internal data class OpnDhcpForm(val ip: String, val mac: String, val name: String, val lease: OpnLease?) {
    fun error() = when {
        !ip.opnIPv4() -> "예약할 IPv4 주소를 확인해 주세요."
        !mac.normalMac().unicastMac() -> "장치의 MAC 주소를 확인해 주세요."
        name.isNotEmpty() && !name.matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")) ->
            "호스트 이름은 영문, 숫자, 가운데 하이픈으로 63자까지 입력해 주세요."
        lease != null && (!lease.canReserve || lease.mac != mac.normalMac()) ->
            "선택한 임대 내역의 MAC 주소와 달라요."
        else -> null
    }

    suspend fun commit(api: LabApi): OpnCommit {
        error()?.let { throw LabException(it) }
        val address = mac.normalMac()
        val active = opnLeases(api)
        if (lease != null && active.none { it.mac == address && it.ip == lease.ip && it.canReserve }) {
            throw LabException("임대 상태가 바뀌었어요. 최신 목록에서 다시 선택해 주세요.")
        }
        if (active.any { it.ip == ip && it.mac != address }) {
            throw LabException("다른 장치가 이미 사용 중인 주소예요.")
        }
        val fixed = opnReservations(api)
        if (fixed.any { ip in it.ips || address in it.macs || (lease != null && it.matches(lease)) } ||
            active.any { it.mac == address && it.reserved }) {
            throw LabException("기존 예약에 같은 주소 또는 장치가 있어요. OPNsense에서 확인해 주세요.")
        }
        val host = JSONObject().put("hwaddr", address).put("ip", ip)
        if (name.isNotEmpty()) host.put("host", name)
        return opnChange(api, "$DNSMASQ/settings/add_host", JSONObject().put("host", host), "saved", OP_DHCP_APPLY)
    }
}
