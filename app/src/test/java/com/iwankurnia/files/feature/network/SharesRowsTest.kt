package com.iwankurnia.files.feature.network

import com.iwankurnia.files.feature.network.data.LocationKind
import com.iwankurnia.files.feature.network.data.SavedLocation
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The shares contract's rows (SharesProvider, docs/SHARES_PROVIDER.md). */
class SharesRowsTest {
    private val smb = SavedLocation(
        id = "a1", kind = LocationKind.SMB, name = "Home NAS", host = "192.168.1.10", port = 445,
        share = "media", path = "/Music", user = "iwan", password = "pw",
    )
    private val sftp = SavedLocation(
        id = "b2", kind = LocationKind.SFTP, name = "Pi", host = "pi.local", port = 22, path = "/home/pi",
        user = "pi", privateKey = "-----BEGIN OPENSSH PRIVATE KEY-----", keyName = "id_ed25519", passphrase = "pp",
        hostKeyFingerprint = "SHA256:abc",
    )
    private val dav = SavedLocation(
        id = "c3", kind = LocationKind.WEBDAV, name = "Nextcloud", host = "cloud.lan", port = 8443,
        path = "/remote.php/dav/files/iwan", https = true, pinnedCertSha256 = "ab12",
    )

    @Test fun `auth kind follows the secrets`() {
        assertEquals(SharesContract.AUTH_PASSWORD, SharesRows.authOf(smb))
        assertEquals(SharesContract.AUTH_KEY, SharesRows.authOf(sftp))
        assertEquals(SharesContract.AUTH_NONE, SharesRows.authOf(dav))
    }

    @Test fun `every column has a value`() {
        for (l in listOf(smb, sftp, dav)) for (c in SharesContract.COLUMNS) {
            check(SharesRows.valueOf(l, c) != null) { "$c is null for ${l.id}" }
        }
    }

    @Test fun `connection details come through as saved`() {
        assertEquals("SMB", SharesRows.valueOf(smb, SharesContract.COL_PROTOCOL))
        assertEquals("media", SharesRows.valueOf(smb, SharesContract.COL_SHARE))
        assertEquals("/Music", SharesRows.valueOf(smb, SharesContract.COL_ROOT_PATH))
        assertEquals("pw", SharesRows.valueOf(smb, SharesContract.COL_PASSWORD))
        assertEquals("pp", SharesRows.valueOf(sftp, SharesContract.COL_PASSPHRASE))
        assertEquals("SHA256:abc", SharesRows.valueOf(sftp, SharesContract.COL_HOST_KEY_FINGERPRINT))
        assertEquals(1, SharesRows.valueOf(dav, SharesContract.COL_HTTPS))
        assertEquals(8443, SharesRows.valueOf(dav, SharesContract.COL_PORT))
        assertEquals("ab12", SharesRows.valueOf(dav, SharesContract.COL_PINNED_CERT_SHA256))
        // WebDAV browsing starts at "/" under the server's WebDAV path.
        assertEquals("/", SharesRows.valueOf(dav, SharesContract.COL_ROOT_PATH))
        assertNull(SharesRows.valueOf(dav, "nonsense"))
    }

    @Test fun `projection keeps known columns in order, else all`() {
        assertArrayEquals(arrayOf("host", "id"), SharesRows.columns(arrayOf("host", "nope", "id", "host")))
        assertArrayEquals(SharesContract.COLUMNS, SharesRows.columns(null))
        assertArrayEquals(SharesContract.COLUMNS, SharesRows.columns(arrayOf("nope")))
    }

    @Test fun `uris`() {
        assertNull(SharesRows.idOf(listOf("locations")))
        assertEquals("a1", SharesRows.idOf(listOf("locations", "a1")))
        for (bad in listOf(emptyList(), listOf("items"), listOf("locations", "a1", "x"))) {
            try {
                SharesRows.idOf(bad)
                error("accepted $bad")
            } catch (_: IllegalArgumentException) {
            }
        }
    }
}
