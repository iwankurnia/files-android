package com.iwankurnia.files.feature.clean

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.core.ui.BottomBarPadding
import com.iwankurnia.files.core.ui.BottomScrim
import com.iwankurnia.files.core.ui.Group
import com.iwankurnia.files.core.ui.LocalKindColors
import com.iwankurnia.files.core.ui.MainNavBar
import com.iwankurnia.files.core.ui.MainTab
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.ScreenTitle
import com.iwankurnia.files.core.ui.SectionCap
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.parallaxTitle
import com.iwankurnia.files.feature.browse.ops.OpProgressCard
import com.iwankurnia.files.feature.clean.data.CleanRule
import com.iwankurnia.files.feature.clean.data.CleanSummary
import com.iwankurnia.files.feature.clean.data.CleanText
import com.iwankurnia.files.feature.clean.data.RuleState
import com.iwankurnia.files.feature.clean.data.StorageSummary
import com.iwankurnia.files.nav.CleanListRoute
import com.iwankurnia.files.nav.DuplicatesRoute
import com.iwankurnia.files.nav.SettingsRoute
import com.iwankurnia.files.nav.TrashRoute

/** Clean up (Clean.dc.html): the storage card, then one row per plain rule. */
@Composable
fun CleanScreen(nav: NavController) {
    val vm: CleanViewModel = viewModel()
    val s by vm.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refreshIfStale() }

    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .statusBarsPadding()
                .padding(start = 12.dp, end = 12.dp, top = 16.dp)
                .navigationBarsPadding()
                .padding(bottom = BottomBarPadding),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            ScreenTitle("Clean up", "Plain rules you can read and change. Nothing is guessed.", Modifier.parallaxTitle(scroll))
            StorageCard(s.storage)

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.fillMaxWidth()) {
                    val anyDone = s.rules.values.any { it.checked }
                    SectionCap(
                        if (!anyDone && s.running) "Checking your storage" else CleanText.couldFree(CleanSummary.couldFree(s.rules)),
                        Modifier.align(Alignment.CenterStart),
                    )
                    PillButton(
                        if (s.running) "Stop" else "Check again",
                        onClick = { if (s.running) vm.stop() else vm.scan() },
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
                Group {
                    CleanRule.entries.forEach { rule ->
                        item {
                            RuleRow(
                                title = rule.title,
                                explanation = CleanText.explanation(rule, s.settings.largeLimitMb, s.settings.oldDownloadDays),
                                state = s[rule],
                                rule = rule,
                                onClick = {
                                    when (rule) {
                                        CleanRule.DUPLICATES -> nav.navigate(DuplicatesRoute)
                                        CleanRule.TRASH -> nav.navigate(TrashRoute)
                                        else -> nav.navigate(CleanListRoute(rule.name))
                                    }
                                },
                            )
                        }
                    }
                }
                Text(
                    CleanText.footnote(s.settings.useTrash),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button, onClickLabel = "Open Settings") { nav.navigate(SettingsRoute) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        BottomScrim(Modifier.align(Alignment.BottomCenter))
        Column(Modifier.align(Alignment.BottomCenter)) {
            OpProgressCard(Modifier.padding(horizontal = 12.dp))
            MainNavBar(nav, MainTab.CLEAN)
        }
    }
}

@Composable
private fun StorageCard(storage: StorageSummary?) {
    val cs = MaterialTheme.colorScheme
    val kc = LocalKindColors.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(cs.surfaceContainer).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text(
                buildAnnotatedString {
                    append(storage?.let { formatBytes(it.freeBytes) } ?: "…")
                    withStyle(SpanStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)) { append(" free") }
                },
                fontSize = 34.sp, lineHeight = 38.sp, fontWeight = FontWeight.ExtraBold, color = cs.onSurface,
                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (storage != null && storage.totalBytes > 0) {
                Text("of ${formatBytes(storage.totalBytes)}", fontSize = 13.sp, color = cs.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))
            }
        }

        val total = (storage?.totalBytes ?: 0L).coerceAtLeast(1L).toFloat()
        val split = storage?.split
        val parts: List<Pair<Long, Color>> = if (storage == null) {
            emptyList()
        } else if (split == null) {
            listOf(storage.usedBytes to cs.outline)
        } else {
            listOf(
                split.images to kc.mark(FileKind.IMAGE, cs),
                split.videos to kc.mark(FileKind.VIDEO, cs),
                split.apps to kc.mark(FileKind.APK, cs),
                split.audio to kc.mark(FileKind.AUDIO, cs),
                split.other(storage.usedBytes) to cs.outline,
            )
        }
        val description = when {
            storage == null -> "Reading storage"
            split == null -> "${formatBytes(storage.usedBytes)} used, ${formatBytes(storage.freeBytes)} free"
            else -> CleanText.storageDescription(split, storage.usedBytes, storage.freeBytes)
        }
        StorageBar(parts.map { (b, c) -> (b / total) to c }, Modifier.semantics { contentDescription = description })

        if (storage != null && split != null) {
            val values = listOf(split.images, split.videos, split.apps, split.audio, split.other(storage.usedBytes))
            val unit = CleanText.legendUnit(values)
            val labels = listOf("Images", "Videos", "Apps", "Audio", "Other")
            val colours = parts.map { it.second }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (row in 0 until 2) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (col in 0 until 3) {
                            val i = row * 3 + col
                            Box(Modifier.weight(1f)) {
                                if (i < labels.size) {
                                    LegendItem(colours[i], "${labels[i]} ${CleanText.legendNumber(values[i], unit)}")
                                } else {
                                    Text(unit, fontSize = 13.sp, color = cs.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The 14 dp bar, split by kind with 2 dp gaps; fractions are of the whole drive, the rest is free. */
@Composable
private fun StorageBar(segments: List<Pair<Float, Color>>, modifier: Modifier = Modifier) {
    val shown = segments.filter { it.first > 0.002f }
    val rest = 1f - shown.sumOf { it.first.toDouble() }.toFloat()
    Row(
        modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        shown.forEach { (f, c) -> Box(Modifier.weight(f).fillMaxHeight().background(c)) }
        if (rest > 0.001f) Spacer(Modifier.weight(rest))
    }
}

@Composable
private fun LegendItem(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun RuleRow(title: String, explanation: String, state: RuleState, rule: CleanRule, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 72.dp)
            .padding(start = 16.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
            Text(state.error ?: explanation, fontSize = 13.sp, lineHeight = 17.sp, color = if (state.error != null) cs.error else cs.onSurfaceVariant)
        }
        when {
            state.running && !state.checked -> CircularProgressIndicator(
                modifier = Modifier.size(22.dp).semantics { contentDescription = "Checking" },
                strokeWidth = 2.5.dp, color = cs.primary, trackColor = cs.surfaceContainerHigh,
            )
            state.checked -> {
                val (big, small) = CleanText.amount(rule, state.bytes, state.count)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (state.running) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp).semantics { contentDescription = "Checking again" },
                            strokeWidth = 2.dp, color = cs.primary, trackColor = cs.surfaceContainerHigh,
                        )
                    }
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(big, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = cs.onSurface, textAlign = TextAlign.End)
                        if (small.isNotEmpty()) Text(small, fontSize = 12.sp, color = cs.onSurfaceVariant, textAlign = TextAlign.End)
                    }
                }
            }
            else -> Unit
        }
    }
}
