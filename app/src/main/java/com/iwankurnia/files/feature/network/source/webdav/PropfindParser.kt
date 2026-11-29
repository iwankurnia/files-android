package com.iwankurnia.files.feature.network.source.webdav

import com.iwankurnia.files.feature.network.data.NetPaths
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** One &lt;response&gt; of a PROPFIND multistatus. */
data class DavEntry(
    /** The href as sent (may be a full URL, percent-encoded). */
    val href: String,
    val displayName: String?,
    val length: Long,
    /** Epoch millis, 0 when unknown. */
    val modified: Long,
    val isCollection: Boolean,
) {
    /** The decoded path of [href], without a trailing "/" ("/dav/My files/a b.txt"). */
    val path: String get() = PropfindParser.hrefPath(href)

    /** The last decoded segment of the href: the item's real name. */
    val name: String get() = NetPaths.name(path)
}

/**
 * Reads a WebDAV multistatus with an XmlPullParser (Android's own kXML on the phone, kxml2 in the
 * tests). Namespace-aware, so "D:", "d:" or a default DAV: namespace all work. Only properties from
 * a 2xx propstat count.
 */
object PropfindParser {
    fun parse(input: InputStream, parser: XmlPullParser): List<DavEntry> {
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(input, null)
        val out = mutableListOf<DavEntry>()
        val text = StringBuilder()

        var inResponse = false
        var inPropstat = false
        var inResourceType = false
        var href: String? = null
        var responseStatusOk = true

        // The current response's merged good properties.
        var name: String? = null
        var length = 0L
        var modified = 0L
        var collection = false

        // The current propstat's properties, kept only if its status is 2xx.
        var psName: String? = null
        var psLength: Long? = null
        var psModified: Long? = null
        var psCollection = false
        var psStatusOk = true

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    text.setLength(0)
                    when (parser.name) {
                        "response" -> {
                            inResponse = true
                            href = null; responseStatusOk = true
                            name = null; length = 0; modified = 0; collection = false
                        }
                        "propstat" -> if (inResponse) {
                            inPropstat = true
                            psName = null; psLength = null; psModified = null; psCollection = false; psStatusOk = true
                        }
                        "resourcetype" -> inResourceType = true
                        "collection" -> if (inResourceType) psCollection = true
                    }
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> parser.text?.let { text.append(it) }
                XmlPullParser.END_TAG -> {
                    val value = text.toString().trim()
                    when (parser.name) {
                        "href" -> if (inResponse && !inPropstat && href == null) href = value
                        "displayname" -> if (inPropstat) psName = value
                        "getcontentlength" -> if (inPropstat) psLength = value.toLongOrNull()
                        "getlastmodified" -> if (inPropstat) psModified = parseDate(value)
                        "resourcetype" -> inResourceType = false
                        "status" -> {
                            val ok = statusOk(value)
                            if (inPropstat) psStatusOk = ok else if (inResponse) responseStatusOk = ok
                        }
                        "propstat" -> if (inPropstat) {
                            inPropstat = false
                            if (psStatusOk) {
                                psName?.let { name = it }
                                psLength?.let { length = it }
                                psModified?.let { modified = it }
                                if (psCollection) collection = true
                            }
                        }
                        "response" -> if (inResponse) {
                            inResponse = false
                            val h = href
                            if (h != null && responseStatusOk) out += DavEntry(h, name?.ifBlank { null }, length, modified, collection)
                        }
                    }
                    text.setLength(0)
                }
            }
            event = parser.next()
        }
        return out
    }

    /** "HTTP/1.1 200 OK" → true; missing or unreadable counts as fine. */
    private fun statusOk(status: String): Boolean {
        val code = status.split(' ').getOrNull(1)?.toIntOrNull() ?: return true
        return code in 200..299
    }

    private val RFC_1123: DateTimeFormatter = DateTimeFormatter.RFC_1123_DATE_TIME

    /** getlastmodified is RFC 1123 ("Tue, 15 Nov 1994 12:45:26 GMT"); some servers send ISO 8601. */
    fun parseDate(s: String): Long {
        if (s.isBlank()) return 0
        runCatching { return ZonedDateTime.parse(s.trim(), RFC_1123).toInstant().toEpochMilli() }
        runCatching { return OffsetDateTime.parse(s.trim()).toInstant().toEpochMilli() }
        runCatching { return java.time.Instant.parse(s.trim()).toEpochMilli() }
        return 0
    }

    /** The decoded path of an href, which may be "https://host/dav/a%20b/" or "/dav/a%20b/". */
    fun hrefPath(href: String): String {
        var h = href.trim()
        val scheme = h.indexOf("://")
        if (scheme in 1..10) {
            val slash = h.indexOf('/', scheme + 3)
            h = if (slash < 0) "/" else h.substring(slash)
        }
        h = h.substringBefore('?').substringBefore('#')
        return NetPaths.normalise(NetPaths.percentDecode(h))
    }

    /**
     * The children of the folder at [requestPath] (decoded, e.g. "/dav/Photos") among a Depth 1
     * reply. The folder itself is dropped. When the server's hrefs don't start with the request path
     * (a proxy that rewrites paths), everything but the first reply counts as a child. A "." or ".."
     * entry is never a child: its URL would resolve to the folder or its parent, so a Delete on it
     * would remove those.
     */
    fun children(requestPath: String, entries: List<DavEntry>): List<DavEntry> {
        val self = NetPaths.normalise(requestPath)
        val prefix = if (self == "/") "/" else "$self/"
        val direct = entries.filter { e ->
            val p = e.path
            p != self && p.startsWith(prefix) && '/' !in p.removePrefix(prefix) && isChildName(p.removePrefix(prefix))
        }
        if (direct.isNotEmpty() || entries.any { it.path == self }) return direct
        val folder = entries.firstOrNull()?.path
        return entries.drop(1).filter { isChildName(it.name) && it.path != folder }
    }

    private fun isChildName(name: String) = name.isNotEmpty() && name != "." && name != ".."
}
