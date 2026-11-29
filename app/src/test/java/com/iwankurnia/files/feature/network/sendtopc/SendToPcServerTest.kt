package com.iwankurnia.files.feature.network.sendtopc

import fi.iki.elonen.NanoHTTPD
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.math.BigInteger
import java.net.ServerSocket
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** The whole Send to PC server over real HTTPS on the loopback, with the BouncyCastle certificate. */
class SendToPcServerTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var root: File
    private lateinit var server: SendToPcServer
    private lateinit var sessions: SessionStore
    private lateinit var client: OkHttpClient
    private lateinit var base: String
    private val received = mutableListOf<File>()

    @Before fun start() {
        root = tmp.newFolder("storage")
        File(root, "Alarms").mkdirs()
        File(root, "Download").mkdirs()
        File(root, "Documents/notes.txt").apply { parentFile!!.mkdirs(); writeText("hello world") }

        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val cert = SelfSignedCert.create(keys, "Files on test", Date(System.currentTimeMillis() - 60_000), Date(System.currentTimeMillis() + 86_400_000), BigInteger.TWO)
        val identity = ServerIdentity(keys.private, cert)

        val port = ServerSocket(0).use { it.localPort }
        sessions = SessionStore()
        server = SendToPcServer(
            hostAddress = "127.0.0.1", port = port, root = root, gate = PairingGate("4817"), sessions = sessions,
            askFirst = true, showHidden = false, phoneName = "Pixel test",
            events = object : SendToPcEvents {
                override fun onActivity() = Unit
                override fun onSessionsChanged() = Unit
                override fun onTransfer(sessionId: String, transfer: PcTransfer?) = Unit
                override fun onFileReceived(file: File) {
                    synchronized(received) { received += file }
                }
            },
        )
        server.makeSecure(identity.sslContext().serverSocketFactory, null)
        server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
        base = "https://127.0.0.1:$port"

        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                // What the browser's warning page shows: the same fingerprint as the phone.
                val fp = java.security.MessageDigest.getInstance("SHA-256").digest(chain!![0].encoded).joinToString(":") { "%02X".format(it) }
                check(fp == identity.fingerprint)
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), SecureRandom()) }
        client = OkHttpClient.Builder()
            .sslSocketFactory(ctx.socketFactory, trustAll)
            .hostnameVerifier { _, _ -> true }
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    @After fun stop() = server.stop()

    private fun call(method: String, path: String, body: String? = null, cookie: String? = null, xFiles: Boolean = true, range: String? = null): Response {
        val b = Request.Builder().url(base + path)
        if (xFiles) b.header("X-Files", "1")
        cookie?.let { b.header("Cookie", it) }
        range?.let { b.header("Range", it) }
        val rb = body?.toRequestBody("application/octet-stream".toMediaType())
        b.method(method, if (method == "GET") null else rb ?: ByteArray(0).toRequestBody())
        return client.newCall(b.build()).execute()
    }

    private fun Response.text() = use { it.body!!.string() }

    @Test fun pairBrowseUploadDownload() {
        call("GET", "/").use { r ->
            assertEquals(200, r.code)
            assertTrue(r.header("Content-Security-Policy")!!.contains("'sha256-"))
            assertTrue(r.body!!.string().contains("<title>Files</title>"))
        }
        assertTrue(call("GET", "/api/state").text().contains("\"status\":\"pair\""))

        // Pairing: the header is required, wrong codes count down, the right one waits for the phone.
        assertEquals(403, call("POST", "/api/pair", """{"code":"4817"}""", xFiles = false).use { it.code })
        assertTrue(call("POST", "/api/pair", """{"code":"1111"}""").text().contains("\"triesLeft\":4"))
        val paired = call("POST", "/api/pair", """{"code":"4817"}""")
        val setCookie = paired.header("Set-Cookie")!!
        assertTrue(paired.text().contains("\"status\":\"waiting\""))
        assertTrue(setCookie.contains("HttpOnly") && setCookie.contains("Secure") && setCookie.contains("SameSite=Strict"))
        val cookie = setCookie.substringBefore(';')

        // Until the phone says Allow, nothing is listed.
        assertEquals(401, call("GET", "/api/list?path=/", cookie = cookie).use { it.code })
        assertTrue(call("GET", "/api/state", cookie = cookie).text().contains("waiting"))
        sessions.all().single().state = SessionStore.State.APPROVED

        val top = call("GET", "/api/list?path=/", cookie = cookie).text()
        assertTrue(top, top.indexOf("\"Download\"") < top.indexOf("\"Alarms\""))
        assertTrue(top.contains("Download › From PC"))
        assertEquals(403, call("GET", "/api/list?path=/../", cookie = cookie).use { it.code })
        assertEquals(403, call("GET", "/api/download?path=/Documents/../../x", cookie = cookie).use { it.code })

        // Uploads from the top land in Download/From PC, with a clean name; a clash gets a number.
        val up = call("PUT", "/api/upload?dir=/&name=..%2F..%2Fevil.txt&index=1&count=2", "hello", cookie = cookie)
        assertEquals(201, up.code)
        assertTrue(up.text().contains("\"name\":\"evil.txt\""))
        assertEquals("hello", File(root, "Download/From PC/evil.txt").readText())
        val again = call("PUT", "/api/upload?dir=/&name=evil.txt", "hello again", cookie = cookie).text()
        assertTrue(again, again.contains("evil (1).txt"))
        assertEquals(2, received.size)
        val inFolder = call("PUT", "/api/upload?dir=/Documents&name=b.txt", "b", cookie = cookie)
        assertEquals(201, inFolder.use { it.code })
        assertEquals("b", File(root, "Documents/b.txt").readText())
        assertEquals(403, call("PUT", "/api/upload?dir=/..&name=x.txt", "x", cookie = cookie).use { it.code })
        assertEquals(403, call("PUT", "/api/upload?dir=/&name=x.txt", "x", cookie = cookie, xFiles = false).use { it.code })
        // No half-written leftovers.
        assertTrue(File(root, "Download/From PC").list()!!.none { it.endsWith(SendToPcServer.PART) })

        // Downloads are attachments and resume with ranges.
        call("GET", "/api/download?path=/Documents/notes.txt", cookie = cookie).use { r ->
            assertEquals(200, r.code)
            assertTrue(r.header("Content-Disposition")!!.startsWith("attachment;"))
            assertEquals("application/octet-stream", r.header("Content-Type"))
            assertEquals("hello world", r.body!!.string())
        }
        call("GET", "/api/download?path=/Documents/notes.txt", cookie = cookie, range = "bytes=6-").use { r ->
            assertEquals(206, r.code)
            assertEquals("bytes 6-10/11", r.header("Content-Range"))
            assertEquals("world", r.body!!.string())
        }

        // Disconnect: the cookie stops working.
        call("POST", "/api/logout", cookie = cookie).use { assertTrue(it.header("Set-Cookie")!!.contains("Max-Age=0")) }
        assertEquals(401, call("GET", "/api/list?path=/", cookie = cookie).use { it.code })
    }

    @Test fun wrongHostIsRefused() {
        val r = client.newCall(Request.Builder().url("$base/").header("Host", "evil.example:8443").build()).execute()
        assertEquals(403, r.use { it.code })
    }
}
