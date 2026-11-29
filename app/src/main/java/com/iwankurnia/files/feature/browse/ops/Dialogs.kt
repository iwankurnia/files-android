package com.iwankurnia.files.feature.browse.ops

import androidx.compose.runtime.Composable
import com.iwankurnia.files.core.model.Loc

/*
 * CONTRACT (stub). Shared dialogs owned by feature.browse ops; Browse, Details and Select show them.
 * Keep the signatures.
 */

/** Asks for a new name; calls FileOps.rename; [onDone] gets the new Loc. */
@Composable
fun RenameDialog(loc: Loc, onDismiss: () -> Unit, onDone: (Loc) -> Unit) {
}

/** Asks for a folder name in [parent]; calls FileOps.newFolder; [onDone] gets the new folder. */
@Composable
fun NewFolderDialog(parent: Loc, onDismiss: () -> Unit, onDone: (Loc) -> Unit) {
}

/** Confirms a permanent delete ("Delete 3 items for good? This can't be undone."). */
@Composable
fun ConfirmDeleteDialog(count: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) {
}

/** The progress card above the bottom bar for the newest running operation (Browse and Home show it). */
@Composable
fun OpProgressCard() {
}
