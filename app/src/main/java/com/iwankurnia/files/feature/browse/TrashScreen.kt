package com.iwankurnia.files.feature.browse

import android.app.Application
import android.content.IntentSender
import android.widget.Toast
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.ui.BackButton
import com.iwankurnia.files.core.ui.BottomScrim
import com.iwankurnia.files.core.ui.EmptyState
import com.iwankurnia.files.core.ui.FileIcon
import com.iwankurnia.files.core.ui.NoteCard
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.core.ui.RoundIconButton
import com.iwankurnia.files.core.ui.ScreenTitle
import com.iwankurnia.files.core.ui.SectionTitle
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.itemsLabel
import com.iwankurnia.files.core.ui.parallaxTitle
import com.iwankurnia.files.feature.browse.ops.ConfirmDeleteDialog
import com.iwankurnia.files.feature.browse.ops.FileOps
import com.iwankurnia.files.feature.browse.ops.MediaTrash
import com.iwankurnia.files.feature.browse.ops.TrashText
import com.iwankurnia.files.feature.browse.ops.TrashedItem
import com.iwankurnia.files.feature.browse.ops.groupItem
import com.iwankurnia.files.feature.browse.ops.rememberIntentSenderLauncher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Android's own bin (Trash.dc.html): everything trashed on the phone, with restore and empty. */
@Composable
fun TrashScreen(nav: NavController) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: TrashVm = viewModel(key = "trash") { TrashVm(app) }
    val cs = MaterialTheme.colorScheme
    var confirmEmpty by remember { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.load() }

    val launchSystem = rememberIntentSenderLauncher { ok -> vm.afterSystemRequest(ok) }
    LaunchedEffect(vm.request) {
        val sender = vm.request ?: return@LaunchedEffect
        vm.request = null
        launchSystem(sender)
    }
    LaunchedEffect(vm.message) {
        val m = vm.message ?: return@LaunchedEffect
        Toast.makeText(context, m, Toast.LENGTH_LONG).show()
        vm.message = null
    }

    val now = remember(vm.items) { System.currentTimeMillis() }
    val items = vm.items
    val groups = items.groupBy { TrashText.group(TrashText.daysLeft(it.expiresAt, now)) }
        .let { g -> listOf("Going this week", "Later").mapNotNull { t -> g[t]?.let { t to it } } }

    Box(Modifier.fillMaxSize().background(cs.surface)) {
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val listState = rememberLazyListState()
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = top + 12.dp, bottom = bottom + 150.dp),
        ) {
            // The top row and the title are one block, so they drift and fade together.
            item(key = "header") {
                Column(Modifier.fillMaxWidth().parallaxTitle(listState, "header")) {
                    Box(Modifier.fillMaxWidth().padding(bottom = 16.dp)) { BackButton(onClick = dropUnlessResumed { nav.popBackStack() }) }
                    val summary = when {
                        vm.loading && items.isEmpty() -> null
                        items.isEmpty() -> "Nothing in here"
                        else -> "${itemsLabel(items.size)} · ${formatBytes(items.sumOf { it.size })} you can get back"
                    }
                    ScreenTitle("Trash", summary, Modifier.padding(bottom = 16.dp))
                }
            }
            item(key = "note") {
                NoteCard(
                    "This is Android's own bin, so photos you delete in Gallery wait here too. " +
                        "Each item goes for good 30 days after it was trashed.",
                    Modifier.padding(bottom = 16.dp),
                )
            }
            when {
                vm.error != null -> item(key = "error") { EmptyState(vm.error.orEmpty()) }
                !vm.loading && items.isEmpty() -> item(key = "empty") { EmptyState("Trash is empty.") }
            }
            groups.forEach { (title, list) ->
                item(key = "h:$title") { SectionTitle(title, Modifier.padding(top = 8.dp, bottom = 8.dp)) }
                itemsIndexed(list, key = { _, it -> it.uri.toString() }) { i, item ->
                    TrashRow(item, now, Modifier.padding(bottom = if (i == list.size - 1) 16.dp else 2.dp).groupItem(i, list.size, cs.surfaceContainer)) {
                        vm.restore(listOf(item))
                    }
                }
            }
        }

        BottomScrim(Modifier.align(Alignment.BottomCenter), height = 170.dp)

        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, bottom = 28.dp)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PillButton(
                "Restore all", onClick = { vm.restore(items) }, big = true,
                enabled = items.isNotEmpty() && !vm.busy, modifier = Modifier.weight(1f),
            )
            PillButton(
                "Empty trash", onClick = { confirmEmpty = true }, style = PillStyle.DANGER, big = true,
                enabled = items.isNotEmpty() && !vm.busy, modifier = Modifier.weight(1f),
            )
        }
    }

    if (confirmEmpty) {
        ConfirmDeleteDialog(items.size, onDismiss = { confirmEmpty = false }, onConfirm = {
            confirmEmpty = false
            vm.empty(items)
        })
    }
}

@Composable
private fun TrashRow(item: TrashedItem, now: Long, modifier: Modifier, onRestore: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val days = TrashText.daysLeft(item.expiresAt, now)
    val entry = FileEntry(LocalLoc(item.path), item.name, isDir = false, size = item.size, modified = item.modified)
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        FileIcon(entry, Modifier.alpha(0.85f))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(item.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, color = cs.onSurface)
            Text("From ${item.folder} · ${formatBytes(item.size)}", fontSize = 13.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item.expiresAt > 0) {
                val soon = TrashText.soon(days)
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(if (soon) cs.errorContainer else cs.surfaceContainerHigh)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        TrashText.chip(days), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        color = if (soon) cs.onErrorContainer else cs.onSurface,
                    )
                }
            }
        }
        RoundIconButton(
            Icons.Rounded.Restore, "Restore ${item.name}", onRestore,
            container = cs.primaryContainer, content = cs.onPrimaryContainer,
        )
    }
}

/** The trashed items, and restore / empty through MediaStore (directly, or with Android's confirmation). */
private class TrashVm(app: Application) : AndroidViewModel(app) {
    var items by mutableStateOf<List<TrashedItem>>(emptyList())
        private set
    var loading by mutableStateOf(true)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** A system confirmation to launch; the screen clears it when it does. */
    var request by mutableStateOf<IntentSender?>(null)

    /** Why a restore or empty failed; shown once (the reload after it would wipe [error]). */
    var message by mutableStateOf<String?>(null)

    fun load() {
        viewModelScope.launch {
            loading = true
            try {
                items = MediaTrash.trashed(getApplication())
                error = null
            } catch (e: Exception) {
                error = "Couldn't read Android's Trash. " + (e.message ?: "")
            } finally {
                loading = false
            }
        }
    }

    fun restore(list: List<TrashedItem>) = act {
        val uris = list.map { it.uri }
        val refused = MediaTrash.setTrashed(getApplication(), uris, trashed = false)
        if (refused.isNotEmpty()) request = MediaTrash.trashRequest(getApplication(), refused, trashed = false)
        refused.size < uris.size
    }

    fun empty(list: List<TrashedItem>) = act {
        val uris = list.map { it.uri }
        val refused = MediaTrash.deleteForever(getApplication(), uris)
        if (refused.isNotEmpty()) request = MediaTrash.deleteRequest(getApplication(), refused)
        refused.size < uris.size
    }

    fun afterSystemRequest(ok: Boolean) {
        if (ok) FileOps.notifyChanged()
        load()
    }

    /** Runs [block] off the main thread; it returns true when something changed. */
    private fun act(block: suspend () -> Boolean) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                val changed = withContext(Dispatchers.IO) { block() }
                if (changed) FileOps.notifyChanged()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "That didn't work. Try again."
            } finally {
                busy = false
                load()
            }
        }
    }
}
