package com.music.musica.data.download

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import com.music.musica.core.database.DownloadEntity
import com.music.musica.core.model.DownloadState
import com.music.musica.core.model.Song
import com.music.musica.data.stream.PlayabilityStatusParser
import com.music.musica.data.stream.StreamError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

object DownloadFailureReason {
    const val INSUFFICIENT_STORAGE = "INSUFFICIENT_STORAGE"
    const val NO_NETWORK = "NO_NETWORK"
    const val UNAVAILABLE = "UNAVAILABLE"
    const val CORRUPT_FILE = "CORRUPT_FILE"
    const val INTERRUPTED = "INTERRUPTED"
}

internal data class DownloadSnapshot(
    val videoId: String,
    val media3State: Int,
    val percentDownloaded: Float,
    val contentLength: Long,
    val bytesDownloaded: Long,
    val failureReason: String? = null,
)

internal interface DownloadStorePort {
    suspend fun upsertSongMetadata(song: Song)
    suspend fun get(videoId: String): DownloadEntity?
    suspend fun upsert(entity: DownloadEntity)
    suspend fun delete(videoId: String)
    suspend fun getCompletedIds(): List<String>
    suspend fun getIncompleteIds(): List<String>
    suspend fun getFailedDownloads(): List<Pair<Song, DownloadEntity>>
    suspend fun getAllTrackedIds(): List<String> = getCompletedIds() + getIncompleteIds()
}

internal interface DownloadCachePort {
    fun hasCachedBytes(videoId: String): Boolean
    fun isDownloadCompleted(videoId: String): Boolean
    fun markCompleted(videoId: String)
    fun unmarkCompleted(videoId: String)
    fun removeDownload(videoId: String)
    fun syncCompletedIds(ids: Collection<String>)
    fun invalidateStream(videoId: String)
    fun availableStorageBytes(): Long = Long.MAX_VALUE
    fun reclaimOrphanKeys(retainedIds: Set<String>): Int = 0
}

internal interface DownloadDispatcherPort {
    fun sendAddDownload(videoId: String)
    fun sendRemoveDownload(videoId: String)
}

/**
 * Pure, testable epoch-guarded state machine coordinating Room download rows, offline cache
 * markers, and Media3 download commands without coupling to Android Context or DownloadManager.
 */
@OptIn(UnstableApi::class)
internal class DownloadStateEngine(
    private val ioScope: CoroutineScope,
    private val dispatchScope: CoroutineScope,
    private val store: DownloadStorePort,
    private val cache: DownloadCachePort,
    private val dispatcher: DownloadDispatcherPort,
    private val qualityKbpsProvider: () -> Int = { 256 },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val minFreeStorageBytes: Long = DEFAULT_MIN_FREE_STORAGE_BYTES,
    private val onWarn: (String) -> Unit = { msg -> Log.w(TAG, msg) },
) {
    private val collectionMeta = ConcurrentHashMap<String, Pair<String?, String?>>()
    private val epochSeq = AtomicLong(0L)
    private val activeDownloadEpoch = ConcurrentHashMap<String, Long>()
    private val corruptRemovalPending = ConcurrentHashMap.newKeySet<String>()

    fun recordCollectionMeta(videoId: String, collectionId: String?, collectionTitle: String?) {
        if (!collectionId.isNullOrBlank()) {
            collectionMeta[videoId] = collectionId to collectionTitle
        }
    }

    fun hasActiveEpoch(videoId: String): Boolean = activeDownloadEpoch.containsKey(videoId)

    fun enqueue(
        song: Song,
        collectionId: String?,
        collectionTitle: String?,
        forceRequeue: Boolean,
    ) {
        corruptRemovalPending.remove(song.videoId)
        val enqueueEpoch = epochSeq.incrementAndGet()
        activeDownloadEpoch[song.videoId] = enqueueEpoch
        recordCollectionMeta(song.videoId, collectionId, collectionTitle)

        ioScope.launch {
            runCatching {
                if (activeDownloadEpoch[song.videoId] != enqueueEpoch) return@launch
                store.upsertSongMetadata(song)
                val existing = store.get(song.videoId)
                val resolvedColId = collectionId ?: existing?.collectionId ?: collectionMeta[song.videoId]?.first
                val resolvedColTitle = collectionTitle ?: existing?.collectionTitle ?: collectionMeta[song.videoId]?.second
                recordCollectionMeta(song.videoId, resolvedColId, resolvedColTitle)

                if (!forceRequeue && existing != null) {
                    val alreadyCompleted = existing.downloadState == DownloadState.COMPLETED &&
                        cache.isDownloadCompleted(song.videoId)
                    val alreadyActive = existing.downloadState == DownloadState.QUEUED ||
                        existing.downloadState == DownloadState.DOWNLOADING
                    if (alreadyCompleted || alreadyActive) {
                        if (existing.collectionId.isNullOrBlank() && !resolvedColId.isNullOrBlank()) {
                            store.upsert(
                                existing.copy(
                                    collectionId = resolvedColId,
                                    collectionTitle = resolvedColTitle,
                                ),
                            )
                        }
                        if (alreadyCompleted) {
                            activeDownloadEpoch.remove(song.videoId, enqueueEpoch)
                            collectionMeta.remove(song.videoId)
                        }
                        return@launch
                    }
                }

                val preservedProgress = if (forceRequeue) {
                    existing?.progressPercent?.coerceIn(0, 99) ?: 0
                } else {
                    0
                }

                val availableBytes = cache.availableStorageBytes()
                if (availableBytes in 0L until minFreeStorageBytes) {
                    if (activeDownloadEpoch[song.videoId] != enqueueEpoch) return@launch
                    activeDownloadEpoch.remove(song.videoId, enqueueEpoch)
                    collectionMeta.remove(song.videoId)
                    onWarn("Skipping download ${song.videoId}: insufficient storage (${availableBytes / (1024 * 1024)} MB free)")
                    store.upsert(
                        DownloadEntity(
                            videoId = song.videoId,
                            status = DownloadState.FAILED.name,
                            progressPercent = preservedProgress,
                            fileSizeBytes = existing?.fileSizeBytes ?: 0L,
                            qualityKbps = existing?.qualityKbps ?: qualityKbpsProvider().coerceAtMost(320),
                            updatedAtMs = clockMs(),
                            collectionId = resolvedColId,
                            collectionTitle = resolvedColTitle,
                            failureReason = DownloadFailureReason.INSUFFICIENT_STORAGE,
                        ),
                    )
                    return@launch
                }

                if (activeDownloadEpoch[song.videoId] != enqueueEpoch) return@launch
                store.upsert(
                    DownloadEntity(
                        videoId = song.videoId,
                        status = DownloadState.QUEUED.name,
                        progressPercent = preservedProgress,
                        fileSizeBytes = existing?.fileSizeBytes ?: 0L,
                        qualityKbps = qualityKbpsProvider().coerceAtMost(320),
                        updatedAtMs = clockMs(),
                        collectionId = resolvedColId,
                        collectionTitle = resolvedColTitle,
                        failureReason = null,
                    ),
                )

                dispatchScope.launch {
                    if (activeDownloadEpoch[song.videoId] != enqueueEpoch) return@launch
                    dispatcher.sendAddDownload(song.videoId)
                }
            }.onFailure { err ->
                activeDownloadEpoch.remove(song.videoId, enqueueEpoch)
                onWarn("Failed to queue download ${song.videoId}: ${err.message}")
            }
        }
    }

    fun retry(song: Song) {
        val retryEpoch = epochSeq.incrementAndGet()
        activeDownloadEpoch[song.videoId] = retryEpoch
        ioScope.launch {
            if (activeDownloadEpoch[song.videoId] != retryEpoch) return@launch
            val existing = runCatching { store.get(song.videoId) }.getOrNull()
            val colId = existing?.collectionId ?: collectionMeta[song.videoId]?.first
            val colTitle = existing?.collectionTitle ?: collectionMeta[song.videoId]?.second
            // Invalidate expired stream URL and ensure track isn't marked completed,
            // while preserving partial cached bytes in downloadCache so Media3 resumes.
            cache.invalidateStream(song.videoId)
            cache.unmarkCompleted(song.videoId)
            // Media3's mergeRequest resets STATE_FAILED -> STATE_QUEUED without a racy remove callback.
            enqueue(song, colId, colTitle, forceRequeue = true)
        }
    }

    fun markCorrupt(videoId: String, reason: String = DownloadFailureReason.CORRUPT_FILE) {
        activeDownloadEpoch.remove(videoId)
        corruptRemovalPending.add(videoId)
        cache.removeDownload(videoId)
        // Keep Media3 exoplayer_internal.db in sync so the corrupt track does not remain STATE_COMPLETED.
        dispatchScope.launch {
            dispatcher.sendRemoveDownload(videoId)
        }
        ioScope.launch {
            runCatching {
                val existing = store.get(videoId) ?: return@launch
                store.upsert(
                    existing.copy(
                        status = DownloadState.FAILED.name,
                        progressPercent = 0,
                        updatedAtMs = clockMs(),
                        failureReason = reason,
                    ),
                )
            }.onFailure { err ->
                onWarn("Failed to mark download $videoId corrupt: ${err.message}")
            }
        }
    }

    fun retryRetryableFailures() {
        ioScope.launch {
            val failed = runCatching { store.getFailedDownloads() }.getOrElse { err ->
                onWarn("Failed to inspect failed downloads for recovery: ${err.message}")
                return@launch
            }
            failed.forEach { (song, entity) ->
                if (isAutoRetryable(entity.failureReason)) {
                    retry(song)
                }
            }
        }
    }

    fun remove(videoId: String) {
        corruptRemovalPending.remove(videoId)
        activeDownloadEpoch.remove(videoId)
        collectionMeta.remove(videoId)
        dispatchScope.launch {
            dispatcher.sendRemoveDownload(videoId)
        }
        ioScope.launch {
            if (activeDownloadEpoch.containsKey(videoId)) return@launch
            cache.removeDownload(videoId)
            runCatching { store.delete(videoId) }
                .onFailure { err -> onWarn("Failed to delete download $videoId: ${err.message}") }
        }
    }

    fun onDownloadRemoved(videoId: String) {
        // Consume the Media3 removal callback triggered by markCorrupt without deleting the FAILED row.
        if (corruptRemovalPending.remove(videoId)) return
        if (activeDownloadEpoch.containsKey(videoId)) return
        collectionMeta.remove(videoId)
        cache.unmarkCompleted(videoId)
        ioScope.launch {
            if (activeDownloadEpoch.containsKey(videoId)) return@launch
            cache.removeDownload(videoId)
            runCatching { store.delete(videoId) }
                .onFailure { err -> onWarn("Failed to delete removed download row $videoId: ${err.message}") }
        }
    }

    fun reconcile(
        currentDownloads: List<DownloadSnapshot>,
        indexedDownloads: List<DownloadSnapshot> = emptyList(),
    ) {
        val activeIds = HashSet<String>()
        currentDownloads.forEach { dl ->
            activeIds.add(dl.videoId)
            activeDownloadEpoch.putIfAbsent(dl.videoId, epochSeq.incrementAndGet())
            mirrorDownloadState(dl)
        }
        val indexedById = HashMap<String, DownloadSnapshot>(indexedDownloads.size)
        indexedDownloads.forEach { dl -> indexedById[dl.videoId] = dl }

        ioScope.launch {
            runCatching {
                val incomplete = store.getIncompleteIds()
                val candidates = incomplete.filter { it !in activeIds && !activeDownloadEpoch.containsKey(it) }
                if (candidates.isNotEmpty()) {
                    candidates.forEach { id ->
                        val indexed = indexedById[id]
                        val existing = store.get(id)
                        when (indexed?.let { mapMedia3State(it.media3State) }) {
                            DownloadState.COMPLETED -> {
                                if (cache.hasCachedBytes(id)) {
                                    cache.markCompleted(id)
                                    if (existing != null) {
                                        val sizeBytes = when {
                                            indexed.contentLength > 0L -> indexed.contentLength
                                            indexed.bytesDownloaded > 0L -> indexed.bytesDownloaded
                                            else -> existing.fileSizeBytes
                                        }
                                        store.upsert(
                                            existing.copy(
                                                status = DownloadState.COMPLETED.name,
                                                progressPercent = 100,
                                                fileSizeBytes = sizeBytes,
                                                updatedAtMs = clockMs(),
                                                failureReason = null,
                                            ),
                                        )
                                    }
                                } else {
                                    cache.removeDownload(id)
                                    if (existing != null) {
                                        store.upsert(
                                            existing.copy(
                                                status = DownloadState.FAILED.name,
                                                progressPercent = 0,
                                                failureReason = existing.failureReason ?: DownloadFailureReason.INTERRUPTED,
                                            ),
                                        )
                                    }
                                }
                            }
                            DownloadState.FAILED -> {
                                // Preserve partial bytes in downloadCache so retry can resume cleanly.
                                cache.unmarkCompleted(id)
                                if (existing != null) {
                                    val pct = if (indexed.percentDownloaded > 0f) {
                                        indexed.percentDownloaded.roundToInt().coerceIn(0, 99)
                                    } else {
                                        existing.progressPercent.coerceIn(0, 99)
                                    }
                                    store.upsert(
                                        existing.copy(
                                            status = DownloadState.FAILED.name,
                                            progressPercent = pct,
                                            updatedAtMs = clockMs(),
                                            failureReason = indexed.failureReason ?: existing.failureReason ?: DownloadFailureReason.INTERRUPTED,
                                        ),
                                    )
                                }
                            }
                            else -> {
                                cache.removeDownload(id)
                                if (existing != null) {
                                    store.upsert(
                                        existing.copy(
                                            status = DownloadState.FAILED.name,
                                            progressPercent = 0,
                                            failureReason = existing.failureReason ?: DownloadFailureReason.INTERRUPTED,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
                val completed = store.getCompletedIds()
                val validCompleted = mutableListOf<String>()
                completed.forEach { id ->
                    if (cache.hasCachedBytes(id)) {
                        validCompleted += id
                    } else {
                        onWarn("Pruning stale completed download row $id with missing cached bytes")
                        activeDownloadEpoch.remove(id)
                        collectionMeta.remove(id)
                        cache.removeDownload(id)
                        store.delete(id)
                    }
                }
                cache.syncCompletedIds(validCompleted)
                val trackedIds = HashSet<String>(activeIds.size + validCompleted.size + activeDownloadEpoch.size).apply {
                    addAll(activeIds)
                    addAll(activeDownloadEpoch.keys)
                    addAll(store.getAllTrackedIds())
                }
                cache.reclaimOrphanKeys(trackedIds)
            }.onFailure { err ->
                onWarn("Failed to reconcile orphaned downloads: ${err.message}")
            }
        }
    }

    fun mirrorDownloadState(snapshot: DownloadSnapshot) {
        val videoId = snapshot.videoId
        val state = mapMedia3State(snapshot.media3State)
        val pct = when (state) {
            DownloadState.COMPLETED -> 100
            DownloadState.DOWNLOADING -> {
                val raw = snapshot.percentDownloaded
                if (raw >= 0f) raw.roundToInt().coerceIn(0, 99) else 0
            }
            DownloadState.FAILED -> {
                val raw = snapshot.percentDownloaded
                if (raw > 0f) raw.roundToInt().coerceIn(0, 99) else -1
            }
            else -> 0
        }
        val sizeBytes = when {
            snapshot.contentLength > 0L -> snapshot.contentLength
            snapshot.bytesDownloaded > 0L -> snapshot.bytesDownloaded
            else -> 0L
        }

        val observedEpoch = activeDownloadEpoch[videoId] ?: return

        when (state) {
            DownloadState.QUEUED,
            DownloadState.DOWNLOADING,
            -> Unit
            DownloadState.COMPLETED -> cache.markCompleted(videoId)
            DownloadState.FAILED -> cache.unmarkCompleted(videoId)
            DownloadState.NOT_DOWNLOADED -> {
                activeDownloadEpoch.remove(videoId, observedEpoch)
                collectionMeta.remove(videoId)
                cache.unmarkCompleted(videoId)
                ioScope.launch {
                    if (!activeDownloadEpoch.containsKey(videoId)) {
                        cache.removeDownload(videoId)
                    }
                }
                return
            }
        }

        ioScope.launch {
            runCatching {
                if (activeDownloadEpoch[videoId] != observedEpoch) return@launch
                val existing = store.get(videoId)
                // Never regress a COMPLETED track back to QUEUED/DOWNLOADING from a late progress tick
                if (existing?.downloadState == DownloadState.COMPLETED &&
                    (state == DownloadState.QUEUED || state == DownloadState.DOWNLOADING)
                ) {
                    return@launch
                }
                val meta = collectionMeta[videoId]
                val resolvedPct = if (pct >= 0) pct else (existing?.progressPercent?.coerceIn(0, 99) ?: 0)
                val resolvedSize = if (sizeBytes > 0L) sizeBytes else existing?.fileSizeBytes ?: 0L
                val resolvedFailureReason = if (state == DownloadState.FAILED) {
                    snapshot.failureReason ?: existing?.failureReason
                } else {
                    null
                }
                // Skip no-op progress ticks so Room does not invalidate all download observers every 700ms.
                val unchangedInFlight = existing != null &&
                    (state == DownloadState.QUEUED || state == DownloadState.DOWNLOADING) &&
                    existing.status == state.name &&
                    existing.progressPercent == resolvedPct &&
                    existing.fileSizeBytes == resolvedSize &&
                    existing.failureReason == resolvedFailureReason
                if (!unchangedInFlight) {
                    store.upsert(
                        DownloadEntity(
                            videoId = videoId,
                            status = state.name,
                            progressPercent = resolvedPct,
                            fileSizeBytes = resolvedSize,
                            qualityKbps = existing?.qualityKbps ?: qualityKbpsProvider().coerceAtMost(320),
                            updatedAtMs = if (state == DownloadState.COMPLETED || state == DownloadState.FAILED) {
                                clockMs()
                            } else {
                                existing?.updatedAtMs ?: clockMs()
                            },
                            collectionId = existing?.collectionId ?: meta?.first,
                            collectionTitle = existing?.collectionTitle ?: meta?.second,
                            failureReason = resolvedFailureReason,
                        ),
                    )
                }
                if (state == DownloadState.COMPLETED || state == DownloadState.FAILED) {
                    activeDownloadEpoch.remove(videoId, observedEpoch)
                    collectionMeta.remove(videoId)
                }
            }.onFailure { err ->
                if (state == DownloadState.COMPLETED || state == DownloadState.FAILED) {
                    activeDownloadEpoch.remove(videoId, observedEpoch)
                    collectionMeta.remove(videoId)
                }
                onWarn("Failed to mirror download state for $videoId: ${err.message}")
            }
        }
    }

    companion object {
        private const val TAG = "MusicaDownloads"
        internal const val DEFAULT_MIN_FREE_STORAGE_BYTES = 100L * 1024L * 1024L

        internal fun mapMedia3State(media3State: Int): DownloadState = when (media3State) {
            Download.STATE_QUEUED -> DownloadState.QUEUED
            Download.STATE_DOWNLOADING, Download.STATE_RESTARTING -> DownloadState.DOWNLOADING
            Download.STATE_COMPLETED -> DownloadState.COMPLETED
            Download.STATE_FAILED, Download.STATE_STOPPED -> DownloadState.FAILED
            else -> DownloadState.NOT_DOWNLOADED
        }

        internal fun classifyFailureReason(error: Throwable?): String? {
            if (error == null) return null
            var cur: Throwable? = error
            var depth = 0
            while (cur != null && depth < 10) {
                val msg = cur.message.orEmpty()
                if (msg.contains("ENOSPC", ignoreCase = true) ||
                    msg.contains("no space left", ignoreCase = true) ||
                    msg.contains("not enough space", ignoreCase = true)
                ) {
                    return DownloadFailureReason.INSUFFICIENT_STORAGE
                }
                if (cur is UnknownHostException ||
                    cur is ConnectException ||
                    cur is SocketTimeoutException ||
                    cur is NoRouteToHostException
                ) {
                    return DownloadFailureReason.NO_NETWORK
                }
                cur = cur.cause
                depth++
            }
            val streamErr = PlayabilityStatusParser.findStreamError(error)
            if (streamErr != null) {
                return when {
                    streamErr.isPermanent -> DownloadFailureReason.UNAVAILABLE
                    streamErr is StreamError.Network -> DownloadFailureReason.NO_NETWORK
                    else -> null
                }
            }
            return error.message
                ?.replace('\n', ' ')
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.take(80)
        }

        internal fun isAutoRetryable(reason: String?): Boolean = when (reason) {
            DownloadFailureReason.INSUFFICIENT_STORAGE,
            DownloadFailureReason.UNAVAILABLE,
            DownloadFailureReason.CORRUPT_FILE,
            -> false
            else -> true
        }
    }
}
