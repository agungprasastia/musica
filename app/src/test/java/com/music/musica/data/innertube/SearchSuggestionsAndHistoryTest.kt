package com.music.musica.data.innertube

import com.music.musica.core.database.SearchHistoryEntity
import com.music.musica.core.database.SearchHistoryKind
import com.music.musica.core.model.AlbumRef
import com.music.musica.core.model.ArtistRef
import com.music.musica.core.model.ShelfItem
import com.music.musica.core.model.Song
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSuggestionsAndHistoryTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parseSearchSuggestionBundle_extractsQueriesAndAudioEntitiesWithoutVideos() {
        val raw = """
        {
          "contents": [
            {
              "searchSuggestionsSectionRenderer": {
                "contents": [
                  {
                    "searchSuggestionRenderer": {
                      "suggestion": { "runs": [{ "text": "radiohead" }] }
                    }
                  },
                  {
                    "searchSuggestionRenderer": {
                      "suggestion": { "runs": [{ "text": "radiohead" }, { "text": " creep" }] }
                    }
                  }
                ]
              }
            },
            {
              "searchSuggestionsSectionRenderer": {
                "contents": [
                  {
                    "musicResponsiveListItemRenderer": {
                      "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [
                        { "url": "https://img/artist.jpg", "width": 120, "height": 120 }
                      ] } } },
                      "flexColumns": [
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Radiohead" }] } } },
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "206M monthly audience" }] } } }
                      ],
                      "navigationEndpoint": {
                        "browseEndpoint": {
                          "browseId": "UC_radiohead",
                          "browseEndpointContextSupportedConfigs": {
                            "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                          }
                        }
                      }
                    }
                  },
                  {
                    "musicResponsiveListItemRenderer": {
                      "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [
                        { "url": "https://img/letdown.jpg", "width": 120, "height": 120 }
                      ] } } },
                      "flexColumns": [
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Let Down" }] } } },
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [
                          { "text": "Song" }, { "text": " • " }, { "text": "Radiohead", "navigationEndpoint": { "browseEndpoint": { "browseId": "UC_radiohead" } } }
                        ] } } }
                      ],
                      "playlistItemData": { "videoId": "vid_let_down" }
                    }
                  },
                  {
                    "musicResponsiveListItemRenderer": {
                      "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [
                        { "url": "https://img/video.jpg", "width": 400, "height": 225 }
                      ] } } },
                      "flexColumns": [
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Creep (Official Video)" }] } } },
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Video • Radiohead • 1B views" }] } } }
                      ],
                      "playlistItemData": { "videoId": "vid_music_video" }
                    }
                  }
                ]
              }
            }
          ]
        }
        """.trimIndent()

        val bundle = InnertubeParsers.parseSearchSuggestionBundle(json.parseToJsonElement(raw).jsonObject)
        assertEquals(listOf("radiohead", "radiohead creep"), bundle.queries)
        assertEquals(2, bundle.entities.size)

        val artist = bundle.entities[0] as ShelfItem.Artist
        assertEquals("UC_radiohead", artist.browseId)
        assertEquals("Radiohead", artist.title)

        val track = bundle.entities[1] as ShelfItem.Track
        assertEquals("vid_let_down", track.song.videoId)
        assertEquals("Let Down", track.song.title)
        assertEquals("Radiohead", track.song.artistText)
    }

    @Test
    fun searchHistoryEntity_roundTripsTrackArtistAlbumAndLegacyQuery() {
        val originalSong = Song(
            videoId = "vid_1",
            title = "Nude",
            artists = listOf(ArtistRef("Radiohead", "UC_rh")),
            album = AlbumRef("In Rainbows", "MPREb_ir"),
            durationMs = 255_000L,
            thumbnailUrl = "https://img/ir.jpg",
            isExplicit = true,
        )
        val trackEntity = SearchHistoryEntity.fromShelfItem(ShelfItem.Track(originalSong), searchedAtMs = 999L)
        assertEquals(SearchHistoryKind.TRACK, trackEntity.kind)
        val restoredSong = trackEntity.toSongOrNull()
        assertEquals("vid_1", restoredSong?.videoId)
        assertEquals("Nude", restoredSong?.title)
        assertEquals("Radiohead", restoredSong?.artistText)
        assertEquals("UC_rh", restoredSong?.primaryArtistId)
        assertEquals("MPREb_ir", restoredSong?.album?.browseId)
        assertEquals(255_000L, restoredSong?.durationMs)
        assertTrue(restoredSong?.isExplicit == true)

        val artistEntity = SearchHistoryEntity.fromShelfItem(
            ShelfItem.Artist(browseId = "UC_rh", title = "Radiohead", subtitle = "Artist", thumbnailUrl = "https://img/a.jpg"),
        )
        assertEquals(SearchHistoryKind.ARTIST, artistEntity.kind)
        assertNull(artistEntity.toSongOrNull())
        assertTrue(artistEntity.toShelfItemOrNull() is ShelfItem.Artist)

        val legacyQuery = SearchHistoryEntity(id = "q:radiohead", title = "radiohead", entityType = SearchHistoryKind.QUERY.name)
        assertEquals(SearchHistoryKind.QUERY, legacyQuery.kind)
        assertNull(legacyQuery.toSongOrNull())
        assertNull(legacyQuery.toShelfItemOrNull())
    }
}
