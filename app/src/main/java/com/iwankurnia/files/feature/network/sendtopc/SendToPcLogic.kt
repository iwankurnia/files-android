package com.iwankurnia.files.feature.network.sendtopc

import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale

/*
 * The rules of Send to PC as plain classes, so the JVM tests can hold them to account: where a
 * browser may go, what an upload is called, who may pair, and which cookie counts.
 */

/** Every path a browser sends is resolved under [root]; anything that would leave it is refused (null). */
class PathGuard(root: File) {
    val root: File = root.canonicalFile

    fun resolve(relative: String?): File? {
        val r = relative ?: "/"
        if ('\u0000' in r) return null
        val segments = r.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.any { it == ".." }) return null
        val f = segments.fold(root) { acc, s -> File(acc, s) }
        val canonical = runCatching { f.canonicalFile }.getOrNull() ?: return null
        return if (canonical == root || canonical.path.startsWith(root.path + File.separator)) canonical else null
    }

    /** "/" for the root, else "/Download/From PC". */
    fun relative(f: File): String {
        val c = f.canonicalFile
        if (c == root) return "/"
        return "/" + c.path.removePrefix(root.path + File.separator).replace(File.separatorChar, '/')
    }
}

/** What an uploaded file is called on the phone. */
object UploadNames {
    private const val MAX_BYTES = 240
    private val MULTI_EXT = listOf(".tar.gz", ".tar.xz", ".tar.bz2", ".tar.zst")

    /** Keeps only the last path part, drops characters that FAT drives and Windows refuse, never empty. */
    fun sanitise(raw: String?): String {
        var n = (raw ?: "").replace('\\', '/').substringAfterLast('/')
        n = buildString {
            for (c in n) append(if (c < ' ' || c == '\u007f' || c in "\"*:<>?|") '_' else c)
        }
        n = n.trim().trimEnd('.', ' ')
        if (n.isEmpty() || n == "." || n == "..") n = "file"
        return limit(n)
    }

    private fun limit(name: String): String {
        if (name.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) return name
        val (base, ext) = split(name)
        val keepExt = if (ext.toByteArray(Charsets.UTF_8).size < 32) ext else ""
        var b = base
        while ((b + keepExt).toByteArray(Charsets.UTF_8).size > MAX_BYTES && b.isNotEmpty()) b = b.dropLast(1)
        return (b + keepExt).ifEmpty { "file" }
    }

    /** "photo.jpg" → ("photo", ".jpg"); "backup.tar.gz" → ("backup", ".tar.gz"); ".bashrc" → (".bashrc", ""). */
    fun split(name: String): Pair<String, String> {
        val lower = name.lowercase(Locale.ROOT)
        MULTI_EXT.firstOrNull { lower.endsWith(it) && name.length > it.length }?.let {
            return name.dropLast(it.length) to name.takeLast(it.length)
        }
        val dot = name.lastIndexOf('.')
        return if (dot <= 0 || dot == name.length - 1) name to "" else name.substring(0, dot) to name.substring(dot)
    }

    /** [name] if it's free, else "name (1).ext", "name (2).ext"… */
    fun unique(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val (base, ext) = split(name)
        var i = 1
        while (true) {
            val candidate = "$base ($i)$ext"
            if (!taken(candidate)) return candidate
            i++
        }
    }
}

/**
 * The 4-digit code. Each browser (by IP) gets [perClient] tries; after [total] wrong tries from
 * anywhere, pairing is closed until Send to PC starts again with a new code.
 */
class PairingGate(val code: String, private val perClient: Int = 5, private val total: Int = 15) {
    sealed interface Result {
        data object Ok : Result
        data class Wrong(val triesLeft: Int) : Result
        data object Locked : Result
    }

    private val wrong = HashMap<String, Int>()
    private val blocked = HashSet<String>()
    private var totalWrong = 0

    @get:Synchronized
    val lockedOut: Boolean get() = totalWrong >= total

    @Synchronized
    fun attempt(client: String, input: String): Result {
        if (totalWrong >= total || client in blocked || (wrong[client] ?: 0) >= perClient) return Result.Locked
        val typed = input.trim()
        if (MessageDigest.isEqual(typed.toByteArray(), code.toByteArray())) return Result.Ok
        val n = (wrong[client] ?: 0) + 1
        wrong[client] = n
        totalWrong++
        return if (n >= perClient || totalWrong >= total) Result.Locked else Result.Wrong(perClient - n)
    }

    /** The phone said "Block": this browser can't pair again until Send to PC restarts. */
    @Synchronized
    fun block(client: String) {
        blocked += client
    }

    @Synchronized
    fun isLocked(client: String): Boolean = totalWrong >= total || client in blocked || (wrong[client] ?: 0) >= perClient

    companion object {
        fun newCode(random: SecureRandom = SecureRandom()): String = String.format(Locale.ROOT, "%04d", random.nextInt(10_000))
    }
}

/** Browser sessions: a random token in an HttpOnly, Secure, SameSite=Strict cookie, tied to the browser's IP. */
class SessionStore(private val random: SecureRandom = SecureRandom(), private val now: () -> Long = System::currentTimeMillis) {
    enum class State { WAITING, APPROVED, BLOCKED }

    class Session(val id: String, val token: String, val ip: String, val userAgent: String, val since: Long) {
        @Volatile var state: State = State.WAITING
        @Volatile var hostName: String? = null
    }

    private val sessions = LinkedHashMap<String, Session>()

    @Synchronized
    fun create(ip: String, userAgent: String, approved: Boolean): Session {
        val s = Session(randomToken(9), randomToken(32), ip, userAgent, now())
        s.state = if (approved) State.APPROVED else State.WAITING
        sessions[s.id] = s
        return s
    }

    /** The session behind a Cookie header, only if the token matches and it comes from the same IP. */
    @Synchronized
    fun fromCookies(cookieHeader: String?, ip: String): Session? {
        val token = cookieValue(cookieHeader, COOKIE) ?: return null
        val bytes = token.toByteArray()
        return sessions.values.firstOrNull { MessageDigest.isEqual(it.token.toByteArray(), bytes) }?.takeIf { it.ip == ip }
    }

    @Synchronized
    fun get(id: String): Session? = sessions[id]

    @Synchronized
    fun all(): List<Session> = sessions.values.toList()

    @Synchronized
    fun revoke(id: String) {
        sessions.remove(id)
    }

    private fun randomToken(bytes: Int): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(bytes).also { random.nextBytes(it) })

    companion object {
        const val COOKIE = "files_session"

        fun setCookie(s: Session): String = "$COOKIE=${s.token}; Path=/; HttpOnly; Secure; SameSite=Strict"
        fun clearCookie(): String = "$COOKIE=; Path=/; Max-Age=0; HttpOnly; Secure; SameSite=Strict"

        fun cookieValue(header: String?, name: String): String? {
            if (header.isNullOrBlank()) return null
            return header.split(';').map { it.trim() }.firstOrNull { it.substringBefore('=').trim() == name }
                ?.substringAfter('=', "")?.trim()?.removeSurrounding("\"")?.ifEmpty { null }
        }
    }
}

/** "Chrome on Windows", "Safari on macOS"… from a User-Agent. */
object UserAgents {
    fun short(ua: String?): String {
        val u = ua.orEmpty()
        val browser = when {
            "Edg/" in u -> "Edge"
            "OPR/" in u || "Opera" in u -> "Opera"
            "Firefox/" in u -> "Firefox"
            "Chrome/" in u || "CriOS/" in u -> "Chrome"
            "Safari/" in u -> "Safari"
            else -> "A browser"
        }
        val os = when {
            "Windows" in u -> "Windows"
            "CrOS" in u -> "ChromeOS"
            "iPhone" in u || "iPad" in u -> "iOS"
            "Mac OS X" in u || "Macintosh" in u -> "macOS"
            "Android" in u -> "Android"
            "Linux" in u -> "Linux"
            else -> null
        }
        return if (os == null) browser else "$browser on $os"
    }
}

/** The Range header of a download. */
object ByteRange {
    sealed interface Result {
        data object Full : Result
        data class Part(val start: Long, val end: Long) : Result {
            val length: Long get() = end - start + 1
        }
        data object Unsatisfiable : Result
    }

    /** Supports one range: "bytes=100-", "bytes=100-199", "bytes=-500". Anything else sends the whole file. */
    fun parse(header: String?, length: Long): Result {
        val h = header?.trim() ?: return Result.Full
        if (!h.startsWith("bytes=") || ',' in h) return Result.Full
        val spec = h.removePrefix("bytes=").trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return Result.Full
        val a = spec.substring(0, dash).trim()
        val b = spec.substring(dash + 1).trim()
        if (length <= 0) return Result.Unsatisfiable
        return when {
            a.isEmpty() -> {
                val n = b.toLongOrNull() ?: return Result.Full
                if (n <= 0) Result.Unsatisfiable else Result.Part(maxOf(0, length - n), length - 1)
            }
            else -> {
                val start = a.toLongOrNull() ?: return Result.Full
                val end = if (b.isEmpty()) length - 1 else (b.toLongOrNull() ?: return Result.Full).coerceAtMost(length - 1)
                if (start >= length || start > end) Result.Unsatisfiable else Result.Part(start, end)
            }
        }
    }
}
