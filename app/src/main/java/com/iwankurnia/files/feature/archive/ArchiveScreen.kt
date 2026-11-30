package com.iwankurnia.files.feature.archive

import android.app.Application
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.decodeLoc
import com.iwankurnia.files.core.model.encode
import com.iwankurnia.files.core.ui.PILL_HEIGHT
import com.iwankurnia.files.core.ui.BackButton
import com.iwankurnia.files.core.ui.BottomScrim
import com.iwankurnia.files.core.ui.EmptyState
import com.iwankurnia.files.core.ui.FileIcon
import com.iwankurnia.files.core.ui.ListRow
import com.iwankurnia.files.core.ui.NoteCard
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.core.ui.RoundCheck
import com.iwankurnia.files.core.ui.RoundIconButton
import com.iwankurnia.files.core.ui.ThinBar
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.groupShape
import com.iwankurnia.files.core.ui.itemsLabel
import com.iwankurnia.files.core.ui.parallaxTitle
import com.iwankurnia.files.feature.vault.VaultCopyGuard
import com.iwankurnia.files.feature.viewer.FetchingScreen
import com.iwankurnia.files.feature.viewer.ViewerMessage
import com.iwankurnia.files.feature.viewer.tnum
import com.iwankurnia.files.nav.ArchiveRoute
import com.iwankurnia.files.nav.BrowseRoute
import com.iwankurnia.files.nav.Opener
import kotlinx.coroutines.flow.receiveAsFlow

private const val FROM_VAULT_NOTE = "This archive is in the vault: what you extract is no longer encrypted."

/** Inside an archive (Archive.dc.html): look, pick, open one file, or extract. */
@Composable
fun ArchiveScreen(nav: NavController, loc: String, inner: String) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: ArchiveVm = viewModel(key = "archive:$loc:$inner") {
        ArchiveVm(app, runCatching { decodeLoc(loc) }.getOrNull(), inner)
    }
    VaultCopyGuard(nav, vm.loc)
    // Leaving the screen stops an entry that is still being unpacked to open.
    DisposableEffect(vm) { onDispose { vm.cancelOpen() } }

    LaunchedEffect(vm) {
        vm.events.receiveAsFlow().collect { e ->
            when (e) {
                is ArchiveEvent.Message -> Toast.makeText(context, e.text, Toast.LENGTH_LONG).show()
                is ArchiveEvent.Open -> {
                    val builtIn = runCatching { SettingsStore.get(context).builtInViewers }.getOrDefault(true)
                    Opener.open(nav, context, e.entry, builtIn)
                }
                is ArchiveEvent.Extracted -> {
                    if (e.refused > 0) {
                        val n = e.refused
                        Toast.makeText(context, "Left out ${if (n == 1) "1 entry that pointed" else "$n entries that pointed"} outside the folder.", Toast.LENGTH_LONG).show()
                    }
                    val popped = runCatching { nav.popBackStack(ArchiveRoute(loc, ""), inclusive = true) }.getOrDefault(false)
                    if (!popped) nav.popBackStack()
                    nav.navigate(BrowseRoute(LocalLoc(e.dest.absolutePath).encode()))
                }
            }
        }
    }

    when (val phase = vm.phase) {
        ArchivePhase.Fetching -> {
            val (done, total) = vm.fetch.collectAsState().value
            FetchingScreen(nav, vm.name, done, total)
        }
        is ArchivePhase.Failed -> ViewerMessage(nav, phase.title, phase.text, openElsewhere = vm.loc.takeIf { phase.openElsewhere })
        else -> ArchiveContent(nav, vm, loc)
    }

    vm.ask?.let { a ->
        PasswordDialog(a, onDismiss = { vm.dismissAsk() }, onSubmit = { vm.submitPassword(it) })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArchiveContent(nav: NavController, vm: ArchiveVm, loc: String) {
    val cs = MaterialTheme.colorScheme
    val progress by vm.progress.collectAsState()
    var pickDest by remember { mutableStateOf(false) }
    val idx = vm.index
    val back = dropUnlessResumed { nav.popBackStack() }
    // Back while unpacking stops it (and tidies up) rather than leaving it half done.
    BackHandler(enabled = progress != null) { vm.cancelExtract() }

    Box(Modifier.fillMaxSize().background(cs.surface)) {
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val listState = rememberLazyListState()
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = top + 12.dp, bottom = bottom + 210.dp),
        ) {
            // The top row and the title are one block, so they drift and fade together.
            item(key = "header") {
                Column(Modifier.fillMaxWidth().parallaxTitle(listState, "header")) {
                    Box(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                        BackButton(onClick = back)
                    }
                    Header(vm, Modifier.padding(bottom = 16.dp))
                }
            }
            item(key = "note") {
                NoteCard(
                    "Looking inside does not unpack anything. Tap files to pick them, or open one to view it straight away." +
                        if (vm.fromVault) " $FROM_VAULT_NOTE" else "",
                    accent = false, modifier = Modifier.padding(bottom = 16.dp),
                )
            }
            when {
                vm.phase == ArchivePhase.Loading -> item(key = "loading") {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
                vm.phase == ArchivePhase.Locked -> item(key = "locked") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        NoteCard("Its names are hidden too, so the password comes first.", title = "This archive is locked", icon = Icons.Rounded.Lock)
                        PillButton("Type the password", { vm.reopenAsk() }, style = PillStyle.CONTAINER)
                    }
                }
                vm.nodes.isEmpty() -> item(key = "empty") { EmptyState(if (vm.inner.isEmpty()) "This archive is empty." else "This folder is empty.") }
            }
            itemsIndexed(vm.nodes, key = { _, n -> "node:" + n.path }) { i, n ->
                NodeRow(
                    node = n,
                    selected = n.path in vm.selected,
                    opening = vm.opening == n.path,
                    modifier = Modifier.padding(bottom = 2.dp).clip(groupShape(i, vm.nodes.size)).background(cs.surfaceContainer),
                    onTap = {
                        if (n.isDir) nav.navigate(ArchiveRoute(loc, n.path)) else vm.toggle(n.path)
                    },
                    onLongPress = { vm.toggle(n.path) },
                    onOpen = { vm.open(n) },
                    onStopOpening = { vm.cancelOpen() },
                )
            }
            item(key = "formats") {
                Text(
                    "Opens zip, 7z, rar, tar, gz and xz. Makes zip and 7z.",
                    color = cs.onSurfaceVariant, fontSize = 13.sp,
                    modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 16.dp),
                )
            }
        }

        BottomScrim(Modifier.align(Alignment.BottomCenter), height = 220.dp)

        if (vm.phase == ArchivePhase.Ready && idx != null) {
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(start = 12.dp, end = 12.dp, bottom = 28.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val p = progress
                if (p != null) {
                    ExtractCard(p, "Unpacking into ${vm.destParentName()} › ${vm.baseName}", onCancel = { vm.cancelExtract() })
                } else {
                    Surface(
                        onClick = { pickDest = true },
                        shape = CircleShape,
                        color = cs.surfaceContainerHigh,
                        contentColor = cs.onSurface,
                        modifier = Modifier.height(PILL_HEIGHT).semantics { role = Role.Button },
                    ) {
                        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.Folder, null, Modifier.size(16.dp))
                            Text("Into ${vm.destParentName()} › ${vm.baseName}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    val n = vm.selected.size
                    val here = vm.filesHere()
                    val cta = when {
                        n > 0 -> "Extract ${itemsLabel(n)}"
                        here == 1 -> "Extract 1 item"
                        else -> "Extract all ${itemsLabel(here)}"
                    }
                    PillButton(
                        cta, { vm.extract() }, style = PillStyle.ACCENT, big = true, icon = Icons.Rounded.Download,
                        modifier = Modifier.fillMaxWidth().shadow(8.dp, CircleShape, clip = false),
                    )
                }
            }
        }
    }

    if (pickDest) {
        ModalBottomSheet(
            onDismissRequest = { pickDest = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = cs.surfaceContainerLow,
            contentColor = cs.onSurface,
        ) {
            Column(Modifier.padding(horizontal = 12.dp).padding(bottom = 16.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Where to unpack", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 8.dp, bottom = 12.dp))
                val rows = buildList {
                    if (vm.canNextTo) add(Triple(Dest.NEXT_TO, "Next to the archive", "${vm.nextToName} › ${vm.baseName}"))
                    add(Triple(Dest.DOWNLOAD, "In Download", "${vm.downloadName} › ${vm.baseName}"))
                }
                rows.forEachIndexed { i, (d, title, sub) ->
                    val on = vm.dest == d
                    ListRow(
                        title = title, subtitle = sub,
                        trailing = { RoundCheck(on) },
                        selected = on,
                        onClick = { vm.chooseDest(d); pickDest = false },
                        modifier = Modifier.clip(groupShape(i, rows.size)).background(cs.surfaceContainer).semantics { this.selected = on },
                    )
                }
                if (vm.fromVault) {
                    NoteCard(
                        "Extracting from the vault writes plain, unencrypted files to the phone. Other apps, and a computer over USB, can see them.",
                        title = "These files leave the vault",
                        icon = Icons.Rounded.Lock,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                } else if (!vm.canNextTo) {
                    Text(
                        "Archives on the network or opened from inside another archive unpack to the phone.",
                        color = cs.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun Header(vm: ArchiveVm, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val idx = vm.index
    Row(modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        FileIcon(
            FileEntry(LocalLoc("/" + vm.name), vm.name, false, vm.packedBytes, 0),
            size = 56.dp, shape = RoundedCornerShape(18.dp), thumbnails = false,
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                vm.name, fontSize = 28.sp, lineHeight = 31.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp,
                color = cs.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
            val meta = buildList {
                add("${formatBytes(vm.packedBytes)} packed")
                if (idx != null) {
                    add("${formatBytes(idx.totalSize)} inside")
                    add(itemsLabel(idx.fileCount))
                }
            }.joinToString(" · ")
            Text(meta, fontSize = 14.sp, color = cs.onSurfaceVariant, style = tnum)
            if (vm.inner.isNotEmpty()) {
                Text(
                    "Inside " + vm.inner.replace("/", " › "), fontSize = 13.sp, color = cs.primary,
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun NodeRow(
    node: ArchiveNode,
    selected: Boolean,
    opening: Boolean,
    modifier: Modifier,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onOpen: () -> Unit,
    onStopOpening: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val meta = if (node.isDir) {
        "${itemsLabel(node.fileCount)} · ${formatBytes(node.size)}"
    } else {
        buildList {
            add(if (node.size >= 0) formatBytes(node.size) else "Size not stored")
            if (ArchiveFormat.of(node.name) != null) add("archive inside")
            if (node.encrypted) add("needs a password")
        }.joinToString(" · ")
    }
    ListRow(
        title = node.name,
        subtitle = meta,
        leading = { FileIcon(FileEntry(LocalLoc("/" + node.name), node.name, node.isDir, node.size, node.modified), thumbnails = false) },
        trailing = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (node.encrypted) Icon(Icons.Rounded.Lock, "Needs a password", tint = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant, modifier = Modifier.size(20.dp))
                if (node.isDir) {
                    if (selected) RoundCheck(true) else Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = cs.onSurfaceVariant)
                } else {
                    if (opening) {
                        // Tap the spinner to stop opening a big entry.
                        Surface(
                            onClick = onStopOpening,
                            shape = CircleShape,
                            color = cs.surfaceContainerHigh,
                            contentColor = cs.onSurface,
                            modifier = Modifier.size(PILL_HEIGHT).semantics { contentDescription = "Stop opening ${node.name}" },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(Modifier.size(30.dp), strokeWidth = 2.5.dp)
                                Icon(Icons.Rounded.Close, null, Modifier.size(16.dp))
                            }
                        }
                    } else {
                        RoundIconButton(
                            Icons.AutoMirrored.Rounded.OpenInNew, "Open ${node.name}", onOpen,
                            container = if (selected) cs.surface else cs.surfaceContainerHigh,
                        )
                    }
                    RoundCheck(selected)
                }
            }
        },
        onClick = onTap,
        onLongClick = onLongPress,
        selected = selected,
        modifier = modifier.semantics { this.selected = selected },
    )
}

/** Progress for an extraction or a new archive: bytes and items, with Cancel. */
@Composable
internal fun ExtractCard(p: ExtractProgress, title: String, onCancel: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(26.dp)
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
            Text(title, color = cs.onPrimaryContainer, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val fraction = if (p.totalBytes > 0) p.doneBytes.toFloat() / p.totalBytes else if (p.totalFiles > 0) p.doneFiles.toFloat() / p.totalFiles else 0f
            ThinBar(fraction, color = cs.primary, track = cs.surface, height = 6.dp)
            Text(
                "${p.doneFiles} of ${itemsLabel(p.totalFiles)} · ${formatBytes(p.doneBytes)} of ${formatBytes(p.totalBytes)}",
                color = cs.onPrimaryContainer, fontSize = 12.sp, style = tnum, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Surface(onClick = onCancel, shape = CircleShape, color = cs.surface, contentColor = cs.onSurface, modifier = Modifier.height(PILL_HEIGHT)) {
            Box(Modifier.padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
                Text("Cancel", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** "This archive is locked": a password field and Open. */
@Composable
internal fun PasswordDialog(ask: PasswordAsk, onDismiss: () -> Unit, onSubmit: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    var value by rememberSaveable(ask) { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(ask) { runCatching { focus.requestFocus() } }
    val submit = { if (value.isNotEmpty()) onSubmit(value) }
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(28.dp), color = cs.surfaceContainer, contentColor = cs.onSurface, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("This archive is locked", style = MaterialTheme.typography.headlineSmall, color = cs.onSurface)
                Text(ask.text, style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    singleLine = true,
                    label = { Text("Password") },
                    isError = ask.error != null,
                    supportingText = ask.error?.let { { Text(it) } },
                    visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { show = !show }) {
                            Icon(if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (show) "Hide password" else "Show password")
                        }
                    },
                    shape = RoundedCornerShape(18.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = cs.primary, unfocusedBorderColor = cs.outline),
                )
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton("Cancel", onDismiss)
                    PillButton("Open", { submit() }, style = PillStyle.ACCENT, enabled = value.isNotEmpty(), modifier = Modifier.weight(1f))
                }
            }
        }
    }
}
