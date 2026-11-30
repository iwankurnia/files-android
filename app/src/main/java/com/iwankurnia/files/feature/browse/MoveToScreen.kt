package com.iwankurnia.files.feature.browse

import android.app.Application
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.iwankurnia.files.core.data.NetworkCatalog
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.data.Sources
import com.iwankurnia.files.core.data.Volumes
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.NetLoc
import com.iwankurnia.files.core.model.decodeLocs
import com.iwankurnia.files.core.model.encode
import com.iwankurnia.files.core.ui.BottomScrim
import com.iwankurnia.files.core.ui.CloseButton
import com.iwankurnia.files.core.ui.EmptyState
import com.iwankurnia.files.core.ui.FileIcon
import com.iwankurnia.files.core.ui.ListRow
import com.iwankurnia.files.core.ui.LocalIsDark
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.core.ui.RoundCheck
import com.iwankurnia.files.core.ui.ScreenTitle
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.formatDateTime
import com.iwankurnia.files.core.ui.formatWhen
import com.iwankurnia.files.core.ui.itemsLabel
import com.iwankurnia.files.core.ui.parallaxTitle
import com.iwankurnia.files.feature.browse.ops.Clash
import com.iwankurnia.files.feature.browse.ops.CopyEngine
import com.iwankurnia.files.feature.browse.ops.FileOps
import com.iwankurnia.files.feature.browse.ops.NameRules
import com.iwankurnia.files.feature.browse.ops.NewFolderDialog
import com.iwankurnia.files.feature.browse.ops.Resolution
import com.iwankurnia.files.feature.browse.ops.goToFolder
import com.iwankurnia.files.feature.browse.ops.groupItem
import com.iwankurnia.files.feature.browse.ops.rememberAskNotificationsOnce
import com.iwankurnia.files.feature.browse.ops.totalSizeOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pick where a copy or move goes (MoveTo.dc.html), and settle name clashes (Conflict.dc.html). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoveToScreen(nav: NavController, locs: String, copy: Boolean) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: MoveVm = viewModel(key = "moveto:$copy:$locs") { MoveVm(app, runCatching { decodeLocs(locs) }.getOrDefault(emptyList()), copy) }
    val cs = MaterialTheme.colorScheme
    val askNotifications = rememberAskNotificationsOnce()
    var newFolder by remember { mutableStateOf(false) }

    BackHandler(enabled = vm.canGoUp() && vm.clashes.isEmpty()) { vm.goUp() }

    LaunchedEffect(vm.started) {
        val dest = vm.started ?: return@LaunchedEffect
        goToFolder(nav, dest)
    }
    LaunchedEffect(vm.message) {
        val m = vm.message ?: return@LaunchedEffect
        Toast.makeText(context, m, Toast.LENGTH_LONG).show()
        vm.message = null
    }

    val close = dropUnlessResumed { nav.popBackStack() }
    val verb = if (copy) "Copy" else "Move"
    val count = vm.sources.size
    val crumbs = vm.crumbs()
    val target = crumbs.lastOrNull()?.first ?: ""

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
                        CloseButton(onClick = close, description = "Cancel")
                    }
                    val sub = buildList {
                        add("From " + vm.sourceFolderName)
                        vm.totalBytes?.let { add(formatBytes(it)) }
                    }.joinToString(" · ")
                    ScreenTitle("$verb ${itemsLabel(count)}", sub, Modifier.padding(bottom = 16.dp))
                }
            }
            item(key = "drives") {
                val currentDrive = vm.currentDrive()
                LazyRow(
                    Modifier.fillMaxWidth().padding(bottom = 16.dp),
                    contentPadding = PaddingValues(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(vm.drives, key = { _, d -> d.key }) { _, d ->
                        val on = d.key == currentDrive?.key
                        Surface(
                            selected = on,
                            onClick = { vm.open(d.root) },
                            shape = CircleShape,
                            color = if (on) cs.primary else cs.surfaceContainerHigh,
                            contentColor = if (on) cs.onPrimary else cs.onSurfaceVariant,
                            modifier = Modifier.height(40.dp),
                        ) {
                            Box(Modifier.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                                Text(d.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                        }
                    }
                }
            }
            item(key = "crumbs") {
                val state = rememberLazyListState()
                LaunchedEffect(crumbs.size) { if (crumbs.isNotEmpty()) state.scrollToItem(crumbs.size - 1) }
                LazyRow(
                    Modifier.fillMaxWidth().padding(bottom = 16.dp),
                    state = state,
                    contentPadding = PaddingValues(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    itemsIndexed(crumbs) { i, (label, loc) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (i > 0) Icon(Icons.Rounded.ChevronRight, null, tint = cs.onSurfaceVariant, modifier = Modifier.padding(horizontal = 2.dp).size(16.dp))
                            val last = i == crumbs.size - 1
                            Surface(
                                onClick = { vm.open(loc) },
                                shape = CircleShape,
                                color = if (last) cs.primaryContainer else cs.surfaceContainer,
                                contentColor = if (last) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                modifier = Modifier.heightIn(min = 36.dp),
                            ) {
                                Box(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                                    Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
            val rowCount = vm.folders.size + 1
            when {
                vm.error != null -> item(key = "error") { EmptyState(vm.error.orEmpty()) }
                else -> {
                    itemsIndexed(vm.folders, key = { _, e -> e.loc.encode() }) { i, e ->
                        val moving = vm.sources.any { CopyEngine.samePlace(it, e.loc) }
                        ListRow(
                            title = e.name,
                            subtitle = if (moving) (if (copy) "Being copied" else "Being moved") else folderMeta(e),
                            leading = { FileIcon(e) },
                            trailing = { if (!moving) Icon(Icons.Rounded.ChevronRight, null, tint = cs.onSurfaceVariant) },
                            onClick = if (moving) null else ({ vm.open(e.loc) }),
                            modifier = Modifier.padding(bottom = 2.dp).groupItem(i, rowCount, cs.surfaceContainer),
                        )
                    }
                    item(key = "new") {
                        ListRow(
                            title = "New folder here",
                            leading = { DashedAddIcon() },
                            onClick = { newFolder = true },
                            modifier = Modifier.groupItem(rowCount - 1, rowCount, cs.surfaceContainer),
                        )
                    }
                }
            }
        }

        BottomScrim(Modifier.align(Alignment.BottomCenter), height = 230.dp)

        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, bottom = 28.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!copy && vm.crossDrive()) {
                Text(
                    "Another drive: the files are copied first, checked, and only then removed from ${vm.sourceFolderName}.",
                    modifier = Modifier.padding(horizontal = 8.dp),
                    fontSize = 13.sp, lineHeight = 18.sp, color = cs.onSurfaceVariant,
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Cancel", onClick = close, big = true)
                PillButton(
                    if (vm.busy) "Checking…" else "$verb to $target",
                    onClick = { askNotifications { vm.confirm() } },
                    style = PillStyle.ACCENT, big = true,
                    enabled = vm.canConfirm(),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    if (newFolder) {
        vm.current?.let { parent ->
            NewFolderDialog(parent, onDismiss = { newFolder = false }, onDone = { created ->
                newFolder = false
                vm.open(created)
            })
        }
    }

    if (vm.clashes.isNotEmpty()) ClashSheet(vm, copy)
}

private fun folderMeta(e: FileEntry): String =
    listOfNotNull(e.childCount?.let(::itemsLabel), formatWhen(e.modified).ifEmpty { null }).joinToString(" · ").ifEmpty { "Folder" }

/** The "New folder here" tile: a dashed outline with a plus. */
@Composable
private fun DashedAddIcon() {
    val color = MaterialTheme.colorScheme.outline
    Box(
        Modifier
            .size(44.dp)
            .drawBehind {
                drawRoundRect(
                    color = color,
                    cornerRadius = CornerRadius(14.dp.toPx()),
                    style = Stroke(width = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))),
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.Add, null, tint = MaterialTheme.colorScheme.onSurface)
    }
}

/** "Same name already in Documents": one clash at a time, with Replace / Keep both / Skip. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClashSheet(vm: MoveVm, copy: Boolean) {
    val cs = MaterialTheme.colorScheme
    val dark = LocalIsDark.current
    val clash = vm.clashes.getOrNull(vm.clashIndex) ?: return
    val total = vm.clashes.size
    val left = total - vm.clashIndex - 1
    val sheetColor = if (dark) cs.surfaceContainerLow else cs.surfaceContainerLowest
    val cardColor = if (dark) cs.surfaceContainerHigh else cs.surfaceContainer
    val srcIsDir = vm.isDir(clash.source)
    val existingIsDir = vm.isDir(clash.existing)
    val destName = vm.crumbs().lastOrNull()?.first ?: clash.existing.parent()?.name.orEmpty()
    val sourceEntry = FileEntry(clash.source, clash.source.name, srcIsDir, clash.sourceSize, clash.sourceModified)

    var pick by remember(clash) { mutableStateOf(if (clash.sameContents) Resolution.SKIP else Resolution.KEEP_BOTH) }
    var same by remember { mutableStateOf(true) }

    ModalBottomSheet(
        onDismissRequest = { vm.stopClashes() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 34.dp, topEnd = 34.dp),
        containerColor = sheetColor,
        contentColor = cs.onSurface,
    ) {
        Column(
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 18.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(Modifier.padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                FileIcon(sourceEntry, thumbnails = clash.source is LocalLoc)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Same name already in $destName", fontSize = 20.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "${clash.source.name} · ${vm.clashIndex + 1} of $total ${if (total == 1) "clash" else "clashes"}",
                        fontSize = 14.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val existingNewer = clash.existingModified > clash.sourceModified
                val sourceNewer = clash.sourceModified > clash.existingModified
                CompareCard("Already there", if (existingIsDir) "Folder" else formatBytes(clash.existingSize), clash.existingModified, existingNewer, cardColor)
                CompareCard(if (copy) "Copying in" else "Moving in", if (srcIsDir) "Folder" else formatBytes(clash.sourceSize), clash.sourceModified, sourceNewer, cardColor)
            }
            val checkNote = when {
                srcIsDir && existingIsDir -> "Both are folders."
                srcIsDir != existingIsDir -> "One is a folder and the other a file."
                clash.sameContents && (clash.source is LocalLoc && clash.existing is LocalLoc) -> "Same contents (checked byte by byte)."
                clash.sameContents -> "Same size, and the start and end match."
                clash.sourceSize != clash.existingSize -> "Contents differ (the sizes aren't the same)."
                clash.source is LocalLoc && clash.existing is LocalLoc -> "Contents differ (checked byte by byte)."
                else -> "Contents differ."
            }
            Text(checkNote, modifier = Modifier.padding(horizontal = 4.dp), fontSize = 13.sp, color = cs.onSurfaceVariant)

            val trashed = clash.existing is LocalLoc && vm.useTrash
            val replaceText = when {
                srcIsDir && existingIsDir -> if (trashed) "Merges them; old files with the same names go to Trash" else "Merges them; old files with the same names are deleted"
                else -> {
                    val which = if (clash.existingModified > clash.sourceModified) "The copy already there" else "The older copy"
                    if (trashed) "$which goes to Trash, not gone for good" else "$which is deleted"
                }
            }
            val keepName = vm.keepBothName(clash.source.name, srcIsDir)
            val options = buildList {
                if (srcIsDir == existingIsDir) add(Triple(Resolution.REPLACE, "Replace", replaceText))
                add(Triple(Resolution.KEEP_BOTH, "Keep both", "${if (copy) "Copies" else "Moves"} in as $keepName"))
                add(Triple(Resolution.SKIP, "Skip", if (copy) "Don't copy this one" else "Leave this one in ${vm.sourceFolderName}"))
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                options.forEachIndexed { i, (res, title, desc) ->
                    val on = pick == res
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .groupItem(i, options.size, cardColor)
                            .selectable(selected = on, role = Role.RadioButton, onClick = { pick = res })
                            .heightIn(min = 60.dp)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        RadioDot(on)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            Text(desc, fontSize = 13.sp, color = cs.onSurfaceVariant)
                        }
                    }
                }
            }
            if (left > 0) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .toggleable(value = same, role = Role.Checkbox, onValueChange = { same = it })
                        .heightIn(min = 44.dp)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RoundCheck(same)
                    Text(if (left == 1) "Do the same for the other clash" else "Do the same for the other $left clashes", fontSize = 15.sp)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Stop", onClick = { vm.stopClashes() }, big = true)
                PillButton("Continue", onClick = { vm.resolve(pick, applyToRest = left > 0 && same) }, style = PillStyle.ACCENT, big = true, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun RowScope.CompareCard(title: String, size: String, modified: Long, newer: Boolean, color: androidx.compose.ui.graphics.Color) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.weight(1f).clip(RoundedCornerShape(22.dp)).background(color).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(
            if (modified > 0) "$size\n${formatDateTime(modified)}" else size,
            fontSize = 13.sp, lineHeight = 18.sp, color = cs.onSurfaceVariant,
        )
        if (newer) {
            Box(Modifier.clip(CircleShape).background(cs.primaryContainer).padding(horizontal = 10.dp, vertical = 3.dp)) {
                Text("Newer", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = cs.onPrimaryContainer)
            }
        }
    }
}

@Composable
private fun RadioDot(on: Boolean) {
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier.size(24.dp).clip(CircleShape).border(2.dp, if (on) cs.primary else cs.outline, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (on) Box(Modifier.size(12.dp).clip(CircleShape).background(cs.primary))
    }
}

/** A drive chip: a phone volume or a saved network location. */
private data class Drive(val key: String, val label: String, val root: Loc)

/** Where we are, what is in it, and the clash walk-through. */
private class MoveVm(app: Application, val sources: List<Loc>, val copy: Boolean) : AndroidViewModel(app) {
    private val sourceFolder: Loc? = sources.firstOrNull()?.parent()

    var sourceFolderName by mutableStateOf(sourceFolder?.name.orEmpty())
        private set
    var totalBytes by mutableStateOf<Long?>(null)
        private set
    var drives by mutableStateOf<List<Drive>>(emptyList())
        private set
    var current by mutableStateOf<Loc?>(null)
        private set
    var folders by mutableStateOf<List<FileEntry>>(emptyList())
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var useTrash by mutableStateOf(true)
        private set

    /** Shown as a toast, then cleared by the screen. */
    var message by mutableStateOf<String?>(null)

    /** Set once the copy or move is queued: the screen goes to that folder. */
    var started by mutableStateOf<Loc?>(null)
        private set

    var clashes by mutableStateOf<List<Clash>>(emptyList())
        private set
    var clashIndex by mutableStateOf(0)
        private set
    private val resolutions = LinkedHashMap<String, Resolution>()
    private var destNames: Set<String> = emptySet()
    private var dirs: Map<Loc, Boolean> = emptyMap()
    private var showHidden = false
    private var listing: Job? = null

    init {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val settings = SettingsStore.get(ctx)
            useTrash = settings.useTrash
            showHidden = settings.showHidden
            drives = withContext(Dispatchers.IO) { loadDrives() }
            sourceFolder?.let { f -> sourceFolderName = withContext(Dispatchers.IO) { FileOps.placeName(ctx, f) } }
            val start = sourceFolder?.takeIf { f -> drives.any { CopyEngine.isInsideOrSame(f, it.root) } } ?: drives.firstOrNull()?.root
            if (start != null) open(start) else error = "No drives to copy to."
        }
        viewModelScope.launch {
            dirs = withContext(Dispatchers.IO) {
                sources.associateWith { runCatching { Sources.of(it).stat(it.path)?.isDir }.getOrNull() == true }
            }
            totalBytes = totalSizeOf(sources)
        }
    }

    private fun loadDrives(): List<Drive> {
        val ctx = getApplication<Application>()
        val volumes = runCatching { Volumes.list(ctx) }.getOrDefault(emptyList())
        val local = volumes.map { v ->
            val twin = volumes.count { it.label == v.label } > 1
            Drive("v:" + v.id, if (twin && v.description.isNotBlank()) "${v.label} · ${v.description}" else v.label, LocalLoc(v.path))
        }
        val net = NetworkCatalog.places.value.map { Drive("n:" + it.id, it.name, NetLoc(it.id, it.rootPath)) }
        return local + net
    }

    fun isDir(loc: Loc): Boolean = dirs[loc] ?: folders.any { CopyEngine.samePlace(it.loc, loc) && it.isDir }

    fun currentDrive(): Drive? {
        val c = current ?: return null
        return drives.filter { CopyEngine.isInsideOrSame(c, it.root) }.maxByOrNull { it.root.path.length }
    }

    /** Drive name, then each folder down to the current one. */
    fun crumbs(): List<Pair<String, Loc>> {
        val c = current ?: return emptyList()
        val d = currentDrive() ?: return listOf(c.name to c)
        val out = mutableListOf(d.label to d.root)
        var loc = d.root
        c.path.removePrefix(d.root.path.trimEnd('/')).split('/').filter { it.isNotEmpty() }.forEach { seg ->
            loc = loc.child(seg)
            out += seg to loc
        }
        return out
    }

    fun canGoUp(): Boolean {
        val c = current ?: return false
        val d = currentDrive() ?: return false
        return !CopyEngine.samePlace(c, d.root)
    }

    fun goUp() {
        current?.parent()?.let { open(it) }
    }

    fun open(loc: Loc) {
        current = loc
        error = null
        listing?.cancel()
        listing = viewModelScope.launch {
            try {
                val list = withContext(Dispatchers.IO) { Sources.of(loc).list(loc.path) }
                folders = list.filter { it.isDir && (showHidden || !it.hidden) }
                    .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            } catch (e: CancellationException) {
                // A newer open() took over; it shows its own result.
                throw e
            } catch (e: Exception) {
                folders = emptyList()
                error = e.message ?: "Couldn't open this folder."
            }
        }
    }

    fun crossDrive(): Boolean {
        val src = sourceFolder ?: return false
        val c = current ?: return false
        val srcDrive = drives.filter { CopyEngine.isInsideOrSame(src, it.root) }.maxByOrNull { it.root.path.length }
        return srcDrive?.key != currentDrive()?.key
    }

    fun canConfirm(): Boolean {
        val c = current ?: return false
        if (busy || sources.isEmpty() || error != null) return false
        // Not into one of the folders being moved or copied, nor (for a move) where they already are.
        if (sources.any { CopyEngine.isInsideOrSame(c, it) }) return false
        if (!copy && sourceFolder != null && CopyEngine.samePlace(c, sourceFolder)) return false
        return true
    }

    fun confirm() {
        val dest = current ?: return
        if (!canConfirm()) return
        busy = true
        viewModelScope.launch {
            try {
                val ctx = getApplication<Application>()
                val found = FileOps.findClashes(ctx, sources, dest)
                destNames = withContext(Dispatchers.IO) { runCatching { Sources.of(dest).list(dest.path).mapTo(HashSet()) { it.name } }.getOrDefault(emptySet()) }
                resolutions.clear()
                if (found.isEmpty()) start() else {
                    clashIndex = 0
                    clashes = found
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "Couldn't check the folder. Try again."
            } finally {
                busy = false
            }
        }
    }

    fun keepBothName(name: String, isDir: Boolean): String = NameRules.keepBothName(name, isDir, destNames)

    fun resolve(pick: Resolution, applyToRest: Boolean) {
        val now = clashes.getOrNull(clashIndex) ?: return
        resolutions[now.source.encode()] = pick
        if (applyToRest) {
            clashes.drop(clashIndex + 1).forEach { resolutions[it.source.encode()] = pick }
        } else if (clashIndex + 1 < clashes.size) {
            clashIndex++
            return
        }
        clashes = emptyList()
        start()
    }

    fun stopClashes() {
        clashes = emptyList()
        clashIndex = 0
        resolutions.clear()
    }

    private fun start() {
        val dest = current ?: return
        FileOps.copyOrMove(getApplication(), sources, dest, move = !copy, resolutions = resolutions.toMap(), defaultResolution = Resolution.KEEP_BOTH)
        started = dest
    }
}
