package com.music.musica.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.musica.R
import com.music.musica.core.model.ArtistRef
import com.music.musica.core.model.BrowseType
import com.music.musica.core.model.DetailPage
import com.music.musica.core.model.HomeShelf
import com.music.musica.core.model.ShelfItem
import com.music.musica.core.model.Song
import com.music.musica.core.model.ThemeMode
import com.music.musica.core.model.UiState
import com.music.musica.ui.components.PagedTrackCarousel
import com.music.musica.ui.theme.MusicaTheme
import dev.chrisbanes.haze.rememberHazeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class DetailScreenAndCarouselUiTest {

    @get:Rule
    val rule = createComposeRule()

    private fun sampleSongs(count: Int): List<Song> = (1..count).map { i ->
        Song(
            videoId = "vid_$i",
            title = "Song $i",
            artists = listOf(ArtistRef("Ave Mujica", "UC_ave")),
        )
    }

    @Test
    fun pagedTrackCarousel_alignsPartialLastPageToTop() {
        val tracks = sampleSongs(5)

        rule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                PagedTrackCarousel(
                    tracks = tracks,
                    activeVideoId = null,
                    downloadedIds = emptySet(),
                    onTrackClick = { _, _ -> },
                    // PagedTrackCarousel keeps the single-arg onSongMore; only
                    // DetailScreen gained the playlist-context parameter.
                    onSongMore = {},
                    rowsPerPage = 4,
                )
            }
        }

        val firstRowTop = rule.onNodeWithText("Song 1")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
            .top
            .value

        // Swipe from page 0 (4 items) to page 1 (1 item)
        rule.onNodeWithText("Song 1").performTouchInput { swipeLeft() }
        rule.waitForIdle()

        val lastPageRowTop = rule.onNodeWithText("Song 5")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
            .top
            .value

        assertTrue(
            "Expected partial last page first row ($lastPageRowTop dp) to align with page 0 first row ($firstRowTop dp)",
            abs(lastPageRowTop - firstRowTop) <= 2f,
        )
    }

    @Test
    fun detailScreen_artistTopSongsShowsSeeAllAndInvokesCallback() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val showAllDesc = context.getString(R.string.action_show_all)
        val tracks = sampleSongs(5)
        var openedSeeAll: Pair<String, String?>? = null

        val artistDetail = DetailPage(
            browseId = "UC_ave",
            type = BrowseType.ARTIST,
            title = "Ave Mujica",
            tracks = tracks,
            sections = listOf(
                HomeShelf(
                    title = "Songs",
                    items = tracks.map { ShelfItem.Track(it) },
                    browseId = "VLOLAK5uy_top_songs",
                    params = "top_params",
                ),
            ),
        )

        rule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                DetailScreen(
                    state = UiState.Success(artistDetail),
                    activeVideoId = null,
                    downloadedIds = emptySet(),
                    subscribedArtistIds = emptySet(),
                    savedCollectionIds = emptySet(),
                    hazeState = rememberHazeState(),
                    fullBleedCoverArt = true,
                    frostedGlassEnabled = false,
                    reduceAnimation = true,
                    bottomPadding = 0.dp,
                    onBack = {},
                    onRetry = {},
                    onPlayTracks = { _, _, _ -> },
                    onItemClick = {},
                    onSongMore = { _, _ -> },
                    onOpenSeeAll = { id, params -> openedSeeAll = id to params },
                    onToggleSubscribeArtist = { _, _, _ -> },
                    onToggleSaveCollection = { _, _, _, _, _ -> },
                    onDownloadAll = { _, _, _ -> },
                    onPlayNext = {},
                    onAddToQueue = {},
                )
            }
        }

        rule.onAllNodes(hasScrollAction()).onFirst()
            .performScrollToNode(hasContentDescription(showAllDesc))
        rule.onNodeWithContentDescription(showAllDesc)
            .assertIsDisplayed()
            .performClick()

        assertEquals("VLOLAK5uy_top_songs" to "top_params", openedSeeAll)
    }
}
