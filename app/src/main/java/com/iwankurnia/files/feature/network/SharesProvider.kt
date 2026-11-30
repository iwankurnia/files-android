package com.iwankurnia.files.feature.network

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import androidx.core.os.bundleOf
import com.iwankurnia.files.BuildConfig
import com.iwankurnia.files.core.data.AppSettings
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.feature.network.data.SavedLocation
import kotlinx.coroutines.runBlocking

/**
 * Names in the shares contract (docs/SHARES_PROVIDER.md). Music and Video read Files' saved network
 * locations, with their sign-ins, so a share is only ever added once, in Files (Iwan, 2026-11-30:
 * "Read them from Files"; for Video "Own switch, on"). Separate from the vault: holding this
 * permission gives no vault access.
 */
object SharesContract {
    const val AUTHORITY = "com.iwankurnia.files.shares"
    const val PERMISSION = "com.iwankurnia.files.permission.SHARES"
    const val MUSIC_PACKAGE = "com.iwankurnia.music"
    const val VIDEO_PACKAGE = "com.iwankurnia.video"

    /** Apps (besides Files itself) that may read the shares, each behind its own switch. */
    val ALLOWED_PACKAGES = setOf(MUSIC_PACKAGE, VIDEO_PACKAGE)

    /** Contract version; raised only when something changes that a client must know about. */
    const val VERSION = 1

    const val PATH_LOCATIONS = "locations"
    // Lazy, so JVM tests can use the contract's names without Android's Uri.
    val LOCATIONS_URI: Uri by lazy { Uri.parse("content://$AUTHORITY/$PATH_LOCATIONS") }

    /** Opens Files on Add a location; with [EXTRA_LOCATION_ID], on editing that location. */
    const val ACTION_ADD_LOCATION = "com.iwankurnia.files.action.ADD_LOCATION"
    const val EXTRA_LOCATION_ID = "location_id"

    const val COL_ID = "id"
    const val COL_NAME = "name"
    const val COL_PROTOCOL = "protocol"
    const val COL_HOST = "host"
    const val COL_PORT = "port"
    const val COL_SHARE = "share"
    const val COL_PATH = "path"
    const val COL_ROOT_PATH = "root_path"
    const val COL_USER = "user"
    const val COL_AUTH = "auth"
    const val COL_PASSWORD = "password"
    const val COL_PRIVATE_KEY = "private_key"
    const val COL_KEY_NAME = "key_name"
    const val COL_PASSPHRASE = "passphrase"
    const val COL_HTTPS = "https"
    const val COL_PINNED_CERT_SHA256 = "pinned_cert_sha256"
    const val COL_HOST_KEY_FINGERPRINT = "host_key_fingerprint"

    val COLUMNS = arrayOf(
        COL_ID, COL_NAME, COL_PROTOCOL, COL_HOST, COL_PORT, COL_SHARE, COL_PATH, COL_ROOT_PATH, COL_USER, COL_AUTH,
        COL_PASSWORD, COL_PRIVATE_KEY, COL_KEY_NAME, COL_PASSPHRASE, COL_HTTPS, COL_PINNED_CERT_SHA256, COL_HOST_KEY_FINGERPRINT,
    )

    const val AUTH_NONE = "none"
    const val AUTH_PASSWORD = "password"
    const val AUTH_KEY = "key"

    const val METHOD_INFO = "info"
    const val RESULT_OK = "ok"
    const val RESULT_VERSION = "version"
    const val RESULT_ENABLED = "enabled"
    const val RESULT_COUNT = "count"
    const val RESULT_FILES_VERSION_CODE = "files_version_code"
    const val RESULT_ERROR = "error"
    const val RESULT_MESSAGE = "message"
    const val ERROR_BAD_REQUEST = "bad_request"

    const val OFF_MESSAGE = "Music's access to your network shares is turned off in Files: Settings → Network and PC."
    const val OFF_MESSAGE_VIDEO = "Video's access to your network shares is turned off in Files: Settings → Network and PC."
}

/** Who is asking, and whether their switch is on (pure, unit-tested on the JVM). */
object SharesAccess {
    enum class Client { FILES, MUSIC, VIDEO }

    /** The allowed app among a uid's packages, or null when none of them may read the shares. */
    fun clientOf(packages: Collection<String>): Client? = when {
        SharesContract.MUSIC_PACKAGE in packages -> Client.MUSIC
        SharesContract.VIDEO_PACKAGE in packages -> Client.VIDEO
        else -> null
    }

    /** Each app has its own switch; Files itself always sees its own shares. */
    fun enabled(client: Client, settings: AppSettings): Boolean = when (client) {
        Client.FILES -> true
        Client.MUSIC -> settings.shareWithMusic
        Client.VIDEO -> settings.shareWithVideo
    }

    fun offMessage(client: Client): String = when (client) {
        Client.VIDEO -> SharesContract.OFF_MESSAGE_VIDEO
        else -> SharesContract.OFF_MESSAGE
    }
}

/** Pure: a saved location as a row of the contract (unit-tested on the JVM). */
object SharesRows {
    fun authOf(l: SavedLocation): String = when {
        l.privateKey.isNotBlank() -> SharesContract.AUTH_KEY
        l.password.isNotEmpty() -> SharesContract.AUTH_PASSWORD
        else -> SharesContract.AUTH_NONE
    }

    fun valueOf(l: SavedLocation, column: String): Any? = when (column) {
        SharesContract.COL_ID -> l.id
        SharesContract.COL_NAME -> l.name
        SharesContract.COL_PROTOCOL -> l.kind.name
        SharesContract.COL_HOST -> l.host
        SharesContract.COL_PORT -> l.port
        SharesContract.COL_SHARE -> l.share
        SharesContract.COL_PATH -> l.path
        SharesContract.COL_ROOT_PATH -> l.rootPath
        SharesContract.COL_USER -> l.user
        SharesContract.COL_AUTH -> authOf(l)
        SharesContract.COL_PASSWORD -> l.password
        SharesContract.COL_PRIVATE_KEY -> l.privateKey
        SharesContract.COL_KEY_NAME -> l.keyName
        SharesContract.COL_PASSPHRASE -> l.passphrase
        SharesContract.COL_HTTPS -> if (l.https) 1 else 0
        SharesContract.COL_PINNED_CERT_SHA256 -> l.pinnedCertSha256
        SharesContract.COL_HOST_KEY_FINGERPRINT -> l.hostKeyFingerprint
        else -> null
    }

    /** The asked-for columns that exist, in the asked order; all columns when none are named or known. */
    fun columns(projection: Array<out String>?): Array<String> =
        projection?.filter { it in SharesContract.COLUMNS }?.distinct()?.toTypedArray()?.takeIf { it.isNotEmpty() }
            ?: SharesContract.COLUMNS

    /** null for "locations", the id for "locations/<id>"; throws for anything else. */
    fun idOf(segments: List<String>): String? {
        require(segments.isNotEmpty() && segments[0] == SharesContract.PATH_LOCATIONS) { "Unknown uri" }
        return when (segments.size) {
            1 -> null
            2 -> segments[1]
            else -> throw IllegalArgumentException("Unknown uri")
        }
    }
}

/**
 * Hands Files' saved network locations, sign-ins included, to Music and Video (same signing key).
 * Guarded by the signature permission in the manifest and, as defence in depth, by a caller check on
 * every entry point (call() and getType() are not covered by the manifest permission). Read-only.
 * Each app has its own switch in Files' Settings ("Let Music / Video use your network shares", both
 * on by default); turning one off never affects the other.
 */
class SharesProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun ctx(): Context = context ?: throw IllegalStateException("No context")

    /** Our own process, or an allowed app holding the permission and signed with our key: which one. */
    private fun enforceCaller(): SharesAccess.Client {
        val uid = Binder.getCallingUid()
        if (uid == Process.myUid()) return SharesAccess.Client.FILES
        val c = ctx()
        if (c.checkCallingPermission(SharesContract.PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Needs ${SharesContract.PERMISSION}")
        }
        val pm = c.packageManager
        val client = SharesAccess.clientOf(pm.getPackagesForUid(uid).orEmpty().toList())
            ?: throw SecurityException("This app may not read Files' network shares")
        if (pm.checkSignatures(Process.myUid(), uid) != PackageManager.SIGNATURE_MATCH) {
            throw SecurityException("The caller isn't signed with the same key as Files")
        }
        return client
    }

    private fun enabled(client: SharesAccess.Client): Boolean =
        SharesAccess.enabled(client, runBlocking { SettingsStore.get(ctx()) })

    private fun locations(): List<SavedLocation> {
        if (!NetworkModule.ready) throw IllegalStateException("Files is still starting. Try again in a moment.")
        NetworkModule.store.awaitLoaded()
        return NetworkModule.store.locations.value
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val client = enforceCaller()
        require(uri.authority == SharesContract.AUTHORITY) { "Unknown uri $uri" }
        val id = SharesRows.idOf(uri.pathSegments)
        if (!enabled(client)) throw IllegalStateException(SharesAccess.offMessage(client))
        val all = locations()
        val list = if (id == null) all else all.filter { it.id == id }
        val cols = SharesRows.columns(projection)
        val cursor = MatrixCursor(cols, list.size)
        list.forEach { l -> cursor.addRow(cols.map { SharesRows.valueOf(l, it) }) }
        cursor.setNotificationUri(ctx().contentResolver, SharesContract.LOCATIONS_URI)
        return cursor
    }

    override fun getType(uri: Uri): String? = runCatching {
        enforceCaller()
        when (SharesRows.idOf(uri.pathSegments)) {
            null -> "vnd.android.cursor.dir/vnd.${SharesContract.AUTHORITY}.location"
            else -> "vnd.android.cursor.item/vnd.${SharesContract.AUTHORITY}.location"
        }
    }.getOrNull()

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val client = enforceCaller()
        return when (method) {
            SharesContract.METHOD_INFO -> {
                val on = enabled(client)
                bundleOf(
                    SharesContract.RESULT_OK to true,
                    SharesContract.RESULT_VERSION to SharesContract.VERSION,
                    SharesContract.RESULT_ENABLED to on,
                    // How many there are only when this app may see them.
                    SharesContract.RESULT_COUNT to if (on) locations().size else 0,
                    SharesContract.RESULT_FILES_VERSION_CODE to BuildConfig.VERSION_CODE,
                )
            }
            else -> bundleOf(
                SharesContract.RESULT_OK to false,
                SharesContract.RESULT_ERROR to SharesContract.ERROR_BAD_REQUEST,
                SharesContract.RESULT_MESSAGE to "Unknown method $method",
            )
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("Add shares in Files")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("Read-only")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("Read-only")
}
