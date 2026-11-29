package com.iwankurnia.files.feature.archive

import com.github.junrar.Archive
import com.github.junrar.exception.CrcErrorException
import com.github.junrar.exception.RarException
import com.github.junrar.exception.UnsupportedRarEncryptedException
import com.github.junrar.exception.UnsupportedRarV5Exception
import com.github.junrar.rarfile.FileHeader
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.tukaani.xz.SeekableFileInputStream
import org.tukaani.xz.SeekableXZInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile

private const val TOO_BIG = "This archive needs more memory than the phone can give it."

/** Opens an archive file of a known format. Throws the exceptions in ArchiveModel.kt. */
object ArchiveReaders {
    fun open(file: File, format: ArchiveFormat, password: String?): ArchiveReader = when (format) {
        ArchiveFormat.ZIP -> ZipReader(file, password)
        ArchiveFormat.SEVEN_Z -> SevenZReader(file, password)
        ArchiveFormat.RAR -> RarReader(file, password)
        ArchiveFormat.TAR, ArchiveFormat.TAR_GZ, ArchiveFormat.TAR_XZ, ArchiveFormat.TAR_BZ2 -> TarReader(file, format)
        ArchiveFormat.GZ, ArchiveFormat.XZ, ArchiveFormat.BZ2 -> SingleFileReader(file, format)
    }

    /** Lists an archive. */
    fun index(file: File, format: ArchiveFormat, password: String?): ArchiveIndex =
        open(file, format, password).use { ArchiveIndex(it.items) }

    /**
     * The most an xz or 7z (LZMA) decoder may take, in KiB: a third of the app's heap. An archive
     * made with a bigger dictionary fails with a memory-limit error instead of OutOfMemoryError.
     */
    internal val memoryLimitKb: Int
        get() = (Runtime.getRuntime().maxMemory() / 1024 / 3).coerceIn(16L * 1024, Int.MAX_VALUE.toLong()).toInt()

    /** True when [e] (or a cause) is a decoder refusing to go over [memoryLimitKb]. */
    fun isMemoryLimit(e: Throwable): Boolean {
        var c: Throwable? = e
        while (c != null) {
            if (c is org.apache.commons.compress.MemoryLimitException || c is org.tukaani.xz.MemoryLimitException) return true
            c = c.cause
        }
        return false
    }

    internal fun copy(input: InputStream, out: OutputStream) {
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (n > 0) out.write(buf, 0, n)
        }
    }
}

/** zip (and .apk, .jar) through zip4j: ZipCrypto and AES passwords both work. */
private class ZipReader(file: File, private val password: String?) : ArchiveReader {
    override val format = ArchiveFormat.ZIP
    private val zip = if (password != null) ZipFile(file, password.toCharArray()) else ZipFile(file)
    private val headers = try {
        zip.fileHeaders
    } catch (e: ZipException) {
        zip.close()
        throw BadArchiveException("This doesn't look like a zip file, or it is damaged.")
    }

    override val items: List<ArchiveItem> = headers.mapIndexed { i, h ->
        ArchiveItem(
            id = i, rawName = h.fileName, path = ArchivePaths.clean(h.fileName),
            kind = if (h.isDirectory) ItemKind.DIR else ItemKind.FILE,
            size = h.uncompressedSize, packedSize = h.compressedSize,
            modified = runCatching { h.lastModifiedTimeEpoch }.getOrDefault(0L), encrypted = h.isEncrypted,
        )
    }

    override fun extract(wanted: (ArchiveItem) -> Boolean, sink: (ArchiveItem) -> OutputStream?) {
        for ((i, h) in headers.withIndex()) {
            val item = items[i]
            if (!wanted(item) || h.isDirectory) continue
            if (h.isEncrypted && password == null) throw PasswordNeededException()
            val out = sink(item) ?: continue
            try {
                out.use { o -> zip.getInputStream(h).use { ArchiveReaders.copy(it, o) } }
            } catch (e: ZipException) {
                ourOwn(e)?.let { throw it }
                throw when {
                    e.type == ZipException.Type.WRONG_PASSWORD -> WrongPasswordException()
                    h.isEncrypted && e.type == ZipException.Type.CHECKSUM_MISMATCH -> WrongPasswordException()
                    else -> e
                }
            }
        }
    }

    override fun close() = zip.close()
}

/** 7z through commons-compress; with a password it decrypts AES-256 (names and contents). */
private class SevenZReader(file: File, private val password: String?) : ArchiveReader {
    override val format = ArchiveFormat.SEVEN_Z
    private val sz: SevenZFile = try {
        SevenZFile.builder().setFile(file).setMaxMemoryLimitKb(ArchiveReaders.memoryLimitKb)
            .apply { if (password != null) setPassword(password.toCharArray()) }.get()
    } catch (e: PasswordRequiredException) {
        throw PasswordNeededException()
    } catch (e: IOException) {
        if (ArchiveReaders.isMemoryLimit(e)) throw BadArchiveException(TOO_BIG)
        // Encrypted names with the wrong password read as garbage.
        if (password != null) throw WrongPasswordException()
        throw BadArchiveException("This doesn't look like a 7z file, or it is damaged.")
    } catch (e: OutOfMemoryError) {
        throw BadArchiveException(TOO_BIG)
    }

    private val entries: List<SevenZArchiveEntry> = sz.entries.toList()

    /**
     * Whether the contents need a password. commons-compress only fills an entry's coders once it
     * is read, so a second, password-less copy reads one byte of the first file to find out.
     */
    private val contentEncrypted: Boolean = try {
        SevenZFile.builder().setFile(file).setMaxMemoryLimitKb(ArchiveReaders.memoryLimitKb).get().use { probe ->
            while (true) {
                val e = probe.nextEntry ?: break
                if (e.hasStream() && e.size > 0) {
                    probe.read()
                    break
                }
            }
            false
        }
    } catch (e: PasswordRequiredException) {
        true
    } catch (e: Exception) {
        false
    }

    override val items: List<ArchiveItem> = entries.mapIndexed { i, e ->
        ArchiveItem(
            id = i, rawName = e.name.orEmpty(), path = ArchivePaths.clean(e.name.orEmpty()),
            kind = if (e.isDirectory) ItemKind.DIR else ItemKind.FILE,
            size = if (e.hasStream()) e.size else 0, packedSize = -1,
            modified = if (e.hasLastModifiedDate) runCatching { e.lastModifiedDate.time }.getOrDefault(0L) else 0L,
            encrypted = e.hasStream() && (contentEncrypted || encrypted(e)),
        )
    }

    private fun encrypted(e: SevenZArchiveEntry): Boolean =
        runCatching { e.contentMethods?.any { it.method == SevenZMethod.AES256SHA256 } == true }.getOrDefault(false)

    override fun extract(wanted: (ArchiveItem) -> Boolean, sink: (ArchiveItem) -> OutputStream?) {
        var index = 0
        val buf = ByteArray(64 * 1024)
        while (true) {
            val e = sz.nextEntry ?: break
            val item = items.getOrNull(index++) ?: break
            if (e.isDirectory || e.isAntiItem || !wanted(item)) continue
            if (item.encrypted && password == null) throw PasswordNeededException()
            val out = sink(item) ?: continue
            try {
                out.use { o ->
                    if (e.hasStream()) {
                        while (true) {
                            val n = sz.read(buf)
                            if (n < 0) break
                            if (n > 0) o.write(buf, 0, n)
                        }
                    }
                }
            } catch (x: PasswordRequiredException) {
                throw PasswordNeededException()
            } catch (x: IOException) {
                ourOwn(x)?.let { throw it }
                if (ArchiveReaders.isMemoryLimit(x)) throw BadArchiveException(TOO_BIG)
                if (item.encrypted) throw WrongPasswordException()
                throw x
            }
        }
    }

    override fun close() = sz.close()
}

/** rar through junrar: RAR 2 to 4, including passwords. RAR5 is refused with a plain message. */
private class RarReader(file: File, private val password: String?) : ArchiveReader {
    override val format = ArchiveFormat.RAR
    private val archive: Archive = try {
        Archive(file, password)
    } catch (e: UnsupportedRarV5Exception) {
        throw Rar5Exception()
    } catch (e: UnsupportedRarEncryptedException) {
        throw if (password == null) PasswordNeededException() else WrongPasswordException()
    } catch (e: RarException) {
        throw if (password != null) WrongPasswordException() else BadArchiveException("This doesn't look like a rar file, or it is damaged.")
    }
    private val headers: List<FileHeader>

    init {
        val encryptedHeaders = runCatching { archive.isEncrypted }.getOrDefault(false)
        val list = archive.fileHeaders.orEmpty()
        if (encryptedHeaders && password == null) {
            archive.close()
            throw PasswordNeededException()
        }
        if (encryptedHeaders && list.isEmpty()) {
            archive.close()
            throw WrongPasswordException()
        }
        headers = list
    }

    override val items: List<ArchiveItem> = headers.mapIndexed { i, h ->
        val name = h.fileName.orEmpty()
        ArchiveItem(
            id = i, rawName = name, path = ArchivePaths.clean(name),
            kind = if (h.isDirectory) ItemKind.DIR else ItemKind.FILE,
            size = h.fullUnpackSize, packedSize = h.fullPackSize,
            modified = runCatching { h.mTime?.time ?: 0L }.getOrDefault(0L), encrypted = h.isEncrypted,
        )
    }

    override fun extract(wanted: (ArchiveItem) -> Boolean, sink: (ArchiveItem) -> OutputStream?) {
        for ((i, h) in headers.withIndex()) {
            val item = items[i]
            if (h.isDirectory || !wanted(item)) continue
            if (h.isEncrypted && password == null) throw PasswordNeededException()
            val out = sink(item) ?: continue
            try {
                out.use { archive.extractFile(h, it) }
            } catch (e: CrcErrorException) {
                throw if (h.isEncrypted) WrongPasswordException() else IOException("${item.rawName} is damaged inside the archive.")
            } catch (e: RarException) {
                // junrar wraps the stream's own exceptions; a cancel comes through as the cause.
                ourOwn(e)?.let { throw it }
                throw if (h.isEncrypted) WrongPasswordException() else IOException("Couldn't unpack ${item.rawName}.")
            }
        }
    }

    override fun close() = archive.close()
}

/** tar, plain or compressed (gz, xz, bz2). Listing reads the whole stream once. */
private class TarReader(private val file: File, override val format: ArchiveFormat) : ArchiveReader {
    private fun stream(): TarArchiveInputStream {
        val raw = BufferedInputStream(FileInputStream(file), 64 * 1024)
        val decompressed: InputStream = try {
            when (format) {
                ArchiveFormat.TAR_GZ -> GzipCompressorInputStream(raw, true)
                ArchiveFormat.TAR_XZ -> XZCompressorInputStream(raw, true, ArchiveReaders.memoryLimitKb)
                ArchiveFormat.TAR_BZ2 -> BZip2CompressorInputStream(raw, true)
                else -> raw
            }
        } catch (e: IOException) {
            raw.close()
            throw BadArchiveException("This doesn't look like a ${format.label} file, or it is damaged.")
        }
        return TarArchiveInputStream(decompressed)
    }

    override val items: List<ArchiveItem> = try {
        stream().use { tar ->
            val out = mutableListOf<ArchiveItem>()
            while (true) {
                val e = tar.nextEntry ?: break
                out += itemOf(out.size, e)
            }
            out
        }
    } catch (e: BadArchiveException) {
        throw e
    } catch (e: IOException) {
        if (ArchiveReaders.isMemoryLimit(e)) throw BadArchiveException(TOO_BIG)
        throw BadArchiveException("This ${format.label} file is damaged or wasn't fully downloaded.")
    }

    private fun itemOf(id: Int, e: TarArchiveEntry): ArchiveItem = ArchiveItem(
        id = id, rawName = e.name, path = ArchivePaths.clean(e.name),
        kind = when {
            e.isDirectory -> ItemKind.DIR
            e.isSymbolicLink || e.isLink -> ItemKind.LINK
            e.isFile -> ItemKind.FILE
            else -> ItemKind.LINK // devices, fifos: never written
        },
        size = if (e.isFile) e.size else 0,
        modified = runCatching { e.lastModifiedDate.time }.getOrDefault(0L),
    )

    override fun extract(wanted: (ArchiveItem) -> Boolean, sink: (ArchiveItem) -> OutputStream?) {
        stream().use { tar ->
            var index = 0
            while (true) {
                tar.nextEntry ?: break
                val item = items.getOrNull(index++) ?: break
                if (!item.isFile || !wanted(item)) continue
                val out = sink(item) ?: continue
                out.use { ArchiveReaders.copy(tar, it) }
            }
        }
    }

    override fun close() = Unit
}

/** A single compressed file (".gz", ".xz", ".bz2"): one entry named after the archive. */
private class SingleFileReader(private val file: File, override val format: ArchiveFormat) : ArchiveReader {
    override val items: List<ArchiveItem>

    init {
        val name = file.name.let { n ->
            val dot = n.lastIndexOf('.')
            if (dot > 0) n.substring(0, dot) else "$n.out"
        }
        items = listOf(ArchiveItem(0, name, ArchivePaths.clean(name), ItemKind.FILE, unpackedSize(), file.length(), file.lastModified()))
    }

    /** gzip keeps the size (mod 4 GB) in its last four bytes; xz has an index; bzip2 doesn't say. */
    private fun unpackedSize(): Long = runCatching {
        when (format) {
            ArchiveFormat.GZ -> RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < 18) -1L else {
                    raf.seek(raf.length() - 4)
                    val b = ByteArray(4)
                    raf.readFully(b)
                    (b[0].toLong() and 0xFF) or ((b[1].toLong() and 0xFF) shl 8) or
                        ((b[2].toLong() and 0xFF) shl 16) or ((b[3].toLong() and 0xFF) shl 24)
                }
            }
            ArchiveFormat.XZ -> SeekableXZInputStream(SeekableFileInputStream(file)).use { it.length() }
            else -> -1L
        }
    }.getOrDefault(-1L)

    override fun extract(wanted: (ArchiveItem) -> Boolean, sink: (ArchiveItem) -> OutputStream?) {
        val item = items[0]
        if (!wanted(item)) return
        val out = sink(item) ?: return
        val raw = BufferedInputStream(FileInputStream(file), 64 * 1024)
        val input: InputStream = try {
            when (format) {
                ArchiveFormat.GZ -> GzipCompressorInputStream(raw, true)
                ArchiveFormat.XZ -> XZCompressorInputStream(raw, true, ArchiveReaders.memoryLimitKb)
                else -> BZip2CompressorInputStream(raw, true)
            }
        } catch (e: IOException) {
            raw.close()
            out.close()
            throw BadArchiveException("This doesn't look like a ${format.label} file, or it is damaged.")
        }
        input.use { i -> out.use { ArchiveReaders.copy(i, it) } }
    }

    override fun close() = Unit
}
