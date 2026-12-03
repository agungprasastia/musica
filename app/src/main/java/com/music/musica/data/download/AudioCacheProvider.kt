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
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.music.musica.core.network.HttpClients
import com.music.musica.data.stream.ChunkedDataSource
import java.io.File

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
            SimpleCache(dir, NoOpCacheEvictor(), databaseProvider)
        }
    }

    private val streamCacheEvictor = DynamicLruCacheEvictor(DEFAULT_STREAM_CACHE_BYTES)

    val streamCache: SimpleCache by lazy {
        openCacheDirSafely(
            dir = streamCacheDir,
            label = "stream",
        ) { dir ->
            SimpleCache(dir, streamCacheEvictor, databaseProvider)
        }
    }

    fun updateStreamCacheLimitMb(limitMb: Int) {
        val clampedBytes = limitMb.coerceIn(128, 4096).toLong() * 1024L * 1024L
        streamCacheEvictor.maxBytes = clampedBytes
        runCatching { streamCacheEvictor.applyNow(streamCache) }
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

    fun buildPlaybackDataSourceFactory(upstream: DataSource.Factory): DataSource.Factory {
        val streamCached = CacheDataSource.Factory()
            .setCache(streamCache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

        return CacheDataSource.Factory()
            .setCache(downloadCache)
            .setUpstreamDataSourceFactory(streamCached)
            .setCacheWriteDataSinkFactory(null)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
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
                if (file != null && (!file.exists() || file.length() <= 0L)) {
                    return@runCatching false
                }
                if (span.length > 0L) {
                    if (span.position == 0L) {
                        startsAtZero = true
                    }
                    totalBytes += span.length
                }
            }
            startsAtZero && totalBytes > 0L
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
        runCatching { streamCache.getCachedSpans(videoId).isNotEmpty() }.getOrDefault(false)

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
                val isLockConflict = err.message?.contains("Another SimpleCache instance", ignoreCase = true) == true
                if (isLockConflict) throw err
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
                            runCatching { legacy.deleteRecursively() }
                            return target
                        }
                    }
                    return target.apply { mkdirs() }
                }
            }
            return target.apply { mkdirs() }
        }
    }
}
