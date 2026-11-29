package com.iwankurnia.files.feature.network.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Seals small secrets (passwords, key files). */
interface SecretCipher {
    fun encrypt(plain: ByteArray): ByteArray
    fun decrypt(sealed: ByteArray): ByteArray
}

/**
 * AES-256-GCM. On the phone the key lives in the Android Keystore (it never leaves the secure
 * hardware); the JVM tests pass a software key. Output: version byte, IV length, IV, ciphertext+tag.
 */
class AesGcmSecretCipher(private val key: () -> SecretKey) : SecretCipher {
    override fun encrypt(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance(TRANSFORMATION)
        // The Keystore picks a fresh random IV itself (it refuses caller IVs), and so does the JCE.
        c.init(Cipher.ENCRYPT_MODE, key())
        val iv = c.iv
        val body = c.doFinal(plain)
        return byteArrayOf(VERSION, iv.size.toByte()) + iv + body
    }

    override fun decrypt(sealed: ByteArray): ByteArray {
        if (sealed.size < 2 || sealed[0] != VERSION) throw IOException("Unknown secret format.")
        val ivLen = sealed[1].toInt() and 0xFF
        if (sealed.size < 2 + ivLen + 16) throw IOException("The secret is cut short.")
        val iv = sealed.copyOfRange(2, 2 + ivLen)
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        return c.doFinal(sealed, 2 + ivLen, sealed.size - 2 - ivLen)
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val VERSION: Byte = 1
    }
}

/** AES keys that live in the Android Keystore, made on first use. */
object KeystoreAes {
    /** The key that seals saved network passwords and key files. */
    const val CREDENTIALS_ALIAS = "files_net_creds"

    /** The key that seals the Send to PC private key when it has to live outside the Keystore. */
    const val SEND_TO_PC_ALIAS = "files_send_to_pc_wrap"

    @Synchronized
    fun key(alias: String): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }
}
