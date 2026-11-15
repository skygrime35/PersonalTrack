package com.personaltrack

import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.personaltrack.data.AppContainer
import com.personaltrack.ui.history.HistoryScreen
import com.personaltrack.ui.map.GlobalMapScreen
import com.personaltrack.ui.offline.OfflineMapsScreen
import com.personaltrack.ui.record.RecordScreen
import com.personaltrack.ui.settings.CustomizeScreen
import com.personaltrack.ui.settings.SettingsScreen
import com.personaltrack.ui.stats.StatsScreen

@Composable
internal fun AppBottomBar(
    navController: NavHostController,
    currentDestination: NavDestination?,
) {
    NavigationBar {
        Destination.entries.filter { it.inBottomBar }.forEach { dest ->
            NavigationBarItem(
                selected =
                    currentDestination?.hierarchy?.any { it.route == dest.route } == true ||
                        (
                            dest == Destination.Settings &&
                                SETTINGS_TAB_DESTINATIONS.any { other ->
                                    currentDestination?.route?.substringBefore("?") ==
                                        other.route.substringBefore("?")
                                }
                        ),
                onClick = {
                    navController.navigate(dest.route) {
                        popUpTo(navController.graph.startDestinationId) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                },
                // contentDescription null: the label below carries the name; duplicating it
                // on the icon makes TalkBack announce each destination twice ("Map, Map").
                icon = { Icon(dest.icon, contentDescription = null) },
                label = { Text(stringResource(dest.labelRes)) },
            )
        }
    }
}

@Composable
internal fun AppNavHost(
    navController: NavHostController,
    container: AppContainer,
    modifier: Modifier,
) {
    NavHost(
        navController = navController,
        startDestination = Destination.Record.route,
        modifier = modifier,
    ) {
        composable(Destination.Record.route) {
            RecordScreen(
                container,
                onOpenStats = { tripId -> navController.navigate(Destination.Stats.routeFor(tripId)) { launchSingleTop = true } },
            )
        }
        composable(Destination.History.route) {
            HistoryScreen(
                container,
                onOpenRecord = { navController.openRecordTab() },
                onBack = { navController.popBackStack() },
            )
        }
        composable(Destination.Map.route) {
            GlobalMapScreen(
                container,
                onOpenStats = { tripId -> navController.navigate(Destination.Stats.routeFor(tripId)) { launchSingleTop = true } },
            )
        }
        composable(
            Destination.Stats.route,
            arguments =
                listOf(
                    navArgument("tripId") {
                        type = NavType.LongType
                        defaultValue = -1L
                    },
                ),
        ) { backStackEntry ->
            val tripId = backStackEntry.arguments?.getLong("tripId")?.takeIf { it != -1L }
            StatsScreen(
                container,
                tripId = tripId,
                onOpenRecord = { navController.openRecordTab() },
                onBack = { navController.popBackStack() },
            )
        }
        composable(Destination.OfflineMaps.route) {
            OfflineMapsScreen(container, onBack = { navController.popBackStack() })
        }
        composable(Destination.Customize.route) {
            CustomizeScreen(container, onBack = { navController.popBackStack() })
        }
        composable(Destination.Settings.route) {
            SettingsScreen(
                container,
                onOpenOfflineMaps = { navController.navigate(Destination.OfflineMaps.route) { launchSingleTop = true } },
                onOpenHistory = { navController.navigate(Destination.History.route) { launchSingleTop = true } },
                onOpenStats = { navController.navigate(Destination.Stats.routeFor(null)) { launchSingleTop = true } },
                onOpenCustomize = { navController.navigate(Destination.Customize.route) { launchSingleTop = true } },
            )
        }
    }
}

private fun NavHostController.openRecordTab() = openTab(Destination.Record.route)

internal fun NavHostController.openTab(route: String) {
    navigate(route) {
        popUpTo(graph.startDestinationId) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
