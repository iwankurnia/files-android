package com.iwankurnia.files.feature.network.source

import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMBApiException
import com.iwankurnia.files.feature.network.data.LocationKind
import com.iwankurnia.files.feature.network.data.SavedLocation
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPException
import net.schmizz.sshj.userauth.UserAuthException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** An error already worded for people. Everything a network source throws ends up as one of these. */
open class NetException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The item isn't there (lets stat() return null and lets callers tell "gone" from "broken"). */
class NetNotFoundException(message: String) : FileNotFoundException(message)

/** A WebDAV reply with an error status. */
class HttpStatusException(val code: Int, val method: String) : IOException("HTTP $code for $method")

/** The SFTP server showed a different host key from the pinned one. */
class HostKeyChangedException(val presented: String) : NetException(
    "The server's identity changed since you saved it. If you didn't reinstall or replace it, someone may be " +
        "pretending to be it. To accept the new identity, edit this location and test it again.",
)

/** A pinned WebDAV certificate no longer matches. */
class PinMismatchException(val presented: String) : CertificateException("The certificate doesn't match the pinned one.")

/** Plain-language wording for every network failure. */
object NetErrors {
    const val LOCAL_NETWORK_BLOCKED =
        "Files isn't allowed to use the local network. Allow \"Nearby devices\" for Files in Settings, then try again."

    fun map(e: Throwable, loc: SavedLocation): IOException = when (e) {
        is NetException -> e
        is NetNotFoundException -> e
        else -> {
            val message = describe(e, loc)
            if (isNotFound(e)) NetNotFoundException(message) else NetException(message, e)
        }
    }

    fun describe(e: Throwable, loc: SavedLocation): String {
        val chain = generateSequence(e) { it.cause.takeIf { c -> c !== it } }.take(8).toList()
        chain.firstOrNull { it is NetException }?.let { return it.message ?: "" }
        chain.firstOrNull { it is PinMismatchException }?.let {
            return "${loc.name}'s certificate changed since you trusted it. Edit the location and test it again " +
                "before you trust the new one."
        }
        if (chain.any { it is UnknownHostException }) {
            return "Can't find ${loc.host}. Check the address, and that you're on the same Wi-Fi."
        }
        if (chain.any { it.isLocalNetworkDenied() }) return LOCAL_NETWORK_BLOCKED
        chain.firstOrNull { it is ConnectException }?.let {
            return if (it.message?.contains("refused", ignoreCase = true) == true) {
                "${loc.name} answered, but nothing is listening on port ${loc.port}. Check the port, and that " +
                    "${kindService(loc.kind)} is switched on."
            } else {
                "Can't reach ${loc.name}. Check that you're on the same Wi-Fi."
            }
        }
        if (chain.any { it is NoRouteToHostException || it is SocketTimeoutException || it is PortUnreachableException }) {
            return "Can't reach ${loc.name}. Check that you're on the same Wi-Fi."
        }
        chain.firstOrNull { it is SMBApiException }?.let { return smb((it as SMBApiException).status, loc) }
        if (chain.any { it is UserAuthException }) {
            if (loc.privateKey.isNotBlank() && chain.any { it.message.orEmpty().contains("decrypt", true) || it.message.orEmpty().contains("passphrase", true) }) {
                return "Couldn't open the key file. Check its passphrase."
            }
            return if (loc.privateKey.isNotBlank()) "The server didn't accept this key, or the user name." else "The user name or password was refused."
        }
        chain.firstOrNull { it is SFTPException }?.let {
            return when ((it as SFTPException).statusCode) {
                Response.StatusCode.NO_SUCH_FILE, Response.StatusCode.NO_SUCH_PATH -> "That file or folder isn't on ${loc.name} any more."
                Response.StatusCode.PERMISSION_DENIED -> "${loc.name} said no: you don't have permission for that."
                Response.StatusCode.FILE_ALREADY_EXISTS -> "Something with that name is already there."
                Response.StatusCode.NO_SPACE_ON_FILESYSTEM, Response.StatusCode.QUOTA_EXCEEDED -> "${loc.name} is full."
                Response.StatusCode.DIR_NOT_EMPTY -> "That folder isn't empty."
                else -> "${loc.name} couldn't do that: ${it.message ?: "unknown problem"}."
            }
        }
        chain.firstOrNull { it is HttpStatusException }?.let { return http((it as HttpStatusException).code, loc) }
        if (chain.any { it is SSLHandshakeException || it is SSLPeerUnverifiedException || it is CertificateException }) {
            return "${loc.name}'s certificate isn't trusted. Edit the location and test it to trust its certificate."
        }
        if (chain.any { it is SSLException }) {
            return "The secure connection to ${loc.name} broke off. Check that it uses HTTPS on port ${loc.port}."
        }
        if (chain.any { it is SocketException || it is java.io.EOFException }) {
            return "The connection to ${loc.name} dropped. Check that you're on the same Wi-Fi, then try again."
        }
        return "Something went wrong with ${loc.name}: ${plainReason(chain)}"
    }

    /**
     * The deepest readable message, without the "ClassName: " prefixes that wrapping exceptions add
     * (in the shrunk build those are meaningless names like "zq").
     */
    internal fun plainReason(chain: List<Throwable>): String {
        val prefix = Regex("^([\\w.$]+(Exception|Error)?: )+")
        val text = chain.asReversed().firstNotNullOfOrNull { t ->
            t.message?.replace(prefix, "")?.trim()?.takeIf { it.isNotBlank() && it.length < 160 }
        }
        return text?.trimEnd('.')?.let { "$it." } ?: "an unexpected problem. Try again."
    }

    fun smb(status: NtStatus?, loc: SavedLocation): String = when (status) {
        NtStatus.STATUS_LOGON_FAILURE, NtStatus.STATUS_PASSWORD_EXPIRED, NtStatus.STATUS_ACCOUNT_DISABLED,
        NtStatus.STATUS_LOGON_TYPE_NOT_GRANTED,
        -> "The user name or password was refused."
        NtStatus.STATUS_BAD_NETWORK_NAME, NtStatus.STATUS_BAD_NETWORK_PATH -> "The share \"${loc.share}\" doesn't exist on ${loc.host}."
        NtStatus.STATUS_ACCESS_DENIED -> "${loc.name} said no: you don't have permission for that."
        NtStatus.STATUS_OBJECT_NAME_NOT_FOUND, NtStatus.STATUS_OBJECT_PATH_NOT_FOUND, NtStatus.STATUS_NOT_FOUND,
        -> "That file or folder isn't on ${loc.name} any more."
        NtStatus.STATUS_OBJECT_NAME_COLLISION -> "Something with that name is already there."
        NtStatus.STATUS_DIRECTORY_NOT_EMPTY -> "That folder isn't empty."
        NtStatus.STATUS_DISK_FULL -> "${loc.name} is full."
        NtStatus.STATUS_SHARING_VIOLATION -> "Another program on ${loc.name} is using that file."
        else -> "${loc.name} couldn't do that (${status?.name?.removePrefix("STATUS_")?.lowercase()?.replace('_', ' ') ?: "unknown error"})."
    }

    fun http(code: Int, loc: SavedLocation): String = when (code) {
        207 -> "${loc.name} did only part of it: some items inside the folder were refused. Check the folder, then try again."
        401 ->"The user name or password was refused."
        403 -> "${loc.name} said no: you don't have permission for that."
        404, 410 -> "That file or folder isn't on ${loc.name} any more."
        405, 412 -> "Something with that name is already there."
        409 -> "The folder it goes in isn't on ${loc.name}."
        413, 507 -> "${loc.name} is full, or the file is too big for it."
        423 -> "That file is locked on ${loc.name}."
        in 500..599 -> "${loc.name} had a problem (error $code). Try again in a moment."
        else -> "${loc.name} couldn't do that (error $code)."
    }

    private fun isNotFound(e: Throwable): Boolean {
        val chain = generateSequence(e) { it.cause.takeIf { c -> c !== it } }.take(8)
        return chain.any { t ->
            (t is SMBApiException && t.status in SMB_NOT_FOUND) ||
                (t is SFTPException && (t.statusCode == Response.StatusCode.NO_SUCH_FILE || t.statusCode == Response.StatusCode.NO_SUCH_PATH)) ||
                (t is HttpStatusException && (t.code == 404 || t.code == 410)) ||
                t is FileNotFoundException
        }
    }

    val SMB_NOT_FOUND = setOf(NtStatus.STATUS_OBJECT_NAME_NOT_FOUND, NtStatus.STATUS_OBJECT_PATH_NOT_FOUND, NtStatus.STATUS_NOT_FOUND)

    private fun kindService(kind: LocationKind) = when (kind) {
        LocationKind.SMB -> "file sharing"
        LocationKind.SFTP -> "SSH"
        LocationKind.WEBDAV -> "the WebDAV server"
    }

    /** Android 17's local network protection fails sockets with EPERM / EACCES. */
    private fun Throwable.isLocalNetworkDenied(): Boolean {
        if (this !is SocketException && this !is ConnectException) return false
        val m = message.orEmpty()
        return m.contains("EPERM") || m.contains("EACCES") || m.contains("Operation not permitted") || m.contains("Permission denied")
    }
}
