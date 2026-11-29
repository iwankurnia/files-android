package com.iwankurnia.files.feature.network.sendtopc

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.Socket
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs NanoHTTPD's connections on at most [maxConnections] threads, at most [maxPerAddress] of them
 * for one address. A connection over either limit is closed at once instead of waiting, and the
 * accept loop never dies, even when the phone can't make another thread.
 *
 * The server must call [remember] from `createClientHandler` so each connection's address is known.
 */
internal class BoundedRunner(private val maxConnections: Int, private val maxPerAddress: Int) : NanoHTTPD.AsyncRunner {
    private val addresses = ConcurrentHashMap<NanoHTTPD.ClientHandler, String>()
    private val running = HashMap<NanoHTTPD.ClientHandler, String>()
    private val threadNumber = AtomicInteger(0)
    private val pool = ThreadPoolExecutor(maxConnections, maxConnections, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { r ->
        Thread(r, "send-to-pc-${threadNumber.incrementAndGet()}").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    /** Connections being served now. */
    val active: Int get() = synchronized(running) { running.size }

    fun remember(handler: NanoHTTPD.ClientHandler, address: String?) {
        addresses[handler] = address.orEmpty()
    }

    override fun exec(handler: NanoHTTPD.ClientHandler) {
        val address = addresses.remove(handler).orEmpty()
        val admitted = synchronized(running) {
            if (running.size >= maxConnections || running.values.count { it == address } >= maxPerAddress) {
                false
            } else {
                running[handler] = address
                true
            }
        }
        if (!admitted) {
            runCatching { handler.close() }
            return
        }
        try {
            pool.execute(handler)
        } catch (e: RejectedExecutionException) {
            refuse(handler)
        } catch (e: OutOfMemoryError) {
            // No thread could be made: drop this connection, keep the server and the app alive.
            refuse(handler)
        }
    }

    private fun refuse(handler: NanoHTTPD.ClientHandler) {
        synchronized(running) { running.remove(handler) }
        runCatching { handler.close() }
    }

    override fun closed(handler: NanoHTTPD.ClientHandler) {
        synchronized(running) { running.remove(handler) }
    }

    override fun closeAll() {
        val all = synchronized(running) { running.keys.toList() }
        all.forEach { runCatching { it.close() } }
    }
}

/** What the server tells the phone side (the service and the screen). */
interface SendToPcEvents {
    fun onActivity()
    fun onSessionsChanged()
    fun onTransfer(sessionId: String, transfer: PcTransfer?)
    fun onFileReceived(file: File)
}

/**
 * The HTTPS server behind Send to PC (NanoHTTPD, made secure by the caller with [makeSecure]).
 *
 * - GET / is the page; the API under /api needs an approved session cookie, except state and pair.
 * - Every path parameter goes through [PathGuard]; downloads are always attachments.
 * - POST and PUT need the "X-Files: 1" header (a cross-site page can't send it without CORS, which
 *   this server never grants) and a Host that is this phone's address.
 */
class SendToPcServer(
    hostAddress: String,
    port: Int,
    root: File,
    private val gate: PairingGate,
    private val sessions: SessionStore,
    private val askFirst: Boolean,
    private val showHidden: Boolean,
    private val phoneName: String,
    private val events: SendToPcEvents,
) : NanoHTTPD(hostAddress, port) {
    private val guard = PathGuard(root)
    private val expectedHost = "$hostAddress:$port"
    private val reserved = HashSet<String>()
    private val runner = BoundedRunner(MAX_CONNECTIONS, MAX_PER_ADDRESS)

    init {
        // NanoHTTPD's own runner starts a thread for every connection with no limit, so anyone on the
        // Wi-Fi could open thousands and take the app down with them.
        setAsyncRunner(runner)
    }

    override fun createClientHandler(finalAccept: Socket, inputStream: InputStream): NanoHTTPD.ClientHandler =
        super.createClientHandler(finalAccept, inputStream).also { runner.remember(it, finalAccept.inetAddress?.hostAddress) }

    override fun serve(session: IHTTPSession): Response {
        events.onActivity()
        val response = try {
            route(session)
        } catch (e: Exception) {
            json(Response.Status.INTERNAL_ERROR, buildJsonObject { put("error", "Something went wrong on the phone.") })
        }
        // A refused upload leaves its body unread on the connection: close it so the next request starts clean.
        val hasBody = (session.headers["content-length"]?.toLongOrNull() ?: 0L) > 0
        if (hasBody && response.status.requestStatus !in 200..299) response.closeConnection(true)
        response.addHeader("X-Content-Type-Options", "nosniff")
        response.addHeader("Referrer-Policy", "no-referrer")
        response.addHeader("Cache-Control", "no-store")
        response.addHeader("X-Frame-Options", "DENY")
        return response
    }

    private fun route(s: IHTTPSession): Response {
        val host = s.headers["host"]
        if (host != null && host != expectedHost && host.substringBefore(':') != expectedHost.substringBefore(':')) {
            return text(Response.Status.FORBIDDEN, "Open the address shown on the phone.")
        }
        val uri = s.uri ?: "/"
        val changing = s.method == Method.POST || s.method == Method.PUT || s.method == Method.DELETE
        if (changing) {
            if (s.headers["x-files"] != "1") return text(Response.Status.FORBIDDEN, "Missing header.")
            val origin = s.headers["origin"]
            if (origin != null && origin != "https://$host") return text(Response.Status.FORBIDDEN, "Wrong origin.")
        }
        return when {
            s.method == Method.GET && (uri == "/" || uri == "/index.html") -> page()
            s.method == Method.GET && uri == "/api/state" -> state(s)
            s.method == Method.POST && uri == "/api/pair" -> pair(s)
            s.method == Method.POST && uri == "/api/logout" -> logout(s)
            uri.startsWith("/api/") -> {
                val session = sessions.fromCookies(s.headers["cookie"], s.remoteIpAddress)
                    ?.takeIf { it.state == SessionStore.State.APPROVED }
                    ?: return json(Response.Status.UNAUTHORIZED, buildJsonObject { put("error", "Pair this browser first.") })
                when {
                    s.method == Method.GET && uri == "/api/list" -> list(s)
                    (s.method == Method.GET || s.method == Method.HEAD) && uri == "/api/download" -> download(s, session)
                    s.method == Method.PUT && uri == "/api/upload" -> upload(s, session)
                    else -> text(Response.Status.NOT_FOUND, "Not here.")
                }
            }
            else -> text(Response.Status.NOT_FOUND, "Not here.")
        }
    }

    private fun page(): Response = newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", WebPage.html).apply {
        addHeader("Content-Security-Policy", WebPage.contentSecurityPolicy)
    }

    private fun state(s: IHTTPSession): Response {
        val ip = s.remoteIpAddress
        val session = sessions.fromCookies(s.headers["cookie"], ip)
        val status = when {
            session?.state == SessionStore.State.APPROVED -> "ok"
            session?.state == SessionStore.State.WAITING -> "waiting"
            session?.state == SessionStore.State.BLOCKED -> "blocked"
            gate.isLocked(ip) -> "locked"
            else -> "pair"
        }
        return json(Response.Status.OK, buildJsonObject { put("status", status); put("phone", phoneName) })
    }

    private fun pair(s: IHTTPSession): Response {
        val ip = s.remoteIpAddress
        sessions.fromCookies(s.headers["cookie"], ip)?.let { existing ->
            if (existing.state != SessionStore.State.BLOCKED) return state(s)
        }
        val body = readSmallBody(s) ?: return json(Response.Status.BAD_REQUEST, buildJsonObject { put("status", "bad") })
        val code = runCatching { Json.parseToJsonElement(body).jsonObject["code"]?.jsonPrimitive?.content }.getOrNull().orEmpty()
        return when (val r = gate.attempt(ip, code)) {
            PairingGate.Result.Ok -> {
                val session = sessions.create(ip, s.headers["user-agent"].orEmpty(), approved = !askFirst)
                events.onSessionsChanged()
                json(Response.Status.OK, buildJsonObject { put("status", if (askFirst) "waiting" else "ok") }).apply {
                    addHeader("Set-Cookie", SessionStore.setCookie(session))
                }
            }
            is PairingGate.Result.Wrong -> {
                events.onSessionsChanged()
                json(Response.Status.OK, buildJsonObject { put("status", "wrong"); put("triesLeft", r.triesLeft) })
            }
            PairingGate.Result.Locked -> {
                events.onSessionsChanged()
                json(Response.Status.OK, buildJsonObject { put("status", "locked") })
            }
        }
    }

    private fun logout(s: IHTTPSession): Response {
        sessions.fromCookies(s.headers["cookie"], s.remoteIpAddress)?.let {
            sessions.revoke(it.id)
            events.onSessionsChanged()
        }
        return json(Response.Status.OK, buildJsonObject { put("status", "pair") }).apply { addHeader("Set-Cookie", SessionStore.clearCookie()) }
    }

    private fun list(s: IHTTPSession): Response {
        val dir = guard.resolve(s.parameters["path"]?.firstOrNull()) ?: return text(Response.Status.FORBIDDEN, "Not allowed.")
        if (!dir.isDirectory) return text(Response.Status.NOT_FOUND, "No such folder.")
        val atRoot = dir == guard.root
        val children = (dir.listFiles() ?: emptyArray()).filter { showHidden || !it.name.startsWith(".") }
            .filter { !it.name.endsWith(PART) }
        val sorted = children.sortedWith(
            compareBy<File>({ !(atRoot && it.name == "Download") }, { !it.isDirectory }, { it.name.lowercase(Locale.ROOT) }),
        )
        val rel = guard.relative(dir)
        val out = buildJsonObject {
            put("path", rel)
            put("uploadTo", if (atRoot) "Download › From PC" else dir.name)
            putJsonArray("crumbs") {
                addJsonObject { put("name", phoneName); put("path", "/") }
                var acc = ""
                for (seg in rel.split('/').filter { it.isNotEmpty() }) {
                    acc += "/$seg"
                    addJsonObject { put("name", seg); put("path", acc) }
                }
            }
            putJsonArray("items") {
                for (f in sorted) {
                    addJsonObject {
                        put("name", f.name)
                        put("path", guard.relative(f))
                        put("dir", f.isDirectory)
                        put("size", if (f.isDirectory) 0 else f.length())
                        put("modified", f.lastModified())
                    }
                }
            }
        }
        return json(Response.Status.OK, out)
    }

    private fun download(s: IHTTPSession, session: SessionStore.Session): Response {
        val f = guard.resolve(s.parameters["path"]?.firstOrNull()) ?: return text(Response.Status.FORBIDDEN, "Not allowed.")
        if (!f.isFile) return text(Response.Status.NOT_FOUND, "No such file.")
        val length = f.length()
        val range = ByteRange.parse(s.headers["range"], length)
        val response = when (range) {
            ByteRange.Result.Unsatisfiable -> return newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, "text/plain", "").apply {
                addHeader("Content-Range", "bytes */$length")
            }
            ByteRange.Result.Full -> {
                val input = tracked(FileInputStream(f), session, f.name, 0, length)
                newFixedLengthResponse(Response.Status.OK, "application/octet-stream", input, length)
            }
            is ByteRange.Result.Part -> {
                val input = FileInputStream(f)
                skipFully(input, range.start)
                newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, "application/octet-stream", tracked(input, session, f.name, range.start, length), range.length).apply {
                    addHeader("Content-Range", "bytes ${range.start}-${range.end}/$length")
                }
            }
        }
        response.addHeader("Accept-Ranges", "bytes")
        response.addHeader("Content-Disposition", contentDisposition(f.name))
        // A downloaded HTML file must never run as this page.
        response.addHeader("Content-Security-Policy", "sandbox; default-src 'none'")
        return response
    }

    private fun upload(s: IHTTPSession, session: SessionStore.Session): Response {
        val length = s.headers["content-length"]?.toLongOrNull() ?: return json(Response.Status.LENGTH_REQUIRED, err("The browser didn't say how big the file is."))
        val dirParam = s.parameters["dir"]?.firstOrNull()
        val inRoot = dirParam.isNullOrBlank() || dirParam == "/"
        val dir = if (inRoot) File(guard.root, "Download/From PC") else guard.resolve(dirParam) ?: return json(Response.Status.FORBIDDEN, err("Not allowed."))
        if (inRoot) dir.mkdirs()
        if (!dir.isDirectory) return json(Response.Status.NOT_FOUND, err("That folder isn't there any more."))
        if (dir.usableSpace in 0 until length) return json(Response.Status.PAYLOAD_TOO_LARGE, err("The phone is full."))

        val wanted = UploadNames.sanitise(s.parameters["name"]?.firstOrNull())
        val name = synchronized(reserved) {
            UploadNames.unique(wanted) { n -> File(dir, n).exists() || File(dir, ".$n$PART").exists() || File(dir, n).path in reserved }
                .also { reserved += File(dir, it).path }
        }
        val target = File(dir, name)
        val temp = File(dir, ".$name$PART")
        val index = s.parameters["index"]?.firstOrNull()?.toIntOrNull() ?: 1
        val count = s.parameters["count"]?.firstOrNull()?.toIntOrNull() ?: 1
        try {
            var done = 0L
            var lastReport = 0L
            temp.outputStream().use { out ->
                val buf = ByteArray(256 * 1024)
                val input = s.inputStream
                while (done < length) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), length - done).toInt())
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    val now = System.currentTimeMillis()
                    if (now - lastReport > 250) {
                        lastReport = now
                        events.onActivity()
                        events.onTransfer(session.id, PcTransfer(receiving = true, name = name, index = index, count = count, done = done, total = length))
                    }
                }
            }
            if (done < length) {
                temp.delete()
                return json(Response.Status.BAD_REQUEST, err("The upload stopped part-way."))
            }
            if (!temp.renameTo(target)) {
                temp.delete()
                return json(Response.Status.INTERNAL_ERROR, err("Couldn't save the file."))
            }
            events.onFileReceived(target)
            return json(Response.Status.CREATED, buildJsonObject { put("name", name); put("path", guard.relative(target)) })
        } catch (e: IOException) {
            temp.delete()
            return json(Response.Status.INTERNAL_ERROR, err("The upload stopped part-way."))
        } finally {
            synchronized(reserved) { reserved -= target.path }
            events.onTransfer(session.id, null)
        }
    }

    /** Counts what a download has sent, for the phone's progress line. */
    private fun tracked(input: InputStream, session: SessionStore.Session, name: String, start: Long, total: Long): InputStream =
        object : FilterInputStream(input) {
            private var sent = start
            private var lastReport = 0L
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = super.read(b, off, len)
                if (n > 0) {
                    sent += n
                    val now = System.currentTimeMillis()
                    if (now - lastReport > 250) {
                        lastReport = now
                        events.onActivity()
                        events.onTransfer(session.id, PcTransfer(receiving = false, name = name, index = 1, count = 1, done = sent, total = total))
                    }
                }
                return n
            }

            override fun close() {
                super.close()
                events.onTransfer(session.id, null)
            }
        }

    private fun skipFully(input: InputStream, n: Long) {
        var left = n
        while (left > 0) {
            val k = input.skip(left)
            if (k <= 0) throw IOException("File ended early.")
            left -= k
        }
    }

    private fun readSmallBody(s: IHTTPSession): String? {
        val len = s.headers["content-length"]?.toIntOrNull() ?: return null
        if (len !in 1..1024) return null
        val buf = ByteArray(len)
        var read = 0
        while (read < len) {
            val n = s.inputStream.read(buf, read, len - read)
            if (n < 0) return null
            read += n
        }
        return String(buf, Charsets.UTF_8)
    }

    private fun err(message: String) = buildJsonObject { put("error", message) }

    private fun json(status: Response.Status, body: JsonObject): Response =
        newFixedLengthResponse(status, "application/json; charset=utf-8", body.toString())

    private fun text(status: Response.Status, body: String): Response = newFixedLengthResponse(status, "text/plain; charset=utf-8", body)

    companion object {
        const val PART = ".fromPC"

        /** Connections served at once, and from one address: a few browsers' worth. */
        const val MAX_CONNECTIONS = 24
        const val MAX_PER_ADDRESS = 12

        /** attachment; filename="plain"; filename*=UTF-8''encoded */
        fun contentDisposition(name: String): String {
            val ascii = name.map { c -> if (c.code in 0x20..0x7e && c != '"' && c != '\\') c else '_' }.joinToString("")
            val encoded = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
            return "attachment; filename=\"$ascii\"; filename*=UTF-8''$encoded"
        }
    }
}
