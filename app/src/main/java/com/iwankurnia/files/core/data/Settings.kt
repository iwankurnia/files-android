package com.iwankurnia.files.core.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** When the vault locks again after it was opened. */
enum class VaultLockAfter(val label: String) { ON_LEAVE("On leaving"), ONE_MIN("1 min"), FIVE_MIN("5 min") }

/** Everything on the Settings screen. One store for the whole app (core), read by every feature. */
data class AppSettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val showHidden: Boolean = false,
    val foldersFirst: Boolean = true,
    val builtInViewers: Boolean = true,
    val useTrash: Boolean = true,
    /** Clean up: "Large files" are bigger than this. */
    val largeLimitMb: Int = 500,
    /** Clean up: downloads not opened for this many days are "old". */
    val oldDownloadDays: Int = 90,
    val vaultFingerprint: Boolean = true,
    val vaultLockAfter: VaultLockAfter = VaultLockAfter.ONE_MIN,
    /** Send to PC: each new browser needs an OK on the phone. */
    val askBeforePcConnects: Boolean = true,
    /** Browse: "list" or "grid". */
    val browseView: String = "list",
    /** Music may read the saved network locations and their sign-ins (feature.network SharesProvider). */
    val shareWithMusic: Boolean = true,
    /** Video may read them too, behind its own switch (Iwan, 2026-11-30: "Own switch, on"). */
    val shareWithVideo: Boolean = true,
)

private val Context.settingsStore by preferencesDataStore(name = "settings")

object SettingsStore {
    private val THEME = stringPreferencesKey("theme")
    private val SHOW_HIDDEN = booleanPreferencesKey("show_hidden")
    private val FOLDERS_FIRST = booleanPreferencesKey("folders_first")
    private val BUILT_IN_VIEWERS = booleanPreferencesKey("built_in_viewers")
    private val USE_TRASH = booleanPreferencesKey("use_trash")
    private val LARGE_LIMIT = intPreferencesKey("large_limit_mb")
    private val OLD_DAYS = intPreferencesKey("old_download_days")
    private val VAULT_FINGER = booleanPreferencesKey("vault_fingerprint")
    private val VAULT_LOCK = stringPreferencesKey("vault_lock_after")
    private val ASK_PC = booleanPreferencesKey("ask_pc")
    private val BROWSE_VIEW = stringPreferencesKey("browse_view")
    private val SHARE_WITH_MUSIC = booleanPreferencesKey("share_with_music")
    private val SHARE_WITH_VIDEO = booleanPreferencesKey("share_with_video")

    fun flow(context: Context): Flow<AppSettings> = context.applicationContext.settingsStore.data.map { it.toSettings() }

    suspend fun get(context: Context): AppSettings = flow(context).first()

    suspend fun update(context: Context, change: (AppSettings) -> AppSettings) {
        context.applicationContext.settingsStore.edit { p ->
            val n = change(p.toSettings())
            p[THEME] = n.theme.name
            p[SHOW_HIDDEN] = n.showHidden
            p[FOLDERS_FIRST] = n.foldersFirst
            p[BUILT_IN_VIEWERS] = n.builtInViewers
            p[USE_TRASH] = n.useTrash
            p[LARGE_LIMIT] = n.largeLimitMb
            p[OLD_DAYS] = n.oldDownloadDays
            p[VAULT_FINGER] = n.vaultFingerprint
            p[VAULT_LOCK] = n.vaultLockAfter.name
            p[ASK_PC] = n.askBeforePcConnects
            p[BROWSE_VIEW] = n.browseView
            p[SHARE_WITH_MUSIC] = n.shareWithMusic
            p[SHARE_WITH_VIDEO] = n.shareWithVideo
        }
    }

    private fun Preferences.toSettings(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            theme = this[THEME]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: d.theme,
            showHidden = this[SHOW_HIDDEN] ?: d.showHidden,
            foldersFirst = this[FOLDERS_FIRST] ?: d.foldersFirst,
            builtInViewers = this[BUILT_IN_VIEWERS] ?: d.builtInViewers,
            useTrash = this[USE_TRASH] ?: d.useTrash,
            largeLimitMb = this[LARGE_LIMIT] ?: d.largeLimitMb,
            oldDownloadDays = this[OLD_DAYS] ?: d.oldDownloadDays,
            vaultFingerprint = this[VAULT_FINGER] ?: d.vaultFingerprint,
            vaultLockAfter = this[VAULT_LOCK]?.let { runCatching { VaultLockAfter.valueOf(it) }.getOrNull() } ?: d.vaultLockAfter,
            askBeforePcConnects = this[ASK_PC] ?: d.askBeforePcConnects,
            browseView = this[BROWSE_VIEW] ?: d.browseView,
            shareWithMusic = this[SHARE_WITH_MUSIC] ?: d.shareWithMusic,
            shareWithVideo = this[SHARE_WITH_VIDEO] ?: d.shareWithVideo,
        )
    }
}
