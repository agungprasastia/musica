package com.music.musica.data.lyrics

import com.music.musica.core.model.LyricsSourceId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Multi-provider lyrics orchestrator featuring:
 * - Query cleaning (preserves version tags like Remix/Live/Acoustic; strips feat./Official Video)
 * - 100-entry LRU ISRC memory cache + 2.5s BiniLyrics pre-identify for direct `lrc.red` & `LyricsPlus` hits
 * - Per-lookup [SharedDocuments] deduplication with immediate completion eviction
 * - Staggered provider launches + per-provider exponential failure backoff circuit breaker
 * - `select {}` first-word-synced-wins race with a bounded priority grace window (default 800ms)
 *   so fast lower-priority synced results are never blocked by stalled higher-priority providers
 * - Live per-provider status callbacks (`FETCHING`, `FOUND`, `NOT_FOUND`, `NOT_FETCHED`)
 * - Local Room cache read/write + offset persistence
 */
data class LyricsFetchOutcome(
    val result: LyricsResult?,
    val allFailedDueToTransport: Boolean = false,
    val lastError: Throwable? = null,
)

class LyricsRepository(
    private val providers: List<LyricsProvider>,
    private val cacheRead: suspend (String) -> LyricsResult? = { null },
    private val cacheWrite: suspend (String, LyricsResult) -> Unit = { _, _ -> },
    private val offsetWrite: suspend (String, Long) -> Unit = { _, _ -> },
    private val documentFetcher: suspend (String) -> String? = { LyricsHttp.getString(it) },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val providerTimeoutMs: Long = PROVIDER_TIMEOUT_MS,
    private val priorityGraceWindowMs: Long = DEFAULT_PRIORITY_GRACE_WINDOW_MS,
    private val staggerStepMs: Long = DEFAULT_STAGGER_STEP_MS,
) {
    private val byId = providers.associateBy { it.sourceId }

    private data class ProviderHealth(
        val consecutiveFailures: Int = 0,
        val openUntilMs: Long = 0L,
    )

    private val providerHealth = ConcurrentHashMap<LyricsSourceId, ProviderHealth>()

    private val isrcCache: MutableMap<String, String> = Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(ISRC_CACHE_SIZE, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
                size > ISRC_CACHE_SIZE
        },
    )

    private data class ProviderOutcome(
        val result: LyricsResult?,
        val hadTransportFailure: Boolean,
        val error: Throwable? = null,
    )

    private data class RunningProvider(
        val sourceId: LyricsSourceId,
        val priorityIndex: Int,
        val isLazy: Boolean,
        val deferred: Deferred<ProviderOutcome>,
    )

    private data class RankedResult(
        val priorityIndex: Int,
        val result: LyricsResult,
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun fetchLyrics(
        query: LyricsQuery,
        enabledSources: Set<LyricsSourceId> = LyricsSourceId.entries.toSet(),
        priorityOrder: List<LyricsSourceId> = LyricsSourceId.entries.toList(),
        preferWordSynced: Boolean = true,
        forceSource: LyricsSourceId? = null,
        onProviderStatus: ((LyricsSourceId, LyricsProviderStatus, LyricsResult?) -> Unit)? = null,
    ): LyricsResult? = fetchLyricsDetailed(
        query = query,
        enabledSources = enabledSources,
        priorityOrder = priorityOrder,
        preferWordSynced = preferWordSynced,
        forceSource = forceSource,
        onProviderStatus = onProviderStatus,
    ).result

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun fetchLyricsDetailed(
        query: LyricsQuery,
        enabledSources: Set<LyricsSourceId> = LyricsSourceId.entries.toSet(),
        priorityOrder: List<LyricsSourceId> = LyricsSourceId.entries.toList(),
        preferWordSynced: Boolean = true,
        forceSource: LyricsSourceId? = null,
        onProviderStatus: ((LyricsSourceId, LyricsProviderStatus, LyricsResult?) -> Unit)? = null,
    ): LyricsFetchOutcome {
        if (forceSource == null) {
            cacheRead(query.videoId)?.let { cached ->
                if (cached.source in enabledSources && cached.lines.isNotEmpty()) {
                    onProviderStatus?.invoke(cached.source, LyricsProviderStatus.FOUND, cached)
                    return LyricsFetchOutcome(result = cached)
                }
            }
        }

        val cleanedQuery = query.copy(
            title = SyncedLyricsParser.cleanTitleForLyrics(query.title).ifBlank { query.title },
            artist = SyncedLyricsParser.cleanArtistForLyrics(query.artist).ifBlank { query.artist },
            isrc = query.isrc ?: isrcCache[query.videoId],
        )

        val orderedIds = if (forceSource != null) {
            listOf(forceSource)
        } else {
            LyricsSourceId.mergeOrder(priorityOrder).filter { it in enabledSources }
        }
        val nowMs = clockMs()
        var skippedByCircuit = 0
        val activeProviders = orderedIds.mapNotNull { id ->
            val provider = byId[id] ?: return@mapNotNull null
            if (forceSource == null && isCircuitOpen(id, nowMs)) {
                skippedByCircuit++
                onProviderStatus?.invoke(id, LyricsProviderStatus.NOT_FETCHED, null)
                return@mapNotNull null
            }
            provider
        }
        if (activeProviders.isEmpty()) {
            return LyricsFetchOutcome(
                result = null,
                allFailedDueToTransport = skippedByCircuit > 0,
            )
        }

        val sharedDocs = SharedDocuments(documentFetcher)

        // Pre-identify ISRC via BiniLyrics (capped at 2.5s) when enabled & ISRC unknown
        val biniProvider = activeProviders.firstOrNull { it is BiniLyricsProvider } as? BiniLyricsProvider
        val biniHit = if (cleanedQuery.isrc == null && biniProvider != null && forceSource == null) {
            withTimeoutOrNull(IDENTIFY_TIMEOUT_MS) {
                runCatching { biniProvider.identify(cleanedQuery) }.getOrNull()
            }
        } else {
            null
        }
        val resolvedIsrc = cleanedQuery.isrc ?: biniHit?.isrc
        if (!resolvedIsrc.isNullOrBlank()) {
            isrcCache[query.videoId] = resolvedIsrc
        }
        val enrichedQuery = cleanedQuery.copy(isrc = resolvedIsrc)

        var attemptedProviders = 0
        var transportFailures = 0
        var lastTransportError: Throwable? = null

        val chosen = coroutineScope {
            var nonLazyWaveIndex = 0
            val jobs = activeProviders.mapIndexed { priorityIndex, provider ->
                val isLazy = forceSource == null && provider.sourceId == LyricsSourceId.GENIUS
                val launchDelayMs = if (isLazy || forceSource != null || staggerStepMs <= 0L) {
                    0L
                } else {
                    val wave = nonLazyWaveIndex / STAGGER_WAVE_SIZE
                    nonLazyWaveIndex++
                    wave * staggerStepMs
                }
                if (isLazy) {
                    onProviderStatus?.invoke(provider.sourceId, LyricsProviderStatus.NOT_FETCHED, null)
                } else {
                    onProviderStatus?.invoke(provider.sourceId, LyricsProviderStatus.FETCHING, null)
                }
                val start = if (isLazy) CoroutineStart.LAZY else CoroutineStart.DEFAULT
                val deferred = async(ioDispatcher, start = start) {
                    if (launchDelayMs > 0L) delay(launchDelayMs)
                    if (isLazy) {
                        onProviderStatus?.invoke(provider.sourceId, LyricsProviderStatus.FETCHING, null)
                    }
                    val outcome = executeProvider(provider, enrichedQuery, biniHit, sharedDocs)
                    if (outcome.hadTransportFailure) {
                        recordFailure(provider.sourceId)
                    } else {
                        recordSuccess(provider.sourceId)
                    }
                    val validResult = outcome.result?.takeUnless {
                        it.lines.isEmpty() || SyncedLyricsParser.isInstrumentalNotice(it.lines)
                    }
                    onProviderStatus?.invoke(
                        provider.sourceId,
                        if (validResult != null) LyricsProviderStatus.FOUND else LyricsProviderStatus.NOT_FOUND,
                        validResult,
                    )
                    ProviderOutcome(validResult, outcome.hadTransportFailure, outcome.error)
                }
                RunningProvider(provider.sourceId, priorityIndex, isLazy, deferred)
            }

            try {
                val eagerPending = jobs.filter { !it.isLazy }.toMutableList()
                val lazyJobs = jobs.filter { it.isLazy }

                var bestQualifying: RankedResult? = null
                var bestSyncedFallback: RankedResult? = null
                var bestPlainFallback: RankedResult? = null
                var graceDeadlineMs: Long? = null

                while (eagerPending.isNotEmpty()) {
                    val currentWinner = bestQualifying
                    val hasHigherPriorityPending = currentWinner != null &&
                        eagerPending.any { it.priorityIndex < currentWinner.priorityIndex }

                    if (currentWinner != null && !hasHigherPriorityPending) {
                        break
                    }

                    val timeoutMs = if (currentWinner != null && hasHigherPriorityPending) {
                        val deadline = graceDeadlineMs ?: (clockMs() + priorityGraceWindowMs).also {
                            graceDeadlineMs = it
                        }
                        (deadline - clockMs()).coerceAtLeast(0L)
                    } else {
                        null
                    }

                    if (timeoutMs != null && timeoutMs == 0L) {
                        break
                    }

                    val completed: Pair<RunningProvider, ProviderOutcome>? = select {
                        eagerPending.forEach { running ->
                            running.deferred.onAwait { outcome -> running to outcome }
                        }
                        if (timeoutMs != null) {
                            onTimeout(timeoutMs) { null }
                        }
                    }

                    if (completed == null) {
                        // Priority grace window expired: accept the fast qualifying winner immediately.
                        break
                    }

                    val (running, outcome) = completed
                    eagerPending.remove(running)
                    attemptedProviders++
                    if (outcome.hadTransportFailure) {
                        transportFailures++
                        if (outcome.error != null) lastTransportError = outcome.error
                    }
                    val res = outcome.result ?: continue
                    if (res.lines.isEmpty()) continue

                    val isQualifying = res.isWordSynced || (!preferWordSynced && res.isSynced)
                    if (isQualifying) {
                        val existing = bestQualifying
                        if (existing == null || running.priorityIndex < existing.priorityIndex) {
                            bestQualifying = RankedResult(running.priorityIndex, res)
                            if (graceDeadlineMs == null && eagerPending.any { it.priorityIndex < running.priorityIndex }) {
                                graceDeadlineMs = clockMs() + priorityGraceWindowMs
                            }
                        }
                    } else if (res.isSynced) {
                        val existing = bestSyncedFallback
                        if (existing == null || running.priorityIndex < existing.priorityIndex) {
                            bestSyncedFallback = RankedResult(running.priorityIndex, res)
                        }
                    } else {
                        val existing = bestPlainFallback
                        if (existing == null || running.priorityIndex < existing.priorityIndex) {
                            bestPlainFallback = RankedResult(running.priorityIndex, res)
                        }
                    }
                }

                val eagerResult = bestQualifying?.result
                    ?: bestSyncedFallback?.result
                    ?: bestPlainFallback?.result

                if (eagerResult != null) {
                    eagerResult
                } else {
                    var lazyWinner: LyricsResult? = null
                    for (lazy in lazyJobs) {
                        val outcome = lazy.deferred.await()
                        attemptedProviders++
                        if (outcome.hadTransportFailure) {
                            transportFailures++
                            if (outcome.error != null) lastTransportError = outcome.error
                        }
                        val res = outcome.result
                        if (res != null && res.lines.isNotEmpty()) {
                            lazyWinner = res
                            break
                        }
                    }
                    lazyWinner
                }
            } finally {
                jobs.forEach { running ->
                    val wasActive = running.deferred.isActive
                    if (!running.deferred.isCompleted) {
                        running.deferred.cancel()
                        if (wasActive) {
                            onProviderStatus?.invoke(running.sourceId, LyricsProviderStatus.NOT_FETCHED, null)
                        }
                    }
                }
            }
        }

        if (chosen != null) {
            runCatching { cacheWrite(query.videoId, chosen) }
            return LyricsFetchOutcome(result = chosen, allFailedDueToTransport = false)
        }
        val allTransportFailed = (attemptedProviders > 0 && transportFailures == attemptedProviders) ||
            (attemptedProviders == 0 && skippedByCircuit > 0)
        return LyricsFetchOutcome(
            result = null,
            allFailedDueToTransport = allTransportFailed,
            lastError = if (allTransportFailed) lastTransportError else null,
        )
    }

    private suspend fun executeProvider(
        provider: LyricsProvider,
        query: LyricsQuery,
        biniHit: BiniLyricsProvider.Hit?,
        sharedDocs: SharedDocuments,
    ): ProviderOutcome = try {
        val result = withTimeout(providerTimeoutMs) {
            when (provider) {
                is LrcRedProvider -> provider.fetchWithShared(query, sharedDocs)
                is BiniLyricsProvider -> provider.fetchForHit(query, biniHit, sharedDocs)
                else -> provider.fetch(query)
            }
        }
        ProviderOutcome(result = result, hadTransportFailure = false)
    } catch (ce: CancellationException) {
        if (ce is kotlinx.coroutines.TimeoutCancellationException) {
            ProviderOutcome(result = null, hadTransportFailure = true, error = ce)
        } else {
            throw ce
        }
    } catch (err: Throwable) {
        ProviderOutcome(result = null, hadTransportFailure = true, error = err)
    }

    internal fun isCircuitOpen(sourceId: LyricsSourceId, nowMs: Long = clockMs()): Boolean {
        val health = providerHealth[sourceId] ?: return false
        return health.openUntilMs > nowMs
    }

    private fun recordFailure(sourceId: LyricsSourceId) {
        val now = clockMs()
        providerHealth.compute(sourceId) { _, prev ->
            val failures = (prev?.consecutiveFailures ?: 0) + 1
            if (failures >= CIRCUIT_FAILURE_THRESHOLD) {
                val shift = (failures - CIRCUIT_FAILURE_THRESHOLD).coerceAtMost(4)
                val backoffMs = (CIRCUIT_BASE_BACKOFF_MS shl shift).coerceAtMost(CIRCUIT_MAX_BACKOFF_MS)
                ProviderHealth(consecutiveFailures = failures, openUntilMs = now + backoffMs)
            } else {
                ProviderHealth(consecutiveFailures = failures, openUntilMs = 0L)
            }
        }
    }

    private fun recordSuccess(sourceId: LyricsSourceId) {
        providerHealth.remove(sourceId)
    }

    /**
     * Fetches a single provider on demand (used when tapping a `NOT_FETCHED` or `NOT_FOUND`
     * provider row inside `LyricsProviderSheet`).
     */
    suspend fun fetchSingleProvider(
        query: LyricsQuery,
        source: LyricsSourceId,
    ): LyricsResult? = fetchLyrics(
        query = query,
        enabledSources = setOf(source),
        priorityOrder = listOf(source),
        preferWordSynced = false,
        forceSource = source,
    )

    suspend fun persistSelection(videoId: String, result: LyricsResult) {
        runCatching { cacheWrite(videoId, result) }
    }

    suspend fun saveOffset(videoId: String, offsetMs: Long) {
        runCatching { offsetWrite(videoId, offsetMs) }
    }

    companion object {
        private const val PROVIDER_TIMEOUT_MS = 10_000L
        private const val IDENTIFY_TIMEOUT_MS = 2_500L
        private const val ISRC_CACHE_SIZE = 100
        internal const val DEFAULT_PRIORITY_GRACE_WINDOW_MS = 800L
        internal const val DEFAULT_STAGGER_STEP_MS = 150L
        private const val STAGGER_WAVE_SIZE = 3
        internal const val CIRCUIT_FAILURE_THRESHOLD = 3
        internal const val CIRCUIT_BASE_BACKOFF_MS = 30_000L
        internal const val CIRCUIT_MAX_BACKOFF_MS = 5 * 60_000L
    }
}
