package com.iwankurnia.files.feature.vault

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.util.Log
import android.util.LruCache
import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.feature.vault.data.VaultEntry
import com.iwankurnia.files.feature.vault.data.VaultRandomReader
import com.iwankurnia.files.feature.vault.data.VaultStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

/**
 * Small thumbnails for the vault list, decrypted in memory only (never to disk) and dropped when
 * the vault locks. Photos are decoded from their plaintext bytes; videos give a frame through a
 * MediaDataSource over the encrypted file. Photos bigger than [MAX_PHOTO_BYTES] get a kind tile.
 */
internal object VaultThumbs {
    private const val TAG = "FilesVaultThumbs"
    private const val MAX_PHOTO_BYTES = 40L * 1024 * 1024
    private val limit = Semaphore(2)
    private val cache = object : LruCache<String, Bitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount / 1024
    }

    fun clear() = cache.evictAll()

    fun cached(entry: VaultEntry, px: Int): Bitmap? = if (VaultSession.unlocked.value) cache.get("${entry.id}-$px") else null

    suspend fun load(store: VaultStore, entry: VaultEntry, px: Int): Bitmap? {
        cached(entry, px)?.let { return it }
        val kind = entry.fileKind
        if (kind != FileKind.IMAGE && kind != FileKind.VIDEO) return null
        if (kind == FileKind.IMAGE && entry.sizeBytes > MAX_PHOTO_BYTES) return null
        if (!VaultSession.unlocked.value) return null
        val bmp = limit.withPermit {
            withContext(Dispatchers.IO) {
                runCatching {
                    store.openRandom(entry.id).use { reader ->
                        if (kind == FileKind.IMAGE) photo(reader, px) else videoFrame(reader, entry, px)
                    }
                }.onFailure { Log.w(TAG, "No thumbnail for ${entry.id}: ${it.javaClass.simpleName}") }.getOrNull()
            }
        }
        if (bmp != null && VaultSession.unlocked.value) cache.put("${entry.id}-$px", bmp)
        return bmp
    }

    private fun photo(reader: VaultRandomReader, px: Int): Bitmap? {
        val bytes = ByteArray(reader.length.toInt())
        if (reader.readFully(0, bytes) != bytes.size) return null
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val side = minOf(info.size.width, info.size.height)
            var sample = 1
            while (side / (sample * 2) >= px) sample *= 2
            decoder.setTargetSampleSize(sample)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }

    private fun videoFrame(reader: VaultRandomReader, entry: VaultEntry, px: Int): Bitmap? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(ReaderDataSource(reader))
            val w = entry.width.takeIf { it > 0 } ?: px
            val h = entry.height.takeIf { it > 0 } ?: px
            val scale = px.toFloat() / minOf(w, h)
            if (scale < 1f) {
                mmr.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, (w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
            } else {
                mmr.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        } finally {
            runCatching { mmr.release() }
        }
    }

    /** The reader is closed by the caller, not by the retriever. */
    private class ReaderDataSource(private val r: VaultRandomReader) : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int = r.read(position, buffer, offset, size)
        override fun getSize(): Long = r.length
        override fun close() = Unit
    }
}
