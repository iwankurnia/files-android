package com.iwankurnia.files.feature.network.source

import com.iwankurnia.files.feature.network.data.AesGcmSecretCipher
import com.iwankurnia.files.feature.network.data.LocationKind
import com.iwankurnia.files.feature.network.data.LocationStore
import com.iwankurnia.files.feature.network.data.SavedLocation
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.password.PasswordAuthenticator
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.sftp.server.SftpSubsystemFactory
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
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import kotlin.random.Random

/** SftpSource against Apache MINA SSHD on the loopback: TOFU host keys, sign-in, files. */
class SftpSourceTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var sshd: SshServer
    private lateinit var root: File

    /** Password sign-ins the server has seen. */
    private val signIns = AtomicInteger(0)

    @Before fun start() {
        root = tmp.newFolder("home")
        File(root, "docs").mkdirs()
        File(root, "docs/a.txt").writeText("hello")
        sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(File(tmp.root, "hostkey.ser").toPath())
            passwordAuthenticator = PasswordAuthenticator { user, password, _ ->
                signIns.incrementAndGet()
                user == "pi" && password == "pw"
            }
            subsystemFactories = listOf(SftpSubsystemFactory())
            fileSystemFactory = VirtualFileSystemFactory(root.toPath())
        }
        sshd.start()
    }

    @After fun stop() = sshd.stop(true)

    private fun loc(password: String = "pw", pin: String = "") =
        SavedLocation("s", LocationKind.SFTP, "Raspberry Pi", "127.0.0.1", sshd.port, path = "/", user = "pi", password = password, hostKeyFingerprint = pin)

    @Test fun trustsOnFirstUseThenWorksWithFiles() = runBlocking {
        var learnt: String? = null
        var pinned = ""
        val first = SftpSource(loc(), currentPin = { pinned }) { learnt = it; pinned = it }
        assertEquals(listOf("docs"), first.list("/").map { it.name })
        val pin = learnt!!
        assertTrue(pin.startsWith("SHA256:"))
        assertEquals(pin, first.presentedHostKey)
        first.close()
        // Reconnecting checks against the pin learnt the first time.
        pinned = "SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        assertTrue(runCatching { first.list("/") }.exceptionOrNull() is HostKeyChangedException)
        pinned = pin
        assertEquals(listOf("docs"), first.list("/").map { it.name })
        first.close()

        val src = SftpSource(loc(pin = pin), onHostKeyLearnt = { fail("already pinned") })
        assertEquals(5L, src.stat("/docs/a.txt")?.size)
        assertNull(src.stat("/docs/missing.txt"))
        assertTrue(src.stat("/docs")!!.isDir)

        val data = Random(3).nextBytes(300_000)
        src.openWrite("/docs/b.bin").use { it.write(data) }
        assertArrayEquals(data, File(root, "docs/b.bin").readBytes())
        assertArrayEquals(data, src.openRead("/docs/b.bin").use { it.readBytes() })
        src.openRandom("/docs/b.bin").use { r ->
            assertEquals(data.size.toLong(), r.length)
            val buf = ByteArray(16)
            assertEquals(16, r.read(200_000, buf, 0, 16))
            assertArrayEquals(data.copyOfRange(200_000, 200_016), buf)
            assertEquals(-1, r.read(data.size.toLong(), buf, 0, 16))
        }

        src.mkdirs("/x/y/z")
        assertTrue(File(root, "x/y/z").isDirectory)
        assertEquals("/docs/c.txt", src.rename("/docs/a.txt", "c.txt"))
        assertTrue(src.moveWithin("/docs/c.txt", "/x/c.txt"))
        assertFalse(src.moveWithin("/x/c.txt", "/x/y"))
        assertEquals("hello", File(root, "x/c.txt").readText())
        src.delete("/x")
        assertFalse(File(root, "x").exists())
        assertTrue(src.isConnected)
        src.close()
        assertFalse(src.isConnected)
    }

    @Test fun aChangedHostKeyIsRefused() = runBlocking {
        try {
            SftpSource(loc(pin = "SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")).list("/")
            fail("must refuse")
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.startsWith("The server's identity changed"))
        }
    }

    @Test fun testingWithAChangedKeyStopsBeforeSigningIn() = runBlocking {
        val store = LocationStore(tmp.newFile("locations.json"), AesGcmSecretCipher { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() })
        val tester = LocationTester(NetworkSources(store, OkHttpClient()) { KXmlParser() })
        val saved = "SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"

        val changed = tester.test(loc(pin = saved))
        assertTrue("$changed", changed is TestOutcome.HostKeyChanged)
        changed as TestOutcome.HostKeyChanged
        assertEquals(saved, changed.saved)
        assertTrue(changed.presented.startsWith("SHA256:"))
        // The password never went to the server that showed another key.
        assertEquals(0, signIns.get())

        // "Trust new key" pins what it showed and tests again: now it signs in.
        val trusted = tester.test(loc(pin = changed.presented))
        assertTrue("$trusted", trusted is TestOutcome.Ok)
        assertEquals(changed.presented, (trusted as TestOutcome.Ok).hostKey)
        assertEquals(1, signIns.get())
    }

    @Test fun aStartFolderInsideHomeIsMadeFull() = runBlocking {
        val store = LocationStore(tmp.newFile("locations.json"), AesGcmSecretCipher { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() })
        val tester = LocationTester(NetworkSources(store, OkHttpClient()) { KXmlParser() })
        val ok = tester.test(loc().copy(path = "~/docs"))
        assertTrue("$ok", ok is TestOutcome.Ok)
        assertEquals("/docs", (ok as TestOutcome.Ok).startPath)
    }

    @Test fun wrongPasswordReadsPlainly() = runBlocking {
        try {
            SftpSource(loc(password = "nope")).list("/")
            fail("must refuse")
        } catch (e: IOException) {
            assertEquals("The user name or password was refused.", e.message)
        }
    }
}
