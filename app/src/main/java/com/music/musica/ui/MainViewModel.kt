package com.music.musica.ui

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.music.musica.MusicaApplication
import com.music.musica.core.auth.GoogleSession
import com.music.musica.core.database.SearchHistoryEntity
import com.music.musica.core.model.AppLanguage
import com.music.musica.core.model.AudioQuality
import com.music.musica.core.model.BrowseType
import com.music.musica.core.model.LyricsSourceId
import com.music.musica.core.model.PlayerTheme
import com.music.musica.core.model.ReplayPeriod
import com.music.musica.core.model.SearchFilter
import com.music.musica.core.model.ShelfItem
import com.music.musica.core.model.Song
import com.music.musica.core.model.ThemeMode
import com.music.musica.core.model.TopPick
import com.music.musica.core.model.UserPlaylist
import com.music.musica.core.network.NetworkType
import com.music.musica.data.backup.BackupImportMode
import com.music.musica.data.backup.BackupImportResult
import com.music.musica.data.repository.ReplayPassSection
import com.music.musica.playback.EqualizerMode
import com.music.musica.playback.EqualizerPreset
import com.music.musica.ui.components.BrowseActionTarget
import com.music.musica.ui.navigation.AppNavigator
import com.music.musica.ui.viewmodel.AppContainerViewModelDeps
import com.music.musica.ui.viewmodel.BrowseFeedController
import com.music.musica.ui.viewmodel.DetailAndLibraryController
import com.music.musica.ui.viewmodel.LyricsController
import com.music.musica.ui.viewmodel.MainViewModelDeps
import com.music.musica.ui.viewmodel.PlayerPort
import com.music.musica.ui.viewmodel.SearchController
import com.music.musica.ui.viewmodel.SettingsAndUpdatesController
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

const val LOCAL_LIKED_SONGS_BROWSE_ID = "local_liked_songs"

data class DeletedLocalPlaylistSnapshot(
    val title: String,
    val tracks: List<Song>,
)

/**
 * Pure, constructor-injected root [ViewModel] composing focused domain controllers:
 * [BrowseFeedController], [SearchController], [DetailAndLibraryController], [LyricsController],
 * and [SettingsAndUpdatesController]. Constructible directly in JVM unit tests with a fake
 * [MainViewModelDeps] container.
 */
class MainViewModel internal constructor(
    private val deps: MainViewModelDeps,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    suggestionDebounceMs: Long = 260L,
) : ViewModel() {

    val player: PlayerPort get() = deps.player

    val loadedSettings = deps.settingsAndUpdates.loadedSettings
    val settings = deps.settingsAndUpdates.settings
    val authSession = deps.settingsAndUpdates.authSession
    val authNotice = deps.settingsAndUpdates.authNotice
    val playerState = deps.player.state
    val playbackProgress = deps.player.progress
    val networkType = deps.settingsAndUpdates.networkType
    val appInstalledAtMs: Long get() = deps.settingsAndUpdates.appInstalledAtMs

    val detailAndLibrary = DetailAndLibraryController(
        scope = viewModelScope,
        library = deps.library,
        player = deps.player,
        isSignedIn = { deps.settingsAndUpdates.isSignedIn },
        getString = { resId -> deps.getString(resId) },
        formatError = deps::formatError,
    )

    val browseFeed = BrowseFeedController(
        scope = viewModelScope,
        port = deps.browse,
        player = deps.player,
        settings = settings,
        recentlyPlayedSongs = detailAndLibrary.recentlyPlayedSongs,
        openDetail = detailAndLibrary::openDetail,
        formatError = deps::formatError,
        ioDispatcher = ioDispatcher,
    )

    val search = SearchController(
        scope = viewModelScope,
        port = deps.search,
        onShelfItemClick = { detailAndLibrary.handleShelfItemClick(it) },
        formatError = deps::formatError,
        suggestionDebounceMs = suggestionDebounceMs,
    )

    val lyrics = LyricsController(
        scope = viewModelScope,
        port = deps.lyrics,
        playerState = playerState,
        settings = settings,
        getString = { resId, args -> deps.getString(resId, *args) },
    )

    val settingsAndUpdates = SettingsAndUpdatesController(
        scope = viewModelScope,
        port = deps.settingsAndUpdates,
        player = deps.player,
        onLanguageChanged = {
            browseFeed.loadHome(isRefresh = true)
            browseFeed.loadTopPicks(rebuild = true)
            browseFeed.loadExplore(isRefresh = true)
            browseFeed.loadMixes(isRefresh = true)
        },
        getString = { resId, args -> deps.getString(resId, *args) },
        ioDispatcher = ioDispatcher,
    )

    // ---- Exposed StateFlows & Unified Navigator ----

    val navigator: AppNavigator get() = detailAndLibrary.navigator
    val detailStates get() = detailAndLibrary.detailStates
    val detailLoadingMore get() = detailAndLibrary.detailLoadingMore
    val detailLoadMoreError get() = detailAndLibrary.detailLoadMoreError
    val libraryNotice get() = detailAndLibrary.libraryNotice

    val availableUpdate get() = settingsAndUpdates.availableUpdate
    val updateDownloadState get() = settingsAndUpdates.updateDownloadState
    val checkingUpdate get() = settingsAndUpdates.checkingUpdate
    val showUpdateDialog get() = settingsAndUpdates.showUpdateDialog
    val audioCacheBytes get() = settingsAndUpdates.audioCacheBytes
    val downloadCacheBytes get() = settingsAndUpdates.downloadCacheBytes

    val likedSongs get() = detailAndLibrary.likedSongs
    val likedIds get() = detailAndLibrary.likedIds
    val dislikedIds get() = detailAndLibrary.dislikedIds
    val localPlaylists get() = detailAndLibrary.localPlaylists
    val subscribedArtistIds get() = detailAndLibrary.subscribedArtistIds
    val subscribedArtists get() = detailAndLibrary.subscribedArtists
    val savedCollectionIds get() = detailAndLibrary.savedCollectionIds
    val savedCollections get() = detailAndLibrary.savedCollections
    val recentHistory get() = detailAndLibrary.recentHistory
    val recentlyPlayedSongs get() = detailAndLibrary.recentlyPlayedSongs
    val recentSearches get() = detailAndLibrary.recentSearches
    val downloads get() = detailAndLibrary.downloads
    val downloadedIds get() = detailAndLibrary.downloadedIds
    val remoteLibrary get() = detailAndLibrary.remoteLibrary
    val libraryRefreshing get() = detailAndLibrary.libraryRefreshing
    val replayPeriod get() = detailAndLibrary.replayPeriod
    val replayLandingSection get() = detailAndLibrary.replayLandingSection
    val replaySummary get() = detailAndLibrary.replaySummary
    val allTimeReplaySummary get() = detailAndLibrary.allTimeReplaySummary

    val homeState get() = browseFeed.homeState
    val homeRefreshing get() = browseFeed.homeRefreshing
    val topPicks get() = browseFeed.topPicks
    val topPicksLoading get() = browseFeed.topPicksLoading
    val activeTopPickLoadingKey get() = browseFeed.activeTopPickLoadingKey
    val exploreState get() = browseFeed.exploreState
    val exploreRefreshing get() = browseFeed.exploreRefreshing
    val mixesState get() = browseFeed.mixesState
    val mixesRefreshing get() = browseFeed.mixesRefreshing

    val searchQuery get() = search.searchQuery
    val searchFilter get() = search.searchFilter
    val searchSuggestions get() = search.searchSuggestions
    val searchTypeaheadItems get() = search.searchTypeaheadItems
    val searchResults get() = search.searchResults
    val searchHasMore get() = search.searchHasMore
    val searchLoadingMore get() = search.searchLoadingMore
    val searchLoadMoreError get() = search.searchLoadMoreError
    val homeLoadMoreError get() = browseFeed.homeLoadMoreError

    val lyricsState get() = lyrics.lyricsState
    val lyricsProviderStatuses get() = lyrics.providerStatuses
    val lyricsDisplayMode get() = lyrics.displayMode
    val lyricsSubLines get() = lyrics.subLines
    val lyricsTranslationLoading get() = lyrics.translationLoading
    val lyricsTranslationNotice get() = lyrics.translationNotice

    init {
        deps.player.connect()
        viewModelScope.launch {
            loadedSettings.filterNotNull().first()
            browseFeed.loadHome(isRefresh = false)
            browseFeed.loadTopPicks(rebuild = false)
        }
        refreshAccountProfileOnly()
        observeNetworkRecovery()
        settingsAndUpdates.checkForUpdateOnLaunch()
    }

    private fun observeNetworkRecovery() {
        viewModelScope.launch {
            var prevType = networkType.value
            networkType.collect { type ->
                val wasOffline = prevType == NetworkType.OFFLINE
                val isOffline = type == NetworkType.OFFLINE
                val wifiOnly = settings.value.wifiOnlyDownloads
                if (wasOffline && !isOffline) {
                    browseFeed.onNetworkRecovered()
                    detailAndLibrary.onNetworkRecovered(
                        isWifi = type == NetworkType.WIFI,
                        wifiOnlyDownloads = wifiOnly,
                    )
                } else if (prevType != NetworkType.WIFI && type == NetworkType.WIFI && wifiOnly) {
                    detailAndLibrary.onNetworkRecovered(
                        isWifi = true,
                        wifiOnlyDownloads = true,
                    )
                }
                prevType = type
            }
        }
    }

    // ---- Auth Coordination ----

    fun completeOnboarding() = settingsAndUpdates.completeOnboarding()
    fun consumeAuthNotice() = deps.settingsAndUpdates.consumeAuthNotice()
    fun consumeLibraryNotice() = detailAndLibrary.consumeLibraryNotice()

    fun onGoogleCookieCaptured(cookie: String) {
        if (!deps.settingsAndUpdates.saveSession(GoogleSession(cookie = cookie))) return
        deps.settingsAndUpdates.clearNetworkSessionCaches()
        deps.settingsAndUpdates.clearStreamAndBrowseCaches()
        settingsAndUpdates.completeOnboarding()
        refreshAccountProfileOnly()
        detailAndLibrary.syncSignedInLibrary()
        browseFeed.loadHome(isRefresh = true)
        browseFeed.loadTopPicks(rebuild = true)
        browseFeed.loadMixes(isRefresh = true)
    }

    fun signOut() {
        deps.settingsAndUpdates.clearSession()
        deps.settingsAndUpdates.clearNetworkSessionCaches()
        deps.settingsAndUpdates.clearWebViewCookies()
        detailAndLibrary.onSignedOut()
        deps.settingsAndUpdates.clearStreamAndBrowseCaches()
        browseFeed.loadHome(isRefresh = true)
        browseFeed.loadTopPicks(rebuild = true)
        browseFeed.loadMixes(isRefresh = true)
    }

    private fun refreshAccountProfileOnly() {
        if (!deps.settingsAndUpdates.isSignedIn) return
        viewModelScope.launch {
            deps.settingsAndUpdates.fetchAccountProfile()?.let { deps.settingsAndUpdates.updateProfile(it) }
        }
    }

    // ---- Delegated Actions ----

    fun ensureExploreLoaded() = browseFeed.ensureExploreLoaded()
    fun ensureMixesLoaded() = browseFeed.ensureMixesLoaded()
    fun ensureRemoteLibraryLoaded() = detailAndLibrary.ensureRemoteLibraryLoaded()
    fun loadHome(isRefresh: Boolean = true, onRefreshFailed: ((String) -> Unit)? = null) =
        browseFeed.loadHome(isRefresh, onRefreshFailed)
    fun loadMoreHome() = browseFeed.loadMoreHome()
    fun refreshTopPicksIfStale() = browseFeed.refreshTopPicksIfStale()
    fun openTopPick(pick: TopPick, sourceLabelOverride: String? = null, onFailure: () -> Unit) =
        browseFeed.openTopPick(pick, sourceLabelOverride, onFailure)
    fun loadExplore(isRefresh: Boolean = true) = browseFeed.loadExplore(isRefresh)
    fun loadMixes(isRefresh: Boolean = true) = browseFeed.loadMixes(isRefresh)

    fun onSearchQueryChange(newQuery: String) = search.onQueryChange(newQuery)
    fun submitSearch(query: String, filter: SearchFilter = searchFilter.value) = search.submitSearch(query, filter)
    fun loadMoreSearch() = search.loadMore()
    fun selectSearchFilter(filter: SearchFilter) = search.selectFilter(filter)
    fun handleSearchResultClick(item: ShelfItem) = search.handleResultClick(item)
    fun handleRecentSearchClick(entity: SearchHistoryEntity) = search.handleRecentClick(entity)
    fun deleteRecentSearch(id: String) = search.deleteRecent(id)
    fun clearRecentSearches() = search.clearRecent()

    fun openDetail(browseId: String, params: String? = null) = detailAndLibrary.openDetail(browseId, params)
    fun openLocalPlaylist(playlist: UserPlaylist) = detailAndLibrary.openLocalPlaylist(playlist)
    fun openLikedSongs(title: String = deps.getString(com.music.musica.R.string.library_liked_songs)) =
        detailAndLibrary.openLikedSongs(title)
    fun retryTopDetail() = detailAndLibrary.retryTopDetail()
    fun loadMoreDetail() = detailAndLibrary.loadMoreDetail()
    fun handleShelfItemClick(
        item: ShelfItem,
        contextTracks: List<Song> = emptyList(),
        sourceLabel: String? = null,
        sourceBrowseId: String? = null,
    ) = detailAndLibrary.handleShelfItemClick(item, contextTracks, sourceLabel, sourceBrowseId)
    fun playTracks(
        tracks: List<Song>,
        startIndex: Int,
        shuffled: Boolean,
        sourceLabel: String? = null,
        sourceBrowseId: String? = null,
    ) = detailAndLibrary.playTracks(tracks, startIndex, shuffled, sourceLabel, sourceBrowseId)
    fun setPreferredAudioDevice(deviceId: Int?) = deps.player.setPreferredAudioDevice(deviceId)
    fun toggleLike(song: Song) = detailAndLibrary.toggleLike(song)
    fun toggleDislike(song: Song) = detailAndLibrary.toggleDislike(song)
    fun startRadio(song: Song) = detailAndLibrary.startRadio(song)
    fun createPlaylist(title: String) = detailAndLibrary.createPlaylist(title)
    fun renamePlaylist(playlistId: String, newTitle: String) = detailAndLibrary.renamePlaylist(playlistId, newTitle)
    fun deletePlaylist(playlistId: String, onDeleted: ((DeletedLocalPlaylistSnapshot?) -> Unit)? = null) =
        detailAndLibrary.deletePlaylist(playlistId, onDeleted)
    fun restoreDeletedPlaylist(snapshot: DeletedLocalPlaylistSnapshot) = detailAndLibrary.restoreDeletedPlaylist(snapshot)
    fun togglePlaylistPin(playlistId: String) = detailAndLibrary.togglePlaylistPin(playlistId)
    fun toggleArtistSubscribed(browseId: String, name: String, thumbnailUrl: String?) =
        detailAndLibrary.toggleArtistSubscribed(browseId, name, thumbnailUrl)
    fun toggleSaveCollection(
        browseId: String,
        type: BrowseType,
        title: String,
        subtitle: String?,
        thumbnailUrl: String?,
    ) = detailAndLibrary.toggleSaveCollection(browseId, type, title, subtitle, thumbnailUrl)
    fun playBrowseTarget(target: BrowseActionTarget, shuffled: Boolean, onResult: ((Boolean) -> Unit)? = null) =
        detailAndLibrary.playBrowseTarget(target, shuffled, onResult)
    fun queueBrowseTarget(target: BrowseActionTarget, playNext: Boolean, onResult: ((Boolean) -> Unit)? = null) =
        detailAndLibrary.queueBrowseTarget(target, playNext, onResult)
    fun downloadBrowseTarget(target: BrowseActionTarget, onResult: ((Boolean) -> Unit)? = null) =
        detailAndLibrary.downloadBrowseTarget(target, onResult)
    fun addSongToPlaylist(playlistId: String, song: Song) = detailAndLibrary.addSongToPlaylist(playlistId, song)
    fun createPlaylistAndAddSong(title: String, song: Song) = detailAndLibrary.createPlaylistAndAddSong(title, song)
    fun toggleDownload(song: Song) = detailAndLibrary.toggleDownload(song)
    fun downloadAll(songs: List<Song>, collectionId: String? = null, collectionTitle: String? = null) =
        detailAndLibrary.downloadAll(songs, collectionId, collectionTitle)
    fun retryDownload(song: Song) = detailAndLibrary.retryDownload(song)
    fun cancelDownload(videoId: String) = detailAndLibrary.cancelDownload(videoId)
    fun removeDownload(videoId: String) = detailAndLibrary.removeDownload(videoId)
    fun clearHistory() = detailAndLibrary.clearHistory()
    fun refreshLibrary() = detailAndLibrary.refreshLibrary()
    fun selectReplayPeriod(period: ReplayPeriod) = detailAndLibrary.selectReplayPeriod(period)
    fun prepareReplayLaunch(section: ReplayPassSection) = detailAndLibrary.prepareReplayLaunch(section)

    fun selectOrFetchLyricsProvider(song: Song, source: LyricsSourceId) = lyrics.selectOrFetchProvider(song, source)
    fun retryLyrics() = lyrics.retryLyrics()
    fun toggleLyricsRomanization() = lyrics.toggleRomanization()
    fun toggleLyricsTranslation() = lyrics.toggleTranslation()
    fun updateLyricsOffset(offsetMs: Long) = lyrics.updateOffset(offsetMs)

    fun dismissHomeSignInBanner() = settingsAndUpdates.dismissHomeSignInBanner()
    fun refreshAudioCacheSize() = settingsAndUpdates.refreshAudioCacheSize()
    fun setThemeMode(mode: ThemeMode) = settingsAndUpdates.setThemeMode(mode)
    fun setPlayerTheme(theme: PlayerTheme) = settingsAndUpdates.setPlayerTheme(theme)
    fun setFullBleedCoverArt(enabled: Boolean) = settingsAndUpdates.setFullBleedCoverArt(enabled)
    fun setShowVolumeSlider(enabled: Boolean) = settingsAndUpdates.setShowVolumeSlider(enabled)
    fun setShowRemainingTime(enabled: Boolean) = settingsAndUpdates.setShowRemainingTime(enabled)
    fun setBlurUnfocusedLyrics(enabled: Boolean) = settingsAndUpdates.setBlurUnfocusedLyrics(enabled)
    fun setShowLyricsPreviewStrip(enabled: Boolean) = settingsAndUpdates.setShowLyricsPreviewStrip(enabled)
    fun setSleepTimerFadeOut(enabled: Boolean) = settingsAndUpdates.setSleepTimerFadeOut(enabled)
    fun setAudioCacheLimitMb(mb: Int) = settingsAndUpdates.setAudioCacheLimitMb(mb)
    fun setFrostedGlass(enabled: Boolean) = settingsAndUpdates.setFrostedGlass(enabled)
    fun setGlassPerformanceMode(enabled: Boolean) = settingsAndUpdates.setGlassPerformanceMode(enabled)
    fun setReduceAnimation(enabled: Boolean) = settingsAndUpdates.setReduceAnimation(enabled)
    fun setHideTopPicks(hidden: Boolean) = settingsAndUpdates.setHideTopPicks(hidden)
    fun setSyncPlaybackHistoryToYtm(enabled: Boolean) = settingsAndUpdates.setSyncPlaybackHistoryToYtm(enabled)
    suspend fun exportFullBackupJson(): String = settingsAndUpdates.exportFullBackupJson()
    suspend fun importBackupJson(raw: String, mode: BackupImportMode = BackupImportMode.MERGE): BackupImportResult =
        settingsAndUpdates.importBackupJson(raw, mode)
    fun setCrossfadeSeconds(seconds: Int) = settingsAndUpdates.setCrossfadeSeconds(seconds)
    fun setSkipSilence(enabled: Boolean) = settingsAndUpdates.setSkipSilence(enabled)
    fun setAutoplay(enabled: Boolean) = settingsAndUpdates.setAutoplay(enabled)
    fun setPlaybackSpeed(speed: Float) = settingsAndUpdates.setPlaybackSpeed(speed)
    fun setWifiQuality(quality: AudioQuality) = settingsAndUpdates.setWifiQuality(quality)
    fun setCellularQuality(quality: AudioQuality) = settingsAndUpdates.setCellularQuality(quality)
    fun setDownloadQuality(quality: AudioQuality) = settingsAndUpdates.setDownloadQuality(quality)
    fun setWifiOnlyDownloads(enabled: Boolean) = settingsAndUpdates.setWifiOnlyDownloads(enabled)
    fun setPreferWordLyrics(prefer: Boolean) = settingsAndUpdates.setPreferWordLyrics(prefer)
    fun setTranslationLanguage(languageCode: String) = settingsAndUpdates.setTranslationLanguage(languageCode)
    fun setShowLyricsCardLogo(show: Boolean) = settingsAndUpdates.setShowLyricsCardLogo(show)
    fun setEqualizerEnabled(enabled: Boolean) = settingsAndUpdates.setEqualizerEnabled(enabled)
    fun setEqualizerMode(mode: EqualizerMode) = settingsAndUpdates.setEqualizerMode(mode)
    fun setEqualizerTone(x: Int, y: Int) = settingsAndUpdates.setEqualizerTone(x, y)
    fun setEqualizerFocused(focused: Boolean) = settingsAndUpdates.setEqualizerFocused(focused)
    fun setEqualizerBalance(balance: Float) = settingsAndUpdates.setEqualizerBalance(balance)
    fun setEqualizerBands(bands: List<Float>) = settingsAndUpdates.setEqualizerBands(bands)
    fun setEqualizerPreset(preset: EqualizerPreset) = settingsAndUpdates.setEqualizerPreset(preset)
    fun toggleLyricsSource(src: LyricsSourceId, enabled: Boolean) = settingsAndUpdates.toggleLyricsSource(src, enabled)
    fun moveLyricsSourceUp(src: LyricsSourceId) = settingsAndUpdates.moveLyricsSourceUp(src)
    fun setAppLanguage(language: AppLanguage) = settingsAndUpdates.setAppLanguage(language)
    fun clearAudioCache() = settingsAndUpdates.clearAudioCache()
    fun clearImageCache() = settingsAndUpdates.clearImageCache()

    fun checkForUpdatesManually(onMessage: (String) -> Unit) = settingsAndUpdates.checkForUpdatesManually(onMessage)
    fun openUpdateDialog() = settingsAndUpdates.openUpdateDialog()
    fun dismissUpdateDialog() = settingsAndUpdates.dismissUpdateDialog()
    fun downloadAvailableUpdate() = settingsAndUpdates.downloadAvailableUpdate()
    fun cancelUpdateDownload() = settingsAndUpdates.cancelUpdateDownload()
    fun installDownloadedUpdate(onPermissionNeeded: () -> Unit, onFailed: () -> Unit) =
        settingsAndUpdates.installDownloadedUpdate(onPermissionNeeded, onFailed)

    companion object {
        fun factory(application: Application): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                val container = (application as MusicaApplication).container
                return MainViewModel(AppContainerViewModelDeps(application, container)) as T
            }
        }
    }
}
