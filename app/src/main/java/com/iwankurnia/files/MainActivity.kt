package com.iwankurnia.files

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.navigation.compose.rememberNavController
import com.iwankurnia.files.core.data.AppSettings
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.ui.Cookie9
import com.iwankurnia.files.core.ui.FilesTheme
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.feature.vault.VaultContract
import com.iwankurnia.files.feature.vault.VaultUnlockRequestScreen
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import com.iwankurnia.files.feature.network.NetworkModule
import com.iwankurnia.files.feature.network.SharesContract
import com.iwankurnia.files.nav.AddLocationRoute
import com.iwankurnia.files.nav.AppNavHost

/** A FragmentActivity (still a ComponentActivity) so the vault can show BiometricPrompt. */
class MainActivity : FragmentActivity() {
    /** All files access ("Allow access to manage all files"); re-checked every time we come back. */
    private val hasAccess = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (intent?.action == VaultContract.ACTION_UNLOCK_VAULT) {
            showVaultUnlock()
            return
        }
        hasAccess.value = Environment.isExternalStorageManager()
        setContent {
            val settings by SettingsStore.flow(this).collectAsState(initial = AppSettings())
            FilesTheme(settings.theme) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                    if (hasAccess.value) {
                        val nav = rememberNavController()
                        AppNavHost(nav)
                        // Music's "Add a share in Files": straight to Add location (or editing one).
                        // Once per launch: a recreated activity restores the back stack, so it isn't opened twice.
                        var handled by rememberSaveable { mutableStateOf(false) }
                        LaunchedEffect(Unit) {
                            if (!handled) {
                                handled = true
                                addLocationRoute(intent)?.let { nav.navigate(it) }
                            }
                        }
                    } else {
                        AccessScreen(onAllow = ::askForAccess)
                    }
                }
            }
        }
    }

    /**
     * Gallery's "Unlock in Files" (docs/VAULT_PROVIDER.md): only the vault's lock screen, then
     * RESULT_OK once the vault is open (RESULT_CANCELED on back) and straight back to the caller.
     */
    private fun showVaultUnlock() {
        val fromGallery = callingPackage == VaultContract.GALLERY_PACKAGE
        setContent {
            val settings by SettingsStore.flow(this).collectAsState(initial = AppSettings())
            FilesTheme(settings.theme) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                    VaultUnlockRequestScreen(fromGallery) { ok ->
                        setResult(if (ok) RESULT_OK else RESULT_CANCELED)
                        finish()
                    }
                }
            }
        }
    }

    /** The Add location screen for [SharesContract.ACTION_ADD_LOCATION]; editing when the id is a saved location. */
    private fun addLocationRoute(intent: Intent?): AddLocationRoute? {
        if (intent?.action != SharesContract.ACTION_ADD_LOCATION) return null
        val id = intent.getStringExtra(SharesContract.EXTRA_LOCATION_ID)?.takeIf { it.isNotBlank() }
        val known = id != null && NetworkModule.ready && NetworkModule.store.find(id) != null
        return AddLocationRoute(editId = if (known) id else null)
    }

    override fun onResume() {
        super.onResume()
        if (intent?.action != VaultContract.ACTION_UNLOCK_VAULT) hasAccess.value = Environment.isExternalStorageManager()
    }

    private fun askForAccess() {
        val perApp = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
        try {
            startActivity(perApp)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }
}

/** First run: Files needs "All files access" before it can show anything. */
@Composable
private fun AccessScreen(onAllow: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(104.dp).background(cs.primaryContainer, Cookie9))
        Text("Files needs to see your files", style = MaterialTheme.typography.headlineMedium, color = cs.onSurface)
        Text(
            "Android asks once. Turn on “Allow access to manage all files” for Files, then come back. " +
                "Your files stay on this phone; nothing is uploaded anywhere.",
            style = MaterialTheme.typography.bodyLarge,
            color = cs.onSurfaceVariant,
        )
        PillButton("Open the setting", onAllow, style = PillStyle.ACCENT, big = true, modifier = Modifier.fillMaxWidth())
    }
}
