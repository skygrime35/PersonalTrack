package com.personaltrack.ui.settings

import android.app.Activity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personaltrack.R
import com.personaltrack.core.UnitSystem
import com.personaltrack.data.settings.AppLanguage
import com.personaltrack.data.settings.AppLocale
import com.personaltrack.data.settings.ThemeMode
import com.personaltrack.ui.common.FeedbackHintState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppearanceSection(
    viewModel: SettingsViewModel,
    feedbackHints: FeedbackHintState,
) {
    val context = LocalContext.current
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()

    Column {
        Text(stringResource(R.string.settings_section_appearance), style = MaterialTheme.typography.titleMedium)

        Text(
            stringResource(R.string.settings_theme_label),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(top = 12.dp),
        )
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            THEME_MODE_CHOICES.forEachIndexed { index, choice ->
                SegmentedButton(
                    selected = choice == themeMode,
                    onClick = {
                        viewModel.setThemeMode(choice)
                        feedbackHints.show(context.getString(themeModeHintRes(choice)))
                    },
                    shape = SegmentedButtonDefaults.itemShape(index, THEME_MODE_CHOICES.size),
                ) {
                    Text(stringResource(themeModeLabelRes(choice)))
                }
            }
        }

        LanguageSelector(feedbackHints)
        UnitsSelector(viewModel, feedbackHints)
    }
}

private val THEME_MODE_CHOICES = listOf(ThemeMode.SYSTEM, ThemeMode.LIGHT, ThemeMode.DARK)

private fun themeModeLabelRes(mode: ThemeMode): Int =
    when (mode) {
        ThemeMode.SYSTEM -> R.string.settings_theme_system
        ThemeMode.LIGHT -> R.string.settings_theme_light
        ThemeMode.DARK -> R.string.settings_theme_dark
    }

private fun themeModeHintRes(mode: ThemeMode): Int =
    when (mode) {
        ThemeMode.SYSTEM -> R.string.settings_hint_theme_system
        ThemeMode.LIGHT -> R.string.settings_hint_theme_light
        ThemeMode.DARK -> R.string.settings_hint_theme_dark
    }

/**
 * Five options don't fit a segmented row (see [ThemeMode]'s three-way one above), so language uses
 * a dropdown instead. Current value is read once via [AppLocale.current] — below API 33 this
 * Activity gets recreated on a change (see [AppLocale.apply]'s contract), so a fresh `remember`
 * on the new composition is enough to pick it back up; on API 33+ [AppLocale.apply] recreates
 * nothing itself, so this local state is what keeps the dropdown in sync with the just-applied
 * choice until the process eventually restarts.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanguageSelector(feedbackHints: FeedbackHintState) {
    val context = LocalContext.current
    var currentLanguage by remember { mutableStateOf(AppLocale.current(context)) }
    var expanded by remember { mutableStateOf(false) }

    Text(
        stringResource(R.string.settings_language_label),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.padding(top = 16.dp),
    )
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = Modifier.padding(top = 8.dp),
    ) {
        TextField(
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true).fillMaxWidth(),
            readOnly = true,
            value = stringResource(languageLabelRes(currentLanguage)),
            onValueChange = {},
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            LANGUAGE_CHOICES.forEach { language ->
                DropdownMenuItem(
                    text = { Text(stringResource(languageLabelRes(language))) },
                    onClick = {
                        expanded = false
                        if (language != currentLanguage) {
                            currentLanguage = language
                            val recreateNeeded = AppLocale.apply(context, language)
                            feedbackHints.show(context.getString(languageHintRes(language)))
                            if (recreateNeeded) (context as? Activity)?.recreate()
                        }
                    },
                )
            }
        }
    }
}

private val LANGUAGE_CHOICES = listOf(AppLanguage.SYSTEM, AppLanguage.EN, AppLanguage.FR, AppLanguage.ES, AppLanguage.DE)

private fun languageLabelRes(language: AppLanguage): Int =
    when (language) {
        AppLanguage.SYSTEM -> R.string.settings_language_system
        AppLanguage.EN -> R.string.settings_language_en
        AppLanguage.FR -> R.string.settings_language_fr
        AppLanguage.ES -> R.string.settings_language_es
        AppLanguage.DE -> R.string.settings_language_de
    }

private fun languageHintRes(language: AppLanguage): Int =
    when (language) {
        AppLanguage.SYSTEM -> R.string.settings_hint_language_system
        AppLanguage.EN -> R.string.settings_hint_language_en
        AppLanguage.FR -> R.string.settings_hint_language_fr
        AppLanguage.ES -> R.string.settings_hint_language_es
        AppLanguage.DE -> R.string.settings_hint_language_de
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UnitsSelector(
    viewModel: SettingsViewModel,
    feedbackHints: FeedbackHintState,
) {
    val context = LocalContext.current
    val unitSystem by viewModel.unitSystem.collectAsStateWithLifecycle()

    Text(
        stringResource(R.string.settings_units_label),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.padding(top = 16.dp),
    )
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        UNIT_SYSTEM_CHOICES.forEachIndexed { index, choice ->
            SegmentedButton(
                selected = choice == unitSystem,
                onClick = {
                    viewModel.setUnitSystem(choice)
                    feedbackHints.show(context.getString(unitSystemHintRes(choice)))
                },
                shape = SegmentedButtonDefaults.itemShape(index, UNIT_SYSTEM_CHOICES.size),
            ) {
                Text(stringResource(unitSystemLabelRes(choice)))
            }
        }
    }
}

private val UNIT_SYSTEM_CHOICES = listOf(UnitSystem.METRIC, UnitSystem.IMPERIAL)

private fun unitSystemLabelRes(units: UnitSystem): Int =
    when (units) {
        UnitSystem.METRIC -> R.string.settings_units_metric
        UnitSystem.IMPERIAL -> R.string.settings_units_imperial
    }

private fun unitSystemHintRes(units: UnitSystem): Int =
    when (units) {
        UnitSystem.METRIC -> R.string.settings_hint_units_metric
        UnitSystem.IMPERIAL -> R.string.settings_hint_units_imperial
    }
