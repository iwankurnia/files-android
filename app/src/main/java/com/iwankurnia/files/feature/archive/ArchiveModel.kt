package com.iwankurnia.files.feature.archive

import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.util.Locale

/*
 * The archive model shared by the screens, the readers, the extractor and the tests. Plain Kotlin
 * (no Android), so the JVM unit tests run all of it.
 */

/** The kinds of archive Files opens. zip covers .apk, .jar and friends (they are zip files). */
enum class ArchiveFormat(val label: String) {
    ZIP("zip"),
    SEVEN_Z("7z"),
    RAR("rar"),
    TAR("tar"),
    TAR_GZ("tar.gz"),
    TAR_XZ("tar.xz"),
    TAR_BZ2("tar.bz2"),

    /** A single gzip-compressed file ("notes.txt.gz"). */
    GZ("gz"),
    XZ("xz"),
    BZ2("bz2");

    val isTar: Boolean get() = this == TAR || this == TAR_GZ || this == TAR_XZ || this == TAR_BZ2
    val isSingleFile: Boolean get() = this == GZ || this == XZ || this == BZ2

    companion object {
        private val ZIP_LIKE = listOf(".zip", ".jar", ".apk", ".apks", ".xapk", ".aar", ".war")

        fun of(name: String): ArchiveFormat? {
            val n = name.lowercase(Locale.ROOT)
            return when {
                n.endsWith(".tar.gz") || n.endsWith(".tgz") -> TAR_GZ
                n.endsWith(".tar.xz") || n.endsWith(".txz") -> TAR_XZ
                n.endsWith(".tar.bz2") || n.endsWith(".tbz2") || n.endsWith(".tbz") -> TAR_BZ2
                n.endsWith(".tar") -> TAR
                n.endsWith(".gz") -> GZ
                n.endsWith(".xz") -> XZ
                n.endsWith(".bz2") -> BZ2
                n.endsWith(".7z") -> SEVEN_Z
                n.endsWith(".rar") -> RAR
                ZIP_LIKE.any { n.endsWith(it) } -> ZIP
                else -> null
            }
        }
    }
}

enum class ItemKind { FILE, DIR, LINK }

/** One entry as the archive stores it, in archive order. */
data class ArchiveItem(
    /** Position in the reader's list; extraction matches entries by it. */
    val id: Int,
    /** The name exactly as stored (may use "\" or start with "/" or "../"). */
    val rawName: String,
    /** The cleaned path ("Day 1/IMG_1.jpg"), or null when the entry points outside the archive. */
    val path: String?,
    val kind: ItemKind,
    /** Unpacked bytes, or -1 when the archive doesn't say. */
    val size: Long,
    /** Packed bytes, or -1. */
    val packedSize: Long = -1,
    /** Epoch millis, or 0. */
    val modified: Long = 0,
    val encrypted: Boolean = false,
) {
    val isDir: Boolean get() = kind == ItemKind.DIR
    val isFile: Boolean get() = kind == ItemKind.FILE
    val safe: Boolean get() = path != null
}

/** Opens one archive once; make a new reader for each listing or extraction. */
interface ArchiveReader : Closeable {
    val format: ArchiveFormat
    val items: List<ArchiveItem>

    /**
     * Streams entries in archive order. For each item [wanted] accepts, [sink] returns where its
     * bytes go (null skips it); the reader writes the entry and closes the stream.
     */
    fun extract(wanted: (ArchiveItem) -> Boolean, sink: (ArchiveItem) -> OutputStream?)
}

/** The archive (or the entry) needs a password and none was given. */
class PasswordNeededException : IOException("This archive is locked.")

/** The password given didn't open it. */
class WrongPasswordException : IOException("That password didn't work.")

/** A RAR5 archive: junrar reads RAR 2 to 4 only. */
class Rar5Exception : IOException("This is a RAR5 archive. Files can only open older RAR archives, so open it with another app.")

/** Not an archive Files understands, or a damaged one. */
class BadArchiveException(message: String) : IOException(message)

/** Extraction or packing stopped because the person cancelled it. */
class OpStoppedException : IOException("Stopped.")

/** Paths inside archives: cleaning and the zip-slip rule. */
object ArchivePaths {
    /**
     * The entry's path with "/" separators and no leading "./", empty or "." segments, or trailing
     * "/"; null when it is absolute ("/etc", "C:\x") or climbs out with "..". Those entries are
     * never listed or written.
     */
    fun clean(raw: String): String? {
        val s = raw.replace('\\', '/')
        if (s.startsWith("/")) return null
        if (s.length >= 2 && s[1] == ':' && s[0].isLetter()) return null
        val parts = s.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." }) return null
        if (parts.isEmpty()) return null
        return parts.joinToString("/")
    }

    fun parentOf(path: String): String = path.substringBeforeLast('/', "")

    fun nameOf(path: String): String = path.substringAfterLast('/')

    /** [path] relative to [base] ("" = the top); null when it isn't under it. */
    fun relativeTo(path: String, base: String): String? = when {
        base.isEmpty() -> path
        path.startsWith("$base/") -> path.substring(base.length + 1)
        else -> null
    }

    private const val MAX_NAME_BYTES = 255
    private const val FAT_FORBIDDEN = ":*?\"<>|\\"

    /**
     * One file or folder name made writable on any card or USB drive (FAT, exFAT): characters
     * those refuse become "_", trailing dots and spaces go, and the name is cut to 255 bytes of
     * UTF-8, keeping its extension where it can.
     */
    fun safeSegment(name: String): String {
        val replaced = buildString(name.length) {
            for (c in name) append(if (c < ' ' || c == '\u007F' || c in FAT_FORBIDDEN) '_' else c)
        }
        var s = replaced.trimEnd('.', ' ')
        if (s.isEmpty() || s == "." || s == "..") s = "_"
        if (utf8Length(s) <= MAX_NAME_BYTES) return s
        val dot = s.lastIndexOf('.')
        val ext = if (dot > 0 && s.length - dot <= 16) s.substring(dot) else ""
        val stem = s.substring(0, s.length - ext.length)
        return cutToBytes(stem, MAX_NAME_BYTES - utf8Length(ext)).trimEnd('.', ' ').ifEmpty { "_" } + ext
    }

    private fun utf8Length(s: String): Int = s.toByteArray(Charsets.UTF_8).size

    /** The longest start of [s] that fits [max] bytes of UTF-8, never splitting a surrogate pair. */
    private fun cutToBytes(s: String, max: Int): String {
        var bytes = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val n = when {
                cp < 0x80 -> 1
                cp < 0x800 -> 2
                cp < 0x10000 -> 3
                else -> 4
            }
            if (bytes + n > max) break
            bytes += n
            i += Character.charCount(cp)
        }
        return s.substring(0, i)
    }
}

/** A row at one folder level inside an archive. */
data class ArchiveNode(
    val name: String,
    /** Full path inside the archive. */
    val path: String,
    val isDir: Boolean,
    /** File: its size; folder: the sizes of every file under it (unknown sizes count as 0). */
    val size: Long,
    val packedSize: Long,
    /** Folder: files under it, at any depth. */
    val fileCount: Int,
    /** File: it needs a password; folder: something under it does. */
    val encrypted: Boolean,
    val modified: Long,
    /** The entry for a file (null for folders the archive only implies). */
    val item: ArchiveItem?,
)

/**
 * Everything in one archive, organised by folder. Builds the folders that archives often only
 * imply ("a/b/c.txt" without "a/" and "a/b/" entries).
 */
class ArchiveIndex(val items: List<ArchiveItem>) {
    /** Safe file entries (the last one wins when a path is stored twice). */
    val files: List<ArchiveItem>

    /** Entries left out because they point outside the archive. */
    val unsafeCount: Int = items.count { !it.safe }

    /** Links (tar symlinks and hard links) are listed nowhere and never written. */
    val linkCount: Int = items.count { it.safe && it.kind == ItemKind.LINK }

    val fileCount: Int get() = files.size
    val totalSize: Long
    val anyEncrypted: Boolean

    private val folders = HashSet<String>()
    private val children = HashMap<String, MutableMap<String, Child>>()

    /** Per folder ("" = the top): what is under it at any depth, counted once here (not per level shown). */
    private val totals = HashMap<String, Totals>()

    private class Child(val name: String, val path: String, val isDir: Boolean, var item: ArchiveItem?)

    private class Totals {
        var size = 0L
        var packed = 0L
        var count = 0
        var encrypted = false
    }

    init {
        val byPath = LinkedHashMap<String, ArchiveItem>()
        for (it in items) {
            val p = it.path ?: continue
            when (it.kind) {
                ItemKind.FILE -> byPath[p] = it
                ItemKind.DIR -> addFolder(p, it)
                ItemKind.LINK -> Unit
            }
        }
        for ((p, it) in byPath) {
            if (p in folders) continue // a folder and a file with one name: the folder wins
            val parent = ArchivePaths.parentOf(p)
            if (parent.isNotEmpty()) addFolder(parent, null)
            children.getOrPut(parent) { LinkedHashMap() }[ArchivePaths.nameOf(p)] = Child(ArchivePaths.nameOf(p), p, false, it)
        }
        files = byPath.filterKeys { it !in folders }.values.toList()
        totalSize = files.sumOf { it.size.coerceAtLeast(0) }
        anyEncrypted = files.any { it.encrypted }
        for (f in files) {
            var p = ArchivePaths.parentOf(f.path!!)
            while (true) {
                val t = totals.getOrPut(p) { Totals() }
                t.size += f.size.coerceAtLeast(0)
                t.packed += f.packedSize.coerceAtLeast(0)
                t.count++
                if (f.encrypted) t.encrypted = true
                if (p.isEmpty()) break
                p = ArchivePaths.parentOf(p)
            }
        }
    }

    /** Files at any depth under folder [path] ("" = the whole archive). */
    fun fileCountUnder(path: String): Int = totals[path]?.count ?: 0

    private fun addFolder(path: String, item: ArchiveItem?) {
        var p = path
        var entry = item
        while (p.isNotEmpty()) {
            val parent = ArchivePaths.parentOf(p)
            val siblings = children.getOrPut(parent) { LinkedHashMap() }
            val name = ArchivePaths.nameOf(p)
            val existing = siblings[name]
            if (existing == null || !existing.isDir) siblings[name] = Child(name, p, true, entry)
            else if (entry != null) existing.item = entry
            if (!folders.add(p)) return
            p = parent
            entry = null
        }
    }

    fun isFolder(path: String): Boolean = path.isEmpty() || path in folders

    /** The rows inside folder [inner] ("" = the top): folders first, then names A to Z. */
    fun level(inner: String): List<ArchiveNode> {
        val kids = children[inner] ?: return emptyList()
        return kids.values.map { c ->
            if (c.isDir) {
                val t = totals[c.path]
                ArchiveNode(
                    name = c.name, path = c.path, isDir = true,
                    size = t?.size ?: 0,
                    packedSize = t?.packed ?: 0,
                    fileCount = t?.count ?: 0,
                    encrypted = t?.encrypted ?: false,
                    modified = c.item?.modified ?: 0,
                    item = c.item,
                )
            } else {
                val it = c.item!!
                ArchiveNode(c.name, c.path, false, it.size, it.packedSize, 1, it.encrypted, it.modified, it)
            }
        }.sortedWith(compareBy<ArchiveNode> { if (it.isDir) 0 else 1 }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    /** Safe files at or under [path] (a file's own path gives that file). */
    fun filesUnder(path: String): List<ArchiveItem> =
        if (path.isEmpty()) files else files.filter { it.path == path || it.path!!.startsWith("$path/") }

    /** Folders under [path] (for empty folders), including [path] itself when it is a folder. */
    fun foldersUnder(path: String): List<String> =
        folders.filter { path.isEmpty() || it == path || it.startsWith("$path/") }
}

/** Writing the unpacked bytes failed (disk full, folder gone): not the archive's fault. */
class SinkWriteException(cause: IOException) : IOException(cause.message, cause)

/** Writes into [out], counting bytes and stopping when asked. Write failures become [SinkWriteException]. */
class CountingOutput(
    private val out: OutputStream,
    private val onBytes: (Long) -> Unit,
    private val stopped: () -> Boolean,
) : OutputStream() {
    override fun write(b: Int) {
        if (stopped()) throw OpStoppedException()
        try {
            out.write(b)
        } catch (e: IOException) {
            throw SinkWriteException(e)
        }
        onBytes(1)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (stopped()) throw OpStoppedException()
        try {
            out.write(b, off, len)
        } catch (e: IOException) {
            throw SinkWriteException(e)
        }
        onBytes(len.toLong())
    }

    override fun flush() = out.flush()
    override fun close() = out.close()
}

/** True when [e] or one of its causes is a cancel or a write failure (so it is passed on as it is). */
internal fun ourOwn(e: Throwable): IOException? {
    var c: Throwable? = e
    while (c != null) {
        if (c is OpStoppedException || c is SinkWriteException) return c
        c = c.cause
    }
    return null
}
