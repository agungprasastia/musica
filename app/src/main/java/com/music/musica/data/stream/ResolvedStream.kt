package com.music.musica.data.stream

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.music.musica.core.network.HttpClients
import com.music.musica.core.network.monotonicNowMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class ResolvedStream(
    val videoId: String,
    val url: String,
    val mimeType: String = "audio/webm",
    val codecs: String = "opus",
    val bitrateKbps: Int = 128,
    val sampleRateHz: Int = 48_000,
    val channelCount: Int = 2,
    val loudnessDb: Double? = null,
    val sourceClient: String = "",
    val headers: Map<String, String> = emptyMap(),
    val resolvedAtMs: Long = monotonicNowMs(),
)

enum class ProbeVerdict {
    /** Served valid media bytes; safe to play and cache. */
    PASS,

    /** Server definitively refused the stream (403/404/410 or non-media error page). */
    HARD_REFUSED,

    /** Timeout, 5xx, 429, stalled body, or transient network failure; never ban a client for this. */
    TRANSIENT,
}

interface StreamSource {
    val name: String
    val maxResolveAttempts: Int get() = 1
    suspend fun resolve(videoId: String, maxKbps: Int): ResolvedStream?
    fun onStreamRefused(videoId: String, stream: ResolvedStream) {}
    fun onSessionChanged() {}
}

interface StreamProber {
    suspend fun isPlayable(stream: ResolvedStream): Boolean

    suspend fun probe(stream: ResolvedStream): ProbeVerdict =
        if (isPlayable(stream)) ProbeVerdict.PASS else ProbeVerdict.HARD_REFUSED
}

class OkHttpStreamProber(
    okHttp: OkHttpClient = HttpClients.okHttp,
) : StreamProber {
    private val probeClient: OkHttpClient = okHttp.newBuilder()
        .callTimeout(PROBE_CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
        .connectTimeout(PROBE_CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
        .readTimeout(PROBE_CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
        .build()

    override suspend fun isPlayable(stream: ResolvedStream): Boolean =
        probe(stream) == ProbeVerdict.PASS

    @OptIn(UnstableApi::class)
    override suspend fun probe(stream: ResolvedStream): ProbeVerdict = withContext(Dispatchers.IO) {
        val clen = ChunkedDataSource.extractContentLengthFromUrl(stream.url)
        val rangeHeader = buildProbeRangeHeader(stream.url, clen)
        val startOffset = extractRangeStart(rangeHeader)
        val req = Request.Builder()
            .url(stream.url)
            .header("Range", rangeHeader)
            .apply {
                stream.headers.forEach { (k, v) -> header(k, v) }
            }
            .get()
            .build()

        val call = probeClient.newCall(req)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        try {
            call.execute().use { resp ->
                if (resp.code in REFUSAL_CODES) {
                    return@withContext ProbeVerdict.HARD_REFUSED
                }
                if (resp.code !in 200..299 && resp.code != 416) {
                    return@withContext ProbeVerdict.TRANSIENT
                }
                val contentType = resp.header("Content-Type")?.lowercase()
                if (contentType != null && !isMediaContentType(contentType)) {
                    return@withContext ProbeVerdict.HARD_REFUSED
                }
                if (resp.code == 416) {
                    return@withContext ProbeVerdict.PASS
                }
                val expectedRemaining = clen?.let { (it - startOffset).coerceAtLeast(1L) }
                    ?: resp.body.contentLength().takeIf { it > 0L }
                val minBytes = minOf(PROBE_READ_BYTES, expectedRemaining ?: PROBE_READ_BYTES).coerceAtLeast(1L)
                val source = resp.body.source()
                if (source.request(minBytes)) {
                    ProbeVerdict.PASS
                } else if (expectedRemaining == null && source.buffer.size > 0L) {
                    // Complete response shorter than PROBE_READ_BYTES without explicit Content-Length.
                    ProbeVerdict.PASS
                } else {
                    ProbeVerdict.TRANSIENT
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            ProbeVerdict.TRANSIENT
        } catch (_: Exception) {
            ProbeVerdict.TRANSIENT
        } finally {
            cancelHandle?.dispose()
        }
    }

    internal companion object {
        const val PROBE_CALL_TIMEOUT_SEC = 6L
        const val AUTH_BOUNDARY_BYTES = 1024L * 1024L
        const val PROBE_READ_BYTES = 16L * 1024L
        private val REFUSAL_CODES = setOf(403, 404, 410)

        private fun isMediaContentType(contentType: String): Boolean =
            contentType.startsWith("audio/") ||
                contentType.startsWith("video/") ||
                contentType.startsWith("application/octet-stream")

        @OptIn(UnstableApi::class)
        internal fun buildProbeRangeHeader(url: String, clen: Long?): String {
            val start = if (clen != null && clen > AUTH_BOUNDARY_BYTES + PROBE_READ_BYTES) {
                AUTH_BOUNDARY_BYTES
            } else {
                0L
            }
            val window = ChunkedDataSource.resolveChunkBytesForUrl(url, ChunkedDataSource.DEFAULT_CHUNK_BYTES)
            return when {
                window != Long.MAX_VALUE -> {
                    val windowEnd = if (Long.MAX_VALUE - start < window) Long.MAX_VALUE else start + window
                    val exclusiveEnd = if (clen != null) minOf(clen, windowEnd) else windowEnd
                    val inclusiveEnd = (exclusiveEnd - 1L).coerceAtLeast(start)
                    "bytes=$start-$inclusiveEnd"
                }
                clen != null -> "bytes=$start-${(clen - 1L).coerceAtLeast(start)}"
                else -> "bytes=$start-${start + ChunkedDataSource.DEFAULT_CHUNK_BYTES - 1L}"
            }
        }

        private fun extractRangeStart(rangeHeader: String): Long =
            rangeHeader.removePrefix("bytes=").substringBefore('-').toLongOrNull() ?: 0L
    }
}

/**
 * Resolves a YouTube videoId to a playable audio stream URL.
 * Order: TTL cache (keyed by videoId + bitrate ceiling) -> primary source -> fallback source.
 *
 * Uses BitChord-style `CoroutineStart.LAZY` single-flight [Deferred] entries parented to
 * [resolverScope] so cancelling one caller (e.g., prefetch or quick skip) NEVER cancels an
 * active resolve awaited by another caller, eliminating the TOCTOU infinite-buffering race.
 */
class StreamResolver(
    private val primary: StreamSource,
    private val fallback: StreamSource? = null,
    private val prober: StreamProber = OkHttpStreamProber(),
    private val qualityKbpsProvider: () -> Int = { Int.MAX_VALUE },
    private val clockMs: () -> Long = ::monotonicNowMs,
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
    private val probeOnFirstResolve: Boolean = true,
    private val resolveTimeoutMs: Long = DEFAULT_RESOLVE_TIMEOUT_MS,
    private val staleProbeThresholdMs: Long = DEFAULT_STALE_PROBE_THRESHOLD_MS,
    private val unplayableTtlMs: Long = DEFAULT_UNPLAYABLE_TTL_MS,
    resolverDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private data class CacheKey(val videoId: String, val maxKbps: Int)
    private data class CacheEntry(val stream: ResolvedStream, val expiresAtMs: Long)
    private data class UnplayableEntry(val error: StreamException, val expiresAtMs: Long)

    private val resolverScope = CoroutineScope(SupervisorJob() + resolverDispatcher)
    private val cache = ConcurrentHashMap<CacheKey, CacheEntry>()
    private val unplayableCache = ConcurrentHashMap<String, UnplayableEntry>()
    private val inFlight = ConcurrentHashMap<CacheKey, Deferred<Result<ResolvedStream>>>()
    private val recentByUrl = ConcurrentHashMap<String, ResolvedStream>()
    private val videoGeneration = ConcurrentHashMap<String, AtomicLong>()
    private val cacheGeneration = AtomicLong(0L)

    private fun currentGeneration(videoId: String): Long =
        videoGeneration[videoId]?.get() ?: 0L

    private fun bumpGeneration(videoId: String): Long =
        videoGeneration.computeIfAbsent(videoId) { AtomicLong(0L) }.incrementAndGet()

    private fun isGenerationCurrent(videoId: String, startCacheGen: Long, startVideoGen: Long): Boolean =
        cacheGeneration.get() == startCacheGen && currentGeneration(videoId) == startVideoGen

    /**
     * Non-blocking O(1) memory cache lookup for ExoPlayer's data-loading thread.
     * Falls back to any still-valid quality tier for [videoId] when connectivity flips Wi-Fi <-> Cellular
     * mid-playback so live seeks and gapless prebuffers do not fail with spurious Expired errors.
     */
    fun peekCached(videoId: String, overrideMaxKbps: Int? = null): ResolvedStream? {
        val ceilingKbps = overrideMaxKbps ?: qualityKbpsProvider()
        val now = clockMs()
        cache[CacheKey(videoId, ceilingKbps)]
            ?.takeIf { it.expiresAtMs > now }
            ?.stream
            ?.let { return it }
        if (overrideMaxKbps != null) return null
        return cache.entries
            .asSequence()
            .filter { it.key.videoId == videoId && it.value.expiresAtMs > now }
            .maxByOrNull { it.value.stream.resolvedAtMs }
            ?.value
            ?.stream
    }

    /**
     * Returns true when a cached stream exists and is fresh enough to skip stale-URL re-probing.
     */
    fun isCacheFresh(videoId: String, overrideMaxKbps: Int? = null): Boolean {
        val cached = peekCached(videoId, overrideMaxKbps) ?: return false
        return (clockMs() - cached.resolvedAtMs) < staleProbeThresholdMs
    }

    /**
     * Dedicated download entry point: never reads from or writes to the playback cache, always
     * probes the resolved URL before returning (even when [probeOnFirstResolve] is `false`), and
     * records URL attribution so [onStreamRefusedByUrl] still works if a download receives 403/410.
     */
    suspend fun resolveForDownload(
        videoId: String,
        maxKbps: Int,
        forceRefresh: Boolean = false,
    ): Result<ResolvedStream> = resolveInternal(
        videoId = videoId,
        forceRefresh = forceRefresh,
        overrideMaxKbps = maxKbps,
        cacheResult = false,
        alwaysProbe = true,
    )

    suspend fun resolve(
        videoId: String,
        forceRefresh: Boolean = false,
        overrideMaxKbps: Int? = null,
        cacheResult: Boolean = true,
    ): Result<ResolvedStream> = resolveInternal(
        videoId = videoId,
        forceRefresh = forceRefresh,
        overrideMaxKbps = overrideMaxKbps,
        cacheResult = cacheResult,
        alwaysProbe = false,
    )

    private suspend fun resolveInternal(
        videoId: String,
        forceRefresh: Boolean,
        overrideMaxKbps: Int?,
        cacheResult: Boolean,
        alwaysProbe: Boolean,
    ): Result<ResolvedStream> {
        val ceilingKbps = overrideMaxKbps ?: qualityKbpsProvider()
        val key = CacheKey(videoId, ceilingKbps)
        val now = clockMs()

        if (!forceRefresh) {
            unplayableCache[videoId]?.let { neg ->
                if (neg.expiresAtMs > now) {
                    return Result.failure(neg.error)
                }
                unplayableCache.remove(videoId, neg)
            }
            if (cacheResult) {
                cache[key]?.takeIf { it.expiresAtMs > now }?.let { cached ->
                    val ageMs = now - cached.stream.resolvedAtMs
                    if (ageMs < staleProbeThresholdMs) {
                        return Result.success(cached.stream)
                    }
                    // Re-probe cached URLs older than staleProbeThresholdMs (default 10 min)
                    val probeStartCacheGen = cacheGeneration.get()
                    val probeStartVideoGen = currentGeneration(videoId)
                    val verdict = try {
                        withTimeout(resolveTimeoutMs) { prober.probe(cached.stream) }
                    } catch (tce: TimeoutCancellationException) {
                        ProbeVerdict.TRANSIENT
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        ProbeVerdict.TRANSIENT
                    }
                    if (verdict == ProbeVerdict.PASS) {
                        val refreshedAt = clockMs()
                        val refreshed = cached.stream.copy(resolvedAtMs = refreshedAt)
                        if (isGenerationCurrent(videoId, probeStartCacheGen, probeStartVideoGen)) {
                            putCache(key, refreshed, refreshedAt + cacheTtlMs)
                        }
                        return Result.success(refreshed)
                    }
                    cache.remove(key, cached)
                }

                // Single-flight coalescing on resolverScope (CoroutineStart.LAZY)
                inFlight[key]?.let { existing ->
                    return existing.await()
                }
            }
        } else {
            if (cacheResult) {
                invalidate(videoId, markRefused = false)
            } else {
                unplayableCache.remove(videoId)
            }
        }

        val startCacheGen = cacheGeneration.get()
        val startVideoGen = currentGeneration(videoId)
        val shouldProbe = alwaysProbe || forceRefresh || probeOnFirstResolve

        if (!forceRefresh && cacheResult) {
            val walk = resolverScope.async(start = CoroutineStart.LAZY) {
                try {
                    withTimeout(resolveTimeoutMs) {
                        executeResolve(
                            videoId = videoId,
                            key = key,
                            ceilingKbps = ceilingKbps,
                            shouldProbe = shouldProbe,
                            cacheResult = true,
                            startCacheGen = startCacheGen,
                            startVideoGen = startVideoGen,
                        )
                    }
                } catch (tce: TimeoutCancellationException) {
                    Result.failure(
                        StreamException(
                            StreamError.Network("Stream resolution timed out for $videoId"),
                            cause = tce,
                        ),
                    )
                }
            }
            val running = inFlight.putIfAbsent(key, walk)
            if (running != null) {
                walk.cancel()
                return running.await()
            }
            walk.invokeOnCompletion { inFlight.remove(key, walk) }
            walk.start()
            return walk.await()
        }

        return try {
            withTimeout(resolveTimeoutMs) {
                executeResolve(
                    videoId = videoId,
                    key = key,
                    ceilingKbps = ceilingKbps,
                    shouldProbe = shouldProbe,
                    cacheResult = cacheResult,
                    startCacheGen = startCacheGen,
                    startVideoGen = startVideoGen,
                )
            }
        } catch (tce: TimeoutCancellationException) {
            Result.failure(
                StreamException(
                    StreamError.Network("Stream resolution timed out for $videoId"),
                    cause = tce,
                ),
            )
        }
    }

    private suspend fun executeResolve(
        videoId: String,
        key: CacheKey,
        ceilingKbps: Int,
        shouldProbe: Boolean,
        cacheResult: Boolean,
        startCacheGen: Long,
        startVideoGen: Long,
    ): Result<ResolvedStream> {
        val candidates = listOfNotNull(primary, fallback)
        var lastError: Throwable? = null

        for (source in candidates) {
            val attempts = source.maxResolveAttempts.coerceAtLeast(1)
            for (attemptIdx in 0 until attempts) {
                val resolved = try {
                    source.resolve(videoId, ceilingKbps)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (se: StreamException) {
                    if (se.streamError.isPermanent) {
                        if (isGenerationCurrent(videoId, startCacheGen, startVideoGen)) {
                            recordUnplayable(videoId, se)
                        }
                        return Result.failure(se)
                    }
                    lastError = se
                    null
                } catch (e: Exception) {
                    lastError = e
                    null
                } ?: break

                val verdict = if (!shouldProbe) {
                    ProbeVerdict.PASS
                } else {
                    try {
                        prober.probe(resolved)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        ProbeVerdict.TRANSIENT
                    }
                }

                when (verdict) {
                    ProbeVerdict.PASS -> {
                        val stamped = resolved.copy(resolvedAtMs = clockMs())
                        if (isGenerationCurrent(videoId, startCacheGen, startVideoGen)) {
                            recordRecentUrl(stamped)
                            if (cacheResult) {
                                putCache(key, stamped, stamped.resolvedAtMs + cacheTtlMs)
                            }
                        }
                        return Result.success(stamped)
                    }
                    ProbeVerdict.HARD_REFUSED -> {
                        source.onStreamRefused(videoId, resolved)
                        lastError = StreamException(
                            StreamError.Expired("Probe refused stream from ${source.name} for $videoId"),
                        )
                    }
                    ProbeVerdict.TRANSIENT -> {
                        // Never ban a healthy client profile on transient timeout/5xx/network hiccups.
                        lastError = StreamException(
                            StreamError.Network("Probe transiently failed for ${source.name} ($videoId)"),
                        )
                        break
                    }
                }
            }
        }

        return Result.failure(
            lastError ?: IOException("Unable to resolve playable audio stream for $videoId"),
        )
    }

    private fun recordRecentUrl(stream: ResolvedStream) {
        if (recentByUrl.size >= MAX_URL_MAP_ENTRIES) {
            recentByUrl.keys.firstOrNull()?.let { recentByUrl.remove(it) }
        }
        recentByUrl[stream.url] = stream
    }

    private fun putCache(key: CacheKey, stream: ResolvedStream, expiresAtMs: Long) {
        if (cache.size >= MAX_CACHE_ENTRIES) {
            val now = clockMs()
            cache.entries.removeIf { it.value.expiresAtMs <= now }
            if (cache.size >= MAX_CACHE_ENTRIES) {
                cache.entries.minByOrNull { it.value.stream.resolvedAtMs }?.key?.let { oldest ->
                    cache.remove(oldest)
                }
            }
        }
        cache[key] = CacheEntry(stream, expiresAtMs)
        recordRecentUrl(stream)
    }

    private fun recordUnplayable(videoId: String, error: StreamException) {
        if (unplayableTtlMs <= 0L) return
        if (unplayableCache.size >= MAX_CACHE_ENTRIES) {
            val now = clockMs()
            unplayableCache.entries.removeIf { it.value.expiresAtMs <= now }
            if (unplayableCache.size >= MAX_CACHE_ENTRIES) {
                unplayableCache.keys.firstOrNull()?.let { unplayableCache.remove(it) }
            }
        }
        unplayableCache[videoId] = UnplayableEntry(error, clockMs() + unplayableTtlMs)
    }

    /**
     * Records a server refusal (e.g. HTTP 403/410) for the exact stream [url], notifying the
     * owning source and evicting any matching cache/in-flight entry.
     */
    fun onStreamRefusedByUrl(url: String) {
        val stream = recentByUrl.remove(url)
            ?: cache.values.firstOrNull { it.stream.url == url }?.stream
            ?: return
        val videoId = stream.videoId
        bumpGeneration(videoId)
        primary.onStreamRefused(videoId, stream)
        fallback?.onStreamRefused(videoId, stream)
        cache.entries.removeIf { it.key.videoId == videoId && it.value.stream.url == url }
        inFlight.keys.removeIf { it.videoId == videoId }
        unplayableCache.remove(videoId)
    }

    private fun notifyRefusedCachedStreams(videoId: String) {
        val refused = cache.entries
            .filter { it.key.videoId == videoId }
            .map { it.value.stream }
        for (stream in refused) {
            recentByUrl.remove(stream.url)
            primary.onStreamRefused(videoId, stream)
            fallback?.onStreamRefused(videoId, stream)
        }
    }

    /**
     * Evicts cached/in-flight entries for [videoId].
     *
     * By default [markRefused] is `false` so transient network/playback retries never ban a
     * healthy InnerTubeX client profile. Pass `markRefused = true` (or call [onStreamRefusedByUrl])
     * only when the server definitively refused the stream (HTTP 403/410).
     */
    fun invalidate(videoId: String, markRefused: Boolean = false) {
        bumpGeneration(videoId)
        if (markRefused) {
            notifyRefusedCachedStreams(videoId)
        } else {
            cache.entries
                .filter { it.key.videoId == videoId }
                .forEach { recentByUrl.remove(it.value.stream.url) }
        }
        cache.keys.removeAll { it.videoId == videoId }
        inFlight.keys.removeIf { it.videoId == videoId }
        unplayableCache.remove(videoId)
    }

    fun clearCache() {
        cacheGeneration.incrementAndGet()
        cache.keys.forEach { bumpGeneration(it.videoId) }
        inFlight.keys.forEach { bumpGeneration(it.videoId) }
        cache.clear()
        inFlight.clear()
        unplayableCache.clear()
        recentByUrl.clear()
        videoGeneration.clear()
    }

    fun onSessionChanged() {
        clearCache()
        primary.onSessionChanged()
        fallback?.onSessionChanged()
    }

    companion object {
        const val DEFAULT_CACHE_TTL_MS = 45 * 60 * 1000L
        const val DEFAULT_STALE_PROBE_THRESHOLD_MS = 10 * 60 * 1000L
        const val DEFAULT_RESOLVE_TIMEOUT_MS = 20_000L
        const val DEFAULT_UNPLAYABLE_TTL_MS = 5 * 60 * 1000L
        private const val MAX_CACHE_ENTRIES = 128
        private const val MAX_URL_MAP_ENTRIES = 256
    }
}
