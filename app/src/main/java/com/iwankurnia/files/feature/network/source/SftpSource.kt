package com.iwankurnia.files.feature.network.source

import com.iwankurnia.files.core.data.RandomReader
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.NetLoc
import com.iwankurnia.files.feature.network.data.NetPaths
import com.iwankurnia.files.feature.network.data.SavedLocation
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.ConnectionException
import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.RemoteFile
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.sftp.SFTPException
import net.schmizz.sshj.transport.TransportException
import net.schmizz.sshj.userauth.UserAuthException
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import net.schmizz.sshj.userauth.method.AuthKeyboardInteractive
import net.schmizz.sshj.userauth.method.AuthPassword
import net.schmizz.sshj.userauth.method.PasswordResponseProvider
import net.schmizz.sshj.userauth.password.PasswordFinder
import net.schmizz.sshj.userauth.password.Resource
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet

/**
 * Any computer with SSH (sshj). FileSource paths are absolute paths on the server. The host key is
 * trusted on first use and pinned; a different key later is refused ([HostKeyChangedException]).
 *
 * [onHostKeyLearnt] stores the key seen on the first connection when nothing was pinned yet;
 * [currentPin] reads the pin as saved now, so a reconnect after that checks against it.
 */
class SftpSource(
    location: SavedLocation,
    private val currentPin: () -> String = { location.hostKeyFingerprint },
    private val onHostKeyLearnt: (String) -> Unit = {},
) : PooledSource<SftpSource.Conn>(location) {
    class Conn(val ssh: SSHClient, val sftp: SFTPClient, val hostKey: String?)

    /** The key the last connection saw ("SHA256:…"). */
    @Volatile var presentedHostKey: String? = null
        private set

    override fun connect(): Conn {
        Crypto.ensure()
        val pin = currentPin().ifBlank { null }
        val verifier = TofuVerifier(pin)
        val ssh = SSHClient(DefaultConfig())
        ssh.connectTimeout = 8_000
        ssh.addHostKeyVerifier(verifier)
        try {
            try {
                ssh.connect(location.host, location.port)
            } catch (e: Exception) {
                verifier.presented?.let { presentedHostKey = it }
                if (verifier.mismatch) throw HostKeyChangedException(verifier.presented ?: "")
                throw e
            }
            presentedHostKey = verifier.presented
            authenticate(ssh)
            val sftp = ssh.newSFTPClient()
            if (pin == null) verifier.presented?.let { runCatching { onHostKeyLearnt(it) } }
            return Conn(ssh, sftp, verifier.presented)
        } catch (e: Throwable) {
            runCatching { ssh.disconnect() }
            throw e
        }
    }

    private fun authenticate(ssh: SSHClient) {
        val user = location.user.trim()
        if (user.isEmpty()) throw NetException("Type a user name. SFTP always needs one.")
        val password = passwordFinder(location.password)
        if (location.privateKey.isNotBlank()) {
            val keys: KeyProvider = try {
                ssh.loadKeys(location.privateKey, null as String?, location.passphrase.takeIf { it.isNotEmpty() }?.let { passwordFinder(it) })
            } catch (e: Exception) {
                throw NetException("Couldn't read the key file. Pick an SSH private key (OpenSSH, PEM or PuTTY).", e)
            }
            try {
                ssh.authPublickey(user, keys)
                return
            } catch (e: UserAuthException) {
                if (location.password.isEmpty()) throw e
            }
        }
        // "password" first; macOS and some Linux set-ups only take it as keyboard-interactive.
        ssh.auth(user, AuthPassword(password), AuthKeyboardInteractive(PasswordResponseProvider(password)))
    }

    override fun isAlive(c: Conn): Boolean = c.ssh.isConnected && c.ssh.isAuthenticated

    override fun disconnect(c: Conn) {
        runCatching { c.sftp.close() }
        runCatching { c.ssh.disconnect() }
    }

    override fun isConnectionFailure(e: Throwable): Boolean =
        e !is SFTPException && e !is NetException && e !is UserAuthException &&
            (e is TransportException || e is ConnectionException || e is java.io.IOException)

    private fun entry(path: String, name: String, a: FileAttributes): FileEntry {
        val isDir = a.type == FileMode.Type.DIRECTORY
        return FileEntry(NetLoc(location.id, path), name, isDir, if (isDir) 0 else a.size, a.mtime * 1000)
    }

    override suspend fun list(path: String): List<FileEntry> = call { c ->
        val dir = NetPaths.normalise(path)
        c.sftp.ls(dir).filter { it.name != "." && it.name != ".." }.map { info ->
            val child = NetPaths.child(dir, info.name)
            var attrs = info.attributes
            if (attrs.type == FileMode.Type.SYMLINK) {
                // Follow links so linked folders open like folders.
                runCatching { c.sftp.stat(child) }.getOrNull()?.let { attrs = it }
            }
            entry(child, info.name, attrs)
        }
    }

    override suspend fun stat(path: String): FileEntry? = call { c ->
        val p = NetPaths.normalise(path)
        c.sftp.statExistence(p)?.let { entry(p, NetPaths.name(p).ifEmpty { "/" }, it) }
    }

    override suspend fun openRead(path: String): InputStream = call { c ->
        val rf = c.sftp.open(NetPaths.normalise(path), EnumSet.of(OpenMode.READ))
        guard(rf.ReadAheadRemoteFileInputStream(16)) { rf.close() }
    }

    override suspend fun openRandom(path: String): RandomReader = call { c ->
        val rf: RemoteFile = c.sftp.open(NetPaths.normalise(path), EnumSet.of(OpenMode.READ))
        val length = try {
            rf.length()
        } catch (e: Throwable) {
            runCatching { rf.close() }
            throw e
        }
        guard(length, { pos, buf, off, len -> rf.read(pos, buf, off, minOf(len, MAX_REQUEST)) }) { rf.close() }
    }

    override suspend fun openWrite(path: String, append: Boolean): OutputStream = call { c ->
        val modes = if (append) EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.APPEND) else EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC)
        val rf = c.sftp.open(NetPaths.normalise(path), modes)
        val start = if (append) runCatching { rf.length() }.getOrDefault(0L) else 0L
        guard(ChunkedOutput(rf.RemoteFileOutputStream(start, 16), MAX_REQUEST)) { rf.close() }
    }

    override suspend fun mkdirs(path: String) = call { c -> c.sftp.mkdirs(NetPaths.normalise(path)) }

    override suspend fun delete(path: String) = call { c ->
        val p = NetPaths.normalise(path)
        if (p == "/") throw NetException("The top folder of a server can't be deleted.")
        if (c.sftp.statExistence(p) == null) return@call
        removeTree(c.sftp, p)
    }

    private fun removeTree(sftp: SFTPClient, path: String) {
        // lstat: a link to a folder goes as a link, never what it points at.
        if (sftp.lstat(path).type == FileMode.Type.DIRECTORY) {
            sftp.ls(path).filter { it.name != "." && it.name != ".." }.forEach { removeTree(sftp, NetPaths.child(path, it.name)) }
            sftp.rmdir(path)
        } else {
            sftp.rm(path)
        }
    }

    override suspend fun rename(path: String, newName: String): String = call { c ->
        if (newName.isBlank() || '/' in newName) throw NetException("A name can't be empty or contain /.")
        val target = NetPaths.child(NetPaths.parent(path), newName)
        if (c.sftp.statExistence(target) != null) throw NetException("$newName already exists here.")
        c.sftp.rename(NetPaths.normalise(path), target)
        target
    }

    override suspend fun moveWithin(from: String, to: String): Boolean = call { c ->
        val target = NetPaths.normalise(to)
        if (c.sftp.statExistence(target) != null) return@call false
        try {
            c.sftp.rename(NetPaths.normalise(from), target)
            true
        } catch (e: SFTPException) {
            false
        }
    }

    /** The folder the server starts in ("~"), for an empty "Start in folder". */
    suspend fun homeFolder(): String = call { c -> c.sftp.canonicalize(".") }

    /**
     * sshj sends each write as one SFTP message, and servers refuse big ones (OpenSSH's limit is
     * 256 KB, Files copies with 256 KB buffers), so writes go out in 32 KB pieces, 16 in flight.
     */
    private class ChunkedOutput(out: OutputStream, private val max: Int) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var left = len
            while (left > 0) {
                val n = minOf(left, max)
                out.write(b, o, n)
                o += n
                left -= n
            }
        }

        override fun close() = out.close()
    }

    private companion object {
        const val MAX_REQUEST = 32 * 1024
    }

    private fun passwordFinder(secret: String) = object : PasswordFinder {
        override fun reqPassword(resource: Resource<*>?): CharArray = secret.toCharArray()
        override fun shouldRetry(resource: Resource<*>?): Boolean = false
    }
}
