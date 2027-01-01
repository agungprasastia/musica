package com.music.musica.data.download

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import com.music.musica.core.database.DownloadEntity
import com.music.musica.core.database.MusicaDatabase
import com.music.musica.core.model.DownloadState
import com.music.musica.core.model.Song
import com.music.musica.data.repository.LibraryRepository
import com.music.musica.data.stream.StreamResolver
import com.music.musica.playback.MusicaPlaybackService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class DownloadedTrackItem(
    val song: Song,
    val state: DownloadState,
    val progressPercent: Int,
    val fileSizeBytes: Long,
    val collectionId: String? = null,
    val collectionTitle: String? = null,
    val failureReason: String? = null,
)

/**
 * Coordinates durable foreground offline downloads through Media3's [MusicaDownloadService]
 * and [DownloadManager], mirroring live state transitions and byte progress into Room via
 * [DownloadStateEngine].
 */
@OptIn(UnstableApi::class, ExperimentalCoroutinesApi::class)
class DownloadRepository(
    private val appContext: Context,
    private val db: MusicaDatabase,
    private val libraryRepository: LibraryRepository,
    private val streamResolver: StreamResolver,
    private val cacheProvider: AudioCacheProvider,
    private val downloadManagerProvider: () -> DownloadManager,
    private val downloadQualityKbpsProvider: () -> Int = { 256 },
) {
    // Single-threaded serialized DB dispatcher guarantees monotonic state transitions in Room
    // (a delayed 98% ticker write can never regress a COMPLETED download or resurrect a deleted row).
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var managerAttached = false
    private var progressTickerJob: Job? = null
    private val _verifiedDownloadedIds = MutableStateFlow<Set<String>>(emptySet())

    private val engine = DownloadStateEngine(
        ioScope = scope,
        dispatchScope = mainScope,
        store = object : DownloadStorePort {
            override suspend fun upsertSongMetadata(song: Song) = libraryRepository.upsertSongMetadata(song)
            override suspend fun get(videoId: String): DownloadEntity? = db.downloadDao().get(videoId)
            override suspend fun upsert(entity: DownloadEntity) = db.downloadDao().upsert(entity)
            override suspend fun delete(videoId: String) = db.downloadDao().delete(videoId)
            override suspend fun getCompletedIds(): List<String> = db.downloadDao().getCompletedIds()
            override suspend fun getIncompleteIds(): List<String> = db.downloadDao().getIncompleteIds()
            override suspend fun getFailedDownloads(): List<Pair<Song, DownloadEntity>> =
                db.downloadDao().getFailedDownloads().mapNotNull { row ->
                    val song = row.song?.toSong() ?: return@mapNotNull null
                    song to row.download
                }
            override suspend fun getAllTrackedIds(): List<String> = db.downloadDao().getAllIds()
        },
        cache = object : DownloadCachePort {
            override fun hasCachedBytes(videoId: String): Boolean = cacheProvider.hasCachedDownloadBytes(videoId)
            override fun isDownloadCompleted(videoId: String): Boolean = cacheProvider.isDownloadCompletedVerified(videoId)
            override fun markCompleted(videoId: String) = cacheProvider.markCompleted(videoId)
            override fun unmarkCompleted(videoId: String) = cacheProvider.unmarkCompleted(videoId)
            override fun removeDownload(videoId: String) = cacheProvider.removeDownload(videoId)
            override fun syncCompletedIds(ids: Collection<String>) = cacheProvider.syncCompletedIds(ids)
            override fun invalidateStream(videoId: String) = streamResolver.invalidate(videoId)
            override fun availableStorageBytes(): Long = cacheProvider.availableDownloadStorageBytes()
            override fun reclaimOrphanKeys(retainedIds: Set<String>): Int = cacheProvider.reclaimOrphanDownloadKeys(retainedIds)
        },
        dispatcher = object : DownloadDispatcherPort {
            private fun dispatchWithWarmDownloadCache(action: (DownloadManager?) -> Unit) {
                if (indexReady.isCompleted) {
                    action(attachDownloadManagerIfNeeded())
                } else {
                    scope.launch {
                        runCatching { cacheProvider.downloadCache }
                        mainScope.launch {
                            action(attachDownloadManagerIfNeeded())
                        }
                    }
                }
            }

            override fun sendAddDownload(videoId: String) {
                val request = DownloadRequest.Builder(
                    videoId,
                    "${MusicaPlaybackService.MUSICA_SCHEME}://track/$videoId".toUri(),
                )
                    .setCustomCacheKey(videoId)
                    .build()
                dispatchWithWarmDownloadCache { manager ->
                    if (MusicaDownloadService.isDataSyncTimedOut()) {
                        Log.w(TAG, "Skipping FGS download start for $videoId because dataSync quota is timed out")
                        manager?.addDownload(request)
                        manager?.resumeDownloads()
                        return@dispatchWithWarmDownloadCache
                    }
                    // Start as foreground service so Android 12+ background start restrictions do not
                    // reject user-initiated downloads/retries; fall back gracefully if backgrounded.
                    runCatching {
                        DownloadService.sendAddDownload(
                            appContext,
                            MusicaDownloadService::class.java,
                            request,
                            /* foreground = */ true,
                        )
                    }.onSuccess {
                        if (manager?.downloadsPaused == true) {
                            runCatching { manager.resumeDownloads() }
                        }
                    }.onFailure { err ->
                        Log.w(TAG, "Foreground service add fallback for $videoId: ${err.message}")
                        manager?.addDownload(request)
                        manager?.resumeDownloads()
                    }
                }
            }

            override fun sendRemoveDownload(videoId: String) {
                dispatchWithWarmDownloadCache { manager ->
                    runCatching {
                        DownloadService.sendRemoveDownload(
                            appContext,
                            MusicaDownloadService::class.java,
                            videoId,
                            /* foreground = */ false,
                        )
                    }.onFailure {
                        manager?.removeDownload(videoId)
                    }
                }
            }
        },
        qualityKbpsProvider = downloadQualityKbpsProvider,
    )

    val downloads: Flow<List<DownloadedTrackItem>> = db.downloadDao().observeDownloads().map { rows ->
        rows.mapNotNull { row ->
            val song = row.song?.toSong() ?: return@mapNotNull null
            DownloadedTrackItem(
                song = song,
                state = row.download.downloadState,
                progressPercent = row.download.progressPercent,
                fileSizeBytes = row.download.fileSizeBytes,
                collectionId = row.download.collectionId,
                collectionTitle = row.download.collectionTitle,
                failureReason = row.download.failureReason,
            )
        }
    }.flowOn(Dispatchers.Default)

    /** Pure hot flow backed by a single IO-thread verifier (no per-collector disk stat() or side effects). */
    val downloadedIds: Flow<Set<String>> = _verifiedDownloadedIds.asStateFlow()

    private val downloadListener = object : DownloadManager.Listener {
        override fun onInitialized(downloadManager: DownloadManager) {
            reconcileFromManager(downloadManager)
            ensureProgressTicker(downloadManager)
        }

        override fun onDownloadChanged(
            downloadManager: DownloadManager,
            download: Download,
            finalException: Exception?,
        ) {
            if (finalException != null) {
                Log.w(TAG, "Download error for ${download.request.id}: ${finalException.message}")
            }
            val reason = DownloadStateEngine.classifyFailureReason(finalException)
            engine.mirrorDownloadState(download.toSnapshot(reason))
            ensureProgressTicker(downloadManager)
        }

        override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) {
            engine.onDownloadRemoved(download.request.id)
            ensureProgressTicker(downloadManager)
        }
    }

    private val indexReady = CompletableDeferred<Unit>()

    /** Suspends until startup verification has populated [AudioCacheProvider]'s completed IDs. */
    suspend fun awaitDownloadIndexReady() {
        indexReady.await()
    }

    init {
        scope.launch {
            try {
                runCatching {
                    // Warm SimpleCache disk index off Main thread before DownloadManager attaches
                    cacheProvider.downloadCache
                    val verified = db.downloadDao().getCompletedIds()
                        .filter { cacheProvider.hasCachedDownloadBytes(it) }
                        .toSet()
                    cacheProvider.syncCompletedIds(verified)
                    _verifiedDownloadedIds.value = verified
                }.onFailure { err ->
                    Log.w(TAG, "Failed to warm download cache index: ${err.message}")
                }
            } finally {
                indexReady.complete(Unit)
            }
            mainScope.launch {
                attachDownloadManagerIfNeeded()
            }
            // Single shared observer keeps AudioCacheProvider and downloadedIds synchronized without
            // re-stat'ing hundreds of already-verified files on every incremental completion.
            db.downloadDao().observeCompletedIds()
                .distinctUntilChanged()
                .collect { ids ->
                    val currentVerified = _verifiedDownloadedIds.value
                    val verified = HashSet<String>(ids.size)
                    for (id in ids) {
                        if (id in currentVerified || cacheProvider.hasCachedDownloadBytes(id)) {
                            verified += id
                        }
                    }
                    cacheProvider.syncCompletedIds(verified)
                    _verifiedDownloadedIds.value = verified
                }
        }
    }

    fun downloadSong(
        song: Song,
        collectionId: String? = null,
        collectionTitle: String? = null,
    ) = engine.enqueue(song, collectionId, collectionTitle, forceRequeue = false)

    fun downloadSongs(
        songs: List<Song>,
        collectionId: String? = null,
        collectionTitle: String? = null,
    ) {
        songs.forEach { downloadSong(it, collectionId, collectionTitle) }
    }

    fun retryDownload(song: Song) = engine.retry(song)

    fun markCorruptDownload(videoId: String) = engine.markCorrupt(videoId)

    fun retryFailedOnNetworkRecovered(isWifi: Boolean, wifiOnly: Boolean) {
        if (wifiOnly && !isWifi) return
        engine.retryRetryableFailures()
    }

    fun cancelDownload(videoId: String) = removeDownload(videoId)

    fun removeDownload(videoId: String) = engine.remove(videoId)

    private fun attachDownloadManagerIfNeeded(): DownloadManager? {
        val manager = runCatching { downloadManagerProvider() }
            .onFailure { err -> Log.w(TAG, "Failed to initialize DownloadManager: ${err.message}") }
            .getOrNull() ?: return null
        if (!managerAttached) {
            managerAttached = true
            manager.addListener(downloadListener)
            // Media3 loads persisted downloads asynchronously via MSG_INITIALIZE.
            // Reconciling before isInitialized would see an empty list and mark every
            // queued/waiting-for-Wi-Fi download FAILED; wait for onInitialized() instead.
            if (manager.isInitialized) {
                reconcileFromManager(manager)
                ensureProgressTicker(manager)
            }
        }
        return manager
    }

    private fun reconcileFromManager(manager: DownloadManager) {
        val currentSnapshots = manager.currentDownloads.map { it.toSnapshot() }
        scope.launch {
            val indexedSnapshots = runCatching {
                val list = mutableListOf<DownloadSnapshot>()
                manager.downloadIndex.getDownloads().use { cursor ->
                    while (cursor.moveToNext()) {
                        list += cursor.download.toSnapshot()
                    }
                }
                list
            }.getOrDefault(emptyList())
            engine.reconcile(
                currentDownloads = currentSnapshots,
                indexedDownloads = indexedSnapshots,
            )
        }
    }

    private fun ensureProgressTicker(manager: DownloadManager) {
        val hasDownloading = manager.currentDownloads.any {
            it.state == Download.STATE_DOWNLOADING || it.state == Download.STATE_RESTARTING
        }
        if (!hasDownloading) {
            progressTickerJob?.cancel()
            progressTickerJob = null
            return
        }
        if (progressTickerJob?.isActive == true) return
        progressTickerJob = mainScope.launch {
            while (isActive) {
                val active = manager.currentDownloads.filter {
                    it.state == Download.STATE_DOWNLOADING || it.state == Download.STATE_RESTARTING
                }
                if (active.isEmpty()) break
                active.forEach { dl -> engine.mirrorDownloadState(dl.toSnapshot()) }
                delay(PROGRESS_POLL_INTERVAL_MS)
            }
            progressTickerJob = null
        }
    }

    private fun Download.toSnapshot(failureReason: String? = null): DownloadSnapshot = DownloadSnapshot(
        videoId = request.id,
        media3State = state,
        percentDownloaded = percentDownloaded,
        contentLength = contentLength,
        bytesDownloaded = bytesDownloaded,
        failureReason = failureReason,
    )

    companion object {
        private const val TAG = "MusicaDownloads"
        private const val PROGRESS_POLL_INTERVAL_MS = 700L

        internal fun mapMedia3State(media3State: Int): DownloadState =
            DownloadStateEngine.mapMedia3State(media3State)
    }
}
