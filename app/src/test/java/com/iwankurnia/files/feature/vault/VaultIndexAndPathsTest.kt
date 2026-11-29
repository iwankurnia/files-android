package com.iwankurnia.files.feature.vault

import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.feature.vault.data.VaultEntry
import com.iwankurnia.files.feature.vault.data.VaultIndex
import com.iwankurnia.files.feature.vault.data.VaultIndexCodec
import com.iwankurnia.files.feature.vault.data.VaultPaths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultIndexAndPathsTest {
    @Test fun `index JSON round trip keeps every field`() {
        val doc = VaultEntry(
            id = "6f1c2a9e-0000-4000-8000-000000000001", displayName = "Passport scan.pdf", mimeType = "application/pdf",
            sizeBytes = 2_200_000L, relativePath = "Documents/ID/", hiddenAt = 1_764_300_000_000L,
            originalPath = "/storage/emulated/0/Documents/ID/Passport scan.pdf", modified = 1_764_000_000_000L,
            kind = "PDF", addedBy = VaultEntry.ADDED_BY_FILES, sha256 = "ab".repeat(32), clientKey = "",
        )
        val photo = VaultEntry(
            id = "9a2b", displayName = "PXL_20251127_101500.jpg", mimeType = "image/jpeg",
            dateTaken = 1_764_238_500_000L, dateAdded = 1_764_238_501_000L, sizeBytes = 3_456_789L,
            width = 4032, height = 3024, relativePath = "DCIM/Camera/", isVideo = false, orientation = 90,
            hiddenAt = 1_764_300_000_000L, addedBy = VaultEntry.ADDED_BY_GALLERY, clientKey = "gallery:9a2b",
        )
        val index = VaultIndex(entries = listOf(doc, photo))
        assertEquals(index, VaultIndexCodec.decode(VaultIndexCodec.encode(index)))
        assertEquals(2, index.version)
    }

    @Test fun `Gallery's version 1 index reads with sensible defaults`() {
        val text = """{"version":1,"entries":[{"id":"a1","displayName":"clip.mp4","mimeType":"video/mp4","dateTaken":1,"dateAdded":2,"sizeBytes":3,"width":4,"height":5,"relativePath":"DCIM/Camera/","isVideo":true,"durationMs":6,"orientation":0,"hiddenAt":7}]}"""
        val e = VaultIndexCodec.decode(text).entries.single()
        assertEquals("a1", e.id)
        assertEquals(FileKind.VIDEO, e.fileKind)
        assertEquals("", e.originalPath)
        assertEquals("", e.clientKey)
        assertEquals(VaultEntry.ADDED_BY_FILES, e.addedBy)
    }

    @Test fun `index ignores unknown fields from a newer version`() {
        val text = """{"version":3,"entries":[{"id":"a","displayName":"n.png","sizeBytes":2,"future":true}],"more":1}"""
        val e = VaultIndexCodec.decode(text).entries.single()
        assertEquals("a", e.id)
        assertEquals(FileKind.IMAGE, e.fileKind)
    }

    @Test fun `kind comes from the stored name, else from the file name`() {
        assertEquals(FileKind.DOC, VaultEntry(id = "x", displayName = "a.pdf", sizeBytes = 1, kind = "DOC").fileKind)
        assertEquals(FileKind.PDF, VaultEntry(id = "x", displayName = "a.pdf", sizeBytes = 1, kind = "NOPE").fileKind)
    }

    @Test fun `only uuid-like ids are safe file names`() {
        assertTrue(VaultEntry.isSafeId("6f1c2a9e-0000-4000-8000-000000000001"))
        assertFalse(VaultEntry.isSafeId("../index"))
        assertFalse(VaultEntry.isSafeId("a/b"))
        assertFalse(VaultEntry.isSafeId(""))
        assertFalse(VaultEntry.isSafeId("-x"))
    }

    @Test fun `relative folders and labels`() {
        assertEquals("DCIM/Camera/", VaultPaths.relativeFolderOf("/storage/emulated/0/DCIM/Camera/IMG_0912.jpg"))
        assertEquals("", VaultPaths.relativeFolderOf("/storage/emulated/0/notes.txt"))
        assertEquals("Photos/2026/", VaultPaths.relativeFolderOf("/storage/1234-ABCD/Photos/2026/a.jpg"))
        assertEquals("", VaultPaths.relativeFolderOf("/data/user/0/com.iwankurnia.files/files/x"))
        assertEquals("DCIM › Camera", VaultPaths.folderLabel("DCIM/Camera/"))
        assertEquals("Phone", VaultPaths.folderLabel(""))
        assertEquals("SD card", VaultPaths.folderLabel("", rootLabel = "SD card"))
        assertEquals("Download", VaultPaths.folderLabel(VaultPaths.relativeOfFolder("/storage/emulated/0/Download")))
    }

    @Test fun `take out only writes to shared storage`() {
        assertTrue(VaultPaths.isSharedStorage("/storage/emulated/0/DCIM"))
        assertTrue(VaultPaths.isSharedStorage("/storage/1234-ABCD"))
        assertFalse(VaultPaths.isSharedStorage("/data/user/0/com.iwankurnia.files/files/vault"))
        assertFalse(VaultPaths.isSharedStorage("/storage/emulated"))
        assertFalse(VaultPaths.isSharedStorage("/storage/emulated/0/../../data"))
        assertNull(VaultPaths.volumeRootOf("/proc/self"))
    }

    @Test fun `names are made safe`() {
        assertEquals("a_b.txt", VaultPaths.safeName("a/b.txt", "id"))
        assertEquals("id", VaultPaths.safeName("..", "id"))
        assertEquals("id", VaultPaths.safeName("  ", "id"))
    }

    @Test fun `take-out names on a clash`() {
        val taken = mutableSetOf("IMG_0912.jpg")
        assertEquals("IMG_0912 (1).jpg", VaultPaths.freeName("IMG_0912.jpg") { it in taken })
        taken += "IMG_0912 (1).jpg"
        assertEquals("IMG_0912 (2).jpg", VaultPaths.freeName("IMG_0912.jpg") { it in taken })
        assertEquals("free.jpg", VaultPaths.freeName("free.jpg") { it in taken })
        assertEquals("backup (1).tar.gz", VaultPaths.freeName("backup.tar.gz") { it == "backup.tar.gz" })
        assertEquals(".bashrc (1)", VaultPaths.freeName(".bashrc") { it == ".bashrc" })
        assertEquals("README (1)", VaultPaths.freeName("README") { it == "README" })
        assertEquals("Report (4).pdf", VaultPaths.freeName("Report (3).pdf") { it == "Report (3).pdf" })
    }

    @Test fun `filter chips pick the right kinds`() {
        assertTrue(VaultFilter.DOCUMENTS.matches(FileKind.PDF))
        assertTrue(VaultFilter.DOCUMENTS.matches(FileKind.TEXT))
        assertFalse(VaultFilter.DOCUMENTS.matches(FileKind.IMAGE))
        assertTrue(VaultFilter.IMAGES.matches(FileKind.IMAGE))
        assertTrue(VaultFilter.VIDEOS.matches(FileKind.VIDEO))
        assertTrue(VaultFilter.AUDIO.matches(FileKind.AUDIO))
        assertTrue(VaultFilter.OTHER.matches(FileKind.ARCHIVE))
        assertTrue(VaultFilter.OTHER.matches(FileKind.OTHER))
        assertFalse(VaultFilter.OTHER.matches(FileKind.PDF))
        FileKind.entries.forEach { assertTrue(VaultFilter.ALL.matches(it)) }
        // Every kind is in exactly one of the specific chips.
        FileKind.entries.filter { it != FileKind.FOLDER }.forEach { k ->
            assertEquals(k.name, 1, VaultFilter.entries.filter { it != VaultFilter.ALL && it.matches(k) }.size)
        }
    }

    @Test fun `summary line`() {
        assertEquals("8 files · 1.3 GB · AES-256, on this phone only", vaultSummary(8, 1_340_000_000))
        assertEquals("1 file · 2 KB · AES-256, on this phone only", vaultSummary(1, 2_000))
        assertEquals("No files yet · AES-256, on this phone only", vaultSummary(0, 0))
    }
}
