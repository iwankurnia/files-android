package com.iwankurnia.files.feature.vault

import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.formatCount

/** The vault's filter chips (Vault.dc.html), with the kinds each one shows. */
internal enum class VaultFilter(val label: String) {
    ALL("All"),
    DOCUMENTS("Documents"),
    IMAGES("Images"),
    VIDEOS("Videos"),
    AUDIO("Audio"),
    OTHER("Other");

    fun matches(kind: FileKind): Boolean = when (this) {
        ALL -> true
        DOCUMENTS -> kind in DOCUMENT_KINDS
        IMAGES -> kind == FileKind.IMAGE
        VIDEOS -> kind == FileKind.VIDEO
        AUDIO -> kind == FileKind.AUDIO
        OTHER -> kind !in DOCUMENT_KINDS && kind != FileKind.IMAGE && kind != FileKind.VIDEO && kind != FileKind.AUDIO
    }

    companion object {
        private val DOCUMENT_KINDS = setOf(FileKind.PDF, FileKind.DOC, FileKind.SHEET, FileKind.SLIDES, FileKind.TEXT, FileKind.EBOOK)
    }
}

/** "8 files · 1.3 GB · AES-256, on this phone only". */
internal fun vaultSummary(count: Int, bytes: Long): String = when (count) {
    0 -> "No files yet · AES-256, on this phone only"
    1 -> "1 file · ${formatBytes(bytes)} · AES-256, on this phone only"
    else -> "${formatCount(count)} files · ${formatBytes(bytes)} · AES-256, on this phone only"
}
