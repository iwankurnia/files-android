package com.iwankurnia.files.feature.network.source

import com.iwankurnia.files.core.ui.itemsLabel
import com.iwankurnia.files.feature.network.data.LocationKind
import com.iwankurnia.files.feature.network.data.NetPaths
import com.iwankurnia.files.feature.network.data.SavedLocation
import com.iwankurnia.files.feature.network.source.webdav.CertPins
import com.iwankurnia.files.feature.network.source.webdav.CertProbe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** What the Test button found. */
sealed interface TestOutcome {
    /**
     * Connected. [hostKey] is the SFTP server's key ("SHA256:…"); [startPath] fills an empty SFTP
     * "Start in folder" with the home folder.
     */
    data class Ok(
        val message: String,
        val hostKey: String? = null,
        val startPath: String? = null,
    ) : TestOutcome

    /** HTTPS with a certificate the phone doesn't trust: offer to pin [sha256] (hex). */
    data class UntrustedCertificate(val sha256: String, val subject: String) : TestOutcome

    /**
     * SFTP: the server showed [presented] instead of the [saved] key. The test stopped right after the
     * key exchange, so no password or key went to it; trusting [presented] is the person's call.
     */
    data class HostKeyChanged(val saved: String, val presented: String) : TestOutcome

    data class Failed(val message: String) : TestOutcome
}

/** Tries a location before it is saved: connects, signs in and lists where browsing starts. */
class LocationTester(private val sources: NetworkSources) {
    suspend fun test(loc: SavedLocation): TestOutcome = withContext(Dispatchers.IO) {
        when (loc.kind) {
            LocationKind.SFTP -> testSftp(loc)
            LocationKind.WEBDAV -> testWebDav(loc)
            LocationKind.SMB -> testSimple(loc, "in ${loc.share}${loc.rootPath.takeIf { it != "/" } ?: ""}")
        }
    }

    private suspend fun testSimple(loc: SavedLocation, where: String, prefix: String = "Connected."): TestOutcome {
        var source: NetSource? = null
        return try {
            val s = sources.detached(loc).also { source = it }
            val n = s.list(loc.rootPath).size
            TestOutcome.Ok("$prefix ${itemsLabel(n).replaceFirstChar { it.uppercase() }} $where.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TestOutcome.Failed(NetErrors.describe(e, loc))
        } finally {
            source?.let { runCatching { it.close() } }
        }
    }

    private suspend fun testSftp(loc: SavedLocation): TestOutcome {
        // With a key saved for this server, it must show that key before anything is sent to it: a
        // different one stops the test after the key exchange. With none saved, the key it shows now
        // is pinned on Save.
        var source: SftpSource? = null
        return try {
            val s = (sources.detached(loc) as SftpSource).also { source = it }
            var start = loc.path.trim()
            // Empty = home; "~/x" and "x" are inside home. Saved as the absolute path.
            val resolved = if (!start.startsWith("/")) {
                start = startIn(s.homeFolder(), start)
                start
            } else {
                null
            }
            val n = s.list(start).size
            TestOutcome.Ok(
                "Connected. ${itemsLabel(n).replaceFirstChar { it.uppercase() }} in $start.",
                hostKey = s.presentedHostKey,
                startPath = resolved,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: HostKeyChangedException) {
            TestOutcome.HostKeyChanged(loc.hostKeyFingerprint, e.presented)
        } catch (e: Exception) {
            TestOutcome.Failed(NetErrors.describe(e, loc))
        } finally {
            source?.let { runCatching { it.close() } }
        }
    }

    private suspend fun testWebDav(loc: SavedLocation): TestOutcome {
        val where = "in ${loc.path.trim().ifEmpty { "/" }}"
        val prefix = if (loc.https) "Connected over HTTPS." else "Connected."
        var source: NetSource? = null
        return try {
            // Inside the try: an address the URL builder refuses fails the test instead of the app.
            val s = sources.detached(loc).also { source = it }
            val n = s.list("/").size
            val checked = if (loc.https) (if (loc.pinnedCertSha256.isBlank()) " Certificate checked." else " Certificate matches the one you trusted.") else ""
            TestOutcome.Ok("$prefix ${itemsLabel(n).replaceFirstChar { it.uppercase() }} $where.$checked")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val untrusted = loc.https && loc.pinnedCertSha256.isBlank() &&
                generateSequence<Throwable>(e) { it.cause }.take(8).any { it is SSLHandshakeException || it is SSLPeerUnverifiedException }
            if (untrusted) {
                val cert = runCatching { CertProbe.leafCertificate(loc.host, loc.port) }.getOrNull()
                if (cert != null) {
                    return TestOutcome.UntrustedCertificate(CertPins.sha256Hex(cert.encoded), cert.subjectX500Principal.name)
                }
            }
            TestOutcome.Failed(NetErrors.describe(e, loc))
        } finally {
            source?.let { runCatching { it.close() } }
        }
    }

    companion object {
        /**
         * The absolute SFTP folder for a typed start folder that isn't a full path: empty or "~" is
         * [home]; "~/x" and "x" are inside it.
         */
        fun startIn(home: String, typed: String): String {
            val h = home.trimEnd('/')
            val t = typed.trim()
            return NetPaths.normalise(
                when {
                    t.isEmpty() || t == "~" -> h.ifEmpty { "/" }
                    t.startsWith("~/") -> h + "/" + t.removePrefix("~/")
                    else -> "$h/$t"
                },
            )
        }
    }
}
