package com.iwankurnia.files.feature.vault

import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.feature.vault.data.VaultCrypto
import com.iwankurnia.files.feature.vault.data.VaultException
import com.iwankurnia.files.feature.vault.data.VaultStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Random

/** The store on the JVM: temp folders stand in for shared storage, a JCE key for the Keystore. */
class VaultStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var storage: File
    private lateinit var vaultDir: File
    private lateinit var platform: FakePlatform
    private val key = SoftwareMasterKey()
    private val seg = 1024

    private class FakePlatform(val root: File) : VaultStore.Platform {
        val scanned = mutableListOf<String>()
        var free = Long.MAX_VALUE / 4
        var clock = 1_000_000L
        override fun mimeOf(name: String) = "application/octet-stream"
        override fun scan(paths: List<String>) { scanned += paths }
        override fun downloadsDir() = File(root, "Download").apply { mkdirs() }
        override fun primaryRoot() = root
        override fun now() = clock++
        override fun freeBytes(dir: File) = free
        override fun isSharedStorage(canonicalPath: String) = canonicalPath.startsWith(root.canonicalPath)
        override fun relativeFolderOf(absoluteFile: String): String {
            val folder = File(absoluteFile).parentFile ?: return ""
            val rel = folder.relativeTo(root).path.trim('/')
            return if (rel.isEmpty() || rel.startsWith("..")) "" else "$rel/"
        }
    }

    @Before fun setUp() {
        storage = tmp.newFolder("storage")
        vaultDir = tmp.newFolder("private", "vault")
        platform = FakePlatform(storage)
    }

    private fun newStore(dir: File = vaultDir, master: SoftwareMasterKey = key) =
        VaultStore(dir, VaultCrypto(master, segmentSize = seg), platform).also { it.ensureLoaded() }

    private fun bytes(n: Int, seed: Long = n.toLong()) = ByteArray(n).also { Random(seed).nextBytes(it) }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun file(path: String, content: ByteArray, modified: Long = 1_700_000_000_000L) =
        File(storage, path).apply { parentFile?.mkdirs(); writeBytes(content); setLastModified(modified) }

    private fun vaultFiles() = vaultDir.list()!!.filter { it != VaultStore.INDEX }.sorted()

    // ---- add, take out, remove ------------------------------------------------------------------

    @Test fun `add moves a file in, checks it and deletes the original`() {
        val content = bytes(5 * seg + 11)
        val original = file("DCIM/Camera/IMG_0912.jpg", content)
        val store = newStore()
        val e = store.add(original)
        assertFalse(original.exists())
        assertEquals(listOf(original.absolutePath), platform.scanned)
        assertEquals("IMG_0912.jpg", e.displayName)
        assertEquals(content.size.toLong(), e.sizeBytes)
        assertEquals(sha(content), e.sha256)
        assertEquals("DCIM/Camera/", e.relativePath)
        assertEquals(FileKind.IMAGE.name, e.kind)
        assertEquals(1_700_000_000_000L, e.modified)
        assertArrayEquals(content, store.openPlaintext(e.id).use { it.readBytes() })
        assertEquals(listOf("${e.id}.bin"), vaultFiles())
        // Nothing readable on disk.
        assertFalse(File(vaultDir, "${e.id}.bin").readBytes().toList().windowed(16).any { it == content.take(16) })
    }

    @Test fun `the index survives a restart`() {
        val e = newStore().add(file("Documents/a.txt", "hello".toByteArray()))
        val again = newStore()
        assertEquals(listOf(e), again.entries.value)
        assertArrayEquals("hello".toByteArray(), again.openPlaintext(e.id).use { it.readBytes() })
    }

    @Test fun `another key cannot read the index and sets it aside without deleting files`() {
        val e = newStore().add(file("a.txt", "x".toByteArray()))
        val other = newStore(master = SoftwareMasterKey())
        assertTrue(other.entries.value.isEmpty())
        assertTrue(File(vaultDir, "${e.id}.bin").exists())
        assertTrue(vaultDir.list()!!.any { it.startsWith("index.bin.broken-") })
    }

    @Test fun `take out puts it back with its name and time`() {
        val content = bytes(3000)
        val original = file("Documents/ID/Passport scan.pdf", content, modified = 1_650_000_000_000L)
        val store = newStore()
        val e = store.add(original)
        val back = store.takeOut(e.id)
        assertEquals(original.canonicalPath, back.canonicalPath)
        assertArrayEquals(content, back.readBytes())
        assertEquals(1_650_000_000_000L, back.lastModified())
        assertTrue(store.entries.value.isEmpty())
        assertTrue(vaultFiles().isEmpty())
        assertEquals(back.absolutePath, platform.scanned.last())
        assertTrue(back.parentFile!!.list()!!.none { it.endsWith(".vault-restore.tmp") })
    }

    @Test fun `a second take-out of the same item while one runs is refused`() {
        val content = bytes(5000)
        val store = newStore()
        val e = store.add(file("Download/clip.bin", content))
        var second: Throwable? = null
        val back = store.takeOut(e.id) { if (second == null) second = runCatching { store.takeOut(e.id) }.exceptionOrNull() }
        assertEquals("clip.bin is already being taken out.", second?.message)
        assertArrayEquals(content, back.readBytes())
        assertTrue(store.entries.value.isEmpty())
        assertTrue(back.parentFile!!.list()!!.none { it.endsWith(".vault-restore.tmp") })
    }

    @Test fun `take out on a name clash adds a number`() {
        val store = newStore()
        val e = store.add(file("Download/report.pdf", "one".toByteArray()))
        file("Download/report.pdf", "other".toByteArray())
        val back = store.takeOut(e.id)
        assertEquals("report (1).pdf", back.name)
        assertArrayEquals("one".toByteArray(), back.readBytes())
        assertArrayEquals("other".toByteArray(), File(storage, "Download/report.pdf").readBytes())
    }

    @Test fun `take out goes to Download when the folder is gone`() {
        val store = newStore()
        val e = store.add(file("Old/Gone/notes.txt", "n".toByteArray()))
        File(storage, "Old").deleteRecursively()
        val back = store.takeOut(e.id)
        assertEquals(File(storage, "Download/notes.txt").canonicalPath, back.canonicalPath)
    }

    @Test fun `remove deletes for good`() {
        val store = newStore()
        val e = store.add(file("a.bin", bytes(10)))
        assertTrue(store.remove(e.id))
        assertFalse(store.remove(e.id))
        assertTrue(store.entries.value.isEmpty())
        assertTrue(vaultFiles().isEmpty())
    }

    @Test fun `no space refuses before anything is written and keeps the original`() {
        val original = file("big.mp4", bytes(4000))
        val store = newStore()
        platform.free = 1_000
        try {
            store.add(original)
            fail("expected no space")
        } catch (e: VaultException) {
            assertEquals(VaultException.CODE_NO_SPACE, e.code)
            assertEquals("Not enough space on the phone.", e.message)
        }
        assertTrue(original.exists())
        assertTrue(vaultFiles().isEmpty())
        assertTrue(store.entries.value.isEmpty())
    }

    // ---- verify after write ---------------------------------------------------------------------

    @Test fun `a copy damaged after writing is caught by the read-back and nothing is kept`() {
        val original = file("doc.pdf", bytes(4 * seg))
        val store = newStore()
        store.afterWriteForTest = { f ->
            RandomAccessFile(f, "rw").use { raf ->
                raf.seek(raf.length() - 40)
                val b = raf.read()
                raf.seek(raf.length() - 40)
                raf.write(b xor 0x01)
            }
        }
        try {
            store.add(original)
            fail("expected the check to fail")
        } catch (_: Exception) {
        }
        assertTrue(original.exists())
        assertTrue(vaultFiles().isEmpty())
        assertTrue(store.entries.value.isEmpty())
    }

    @Test fun `addStream returns the read-back size and SHA-256 of the plaintext`() {
        val content = bytes(7 * seg + 5)
        val store = newStore()
        val r = store.addStream(ByteArrayInputStream(content), VaultStore.Incoming(name = "clip.mp4", isVideo = true))
        assertFalse(r.existing)
        assertEquals(content.size.toLong(), r.entry.sizeBytes)
        assertEquals(sha(content), r.entry.sha256)
        assertEquals(64, r.entry.sha256.length)
        assertArrayEquals(content, store.openPlaintext(r.entry.id).use { it.readBytes() })
    }

    @Test fun `addStream refuses content that differs from what the client expected, keeping nothing`() {
        val content = bytes(2000)
        val store = newStore()
        for (meta in listOf(
            VaultStore.Incoming(name = "a.jpg", expectedSize = 1999L),
            VaultStore.Incoming(name = "a.jpg", expectedSha256 = sha(bytes(2000, seed = 99))),
        )) {
            try {
                store.addStream(ByteArrayInputStream(content), meta)
                fail("expected a mismatch")
            } catch (e: VaultException) {
                assertEquals(VaultException.CODE_MISMATCH, e.code)
            }
        }
        assertTrue(vaultFiles().isEmpty())
        assertTrue(store.entries.value.isEmpty())
        // Upper-case hex from the client is fine.
        val ok = store.addStream(ByteArrayInputStream(content), VaultStore.Incoming(name = "a.jpg", expectedSize = 2000L, expectedSha256 = sha(content).uppercase()))
        assertEquals(sha(content), ok.entry.sha256)
    }

    @Test fun `a stream that fails half-way leaves nothing behind`() {
        val store = newStore()
        val failing = object : InputStream() {
            var n = 0
            override fun read(): Int = if (n++ < 3000) 7 else throw IOException("writer died")
        }
        try {
            store.addStream(failing, VaultStore.Incoming(name = "x.jpg"))
            fail("expected a failure")
        } catch (_: IOException) {
        }
        assertTrue(vaultFiles().isEmpty())
        assertTrue(store.entries.value.isEmpty())
    }

    // ---- idempotent client key ------------------------------------------------------------------

    @Test fun `a retry with the same client key returns the earlier item`() {
        val content = bytes(3 * seg)
        val store = newStore()
        val first = store.addStream(ByteArrayInputStream(content), VaultStore.Incoming(name = "IMG.jpg", clientKey = "gallery:42"))
        assertFalse(first.existing)
        assertEquals("gallery:42", first.entry.clientKey)
        val again = store.addStream(ByteArrayInputStream(content), VaultStore.Incoming(name = "IMG.jpg", clientKey = "gallery:42"))
        assertTrue(again.existing)
        assertEquals(first.entry.id, again.entry.id)
        assertEquals(first.entry.sha256, again.entry.sha256)
        assertEquals(1, store.entries.value.size)
        assertEquals(listOf("${first.entry.id}.bin"), vaultFiles())
    }

    @Test fun `a retry that names size and SHA-256 is answered without reading the stream`() {
        val content = bytes(1500)
        val store = newStore()
        val first = store.addStream(ByteArrayInputStream(content), VaultStore.Incoming(name = "a.jpg", clientKey = "gallery:7"))
        val untouchable = object : InputStream() {
            override fun read(): Int = throw AssertionError("must not be read")
        }
        val again = store.addStream(
            untouchable,
            VaultStore.Incoming(name = "a.jpg", clientKey = "gallery:7", expectedSize = content.size.toLong(), expectedSha256 = sha(content)),
        )
        assertTrue(again.existing)
        assertEquals(first.entry.id, again.entry.id)
    }

    @Test fun `the same client key with other content is a conflict and keeps the first`() {
        val store = newStore()
        val first = store.addStream(ByteArrayInputStream(bytes(800, 1)), VaultStore.Incoming(name = "a.jpg", clientKey = "gallery:9"))
        try {
            store.addStream(ByteArrayInputStream(bytes(800, 2)), VaultStore.Incoming(name = "a.jpg", clientKey = "gallery:9"))
            fail("expected a conflict")
        } catch (e: VaultException) {
            assertEquals(VaultException.CODE_KEY_CONFLICT, e.code)
            assertEquals(first.entry.id, e.existingId)
        }
        assertEquals(listOf(first.entry), store.entries.value)
        assertEquals(listOf("${first.entry.id}.bin"), vaultFiles())
    }

    @Test fun `different client keys are different items`() {
        val content = bytes(100)
        val store = newStore()
        val a = store.addStream(ByteArrayInputStream(content), VaultStore.Incoming(name = "a.jpg", clientKey = "gallery:1"))
        val b = store.addStream(ByteArrayInputStream(content), VaultStore.Incoming(name = "a.jpg", clientKey = "gallery:2"))
        assertNotEquals(a.entry.id, b.entry.id)
        assertEquals(2, store.entries.value.size)
    }

    // ---- start-up clean-up ------------------------------------------------------------------------

    @Test fun `interrupted adds are cleaned up when the vault starts`() {
        val kept = newStore().add(file("keep.txt", "k".toByteArray()))
        File(vaultDir, "0b4f0c1e-1111-4111-8111-111111111111.bin").writeBytes(bytes(50)) // renamed but never recorded
        File(vaultDir, "0b4f0c1e-2222-4222-8222-222222222222.bin.tmp").writeBytes(bytes(50)) // still being written
        File(vaultDir, "index.bin.tmp").writeBytes(bytes(10))
        newStore()
        assertEquals(listOf("${kept.id}.bin"), vaultFiles())
    }

    // ---- locked backup through the store --------------------------------------------------------

    @Test fun `a backup restores into a vault with another key and a second restore skips`() {
        val a = newStore()
        val photo = bytes(2 * seg + 3, 5)
        a.add(file("DCIM/x.jpg", photo))
        a.addStream(ByteArrayInputStream(bytes(10, 6)), VaultStore.Incoming(name = "y.txt", clientKey = "gallery:y"))
        val out = ByteArrayOutputStream()
        assertEquals(2, a.exportBackup(out, "pass-word-1".toCharArray(), iterations = 1_000))

        val otherDir = tmp.newFolder("other", "vault")
        val b = newStore(dir = otherDir, master = SoftwareMasterKey())
        val r = b.importBackup(ByteArrayInputStream(out.toByteArray()), "pass-word-1".toCharArray())
        assertEquals(2, r.added)
        assertEquals(a.entries.value.map { it.id }.toSet(), b.entries.value.map { it.id }.toSet())
        val x = b.entries.value.single { it.displayName == "x.jpg" }
        assertArrayEquals(photo, b.openPlaintext(x.id).use { it.readBytes() })
        assertEquals(sha(photo), x.sha256)
        assertEquals("gallery:y", b.entries.value.single { it.displayName == "y.txt" }.clientKey)

        val again = b.importBackup(ByteArrayInputStream(out.toByteArray()), "pass-word-1".toCharArray())
        assertEquals(0, again.added)
        assertEquals(2, again.skipped)
    }

    @Test fun `a damaged backup restores nothing`() {
        val a = newStore()
        a.add(file("one.bin", bytes(3 * seg, 1)))
        a.add(file("two.bin", bytes(3 * seg, 2)))
        val out = ByteArrayOutputStream()
        a.exportBackup(out, "pass-word-1".toCharArray(), iterations = 1_000)
        val damaged = out.toByteArray().also { it[it.size - 30] = (it[it.size - 30].toInt() xor 1).toByte() }
        val otherDir = tmp.newFolder("other2", "vault")
        val b = newStore(dir = otherDir, master = SoftwareMasterKey())
        try {
            b.importBackup(ByteArrayInputStream(damaged), "pass-word-1".toCharArray())
            fail("expected a failure")
        } catch (_: IOException) {
        }
        assertTrue(b.entries.value.isEmpty())
        assertTrue(otherDir.list()!!.none { it.endsWith(".bin") && it != VaultStore.INDEX })
    }
}
