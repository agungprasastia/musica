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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
class DownloadRepositoryTest {

    private fun song(id: String) = Song(videoId = id, title = "Song $id", thumbnailUrl = "https://img/$id.jpg")

    @Test
    fun engine_lifecycleTransitionsQueuedDownloadingCompletedAndRemove() = runTest {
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

        engine.enqueue(song("v1"), collectionId = "MPREb_1", collectionTitle = "Midnight Album", forceRequeue = false)
        advanceUntilIdle()
        assertEquals(DownloadState.QUEUED, store.rows["v1"]?.downloadState)
        assertEquals("MPREb_1", store.rows["v1"]?.collectionId)
        assertEquals("Midnight Album", store.rows["v1"]?.collectionTitle)
        assertFalse(cache.isDownloadCompleted("v1"))

        engine.mirrorDownloadState(DownloadSnapshot("v1", Download.STATE_DOWNLOADING, 55f, 4_000_000L, 2_200_000L))
        advanceUntilIdle()
        assertEquals(DownloadState.DOWNLOADING, store.rows["v1"]?.downloadState)
        assertEquals(55, store.rows["v1"]?.progressPercent)
        assertEquals("MPREb_1", store.rows["v1"]?.collectionId)

        engine.mirrorDownloadState(DownloadSnapshot("v1", Download.STATE_COMPLETED, 100f, 4_000_000L, 4_000_000L))
        advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, store.rows["v1"]?.downloadState)
        assertEquals(100, store.rows["v1"]?.progressPercent)
        assertTrue(cache.isDownloadCompleted("v1"))

        engine.remove("v1")
        advanceUntilIdle()
        assertFalse(cache.isDownloadCompleted("v1"))
        assertFalse(store.rows.containsKey("v1"))
    }

    @Test
    fun renditionMismatch_detectsClenItagAndMimeChangesOnResume() {
        val opus251 = MusicaDownloadService.extractRendition(
            url = "https://rr1---sn.googlevideo.com/videoplayback?itag=251&clen=4200000",
            mimeType = "audio/webm",
        )
        val sameOpusNewToken = MusicaDownloadService.extractRendition(
            url = "https://rr2---sn.googlevideo.com/videoplayback?itag=251&clen=4200000&sig=fresh",
            mimeType = "audio/webm",
        )
        val aac140 = MusicaDownloadService.extractRendition(
            url = "https://rr2---sn.googlevideo.com/videoplayback?itag=140&clen=3800000",
            mimeType = "audio/mp4",
        )
        val differentClen = MusicaDownloadService.extractRendition(
            url = "https://rr2---sn.googlevideo.com/videoplayback?itag=251&clen=4200555",
            mimeType = "audio/webm",
        )

        assertFalse(MusicaDownloadService.isRenditionMismatch(opus251, 4_200_000L, sameOpusNewToken))
        assertTrue(MusicaDownloadService.isRenditionMismatch(opus251, 4_200_000L, aac140))
        assertTrue(MusicaDownloadService.isRenditionMismatch(opus251, 4_200_000L, differentClen))
        // Even across process restart (previous == null), cached ContentMetadata length catches mismatch
        assertTrue(MusicaDownloadService.isRenditionMismatch(null, 4_200_000L, aac140))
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
    fun engine_markCorruptEvictsDownloadCacheNotifiesMedia3AndPreservesFailedRowOnCallback() = runTest {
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
        assertEquals("markCorrupt must dispatch Media3 sendRemoveDownload to avoid DB desync", listOf("bad_1"), dispatch.removed)
        assertEquals(DownloadState.FAILED, store.rows["bad_1"]?.downloadState)
        assertEquals(DownloadFailureReason.CORRUPT_FILE, store.rows["bad_1"]?.failureReason)

        // When Media3 fires onDownloadRemoved for that removal, the FAILED/CORRUPT_FILE row must NOT be deleted
        engine.onDownloadRemoved("bad_1")
        advanceUntilIdle()
        assertEquals(DownloadState.FAILED, store.rows["bad_1"]?.downloadState)
        assertEquals(DownloadFailureReason.CORRUPT_FILE, store.rows["bad_1"]?.failureReason)
    }

    @Test
    fun engine_reconcileReclaimsOrphanDownloadCacheKeys() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeDownloadStore().apply {
            rows["kept_completed"] = DownloadEntity(videoId = "kept_completed", status = DownloadState.COMPLETED.name, progressPercent = 100)
            rows["kept_failed"] = DownloadEntity(videoId = "kept_failed", status = DownloadState.FAILED.name, progressPercent = 30)
        }
        val cache = FakeDownloadCache().apply {
            cachedBytes += listOf("kept_completed", "kept_failed", "orphan_disk_key")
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

        engine.reconcile(emptyList())
        advanceUntilIdle()

        assertEquals(listOf("orphan_disk_key"), cache.reclaimedOrphans)
        assertTrue(cache.hasCachedBytes("kept_completed"))
        assertTrue(cache.hasCachedBytes("kept_failed"))
        assertFalse(cache.hasCachedBytes("orphan_disk_key"))
    }

    @Test
    fun audioCacheProvider_recoversCorruptCacheDirAndMigratesLegacyDirAtomically() {
        val tmpRoot = java.nio.file.Files.createTempDirectory("musica_cache_test").toFile()
        try {
            val cacheDir = java.io.File(tmpRoot, "stream_cache").apply { mkdirs() }
            val corruptFile = java.io.File(cacheDir, "cached_content_index.exi").apply { writeText("corrupt") }
            var attempts = 0
            var wipedCount = 0
            val opened = AudioCacheProvider.openCacheDirSafely(
                dir = cacheDir,
                label = "test",
                onWiped = { wipedCount++ },
            ) { dir ->
                attempts++
                if (attempts == 1) throw java.io.IOException("Corrupt index")
                assertFalse("Corrupt file must be wiped before retry", corruptFile.exists())
                dir
            }
            assertEquals(cacheDir, opened)
            assertEquals(2, attempts)
            assertEquals(1, wipedCount)

            // Lock conflict must NOT wipe directory
            val lockMarker = java.io.File(cacheDir, "keep.bin").apply { writeText("valid") }
            var lockThrew = false
            try {
                AudioCacheProvider.openCacheDirSafely(cacheDir, "lock-test") {
                    throw IllegalStateException("Another SimpleCache instance uses the folder")
                }
            } catch (_: IllegalStateException) {
                lockThrew = true
            }
            assertTrue(lockThrew)
            assertTrue("Lock conflict must preserve existing cache files", lockMarker.isFile)

            // Legacy migration moves files and cleans up abandoned .migrating staging dir
            val legacy = java.io.File(tmpRoot, "legacy_dl").apply { mkdirs() }
            java.io.File(legacy, "track1.exo").writeText("audio-bytes")
            val target = java.io.File(tmpRoot, "nobackup/musica_downloads")
            val abandonedStaging = java.io.File(target.parentFile!!, "${target.name}.migrating").apply {
                mkdirs()
                java.io.File(this, "stale.tmp").writeText("stale")
            }
            val resultDir = AudioCacheProvider.migrateLegacyDirIfNeeded(legacy, target)
            assertEquals(target, resultDir)
            assertFalse("Abandoned staging dir must be removed", abandonedStaging.exists())
            assertTrue(java.io.File(target, "track1.exo").isFile)
            assertEquals("audio-bytes", java.io.File(target, "track1.exo").readText())
        } finally {
            tmpRoot.deleteRecursively()
        }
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

    @Test
    fun hasMissingCachedPrefix_rejectsNonZeroResumeOffsetAgainstEmptyOrTruncatedCache() {
        assertFalse(MusicaDownloadService.hasMissingCachedPrefix(dataSpecPosition = 0L, cachedPrefixBytes = 0L))
        assertFalse(MusicaDownloadService.hasMissingCachedPrefix(dataSpecPosition = 65_536L, cachedPrefixBytes = 65_536L))
        assertTrue(
            "Retry at stale position P > 0 after partial cache eviction must be rejected",
            MusicaDownloadService.hasMissingCachedPrefix(dataSpecPosition = 65_536L, cachedPrefixBytes = 0L),
        )
        assertTrue(
            "Partial cached prefix shorter than resume offset must be rejected",
            MusicaDownloadService.hasMissingCachedPrefix(dataSpecPosition = 65_536L, cachedPrefixBytes = 32_768L),
        )
    }

    @Test
    fun engine_reconcileDoesNotInterruptFreshlyEnqueuedDownloadBeforeMedia3RegistersIt() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeDownloadStore()
        val cache = FakeDownloadCache().apply {
            cachedBytes += "fresh_dl"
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

        // User taps Download right after cold start before DownloadManager.onInitialized fires
        engine.enqueue(song("fresh_dl"), collectionId = null, collectionTitle = null, forceRequeue = false)
        advanceUntilIdle()
        assertEquals(DownloadState.QUEUED, store.rows["fresh_dl"]?.downloadState)

        // Media3 onInitialized fires with empty currentDownloads before sendAddDownload reaches it
        engine.reconcile(emptyList())
        advanceUntilIdle()

        assertEquals(
            "Reconcile must not mark freshly enqueued download as FAILED / INTERRUPTED",
            DownloadState.QUEUED,
            store.rows["fresh_dl"]?.downloadState,
        )
        assertTrue("Reconcile must not delete freshly enqueued cache key", "fresh_dl" !in cache.removedDownloads)
        assertTrue("Reconcile must not reclaim freshly enqueued key as orphan", "fresh_dl" !in cache.reclaimedOrphans)
    }

    @Test
    fun engine_stateRemovingClearsActiveEpochSoOnDownloadRemovedDeletesRoomRow() = runTest {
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

        engine.enqueue(song("rm_1"), collectionId = null, collectionTitle = null, forceRequeue = false)
        advanceUntilIdle()
        assertEquals(DownloadState.QUEUED, store.rows["rm_1"]?.downloadState)

        // Media3 transitions through STATE_REMOVING then fires onDownloadRemoved
        engine.mirrorDownloadState(
            DownloadSnapshot(
                videoId = "rm_1",
                media3State = Download.STATE_REMOVING,
                percentDownloaded = 0f,
                contentLength = 0L,
                bytesDownloaded = 0L,
            ),
        )
        engine.onDownloadRemoved("rm_1")
        advanceUntilIdle()

        assertNull("onDownloadRemoved after STATE_REMOVING must delete Room row", store.rows["rm_1"])
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun downloadServiceTimeoutFlagAndCorruptCacheRecoveryWorkCleanly() {
        try {
            MusicaDownloadService.setDataSyncTimedOutForTesting(false)
            assertFalse(MusicaDownloadService.isDataSyncTimedOut())
            MusicaDownloadService.setDataSyncTimedOutForTesting(true)
            assertTrue(MusicaDownloadService.isDataSyncTimedOut())
            MusicaDownloadService.clearDataSyncTimedOut()
            assertFalse(MusicaDownloadService.isDataSyncTimedOut())
        } finally {
            MusicaDownloadService.setDataSyncTimedOutForTesting(false)
        }

        assertTrue(
            MusicaDownloadService.shouldKeepDownloadsRunningOnFgsDenied(
                action = androidx.media3.exoplayer.offline.DownloadService.ACTION_RESUME_DOWNLOADS,
                wasAlreadyTimedOut = false,
            ),
        )
        assertTrue(
            MusicaDownloadService.shouldKeepDownloadsRunningOnFgsDenied(
                action = androidx.media3.exoplayer.offline.DownloadService.ACTION_ADD_DOWNLOAD,
                wasAlreadyTimedOut = false,
            ),
        )
        assertTrue(
            MusicaDownloadService.shouldKeepDownloadsRunningOnFgsDenied(
                action = "androidx.media3.exoplayer.downloadService.action.RESTART",
                wasAlreadyTimedOut = true,
            ),
        )
        assertFalse(
            MusicaDownloadService.shouldKeepDownloadsRunningOnFgsDenied(
                action = "androidx.media3.exoplayer.downloadService.action.RESTART",
                wasAlreadyTimedOut = false,
            ),
        )
        assertFalse(
            MusicaDownloadService.shouldKeepDownloadsRunningOnFgsDenied(
                action = null,
                wasAlreadyTimedOut = true,
            ),
        )

        val cacheDir = File(tempFolder.root, "stream_cache").apply { mkdirs() }
        File(cacheDir, "corrupt.exo").writeText("bad-index")
        var attempts = 0
        var wiped = false
        val opened = AudioCacheProvider.openCacheDirSafely(
            dir = cacheDir,
            label = "stream",
            onWiped = { wiped = true },
        ) { dir ->
            attempts++
            if (attempts == 1) {
                throw IllegalStateException("Corrupt cached_content_index.exi")
            }
            dir.name
        }

        assertEquals(2, attempts)
        assertTrue("onWiped callback must fire before retrying corrupt cache dir", wiped)
        assertEquals("stream_cache", opened)
        assertFalse(
            "Corrupt files must be wiped before retry",
            File(cacheDir, "corrupt.exo").exists(),
        )
    }

    @Test
    fun openCacheDirSafely_preservesDownloadsOnDiskFullAndEnvironmentalErrors() {
        val downloadDir = File(tempFolder.root, "download_cache").apply { mkdirs() }
        val savedTrack = File(downloadDir, "track_1.exo").apply { writeText("valid-offline-audio") }
        var wiped = false

        val environmentalErrors = listOf<Throwable>(
            RuntimeException("Failed to initialize cache indices", java.io.IOException("write failed: ENOSPC (No space left on device)")),
            RuntimeException("Failed to initialize cache indices", java.io.IOException("database or disk is full")),
            RuntimeException("Failed to initialize cache indices", java.io.IOException("disk I/O error (code 10 SQLITE_IOERR)")),
            RuntimeException("Failed to initialize cache indices", java.io.IOException("database is locked")),
            RuntimeException("Failed to list cache directory files: /data/user/0/cache"),
            RuntimeException("Failed to create cache directory: /data/user/0/cache"),
            RuntimeException("Read-only file system"),
            SecurityException("Permission denied"),
            OutOfMemoryError("Java heap space"),
            IllegalStateException("Another SimpleCache instance uses the folder"),
        )

        for (err in environmentalErrors) {
            assertFalse("Must not wipe cache for ${err.message}", AudioCacheProvider.shouldWipeCacheOnInitFailure(err))
            var threw = false
            try {
                AudioCacheProvider.openCacheDirSafely(
                    dir = downloadDir,
                    label = "download",
                    onWiped = { wiped = true },
                ) { throw err }
            } catch (_: Throwable) {
                threw = true
            }
            assertTrue("Environmental error must rethrow instead of silently wiping", threw)
            assertFalse("onWiped must not fire on environmental error", wiped)
            assertTrue("Offline track file must be preserved", savedTrack.exists())
        }
    }

    @Test
    fun reconcile_promotesCompletedAndPreservesFailedFromDownloadIndexWithoutWipingBytes() = runTest {
        val store = FakeDownloadStore()
        val cache = FakeDownloadCache()
        val dispatcher = FakeDownloadDispatcher()
        val engine = DownloadStateEngine(
            ioScope = this,
            dispatchScope = this,
            store = store,
            cache = cache,
            dispatcher = dispatcher,
            onWarn = {},
        )

        // Two tracks were QUEUED/DOWNLOADING in Room when app closed; MusicaDownloadService finished one
        // and failed one in Media3's DownloadIndex (so currentDownloads is empty on next open).
        store.rows["done_bg"] = DownloadEntity(videoId = "done_bg", status = DownloadState.DOWNLOADING.name, progressPercent = 50)
        store.rows["fail_bg"] = DownloadEntity(videoId = "fail_bg", status = DownloadState.DOWNLOADING.name, progressPercent = 40)
        cache.cachedBytes += "done_bg"
        cache.cachedBytes += "fail_bg"

        engine.reconcile(
            currentDownloads = emptyList(),
            indexedDownloads = listOf(
                DownloadSnapshot("done_bg", Download.STATE_COMPLETED, 100f, 3_500_000L, 3_500_000L),
                DownloadSnapshot("fail_bg", Download.STATE_FAILED, 40f, 3_000_000L, 1_200_000L),
            ),
        )
        advanceUntilIdle()

        assertEquals(DownloadState.COMPLETED.name, store.rows["done_bg"]?.status)
        assertEquals(100, store.rows["done_bg"]?.progressPercent)
        assertTrue("Background-completed audio file must NEVER be deleted", "done_bg" in cache.cachedBytes)
        assertTrue("Background-completed track must be marked completed in cache", cache.isDownloadCompleted("done_bg"))

        assertEquals(DownloadState.FAILED.name, store.rows["fail_bg"]?.status)
        assertEquals(40, store.rows["fail_bg"]?.progressPercent)
        assertTrue("Failed download partial bytes must be preserved for resume", "fail_bg" in cache.cachedBytes)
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

    override suspend fun getAllTrackedIds(): List<String> = rows.keys.toList()
}

private class FakeDownloadCache : DownloadCachePort {
    val completed = linkedSetOf<String>()
    val cachedBytes = linkedSetOf<String>()
    val removedDownloads = mutableListOf<String>()
    val invalidatedStreams = mutableListOf<String>()
    val reclaimedOrphans = mutableListOf<String>()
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

    override fun reclaimOrphanKeys(retainedIds: Set<String>): Int {
        val orphans = cachedBytes.filter { it !in retainedIds }
        orphans.forEach {
            cachedBytes -= it
            reclaimedOrphans += it
        }
        return orphans.size
    }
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
