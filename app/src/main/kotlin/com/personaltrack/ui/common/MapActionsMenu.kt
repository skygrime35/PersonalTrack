package com.personaltrack.ui.common

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.personaltrack.R

/**
 * One entry of a [MapActionsMenu]'s speed dial. [label] doubles as the item's icon
 * `contentDescription`; [stateDescription] is read by TalkBack for toggle-shaped items (on/off,
 * current mode). Tapping an item never collapses the menu — see [MapActionsMenu].
 */
@Immutable
data class MapMenuItem(
    val icon: ImageVector,
    val label: String,
    val stateDescription: String? = null,
    val visible: Boolean = true,
    val onClick: () -> Unit,
)

private const val MENU_ANIMATION_MS = 180
private const val FAB_ROTATION_MS = 200
private const val FAB_ROTATION_DEGREES = 90f

/**
 * Common height every control in the bottom map control bar shares — the main [MapActionsMenu] FAB,
 * its expanded items, and [com.personaltrack.ui.common.GradientLegend] — so they all line up on the
 * same baseline regardless of screen (GlobalMap, Record, TripDetail).
 */
val MAP_CONTROL_HEIGHT = 40.dp

/** Whether [MapMenuItemRow] shows its text label next to the icon — backs Settings > Personalization
 *  "Map menu > Show button labels" (see [com.personaltrack.data.settings.SettingsRepository.mapMenuLabels]),
 *  provided at the app root ([com.personaltrack.MainActivity]) alongside [com.personaltrack.ui.common.LocalUnitSystem].
 *  True by default so a screen composed without a provider (e.g. a preview) still shows labels. Icons always keep
 *  their own `contentDescription`/`stateDescription` regardless of this value — only the visible text surface
 *  is affected, accessibility is unchanged. */
val LocalMapMenuLabels = compositionLocalOf { true }

/**
 * A single speed-dial FAB replacing a stack of always-visible FABs on a map screen: tapping the
 * main FAB reveals [items] (top to bottom in list order) as labeled small FABs. The menu stays open
 * across item taps — it only collapses on a tap outside, a back press, or tapping the main FAB again
 * (its icon switches to a close icon while expanded, doubling as the explicit close affordance).
 *
 * [modifier] should span the whole map area (e.g. `Modifier.fillMaxSize()`) — it hosts the
 * closed-menu tap-catcher — while [fabModifier] carries the corner's own insets/padding, applied
 * only to the FAB column itself. The main FAB and every item FAB render at [MAP_CONTROL_HEIGHT]
 * (a [SmallFloatingActionButton]).
 */
@Composable
fun MapActionsMenu(
    items: List<MapMenuItem>,
    modifier: Modifier = Modifier,
    fabModifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val reduceMotion = rememberReduceMotion()

    BackHandler(enabled = expanded) { expanded = false }

    Box(modifier) {
        // Composed only while open, so a closed menu leaves the map's own pan/zoom gestures
        // completely untouched — no pointerInput at all sits over the map when there's nothing to
        // dismiss.
        if (expanded) {
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures { expanded = false } },
            )
        }

        Column(
            modifier = fabModifier.align(Alignment.BottomEnd),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(tween(MENU_ANIMATION_MS)) + slideInVertically(tween(MENU_ANIMATION_MS)) { if (reduceMotion) 0 else it / 2 },
                exit = fadeOut(tween(MENU_ANIMATION_MS)) + slideOutVertically(tween(MENU_ANIMATION_MS)) { if (reduceMotion) 0 else it / 2 },
            ) {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items.filter { it.visible }.forEach { item ->
                        MapMenuItemRow(item = item, onClick = item.onClick)
                    }
                }
            }

            val rotation by animateFloatAsState(
                targetValue = if (expanded) FAB_ROTATION_DEGREES else 0f,
                animationSpec = tween(if (reduceMotion) 0 else FAB_ROTATION_MS),
                label = "mapActionsFabRotation",
            )
            val openLabel = stringResource(if (expanded) R.string.map_actions_close else R.string.map_actions_open)
            val icon = if (expanded) Icons.Filled.Close else Icons.Filled.Tune
            SmallFloatingActionButton(onClick = { expanded = !expanded }, modifier = Modifier.size(MAP_CONTROL_HEIGHT)) {
                Icon(
                    imageVector = icon,
                    contentDescription = openLabel,
                    modifier = Modifier.graphicsLayer { rotationZ = rotation },
                )
            }
        }
    }
}

@Composable
private fun MapMenuItemRow(
    item: MapMenuItem,
    onClick: () -> Unit,
) {
    val showLabels = LocalMapMenuLabels.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (showLabels) {
            Surface(
                onClick = onClick,
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                shadowElevation = 2.dp,
                modifier = Modifier.clearAndSetSemantics {},
            ) {
                Text(
                    text = item.label,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
        SmallFloatingActionButton(
            onClick = onClick,
            modifier =
                Modifier
                    .let { if (showLabels) it.padding(start = 8.dp) else it }
                    .size(MAP_CONTROL_HEIGHT)
                    .semantics {
                        item.stateDescription?.let { stateDescription = it }
                    },
        ) {
            // contentDescription stays item.label regardless of showLabels: TalkBack has no visual
            // Surface to read from when labels are hidden, so the icon itself must still announce it.
            Icon(imageVector = item.icon, contentDescription = item.label)
        }
    }
}
