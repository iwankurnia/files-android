package com.iwankurnia.files.feature.clean

import com.iwankurnia.files.feature.clean.data.DupGroup
import com.iwankurnia.files.feature.clean.data.DuplicateFinder
import com.iwankurnia.files.feature.clean.data.DuplicateMarks
import com.iwankurnia.files.feature.clean.data.FoundFile
import com.iwankurnia.files.feature.clean.data.HashCache
import com.iwankurnia.files.feature.clean.data.KeepRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/** Duplicates: size, then first+last 64 KB, then every byte, on real temp files; and the keep/mark rules. */
class DuplicatesTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var dir: File
    private val big = Random(42).nextBytes(300_000) // bigger than 2 × 64 KB: all three steps run

    @Before fun setUp() {
        dir = tmp.newFolder("storage")
    }

    private fun write(name: String, bytes: ByteArray, modified: Long = 1_000L): FoundFile {
        val f = File(dir, name)
        f.parentFile?.mkdirs()
        f.writeBytes(bytes)
        return FoundFile(f.absolutePath, bytes.size.toLong(), modified)
    }

    private fun names(g: DupGroup) = g.files.map { it.name }

    @Test fun byteIdenticalFilesGroupWhateverTheirNames() = runBlocking {
        val a = write("a.mp4", big, modified = 3_000)
        val b = write("Movies/copy of a.mp4", big, modified = 1_000)
        val groups = DuplicateFinder.find(listOf(a, b))
        assertEquals(1, groups.size)
        assertEquals(big.size.toLong(), groups[0].size)
        assertEquals(setOf(a.path, b.path), groups[0].files.map { it.path }.toSet())
        assertEquals(big.size.toLong(), groups[0].reclaimable)
    }

    @Test fun sameSizeDifferentEndIsDroppedAtThePartialStep() = runBlocking {
        val a = write("a.bin", big)
        val b = write("b.bin", big)
        val c = write("c.bin", big.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() })
        val cache = HashCache()
        assertNotEquals(DuplicateFinder.partialHash(a, cache), DuplicateFinder.partialHash(c, cache))
        val groups = DuplicateFinder.find(listOf(a, b, c), cache)
        assertEquals(listOf(listOf("a.bin", "b.bin")), groups.map { names(it).sorted() })
    }

    @Test fun sameEdgesDifferentMiddleIsDroppedAtTheFullHash() = runBlocking {
        val a = write("a.bin", big)
        val b = write("b.bin", big)
        val d = write("d.bin", big.copyOf().also { it[150_000] = (it[150_000] + 1).toByte() })
        val cache = HashCache()
        // The first and last 64 KB match, so only reading every byte tells d apart.
        assertEquals(DuplicateFinder.partialHash(a, cache), DuplicateFinder.partialHash(d, cache))
        assertNotEquals(DuplicateFinder.fullHash(a, cache), DuplicateFinder.fullHash(d, cache))
        val groups = DuplicateFinder.find(listOf(a, b, d), cache)
        assertEquals(listOf(listOf("a.bin", "b.bin")), groups.map { names(it).sorted() })
    }

    @Test fun smallFilesAreComparedWhole() = runBlocking {
        val text = "hello world".toByteArray()
        val a = write("note.txt", text)
        val b = write("note (1).txt", text)
        val c = write("other.txt", "hello wurld".toByteArray())
        val groups = DuplicateFinder.find(listOf(a, b, c))
        assertEquals(1, groups.size)
        assertEquals(setOf("note.txt", "note (1).txt"), names(groups[0]).toSet())
    }

    @Test fun emptyFilesFoldersAndUniqueSizesAreNotCandidates() = runBlocking {
        val e1 = write("e1", ByteArray(0))
        val e2 = write("e2", ByteArray(0))
        val one = write("one", ByteArray(10) { 1 })
        val folderA = FoundFile(tmp.newFolder("x").absolutePath, 4096, 0, isDir = true)
        val folderB = FoundFile(tmp.newFolder("y").absolutePath, 4096, 0, isDir = true)
        assertTrue(DuplicateFinder.find(listOf(e1, e2, one, folderA, folderB)).isEmpty())
    }

    @Test fun fileThatChangedSizeSinceListingIsLeftOut() = runBlocking {
        val a = write("a.bin", big)
        val b = write("b.bin", big)
        File(b.path).appendBytes(byteArrayOf(1)) // the index still says the old size
        assertTrue(DuplicateFinder.find(listOf(a, b)).isEmpty())
    }

    @Test fun samePathListedTwiceIsNotADuplicateOfItself() = runBlocking {
        val a = write("a.bin", big)
        assertTrue(DuplicateFinder.find(listOf(a, a.copy())).isEmpty())
    }

    @Test fun oneFileUnderTwoSpellingsIsNotADuplicateOfItself() = runBlocking {
        val a = write("a.bin", big)
        // Two index rows for one file on disk: another spelling of its path, and a hard link.
        val spelled = a.copy(path = dir.absolutePath + "/./a.bin")
        val linkFile = File(dir, "link.bin")
        Files.createLink(linkFile.toPath(), File(a.path).toPath())
        val link = FoundFile(linkFile.absolutePath, a.size, a.modified)
        assertTrue(DuplicateFinder.find(listOf(a, spelled, link)).isEmpty())
        // A real second copy still makes a group, with the file counted once.
        val c = write("c.bin", big)
        val groups = DuplicateFinder.find(listOf(a, spelled, link, c))
        assertEquals(1, groups.size)
        assertEquals(2, groups[0].files.size)
        assertTrue(groups[0].files.any { it.path == c.path })
    }

    @Test fun biggestSavingComesFirst() = runBlocking {
        val small = ByteArray(1_000) { 7 }
        val s1 = write("s1", small)
        val s2 = write("s2", small)
        val s3 = write("s3", small)
        val b1 = write("b1", big)
        val b2 = write("b2", big)
        val groups = DuplicateFinder.find(listOf(s1, s2, s3, b1, b2))
        assertEquals(listOf(big.size.toLong(), 1_000L), groups.map { it.size })
        assertEquals(2_000L, groups[1].reclaimable)
    }

    @Test fun hashesAreCachedByPathSizeAndDate() = runBlocking {
        val a = write("a.bin", big)
        val b = write("b.bin", big)
        val cache = HashCache()
        assertEquals(1, DuplicateFinder.find(listOf(a, b), cache).size)
        // Same size, same date: the cached hash is trusted, the file isn't read again.
        File(b.path).writeBytes(Random(1).nextBytes(big.size))
        assertEquals(1, DuplicateFinder.find(listOf(a, b), cache).size)
        // A new date means a new read.
        assertTrue(DuplicateFinder.find(listOf(a, b.copy(modified = 99)), cache).isEmpty())
    }

    // ---- keep oldest --------------------------------------------------------------------------

    @Test fun keepsTheOldestCopy() {
        val files = listOf(
            FoundFile("/s/Download/w.mp4", 5, modified = 3_000),
            FoundFile("/s/Movies/Family/w.mp4", 5, modified = 1_000),
            FoundFile("/s/WhatsApp/Video/w.mp4", 5, modified = 2_000),
        )
        assertEquals("/s/Movies/Family/w.mp4", KeepRule.keeper(files).path)
        assertEquals(listOf(1_000L, 2_000L, 3_000L), KeepRule.ordered(files).map { it.modified })
    }

    @Test fun tiesGoToTheShortestPath() {
        val files = listOf(
            FoundFile("/s/Download/Telegram/a.zip", 5, modified = 1_000),
            FoundFile("/s/Download/a.zip", 5, modified = 1_000),
            FoundFile("/s/Pictures/Bali/a.zip", 5, modified = 1_000),
        )
        assertEquals("/s/Download/a.zip", KeepRule.keeper(files).path)
    }

    @Test fun groupsComeOutInKeepOrder() = runBlocking {
        val newer = write("Download/a.bin", big, modified = 5_000)
        val older = write("Movies/a.bin", big, modified = 1_000)
        val g = DuplicateFinder.find(listOf(newer, older)).single()
        assertEquals(older.path, g.kept.path)
    }

    // ---- marks --------------------------------------------------------------------------------

    private val g = DupGroup(
        "k1", 10,
        listOf(FoundFile("/s/a", 10, 1), FoundFile("/s/b", 10, 2), FoundFile("/s/c", 10, 3)),
    )
    private val h = DupGroup("k2", 20, listOf(FoundFile("/s/x", 20, 1), FoundFile("/s/y", 20, 2)))

    @Test fun defaultMarksEveryCopyButTheKeptOne() {
        assertEquals(setOf("/s/b", "/s/c", "/s/y"), DuplicateMarks.defaults(listOf(g, h)))
    }

    @Test fun theLastUnmarkedCopyCanNeverBeMarked() {
        val marks = DuplicateMarks.defaults(listOf(g))
        assertTrue(DuplicateMarks.isLastKept(g, marks, "/s/a"))
        assertFalse(DuplicateMarks.canToggle(g, marks, "/s/a"))
        assertEquals(marks, DuplicateMarks.toggle(g, marks, "/s/a"))
    }

    @Test fun unmarkingIsAlwaysAllowedAndFreesAnotherCopy() {
        var marks = DuplicateMarks.defaults(listOf(g))
        marks = DuplicateMarks.toggle(g, marks, "/s/b")
        assertEquals(setOf("/s/c"), marks)
        // Two copies are kept now, so the oldest can be marked (b then stays).
        assertTrue(DuplicateMarks.canToggle(g, marks, "/s/a"))
        marks = DuplicateMarks.toggle(g, marks, "/s/a")
        assertEquals(setOf("/s/a", "/s/c"), marks)
        assertFalse(DuplicateMarks.canToggle(g, marks, "/s/b"))
    }

    @Test fun neverEveryCopyMarkedWhateverTheOrderOfTaps() {
        var marks = emptySet<String>()
        for (path in listOf("/s/a", "/s/b", "/s/c", "/s/a", "/s/c", "/s/b", "/s/a")) {
            marks = DuplicateMarks.toggle(g, marks, path)
            assertTrue("a copy must stay after tapping $path", g.files.any { it.path !in marks })
        }
    }

    @Test fun markedListAndPathsFromOtherGroupsAreIgnored() {
        val marks = setOf("/s/b", "/s/y")
        assertEquals(listOf("/s/b", "/s/y"), DuplicateMarks.marked(listOf(g, h), marks).map { it.path })
        assertFalse(DuplicateMarks.canToggle(g, marks, "/s/y"))
    }

    @Test fun clearingFromAnOldCheckNeverTakesTheLastCopy() {
        val marks = setOf("/s/b", "/s/c", "/s/y")
        // Everything as the check saw it: all marked copies may go.
        assertEquals(listOf("/s/b", "/s/c", "/s/y"), DuplicateMarks.safeToClear(listOf(g, h), marks) { true })
        // The kept copy of g went (to the vault, say): g's copies stay, h's still go.
        assertEquals(listOf("/s/y"), DuplicateMarks.safeToClear(listOf(g, h), marks) { it.path != "/s/a" })
        // A marked copy that changed since the check is no longer known to be a copy: it stays.
        assertEquals(listOf("/s/c", "/s/y"), DuplicateMarks.safeToClear(listOf(g, h), marks) { it.path != "/s/b" })
        // Paths in no group are never cleared.
        assertEquals(emptyList<String>(), DuplicateMarks.safeToClear(listOf(g), setOf("/s/zzz")) { true })
    }

    @Test fun unchangedOnDiskChecksPresenceSizeAndDate() {
        val f = File(dir, "u.bin").apply { writeBytes(big) }
        val seen = FoundFile(f.absolutePath, big.size.toLong(), f.lastModified() / 1000 * 1000) // the index keeps seconds
        assertTrue(DuplicateMarks.unchangedOnDisk(seen))
        assertFalse(DuplicateMarks.unchangedOnDisk(seen.copy(size = seen.size + 1)))
        assertFalse(DuplicateMarks.unchangedOnDisk(seen.copy(modified = seen.modified - 60_000)))
        f.delete()
        assertFalse(DuplicateMarks.unchangedOnDisk(seen))
    }

    @Test fun reconcileKeepsChoicesForKnownGroupsAndDefaultsNewOnes() {
        // The person kept everything in g; h is new since the last scan.
        val marks = DuplicateMarks.reconcile(listOf(g, h), previous = emptySet(), knownKeys = setOf("k1"))
        assertEquals(setOf("/s/y"), marks)
        // A known group can't come back with every copy marked.
        val all = DuplicateMarks.reconcile(listOf(g), previous = setOf("/s/a", "/s/b", "/s/c"), knownKeys = setOf("k1"))
        assertEquals(setOf("/s/b", "/s/c"), all)
    }
}
