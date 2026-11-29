package com.iwankurnia.files.feature.vault.data

import kotlinx.serialization.Serializable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * A locked backup: the whole vault in one ".vault" file, sealed with a key derived from a password
 * the user chooses, so it can be kept on a NAS or a PC and restored on a new phone (the Keystore
 * key never leaves the phone, so plain vault files cannot be moved).
 *
 * Format (big-endian), see docs/VAULT_PROVIDER.md:
 *
 *   header := "FVBK" | version(1) = 1 | kdf(1) = 1 (PBKDF2-HMAC-SHA256) | iterations(4)
 *             | saltLength(1) = 16 | salt(16) | segmentSize(4) | noncePrefix(7)
 *   body   := the payload sealed with the same segmented AES-256-GCM as vault files
 *             (key = PBKDF2(password, salt, iterations, 256 bits), aad = header)
 *   payload := "FVBP" | manifestLength(4) | manifest (UTF-8 JSON) | each entry's content, in
 *              manifest order, exactly sizeBytes long
 *   manifest := {"version":1,"createdAt":<millis>,"entries":[<VaultEntry>…]}
 *
 * A wrong password fails on the first segment; a damaged, cut or extended file fails where it
 * differs. Nothing is trusted before its segment has been authenticated.
 */
object VaultBackup {
    const val EXTENSION = "vault"
    const val MIME = "application/octet-stream"
    const val DEFAULT_ITERATIONS = 600_000
    const val MIN_PASSWORD = 8
    private const val MAX_ITERATIONS = 10_000_000
    private const val SALT = 16
    private const val KDF_PBKDF2_SHA256: Byte = 1
    private const val VERSION: Byte = 1
    private const val MAX_MANIFEST = 64 * 1024 * 1024
    private val MAGIC = "FVBK".encodeToByteArray()
    private val PAYLOAD_MAGIC = "FVBP".encodeToByteArray()

    @Serializable
    data class Manifest(val version: Int = 1, val createdAt: Long = 0L, val entries: List<VaultEntry> = emptyList())

    /** The password does not open this file (or it is not a Files vault backup at all). */
    class WrongPasswordException : IOException("Wrong password, or this isn't a Files vault backup.")

    /**
     * Writes a backup of [entries] to [out] (left open). [open] gives each entry's plaintext;
     * [onProgress] gets the plaintext bytes written so far.
     */
    fun write(
        out: OutputStream,
        password: CharArray,
        entries: List<VaultEntry>,
        open: (VaultEntry) -> InputStream,
        iterations: Int = DEFAULT_ITERATIONS,
        segmentSize: Int = VaultCrypto.DEFAULT_SEGMENT,
        createdAt: Long = System.currentTimeMillis(),
        random: SecureRandom = SecureRandom(),
        onProgress: (Long) -> Unit = {},
    ) {
        require(password.isNotEmpty()) { "Empty password" }
        require(iterations in 1..MAX_ITERATIONS) { "Bad iteration count" }
        val salt = ByteArray(SALT).also(random::nextBytes)
        val prefix = ByteArray(Segments.PREFIX).also(random::nextBytes)
        val header = ByteBuffer.allocate(4 + 1 + 1 + 4 + 1 + SALT + 4 + Segments.PREFIX)
            .put(MAGIC).put(VERSION).put(KDF_PBKDF2_SHA256).putInt(iterations)
            .put(SALT.toByte()).put(salt).putInt(segmentSize).put(prefix)
            .array()
        out.write(header)
        val sealer = SegmentSealer(out, derive(password, salt, iterations), prefix, header, segmentSize)
        val data = DataOutputStream(sealer)
        val manifest = VaultIndexCodec.json.encodeToString(Manifest.serializer(), Manifest(createdAt = createdAt, entries = entries))
            .encodeToByteArray()
        data.write(PAYLOAD_MAGIC)
        data.writeInt(manifest.size)
        data.write(manifest)
        val buf = ByteArray(64 * 1024)
        var done = 0L
        for (e in entries) {
            var copied = 0L
            open(e).use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (copied + n > e.sizeBytes) throw IOException("${e.displayName} is bigger than the vault says")
                    data.write(buf, 0, n)
                    copied += n
                    done += n
                    onProgress(done)
                }
            }
            if (copied != e.sizeBytes) throw IOException("${e.displayName} is smaller than the vault says")
        }
        data.flush()
        sealer.finish()
    }

    /**
     * Reads a backup. [onEntry] gets each entry and a stream of exactly its content (whatever it
     * leaves unread is skipped). Returns the manifest after the whole file has been checked.
     */
    fun read(
        input: InputStream,
        password: CharArray,
        onEntry: (VaultEntry, InputStream) -> Unit,
    ): Manifest {
        val d = DataInputStream(input)
        val magic = ByteArray(4)
        try {
            d.readFully(magic)
        } catch (_: EOFException) {
            throw IOException("This file isn't a Files vault backup.")
        }
        if (!magic.contentEquals(MAGIC)) throw IOException("This file isn't a Files vault backup.")
        val version = d.readByte()
        if (version != VERSION) throw IOException("This backup was made by a newer version of Files.")
        val kdf = d.readByte()
        if (kdf != KDF_PBKDF2_SHA256) throw IOException("This backup uses a key method this version doesn't know.")
        val iterations = d.readInt()
        if (iterations !in 1..MAX_ITERATIONS) throw IOException("This backup's header is damaged.")
        val saltLen = d.readUnsignedByte()
        if (saltLen != SALT) throw IOException("This backup's header is damaged.")
        val salt = ByteArray(SALT).also { d.readFully(it) }
        val segmentSize = d.readInt()
        if (segmentSize !in 1..Segments.MAX_SEGMENT) throw IOException("This backup's header is damaged.")
        val prefix = ByteArray(Segments.PREFIX).also { d.readFully(it) }
        val header = ByteBuffer.allocate(4 + 1 + 1 + 4 + 1 + SALT + 4 + Segments.PREFIX)
            .put(MAGIC).put(version).put(kdf).putInt(iterations).put(SALT.toByte()).put(salt).putInt(segmentSize).put(prefix)
            .array()

        val plain = DataInputStream(SegmentOpener(input, derive(password, salt, iterations), prefix, header, segmentSize))
        val payloadMagic = ByteArray(4)
        try {
            plain.readFully(payloadMagic)
        } catch (_: AEADBadTagException) {
            throw WrongPasswordException()
        } catch (_: EOFException) {
            throw IOException("This backup is cut short.")
        }
        if (!payloadMagic.contentEquals(PAYLOAD_MAGIC)) throw IOException("This backup is damaged.")
        val manifest = try {
            val len = plain.readInt()
            if (len !in 0..MAX_MANIFEST) throw IOException("This backup is damaged.")
            val bytes = ByteArray(len).also { plain.readFully(it) }
            VaultIndexCodec.json.decodeFromString(Manifest.serializer(), bytes.decodeToString())
        } catch (e: AEADBadTagException) {
            throw IOException("This backup is damaged.", e)
        } catch (e: IllegalArgumentException) {
            throw IOException("This backup is damaged.", e)
        }
        try {
            for (e in manifest.entries) {
                if (e.sizeBytes < 0) throw IOException("This backup is damaged.")
                val part = BoundedInputStream(plain, e.sizeBytes)
                onEntry(e, part)
                part.drain()
            }
            if (plain.read() >= 0) throw IOException("This backup has extra data at the end.")
        } catch (e: AEADBadTagException) {
            throw IOException("This backup is damaged.", e)
        } catch (e: EOFException) {
            throw IOException("This backup is cut short.", e)
        }
        return manifest
    }

    private fun derive(password: CharArray, salt: ByteArray, iterations: Int): SecretKey {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        try {
            val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return SecretKeySpec(raw, "AES").also { raw.fill(0) }
        } finally {
            spec.clearPassword()
        }
    }

    /** Exactly [limit] bytes of [src]; running out early is an error (the backup is cut short). */
    private class BoundedInputStream(private val src: InputStream, private val limit: Long) : InputStream() {
        private var left = limit

        override fun read(): Int {
            if (left <= 0) return -1
            val b = src.read()
            if (b < 0) throw EOFException()
            left--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (left <= 0) return -1
            val n = src.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw EOFException()
            left -= n
            return n
        }

        override fun available(): Int = minOf(src.available().toLong(), left).toInt()

        fun drain() {
            val buf = ByteArray(64 * 1024)
            while (read(buf) >= 0) Unit
        }

        /** Never closes the backup stream under it. */
        override fun close() = Unit
    }
}
