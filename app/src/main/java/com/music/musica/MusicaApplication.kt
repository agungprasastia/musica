package com.music.musica

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.DownloadManager
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okio.Path.Companion.toOkioPath
import com.music.musica.core.auth.KeystoreAuthStore
import com.music.musica.core.database.CachedLyricsEntity
import com.music.musica.core.database.MusicaDatabase
import com.music.musica.core.model.LyricsSourceId
import com.music.musica.core.model.Song
import com.music.musica.core.network.HttpClients
import com.music.musica.core.network.NetworkMonitor
import com.music.musica.core.network.NetworkType
import com.music.musica.core.settings.SettingsStore
import com.music.musica.core.settings.UserSettings
import com.music.musica.data.download.AudioCacheProvider
import com.music.musica.data.download.DownloadRepository
import com.music.musica.data.download.MusicaDownloadService
import com.music.musica.data.innertube.InnertubeTrackingTransport
import com.music.musica.data.innertube.MusicaInnertubeClient
import com.music.musica.data.innertube.PlaybackTracker
import com.music.musica.data.lyrics.BetterLyricsPortatoProvider
import com.music.musica.data.lyrics.BetterLyricsProvider
import com.music.musica.data.lyrics.BiniLyricsProvider
import com.music.musica.data.lyrics.GeniusProvider
import com.music.musica.data.lyrics.KuGouProvider
import com.music.musica.data.lyrics.LrcRedProvider
import com.music.musica.data.lyrics.LrclibProvider
import com.music.musica.data.lyrics.LyricLine
import com.music.musica.data.lyrics.LyricsPlusProvider
import com.music.musica.data.lyrics.LyricsRepository
import com.music.musica.data.lyrics.LyricsResult
import com.music.musica.data.lyrics.LyricsTranslationEngine
import com.music.musica.data.lyrics.MusixmatchProvider
import com.music.musica.data.lyrics.UnisonProvider
import com.music.musica.data.lyrics.YouTubeCaptionsProvider
import com.music.musica.data.lyrics.YouTubeLyricsProvider
import com.music.musica.data.repository.ArtistPortraitResolver
import com.music.musica.data.repository.LibraryRepository
import com.music.musica.data.repository.TopPicksCacheStore
import com.music.musica.data.repository.TopPicksEngine
import com.music.musica.data.repository.YtMusicRepository
import com.music.musica.data.repository.YtMusicTopPicksDataSource
import com.music.musica.data.stream.InnerTubeXSource
import com.music.musica.data.stream.NewPipeFallbackSource
import com.music.musica.data.stream.PoTokenWebViewProvider
import com.music.musica.data.stream.StreamResolver
import com.music.musica.data.update.AppUpdateChecker
import com.music.musica.playback.AutoplayController
import com.music.musica.playback.LastPlayedStore
import com.music.musica.playback.MusicaPlaybackService
import com.music.musica.playback.PlayHistorySessionTracker
import com.music.musica.playback.PlayerController
import com.music.musica.playback.SharedPrefsSleepTimerStore
import com.music.musica.playback.SleepTimerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import java.util.Locale

@OptIn(UnstableApi::class, ExperimentalCoroutinesApi::class)
class AppContainer(context: Context) {

    val appContext: Context = context.applicationContext
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val historyScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    val settingsStore: SettingsStore = SettingsStore(appContext)
    val loadedSettings: StateFlow<UserSettings?> = settingsStore.settings.stateIn(
        scope = appScope,
        started = SharingStarted.Eagerly,
        initialValue = null,
    )
    val settingsState: StateFlow<UserSettings> = loadedSettings
        .map { it ?: UserSettings() }
        .stateIn(
            scope = appScope,
            started = SharingStarted.Eagerly,
            initialValue = UserSettings(),
        )

    val authStore: KeystoreAuthStore = KeystoreAuthStore(appContext)
    val networkMonitor: NetworkMonitor = NetworkMonitor(appContext)
    val updateChecker: AppUpdateChecker by lazy { AppUpdateChecker() }
    val database: MusicaDatabase = MusicaDatabase.build(appContext)
    val audioCacheProvider: AudioCacheProvider = AudioCacheProvider(appContext)

    val downloadManager: DownloadManager by lazy {
        MusicaDownloadService.createDownloadManager(
            context = appContext,
            cacheProvider = audioCacheProvider,
            streamResolver = streamResolver,
            downloadQualityKbpsProvider = { settingsState.value.downloadQuality.maxKbps },
            wifiOnlyProvider = { settingsState.value.wifiOnlyDownloads },
        )
    }

    private fun resolvedYtLanguage(): String {
        val raw = settingsState.value.appLanguage.tag.ifBlank {
            Locale.getDefault().language
        }.trim().lowercase(Locale.ROOT)
        return when (raw) {
            "in" -> "id"
            "iw" -> "he"
            "ji" -> "yi"
            "" -> "en"
            else -> raw
        }
    }

    val innertubeClient: MusicaInnertubeClient = MusicaInnertubeClient(
        cookieProvider = { authStore.currentCookie },
        visitorDataProvider = { authStore.getVisitorData() },
        onVisitorDataUpdated = { authStore.saveVisitorData(it) },
        languageProvider = ::resolvedYtLanguage,
        regionProvider = { Locale.getDefault().country.ifBlank { "US" } },
    )

    val ytMusicRepository: YtMusicRepository = YtMusicRepository(innertubeClient)

    val artistPortraitResolver: ArtistPortraitResolver by lazy { ArtistPortraitResolver() }
    val topPicksCacheStore: TopPicksCacheStore by lazy { TopPicksCacheStore(appContext) }
    val topPicksEngine: TopPicksEngine by lazy {
        TopPicksEngine(
            dataSource = YtMusicTopPicksDataSource(ytMusicRepository),
            portraitLookup = artistPortraitResolver,
        )
    }

    val libraryRepository: LibraryRepository = LibraryRepository(
        db = database,
        ytMusicRepository = ytMusicRepository,
        isSignedIn = { authStore.isSignedIn },
    )

    private val poTokenProviderLazy = lazy { PoTokenWebViewProvider(appContext) }
    private val poTokenProvider: PoTokenWebViewProvider by poTokenProviderLazy

    fun evictIdlePoTokenWebView() {
        if (poTokenProviderLazy.isInitialized()) {
            poTokenProvider.evictIfIdle()
        }
    }

    val innerTubeXSource: InnerTubeXSource by lazy {
        InnerTubeXSource(
            context = appContext,
            cookieProvider = { authStore.currentCookie },
            visitorDataProvider = { authStore.getVisitorData() },
            languageProvider = ::resolvedYtLanguage,
            regionProvider = { Locale.getDefault().country.ifBlank { "US" } },
            tokenProvider = poTokenProvider,
        )
    }

    val streamResolver: StreamResolver by lazy {
        StreamResolver(
            primary = innerTubeXSource,
            fallback = NewPipeFallbackSource(),
            qualityKbpsProvider = {
                val s = settingsState.value
                when (networkMonitor.networkType.value) {
                    NetworkType.CELLULAR -> s.cellularQuality.maxKbps
                    else -> s.wifiQuality.maxKbps
                }
            },
            probeOnFirstResolve = false,
        )
    }

    val downloadRepository: DownloadRepository by lazy {
        DownloadRepository(
            appContext = appContext,
            db = database,
            libraryRepository = libraryRepository,
            streamResolver = streamResolver,
            cacheProvider = audioCacheProvider,
            downloadManagerProvider = { downloadManager },
            downloadQualityKbpsProvider = { settingsState.value.downloadQuality.maxKbps },
        )
    }

    val lyricsTranslationEngine: LyricsTranslationEngine by lazy {
        LyricsTranslationEngine(
            cacheDir = appContext.cacheDir,
        )
    }

    val lyricsRepository: LyricsRepository by lazy {
        LyricsRepository(
            providers = listOf(
                LrcRedProvider(),
                BiniLyricsProvider(),
                BetterLyricsProvider(),
                BetterLyricsPortatoProvider(),
                LyricsPlusProvider(),
                UnisonProvider(),
                YouTubeCaptionsProvider(innertubeClient),
                YouTubeLyricsProvider(innertubeClient),
                KuGouProvider(),
                LrclibProvider(),
                MusixmatchProvider(),
                GeniusProvider(),
            ),
            cacheRead = { videoId ->
                database.lyricsCacheDao().get(videoId)?.let { cached ->
                    val lines = runCatching {
                        HttpClients.json.decodeFromString<List<LyricLine>>(cached.payloadJson)
                    }.onFailure { err ->
                        Log.w(TAG, "Failed to decode cached lyrics for $videoId: ${err.message}")
                    }.getOrDefault(emptyList())
                    val source = runCatching { LyricsSourceId.valueOf(cached.sourceName) }
                        .onFailure { err ->
                            Log.w(TAG, "Unknown cached lyrics source '${cached.sourceName}' for $videoId: ${err.message}")
                        }
                        .getOrDefault(LyricsSourceId.LRCLIB)
                    if (lines.isEmpty()) null
                    else LyricsResult(
                        source = source,
                        lines = lines,
                        isSynced = cached.isSynced,
                        isWordSynced = cached.isWordSynced,
                        offsetMs = cached.offsetMs,
                    )
                }
            },
            cacheWrite = { videoId, result ->
                database.lyricsCacheDao().upsert(
                    CachedLyricsEntity(
                        videoId = videoId,
                        sourceName = result.source.name,
                        isSynced = result.isSynced,
                        isWordSynced = result.isWordSynced,
                        payloadJson = HttpClients.json.encodeToString(result.lines),
                        offsetMs = result.offsetMs,
                    ),
                )
            },
            offsetWrite = { videoId, offsetMs ->
                database.lyricsCacheDao().updateOffset(videoId, offsetMs)
            },
        )
    }

    val autoplayController: AutoplayController by lazy { AutoplayController(ytMusicRepository) }
    val playbackTracker: PlaybackTracker by lazy {
        PlaybackTracker(
            transport = InnertubeTrackingTransport(innertubeClient),
            isSignedIn = { authStore.isSignedIn },
            isOnline = { networkMonitor.isOnline },
            isSyncEnabled = { settingsState.value.syncPlaybackHistoryToYtm },
        )
    }
    val lastPlayedStore: LastPlayedStore = LastPlayedStore(appContext)
    val playerController: PlayerController = PlayerController(appContext)

    val sleepTimerManager: SleepTimerManager by lazy {
        SleepTimerManager(
            store = SharedPrefsSleepTimerStore(appContext),
            onTimerFinished = { playerController.pauseForSleepTimer() },
            onStateChanged = { state ->
                playerController.updateSleepTimerUi(state.remainingMs, state.stopAfterCurrentTrack)
            },
        )
    }

    val playHistorySessionTracker: PlayHistorySessionTracker by lazy {
        PlayHistorySessionTracker(
            onInsertSession = { song, playedAtMs, initialMs ->
                libraryRepository.startPlaySession(song, playedAtMs, initialMs)
            },
            onUpdateDuration = { rowId, listenedMs ->
                libraryRepository.updatePlaySessionDuration(rowId, listenedMs)
            },
            onFindLatestSession = {
                libraryRepository.getLatestPlaySession()
            },
            onRefreshSession = { rowId, playedAtMs, listenedMs ->
                libraryRepository.refreshPlaySession(rowId, playedAtMs, listenedMs)
            },
        )
    }

    fun onTrackSessionStarted(
        sessionToken: Long,
        song: Song,
        resumeExisting: Boolean = false,
    ) {
        historyScope.launch {
            runCatching {
                playHistorySessionTracker.onSessionStarted(
                    sessionToken = sessionToken,
                    song = song,
                    resumeExisting = resumeExisting,
                )
            }
                .onFailure { err -> Log.w(TAG, "Failed to record session start for ${song.videoId}: ${err.message}") }
        }
    }

    fun onTrackSessionProgress(sessionToken: Long, song: Song, listenedMs: Long, finalize: Boolean) {
        historyScope.launch {
            runCatching {
                playHistorySessionTracker.onSessionProgress(
                    sessionToken = sessionToken,
                    song = song,
                    listenedMs = listenedMs,
                    finalize = finalize,
                )
            }.onFailure { err ->
                Log.w(TAG, "Failed to checkpoint play session for ${song.videoId}: ${err.message}")
            }
        }
    }

    fun onTrackPlayed(song: Song, listenedMs: Long) {
        historyScope.launch {
            runCatching { libraryRepository.recordPlay(song, listenedMs) }
                .onFailure { err -> Log.w(TAG, "Failed to record play history for ${song.videoId}: ${err.message}") }
        }
    }

    fun readPackageFirstInstallTimeMs(): Long = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.packageManager.getPackageInfo(
                appContext.packageName,
                PackageManager.PackageInfoFlags.of(0L),
            ).firstInstallTime
        } else {
            @Suppress("DEPRECATION")
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).firstInstallTime
        }
    }.getOrDefault(0L)

    companion object {
        private const val TAG = "MusicaAppContainer"
    }

    init {
        appScope.launch {
            val installMs = readPackageFirstInstallTimeMs()
            if (installMs > 0L) {
                settingsStore.ensureMemberSinceAtMost(installMs)
            }
        }
        appScope.launch {
            innerTubeXSource.prewarmAsync()
        }
        appScope.launch {
            lastPlayedStore.load()?.let { snapshot ->
                MusicaPlaybackService.seedRestoredSnapshot(snapshot)
            }
        }
        appScope.launch {
            loadedSettings
                .filterNotNull()
                .map { it.audioCacheLimitMb to it.wifiOnlyDownloads }
                .distinctUntilChanged()
                .collect { (limitMb, wifiOnly) ->
                    audioCacheProvider.updateStreamCacheLimitMb(limitMb)
                    downloadRepository.applyWifiOnlyRequirement(wifiOnly)
                }
        }
    }
}

class MusicaApplication : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND && ::container.isInitialized) {
            container.evictIdlePoTokenWebView()
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { HttpClients.okHttp }))
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache").toOkioPath())
                    .maxSizeBytes(80L * 1024L * 1024L)
                    .build()
            }
            .build()
}
