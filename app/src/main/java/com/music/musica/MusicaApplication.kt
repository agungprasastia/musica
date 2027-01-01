package com.music.musica

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.Log as Media3Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadService
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.allowHardware
import coil3.request.crossfade
import okio.Path.Companion.toOkioPath
import com.music.musica.data.YouTubeThumbnailFallback
import com.music.musica.ui.components.clearBackdropCaches
import com.music.musica.ui.components.clearBlurredArtworkCache
import com.music.musica.ui.theme.clearArtworkPaletteCache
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(UnstableApi::class, ExperimentalCoroutinesApi::class)
class AppContainer(context: Context) {

    val appContext: Context = context.applicationContext
    private val scopeErrorHandler = CoroutineExceptionHandler { _, err ->
        Log.e(TAG, "Uncaught AppContainer coroutine error", err)
    }
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + scopeErrorHandler)
    private val historyScope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1) + scopeErrorHandler)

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

    val authStore: KeystoreAuthStore = KeystoreAuthStore(appContext, eagerLoad = false)

    /**
     * Ensures persisted auth credentials are decrypted when accessed from background/worker
     * threads (e.g. cold-start DownloadService or PlaybackService resumption) without ever
     * triggering Keystore2 IPC on the Main thread.
     */
    private fun ensureAuthLoadedOffMain() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            authStore.ensureLoaded()
        }
    }
    val networkMonitor: NetworkMonitor = NetworkMonitor(appContext)
    val updateChecker: AppUpdateChecker by lazy { AppUpdateChecker() }
    val database: MusicaDatabase = MusicaDatabase.build(appContext)
    val audioCacheProvider: AudioCacheProvider = AudioCacheProvider(
        context = appContext,
        onPlaybackHttpRefused = { uri, responseCode ->
            if (responseCode == 403 || responseCode == 404 || responseCode == 410) {
                streamResolver.onStreamRefusedByUrl(uri.toString())
            }
        },
    )

    private val downloadManagerLazy = lazy {
        MusicaDownloadService.createDownloadManager(
            context = appContext,
            cacheProvider = audioCacheProvider,
            streamResolver = streamResolver,
            downloadQualityKbpsProvider = { settingsState.value.downloadQuality.maxKbps },
            wifiOnlyProvider = {
                settingsStore.readWifiOnlyDownloadsSync(
                    defaultWhenUnset = loadedSettings.value?.wifiOnlyDownloads ?: true,
                )
            },
        )
    }
    val downloadManager: DownloadManager by downloadManagerLazy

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

    val newPipeFallbackSource: NewPipeFallbackSource by lazy { NewPipeFallbackSource() }

    val innertubeClient: MusicaInnertubeClient = MusicaInnertubeClient(
        cookieProvider = {
            ensureAuthLoadedOffMain()
            authStore.currentCookie
        },
        visitorDataProvider = {
            ensureAuthLoadedOffMain()
            authStore.getVisitorData()
        },
        onVisitorDataUpdated = { authStore.saveVisitorData(it) },
        languageProvider = ::resolvedYtLanguage,
        regionProvider = { Locale.getDefault().country.ifBlank { "US" } },
        signatureTimestampProvider = { videoId -> newPipeFallbackSource.signatureTimestamp(videoId) },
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
        isSignedIn = {
            ensureAuthLoadedOffMain()
            authStore.isSignedIn
        },
    )

    private val poTokenProviderLazy = lazy { PoTokenWebViewProvider(appContext) }
    private val poTokenProvider: PoTokenWebViewProvider by poTokenProviderLazy

    fun evictIdlePoTokenWebView() {
        if (poTokenProviderLazy.isInitialized()) {
            poTokenProvider.evictIfIdle()
        }
    }

    fun resetPoTokenForSessionChange() {
        if (poTokenProviderLazy.isInitialized()) {
            poTokenProvider.resetForSessionChange()
        }
    }

    fun clearLastPlayedSnapshot() {
        val gen = lastPlayedStore.nextGeneration()
        appScope.launch {
            lastPlayedStore.clearIfLatest(gen)
        }
    }

    private val pendingTimedOutResumeListenerAttached = AtomicBoolean(false)

    fun applyWifiOnlyRequirement(wifiOnly: Boolean) {
        // Only notify a live DownloadManager; cold-start creation reads SettingsStore's sync mirror
        // directly, avoiding opening SimpleCache/SQLite on the Main thread via startService().
        if (downloadManagerLazy.isInitialized()) {
            appScope.launch(Dispatchers.Main.immediate) {
                runCatching {
                    downloadManager.requirements = MusicaDownloadService.requirementsForWifiOnly(wifiOnly)
                }
            }
        }
    }

    /**
     * Resumes queued downloads paused by Android 15's 6h `dataSync` timeout or background FGS
     * restriction once the user brings Musica back to the foreground.
     */
    fun resumeTimedOutDownloadsIfNeeded() {
        if (!MusicaDownloadService.isDataSyncTimedOut()) return
        if (!downloadManagerLazy.isInitialized()) {
            MusicaDownloadService.clearDataSyncTimedOut()
            return
        }
        appScope.launch(Dispatchers.Main.immediate) {
            val manager = runCatching { downloadManager }.getOrNull() ?: return@launch
            if (!manager.isInitialized) {
                // DownloadManager loads persisted downloads asynchronously via MSG_INITIALIZE;
                // wait for onInitialized() so currentDownloads is not prematurely observed empty.
                if (pendingTimedOutResumeListenerAttached.compareAndSet(false, true)) {
                    manager.addListener(object : DownloadManager.Listener {
                        override fun onInitialized(downloadManager: DownloadManager) {
                            downloadManager.removeListener(this)
                            pendingTimedOutResumeListenerAttached.set(false)
                            resumeTimedOutDownloadsIfNeeded()
                        }
                    })
                }
                return@launch
            }
            val hasPending = manager.currentDownloads.any { dl ->
                dl.state == Download.STATE_QUEUED ||
                    dl.state == Download.STATE_DOWNLOADING ||
                    dl.state == Download.STATE_RESTARTING
            }
            if (!hasPending) {
                // Always unpause DownloadManager before clearing the flag so future ACTION_ADD_DOWNLOAD
                // requests do not remain stuck in QUEUED at 0%.
                runCatching { manager.resumeDownloads() }
                MusicaDownloadService.clearDataSyncTimedOut()
                return@launch
            }
            val startedFgs = runCatching {
                DownloadService.sendResumeDownloads(
                    appContext,
                    MusicaDownloadService::class.java,
                    /* foreground = */ true,
                )
                true
            }.getOrDefault(false)
            if (!startedFgs) {
                runCatching { manager.resumeDownloads() }
            }
        }
    }

    val innerTubeXSource: InnerTubeXSource by lazy {
        InnerTubeXSource(
            context = appContext,
            cookieProvider = {
                ensureAuthLoadedOffMain()
                authStore.currentCookie
            },
            visitorDataProvider = {
                ensureAuthLoadedOffMain()
                authStore.getVisitorData()
            },
            authUserProvider = {
                ensureAuthLoadedOffMain()
                authStore.session.value?.authUser
            },
            dataSyncIdProvider = {
                ensureAuthLoadedOffMain()
                authStore.session.value?.let { s ->
                    s.delegatedSessionId?.takeIf { it.isNotBlank() }
                        ?: MusicaInnertubeClient.normalizeDataSyncId(s.dataSyncId)
                }
            },
            languageProvider = ::resolvedYtLanguage,
            regionProvider = { Locale.getDefault().country.ifBlank { "US" } },
            tokenProvider = poTokenProvider,
            onSessionReset = {
                if (poTokenProviderLazy.isInitialized()) {
                    poTokenProvider.resetForSessionChange()
                }
            },
        )
    }

    private val streamResolverLazy = lazy {
        StreamResolver(
            primary = innerTubeXSource,
            fallback = newPipeFallbackSource,
            qualityKbpsProvider = {
                val s = settingsState.value
                when (networkMonitor.networkType.value) {
                    NetworkType.CELLULAR -> s.cellularQuality.maxKbps
                    else -> s.wifiQuality.maxKbps
                }
            },
            probeOnFirstResolve = true,
            isSignedInProvider = {
                ensureAuthLoadedOffMain()
                authStore.isSignedIn
            },
        )
    }
    val streamResolver: StreamResolver by streamResolverLazy

    private val downloadRepositoryLazy = lazy {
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
    val downloadRepository: DownloadRepository by downloadRepositoryLazy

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
                database.lyricsCacheDao().upsertPreservingOffsetAndPrune(
                    entity = CachedLyricsEntity(
                        videoId = videoId,
                        sourceName = result.source.name,
                        isSynced = result.isSynced,
                        isWordSynced = result.isWordSynced,
                        payloadJson = HttpClients.json.encodeToString(result.lines),
                        offsetMs = result.offsetMs,
                    ),
                    preserveExistingOffset = true,
                )
            },
            cacheWriteReplaceOffset = { videoId, result ->
                database.lyricsCacheDao().upsertPreservingOffsetAndPrune(
                    entity = CachedLyricsEntity(
                        videoId = videoId,
                        sourceName = result.source.name,
                        isSynced = result.isSynced,
                        isWordSynced = result.isWordSynced,
                        payloadJson = HttpClients.json.encodeToString(result.lines),
                        offsetMs = result.offsetMs,
                    ),
                    preserveExistingOffset = false,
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
            isSignedIn = {
                ensureAuthLoadedOffMain()
                authStore.isSignedIn
            },
            isOnline = { networkMonitor.isOnline },
            isSyncEnabled = { settingsState.value.syncPlaybackHistoryToYtm },
        )
    }
    val lastPlayedStore: LastPlayedStore = LastPlayedStore(appContext)
    val playerController: PlayerController = PlayerController(appContext)

    val sleepTimerManager: SleepTimerManager by lazy {
        SleepTimerManager(
            store = SharedPrefsSleepTimerStore(appContext),
            // Pure in-memory UI mirror when MusicaPlaybackService is stopped (never binds/resurrects
            // the service); a running service observes SleepTimerManager.state directly.
            onStateChanged = { state ->
                if (MusicaPlaybackService.instance == null) {
                    MusicaPlaybackService.updateSleepTimerState(state.remainingMs, state.stopAfterCurrentTrack)
                }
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

    val startupReady: CompletableDeferred<Unit> = CompletableDeferred()

    private suspend fun replayPendingAccountCleanup(completeJournal: Boolean = true) {
        runCatching { innertubeClient.clearSessionScope() }
        runCatching { playbackTracker.reset() }
        runCatching { autoplayController.clearSessionHistory() }
        runCatching { ytMusicRepository.clearCache() }
        runCatching { topPicksCacheStore.clear() }
        runCatching { database.searchHistoryDao().clearAll() }
        runCatching { playHistorySessionTracker.clearActiveSessions() }
        runCatching { libraryRepository.clearSignedInAccountData() }
        runCatching {
            val gen = lastPlayedStore.nextGeneration()
            lastPlayedStore.clearIfLatest(gen)
            playerController.clearPlaybackQueue()
        }
        runCatching {
            if (streamResolverLazy.isInitialized()) {
                streamResolver.onSessionChanged()
            }
        }
        runCatching { resetPoTokenForSessionChange() }
        runCatching { audioCacheProvider.clearStreamCache() }
        // When the pending sign-out clear still could not be persisted, keep the
        // journal pending so the next launch retries the clear instead of
        // resurrecting the session. A failed journal removal likewise stays
        // pending and simply replays this (idempotent) cleanup next launch.
        if (completeJournal) {
            authStore.completeAccountTransition()
        }
    }

    internal fun adoptPersistedBrandChannelScopeIfPresent() {
        val session = authStore.session.value ?: return
        if (!session.isSignedIn) return
        val visitor = authStore.getVisitorData()
        if (session.delegatedSessionId.isNullOrBlank() &&
            session.dataSyncId.isNullOrBlank() &&
            session.authUser.isNullOrBlank()
        ) {
            return
        }
        innertubeClient.adoptSessionScope(
            cookie = session.cookie,
            dataSyncId = session.dataSyncId,
            pageId = session.delegatedSessionId,
            authUser = session.authUser,
            visitorData = visitor,
            clientVersion = session.clientVersion,
            loggedIn = true,
            persistVisitorData = false,
        )
    }

    init {
        appScope.launch {
            val installMs = readPackageFirstInstallTimeMs()
            if (installMs > 0L) {
                settingsStore.ensureMemberSinceAtMost(installMs)
            }
        }
        // Crash-safe off-Main startup sequence: load KeystoreAuthStore on Dispatchers.IO, replay
        // any interrupted account switch/sign-out BEFORE restoring last-played queue or allowing
        // MainViewModel/MusicaPlaybackService initial loads (#10).
        appScope.launch {
            try {
                val pendingReason = authStore.pendingAccountTransitionReason()
                if (pendingReason == KeystoreAuthStore.REASON_SIGN_OUT) {
                    // Finish the interrupted sign-out BEFORE loading any session:
                    // retry removing the persisted blobs, wipe account data, and
                    // only then drop the journal. If the clear still cannot be
                    // persisted, stay signed out in memory, keep the journal so
                    // the next launch retries, and never adopt the old session.
                    // The user can still sign in fresh (saveSession overwrites
                    // the stale blob) or keep using the app as guest.
                    Log.w(TAG, "Completing interrupted sign-out on startup")
                    val sessionCleared = authStore.clearSession()
                    replayPendingAccountCleanup(completeJournal = sessionCleared)
                } else if (pendingReason != null) {
                    authStore.ensureLoaded()
                    Log.w(TAG, "Replaying interrupted account transition cleanup on startup")
                    replayPendingAccountCleanup()
                    adoptPersistedBrandChannelScopeIfPresent()
                } else {
                    authStore.ensureLoaded()
                    adoptPersistedBrandChannelScopeIfPresent()
                    lastPlayedStore.load()?.let { snapshot ->
                        MusicaPlaybackService.seedRestoredSnapshot(snapshot)
                    }
                }
            } finally {
                startupReady.complete(Unit)
            }
        }
        // Keep any already-initialized DownloadManager synced with Wi-Fi-only preference changes
        // without starting MusicaDownloadService on cold launch (#11, #20).
        appScope.launch {
            loadedSettings
                .filterNotNull()
                .map { it.wifiOnlyDownloads }
                .distinctUntilChanged()
                .collect { wifiOnly ->
                    applyWifiOnlyRequirement(wifiOnly)
                }
        }
        // Defer non-critical cold-start DB pruning and SimpleCache limit enforcement (#17, #20).
        // Do NOT eagerly call innerTubeXSource.prewarmAsync() on cold start: InnerTubeExtractor.prewarm()
        // spawns a ~101 MB PSS Chromium WebView sandboxed process on Main even when only browsing or
        // woken by an ignored background broadcast; cipher JS is already cached on disk in itx_players.
        appScope.launch {
            delay(2_000L)
            runCatching {
                database.lyricsCacheDao().pruneOldest()
                database.searchHistoryDao().pruneOldest()
            }
            loadedSettings
                .filterNotNull()
                .map { it.audioCacheLimitMb }
                .distinctUntilChanged()
                .collect { limitMb ->
                    audioCacheProvider.updateStreamCacheLimitMb(limitMb)
                }
        }
    }
}

class MusicaApplication : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    @Volatile
    private var imageLoaderCreated = false

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        if (!BuildConfig.DEBUG) {
            Media3Log.setLogLevel(Media3Log.LOG_LEVEL_OFF)
            runCatching {
                java.util.logging.LogManager.getLogManager().reset()
                java.util.logging.Logger.getLogger("").level = java.util.logging.Level.OFF
            }
        }
        container = AppContainer(this)
        // Eagerly restore any persisted sleep timer across process death.
        container.sleepTimerManager
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) {
            if (::container.isInitialized) {
                container.evictIdlePoTokenWebView()
            }
            if (imageLoaderCreated) {
                runCatching { SingletonImageLoader.get(this).memoryCache?.clear() }
            }
            clearBlurredArtworkCache()
            clearArtworkPaletteCache()
            clearBackdropCaches()
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        imageLoaderCreated = true
        return ImageLoader.Builder(context)
            .components {
                add(YouTubeThumbnailFallback())
                add(OkHttpNetworkFetcherFactory(callFactory = { HttpClients.coilOkHttp }))
            }
            .crossfade(200)
            .allowHardware(!isEmulatedGpu())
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

    private fun isEmulatedGpu(): Boolean =
        Build.FINGERPRINT.startsWith("generic") ||
            Build.FINGERPRINT.startsWith("unknown") ||
            Build.MODEL.contains("Emulator") ||
            Build.MODEL.contains("Android SDK built for") ||
            Build.HARDWARE.contains("goldfish") ||
            Build.HARDWARE.contains("ranchu")
}
