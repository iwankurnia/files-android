package com.iwankurnia.files.feature.vault.data

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The segmented AES-256-GCM construction ("STREAM", as in Tink's streaming AEAD) shared by vault
 * files and locked backups. Content is cut into segments of `segmentSize` bytes and each one is
 * sealed on its own with
 *
 *   nonce(12) = prefix(7) | segmentIndex(4, big-endian) | lastSegment(1)
 *   aad       = the file's whole header
 *
 * so a dropped, reordered, truncated or appended segment fails authentication, memory use is one
 * segment, and any byte range can be read without decrypting the rest. Byte for byte the same as
 * Gallery's Hidden vault (Gallery 1.x VaultCrypto), so the two apps share one file format.
 */
internal object Segments {
    const val TAG_BYTES = 16
    const val TAG_BITS = 128
    const val NONCE = 12
    const val PREFIX = 7
    const val TRANSFORM = "AES/GCM/NoPadding"
    const val MAX_SEGMENT = 16 * 1024 * 1024

    fun nonce(prefix: ByteArray, index: Long, last: Boolean): ByteArray {
        if (index < 0 || index > Int.MAX_VALUE) throw IOException("Too many segments")
        return ByteBuffer.allocate(NONCE).put(prefix).putInt(index.toInt()).put(if (last) 1 else 0).array()
    }

    /** Reads until [len] bytes or the end of the stream; returns the count read. */
    fun readFully(input: InputStream, buf: ByteArray, off: Int = 0, len: Int = buf.size): Int {
        var n = 0
        while (n < len) {
            val r = input.read(buf, off + n, len - n)
            if (r < 0) break
            n += r
        }
        return n
    }
}

/**
 * Seals everything written to it into segments on [out]. [finish] seals the last segment (also
 * when nothing was written: an empty last segment, so an empty file still authenticates).
 * [finish] leaves [out] open; [close] finishes and closes it.
 */
class SegmentSealer(
    private val out: OutputStream,
    private val key: SecretKey,
    private val prefix: ByteArray,
    private val aad: ByteArray,
    private val segmentSize: Int,
) : OutputStream() {
    private val cipher = Cipher.getInstance(Segments.TRANSFORM)
    private val buf = ByteArray(segmentSize)
    private val sealed = ByteArray(segmentSize + Segments.TAG_BYTES)
    private var len = 0
    private var index = 0L
    private var finished = false

    /** Plaintext bytes written so far. */
    var plainBytes = 0L
        private set

    init {
        require(segmentSize in 1..Segments.MAX_SEGMENT) { "Bad segment size" }
        require(prefix.size == Segments.PREFIX) { "Bad nonce prefix" }
    }

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        check(!finished) { "Already finished" }
        var o = off
        var n = len
        while (n > 0) {
            // A full segment is sealed only once more data arrives: until then it may be the last.
            if (this.len == segmentSize) seal(last = false)
            val c = minOf(n, segmentSize - this.len)
            System.arraycopy(b, o, buf, this.len, c)
            this.len += c
            o += c
            n -= c
            plainBytes += c
        }
    }

    private fun seal(last: Boolean) {
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(Segments.TAG_BITS, Segments.nonce(prefix, index, last)))
        cipher.updateAAD(aad)
        val n = cipher.doFinal(buf, 0, len, sealed, 0)
        out.write(sealed, 0, n)
        index++
        len = 0
    }

    fun finish() {
        if (finished) return
        seal(last = true)
        finished = true
        out.flush()
    }

    override fun flush() = out.flush()

    override fun close() {
        try {
            finish()
        } finally {
            out.close()
        }
    }
}

/** Opens segments as the caller reads; every byte handed out has passed its segment's tag check. */
class SegmentOpener(
    private val src: InputStream,
    private val key: SecretKey,
    private val prefix: ByteArray,
    private val aad: ByteArray,
    private val segmentSize: Int,
) : InputStream() {
    private val cipher = Cipher.getInstance(Segments.TRANSFORM)
    private val chunk = ByteArray(segmentSize + Segments.TAG_BYTES)
    private val plain = ByteArray(segmentSize + Segments.TAG_BYTES)
    private var plainLen = 0
    private var lookahead = -1
    private var pos = 0
    private var index = 0L
    private var finished = false

    private fun fill(): Boolean {
        if (finished) return false
        val want = segmentSize + Segments.TAG_BYTES
        var n = 0
        if (lookahead >= 0) {
            chunk[0] = lookahead.toByte()
            n = 1
            lookahead = -1
        }
        n += Segments.readFully(src, chunk, n, want - n)
        var last = n < want
        if (!last) {
            // One byte more tells a full last segment from a full middle one.
            val b = src.read()
            if (b < 0) last = true else lookahead = b
        }
        if (n < Segments.TAG_BYTES) throw EOFException("The encrypted file is cut short")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(Segments.TAG_BITS, Segments.nonce(prefix, index, last)))
        cipher.updateAAD(aad)
        plainLen = cipher.doFinal(chunk, 0, n, plain, 0)
        pos = 0
        index++
        if (last) finished = true
        return true
    }

    override fun read(): Int {
        while (pos >= plainLen) if (!fill()) return -1
        return plain[pos++].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (pos >= plainLen) if (!fill()) return -1
        val n = minOf(len, plainLen - pos)
        System.arraycopy(plain, pos, b, off, n)
        pos += n
        return n
    }

    override fun available(): Int = plainLen - pos

    override fun close() = src.close()
}
