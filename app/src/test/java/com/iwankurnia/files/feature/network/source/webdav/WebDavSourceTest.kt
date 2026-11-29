package com.iwankurnia.files.feature.network.source.webdav

import com.iwankurnia.files.feature.network.data.AesGcmSecretCipher
import com.iwankurnia.files.feature.network.data.LocationKind
import com.iwankurnia.files.feature.network.data.LocationStore
import com.iwankurnia.files.feature.network.data.NetPaths
import com.iwankurnia.files.feature.network.data.SavedLocation
import com.iwankurnia.files.feature.network.source.LocationTester
import com.iwankurnia.files.feature.network.source.NetworkSources
import com.iwankurnia.files.feature.network.source.TestOutcome
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.kxml2.io.KXmlParser
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ServerSocket
import java.net.URI
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import kotlin.random.Random

/** WebDavSource against a small in-memory WebDAV server (Basic sign-in, chunked PUT, ranges). */
class WebDavSourceTest {
    private class FakeDav(port: Int) : NanoHTTPD("127.0.0.1", port) {
        val files: MutableMap<String, ByteArray> = ConcurrentHashMap()
        val dirs: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { add("/dav") }
        val unauthenticated = AtomicInteger(0)
        val goodAuth = "Basic " + Base64.getEncoder().encodeToString("iwan:pw".toByteArray())

        /** DELETE and MOVE answer 207 Multi-Status and change nothing, like a server that failed inside a folder. */
        @Volatile var partialFailures = false

        override fun serve(s: IHTTPSession): Response {
            if (s.headers["authorization"] != goodAuth) {
                unauthenticated.incrementAndGet()
                drain(s)
                return newFixedLengthResponse(Response.Status.UNAUTHORIZED, "text/plain", "no").apply {
                    addHeader("WWW-Authenticate", "Basic realm=\"test\"")
                    closeConnection(true)
                }
            }
            val path = NetPaths.normalise(s.uri)
            if (partialFailures && (s.method == Method.DELETE || s.method == Method.MOVE)) {
                return newFixedLengthResponse(
                    Response.Status.MULTI_STATUS, "application/xml; charset=utf-8",
                    "<?xml version=\"1.0\"?><d:multistatus xmlns:d=\"DAV:\"><d:response><d:href>${s.uri}/locked.txt</d:href>" +
                        "<d:status>HTTP/1.1 423 Locked</d:status></d:response></d:multistatus>",
                )
            }
            return when (s.method) {
                Method.PROPFIND -> {
                    drain(s)
                    if (path !in dirs && path !in files) return status(Response.Status.NOT_FOUND)
                    val depth = s.headers["depth"] ?: "1"
                    val sb = StringBuilder("<?xml version=\"1.0\"?><d:multistatus xmlns:d=\"DAV:\">")
                    sb.append(entry(path))
                    if (depth == "1" && path in dirs) children(path).forEach { sb.append(entry(it)) }
                    sb.append("</d:multistatus>")
                    newFixedLengthResponse(Response.Status.MULTI_STATUS, "application/xml; charset=utf-8", sb.toString())
                }
                Method.GET -> {
                    val data = files[path] ?: return status(Response.Status.NOT_FOUND)
                    val range = s.headers["range"]
                    if (range != null) {
                        val start = range.removePrefix("bytes=").substringBefore('-').toLong()
                        if (start >= data.size) return status(Response.Status.RANGE_NOT_SATISFIABLE)
                        newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, "application/octet-stream", data.inputStream(start.toInt(), data.size - start.toInt()), data.size - start).apply {
                            addHeader("Content-Range", "bytes $start-${data.size - 1}/${data.size}")
                        }
                    } else {
                        newFixedLengthResponse(Response.Status.OK, "application/octet-stream", data.inputStream(), data.size.toLong())
                    }
                }
                Method.PUT -> {
                    val body = body(s)
                    if (NetPaths.parent(path) !in dirs) return status(Response.Status.CONFLICT)
                    files[path] = body
                    status(Response.Status.CREATED)
                }
                Method.MKCOL -> when {
                    path in dirs || path in files -> status(Response.Status.METHOD_NOT_ALLOWED)
                    NetPaths.parent(path) !in dirs -> status(Response.Status.CONFLICT)
                    else -> { dirs += path; status(Response.Status.CREATED) }
                }
                Method.DELETE -> {
                    files.keys.filter { it == path || it.startsWith("$path/") }.forEach { files.remove(it) }
                    dirs.filter { it == path || it.startsWith("$path/") }.forEach { dirs.remove(it) }
                    status(Response.Status.NO_CONTENT)
                }
                Method.MOVE -> {
                    val dest = NetPaths.normalise(URI(s.headers["destination"]!!).path)
                    if (s.headers["overwrite"] == "F" && (dest in dirs || dest in files)) return status(Response.Status.PRECONDITION_FAILED)
                    files[path]?.let { files.remove(path); files[dest] = it }
                    if (path in dirs) {
                        dirs.filter { it == path || it.startsWith("$path/") }.forEach { d -> dirs.remove(d); dirs += dest + d.removePrefix(path) }
                        files.keys.filter { it.startsWith("$path/") }.forEach { f -> files[dest + f.removePrefix(path)] = files.remove(f)!! }
                    }
                    status(Response.Status.CREATED)
                }
                else -> status(Response.Status.METHOD_NOT_ALLOWED)
            }
        }

        private fun children(dir: String) = (dirs + files.keys).filter { it != dir && NetPaths.parent(it) == dir }.sorted()

        private fun entry(path: String): String {
            val href = NetPaths.segments(path).joinToString("/", prefix = "/") { NetPaths.encodeSegment(it) } + if (path in dirs) "/" else ""
            val props = if (path in dirs) "<d:resourcetype><d:collection/></d:resourcetype>"
            else "<d:resourcetype/><d:getcontentlength>${files[path]!!.size}</d:getcontentlength>"
            return "<d:response><d:href>$href</d:href><d:propstat><d:prop>$props" +
                "<d:getlastmodified>Sat, 30 Nov 2024 10:41:00 GMT</d:getlastmodified></d:prop>" +
                "<d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
        }

        private fun status(st: Response.Status) = newFixedLengthResponse(st, "text/plain", "")

        private fun drain(s: IHTTPSession) {
            runCatching { body(s) }
        }

        /** Reads a Content-Length or chunked request body (NanoHTTPD leaves bodies to the handler). */
        private fun body(s: IHTTPSession): ByteArray {
            val input = s.inputStream
            if (s.headers["transfer-encoding"]?.contains("chunked") == true) {
                val out = ByteArrayOutputStream()
                while (true) {
                    val size = line(input).substringBefore(';').trim().toInt(16)
                    if (size == 0) {
                        line(input)
                        break
                    }
                    out.write(exactly(input, size))
                    line(input)
                }
                return out.toByteArray()
            }
            return exactly(input, s.headers["content-length"]?.toInt() ?: 0)
        }

        private fun line(input: InputStream): String {
            val sb = StringBuilder()
            while (true) {
                val c = input.read()
                if (c < 0 || c == '\n'.code) break
                if (c != '\r'.code) sb.append(c.toChar())
            }
            return sb.toString()
        }

        private fun exactly(input: InputStream, n: Int): ByteArray {
            val buf = ByteArray(n)
            var read = 0
            while (read < n) {
                val k = input.read(buf, read, n - read)
                if (k < 0) throw IOException("short")
                read += k
            }
            return buf
        }
    }

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var dav: FakeDav
    private lateinit var http: OkHttpClient
    private var port = 0

    @Before fun start() {
        port = ServerSocket(0).use { it.localPort }
        dav = FakeDav(port)
        dav.dirs += "/dav/My Photos"
        dav.files["/dav/a b.txt"] = "hello".toByteArray()
        dav.files["/dav/My Photos/café + 100%.jpg"] = ByteArray(10) { it.toByte() }
        dav.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
        http = OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).build()
    }

    @After fun stop() = dav.stop()

    private fun source(password: String = "pw") = WebDavSource(
        SavedLocation("w", LocationKind.WEBDAV, "Office share", "127.0.0.1", port, path = "/dav", user = "iwan", password = password, https = false),
        http,
    ) { KXmlParser() }

    @Test fun browsesReadsWritesAndMoves() = runBlocking {
        val src = source()
        val top = src.list("/")
        assertEquals(listOf("My Photos", "a b.txt"), top.map { it.name })
        assertTrue(top[0].isDir)
        assertEquals(5L, top[1].size)
        assertEquals("/a b.txt", top[1].loc.path)
        assertEquals(listOf("café + 100%.jpg"), src.list("/My Photos").map { it.name })

        assertEquals(5L, src.stat("/a b.txt")?.size)
        assertTrue(src.stat("/My Photos")!!.isDir)
        assertNull(src.stat("/missing.txt"))

        // A streamed upload bigger than the pipe, then read back whole and at random places.
        val data = Random(7).nextBytes(700_000)
        src.openWrite("/My Photos/big.bin").use { out ->
            var i = 0
            while (i < data.size) {
                val n = minOf(65_536, data.size - i)
                out.write(data, i, n)
                i += n
            }
        }
        assertArrayEquals(data, dav.files["/dav/My Photos/big.bin"])
        assertEquals(data.size.toLong(), src.stat("/My Photos/big.bin")?.size)
        assertArrayEquals(data, src.openRead("/My Photos/big.bin").use { it.readBytes() })
        src.openRandom("/My Photos/big.bin").use { r ->
            assertEquals(data.size.toLong(), r.length)
            for (pos in listOf(0L, 100L, 4_000L, 650_000L, 10L, 699_990L)) {
                val buf = ByteArray(10)
                var got = 0
                while (got < 10) {
                    val n = r.read(pos + got, buf, got, 10 - got)
                    if (n <= 0) break
                    got += n
                }
                assertArrayEquals("at $pos", data.copyOfRange(pos.toInt(), pos.toInt() + 10), buf)
            }
            assertEquals(-1, r.read(data.size.toLong(), ByteArray(4), 0, 4))
        }

        src.mkdirs("/x/y z")
        assertTrue("/dav/x/y z" in dav.dirs)
        assertEquals("/c d.txt", src.rename("/a b.txt", "c d.txt"))
        assertEquals("hello", String(dav.files["/dav/c d.txt"]!!))
        try {
            src.rename("/c d.txt", "My Photos")
            fail("a clash must be refused")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("already exists"))
        }
        assertTrue(src.moveWithin("/c d.txt", "/x/c d.txt"))
        assertFalse(src.moveWithin("/x/c d.txt", "/x/y z"))
        src.delete("/My Photos")
        assertFalse(dav.files.keys.any { it.startsWith("/dav/My Photos") })
        assertNull(src.stat("/My Photos"))

        // Signed in once; after that the header goes up front (the streamed PUT depends on it).
        assertEquals(1, dav.unauthenticated.get())
    }

    @Test fun wrongPasswordReadsPlainly() = runBlocking {
        try {
            source("nope").list("/")
            fail("should be refused")
        } catch (e: IOException) {
            assertEquals("The user name or password was refused.", e.message)
        }
    }

    @Test fun multiStatusDeleteAndMoveAreFailures() = runBlocking {
        val src = source()
        dav.partialFailures = true
        suspend fun refused(what: String, attempt: suspend () -> Unit) {
            try {
                attempt()
                fail("$what must not count 207 as done")
            } catch (e: IOException) {
                assertTrue(e.message, e.message!!.contains("did only part of it"))
            }
        }
        refused("delete") { src.delete("/My Photos") }
        refused("rename") { src.rename("/My Photos", "Pictures") }
        refused("move") { src.moveWithin("/My Photos", "/Pictures") }
        assertTrue("/dav/My Photos" in dav.dirs)
    }

    @Test fun testingAnAddressTheUrlBuilderRefusesFailsInsteadOfCrashing() = runBlocking {
        val store = LocationStore(tmp.newFile("locations.json"), AesGcmSecretCipher { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() })
        val tester = LocationTester(NetworkSources(store, http) { KXmlParser() })
        for (host in listOf("nas.local:", "user@nas", "nas#2", "fe80::1%wlan0")) {
            val out = tester.test(SavedLocation("w", LocationKind.WEBDAV, "Office share", host, 443))
            assertTrue("$host: $out", out is TestOutcome.Failed && out.message.contains("isn't an address Files can use"))
        }
    }

    @Test fun uploadIntoAMissingFolderFailsCleanly() = runBlocking {
        try {
            source().openWrite("/nowhere/file.txt").use { it.write(1) }
            fail("should fail")
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("isn't on Office share"))
        }
    }
}
