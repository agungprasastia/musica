package com.music.musica.playback

import com.music.musica.core.model.QueueTier
import com.music.musica.core.model.RepeatMode
import com.music.musica.core.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class QueueManagerTest {

    private fun song(id: String) = Song(videoId = id, title = "Song $id")

    @Test
    fun setQueue_playNext_addToQueue_maintainThreeTierOrderAndCurrentIndex() {
        val qm = QueueManager()
        qm.setQueue(listOf(song("1"), song("2"), song("3")), startIndex = 1)
        assertEquals("2", qm.currentSong?.videoId)

        // Play Next inserts immediately after current at head of USER_QUEUE
        qm.playNext(song("99"))
        assertEquals(listOf("1", "2", "99", "3"), qm.queue.map { it.videoId })
        assertEquals(1, qm.currentIndex)

        // Add to Queue inserts at tail of USER_QUEUE, ahead of CONTEXT and AUTOPLAY (BitChord parity)
        qm.addToQueue(song("100"))
        assertEquals(listOf("1", "2", "99", "100", "3"), qm.queue.map { it.videoId })
        assertEquals(
            listOf(QueueTier.CONTEXT, QueueTier.CONTEXT, QueueTier.USER_QUEUE, QueueTier.USER_QUEUE, QueueTier.CONTEXT),
            qm.items.map { it.tier },
        )
    }

    @Test
    fun moveAndRemove_adjustCurrentIndexCorrectly() {
        val qm = QueueManager()
        qm.setQueue(listOf(song("A"), song("B"), song("C"), song("D")), startIndex = 2)
        assertEquals("C", qm.currentSong?.videoId)

        qm.removeAt(0) // remove A before current
        assertEquals(1, qm.currentIndex)
        assertEquals("C", qm.currentSong?.videoId)

        qm.move(fromIndex = 2, toIndex = 0) // move D before current
        assertEquals(listOf("D", "B", "C"), qm.queue.map { it.videoId })
        assertEquals(2, qm.currentIndex)
        assertEquals("C", qm.currentSong?.videoId)
    }

    @Test
    fun midQueueShuffle_preservesHistoryAndCurrentTrackAndRestoresCanonicalOrderWhenDisabled() {
        val qm = QueueManager(Random(42))
        val original = (1..10).map { song("$it") }
        qm.setQueue(original, startIndex = 4) // song 5, history = 1..4, upcoming = 6..10
        assertEquals("5", qm.currentSong?.videoId)

        qm.toggleShuffle()
        assertTrue(qm.shuffleEnabled)
        // History (0..3) and current track (index 4 = song 5) remain untouched!
        assertEquals(4, qm.currentIndex)
        assertEquals(listOf("1", "2", "3", "4", "5"), qm.queue.take(5).map { it.videoId })
        assertEquals(10, qm.queue.size)
        val shuffledUpcoming = qm.queue.drop(5).map { it.videoId }
        assertEquals(setOf("6", "7", "8", "9", "10"), shuffledUpcoming.toSet())
        assertNotEquals(listOf("6", "7", "8", "9", "10"), shuffledUpcoming)

        qm.toggleShuffle()
        assertFalse(qm.shuffleEnabled)
        assertEquals(original.map { it.videoId }, qm.queue.map { it.videoId })
        assertEquals(4, qm.currentIndex)
    }

    @Test
    fun shuffle_pinsUserQueueAndAutoplayAndNeverReturnsIdentityOrderForContext() {
        val qm = QueueManager(Random(1))
        qm.setQueue((1..4).map { song("c$it") }, startIndex = 0)
        qm.playNext(song("u1"))
        qm.addToQueue(song("u2"))
        qm.appendAutoplaySongs(listOf(song("a1"), song("a2")))

        // Before shuffle: [c1(cur), u1, u2, c2, c3, c4, a1, a2]
        assertEquals(
            listOf("c1", "u1", "u2", "c2", "c3", "c4", "a1", "a2"),
            qm.queue.map { it.videoId },
        )

        qm.toggleShuffle()
        assertTrue(qm.shuffleEnabled)
        assertEquals("c1", qm.queue[0].videoId)
        // USER_QUEUE stays pinned in exact order at 1..2
        assertEquals(listOf("u1", "u2"), qm.queue.subList(1, 3).map { it.videoId })
        // CONTEXT is shuffled at 3..5 and guaranteed different from [c2, c3, c4]
        val shuffledCtx = qm.queue.subList(3, 6).map { it.videoId }
        assertEquals(setOf("c2", "c3", "c4"), shuffledCtx.toSet())
        assertNotEquals(listOf("c2", "c3", "c4"), shuffledCtx)
        // AUTOPLAY stays at the tail 6..7
        assertEquals(listOf("a1", "a2"), qm.queue.subList(6, 8).map { it.videoId })

        // Turning shuffle OFF restores canonical CONTEXT while keeping USER_QUEUE pinned and AUTOPLAY at tail
        qm.toggleShuffle()
        assertFalse(qm.shuffleEnabled)
        assertEquals(
            listOf("c1", "u1", "u2", "c2", "c3", "c4", "a1", "a2"),
            qm.queue.map { it.videoId },
        )
    }

    @Test
    fun shuffle_withPreserveImmediateNextKeepsNextTrackInPlace() {
        val qm = QueueManager(Random(9))
        qm.setQueue((1..6).map { song("t$it") }, startIndex = 1) // current = t2, imminent next = t3

        qm.toggleShuffle(preserveImmediateNext = true)
        assertEquals("t2", qm.currentSong?.videoId)
        assertEquals("t3", qm.queue[2].videoId)
        assertEquals(setOf("t4", "t5", "t6"), qm.queue.drop(3).map { it.videoId }.toSet())

        qm.toggleShuffle(preserveImmediateNext = true)
        assertEquals("t2", qm.currentSong?.videoId)
        assertEquals("t3", qm.queue[2].videoId)
        assertEquals(listOf("t4", "t5", "t6"), qm.queue.drop(3).map { it.videoId })
    }

    @Test
    fun headerShuffleFlow_establishesCanonicalContextAndRestoresFullOrderAroundLeadTrack() {
        val qm = QueueManager(Random(42))
        val tracks = (1..6).map { song("t$it") }
        qm.setQueue(tracks, startIndex = 0, shuffled = true)
        assertTrue(qm.shuffleEnabled)
        assertEquals(0, qm.currentIndex)
        val leadId = qm.currentSong!!.videoId
        val expectedCanonicalIdx = tracks.indexOfFirst { it.videoId == leadId }

        // Turning shuffle OFF puts preceding canonical tracks into history and following into upcoming
        qm.toggleShuffle()
        assertFalse(qm.shuffleEnabled)
        assertEquals(expectedCanonicalIdx, qm.currentIndex)
        assertEquals(tracks.map { it.videoId }, qm.queue.map { it.videoId })
        assertEquals(leadId, qm.currentSong?.videoId)
    }

    @Test
    fun repeatAll_stashesAndRestoresAutoplayTracksMatchingBitChord() {
        val qm = QueueManager()
        qm.setQueue(listOf(song("c1"), song("c2")), startIndex = 0)
        qm.appendAutoplaySongs(listOf(song("a1"), song("a2"), song("a3")))
        assertEquals(3, qm.upcomingAutoplayCount)

        // Entering Repeat-All stashes AUTOPLAY out of the live queue
        assertEquals(RepeatMode.ALL, qm.cycleRepeatMode())
        assertTrue(qm.stashAutoplayTracks())
        assertEquals(listOf("c1", "c2"), qm.queue.map { it.videoId })
        assertEquals(0, qm.upcomingAutoplayCount)
        assertTrue(qm.hasStashedAutoplay)

        // Calling stash again does NOT overwrite the held stash with empty
        assertFalse(qm.stashAutoplayTracks())
        assertTrue(qm.hasStashedAutoplay)

        // Leaving Repeat-All restores stashed AUTOPLAY tracks behind the same seed track
        assertEquals(RepeatMode.ONE, qm.cycleRepeatMode())
        assertTrue(qm.restoreAutoplayTracks(autoplayEnabled = true))
        assertEquals(listOf("c1", "c2", "a1", "a2", "a3"), qm.queue.map { it.videoId })
        assertEquals(3, qm.upcomingAutoplayCount)
        assertFalse(qm.hasStashedAutoplay)
    }

    @Test
    fun repeatAllRestore_refusesStashIfAutoplayDisabledOrTrackChangedDuringLoop() {
        // Case 1: AutoPlay disabled while Repeat-All was active
        val qm1 = QueueManager()
        qm1.setQueue(listOf(song("c1"), song("c2")), startIndex = 0)
        qm1.appendAutoplaySongs(listOf(song("a1"), song("a2")))
        qm1.stashAutoplayTracks()
        qm1.clearAutoplayStash()
        assertFalse(qm1.restoreAutoplayTracks(autoplayEnabled = false))
        assertEquals(listOf("c1", "c2"), qm1.queue.map { it.videoId })

        // Case 2: Track changed while Repeat-All looped
        val qm2 = QueueManager()
        qm2.setQueue(listOf(song("c1"), song("c2")), startIndex = 0)
        qm2.appendAutoplaySongs(listOf(song("a1"), song("a2")))
        qm2.stashAutoplayTracks()
        qm2.selectIndex(1) // moved to c2 while looping
        assertFalse(qm2.restoreAutoplayTracks(autoplayEnabled = true))
        assertEquals(listOf("c1", "c2"), qm2.queue.map { it.videoId })
    }

    @Test
    fun dropAutoplayTracks_removesOnlyUpcomingAutoplayPreservingCurrentAndUserQueue() {
        val qm = QueueManager()
        qm.setQueue(listOf(song("c1"), song("c2")), startIndex = 0)
        qm.playNext(song("u1"))
        qm.appendAutoplaySongs(listOf(song("a1"), song("a2")))

        val dropped = qm.dropAutoplayTracks()
        assertEquals(listOf("a1", "a2"), dropped.map { it.song.videoId })
        assertEquals(listOf("c1", "u1", "c2"), qm.queue.map { it.videoId })
    }

    @Test
    fun clearUserQueue_clearsOnlyUserQueueLeavingContextAndAutoplayIntact() {
        val qm = QueueManager()
        qm.setQueue(listOf(song("c1"), song("c2")), startIndex = 0)
        qm.playNext(song("u1"))
        qm.addToQueue(song("u2"))
        qm.appendAutoplaySongs(listOf(song("a1")))

        assertTrue(qm.clearUserQueue())
        assertEquals(listOf("c1", "c2", "a1"), qm.queue.map { it.videoId })
        assertEquals(0, qm.upcomingUserQueueCount)
        assertEquals(1, qm.upcomingAutoplayCount)
    }

    @Test
    fun consumePlayedUserQueue_prunesPlayedUserQueueOncePlaybackEntersContext() {
        val qm = QueueManager()
        qm.setQueue(listOf(song("c1"), song("c2")), startIndex = 0)
        qm.playNext(song("u1")) // [c1, u1, c2]

        // Moving onto u1 does NOT prune yet
        qm.selectIndex(1)
        assertFalse(qm.consumePlayedUserQueue())
        assertEquals(listOf("c1", "u1", "c2"), qm.queue.map { it.videoId })

        // Moving onto c2 (CONTEXT) prunes played u1 so Repeat-All cycles [c1, c2]
        qm.selectIndex(2)
        assertTrue(qm.consumePlayedUserQueue())
        assertEquals(listOf("c1", "c2"), qm.queue.map { it.videoId })
        assertEquals(1, qm.currentIndex)
        assertEquals("c2", qm.currentSong?.videoId)
    }

    @Test
    fun jumpToQueueIndex_preservesCrossedUserQueueAndPromotesTappedAutoplayToContext() {
        val qm = QueueManager()
        qm.setQueue(listOf(song("c1"), song("c2"), song("c3")), startIndex = 0)
        qm.playNext(song("u1"))
        qm.appendAutoplaySongs(listOf(song("a1"), song("a2")))
        // Timeline: [c1(0,cur), u1(1,U), c2(2,C), c3(3,C), a1(4,A), a2(5,A)]

        // Jump over u1 to c2 -> u1 stays pinned right after c2!
        qm.jumpToQueueIndex(2)
        assertEquals("c2", qm.currentSong?.videoId)
        assertEquals(listOf("c1", "c2", "u1", "c3", "a1", "a2"), qm.queue.map { it.videoId })

        // Jump to a1 (AUTOPLAY) -> promotes a1 to CONTEXT, keeps u1 pinned behind it, drops old context c3
        qm.jumpToQueueIndex(4)
        assertEquals("a1", qm.currentSong?.videoId)
        assertEquals(QueueTier.CONTEXT, qm.currentItem?.tier)
        assertEquals(listOf("c1", "c2", "a1", "u1", "a2"), qm.queue.map { it.videoId })
    }

    @Test
    fun repeatModes_computeNextAndPreviousIndicesProperly() {
        val qm = QueueManager()
        qm.setQueue(listOf(song("1"), song("2")), startIndex = 1)

        assertNull(qm.nextIndex())
        assertEquals(0, qm.previousIndex())

        assertEquals(RepeatMode.ALL, qm.cycleRepeatMode())
        assertEquals(0, qm.nextIndex())

        assertEquals(RepeatMode.ONE, qm.cycleRepeatMode())
        assertEquals(1, qm.nextIndex())

        assertEquals(RepeatMode.OFF, qm.cycleRepeatMode())
    }

    @Test
    fun setQueue_atomicShuffledPicksShuffledModeAndExplicitFalseDisablesShuffle() {
        val qm = QueueManager(Random(42))
        val tracks = (1..8).map { song("t$it") }

        qm.setQueue(tracks, startIndex = 0, shuffled = true)
        assertTrue(qm.shuffleEnabled)
        assertEquals(0, qm.currentIndex)
        assertEquals(8, qm.queue.size)

        qm.setQueue(tracks, startIndex = 2, shuffled = false)
        assertFalse(qm.shuffleEnabled)
        assertEquals(2, qm.currentIndex)
        assertEquals("t3", qm.currentSong?.videoId)
    }

    @Test
    fun playNextAllAndAddAllToQueue_preserveExactOrderOnEmptyAndActiveQueues() {
        val emptyNext = QueueManager()
        emptyNext.playNextAll(listOf(song("A"), song("B"), song("C")))
        assertEquals(listOf("A", "B", "C"), emptyNext.queue.map { it.videoId })
        assertEquals(0, emptyNext.currentIndex)

        val active = QueueManager()
        active.setQueue(listOf(song("1"), song("2")), startIndex = 0)
        active.playNextAll(listOf(song("A"), song("B")))
        assertEquals(listOf("1", "A", "B", "2"), active.queue.map { it.videoId })
        assertEquals(0, active.currentIndex)

        // Add All to Queue appends to the tail of USER_QUEUE, ahead of CONTEXT track "2"
        active.addAllToQueue(listOf(song("X"), song("Y")))
        assertEquals(listOf("1", "A", "B", "X", "Y", "2"), active.queue.map { it.videoId })
        assertEquals(0, active.currentIndex)
    }

    @Test
    fun removeAt_duplicateSongWhileShuffledRemovesOnlyOneEntryFromUnshuffledOrder() {
        val qm = QueueManager(Random(7))
        qm.setQueue(listOf(song("A"), song("B"), song("A"), song("C")), startIndex = 0)
        qm.toggleShuffle()
        assertEquals("A", qm.currentSong?.videoId)

        // Remove the second occurrence of "A" (not the currently playing index 0)
        val duplicateIdx = qm.queue.indexOfLast { it.videoId == "A" }
        assertTrue(duplicateIdx > 0)
        qm.removeAt(duplicateIdx)

        // Turning shuffle off must still contain the currently playing "A" once
        qm.toggleShuffle()
        assertEquals(1, qm.queue.count { it.videoId == "A" })
        assertEquals("A", qm.currentSong?.videoId)
    }

    @Test
    fun restore_preservesCanonicalShuffleOrderSoUnshuffleWorksAfterProcessDeath() {
        val original = QueueManager(Random(123))
        val tracks = (1..6).map { song("s$it") }
        original.setQueue(tracks, startIndex = 0)
        original.toggleShuffle()
        assertTrue(original.shuffleEnabled)
        val shuffledIds = original.queue.map { it.videoId }
        assertTrue(shuffledIds != tracks.map { it.videoId })

        val restored = QueueManager(Random(123))
        restored.restore(
            songs = original.queue,
            currentIndex = original.currentIndex,
            shuffleEnabled = original.shuffleEnabled,
            repeatMode = original.repeatMode,
            tiers = original.items.map { it.tier },
            entryIds = original.items.map { it.entryId },
            canonicalIndices = original.exportCanonicalIndices(),
            originalOrderKeys = original.exportOriginalOrderKeys(),
        )
        assertTrue(restored.shuffleEnabled)
        assertEquals(shuffledIds, restored.queue.map { it.videoId })

        // Turning shuffle off on the restored queue must recover the canonical album order
        restored.toggleShuffle()
        assertFalse(restored.shuffleEnabled)
        assertEquals(tracks.map { it.videoId }, restored.queue.map { it.videoId })
    }

    @Test
    fun move_acrossTierBoundariesUpdatesTierToPreserveInvariant() {
        val qm = QueueManager()
        qm.setQueue(listOf(song("c1"), song("c2"), song("c3")), startIndex = 0)
        qm.playNext(song("u1"))
        qm.appendAutoplaySongs(listOf(song("a1"), song("a2")))
        // Timeline: [c1(0,C), u1(1,U), c2(2,C), c3(3,C), a1(4,A), a2(5,A)]

        // Drag autoplay track a1 right after current (into USER_QUEUE zone before u1) -> becomes USER_QUEUE
        qm.move(fromIndex = 4, toIndex = 1)
        assertEquals("a1", qm.items[1].song.videoId)
        assertEquals(QueueTier.USER_QUEUE, qm.items[1].tier)

        // Drag u1 (now at index 2) down to index 5 (after a2) -> becomes AUTOPLAY so tiers stay monotonic
        qm.move(fromIndex = 2, toIndex = 5)
        val upcomingTiers = qm.items.drop(qm.currentIndex + 1).map { it.tier.ordinal }
        assertEquals("Upcoming tiers must remain monotonically non-decreasing", upcomingTiers.sorted(), upcomingTiers)
    }

    @Test
    fun playNextAndAddToQueue_onEmptyQueuePreserveShuffleModeAndExactOrder() {
        val qm1 = QueueManager()
        qm1.setInitialModes(shuffleEnabled = true, repeatMode = RepeatMode.ALL)
        qm1.playNext(song("A"))
        assertTrue("playNext on empty queue must not reset shuffleEnabled", qm1.shuffleEnabled)
        assertEquals(listOf("A"), qm1.queue.map { it.videoId })

        val qm2 = QueueManager()
        qm2.setInitialModes(shuffleEnabled = true, repeatMode = RepeatMode.OFF)
        qm2.addAllToQueue(listOf(song("X"), song("Y"), song("Z")))
        assertTrue("addAllToQueue on empty queue must preserve shuffleEnabled", qm2.shuffleEnabled)
        assertEquals(listOf("X", "Y", "Z"), qm2.queue.map { it.videoId })
        assertEquals(0, qm2.currentIndex)
    }

    @Test
    fun repeatAllWrapAround_consumesTailUserQueueItems() {
        val qm = QueueManager()
        qm.setQueue(listOf(song("c1"), song("c2")), startIndex = 1)
        qm.setRepeatMode(RepeatMode.ALL)
        qm.playNext(song("u1"))
        // Timeline: [c1(0,C), c2(1,C), u1(2,U)]

        val u1Idx = qm.nextIndex()
        assertEquals(2, u1Idx)
        qm.selectIndex(u1Idx!!)
        assertFalse(qm.consumePlayedUserQueue())

        // Advancing from u1 wraps around to c1 (index 0) -> tail u1 must be consumed
        val wrapIdx = qm.nextIndex()
        assertEquals(0, wrapIdx)
        qm.selectIndex(wrapIdx!!)
        assertTrue(qm.consumePlayedUserQueue())
        assertEquals(listOf("c1", "c2"), qm.queue.map { it.videoId })
        assertEquals(0, qm.currentIndex)
    }

    @Test
    fun backwardJumpAndNormalizeUpcomingTierOrder_enforceMonotonicTiers() {
        val qm = QueueManager()
        qm.setQueue(listOf(song("c1"), song("c2")), startIndex = 1)
        qm.appendAutoplaySongs(listOf(song("a1"), song("a2")))
        // Advance to a1 (index 2) and queue u1 after it: [c1(0,C), c2(1,C), a1(2,A), u1(3,U), a2(4,A)]
        qm.selectIndex(2)
        qm.playNext(song("u1"))

        // Backward select to c2 + normalize must move u1 ahead of a1
        qm.selectIndex(1)
        assertTrue(qm.normalizeUpcomingTierOrder())
        assertEquals(listOf("c1", "c2", "u1", "a1", "a2"), qm.queue.map { it.videoId })
        assertFalse(qm.normalizeUpcomingTierOrder())

        // Backward jumpToQueueIndex(0) after re-entering a2 keeps tiers monotonic too
        qm.selectIndex(3) // a1
        qm.playNext(song("u2"))
        // [c1(0), c2(1), u1(2), a1(3), u2(4), a2(5)]
        qm.jumpToQueueIndex(1)
        val upcomingTiers = qm.items.drop(qm.currentIndex + 1).map { it.tier.ordinal }
        assertEquals(upcomingTiers.sorted(), upcomingTiers)
    }

    @Test
    fun restoreFromShuffle_preservesPlayedAutoplayHistoryTracks() {
        val qm = QueueManager(Random(42))
        qm.setQueue(listOf(song("c1"), song("c2"), song("c3")), startIndex = 0)
        qm.appendAutoplaySongs(listOf(song("a1")))
        qm.toggleShuffle()
        // Advance naturally onto autoplay a1 (keeping canonical context intact and tier == AUTOPLAY),
        // then play a USER_QUEUE item so a1 sits in history (`0 until currentIndex`).
        val a1Idx = qm.items.indexOfFirst { it.song.videoId == "a1" }
        assertTrue(a1Idx > 0)
        qm.selectIndex(a1Idx)
        qm.playNext(song("u1"))
        qm.selectIndex(qm.currentIndex + 1)

        // Turning shuffle OFF executes the canonical unshuffle branch and must keep a1 in history
        qm.toggleShuffle()
        assertFalse(qm.shuffleEnabled)
        assertTrue(
            "Played AUTOPLAY track must remain in history after canonical unshuffle",
            qm.items.take(qm.currentIndex).any { it.song.videoId == "a1" && it.tier == QueueTier.AUTOPLAY },
        )
    }

    @Test
    fun selectIndex_marksOnlyOutgoingTrackPlayed_tapMiddleLeavesEarlierUnplayed() {
        val qm = QueueManager()
        // Tapping track 3 of 5: nothing before it has been played yet.
        qm.setQueue((1..5).map { song("$it") }, startIndex = 2)
        assertTrue(qm.items.none { it.playedInSession })

        // Advancing marks the track that was left, not the ones before it.
        qm.selectIndex(3)
        assertEquals(listOf(false, false, true, false, false), qm.items.map { it.playedInSession })

        qm.selectIndex(4)
        assertEquals(listOf(false, false, true, true, false), qm.items.map { it.playedInSession })

        // Going back also marks the outgoing track.
        qm.selectIndex(2)
        assertEquals(listOf(false, false, true, true, true), qm.items.map { it.playedInSession })
    }

    @Test
    fun selectIndex_sameIndexDoesNotMarkPlayed_repeatOne() {
        val qm = QueueManager()
        qm.setQueue(listOf(song("1"), song("2")), startIndex = 0)
        qm.setRepeatMode(RepeatMode.ONE)

        qm.selectIndex(qm.nextIndex()!!) // Repeat-One reselects the same index
        assertFalse(qm.items[0].playedInSession)
        assertEquals(0, qm.currentIndex)
    }

    @Test
    fun jumpToQueueIndex_marksOutgoing_bypassedTracksStayUnplayed() {
        val qm = QueueManager()
        qm.setQueue(listOf(song("c1"), song("c2"), song("c3"), song("c4")), startIndex = 0)

        // Jump straight to c3: c1 was played, bypassed c2 was not.
        qm.jumpToQueueIndex(2)
        assertEquals("c3", qm.currentSong?.videoId)
        assertEquals(listOf(true, false, false, false), qm.items.map { it.playedInSession })

        // Jumping back to c1 marks c3 as played too.
        qm.jumpToQueueIndex(0)
        assertEquals(listOf(true, false, true, false), qm.items.map { it.playedInSession })
    }

    @Test
    fun jumpToUserQueueAndAutoplay_marksOutgoingAndKeepsPromotedFlag() {
        val qm = QueueManager()
        qm.setQueue(listOf(song("c1"), song("c2")), startIndex = 0)
        qm.playNext(song("u1"))
        qm.appendAutoplaySongs(listOf(song("a1")))
        // Timeline: [c1(0,cur), u1(1,U), c2(2,C), a1(3,A)]

        qm.jumpToQueueIndex(1) // onto u1
        assertEquals(listOf(true, false, false, false), qm.items.map { it.playedInSession })

        qm.jumpToQueueIndex(3) // onto a1, promoted to CONTEXT, old context c2 dropped
        assertEquals(listOf("c1", "u1", "a1"), qm.queue.map { it.videoId })
        assertEquals(listOf(true, true, false), qm.items.map { it.playedInSession })
    }

    @Test
    fun setQueue_newContextStartsUnplayed_preservedUserQueueKeepsItsFlag() {
        val qm = QueueManager()
        qm.setQueue(listOf(song("c1"), song("c2")), startIndex = 0)
        qm.playNext(song("u1")) // [c1, u1, c2]
        qm.selectIndex(1) // c1 played, current u1
        qm.playNext(song("u2")) // [c1, u1, u2, c2]
        qm.selectIndex(0) // u1 played, now upcoming again behind c1

        qm.setQueue(listOf(song("n1"), song("n2")), startIndex = 0)
        // Preserved USER_QUEUE (u1, u2) sits right after n1 with flags intact;
        // the fresh context starts clean.
        assertEquals(listOf("n1", "u1", "u2", "n2"), qm.queue.map { it.videoId })
        assertEquals(listOf(false, true, false, false), qm.items.map { it.playedInSession })
    }

    @Test
    fun playedFlag_followsEntryThroughMoveShuffleAndRemove() {
        val qm = QueueManager(Random(42))
        qm.setQueue((1..6).map { song("$it") }, startIndex = 0)
        qm.selectIndex(1) // 1 played
        qm.selectIndex(2) // 2 played, current 3

        qm.move(fromIndex = 0, toIndex = 1) // swap played history entries
        assertEquals(listOf("2", "1", "3"), qm.queue.take(3).map { it.videoId })
        assertEquals(listOf(true, true, false), qm.items.take(3).map { it.playedInSession })

        qm.toggleShuffle()
        assertEquals(
            setOf("1", "2"),
            qm.items.filter { it.playedInSession }.map { it.song.videoId }.toSet(),
        )
        qm.toggleShuffle()
        assertEquals(
            setOf("1", "2"),
            qm.items.filter { it.playedInSession }.map { it.song.videoId }.toSet(),
        )

        val playedIdx = qm.items.indexOfFirst { it.song.videoId == "1" }
        qm.removeAt(playedIdx)
        assertEquals(listOf("2"), qm.items.filter { it.playedInSession }.map { it.song.videoId })
    }

    @Test
    fun restore_preservesPlayedFlags_missingOrMismatchedFlagsRestoreUnplayed() {
        val songs = listOf(song("1"), song("2"), song("3"))

        val restored = QueueManager()
        restored.restore(
            songs = songs,
            currentIndex = 2,
            shuffleEnabled = false,
            repeatMode = RepeatMode.OFF,
            playedFlags = listOf(true, false, false),
        )
        assertEquals(listOf(true, false, false), restored.items.map { it.playedInSession })

        // Snapshot from before played flags existed: no guessing from position.
        val legacy = QueueManager()
        legacy.restore(
            songs = songs,
            currentIndex = 2,
            shuffleEnabled = false,
            repeatMode = RepeatMode.OFF,
        )
        assertTrue(legacy.items.none { it.playedInSession })

        val mismatched = QueueManager()
        mismatched.restore(
            songs = songs,
            currentIndex = 2,
            shuffleEnabled = false,
            repeatMode = RepeatMode.OFF,
            playedFlags = listOf(true),
        )
        assertTrue(mismatched.items.none { it.playedInSession })
    }

    @Test
    fun shuffleAtQueueEnd_pullsUnplayedEarlierContextIntoShuffledUpcoming() {
        // Regression: current track is the last playlist entry (just added),
        // six unplayed tracks sit before it. Shuffle used to change nothing.
        val qm = QueueManager(Random(42))
        val original = (1..7).map { song("$it") }
        qm.setQueue(original, startIndex = 6)
        assertEquals("7", qm.currentSong?.videoId)
        assertTrue(qm.items.none { it.playedInSession })

        qm.toggleShuffle()
        assertTrue(qm.shuffleEnabled)
        assertEquals("7", qm.currentSong?.videoId)
        assertEquals(0, qm.currentIndex)
        val upcoming = qm.queue.drop(1).map { it.videoId }
        assertEquals(setOf("1", "2", "3", "4", "5", "6"), upcoming.toSet())
        assertNotEquals(listOf("1", "2", "3", "4", "5", "6"), upcoming)

        // Shuffle OFF restores the original playlist order, current back at the end.
        qm.toggleShuffle()
        assertFalse(qm.shuffleEnabled)
        assertEquals(original.map { it.videoId }, qm.queue.map { it.videoId })
        assertEquals(6, qm.currentIndex)
        assertEquals("7", qm.currentSong?.videoId)
    }

    @Test
    fun shuffleAtQueueEnd_playedHistoryStaysPutOnlyUnplayedEarlierIsPulled() {
        val qm = QueueManager(Random(42))
        qm.restore(
            songs = (1..6).map { song("$it") },
            currentIndex = 5,
            shuffleEnabled = false,
            repeatMode = RepeatMode.OFF,
            playedFlags = listOf(true, false, true, false, false, false),
        )

        qm.toggleShuffle()
        assertTrue(qm.shuffleEnabled)
        // Played tracks 1 and 3 remain history before the current track.
        assertEquals(listOf("1", "3", "6"), qm.queue.take(3).map { it.videoId })
        assertEquals(2, qm.currentIndex)
        assertEquals(listOf(true, true, false), qm.items.take(3).map { it.playedInSession })
        // Unplayed earlier tracks 2, 4, 5 become the shuffled upcoming.
        assertEquals(setOf("2", "4", "5"), qm.queue.drop(3).map { it.videoId }.toSet())

        qm.toggleShuffle()
        assertFalse(qm.shuffleEnabled)
        assertEquals(listOf("1", "2", "3", "4", "5", "6"), qm.queue.map { it.videoId })
        assertEquals(5, qm.currentIndex)
        assertEquals(
            listOf(true, false, true, false, false, false),
            qm.items.map { it.playedInSession },
        )
    }

    @Test
    fun shuffleAtQueueEnd_userQueuePinnedAndAutoplayTailUntouched() {
        val qm = QueueManager(Random(42))
        qm.setQueue(listOf(song("c1"), song("c2"), song("c3")), startIndex = 2)
        qm.playNext(song("u1"))
        qm.appendAutoplaySongs(listOf(song("a1")))
        // Timeline: [c1, c2, c3(cur), u1(U), a1(A)] — no upcoming CONTEXT to shuffle.
        assertEquals(listOf("c1", "c2", "c3", "u1", "a1"), qm.queue.map { it.videoId })

        qm.toggleShuffle()
        assertTrue(qm.shuffleEnabled)
        assertEquals("c3", qm.currentSong?.videoId)
        assertEquals(0, qm.currentIndex)
        // USER_QUEUE stays pinned right after current, pulled CONTEXT shuffles
        // behind it, AUTOPLAY stays at the tail.
        assertEquals("u1", qm.queue[1].videoId)
        assertEquals(QueueTier.USER_QUEUE, qm.items[1].tier)
        assertEquals(setOf("c1", "c2"), qm.queue.subList(2, 4).map { it.videoId }.toSet())
        assertEquals("a1", qm.queue[4].videoId)
        assertEquals(QueueTier.AUTOPLAY, qm.items[4].tier)

        qm.toggleShuffle()
        assertFalse(qm.shuffleEnabled)
        assertEquals(listOf("c1", "c2", "c3", "u1", "a1"), qm.queue.map { it.videoId })
        assertEquals(2, qm.currentIndex)
    }

    @Test
    fun shuffleAtQueueEnd_preserveImmediateNextKeepsPinnedTrackInPlace() {
        val qm = QueueManager(Random(42))
        qm.setQueue((1..5).map { song("$it") }, startIndex = 3) // current 4, imminent next 5

        qm.toggleShuffle(preserveImmediateNext = true)
        assertTrue(qm.shuffleEnabled)
        assertEquals("4", qm.currentSong?.videoId)
        assertEquals(0, qm.currentIndex)
        // Pinned next stays immediately after current; pulled earlier tracks follow.
        assertEquals("5", qm.queue[1].videoId)
        assertEquals(setOf("1", "2", "3"), qm.queue.drop(2).map { it.videoId }.toSet())

        qm.toggleShuffle(preserveImmediateNext = true)
        assertFalse(qm.shuffleEnabled)
        assertEquals(listOf("1", "2", "3", "4", "5"), qm.queue.map { it.videoId })
        assertEquals(3, qm.currentIndex)
    }

    @Test
    fun shuffleMidQueue_unplayedEarlierTracksAreNotPulledWhenUpcomingCanShuffle() {
        val qm = QueueManager(Random(42))
        val original = (1..6).map { song("$it") }
        qm.setQueue(original, startIndex = 2) // current 3, earlier 1..2 unplayed, upcoming 4..6

        qm.toggleShuffle()
        assertTrue(qm.shuffleEnabled)
        // Established mid-queue semantics unchanged: earlier tracks keep their place.
        assertEquals(2, qm.currentIndex)
        assertEquals(listOf("1", "2", "3"), qm.queue.take(3).map { it.videoId })
        assertEquals(setOf("4", "5", "6"), qm.queue.drop(3).map { it.videoId }.toSet())

        qm.toggleShuffle()
        assertFalse(qm.shuffleEnabled)
        assertEquals(original.map { it.videoId }, qm.queue.map { it.videoId })
        assertEquals(2, qm.currentIndex)
    }
}
