package com.iwankurnia.files.feature.network.source

import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import java.security.MessageDigest
import java.security.PublicKey
import java.util.Base64

/**
 * Trust on first use for SSH host keys, as plain logic: the first key a server shows is pinned when
 * the location is saved; after that only the same key is accepted.
 */
object HostKeyDecision {
    sealed interface Result {
        /** Nothing pinned yet: accept, and pin [fingerprint]. */
        data class FirstUse(val fingerprint: String) : Result

        data object Match : Result

        /** The server shows another key than the pinned one: refuse. */
        data class Mismatch(val expected: String, val presented: String) : Result
    }

    fun decide(pinned: String?, presented: String): Result = when {
        pinned.isNullOrBlank() -> Result.FirstUse(presented)
        same(pinned, presented) -> Result.Match
        else -> Result.Mismatch(pinned, presented)
    }

    /** "SHA256:abc…" fingerprints compare exactly (base64 is case-sensitive); the prefix and padding are optional. */
    fun same(a: String, b: String): Boolean = normalise(a) == normalise(b)

    private fun normalise(fp: String): String = fp.trim().removePrefix("SHA256:").trimEnd('=')

    /** OpenSSH-style fingerprint of a raw SSH public key blob: "SHA256:" + unpadded base64 of SHA-256. */
    fun fingerprint(keyBlob: ByteArray): String =
        "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(keyBlob))

    fun fingerprint(key: PublicKey): String = fingerprint(Buffer.PlainBuffer().putPublicKey(key).compactData)

    /** Short form for the screen: "SHA256:k3Vt…9QwA". */
    fun short(fp: String): String {
        val body = fp.removePrefix("SHA256:")
        return if (body.length <= 12) fp else "SHA256:" + body.take(4) + "…" + body.takeLast(4)
    }
}

/** sshj's hook into [HostKeyDecision]; remembers what it saw so the caller can pin it or explain a refusal. */
class TofuVerifier(private val pinned: String?) : HostKeyVerifier {
    @Volatile var presented: String? = null
        private set

    @Volatile var mismatch: Boolean = false
        private set

    override fun verify(hostname: String?, port: Int, key: PublicKey): Boolean {
        val fp = HostKeyDecision.fingerprint(key)
        presented = fp
        return when (HostKeyDecision.decide(pinned, fp)) {
            is HostKeyDecision.Result.Mismatch -> {
                mismatch = true
                false
            }
            else -> true
        }
    }

    override fun findExistingAlgorithms(hostname: String?, port: Int): List<String> = emptyList()
}
