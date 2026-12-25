package dev.frontconsole.launcher

import org.json.JSONObject
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException

internal enum class DoorWatchCode(val label: String) {
    GREEN("Code Green"), YELLOW("Code Yellow"), RED("Code Red"), BLACK("Code Black"), IDLE("경계 해제")
}

internal data class DoorWatchStatus(
    val status: String,
    val reason: String?,
    val mode: String,
    val armed: Boolean,
    val modeEvent: String?,
    val automatic: Boolean,
    val owner: String,
    val presence: Boolean?,
    private val serverCode: DoorWatchCode? = null
) {
    val code get() = when {
        status == "offline" || status == "starting" -> DoorWatchCode.BLACK
        !armed -> DoorWatchCode.IDLE
        serverCode != null -> serverCode
        // Older servers reported every trigger as "person", including door movement.
        reason == "door" -> DoorWatchCode.YELLOW
        status == "person" -> DoorWatchCode.RED
        status == "clear" -> DoorWatchCode.GREEN
        else -> DoorWatchCode.BLACK
    }
    val alarm get() = code == DoorWatchCode.RED
    val modeLabel get() = if (armed) "경계 활성화" else "경계 해제"
    val cameraLabel get() = when (code) {
        DoorWatchCode.YELLOW -> "문 움직임 감지"
        DoorWatchCode.RED -> if (reason == "gap") "문틈 변화 감지" else "사람 감지"
        DoorWatchCode.BLACK -> if (status == "starting") "카메라 시작 중" else "카메라 연결 확인 필요"
        else -> "정상"
    }

    fun notification(previous: DoorWatchStatus?): String? = when {
        previous == null || modeEvent == null || modeEvent == previous.modeEvent || !automatic -> null
        armed -> "[경계 활성화] ${owner}님 환영합니다."
        else -> "[경계 해제] 자리를 비워 경계가 해제되었습니다."
    }

    // Red stays on screen until the server clears the incident. Other code
    // changes get one short notice, even when a mode change arrives with them.
    fun notice(previous: DoorWatchStatus?, previousCode: DoorWatchCode?): String? = when {
        alarm -> null
        previousCode != code && (code == DoorWatchCode.YELLOW || code == DoorWatchCode.BLACK) ->
            "${code.label} · $cameraLabel"
        code == DoorWatchCode.YELLOW || code == DoorWatchCode.BLACK -> null
        else -> notification(previous) ?: when {
            previousCode != null && previousCode != code && code == DoorWatchCode.GREEN ->
                "${code.label} · 이상 없음"
            else -> null
        }
    }

    companion object {
        fun parse(json: JSONObject): DoorWatchStatus {
            require(json.getString("type") == "state")
            val mode = json.getString("mode")
            require(mode in setOf("armed", "disarmed", "auto"))
            return DoorWatchStatus(
                status = json.getString("status"),
                reason = if (json.isNull("reason")) null else json.getString("reason"),
                mode = mode,
                armed = json.getBoolean("armed"),
                modeEvent = if (json.isNull("mode_event_id")) null else json.getString("mode_event_id"),
                automatic = json.optString("mode_source") == "auto",
                owner = json.optString("owner_name").trim().take(40).ifBlank { "사용자" },
                presence = if (json.isNull("presence")) null else json.getBoolean("presence"),
                serverCode = if (json.isNull("code")) null else
                    DoorWatchCode.valueOf(json.getString("code").uppercase())
            )
        }
    }
}

internal class DoorWatchRejected : Exception()

// The pairing fragment is kept in DeviceSecret. It must never become part of
// the request URL, saved instance state, analytics, logs or error messages.
internal class DoorWatchClient private constructor(
    val origin: String, private val pin: String, private val token: String
) {
    internal val certificatePin get() = pin
    internal val authToken get() = token
    private val pinned by lazy {
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(LabTrust(pin)), null) }.socketFactory
    }

    fun matches(code: String): Boolean {
        val candidate = runCatching { parse(code) }.getOrNull() ?: return false
        return candidate.origin == origin && candidate.pin == pin &&
            MessageDigest.isEqual(token.toByteArray(), candidate.token.toByteArray())
    }

    fun poll(present: Boolean?, registered: Boolean): DoorWatchStatus {
        val report = JSONObject().put("present", present?.takeIf { registered } ?: JSONObject.NULL)
            .put("registered", registered)
        return request("/api/front", report)
    }

    fun setMode(mode: String): DoorWatchStatus {
        require(mode in setOf("armed", "disarmed", "auto"))
        return request("/api/mode", JSONObject().put("mode", mode))
    }

    private fun request(path: String, data: JSONObject): DoorWatchStatus {
        val bytes = data.toString().toByteArray()
        val connection = URL("$origin$path").openConnection() as HttpsURLConnection
        try {
            with(connection) {
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 3000
                readTimeout = 3000
                // Keep normal hostname verification even with a pinned leaf certificate.
                if (pin.isNotEmpty()) sslSocketFactory = pinned
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Authorization", "Bearer $token")
                setFixedLengthStreamingMode(bytes.size)
                outputStream.use { it.write(bytes) }
                when (responseCode) {
                    200 -> return DoorWatchStatus.parse(JSONObject(inputStream.use {
                        labBytes(it, 16 * 1024).toString(Charsets.UTF_8)
                    }))
                    401, 403 -> throw DoorWatchRejected()
                    else -> throw IllegalStateException()
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        fun parse(code: String): DoorWatchClient {
            val value = code.trim()
            require(value.length <= 1024 && value.all { it.code in 33..126 })
            val uri = URI(value.substringBefore('#'))
            require(uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null &&
                uri.rawQuery == null && uri.rawPath in listOf("", "/") &&
                !uri.rawAuthority.endsWith(":") && (uri.port == -1 || uri.port in 1..65535))
            val fragment = value.substringAfter('#', "")
            val pin = fragment.substringBefore('.').lowercase()
            val token = fragment.substringAfter('.', "")
            require(pin.isEmpty() || pin.matches(Regex("[a-f0-9]{64}")))
            require(token.matches(Regex("[a-zA-Z0-9_-]{16,256}")))
            return DoorWatchClient("https://${uri.rawAuthority}", pin, token)
        }
    }
}

internal fun doorWatchError(e: Exception) = when (e) {
    is DoorWatchLoginError -> e.hint
    is DoorWatchRejected -> "공통 비밀번호로 다시 로그인하거나 기존 연결 코드를 확인해 주세요."
    is SSLException -> "서버 인증서를 확인할 수 없어요. IP 주소와 기기 시간을 확인해 주세요."
    is IllegalArgumentException, is java.net.URISyntaxException -> "서버 주소와 입력한 연결 정보를 확인해 주세요."
    else -> "연결할 수 없어요. DoorWatch 서버와 네트워크를 확인해 주세요."
}
