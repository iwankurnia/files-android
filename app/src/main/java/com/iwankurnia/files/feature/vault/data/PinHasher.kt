package com.iwankurnia.files.feature.vault.data

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * PIN storage, as in Gallery: only a salted PBKDF2-HMAC-SHA256 hash is kept, as
 * "pbkdf2-sha256$<iterations>$<salt base64>$<hash base64>". The PIN itself is never stored.
 * Files asks for a [PIN_LENGTH]-digit PIN; [verify] accepts any stored length Gallery allowed.
 */
object PinHasher {
    const val PIN_LENGTH = 6
    const val MIN_LENGTH = 4
    const val MAX_LENGTH = 8
    const val DEFAULT_ITERATIONS = 120_000
    private const val PREFIX = "pbkdf2-sha256"
    private const val SEP = '$'
    private val random = SecureRandom()

    fun isValid(pin: String): Boolean = pin.length in MIN_LENGTH..MAX_LENGTH && pin.all { it in '0'..'9' }

    /** What Files' own setup accepts: exactly six digits. */
    fun isValidNew(pin: String): Boolean = pin.length == PIN_LENGTH && isValid(pin)

    fun hash(pin: String, iterations: Int = DEFAULT_ITERATIONS, salt: ByteArray = ByteArray(16).also(random::nextBytes)): String {
        require(isValid(pin)) { "PIN must be $MIN_LENGTH to $MAX_LENGTH digits" }
        return record(iterations, salt, derive(pin, salt, iterations))
    }

    /** The stored form from its parts (also how Gallery's record is adopted, unchanged). */
    fun record(iterations: Int, salt: ByteArray, hash: ByteArray): String {
        val b64 = Base64.getEncoder()
        return listOf(PREFIX, iterations.toString(), b64.encodeToString(salt), b64.encodeToString(hash)).joinToString(SEP.toString())
    }

    fun verify(pin: String, stored: String): Boolean {
        val parts = stored.split(SEP)
        if (parts.size != 4 || parts[0] != PREFIX) return false
        val iterations = parts[1].toIntOrNull()?.takeIf { it in 1..10_000_000 } ?: return false
        return runCatching {
            val dec = Base64.getDecoder()
            val salt = dec.decode(parts[2])
            val expected = dec.decode(parts[3])
            MessageDigest.isEqual(derive(pin, salt, iterations), expected)
        }.getOrDefault(false)
    }

    private fun derive(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val chars = pin.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, 256)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }
}

/**
 * The first move from Gallery: when Files has no PIN yet it adopts Gallery's PIN record as is
 * (same PBKDF2-SHA256 format, so no re-hash and the user notices nothing). When Files already has
 * a PIN, Files' PIN stays and the record is refused. Pure, unit-tested; VaultSession stores it.
 */
object PinAdoption {
    const val MIN_ITERATIONS = 100_000
    const val MAX_ITERATIONS = 10_000_000
    const val HASH_BYTES = 32
    const val MIN_SALT_BYTES = 16
    const val MAX_SALT_BYTES = 64
    const val REFUSED_HAS_PIN = "has_pin"
    const val REFUSED_BAD_RECORD = "bad_request"

    sealed interface Outcome {
        /** Store [record] as Files' PIN, with fresh back-off state. */
        data class Adopt(val record: String) : Outcome
        data class Refused(val code: String, val message: String) : Outcome
    }

    fun decide(filesHasPin: Boolean, salt: ByteArray?, hash: ByteArray?, iterations: Int): Outcome = when {
        filesHasPin -> Outcome.Refused(REFUSED_HAS_PIN, "The vault in Files already has a PIN; that PIN stays.")
        salt == null || salt.size !in MIN_SALT_BYTES..MAX_SALT_BYTES ->
            Outcome.Refused(REFUSED_BAD_RECORD, "The PIN record's salt is missing or the wrong size.")
        hash == null || hash.size != HASH_BYTES ->
            Outcome.Refused(REFUSED_BAD_RECORD, "The PIN record's hash is missing or the wrong size.")
        iterations !in MIN_ITERATIONS..MAX_ITERATIONS ->
            Outcome.Refused(REFUSED_BAD_RECORD, "The PIN record needs between 100,000 and 10,000,000 iterations.")
        else -> Outcome.Adopt(PinHasher.record(iterations, salt, hash))
    }
}

/** Wrong-PIN back-off: five free tries, then 30 s, doubling for each further miss, at most 16 min. */
object PinPolicy {
    const val FREE_TRIES = 5
    const val MAX_WAIT_MS = 30_000L shl 5

    fun lockoutMillis(failures: Int): Long =
        if (failures < FREE_TRIES) 0L else 30_000L shl minOf(failures - FREE_TRIES, 5)

    /**
     * When the wait after [failures] wrong tries ends, on the elapsed-time clock
     * (SystemClock.elapsedRealtime), which changing the date and time does not move; 0 = no wait.
     * [stored] and [storedBoot] are the deadline kept earlier and the boot count it was set in.
     * That clock starts again at zero on every boot, so after a restart ([boot] differs) the full
     * wait for [failures] starts again from [now]. The wait left is never longer than that full
     * wait (itself at most [MAX_WAIT_MS]), whatever was stored.
     */
    fun waitDeadline(failures: Int, stored: Long, storedBoot: Int, now: Long, boot: Int): Long {
        val full = lockoutMillis(failures)
        if (full <= 0L) return 0L
        val deadline = if (boot != storedBoot) now + full else stored
        return if (deadline <= now) 0L else minOf(deadline, now + full)
    }
}

sealed interface PinResult {
    data object Ok : PinResult
    data class Wrong(val triesBeforeWait: Int) : PinResult
    data class Wait(val untilMillis: Long) : PinResult
}
