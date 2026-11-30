package com.iwankurnia.files.feature.vault

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.feature.archive.ArchiveSessions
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
        }.also { s ->
            // Every new photo or video gets its encrypted thumbnail straight away, in the background.
            s.onAdded = { e -> VaultThumbs.makeSoon(s, e) }
            storeInstance = s
        }
    }

    /** Decrypted copies for the built-in viewers: cacheDir/vault-open/<id>/<name>. */
    fun openCopiesDir(context: Context): File = File(context.applicationContext.cacheDir, "vault-open")

    /**
     * Entries opened from an archive that is itself a vault copy: cacheDir/vault-open/_archive/...
     * ("_" never starts a vault id), so they are wiped with the other copies when the vault locks.
     */
    fun openArchiveEntriesDir(context: Context): File = File(openCopiesDir(context), "_archive")

    /** True when [loc] is a decrypted copy (or something unpacked from one) in [openCopiesDir]. */
    fun isOpenCopy(context: Context, loc: Loc?): Boolean =
        loc is LocalLoc && loc.path.startsWith(openCopiesDir(context).absolutePath + "/")

    /** How long the lock waits for viewers of decrypted copies to leave before wiping them anyway. */
    private const val COPY_VIEWERS_GRACE_MS = 5_000L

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
        // Listings and passwords of archives opened from the vault go with the lock.
        ArchiveSessions.forgetUnder(openCopiesDir(app))
        scope.launch {
            // Screens showing a decrypted copy leave first (VaultCopyGuard pops them back to the
            // lock screen); they hold FLAG_SECURE until they are gone.
            VaultSession.awaitCopyViewersGone(COPY_VIEWERS_GRACE_MS)
            // Unlocked again meanwhile: those copies may be in use; the next lock wipes them.
            if (!VaultSession.unlocked.value) wipeOpenCopies(app)
        }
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
