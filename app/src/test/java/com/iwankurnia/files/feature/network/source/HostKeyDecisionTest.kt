package com.iwankurnia.files.feature.network.source

import com.iwankurnia.files.feature.network.data.LocationKind
import com.iwankurnia.files.feature.network.data.SavedLocation
import com.hierynomus.mserref.NtStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.UnknownHostException
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.util.Base64

class HostKeyDecisionTest {
    @Test fun firstUseAcceptsAndPins() {
        assertEquals(HostKeyDecision.Result.FirstUse("SHA256:abc"), HostKeyDecision.decide(null, "SHA256:abc"))
        assertEquals(HostKeyDecision.Result.FirstUse("SHA256:abc"), HostKeyDecision.decide("  ", "SHA256:abc"))
    }

    @Test fun sameKeyMatchesWhateverTheSpelling() {
        assertEquals(HostKeyDecision.Result.Match, HostKeyDecision.decide("SHA256:abcDEF", "SHA256:abcDEF"))
        assertEquals(HostKeyDecision.Result.Match, HostKeyDecision.decide("abcDEF=", "SHA256:abcDEF"))
    }

    @Test fun anotherKeyIsRefused() {
        assertEquals(HostKeyDecision.Result.Mismatch("SHA256:abcDEF", "SHA256:abcdef"), HostKeyDecision.decide("SHA256:abcDEF", "SHA256:abcdef"))
    }

    @Test fun fingerprintIsOpenSshStyle() {
        val blob = "ssh-ed25519 test blob".toByteArray()
        val expected = "SHA256:" + Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(blob)).trimEnd('=')
        assertEquals(expected, HostKeyDecision.fingerprint(blob))
        assertFalse(HostKeyDecision.fingerprint(blob).endsWith("="))
        assertEquals("SHA256:k3Vt…9QwA", HostKeyDecision.short("SHA256:k3VtAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA9QwA"))
    }

    @Test fun verifierPinsOnFirstUseAndRefusesAChangedKey() {
        val gen = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val key = gen.generateKeyPair().public
        val first = TofuVerifier(null)
        assertTrue(first.verify("pi.local", 22, key))
        val pinned = first.presented!!
        assertTrue(pinned.startsWith("SHA256:"))

        val again = TofuVerifier(pinned)
        assertTrue(again.verify("pi.local", 22, key))
        assertFalse(again.mismatch)

        val other = TofuVerifier(pinned)
        assertFalse(other.verify("pi.local", 22, gen.generateKeyPair().public))
        assertTrue(other.mismatch)
    }

    @Test fun errorsReadPlainly() {
        val nas = SavedLocation("x", LocationKind.SMB, "Home NAS", "192.168.1.10", 445, share = "media")
        assertEquals("Can't reach Home NAS. Check that you're on the same Wi-Fi.", NetErrors.describe(ConnectException("connect timed out"), nas))
        assertEquals("Can't find 192.168.1.10. Check the address, and that you're on the same Wi-Fi.", NetErrors.describe(UnknownHostException("x"), nas))
        assertEquals("The user name or password was refused.", NetErrors.smb(NtStatus.STATUS_LOGON_FAILURE, nas))
        assertEquals("The share \"media\" doesn't exist on 192.168.1.10.", NetErrors.smb(NtStatus.STATUS_BAD_NETWORK_NAME, nas))
        assertEquals("The user name or password was refused.", NetErrors.describe(HttpStatusException(401, "PROPFIND"), nas))
        assertTrue(NetErrors.map(HttpStatusException(404, "GET"), nas) is NetNotFoundException)
        val changed = HostKeyChangedException("SHA256:x")
        assertTrue(NetErrors.describe(RuntimeException("wrapped", changed), nas).startsWith("The server's identity changed"))
        assertTrue(NetErrors.describe(java.net.SocketException("connect failed: EPERM (Operation not permitted)"), nas).contains("Nearby devices"))
    }
}
