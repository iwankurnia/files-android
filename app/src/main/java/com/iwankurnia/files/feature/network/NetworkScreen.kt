package com.iwankurnia.files.feature.network

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.iwankurnia.files.core.model.NetLoc
import com.iwankurnia.files.core.model.encode
import com.iwankurnia.files.core.ui.BackButton
import com.iwankurnia.files.core.ui.BottomBarPadding
import com.iwankurnia.files.core.ui.BottomScrim
import com.iwankurnia.files.core.ui.EmptyState
import com.iwankurnia.files.core.ui.Group
import com.iwankurnia.files.core.ui.ListRow
import com.iwankurnia.files.core.ui.NoteCard
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.core.ui.RoundIconButton
import com.iwankurnia.files.core.ui.ScreenTitle
import com.iwankurnia.files.core.ui.SectionCap
import com.iwankurnia.files.core.ui.parallaxTitle
import com.iwankurnia.files.feature.network.data.LocationKind
import com.iwankurnia.files.nav.AddLocationRoute
import com.iwankurnia.files.nav.BrowseRoute

/** Network locations (Network.dc.html): saved servers with their status, and what this Wi-Fi announces. */
@Composable
fun NetworkScreen(nav: NavController) {
    val vm: NetworkViewModel = viewModel()
    val s by vm.state.collectAsStateWithLifecycle()
    val access = rememberLocalNetworkAccess { ok -> if (ok) vm.refresh(true) }
    val context = LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh(hasLocalNetworkAccess(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { vm.pause() }
    LaunchedEffect(Unit) { if (!access.granted) access.request() }

    var deleting by rememberSaveable { mutableStateOf<String?>(null) }

    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .statusBarsPadding()
                .padding(start = 12.dp, end = 12.dp, top = 8.dp)
                .navigationBarsPadding()
                .padding(bottom = BottomBarPadding),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // The top row and the title are one block, so they drift and fade together.
            Column(Modifier.fillMaxWidth().parallaxTitle(scroll), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                BackButton(dropUnlessResumed { nav.popBackStack() })
                ScreenTitle("Network", "Your own computers and servers. No accounts, no cloud.")
            }

            if (!access.granted) {
                NoteCard(
                    title = "Allow Nearby devices",
                    text = "Files needs this permission to reach computers and servers on your Wi-Fi.",
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton("Allow", access.request, style = PillStyle.ACCENT)
                    PillButton("Open settings", access.openSettings)
                }
            }

            SectionCap("Saved")
            if (s.loaded && s.saved.isEmpty()) {
                EmptyCard("Nothing saved yet. Add a computer or server below, or pick one found on this Wi-Fi.")
            } else {
                Group {
                    s.saved.forEach { saved ->
                        item {
                            SavedRow(
                                saved,
                                onOpen = { nav.navigate(BrowseRoute(NetLoc(saved.location.id, saved.location.rootPath).encode())) },
                                onEdit = { nav.navigate(AddLocationRoute(editId = saved.location.id)) },
                                onDelete = { deleting = saved.location.id },
                            )
                        }
                    }
                }
            }

            Box(Modifier.fillMaxWidth()) {
                SectionCap("Found on this Wi-Fi", Modifier.align(Alignment.CenterStart))
                PillButton(
                    "Look again",
                    onClick = { if (access.granted) vm.lookAgain() else access.request() },
                    enabled = !s.scanning,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
            if (s.found.isEmpty()) {
                EmptyCard(
                    when {
                        !access.granted -> "Allow Nearby devices to look for computers on this Wi-Fi."
                        s.scanning -> "Looking on this Wi-Fi…"
                        else -> "Nothing announced itself. Many computers stay quiet: add them by their address instead."
                    },
                )
            } else {
                Group {
                    s.found.forEach { f ->
                        item {
                            ListRow(
                                title = f.name,
                                subtitle = f.address,
                                leading = { RowIcon(Icons.Rounded.Computer) },
                                trailing = {
                                    PillButton(
                                        "Add",
                                        onClick = { nav.navigate(AddLocationRoute(host = hostArg(f), kind = kindArg(f), name = f.name)) },
                                        style = PillStyle.CONTAINER,
                                    )
                                },
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 14.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                            )
                        }
                    }
                }
            }
        }

        BottomScrim(Modifier.align(Alignment.BottomCenter))
        PillButton(
            "Add a location",
            onClick = { nav.navigate(AddLocationRoute()) },
            style = PillStyle.ACCENT,
            icon = Icons.Rounded.Add,
            big = true,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, bottom = 20.dp)
                .fillMaxWidth()
                .shadow(10.dp, CircleShape, clip = false),
        )
    }

    deleting?.let { id ->
        val loc = s.saved.firstOrNull { it.location.id == id }?.location
        if (loc == null) {
            deleting = null
        } else {
            AlertDialog(
                onDismissRequest = { deleting = null },
                title = { Text("Delete ${loc.name}?") },
                text = { Text("Files forgets the address and the password. Nothing on ${loc.name} changes.") },
                confirmButton = {
                    TextButton(onClick = { vm.delete(id); deleting = null }) { Text("Delete") }
                },
                dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep") } },
            )
        }
    }
}

/** Discovery hands over a non-standard port as "host:port"; AddLocation splits it again. */
private fun hostArg(f: FoundServer): String = if (f.port > 0 && f.port != f.kind.defaultPort(f.https)) "${f.host}:${f.port}" else f.host

private fun kindArg(f: FoundServer): String = if (f.kind == LocationKind.WEBDAV && f.https) "WEBDAVS" else f.kind.name

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SavedRow(saved: NetworkViewModel.Saved, onOpen: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    var menu by rememberSaveable { mutableStateOf(false) }
    val loc = saved.location
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onOpen, onLongClick = { menu = true }, onLongClickLabel = "Edit or delete", role = Role.Button)
            .heightIn(min = 68.dp)
            .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        RowIcon(Icons.Rounded.Dns)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(loc.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(loc.address, fontSize = 13.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            StatusLine(saved.reach)
        }
        Box {
            RoundIconButton(Icons.Rounded.MoreVert, "More for ${loc.name}", onClick = { menu = true })
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, shape = RoundedCornerShape(18.dp)) {
                DropdownMenuItem(text = { Text("Edit") }, onClick = { menu = false; onEdit() })
                DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; onDelete() })
            }
        }
    }
}

@Composable
private fun StatusLine(reach: Reach) {
    val cs = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val (label, color, filled) = when (reach) {
            Reach.CONNECTED -> Triple("Connected", cs.primary, true)
            Reach.REACHABLE -> Triple("Reachable", cs.onSurfaceVariant, true)
            Reach.OFFLINE -> Triple("Not on this network", cs.onSurfaceVariant, false)
            Reach.CHECKING -> Triple("Checking…", cs.onSurfaceVariant, false)
        }
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (filled) color else Color.Transparent)
                .then(if (filled) Modifier else Modifier.border(2.dp, cs.outline, CircleShape)),
        )
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = color)
    }
}

@Composable
private fun RowIcon(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(cs.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = cs.onSurface, modifier = Modifier.size(22.dp)) }
}

@Composable
private fun EmptyCard(text: String) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.surfaceContainer),
    ) { EmptyState(text, Modifier.padding(vertical = 0.dp)) }
}
