package com.iwankurnia.files.feature.viewer

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** How a text file's bytes are turned into characters, and back when it is saved. */
data class TextEncoding(val charset: Charset, val label: String, val bom: ByteArray) {
    override fun equals(other: Any?): Boolean =
        other is TextEncoding && charset == other.charset && label == other.label && bom.contentEquals(other.bom)

    override fun hashCode(): Int = charset.hashCode() * 31 + bom.contentHashCode()
}

/** Encoding detection and line handling for the text viewer. Plain Kotlin, unit-tested. */
object TextLogic {
    val UTF8 = TextEncoding(Charsets.UTF_8, "UTF-8", ByteArray(0))
    private val LATIN1 = TextEncoding(Charsets.ISO_8859_1, "ISO-8859-1", ByteArray(0))
    private val HEADING = Regex("^#{1,6}\\s+\\S")

    /**
     * A byte-order mark wins (UTF-8, UTF-16 LE/BE); then valid UTF-8; else ISO-8859-1, which
     * accepts any bytes. [truncated] = [bytes] stop early, so a cut-off last character is fine.
     */
    fun detect(bytes: ByteArray, length: Int = bytes.size, truncated: Boolean = false): TextEncoding {
        fun at(i: Int) = if (i < length) bytes[i].toInt() and 0xFF else -1
        return when {
            at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF -> TextEncoding(Charsets.UTF_8, "UTF-8", byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
            at(0) == 0xFF && at(1) == 0xFE -> TextEncoding(Charsets.UTF_16LE, "UTF-16", byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
            at(0) == 0xFE && at(1) == 0xFF -> TextEncoding(Charsets.UTF_16BE, "UTF-16", byteArrayOf(0xFE.toByte(), 0xFF.toByte()))
            isUtf8(bytes, length, truncated) -> UTF8
            else -> LATIN1
        }
    }

    private fun isUtf8(bytes: ByteArray, length: Int, truncated: Boolean): Boolean {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val input = ByteBuffer.wrap(bytes, 0, length)
        val out = CharBuffer.allocate(8192)
        while (true) {
            val r = decoder.decode(input, out, !truncated)
            if (r.isError) return false
            if (r.isOverflow) {
                out.clear()
                continue
            }
            return true
        }
    }

    /** The text without its byte-order mark. */
    fun decode(bytes: ByteArray, length: Int, encoding: TextEncoding): String =
        String(bytes, encoding.bom.size, (length - encoding.bom.size).coerceAtLeast(0), encoding.charset)

    /**
     * Bytes to save: the original encoding and byte-order mark when every character fits, else
     * UTF-8 (the second value is the encoding actually used).
     */
    fun encode(text: String, encoding: TextEncoding): Pair<ByteArray, TextEncoding> {
        val enc = if (encoding.charset.newEncoder().canEncode(text)) encoding else UTF8
        return (enc.bom + text.toByteArray(enc.charset)) to enc
    }

    /** "\r\n" when the file uses Windows line endings, else "\n". */
    fun lineEnding(text: String): String = if (text.contains("\r\n")) "\r\n" else "\n"

    /** Lines without their endings; a final line break doesn't add an empty last line. */
    fun lines(text: String): List<String> {
        if (text.isEmpty()) return listOf("")
        val out = ArrayList<String>()
        var start = 0
        while (true) {
            val i = text.indexOf('\n', start)
            if (i < 0) {
                if (start < text.length) out += text.substring(start).removeSuffix("\r")
                break
            }
            out += text.substring(start, i).removeSuffix("\r")
            start = i + 1
        }
        if (out.isEmpty()) out += ""
        return out
    }

    /** Markdown-style headings: "# Home network", "## ISP". */
    fun isHeading(line: String): Boolean = HEADING.containsMatchIn(line)

    data class Match(val line: Int, val start: Int, val end: Int)

    /** Every place [query] appears (ignoring case), line by line, up to [max]. */
    fun findAll(lines: List<String>, query: String, max: Int = 10_000): List<Match> {
        if (query.isEmpty()) return emptyList()
        val out = ArrayList<Match>()
        for ((n, line) in lines.withIndex()) {
            var from = 0
            while (true) {
                val i = line.indexOf(query, from, ignoreCase = true)
                if (i < 0) break
                out += Match(n, i, i + query.length)
                if (out.size >= max) return out
                from = i + query.length.coerceAtLeast(1)
            }
        }
        return out
    }

    /** The longest line, in characters (for the no-wrap width). */
    fun longest(lines: List<String>): Int = lines.maxOfOrNull { it.length } ?: 0
}
