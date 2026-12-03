package com.music.musica.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class CrossfadeStateMachineTest {

    private fun CrossfadeStateMachine.beginFadeForTest(targetIndex: Int) {
        beginArming(targetIndex)
        assertTrue(markReadyAndBeginFade(targetIndex))
    }

    @Test
    fun normalFadeCompletesAndSwaps() {
        val sm = CrossfadeStateMachine()
        assertTrue(
            sm.canStart(
                crossfadeSeconds = 6,
                isPlaying = true,
                repeatOne = false,
                sleepAfterTrack = false,
                durationMs = 180_000L,
                positionMs = 175_000L,
                nextIndex = 2,
                currentIndex = 1,
            ),
        )
        sm.beginFadeForTest(targetIndex = 2)
        assertEquals(CrossfadePhase.FADING, sm.status.phase)
        assertEquals(2, sm.status.targetIndex)

        assertFalse(sm.advance(0.5f))
        assertTrue(sm.status.outgoingGain > 0.6f && sm.status.incomingGain > 0.6f)

        assertTrue(sm.advance(1.0f))
        assertEquals(CrossfadePhase.SWAPPED, sm.status.phase)
    }

    @Test
    fun interruptionCancelsFadeAndRestoresActiveGain() {
        val sm = CrossfadeStateMachine()
        sm.beginFadeForTest(targetIndex = 1)
        sm.advance(0.4f)
        sm.cancel()

        assertEquals(CrossfadePhase.IDLE, sm.status.phase)
        assertNull(sm.status.targetIndex)
        assertEquals(1f, sm.status.outgoingGain, 0.001f)
        assertEquals(0f, sm.status.incomingGain, 0.001f)
    }

    @Test
    fun blocksStartDuringRepeatOneSleepAfterTrackOrDisabled() {
        val sm = CrossfadeStateMachine()
        assertFalse(sm.canStart(0, true, false, false, 180_000L, 178_000L, 1))
        assertFalse(sm.canStart(6, true, true, false, 180_000L, 175_000L, 1))
        assertFalse(sm.canStart(6, true, false, true, 180_000L, 175_000L, 1))
        assertFalse(sm.canStart(6, false, false, false, 180_000L, 175_000L, 1))
        assertFalse(sm.canStart(6, true, false, false, 180_000L, 175_000L, null))
        assertFalse(sm.canStart(6, true, false, false, 180_000L, 175_000L, nextIndex = 0, currentIndex = 0))
    }

    @Test
    fun canStart_scalesRemainingMediaTimeByPlaybackSpeed() {
        val sm = CrossfadeStateMachine()
        // 5s of media left at 0.5x speed = 10s wall time -> must NOT trigger a 6s crossfade yet
        assertFalse(
            sm.canStart(
                crossfadeSeconds = 6,
                isPlaying = true,
                repeatOne = false,
                sleepAfterTrack = false,
                durationMs = 180_000L,
                positionMs = 175_000L,
                nextIndex = 1,
                playbackSpeed = 0.5f,
            ),
        )
        // 10s of media left at 2.0x speed = 5s wall time -> SHOULD trigger a 6s crossfade
        assertTrue(
            sm.canStart(
                crossfadeSeconds = 6,
                isPlaying = true,
                repeatOne = false,
                sleepAfterTrack = false,
                durationMs = 180_000L,
                positionMs = 170_000L,
                nextIndex = 1,
                playbackSpeed = 2.0f,
            ),
        )
    }

    @Test
    fun tryClaimSwap_isStrictlySingleOwnerAcrossConcurrentThreads() {
        val sm = CrossfadeStateMachine()
        sm.beginFadeForTest(targetIndex = 3)
        sm.advance(0.85f)

        val threadCount = 8
        val startGate = CountDownLatch(1)
        val doneLatch = CountDownLatch(threadCount)
        val winners = AtomicInteger(0)

        repeat(threadCount) {
            Thread {
                startGate.await()
                if (sm.tryClaimSwap(3)) {
                    winners.incrementAndGet()
                }
                doneLatch.countDown()
            }.start()
        }
        startGate.countDown()
        doneLatch.await()

        assertEquals(1, winners.get())
        assertEquals(CrossfadePhase.SWAPPING, sm.status.phase)
        assertFalse(sm.tryClaimSwap(3))

        sm.resetAfterSwap()
        assertEquals(CrossfadePhase.IDLE, sm.status.phase)
        assertFalse(sm.tryClaimSwap(3))
    }

    @Test
    fun tryClaimSwap_rejectsWrongTargetAndIdlePhase() {
        val sm = CrossfadeStateMachine()
        assertFalse(sm.tryClaimSwap(1))

        sm.beginFadeForTest(targetIndex = 4)
        assertFalse(sm.tryClaimSwap(3))
        assertTrue(sm.tryClaimSwap(4))
        assertFalse(sm.tryClaimSwap(4))
    }

    @Test
    fun armingPhase_forbidsSwapAndAdvanceUntilStandbyIsMarkedReady() {
        val sm = CrossfadeStateMachine()
        sm.beginArming(targetIndex = 2)

        assertEquals(CrossfadePhase.ARMING, sm.status.phase)
        assertTrue(sm.isActive)
        assertFalse(sm.canStart(6, true, false, false, 180_000L, 175_000L, 2))
        assertFalse("Must never swap into an unprepared ARMING standby", sm.tryClaimSwap(2))
        assertFalse("Must never advance fade gains while still ARMING", sm.advance(0.5f))
        assertFalse("Wrong target cannot promote ARMING -> FADING", sm.markReadyAndBeginFade(9))
        assertEquals(CrossfadePhase.ARMING, sm.status.phase)

        assertTrue(sm.markReadyAndBeginFade(2))
        assertEquals(CrossfadePhase.FADING, sm.status.phase)
        assertFalse(sm.advance(0.5f))
        assertTrue(sm.tryClaimSwap(2))
        assertEquals(CrossfadePhase.SWAPPING, sm.status.phase)
    }

    @Test
    fun crossfadeHeadroomTrim_capsMidpointCombinedPeakAndIsUnityAtEndpoints() {
        val start = CrossfadeCurve.equalPowerGains(0f)
        assertEquals(1f, start.headroomTrim, 1e-4f)
        assertEquals(1f, start.effectiveOutgoingGain, 1e-4f)
        assertEquals(0f, start.effectiveIncomingGain, 1e-4f)

        val mid = CrossfadeCurve.equalPowerGains(0.5f)
        assertTrue("Midpoint trim must attenuate overlap (got ${mid.headroomTrim})", mid.headroomTrim in 0.70f..0.72f)
        val combinedMidPeak = mid.effectiveOutgoingGain + mid.effectiveIncomingGain
        assertTrue("Combined effective peak must stay <= 1.001x (got $combinedMidPeak)", combinedMidPeak <= 1.001f)

        val end = CrossfadeCurve.equalPowerGains(1f)
        assertEquals(1f, end.headroomTrim, 1e-4f)
        assertEquals(0f, end.effectiveOutgoingGain, 1e-4f)
        assertEquals(1f, end.effectiveIncomingGain, 1e-4f)

        val sm = CrossfadeStateMachine()
        sm.beginFadeForTest(targetIndex = 1)
        sm.advance(0.5f)
        assertEquals(mid.headroomTrim, sm.status.headroomTrim, 1e-4f)
        assertTrue(sm.status.effectiveOutgoingGain + sm.status.effectiveIncomingGain <= 1.001f)

        sm.advance(1.0f)
        assertEquals(1f, sm.status.headroomTrim, 1e-4f)
    }

    @Test
    fun canStart_honorsLeadTimeWindowBeforeFadeBegins() {
        val sm = CrossfadeStateMachine()
        // 7s remaining on a 6s crossfade: does not start without lead time, starts with 1.5s lead time
        assertFalse(
            sm.canStart(
                crossfadeSeconds = 6,
                isPlaying = true,
                repeatOne = false,
                sleepAfterTrack = false,
                durationMs = 180_000L,
                positionMs = 173_000L,
                nextIndex = 1,
                currentIndex = 0,
                leadTimeMs = 0L,
            ),
        )
        assertTrue(
            sm.canStart(
                crossfadeSeconds = 6,
                isPlaying = true,
                repeatOne = false,
                sleepAfterTrack = false,
                durationMs = 180_000L,
                positionMs = 173_000L,
                nextIndex = 1,
                currentIndex = 0,
                leadTimeMs = 1_500L,
            ),
        )
        // 8s remaining is still outside 6s + 1.5s lead window
        assertFalse(
            sm.canStart(
                crossfadeSeconds = 6,
                isPlaying = true,
                repeatOne = false,
                sleepAfterTrack = false,
                durationMs = 180_000L,
                positionMs = 172_000L,
                nextIndex = 1,
                currentIndex = 0,
                leadTimeMs = 1_500L,
            ),
        )
    }
}
