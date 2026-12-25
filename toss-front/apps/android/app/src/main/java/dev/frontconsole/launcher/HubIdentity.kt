package dev.frontconsole.launcher

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** TLS identity: standard X.509/EC, encrypted at rest with an Android Keystore AES key. */
internal object HubIdentity {
    private const val wrapAlias = "front-console-hub-wrap-v1"
    private const val fileName = "hub-identity-v1.bin"
    internal val password = "front-console-local".toCharArray()

    fun loadOrCreate(context: Context): Pair<KeyStore, X509Certificate> {
        val wrapKey = wrappingKey()
        val file = context.getFileStreamPath(fileName)
        val pkcs12 = if (file.exists()) {
            val data = file.readBytes()
            require(data.size > 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, wrapKey, GCMParameterSpec(128, data.copyOfRange(0, 12)))
            val plain = cipher.doFinal(data.copyOfRange(12, data.size))
            KeyStore.getInstance("PKCS12").apply { load(ByteArrayInputStream(plain), password) }
        } else {
            val provider = BouncyCastleProvider()
            val pair = KeyPairGenerator.getInstance("EC", provider).apply {
                initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
            }.generateKeyPair()
            val subject = X500Name("CN=front-console.local")
            val now = System.currentTimeMillis()
            val builder = JcaX509v3CertificateBuilder(subject, BigInteger.valueOf(now),
                Date(now - 60_000), Date(now + 3650L * 24 * 3600 * 1000), subject, pair.public)
            builder.addExtension(Extension.subjectAlternativeName, false,
                GeneralNames(GeneralName(GeneralName.dNSName, "front-console.local")))
            val signer = JcaContentSignerBuilder("SHA256withECDSA").setProvider(provider).build(pair.private)
            val cert = JcaX509CertificateConverter().setProvider(provider).getCertificate(builder.build(signer))
            cert.verify(pair.public)
            val store = KeyStore.getInstance("PKCS12").apply {
                load(null, password)
                setKeyEntry("hub", pair.private, password, arrayOf(cert))
            }
            val bytes = ByteArrayOutputStream().also { store.store(it, password) }.toByteArray()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, wrapKey)
            val encrypted = cipher.iv + cipher.doFinal(bytes)
            val atomicFile = AtomicFile(file)
            val output = atomicFile.startWrite()
            try {
                output.write(encrypted)
                atomicFile.finishWrite(output)
            } catch (error: Exception) {
                atomicFile.failWrite(output)
                throw error
            }
            store
        }
        return pkcs12 to (pkcs12.getCertificate("hub") as X509Certificate)
    }

    private fun wrappingKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(wrapAlias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(wrapAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }.generateKey()
    }
}
