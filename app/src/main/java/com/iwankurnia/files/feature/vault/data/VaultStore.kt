package com.iwankurnia.files.feature.vault.data

import android.util.Log
import com.iwankurnia.files.core.model.FileKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import javax.crypto.AEADBadTagException

/**
 * A vault operation that failed in a way the caller can act on. [code] is one of the CODE_*
 * constants (they are also the provider's error codes).
 */
class VaultException(val code: String, message: String, val existingId: String? = null) : IOException(message) {
    companion object {
        const val CODE_NO_SPACE = "no_space"
        const val CODE_MISMATCH = "mismatch"
        const val CODE_KEY_CONFLICT = "key_conflict"
    }
}

/**
 * The shared vault's files and index. Files owns it; Gallery reaches it through VaultProvider.
 *
 * On disk (app-private): `<dir>/<id>.bin` per file (see [VaultCrypto]) and `<dir>/index.bin`, the
 * index JSON ([VaultIndexCodec]) encrypted the same way. Every call blocks: run it on
 * Dispatchers.IO (screens) or a binder thread (the provider). Lock state lives in VaultSession;
 * the store itself does not check it.
 *
 * Atomic adds: content is written to `<id>.bin.tmp`, read back and checked, renamed to `<id>.bin`,
 * and only then recorded in the index. A failure removes what was written; an interrupted add
 * (process killed) leaves a .tmp or an unlisted .bin, both removed by [ensureLoaded] at start.
 */
class VaultStore(
    val dir: File,
    private val crypto: VaultCrypto,
    private val platform: Platform,
) {
    /** What the store needs from Android; JVM tests pass a fake. */
    interface Platform {
        fun mimeOf(name: String): String
        fun probe(file: File, kind: FileKind): MediaInfo = MediaInfo()
        /** Tells MediaStore about added or removed files (MediaScannerConnection.scanFile). */
        fun scan(paths: List<String>)

        /**
         * Scans a file taken out of the vault, then puts [dateTaken] back on its MediaStore row: the
         * scanner re-derives DATE_TAKEN from the file's mtime when EXIF has no date or no zone, which
         * would move an old photo to "today" (seen in Gallery 1.0 testing).
         */
        fun scanRestored(path: String, dateTaken: Long) = scan(listOf(path))
        fun downloadsDir(): File
        fun primaryRoot(): File
        fun now(): Long = System.currentTimeMillis()
        fun freeBytes(dir: File): Long = dir.usableSpace
        /** Where taking a file out may write: shared storage only, never app-private folders. */
        fun isSharedStorage(canonicalPath: String): Boolean = VaultPaths.isSharedStorage(canonicalPath)
        /** "DCIM/Camera/" for a file on a storage volume, "" otherwise. */
        fun relativeFolderOf(absoluteFile: String): String = VaultPaths.relativeFolderOf(absoluteFile)
    }

    data class MediaInfo(
        val width: Int = 0,
        val height: Int = 0,
        val dateTaken: Long = 0L,
        val durationMs: Long = 0L,
        val orientation: Int = 0,
    )

    /** What a caller knows about content that arrives as a stream (Gallery's "add"). */
    data class Incoming(
        val name: String,
        val mime: String = "",
        val modified: Long = 0L,
        val dateTaken: Long = 0L,
        val width: Int = 0,
        val height: Int = 0,
        val isVideo: Boolean = false,
        val durationMs: Long = 0L,
        val orientation: Int = 0,
        val originalPath: String = "",
        val relativePath: String = "",
        val addedBy: String = VaultEntry.ADDED_BY_GALLERY,
        /** The client's own key for the item ("gallery:<uuid>"); a retry with it finds the earlier copy. */
        val clientKey: String = "",
        /** Plaintext size the client expects, when it knows it; checked after writing. */
        val expectedSize: Long? = null,
        /** SHA-256 (hex) the client expects, when it knows it; checked after writing. */
        val expectedSha256: String? = null,
    )

    /** An add's proof: [entry] with the plaintext size and SHA-256 read back from the encrypted copy. */
    data class AddResult(val entry: VaultEntry, val existing: Boolean)

    enum class State { LOADING, READY, UNAVAILABLE }

    data class ImportResult(val added: Int, val skipped: Int)

    private class Written(val size: Long, val sha256: String)

    private val indexFile = File(dir, INDEX)
    private val lock = Any()

    /** Ids being taken out right now (Files and Gallery can ask for the same one at once). */
    private val takingOut: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private var loadedOnce = false

    /** Tests: runs between writing an encrypted copy and reading it back (to damage it). */
    internal var afterWriteForTest: ((File) -> Unit)? = null

    private val _state = MutableStateFlow(State.LOADING)
    /** UNAVAILABLE: the index is on disk but could not be read just now; nothing can change until [retryLoad]. */
    val state: StateFlow<State> = _state.asStateFlow()

    private val _entries = MutableStateFlow<List<VaultEntry>>(emptyList())
    /** Newest first. Metadata only; content stays encrypted until something opens it. */
    val entries: StateFlow<List<VaultEntry>> = _entries.asStateFlow()

    fun entry(id: String): VaultEntry? {
        ensureLoaded()
        return _entries.value.firstOrNull { it.id == id }
    }

    /** Forgets unwrapped data keys (the vault locked). */
    fun forgetKeys() = crypto.clearKeyCache()

    // ---- index ------------------------------------------------------------------------------

    /** Reads the index once and removes what interrupted adds left behind; cheap after the first call. */
    fun ensureLoaded() = synchronized(lock) {
        if (loadedOnce) return@synchronized
        loadedOnce = true
        dir.mkdirs()
        dir.listFiles { f -> f.name.endsWith(".tmp") }?.forEach { it.delete() }
        load()
    }

    /** "Try again" when the index could not be opened. */
    fun retryLoad() = synchronized(lock) {
        if (!loadedOnce) {
            loadedOnce = true
            dir.mkdirs()
        }
        if (_state.value != State.READY) load()
    }

    /**
     * Only an index that can never be read is set aside (renamed; the vault starts empty): a failed
     * tag (wrong key, damaged file) or a file that isn't an index. Any other error (the Keystore or
     * storage having a bad moment) leaves it untouched and marks the vault unavailable, so a hiccup
     * cannot make everything in it disappear. Same rule as Gallery.
     */
    private fun load() {
        if (!indexFile.exists()) {
            publish(emptyList())
            _state.value = State.READY
            deleteOrphans(emptyList())
            return
        }
        val bytes = try {
            indexFile.readBytes()
        } catch (e: Exception) {
            return markUnavailable(e)
        }
        val index = try {
            VaultIndexCodec.decode(crypto.decryptBytes(bytes).decodeToString())
        } catch (e: AEADBadTagException) {
            return setIndexAside(e)
        } catch (e: IOException) {
            // Decrypted from memory, so an IOException is the file's own shape (header, truncation).
            return setIndexAside(e)
        } catch (e: IllegalArgumentException) {
            // Decrypted fine but not a valid index (SerializationException is one of these).
            return setIndexAside(e)
        } catch (e: Exception) {
            return markUnavailable(e)
        }
        publish(index.entries)
        _state.value = State.READY
        deleteOrphans(index.entries)
    }

    private fun markUnavailable(e: Exception) {
        Log.w(TAG, "Vault index could not be opened just now; leaving it as it is", e)
        _state.value = State.UNAVAILABLE
    }

    private fun setIndexAside(e: Exception) {
        Log.e(TAG, "Vault index unreadable; setting it aside", e)
        indexFile.renameTo(File(dir, "$BROKEN_PREFIX${platform.now()}"))
        publish(emptyList())
        _state.value = State.READY
    }

    /**
     * Removes encrypted files the index doesn't list (left by an add that stopped half-way).
     * Skipped while an index that was set aside is still here: its files may still be wanted.
     */
    private fun deleteOrphans(entries: List<VaultEntry>) {
        val names = dir.list() ?: return
        if (names.any { it.startsWith(BROKEN_PREFIX) }) return
        val listed = entries.mapTo(HashSet()) { "${it.id}.bin" }
        names.filter { it.endsWith(".bin") && it != INDEX && it !in listed }.forEach { File(dir, it).delete() }
        val ids = entries.mapTo(HashSet()) { it.id }
        names.filter { it.endsWith(THUMB) && it.removeSuffix(THUMB) !in ids }.forEach { File(dir, it).delete() }
    }

    private fun publish(list: List<VaultEntry>) {
        _entries.value = list.sortedByDescending { it.hiddenAt }
    }

    /** Caller holds [lock]. Writes the index durably (temp file, fsync, rename). */
    private fun save(list: List<VaultEntry>) {
        check(_state.value == State.READY) { "The vault can't be opened just now." }
        val tmp = File(dir, "$INDEX.tmp")
        val bytes = crypto.encryptBytes(VaultIndexCodec.encode(VaultIndex(entries = list)).encodeToByteArray())
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
        if (!tmp.renameTo(indexFile)) {
            tmp.delete()
            throw IOException("Couldn't save the vault's list of files.")
        }
        publish(list)
    }

    private fun requireReady() {
        ensureLoaded()
        if (_state.value != State.READY) throw IOException("The vault can't be opened just now. Try again in a moment.")
    }

    internal fun fileOf(id: String): File {
        require(VaultEntry.isSafeId(id)) { "Bad id" }
        return File(dir, "$id.bin")
    }

    /** Refuses before anything is written when [needed] bytes (plus a margin) won't fit. */
    private fun requireSpace(needed: Long, where: File = dir) {
        val free = platform.freeBytes(where)
        if (free > 0 && free < needed.coerceAtLeast(0) + SPACE_MARGIN) {
            throw VaultException(VaultException.CODE_NO_SPACE, "Not enough space on the phone.")
        }
    }

    // ---- add ----------------------------------------------------------------------------------

    /**
     * Moves a local file into the vault: encrypts it, reads the copy back (every segment) and
     * compares its SHA-256 with the original's, records it, then deletes the original and tells
     * MediaStore. If anything fails the original stays where it is and nothing is left behind.
     * [onBytes] gets the plaintext bytes read so far.
     */
    fun add(source: File, onBytes: (Long) -> Unit = {}): VaultEntry {
        requireReady()
        if (!source.isFile) throw IOException("${source.name} isn't a file Files can move.")
        if (!source.canRead()) throw IOException("Files can't read ${source.name}.")
        val sizeBefore = source.length()
        val modifiedBefore = source.lastModified()
        requireSpace(sizeBefore)
        val name = source.name
        val kind = FileKind.of(name)
        val info = runCatching { platform.probe(source, kind) }.getOrDefault(MediaInfo())
        val id = UUID.randomUUID().toString()
        val written = FileInputStream(source).use { input -> encryptVerified(id, CountingInputStream(input, onBytes)) }
        val now = platform.now()
        val entry = VaultEntry(
            id = id,
            displayName = name,
            mimeType = platform.mimeOf(name),
            dateTaken = info.dateTaken,
            dateAdded = now,
            sizeBytes = written.size,
            width = info.width,
            height = info.height,
            relativePath = platform.relativeFolderOf(source.absolutePath),
            isVideo = kind == FileKind.VIDEO,
            durationMs = info.durationMs,
            orientation = info.orientation,
            hiddenAt = now,
            originalPath = source.absolutePath,
            modified = modifiedBefore,
            kind = kind.name,
            addedBy = VaultEntry.ADDED_BY_FILES,
            sha256 = written.sha256,
        )
        try {
            if (source.length() != sizeBefore || source.lastModified() != modifiedBefore || written.size != sizeBefore) {
                throw IOException("$name changed while it was being encrypted. Try again.")
            }
            synchronized(lock) {
                if (_state.value != State.READY) throw IOException("The vault can't be opened just now. Try again in a moment.")
                save(_entries.value + entry)
            }
        } catch (e: Exception) {
            fileOf(id).delete()
            throw e
        }
        added(entry)
        if (!source.delete()) {
            // Keep the vault and the folder consistent: the file stays out, the copy goes.
            runCatching { synchronized(lock) { save(_entries.value.filterNot { it.id == id }) } }
                .onFailure { Log.e(TAG, "Couldn't undo the add of $id", it) }
            fileOf(id).delete()
            throw IOException("Android didn't let Files remove the original of $name, so it stays where it is.")
        }
        runCatching { platform.scan(listOf(source.absolutePath)) }
        return entry
    }

    /**
     * Adds content that arrives as a stream (Gallery through the provider), in constant memory.
     * The result's size and SHA-256 are of the plaintext read back from what was written. With a
     * [Incoming.clientKey] that is already in the vault with the same size and SHA-256, the earlier
     * item is returned instead of a second copy ([AddResult.existing] = true). [onBytes] gets the
     * plaintext bytes read so far.
     */
    fun addStream(input: InputStream, meta: Incoming, onBytes: (Long) -> Unit = {}): AddResult {
        requireReady()
        val key = meta.clientKey.trim()
        val expectedSha = meta.expectedSha256?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        // A retry that says what it is sending: answer from the index without reading anything.
        if (key.isNotEmpty() && meta.expectedSize != null && expectedSha != null) {
            _entries.value.firstOrNull { it.clientKey == key }?.let { e ->
                if (e.sizeBytes == meta.expectedSize && e.sha256 == expectedSha) return AddResult(e, existing = true)
                throw VaultException(VaultException.CODE_KEY_CONFLICT, "The vault already has a different file under this key.", e.id)
            }
        }
        requireSpace(meta.expectedSize ?: 0L)
        val id = UUID.randomUUID().toString()
        val name = VaultPaths.safeName(meta.name, id)
        val kind = FileKind.of(name)
        val written = encryptVerified(id, CountingInputStream(input, onBytes))
        try {
            if ((meta.expectedSize != null && written.size != meta.expectedSize) || (expectedSha != null && written.sha256 != expectedSha)) {
                throw VaultException(
                    VaultException.CODE_MISMATCH,
                    "The file that arrived isn't the one that was sent (size or SHA-256 differ). Nothing was kept.",
                )
            }
            val now = platform.now()
            val entry = VaultEntry(
                id = id,
                displayName = name,
                mimeType = meta.mime.ifBlank { platform.mimeOf(name) },
                dateTaken = meta.dateTaken,
                dateAdded = now,
                sizeBytes = written.size,
                width = meta.width,
                height = meta.height,
                relativePath = meta.relativePath.ifBlank { platform.relativeFolderOf(meta.originalPath) },
                isVideo = meta.isVideo || kind == FileKind.VIDEO,
                durationMs = meta.durationMs,
                orientation = meta.orientation,
                hiddenAt = now,
                originalPath = meta.originalPath,
                modified = meta.modified.takeIf { it > 0 } ?: meta.dateTaken,
                kind = kind.name,
                addedBy = meta.addedBy,
                sha256 = written.sha256,
                clientKey = key,
            )
            synchronized(lock) {
                if (_state.value != State.READY) throw IOException("The vault can't be opened just now. Try again in a moment.")
                // Checked again under the lock: two adds with one key must not both land.
                val earlier = if (key.isEmpty()) null else _entries.value.firstOrNull { it.clientKey == key }
                if (earlier != null) {
                    fileOf(id).delete()
                    if (earlier.sizeBytes == written.size && earlier.sha256 == written.sha256) return AddResult(earlier, existing = true)
                    throw VaultException(VaultException.CODE_KEY_CONFLICT, "The vault already has a different file under this key.", earlier.id)
                }
                save(_entries.value + entry)
            }
            added(entry)
            return AddResult(entry, existing = false)
        } catch (e: Exception) {
            fileOf(id).delete()
            throw e
        }
    }

    /**
     * Encrypts [input] to `<id>.bin.tmp`, syncs it, then reads it back: the length must match and
     * decrypting every segment must give the SHA-256 of the content that was read. Only then is it
     * renamed to `<id>.bin`. Returns the read-back size and SHA-256. On failure nothing is left.
     */
    private fun encryptVerified(id: String, input: InputStream): Written {
        val tmp = File(dir, "$id.bin.tmp")
        try {
            val sourceDigest = MessageDigest.getInstance("SHA-256")
            val plainBytes = FileOutputStream(tmp).use { fos ->
                val buffered = BufferedOutputStream(fos, IO_BUFFER)
                val n = crypto.encrypt(DigestInputStream(input, sourceDigest), buffered)
                buffered.flush()
                fos.fd.sync()
                n
            }
            afterWriteForTest?.invoke(tmp)
            val header = tmp.inputStream().use { VaultCrypto.readHeader(it) }
            if (tmp.length() != VaultCrypto.expectedFileLength(plainBytes, header)) throw IOException("The encrypted copy has the wrong size.")
            val checkDigest = MessageDigest.getInstance("SHA-256")
            var checked = 0L
            tmp.inputStream().buffered(IO_BUFFER).use { raw ->
                crypto.decrypt(raw).use { plain ->
                    val buf = ByteArray(IO_BUFFER)
                    while (true) {
                        val n = plain.read(buf)
                        if (n < 0) break
                        checkDigest.update(buf, 0, n)
                        checked += n
                    }
                }
            }
            val readBack = checkDigest.digest()
            if (checked != plainBytes || !MessageDigest.isEqual(sourceDigest.digest(), readBack)) {
                throw IOException("The encrypted copy didn't check out.")
            }
            if (!tmp.renameTo(fileOf(id))) throw IOException("Couldn't store the encrypted copy.")
            return Written(checked, readBack.toHex())
        } catch (e: Exception) {
            tmp.delete()
            fileOf(id).delete()
            if (e !is VaultException && e.isNoSpace()) throw VaultException(VaultException.CODE_NO_SPACE, "Not enough space on the phone.")
            throw e
        }
    }

    private fun Throwable.isNoSpace(): Boolean {
        var t: Throwable? = this
        while (t != null) {
            val m = t.message.orEmpty()
            if (m.contains("ENOSPC") || m.contains("No space left", ignoreCase = true)) return true
            t = t.cause
        }
        return false
    }

    // ---- read ---------------------------------------------------------------------------------

    /** The plaintext as a stream. Caller closes it. */
    fun openPlaintext(id: String): InputStream {
        val e = entry(id) ?: throw IOException("That file isn't in the vault any more.")
        return crypto.decrypt(FileInputStream(fileOf(e.id)).buffered(IO_BUFFER))
    }

    /** Random access to the plaintext (viewers, video, the provider). Caller closes it. */
    fun openRandom(id: String): VaultRandomReader {
        val e = entry(id) ?: throw IOException("That file isn't in the vault any more.")
        return crypto.openRandom(fileOf(e.id))
    }

    /** Decrypts an entry to [dest] (a private cache file for the built-in viewers). */
    fun decryptTo(id: String, dest: File, onBytes: (Long) -> Unit = {}) {
        dest.parentFile?.mkdirs()
        try {
            FileOutputStream(dest).use { out -> copy(openPlaintext(id), out, onBytes) }
        } catch (e: Exception) {
            dest.delete()
            throw e
        }
    }

    // ---- take out / remove --------------------------------------------------------------------

    /** The folder [entry] goes back to: its original folder if it is still there, else Download. */
    fun takeOutFolder(entry: VaultEntry): File {
        val fromPath = entry.originalPath.takeIf { it.isNotBlank() }?.let { File(it).parentFile }
        val fromRelative = entry.relativePath.takeIf { it.isNotBlank() }?.let { File(platform.primaryRoot(), it.trim('/')) }
        for (candidate in listOfNotNull(fromPath, fromRelative)) {
            if (!candidate.isDirectory) continue
            val canonical = runCatching { candidate.canonicalPath }.getOrNull() ?: continue
            if (platform.isSharedStorage(canonical)) return candidate
        }
        return platform.downloadsDir()
    }

    /**
     * Decrypts an entry back to its folder (or Download if that is gone), keeping its name (or
     * "name (1).ext" on a clash) and modified time, tells MediaStore, then removes it from the
     * vault. Returns the restored file.
     */
    fun takeOut(id: String, onBytes: (Long) -> Unit = {}): File {
        requireReady()
        val known = entry(id) ?: throw IOException("That file isn't in the vault any more.")
        if (!takingOut.add(id)) throw IOException("${known.displayName} is already being taken out.")
        try {
            // Another take-out may have finished just before this one started.
            val e = entry(id) ?: throw IOException("That file isn't in the vault any more.")
            return takeOutNow(e, onBytes)
        } finally {
            takingOut.remove(id)
        }
    }

    private fun takeOutNow(e: VaultEntry, onBytes: (Long) -> Unit): File {
        val folder = takeOutFolder(e)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Couldn't open ${folder.name} to put ${e.displayName} back.")
        requireSpace(e.sizeBytes, where = folder)
        val name = VaultPaths.safeName(e.displayName, e.id)
        // A temp name of its own per run, so two take-outs can never write into one file.
        val tmp = File(folder, ".${e.id}.${UUID.randomUUID().toString().take(8)}.vault-restore.tmp")
        var target: File? = null
        try {
            FileOutputStream(tmp).use { out ->
                val buffered = BufferedOutputStream(out, IO_BUFFER)
                val n = copy(openPlaintext(e.id), buffered, onBytes)
                buffered.flush()
                out.fd.sync()
                if (n != e.sizeBytes) throw IOException("${e.displayName} didn't decrypt in full.")
            }
            // Files.move fails instead of replacing when the name was taken in the meantime.
            for (attempt in 0 until 5) {
                val t = File(folder, VaultPaths.freeName(name) { File(folder, it).exists() })
                try {
                    java.nio.file.Files.move(tmp.toPath(), t.toPath())
                    target = t
                    break
                } catch (_: java.nio.file.FileAlreadyExistsException) {
                    continue
                }
            }
            val restored = target ?: throw IOException("Couldn't find a free name for ${e.displayName}.")
            // The original's time (or when it was taken) before MediaStore sees it, so it isn't filed under today.
            val mtime = e.modified.takeIf { it > 0 } ?: e.dateTaken
            if (mtime > 0) restored.setLastModified(mtime)
            synchronized(lock) { save(_entries.value.filterNot { it.id == e.id }) }
        } catch (ex: Exception) {
            tmp.delete()
            target?.delete()
            throw ex
        }
        fileOf(e.id).delete()
        thumbFileOf(e.id).delete()
        val restored: File = target
        runCatching { platform.scanRestored(restored.absolutePath, e.dateTaken) }
        return restored
    }

    /** Deletes an entry and its encrypted file for good. False if it wasn't there. */
    fun remove(id: String): Boolean {
        requireReady()
        val e = entry(id) ?: return false
        synchronized(lock) { save(_entries.value.filterNot { it.id == e.id }) }
        fileOf(e.id).delete()
        thumbFileOf(e.id).delete()
        return true
    }

    // ---- thumbnails ---------------------------------------------------------------------------

    /**
     * Called after an item lands in the vault (from Files or from Gallery through the provider), so
     * the app can make its thumbnail in the background. Never called for an `existing` answer.
     */
    @Volatile var onAdded: ((VaultEntry) -> Unit)? = null

    private fun added(e: VaultEntry) {
        runCatching { onAdded?.invoke(e) }.onFailure { Log.w(TAG, "onAdded failed for ${e.id}", it) }
    }

    /** `<dir>/<id>.thumb`: the item's thumbnail (a JPEG), sealed like every other vault file. */
    internal fun thumbFileOf(id: String): File {
        require(VaultEntry.isSafeId(id)) { "Bad id" }
        return File(dir, "$id$THUMB")
    }

    /**
     * The stored thumbnail of [id], decrypted in memory; null when there is none yet (or the item is
     * gone). A thumbnail that fails its check (damaged) is deleted so it gets made again.
     */
    fun readThumb(id: String): ByteArray? {
        entry(id) ?: return null
        val f = thumbFileOf(id)
        if (!f.exists()) return null
        return try {
            crypto.decryptBytes(f.readBytes())
        } catch (e: AEADBadTagException) {
            f.delete()
            null
        } catch (e: IOException) {
            // Decrypted from memory, so this is the file's own shape (cut short, not a vault file).
            f.delete()
            null
        }
    }

    /**
     * Stores [jpeg] as the thumbnail of [id], encrypted, durably (temp file, fsync, rename). False
     * when the item isn't (or is no longer) in the vault; nothing is left behind then.
     */
    fun writeThumb(id: String, jpeg: ByteArray): Boolean {
        require(jpeg.isNotEmpty() && jpeg.size <= MAX_THUMB_BYTES) { "Bad thumbnail size ${jpeg.size}" }
        entry(id) ?: return false
        val target = thumbFileOf(id)
        val tmp = File(dir, "$id$THUMB.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(crypto.encryptBytes(jpeg))
                out.flush()
                out.fd.sync()
            }
            if (!tmp.renameTo(target)) throw IOException("Couldn't store the thumbnail of $id.")
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
        // Removed or taken out while the thumbnail was being made: don't leave it behind.
        if (entry(id) == null) {
            target.delete()
            return false
        }
        return true
    }

    // ---- locked backup ------------------------------------------------------------------------

    /** Writes every entry into one password-sealed ".vault" file. Returns the number of files. */
    fun exportBackup(
        out: OutputStream,
        password: CharArray,
        iterations: Int = VaultBackup.DEFAULT_ITERATIONS,
        onProgress: (done: Long, total: Long) -> Unit = { _, _ -> },
    ): Int {
        requireReady()
        val list = _entries.value
        val total = list.sumOf { it.sizeBytes }
        VaultBackup.write(
            out = out,
            password = password,
            entries = list,
            open = { openPlaintext(it.id) },
            iterations = iterations,
            createdAt = platform.now(),
            onProgress = { onProgress(it, total) },
        )
        return list.size
    }

    /**
     * Restores a locked backup. Files already in the vault (same id) are skipped. All or nothing:
     * if the backup turns out damaged half-way, nothing from it is kept.
     */
    fun importBackup(input: InputStream, password: CharArray, onProgress: (Long) -> Unit = {}): ImportResult {
        requireReady()
        val existing = _entries.value.mapTo(HashSet()) { it.id }
        val staged = ArrayList<VaultEntry>()
        var skipped = 0
        var done = 0L
        try {
            VaultBackup.read(input, password) { e, content ->
                if (e.id in existing || staged.any { it.id == e.id }) {
                    skipped++
                    return@read
                }
                requireSpace(e.sizeBytes)
                val id = if (VaultEntry.isSafeId(e.id)) e.id else UUID.randomUUID().toString()
                val base = done
                val w = encryptVerified(id, CountingInputStream(content) { onProgress(base + it) })
                done += w.size
                if (w.size != e.sizeBytes) throw IOException("This backup is damaged.")
                staged += e.copy(
                    id = id,
                    displayName = VaultPaths.safeName(e.displayName, id),
                    kind = e.kind.ifBlank { FileKind.of(e.displayName).name },
                    sha256 = w.sha256,
                )
            }
            if (staged.isNotEmpty()) synchronized(lock) {
                if (_state.value != State.READY) throw IOException("The vault can't be opened just now.")
                save(_entries.value + staged)
            }
        } catch (ex: Exception) {
            staged.forEach { fileOf(it.id).delete() }
            throw ex
        }
        return ImportResult(added = staged.size, skipped = skipped)
    }

    private fun copy(input: InputStream, out: OutputStream, onBytes: (Long) -> Unit): Long = input.use { src ->
        val buf = ByteArray(IO_BUFFER)
        var total = 0L
        while (true) {
            val n = src.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
            onBytes(total)
        }
        total
    }

    /** Reports bytes read, at most every 256 KiB. */
    private class CountingInputStream(input: InputStream, private val onBytes: (Long) -> Unit) : FilterInputStream(input) {
        private var count = 0L
        private var reported = 0L

        override fun read(): Int = super.read().also { if (it >= 0) bump(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) bump(it.toLong()) }

        private fun bump(n: Long) {
            count += n
            if (count - reported >= 256L * 1024) {
                reported = count
                onBytes(count)
            }
        }
    }

    companion object {
        private const val TAG = "FilesVault"
        const val INDEX = "index.bin"
        const val THUMB = ".thumb"

        /** A stored thumbnail is a 512 px JPEG, far below this; anything bigger is a bug. */
        const val MAX_THUMB_BYTES = 2 * 1024 * 1024
        private const val BROKEN_PREFIX = "index.bin.broken-"
        private const val IO_BUFFER = 256 * 1024
        /** Kept free beyond the file itself, so the phone never fills to the last byte. */
        const val SPACE_MARGIN = 32L * 1024 * 1024
    }
}

private fun ByteArray.toHex(): String {
    val hex = "0123456789abcdef"
    val out = StringBuilder(size * 2)
    for (b in this) {
        val v = b.toInt() and 0xff
        out.append(hex[v ushr 4]).append(hex[v and 0x0f])
    }
    return out.toString()
}
