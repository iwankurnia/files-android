package com.iwankurnia.files.feature.network.source.webdav

import com.iwankurnia.files.feature.network.source.PinMismatchException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** Certificate fingerprints and "trust exactly this one" pins for WebDAV servers with their own certificates. */
object CertPins {
    /** SHA-256 of the DER bytes, upper-case hex without separators. */
    fun sha256Hex(der: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(der).joinToString("") { "%02X".format(it) }

    /** Accepts "7c:41:9e…", "7C 41 9E…" or plain hex. */
    fun normalise(pin: String): String = pin.filter { it.isLetterOrDigit() }.uppercase()

    fun matches(cert: X509Certificate, pin: String): Boolean {
        val p = normalise(pin)
        return p.length == 64 && MessageDigest.isEqual(sha256Hex(cert.encoded).toByteArray(), p.toByteArray())
    }

    /** "7C:41:9E:…" */
    fun colons(hex: String): String = normalise(hex).chunked(2).joinToString(":")

    /** "7C:41:9E:2B … 5F:A0:D2" */
    fun short(hex: String): String {
        val pairs = normalise(hex).chunked(2)
        return if (pairs.size <= 7) pairs.joinToString(":") else pairs.take(4).joinToString(":") + " … " + pairs.takeLast(3).joinToString(":")
    }
}

/** Trusts one certificate, by its SHA-256, and nothing else (no CA check, no name check). */
class PinnedTrustManager(private val pin: String) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("No certificate.")
        if (!CertPins.matches(leaf, pin)) throw PinMismatchException(CertPins.sha256Hex(leaf.encoded))
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException("Not a server.")
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    fun sslContext(): SSLContext = SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@PinnedTrustManager), SecureRandom()) }

    /** The pin already proves who the server is, so the name in the certificate doesn't have to match. */
    fun hostnameVerifier(fallback: HostnameVerifier): HostnameVerifier = HostnameVerifier { host, session: SSLSession ->
        val leaf = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }.getOrNull()
        if (leaf != null && CertPins.matches(leaf, pin)) true else fallback.verify(host, session)
    }
}

/** Fetches a server's certificate without trusting it and without sending anything (for "Trust this certificate"). */
object CertProbe {
    fun leafCertificate(host: String, port: Int, timeoutMs: Int = 8_000): X509Certificate? {
        var seen: X509Certificate? = null
        val capture = object : X509TrustManager {
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                seen = chain?.firstOrNull()
            }
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(capture), SecureRandom()) }
        Socket().use { raw ->
            raw.connect(InetSocketAddress(host, port), timeoutMs)
            raw.soTimeout = timeoutMs
            (ctx.socketFactory.createSocket(raw, host, port, true) as SSLSocket).use { it.startHandshake() }
        }
        return seen
    }
}
