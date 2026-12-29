package com.music.musica.playback

import androidx.annotation.OptIn
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.exoplayer.audio.AudioSink
import com.music.musica.data.stream.PlayabilityStatusParser
import com.music.musica.data.stream.StreamError
import com.music.musica.data.stream.StreamException
import kotlinx.coroutines.TimeoutCancellationException
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

sealed interface PlaybackErrorDecision {
    /** Re-resolve stream URL and retry playback (consumes 1 retry slot). */
    data object Retry : PlaybackErrorDecision

    /** Evict a corrupt/incomplete offline download and fall back to fresh stream resolution (consumes 1 retry slot). */
    data object EvictDownloadAndRetry : PlaybackErrorDecision

    /** Skip to the next track in the queue (consumes 1 auto-skip slot). */
    data class AutoSkip(val streamError: StreamError?) : PlaybackErrorDecision

    /** Stop on the current track and show a specific reason. */
    data class StopWithError(
        val streamError: StreamError?,
        val isPermanent: Boolean,
    ) : PlaybackErrorDecision
}

@OptIn(UnstableApi::class)
object PlaybackErrorPolicy {

    /**
     * A track must actually play for this long before the auto-skip budget is
     * replenished. Merely reaching READY, starting playback, or transitioning
     * to the next item is not enough: a track that errors a moment later must
     * keep spending the same budget, otherwise an error/brief-success/error
     * pattern can skip through a queue without ever hitting the limit.
     */
    const val AUTO_SKIP_BUDGET_RESET_LISTENED_MS = 5_000L

    fun shouldResetAutoSkipBudget(listenedMs: Long): Boolean =
        listenedMs >= AUTO_SKIP_BUDGET_RESET_LISTENED_MS

    private const val MAX_CAUSE_DEPTH = 8

    private val CORRUPT_MESSAGE_HINTS = listOf(
        "corrupt",
        "cache",
        "truncated",
        "unexpected end",
        "file not found",
        "no such file",
        "malformed",
        "invalid header",
        "unrecognized",
    )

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
        if (streamError is StreamError.LoginRequired) {
            // Signing in is a user action; skipping ahead would just hit the
            // same wall on every following track and hide the real problem.
            return PlaybackErrorDecision.StopWithError(
                streamError = streamError,
                isPermanent = true,
            )
        }
        if (streamError != null && streamError.isPermanent) {
            // Age-restricted, geo-blocked, and deleted tracks will never play,
            // so retrying is pointless — but one such track must not stop the
            // whole queue. Spend auto-skip budget to move past it, and only
            // stop when the budget is exhausted or nothing follows it.
            return if (hasDifferentNext && consecutiveAutoSkips < maxConsecutiveAutoSkips) {
                PlaybackErrorDecision.AutoSkip(streamError = streamError)
            } else {
                PlaybackErrorDecision.StopWithError(
                    streamError = streamError,
                    isPermanent = true,
                )
            }
        }
        if (retryCountForTrack < maxRetriesPerTrack) {
            return if (isDownloaded && isLocalCorruptDownloadError(error, streamError)) {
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

    /**
     * Returns true ONLY when [error] indicates a local corrupt/missing/unplayable media or cache
     * file failure. Network, HTTP 403/410, stream-expiry, timeout, AudioTrack, and decoder-init
     * errors NEVER return true so healthy offline downloads are never evicted on transient faults.
     */
    internal fun isLocalCorruptDownloadError(
        error: Throwable,
        streamError: StreamError? = PlayabilityStatusParser.findStreamError(error),
    ): Boolean {
        if (streamError != null) return false

        var foundLocalCorruptIndicator = false
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth++ < MAX_CAUSE_DEPTH) {
            when (cur) {
                is StreamException,
                is HttpDataSource.HttpDataSourceException,
                is UnknownHostException,
                is ConnectException,
                is NoRouteToHostException,
                is SocketTimeoutException,
                is SocketException,
                is SSLException,
                is InterruptedIOException,
                is TimeoutCancellationException,
                is AudioSink.InitializationException,
                is AudioSink.WriteException,
                -> return false

                is PlaybackException -> when (cur.errorCode) {
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                    PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
                    PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
                    PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
                    PlaybackException.ERROR_CODE_TIMEOUT,
                    PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
                    PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
                    PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED,
                    PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED,
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                    PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                    -> return false

                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
                    -> foundLocalCorruptIndicator = true
                }

                is Cache.CacheException,
                is FileDataSource.FileDataSourceException,
                is ParserException,
                is FileNotFoundException,
                is EOFException,
                -> foundLocalCorruptIndicator = true

                is IOException -> {
                    val lower = cur.message.orEmpty().lowercase()
                    if (CORRUPT_MESSAGE_HINTS.any { it in lower }) {
                        foundLocalCorruptIndicator = true
                    }
                }
            }
            cur = cur.cause?.takeIf { it !== cur }
        }
        return foundLocalCorruptIndicator
    }
}
