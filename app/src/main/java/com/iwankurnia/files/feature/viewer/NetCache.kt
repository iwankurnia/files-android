package com.iwankurnia.files.feature.viewer

import android.content.Context
import com.iwankurnia.files.core.data.Sources
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.NetLoc
import com.iwankurnia.files.core.model.encode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Local copies of network files for the APIs that need a real file (PdfRenderer, the package
 * parser, zip4j, 7z) and for photos. Lives in cacheDir/net-cache/<hash>/<name>; a copy is reused
 * while the remote size and date match, and copies older than a day are removed whenever it runs.
 */
object NetCache {
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** A short stable hash of [s] (hex). */
    fun hash(s: String): String {
        val d = MessageDigest.getInstance("SHA-1").digest(s.toByteArray())
        return d.take(10).joinToString("") { "%02x".format(it) }
    }

    /**
     * The phone file for [loc]: itself when local, else a cached copy (downloaded now if needed).
     * [onProgress] gets (done, total) bytes while copying.
     */
    suspend fun fileFor(context: Context, loc: Loc, onProgress: (Long, Long) -> Unit = { _, _ -> }): File = when (loc) {
        is LocalLoc -> File(loc.path)
        is NetLoc -> fetch(context, loc, onProgress)
    }

    /** The cached copy of [loc] if it is already there (no network), else null. */
    fun cachedOrNull(context: Context, loc: Loc): File? = when (loc) {
        is LocalLoc -> File(loc.path)
        is NetLoc -> File(dirFor(context, loc), loc.name).takeIf { it.isFile && File(dirFor(context, loc), STAMP).isFile }
    }

    private fun root(context: Context) = File(context.cacheDir, "net-cache")

    private fun dirFor(context: Context, loc: NetLoc) = File(root(context), hash(loc.encode()))

    private const val STAMP = ".stamp"

    private suspend fun fetch(context: Context, loc: NetLoc, onProgress: (Long, Long) -> Unit): File = withContext(Dispatchers.IO) {
        cleanOld(context)
        val key = loc.encode()
        locks.getOrPut(key) { Mutex() }.withLock {
            val source = Sources.of(loc)
            val entry = source.stat(loc.path) ?: throw IOException("${loc.name} is no longer there.")
            if (entry.isDir) throw IOException("${loc.name} is a folder.")
            val dir = dirFor(context, loc)
            val target = File(dir, loc.name)
            val stamp = File(dir, STAMP)
            val want = "${entry.size}:${entry.modified}"
            if (target.isFile && stamp.isFile && runCatching { stamp.readText() }.getOrNull() == want && target.length() == entry.size) {
                dir.setLastModified(System.currentTimeMillis())
                onProgress(entry.size, entry.size)
                return@withLock target
            }
            dir.deleteRecursively()
            dir.mkdirs()
            val part = File(dir, ".part-" + loc.name)
            try {
                var done = 0L
                onProgress(0, entry.size)
                source.openRead(loc.path).use { input ->
                    FileOutputStream(part).use { out ->
                        val buf = ByteArray(128 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            onProgress(done, entry.size)
                        }
                    }
                }
                if (!part.renameTo(target)) throw IOException("Couldn't keep a copy of ${loc.name}.")
                stamp.writeText(want)
                target
            } catch (e: Throwable) {
                part.delete()
                throw e
            }
        }
    }

    /** Removes cached copies (and opened archive entries) not used for a day. */
    fun cleanOld(context: Context) {
        val cutoff = System.currentTimeMillis() - DAY_MS
        for (r in listOf(root(context), File(context.cacheDir, "archive-open"))) {
            r.listFiles()?.forEach { d -> if (d.lastModified() < cutoff) d.deleteRecursively() }
        }
    }
}
