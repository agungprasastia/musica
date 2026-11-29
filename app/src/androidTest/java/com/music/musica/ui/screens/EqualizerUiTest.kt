package com.music.musica.ui.screens

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.music.musica.R
import com.music.musica.core.model.ThemeMode
import com.music.musica.core.settings.UserSettings
import com.music.musica.playback.EqualizerMode
import com.music.musica.playback.EqualizerPreset
import com.music.musica.ui.theme.MusicaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class EqualizerUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun equalizerScreen_togglesModeOpensPresetsResetsAndLaunchesSystemEq() {
        var settings by mutableStateOf(UserSettings())
        var presetsOpened = false
        var systemEqClicks = 0

        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                EqualizerScreen(
                    settings = settings,
                    hazeState = null,
                    frostedGlassEnabled = false,
                    bottomPadding = 0.dp,
                    onBack = {},
                    onSetEnabled = { settings = settings.copy(equalizerEnabled = it) },
                    onSetMode = { settings = settings.copy(equalizerMode = it) },
                    onSetTone = { x, y -> settings = settings.copy(equalizerToneX = x, equalizerToneY = y) },
                    onSetFocused = { settings = settings.copy(equalizerFocused = it) },
                    onSetBands = { settings = settings.copy(equalizerBands = it) },
                    onResetFlat = { settings = settings.copy(equalizerBands = EqualizerPreset.FLAT.bands) },
                    onSetBalance = { settings = settings.copy(equalizerBalance = it) },
                    onOpenPresets = { presetsOpened = true },
                    onOpenSystemEqualizer = { systemEqClicks++ },
                )
            }
        }

        // System Equalizer row is always interactive even while in-app EQ is off
        composeRule.onNodeWithText(context.getString(R.string.settings_equalizer))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, systemEqClicks)

        // Enable in-app Equalizer via master toggle row (index 0 is header title, index 1 is toggle row)
        composeRule.onAllNodesWithText(context.getString(R.string.equalizer_title))[1]
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertTrue(settings.equalizerEnabled)

        // Dynamic mode shows Tone, Broad, Focused
        composeRule.onNodeWithText(context.getString(R.string.equalizer_broad)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.equalizer_focused))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertTrue(settings.equalizerFocused)

        // Switch to Manual mode -> shows Preset row, 7 frequency bands, and Reset to Flat
        composeRule.onNodeWithText(context.getString(R.string.equalizer_manual))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(EqualizerMode.MANUAL, settings.equalizerMode)

        composeRule.onNodeWithText(context.getString(R.string.equalizer_preset))
            .assertIsDisplayed()
            .performClick()
        assertTrue(presetsOpened)

        composeRule.onNodeWithText("60").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("14k").assertIsDisplayed()

        // Apply Bass Boost then Reset to Flat
        composeRule.runOnIdle {
            settings = settings.copy(equalizerBands = EqualizerPreset.BASS_BOOST.bands)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.eq_preset_bass_boost)).assertIsDisplayed()

        composeRule.onNodeWithText(context.getString(R.string.equalizer_reset))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(EqualizerPreset.FLAT, settings.equalizerPreset)
    }

    @Test
    fun equalizerPresetScreen_selectsPresetAndInvokesCallback() {
        var picked: EqualizerPreset? = null
        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.LIGHT) {
                EqualizerPresetScreen(
                    selectedPreset = EqualizerPreset.FLAT,
                    hazeState = null,
                    frostedGlassEnabled = false,
                    bottomPadding = 0.dp,
                    onBack = {},
                    onSelectPreset = { picked = it },
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.eq_preset_rock))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(EqualizerPreset.ROCK, picked)
    }

    @Test
    fun equalizerScreen_blocksModeSelectionWhileDisabled() {
        var settings by mutableStateOf(UserSettings(equalizerEnabled = false, equalizerMode = EqualizerMode.DYNAMIC))
        var modeChangeCount = 0

        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                EqualizerScreen(
                    settings = settings,
                    hazeState = null,
                    frostedGlassEnabled = false,
                    bottomPadding = 0.dp,
                    onBack = {},
                    onSetEnabled = { settings = settings.copy(equalizerEnabled = it) },
                    onSetMode = {
                        modeChangeCount++
                        settings = settings.copy(equalizerMode = it)
                    },
                    onSetTone = { _, _ -> },
                    onSetFocused = {},
                    onSetBands = {},
                    onResetFlat = {},
                    onSetBalance = {},
                    onOpenPresets = {},
                    onOpenSystemEqualizer = {},
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.equalizer_manual))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(0, modeChangeCount)
        assertEquals(EqualizerMode.DYNAMIC, settings.equalizerMode)
    }
}
