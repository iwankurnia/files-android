package com.iwankurnia.files.feature.browse

import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.formatCount
import com.iwankurnia.files.core.ui.formatWhen
import com.iwankurnia.files.core.ui.itemsLabel
import java.util.Calendar

/*
 * Pure logic for the read side of feature.browse: sorting, row text, date groups, breadcrumbs.
 * No Android types here, so it is unit-tested on the JVM.
 */

private const val DAY = 86_400_000L

/** Sort keys on Browse. "Ascending" is by the raw value: A first, oldest first, smallest first. */
enum class SortKey(val label: String, private val ascWord: String, private val descWord: String, val defaultAscending: Boolean) {
    NAME("Name", "A to Z", "Z to A", true),
    DATE("Date", "Oldest", "Newest", false),
    SIZE("Size", "Smallest", "Largest", false),
    TYPE("Type", "A to Z", "Z to A", true);

    /** The order chip's words: "A to Z", "Newest", "Largest"… */
    fun word(ascending: Boolean): String = if (ascending) ascWord else descWord
}

/**
 * Case-insensitive name order that puts "IMG_2" before "IMG_10". Only '0'..'9' count as digits:
 * other scripts' digits (full-width, Arabic-Indic…) compare as plain characters, which keeps the
 * order consistent (mixing them in made cycles, and sorting could throw).
 */
object NaturalOrder : Comparator<String> {
    private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isAsciiDigit() && cb.isAsciiDigit()) {
                val si = i
                val sj = j
                while (i < a.length && a[i].isAsciiDigit()) i++
                while (j < b.length && b[j].isAsciiDigit()) j++
                val na = a.substring(si, i).trimStart('0')
                val nb = b.substring(sj, j).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val c = na.compareTo(nb)
                if (c != 0) return c
            } else {
                val c = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (c != 0) return c
                i++
                j++
            }
        }
        val rest = (a.length - i) - (b.length - j)
        return if (rest != 0) rest else a.compareTo(b)
    }
}

/** Sorts a listing. Folders first when [foldersFirst]; folders sort by item count under Size. */
fun sortEntries(list: List<FileEntry>, key: SortKey, ascending: Boolean, foldersFirst: Boolean): List<FileEntry> {
    val byName = Comparator<FileEntry> { a, b -> NaturalOrder.compare(a.name, b.name) }
    val base: Comparator<FileEntry> = when (key) {
        SortKey.NAME -> byName
        SortKey.DATE -> compareBy<FileEntry> { it.modified }.then(byName)
        SortKey.SIZE -> compareBy<FileEntry> { if (it.isDir) (it.childCount ?: 0).toLong() else it.size }.then(byName)
        SortKey.TYPE -> compareBy<FileEntry> { if (it.isDir) "" else it.extension }.then(byName)
    }
    val ordered = if (ascending) base else base.reversed()
    return if (foldersFirst) list.sortedWith(compareBy<FileEntry> { !it.isDir }.then(ordered)) else list.sortedWith(ordered)
}

/** Second line of a Browse row: "12 items · Yesterday" or "412 KB · Today". */
fun entryMeta(e: FileEntry, now: Long): String {
    val parts = if (e.isDir) listOfNotNull(e.childCount?.let(::itemsLabel), formatWhen(e.modified, now))
    else listOf(formatBytes(e.size), formatWhen(e.modified, now))
    return parts.filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { if (e.isDir) "Folder" else "" }
}

/** Under a grid tile: "212 items" or "3.4 MB". */
fun entryShort(e: FileEntry): String = if (e.isDir) e.childCount?.let(::itemsLabel) ?: "Folder" else formatBytes(e.size)

/** Browse subtitle for an ordinary folder: "212 items · 3.4 GB". */
fun folderSummary(items: List<FileEntry>): String {
    val bytes = items.filter { !it.isDir }.sumOf { it.size }
    return if (bytes > 0) "${itemsLabel(items.size)} · ${formatBytes(bytes)}" else itemsLabel(items.size)
}

/** The date groups on a category list. */
enum class AgeGroup(val title: String) { WEEK("This week"), MONTH("This month"), EARLIER("Earlier") }

/** Last 7 days → This week; the rest of this calendar month → This month; older → Earlier. */
fun ageGroup(modified: Long, now: Long): AgeGroup {
    if (now - modified < 7 * DAY) return AgeGroup.WEEK
    val a = Calendar.getInstance().apply { timeInMillis = modified }
    val b = Calendar.getInstance().apply { timeInMillis = now }
    return if (a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.MONTH) == b.get(Calendar.MONTH)) AgeGroup.MONTH else AgeGroup.EARLIER
}

/** Finer "when" for the Recent cards: "Just now", "2 min ago", "1 h ago", then the usual dates. */
fun recentWhen(millis: Long, now: Long): String {
    if (millis <= 0) return ""
    val diff = now - millis
    val sameDay = Calendar.getInstance().apply { timeInMillis = millis }.get(Calendar.DAY_OF_YEAR) ==
        Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.DAY_OF_YEAR)
    return when {
        diff < 0 -> formatWhen(millis, now)
        diff < 60_000 -> "Just now"
        diff < 3_600_000 -> "${diff / 60_000} min ago"
        diff < DAY && sameDay -> "${diff / 3_600_000} h ago"
        else -> formatWhen(millis, now)
    }
}

/** A storage root with its name: a volume ("/storage/emulated/0", "Phone") or a network place. */
data class Root(val path: String, val label: String)

private fun isUnder(path: String, root: String): Boolean {
    val r = root.trimEnd('/')
    return path == root || path.trimEnd('/') == r || path.startsWith("$r/")
}

/** The deepest root that holds [path]. */
fun rootOf(path: String, roots: List<Root>): Root? = roots.filter { isUnder(path, it.path) }.maxByOrNull { it.path.length }

/** Folder names between [root] and [path]: ("Pictures", "Scans"). */
fun relativeSegments(path: String, root: String): List<String> {
    val r = root.trimEnd('/')
    return path.trimEnd('/').removePrefix(r).split('/').filter { it.isNotEmpty() }
}

/**
 * "Phone › Download", "Phone › … › Pictures › Scans": the root's name and the last [tail] folders
 * of [folderPath]. Paths outside every root show the folder's own name.
 */
fun folderTrail(folderPath: String, roots: List<Root>, tail: Int = 2): String {
    val root = rootOf(folderPath, roots) ?: return folderPath.trimEnd('/').substringAfterLast('/').ifEmpty { folderPath }
    val segs = relativeSegments(folderPath, root.path)
    val shown = if (segs.size > tail) listOf("…") + segs.takeLast(tail) else segs
    return (listOf(root.label) + shown).joinToString(" › ")
}

/** Just the folders inside the root ("Documents › Work"), or the root's name for files at the top. */
fun folderInside(folderPath: String, roots: List<Root>, tail: Int = 2): String {
    val root = rootOf(folderPath, roots) ?: return folderPath.trimEnd('/').substringAfterLast('/').ifEmpty { folderPath }
    val segs = relativeSegments(folderPath, root.path)
    return when {
        segs.isEmpty() -> root.label
        segs.size > tail -> (listOf("…") + segs.takeLast(tail)).joinToString(" › ")
        else -> segs.joinToString(" › ")
    }
}

/** The name of a file's folder ("Camera"), or the root's name when it sits at the top ("Phone"). */
fun parentLabel(path: String, roots: List<Root>): String {
    val parent = path.trimEnd('/').substringBeforeLast('/', "")
    val root = rootOf(parent, roots)
    return if (root != null && relativeSegments(parent, root.path).isEmpty()) root.label
    else parent.substringAfterLast('/').ifEmpty { "/" }
}

/** One breadcrumb chip. */
data class Crumb(val label: String, val loc: Loc)

/**
 * Breadcrumbs from [rootPath] (shown as [rootLabel]) down to [path]. A path outside the root
 * gets a single chip with its own name.
 */
fun crumbsFor(path: String, rootPath: String, rootLabel: String, make: (String) -> Loc): List<Crumb> {
    val root = rootPath.trimEnd('/')
    val p = path.trimEnd('/')
    if (p != root && !p.startsWith("$root/")) return listOf(Crumb(p.substringAfterLast('/').ifEmpty { path }, make(path)))
    val out = mutableListOf(Crumb(rootLabel, make(rootPath)))
    var cur = root
    p.removePrefix(root).split('/').filter { it.isNotEmpty() }.forEach { seg ->
        cur = "$cur/$seg"
        out += Crumb(seg, make(cur))
    }
    return out
}

/** What a file is, in words, for Details: "PDF document", "Spreadsheet". */
fun kindName(kind: FileKind): String = when (kind) {
    FileKind.FOLDER -> "Folder"
    FileKind.IMAGE -> "Image"
    FileKind.VIDEO -> "Video"
    FileKind.AUDIO -> "Audio"
    FileKind.PDF -> "PDF document"
    FileKind.DOC -> "Word document"
    FileKind.SHEET -> "Spreadsheet"
    FileKind.SLIDES -> "Presentation"
    FileKind.TEXT -> "Text file"
    FileKind.EBOOK -> "eBook"
    FileKind.ARCHIVE -> "Archive"
    FileKind.APK -> "Android app package"
    FileKind.OTHER -> "File"
}

/** "412 KB (421,884 bytes)". */
fun exactSize(bytes: Long): String = "${formatBytes(bytes)} (${formatCount(bytes)} ${if (bytes == 1L) "byte" else "bytes"})"

/** "9f2c 41e0 7ab3 …": hex in groups of four for reading aloud and comparing. */
fun groupHex(hex: String): String = hex.lowercase().chunked(4).joinToString(" ")

/** "a", "a and b", "a, b and c". */
fun joinWithAnd(items: List<String>): String = when (items.size) {
    0 -> ""
    1 -> items[0]
    else -> items.dropLast(1).joinToString(", ") + " and " + items.last()
}
