package com.iwankurnia.files.feature.browse.data

import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.core.model.extensionOf

/*
 * Which file names belong to which Home category, and the SQL that pre-filters MediaStore rows
 * by extension. The lists mirror FileKind (core.model); a unit test keeps them in step.
 */

object KindExtensions {
    val IMAGE = listOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "avif", "dng")

    /** "ts" is TypeScript (TEXT) in FileKind, so it is not listed here. */
    val VIDEO = listOf("mp4", "mkv", "mov", "webm", "3gp", "avi", "m4v")
    val AUDIO = listOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "amr", "mid", "wma")
    val PDF = listOf("pdf")
    val DOC = listOf("doc", "docx", "odt", "rtf")
    val SHEET = listOf("xls", "xlsx", "ods", "csv")
    val SLIDES = listOf("ppt", "pptx", "odp", "key")
    val TEXT = listOf(
        "txt", "md", "log", "json", "xml", "yml", "yaml", "ini", "conf", "cfg", "kt", "java", "py",
        "js", "ts", "sh", "html", "htm", "css", "srt", "vtt", "properties", "gradle", "toml", "vcf",
    )
    val EBOOK = listOf("epub", "mobi", "azw3", "fb2")

    /** "gz"/"xz"/"bz2" also catch .tar.gz and friends. */
    val ARCHIVE = listOf("zip", "7z", "rar", "tar", "gz", "tgz", "xz", "txz", "bz2", "tbz2", "jar")
    val APK = listOf("apk", "apks", "xapk")

    /** Office files whose text sits in XML inside a zip. */
    val OFFICE_XML = listOf("docx", "xlsx", "pptx", "odt", "ods", "odp")

    fun of(kind: FileKind): List<String> = when (kind) {
        FileKind.IMAGE -> IMAGE
        FileKind.VIDEO -> VIDEO
        FileKind.AUDIO -> AUDIO
        FileKind.PDF -> PDF
        FileKind.DOC -> DOC
        FileKind.SHEET -> SHEET
        FileKind.SLIDES -> SLIDES
        FileKind.TEXT -> TEXT
        FileKind.EBOOK -> EBOOK
        FileKind.ARCHIVE -> ARCHIVE
        FileKind.APK -> APK
        FileKind.FOLDER, FileKind.OTHER -> emptyList()
    }
}

/** Filters on the Documents category, with the nouns for the count line. */
enum class DocFilter(val label: String, val one: String, val many: String, val extensions: List<String>) {
    ALL("All", "file", "files", emptyList()),
    PDF("PDF", "PDF", "PDFs", KindExtensions.PDF),
    WORD("Word", "Word file", "Word files", KindExtensions.DOC),
    SHEETS("Sheets", "sheet", "sheets", KindExtensions.SHEET),
    SLIDES("Slides", "slide deck", "slide decks", KindExtensions.SLIDES),
    TEXT("Text", "text file", "text files", listOf("txt", "md")),
    EBOOKS("eBooks", "eBook", "eBooks", KindExtensions.EBOOK);

    fun matches(name: String): Boolean = this == ALL || extensionOf(name) in extensions
}

/** The categories on Home (and CategoryRoute's kind names). RECENT is newest files of any kind. */
enum class Category(val title: String, val one: String, val many: String, val extensions: List<String>) {
    IMAGE("Images", "image", "images", KindExtensions.IMAGE),
    VIDEO("Videos", "video", "videos", KindExtensions.VIDEO),
    AUDIO("Audio", "audio file", "audio files", KindExtensions.AUDIO),
    DOCUMENTS(
        "Documents", "file", "files",
        DocFilter.entries.filter { it != DocFilter.ALL }.flatMap { it.extensions },
    ),
    ARCHIVE("Archives", "archive", "archives", KindExtensions.ARCHIVE),
    APK("APKs", "APK", "APKs", KindExtensions.APK),
    RECENT("Recent", "file", "files", emptyList());

    /** Exact membership (SQL LIKE only narrows; "x.tar.gz" and "x.gz" both count as archives). */
    fun matches(name: String): Boolean = when (this) {
        RECENT -> true
        DOCUMENTS -> DocFilter.entries.any { it != DocFilter.ALL && it.matches(name) }
        else -> extensionOf(name) in extensions || FileKind.of(name) == kindOrNull()
    }

    private fun kindOrNull(): FileKind? = when (this) {
        IMAGE -> FileKind.IMAGE
        VIDEO -> FileKind.VIDEO
        AUDIO -> FileKind.AUDIO
        ARCHIVE -> FileKind.ARCHIVE
        APK -> FileKind.APK
        else -> null
    }

    companion object {
        /** CategoryRoute's kind string; "DOC" is accepted for documents too. */
        fun parse(kind: String): Category? = when (kind.uppercase()) {
            "DOC", "DOCS", "DOCUMENT" -> DOCUMENTS
            else -> entries.firstOrNull { it.name == kind.uppercase() }
        }

        /** The Home category a file belongs to, if any. */
        fun of(name: String): Category? = entries.firstOrNull { it != RECENT && it.matches(name) }
    }
}

/** "318 files", "1 PDF", "8,214 images". */
fun countNoun(n: Int, one: String, many: String): String =
    if (n == 1) "1 $one" else "${com.iwankurnia.files.core.ui.formatCount(n)} $many"

/** "(_display_name LIKE '%.pdf' OR …)". Extensions are our own constants, never user text. */
fun extensionClause(column: String, extensions: List<String>): String =
    if (extensions.isEmpty()) "0" else extensions.distinct().joinToString(" OR ", "(", ")") { "$column LIKE '%.$it'" }

/** Escapes LIKE wildcards for use with ESCAPE '\'. */
fun escapeLike(s: String): String = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
