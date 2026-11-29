package com.iwankurnia.files.feature.network.sendtopc

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.iwankurnia.files.MainActivity
import com.iwankurnia.files.R
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.data.Volumes
import com.iwankurnia.files.feature.network.NetworkModule
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.BindException
import java.net.Inet4Address
import java.net.InetAddress
import java.security.SecureRandom

/**
 * Send to PC: an HTTPS server on this phone's Wi-Fi address, port 8443, while the Send to PC screen
 * is open (the screen stops it when it leaves) or until 10 minutes pass with nothing sent.
 * Foreground (dataSync) with a "Send to PC is on" notification and a Stop action.
 */
class SendToPcService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Guarded by `this`: the running server, which start is the current one, and whether it was called off.
    private var server: SendToPcServer? = null
    private var generation = 0
    private var stopped = false
    private var lastStartId = 0
    private var startJob: Job? = null

    private var sessions: SessionStore? = null
    private var gate: PairingGate? = null
    private var watchdog: Job? = null
    @Volatile private var lastActivity = System.currentTimeMillis()
    private var url: String = ""
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val transfers = HashMap<String, PcTransfer?>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        synchronized(this) { lastStartId = startId }
        if (intent?.action == ACTION_STOP) {
            shutDown(null)
            return START_NOT_STICKY
        }
        // Android wants the notification straight away, before any slow work.
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification(if (server != null) url else "Starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        synchronized(this) {
            if (server == null && (startJob?.isActive != true || stopped)) {
                generation++
                stopped = false
                val gen = generation
                val previous = startJob
                SendToPc.set { SendToPcUi(phase = SendToPcUi.Phase.STARTING) }
                // A start that was called off may still hold the port for a moment: let it go first.
                startJob = scope.launch {
                    previous?.join()
                    start(gen)
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15+ allows dataSync services about 6 hours a day (shared with copies); stop cleanly when that runs out. */
    override fun onTimeout(startId: Int, fgsType: Int) = timedOut()

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onTimeout(startId: Int) = timedOut()

    private fun timedOut() {
        shutDown("Android allows background transfers only a few hours a day, so Send to PC stopped. Start it again later.")
        // Whatever start may be on its way, the time is up.
        stopSelf()
    }

    private suspend fun start(gen: Int) {
        val ip = wifiAddress(this) ?: return fail(gen, "Connect to Wi-Fi first. Send to PC works only on the same Wi-Fi.")
        val identity = try {
            ServerIdentities.load(this)
        } catch (e: Exception) {
            return fail(gen, "Couldn't set up encryption on this phone, so Send to PC didn't start.")
        }
        val settings = runCatching { SettingsStore.get(this) }.getOrNull()
        val code = PairingGate.newCode(SecureRandom())
        val gate = PairingGate(code).also { this.gate = it }
        val sessions = SessionStore().also { this.sessions = it }
        val host = ip.hostAddress ?: return fail(gen, "Connect to Wi-Fi first. Send to PC works only on the same Wi-Fi.")
        val root = File(Volumes.internalRoot())
        val srv = SendToPcServer(
            hostAddress = host,
            port = PORT,
            root = root,
            gate = gate,
            sessions = sessions,
            askFirst = settings?.askBeforePcConnects ?: true,
            showHidden = settings?.showHidden ?: false,
            phoneName = Build.MODEL.ifBlank { "this phone" },
            events = events,
        )
        try {
            srv.makeSecure(identity.sslContext().serverSocketFactory, null)
            srv.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
        } catch (e: BindException) {
            return fail(gen, "Port $PORT is busy on this phone. Try again in a moment.")
        } catch (e: Exception) {
            return fail(
                gen,
                if (e.message.orEmpty().contains("EPERM") || e.message.orEmpty().contains("EACCES")) {
                    "Files isn't allowed to use the local network. Allow \"Nearby devices\" for Files in Settings."
                } else {
                    "Send to PC couldn't start: ${e.message ?: "unknown problem"}."
                },
            )
        }
        // Under the same lock as stopping: a Stop, the screen leaving or onDestroy either comes first
        // and this server is shut again, or comes after and finds it to shut.
        val kept = synchronized(this) {
            if (gen != generation || stopped) {
                false
            } else {
                server = srv
                url = "https://$host:$PORT"
                lastActivity = System.currentTimeMillis()
                SendToPc.controls = controls
                SendToPc.set {
                    SendToPcUi(phase = SendToPcUi.Phase.ON, url = url, code = code, fingerprint = identity.fingerprint)
                }
                notify(null)
                watchWifi(ip)
                watchdog = scope.launch {
                    while (isActive) {
                        delay(30_000)
                        val busy = synchronized(transfers) { transfers.values.any { it != null } }
                        if (!busy && System.currentTimeMillis() - lastActivity > IDLE_MS) {
                            shutDown("Stopped after 10 minutes with nothing sent.")
                            break
                        }
                    }
                }
                true
            }
        }
        if (!kept) runCatching { srv.stop() }
    }

    private val events = object : SendToPcEvents {
        override fun onActivity() {
            lastActivity = System.currentTimeMillis()
        }

        override fun onSessionsChanged() = publish()

        override fun onTransfer(sessionId: String, transfer: PcTransfer?) {
            synchronized(transfers) { transfers[sessionId] = transfer }
            publish()
        }

        override fun onFileReceived(file: File) {
            MediaScannerConnection.scanFile(applicationContext, arrayOf(file.absolutePath), null, null)
        }
    }

    private val controls = object : SendToPc.Controls {
        override fun approve(id: String) {
            sessions?.get(id)?.state = SessionStore.State.APPROVED
            publish()
        }

        override fun block(id: String) {
            val s = sessions?.get(id) ?: return
            s.state = SessionStore.State.BLOCKED
            gate?.block(s.ip)
            publish()
        }

        override fun disconnect(id: String) {
            sessions?.revoke(id)
            synchronized(transfers) { transfers.remove(id) }
            publish()
        }
    }

    /** Pushes the sessions to the screen (and the waiting count to the notification). */
    private fun publish() {
        val all = sessions?.all().orEmpty()
        // Look up the PC's name once per browser, off the caller's thread.
        all.filter { it.hostName == null }.forEach { s ->
            s.hostName = ""
            scope.launch {
                val name = runCatching { InetAddress.getByName(s.ip).canonicalHostName }.getOrNull()
                s.hostName = name?.takeIf { it != s.ip && it.isNotBlank() }?.substringBefore('.').orEmpty()
                if (!s.hostName.isNullOrEmpty()) publish()
            }
        }
        val current = synchronized(transfers) { HashMap(transfers) }
        fun client(s: SessionStore.Session) = PcClient(
            id = s.id, ip = s.ip, hostName = s.hostName?.ifEmpty { null }, agent = UserAgents.short(s.userAgent), since = s.since,
            transfer = current[s.id],
        )
        val waiting = all.filter { it.state == SessionStore.State.WAITING }.map(::client)
        SendToPc.set {
            it.copy(
                clients = all.filter { s -> s.state == SessionStore.State.APPROVED }.map(::client),
                waiting = waiting,
                lockedOut = gate?.lockedOut == true,
            )
        }
        notify(waiting.firstOrNull()?.ip)
    }

    private fun watchWifi(ip: Inet4Address) {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                if (wifiAddress(this@SendToPcService) != ip) shutDown("The Wi-Fi went away, so Send to PC stopped.")
            }
        }
        runCatching {
            cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), cb)
            networkCallback = cb
        }
    }

    /** A start that couldn't finish; ignored when a newer start has taken over meanwhile. */
    @Synchronized
    private fun fail(gen: Int, message: String) {
        if (gen == generation) shutDown(message)
    }

    @Synchronized
    private fun shutDown(message: String?) {
        stopped = true
        SendToPc.set { SendToPcUi(phase = SendToPcUi.Phase.OFF, message = message) }
        SendToPc.controls = null
        server?.let { s -> runCatching { s.stop() } }
        server = null
        networkCallback?.let { cb -> runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } }
        networkCallback = null
        watchdog?.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        // Only if no start arrived since: stopping a service that was just asked to start in the
        // foreground, before it could, crashes the app.
        stopSelf(lastStartId)
    }

    override fun onDestroy() {
        synchronized(this) {
            stopped = true
            generation++ // a start still under way is now out of date and shuts its own server
            startJob?.cancel()
            if (server != null || SendToPc.state.value.phase != SendToPcUi.Phase.OFF) {
                val keep = SendToPc.state.value.message
                SendToPc.set { SendToPcUi(phase = SendToPcUi.Phase.OFF, message = keep) }
            }
            SendToPc.controls = null
            server?.let { runCatching { it.stop() } }
            server = null
            networkCallback?.let { cb -> runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } }
            networkCallback = null
        }
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(text: String, waitingIp: String? = null): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, SendToPcService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, NetworkModule.CHANNEL_SEND_TO_PC)
            .setSmallIcon(R.drawable.ic_stat_send_to_pc)
            .setContentTitle(if (waitingIp != null) "A browser at $waitingIp is waiting" else "Send to PC is on")
            .setContentText(if (waitingIp != null) "Open Files to allow or block it." else text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
    }

    private fun notify(waitingIp: String?) {
        if (server == null) return
        runCatching {
            getSystemService(android.app.NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(url, waitingIp))
        }
    }

    companion object {
        const val PORT = 8443
        private const val NOTIFICATION_ID = 8443
        private const val IDLE_MS = 10 * 60 * 1000L
        const val ACTION_START = "com.iwankurnia.files.sendtopc.START"
        const val ACTION_STOP = "com.iwankurnia.files.sendtopc.STOP"

        fun start(context: Context) {
            // Starting from this moment, so that leaving the screen straight away stops it too.
            SendToPc.set { SendToPcUi(phase = SendToPcUi.Phase.STARTING) }
            try {
                ContextCompat.startForegroundService(context, Intent(context, SendToPcService::class.java).setAction(ACTION_START))
            } catch (e: RuntimeException) {
                SendToPc.set { SendToPcUi(phase = SendToPcUi.Phase.OFF, message = "Send to PC couldn't start. Try again in a moment.") }
            }
        }

        fun stop(context: Context) {
            if (SendToPc.state.value.phase == SendToPcUi.Phase.OFF) return
            // Through onStartCommand, so it lands after a start still on its way: stopService() before
            // the service reached startForeground() would crash the app.
            try {
                context.startService(Intent(context, SendToPcService::class.java).setAction(ACTION_STOP))
            } catch (e: IllegalStateException) {
                // Refused from the background only when the service isn't running.
                context.stopService(Intent(context, SendToPcService::class.java))
            }
        }

        /** This phone's IPv4 address on Wi-Fi (or Ethernet), or null when it isn't on one. */
        fun wifiAddress(context: Context): Inet4Address? {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
            @Suppress("DEPRECATION")
            val networks = cm.allNetworks
            for (n in networks) {
                val caps = cm.getNetworkCapabilities(n) ?: continue
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue
                // A VPN reports the Wi-Fi under it as its transport too: its address isn't one the PC can reach.
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
                val lp = cm.getLinkProperties(n) ?: continue
                lp.linkAddresses.map { it.address }.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.let { return it as Inet4Address }
            }
            return null
        }
    }
}
