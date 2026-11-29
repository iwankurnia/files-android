package com.iwankurnia.files.feature.vault

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.iwankurnia.files.feature.vault.data.AndroidVaultPlatform
import com.iwankurnia.files.feature.vault.data.KeystoreMasterKey
import com.iwankurnia.files.feature.vault.data.VaultCrypto
import com.iwankurnia.files.feature.vault.data.VaultStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.io.File

/**
 * Wires the vault up: the store (one per process, also used by VaultProvider, which can start
 * before the Application), the lock session, FLAG_SECURE on vault screens, and the clean-up of
 * decrypted copies. Nothing here touches the disk or the Keystore on the main thread.
 */
object VaultModule {
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var storeInstance: VaultStore? = null

    /** The shared vault. Cheap to call; its methods block, so use them off the main thread. */
    fun store(context: Context): VaultStore = storeInstance ?: synchronized(this) {
        storeInstance ?: run {
            val app = context.applicationContext
            VaultStore(File(app.filesDir, "vault"), VaultCrypto(KeystoreMasterKey), AndroidVaultPlatform(app))
        }.also { storeInstance = it }
    }

    /** Decrypted copies for the built-in viewers: cacheDir/vault-open/<id>/<name>. */
    fun openCopiesDir(context: Context): File = File(context.applicationContext.cacheDir, "vault-open")

    fun init(app: Application) {
        VaultSession.init(app)
        VaultSession.onLock { onLocked(app) }
        app.registerActivityLifecycleCallbacks(SecureWindows)
        scope.launch {
            wipeOpenCopies(app)
            val store = store(app)
            runCatching { store.ensureLoaded() }
            // Gallery observes the items uri: tell it when the list or the lock changes.
            combine(store.entries, VaultSession.unlocked) { _, _ -> Unit }.collect {
                runCatching { app.contentResolver.notifyChange(VaultContract.ITEMS_URI, null) }
            }
        }
    }

    private fun onLocked(app: Context) {
        VaultThumbs.clear()
        storeInstance?.forgetKeys()
        scope.launch { wipeOpenCopies(app) }
    }

    /** Deletes the decrypted copies (on start, when the vault locks, when its list shows again). */
    fun wipeOpenCopies(context: Context) {
        openCopiesDir(context).deleteRecursively()
        VaultSession.openCopies.value = false
    }

    /** Puts FLAG_SECURE on every Files window while a vault screen or a decrypted copy is shown. */
    private object SecureWindows : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            val owner = activity as? ComponentActivity ?: return
            owner.lifecycleScope.launch {
                VaultSession.secureWindow.collect { on ->
                    if (on) activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
        }

        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityResumed(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }
}
