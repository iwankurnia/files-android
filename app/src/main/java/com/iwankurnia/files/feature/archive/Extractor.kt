package com.iwankurnia.files.feature.archive

import com.iwankurnia.files.feature.browse.ops.NameRules
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/** What one extraction will unpack. */
data class ExtractPlan(
    /** Entry ids to write. */
    val ids: Set<Int>,
    /** Folders to create even when empty (archive paths). */
    val folders: List<String>,
    /** Paths are written relative to this archive folder ("" = keep the whole tree). */
    val base: String,
    val totalBytes: Long,
    val totalFiles: Int,
    val anyEncrypted: Boolean,
) {
    /** Whether the unpacked files fit in [freeBytes], with a margin so the phone isn't left full. */
    fun fitsIn(freeBytes: Long): Boolean = totalBytes <= freeBytes - SPACE_MARGIN

    companion object {
        /** Left free after unpacking: Android misbehaves on a completely full disk. */
        const val SPACE_MARGIN = 32L * 1024 * 1024

        /**
         * [selection] = paths of picked rows at folder [inner] (files or folders); null or empty
         * = the whole archive. Picked rows land at the top of the destination.
         */
        fun of(index: ArchiveIndex, selection: Collection<String>?, inner: String): ExtractPlan {
            if (selection.isNullOrEmpty()) {
                val files = index.files
                return ExtractPlan(
                    ids = files.mapTo(HashSet()) { it.id },
                    folders = index.foldersUnder(""),
                    base = "",
                    totalBytes = files.sumOf { it.size.coerceAtLeast(0) },
                    totalFiles = files.size,
                    anyEncrypted = files.any { it.encrypted },
                )
            }
            val files = LinkedHashMap<Int, ArchiveItem>()
            val folders = LinkedHashSet<String>()
            for (p in selection) {
                index.filesUnder(p).forEach { files[it.id] = it }
                if (index.isFolder(p)) folders += index.foldersUnder(p)
            }
            return ExtractPlan(
                ids = files.keys,
                folders = folders.toList(),
                base = inner,
                totalBytes = files.values.sumOf { it.size.coerceAtLeast(0) },
                totalFiles = files.size,
                anyEncrypted = files.values.any { it.encrypted },
            )
        }
    }
}

data class ExtractProgress(val doneBytes: Long, val totalBytes: Long, val doneFiles: Int, val totalFiles: Int)

data class ExtractResult(
    /** Files written, for the media scanner. */
    val written: List<File>,
    /** Entries refused because they pointed outside the destination. */
    val refused: Int,
)

/**
 * Unpacks a plan into [destRoot] (created if missing; an existing folder is merged into). A file
 * whose name is taken gets "name (1).ext"; entries that would land outside [destRoot] are refused
 * (zip slip). On any failure or cancel, everything this run created is removed again.
 */
class Extractor(
    private val destRoot: File,
    private val onProgress: (ExtractProgress) -> Unit = {},
    private val stopped: () -> Boolean = { false },
) {
    private val created = mutableListOf<File>()
    private val createdDirs = mutableListOf<File>()
    private val dirMap = HashMap<String, File>()
    private var rootCanonical = ""

    fun run(reader: ArchiveReader, plan: ExtractPlan): ExtractResult {
        var refused = 0
        var doneBytes = 0L
        var doneFiles = 0
        var lastReport = 0L
        try {
            if (!destRoot.isDirectory) {
                if (!destRoot.mkdirs()) throw IOException("Couldn't create ${destRoot.name}.")
                createdDirs += destRoot
            }
            rootCanonical = destRoot.canonicalPath
            dirMap[""] = destRoot
            for (folder in plan.folders) {
                val rel = ArchivePaths.relativeTo(folder, plan.base) ?: continue
                if (rel.isEmpty()) continue
                if (dirFor(rel) == null) refused++
            }
            onProgress(ExtractProgress(0, plan.totalBytes, 0, plan.totalFiles))
            reader.extract(
                wanted = { it.id in plan.ids && it.isFile },
                sink = sink@{ item ->
                    if (stopped()) throw OpStoppedException()
                    val path = item.path
                    val rel = path?.let { ArchivePaths.relativeTo(it, plan.base) }
                    val target = rel?.let { fileFor(it) }
                    if (target == null) {
                        refused++
                        return@sink null
                    }
                    created += target
                    val out: OutputStream = FileOutputStream(target)
                    object : OutputStream() {
                        private val counting = CountingOutput(out, { n ->
                            doneBytes += n
                            val now = System.nanoTime()
                            if (now - lastReport > 80_000_000L) {
                                lastReport = now
                                onProgress(ExtractProgress(doneBytes, plan.totalBytes, doneFiles, plan.totalFiles))
                            }
                        }, stopped)

                        override fun write(b: Int) = counting.write(b)
                        override fun write(b: ByteArray, off: Int, len: Int) = counting.write(b, off, len)
                        override fun close() {
                            counting.close()
                            doneFiles++
                            if (item.modified > 0) target.setLastModified(item.modified)
                            onProgress(ExtractProgress(doneBytes, plan.totalBytes, doneFiles, plan.totalFiles))
                        }
                    }
                },
            )
            return ExtractResult(created.toList(), refused)
        } catch (e: Throwable) {
            undo()
            throw e
        }
    }

    /** Removes what this run made: files first, then the folders it created (deepest first). */
    fun undo() {
        created.forEach { runCatching { it.delete() } }
        createdDirs.sortedByDescending { it.path.length }.forEach { runCatching { it.delete() } }
    }

    /** The folder for an archive-relative folder path, created (or renamed when a file has the name). */
    private fun dirFor(rel: String): File? {
        dirMap[rel]?.let { return it }
        val parent = if ('/' in rel) dirFor(ArchivePaths.parentOf(rel)) ?: return null else destRoot
        val name = ArchivePaths.safeSegment(ArchivePaths.nameOf(rel))
        var dir = File(parent, name)
        if (dir.exists() && !dir.isDirectory) {
            dir = File(parent, NameRules.keepBothName(name, isDir = true) { File(parent, it).exists() })
        }
        if (!inside(dir)) return null
        if (!dir.isDirectory) {
            if (!dir.mkdirs()) throw IOException("Couldn't create ${dir.name}.")
            createdDirs += dir
        }
        dirMap[rel] = dir
        return dir
    }

    /** Where an archive-relative file goes; a taken name becomes "name (1).ext". */
    private fun fileFor(rel: String): File? {
        val parent = if ('/' in rel) dirFor(ArchivePaths.parentOf(rel)) ?: return null else destRoot
        // Names a card or USB drive can't take (":", "?", over 255 bytes) are cleaned, not fatal.
        val name = ArchivePaths.safeSegment(ArchivePaths.nameOf(rel))
        var f = File(parent, name)
        if (f.exists()) f = File(parent, NameRules.keepBothName(name, isDir = false) { File(parent, it).exists() })
        return if (inside(f)) f else null
    }

    private fun inside(f: File): Boolean {
        val c = runCatching { f.canonicalPath }.getOrNull() ?: return false
        return c.startsWith(rootCanonical + File.separator)
    }
}
