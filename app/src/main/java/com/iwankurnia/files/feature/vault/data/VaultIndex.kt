package com.iwankurnia.files.feature.vault.data

import com.iwankurnia.files.core.model.FileKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One file in the vault: what is needed to list it, open it and put it back where it came from.
 *
 * The first block of fields is Gallery's Hidden index entry, unchanged (names and meaning), so an
 * index written by Gallery reads here. The second block is what Files adds for any kind of file.
 */
@Serializable
data class VaultEntry(
    /** Random id; the encrypted file is vault/<id>.bin. */
    val id: String,
    val displayName: String,
    val mimeType: String = "application/octet-stream",
    /** When a photo or video was taken (epoch millis), 0 when unknown. */
    val dateTaken: Long = 0L,
    val dateAdded: Long = 0L,
    /** Plaintext size in bytes. */
    val sizeBytes: Long,
    val width: Int = 0,
    val height: Int = 0,
    /** Folder relative to the storage volume it came from, e.g. "DCIM/Camera/" (MediaStore RELATIVE_PATH style). */
    val relativePath: String = "",
    val isVideo: Boolean = false,
    val durationMs: Long = 0L,
    val orientation: Int = 0,
    /** When it went into the vault (epoch millis). */
    val hiddenAt: Long = 0L,
    // ---- Files (index version 2) ----
    /** Absolute path it had before it went in; empty for items Gallery added without one. */
    val originalPath: String = "",
    /** Last modified time of the original (epoch millis); restored on take out. */
    val modified: Long = 0L,
    /** [FileKind] name; empty means "work it out from the name". */
    val kind: String = "",
    /** Which app put it in: "files" or "gallery". */
    val addedBy: String = ADDED_BY_FILES,
    /** SHA-256 (lowercase hex) of the plaintext, as read back from the encrypted copy when it went in. */
    val sha256: String = "",
    /** The client's own key for this item (e.g. "gallery:<uuid>"), so a retried add finds it; "" if none. */
    val clientKey: String = "",
) {
    val fileKind: FileKind get() = FileKind.entries.firstOrNull { it.name == kind } ?: FileKind.of(displayName)

    companion object {
        const val ADDED_BY_FILES = "files"
        const val ADDED_BY_GALLERY = "gallery"

        /** Ids become file names: only what [java.util.UUID] produces is accepted from outside. */
        private val SAFE_ID = Regex("^[A-Za-z0-9][A-Za-z0-9-]{0,63}$")
        fun isSafeId(id: String): Boolean = SAFE_ID.matches(id)
    }
}

@Serializable
data class VaultIndex(val version: Int = VERSION, val entries: List<VaultEntry> = emptyList()) {
    companion object {
        /** 1 = Gallery's photo-only index; 2 = any file (adds originalPath, modified, kind, addedBy, sha256, clientKey). */
        const val VERSION = 2
    }
}

/** JSON for the index. The vault stores it encrypted (vault/index.bin), never as plain text on disk. */
object VaultIndexCodec {
    internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun encode(index: VaultIndex): String = json.encodeToString(VaultIndex.serializer(), index)
    fun decode(text: String): VaultIndex = json.decodeFromString(VaultIndex.serializer(), text)
}
