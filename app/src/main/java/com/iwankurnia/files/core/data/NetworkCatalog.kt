package com.iwankurnia.files.core.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A saved network location as other features see it (Home, Move to, Search). feature.network owns the details. */
data class NetworkPlace(
    val id: String,
    /** "Home NAS". */
    val name: String,
    /** "SMB · 192.168.1.10". */
    val detail: String,
    /** Where browsing starts: NetLoc(id, rootPath). */
    val rootPath: String = "/",
)

/** Kept up to date by feature.network (NetworkModule.init loads the saved list). */
object NetworkCatalog {
    val places: MutableStateFlow<List<NetworkPlace>> = MutableStateFlow(emptyList())
    val placesFlow: StateFlow<List<NetworkPlace>> get() = places

    fun name(id: String): String? = places.value.firstOrNull { it.id == id }?.name
}
