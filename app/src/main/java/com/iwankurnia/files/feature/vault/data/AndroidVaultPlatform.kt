package com.iwankurnia.files.feature.vault.data

import android.content.Context
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.os.Environment
import com.iwankurnia.files.core.model.FileKind
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** The store's Android side: MIME types, photo and video facts, MediaStore scans, folders. */
internal class AndroidVaultPlatform(context: Context) : VaultStore.Platform {
    private val app = context.applicationContext

    override fun mimeOf(name: String): String = com.iwankurnia.files.core.model.mimeOf(name)

    override fun probe(file: File, kind: FileKind): VaultStore.MediaInfo = when (kind) {
        FileKind.IMAGE -> probeImage(file)
        FileKind.VIDEO -> probeVideo(file)
        else -> VaultStore.MediaInfo()
    }

    private fun probeImage(file: File): VaultStore.MediaInfo {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        var taken = 0L
        var orientation = 0
        runCatching {
            val exif = ExifInterface(file.absolutePath)
            orientation = when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
            val original = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
            if (original != null) {
                val offset = exif.getAttribute("OffsetTimeOriginal")
                val fmt = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT)
                if (offset != null && Regex("^[+-]\\d{2}:\\d{2}$").matches(offset)) fmt.timeZone = TimeZone.getTimeZone("GMT$offset")
                taken = fmt.parse(original)?.time ?: 0L
            }
        }
        return VaultStore.MediaInfo(
            width = opts.outWidth.coerceAtLeast(0),
            height = opts.outHeight.coerceAtLeast(0),
            dateTaken = taken,
            orientation = orientation,
        )
    }

    private fun probeVideo(file: File): VaultStore.MediaInfo {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            fun int(key: Int) = mmr.extractMetadata(key)?.toIntOrNull() ?: 0
            val date = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)?.let { parseVideoDate(it) } ?: 0L
            VaultStore.MediaInfo(
                width = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH),
                height = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT),
                dateTaken = date,
                durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                orientation = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION),
            )
        } catch (_: Exception) {
            VaultStore.MediaInfo()
        } finally {
            runCatching { mmr.release() }
        }
    }

    /** "20261130T101500.000Z" (what MediaMetadataRetriever reports); 0 when it can't be read. */
    private fun parseVideoDate(s: String): Long {
        for (pattern in listOf("yyyyMMdd'T'HHmmss.SSS'Z'", "yyyyMMdd'T'HHmmss'Z'", "yyyyMMdd'T'HHmmss")) {
            val fmt = SimpleDateFormat(pattern, Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val t = runCatching { fmt.parse(s)?.time }.getOrNull()
            // Many cameras write 1904-01-01 (the MP4 epoch) when they don't know.
            if (t != null && t > 0) return t
        }
        return 0L
    }

    override fun scan(paths: List<String>) {
        if (paths.isEmpty()) return
        MediaScannerConnection.scanFile(app, paths.toTypedArray(), null, null)
    }

    override fun scanRestored(path: String, dateTaken: Long) {
        MediaScannerConnection.scanFile(app, arrayOf(path), null) { _, uri ->
            if (uri == null || dateTaken <= 0) return@scanFile
            runCatching {
                val values = android.content.ContentValues().apply { put(android.provider.MediaStore.MediaColumns.DATE_TAKEN, dateTaken) }
                app.contentResolver.update(uri, values, null, null)
            }
        }
    }

    override fun downloadsDir(): File = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    override fun primaryRoot(): File = Environment.getExternalStorageDirectory()
}
