package com.iwankurnia.files.feature.browse.ops

import com.iwankurnia.files.core.data.FileRandomReader
import com.iwankurnia.files.core.data.FileSource
import com.iwankurnia.files.core.data.LocalFileSource
import com.iwankurnia.files.core.data.RandomReader
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.NetLoc
import com.iwankurnia.files.core.model.encode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.random.Random

/** The copy engine on real temp folders: the phone side is LocalFileSource, "network" is a folder-backed fake. */
class CopyEngineTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var src: File
    private lateinit var dest: File
    private lateinit var nasRoot: File
    private lateinit var nas: DirSource
    private val big = Random(7).nextBytes(700_000)

    @Before fun setUp() {
        src = tmp.newFolder("src")
        dest = tmp.newFolder("dest")
        nasRoot = tmp.newFolder("nas")
        nas = DirSource(nasRoot, "nas")
        File(src, "a/sub").mkdirs()
        File(src, "a/x.txt").writeText("new x")
        File(src, "a/sub/y.bin").writeBytes(big)
        File(src, "b.txt").writeText("bee")
    }

    private fun sourceOf(loc: Loc): FileSource = when (loc) {
        is LocalLoc -> LocalFileSource
        is NetLoc -> nas
    }

    private fun local(f: File) = LocalLoc(f.absolutePath)

    private fun engine(
        replaced: MutableList<FileEntry> = mutableListOf(),
        refuseReplace: Boolean = false,
        cancelAfterBytes: Long = Long.MAX_VALUE,
        progress: MutableList<Pair<Long, Long>> = mutableListOf(),
    ): CopyEngine {
        var done = 0L
        return CopyEngine(
            sourceOf = ::sourceOf,
            replaceExisting = { e ->
                if (refuseReplace) throw IOException("it can't go to Trash")
                replaced += e
                sourceOf(e.loc).delete(e.loc.path)
            },
            isCancelled = { done >= cancelAfterBytes },
            onProgress = { d, t -> done = d; progress += d to t },
            bufferSize = 64 * 1024,
        )
    }

    @Test fun copiesFilesAndFoldersAndKeepsTheOriginals() = runBlocking {
        val progress = mutableListOf<Pair<Long, Long>>()
        val e = engine(progress = progress)
        e.run(listOf(local(File(src, "a")), local(File(src, "b.txt"))), local(dest), move = false)
        assertEquals("new x", File(dest, "a/x.txt").readText())
        assertArrayEquals(big, File(dest, "a/sub/y.bin").readBytes())
        assertEquals("bee", File(dest, "b.txt").readText())
        assertTrue(File(src, "a/sub/y.bin").exists())
        val total = 5L + big.size + 3
        assertEquals(total, e.totalBytes)
        assertEquals(total to total, progress.last())
        assertEquals(2, e.finishedItems)
        assertTrue(e.problems.isEmpty())
    }

    @Test fun movesOnTheSameDriveByRenaming() = runBlocking {
        val e = engine()
        e.run(listOf(local(File(src, "a"))), local(dest), move = true)
        assertFalse(File(src, "a").exists())
        assertArrayEquals(big, File(dest, "a/sub/y.bin").readBytes())
        assertEquals(listOf<Loc>(local(File(src, "a"))), e.removed)
    }

    @Test fun movesToTheNetworkByCopyingThenDeleting() = runBlocking {
        val e = engine()
        e.run(listOf(local(File(src, "a")), local(File(src, "b.txt"))), NetLoc("nas", "/"), move = true)
        assertArrayEquals(big, File(nasRoot, "a/sub/y.bin").readBytes())
        assertEquals("bee", File(nasRoot, "b.txt").readText())
        assertFalse(File(src, "a").exists())
        assertFalse(File(src, "b.txt").exists())
        assertTrue(e.problems.isEmpty())
    }

    @Test fun copiesFromTheNetworkToThePhone() = runBlocking {
        File(nasRoot, "Films").mkdirs()
        File(nasRoot, "Films/Wedding.mp4").writeBytes(big)
        engine().run(listOf(NetLoc("nas", "/Films/Wedding.mp4")), local(dest), move = false)
        assertArrayEquals(big, File(dest, "Wedding.mp4").readBytes())
        assertTrue(File(nasRoot, "Films/Wedding.mp4").exists())
    }

    @Test fun keepBothAddsANumber() = runBlocking {
        File(dest, "b.txt").writeText("old")
        engine().run(listOf(local(File(src, "b.txt"))), local(dest), move = false)
        engine().run(listOf(local(File(src, "b.txt"))), local(dest), move = false)
        assertEquals("old", File(dest, "b.txt").readText())
        assertEquals("bee", File(dest, "b (1).txt").readText())
        assertEquals("bee", File(dest, "b (2).txt").readText())
    }

    @Test fun skipLeavesBothAlone() = runBlocking {
        File(dest, "b.txt").writeText("old")
        val s = local(File(src, "b.txt"))
        val e = engine()
        e.run(listOf(s), local(dest), move = true, resolutions = mapOf(s.encode() to Resolution.SKIP))
        assertEquals("old", File(dest, "b.txt").readText())
        assertTrue(File(src, "b.txt").exists())
        assertEquals(1, e.skipped)
        assertEquals(3L, e.doneBytes)
    }

    @Test fun replaceHandsTheOldFileOverFirst() = runBlocking {
        File(dest, "b.txt").writeText("old")
        val replaced = mutableListOf<FileEntry>()
        engine(replaced).run(listOf(local(File(src, "b.txt"))), local(dest), move = false, defaultResolution = Resolution.REPLACE)
        assertEquals("bee", File(dest, "b.txt").readText())
        assertEquals(listOf("b.txt"), replaced.map { it.name })
    }

    @Test fun refusedReplaceKeepsTheOldFileAndTheOriginal() = runBlocking {
        File(dest, "b.txt").writeText("old")
        val e = engine(refuseReplace = true)
        e.run(listOf(local(File(src, "b.txt"))), local(dest), move = true, defaultResolution = Resolution.REPLACE)
        assertEquals("old", File(dest, "b.txt").readText())
        assertTrue(File(src, "b.txt").exists())
        assertEquals(1, e.problems.size)
        assertTrue(e.problems.first().startsWith("Kept the old b.txt"))
    }

    @Test fun replacingAFolderMerges() = runBlocking {
        File(dest, "a").mkdirs()
        File(dest, "a/x.txt").writeText("old x")
        File(dest, "a/z.txt").writeText("zed")
        val replaced = mutableListOf<FileEntry>()
        val e = engine(replaced)
        e.run(listOf(local(File(src, "a"))), local(dest), move = true, defaultResolution = Resolution.REPLACE)
        assertEquals("new x", File(dest, "a/x.txt").readText())
        assertEquals("zed", File(dest, "a/z.txt").readText())
        assertArrayEquals(big, File(dest, "a/sub/y.bin").readBytes())
        assertEquals(listOf("x.txt"), replaced.map { it.name })
        assertFalse(File(src, "a").exists())
    }

    @Test fun aFolderNeverReplacesAFile() = runBlocking {
        File(dest, "a").writeText("I am a file")
        engine().run(listOf(local(File(src, "a"))), local(dest), move = false, defaultResolution = Resolution.REPLACE)
        assertEquals("I am a file", File(dest, "a").readText())
        assertEquals("new x", File(dest, "a (1)/x.txt").readText())
    }

    @Test fun copyingIntoItsOwnFolderKeepsBoth() = runBlocking {
        engine().run(listOf(local(File(src, "b.txt"))), local(src), move = false, defaultResolution = Resolution.REPLACE)
        assertEquals("bee", File(src, "b.txt").readText())
        assertEquals("bee", File(src, "b (1).txt").readText())
    }

    @Test fun movingIntoItsOwnFolderDoesNothing() = runBlocking {
        val e = engine()
        e.run(listOf(local(File(src, "b.txt"))), local(src), move = true)
        assertEquals("bee", File(src, "b.txt").readText())
        assertEquals(1, e.skipped)
    }

    @Test fun aFolderCantGoInsideItself() {
        runBlocking {
            try {
                engine().run(listOf(local(File(src, "a"))), local(File(src, "a/sub")), move = true)
                fail("Expected an error")
            } catch (e: IOException) {
                assertTrue(e.message!!.contains("into itself"))
            }
        }
        assertTrue(File(src, "a/sub/y.bin").exists())
    }

    @Test fun cancellingRemovesThePartialFile() {
        runBlocking {
            try {
                engine(cancelAfterBytes = 100_000).run(listOf(local(File(src, "a/sub/y.bin"))), NetLoc("nas", "/"), move = true)
                fail("Expected cancellation")
            } catch (_: OpCancelledException) {
            }
        }
        assertFalse(File(nasRoot, "y.bin").exists())
        assertTrue(File(src, "a/sub/y.bin").exists())
    }

    @Test fun aTruncatedCopyIsRemovedAndReported() = runBlocking {
        // A destination that silently drops the last bytes.
        val lossy = object : FileSource by nas {
            override suspend fun openWrite(path: String, append: Boolean): OutputStream {
                val real = nas.openWrite(path, append)
                return object : OutputStream() {
                    var n = 0L
                    override fun write(b: Int) { if (n++ < 10) real.write(b) }
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        val keep = (10 - n).coerceIn(0, len.toLong()).toInt()
                        if (keep > 0) real.write(b, off, keep)
                        n += len
                    }
                    override fun close() = real.close()
                }
            }
        }
        val e = CopyEngine(sourceOf = { if (it is NetLoc) lossy else LocalFileSource }, replaceExisting = {})
        e.run(listOf(local(File(src, "b.txt")), local(File(src, "a/sub/y.bin"))), NetLoc("nas", "/"), move = true)
        assertFalse(File(nasRoot, "y.bin").exists())
        assertTrue(File(src, "a/sub/y.bin").exists())
        assertEquals("bee", File(nasRoot, "b.txt").readText())
        assertEquals(1, e.problems.size)
    }

    @Test fun insideChecks() {
        assertTrue(CopyEngine.isInsideOrSame(LocalLoc("/s/a/b"), LocalLoc("/s/a")))
        assertTrue(CopyEngine.isInsideOrSame(LocalLoc("/s/a"), LocalLoc("/s/a")))
        assertFalse(CopyEngine.isInsideOrSame(LocalLoc("/s/ab"), LocalLoc("/s/a")))
        assertFalse(CopyEngine.isInsideOrSame(NetLoc("n", "/a/b"), LocalLoc("/a")))
        assertTrue(CopyEngine.isInsideOrSame(NetLoc("n", "/a/b"), NetLoc("n", "/")))
        assertFalse(CopyEngine.isInsideOrSame(NetLoc("m", "/a/b"), NetLoc("n", "/a")))
    }
}

/** A "network" source backed by a temp folder; it can't rename across, so moves copy and delete. */
class DirSource(private val root: File, private val id: String) : FileSource {
    override val label: String = "Fake NAS"
    private fun f(path: String) = if (path.trim('/').isEmpty()) root else File(root, path.trimStart('/'))
    private fun entry(path: String, file: File) = FileEntry(
        NetLoc(id, path), file.name, file.isDirectory, if (file.isDirectory) 0 else file.length(), file.lastModified(),
    )

    override suspend fun list(path: String): List<FileEntry> =
        (f(path).listFiles() ?: throw IOException("Can't open $path.")).map { entry(path.trimEnd('/') + "/" + it.name, it) }

    override suspend fun stat(path: String): FileEntry? = f(path).takeIf { it.exists() }?.let { entry(path, it) }
    override suspend fun openRead(path: String): InputStream = FileInputStream(f(path))
    override suspend fun openRandom(path: String): RandomReader = FileRandomReader(f(path))
    override suspend fun openWrite(path: String, append: Boolean): OutputStream =
        FileOutputStream(f(path).also { it.parentFile?.mkdirs() }, append)

    override suspend fun mkdirs(path: String) {
        f(path).mkdirs()
    }

    override suspend fun delete(path: String) {
        f(path).deleteRecursively()
    }

    override suspend fun rename(path: String, newName: String): String {
        val from = f(path)
        val to = File(from.parentFile, newName)
        if (!from.renameTo(to)) throw IOException("Couldn't rename.")
        return path.trimEnd('/').substringBeforeLast('/') + "/" + newName
    }

    override suspend fun moveWithin(from: String, to: String): Boolean = false
}
