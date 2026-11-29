package com.iwankurnia.files.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Where a file lives. Every screen, route and operation talks in [Loc]s, so the same browse,
 * copy and viewer code works for the phone, SD cards, USB drives and network shares.
 *
 * - [LocalLoc]: an absolute path on this phone (internal storage, SD card or USB volume).
 * - [NetLoc]: a path on a saved network location (feature.network registers its sources).
 *
 * Paths always use "/" and never end with "/" (except the root "/" of a network share).
 */
@Serializable
sealed interface Loc {
    val path: String

    /** Last path segment, or the path itself for a root. */
    val name: String get() = path.trimEnd('/').substringAfterLast('/').ifEmpty { path }

    fun parent(): Loc?
    fun child(name: String): Loc
}

@Serializable
@SerialName("local")
data class LocalLoc(override val path: String) : Loc {
    override fun parent(): Loc? {
        val p = path.trimEnd('/')
        val i = p.lastIndexOf('/')
        return if (i <= 0) null else LocalLoc(p.substring(0, i))
    }

    override fun child(name: String): Loc = LocalLoc(path.trimEnd('/') + "/" + name)
    val file: java.io.File get() = java.io.File(path)
}

@Serializable
@SerialName("net")
data class NetLoc(val locationId: String, override val path: String) : Loc {
    override fun parent(): Loc? {
        val p = path.trimEnd('/')
        if (p.isEmpty()) return null
        val i = p.lastIndexOf('/')
        return NetLoc(locationId, if (i <= 0) "/" else p.substring(0, i))
    }

    override fun child(name: String): Loc = NetLoc(locationId, path.trimEnd('/') + "/" + name)
}

private val locJson = Json { ignoreUnknownKeys = true; classDiscriminator = "t" }

/** Locations travel through navigation routes as JSON strings. */
fun Loc.encode(): String = locJson.encodeToString(Loc.serializer(), this)

fun decodeLoc(s: String): Loc = locJson.decodeFromString(Loc.serializer(), s)

fun List<Loc>.encodeLocs(): String = locJson.encodeToString(ListSerializer(Loc.serializer()), this)

fun decodeLocs(s: String): List<Loc> =
    if (s.isBlank()) emptyList() else locJson.decodeFromString(ListSerializer(Loc.serializer()), s)
