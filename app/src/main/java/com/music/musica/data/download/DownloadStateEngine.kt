package com.music.musica.data.download

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import com.music.musica.core.database.DownloadEntity
import com.music.musica.core.model.DownloadState
import com.music.musica.core.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

internal data class DownloadSnapshot(
    val videoId: String,
    val media3State: Int,
    val percentDownloaded: Float,
    val contentLength: Long,
    val bytesDownloaded: Long,
)

internal interface DownloadStorePort {
    suspend fun upsertSongMetadata(song: Song)
    suspend fun get(videoId: String): DownloadEntity?
    suspend fun upsert(entity: DownloadEntity)
    suspend fun delete(videoId: String)
    suspend fun getCompletedIds(): List<String>
    suspend fun getIncompleteIds(): List<String>
}

internal interface DownloadCachePort {
    fun isDownloadCompleted(videoId: String): Boolean
    fun markCompleted(videoId: String)
    fun unmarkCompleted(videoId: String)
    fun removeDownload(videoId: String)
    fun syncCompletedIds(ids: Collection<String>)
    fun invalidateStream(videoId: String)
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
    private val onWarn: (String) -> Unit = { msg -> Log.w(TAG, msg) },
) {
    private val collectionMeta = ConcurrentHashMap<String, Pair<String?, String?>>()
    private val epochSeq = AtomicLong(0L)
    private val activeDownloadEpoch = ConcurrentHashMap<String, Long>()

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
                        return@launch
                    }
                }

                store.upsert(
                    DownloadEntity(
                        videoId = song.videoId,
                        status = DownloadState.QUEUED.name,
                        progressPercent = 0,
                        qualityKbps = qualityKbpsProvider().coerceAtMost(320),
                        updatedAtMs = clockMs(),
                        collectionId = resolvedColId,
                        collectionTitle = resolvedColTitle,
                    ),
                )

                dispatchScope.launch {
                    if (activeDownloadEpoch[song.videoId] != enqueueEpoch) return@launch
                    dispatcher.sendAddDownload(song.videoId)
                }
            }.onFailure { err ->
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
            cache.invalidateStream(song.videoId)
            cache.removeDownload(song.videoId)
            // Media3's mergeRequest resets STATE_FAILED -> STATE_QUEUED without a racy remove callback.
            enqueue(song, colId, colTitle, forceRequeue = true)
        }
    }

    fun remove(videoId: String) {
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
        if (activeDownloadEpoch.containsKey(videoId)) return
        collectionMeta.remove(videoId)
        cache.removeDownload(videoId)
        ioScope.launch {
            if (activeDownloadEpoch.containsKey(videoId)) return@launch
            runCatching { store.delete(videoId) }
                .onFailure { err -> onWarn("Failed to delete removed download row $videoId: ${err.message}") }
        }
    }

    fun reconcile(currentDownloads: List<DownloadSnapshot>) {
        val activeIds = HashSet<String>()
        currentDownloads.forEach { dl ->
            activeIds.add(dl.videoId)
            activeDownloadEpoch.putIfAbsent(dl.videoId, epochSeq.incrementAndGet())
            mirrorDownloadState(dl)
        }
        ioScope.launch {
            runCatching {
                val incomplete = store.getIncompleteIds()
                val orphaned = incomplete.filter { it !in activeIds }
                if (orphaned.isNotEmpty()) {
                    orphaned.forEach { id ->
                        cache.removeDownload(id)
                        val existing = store.get(id)
                        if (existing != null) {
                            store.upsert(
                                existing.copy(
                                    status = DownloadState.FAILED.name,
                                    progressPercent = 0,
                                ),
                            )
                        }
                    }
                }
                cache.syncCompletedIds(store.getCompletedIds())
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
                cache.removeDownload(videoId)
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
                store.upsert(
                    DownloadEntity(
                        videoId = videoId,
                        status = state.name,
                        progressPercent = pct,
                        fileSizeBytes = if (sizeBytes > 0L) sizeBytes else existing?.fileSizeBytes ?: 0L,
                        qualityKbps = existing?.qualityKbps ?: qualityKbpsProvider().coerceAtMost(320),
                        updatedAtMs = if (state == DownloadState.COMPLETED) {
                            clockMs()
                        } else {
                            existing?.updatedAtMs ?: clockMs()
                        },
                        collectionId = existing?.collectionId ?: meta?.first,
                        collectionTitle = existing?.collectionTitle ?: meta?.second,
                    ),
                )
            }.onFailure { err ->
                onWarn("Failed to mirror download state for $videoId: ${err.message}")
            }
        }
    }

    companion object {
        private const val TAG = "MusicaDownloads"

        internal fun mapMedia3State(media3State: Int): DownloadState = when (media3State) {
            Download.STATE_QUEUED -> DownloadState.QUEUED
            Download.STATE_DOWNLOADING, Download.STATE_RESTARTING -> DownloadState.DOWNLOADING
            Download.STATE_COMPLETED -> DownloadState.COMPLETED
            Download.STATE_FAILED, Download.STATE_STOPPED -> DownloadState.FAILED
            else -> DownloadState.NOT_DOWNLOADED
        }
    }
}
