package com.music.musica.ui.screens

import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.music.musica.R
import com.music.musica.core.model.HomeShelf
import com.music.musica.core.model.ShelfItem
import com.music.musica.core.model.ThemeMode
import com.music.musica.data.repository.ReplaySummary
import com.music.musica.ui.theme.MusicaTheme
import dev.chrisbanes.haze.HazeState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryScreenUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun libraryScreen_displaysSavedCollectionsAndSubscribedArtistsAndDeduplicatesRemoteShelves() {
        var clickedItemId: String? = null
        val savedAlbum = ShelfItem.Album(
            browseId = "MPREb_saved_1",
            title = "Hyperdrama",
            subtitle = "Album • 2024",
            thumbnailUrl = null,
        )
        val subscribedArtist = ShelfItem.Artist(
            browseId = "UC_justice",
            title = "Justice",
            subtitle = null,
            thumbnailUrl = null,
        )
        val duplicateRemoteShelf = HomeShelf(
            title = "Remote Duplicate Shelf",
            items = listOf(savedAlbum, subscribedArtist),
        )

        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                LibraryScreen(
                    likedSongs = emptyList(),
                    playlists = emptyList(),
                    savedCollections = listOf(savedAlbum),
                    subscribedArtists = listOf(subscribedArtist),
                    remoteLibraryShelves = listOf(duplicateRemoteShelf),
                    replaySummary = ReplaySummary(
                        totalTracksPlayed = 0,
                        totalListenedMs = 0L,
                        topSongs = emptyList(),
                        topArtists = emptyList(),
                        topAlbums = emptyList(),
                    ),
                    downloadedCount = 0,
                    isSignedIn = true,
                    activeVideoId = null,
                    downloadedIds = emptySet(),
                    isRefreshing = false,
                    hazeState = HazeState(),
                    frostedGlassEnabled = false,
                    reduceAnimation = true,
                    bottomPadding = 96.dp,
                    onRefresh = {},
                    onPlayLiked = {},
                    onOpenPlaylist = {},
                    onRequestCreatePlaylist = {},
                    onOpenDownloads = {},
                    onOpenHistory = {},
                    onOpenReplay = {},
                    onOpenLogin = {},
                    onItemClick = { clickedItemId = it.id },
                    onSongMore = {},
                    onPlayNext = {},
                    onAddToQueue = {},
                )
            }
        }

        val savedHeader = context.getString(R.string.library_saved_collections)
        val artistsHeader = context.getString(R.string.library_subscribed_artists)

        composeRule.onAllNodes(hasScrollAction())[0].performScrollToNode(hasText(savedHeader))
        composeRule.onNodeWithText(savedHeader).assertIsDisplayed()
        composeRule.onAllNodes(hasScrollAction())[0].performScrollToNode(hasText("Hyperdrama"))
        composeRule.onAllNodesWithText("Hyperdrama").assertCountEquals(1)
        composeRule.onNodeWithText("Hyperdrama").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("MPREb_saved_1", clickedItemId)

        composeRule.onAllNodes(hasScrollAction())[0].performScrollToNode(hasText(artistsHeader))
        composeRule.onNodeWithText(artistsHeader).assertIsDisplayed()
        composeRule.onAllNodes(hasScrollAction())[0].performScrollToNode(hasText("Justice"))
        composeRule.onAllNodesWithText("Justice").assertCountEquals(1)
        composeRule.onNodeWithText("Justice").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("UC_justice", clickedItemId)

        // Remote shelf containing only duplicated items must be omitted completely.
        composeRule.onAllNodesWithText("Remote Duplicate Shelf").assertCountEquals(0)
    }
}
