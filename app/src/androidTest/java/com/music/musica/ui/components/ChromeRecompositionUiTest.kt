package com.music.musica.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.music.musica.core.model.ArtistRef
import com.music.musica.core.model.Song
import com.music.musica.core.model.ThemeMode
import com.music.musica.playback.PlaybackProgress
import com.music.musica.playback.PlayerUiState
import com.music.musica.ui.theme.MusicaTheme
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

/**
 * Verifies that high-frequency [PlaybackProgress] ticks (250ms / 4Hz) only recompose scoped
 * progress consumers and cause zero recompositions of root chrome ([MiniPlayer] and
 * [FloatingGlassNavBar]).
 */
@RunWith(AndroidJUnit4::class)
class ChromeRecompositionUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testSong = Song(
        videoId = "vid_recomp_1",
        title = "Velocity",
        artists = listOf(ArtistRef("Pulse Wave")),
        durationMs = 240_000L,
        thumbnailUrl = null,
    )

    private val sampleTabs = listOf(
        NavTabItem("Home", Icons.Rounded.Home),
        NavTabItem("Explore", Icons.Rounded.GridView),
        NavTabItem("Mixes", Icons.Rounded.Sensors),
        NavTabItem("Library", Icons.Rounded.LibraryMusic),
        NavTabItem("Search", Icons.Rounded.Search),
    )

    @Test
    fun playbackProgressTicks_doNotRecomposeMiniPlayerOrNavBar() {
        val playerStateFlow = MutableStateFlow(PlayerUiState(currentSong = testSong, isPlaying = true))
        val progressFlow = MutableStateFlow(PlaybackProgress(positionMs = 0L, durationMs = 240_000L, bufferedMs = 30_000L))

        val miniPlayerRecompositions = AtomicInteger(0)
        val navBarRecompositions = AtomicInteger(0)
        val progressReaderRecompositions = AtomicInteger(0)

        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                val playerState by playerStateFlow.collectAsState()
                val hazeState = remember { HazeState() }
                val noop = remember { {} }
                val noopTab: (Int) -> Unit = remember { {} }
                val countProgress = remember { { progressReaderRecompositions.incrementAndGet(); Unit } }
                val countMini = remember { { miniPlayerRecompositions.incrementAndGet(); Unit } }
                val countNav = remember { { navBarRecompositions.incrementAndGet(); Unit } }

                Column {
                    ScopedProgressReader(
                        progressFlow = progressFlow,
                        onRecompose = countProgress,
                    )
                    TrackedMiniPlayer(
                        playerState = playerState,
                        hazeState = hazeState,
                        onExpand = noop,
                        onTogglePlayPause = noop,
                        onSkipNext = noop,
                        onSkipPrevious = noop,
                        onRecompose = countMini,
                    )
                    TrackedNavBar(
                        tabs = sampleTabs,
                        selectedIndex = 0,
                        hazeState = hazeState,
                        onSelectTab = noopTab,
                        onRecompose = countNav,
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val initialMiniPlayer = miniPlayerRecompositions.get()
        val initialNavBar = navBarRecompositions.get()
        val initialProgress = progressReaderRecompositions.get()

        for (tick in 1..10) {
            composeRule.runOnUiThread {
                progressFlow.value = PlaybackProgress(
                    positionMs = tick * 250L,
                    durationMs = 240_000L,
                    bufferedMs = 30_000L + tick * 500L,
                )
            }
            composeRule.waitForIdle()
        }

        assertTrue(
            "Expected scoped progress reader to recompose on progress ticks (was ${progressReaderRecompositions.get()} vs $initialProgress)",
            progressReaderRecompositions.get() >= initialProgress + 10,
        )
        assertEquals(
            "MiniPlayer must not recompose on PlaybackProgress ticks",
            initialMiniPlayer,
            miniPlayerRecompositions.get(),
        )
        assertEquals(
            "FloatingGlassNavBar must not recompose on PlaybackProgress ticks",
            initialNavBar,
            navBarRecompositions.get(),
        )
    }

    @Test
    fun lowFrequencyPlayPauseToggle_recomposesMiniPlayerWithoutRecomposingNavBar() {
        val playerStateFlow = MutableStateFlow(PlayerUiState(currentSong = testSong, isPlaying = false))

        val miniPlayerRecompositions = AtomicInteger(0)
        val navBarRecompositions = AtomicInteger(0)

        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                val playerState by playerStateFlow.collectAsState()
                val hazeState = remember { HazeState() }
                val noop = remember { {} }
                val noopTab: (Int) -> Unit = remember { {} }
                val countMini = remember { { miniPlayerRecompositions.incrementAndGet(); Unit } }
                val countNav = remember { { navBarRecompositions.incrementAndGet(); Unit } }

                Column {
                    TrackedMiniPlayer(
                        playerState = playerState,
                        hazeState = hazeState,
                        onExpand = noop,
                        onTogglePlayPause = noop,
                        onSkipNext = noop,
                        onSkipPrevious = noop,
                        onRecompose = countMini,
                    )
                    TrackedNavBar(
                        tabs = sampleTabs,
                        selectedIndex = 0,
                        hazeState = hazeState,
                        onSelectTab = noopTab,
                        onRecompose = countNav,
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val initialMiniPlayer = miniPlayerRecompositions.get()
        val initialNavBar = navBarRecompositions.get()

        composeRule.runOnUiThread {
            playerStateFlow.value = playerStateFlow.value.copy(isPlaying = true)
        }
        composeRule.waitForIdle()

        assertTrue(
            "MiniPlayer should recompose when isPlaying changes",
            miniPlayerRecompositions.get() > initialMiniPlayer,
        )
        assertEquals(
            "FloatingGlassNavBar must not recompose when only playerState changes",
            initialNavBar,
            navBarRecompositions.get(),
        )
    }

    @Test
    fun playbackProgressTicks_doNotRecomposeInlineMiniPlayer() {
        val playerStateFlow = MutableStateFlow(PlayerUiState(currentSong = testSong, isPlaying = true))
        val progressFlow = MutableStateFlow(PlaybackProgress(positionMs = 0L, durationMs = 240_000L, bufferedMs = 30_000L))

        val inlineMiniRecompositions = AtomicInteger(0)
        val progressReaderRecompositions = AtomicInteger(0)

        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                val playerState by playerStateFlow.collectAsState()
                val hazeState = remember { HazeState() }
                val noop = remember { {} }
                val countProgress = remember { { progressReaderRecompositions.incrementAndGet(); Unit } }
                val countInline = remember { { inlineMiniRecompositions.incrementAndGet(); Unit } }

                Column {
                    ScopedProgressReader(
                        progressFlow = progressFlow,
                        onRecompose = countProgress,
                    )
                    TrackedMiniPlayer(
                        playerState = playerState,
                        hazeState = hazeState,
                        onExpand = noop,
                        onTogglePlayPause = noop,
                        onSkipNext = noop,
                        onSkipPrevious = noop,
                        onRecompose = countInline,
                        inlineMode = true,
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val initialInline = inlineMiniRecompositions.get()
        val initialProgress = progressReaderRecompositions.get()

        for (tick in 1..10) {
            composeRule.runOnUiThread {
                progressFlow.value = PlaybackProgress(
                    positionMs = tick * 250L,
                    durationMs = 240_000L,
                    bufferedMs = 30_000L + tick * 500L,
                )
            }
            composeRule.waitForIdle()
        }

        assertTrue(progressReaderRecompositions.get() >= initialProgress + 10)
        assertEquals(
            "Inline MiniPlayer must not recompose on PlaybackProgress ticks",
            initialInline,
            inlineMiniRecompositions.get(),
        )
    }
}

@Composable
private fun ScopedProgressReader(
    progressFlow: StateFlow<PlaybackProgress>,
    onRecompose: () -> Unit,
) {
    val progress by progressFlow.collectAsState()
    SideEffect { onRecompose() }
    Text(text = "${progress.positionMs}")
}

@Composable
private fun TrackedMiniPlayer(
    playerState: PlayerUiState,
    hazeState: HazeState,
    onExpand: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onRecompose: () -> Unit,
    inlineMode: Boolean = false,
) {
    SideEffect { onRecompose() }
    MiniPlayer(
        playerState = playerState,
        hazeState = hazeState,
        frostedGlassEnabled = false,
        onExpand = onExpand,
        onTogglePlayPause = onTogglePlayPause,
        onSkipNext = onSkipNext,
        onSkipPrevious = onSkipPrevious,
        inlineMode = inlineMode,
    )
}

@Composable
private fun TrackedNavBar(
    tabs: List<NavTabItem>,
    selectedIndex: Int,
    hazeState: HazeState,
    onSelectTab: (Int) -> Unit,
    onRecompose: () -> Unit,
) {
    SideEffect { onRecompose() }
    FloatingGlassNavBar(
        tabs = tabs,
        selectedIndex = selectedIndex,
        hazeState = hazeState,
        frostedGlassEnabled = false,
        onSelectTab = onSelectTab,
    )
}
