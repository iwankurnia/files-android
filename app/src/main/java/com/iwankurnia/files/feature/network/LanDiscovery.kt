package com.iwankurnia.files.feature.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.iwankurnia.files.feature.network.data.LocationKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale

/** A server that announced itself on this Wi-Fi (mDNS / DNS-SD). */
data class FoundServer(
    val name: String,
    val host: String,
    val port: Int,
    val kind: LocationKind,
    val https: Boolean,
    /** "Windows PC", "Raspberry Pi", "File sharing"… */
    val what: String,
) {
    val key: String get() = "$kind|$host|$port"
    val address: String get() = "$what · ${kind.label} · $host"
}

/**
 * Looks for SMB, SSH/SFTP and WebDAV servers with NsdManager for [SCAN_MS], holding a Wi-Fi
 * multicast lock meanwhile. Resolves one service at a time (older Android allows only one).
 */
class LanDiscovery(context: Context) {
    private val app = context.applicationContext
    private val nsd = app.getSystemService(NsdManager::class.java)
    private val wifi = app.getSystemService(WifiManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    private val _found = MutableStateFlow<List<FoundServer>>(emptyList())
    val found: StateFlow<List<FoundServer>> get() = _found
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> get() = _scanning

    private val listeners = mutableListOf<NsdManager.DiscoveryListener>()
    private val queue = ArrayDeque<Pair<String, NsdServiceInfo>>()
    private var resolving = false
    private var lock: WifiManager.MulticastLock? = null

    @Synchronized
    fun start() {
        stopDiscovery()
        _found.value = emptyList()
        queue.clear()
        lock = runCatching {
            wifi?.createMulticastLock("files-discovery")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
        val manager = nsd ?: return
        for (type in TYPES.keys) {
            val l = listener(type)
            try {
                manager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, l)
                listeners += l
            } catch (_: Exception) {
                // Some types may be refused; the others still run.
            }
        }
        _scanning.value = listeners.isNotEmpty()
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ stop() }, SCAN_MS)
    }

    @Synchronized
    fun stop() {
        main.removeCallbacksAndMessages(null)
        stopDiscovery()
    }

    private fun stopDiscovery() {
        listeners.forEach { l -> runCatching { nsd?.stopServiceDiscovery(l) } }
        listeners.clear()
        runCatching { lock?.release() }
        lock = null
        _scanning.value = false
    }

    private fun listener(type: String) = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String?) = Unit
        override fun onDiscoveryStopped(serviceType: String?) = Unit
        override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
        override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
        override fun onServiceLost(serviceInfo: NsdServiceInfo?) = Unit
        override fun onServiceFound(info: NsdServiceInfo) {
            enqueue(type, info)
        }
    }

    @Synchronized
    private fun enqueue(type: String, info: NsdServiceInfo) {
        queue.addLast(type to info)
        if (!resolving) resolveNext()
    }

    @Synchronized
    private fun resolveNext() {
        val next = queue.removeFirstOrNull()
        if (next == null) {
            resolving = false
            return
        }
        resolving = true
        val (type, info) = next
        @Suppress("DEPRECATION")
        try {
            nsd?.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                    resolveNext()
                }

                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    add(type, resolved)
                    resolveNext()
                }
            }) ?: run { resolving = false }
        } catch (_: Exception) {
            resolving = false
        }
    }

    private fun add(type: String, info: NsdServiceInfo) {
        val addresses: List<InetAddress> = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses else {
            @Suppress("DEPRECATION")
            listOfNotNull(info.host)
        }
        // IPv4 only: link-local IPv6 needs a scope id that a saved address can't keep.
        val ip = addresses.firstOrNull { it is Inet4Address }?.hostAddress ?: return
        val (kind, https) = TYPES[type] ?: return
        val name = info.serviceName?.trim().orEmpty().ifEmpty { ip }
        val server = FoundServer(name, ip, info.port, kind, https, describe(name, kind, type))
        synchronized(this) {
            if (_found.value.none { it.key == server.key }) {
                _found.value = (_found.value + server).sortedWith(compareBy({ it.name.lowercase(Locale.UK) }, { it.kind.ordinal }))
            }
        }
    }

    companion object {
        const val SCAN_MS = 10_000L

        /** Service type → kind and whether it is HTTPS. */
        val TYPES: Map<String, Pair<LocationKind, Boolean>> = linkedMapOf(
            "_smb._tcp" to (LocationKind.SMB to false),
            "_sftp-ssh._tcp" to (LocationKind.SFTP to false),
            "_ssh._tcp" to (LocationKind.SFTP to false),
            "_webdav._tcp" to (LocationKind.WEBDAV to false),
            "_webdavs._tcp" to (LocationKind.WEBDAV to true),
        )

        /** A friendly guess at what the device is, from its announced name. */
        fun describe(name: String, kind: LocationKind, type: String): String {
            val n = name.lowercase(Locale.UK)
            return when {
                n.startsWith("desktop-") || n.startsWith("laptop-") -> "Windows PC"
                n.contains("macbook") || n.contains("imac") || n.contains("mac mini") || n.contains("mac-mini") || n.contains("mac studio") -> "Mac"
                n.contains("raspberry") || n.startsWith("pi") && n.length <= 12 -> "Raspberry Pi"
                n.contains("synology") || n.contains("diskstation") || n.contains("qnap") || n.contains("nas") -> "NAS"
                n.contains("printer") || n.contains("scan") -> "Printer scan folder"
                else -> when (kind) {
                    LocationKind.SMB -> "File sharing"
                    LocationKind.SFTP -> if (type == "_sftp-ssh._tcp") "SFTP server" else "SSH computer"
                    LocationKind.WEBDAV -> "WebDAV server"
                }
            }
        }
    }
}

/** Saved-location status on the Network screen. */
enum class Reach { CHECKING, CONNECTED, REACHABLE, OFFLINE }

object Reachability {
    /** A plain TCP connect to [host]:[port], [timeoutMs] at most. */
    suspend fun canReach(host: String, port: Int, timeoutMs: Int = 1_500): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
            true
        }.getOrDefault(false)
    }
}
