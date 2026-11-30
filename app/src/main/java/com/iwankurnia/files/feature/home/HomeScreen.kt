package com.iwankurnia.files.feature.home

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Eject
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Laptop
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.SdCard
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.iwankurnia.files.core.data.AppSettings
import com.iwankurnia.files.core.data.NetworkCatalog
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.data.Volume
import com.iwankurnia.files.core.data.VolumeKind
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.NetLoc
import com.iwankurnia.files.core.model.encode
import com.iwankurnia.files.core.ui.BottomBarPadding
import com.iwankurnia.files.core.ui.BottomScrim
import com.iwankurnia.files.core.ui.TitleSpace
import com.iwankurnia.files.core.ui.Cookie9
import com.iwankurnia.files.core.ui.EmptyState
import com.iwankurnia.files.core.ui.FileIcon
import com.iwankurnia.files.core.ui.Group
import com.iwankurnia.files.core.ui.ListRow
import com.iwankurnia.files.core.ui.LocalKindColors
import com.iwankurnia.files.core.ui.MainNavBar
import com.iwankurnia.files.core.ui.MainTab
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.RoundIconButton
import com.iwankurnia.files.core.ui.ScreenTitle
import com.iwankurnia.files.core.ui.SectionCap
import com.iwankurnia.files.core.ui.ThinBar
import com.iwankurnia.files.core.ui.Tone
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.formatCount
import com.iwankurnia.files.core.ui.parallaxTitle
import com.iwankurnia.files.feature.browse.TileIcon
import com.iwankurnia.files.feature.browse.data.Category
import com.iwankurnia.files.feature.browse.ops.OpProgressCard
import com.iwankurnia.files.feature.browse.parentLabel
import com.iwankurnia.files.feature.browse.recentWhen
import com.iwankurnia.files.nav.NetworkRoute
import com.iwankurnia.files.nav.AddLocationRoute
import com.iwankurnia.files.nav.BrowseRoute
import com.iwankurnia.files.nav.CategoryRoute
import com.iwankurnia.files.nav.DetailsRoute
import com.iwankurnia.files.nav.Opener
import com.iwankurnia.files.nav.SearchRoute
import com.iwankurnia.files.nav.SendToPcRoute
import com.iwankurnia.files.nav.SettingsRoute
import com.iwankurnia.files.nav.TrashRoute
import com.iwankurnia.files.nav.VaultRoute

/** Home (Main.dc.html + MainLower.dc.html): search, recent files, categories, storage, network, vault, Send to PC. */
@Composable
fun HomeScreen(nav: NavController) {
    val context = LocalContext.current
    val vm: HomeViewModel = viewModel()
    val s by vm.state.collectAsStateWithLifecycle()
    val places by NetworkCatalog.placesFlow.collectAsStateWithLifecycle()
    val settings by SettingsStore.flow(context).collectAsStateWithLifecycle(initialValue = AppSettings())
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }

    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .statusBarsPadding()
                .padding(start = 12.dp, end = 12.dp, top = 16.dp)
                .navigationBarsPadding()
                .padding(bottom = BottomBarPadding),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            Header(s, onSettings = { nav.navigate(SettingsRoute) }, Modifier.parallaxTitle(scroll))
            SearchPill { nav.navigate(SearchRoute) }
            RecentSection(
                s,
                onSeeAll = { nav.navigate(CategoryRoute("RECENT")) },
                onOpen = { Opener.open(nav, context, it, settings.builtInViewers) },
                onDetails = { nav.navigate(DetailsRoute(it.loc.encode())) },
            )
            CategoriesSection(s) { tile ->
                when (tile) {
                    HomeTile.DOWNLOADS -> nav.navigate(BrowseRoute(LocalLoc(vm.downloadsPath).encode()))
                    HomeTile.TRASH -> nav.navigate(TrashRoute)
                    else -> nav.navigate(CategoryRoute(tile.category!!.name))
                }
            }
            StorageSection(s, onOpen = { nav.navigate(BrowseRoute(LocalLoc(it.path).encode())) }, onEject = { openStorageSettings(context) })

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    SectionCap("Network", Modifier.weight(1f))
                    // The Network screen: saved places with their status, and servers found on this Wi-Fi.
                    PillButton("Manage", { nav.navigate(NetworkRoute) })
                }
                Group {
                    places.forEach { p ->
                        item {
                            ListRow(
                                title = p.name, subtitle = p.detail,
                                leading = { TileIcon(Icons.Rounded.Dns) },
                                onClick = { nav.navigate(BrowseRoute(NetLoc(p.id, p.rootPath).encode())) },
                            )
                        }
                    }
                    item {
                        val cs = MaterialTheme.colorScheme
                        ListRow(
                            title = "Add a location", subtitle = "SMB, SFTP or WebDAV on your own network",
                            leading = { TileIcon(Icons.Rounded.Add, cs.primaryContainer, cs.onPrimaryContainer) },
                            onClick = { nav.navigate(AddLocationRoute()) },
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionCap("Private")
                Group {
                    item {
                        val cs = MaterialTheme.colorScheme
                        ListRow(
                            title = "Vault", subtitle = "Encrypted, hidden from other apps",
                            leading = { TileIcon(Icons.Rounded.Lock, cs.primaryContainer, cs.onPrimaryContainer) },
                            onClick = { nav.navigate(VaultRoute) },
                        )
                    }
                }
            }

            SendToPcCard { nav.navigate(SendToPcRoute) }
        }

        BottomScrim(Modifier.align(Alignment.BottomCenter))
        Column(Modifier.align(Alignment.BottomCenter)) {
            OpProgressCard(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 4.dp))
            MainNavBar(nav, MainTab.HOME)
        }
    }
}

@Composable
private fun Header(s: HomeViewModel.UiState, onSettings: () -> Unit, modifier: Modifier = Modifier) {
    val internal = s.internal
    val sub = if (internal != null && internal.totalBytes > 0) {
        "Phone · ${formatBytes(internal.freeBytes)} free of ${formatBytes(internal.totalBytes)}"
    } else {
        "Phone"
    }
    // Settings stays level with the title text: the title adds no space of its own (gapBelow covers
    // it) and the row carries the rest, so with Home's 22 dp gap the content starts at the same 60 %.
    Row(modifier.fillMaxWidth().padding(end = 8.dp, bottom = TitleSpace.AFTER + TitleSpace.GAP - 22.dp), verticalAlignment = Alignment.Bottom) {
        ScreenTitle("Files", sub, Modifier.weight(1f), gapBelow = TitleSpace.AFTER + TitleSpace.GAP)
        RoundIconButton(Icons.Rounded.Settings, "Settings", onSettings)
    }
}

@Composable
private fun SearchPill(onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = cs.surfaceContainerHigh,
        contentColor = cs.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().height(56.dp),
    ) {
        Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(22.dp))
            Text("Search files and folders", fontSize = 16.sp)
        }
    }
}

@Composable
private fun RecentSection(
    s: HomeViewModel.UiState,
    onSeeAll: () -> Unit,
    onOpen: (FileEntry) -> Unit,
    onDetails: (FileEntry) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Recent", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
            PillButton("See all", onSeeAll)
        }
        val recent = s.recent
        when {
            recent == null -> Spacer(Modifier.height(150.dp))
            recent.isEmpty() -> EmptyState("Files you add or change show up here.")
            else -> LazyRow(
                contentPadding = PaddingValues(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(recent, key = { it.loc.path }) { e ->
                    RecentCard(e, "${parentLabel(e.loc.path, s.roots)} · ${recentWhen(e.modified, s.now)}", { onOpen(e) }, { onDetails(e) })
                }
            }
        }
    }
}

@Composable
private fun RecentCard(e: FileEntry, meta: String, onClick: () -> Unit, onLongClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier
            .width(128.dp)
            .clip(RoundedCornerShape(22.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, role = Role.Button),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // The fixed 128 × 108 wins over FileIcon's own size(); `size` only scales its label.
        FileIcon(e, Modifier.size(128.dp, 108.dp), size = 62.dp, shape = RoundedCornerShape(22.dp))
        Text(
            e.name, modifier = Modifier.padding(horizontal = 4.dp),
            fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(meta, modifier = Modifier.padding(horizontal = 4.dp), fontSize = 12.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The eight category tiles, in the design's order. */
private enum class HomeTile(val label: String, val icon: ImageVector, val kind: FileKind, val category: Category?) {
    IMAGES("Images", Icons.Rounded.Image, FileKind.IMAGE, Category.IMAGE),
    VIDEOS("Videos", Icons.Rounded.Movie, FileKind.VIDEO, Category.VIDEO),
    AUDIO("Audio", Icons.Rounded.MusicNote, FileKind.AUDIO, Category.AUDIO),
    DOCUMENTS("Documents", Icons.Rounded.Description, FileKind.DOC, Category.DOCUMENTS),
    DOWNLOADS("Downloads", Icons.Rounded.Download, FileKind.FOLDER, null),
    ARCHIVES("Archives", Icons.Rounded.Archive, FileKind.ARCHIVE, Category.ARCHIVE),
    APKS("APKs", Icons.Rounded.Android, FileKind.APK, Category.APK),
    TRASH("Trash", Icons.Rounded.Delete, FileKind.TEXT, null),
}

@Composable
private fun CategoriesSection(s: HomeViewModel.UiState, onTile: (HomeTile) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val kc = LocalKindColors.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Categories", style = MaterialTheme.typography.titleLarge, color = cs.onSurface, modifier = Modifier.padding(horizontal = 8.dp))
        HomeTile.entries.chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { tile ->
                    val count = when (tile) {
                        HomeTile.DOWNLOADS -> s.downloads
                        HomeTile.TRASH -> s.trash
                        else -> tile.category?.let { s.counts?.get(it) }
                    }
                    CategoryTile(tile.label, tile.icon, kc.of(tile.kind, cs), count, Modifier.weight(1f)) { onTile(tile) }
                }
            }
        }
    }
}

@Composable
private fun CategoryTile(label: String, icon: ImageVector, tone: Tone, count: Int?, modifier: Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier
            .clip(RoundedCornerShape(24.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 2.dp, end = 2.dp, top = 10.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(60.dp).clip(Cookie9).background(tone.container), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = tone.content, modifier = Modifier.size(26.dp))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(count?.let(::formatCount) ?: "", fontSize = 12.sp, color = cs.onSurfaceVariant, maxLines = 1)
        }
    }
}

@Composable
private fun StorageSection(s: HomeViewModel.UiState, onOpen: (Volume) -> Unit, onEject: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionCap("Storage")
        when {
            !s.volumesLoaded -> Spacer(Modifier.height(96.dp))
            s.volumes.isEmpty() -> EmptyState("No storage is available right now.")
            else -> Group {
                s.volumes.forEach { v -> item { StorageRow(v, s.internalBytes, { onOpen(v) }, onEject) } }
            }
        }
    }
}

@Composable
private fun StorageRow(v: Volume, internalBytes: Map<FileKind, Long>?, onClick: () -> Unit, onEject: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val kc = LocalKindColors.current
    val title = when (v.kind) {
        VolumeKind.INTERNAL -> "Internal storage"
        else -> listOf(v.label, v.description).filter { it.isNotBlank() }.joinToString(" · ")
    }
    val icon = when (v.kind) {
        VolumeKind.INTERNAL -> Icons.Rounded.PhoneAndroid
        VolumeKind.SD -> Icons.Rounded.SdCard
        VolumeKind.USB -> Icons.Rounded.Usb
    }
    val total = v.totalBytes.coerceAtLeast(1)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        TileIcon(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (v.kind == VolumeKind.INTERNAL && internalBytes != null) {
                val parts = listOf(FileKind.IMAGE, FileKind.VIDEO, FileKind.APK, FileKind.AUDIO).map { k ->
                    (internalBytes[k] ?: 0L) to kc.mark(k, cs)
                }
                val other = (v.usedBytes - parts.sumOf { it.first }).coerceAtLeast(0)
                SegmentBar((parts + (other to cs.outline)).map { (b, c) -> (b.toFloat() / total) to c })
            } else {
                ThinBar(v.usedBytes.toFloat() / total, color = cs.primary)
            }
            Text(
                "${formatBytes(v.usedBytes)} used · ${formatBytes(v.freeBytes)} free",
                fontSize = 13.sp, lineHeight = 17.sp, color = cs.onSurfaceVariant,
            )
        }
        if (v.kind == VolumeKind.USB) {
            RoundIconButton(Icons.Rounded.Eject, "Eject USB drive", onEject, Modifier.padding(top = 2.dp))
        }
    }
}

/** The storage bar split by kind, with the design's 2 dp gaps; fractions are of the whole volume. */
@Composable
private fun SegmentBar(segments: List<Pair<Float, Color>>) {
    val shown = segments.filter { it.first > 0.002f }
    val rest = (1f - shown.sumOf { it.first.toDouble() }.toFloat())
    Row(
        Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        shown.forEach { (f, c) -> Box(Modifier.weight(f).fillMaxHeight().background(c)) }
        if (rest > 0.001f) Spacer(Modifier.weight(rest))
    }
}

@Composable
private fun SendToPcCard(onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(28.dp),
        color = cs.primaryContainer,
        contentColor = cs.onPrimaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(start = 20.dp, end = 18.dp, top = 18.dp, bottom = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Send to PC", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text("Open a link on your computer and drop files both ways. Same Wi-Fi only.", fontSize = 13.sp, lineHeight = 18.sp)
            }
            Box(Modifier.size(52.dp).clip(CircleShape).background(cs.primary), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Laptop, contentDescription = null, tint = cs.onPrimary, modifier = Modifier.size(24.dp))
            }
        }
    }
}

/** Apps can't unmount drives; Android's storage settings can. */
private fun openStorageSettings(context: Context) {
    val intent = Intent(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
        Toast.makeText(context, "Pick the USB drive, then Eject.", Toast.LENGTH_LONG).show()
    } catch (_: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "Open Settings › Storage to eject the drive.", Toast.LENGTH_LONG).show()
        }
    }
}
