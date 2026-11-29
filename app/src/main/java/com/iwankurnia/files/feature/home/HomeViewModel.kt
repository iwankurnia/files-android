package com.iwankurnia.files.feature.home

import android.app.Application
import android.os.Environment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.iwankurnia.files.core.data.Volume
import com.iwankurnia.files.core.data.Volumes
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.feature.browse.Root
import com.iwankurnia.files.feature.browse.data.Category
import com.iwankurnia.files.feature.browse.data.MediaQueries
import com.iwankurnia.files.feature.browse.ops.FileOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Home's data: volumes, recent files, category counts, the storage split. All loaded off the main thread. */
class HomeViewModel(app: Application) : AndroidViewModel(app) {
    data class UiState(
        val volumes: List<Volume> = emptyList(),
        val volumesLoaded: Boolean = false,
        /** Null until loaded. */
        val recent: List<FileEntry>? = null,
        /** Null until loaded (the tiles show no number yet). */
        val counts: Map<Category, Int>? = null,
        val downloads: Int? = null,
        val trash: Int? = null,
        /** Bytes of images, videos, APKs and audio on internal storage; null until loaded. */
        val internalBytes: Map<FileKind, Long>? = null,
        val now: Long = System.currentTimeMillis(),
    ) {
        val internal: Volume? get() = volumes.firstOrNull { it.kind == com.iwankurnia.files.core.data.VolumeKind.INTERNAL }
        val roots: List<Root> get() = volumes.map { Root(it.path, it.label) }
    }

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> get() = _state

    private var job: Job? = null
    private var lastLoad = 0L

    val downloadsPath: String = File(Volumes.internalRoot(), Environment.DIRECTORY_DOWNLOADS).absolutePath

    init {
        refresh(force = true)
        viewModelScope.launch { FileOps.changes.drop(1).collect { refresh(force = true) } }
    }

    /** Reloads everything; on resume it is skipped when the last load was a moment ago. */
    fun refresh(force: Boolean = false) {
        val t = System.currentTimeMillis()
        if (!force && t - lastLoad < 2_000) return
        lastLoad = t
        job?.cancel()
        val context = getApplication<Application>()
        job = viewModelScope.launch {
            _state.update { it.copy(now = t) }
            launch {
                val volumes = withContext(Dispatchers.IO) { runCatching { Volumes.list(context) }.getOrDefault(emptyList()) }
                _state.update { it.copy(volumes = volumes, volumesLoaded = true) }
            }
            launch {
                val recent = MediaQueries.recent(context, 20)
                _state.update { it.copy(recent = recent) }
            }
            launch {
                val stats = MediaQueries.homeStats(context, Volumes.internalRoot())
                _state.update { it.copy(counts = stats.counts, internalBytes = stats.internalBytes) }
            }
            launch {
                val trash = MediaQueries.trashCount(context)
                _state.update { it.copy(trash = trash) }
            }
            launch {
                val n = withContext(Dispatchers.IO) { File(downloadsPath).list()?.count { !it.startsWith(".") } ?: 0 }
                _state.update { it.copy(downloads = n) }
            }
        }
    }
}
