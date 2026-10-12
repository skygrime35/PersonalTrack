package com.personaltrack.ui.history

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.personaltrack.data.db.TripEntity

/** [rememberSaveable] has no built-in [Saver] for [Set]; stores the selection as a plain [List] instead. */
private val SelectedIdsSaver: Saver<Set<Long>, Any> =
    listSaver(
        save = { it.toList() },
        restore = { it.toSet() },
    )

/**
 * The History list's multi-select state: the selected ids (saved across the merge-preview round trip)
 * plus the two row callbacks, built once so every row receives the same reference.
 */
@Stable
internal class TripSelection(
    idsState: MutableState<Set<Long>>,
    onOpenTrip: (Long) -> Unit,
) {
    var ids by idsState

    val active: Boolean get() = ids.isNotEmpty()

    fun clear() {
        ids = emptySet()
    }

    // Stable (built once, never rebuilt): read `ids` live at invocation time instead of closing over a
    // snapshot, so `items(trips)` can hand every row the same callback reference — was a fresh closure
    // allocated per row on every recomposition.
    val onTripClick: (Long) -> Unit = { id ->
        if (ids.isNotEmpty()) {
            ids = if (id in ids) ids - id else ids + id
        } else {
            onOpenTrip(id)
        }
    }
    val onTripLongClick: (Long) -> Unit = { id -> if (ids.isEmpty()) ids = setOf(id) }
}

@Composable
internal fun rememberTripSelection(
    trips: List<TripEntity>,
    onOpenTrip: (Long) -> Unit,
): TripSelection {
    val idsState = rememberSaveable(stateSaver = SelectedIdsSaver) { mutableStateOf(emptySet<Long>()) }
    val selection = remember { TripSelection(idsState, onOpenTrip) }

    // Drops ids no longer present in `trips` from the selection — the only way that happens is a
    // merge started from this same selection deleting its source trips; without this, a stale id
    // lingers (surviving via rememberSaveable across the MergePreviewScreen round trip) and keeps
    // selection mode showing a wrong count. Nothing to reconcile outside selection mode — skips
    // building the full-list HashSet on every `trips` change while the selection is empty.
    LaunchedEffect(trips) {
        if (selection.ids.isEmpty()) return@LaunchedEffect
        val liveIds = trips.mapTo(HashSet()) { it.id }
        if (selection.ids.any { it !in liveIds }) selection.ids = selection.ids.intersect(liveIds)
    }

    BackHandler(enabled = selection.active) { selection.clear() }
    return selection
}
