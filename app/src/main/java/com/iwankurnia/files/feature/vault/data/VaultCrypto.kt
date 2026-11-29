package com.iwankurnia.files.feature.vault.data

import com.iwankurnia.files.core.data.RandomReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The vault's master key. On the phone it lives in the Android Keystore ([KeystoreMasterKey]);
 * JVM tests pass a plain JCE key.
 */
fun interface VaultMasterKey {
    fun key(): SecretKey
}

/**
 * File encryption for the vault, ported from Gallery's Hidden vault so both apps read and write the
 * same files. Pure JVM (no Android types).
 *
 * Every file gets its own random 256-bit data key, wrapped (AES-GCM) by the master key, and the
 * content is sealed in segments (see [Segments]). One AES-GCM pass through CipherOutputStream
 * would not do: Android's GCM ciphers hold the whole message until doFinal, so a 2 GB video would
 * not fit in memory.
 *
 * File layout (big-endian):
 *   "GVLT" | version(1) = 1 | segmentSize(4) | wrappedKeyLength(2) | wrappedKey | noncePrefix(7) | segments
 * where wrappedKey = iv(12) | AES-GCM(master, dataKey)(32 + 16 tag) and each segment = ciphertext | tag(16).
 */
class VaultCrypto(
    private val masterKey: VaultMasterKey,
    val segmentSize: Int = DEFAULT_SEGMENT,
    private val random: SecureRandom = SecureRandom(),
) {
    private val keyCache = ConcurrentHashMap<String, SecretKey>()

    /** Forgets the unwrapped data keys kept for speed (called when the vault locks). */
    fun clearKeyCache() = keyCache.clear()

    /** Encrypts [input] to [output] (header + segments). Returns the number of plaintext bytes. */
    fun encrypt(input: InputStream, output: OutputStream): Long {
        val dataKeyBytes = ByteArray(32).also(random::nextBytes)
        val dataKey = SecretKeySpec(dataKeyBytes, "AES")
        val prefix = ByteArray(Segments.PREFIX).also(random::nextBytes)
        val header = writeHeader(segmentSize, wrapKey(dataKeyBytes), prefix)
        dataKeyBytes.fill(0)
        output.write(header)
        val sealer = SegmentSealer(output, dataKey, prefix, header, segmentSize)
        val buf = ByteArray(COPY_BUFFER)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (n > 0) sealer.write(buf, 0, n)
        }
        sealer.finish()
        return sealer.plainBytes
    }

    /** A stream of the plaintext of an encrypted file; reads one segment at a time. */
    fun decrypt(input: InputStream): InputStream {
        val h = readHeader(input)
        return SegmentOpener(input, unwrapKey(h.wrappedKey), h.prefix, h.bytes, h.segmentSize)
    }

    /** Random access to the plaintext of an encrypted file (viewers, video playback, the provider). */
    fun openRandom(file: File): VaultRandomReader {
        val raf = RandomAccessFile(file, "r")
        try {
            val h = readHeader(RafInputStream(raf))
            return VaultRandomReader(raf, unwrapKey(h.wrappedKey), h)
        } catch (e: Exception) {
            raf.close()
            throw e
        }
    }

    fun encryptBytes(plain: ByteArray): ByteArray =
        ByteArrayOutputStream(plain.size + 128).also { encrypt(ByteArrayInputStream(plain), it) }.toByteArray()

    fun decryptBytes(data: ByteArray): ByteArray = decrypt(ByteArrayInputStream(data)).use { it.readBytes() }

    /** Wraps a data key with the master key: iv(12) | ciphertext+tag. */
    internal fun wrapKey(dataKey: ByteArray): ByteArray {
        val c = Cipher.getInstance(Segments.TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, masterKey.key())
        val iv = c.iv
        if (iv == null || iv.size != Segments.NONCE) throw IOException("Unexpected IV size ${iv?.size}")
        return iv + c.doFinal(dataKey)
    }

    internal fun unwrapKey(wrapped: ByteArray): SecretKey {
        if (wrapped.size <= Segments.NONCE + Segments.TAG_BYTES) throw IOException("Bad wrapped key")
        val cacheKey = Base64.getEncoder().encodeToString(wrapped)
        keyCache[cacheKey]?.let { return it }
        val c = Cipher.getInstance(Segments.TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, masterKey.key(), GCMParameterSpec(Segments.TAG_BITS, wrapped, 0, Segments.NONCE))
        val raw = c.doFinal(wrapped, Segments.NONCE, wrapped.size - Segments.NONCE)
        if (raw.size != 32) throw IOException("Bad data key")
        val key = SecretKeySpec(raw, "AES")
        raw.fill(0)
        keyCache[cacheKey] = key
        return key
    }

    class Header(val segmentSize: Int, val wrappedKey: ByteArray, val prefix: ByteArray, val bytes: ByteArray)

    companion object {
        const val DEFAULT_SEGMENT = 64 * 1024
        const val TAG_BYTES = Segments.TAG_BYTES
        private const val COPY_BUFFER = 64 * 1024
        private const val MAX_WRAPPED = 4096
        private val MAGIC = byteArrayOf('G'.code.toByte(), 'V'.code.toByte(), 'L'.code.toByte(), 'T'.code.toByte())
        private const val VERSION: Byte = 1

        /** Size the encrypted file must have for [plainBytes] of content under [header]. */
        fun expectedFileLength(plainBytes: Long, header: Header): Long {
            val seg = header.segmentSize
            val segments = if (plainBytes == 0L) 1L else (plainBytes + seg - 1) / seg
            return header.bytes.size + plainBytes + segments * TAG_BYTES
        }

        private fun writeHeader(segmentSize: Int, wrapped: ByteArray, prefix: ByteArray): ByteArray =
            ByteBuffer.allocate(4 + 1 + 4 + 2 + wrapped.size + prefix.size)
                .put(MAGIC).put(VERSION).putInt(segmentSize).putShort(wrapped.size.toShort()).put(wrapped).put(prefix)
                .array()

        /** Reads and checks a vault file's header (not the wrapped key: that needs the master key). */
        fun readHeader(input: InputStream): Header {
            val d = DataInputStream(input)
            val magic = ByteArray(4).also { d.readFully(it) }
            if (!magic.contentEquals(MAGIC)) throw IOException("Not a vault file")
            val version = d.readByte()
            if (version != VERSION) throw IOException("Unknown vault file version $version")
            val seg = d.readInt()
            if (seg <= 0 || seg > Segments.MAX_SEGMENT) throw IOException("Bad segment size")
            val wrappedLen = d.readUnsignedShort()
            if (wrappedLen == 0 || wrappedLen > MAX_WRAPPED) throw IOException("Bad wrapped key length")
            val wrapped = ByteArray(wrappedLen).also { d.readFully(it) }
            val prefix = ByteArray(Segments.PREFIX).also { d.readFully(it) }
            return Header(seg, wrapped, prefix, writeHeader(seg, wrapped, prefix))
        }
    }
}

/**
 * Random-access plaintext reader over an encrypted vault file; caches the last opened segment.
 * Implements core's [RandomReader], so viewers and the provider can seek.
 */
class VaultRandomReader internal constructor(
    private val raf: RandomAccessFile,
    private val key: SecretKey,
    private val header: VaultCrypto.Header,
) : RandomReader {
    private val seg = header.segmentSize
    private val cipherSeg = seg + Segments.TAG_BYTES
    private val fileLength = raf.length()
    private val body = fileLength - header.bytes.size
    private val segments: Long

    /** Plaintext length in bytes. */
    override val length: Long

    init {
        if (body < Segments.TAG_BYTES) throw IOException("The encrypted file is cut short")
        segments = (body + cipherSeg - 1) / cipherSeg
        length = (body - segments * Segments.TAG_BYTES).coerceAtLeast(0)
    }

    private val cipher = Cipher.getInstance(Segments.TRANSFORM)
    private val buf = ByteArray(cipherSeg)
    private val cached = ByteArray(cipherSeg)
    private var cachedLen = 0
    private var cachedIndex = -1L

    /** Copies up to [len] bytes from [position] (at most to the end of that segment); -1 at the end. */
    @Synchronized
    override fun read(position: Long, buffer: ByteArray, offset: Int, len: Int): Int {
        if (position < 0) throw IOException("Negative position")
        if (len <= 0) return 0
        if (position >= length) return -1
        val idx = position / seg
        load(idx)
        val inSeg = (position - idx * seg).toInt()
        val n = minOf(len, cachedLen - inSeg)
        if (n <= 0) return -1
        System.arraycopy(cached, inSeg, buffer, offset, n)
        return n
    }

    /** Fills [buffer] from [position] as far as the content goes; returns the count. */
    fun readFully(position: Long, buffer: ByteArray, offset: Int = 0, len: Int = buffer.size): Int {
        var got = 0
        while (got < len) {
            val n = read(position + got, buffer, offset + got, len - got)
            if (n <= 0) break
            got += n
        }
        return got
    }

    private fun load(idx: Long) {
        if (idx == cachedIndex) return
        val start = header.bytes.size + idx * cipherSeg
        val n = minOf(cipherSeg.toLong(), fileLength - start).toInt()
        raf.seek(start)
        raf.readFully(buf, 0, n)
        val last = idx == segments - 1
        cachedIndex = -1L
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(Segments.TAG_BITS, Segments.nonce(header.prefix, idx, last)))
        cipher.updateAAD(header.bytes)
        cachedLen = cipher.doFinal(buf, 0, n, cached, 0)
        cachedIndex = idx
    }

    @Synchronized
    override fun close() = raf.close()
}

private class RafInputStream(private val raf: RandomAccessFile) : InputStream() {
    override fun read(): Int = raf.read()
    override fun read(b: ByteArray, off: Int, len: Int): Int = raf.read(b, off, len)
}
