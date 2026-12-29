package com.music.musica.ui.viewmodel

import androidx.annotation.StringRes
import com.music.musica.core.auth.AuthStoreNotice
import com.music.musica.core.auth.GoogleSession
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
import com.music.musica.core.settings.UserSettings
import com.music.musica.data.backup.BackupImportMode
import com.music.musica.data.backup.BackupImportResult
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

private val AlwaysLoadedAuthFlow: StateFlow<Boolean> = MutableStateFlow(true)

interface BrowseFeedPort {
    val isSignedIn: Boolean
    val authIdentityKey: String
    suspend fun loadHome(continuation: String? = null): Result<BrowsePage>
    suspend fun loadExploreFeed(): Result<ExploreFeed>
    suspend fun fetchCategoryCover(browseId: String, params: String?): String?
    suspend fun loadMixesFeed(isSignedIn: Boolean, isEnglishLocale: Boolean): Result<MixesFeed>
    suspend fun loadTopPicksCache(): StoredTopPicks?
    suspend fun saveTopPicksCache(stored: StoredTopPicks)
    suspend fun clearTopPicksCache() {}
    fun seedArtistPortraits(photos: Map<String, String>)
    fun snapshotArtistPortraits(): Map<String, String>
    suspend fun buildTopPicks(
        homeShelves: List<HomeShelf>,
        local: TopPicksEngine.LocalTaste,
        isSignedIn: Boolean,
        isEnglishLocale: Boolean,
    ): List<TopPick>
    suspend fun resolveTopPickQueue(pick: TopPick, localHistorySongs: List<Song>): Result<List<Song>>
    fun observeReplay(period: ReplayPeriod): Flow<ReplaySummary>
}

interface SearchPort {
    suspend fun search(query: String, filter: SearchFilter, continuation: String? = null): Result<SearchPage>
    suspend fun searchTypeahead(query: String): Result<SearchPage> = search(query, SearchFilter.ALL)
    suspend fun suggestionBundle(query: String): InnertubeParsers.SearchSuggestionBundle
    suspend fun recordSearchEntity(item: ShelfItem)
    suspend fun recordSearchEntity(entity: SearchHistoryEntity)
    suspend fun deleteRecentSearch(id: String)
    suspend fun clearSearchHistory()
}

interface LibraryPort {
    val likedSongs: Flow<List<Song>>
    val likedIds: Flow<Set<String>>
    val dislikedIds: Flow<Set<String>>
    val localPlaylists: Flow<List<UserPlaylist>>
    val subscribedArtistIds: Flow<Set<String>>
    val subscribedArtists: Flow<List<ShelfItem.Artist>>
    val savedCollectionIds: Flow<Set<String>>
    val savedCollections: Flow<List<ShelfItem>>
    val recentHistory: Flow<List<PlayEvent>>
    val recentlyPlayedSongs: Flow<List<Song>>
    val recentSearchEntities: Flow<List<SearchHistoryEntity>>
    val downloads: Flow<List<DownloadedTrackItem>>
    val downloadedIds: Flow<Set<String>>

    suspend fun loadDetail(browseId: String, params: String? = null, forceRefresh: Boolean = false): Result<DetailPage>
    suspend fun loadDetailContinuation(
        browseId: String,
        continuation: String,
        fallbackCover: String? = null,
        fallbackAlbum: AlbumRef? = null,
        fallbackArtist: ArtistRef? = null,
    ): Result<Pair<List<Song>, String?>>
    suspend fun loadLocalPlaylistDetail(playlistId: String): DetailPage?
    suspend fun loadRemoteLibrary(): Result<List<HomeShelf>>
    fun invalidateDetail(browseId: String)
    suspend fun toggleLike(song: Song): Boolean
    suspend fun toggleDislike(song: Song): Boolean
    suspend fun upNext(videoId: String, playlistId: String? = null): List<Song>
    suspend fun createPlaylist(title: String): UserPlaylist
    suspend fun createPlaylistWithStatus(title: String): PlaylistCreateResult =
        PlaylistCreateResult(playlist = createPlaylist(title), fellBackToLocal = false)
    suspend fun createLocalOnlyPlaylist(title: String): UserPlaylist = createPlaylist(title)
    suspend fun renamePlaylist(playlistId: String, newTitle: String): Boolean
    suspend fun deletePlaylist(playlistId: String): Boolean
    suspend fun togglePlaylistPin(playlistId: String)
    suspend fun toggleArtistSubscribed(browseId: String, name: String, thumbnailUrl: String?): Boolean
    suspend fun toggleSaveCollection(
        browseId: String,
        type: BrowseType,
        title: String,
        subtitle: String?,
        thumbnailUrl: String?,
    ): Boolean
    suspend fun addSongToPlaylist(playlistId: String, song: Song): Boolean
    suspend fun removeSongFromPlaylist(playlistId: String, song: Song): Boolean
    suspend fun syncFromYouTubeMusic()
    suspend fun clearSignedInAccountData()
    suspend fun clearHistory()
    suspend fun clearActiveHistorySessions()
    fun observeReplay(period: ReplayPeriod): Flow<ReplaySummary>
    fun downloadSong(song: Song, collectionId: String? = null, collectionTitle: String? = null)
    fun downloadSongs(songs: List<Song>, collectionId: String? = null, collectionTitle: String? = null)
    fun retryDownload(song: Song)
    fun retryFailedDownloadsOnNetworkRecovered(isWifi: Boolean, wifiOnly: Boolean) = Unit
    fun cancelDownload(videoId: String)
    fun removeDownload(videoId: String)
}

interface PlayerPort {
    val state: StateFlow<PlayerUiState>
    val progress: StateFlow<PlaybackProgress>
    fun connect()
    fun playQueue(
        songs: List<Song>,
        startIndex: Int = 0,
        shuffled: Boolean? = null,
        sourceLabel: String? = null,
        sourceBrowseId: String? = null,
    )
    fun playSong(song: Song, sourceLabel: String? = null, sourceBrowseId: String? = null)
    fun playNext(song: Song)
    fun playNextAll(songs: List<Song>)
    fun addToQueue(song: Song)
    fun addAllToQueue(songs: List<Song>)
    fun moveQueueItem(from: Int, to: Int)
    fun removeQueueItem(index: Int)
    fun clearUpcomingQueue()
    fun clearUserQueue() = clearUpcomingQueue()
    fun clearPlaybackQueue() = clearUpcomingQueue()
    fun selectQueueIndex(index: Int)
    fun togglePlayPause()
    fun skipNext()
    fun skipPrevious()
    fun seekTo(positionMs: Long)
    fun toggleShuffle()
    fun toggleAutoplay() {}
    fun cycleRepeatMode()
    fun setPlaybackSpeed(speed: Float)
    fun setSkipSilence(enabled: Boolean)
    fun setPreferredAudioDevice(deviceId: Int?)
    fun clearError()
    fun startSleepMinutes(minutes: Int)
    fun setSleepAfterTrack()
    fun cancelSleepTimer()
}

interface LyricsPort {
    suspend fun fetchLyrics(
        query: LyricsQuery,
        enabledSources: Set<LyricsSourceId>,
        priorityOrder: List<LyricsSourceId>,
        preferWordSynced: Boolean,
        forceSource: LyricsSourceId?,
        onProviderStatus: (LyricsSourceId, LyricsProviderStatus, LyricsResult?) -> Unit,
        forceRefresh: Boolean = false,
    ): LyricsResult?
    suspend fun fetchLyricsDetailed(
        query: LyricsQuery,
        enabledSources: Set<LyricsSourceId>,
        priorityOrder: List<LyricsSourceId>,
        preferWordSynced: Boolean,
        forceSource: LyricsSourceId?,
        onProviderStatus: (LyricsSourceId, LyricsProviderStatus, LyricsResult?) -> Unit,
        forceRefresh: Boolean = false,
    ): LyricsFetchOutcome = LyricsFetchOutcome(
        result = fetchLyrics(
            query = query,
            enabledSources = enabledSources,
            priorityOrder = priorityOrder,
            preferWordSynced = preferWordSynced,
            forceSource = forceSource,
            onProviderStatus = onProviderStatus,
            forceRefresh = forceRefresh,
        ),
    )
    suspend fun fetchSingleProvider(query: LyricsQuery, source: LyricsSourceId): LyricsResult?
    suspend fun persistSelection(videoId: String, result: LyricsResult)
    suspend fun saveOffset(videoId: String, offsetMs: Long)
    suspend fun romanize(trackId: String, lines: List<LyricLine>): LyricsTranslationOutcome
    suspend fun translate(
        trackId: String,
        lines: List<LyricLine>,
        targetLanguageCode: String,
        targetDisplayName: String,
    ): LyricsTranslationOutcome
}

interface SettingsAndUpdatesPort {
    val loadedSettings: StateFlow<UserSettings?>
    val settings: StateFlow<UserSettings>
    val authSession: StateFlow<GoogleSession?>
    val authLoaded: StateFlow<Boolean> get() = AlwaysLoadedAuthFlow
    val authNotice: StateFlow<AuthStoreNotice?>
    val networkType: StateFlow<NetworkType>
    val availableUpdate: StateFlow<UpdateInfo?>
    val updateDownloadState: StateFlow<UpdateDownloadState>
    val appInstalledAtMs: Long
    val isSignedIn: Boolean
    val currentCookie: String? get() = authSession.value?.cookie?.takeIf { it.isNotBlank() }

    suspend fun awaitStartupReady() = Unit
    fun beginAccountTransition(reason: String = "switch"): Boolean = true
    fun completeAccountTransition(): Boolean = true
    fun pendingAccountTransitionReason(): String? = null
    fun adoptPersistedBrandChannelScopeIfPresent() = Unit
    fun adoptSessionScope(
        cookie: String,
        dataSyncId: String?,
        pageId: String?,
        authUser: String? = "0",
        visitorData: String? = null,
        clientVersion: String? = null,
        loggedIn: Boolean = true,
    ) = Unit
    fun saveSession(session: GoogleSession): Boolean
    fun clearSession(): Boolean
    fun consumeAuthNotice()
    fun updateProfile(profile: AccountProfile, expectedCookie: String? = null)
    suspend fun fetchAccountProfile(): AccountProfile?
    fun clearNetworkSessionCaches()
    fun clearStreamAndBrowseCaches()
    fun notifyStreamSessionChanged() = Unit
    fun clearBrowseCache()
    fun clearStreamCache()
    fun resetPoTokenForSessionChange() = Unit
    fun clearLastPlayedSnapshot() = Unit
    fun clearWebViewCookies()
    fun consumeDatabaseRecoveryNotice(): Boolean = false

    suspend fun setOnboardingCompleted(completed: Boolean)
    suspend fun setHomeSignInBannerDismissed(dismissed: Boolean)
    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setPlayerTheme(theme: PlayerTheme)
    suspend fun setFullBleedCoverArt(enabled: Boolean)
    suspend fun setShowVolumeSlider(enabled: Boolean)
    suspend fun setShowRemainingTime(enabled: Boolean)
    suspend fun setBlurUnfocusedLyrics(enabled: Boolean)
    suspend fun setShowLyricsPreviewStrip(enabled: Boolean)
    suspend fun setSleepTimerFadeOut(enabled: Boolean)
    suspend fun setAudioCacheLimitMb(mb: Int)
    suspend fun setFrostedGlass(enabled: Boolean)
    suspend fun setGlassPerformanceMode(enabled: Boolean)
    suspend fun setReduceAnimation(enabled: Boolean)
    suspend fun setHideTopPicks(hidden: Boolean)
    suspend fun setSyncPlaybackHistoryToYtm(enabled: Boolean)
    suspend fun setCrossfadeSeconds(seconds: Int)
    suspend fun setSkipSilence(enabled: Boolean)
    suspend fun setAutoplay(enabled: Boolean)
    suspend fun setPlaybackSpeed(speed: Float)
    suspend fun setWifiQuality(quality: AudioQuality)
    suspend fun setCellularQuality(quality: AudioQuality)
    suspend fun setDownloadQuality(quality: AudioQuality)
    suspend fun setWifiOnlyDownloads(enabled: Boolean)
    fun applyWifiOnlyRequirement(enabled: Boolean)
    suspend fun setPreferWordSyncedLyrics(prefer: Boolean)
    suspend fun setTranslationLanguage(languageCode: String)
    suspend fun setShowLyricsCardLogo(show: Boolean)
    suspend fun setEqualizerEnabled(enabled: Boolean)
    suspend fun setEqualizerMode(mode: EqualizerMode)
    suspend fun setEqualizerTone(x: Int, y: Int)
    suspend fun setEqualizerFocused(focused: Boolean)
    suspend fun setEqualizerBalance(balance: Float)
    suspend fun setEqualizerBands(bands: List<Float>)
    suspend fun setEqualizerPreset(preset: EqualizerPreset)
    suspend fun toggleLyricsSource(src: LyricsSourceId, enabled: Boolean)
    suspend fun setLyricsSourceOrder(order: List<LyricsSourceId>)
    suspend fun setAppLanguage(language: AppLanguage)

    fun streamCacheSizeBytes(): Long
    fun downloadCacheSizeBytes(): Long = 0L
    fun updateStreamCacheLimitMb(mb: Int)
    fun clearStreamDiskCache()
    fun clearImageCache()
    suspend fun exportFullBackupJson(currentSettings: UserSettings): String
    suspend fun importBackupJson(raw: String, mode: BackupImportMode): BackupImportResult
    suspend fun importParsedBackup(parsed: ParsedBackup, mode: BackupImportMode): BackupImportResult

    suspend fun clearStaleUpdateCache()
    suspend fun checkForUpdate(): UpdateCheckResult
    suspend fun downloadUpdateApk(info: UpdateInfo)
    fun cancelUpdateDownload()
    suspend fun installUpdateApkAsync(file: File, expectedSha256: String): InstallLaunchResult
}

interface MainViewModelDeps {
    val browse: BrowseFeedPort
    val search: SearchPort
    val library: LibraryPort
    val player: PlayerPort
    val lyrics: LyricsPort
    val settingsAndUpdates: SettingsAndUpdatesPort

    fun formatError(error: Throwable): String
    fun getString(@StringRes resId: Int, vararg args: Any): String
}
