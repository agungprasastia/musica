package com.music.musica.data.download

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import com.music.musica.core.database.DownloadEntity
import com.music.musica.core.model.DownloadState
import com.music.musica.core.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
class DownloadRepositoryTest {

    private fun song(id: String) = Song(videoId = id, title = "Song $id", thumbnailUrl = "https://img/$id.jpg")

    @Test
    fun lifecycleTransitionsQueuedDownloadingCompletedAndRemove() {
        val coord = DownloadQueueCoordinator()
        coord.enqueue("v1", collectionId = "MPREb_1", collectionTitle = "Midnight Album")
        assertEquals(DownloadState.QUEUED, coord.records["v1"]?.state)
        assertEquals("MPREb_1", coord.records["v1"]?.collectionId)
        assertEquals("Midnight Album", coord.records["v1"]?.collectionTitle)
        assertFalse(coord.canPlayOffline("v1"))

        coord.onProgress("v1", 55)
        assertEquals(DownloadState.DOWNLOADING, coord.records["v1"]?.state)
        assertEquals(55, coord.records["v1"]?.progressPercent)
        assertEquals("MPREb_1", coord.records["v1"]?.collectionId)

        coord.onCompleted("v1")
        assertEquals(DownloadState.COMPLETED, coord.records["v1"]?.state)
        assertEquals(100, coord.records["v1"]?.progressPercent)
        assertTrue(coord.canPlayOffline("v1"))

        coord.remove("v1")
        assertFalse(coord.canPlayOffline("v1"))
        assertFalse(coord.records.containsKey("v1"))
    }

    @Test
    fun failedDownloadIsNotMarkedOfflinePlayableAndRetryPreservesCollectionMetadata() {
        val coord = DownloadQueueCoordinator()
        coord.enqueue("v2", collectionId = "VL_PL1", collectionTitle = "Road Trip")
        coord.onFailed("v2")
        assertEquals(DownloadState.FAILED, coord.records["v2"]?.state)
        assertFalse(coord.canPlayOffline("v2"))

        coord.retry("v2")
        assertEquals(DownloadState.QUEUED, coord.records["v2"]?.state)
        assertEquals(0, coord.records["v2"]?.progressPercent)
        assertEquals("VL_PL1", coord.records["v2"]?.collectionId)
        assertEquals("Road Trip", coord.records["v2"]?.collectionTitle)
    }

    @Test
    fun wifiOnlyRequirementMapsToUnmeteredOrAnyNetwork() {
        val wifiOnly = MusicaDownloadService.requirementsForWifiOnly(true)
        assertTrue(wifiOnly.isUnmeteredNetworkRequired)

        val anyNetwork = MusicaDownloadService.requirementsForWifiOnly(false)
        assertTrue(anyNetwork.isNetworkRequired)
        assertFalse(anyNetwork.isUnmeteredNetworkRequired)
    }

    @Test
    fun media3DownloadStatesMapCleanlyToDomainStates() {
        assertEquals(DownloadState.QUEUED, DownloadRepository.mapMedia3State(Download.STATE_QUEUED))
        assertEquals(DownloadState.DOWNLOADING, DownloadRepository.mapMedia3State(Download.STATE_DOWNLOADING))
        assertEquals(DownloadState.DOWNLOADING, DownloadRepository.mapMedia3State(Download.STATE_RESTARTING))
        assertEquals(DownloadState.COMPLETED, DownloadRepository.mapMedia3State(Download.STATE_COMPLETED))
        assertEquals(DownloadState.FAILED, DownloadRepository.mapMedia3State(Download.STATE_FAILED))
        assertEquals(DownloadState.FAILED, DownloadRepository.mapMedia3State(Download.STATE_STOPPED))
        assertEquals(DownloadState.NOT_DOWNLOADED, DownloadRepository.mapMedia3State(Download.STATE_REMOVING))
    }

    @Test
    fun groupByCollectionSeparatesNamedCollectionsAndSingles() {
        val items = listOf(
            DownloadedTrackItem(song("a1"), DownloadState.COMPLETED, 100, 3_000_000L, "ALB1", "Album One"),
            DownloadedTrackItem(song("s1"), DownloadState.COMPLETED, 100, 2_000_000L, null, null),
            DownloadedTrackItem(song("a2"), DownloadState.FAILED, 0, 0L, "ALB1", "Album One"),
            DownloadedTrackItem(song("p1"), DownloadState.DOWNLOADING, 40, 1_500_000L, "PL1", "Workout"),
        )

        val groups = DownloadQueueCoordinator.groupByCollection(items, singlesTitle = "Individual Tracks")
        assertEquals(3, groups.size)

        assertEquals("ALB1", groups[0].collectionId)
        assertEquals("Album One", groups[0].title)
        assertEquals(2, groups[0].items.size)
        assertEquals(1, groups[0].completedSongs.size)
        assertEquals(1, groups[0].failedCount)
        assertEquals(3_000_000L, groups[0].totalSizeBytes)

        assertEquals("PL1", groups[1].collectionId)
        assertEquals(1, groups[1].activeCount)

        assertNull(groups[2].collectionId)
        assertEquals("Individual Tracks", groups[2].title)
        assertEquals(1, groups[2].completedSongs.size)
    }

    // ---- Direct DownloadStateEngine epoch, non-regression, and reconciliation tests ----

    @Test
    fun engine_removeCancelsInFlightEnqueueEpochBeforeDispatch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeDownloadStore()
        val cache = FakeDownloadCache()
        val dispatch = FakeDownloadDispatcher()
        val engine = DownloadStateEngine(
            ioScope = CoroutineScope(dispatcher),
            dispatchScope = CoroutineScope(dispatcher),
            store = store,
            cache = cache,
            dispatcher = dispatch,
            onWarn = {},
        )

        // Enqueue schedules coroutines on StandardTestDispatcher without executing yet,
        // then remove() arrives immediately before the queued IO/dispatch jobs run.
        engine.enqueue(song("race_1"), collectionId = "ALB_R", collectionTitle = "Race", forceRequeue = false)
        engine.remove("race_1")
        advanceUntilIdle()

        assertTrue("Cancelled enqueue must never dispatch sendAddDownload", dispatch.added.isEmpty())
        assertEquals(listOf("race_1"), dispatch.removed)
        assertNull("Cancelled enqueue must not resurrect Room row", store.rows["race_1"])
        assertFalse(engine.hasActiveEpoch("race_1"))
    }

    @Test
    fun engine_completedTrackNeverRegressesOnLateProgressTick() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeDownloadStore()
        val cache = FakeDownloadCache()
        val dispatch = FakeDownloadDispatcher()
        val engine = DownloadStateEngine(
            ioScope = CoroutineScope(dispatcher),
            dispatchScope = CoroutineScope(dispatcher),
            store = store,
            cache = cache,
            dispatcher = dispatch,
            onWarn = {},
        )

        engine.enqueue(song("mono_1"), collectionId = "ALB_1", collectionTitle = "Mono", forceRequeue = false)
        advanceUntilIdle()

        engine.mirrorDownloadState(
            DownloadSnapshot("mono_1", Download.STATE_COMPLETED, 100f, 4_200_000L, 4_200_000L),
        )
        advanceUntilIdle()

        assertEquals(DownloadState.COMPLETED, store.rows["mono_1"]?.downloadState)
        assertEquals(100, store.rows["mono_1"]?.progressPercent)
        assertTrue(cache.isDownloadCompleted("mono_1"))

        // Delayed 96% DOWNLOADING ticker arrives after COMPLETED
        engine.mirrorDownloadState(
            DownloadSnapshot("mono_1", Download.STATE_DOWNLOADING, 96f, 4_200_000L, 4_000_000L),
        )
        advanceUntilIdle()

        assertEquals(DownloadState.COMPLETED, store.rows["mono_1"]?.downloadState)
        assertEquals(100, store.rows["mono_1"]?.progressPercent)
        assertEquals(4_200_000L, store.rows["mono_1"]?.fileSizeBytes)
    }

    @Test
    fun engine_skipsAlreadyCompletedEnqueueAndBackfillsCollectionMetadata() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeDownloadStore().apply {
            rows["done_1"] = DownloadEntity(
                videoId = "done_1",
                status = DownloadState.COMPLETED.name,
                progressPercent = 100,
                fileSizeBytes = 3_500_000L,
            )
        }
        val cache = FakeDownloadCache().apply { completed += "done_1" }
        val dispatch = FakeDownloadDispatcher()
        val engine = DownloadStateEngine(
            ioScope = CoroutineScope(dispatcher),
            dispatchScope = CoroutineScope(dispatcher),
            store = store,
            cache = cache,
            dispatcher = dispatch,
            onWarn = {},
        )

        engine.enqueue(song("done_1"), collectionId = "PL_7", collectionTitle = "Favorites", forceRequeue = false)
        advanceUntilIdle()

        assertTrue("Already completed track must not re-dispatch Media3 download", dispatch.added.isEmpty())
        assertEquals(DownloadState.COMPLETED, store.rows["done_1"]?.downloadState)
        assertEquals("PL_7", store.rows["done_1"]?.collectionId)
        assertEquals("Favorites", store.rows["done_1"]?.collectionTitle)
    }

    @Test
    fun engine_retryInvalidatesStreamPreservesPartialCacheAndClearsFailureReason() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeDownloadStore().apply {
            rows["fail_1"] = DownloadEntity(
                videoId = "fail_1",
                status = DownloadState.FAILED.name,
                progressPercent = 47,
                collectionId = "ALB_FAIL",
                collectionTitle = "Retry Album",
                failureReason = DownloadFailureReason.NO_NETWORK,
            )
        }
        val cache = FakeDownloadCache().apply { cachedBytes += "fail_1" }
        val dispatch = FakeDownloadDispatcher()
        val engine = DownloadStateEngine(
            ioScope = CoroutineScope(dispatcher),
            dispatchScope = CoroutineScope(dispatcher),
            store = store,
            cache = cache,
            dispatcher = dispatch,
            onWarn = {},
        )

        engine.retry(song("fail_1"))
        advanceUntilIdle()

        assertEquals(listOf("fail_1"), cache.invalidatedStreams)
        assertFalse("Retry must preserve partial cached bytes for resume", cache.removedDownloads.contains("fail_1"))
        assertTrue("Partial cache bytes must still be intact", cache.hasCachedBytes("fail_1"))
        assertEquals(listOf("fail_1"), dispatch.added)
        assertTrue("Retry must not sendRemoveDownload before add", dispatch.removed.isEmpty())
        assertEquals(DownloadState.QUEUED, store.rows["fail_1"]?.downloadState)
        assertEquals(47, store.rows["fail_1"]?.progressPercent)
        assertNull(store.rows["fail_1"]?.failureReason)
        assertEquals("ALB_FAIL", store.rows["fail_1"]?.collectionId)
        assertEquals("Retry Album", store.rows["fail_1"]?.collectionTitle)
    }

    @Test
    fun engine_staleOnDownloadRemovedDoesNotWipeReEnqueuedTrack() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeDownloadStore()
        val cache = FakeDownloadCache()
        val dispatch = FakeDownloadDispatcher()
        val engine = DownloadStateEngine(
            ioScope = CoroutineScope(dispatcher),
            dispatchScope = CoroutineScope(dispatcher),
            store = store,
            cache = cache,
            dispatcher = dispatch,
            onWarn = {},
        )

        engine.enqueue(song("readd_1"), collectionId = null, collectionTitle = null, forceRequeue = false)
        advanceUntilIdle()
        engine.remove("readd_1")
        engine.enqueue(song("readd_1"), collectionId = "NEW_PL", collectionTitle = "New", forceRequeue = false)
        // Late Media3 onDownloadRemoved callback from the previous removal arrives while new epoch is active
        engine.onDownloadRemoved("readd_1")
        advanceUntilIdle()

        assertEquals(DownloadState.QUEUED, store.rows["readd_1"]?.downloadState)
        assertEquals("NEW_PL", store.rows["readd_1"]?.collectionId)
        assertTrue(engine.hasActiveEpoch("readd_1"))
    }

    @Test
    fun engine_reconcileMarksOrphanedIncompleteRowsFailedAndPrunesStaleCompletedRows() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeDownloadStore().apply {
            rows["active_1"] = DownloadEntity(videoId = "active_1", status = DownloadState.QUEUED.name, progressPercent = 0)
            rows["orphan_2"] = DownloadEntity(videoId = "orphan_2", status = DownloadState.DOWNLOADING.name, progressPercent = 42)
            rows["done_3"] = DownloadEntity(videoId = "done_3", status = DownloadState.COMPLETED.name, progressPercent = 100)
            rows["stale_4"] = DownloadEntity(videoId = "stale_4", status = DownloadState.COMPLETED.name, progressPercent = 100)
        }
        val cache = FakeDownloadCache().apply {
            cachedBytes += "done_3"
            // stale_4 intentionally has no bytes in downloadCache
        }
        val dispatch = FakeDownloadDispatcher()
        val engine = DownloadStateEngine(
            ioScope = CoroutineScope(dispatcher),
            dispatchScope = CoroutineScope(dispatcher),
            store = store,
            cache = cache,
            dispatcher = dispatch,
            onWarn = {},
        )

        engine.reconcile(
            currentDownloads = listOf(
                DownloadSnapshot("active_1", Download.STATE_DOWNLOADING, 63.4f, 5_000_000L, 3_170_000L),
            ),
        )
        advanceUntilIdle()

        assertEquals(DownloadState.DOWNLOADING, store.rows["active_1"]?.downloadState)
        assertEquals(63, store.rows["active_1"]?.progressPercent)
        assertTrue(engine.hasActiveEpoch("active_1"))

        assertEquals(DownloadState.FAILED, store.rows["orphan_2"]?.downloadState)
        assertEquals(0, store.rows["orphan_2"]?.progressPercent)
        assertEquals(DownloadFailureReason.INTERRUPTED, store.rows["orphan_2"]?.failureReason)
        assertTrue(cache.removedDownloads.contains("orphan_2"))

        assertEquals(DownloadState.COMPLETED, store.rows["done_3"]?.downloadState)
        assertNull("Stale COMPLETED row without disk bytes must be pruned", store.rows["stale_4"])
        assertEquals(setOf("done_3"), cache.completed)
    }

    @Test
    fun engine_enqueueFailsWithInsufficientStorageWhenFreeSpaceBelowFloor() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeDownloadStore()
        val cache = FakeDownloadCache().apply {
            freeStorageBytes = 32L * 1024L * 1024L // 32 MB < 100 MB floor
        }
        val dispatch = FakeDownloadDispatcher()
        val engine = DownloadStateEngine(
            ioScope = CoroutineScope(dispatcher),
            dispatchScope = CoroutineScope(dispatcher),
            store = store,
            cache = cache,
            dispatcher = dispatch,
            onWarn = {},
        )

        engine.enqueue(song("low_disk"), collectionId = "ALB_D", collectionTitle = "Big Album", forceRequeue = false)
        advanceUntilIdle()

        assertTrue("Must not dispatch Media3 download when storage is critically low", dispatch.added.isEmpty())
        assertEquals(DownloadState.FAILED, store.rows["low_disk"]?.downloadState)
        assertEquals(DownloadFailureReason.INSUFFICIENT_STORAGE, store.rows["low_disk"]?.failureReason)
    }

    @Test
    fun engine_retryRetryableFailuresOnlyRetriesTransientAndSkipsPermanentReasons() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeDownloadStore().apply {
            songs["net_fail"] = song("net_fail")
            songs["disk_fail"] = song("disk_fail")
            songs["geo_fail"] = song("geo_fail")
            songs["corrupt_fail"] = song("corrupt_fail")
            rows["net_fail"] = DownloadEntity(
                videoId = "net_fail",
                status = DownloadState.FAILED.name,
                progressPercent = 30,
                failureReason = DownloadFailureReason.NO_NETWORK,
            )
            rows["disk_fail"] = DownloadEntity(
                videoId = "disk_fail",
                status = DownloadState.FAILED.name,
                progressPercent = 0,
                failureReason = DownloadFailureReason.INSUFFICIENT_STORAGE,
            )
            rows["geo_fail"] = DownloadEntity(
                videoId = "geo_fail",
                status = DownloadState.FAILED.name,
                progressPercent = 0,
                failureReason = DownloadFailureReason.UNAVAILABLE,
            )
            rows["corrupt_fail"] = DownloadEntity(
                videoId = "corrupt_fail",
                status = DownloadState.FAILED.name,
                progressPercent = 0,
                failureReason = DownloadFailureReason.CORRUPT_FILE,
            )
        }
        val cache = FakeDownloadCache()
        val dispatch = FakeDownloadDispatcher()
        val engine = DownloadStateEngine(
            ioScope = CoroutineScope(dispatcher),
            dispatchScope = CoroutineScope(dispatcher),
            store = store,
            cache = cache,
            dispatcher = dispatch,
            onWarn = {},
        )

        engine.retryRetryableFailures()
        advanceUntilIdle()

        assertEquals(listOf("net_fail"), dispatch.added)
        assertEquals(DownloadState.QUEUED, store.rows["net_fail"]?.downloadState)
        assertEquals(30, store.rows["net_fail"]?.progressPercent)
        assertEquals(DownloadState.FAILED, store.rows["disk_fail"]?.downloadState)
        assertEquals(DownloadState.FAILED, store.rows["geo_fail"]?.downloadState)
        assertEquals(DownloadState.FAILED, store.rows["corrupt_fail"]?.downloadState)
    }

    @Test
    fun engine_markCorruptEvictsDownloadCacheAndRecordsCorruptReason() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeDownloadStore().apply {
            rows["bad_1"] = DownloadEntity(videoId = "bad_1", status = DownloadState.COMPLETED.name, progressPercent = 100)
        }
        val cache = FakeDownloadCache().apply {
            completed += "bad_1"
            cachedBytes += "bad_1"
        }
        val dispatch = FakeDownloadDispatcher()
        val engine = DownloadStateEngine(
            ioScope = CoroutineScope(dispatcher),
            dispatchScope = CoroutineScope(dispatcher),
            store = store,
            cache = cache,
            dispatcher = dispatch,
            onWarn = {},
        )

        engine.markCorrupt("bad_1")
        advanceUntilIdle()

        assertFalse(cache.isDownloadCompleted("bad_1"))
        assertTrue(cache.removedDownloads.contains("bad_1"))
        assertEquals(DownloadState.FAILED, store.rows["bad_1"]?.downloadState)
        assertEquals(DownloadFailureReason.CORRUPT_FILE, store.rows["bad_1"]?.failureReason)
    }

    @Test
    fun classifyFailureReason_distinguishesStorageNetworkAndPermanentErrors() {
        assertEquals(
            DownloadFailureReason.INSUFFICIENT_STORAGE,
            DownloadStateEngine.classifyFailureReason(java.io.IOException("write failed: ENOSPC (No space left on device)")),
        )
        assertEquals(
            DownloadFailureReason.NO_NETWORK,
            DownloadStateEngine.classifyFailureReason(java.net.UnknownHostException("music.youtube.com")),
        )
        assertEquals(
            DownloadFailureReason.UNAVAILABLE,
            DownloadStateEngine.classifyFailureReason(
                com.music.musica.data.stream.StreamException(com.music.musica.data.stream.StreamError.GeoBlocked("region")),
            ),
        )
    }
}

private class FakeDownloadStore : DownloadStorePort {
    val rows = linkedMapOf<String, DownloadEntity>()
    val songs = linkedMapOf<String, Song>()

    override suspend fun upsertSongMetadata(song: Song) {
        songs[song.videoId] = song
    }

    override suspend fun get(videoId: String): DownloadEntity? = rows[videoId]

    override suspend fun upsert(entity: DownloadEntity) {
        rows[entity.videoId] = entity
    }

    override suspend fun delete(videoId: String) {
        rows.remove(videoId)
    }

    override suspend fun getCompletedIds(): List<String> =
        rows.values.filter { it.downloadState == DownloadState.COMPLETED }.map { it.videoId }

    override suspend fun getIncompleteIds(): List<String> =
        rows.values
            .filter { it.downloadState == DownloadState.QUEUED || it.downloadState == DownloadState.DOWNLOADING }
            .map { it.videoId }

    override suspend fun getFailedDownloads(): List<Pair<Song, DownloadEntity>> =
        rows.values
            .filter { it.downloadState == DownloadState.FAILED }
            .mapNotNull { entity -> songs[entity.videoId]?.let { it to entity } }
}

private class FakeDownloadCache : DownloadCachePort {
    val completed = linkedSetOf<String>()
    val cachedBytes = linkedSetOf<String>()
    val removedDownloads = mutableListOf<String>()
    val invalidatedStreams = mutableListOf<String>()
    var freeStorageBytes: Long = Long.MAX_VALUE

    override fun hasCachedBytes(videoId: String): Boolean = videoId in cachedBytes

    override fun isDownloadCompleted(videoId: String): Boolean = videoId in completed

    override fun markCompleted(videoId: String) {
        completed += videoId
        cachedBytes += videoId
    }

    override fun unmarkCompleted(videoId: String) {
        completed -= videoId
    }

    override fun removeDownload(videoId: String) {
        completed -= videoId
        cachedBytes -= videoId
        removedDownloads += videoId
    }

    override fun syncCompletedIds(ids: Collection<String>) {
        completed.clear()
        completed.addAll(ids)
    }

    override fun invalidateStream(videoId: String) {
        invalidatedStreams += videoId
    }

    override fun availableStorageBytes(): Long = freeStorageBytes
}

private class FakeDownloadDispatcher : DownloadDispatcherPort {
    val added = mutableListOf<String>()
    val removed = mutableListOf<String>()

    override fun sendAddDownload(videoId: String) {
        added += videoId
    }

    override fun sendRemoveDownload(videoId: String) {
        removed += videoId
    }
}
