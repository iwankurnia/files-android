package com.iwankurnia.files.feature.archive

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

class ArchiveTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun zip(name: String, entries: List<Pair<String, ByteArray?>>): File {
        val f = File(tmp.root, name)
        ZipOutputStream(FileOutputStream(f)).use { z ->
            for ((n, data) in entries) {
                z.putNextEntry(ZipEntry(n))
                if (data != null) z.write(data)
                z.closeEntry()
            }
        }
        return f
    }

    private fun tarGz(name: String, entries: List<Pair<String, ByteArray>>): File {
        val f = File(tmp.root, name)
        TarArchiveOutputStream(GzipCompressorOutputStream(FileOutputStream(f))).use { t ->
            t.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            for ((n, data) in entries) {
                val e = TarArchiveEntry(n)
                e.size = data.size.toLong()
                t.putArchiveEntry(e)
                t.write(data)
                t.closeArchiveEntry()
            }
        }
        return f
    }

    private fun bytes(n: Int, seed: Int = n) = Random(seed).nextBytes(n)

    private fun extractAll(archive: File, format: ArchiveFormat, dest: File, password: String? = null, inner: String = "", selection: List<String>? = null): ExtractResult {
        val index = ArchiveReaders.index(archive, format, password)
        val plan = ExtractPlan.of(index, selection, inner)
        return ArchiveReaders.open(archive, format, password).use { Extractor(dest).run(it, plan) }
    }

    @Test fun formatsByName() {
        assertEquals(ArchiveFormat.ZIP, ArchiveFormat.of("a.zip"))
        assertEquals(ArchiveFormat.ZIP, ArchiveFormat.of("Signal.APK"))
        assertEquals(ArchiveFormat.ZIP, ArchiveFormat.of("lib.jar"))
        assertEquals(ArchiveFormat.TAR_GZ, ArchiveFormat.of("src.tar.gz"))
        assertEquals(ArchiveFormat.TAR_GZ, ArchiveFormat.of("src.tgz"))
        assertEquals(ArchiveFormat.TAR_XZ, ArchiveFormat.of("src.tar.xz"))
        assertEquals(ArchiveFormat.TAR_BZ2, ArchiveFormat.of("src.tar.bz2"))
        assertEquals(ArchiveFormat.GZ, ArchiveFormat.of("notes.txt.gz"))
        assertEquals(ArchiveFormat.XZ, ArchiveFormat.of("notes.xz"))
        assertEquals(ArchiveFormat.SEVEN_Z, ArchiveFormat.of("x.7z"))
        assertEquals(ArchiveFormat.RAR, ArchiveFormat.of("x.rar"))
        assertNull(ArchiveFormat.of("x.pdf"))
    }

    @Test fun zipListingByLevel() {
        val f = zip(
            "Bali.zip",
            listOf(
                "Bali/Day 1/a.jpg" to bytes(10),
                "Bali/Day 1/b.jpg" to bytes(20),
                "Bali/Itinerary.pdf" to bytes(30),
                "README.txt" to bytes(5),
                "Empty/" to null,
            ),
        )
        val index = ArchiveReaders.index(f, ArchiveFormat.ZIP, null)
        assertEquals(4, index.fileCount)
        assertEquals(65L, index.totalSize)
        val top = index.level("")
        assertEquals(listOf("Bali", "Empty", "README.txt"), top.map { it.name })
        assertTrue(top[0].isDir)
        assertEquals(3, top[0].fileCount)
        assertEquals(60L, top[0].size)
        assertTrue(top[1].isDir)
        assertEquals(0, top[1].fileCount)
        val bali = index.level("Bali")
        assertEquals(listOf("Day 1", "Itinerary.pdf"), bali.map { it.name })
        assertEquals(2, bali[0].fileCount)
        assertEquals(listOf("a.jpg", "b.jpg"), index.level("Bali/Day 1").map { it.name })
        assertTrue(index.isFolder("Bali/Day 1"))
        assertFalse(index.isFolder("README.txt"))
    }

    @Test fun tarGzListingByLevel() {
        val f = tarGz(
            "src.tar.gz",
            listOf(
                "./docs/guide.md" to bytes(100),
                "docs/img/logo.png" to bytes(200),
                "build.gradle" to bytes(50),
                "zeta.txt" to bytes(1),
            ),
        )
        val index = ArchiveReaders.index(f, ArchiveFormat.TAR_GZ, null)
        assertEquals(4, index.fileCount)
        assertEquals(listOf("docs", "build.gradle", "zeta.txt"), index.level("").map { it.name })
        assertEquals(listOf("img", "guide.md"), index.level("docs").map { it.name })
        assertEquals(300L, index.level("").first().size)

        val dest = File(tmp.root, "out")
        val result = extractAll(f, ArchiveFormat.TAR_GZ, dest)
        assertEquals(4, result.written.size)
        assertArrayEquals(bytes(200), File(dest, "docs/img/logo.png").readBytes())
    }

    @Test fun pathCleaning() {
        assertEquals("a/b.txt", ArchivePaths.clean("./a//b.txt"))
        assertEquals("a/b", ArchivePaths.clean("a\\b\\"))
        assertNull(ArchivePaths.clean("../evil.txt"))
        assertNull(ArchivePaths.clean("a/../../evil.txt"))
        assertNull(ArchivePaths.clean("/etc/passwd"))
        assertNull(ArchivePaths.clean("C:\\Windows\\x.dll"))
        assertNull(ArchivePaths.clean("./"))
    }

    @Test fun zipSlipEntriesAreRefused() {
        val f = zip(
            "evil.zip",
            listOf(
                "../evil.txt" to "bad".toByteArray(),
                "/abs.txt" to "bad".toByteArray(),
                "ok/fine.txt" to "good".toByteArray(),
            ),
        )
        val index = ArchiveReaders.index(f, ArchiveFormat.ZIP, null)
        assertEquals(2, index.unsafeCount)
        assertEquals(listOf("ok"), index.level("").map { it.name })
        val dest = File(tmp.root, "dest/inner")
        val result = extractAll(f, ArchiveFormat.ZIP, dest)
        assertEquals(listOf(File(dest, "ok/fine.txt").canonicalFile), result.written.map { it.canonicalFile })
        assertFalse(File(tmp.root, "dest/evil.txt").exists())
        assertFalse(File(dest, "evil.txt").exists())
        assertFalse(File(dest, "abs.txt").exists())
        assertEquals("good", File(dest, "ok/fine.txt").readText())
    }

    @Test fun nameClashesKeepBoth() {
        val f = zip("c.zip", listOf("a.txt" to "new".toByteArray(), "docs/x.txt" to "x".toByteArray()))
        val dest = File(tmp.root, "dest").apply { mkdirs() }
        File(dest, "a.txt").writeText("old")
        File(dest, "docs").writeText("a file where a folder goes")
        extractAll(f, ArchiveFormat.ZIP, dest)
        assertEquals("old", File(dest, "a.txt").readText())
        assertEquals("new", File(dest, "a (1).txt").readText())
        assertEquals("x", File(dest, "docs (1)/x.txt").readText())
        assertEquals("a file where a folder goes", File(dest, "docs").readText())
        // A second run keeps both again.
        extractAll(f, ArchiveFormat.ZIP, dest)
        assertEquals("new", File(dest, "a (2).txt").readText())
    }

    @Test fun selectionAtAnInnerLevelLandsAtTheTop() {
        val f = zip("s.zip", listOf("Bali/Day 1/a.jpg" to bytes(10), "Bali/Day 1/b.jpg" to bytes(11), "Bali/x.pdf" to bytes(12)))
        val dest = File(tmp.root, "sel")
        val r = extractAll(f, ArchiveFormat.ZIP, dest, inner = "Bali", selection = listOf("Bali/Day 1"))
        assertEquals(2, r.written.size)
        assertArrayEquals(bytes(11), File(dest, "Day 1/b.jpg").readBytes())
        assertFalse(File(dest, "x.pdf").exists())
        assertFalse(File(dest, "Bali").exists())
    }

    @Test fun cancelLeavesNothingBehind() {
        val f = zip("big.zip", listOf("one.bin" to bytes(300_000), "two.bin" to bytes(300_000)))
        val dest = File(tmp.root, "cancel")
        val index = ArchiveReaders.index(f, ArchiveFormat.ZIP, null)
        var seen = 0L
        try {
            ArchiveReaders.open(f, ArchiveFormat.ZIP, null).use { r ->
                Extractor(dest, onProgress = { seen = it.doneBytes }, stopped = { seen > 100_000 }).run(r, ExtractPlan.of(index, null, ""))
            }
            fail("should have stopped")
        } catch (e: OpStoppedException) {
            // expected
        }
        assertFalse(dest.exists())
    }

    @Test fun sevenZRoundTrip() {
        val src = File(tmp.root, "src/Trip").apply { mkdirs() }
        File(src, "a.txt").writeText("hello 7z")
        File(src, "sub").mkdirs()
        File(src, "sub/b.bin").writeBytes(bytes(50_000))
        val out = File(tmp.root, "trip.7z")
        Compressor(ArchiveFormat.SEVEN_Z, Squeeze.FAST, null).write(packItems(src), out)
        val index = ArchiveReaders.index(out, ArchiveFormat.SEVEN_Z, null)
        assertEquals(2, index.fileCount)
        assertEquals(listOf("Trip"), index.level("").map { it.name })
        assertEquals(listOf("sub", "a.txt"), index.level("Trip").map { it.name })
        val dest = File(tmp.root, "x7")
        extractAll(out, ArchiveFormat.SEVEN_Z, dest)
        assertEquals("hello 7z", File(dest, "Trip/a.txt").readText())
        assertArrayEquals(bytes(50_000), File(dest, "Trip/sub/b.bin").readBytes())
    }

    @Test fun sevenZWithPassword() {
        val src = File(tmp.root, "secret").apply { mkdirs() }
        File(src, "note.txt").writeText("top secret")
        val out = File(tmp.root, "secret.7z")
        Compressor(ArchiveFormat.SEVEN_Z, Squeeze.NORMAL, "pässword".toCharArray()).write(packItems(src), out)
        val index = ArchiveReaders.index(out, ArchiveFormat.SEVEN_Z, null)
        assertTrue(index.files.single().encrypted)
        assertThrows<PasswordNeededException> { extractAll(out, ArchiveFormat.SEVEN_Z, File(tmp.root, "n1")) }
        assertThrows<WrongPasswordException> { extractAll(out, ArchiveFormat.SEVEN_Z, File(tmp.root, "n2"), password = "nope") }
        assertFalse(File(tmp.root, "n2/secret/note.txt").exists())
        extractAll(out, ArchiveFormat.SEVEN_Z, File(tmp.root, "ok"), password = "pässword")
        assertEquals("top secret", File(tmp.root, "ok/secret/note.txt").readText())
    }

    @Test fun aesZipRoundTrip() {
        val src = File(tmp.root, "Bank").apply { mkdirs() }
        File(src, "statement.pdf").writeBytes(bytes(20_000))
        val out = File(tmp.root, "bank.zip")
        Compressor(ArchiveFormat.ZIP, Squeeze.SMALLEST, "s3cret".toCharArray()).write(packItems(src), out)
        val index = ArchiveReaders.index(out, ArchiveFormat.ZIP, null)
        assertTrue(index.anyEncrypted)
        assertEquals(listOf("statement.pdf"), index.level("Bank").map { it.name })
        assertThrows<PasswordNeededException> { extractAll(out, ArchiveFormat.ZIP, File(tmp.root, "z1")) }
        assertThrows<WrongPasswordException> { extractAll(out, ArchiveFormat.ZIP, File(tmp.root, "z2"), password = "wrong") }
        extractAll(out, ArchiveFormat.ZIP, File(tmp.root, "z3"), password = "s3cret")
        assertArrayEquals(bytes(20_000), File(tmp.root, "z3/Bank/statement.pdf").readBytes())
    }

    @Test fun plainZipFromCompressor() {
        val src = File(tmp.root, "plain").apply { mkdirs() }
        File(src, "empty").mkdirs()
        File(src, "x.txt").writeText("x")
        val out = File(tmp.root, "plain.zip")
        var last: PackProgress? = null
        Compressor(ArchiveFormat.ZIP, Squeeze.FAST, null, onProgress = { last = it }).write(packItems(src), out)
        assertEquals(3, last?.totalItems)
        assertEquals(3, last?.doneItems)
        val index = ArchiveReaders.index(out, ArchiveFormat.ZIP, null)
        assertEquals(listOf("empty", "x.txt"), index.level("plain").map { it.name })
        val dest = File(tmp.root, "pz")
        extractAll(out, ArchiveFormat.ZIP, dest)
        assertTrue(File(dest, "plain/empty").isDirectory)
    }

    @Test fun singleGzFile() {
        val f = File(tmp.root, "notes.txt.gz")
        GZIPOutputStream(FileOutputStream(f)).use { it.write("line one\nline two\n".toByteArray()) }
        val index = ArchiveReaders.index(f, ArchiveFormat.GZ, null)
        assertEquals("notes.txt", index.files.single().path)
        assertEquals(18L, index.files.single().size)
        val dest = File(tmp.root, "gz")
        extractAll(f, ArchiveFormat.GZ, dest)
        assertEquals("line one\nline two\n", File(dest, "notes.txt").readText())
    }

    @Test fun lzmaPresetFitsTheHeap() {
        assertEquals(9, Squeeze.fittingPreset(9, 4L * 1024 * 1024 * 1024))
        val small = Squeeze.fittingPreset(9, 256L * 1024 * 1024)
        assertTrue("preset $small", small in 1..6)
        assertEquals(1, Squeeze.fittingPreset(1, 256L * 1024 * 1024))
    }

    private fun packItems(top: File): List<PackItem> {
        val out = mutableListOf<PackItem>()
        fun add(f: File, path: String) {
            if (f.isDirectory) {
                out += PackItem(path, true, 0, f.lastModified()) { throw IllegalStateException() }
                f.listFiles()!!.sortedBy { it.name }.forEach { add(it, "$path/${it.name}") }
            } else {
                out += PackItem(path, false, f.length(), f.lastModified()) { f.inputStream() }
            }
        }
        add(top, top.name)
        return out
    }

    // ---- review fixes: folder totals, card-safe names, space, vault sessions ----

    @Test fun folderTotalsAreCountedOnceAndMatchTheFiles() {
        val items = listOf(
            ArchiveItem(0, "a/b/c.txt", "a/b/c.txt", ItemKind.FILE, 10, 4, encrypted = true),
            ArchiveItem(1, "a/d.txt", "a/d.txt", ItemKind.FILE, 5, 2),
            ArchiveItem(2, "e.txt", "e.txt", ItemKind.FILE, -1, -1),
            ArchiveItem(3, "a/empty/", "a/empty", ItemKind.DIR, 0),
        )
        val idx = ArchiveIndex(items)
        val top = idx.level("")
        assertEquals(listOf("a", "e.txt"), top.map { it.name })
        val a = top[0]
        assertEquals(15L, a.size)
        assertEquals(6L, a.packedSize)
        assertEquals(2, a.fileCount)
        assertTrue(a.encrypted)
        val inA = idx.level("a")
        assertEquals(listOf("b", "empty", "d.txt"), inA.map { it.name })
        assertEquals(1, inA[0].fileCount)
        assertTrue(inA[0].encrypted)
        assertEquals(0, inA[1].fileCount)
        assertFalse(inA[1].encrypted)
        assertEquals(3, idx.fileCountUnder(""))
        assertEquals(2, idx.fileCountUnder("a"))
        assertEquals(0, idx.fileCountUnder("a/empty"))
        // The same numbers the slow walk over every file gives.
        for (folder in listOf("a", "a/b", "a/empty")) {
            assertEquals(idx.filesUnder(folder).size, idx.fileCountUnder(folder))
        }
    }

    @Test fun namesAreMadeSafeForCardsAndUsbDrives() {
        assertEquals("notes.txt", ArchivePaths.safeSegment("notes.txt"))
        assertEquals("Q&A_ part 1_.txt", ArchivePaths.safeSegment("Q&A: part 1?.txt"))
        assertEquals("a_b_c_d_e_f_g", ArchivePaths.safeSegment("a*b\"c<d>e|f\\g"))
        assertEquals("_tab", ArchivePaths.safeSegment("\u0009tab"))
        assertEquals("name", ArchivePaths.safeSegment("name. ."))
        assertEquals("_", ArchivePaths.safeSegment("..."))
        val long = ArchivePaths.safeSegment("a".repeat(300) + ".jpg")
        assertEquals(255, long.toByteArray().size)
        assertTrue(long.endsWith(".jpg"))
        val wide = ArchivePaths.safeSegment("é".repeat(200) + ".png")
        assertTrue(wide.toByteArray().size <= 255)
        assertTrue(wide.endsWith(".png"))
        assertEquals("é".repeat(125) + ".png", wide)
    }

    @Test fun unsafeNamesNoLongerSpoilTheExtraction() {
        val f = zip("q.zip", listOf("Q&A: part 1?.txt" to "one".toByteArray(), "dir:x/b.txt" to "two".toByteArray()))
        val dest = File(tmp.root, "fat")
        val r = extractAll(f, ArchiveFormat.ZIP, dest)
        assertEquals(2, r.written.size)
        assertEquals("one", File(dest, "Q&A_ part 1_.txt").readText())
        assertEquals("two", File(dest, "dir_x/b.txt").readText())
    }

    @Test fun extractionNeedsRoomWithAMargin() {
        val idx = ArchiveIndex(listOf(ArchiveItem(0, "a.bin", "a.bin", ItemKind.FILE, 1_000)))
        val plan = ExtractPlan.of(idx, null, "")
        assertTrue(plan.fitsIn(1_000 + ExtractPlan.SPACE_MARGIN))
        assertFalse(plan.fitsIn(999 + ExtractPlan.SPACE_MARGIN))
        assertFalse(plan.fitsIn(0))
    }

    @Test fun lockingForgetsOnlyTheVaultsArchives() {
        val vault = File(tmp.root, "cache/vault-open")
        val inVault = File(vault, "id1/photos.zip").absolutePath + ":10:20"
        val elsewhere = File(tmp.root, "Download/photos.zip").absolutePath + ":10:20"
        val idx = ArchiveIndex(emptyList())
        ArchiveSessions.putIndex(inVault, idx)
        ArchiveSessions.setPassword(inVault, "secret")
        ArchiveSessions.putIndex(elsewhere, idx)
        ArchiveSessions.setPassword(elsewhere, "other")
        ArchiveSessions.forgetUnder(vault)
        assertNull(ArchiveSessions.index(inVault))
        assertNull(ArchiveSessions.password(inVault))
        assertEquals(idx, ArchiveSessions.index(elsewhere))
        assertEquals("other", ArchiveSessions.password(elsewhere))
    }

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return
            throw AssertionError("expected ${T::class.simpleName}, got $e", e)
        }
        throw AssertionError("expected ${T::class.simpleName}, nothing thrown")
    }
}
