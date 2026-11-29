package com.iwankurnia.files.feature.browse

import android.app.Application
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.iwankurnia.files.core.data.NetworkCatalog
import com.iwankurnia.files.core.data.Sources
import com.iwankurnia.files.core.data.Volumes
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.NetLoc
import com.iwankurnia.files.core.model.decodeLoc
import com.iwankurnia.files.feature.browse.data.MediaQueries
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** Details of one file or folder (Details.dc.html). Slow parts (folder size, PDF pages, SHA-256) load on IO. */
class DetailsViewModel(app: Application, locArg: String) : AndroidViewModel(app) {
    var loc: Loc? by mutableStateOf(runCatching { decodeLoc(locArg) }.getOrNull())
        private set
    var entry by mutableStateOf<FileEntry?>(null)
        private set
    var loading by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** "Phone › Download" or "Home NAS › Media". */
    var where by mutableStateOf("")
        private set
    var pages by mutableStateOf<Int?>(null)
        private set
    var added by mutableStateOf<Long?>(null)
        private set

    /** Folder totals: bytes and number of files and folders inside, once worked out. */
    var folderBytes by mutableStateOf<Long?>(null)
        private set
    var folderItems by mutableStateOf<Int?>(null)
        private set

    var hash by mutableStateOf<String?>(null)
        private set

    /** 0..1 while hashing, null otherwise. */
    var hashProgress by mutableStateOf<Float?>(null)
        private set
    var hashError by mutableStateOf<String?>(null)
        private set

    val isNetwork: Boolean get() = loc is NetLoc
    val placeName: String? get() = (loc as? NetLoc)?.let { NetworkCatalog.name(it.locationId) }

    private var loadJob: Job? = null
    private var hashJob: Job? = null

    init {
        load()
    }

    fun renamed(newLoc: Loc) {
        loc = newLoc
        hash = null
        load()
    }

    fun load() {
        val l = loc ?: run {
            loading = false
            error = "This file can't be found."
            return
        }
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            loading = true
            error = null
            val e = try {
                withContext(Dispatchers.IO) { Sources.of(l).stat(l.path) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null.also { error = if (l is NetLoc) "Can't reach ${placeName ?: "this location"}. Check it's switched on and on the same Wi-Fi." else "Can't read this file." }
            }
            entry = e
            loading = false
            if (e == null) {
                if (error == null) error = "This file isn't there any more. It may have been moved or deleted."
                return@launch
            }
            where = withContext(Dispatchers.IO) { whereOf(l) }
            launch { added = if (l is LocalLoc && !e.isDir) MediaQueries.dateAdded(getApplication(), l.path) else null }
            if (l is LocalLoc && e.kind == FileKind.PDF) launch { pages = withContext(Dispatchers.IO) { pdfPages(File(l.path)) } }
            if (e.isDir) launch { folderTotals(l) }
        }
    }

    private fun whereOf(l: Loc): String {
        val parent = l.parent()?.path ?: return ""
        return when (l) {
            is LocalLoc -> {
                val roots = runCatching { Volumes.list(getApplication()) }.getOrDefault(emptyList()).map { Root(it.path, it.label) }
                folderTrail(parent, roots, tail = 3)
            }
            is NetLoc -> {
                val place = NetworkCatalog.places.value.firstOrNull { it.id == l.locationId }
                folderTrail(parent, listOf(Root(place?.rootPath ?: "/", place?.name ?: "Network")), tail = 3)
            }
        }
    }

    private fun pdfPages(file: File): Int? = runCatching {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            val r = PdfRenderer(pfd)
            try { r.pageCount } finally { r.close() }
        }
    }.getOrNull()

    /** Recursive size and item count. Local folders walk the disk; network folders list level by level. */
    private suspend fun folderTotals(l: Loc) {
        folderBytes = null
        folderItems = null
        val totals: Pair<Long, Int>? = withContext(Dispatchers.IO) {
            var bytes = 0L
            var items = 0
            when (l) {
                is LocalLoc -> {
                    for (f in File(l.path).walkTopDown()) {
                        if (f.path == l.path) continue
                        if ((items and 255) == 0) currentCoroutineContext().ensureActive()
                        items++
                        if (f.isFile) bytes += f.length()
                    }
                }
                is NetLoc -> {
                    val source = runCatching { Sources.of(l) }.getOrNull() ?: return@withContext null
                    val queue = ArrayDeque(listOf(l.path))
                    while (queue.isNotEmpty() && items < 50_000) {
                        currentCoroutineContext().ensureActive()
                        val children = try {
                            source.list(queue.removeFirst())
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            continue
                        }
                        for (c in children) {
                            items++
                            if (c.isDir) queue.addLast(c.loc.path) else bytes += c.size
                        }
                    }
                }
            }
            bytes to items
        }
        if (totals != null) {
            folderBytes = totals.first
            folderItems = totals.second
        }
    }

    /** SHA-256 of the file, read once from its source; progress for big files. */
    fun computeHash() {
        val l = loc ?: return
        val e = entry ?: return
        if (e.isDir || hashProgress != null) return
        hashJob?.cancel()
        hashJob = viewModelScope.launch {
            hashError = null
            hashProgress = 0f
            try {
                val hex = withContext(Dispatchers.IO) {
                    val md = MessageDigest.getInstance("SHA-256")
                    val total = e.size.coerceAtLeast(1)
                    var done = 0L
                    var lastReport = 0L
                    Sources.of(l).openRead(l.path).use { input ->
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            md.update(buf, 0, n)
                            done += n
                            val t = System.currentTimeMillis()
                            if (t - lastReport > 100) {
                                lastReport = t
                                val p = (done.toFloat() / total).coerceIn(0f, 1f)
                                withContext(Dispatchers.Main) { hashProgress = p }
                            }
                        }
                    }
                    md.digest().joinToString("") { "%02x".format(it) }
                }
                hash = hex
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                hashError = "Couldn't read the whole file, so there's no checksum. Try again."
            } finally {
                hashProgress = null
            }
        }
    }
}
