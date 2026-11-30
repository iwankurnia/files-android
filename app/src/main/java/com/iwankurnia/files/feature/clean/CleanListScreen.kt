package com.iwankurnia.files.feature.clean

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.navigation.NavController
import com.iwankurnia.files.core.model.encode
import com.iwankurnia.files.core.ui.BackButton
import com.iwankurnia.files.core.ui.BottomScrim
import com.iwankurnia.files.core.ui.EmptyState
import com.iwankurnia.files.core.ui.FileIcon
import com.iwankurnia.files.core.ui.ListRow
import com.iwankurnia.files.core.ui.NoteCard
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.core.ui.RoundCheck
import com.iwankurnia.files.core.ui.ScreenTitle
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.formatWhen
import com.iwankurnia.files.core.ui.groupShape
import com.iwankurnia.files.core.ui.parallaxTitle
import com.iwankurnia.files.feature.clean.data.CleanRule
import com.iwankurnia.files.feature.clean.data.CleanText
import com.iwankurnia.files.feature.clean.data.FoundFile
import com.iwankurnia.files.feature.clean.data.PathLabels
import com.iwankurnia.files.feature.clean.data.RootLabel
import com.iwankurnia.files.feature.clean.data.RuleState
import com.iwankurnia.files.nav.DetailsRoute
import com.iwankurnia.files.nav.Opener

/** One rule's files (Large files, Old downloads, Installers you used, Old screenshots, Empty folders). */
@Composable
fun CleanListScreen(nav: NavController, rule: String) {
    val parsed = CleanRule.parse(rule)?.takeIf { it in CleanRule.LISTS }
    if (parsed == null) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).padding(WindowInsets.statusBars.asPaddingValues()).padding(12.dp)) {
            BackButton(onClick = dropUnlessResumed { nav.popBackStack() })
            EmptyState("This list can't be opened.", Modifier.align(Alignment.Center))
        }
        return
    }
    RuleList(nav, parsed)
}

@Composable
private fun RuleList(nav: NavController, rule: CleanRule) {
    val context = LocalContext.current
    val vm = sharedCleanViewModel(nav)
    val s by vm.state.collectAsStateWithLifecycle()
    val cs = MaterialTheme.colorScheme
    val state = s[rule]
    val files = state.files
    val selected = vm.selected(rule)
    val folders = rule == CleanRule.EMPTY_FOLDERS
    val clear = rememberClearHandle { paths -> if (paths.isNotEmpty()) vm.cleared(paths) }

    Box(Modifier.fillMaxSize().background(cs.surface)) {
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val listState = rememberLazyListState()
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = top + 12.dp, bottom = bottom + 160.dp),
        ) {
            // The top row and the title are one block, so they drift and fade together.
            item(key = "header") {
                Column(Modifier.fillMaxWidth().parallaxTitle(listState, "header")) {
                    Box(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
                        BackButton(onClick = dropUnlessResumed { nav.popBackStack() }, modifier = Modifier.align(Alignment.CenterStart))
                        if (files.isNotEmpty()) {
                            val all = files.all { it.path in selected }
                            PillButton(
                                if (all) "Select none" else "Select all",
                                onClick = { vm.selectAll(rule, !all) },
                                modifier = Modifier.align(Alignment.CenterEnd),
                            )
                        }
                    }
                    ScreenTitle(rule.title, summaryOf(rule, state, s.settings.largeLimitMb, s.settings.oldDownloadDays), Modifier.padding(bottom = 16.dp))
                }
            }
            if (folders && files.isNotEmpty()) {
                item(key = "note") {
                    NoteCard(
                        "Folders can't go to Trash, so these are removed for good. They hold nothing, so nothing is lost. " +
                            "Android's own folders, like Music and Download, are left out: Android makes them again.",
                        Modifier.padding(bottom = 14.dp),
                        accent = false,
                        icon = Icons.Rounded.FolderOff,
                    )
                }
            }
            when {
                state.error != null && files.isEmpty() -> item(key = "error") { EmptyState(state.error) }
                state.running && !state.checked -> item(key = "checking") { CheckingCard("Checking…") }
                state.running -> item(key = "again") { Box(Modifier.padding(bottom = 14.dp)) { CheckingCard("Checking again…") } }
                files.isEmpty() -> item(key = "none") { EmptyState(emptyText(rule)) }
            }
            itemsIndexed(files, key = { _, f -> f.path }) { i, f ->
                val on = f.path in selected
                val entry = f.toEntry()
                ListRow(
                    title = f.name,
                    subtitle = metaOf(f, s.roots),
                    leading = { FileIcon(entry) },
                    trailing = {
                        Box(
                            Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .toggleable(value = on, role = Role.Checkbox, onValueChange = { vm.toggle(rule, f.path) })
                                .semantics { contentDescription = "Select ${f.name}" },
                            contentAlignment = Alignment.Center,
                        ) { RoundCheck(on) }
                    },
                    onClick = { Opener.open(nav, context, entry, s.settings.builtInViewers) },
                    onLongClick = { nav.navigate(DetailsRoute(entry.loc.encode())) },
                    selected = on,
                    contentPadding = PaddingValues(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                    modifier = Modifier
                        .padding(bottom = 2.dp)
                        .clip(groupShape(i, files.size))
                        .background(cs.surfaceContainer),
                )
            }
        }

        BottomScrim(Modifier.align(Alignment.BottomCenter), height = 170.dp)
        val picked = files.filter { it.path in selected }
        PillButton(
            text = CleanText.clearAction(picked.size, picked.sumOf { if (it.isDir) 0L else it.size }, s.settings.useTrash, folders = folders),
            onClick = { clear.clear(ClearRequest(picked.map { it.path }, folders = folders)) },
            style = PillStyle.ACCENT,
            icon = Icons.Rounded.DeleteOutline,
            big = true,
            enabled = picked.isNotEmpty() && !clear.busy,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, bottom = 28.dp)
                .fillMaxWidth()
                .shadow(10.dp, CircleShape, clip = false),
        )
    }
}

/** "Bigger than 500 MB · 7 files · 9.8 GB", "Nothing inside, not even hidden files · 23 folders". */
private fun summaryOf(rule: CleanRule, state: RuleState, largeLimitMb: Int, oldDownloadDays: Int): String {
    val why = CleanText.explanation(rule, largeLimitMb, oldDownloadDays)
    if (!state.checked) return why
    val count = if (rule == CleanRule.EMPTY_FOLDERS) CleanText.folders(state.count) else CleanText.files(state.count)
    return if (rule == CleanRule.EMPTY_FOLDERS || state.count == 0) "$why · $count" else "$why · $count · ${formatBytes(state.bytes)}"
}

/** "Movies › Family · 1.2 GB · 3 Mar"; folders: "Download · 3 Mar". */
private fun metaOf(f: FoundFile, roots: List<RootLabel>): String =
    listOfNotNull(PathLabels.folderOf(f.path, roots), if (f.isDir) null else formatBytes(f.size), formatWhen(f.modified).ifEmpty { null })
        .joinToString(" · ")

private fun emptyText(rule: CleanRule): String = when (rule) {
    CleanRule.LARGE -> "No files this big."
    CleanRule.OLD_DOWNLOADS -> "No old downloads."
    CleanRule.USED_APKS -> "No installers for apps you already have."
    CleanRule.OLD_SCREENSHOTS -> "No old screenshots."
    CleanRule.EMPTY_FOLDERS -> "No empty folders."
    else -> "Nothing here."
}
