package com.iwankurnia.files.feature.network.source

import com.iwankurnia.files.core.ui.itemsLabel
import com.iwankurnia.files.feature.network.data.LocationKind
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
     * Connected. [hostKey] is the SFTP server's key ("SHA256:…"), [keyChanged] when it differs from
     * the one saved before; [startPath] fills an empty SFTP "Start in folder" with the home folder.
     */
    data class Ok(
        val message: String,
        val hostKey: String? = null,
        val keyChanged: Boolean = false,
        val startPath: String? = null,
    ) : TestOutcome

    /** HTTPS with a certificate the phone doesn't trust: offer to pin [sha256] (hex). */
    data class UntrustedCertificate(val sha256: String, val subject: String) : TestOutcome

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
        val source = sources.detached(loc)
        return try {
            val n = source.list(loc.rootPath).size
            TestOutcome.Ok("$prefix ${itemsLabel(n).replaceFirstChar { it.uppercase() }} $where.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TestOutcome.Failed(NetErrors.describe(e, loc))
        } finally {
            runCatching { source.close() }
        }
    }

    private suspend fun testSftp(loc: SavedLocation): TestOutcome {
        // Always shows the key the server presents now; Save pins it.
        val probe = loc.copy(hostKeyFingerprint = "")
        val source = sources.detached(probe) as SftpSource
        return try {
            var start = loc.path.trim()
            // Empty = home; "~/x" and "x" are inside home. Saved as the absolute path.
            val resolved = if (!start.startsWith("/")) {
                val home = source.homeFolder().trimEnd('/')
                start = when {
                    start.isEmpty() -> home.ifEmpty { "/" }
                    start.startsWith("~") -> home + "/" + start.removePrefix("~").trimStart('/')
                    else -> "$home/$start"
                }.let { com.iwankurnia.files.feature.network.data.NetPaths.normalise(it) }
                start
            } else null
            val n = source.list(start).size
            val key = source.presentedHostKey
            val changed = key != null && loc.hostKeyFingerprint.isNotBlank() && !HostKeyDecision.same(loc.hostKeyFingerprint, key)
            TestOutcome.Ok(
                "Connected. ${itemsLabel(n).replaceFirstChar { it.uppercase() }} in $start.",
                hostKey = key,
                keyChanged = changed,
                startPath = resolved,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TestOutcome.Failed(NetErrors.describe(e, loc))
        } finally {
            runCatching { source.close() }
        }
    }

    private suspend fun testWebDav(loc: SavedLocation): TestOutcome {
        val where = "in ${loc.path.trim().ifEmpty { "/" }}"
        val prefix = if (loc.https) "Connected over HTTPS." else "Connected."
        val source = sources.detached(loc)
        return try {
            val n = source.list("/").size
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
            runCatching { source.close() }
        }
    }
}
