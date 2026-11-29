package com.iwankurnia.files.feature.network.source

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.auth.NtlmAuthenticator
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.iwankurnia.files.core.data.RandomReader
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.NetLoc
import com.iwankurnia.files.feature.network.data.NetPaths
import com.iwankurnia.files.feature.network.data.SavedLocation
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.EnumSet
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** Windows shares, NAS boxes and Macs over SMB 2/3 (smbj). FileSource paths are inside the saved share. */
class SmbSource(location: SavedLocation) : PooledSource<SmbSource.Conn>(location) {
    class Conn(val client: SMBClient, val connection: Connection, val session: Session, val share: DiskShare)

    override fun connect(): Conn {
        // One client per location: SMBClient shares connections per server, and closing ours must not
        // break another saved share on the same NAS.
        val client = SMBClient(config())
        try {
            val connection = client.connect(location.host, location.port)
            val session = connection.authenticate(SmbAuth.context(location.user, location.password))
            val share = session.connectShare(location.share) as? DiskShare
                ?: throw NetException("\"${location.share}\" on ${location.host} isn't a folder share.")
            return Conn(client, connection, session, share)
        } catch (e: Throwable) {
            runCatching { client.close() }
            throw e
        }
    }

    override fun isAlive(c: Conn): Boolean = c.connection.isConnected && c.share.isConnected

    override fun disconnect(c: Conn) {
        runCatching { c.share.close() }
        runCatching { c.session.close() }
        runCatching { c.connection.close() }
        runCatching { c.client.close() }
    }

    override fun isConnectionFailure(e: Throwable): Boolean = e !is SMBApiException && e !is NetException

    private fun entry(path: String, name: String, isDir: Boolean, size: Long, modified: Long) =
        FileEntry(NetLoc(location.id, path), name, isDir, if (isDir) 0 else size, modified)

    override suspend fun list(path: String): List<FileEntry> = call { c ->
        c.share.list(NetPaths.toSmb(path))
            .filter { it.fileName != "." && it.fileName != ".." }
            // Windows' own hidden system folders ($RECYCLE.BIN, System Volume Information).
            .filter { (it.fileAttributes and HIDDEN_SYSTEM) != HIDDEN_SYSTEM }
            .map { info ->
                val isDir = (info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
                entry(NetPaths.child(path, info.fileName), info.fileName, isDir, info.endOfFile, info.lastWriteTime.toEpochMillis())
            }
    }

    override suspend fun stat(path: String): FileEntry? = call { c -> statOn(c, path) }

    private fun statOn(c: Conn, path: String): FileEntry? {
        val p = NetPaths.toSmb(path)
        if (p.isEmpty()) return entry("/", location.share, true, 0, 0)
        return try {
            val info = c.share.getFileInformation(p)
            entry(NetPaths.normalise(path), NetPaths.name(path), info.standardInformation.isDirectory, info.standardInformation.endOfFile, info.basicInformation.lastWriteTime.toEpochMillis())
        } catch (e: SMBApiException) {
            if (e.status in NetErrors.SMB_NOT_FOUND || e.status == NtStatus.STATUS_NOT_A_DIRECTORY) null else throw e
        }
    }

    private fun openForRead(c: Conn, path: String) = c.share.openFile(
        NetPaths.toSmb(path),
        EnumSet.of(AccessMask.GENERIC_READ),
        null,
        SMB2ShareAccess.ALL,
        SMB2CreateDisposition.FILE_OPEN,
        EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE),
    )

    override suspend fun openRead(path: String): InputStream = call { c ->
        val f = openForRead(c, path)
        guard(f.inputStream) { f.close() }
    }

    override suspend fun openRandom(path: String): RandomReader = call { c ->
        val f = openForRead(c, path)
        val length = try {
            f.fileInformation.standardInformation.endOfFile
        } catch (e: Throwable) {
            runCatching { f.close() }
            throw e
        }
        guard(length, { pos, buf, off, len -> f.read(buf, pos, off, len) }) { f.close() }
    }

    override suspend fun openWrite(path: String, append: Boolean): OutputStream = call { c ->
        val f = c.share.openFile(
            NetPaths.toSmb(path),
            EnumSet.of(AccessMask.GENERIC_WRITE, AccessMask.FILE_READ_ATTRIBUTES),
            EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
            EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ),
            if (append) SMB2CreateDisposition.FILE_OPEN_IF else SMB2CreateDisposition.FILE_OVERWRITE_IF,
            EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE),
        )
        guard(f.getOutputStream(append)) { f.close() }
    }

    override suspend fun mkdirs(path: String) = call { c ->
        var cur = ""
        for (seg in NetPaths.smbSegments(path)) {
            cur = if (cur.isEmpty()) seg else "$cur\\$seg"
            if (!c.share.folderExists(cur)) {
                try {
                    c.share.mkdir(cur)
                } catch (e: SMBApiException) {
                    if (e.status != NtStatus.STATUS_OBJECT_NAME_COLLISION) throw e
                }
            }
        }
    }

    override suspend fun delete(path: String) = call { c ->
        val p = NetPaths.toSmb(path)
        if (p.isEmpty()) throw NetException("The top of a share can't be deleted.")
        val attributes = ownAttributes(c, p) ?: return@call
        deleteTree(c, p, attributes)
    }

    /** The item's own attributes, without following a junction or link; null when it isn't there. */
    private fun ownAttributes(c: Conn, p: String): Long? = try {
        c.share.open(
            p,
            EnumSet.of(AccessMask.FILE_READ_ATTRIBUTES),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            EnumSet.of(SMB2CreateOptions.FILE_OPEN_REPARSE_POINT),
        ).use { it.fileInformation.basicInformation.fileAttributes }
    } catch (e: SMBApiException) {
        if (e.status in NetErrors.SMB_NOT_FOUND || e.status == NtStatus.STATUS_NOT_A_DIRECTORY) null else throw e
    }

    /**
     * Deletes a folder's contents, then the folder. A junction or link (a reparse point) is removed
     * itself and never entered: smbj's own recursive rmdir would empty the folder it points at.
     */
    private fun deleteTree(c: Conn, p: String, attributes: Long) {
        val isDir = (attributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
        val isLink = (attributes and FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT.value) != 0L
        if (isDir && !isLink) {
            for (child in c.share.list(p)) {
                if (child.fileName == "." || child.fileName == "..") continue
                deleteTree(c, "$p\\${child.fileName}", child.fileAttributes)
            }
        }
        c.share.open(
            p,
            EnumSet.of(AccessMask.DELETE),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            EnumSet.of(
                SMB2CreateOptions.FILE_OPEN_REPARSE_POINT,
                if (isDir) SMB2CreateOptions.FILE_DIRECTORY_FILE else SMB2CreateOptions.FILE_NON_DIRECTORY_FILE,
            ),
        ).use { it.deleteOnClose() }
    }

    override suspend fun rename(path: String, newName: String): String = call { c ->
        if (newName.isBlank() || '/' in newName || '\\' in newName) throw NetException("A name can't be empty or contain / or \\.")
        val target = NetPaths.child(NetPaths.parent(path), newName)
        if (statOn(c, target) != null) throw NetException("$newName already exists here.")
        renameOn(c, path, target)
        target
    }

    override suspend fun moveWithin(from: String, to: String): Boolean = call { c ->
        if (statOn(c, to) != null) return@call false
        try {
            renameOn(c, from, to)
            true
        } catch (e: SMBApiException) {
            false
        }
    }

    private fun renameOn(c: Conn, from: String, to: String) {
        c.share.open(
            NetPaths.toSmb(from),
            EnumSet.of(AccessMask.DELETE, AccessMask.FILE_READ_ATTRIBUTES),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null,
        ).use { it.rename(NetPaths.toSmb(to), false) }
    }

    companion object {
        private val HIDDEN_SYSTEM = FileAttributes.FILE_ATTRIBUTE_HIDDEN.value or FileAttributes.FILE_ATTRIBUTE_SYSTEM.value

        /** smbj connects through this factory, which is the only way to give the connect a time limit. */
        private object TimedSocketFactory : SocketFactory() {
            private const val CONNECT_MS = 8_000

            override fun createSocket(): Socket = Socket()
            override fun createSocket(host: String, port: Int): Socket = Socket().apply { connect(InetSocketAddress(host, port), CONNECT_MS) }
            override fun createSocket(host: String, port: Int, localHost: InetAddress?, localPort: Int): Socket = Socket().apply {
                bind(InetSocketAddress(localHost, localPort))
                connect(InetSocketAddress(host, port), CONNECT_MS)
            }
            override fun createSocket(host: InetAddress, port: Int): Socket = Socket().apply { connect(InetSocketAddress(host, port), CONNECT_MS) }
            override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress?, localPort: Int): Socket = Socket().apply {
                bind(InetSocketAddress(localAddress, localPort))
                connect(InetSocketAddress(address, port), CONNECT_MS)
            }
        }

        fun config(): SmbConfig = SmbConfig.builder()
            .withTimeout(30, TimeUnit.SECONDS)
            .withSocketFactory(TimedSocketFactory)
            // NTLM only: home servers don't use Kerberos, and Android has no GSS-API for SPNEGO.
            .withAuthenticators(NtlmAuthenticator.Factory())
            .build()
    }
}

/** Who signs in to SMB: blank = guest, "DOMAIN\user" or "user@domain" splits off the domain. */
object SmbAuth {
    data class Parts(val user: String, val domain: String?)

    fun split(user: String): Parts {
        val u = user.trim()
        return when {
            '\\' in u -> Parts(u.substringAfter('\\'), u.substringBefore('\\').ifBlank { null })
            else -> Parts(u, null)
        }
    }

    fun context(user: String, password: String): AuthenticationContext {
        if (user.isBlank()) return AuthenticationContext.guest()
        val p = split(user)
        return AuthenticationContext(p.user, password.toCharArray(), p.domain)
    }
}
