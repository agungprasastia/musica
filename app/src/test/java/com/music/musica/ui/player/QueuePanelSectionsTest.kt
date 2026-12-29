package com.music.musica.ui.player

import com.music.musica.core.model.QueueTier
import com.music.musica.core.model.Song
import com.music.musica.playback.QueueItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueuePanelSectionsTest {

    private fun item(
        id: String,
        tier: QueueTier = QueueTier.CONTEXT,
        played: Boolean = false,
        entryId: String = "entry-$id",
    ) = QueueItem(
        song = Song(videoId = id, title = "Song $id"),
        tier = tier,
        entryId = entryId,
        playedInSession = played,
    )

    private fun ids(rows: List<QueueRowModel>) = rows.map { it.item.song.videoId }

    @Test
    fun tapMiddleOfPlaylist_unplayedTracksBeforeCurrentAreEarlierNotHistory() {
        // Tapping track 3 of 5: tracks 1-2 were never played this session.
        val items = (1..5).map { item("$it") }
        val sections = splitQueueSections(items, currentIndex = 2)

        assertEquals(listOf("1", "2"), ids(sections.earlier))
        assertTrue(sections.history.isEmpty())
        assertEquals(listOf("4", "5"), ids(sections.context))
        assertTrue(sections.userQueue.isEmpty())
        assertTrue(sections.autoplay.isEmpty())
    }

    @Test
    fun playedTracksBeforeCurrentAreHistory() {
        val items = listOf(
            item("1", played = true),
            item("2", played = true),
            item("3"),
            item("4"),
        )
        val sections = splitQueueSections(items, currentIndex = 2)

        assertTrue(sections.earlier.isEmpty())
        assertEquals(listOf("1", "2"), ids(sections.history))
        assertEquals(listOf("4"), ids(sections.context))
    }

    @Test
    fun currentIndexZero_hasNoPastSections() {
        val items = listOf(
            item("1"),
            item("u1", tier = QueueTier.USER_QUEUE),
            item("2"),
            item("a1", tier = QueueTier.AUTOPLAY),
        )
        val sections = splitQueueSections(items, currentIndex = 0)

        assertTrue(sections.earlier.isEmpty())
        assertTrue(sections.history.isEmpty())
        assertEquals(listOf("u1"), ids(sections.userQueue))
        assertEquals(listOf("2"), ids(sections.context))
        assertEquals(listOf("a1"), ids(sections.autoplay))
    }

    @Test
    fun mixedTiersAndPlayedFlags_splitByFlagBeforeCurrentAndTierAfter() {
        val items = listOf(
            item("c1"), // earlier: before current, never played
            item("u0", tier = QueueTier.USER_QUEUE, played = true), // history
            item("c2", played = true), // history
            item("a0", tier = QueueTier.AUTOPLAY), // earlier
            item("cur"),
            item("u1", tier = QueueTier.USER_QUEUE),
            item("c3"),
            item("a1", tier = QueueTier.AUTOPLAY),
        )
        val sections = splitQueueSections(items, currentIndex = 4)

        assertEquals(listOf("c1", "a0"), ids(sections.earlier))
        assertEquals(listOf("u0", "c2"), ids(sections.history))
        assertEquals(listOf("u1"), ids(sections.userQueue))
        assertEquals(listOf("c3"), ids(sections.context))
        assertEquals(listOf("a1"), ids(sections.autoplay))
        // Timeline indices stay attached to their rows for select/remove.
        assertEquals(listOf(0, 3), sections.earlier.map { it.timelineIndex })
        assertEquals(listOf(1, 2), sections.history.map { it.timelineIndex })
    }

    @Test
    fun duplicateEntries_getUniqueKeysAcrossSections() {
        val items = listOf(
            item("dup", played = false, entryId = ""),
            item("dup", played = true, entryId = ""),
            item("cur"),
            item("dup", entryId = ""),
        )
        val sections = splitQueueSections(items, currentIndex = 2)

        val keys = (sections.earlier + sections.history + sections.context).map { it.key }
        assertEquals(3, keys.size)
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun emptyQueueOrInvalidCurrentIndex_returnsEmptySections() {
        assertEquals(SectionedQueue(), splitQueueSections(emptyList(), currentIndex = 0))
        val items = listOf(item("1"), item("2"))
        assertEquals(SectionedQueue(), splitQueueSections(items, currentIndex = -1))
        assertEquals(SectionedQueue(), splitQueueSections(items, currentIndex = 2))
    }
}
