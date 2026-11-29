package com.iwankurnia.files.feature.clean

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.feature.browse.ops.ConfirmDeleteDialog
import com.iwankurnia.files.feature.browse.ops.FileOps
import com.iwankurnia.files.feature.browse.ops.TrashResult
import com.iwankurnia.files.feature.browse.ops.rememberIntentSenderLauncher
import com.iwankurnia.files.feature.clean.data.CleanText
import com.iwankurnia.files.feature.clean.data.EmptyFolders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** What to clear: files go to Trash (or, with Trash off, are deleted after a question); folders are removed. */
data class ClearRequest(val paths: List<String>, val folders: Boolean = false)

@Stable
class ClearHandle internal constructor() {
    /** True while files are being moved or deleted. */
    var busy by mutableStateOf(false)
        internal set
    internal var run: (ClearRequest) -> Unit = {}

    fun clear(request: ClearRequest) = run(request)
}

/**
 * Clearing, the same way Select does it: Trash first (Android may ask once), a permanent delete
 * only after ConfirmDeleteDialog. Empty folders can't go to Trash: they are checked again (still
 * empty?) and removed after the question. [onCleared] gets the paths that went.
 */
@Composable
internal fun rememberClearHandle(onCleared: (paths: List<String>) -> Unit): ClearHandle {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val done by rememberUpdatedState(onCleared)
    val handle = remember { ClearHandle() }
    var confirm by remember { mutableStateOf<ClearRequest?>(null) }
    var waitingForSystem by remember { mutableStateOf<List<String>?>(null) }

    fun finished(paths: List<String>, toTrash: Boolean, folders: Boolean) {
        if (paths.isEmpty()) return
        Toast.makeText(context, CleanText.cleared(paths.size, toTrash, folders), Toast.LENGTH_SHORT).show()
        done(paths)
    }

    val launchSystem = rememberIntentSenderLauncher { ok ->
        val paths = waitingForSystem
        waitingForSystem = null
        handle.busy = false
        if (ok && paths != null) {
            FileOps.notifyChanged()
            finished(paths, toTrash = true, folders = false)
        }
    }

    fun deleteForever(req: ClearRequest) {
        scope.launch {
            handle.busy = true
            try {
                val paths = if (req.folders) {
                    // Deepest first, and only folders that are still empty.
                    withContext(Dispatchers.IO) {
                        req.paths.sortedByDescending { p -> p.count { it == '/' } }.filter { EmptyFolders.isEmptyTree(File(it)) }
                    }
                } else {
                    req.paths
                }
                val skipped = req.paths.size - paths.size
                if (skipped > 0) {
                    val what = if (skipped == 1) "1 folder isn't empty any more and was left alone." else "$skipped folders aren't empty any more and were left alone."
                    Toast.makeText(context, what, Toast.LENGTH_LONG).show()
                }
                if (paths.isNotEmpty()) {
                    FileOps.deleteForever(context, paths.map { LocalLoc(it) })
                    finished(paths, toTrash = false, folders = req.folders)
                } else {
                    done(emptyList())
                }
            } catch (e: Exception) {
                Toast.makeText(context, e.message ?: "Couldn't delete them.", Toast.LENGTH_LONG).show()
                done(emptyList())
            } finally {
                handle.busy = false
            }
        }
    }

    handle.run = { req ->
        if (req.paths.isNotEmpty() && !handle.busy) {
            if (req.folders) {
                confirm = req
            } else {
                scope.launch {
                    val locs = req.paths.map { LocalLoc(it) }
                    if (!SettingsStore.get(context).useTrash || !FileOps.canTrash(context, locs)) {
                        confirm = req
                        return@launch
                    }
                    handle.busy = true
                    val result = try {
                        FileOps.trash(context, locs)
                    } catch (e: Exception) {
                        TrashResult.Failed(e.message ?: "Couldn't move them to Trash.")
                    }
                    when (val r = result) {
                        TrashResult.Done -> {
                            handle.busy = false
                            FileOps.notifyChanged()
                            finished(req.paths, toTrash = true, folders = false)
                        }
                        is TrashResult.NeedsConfirmation -> {
                            waitingForSystem = req.paths
                            launchSystem(r.intentSender)
                        }
                        is TrashResult.Failed -> {
                            handle.busy = false
                            Toast.makeText(context, r.message, Toast.LENGTH_LONG).show()
                            confirm = req
                        }
                    }
                }
            }
        }
    }

    confirm?.let { req ->
        ConfirmDeleteDialog(
            req.paths.size,
            onDismiss = { confirm = null },
            onConfirm = {
                confirm = null
                deleteForever(req)
            },
        )
    }
    return handle
}
