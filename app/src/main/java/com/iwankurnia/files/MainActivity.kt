package com.iwankurnia.files

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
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
import androidx.navigation.compose.rememberNavController
import com.iwankurnia.files.core.data.AppSettings
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.ui.Cookie9
import com.iwankurnia.files.core.ui.FilesTheme
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.nav.AppNavHost

class MainActivity : ComponentActivity() {
    /** All files access ("Allow access to manage all files"); re-checked every time we come back. */
    private val hasAccess = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        hasAccess.value = Environment.isExternalStorageManager()
        setContent {
            val settings by SettingsStore.flow(this).collectAsState(initial = AppSettings())
            FilesTheme(settings.theme) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                    if (hasAccess.value) {
                        AppNavHost(rememberNavController())
                    } else {
                        AccessScreen(onAllow = ::askForAccess)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        hasAccess.value = Environment.isExternalStorageManager()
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
