package com.music.musica.ui

import android.graphics.Bitmap
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.musica.R
import com.music.musica.core.auth.GoogleSession
import com.music.musica.core.model.AppLanguage
import com.music.musica.core.model.DetailPage
import com.music.musica.core.model.ShelfItem
import com.music.musica.core.model.Song
import com.music.musica.core.model.UiState
import com.music.musica.core.settings.UserSettings
import com.music.musica.playback.AudioOutputSnapshot
import com.music.musica.playback.PlayerUiState
import com.music.musica.ui.components.PlaylistMenuContext
import com.music.musica.ui.navigation.AppRoute
import com.music.musica.ui.player.LyricsShareLine
import com.music.musica.ui.player.NowPlayingSheet
import com.music.musica.ui.player.PlayerSheetMotion
import com.music.musica.ui.player.SyncedLyricsPanel
import com.music.musica.ui.screens.DetailScreen
import com.music.musica.ui.screens.DownloadsScreen
import com.music.musica.ui.screens.HistoryScreen
import com.music.musica.ui.screens.ReplayScreen
import com.music.musica.ui.screens.SettingsModalRequest
import com.music.musica.ui.screens.SettingsScreen
import com.music.musica.ui.screens.TrackSortOrder
import dev.chrisbanes.haze.HazeState

// Full-screen overlay hosts keep high-frequency and screen-specific flow collection scoped locally.

@Composable
internal fun SettingsOverlayHost(
    vm: MainViewModel,
    settings: UserSettings,
    authSession: GoogleSession?,
    hazeState: HazeState,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onSignIn: () -> Unit,
    onOpenEqualizer: () -> Unit,
    onOpenDownloads: () -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit,
    onApplyLanguage: (AppLanguage) -> Unit,
    onOpenModal: (SettingsModalRequest) -> Unit,
    onShowSnackbar: (String, String?, (() -> Unit)?) -> Unit,
) {
    val resources = LocalResources.current
    val networkType by vm.networkType.collectAsStateWithLifecycle()
    val audioCacheBytes by vm.audioCacheBytes.collectAsStateWithLifecycle()
    val downloadCacheBytes by vm.downloadCacheBytes.collectAsStateWithLifecycle()
    val availableUpdate by vm.availableUpdate.collectAsStateWithLifecycle()
    val checkingUpdate by vm.checkingUpdate.collectAsStateWithLifecycle()
    SettingsScreen(
        settings = settings,
        profile = authSession?.profile,
        isSignedIn = authSession?.isSignedIn == true,
        networkType = networkType,
        audioCacheBytes = audioCacheBytes,
        downloadCacheBytes = downloadCacheBytes,
        hazeState = hazeState,
        frostedGlassEnabled = settings.frostedGlassEnabled,
        bottomPadding = bottomPadding,
        onBack = onBack,
        onSignIn = onSignIn,
        onSetSyncYtmHistory = vm::setSyncPlaybackHistoryToYtm,
        onSetCrossfade = vm::setCrossfadeSeconds,
        onSetSkipSilence = vm::setSkipSilence,
        onSetAutoplay = vm::setAutoplay,
        onOpenEqualizer = onOpenEqualizer,
        onSetDownloadQuality = vm::setDownloadQuality,
        onSetWifiOnlyDownloads = vm::setWifiOnlyDownloads,
        onSetTheme = vm::setThemeMode,
        onSetPlayerTheme = vm::setPlayerTheme,
        onSetFullBleedCover = vm::setFullBleedCoverArt,
        onSetShowVolumeSlider = vm::setShowVolumeSlider,
        onSetShowRemainingTime = vm::setShowRemainingTime,
        onSetFrostedGlass = vm::setFrostedGlass,
        onSetGlassPerformanceMode = vm::setGlassPerformanceMode,
        onSetReduceAnimation = vm::setReduceAnimation,
        onSetHideTopPicks = vm::setHideTopPicks,
        onSetPreferWordLyrics = vm::setPreferWordLyrics,
        onSetBlurUnfocusedLyrics = vm::setBlurUnfocusedLyrics,
        onSetShowLyricsPreview = vm::setShowLyricsPreviewStrip,
        onToggleLyricsSource = vm::toggleLyricsSource,
        onMoveLyricsSourceUp = vm::moveLyricsSourceUp,
        onSetAudioCacheLimitMb = vm::setAudioCacheLimitMb,
        onOpenDownloads = onOpenDownloads,
        onClearAudioCache = {
            vm.clearAudioCache()
            onShowSnackbar(resources.getString(R.string.settings_cache_cleared), null, null)
        },
        onClearImageCache = {
            vm.clearImageCache()
            onShowSnackbar(resources.getString(R.string.settings_cache_cleared), null, null)
        },
        onExportBackup = onExportBackup,
        onImportBackup = onImportBackup,
        onSetLanguage = { lang ->
            vm.setAppLanguage(lang)
            onApplyLanguage(lang)
        },
        onOpenModal = onOpenModal,
        availableUpdateVersion = availableUpdate?.version,
        checkingUpdate = checkingUpdate,
        onCheckUpdates = {
            if (availableUpdate != null) {
                vm.openUpdateDialog()
            } else {
                vm.checkForUpdatesManually { msg ->
                    onShowSnackbar(msg, null, null)
                }
            }
        },
    )
}

@Composable
internal fun HistoryOverlayHost(
    vm: MainViewModel,
    activeVideoId: String?,
    isPlaying: Boolean,
    downloadedIds: Set<String>,
    hazeState: HazeState,
    frostedGlassEnabled: Boolean,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onSongMore: (Song) -> Unit,
    onRequestClearConfirm: () -> Unit,
) {
    val recentHistory by vm.recentHistory.collectAsStateWithLifecycle()
    val historyLabel = stringResource(R.string.library_history)
    HistoryScreen(
        events = recentHistory,
        activeVideoId = activeVideoId,
        isPlaying = isPlaying,
        downloadedIds = downloadedIds,
        hazeState = hazeState,
        frostedGlassEnabled = frostedGlassEnabled,
        bottomPadding = bottomPadding,
        onBack = onBack,
        onPlaySong = { vm.player.playSong(it, sourceLabel = historyLabel) },
        onSongMore = onSongMore,
        onRequestClearConfirm = onRequestClearConfirm,
    )
}

@Composable
internal fun ReplayOverlayHost(
    vm: MainViewModel,
    hazeState: HazeState,
    frostedGlassEnabled: Boolean,
    reduceAnimation: Boolean,
    bottomPadding: Dp,
    onBack: () -> Unit,
) {
    val replayPeriod by vm.replayPeriod.collectAsStateWithLifecycle()
    val replaySummary by vm.replaySummary.collectAsStateWithLifecycle()
    val landingSection by vm.replayLandingSection.collectAsStateWithLifecycle()
    val replayLabel = stringResource(R.string.replay_title)
    ReplayScreen(
        period = replayPeriod,
        summary = replaySummary,
        landingSection = landingSection,
        hazeState = hazeState,
        frostedGlassEnabled = frostedGlassEnabled,
        reduceAnimation = reduceAnimation,
        bottomPadding = bottomPadding,
        onSelectPeriod = vm::selectReplayPeriod,
        onBack = onBack,
        onPlayTopSongs = { songs, idx ->
            vm.playTracks(songs, idx, shuffled = null, sourceLabel = replayLabel)
        },
        onOpenArtist = { artistId -> vm.openDetail(artistId) },
        onOpenAlbum = { albumId -> vm.openDetail(albumId) },
    )
}

@Composable
internal fun DownloadsOverlayHost(
    vm: MainViewModel,
    settings: UserSettings,
    hazeState: HazeState,
    frostedGlassEnabled: Boolean,
    bottomPadding: Dp,
    onRequestNotifications: () -> Unit,
    onBack: () -> Unit,
) {
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val networkType by vm.networkType.collectAsStateWithLifecycle()
    val downloadsLabel = stringResource(R.string.library_downloads)
    DownloadsScreen(
        downloads = downloads,
        wifiOnlyDownloads = settings.wifiOnlyDownloads,
        networkType = networkType,
        hazeState = hazeState,
        frostedGlassEnabled = frostedGlassEnabled,
        bottomPadding = bottomPadding,
        onBack = onBack,
        onPlayTracks = { songs, idx ->
            vm.playTracks(songs, idx, shuffled = null, sourceLabel = downloadsLabel)
        },
        onRetryDownload = { song ->
            onRequestNotifications()
            vm.retryDownload(song)
        },
        onCancelDownload = vm::cancelDownload,
        onRemoveDownload = vm::removeDownload,
    )
}

@Composable
internal fun NowPlayingOverlayHost(
    vm: MainViewModel,
    playerState: PlayerUiState,
    likedIds: Set<String>,
    settings: UserSettings,
    effectiveReduceAnimation: Boolean,
    audioOutputSnapshot: AudioOutputSnapshot,
    playerHazeState: HazeState?,
    onDismiss: () -> Unit,
    onOpenMoreActions: (Song) -> Unit,
    onOpenLyricsProviders: () -> Unit,
    onOpenLyricsOffset: () -> Unit,
    onOpenLyricsShare: (Song, List<LyricsShareLine>, Bitmap?) -> Unit,
    onOpenAudioOutput: () -> Unit,
    sheetMotion: PlayerSheetMotion? = null,
) {
    val progressState = vm.playbackProgress.collectAsStateWithLifecycle()
    val progressProvider = remember(progressState) { { progressState.value } }
    val lyricsState by vm.lyricsState.collectAsStateWithLifecycle()
    val lyricsProviderStatuses by vm.lyricsProviderStatuses.collectAsStateWithLifecycle()
    val lyricsDisplayMode by vm.lyricsDisplayMode.collectAsStateWithLifecycle()
    val lyricsSubLines by vm.lyricsSubLines.collectAsStateWithLifecycle()
    val lyricsTranslationLoading by vm.lyricsTranslationLoading.collectAsStateWithLifecycle()
    val lyricsTranslationNotice by vm.lyricsTranslationNotice.collectAsStateWithLifecycle()
    val currentSong = playerState.currentSong
    var lyricsPickingActive by remember(currentSong?.videoId) { mutableStateOf(false) }

    NowPlayingSheet(
        playerState = playerState,
        progressProvider = progressProvider,
        isLiked = currentSong != null && currentSong.videoId in likedIds,
        lyricsState = lyricsState,
        lyricsTranslationNotice = lyricsTranslationNotice,
        activeAudioOutput = audioOutputSnapshot.activeDevice,
        playerTheme = settings.playerTheme,
        fullBleedCoverArt = settings.fullBleedCoverArt,
        showVolumeSlider = settings.showVolumeSlider,
        showRemainingTime = settings.showRemainingTime,
        showLyricsPreviewStrip = settings.showLyricsPreviewStrip,
        reduceAnimation = effectiveReduceAnimation,
        playerHazeState = playerHazeState,
        lyricsPickingActive = lyricsPickingActive,
        onLyricsPickingChange = { lyricsPickingActive = it },
        lyricsContent = { mod, captureBackdrop ->
            SyncedLyricsPanel(
                song = currentSong,
                lyricsState = lyricsState,
                progressProvider = progressProvider,
                isPlaying = playerState.isPlaying,
                playbackSpeed = playerState.playbackSpeed,
                blurUnfocusedLyrics = settings.blurUnfocusedLyrics,
                reduceAnimation = effectiveReduceAnimation,
                providerStatuses = lyricsProviderStatuses,
                providerOrder = settings.lyricsSourceOrder,
                displayMode = lyricsDisplayMode,
                subLyricsLines = lyricsSubLines,
                translationLoading = lyricsTranslationLoading,
                translationNotice = lyricsTranslationNotice,
                showLyricsCardLogo = settings.showLyricsCardLogo,
                showInlineChips = false,
                externalPickingActive = lyricsPickingActive,
                onPickingActiveChange = { lyricsPickingActive = it },
                captureBackdropBitmap = captureBackdrop,
                onRequestOpenProviderSheet = onOpenLyricsProviders,
                onRequestOpenOffsetSheet = onOpenLyricsOffset,
                onRequestOpenShareSheet = onOpenLyricsShare,
                onSeekTo = { vm.player.seekTo(it) },
                onChangeOffset = vm::updateLyricsOffset,
                onSelectProvider = { src ->
                    currentSong?.let { vm.selectOrFetchLyricsProvider(it, src) }
                },
                onRetry = vm::retryLyrics,
                onToggleRomanize = vm::toggleLyricsRomanization,
                onToggleTranslate = vm::toggleLyricsTranslation,
                onSetShowLyricsCardLogo = vm::setShowLyricsCardLogo,
                modifier = mod,
            )
        },
        onDismiss = onDismiss,
        onTogglePlayPause = { vm.player.togglePlayPause() },
        onSkipNext = { vm.player.skipNext() },
        onSkipPrevious = { vm.player.skipPrevious() },
        onSeekTo = { vm.player.seekTo(it) },
        onToggleShuffle = { vm.player.toggleShuffle() },
        onCycleRepeat = { vm.player.cycleRepeatMode() },
        onToggleLike = { currentSong?.let(vm::toggleLike) },
        onToggleAutoplay = { _ -> vm.player.toggleAutoplay() },
        onToggleRemainingTime = { vm.setShowRemainingTime(!settings.showRemainingTime) },
        onSelectQueueIndex = { vm.player.selectQueueIndex(it) },
        onMoveQueueItem = { from, to -> vm.player.moveQueueItem(from, to) },
        onRemoveQueueItem = { vm.player.removeQueueItem(it) },
        onClearUpcomingQueue = { vm.player.clearUserQueue() },
        onGoToArtist = { artistId -> vm.openDetail(artistId) },
        onGoToAlbum = { albumId -> vm.openDetail(albumId) },
        onOpenSourceBrowse = { browseId -> vm.openDetail(browseId) },
        onOpenMoreActions = onOpenMoreActions,
        onOpenLyricsProviders = onOpenLyricsProviders,
        onOpenAudioOutput = onOpenAudioOutput,
        sheetMotion = sheetMotion,
    )
}

@Composable
internal fun DetailOverlayHost(
    vm: MainViewModel,
    route: AppRoute.Detail,
    activeVideoId: String?,
    isPlaying: Boolean,
    downloadedIds: Set<String>,
    subscribedArtistIds: Set<String>,
    savedCollectionIds: Set<String>,
    hazeState: HazeState,
    settings: UserSettings,
    effectiveReduceAnimation: Boolean,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onRequestNotificationsOnce: () -> Unit,
    onOpenBrowseMore: (ShelfItem) -> Unit,
    onOpenSongMore: (Song, PlaylistMenuContext?) -> Unit,
    onPlayNext: (Song) -> Unit,
    onAddToQueue: (Song) -> Unit,
    onRequestOpenSortMenu: (TrackSortOrder, (TrackSortOrder) -> Unit) -> Unit,
    onShowSnackbar: (String, String?, (() -> Unit)?) -> Unit,
    listState: LazyListState = rememberLazyListState(),
) {
    val resources = LocalResources.current
    val detailStates by vm.detailStates.collectAsStateWithLifecycle()
    val detailLoadingMore by vm.detailLoadingMore.collectAsStateWithLifecycle()
    val detailLoadMoreError by vm.detailLoadMoreError.collectAsStateWithLifecycle()
    val lastKnown = remember(route.entryId) { arrayOf<UiState<DetailPage>>(UiState.Loading) }
    val detailState = detailStates[route.entryId]?.also { lastKnown[0] = it } ?: lastKnown[0]
    DetailScreen(
        state = detailState,
        activeVideoId = activeVideoId,
        isPlaying = isPlaying,
        downloadedIds = downloadedIds,
        subscribedArtistIds = subscribedArtistIds,
        savedCollectionIds = savedCollectionIds,
        isLoadingMore = detailLoadingMore,
        loadMoreError = detailLoadMoreError,
        hazeState = hazeState,
        frostedGlassEnabled = settings.frostedGlassEnabled,
        fullBleedCoverArt = settings.fullBleedCoverArt,
        reduceAnimation = effectiveReduceAnimation,
        bottomPadding = bottomPadding,
        onBack = onBack,
        onRetry = vm::retryTopDetail,
        onLoadMoreTracks = vm::loadMoreDetail,
        onPlayTracks = { tracks, idx, shuffled ->
            val page = (detailState as? UiState.Success)?.data
            vm.playTracks(
                tracks = tracks,
                startIndex = idx,
                shuffled = shuffled,
                sourceLabel = page?.title,
                sourceBrowseId = page?.browseId,
            )
        },
        onDownloadAll = { songs, collectionId, collectionTitle ->
            onRequestNotificationsOnce()
            vm.downloadAll(songs, collectionId, collectionTitle)
            onShowSnackbar(resources.getString(R.string.toast_download_started), null, null)
        },
        onToggleSubscribeArtist = { artistId, name, thumb ->
            val wasSub = artistId in subscribedArtistIds
            vm.toggleArtistSubscribed(artistId, name, thumb)
            val msg = if (wasSub) R.string.toast_unsubscribed else R.string.toast_subscribed
            onShowSnackbar(resources.getString(msg), null, null)
        },
        onToggleSaveCollection = { id, type, title, subtitle, thumb ->
            val wasSaved = id in savedCollectionIds
            vm.toggleSaveCollection(id, type, title, subtitle, thumb)
            val msg = if (wasSaved) R.string.toast_removed_library else R.string.toast_saved_library
            onShowSnackbar(resources.getString(msg), null, null)
        },
        onOpenArtist = { artistId -> vm.openDetail(artistId) },
        onOpenSeeAll = { browseId, params -> vm.openDetail(browseId, params) },
        onItemClick = { item -> vm.handleShelfItemClick(item) },
        onBrowseLongClick = onOpenBrowseMore,
        onSongMore = onOpenSongMore,
        onPlayNext = onPlayNext,
        onAddToQueue = onAddToQueue,
        onRequestOpenSortMenu = onRequestOpenSortMenu,
        listState = listState,
    )
}
