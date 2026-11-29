package com.iwankurnia.files.feature.network.source

import com.iwankurnia.files.core.data.RandomReader
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.feature.network.data.LocationKind
import com.iwankurnia.files.feature.network.data.SavedLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** The pooled connection's idle sweep: it must never close a connection an operation is using. */
class PooledSourceTest {
    private class Fake : PooledSource<Any>(SavedLocation("p", LocationKind.SFTP, "Raspberry Pi", "pi.local", 22)) {
        val drops = AtomicInteger(0)

        override fun connect(): Any = Any()
        override fun isAlive(c: Any) = true
        override fun disconnect(c: Any) {
            drops.incrementAndGet()
        }
        override fun isConnectionFailure(e: Throwable) = false

        fun <T> operate(block: (Any) -> T): T = io(block)

        override suspend fun list(path: String): List<FileEntry> = TODO()
        override suspend fun stat(path: String): FileEntry? = TODO()
        override suspend fun openRead(path: String): InputStream = TODO()
        override suspend fun openRandom(path: String): RandomReader = TODO()
        override suspend fun openWrite(path: String, append: Boolean): OutputStream = TODO()
        override suspend fun mkdirs(path: String): Unit = TODO()
        override suspend fun delete(path: String): Unit = TODO()
        override suspend fun rename(path: String, newName: String): String = TODO()
        override suspend fun moveWithin(from: String, to: String): Boolean = TODO()
    }

    @Test fun theIdleSweepLeavesALongOperationAlone() {
        val src = Fake()
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        // A recursive delete that takes longer than the idle limit.
        val worker = thread {
            src.operate {
                inside.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        assertTrue(inside.await(10, TimeUnit.SECONDS))
        src.closeIfIdle(System.currentTimeMillis() + PooledSource.IDLE_MS * 10)
        src.retire()
        src.closeIfIdle(System.currentTimeMillis() + PooledSource.IDLE_MS * 10)
        assertEquals(0, src.drops.get())
        assertTrue(src.isConnected)

        release.countDown()
        worker.join(10_000)
        // Done, and idle past the limit: now the sweep closes it.
        src.closeIfIdle(System.currentTimeMillis() + PooledSource.IDLE_MS * 10)
        assertEquals(1, src.drops.get())
    }
}
