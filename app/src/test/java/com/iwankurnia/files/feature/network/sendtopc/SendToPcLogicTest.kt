package com.iwankurnia.files.feature.network.sendtopc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.math.BigInteger
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.util.Date

class SendToPcLogicTest {
    @get:Rule val tmp = TemporaryFolder()

    // --- Path traversal guard ---

    @Test fun pathsStayUnderTheRoot() {
        val root = tmp.newFolder("storage")
        File(root, "Download/From PC").mkdirs()
        File(root, "Download/a.txt").writeText("a")
        val guard = PathGuard(root)
        assertEquals(guard.root, guard.resolve("/"))
        assertEquals(guard.root, guard.resolve(null))
        assertEquals(File(guard.root, "Download/a.txt"), guard.resolve("/Download/a.txt"))
        assertEquals(File(guard.root, "Download/a.txt"), guard.resolve("Download//./a.txt"))
        assertEquals("/Download/From PC", guard.relative(File(root, "Download/From PC")))
        assertEquals("/", guard.relative(root))

        assertNull(guard.resolve("/../etc/passwd"))
        assertNull(guard.resolve("../../.."))
        assertNull(guard.resolve("/Download/../../secret"))
        assertNull(guard.resolve("/Download/..\\..\\secret"))
        assertNull(guard.resolve("/Download/a.txt\u0000.jpg"))
    }

    @Test fun symlinkOutOfTheRootIsRefused() {
        val root = tmp.newFolder("storage2")
        val outside = tmp.newFolder("outside")
        File(outside, "secret.txt").writeText("x")
        val link = File(root, "escape")
        val made = runCatching { Files.createSymbolicLink(link.toPath(), outside.toPath()) }.isSuccess
        if (!made) return // file system without links
        assertNull(PathGuard(root).resolve("/escape/secret.txt"))
        assertNull(PathGuard(root).resolve("/escape"))
    }

    // --- Upload names ---

    @Test fun uploadNamesAreSanitised() {
        assertEquals("evil.sh", UploadNames.sanitise("../../evil.sh"))
        assertEquals("evil.sh", UploadNames.sanitise("C:\\Users\\iwan\\evil.sh"))
        assertEquals("a_b_c_.txt", UploadNames.sanitise("a:b*c?.txt"))
        assertEquals("tab_name.txt", UploadNames.sanitise("tab\tname.txt"))
        assertEquals("file", UploadNames.sanitise(""))
        assertEquals("file", UploadNames.sanitise(null))
        assertEquals("file", UploadNames.sanitise(".."))
        assertEquals("file", UploadNames.sanitise("/"))
        assertEquals("notes", UploadNames.sanitise("notes. . "))
        assertEquals(".bashrc", UploadNames.sanitise(".bashrc"))
        assertEquals("Q4 review.pptx", UploadNames.sanitise("Q4 review.pptx"))
        val long = UploadNames.sanitise("x".repeat(400) + ".mp4")
        assertTrue(long.endsWith(".mp4"))
        assertTrue(long.toByteArray().size <= 240)
        val emoji = UploadNames.sanitise("é".repeat(300) + ".txt")
        assertTrue(emoji.toByteArray(Charsets.UTF_8).size <= 240)
        assertTrue(emoji.endsWith(".txt"))
    }

    @Test fun clashesGetNumbers() {
        val taken = mutableSetOf("a.txt")
        assertEquals("b.txt", UploadNames.unique("b.txt") { it in taken })
        assertEquals("a (1).txt", UploadNames.unique("a.txt") { it in taken })
        taken += "a (1).txt"
        assertEquals("a (2).txt", UploadNames.unique("a.txt") { it in taken })
        assertEquals("backup (1).tar.gz", UploadNames.unique("backup.tar.gz") { it == "backup.tar.gz" })
        assertEquals(".bashrc (1)", UploadNames.unique(".bashrc") { it == ".bashrc" })
        assertEquals("README (1)", UploadNames.unique("README") { it == "README" })
        assertEquals("photo" to ".jpg", UploadNames.split("photo.jpg"))
    }

    // --- Pairing ---

    @Test fun pairingCodeAndLockout() {
        val gate = PairingGate("4817")
        assertEquals(PairingGate.Result.Wrong(4), gate.attempt("10.0.0.2", "1234"))
        assertEquals(PairingGate.Result.Wrong(3), gate.attempt("10.0.0.2", "0000"))
        assertEquals(PairingGate.Result.Ok, gate.attempt("10.0.0.2", " 4817 "))
        assertEquals(PairingGate.Result.Wrong(2), gate.attempt("10.0.0.2", "1111"))
        assertEquals(PairingGate.Result.Wrong(1), gate.attempt("10.0.0.2", "2222"))
        assertEquals(PairingGate.Result.Locked, gate.attempt("10.0.0.2", "3333"))
        // Locked for that browser even with the right code, for the rest of this run.
        assertEquals(PairingGate.Result.Locked, gate.attempt("10.0.0.2", "4817"))
        assertTrue(gate.isLocked("10.0.0.2"))
        // Another browser still has its own tries.
        assertFalse(gate.isLocked("10.0.0.3"))
        assertEquals(PairingGate.Result.Ok, gate.attempt("10.0.0.3", "4817"))
    }

    @Test fun tooManyWrongCodesClosePairingForEveryone() {
        val gate = PairingGate("4817", perClient = 5, total = 6)
        repeat(4) { gate.attempt("a", "0000") }
        assertEquals(PairingGate.Result.Wrong(4), gate.attempt("b", "0000"))
        assertEquals(PairingGate.Result.Locked, gate.attempt("c", "0000"))
        assertTrue(gate.lockedOut)
        assertEquals(PairingGate.Result.Locked, gate.attempt("d", "4817"))
    }

    @Test fun blockedBrowsersCantPairAgain() {
        val gate = PairingGate("4817")
        gate.block("10.0.0.9")
        assertEquals(PairingGate.Result.Locked, gate.attempt("10.0.0.9", "4817"))
    }

    @Test fun codesAreFourDigits() {
        val r = SecureRandom()
        repeat(200) { assertTrue(PairingGate.newCode(r).matches(Regex("\\d{4}"))) }
    }

    // --- Session cookie ---

    @Test fun sessionCookieChecks() {
        val store = SessionStore()
        val s = store.create("10.0.0.2", "Mozilla/5.0 (Windows NT 10.0) Chrome/131.0", approved = false)
        assertEquals(SessionStore.State.WAITING, s.state)
        val header = SessionStore.setCookie(s)
        assertTrue(header.contains("HttpOnly"))
        assertTrue(header.contains("Secure"))
        assertTrue(header.contains("SameSite=Strict"))
        assertTrue(header.contains("Path=/"))
        assertTrue(s.token.length >= 40)

        val cookie = "theme=dark; ${SessionStore.COOKIE}=${s.token}; other=1"
        assertEquals(s, store.fromCookies(cookie, "10.0.0.2"))
        assertNull("another IP can't use a copied cookie", store.fromCookies(cookie, "10.0.0.3"))
        assertNull(store.fromCookies("${SessionStore.COOKIE}=${s.token}x", "10.0.0.2"))
        assertNull(store.fromCookies("${SessionStore.COOKIE}=", "10.0.0.2"))
        assertNull(store.fromCookies(null, "10.0.0.2"))
        assertNull(store.fromCookies("x${SessionStore.COOKIE}=${s.token}", "10.0.0.2"))

        val t = store.create("10.0.0.2", "", approved = true)
        assertNotEquals(s.token, t.token)
        store.revoke(s.id)
        assertNull(store.fromCookies(cookie, "10.0.0.2"))
        assertNotNull(store.get(t.id))
        assertTrue(SessionStore.clearCookie().contains("Max-Age=0"))
    }

    // --- Small parsers ---

    @Test fun rangesForResumedDownloads() {
        assertEquals(ByteRange.Result.Full, ByteRange.parse(null, 1000))
        assertEquals(ByteRange.Result.Part(0, 999), ByteRange.parse("bytes=0-", 1000))
        assertEquals(ByteRange.Result.Part(100, 199), ByteRange.parse("bytes=100-199", 1000))
        assertEquals(ByteRange.Result.Part(500, 999), ByteRange.parse("bytes=500-5000", 1000))
        assertEquals(ByteRange.Result.Part(900, 999), ByteRange.parse("bytes=-100", 1000))
        assertEquals(ByteRange.Result.Unsatisfiable, ByteRange.parse("bytes=1000-", 1000))
        assertEquals(ByteRange.Result.Full, ByteRange.parse("bytes=0-1,5-6", 1000))
        assertEquals(ByteRange.Result.Full, ByteRange.parse("items=0-1", 1000))
    }

    @Test fun userAgentsShortNames() {
        assertEquals("Chrome on Windows", UserAgents.short("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"))
        assertEquals("Edge on Windows", UserAgents.short("Mozilla/5.0 (Windows NT 10.0) AppleWebKit/537.36 Chrome/131.0 Safari/537.36 Edg/131.0"))
        assertEquals("Safari on macOS", UserAgents.short("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Safari/605.1.15"))
        assertEquals("Firefox on Linux", UserAgents.short("Mozilla/5.0 (X11; Ubuntu; Linux x86_64; rv:133.0) Gecko/20100101 Firefox/133.0"))
        assertEquals("A browser", UserAgents.short(null))
    }

    @Test fun downloadNamesAreSafeInHeaders() {
        assertEquals(
            "attachment; filename=\"Q4 review _final_.pptx\"; filename*=UTF-8''Q4%20review%20%22final%22.pptx",
            SendToPcServer.contentDisposition("Q4 review \"final\".pptx"),
        )
        assertTrue(SendToPcServer.contentDisposition("café.jpg").contains("filename*=UTF-8''caf%C3%A9.jpg"))
    }

    // --- TLS identity ---

    @Test fun selfSignedCertificateServesTls() {
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val cert = SelfSignedCert.create(keys, "Files on Pixel 9", Date(System.currentTimeMillis() - 60_000), Date(System.currentTimeMillis() + 86_400_000), BigInteger.valueOf(42))
        val id = ServerIdentity(keys.private, cert)
        val expected = MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }
        assertEquals(expected, id.fingerprint)
        assertEquals(32, id.fingerprint.split(':').size)
        assertTrue(TlsSelfTest.handshake(id.sslContext()))
        assertEquals(4 + 3, ServerIdentity.short(id.fingerprint).split(':', ' ').count { it.length == 2 })
        assertEquals(4, ServerIdentity.rows(id.fingerprint).lines().size)
    }

    @Test fun aKeyThatDoesNotFitTheCertificateFailsTheSelfTest() {
        val gen = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val keys = gen.generateKeyPair()
        val cert = SelfSignedCert.create(keys, "x", Date(System.currentTimeMillis() - 60_000), Date(System.currentTimeMillis() + 86_400_000), BigInteger.ONE)
        val wrong = ServerIdentity(gen.generateKeyPair().private, cert)
        assertFalse(TlsSelfTest.handshake(wrong.sslContext()))
    }
}
