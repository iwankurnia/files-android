package com.iwankurnia.files.feature.browse.ops

import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import com.iwankurnia.files.core.data.Volumes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/** One item in Android's Trash, for the Trash screen. */
data class TrashedItem(
    val uri: Uri,
    /** The original name, without Android's ".trashed-<time>-" prefix. */
    val name: String,
    /** Where the trashed file sits now (it keeps its folder, renamed with the prefix). */
    val path: String,
    /** The folder it came from: "Download", "Camera", or the drive's name for a drive's top level. */
    val folder: String,
    val size: Long,
    /** When Android deletes it for good, epoch millis (0 when unknown). */
    val expiresAt: Long,
    val modified: Long,
)

/**
 * Android's own Trash (MediaStore IS_TRASHED, Android 11+), shared with Gallery and every other app.
 *
 * How it works on API 31–37 (from the platform's MediaProvider; not yet tried on a device):
 * - Trashing sets IS_TRASHED = 1 on the item's MediaStore row. MediaProvider renames the file in
 *   place to ".trashed-<expiry>-<name>" and sets DATE_EXPIRES 30 days out; untrashing renames it
 *   back. So a trashed file never leaves its folder.
 * - An app may set IS_TRASHED directly when it has write access to the row: its own files, and
 *   every file for an app with "All files access" (MANAGE_EXTERNAL_STORAGE), which Files needs
 *   anyway. So [setTrashed] is the normal path and needs no prompt.
 * - Where that update is refused (SecurityException), [trashRequest] builds the system request.
 *   It always returns a PendingIntent that must be launched; with "Media management"
 *   (MANAGE_MEDIA, MediaStore.canManageMedia) it completes without showing anything, otherwise
 *   Android asks the person to confirm.
 * - Only files can be trashed. Folders have rows too, but MediaProvider doesn't move a folder to
 *   Trash, and because trashed files stay in their folder, deleting the emptied folder would
 *   destroy them. So folders are deleted for good, after a confirmation (see FileOps.trash).
 */
internal object MediaTrash {
    private val FILES: Uri get() = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

    /** Extras so updates and deletes also reach rows that are already trashed. */
    private fun includeTrashed() = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }

    /** MediaStore uris for [paths] (missing ones are scanned first). Paths Android won't index map to null. */
    suspend fun urisFor(context: Context, paths: List<String>): Map<String, Uri?> = withContext(Dispatchers.IO) {
        val found = HashMap<String, Uri?>(query(context, paths))
        val missing = paths.filter { found[it] == null && File(it).exists() }
        if (missing.isNotEmpty()) {
            scanAndWait(context, missing)
            found.putAll(query(context, missing))
        }
        paths.associateWith { found[it] }
    }

    private fun query(context: Context, paths: List<String>): Map<String, Uri> {
        val out = HashMap<String, Uri>()
        val projection = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.VOLUME_NAME, MediaStore.Files.FileColumns.MEDIA_TYPE,
        )
        for (chunk in paths.distinct().chunked(400)) {
            val selection = MediaStore.MediaColumns.DATA + " IN (" + chunk.joinToString(",") { "?" } + ")"
            val args = Bundle().apply {
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, chunk.toTypedArray())
            }
            context.contentResolver.query(FILES, projection, args, null)?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val iData = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
                val iVol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.VOLUME_NAME)
                val iType = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                while (c.moveToNext()) {
                    val path = c.getString(iData) ?: continue
                    out[path] = itemUri(c.getString(iVol) ?: MediaStore.VOLUME_EXTERNAL, c.getLong(iId), c.getInt(iType))
                }
            }
        }
        return out
    }

    /** The narrowest collection for a row, so the system's confirmation can say "photo" or "video". */
    private fun itemUri(volume: String, id: Long, mediaType: Int): Uri = when (mediaType) {
        MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> MediaStore.Images.Media.getContentUri(volume, id)
        MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> MediaStore.Video.Media.getContentUri(volume, id)
        MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO -> MediaStore.Audio.Media.getContentUri(volume, id)
        else -> MediaStore.Files.getContentUri(volume, id)
    }

    /** Asks the media scanner to look at [paths] and waits (up to 15 s) until it has. */
    suspend fun scanAndWait(context: Context, paths: List<String>) {
        if (paths.isEmpty()) return
        withTimeoutOrNull(15_000) {
            suspendCancellableCoroutine { cont ->
                val left = AtomicInteger(paths.size)
                MediaScannerConnection.scanFile(context.applicationContext, paths.toTypedArray(), null) { _, _ ->
                    if (left.decrementAndGet() == 0 && cont.isActive) cont.resume(Unit)
                }
            }
        }
    }

    /** Fire-and-forget scan so MediaStore follows what we changed (new, renamed and removed paths). */
    fun scan(context: Context, paths: Collection<String>) {
        val list = paths.filter { it.isNotBlank() }.distinct()
        if (list.isEmpty()) return
        runCatching { MediaScannerConnection.scanFile(context.applicationContext, list.toTypedArray(), null, null) }
    }

    /**
     * Sets IS_TRASHED directly. Returns the uris it couldn't change (refused by MediaProvider);
     * those need [trashRequest].
     */
    fun setTrashed(context: Context, uris: List<Uri>, trashed: Boolean): List<Uri> {
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, if (trashed) 1 else 0) }
        val failed = mutableListOf<Uri>()
        for (uri in uris) {
            val ok = try {
                context.contentResolver.update(uri, values, includeTrashed()) > 0
            } catch (_: SecurityException) {
                false
            } catch (_: IllegalArgumentException) {
                false
            } catch (_: UnsupportedOperationException) {
                false
            }
            if (!ok) failed += uri
        }
        return failed
    }

    /** The system request to trash or restore [uris]; launch it with an IntentSender launcher. */
    fun trashRequest(context: Context, uris: List<Uri>, trashed: Boolean): IntentSender =
        MediaStore.createTrashRequest(context.contentResolver, uris, trashed).intentSender

    /** Deletes rows (and their files) for good. Returns the uris MediaProvider refused. */
    fun deleteForever(context: Context, uris: List<Uri>): List<Uri> {
        val failed = mutableListOf<Uri>()
        for (uri in uris) {
            val ok = try {
                context.contentResolver.delete(uri, includeTrashed()) > 0
            } catch (_: SecurityException) {
                false
            } catch (_: IllegalArgumentException) {
                false
            } catch (_: UnsupportedOperationException) {
                false
            }
            if (!ok) failed += uri
        }
        return failed
    }

    fun deleteRequest(context: Context, uris: List<Uri>): IntentSender =
        MediaStore.createDeleteRequest(context.contentResolver, uris).intentSender

    /** Everything in Android's Trash on every mounted drive, soonest to go first. */
    suspend fun trashed(context: Context): List<TrashedItem> = withContext(Dispatchers.IO) {
        val volumes = runCatching { Volumes.list(context) }.getOrDefault(emptyList())
        val projection = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.VOLUME_NAME, MediaStore.Files.FileColumns.MEDIA_TYPE, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_EXPIRES, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.Files.FileColumns.MIME_TYPE,
        )
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SORT_ORDER, MediaStore.MediaColumns.DATE_EXPIRES + " ASC")
        }
        val out = mutableListOf<TrashedItem>()
        context.contentResolver.query(FILES, projection, args, null)?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val iData = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
            val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val iVol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.VOLUME_NAME)
            val iType = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
            val iSize = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val iExp = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_EXPIRES)
            val iMod = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            val iMime = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
            while (c.moveToNext()) {
                val path = c.getString(iData) ?: continue
                val file = File(path)
                // Folders don't belong in the bin view (Android doesn't trash them, but be safe).
                if (c.getString(iMime) == null && file.isDirectory) continue
                val rawName = c.getString(iName) ?: file.name
                val parent = file.parentFile
                val volume = volumes.firstOrNull { parent != null && parent.absolutePath == it.path }
                out += TrashedItem(
                    uri = itemUri(c.getString(iVol) ?: MediaStore.VOLUME_EXTERNAL, c.getLong(iId), c.getInt(iType)),
                    name = NameRules.stripTrashedPrefix(rawName),
                    path = path,
                    folder = volume?.label ?: parent?.name.orEmpty(),
                    size = if (c.isNull(iSize)) file.length() else c.getLong(iSize),
                    expiresAt = if (c.isNull(iExp)) 0 else c.getLong(iExp) * 1000,
                    modified = if (c.isNull(iMod)) file.lastModified() else c.getLong(iMod) * 1000,
                )
            }
        }
        out
    }
}
