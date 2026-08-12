package com.personaltrack.ui.offline

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.personaltrack.R
import com.personaltrack.map.OfflineContentSelection

private val CONTENT_SELECTION_CHOICES =
    listOf(OfflineContentSelection.BASE_MAP, OfflineContentSelection.TERRAIN, OfflineContentSelection.BOTH)

private fun contentSelectionLabelRes(selection: OfflineContentSelection): Int =
    when (selection) {
        OfflineContentSelection.BASE_MAP -> R.string.offline_content_selector_map
        OfflineContentSelection.TERRAIN -> R.string.offline_content_selector_terrain
        OfflineContentSelection.BOTH -> R.string.offline_content_selector_both
    }

/** Lets the user pick which content(s) — base map, terrain, or both — a new offline download should fetch. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineContentSelector(
    selection: OfflineContentSelection,
    onSelectionChange: (OfflineContentSelection) -> Unit,
    modifier: Modifier = Modifier,
) {
    SingleChoiceSegmentedButtonRow(modifier = modifier.fillMaxWidth()) {
        CONTENT_SELECTION_CHOICES.forEachIndexed { index, choice ->
            SegmentedButton(
                selected = choice == selection,
                onClick = { onSelectionChange(choice) },
                shape = SegmentedButtonDefaults.itemShape(index, CONTENT_SELECTION_CHOICES.size),
            ) {
                Text(stringResource(contentSelectionLabelRes(choice)))
            }
        }
    }
}
