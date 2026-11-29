package com.iwankurnia.files.feature.network.source.webdav

import com.iwankurnia.files.core.data.RandomReader
import com.iwankurnia.files.feature.network.source.HttpStatusException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.Pipe
import okio.buffer
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A PUT that streams: what is written here flows through a bounded pipe straight into the request
 * body, so a copy's progress bar follows the real upload and nothing is buffered on disk. [close]
 * waits for the server's answer and throws if it refused.
 *
 * The body can't be sent twice: if the server asks to sign in again part-way through (it shouldn't,
 * the header goes up front), the upload fails instead of sending a cut-off file.
 */
class WebDavUpload(
    client: OkHttpClient,
    url: HttpUrl,
    private val describe: (Throwable) -> IOException,
) : OutputStream() {
    private val pipe = Pipe(256L * 1024)
    private val sink = pipe.sink.buffer()
    private val done = CountDownLatch(1)
    @Volatile private var failure: IOException? = null
    private var closed = false
    private val call: Call

    init {
        val body = object : RequestBody() {
            @Volatile private var used = false
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun isOneShot(): Boolean = false
            override fun writeTo(sink: BufferedSink) {
                if (used) throw IOException("The server asked to sign in again part-way through. Try again.")
                used = true
                sink.writeAll(pipe.source)
            }
        }
        call = client.newCall(Request.Builder().url(url).put(body).build())
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                failure = describe(e)
                finish()
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { if (!it.isSuccessful) failure = describe(HttpStatusException(it.code, "PUT")) }
                finish()
            }
        })
    }

    private fun finish() {
        runCatching { pipe.source.close() }
        done.countDown()
    }

    private inline fun <T> io(block: () -> T): T {
        failure?.let { throw it }
        try {
            return block()
        } catch (e: IOException) {
            // The request ended early (refused, dropped): report why, not "pipe closed".
            runCatching { done.await(5, TimeUnit.SECONDS) }
            throw failure ?: e
        }
    }

    override fun write(b: Int) = io { sink.writeByte(b); Unit }
    override fun write(b: ByteArray, off: Int, len: Int) = io { sink.write(b, off, len); Unit }
    override fun flush() = io { sink.flush() }

    override fun close() {
        if (closed) return
        closed = true
        try {
            sink.close()
        } catch (_: IOException) {
            // The request has already ended; its outcome is in [failure].
        }
        try {
            done.await()
        } catch (e: InterruptedException) {
            call.cancel()
            Thread.currentThread().interrupt()
            throw InterruptedIOException("The upload was stopped.")
        }
        failure?.let { throw it }
    }
}

/**
 * Seeking reads over HTTP ranges. Keeps one open "bytes=pos-" response and reads on from it while
 * the reads go forward (a 64 KB read-ahead buffer smooths small reads); a jump back, or far ahead,
 * opens a new range.
 */
class WebDavRandomReader(
    private val client: OkHttpClient,
    private val url: HttpUrl,
    override val length: Long,
    private val describe: (Throwable) -> IOException,
) : RandomReader {
    private var response: Response? = null
    private var stream: InputStream? = null
    private var streamPos = -1L

    @Synchronized
    override fun read(position: Long, buffer: ByteArray, offset: Int, len: Int): Int {
        if (position >= length) return -1
        if (len == 0) return 0
        try {
            val s = stream
            if (s == null || position < streamPos || position > streamPos + SKIP_LIMIT) {
                open(position)
            } else if (position > streamPos) {
                skipFully(s, position - streamPos)
                streamPos = position
            }
            val n = stream!!.read(buffer, offset, len)
            if (n > 0) streamPos += n
            if (n < 0) closeStream()
            return n
        } catch (e: IOException) {
            closeStream()
            throw describe(e)
        }
    }

    private fun open(position: Long) {
        closeStream()
        val req = Request.Builder().url(url).header("Range", "bytes=$position-").header("Accept-Encoding", "identity").get().build()
        val resp = client.newCall(req).execute()
        when (resp.code) {
            206 -> {
                stream = BufferedInputStream(resp.body!!.byteStream(), 64 * 1024)
                streamPos = position
            }
            200 -> {
                // The server ignores ranges: read up to the position.
                val s = BufferedInputStream(resp.body!!.byteStream(), 64 * 1024)
                skipFully(s, position)
                stream = s
                streamPos = position
            }
            else -> {
                resp.close()
                throw HttpStatusException(resp.code, "GET")
            }
        }
        response = resp
    }

    private fun skipFully(s: InputStream, n: Long) {
        var left = n
        val scratch = ByteArray(16 * 1024)
        while (left > 0) {
            val r = s.read(scratch, 0, minOf(scratch.size.toLong(), left).toInt())
            if (r < 0) throw IOException("The file ended early.")
            left -= r
        }
    }

    private fun closeStream() {
        runCatching { stream?.close() }
        runCatching { response?.close() }
        stream = null
        response = null
        streamPos = -1
    }

    @Synchronized
    override fun close() = closeStream()

    private companion object {
        const val SKIP_LIMIT = 512L * 1024
    }
}
