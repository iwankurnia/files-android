package com.iwankurnia.files.feature.clean.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Remembers hashes between scans ("Check again", the rescan after clearing), keyed by path, size
 * and modified time, so an unchanged file is never read twice.
 */
class HashCache {
    internal val partial = ConcurrentHashMap<String, String>()
    internal val full = ConcurrentHashMap<String, String>()

    internal fun key(f: FoundFile) = "${f.path}|${f.size}|${f.modified}"
}

/**
 * Duplicates are byte-identical files, nothing looser. Three steps, each cheaper than the next
 * and each only for files the step before couldn't tell apart:
 * 1. the same size (at least 1 byte);
 * 2. the same SHA-256 of the first and last 64 KB (for files up to 128 KB that is the whole file);
 * 3. the same SHA-256 of every byte, read in a stream.
 * Files that changed size since they were listed, or can't be read, are left out. Two rows for one
 * file on disk (the same file under two spellings, or a hard link) count once, by [identity]: a
 * file is never its own duplicate.
 */
object DuplicateFinder {
    const val EDGE = 64 * 1024
    private const val BUFFER = 256 * 1024

    suspend fun find(files: List<FoundFile>, cache: HashCache = HashCache()): List<DupGroup> {
        val bySize = files.asSequence()
            .filter { !it.isDir && it.size >= 1 }
            .distinctBy { it.path }
            .groupBy { it.size }
            .filterValues { it.size >= 2 }
            .mapValues { (_, same) -> same.distinctBy { identity(it) } }
            .filterValues { it.size >= 2 }
        val out = mutableListOf<DupGroup>()
        // Biggest first: they free the most and are the slowest, so the list is useful early.
        for (size in bySize.keys.sortedDescending()) {
            val sameSize = bySize.getValue(size)
            val byPartial = groupByHash(sameSize) { partialHash(it, cache) }
            for ((partialKey, candidates) in byPartial) {
                val confirmed: Map<String, List<FoundFile>> =
                    if (size <= 2L * EDGE) mapOf(partialKey to candidates) // the partial hash already read every byte
                    else groupByHash(candidates) { fullHash(it, cache) }
                for ((key, same) in confirmed) {
                    out += DupGroup(key, size, KeepRule.ordered(same))
                }
            }
        }
        return out.sortedWith(compareByDescending<DupGroup> { it.reclaimable }.thenBy { it.kept.path })
    }

    /**
     * What a file is on disk: its device and inode (Files' file key) when the system gives one,
     * else its canonical path, else its path as listed.
     */
    internal fun identity(f: FoundFile): Any {
        val file = File(f.path)
        runCatching { Files.readAttributes(file.toPath(), BasicFileAttributes::class.java).fileKey() }.getOrNull()?.let { return it }
        return runCatching { file.canonicalPath }.getOrDefault(f.path)
    }

    /** Groups of 2 or more by [hash]; files it returns null for are dropped. */
    private suspend fun groupByHash(files: List<FoundFile>, hash: suspend (FoundFile) -> String?): Map<String, List<FoundFile>> {
        val map = LinkedHashMap<String, MutableList<FoundFile>>()
        for (f in files) {
            currentCoroutineContext().ensureActive()
            val h = hash(f) ?: continue
            map.getOrPut(h) { mutableListOf() } += f
        }
        return map.filterValues { it.size >= 2 }
    }

    /** SHA-256 of the first and last [EDGE] bytes (the whole file when it is 128 KB or smaller). */
    internal suspend fun partialHash(f: FoundFile, cache: HashCache): String? {
        val key = cache.key(f)
        cache.partial[key]?.let { return it }
        val file = File(f.path)
        if (!file.isFile || file.length() != f.size) return null
        val hash: String = (try {
            if (f.size <= 2L * EDGE) {
                sha256Stream(file)
            } else {
                val md = MessageDigest.getInstance("SHA-256")
                RandomAccessFile(file, "r").use { raf ->
                    val buf = ByteArray(EDGE)
                    raf.readFully(buf)
                    md.update(buf)
                    raf.seek(f.size - EDGE)
                    raf.readFully(buf)
                    md.update(buf)
                }
                md.digest().toHex()
            }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }) ?: return null
        cache.partial[key] = hash
        if (f.size <= 2L * EDGE) cache.full[key] = hash
        return hash
    }

    /** SHA-256 of every byte. */
    internal suspend fun fullHash(f: FoundFile, cache: HashCache): String? {
        val key = cache.key(f)
        cache.full[key]?.let { return it }
        val file = File(f.path)
        if (!file.isFile || file.length() != f.size) return null
        val hash: String = (try {
            sha256Stream(file)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }) ?: return null
        cache.full[key] = hash
        return hash
    }

    private suspend fun sha256Stream(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(BUFFER)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().toHex()
    }

    private fun ByteArray.toHex(): String {
        val sb = StringBuilder(size * 2)
        for (b in this) {
            val v = b.toInt() and 0xff
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0f])
        }
        return sb.toString()
    }

    private val HEX = "0123456789abcdef".toCharArray()
}

/** "Keep oldest of each": the oldest modified date stays; ties go to the shortest path, then A to Z. */
object KeepRule {
    val order: Comparator<FoundFile> = compareBy<FoundFile>({ it.modified }, { it.path.length }, { it.path })

    fun ordered(files: List<FoundFile>): List<FoundFile> = files.sortedWith(order)

    fun keeper(files: List<FoundFile>): FoundFile = files.minWith(order)
}

/**
 * Which copies are marked to clear. One copy of each group always stays: the last unmarked copy
 * of a group can't be marked.
 */
object DuplicateMarks {
    /** "Keep oldest of each": every copy but the kept one. */
    fun defaults(groups: List<DupGroup>): Set<String> =
        groups.flatMapTo(LinkedHashSet()) { g -> g.files.filter { it != g.kept }.map { it.path } }

    /** True for the one copy left unmarked in its group: it can't be marked. */
    fun isLastKept(group: DupGroup, marks: Set<String>, path: String): Boolean =
        path !in marks && group.files.count { it.path !in marks } <= 1

    fun canToggle(group: DupGroup, marks: Set<String>, path: String): Boolean =
        group.files.any { it.path == path } && !isLastKept(group, marks, path)

    /** Marks or unmarks [path]; refuses (returns [marks] unchanged) when that would mark every copy. */
    fun toggle(group: DupGroup, marks: Set<String>, path: String): Set<String> = when {
        !canToggle(group, marks, path) -> marks
        path in marks -> marks - path
        else -> marks + path
    }

    /**
     * The paths in [paths] that are still safe to clear, checked right before clearing: a marked
     * copy goes only when it is [unchanged] itself and its group still has an unmarked copy that is
     * [unchanged] (there, with the size and date the check saw). Anything else is left out, so
     * clearing from an old check can never take the last copy. Paths in no group are left out too.
     */
    fun safeToClear(groups: List<DupGroup>, paths: Set<String>, unchanged: (FoundFile) -> Boolean): List<String> {
        val out = ArrayList<String>()
        for (g in groups) {
            val marked = g.files.filter { it.path in paths }
            if (marked.isEmpty()) continue
            if (g.files.none { it.path !in paths && unchanged(it) }) continue
            marked.filterTo(ArrayList()) { unchanged(it) }.mapTo(out) { it.path }
        }
        return out.distinct()
    }

    /** True when [f] is still on disk as the check saw it: a file of the same size and modified date. */
    fun unchangedOnDisk(f: FoundFile): Boolean {
        val file = File(f.path)
        // The index keeps whole seconds; allow for that rounding (and FAT's two-second dates).
        return file.isFile && file.length() == f.size && kotlin.math.abs(file.lastModified() - f.modified) < 2_000
    }

    /** The marked copies, in list order. */
    fun marked(groups: List<DupGroup>, marks: Set<String>): List<FoundFile> =
        groups.flatMap { g -> g.files.filter { it.path in marks } }

    /**
     * Marks after a rescan: groups seen before ([knownKeys]) keep the person's marks for copies
     * still there, new groups get the default. No group ends up with every copy marked.
     */
    fun reconcile(groups: List<DupGroup>, previous: Set<String>, knownKeys: Set<String>): Set<String> {
        val out = LinkedHashSet<String>()
        for (g in groups) {
            val marked = if (g.key in knownKeys) g.files.filter { it.path in previous } else g.files.filter { it != g.kept }
            val safe = if (marked.size >= g.files.size) marked.filter { it != g.kept } else marked
            safe.forEach { out += it.path }
        }
        return out
    }
}
