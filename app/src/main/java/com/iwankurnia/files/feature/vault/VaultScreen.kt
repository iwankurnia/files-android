package com.iwankurnia.files.feature.vault

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import com.iwankurnia.files.core.data.Volumes
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.decodeLocs
import com.iwankurnia.files.core.ui.BackButton
import com.iwankurnia.files.core.ui.BottomBarPadding
import com.iwankurnia.files.core.ui.BottomScrim
import com.iwankurnia.files.core.ui.ChoicePill
import com.iwankurnia.files.core.ui.EmptyState
import com.iwankurnia.files.core.ui.FileIcon
import com.iwankurnia.files.core.ui.Group
import com.iwankurnia.files.core.ui.ListRow
import com.iwankurnia.files.core.ui.NoteCard
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.core.ui.ScreenTitle
import com.iwankurnia.files.core.ui.ThinBar
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.groupShape
import com.iwankurnia.files.core.ui.parallaxTitle
import com.iwankurnia.files.feature.browse.ops.FileOps
import com.iwankurnia.files.feature.vault.data.VaultBackup
import com.iwankurnia.files.feature.vault.data.VaultEntry
import com.iwankurnia.files.feature.vault.data.VaultPaths
import com.iwankurnia.files.feature.vault.data.VaultStore
import com.iwankurnia.files.nav.BrowseRoute
import com.iwankurnia.files.nav.Opener
import com.iwankurnia.files.nav.VaultAddRoute
import com.iwankurnia.files.nav.VaultRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * The open vault (Vault.dc.html) and "To vault" (adding files). Both sit behind VaultGate, which
 * shows the lock screen (VaultLock.dc.html) or the first-use PIN setup until the vault is open.
 */

@Composable
fun VaultScreen(nav: NavController) {
    VaultGate(onBack = dropUnlessResumed { nav.popBackStack() }) { VaultOpenPane(nav) }
}

@Composable
fun VaultAddScreen(nav: NavController, locs: String) {
    VaultGate(onBack = dropUnlessResumed { nav.popBackStack() }) { AddPane(nav, locs) }
}

/**
 * For the built-in viewers (and the archive screen): when [loc] is a decrypted vault copy, keeps
 * FLAG_SECURE on while the screen is shown, and goes back to the vault (its lock screen) as soon as
 * the vault locks. The lock waits for these screens to leave before it wipes the copies.
 */
@Composable
internal fun VaultCopyGuard(nav: NavController, loc: Loc?) {
    val context = LocalContext.current
    val isCopy = remember(loc) { VaultModule.isOpenCopy(context, loc) }
    if (!isCopy) return
    val entryId = (LocalViewModelStoreOwner.current as? NavBackStackEntry)?.id
    DisposableEffect(Unit) {
        VaultSession.copyShown()
        onDispose { VaultSession.copyHidden() }
    }
    LaunchedEffect(Unit) {
        VaultSession.unlocked.first { !it }
        // Not dropUnlessResumed: this must also happen while Files is in the background.
        if (!nav.popBackStack<VaultRoute>(inclusive = false) && entryId != null && nav.currentBackStackEntry?.id == entryId) {
            nav.popBackStack()
        }
    }
}

// ---- open vault ---------------------------------------------------------------------------------

internal data class VaultRow(val entry: VaultEntry, val kind: FileKind, val goesBackTo: String)

internal data class Busy(val text: String, val fraction: Float? = null)

internal sealed interface VaultEvent {
    data class Message(val text: String) : VaultEvent
    data class Open(val file: File, val entry: VaultEntry) : VaultEvent
}

class VaultViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx: Application get() = getApplication()
    internal val store: VaultStore = VaultModule.store(app)
    internal val filter = MutableStateFlow(VaultFilter.ALL)
    internal val busy = MutableStateFlow<Busy?>(null)
    internal val events = Channel<VaultEvent>(Channel.BUFFERED)
    private var exportPassword: CharArray? = null
    internal var pendingImport: Uri? = null

    private val labelled: StateFlow<List<VaultRow>> = store.entries
        .map { list -> label(list) }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    internal val rows: StateFlow<List<VaultRow>> = combine(labelled, filter) { list, f -> list.filter { f.matches(it.kind) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        viewModelScope.launch(Dispatchers.IO) { runCatching { store.ensureLoaded() } }
    }

    /** "goes back to DCIM › Camera": the folder take-out would use now (Download if the original is gone). */
    private fun label(list: List<VaultEntry>): List<VaultRow> {
        val volumes = runCatching { Volumes.list(ctx) }.getOrDefault(emptyList())
        return list.map { e ->
            val folder = runCatching { store.takeOutFolder(e).absolutePath }.getOrDefault("")
            val volume = volumes.filter { folder == it.path || folder.startsWith(it.path + "/") }.maxByOrNull { it.path.length }
            val relative = if (volume != null) {
                folder.removePrefix(volume.path).trim('/').let { if (it.isEmpty()) "" else "$it/" }
            } else {
                VaultPaths.relativeOfFolder(folder)
            }
            VaultRow(e, e.fileKind, VaultPaths.folderLabel(relative, volume?.label ?: "Phone"))
        }
    }

    fun retry() {
        viewModelScope.launch(Dispatchers.IO) { store.retryLoad() }
    }

    fun wipeOpenCopies() {
        viewModelScope.launch(Dispatchers.IO) { VaultModule.wipeOpenCopies(ctx) }
    }

    private fun fraction(done: Long, total: Long): Float = if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)

    /** Decrypts to cacheDir/vault-open/<id>/<name> for the built-in viewers (deleted on lock). */
    internal fun open(e: VaultEntry) {
        if (busy.value != null) return
        viewModelScope.launch {
            busy.value = Busy("Opening ${e.displayName}…", 0f)
            try {
                val dest = File(File(VaultModule.openCopiesDir(ctx), e.id), VaultPaths.safeName(e.displayName, e.id))
                VaultSession.openCopies.value = true
                withContext(Dispatchers.IO) {
                    if (!(dest.isFile && dest.length() == e.sizeBytes)) {
                        store.decryptTo(e.id, dest) { b -> busy.value = Busy("Opening ${e.displayName}…", fraction(b, e.sizeBytes)) }
                    }
                }
                events.send(VaultEvent.Open(dest, e))
            } catch (ex: Exception) {
                events.send(VaultEvent.Message("Couldn't open ${e.displayName}. ${ex.message.orEmpty()}".trim()))
            } finally {
                busy.value = null
            }
        }
    }

    internal fun takeOut(row: VaultRow) {
        if (busy.value != null) return
        val e = row.entry
        viewModelScope.launch {
            busy.value = Busy("Taking out ${e.displayName}…", 0f)
            try {
                val file = withContext(Dispatchers.IO) {
                    store.takeOut(e.id) { b -> busy.value = Busy("Taking out ${e.displayName}…", fraction(b, e.sizeBytes)) }
                }
                FileOps.notifyChanged()
                events.send(VaultEvent.Message("${file.name} is back in ${row.goesBackTo}."))
            } catch (ex: Exception) {
                events.send(VaultEvent.Message("Couldn't take out ${e.displayName}. ${ex.message.orEmpty()}".trim()))
            } finally {
                busy.value = null
            }
        }
    }

    internal fun remove(e: VaultEntry) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { store.remove(e.id) }
                events.send(VaultEvent.Message("${e.displayName} is deleted for good."))
            } catch (ex: Exception) {
                events.send(VaultEvent.Message("Couldn't delete ${e.displayName}. ${ex.message.orEmpty()}".trim()))
            }
        }
    }

    internal fun setExportPassword(password: CharArray) {
        exportPassword?.fill('\u0000')
        exportPassword = password
    }

    internal fun cancelExport() {
        exportPassword?.fill('\u0000')
        exportPassword = null
    }

    internal fun export(uri: Uri) {
        val password = exportPassword ?: return
        exportPassword = null
        viewModelScope.launch {
            busy.value = Busy("Sealing the backup…", null)
            val resolver = ctx.contentResolver
            try {
                val count = withContext(Dispatchers.IO) {
                    val out = resolver.openOutputStream(uri, "wt") ?: throw java.io.IOException("Couldn't write to that place.")
                    out.buffered(256 * 1024).use { stream ->
                        store.exportBackup(stream, password) { done, total -> busy.value = Busy("Sealing the backup…", fraction(done, total)) }
                    }
                }
                events.send(VaultEvent.Message("Backup saved with $count ${if (count == 1) "file" else "files"}. Keep the password safe: without it the backup can't be opened."))
            } catch (ex: Exception) {
                withContext(Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(resolver, uri) } }
                events.send(VaultEvent.Message("Couldn't save the backup. ${ex.message.orEmpty()}".trim()))
            } finally {
                password.fill('\u0000')
                busy.value = null
            }
        }
    }

    internal fun import(password: CharArray) {
        val uri = pendingImport ?: return
        pendingImport = null
        viewModelScope.launch {
            busy.value = Busy("Restoring the backup…", null)
            try {
                val r = withContext(Dispatchers.IO) {
                    val input = ctx.contentResolver.openInputStream(uri) ?: throw java.io.IOException("Couldn't read that file.")
                    input.buffered(256 * 1024).use { store.importBackup(it, password) }
                }
                val added = if (r.added == 1) "1 file" else "${r.added} files"
                val skipped = if (r.skipped > 0) " ${r.skipped} were already in the vault." else ""
                events.send(VaultEvent.Message("Restored $added.$skipped"))
            } catch (ex: Exception) {
                events.send(VaultEvent.Message("Couldn't restore the backup. ${ex.message.orEmpty()}".trim()))
            } finally {
                password.fill('\u0000')
                busy.value = null
            }
        }
    }

    override fun onCleared() {
        cancelExport()
    }
}

@Composable
private fun VaultOpenPane(nav: NavController) {
    val vm: VaultViewModel = viewModel()
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val rows by vm.rows.collectAsState()
    val all by vm.store.entries.collectAsState()
    val state by vm.store.state.collectAsState()
    val filter by vm.filter.collectAsState()
    val busy by vm.busy.collectAsState()
    var confirmRemove by remember { mutableStateOf<VaultEntry?>(null) }
    var askExportPassword by remember { mutableStateOf(false) }
    var askImportPassword by remember { mutableStateOf(false) }

    // Back from a viewer: the decrypted copy it used is no longer needed.
    LaunchedEffect(Unit) { vm.wipeOpenCopies() }
    LaunchedEffect(Unit) {
        vm.events.receiveAsFlow().collect { ev ->
            when (ev) {
                is VaultEvent.Message -> Toast.makeText(context, ev.text, Toast.LENGTH_LONG).show()
                is VaultEvent.Open -> {
                    val entry = FileEntry(LocalLoc(ev.file.absolutePath), ev.entry.displayName, false, ev.entry.sizeBytes, ev.entry.modified)
                    // No built-in viewer: another app opens the copy, so don't lock (and wipe it) the moment Files leaves.
                    if (entry.kind !in builtInKinds) VaultSession.keepOpenWhileAway()
                    Opener.open(nav, context, entry, builtInViewers = true)
                }
            }
        }
    }

    val createBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(VaultBackup.MIME)) { uri ->
        if (uri != null) vm.export(uri) else vm.cancelExport()
    }
    val pickBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            vm.pendingImport = uri
            askImportPassword = true
        }
    }

    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Box(Modifier.fillMaxSize().background(cs.surface)) {
        val listState = rememberLazyListState()
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = top + 8.dp, bottom = bottom + BottomBarPadding),
        ) {
            // The top row and the title are one block, so they drift and fade together.
            item(key = "header") {
                Column(Modifier.fillMaxWidth().parallaxTitle(listState, "header")) {
                    Box(Modifier.fillMaxWidth()) {
                        BackButton(dropUnlessResumed { nav.popBackStack() }, Modifier.align(Alignment.CenterStart))
                        PillButton("Lock now", { VaultSession.lock() }, icon = Icons.Rounded.Lock, modifier = Modifier.align(Alignment.CenterEnd))
                    }
                    ScreenTitle("Vault", vaultSummary(all.size, all.sumOf { it.sizeBytes }), Modifier.padding(top = 16.dp))
                }
            }
            item(key = "filters") {
                Row(
                    Modifier.padding(top = 16.dp).fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    VaultFilter.entries.forEach { f ->
                        ChoicePill(f.label, filter == f, { vm.filter.value = f }, Modifier.semantics { selected = filter == f })
                    }
                }
            }
            item(key = "gap") { Spacer(Modifier.height(16.dp)) }
            when {
                state == VaultStore.State.UNAVAILABLE -> item(key = "unavailable") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        NoteCard(
                            "The vault can't be opened just now. Nothing in it is lost; try again in a moment.",
                            title = "Can't open the vault",
                        )
                        PillButton("Try again", vm::retry)
                    }
                }
                all.isEmpty() -> item(key = "empty") {
                    EmptyState("Nothing in the vault yet. Select files in Browse and choose To vault, or hide photos in Gallery.")
                }
                rows.isEmpty() -> item(key = "empty-filter") {
                    EmptyState("No ${filter.label.lowercase(Locale.UK)} in the vault.")
                }
                else -> itemsIndexed(rows, key = { _, r -> r.entry.id }) { i, r ->
                    VaultItemRow(
                        row = r,
                        index = i,
                        count = rows.size,
                        store = vm.store,
                        onOpen = { vm.open(r.entry) },
                        onTakeOut = { vm.takeOut(r) },
                        onLongPress = { confirmRemove = r.entry },
                    )
                }
            }
            item(key = "shared") { SharedWithGalleryCard(Modifier.padding(top = 16.dp)) }
            item(key = "backup") {
                Group(Modifier.padding(top = 16.dp)) {
                    item {
                        ListRow(
                            title = "Export a locked backup",
                            subtitle = "One .vault file, sealed with a password you choose. Copy it to the NAS or a PC.",
                            trailing = { Chevron() },
                            onClick = {
                                if (all.isEmpty()) {
                                    Toast.makeText(context, "Nothing in the vault to back up yet.", Toast.LENGTH_SHORT).show()
                                } else {
                                    askExportPassword = true
                                }
                            },
                        )
                    }
                    item {
                        ListRow(
                            title = "Restore a locked backup",
                            subtitle = "Brings back the files in a .vault file. Files already in the vault are skipped.",
                            trailing = { Chevron() },
                            onClick = {
                                VaultSession.keepOpenWhileAway()
                                pickBackup.launch(arrayOf("application/octet-stream", "*/*"))
                            },
                        )
                    }
                }
            }
            item(key = "warning") {
                NoteCard(
                    "The key lives in the phone's secure chip. Forget the PIN with no fingerprint set, or uninstall Files, and these files cannot be opened again. Keep a locked backup.",
                    Modifier.padding(top = 16.dp),
                )
            }
        }
        BottomScrim(Modifier.align(Alignment.BottomCenter))
        PillButton(
            "Add files to the vault",
            { nav.navigate(BrowseRoute()) },
            style = PillStyle.ACCENT,
            icon = Icons.Rounded.Add,
            big = true,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, bottom = 16.dp)
                .fillMaxWidth(),
        )
    }

    confirmRemove?.let { e ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text("Delete for good?") },
            text = { Text("“${e.displayName}” will be deleted from the vault. It can't be recovered, here or in Gallery.") },
            confirmButton = {
                PillButton("Delete", {
                    confirmRemove = null
                    vm.remove(e)
                }, style = PillStyle.DANGER)
            },
            dismissButton = { PillButton("Keep", { confirmRemove = null }) },
        )
    }
    if (askExportPassword) {
        PasswordDialog(
            title = "Lock the backup",
            body = "Choose a password for the backup. You need it to restore; without it nobody can open the file, not even you.",
            confirm = "Choose where to save",
            twice = true,
            onConfirm = { pw ->
                askExportPassword = false
                vm.setExportPassword(pw)
                VaultSession.keepOpenWhileAway()
                val date = SimpleDateFormat("yyyy-MM-dd", Locale.UK).format(Date())
                createBackup.launch("Files vault $date.${VaultBackup.EXTENSION}")
            },
            onDismiss = { askExportPassword = false },
        )
    }
    if (askImportPassword) {
        PasswordDialog(
            title = "Unlock the backup",
            body = "Enter the password the backup was sealed with.",
            confirm = "Restore",
            twice = false,
            onConfirm = { pw ->
                askImportPassword = false
                vm.import(pw)
            },
            onDismiss = {
                askImportPassword = false
                vm.pendingImport = null
            },
        )
    }
    busy?.let { b ->
        AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            title = { Text(b.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                if (b.fraction != null) ThinBar(b.fraction) else LinearProgressIndicator(Modifier.fillMaxWidth())
            },
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        )
    }
}

/** Kinds Opener shows in a built-in viewer (the rest go to another app). */
private val builtInKinds = setOf(
    FileKind.PDF, FileKind.TEXT, FileKind.AUDIO, FileKind.VIDEO, FileKind.IMAGE, FileKind.APK, FileKind.ARCHIVE,
)

@Composable
private fun Chevron() {
    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun VaultItemRow(
    row: VaultRow,
    index: Int,
    count: Int,
    store: VaultStore,
    onOpen: () -> Unit,
    onTakeOut: () -> Unit,
    onLongPress: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxWidth()
            .padding(bottom = if (index < count - 1) 2.dp else 0.dp)
            .clip(groupShape(index, count))
            .background(cs.surfaceContainer),
    ) {
        ListRow(
            title = row.entry.displayName,
            subtitle = "${formatBytes(row.entry.sizeBytes)} · goes back to ${row.goesBackTo}",
            leading = { VaultTile(store, row.entry) },
            trailing = {
                PillButton(
                    "Take out",
                    onTakeOut,
                    style = PillStyle.CONTAINER,
                    modifier = Modifier.semantics { contentDescription = "Take ${row.entry.displayName} out of the vault" },
                )
            },
            onClick = onOpen,
            onLongClick = onLongPress,
            contentPadding = PaddingValues(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        )
    }
}

/** The kind tile, with a thumbnail decrypted in memory for photos and videos. */
@Composable
private fun VaultTile(store: VaultStore, entry: VaultEntry) {
    val px = with(LocalDensity.current) { 88.dp.roundToPx() }
    val kind = entry.fileKind
    val thumb by produceState<Bitmap?>(initialValue = VaultThumbs.cached(entry, px), entry.id) {
        if (value == null && (kind == FileKind.IMAGE || kind == FileKind.VIDEO)) value = VaultThumbs.load(store, entry, px)
    }
    val image = remember(thumb) { thumb?.asImageBitmap() }
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))) {
        FileIcon(
            FileEntry(LocalLoc("/vault/${entry.id}"), entry.displayName, false, entry.sizeBytes, entry.modified),
            thumbnails = false,
        )
        if (image != null) Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

@Composable
private fun SharedWithGalleryCard(modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(cs.surfaceContainer).padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(cs.tertiaryContainer), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, tint = cs.onTertiaryContainer, modifier = Modifier.size(24.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Shared with Gallery", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
            Text(
                "This is Gallery's Hidden too. Photos you hide there show here, and the other way round. One PIN, one fingerprint.",
                fontSize = 13.sp, lineHeight = 18.sp, color = cs.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PasswordDialog(
    title: String,
    body: String,
    confirm: String,
    twice: Boolean,
    onConfirm: (CharArray) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(body)
                OutlinedTextField(
                    value = first,
                    onValueChange = { first = it; error = null },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (twice) {
                    OutlinedTextField(
                        value = second,
                        onValueChange = { second = it; error = null },
                        label = { Text("Password again") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                error?.let { Text(it, color = cs.error, fontSize = 14.sp) }
            }
        },
        confirmButton = {
            PillButton(confirm, {
                error = when {
                    first.isEmpty() -> "Enter a password."
                    twice && first.length < VaultBackup.MIN_PASSWORD -> "Use at least ${VaultBackup.MIN_PASSWORD} characters."
                    twice && first != second -> "The passwords don't match."
                    else -> null
                }
                if (error == null) {
                    val pw = first.toCharArray()
                    first = ""
                    second = ""
                    onConfirm(pw)
                }
            }, style = PillStyle.ACCENT)
        },
        dismissButton = { PillButton("Cancel", onDismiss) },
    )
}

// ---- add files ----------------------------------------------------------------------------------

internal data class AddState(
    val total: Int = 0,
    val index: Int = 0,
    val name: String = "",
    val fileFraction: Float = 0f,
    val moved: Int = 0,
    val errors: List<String> = emptyList(),
    val finished: Boolean = false,
)

class VaultAddViewModel(app: Application) : AndroidViewModel(app) {
    internal val state = MutableStateFlow(AddState())
    private var started = false

    /** Moves each file in, one at a time; a file being encrypted always finishes or rolls back. */
    fun start(locs: String) {
        if (started) return
        started = true
        viewModelScope.launch(Dispatchers.IO) {
            val store = VaultModule.store(getApplication())
            val list = runCatching { decodeLocs(locs) }.getOrDefault(emptyList())
            val errors = mutableListOf<String>()
            if (list.isEmpty()) errors += "Nothing was selected."
            var moved = 0
            state.value = AddState(total = list.size, errors = errors.toList())
            for ((i, loc) in list.withIndex()) {
                if (!isActive) break
                state.update { it.copy(index = i + 1, name = loc.name, fileFraction = 0f) }
                val file = (loc as? LocalLoc)?.file
                when {
                    file == null -> errors += "${loc.name}: only files on the phone can go in the vault. Copy it to the phone first."
                    file.isDirectory -> errors += "${loc.name}: folders can't go in the vault. Select the files inside."
                    else -> try {
                        val size = file.length().coerceAtLeast(1L)
                        withContext(NonCancellable) {
                            store.add(file) { b -> state.update { s -> s.copy(fileFraction = (b.toFloat() / size).coerceIn(0f, 1f)) } }
                        }
                        moved++
                        // Listings (and the duplicates scan) must see that the original is gone.
                        FileOps.notifyChanged()
                    } catch (e: Exception) {
                        errors += "${loc.name}: ${e.message ?: "couldn't be moved."}"
                    }
                }
                state.update { it.copy(moved = moved, errors = errors.toList(), fileFraction = 1f) }
            }
            state.update { it.copy(finished = true, moved = moved, errors = errors.toList()) }
        }
    }
}

private fun goToVault(nav: NavController) {
    if (!nav.popBackStack<VaultRoute>(inclusive = false)) {
        nav.navigate(VaultRoute) { popUpTo<VaultAddRoute> { inclusive = true } }
    }
}

@Composable
private fun AddPane(nav: NavController, locs: String) {
    val vm: VaultAddViewModel = viewModel()
    val cs = MaterialTheme.colorScheme
    LaunchedEffect(locs) { vm.start(locs) }
    val s by vm.state.collectAsState()
    LaunchedEffect(s.finished) {
        if (s.finished && s.errors.isEmpty() && s.moved > 0) goToVault(nav)
    }
    val title = when {
        !s.finished -> "Moving into the vault"
        s.errors.isEmpty() -> "In the vault"
        s.moved > 0 -> "Some files stayed out"
        else -> "Nothing moved"
    }
    val subtitle = when {
        !s.finished -> null
        s.errors.isEmpty() -> "${s.moved} of ${s.total} moved."
        else -> "${s.moved} of ${s.total} moved. The others are where they were."
    }
    Column(
        Modifier
            .fillMaxSize()
            .background(cs.surface)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.fillMaxWidth()) { BackButton(dropUnlessResumed { nav.popBackStack() }, Modifier.align(Alignment.CenterStart)) }
        ScreenTitle(title, subtitle)
        if (!s.finished && s.total > 0) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(cs.surfaceContainer).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Encrypting ${s.index} of ${s.total}…", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                Text(s.name, fontSize = 13.sp, color = cs.onSurfaceVariant, maxLines = 1)
                ThinBar(((s.index - 1).coerceAtLeast(0) + s.fileFraction) / s.total)
            }
            NoteCard(
                "Each file is checked after it is encrypted, and only then is the original deleted. If anything goes wrong, the original stays where it is.",
                accent = false,
            )
        }
        if (s.errors.isNotEmpty()) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                itemsIndexed(s.errors) { i, msg ->
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(bottom = if (i < s.errors.size - 1) 2.dp else 0.dp)
                            .clip(groupShape(i, s.errors.size))
                            .background(cs.surfaceContainer)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Text(msg, fontSize = 14.sp, lineHeight = 20.sp, color = cs.onSurface)
                    }
                }
            }
        } else {
            Spacer(Modifier.weight(1f))
        }
        if (s.finished) {
            PillButton("Show the vault", { goToVault(nav) }, style = PillStyle.ACCENT, big = true, modifier = Modifier.fillMaxWidth())
        }
    }
}
