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
import kotlinx.coroutines.CancellationException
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
 *
 * [verify], when given, runs right before files are trashed or deleted and returns the paths that
 * are still safe to clear (Duplicates checks that a copy of each still stays); the rest are left
 * alone, with a message.
 */
@Composable
internal fun rememberClearHandle(
    verify: (suspend (paths: List<String>) -> List<String>)? = null,
    onCleared: (paths: List<String>) -> Unit,
): ClearHandle {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val done by rememberUpdatedState(onCleared)
    val check by rememberUpdatedState(verify)
    val handle = remember { ClearHandle() }
    var confirm by remember { mutableStateOf<ClearRequest?>(null) }
    var waitingForSystem by remember { mutableStateOf<List<String>?>(null) }

    fun finished(paths: List<String>, toTrash: Boolean, folders: Boolean) {
        if (paths.isEmpty()) return
        Toast.makeText(context, CleanText.cleared(paths.size, toTrash, folders), Toast.LENGTH_SHORT).show()
        done(paths)
    }

    /** The paths of [paths] that are no longer there (trashed files are renamed to ".trashed-…"). */
    suspend fun gone(paths: List<String>): List<String> = withContext(Dispatchers.IO) { paths.filter { !File(it).exists() } }

    /** [paths] that [verify] still allows; says how many were left alone. */
    suspend fun stillSafe(paths: List<String>): List<String> {
        val v = check ?: return paths
        val safe = v(paths)
        val left = paths.size - safe.size
        if (left > 0) Toast.makeText(context, CleanText.leftAlone(left), Toast.LENGTH_LONG).show()
        return safe
    }

    val launchSystem = rememberIntentSenderLauncher { ok ->
        val paths = waitingForSystem
        waitingForSystem = null
        handle.busy = false
        if (paths != null) {
            // Some may have gone to Trash before Android asked about the rest.
            FileOps.notifyChanged()
            scope.launch {
                val went = gone(paths)
                if (ok) finished(went, toTrash = true, folders = false) else if (went.isNotEmpty()) done(went)
            }
        }
    }

    fun deleteForever(req: ClearRequest) {
        // FileOps runs the deleting in the process scope: leaving this screen doesn't stop it half way.
        scope.launch {
            handle.busy = true
            try {
                if (req.folders) {
                    // Deepest first, one empty folder at a time; a folder that gained something stays.
                    val result = FileOps.removeEmptyFolders(context, req.paths.map { LocalLoc(it) })
                    val skipped = result.notEmpty.size
                    if (skipped > 0) {
                        val what = if (skipped == 1) "1 folder isn't empty any more and was left alone." else "$skipped folders aren't empty any more and were left alone."
                        Toast.makeText(context, what, Toast.LENGTH_LONG).show()
                    }
                    val paths = result.removed.map { it.path }
                    if (paths.isNotEmpty()) finished(paths, toTrash = false, folders = true) else done(emptyList())
                } else {
                    val paths = stillSafe(req.paths)
                    if (paths.isNotEmpty()) {
                        FileOps.deleteForever(context, paths.map { LocalLoc(it) })
                        finished(paths, toTrash = false, folders = false)
                    } else {
                        done(emptyList())
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, e.message ?: "Couldn't delete them.", Toast.LENGTH_LONG).show()
                // Some may have gone before the one that failed.
                done(gone(req.paths))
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
                    if (!SettingsStore.get(context).useTrash || !FileOps.canTrash(context, req.paths.map { LocalLoc(it) })) {
                        confirm = req
                        return@launch
                    }
                    handle.busy = true
                    val paths = try {
                        stillSafe(req.paths)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Toast.makeText(context, "Couldn't check the files again, so nothing was cleared. Try again.", Toast.LENGTH_LONG).show()
                        emptyList()
                    }
                    if (paths.isEmpty()) {
                        handle.busy = false
                        done(emptyList())
                        return@launch
                    }
                    val result = try {
                        FileOps.trash(context, paths.map { LocalLoc(it) })
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        TrashResult.Failed(e.message ?: "Couldn't move them to Trash.")
                    }
                    when (val r = result) {
                        TrashResult.Done -> {
                            handle.busy = false
                            FileOps.notifyChanged()
                            finished(paths, toTrash = true, folders = false)
                        }
                        is TrashResult.NeedsConfirmation -> {
                            waitingForSystem = paths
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
