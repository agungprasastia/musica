package com.music.musica.playback

import com.music.musica.core.model.ArtistRef
import com.music.musica.core.model.Song
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoplayAndQueueBuilderTest {

    private fun song(
        id: String,
        title: String = "Track $id",
        artist: String = "Artist $id",
        playlistId: String? = null,
    ) = Song(
        videoId = id,
        title = title,
        artists = listOf(ArtistRef(artist)),
        playlistId = playlistId,
    )

    @Test
    fun isSameRecording_catchesAudioAndMusicVideoDuplicatesWhileKeepingRemixesSeparate() {
        val officialAudio = song("id1", "Kesariya", "Pritam, Arijit Singh")
        val musicVideo = song("id2", "Kesariya (From \"Brahmastra\") | Official Video", "Arijit Singh & Pritam")
        val remix = song("id3", "Kesariya (Dance Mix)", "Pritam, Arijit Singh")

        assertTrue(QueueBuilder.isSameRecording(officialAudio, musicVideo))
        assertFalse(QueueBuilder.isSameRecording(officialAudio, remix))
    }

    @Test
    fun extend_capsPerArtistAndSeedArtistAndRespectsLimit() {
        val seed = song("seed", "Seed Track", "Radiohead")
        val candidates = listOf(
            // 6 songs by seed artist -> capped at SEED_ARTIST_LIMIT (4)
            song("r1", "R1", "Radiohead"),
            song("r2", "R2", "Radiohead"),
            song("r3", "R3", "Radiohead"),
            song("r4", "R4", "Radiohead"),
            song("r5", "R5", "Radiohead"),
            // 4 songs by another artist -> capped at PER_ARTIST_LIMIT (2)
            song("m1", "M1", "Muse"),
            song("m2", "M2", "Muse"),
            song("m3", "M3", "Muse"),
            // Duplicate of seed with different videoId -> skipped
            song("seed_mv", "Seed Track (Official Video)", "Radiohead"),
            song("b1", "B1", "Blur"),
        )

        val picked = QueueBuilder.extend(
            existing = listOf(seed),
            candidates = candidates,
            limit = QueueBuilder.MAX_QUEUED_AUTOPLAY,
        )

        assertEquals(4, picked.count { it.artistText == "Radiohead" })
        assertEquals(2, picked.count { it.artistText == "Muse" })
        assertEquals(1, picked.count { it.artistText == "Blur" })
        assertFalse(picked.any { it.videoId == "seed_mv" })
    }

    @Test
    fun autoplayQueueNeedsRefresh_matchesBitChordFallbackRules() {
        assertTrue(
            QueueBuilder.autoplayQueueNeedsRefresh(
                enabled = true,
                repeatAll = false,
                currentIndex = 2,
                itemCount = 3,
                loadInProgress = false,
            ),
        )
        // Existing upcoming track or active load suppresses duplicate refresh
        assertFalse(QueueBuilder.autoplayQueueNeedsRefresh(true, false, 1, 3, false))
        assertFalse(QueueBuilder.autoplayQueueNeedsRefresh(true, false, 2, 3, true))
        // Disabled autoplay, Repeat-All, or missing current track suppresses refresh
        assertFalse(QueueBuilder.autoplayQueueNeedsRefresh(false, false, 0, 1, false))
        assertFalse(QueueBuilder.autoplayQueueNeedsRefresh(true, true, 0, 1, false))
        assertFalse(QueueBuilder.autoplayQueueNeedsRefresh(true, false, -1, 0, false))
    }

    @Test
    fun autoplayController_queriesRadioByVideoIdAndDeduplicatesAcrossSession() = runTest {
        val queriedIds = mutableListOf<String>()
        val controller = AutoplayController(
            fetchRadio = { videoId ->
                queriedIds += videoId
                listOf(
                    song("a1", "Alpha", "Artist A"),
                    song("a2", "Beta", "Artist B"),
                    song("a3", "Gamma", "Artist C"),
                )
            },
        )

        // Seed carries an album playlistId, yet AutoplayController must still seed radio from videoId
        val albumSeed = song("seed1", "Album Closer", "Artist Seed", playlistId = "OLAK5uy_album")
        controller.recordPlayed(albumSeed)

        val firstBatch = controller.fetchNextSuggestions(
            seed = albumSeed,
            existingQueue = listOf(albumSeed),
            limit = 2,
        )
        assertEquals(listOf("seed1"), queriedIds)
        assertEquals(listOf("a1", "a2"), firstBatch.map { it.videoId })

        // Recording suggested tracks prevents AutoPlay from offering them again later in the session
        controller.recordSuggested(firstBatch)
        val secondBatch = controller.fetchNextSuggestions(
            seed = albumSeed,
            existingQueue = listOf(albumSeed),
            limit = 5,
        )
        assertEquals(listOf("a3"), secondBatch.map { it.videoId })

        // clearSeedIf clears only a matching seed so failed fetches don't latch or clobber a newer track's seed
        controller.markSeedLoading("seed1")
        controller.clearSeedIf("other")
        assertEquals("seed1", controller.currentSeedVideoId())
        controller.clearSeedIf("seed1")
        assertEquals(null, controller.currentSeedVideoId())
    }
}
