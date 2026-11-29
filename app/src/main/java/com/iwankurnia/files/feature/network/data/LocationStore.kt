package com.iwankurnia.files.feature.network.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Turns saved locations into JSON and back. Everything is plain JSON except the secrets, which are
 * one sealed blob per location (base64 of [SecretCipher] output). A blob that can't be opened
 * (the Keystore key is gone) leaves that location without its password instead of losing it.
 */
class LocationCodec(private val cipher: SecretCipher) {
    @Serializable
    private data class StoredFile(val version: Int = 1, val locations: List<StoredLocation> = emptyList())

    @Serializable
    private data class StoredLocation(
        val id: String,
        val kind: String,
        val name: String,
        val host: String,
        val port: Int,
        val share: String = "",
        val path: String = "",
        val user: String = "",
        val https: Boolean = true,
        val pinnedCertSha256: String = "",
        val hostKeyFingerprint: String = "",
        val keyName: String = "",
        /** Sealed [Secrets]; blank when there is nothing secret. */
        val secret: String = "",
    )

    @Serializable
    private data class Secrets(val password: String = "", val privateKey: String = "", val passphrase: String = "")

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun encode(locations: List<SavedLocation>): String = json.encodeToString(
        StoredFile.serializer(),
        StoredFile(locations = locations.map { l ->
            val secrets = Secrets(l.password, l.privateKey, l.passphrase)
            val sealed = if (secrets == Secrets()) "" else Base64.getEncoder().encodeToString(
                cipher.encrypt(json.encodeToString(Secrets.serializer(), secrets).toByteArray(Charsets.UTF_8)),
            )
            StoredLocation(
                id = l.id, kind = l.kind.name, name = l.name, host = l.host, port = l.port, share = l.share,
                path = l.path, user = l.user, https = l.https, pinnedCertSha256 = l.pinnedCertSha256,
                hostKeyFingerprint = l.hostKeyFingerprint, keyName = l.keyName, secret = sealed,
            )
        }),
    )

    fun decode(text: String): List<SavedLocation> {
        if (text.isBlank()) return emptyList()
        val file = json.decodeFromString(StoredFile.serializer(), text)
        return file.locations.mapNotNull { s ->
            val kind = LocationKind.parse(s.kind) ?: return@mapNotNull null
            val secrets = if (s.secret.isBlank()) Secrets() else runCatching {
                val plain = cipher.decrypt(Base64.getDecoder().decode(s.secret))
                json.decodeFromString(Secrets.serializer(), String(plain, Charsets.UTF_8))
            }.getOrDefault(Secrets())
            SavedLocation(
                id = s.id, kind = kind, name = s.name, host = s.host, port = s.port, share = s.share, path = s.path,
                user = s.user, password = secrets.password, privateKey = secrets.privateKey, keyName = s.keyName,
                passphrase = secrets.passphrase, https = s.https, pinnedCertSha256 = s.pinnedCertSha256,
                hostKeyFingerprint = s.hostKeyFingerprint,
            )
        }
    }
}

/** The saved list, in [file] (filesDir/network/locations.json). Loads once; every change is written straight away. */
class LocationStore(private val file: File, cipher: SecretCipher) {
    private val codec = LocationCodec(cipher)
    private val _locations = MutableStateFlow<List<SavedLocation>>(emptyList())
    val locations: StateFlow<List<SavedLocation>> get() = _locations
    private val loaded = CountDownLatch(1)

    /** Reads the file. Disk work: call it off the main thread. */
    fun load() {
        try {
            if (file.isFile) _locations.value = codec.decode(file.readText())
        } catch (_: Exception) {
            // A damaged file leaves the list empty; the next save rewrites it.
        } finally {
            loaded.countDown()
        }
    }

    /** Waits (briefly) for [load], so a restored screen doesn't see an empty list. */
    fun awaitLoaded() {
        runCatching { loaded.await(3, TimeUnit.SECONDS) }
    }

    fun find(id: String): SavedLocation? = _locations.value.firstOrNull { it.id == id }

    @Synchronized
    fun upsert(location: SavedLocation) {
        val list = _locations.value.toMutableList()
        val i = list.indexOfFirst { it.id == location.id }
        if (i >= 0) list[i] = location else list += location
        write(list)
    }

    @Synchronized
    fun delete(id: String) = write(_locations.value.filterNot { it.id == id })

    /** A pin learnt on first use (SFTP host key); keeps everything else as it is. */
    @Synchronized
    fun pinHostKey(id: String, fingerprint: String) {
        val l = find(id) ?: return
        if (l.hostKeyFingerprint.isNotBlank()) return
        upsert(l.copy(hostKeyFingerprint = fingerprint))
    }

    private fun write(list: List<SavedLocation>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(codec.encode(list))
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) throw java.io.IOException("Couldn't save the location.")
        }
        _locations.value = list
    }
}
