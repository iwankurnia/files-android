package com.iwankurnia.files.feature.network.sendtopc

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/** The phone's own certificate for Send to PC, and the TLS server context made from it. */
class ServerIdentity(private val key: PrivateKey, val certificate: X509Certificate) {
    /** SHA-256 of the certificate's DER bytes: what the browser shows in its certificate viewer. */
    val fingerprint: String = MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString(":") { "%02X".format(it) }

    fun sslContext(): SSLContext = SSLContext.getInstance("TLS").apply {
        init(arrayOf(SingleKeyManager(ALIAS, key, arrayOf(certificate))), null, SecureRandom())
    }

    companion object {
        const val ALIAS = "files_send_to_pc"

        /** "7C:41:9E:2B … 5F:A0:D2". */
        fun short(fingerprint: String): String {
            val p = fingerprint.split(':')
            return if (p.size <= 7) fingerprint else p.take(4).joinToString(":") + " … " + p.takeLast(3).joinToString(":")
        }

        /** The full fingerprint in rows of eight pairs, for "Show all". */
        fun rows(fingerprint: String): String = fingerprint.split(':').chunked(8).joinToString("\n") { it.joinToString(":") }
    }
}

/** A key manager with exactly one key: works with Android's TLS (Conscrypt) and the JDK's. */
class SingleKeyManager(
    private val alias: String,
    private val key: PrivateKey,
    private val chain: Array<X509Certificate>,
) : X509ExtendedKeyManager() {
    private fun fits(keyType: String?): Boolean = keyType == null || keyType.contains(key.algorithm, ignoreCase = true) ||
        (key.algorithm.equals("EC", true) && keyType.contains("EC", ignoreCase = true))

    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = if (fits(keyType)) arrayOf(alias) else null
    override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = if (fits(keyType)) alias else null
    override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?): String? = if (fits(keyType)) alias else null
    override fun getCertificateChain(alias: String?): Array<X509Certificate>? = if (alias == this.alias) chain else null
    override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == this.alias) key else null
    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
    override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null
}

/** A self-signed server certificate made with BouncyCastle (the fallback when the Keystore can't serve TLS). */
object SelfSignedCert {
    fun create(keys: KeyPair, commonName: String, notBefore: Date, notAfter: Date, serial: BigInteger): X509Certificate {
        val name = X500Name("CN=" + commonName.replace(Regex("[,=+<>#;\"\\\\]"), " "))
        val builder = JcaX509v3CertificateBuilder(name, serial, notBefore, notAfter, name, keys.public)
            .addExtension(Extension.basicConstraints, true, BasicConstraints(false))
            .addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature))
            .addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth))
        val signer = JcaContentSignerBuilder("SHA256withECDSA").build(keys.private)
        return JcaX509CertificateConverter().getCertificate(builder.build(signer))
    }
}

/**
 * Proves a server context can really complete a TLS handshake (in memory, two SSLEngines), so a
 * key the Keystore can't sign TLS with is caught at start, not when the PC connects.
 */
object TlsSelfTest {
    fun handshake(server: SSLContext): Boolean = try {
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val client = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), SecureRandom()) }
        val c = client.createSSLEngine("selftest", 8443).apply { useClientMode = true }
        val s = server.createSSLEngine().apply { useClientMode = false }
        run(c, s)
    } catch (_: Exception) {
        false
    }

    private fun run(c: SSLEngine, s: SSLEngine): Boolean {
        val size = maxOf(c.session.packetBufferSize, s.session.packetBufferSize) * 4
        val cToS = ByteBuffer.allocate(size)
        val sToC = ByteBuffer.allocate(size)
        val app = ByteBuffer.allocate(maxOf(c.session.applicationBufferSize, s.session.applicationBufferSize) * 2)
        c.beginHandshake()
        s.beginHandshake()
        repeat(400) {
            if (done(c) && done(s)) return true
            step(c, cToS, sToC, app)
            step(s, sToC, cToS, app)
        }
        return done(c) && done(s)
    }

    private fun done(e: SSLEngine) = e.handshakeStatus == SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING ||
        e.handshakeStatus == SSLEngineResult.HandshakeStatus.FINISHED

    private val empty: ByteBuffer = ByteBuffer.allocate(0)

    private fun step(e: SSLEngine, out: ByteBuffer, inbox: ByteBuffer, app: ByteBuffer) {
        when (e.handshakeStatus) {
            SSLEngineResult.HandshakeStatus.NEED_TASK -> while (true) {
                (e.delegatedTask ?: break).run()
            }
            SSLEngineResult.HandshakeStatus.NEED_WRAP -> {
                val r = e.wrap(empty, out)
                if (r.status == SSLEngineResult.Status.CLOSED) throw IllegalStateException("closed")
            }
            SSLEngineResult.HandshakeStatus.NEED_UNWRAP -> {
                inbox.flip()
                app.clear()
                val r = e.unwrap(inbox, app)
                inbox.compact()
                if (r.status == SSLEngineResult.Status.CLOSED) throw IllegalStateException("closed")
            }
            else -> Unit
        }
    }
}
