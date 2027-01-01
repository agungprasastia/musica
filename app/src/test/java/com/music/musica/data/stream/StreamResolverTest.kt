package com.music.musica.data.stream

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamResolverTest {

    private class FakeSource(
        override val name: String,
        private val handler: suspend (String, Int) -> ResolvedStream?,
    ) : StreamSource {
        var calls = 0
        override suspend fun resolve(videoId: String, maxKbps: Int): ResolvedStream? {
            calls++
            return handler(videoId, maxKbps)
        }
    }

    @Test
    fun resolve_usesCacheWithinTtlAndRespectsForceRefresh() = runTest {
        var now = 1_000L
        val primary = FakeSource("ITX") { id, kbps ->
            ResolvedStream(videoId = id, url = "https://cdn/$id-$kbps", bitrateKbps = kbps.coerceAtMost(256), sourceClient = "ITX", resolvedAtMs = now)
        }
        val prober = object : StreamProber {
            override suspend fun isPlayable(stream: ResolvedStream) = true
        }
        val resolver = StreamResolver(
            primary = primary,
            fallback = null,
            prober = prober,
            qualityKbpsProvider = { 128 },
            clockMs = { now },
            cacheTtlMs = 60_000L,
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        val first = resolver.resolve("vidA").getOrThrow()
        assertEquals(128, first.bitrateKbps)
        assertEquals(1, primary.calls)

        // Within TTL -> cache hit
        now += 10_000L
        val second = resolver.resolve("vidA").getOrThrow()
        assertEquals(first.url, second.url)
        assertEquals(1, primary.calls)

        // Force refresh -> bypasses cache
        val third = resolver.resolve("vidA", forceRefresh = true).getOrThrow()
        assertEquals(2, primary.calls)
        assertEquals(first.url, third.url)
    }

    @Test
    fun resolve_fallsBackWhenPrimaryFailsProbe() = runTest {
        val primary = FakeSource("ITX") { id, _ ->
            ResolvedStream(videoId = id, url = "https://dead/403", sourceClient = "ITX")
        }
        val fallback = FakeSource("NewPipe") { id, _ ->
            ResolvedStream(videoId = id, url = "https://alive/200", sourceClient = "NewPipe")
        }
        val prober = object : StreamProber {
            override suspend fun isPlayable(stream: ResolvedStream) = stream.url.contains("alive")
        }
        val resolver = StreamResolver(
            primary = primary,
            fallback = fallback,
            prober = prober,
            qualityKbpsProvider = { 256 },
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        val result = resolver.resolve("vidB").getOrThrow()
        assertEquals("https://alive/200", result.url)
        assertEquals("NewPipe", result.sourceClient)
        assertEquals(1, primary.calls)
        assertEquals(1, fallback.calls)
    }

    @Test
    fun resolve_usesSeparateCacheBucketWhenNetworkQualityChanges() = runTest {
        var ceiling = 128
        val primary = FakeSource("ITX") { id, kbps ->
            ResolvedStream(videoId = id, url = "https://cdn/$id-$kbps", bitrateKbps = kbps, sourceClient = "ITX")
        }
        val resolver = StreamResolver(
            primary = primary,
            prober = object : StreamProber { override suspend fun isPlayable(stream: ResolvedStream) = true },
            qualityKbpsProvider = { ceiling },
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        val mobile = resolver.resolve("vidQ").getOrThrow()
        assertEquals(128, mobile.bitrateKbps)

        ceiling = 256
        val wifi = resolver.resolve("vidQ").getOrThrow()
        assertEquals(256, wifi.bitrateKbps)
        assertEquals(2, primary.calls)
    }

    @Test
    fun resolve_returnsFailureWhenBothPrimaryAndFallbackFail() = runTest {
        val primary = FakeSource("ITX") { _, _ -> null }
        val fallback = FakeSource("NewPipe") { _, _ -> null }
        val resolver = StreamResolver(
            primary = primary,
            fallback = fallback,
            prober = object : StreamProber { override suspend fun isPlayable(stream: ResolvedStream) = true },
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        assertTrue(resolver.resolve("missing").isFailure)
    }

    @Test
    fun resolve_skipsBlockingProbeOnFirstResolveWhenDisabledAndProbesOnForceRefresh() = runTest {
        var probeCalls = 0
        val primary = FakeSource("ITX") { id, _ ->
            ResolvedStream(videoId = id, url = "https://primary/dead", sourceClient = "ITX")
        }
        val fallback = FakeSource("NewPipe") { id, _ ->
            ResolvedStream(videoId = id, url = "https://fallback/alive", sourceClient = "NewPipe")
        }
        val prober = object : StreamProber {
            override suspend fun isPlayable(stream: ResolvedStream): Boolean {
                probeCalls++
                return stream.url.contains("alive")
            }
        }
        val resolver = StreamResolver(
            primary = primary,
            fallback = fallback,
            prober = prober,
            probeOnFirstResolve = false,
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        // First play skips HTTP probe for fastest startup
        val first = resolver.resolve("vidFast").getOrThrow()
        assertEquals("https://primary/dead", first.url)
        assertEquals(0, probeCalls)

        // Retry with forceRefresh probes primary, rejects dead URL, and falls back to NewPipe
        val retried = resolver.resolve("vidFast", forceRefresh = true).getOrThrow()
        assertEquals("https://fallback/alive", retried.url)
        assertEquals(2, probeCalls)
    }

    @Test
    fun resolve_timesOutAndReturnsTypedNetworkError() = runTest {
        val slowPrimary = FakeSource("SlowITX") { id, _ ->
            delay(5_000L)
            ResolvedStream(videoId = id, url = "https://too-late", sourceClient = "SlowITX")
        }
        val resolver = StreamResolver(
            primary = slowPrimary,
            fallback = null,
            prober = object : StreamProber { override suspend fun isPlayable(stream: ResolvedStream) = true },
            resolveTimeoutMs = 200L,
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        val result = resolver.resolve("vidSlow")
        assertTrue(result.isFailure)
        val streamError = PlayabilityStatusParser.findStreamError(result.exceptionOrNull())
        assertTrue("Expected StreamError.Network, got $streamError", streamError is StreamError.Network)
        assertNull(resolver.peekCached("vidSlow"))
    }

    @Test
    fun resolve_cancellingCallerDoesNotPoisonSingleFlightAndSubsequentCallerJoinsCleanly() = runTest {
        val gate = CompletableDeferred<Unit>()
        var attempts = 0
        val source = FakeSource("SingleFlightITX") { id, _ ->
            attempts++
            if (attempts == 1) gate.await()
            ResolvedStream(videoId = id, url = "https://alive/$attempts", sourceClient = "SingleFlightITX")
        }
        val resolver = StreamResolver(
            primary = source,
            prober = object : StreamProber { override suspend fun isPlayable(stream: ResolvedStream) = true },
            resolveTimeoutMs = 5_000L,
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        // Caller 1 starts resolve and is cancelled (e.g., prefetch cancelled right before play)
        val caller1 = async { resolver.resolve("vidCancel") }
        testScheduler.runCurrent()
        caller1.cancel(CancellationException("prefetch cancelled"))
        val caught = runCatching { caller1.await() }.exceptionOrNull()
        assertTrue(caught is CancellationException)

        // Caller 2 joins the STILL-ALIVE single-flight walk without hitting TOCTOU JobCancellationException
        val caller2 = async { resolver.resolve("vidCancel") }
        testScheduler.runCurrent()
        gate.complete(Unit)

        val stream = caller2.await().getOrThrow()
        assertEquals("https://alive/1", stream.url)
        assertEquals(1, attempts)
        assertNotNull(resolver.peekCached("vidCancel"))
    }

    @Test
    fun clearCache_invalidatesInFlightAndPreventsStalePreClearResultFromRepopulatingCache() = runTest {
        val staleGate = CompletableDeferred<Unit>()
        val freshGate = CompletableDeferred<Unit>()
        var attempt = 0
        val source = FakeSource("ITX") { id, _ ->
            val current = ++attempt
            if (current == 1) {
                staleGate.await()
                ResolvedStream(videoId = id, url = "https://stale/old-session", sourceClient = "ITX")
            } else {
                freshGate.await()
                ResolvedStream(videoId = id, url = "https://fresh/new-session", sourceClient = "ITX")
            }
        }
        val resolver = StreamResolver(
            primary = source,
            prober = object : StreamProber { override suspend fun isPlayable(stream: ResolvedStream) = true },
            resolveTimeoutMs = 5_000L,
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        val preClearCaller = async { resolver.resolve("vidSession") }
        testScheduler.runCurrent()

        // Session/quality change clears cache AND in-flight map while attempt 1 is still running
        resolver.clearCache()

        // New caller starts fresh attempt 2 instead of joining stale attempt 1
        val postClearCaller = async { resolver.resolve("vidSession") }
        testScheduler.runCurrent()

        freshGate.complete(Unit)
        val fresh = postClearCaller.await().getOrThrow()
        assertEquals("https://fresh/new-session", fresh.url)
        assertEquals("https://fresh/new-session", resolver.peekCached("vidSession")?.url)

        // Now stale pre-clear attempt 1 completes late — it MUST NOT overwrite the cache!
        staleGate.complete(Unit)
        preClearCaller.await()
        assertEquals("https://fresh/new-session", resolver.peekCached("vidSession")?.url)
        assertEquals(2, attempt)
    }

    @Test
    fun resolve_reProbesCachedUrlOlderThanStaleThreshold() = runTest {
        var now = 1_000L
        var callCount = 0
        var probeCalls = 0
        val source = FakeSource("ITX") { id, _ ->
            callCount++
            ResolvedStream(
                videoId = id,
                url = "https://cdn/$id-v$callCount",
                sourceClient = "ITX",
                resolvedAtMs = now,
            )
        }
        val prober = object : StreamProber {
            override suspend fun isPlayable(stream: ResolvedStream): Boolean {
                probeCalls++
                return !stream.url.endsWith("-v1")
            }
        }
        val resolver = StreamResolver(
            primary = source,
            prober = prober,
            clockMs = { now },
            cacheTtlMs = 45 * 60 * 1000L,
            probeOnFirstResolve = false,
            staleProbeThresholdMs = 10 * 60 * 1000L,
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        val first = resolver.resolve("vidStale").getOrThrow()
        assertEquals("https://cdn/vidStale-v1", first.url)
        assertEquals(0, probeCalls)

        now += 5 * 60 * 1000L
        val warm = resolver.resolve("vidStale").getOrThrow()
        assertEquals("https://cdn/vidStale-v1", warm.url)
        assertEquals(0, probeCalls)

        now += 6 * 60 * 1000L
        val refreshed = resolver.resolve("vidStale").getOrThrow()
        assertEquals("https://cdn/vidStale-v2", refreshed.url)
        assertEquals(1, probeCalls)
        assertEquals(2, callCount)
    }

    @Test
    fun invalidate_doesNotBanClientOnTransientErrorsWhileRefusalAndHardProbeDo() = runTest {
        val refused = mutableListOf<String>()
        var attempt = 0
        val primary = object : StreamSource {
            override val name: String = "ITX"
            override suspend fun resolve(videoId: String, maxKbps: Int): ResolvedStream {
                attempt++
                return ResolvedStream(
                    videoId = videoId,
                    url = "https://cdn/$videoId-client$attempt",
                    sourceClient = "InnerTubeX:CLIENT_$attempt",
                )
            }

            override fun onStreamRefused(videoId: String, stream: ResolvedStream) {
                refused += stream.sourceClient
            }
        }
        val fallback = FakeSource("NewPipe") { id, _ ->
            ResolvedStream(videoId = id, url = "https://fallback/$id", sourceClient = "NewPipeFallback")
        }
        val prober = object : StreamProber {
            override suspend fun isPlayable(stream: ResolvedStream) = stream.sourceClient == "NewPipeFallback"
            override suspend fun probe(stream: ResolvedStream): ProbeVerdict = when (stream.sourceClient) {
                "InnerTubeX:CLIENT_2" -> ProbeVerdict.TRANSIENT
                "InnerTubeX:CLIENT_3" -> ProbeVerdict.HARD_REFUSED
                else -> ProbeVerdict.PASS
            }
        }
        val resolver = StreamResolver(
            primary = primary,
            fallback = fallback,
            prober = prober,
            probeOnFirstResolve = false,
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        val first = resolver.resolve("vidRefuse").getOrThrow()
        assertEquals("InnerTubeX:CLIENT_1", first.sourceClient)

        // Default invalidate() on transient network error must NOT ban CLIENT_1
        resolver.invalidate("vidRefuse")
        assertEquals(emptyList<String>(), refused)

        // ProbeVerdict.TRANSIENT on CLIENT_2 falls back WITHOUT banning CLIENT_2
        val afterTransient = resolver.resolve("vidRefuse", forceRefresh = true).getOrThrow()
        assertEquals("NewPipeFallback", afterTransient.sourceClient)
        assertEquals(emptyList<String>(), refused)

        // ProbeVerdict.HARD_REFUSED on CLIENT_3 DOES notify onStreamRefused
        val afterHardRefuse = resolver.resolve("vidRefuse", forceRefresh = true).getOrThrow()
        assertEquals("NewPipeFallback", afterHardRefuse.sourceClient)
        assertEquals(listOf("InnerTubeX:CLIENT_3"), refused)

        // Explicit URL refusal notifies owning source and evicts cached stream
        resolver.invalidate("vidRefuse")
        val fourth = resolver.resolve("vidRefuse").getOrThrow() // CLIENT_4 (no probe)
        assertEquals("InnerTubeX:CLIENT_4", fourth.sourceClient)
        resolver.onStreamRefusedByUrl(fourth.url)
        assertEquals(listOf("InnerTubeX:CLIENT_3", "InnerTubeX:CLIENT_4"), refused)
        assertNull(resolver.peekCached("vidRefuse"))
    }

    @Test
    fun resolveForDownload_neverPollutesPlaybackCacheAndStillTracksUrlRefusals() = runTest {
        val refusedUrls = mutableListOf<String>()
        var probeCalls = 0
        var calls = 0
        val primary = object : StreamSource {
            override val name: String = "ITX"
            override suspend fun resolve(videoId: String, maxKbps: Int): ResolvedStream {
                calls++
                return ResolvedStream(
                    videoId = videoId,
                    url = "https://cdn/$videoId-$maxKbps-$calls",
                    bitrateKbps = maxKbps,
                    sourceClient = "InnerTubeX:IOS",
                )
            }

            override fun onStreamRefused(videoId: String, stream: ResolvedStream) {
                refusedUrls += stream.url
            }
        }
        val resolver = StreamResolver(
            primary = primary,
            prober = object : StreamProber {
                override suspend fun isPlayable(stream: ResolvedStream): Boolean {
                    probeCalls++
                    return true
                }
            },
            qualityKbpsProvider = { 256 },
            probeOnFirstResolve = false,
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        // Playback cache populated at 256 kbps
        val playback = resolver.resolve("vidDl").getOrThrow()
        assertEquals(256, playback.bitrateKbps)
        assertEquals(0, probeCalls)

        // Download at 64 kbps must NOT pollute playback cache and MUST probe even with probeOnFirstResolve=false
        val downloaded = resolver.resolveForDownload(videoId = "vidDl", maxKbps = 64).getOrThrow()
        assertEquals(64, downloaded.bitrateKbps)
        assertEquals(1, probeCalls)
        assertEquals(playback.url, resolver.peekCached("vidDl")?.url)
        assertNull(resolver.peekCached("vidDl", overrideMaxKbps = 64))

        // Refusing download URL still notifies primary WITHOUT evicting unrelated playback URL
        resolver.onStreamRefusedByUrl(downloaded.url)
        assertEquals(listOf(downloaded.url), refusedUrls)
        assertEquals(playback.url, resolver.peekCached("vidDl")?.url)
    }

    @Test
    fun okHttpStreamProber_returnsThreeStateVerdictWithRealisticRange() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val prober = OkHttpStreamProber(OkHttpClient())

            // 1. PASS on 206 audio/webm with realistic Range header
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "audio/webm")
                    .setBody(Buffer().write(ByteArray(20_000) { 1 })),
            )
            val okUrl = server.url("/videoplayback?clen=20000").toString()
            assertEquals(ProbeVerdict.PASS, prober.probe(ResolvedStream(videoId = "v1", url = okUrl)))
            val recorded = server.takeRequest()
            assertEquals("bytes=0-19999", recorded.getHeader("Range"))

            // 2. HARD_REFUSED on 403, 410, 404, and non-media text/html
            for (code in listOf(403, 410, 404)) {
                server.enqueue(MockResponse().setResponseCode(code))
                assertEquals(
                    "HTTP $code must map to HARD_REFUSED",
                    ProbeVerdict.HARD_REFUSED,
                    prober.probe(ResolvedStream(videoId = "v2", url = server.url("/refused-$code").toString())),
                )
            }
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/html")
                    .setBody("<html>Captcha</html>"),
            )
            assertEquals(
                ProbeVerdict.HARD_REFUSED,
                prober.probe(ResolvedStream(videoId = "v3", url = server.url("/captcha").toString())),
            )

            // 3. TRANSIENT on 503 and empty stalled body
            server.enqueue(MockResponse().setResponseCode(503))
            assertEquals(
                ProbeVerdict.TRANSIENT,
                prober.probe(ResolvedStream(videoId = "v4", url = server.url("/503").toString())),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "audio/webm")
                    .setBody(Buffer()),
            )
            assertEquals(
                ProbeVerdict.TRANSIENT,
                prober.probe(ResolvedStream(videoId = "v5", url = server.url("/empty").toString())),
            )

            // 4. Realistic probe range starts past 1 MiB auth boundary on large googlevideo streams
            val largeRange = OkHttpStreamProber.buildProbeRangeHeader(
                url = "https://rr1.googlevideo.com/videoplayback?c=IOS&clen=5000000",
                clen = 5_000_000L,
            )
            assertEquals("bytes=1048576-2097151", largeRange)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun resolve_cancellingFirstCallerDoesNotCancelConcurrentSiblingAndNegativeCachesPermanentErrors() = runTest {
        val gate = CompletableDeferred<Unit>()
        var qualityCeiling = 256
        var calls = 0
        val primary = FakeSource("ITX") { id, kbps ->
            calls++
            if (id == "vidGeo") {
                throw StreamException(StreamError.GeoBlocked("Region blocked"))
            }
            gate.await()
            ResolvedStream(videoId = id, url = "https://cdn/$id-$kbps", sourceClient = "ITX")
        }
        val resolver = StreamResolver(
            primary = primary,
            prober = object : StreamProber { override suspend fun isPlayable(stream: ResolvedStream) = true },
            qualityKbpsProvider = { qualityCeiling },
            probeOnFirstResolve = false,
            resolveTimeoutMs = 5_000L,
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        val caller1 = async { resolver.resolve("vidShared") }
        val caller2 = async { resolver.resolve("vidShared") }
        testScheduler.runCurrent()

        caller1.cancel(CancellationException("caller 1 left"))
        testScheduler.runCurrent()
        gate.complete(Unit)

        val stream2 = caller2.await().getOrThrow()
        assertEquals("https://cdn/vidShared-256", stream2.url)
        assertEquals(1, calls)

        qualityCeiling = 128
        assertEquals("https://cdn/vidShared-256", resolver.peekCached("vidShared")?.url)

        val geo1 = resolver.resolve("vidGeo")
        val geo2 = resolver.resolve("vidGeo")
        assertTrue(geo1.isFailure && geo2.isFailure)
        assertEquals(2, calls)

        resolver.resolve("vidGeo", forceRefresh = true)
        assertEquals(3, calls)
    }

    @Test
    fun okHttpStreamProber_acceptsShortChunkedStreamWithoutContentLength() = runTest {
        val server = okhttp3.mockwebserver.MockWebServer()
        server.start()
        try {
            val tinyAudio = ByteArray(1024) { 0x42 }
            server.enqueue(
                okhttp3.mockwebserver.MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "audio/webm")
                    .setChunkedBody(okio.Buffer().write(tinyAudio), 256),
            )
            val prober = OkHttpStreamProber()
            val verdict = prober.probe(
                ResolvedStream(
                    videoId = "shortChunked",
                    url = server.url("/videoplayback").toString(),
                ),
            )
            assertEquals(ProbeVerdict.PASS, verdict)
        } finally {
            server.shutdown()
        }
    }
    @Test
    fun resolve_slowPrimaryIsCutAtPhaseBudgetSoFallbackStillResolvesWithinTotal() = runTest {
        val primary = FakeSource("SlowITX") { _, _ ->
            // Would fail after 15s; without a phase budget only 5s would remain.
            delay(15_000L)
            null
        }
        val fallback = FakeSource("NewPipe") { id, _ ->
            ResolvedStream(videoId = id, url = "https://fallback/$id", sourceClient = "NewPipe")
        }
        val resolver = StreamResolver(
            primary = primary,
            fallback = fallback,
            prober = object : StreamProber { override suspend fun isPlayable(stream: ResolvedStream) = true },
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        val result = resolver.resolve("vidBudget").getOrThrow()

        assertEquals("https://fallback/vidBudget", result.url)
        assertEquals(1, primary.calls)
        assertEquals(1, fallback.calls)
        // Primary cut at its 12s budget, well inside the 20s total.
        assertEquals(12_000L, testScheduler.currentTime)
    }

    @Test
    fun resolve_slowProbeCountsAgainstOwningSourceBudget() = runTest {
        val primary = FakeSource("ITX") { id, _ ->
            ResolvedStream(videoId = id, url = "https://primary/$id", sourceClient = "ITX")
        }
        val fallback = FakeSource("NewPipe") { id, _ ->
            ResolvedStream(videoId = id, url = "https://fallback/$id", sourceClient = "NewPipe")
        }
        val prober = object : StreamProber {
            override suspend fun isPlayable(stream: ResolvedStream) = true
            override suspend fun probe(stream: ResolvedStream): ProbeVerdict {
                if (stream.sourceClient == "ITX") delay(15_000L)
                return ProbeVerdict.PASS
            }
        }
        val resolver = StreamResolver(
            primary = primary,
            fallback = fallback,
            prober = prober,
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        val result = resolver.resolve("vidProbeBudget").getOrThrow()

        assertEquals("https://fallback/vidProbeBudget", result.url)
        assertEquals(1, fallback.calls)
        assertEquals(12_000L, testScheduler.currentTime)
    }

    @Test
    fun resolve_signedInPermanentFallbackVerdictIsNotNegativeCached() = runTest {
        val primarySeen = mutableSetOf<String>()
        val primary = FakeSource("ITX") { id, _ ->
            // Authenticated primary transiently yields nothing on the first attempt
            // per video, then succeeds.
            if (primarySeen.add(id)) {
                null
            } else {
                ResolvedStream(videoId = id, url = "https://primary/$id", sourceClient = "ITX")
            }
        }
        val fallback = FakeSource("NewPipe") { _, _ ->
            // Anonymous fallback verdict: age-restricted while signed out.
            throw StreamException(StreamError.AgeRestricted("Sign in to confirm your age"))
        }
        val resolver = StreamResolver(
            primary = primary,
            fallback = fallback,
            prober = object : StreamProber { override suspend fun isPlayable(stream: ResolvedStream) = true },
            isSignedInProvider = { true },
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        assertTrue(resolver.resolve("vidAge").isFailure)
        // Next resolve must retry the authenticated primary instead of serving the
        // anonymous permanent verdict from the negative cache.
        val retried = resolver.resolve("vidAge").getOrThrow()
        assertEquals("https://primary/vidAge", retried.url)
        assertEquals(2, primary.calls)

        // Downloads are not blocked by the earlier anonymous verdict either.
        assertTrue(resolver.resolveForDownload("vidAgeDl", maxKbps = 128).isFailure)
        val downloaded = resolver.resolveForDownload("vidAgeDl", maxKbps = 128).getOrThrow()
        assertEquals("https://primary/vidAgeDl", downloaded.url)
        assertEquals(4, primary.calls)
    }

    @Test
    fun resolve_guestPermanentFallbackVerdictStillNegativeCaches() = runTest {
        val primary = FakeSource("ITX") { _, _ -> null }
        val fallback = FakeSource("NewPipe") { _, _ ->
            throw StreamException(StreamError.AgeRestricted("Sign in to confirm your age"))
        }
        val resolver = StreamResolver(
            primary = primary,
            fallback = fallback,
            prober = object : StreamProber { override suspend fun isPlayable(stream: ResolvedStream) = true },
            isSignedInProvider = { false },
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        assertTrue(resolver.resolve("vidGuestAge").isFailure)
        assertTrue(resolver.resolve("vidGuestAge").isFailure)
        assertEquals("Guest negative cache must short-circuit the second resolve", 1, primary.calls)
        assertEquals(1, fallback.calls)
    }

    @Test
    fun resolve_staleCacheProbeTransientKeepsAndReturnsCachedStream() = runTest {
        var now = 1_000L
        var verdict = ProbeVerdict.TRANSIENT
        var resolveCount = 0
        val primary = FakeSource("ITX") { id, _ ->
            ResolvedStream(
                videoId = id,
                url = "https://cdn/$id-v${++resolveCount}",
                sourceClient = "ITX",
            )
        }
        val resolver = StreamResolver(
            primary = primary,
            prober = object : StreamProber {
                override suspend fun isPlayable(stream: ResolvedStream) = verdict == ProbeVerdict.PASS
                override suspend fun probe(stream: ResolvedStream): ProbeVerdict = verdict
            },
            clockMs = { now },
            cacheTtlMs = 45 * 60 * 1000L,
            probeOnFirstResolve = false,
            staleProbeThresholdMs = 10 * 60 * 1000L,
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        val first = resolver.resolve("vidTransient").getOrThrow()
        assertEquals(1, primary.calls)

        // Cache is stale enough to re-probe; a TRANSIENT verdict must keep and
        // return the cached stream without re-resolving.
        now += 11 * 60 * 1000L
        val afterTransient = resolver.resolve("vidTransient").getOrThrow()
        assertEquals(first.url, afterTransient.url)
        assertEquals("TRANSIENT probe must not trigger a re-resolve", 1, primary.calls)
        assertNotNull(resolver.peekCached("vidTransient"))

        // A definitive refusal still evicts and re-resolves.
        verdict = ProbeVerdict.HARD_REFUSED
        val afterRefusal = resolver.resolve("vidTransient").getOrThrow()
        assertEquals(2, primary.calls)
        assertTrue(afterRefusal.url != first.url)
    }

    @Test
    fun resolve_capsCacheTtlByUrlExpireParameterAndPreventsIndefiniteProbeExtension() = runTest {
        var monoNow = 10_000L
        var wallNow = 1_700_000_000_000L
        var resolveCount = 0
        // URL expires in 15 minutes wall time -> with 2-min safety margin, effective TTL is 13 minutes (< 45 min default)
        val primary = FakeSource("ITX") { id, _ ->
            val expireSec = (wallNow / 1_000L) + 15 * 60L
            ResolvedStream(
                videoId = id,
                url = "https://rr1.googlevideo.com/videoplayback?id=$id&v=${++resolveCount}&expire=$expireSec",
                sourceClient = "ITX",
            )
        }
        val resolver = StreamResolver(
            primary = primary,
            prober = object : StreamProber {
                override suspend fun isPlayable(stream: ResolvedStream) = true
                override suspend fun probe(stream: ResolvedStream): ProbeVerdict = ProbeVerdict.PASS
            },
            clockMs = { monoNow },
            wallClockMs = { wallNow },
            cacheTtlMs = 45 * 60 * 1000L,
            probeOnFirstResolve = false,
            staleProbeThresholdMs = 10 * 60 * 1000L,
            resolverDispatcher = StandardTestDispatcher(testScheduler),
        )

        val first = resolver.resolve("vidExp").getOrThrow()
        assertEquals(1, primary.calls)

        // Advance 11 min (past staleProbeThreshold, still 2 min before margin): probe PASS refreshes,
        // but must NOT extend expiresAtMs beyond the remaining 2 min before expire - margin.
        monoNow += 11 * 60 * 1000L
        wallNow += 11 * 60 * 1000L
        val probed = resolver.resolve("vidExp").getOrThrow()
        assertEquals(first.url, probed.url)
        assertEquals(1, primary.calls)

        // Advance 3 more min (14 min total -> inside 2-min safety margin of 15-min expire=): cache MUST be expired!
        monoNow += 3 * 60 * 1000L
        wallNow += 3 * 60 * 1000L
        assertEquals(null, resolver.peekCached("vidExp"))
        val refreshed = resolver.resolve("vidExp").getOrThrow()
        assertEquals(2, primary.calls)
        assertTrue(refreshed.url != first.url)
    }

}
