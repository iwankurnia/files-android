package com.iwankurnia.files.feature.browse.search

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.iwankurnia.files.core.data.AppSettings
import com.iwankurnia.files.core.data.NetworkCatalog
import com.iwankurnia.files.core.data.NetworkPlace
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.data.Sources
import com.iwankurnia.files.core.data.Volume
import com.iwankurnia.files.core.data.VolumeKind
import com.iwankurnia.files.core.data.Volumes
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.NetLoc
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.formatWhen
import com.iwankurnia.files.core.ui.itemsLabel
import com.iwankurnia.files.feature.browse.Root
import com.iwankurnia.files.feature.browse.data.MediaQueries
import com.iwankurnia.files.feature.browse.folderTrail
import com.iwankurnia.files.feature.browse.ops.FileOps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Search (Search.dc.html). Each change cancels the running search; typing waits ~250 ms first.
 * Names come from MediaStore (fast, every volume); "inside files" reads candidate files one by one;
 * a network place is walked only when picked under Where, with depth and time limits.
 */
class SearchViewModel(app: Application) : AndroidViewModel(app) {
    enum class Panel(val title: String) { TYPE("Type"), MODIFIED("Modified"), SIZE("Size"), WHERE("Where") }

    data class Result(val entry: FileEntry, val meta: String, val snippet: Snippet?)

    /** Kept in Compose state so the text field never lags behind typing. */
    var query by mutableStateOf("")
        private set
    var filters by mutableStateOf(SearchFilters())
        private set
    var open by mutableStateOf<Panel?>(null)
        private set
    var inside by mutableStateOf(true)
        private set
    var results by mutableStateOf<List<Result>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set

    /** A line under the count when a network walk stopped early or failed. */
    var note by mutableStateOf<String?>(null)
        private set
    var volumes by mutableStateOf<List<Volume>>(emptyList())
        private set

    val places: StateFlow<List<NetworkPlace>> = NetworkCatalog.placesFlow
    val settings: StateFlow<AppSettings> = SettingsStore.flow(app).stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    private var job: Job? = null
    private var generation = 0

    init {
        viewModelScope.launch {
            volumes = withContext(Dispatchers.IO) { runCatching { Volumes.list(getApplication()) }.getOrDefault(emptyList()) }
        }
        // Trashed, renamed or moved files: search again so the list doesn't show what is gone.
        // A short wait lets Android's index catch up with the change.
        viewModelScope.launch { FileOps.changes.drop(1).collect { schedule(CHANGE_DELAY_MS) } }
    }

    fun onQuery(q: String) {
        query = q
        schedule(250)
    }

    fun toggle(panel: Panel) {
        open = if (open == panel) null else panel
    }

    fun applyFilters(f: SearchFilters) {
        if (f == filters) return
        filters = f
        schedule(0)
    }

    fun setInsideFiles(on: Boolean) {
        inside = on
        schedule(0)
    }

    /** The Where choices: every mounted kind of volume, then each saved network place. */
    fun whereOptions(places: List<NetworkPlace>): List<Where> {
        val kinds = volumes.map { it.kind }.distinct().ifEmpty { listOf(VolumeKind.INTERNAL) }
        return listOf(Where.Everywhere) +
            kinds.map { Where.OnVolume(it, labelOf(it)) } +
            places.map { Where.OnPlace(it.id, it.name) }
    }

    val mountedKinds: List<VolumeKind> get() = volumes.map { it.kind }.distinct().ifEmpty { listOf(VolumeKind.INTERNAL) }

    private fun labelOf(kind: VolumeKind) = when (kind) {
        VolumeKind.INTERNAL -> "Phone"
        VolumeKind.SD -> "SD card"
        VolumeKind.USB -> "USB drive"
    }

    private fun schedule(delayMs: Long) {
        job?.cancel()
        val gen = ++generation
        val q = query
        val f = filters
        val inFiles = inside
        if (q.isBlank() && f.isDefault) {
            results = emptyList()
            searching = false
            note = null
            return
        }
        job = viewModelScope.launch {
            if (delayMs > 0) delay(delayMs)
            // The previous results stay until the first new batch lands, so typing doesn't flicker.
            searching = true
            note = null
            try {
                search(q, f, inFiles).flowOn(Dispatchers.IO).conflate().collect { p ->
                    if (gen == generation) {
                        results = p.results
                        note = p.note
                    }
                }
            } finally {
                if (gen == generation) searching = false
            }
        }
    }

    private class Progress(val results: List<Result>, val note: String? = null)

    private fun search(q: String, f: SearchFilters, inFiles: Boolean): Flow<Progress> = flow {
        val context = getApplication<Application>()
        val now = System.currentTimeMillis()
        val showHidden = settings.value.showHidden
        val out = ArrayList<Result>()
        when (val w = f.where) {
            is Where.OnPlace -> walkPlace(w, q, f, now, showHidden, out)
            else -> {
                val vols = volumes
                val roots = vols.map { Root(it.path, it.label) }
                val paths = if (w is Where.OnVolume) vols.filter { it.kind == w.kind }.map { it.path } else emptyList()
                if (w is Where.OnVolume && paths.isEmpty()) {
                    emit(Progress(emptyList(), "That drive isn't connected any more."))
                    return@flow
                }
                MediaQueries.searchNames(context, q, f, paths, showHidden, now).mapTo(out) { Result(it, meta(it, roots, now), null) }
                emit(Progress(out.toList()))
                if (inFiles && q.isNotBlank()) {
                    val seen = out.mapTo(HashSet()) { it.entry.loc.path }
                    val candidates = MediaQueries.contentCandidates(context, f, paths, showHidden, now)
                    val job = currentCoroutineContext()[Job]
                    var found = 0
                    var lastEmit = System.currentTimeMillis()
                    for (c in candidates) {
                        currentCoroutineContext().ensureActive()
                        if (c.loc.path in seen) continue
                        val snippet = ContentText.find(File(c.loc.path), q) { job?.isActive != false } ?: continue
                        out += Result(c, meta(c, roots, now), snippet)
                        if (++found >= MAX_CONTENT_RESULTS) break
                        if (System.currentTimeMillis() - lastEmit > 300) {
                            emit(Progress(out.toList()))
                            lastEmit = System.currentTimeMillis()
                        }
                    }
                    emit(Progress(out.toList()))
                }
            }
        }
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<Progress>.walkPlace(
        w: Where.OnPlace,
        q: String,
        f: SearchFilters,
        now: Long,
        showHidden: Boolean,
        out: MutableList<Result>,
    ) {
        val place = places.value.firstOrNull { it.id == w.id }
        val rootPath = place?.rootPath ?: "/"
        val roots = listOf(Root(rootPath, place?.name ?: w.label))
        val source = try {
            Sources.of(NetLoc(w.id, rootPath))
        } catch (e: Exception) {
            emit(Progress(emptyList(), "Can't reach ${w.label}. Check it's switched on and on the same Wi-Fi."))
            return
        }
        val deadline = System.currentTimeMillis() + WALK_MILLIS
        val queue = ArrayDeque(listOf(rootPath to 0))
        var listed = 0
        var failed = 0
        var lastEmit = System.currentTimeMillis()
        var stopped: String? = null
        while (queue.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            if (System.currentTimeMillis() > deadline || listed >= MAX_FOLDERS) {
                stopped = "Stopped looking after ${WALK_MILLIS / 1000} seconds. Pick a folder on ${w.label} and search from there for more."
                break
            }
            val (path, depth) = queue.removeFirst()
            val children = try {
                source.list(path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed++
                if (listed == 0) {
                    emit(Progress(emptyList(), "Can't reach ${w.label}. Check it's switched on and on the same Wi-Fi."))
                    return
                }
                continue
            }
            listed++
            for (ch in children) {
                if (!showHidden && ch.hidden) continue
                val nameOk = q.isBlank() || ch.name.contains(q.trim(), ignoreCase = true)
                if (nameOk && f.matches(ch, now)) out += Result(ch, meta(ch, roots, now), null)
                if (ch.isDir && depth < MAX_DEPTH) queue.addLast(ch.loc.path to depth + 1)
            }
            if (out.size >= MAX_NAME_RESULTS) break
            if (System.currentTimeMillis() - lastEmit > 300) {
                emit(Progress(out.toList()))
                lastEmit = System.currentTimeMillis()
            }
        }
        emit(Progress(out.toList(), stopped ?: if (failed > 0) "Some folders on ${w.label} couldn't be opened." else null))
    }

    /** "Phone › Download · 220 KB · 20 Nov". */
    private fun meta(e: FileEntry, roots: List<Root>, now: Long): String {
        val trail = folderTrail(e.loc.path.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }, roots)
        val size = if (e.isDir) e.childCount?.let(::itemsLabel) ?: "Folder" else formatBytes(e.size)
        return listOf(trail, size, formatWhen(e.modified, now)).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    private companion object {
        const val MAX_CONTENT_RESULTS = 100
        const val MAX_NAME_RESULTS = 300
        const val MAX_DEPTH = 8
        const val MAX_FOLDERS = 2_000
        const val WALK_MILLIS = 30_000L
        const val CHANGE_DELAY_MS = 400L
    }
}
