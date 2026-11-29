package com.iwankurnia.files.feature.browse.ops

import android.content.Context
import android.content.IntentSender
import com.iwankurnia.files.core.data.NetworkCatalog
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.data.Sources
import com.iwankurnia.files.core.data.VolumeKind
import com.iwankurnia.files.core.data.Volumes
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.NetLoc
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong

/*
 * CONTRACT. feature.browse's ops owner implements the bodies; other features call these.
 * Keep the signatures; add, don't change.
 */

/** One running or just-finished operation, for progress bars and the notification. */
data class OpProgress(
    val id: Long,
    /** "Copying Wedding 2024.mp4 to phone", "Moving 3 items to Documents". */
    val title: String,
    val doneBytes: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long,
    val finished: Boolean = false,
    /** Plain-language error when it failed. */
    val error: String? = null,
)

/** What to do when a file with the same name already exists in the destination. */
enum class Resolution { REPLACE, KEEP_BOTH, SKIP }

/** A name that already exists at the destination. */
data class Clash(
    val source: Loc,
    val existing: Loc,
    val sourceSize: Long,
    val existingSize: Long,
    val sourceModified: Long,
    val existingModified: Long,
    /** True when the contents are byte-identical (then Skip is the obvious answer). */
    val sameContents: Boolean,
)

sealed interface TrashResult {
    data object Done : TrashResult
    /** Android wants the user to confirm (no MANAGE_MEDIA grant): launch it, then call [FileOps.trash] again is NOT needed. */
    data class NeedsConfirmation(val intentSender: IntentSender) : TrashResult
    data class Failed(val message: String) : TrashResult
}

/** What [FileOps.removeEmptyFolders] did. */
data class FolderRemoval(
    /** Folders that are gone now. */
    val removed: List<Loc>,
    /** Folders left alone: something is in them now (or they couldn't be removed). */
    val notEmpty: List<Loc>,
)

/** A queued copy or move, waiting for or running in FileOpService. */
internal data class OpJob(
    val id: Long,
    val sources: List<Loc>,
    val destDir: Loc,
    val move: Boolean,
    val resolutions: Map<String, Resolution>,
    val defaultResolution: Resolution,
    /** "Copying 3 items to Documents". */
    val title: String,
    /** "Copied 3 items to Documents". */
    val doneTitle: String,
)

object FileOps {
    private val _running = MutableStateFlow<List<OpProgress>>(emptyList())

    /** Running and recently finished operations, newest last. */
    val running: StateFlow<List<OpProgress>> get() = _running

    /** Bumps when files change (copy/move/delete/rename finished) so open listings reload. */
    val changes = MutableStateFlow(0L)

    /** How long a finished operation stays in [running] (the card shows "Done" meanwhile). */
    private const val DONE_SHOWN_MS = 3_000L
    private const val MAX_KEPT = 12

    private val ids = AtomicLong(0)
    internal val jobs = ConcurrentHashMap<Long, OpJob>()
    internal val queue = ConcurrentLinkedQueue<Long>()
    private val cancelled: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** Lives as long as the process: timed clean-up and the fallback runner when the service can't start. */
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Runs destructive work in [scope], so leaving the screen that asked for it can't stop it half
     * way (a cancelled caller just stops waiting); the caller still gets the result or the error.
     */
    private suspend fun <T> detached(block: suspend CoroutineScope.() -> T): T = scope.async(block = block).await()

    /** Stops a copy or move. A queued one is dropped; a running one stops after the current chunk and removes its partial file. */
    fun cancel(id: Long) {
        cancelled += id
        if (queue.remove(id)) {
            jobs.remove(id)
            cancelled -= id
            dismiss(id)
        }
    }

    /** True while [id] waits behind another operation that is running. */
    fun isWaiting(id: Long): Boolean {
        val now = runningId
        return now != null && now != id && queue.contains(id)
    }

    /** The job OpRunner is working on, if any. */
    @Volatile
    internal var runningId: Long? = null

    /** Removes a finished or failed operation from [running] (the card's "Dismiss"). */
    fun dismiss(id: Long) = _running.update { list -> list.filterNot { it.id == id } }

    /** Tells open listings to reload; call it after a system Trash or delete confirmation succeeds. */
    fun notifyChanged() = changes.update { it + 1 }

    /** True when [locs] can go to Android's Trash: all files on the phone, and Settings → Use Trash is on. */
    suspend fun canTrash(context: Context, locs: List<Loc>): Boolean {
        if (locs.isEmpty() || locs.any { it !is LocalLoc }) return false
        if (!SettingsStore.get(context).useTrash) return false
        return withContext(Dispatchers.IO) { locs.none { File(it.path).isDirectory } }
    }

    suspend fun rename(context: Context, loc: Loc, newName: String): Loc = withContext(Dispatchers.IO) {
        val name = newName.trim()
        NameRules.problem(name)?.let { throw IOException(it) }
        if (name == loc.name) return@withContext loc
        val parent = loc.parent() ?: throw IOException("This one can't be renamed.")
        val source = Sources.of(loc)
        source.stat(loc.path) ?: throw IOException("${loc.name} is no longer there.")
        val caseOnly = name.equals(loc.name, ignoreCase = true)
        if (!caseOnly && source.stat(parent.child(name).path) != null) {
            throw IOException("There's already something called $name here.")
        }
        val newPath = if (caseOnly) {
            // Phone storage ignores case, so "a.txt" → "A.txt" goes through a temporary name.
            val temp = source.rename(loc.path, ".rename-${System.currentTimeMillis()}-$name")
            try {
                source.rename(temp, name)
            } catch (e: Exception) {
                // Put it back under its old name rather than leave it hidden under the temporary one.
                withContext(NonCancellable) { runCatching { source.rename(temp, loc.name) } }
                throw e
            }
        } else {
            source.rename(loc.path, name)
        }
        val result: Loc = when (loc) {
            is LocalLoc -> LocalLoc(newPath)
            is NetLoc -> NetLoc(loc.locationId, newPath)
        }
        if (loc is LocalLoc) MediaTrash.scan(context, listOf(loc.path, newPath))
        notifyChanged()
        result
    }

    suspend fun newFolder(context: Context, parent: Loc, name: String): Loc = withContext(Dispatchers.IO) {
        val n = name.trim()
        NameRules.problem(n)?.let { throw IOException(it) }
        val source = Sources.of(parent)
        val target = parent.child(n)
        if (source.stat(target.path) != null) throw IOException("There's already something called $n here.")
        source.mkdirs(target.path)
        if (target is LocalLoc) MediaTrash.scan(context, listOf(target.path))
        notifyChanged()
        target
    }

    /**
     * Local files go to Android's Trash (30 days) when Settings → Use Trash is on; network files and
     * the "off" setting delete for good (callers confirm first).
     *
     * Returns [TrashResult.Failed] without touching anything when the items can't all go to Trash
     * (network files, Trash turned off, folders, files Android won't index): the message says why,
     * and callers then confirm a permanent delete with ConfirmDeleteDialog and [deleteForever].
     * [canTrash] answers the same question up front.
     */
    suspend fun trash(context: Context, locs: List<Loc>): TrashResult = detached {
        if (locs.isEmpty()) return@detached TrashResult.Done
        if (locs.any { it !is LocalLoc }) return@detached TrashResult.Failed("Network files can't go to Trash.")
        if (!SettingsStore.get(context).useTrash) {
            return@detached TrashResult.Failed("Trash is off in Settings, so these would be deleted for good.")
        }
        val files = locs.map { File(it.path) }.filter { it.exists() }
        if (files.isEmpty()) {
            notifyChanged()
            return@detached TrashResult.Done
        }
        if (files.any { it.isDirectory }) {
            return@detached TrashResult.Failed("Folders can't go to Android's Trash, so they would be deleted for good.")
        }
        val uris = MediaTrash.urisFor(context, files.map { it.absolutePath })
        val notIndexed = uris.filterValues { it == null }.keys
        if (notIndexed.isNotEmpty()) {
            val first = File(notIndexed.first()).name
            val message = if (notIndexed.size == 1) {
                "$first can't go to Trash, so it would be deleted for good."
            } else {
                "$first and ${notIndexed.size - 1} more can't go to Trash, so they would be deleted for good."
            }
            return@detached TrashResult.Failed(message)
        }
        val all = uris.values.filterNotNull()
        val refused = MediaTrash.setTrashed(context, all, trashed = true)
        if (refused.size < all.size) notifyChanged()
        if (refused.isEmpty()) TrashResult.Done else TrashResult.NeedsConfirmation(MediaTrash.trashRequest(context, refused, trashed = true))
    }

    /** Deletes [locs] for good (folders with everything in them). Keeps going when the screen that asked is left. */
    suspend fun deleteForever(context: Context, locs: List<Loc>): Unit = detached {
        val problems = mutableListOf<String>()
        val scanned = mutableListOf<String>()
        for (loc in locs) {
            try {
                Sources.of(loc).delete(loc.path)
                if (loc is LocalLoc) scanned += loc.path
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problems += CopyEngine.friendlyReason(e)
            }
        }
        MediaTrash.scan(context, scanned)
        notifyChanged()
        if (problems.isNotEmpty()) {
            val n = problems.size
            throw IOException(if (n == locs.size) "Couldn't delete ${if (n == 1) "it" else "them"}: ${problems.first()}" else "Couldn't delete $n of ${locs.size} items: ${problems.first()}")
        }
    }

    /**
     * Removes empty folders for good (Android's Trash takes no folders, so callers confirm first).
     * Phone folders only; anything else is left alone.
     *
     * Each folder is checked again (nothing in it but plain empty folders), then removed deepest
     * first with a plain delete that refuses a folder with anything in it. So a file a sync app or
     * the camera writes meanwhile is never destroyed: its folder is reported in
     * [FolderRemoval.notEmpty] and kept. Keeps going when the screen that asked is left.
     */
    suspend fun removeEmptyFolders(context: Context, folders: List<Loc>): FolderRemoval = detached {
        val removed = mutableListOf<Loc>()
        val kept = mutableListOf<Loc>()
        for (loc in folders.sortedByDescending { l -> l.path.count { it == '/' } }) {
            if (loc is LocalLoc && EmptyTrees.remove(File(loc.path))) removed += loc else kept += loc
        }
        if (removed.isNotEmpty()) {
            MediaTrash.scan(context, removed.map { it.path })
            notifyChanged()
        }
        FolderRemoval(removed, kept)
    }

    /**
     * Names in [sources] that already exist in [destDir]. An item clashing with itself (copying
     * into its own folder) is left out: the copy is kept as "name (1)".
     *
     * [Clash.sameContents]: files on the phone are compared byte by byte (stopping at the first
     * difference). When either file is on the network, reading both in full would be slow, so
     * only the sizes and the first and last 1 MB are compared.
     */
    suspend fun findClashes(context: Context, sources: List<Loc>, destDir: Loc): List<Clash> = withContext(Dispatchers.IO) {
        val destSource = Sources.of(destDir)
        val out = mutableListOf<Clash>()
        for (src in sources) {
            val existing = destSource.stat(destDir.child(src.name).path) ?: continue
            val target = destDir.child(src.name)
            if (CopyEngine.samePlace(target, src)) continue
            val srcEntry = Sources.of(src).stat(src.path) ?: continue
            val same = !srcEntry.isDir && !existing.isDir && srcEntry.size == existing.size &&
                runCatching { sameContents(src, target) }.getOrDefault(false)
            out += Clash(
                source = src,
                existing = target,
                sourceSize = srcEntry.size,
                existingSize = existing.size,
                sourceModified = srcEntry.modified,
                existingModified = existing.modified,
                sameContents = same,
            )
        }
        out
    }

    private suspend fun sameContents(a: Loc, b: Loc): Boolean {
        val sa = Sources.of(a)
        val sb = Sources.of(b)
        return if (a is LocalLoc && b is LocalLoc) {
            sa.openRead(a.path).use { ia -> sb.openRead(b.path).use { ib -> ContentCompare.sameStreams(ia, ib) } }
        } else {
            sa.openRandom(a.path).use { ra -> sb.openRandom(b.path).use { rb -> ContentCompare.sameEnds(ra, rb) } }
        }
    }

    /**
     * Starts a copy or move in FileOpService and returns its id. [resolutions] maps a source's
     * encoded Loc to what to do with its clash; [defaultResolution] covers the rest.
     */
    fun copyOrMove(
        context: Context,
        sources: List<Loc>,
        destDir: Loc,
        move: Boolean,
        resolutions: Map<String, Resolution> = emptyMap(),
        defaultResolution: Resolution = Resolution.KEEP_BOTH,
    ): Long {
        val app = context.applicationContext
        val id = ids.incrementAndGet()
        val dest = placeName(app, destDir, forTitle = true)
        val single = sources.singleOrNull()?.name
        val job = OpJob(
            id = id, sources = sources, destDir = destDir, move = move,
            resolutions = resolutions, defaultResolution = defaultResolution,
            title = OpTitles.of(move, sources.size, single, dest),
            doneTitle = OpTitles.of(move, sources.size, single, dest, finished = true),
        )
        jobs[id] = job
        queue += id
        publish(OpProgress(id, job.title, 0, 0, 0))
        FileOpService.start(app)
        return id
    }

    // ---- internal plumbing for FileOpService and the card ----

    internal fun isCancelled(id: Long): Boolean = id in cancelled

    internal fun forget(id: Long) {
        jobs.remove(id)
        cancelled -= id
    }

    internal fun publish(p: OpProgress) = _running.update { list ->
        val i = list.indexOfFirst { it.id == p.id }
        if (i >= 0) list.toMutableList().also { it[i] = p } else (list + p).takeLast(MAX_KEPT)
    }

    /** Shows a finished operation for a moment ("Done"), then lets it go. Errors stay until dismissed. */
    internal fun finish(p: OpProgress) {
        publish(p)
        if (p.error == null) {
            scope.launch {
                delay(DONE_SHOWN_MS)
                _running.update { list -> list.filterNot { it.id == p.id && it.finished && it.error == null } }
            }
        }
    }

    /**
     * A place's name as people say it: "Phone", "SD card", "Home NAS" for the top of a drive or
     * share, else the folder's own name. [forTitle] gives "phone" for the phone's top level
     * ("Copying Wedding 2024.mp4 to phone").
     */
    fun placeName(context: Context, loc: Loc, forTitle: Boolean = false): String = when (loc) {
        is LocalLoc -> {
            // A copy the app made in its cache (vault item, archive entry, network file): name where it came from.
            com.iwankurnia.files.core.data.TempCopies.kindOf(context, loc)?.let { return it.label }
            val volume = runCatching { Volumes.list(context) }.getOrDefault(emptyList()).firstOrNull { it.path == loc.path.trimEnd('/') }
            when {
                volume == null -> loc.name
                forTitle && volume.kind == VolumeKind.INTERNAL -> "phone"
                else -> volume.label
            }
        }
        is NetLoc -> {
            val place = NetworkCatalog.places.value.firstOrNull { it.id == loc.locationId }
            val p = loc.path.trimEnd('/')
            if (p.isEmpty() || (place != null && p == place.rootPath.trimEnd('/'))) place?.name ?: "Network" else loc.name
        }
    }
}

/**
 * Removes a folder that holds nothing but plain empty folders, without ever deleting anything
 * else: no recursive delete, only one empty folder at a time, deepest first. Hidden entries and
 * links count as something, as in Clean up's "Empty folders".
 */
internal object EmptyTrees {
    /** True when [dir] is gone afterwards (or was already). False, and nothing else touched, when it holds anything. */
    fun remove(dir: File): Boolean {
        if (!dir.exists() && !isLink(dir)) return true
        if (!isEmptyTree(dir)) return false
        return removeDeepestFirst(dir)
    }

    /** Nothing inside but plain folders that are empty trees themselves. */
    fun isEmptyTree(dir: File): Boolean {
        if (!dir.isDirectory || isLink(dir)) return false
        val kids = dir.listFiles() ?: return false
        return kids.all { isPlainFolder(it) && isEmptyTree(it) }
    }

    /**
     * Removes the plain folders inside [dir], then [dir], deepest first, each with a plain
     * File.delete(), which refuses a folder that isn't empty: anything that arrived since the
     * check (a file, a hidden folder) stays, and so do the folders above it. True when [dir] is gone.
     */
    internal fun removeDeepestFirst(dir: File): Boolean {
        dir.listFiles()?.forEach { if (isPlainFolder(it)) removeDeepestFirst(it) }
        return dir.delete() || !dir.exists()
    }

    private fun isPlainFolder(f: File): Boolean = !f.name.startsWith(".") && !isLink(f) && f.isDirectory

    private fun isLink(f: File): Boolean = runCatching { Files.isSymbolicLink(f.toPath()) }.getOrDefault(true)
}
