package com.personaltrack.ui.map
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.personaltrack.R
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.trips.TripNaming

/**
 * Single entry point for what the map shows (must-have #8): a time period, only the trip
 * currently recording, or an explicit set of completed trips. Replaces the former standalone
 * period-filter chip row — the map's [FilterChip] button above opens this.
 */
@Composable
internal fun TripDisplayFilterDialog(
    current: TripDisplayFilter,
    recordingActive: Boolean,
    onDismiss: () -> Unit,
    onSelectPeriod: (PeriodFilter) -> Unit,
    onSelectCustomRange: () -> Unit,
    onSelectActiveOnly: () -> Unit,
    onSelectChooseTrips: () -> Unit,
) {
    val currentPeriod = (current as? TripDisplayFilter.Period)?.period
    val selectionCount = (current as? TripDisplayFilter.Selection)?.tripIds?.size
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.global_map_filter_dialog_title)) },
        text = {
            Column(modifier = Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterOptionSurface(
                    selected = currentPeriod == PeriodFilter.AllTime,
                    onClick = { onSelectPeriod(PeriodFilter.AllTime) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.global_map_filter_all_time))
                }
                PeriodChipRow(currentPeriod, onSelectPeriod, onSelectCustomRange)
                FilterOptionSurface(
                    selected = current is TripDisplayFilter.Selection,
                    onClick = onSelectChooseTrips,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        if (selectionCount != null) {
                            pluralStringResource(R.plurals.global_map_filter_button_trips, selectionCount, selectionCount)
                        } else {
                            stringResource(R.string.global_map_filter_choose_trips)
                        },
                    )
                }
                FilterOptionSurface(
                    selected = current is TripDisplayFilter.ActiveOnly,
                    enabled = recordingActive,
                    onClick = onSelectActiveOnly,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.global_map_filter_current_recording))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.global_map_date_range_cancel)) }
        },
    )
}

@Composable
private fun PeriodChipRow(
    currentPeriod: PeriodFilter?,
    onSelectPeriod: (PeriodFilter) -> Unit,
    onSelectCustomRange: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        PeriodChip(currentPeriod == PeriodFilter.ThisYear, R.string.global_map_filter_year_short) {
            onSelectPeriod(PeriodFilter.ThisYear)
        }
        PeriodChip(currentPeriod == PeriodFilter.ThisMonth, R.string.global_map_filter_month_short) {
            onSelectPeriod(PeriodFilter.ThisMonth)
        }
        PeriodChip(currentPeriod == PeriodFilter.ThisWeek, R.string.global_map_filter_week_short) {
            onSelectPeriod(PeriodFilter.ThisWeek)
        }
        PeriodChip(currentPeriod is PeriodFilter.Custom, R.string.global_map_filter_custom, onSelectCustomRange)
    }
}

@Composable
private fun RowScope.PeriodChip(
    selected: Boolean,
    @StringRes label: Int,
    onClick: () -> Unit,
) {
    FilterOptionSurface(
        selected = selected,
        onClick = onClick,
        modifier = Modifier.weight(1f),
        horizontalPadding = 2.dp,
    ) {
        Text(stringResource(label), maxLines = 1, style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * Selectable option surface shared by the trip-display filter and the choose-trips dialogs:
 * selection is conveyed by a color tint on the surface itself, never by a checkbox or radio mark —
 * that rendering is a deliberate, unchanged visual choice. [asCheckbox] only changes what TalkBack
 * announces: false (default, [TripDisplayFilterDialog]) exposes a mutually-exclusive
 * [Role.RadioButton] via [Modifier.selectable]; true ([ChooseTripsDialog]'s multi-select mode)
 * exposes a [Role.Checkbox] via [Modifier.toggleable] for its independent multi-selection. Either
 * way the click itself is carried by that selection modifier, not by [Surface], so it isn't
 * handled twice.
 *
 * [onLongClick] opts a row into [Modifier.combinedClickable] instead — used only by
 * [ChooseTripsDialog]'s single-tap-mode rows, where a plain click applies that trip immediately
 * and a long-press enters multi-select ([onLongClickLabel] is what TalkBack announces for that
 * long-press action). [stateDescription], when non-null, is read by TalkBack alongside the row's
 * own role/checked state — see call sites for what each mode conveys with it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FilterOptionSurface(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    horizontalPadding: Dp = 12.dp,
    asCheckbox: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    stateDescription: String? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val selectionModifier =
        when {
            onLongClick != null ->
                Modifier.combinedClickable(
                    enabled = enabled,
                    role = if (asCheckbox) Role.Checkbox else Role.Button,
                    onLongClickLabel = onLongClickLabel,
                    onLongClick = onLongClick,
                    onClick = onClick,
                )
            asCheckbox -> Modifier.toggleable(value = selected, enabled = enabled, role = Role.Checkbox, onValueChange = { onClick() })
            else -> Modifier.selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
        }
    val stateDescriptionModifier =
        if (stateDescription != null) Modifier.semantics { this.stateDescription = stateDescription } else Modifier
    Surface(
        modifier = modifier.alpha(if (enabled) 1f else 0.38f).then(selectionModifier).then(stateDescriptionModifier),
        shape = RoundedCornerShape(12.dp),
        color =
            if (selected) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = horizontalPadding, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

/**
 * Second-level dialog opened from "Choose trips...": a tinted list row per completed trip.
 * One click applies that trip alone and closes the dialog (see [TripSelectionState] doc); a
 * long-press switches the whole list into multi-select mode instead, where a click toggles a
 * checkbox and an explicit Apply button is needed. Reopens directly in multi-select mode, with
 * those trips checked, whenever [initiallySelected] is already a multi-trip selection.
 */
@Composable
internal fun ChooseTripsDialog(
    trips: List<TripEntity>,
    initiallySelected: Set<Long>,
    onDismiss: () -> Unit,
    onApplySingle: (Long) -> Unit,
    onApplyMulti: (Set<Long>) -> Unit,
) {
    var state by remember(trips) { mutableStateOf(TripSelectionState.initial(initiallySelected)) }
    val multiSelectLabel = stringResource(R.string.global_map_filter_multi_select_label)
    // Reused verbatim as the row-level stateDescription for a checked trip in multi-select mode
    // (see FilterOptionSurface's doc) — the same "N selected" phrasing the dialog title uses for
    // the whole list, just instantiated at N=1 to describe a single row's own checked state.
    val checkedRowDescription = pluralStringResource(R.plurals.history_selected_count, 1, 1)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (state.multiSelect) {
                    pluralStringResource(R.plurals.history_selected_count, state.selectedIds.size, state.selectedIds.size)
                } else {
                    stringResource(R.string.global_map_filter_choose_trips)
                },
            )
        },
        text = {
            Column {
                ChooseTripsList(
                    trips = trips,
                    state = state,
                    multiSelectLabel = multiSelectLabel,
                    checkedRowDescription = checkedRowDescription,
                    onApplySingle = onApplySingle,
                    onStateChange = { state = it },
                )
                if (!state.multiSelect) {
                    Text(
                        stringResource(R.string.global_map_filter_multi_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp, start = 4.dp),
                    )
                }
            }
        },
        confirmButton = {
            if (state.multiSelect) {
                TextButton(enabled = state.selectedIds.isNotEmpty(), onClick = { onApplyMulti(state.selectedIds) }) {
                    Text(stringResource(R.string.global_map_filter_apply))
                }
            } else {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.global_map_date_range_cancel)) }
            }
        },
        dismissButton =
            if (state.multiSelect) {
                { TextButton(onClick = onDismiss) { Text(stringResource(R.string.global_map_date_range_cancel)) } }
            } else {
                null
            },
    )
}

@Composable
private fun ChooseTripsList(
    trips: List<TripEntity>,
    state: TripSelectionState,
    multiSelectLabel: String,
    checkedRowDescription: String,
    onApplySingle: (Long) -> Unit,
    onStateChange: (TripSelectionState) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.heightIn(max = 400.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(trips, key = { it.id }) { trip ->
            val label = trip.name ?: TripNaming.defaultName(trip.startTs)
            val checked = trip.id in state.selectedIds
            FilterOptionSurface(
                selected = checked,
                onClick = {
                    if (state.multiSelect) {
                        onStateChange(state.toggle(trip.id))
                    } else {
                        onApplySingle(trip.id)
                    }
                },
                onLongClick = if (state.multiSelect) null else ({ onStateChange(state.enterMulti(trip.id)) }),
                onLongClickLabel = if (state.multiSelect) null else multiSelectLabel,
                stateDescription = if (state.multiSelect && checked) checkedRowDescription else null,
                modifier = Modifier.fillMaxWidth(),
                asCheckbox = state.multiSelect,
            ) {
                Text(label, modifier = Modifier.padding(start = 4.dp))
            }
        }
    }
}
