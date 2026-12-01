package com.music.musica.data.stream

import com.music.musica.core.network.HttpClients
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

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
    val resolvedAtMs: Long = System.currentTimeMillis(),
)

interface StreamSource {
    val name: String
    suspend fun resolve(videoId: String, maxKbps: Int): ResolvedStream?
    fun onStreamRefused(videoId: String, stream: ResolvedStream) {}
}

interface StreamProber {
    suspend fun isPlayable(stream: ResolvedStream): Boolean
}

class OkHttpStreamProber(
    private val okHttp: OkHttpClient = HttpClients.okHttp,
) : StreamProber {
    override suspend fun isPlayable(stream: ResolvedStream): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(stream.url)
                .header("Range", "bytes=0-1")
                .apply {
                    stream.headers.forEach { (k, v) -> header(k, v) }
                }
                .get()
                .build()
            okHttp.newCall(req).execute().use { resp ->
                val okStatus = resp.code in 200..299 || resp.code == 416
                val contentType = resp.header("Content-Type")
                okStatus && contentType?.startsWith("text/", ignoreCase = true) != true
            }
        }.getOrDefault(false)
    }
}

/**
 * Resolves a YouTube videoId to a playable audio stream URL.
 * Order: TTL cache (keyed by videoId + bitrate ceiling) -> primary source -> fallback source.
 *
 * When [probeOnFirstResolve] is false, initial resolution skips the extra blocking HTTP range
 * probe so ExoPlayer starts immediately (cutting 200-500ms off time-to-first-audio), while
 * retry (`forceRefresh = true`) probes candidates to reject dead/403 URLs and trigger fallback.
 */
class StreamResolver(
    private val primary: StreamSource,
    private val fallback: StreamSource? = null,
    private val prober: StreamProber = OkHttpStreamProber(),
    private val qualityKbpsProvider: () -> Int = { Int.MAX_VALUE },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
    private val probeOnFirstResolve: Boolean = true,
    private val resolveTimeoutMs: Long = DEFAULT_RESOLVE_TIMEOUT_MS,
    private val staleProbeThresholdMs: Long = DEFAULT_STALE_PROBE_THRESHOLD_MS,
) {
    private data class CacheKey(val videoId: String, val maxKbps: Int)
    private data class CacheEntry(val stream: ResolvedStream, val expiresAtMs: Long)

    private val cache = ConcurrentHashMap<CacheKey, CacheEntry>()
    private val inFlight = ConcurrentHashMap<CacheKey, CompletableDeferred<Result<ResolvedStream>>>()

    /**
     * Non-blocking O(1) memory cache lookup for ExoPlayer's data-loading thread.
     */
    fun peekCached(videoId: String, overrideMaxKbps: Int? = null): ResolvedStream? {
        val ceilingKbps = overrideMaxKbps ?: qualityKbpsProvider()
        val now = clockMs()
        return cache[CacheKey(videoId, ceilingKbps)]
            ?.takeIf { it.expiresAtMs > now }
            ?.stream
    }

    /**
     * Returns true when a cached stream exists and is fresh enough to skip stale-URL re-probing.
     */
    fun isCacheFresh(videoId: String, overrideMaxKbps: Int? = null): Boolean {
        val cached = peekCached(videoId, overrideMaxKbps) ?: return false
        return (clockMs() - cached.resolvedAtMs) < staleProbeThresholdMs
    }

    suspend fun resolve(
        videoId: String,
        forceRefresh: Boolean = false,
        overrideMaxKbps: Int? = null,
    ): Result<ResolvedStream> {
        val ceilingKbps = overrideMaxKbps ?: qualityKbpsProvider()
        val key = CacheKey(videoId, ceilingKbps)
        val now = clockMs()

        if (!forceRefresh) {
            cache[key]?.takeIf { it.expiresAtMs > now }?.let { cached ->
                val ageMs = now - cached.stream.resolvedAtMs
                if (ageMs < staleProbeThresholdMs) {
                    return Result.success(cached.stream)
                }
                // Re-probe cached URLs older than staleProbeThresholdMs (default 10 min)
                val stillPlayable = runCatching {
                    withTimeout(resolveTimeoutMs) { prober.isPlayable(cached.stream) }
                }.getOrDefault(false)
                if (stillPlayable) {
                    val refreshed = cached.stream.copy(resolvedAtMs = now)
                    cache[key] = CacheEntry(refreshed, now + cacheTtlMs)
                    return Result.success(refreshed)
                }
                cache.remove(key, cached)
            }
            inFlight[key]?.let { existing ->
                return existing.await()
            }
        } else {
            invalidate(videoId)
        }

        val mine = CompletableDeferred<Result<ResolvedStream>>()
        if (!forceRefresh) {
            val prev = inFlight.putIfAbsent(key, mine)
            if (prev != null) return prev.await()
        }

        val shouldProbe = forceRefresh || probeOnFirstResolve
        val candidates = listOfNotNull(primary, fallback)
        var lastError: Throwable? = null

        return try {
            withTimeout(resolveTimeoutMs) {
                for (source in candidates) {
                    val resolved = try {
                        source.resolve(videoId, ceilingKbps)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (se: StreamException) {
                        if (se.streamError.isPermanent) {
                            val permanentFailure = Result.failure<ResolvedStream>(se)
                            mine.complete(permanentFailure)
                            return@withTimeout permanentFailure
                        }
                        lastError = se
                        null
                    } catch (e: Throwable) {
                        lastError = e
                        null
                    } ?: continue

                    if (!shouldProbe || prober.isPlayable(resolved)) {
                        val stamped = resolved.copy(resolvedAtMs = clockMs())
                        cache[key] = CacheEntry(stamped, stamped.resolvedAtMs + cacheTtlMs)
                        val ok = Result.success(stamped)
                        mine.complete(ok)
                        return@withTimeout ok
                    } else {
                        source.onStreamRefused(videoId, resolved)
                        lastError = StreamException(
                            StreamError.Expired("Probe rejected stream from ${source.name} for $videoId"),
                        )
                    }
                }

                val failure = Result.failure<ResolvedStream>(
                    lastError ?: IOException("Unable to resolve playable audio stream for $videoId"),
                )
                mine.complete(failure)
                failure
            }
        } catch (tce: TimeoutCancellationException) {
            val timeoutFailure = Result.failure<ResolvedStream>(
                StreamException(
                    StreamError.Network("Stream resolution timed out for $videoId"),
                    cause = tce,
                ),
            )
            mine.complete(timeoutFailure)
            timeoutFailure
        } catch (ce: CancellationException) {
            mine.cancel(ce)
            throw ce
        } finally {
            inFlight.remove(key, mine)
        }
    }

    private fun notifyRefusedCachedStreams(videoId: String) {
        val refused = cache.entries
            .filter { it.key.videoId == videoId }
            .map { it.value.stream }
        for (stream in refused) {
            primary.onStreamRefused(videoId, stream)
            fallback?.onStreamRefused(videoId, stream)
        }
    }

    fun invalidate(videoId: String) {
        notifyRefusedCachedStreams(videoId)
        cache.keys.removeAll { it.videoId == videoId }
    }

    fun clearCache() {
        cache.clear()
    }

    companion object {
        const val DEFAULT_CACHE_TTL_MS = 45 * 60 * 1000L
        const val DEFAULT_STALE_PROBE_THRESHOLD_MS = 10 * 60 * 1000L
        const val DEFAULT_RESOLVE_TIMEOUT_MS = 20_000L
    }
}
