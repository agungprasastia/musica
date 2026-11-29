package com.music.musica.ui.screens

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.music.musica.R
import com.music.musica.core.database.SearchHistoryEntity
import com.music.musica.core.database.SearchHistoryKind
import com.music.musica.core.model.ArtistRef
import com.music.musica.core.model.SearchFilter
import com.music.musica.core.model.ShelfItem
import com.music.musica.core.model.Song
import com.music.musica.core.model.ThemeMode
import com.music.musica.ui.theme.MusicaTheme
import dev.chrisbanes.haze.HazeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SearchScreenUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun searchScreen_rendersRecentMediaEntitiesAndLiveTypeaheadCards() {
        var query by mutableStateOf("")
        var clickedRecentId: String? = null
        var deletedRecentId: String? = null
        var cleared = false
        var clickedTypeaheadId: String? = null

        val recents = listOf(
            SearchHistoryEntity(
                id = "vid_let_down",
                title = "Let Down",
                subtitle = "Radiohead",
                thumbnailUrl = null,
                entityType = SearchHistoryKind.TRACK.name,
            ),
            SearchHistoryEntity(
                id = "UC_radiohead",
                title = "Radiohead",
                subtitle = "206M monthly audience",
                thumbnailUrl = null,
                entityType = SearchHistoryKind.ARTIST.name,
            ),
        )
        val typeahead = listOf(
            ShelfItem.Artist(
                browseId = "UC_radiohead",
                title = "Radiohead",
                subtitle = "Artist",
                thumbnailUrl = null,
            ),
            ShelfItem.Track(
                Song(
                    videoId = "vid_creep",
                    title = "Creep",
                    artists = listOf(ArtistRef("Radiohead", "UC_radiohead")),
                ),
            ),
        )

        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                SearchScreen(
                    query = query,
                    filter = SearchFilter.ALL,
                    suggestions = if (query.isNotBlank()) listOf("radiohead", "radiohead creep") else emptyList(),
                    typeaheadItems = if (query.isNotBlank()) typeahead else emptyList(),
                    recentItems = recents,
                    results = null,
                    activeVideoId = "vid_let_down",
                    isPlaying = true,
                    downloadedIds = emptySet(),
                    hazeState = HazeState(),
                    frostedGlassEnabled = false,
                    reduceAnimation = true,
                    bottomPadding = 0.dp,
                    onQueryChange = { query = it },
                    onSubmitQuery = {},
                    onFilterSelect = {},
                    onClearRecent = { cleared = true },
                    onDeleteRecent = { deletedRecentId = it },
                    onRecentClick = { clickedRecentId = it.id },
                    onItemClick = { clickedTypeaheadId = it.id },
                    onSongMore = {},
                    onPlayNext = {},
                    onAddToQueue = {},
                )
            }
        }

        // Empty query shows rich entity recents (Song + Artist) with direct tap, remove, and clear
        composeRule.onNodeWithText("Let Down").assertIsDisplayed().performClick()
        assertEquals("vid_let_down", clickedRecentId)

        composeRule.onNodeWithText("Radiohead").assertIsDisplayed()
        composeRule.onAllNodesWithContentDescription(context.getString(R.string.action_delete))[1].performClick()
        assertEquals("UC_radiohead", deletedRecentId)

        composeRule.onNodeWithText(context.getString(R.string.search_clear_history)).performClick()
        assertTrue(cleared)

        // Typing shows compact text suggestions + live playable typeahead media cards
        composeRule.runOnIdle { query = "radio" }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("radiohead creep").assertIsDisplayed()
        composeRule.onNodeWithText("Creep").assertIsDisplayed().performClick()
        assertEquals("vid_creep", clickedTypeaheadId)
    }

    @Test
    fun searchScreen_submittingTrailingWhitespaceTrimsWithoutReTriggeringQueryChange() {
        var query by mutableStateOf("radio ")
        val submitted = mutableListOf<String>()
        val changed = mutableListOf<String>()

        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                SearchScreen(
                    query = query,
                    filter = SearchFilter.ALL,
                    suggestions = emptyList(),
                    typeaheadItems = emptyList(),
                    recentItems = emptyList(),
                    results = null,
                    activeVideoId = null,
                    isPlaying = false,
                    downloadedIds = emptySet(),
                    hazeState = HazeState(),
                    frostedGlassEnabled = false,
                    reduceAnimation = true,
                    bottomPadding = 0.dp,
                    onQueryChange = {
                        changed += it
                        query = it
                    },
                    onSubmitQuery = {
                        submitted += it
                        query = it
                    },
                    onFilterSelect = {},
                    onClearRecent = {},
                    onDeleteRecent = {},
                    onRecentClick = {},
                    onItemClick = {},
                    onSongMore = {},
                    onPlayNext = {},
                    onAddToQueue = {},
                )
            }
        }

        composeRule.waitForIdle()
        changed.clear()

        // Tap search icon while query has trailing whitespace -> trims to "radio" & submits once without cancelling
        composeRule.onNodeWithContentDescription(context.getString(R.string.tab_search)).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("radio"), submitted)
        assertTrue("Expected no spurious onQueryChange after trimmed submit, got $changed", changed.isEmpty())
    }
}
