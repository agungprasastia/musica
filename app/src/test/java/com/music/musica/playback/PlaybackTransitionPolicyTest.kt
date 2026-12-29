package com.music.musica.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTransitionPolicyTest {

    // ---- cappedCrossfadeFadeMs ----

    @Test
    fun cappedFade_longNextTrack_keepsRequestedFade() {
        assertEquals(
            12_000L,
            PlaybackTransitionPolicy.cappedCrossfadeFadeMs(
                requestedFadeMs = 12_000L,
                nextDurationMs = 180_000L,
            ),
        )
    }

    @Test
    fun cappedFade_shortInterlude_capsBelowNextDuration() {
        // 12s fade into an 8s interlude: fade must finish with 500ms of the
        // interlude still left, or it ends mid-fade and gets replayed.
        assertEquals(
            7_500L,
            PlaybackTransitionPolicy.cappedCrossfadeFadeMs(
                requestedFadeMs = 12_000L,
                nextDurationMs = 8_000L,
            ),
        )
    }

    @Test
    fun cappedFade_nextTrackTooShortToFadeInto_returnsNull() {
        // 900ms interlude: capped fade would be 400ms, below the 500ms floor.
        assertNull(
            PlaybackTransitionPolicy.cappedCrossfadeFadeMs(
                requestedFadeMs = 12_000L,
                nextDurationMs = 900L,
            ),
        )
        // Exactly at the floor is still allowed.
        assertEquals(
            500L,
            PlaybackTransitionPolicy.cappedCrossfadeFadeMs(
                requestedFadeMs = 12_000L,
                nextDurationMs = 1_000L,
            ),
        )
    }

    @Test
    fun cappedFade_unknownNextDuration_keepsPreviousBehavior() {
        assertEquals(
            12_000L,
            PlaybackTransitionPolicy.cappedCrossfadeFadeMs(
                requestedFadeMs = 12_000L,
                nextDurationMs = 0L,
            ),
        )
        assertEquals(
            12_000L,
            PlaybackTransitionPolicy.cappedCrossfadeFadeMs(
                requestedFadeMs = 12_000L,
                nextDurationMs = -1L,
            ),
        )
    }

    @Test
    fun cappedFade_accountsForPlaybackSpeed() {
        // At 2x an 8s interlude is consumed in 4s of wall time.
        assertEquals(
            3_500L,
            PlaybackTransitionPolicy.cappedCrossfadeFadeMs(
                requestedFadeMs = 12_000L,
                nextDurationMs = 8_000L,
                playbackSpeed = 2f,
            ),
        )
        // At 0.5x the same interlude lasts 16s wall, so no cap is needed.
        assertEquals(
            12_000L,
            PlaybackTransitionPolicy.cappedCrossfadeFadeMs(
                requestedFadeMs = 12_000L,
                nextDurationMs = 8_000L,
                playbackSpeed = 0.5f,
            ),
        )
    }

    @Test
    fun cappedFade_requestedBelowFloor_returnsNull() {
        assertNull(
            PlaybackTransitionPolicy.cappedCrossfadeFadeMs(
                requestedFadeMs = 400L,
                nextDurationMs = 180_000L,
            ),
        )
    }

    // ---- shouldCancelCrossfadeForSleepAfterTrack ----

    @Test
    fun sleepAfterTrack_enabledMidFade_cancelsCrossfade() {
        assertTrue(
            PlaybackTransitionPolicy.shouldCancelCrossfadeForSleepAfterTrack(
                previousAfterTrack = false,
                newAfterTrack = true,
                crossfadeActive = true,
            ),
        )
    }

    @Test
    fun sleepAfterTrack_otherTransitions_doNotCancel() {
        // Enabling with no fade running: nothing to cancel (and standby's
        // prepared item must not be disturbed).
        assertFalse(
            PlaybackTransitionPolicy.shouldCancelCrossfadeForSleepAfterTrack(
                previousAfterTrack = false,
                newAfterTrack = true,
                crossfadeActive = false,
            ),
        )
        // Already on: repeated UI updates must not cancel a later fade.
        assertFalse(
            PlaybackTransitionPolicy.shouldCancelCrossfadeForSleepAfterTrack(
                previousAfterTrack = true,
                newAfterTrack = true,
                crossfadeActive = true,
            ),
        )
        // Turning it off never cancels.
        assertFalse(
            PlaybackTransitionPolicy.shouldCancelCrossfadeForSleepAfterTrack(
                previousAfterTrack = true,
                newAfterTrack = false,
                crossfadeActive = true,
            ),
        )
        assertFalse(
            PlaybackTransitionPolicy.shouldCancelCrossfadeForSleepAfterTrack(
                previousAfterTrack = false,
                newAfterTrack = false,
                crossfadeActive = true,
            ),
        )
    }

    // ---- decideTogglePlayPause ----

    private fun decide(
        loaded: Boolean = true,
        playWhenReady: Boolean = true,
        idle: Boolean = false,
        ended: Boolean = false,
        error: Boolean = false,
        hasSong: Boolean = true,
    ): PlaybackTransitionPolicy.TogglePlayPauseAction =
        PlaybackTransitionPolicy.decideTogglePlayPause(
            isLoadedTrackCurrent = loaded,
            playWhenReady = playWhenReady,
            isIdle = idle,
            isEnded = ended,
            hasPlayerError = error,
            hasCurrentSong = hasSong,
        )

    @Test
    fun toggle_playingHealthyTrack_pauses() {
        assertEquals(
            PlaybackTransitionPolicy.TogglePlayPauseAction.PAUSE,
            decide(),
        )
    }

    @Test
    fun toggle_afterStopWithError_reloadsInsteadOfPausing() {
        // StopWithError leaves STATE_IDLE + playerError with playWhenReady
        // still true; the first Play tap must retry the load, not pause.
        assertEquals(
            PlaybackTransitionPolicy.TogglePlayPauseAction.LOAD_CURRENT,
            decide(idle = true, error = true),
        )
        // Idle without an error (e.g. stopped) also reloads.
        assertEquals(
            PlaybackTransitionPolicy.TogglePlayPauseAction.LOAD_CURRENT,
            decide(idle = true),
        )
    }

    @Test
    fun toggle_errorWhileReady_doesNotPause() {
        assertEquals(
            PlaybackTransitionPolicy.TogglePlayPauseAction.PLAY_LOADED,
            decide(error = true),
        )
    }

    @Test
    fun toggle_pausedLoadedTrack_plays() {
        assertEquals(
            PlaybackTransitionPolicy.TogglePlayPauseAction.PLAY_LOADED,
            decide(playWhenReady = false),
        )
    }

    @Test
    fun toggle_endedTrack_restarts() {
        assertEquals(
            PlaybackTransitionPolicy.TogglePlayPauseAction.RESTART_ENDED,
            decide(ended = true),
        )
        assertEquals(
            PlaybackTransitionPolicy.TogglePlayPauseAction.RESTART_ENDED,
            decide(ended = true, playWhenReady = false),
        )
    }

    @Test
    fun toggle_notLoaded_reloadsCurrent() {
        assertEquals(
            PlaybackTransitionPolicy.TogglePlayPauseAction.LOAD_CURRENT,
            decide(loaded = false),
        )
        assertEquals(
            PlaybackTransitionPolicy.TogglePlayPauseAction.LOAD_CURRENT,
            decide(loaded = false, playWhenReady = false),
        )
    }

    @Test
    fun toggle_noCurrentSong_noOpUnlessStaleTrackLoaded() {
        assertEquals(
            PlaybackTransitionPolicy.TogglePlayPauseAction.NO_OP,
            decide(loaded = false, hasSong = false),
        )
        assertEquals(
            PlaybackTransitionPolicy.TogglePlayPauseAction.NO_OP,
            decide(loaded = false, ended = true, hasSong = false),
        )
        // A stale loaded track can still be paused (previous behavior).
        assertEquals(
            PlaybackTransitionPolicy.TogglePlayPauseAction.PAUSE,
            decide(hasSong = false),
        )
    }
}
