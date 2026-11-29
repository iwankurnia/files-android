package com.iwankurnia.files.feature.clean.data

import android.content.ContentResolver
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.iwankurnia.files.core.data.Volume
import com.iwankurnia.files.core.data.VolumeKind
import com.iwankurnia.files.core.data.Volumes
import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.feature.browse.ops.MediaTrash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/**
 * Gathers the facts the rules read, all off the main thread: the file index (MediaStore, every
 * mounted drive), Android's Trash, installed app versions, and the folders on disk.
 */
internal class CleanScanner(context: Context) {
    private val app = context.applicationContext

    /** Every visible file on shared storage, with the drives they are on. */
    data class Inventory(val files: List<FoundFile>, val roots: List<RootLabel>, val internal: Volume?)

    fun volumes(): List<Volume> = runCatching { Volumes.list(app) }.getOrDefault(emptyList())

    fun rootsOf(volumes: List<Volume>): List<RootLabel> =
        volumes.map { RootLabel(it.path, it.label, it.kind == VolumeKind.INTERNAL) }

    /**
     * Files of 1 byte or more from MediaStore, which (with "All files access") indexes every file
     * on every mounted drive. Hidden files and folders, Android/data, Android/obb and items in
     * Trash (".trashed-…") are left out.
     */
    suspend fun inventory(): Inventory = withContext(Dispatchers.IO) {
        val volumes = volumes()
        val roots = rootsOf(volumes)
        val rootPrefixes = roots.map { it.path.trimEnd('/') + "/" }
        val selection = "$DATA NOT LIKE '%/.%' AND $DATA NOT LIKE '%/Android/data/%' AND $DATA NOT LIKE '%/Android/obb/%' " +
            "AND $MIME IS NOT NULL AND $SIZE > 0"
        val args = Bundle().apply { putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection) }
        val out = ArrayList<FoundFile>()
        val cursor = app.contentResolver.query(FILES, arrayOf(DATA, SIZE, MODIFIED), args, null)
            ?: throw IllegalStateException("Android's file index didn't answer.")
        cursor.use { c ->
            val iData = c.getColumnIndexOrThrow(DATA)
            val iSize = c.getColumnIndexOrThrow(SIZE)
            val iMod = c.getColumnIndexOrThrow(MODIFIED)
            var n = 0
            while (c.moveToNext()) {
                if (++n % 2000 == 0) currentCoroutineContext().ensureActive()
                val path = if (c.isNull(iData)) continue else c.getString(iData)
                if (rootPrefixes.none { path.startsWith(it) }) continue
                val size = if (c.isNull(iSize)) 0L else c.getLong(iSize)
                if (size < 1) continue
                out += FoundFile(path, size, if (c.isNull(iMod)) 0L else c.getLong(iMod) * 1000)
            }
        }
        Inventory(out, roots, volumes.firstOrNull { it.kind == VolumeKind.INTERNAL })
    }

    /** Size and count of Android's Trash on every drive. */
    suspend fun trash(): Pair<Long, Int> = withContext(Dispatchers.IO) {
        val items = MediaTrash.trashed(app)
        items.sumOf { it.size.coerceAtLeast(0) } to items.size
    }

    /** Last access times for [files] (only those the file system keeps; null otherwise). */
    suspend fun accessTimes(files: List<FoundFile>): Map<String, Long> = withContext(Dispatchers.IO) {
        val out = HashMap<String, Long>()
        for (f in files) {
            currentCoroutineContext().ensureActive()
            val t = runCatching {
                Files.readAttributes(File(f.path).toPath(), BasicFileAttributes::class.java).lastAccessTime().toMillis()
            }.getOrNull()
            if (t != null && t > 0) out[f.path] = t
        }
        out
    }

    /** APKs whose app is installed at the same or a newer version. */
    suspend fun usedApks(apks: List<FoundFile>): List<FoundFile> = withContext(Dispatchers.IO) {
        val pm = app.packageManager
        apks.filter { f ->
            currentCoroutineContext().ensureActive()
            val archive = runCatching { archiveInfo(pm, f.path) }.getOrNull() ?: return@filter false
            val installed = runCatching { installedVersion(pm, archive.first) }.getOrNull()
            ApkRule.isUsed(installed, archive.second)
        }.sortedByDescending { it.size }
    }

    @Suppress("DEPRECATION")
    private fun archiveInfo(pm: PackageManager, path: String): Pair<String, Long>? {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(0))
        } else {
            pm.getPackageArchiveInfo(path, 0)
        } ?: return null
        return info.packageName to info.longVersionCode
    }

    @Suppress("DEPRECATION")
    private fun installedVersion(pm: PackageManager, pkg: String): Long? = try {
        val info = if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0)) else pm.getPackageInfo(pkg, 0)
        info.longVersionCode
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /**
     * Empty folders on every drive. Hidden folders and the Android folder (app data Files can't
     * see into) are never looked into; Android's own top-level folders (Music, Download, DCIM…)
     * are not listed, because Android makes them again.
     */
    suspend fun emptyFolders(volumes: List<Volume>): List<FoundFile> = withContext(Dispatchers.IO) {
        volumes.flatMap { v ->
            EmptyFolders.find(
                File(v.path),
                skip = { dir, depth -> depth == 1 && dir.name.equals("Android", ignoreCase = true) },
                keep = { dir, depth -> depth == 1 && STANDARD_FOLDERS.any { it.equals(dir.name, ignoreCase = true) } },
            )
        }.sortedWith(compareByDescending<FoundFile> { it.path.count { c -> c == '/' } }.thenBy { it.path })
    }

    /** The phone's storage card: free and total now, the split once the index is in. */
    suspend fun storageSplit(inventory: Inventory): StorageSplit = withContext(Dispatchers.IO) {
        val internal = inventory.internal ?: return@withContext StorageSplit(0, 0, 0, 0)
        val prefix = internal.path.trimEnd('/') + "/"
        var images = 0L
        var videos = 0L
        var audio = 0L
        var apkFiles = 0L
        for (f in inventory.files) {
            if (!f.path.startsWith(prefix)) continue
            when (FileKind.of(f.name)) {
                FileKind.IMAGE -> images += f.size
                FileKind.VIDEO -> videos += f.size
                FileKind.AUDIO -> audio += f.size
                FileKind.APK -> apkFiles += f.size
                else -> Unit
            }
        }
        StorageSplit(images = images, videos = videos, apps = installedAppBytes() + apkFiles, audio = audio)
    }

    /** Bytes of installed apps' APKs on the phone's own storage (/data/app; system apps live elsewhere). */
    @Suppress("DEPRECATION")
    private fun installedAppBytes(): Long = runCatching {
        val pm = app.packageManager
        val apps: List<ApplicationInfo> = if (Build.VERSION.SDK_INT >= 33) {
            pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
        } else {
            pm.getInstalledApplications(0)
        }
        apps.sumOf { a ->
            val dirs = listOfNotNull(a.sourceDir) + (a.splitSourceDirs?.toList() ?: emptyList())
            dirs.filter { it.startsWith("/data/app/") }.sumOf { runCatching { File(it).length() }.getOrDefault(0L) }
        }
    }.onFailure { Log.w(TAG, "app sizes", it) }.getOrDefault(0L)

    companion object {
        private const val TAG = "CleanScanner"
        private val FILES get() = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

        @Suppress("DEPRECATION")
        private const val DATA = MediaStore.MediaColumns.DATA
        private const val SIZE = MediaStore.MediaColumns.SIZE
        private const val MODIFIED = MediaStore.MediaColumns.DATE_MODIFIED
        private const val MIME = MediaStore.MediaColumns.MIME_TYPE

        /** Android's own top-level folders. */
        val STANDARD_FOLDERS: List<String> = listOf(
            Environment.DIRECTORY_MUSIC, Environment.DIRECTORY_PODCASTS, Environment.DIRECTORY_RINGTONES,
            Environment.DIRECTORY_ALARMS, Environment.DIRECTORY_NOTIFICATIONS, Environment.DIRECTORY_PICTURES,
            Environment.DIRECTORY_MOVIES, Environment.DIRECTORY_DOWNLOADS, Environment.DIRECTORY_DCIM,
            Environment.DIRECTORY_DOCUMENTS, Environment.DIRECTORY_AUDIOBOOKS, Environment.DIRECTORY_RECORDINGS,
            Environment.DIRECTORY_SCREENSHOTS,
        )
    }
}
