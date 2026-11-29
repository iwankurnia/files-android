package com.iwankurnia.files.feature.browse.search

import com.iwankurnia.files.core.data.VolumeKind
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.feature.browse.data.KindExtensions
import com.iwankurnia.files.feature.browse.joinWithAnd
import java.util.Calendar

/*
 * Search's pure logic: the filters, highlighting a match, content snippets and the count line.
 * Unit-tested on the JVM.
 */

private const val DAY = 86_400_000L

enum class TypeFilter(val label: String, val kinds: Set<FileKind>) {
    ANY("Any type", emptySet()),
    DOCUMENTS("Documents", setOf(FileKind.PDF, FileKind.DOC, FileKind.SHEET, FileKind.SLIDES, FileKind.TEXT, FileKind.EBOOK)),
    IMAGES("Images", setOf(FileKind.IMAGE)),
    VIDEOS("Videos", setOf(FileKind.VIDEO)),
    AUDIO("Audio", setOf(FileKind.AUDIO)),
    ARCHIVES("Archives", setOf(FileKind.ARCHIVE)),
    FOLDERS("Folders", setOf(FileKind.FOLDER));

    /** Extensions for the SQL pre-filter (empty for ANY and FOLDERS). */
    val extensions: List<String> get() = kinds.filter { it != FileKind.FOLDER }.flatMap { KindExtensions.of(it) }
}

enum class TimeFilter(val label: String) {
    ANY("Any time"), TODAY("Today"), WEEK("This week"), MONTH("This month"), YEAR("This year");

    /** Earliest modified time that passes, epoch millis; 0 for ANY. */
    fun since(now: Long): Long = when (this) {
        ANY -> 0
        TODAY -> Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        WEEK -> now - 7 * DAY
        MONTH -> now - 30 * DAY
        YEAR -> now - 365 * DAY
    }
}

/** Decimal units, like the sizes the app shows. */
enum class SizeFilter(val label: String, val minBytes: Long) {
    ANY("Any size", -1), OVER_10MB("Over 10 MB", 10_000_000), OVER_100MB("Over 100 MB", 100_000_000), OVER_1GB("Over 1 GB", 1_000_000_000)
}

/** Where to look. Everywhere = every mounted volume on the phone (network places only when picked). */
sealed interface Where {
    val label: String

    data object Everywhere : Where { override val label = "Everywhere" }
    data class OnVolume(val kind: VolumeKind, override val label: String) : Where
    data class OnPlace(val id: String, override val label: String) : Where
}

data class SearchFilters(
    val type: TypeFilter = TypeFilter.ANY,
    val time: TimeFilter = TimeFilter.ANY,
    val size: SizeFilter = SizeFilter.ANY,
    val where: Where = Where.Everywhere,
) {
    /** True when only the query decides (nothing narrowed). */
    val isDefault: Boolean get() = type == TypeFilter.ANY && time == TimeFilter.ANY && size == SizeFilter.ANY && where == Where.Everywhere

    /** Type, time and size checks (where is decided by which sources get searched). */
    fun matches(e: FileEntry, now: Long): Boolean {
        val typeOk = when (type) {
            TypeFilter.ANY -> true
            TypeFilter.FOLDERS -> e.isDir
            else -> !e.isDir && e.kind in type.kinds
        }
        if (!typeOk) return false
        if (time != TimeFilter.ANY && e.modified < time.since(now)) return false
        if (size != SizeFilter.ANY && (e.isDir || e.size <= size.minBytes)) return false
        return true
    }
}

/** A name split around the first case-insensitive match of the query. */
data class Highlight(val before: String, val match: String, val after: String)

fun highlight(text: String, query: String): Highlight? {
    val q = query.trim()
    if (q.isEmpty()) return null
    val i = text.indexOf(q, ignoreCase = true)
    if (i < 0) return null
    return Highlight(text.substring(0, i), text.substring(i, i + q.length), text.substring(i + q.length))
}

/** A short piece of a file's text around a match, for the result row. */
data class Snippet(val before: String, val match: String, val after: String, val cutStart: Boolean, val cutEnd: Boolean)

private val WS = Regex("\\s+")

/**
 * The text around the first match of [query] in [text]: about [before] characters before and
 * [after] after, whitespace collapsed, cut at word boundaries. Null when there is no match.
 */
fun snippetOf(text: String, query: String, before: Int = 40, after: Int = 60): Snippet? {
    val q = query.trim().replace(WS, " ")
    if (q.isEmpty()) return null
    val raw = text.indexOf(q, ignoreCase = true)
    if (raw < 0) {
        // The words may be split by line breaks or double spaces in the file.
        val flat = text.replace(WS, " ")
        return if (flat != text && flat.indexOf(q, ignoreCase = true) >= 0) snippetOf(flat, q, before, after) else null
    }
    // Work on a window around the hit so huge one-line files stay cheap.
    val from = (raw - before * 3).coerceAtLeast(0)
    val to = (raw + q.length + after * 3).coerceAtMost(text.length)
    val window = text.substring(from, to).replace(WS, " ")
    val j = window.indexOf(q, ignoreCase = true)
    if (j < 0) return null
    var startIdx = (j - before).coerceAtLeast(0)
    var endIdx = (j + q.length + after).coerceAtMost(window.length)
    // Cut at word boundaries when the window was trimmed mid-word.
    if (startIdx > 0 && window[startIdx - 1] != ' ') {
        val sp = window.indexOf(' ', startIdx)
        if (sp in startIdx until j) startIdx = sp + 1
    }
    if (endIdx < window.length && window[endIdx] != ' ') {
        val sp = window.lastIndexOf(' ', endIdx)
        if (sp > j + q.length) endIdx = sp
    }
    val pre = window.substring(startIdx, j).trimStart()
    val post = window.substring(j + q.length, endIdx).trimEnd()
    return Snippet(
        before = pre,
        match = window.substring(j, j + q.length),
        after = post,
        cutStart = from > 0 || startIdx > 0,
        cutEnd = to < text.length || endIdx < window.length,
    )
}

/** How a volume is named inside the count line: "phone", "SD card", "USB". */
fun countName(kind: VolumeKind): String = when (kind) {
    VolumeKind.INTERNAL -> "phone"
    VolumeKind.SD -> "SD card"
    VolumeKind.USB -> "USB"
}

/**
 * "6 results across phone, SD card and USB", "1 result on Home NAS", "Searching…".
 * [mounted] are the volume kinds Everywhere covers.
 */
fun resultCountLine(count: Int, where: Where, mounted: List<VolumeKind>, searching: Boolean): String {
    if (searching && count == 0) return "Searching…"
    val n = if (count == 1) "1 result" else "$count results"
    val place = when (where) {
        Where.Everywhere -> {
            val names = mounted.distinct().map(::countName)
            if (names.size <= 1) "on ${names.firstOrNull() ?: "phone"}" else "across ${joinWithAnd(names)}"
        }
        is Where.OnVolume -> "on ${where.label}"
        is Where.OnPlace -> "on ${where.label}"
    }
    return "$n $place"
}
