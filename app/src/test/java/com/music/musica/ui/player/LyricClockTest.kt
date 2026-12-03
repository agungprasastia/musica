package com.music.musica.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricClockTest {

    private val msToNs = 1_000_000L

    @Test
    fun advance_neverStepsBackwardWithoutAnnouncedDiscontinuity() {
        val clock = LyricClock()
        clock.observe(reportedMs = 10_000L, sampledAtNanos = 0L, isPlaying = true, discontinuity = 1L)
        var after500 = 10_000L
        for (step in 1..25) {
            after500 = clock.advance(step * 20L * msToNs)
        }
        assertTrue("Expected clock >= 10450 after 500ms, got $after500", after500 >= 10_450L)

        // Slightly stale backward report with same discontinuity must not pull display backward
        clock.observe(reportedMs = 10_300L, sampledAtNanos = 500L * msToNs, isPlaying = true, discontinuity = 1L)
        val next = clock.advance(516L * msToNs)
        assertTrue("Clock stepped backward: $next < $after500", next >= after500)
    }

    @Test
    fun observe_glidesShortAnnouncedJumpAndSnapsLongJump() {
        val clock = LyricClock()
        clock.observe(reportedMs = 10_000L, sampledAtNanos = 0L, isPlaying = true, discontinuity = 1L)
        // Short 1000ms jump -> smoothstep glides over 260ms
        clock.observe(reportedMs = 11_000L, sampledAtNanos = 100L * msToNs, isPlaying = true, discontinuity = 2L)
        val midGlide = clock.advance(230L * msToNs)
        assertTrue("Expected smooth mid-glide value, got $midGlide", midGlide in 10_200L..11_200L)
        val endGlide = clock.advance(400L * msToNs)
        assertTrue("Expected settled glide >= 11250, got $endGlide", endGlide >= 11_250L)

        // Long 30_000ms jump -> snaps immediately
        val snapped = clock.observe(reportedMs = 45_000L, sampledAtNanos = 500L * msToNs, isPlaying = true, discontinuity = 3L)
        assertEquals(45_000L, snapped)
    }

    @Test
    fun observe_learnsPlaybackRateAt150PercentSpeed() {
        val clock = LyricClock(initialRate = 1.0)
        clock.observe(reportedMs = 0L, sampledAtNanos = 0L, isPlaying = true, discontinuity = 1L)
        for (step in 1..6) {
            val wallMs = step * 400L
            val songMs = (wallMs * 1.5).toLong()
            clock.observe(reportedMs = songMs, sampledAtNanos = wallMs * msToNs, isPlaying = true, discontinuity = 1L)
        }
        assertTrue("Expected learned rate near 1.5, got ${clock.rate}", clock.rate in 1.40..1.60)
    }

    @Test
    fun observe_holdsBaselineAcrossPauseAndResumeWithoutDip() {
        val clock = LyricClock()
        clock.observe(reportedMs = 5_000L, sampledAtNanos = 0L, isPlaying = true, discontinuity = 1L)
        val beforePause = clock.advance(400L * msToNs)
        clock.observe(reportedMs = 5_350L, sampledAtNanos = 400L * msToNs, isPlaying = false, discontinuity = 1L)
        // Slightly behind report on resume must not jump backward
        val onResume = clock.observe(reportedMs = 5_200L, sampledAtNanos = 2_000L * msToNs, isPlaying = true, discontinuity = 1L)
        assertTrue("Clock dipped on resume: $onResume < $beforePause", onResume >= beforePause)
    }

    @Test
    fun observe_snapsShortOffsetAdjustmentImmediatelyWhenPaused() {
        val clock = LyricClock()
        clock.observe(reportedMs = 20_000L, sampledAtNanos = 0L, isPlaying = false, discontinuity = 1L)
        // Small 300ms offset nudge while paused must snap immediately (not freeze in an unfinished glide)
        val nudged = clock.observe(reportedMs = 20_300L, sampledAtNanos = 100L * msToNs, isPlaying = false, discontinuity = 2L)
        assertEquals(20_300L, nudged)
    }

    @Test
    fun observe_reactsImmediatelyToMidSongPlaybackSpeedChange() {
        val clock = LyricClock(initialRate = 1.0)
        clock.observe(
            reportedMs = 10_000L,
            sampledAtNanos = 0L,
            isPlaying = true,
            discontinuity = 1L,
            playbackSpeedHint = 1.0f,
        )
        clock.observe(
            reportedMs = 10_250L,
            sampledAtNanos = 250L * msToNs,
            isPlaying = true,
            discontinuity = 1L,
            playbackSpeedHint = 2.0f,
        )
        assertEquals(2.0, clock.rate, 0.05)
    }

    @Test
    fun observe_updatesDisplayedMsWhenInactiveAndUsesNowNanosAcrossResume() {
        val clock = LyricClock()
        clock.observe(
            reportedMs = 10_000L,
            sampledAtNanos = 0L,
            isPlaying = true,
            discontinuity = 1L,
            active = true,
            nowNanos = 0L,
        )
        // Backgrounded (active = false): displayedMs must track reported position without leaving stale value
        val bg = clock.observe(
            reportedMs = 25_000L,
            sampledAtNanos = 15_000L * msToNs,
            isPlaying = true,
            discontinuity = 1L,
            active = false,
            nowNanos = 15_000L * msToNs,
        )
        assertEquals(25_000L, bg)

        // Pause at t=15_000ms, then resume 3s later (nowNanos=18_000ms) with a stale pre-pause sample (14_900ms):
        // must anchor to nowNanos (not stale sampledAtNanos) so the next frame advances smoothly by ~16ms, not +3100ms.
        clock.observe(
            reportedMs = 25_000L,
            sampledAtNanos = 15_000L * msToNs,
            isPlaying = false,
            discontinuity = 1L,
            active = true,
            nowNanos = 15_000L * msToNs,
        )
        clock.observe(
            reportedMs = 24_900L,
            sampledAtNanos = 14_900L * msToNs,
            isPlaying = true,
            discontinuity = 1L,
            active = true,
            nowNanos = 18_000L * msToNs,
        )
        val firstFrameAfterResume = clock.advance(18_016L * msToNs)
        assertTrue(
            "Expected smooth ~25016ms after resume (no 3s phantom jump), got $firstFrameAfterResume",
            firstFrameAfterResume in 25_000L..25_050L,
        )
    }

    @Test
    fun observe_doesNotJumpForwardAfterRepeatedPausedTicksBeforeResume() {
        val clock = LyricClock()
        // Play up to 10s
        clock.observe(reportedMs = 10_000L, sampledAtNanos = 0L, isPlaying = true, discontinuity = 1L, nowNanos = 0L)
        clock.advance(500L * msToNs)
        // Pause at t=500ms
        clock.observe(
            reportedMs = 10_500L,
            sampledAtNanos = 500L * msToNs,
            isPlaying = false,
            discontinuity = 1L,
            nowNanos = 500L * msToNs,
        )
        // Buffering / polling tick arrives 5s into the pause (wasPlaying is already false!)
        clock.observe(
            reportedMs = 10_500L,
            sampledAtNanos = 5_500L * msToNs,
            isPlaying = false,
            discontinuity = 1L,
            nowNanos = 5_500L * msToNs,
        )
        // Resume 5s later at t=10_500ms while last sample timestamp is still 5_500ms
        clock.observe(
            reportedMs = 10_500L,
            sampledAtNanos = 5_500L * msToNs,
            isPlaying = true,
            discontinuity = 1L,
            nowNanos = 10_500L * msToNs,
        )
        val afterOneFrame = clock.advance(10_516L * msToNs)
        assertTrue(
            "Must not extrapolate pause duration forward on resume: expected ~10516ms, got $afterOneFrame",
            afterOneFrame in 10_500L..10_560L,
        )
    }

    @Test
    fun restart_clearsActiveGlideAndSuspectState() {
        val clock = LyricClock()
        clock.observe(reportedMs = 10_000L, sampledAtNanos = 0L, isPlaying = true, discontinuity = 1L, nowNanos = 0L)
        // Start a short glide via announced discontinuity
        clock.observe(reportedMs = 11_000L, sampledAtNanos = 100L * msToNs, isPlaying = true, discontinuity = 2L, nowNanos = 100L * msToNs)
        clock.restart(nowNanos = 150L * msToNs)
        // After restart, clock must advance cleanly from current state without stalling in an old glide
        val advanced = clock.advance(166L * msToNs)
        assertTrue("Expected positive position after restart, got $advanced", advanced >= 10_000L)
    }

    @Test
    fun negativeOffsetAtTrackStart_doesNotPinLearnedRateToQuarterSpeed() {
        val msToNs = 1_000_000L
        val clock = LyricClock(initialRate = 1.0)
        val offsetMs = -3_000L
        val disc = LyricClock.packDiscontinuity(seekGeneration = 1, offsetMs = offsetMs)

        // Feed 1x playback samples from position 0ms..2500ms while effectiveReported is negative (-3000..-500)
        for (tMs in 0L..2500L step 250L) {
            val out = clock.observe(
                reportedMs = tMs + offsetMs,
                sampledAtNanos = tMs * msToNs,
                isPlaying = true,
                discontinuity = disc,
                playbackSpeedHint = 1.0f,
                nowNanos = tMs * msToNs,
            )
            assertEquals("Public currentMs clamps negative offsets to 0", 0L, out)
        }

        // Now cross into positive lyrics time (t=3500ms -> effective=500ms) and advance 500ms
        clock.observe(
            reportedMs = 3_500L + offsetMs,
            sampledAtNanos = 3_500L * msToNs,
            isPlaying = true,
            discontinuity = disc,
            playbackSpeedHint = 1.0f,
            nowNanos = 3_500L * msToNs,
        )
        val advanced = clock.advance(4_000L * msToNs)
        assertTrue(
            "Expected ~1000ms at 1x rate (not ~625ms pinned at 0.25x), got $advanced",
            advanced in 900L..1100L,
        )
    }
}
