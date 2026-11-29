package com.iwankurnia.files.feature.network.source.webdav

import com.iwankurnia.files.core.data.RandomReader
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.NetLoc
import com.iwankurnia.files.feature.network.data.NetPaths
import com.iwankurnia.files.feature.network.data.SavedLocation
import com.iwankurnia.files.feature.network.source.HttpStatusException
import com.iwankurnia.files.feature.network.source.NetErrors
import com.iwankurnia.files.feature.network.source.NetException
import com.iwankurnia.files.feature.network.source.NetSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * WebDAV over OkHttp: PROPFIND to list, GET with ranges to read, a streamed PUT to write, MKCOL,
 * DELETE and MOVE. HTTPS uses the system's trust unless the location pins its own certificate.
 * FileSource paths sit under the saved WebDAV path ("/" = that path).
 */
class WebDavSource(
    override val location: SavedLocation,
    base: OkHttpClient,
    private val newParser: () -> XmlPullParser,
) : NetSource {
    override val label: String get() = location.name

    private val baseUrl: HttpUrl = baseUrlOf(location)
    private val basePath: String = NetPaths.normalise(NetPaths.percentDecode(location.path))

    private val client: OkHttpClient = run {
        // Sign-in answers only this location's own scheme, host and port, and a redirect never
        // switches between HTTPS and plain HTTP, so the password can't follow a redirect elsewhere.
        val auth = DavAuth(location.user, location.password, baseUrl)
        base.newBuilder()
            .followSslRedirects(false)
            .authenticator(auth.authenticator)
            .addInterceptor(auth.interceptor)
            .apply {
                val pin = location.pinnedCertSha256
                if (location.https && pin.isNotBlank()) {
                    val tm = PinnedTrustManager(pin)
                    sslSocketFactory(tm.sslContext().socketFactory, tm)
                    hostnameVerifier(tm.hostnameVerifier(javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier()))
                }
            }
            .build()
    }

    @Volatile private var lastOk = 0L
    @Volatile private var retired = false

    override val isConnected: Boolean get() = System.currentTimeMillis() - lastOk < 60_000
    override val isRetired: Boolean get() = retired

    override fun closeIfIdle(now: Long) {
        if (retired) client.connectionPool.evictAll()
    }

    override fun retire() {
        retired = true
    }

    override fun close() {
        client.connectionPool.evictAll()
    }

    /** The URL of a FileSource path; folders end with "/" so servers don't redirect. */
    fun url(path: String, dir: Boolean = false): HttpUrl {
        val segs = NetPaths.segments(basePath) + NetPaths.segments(path)
        val encoded = segs.joinToString("/", prefix = "/") { NetPaths.encodeSegment(it) } + if (dir && segs.isNotEmpty()) "/" else ""
        return baseUrl.newBuilder().encodedPath(encoded).build()
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block().also { lastOk = System.currentTimeMillis() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw NetErrors.map(e, location)
        }
    }

    private fun propfind(path: String, depth: Int, dir: Boolean): List<DavEntry>? {
        val req = Request.Builder()
            .url(url(path, dir))
            .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML))
            .header("Depth", depth.toString())
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 404) return null
            if (resp.code != 207 && !resp.isSuccessful) throw HttpStatusException(resp.code, "PROPFIND")
            val body = resp.body ?: return emptyList()
            return body.byteStream().use { PropfindParser.parse(it, newParser()) }
        }
    }

    private fun toEntry(path: String, e: DavEntry, name: String = e.name) =
        FileEntry(NetLoc(location.id, path), name, e.isCollection, if (e.isCollection) 0 else e.length, e.modified)

    private fun requestPath(path: String): String = NetPaths.normalise(NetPaths.percentDecode(url(path, true).encodedPath))

    override suspend fun list(path: String): List<FileEntry> = io {
        val entries = propfind(path, 1, dir = true) ?: throw HttpStatusException(404, "PROPFIND")
        PropfindParser.children(requestPath(path), entries).map { e -> toEntry(NetPaths.child(path, e.name), e) }
    }

    private fun statNow(path: String): FileEntry? {
        val p = NetPaths.normalise(path)
        val entries = propfind(p, 0, dir = p == "/") ?: return null
        val e = entries.firstOrNull() ?: return null
        return toEntry(p, e, NetPaths.name(p).ifEmpty { location.name })
    }

    override suspend fun stat(path: String): FileEntry? = io { statNow(path) }

    override suspend fun openRead(path: String): InputStream = io {
        val resp = client.newCall(Request.Builder().url(url(path)).get().build()).execute()
        if (!resp.isSuccessful) {
            resp.close()
            throw HttpStatusException(resp.code, "GET")
        }
        val body = resp.body ?: throw IOException("Empty reply.")
        object : java.io.FilterInputStream(body.byteStream()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = try {
                super.read(b, off, len)
            } catch (e: IOException) {
                throw NetErrors.map(e, location)
            }
            override fun close() {
                runCatching { super.close() }
                resp.close()
            }
        }
    }

    override suspend fun openRandom(path: String): RandomReader = io {
        val e = statNow(path) ?: throw HttpStatusException(404, "PROPFIND")
        WebDavRandomReader(client, url(path), e.size) { NetErrors.map(it, location) }
    }

    override suspend fun openWrite(path: String, append: Boolean): OutputStream = io {
        if (append) throw NetException("WebDAV servers can't add to the end of a file.")
        // Checks the folder is there, and settles sign-in before the body starts streaming.
        val parent = NetPaths.parent(path)
        if (propfind(parent, 0, dir = true) == null) throw NetException("The folder ${NetPaths.name(parent).ifEmpty { location.name }} isn't on ${location.name} any more.")
        WebDavUpload(client, url(path)) { NetErrors.map(it, location) }
    }

    override suspend fun mkdirs(path: String) = io {
        val p = NetPaths.normalise(path)
        if (statNow(p)?.isDir == true) return@io
        var cur = "/"
        for (seg in NetPaths.segments(p)) {
            cur = NetPaths.child(cur, seg)
            val req = Request.Builder().url(url(cur, dir = true)).method("MKCOL", null).build()
            client.newCall(req).execute().use { resp ->
                // 405: it's already there.
                if (!resp.isSuccessful && resp.code != 405) throw HttpStatusException(resp.code, "MKCOL")
            }
        }
    }

    override suspend fun delete(path: String) = io {
        val p = NetPaths.normalise(path)
        if (p == "/") throw NetException("The top folder of a WebDAV location can't be deleted.")
        val e = statNow(p) ?: return@io
        client.newCall(Request.Builder().url(url(p, e.isDir)).delete().build()).execute().use { resp ->
            if (!completed(resp.code) && resp.code != 404) throw HttpStatusException(resp.code, "DELETE")
        }
    }

    /** MOVE with Overwrite: F. Returns the status code. */
    private fun move(from: String, to: String, isDir: Boolean): Int {
        val req = Request.Builder()
            .url(url(from, isDir))
            .method("MOVE", null)
            .header("Destination", url(to, isDir).toString())
            .header("Overwrite", "F")
            .build()
        return client.newCall(req).execute().use { it.code }
    }

    override suspend fun rename(path: String, newName: String): String = io {
        if (newName.isBlank() || '/' in newName) throw NetException("A name can't be empty or contain /.")
        val target = NetPaths.child(NetPaths.parent(path), newName)
        if (statNow(target) != null) throw NetException("$newName already exists here.")
        val src = statNow(path) ?: throw HttpStatusException(404, "MOVE")
        val code = move(path, target, src.isDir)
        if (code == 412) throw NetException("$newName already exists here.")
        if (!completed(code)) throw HttpStatusException(code, "MOVE")
        target
    }

    override suspend fun moveWithin(from: String, to: String): Boolean = io {
        if (statNow(to) != null) return@io false
        val src = statNow(from) ?: return@io false
        val code = move(from, to, src.isDir)
        // 207: part of the folder moved and part didn't; copying the rest over it would only make it worse.
        if (code == 401 || code == MULTI_STATUS) throw HttpStatusException(code, "MOVE")
        completed(code)
    }

    companion object {
        private const val MULTI_STATUS = 207

        /**
         * Whether a DELETE or MOVE reply means it all happened. 207 Multi-Status is not success here:
         * a server sends it when some items inside a folder failed (RFC 4918, 9.6.1 and 9.9.4).
         */
        fun completed(code: Int): Boolean = code in 200..299 && code != MULTI_STATUS

        private val XML = "application/xml; charset=utf-8".toMediaType()
        private const val PROPFIND_BODY = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<d:propfind xmlns:d=\"DAV:\"><d:prop><d:displayname/><d:getcontentlength/><d:getlastmodified/><d:resourcetype/></d:prop></d:propfind>"

        fun baseUrlOf(loc: SavedLocation): HttpUrl {
            val host = loc.host.trim().removePrefix("https://").removePrefix("http://").substringBefore('/')
            val scheme = if (loc.https) "https" else "http"
            return try {
                HttpUrl.Builder().scheme(scheme).host(host.removePrefix("[").removeSuffix("]")).port(loc.port).build()
            } catch (e: IllegalArgumentException) {
                throw NetException("\"${loc.host}\" isn't an address Files can use. Type a name like nas.local or an IP like 192.168.1.10.")
            }
        }
    }
}
