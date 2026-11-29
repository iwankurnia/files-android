package com.iwankurnia.files.feature.clean.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.file.Files

/**
 * "Empty folders": nothing inside, not even hidden files. A folder that holds only empty folders
 * counts too (and so do they). Anything that isn't a plain folder counts as something: files,
 * hidden files and folders, links, and folders that can't be read.
 */
object EmptyFolders {
    /**
     * Every empty folder under [root] (never [root] itself), deepest first.
     * [skip]: folders not to look into, counted as "something" (Android/data, for example).
     * [keep]: empty folders that are not listed, though their parents may still be (Android's own
     * folders such as Music; it makes them again).
     */
    suspend fun find(
        root: File,
        skip: (dir: File, depth: Int) -> Boolean = { _, _ -> false },
        keep: (dir: File, depth: Int) -> Boolean = { _, _ -> false },
    ): List<FoundFile> {
        val found = mutableListOf<Pair<FoundFile, Int>>()
        suspend fun visit(dir: File, depth: Int): Boolean {
            currentCoroutineContext().ensureActive()
            val kids = dir.listFiles() ?: return false
            var empty = true
            for (k in kids) {
                val plainFolder = !k.name.startsWith(".") && !isLink(k) && k.isDirectory && !skip(k, depth + 1)
                if (!plainFolder) {
                    empty = false
                } else if (!visit(k, depth + 1)) {
                    empty = false
                }
            }
            if (empty && depth > 0 && !keep(dir, depth)) {
                found += FoundFile(dir.absolutePath, 0, dir.lastModified(), isDir = true) to depth
            }
            return empty
        }
        visit(root, 0)
        return found.sortedWith(compareByDescending<Pair<FoundFile, Int>> { it.second }.thenBy { it.first.path }).map { it.first }
    }

    /** The same test for one folder, right before it is removed (something may have arrived since the scan). */
    fun isEmptyTree(dir: File): Boolean {
        if (!dir.isDirectory || isLink(dir)) return false
        val kids = dir.listFiles() ?: return false
        return kids.all { !it.name.startsWith(".") && !isLink(it) && it.isDirectory && isEmptyTree(it) }
    }

    private fun isLink(f: File): Boolean = runCatching { Files.isSymbolicLink(f.toPath()) }.getOrDefault(true)
}
