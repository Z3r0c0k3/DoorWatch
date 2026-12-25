package dev.frontconsole.launcher

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Keep the host, certificate pin and API credentials together in an authenticated
// record. Separate files and keys let a user reset just one failed connection.
internal class LabVault(context: Context) {
    private val directory = context.noBackupFilesDir
    private fun alias(service: LabService) = "frontportal.lab.v1.${service.name}"
    private fun file(service: LabService) = AtomicFile(File(directory, alias(service) + ".bin"))
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun load(service: LabService): LabProfile? {
        val file = file(service)
        if (!file.baseFile.exists()) return null
        val bytes = file.readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, store().getKey(alias(service), null), GCMParameterSpec(128, bytes, 0, 12))
        val text = cipher.doFinal(bytes, 12, bytes.size - 12).toString(Charsets.UTF_8)
        val json = JSONObject(text)
        return LabProfile(service, json.getString("origin"), json.getString("key"),
            json.getString("secret"), json.getString("pin"))
    }

    fun save(profile: LabProfile) {
        val file = file(profile.service)
        val alias = alias(profile.service)
        val key = store().getKey(alias, null) as? SecretKey ?: run {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generator.generateKey()
        }
        val text = JSONObject().put("origin", profile.origin).put("key", profile.key)
            .put("secret", profile.secret).put("pin", profile.pin).toString()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val encrypted = cipher.doFinal(text.toByteArray())
        check(cipher.iv.size == 12)
        val out = file.startWrite()
        try {
            out.write(cipher.iv)
            out.write(encrypted)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    fun remove(service: LabService) {
        store().deleteEntry(alias(service))
        file(service).delete()
    }
}

internal fun opnKeyFile(raw: String): Pair<String, String> {
    val fields = mutableMapOf<String, String>()
    val invalid = LabException("OPNsense에서 내려받은 key와 secret이 있는 파일을 선택해 주세요.")
    raw.removePrefix("\uFEFF").lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
        val name = line.substringBefore('=').trim()
        val value = line.substringAfter('=', "").trim()
        if (name !in listOf("key", "secret") || value.isEmpty() || fields.put(name, value) != null) throw invalid
    }
    return (fields["key"] ?: throw invalid) to (fields["secret"] ?: throw invalid)
}

// Never reuse a saved secret when the recipient or its trust anchor changes.
internal fun labDraft(service: LabService, address: String, key: String, secret: String, fingerprint: String,
                      saved: LabProfile?): LabProfile {
    val origin = labOrigin(service, address)
    val pin = labPin(fingerprint)
    val existing = saved?.takeIf { it.service == service && it.origin == origin && it.pin == pin }
    val id = key.trim().ifEmpty { existing?.key.orEmpty() }
    val token = secret.trim().ifEmpty { existing?.takeIf { it.key == id }?.secret.orEmpty() }
    if (saved != null && token.isEmpty()) throw LabException("주소, 인증서 또는 키가 바뀌면 인증 정보를 다시 입력해 주세요.")
    return LabProfile(service, origin, id, token, pin)
}
