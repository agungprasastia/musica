package com.music.musica.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.music.musica.R
import com.music.musica.core.auth.AuthStoreNotice
import com.music.musica.core.auth.GoogleSession
import com.music.musica.core.model.AppLanguage
import com.music.musica.core.model.BrowseType
import com.music.musica.core.model.ShelfItem
import com.music.musica.core.model.Song
import com.music.musica.core.model.TopPick
import com.music.musica.core.model.TopPickKind
import com.music.musica.core.model.UiState
import com.music.musica.core.model.formatDuration
import com.music.musica.core.network.NetworkType
import com.music.musica.core.settings.UserSettings
import com.music.musica.data.backup.BackupImportErrorKind
import com.music.musica.data.backup.BackupImportMode
import com.music.musica.data.backup.BackupImportResult
import com.music.musica.data.backup.FullBackupSerializer
import com.music.musica.data.backup.MusicaBackupV2
import com.music.musica.data.backup.ParsedBackup
import com.music.musica.data.backup.UnsupportedBackupVersionException
import com.music.musica.data.lyrics.LyricsProviderStatus
import com.music.musica.playback.AudioOutputRouter
import com.music.musica.playback.AudioOutputSnapshot
import com.music.musica.playback.PlayerUiState
import com.music.musica.playback.rememberAudioOutputSnapshot
import com.music.musica.ui.components.BottomFadeScrim
import com.music.musica.ui.components.BrowseActionTarget
import com.music.musica.ui.components.BrowseActionsSheet
import com.music.musica.ui.components.FloatingBarsTapGuard
import com.music.musica.ui.components.FloatingGlassNavBar
import com.music.musica.ui.components.FloatingGlassNavRail
import com.music.musica.ui.components.GlassDialogButton
import com.music.musica.ui.components.LiquidGlassDialog
import com.music.musica.ui.components.LiquidGlassMenuRow
import com.music.musica.ui.components.LiquidGlassPopoverMenu
import com.music.musica.ui.components.LiquidGlassSnackbarHost
import com.music.musica.ui.components.LocalLiquidGlassEnabled
import com.music.musica.ui.components.LocalReduceAnimation
import com.music.musica.ui.components.MiniPlayer
import com.music.musica.ui.components.NavTabItem
import com.music.musica.ui.components.SongActionsSheet
import com.music.musica.ui.components.UpdateAvailableDialog
import com.music.musica.ui.components.glassContentColor
import com.music.musica.ui.navigation.AppRoute
import com.music.musica.ui.onboarding.OnboardingScreen
import com.music.musica.ui.onboarding.YtMusicLoginWebView
import com.music.musica.ui.player.AudioOutputSheet
import com.music.musica.ui.player.LyricsOffsetSheet
import com.music.musica.ui.player.LyricsProviderSheet
import com.music.musica.ui.player.LyricsShareLine
import com.music.musica.ui.player.LyricsShareSheet
import com.music.musica.ui.player.NowPlayingSheet
import com.music.musica.ui.player.PlaybackSpeedSheet
import com.music.musica.ui.player.SleepTimerSheet
import com.music.musica.ui.player.StatsForNerdsDialog
import com.music.musica.ui.player.SyncedLyricsPanel
import kotlin.math.abs
import com.music.musica.ui.screens.CreatePlaylistDialog
import com.music.musica.ui.screens.DetailScreen
import com.music.musica.ui.screens.DownloadsScreen
import com.music.musica.ui.screens.EqualizerPresetScreen
import com.music.musica.ui.screens.EqualizerScreen
import com.music.musica.ui.screens.ExploreScreen
import com.music.musica.ui.screens.HistoryScreen
import com.music.musica.ui.screens.HomeScreen
import com.music.musica.ui.screens.LibraryScreen
import com.music.musica.ui.screens.MixesScreen
import com.music.musica.ui.screens.PlaylistPickerSheet
import com.music.musica.ui.screens.ReplayScreen
import com.music.musica.ui.screens.SearchScreen
import com.music.musica.ui.screens.SettingsModalOverlay
import com.music.musica.ui.screens.SettingsModalRequest
import com.music.musica.ui.screens.SettingsScreen
import com.music.musica.ui.screens.TrackSortOrder
import androidx.compose.material3.Text
import com.music.musica.ui.theme.DarkStatusBarEffect
import com.music.musica.ui.theme.rememberSystemReduceAnimation
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class DetailSortMenuRequest(
    val current: TrackSortOrder,
    val onSelect: (TrackSortOrder) -> Unit,
)

private data class LyricsShareRequest(
    val song: Song,
    val pickedLines: List<LyricsShareLine>,
    val backdropBitmap: Bitmap?,
)

@Composable
internal fun MusicaAppRoot(
    vm: MainViewModel,
    initialSettings: UserSettings,
    onOpenEqualizer: (Int) -> Unit,
    onApplyLanguage: (AppLanguage) -> Unit,
    onShareSong: (Song) -> Unit,
    onRequestNotificationPermission: () -> Unit = {},
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    // Collect ONLY lightweight, low-frequency top-level flows here so per-tab updates
    // and 250ms playback progress ticks NEVER trigger full-tree recompositions.
    val loadedSettings by vm.loadedSettings.collectAsStateWithLifecycle()
    val settings = loadedSettings ?: initialSettings
    val authSession by vm.authSession.collectAsStateWithLifecycle()
    val authNotice by vm.authNotice.collectAsStateWithLifecycle()
    val playerState by vm.playerState.collectAsStateWithLifecycle()
    val detailStack by vm.detailStack.collectAsStateWithLifecycle()
    val likedIds by vm.likedIds.collectAsStateWithLifecycle()
    val dislikedIds by vm.dislikedIds.collectAsStateWithLifecycle()
    val subscribedArtistIds by vm.subscribedArtistIds.collectAsStateWithLifecycle()
    val savedCollectionIds by vm.savedCollectionIds.collectAsStateWithLifecycle()
    val downloadedIds by vm.downloadedIds.collectAsStateWithLifecycle()
    val availableUpdate by vm.availableUpdate.collectAsStateWithLifecycle()
    val updateDownloadState by vm.updateDownloadState.collectAsStateWithLifecycle()
    val showUpdateDialog by vm.showUpdateDialog.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var nowPlayingExpanded by rememberSaveable { mutableStateOf(false) }
    var onboardingLoginOpen by rememberSaveable { mutableStateOf(false) }
    var onboardingCompleting by rememberSaveable { mutableStateOf(false) }
    var btPermissionRequestedOnce by rememberSaveable { mutableStateOf(false) }
    var notificationPermissionAsked by rememberSaveable { mutableStateOf(false) }
    var appForeground by remember { mutableStateOf(true) }
    var audioOutputRefreshKey by remember { mutableIntStateOf(0) }
    var resumeTick by remember { mutableIntStateOf(0) }

    val systemReduceAnimation = rememberSystemReduceAnimation(refreshKey = resumeTick)
    val effectiveReduceAnimation = settings.reduceAnimation || systemReduceAnimation

    val snackbarHostState = remember { SnackbarHostState() }
    var activeSnackbarJob by remember { mutableStateOf<Job?>(null) }
    val showSnackbar: (String, String?, (() -> Unit)?) -> Unit = remember(scope, snackbarHostState) {
        { message, actionLabel, onAction ->
            activeSnackbarJob?.cancel()
            activeSnackbarJob = scope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                val result = snackbarHostState.showSnackbar(
                    message = message,
                    actionLabel = actionLabel,
                    duration = if (actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short,
                )
                if (result == SnackbarResult.ActionPerformed) {
                    onAction?.invoke()
                }
            }
        }
    }

    val requestNotificationsOnce: () -> Unit = remember(onRequestNotificationPermission) {
        {
            if (!notificationPermissionAsked) {
                notificationPermissionAsked = true
                onRequestNotificationPermission()
            }
        }
    }

    LaunchedEffect(playerState.currentSong) {
        if (playerState.currentSong == null) nowPlayingExpanded = false
    }
    LaunchedEffect(settings.onboardingCompleted, playerState.isPlaying) {
        if (settings.onboardingCompleted && playerState.isPlaying) {
            requestNotificationsOnce()
        }
    }
    LaunchedEffect(settings.onboardingCompleted) {
        if (settings.onboardingCompleted) onboardingCompleting = false
    }
    LaunchedEffect(authNotice) {
        val notice = authNotice ?: return@LaunchedEffect
        val message = when (notice) {
            AuthStoreNotice.SESSION_UNREADABLE -> resources.getString(R.string.auth_session_unreadable)
            AuthStoreNotice.SESSION_SAVE_FAILED -> resources.getString(R.string.auth_session_save_failed)
        }
        showSnackbar(message, null, null)
        vm.consumeAuthNotice()
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        appForeground = true
        audioOutputRefreshKey++
        resumeTick++
        vm.refreshTopPicksIfStale()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        appForeground = false
    }

    var actionMenuSong by remember { mutableStateOf<Song?>(null) }
    var actionMenuFromPlayer by remember { mutableStateOf(false) }
    var browseActionTarget by remember { mutableStateOf<BrowseActionTarget?>(null) }
    var playlistPickerSong by remember { mutableStateOf<Song?>(null) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showSleepSheet by remember { mutableStateOf(false) }
    var showStatsDialog by remember { mutableStateOf(false) }
    var showLyricsOffsetSheet by remember { mutableStateOf(false) }
    var showLyricsProviderSheet by remember { mutableStateOf(false) }
    var showAudioOutputSheet by remember { mutableStateOf(false) }
    var settingsModal by remember { mutableStateOf<SettingsModalRequest?>(null) }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var showClearHistoryConfirm by remember { mutableStateOf(false) }
    var detailSortMenu by remember { mutableStateOf<DetailSortMenuRequest?>(null) }
    var lyricsShareRequest by remember { mutableStateOf<LyricsShareRequest?>(null) }
    var pendingBackupImport by remember { mutableStateOf<Pair<String, MusicaBackupV2>?>(null) }

    val btPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        audioOutputRefreshKey++
    }

    val thisPhoneLabel = stringResource(R.string.player_this_phone)
    val audioOutputSnapshot = rememberAudioOutputSnapshot(
        preferredDeviceId = playerState.preferredAudioDeviceId,
        phoneLabel = thisPhoneLabel,
        refreshKey = audioOutputRefreshKey,
    )

    val homeListState = rememberLazyListState()
    val exploreListState = rememberLazyListState()
    val mixesListState = rememberLazyListState()
    val libraryListState = rememberLazyListState()
    val searchListState = rememberLazyListState()

    val navigator = vm.navigator
    val hazeState = remember { HazeState() }
    val playerHazeState = remember { HazeState() }

    // Lazy-load secondary tabs only when visited to keep cold start fast and light
    LaunchedEffect(selectedTab) {
        when (selectedTab) {
            1 -> vm.ensureExploreLoaded()
            2 -> vm.ensureMixesLoaded()
            3 -> vm.ensureRemoteLibraryLoaded()
        }
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        vm.viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val json = vm.exportFullBackupJson()
                    val out = appContext.contentResolver.openOutputStream(uri, "wt")
                        ?: return@runCatching false
                    out.use { stream ->
                        stream.write(json.toByteArray(Charsets.UTF_8))
                        stream.flush()
                    }
                    true
                }.getOrDefault(false)
            }
            val msgRes = if (ok) R.string.settings_backup_saved else R.string.settings_backup_failed
            showSnackbar(appContext.getString(msgRes), null, null)
        }
    }

    val executeBackupImport: (String, BackupImportMode) -> Unit = remember(vm, appContext, onApplyLanguage, showSnackbar) {
        { rawText, mode ->
            vm.viewModelScope.launch {
                val result = withContext(Dispatchers.IO) {
                    vm.importBackupJson(rawText, mode)
                }
                when (result) {
                    is BackupImportResult.Success -> {
                        onApplyLanguage(result.restoredLanguage)
                        val msg = if (result.schemaVersion >= 2) {
                            appContext.getString(
                                R.string.backup_import_success_detail,
                                result.songsImported,
                                result.playlistsImported,
                                result.historyImported,
                            )
                        } else {
                            appContext.getString(R.string.settings_backup_restored)
                        }
                        showSnackbar(msg, null, null)
                    }
                    is BackupImportResult.Failure -> {
                        val msg = when (result.kind) {
                            BackupImportErrorKind.UNSUPPORTED_VERSION -> appContext.getString(
                                R.string.backup_import_unsupported_version,
                                result.foundVersion ?: 0,
                                result.maxSupportedVersion,
                            )
                            else -> appContext.getString(R.string.backup_import_failed_detail, result.detail)
                        }
                        showSnackbar(msg, null, null)
                    }
                }
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        vm.viewModelScope.launch {
            val readAndParsed = withContext(Dispatchers.IO) {
                runCatching {
                    val text = appContext.contentResolver.openInputStream(uri)
                        ?.bufferedReader()
                        ?.use { it.readText() }
                        ?: throw IllegalStateException("Could not read selected file")
                    text to FullBackupSerializer.parse(text)
                }
            }
            readAndParsed.onSuccess { (rawText, parsed) ->
                when (parsed) {
                    is ParsedBackup.FullV2 -> pendingBackupImport = rawText to parsed.data
                    is ParsedBackup.SettingsOnlyV1 -> executeBackupImport(rawText, BackupImportMode.MERGE)
                }
            }.onFailure { err ->
                val msg = when (err) {
                    is UnsupportedBackupVersionException -> appContext.getString(
                        R.string.backup_import_unsupported_version,
                        err.foundVersion,
                        err.maxSupportedVersion,
                    )
                    else -> appContext.getString(
                        R.string.backup_import_failed_detail,
                        err.message ?: appContext.getString(R.string.settings_backup_failed),
                    )
                }
                showSnackbar(msg, null, null)
            }
        }
    }

    val onPlayNextWithToast = remember(vm, resources, showSnackbar) {
        { song: Song ->
            val hadQueue = vm.playerState.value.currentSong != null
            val insertedIdx = (vm.playerState.value.currentIndex + 1).coerceAtLeast(0)
            vm.container.playerController.playNext(song)
            showSnackbar(
                resources.getString(R.string.toast_added_play_next),
                if (hadQueue) resources.getString(R.string.action_undo) else null,
            ) {
                val curQueue = vm.playerState.value.queue
                val curIdx = vm.playerState.value.currentIndex
                val targetIdx = if (curQueue.getOrNull(insertedIdx)?.videoId == song.videoId) {
                    insertedIdx
                } else {
                    curQueue.indexOfFirst { it.videoId == song.videoId }
                }
                if (targetIdx >= 0 && targetIdx != curIdx) {
                    vm.container.playerController.removeQueueItem(targetIdx)
                    showSnackbar(resources.getString(R.string.toast_queue_undone), null, null)
                }
            }
        }
    }
    val onAddToQueueWithToast = remember(vm, resources, showSnackbar) {
        { song: Song ->
            val hadQueue = vm.playerState.value.currentSong != null
            vm.container.playerController.addToQueue(song)
            showSnackbar(
                resources.getString(R.string.toast_added_queue),
                if (hadQueue) resources.getString(R.string.action_undo) else null,
            ) {
                val curQueue = vm.playerState.value.queue
                val curIdx = vm.playerState.value.currentIndex
                val targetIdx = curQueue.indexOfLast { it.videoId == song.videoId }
                if (targetIdx > curIdx && targetIdx >= 0) {
                    vm.container.playerController.removeQueueItem(targetIdx)
                    showSnackbar(resources.getString(R.string.toast_queue_undone), null, null)
                }
            }
        }
    }
    val onOpenSongMore = remember {
        { song: Song ->
            actionMenuFromPlayer = false
            actionMenuSong = song
        }
    }
    val onOpenPlayerSongMore = remember {
        { song: Song ->
            actionMenuFromPlayer = true
            actionMenuSong = song
        }
    }
    val onOpenBrowseMore: (ShelfItem) -> Unit = remember {
        { item: ShelfItem ->
            BrowseActionTarget.fromShelfItem(item)?.let { browseActionTarget = it }
        }
    }
    val onOpenTopPickMore: (TopPick) -> Unit = remember {
        { pick: TopPick ->
            when (pick.kind) {
                TopPickKind.LATEST_RELEASE -> pick.browseId?.takeIf { it.isNotBlank() }?.let { id ->
                    browseActionTarget = BrowseActionTarget(
                        browseId = id,
                        type = if (id.startsWith("VL")) BrowseType.PLAYLIST else BrowseType.ALBUM,
                        title = pick.title,
                        subtitle = pick.artistName ?: pick.subtitle.ifBlank { null },
                        thumbnailUrl = pick.images.firstOrNull(),
                        params = pick.fallbackParams,
                    )
                }
                TopPickKind.FEATURED_ARTIST,
                TopPickKind.ARTIST_AND_SIMILAR,
                -> pick.artistBrowseId?.takeIf { it.isNotBlank() }?.let { artistId ->
                    browseActionTarget = BrowseActionTarget(
                        browseId = artistId,
                        type = BrowseType.ARTIST,
                        title = pick.artistName ?: pick.title,
                        subtitle = pick.subtitle.ifBlank { null },
                        thumbnailUrl = pick.images.firstOrNull(),
                    )
                }
                else -> Unit
            }
        }
    }

    LaunchedEffect(playerState.errorMessage) {
        val msg = playerState.errorMessage
        if (!msg.isNullOrBlank()) {
            showSnackbar(msg, null, null)
            vm.container.playerController.clearError()
        }
    }

    val visibleRoute = navigator.visibleRoute(detailStack.size)
    val topDetail = if (visibleRoute == null) detailStack.lastOrNull() else null
    val hasActiveOverlay = visibleRoute != null || topDetail != null

    val showingDarkSurface = (!settings.onboardingCompleted && !onboardingLoginOpen) ||
        (settings.onboardingCompleted && (
            (nowPlayingExpanded && playerState.currentSong != null) ||
                visibleRoute == AppRoute.Replay
            ))
    DarkStatusBarEffect(enabled = showingDarkSurface)

    // First-launch Onboarding flow
    if (!settings.onboardingCompleted) {
        CompositionLocalProvider(
            LocalLiquidGlassEnabled provides settings.frostedGlassEnabled,
            LocalReduceAnimation provides effectiveReduceAnimation,
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                OnboardingScreen(
                    reduceAnimation = effectiveReduceAnimation,
                    isSignedIn = authSession?.isSignedIn == true,
                    backEnabled = !onboardingLoginOpen,
                    onSignInWithGoogle = {
                        if (!onboardingCompleting) onboardingLoginOpen = true
                    },
                    onContinueGuest = {
                        if (!onboardingCompleting) {
                            onboardingCompleting = true
                            vm.completeOnboarding()
                        }
                    },
                )
                if (onboardingLoginOpen) {
                    BackHandler {
                        onboardingLoginOpen = false
                    }
                    YtMusicLoginWebView(
                        onCookieCaptured = { cookie ->
                            onboardingCompleting = true
                            onboardingLoginOpen = false
                            vm.onGoogleCookieCaptured(cookie)
                        },
                        onDismiss = { onboardingLoginOpen = false },
                    )
                }
            }
        }
        return
    }

    LaunchedEffect(visibleRoute) {
        if (visibleRoute == AppRoute.Settings) {
            vm.refreshAudioCacheSize()
        }
    }

    BackHandler(enabled = nowPlayingExpanded || hasActiveOverlay || selectedTab != 0) {
        when {
            nowPlayingExpanded -> nowPlayingExpanded = false
            navigator.pop() -> Unit
            selectedTab != 0 -> selectedTab = 0
        }
    }

    val hasModalOverlay = actionMenuSong != null ||
        browseActionTarget != null ||
        playlistPickerSong != null ||
        showSpeedSheet ||
        showSleepSheet ||
        showStatsDialog ||
        showLyricsOffsetSheet ||
        showLyricsProviderSheet ||
        showAudioOutputSheet ||
        settingsModal != null ||
        showCreatePlaylistDialog ||
        showClearHistoryConfirm ||
        detailSortMenu != null ||
        lyricsShareRequest != null ||
        pendingBackupImport != null ||
        (showUpdateDialog && availableUpdate != null)

    val hasMiniPlayer = playerState.currentSong != null
    val nowPlayingOpen = nowPlayingExpanded && playerState.currentSong != null
    val hideBehindOverlay = if (nowPlayingOpen || hasModalOverlay) {
        Modifier.clearAndSetSemantics { hideFromAccessibility() }
    } else {
        Modifier
    }
    val hideBehindModal = if (hasModalOverlay) {
        Modifier.clearAndSetSemantics { hideFromAccessibility() }
    } else {
        Modifier
    }
    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val activeVideoId = playerState.currentSong?.videoId

    val tabHomeLabel = stringResource(R.string.tab_home)
    val tabExploreLabel = stringResource(R.string.tab_explore)
    val tabMixesLabel = stringResource(R.string.tab_mixes)
    val tabLibraryLabel = stringResource(R.string.tab_library)
    val tabSearchLabel = stringResource(R.string.tab_search)
    val tabs = remember(tabHomeLabel, tabExploreLabel, tabMixesLabel, tabLibraryLabel, tabSearchLabel) {
        listOf(
            NavTabItem(tabHomeLabel, Icons.Rounded.Home),
            NavTabItem(tabExploreLabel, Icons.Rounded.GridView),
            NavTabItem(tabMixesLabel, Icons.Rounded.Sensors),
            NavTabItem(tabLibraryLabel, Icons.Rounded.LibraryMusic),
            NavTabItem(tabSearchLabel, Icons.Rounded.Search),
        )
    }

    val appHazeSourceActive = settings.frostedGlassEnabled &&
        visibleRoute != AppRoute.YtLogin &&
        !(nowPlayingExpanded && playerState.currentSong != null)

    CompositionLocalProvider(
        LocalLiquidGlassEnabled provides settings.frostedGlassEnabled,
        LocalReduceAnimation provides effectiveReduceAnimation,
    ) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val isWideWindow = maxWidth >= 600.dp && maxHeight >= 480.dp
        val showWideRail = isWideWindow && visibleRoute != AppRoute.YtLogin
        val chromeBottomPadding = navInset.coerceAtLeast(15.dp) + when {
            showWideRail && hasMiniPlayer -> 78.dp
            showWideRail -> 16.dp
            hasMiniPlayer -> 138.dp
            else -> 80.dp
        }
        val bottomGlassActive = settings.frostedGlassEnabled && !nowPlayingExpanded && !hasModalOverlay
        val darkBottomChrome = visibleRoute == AppRoute.Replay
        val onSelectNavTab: (Int) -> Unit = { idx ->
            navigator.clear()
            selectedTab = idx
        }
        val onActiveNavTabTap: (Int) -> Unit = { idx ->
            if (hasActiveOverlay) {
                navigator.clear()
            } else {
                scope.launch {
                    when (idx) {
                        0 -> homeListState.animateScrollToItem(0)
                        1 -> exploreListState.animateScrollToItem(0)
                        2 -> mixesListState.animateScrollToItem(0)
                        3 -> libraryListState.animateScrollToItem(0)
                        else -> searchListState.animateScrollToItem(0)
                    }
                }
            }
        }

        // Adaptive Liquid Glass Navigation: real Row with FloatingGlassNavRail on wide screens
        // (>= 600dp wide & >= 480dp tall) so cutouts and rail width never overlap content or MiniPlayer.
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    if (showWideRail && darkBottomChrome) Color.Black else MaterialTheme.colorScheme.background,
                ),
        ) {
            if (showWideRail) {
                FloatingGlassNavRail(
                    tabs = tabs,
                    selectedIndex = selectedTab,
                    hazeState = hazeState,
                    frostedGlassEnabled = bottomGlassActive,
                    onDarkBackdrop = darkBottomChrome,
                    onSelectTab = onSelectNavTab,
                    onActiveTabTap = onActiveNavTabTap,
                    modifier = hideBehindOverlay,
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(hideBehindOverlay)
                        .then(if (appHazeSourceActive) Modifier.hazeSource(state = hazeState) else Modifier),
                ) {
            when {
                visibleRoute == AppRoute.YtLogin -> YtMusicLoginWebView(
                    onCookieCaptured = { cookie ->
                        vm.onGoogleCookieCaptured(cookie)
                        navigator.pop()
                    },
                    onDismiss = { navigator.pop() },
                )

                visibleRoute == AppRoute.Settings -> SettingsOverlayHost(
                    vm = vm,
                    settings = settings,
                    authSession = authSession,
                    hazeState = hazeState,
                    bottomPadding = chromeBottomPadding,
                    onBack = { navigator.pop() },
                    onSignIn = { navigator.push(AppRoute.YtLogin) },
                    onOpenEqualizer = { navigator.push(AppRoute.Equalizer) },
                    onOpenDownloads = { navigator.push(AppRoute.Downloads) },
                    onExportBackup = { exportBackupLauncher.launch("musica-backup.json") },
                    onImportBackup = {
                        importBackupLauncher.launch(
                            arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"),
                        )
                    },
                    onApplyLanguage = onApplyLanguage,
                    onOpenModal = { settingsModal = it },
                    onShowSnackbar = showSnackbar,
                )

                visibleRoute == AppRoute.Equalizer -> EqualizerScreen(
                    settings = settings,
                    hazeState = hazeState,
                    frostedGlassEnabled = settings.frostedGlassEnabled,
                    bottomPadding = chromeBottomPadding,
                    onBack = { navigator.pop() },
                    onSetEnabled = vm::setEqualizerEnabled,
                    onSetMode = vm::setEqualizerMode,
                    onSetTone = vm::setEqualizerTone,
                    onSetFocused = vm::setEqualizerFocused,
                    onSetBands = vm::setEqualizerBands,
                    onResetFlat = { vm.setEqualizerPreset(com.music.musica.playback.EqualizerPreset.FLAT) },
                    onSetBalance = vm::setEqualizerBalance,
                    onOpenPresets = { navigator.push(AppRoute.EqualizerPresets) },
                    onOpenSystemEqualizer = { onOpenEqualizer(playerState.audioSessionId) },
                )

                visibleRoute == AppRoute.EqualizerPresets -> EqualizerPresetScreen(
                    selectedPreset = settings.equalizerPreset,
                    hazeState = hazeState,
                    frostedGlassEnabled = settings.frostedGlassEnabled,
                    bottomPadding = chromeBottomPadding,
                    onBack = { navigator.pop() },
                    onSelectPreset = { preset ->
                        vm.setEqualizerPreset(preset)
                        navigator.pop()
                    },
                )

                visibleRoute == AppRoute.History -> HistoryOverlayHost(
                    vm = vm,
                    activeVideoId = activeVideoId,
                    isPlaying = playerState.isPlaying,
                    downloadedIds = downloadedIds,
                    hazeState = hazeState,
                    frostedGlassEnabled = settings.frostedGlassEnabled,
                    bottomPadding = chromeBottomPadding,
                    onBack = { navigator.pop() },
                    onSongMore = onOpenSongMore,
                    onRequestClearConfirm = { showClearHistoryConfirm = true },
                )

                visibleRoute == AppRoute.Replay -> ReplayOverlayHost(
                    vm = vm,
                    hazeState = hazeState,
                    frostedGlassEnabled = settings.frostedGlassEnabled,
                    reduceAnimation = effectiveReduceAnimation,
                    bottomPadding = chromeBottomPadding,
                    onBack = { navigator.pop() },
                )

                visibleRoute == AppRoute.Downloads -> DownloadsOverlayHost(
                    vm = vm,
                    settings = settings,
                    hazeState = hazeState,
                    frostedGlassEnabled = settings.frostedGlassEnabled,
                    bottomPadding = chromeBottomPadding,
                    onBack = { navigator.pop() },
                )

                topDetail != null -> {
                    val detailLoadingMore by vm.detailLoadingMore.collectAsStateWithLifecycle()
                    DetailScreen(
                        state = topDetail.state,
                        activeVideoId = activeVideoId,
                        isPlaying = playerState.isPlaying,
                        downloadedIds = downloadedIds,
                        subscribedArtistIds = subscribedArtistIds,
                        savedCollectionIds = savedCollectionIds,
                        isLoadingMore = detailLoadingMore,
                        hazeState = hazeState,
                        frostedGlassEnabled = settings.frostedGlassEnabled,
                        fullBleedCoverArt = settings.fullBleedCoverArt,
                        reduceAnimation = effectiveReduceAnimation,
                        bottomPadding = chromeBottomPadding,
                        onBack = { navigator.pop() },
                        onRetry = vm::retryTopDetail,
                        onLoadMoreTracks = vm::loadMoreDetail,
                        onPlayTracks = { tracks, idx, shuffled ->
                            val page = (topDetail.state as? UiState.Success)?.data
                            vm.playTracks(
                                tracks = tracks,
                                startIndex = idx,
                                shuffled = shuffled,
                                sourceLabel = page?.title,
                                sourceBrowseId = page?.browseId,
                            )
                        },
                        onDownloadAll = { songs, collectionId, collectionTitle ->
                            requestNotificationsOnce()
                            vm.downloadAll(songs, collectionId, collectionTitle)
                            showSnackbar(resources.getString(R.string.toast_download_started), null, null)
                        },
                        onToggleSubscribeArtist = { artistId, name, thumb ->
                            val wasSub = artistId in subscribedArtistIds
                            vm.toggleArtistSubscribed(artistId, name, thumb)
                            val msg = if (wasSub) R.string.toast_unsubscribed else R.string.toast_subscribed
                            showSnackbar(resources.getString(msg), null, null)
                        },
                        onToggleSaveCollection = { id, type, title, subtitle, thumb ->
                            val wasSaved = id in savedCollectionIds
                            vm.toggleSaveCollection(id, type, title, subtitle, thumb)
                            val msg = if (wasSaved) R.string.toast_removed_library else R.string.toast_saved_library
                            showSnackbar(resources.getString(msg), null, null)
                        },
                        onOpenArtist = { artistId -> vm.openDetail(artistId) },
                        onOpenSeeAll = { browseId, params -> vm.openDetail(browseId, params) },
                        onItemClick = { item -> vm.handleShelfItemClick(item) },
                        onBrowseLongClick = onOpenBrowseMore,
                        onSongMore = onOpenSongMore,
                        onPlayNext = onPlayNextWithToast,
                        onAddToQueue = onAddToQueueWithToast,
                        onRequestOpenSortMenu = { current, onSelect ->
                            detailSortMenu = DetailSortMenuRequest(current, onSelect)
                        },
                    )
                }

                else -> when (selectedTab) {
                    0 -> HomeTabHost(
                        vm = vm,
                        authSession = authSession,
                        activeVideoId = activeVideoId,
                        isPlaying = playerState.isPlaying,
                        downloadedIds = downloadedIds,
                        hazeState = hazeState,
                        settings = settings,
                        effectiveReduceAnimation = effectiveReduceAnimation,
                        artworkMotionEnabled = appForeground && !nowPlayingExpanded && !hasActiveOverlay && !effectiveReduceAnimation,
                        bottomPadding = chromeBottomPadding,
                        listState = homeListState,
                        onTopPickLongClick = onOpenTopPickMore,
                        onBrowseLongClick = onOpenBrowseMore,
                        onSongMore = onOpenSongMore,
                        onPlayNext = onPlayNextWithToast,
                        onAddToQueue = onAddToQueueWithToast,
                        onOpenHistory = { navigator.push(AppRoute.History) },
                        onOpenDownloads = { navigator.push(AppRoute.Downloads) },
                        onOpenSettings = { navigator.push(AppRoute.Settings) },
                        onOpenLogin = { navigator.push(AppRoute.YtLogin) },
                        onShowSnackbar = showSnackbar,
                    )

                    1 -> ExploreTabHost(
                        vm = vm,
                        hazeState = hazeState,
                        settings = settings,
                        effectiveReduceAnimation = effectiveReduceAnimation,
                        bottomPadding = chromeBottomPadding,
                        listState = exploreListState,
                    )

                    2 -> MixesTabHost(
                        vm = vm,
                        isSignedIn = authSession?.isSignedIn == true,
                        activeVideoId = activeVideoId,
                        isPlaying = playerState.isPlaying,
                        downloadedIds = downloadedIds,
                        hazeState = hazeState,
                        settings = settings,
                        effectiveReduceAnimation = effectiveReduceAnimation,
                        bottomPadding = chromeBottomPadding,
                        listState = mixesListState,
                        onBrowseLongClick = onOpenBrowseMore,
                        onSongMore = onOpenSongMore,
                        onPlayNext = onPlayNextWithToast,
                        onAddToQueue = onAddToQueueWithToast,
                        onSignIn = { navigator.push(AppRoute.YtLogin) },
                    )

                    3 -> LibraryTabHost(
                        vm = vm,
                        isSignedIn = authSession?.isSignedIn == true,
                        listenerName = authSession?.profile?.name,
                        activeVideoId = activeVideoId,
                        isPlaying = playerState.isPlaying,
                        downloadedIds = downloadedIds,
                        hazeState = hazeState,
                        settings = settings,
                        effectiveReduceAnimation = effectiveReduceAnimation,
                        bottomPadding = chromeBottomPadding,
                        listState = libraryListState,
                        onOpenReplay = { section ->
                            vm.prepareReplayLaunch(section)
                            navigator.push(AppRoute.Replay)
                        },
                        onOpenDownloads = { navigator.push(AppRoute.Downloads) },
                        onOpenHistory = { navigator.push(AppRoute.History) },
                        onOpenLogin = { navigator.push(AppRoute.YtLogin) },
                        onRequestCreatePlaylist = { showCreatePlaylistDialog = true },
                        onBrowseLongClick = onOpenBrowseMore,
                        onPlaylistLongClick = { pl ->
                            browseActionTarget = BrowseActionTarget.fromUserPlaylist(pl)
                        },
                        onSongMore = onOpenSongMore,
                        onPlayNext = onPlayNextWithToast,
                        onAddToQueue = onAddToQueueWithToast,
                    )

                    else -> SearchTabHost(
                        vm = vm,
                        activeVideoId = activeVideoId,
                        isPlaying = playerState.isPlaying,
                        downloadedIds = downloadedIds,
                        hazeState = hazeState,
                        settings = settings,
                        effectiveReduceAnimation = effectiveReduceAnimation,
                        bottomPadding = chromeBottomPadding,
                        listState = searchListState,
                        onPlayBrowse = { item ->
                            val target = BrowseActionTarget.fromShelfItem(item) ?: return@SearchTabHost
                            vm.playBrowseTarget(target, shuffled = false) { ok ->
                                if (!ok) {
                                    showSnackbar(resources.getString(R.string.toast_no_tracks_found), null, null)
                                }
                            }
                        },
                        onBrowseLongClick = onOpenBrowseMore,
                        onSongMore = onOpenSongMore,
                        onPlayNext = onPlayNextWithToast,
                        onAddToQueue = onAddToQueueWithToast,
                    )
                }
            }
                }

                if (visibleRoute != AppRoute.YtLogin) {
                    if (showWideRail) {
                        if (hasMiniPlayer) {
                            BottomFadeScrim(
                                hasMiniPlayer = false,
                                scrimColor = if (darkBottomChrome) Color.Black else MaterialTheme.colorScheme.background,
                                modifier = Modifier.align(Alignment.BottomCenter).then(hideBehindOverlay),
                            )
                            FloatingBarsTapGuard(
                                height = 76.dp,
                                modifier = Modifier.align(Alignment.BottomCenter).then(hideBehindOverlay),
                            )
                            MiniPlayer(
                                playerState = playerState,
                                hazeState = hazeState,
                                frostedGlassEnabled = bottomGlassActive,
                                onDarkBackdrop = darkBottomChrome,
                                onExpand = { nowPlayingExpanded = true },
                                onTogglePlayPause = { vm.container.playerController.togglePlayPause() },
                                onSkipNext = { vm.container.playerController.skipNext() },
                                onSkipPrevious = { vm.container.playerController.skipPrevious() },
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = navInset.coerceAtLeast(15.dp) + 6.dp)
                                    .then(hideBehindOverlay),
                            )
                        }
                    } else {
                        BottomFadeScrim(
                            hasMiniPlayer = hasMiniPlayer,
                            scrimColor = if (darkBottomChrome) Color.Black else MaterialTheme.colorScheme.background,
                            modifier = Modifier.align(Alignment.BottomCenter).then(hideBehindOverlay),
                        )
                        FloatingBarsTapGuard(
                            height = if (hasMiniPlayer) 132.dp else 76.dp,
                            modifier = Modifier.align(Alignment.BottomCenter).then(hideBehindOverlay),
                        )
                        Column(
                            modifier = Modifier.align(Alignment.BottomCenter).then(hideBehindOverlay),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (hasMiniPlayer) {
                                MiniPlayer(
                                    playerState = playerState,
                                    hazeState = hazeState,
                                    frostedGlassEnabled = bottomGlassActive,
                                    onDarkBackdrop = darkBottomChrome,
                                    onExpand = { nowPlayingExpanded = true },
                                    onTogglePlayPause = { vm.container.playerController.togglePlayPause() },
                                    onSkipNext = { vm.container.playerController.skipNext() },
                                    onSkipPrevious = { vm.container.playerController.skipPrevious() },
                                )
                                Spacer(Modifier.height(10.dp))
                            }
                            FloatingGlassNavBar(
                                tabs = tabs,
                                selectedIndex = selectedTab,
                                hazeState = hazeState,
                                frostedGlassEnabled = bottomGlassActive,
                                onDarkBackdrop = darkBottomChrome,
                                onSelectTab = onSelectNavTab,
                                onActiveTabTap = onActiveNavTabTap,
                            )
                        }
                    }
                }
            }
        }

        val activeOverlayHazeState = if (nowPlayingExpanded && playerState.currentSong != null) {
            playerHazeState
        } else {
            hazeState
        }

        // Full-Screen Expandable NowPlaying Sheet (only collects 250ms progress while visible;
        // pure vertical slide avoids full-screen alpha saveLayer stalls over Haze)
        AnimatedVisibility(
            visible = nowPlayingExpanded && playerState.currentSong != null,
            enter = if (effectiveReduceAnimation) EnterTransition.None else slideInVertically(initialOffsetY = { it }),
            exit = if (effectiveReduceAnimation) ExitTransition.None else slideOutVertically(targetOffsetY = { it }),
            modifier = hideBehindModal,
        ) {
            NowPlayingOverlayHost(
                vm = vm,
                playerState = playerState,
                likedIds = likedIds,
                settings = settings,
                effectiveReduceAnimation = effectiveReduceAnimation,
                audioOutputSnapshot = audioOutputSnapshot,
                playerHazeState = if (
                    settings.frostedGlassEnabled &&
                    (hasModalOverlay || snackbarHostState.currentSnackbarData != null)
                ) {
                    playerHazeState
                } else {
                    null
                },
                onDismiss = { nowPlayingExpanded = false },
                onOpenMoreActions = onOpenPlayerSongMore,
                onOpenLyricsProviders = { showLyricsProviderSheet = true },
                onOpenLyricsOffset = { showLyricsOffsetSheet = true },
                onOpenLyricsShare = { song, lines, bmp ->
                    lyricsShareRequest = LyricsShareRequest(song, lines, bmp)
                },
                onOpenAudioOutput = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        AudioOutputRouter.needsBluetoothConnectPermission(context) &&
                        !btPermissionRequestedOnce
                    ) {
                        btPermissionRequestedOnce = true
                        btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    }
                    showAudioOutputSheet = true
                },
            )
        }

        // ---- In-Hierarchy Liquid Glass Modal Sheets & Dialogs ----
        // Rendered inside the root Box so live Haze refracts the page or NowPlaying album art behind them.

        actionMenuSong?.let { song ->
            val lyricsStateForBadge by vm.lyricsState.collectAsStateWithLifecycle()
            val lyricsOffsetMs = (lyricsStateForBadge as? UiState.Success)?.data?.offsetMs ?: 0L
            val sleepBadge = when {
                playerState.sleepAfterTrack -> stringResource(R.string.player_sleep_end_of_track_short)
                (playerState.sleepTimerRemainingMs ?: 0L) > 0L -> formatDuration(playerState.sleepTimerRemainingMs ?: 0L)
                else -> null
            }
            val speedBadge = if (abs(playerState.playbackSpeed - 1.0f) > 0.01f) {
                "${"%.2f".format(playerState.playbackSpeed).trimEnd('0').trimEnd('.', ',')}×"
            } else null
            val offsetBadge = if (lyricsOffsetMs != 0L) {
                val sign = if (lyricsOffsetMs > 0L) "+" else ""
                "$sign${"%.1f".format(lyricsOffsetMs / 1000f)}s"
            } else null

            SongActionsSheet(
                song = song,
                isLiked = song.videoId in likedIds,
                isDisliked = song.videoId in dislikedIds,
                isDownloaded = song.videoId in downloadedIds,
                hazeState = activeOverlayHazeState,
                isNowPlayingContext = actionMenuFromPlayer,
                sleepTimerBadge = sleepBadge,
                playbackSpeedBadge = speedBadge,
                lyricsOffsetBadge = offsetBadge,
                onDismiss = {
                    actionMenuSong = null
                    actionMenuFromPlayer = false
                },
                onPlayNext = { onPlayNextWithToast(song) },
                onAddToQueue = { onAddToQueueWithToast(song) },
                onStartRadio = {
                    vm.startRadio(song)
                    showSnackbar(resources.getString(R.string.toast_radio_started), null, null)
                },
                onToggleLike = { vm.toggleLike(song) },
                onToggleDislike = { vm.toggleDislike(song) },
                onAddToPlaylist = { playlistPickerSong = song },
                onToggleDownload = {
                    if (song.videoId !in downloadedIds) {
                        requestNotificationsOnce()
                    }
                    vm.toggleDownload(song)
                    if (song.videoId !in downloadedIds) {
                        showSnackbar(resources.getString(R.string.toast_download_started), null, null)
                    }
                },
                onGoToArtist = song.primaryArtistId?.let { artistId ->
                    {
                        nowPlayingExpanded = false
                        vm.openDetail(artistId)
                    }
                },
                onGoToAlbum = song.album?.browseId?.let { albumId ->
                    {
                        nowPlayingExpanded = false
                        vm.openDetail(albumId)
                    }
                },
                onShare = { onShareSong(song) },
                onShowStats = if (actionMenuFromPlayer || song.videoId == playerState.currentSong?.videoId) {
                    { showStatsDialog = true }
                } else null,
                onOpenSleepTimer = if (actionMenuFromPlayer) ({ showSleepSheet = true }) else null,
                onOpenPlaybackSpeed = if (actionMenuFromPlayer) ({ showSpeedSheet = true }) else null,
                onOpenEqualizer = if (actionMenuFromPlayer) {
                    {
                        nowPlayingExpanded = false
                        navigator.push(AppRoute.Equalizer)
                    }
                } else null,
                onOpenLyricsOffset = if (
                    actionMenuFromPlayer &&
                    (lyricsStateForBadge as? UiState.Success)?.data?.isSynced == true
                ) ({ showLyricsOffsetSheet = true }) else null,
            )
        }

        browseActionTarget?.let { target ->
            val isSavedOrSubscribed = when (target.type) {
                BrowseType.ARTIST -> target.browseId in subscribedArtistIds
                else -> target.browseId in savedCollectionIds
            }
            BrowseActionsSheet(
                target = target,
                isSavedOrSubscribed = isSavedOrSubscribed,
                hazeState = activeOverlayHazeState,
                onDismiss = { browseActionTarget = null },
                onPlay = {
                    vm.playBrowseTarget(target, shuffled = false) { ok ->
                        if (!ok) {
                            showSnackbar(resources.getString(R.string.toast_no_tracks_found), null, null)
                        }
                    }
                },
                onShuffle = {
                    vm.playBrowseTarget(target, shuffled = true) { ok ->
                        if (!ok) {
                            showSnackbar(resources.getString(R.string.toast_no_tracks_found), null, null)
                        }
                    }
                },
                onPlayNext = {
                    vm.queueBrowseTarget(target, playNext = true) { ok ->
                        val msg = if (ok) R.string.toast_added_play_next else R.string.toast_no_tracks_found
                        showSnackbar(resources.getString(msg), null, null)
                    }
                },
                onAddToQueue = {
                    vm.queueBrowseTarget(target, playNext = false) { ok ->
                        val msg = if (ok) R.string.toast_added_queue else R.string.toast_no_tracks_found
                        showSnackbar(resources.getString(msg), null, null)
                    }
                },
                onToggleSaveOrSubscribe = {
                    if (target.type == BrowseType.ARTIST) {
                        val wasSub = target.browseId in subscribedArtistIds
                        vm.toggleArtistSubscribed(target.browseId, target.title, target.thumbnailUrl)
                        val msg = if (wasSub) R.string.toast_unsubscribed else R.string.toast_subscribed
                        showSnackbar(resources.getString(msg), null, null)
                    } else {
                        val wasSaved = target.browseId in savedCollectionIds
                        vm.toggleSaveCollection(
                            target.browseId,
                            target.type,
                            target.title,
                            target.subtitle,
                            target.thumbnailUrl,
                        )
                        val msg = if (wasSaved) R.string.toast_removed_library else R.string.toast_saved_library
                        showSnackbar(resources.getString(msg), null, null)
                    }
                },
                onDownloadAll = if (target.type != BrowseType.ARTIST) {
                    {
                        requestNotificationsOnce()
                        vm.downloadBrowseTarget(target) { ok ->
                            val msg = if (ok) R.string.toast_download_started else R.string.toast_no_tracks_found
                            showSnackbar(resources.getString(msg), null, null)
                        }
                    }
                } else null,
                onShare = {
                    val shareUrl = when {
                        target.type == BrowseType.PLAYLIST ->
                            "https://music.youtube.com/playlist?list=${target.browseId.removePrefix("VL")}"
                        target.type == BrowseType.ARTIST ->
                            "https://music.youtube.com/channel/${target.browseId}"
                        else ->
                            "https://music.youtube.com/browse/${target.browseId}"
                    }
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, "${target.title}\n$shareUrl")
                    }
                    context.startActivity(Intent.createChooser(shareIntent, target.title))
                },
                onTogglePinPlaylist = target.userPlaylist?.let { pl ->
                    { vm.togglePlaylistPin(pl.playlistId) }
                },
                onRenamePlaylist = target.userPlaylist?.let { pl ->
                    { newName -> vm.renamePlaylist(pl.playlistId, newName) }
                },
                onDeletePlaylist = target.userPlaylist?.let { pl ->
                    {
                        vm.deletePlaylist(pl.playlistId) { snapshot ->
                            showSnackbar(
                                resources.getString(R.string.toast_playlist_deleted),
                                if (snapshot != null) resources.getString(R.string.action_undo) else null,
                            ) {
                                if (snapshot != null) {
                                    vm.restoreDeletedPlaylist(snapshot)
                                    showSnackbar(resources.getString(R.string.toast_playlist_restored), null, null)
                                }
                            }
                        }
                    }
                },
            )
        }

        playlistPickerSong?.let { song ->
            val localPlaylists by vm.localPlaylists.collectAsStateWithLifecycle()
            PlaylistPickerSheet(
                playlists = localPlaylists,
                hazeState = activeOverlayHazeState,
                onSelectPlaylist = { playlist ->
                    vm.addSongToPlaylist(playlist.playlistId, song)
                    showSnackbar(
                        resources.getString(R.string.toast_added_playlist, playlist.title),
                        null,
                        null,
                    )
                },
                onCreateAndAdd = { name ->
                    vm.createPlaylistAndAddSong(name, song)
                    showSnackbar(
                        resources.getString(R.string.toast_added_playlist, name),
                        null,
                        null,
                    )
                },
                onDismiss = { playlistPickerSong = null },
            )
        }

        if (showSpeedSheet) {
            PlaybackSpeedSheet(
                currentSpeed = playerState.playbackSpeed,
                hazeState = activeOverlayHazeState,
                onSpeedChange = vm::setPlaybackSpeed,
                onDismiss = { showSpeedSheet = false },
            )
        }

        if (showSleepSheet) {
            SleepTimerSheet(
                remainingMs = playerState.sleepTimerRemainingMs ?: 0L,
                stopAfterTrack = playerState.sleepAfterTrack,
                fadeOutEnabled = settings.sleepTimerFadeOut,
                hazeState = activeOverlayHazeState,
                onToggleFadeOut = vm::setSleepTimerFadeOut,
                onSelectMinutes = { vm.container.sleepTimerManager.startMinutes(it) },
                onStopAfterTrack = { vm.container.sleepTimerManager.setStopAfterCurrentTrack() },
                onCancelTimer = { vm.container.sleepTimerManager.cancel() },
                onDismiss = { showSleepSheet = false },
            )
        }

        if (showStatsDialog) {
            val progress by vm.playbackProgress.collectAsStateWithLifecycle()
            val liveStats = remember(playerState.nerdStats, progress.bufferedMs, progress.positionMs) {
                playerState.nerdStats.copy(
                    bufferedMs = (progress.bufferedMs - progress.positionMs).coerceAtLeast(0L),
                )
            }
            StatsForNerdsDialog(
                stats = liveStats,
                hazeState = activeOverlayHazeState,
                onDismiss = { showStatsDialog = false },
            )
        }

        if (showLyricsOffsetSheet) {
            val lyricsStateForOffset by vm.lyricsState.collectAsStateWithLifecycle()
            val currentOffset = (lyricsStateForOffset as? UiState.Success)?.data?.offsetMs ?: 0L
            LyricsOffsetSheet(
                currentOffsetMs = currentOffset,
                hazeState = activeOverlayHazeState,
                onCommitOffset = vm::updateLyricsOffset,
                onDismiss = { showLyricsOffsetSheet = false },
            )
        }

        if (showLyricsProviderSheet) {
            val lyricsStateForProvider by vm.lyricsState.collectAsStateWithLifecycle()
            val providerStatuses by vm.lyricsProviderStatuses.collectAsStateWithLifecycle()
            val currentSong = playerState.currentSong
            LyricsProviderSheet(
                currentSource = (lyricsStateForProvider as? UiState.Success)?.data?.source,
                providerOrder = settings.lyricsSourceOrder,
                providerStatuses = providerStatuses,
                hazeState = activeOverlayHazeState,
                onSelect = { src ->
                    if (currentSong != null) {
                        vm.selectOrFetchLyricsProvider(currentSong, src)
                        if (providerStatuses[src] == LyricsProviderStatus.FOUND) {
                            showLyricsProviderSheet = false
                        }
                    }
                },
                onDismiss = { showLyricsProviderSheet = false },
            )
        }

        if (showAudioOutputSheet) {
            AudioOutputSheet(
                devices = audioOutputSnapshot.devices,
                activeDeviceId = audioOutputSnapshot.activeDevice?.id,
                hasPreferredOverride = playerState.preferredAudioDeviceId != null,
                needsBluetoothPermission = AudioOutputRouter.needsBluetoothConnectPermission(context),
                hazeState = activeOverlayHazeState,
                onSelectDevice = vm::setPreferredAudioDevice,
                onRequestBluetoothPermission = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val activity = context as? Activity
                        val permanentlyDenied = btPermissionRequestedOnce &&
                            activity != null &&
                            !ActivityCompat.shouldShowRequestPermissionRationale(
                                activity,
                                Manifest.permission.BLUETOOTH_CONNECT,
                            )
                        if (permanentlyDenied) {
                            val settingsIntent = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            runCatching { context.startActivity(settingsIntent) }
                        } else {
                            btPermissionRequestedOnce = true
                            btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                        }
                    }
                },
                onDismiss = { showAudioOutputSheet = false },
            )
        }

        lyricsShareRequest?.let { req ->
            LyricsShareSheet(
                song = req.song,
                pickedLines = req.pickedLines,
                backdropBitmap = req.backdropBitmap,
                showLogo = settings.showLyricsCardLogo,
                hazeState = activeOverlayHazeState,
                onToggleShowLogo = vm::setShowLyricsCardLogo,
                onDismiss = { lyricsShareRequest = null },
            )
        }

        settingsModal?.let { modal ->
            SettingsModalOverlay(
                request = modal,
                settings = settings,
                hazeState = activeOverlayHazeState,
                onSignOut = vm::signOut,
                onSetWifiQuality = vm::setWifiQuality,
                onSetCellularQuality = vm::setCellularQuality,
                onSetTranslationLanguage = vm::setTranslationLanguage,
                onDismiss = { settingsModal = null },
            )
        }

        if (showCreatePlaylistDialog) {
            CreatePlaylistDialog(
                hazeState = activeOverlayHazeState,
                onCreate = { name ->
                    showCreatePlaylistDialog = false
                    vm.createPlaylist(name)
                },
                onDismiss = { showCreatePlaylistDialog = false },
            )
        }

        if (showClearHistoryConfirm) {
            LiquidGlassDialog(
                hazeState = activeOverlayHazeState,
                onDismiss = { showClearHistoryConfirm = false },
                title = stringResource(R.string.history_title),
                actions = {
                    GlassDialogButton(
                        text = stringResource(R.string.action_cancel),
                        onClick = { showClearHistoryConfirm = false },
                    )
                    GlassDialogButton(
                        text = stringResource(R.string.action_clear),
                        destructive = true,
                        onClick = {
                            showClearHistoryConfirm = false
                            vm.clearHistory()
                        },
                    )
                },
            ) {
                Text(
                    text = stringResource(R.string.history_clear_confirm),
                    style = MaterialTheme.typography.bodyMedium,
                    color = glassContentColor().copy(alpha = 0.80f),
                )
            }
        }

        pendingBackupImport?.let { (rawText, preview) ->
            LiquidGlassDialog(
                hazeState = activeOverlayHazeState,
                onDismiss = { pendingBackupImport = null },
                title = stringResource(R.string.backup_import_dialog_title),
                actions = {
                    GlassDialogButton(
                        text = stringResource(R.string.action_cancel),
                        onClick = { pendingBackupImport = null },
                    )
                    GlassDialogButton(
                        text = stringResource(R.string.backup_import_mode_replace),
                        destructive = true,
                        onClick = {
                            pendingBackupImport = null
                            executeBackupImport(rawText, BackupImportMode.REPLACE)
                        },
                    )
                    GlassDialogButton(
                        text = stringResource(R.string.backup_import_mode_merge),
                        primary = true,
                        onClick = {
                            pendingBackupImport = null
                            executeBackupImport(rawText, BackupImportMode.MERGE)
                        },
                    )
                },
            ) {
                Text(
                    text = stringResource(
                        R.string.backup_import_dialog_summary,
                        preview.schemaVersion,
                        preview.songs.size,
                        preview.playlists.size,
                        preview.playHistory.size,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = glassContentColor().copy(alpha = 0.86f),
                )
            }
        }

        if (showUpdateDialog && availableUpdate != null) {
            val info = availableUpdate!!
            UpdateAvailableDialog(
                info = info,
                downloadState = updateDownloadState,
                hazeState = activeOverlayHazeState,
                onDismiss = vm::dismissUpdateDialog,
                onDownload = vm::downloadAvailableUpdate,
                onCancelDownload = vm::cancelUpdateDownload,
                onInstall = {
                    vm.installDownloadedUpdate(
                        onPermissionNeeded = {
                            showSnackbar(resources.getString(R.string.update_permission_needed), null, null)
                        },
                        onFailed = {
                            showSnackbar(resources.getString(R.string.update_install_failed), null, null)
                        },
                    )
                },
                onOpenReleasePage = {
                    vm.dismissUpdateDialog()
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, info.releaseUrl.toUri())
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
            )
        }

        detailSortMenu?.let { menu ->
            LiquidGlassPopoverMenu(
                hazeState = activeOverlayHazeState,
                onDismiss = { detailSortMenu = null },
            ) {
                LiquidGlassMenuRow(
                    label = stringResource(R.string.detail_sort_default),
                    selected = menu.current == TrackSortOrder.DEFAULT,
                    onClick = {
                        menu.onSelect(TrackSortOrder.DEFAULT)
                        detailSortMenu = null
                    },
                )
                LiquidGlassMenuRow(
                    label = stringResource(R.string.detail_sort_title_asc),
                    selected = menu.current == TrackSortOrder.TITLE_ASC,
                    onClick = {
                        menu.onSelect(TrackSortOrder.TITLE_ASC)
                        detailSortMenu = null
                    },
                )
                LiquidGlassMenuRow(
                    label = stringResource(R.string.detail_sort_title_desc),
                    selected = menu.current == TrackSortOrder.TITLE_DESC,
                    onClick = {
                        menu.onSelect(TrackSortOrder.TITLE_DESC)
                        detailSortMenu = null
                    },
                )
            }
        }

        // Rendered last so transient undo/retry snackbars stay visible & tappable above any modal sheet/dialog
        LiquidGlassSnackbarHost(
            hostState = snackbarHostState,
            hazeState = activeOverlayHazeState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(
                    bottom = if (nowPlayingOpen || hasModalOverlay) navInset + 72.dp else chromeBottomPadding + 8.dp,
                ),
        )
    }
    }
}

// ---- Per-Screen Scoped State Collectors (isolates recomposition per screen) ----

@Composable
private fun HomeTabHost(
    vm: MainViewModel,
    authSession: GoogleSession?,
    activeVideoId: String?,
    isPlaying: Boolean,
    downloadedIds: Set<String>,
    hazeState: HazeState,
    settings: UserSettings,
    effectiveReduceAnimation: Boolean,
    artworkMotionEnabled: Boolean,
    bottomPadding: Dp,
    listState: LazyListState,
    onTopPickLongClick: (TopPick) -> Unit,
    onBrowseLongClick: (ShelfItem) -> Unit,
    onSongMore: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onAddToQueue: (Song) -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLogin: () -> Unit,
    onShowSnackbar: (String, String?, (() -> Unit)?) -> Unit,
) {
    val resources = LocalResources.current
    val homeState by vm.homeState.collectAsStateWithLifecycle()
    val homeRefreshing by vm.homeRefreshing.collectAsStateWithLifecycle()
    val topPicks by vm.topPicks.collectAsStateWithLifecycle()
    val topPicksLoading by vm.topPicksLoading.collectAsStateWithLifecycle()
    val activeTopPickLoadingKey by vm.activeTopPickLoadingKey.collectAsStateWithLifecycle()
    val recentlyPlayed by vm.recentlyPlayedSongs.collectAsStateWithLifecycle()
    val networkType by vm.networkType.collectAsStateWithLifecycle()
    val onHomeRefresh: () -> Unit = remember(vm, resources, onShowSnackbar) {
        {
            vm.loadHome(isRefresh = true) {
                onShowSnackbar(
                    resources.getString(R.string.home_refresh_failed),
                    resources.getString(R.string.action_retry),
                ) {
                    vm.loadHome(isRefresh = true)
                }
            }
        }
    }
    HomeScreen(
        state = homeState,
        topPicks = topPicks,
        topPicksLoading = topPicksLoading,
        activeTopPickLoadingKey = activeTopPickLoadingKey,
        hideTopPicks = settings.hideTopPicks,
        artworkMotionEnabled = artworkMotionEnabled,
        recentlyPlayed = recentlyPlayed,
        profile = authSession?.profile,
        isSignedIn = authSession?.isSignedIn == true,
        activeVideoId = activeVideoId,
        isPlaying = isPlaying,
        downloadedIds = downloadedIds,
        isRefreshing = homeRefreshing,
        hazeState = hazeState,
        frostedGlassEnabled = settings.frostedGlassEnabled,
        reduceAnimation = effectiveReduceAnimation,
        bottomPadding = bottomPadding,
        listState = listState,
        onRefresh = onHomeRefresh,
        onLoadMore = vm::loadMoreHome,
        onTopPickClick = { pick, captionTitle ->
            vm.openTopPick(pick, captionTitle) {
                onShowSnackbar(resources.getString(R.string.top_pick_load_failed), null, null)
            }
        },
        onTopPickLongClick = onTopPickLongClick,
        onItemClick = { vm.handleShelfItemClick(it) },
        onBrowseLongClick = onBrowseLongClick,
        onSongMore = onSongMore,
        onPlayNext = onPlayNext,
        onAddToQueue = onAddToQueue,
        onOpenHistory = onOpenHistory,
        onOpenDownloads = onOpenDownloads,
        onOpenSettings = onOpenSettings,
        onOpenLogin = onOpenLogin,
        hasUpdate = vm.availableUpdate.collectAsStateWithLifecycle().value != null,
        onOpenUpdate = vm::openUpdateDialog,
        signInBannerDismissed = settings.homeSignInBannerDismissed,
        onDismissSignInBanner = vm::dismissHomeSignInBanner,
        isOffline = networkType == NetworkType.OFFLINE,
    )
}

@Composable
private fun ExploreTabHost(
    vm: MainViewModel,
    hazeState: HazeState,
    settings: UserSettings,
    effectiveReduceAnimation: Boolean,
    bottomPadding: Dp,
    listState: LazyListState,
) {
    val exploreState by vm.exploreState.collectAsStateWithLifecycle()
    val exploreRefreshing by vm.exploreRefreshing.collectAsStateWithLifecycle()
    ExploreScreen(
        state = exploreState,
        isRefreshing = exploreRefreshing,
        hazeState = hazeState,
        frostedGlassEnabled = settings.frostedGlassEnabled,
        reduceAnimation = effectiveReduceAnimation,
        bottomPadding = bottomPadding,
        listState = listState,
        onRefresh = { vm.loadExplore(isRefresh = true) },
        onCategoryClick = { cat -> vm.openDetail(cat.browseId, cat.params) },
    )
}

@Composable
private fun MixesTabHost(
    vm: MainViewModel,
    isSignedIn: Boolean,
    activeVideoId: String?,
    isPlaying: Boolean,
    downloadedIds: Set<String>,
    hazeState: HazeState,
    settings: UserSettings,
    effectiveReduceAnimation: Boolean,
    bottomPadding: Dp,
    listState: LazyListState,
    onBrowseLongClick: (ShelfItem) -> Unit,
    onSongMore: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onAddToQueue: (Song) -> Unit,
    onSignIn: () -> Unit,
) {
    val mixesState by vm.mixesState.collectAsStateWithLifecycle()
    val mixesRefreshing by vm.mixesRefreshing.collectAsStateWithLifecycle()
    MixesScreen(
        state = mixesState,
        isSignedIn = isSignedIn,
        activeVideoId = activeVideoId,
        isPlaying = isPlaying,
        downloadedIds = downloadedIds,
        isRefreshing = mixesRefreshing,
        hazeState = hazeState,
        frostedGlassEnabled = settings.frostedGlassEnabled,
        reduceAnimation = effectiveReduceAnimation,
        bottomPadding = bottomPadding,
        listState = listState,
        onRefresh = { vm.loadMixes(isRefresh = true) },
        onItemClick = { vm.handleShelfItemClick(it) },
        onBrowseLongClick = onBrowseLongClick,
        onSongMore = onSongMore,
        onPlayNext = onPlayNext,
        onAddToQueue = onAddToQueue,
        onSignIn = onSignIn,
    )
}

@Composable
private fun LibraryTabHost(
    vm: MainViewModel,
    isSignedIn: Boolean,
    listenerName: String?,
    activeVideoId: String?,
    isPlaying: Boolean,
    downloadedIds: Set<String>,
    hazeState: HazeState,
    settings: UserSettings,
    effectiveReduceAnimation: Boolean,
    bottomPadding: Dp,
    listState: LazyListState,
    onOpenReplay: (com.music.musica.data.repository.ReplayPassSection) -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenLogin: () -> Unit,
    onRequestCreatePlaylist: () -> Unit,
    onBrowseLongClick: (ShelfItem) -> Unit,
    onPlaylistLongClick: (com.music.musica.core.model.UserPlaylist) -> Unit,
    onSongMore: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onAddToQueue: (Song) -> Unit,
) {
    val likedSongs by vm.likedSongs.collectAsStateWithLifecycle()
    val likedSongsLabel = stringResource(R.string.library_liked_songs)
    val localPlaylists by vm.localPlaylists.collectAsStateWithLifecycle()
    val savedCollections by vm.savedCollections.collectAsStateWithLifecycle()
    val subscribedArtists by vm.subscribedArtists.collectAsStateWithLifecycle()
    val remoteLibrary by vm.remoteLibrary.collectAsStateWithLifecycle()
    val replaySummary by vm.allTimeReplaySummary.collectAsStateWithLifecycle()
    val libraryRefreshing by vm.libraryRefreshing.collectAsStateWithLifecycle()
    val memberSinceMs = remember(replaySummary.firstPlayedAtMs, vm.appInstalledAtMs) {
        listOfNotNull(
            replaySummary.firstPlayedAtMs?.takeIf { it > 0L },
            vm.appInstalledAtMs.takeIf { it > 0L },
        ).minOrNull()
    }
    LibraryScreen(
        likedSongs = likedSongs,
        playlists = localPlaylists,
        savedCollections = savedCollections,
        subscribedArtists = subscribedArtists,
        remoteLibraryShelves = remoteLibrary,
        replaySummary = replaySummary,
        listenerName = listenerName,
        memberSinceMs = memberSinceMs,
        downloadedCount = downloadedIds.size,
        isSignedIn = isSignedIn,
        activeVideoId = activeVideoId,
        downloadedIds = downloadedIds,
        isRefreshing = libraryRefreshing,
        hazeState = hazeState,
        frostedGlassEnabled = settings.frostedGlassEnabled,
        reduceAnimation = effectiveReduceAnimation,
        bottomPadding = bottomPadding,
        listState = listState,
        onRefresh = vm::refreshLibrary,
        onPlayLiked = { idx ->
            vm.playTracks(likedSongs, idx, shuffled = false, sourceLabel = likedSongsLabel)
        },
        onOpenLikedSongs = { vm.openLikedSongs(likedSongsLabel) },
        onOpenPlaylist = vm::openLocalPlaylist,
        onRequestCreatePlaylist = onRequestCreatePlaylist,
        onPlaylistLongClick = onPlaylistLongClick,
        onOpenDownloads = onOpenDownloads,
        onOpenHistory = onOpenHistory,
        onOpenReplay = onOpenReplay,
        onOpenLogin = onOpenLogin,
        onItemClick = { vm.handleShelfItemClick(it) },
        onBrowseLongClick = onBrowseLongClick,
        onSongMore = onSongMore,
        onPlayNext = onPlayNext,
        onAddToQueue = onAddToQueue,
        isPlaying = isPlaying,
    )
}

@Composable
private fun SearchTabHost(
    vm: MainViewModel,
    activeVideoId: String?,
    isPlaying: Boolean,
    downloadedIds: Set<String>,
    hazeState: HazeState,
    settings: UserSettings,
    effectiveReduceAnimation: Boolean,
    bottomPadding: Dp,
    listState: LazyListState,
    onPlayBrowse: (ShelfItem) -> Unit,
    onBrowseLongClick: (ShelfItem) -> Unit,
    onSongMore: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onAddToQueue: (Song) -> Unit,
) {
    val searchQuery by vm.searchQuery.collectAsStateWithLifecycle()
    val searchFilter by vm.searchFilter.collectAsStateWithLifecycle()
    val searchSuggestions by vm.searchSuggestions.collectAsStateWithLifecycle()
    val searchTypeaheadItems by vm.searchTypeaheadItems.collectAsStateWithLifecycle()
    val recentSearches by vm.recentSearches.collectAsStateWithLifecycle()
    val searchResults by vm.searchResults.collectAsStateWithLifecycle()
    val searchHasMore by vm.searchHasMore.collectAsStateWithLifecycle()
    val searchLoadingMore by vm.searchLoadingMore.collectAsStateWithLifecycle()
    SearchScreen(
        query = searchQuery,
        filter = searchFilter,
        suggestions = searchSuggestions,
        typeaheadItems = searchTypeaheadItems,
        recentItems = recentSearches,
        results = searchResults,
        hasMore = searchHasMore,
        isLoadingMore = searchLoadingMore,
        activeVideoId = activeVideoId,
        isPlaying = isPlaying,
        downloadedIds = downloadedIds,
        hazeState = hazeState,
        frostedGlassEnabled = settings.frostedGlassEnabled,
        reduceAnimation = effectiveReduceAnimation,
        bottomPadding = bottomPadding,
        listState = listState,
        onQueryChange = vm::onSearchQueryChange,
        onSubmitQuery = { q -> vm.submitSearch(q) },
        onLoadMore = vm::loadMoreSearch,
        onFilterSelect = vm::selectSearchFilter,
        onClearRecent = vm::clearRecentSearches,
        onDeleteRecent = vm::deleteRecentSearch,
        onRecentClick = vm::handleRecentSearchClick,
        onItemClick = vm::handleSearchResultClick,
        onPlayBrowse = onPlayBrowse,
        onBrowseLongClick = onBrowseLongClick,
        onSongMore = onSongMore,
        onPlayNext = onPlayNext,
        onAddToQueue = onAddToQueue,
    )
}

@Composable
private fun SettingsOverlayHost(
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
    val availableUpdate by vm.availableUpdate.collectAsStateWithLifecycle()
    val checkingUpdate by vm.checkingUpdate.collectAsStateWithLifecycle()
    SettingsScreen(
        settings = settings,
        profile = authSession?.profile,
        isSignedIn = authSession?.isSignedIn == true,
        networkType = networkType,
        audioCacheBytes = audioCacheBytes,
        hazeState = hazeState,
        frostedGlassEnabled = settings.frostedGlassEnabled,
        bottomPadding = bottomPadding,
        onBack = onBack,
        onSignIn = onSignIn,
        onSignOut = vm::signOut,
        onSetSyncYtmHistory = vm::setSyncPlaybackHistoryToYtm,
        onSetCrossfade = vm::setCrossfadeSeconds,
        onSetSkipSilence = vm::setSkipSilence,
        onSetAutoplay = vm::setAutoplay,
        onOpenEqualizer = onOpenEqualizer,
        onSetWifiQuality = vm::setWifiQuality,
        onSetCellularQuality = vm::setCellularQuality,
        onSetDownloadQuality = vm::setDownloadQuality,
        onSetWifiOnlyDownloads = vm::setWifiOnlyDownloads,
        onSetTheme = vm::setThemeMode,
        onSetPlayerTheme = vm::setPlayerTheme,
        onSetFullBleedCover = vm::setFullBleedCoverArt,
        onSetShowVolumeSlider = vm::setShowVolumeSlider,
        onSetShowRemainingTime = vm::setShowRemainingTime,
        onSetFrostedGlass = vm::setFrostedGlass,
        onSetReduceAnimation = vm::setReduceAnimation,
        onSetHideTopPicks = vm::setHideTopPicks,
        onSetPreferWordLyrics = vm::setPreferWordLyrics,
        onSetBlurUnfocusedLyrics = vm::setBlurUnfocusedLyrics,
        onSetShowLyricsPreview = vm::setShowLyricsPreviewStrip,
        onSetTranslationLanguage = vm::setTranslationLanguage,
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
private fun HistoryOverlayHost(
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
        onPlaySong = { vm.container.playerController.playSong(it, sourceLabel = historyLabel) },
        onSongMore = onSongMore,
        onRequestClearConfirm = onRequestClearConfirm,
    )
}

@Composable
private fun ReplayOverlayHost(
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
            vm.playTracks(songs, idx, shuffled = false, sourceLabel = replayLabel)
        },
        onOpenArtist = { artistId -> vm.openDetail(artistId) },
        onOpenAlbum = { albumId -> vm.openDetail(albumId) },
    )
}

@Composable
private fun DownloadsOverlayHost(
    vm: MainViewModel,
    settings: UserSettings,
    hazeState: HazeState,
    frostedGlassEnabled: Boolean,
    bottomPadding: Dp,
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
            vm.playTracks(songs, idx, shuffled = false, sourceLabel = downloadsLabel)
        },
        onRetryDownload = vm::retryDownload,
        onCancelDownload = vm::cancelDownload,
        onRemoveDownload = vm::removeDownload,
    )
}

@Composable
private fun NowPlayingOverlayHost(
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
                onSeekTo = { vm.container.playerController.seekTo(it) },
                onChangeOffset = vm::updateLyricsOffset,
                onSelectProvider = { src ->
                    currentSong?.let { vm.selectOrFetchLyricsProvider(it, src) }
                },
                onToggleRomanize = vm::toggleLyricsRomanization,
                onToggleTranslate = vm::toggleLyricsTranslation,
                onSetShowLyricsCardLogo = vm::setShowLyricsCardLogo,
                modifier = mod,
            )
        },
        onDismiss = onDismiss,
        onTogglePlayPause = { vm.container.playerController.togglePlayPause() },
        onSkipNext = { vm.container.playerController.skipNext() },
        onSkipPrevious = { vm.container.playerController.skipPrevious() },
        onSeekTo = { vm.container.playerController.seekTo(it) },
        onToggleShuffle = { vm.container.playerController.toggleShuffle() },
        onCycleRepeat = { vm.container.playerController.cycleRepeatMode() },
        onToggleLike = { currentSong?.let(vm::toggleLike) },
        onToggleAutoplay = vm::setAutoplay,
        onToggleRemainingTime = { vm.setShowRemainingTime(!settings.showRemainingTime) },
        onSelectQueueIndex = { vm.container.playerController.selectQueueIndex(it) },
        onMoveQueueItem = { from, to -> vm.container.playerController.moveQueueItem(from, to) },
        onRemoveQueueItem = { vm.container.playerController.removeQueueItem(it) },
        onClearUpcomingQueue = { vm.container.playerController.clearUpcomingQueue() },
        onGoToArtist = { artistId -> vm.openDetail(artistId) },
        onGoToAlbum = { albumId -> vm.openDetail(albumId) },
        onOpenSourceBrowse = { browseId -> vm.openDetail(browseId) },
        onOpenMoreActions = onOpenMoreActions,
        onOpenLyricsProviders = onOpenLyricsProviders,
        onOpenAudioOutput = onOpenAudioOutput,
    )
}
