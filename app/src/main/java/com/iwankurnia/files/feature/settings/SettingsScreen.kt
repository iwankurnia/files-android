package com.iwankurnia.files.feature.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selectableGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.navigation.NavController
import com.iwankurnia.files.BuildConfig
import com.iwankurnia.files.core.data.AppSettings
import com.iwankurnia.files.core.data.NetworkCatalog
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.data.ThemeMode
import com.iwankurnia.files.core.data.VaultLockAfter
import com.iwankurnia.files.core.ui.BackButton
import com.iwankurnia.files.core.ui.ScreenTitle
import com.iwankurnia.files.core.ui.Group
import com.iwankurnia.files.core.ui.ListRow
import com.iwankurnia.files.core.ui.SectionCap
import com.iwankurnia.files.core.ui.Segmented
import com.iwankurnia.files.core.ui.SwitchRow
import com.iwankurnia.files.core.ui.parallaxTitle
import com.iwankurnia.files.feature.vault.ChangePinFlow
import com.iwankurnia.files.feature.vault.VaultConfirm
import com.iwankurnia.files.feature.vault.VaultSession
import com.iwankurnia.files.feature.vault.VaultSettingsRule
import com.iwankurnia.files.nav.NetworkRoute
import kotlinx.coroutines.launch

/** Settings (Settings.dc.html). Every choice writes through SettingsStore at once; there is no Save. */
@Composable
fun SettingsScreen(nav: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by SettingsStore.flow(context).collectAsStateWithLifecycle(initialValue = null)
    val fingerprint by VaultSession.fingerprintEnabled.collectAsStateWithLifecycle()
    val places by NetworkCatalog.placesFlow.collectAsStateWithLifecycle()
    val biometric = remember { runCatching { BiometricManager.from(context).canAuthenticate(BIOMETRIC_STRONG) }.getOrDefault(BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE) }
    var changingPin by rememberSaveable { mutableStateOf(false) }
    // A vault change waiting for the PIN (made only once it is right).
    var needsPin by remember { mutableStateOf<(() -> Unit)?>(null) }
    val back = dropUnlessResumed { nav.popBackStack() }

    fun update(change: (AppSettings) -> AppSettings) {
        scope.launch { SettingsStore.update(context, change) }
    }

    /** Makes the vault easier to open only with the PIN, unless it is open already. */
    fun vaultChange(weakens: Boolean, apply: () -> Unit) {
        if (VaultSettingsRule.asksForPin(weakens, VaultSession.hasPin.value, VaultSession.unlocked.value)) needsPin = apply else apply()
    }

    if (changingPin) {
        BackHandler { changingPin = false }
        ChangePinFlow(onDone = { changingPin = false })
        return
    }
    needsPin?.let { apply ->
        VaultConfirm(message = "This makes the vault easier to open, so it needs the vault's PIN first.") { ok ->
            needsPin = null
            if (ok) apply()
        }
        return
    }

    val s = settings
    val scroll = rememberScrollState()
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .verticalScroll(scroll)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // The top row and the title are one block, so they drift and fade together.
        Column(Modifier.fillMaxWidth().parallaxTitle(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BackButton(onClick = back)
            // The same tall header as every other top-level page (matches Gallery's Hidden and Trash).
            ScreenTitle("Settings", gapBelow = 10.dp)
        }
        if (s == null) return@Column

        Heading("Look")
        Group {
            item {
                ChoiceRow(
                    "Theme",
                    options = listOf("System", "Light", "Dark"),
                    selected = when (s.theme) { ThemeMode.SYSTEM -> "System"; ThemeMode.LIGHT -> "Light"; ThemeMode.DARK -> "Dark" },
                    onSelect = { o -> update { it.copy(theme = when (o) { "Light" -> ThemeMode.LIGHT; "Dark" -> ThemeMode.DARK; else -> ThemeMode.SYSTEM }) } },
                )
            }
        }

        Heading("Browsing")
        Group {
            item {
                SwitchRow("Show hidden files", s.showHidden, { on -> update { it.copy(showHidden = on) } }, subtitle = "Names that start with a dot, like .nomedia")
            }
            item { SwitchRow("Folders first", s.foldersFirst, { on -> update { it.copy(foldersFirst = on) } }) }
            item {
                SwitchRow(
                    "Open in built-in viewers", s.builtInViewers, { on -> update { it.copy(builtInViewers = on) } },
                    subtitle = "PDF, text, audio, archives and APKs open here. Off: always ask which app.",
                )
            }
        }

        Heading("Deleting")
        Group {
            item { SwitchRow("Use Trash", s.useTrash, { on -> update { it.copy(useTrash = on) } }, subtitle = "Off: deleting is for good, after one question") }
        }

        Heading("Clean-up rules")
        Group {
            item {
                val limits = listOf(100 to "100 MB", 500 to "500 MB", 1000 to "1 GB")
                ChoiceRow(
                    "Large files are bigger than",
                    options = limits.map { it.second },
                    selected = limits.firstOrNull { it.first == s.largeLimitMb }?.second.orEmpty(),
                    onSelect = { o -> limits.firstOrNull { it.second == o }?.let { (mb, _) -> update { it.copy(largeLimitMb = mb) } } },
                )
            }
            item {
                val days = listOf(30, 90, 180)
                ChoiceRow(
                    "Downloads are old after",
                    options = days.map { "$it days" },
                    selected = "${s.oldDownloadDays} days",
                    onSelect = { o -> o.substringBefore(' ').toIntOrNull()?.let { d -> update { it.copy(oldDownloadDays = d) } } },
                )
            }
        }

        Heading("Vault")
        Group {
            // Only phones with a strong (class 3) biometric sensor can unlock the vault this way.
            if (biometric == BiometricManager.BIOMETRIC_SUCCESS || biometric == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED) {
                item {
                    SwitchRow(
                        "Unlock with fingerprint", fingerprint,
                        { on -> vaultChange(VaultSettingsRule.weakens(fingerprintOn = on)) { VaultSession.setFingerprintEnabled(on) } },
                        subtitle = if (biometric == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED) "No fingerprint is set up on this phone yet. Add one in Android's settings." else null,
                    )
                }
            }
            item {
                ChoiceRow(
                    "Lock again",
                    options = VaultLockAfter.entries.map { it.label },
                    selected = s.vaultLockAfter.label,
                    onSelect = { o ->
                        VaultLockAfter.entries.firstOrNull { it.label == o }?.let { v ->
                            vaultChange(VaultSettingsRule.weakens(s.vaultLockAfter, v)) { update { it.copy(vaultLockAfter = v) } }
                        }
                    },
                )
            }
            item {
                ListRow(
                    title = "Shared with Gallery",
                    subtitle = "One vault for both apps: Gallery calls it Hidden. A change to the PIN or these settings applies to both.",
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                )
            }
            item { NavRow("Change PIN", null) { changingPin = true } }
        }

        Heading("Network and PC")
        Group {
            item {
                val saved = when (places.size) {
                    0 -> "None saved yet."
                    else -> "${places.size} saved."
                }
                NavRow("Network locations", "$saved Passwords stay encrypted on this phone.") { nav.navigate(NetworkRoute) }
            }
            item {
                // Iwan, 2026-11-30: a switch, on by default (not a one-time prompt).
                SwitchRow(
                    "Let Music use your network shares", s.shareWithMusic, { on -> update { it.copy(shareWithMusic = on) } },
                    subtitle = "Music plays from the locations saved here, with their sign-ins, so you add a share only once. Only your own apps can ask.",
                )
            }
            item {
                // Iwan, 2026-11-30: Video gets its own switch, on by default, separate from Music's.
                SwitchRow(
                    "Let Video use your network shares", s.shareWithVideo, { on -> update { it.copy(shareWithVideo = on) } },
                    subtitle = "Video plays from the locations saved here, with their sign-ins, so you add a share only once. Only your own apps can ask.",
                )
            }
            item {
                SwitchRow(
                    "Ask before a computer connects", s.askBeforePcConnects, { on -> update { it.copy(askBeforePcConnects = on) } },
                    subtitle = "For Send to PC. Each new browser needs your OK.",
                )
            }
        }

        Heading("About")
        Group {
            item {
                ListRow(
                    title = "Files ${BuildConfig.VERSION_NAME}",
                    subtitle = "Your files stay on this phone. No accounts, no cloud, no tracking.",
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                )
            }
            item {
                ListRow(
                    title = "Source code",
                    subtitle = "github.com/iwankurnia/files-android",
                    trailing = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    onClick = { openInBrowser(context, SOURCE_URL) },
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
    }
}

private const val SOURCE_URL = "https://github.com/iwankurnia/files-android"

@Composable
private fun Heading(text: String) = SectionCap(text, Modifier.padding(top = 8.dp, bottom = 2.dp).semantics { heading() })

/** A title over a Segmented control (Theme, limits, Lock again). */
@Composable
private fun ChoiceRow(title: String, options: List<String>, selected: String, onSelect: (String) -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        Segmented(options, selected, onSelect, Modifier.fillMaxWidth().semantics { selectableGroup() })
    }
}

/** A row that opens another screen, with a chevron. */
@Composable
private fun NavRow(title: String, subtitle: String?, onClick: () -> Unit) {
    ListRow(
        title = title,
        subtitle = subtitle,
        trailing = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        modifier = Modifier.heightIn(min = 64.dp),
    )
}

private fun openInBrowser(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "No browser on this phone opens links.", Toast.LENGTH_SHORT).show()
    }
}
