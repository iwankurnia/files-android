package com.iwankurnia.files.feature.viewer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.IntentSender
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.navigation.NavController
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.ui.BackButton
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.core.ui.ThinBar
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.feature.browse.ops.ConfirmDeleteDialog
import com.iwankurnia.files.feature.browse.ops.FileOps
import com.iwankurnia.files.feature.browse.ops.TrashResult
import com.iwankurnia.files.nav.Opener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/*
 * Pieces every viewer shares: the "copying to the phone" card, plain error screens, the glass
 * colour of floating bars, and the Trash flow (same rules as Select).
 */

/** The current text style with tabular figures, so counters and times don't jiggle. */
internal val tnum: TextStyle
    @Composable get() = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")

/** The translucent surface floating bars and circles use over pages and photos. */
@Composable
fun glass(): Color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f)

/** Progress while a network file is copied to the phone before it opens. */
@Composable
fun FetchingCard(name: String, done: Long, total: Long, modifier: Modifier = Modifier, onCancel: (() -> Unit)? = null) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(26.dp))
            .background(cs.primaryContainer)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Copying $name to the phone first", color = cs.onPrimaryContainer, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        ThinBar(if (total > 0) done.toFloat() / total else 0f, color = cs.primary, track = cs.surface, height = 6.dp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (total > 0) "${formatBytes(done)} of ${formatBytes(total)}" else formatBytes(done),
                color = cs.onPrimaryContainer, fontSize = 12.sp, modifier = Modifier.weight(1f),
            )
            if (onCancel != null) PillButton("Cancel", onCancel)
        }
    }
}

/** A whole-screen message with a back button: errors, locked files, unsupported formats. */
@Composable
fun ViewerMessage(nav: NavController, title: String, text: String, openElsewhere: Loc? = null) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(cs.surface)) {
        BackButton(onClick = dropUnlessResumed { nav.popBackStack() }, modifier = Modifier.statusBarsPadding().padding(12.dp))
        Column(
            Modifier.align(Alignment.Center).padding(horizontal = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall, color = cs.onSurface, textAlign = TextAlign.Center)
            Text(text, style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
            if (openElsewhere is LocalLoc) {
                PillButton("Open in another app", { Opener.openWithOtherApp(context, openElsewhere) }, style = PillStyle.ACCENT, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}

/** Centred "Copying to the phone" screen for viewers that need the whole file first. */
@Composable
fun FetchingScreen(nav: NavController, name: String, done: Long, total: Long) {
    val cs = MaterialTheme.colorScheme
    val back = dropUnlessResumed { nav.popBackStack() }
    Box(Modifier.fillMaxSize().background(cs.surface)) {
        BackButton(onClick = back, modifier = Modifier.statusBarsPadding().padding(12.dp))
        FetchingCard(name, done, total, Modifier.align(Alignment.Center).padding(horizontal = 16.dp), onCancel = back)
    }
}

/** The round buttons and title pill over photos, pages and videos: the same size as Gallery's. */
internal val ViewerButton = 52.dp

/** The title pill is a little taller than the buttons (Gallery: 56 dp, was 48). */
internal val ViewerTitlePill = 56.dp

/**
 * The name and one line of detail over a photo, page or video. Same shape and tone as Gallery's
 * viewer title pill: the size of its text (it sits next to Back and never stretches to fill the
 * row), in the round buttons' colour so it reads over any picture, and it grows with the phone's
 * font size instead of squeezing two lines into a fixed height.
 */
@Composable
fun TitlePill(title: String, subtitle: String?, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier
            .heightIn(min = ViewerTitlePill)
            .clip(CircleShape)
            .background(glass())
            .padding(horizontal = 22.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        // A long name keeps both ends, so the extension still shows: "b331cd19-c2d7…41a.jpg".
        Text(
            title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = cs.onSurface,
            maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
        )
        if (!subtitle.isNullOrEmpty()) {
            Text(
                subtitle, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = cs.onSurface.copy(alpha = 0.78f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A small pill label (page counter, status). */
@Composable
fun LabelPill(text: String, modifier: Modifier = Modifier, accent: Boolean = true) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier
            .heightIn(min = ViewerButton)
            .clip(CircleShape)
            .background(if (accent) cs.primaryContainer else glass())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, color = if (accent) cs.onPrimaryContainer else cs.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Bold,
            maxLines = 1, style = tnum,
        )
    }
}

/** Launches a system confirmation (Trash, delete); [onResult] gets true when the person agreed. */
@Composable
fun rememberSystemConfirm(onResult: (ok: Boolean) -> Unit): (IntentSender) -> Unit {
    val current by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        current(r.resultCode == Activity.RESULT_OK)
    }
    return remember(launcher) {
        { sender ->
            try {
                launcher.launch(IntentSenderRequest.Builder(sender).build())
            } catch (_: Exception) {
                current(false)
            }
        }
    }
}

/**
 * Trash with Select's rules: Android's Trash when it can take the items, else a confirmed
 * permanent delete (network files, Trash off, files Android won't index). [onDone] runs once
 * they are gone; [onKept] when the person backs out or it fails.
 */
@Composable
fun rememberTrashFlow(onDone: (List<Loc>) -> Unit, onKept: () -> Unit = {}): (List<Loc>) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val done by rememberUpdatedState(onDone)
    val kept by rememberUpdatedState(onKept)
    var awaitingSystem by remember { mutableStateOf<List<Loc>?>(null) }
    var confirmDelete by remember { mutableStateOf<List<Loc>?>(null) }
    val launchSystem = rememberSystemConfirm { ok ->
        val items = awaitingSystem
        awaitingSystem = null
        if (ok && items != null) {
            FileOps.notifyChanged()
            done(items)
        } else {
            kept()
        }
    }
    confirmDelete?.let { items ->
        ConfirmDeleteDialog(items.size, onDismiss = { confirmDelete = null; kept() }, onConfirm = {
            confirmDelete = null
            scope.launch {
                try {
                    FileOps.deleteForever(context, items)
                    done(items)
                } catch (e: Exception) {
                    Toast.makeText(context, e.message ?: "Couldn't delete it.", Toast.LENGTH_LONG).show()
                    kept()
                }
            }
        })
    }
    return remember(scope) {
        { items ->
            scope.launch {
                if (!FileOps.canTrash(context, items)) {
                    val why = when {
                        items.any { it !is LocalLoc } -> "Network files can't go to Trash."
                        withContext(Dispatchers.IO) { items.any { File(it.path).isDirectory } } -> "Folders can't go to Android's Trash."
                        else -> null
                    }
                    if (why != null) Toast.makeText(context, why, Toast.LENGTH_SHORT).show()
                    confirmDelete = items
                    return@launch
                }
                when (val r = FileOps.trash(context, items)) {
                    TrashResult.Done -> done(items)
                    is TrashResult.NeedsConfirmation -> {
                        awaitingSystem = items
                        launchSystem(r.intentSender)
                    }
                    is TrashResult.Failed -> {
                        Toast.makeText(context, r.message, Toast.LENGTH_LONG).show()
                        confirmDelete = items
                    }
                }
            }
        }
    }
}

/** The Activity behind a Compose context. */
fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}
