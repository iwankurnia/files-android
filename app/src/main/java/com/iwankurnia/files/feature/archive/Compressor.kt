package com.iwankurnia.files.feature.archive

import net.lingala.zip4j.io.outputstream.ZipOutputStream
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.tukaani.xz.LZMA2Options
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Date

/** How hard to squeeze. */
enum class Squeeze(val label: String) {
    FAST("Fast"),
    NORMAL("Normal"),
    SMALLEST("Smallest");

    val zipLevel: CompressionLevel
        get() = when (this) {
            FAST -> CompressionLevel.FASTEST
            NORMAL -> CompressionLevel.NORMAL
            SMALLEST -> CompressionLevel.ULTRA
        }

    /** The LZMA2 preset asked for: 1, 5 or 9. */
    val lzmaPreset: Int
        get() = when (this) {
            FAST -> 1
            NORMAL -> 5
            SMALLEST -> 9
        }

    companion object {
        /**
         * The preset that fits: LZMA2 preset 9 needs about 670 MB to compress, more than most
         * phones give an app, so it steps down until the encoder fits in half of [maxHeapBytes].
         */
        fun fittingPreset(wanted: Int, maxHeapBytes: Long): Int {
            var p = wanted
            while (p > 0 && LZMA2Options(p).encoderMemoryUsage.toLong() * 1024 > maxHeapBytes / 2) p--
            return p
        }
    }
}

/** One thing to put in the archive. [open] is called on the packing thread. */
class PackItem(
    /** "Bali/Day 1/IMG_1.jpg"; folders without a trailing "/". */
    val pathInArchive: String,
    val isDir: Boolean,
    val size: Long,
    val modified: Long,
    val open: () -> InputStream,
)

data class PackProgress(val doneBytes: Long, val totalBytes: Long, val doneItems: Int, val totalItems: Int)

/**
 * Writes a zip (zip4j; AES-256 with a password) or a 7z (commons-compress, LZMA2; AES-256 content
 * encryption with a password, names stay readable). Writes to [out] directly; the caller writes
 * to a temporary name and renames it when this returns. A cancel throws [OpStoppedException].
 */
class Compressor(
    private val format: ArchiveFormat,
    private val squeeze: Squeeze,
    private val password: CharArray?,
    private val maxHeapBytes: Long = Runtime.getRuntime().maxMemory(),
    private val onProgress: (PackProgress) -> Unit = {},
    private val stopped: () -> Boolean = { false },
) {
    init {
        require(format == ArchiveFormat.ZIP || format == ArchiveFormat.SEVEN_Z) { "Files makes zip and 7z only." }
        require(password == null || password.isNotEmpty()) { "Type a password, or turn the lock off." }
    }

    private var doneBytes = 0L
    private var doneItems = 0
    private var totalBytes = 0L
    private var totalItems = 0
    private var lastReport = 0L

    fun write(items: List<PackItem>, out: File) {
        totalBytes = items.filter { !it.isDir }.sumOf { it.size.coerceAtLeast(0) }
        totalItems = items.size
        report(force = true)
        when (format) {
            ArchiveFormat.ZIP -> writeZip(items, out)
            else -> write7z(items, out)
        }
        report(force = true)
    }

    private fun writeZip(items: List<PackItem>, out: File) {
        val sink = BufferedOutputStream(FileOutputStream(out), 64 * 1024)
        val zos = if (password != null) ZipOutputStream(sink, password) else ZipOutputStream(sink)
        zos.use {
            for (item in items) {
                if (stopped()) throw OpStoppedException()
                val p = ZipParameters().apply {
                    fileNameInZip = if (item.isDir) item.pathInArchive.trimEnd('/') + "/" else item.pathInArchive
                    compressionMethod = CompressionMethod.DEFLATE
                    compressionLevel = squeeze.zipLevel
                    lastModifiedFileTime = if (item.modified > 0) item.modified else System.currentTimeMillis()
                    if (password != null && !item.isDir) {
                        isEncryptFiles = true
                        encryptionMethod = EncryptionMethod.AES
                        aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                    }
                }
                zos.putNextEntry(p)
                if (!item.isDir) item.open().use { copy(it) { b, off, len -> zos.write(b, off, len) } }
                zos.closeEntry()
                doneItems++
                report()
            }
        }
    }

    private fun write7z(items: List<PackItem>, out: File) {
        val preset = Squeeze.fittingPreset(squeeze.lzmaPreset, maxHeapBytes)
        val sz = if (password != null) SevenZOutputFile(out, password) else SevenZOutputFile(out)
        sz.use {
            sz.setContentMethods(listOf(SevenZMethodConfiguration(SevenZMethod.LZMA2, LZMA2Options(preset))))
            for (item in items) {
                if (stopped()) throw OpStoppedException()
                val entry = SevenZArchiveEntry().apply {
                    name = item.pathInArchive.trimEnd('/')
                    isDirectory = item.isDir
                    if (item.modified > 0) setLastModifiedDate(Date(item.modified))
                }
                sz.putArchiveEntry(entry)
                if (!item.isDir) item.open().use { copy(it) { b, off, len -> sz.write(b, off, len) } }
                sz.closeArchiveEntry()
                doneItems++
                report()
            }
            sz.finish()
        }
    }

    private inline fun copy(input: InputStream, write: (ByteArray, Int, Int) -> Unit) {
        val buf = ByteArray(64 * 1024)
        while (true) {
            if (stopped()) throw OpStoppedException()
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0) continue
            write(buf, 0, n)
            doneBytes += n
            report()
        }
    }

    private fun report(force: Boolean = false) {
        val now = System.nanoTime()
        if (!force && now - lastReport < 80_000_000L) return
        lastReport = now
        onProgress(PackProgress(doneBytes.coerceAtMost(totalBytes.coerceAtLeast(doneBytes)), totalBytes, doneItems, totalItems))
    }
}
