package com.music.musica.playback

/**
 * Pure decision logic extracted from [MusicaPlaybackService] so the tricky
 * crossfade / sleep-timer / play-pause branches can be unit-tested on the JVM
 * without ExoPlayer. The service keeps all side effects; this file only decides.
 */
object PlaybackTransitionPolicy {

    /** Shortest fade worth running; below this a plain gapless transition is cleaner. */
    const val MIN_CROSSFADE_MS: Long = 500L

    /** Tail of the incoming track that must still remain after the swap completes. */
    const val CROSSFADE_NEXT_TRACK_TAIL_MS: Long = 500L

    /**
     * Caps [requestedFadeMs] (wall-clock) so the incoming track cannot reach
     * STATE_ENDED while the fade is still running. Without the cap, a short
     * interlude shorter than the configured fade ends mid-fade, the fade guard
     * cancels the crossfade, and the normal advance reloads the same track —
     * playing it twice.
     *
     * [nextDurationMs] is media time, so it is converted to wall time with
     * [playbackSpeed] (the standby player runs at the same speed). An unknown
     * duration (<= 0) keeps the previous uncapped behavior. Returns null when
     * the capped fade would be shorter than [MIN_CROSSFADE_MS]: the caller
     * must skip the crossfade entirely and let the track play once, gaplessly.
     */
    fun cappedCrossfadeFadeMs(
        requestedFadeMs: Long,
        nextDurationMs: Long,
        playbackSpeed: Float = 1f,
    ): Long? {
        if (requestedFadeMs < MIN_CROSSFADE_MS) return null
        if (nextDurationMs <= 0L) return requestedFadeMs
        val speed = playbackSpeed.coerceAtLeast(0.25f)
        val nextWallMs = (nextDurationMs / speed).toLong()
        val capped = minOf(requestedFadeMs, nextWallMs - CROSSFADE_NEXT_TRACK_TAIL_MS)
        return capped.takeIf { it >= MIN_CROSSFADE_MS }
    }

    /**
     * Sleep-after-track only blocks crossfade *starts* (see
     * [CrossfadeStateMachine.canStart]); enabling it while a fade is already
     * arming/fading must cancel that fade, otherwise the swap still happens
     * and playback continues into the next track instead of stopping.
     */
    fun shouldCancelCrossfadeForSleepAfterTrack(
        previousAfterTrack: Boolean,
        newAfterTrack: Boolean,
        crossfadeActive: Boolean,
    ): Boolean = !previousAfterTrack && newAfterTrack && crossfadeActive

    enum class TogglePlayPauseAction {
        PAUSE,
        LOAD_CURRENT,
        RESTART_ENDED,
        PLAY_LOADED,
        NO_OP,
    }

    /**
     * Play/pause toggle decision. The PAUSE branch requires a healthy loaded
     * player: after a StopWithError the player sits in STATE_IDLE (with a
     * player error) while playWhenReady is still true, and pausing there made
     * the first Play tap do nothing visible — it only flipped playWhenReady
     * off, so a second tap was needed to actually reload/retry the track.
     */
    fun decideTogglePlayPause(
        isLoadedTrackCurrent: Boolean,
        playWhenReady: Boolean,
        isIdle: Boolean,
        isEnded: Boolean,
        hasPlayerError: Boolean,
        hasCurrentSong: Boolean,
    ): TogglePlayPauseAction = when {
        isLoadedTrackCurrent && playWhenReady && !isEnded && !isIdle && !hasPlayerError ->
            TogglePlayPauseAction.PAUSE
        hasCurrentSong && (!isLoadedTrackCurrent || isIdle) ->
            TogglePlayPauseAction.LOAD_CURRENT
        isEnded && hasCurrentSong ->
            TogglePlayPauseAction.RESTART_ENDED
        isLoadedTrackCurrent ->
            TogglePlayPauseAction.PLAY_LOADED
        else -> TogglePlayPauseAction.NO_OP
    }
}
