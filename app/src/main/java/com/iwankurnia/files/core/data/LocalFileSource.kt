package com.iwankurnia.files.core.data

import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.LocalLoc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * The phone's own storage through java.io.File. Needs "All files access"
 * (MANAGE_EXTERNAL_STORAGE); MainActivity asks for it before anything else shows.
 */
object LocalFileSource : FileSource {
    override val label: String = "Phone"

    fun entryOf(f: File, countChildren: Boolean = true): FileEntry = FileEntry(
        loc = LocalLoc(f.absolutePath),
        name = f.name,
        isDir = f.isDirectory,
        size = if (f.isDirectory) 0 else f.length(),
        modified = f.lastModified(),
        childCount = if (f.isDirectory && countChildren) f.list()?.size else null,
    )

    override suspend fun list(path: String): List<FileEntry> = withContext(Dispatchers.IO) {
        val dir = File(path)
        val children = dir.listFiles() ?: throw IOException("Can't open ${dir.name.ifEmpty { path }}.")
        children.map { entryOf(it) }
    }

    override suspend fun stat(path: String): FileEntry? = withContext(Dispatchers.IO) {
        val f = File(path)
        if (f.exists()) entryOf(f) else null
    }

    override suspend fun openRead(path: String): InputStream = withContext(Dispatchers.IO) { FileInputStream(File(path)) }

    override suspend fun openRandom(path: String): RandomReader = withContext(Dispatchers.IO) { FileRandomReader(File(path)) }

    override suspend fun openWrite(path: String, append: Boolean): OutputStream = withContext(Dispatchers.IO) {
        val f = File(path)
        f.parentFile?.mkdirs()
        FileOutputStream(f, append)
    }

    override suspend fun mkdirs(path: String) = withContext(Dispatchers.IO) {
        val f = File(path)
        if (!f.isDirectory && !f.mkdirs()) throw IOException("Couldn't create ${f.name}.")
    }

    override suspend fun delete(path: String) = withContext(Dispatchers.IO) {
        val f = File(path)
        if (!f.exists()) return@withContext
        if (!f.deleteRecursively()) throw IOException("Couldn't delete ${f.name}.")
    }

    override suspend fun rename(path: String, newName: String): String = withContext(Dispatchers.IO) {
        require(newName.isNotBlank() && '/' !in newName) { "A name can't be empty or contain /." }
        val f = File(path)
        if (!f.exists()) throw FileNotFoundException(path)
        val target = File(f.parentFile, newName)
        if (target.exists()) throw IOException("$newName already exists here.")
        if (!f.renameTo(target)) throw IOException("Couldn't rename ${f.name}.")
        target.absolutePath
    }

    override suspend fun moveWithin(from: String, to: String): Boolean = withContext(Dispatchers.IO) {
        val src = File(from)
        val dst = File(to)
        if (dst.exists()) return@withContext false
        dst.parentFile?.mkdirs()
        // rename() only works on the same volume; across volumes the caller copies then deletes.
        src.renameTo(dst)
    }
}
