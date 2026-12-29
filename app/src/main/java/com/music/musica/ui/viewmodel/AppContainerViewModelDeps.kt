package com.music.musica.ui.viewmodel

import android.app.Application
import com.music.musica.ui.onboarding.clearGoogleWebSession
import androidx.annotation.StringRes
import coil3.SingletonImageLoader
import com.music.musica.AppContainer
import com.music.musica.core.auth.AuthStoreNotice
import com.music.musica.core.auth.GoogleSession
import com.music.musica.core.database.MusicaDatabase
import com.music.musica.core.database.SearchHistoryEntity
import com.music.musica.core.model.AccountProfile
import com.music.musica.core.model.AlbumRef
import com.music.musica.core.model.AppLanguage
import com.music.musica.core.model.ArtistRef
import com.music.musica.core.model.AudioQuality
import com.music.musica.core.model.BrowsePage
import com.music.musica.core.model.BrowseType
import com.music.musica.core.model.DetailPage
import com.music.musica.core.model.ExploreFeed
import com.music.musica.core.model.HomeShelf
import com.music.musica.core.model.LyricsSourceId
import com.music.musica.core.model.MixesFeed
import com.music.musica.core.model.PlayerTheme
import com.music.musica.core.model.ReplayPeriod
import com.music.musica.core.model.SearchFilter
import com.music.musica.core.model.SearchPage
import com.music.musica.core.model.ShelfItem
import com.music.musica.core.model.Song
import com.music.musica.core.model.ThemeMode
import com.music.musica.core.model.TopPick
import com.music.musica.core.model.UserPlaylist
import com.music.musica.core.network.NetworkType
import com.music.musica.core.network.toFriendlyMessage
import com.music.musica.core.settings.UserSettings
import com.music.musica.data.backup.BackupImportMode
import com.music.musica.data.backup.BackupImportResult
import com.music.musica.data.backup.FullBackupSerializer
import com.music.musica.data.backup.ParsedBackup
import com.music.musica.data.download.DownloadedTrackItem
import com.music.musica.data.innertube.InnertubeParsers
import com.music.musica.data.lyrics.LyricLine
import com.music.musica.data.lyrics.LyricsFetchOutcome
import com.music.musica.data.lyrics.LyricsProviderStatus
import com.music.musica.data.lyrics.LyricsQuery
import com.music.musica.data.lyrics.LyricsResult
import com.music.musica.data.lyrics.LyricsTranslationOutcome
import com.music.musica.data.repository.PlayEvent
import com.music.musica.data.repository.PlaylistCreateResult
import com.music.musica.data.repository.ReplaySummary
import com.music.musica.data.repository.StoredTopPicks
import com.music.musica.data.repository.TopPicksEngine
import com.music.musica.data.update.InstallLaunchResult
import com.music.musica.data.update.UpdateCheckResult
import com.music.musica.data.update.UpdateDownloadState
import com.music.musica.data.update.UpdateInfo
import com.music.musica.playback.EqualizerMode
import com.music.musica.playback.EqualizerPreset
import com.music.musica.playback.PlaybackProgress
import com.music.musica.playback.PlayerUiState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * Production [MainViewModelDeps] backed by Musica's [AppContainer].
 */
internal class AppContainerViewModelDeps(
    private val application: Application,
    private val container: AppContainer,
) : MainViewModelDeps {

    override val browse: BrowseFeedPort = object : BrowseFeedPort {
        override val isSignedIn: Boolean get() = container.authStore.isSignedIn
        override val authIdentityKey: String
            get() = container.authStore.authIdentityKey()

        override suspend fun loadHome(continuation: String?): Result<BrowsePage> =
            container.ytMusicRepository.loadHome(continuation)

        override suspend fun loadExploreFeed(): Result<ExploreFeed> =
            container.ytMusicRepository.loadExploreFeed()

        override suspend fun fetchCategoryCover(browseId: String, params: String?): String? =
            container.ytMusicRepository.fetchCategoryCover(browseId, params)

        override suspend fun loadMixesFeed(isSignedIn: Boolean, isEnglishLocale: Boolean): Result<MixesFeed> =
            container.ytMusicRepository.loadMixesFeed(isSignedIn, isEnglishLocale)

        override suspend fun loadTopPicksCache(): StoredTopPicks? = container.topPicksCacheStore.load()

        override suspend fun saveTopPicksCache(stored: StoredTopPicks) {
            container.topPicksCacheStore.save(stored)
        }

        override suspend fun clearTopPicksCache() {
            container.topPicksCacheStore.clear()
        }

        override fun seedArtistPortraits(photos: Map<String, String>) = container.artistPortraitResolver.seed(photos)

        override fun snapshotArtistPortraits(): Map<String, String> = container.artistPortraitResolver.snapshot()

        override suspend fun buildTopPicks(
            homeShelves: List<HomeShelf>,
            local: TopPicksEngine.LocalTaste,
            isSignedIn: Boolean,
            isEnglishLocale: Boolean,
        ): List<TopPick> = container.topPicksEngine.build(
            homeShelves = homeShelves,
            local = local,
            isSignedIn = isSignedIn,
            isEnglishLocale = isEnglishLocale,
        )

        override suspend fun resolveTopPickQueue(pick: TopPick, localHistorySongs: List<Song>): Result<List<Song>> =
            container.topPicksEngine.resolveQueue(pick, localHistorySongs = localHistorySongs)

        override fun observeReplay(period: ReplayPeriod): Flow<ReplaySummary> =
            container.libraryRepository.observeReplay(period)
    }

    override val search: SearchPort = object : SearchPort {
        override suspend fun search(query: String, filter: SearchFilter, continuation: String?): Result<SearchPage> =
            container.ytMusicRepository.search(query, filter, continuation)

        override suspend fun searchTypeahead(query: String): Result<SearchPage> =
            container.ytMusicRepository.searchTypeahead(query)

        override suspend fun suggestionBundle(query: String): InnertubeParsers.SearchSuggestionBundle =
            container.ytMusicRepository.suggestionBundle(query)

        override suspend fun recordSearchEntity(item: ShelfItem) = container.libraryRepository.recordSearchEntity(item)

        override suspend fun recordSearchEntity(entity: SearchHistoryEntity) =
            container.libraryRepository.recordSearchEntity(entity)

        override suspend fun deleteRecentSearch(id: String) = container.libraryRepository.deleteRecentSearch(id)

        override suspend fun clearSearchHistory() = container.libraryRepository.clearSearchHistory()
    }

    override val library: LibraryPort = object : LibraryPort {
        override val likedSongs: Flow<List<Song>> get() = container.libraryRepository.likedSongs
        override val likedIds: Flow<Set<String>> get() = container.libraryRepository.likedIds
        override val dislikedIds: Flow<Set<String>> get() = container.libraryRepository.dislikedIds
        override val localPlaylists: Flow<List<UserPlaylist>> get() = container.libraryRepository.localPlaylists
        override val subscribedArtistIds: Flow<Set<String>> get() = container.libraryRepository.subscribedArtistIds
        override val subscribedArtists: Flow<List<ShelfItem.Artist>> get() = container.libraryRepository.subscribedArtists
        override val savedCollectionIds: Flow<Set<String>> get() = container.libraryRepository.savedCollectionIds
        override val savedCollections: Flow<List<ShelfItem>> get() = container.libraryRepository.savedCollections
        override val recentHistory: Flow<List<PlayEvent>> get() = container.libraryRepository.recentHistory
        override val recentlyPlayedSongs: Flow<List<Song>> get() = container.libraryRepository.recentlyPlayedSongs
        override val recentSearchEntities: Flow<List<SearchHistoryEntity>> get() = container.libraryRepository.recentSearchEntities
        override val downloads: Flow<List<DownloadedTrackItem>> get() = container.downloadRepository.downloads
        override val downloadedIds: Flow<Set<String>> get() = container.downloadRepository.downloadedIds

        override suspend fun loadDetail(browseId: String, params: String?, forceRefresh: Boolean): Result<DetailPage> =
            container.ytMusicRepository.loadDetail(browseId, params, forceRefresh)

        override suspend fun loadDetailContinuation(
            browseId: String,
            continuation: String,
            fallbackCover: String?,
            fallbackAlbum: AlbumRef?,
            fallbackArtist: ArtistRef?,
        ): Result<Pair<List<Song>, String?>> = container.ytMusicRepository.loadDetailContinuation(
            browseId = browseId,
            continuation = continuation,
            fallbackCover = fallbackCover,
            fallbackAlbum = fallbackAlbum,
            fallbackArtist = fallbackArtist,
        )

        override suspend fun loadLocalPlaylistDetail(playlistId: String): DetailPage? =
            container.libraryRepository.loadLocalPlaylistDetail(playlistId)

        override suspend fun loadRemoteLibrary(): Result<List<HomeShelf>> =
            container.ytMusicRepository.loadRemoteLibrary()

        override fun invalidateDetail(browseId: String) = container.ytMusicRepository.invalidateDetail(browseId)
        override suspend fun toggleLike(song: Song): Boolean = container.libraryRepository.toggleLike(song)
        override suspend fun toggleDislike(song: Song): Boolean = container.libraryRepository.toggleDislike(song)
        override suspend fun upNext(videoId: String, playlistId: String?): List<Song> =
            container.ytMusicRepository.upNext(videoId, playlistId)
        override suspend fun createPlaylist(title: String): UserPlaylist =
            container.libraryRepository.createPlaylist(title)
        override suspend fun createPlaylistWithStatus(title: String): PlaylistCreateResult =
            container.libraryRepository.createPlaylistWithStatus(title)
        override suspend fun createLocalOnlyPlaylist(title: String): UserPlaylist =
            container.libraryRepository.createLocalOnlyPlaylist(title)
        override suspend fun renamePlaylist(playlistId: String, newTitle: String): Boolean =
            container.libraryRepository.renamePlaylist(playlistId, newTitle)
        override suspend fun deletePlaylist(playlistId: String): Boolean =
            container.libraryRepository.deletePlaylist(playlistId)
        override suspend fun togglePlaylistPin(playlistId: String) =
            container.libraryRepository.togglePlaylistPin(playlistId)
        override suspend fun toggleArtistSubscribed(browseId: String, name: String, thumbnailUrl: String?): Boolean =
            container.libraryRepository.toggleArtistSubscribed(browseId, name, thumbnailUrl)
        override suspend fun toggleSaveCollection(
            browseId: String,
            type: BrowseType,
            title: String,
            subtitle: String?,
            thumbnailUrl: String?,
        ): Boolean = container.libraryRepository.toggleSaveCollection(browseId, type, title, subtitle, thumbnailUrl)
        override suspend fun addSongToPlaylist(playlistId: String, song: Song): Boolean =
            container.libraryRepository.addSongToPlaylist(playlistId, song)
        override suspend fun removeSongFromPlaylist(playlistId: String, song: Song): Boolean =
            container.libraryRepository.removeSongFromPlaylist(playlistId, song)
        override suspend fun syncFromYouTubeMusic() = container.libraryRepository.syncFromYouTubeMusic()
        override suspend fun clearSignedInAccountData() = container.libraryRepository.clearSignedInAccountData()
        override suspend fun clearHistory() = container.libraryRepository.clearHistory()
        override suspend fun clearActiveHistorySessions() = container.playHistorySessionTracker.clearActiveSessions()
        override fun observeReplay(period: ReplayPeriod): Flow<ReplaySummary> =
            container.libraryRepository.observeReplay(period)
        override fun downloadSong(song: Song, collectionId: String?, collectionTitle: String?) =
            container.downloadRepository.downloadSong(song, collectionId, collectionTitle)
        override fun downloadSongs(songs: List<Song>, collectionId: String?, collectionTitle: String?) =
            container.downloadRepository.downloadSongs(songs, collectionId, collectionTitle)
        override fun retryDownload(song: Song) = container.downloadRepository.retryDownload(song)
        override fun retryFailedDownloadsOnNetworkRecovered(isWifi: Boolean, wifiOnly: Boolean) =
            container.downloadRepository.retryFailedOnNetworkRecovered(isWifi, wifiOnly)
        override fun cancelDownload(videoId: String) = container.downloadRepository.cancelDownload(videoId)
        override fun removeDownload(videoId: String) = container.downloadRepository.removeDownload(videoId)
    }

    override val player: PlayerPort = object : PlayerPort {
        override val state: StateFlow<PlayerUiState> get() = container.playerController.state
        override val progress: StateFlow<PlaybackProgress> get() = container.playerController.progress
        override fun connect() = container.playerController.connect()
        override fun playQueue(
            songs: List<Song>,
            startIndex: Int,
            shuffled: Boolean?,
            sourceLabel: String?,
            sourceBrowseId: String?,
        ) = container.playerController.playQueue(songs, startIndex, shuffled, sourceLabel, sourceBrowseId)
        override fun playSong(song: Song, sourceLabel: String?, sourceBrowseId: String?) =
            container.playerController.playSong(song, sourceLabel, sourceBrowseId)
        override fun playNext(song: Song) = container.playerController.playNext(song)
        override fun playNextAll(songs: List<Song>) = container.playerController.playNextAll(songs)
        override fun addToQueue(song: Song) = container.playerController.addToQueue(song)
        override fun addAllToQueue(songs: List<Song>) = container.playerController.addAllToQueue(songs)
        override fun moveQueueItem(from: Int, to: Int) = container.playerController.moveQueueItem(from, to)
        override fun removeQueueItem(index: Int) = container.playerController.removeQueueItem(index)
        override fun clearUpcomingQueue() = container.playerController.clearUpcomingQueue()
        override fun clearUserQueue() = container.playerController.clearUserQueue()
        override fun clearPlaybackQueue() = container.playerController.clearPlaybackQueue()
        override fun selectQueueIndex(index: Int) = container.playerController.selectQueueIndex(index)
        override fun togglePlayPause() = container.playerController.togglePlayPause()
        override fun skipNext() = container.playerController.skipNext()
        override fun skipPrevious() = container.playerController.skipPrevious()
        override fun seekTo(positionMs: Long) = container.playerController.seekTo(positionMs)
        override fun toggleShuffle() = container.playerController.toggleShuffle()
        override fun toggleAutoplay() = container.playerController.toggleAutoplay()
        override fun cycleRepeatMode() = container.playerController.cycleRepeatMode()
        override fun setPlaybackSpeed(speed: Float) = container.playerController.setPlaybackSpeed(speed)
        override fun setSkipSilence(enabled: Boolean) = container.playerController.setSkipSilence(enabled)
        override fun setPreferredAudioDevice(deviceId: Int?) =
            container.playerController.setPreferredAudioDevice(deviceId)
        override fun clearError() = container.playerController.clearError()
        override fun startSleepMinutes(minutes: Int) = container.sleepTimerManager.startMinutes(minutes)
        override fun setSleepAfterTrack() = container.sleepTimerManager.setStopAfterCurrentTrack()
        override fun cancelSleepTimer() = container.sleepTimerManager.cancel()
    }

    override val lyrics: LyricsPort = object : LyricsPort {
        override suspend fun fetchLyrics(
            query: LyricsQuery,
            enabledSources: Set<LyricsSourceId>,
            priorityOrder: List<LyricsSourceId>,
            preferWordSynced: Boolean,
            forceSource: LyricsSourceId?,
            onProviderStatus: (LyricsSourceId, LyricsProviderStatus, LyricsResult?) -> Unit,
            forceRefresh: Boolean,
        ): LyricsResult? = container.lyricsRepository.fetchLyrics(
            query = query,
            enabledSources = enabledSources,
            priorityOrder = priorityOrder,
            preferWordSynced = preferWordSynced,
            forceSource = forceSource,
            onProviderStatus = onProviderStatus,
            forceRefresh = forceRefresh,
        )

        override suspend fun fetchLyricsDetailed(
            query: LyricsQuery,
            enabledSources: Set<LyricsSourceId>,
            priorityOrder: List<LyricsSourceId>,
            preferWordSynced: Boolean,
            forceSource: LyricsSourceId?,
            onProviderStatus: (LyricsSourceId, LyricsProviderStatus, LyricsResult?) -> Unit,
            forceRefresh: Boolean,
        ): LyricsFetchOutcome = container.lyricsRepository.fetchLyricsDetailed(
            query = query,
            enabledSources = enabledSources,
            priorityOrder = priorityOrder,
            preferWordSynced = preferWordSynced,
            forceSource = forceSource,
            onProviderStatus = onProviderStatus,
            forceRefresh = forceRefresh,
        )

        override suspend fun fetchSingleProvider(query: LyricsQuery, source: LyricsSourceId): LyricsResult? =
            container.lyricsRepository.fetchSingleProvider(query, source)

        override suspend fun persistSelection(videoId: String, result: LyricsResult) =
            container.lyricsRepository.persistSelection(videoId, result)

        override suspend fun saveOffset(videoId: String, offsetMs: Long) =
            container.lyricsRepository.saveOffset(videoId, offsetMs)

        override suspend fun romanize(trackId: String, lines: List<LyricLine>): LyricsTranslationOutcome =
            container.lyricsTranslationEngine.romanize(trackId, lines)

        override suspend fun translate(
            trackId: String,
            lines: List<LyricLine>,
            targetLanguageCode: String,
            targetDisplayName: String,
        ): LyricsTranslationOutcome = container.lyricsTranslationEngine.translate(
            trackId = trackId,
            lines = lines,
            targetLanguageCode = targetLanguageCode,
            targetDisplayName = targetDisplayName,
        )
    }

    override val settingsAndUpdates: SettingsAndUpdatesPort = object : SettingsAndUpdatesPort {
        override val loadedSettings: StateFlow<UserSettings?> get() = container.loadedSettings
        override val settings: StateFlow<UserSettings> get() = container.settingsState
        override val authSession: StateFlow<GoogleSession?> get() = container.authStore.session
        override val authLoaded: StateFlow<Boolean> get() = container.authStore.isLoaded
        override val authNotice: StateFlow<AuthStoreNotice?> get() = container.authStore.notice
        override val networkType: StateFlow<NetworkType> get() = container.networkMonitor.networkType
        override val availableUpdate: StateFlow<UpdateInfo?> get() = container.updateChecker.availableUpdate
        override val updateDownloadState: StateFlow<UpdateDownloadState> get() = container.updateChecker.downloadState
        override val appInstalledAtMs: Long = container.readPackageFirstInstallTimeMs()
        override val isSignedIn: Boolean get() = container.authStore.isSignedIn
        override val currentCookie: String? get() = container.authStore.currentCookie

        override suspend fun awaitStartupReady() {
            container.startupReady.await()
        }
        override fun beginAccountTransition(reason: String) = container.authStore.beginAccountTransition(reason)
        override fun completeAccountTransition() = container.authStore.completeAccountTransition()
        override fun pendingAccountTransitionReason(): String? = container.authStore.pendingAccountTransitionReason()
        override fun adoptPersistedBrandChannelScopeIfPresent() = container.adoptPersistedBrandChannelScopeIfPresent()
        override fun adoptSessionScope(
            cookie: String,
            dataSyncId: String?,
            pageId: String?,
            authUser: String?,
            visitorData: String?,
            clientVersion: String?,
            loggedIn: Boolean,
        ) = container.innertubeClient.adoptSessionScope(
            cookie = cookie,
            dataSyncId = dataSyncId,
            pageId = pageId,
            authUser = authUser,
            visitorData = visitorData,
            clientVersion = clientVersion,
            loggedIn = loggedIn,
            // Caller (MainViewModel.onGoogleSessionCaptured) already persisted visitorData via saveSession() on ioDispatcher.
            persistVisitorData = false,
        )
        override fun saveSession(session: GoogleSession): Boolean = container.authStore.saveSession(session)
        override fun clearSession() = container.authStore.clearSession()
        override fun consumeAuthNotice() = container.authStore.consumeNotice()
        override fun updateProfile(profile: AccountProfile, expectedCookie: String?) =
            container.authStore.updateProfile(profile, expectedCookie = expectedCookie)
        override suspend fun fetchAccountProfile(): AccountProfile? = container.ytMusicRepository.fetchAccountProfile()
        override fun clearNetworkSessionCaches() {
            container.innertubeClient.clearSessionScope()
            container.playbackTracker.reset()
            container.autoplayController.clearSessionHistory()
        }
        override fun clearStreamAndBrowseCaches() {
            container.ytMusicRepository.clearCache()
            container.streamResolver.clearCache()
        }
        override fun notifyStreamSessionChanged() {
            container.streamResolver.onSessionChanged()
        }
        override fun clearBrowseCache() = container.ytMusicRepository.clearCache()
        override fun clearStreamCache() = container.streamResolver.clearCache()
        override fun resetPoTokenForSessionChange() = container.resetPoTokenForSessionChange()
        override fun clearLastPlayedSnapshot() = container.clearLastPlayedSnapshot()
        override fun clearWebViewCookies() {
            clearGoogleWebSession()
        }
        override fun consumeDatabaseRecoveryNotice(): Boolean =
            MusicaDatabase.consumeRecoveredFromMigrationFailure()

        override suspend fun setOnboardingCompleted(completed: Boolean) = container.settingsStore.setOnboardingCompleted(completed)
        override suspend fun setHomeSignInBannerDismissed(dismissed: Boolean) = container.settingsStore.setHomeSignInBannerDismissed(dismissed)
        override suspend fun setThemeMode(mode: ThemeMode) = container.settingsStore.setThemeMode(mode)
        override suspend fun setPlayerTheme(theme: PlayerTheme) = container.settingsStore.setPlayerTheme(theme)
        override suspend fun setFullBleedCoverArt(enabled: Boolean) = container.settingsStore.setFullBleedCoverArt(enabled)
        override suspend fun setShowVolumeSlider(enabled: Boolean) = container.settingsStore.setShowVolumeSlider(enabled)
        override suspend fun setShowRemainingTime(enabled: Boolean) = container.settingsStore.setShowRemainingTime(enabled)
        override suspend fun setBlurUnfocusedLyrics(enabled: Boolean) = container.settingsStore.setBlurUnfocusedLyrics(enabled)
        override suspend fun setShowLyricsPreviewStrip(enabled: Boolean) = container.settingsStore.setShowLyricsPreviewStrip(enabled)
        override suspend fun setSleepTimerFadeOut(enabled: Boolean) = container.settingsStore.setSleepTimerFadeOut(enabled)
        override suspend fun setAudioCacheLimitMb(mb: Int) = container.settingsStore.setAudioCacheLimitMb(mb)
        override suspend fun setFrostedGlass(enabled: Boolean) = container.settingsStore.setFrostedGlass(enabled)
        override suspend fun setGlassPerformanceMode(enabled: Boolean) = container.settingsStore.setGlassPerformanceMode(enabled)
        override suspend fun setReduceAnimation(enabled: Boolean) = container.settingsStore.setReduceAnimation(enabled)
        override suspend fun setHideTopPicks(hidden: Boolean) = container.settingsStore.setHideTopPicks(hidden)
        override suspend fun setSyncPlaybackHistoryToYtm(enabled: Boolean) = container.settingsStore.setSyncPlaybackHistoryToYtm(enabled)
        override suspend fun setCrossfadeSeconds(seconds: Int) = container.settingsStore.setCrossfadeSeconds(seconds)
        override suspend fun setSkipSilence(enabled: Boolean) = container.settingsStore.setSkipSilence(enabled)
        override suspend fun setAutoplay(enabled: Boolean) = container.settingsStore.setAutoplay(enabled)
        override suspend fun setPlaybackSpeed(speed: Float) = container.settingsStore.setPlaybackSpeed(speed)
        override suspend fun setWifiQuality(quality: AudioQuality) = container.settingsStore.setWifiQuality(quality)
        override suspend fun setCellularQuality(quality: AudioQuality) = container.settingsStore.setCellularQuality(quality)
        override suspend fun setDownloadQuality(quality: AudioQuality) = container.settingsStore.setDownloadQuality(quality)
        override suspend fun setWifiOnlyDownloads(enabled: Boolean) =
            container.settingsStore.setWifiOnlyDownloads(enabled)
        override fun applyWifiOnlyRequirement(enabled: Boolean) = container.applyWifiOnlyRequirement(enabled)
        override suspend fun setPreferWordSyncedLyrics(prefer: Boolean) = container.settingsStore.setPreferWordSyncedLyrics(prefer)
        override suspend fun setTranslationLanguage(languageCode: String) = container.settingsStore.setTranslationLanguage(languageCode)
        override suspend fun setShowLyricsCardLogo(show: Boolean) = container.settingsStore.setShowLyricsCardLogo(show)
        override suspend fun setEqualizerEnabled(enabled: Boolean) = container.settingsStore.setEqualizerEnabled(enabled)
        override suspend fun setEqualizerMode(mode: EqualizerMode) = container.settingsStore.setEqualizerMode(mode)
        override suspend fun setEqualizerTone(x: Int, y: Int) = container.settingsStore.setEqualizerTone(x, y)
        override suspend fun setEqualizerFocused(focused: Boolean) = container.settingsStore.setEqualizerFocused(focused)
        override suspend fun setEqualizerBalance(balance: Float) = container.settingsStore.setEqualizerBalance(balance)
        override suspend fun setEqualizerBands(bands: List<Float>) = container.settingsStore.setEqualizerBands(bands)
        override suspend fun setEqualizerPreset(preset: EqualizerPreset) = container.settingsStore.setEqualizerPreset(preset)
        override suspend fun toggleLyricsSource(src: LyricsSourceId, enabled: Boolean) = container.settingsStore.toggleLyricsSource(src, enabled)
        override suspend fun setLyricsSourceOrder(order: List<LyricsSourceId>) = container.settingsStore.setLyricsSourceOrder(order)
        override suspend fun setAppLanguage(language: AppLanguage) = container.settingsStore.setAppLanguage(language)

        override fun streamCacheSizeBytes(): Long = container.audioCacheProvider.streamCacheSizeBytes()
        override fun downloadCacheSizeBytes(): Long = container.audioCacheProvider.downloadCacheSizeBytes()
        override fun updateStreamCacheLimitMb(mb: Int) = container.audioCacheProvider.updateStreamCacheLimitMb(mb)
        override fun clearStreamDiskCache() = container.audioCacheProvider.clearStreamCache()
        override fun clearImageCache() {
            val loader = SingletonImageLoader.get(container.appContext)
            loader.memoryCache?.clear()
            loader.diskCache?.clear()
            com.music.musica.data.YouTubeThumbnailFallback.clearKnownMissing()
            com.music.musica.ui.components.clearBlurredArtworkCache()
            com.music.musica.ui.theme.clearArtworkPaletteCache()
            com.music.musica.ui.components.clearBackdropCaches()
        }
        override suspend fun exportFullBackupJson(currentSettings: UserSettings): String =
            FullBackupSerializer.exportFromDatabase(container.database, currentSettings)
        override suspend fun importBackupJson(raw: String, mode: BackupImportMode): BackupImportResult {
            val result = FullBackupSerializer.importIntoDatabase(container.database, container.settingsStore, raw, mode)
            if (result is BackupImportResult.Success && mode == BackupImportMode.REPLACE) {
                container.playHistorySessionTracker.clearActiveSessions()
                container.ytMusicRepository.clearCache()
            }
            return result
        }
        override suspend fun importParsedBackup(parsed: ParsedBackup, mode: BackupImportMode): BackupImportResult {
            val result = FullBackupSerializer.importIntoDatabase(container.database, container.settingsStore, parsed, mode)
            if (result is BackupImportResult.Success && mode == BackupImportMode.REPLACE) {
                container.playHistorySessionTracker.clearActiveSessions()
                container.ytMusicRepository.clearCache()
            }
            return result
        }

        override suspend fun clearStaleUpdateCache() {
            container.updateChecker.clearStaleCache(application)
        }
        override suspend fun checkForUpdate(): UpdateCheckResult = container.updateChecker.checkForUpdate(application)
        override suspend fun downloadUpdateApk(info: UpdateInfo) {
            container.updateChecker.downloadApk(application, info)
        }
        override fun cancelUpdateDownload() = container.updateChecker.cancelDownload()
        override suspend fun installUpdateApkAsync(file: File, expectedSha256: String): InstallLaunchResult =
            container.updateChecker.installApkAsync(application, file, expectedSha256)
    }

    override fun formatError(error: Throwable): String = error.toFriendlyMessage(application)

    override fun getString(@StringRes resId: Int, vararg args: Any): String =
        if (args.isEmpty()) application.getString(resId) else application.getString(resId, *args)
}
