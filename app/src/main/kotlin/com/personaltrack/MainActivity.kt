package com.personaltrack

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.personaltrack.core.UnitSystem
import com.personaltrack.data.AppContainer
import com.personaltrack.data.settings.AppLocale
import com.personaltrack.data.settings.ThemeMode
import com.personaltrack.ui.common.InterruptedRecordingDialog
import com.personaltrack.ui.common.LocalMapMenuLabels
import com.personaltrack.ui.common.LocalUnitSystem
import com.personaltrack.ui.theme.PersonalTrackTheme
import kotlinx.coroutines.launch
import android.graphics.Color as AndroidColor

class MainActivity : ComponentActivity() {
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestNotificationPermissionIfNeeded()
        val container = (application as PersonalTrackApp).container
        container.warmUpTrackPresenter()
        setContent {
            val themeMode by container.settings.themeMode.collectAsStateWithLifecycle(initialValue = ThemeMode.SYSTEM)
            val unitSystem by container.settings.unitSystem.collectAsStateWithLifecycle(initialValue = UnitSystem.METRIC)
            val mapMenuLabels by container.settings.mapMenuLabels.collectAsStateWithLifecycle(initialValue = true)
            val darkTheme =
                when (themeMode) {
                    ThemeMode.SYSTEM -> isSystemInDarkTheme()
                    ThemeMode.LIGHT -> false
                    ThemeMode.DARK -> true
                }
            // enableEdgeToEdge() at onCreate only knows the *system* theme; once the user's own
            // choice resolves (possibly overriding it), re-apply so status/nav bar icon contrast
            // follows the forced mode instead of staying keyed to the device setting.
            LaunchedEffect(darkTheme) {
                val style =
                    if (darkTheme) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            PersonalTrackTheme(darkTheme = darkTheme) {
                CompositionLocalProvider(
                    LocalUnitSystem provides unitSystem,
                    LocalMapMenuLabels provides mapMenuLabels,
                ) {
                    AppShell(container)
                }
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

/** Top-level destinations of the bottom navigation. */
enum class Destination(
    val route: String,
    val labelRes: Int,
    val icon: ImageVector,
    val inBottomBar: Boolean = true,
) {
    Record("record", R.string.nav_record, Icons.Filled.FiberManualRecord),
    History("history", R.string.nav_history, Icons.Filled.History, inBottomBar = false),
    Map("map", R.string.nav_map, Icons.Filled.Map),

    // Optional tripId arg: absent/-1 means "no trip selected" (default), see StatsScreen.routeFor.
    Stats("stats?tripId={tripId}", R.string.nav_stats, Icons.Filled.BarChart, inBottomBar = false),
    OfflineMaps("offline", R.string.nav_maps, Icons.Filled.Layers, inBottomBar = false),
    Settings("settings", R.string.nav_settings, Icons.Filled.Settings),
    Customize("customize", R.string.settings_customize_title, Icons.Filled.Settings, inBottomBar = false),
}

/**
 * Builds a navigable route for [Destination.Stats]: `"stats?tripId=<id>"`, or `-1` (matching the
 * route's own `defaultValue`) for [tripId] == null, i.e. "no trip selected" — the Session card then
 * has nothing to show.
 */
fun Destination.routeFor(tripId: Long?): String = "${route.substringBefore("?")}?tripId=${tripId ?: -1L}"

/** Destinations reached only via Settings (no bottom-bar item of their own) that still highlight it. */
internal val SETTINGS_TAB_DESTINATIONS =
    listOf(Destination.OfflineMaps, Destination.Stats, Destination.History, Destination.Customize)

@Composable
fun AppShell(container: AppContainer) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val notice by container.settings.interruptedRecording.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    notice?.let { pending ->
        InterruptedRecordingDialog(
            pending,
            onOpenSetup = {
                scope.launch { container.settings.setInterruptedRecording(null) }
                navController.openTab(Destination.Settings.route)
            },
            onDismiss = { scope.launch { container.settings.setInterruptedRecording(null) } },
        )
    }

    Scaffold(
        // Top status-bar inset is left to each destination's own top bar (or, for full-bleed map
        // screens, to the specific overlay that needs it) so it is applied exactly once. Reserving
        // it here too used to stack with every screen's own inset handling, pushing titles ~2x the
        // status-bar height below the top of the screen.
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
        bottomBar = {
            AppBottomBar(navController, currentDestination)
        },
    ) { padding ->
        AppNavHost(navController, container, Modifier.padding(padding))
    }
}
