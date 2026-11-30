package com.iwankurnia.files.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Laptop
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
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
 *
 * The pill may only use the width between the round buttons, measured from the larger one on both
 * sides so it stays in the true centre. With large text or display sizes the tabs first lose some
 * padding, then the text shrinks ([TabFit]); before 1.0.13 the pill ran under both buttons.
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
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 12.dp, end = 12.dp, bottom = 16.dp)
            // Tall enough for the 68 dp Search circle; the pill (52 + 6 + 6) and Send to PC are 64 dp.
            .height(68.dp),
    ) {
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val style = LocalTextStyle.current.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        // Room between the round buttons: the larger one (68 dp) plus an 8 dp gap on each side.
        val room = (maxWidth - (SEARCH_SIZE + 8.dp) * 2).value
        // Labels are measured at each size tried: from Android 14 large font scales are non-linear,
        // so text at 60 % of 14 sp is wider than 60 % of the 14 sp width.
        val (tabPad, textScale) = remember(room, style, density) {
            TabFit.fit(room, TabFit.chrome(MainTab.entries.size)) { scale ->
                val st = style.copy(fontSize = (14f * scale).sp)
                MainTab.entries.map { tab -> with(density) { measurer.measure(tab.label, st, maxLines = 1, softWrap = false).size.width.toDp().value } }
            }
        }
        RoundIconButton(
            icon = leadingIcon,
            contentDescription = leadingDescription,
            onClick = onLeading ?: { nav.navigate(SendToPcRoute) },
            modifier = Modifier.align(Alignment.CenterStart).shadow(10.dp, CircleShape, clip = false),
            container = cs.surfaceContainerHigh.copy(alpha = 0.97f),
            size = 64.dp,
        )
        FloatingPill(Modifier.align(Alignment.Center).widthIn(max = room.coerceAtLeast(0f).dp)) {
            // The tabs are 52 dp tall; letting each be narrower than the usual 48 dp touch minimum is
            // what lets three fit beside the round buttons at the largest text sizes.
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
            MainTab.entries.forEach { tab ->
                val on = tab == current
                Surface(
                    onClick = { if (!on) goTab(nav, tab) else onReselect?.invoke() },
                    shape = CircleShape,
                    color = if (on) cs.primaryContainer else Color.Transparent,
                    contentColor = if (on) cs.onPrimaryContainer else cs.onSurfaceVariant,
                    modifier = Modifier.height(PILL_HEIGHT).semantics { role = Role.Tab; selected = on },
                ) {
                    Box(Modifier.padding(horizontal = tabPad.dp), contentAlignment = Alignment.Center) {
                        Text(tab.label, fontSize = (14f * textScale).sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    }
                }
            }
            }
        }
        Surface(
            onClick = { nav.navigate(SearchRoute) },
            shape = CircleShape,
            color = cs.primary,
            contentColor = cs.onPrimary,
            modifier = Modifier.align(Alignment.CenterEnd).size(SEARCH_SIZE).shadow(10.dp, CircleShape, clip = false),
        ) {
            Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Search, contentDescription = "Search", modifier = Modifier.size(26.dp)) }
        }
    }
}

private val SEARCH_SIZE = 68.dp

/**
 * How the tabs fit in [room] dp: full 14 dp tab padding when there is space, then less padding (down
 * to 8 dp, so labels never touch the pill's rounded ends), and only then smaller text (down to 25 % of 14 sp; with
 * Android's non-linear large font scales that still reads as about 10 sp at font size 200 %). Pure, so it is unit-tested.
 */
object TabFit {
    const val MAX_PAD = 14f
    const val MIN_PAD = 8f
    const val MIN_SCALE = 0.25f

    /** The pill's own padding (6 dp each side), the 2 dp gaps between tabs, and 2 dp to spare. */
    fun chrome(tabs: Int): Float = 2 * 6f + 2f * (tabs - 1) + 2f

    /**
     * Tab padding (dp, each side) and text scale; [labelsAt] gives the labels' widths (dp) with the
     * text at a scale. The largest scale that fits is found by halving, measuring at each step.
     */
    fun fit(room: Float, chrome: Float, labelsAt: (Float) -> List<Float>): Pair<Float, Float> {
        val full = labelsAt(1f)
        val sides = 2f * full.size
        val pad = (room - chrome - full.sum()) / sides
        if (pad >= MAX_PAD) return MAX_PAD to 1f
        if (pad >= MIN_PAD) return pad to 1f
        fun fits(scale: Float) = chrome + labelsAt(scale).sum() + sides * MIN_PAD <= room
        if (!fits(MIN_SCALE)) return MIN_PAD to MIN_SCALE
        var lo = MIN_SCALE; var hi = 1f
        repeat(10) { val mid = (lo + hi) / 2; if (fits(mid)) lo = mid else hi = mid }
        return MIN_PAD to lo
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
