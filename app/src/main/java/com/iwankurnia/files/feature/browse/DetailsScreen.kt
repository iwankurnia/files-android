package com.iwankurnia.files.feature.browse

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.iwankurnia.files.core.data.AppSettings
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.encode
import com.iwankurnia.files.core.ui.FileIcon
import com.iwankurnia.files.core.ui.Group
import com.iwankurnia.files.core.ui.LocalIsDark
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.core.ui.ThinBar
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.formatCount
import com.iwankurnia.files.core.ui.formatDateTime
import com.iwankurnia.files.core.ui.itemsLabel
import com.iwankurnia.files.feature.browse.ops.ConfirmDeleteDialog
import com.iwankurnia.files.feature.browse.ops.FileOps
import com.iwankurnia.files.feature.browse.ops.RenameDialog
import com.iwankurnia.files.feature.browse.ops.TrashResult
import com.iwankurnia.files.nav.BrowseRoute
import com.iwankurnia.files.nav.Opener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Details of a file or folder (Details.dc.html): a sheet over a dim background. Tap the dim area or
 * go back to close. DetailsRoute is a full destination, so the screen behind is not drawn.
 */
@Composable
fun DetailsScreen(nav: NavController, loc: String) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: DetailsViewModel = viewModel(key = "details:$loc") { DetailsViewModel(app, loc) }
    val settings by SettingsStore.flow(context).collectAsStateWithLifecycle(initialValue = AppSettings())
    val scope = rememberCoroutineScope()
    var renaming by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val trashLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            FileOps.changes.update { it + 1 }
            nav.popBackStack()
        }
    }

    val cs = MaterialTheme.colorScheme
    val dark = LocalIsDark.current
    val sheet = if (dark) cs.surfaceContainerHigh else cs.surfaceContainerLowest
    val l = vm.loc
    val e = vm.entry
    val close = dropUnlessResumed { nav.popBackStack() }

    fun deleteForever(target: Loc) {
        scope.launch {
            busy = true
            try {
                FileOps.deleteForever(context, listOf(target))
                nav.popBackStack()
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                Toast.makeText(context, ex.message ?: "Couldn't delete it. Try again.", Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
        }
    }

    fun moveToTrash(target: Loc) {
        scope.launch {
            busy = true
            val r = try {
                FileOps.trash(context, listOf(target))
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                TrashResult.Failed(ex.message ?: "Couldn't move it to the Trash. Try again.")
            } finally {
                busy = false
            }
            when (r) {
                TrashResult.Done -> nav.popBackStack()
                is TrashResult.NeedsConfirmation -> trashLauncher.launch(IntentSenderRequest.Builder(r.intentSender).build())
                is TrashResult.Failed -> Toast.makeText(context, r.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    Box(Modifier.fillMaxSize().background(cs.surface)) {
        Box(
            Modifier
                .fillMaxSize()
                .background(cs.scrim.copy(alpha = if (dark) 0.6f else 0.4f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = "Close details",
                    onClick = close,
                ),
        )
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(top = 48.dp)
                .navigationBarsPadding()
                .padding(8.dp)
                .clip(RoundedCornerShape(34.dp))
                .background(sheet)
                .verticalScroll(rememberScrollState())
                .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).width(36.dp).height(4.dp).clip(CircleShape).background(cs.outline.copy(alpha = 0.6f)))
            when {
                l == null -> ErrorState(vm.error ?: "This file can't be found.", onRetry = null)
                e == null && !vm.loading -> ErrorState(vm.error ?: "This file can't be found.", onRetry = vm::load)
                e == null -> LoadingState()
                else -> {
                    DetailsHeader(e, vm)
                    QuickActions(
                        e, l,
                        onOpen = { Opener.open(nav, context, e, settings.builtInViewers) },
                        onShare = { Opener.share(context, listOf(l)) },
                        onRename = { renaming = true },
                        onVault = { Opener.toVault(nav, listOf(l)) },
                        onOpenWith = { (l as? LocalLoc)?.let { Opener.openWithOtherApp(context, it) } },
                    )
                    FactsGroup(e, l, vm) { parent -> nav.navigate(BrowseRoute(parent.encode())) }
                    if (!e.isDir) HashGroup(e, vm) { copyToClipboard(context, it) }
                    val useTrash = l is LocalLoc && settings.useTrash
                    Surface(
                        onClick = { if (useTrash) moveToTrash(l) else confirmDelete = true },
                        enabled = !busy,
                        shape = CircleShape,
                        color = Color.Transparent,
                        contentColor = cs.primary,
                        modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 22.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(20.dp))
                            Text(if (useTrash) "Move to Trash" else "Delete", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }

    if (renaming && l != null) {
        RenameDialog(l, onDismiss = { renaming = false }, onDone = { n -> renaming = false; vm.renamed(n) })
    }
    if (confirmDelete && l != null) {
        ConfirmDeleteDialog(1, onDismiss = { confirmDelete = false }, onConfirm = { confirmDelete = false; deleteForever(l) })
    }
}

@Composable
private fun DetailsHeader(e: FileEntry, vm: DetailsViewModel) {
    val cs = MaterialTheme.colorScheme
    val sub = if (e.isDir) {
        listOfNotNull("Folder", vm.folderItems?.let(::itemsLabel), vm.folderBytes?.let(::formatBytes))
    } else {
        listOfNotNull(kindName(e.kind), vm.pages?.let { if (it == 1) "1 page" else "${formatCount(it)} pages" }, formatBytes(e.size))
    }.joinToString(" · ")
    Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        // The fixed 64 × 76 wins over FileIcon's own size(); `size` only scales its label.
        FileIcon(e, Modifier.size(64.dp, 76.dp), size = 58.dp, shape = RoundedCornerShape(18.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(e.name, fontSize = 21.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
            Text(sub, fontSize = 14.sp, color = cs.onSurfaceVariant)
        }
    }
}

@Composable
private fun QuickActions(
    e: FileEntry,
    l: Loc,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onRename: () -> Unit,
    onVault: () -> Unit,
    onOpenWith: () -> Unit,
) {
    // Share, the vault and other apps only take files on the phone.
    val localFile = l is LocalLoc && !e.isDir
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        QuickAction(Icons.Rounded.FileOpen, "Open", onOpen)
        if (localFile) QuickAction(Icons.Rounded.Share, "Share", onShare)
        QuickAction(Icons.Rounded.Edit, "Rename", onRename)
        if (localFile) QuickAction(Icons.Rounded.Lock, "To vault", onVault)
        if (localFile) QuickAction(Icons.AutoMirrored.Rounded.OpenInNew, "Open with", onOpenWith)
    }
}

@Composable
private fun RowScope.QuickAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier
            .weight(1f)
            .clip(RoundedCornerShape(20.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(56.dp).clip(CircleShape).background(cs.primaryContainer), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = cs.onPrimaryContainer, modifier = Modifier.size(24.dp))
        }
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface, maxLines = 1)
    }
}

@Composable
private fun FactsGroup(e: FileEntry, l: Loc, vm: DetailsViewModel, onShow: (Loc) -> Unit) {
    val parent = l.parent()
    val size = when {
        !e.isDir -> exactSize(e.size)
        vm.folderBytes != null -> exactSize(vm.folderBytes!!) + (vm.folderItems?.let { " · ${itemsLabel(it)}" } ?: "")
        else -> "Working it out…"
    }
    val seenBy = if (vm.isNetwork) "Anyone with access to ${vm.placeName ?: "that location"}" else "Every app that can read shared storage"
    val added = vm.added
    Group {
        if (vm.where.isNotEmpty()) {
            item { KvRow("Where", vm.where) { if (parent != null) PillButton("Show", { onShow(parent) }) } }
        }
        item { KvRow("Size", size) }
        if (e.modified > 0) item { KvRow("Modified", formatDateTime(e.modified)) }
        if (added != null) item { KvRow("Added", formatDateTime(added)) }
        item { KvRow("Type", if (e.isDir) "Folder" else e.mime) }
        item { KvRow("Seen by", seenBy) }
    }
}

@Composable
private fun KvRow(label: String, value: String, trailing: (@Composable () -> Unit)? = null) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, modifier = Modifier.width(92.dp), fontSize = 13.sp, color = cs.onSurfaceVariant)
        Text(value, modifier = Modifier.weight(1f), fontSize = 15.sp, lineHeight = 20.sp, color = cs.onSurface)
        trailing?.invoke()
    }
}

@Composable
private fun HashGroup(e: FileEntry, vm: DetailsViewModel, onCopy: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val hash = vm.hash
    val progress = vm.hashProgress
    Group {
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("SHA-256 checksum", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                        Text("Compare with the one the sender gave you", fontSize = 13.sp, lineHeight = 17.sp, color = cs.onSurfaceVariant)
                    }
                    when {
                        hash != null -> PillButton("Copy", { onCopy(hash) }, style = PillStyle.ACCENT)
                        progress != null -> PillButton("${(progress * 100).toInt()}%", {}, style = PillStyle.ACCENT, enabled = false)
                        else -> PillButton("Work it out", vm::computeHash, style = PillStyle.ACCENT)
                    }
                }
                if (progress != null && e.size > 0) ThinBar(progress, height = 6.dp)
                if (hash != null) {
                    Text(
                        groupHex(hash),
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(cs.surfaceContainerHigh).padding(horizontal = 12.dp, vertical = 10.dp),
                        fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 20.sp, color = cs.onSurface,
                    )
                }
                vm.hashError?.let { Text(it, fontSize = 13.sp, lineHeight = 18.sp, color = cs.error) }
            }
        }
    }
}

private fun copyToClipboard(context: Context, hash: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("SHA-256", hash))
    // Android 13 and later confirm copies themselves.
    if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Checksum copied", Toast.LENGTH_SHORT).show()
}
