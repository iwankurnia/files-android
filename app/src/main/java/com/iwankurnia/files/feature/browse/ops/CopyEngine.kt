package com.iwankurnia.files.feature.browse.ops

import com.iwankurnia.files.core.data.FileSource
import com.iwankurnia.files.core.data.RandomReader
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.NetLoc
import com.iwankurnia.files.core.model.encode
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Thrown when the person cancels an operation; the engine has already removed the partial file. */
class OpCancelledException : Exception("Cancelled.")

/**
 * Copies and moves between any two sources (phone ↔ phone, phone ↔ network, network ↔ network).
 * Plain Kotlin on top of [FileSource], so the JVM tests run it on temp folders; FileOpService
 * wraps it with the notification, Trash and the media scanner.
 *
 * - Totals the bytes first, then streams each file with a [bufferSize] buffer.
 * - A move inside one source tries [FileSource.moveWithin] (a rename); otherwise, and across
 *   sources, it copies, checks the size and only then deletes the original.
 * - A clash at the top level follows its [Resolution]. REPLACE hands the old item to
 *   [replaceExisting] (Trash or delete); two folders merge, file by file. A folder and a file with
 *   the same name never replace each other: the newcomer is kept as "name (1)" instead.
 * - Copying into the folder an item already lives in keeps both ("a (1).txt").
 * - One failing item doesn't stop the others; its problem is collected in [problems].
 */
class CopyEngine(
    private val sourceOf: (Loc) -> FileSource,
    /** Removes an item that is being replaced (to Trash when it can). Throw to keep it, and the newcomer is skipped. */
    private val replaceExisting: suspend (FileEntry) -> Unit,
    private val isCancelled: () -> Boolean = { false },
    /** Bytes done so far and the total; called often, so the caller throttles what it shows. */
    private val onProgress: (done: Long, total: Long) -> Unit = { _, _ -> },
    private val bufferSize: Int = 256 * 1024,
) {
    /** Top-level items created at the destination (folders that were merged into count too). */
    val created = mutableListOf<Loc>()

    /** Top-level originals that a move took away. */
    val removed = mutableListOf<Loc>()

    /** Plain-language problems with single items; the rest still went ahead. */
    val problems = mutableListOf<String>()

    /** Top-level items that were skipped (by choice or because they were already there). */
    var skipped = 0
        private set

    /** Top-level items that went in (copied, moved or merged). */
    var finishedItems = 0
        private set

    var totalBytes = 0L
        private set
    var doneBytes = 0L
        private set

    private var move = false
    private val dirSizes = HashMap<String, Long>()

    suspend fun run(
        sources: List<Loc>,
        destDir: Loc,
        move: Boolean,
        resolutions: Map<String, Resolution> = emptyMap(),
        defaultResolution: Resolution = Resolution.KEEP_BOTH,
    ) {
        this.move = move
        val verb = if (move) "move" else "copy"
        val destSource = sourceOf(destDir)
        val destEntry = destSource.stat(destDir.path)
        if (destEntry == null || !destEntry.isDir) throw IOException("${destDir.name} is no longer there. Pick another folder.")

        // What is there to do, and how big is it?
        val tops = mutableListOf<FileEntry>()
        for (src in sources) {
            checkCancel()
            val entry = sourceOf(src).stat(src.path)
            if (entry == null) {
                problems += "${src.name} is no longer there."
                continue
            }
            if (entry.isDir && isInsideOrSame(destDir, src)) throw IOException("Can't $verb ${src.name} into itself. Pick another folder.")
            tops += entry.copy(loc = src)
        }
        totalBytes = tops.sumOf { sizeOf(it) }
        report()

        for (top in tops) {
            checkCancel()
            try {
                place(top, destDir, destSource, resolutions[top.loc.encode()] ?: defaultResolution)
            } catch (e: OpCancelledException) {
                throw e
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                problems += "Couldn't $verb ${top.name}: ${friendlyReason(e)}"
            }
        }
    }

    /** One top-level item: sort out a clash, then copy or move it. */
    private suspend fun place(top: FileEntry, destDir: Loc, destSource: FileSource, resolution: Resolution) {
        val target = destDir.child(top.name)
        val existing = destSource.stat(target.path)
        when {
            existing == null -> transferTop(top, target, merge = false)
            samePlace(existing.loc, top.loc) || samePlace(target, top.loc) -> {
                if (move) {
                    // Already where it should go.
                    skip(top)
                } else {
                    transferTop(top, destDir.child(uniqueName(destDir, top)), merge = false)
                }
            }
            resolution == Resolution.SKIP -> skip(top)
            resolution == Resolution.KEEP_BOTH -> transferTop(top, destDir.child(uniqueName(destDir, top)), merge = false)
            top.isDir && existing.isDir -> transferTop(top, target, merge = true)
            top.isDir != existing.isDir -> transferTop(top, destDir.child(uniqueName(destDir, top)), merge = false)
            else -> {
                try {
                    replaceExisting(existing)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    problems += "Kept the old ${existing.name}: ${friendlyReason(e)}"
                    skip(top)
                    return
                }
                transferTop(top, target, merge = false)
            }
        }
    }

    private suspend fun transferTop(top: FileEntry, target: Loc, merge: Boolean) {
        // Listed before the work so a half-finished item still gets scanned (a missing path just drops out).
        created += target
        val tookOriginal = transfer(top, target, merge)
        if (move && tookOriginal) removed += top.loc
        finishedItems++
    }

    private suspend fun skip(top: FileEntry) {
        skipped++
        addDone(sizeOf(top))
    }

    /**
     * Copies or moves [src] to [target]. Returns true when the original is gone afterwards (moves),
     * false when something stayed behind (a merge that kept an old file, say).
     */
    private suspend fun transfer(src: FileEntry, target: Loc, merge: Boolean): Boolean {
        checkCancel()
        val srcSource = sourceOf(src.loc)
        val dstSource = sourceOf(target)
        if (move && !merge && sameSource(src.loc, target) && dstSource.stat(target.path) == null) {
            if (srcSource.moveWithin(src.loc.path, target.path)) {
                addDone(sizeOf(src))
                return true
            }
        }
        if (!src.isDir) {
            copyFile(src, srcSource, target, dstSource)
            if (move) srcSource.delete(src.loc.path)
            return true
        }

        if (dstSource.stat(target.path) == null) dstSource.mkdirs(target.path)
        var allGone = true
        for (child in srcSource.list(src.loc.path)) {
            checkCancel()
            val childTarget = target.child(child.name)
            if (merge) {
                val ex = dstSource.stat(childTarget.path)
                if (ex != null) {
                    when {
                        child.isDir && ex.isDir -> allGone = transfer(child, childTarget, merge = true) && allGone
                        child.isDir != ex.isDir -> allGone = transfer(child, target.child(uniqueName(target, child)), merge = false) && allGone
                        else -> {
                            val replaced = try {
                                replaceExisting(ex)
                                true
                            } catch (e: Exception) {
                                if (e is kotlinx.coroutines.CancellationException) throw e
                                problems += "Kept the old ${ex.name}: ${friendlyReason(e)}"
                                false
                            }
                            if (replaced) {
                                allGone = transfer(child, childTarget, merge = false) && allGone
                            } else {
                                addDone(sizeOf(child))
                                allGone = false
                            }
                        }
                    }
                    continue
                }
            }
            allGone = transfer(child, childTarget, merge = false) && allGone
        }
        if (move) {
            if (allGone && srcSource.list(src.loc.path).isEmpty()) {
                srcSource.delete(src.loc.path)
            } else {
                allGone = false
                problems += "Some files stayed in ${src.name}."
            }
        }
        return allGone
    }

    private suspend fun copyFile(src: FileEntry, srcSource: FileSource, target: Loc, dstSource: FileSource) {
        var ok = false
        var copied = 0L
        try {
            srcSource.openRead(src.loc.path).use { input ->
                dstSource.openWrite(target.path).use { out ->
                    val buf = ByteArray(bufferSize)
                    while (true) {
                        checkCancel()
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        out.write(buf, 0, n)
                        copied += n
                        addDone(n.toLong())
                    }
                }
            }
            val written = dstSource.stat(target.path)?.size ?: -1
            val original = srcSource.stat(src.loc.path)?.size ?: src.size
            if (written != copied || written != original) {
                throw IOException("the copy came out a different size, so it was removed")
            }
            if (target is LocalLoc && src.modified > 0) runCatching { File(target.path).setLastModified(src.modified) }
            ok = true
        } finally {
            if (!ok) runCatching { dstSource.delete(target.path) }
        }
    }

    /** A name that is free in [dir] for [entry]: "a (1).txt", "a (2).txt"… */
    private suspend fun uniqueName(dir: Loc, entry: FileEntry): String {
        val source = sourceOf(dir)
        var result: String? = null
        // keepBothName's callback isn't suspend, so probe candidates in a loop here.
        var probe = NameRules.keepBothName(entry.name, entry.isDir) { false }
        val seen = HashSet<String>()
        while (result == null) {
            if (source.stat(dir.child(probe).path) == null) {
                result = probe
            } else {
                seen += probe
                probe = NameRules.keepBothName(entry.name, entry.isDir) { it in seen }
            }
        }
        return result
    }

    private suspend fun sizeOf(entry: FileEntry): Long {
        if (!entry.isDir) return entry.size
        val key = keyOf(entry.loc)
        dirSizes[key]?.let { return it }
        var total = 0L
        for (child in sourceOf(entry.loc).list(entry.loc.path)) {
            checkCancel()
            total += sizeOf(child)
        }
        dirSizes[key] = total
        return total
    }

    private fun addDone(n: Long) {
        doneBytes += n
        report()
    }

    private fun report() = onProgress(doneBytes.coerceAtMost(totalBytes), totalBytes)

    private suspend fun checkCancel() {
        if (isCancelled()) throw OpCancelledException()
        currentCoroutineContext().ensureActive()
    }

    companion object {
        /** True when [inner] is [outer] or lives somewhere inside it. */
        fun isInsideOrSame(inner: Loc, outer: Loc): Boolean {
            if (!sameSource(inner, outer)) return false
            val o = outer.path.trimEnd('/')
            val i = inner.path.trimEnd('/')
            return i == o || i.startsWith("$o/") || o.isEmpty()
        }

        /** Same backend: the phone (any local volume; a rename across volumes fails and we copy) or one saved location. */
        fun sameSource(a: Loc, b: Loc): Boolean = when {
            a is LocalLoc && b is LocalLoc -> true
            a is NetLoc && b is NetLoc -> a.locationId == b.locationId
            else -> false
        }

        fun samePlace(a: Loc, b: Loc): Boolean = sameSource(a, b) && a.path.trimEnd('/') == b.path.trimEnd('/')

        private fun keyOf(loc: Loc): String = when (loc) {
            is LocalLoc -> "l:" + loc.path
            is NetLoc -> "n:" + loc.locationId + ":" + loc.path
        }

        /** Raw exceptions in plain words. */
        fun friendlyReason(e: Throwable): String {
            val m = e.message.orEmpty()
            return when {
                m.contains("ENOSPC") || m.contains("No space", ignoreCase = true) -> "there isn't enough space. Free some up and try again."
                m.contains("EROFS") || m.contains("Read-only", ignoreCase = true) -> "that drive is read-only."
                m.contains("EACCES") || m.contains("Permission denied", ignoreCase = true) -> "Android didn't allow it there."
                m.contains("ENOENT") || e is java.io.FileNotFoundException -> "it's no longer there."
                m.isNotBlank() -> m.trimEnd('.') + "."
                else -> "something went wrong."
            }
        }
    }
}

/** Byte-by-byte comparison for clash checks ("Same contents" → Skip is the obvious answer). */
object ContentCompare {
    private const val WINDOW = 1L shl 20

    /** True when both streams hold the same bytes. Stops at the first difference. */
    fun sameStreams(a: InputStream, b: InputStream, bufferSize: Int = 64 * 1024): Boolean {
        val ba = ByteArray(bufferSize)
        val bb = ByteArray(bufferSize)
        while (true) {
            val na = readFully(a, ba)
            val nb = readFully(b, bb)
            if (na != nb) return false
            if (na <= 0) return true
            for (i in 0 until na) if (ba[i] != bb[i]) return false
            if (na < bufferSize) return true
        }
    }

    /**
     * For network files, where reading everything twice would be slow: same length, and the first
     * and last [window] bytes match. Not a full check; callers say so.
     */
    fun sameEnds(a: RandomReader, b: RandomReader, window: Long = WINDOW): Boolean {
        if (a.length != b.length) return false
        val len = a.length
        if (len <= 2 * window) return sameRange(a, b, 0, len)
        return sameRange(a, b, 0, window) && sameRange(a, b, len - window, window)
    }

    private fun sameRange(a: RandomReader, b: RandomReader, start: Long, count: Long): Boolean {
        val size = 64 * 1024
        val ba = ByteArray(size)
        val bb = ByteArray(size)
        var pos = start
        val end = start + count
        while (pos < end) {
            val want = minOf(size.toLong(), end - pos).toInt()
            val na = readAt(a, pos, ba, want)
            val nb = readAt(b, pos, bb, want)
            if (na != nb) return false
            if (na <= 0) return true
            for (i in 0 until na) if (ba[i] != bb[i]) return false
            pos += na
        }
        return true
    }

    private fun readAt(r: RandomReader, position: Long, buf: ByteArray, len: Int): Int {
        var total = 0
        while (total < len) {
            val n = r.read(position + total, buf, total, len - total)
            if (n <= 0) break
            total += n
        }
        return if (total == 0 && len > 0) -1 else total
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }
}
