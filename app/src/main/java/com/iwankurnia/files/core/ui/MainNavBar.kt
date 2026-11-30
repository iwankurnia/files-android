package com.iwankurnia.files.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Laptop
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.iwankurnia.files.nav.BrowseRoute
import com.iwankurnia.files.nav.CleanRoute
import com.iwankurnia.files.nav.HomeRoute
import com.iwankurnia.files.nav.SearchRoute
import com.iwankurnia.files.nav.SendToPcRoute

enum class MainTab(val label: String) { HOME("Home"), BROWSE("Browse"), CLEAN("Clean") }

/**
 * The floating bottom bar on Home, Browse, Category and Clean.
 *
 * Iwan's rule: the tab pill sits in the TRUE centre of the screen; the round buttons hang on the
 * edges and never push it sideways. So this is a full-width Box, not a Row.
 * [leadingIcon]/[onLeading] default to Send to PC; Browse passes "New folder" instead.
 * [onReselect] runs when the current tab is tapped (Category uses it to go back to Home).
 */
@Composable
fun MainNavBar(
    nav: NavController,
    current: MainTab,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector = Icons.Rounded.Laptop,
    leadingDescription: String = "Send to PC",
    onLeading: (() -> Unit)? = null,
    onReselect: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 12.dp, end = 12.dp, bottom = 16.dp)
            // Tall enough for the 68 dp Search circle; the pill (52 + 6 + 6) and Send to PC are 64 dp.
            .height(68.dp),
    ) {
        RoundIconButton(
            icon = leadingIcon,
            contentDescription = leadingDescription,
            onClick = onLeading ?: { nav.navigate(SendToPcRoute) },
            modifier = Modifier.align(Alignment.CenterStart).shadow(10.dp, CircleShape, clip = false),
            container = cs.surfaceContainerHigh.copy(alpha = 0.97f),
            size = 64.dp,
        )
        FloatingPill(Modifier.align(Alignment.Center)) {
            MainTab.entries.forEach { tab ->
                val on = tab == current
                Surface(
                    onClick = { if (!on) goTab(nav, tab) else onReselect?.invoke() },
                    shape = CircleShape,
                    color = if (on) cs.primaryContainer else Color.Transparent,
                    contentColor = if (on) cs.onPrimaryContainer else cs.onSurfaceVariant,
                    modifier = Modifier.height(PILL_HEIGHT).semantics { role = Role.Tab; selected = on },
                ) {
                    Box(Modifier.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                        Text(tab.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        Surface(
            onClick = { nav.navigate(SearchRoute) },
            shape = CircleShape,
            color = cs.primary,
            contentColor = cs.onPrimary,
            modifier = Modifier.align(Alignment.CenterEnd).size(68.dp).shadow(10.dp, CircleShape, clip = false),
        ) {
            Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Search, contentDescription = "Search", modifier = Modifier.size(26.dp)) }
        }
    }
}

/**
 * Tabs share one back stack root (Home); switching keeps each tab's place.
 *
 * Home never restores: a non-inclusive popUpTo(Home) with saveState also files the screens it pops
 * under Home itself, so restoreState on the way to Home would put them straight back (tapping Home
 * in a folder stayed in the folder). Saving still happens, so Browse and Clean keep their place.
 */
fun goTab(nav: NavController, tab: MainTab) {
    val route: Any = when (tab) {
        MainTab.HOME -> HomeRoute
        MainTab.BROWSE -> BrowseRoute()
        MainTab.CLEAN -> CleanRoute
    }
    nav.navigate(route) {
        popUpTo<HomeRoute> { saveState = true }
        launchSingleTop = true
        restoreState = tab != MainTab.HOME
    }
}
