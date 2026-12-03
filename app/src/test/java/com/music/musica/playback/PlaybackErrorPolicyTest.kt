package com.music.musica.playback

import androidx.annotation.OptIn
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.Cache
import com.music.musica.data.stream.StreamError
import com.music.musica.data.stream.StreamException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

@OptIn(UnstableApi::class)
class PlaybackErrorPolicyTest {

    private fun httpStatusException(
        code: Int,
        message: String,
    ): HttpDataSource.InvalidResponseCodeException {
        val ctor = HttpDataSource.InvalidResponseCodeException::class.java.getConstructor(
            Int::class.javaPrimitiveType,
            String::class.java,
            IOException::class.java,
            Map::class.java,
            DataSpec::class.java,
            ByteArray::class.java,
        )
        return ctor.newInstance(code, message, null, emptyMap<String, List<String>>(), null, ByteArray(0))
    }

    @Test
    fun downloadedTrack_neverEvictsOnNetworkHttpOrAudioTrackErrors() {
        val protectedErrors: List<Throwable> = listOf(
            IOException("DNS failed", UnknownHostException("googlevideo.com")),
            SocketTimeoutException("read timed out"),
            StreamException(StreamError.Expired("HTTP 403")),
            StreamException(StreamError.Network("offline")),
            httpStatusException(403, "Forbidden"),
            PlaybackException(
                "Network down",
                UnknownHostException("offline"),
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            ),
            PlaybackException(
                "HTTP 403 on upcoming track",
                null,
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            ),
            PlaybackException(
                "AudioTrack write failed",
                null,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
            ),
            IOException("Connection reset by peer"),
        )

        for (error in protectedErrors) {
            val decision = PlaybackErrorPolicy.evaluate(
                error = error,
                isDownloaded = true,
                retryCountForTrack = 0,
                maxRetriesPerTrack = 1,
                consecutiveAutoSkips = 0,
                maxConsecutiveAutoSkips = 3,
                hasDifferentNext = true,
            )
            assertEquals(
                "Healthy downloaded track must NOT be evicted for ${error::class.simpleName}: ${error.message}",
                PlaybackErrorDecision.Retry,
                decision,
            )
        }
    }

    @Test
    fun downloadedTrack_evictsOnlyOnLocalCorruptOrMissingMediaFailure() {
        val corruptErrors: List<Throwable> = listOf(
            PlaybackException(
                "Missing file",
                FileNotFoundException("span missing"),
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            ),
            PlaybackException(
                "Malformed container",
                ParserException.createForMalformedContainer("bad atom", null),
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            ),
            PlaybackException(
                "Unsupported container",
                null,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            ),
            PlaybackException(
                "Cache read error",
                Cache.CacheException("corrupt span"),
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            ),
            EOFException("Unexpected EOF in offline file"),
            IOException("Corrupt offline cache span"),
        )

        for (error in corruptErrors) {
            val decision = PlaybackErrorPolicy.evaluate(
                error = error,
                isDownloaded = true,
                retryCountForTrack = 0,
                maxRetriesPerTrack = 1,
                consecutiveAutoSkips = 0,
                maxConsecutiveAutoSkips = 3,
                hasDifferentNext = true,
            )
            assertEquals(
                "Expected EvictDownloadAndRetry for local corrupt failure ${error::class.simpleName}: ${error.message}",
                PlaybackErrorDecision.EvictDownloadAndRetry,
                decision,
            )
        }
    }

    @Test
    fun loadErrorHandlingPolicy_failsFastOnStreamExceptionAndHttp403_410_404Only() {
        assertTrue(
            MusicaPlaybackService.MusicaLoadErrorHandlingPolicy.shouldFailImmediately(
                StreamException(StreamError.Expired("not pre-resolved")),
            ),
        )
        assertTrue(
            MusicaPlaybackService.MusicaLoadErrorHandlingPolicy.shouldFailImmediately(
                IOException("wrapped", StreamException(StreamError.GeoBlocked("geo"))),
            ),
        )
        for (code in listOf(403, 410, 404)) {
            assertTrue(
                "HTTP $code should fail fast without 6s Media3 backoff",
                MusicaPlaybackService.MusicaLoadErrorHandlingPolicy.shouldFailImmediately(
                    httpStatusException(code, "Refused"),
                ),
            )
        }
        assertFalse(
            "Transient HTTP 503 should retain default retry behavior",
            MusicaPlaybackService.MusicaLoadErrorHandlingPolicy.shouldFailImmediately(
                httpStatusException(503, "Unavailable"),
            ),
        )
        assertFalse(
            "Transient socket timeout should retain default retry behavior",
            MusicaPlaybackService.MusicaLoadErrorHandlingPolicy.shouldFailImmediately(
                SocketTimeoutException("timed out"),
            ),
        )
    }
}
