package com.iwankurnia.files.feature.network.data

/** The three kinds of server Files talks to. Only Iwan's own machines: no cloud, no accounts. */
enum class LocationKind(val label: String, private val port: Int) {
    SMB("SMB", 445),
    SFTP("SFTP", 22),
    WEBDAV("WebDAV", 443);

    /** The usual port; WebDAV over plain HTTP uses 80. */
    fun defaultPort(https: Boolean = true): Int = if (this == WEBDAV && !https) 80 else port

    companion object {
        /** "SMB", "sftp", "WebDAV", "WEBDAVS" (WebDAV over HTTPS, from discovery). */
        fun parse(s: String?): LocationKind? {
            val t = s?.trim()?.uppercase() ?: return null
            return when (t) {
                "SMB", "CIFS" -> SMB
                "SFTP", "SSH" -> SFTP
                "WEBDAV", "WEBDAVS", "DAV" -> WEBDAV
                else -> null
            }
        }
    }
}

/**
 * One saved network location. Secrets ([password], [privateKey], [passphrase]) live here in plain
 * text only in memory; on disk they are sealed with a key from the Android Keystore
 * (see [LocationCodec]).
 */
data class SavedLocation(
    val id: String,
    val kind: LocationKind,
    /** "Home NAS". */
    val name: String,
    val host: String,
    val port: Int,
    /** SMB: the share name ("media"). */
    val share: String = "",
    /**
     * Where browsing starts. SMB: a folder inside the share ("/Movies", blank = the share's top);
     * SFTP: an absolute folder on the server ("/home/pi"); WebDAV: the server's WebDAV path
     * ("/remote.php/dav/files/iwan"), which becomes "/" for browsing.
     */
    val path: String = "",
    val user: String = "",
    val password: String = "",
    /** SFTP: the private key file's text (OpenSSH, PEM or PuTTY), blank for password sign-in. */
    val privateKey: String = "",
    /** SFTP: the key file's name, shown in the form ("id_ed25519"). */
    val keyName: String = "",
    val passphrase: String = "",
    /** WebDAV: HTTPS (default) or plain HTTP. */
    val https: Boolean = true,
    /** WebDAV: SHA-256 (hex) of a certificate trusted for this location only, blank = system trust. */
    val pinnedCertSha256: String = "",
    /** SFTP: "SHA256:…" of the server's host key, pinned on first use. */
    val hostKeyFingerprint: String = "",
) {
    /** Where NetLoc browsing starts for this location. */
    val rootPath: String
        get() = when (kind) {
            LocationKind.WEBDAV -> "/"
            else -> NetPaths.normalise(path)
        }

    private val hostPort: String
        get() {
            val h = if (':' in host && !host.startsWith("[")) "[$host]" else host
            return if (port == kind.defaultPort(https)) h else "$h:$port"
        }

    /** For other features (Home, Move to): "SMB · 192.168.1.10". */
    val detail: String get() = "${kind.label} · $hostPort"

    /** For the Network list: "SMB · 192.168.1.10 · media", "SFTP · pi.local · /home/pi". */
    val address: String
        get() {
            val where = when (kind) {
                LocationKind.SMB -> share + NetPaths.normalise(path).let { if (it == "/") "" else it }
                LocationKind.SFTP, LocationKind.WEBDAV -> path.trim()
            }
            val scheme = if (kind == LocationKind.WEBDAV) (if (https) "https://" else "http://") else ""
            return listOf(kind.label, scheme + hostPort, where).filter { it.isNotBlank() }.joinToString(" · ")
        }

    /** The fields that need a new connection when they change (not the name or a learned host key). */
    fun connectionKey(): SavedLocation = copy(name = "", hostKeyFingerprint = "", keyName = "")

    // Never print secrets into logs or crash reports.
    override fun toString(): String = "SavedLocation(id=$id, kind=$kind, name=$name, host=$host, port=$port, share=$share, path=$path, user=$user)"
}
