package com.iwankurnia.files.core.model

import android.webkit.MimeTypeMap
import java.util.Locale

/** One file or folder in a listing. [childCount] is filled for folders when cheap (local), else null. */
data class FileEntry(
    val loc: Loc,
    val name: String,
    val isDir: Boolean,
    val size: Long,
    /** Last modified, epoch millis. */
    val modified: Long,
    val childCount: Int? = null,
) {
    val hidden: Boolean get() = name.startsWith(".")
    val kind: FileKind get() = if (isDir) FileKind.FOLDER else FileKind.of(name)
    val extension: String get() = extensionOf(name)
    val mime: String get() = mimeOf(name)
}

/**
 * What kind of file a name is. Drives the icon colour and label, the category it shows in, and
 * which built-in viewer opens it.
 */
enum class FileKind(val label: String) {
    FOLDER("DIR"),
    IMAGE("IMG"),
    VIDEO("VID"),
    AUDIO("MP3"),
    PDF("PDF"),
    DOC("DOC"),
    SHEET("XLS"),
    SLIDES("PPT"),
    TEXT("TXT"),
    EBOOK("EPUB"),
    ARCHIVE("ZIP"),
    APK("APK"),
    OTHER("FILE");

    companion object {
        private val map: Map<String, FileKind> = buildMap {
            listOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "avif", "dng").forEach { put(it, IMAGE) }
            listOf("mp4", "mkv", "mov", "webm", "3gp", "avi", "m4v", "ts").forEach { put(it, VIDEO) }
            listOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "amr", "mid", "wma").forEach { put(it, AUDIO) }
            put("pdf", PDF)
            listOf("doc", "docx", "odt", "rtf").forEach { put(it, DOC) }
            listOf("xls", "xlsx", "ods", "csv").forEach { put(it, SHEET) }
            listOf("ppt", "pptx", "odp", "key").forEach { put(it, SLIDES) }
            listOf(
                "txt", "md", "log", "json", "xml", "yml", "yaml", "ini", "conf", "cfg", "kt", "java", "py",
                "js", "ts", "sh", "html", "htm", "css", "srt", "vtt", "properties", "gradle", "toml", "vcf",
            ).forEach { put(it, TEXT) }
            listOf("epub", "mobi", "azw3", "fb2").forEach { put(it, EBOOK) }
            listOf("zip", "7z", "rar", "tar", "gz", "tgz", "xz", "txz", "bz2", "tbz2", "jar").forEach { put(it, ARCHIVE) }
            listOf("apk", "apks", "xapk").forEach { put(it, APK) }
        }

        fun of(name: String): FileKind = map[extensionOf(name)] ?: OTHER
    }
}

fun extensionOf(name: String): String {
    val n = name.lowercase(Locale.ROOT)
    if (n.endsWith(".tar.gz")) return "tgz"
    if (n.endsWith(".tar.xz")) return "txz"
    if (n.endsWith(".tar.bz2")) return "tbz2"
    val i = n.lastIndexOf('.')
    return if (i <= 0 || i == n.length - 1) "" else n.substring(i + 1)
}

fun mimeOf(name: String): String {
    val ext = extensionOf(name)
    return when (ext) {
        "tgz", "gz" -> "application/gzip"
        "txz", "xz" -> "application/x-xz"
        "7z" -> "application/x-7z-compressed"
        "rar" -> "application/vnd.rar"
        "apk" -> "application/vnd.android.package-archive"
        "md", "log", "conf", "ini", "kt", "toml", "yml", "yaml", "properties", "gradle" -> "text/plain"
        "srt" -> "application/x-subrip"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }
}
