package com.music.musica.data.innertube

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class PlaybackTrackingUrls(
    val playbackUrl: String,
    val atrUrl: String?,
    val watchtimeUrl: String?,
    val atrAfterSeconds: Long = 5L,
)

interface PlaybackTrackingTransport {
    suspend fun fetchTracking(videoId: String): PlaybackTrackingUrls?
    suspend fun ping(baseUrl: String, params: Map<String, String>): Int
}

class InnertubeTrackingTransport(
    private val client: MusicaInnertubeClient,
) : PlaybackTrackingTransport {
    override suspend fun fetchTracking(videoId: String): PlaybackTrackingUrls? =
        client.fetchPlaybackTracking(videoId)

    override suspend fun ping(baseUrl: String, params: Map<String, String>): Int =
        client.pingTrackingUrl(baseUrl, params)
}

/**
 * Best-effort YouTube Music play-history reporter implementing the 3-ping protocol:
 * 1. `videostatsPlaybackUrl` on audible start (registers play in account history)
 * 2. `atrUrl` after [PlaybackTrackingUrls.atrAfterSeconds] (~5s)
 * 3. `videostatsWatchtimeUrl` every 30s and on track completion/skip (`final=1`)
 *
 * Strictly gated by: signed-in session, valid 11-char YouTube videoId, active network,
 * and user privacy toggle (`settings.syncPlaybackHistoryToYtm`). Failures never impact playback.
 */
class PlaybackTracker(
    private val transport: PlaybackTrackingTransport,
    private val isSignedIn: () -> Boolean,
    private val isOnline: () -> Boolean,
    private val isSyncEnabled: () -> Boolean,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val cpnGenerator: () -> String = ::generateCpn,
    private val openRetryDelayMs: Long = DEFAULT_OPEN_RETRY_DELAY_MS,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val atrRetryBaseBackoffMs: Long = DEFAULT_ATR_RETRY_BACKOFF_MS,
    private val watchtimeRetryBaseBackoffMs: Long = DEFAULT_WATCHTIME_RETRY_BACKOFF_MS,
) {
    private class ActiveSession(
        val videoId: String,
        val cpn: String,
        val urls: PlaybackTrackingUrls,
        @Volatile var reportedSeconds: Long = 0L,
        @Volatile var flushingToSeconds: Long = 0L,
        val atrInFlight: AtomicBoolean = AtomicBoolean(false),
        @Volatile var atrDone: Boolean = false,
        @Volatile var atrAttempts: Int = 0,
        @Volatile var nextAtrAttemptAtMs: Long? = null,
        val watchtimeInFlight: AtomicBoolean = AtomicBoolean(false),
        @Volatile var watchtimeConsecutiveFailures: Int = 0,
        @Volatile var nextWatchtimeAttemptAtMs: Long? = null,
        val watchtimeLock: Mutex = Mutex(),
    )

    private val stateLock = Any()
    private val generation = AtomicLong(0L)

    @Volatile
    private var session: ActiveSession? = null

    @Volatile
    private var openingVideoId: String? = null

    @Volatile
    private var openSessionJob: Job? = null

    fun onPlaying(videoId: String) {
        if (!canTrack(videoId)) return
        val gen = synchronized(stateLock) {
            if (session?.videoId == videoId || openingVideoId == videoId) return
            val nextGen = generation.incrementAndGet()
            openSessionJob?.cancel()
            openingVideoId = videoId
            nextGen
        }
        val job = scope.launch {
            try {
                openSession(videoId, gen)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Playback tracking open failed for $videoId: ${t.message}")
            } finally {
                synchronized(stateLock) {
                    if (openingVideoId == videoId && generation.get() == gen) {
                        openingVideoId = null
                    }
                }
            }
        }
        synchronized(stateLock) {
            if (generation.get() == gen) {
                openSessionJob = job
            } else {
                job.cancel()
            }
        }
    }

    fun onProgress(videoId: String, positionSeconds: Long) {
        if (!isSyncEnabled() || !isSignedIn() || !isOnline()) return
        val current = session ?: return
        if (current.videoId != videoId) return

        val nowMs = clockMs()
        val nextAtrAt = current.nextAtrAttemptAtMs
        if (!current.atrDone &&
            current.atrAttempts < MAX_ATR_ATTEMPTS &&
            positionSeconds >= current.urls.atrAfterSeconds &&
            (nextAtrAt == null || nowMs >= nextAtrAt) &&
            current.atrInFlight.compareAndSet(false, true)
        ) {
            val atrUrl = current.urls.atrUrl
            if (atrUrl.isNullOrBlank()) {
                current.atrDone = true
                current.atrInFlight.set(false)
            } else {
                val attemptNum = current.atrAttempts + 1
                current.atrAttempts = attemptNum
                scope.launch {
                    try {
                        val status = runSuspendCatching {
                            transport.ping(
                                baseUrl = atrUrl,
                                params = mapOf("cpn" to current.cpn),
                            )
                        }.onFailure {
                            Log.w(TAG, "ATR ping failed for $videoId: ${it.message}")
                        }.getOrDefault(0)
                        if (status in 200..299 || attemptNum >= MAX_ATR_ATTEMPTS) {
                            current.atrDone = true
                            current.nextAtrAttemptAtMs = null
                        } else {
                            current.nextAtrAttemptAtMs = clockMs() + computeBackoffMs(
                                failureCount = attemptNum,
                                baseMs = atrRetryBaseBackoffMs,
                                maxMs = MAX_RETRY_BACKOFF_MS,
                            )
                        }
                    } finally {
                        current.atrInFlight.set(false)
                    }
                }
            }
        }

        val lastTracked = maxOf(current.reportedSeconds, current.flushingToSeconds)
        if (positionSeconds - lastTracked < WATCHTIME_INTERVAL_SECONDS) return
        val nextWatchAt = current.nextWatchtimeAttemptAtMs
        if (nextWatchAt != null && nowMs < nextWatchAt) return
        if (!current.watchtimeInFlight.compareAndSet(false, true)) return

        current.flushingToSeconds = positionSeconds
        scope.launch {
            try {
                val ok = runSuspendCatching { flushWatchtime(current, positionSeconds, final = false) }
                    .onFailure {
                        current.flushingToSeconds = current.reportedSeconds
                        Log.w(TAG, "Watchtime ping failed for $videoId: ${it.message}")
                    }
                    .getOrDefault(false)
                if (ok) {
                    current.watchtimeConsecutiveFailures = 0
                    current.nextWatchtimeAttemptAtMs = null
                } else {
                    val failures = (current.watchtimeConsecutiveFailures + 1)
                        .coerceAtMost(MAX_BACKOFF_EXPONENT)
                    current.watchtimeConsecutiveFailures = failures
                    current.nextWatchtimeAttemptAtMs = clockMs() + computeBackoffMs(
                        failureCount = failures,
                        baseMs = watchtimeRetryBaseBackoffMs,
                        maxMs = MAX_RETRY_BACKOFF_MS,
                    )
                }
            } finally {
                current.watchtimeInFlight.set(false)
            }
        }
    }

    fun onTrackEnded(positionSeconds: Long) {
        val closing = synchronized(stateLock) {
            generation.incrementAndGet()
            openSessionJob?.cancel()
            openSessionJob = null
            openingVideoId = null
            val active = session
            session = null
            active
        } ?: return
        if (!isSyncEnabled() || !isSignedIn() || !isOnline()) return
        scope.launch {
            withContext(NonCancellable) {
                runSuspendCatching { flushWatchtime(closing, positionSeconds, final = true) }
                    .onFailure { Log.w(TAG, "Final watchtime ping failed for ${closing.videoId}: ${it.message}") }
            }
        }
    }

    fun reset() {
        synchronized(stateLock) {
            generation.incrementAndGet()
            openSessionJob?.cancel()
            openSessionJob = null
            session = null
            openingVideoId = null
        }
    }

    private fun canTrack(videoId: String): Boolean =
        VIDEO_ID_REGEX.matches(videoId) &&
            isSignedIn() &&
            isOnline() &&
            isSyncEnabled()

    internal suspend fun openSession(videoId: String, expectedGen: Long = generation.get()) {
        var attempt = 0
        while (attempt < MAX_OPEN_ATTEMPTS) {
            if (expectedGen != generation.get() || !canTrack(videoId)) return
            val urls = runSuspendCatching { transport.fetchTracking(videoId) }.getOrNull()
            if (expectedGen != generation.get() || !canTrack(videoId)) return
            if (urls != null) {
                val cpn = cpnGenerator()
                val status = runSuspendCatching {
                    transport.ping(
                        baseUrl = urls.playbackUrl,
                        params = mapOf(
                            "cpn" to cpn,
                            "ver" to "2",
                            "c" to "WEB_REMIX",
                            "rt" to "0",
                        ),
                    )
                }.getOrDefault(0)
                if (status in 200..299) {
                    // Never hold a lock across network I/O or delay(); only guard in-memory session install.
                    synchronized(stateLock) {
                        if (expectedGen == generation.get() && canTrack(videoId)) {
                            session = ActiveSession(videoId = videoId, cpn = cpn, urls = urls)
                        }
                    }
                    return
                }
            }
            attempt++
            if (attempt < MAX_OPEN_ATTEMPTS && openRetryDelayMs > 0L) {
                val retryDelay = computeBackoffMs(
                    failureCount = attempt,
                    baseMs = openRetryDelayMs,
                    maxMs = MAX_OPEN_RETRY_DELAY_MS,
                )
                delay(retryDelay)
            }
        }
    }

    private suspend fun flushWatchtime(
        target: ActiveSession,
        positionSeconds: Long,
        final: Boolean,
    ): Boolean {
        val watchUrl = target.urls.watchtimeUrl ?: return true
        if (!final && positionSeconds <= target.reportedSeconds) return true
        return target.watchtimeLock.withLock {
            if (!final && positionSeconds <= target.reportedSeconds) return@withLock true
            val st = target.reportedSeconds.coerceAtLeast(0L)
            val et = positionSeconds.coerceAtLeast(st)
            val params = buildMap {
                put("cpn", target.cpn)
                put("ver", "2")
                put("c", "WEB_REMIX")
                put("st", st.toString())
                put("et", et.toString())
                put("cmt", et.toString())
                put("state", if (final) "paused" else "playing")
                if (final) put("final", "1")
            }
            val status = transport.ping(baseUrl = watchUrl, params = params)
            if (status in 200..299) {
                target.reportedSeconds = maxOf(target.reportedSeconds, et)
                target.flushingToSeconds = maxOf(target.flushingToSeconds, target.reportedSeconds)
                true
            } else {
                target.flushingToSeconds = target.reportedSeconds
                false
            }
        }
    }

    private inline fun <T> runSuspendCatching(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    companion object {
        private const val TAG = "MusicaTracker"
        private const val WATCHTIME_INTERVAL_SECONDS = 30L
        private const val MAX_OPEN_ATTEMPTS = 3
        private const val MAX_ATR_ATTEMPTS = 2
        private const val MAX_BACKOFF_EXPONENT = 4
        private const val DEFAULT_OPEN_RETRY_DELAY_MS = 2_000L
        private const val MAX_OPEN_RETRY_DELAY_MS = 16_000L
        private const val DEFAULT_ATR_RETRY_BACKOFF_MS = 15_000L
        private const val DEFAULT_WATCHTIME_RETRY_BACKOFF_MS = 15_000L
        private const val MAX_RETRY_BACKOFF_MS = 120_000L
        private val VIDEO_ID_REGEX = Regex("""^[A-Za-z0-9_-]{11}$""")
        private const val CPN_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        private val random = SecureRandom()

        internal fun computeBackoffMs(failureCount: Int, baseMs: Long, maxMs: Long): Long {
            if (baseMs <= 0L) return 0L
            val shift = (failureCount - 1).coerceIn(0, 10)
            val multiplier = 1L shl shift
            val scaled = if (baseMs > Long.MAX_VALUE / multiplier) maxMs else baseMs * multiplier
            return scaled.coerceAtMost(maxMs)
        }

        fun generateCpn(): String = buildString(16) {
            repeat(16) {
                append(CPN_ALPHABET[random.nextInt(CPN_ALPHABET.length)])
            }
        }
    }
}
