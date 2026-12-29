// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.JniUtils
import helium314.keyboard.latin.utils.NextScreenIcon
import helium314.keyboard.latin.utils.SubtypeLocaleUtils.displayName
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.Theme
import helium314.keyboard.latin.utils.previewDark
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.initPreview
import helium314.keyboard.settings.preferences.OneUiFocusCard
import helium314.keyboard.settings.preferences.OneUiInsetDivider
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.preferences.PreferenceCategory
import helium314.keyboard.settings.screens.gesturedata.END_DATE_EPOCH_MILLIS
import helium314.keyboard.settings.screens.gesturedata.TWO_WEEKS_IN_MILLIS

@Composable
fun MainSettingsScreen(
    onClickAbout: () -> Unit,
    onClickTextCorrection: () -> Unit,
    onClickPreferences: () -> Unit,
    onClickToolbar: () -> Unit,
    onClickGestureTyping: () -> Unit,
    onClickDataGathering: () -> Unit,
    onClickAdvanced: () -> Unit,
    onClickAppearance: () -> Unit,
    onClickLanguage: () -> Unit,
    onClickLayouts: () -> Unit,
    onClickDictionaries: () -> Unit,
    onClickBack: () -> Unit,
    onClickNeuralIme: () -> Unit = {},
) {
    SearchSettingsScreen(
        onClickBack = onClickBack,
        title = stringResource(R.string.ime_settings),
        settings = emptyList(),
    ) {
        val enabledSubtypes = SubtypeSettings.getEnabledSubtypes(true)
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
        ) { innerPadding ->
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(innerPadding)
                    .padding(bottom = 24.dp)
            ) {
                Spacer(Modifier.height(6.dp))

                // Primary Smart Typing & Personal Dictionary entry (calm monochrome-cobalt card, zero neon)
                OneUiFocusCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Preference(
                        name = stringResource(R.string.typeflow_smart_typing_title),
                        description = stringResource(R.string.typeflow_smart_typing_desc),
                        onClick = onClickNeuralIme,
                        icon = R.drawable.ic_dictionary,
                        iconTint = Color(0xFF4A82F0)
                    ) { NextScreenIcon() }
                }

                // Group 1: Languages & Input
                PreferenceCategory(stringResource(R.string.typeflow_cat_languages_input))
                OneUiFocusCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Preference(
                        name = stringResource(R.string.language_and_layouts_title),
                        description = enabledSubtypes.joinToString(", ") { it.displayName() },
                        onClick = onClickLanguage,
                        icon = R.drawable.ic_settings_languages,
                        iconTint = Color(0xFF3E82F7)
                    ) { NextScreenIcon() }
                    OneUiInsetDivider(withIconIndent = true)
                    Preference(
                        name = stringResource(R.string.settings_screen_correction),
                        onClick = onClickTextCorrection,
                        icon = R.drawable.ic_settings_correction,
                        iconTint = Color(0xFF4A82F0)
                    ) { NextScreenIcon() }
                    if (JniUtils.sHaveGestureLib) {
                        OneUiInsetDivider(withIconIndent = true)
                        Preference(
                            name = stringResource(R.string.settings_screen_gesture),
                            onClick = onClickGestureTyping,
                            icon = R.drawable.ic_settings_gesture,
                            iconTint = Color(0xFF5A78E6)
                        ) { NextScreenIcon() }
                    }
                }

                // Group 2: Appearance & Toolbar
                PreferenceCategory(stringResource(R.string.typeflow_cat_style_layout))
                OneUiFocusCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Preference(
                        name = stringResource(R.string.settings_screen_appearance),
                        onClick = onClickAppearance,
                        icon = R.drawable.ic_settings_appearance,
                        iconTint = Color(0xFF6B7FD7)
                    ) { NextScreenIcon() }
                    OneUiInsetDivider(withIconIndent = true)
                    Preference(
                        name = stringResource(R.string.settings_screen_toolbar),
                        onClick = onClickToolbar,
                        icon = R.drawable.ic_settings_toolbar,
                        iconTint = Color(0xFF4F86C6)
                    ) { NextScreenIcon() }
                    OneUiInsetDivider(withIconIndent = true)
                    Preference(
                        name = stringResource(R.string.settings_screen_preferences),
                        onClick = onClickPreferences,
                        icon = R.drawable.ic_settings_preferences,
                        iconTint = Color(0xFF3E8E7E)
                    ) { NextScreenIcon() }
                    OneUiInsetDivider(withIconIndent = true)
                    Preference(
                        name = stringResource(R.string.settings_screen_secondary_layouts),
                        onClick = onClickLayouts,
                        icon = R.drawable.ic_settings_layout,
                        iconTint = Color(0xFF5C7AEA)
                    ) { NextScreenIcon() }
                }

                // Group 3: Dictionaries & System
                PreferenceCategory(stringResource(R.string.typeflow_cat_dict_system))
                OneUiFocusCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Preference(
                        name = stringResource(R.string.dictionary_settings_category),
                        onClick = onClickDictionaries,
                        icon = R.drawable.ic_dictionary,
                        iconTint = Color(0xFF4285F4)
                    ) { NextScreenIcon() }
                    OneUiInsetDivider(withIconIndent = true)
                    Preference(
                        name = stringResource(R.string.settings_screen_advanced),
                        onClick = onClickAdvanced,
                        icon = R.drawable.ic_settings_advanced,
                        iconTint = Color(0xFF7D8597)
                    ) { NextScreenIcon() }
                    OneUiInsetDivider(withIconIndent = true)
                    Preference(
                        name = stringResource(R.string.settings_screen_about),
                        onClick = onClickAbout,
                        icon = R.drawable.ic_settings_about,
                        iconTint = Color(0xFF6C7588)
                    ) { NextScreenIcon() }
                }
            }
        }
    }
}

@Preview
@Composable
private fun PreviewScreen() {
    initPreview(LocalContext.current)
    Theme(previewDark) {
        Surface {
            MainSettingsScreen({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
        }
    }
}
