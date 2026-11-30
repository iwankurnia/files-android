package com.iwankurnia.files.feature.browse

import android.app.Application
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.iwankurnia.files.core.data.Volumes
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.encode
import com.iwankurnia.files.core.model.encodeLocs
import com.iwankurnia.files.core.ui.BackButton
import com.iwankurnia.files.core.ui.BottomBarPadding
import com.iwankurnia.files.core.ui.BottomScrim
import com.iwankurnia.files.core.ui.ChoicePill
import com.iwankurnia.files.core.ui.EmptyState
import com.iwankurnia.files.core.ui.FileIcon
import com.iwankurnia.files.core.ui.ListRow
import com.iwankurnia.files.core.ui.MainNavBar
import com.iwankurnia.files.core.ui.MainTab
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.RoundIconButton
import com.iwankurnia.files.core.ui.ScreenTitle
import com.iwankurnia.files.core.ui.parallaxTitle
import com.iwankurnia.files.feature.browse.ops.NewFolderDialog
import com.iwankurnia.files.feature.browse.ops.OpProgressCard
import com.iwankurnia.files.nav.BrowseRoute
import com.iwankurnia.files.nav.Opener
import com.iwankurnia.files.nav.SelectRoute

/** A folder (Browse.dc.html, FolderDownload.dc.html, NetworkFolder.dc.html). [loc] null = the phone's internal storage. */
@Composable
fun BrowseScreen(nav: NavController, loc: String?) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: BrowseViewModel = viewModel(key = "browse:$loc") { BrowseViewModel(app, loc) }
    val s by vm.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.onResume() }
    var newFolder by rememberSaveable { mutableStateOf(false) }

    val open: (FileEntry) -> Unit = { Opener.open(nav, context, it, s.builtInViewers) }
    val select: (FileEntry?) -> Unit = { e ->
        nav.navigate(SelectRoute(vm.loc.encode(), e?.let { listOf(it.loc).encodeLocs() } ?: ""))
    }
    val jump: (Loc) -> Unit = { target -> if (target != vm.loc) jumpTo(nav, target) }

    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val padding = PaddingValues(start = 12.dp, end = 12.dp, top = top + 8.dp, bottom = bottom + BottomBarPadding + 20.dp)

    val back = dropUnlessResumed { nav.popBackStack() }
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val header: @Composable (Modifier) -> Unit = { titleModifier ->
        BrowseHeader(
            s,
            titleModifier = titleModifier,
            onBack = back,
            onToggleView = { vm.setGrid(!s.grid) },
            onSelect = { select(null) },
            onCrumb = jump,
            onSort = vm::setSort,
            onFlip = vm::flipOrder,
        )
    }
    val list = s.items

    Box(Modifier.fillMaxSize()) {
        if (s.grid && !list.isNullOrEmpty()) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                state = gridState,
                contentPadding = padding,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                item(key = "header", span = { GridItemSpan(maxLineSpan) }) { header(Modifier.parallaxTitle(gridState, "header")) }
                items(list, key = { it.loc.path }) { e ->
                    BigTile(e, entryShort(e), onClick = { open(e) }, onLongClick = { select(e) })
                }
            }
        } else {
            LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize(), state = listState) {
                item(key = "header") { header(Modifier.parallaxTitle(listState, "header")) }
                when {
                    s.error != null -> item(key = "error") { ErrorState(s.error!!, onRetry = vm::reload, detail = s.errorDetail) }
                    list == null -> item(key = "loading") { LoadingState() }
                    list.isEmpty() -> item(key = "empty") { EmptyState("Nothing in this folder yet.") }
                    else -> itemsIndexed(list, key = { _, e -> e.loc.path }) { i, e ->
                        GroupItem(i, list.size) {
                            ListRow(
                                title = e.name,
                                subtitle = entryMeta(e, s.now),
                                leading = { FileIcon(e) },
                                onClick = { open(e) },
                                onLongClick = { select(e) },
                            )
                        }
                    }
                }
            }
        }

        BottomScrim(Modifier.align(Alignment.BottomCenter))
        Column(Modifier.align(Alignment.BottomCenter)) {
            OpProgressCard(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 4.dp))
            MainNavBar(
                nav, MainTab.BROWSE,
                leadingIcon = Icons.Rounded.CreateNewFolder,
                leadingDescription = "New folder",
                onLeading = { newFolder = true },
            )
        }
    }

    if (newFolder) {
        NewFolderDialog(vm.loc, onDismiss = { newFolder = false }, onDone = { newFolder = false; vm.reload() })
    }
}

/** Back to a crumb already on the back stack, else open it. */
private fun jumpTo(nav: NavController, target: Loc) {
    val enc = target.encode()
    if (runCatching { nav.popBackStack(BrowseRoute(enc), inclusive = false) }.getOrDefault(false)) return
    val isInternalRoot = target is LocalLoc && target.path.trimEnd('/') == Volumes.internalRoot().trimEnd('/')
    if (isInternalRoot && runCatching { nav.popBackStack(BrowseRoute(), inclusive = false) }.getOrDefault(false)) return
    nav.navigate(BrowseRoute(enc))
}

@Composable
private fun BrowseHeader(
    s: BrowseViewModel.UiState,
    titleModifier: Modifier,
    onBack: () -> Unit,
    onToggleView: () -> Unit,
    onSelect: () -> Unit,
    onCrumb: (Loc) -> Unit,
    onSort: (SortKey) -> Unit,
    onFlip: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // The top row and the title are one block, so they drift and fade together.
        Column(titleModifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BackButton(onBack)
            Spacer(Modifier.weight(1f))
            RoundIconButton(
                icon = if (s.grid) Icons.AutoMirrored.Rounded.List else Icons.Rounded.GridView,
                contentDescription = if (s.grid) "Show as list" else "Show as grid",
                onClick = onToggleView,
            )
            PillButton("Select", onSelect, enabled = !s.items.isNullOrEmpty())
        }
        ScreenTitle(s.title, s.subtitle.ifEmpty { null })
        }
        if (s.crumbs.isNotEmpty()) Crumbs(s.crumbs, onCrumb)
        SortRow(s.sort, s.ascending, onSort, onFlip)
    }
}

@Composable
private fun Crumbs(crumbs: List<Crumb>, onCrumb: (Loc) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    // Keep the deepest folder in view.
    LaunchedEffect(crumbs) { snapshotFlow { scroll.maxValue }.collect { scroll.scrollTo(it) } }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        crumbs.forEachIndexed { i, c ->
            if (i > 0) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(16.dp))
            val last = i == crumbs.lastIndex
            Surface(
                onClick = { onCrumb(c.loc) },
                shape = CircleShape,
                color = if (last) cs.primaryContainer else cs.surfaceContainer,
                contentColor = if (last) cs.onPrimaryContainer else cs.onSurfaceVariant,
                modifier = Modifier.height(36.dp),
            ) {
                Box(Modifier.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                    Text(c.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun SortRow(sort: SortKey, ascending: Boolean, onSort: (SortKey) -> Unit, onFlip: () -> Unit) {
    val word = sort.word(ascending)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(start = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SortKey.entries.forEach { k ->
                ChoicePill(
                    k.label, selected = k == sort, onClick = { onSort(k) },
                    modifier = Modifier.semantics { role = Role.RadioButton; selected = k == sort },
                )
            }
        }
        ChoicePill(
            word, selected = false, onClick = onFlip,
            leading = if (ascending) Icons.Rounded.ArrowDownward else Icons.Rounded.ArrowUpward,
            modifier = Modifier.semantics { contentDescription = "Order: $word. Tap to reverse." },
        )
    }
}
