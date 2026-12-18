package com.vektorlog.gps.ui.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.vektorlog.gps.R
import com.vektorlog.gps.VektorLogContainer
import com.vektorlog.gps.data.model.WaypointCategory
import com.vektorlog.gps.data.prefs.VektorLogSettings
import com.vektorlog.gps.service.LocationTrackerService
import com.vektorlog.gps.ui.insights.InsightsScreen
import com.vektorlog.gps.ui.live.LiveScreen
import com.vektorlog.gps.ui.map.MapScreen
import com.vektorlog.gps.ui.onboarding.OnboardingScreen
import com.vektorlog.gps.ui.settings.SettingsScreen
import com.vektorlog.gps.ui.timeline.TimelineScreen
import com.vektorlog.gps.ui.timeline.TrackDetailScreen
import com.vektorlog.gps.util.ShortcutAction

private enum class TopTab(val route: String, val labelRes: Int, val icon: ImageVector) {
    LIVE("live", R.string.nav_live, Icons.Default.GpsFixed),
    MAP("map", R.string.nav_map, Icons.Default.Map),
    TIMELINE("timeline", R.string.nav_timeline, Icons.Default.Timeline),
    INSIGHTS("insights", R.string.nav_insights, Icons.Default.Analytics),
    SETTINGS("settings", R.string.nav_settings, Icons.Default.Settings)
}

@Composable
fun VektorLogNavHost(
    container: VektorLogContainer,
    shortcutAction: ShortcutAction?,
    onConsumeShortcutAction: () -> Unit,
    onRequestImmediateLock: () -> Unit = {}
) {
    val context = LocalContext.current
    val initialOnboardingDone = remember { container.settingsRepository.getCachedOnboardingCompleted() }
    val settings by container.settingsRepository.settingsFlow.collectAsStateWithLifecycle(
        initialValue = VektorLogSettings(onboardingCompleted = initialOnboardingDone)
    )

    if (!settings.onboardingCompleted) {
        OnboardingScreen(container = container, onCompleted = {})
        return
    }

    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    LaunchedEffect(shortcutAction) {
        when (shortcutAction) {
            ShortcutAction.START_TRACKING -> {
                if (LocationTrackerService.hasLocationPermission(context)) {
                    LocationTrackerService.start(context)
                }
                navController.navigate(TopTab.LIVE.route) { launchSingleTop = true }
                onConsumeShortcutAction()
            }
            ShortcutAction.DROP_PARKING_PIN -> {
                LocationTrackerService.dropWaypoint(context, WaypointCategory.PARKING)
                navController.navigate(TopTab.LIVE.route) { launchSingleTop = true }
                onConsumeShortcutAction()
            }
            ShortcutAction.OPEN_MAP -> {
                navController.navigate(TopTab.MAP.route) { launchSingleTop = true }
                onConsumeShortcutAction()
            }
            ShortcutAction.OPEN_TIMELINE -> {
                navController.navigate(TopTab.TIMELINE.route) { launchSingleTop = true }
                onConsumeShortcutAction()
            }
            null -> Unit
        }
    }

    val showBottomBar = TopTab.entries.any { it.route == currentRoute }

    Scaffold(
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    TopTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = currentRoute == tab.route,
                            onClick = {
                                if (currentRoute != tab.route) {
                                    navController.navigate(tab.route) {
                                        popUpTo(TopTab.LIVE.route) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = null) },
                            label = { Text(stringResource(tab.labelRes)) }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = TopTab.LIVE.route,
            modifier = Modifier.padding(innerPadding)
        ) {
            composable(TopTab.LIVE.route) {
                LiveScreen(
                    container = container,
                    onOpenFullMap = {
                        navController.navigate(TopTab.MAP.route) {
                            popUpTo(TopTab.LIVE.route) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    onQuickLock = onRequestImmediateLock
                )
            }
            composable(TopTab.MAP.route) {
                MapScreen(container = container)
            }
            composable(TopTab.TIMELINE.route) {
                TimelineScreen(
                    container = container,
                    onOpenTrack = { trackId -> navController.navigate("track/$trackId") }
                )
            }
            composable(TopTab.INSIGHTS.route) {
                InsightsScreen(container = container)
            }
            composable(TopTab.SETTINGS.route) {
                SettingsScreen(
                    container = container,
                    onRequestImmediateLock = onRequestImmediateLock
                )
            }
            composable(
                route = "track/{trackId}",
                arguments = listOf(navArgument("trackId") { type = NavType.LongType })
            ) { entry ->
                val trackId = entry.arguments?.getLong("trackId") ?: return@composable
                TrackDetailScreen(
                    container = container,
                    trackId = trackId,
                    onBack = { navController.popBackStack() },
                    onOpenTrack = { targetId ->
                        if (targetId != trackId) {
                            navController.navigate("track/$targetId")
                        }
                    }
                )
            }
        }
    }
}
