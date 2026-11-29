package com.iwankurnia.files.feature.vault

import com.iwankurnia.files.core.data.RandomReaderInputStream
import com.iwankurnia.files.feature.vault.data.VaultCrypto
import com.iwankurnia.files.feature.vault.data.VaultMasterKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Random
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Round trips with a plain JCE AES-256 key standing in for the Keystore key. */
class VaultCryptoTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val master = newKey()
    private val seg = 1024
    private val crypto = VaultCrypto({ master }, segmentSize = seg)

    private fun data(n: Int) = ByteArray(n).also { Random(n.toLong() + 7).nextBytes(it) }

    private fun encrypt(plain: ByteArray, c: VaultCrypto = crypto): ByteArray {
        val out = ByteArrayOutputStream()
        assertEquals(plain.size.toLong(), c.encrypt(ByteArrayInputStream(plain), out))
        return out.toByteArray()
    }

    private fun headerLength(enc: ByteArray) = VaultCrypto.readHeader(ByteArrayInputStream(enc)).bytes.size

    @Test fun `round trip at every segment boundary`() {
        for (n in listOf(0, 1, seg - 1, seg, seg + 1, 2 * seg, 3 * seg + 17)) {
            val plain = data(n)
            val enc = encrypt(plain)
            val header = VaultCrypto.readHeader(ByteArrayInputStream(enc))
            assertEquals("length for $n", VaultCrypto.expectedFileLength(n.toLong(), header), enc.size.toLong())
            assertArrayEquals("content for $n", plain, crypto.decrypt(ByteArrayInputStream(enc)).readBytes())
        }
    }

    @Test fun `header is Gallery's GVLT version 1 with the segment size`() {
        val enc = encrypt(data(10))
        assertEquals("GVLT", String(enc.copyOfRange(0, 4), Charsets.US_ASCII))
        assertEquals(1, enc[4].toInt())
        assertEquals(seg, ByteBuffer.wrap(enc, 5, 4).int)
    }

    @Test fun `streams large content one small read at a time`() {
        val plain = data(50 * seg + 3)
        val stream = crypto.decrypt(ByteArrayInputStream(encrypt(plain)))
        val out = ByteArrayOutputStream()
        val buf = ByteArray(97)
        while (true) {
            val r = stream.read(buf)
            if (r < 0) break
            out.write(buf, 0, r)
        }
        assertArrayEquals(plain, out.toByteArray())
    }

    @Test fun `each file gets fresh keys so equal plaintext encrypts differently`() {
        val plain = data(300)
        assertFalse(encrypt(plain).contentEquals(encrypt(plain)))
    }

    @Test fun `a flipped byte fails authentication`() {
        val enc = encrypt(data(3 * seg))
        enc[enc.size - seg / 2] = (enc[enc.size - seg / 2].toInt() xor 1).toByte()
        expectFailure { crypto.decrypt(ByteArrayInputStream(enc)).readBytes() }
    }

    @Test fun `dropping the last segment is detected`() {
        val enc = encrypt(data(3 * seg))
        val cut = enc.copyOf(enc.size - (seg + VaultCrypto.TAG_BYTES))
        expectFailure { crypto.decrypt(ByteArrayInputStream(cut)).readBytes() }
    }

    @Test fun `cutting inside a segment is detected`() {
        val enc = encrypt(data(3 * seg + 100))
        expectFailure { crypto.decrypt(ByteArrayInputStream(enc.copyOf(enc.size - 50))).readBytes() }
    }

    @Test fun `swapping two segments is detected`() {
        val enc = encrypt(data(3 * seg))
        val h = headerLength(enc)
        val c = seg + VaultCrypto.TAG_BYTES
        val swapped = enc.copyOf()
        System.arraycopy(enc, h, swapped, h + c, c)
        System.arraycopy(enc, h + c, swapped, h, c)
        expectFailure { crypto.decrypt(ByteArrayInputStream(swapped)).readBytes() }
        val f = tmp.newFile("swapped.bin").apply { writeBytes(swapped) }
        crypto.openRandom(f).use { r -> expectFailure { r.read(0, ByteArray(10), 0, 10) } }
    }

    @Test fun `appending bytes is detected`() {
        val enc = encrypt(data(seg))
        expectFailure { crypto.decrypt(ByteArrayInputStream(enc + ByteArray(40))).readBytes() }
    }

    @Test fun `another master key cannot read it`() {
        val enc = encrypt(data(10))
        expectFailure { VaultCrypto({ newKey() }, seg).decrypt(ByteArrayInputStream(enc)).readBytes() }
    }

    @Test fun `wrapped data key round trips and rejects tampering`() {
        val dataKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val wrapped = crypto.wrapKey(dataKey)
        assertEquals(12 + 32 + 16, wrapped.size)
        assertArrayEquals(dataKey, crypto.unwrapKey(wrapped).encoded)
        val bad = wrapped.copyOf().also { it[20] = (it[20].toInt() xor 0x40).toByte() }
        expectFailure { VaultCrypto({ master }, seg).unwrapKey(bad) }
        expectFailure { VaultCrypto({ newKey() }, seg).unwrapKey(wrapped) }
    }

    @Test fun `a tampered wrapped key in the header fails`() {
        val enc = encrypt(data(100))
        // magic(4) version(1) segment(4) length(2), then the wrapped key: flip a byte of its ciphertext.
        enc[11 + 14] = (enc[11 + 14].toInt() xor 1).toByte()
        expectFailure { VaultCrypto({ master }, seg).decrypt(ByteArrayInputStream(enc)).readBytes() }
    }

    @Test fun `changing the header's segment size fails`() {
        val enc = encrypt(data(5 * seg))
        ByteBuffer.wrap(enc, 5, 4).putInt(seg * 2)
        expectFailure { crypto.decrypt(ByteArrayInputStream(enc)).readBytes() }
    }

    @Test fun `random access reads match the plaintext across segment boundaries`() {
        val plain = data(5 * seg + 300)
        val f = tmp.newFile("x.bin").apply { writeBytes(encrypt(plain)) }
        crypto.openRandom(f).use { r ->
            assertEquals(plain.size.toLong(), r.length)
            for (pos in listOf(0, 1, seg - 3, seg - 1, seg, 2 * seg - 10, 3 * seg + 5, plain.size - 10)) {
                val buf = ByteArray(seg + 64)
                val got = r.readFully(pos.toLong(), buf)
                val want = minOf(buf.size, plain.size - pos)
                assertEquals("count at $pos", want, got)
                assertArrayEquals("bytes at $pos", plain.copyOfRange(pos, pos + want), buf.copyOf(want))
            }
            // A single read stops at the end of its segment.
            assertEquals(3, r.read((seg - 3).toLong(), ByteArray(64), 0, 64))
            assertEquals(-1, r.read(plain.size.toLong(), ByteArray(4), 0, 4))
            // Reading backwards (seeking) works too.
            val back = ByteArray(16)
            assertEquals(16, r.readFully(10, back))
            assertArrayEquals(plain.copyOfRange(10, 26), back)
            // Core's stream adapter over it reads everything.
            assertArrayEquals(plain, RandomReaderInputStream(r).readBytes())
        }
    }

    @Test fun `random access to an empty file`() {
        val f = tmp.newFile("empty.bin").apply { writeBytes(encrypt(ByteArray(0))) }
        crypto.openRandom(f).use { r ->
            assertEquals(0L, r.length)
            assertEquals(-1, r.read(0, ByteArray(4), 0, 4))
        }
    }

    @Test fun `byte helpers round trip`() {
        val text = "{\"entries\":[]}".encodeToByteArray()
        assertArrayEquals(text, crypto.decryptBytes(crypto.encryptBytes(text)))
    }

    @Test fun `a file written the way Gallery writes it opens here`() {
        for (n in listOf(0, 5, seg, 2 * seg + 9)) {
            val plain = data(n)
            val enc = galleryEncrypt(master, plain, seg)
            assertArrayEquals(plain, crypto.decrypt(ByteArrayInputStream(enc)).readBytes())
            val f = tmp.newFile("g$n.bin").apply { writeBytes(enc) }
            crypto.openRandom(f).use { r -> assertArrayEquals(plain, RandomReaderInputStream(r).readBytes()) }
            assertEquals(enc.size, encrypt(plain).size)
        }
    }

    /** Gallery 1.x VaultCrypto.encrypt, written out independently, to pin the shared format. */
    private fun galleryEncrypt(master: SecretKey, plain: ByteArray, segmentSize: Int): ByteArray {
        val rnd = SecureRandom()
        val dataKey = ByteArray(32).also(rnd::nextBytes)
        val wrap = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, master) }
        val wrapped = wrap.iv + wrap.doFinal(dataKey)
        val prefix = ByteArray(7).also(rnd::nextBytes)
        val header = ByteBuffer.allocate(4 + 1 + 4 + 2 + wrapped.size + 7)
            .put("GVLT".toByteArray()).put(1).putInt(segmentSize).putShort(wrapped.size.toShort()).put(wrapped).put(prefix).array()
        val out = ByteArrayOutputStream().apply { write(header) }
        val key = SecretKeySpec(dataKey, "AES")
        var index = 0
        var off = 0
        while (true) {
            val len = minOf(segmentSize, plain.size - off)
            val last = off + len >= plain.size
            val nonce = ByteBuffer.allocate(12).put(prefix).putInt(index).put(if (last) 1 else 0).array()
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce)); updateAAD(header) }
            out.write(c.doFinal(plain, off, len))
            if (last) break
            off += len
            index++
        }
        return out.toByteArray()
    }

    private fun expectFailure(block: () -> Unit) {
        try {
            block()
            fail("expected a failure")
        } catch (_: Exception) {
        }
    }
}

/** A master key that is just a JCE key (what the tests use in place of the Keystore). */
internal class SoftwareMasterKey(private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()) : VaultMasterKey {
    override fun key(): SecretKey = key
}
