package com.music.musica.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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
import com.music.musica.core.model.QueueTier
import com.music.musica.core.model.Song
import com.music.musica.core.model.ThemeMode
import com.music.musica.core.model.UiState
import com.music.musica.core.settings.UserSettings
import com.music.musica.playback.EqualizerMode
import com.music.musica.playback.PlayerUiState
import com.music.musica.playback.QueueItem
import com.music.musica.ui.components.MiniPlayer
import com.music.musica.ui.player.LyricsPickBar
import com.music.musica.ui.player.QueuePanel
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

    @Test
    fun queuePanel_clearButtonMeets48dpAndSectionTitleIsHeading() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val current = Song(videoId = "current-1", title = "Current Song", artists = listOf(ArtistRef("Artist")))
        val queued = Song(videoId = "queued-1", title = "Queued Song", artists = listOf(ArtistRef("Artist")))
        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                QueuePanel(
                    queue = listOf(current, queued),
                    currentIndex = 0,
                    autoplayEnabled = false,
                    onSelectIndex = {},
                    onMoveItem = { _, _ -> },
                    onRemoveItem = {},
                    queueItems = listOf(
                        QueueItem(song = current, tier = QueueTier.CONTEXT, entryId = "entry-current"),
                        QueueItem(song = queued, tier = QueueTier.USER_QUEUE, entryId = "entry-queued"),
                    ),
                )
            }
        }

        composeRule.onNodeWithText(ctx.getString(R.string.queue_next_in_queue))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithText(ctx.getString(R.string.action_clear))
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun lyricsPickBar_cancelAndShareMeet48dpMinimumTouchTarget() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                LyricsPickBar(selectedCount = 1, onCancel = {}, onShare = {})
            }
        }

        composeRule.onNodeWithText(ctx.getString(R.string.action_cancel))
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText(ctx.getString(R.string.menu_share))
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    // M3 IconButton/Button reserve 48dp via their internal
    // minimumInteractiveComponentSize(), but only when the call-site modifier does
    // not cap the constraints first: that modifier runs inside the caller's chain,
    // so Modifier.size(38.dp) on an IconButton measures 38dp, not 48dp (this guard
    // originally asserted the opposite and failed CI). heightIn(min = ...) does not
    // cap, so the Button below still reserves 48dp. Do not add size() caps below
    // 48dp to IconButtons expecting the internal minimum to rescue the touch
    // target; if a future Material3 bump or a
    // LocalMinimumInteractiveComponentEnforcement change breaks the reservation
    // itself, uncapped call sites need the explicit outer-48dp treatment instead.
    @Test
    fun material3IconButtonAndButton_reserve48dpWhenNotCappedBySizeModifier() {
        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                Column {
                    IconButton(
                        onClick = {},
                        modifier = Modifier.testTag("guard_icon_button"),
                    ) {
                        Text("x")
                    }
                    Button(
                        onClick = {},
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        modifier = Modifier.heightIn(min = 40.dp).testTag("guard_button"),
                    ) {
                        Text("Play")
                    }
                }
            }
        }

        composeRule.onNodeWithTag("guard_icon_button")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("guard_button")
            .assertHeightIsAtLeast(48.dp)
    }
}
