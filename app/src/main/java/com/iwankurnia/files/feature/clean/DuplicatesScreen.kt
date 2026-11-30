package com.iwankurnia.files.feature.clean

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.navigation.NavController
import com.iwankurnia.files.core.ui.BackButton
import com.iwankurnia.files.core.ui.BottomScrim
import com.iwankurnia.files.core.ui.EmptyState
import com.iwankurnia.files.core.ui.FileIcon
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.core.ui.RoundCheck
import com.iwankurnia.files.core.ui.ScreenTitle
import com.iwankurnia.files.core.ui.formatWhen
import com.iwankurnia.files.core.ui.parallaxTitle
import com.iwankurnia.files.feature.clean.data.CleanRule
import com.iwankurnia.files.feature.clean.data.CleanText
import com.iwankurnia.files.feature.clean.data.DupGroup
import com.iwankurnia.files.feature.clean.data.DuplicateMarks
import com.iwankurnia.files.feature.clean.data.PathLabels
import com.iwankurnia.files.feature.clean.data.RootLabel

/** Duplicates (Duplicates.dc.html): byte-identical files by group; one copy of each always stays. */
@Composable
fun DuplicatesScreen(nav: NavController) {
    val vm = sharedCleanViewModel(nav)
    val s by vm.state.collectAsStateWithLifecycle()
    val cs = MaterialTheme.colorScheme
    val rule = s[CleanRule.DUPLICATES]
    val groups = rule.groups
    val marks = vm.dupMarks
    // Each group is checked on disk again right before clearing: one copy must really still stay.
    val clear = rememberClearHandle(verify = vm::safeToClear) { paths -> if (paths.isNotEmpty()) vm.cleared(paths) }

    Box(Modifier.fillMaxSize().background(cs.surface)) {
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val listState = rememberLazyListState()
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = top + 12.dp, bottom = bottom + 150.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // The top row and the title are one block, so they drift and fade together.
            item(key = "header") {
                Column(Modifier.fillMaxWidth().parallaxTitle(listState, "header"), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.fillMaxWidth()) {
                        BackButton(onClick = dropUnlessResumed { nav.popBackStack() }, modifier = Modifier.align(Alignment.CenterStart))
                        if (groups.isNotEmpty()) {
                            PillButton("Keep oldest of each", onClick = { vm.resetDupMarks() }, modifier = Modifier.align(Alignment.CenterEnd))
                        }
                    }
                    ScreenTitle("Duplicates", "Same size, same bytes. Names can differ. One copy of each always stays.")
                }
            }
            when {
                rule.error != null && groups.isEmpty() -> item(key = "error") { EmptyState(rule.error) }
                rule.running && !rule.checked -> item(key = "checking") { CheckingCard("Comparing files byte by byte. Lots of big videos take a while.") }
                rule.running -> item(key = "again") { CheckingCard("Checking again…") }
                groups.isEmpty() -> item(key = "none") { EmptyState("No duplicates. Every file is one of a kind.") }
            }
            items(groups, key = { it.key }) { g -> GroupCard(g, marks, s.roots, onToggle = { path -> vm.toggleDup(g, path) }) }
        }

        BottomScrim(Modifier.align(Alignment.BottomCenter), height = 160.dp)
        val marked = DuplicateMarks.marked(groups, marks)
        val bytes = marked.sumOf { it.size }
        PillButton(
            text = CleanText.clearAction(marked.size, bytes, s.settings.useTrash, none = "Nothing marked"),
            onClick = { clear.clear(ClearRequest(marked.map { it.path })) },
            style = PillStyle.ACCENT,
            icon = Icons.Rounded.DeleteOutline,
            big = true,
            // Not while "Checking again…": the groups on screen may be about to change.
            enabled = marked.isNotEmpty() && !clear.busy && !rule.running,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, bottom = 28.dp)
                .fillMaxWidth()
                .shadow(10.dp, CircleShape, clip = false),
        )
    }
}

@Composable
private fun GroupCard(group: DupGroup, marks: Set<String>, roots: List<RootLabel>, onToggle: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(cs.surfaceContainer).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                group.kept.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 10.dp),
            )
            Text(CleanText.groupMeta(group.size, group.files.size), fontSize = 13.sp, color = cs.onSurfaceVariant)
        }
        group.files.forEach { f ->
            val on = f.path in marks
            val locked = DuplicateMarks.isLastKept(group, marks, f.path)
            val fg = if (on) cs.onPrimaryContainer else cs.onSurface
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (on) cs.primaryContainer else cs.surface)
                    .toggleable(value = on, enabled = !locked, role = Role.Checkbox, onValueChange = { onToggle(f.path) })
                    .semantics { if (locked) stateDescription = "Kept: one copy always stays" }
                    .heightIn(min = 60.dp)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FileIcon(f.toEntry(), size = 40.dp, shape = RoundedCornerShape(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(PathLabels.folderOf(f.path, roots), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val sub = if (f.name != group.kept.name) "${f.name} · ${formatWhen(f.modified)}" else formatWhen(f.modified)
                    Text(sub, fontSize = 12.sp, color = if (on) cs.onPrimaryContainer else cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (!on) {
                    Box(
                        Modifier.height(26.dp).clip(CircleShape).background(cs.surfaceContainerHigh).padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text("Keep", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = cs.onSurface) }
                }
                RoundCheck(on)
            }
        }
    }
}

@Composable
internal fun CheckingCard(text: String) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(cs.surfaceContainer).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp, color = cs.primary, trackColor = cs.surfaceContainerHigh)
        Text(text, fontSize = 14.sp, lineHeight = 20.sp, color = cs.onSurfaceVariant)
    }
}
