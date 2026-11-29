package com.iwankurnia.files.feature.browse.ops

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToLong

/*
 * Plain rules and wording for file operations: name checks, "keep both" names, titles and the
 * progress line. No Android here, so all of it is unit-tested on the JVM.
 */
object NameRules {
    private val DOUBLE_EXTENSIONS = listOf(".tar.gz", ".tar.xz", ".tar.bz2", ".tar.zst")

    /** A trailing " (n)" counter, at most three digits so "Report (2024)" stays a year. */
    private val COUNTER = Regex("^(.*) \\((\\d{1,3})\\)$")

    /** The ".trashed-1700000000-" prefix Android's MediaStore adds to a file it moves to Trash. */
    private val TRASHED_PREFIX = Regex("^\\.trashed-\\d+-")

    /** What is wrong with a typed name, in plain words, or null when it is fine. */
    fun problem(name: String): String? {
        val n = name.trim()
        return when {
            n.isEmpty() -> "Type a name."
            '/' in n -> "A name can't contain /."
            '\u0000' in n -> "That name has a character Android can't use."
            n == "." || n == ".." -> "That name is reserved. Try another one."
            n.toByteArray(Charsets.UTF_8).size > 255 -> "That name is too long."
            else -> null
        }
    }

    /**
     * Splits a file name into its base and extension: "a.txt" → ("a", ".txt"),
     * "archive.tar.gz" → ("archive", ".tar.gz"), ".bashrc" → (".bashrc", ""). Folders keep the
     * whole name as the base.
     */
    fun splitExtension(name: String, isDir: Boolean = false): Pair<String, String> {
        if (isDir) return name to ""
        val lower = name.lowercase(Locale.ROOT)
        for (d in DOUBLE_EXTENSIONS) {
            if (lower.endsWith(d) && name.length > d.length) return name.dropLast(d.length) to name.takeLast(d.length)
        }
        val i = name.lastIndexOf('.')
        return if (i <= 0 || i == name.length - 1) name to "" else name.substring(0, i) to name.substring(i)
    }

    /** How much of a name the rename field preselects: the base without the extension. */
    fun selectionEnd(name: String, isDir: Boolean): Int = splitExtension(name, isDir).first.length

    /**
     * The first free "keep both" name: "a.txt" → "a (1).txt", then "a (2).txt";
     * "archive.tar.gz" → "archive (1).tar.gz"; "a (1).txt" → "a (2).txt". [taken] answers whether
     * a candidate already exists at the destination.
     */
    fun keepBothName(name: String, isDir: Boolean, taken: (String) -> Boolean): String {
        val (base0, ext) = splitExtension(name, isDir)
        val m = COUNTER.matchEntire(base0)
        val base = m?.groupValues?.get(1) ?: base0
        var i = (m?.groupValues?.get(2)?.toIntOrNull() ?: 0) + 1
        while (true) {
            val candidate = "$base ($i)$ext"
            if (!taken(candidate)) return candidate
            i++
        }
    }

    /** [keepBothName] against a set of names already there (compared ignoring case, like phone storage). */
    fun keepBothName(name: String, isDir: Boolean, existing: Collection<String>): String {
        val lower = existing.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        return keepBothName(name, isDir) { it.lowercase(Locale.ROOT) in lower }
    }

    /** "IMG_1.jpg" from ".trashed-1767225600-IMG_1.jpg"; other names come back unchanged. */
    fun stripTrashedPrefix(name: String): String = name.replaceFirst(TRASHED_PREFIX, "").ifEmpty { name }
}

/** Titles for the progress card and the notification. */
object OpTitles {
    /**
     * "Copying 3 items to Documents", "Moving Wedding 2024.mp4 to phone"; finished:
     * "Copied 3 items to Documents".
     */
    fun of(move: Boolean, count: Int, singleName: String?, dest: String, finished: Boolean = false): String {
        val verb = when {
            move && finished -> "Moved"
            move -> "Moving"
            finished -> "Copied"
            else -> "Copying"
        }
        val what = if (count == 1 && singleName != null) singleName else if (count == 1) "1 item" else "$count items"
        return "$verb $what to $dest"
    }
}

/** The second line of a running operation: "4.6 of 12.1 GB · 21 MB/s · about 6 min left". */
object ProgressText {
    fun line(done: Long, total: Long, bytesPerSecond: Long): String {
        if (total <= 0) return "Getting ready…"
        val parts = mutableListOf(amounts(done, total))
        if (bytesPerSecond > 0) {
            parts += speed(bytesPerSecond)
            eta(total - done, bytesPerSecond)?.let { parts += it }
        }
        return parts.joinToString(" · ")
    }

    fun line(p: OpProgress): String = line(p.doneBytes, p.totalBytes, p.bytesPerSecond)

    /** "4.6 of 12.1 GB": both numbers in the unit of the total (decimal units, like Android's Settings). */
    fun amounts(done: Long, total: Long): String {
        val d = done.coerceIn(0, total)
        return when {
            total >= 1_000_000_000_000 -> String.format(Locale.UK, "%.1f of %.1f TB", d / 1e12, total / 1e12)
            total >= 1_000_000_000 -> String.format(Locale.UK, "%.1f of %.1f GB", d / 1e9, total / 1e9)
            total >= 1_000_000 -> String.format(Locale.UK, "%.1f of %.1f MB", d / 1e6, total / 1e6)
            total >= 1_000 -> String.format(Locale.UK, "%.0f of %.0f KB", d / 1e3, total / 1e3)
            else -> "$d of $total B"
        }
    }

    /** "21 MB/s", "4.2 MB/s", "640 KB/s". */
    fun speed(bps: Long): String = when {
        bps >= 1_000_000_000 -> String.format(Locale.UK, "%.1f GB/s", bps / 1e9)
        bps >= 10_000_000 -> String.format(Locale.UK, "%.0f MB/s", bps / 1e6)
        bps >= 1_000_000 -> String.format(Locale.UK, "%.1f MB/s", bps / 1e6)
        bps >= 1_000 -> String.format(Locale.UK, "%.0f KB/s", bps / 1e3)
        else -> "$bps B/s"
    }

    /** "less than a minute left", "about 6 min left", "about 1 h 20 min left"; null when unknown. */
    fun eta(remainingBytes: Long, bps: Long): String? {
        if (bps <= 0) return null
        if (remainingBytes <= 0) return "less than a minute left"
        val secs = ceil(remainingBytes.toDouble() / bps).toLong()
        return when {
            secs < 60 -> "less than a minute left"
            secs < 3600 -> "about ${ceil(secs / 60.0).toLong()} min left"
            else -> {
                val h = secs / 3600
                val m = ((secs % 3600) / 60.0).roundToLong()
                if (m == 0L) "about $h h left" else if (m == 60L) "about ${h + 1} h left" else "about $h h $m min left"
            }
        }
    }
}

/** Wording for the Trash screen. */
object TrashText {
    private const val DAY_MS = 24L * 60 * 60 * 1000

    /** Whole days until Android deletes an item for good (rounded up; 0 = today). */
    fun daysLeft(expiresAt: Long, now: Long): Int =
        if (expiresAt <= now) 0 else ceil((expiresAt - now).toDouble() / DAY_MS).toInt()

    /** "Goes today", "1 day left", "19 days left". */
    fun chip(days: Int): String = when {
        days <= 0 -> "Goes today"
        days == 1 -> "1 day left"
        else -> "$days days left"
    }

    /** True for the chip in the warning colours. */
    fun soon(days: Int): Boolean = days <= 3

    /** "Going this week" (7 days or fewer) or "Later". */
    fun group(days: Int): String = if (days <= 7) "Going this week" else "Later"
}

/**
 * Transfer speed smoothed so the number doesn't jump around: an exponential moving average of
 * samples taken at least [minIntervalMs] apart. [clock] is in milliseconds and injectable for tests.
 */
class SpeedMeter(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val minIntervalMs: Long = 500,
    private val alpha: Double = 0.3,
) {
    private var lastTime = -1L
    private var lastBytes = 0L
    private var smoothed = -1.0

    /** Bytes per second after [doneBytes] in total have been moved. */
    fun sample(doneBytes: Long): Long {
        val now = clock()
        if (lastTime < 0) {
            lastTime = now
            lastBytes = doneBytes
            return 0
        }
        val dt = now - lastTime
        if (dt < minIntervalMs) return smoothed.coerceAtLeast(0.0).toLong()
        val rate = (doneBytes - lastBytes).coerceAtLeast(0) * 1000.0 / dt
        smoothed = if (smoothed < 0) rate else alpha * rate + (1 - alpha) * smoothed
        lastTime = now
        lastBytes = doneBytes
        return smoothed.toLong()
    }
}
