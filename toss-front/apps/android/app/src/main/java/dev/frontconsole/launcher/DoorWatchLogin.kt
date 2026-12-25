package dev.frontconsole.launcher

import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.X509TrustManager
import org.json.JSONObject

internal class DoorWatchLoginError(val hint: String) : Exception()

internal object DoorWatchLogin {
    fun origin(input: String): String {
        val raw = input.trim()
        val uri = URI(if ("://" in raw) raw else "https://$raw")
        require(uri.scheme in listOf("http", "https", "ws", "wss") &&
            uri.port in listOf(-1, 8765, 8767) && uri.host != null &&
            uri.rawPath in listOf("", "/", "/ws") && uri.rawUserInfo == null &&
            uri.rawFragment == null && uri.rawQuery == null)
        val parts = uri.host.split('.').map { it.toInt() }
        require(parts.size == 4 && parts.all { it in 0..255 } && parts.joinToString(".") == uri.host)
        require(parts[0] == 10 || (parts[0] == 192 && parts[1] == 168) ||
            (parts[0] == 172 && parts[1] in 16..31))
        return "https://${uri.host}:8767"
    }

    // The first handshake never authenticates or sends credentials. The owner
    // checks the resulting fingerprint against the one displayed on the server.
    fun inspect(origin: String): String {
        var digest: String? = null
        val probe = object : X509TrustManager {
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, auth: String?) {
                throw CertificateException()
            }
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, auth: String?) {
                val cert = chain?.firstOrNull() ?: throw CertificateException()
                cert.checkValidity()
                digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
                    .joinToString("") { "%02x".format(it) }
                throw CertificateException("Fingerprint only")
            }
        }
        val connection = URL("$origin/api/access").openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 4000
            connection.readTimeout = 4000
            connection.instanceFollowRedirects = false
            connection.sslSocketFactory = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf(probe), null)
            }.socketFactory
            try { connection.connect() } catch (e: SSLException) {
                if (digest == null) throw e
            }
        } finally {
            connection.disconnect()
        }
        return digest ?: throw SSLException("Missing certificate")
    }

    fun exchange(origin: String, pin: String, password: String, prior: DoorWatchClient?): String {
        require(pin.matches(Regex("[a-f0-9]{64}")))
        require(prior == null || (origin == prior.origin && prior.certificatePin == pin))
        val data = JSONObject().put("client", "front").put("password", password)
        if (prior != null) data.put("session", prior.authToken)
        val connection = URL("$origin/api/login").openConnection() as HttpsURLConnection
        try {
            with(connection) {
                sslSocketFactory = SSLContext.getInstance("TLS").apply {
                    init(null, arrayOf(LabTrust(pin)), null)
                }.socketFactory
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 4000
                readTimeout = 6000
                requestMethod = "POST"
                setRequestProperty("Content-Type","application/json")
                doOutput = true
                val bytes = data.toString().toByteArray()
                setFixedLengthStreamingMode(bytes.size)
                outputStream.use { it.write(bytes) }
                when (responseCode) {
                    200 -> {
                        val token = JSONObject(inputStream.use { labBytes(it, 4096).toString(Charsets.UTF_8) })
                            .getString("token")
                        return "$origin#$pin.$token"
                    }
                    401 -> throw DoorWatchLoginError("공통 비밀번호를 확인해 주세요.")
                    404 -> throw DoorWatchLoginError("서버에서 password 명령으로 비밀번호를 먼저 설정하세요.")
                    429 -> throw DoorWatchLoginError("1분 뒤 다시 시도하세요.")
                    else -> throw DoorWatchLoginError("서버에서 로그인할 수 없어요.")
                }
            }
        } finally {
            connection.disconnect()
        }
    }
}
