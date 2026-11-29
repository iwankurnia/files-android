package com.iwankurnia.files.feature.network.sendtopc

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Send to PC's connection limit: extra sockets are closed at once, never given a thread each. */
class BoundedRunnerTest {
    private class Server(private val runner: BoundedRunner, private val gate: CountDownLatch, private val inside: AtomicInteger) :
        NanoHTTPD("127.0.0.1", 0) {
        init {
            setAsyncRunner(runner)
        }

        override fun createClientHandler(finalAccept: Socket, inputStream: InputStream): NanoHTTPD.ClientHandler =
            super.createClientHandler(finalAccept, inputStream).also { runner.remember(it, finalAccept.inetAddress?.hostAddress) }

        override fun serve(session: IHTTPSession): Response {
            inside.incrementAndGet()
            gate.await(10, TimeUnit.SECONDS)
            return newFixedLengthResponse("ok")
        }
    }

    private fun request(port: Int): Socket = Socket("127.0.0.1", port).apply {
        soTimeout = 5_000
        getOutputStream().apply {
            write("GET / HTTP/1.1\r\nHost: phone\r\nConnection: close\r\n\r\n".toByteArray())
            flush()
        }
    }

    private fun closedAtOnce(s: Socket): Boolean = try {
        s.getInputStream().read() == -1
    } catch (e: SocketException) {
        true // reset: closed with the request unread
    }

    private fun statusLine(s: Socket): String = s.getInputStream().bufferedReader().readLine().trim()

    private fun waitUntil(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "timed out" }
            Thread.sleep(20)
        }
    }

    private fun refusesOver(maxConnections: Int, perAddress: Int) {
        val gate = CountDownLatch(1)
        val inside = AtomicInteger()
        val runner = BoundedRunner(maxConnections, perAddress)
        val server = Server(runner, gate, inside)
        server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
        try {
            val allowed = minOf(maxConnections, perAddress)
            val busy = List(allowed) { request(server.listeningPort) }
            waitUntil { inside.get() == allowed }

            request(server.listeningPort).use { extra -> assertTrue(closedAtOnce(extra)) }

            gate.countDown()
            busy.forEach { s -> s.use { assertEquals("HTTP/1.1 200 OK", statusLine(it)) } }
            waitUntil { runner.active == 0 }
            // Room again once those are done.
            request(server.listeningPort).use { assertEquals("HTTP/1.1 200 OK", statusLine(it)) }
        } finally {
            server.stop()
        }
    }

    @Test fun closesConnectionsOverTheLimit() = refusesOver(maxConnections = 3, perAddress = 10)

    @Test fun closesConnectionsOverOneAddressShare() = refusesOver(maxConnections = 10, perAddress = 2)
}
