package com.iwankurnia.files.feature.network

import com.iwankurnia.files.feature.network.data.AesGcmSecretCipher
import com.iwankurnia.files.feature.network.data.LocationCodec
import com.iwankurnia.files.feature.network.data.LocationKind
import com.iwankurnia.files.feature.network.data.LocationStore
import com.iwankurnia.files.feature.network.data.NetPaths
import com.iwankurnia.files.feature.network.data.SavedLocation
import com.iwankurnia.files.feature.network.source.SmbAuth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator

class NetworkDataTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun softwareCipher() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().let { k -> AesGcmSecretCipher { k } }

    private val nas = SavedLocation(
        id = "a1", kind = LocationKind.SMB, name = "Home NAS", host = "192.168.1.10", port = 445, share = "media",
        user = "iwan", password = "s3cret pässword",
    )
    private val pi = SavedLocation(
        id = "b2", kind = LocationKind.SFTP, name = "Raspberry Pi", host = "pi.local", port = 22, path = "/home/pi",
        user = "pi", privateKey = "-----BEGIN OPENSSH PRIVATE KEY-----\nabc\n-----END OPENSSH PRIVATE KEY-----\n",
        keyName = "id_ed25519", passphrase = "horse battery", hostKeyFingerprint = "SHA256:k3VtAbCdEf9QwA",
    )
    private val dav = SavedLocation(
        id = "c3", kind = LocationKind.WEBDAV, name = "Office share", host = "files.office.lan", port = 8443,
        path = "/remote.php/dav/files/iwan", user = "iwan", password = "app-pass", pinnedCertSha256 = "AB".repeat(32),
    )

    // --- SMB path mapping ---

    @Test fun smbPathsJoinInsideTheShare() {
        assertEquals("", NetPaths.toSmb("/"))
        assertEquals("", NetPaths.toSmb(""))
        assertEquals("Photos", NetPaths.toSmb("/Photos"))
        assertEquals("Photos\\2024\\Bali", NetPaths.toSmb("/Photos/2024/Bali/"))
        assertEquals("a b\\c", NetPaths.toSmb("//a b//c"))
    }

    @Test fun shareFieldSplitsIntoShareAndStartFolder() {
        assertEquals("media" to "/", NetPaths.splitShare("media"))
        assertEquals("media" to "/Movies/HD", NetPaths.splitShare("media/Movies/HD/"))
        assertEquals("media" to "/Movies", NetPaths.splitShare("/media\\Movies"))
        assertEquals("media" to "/", NetPaths.splitShare("\\\\nas\\media"))
        assertEquals("" to "/", NetPaths.splitShare("  "))
    }

    @Test fun pathHelpers() {
        assertEquals("/", NetPaths.normalise(""))
        assertEquals("/a/b", NetPaths.normalise("a//b/./"))
        assertEquals("/a/b", NetPaths.child("/a", "b"))
        assertEquals("/b", NetPaths.child("/", "b"))
        assertEquals("/a", NetPaths.parent("/a/b"))
        assertEquals("/", NetPaths.parent("/a"))
        assertEquals("b", NetPaths.name("/a/b"))
        assertEquals("", NetPaths.name("/"))
    }

    @Test fun aBackslashIsPartOfANameExceptOnSmb() {
        // SFTP and WebDAV: "a\b" is one item in /d, never the item b inside a folder a.
        assertEquals(listOf("d", "a\\b"), NetPaths.segments("/d/a\\b"))
        assertEquals("/d/a\\b", NetPaths.normalise("/d/a\\b"))
        assertEquals("/d", NetPaths.parent("/d/a\\b"))
        assertEquals("a\\b", NetPaths.name("/d/a\\b"))
        assertEquals("/d/a\\b", NetPaths.child("/d", "a\\b"))
        // SMB names can't hold one, so there it still separates.
        assertEquals("d\\a\\b", NetPaths.toSmb("/d/a\\b"))
        assertEquals(listOf("d", "a", "b"), NetPaths.smbSegments("/d/a\\b"))
    }

    @Test fun percentCodingRoundTrips() {
        assertEquals("a b%c", NetPaths.percentDecode("a%20b%25c"))
        assertEquals("café+tea", NetPaths.percentDecode("caf%C3%A9+tea"))
        assertEquals("100%", NetPaths.percentDecode("100%"))
        assertEquals("a%20b", NetPaths.encodeSegment("a b"))
        assertEquals("caf%C3%A9", NetPaths.encodeSegment("café"))
        assertEquals("50%25%20off%23%3F", NetPaths.encodeSegment("50% off#?"))
        val odd = "Q4 review (final) #2 — 100%.pptx"
        assertEquals(odd, NetPaths.percentDecode(NetPaths.encodeSegment(odd)))
    }

    @Test fun smbUserSplitsDomain() {
        assertEquals(SmbAuth.Parts("iwan", "WORKGROUP"), SmbAuth.split("WORKGROUP\\iwan"))
        assertEquals(SmbAuth.Parts("iwan", null), SmbAuth.split(" iwan "))
    }

    // --- How locations read on screen ---

    @Test fun addressesAndDetails() {
        assertEquals("SMB · 192.168.1.10 · media", nas.address)
        assertEquals("SMB · 192.168.1.10", nas.detail)
        assertEquals("SMB · 192.168.1.10 · media/Movies", nas.copy(path = "/Movies").address)
        assertEquals("SFTP · pi.local · /home/pi", pi.address)
        assertEquals("SFTP · pi.local:2222 · /home/pi", pi.copy(port = 2222).address)
        assertEquals("WebDAV · https://files.office.lan:8443 · /remote.php/dav/files/iwan", dav.address)
        assertEquals("/", dav.rootPath)
        assertEquals("/home/pi", pi.rootPath)
        assertEquals("/", nas.rootPath)
        assertEquals("/Movies", nas.copy(path = "Movies").rootPath)
        assertFalse("secrets never print", nas.toString().contains("s3cret"))
    }

    @Test fun kindsParseFromRoutes() {
        assertEquals(LocationKind.WEBDAV, LocationKind.parse("WEBDAVS"))
        assertEquals(LocationKind.WEBDAV, LocationKind.parse("WebDAV"))
        assertEquals(LocationKind.SFTP, LocationKind.parse("sftp"))
        assertNull(LocationKind.parse("ftp"))
        assertEquals(80, LocationKind.WEBDAV.defaultPort(https = false))
        assertEquals(443, LocationKind.WEBDAV.defaultPort())
    }

    @Test fun hostPortSplitting() {
        assertEquals("192.168.1.10" to 8080, AddLocationViewModel.splitHostPort("192.168.1.10:8080"))
        assertEquals("nas.local" to null, AddLocationViewModel.splitHostPort(" nas.local "))
        assertEquals("fe80::1" to 22, AddLocationViewModel.splitHostPort("[fe80::1]:22"))
        assertEquals("fe80::1" to null, AddLocationViewModel.splitHostPort("fe80::1"))
        assertTrue(AddLocationViewModel.looksLikePrivateKey("-----BEGIN OPENSSH PRIVATE KEY-----\n"))
        assertFalse(AddLocationViewModel.looksLikePrivateKey("ssh-ed25519 AAAAC3Nza… iwan@mac"))
    }

    // --- Saved list on disk ---

    @Test fun jsonRoundTripKeepsEverythingAndSealsSecrets() {
        val codec = LocationCodec(softwareCipher())
        val text = codec.encode(listOf(nas, pi, dav))
        for (secret in listOf("s3cret pässword", "horse battery", "OPENSSH PRIVATE KEY", "app-pass")) {
            assertFalse("\"$secret\" must not be readable in the file", text.contains(secret))
        }
        assertTrue(text.contains("Home NAS"))
        assertEquals(listOf(nas, pi, dav), codec.decode(text))
    }

    @Test fun anotherKeyLosesOnlyTheSecrets() {
        val text = LocationCodec(softwareCipher()).encode(listOf(nas))
        val back = LocationCodec(softwareCipher()).decode(text).single()
        assertEquals("", back.password)
        assertEquals(nas.copy(password = ""), back)
    }

    @Test fun storeWritesAndReloads() {
        val cipher = softwareCipher()
        val file = File(tmp.root, "network/locations.json")
        val store = LocationStore(file, cipher)
        store.load()
        store.upsert(nas)
        store.upsert(pi.copy(hostKeyFingerprint = ""))
        store.pinHostKey(pi.id, "SHA256:first")
        store.pinHostKey(pi.id, "SHA256:second") // a pin, once set, stays
        store.upsert(nas.copy(name = "NAS"))
        val again = LocationStore(file, cipher).apply { load() }
        assertEquals(listOf("NAS", "Raspberry Pi"), again.locations.value.map { it.name })
        assertEquals("SHA256:first", again.find(pi.id)?.hostKeyFingerprint)
        again.delete(nas.id)
        assertEquals(listOf(pi.id), LocationStore(file, cipher).apply { load() }.locations.value.map { it.id })
    }
}
