package com.iwankurnia.files.feature.network.source.webdav

import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

/** HTTP Digest (RFC 2617 / 7616) as plain functions, so the tests can check them against the RFC's example. */
object DigestAuth {
    fun hash(algorithm: String, s: String): String {
        val md = MessageDigest.getInstance(if (algorithm.startsWith("SHA-256", true)) "SHA-256" else "MD5")
        return md.digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    /**
     * The Authorization header for one request. [params] are the challenge's auth-params (realm,
     * nonce, qop, opaque, algorithm), lower-case keys.
     */
    fun header(
        params: Map<String, String>,
        user: String,
        password: String,
        method: String,
        uri: String,
        nc: Int,
        cnonce: String,
    ): String {
        val realm = params["realm"] ?: ""
        val nonce = params["nonce"] ?: ""
        val algorithm = params["algorithm"] ?: "MD5"
        val qop = params["qop"]?.split(',')?.map { it.trim() }?.let { options -> if ("auth" in options) "auth" else null }
        var ha1 = hash(algorithm, "$user:$realm:$password")
        if (algorithm.endsWith("-sess", true)) ha1 = hash(algorithm, "$ha1:$nonce:$cnonce")
        val ha2 = hash(algorithm, "$method:$uri")
        val ncHex = "%08x".format(nc)
        val response = if (qop != null) hash(algorithm, "$ha1:$nonce:$ncHex:$cnonce:$qop:$ha2") else hash(algorithm, "$ha1:$nonce:$ha2")
        return buildString {
            append("Digest username=\"").append(quote(user)).append('"')
            append(", realm=\"").append(quote(realm)).append('"')
            append(", nonce=\"").append(quote(nonce)).append('"')
            append(", uri=\"").append(quote(uri)).append('"')
            append(", algorithm=").append(algorithm)
            append(", response=\"").append(response).append('"')
            if (qop != null) append(", qop=").append(qop).append(", nc=").append(ncHex).append(", cnonce=\"").append(cnonce).append('"')
            params["opaque"]?.let { append(", opaque=\"").append(quote(it)).append('"') }
        }
    }

    private fun quote(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
}

/**
 * Basic and Digest sign-in for one WebDAV location. The first 401 picks the scheme; after that
 * every request carries the header up front, so streamed uploads never need a second try.
 *
 * Credentials go only to [origin]'s scheme, host and port: a redirect to another server, or from
 * HTTPS to plain HTTP, gets no answer to its 401.
 */
class DavAuth(private val user: String, private val password: String, private val origin: HttpUrl) {
    private sealed interface Scheme {
        data object Basic : Scheme
        data class Digest(val params: Map<String, String>) : Scheme
    }

    @Volatile private var scheme: Scheme? = null
    private val nc = AtomicInteger(0)
    private val random = SecureRandom()

    private val hasCredentials get() = user.isNotEmpty() || password.isNotEmpty()

    /** True when [url] is on the location's own scheme, host and port. */
    fun sameOrigin(url: HttpUrl): Boolean =
        url.scheme == origin.scheme && url.host.equals(origin.host, ignoreCase = true) && url.port == origin.port

    val interceptor = Interceptor { chain ->
        var req = chain.request()
        if (req.header("Authorization") == null && sameOrigin(req.url)) {
            header(req)?.let { req = req.newBuilder().header("Authorization", it).build() }
        }
        chain.proceed(req)
    }

    val authenticator = object : Authenticator {
        override fun authenticate(route: Route?, response: Response): Request? {
            if (!hasCredentials || !sameOrigin(response.request.url)) return null
            val challenges = response.challenges()
            val digest = challenges.firstOrNull { it.scheme.equals("Digest", true) }
            val basic = challenges.firstOrNull { it.scheme.equals("Basic", true) }
            val stale = digest?.authParams?.get("stale")?.equals("true", true) == true
            // A second 401 in a row with fresh credentials means they were refused.
            if (response.priorResponse?.code == 401 && !stale) return null
            scheme = when {
                digest != null -> Scheme.Digest(digest.authParams.filterKeys { it != null }.mapKeys { it.key!!.lowercase() })
                basic != null -> Scheme.Basic
                else -> return null
            }
            nc.set(0)
            val h = header(response.request) ?: return null
            return response.request.newBuilder().header("Authorization", h).build()
        }
    }

    private fun header(req: Request): String? = when (val s = scheme) {
        null -> null
        Scheme.Basic -> Credentials.basic(user, password, Charsets.UTF_8)
        is Scheme.Digest -> {
            val uri = req.url.encodedPath + (req.url.encodedQuery?.let { "?$it" } ?: "")
            val cnonce = ByteArray(8).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
            DigestAuth.header(s.params, user, password, req.method, uri, nc.incrementAndGet(), cnonce)
        }
    }
}
