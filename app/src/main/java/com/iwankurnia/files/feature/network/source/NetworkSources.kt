package com.iwankurnia.files.feature.network.source

import com.iwankurnia.files.feature.network.data.LocationKind
import com.iwankurnia.files.feature.network.data.LocationStore
import com.iwankurnia.files.feature.network.data.SavedLocation
import com.iwankurnia.files.feature.network.source.webdav.WebDavSource
import okhttp3.OkHttpClient
import org.xmlpull.v1.XmlPullParser
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * One live [NetSource] per saved location, made on demand. An edited location gets a new source;
 * the old one is retired and closed once nothing uses it. Idle connections close after a minute.
 */
class NetworkSources(
    private val store: LocationStore,
    private val http: OkHttpClient,
    private val newParser: () -> XmlPullParser,
) {
    private val live = ConcurrentHashMap<String, NetSource>()
    private val retired = ConcurrentHashMap.newKeySet<NetSource>()
    private val reaper: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "network-idle").apply { isDaemon = true }
    }

    init {
        reaper.scheduleWithFixedDelay(::sweep, 15, 15, TimeUnit.SECONDS)
    }

    /** The source for [id], or null when no such location is saved. */
    fun get(id: String): NetSource? {
        val loc = store.find(id) ?: run {
            live.remove(id)?.let(::retire)
            return null
        }
        synchronized(this) {
            val current = live[id]
            if (current != null && current.location.connectionKey() == loc.connectionKey()) return current
            current?.let(::retire)
            return create(loc).also { live[id] = it }
        }
    }

    /** A source that isn't kept (for "Test"). Close it after use. */
    fun detached(loc: SavedLocation, onHostKey: (String) -> Unit = {}): NetSource = create(loc, onHostKey, keep = false)

    fun isConnected(id: String): Boolean = live[id]?.isConnected == true

    fun forget(id: String) {
        live.remove(id)?.let(::retire)
    }

    private fun create(loc: SavedLocation, onHostKey: (String) -> Unit = {}, keep: Boolean = true): NetSource = when (loc.kind) {
        LocationKind.SMB -> SmbSource(loc)
        LocationKind.SFTP -> if (keep) {
            SftpSource(
                loc,
                currentPin = { store.find(loc.id)?.hostKeyFingerprint ?: loc.hostKeyFingerprint },
                onHostKeyLearnt = { fp -> runCatching { store.pinHostKey(loc.id, fp) } },
            )
        } else {
            SftpSource(loc, onHostKeyLearnt = onHostKey)
        }
        LocationKind.WEBDAV -> WebDavSource(loc, http, newParser)
    }

    private fun retire(s: NetSource) {
        s.retire()
        retired += s
    }

    private fun sweep() {
        val now = System.currentTimeMillis()
        live.values.forEach { runCatching { it.closeIfIdle(now) } }
        retired.toList().forEach { s ->
            runCatching { s.closeIfIdle(now) }
            if (!s.isConnected) retired -= s
        }
    }
}
