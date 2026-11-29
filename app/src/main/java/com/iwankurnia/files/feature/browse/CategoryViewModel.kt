package com.iwankurnia.files.feature.browse

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.data.Volumes
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.formatWhen
import com.iwankurnia.files.feature.browse.data.Category
import com.iwankurnia.files.feature.browse.data.DocFilter
import com.iwankurnia.files.feature.browse.data.MediaQueries
import com.iwankurnia.files.feature.browse.data.countNoun
import com.iwankurnia.files.feature.browse.ops.FileOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Every file of one kind from every folder (Category.dc.html), newest first, grouped by age. */
class CategoryViewModel(app: Application, kind: String) : AndroidViewModel(app) {
    val category: Category? = Category.parse(kind)

    data class Row(val entry: FileEntry, val meta: String)
    data class Section(val group: AgeGroup, val rows: List<Row>)

    data class UiState(
        val title: String,
        val countLine: String = "",
        /** Null while loading. */
        val sections: List<Section>? = null,
        val filter: DocFilter = DocFilter.ALL,
        val builtInViewers: Boolean = true,
    )

    private data class Loaded(val files: List<FileEntry>, val roots: List<Root>, val at: Long)

    private val loaded = MutableStateFlow<Loaded?>(null)
    private val filter = MutableStateFlow(DocFilter.ALL)
    private val viewers = SettingsStore.flow(app).map { it.builtInViewers }

    val state: StateFlow<UiState> = combine(loaded, filter, viewers) { l, f, v -> build(l, f, v) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState(title = category?.title ?: "Files"))

    private var job: Job? = null
    private var lastLoad = 0L

    init {
        reload()
        viewModelScope.launch { FileOps.changes.drop(1).collect { reload() } }
    }

    /** Coming back to the screen: query again unless it was loaded a moment ago (first show). */
    fun onResume() {
        if (System.currentTimeMillis() - lastLoad > 1_000) reload()
    }

    fun setFilter(f: DocFilter) {
        filter.value = f
    }

    fun reload() {
        lastLoad = System.currentTimeMillis()
        val cat = category ?: run { loaded.value = Loaded(emptyList(), emptyList(), System.currentTimeMillis()); return }
        job?.cancel()
        job = viewModelScope.launch {
            val context = getApplication<Application>()
            val roots = withContext(Dispatchers.IO) {
                runCatching { Volumes.list(context) }.getOrDefault(emptyList()).map { Root(it.path, it.label) }
            }
            val files = MediaQueries.category(context, cat)
            loaded.value = Loaded(files, roots, System.currentTimeMillis())
        }
    }

    private fun build(l: Loaded?, f: DocFilter, viewers: Boolean): UiState {
        val title = category?.title ?: "Files"
        if (l == null) return UiState(title, filter = f, builtInViewers = viewers)
        val cat = category ?: return UiState(title, sections = emptyList(), builtInViewers = viewers)
        val shown = if (cat == Category.DOCUMENTS) l.files.filter { f.matches(it.name) } else l.files
        val bytes = shown.sumOf { it.size }
        val countLine = when {
            cat == Category.RECENT -> "${countNoun(shown.size, "file", "files")} · newest first, from every folder"
            cat == Category.DOCUMENTS && f != DocFilter.ALL -> "${countNoun(shown.size, f.one, f.many)} · ${formatBytes(bytes)}"
            else -> "${countNoun(shown.size, cat.one, cat.many)} · ${formatBytes(bytes)} · from every folder"
        }
        val sections = shown
            .map { e -> Row(e, rowMeta(e, l.roots, l.at)) }
            .groupBy { ageGroup(it.entry.modified, l.at) }
            .toSortedMap()
            .map { (g, rows) -> Section(g, rows) }
        return UiState(title, countLine, sections, f, viewers)
    }

    /** "Documents › Work · 8.4 MB · 6 Nov". */
    private fun rowMeta(e: FileEntry, roots: List<Root>, now: Long): String {
        val folder = folderInside(e.loc.path.substringBeforeLast('/'), roots)
        return listOf(folder, formatBytes(e.size), formatWhen(e.modified, now)).filter { it.isNotEmpty() }.joinToString(" · ")
    }
}
