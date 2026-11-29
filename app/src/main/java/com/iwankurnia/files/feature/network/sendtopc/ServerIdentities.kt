package com.iwankurnia.files.feature.network.sendtopc

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.iwankurnia.files.feature.network.data.AesGcmSecretCipher
import com.iwankurnia.files.feature.network.data.KeystoreAes
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.security.auth.x500.X500Principal

/**
 * Where the Send to PC certificate comes from. Made once and kept, so the fingerprint the person
 * compares stays the same every time.
 *
 * 1. Preferred: an EC P-256 key generated inside the Android Keystore, whose self-signed X.509
 *    certificate Android makes itself (KeyGenParameterSpec subject, serial and dates). The private
 *    key never leaves the secure hardware; TLS signs with it through the Keystore.
 * 2. Fallback, only if that key fails the in-memory TLS handshake ([TlsSelfTest]): an EC key and a
 *    certificate made with BouncyCastle; the private key is kept in filesDir sealed with an AES key
 *    from the Keystore.
 *
 * The choice is remembered in filesDir/sendtopc/mode.
 */
object ServerIdentities {
    private const val MODE_KEYSTORE = "keystore"
    private const val MODE_SOFTWARE = "software"

    fun load(context: Context): ServerIdentity {
        val dir = File(context.filesDir, "sendtopc").apply { mkdirs() }
        val modeFile = File(dir, "mode")
        val mode = runCatching { modeFile.readText().trim() }.getOrNull()

        if (mode != MODE_SOFTWARE) {
            val id = runCatching { keystoreIdentity() }.getOrNull()
            if (id != null && TlsSelfTest.handshake(id.sslContext())) {
                if (mode != MODE_KEYSTORE) runCatching { modeFile.writeText(MODE_KEYSTORE) }
                return id
            }
        }
        val id = softwareIdentity(dir)
        runCatching { modeFile.writeText(MODE_SOFTWARE) }
        return id
    }

    private fun commonName() = "Files on ${Build.MODEL}".take(60)

    private fun keystoreIdentity(): ServerIdentity {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(ServerIdentity.ALIAS)) {
            val now = System.currentTimeMillis()
            val spec = KeyGenParameterSpec.Builder(ServerIdentity.ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                .setCertificateSubject(X500Principal("CN=${commonName().replace(Regex("[,=+<>#;\"\\\\]"), " ")}"))
                .setCertificateSerialNumber(BigInteger(63, SecureRandom()).add(BigInteger.ONE))
                .setCertificateNotBefore(Date(now - TimeUnit.DAYS.toMillis(1)))
                .setCertificateNotAfter(Date(now + TimeUnit.DAYS.toMillis(3650)))
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply { initialize(spec) }.generateKeyPair()
        }
        val key = ks.getKey(ServerIdentity.ALIAS, null) as PrivateKey
        val cert = ks.getCertificate(ServerIdentity.ALIAS) as X509Certificate
        return ServerIdentity(key, cert)
    }

    private fun softwareIdentity(dir: File): ServerIdentity {
        val certFile = File(dir, "cert.der")
        val keyFile = File(dir, "key.sealed")
        val cipher = AesGcmSecretCipher { KeystoreAes.key(KeystoreAes.SEND_TO_PC_ALIAS) }
        if (certFile.isFile && keyFile.isFile) {
            runCatching {
                val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(certFile.readBytes())) as X509Certificate
                val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(cipher.decrypt(keyFile.readBytes())))
                return ServerIdentity(key, cert)
            }
        }
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), SecureRandom()) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val cert = SelfSignedCert.create(
            keys, commonName(),
            Date(now - TimeUnit.DAYS.toMillis(1)), Date(now + TimeUnit.DAYS.toMillis(3650)),
            BigInteger(63, SecureRandom()).add(BigInteger.ONE),
        )
        keyFile.writeBytes(cipher.encrypt(keys.private.encoded))
        certFile.writeBytes(cert.encoded)
        return ServerIdentity(keys.private, cert)
    }
}
