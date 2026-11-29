package com.iwankurnia.files.feature.vault.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * The vault's master key: AES-256-GCM, generated inside the Android Keystore (StrongBox when the
 * phone has one, else the TEE) and never leaves it. It only wraps the per-file data keys, so
 * StrongBox's slowness does not matter. Not bound to user authentication: the PIN and fingerprint
 * gate the UI and the provider, as in Gallery.
 *
 * Keystore keys belong to one app, so Files has its own key (Gallery's stays in Gallery); items
 * move between the apps as plaintext over the signature-protected provider and are encrypted again.
 */
internal object KeystoreMasterKey : VaultMasterKey {
    private const val ALIAS = "files_vault_v1"
    private const val TAG = "FilesVaultKey"

    @Volatile private var cached: SecretKey? = null

    @Synchronized
    override fun key(): SecretKey {
        cached?.let { return it }
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(ALIAS, null) as? SecretKey
        val key = existing ?: try {
            generate(strongBox = true)
        } catch (e: Exception) {
            // StrongBoxUnavailableException, or a ProviderException on phones that report it badly.
            Log.i(TAG, "StrongBox not available, using the TEE-backed Keystore: ${e.javaClass.simpleName}")
            runCatching { ks.deleteEntry(ALIAS) }
            generate(strongBox = false)
        }
        cached = key
        return key
    }

    private fun generate(strongBox: Boolean): SecretKey {
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .apply { if (strongBox) setIsStrongBoxBacked(true) }
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(spec)
            generateKey()
        }
    }
}
