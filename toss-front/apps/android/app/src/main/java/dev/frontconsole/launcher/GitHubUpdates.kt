package dev.frontconsole.launcher

import org.bouncycastle.math.ec.rfc8032.Ed25519
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal const val PORTAL_REPO = "Z3r0c0k3/front-portal"
private const val RELEASES = "https://api.github.com/repos/$PORTAL_REPO/releases"
private const val APK = "Front-PORTAL-Android.apk"
private const val MAX_APK = 128L * 1024 * 1024
private const val PUBLIC_KEY = "87233f7810e32913f84c16a2befe7ee88a101eecb9129281891433a1f812c41c"
private const val INVALID = "릴리스 서명이나 파일 정보를 확인할 수 없어요. 설치를 중단했어요."

internal class UpdateFailure(val explanation: String) : Exception()
private fun invalid(): Nothing = throw UpdateFailure(INVALID)

internal data class UpdateOffer(
    val build: Int, val version: String, val versionCode: Int,
    val assetId: Long, val size: Long, val sha256: String
) {
    fun newerThan(installedBuild: Int, installedCode: Int): Boolean =
        versionCode >= installedCode && if (installedBuild > 0) build > installedBuild else versionCode > installedCode
}

internal fun releaseNumber(release: JSONObject): Int {
    if (release.opt("draft") != false || release.opt("prerelease") != false) invalid()
    val number = Regex("build-([1-9][0-9]*)").matchEntire(release.getString("tag_name"))?.groupValues?.get(1)
    return number?.toIntOrNull() ?: invalid()
}

private fun JSONObject.assetId(name: String): Long {
    val assets = getJSONArray("assets")
    val match = (0 until assets.length()).map(assets::getJSONObject).singleOrNull {
        it.optString("name") == name && it.optString("state") == "uploaded"
    } ?: invalid()
    return match.getLong("id").takeIf { it > 0 } ?: invalid()
}

private fun String.bytesFromHex() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

internal fun verifiedOffer(
    release: JSONObject, bytes: ByteArray, signature: ByteArray,
    publicKey: ByteArray = PUBLIC_KEY.bytesFromHex()
): UpdateOffer {
    if (signature.size != Ed25519.SIGNATURE_SIZE || publicKey.size != Ed25519.PUBLIC_KEY_SIZE ||
        !Ed25519.verify(signature, 0, publicKey, 0, bytes, 0, bytes.size)) invalid()
    val manifest = JSONObject(bytes.toString(Charsets.UTF_8))
    val build = releaseNumber(release)
    if (manifest.opt("schema") != 1 || manifest.opt("build") != build) invalid()
    val android = manifest.getJSONObject("android")
    if (android.opt("asset") != APK) invalid()
    val code = android.opt("versionCode") as? Int ?: invalid()
    val version = android.getString("version")
    val size = android.getLong("size")
    val hash = android.getString("sha256")
    if (code < 1 || !version.matches(Regex("[0-9]+[.][0-9]+[.][0-9]+")) || version.length > 40 ||
        size !in 1..MAX_APK || !hash.matches(Regex("[0-9a-f]{64}"))) invalid()
    return UpdateOffer(build, version, code, release.assetId(APK), size, hash)
}

// Never forward the GitHub API token to a signed download URL.
internal fun trustedAssetLocation(url: URL): Boolean =
    url.protocol == "https" && url.userInfo == null && url.port in listOf(-1, 443) &&
        url.host in setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")

internal fun copyVerifiedApk(source: InputStream, out: OutputStream, offer: UpdateOffer, progress: (Int) -> Unit) {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var received = 0L
    var last = -1
    while (true) {
        val count = source.read(buffer)
        if (count == -1) break
        received += count
        if (received > offer.size) invalid()
        digest.update(buffer, 0, count)
        out.write(buffer, 0, count)
        val percent = (received * 100 / offer.size).toInt()
        if (percent != last) progress(percent)
        last = percent
    }
    if (received != offer.size || !MessageDigest.isEqual(digest.digest(), offer.sha256.bytesFromHex())) invalid()
}

internal class GitHubUpdates(private val token: String) {
    private fun <T> read(assetId: Long?, maxSize: Long, consume: (InputStream) -> T): T {
        var url = URL(if (assetId == null) "$RELEASES/latest" else "$RELEASES/assets/$assetId")
        repeat(3) { step ->
            val connection = url.openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 25_000
                connection.setRequestProperty("User-Agent", "Front-PORTAL-Android")
                connection.setRequestProperty("Accept-Encoding", "identity")
                if (step == 0) {
                    connection.setRequestProperty("Authorization", "Bearer $token")
                    connection.setRequestProperty("Accept", if (assetId == null) "application/vnd.github+json" else "application/octet-stream")
                }
                when (connection.responseCode) {
                    200 -> {
                        if (connection.contentLengthLong > maxSize) invalid()
                        return connection.inputStream.use(consume)
                    }
                    301, 302, 303, 307, 308 -> {
                        if (assetId == null) invalid()
                        url = URL(connection.getHeaderField("Location") ?: invalid())
                        if (!trustedAssetLocation(url)) invalid()
                    }
                    401, 403, 404 -> throw UpdateFailure("GitHub 토큰의 만료일과 front-portal 저장소 읽기 권한을 확인해 주세요.")
                    else -> throw UpdateFailure("GitHub에 연결하지 못했어요. 잠시 후 다시 시도해 주세요.")
                }
            } finally {
                connection.disconnect()
            }
        }
        invalid()
    }

    private fun data(id: Long?, limit: Int): ByteArray = read(id, limit.toLong()) { input ->
        val buffer = ByteArray(4096)
        val out = ByteArrayOutputStream()
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            if (out.size() + count > limit) invalid()
            out.write(buffer, 0, count)
        }
        out.toByteArray()
    }

    fun check(): UpdateOffer? {
        val release = JSONObject(data(null, 256 * 1024).toString(Charsets.UTF_8))
        if (releaseNumber(release) <= BuildConfig.RELEASE_BUILD) return null
        val bytes = data(release.assetId("update.json"), 32 * 1024)
        val signature = data(release.assetId("update.sig"), Ed25519.SIGNATURE_SIZE)
        return verifiedOffer(release, bytes, signature).takeIf {
            it.newerThan(BuildConfig.RELEASE_BUILD, BuildConfig.VERSION_CODE)
        }
    }

    fun download(offer: UpdateOffer, file: File, progress: (Int) -> Unit) {
        read(offer.assetId, offer.size) { source ->
            file.outputStream().use { copyVerifiedApk(source, it, offer, progress) }
        }
    }
}
