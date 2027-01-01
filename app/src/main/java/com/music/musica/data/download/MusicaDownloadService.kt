package com.music.musica.data.download

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.offline.Downloader
import androidx.media3.exoplayer.offline.DownloaderFactory
import androidx.media3.exoplayer.offline.ProgressiveDownloader
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.scheduler.Scheduler
import com.music.musica.MainActivity
import com.music.musica.MusicaApplication
import com.music.musica.R
import com.music.musica.core.settings.SettingsStore
import com.music.musica.data.stream.ChunkedDataSource
import com.music.musica.data.stream.StreamResolver
import com.music.musica.playback.MusicaPlaybackService
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Official Media3 foreground [DownloadService] (`foregroundServiceType="dataSync"`).
 *
 * Resolves `musica://track/{videoId}` URIs dynamically using the user's configured
 * `downloadQuality` ceiling and fetches audio through [AudioCacheProvider.chunkedHttpFactory]
 * so offline downloads run at full speed and survive screen-off / backgrounding.
 */
@OptIn(UnstableApi::class)
class MusicaDownloadService : DownloadService(
    FOREGROUND_NOTIFICATION_ID,
    DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL,
    CHANNEL_ID,
    R.string.downloads_notification_channel,
    0,
) {
    override fun getDownloadManager(): DownloadManager {
        val container = (application as MusicaApplication).container
        // Ensure DownloadRepository attaches its listener even when MusicaDownloadService starts
        // in a background process (e.g. PlatformScheduler / reboot) before any UI opens.
        container.appScope.launch { container.downloadRepository }
        return container.downloadManager
    }

    override fun getScheduler(): Scheduler? {
        // Media3 1.11.1 DownloadService only calls getScheduler() on API < 31 where background FGS is allowed.
        return runCatching {
            PlatformScheduler(this, DOWNLOAD_SCHEDULER_JOB_ID)
        }.getOrNull()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return try {
            val result = super.onStartCommand(intent, flags, startId)
            val startedForeground = intent?.getBooleanExtra(KEY_FOREGROUND, false) == true ||
                intent?.action == ACTION_DOWNLOAD_RESTART
            if (startedForeground) {
                dataSyncTimedOut = false
            }
            result
        } catch (err: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && err is ForegroundServiceStartNotAllowedException) {
                Log.w(TAG, "dataSync FGS start not allowed (action=${intent?.action})", err)
                val wasTimedOut = dataSyncTimedOut
                dataSyncTimedOut = true
                runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
                if (shouldKeepDownloadsRunningOnFgsDenied(intent?.action, wasTimedOut)) {
                    // User-initiated foreground add/resume or Media3 ACTION_RESTART during
                    // foreground in-process fallback: keep downloads running instead of re-pausing.
                    runCatching { getDownloadManager().resumeDownloads() }
                } else {
                    runCatching { getDownloadManager().pauseDownloads() }
                }
                stopSelf()
                START_NOT_STICKY
            } else {
                throw err
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "dataSync foreground service timeout reached (fgsType=$fgsType); pausing downloads")
        dataSyncTimedOut = true
        runCatching { getDownloadManager().pauseDownloads() }
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        super.onTimeout(startId, fgsType)
    }

    override fun getForegroundNotification(
        downloads: MutableList<Download>,
        notMetRequirements: Int,
    ): Notification {
        ensureChannel(this)

        val activeDownloads = downloads.filter {
            it.state == Download.STATE_DOWNLOADING ||
                it.state == Download.STATE_QUEUED ||
                it.state == Download.STATE_RESTARTING
        }
        val totalCount = activeDownloads.size.coerceAtLeast(1)
        val completedInBatch = downloads.count { it.state == Download.STATE_COMPLETED }
        val batchTotal = (activeDownloads.size + completedInBatch).coerceAtLeast(totalCount)
        val currentIndex = (completedInBatch + 1).coerceAtMost(batchTotal)

        val percentValues = activeDownloads.map { it.percentDownloaded }.filter { it >= 0f }
        val hasDeterminateProgress = percentValues.isNotEmpty()
        val overallPercent = if (hasDeterminateProgress) {
            percentValues.average().roundToInt().coerceIn(0, 100)
        } else {
            0
        }

        val waitingForWifi = (notMetRequirements and Requirements.NETWORK_UNMETERED) != 0
        val contentText = if (waitingForWifi) {
            getString(R.string.downloads_notification_waiting_wifi)
        } else {
            getString(R.string.downloads_notification_progress, currentIndex, batchTotal, overallPercent)
        }

        val launchIntent = Intent(this, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_musica)
            .setContentTitle(getString(R.string.downloads_title))
            .setContentText(contentText)
            .setContentIntent(contentIntent)
            .setProgress(100, overallPercent, waitingForWifi || !hasDeterminateProgress)
            .setOngoing(activeDownloads.isNotEmpty())
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val TAG = "MusicaDownloadService"
        private const val FOREGROUND_NOTIFICATION_ID = 2042
        private const val DOWNLOAD_SCHEDULER_JOB_ID = 2043
        private const val CHANNEL_ID = "musica_downloads_channel"
        private const val ACTION_DOWNLOAD_RESTART = "androidx.media3.exoplayer.downloadService.action.RESTART"
        private const val MAX_PARALLEL_DOWNLOADS = 2

        @Volatile
        private var dataSyncTimedOut: Boolean = false

        internal fun shouldKeepDownloadsRunningOnFgsDenied(
            action: String?,
            wasAlreadyTimedOut: Boolean,
        ): Boolean = action == ACTION_RESUME_DOWNLOADS ||
            action == ACTION_ADD_DOWNLOAD ||
            (wasAlreadyTimedOut && action == ACTION_DOWNLOAD_RESTART)

        fun isDataSyncTimedOut(): Boolean = dataSyncTimedOut

        fun clearDataSyncTimedOut() {
            dataSyncTimedOut = false
        }

        internal fun setDataSyncTimedOutForTesting(timedOut: Boolean) {
            dataSyncTimedOut = timedOut
        }

        internal data class DownloadRendition(
            val contentLength: Long?,
            val itag: String?,
            val mimeType: String?,
        )

        internal fun extractRendition(url: String, mimeType: String?): DownloadRendition {
            val clen = ChunkedDataSource.extractContentLengthFromUrl(url)
            val itag = url.toHttpUrlOrNull()?.queryParameter("itag")?.takeIf { it.isNotBlank() }
            val normalizedMime = mimeType?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            return DownloadRendition(
                contentLength = clen,
                itag = itag,
                mimeType = normalizedMime,
            )
        }

        /**
         * Returns true when a resumed download resolves to a different container/bitrate/length
         * rendition than the bytes already written into `downloadCache`, preventing cross-rendition
         * byte splicing (e.g. Opus head + AAC tail -> corrupt file).
         */
        internal fun isRenditionMismatch(
            previous: DownloadRendition?,
            cachedContentLength: Long,
            incoming: DownloadRendition,
        ): Boolean {
            if (cachedContentLength > 0L && incoming.contentLength != null && incoming.contentLength != cachedContentLength) {
                return true
            }
            if (previous != null) {
                if (previous.contentLength != null && incoming.contentLength != null &&
                    previous.contentLength != incoming.contentLength
                ) {
                    return true
                }
                if (previous.itag != null && incoming.itag != null && previous.itag != incoming.itag) {
                    return true
                }
                if (previous.mimeType != null && incoming.mimeType != null && previous.mimeType != incoming.mimeType) {
                    return true
                }
            }
            return false
        }

        internal fun hasMissingCachedPrefix(dataSpecPosition: Long, cachedPrefixBytes: Long): Boolean =
            dataSpecPosition > 0L && cachedPrefixBytes < dataSpecPosition

        private class FreshProgressiveDownloader(
            private val mediaItem: MediaItem,
            private val cacheDataSourceFactory: CacheDataSource.Factory,
            private val executor: Executor,
        ) : Downloader {
            @Volatile
            private var active: ProgressiveDownloader? = null

            @Volatile
            private var canceled = false

            override fun download(progressListener: Downloader.ProgressListener?) {
                if (canceled) throw InterruptedException("Download canceled")
                // Instantiate a fresh ProgressiveDownloader (and CacheWriter) per attempt so
                // retries after a rendition-mismatch cache clear always restart from byte 0.
                val downloader = ProgressiveDownloader(mediaItem, cacheDataSourceFactory, executor)
                active = downloader
                try {
                    if (canceled) {
                        downloader.cancel()
                        throw InterruptedException("Download canceled")
                    }
                    downloader.download(progressListener)
                } finally {
                    active = null
                }
            }

            override fun cancel() {
                canceled = true
                active?.cancel()
            }

            override fun remove() {
                ProgressiveDownloader(mediaItem, cacheDataSourceFactory, executor).remove()
            }
        }

        fun requirementsForWifiOnly(wifiOnly: Boolean): Requirements =
            Requirements(if (wifiOnly) Requirements.NETWORK_UNMETERED else Requirements.NETWORK)

        fun createDownloadManager(
            context: Context,
            cacheProvider: AudioCacheProvider,
            streamResolver: StreamResolver,
            downloadQualityKbpsProvider: () -> Int,
            wifiOnlyProvider: () -> Boolean,
        ): DownloadManager {
            val renditionByVideoId = ConcurrentHashMap<String, DownloadRendition>()
            val downloadHttpFactory = ChunkedDataSource.Factory(
                upstream = cacheProvider.upstreamHttpFactory,
                onHttpRefused = { uri, responseCode ->
                    if (responseCode == 403 || responseCode == 404 || responseCode == 410) {
                        streamResolver.onStreamRefusedByUrl(uri.toString())
                    }
                },
            )
            val resolvingFactory = ResolvingDataSource.Factory(
                downloadHttpFactory,
                object : ResolvingDataSource.Resolver {
                    override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
                        val uri = dataSpec.uri
                        if (uri.scheme != MusicaPlaybackService.MUSICA_SCHEME) return dataSpec
                        val videoId = uri.lastPathSegment
                            ?: throw IOException("Missing videoId in download URI: $uri")

                        // Guard against Media3 CacheWriter retrying at stale position P > 0 after
                        // partial cache eviction (which would silently produce a headless audio file).
                        if (dataSpec.position > 0L) {
                            val cachedPrefix = runCatching {
                                cacheProvider.downloadCache.getCachedBytes(videoId, 0L, dataSpec.position)
                            }.getOrDefault(0L)
                            if (hasMissingCachedPrefix(dataSpec.position, cachedPrefix)) {
                                runCatching { cacheProvider.downloadCache.removeResource(videoId) }
                                renditionByVideoId.remove(videoId)
                                throw IOException(
                                    "Download resume offset ${dataSpec.position} lacks cached prefix ($cachedPrefix bytes) for $videoId; restarting from byte 0",
                                )
                            }
                        } else {
                            val leftoverSpans = runCatching {
                                cacheProvider.downloadCache.getCachedSpans(videoId)
                            }.getOrDefault(emptySet())
                            if (leftoverSpans.isNotEmpty()) {
                                // Headless non-zero spans left behind when byte 0 is missing would cause
                                // CacheWriter to splice new bytes [0..holeEnd) onto an incompatible tail.
                                runCatching { cacheProvider.downloadCache.removeResource(videoId) }
                                renditionByVideoId.remove(videoId)
                                throw IOException(
                                    "Download at offset 0 found headless cached spans for $videoId; cleared partial cache for clean restart",
                                )
                            }
                        }

                        val maxKbps = downloadQualityKbpsProvider()
                        // Dedicated uncached download resolve: never reads/writes playback StreamResolver.cache
                        // and always probes before streaming bytes into downloadCache.
                        val resolved = runBlocking {
                            streamResolver.resolveForDownload(
                                videoId = videoId,
                                maxKbps = maxKbps,
                                forceRefresh = false,
                            )
                        }.getOrElse { err ->
                            throw IOException("Failed to resolve download stream for $videoId", err)
                        }

                        val incomingRendition = extractRendition(resolved.url, resolved.mimeType)
                        val cachedLen = runCatching {
                            ContentMetadata.getContentLength(cacheProvider.downloadCache.getContentMetadata(videoId))
                        }.getOrDefault(-1L)
                        val hasPartialBytes = dataSpec.position > 0L || cacheProvider.hasCachedDownloadBytes(videoId)
                        val previousRendition = renditionByVideoId[videoId]

                        if (hasPartialBytes && isRenditionMismatch(previousRendition, cachedLen, incomingRendition)) {
                            // Never splice mismatched bytes onto an incompatible partial cache entry.
                            runCatching { cacheProvider.downloadCache.removeResource(videoId) }
                            renditionByVideoId.remove(videoId)
                            throw IOException(
                                "Download rendition changed mid-resume for $videoId; cleared partial cache for clean restart",
                            )
                        }

                        if (renditionByVideoId.size >= 128) {
                            renditionByVideoId.keys.firstOrNull()?.let { renditionByVideoId.remove(it) }
                        }
                        renditionByVideoId[videoId] = incomingRendition

                        val headers = dataSpec.httpRequestHeaders.toMutableMap().apply {
                            putAll(resolved.headers)
                            if (keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                                put("User-Agent", AudioCacheProvider.DEFAULT_HTTP_USER_AGENT)
                            }
                        }
                        return dataSpec.buildUpon()
                            .setUri(resolved.url.toUri())
                            .setKey(videoId)
                            .setHttpRequestHeaders(headers)
                            .build()
                    }
                },
            )

            val initialWifiOnly = if (SettingsStore.hasWifiOnlyDownloadsMirror(context)) {
                SettingsStore.readWifiOnlyDownloadsSync(context)
            } else {
                wifiOnlyProvider()
            }

            val downloadExecutor = Executors.newFixedThreadPool(MAX_PARALLEL_DOWNLOADS)
            val cacheDataSourceFactory = CacheDataSource.Factory()
                .setCache(cacheProvider.downloadCache)
                .setUpstreamDataSourceFactory(resolvingFactory)
            val downloaderFactory = DownloaderFactory { request: DownloadRequest ->
                FreshProgressiveDownloader(
                    mediaItem = request.toMediaItem(),
                    cacheDataSourceFactory = cacheDataSourceFactory,
                    executor = downloadExecutor,
                )
            }

            return DownloadManager(
                context,
                DefaultDownloadIndex(cacheProvider.databaseProvider),
                downloaderFactory,
            ).apply {
                maxParallelDownloads = MAX_PARALLEL_DOWNLOADS
                requirements = requirementsForWifiOnly(initialWifiOnly)
            }
        }

        private fun ensureChannel(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.downloads_notification_channel),
                        NotificationManager.IMPORTANCE_LOW,
                    ),
                )
            }
        }
    }
}
