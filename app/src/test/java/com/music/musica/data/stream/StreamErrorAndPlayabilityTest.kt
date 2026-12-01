package com.music.musica.data.stream

import com.music.musica.core.network.HttpClients
import com.music.musica.playback.PlaybackErrorDecision
import com.music.musica.playback.PlaybackErrorPolicy
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException

class StreamErrorAndPlayabilityTest {

    private fun parse(json: String): PlayabilityCheckResult =
        PlayabilityStatusParser.parse(HttpClients.json.parseToJsonElement(json).jsonObject)

    @Test
    fun parse_okStatusReturnsPlayable() {
        val res = parse("""{"playabilityStatus":{"status":"OK"}}""")
        assertEquals(PlayabilityCheckResult.Playable, res)
    }

    @Test
    fun parse_mapsAllUnplayableStatusesToTypedStreamErrors() {
        val ageLogin = parse(
            """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm your age"}}""",
        ) as PlayabilityCheckResult.Unplayable
        assertTrue(ageLogin.error is StreamError.AgeRestricted)
        assertTrue(ageLogin.error.isPermanent)

        val ageCheck = parse(
            """{"playabilityStatus":{"status":"AGE_CHECK_REQUIRED","reason":"This video may be inappropriate"}}""",
        ) as PlayabilityCheckResult.Unplayable
        assertTrue(ageCheck.error is StreamError.AgeRestricted)

        val login = parse(
            """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}""",
        ) as PlayabilityCheckResult.Unplayable
        assertTrue(login.error is StreamError.LoginRequired)
        assertTrue(login.error.isPermanent)

        val geo = parse(
            """
            {
              "playabilityStatus": {
                "status": "UNPLAYABLE",
                "errorScreen": {
                  "playerErrorMessageRenderer": {
                    "subreason": {
                      "runs": [{"text": "The uploader has not made this video available in your country"}]
                    }
                  }
                }
              }
            }
            """.trimIndent(),
        ) as PlayabilityCheckResult.Unplayable
        assertTrue(geo.error is StreamError.GeoBlocked)
        assertTrue(geo.error.isPermanent)

        val privateVid = parse(
            """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"This is a private video"}}""",
        ) as PlayabilityCheckResult.Unplayable
        assertTrue(privateVid.error is StreamError.NotFound)

        val removed = parse(
            """{"playabilityStatus":{"status":"ERROR","reason":"Video unavailable"}}""",
        ) as PlayabilityCheckResult.Unplayable
        assertTrue(removed.error is StreamError.NotFound)

        val premium = parse(
            """{"playabilityStatus":{"status":"UNPLAYABLE","reason":"Available to Music Premium members only"}}""",
        ) as PlayabilityCheckResult.Unplayable
        assertTrue(premium.error is StreamError.LoginRequired)

        val clientAppRefusal = parse(
            """{"playabilityStatus":{"status":"UNPLAYABLE","reason":"The following content is not available on this app."}}""",
        ) as PlayabilityCheckResult.Unplayable
        assertTrue(clientAppRefusal.error is StreamError.Expired)
        assertFalse(clientAppRefusal.error.isPermanent)
    }

    @Test
    fun clientRotation_rotatesPastClientRestrictionRefusalInsteadOfAbortingAsNotFound() = runTest {
        val visited = mutableListOf<String>()
        val outcome = InnerTubeXSource.resolvePlayabilityWithRotation(
            clients = listOf("WEB_REMIX", "ANDROID_MUSIC", "WEB"),
        ) { client ->
            visited += client
            when (client) {
                "WEB_REMIX" -> PlayabilityCheckResult.Unplayable(
                    StreamError.Expired("The following content is not available on this app."),
                )
                "ANDROID_MUSIC" -> PlayabilityCheckResult.Playable
                else -> error("Should stop once a playable client is found")
            }
        }

        assertEquals(listOf("WEB_REMIX", "ANDROID_MUSIC"), visited)
        assertEquals(InnerTubeXSource.PlayabilityRotationOutcome.Playable("ANDROID_MUSIC"), outcome)
    }

    @Test
    fun clientRotation_fallsBackWebRemixToAndroidMusicToWebOnAgeGate() = runTest {
        val visited = mutableListOf<String>()
        val outcome = InnerTubeXSource.resolvePlayabilityWithRotation(
            clients = listOf("WEB_REMIX", "ANDROID_MUSIC", "WEB"),
        ) { client ->
            visited += client
            when (client) {
                "WEB_REMIX" -> PlayabilityCheckResult.Unplayable(StreamError.AgeRestricted("age gate"))
                "ANDROID_MUSIC" -> PlayabilityCheckResult.Playable
                else -> error("Should not reach WEB after ANDROID_MUSIC succeeded")
            }
        }

        assertEquals(listOf("WEB_REMIX", "ANDROID_MUSIC"), visited)
        assertEquals(InnerTubeXSource.PlayabilityRotationOutcome.Playable("ANDROID_MUSIC"), outcome)
    }

    @Test
    fun clientRotation_shortCircuitsImmediatelyOnGeoBlocked() = runTest {
        val visited = mutableListOf<String>()
        val outcome = InnerTubeXSource.resolvePlayabilityWithRotation(
            clients = listOf("WEB_REMIX", "ANDROID_MUSIC", "WEB"),
        ) { client ->
            visited += client
            PlayabilityCheckResult.Unplayable(StreamError.GeoBlocked("blocked"))
        }

        assertEquals(listOf("WEB_REMIX"), visited)
        assertTrue(outcome is InnerTubeXSource.PlayabilityRotationOutcome.Unplayable)
        assertTrue((outcome as InnerTubeXSource.PlayabilityRotationOutcome.Unplayable).error is StreamError.GeoBlocked)
    }

    @Test
    fun streamResolver_shortCircuitsFallbackOnPermanentStreamError() = runTest {
        var fallbackCalls = 0
        val primary = object : StreamSource {
            override val name: String = "Primary"
            override suspend fun resolve(videoId: String, maxKbps: Int): ResolvedStream? {
                throw StreamException(StreamError.GeoBlocked("Not available in your country"))
            }
        }
        val fallback = object : StreamSource {
            override val name: String = "Fallback"
            override suspend fun resolve(videoId: String, maxKbps: Int): ResolvedStream? {
                fallbackCalls++
                return ResolvedStream(videoId = videoId, url = "https://fallback/audio")
            }
        }
        val resolver = StreamResolver(
            primary = primary,
            fallback = fallback,
            prober = object : StreamProber { override suspend fun isPlayable(stream: ResolvedStream) = true },
        )

        val result = resolver.resolve("geo123")
        assertTrue(result.isFailure)
        assertEquals(0, fallbackCalls)
        assertTrue(PlayabilityStatusParser.findStreamError(result.exceptionOrNull()) is StreamError.GeoBlocked)
    }

    @Test
    fun playbackErrorPolicy_neverSpendsRetryOrAutoSkipOnPermanentError() {
        val permanentErrors = listOf(
            StreamException(StreamError.AgeRestricted("age")),
            StreamException(StreamError.LoginRequired("login")),
            StreamException(StreamError.GeoBlocked("geo")),
            StreamException(StreamError.NotFound("deleted")),
        )

        for (err in permanentErrors) {
            val wrapped = IOException("ExoPlayer wrapper", err)
            val decision = PlaybackErrorPolicy.evaluate(
                error = wrapped,
                isDownloaded = false,
                retryCountForTrack = 0,
                maxRetriesPerTrack = 1,
                consecutiveAutoSkips = 0,
                maxConsecutiveAutoSkips = 3,
                hasDifferentNext = true,
            )
            assertTrue("Expected StopWithError for $err", decision is PlaybackErrorDecision.StopWithError)
            val stop = decision as PlaybackErrorDecision.StopWithError
            assertTrue(stop.isPermanent)
            assertEquals(err.streamError, stop.streamError)
        }
    }

    @Test
    fun playbackErrorPolicy_retriesThenAutoSkipsTransientErrors() {
        val networkErr = IOException("wrapper", UnknownHostException("music.youtube.com"))
        val firstDecision = PlaybackErrorPolicy.evaluate(
            error = networkErr,
            isDownloaded = false,
            retryCountForTrack = 0,
            maxRetriesPerTrack = 1,
            consecutiveAutoSkips = 0,
            maxConsecutiveAutoSkips = 3,
            hasDifferentNext = true,
        )
        assertEquals(PlaybackErrorDecision.Retry, firstDecision)

        val secondDecision = PlaybackErrorPolicy.evaluate(
            error = networkErr,
            isDownloaded = false,
            retryCountForTrack = 1,
            maxRetriesPerTrack = 1,
            consecutiveAutoSkips = 0,
            maxConsecutiveAutoSkips = 3,
            hasDifferentNext = true,
        )
        assertTrue(secondDecision is PlaybackErrorDecision.AutoSkip)
        assertTrue((secondDecision as PlaybackErrorDecision.AutoSkip).streamError is StreamError.Network)

        val exhausted = PlaybackErrorPolicy.evaluate(
            error = StreamException(StreamError.Expired("403")),
            isDownloaded = false,
            retryCountForTrack = 1,
            maxRetriesPerTrack = 1,
            consecutiveAutoSkips = 3,
            maxConsecutiveAutoSkips = 3,
            hasDifferentNext = true,
        )
        assertTrue(exhausted is PlaybackErrorDecision.StopWithError)
        assertFalse((exhausted as PlaybackErrorDecision.StopWithError).isPermanent)
    }

    @Test
    fun playbackErrorPolicy_evictsCorruptDownloadAndRetriesBeforeAutoSkipping() {
        val corruptErr = IOException("Corrupt offline cache span")
        val firstDecision = PlaybackErrorPolicy.evaluate(
            error = corruptErr,
            isDownloaded = true,
            retryCountForTrack = 0,
            maxRetriesPerTrack = 1,
            consecutiveAutoSkips = 0,
            maxConsecutiveAutoSkips = 3,
            hasDifferentNext = true,
        )
        assertEquals(PlaybackErrorDecision.EvictDownloadAndRetry, firstDecision)

        val secondDecision = PlaybackErrorPolicy.evaluate(
            error = corruptErr,
            isDownloaded = true,
            retryCountForTrack = 1,
            maxRetriesPerTrack = 1,
            consecutiveAutoSkips = 0,
            maxConsecutiveAutoSkips = 3,
            hasDifferentNext = true,
        )
        assertTrue(secondDecision is PlaybackErrorDecision.AutoSkip)
    }
}
