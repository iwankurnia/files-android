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
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/** Pure size rule for stored thumbnails (unit-tested; no Android types). */
internal object ThumbFit {
    /** Target size with the longest side at most [max], aspect kept; never upscales. */
    fun fit(w: Int, h: Int, max: Int = 512): Pair<Int, Int> {
        if (w <= 0 || h <= 0) return max to max
        val longest = maxOf(w, h)
        if (longest <= max) return w to h
        val s = max.toFloat() / longest
        return (w * s).toInt().coerceAtLeast(1) to (h * s).toInt().coerceAtLeast(1)
    }
}

/**
 * Vault thumbnails (Iwan, 2026-11-30: "also cache thumbnail in vault as well").
 *
 * Each photo or video gets one small JPEG ([STORED_PX] on its longest side, EXIF orientation
 * applied), stored ENCRYPTED in the vault next to the item ([VaultStore.writeThumb]), so the grid no
 * longer decrypts every whole file on each unlock and nothing plaintext ever reaches the disk.
 * Made when an item is added (in the background), or the first time it is asked for. Files' grid
 * and Gallery (through the provider's items/<id>/thumb) read the same one. Decoded bitmaps are
 * kept in a memory cache that is dropped when the vault locks.
 */
internal object VaultThumbs {
    private const val TAG = "FilesVaultThumbs"

    /** Longest side of a stored thumbnail, in pixels. */
    const val STORED_PX = 512
    private const val JPEG_QUALITY = 85

    /** Photos bigger than this aren't decoded for a thumbnail (memory); they show a kind tile. */
    private const val MAX_PHOTO_BYTES = 40L * 1024 * 1024
    private val limit = Semaphore(2)
    private val making = ConcurrentHashMap<String, Mutex>()
    private val cache = object : LruCache<String, Bitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount / 1024
    }

    fun clear() = cache.evictAll()

    fun cached(entry: VaultEntry, px: Int): Bitmap? = if (VaultSession.unlocked.value) cache.get("${entry.id}-$px") else null

    private fun canHaveThumb(entry: VaultEntry): Boolean = when (entry.fileKind) {
        FileKind.IMAGE -> entry.sizeBytes <= MAX_PHOTO_BYTES
        FileKind.VIDEO -> true
        else -> false
    }

    /** For Files' own grid: the stored thumbnail, decoded to about [px] on its short side. */
    suspend fun load(store: VaultStore, entry: VaultEntry, px: Int): Bitmap? {
        cached(entry, px)?.let { return it }
        if (!canHaveThumb(entry) || !VaultSession.unlocked.value) return null
        val jpeg = storedJpeg(store, entry) ?: return null
        val bmp = withContext(Dispatchers.IO) {
            runCatching { decodeJpeg(jpeg, px) }.onFailure { Log.w(TAG, "Bad stored thumbnail for ${entry.id}") }.getOrNull()
        }
        if (bmp != null && VaultSession.unlocked.value) cache.put("${entry.id}-$px", bmp)
        return bmp
    }

    /**
     * The stored thumbnail JPEG of [entry], made and stored on the first ask. Null for items that
     * have none (not a photo or video, too big, or it couldn't be decoded). The caller has checked
     * that the vault is open.
     */
    suspend fun storedJpeg(store: VaultStore, entry: VaultEntry): ByteArray? = withContext(Dispatchers.IO) {
        store.readThumb(entry.id)?.let { return@withContext it }
        if (!canHaveThumb(entry)) return@withContext null
        val mutex = making.getOrPut(entry.id) { Mutex() }
        try {
            mutex.withLock {
                // Made by another caller while this one waited.
                store.readThumb(entry.id)?.let { return@withLock it }
                if (!VaultSession.unlocked.value) return@withLock null
                val jpeg = limit.withPermit { make(store, entry) } ?: return@withLock null
                runCatching { store.writeThumb(entry.id, jpeg) }
                    .onFailure { Log.w(TAG, "Couldn't store the thumbnail of ${entry.id}: ${it.javaClass.simpleName}") }
                jpeg
            }
        } finally {
            making.remove(entry.id, mutex)
        }
    }

    /** Blocking form for the provider's binder thread. */
    fun storedJpegBlocking(store: VaultStore, entry: VaultEntry): ByteArray? = runBlocking { storedJpeg(store, entry) }

    /** Makes the thumbnail in the background after an add (VaultStore.onAdded). */
    fun makeSoon(store: VaultStore, entry: VaultEntry) {
        if (!canHaveThumb(entry)) return
        VaultModule.scope.launch {
            if (VaultSession.unlocked.value) runCatching { storedJpeg(store, entry) }
        }
    }

    private fun make(store: VaultStore, entry: VaultEntry): ByteArray? = runCatching {
        val bmp = store.openRandom(entry.id).use { reader ->
            if (entry.fileKind == FileKind.IMAGE) photo(reader) else videoFrame(reader, entry)
        } ?: return@runCatching null
        try {
            ByteArrayOutputStream(64 * 1024).also { bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }.toByteArray()
        } finally {
            bmp.recycle()
        }
    }.onFailure { Log.w(TAG, "No thumbnail for ${entry.id}: ${it.javaClass.simpleName}") }.getOrNull()

    private fun fit(w: Int, h: Int) = ThumbFit.fit(w, h, STORED_PX)

    /** ImageDecoder applies the EXIF orientation itself. */
    private fun photo(reader: VaultRandomReader): Bitmap? {
        val bytes = ByteArray(reader.length.toInt())
        if (reader.readFully(0, bytes) != bytes.size) return null
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val (w, h) = fit(info.size.width, info.size.height)
            decoder.setTargetSize(w, h)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }

    private fun videoFrame(reader: VaultRandomReader, entry: VaultEntry): Bitmap? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(ReaderDataSource(reader))
            val (w, h) = fit(entry.width, entry.height)
            if (entry.width > 0 && entry.height > 0) {
                mmr.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h)
            } else {
                mmr.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, STORED_PX, STORED_PX)
            }
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun decodeJpeg(jpeg: ByteArray, px: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(jpeg))) { decoder, info, _ ->
            val side = minOf(info.size.width, info.size.height)
            var sample = 1
            while (side / (sample * 2) >= px) sample *= 2
            decoder.setTargetSampleSize(sample)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }

    /** The reader is closed by the caller, not by the retriever. */
    private class ReaderDataSource(private val r: VaultRandomReader) : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int = r.read(position, buffer, offset, size)
        override fun getSize(): Long = r.length
        override fun close() = Unit
    }
}
