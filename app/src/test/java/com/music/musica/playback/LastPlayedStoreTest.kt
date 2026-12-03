package com.music.musica.playback

import com.music.musica.core.model.ArtistRef
import com.music.musica.core.model.QueueTier
import com.music.musica.core.model.RepeatMode
import com.music.musica.core.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LastPlayedStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun song(index: Int) = Song(
        videoId = "vid_$index",
        title = "Track $index",
        artists = listOf(ArtistRef("Artist $index", "UC_$index")),
        durationMs = 180_000L + index * 1_000L,
    )

    @Test
    fun saveAndLoadRoundTripPreservesQueueIndexPositionAndModes() {
        val file = File(tempFolder.root, "last_played.json")
        val store = LastPlayedStore(file)

        val expected = LastPlayedSnapshot(
            queue = listOf(song(0), song(1), song(2)),
            queueTiers = listOf(QueueTier.CONTEXT, QueueTier.USER_QUEUE, QueueTier.AUTOPLAY),
            queueEntryIds = listOf("e0", "e1", "e2"),
            currentIndex = 1,
            positionMs = 47_500L,
            shuffleEnabled = true,
            repeatMode = RepeatMode.ALL,
            savedAtMs = 1_700_000_000_000L,
        )
        store.save(expected)

        val loaded = store.load()
        assertNotNull(loaded)
        assertEquals(expected.queue, loaded?.queue)
        assertEquals(expected.queueTiers, loaded?.queueTiers)
        assertEquals(expected.queueEntryIds, loaded?.queueEntryIds)
        assertEquals(1, loaded?.currentIndex)
        assertEquals(47_500L, loaded?.positionMs)
        assertEquals(true, loaded?.shuffleEnabled)
        assertEquals(RepeatMode.ALL, loaded?.repeatMode)
    }

    @Test
    fun largeQueueIsCappedTo100TracksKeepingActiveTrackExact() {
        val file = File(tempFolder.root, "last_played_large.json")
        val store = LastPlayedStore(file)

        val largeQueue = (0 until 250).map(::song)
        val largeTiers = (0 until 250).map { if (it > 200) QueueTier.AUTOPLAY else QueueTier.CONTEXT }
        val largeIds = (0 until 250).map { "entry_$it" }
        store.save(
            LastPlayedSnapshot(
                queue = largeQueue,
                queueTiers = largeTiers,
                queueEntryIds = largeIds,
                currentIndex = 140,
                positionMs = 12_345L,
            ),
        )

        val loaded = store.load()
        assertNotNull(loaded)
        assertEquals(LastPlayedStore.MAX_PERSISTED_TRACKS, loaded!!.queue.size)
        assertEquals(LastPlayedStore.MAX_PERSISTED_TRACKS, loaded.queueTiers.size)
        assertEquals(LastPlayedStore.MAX_PERSISTED_TRACKS, loaded.queueEntryIds.size)
        assertEquals("vid_140", loaded.currentSong?.videoId)
        assertEquals("entry_140", loaded.queueEntryIds[loaded.currentIndex])
        assertEquals(12_345L, loaded.positionMs)
        // Keeps up to 25 previous tracks before currentIndex
        assertEquals("vid_115", loaded.queue.first().videoId)
        assertEquals("entry_115", loaded.queueEntryIds.first())
    }

    @Test
    fun corruptFileReturnsNullWithoutThrowing() {
        val file = File(tempFolder.root, "corrupt.json")
        file.writeText("{not valid json!!!")
        val store = LastPlayedStore(file)

        assertNull(store.load())
    }

    @Test
    fun emptyQueueClearsExistingSnapshot() {
        val file = File(tempFolder.root, "clearable.json")
        val store = LastPlayedStore(file)

        store.save(LastPlayedSnapshot(queue = listOf(song(0)), currentIndex = 0, positionMs = 5_000L))
        assertNotNull(store.load())

        store.save(LastPlayedSnapshot(queue = emptyList(), currentIndex = -1, positionMs = 0L))
        assertNull(store.load())
    }

    @Test
    fun warmRestartGenerationContinuity_persistsNewSavesAndDropsOutOfOrderStaleWrites() {
        val file = File(tempFolder.root, "warm_restart.json")
        val store = LastPlayedStore(file)

        // Simulate Service instance 1 saving 43 generations
        var lastGen = 0L
        repeat(43) { idx ->
            lastGen = store.nextGeneration()
            store.saveIfLatest(
                lastGen,
                LastPlayedSnapshot(queue = listOf(song(idx)), currentIndex = 0, positionMs = idx * 1_000L),
            )
        }
        assertEquals(43L, lastGen)
        assertEquals("vid_42", store.load()?.currentSong?.videoId)

        // Simulate warm-restarted Service instance 2 requesting next generation from the singleton store
        val restartGen = store.nextGeneration()
        assertEquals(44L, restartGen)
        store.saveIfLatest(
            restartGen,
            LastPlayedSnapshot(queue = listOf(song(99)), currentIndex = 0, positionMs = 9_000L),
        )
        assertEquals("vid_99", store.load()?.currentSong?.videoId)

        // Out-of-order delayed write from an older generation is still safely ignored
        store.saveIfLatest(
            12L,
            LastPlayedSnapshot(queue = listOf(song(12)), currentIndex = 0, positionMs = 1_000L),
        )
        assertEquals("vid_99", store.load()?.currentSong?.videoId)

        // External high generation advances the store counter so subsequent nextGeneration() stays monotonic
        store.saveIfLatest(
            100L,
            LastPlayedSnapshot(queue = listOf(song(100)), currentIndex = 0, positionMs = 2_000L),
        )
        val afterJump = store.nextGeneration()
        assertEquals(101L, afterJump)
        store.saveIfLatest(
            afterJump,
            LastPlayedSnapshot(queue = listOf(song(101)), currentIndex = 0, positionMs = 3_000L),
        )
        assertEquals("vid_101", store.load()?.currentSong?.videoId)
    }
}
