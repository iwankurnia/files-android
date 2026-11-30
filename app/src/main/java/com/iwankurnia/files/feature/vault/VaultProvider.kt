package com.iwankurnia.files.feature.vault

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import androidx.core.os.BundleCompat
import com.iwankurnia.files.feature.browse.ops.FileOps
import com.iwankurnia.files.feature.vault.data.PinAdoption
import com.iwankurnia.files.feature.vault.data.VaultEntry
import com.iwankurnia.files.feature.vault.data.VaultException
import com.iwankurnia.files.feature.vault.data.VaultRandomReader
import com.iwankurnia.files.feature.vault.data.VaultStore
import java.io.FileNotFoundException
import java.io.IOException

/**
 * The shared vault's contract with Gallery. Full description in docs/VAULT_PROVIDER.md.
 */
object VaultContract {
    const val AUTHORITY = "com.iwankurnia.files.vault"
    const val PERMISSION = "com.iwankurnia.files.permission.VAULT"
    const val GALLERY_PACKAGE = "com.iwankurnia.gallery"

    /** Explicit intent action that opens Files' unlock screen and returns RESULT_OK once unlocked. */
    const val ACTION_UNLOCK_VAULT = "com.iwankurnia.files.action.UNLOCK_VAULT"

    const val PATH_ITEMS = "items"

    /** items/<id>/thumb: the item's encrypted-at-rest thumbnail, as a JPEG. */
    const val PATH_THUMB = "thumb"
    val ITEMS_URI: Uri = Uri.parse("content://$AUTHORITY/$PATH_ITEMS")
    fun itemUri(id: String): Uri = ITEMS_URI.buildUpon().appendPath(id).build()

    // Columns of "items".
    const val COL_ID = "id"
    const val COL_NAME = "name"
    const val COL_MIME = "mime"
    const val COL_SIZE = "size"
    const val COL_MODIFIED = "modified"
    const val COL_DATE_TAKEN = "date_taken"
    const val COL_WIDTH = "width"
    const val COL_HEIGHT = "height"
    const val COL_IS_VIDEO = "is_video"
    const val COL_ORIGINAL_PATH = "original_path"
    const val COL_RELATIVE_PATH = "relative_path"
    const val COL_DURATION_MS = "duration_ms"
    const val COL_ORIENTATION = "orientation"
    const val COL_KIND = "kind"
    const val COL_ADDED_AT = "added_at"
    const val COL_ADDED_BY = "added_by"
    val COLUMNS = arrayOf(
        COL_ID, COL_NAME, COL_MIME, COL_SIZE, COL_MODIFIED, COL_DATE_TAKEN, COL_WIDTH, COL_HEIGHT, COL_IS_VIDEO,
        COL_ORIGINAL_PATH, COL_RELATIVE_PATH, COL_DURATION_MS, COL_ORIENTATION, COL_KIND, COL_ADDED_AT, COL_ADDED_BY,
    )

    // call() methods.
    const val METHOD_UNLOCK_STATE = "unlock_state"
    const val METHOD_HAS_PIN = "has_pin"
    const val METHOD_ADOPT_PIN = "adopt_pin"
    const val METHOD_LOCK = "lock"
    const val METHOD_ADD = "add"
    const val METHOD_TAKE_OUT = "take_out"
    const val METHOD_REMOVE = "remove"

    // call() extras and results.
    const val EXTRA_FD = "fd"
    const val EXTRA_NAME = "name"
    const val EXTRA_MIME = "mime"
    const val EXTRA_MODIFIED = "modified"
    const val EXTRA_DATE_TAKEN = "date_taken"
    const val EXTRA_WIDTH = "width"
    const val EXTRA_HEIGHT = "height"
    const val EXTRA_IS_VIDEO = "is_video"
    const val EXTRA_DURATION_MS = "duration_ms"
    const val EXTRA_ORIENTATION = "orientation"
    const val EXTRA_ORIGINAL_PATH = "original_path"
    const val EXTRA_RELATIVE_PATH = "relative_path"
    /** add: the client's own key for the item ("gallery:<uuid>"), for idempotent retries. */
    const val EXTRA_CLIENT_KEY = "client_key"
    /** add: plaintext size the client expects (Long). */
    const val EXTRA_SIZE = "size"
    /** add: plaintext SHA-256 the client expects (lowercase hex String). */
    const val EXTRA_SHA256 = "sha256"
    /** adopt_pin: Gallery's PIN record parts. */
    const val EXTRA_SALT = "salt"
    const val EXTRA_HASH = "hash"
    const val EXTRA_ITERATIONS = "iterations"
    const val EXTRA_FINGERPRINT = "fingerprint"
    /** adopt_pin, optional: how many digits Gallery's PIN has (4–8), so Files' pad submits by itself at that length. */
    const val EXTRA_PIN_LENGTH = "pin_length"
    const val RESULT_OK = "ok"
    const val RESULT_ERROR = "error"
    const val RESULT_MESSAGE = "message"
    const val RESULT_ID = "id"
    const val RESULT_SIZE = "size"
    const val RESULT_SHA256 = "sha256"
    const val RESULT_EXISTING = "existing"
    const val RESULT_PATH = "path"
    const val RESULT_UNLOCKED = "unlocked"
    const val RESULT_HAS_PIN = "has_pin"

    // Error codes in RESULT_ERROR.
    const val ERROR_LOCKED = "locked"
    const val ERROR_NOT_FOUND = "not_found"
    const val ERROR_BAD_REQUEST = "bad_request"
    const val ERROR_NOT_ALLOWED = "not_allowed"
    const val ERROR_HAS_PIN = PinAdoption.REFUSED_HAS_PIN
    const val ERROR_NO_SPACE = VaultException.CODE_NO_SPACE
    const val ERROR_MISMATCH = VaultException.CODE_MISMATCH
    const val ERROR_KEY_CONFLICT = VaultException.CODE_KEY_CONFLICT
    const val ERROR_FAILED = "failed"

    const val LOCKED_MESSAGE = "Unlock the vault in Files first."
}

/**
 * Lets Gallery (same signing key) list, read, add, take out and remove vault items. Guarded by the
 * signature permission in the manifest and, as defence in depth, by a caller check on every entry
 * point (call() is not covered by the manifest permission at all). Everything but "unlock_state",
 * "has_pin", "adopt_pin" and "lock" is refused while the vault is locked.
 */
class VaultProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun ctx(): Context = context ?: throw IllegalStateException("No context")

    private fun store(): VaultStore = VaultModule.store(ctx())

    /**
     * Our own process, or Gallery holding the permission and signed with our key. Returns true
     * when the caller is Gallery (not our own process).
     */
    private fun enforceCaller(): Boolean {
        val uid = Binder.getCallingUid()
        if (uid == Process.myUid()) return false
        val c = ctx()
        if (c.checkCallingPermission(VaultContract.PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Needs ${VaultContract.PERMISSION}")
        }
        val pm = c.packageManager
        val packages = pm.getPackagesForUid(uid).orEmpty()
        if (VaultContract.GALLERY_PACKAGE !in packages) throw SecurityException("Only Gallery may use the Files vault")
        if (pm.checkSignatures(Process.myUid(), uid) != PackageManager.SIGNATURE_MATCH) {
            throw SecurityException("Gallery isn't signed with the same key as Files")
        }
        return true
    }

    private fun idOf(uri: Uri): String? {
        val segs = uri.pathSegments
        if (uri.authority != VaultContract.AUTHORITY || segs.isEmpty() || segs[0] != VaultContract.PATH_ITEMS) {
            throw IllegalArgumentException("Unknown uri $uri")
        }
        return when (segs.size) {
            1 -> null
            2 -> segs[1]
            else -> throw IllegalArgumentException("Unknown uri $uri")
        }
    }

    /** The id in items/<id>/thumb, or null for any other uri. */
    private fun thumbIdOf(uri: Uri): String? {
        val segs = uri.pathSegments
        return if (uri.authority == VaultContract.AUTHORITY && segs.size == 3 && segs[0] == VaultContract.PATH_ITEMS &&
            segs[2] == VaultContract.PATH_THUMB
        ) segs[1] else null
    }

    private fun requireOpen() {
        if (!VaultSession.isOpenForClient()) throw IllegalStateException(VaultContract.LOCKED_MESSAGE)
        VaultSession.touchClient()
    }

    // ---- query --------------------------------------------------------------------------------

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        enforceCaller()
        val id = idOf(uri)
        requireOpen()
        val store = store()
        store.ensureLoaded()
        if (store.state.value == VaultStore.State.UNAVAILABLE) throw IllegalStateException("The vault can't be opened just now. Try again in a moment.")
        val cols = projection?.filter { it in VaultContract.COLUMNS }?.toTypedArray()?.takeIf { it.isNotEmpty() } ?: VaultContract.COLUMNS
        val list = if (id == null) store.entries.value else listOfNotNull(store.entry(id))
        val cursor = MatrixCursor(cols, list.size)
        list.forEach { e -> cursor.addRow(cols.map { valueOf(e, it) }) }
        cursor.setNotificationUri(ctx().contentResolver, VaultContract.ITEMS_URI)
        return cursor
    }

    private fun valueOf(e: VaultEntry, column: String): Any? = when (column) {
        VaultContract.COL_ID -> e.id
        VaultContract.COL_NAME -> e.displayName
        VaultContract.COL_MIME -> e.mimeType
        VaultContract.COL_SIZE -> e.sizeBytes
        VaultContract.COL_MODIFIED -> e.modified
        VaultContract.COL_DATE_TAKEN -> e.dateTaken
        VaultContract.COL_WIDTH -> e.width
        VaultContract.COL_HEIGHT -> e.height
        VaultContract.COL_IS_VIDEO -> if (e.isVideo) 1 else 0
        VaultContract.COL_ORIGINAL_PATH -> e.originalPath
        VaultContract.COL_RELATIVE_PATH -> e.relativePath
        VaultContract.COL_DURATION_MS -> e.durationMs
        VaultContract.COL_ORIENTATION -> e.orientation
        VaultContract.COL_KIND -> e.fileKind.name
        VaultContract.COL_ADDED_AT -> e.hiddenAt
        VaultContract.COL_ADDED_BY -> e.addedBy
        else -> null
    }

    override fun getType(uri: Uri): String? = runCatching {
        // getType is not covered by the manifest permission: say nothing to anyone else.
        enforceCaller()
        if (thumbIdOf(uri) != null) return@runCatching if (VaultSession.isOpenForClient()) "image/jpeg" else null
        val id = idOf(uri) ?: return@runCatching "vnd.android.cursor.dir/vnd.${VaultContract.AUTHORITY}.item"
        if (!VaultSession.isOpenForClient()) return@runCatching null
        store().entry(id)?.mimeType
    }.getOrNull()

    // ---- content ------------------------------------------------------------------------------

    /**
     * Read-only plaintext of one item as a seekable descriptor (StorageManager proxy file
     * descriptor over the encrypted file), so Gallery's player can seek and nothing decrypted
     * touches the disk.
     */
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        enforceCaller()
        if (mode != "r") throw SecurityException("The vault is read-only over the provider; use call(\"add\").")
        thumbIdOf(uri)?.let { return openThumb(it) }
        val id = idOf(uri) ?: throw FileNotFoundException("No item in $uri")
        if (!VaultSession.isOpenForClient()) throw FileNotFoundException(VaultContract.LOCKED_MESSAGE)
        VaultSession.touchClient()
        val store = store()
        store.entry(id) ?: throw FileNotFoundException("That file isn't in the vault any more.")
        val reader = try {
            store.openRandom(id)
        } catch (e: Exception) {
            throw FileNotFoundException("Couldn't open that file: ${e.message}")
        }
        val thread = HandlerThread("vault-read-$id").apply { start() }
        return try {
            ctx().getSystemService(StorageManager::class.java)
                .openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, ProxyReader(reader, thread), Handler(thread.looper))
        } catch (e: Exception) {
            reader.close()
            thread.quitSafely()
            throw FileNotFoundException("Couldn't open that file: ${e.message}")
        }
    }

    /**
     * items/<id>/thumb: the item's stored thumbnail (JPEG, longest side 512 px, orientation
     * applied), decrypted in memory and handed over through a pipe; made and stored first if this
     * is the first ask. FileNotFoundException when the item has none (not a photo or video, or it
     * couldn't be decoded).
     */
    private fun openThumb(id: String): ParcelFileDescriptor {
        if (!VaultSession.isOpenForClient()) throw FileNotFoundException(VaultContract.LOCKED_MESSAGE)
        VaultSession.touchClient()
        val store = store()
        val entry = store.entry(id) ?: throw FileNotFoundException("That file isn't in the vault any more.")
        val jpeg = try {
            VaultThumbs.storedJpegBlocking(store, entry)
        } catch (e: Exception) {
            null
        } ?: throw FileNotFoundException("No thumbnail for that file.")
        val (read, write) = ParcelFileDescriptor.createReliablePipe()
        Thread({
            ParcelFileDescriptor.AutoCloseOutputStream(write).use { out ->
                runCatching { out.write(jpeg) }.onFailure { Log.w(TAG, "Thumbnail pipe for $id closed early") }
            }
        }, "vault-thumb-$id").start()
        return read
    }

    private class ProxyReader(private val reader: VaultRandomReader, private val thread: HandlerThread) : ProxyFileDescriptorCallback() {
        override fun onGetSize(): Long = reader.length

        override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
            if (!VaultSession.isOpenForClient()) throw ErrnoException("read", OsConstants.EACCES)
            VaultSession.touchClient()
            return try {
                reader.readFully(offset, data, 0, size)
            } catch (e: IOException) {
                Log.w(TAG, "Vault read failed", e)
                throw ErrnoException("read", OsConstants.EIO)
            } catch (e: java.security.GeneralSecurityException) {
                Log.w(TAG, "Vault read failed authentication", e)
                throw ErrnoException("read", OsConstants.EIO)
            }
        }

        override fun onRelease() {
            runCatching { reader.close() }
            thread.quitSafely()
        }
    }

    // ---- call ---------------------------------------------------------------------------------

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val fromGallery = enforceCaller()
        return when (method) {
            VaultContract.METHOD_UNLOCK_STATE -> ok {
                putBoolean(VaultContract.RESULT_UNLOCKED, VaultSession.isOpenForClient())
                putBoolean(VaultContract.RESULT_HAS_PIN, VaultSession.hasPinNow(ctx()))
            }
            VaultContract.METHOD_HAS_PIN -> ok { putBoolean(VaultContract.RESULT_HAS_PIN, VaultSession.hasPinNow(ctx())) }
            VaultContract.METHOD_ADOPT_PIN -> adoptPin(fromGallery, extras)
            VaultContract.METHOD_LOCK -> {
                VaultSession.lock()
                ok {}
            }
            VaultContract.METHOD_ADD, VaultContract.METHOD_TAKE_OUT, VaultContract.METHOD_REMOVE -> {
                if (!VaultSession.isOpenForClient()) return error(VaultContract.ERROR_LOCKED, VaultContract.LOCKED_MESSAGE)
                VaultSession.touchClient()
                try {
                    when (method) {
                        VaultContract.METHOD_ADD -> add(extras)
                        VaultContract.METHOD_TAKE_OUT -> takeOut(arg)
                        else -> remove(arg)
                    }
                } catch (e: VaultException) {
                    Log.w(TAG, "Vault $method refused: ${e.code}")
                    error(e.code, e.message ?: "That didn't work. Try again.").apply {
                        e.existingId?.let { putString(VaultContract.RESULT_ID, it) }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Vault $method failed", e)
                    error(VaultContract.ERROR_FAILED, e.message ?: "That didn't work. Try again.")
                } finally {
                    VaultSession.touchClient()
                }
            }
            else -> error(VaultContract.ERROR_BAD_REQUEST, "Unknown method $method")
        }
    }

    private fun add(extras: Bundle?): Bundle {
        val b = extras ?: return error(VaultContract.ERROR_BAD_REQUEST, "Missing extras")
        val pfd = BundleCompat.getParcelable(b, VaultContract.EXTRA_FD, ParcelFileDescriptor::class.java)
            ?: return error(VaultContract.ERROR_BAD_REQUEST, "Missing ${VaultContract.EXTRA_FD}")
        val name = b.getString(VaultContract.EXTRA_NAME).orEmpty()
        if (name.isBlank()) {
            pfd.close()
            return error(VaultContract.ERROR_BAD_REQUEST, "Missing ${VaultContract.EXTRA_NAME}")
        }
        // Expected size: what the client says, else the descriptor's own size when it is a real file.
        val expectedSize = if (b.containsKey(VaultContract.EXTRA_SIZE)) {
            b.getLong(VaultContract.EXTRA_SIZE, -1L).takeIf { it >= 0 }
        } else {
            pfd.statSize.takeIf { it >= 0 }
        }
        val meta = VaultStore.Incoming(
            name = name,
            mime = b.getString(VaultContract.EXTRA_MIME).orEmpty(),
            modified = b.getLong(VaultContract.EXTRA_MODIFIED),
            dateTaken = b.getLong(VaultContract.EXTRA_DATE_TAKEN),
            width = b.getInt(VaultContract.EXTRA_WIDTH),
            height = b.getInt(VaultContract.EXTRA_HEIGHT),
            isVideo = b.getBoolean(VaultContract.EXTRA_IS_VIDEO),
            durationMs = b.getLong(VaultContract.EXTRA_DURATION_MS),
            orientation = b.getInt(VaultContract.EXTRA_ORIENTATION),
            originalPath = b.getString(VaultContract.EXTRA_ORIGINAL_PATH).orEmpty(),
            relativePath = b.getString(VaultContract.EXTRA_RELATIVE_PATH).orEmpty(),
            addedBy = VaultEntry.ADDED_BY_GALLERY,
            clientKey = b.getString(VaultContract.EXTRA_CLIENT_KEY).orEmpty(),
            expectedSize = expectedSize,
            expectedSha256 = b.getString(VaultContract.EXTRA_SHA256),
        )
        // Synchronous and streaming: constant memory, returns once the item is written, read back and recorded.
        val result = ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            store().addStream(input, meta) { VaultSession.touchClient() }
        }
        // Gallery deletes its original next: open listings and the duplicates scan look again.
        if (!result.existing) FileOps.notifyChanged()
        return ok {
            putString(VaultContract.RESULT_ID, result.entry.id)
            putLong(VaultContract.RESULT_SIZE, result.entry.sizeBytes)
            putString(VaultContract.RESULT_SHA256, result.entry.sha256)
            putBoolean(VaultContract.RESULT_EXISTING, result.existing)
        }
    }

    /**
     * Gallery's first move: Files takes Gallery's PIN record when it has none yet. Only Gallery
     * may ask (not even Files' own process), and the vault stays locked afterwards.
     */
    private fun adoptPin(fromGallery: Boolean, extras: Bundle?): Bundle {
        if (!fromGallery) return error(VaultContract.ERROR_NOT_ALLOWED, "Only Gallery can hand over its PIN.")
        val b = extras ?: return error(VaultContract.ERROR_BAD_REQUEST, "Missing extras")
        val iterations = b.getInt(VaultContract.EXTRA_ITERATIONS, 0)
        val fingerprint = if (b.containsKey(VaultContract.EXTRA_FINGERPRINT)) b.getBoolean(VaultContract.EXTRA_FINGERPRINT) else null
        return when (
            val outcome = VaultSession.adoptPin(
                ctx(),
                salt = b.getByteArray(VaultContract.EXTRA_SALT),
                hash = b.getByteArray(VaultContract.EXTRA_HASH),
                iterations = iterations,
                fingerprint = fingerprint,
                pinLength = if (b.containsKey(VaultContract.EXTRA_PIN_LENGTH)) b.getInt(VaultContract.EXTRA_PIN_LENGTH) else null,
            )
        ) {
            is PinAdoption.Outcome.Adopt -> ok { putBoolean(VaultContract.RESULT_HAS_PIN, true) }
            is PinAdoption.Outcome.Refused -> error(outcome.code, outcome.message)
        }
    }

    private fun takeOut(id: String?): Bundle {
        if (id.isNullOrBlank()) return error(VaultContract.ERROR_BAD_REQUEST, "Missing id")
        val store = store()
        store.entry(id) ?: return error(VaultContract.ERROR_NOT_FOUND, "That file isn't in the vault any more.")
        val file = store.takeOut(id) { VaultSession.touchClient() }
        FileOps.notifyChanged()
        return ok { putString(VaultContract.RESULT_PATH, file.absolutePath) }
    }

    private fun remove(id: String?): Bundle {
        if (id.isNullOrBlank()) return error(VaultContract.ERROR_BAD_REQUEST, "Missing id")
        if (!store().remove(id)) return error(VaultContract.ERROR_NOT_FOUND, "That file isn't in the vault any more.")
        return ok {}
    }

    private inline fun ok(fill: Bundle.() -> Unit): Bundle = Bundle().apply {
        putBoolean(VaultContract.RESULT_OK, true)
        fill()
    }

    private fun error(code: String, message: String): Bundle = Bundle().apply {
        putBoolean(VaultContract.RESULT_OK, false)
        putString(VaultContract.RESULT_ERROR, code)
        putString(VaultContract.RESULT_MESSAGE, message)
    }

    // ---- not supported --------------------------------------------------------------------------

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("Use call(\"add\")")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("The vault's items can't be edited")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Use call(\"remove\")")

    private companion object {
        const val TAG = "FilesVaultProvider"
    }
}
