package com.iwankurnia.files.core.data

import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import java.util.Locale

enum class VolumeKind { INTERNAL, SD, USB }

/** A mounted storage volume: the phone's internal storage, an SD card or a USB drive. */
data class Volume(
    val id: String,
    /** "Phone", "SD card", "USB drive". */
    val label: String,
    /** The maker's name if Android knows it ("SanDisk", "Kingston"), else empty. */
    val description: String,
    val path: String,
    val kind: VolumeKind,
    val totalBytes: Long,
    val freeBytes: Long,
) {
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0)
}

object Volumes {
    /** Mounted volumes, internal first. Cheap enough for the main thread only if called rarely; prefer IO. */
    fun list(context: Context): List<Volume> {
        val sm = context.getSystemService(StorageManager::class.java)
        val out = mutableListOf<Volume>()
        for (v in sm.storageVolumes) {
            if (v.state != Environment.MEDIA_MOUNTED && v.state != Environment.MEDIA_MOUNTED_READ_ONLY) continue
            val dir = v.directory ?: continue
            val desc = v.getDescription(context).orEmpty()
            val kind = when {
                v.isPrimary -> VolumeKind.INTERNAL
                desc.lowercase(Locale.ROOT).contains("usb") -> VolumeKind.USB
                else -> VolumeKind.SD
            }
            val stat = runCatching { StatFs(dir.absolutePath) }.getOrNull()
            out += Volume(
                // A drive with no filesystem UUID falls back to its path, so no two volumes share an id.
                id = v.uuid ?: dir.absolutePath,
                label = when (kind) { VolumeKind.INTERNAL -> "Phone"; VolumeKind.SD -> "SD card"; VolumeKind.USB -> "USB drive" },
                description = if (kind == VolumeKind.INTERNAL) "" else desc.replace(Regex("(?i)\\s*(usb drive|sd card|usb)\\s*"), " ").trim(),
                path = dir.absolutePath,
                kind = kind,
                totalBytes = stat?.totalBytes ?: 0,
                freeBytes = stat?.availableBytes ?: 0,
            )
        }
        return out.sortedBy { it.kind.ordinal }
    }

    fun internalRoot(): String = Environment.getExternalStorageDirectory().absolutePath

    /** The volume a local path lives on, or null. */
    fun of(context: Context, path: String): Volume? = list(context).filter { path == it.path || path.startsWith(it.path + "/") }.maxByOrNull { it.path.length }
}
