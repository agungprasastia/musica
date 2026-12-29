package com.music.musica.data.stream

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.music.musica.core.network.HttpClients
import com.music.musica.playback.PlaybackErrorDecision
import com.music.musica.playback.PlaybackErrorPolicy
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.pluginOrNull
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import java.io.IOException
import java.net.URI
import java.net.UnknownHostException

class StreamErrorAndPlayabilityTest {

    @Test
    @OptIn(UnstableApi::class)
    fun findStreamError_avoidsFalsePositiveSubstringsAndDetectsExplicitHttpCodes() {
        // Timestamps / query params containing "403" or "410" must NOT be misclassified as HTTP 403/410
        val urlTimestampError = IOException(
            "Read error for https://rr1.googlevideo.com/videoplayback?expire=1740312345&id=141099",
        )
        assertNull(PlayabilityStatusParser.findStreamError(urlTimestampError))

        // Real standalone 403 / 410 tokens still classify as Expired
        assertTrue(PlayabilityStatusParser.findStreamError(IOException("Response code: 403")) is StreamError.Expired)
        assertTrue(PlayabilityStatusParser.findStreamError(IOException("HTTP 410 Gone")) is StreamError.Expired)

        // Explicit Media3 InvalidResponseCodeException classification
        val ctor = HttpDataSource.InvalidResponseCodeException::class.java.getConstructor(
            Int::class.javaPrimitiveType,
            String::class.java,
            IOException::class.java,
            Map::class.java,
            DataSpec::class.java,
            ByteArray::class.java,
        )
        fun httpError(code: Int, reason: String) = ctor.newInstance(
            code,
            reason,
            null,
            emptyMap<String, List<String>>(),
            null,
            ByteArray(0),
        )
        assertTrue(PlayabilityStatusParser.findStreamError(httpError(403, "Forbidden")) is StreamError.Expired)
        assertTrue(PlayabilityStatusParser.findStreamError(httpError(410, "Gone")) is StreamError.Expired)
        assertTrue(PlayabilityStatusParser.findStreamError(httpError(503, "Service Unavailable")) is StreamError.Network)
        assertNull(PlayabilityStatusParser.findStreamError(httpError(404, "Not Found")))
    }

    @Test
    fun innerTubeXDefaultConfigUrl_matchesFaradayValidatorInV070() {
        val url = InnerTubeXSource.DEFAULT_CONFIG_URL
        val parsed = URI(url)
        assertEquals("https", parsed.scheme)
        assertTrue(
            "URL must end with /player_configs.json for RemotePlayerConfigStore",
            url.substringBefore('?').endsWith("/player_configs.json"),
        )
        val validHostAndPath = when (parsed.host) {
            "cdn.jsdelivr.net" -> parsed.rawPath.startsWith("/gh/MetrolistGroup/faraday@")
            "raw.githubusercontent.com" -> parsed.rawPath.startsWith("/MetrolistGroup/faraday/")
            "github.com" -> parsed.rawPath.startsWith("/MetrolistGroup/faraday/releases/download/")
            else -> false
        }
        assertTrue("URL must pass innertubex v0.7.0 Faraday allowlist: $url", validHostAndPath)
    }

    @Test
    fun mintedClientTracker_attributesRefusalsStrictlyByUrlAndExpiresMonotonically() {
        var now = 10_000L
        val tracker = MintedClientTracker(
            clockMs = { now },
            excludedTtlMs = 60_000L,
        )
        tracker.recordMinted(
            url = "https://rr1.googlevideo.com/videoplayback?id=itx1",
            videoId = "vid1",
            profileId = "IOS_MUSIC_PROFILE",
        )

        // Fallback URL refusal must NOT poison InnerTubeX's profile
        assertNull(tracker.onRefused(videoId = "vid1", url = "https://rr2.googlevideo.com/videoplayback?id=newpipe"))
        assertTrue(tracker.activeExcludedClients("vid1").isEmpty())

        // Wrong videoId must NOT poison
        assertNull(tracker.onRefused(videoId = "vidOther", url = "https://rr1.googlevideo.com/videoplayback?id=itx1"))
        assertTrue(tracker.activeExcludedClients("vid1").isEmpty())

        // Exact URL + videoId refusal excludes the exact profileId
        assertEquals(
            "IOS_MUSIC_PROFILE",
            tracker.onRefused(videoId = "vid1", url = "https://rr1.googlevideo.com/videoplayback?id=itx1"),
        )
        assertEquals(setOf("IOS_MUSIC_PROFILE"), tracker.activeExcludedClients("vid1"))

        // Expires after monotonic TTL
        now += 60_001L
        assertTrue(tracker.activeExcludedClients("vid1").isEmpty())
    }

    @Test
    fun newPipeFallback_headersIncludeVisionOsAndBrowserOriginReferer() {
        val visionOs = NewPipeFallbackSource.headersForStreamUrl(
            "https://rr1.googlevideo.com/videoplayback?c=VISIONOS&cver=1.02",
        )
        assertTrue(visionOs["User-Agent"]?.isNotBlank() == true)
        assertNull(visionOs["Origin"])
        assertNull(visionOs["Referer"])

        val webRemix = NewPipeFallbackSource.headersForStreamUrl(
            "https://rr1.googlevideo.com/videoplayback?c=WEB_REMIX",
        )
        assertEquals("https://music.youtube.com", webRemix["Origin"])
        assertEquals("https://music.youtube.com/", webRemix["Referer"])

        val web = NewPipeFallbackSource.headersForStreamUrl(
            "https://rr1.googlevideo.com/videoplayback?c=WEB",
        )
        assertEquals("https://www.youtube.com", web["Origin"])
        assertEquals("https://www.youtube.com/", web["Referer"])

        val tv = NewPipeFallbackSource.headersForStreamUrl(
            "https://rr1.googlevideo.com/videoplayback?c=TVHTML5",
        )
        assertEquals("https://www.youtube.com", tv["Origin"])
        assertEquals("https://www.youtube.com/", tv["Referer"])

        val ios = NewPipeFallbackSource.headersForStreamUrl(
            "https://rr1.googlevideo.com/videoplayback?c=IOS",
        )
        assertTrue(ios["User-Agent"]?.contains("com.google.ios.youtube") == true)
        assertNull(ios["Origin"])
    }

    @Test
    fun newPipeFallback_treatsBotCheckAsTransientAndKeepsGeoAgePermanent() {
        val botCheck = NewPipeFallbackSource.mapExtractorException(
            SignInConfirmNotBotException("Sign in to confirm you're not a bot"),
        )
        assertTrue(botCheck != null && !botCheck.streamError.isPermanent)

        val captcha = NewPipeFallbackSource.mapExtractorException(
            ReCaptchaException("captcha", "https://www.youtube.com/watch?v=abc"),
        )
        assertTrue(captcha != null && !captcha.streamError.isPermanent)

        val age = NewPipeFallbackSource.mapExtractorException(AgeRestrictedContentException("age"))
        assertTrue(age != null && age.streamError is StreamError.AgeRestricted && age.streamError.isPermanent)

        val geo = NewPipeFallbackSource.mapExtractorException(GeographicRestrictionException("geo"))
        assertTrue(geo != null && geo.streamError is StreamError.GeoBlocked && geo.streamError.isPermanent)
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
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        val result = resolver.resolve("geo123")
        assertTrue(result.isFailure)
        assertEquals(0, fallbackCalls)
        assertTrue(PlayabilityStatusParser.findStreamError(result.exceptionOrNull()) is StreamError.GeoBlocked)
    }

    @Test
    fun playbackErrorPolicy_autoSkipsPermanentTrackErrorsWithoutRetrying() {
        val permanentErrors = listOf(
            StreamException(StreamError.AgeRestricted("age")),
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
            assertTrue("Expected AutoSkip for $err", decision is PlaybackErrorDecision.AutoSkip)
            assertEquals(err.streamError, (decision as PlaybackErrorDecision.AutoSkip).streamError)
        }
    }

    @Test
    fun playbackErrorPolicy_stopsOnLoginRequired() {
        val decision = PlaybackErrorPolicy.evaluate(
            error = StreamException(StreamError.LoginRequired("login")),
            isDownloaded = false,
            retryCountForTrack = 0,
            maxRetriesPerTrack = 1,
            consecutiveAutoSkips = 0,
            maxConsecutiveAutoSkips = 3,
            hasDifferentNext = true,
        )
        assertTrue(decision is PlaybackErrorDecision.StopWithError)
        val stop = decision as PlaybackErrorDecision.StopWithError
        assertTrue(stop.isPermanent)
        assertTrue(stop.streamError is StreamError.LoginRequired)
    }

    @Test
    fun playbackErrorPolicy_stopsOnPermanentErrorWhenBudgetExhaustedOrNoNext() {
        val exhausted = PlaybackErrorPolicy.evaluate(
            error = StreamException(StreamError.AgeRestricted("age")),
            isDownloaded = false,
            retryCountForTrack = 0,
            maxRetriesPerTrack = 1,
            consecutiveAutoSkips = 3,
            maxConsecutiveAutoSkips = 3,
            hasDifferentNext = true,
        )
        assertTrue(exhausted is PlaybackErrorDecision.StopWithError)
        assertTrue((exhausted as PlaybackErrorDecision.StopWithError).isPermanent)

        val noNext = PlaybackErrorPolicy.evaluate(
            error = StreamException(StreamError.GeoBlocked("geo")),
            isDownloaded = false,
            retryCountForTrack = 0,
            maxRetriesPerTrack = 1,
            consecutiveAutoSkips = 0,
            maxConsecutiveAutoSkips = 3,
            hasDifferentNext = false,
        )
        assertTrue(noNext is PlaybackErrorDecision.StopWithError)
        assertTrue((noNext as PlaybackErrorDecision.StopWithError).isPermanent)
    }

    @Test
    fun playbackErrorPolicy_autoSkipBudgetResetsOnlyAfterHealthyPlayback() {
        assertFalse(PlaybackErrorPolicy.shouldResetAutoSkipBudget(0L))
        assertFalse(
            PlaybackErrorPolicy.shouldResetAutoSkipBudget(
                PlaybackErrorPolicy.AUTO_SKIP_BUDGET_RESET_LISTENED_MS - 1L,
            ),
        )
        assertTrue(
            PlaybackErrorPolicy.shouldResetAutoSkipBudget(
                PlaybackErrorPolicy.AUTO_SKIP_BUDGET_RESET_LISTENED_MS,
            ),
        )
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

    @Test
    fun ktorClient_installsContentNegotiationForInnerTubeXBodySerialization() {
        val client = HttpClients.createKtorClient()
        try {
            val plugin = client.pluginOrNull(ContentNegotiation)
            assertTrue(
                "HttpClients.ktor must install ContentNegotiation so InnerTubeX can serialize PlayerBody",
                plugin != null,
            )
        } finally {
            client.close()
        }
    }
}
