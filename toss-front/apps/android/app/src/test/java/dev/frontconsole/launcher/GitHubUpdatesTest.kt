package dev.frontconsole.launcher

import org.bouncycastle.math.ec.rfc8032.Ed25519
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.URL
import java.security.MessageDigest

class GitHubUpdatesTest {
    private val packageBytes = "test application".toByteArray()
    private val apk = "Front-PORTAL-Android.apk"
    private val release = JSONObject().put("tag_name", "build-27").put("draft", false).put("prerelease", false)
        .put("assets", JSONArray().put(JSONObject().put("name", apk).put("state", "uploaded").put("id", 1234)))
    private val android = JSONObject().put("version", "0.8.4").put("versionCode", 14).put("asset", apk)
        .put("size", packageBytes.size)
        .put("sha256", MessageDigest.getInstance("SHA-256").digest(packageBytes).joinToString("") { "%02x".format(it) })
    private val metadata = JSONObject().put("schema", 1).put("build", 27).put("android", android)
    private val testSeed = ByteArray(32) { it.toByte() }
    private val publicKey = ByteArray(32).also { Ed25519.generatePublicKey(testSeed, 0, it, 0) }
    private fun sign(message: ByteArray) = ByteArray(64).also {
        Ed25519.sign(testSeed, 0, message, 0, message.size, it, 0)
    }

    private fun verify(): UpdateOffer {
        val json = metadata.toString().toByteArray()
        return verifiedOffer(release, json, sign(json), publicKey)
    }

    private fun refuse(task: () -> Any?) {
        assertThrows(UpdateFailure::class.java) { task() }
    }

    @Test fun buildControlsUpdatesWithoutDowngradingAndroid() {
        val offer = verify()
        assertEquals(1234L, offer.assetId)
        assertTrue(offer.newerThan(26, 14))
        assertFalse(offer.newerThan(27, 14))
        assertFalse(offer.newerThan(28, 13))
        assertFalse(offer.newerThan(20, 15))
        assertTrue(offer.newerThan(0, 13))
        assertFalse(offer.newerThan(0, 14))
    }

    @Test fun requiresExactSignedBytesAndTrustedPublicKey() {
        val message = metadata.toString().toByteArray()
        val sig = sign(message)
        refuse { verifiedOffer(release, message, sig) }
        refuse { verifiedOffer(release, message + byteArrayOf(32), sig, publicKey) }
        refuse { verifiedOffer(release, message, sig.copyOf(63), publicKey) }
        sig[0] = (sig[0].toInt() xor 1).toByte()
        refuse { verifiedOffer(release, message, sig, publicKey) }
    }

    @Test fun rejectsMisboundOrMalformedAssets() {
        metadata.put("build", 28)
        refuse { verify() }
        metadata.put("build", 27)
        android.put("asset", "wrong.apk")
        refuse { verify() }
        android.put("asset", apk).put("size", 256 * 1024 * 1024)
        refuse { verify() }
        android.put("size", packageBytes.size)
        release.getJSONArray("assets").apply { put(getJSONObject(0)) }
        refuse { verify() }
    }

    @Test fun onlyAcceptsStableNumberedReleases() {
        for (tag in listOf("build-2.0", "build-027", "build-0", "build-2147483648", "v0.8.4")) {
            refuse { releaseNumber(release.put("tag_name", tag)) }
        }
        release.put("tag_name", "build-27")
        refuse { releaseNumber(release.put("draft", true)) }
        refuse { releaseNumber(release.put("draft", false).put("prerelease", true)) }
    }

    @Test fun validatesSizeAndHashBeforeOfferingInstaller() {
        val offer = verify()
        val out = ByteArrayOutputStream()
        var progress = 0
        copyVerifiedApk(packageBytes.inputStream(), out, offer) { progress = it }
        assertArrayEquals(packageBytes, out.toByteArray())
        assertEquals(100, progress)
        for (bad in listOf(packageBytes.dropLast(1).toByteArray(), packageBytes + byteArrayOf(0), ByteArray(packageBytes.size))) {
            refuse { copyVerifiedApk(bad.inputStream(), ByteArrayOutputStream(), offer) {} }
        }
    }

    @Test fun downloadRedirectsRequireExactGitHubHostsOverHttps() {
        assertTrue(trustedAssetLocation(URL("https://release-assets.githubusercontent.com/x?token=temporary")))
        assertTrue(trustedAssetLocation(URL("https://objects.githubusercontent.com/x")))
        for (url in listOf("http://objects.githubusercontent.com/path", "https://objects.githubusercontent.com.evil.example",
            "https://api.github.com/", "https://user@objects.githubusercontent.com", "https://objects.githubusercontent.com:8443/x")) {
            assertFalse(trustedAssetLocation(URL(url)))
        }
    }
}
