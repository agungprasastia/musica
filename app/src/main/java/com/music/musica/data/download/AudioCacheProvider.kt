package com.music.musica.data.download

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.music.musica.core.network.HttpClients
import com.music.musica.data.stream.ChunkedDataSource
import java.io.File
import java.nio.file.AccessDeniedException
import java.util.concurrent.atomic.AtomicReference

/**
 * Provides two isolated Media3 SimpleCaches under `noBackupFilesDir` (so Android Auto Backup's
 * 25 MB quota is never blown by audio files and OS cache maintenance never wipes stream caches):
 * 1. [downloadCache] (NoOpCacheEvictor): persists completed offline tracks until deleted.
 * 2. [streamCache] (LRU 512 MB default): speeds up replays and seek operations during normal streaming.
 */
@OptIn(UnstableApi::class)
class AudioCacheProvider(
    context: Context,
    private val onPlaybackHttpRefused: ((uri: Uri, responseCode: Int) -> Unit)? = null,
) {
    private val appContext: Context = context.applicationContext

    val databaseProvider: StandaloneDatabaseProvider by lazy {
        StandaloneDatabaseProvider(appContext)
    }

    private val downloadDir: File by lazy {
        migrateLegacyDirIfNeeded(
            legacy = File(appContext.filesDir, "musica_downloads"),
            target = File(appContext.noBackupFilesDir, "musica_downloads"),
        )
    }
    private val streamCacheDir: File by lazy {
        migrateLegacyDirIfNeeded(
            legacy = File(appContext.cacheDir, "musica_audio_cache"),
            target = File(appContext.noBackupFilesDir, "musica_audio_cache"),
        )
    }

    /** Only videoIds verified as fully completed in Room are treated as offline-playable. */
    @Volatile
    private var completedDownloadIds: Set<String> = emptySet()

    val downloadCache: SimpleCache by lazy {
        openCacheDirSafely(
            dir = downloadDir,
            label = "download",
            onWiped = { syncCompletedIds(emptyList()) },
        ) { dir ->
            val cache = SimpleCache(dir, NoOpCacheEvictor(), databaseProvider)
            try {
                cache.checkInitialization()
                cache
            } catch (t: Throwable) {
                runCatching { cache.release() }
                throw t
            }
        }
    }

    private val streamCacheEvictor = DynamicLruCacheEvictor(DEFAULT_STREAM_CACHE_BYTES)

    private val streamCacheLazy = lazy {
        openCacheDirSafely(
            dir = streamCacheDir,
            label = "stream",
        ) { dir ->
            val cache = SimpleCache(dir, streamCacheEvictor, databaseProvider)
            try {
                cache.checkInitialization()
                cache
            } catch (t: Throwable) {
                runCatching { cache.release() }
                throw t
            }
        }
    }
    val streamCache: SimpleCache by streamCacheLazy

    fun updateStreamCacheLimitMb(limitMb: Int) {
        val clampedBytes = limitMb.coerceIn(128, 4096).toLong() * 1024L * 1024L
        streamCacheEvictor.maxBytes = clampedBytes
        if (streamCacheLazy.isInitialized()) {
            try {
                streamCacheEvictor.applyNow(streamCache)
            } catch (_: Throwable) {
            }
        }
    }

    // Do NOT set a factory-level User-Agent here: Media3 OkHttpDataSource.open() appends
    // the factory UA alongside dataSpec.httpRequestHeaders, which would send two contradictory
    // User-Agent headers whenever a stream resolves with a non-Chrome client (ANDROID_VR/IOS/TV).
    val upstreamHttpFactory: OkHttpDataSource.Factory by lazy {
        OkHttpDataSource.Factory(HttpClients.okHttp)
    }

    /**
     * Bounded-range HTTP DataSource factory wrapping [upstreamHttpFactory] to prevent
     * googlevideo progressive stream throttling while passing non-`clen` URLs through untouched.
     */
    val chunkedHttpFactory: DataSource.Factory by lazy {
        ChunkedDataSource.Factory(
            upstream = upstreamHttpFactory,
            onHttpRefused = onPlaybackHttpRefused,
        )
    }

    /**
     * Returns a lazy [DataSource.Factory] so [streamCache] and [downloadCache] initialize on
     * ExoPlayer's background loader thread rather than blocking [MusicaPlaybackService.onCreate]
     * on the Main thread. If cache initialization fails (e.g., disk full), falls back directly to
     * [upstream] so online streaming never crashes playback startup.
     */
    fun buildPlaybackDataSourceFactory(upstream: DataSource.Factory): DataSource.Factory {
        val cachedFactory = AtomicReference<DataSource.Factory?>(null)
        val initLock = Any()
        return DataSource.Factory {
            val factory = cachedFactory.get() ?: synchronized(initLock) {
                cachedFactory.get() ?: run {
                    var bothReady = true
                    val withStreamCache: DataSource.Factory = runCatching {
                        CacheDataSource.Factory()
                            .setCache(streamCache)
                            .setUpstreamDataSourceFactory(upstream)
                            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                    }.onFailure { err ->
                        bothReady = false
                        Log.w(TAG, "Stream cache unavailable; continuing without stream cache: ${err.message}")
                    }.getOrDefault(upstream)

                    val resolved: DataSource.Factory = runCatching {
                        CacheDataSource.Factory()
                            .setCache(downloadCache)
                            .setUpstreamDataSourceFactory(withStreamCache)
                            .setCacheWriteDataSinkFactory(null)
                            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                    }.onFailure { err ->
                        bothReady = false
                        Log.w(TAG, "Download cache unavailable; falling back without offline cache: ${err.message}")
                    }.getOrDefault(withStreamCache)

                    if (bothReady) {
                        cachedFactory.set(resolved)
                    }
                    resolved
                }
            }
            factory.createDataSource()
        }
    }

    @Synchronized
    fun syncCompletedIds(ids: Collection<String>) {
        completedDownloadIds = ids.toSet()
    }

    @Synchronized
    fun markCompleted(videoId: String) {
        completedDownloadIds = completedDownloadIds + videoId
    }

    @Synchronized
    fun unmarkCompleted(videoId: String) {
        completedDownloadIds = completedDownloadIds - videoId
    }

    fun hasCachedDownloadBytes(videoId: String): Boolean =
        runCatching {
            val spans = downloadCache.getCachedSpans(videoId)
            if (spans.isEmpty()) return@runCatching false
            var totalBytes = 0L
            var startsAtZero = false
            for (span in spans) {
                if (!span.isCached) continue
                val file = span.file
                if (file != null && (!file.exists() || file.length() <= 0L || (span.length > 0L && file.length() < span.length))) {
                    return@runCatching false
                }
                if (span.length > 0L) {
                    if (span.position == 0L) {
                        startsAtZero = true
                    }
                    totalBytes += span.length
                }
            }
            if (!startsAtZero || totalBytes <= 0L) return@runCatching false
            val expectedContentLength = ContentMetadata.getContentLength(downloadCache.getContentMetadata(videoId))
            expectedContentLength <= 0L || totalBytes >= expectedContentLength
        }.getOrDefault(false)

    /**
     * O(1) main-thread-safe check against verified completed download IDs (disk existence is
     * verified off-main during startup sync, reconciliation, and download completion).
     */
    fun isDownloadCompleted(videoId: String): Boolean =
        videoId in completedDownloadIds

    /** Disk-backed verification for IO-thread callers (enqueue/reconcile). */
    fun isDownloadCompletedVerified(videoId: String): Boolean =
        videoId in completedDownloadIds && hasCachedDownloadBytes(videoId)

    /**
     * Reclaims cached keys in [downloadCache] that are no longer tracked in Room or Media3
     * (e.g. partial files abandoned after a crash before cleanup ran).
     */
    fun reclaimOrphanDownloadKeys(retainedIds: Set<String>): Int =
        runCatching {
            var reclaimed = 0
            downloadCache.keys.toList().forEach { key ->
                if (key !in retainedIds) {
                    runCatching {
                        downloadCache.removeResource(key)
                        reclaimed++
                    }
                }
            }
            reclaimed
        }.getOrDefault(0)

    fun isStreamCached(videoId: String): Boolean =
        streamCacheLazy.isInitialized() && streamCacheEvictor.containsKey(videoId)

    fun evictStreamTrack(videoId: String) {
        runCatching { streamCache.removeResource(videoId) }
    }

    fun streamCacheSizeBytes(): Long =
        runCatching { streamCache.cacheSpace }.getOrDefault(0L)

    fun downloadCacheSizeBytes(): Long =
        runCatching { downloadCache.cacheSpace }.getOrDefault(0L)

    fun availableDownloadStorageBytes(): Long =
        runCatching { StatFs(downloadDir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)

    fun clearStreamCache() {
        runCatching {
            streamCache.keys.toList().forEach { key ->
                streamCache.removeResource(key)
            }
        }
    }

    fun removeDownload(videoId: String) {
        unmarkCompleted(videoId)
        runCatching { downloadCache.removeResource(videoId) }
    }

    companion object {
        private const val TAG = "AudioCacheProvider"
        private const val DEFAULT_STREAM_CACHE_BYTES = 512L * 1024L * 1024L
        internal const val DEFAULT_HTTP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"

        /**
         * Returns `false` for environmental/transient errors (lock conflict, disk full, read-only
         * filesystem, permission denied, SQLite lock) so permanent offline downloads are never
         * wiped when storage is temporarily unavailable.
         */
        internal fun shouldWipeCacheOnInitFailure(err: Throwable): Boolean {
            val chain = generateSequence(err) { it.cause }.take(12)
            for (t in chain) {
                if (t is Error || t is SecurityException || t is AccessDeniedException) return false
                val className = t.javaClass.name
                if (
                    className.contains("SQLiteFull", ignoreCase = true) ||
                    className.contains("SQLiteDiskIO", ignoreCase = true) ||
                    className.contains("SQLiteOutOfMemory", ignoreCase = true) ||
                    className.contains("SQLiteBusy", ignoreCase = true) ||
                    className.contains("SQLiteDatabaseLocked", ignoreCase = true) ||
                    className.contains("SQLiteTableLocked", ignoreCase = true) ||
                    className.contains("SQLiteCantOpen", ignoreCase = true) ||
                    className.contains("SQLiteReadOnly", ignoreCase = true) ||
                    className.contains("SQLiteAccessPerm", ignoreCase = true)
                ) {
                    return false
                }
                val msg = t.message.orEmpty()
                if (
                    msg.contains("Another SimpleCache instance", ignoreCase = true) ||
                    msg.contains("ENOSPC", ignoreCase = true) ||
                    msg.contains("No space left", ignoreCase = true) ||
                    msg.contains("disk is full", ignoreCase = true) ||
                    msg.contains("disk I/O error", ignoreCase = true) ||
                    msg.contains("SQLITE_IOERR", ignoreCase = true) ||
                    msg.contains("SQLITE_BUSY", ignoreCase = true) ||
                    msg.contains("SQLITE_FULL", ignoreCase = true) ||
                    msg.contains("database is locked", ignoreCase = true) ||
                    msg.contains("Read-only file system", ignoreCase = true) ||
                    msg.contains("EROFS", ignoreCase = true) ||
                    msg.contains("Permission denied", ignoreCase = true) ||
                    msg.contains("EACCES", ignoreCase = true) ||
                    msg.contains("Too many open files", ignoreCase = true) ||
                    msg.contains("EMFILE", ignoreCase = true) ||
                    msg.contains("Failed to list cache directory", ignoreCase = true) ||
                    msg.contains("Failed to create cache directory", ignoreCase = true)
                ) {
                    return false
                }
            }
            return true
        }

        internal fun <T> openCacheDirSafely(
            dir: File,
            label: String,
            onWiped: () -> Unit = {},
            open: (File) -> T,
        ): T {
            dir.mkdirs()
            return try {
                open(dir)
            } catch (err: Throwable) {
                if (!shouldWipeCacheOnInitFailure(err)) throw err
                Log.w(TAG, "SimpleCache($label) init failed (${err.message}); wiping corrupt cache dir and retrying")
                runCatching {
                    dir.listFiles()?.forEach { it.deleteRecursively() }
                    dir.mkdirs()
                }
                onWiped()
                open(dir)
            }
        }

        internal fun migrateLegacyDirIfNeeded(legacy: File, target: File): File {
            val parent = target.parentFile
            val staging = if (parent != null) File(parent, "${target.name}.migrating") else null
            if (staging != null && staging.exists()) {
                runCatching { staging.deleteRecursively() }
            }
            if (legacy.isDirectory && legacy.absolutePath != target.absolutePath) {
                val legacyFiles = legacy.listFiles()
                if (!legacyFiles.isNullOrEmpty() && target.listFiles().isNullOrEmpty()) {
                    parent?.mkdirs()
                    if (target.exists() && target.listFiles().isNullOrEmpty()) {
                        target.delete()
                    }
                    if (legacy.renameTo(target)) {
                        return target
                    }
                    // Atomic cross-mount fallback: stage copy in a sibling temp dir first so a
                    // mid-copy crash never leaves a half-migrated target directory.
                    if (staging != null) {
                        val migrated = runCatching {
                            staging.mkdirs()
                            val copied = legacy.copyRecursively(staging, overwrite = true)
                            if (!copied) error("copyRecursively returned false")
                            if (target.exists() && target.listFiles().isNullOrEmpty()) {
                                target.delete()
                            }
                            if (!staging.renameTo(target)) {
                                error("staging renameTo target failed")
                            }
                            true
                        }.getOrElse { err ->
                            Log.w(TAG, "Atomic cache migration failed (${err.message}); preserving legacy dir")
                            runCatching { staging.deleteRecursively() }
                            false
                        }
                        if (migrated) {
                            legacy.deleteRecursively()
                            return target
                        }
                    }
                    return legacy
                }
            }
            return target.apply { mkdirs() }
        }
    }
}
