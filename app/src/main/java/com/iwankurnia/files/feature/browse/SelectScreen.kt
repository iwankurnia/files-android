package com.iwankurnia.files.feature.browse

import android.app.Application
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.data.Sources
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.decodeLoc
import com.iwankurnia.files.core.model.decodeLocs
import com.iwankurnia.files.core.model.encode
import com.iwankurnia.files.core.model.encodeLocs
import com.iwankurnia.files.core.ui.BottomScrim
import com.iwankurnia.files.core.ui.CloseButton
import com.iwankurnia.files.core.ui.EmptyState
import com.iwankurnia.files.core.ui.FileIcon
import com.iwankurnia.files.core.ui.FloatingPill
import com.iwankurnia.files.core.ui.ListRow
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.RoundCheck
import com.iwankurnia.files.core.ui.ScreenTitle
import com.iwankurnia.files.core.ui.ToolbarAction
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.formatWhen
import com.iwankurnia.files.core.ui.itemsLabel
import com.iwankurnia.files.core.ui.parallaxTitle
import com.iwankurnia.files.feature.browse.ops.ConfirmDeleteDialog
import com.iwankurnia.files.feature.browse.ops.FileOps
import com.iwankurnia.files.feature.browse.ops.RenameDialog
import com.iwankurnia.files.feature.browse.ops.TrashResult
import com.iwankurnia.files.feature.browse.ops.groupItem
import com.iwankurnia.files.feature.browse.ops.rememberAskNotificationsOnce
import com.iwankurnia.files.feature.browse.ops.rememberIntentSenderLauncher
import com.iwankurnia.files.feature.browse.ops.sortForListing
import com.iwankurnia.files.feature.browse.ops.totalSizeOf
import com.iwankurnia.files.nav.CompressRoute
import com.iwankurnia.files.nav.DetailsRoute
import com.iwankurnia.files.nav.MoveToRoute
import com.iwankurnia.files.nav.Opener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Selection mode inside a folder (Select.dc.html): tick files, then copy, move, share, zip or trash them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectScreen(nav: NavController, loc: String, preselect: String) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: SelectVm = viewModel(key = "select:$loc") { SelectVm(app, runCatching { decodeLoc(loc) }.getOrNull(), runCatching { decodeLocs(preselect) }.getOrDefault(emptyList())) }
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val askNotifications = rememberAskNotificationsOnce()

    var showMore by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Loc?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val launchSystem = rememberIntentSenderLauncher { ok ->
        if (ok) {
            FileOps.notifyChanged()
            nav.popBackStack()
        }
    }

    val selected = vm.selectedInOrder()
    val count = selected.size
    val anyNetwork = selected.any { it !is LocalLoc }
    val selectedEntries = vm.entries.filter { it.loc in vm.selected }
    val hasFiles = selectedEntries.any { !it.isDir }

    fun trash() {
        scope.launch {
            val items = vm.selectedInOrder()
            val result = try {
                if (!FileOps.canTrash(context, items)) {
                    val why = when {
                        items.any { it !is LocalLoc } -> "Network files can't go to Trash."
                        vm.entries.any { it.loc in vm.selected && it.isDir } -> "Folders can't go to Android's Trash."
                        else -> null
                    }
                    if (why != null) Toast.makeText(context, why, Toast.LENGTH_SHORT).show()
                    confirmDelete = true
                    return@launch
                }
                FileOps.trash(context, items)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, e.message ?: "Couldn't move them to the Trash. Try again.", Toast.LENGTH_LONG).show()
                vm.reload()
                return@launch
            }
            when (val r = result) {
                TrashResult.Done -> nav.popBackStack()
                is TrashResult.NeedsConfirmation -> launchSystem(r.intentSender)
                is TrashResult.Failed -> {
                    Toast.makeText(context, r.message, Toast.LENGTH_LONG).show()
                    confirmDelete = true
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(cs.surface)) {
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val listState = rememberLazyListState()
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = top + 12.dp, bottom = bottom + 190.dp),
        ) {
            // The top row and the title are one block, so they drift and fade together.
            item(key = "header") {
                Column(Modifier.fillMaxWidth().parallaxTitle(listState, "header")) {
                    Box(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                        CloseButton(onClick = dropUnlessResumed { nav.popBackStack() }, modifier = Modifier.align(Alignment.CenterStart), description = "Stop selecting")
                        if (vm.entries.isNotEmpty()) {
                            val all = vm.allSelected()
                            PillButton(
                                if (all) "Select none" else "Select all",
                                onClick = { if (all) vm.selectNone() else vm.selectAll() },
                                modifier = Modifier.align(Alignment.CenterEnd),
                            )
                        }
                    }
                    val subtitle = when {
                        count == 0 -> listOfNotNull(vm.folderName, vm.entries.size.takeIf { !vm.loading }?.let(::itemsLabel)).joinToString(" · ")
                        else -> formatBytes(vm.selectedBytes()) + " in " + vm.folderName
                    }
                    ScreenTitle(if (count == 0) "Tap to select" else "$count selected", subtitle, Modifier.padding(bottom = 16.dp))
                }
            }
            when {
                vm.error != null -> item(key = "error") { EmptyState(vm.error.orEmpty()) }
                !vm.loading && vm.entries.isEmpty() -> item(key = "empty") { EmptyState("This folder is empty.") }
            }
            itemsIndexed(vm.entries, key = { _, e -> e.loc.encode() }) { i, e ->
                val on = e.loc in vm.selected
                ListRow(
                    title = e.name,
                    subtitle = metaOf(e),
                    leading = { FileIcon(e) },
                    trailing = { RoundCheck(on) },
                    onClick = { vm.toggle(e.loc) },
                    selected = on,
                    modifier = Modifier
                        .padding(bottom = 2.dp)
                        .groupItem(i, vm.entries.size, cs.surfaceContainer)
                        .semantics { this.selected = on },
                )
            }
        }

        BottomScrim(Modifier.align(Alignment.BottomCenter), height = 190.dp)

        FloatingPill(
            Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, bottom = 28.dp)
                .fillMaxWidth(),
        ) {
            val some = count > 0
            ToolbarAction(Icons.Rounded.ContentCopy, "Copy", enabled = some, onClick = {
                askNotifications { nav.navigate(MoveToRoute(vm.selectedInOrder().encodeLocs(), copy = true)) }
            })
            ToolbarAction(Icons.AutoMirrored.Rounded.DriveFileMove, "Move", enabled = some, onClick = {
                askNotifications { nav.navigate(MoveToRoute(vm.selectedInOrder().encodeLocs(), copy = false)) }
            })
            ToolbarAction(Icons.Rounded.Share, "Share", enabled = some && !anyNetwork && hasFiles, onClick = {
                Opener.share(context, vm.selectedInOrder())
            })
            ToolbarAction(Icons.Rounded.FolderZip, "Zip", enabled = some, onClick = {
                nav.navigate(CompressRoute(vm.selectedInOrder().encodeLocs()))
            })
            ToolbarAction(Icons.Rounded.DeleteOutline, "Trash", tint = cs.primary, enabled = some, onClick = { trash() })
            ToolbarAction(Icons.Rounded.MoreVert, "More", enabled = some, onClick = { showMore = true })
        }
    }

    if (showMore) {
        val single = selected.singleOrNull()
        val singleEntry = selectedEntries.singleOrNull()
        val allLocal = selected.isNotEmpty() && !anyNetwork
        ModalBottomSheet(
            onDismissRequest = { showMore = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = cs.surfaceContainerLow,
            contentColor = cs.onSurface,
        ) {
            Column(Modifier.padding(horizontal = 12.dp).padding(bottom = 16.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val rows = buildList<Triple<ImageVector, String, () -> Unit>> {
                    if (single != null) add(Triple(Icons.Rounded.Edit, "Rename", { showMore = false; renaming = single }))
                    if (single != null) add(Triple(Icons.Rounded.Info, "Details", { showMore = false; nav.navigate(DetailsRoute(single.encode())) }))
                    if (allLocal) add(Triple(Icons.Rounded.Lock, "To vault", { showMore = false; Opener.toVault(nav, vm.selectedInOrder()) }))
                    if (single is LocalLoc && singleEntry?.isDir == false) {
                        add(Triple(Icons.AutoMirrored.Rounded.OpenInNew, "Open with", { showMore = false; Opener.openWithOtherApp(context, single) }))
                    }
                }
                rows.forEachIndexed { i, (icon, label, action) ->
                    ListRow(
                        title = label,
                        leading = { Icon(icon, null, tint = cs.onSurfaceVariant) },
                        onClick = action,
                        modifier = Modifier.groupItem(i, rows.size, cs.surfaceContainer),
                    )
                }
                if (rows.isEmpty()) EmptyState("Nothing more for these.")
            }
        }
    }

    renaming?.let { target ->
        RenameDialog(target, onDismiss = { renaming = null }, onDone = {
            renaming = null
            nav.popBackStack()
        })
    }

    if (confirmDelete) {
        ConfirmDeleteDialog(count, onDismiss = { confirmDelete = false }, onConfirm = {
            confirmDelete = false
            val items = vm.selectedInOrder()
            // FileOps deletes in the process scope: leaving this screen doesn't stop it half way.
            scope.launch {
                try {
                    FileOps.deleteForever(context, items)
                    nav.popBackStack()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Toast.makeText(context, e.message ?: "Couldn't delete them.", Toast.LENGTH_LONG).show()
                    vm.reload()
                }
            }
        })
    }
}

private fun metaOf(e: FileEntry): String {
    val date = formatWhen(e.modified)
    val first = if (e.isDir) e.childCount?.let(::itemsLabel) else formatBytes(e.size)
    return listOfNotNull(first, date.ifEmpty { null }).joinToString(" · ")
}

/** Listing and ticks for one folder; survives rotation and reloads when files change. */
private class SelectVm(app: Application, val folder: Loc?, preselect: List<Loc>) : AndroidViewModel(app) {
    var entries by mutableStateOf<List<FileEntry>>(emptyList())
        private set
    var loading by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(if (folder == null) "This folder can't be opened." else null)
        private set
    var folderName by mutableStateOf(folder?.name.orEmpty())
        private set
    var selected by mutableStateOf(preselect.toSet())
        private set

    /** Sizes of ticked folders, filled in the background. */
    private var folderBytes by mutableStateOf<Map<Loc, Long>>(emptyMap())
    private var sizing: Job? = null

    init {
        reload()
        viewModelScope.launch { FileOps.changes.drop(1).collect { reload() } }
        if (folder != null) viewModelScope.launch {
            folderName = withContext(Dispatchers.IO) { FileOps.placeName(getApplication(), folder) }
        }
    }

    fun reload() {
        val f = folder ?: return
        viewModelScope.launch {
            loading = true
            try {
                val settings = SettingsStore.get(getApplication())
                val list = withContext(Dispatchers.IO) { Sources.of(f).list(f.path) }
                val visible = list.filter { settings.showHidden || !it.hidden || it.loc in selected }
                entries = sortForListing(visible, settings.foldersFirst)
                // Drop ticks for things that are gone.
                val present = entries.mapTo(HashSet()) { it.loc }
                selected = selected.filterTo(LinkedHashSet()) { it in present }
                error = null
                measureFolders()
            } catch (e: Exception) {
                error = e.message ?: "Couldn't open this folder."
            } finally {
                loading = false
            }
        }
    }

    fun selectedInOrder(): List<Loc> = entries.map { it.loc }.filter { it in selected }

    fun allSelected(): Boolean = entries.isNotEmpty() && entries.all { it.loc in selected }

    fun toggle(loc: Loc) {
        selected = if (loc in selected) selected - loc else selected + loc
        measureFolders()
    }

    fun selectAll() {
        selected = entries.mapTo(LinkedHashSet()) { it.loc }
        measureFolders()
    }

    fun selectNone() {
        selected = emptySet()
    }

    fun selectedBytes(): Long = entries.filter { it.loc in selected }.sumOf { if (it.isDir) folderBytes[it.loc] ?: 0L else it.size }

    private fun measureFolders() {
        val todo = entries.filter { it.isDir && it.loc in selected && it.loc !in folderBytes }
        if (todo.isEmpty()) return
        sizing?.cancel()
        sizing = viewModelScope.launch {
            for (e in todo) {
                val bytes = totalSizeOf(listOf(e.loc))
                folderBytes = folderBytes + (e.loc to bytes)
            }
        }
    }
}
