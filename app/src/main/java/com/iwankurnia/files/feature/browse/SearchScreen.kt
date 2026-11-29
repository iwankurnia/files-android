package com.iwankurnia.files.feature.browse

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.iwankurnia.files.core.model.encode
import com.iwankurnia.files.core.ui.FileIcon
import com.iwankurnia.files.core.ui.RoundIconButton
import com.iwankurnia.files.core.ui.SectionCap
import com.iwankurnia.files.core.ui.SwitchRow
import com.iwankurnia.files.feature.browse.search.ContentText
import com.iwankurnia.files.feature.browse.search.SearchFilters
import com.iwankurnia.files.feature.browse.search.SearchViewModel
import com.iwankurnia.files.feature.browse.search.SearchViewModel.Panel
import com.iwankurnia.files.feature.browse.search.SizeFilter
import com.iwankurnia.files.feature.browse.search.Snippet
import com.iwankurnia.files.feature.browse.search.TimeFilter
import com.iwankurnia.files.feature.browse.search.TypeFilter
import com.iwankurnia.files.feature.browse.search.Where
import com.iwankurnia.files.feature.browse.search.highlight
import com.iwankurnia.files.feature.browse.search.resultCountLine
import com.iwankurnia.files.nav.DetailsRoute
import com.iwankurnia.files.nav.Opener

/** Search (Search.dc.html): a real text field, filter chips with an options row, and "inside files" too. */
@Composable
fun SearchScreen(nav: NavController) {
    val context = LocalContext.current
    val vm: SearchViewModel = viewModel()
    val places by vm.places.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }
    val back = dropUnlessResumed { keyboard?.hide(); nav.popBackStack() }
    // Keyboard up on first open only, not when coming back from a result.
    var focusedOnce by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!focusedOnce) {
            focusedOnce = true
            runCatching { focus.requestFocus() }
            keyboard?.show()
        }
    }
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val f = vm.filters
    val results = vm.results
    val active = vm.query.isNotBlank() || !f.isDefault

    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        SearchField(
            query = vm.query,
            onQuery = vm::onQuery,
            onBack = back,
            onSearch = { keyboard?.hide() },
            focus = focus,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp),
        )
        LazyColumn(
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 14.dp, bottom = bottom + 40.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = "chips") {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 2.dp, end = 2.dp, bottom = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Panel.entries.forEach { p ->
                        val value = valueLabel(p, f)
                        FilterChipPill(
                            label = value ?: p.title,
                            open = vm.open == p,
                            set = value != null,
                            onClick = { vm.toggle(p) },
                        )
                    }
                }
            }
            vm.open?.let { p ->
                item(key = "options") {
                    OptionsCard(p, f, vm.whereOptions(places), onPick = vm::applyFilters, modifier = Modifier.padding(bottom = 14.dp))
                }
            }
            item(key = "inside") {
                Box(Modifier.fillMaxWidth().padding(bottom = 14.dp).clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.surfaceContainer)) {
                    SwitchRow(
                        title = "Search inside files too",
                        checked = vm.inside,
                        onChange = vm::setInsideFiles,
                        subtitle = if (ContentText.pdfSupported) "Text, PDF and Office files on this phone" else "Text and Office files on this phone",
                    )
                }
            }
            if (active) {
                item(key = "count") {
                    Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SectionCap(resultCountLine(results.size, f.where, vm.mountedKinds, vm.searching))
                        vm.note?.let {
                            Text(it, modifier = Modifier.padding(horizontal = 8.dp), fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (vm.searching) {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(3.dp).clip(CircleShape),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            )
                        }
                    }
                }
                itemsIndexed(results, key = { _, r -> r.entry.loc.encode() }) { i, r ->
                    GroupItem(i, results.size) {
                        ResultRow(
                            r, vm.query,
                            onClick = { Opener.open(nav, context, r.entry, settings.builtInViewers) },
                            onLongClick = { nav.navigate(DetailsRoute(r.entry.loc.encode())) },
                        )
                    }
                }
                if (results.isEmpty() && !vm.searching) {
                    item(key = "none") {
                        Text(
                            "Nothing matches these filters.",
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 16.dp),
                            fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchField(
    query: String,
    onQuery: (String) -> Unit,
    onBack: () -> Unit,
    onSearch: () -> Unit,
    focus: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().height(56.dp).clip(CircleShape).background(cs.surfaceContainerHigh).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        RoundIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack, container = Color.Transparent)
        BasicTextField(
            value = query,
            onValueChange = onQuery,
            singleLine = true,
            textStyle = TextStyle(fontSize = 17.sp, color = cs.onSurface),
            cursorBrush = SolidColor(cs.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            modifier = Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = "Search files and folders" },
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text("Search files and folders", fontSize = 17.sp, color = cs.onSurfaceVariant, maxLines = 1)
                    inner()
                }
            },
        )
        if (query.isNotEmpty()) {
            RoundIconButton(
                Icons.Rounded.Close, "Clear search",
                onClick = {
                    onQuery("")
                    runCatching { focus.requestFocus() }
                },
                container = Color.Transparent, content = cs.onSurfaceVariant,
            )
        }
    }
}

/** The chosen value when it isn't the default ("Documents", "This week"), else null. */
private fun valueLabel(p: Panel, f: SearchFilters): String? = when (p) {
    Panel.TYPE -> f.type.takeIf { it != TypeFilter.ANY }?.label
    Panel.MODIFIED -> f.time.takeIf { it != TimeFilter.ANY }?.label
    Panel.SIZE -> f.size.takeIf { it != SizeFilter.ANY }?.label
    Panel.WHERE -> f.where.takeIf { it != Where.Everywhere }?.label
}

/** Filter chip with a caret: open = primaryContainer, set = primary, else tonal. */
@Composable
private fun FilterChipPill(label: String, open: Boolean, set: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val (bg, fg) = when {
        open -> cs.primaryContainer to cs.onPrimaryContainer
        set -> cs.primary to cs.onPrimary
        else -> cs.surfaceContainerHigh to cs.onSurfaceVariant
    }
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "caret")
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = bg,
        contentColor = fg,
        modifier = Modifier.height(40.dp).semantics { stateDescription = if (open) "Options shown" else "Options hidden" },
    ) {
        Row(Modifier.padding(start = 14.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Icon(Icons.Rounded.ExpandMore, contentDescription = null, modifier = Modifier.size(16.dp).rotate(turn))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OptionsCard(p: Panel, f: SearchFilters, where: List<Where>, onPick: (SearchFilters) -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val options: List<Pair<String, SearchFilters>> = when (p) {
        Panel.TYPE -> TypeFilter.entries.map { it.label to f.copy(type = it) }
        Panel.MODIFIED -> TimeFilter.entries.map { it.label to f.copy(time = it) }
        Panel.SIZE -> SizeFilter.entries.map { it.label to f.copy(size = it) }
        Panel.WHERE -> where.map { it.label to f.copy(where = it) }
    }
    FlowRow(
        modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(cs.surfaceContainer).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEach { (label, next) -> OptionPill(label, selected = next == f, onClick = { onPick(next) }) }
    }
}

/** An outlined choice in the options row; filled with the accent when chosen. */
@Composable
private fun OptionPill(text: String, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) cs.primary else Color.Transparent,
        contentColor = if (selected) cs.onPrimary else cs.onSurfaceVariant,
        modifier = Modifier
            .height(40.dp)
            .then(if (selected) Modifier else Modifier.border(1.5.dp, cs.outline, CircleShape))
            .semantics { role = Role.RadioButton; this.selected = selected },
    ) {
        Box(Modifier.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
            Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@Composable
private fun ResultRow(r: SearchViewModel.Result, query: String, onClick: () -> Unit, onLongClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val accent = SpanStyle(fontWeight = FontWeight.Bold, color = cs.primary)
    val title: AnnotatedString = remember(r.entry.name, query, accent) {
        val h = highlight(r.entry.name, query)
        if (h == null) AnnotatedString(r.entry.name)
        else buildAnnotatedString {
            append(h.before)
            withStyle(accent) { append(h.match) }
            append(h.after)
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, role = Role.Button)
            .heightIn(min = 64.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        FileIcon(r.entry)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(r.meta, fontSize = 13.sp, lineHeight = 17.sp, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            r.snippet?.let { SnippetBox(it, accent) }
        }
    }
}

@Composable
private fun SnippetBox(s: Snippet, accent: SpanStyle) {
    val cs = MaterialTheme.colorScheme
    val text = remember(s, accent) {
        buildAnnotatedString {
            if (s.cutStart) append("…")
            append(s.before)
            withStyle(accent) { append(s.match) }
            append(s.after)
            if (s.cutEnd) append("…")
        }
    }
    Text(
        text,
        modifier = Modifier.padding(top = 4.dp).clip(RoundedCornerShape(10.dp)).background(cs.surfaceContainerHigh).padding(horizontal = 10.dp, vertical = 6.dp),
        fontSize = 13.sp, lineHeight = 18.sp, color = cs.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis,
    )
}
