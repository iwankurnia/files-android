package com.iwankurnia.files.feature.vault

import com.iwankurnia.files.feature.vault.data.VaultBackup
import com.iwankurnia.files.feature.vault.data.VaultEntry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Random

class VaultBackupTest {
    private val iterations = 1_000
    private val seg = 512

    private fun data(n: Int, seed: Long) = ByteArray(n).also { Random(seed).nextBytes(it) }

    private val contents = mapOf(
        "a" to data(0, 1),
        "b" to data(seg, 2),
        "c" to data(3 * seg + 77, 3),
    )
    private val entries = contents.map { (id, bytes) -> VaultEntry(id = id, displayName = "$id.bin", sizeBytes = bytes.size.toLong()) }

    private fun backup(password: String = "correct horse"): ByteArray {
        val out = ByteArrayOutputStream()
        VaultBackup.write(out, password.toCharArray(), entries, { ByteArrayInputStream(contents.getValue(it.id)) }, iterations = iterations, segmentSize = seg)
        return out.toByteArray()
    }

    private fun restore(bytes: ByteArray, password: String = "correct horse"): Map<String, ByteArray> {
        val got = LinkedHashMap<String, ByteArray>()
        VaultBackup.read(ByteArrayInputStream(bytes), password.toCharArray()) { e, input -> got[e.id] = input.readBytes() }
        return got
    }

    @Test fun `export then import gives back every entry and its bytes`() {
        val bytes = backup()
        assertEquals("FVBK", String(bytes.copyOfRange(0, 4), Charsets.US_ASCII))
        val got = restore(bytes)
        assertEquals(contents.keys.toList(), got.keys.toList())
        contents.forEach { (id, b) -> assertArrayEquals(id, b, got.getValue(id)) }
    }

    @Test fun `the manifest comes back too`() {
        val m = VaultBackup.read(ByteArrayInputStream(backup()), "correct horse".toCharArray()) { _, _ -> }
        assertEquals(entries, m.entries)
    }

    @Test fun `entries left unread are skipped cleanly`() {
        val got = mutableListOf<String>()
        VaultBackup.read(ByteArrayInputStream(backup()), "correct horse".toCharArray()) { e, input ->
            got += e.id
            if (e.id == "c") input.read(ByteArray(10))
        }
        assertEquals(listOf("a", "b", "c"), got)
    }

    @Test fun `an empty vault backs up and restores`() {
        val out = ByteArrayOutputStream()
        VaultBackup.write(out, "pw-12345".toCharArray(), emptyList(), { error("none") }, iterations = iterations, segmentSize = seg)
        val m = VaultBackup.read(ByteArrayInputStream(out.toByteArray()), "pw-12345".toCharArray()) { _, _ -> fail("no entries") }
        assertTrue(m.entries.isEmpty())
    }

    @Test fun `a wrong password says so`() {
        try {
            restore(backup(), password = "wrong horse")
            fail("expected a failure")
        } catch (_: VaultBackup.WrongPasswordException) {
        }
    }

    @Test fun `a flipped byte, a cut file or extra bytes are refused`() {
        val good = backup()
        val flipped = good.copyOf().also { it[it.size - 100] = (it[it.size - 100].toInt() xor 1).toByte() }
        expectIo { restore(flipped) }
        expectIo { restore(good.copyOf(good.size - (seg + 16))) }
        expectIo { restore(good.copyOf(good.size - 5)) }
        expectIo { restore(good + ByteArray(32)) }
    }

    @Test fun `a changed header is refused`() {
        val good = backup()
        // magic(4) version(1) kdf(1) iterations(4): lowering the iterations changes the key and the aad.
        val weaker = good.copyOf().also { ByteBuffer.wrap(it, 6, 4).putInt(iterations - 1) }
        expectIo { restore(weaker) }
        val absurd = good.copyOf().also { ByteBuffer.wrap(it, 6, 4).putInt(Int.MAX_VALUE) }
        expectIo { restore(absurd) }
        val notOurs = good.copyOf().also { it[0] = 'X'.code.toByte() }
        expectIo { restore(notOurs) }
    }

    @Test fun `content that does not match the manifest size is refused on export`() {
        val lying = listOf(VaultEntry(id = "b", displayName = "b.bin", sizeBytes = 10))
        expectIo {
            VaultBackup.write(ByteArrayOutputStream(), "pw-12345".toCharArray(), lying, { ByteArrayInputStream(ByteArray(20)) }, iterations = iterations)
        }
    }

    private fun expectIo(block: () -> Unit) {
        try {
            block()
            fail("expected an IOException")
        } catch (_: IOException) {
        }
    }
}
