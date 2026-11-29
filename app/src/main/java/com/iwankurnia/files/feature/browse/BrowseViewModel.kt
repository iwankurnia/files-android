package com.iwankurnia.files.feature.browse

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.iwankurnia.files.core.data.AppSettings
import com.iwankurnia.files.core.data.NetworkCatalog
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.data.Sources
import com.iwankurnia.files.core.data.Volume
import com.iwankurnia.files.core.data.VolumeKind
import com.iwankurnia.files.core.data.Volumes
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.NetLoc
import com.iwankurnia.files.core.model.decodeLoc
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.itemsLabel
import com.iwankurnia.files.feature.browse.ops.FileOps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One folder listing (phone, SD card, USB drive or a network place). Sort choice lives as long as the screen. */
class BrowseViewModel(app: Application, locArg: String?) : AndroidViewModel(app) {
    val loc: Loc = locArg?.let { runCatching { decodeLoc(it) }.getOrNull() } ?: LocalLoc(Volumes.internalRoot())

    data class UiState(
        val title: String,
        val subtitle: String = "",
        val crumbs: List<Crumb> = emptyList(),
        /** Null while the first listing loads. */
        val items: List<FileEntry>? = null,
        val error: String? = null,
        val errorDetail: String? = null,
        val sort: SortKey = SortKey.NAME,
        val ascending: Boolean = true,
        val grid: Boolean = false,
        val builtInViewers: Boolean = true,
        val now: Long = System.currentTimeMillis(),
    )

    private data class Header(val title: String, val crumbs: List<Crumb>, val volume: Volume?, val placeName: String?, val placeDetail: String?, val isRoot: Boolean)
    private data class Listing(val items: List<FileEntry>?, val error: String?, val detail: String?, val at: Long)

    private val header = MutableStateFlow(initialHeader())
    private val listing = MutableStateFlow(Listing(null, null, null, System.currentTimeMillis()))
    private val sort = MutableStateFlow(SortKey.NAME to SortKey.NAME.defaultAscending)
    private val settings = SettingsStore.flow(app)

    val state: StateFlow<UiState> = combine(header, listing, sort, settings) { h, l, s, st -> build(h, l, s, st) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState(title = initialHeader().title))

    private var job: Job? = null
    private var lastLoad = 0L

    init {
        reload()
        viewModelScope.launch { FileOps.changes.drop(1).collect { reload() } }
    }

    /** Coming back to the screen: list again unless it was listed a moment ago (first show). */
    fun onResume() {
        if (System.currentTimeMillis() - lastLoad > 1_000) reload()
    }

    fun setSort(key: SortKey) {
        sort.value = if (sort.value.first == key) sort.value else key to key.defaultAscending
    }

    fun flipOrder() {
        sort.value = sort.value.first to !sort.value.second
    }

    fun setGrid(grid: Boolean) {
        viewModelScope.launch { SettingsStore.update(getApplication()) { it.copy(browseView = if (grid) "grid" else "list") } }
    }

    /** Lists the folder again (on resume, after a change, "Try again"). Keeps the old rows on screen meanwhile. */
    fun reload() {
        lastLoad = System.currentTimeMillis()
        job?.cancel()
        job = viewModelScope.launch {
            val h = withContext(Dispatchers.IO) { loadHeader() }
            header.value = h
            try {
                // FileSource calls may block (network), so they always run on IO.
                val items = withContext(Dispatchers.IO) { Sources.of(loc).list(loc.path) }
                listing.value = Listing(items, null, null, System.currentTimeMillis())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                listing.value = Listing(null, friendlyError(h), e.message, System.currentTimeMillis())
            }
        }
    }

    private fun friendlyError(h: Header): String = when (loc) {
        is NetLoc -> "Can't reach ${h.placeName ?: "this location"}. Check it's switched on and on the same Wi-Fi, then try again."
        is LocalLoc -> "Can't open ${h.title}. It may have been moved or deleted, or the drive was removed."
    }

    private fun build(h: Header, l: Listing, s: Pair<SortKey, Boolean>, st: AppSettings): UiState {
        val visible = l.items?.let { all -> if (st.showHidden) all else all.filter { !it.hidden } }
        val sorted = visible?.let { sortEntries(it, s.first, s.second, st.foldersFirst) }
        return UiState(
            title = h.title,
            subtitle = subtitle(h, visible),
            crumbs = h.crumbs,
            items = sorted,
            error = l.error,
            errorDetail = l.detail,
            sort = s.first,
            ascending = s.second,
            grid = st.browseView == "grid",
            builtInViewers = st.builtInViewers,
            now = l.at,
        )
    }

    private fun subtitle(h: Header, items: List<FileEntry>?): String {
        val count = items?.let { itemsLabel(it.size) }
        return when (loc) {
            is LocalLoc -> when {
                h.isRoot && h.volume != null -> {
                    val v = h.volume
                    val name = if (v.kind == VolumeKind.INTERNAL) "Internal storage" else v.description.ifBlank { v.label }
                    "$name · ${formatBytes(v.freeBytes)} free"
                }
                items != null -> folderSummary(items)
                else -> ""
            }
            is NetLoc -> {
                val protocol = h.placeDetail?.substringBefore(" · ")?.trim()
                val base = if (h.isRoot) h.placeDetail else listOfNotNull(h.placeName, protocol).joinToString(" · ").ifEmpty { null }
                listOfNotNull(base, count).joinToString(" · ")
            }
        }
    }

    private fun initialHeader(): Header = when (val l = loc) {
        is LocalLoc -> Header(l.name, emptyList(), null, null, null, false).let {
            if (l.path.trimEnd('/') == Volumes.internalRoot().trimEnd('/')) it.copy(title = "Phone", isRoot = true) else it
        }
        is NetLoc -> {
            val place = NetworkCatalog.places.value.firstOrNull { it.id == l.locationId }
            val root = isNetRoot(l, place?.rootPath)
            Header(if (root) place?.name ?: "Network" else l.name, emptyList(), null, place?.name, place?.detail, root)
        }
    }

    private fun isNetRoot(l: NetLoc, rootPath: String?): Boolean {
        val p = l.path.trimEnd('/')
        return p.isEmpty() || p == (rootPath ?: "/").trimEnd('/')
    }

    /** Title, crumbs and the volume or place; touches StorageManager, so IO only. */
    private fun loadHeader(): Header = when (val l = loc) {
        is LocalLoc -> {
            val volumes = runCatching { Volumes.list(getApplication()) }.getOrDefault(emptyList())
            val volume = volumes.filter { l.path == it.path || l.path.startsWith(it.path + "/") }.maxByOrNull { it.path.length }
            val isRoot = volume != null && l.path.trimEnd('/') == volume.path.trimEnd('/')
            val crumbs = if (volume != null) crumbsFor(l.path, volume.path, volume.label) { LocalLoc(it) }
            else listOf(Crumb(l.name, l))
            Header(if (isRoot) volume.label else l.name, crumbs, volume, null, null, isRoot)
        }
        is NetLoc -> {
            val place = NetworkCatalog.places.value.firstOrNull { it.id == l.locationId }
            val rootPath = place?.rootPath ?: "/"
            val isRoot = isNetRoot(l, rootPath)
            val crumbs = crumbsFor(l.path.ifEmpty { "/" }, rootPath, place?.name ?: "Network") { NetLoc(l.locationId, it.ifEmpty { "/" }) }
            Header(if (isRoot) place?.name ?: "Network" else l.name, crumbs, null, place?.name, place?.detail, isRoot)
        }
    }
}
