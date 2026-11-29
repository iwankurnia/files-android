package com.iwankurnia.files.feature.clean.data

import com.iwankurnia.files.core.model.extensionOf
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.formatCount
import java.util.Locale

/*
 * The rules as plain functions over plain data (unit-tested). The Android side (CleanScanner)
 * only gathers the facts: file sizes and dates from MediaStore, installed versions from
 * PackageManager, folders from the disk.
 */

object RuleChecks {
    const val DAY_MS = 86_400_000L

    /** Clean up's megabyte, the same decimal unit as the sizes on screen. */
    const val MB = 1_000_000L

    /** Screenshots are "old" after this many days (fixed; not a setting). */
    const val SCREENSHOT_DAYS = 60

    /** Large files: strictly bigger than the limit (500 MB means 500,000,000 bytes). */
    fun isLarge(size: Long, limitMb: Int): Boolean = size > limitMb.toLong() * MB

    /** True when [time] is known and more than [days] whole days before [now]. Unknown dates (0) never count. */
    fun olderThan(time: Long, days: Int, now: Long): Boolean = time > 0 && now - time > days.toLong() * DAY_MS

    /**
     * When a download was last touched: the later of its modified date and its last access, if
     * the file system keeps one. Android often doesn't (noatime), so this is mostly the modified date.
     */
    fun lastUse(modified: Long, accessed: Long?): Long = maxOf(modified, accessed ?: 0L)

    /** The path's segments below the storage root it lives on ("Download", "x.pdf"), or null when it is on no root. */
    fun segmentsBelow(path: String, roots: List<String>): List<String>? {
        val root = roots.map { it.trimEnd('/') }
            .filter { path.startsWith("$it/") }
            .maxByOrNull { it.length } ?: return null
        return path.removePrefix(root).split('/').filter { it.isNotEmpty() }
    }

    /** In Download (any depth) on any drive. */
    fun isInDownload(path: String, roots: List<String>): Boolean {
        val segs = segmentsBelow(path, roots) ?: return false
        return segs.size >= 2 && segs[0].equals("Download", ignoreCase = true)
    }

    /** In Pictures/Screenshots or DCIM/Screenshots (any depth) on any drive. */
    fun isInScreenshots(path: String, roots: List<String>): Boolean {
        val segs = segmentsBelow(path, roots) ?: return false
        return segs.size >= 3 &&
            (segs[0].equals("Pictures", ignoreCase = true) || segs[0].equals("DCIM", ignoreCase = true)) &&
            segs[1].equals("Screenshots", ignoreCase = true)
    }

    /** Plain APK files (split bundles like .apks and .xapk can't be read by Android's parser). */
    fun isApk(name: String): Boolean = extensionOf(name) == "apk"
}

/** "Installers you used": the app inside the APK is installed, at the same or a newer version. */
object ApkRule {
    fun isUsed(installedVersion: Long?, apkVersion: Long?): Boolean =
        installedVersion != null && apkVersion != null && installedVersion >= apkVersion
}

/** The list rules over the file index. Each returns its files in the order the list shows them. */
object RuleEngine {
    fun large(files: List<FoundFile>, limitMb: Int): List<FoundFile> =
        files.filter { !it.isDir && RuleChecks.isLarge(it.size, limitMb) }.sortedByDescending { it.size }

    /** Files in Download not changed for [days]; [lastUse] maps a path to its later-of modified/accessed time. */
    fun oldDownloads(files: List<FoundFile>, roots: List<String>, days: Int, now: Long, lastUse: (FoundFile) -> Long = { it.modified }): List<FoundFile> =
        files.asSequence()
            .filter { !it.isDir && RuleChecks.isInDownload(it.path, roots) }
            .map { it to lastUse(it) }
            .filter { (_, used) -> RuleChecks.olderThan(used, days, now) }
            .sortedBy { (_, used) -> used }
            .map { (f, _) -> f }
            .toList()

    fun oldScreenshots(files: List<FoundFile>, roots: List<String>, now: Long, days: Int = RuleChecks.SCREENSHOT_DAYS): List<FoundFile> =
        files.filter { !it.isDir && RuleChecks.isInScreenshots(it.path, roots) && RuleChecks.olderThan(it.modified, days, now) }
            .sortedBy { it.modified }

    fun apks(files: List<FoundFile>): List<FoundFile> = files.filter { !it.isDir && RuleChecks.isApk(it.name) }
}

/** What "You could free" adds up: every file any rule found, each counted once, plus the Trash. */
object CleanSummary {
    fun couldFree(rules: Map<CleanRule, RuleState>): Long {
        val seen = HashMap<String, Long>()
        rules[CleanRule.DUPLICATES]?.groups?.forEach { g -> g.files.drop(1).forEach { seen[it.path] = it.size } }
        for (rule in listOf(CleanRule.LARGE, CleanRule.OLD_DOWNLOADS, CleanRule.USED_APKS, CleanRule.OLD_SCREENSHOTS)) {
            rules[rule]?.files?.forEach { if (!it.isDir) seen[it.path] = it.size }
        }
        return seen.values.sum() + (rules[CleanRule.TRASH]?.bytes ?: 0L)
    }
}

/** Folder labels like the design's "Movies › Family". */
object PathLabels {
    /**
     * The folders a file sits in, below its drive: "Movies › Family", "… › Pictures › Bali" when
     * deeper than [tail]. Files at the top of a drive show the drive ("Phone"). Drives other than
     * the phone's own storage lead with their name ("SD card › Download").
     */
    fun folderOf(path: String, roots: List<RootLabel>, tail: Int = 2): String {
        val parent = path.trimEnd('/').substringBeforeLast('/', "")
        val root = roots.filter { parent == it.path.trimEnd('/') || parent.startsWith(it.path.trimEnd('/') + "/") }
            .maxByOrNull { it.path.length }
            ?: return parent.substringAfterLast('/').ifEmpty { "/" }
        val segs = parent.removePrefix(root.path.trimEnd('/')).split('/').filter { it.isNotEmpty() }
        if (segs.isEmpty()) return root.label
        val shown = if (segs.size > tail) listOf("…") + segs.takeLast(tail) else segs
        return (if (root.internal) shown else listOf(root.label) + shown).joinToString(" › ")
    }
}

/** Every sentence and number format Clean up shows (unit-tested). */
object CleanText {
    const val DUPLICATES_EXPLAINED = "Same contents, checked byte by byte. Keeps one of each."

    /** Settings' choices: 100 → "100 MB", 1000 → "1 GB". */
    fun limitLabel(mb: Int): String = if (mb >= 1000 && mb % 1000 == 0) "${mb / 1000} GB" else "$mb MB"

    fun explanation(rule: CleanRule, largeLimitMb: Int, oldDownloadDays: Int): String = when (rule) {
        CleanRule.DUPLICATES -> DUPLICATES_EXPLAINED
        CleanRule.LARGE -> "Bigger than ${limitLabel(largeLimitMb)}"
        CleanRule.OLD_DOWNLOADS -> "In Download and not changed for $oldDownloadDays days"
        CleanRule.USED_APKS -> "APKs for apps that are already installed"
        CleanRule.OLD_SCREENSHOTS -> "Older than ${RuleChecks.SCREENSHOT_DAYS} days"
        CleanRule.EMPTY_FOLDERS -> "Nothing inside, not even hidden files"
        CleanRule.TRASH -> "Already deleted, waiting out 30 days"
    }

    fun files(n: Int): String = if (n == 1) "1 file" else "${formatCount(n)} files"

    fun folders(n: Int): String = if (n == 1) "1 folder" else "${formatCount(n)} folders"

    /** Duplicates that changed since the check, so they weren't cleared. */
    fun leftAlone(n: Int): String =
        if (n == 1) "1 file was left alone: its copies changed since the check. Check again to see them."
        else "${formatCount(n)} files were left alone: their copies changed since the check. Check again to see them."

    /**
     * The right-hand amount on a rule row: ("2.4 GB", "186 files"), for empty folders
     * ("23", "folders"), and ("None", "") when the rule found nothing.
     */
    fun amount(rule: CleanRule, bytes: Long, count: Int): Pair<String, String> = when {
        count == 0 -> "None" to ""
        rule == CleanRule.EMPTY_FOLDERS -> formatCount(count) to (if (count == 1) "folder" else "folders")
        else -> formatBytes(bytes) to files(count)
    }

    fun couldFree(bytes: Long): String = "You could free ${formatBytes(bytes)}"

    /**
     * The big bottom action. Files: "Move 4 to Trash · 1.3 GB", or with Trash off "Delete 4 for
     * good · 1.3 GB". Folders can't go to Trash: "Remove 3 empty folders".
     */
    fun clearAction(count: Int, bytes: Long, useTrash: Boolean, folders: Boolean = false, none: String = "Nothing selected"): String = when {
        count == 0 -> none
        folders -> if (count == 1) "Remove 1 empty folder" else "Remove ${formatCount(count)} empty folders"
        useTrash -> "Move ${formatCount(count)} to Trash · ${formatBytes(bytes)}"
        else -> "Delete ${formatCount(count)} for good · ${formatBytes(bytes)}"
    }

    /** What the toast says once it is done. */
    fun cleared(count: Int, toTrash: Boolean, folders: Boolean): String = when {
        folders -> if (count == 1) "Removed 1 empty folder." else "Removed ${formatCount(count)} empty folders."
        toTrash -> "Moved ${files(count)} to Trash."
        else -> "Deleted ${files(count)} for good."
    }

    /** A duplicate group's header: "12.1 GB × 3". */
    fun groupMeta(size: Long, copies: Int): String = "${formatBytes(size)} × $copies"

    /** The note under the rules. */
    fun footnote(useTrash: Boolean): String =
        if (useTrash) "Everything you clear goes to Trash first. Change the limits in Settings."
        else "Trash is off, so what you clear is deleted for good, after one question. Change this and the limits in Settings."

    /** The legend's unit: GB when the biggest part is at least 1 GB, else MB. */
    fun legendUnit(values: List<Long>): String = if ((values.maxOrNull() ?: 0L) >= 1_000_000_000L) "GB" else "MB"

    /** A legend number in [unit] with one decimal: "38.4", "0.3". */
    fun legendNumber(bytes: Long, unit: String): String {
        val div = if (unit == "GB") 1e9 else 1e6
        return String.format(Locale.UK, "%.1f", bytes.coerceAtLeast(0) / div)
    }

    /** The storage bar for screen readers: "Images 38.4 GB, videos 21.8 GB, …, free 41.6 GB". */
    fun storageDescription(split: StorageSplit, used: Long, free: Long): String {
        val f: (Long) -> String = ::formatBytes
        return "Images ${f(split.images)}, videos ${f(split.videos)}, apps ${f(split.apps)}, " +
            "audio ${f(split.audio)}, other ${f(split.other(used))}, free ${f(free)}"
    }

}
