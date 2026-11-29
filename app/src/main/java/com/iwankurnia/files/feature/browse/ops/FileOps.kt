package com.iwankurnia.files.feature.browse.ops

import android.content.Context
import android.content.IntentSender
import com.iwankurnia.files.core.model.Loc
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/*
 * CONTRACT (stub). feature.browse's ops owner implements the bodies; other features call these.
 * Keep the signatures; add, don't change.
 */

/** One running or just-finished operation, for progress bars and the notification. */
data class OpProgress(
    val id: Long,
    /** "Copying Wedding 2024.mp4 to phone", "Moving 3 items to Documents". */
    val title: String,
    val doneBytes: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long,
    val finished: Boolean = false,
    /** Plain-language error when it failed. */
    val error: String? = null,
)

/** What to do when a file with the same name already exists in the destination. */
enum class Resolution { REPLACE, KEEP_BOTH, SKIP }

/** A name that already exists at the destination. */
data class Clash(
    val source: Loc,
    val existing: Loc,
    val sourceSize: Long,
    val existingSize: Long,
    val sourceModified: Long,
    val existingModified: Long,
    /** True when the contents are byte-identical (then Skip is the obvious answer). */
    val sameContents: Boolean,
)

sealed interface TrashResult {
    data object Done : TrashResult
    /** Android wants the user to confirm (no MANAGE_MEDIA grant): launch it, then call [FileOps.trash] again is NOT needed. */
    data class NeedsConfirmation(val intentSender: IntentSender) : TrashResult
    data class Failed(val message: String) : TrashResult
}

object FileOps {
    private val _running = MutableStateFlow<List<OpProgress>>(emptyList())

    /** Running and recently finished operations, newest last. */
    val running: StateFlow<List<OpProgress>> get() = _running

    /** Bumps when files change (copy/move/delete/rename finished) so open listings reload. */
    val changes = MutableStateFlow(0L)

    fun cancel(id: Long) {}

    suspend fun rename(context: Context, loc: Loc, newName: String): Loc = TODO("ops owner")

    suspend fun newFolder(context: Context, parent: Loc, name: String): Loc = TODO("ops owner")

    /**
     * Local files go to Android's Trash (30 days) when Settings → Use Trash is on; network files and
     * the "off" setting delete for good (callers confirm first).
     */
    suspend fun trash(context: Context, locs: List<Loc>): TrashResult = TODO("ops owner")

    suspend fun deleteForever(context: Context, locs: List<Loc>): Unit = TODO("ops owner")

    /** Names in [sources] that already exist in [destDir]. */
    suspend fun findClashes(context: Context, sources: List<Loc>, destDir: Loc): List<Clash> = TODO("ops owner")

    /**
     * Starts a copy or move in FileOpService and returns its id. [resolutions] maps a source's
     * encoded Loc to what to do with its clash; [defaultResolution] covers the rest.
     */
    fun copyOrMove(
        context: Context,
        sources: List<Loc>,
        destDir: Loc,
        move: Boolean,
        resolutions: Map<String, Resolution> = emptyMap(),
        defaultResolution: Resolution = Resolution.KEEP_BOTH,
    ): Long = TODO("ops owner")
}
