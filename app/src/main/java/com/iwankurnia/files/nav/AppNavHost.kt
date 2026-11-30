package com.iwankurnia.files.nav

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.dialog
import androidx.compose.ui.window.DialogProperties
import androidx.navigation.toRoute
import com.iwankurnia.files.core.ui.TabSwitch
import com.iwankurnia.files.feature.archive.ArchiveScreen
import com.iwankurnia.files.feature.archive.CompressScreen
import com.iwankurnia.files.feature.browse.BrowseScreen
import com.iwankurnia.files.feature.browse.CategoryScreen
import com.iwankurnia.files.feature.browse.DetailsScreen
import com.iwankurnia.files.feature.browse.MoveToScreen
import com.iwankurnia.files.feature.browse.SearchScreen
import com.iwankurnia.files.feature.browse.SelectScreen
import com.iwankurnia.files.feature.browse.TrashScreen
import com.iwankurnia.files.feature.clean.CleanListScreen
import com.iwankurnia.files.feature.clean.CleanScreen
import com.iwankurnia.files.feature.clean.DuplicatesScreen
import com.iwankurnia.files.feature.home.HomeScreen
import com.iwankurnia.files.feature.network.AddLocationScreen
import com.iwankurnia.files.feature.network.NetworkScreen
import com.iwankurnia.files.feature.network.sendtopc.SendToPcScreen
import com.iwankurnia.files.feature.settings.SettingsScreen
import com.iwankurnia.files.feature.vault.VaultAddScreen
import com.iwankurnia.files.feature.vault.VaultScreen
import com.iwankurnia.files.feature.viewer.ApkScreen
import com.iwankurnia.files.feature.viewer.AudioScreen
import com.iwankurnia.files.feature.viewer.PdfScreen
import com.iwankurnia.files.feature.viewer.PhotoScreen
import com.iwankurnia.files.feature.viewer.TextScreen
import com.iwankurnia.files.feature.viewer.VideoScreen

@Composable
fun AppNavHost(nav: NavHostController) {
    NavHost(
        navController = nav,
        startDestination = HomeRoute,
        // Switching tabs is instant (see TabSwitch). Opening a page fades and grows it in over the
        // page below, which stays solid; closing one fades it out over the page below, which is
        // solid at once. So two half-faded pages never show the window through each other.
        enterTransition = { if (isTabChange()) EnterTransition.None else fadeIn(tween(220)) + scaleIn(tween(260), initialScale = 0.97f) },
        exitTransition = { if (isTabChange()) ExitTransition.None else ExitTransition.KeepUntilTransitionsFinished },
        popEnterTransition = { EnterTransition.None },
        popExitTransition = { if (isTabChange()) ExitTransition.None else fadeOut(tween(160)) + scaleOut(tween(220), targetScale = 0.97f) },
    ) {
        composable<HomeRoute> { Page { HomeScreen(nav) } }
        composable<BrowseRoute> { Page { BrowseScreen(nav, it.toRoute<BrowseRoute>().loc) } }
        composable<CategoryRoute> { Page { CategoryScreen(nav, it.toRoute<CategoryRoute>().kind) } }
        composable<SearchRoute> { Page { SearchScreen(nav) } }
        composable<SelectRoute> { Page { val r = it.toRoute<SelectRoute>(); SelectScreen(nav, r.loc, r.preselect) } }
        composable<MoveToRoute> { Page { val r = it.toRoute<MoveToRoute>(); MoveToScreen(nav, r.locs, r.copy) } }
        composable<DetailsRoute> { Page { DetailsScreen(nav, it.toRoute<DetailsRoute>().loc) } }
        composable<TrashRoute> { Page { TrashScreen(nav) } }

        composable<VaultRoute> { Page { VaultScreen(nav) } }
        composable<VaultAddRoute> { Page { VaultAddScreen(nav, it.toRoute<VaultAddRoute>().locs) } }

        composable<CleanRoute> { Page { CleanScreen(nav) } }
        composable<DuplicatesRoute> { Page { DuplicatesScreen(nav) } }
        composable<CleanListRoute> { Page { CleanListScreen(nav, it.toRoute<CleanListRoute>().rule) } }
        composable<SettingsRoute> { Page { SettingsScreen(nav) } }

        composable<ArchiveRoute> { Page { val r = it.toRoute<ArchiveRoute>(); ArchiveScreen(nav, r.loc, r.inner) } }
        composable<CompressRoute> { Page { CompressScreen(nav, it.toRoute<CompressRoute>().locs) } }
        composable<PdfRoute> { Page { PdfScreen(nav, it.toRoute<PdfRoute>().loc) } }
        composable<TextRoute> { Page { TextScreen(nav, it.toRoute<TextRoute>().loc) } }
        // A real pop-up: the folder it was opened from stays on screen behind the player.
        dialog<AudioRoute>(dialogProperties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            AudioScreen(nav, it.toRoute<AudioRoute>().loc)
        }
        composable<ApkRoute> { Page { ApkScreen(nav, it.toRoute<ApkRoute>().loc) } }
        composable<PhotoRoute> { Page { PhotoScreen(nav, it.toRoute<PhotoRoute>().loc) } }
        composable<VideoRoute> { Page { VideoScreen(nav, it.toRoute<VideoRoute>().loc) } }

        composable<NetworkRoute> { Page { NetworkScreen(nav) } }
        composable<AddLocationRoute> { Page { val r = it.toRoute<AddLocationRoute>(); AddLocationScreen(nav, r.editId, r.host, r.kind, r.name) } }
        composable<SendToPcRoute> { Page { SendToPcScreen(nav) } }
    }
}

/** A tab's own page: Home, Clean, or Browse at its top (not a folder opened inside it). */
private fun NavBackStackEntry.isTabRoot(): Boolean = when {
    destination.hasRoute<HomeRoute>() || destination.hasRoute<CleanRoute>() -> true
    destination.hasRoute<BrowseRoute>() -> runCatching { toRoute<BrowseRoute>().loc == null }.getOrDefault(false)
    else -> false
}

/** A tab tap (which may restore a folder deep in Browse), or Back from one tab's page to another's. */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.isTabChange(): Boolean =
    TabSwitch.active() || (initialState.isTabRoot() && targetState.isTabRoot())

/**
 * Every page has a solid background. On a page's first frame its list may not be laid out yet,
 * and with an instant tab switch the page below is still drawn for that frame: without this, Home
 * showed through a half-built Browse for one frame (a blink).
 */
@Composable
private fun Page(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) { content() }
}
