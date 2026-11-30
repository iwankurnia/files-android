package com.iwankurnia.files.feature.browse

import android.app.Application
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.iwankurnia.files.core.model.encode
import com.iwankurnia.files.core.ui.BackButton
import com.iwankurnia.files.core.ui.BottomBarPadding
import com.iwankurnia.files.core.ui.BottomScrim
import com.iwankurnia.files.core.ui.ChoicePill
import com.iwankurnia.files.core.ui.EmptyState
import com.iwankurnia.files.core.ui.FileIcon
import com.iwankurnia.files.core.ui.ListRow
import com.iwankurnia.files.core.ui.MainNavBar
import com.iwankurnia.files.core.ui.MainTab
import com.iwankurnia.files.core.ui.ScreenTitle
import com.iwankurnia.files.core.ui.goTab
import com.iwankurnia.files.core.ui.parallaxTitle
import com.iwankurnia.files.feature.browse.data.Category
import com.iwankurnia.files.feature.browse.data.DocFilter
import com.iwankurnia.files.nav.DetailsRoute
import com.iwankurnia.files.nav.HomeRoute
import com.iwankurnia.files.nav.Opener

/**
 * One category from Home (Category.dc.html). [kind] = IMAGE, VIDEO, AUDIO, DOCUMENTS, ARCHIVE,
 * APK or RECENT. Files come from every folder, so there is no Select here; long-press shows Details.
 */
@Composable
fun CategoryScreen(nav: NavController, kind: String) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: CategoryViewModel = viewModel(key = "category:$kind") { CategoryViewModel(app, kind) }
    val s by vm.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.onResume() }

    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val sections = s.sections

    Box(Modifier.fillMaxSize()) {
        val listState = rememberLazyListState()
        LazyColumn(
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = top + 8.dp, bottom = bottom + BottomBarPadding + 20.dp),
            modifier = Modifier.fillMaxSize(),
            state = listState,
        ) {
            item(key = "header") {
                Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    // The top row and the title are one block, so they drift and fade together.
                    Column(Modifier.fillMaxWidth().parallaxTitle(listState, "header"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) { BackButton(dropUnlessResumed { nav.popBackStack() }) }
                        ScreenTitle(s.title, s.countLine.ifEmpty { null })
                    }
                    if (vm.category == Category.DOCUMENTS) {
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            DocFilter.entries.forEach { f ->
                                ChoicePill(
                                    f.label, selected = f == s.filter, onClick = { vm.setFilter(f) },
                                    modifier = Modifier.semantics { role = Role.RadioButton; selected = f == s.filter },
                                )
                            }
                        }
                    }
                }
            }
            when {
                vm.category == null -> item(key = "unknown") { EmptyState("This category doesn't exist.") }
                sections == null -> item(key = "loading") { LoadingState() }
                sections.isEmpty() -> item(key = "empty") { EmptyState("No files of this type on the phone.") }
                else -> sections.forEach { sec ->
                    item(key = "title-${sec.group}") {
                        Text(
                            sec.group.title,
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = if (sec === sections.first()) 0.dp else 16.dp, bottom = 8.dp),
                        )
                    }
                    itemsIndexed(sec.rows, key = { _, r -> r.entry.loc.path }) { i, r ->
                        GroupItem(i, sec.rows.size) {
                            ListRow(
                                title = r.entry.name,
                                subtitle = r.meta,
                                leading = { FileIcon(r.entry) },
                                onClick = { Opener.open(nav, context, r.entry, s.builtInViewers) },
                                onLongClick = { nav.navigate(DetailsRoute(r.entry.loc.encode())) },
                            )
                        }
                    }
                }
            }
        }

        BottomScrim(Modifier.align(Alignment.BottomCenter))
        // Home is the tab Category belongs to, so tapping it goes back to Home itself.
        MainNavBar(
            nav, MainTab.HOME, Modifier.align(Alignment.BottomCenter),
            onReselect = dropUnlessResumed {
                val popped = runCatching { nav.popBackStack<HomeRoute>(inclusive = false) }.getOrDefault(false)
                if (!popped) goTab(nav, MainTab.HOME)
            },
        )
    }
}
