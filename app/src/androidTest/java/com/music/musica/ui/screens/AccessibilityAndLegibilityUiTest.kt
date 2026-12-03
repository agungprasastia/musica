package com.music.musica.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.musica.R
import com.music.musica.core.model.ArtistRef
import com.music.musica.core.model.ExploreCategory
import com.music.musica.core.model.ExploreFeed
import com.music.musica.core.model.Song
import com.music.musica.core.model.ThemeMode
import com.music.musica.core.model.UiState
import com.music.musica.core.settings.UserSettings
import com.music.musica.playback.EqualizerMode
import com.music.musica.playback.PlayerUiState
import com.music.musica.ui.components.MiniPlayer
import com.music.musica.ui.theme.MusicaTheme
import dev.chrisbanes.haze.HazeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccessibilityAndLegibilityUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun equalizerTonePad_exposesStateDescriptionAndCustomActionsForTalkBack() {
        var toneX by mutableStateOf(0)
        var toneY by mutableStateOf(0)

        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                EqualizerScreen(
                    settings = UserSettings(
                        equalizerEnabled = true,
                        equalizerMode = EqualizerMode.DYNAMIC,
                        equalizerToneX = toneX,
                        equalizerToneY = toneY,
                    ),
                    hazeState = HazeState(),
                    frostedGlassEnabled = true,
                    bottomPadding = 0.dp,
                    onBack = {},
                    onSetEnabled = {},
                    onSetMode = {},
                    onSetTone = { x, y -> toneX = x; toneY = y },
                    onSetFocused = {},
                    onSetBands = {},
                    onResetFlat = {},
                    onSetBalance = {},
                    onOpenPresets = {},
                    onOpenSystemEqualizer = {},
                )
            }
        }

        val pad = composeRule.onNodeWithTag("eq_tone_pad")
        pad.assertIsDisplayed()
        pad.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))
        pad.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))

        // Invoke TalkBack "Brighter" custom action
        val actions = pad.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val brighter = actions.first { it.label == "Brighter" }
        composeRule.runOnIdle { assertTrue(brighter.action()) }
        composeRule.waitForIdle()
        assertEquals(1, toneX)
        assertEquals(0, toneY)
    }

    @Test
    fun equalizerManualBandFader_supportsTalkBackSetProgressAction() {
        var bands by mutableStateOf(List(7) { 0f })

        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                EqualizerScreen(
                    settings = UserSettings(
                        equalizerEnabled = true,
                        equalizerMode = EqualizerMode.MANUAL,
                        equalizerBands = bands,
                    ),
                    hazeState = HazeState(),
                    frostedGlassEnabled = true,
                    bottomPadding = 0.dp,
                    onBack = {},
                    onSetEnabled = {},
                    onSetMode = {},
                    onSetTone = { _, _ -> },
                    onSetFocused = {},
                    onSetBands = { bands = it },
                    onResetFlat = {},
                    onSetBalance = {},
                    onOpenPresets = {},
                    onOpenSystemEqualizer = {},
                )
            }
        }

        val fader60 = composeRule.onNodeWithTag("eq_band_60")
        fader60.assertIsDisplayed()
        fader60.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
        fader60.performSemanticsAction(SemanticsActions.SetProgress) { it(4.5f) }
        composeRule.waitForIdle()
        assertEquals(4.5f, bands[0], 0.01f)
    }

    @Test
    fun exploreScreen_exposesHeadingAndAccessibleCategorySleeves() {
        val feed = ExploreFeed(
            categories = listOf(
                ExploreCategory(
                    title = "Charts",
                    browseId = "FEmusic_charts",
                    params = null,
                    stripeColorArgb = 0xFF3366CC,
                    thumbnailUrl = null,
                ),
            ),
        )
        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                ExploreScreen(
                    state = UiState.Success(feed),
                    isRefreshing = false,
                    hazeState = HazeState(),
                    frostedGlassEnabled = true,
                    reduceAnimation = false,
                    bottomPadding = 0.dp,
                    onRefresh = {},
                    onCategoryClick = {},
                )
            }
        }

        composeRule.onNodeWithTag("explore_category_FEmusic_charts")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        composeRule.onNodeWithText("Charts").assertIsDisplayed()
    }

    @Test
    fun miniPlayer_transportButtonsMeet48dpMinimumTouchTarget() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val sampleSong = Song(
            videoId = "test-1",
            title = "Midnight City",
            artists = listOf(ArtistRef("M83")),
            durationMs = 243_000L,
        )
        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.LIGHT) {
                MiniPlayer(
                    playerState = PlayerUiState(
                        currentSong = sampleSong,
                        isPlaying = false,
                    ),
                    hazeState = HazeState(),
                    frostedGlassEnabled = true,
                    onExpand = {},
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onSkipPrevious = {},
                )
            }
        }

        composeRule.onNodeWithContentDescription(ctx.getString(R.string.action_play))
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        composeRule.onNodeWithContentDescription(ctx.getString(R.string.action_next))
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }
}
