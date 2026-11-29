package com.iwankurnia.files.feature.network

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/**
 * Android 17 (API 37) puts devices on the local network behind a runtime permission ("Nearby
 * devices"). Earlier versions need nothing, so this is always granted there.
 */
class LocalNetworkAccess(val granted: Boolean, val request: () -> Unit, val openSettings: () -> Unit)

private const val API_LOCAL_NETWORK = 37

fun hasLocalNetworkAccess(context: Context): Boolean =
    Build.VERSION.SDK_INT < API_LOCAL_NETWORK ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

@Composable
fun rememberLocalNetworkAccess(onResult: (Boolean) -> Unit = {}): LocalNetworkAccess {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(hasLocalNetworkAccess(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { granted = hasLocalNetworkAccess(context) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        onResult(ok)
    }
    return LocalNetworkAccess(
        granted = granted,
        request = {
            if (Build.VERSION.SDK_INT >= API_LOCAL_NETWORK && !granted) launcher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) else onResult(true)
        },
        openSettings = {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        },
    )
}
