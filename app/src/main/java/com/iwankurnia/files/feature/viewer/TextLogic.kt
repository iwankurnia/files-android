package com.iwankurnia.files.feature.viewer

import java.io.InputStream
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

    /** What [readCapped] got: the first [length] bytes of [bytes], and whether the file went on. */
    class Read(val bytes: ByteArray, val length: Int, val truncated: Boolean)

    /**
     * Reads [input] to its end, keeping at most [limit] bytes. Never trusts a size from a listing
     * ([sizeHint] only sizes the first buffer): a WebDAV server may say 0, and a file can grow
     * after it was listed. [Read.truncated] is true when at least one more byte followed.
     */
    fun readCapped(input: InputStream, limit: Int, sizeHint: Long = -1): Read {
        // Room for the size listed plus one byte, so a file of exactly that size needs no regrowth.
        val first = (if (sizeHint in 0 until limit) maxOf(sizeHint + 1, 8L * 1024) else 64L * 1024).coerceIn(1L, limit.toLong().coerceAtLeast(1L))
        var buf = ByteArray(first.toInt())
        var n = 0
        while (true) {
            if (n == buf.size) {
                if (n >= limit) break
                buf = buf.copyOf(minOf(limit.toLong(), buf.size * 2L).toInt())
            }
            val r = input.read(buf, n, buf.size - n)
            if (r < 0) return Read(buf, n, truncated = false)
            n += r
        }
        // At the limit: one more byte means there is more than we show.
        return Read(buf, n, truncated = input.read() >= 0)
    }

    /**
     * Where Save writes first: a hidden file next to [path] (named after [name] and [token]),
     * which then replaces the original once it is complete. Null when [direct]: the backend
     * replaces files whole by itself (a WebDAV PUT), so the file is written in place.
     */
    fun saveTempPath(path: String, name: String, token: String, direct: Boolean): String? {
        if (direct) return null
        val dir = path.trimEnd('/').substringBeforeLast('/', "")
        var temp = ".$name.$token.saving"
        // Names are at most 255 bytes on every file system we write to.
        if (temp.toByteArray(Charsets.UTF_8).size > 255) temp = ".files-$token.saving"
        return "$dir/$temp"
    }
}

/**
 * The text viewer's rows: one per line, except that a line longer than [chunk] characters is cut
 * into several rows, so no single Text lays out megabytes (a minified file is one huge line).
 * Costs nothing extra when no line is that long.
 */
class TextRows(private val lines: List<String>, private val chunk: Int = CHUNK) {
    private val lineOf: IntArray?
    private val starts: IntArray?
    val count: Int

    init {
        if (lines.none { it.length > chunk }) {
            lineOf = null
            starts = null
            count = lines.size
        } else {
            var l = IntArray(lines.size + 16)
            var s = IntArray(lines.size + 16)
            var n = 0
            for ((i, line) in lines.withIndex()) {
                var start = 0
                do {
                    if (n == l.size) {
                        l = l.copyOf(n * 2)
                        s = s.copyOf(n * 2)
                    }
                    l[n] = i
                    s[n] = start
                    n++
                    var end = minOf(line.length, start + chunk)
                    // Never split a surrogate pair across two rows.
                    if (end < line.length && end - 1 > start && Character.isHighSurrogate(line[end - 1])) end--
                    start = end
                } while (start < line.length)
            }
            lineOf = l
            starts = s
            count = n
        }
    }

    /** The file line (from 0) that [row] shows. */
    fun line(row: Int): Int = lineOf?.get(row) ?: row

    /** Where [row] starts within its line. */
    fun start(row: Int): Int = starts?.get(row) ?: 0

    /** Where [row] ends within its line (exclusive). */
    fun end(row: Int): Int {
        val l = line(row)
        return if (row + 1 < count && line(row + 1) == l) start(row + 1) else lines[l].length
    }

    /** The row showing character [offset] of [line]. */
    fun rowOf(line: Int, offset: Int): Int {
        val l = lineOf ?: return line
        var lo = 0
        var hi = count - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (l[mid] < line) lo = mid + 1 else hi = mid
        }
        var row = lo
        while (row + 1 < count && l[row + 1] == line && start(row + 1) <= offset) row++
        return row
    }

    companion object {
        const val CHUNK = 2_000
    }
}
