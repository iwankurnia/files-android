package com.iwankurnia.files.feature.browse.ops

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.iwankurnia.files.core.data.Sources
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.ui.PILL_HEIGHT
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.core.ui.ThinBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Shared dialogs owned by feature.browse ops; Browse, Details and Select show them.
 * Keep the signatures.
 */

/** Asks for a new name; calls FileOps.rename; [onDone] gets the new Loc. */
@Composable
fun RenameDialog(loc: Loc, onDismiss: () -> Unit, onDone: (Loc) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val original = loc.name
    var value by rememberSaveable(loc, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(original, TextRange(0, NameRules.selectionEnd(original, isDir = false))))
    }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    // A folder's whole name is selected (no extension to keep).
    LaunchedEffect(loc) {
        val isDir = withContext(Dispatchers.IO) { runCatching { Sources.of(loc).stat(loc.path)?.isDir }.getOrNull() }
        if (isDir == true && value.text == original) value = value.copy(selection = TextRange(0, original.length))
    }
    val submit: () -> Unit = submit@{
        if (busy) return@submit
        NameRules.problem(value.text)?.let { error = it; return@submit }
        busy = true
        scope.launch {
            try {
                onDone(FileOps.rename(context, loc, value.text))
            } catch (e: Exception) {
                error = e.message ?: "Couldn't rename it. Try again."
                busy = false
            }
        }
    }
    OpDialog(title = "Rename", onDismiss = { if (!busy) onDismiss() }) {
        NameField(value, { value = it; error = null }, error, placeholder = "Name", onSubmit = submit)
        DialogButtons(
            confirm = "Rename", style = PillStyle.ACCENT, enabled = !busy && value.text.isNotBlank(),
            onDismiss = { if (!busy) onDismiss() }, onConfirm = submit,
        )
    }
}

/** Asks for a folder name in [parent]; calls FileOps.newFolder; [onDone] gets the new folder. */
@Composable
fun NewFolderDialog(parent: Loc, onDismiss: () -> Unit, onDone: (Loc) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var value by rememberSaveable(parent, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue("")) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val submit: () -> Unit = submit@{
        if (busy) return@submit
        NameRules.problem(value.text)?.let { error = it; return@submit }
        busy = true
        scope.launch {
            try {
                onDone(FileOps.newFolder(context, parent, value.text))
            } catch (e: Exception) {
                error = e.message ?: "Couldn't create the folder. Try again."
                busy = false
            }
        }
    }
    OpDialog(title = "New folder", onDismiss = { if (!busy) onDismiss() }) {
        NameField(value, { value = it; error = null }, error, placeholder = "Folder name", onSubmit = submit)
        DialogButtons(
            confirm = "Create", style = PillStyle.ACCENT, enabled = !busy && value.text.isNotBlank(),
            onDismiss = { if (!busy) onDismiss() }, onConfirm = submit,
        )
    }
}

/** Confirms a permanent delete ("Delete 3 items for good? This can't be undone."). */
@Composable
fun ConfirmDeleteDialog(count: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val what = if (count == 1) "1 item" else "$count items"
    OpDialog(title = "Delete $what for good?", onDismiss = onDismiss) {
        Text("This can't be undone.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        DialogButtons(confirm = "Delete", style = PillStyle.DANGER, enabled = true, onDismiss = onDismiss, onConfirm = onConfirm)
    }
}

/**
 * The progress card above the bottom bar for the newest running operation (Browse and Home show it).
 * It fills the width it is given (the design leaves 12 dp at each side) and takes no space when
 * nothing is running.
 */
@Composable
fun OpProgressCard() = OpProgressCard(Modifier)

/** [OpProgressCard] with a modifier for placement. */
@Composable
fun OpProgressCard(modifier: Modifier) {
    val ops by FileOps.running.collectAsState()
    val current = pickShown(ops)
    var last by remember { mutableStateOf<OpProgress?>(null) }
    if (current != null) last = current
    AnimatedVisibility(
        visible = current != null,
        modifier = modifier,
        enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
        exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom),
    ) {
        last?.let { ProgressCardContent(it) }
    }
}

/** Newest running one first, then the newest waiting one, then the newest finished (Done or an error). */
internal fun pickShown(ops: List<OpProgress>): OpProgress? =
    ops.lastOrNull { !it.finished && !FileOps.isWaiting(it.id) }
        ?: ops.lastOrNull { !it.finished }
        ?: ops.lastOrNull { it.finished }

@Composable
private fun ProgressCardContent(p: OpProgress) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(26.dp)
    val small = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontFeatureSettings = "tnum", color = cs.onPrimaryContainer)
    Row(
        Modifier
            .fillMaxWidth()
            .shadow(8.dp, shape, clip = false)
            .clip(shape)
            .background(cs.primaryContainer)
            .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(
                p.title, color = cs.onPrimaryContainer, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            when {
                p.error != null -> Text(p.error, style = small, maxLines = 4, overflow = TextOverflow.Ellipsis)
                p.finished -> Text("Done", style = small)
                else -> {
                    val fraction = if (p.totalBytes > 0) p.doneBytes.toFloat() / p.totalBytes else 0f
                    ThinBar(fraction, color = cs.primary, track = cs.surface, height = 6.dp)
                    val line = if (FileOps.isWaiting(p.id)) "Waiting for the other one to finish" else ProgressText.line(p)
                    Text(line, style = small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        when {
            p.error != null -> CardPill("Dismiss") { FileOps.dismiss(p.id) }
            !p.finished -> CardPill("Cancel") { FileOps.cancel(p.id) }
        }
    }
}

/** The card's own pill: the page colour on the accent container, as in the design. */
@Composable
private fun CardPill(text: String, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = CircleShape, color = cs.surface, contentColor = cs.onSurface, modifier = Modifier.heightIn(min = PILL_HEIGHT)) {
        Box(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
            Text(text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

// ---- dialog building blocks (ops package only) ----

/** A 28 dp rounded dialog with a title; [content] adds the body and the pill buttons. */
@Composable
internal fun OpDialog(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(title, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
                content()
            }
        }
    }
}

/** "Cancel" and the dialog's action, as two pills; the action takes the rest of the row. */
@Composable
internal fun DialogButtons(
    confirm: String,
    style: PillStyle,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    dismiss: String = "Cancel",
) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PillButton(dismiss, onDismiss, style = PillStyle.TONAL)
        PillButton(confirm, onConfirm, style = style, enabled = enabled, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun NameField(
    value: TextFieldValue,
    onChange: (TextFieldValue) -> Unit,
    error: String?,
    placeholder: String,
    onSubmit: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
        singleLine = true,
        isError = error != null,
        placeholder = { Text(placeholder) },
        supportingText = error?.let { { Text(it) } },
        shape = RoundedCornerShape(18.dp),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onSubmit() }),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
        ),
    )
}
