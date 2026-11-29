package com.iwankurnia.files.feature.vault

import com.iwankurnia.files.core.data.VaultLockAfter
import com.iwankurnia.files.feature.vault.data.PinAdoption
import com.iwankurnia.files.feature.vault.data.PinHasher
import com.iwankurnia.files.feature.vault.data.PinPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

class PinTest {
    private val fast = 1_000

    @Test fun `right PIN verifies, wrong one does not`() {
        val stored = PinHasher.hash("482193", iterations = fast)
        assertTrue(PinHasher.verify("482193", stored))
        assertFalse(PinHasher.verify("482194", stored))
        assertFalse(PinHasher.verify("4821930", stored))
    }

    @Test fun `stored form holds no PIN, is salted and uses Gallery's format`() {
        val a = PinHasher.hash("123456", iterations = fast)
        val b = PinHasher.hash("123456", iterations = fast)
        assertFalse(a.contains("123456"))
        assertNotEquals(a, b)
        assertTrue(a.startsWith("pbkdf2-sha256$1000$"))
        assertEquals(4, a.split('$').size)
        assertTrue(PinHasher.verify("123456", b))
    }

    @Test fun `default is 120000 iterations`() {
        assertTrue(PinHasher.hash("123456").startsWith("pbkdf2-sha256$120000$"))
    }

    @Test fun `Files asks for exactly six digits but verifies Gallery's 4 to 8`() {
        assertTrue(PinHasher.isValidNew("000000"))
        assertFalse(PinHasher.isValidNew("12345"))
        assertFalse(PinHasher.isValidNew("1234567"))
        assertFalse(PinHasher.isValidNew("12a456"))
        val gallery4 = PinHasher.hash("4821", iterations = fast)
        assertTrue(PinHasher.verify("4821", gallery4))
    }

    @Test fun `damaged stored hashes never verify`() {
        assertFalse(PinHasher.verify("123456", ""))
        assertFalse(PinHasher.verify("123456", "pbkdf2-sha256\$x\$abc\$def"))
        assertFalse(PinHasher.verify("123456", "md5\$1000\$abc\$def"))
        assertFalse(PinHasher.verify("123456", "pbkdf2-sha256\$0\$abc\$def"))
    }

    @Test fun `five free tries, then a doubling wait with a ceiling`() {
        assertEquals(0L, PinPolicy.lockoutMillis(4))
        assertEquals(30_000L, PinPolicy.lockoutMillis(5))
        assertEquals(60_000L, PinPolicy.lockoutMillis(6))
        assertEquals(120_000L, PinPolicy.lockoutMillis(7))
        assertEquals(960_000L, PinPolicy.lockoutMillis(10))
        assertEquals(960_000L, PinPolicy.lockoutMillis(50))
        assertEquals(16 * 60_000L, PinPolicy.MAX_WAIT_MS)
    }

    @Test fun `the wait counts down on the elapsed clock and restarts after a reboot`() {
        val setAt = 100_000L
        val deadline = setAt + PinPolicy.lockoutMillis(5)
        assertEquals(deadline, PinPolicy.waitDeadline(5, deadline, storedBoot = 7, now = setAt + 10_000, boot = 7))
        assertEquals(0L, PinPolicy.waitDeadline(5, deadline, storedBoot = 7, now = deadline, boot = 7))
        assertEquals(3_000L + 60_000L, PinPolicy.waitDeadline(6, stored = 500_000, storedBoot = 7, now = 3_000, boot = 8))
        assertEquals(0L, PinPolicy.waitDeadline(4, stored = Long.MAX_VALUE, storedBoot = 7, now = 1_000, boot = 7))
        assertEquals(1_000L + 30_000L, PinPolicy.waitDeadline(5, stored = Long.MAX_VALUE, storedBoot = 7, now = 1_000, boot = 7))
    }

    // ---- adopting Gallery's PIN record ----------------------------------------------------------

    /** Gallery's PinHasher, written out independently: PBKDF2-HMAC-SHA256, 256-bit, 16-byte salt. */
    private fun galleryRecord(pin: String, iterations: Int = 120_000): Triple<ByteArray, ByteArray, Int> {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pin.toCharArray(), salt, iterations, 256)).encoded
        return Triple(salt, hash, iterations)
    }

    @Test fun `no PIN in Files - Gallery's record is adopted unchanged and verifies its PIN`() {
        val (salt, hash, iterations) = galleryRecord("482193")
        val outcome = PinAdoption.decide(filesHasPin = false, salt = salt, hash = hash, iterations = iterations)
        assertTrue(outcome is PinAdoption.Outcome.Adopt)
        val record = (outcome as PinAdoption.Outcome.Adopt).record
        val b64 = Base64.getEncoder()
        assertEquals("pbkdf2-sha256$120000$${b64.encodeToString(salt)}$${b64.encodeToString(hash)}", record)
        assertTrue(PinHasher.verify("482193", record))
        assertFalse(PinHasher.verify("482190", record))
    }

    @Test fun `Files already has a PIN - adoption is refused and Files' PIN stays`() {
        val (salt, hash, iterations) = galleryRecord("482193")
        val outcome = PinAdoption.decide(filesHasPin = true, salt = salt, hash = hash, iterations = iterations)
        assertEquals(PinAdoption.REFUSED_HAS_PIN, (outcome as PinAdoption.Outcome.Refused).code)
    }

    @Test fun `too few or absurd iterations are refused`() {
        val salt = ByteArray(16)
        val hash = ByteArray(32)
        for (bad in listOf(0, -1, 1_000, 99_999, 10_000_001)) {
            val outcome = PinAdoption.decide(false, salt, hash, bad)
            assertEquals("iterations $bad", PinAdoption.REFUSED_BAD_RECORD, (outcome as PinAdoption.Outcome.Refused).code)
        }
        assertTrue(PinAdoption.decide(false, salt, hash, 100_000) is PinAdoption.Outcome.Adopt)
    }

    @Test fun `salt and hash lengths are checked`() {
        fun refused(salt: ByteArray?, hash: ByteArray?) =
            PinAdoption.decide(false, salt, hash, 120_000) is PinAdoption.Outcome.Refused
        assertTrue(refused(null, ByteArray(32)))
        assertTrue(refused(ByteArray(8), ByteArray(32)))
        assertTrue(refused(ByteArray(65), ByteArray(32)))
        assertTrue(refused(ByteArray(16), null))
        assertTrue(refused(ByteArray(16), ByteArray(31)))
        assertTrue(refused(ByteArray(16), ByteArray(64)))
        assertFalse(refused(ByteArray(16), ByteArray(32)))
        assertFalse(refused(ByteArray(64), ByteArray(32)))
    }

    // ---- auto-lock timing -----------------------------------------------------------------------

    @Test fun `lock delay follows the setting, extended by a picker grace or Gallery's lease`() {
        assertEquals(1_000L, AutoLockRule.dueAt(1_000, VaultLockAfter.ON_LEAVE, 0, 0))
        assertEquals(61_000L, AutoLockRule.dueAt(1_000, VaultLockAfter.ONE_MIN, 0, 0))
        assertEquals(301_000L, AutoLockRule.dueAt(1_000, VaultLockAfter.FIVE_MIN, 0, 0))
        assertEquals(121_000L, AutoLockRule.dueAt(1_000, VaultLockAfter.ON_LEAVE, graceUntil = 121_000, clientUntil = 0))
        assertEquals(90_000L, AutoLockRule.dueAt(1_000, VaultLockAfter.ONE_MIN, graceUntil = 0, clientUntil = 90_000))
        assertEquals(60_000L, AutoLockRule.clientLease(VaultLockAfter.ON_LEAVE))
        assertEquals(300_000L, AutoLockRule.clientLease(VaultLockAfter.FIVE_MIN))
    }

    @Test fun `the footer under the keypad matches the setting`() {
        assertEquals("Locks 1 minute after you leave Files.", lockFooter(VaultLockAfter.ONE_MIN))
        assertEquals("Locks again as soon as you leave Files.", lockFooter(VaultLockAfter.ON_LEAVE))
        assertEquals("Locks 5 minutes after you leave Files.", lockFooter(VaultLockAfter.FIVE_MIN))
    }

    @Test fun `only settings that make the vault easier to open need the PIN, and only while locked`() {
        assertTrue(VaultSettingsRule.weakens(fingerprintOn = true))
        assertFalse(VaultSettingsRule.weakens(fingerprintOn = false))
        assertTrue(VaultSettingsRule.weakens(VaultLockAfter.ON_LEAVE, VaultLockAfter.ONE_MIN))
        assertTrue(VaultSettingsRule.weakens(VaultLockAfter.ONE_MIN, VaultLockAfter.FIVE_MIN))
        assertFalse(VaultSettingsRule.weakens(VaultLockAfter.FIVE_MIN, VaultLockAfter.ON_LEAVE))
        assertFalse(VaultSettingsRule.weakens(VaultLockAfter.ONE_MIN, VaultLockAfter.ONE_MIN))

        assertTrue(VaultSettingsRule.asksForPin(weakens = true, hasPin = true, unlocked = false))
        assertFalse(VaultSettingsRule.asksForPin(weakens = true, hasPin = true, unlocked = true))
        assertFalse(VaultSettingsRule.asksForPin(weakens = false, hasPin = true, unlocked = false))
        // No PIN yet: nothing to protect.
        assertFalse(VaultSettingsRule.asksForPin(weakens = true, hasPin = false, unlocked = false))
        // Not read from disk yet: ask, to be safe.
        assertTrue(VaultSettingsRule.asksForPin(weakens = true, hasPin = null, unlocked = false))
    }
}
