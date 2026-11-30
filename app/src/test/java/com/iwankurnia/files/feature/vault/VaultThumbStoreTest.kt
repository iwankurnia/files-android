package com.iwankurnia.files.feature.vault

import com.iwankurnia.files.feature.vault.data.VaultCrypto
import com.iwankurnia.files.feature.vault.data.VaultEntry
import com.iwankurnia.files.feature.vault.data.VaultStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Random

/** Encrypted thumbnails stored next to vault items (VaultStore.readThumb / writeThumb). */
class VaultThumbStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var storage: File
    private lateinit var vaultDir: File
    private val key = SoftwareMasterKey()

    private inner class FakePlatform : VaultStore.Platform {
        override fun mimeOf(name: String) = "image/jpeg"
        override fun scan(paths: List<String>) = Unit
        override fun downloadsDir() = File(storage, "Download").apply { mkdirs() }
        override fun primaryRoot() = storage
        override fun isSharedStorage(canonicalPath: String) = canonicalPath.startsWith(storage.canonicalPath)
    }

    @Before fun setUp() {
        storage = tmp.newFolder("storage")
        vaultDir = tmp.newFolder("private", "vault")
    }

    private fun newStore() = VaultStore(vaultDir, VaultCrypto(key, segmentSize = 1024), FakePlatform()).also { it.ensureLoaded() }

    private fun bytes(n: Int, seed: Long = n.toLong()) = ByteArray(n).also { Random(seed).nextBytes(it) }

    private fun addPhoto(store: VaultStore, name: String = "IMG_1.jpg"): VaultEntry =
        store.addStream(ByteArrayInputStream(bytes(5000)), VaultStore.Incoming(name = name)).entry

    private val jpeg = bytes(3000, seed = 7)

    @Test fun `a thumbnail is stored encrypted and reads back`() {
        val store = newStore()
        val e = addPhoto(store)
        assertNull(store.readThumb(e.id))
        assertTrue(store.writeThumb(e.id, jpeg))
        assertArrayEquals(jpeg, store.readThumb(e.id))
        val onDisk = File(vaultDir, "${e.id}.thumb").readBytes()
        assertFalse("plaintext on disk", onDisk.toList().windowed(16).any { it == jpeg.take(16) })
        // A fresh store (another process, after a restart) reads the same thumbnail.
        assertArrayEquals(jpeg, newStore().readThumb(e.id))
    }

    @Test fun `no thumbnail for an item that isn't in the vault`() {
        val store = newStore()
        assertFalse(store.writeThumb("3f2b2c1e-0000-4000-8000-000000000000", jpeg))
        assertNull(store.readThumb("3f2b2c1e-0000-4000-8000-000000000000"))
        assertFalse(vaultDir.list()!!.any { it.endsWith(".thumb") })
    }

    @Test fun `remove and take out delete the thumbnail too`() {
        val store = newStore()
        val a = addPhoto(store, "a.jpg")
        val b = addPhoto(store, "b.jpg")
        store.writeThumb(a.id, jpeg)
        store.writeThumb(b.id, jpeg)
        store.remove(a.id)
        store.takeOut(b.id)
        assertFalse(File(vaultDir, "${a.id}.thumb").exists())
        assertFalse(File(vaultDir, "${b.id}.thumb").exists())
    }

    @Test fun `a damaged thumbnail is dropped so it gets made again`() {
        val store = newStore()
        val e = addPhoto(store)
        store.writeThumb(e.id, jpeg)
        val f = File(vaultDir, "${e.id}.thumb")
        val damaged = f.readBytes().also { it[it.size - 5] = (it[it.size - 5].toInt() xor 0x40).toByte() }
        f.writeBytes(damaged)
        assertNull(store.readThumb(e.id))
        assertFalse(f.exists())
        assertTrue(store.writeThumb(e.id, jpeg))
        assertArrayEquals(jpeg, store.readThumb(e.id))
    }

    @Test fun `thumbnails of items no longer listed are cleaned up on start`() {
        val store = newStore()
        val e = addPhoto(store)
        store.writeThumb(e.id, jpeg)
        val orphan = File(vaultDir, "0a0b0c0d-0000-4000-8000-000000000000.thumb").apply { writeBytes(bytes(100)) }
        val leftover = File(vaultDir, "${e.id}.thumb.tmp").apply { writeBytes(bytes(100)) }
        newStore()
        assertFalse(orphan.exists())
        assertFalse(leftover.exists())
        assertTrue(File(vaultDir, "${e.id}.thumb").exists())
    }

    @Test fun `new items are announced for thumbnails, retries are not`() {
        val store = newStore()
        val announced = mutableListOf<String>()
        store.onAdded = { announced += it.id }
        val content = bytes(4000, seed = 3)
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }
        val meta = VaultStore.Incoming(name = "c.jpg", clientKey = "gallery:1", expectedSize = content.size.toLong(), expectedSha256 = sha)
        val first = store.addStream(ByteArrayInputStream(content), meta)
        val again = store.addStream(ByteArrayInputStream(content), meta)
        assertTrue(again.existing)
        assertEquals(listOf(first.entry.id), announced)
    }

    @Test fun `thumbnails stay out of the locked backup`() {
        val store = newStore()
        val e = addPhoto(store)
        store.writeThumb(e.id, jpeg)
        val out = java.io.ByteArrayOutputStream()
        store.exportBackup(out, "pw".toCharArray(), iterations = 1000)
        // Restore into an empty vault: the item comes back, its thumbnail is made again later.
        vaultDir.deleteRecursively()
        vaultDir.mkdirs()
        val fresh = newStore()
        fresh.importBackup(ByteArrayInputStream(out.toByteArray()), "pw".toCharArray())
        val restored = fresh.entries.value.single()
        assertNull(fresh.readThumb(restored.id))
    }

    @Test fun `thumbnail target size keeps the aspect`() {
        assertEquals(512 to 384, ThumbFit.fit(4000, 3000))
        assertEquals(288 to 512, ThumbFit.fit(1080, 1920))
        assertEquals(300 to 200, ThumbFit.fit(300, 200))
        assertEquals(512 to 512, ThumbFit.fit(0, 0))
    }
}
