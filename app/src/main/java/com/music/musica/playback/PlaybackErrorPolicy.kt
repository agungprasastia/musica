package com.music.musica.playback

import com.music.musica.data.stream.PlayabilityStatusParser
import com.music.musica.data.stream.StreamError

sealed interface PlaybackErrorDecision {
    /** Re-resolve stream URL and retry playback (consumes 1 retry slot). */
    data object Retry : PlaybackErrorDecision

    /** Evict a corrupt/incomplete offline download and fall back to fresh stream resolution (consumes 1 retry slot). */
    data object EvictDownloadAndRetry : PlaybackErrorDecision

    /** Skip to the next track in the queue (consumes 1 auto-skip slot). */
    data class AutoSkip(val streamError: StreamError?) : PlaybackErrorDecision

    /** Stop on the current track and show a specific reason without spending retry or auto-skip budget. */
    data class StopWithError(
        val streamError: StreamError?,
        val isPermanent: Boolean,
    ) : PlaybackErrorDecision
}

object PlaybackErrorPolicy {

    fun evaluate(
        error: Throwable,
        isDownloaded: Boolean,
        retryCountForTrack: Int,
        maxRetriesPerTrack: Int,
        consecutiveAutoSkips: Int,
        maxConsecutiveAutoSkips: Int,
        hasDifferentNext: Boolean,
    ): PlaybackErrorDecision {
        val streamError = PlayabilityStatusParser.findStreamError(error)
        if (streamError != null && streamError.isPermanent) {
            return PlaybackErrorDecision.StopWithError(
                streamError = streamError,
                isPermanent = true,
            )
        }
        if (retryCountForTrack < maxRetriesPerTrack) {
            return if (isDownloaded) {
                PlaybackErrorDecision.EvictDownloadAndRetry
            } else {
                PlaybackErrorDecision.Retry
            }
        }
        if (hasDifferentNext && consecutiveAutoSkips < maxConsecutiveAutoSkips) {
            return PlaybackErrorDecision.AutoSkip(streamError = streamError)
        }
        return PlaybackErrorDecision.StopWithError(
            streamError = streamError,
            isPermanent = false,
        )
    }
}
