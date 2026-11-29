package com.iwankurnia.files.feature.browse.data

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.feature.browse.search.ContentText
import com.iwankurnia.files.feature.browse.search.SearchFilters
import com.iwankurnia.files.feature.browse.search.SizeFilter
import com.iwankurnia.files.feature.browse.search.TimeFilter
import com.iwankurnia.files.feature.browse.search.TypeFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * MediaStore.Files queries for Home, categories and search. With "All files access" MediaStore
 * indexes every file on shared storage (not only media), on every mounted volume, which is far
 * faster than walking the disk. Every call runs on Dispatchers.IO and returns empty on failure.
 */
object MediaQueries {
    private const val TAG = "MediaQueries"

    private val FILES: Uri get() = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

    private const val ID = MediaStore.MediaColumns._ID

    @Suppress("DEPRECATION")
    private const val DATA = MediaStore.MediaColumns.DATA
    private const val NAME = MediaStore.MediaColumns.DISPLAY_NAME
    private const val SIZE = MediaStore.MediaColumns.SIZE
    private const val MODIFIED = MediaStore.MediaColumns.DATE_MODIFIED
    private const val ADDED = MediaStore.MediaColumns.DATE_ADDED
    private const val MIME = MediaStore.MediaColumns.MIME_TYPE

    /** Hidden files and folders (".thumbnails", ".trashed-…", ".nomedia" trees) and app-private dirs. */
    private const val NOT_HIDDEN =
        "$DATA NOT LIKE '%/.%' AND $DATA NOT LIKE '%/Android/data/%' AND $DATA NOT LIKE '%/Android/obb/%'"

    /** Folders are indexed with no MIME type. */
    private const val FILES_ONLY = "$MIME IS NOT NULL"

    private val PROJECTION = arrayOf(DATA, NAME, SIZE, MODIFIED, MIME)

    data class HomeStats(
        /** Files per Home category, every volume. */
        val counts: Map<Category, Int>,
        /** Bytes of images, videos, APKs and audio on internal storage (for the storage bar). */
        val internalBytes: Map<FileKind, Long>,
    )

    /** The newest files anywhere on shared storage: no folders, nothing hidden. */
    suspend fun recent(context: Context, limit: Int = 20): List<FileEntry> = withContext(Dispatchers.IO) {
        query(context, PROJECTION, "$NOT_HIDDEN AND $FILES_ONLY", emptyArray(), MODIFIED, limit = limit).entries()
    }

    /** Every file in [category], newest first. */
    suspend fun category(context: Context, category: Category): List<FileEntry> = withContext(Dispatchers.IO) {
        if (category == Category.RECENT) return@withContext recent(context, 300)
        val sel = "$NOT_HIDDEN AND $FILES_ONLY AND ${extensionClause(NAME, category.extensions)}"
        query(context, PROJECTION, sel, emptyArray(), MODIFIED).entries().filter { category.matches(it.name) }
    }

    /** Category counts and the internal-storage split, in one pass over the matching rows. */
    suspend fun homeStats(context: Context, internalRoot: String): HomeStats = withContext(Dispatchers.IO) {
        val all = Category.entries.filter { it != Category.RECENT }
        val sel = "$NOT_HIDDEN AND $FILES_ONLY AND ${extensionClause(NAME, all.flatMap { it.extensions })}"
        val counts = all.associateWith { 0 }.toMutableMap()
        val bytes = mutableMapOf(FileKind.IMAGE to 0L, FileKind.VIDEO to 0L, FileKind.APK to 0L, FileKind.AUDIO to 0L)
        val prefix = internalRoot.trimEnd('/') + "/"
        query(context, arrayOf(DATA, NAME, SIZE), sel, emptyArray(), null)?.use { c ->
            val iData = c.getColumnIndex(DATA)
            val iName = c.getColumnIndex(NAME)
            val iSize = c.getColumnIndex(SIZE)
            while (c.moveToNext()) {
                val path = c.getStringOrNull(iData) ?: continue
                val name = c.getStringOrNull(iName)?.ifEmpty { null } ?: path.substringAfterLast('/')
                val cat = Category.of(name) ?: continue
                counts[cat] = (counts[cat] ?: 0) + 1
                if (path.startsWith(prefix)) {
                    val kind = FileKind.of(name)
                    if (kind in bytes) bytes[kind] = (bytes[kind] ?: 0) + c.getLongOrZero(iSize)
                }
            }
        }
        HomeStats(counts, bytes)
    }

    /** Items in Android's Trash (MediaStore's trashed rows). */
    suspend fun trashCount(context: Context): Int = withContext(Dispatchers.IO) {
        val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY) }
        runCatching { context.contentResolver.query(FILES, arrayOf(ID), args, null)?.use { it.count } }
            .onFailure { Log.w(TAG, "trash count", it) }.getOrNull() ?: 0
    }

    /** When MediaStore first saw a file (Details → Added), epoch millis, or null. */
    suspend fun dateAdded(context: Context, path: String): Long? = withContext(Dispatchers.IO) {
        query(context, arrayOf(ADDED), "$DATA = ?", arrayOf(path), null, limit = 1)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0).takeIf { it > 0 }?.times(1000) else null
        }
    }

    /**
     * Files and folders whose name contains [query] (blank = filters only), within [roots] (volume
     * paths; empty = every volume), newest first. Folders get their item count.
     */
    suspend fun searchNames(
        context: Context,
        query: String,
        filters: SearchFilters,
        roots: List<String>,
        showHidden: Boolean,
        now: Long,
        limit: Int = 300,
    ): List<FileEntry> = withContext(Dispatchers.IO) {
        val parts = mutableListOf<String>()
        val args = mutableListOf<String>()
        val q = query.trim()
        if (q.isNotEmpty()) {
            parts += "$NAME LIKE ? ESCAPE '\\'"
            args += "%${escapeLike(q)}%"
        }
        if (!showHidden) parts += NOT_HIDDEN
        addFilterClauses(filters, roots, now, parts, args)
        val c = query(context, PROJECTION, parts.joinToString(" AND ").ifEmpty { "1" }, args.toTypedArray(), MODIFIED, limit = limit)
        c.entries(withFolders = true).filter { filters.matches(it, now) }
    }

    /**
     * Files worth reading for "Search inside files too": text (≤ 5 MB), Office/OpenDocument and,
     * on Android 15+, PDFs (≤ 100 MB), newest first, narrowed by the filters.
     */
    suspend fun contentCandidates(
        context: Context,
        filters: SearchFilters,
        roots: List<String>,
        showHidden: Boolean,
        now: Long,
        limit: Int = 3000,
    ): List<FileEntry> = withContext(Dispatchers.IO) {
        if (filters.type != TypeFilter.ANY && filters.type != TypeFilter.DOCUMENTS) return@withContext emptyList()
        val exts = KindExtensions.TEXT + KindExtensions.OFFICE_XML + if (ContentText.pdfSupported) KindExtensions.PDF else emptyList()
        val parts = mutableListOf(FILES_ONLY, extensionClause(NAME, exts), "$SIZE <= ${ContentText.MAX_DOC_BYTES}")
        val args = mutableListOf<String>()
        if (!showHidden) parts += NOT_HIDDEN
        addFilterClauses(filters, roots, now, parts, args)
        query(context, PROJECTION, parts.joinToString(" AND "), args.toTypedArray(), MODIFIED, limit = limit).entries()
            .filter { filters.matches(it, now) }
            .filter { it.kind != FileKind.TEXT || it.size <= ContentText.MAX_TEXT_BYTES }
    }

    private fun addFilterClauses(filters: SearchFilters, roots: List<String>, now: Long, parts: MutableList<String>, args: MutableList<String>) {
        when (filters.type) {
            TypeFilter.ANY -> Unit
            TypeFilter.FOLDERS -> parts += "$MIME IS NULL"
            else -> {
                parts += FILES_ONLY
                parts += extensionClause(NAME, filters.type.extensions)
            }
        }
        if (filters.time != TimeFilter.ANY) {
            parts += "$MODIFIED >= ?"
            args += (filters.time.since(now) / 1000).toString()
        }
        if (filters.size != SizeFilter.ANY) {
            parts += FILES_ONLY
            parts += "$SIZE > ?"
            args += filters.size.minBytes.toString()
        }
        if (roots.isNotEmpty()) {
            parts += roots.joinToString(" OR ", "(", ")") { "$DATA LIKE ? ESCAPE '\\'" }
            roots.forEach { args += escapeLike(it.trimEnd('/')) + "/%" }
        }
    }

    private fun query(
        context: Context,
        projection: Array<String>,
        selection: String,
        args: Array<String>,
        sortDescBy: String?,
        limit: Int? = null,
    ): Cursor? {
        val bundle = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
            if (args.isNotEmpty()) putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
            if (sortDescBy != null) {
                putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(sortDescBy))
                putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            }
            if (limit != null) putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
        }
        return try {
            context.contentResolver.query(FILES, projection, bundle, null)
        } catch (e: Exception) {
            Log.w(TAG, "query failed: $selection", e)
            null
        }
    }

    /** Rows of PROJECTION as entries. Folders (no MIME type) are skipped unless [withFolders]. */
    private fun Cursor?.entries(withFolders: Boolean = false): List<FileEntry> {
        val c = this ?: return emptyList()
        return c.use {
            val iData = c.getColumnIndex(DATA)
            val iName = c.getColumnIndex(NAME)
            val iSize = c.getColumnIndex(SIZE)
            val iMod = c.getColumnIndex(MODIFIED)
            val iMime = c.getColumnIndex(MIME)
            buildList {
                while (c.moveToNext()) {
                    val path = c.getStringOrNull(iData) ?: continue
                    val name = c.getStringOrNull(iName)?.ifEmpty { null } ?: path.trimEnd('/').substringAfterLast('/')
                    val noMime = iMime < 0 || c.isNull(iMime)
                    val isDir = noMime && File(path).isDirectory
                    if (isDir && !withFolders) continue
                    add(
                        FileEntry(
                            loc = LocalLoc(path),
                            name = name,
                            isDir = isDir,
                            size = if (isDir) 0 else c.getLongOrZero(iSize),
                            modified = c.getLongOrZero(iMod) * 1000,
                            childCount = if (isDir) File(path).list()?.size else null,
                        ),
                    )
                }
            }
        }
    }

    private fun Cursor.getStringOrNull(i: Int): String? = if (i < 0 || isNull(i)) null else getString(i)

    private fun Cursor.getLongOrZero(i: Int): Long = if (i < 0 || isNull(i)) 0 else getLong(i)
}
