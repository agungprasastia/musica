package com.music.musica.data.stream

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
        )

        val result = resolver.resolve("vidSlow")
        assertTrue(result.isFailure)
        val streamError = PlayabilityStatusParser.findStreamError(result.exceptionOrNull())
        assertTrue("Expected StreamError.Network, got $streamError", streamError is StreamError.Network)
        assertNull(resolver.peekCached("vidSlow"))
    }

    @Test
    fun resolve_propagatesCancellationAndAllowsSubsequentResolve() = runTest {
        val gate = CompletableDeferred<Unit>()
        var attempts = 0
        val source = FakeSource("CancellableITX") { id, _ ->
            attempts++
            if (attempts == 1) gate.await()
            ResolvedStream(videoId = id, url = "https://alive/$attempts", sourceClient = "CancellableITX")
        }
        val resolver = StreamResolver(
            primary = source,
            prober = object : StreamProber { override suspend fun isPlayable(stream: ResolvedStream) = true },
            resolveTimeoutMs = 5_000L,
        )

        val job = async { resolver.resolve("vidCancel") }
        testScheduler.runCurrent()
        job.cancel(CancellationException("user skipped"))
        val caught = runCatching { job.await() }.exceptionOrNull()
        assertTrue(caught is CancellationException)

        // Subsequent call must not hang on the cancelled in-flight Deferred
        val fresh = resolver.resolve("vidCancel").getOrThrow()
        assertEquals("https://alive/2", fresh.url)
        assertNotNull(resolver.peekCached("vidCancel"))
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
                // v1 becomes dead after 10 minutes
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
        )

        val first = resolver.resolve("vidStale").getOrThrow()
        assertEquals("https://cdn/vidStale-v1", first.url)
        assertEquals(0, probeCalls)

        // 5 minutes later: still fresh, zero probe
        now += 5 * 60 * 1000L
        val warm = resolver.resolve("vidStale").getOrThrow()
        assertEquals("https://cdn/vidStale-v1", warm.url)
        assertEquals(0, probeCalls)

        // 11 minutes after initial resolve: stale (>10m), triggers probe -> rejects v1 -> resolves v2
        now += 6 * 60 * 1000L
        val refreshed = resolver.resolve("vidStale").getOrThrow()
        assertEquals("https://cdn/vidStale-v2", refreshed.url)
        assertEquals(1, probeCalls)
        assertEquals(2, callCount)
    }

    @Test
    fun resolve_notifiesRefusedStreamOnInvalidateAndProbeRejection() = runTest {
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
        val resolver = StreamResolver(
            primary = primary,
            fallback = fallback,
            prober = object : StreamProber {
                override suspend fun isPlayable(stream: ResolvedStream) = stream.sourceClient == "NewPipeFallback"
            },
            probeOnFirstResolve = false,
        )

        val first = resolver.resolve("vidRefuse").getOrThrow()
        assertEquals("InnerTubeX:CLIENT_1", first.sourceClient)

        // Simulating ExoPlayer failure -> invalidate + forceRefresh should notify refused client 1 and probe-rejected client 2
        resolver.invalidate("vidRefuse")
        val retried = resolver.resolve("vidRefuse", forceRefresh = true).getOrThrow()
        assertEquals("NewPipeFallback", retried.sourceClient)
        assertEquals(listOf("InnerTubeX:CLIENT_1", "InnerTubeX:CLIENT_2"), refused)
    }
}
