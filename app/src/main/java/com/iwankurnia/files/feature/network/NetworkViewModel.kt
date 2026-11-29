package com.iwankurnia.files.feature.network

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.iwankurnia.files.feature.network.data.SavedLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Network screen: saved locations with a live status, and servers found on this Wi-Fi. */
class NetworkViewModel(app: Application) : AndroidViewModel(app) {
    data class Saved(val location: SavedLocation, val reach: Reach)

    data class UiState(
        val saved: List<Saved> = emptyList(),
        val found: List<FoundServer> = emptyList(),
        val scanning: Boolean = false,
        val loaded: Boolean = false,
    )

    private val discovery = LanDiscovery(app)
    private val reach = MutableStateFlow<Map<String, Reach>>(emptyMap())
    private val loaded = MutableStateFlow(false)

    val state: StateFlow<UiState> = combine(NetworkModule.store.locations, reach, discovery.found, discovery.scanning, loaded) { locs, r, found, scanning, ld ->
        UiState(
            saved = locs.map { Saved(it, r[it.id] ?: Reach.CHECKING) },
            found = found,
            scanning = scanning,
            loaded = ld,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState())

    private var checkJob: Job? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            NetworkModule.store.awaitLoaded()
            loaded.value = true
            checkReach()
        }
    }

    /** On open and on coming back: check each saved location, look around the Wi-Fi again. */
    fun refresh(canUseNetwork: Boolean) {
        if (loaded.value) checkReach()
        if (canUseNetwork) discovery.start()
    }

    fun lookAgain() = discovery.start()

    fun pause() = discovery.stop()

    private fun checkReach() {
        checkJob?.cancel()
        checkJob = viewModelScope.launch {
            val locs = NetworkModule.store.locations.value
            reach.value = locs.associate { it.id to Reach.CHECKING }
            locs.map { loc ->
                launch {
                    val status = when {
                        withContext(Dispatchers.IO) { NetworkModule.sources.isConnected(loc.id) } -> Reach.CONNECTED
                        Reachability.canReach(loc.host.removePrefix("[").removeSuffix("]"), loc.port) -> Reach.REACHABLE
                        else -> Reach.OFFLINE
                    }
                    reach.value = reach.value + (loc.id to status)
                }
            }
        }
    }

    fun delete(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            NetworkModule.sources.forget(id)
            runCatching { NetworkModule.store.delete(id) }
        }
    }

    override fun onCleared() {
        discovery.stop()
    }
}
