package com.iwankurnia.files.feature.network

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.iwankurnia.files.feature.network.data.LocationKind
import com.iwankurnia.files.feature.network.data.NetPaths
import com.iwankurnia.files.feature.network.data.SavedLocation
import com.iwankurnia.files.feature.network.source.NetErrors
import com.iwankurnia.files.feature.network.source.TestOutcome
import com.iwankurnia.files.feature.network.source.webdav.WebDavSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * One job at a time whose result is applied only while nothing has replaced or cancelled it: the
 * form's Test. Call it from one thread (the main one), like the form's state.
 */
internal class LatestOnly(private val scope: CoroutineScope) {
    private var job: Job? = null
    private var generation = 0L

    val running: Boolean get() = job?.isActive == true

    /** Cancels any job in flight, then runs [work] and hands its result to [onResult] if still current. */
    fun <T> launch(work: suspend () -> T, onResult: (T) -> Unit) {
        cancel()
        val mine = generation
        job = scope.launch {
            val result = work()
            if (mine == generation) onResult(result)
        }
    }

    /** Drops the job in flight; its result, if it still arrives, is ignored. */
    fun cancel() {
        generation++
        job?.cancel()
        job = null
    }
}

/** The Add / Edit location form. Fields are Compose state so typing stays in step with the text fields. */
class AddLocationViewModel(
    app: Application,
    val editId: String?,
    prefillHost: String?,
    prefillKind: String?,
    prefillName: String?,
) : AndroidViewModel(app) {
    enum class Field { NAME, HOST, PORT, SHARE, PATH, USER, KEY }

    var kind by mutableStateOf(LocationKind.SMB); private set
    var name by mutableStateOf("")
    var host by mutableStateOf(""); private set
    var port by mutableStateOf(LocationKind.SMB.defaultPort().toString()); private set
    var share by mutableStateOf(""); private set
    var path by mutableStateOf(""); private set
    var user by mutableStateOf(""); private set
    var password by mutableStateOf(""); private set
    var https by mutableStateOf(true); private set
    var keyText by mutableStateOf(""); private set
    var keyName by mutableStateOf(""); private set
    var passphrase by mutableStateOf(""); private set

    var testing by mutableStateOf(false); private set
    var outcome by mutableStateOf<TestOutcome?>(null); private set
    var errors by mutableStateOf<Map<Field, String>>(emptyMap()); private set

    /** A certificate the person chose to trust after a test (hex). */
    var trustedPin by mutableStateOf(""); private set

    /** Set once saved or deleted: the screen leaves. */
    var finished by mutableStateOf(false); private set
    var loading by mutableStateOf(editId != null); private set

    private var editing: SavedLocation? = null

    /** The SFTP key the last test saw, or the one the person chose to trust: pinned on Save. */
    private var testedHostKey: String = ""
    private val tests = LatestOnly(viewModelScope)

    val isEdit: Boolean get() = editId != null
    val title: String get() = if (isEdit) "Edit ${editing?.name ?: name}".trim() else "Add a location"

    init {
        if (editId != null) {
            viewModelScope.launch {
                val loc = withContext(Dispatchers.IO) {
                    NetworkModule.store.awaitLoaded()
                    NetworkModule.store.find(editId)
                }
                if (loc != null) fill(loc)
                loading = false
            }
        } else {
            val k = LocationKind.parse(prefillKind)
            if (k != null) {
                kind = k
                https = !(k == LocationKind.WEBDAV && prefillKind.equals("WEBDAV", ignoreCase = true))
                port = k.defaultPort(https).toString()
            }
            prefillHost?.let { h ->
                val (hh, pp) = splitHostPort(h)
                host = hh
                pp?.let { port = it.toString() }
            }
            prefillName?.let { name = it }
        }
    }

    private fun fill(l: SavedLocation) {
        editing = l
        kind = l.kind
        name = l.name
        host = l.host
        port = l.port.toString()
        share = if (l.kind == LocationKind.SMB) l.share + NetPaths.normalise(l.path).let { if (it == "/") "" else it } else ""
        path = if (l.kind == LocationKind.SMB) "" else l.path
        user = l.user
        password = l.password
        https = l.https
        keyText = l.privateKey
        keyName = l.keyName.ifBlank { if (l.privateKey.isNotBlank()) "Key file" else "" }
        passphrase = l.passphrase
        trustedPin = l.pinnedCertSha256
    }

    private fun changed(field: Field? = null) {
        // A test still running was for the old fields: its result (and host key) must not land on these.
        tests.cancel()
        testing = false
        outcome = null
        testedHostKey = ""
        if (field != null && errors.containsKey(field)) errors = errors - field
    }

    fun selectKind(k: LocationKind) {
        if (k == kind) return
        val oldDefault = kind.defaultPort(https)
        if (port.isBlank() || port.toIntOrNull() == oldDefault) port = k.defaultPort(https).toString()
        kind = k
        changed()
        errors = emptyMap()
    }

    fun updateHttps(on: Boolean) {
        val oldDefault = kind.defaultPort(https)
        https = on
        if (port.isBlank() || port.toIntOrNull() == oldDefault) port = kind.defaultPort(on).toString()
        changed()
    }

    fun updateHost(v: String) { host = v; trustedPin = if (v == editing?.host) editing?.pinnedCertSha256.orEmpty() else ""; changed(Field.HOST) }
    fun updatePort(v: String) { port = v.filter { it.isDigit() }.take(5); changed(Field.PORT) }
    fun updateShare(v: String) { share = v; changed(Field.SHARE) }
    fun updatePath(v: String) { path = v; changed(Field.PATH) }
    fun updateUser(v: String) { user = v; changed(Field.USER) }
    fun updatePassword(v: String) { password = v; changed() }
    fun updatePassphrase(v: String) { passphrase = v; changed() }
    fun updateName(v: String) { name = v; if (errors.containsKey(Field.NAME)) errors = errors - Field.NAME }

    fun clearKey() {
        keyText = ""
        keyName = ""
        passphrase = ""
        changed(Field.KEY)
    }

    /** Reads a picked key file (OpenDocument); refuses anything that isn't an SSH private key. */
    fun loadKey(uri: Uri) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val cr = getApplication<Application>().contentResolver
                    val display = cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    }
                    val bytes = cr.openInputStream(uri)?.use { readAtMost(it, MAX_KEY_BYTES + 1) } ?: ByteArray(0)
                    Triple(display ?: "Key file", bytes, bytes.size > MAX_KEY_BYTES)
                }.getOrNull()
            }
            val text = result?.second?.toString(Charsets.UTF_8).orEmpty()
            if (result == null || result.third || !looksLikePrivateKey(text)) {
                errors = errors + (Field.KEY to "That file isn't an SSH private key. Pick the private half (not the .pub file).")
                return@launch
            }
            keyText = text
            keyName = result.first
            changed(Field.KEY)
        }
    }

    /** Builds the location from the form, or shows what's missing and returns null. */
    private fun build(): SavedLocation? {
        val e = mutableMapOf<Field, String>()
        var h = host.trim()
        var k = kind
        var secure = https
        var p = port.trim().toIntOrNull()
        var davPath = path.trim()

        // A pasted URL ("https://files.office.lan/remote.php/dav") fills the other fields.
        if ("://" in h) {
            val scheme = h.substringBefore("://").lowercase()
            val rest = h.substringAfter("://")
            val hostPart = rest.substringBefore('/')
            val pathPart = rest.substringAfter('/', "")
            when (scheme) {
                "https", "http", "webdav", "davs", "dav" -> {
                    k = LocationKind.WEBDAV
                    secure = scheme == "https" || scheme == "davs"
                }
                "smb" -> k = LocationKind.SMB
                "sftp", "ssh" -> k = LocationKind.SFTP
            }
            val (hh, pp) = splitHostPort(hostPart)
            h = hh
            if (pp != null) p = pp else if (port.isBlank() || p == kind.defaultPort(https)) p = k.defaultPort(secure)
            if (pathPart.isNotBlank()) {
                if (k == LocationKind.SMB && share.isBlank()) share = pathPart
                if (k != LocationKind.SMB && davPath.isBlank()) davPath = "/$pathPart"
            }
        } else if (h.count { it == ':' } == 1) {
            val (hh, pp) = splitHostPort(h)
            h = hh
            if (pp != null) p = pp
        }

        hostProblem(k, h, secure)?.let { e[Field.HOST] = it }
        if (p == null || p !in 1..65535) e[Field.PORT] = "Use a port from 1 to 65535."

        val (shareName, shareStart) = NetPaths.splitShare(share)
        if (k == LocationKind.SMB && shareName.isEmpty()) e[Field.SHARE] = "Type the share's name, like media."
        if (k == LocationKind.SFTP && user.isBlank()) e[Field.USER] = "SFTP always needs a user name."
        if (k == LocationKind.SFTP && keyName.isNotBlank() && keyText.isBlank()) e[Field.KEY] = "Pick the key file again."

        errors = e
        if (e.isNotEmpty()) return null

        if (k != kind) kind = k
        if (secure != https) https = secure
        if (h != host) host = h
        if (p.toString() != port) port = p.toString()
        if (davPath != path) path = davPath

        val old = editing
        val sameServer = old != null && old.host == h && old.port == p && old.kind == k
        return SavedLocation(
            id = old?.id ?: UUID.randomUUID().toString(),
            kind = k,
            name = name.trim().ifEmpty { if (k == LocationKind.SMB) "$shareName on $h" else h },
            host = h,
            port = p!!,
            share = if (k == LocationKind.SMB) shareName else "",
            path = when (k) {
                LocationKind.SMB -> if (shareStart == "/") "" else shareStart
                LocationKind.SFTP -> davPath
                LocationKind.WEBDAV -> NetPaths.normalise(davPath).let { if (it == "/") "" else it }
            },
            user = user.trim(),
            password = password,
            privateKey = if (k == LocationKind.SFTP) keyText else "",
            keyName = if (k == LocationKind.SFTP) keyName else "",
            passphrase = if (k == LocationKind.SFTP && keyText.isNotBlank()) passphrase else "",
            https = if (k == LocationKind.WEBDAV) secure else true,
            pinnedCertSha256 = if (k == LocationKind.WEBDAV && secure) trustedPin else "",
            hostKeyFingerprint = when {
                k != LocationKind.SFTP -> ""
                testedHostKey.isNotBlank() -> testedHostKey
                sameServer -> old.hostKeyFingerprint
                else -> ""
            },
        )
    }

    fun test() {
        val loc = build() ?: return
        runTest(loc)
    }

    /** Tests [loc]; [then] runs after a test that connected, unless the form changed meanwhile. */
    private fun runTest(loc: SavedLocation, then: (() -> Unit)? = null) {
        testing = true
        outcome = null
        tests.launch({
            try {
                NetworkModule.tester.test(loc)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                TestOutcome.Failed(NetErrors.describe(e, loc))
            }
        }) { result ->
            if (result is TestOutcome.Ok) {
                testedHostKey = result.hostKey.orEmpty()
                result.startPath?.let { if (kind == LocationKind.SFTP) path = it }
            }
            outcome = result
            testing = false
            if (result is TestOutcome.Ok) then?.invoke()
        }
    }

    /** "Trust this certificate": pins it for this location and tests again with it. */
    fun trustCertificate(sha256: String) {
        trustedPin = sha256
        test()
    }

    /** "Trust new key" after the SFTP server's key changed: pins it for this location and tests again with it. */
    fun trustHostKey(fingerprint: String) {
        testedHostKey = fingerprint
        test()
    }

    fun save() {
        val loc = build() ?: return
        // An SFTP start folder that isn't a full path (empty, "~/x", "x") is looked up on the server
        // first, as Test does: saved as typed, browsing would start at the server's top folder.
        if (loc.kind == LocationKind.SFTP && !loc.path.trim().startsWith("/")) {
            runTest(loc) { build()?.let(::store) }
            return
        }
        store(loc)
    }

    private fun store(loc: SavedLocation) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    NetworkModule.store.upsert(loc)
                    NetworkModule.sources.forget(loc.id)
                }.isSuccess
            }
            if (ok) finished = true else outcome = TestOutcome.Failed("Couldn't save the location. Try again.")
        }
    }

    fun delete() {
        val id = editId ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                NetworkModule.sources.forget(id)
                runCatching { NetworkModule.store.delete(id) }
            }
            finished = true
        }
    }

    companion object {
        private const val MAX_KEY_BYTES = 64 * 1024

        private fun readAtMost(input: java.io.InputStream, max: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (out.size() < max) {
                val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
                if (n < 0) break
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        fun looksLikePrivateKey(text: String): Boolean =
            text.contains("PRIVATE KEY-----") || text.startsWith("PuTTY-User-Key-File")

        /** What is wrong with [host] as the address of a [kind] location, or null when it can be used. */
        fun hostProblem(kind: LocationKind, host: String, https: Boolean): String? = when {
            host.isEmpty() -> "Type the address of the computer or server."
            host.any { it.isWhitespace() } || '/' in host || '\\' in host -> "An address has no spaces or slashes, like 192.168.1.10 or nas.local."
            // WebDAV builds a URL from it, and the URL builder refuses "nas.local:", "user@nas", "nas#2" or "fe80::1%wlan0".
            kind == LocationKind.WEBDAV && runCatching {
                WebDavSource.baseUrlOf(SavedLocation("", kind, "", host, kind.defaultPort(https), https = https))
            }.isFailure -> "\"$host\" isn't an address Files can use. Type a name like nas.local or an IP like 192.168.1.10."
            else -> null
        }

        /** "192.168.1.10:8080" → ("192.168.1.10", 8080); "[fe80::1]:22" → ("fe80::1", 22); plain names stay. */
        fun splitHostPort(s: String): Pair<String, Int?> {
            val t = s.trim()
            if (t.startsWith("[")) {
                val end = t.indexOf(']')
                if (end > 0) return t.substring(1, end) to t.substring(end + 1).removePrefix(":").toIntOrNull()
            }
            if (t.count { it == ':' } == 1) {
                val p = t.substringAfter(':').toIntOrNull()
                if (p != null) return t.substringBefore(':') to p
            }
            return t to null
        }
    }
}
