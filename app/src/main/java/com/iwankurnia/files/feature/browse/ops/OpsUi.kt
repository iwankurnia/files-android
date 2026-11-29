package com.iwankurnia.files.feature.browse.ops

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.toRoute
import com.iwankurnia.files.core.data.Sources
import com.iwankurnia.files.core.data.Volumes
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.decodeLoc
import com.iwankurnia.files.core.model.encode
import com.iwankurnia.files.core.ui.groupShape
import com.iwankurnia.files.nav.BrowseRoute
import com.iwankurnia.files.nav.SelectRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/*
 * Small pieces the Select, Move to and Trash screens share. Kept in the ops package (owned by the
 * same person) so they can't clash with names in feature.browse.
 */

/**
 * Asks for the notification permission once, before the first copy or move, then runs `then`
 * whatever the answer (copies run without it; Android lists them in its task manager).
 */
@Composable
internal fun rememberAskNotificationsOnce(): (then: () -> Unit) -> Unit {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        val next = pending
        pending = null
        next?.invoke()
    }
    return remember(launcher) {
        { then ->
            val prefs = context.getSharedPreferences("file_ops", Context.MODE_PRIVATE)
            val needs = Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            if (needs && !prefs.getBoolean("asked_notifications", false)) {
                prefs.edit { putBoolean("asked_notifications", true) }
                pending = then
                try {
                    launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } catch (_: Exception) {
                    pending = null
                    then()
                }
            } else {
                then()
            }
        }
    }
}

/** Launches a system confirmation (Trash, restore, delete); [onResult] gets true when the person agreed. */
@Composable
internal fun rememberIntentSenderLauncher(onResult: (ok: Boolean) -> Unit): (IntentSender) -> Unit {
    val current by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        current(r.resultCode == Activity.RESULT_OK)
    }
    return remember(launcher) {
        { sender ->
            try {
                launcher.launch(IntentSenderRequest.Builder(sender).build())
            } catch (_: Exception) {
                current(false)
            }
        }
    }
}

/** One row of a grouped list: big outer corners on the first and last, small ones between. */
internal fun Modifier.groupItem(index: Int, count: Int, color: Color): Modifier =
    this.clip(groupShape(index, count)).background(color)

/** Folders first (when [foldersFirst]), then name A to Z, ignoring case: the same order as Browse. */
internal fun sortForListing(entries: List<FileEntry>, foldersFirst: Boolean = true): List<FileEntry> =
    entries.sortedWith(
        compareBy<FileEntry> { if (foldersFirst && !it.isDir) 1 else 0 }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
    )

/** Total bytes in [locs], walking folders (phone folders with java.io.File, network ones through their source). */
internal suspend fun totalSizeOf(locs: List<Loc>): Long = withContext(Dispatchers.IO) {
    var total = 0L
    for (loc in locs) {
        currentCoroutineContext().ensureActive()
        total += runCatching {
            when (loc) {
                is LocalLoc -> {
                    val f = File(loc.path)
                    if (f.isDirectory) f.walkTopDown().filter { it.isFile }.sumOf { it.length() } else f.length()
                }
                else -> sizeThroughSource(loc)
            }
        }.getOrDefault(0L)
    }
    total
}

private suspend fun sizeThroughSource(loc: Loc): Long {
    val source = Sources.of(loc)
    val e = source.stat(loc.path) ?: return 0
    if (!e.isDir) return e.size
    var total = 0L
    for (child in source.list(loc.path)) {
        currentCoroutineContext().ensureActive()
        total += if (child.isDir) sizeThroughSource(child.loc) else child.size
    }
    return total
}

/**
 * After a copy or move starts: back to the folder it went to. Pops the Select and Move to
 * screens, then opens [dest] unless that folder is already showing underneath.
 */
internal fun goToFolder(nav: NavController, dest: Loc) {
    val popped = runCatching { nav.popBackStack<SelectRoute>(inclusive = true) }.getOrDefault(false)
    if (!popped) nav.popBackStack()
    val top = nav.currentBackStackEntry
    val showing = if (top?.destination?.hasRoute<BrowseRoute>() == true) {
        runCatching { top.toRoute<BrowseRoute>().loc?.let(::decodeLoc) ?: LocalLoc(Volumes.internalRoot()) }.getOrNull()
    } else {
        null
    }
    if (showing == null || !CopyEngine.samePlace(showing, dest)) nav.navigate(BrowseRoute(dest.encode()))
}
