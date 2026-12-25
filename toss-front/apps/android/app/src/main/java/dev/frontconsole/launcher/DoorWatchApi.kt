package dev.frontconsole.launcher

import org.json.JSONObject
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException

internal data class DoorWatchStatus(
    val status: String,
    val reason: String?,
    val mode: String,
    val armed: Boolean,
    val modeEvent: String?,
    val automatic: Boolean,
    val owner: String,
    val presence: Boolean?
) {
    val alarm get() = armed && status == "person"
    val modeLabel get() = if (armed) "경계 활성화" else "경계 해제"
    val cameraLabel get() = when (status) {
        "clear" -> "정상"
        "starting" -> "시작 중"
        "person" -> when (reason) {
            "door" -> "문 움직임 감지"
            "gap" -> "문틈 변화 감지"
            else -> "사람 감지"
        }
        else -> "연결 끊김"
    }

    fun notification(previous: DoorWatchStatus?): String? = when {
        previous == null || modeEvent == null || modeEvent == previous.modeEvent || !automatic -> null
        armed -> "[경계 활성화] ${owner}님 환영합니다."
        else -> "[경계 해제] 자리를 비워 경계가 해제되었습니다."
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
                presence = if (json.isNull("presence")) null else json.getBoolean("presence")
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
    private val pinned by lazy {
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(LabTrust(pin)), null) }.socketFactory
    }

    fun matches(code: String): Boolean {
        val candidate = runCatching { parse(code) }.getOrNull() ?: return false
        return candidate.origin == origin && candidate.pin == pin &&
            MessageDigest.isEqual(token.toByteArray(), candidate.token.toByteArray())
    }

    fun poll(present: Boolean?, registered: Boolean): DoorWatchStatus {
        val bytes = JSONObject().put("present", present?.takeIf { registered } ?: JSONObject.NULL)
            .put("registered", registered).toString().toByteArray()
        val connection = URL("$origin/api/front").openConnection() as HttpsURLConnection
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
    is DoorWatchRejected -> "인증에 실패했어요. PC에서 연결 코드를 확인해 주세요."
    is SSLException -> "서버 인증서를 확인할 수 없어요. 연결 코드와 기기 시간을 확인해 주세요."
    is IllegalArgumentException, is java.net.URISyntaxException -> "PC에서 받은 연결 코드를 그대로 붙여 넣어 주세요."
    else -> "연결할 수 없어요. PC의 DoorWatch 서버와 네트워크를 확인해 주세요."
}
