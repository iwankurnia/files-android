package com.iwankurnia.files.feature.archive

import android.app.Application
import android.media.MediaScannerConnection
import android.os.Environment
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.feature.browse.ops.FileOps
import com.iwankurnia.files.feature.browse.ops.NameRules
import com.iwankurnia.files.feature.viewer.NetCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Listings and passwords kept while the app runs, so going into folders doesn't re-read the archive. */
internal object ArchiveSessions {
    private val indexes = object : LinkedHashMap<String, ArchiveIndex>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ArchiveIndex>?) = size > 4
    }
    private val passwords = ConcurrentHashMap<String, String>()

    fun key(file: File): String = file.absolutePath + ":" + file.length() + ":" + file.lastModified()

    @Synchronized fun index(key: String): ArchiveIndex? = indexes[key]

    @Synchronized fun putIndex(key: String, index: ArchiveIndex) {
        indexes[key] = index
    }

    fun password(key: String): String? = passwords[key]

    fun setPassword(key: String, password: String?) {
        if (password == null) passwords.remove(key) else passwords[key] = password
    }
}

internal sealed interface ArchivePhase {
    data object Loading : ArchivePhase
    data object Fetching : ArchivePhase
    data object Ready : ArchivePhase

    /** The listing itself needs a password (7z and rar with hidden names). */
    data object Locked : ArchivePhase
    data class Failed(val title: String, val text: String, val openElsewhere: Boolean = false) : ArchivePhase
}

/** Why the password dialog is up. */
internal data class PasswordAsk(val text: String, val error: String? = null)

internal sealed interface ArchiveEvent {
    data class Open(val entry: FileEntry) : ArchiveEvent
    data class Extracted(val dest: File, val refused: Int) : ArchiveEvent
    data class Message(val text: String) : ArchiveEvent
}

internal enum class Dest { NEXT_TO, DOWNLOAD }

/** One folder level of one archive (ArchiveRoute). */
internal class ArchiveVm(app: Application, val loc: Loc?, val inner: String) : AndroidViewModel(app) {
    var phase by mutableStateOf<ArchivePhase>(ArchivePhase.Loading)
        private set
    var index by mutableStateOf<ArchiveIndex?>(null)
        private set
    var nodes by mutableStateOf<List<ArchiveNode>>(emptyList())
        private set
    var selected by mutableStateOf<Set<String>>(emptySet())
        private set
    var ask by mutableStateOf<PasswordAsk?>(null)
        private set
    var opening by mutableStateOf<String?>(null)
        private set
    var dest by mutableStateOf(Dest.NEXT_TO)
        private set
    var packedBytes by mutableStateOf(0L)
        private set

    /** "Download" for the folder next to the archive, "Download" for the Download folder. */
    var nextToName by mutableStateOf("")
        private set
    var downloadName by mutableStateOf("Download")
        private set

    val fetch = MutableStateFlow(0L to 0L)
    val progress = MutableStateFlow<ExtractProgress?>(null)
    val events = Channel<ArchiveEvent>(Channel.BUFFERED)

    val name: String = loc?.name.orEmpty()
    val baseName: String = NameRules.splitExtension(name).first.ifBlank { name }

    /** Local archives outside the app's own storage can unpack next to themselves. */
    val canNextTo: Boolean = loc is LocalLoc && !inAppStorage(loc.path)

    private var file: File? = null
    private var format: ArchiveFormat? = ArchiveFormat.of(name)
    private var key = ""
    private var pending: (() -> Unit)? = null
    private val stop = AtomicBoolean(false)
    private var job: Job? = null

    init {
        if (!canNextTo) dest = Dest.DOWNLOAD
        load()
    }

    private val password: String? get() = ArchiveSessions.password(key)

    private fun inAppStorage(path: String): Boolean {
        val app = getApplication<Application>()
        return listOfNotNull(app.cacheDir, app.filesDir, app.externalCacheDir, app.dataDir)
            .any { path.startsWith(it.absolutePath + "/") }
    }

    private fun load() {
        val l = loc
        val fmt = format
        if (l == null) {
            phase = ArchivePhase.Failed("Can't open this", "This archive can't be opened.")
            return
        }
        if (fmt == null) {
            phase = ArchivePhase.Failed("Can't open this archive", "Files opens zip, 7z, rar, tar, gz and xz.", openElsewhere = true)
            return
        }
        viewModelScope.launch {
            val app = getApplication<Application>()
            if (l !is LocalLoc) phase = ArchivePhase.Fetching
            val f = try {
                NetCache.fileFor(app, l) { d, t -> fetch.value = d to t }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                phase = ArchivePhase.Failed("Couldn't copy it", e.message ?: "Couldn't copy the archive to the phone.")
                return@launch
            }
            if (!f.isFile) {
                phase = ArchivePhase.Failed("It's gone", "${l.name} is no longer there.")
                return@launch
            }
            file = f
            key = ArchiveSessions.key(f)
            packedBytes = f.length()
            withContext(Dispatchers.IO) {
                val downloads = downloadsDir()
                downloadName = FileOps.placeName(app, LocalLoc(downloads.absolutePath))
                f.parentFile?.let { nextToName = FileOps.placeName(app, LocalLoc(it.absolutePath)) }
            }
            list()
        }
    }

    private suspend fun list() {
        val f = file ?: return
        val fmt = format ?: return
        ArchiveSessions.index(key)?.let {
            show(it)
            return
        }
        phase = ArchivePhase.Loading
        try {
            val idx = withContext(Dispatchers.IO) { ArchiveReaders.index(f, fmt, password) }
            ArchiveSessions.putIndex(key, idx)
            show(idx)
        } catch (e: PasswordNeededException) {
            phase = ArchivePhase.Locked
            askFor("Type its password to look inside.") { viewModelScope.launch { list() } }
        } catch (e: WrongPasswordException) {
            ArchiveSessions.setPassword(key, null)
            phase = ArchivePhase.Locked
            askFor("Type its password to look inside.", WRONG) { viewModelScope.launch { list() } }
        } catch (e: Rar5Exception) {
            phase = ArchivePhase.Failed("RAR5 isn't supported", e.message.orEmpty(), openElsewhere = true)
        } catch (e: BadArchiveException) {
            phase = ArchivePhase.Failed("Can't open this archive", e.message.orEmpty(), openElsewhere = true)
        } catch (e: OutOfMemoryError) {
            phase = ArchivePhase.Failed("Too big to look inside", "This archive needs more memory than the phone can give it.", openElsewhere = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            phase = ArchivePhase.Failed("Can't open this archive", "It may be damaged or not fully downloaded.", openElsewhere = true)
        }
    }

    private fun show(idx: ArchiveIndex) {
        index = idx
        nodes = idx.level(inner)
        phase = if (inner.isEmpty() || idx.isFolder(inner)) ArchivePhase.Ready
        else ArchivePhase.Failed("Folder not found", "That folder isn't in this archive.")
    }

    private fun askFor(text: String, error: String? = null, then: () -> Unit) {
        pending = then
        ask = PasswordAsk(text, error)
    }

    fun reopenAsk() {
        if (phase == ArchivePhase.Locked) askFor("Type its password to look inside.") { viewModelScope.launch { list() } }
    }

    fun submitPassword(value: String) {
        ArchiveSessions.setPassword(key, value)
        ask = null
        val p = pending
        pending = null
        p?.invoke()
    }

    fun dismissAsk() {
        ask = null
        pending = null
    }

    fun toggle(path: String) {
        selected = if (path in selected) selected - path else selected + path
    }

    fun chooseDest(d: Dest) {
        dest = if (d == Dest.NEXT_TO && !canNextTo) Dest.DOWNLOAD else d
    }

    /** Files under this level, for "Extract all N items". */
    fun filesHere(): Int = index?.let { if (inner.isEmpty()) it.fileCount else it.filesUnder(inner).size } ?: 0

    fun destParent(): File = if (dest == Dest.NEXT_TO && canNextTo) File((loc as LocalLoc).path).parentFile ?: downloadsDir() else downloadsDir()

    fun destParentName(): String = if (dest == Dest.NEXT_TO && canNextTo) nextToName else downloadName

    private fun downloadsDir(): File = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    private fun plan(idx: ArchiveIndex): ExtractPlan = when {
        selected.isNotEmpty() -> ExtractPlan.of(idx, selected, inner)
        inner.isEmpty() -> ExtractPlan.of(idx, null, "")
        else -> ExtractPlan.of(idx, idx.level(inner).map { it.path }, inner)
    }

    fun extract() {
        val idx = index ?: return
        val f = file ?: return
        val fmt = format ?: return
        if (job?.isActive == true) return
        val plan = plan(idx)
        if (plan.totalFiles == 0 && plan.folders.isEmpty()) {
            events.trySend(ArchiveEvent.Message("There's nothing to unpack here."))
            return
        }
        if (plan.anyEncrypted && password == null) {
            askFor("Type its password to unpack ${if (plan.totalFiles == 1) "this file" else "these files"}.") { extract() }
            return
        }
        stop.set(false)
        val wholeArchive = selected.isEmpty() && inner.isEmpty()
        job = viewModelScope.launch {
            progress.value = ExtractProgress(0, plan.totalBytes, 0, plan.totalFiles)
            try {
                val root = withContext(Dispatchers.IO) {
                    val parent = destParent()
                    var r = File(parent, baseName)
                    if (r.exists() && !r.isDirectory) r = File(parent, NameRules.keepBothName(baseName, isDir = true) { File(parent, it).exists() })
                    r
                }
                val result = withContext(Dispatchers.IO) {
                    ArchiveReaders.open(f, fmt, password).use { reader ->
                        Extractor(root, onProgress = { progress.value = it }, stopped = { stop.get() || !isActive }).run(reader, plan)
                    }
                }
                scan(result.written.map { it.absolutePath } + root.absolutePath)
                FileOps.notifyChanged()
                events.send(ArchiveEvent.Extracted(root, result.refused + if (wholeArchive) idx.unsafeCount else 0))
            } catch (e: WrongPasswordException) {
                ArchiveSessions.setPassword(key, null)
                askFor("Type its password to unpack it.", WRONG) { extract() }
            } catch (e: PasswordNeededException) {
                askFor("Type its password to unpack it.") { extract() }
            } catch (e: OpStoppedException) {
                events.send(ArchiveEvent.Message("Stopped. Nothing was left behind."))
            } catch (e: CancellationException) {
                throw e
            } catch (e: SinkWriteException) {
                events.send(ArchiveEvent.Message("Couldn't write the files: ${e.message ?: "the phone may be full"}. Nothing was left behind."))
            } catch (e: Exception) {
                events.send(ArchiveEvent.Message(e.message ?: "Couldn't unpack it."))
            } finally {
                progress.value = null
            }
        }
    }

    fun cancelExtract() {
        stop.set(true)
    }

    /** Unpacks one file to the cache and opens it in its viewer (nested archives too). */
    fun open(node: ArchiveNode) {
        val item = node.item ?: return
        val f = file ?: return
        val fmt = format ?: return
        if (opening != null) return
        if (item.encrypted && password == null) {
            askFor("Type its password to open ${node.name}.") { open(node) }
            return
        }
        opening = node.path
        viewModelScope.launch {
            try {
                val target = withContext(Dispatchers.IO) {
                    val app = getApplication<Application>()
                    NetCache.cleanOld(app)
                    val dir = File(app.cacheDir, "archive-open/" + NetCache.hash(key))
                    val t = File(dir, node.path)
                    if (!t.canonicalPath.startsWith(dir.canonicalPath + File.separator)) throw IOException("${node.name} can't be opened.")
                    dir.mkdirs()
                    dir.setLastModified(System.currentTimeMillis())
                    if (!t.isFile) {
                        t.parentFile?.mkdirs()
                        val part = File(t.parentFile, ".part-" + t.name)
                        try {
                            ArchiveReaders.open(f, fmt, password).use { r -> r.extract({ it.id == item.id }) { FileOutputStream(part) } }
                            if (!part.renameTo(t)) throw IOException("Couldn't open ${node.name}.")
                        } finally {
                            part.delete()
                        }
                    }
                    t
                }
                events.send(ArchiveEvent.Open(FileEntry(LocalLoc(target.absolutePath), target.name, false, target.length(), item.modified)))
            } catch (e: WrongPasswordException) {
                ArchiveSessions.setPassword(key, null)
                askFor("Type its password to open ${node.name}.", WRONG) { open(node) }
            } catch (e: PasswordNeededException) {
                askFor("Type its password to open ${node.name}.") { open(node) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                events.send(ArchiveEvent.Message(e.message ?: "Couldn't open ${node.name}."))
            } finally {
                opening = null
            }
        }
    }

    private fun scan(paths: List<String>) {
        if (paths.isEmpty()) return
        runCatching { MediaScannerConnection.scanFile(getApplication(), paths.toTypedArray(), null, null) }
    }

    companion object {
        const val WRONG = "That password didn't work."
    }
}
