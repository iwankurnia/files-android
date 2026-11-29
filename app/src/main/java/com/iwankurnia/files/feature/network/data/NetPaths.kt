package com.iwankurnia.files.feature.network.data

import java.io.ByteArrayOutputStream

/**
 * Network paths as FileSource sees them: "/" is the top of the location, segments joined by "/",
 * never a trailing "/" (except the root). Plain functions so the tests cover them.
 */
object NetPaths {
    fun normalise(path: String?): String {
        val segs = segments(path)
        return if (segs.isEmpty()) "/" else segs.joinToString("/", prefix = "/")
    }

    /**
     * "/a/b" → ["a", "b"]. Ignores empty and "." segments; ".." is kept for callers to refuse. Only "/"
     * separates: on SFTP and WebDAV a backslash is an ordinary character in a name.
     */
    fun segments(path: String?): List<String> =
        (path ?: "").split('/').filter { it.isNotEmpty() && it != "." }

    /** Segments of an SMB path: a backslash separates too, since SMB names can't contain one. */
    fun smbSegments(path: String?): List<String> = segments((path ?: "").replace('\\', '/'))

    fun child(parent: String, name: String): String {
        val p = normalise(parent)
        return if (p == "/") "/$name" else "$p/$name"
    }

    fun parent(path: String): String {
        val segs = segments(path)
        return if (segs.size <= 1) "/" else segs.dropLast(1).joinToString("/", prefix = "/")
    }

    fun name(path: String): String = segments(path).lastOrNull() ?: ""

    /**
     * The SMB path inside the share for a FileSource path: "/Photos/2024" → "Photos\2024", the
     * share's top → "".
     */
    fun toSmb(path: String): String = smbSegments(path).joinToString("\\")

    /**
     * Splits what was typed in the Share field: "media" → ("media", "/"), "media/Movies/HD" →
     * ("media", "/Movies/HD"), "\\nas\media" → ("media", "/") (a pasted UNC path keeps the share).
     */
    fun splitShare(typed: String): Pair<String, String> {
        var t = typed.trim().replace('\\', '/')
        if (t.startsWith("//")) t = t.removePrefix("//").substringAfter('/', "")
        val segs = segments(t)
        if (segs.isEmpty()) return "" to "/"
        return segs.first() to normalise(segs.drop(1).joinToString("/"))
    }

    /**
     * Decodes %XX escapes as UTF-8, leaving '+' alone (it is a plain character in a path).
     * Broken escapes stay as they are.
     */
    fun percentDecode(s: String): String {
        if ('%' !in s) return s
        val out = ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val hi = Character.digit(s[i + 1], 16)
                val lo = Character.digit(s[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    out.write(hi * 16 + lo)
                    i += 3
                    continue
                }
            }
            val bytes = c.toString().toByteArray(Charsets.UTF_8)
            out.write(bytes, 0, bytes.size)
            i++
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /** Percent-encodes one path segment: everything but unreserved characters and a few safe sub-delims. */
    fun encodeSegment(s: String): String {
        val sb = StringBuilder()
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch in "-._~!$&'()*+,;=:@") {
                sb.append(ch)
            } else {
                sb.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
            }
        }
        return sb.toString()
    }
}
