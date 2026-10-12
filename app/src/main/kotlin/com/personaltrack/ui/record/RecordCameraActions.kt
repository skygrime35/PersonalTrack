package com.personaltrack.ui.record

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.personaltrack.R
import com.personaltrack.map.TrackRenderer
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.ui.common.FeedbackHintState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng

internal const val LIVE_POSITION_ZOOM = 17.0

/**
 * Camera actions behind MapActionsMenu's "Center on me" and "Reset view" items. Rebuilt on every
 * composition (cheap) so [trackPoints] is the latest list; [currentSnapshot] is read through its
 * State so a menu item memoized on keys that skip GPS fixes still sees the truly latest fix.
 */
internal class RecordCameraActions(
    private val context: Context,
    private val scope: CoroutineScope,
    private val snackbarHostState: SnackbarHostState,
    private val fusedClient: FusedLocationProviderClient,
    private val feedbackHints: FeedbackHintState,
    private val state: RecordMapState,
    private val currentSnapshot: State<RecordingSnapshot>,
    private val trackPoints: List<TrackRenderer.TrackPoint>,
) {
    private fun centerOn(
        lat: Double,
        lon: Double,
    ) {
        // Unconditional, like every other menu-item hint (Relief/Waypoints/Map mode/Display mode all
        // confirm their new state on every tap regardless of the prior one) — previously gated on
        // `!followEnabled`, which silently swallowed the hint whenever "Center on me" was tapped
        // while already following (e.g. right after a fresh recenter, or when follow was never
        // paused in the first place), reported as "resumed hint doesn't reliably appear".
        feedbackHints.show(context.getString(R.string.record_hint_follow_resumed))
        state.followEnabled = true
        state.map?.easeCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, lon), LIVE_POSITION_ZOOM))
    }

    private fun showNoFixYet() {
        scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.record_no_fix_yet)) }
    }

    fun recenterOnMe() {
        val lat = currentSnapshot.value.lastLat
        val lon = currentSnapshot.value.lastLon
        if (lat != null && lon != null) {
            centerOn(lat, lon)
            return
        }
        val hasFineLocation =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        if (!hasFineLocation) {
            showNoFixYet()
            return
        }
        fusedClient.lastLocation
            .addOnSuccessListener { location ->
                if (location != null) centerOn(location.latitude, location.longitude) else showNoFixYet()
            }
            .addOnFailureListener { showNoFixYet() }
    }

    // MapActionsMenu's "Reset view" item: bearing/tilt back to 0 on the trip's bounds (if any points
    // are on screen yet) or the last fix, otherwise a no-op. Early-returns on every case with nothing
    // to reset instead of nesting the follow-paused queue inside two leaf branches — that queue is
    // written exactly once, right before the single return that actually moved the camera.
    fun resetView() {
        val currentMap = state.map ?: return
        if (trackPoints.isNotEmpty()) {
            TrackRenderer.cameraToBounds(currentMap, trackPoints, bearing = 0.0, tilt = 0.0)
        } else {
            val lat = currentSnapshot.value.lastLat
            val lon = currentSnapshot.value.lastLon
            if (lat == null || lon == null) return
            val position =
                CameraPosition.Builder()
                    .target(LatLng(lat, lon))
                    .zoom(LIVE_POSITION_ZOOM)
                    .bearing(0.0)
                    .tilt(0.0)
                    .build()
            currentMap.easeCamera(CameraUpdateFactory.newCameraPosition(position))
        }
        state.followEnabled = false
        feedbackHints.show(context.getString(R.string.record_hint_follow_paused))
    }
}
