package com.iwankurnia.files.feature.network.source

import com.iwankurnia.files.core.data.FileSource
import com.iwankurnia.files.core.data.RandomReader
import com.iwankurnia.files.feature.network.data.SavedLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** A [FileSource] for one saved location that can report and drop its connection. */
interface NetSource : FileSource, java.io.Closeable {
    val location: SavedLocation
    val isConnected: Boolean

    /** Drops an idle connection (called every few seconds by [NetworkSources]). */
    fun closeIfIdle(now: Long)

    /** Replaced by a newer copy of the location: close as soon as nothing uses it. */
    fun retire()
    val isRetired: Boolean
}

/**
 * One reused connection per location (SMB session, SSH session): made on first use, dropped after
 * [IDLE_MS] without use (unless a stream is open or an operation is running), and made again once when it turns out to be
 * dead. Every failure leaves as a plain-language [java.io.IOException] (see [NetErrors]).
 */
abstract class PooledSource<C : Any>(final override val location: SavedLocation) : NetSource {
    private var conn: C? = null
    @Volatile private var lastUsed = 0L
    private val openStreams = AtomicInteger(0)
    private val inFlight = AtomicInteger(0)
    @Volatile private var retired = false

    override val label: String get() = location.name

    /** Connects and signs in. Blocking. */
    protected abstract fun connect(): C
    protected abstract fun isAlive(c: C): Boolean
    protected abstract fun disconnect(c: C)

    /** True when [e] means the connection itself died (worth one reconnect), not a refusal from the server. */
    protected abstract fun isConnectionFailure(e: Throwable): Boolean

    override val isConnected: Boolean get() = synchronized(this) { conn?.let { runCatching { isAlive(it) }.getOrDefault(false) } == true }
    override val isRetired: Boolean get() = retired

    @Synchronized
    private fun connection(): Pair<C, Boolean> {
        conn?.let { c ->
            if (runCatching { isAlive(c) }.getOrDefault(false)) {
                lastUsed = System.currentTimeMillis()
                return c to false
            }
            conn = null
            runCatching { disconnect(c) }
        }
        val fresh = try {
            connect()
        } catch (e: Throwable) {
            if (e is InterruptedException) throw e
            throw NetErrors.map(e, location)
        }
        conn = fresh
        lastUsed = System.currentTimeMillis()
        return fresh to true
    }

    @Synchronized
    protected fun drop() {
        conn?.let { runCatching { disconnect(it) } }
        conn = null
    }

    /**
     * Runs [block] on the connection; if an older connection turns out dead, reconnects once and retries.
     * While it runs the connection counts as in use, so the idle sweep never closes it mid-operation (a
     * long recursive delete, say).
     */
    protected fun <T> io(block: (C) -> T): T {
        inFlight.incrementAndGet()
        try {
            return ioOnce(block)
        } finally {
            inFlight.decrementAndGet()
            touch()
        }
    }

    private fun <T> ioOnce(block: (C) -> T): T {
        val (c, fresh) = connection()
        try {
            return block(c)
        } catch (e: Throwable) {
            if (e is CancellationException || e is InterruptedException) throw e
            if (fresh || !isConnectionFailure(e)) throw NetErrors.map(e, location)
            drop()
        }
        val (again, _) = connection()
        try {
            return block(again)
        } catch (e: Throwable) {
            if (e is CancellationException || e is InterruptedException) throw e
            if (isConnectionFailure(e)) drop()
            throw NetErrors.map(e, location)
        }
    }

    protected suspend fun <T> call(block: (C) -> T): T = withContext(Dispatchers.IO) { io(block) }

    protected fun touch() {
        lastUsed = System.currentTimeMillis()
    }

    /** Wraps a stream so it counts as "in use", maps errors, and runs [onClose] once. */
    protected fun guard(input: InputStream, onClose: () -> Unit): InputStream {
        openStreams.incrementAndGet()
        val closed = AtomicBoolean(false)
        return object : FilterInputStream(input) {
            override fun read(): Int = wrap { super.read() }
            override fun read(b: ByteArray, off: Int, len: Int): Int = wrap { touch(); super.read(b, off, len) }
            override fun skip(n: Long): Long = wrap { super.skip(n) }
            override fun close() {
                if (!closed.compareAndSet(false, true)) return
                try {
                    wrap { super.close() }
                } finally {
                    runCatching(onClose)
                    openStreams.decrementAndGet()
                    touch()
                }
            }
        }
    }

    protected fun guard(output: OutputStream, onClose: () -> Unit): OutputStream {
        openStreams.incrementAndGet()
        val closed = AtomicBoolean(false)
        return object : FilterOutputStream(output) {
            override fun write(b: Int) = wrap { out.write(b) }
            override fun write(b: ByteArray, off: Int, len: Int) = wrap { touch(); out.write(b, off, len) }
            override fun flush() = wrap { out.flush() }
            override fun close() {
                if (!closed.compareAndSet(false, true)) return
                try {
                    wrap { out.close() }
                } finally {
                    runCatching(onClose)
                    openStreams.decrementAndGet()
                    touch()
                }
            }
        }
    }

    protected fun guard(length: Long, readAt: (Long, ByteArray, Int, Int) -> Int, onClose: () -> Unit): RandomReader {
        openStreams.incrementAndGet()
        val closed = AtomicBoolean(false)
        return object : RandomReader {
            override val length: Long = length

            @Synchronized
            override fun read(position: Long, buffer: ByteArray, offset: Int, len: Int): Int {
                if (position >= this.length) return -1
                if (len == 0) return 0
                touch()
                return wrap { readAt(position, buffer, offset, len) }
            }

            override fun close() {
                if (!closed.compareAndSet(false, true)) return
                try {
                    runCatching(onClose)
                } finally {
                    openStreams.decrementAndGet()
                    touch()
                }
            }
        }
    }

    private inline fun <T> wrap(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw NetErrors.map(e, location)
    } catch (e: RuntimeException) {
        throw NetErrors.map(e, location)
    }

    @Synchronized
    override fun closeIfIdle(now: Long) {
        if (conn == null || openStreams.get() > 0 || inFlight.get() > 0) return
        val limit = if (retired) RETIRED_MS else IDLE_MS
        if (now - lastUsed > limit) drop()
    }

    override fun retire() {
        retired = true
    }

    override fun close() = drop()

    companion object {
        const val IDLE_MS = 60_000L
        const val RETIRED_MS = 5_000L
    }
}
