package dev.frontconsole.launcher

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.X509TrustManager

internal enum class LabService(val label: String, val defaultPort: Int) {
    PVE("Proxmox VE", 8006), OPN("OPNsense", 443)
}

internal class LabException(message: String, val status: Int = 0) : Exception(message)

internal fun Throwable.labMessage(): String = when (this) {
    is CancellationException -> throw this
    is LabException -> message ?: "요청을 완료하지 못했어요."
    is SocketTimeoutException -> "응답 시간이 지났어요. 네트워크와 서버 상태를 확인해 주세요."
    is SSLException, is CertificateException -> "서버 인증서를 확인할 수 없어요. 주소와 인증서의 SHA-256 지문을 확인해 주세요."
    is UnknownHostException -> "서버 이름을 찾을 수 없어요. DNS와 주소를 확인해 주세요."
    is IOException -> "서버에 연결하지 못했어요. 네트워크, 주소와 포트를 확인해 주세요."
    is org.json.JSONException -> "예상한 API 응답 형식과 달라요. 서버 버전과 접근 권한을 확인해 주세요."
    else -> "요청을 처리하지 못했어요. 설정과 서버 상태를 확인해 주세요."
}

internal interface LabApi {
    val origin: String
    suspend fun get(path: String, query: Map<String, String> = emptyMap()): JSONObject
    suspend fun post(path: String, body: JSONObject = JSONObject()): JSONObject
    suspend fun put(path: String, body: JSONObject): JSONObject
    // The empty event signals connection on the caller's context. Data
    // frames arrive on IO so a busy firewall cannot flood the UI thread.
    suspend fun stream(path: String, onEvent: suspend (String) -> Unit) {
        throw LabException("이 연결에서는 실시간 수신을 지원하지 않아요.")
    }
}

internal fun labOrigin(service: LabService, input: String): String {
    val address = input.trim()
    val invalid = LabException("서버 주소와 포트만 입력해 주세요. HTTPS로 연결합니다.")
    if (address.isEmpty() || address.length > 320 || address.contains('%') || address.contains('\\')) throw invalid
    val uri = try { URI(if ("://" in address) address else "https://$address") }
        catch (_: Exception) { throw invalid }
    if (!uri.scheme.equals("https", true) || uri.rawUserInfo != null || uri.rawQuery != null ||
        uri.rawFragment != null || uri.rawPath !in listOf("", "/") || uri.rawAuthority?.endsWith(":") == true) throw invalid
    val host = uri.host?.lowercase() ?: throw invalid
    val port = if (uri.port == -1) service.defaultPort else uri.port
    if (port !in 1..65535) throw invalid
    val suffix = if (port == 443 && service == LabService.OPN) "" else ":$port"
    return "https://$host$suffix"
}

internal fun labPin(input: String): String {
    val pin = input.trim().replace(Regex("[:\\s]"), "").lowercase()
    if (input.isNotBlank() && !pin.matches(Regex("[0-9a-f]{64}"))) {
        throw LabException("서버 인증서 SHA-256 지문 64자리를 확인해 주세요.")
    }
    return pin
}

// Never put this class in saved state, bundles, logs or sync messages.
internal class LabProfile(
    val service: LabService, val origin: String, val key: String, val secret: String, val pin: String
) {
    init {
        if (origin != labOrigin(service, origin) || pin != labPin(pin)) throw LabException("연결 주소와 지문을 확인해 주세요.")
        if (key.isEmpty() || secret.isEmpty() || key.length > 512 || secret.length > 2048 ||
            (key + secret).any { it.code !in 33..126 }) {
            throw LabException("API 키와 시크릿을 공백 없이 입력해 주세요.")
        }
        if (service == LabService.PVE && !Regex("[^@!=]+@[^@!=]+![^@!=]+").matches(key))
            throw LabException("토큰 ID는 사용자@영역!토큰이름 형식이에요.")
        if (service == LabService.OPN && ':' in key) throw LabException("OPNsense API 키를 확인해 주세요.")
    }

    fun authorization(): String = when (service) {
        LabService.PVE -> "PVEAPIToken=$key=$secret"
        LabService.OPN -> "Basic " + Base64.getEncoder().encodeToString("$key:$secret".toByteArray())
    }
}

internal fun labForm(values: Map<String, String>): String = values.map { (k, v) ->
    URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
}.joinToString("&")

internal fun labUrl(service: LabService, origin: String, path: String, query: Map<String, String>): URL {
    val prefix = if (service == LabService.PVE) "/api2/json/" else "/api/"
    if (!path.startsWith(prefix) || path.length > 2000 || !path.matches(Regex("/[A-Za-z0-9@!_:.~/-]+")) ||
        path.split('/').drop(1).any { it.isEmpty() || it == "." || it == ".." })
        throw LabException("API 경로를 확인해 주세요.")
    return URL(origin + path + if (query.isEmpty()) "" else "?" + labForm(query))
}

internal fun labJson(text: String): JSONObject {
    return when (val data = JSONTokener(text).nextValue()) {
        is JSONObject -> data
        is JSONArray -> JSONObject().put("rows", data)
        else -> throw LabException("API 응답을 읽을 수 없어요. 관리자 웹 화면이 아닌 서버 주소를 확인해 주세요.")
    }
}

internal fun labBytes(input: InputStream, limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        if (count > limit - out.size()) throw LabException("응답 크기가 너무 커요.")
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}

// OPNsense sends standard SSE frames, including comment-only heartbeats.
internal suspend fun labEvents(reader: BufferedReader, onEvent: suspend (String) -> Unit) {
    val frame = StringBuilder()
    val line = StringBuilder()
    while (true) {
        currentCoroutineContext().ensureActive()
        val ch = reader.read()
        if (ch < 0) break
        if (ch == 13) continue
        if (ch != 10) {
            if (frame.length + line.length >= 256 * 1024) throw LabException("수신한 이벤트가 너무 커요.")
            line.append(ch.toChar())
            continue
        }
        if (line.isEmpty() && frame.isNotEmpty()) {
            onEvent(frame.toString())
            frame.clear()
        } else if (line.startsWith("data:")) {
            if (frame.isNotEmpty()) frame.append('\n')
            frame.append(line.substring(5).removePrefix(" "))
        }
        line.clear()
    }
}

private fun labStatus(code: Int) = LabException(when (code) {
    401 -> "인증에 실패했어요. 연결 설정에서 API 키와 시크릿을 확인하고 다시 저장해 주세요."
    403 -> "이 작업을 허용하는 API 권한이 필요해요."
    404, 405 -> "서버가 이 API를 지원하지 않아요. 버전과 주소를 확인해 주세요."
    409 -> "설정이 바뀌었어요. 새로고침한 뒤 다시 시도해 주세요."
    429 -> "요청이 많아요. 잠시 후 다시 시도해 주세요."
    in 300..399 -> "주소가 리디렉션돼요. API의 최종 HTTPS 주소를 입력해 주세요."
    else -> "서버가 요청을 처리하지 못했어요. 설정과 서버 로그를 확인해 주세요. (HTTP $code)"
}, code)

private fun X509Certificate.matchesPin(pin: String): Boolean {
    val expected = pin.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    return MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(encoded), expected)
}

// An explicit leaf fingerprint is an alternate trust anchor for private lab
// certificates. It is scoped to this exact origin, not a global TLS override.
internal class LabTrust(private val pin: String) : X509TrustManager {
    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException()
    }
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val cert = chain?.firstOrNull() ?: throw CertificateException()
        cert.checkValidity()
        if (!cert.matchesPin(pin)) throw CertificateException()
    }
}

internal class LabHttp(private val profile: LabProfile) : LabApi {
    override val origin = profile.origin
    @Volatile private var rejected = false
    private val pinned by lazy {
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(LabTrust(profile.pin)), null) }.socketFactory
    }

    override suspend fun get(path: String, query: Map<String, String>) = request(path, "GET", null, query)
    override suspend fun post(path: String, body: JSONObject) = request(path, "POST", body)
    override suspend fun put(path: String, body: JSONObject) = request(path, "PUT", body)

    private suspend fun request(path: String, method: String, body: JSONObject?, query: Map<String, String> = emptyMap()) =
        execute(path, query, false) { connection ->
            connection.requestMethod = method
            if (body != null) {
                val form = profile.service == LabService.PVE
                val bytes = if (form) labForm(body.keys().asSequence().associateWith { body.get(it).toString() }).toByteArray()
                    else body.toString().toByteArray()
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.setRequestProperty("Content-Type", if (form) "application/x-www-form-urlencoded" else "application/json")
                connection.outputStream.use { it.write(bytes) }
            }
            validate(connection)
            connection.inputStream.use { labJson(labBytes(it, 6 * 1024 * 1024).toString(Charsets.UTF_8)) }
        }

    override suspend fun stream(path: String, onEvent: suspend (String) -> Unit) {
        val caller = currentCoroutineContext().minusKey(Job)
        execute(path, emptyMap(), true) { connection ->
            validate(connection)
            if (connection.contentType?.substringBefore(';')?.trim()?.lowercase() != "text/event-stream")
                throw LabException("서버가 실시간 이벤트를 제공하지 않아요.")
            connection.inputStream.bufferedReader().use { reader ->
                withContext(caller) { onEvent("") }
                labEvents(reader, onEvent)
            }
        }
    }

    private fun validate(connection: HttpsURLConnection) {
        val code = connection.responseCode
        if (code == 401) rejected = true
        if (code !in 200..299) {
            connection.errorStream?.close()
            throw labStatus(code)
        }
    }

    private suspend fun <T> execute(path: String, query: Map<String, String>, stream: Boolean,
                                    block: suspend (HttpsURLConnection) -> T): T = withContext(Dispatchers.IO) {
        // Repeated automatic retries with an invalid token can lock out
        // access. Editing the connection creates a fresh client.
        if (rejected) throw labStatus(401)
        val url = labUrl(profile.service, origin, path, query)
        val connection = url.openConnection() as HttpsURLConnection
        connection.apply {
            if (profile.pin.isNotEmpty()) {
                sslSocketFactory = pinned
                hostnameVerifier = javax.net.ssl.HostnameVerifier { name, session ->
                    name.equals(url.host, true) && runCatching {
                        (session.peerCertificates.first() as X509Certificate).matchesPin(profile.pin)
                    }.getOrDefault(false)
                }
            }
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 6000
            readTimeout = if (stream) 18000 else 12000
            setRequestProperty("Accept", if (stream) "text/event-stream" else "application/json")
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("Authorization", profile.authorization())
        }
        // Closing the socket on cancellation unblocks a streaming read even
        // before the socket timeout when changing tabs or leaving the launcher.
        val cleanup = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { connection.disconnect() }
        }
        try {
            ensureActive()
            block(connection)
        } finally { cleanup.cancel() }
    }
}
