package com.iwankurnia.files.feature.clean.data

import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.LocalLoc

/*
 * Clean up's data. Iwan's rule: plain rules only, nothing guessed, no AI. Each rule is a sentence
 * you can read on the screen ("Bigger than 500 MB"), and everything it finds goes to Trash first.
 */

/** One file (or, for empty folders, one folder) a rule found. [modified] is epoch millis. */
data class FoundFile(
    val path: String,
    val size: Long,
    val modified: Long,
    val isDir: Boolean = false,
) {
    val name: String get() = path.trimEnd('/').substringAfterLast('/')

    fun toEntry(): FileEntry = FileEntry(LocalLoc(path), name, isDir, if (isDir) 0 else size, modified)
}

/** The rules, in the order Clean up lists them. CleanListRoute's rule string is the enum name. */
enum class CleanRule(val title: String) {
    DUPLICATES("Duplicates"),
    LARGE("Large files"),
    OLD_DOWNLOADS("Old downloads"),
    USED_APKS("Installers you used"),
    OLD_SCREENSHOTS("Old screenshots"),
    EMPTY_FOLDERS("Empty folders"),
    TRASH("Trash");

    companion object {
        /** The rules that have their own list screen (CleanListRoute). */
        val LISTS = listOf(LARGE, OLD_DOWNLOADS, USED_APKS, OLD_SCREENSHOTS, EMPTY_FOLDERS)

        fun parse(name: String): CleanRule? = entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
    }
}

/**
 * Byte-identical files. [files] are in keep order: the first one is the copy "Keep oldest of
 * each" keeps (oldest modified date; ties go to the shortest path). [key] is the SHA-256.
 */
data class DupGroup(val key: String, val size: Long, val files: List<FoundFile>) {
    val kept: FoundFile get() = files.first()

    /** Bytes freed by clearing every copy but one. */
    val reclaimable: Long get() = size * (files.size - 1).coerceAtLeast(0)
}

/**
 * What one rule found. While [running], the last result (if any) stays so lists don't blank out
 * during "Check again". [bytes] and [count] are what the rule would clear: for duplicates every
 * copy but the kept one of each group, for Trash what is in it.
 */
data class RuleState(
    val running: Boolean = true,
    /** True once the rule finished at least once. */
    val checked: Boolean = false,
    val files: List<FoundFile> = emptyList(),
    val groups: List<DupGroup> = emptyList(),
    val bytes: Long = 0,
    val count: Int = 0,
    /** Plain-language reason the rule couldn't finish. */
    val error: String? = null,
) {
    companion object {
        fun ofFiles(files: List<FoundFile>) = RuleState(
            running = false, checked = true, files = files,
            bytes = files.sumOf { if (it.isDir) 0L else it.size }, count = files.size,
        )

        fun ofGroups(groups: List<DupGroup>) = RuleState(
            running = false, checked = true, groups = groups,
            bytes = groups.sumOf { it.reclaimable }, count = groups.sumOf { it.files.size - 1 },
        )

        fun ofTrash(bytes: Long, count: Int) = RuleState(running = false, checked = true, bytes = bytes, count = count)
    }
}

/** The storage card on Clean up: the phone's free space and what fills the rest. */
data class StorageSummary(
    val totalBytes: Long,
    val freeBytes: Long,
    /** null until the file index has been read. */
    val split: StorageSplit? = null,
) {
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0)
}

/** Bytes by kind on the phone's own storage. "Other" is whatever the used space holds beyond these. */
data class StorageSplit(val images: Long, val videos: Long, val apps: Long, val audio: Long) {
    fun other(used: Long): Long = (used - images - videos - apps - audio).coerceAtLeast(0)
}

/** A storage root with its name, for "Movies › Family" style folder labels. */
data class RootLabel(val path: String, val label: String, val internal: Boolean)
