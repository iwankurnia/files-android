package com.iwankurnia.files.feature.browse.search

import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import com.iwankurnia.files.core.model.extensionOf
import java.io.File
import java.io.InputStreamReader
import java.util.zip.ZipFile

/*
 * "Search inside files too": reads the text of plain-text files, Office/OpenDocument files (the XML
 * inside the zip) and, on Android 15 and later, PDFs (PdfRenderer page text). Everything blocks:
 * call from Dispatchers.IO and check for cancellation between files.
 */
object ContentText {
    /** Text files bigger than this are skipped. */
    const val MAX_TEXT_BYTES = 5_000_000L

    /** Office files and PDFs bigger than this are skipped. */
    const val MAX_DOC_BYTES = 100_000_000L

    private const val MAX_XML_CHARS = 8_000_000
    private const val MAX_PDF_PAGES = 300

    private val TAG = Regex("<[^>]*>")
    private val PARA_END = Regex("</(w:p|a:p|text:p|text:h|si|row|w:tr)>|<(w:tab|w:br|a:br|text:tab|text:line-break|text:s)\\b[^>]*/?>")
    private val WS = Regex("\\s+")
    private val ENTITY = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos);")

    /** PDF text needs PdfRenderer.Page.getTextContents (Android 15, API 35). */
    val pdfSupported: Boolean get() = Build.VERSION.SDK_INT >= 35

    /** Plain text of an Office/OpenDocument XML part: tags removed, entities decoded, spaces collapsed. */
    fun xmlToText(xml: String): String =
        decodeEntities(xml.replace(PARA_END, " ").replace(TAG, "")).replace(WS, " ").trim()

    fun decodeEntities(s: String): String = ENTITY.replace(s) { m ->
        when (val v = m.groupValues[1]) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            else -> {
                val code = if (v.startsWith("#x") || v.startsWith("#X")) v.substring(2).toIntOrNull(16) else v.substring(1).toIntOrNull()
                if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else m.value
            }
        }
    }

    /** The XML parts that hold the words, in reading order, for an Office or OpenDocument file. */
    fun textParts(ext: String, entryNames: List<String>): List<String> = when (ext) {
        "docx" -> listOf("word/document.xml") +
            entryNames.filter { it.matches(Regex("word/(header|footer|footnotes)\\d*\\.xml")) }.sorted()
        "xlsx" -> listOf("xl/sharedStrings.xml")
        "pptx" -> entryNames.mapNotNull { n -> Regex("ppt/slides/slide(\\d+)\\.xml").matchEntire(n)?.let { it.groupValues[1].toInt() to n } }
            .sortedBy { it.first }.map { it.second }
        "odt", "ods", "odp" -> listOf("content.xml")
        else -> emptyList()
    }.filter { it in entryNames }

    /** All the words in an Office or OpenDocument file, or null if it can't be read. */
    fun officeText(file: File): String? = runCatching {
        ZipFile(file).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()
            val parts = textParts(extensionOf(file.name), names)
            if (parts.isEmpty()) return@use null
            val sb = StringBuilder()
            for (p in parts) {
                val entry = zip.getEntry(p) ?: continue
                val xml = InputStreamReader(zip.getInputStream(entry), Charsets.UTF_8).use { r -> readCapped(r, MAX_XML_CHARS - sb.length) }
                sb.append(xmlToText(xml)).append(' ')
                if (sb.length >= MAX_XML_CHARS) break
            }
            sb.toString().trim()
        }
    }.getOrNull()

    private fun readCapped(r: java.io.Reader, max: Int): String {
        if (max <= 0) return ""
        val out = StringBuilder()
        val buf = CharArray(64 * 1024)
        while (out.length < max) {
            val n = r.read(buf, 0, minOf(buf.size, max - out.length))
            if (n < 0) break
            out.appendRange(buf, 0, n)
        }
        return out.toString()
    }

    /** The first match in a text file, read line by line (stops at the first hit). */
    fun findInTextFile(file: File, query: String, isActive: () -> Boolean = { true }): Snippet? = runCatching {
        file.bufferedReader(Charsets.UTF_8).useLines { lines ->
            var n = 0
            for (line in lines) {
                if ((++n and 1023) == 0 && !isActive()) return@useLines null
                if (line.contains(query.trim(), ignoreCase = true)) return@useLines snippetOf(line, query)
            }
            null
        }
    }.getOrNull()

    fun findInOffice(file: File, query: String): Snippet? = officeText(file)?.let { snippetOf(it, query) }

    /** Page text search for PDFs, Android 15+. Quietly null below that or for locked/broken files. */
    fun findInPdf(file: File, query: String, isActive: () -> Boolean = { true }): Snippet? {
        if (!pdfSupported) return null
        return runCatching {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = PdfRenderer(pfd)
            try {
                val pages = minOf(renderer.pageCount, MAX_PDF_PAGES)
                for (i in 0 until pages) {
                    if (!isActive()) return@runCatching null
                    val text = renderer.openPage(i).use { page -> pageText(page) }
                    snippetOf(text, query)?.let { return@runCatching it }
                }
                null
            } finally {
                renderer.close()
                pfd.close()
            }
        }.getOrNull()
    }

    @androidx.annotation.RequiresApi(35)
    private fun pageText(page: PdfRenderer.Page): String = page.textContents.joinToString(" ") { it.text }

    /** Picks the reader for a file by its extension; null when its kind isn't searched inside. */
    fun find(file: File, query: String, isActive: () -> Boolean = { true }): Snippet? {
        val ext = extensionOf(file.name)
        return when {
            ext == "pdf" -> findInPdf(file, query, isActive)
            ext in com.iwankurnia.files.feature.browse.data.KindExtensions.OFFICE_XML -> findInOffice(file, query)
            ext in com.iwankurnia.files.feature.browse.data.KindExtensions.TEXT -> findInTextFile(file, query, isActive)
            else -> null
        }
    }
}
