package com.iwankurnia.files.core.data

import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.NetLoc
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * One storage backend: the phone's file system, or one saved network location. All calls block
 * and must run off the main thread (they are `suspend` so callers stay on Dispatchers.IO).
 *
 * Paths are the `path` of a [Loc] that belongs to this source.
 */
interface FileSource {
    /** Shown in breadcrumbs and pickers: "Phone", "SD card", "Home NAS". */
    val label: String

    suspend fun list(path: String): List<FileEntry>
    suspend fun stat(path: String): FileEntry?
    suspend fun openRead(path: String): InputStream

    /** Random access for viewers and video streaming (seek without reading from the start). */
    suspend fun openRandom(path: String): RandomReader
    suspend fun openWrite(path: String, append: Boolean = false): OutputStream
    suspend fun mkdirs(path: String)

    /** Permanent delete (folders recursively). Trash is a separate, local-only step. */
    suspend fun delete(path: String)

    /** Renames in place; returns the new path. */
    suspend fun rename(path: String, newName: String): String

    /** Moves within this source when it can do so cheaply; false means "copy and delete instead". */
    suspend fun moveWithin(from: String, to: String): Boolean
}

/** Positioned reads, for seeking in big files (video, PDF, archives) on any source. */
interface RandomReader : Closeable {
    val length: Long

    /** Reads up to [len] bytes at [position]; returns -1 at the end. */
    fun read(position: Long, buffer: ByteArray, offset: Int, len: Int): Int
}

/**
 * Finds the [FileSource] for a [Loc]. The phone is built in; network sources are provided by
 * feature.network through [networkResolver] at app start.
 */
object Sources {
    val local: FileSource = LocalFileSource

    /** Set by feature.network: returns the source for a saved location id, or null if it is gone. */
    @Volatile
    var networkResolver: ((locationId: String) -> FileSource?)? = null

    fun of(loc: Loc): FileSource = when (loc) {
        is LocalLoc -> local
        is NetLoc -> networkResolver?.invoke(loc.locationId)
            ?: throw IOException("That network location is not available.")
    }
}

/** Reads a whole stream into a [RandomReader]-compatible temp copy is avoided: this wraps a RandomAccessFile. */
class FileRandomReader(file: java.io.File) : RandomReader {
    private val raf = java.io.RandomAccessFile(file, "r")
    override val length: Long = raf.length()

    @Synchronized
    override fun read(position: Long, buffer: ByteArray, offset: Int, len: Int): Int {
        if (position >= length) return -1
        raf.seek(position)
        return raf.read(buffer, offset, len)
    }

    override fun close() = raf.close()
}

/** An InputStream over a [RandomReader], starting at [start]. */
class RandomReaderInputStream(private val reader: RandomReader, start: Long = 0) : InputStream() {
    private var pos = start
    override fun read(): Int {
        val b = ByteArray(1)
        val n = read(b, 0, 1)
        return if (n <= 0) -1 else b[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        val n = reader.read(pos, b, off, len)
        if (n > 0) pos += n
        return n
    }

    override fun skip(n: Long): Long {
        val s = n.coerceAtMost(reader.length - pos).coerceAtLeast(0)
        pos += s
        return s
    }

    override fun available(): Int = (reader.length - pos).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
}
