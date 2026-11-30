package com.iwankurnia.files.feature.network

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.util.Xml
import com.iwankurnia.files.core.data.NetworkCatalog
import com.iwankurnia.files.core.data.NetworkPlace
import com.iwankurnia.files.core.data.Sources
import com.iwankurnia.files.feature.network.data.AesGcmSecretCipher
import com.iwankurnia.files.feature.network.data.KeystoreAes
import com.iwankurnia.files.feature.network.data.LocationStore
import com.iwankurnia.files.feature.network.source.Crypto
import com.iwankurnia.files.feature.network.source.LocationTester
import com.iwankurnia.files.feature.network.source.NetworkSources
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import com.iwankurnia.files.core.data.SettingsStore
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/** Called once from FilesApplication.onCreate. Loads the saved locations off the main thread. */
object NetworkModule {
    const val CHANNEL_SEND_TO_PC = "send_to_pc"

    lateinit var store: LocationStore
        private set
    lateinit var sources: NetworkSources
        private set
    lateinit var tester: LocationTester
        private set

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Shared by every WebDAV location (one connection pool); each adds its own sign-in and trust. */
    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun init(app: Application) {
        store = LocationStore(File(app.filesDir, "network/locations.json"), AesGcmSecretCipher { KeystoreAes.key(KeystoreAes.CREDENTIALS_ALIAS) })
        sources = NetworkSources(store, http) { Xml.newPullParser() }
        tester = LocationTester(sources)
        Sources.networkResolver = { id ->
            store.awaitLoaded()
            sources.get(id)
        }

        app.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL_SEND_TO_PC, "Send to PC", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows while a browser on your computer can reach your files"
                setShowBadge(false)
            },
        )

        scope.launch(Dispatchers.IO) {
            store.load()
            // The full BouncyCastle for SSH, ready before the first SFTP connection.
            runCatching { Crypto.ensure() }
        }
        scope.launch {
            store.locations.collect { list ->
                NetworkCatalog.places.value = list.map { NetworkPlace(it.id, it.name, it.detail, it.rootPath) }
            }
        }
        // Music and Video observe the locations uri: tell them when a share is added, edited or
        // removed, or when either app's access is switched on or off (SharesProvider,
        // docs/SHARES_PROVIDER.md).
        scope.launch {
            val switches = SettingsStore.flow(app).map { it.shareWithMusic to it.shareWithVideo }.distinctUntilChanged()
            combine(store.locations, switches) { _, _ -> Unit }
                .drop(1)
                .collect { runCatching { app.contentResolver.notifyChange(SharesContract.LOCATIONS_URI, null) } }
        }
    }

    /** False until [init] has run (a provider can be asked before the Application is ready). */
    val ready: Boolean get() = ::store.isInitialized
}
