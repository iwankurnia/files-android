package com.iwankurnia.files.feature.network.source.webdav

import com.iwankurnia.files.feature.network.source.PinMismatchException
import com.iwankurnia.files.feature.network.sendtopc.SelfSignedCert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.kxml2.io.KXmlParser
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Date

class WebDavLogicTest {
    private fun parse(xml: String) = PropfindParser.parse(xml.byteInputStream(), KXmlParser())

    private val nextcloud = """
        <?xml version="1.0"?>
        <d:multistatus xmlns:d="DAV:" xmlns:s="http://sabredav.org/ns" xmlns:oc="http://owncloud.org/ns">
          <d:response>
            <d:href>/remote.php/dav/files/iwan/My%20Photos/</d:href>
            <d:propstat>
              <d:prop>
                <d:displayname>My Photos</d:displayname>
                <d:getlastmodified>Tue, 15 Nov 1994 12:45:26 GMT</d:getlastmodified>
                <d:resourcetype><d:collection/></d:resourcetype>
              </d:prop>
              <d:status>HTTP/1.1 200 OK</d:status>
            </d:propstat>
            <d:propstat>
              <d:prop><d:getcontentlength/></d:prop>
              <d:status>HTTP/1.1 404 Not Found</d:status>
            </d:propstat>
          </d:response>
          <d:response>
            <d:href>/remote.php/dav/files/iwan/My%20Photos/Bali%202024/</d:href>
            <d:propstat>
              <d:prop>
                <d:displayname>Bali 2024</d:displayname>
                <d:getlastmodified>Wed, 3 Jan 2024 08:00:00 GMT</d:getlastmodified>
                <d:resourcetype><d:collection/></d:resourcetype>
              </d:prop>
              <d:status>HTTP/1.1 200 OK</d:status>
            </d:propstat>
          </d:response>
          <d:response>
            <d:href>/remote.php/dav/files/iwan/My%20Photos/caf%C3%A9%20%2B%20100%25.jpg</d:href>
            <d:propstat>
              <d:prop>
                <d:displayname>something else entirely</d:displayname>
                <d:getcontentlength>2457600</d:getcontentlength>
                <d:getlastmodified>Sat, 30 Nov 2024 10:41:00 GMT</d:getlastmodified>
                <d:resourcetype/>
              </d:prop>
              <d:status>HTTP/1.1 200 OK</d:status>
            </d:propstat>
          </d:response>
        </d:multistatus>
    """.trimIndent()

    @Test fun parsesNextcloudStyleMultistatus() {
        val all = parse(nextcloud)
        assertEquals(3, all.size)
        val (self, folder, file) = all
        assertTrue(self.isCollection)
        assertEquals("/remote.php/dav/files/iwan/My Photos", self.path)
        assertEquals("Bali 2024", folder.name)
        assertTrue(folder.isCollection)
        assertEquals(0, folder.length)
        // The name comes from the href (decoded), not the display name.
        assertEquals("café + 100%.jpg", file.name)
        assertEquals("something else entirely", file.displayName)
        assertFalse(file.isCollection)
        assertEquals(2_457_600L, file.length)
        assertEquals(ZonedDateTime.of(2024, 11, 30, 10, 41, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli(), file.modified)
        assertEquals(ZonedDateTime.of(1994, 11, 15, 12, 45, 26, 0, ZoneOffset.UTC).toInstant().toEpochMilli(), self.modified)
    }

    @Test fun childrenDropTheFolderItself() {
        val kids = PropfindParser.children("/remote.php/dav/files/iwan/My Photos", parse(nextcloud))
        assertEquals(listOf("Bali 2024", "café + 100%.jpg"), kids.map { it.name })
    }

    @Test fun defaultNamespaceAbsoluteHrefsAndApacheDates() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <multistatus xmlns="DAV:">
              <response><href>https://nas.local:5006/share/</href>
                <propstat><prop><resourcetype><collection/></resourcetype></prop><status>HTTP/1.1 200 OK</status></propstat></response>
              <response><href>https://nas.local:5006/share/notes%20(1).txt</href>
                <propstat><prop><getcontentlength>12</getcontentlength><getlastmodified>2024-03-01T09:30:00Z</getlastmodified><resourcetype/></prop>
                <status>HTTP/1.1 200 OK</status></propstat></response>
              <response><href>/share/gone.txt</href><status>HTTP/1.1 404 Not Found</status></response>
            </multistatus>
        """.trimIndent()
        val all = parse(xml)
        assertEquals(2, all.size)
        assertEquals("/share", all[0].path)
        assertEquals("notes (1).txt", all[1].name)
        assertEquals(12L, all[1].length)
        assertEquals(ZonedDateTime.of(2024, 3, 1, 9, 30, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli(), all[1].modified)
        assertEquals(listOf("notes (1).txt"), PropfindParser.children("/share", all).map { it.name })
    }

    @Test fun childrenWhenAProxyRewritesPaths() {
        val xml = """
            <D:multistatus xmlns:D="DAV:">
              <D:response><D:href>/internal/dav/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat></D:response>
              <D:response><D:href>/internal/dav/a.txt</D:href><D:propstat><D:prop><D:getcontentlength>1</D:getcontentlength></D:prop></D:propstat></D:response>
            </D:multistatus>
        """.trimIndent()
        assertEquals(listOf("a.txt"), PropfindParser.children("/dav", parse(xml)).map { it.name })
    }

    @Test fun datesThatMakeNoSenseAreZero() {
        assertEquals(0L, PropfindParser.parseDate("yesterday-ish"))
        assertEquals(0L, PropfindParser.parseDate(""))
    }

    @Test fun digestMatchesRfc2617Example() {
        val params = mapOf(
            "realm" to "testrealm@host.com",
            "nonce" to "dcd98b7102dd2f0e8b11d0f600bfb0c093",
            "qop" to "auth,auth-int",
            "opaque" to "5ccc069c403ebaf9f0171e9517f40e41",
        )
        val h = DigestAuth.header(params, "Mufasa", "Circle Of Life", "GET", "/dir/index.html", 1, "0a4f113b")
        assertTrue(h, h.contains("response=\"6629fae49393a05397450978507c4ef1\""))
        assertTrue(h.contains("nc=00000001"))
        assertTrue(h.contains("qop=auth,") || h.contains("qop=auth "))
        assertTrue(h.contains("opaque=\"5ccc069c403ebaf9f0171e9517f40e41\""))
    }

    private fun cert(): X509Certificate {
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        return SelfSignedCert.create(keys, "nas.local", Date(System.currentTimeMillis() - 60_000), Date(System.currentTimeMillis() + 86_400_000), BigInteger.TEN)
    }

    @Test fun certificatePinsMatchInAnySpelling() {
        val c = cert()
        val hex = CertPins.sha256Hex(c.encoded)
        assertEquals(64, hex.length)
        assertTrue(CertPins.matches(c, hex))
        assertTrue(CertPins.matches(c, hex.lowercase()))
        assertTrue(CertPins.matches(c, CertPins.colons(hex)))
        assertTrue(CertPins.matches(c, CertPins.colons(hex).replace(':', ' ')))
        assertFalse(CertPins.matches(c, ""))
        assertFalse(CertPins.matches(c, hex.dropLast(2)))
        assertFalse(CertPins.matches(cert(), hex))
        assertEquals(hex.take(2) + ":" + hex.substring(2, 4), CertPins.colons(hex).take(5))
        assertTrue(CertPins.short(hex).contains(" … "))
    }

    @Test fun pinnedTrustManagerAcceptsOnlyThePin() {
        val trusted = cert()
        val tm = PinnedTrustManager(CertPins.sha256Hex(trusted.encoded))
        tm.checkServerTrusted(arrayOf(trusted), "ECDHE_ECDSA")
        try {
            tm.checkServerTrusted(arrayOf(cert()), "ECDHE_ECDSA")
            fail("another certificate must be refused")
        } catch (e: PinMismatchException) {
            assertEquals(64, e.presented.length)
        }
        assertNull(runCatching { tm.checkServerTrusted(emptyArray(), "x") }.getOrNull())
    }
}
