package com.music.musica.ui

import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.musica.R
import com.music.musica.core.auth.AuthStoreNotice
import com.music.musica.core.model.AppLanguage
import com.music.musica.core.model.BrowseType
import com.music.musica.core.model.ShelfItem
import com.music.musica.core.model.Song
import com.music.musica.core.model.TopPick
import com.music.musica.core.model.TopPickKind
import com.music.musica.core.settings.UserSettings
import com.music.musica.playback.EqualizerPreset
import com.music.musica.playback.PlayerDeepLink
import com.music.musica.playback.rememberAudioOutputPicker
import com.music.musica.playback.rememberAudioOutputSnapshot
import com.music.musica.ui.components.BrowseActionTarget
import com.music.musica.ui.components.FloatingGlassNavRail
import com.music.musica.ui.components.LiquidGlassSnackbarHost
import com.music.musica.ui.components.LocalBackgroundContentOccluded
import com.music.musica.ui.components.LocalHeldMenuHost
import com.music.musica.ui.components.LocalLiquidGlassEnabled
import com.music.musica.ui.components.LocalReduceAnimation
import com.music.musica.ui.components.NavTabItem
import com.music.musica.ui.components.PlaylistMenuContext
import com.music.musica.ui.components.TopFadeBlur
import com.music.musica.ui.components.backdrop.LocalAppBackdrop
import com.music.musica.ui.components.backdrop.LocalGlassPerformanceMode
import com.music.musica.ui.components.backdrop.isRenderEffectGlassSupported
import com.music.musica.ui.components.backdrop.recordAppBackdrop
import com.music.musica.ui.components.backdrop.rememberAppBackdropLayer
import com.music.musica.ui.components.backdrop.shouldActivateRootHazeSource
import com.music.musica.ui.components.rememberFoldingTabBarScrollConnection
import com.music.musica.ui.haptics.LocalMusicaHaptics
import com.music.musica.ui.haptics.rememberMusicaHaptics
import com.music.musica.ui.icons.MusicaIcons
import com.music.musica.ui.motion.rememberIosOverscrollFactory
import com.music.musica.ui.navigation.AppDestination
import com.music.musica.ui.navigation.AppRoute
import com.music.musica.ui.onboarding.YtMusicLoginWebView
import com.music.musica.ui.player.LocalPlayerDock
import com.music.musica.ui.player.PlayerDock
import com.music.musica.ui.player.PlayerSheetMotion
import com.music.musica.ui.screens.EqualizerPresetScreen
import com.music.musica.ui.screens.EqualizerScreen
import com.music.musica.ui.theme.DarkStatusBarEffect
import com.music.musica.ui.theme.rememberSystemReduceAnimation
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.LocalHazePerformanceMode
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

private val IOS_ROUTE_EASING = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

@Composable
internal fun MusicaAppRoot(
    vm: MainViewModel,
    initialSettings: UserSettings,
    onOpenEqualizer: (Int) -> Unit,
    onApplyLanguage: (AppLanguage) -> Unit,
    onShareSong: (Song) -> Unit,
    onRequestNotificationPermission: () -> Unit = {},
) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    // Collect ONLY lightweight, low-frequency top-level flows here so per-tab updates
    // and 250ms playback progress ticks NEVER trigger full-tree recompositions.
    val loadedSettings by vm.loadedSettings.collectAsStateWithLifecycle()
    val settings = loadedSettings ?: initialSettings
    val authSession by vm.authSession.collectAsStateWithLifecycle()
    val authNotice by vm.authNotice.collectAsStateWithLifecycle()
    val libraryNotice by vm.libraryNotice.collectAsStateWithLifecycle()
    val databaseRecoveredNotice by vm.databaseRecoveredNotice.collectAsStateWithLifecycle()
    val playerState by vm.playerState.collectAsStateWithLifecycle()
    val likedIds by vm.likedIds.collectAsStateWithLifecycle()
    val dislikedIds by vm.dislikedIds.collectAsStateWithLifecycle()
    val subscribedArtistIds by vm.subscribedArtistIds.collectAsStateWithLifecycle()
    val savedCollectionIds by vm.savedCollectionIds.collectAsStateWithLifecycle()
    val downloadedIds by vm.downloadedIds.collectAsStateWithLifecycle()
    val availableUpdate by vm.availableUpdate.collectAsStateWithLifecycle()
    val updateDownloadState by vm.updateDownloadState.collectAsStateWithLifecycle()
    val showUpdateDialog by vm.showUpdateDialog.collectAsStateWithLifecycle()
    val pendingBackupImport by vm.pendingBackupImport.collectAsStateWithLifecycle()
    val backupNotice by vm.backupNotice.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var nowPlayingExpanded by rememberSaveable { mutableStateOf(false) }
    var onboardingLoginOpen by rememberSaveable { mutableStateOf(false) }
    var onboardingCompleting by rememberSaveable { mutableStateOf(false) }
    var appForeground by remember { mutableStateOf(true) }
    var audioOutputRefreshKey by remember { mutableIntStateOf(0) }
    var resumeTick by remember { mutableIntStateOf(0) }

    val overlay = rememberMusicaOverlayState()
    val systemReduceAnimation = rememberSystemReduceAnimation(refreshKey = resumeTick)
    val effectiveReduceAnimation = settings.reduceAnimation || systemReduceAnimation
    val reduceAnimationState by rememberUpdatedState(effectiveReduceAnimation)

    val playerDock = remember { PlayerDock() }
    val playerSheetMotion = remember(scope, playerDock) {
        PlayerSheetMotion(
            scope = scope,
            dock = playerDock,
            reduceMotion = { reduceAnimationState },
            onExpandedChanged = { expanded -> nowPlayingExpanded = expanded },
        )
    }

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

    // Asked only when initiating or retrying an offline download (never on launch or playback),
    // matching BitChord's just-in-time permission flow.
    val requestDownloadNotifications: () -> Unit = onRequestNotificationPermission

    val openPlayerRequested by PlayerDeepLink.pending.collectAsStateWithLifecycle()
    LaunchedEffect(openPlayerRequested, playerState.currentSong, settings.onboardingCompleted) {
        if (!openPlayerRequested || !settings.onboardingCompleted) return@LaunchedEffect
        if (playerState.currentSong != null) {
            PlayerDeepLink.handled()
            if (!playerSheetMotion.isVisible) {
                playerSheetMotion.open()
            }
        } else {
            // Allow cold-start MediaSession restoration a short window before dropping the request.
            delay(1_500L)
            PlayerDeepLink.handled()
        }
    }

    LaunchedEffect(playerState.currentSong) {
        if (playerState.currentSong == null) {
            playerSheetMotion.snapClosed()
        } else if (nowPlayingExpanded && !playerSheetMotion.isVisible) {
            playerSheetMotion.syncRestoredExpanded(true)
        }
    }
    LaunchedEffect(settings.onboardingCompleted) {
        if (settings.onboardingCompleted) onboardingCompleting = false
    }
    LaunchedEffect(authNotice) {
        val notice = authNotice ?: return@LaunchedEffect
        if (notice == AuthStoreNotice.SESSION_SAVE_FAILED) {
            onboardingCompleting = false
        }
        val message = when (notice) {
            AuthStoreNotice.SESSION_UNREADABLE -> resources.getString(R.string.auth_session_unreadable)
            AuthStoreNotice.SESSION_SAVE_FAILED -> resources.getString(R.string.auth_session_save_failed)
            AuthStoreNotice.SESSION_CLEAR_FAILED -> resources.getString(R.string.auth_session_clear_failed)
        }
        showSnackbar(message, null, null)
        vm.consumeAuthNotice()
    }
    LaunchedEffect(libraryNotice) {
        val msg = libraryNotice ?: return@LaunchedEffect
        showSnackbar(msg, null, null)
        vm.consumeLibraryNotice()
    }
    LaunchedEffect(databaseRecoveredNotice) {
        if (!databaseRecoveredNotice) return@LaunchedEffect
        showSnackbar(resources.getString(R.string.db_recovery_notice), null, null)
        vm.consumeDatabaseRecoveredNotice()
    }
    LaunchedEffect(backupNotice) {
        val msg = backupNotice ?: return@LaunchedEffect
        showSnackbar(msg, null, null)
        vm.consumeBackupNotice()
    }
    LaunchedEffect(playerState.errorMessage) {
        val msg = playerState.errorMessage
        if (!msg.isNullOrBlank()) {
            showSnackbar(msg, null, null)
            vm.player.clearError()
        }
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

    val openAudioOutput = rememberAudioOutputPicker(
        onGranted = { audioOutputRefreshKey++ },
        onOpen = { overlay.showAudioOutputSheet = true },
    )

    val backupActions = rememberBackupLauncherActions(
        vm = vm,
        onApplyLanguage = onApplyLanguage,
    )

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
    val detailListStates = remember { mutableMapOf<Long, LazyListState>() }

    val navigator = vm.navigator
    LaunchedEffect(navigator.entries.size) {
        val activeDetailIds = navigator.entries
            .mapNotNull { (it.route as? AppRoute.Detail)?.entryId }
            .toHashSet()
        detailListStates.keys.retainAll(activeDetailIds)
    }
    val hazeState = remember { HazeState() }
    val playerHazeState = remember { HazeState() }

    LaunchedEffect(selectedTab) {
        when (selectedTab) {
            1 -> vm.ensureExploreLoaded()
            2 -> vm.ensureMixesLoaded()
            3 -> vm.ensureRemoteLibraryLoaded()
        }
    }

    val onPlayNextWithToast = remember(vm, resources, showSnackbar) {
        { song: Song ->
            val hadQueue = vm.playerState.value.currentSong != null
            val insertedIdx = (vm.playerState.value.currentIndex + 1).coerceAtLeast(0)
            vm.player.playNext(song)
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
                    vm.player.removeQueueItem(targetIdx)
                    showSnackbar(resources.getString(R.string.toast_queue_undone), null, null)
                }
            }
        }
    }
    val onAddToQueueWithToast = remember(vm, resources, showSnackbar) {
        { song: Song ->
            val hadQueue = vm.playerState.value.currentSong != null
            vm.player.addToQueue(song)
            showSnackbar(
                resources.getString(R.string.toast_added_queue),
                if (hadQueue) resources.getString(R.string.action_undo) else null,
            ) {
                val curQueue = vm.playerState.value.queue
                val curIdx = vm.playerState.value.currentIndex
                val targetIdx = curQueue.indexOfLast { it.videoId == song.videoId }
                if (targetIdx > curIdx && targetIdx >= 0) {
                    vm.player.removeQueueItem(targetIdx)
                    showSnackbar(resources.getString(R.string.toast_queue_undone), null, null)
                }
            }
        }
    }
    val onOpenSongMore = remember(overlay) { { song: Song -> overlay.openSongActions(song, fromPlayer = false) } }
    val onOpenDetailSongMore = remember(overlay) {
        { song: Song, playlistContext: PlaylistMenuContext? ->
            overlay.openSongActions(song, fromPlayer = false, playlistContext = playlistContext)
        }
    }
    val onOpenPlayerSongMore = remember(overlay) { { song: Song -> overlay.openSongActions(song, fromPlayer = true) } }
    val onOpenBrowseMore: (ShelfItem) -> Unit = remember(overlay) {
        { item: ShelfItem -> BrowseActionTarget.fromShelfItem(item)?.let { overlay.browseActionTarget = it } }
    }
    val onOpenTopPickMore: (TopPick) -> Unit = remember(overlay) {
        { pick: TopPick ->
            when (pick.kind) {
                TopPickKind.LATEST_RELEASE -> pick.browseId?.takeIf { it.isNotBlank() }?.let { id ->
                    overlay.browseActionTarget = BrowseActionTarget(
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
                    overlay.browseActionTarget = BrowseActionTarget(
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

    val currentRoute = navigator.currentRoute()
    val hasActiveOverlay = !navigator.isEmpty

    val showingDarkSurface = (!settings.onboardingCompleted && !onboardingLoginOpen) ||
        (settings.onboardingCompleted && (
            (nowPlayingExpanded && playerState.currentSong != null) ||
                currentRoute == AppRoute.Replay
            ))
    DarkStatusBarEffect(enabled = showingDarkSurface)

    if (!settings.onboardingCompleted) {
        MusicaOnboardingGate(
            settings = settings,
            effectiveReduceAnimation = effectiveReduceAnimation,
            isSignedIn = authSession?.isSignedIn == true,
            onboardingLoginOpen = onboardingLoginOpen,
            onboardingCompleting = onboardingCompleting,
            snackbarHostState = snackbarHostState,
            onOpenLogin = { onboardingLoginOpen = true },
            onCloseLogin = { onboardingLoginOpen = false },
            onContinueGuest = {
                onboardingCompleting = true
                vm.completeOnboarding()
            },
            onCookieCaptured = { cookie ->
                onboardingCompleting = true
                onboardingLoginOpen = false
                vm.onGoogleCookieCaptured(cookie)
            },
            onSessionCaptured = { session ->
                onboardingCompleting = true
                onboardingLoginOpen = false
                vm.onGoogleSessionCaptured(session)
            },
        )
        return
    }

    LaunchedEffect(currentRoute) {
        if (currentRoute == AppRoute.Settings) vm.refreshAudioCacheSize()
    }

    val predictiveBackProgress = remember { Animatable(0f) }
    // Boolean gate only: reading raw progress in composition would recompose the whole
    // destination host on every gesture frame. Translation/dim read progress in
    // graphicsLayer/drawBehind instead, which stay deferred.
    val predictiveBackBackdropVisible by remember {
        derivedStateOf { predictiveBackProgress.value > 0.002f }
    }
    var predictiveBackEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
    val skipNextPopAnim = remember { AtomicBoolean(false) }

    val hasModalOverlay = overlay.hasModalOverlay(
        showUpdateDialog = showUpdateDialog,
        hasAvailableUpdate = availableUpdate != null,
        hasPendingBackupImport = pendingBackupImport != null,
    )
    val hasMiniPlayer = playerState.currentSong != null
    val nowPlayingOpen = nowPlayingExpanded && playerState.currentSong != null
    val nowPlayingMounted = playerSheetMotion.isVisible && playerState.currentSong != null
    val activeDestination = navigator.currentDestination(selectedTab)
    val previousDestination = navigator.previousDestination(selectedTab)
    val destinationTransition = updateTransition(
        targetState = activeDestination,
        label = "app_destination_transition",
    )
    val isRouteTransitionRunning = destinationTransition.currentState != destinationTransition.targetState

    PredictiveBackHandler(
        enabled = !nowPlayingOpen &&
            !hasModalOverlay &&
            hasActiveOverlay &&
            !effectiveReduceAnimation &&
            !isRouteTransitionRunning,
    ) { progressFlow ->
        var sawGesture = false
        try {
            progressFlow.collect { backEvent ->
                sawGesture = true
                predictiveBackEdge = backEvent.swipeEdge
                predictiveBackProgress.snapTo(backEvent.progress.coerceIn(0f, 1f))
            }
            if (sawGesture && predictiveBackProgress.value > 0.05f) {
                skipNextPopAnim.set(true)
            }
            predictiveBackProgress.snapTo(0f)
            navigator.pop()
        } catch (cancel: CancellationException) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                predictiveBackProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 420f),
                )
            }
            throw cancel
        }
    }

    BackHandler(
        enabled = !hasModalOverlay &&
            (nowPlayingOpen ||
                (hasActiveOverlay && (effectiveReduceAnimation || isRouteTransitionRunning)) ||
                (!hasActiveOverlay && selectedTab != 0)),
    ) {
        when {
            nowPlayingOpen -> playerSheetMotion.close()
            navigator.pop() -> Unit
            selectedTab != 0 -> selectedTab = 0
        }
    }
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
            NavTabItem(tabHomeLabel, MusicaIcons.Home),
            NavTabItem(tabExploreLabel, MusicaIcons.Explore),
            NavTabItem(tabMixesLabel, MusicaIcons.Mixes),
            NavTabItem(tabLibraryLabel, MusicaIcons.Library),
            NavTabItem(tabSearchLabel, MusicaIcons.Search),
        )
    }

    val appHazeSourceActive = settings.frostedGlassEnabled &&
        currentRoute != AppRoute.YtLogin &&
        !nowPlayingOpen
    val musicaHaptics = rememberMusicaHaptics()
    val iosOverscrollFactory = rememberIosOverscrollFactory(enabled = !effectiveReduceAnimation)
    val appBackdrop = rememberAppBackdropLayer()
    val foldingScrollConnection = rememberFoldingTabBarScrollConnection()

    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val flingVelocityPx = with(density) { 900.dp.toPx() }
    // Defer live AGSL / RenderEffect backdrop recording until after Frame #1 paints so cold-start
    // TTID never stalls ~480ms compiling SkSL shaders synchronously on the first RenderThread pass.
    var firstFramePainted by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withFrameNanos {}
        firstFramePainted = true
    }
    LaunchedEffect(nowPlayingOpen) {
        if (nowPlayingOpen) {
            // Clears hidden BasicTextField focus (e.g. Search/Settings) so its 500ms cursor blink
            // cannot keep waking the GPU at 2 Hz behind the opaque Now Playing sheet.
            focusManager.clearFocus(force = true)
        }
    }

    LaunchedEffect(selectedTab, currentRoute) {
        foldingScrollConnection.expand()
    }

    CompositionLocalProvider(
        LocalLiquidGlassEnabled provides settings.frostedGlassEnabled,
        LocalGlassPerformanceMode provides settings.glassPerformanceMode,
        LocalAppBackdrop provides appBackdrop,
        LocalHazePerformanceMode provides HazePerformanceMode.Performance,
        LocalReduceAnimation provides effectiveReduceAnimation,
        LocalMusicaHaptics provides musicaHaptics,
        LocalOverscrollFactory provides iosOverscrollFactory,
        LocalPlayerDock provides playerDock,
        LocalHeldMenuHost provides overlay.heldMenu,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .drawBehind {
                    if (!effectiveReduceAnimation) {
                        val p = playerDock.openFraction()
                        if (p > 0.002f && p < 0.999f) {
                            drawRect(Color.Black)
                        }
                    }
                },
        ) {
            val containerHeightPx = constraints.maxHeight.toFloat()
            val isWideWindow = maxWidth >= 600.dp && maxHeight >= 320.dp
            val showWideRail = isWideWindow && currentRoute != AppRoute.YtLogin
            SideEffect {
                playerSheetMotion.travelPx = containerHeightPx
                playerSheetMotion.flingVelocityPx = flingVelocityPx
                foldingScrollConnection.foldingEnabled =
                    !showWideRail && hasMiniPlayer && !effectiveReduceAnimation && currentRoute != AppRoute.YtLogin
            }
            val chromeBottomPadding = navInset.coerceAtLeast(15.dp) + when {
                showWideRail && hasMiniPlayer -> 78.dp
                showWideRail -> 16.dp
                hasMiniPlayer -> 138.dp
                else -> 80.dp
            }
            val bottomGlassActive = settings.frostedGlassEnabled && !nowPlayingExpanded && !hasModalOverlay
            val darkBottomChrome = currentRoute == AppRoute.Replay
            val onSelectNavTab: (Int) -> Unit = { idx ->
                navigator.clear()
                selectedTab = idx
            }
            val onActiveNavTabTap: (Int) -> Unit = { idx ->
                if (hasActiveOverlay) {
                    navigator.clear()
                } else {
                    scope.launch {
                        val listState = when (idx) {
                            0 -> homeListState
                            1 -> exploreListState
                            2 -> mixesListState
                            3 -> libraryListState
                            else -> searchListState
                        }
                        if (effectiveReduceAnimation) {
                            listState.scrollToItem(0)
                        } else {
                            listState.animateScrollToItem(0)
                        }
                    }
                }
            }

            val rootHazeSourceActive = shouldActivateRootHazeSource(
                appHazeSourceActive = appHazeSourceActive,
                renderEffectSupported = isRenderEffectGlassSupported(),
                showWideRail = showWideRail,
                hasModalOverlay = hasModalOverlay,
                hasActiveSnackbar = snackbarHostState.currentSnackbarData != null,
                performanceMode = settings.glassPerformanceMode,
            )
            val playerHazeSourceActive = nowPlayingMounted &&
                isRenderEffectGlassSupported() &&
                settings.frostedGlassEnabled &&
                !settings.glassPerformanceMode &&
                (hasModalOverlay || snackbarHostState.currentSnackbarData != null)

            val backgroundOccluded by remember(nowPlayingMounted, effectiveReduceAnimation, playerDock) {
                derivedStateOf {
                    nowPlayingMounted && (effectiveReduceAnimation || playerDock.openFraction() >= 0.999f)
                }
            }

            CompositionLocalProvider(LocalBackgroundContentOccluded provides backgroundOccluded) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        if (!effectiveReduceAnimation) {
                            val p = playerDock.openFraction()
                            if (p > 0.002f && p < 0.999f) {
                                val scale = 1f - 0.06f * p
                                scaleX = scale
                                scaleY = scale
                                val cornerPx = 24.dp.toPx() * p
                                shape = RoundedCornerShape(topStart = cornerPx, topEnd = cornerPx)
                                clip = true
                            }
                        }
                    }
                    .drawWithContent {
                        // Skip rasterizing the completely occluded home/feed tree while opaque
                        // NowPlayingSheet covers 100% of the viewport (layout & PlayerDock rect stay intact).
                        val fullyOccluded = nowPlayingMounted && if (effectiveReduceAnimation) {
                            nowPlayingOpen
                        } else {
                            playerDock.openFraction() >= 0.999f
                        }
                        if (fullyOccluded) return@drawWithContent
                        drawContent()
                        if (!effectiveReduceAnimation) {
                            val p = playerDock.openFraction()
                            if (p > 0.002f && p < 0.999f) {
                                drawRect(Color.Black.copy(alpha = 0.28f * p))
                            }
                        }
                    }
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
                        .fillMaxHeight()
                        .then(
                            if (showWideRail) {
                                Modifier.windowInsetsPadding(
                                    WindowInsets.safeDrawing.only(WindowInsetsSides.End),
                                )
                            } else {
                                Modifier
                            },
                        ),
                ) {

                    @Composable
                    fun DestinationSurface(destination: AppDestination) {
                        val route = (destination as? AppDestination.Route)?.entry?.route
                        when (route) {
                            AppRoute.YtLogin -> YtMusicLoginWebView(
                                onCookieCaptured = { cookie ->
                                    vm.onGoogleCookieCaptured(cookie)
                                    navigator.pop()
                                },
                                onDismiss = { navigator.pop() },
                                onSessionCaptured = { session ->
                                    vm.onGoogleSessionCaptured(session)
                                    navigator.pop()
                                },
                            )

                            AppRoute.Settings -> {
                                val eqSettings by vm.settings.collectAsStateWithLifecycle()
                                SettingsOverlayHost(
                                    vm = vm,
                                    settings = eqSettings,
                                    authSession = authSession,
                                    hazeState = hazeState,
                                    bottomPadding = chromeBottomPadding,
                                    onBack = { navigator.pop() },
                                    onSignIn = { navigator.push(AppRoute.YtLogin) },
                                    onOpenEqualizer = { navigator.push(AppRoute.Equalizer) },
                                    onOpenDownloads = { navigator.push(AppRoute.Downloads) },
                                    onExportBackup = backupActions.launchExport,
                                    onImportBackup = backupActions.launchImport,
                                    onApplyLanguage = onApplyLanguage,
                                    onOpenModal = { overlay.settingsModal = it },
                                    onShowSnackbar = showSnackbar,
                                )
                            }

                            AppRoute.Equalizer -> {
                                val eqSettings by vm.settings.collectAsStateWithLifecycle()
                                EqualizerScreen(
                                    settings = eqSettings,
                                    hazeState = hazeState,
                                    frostedGlassEnabled = eqSettings.frostedGlassEnabled,
                                    bottomPadding = chromeBottomPadding,
                                    onBack = { navigator.pop() },
                                    onSetEnabled = vm::setEqualizerEnabled,
                                    onSetMode = vm::setEqualizerMode,
                                    onSetTone = vm::setEqualizerTone,
                                    onSetFocused = vm::setEqualizerFocused,
                                    onSetBands = vm::setEqualizerBands,
                                    onResetFlat = { vm.setEqualizerPreset(EqualizerPreset.FLAT) },
                                    onSetBalance = vm::setEqualizerBalance,
                                    onOpenPresets = { navigator.push(AppRoute.EqualizerPresets) },
                                    onOpenSystemEqualizer = { onOpenEqualizer(playerState.audioSessionId) },
                                )
                            }

                            AppRoute.EqualizerPresets -> {
                                val eqSettings by vm.settings.collectAsStateWithLifecycle()
                                EqualizerPresetScreen(
                                    selectedPreset = eqSettings.equalizerPreset,
                                    hazeState = hazeState,
                                    frostedGlassEnabled = eqSettings.frostedGlassEnabled,
                                    bottomPadding = chromeBottomPadding,
                                    onBack = { navigator.pop() },
                                    onSelectPreset = { preset ->
                                        vm.setEqualizerPreset(preset)
                                        navigator.pop()
                                    },
                                )
                            }

                            AppRoute.History -> HistoryOverlayHost(
                                vm = vm,
                                activeVideoId = activeVideoId,
                                isPlaying = playerState.isPlaying,
                                downloadedIds = downloadedIds,
                                hazeState = hazeState,
                                frostedGlassEnabled = settings.frostedGlassEnabled,
                                bottomPadding = chromeBottomPadding,
                                onBack = { navigator.pop() },
                                onSongMore = onOpenSongMore,
                                onRequestClearConfirm = { overlay.showClearHistoryConfirm = true },
                            )

                            AppRoute.Replay -> ReplayOverlayHost(
                                vm = vm,
                                hazeState = hazeState,
                                frostedGlassEnabled = settings.frostedGlassEnabled,
                                reduceAnimation = effectiveReduceAnimation,
                                bottomPadding = chromeBottomPadding,
                                onBack = { navigator.pop() },
                            )

                            AppRoute.Downloads -> DownloadsOverlayHost(
                                vm = vm,
                                settings = settings,
                                hazeState = hazeState,
                                frostedGlassEnabled = settings.frostedGlassEnabled,
                                bottomPadding = chromeBottomPadding,
                                onRequestNotifications = requestDownloadNotifications,
                                onBack = { navigator.pop() },
                            )

                            is AppRoute.Detail -> {
                                val detailListState = remember(route.entryId) {
                                    detailListStates.getOrPut(route.entryId) { LazyListState() }
                                }
                                DetailOverlayHost(
                                    vm = vm,
                                    route = route,
                                    activeVideoId = activeVideoId,
                                    isPlaying = playerState.isPlaying,
                                    downloadedIds = downloadedIds,
                                    subscribedArtistIds = subscribedArtistIds,
                                    savedCollectionIds = savedCollectionIds,
                                    settings = settings,
                                    effectiveReduceAnimation = effectiveReduceAnimation,
                                    bottomPadding = chromeBottomPadding,
                                    onBack = { navigator.pop() },
                                    onRequestNotificationsOnce = requestDownloadNotifications,
                                    onOpenBrowseMore = onOpenBrowseMore,
                                    onOpenSongMore = onOpenDetailSongMore,
                                    onPlayNext = onPlayNextWithToast,
                                    onAddToQueue = onAddToQueueWithToast,
                                    onRequestOpenSortMenu = { current, onSelect ->
                                        overlay.detailSortMenu = DetailSortMenuRequest(current, onSelect)
                                    },
                                    onShowSnackbar = showSnackbar,
                                    listState = detailListState,
                                )
                            }

                            null -> when ((destination as? AppDestination.Tab)?.index ?: selectedTab) {
                                0 -> HomeTabHost(
                                    vm = vm,
                                    authSession = authSession,
                                    activeVideoId = activeVideoId,
                                    isPlaying = playerState.isPlaying,
                                    downloadedIds = downloadedIds,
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
                                    onRequestCreatePlaylist = { overlay.showCreatePlaylistDialog = true },
                                    onBrowseLongClick = onOpenBrowseMore,
                                    onPlaylistLongClick = { pl ->
                                        overlay.browseActionTarget = BrowseActionTarget.fromUserPlaylist(pl)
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

                    val opticalBackdropActive = firstFramePainted &&
                        appHazeSourceActive &&
                        !settings.glassPerformanceMode &&
                        isRenderEffectGlassSupported()
                    val backdropFloor = if (darkBottomChrome) Color.Black else MaterialTheme.colorScheme.background
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(hideBehindOverlay)
                            .nestedScroll(foldingScrollConnection)
                            .recordAppBackdrop(
                                backdrop = appBackdrop,
                                enabled = opticalBackdropActive,
                                opaqueFloorColor = backdropFloor,
                            )
                            .then(
                                if (rootHazeSourceActive && firstFramePainted) {
                                    Modifier.hazeSource(state = hazeState)
                                } else {
                                    Modifier
                                },
                            ),
                    ) {
                        if (predictiveBackBackdropVisible && previousDestination != null && !isRouteTransitionRunning) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        val p = predictiveBackProgress.value
                                        val dir = if (predictiveBackEdge == BackEventCompat.EDGE_RIGHT) 1f else -1f
                                        translationX = dir * size.width * 0.22f * (1f - p)
                                    },
                            ) {
                                DestinationSurface(previousDestination)
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .drawBehind {
                                            val dim = 0.24f * (1f - predictiveBackProgress.value).coerceIn(0f, 1f)
                                            if (dim > 0.002f) drawRect(Color.Black.copy(alpha = dim))
                                        },
                                )
                            }
                        }

                        destinationTransition.AnimatedContent(
                            contentKey = { it.key },
                            transitionSpec = {
                                val tabSwap = initialState is AppDestination.Tab && targetState is AppDestination.Tab
                                val instantPop = targetState.depth < initialState.depth && skipNextPopAnim.getAndSet(false)
                                when {
                                    effectiveReduceAnimation || tabSwap || instantPop -> {
                                        EnterTransition.None togetherWith ExitTransition.None
                                    }
                                    targetState.depth > initialState.depth -> {
                                        val slideSpec = tween<IntOffset>(durationMillis = 300, easing = IOS_ROUTE_EASING)
                                        val fadeSpec = tween<Float>(durationMillis = 220, easing = FastOutSlowInEasing)
                                        ContentTransform(
                                            targetContentEnter = slideInHorizontally(slideSpec) { it } + fadeIn(tween(150)),
                                            initialContentExit = slideOutHorizontally(slideSpec) { -it / 4 } +
                                                fadeOut(fadeSpec, targetAlpha = 0.72f),
                                            targetContentZIndex = 1f,
                                        )
                                    }
                                    targetState.depth < initialState.depth -> {
                                        val slideSpec = tween<IntOffset>(durationMillis = 280, easing = IOS_ROUTE_EASING)
                                        val fadeSpec = tween<Float>(durationMillis = 200, easing = FastOutSlowInEasing)
                                        ContentTransform(
                                            targetContentEnter = slideInHorizontally(slideSpec) { -it / 4 } +
                                                fadeIn(fadeSpec, initialAlpha = 0.72f),
                                            initialContentExit = slideOutHorizontally(slideSpec) { it },
                                            targetContentZIndex = 0f,
                                        )
                                    }
                                    else -> {
                                        fadeIn(tween(180)) togetherWith fadeOut(tween(180))
                                    }
                                }
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val p = predictiveBackProgress.value
                                    if (p > 0.002f) {
                                        val dir = if (predictiveBackEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
                                        translationX = dir * size.width * 0.85f * p
                                        val corner = (20.dp.toPx() * p).coerceAtLeast(0f)
                                        shape = RoundedCornerShape(corner)
                                        clip = true
                                        shadowElevation = 18.dp.toPx() * p
                                    }
                                },
                        ) { destination ->
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(MaterialTheme.colorScheme.background),
                            ) {
                                DestinationSurface(destination)
                            }
                        }
                    }

                    val activeTabIndex = (activeDestination as? AppDestination.Tab)?.index
                    if (activeTabIndex != null && activeTabIndex in 0..3 && currentRoute != AppRoute.YtLogin) {
                        TopFadeBlur(
                            hazeState = hazeState,
                            frostedGlassEnabled = settings.frostedGlassEnabled && !nowPlayingOpen,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .then(hideBehindOverlay),
                        )
                    }

                    if (currentRoute != AppRoute.YtLogin) {
                        MusicaBottomChrome(
                            showWideRail = showWideRail,
                            hasMiniPlayer = hasMiniPlayer,
                            darkBottomChrome = darkBottomChrome,
                            bottomGlassActive = bottomGlassActive,
                            playerState = playerState,
                            tabs = tabs,
                            selectedTab = selectedTab,
                            hazeState = hazeState,
                            navInset = navInset,
                            onExpandNowPlaying = { playerSheetMotion.open() },
                            onTogglePlayPause = { vm.player.togglePlayPause() },
                            onSkipNext = { vm.player.skipNext() },
                            onSkipPrevious = { vm.player.skipPrevious() },
                            onSelectNavTab = onSelectNavTab,
                            onActiveNavTabTap = onActiveNavTabTap,
                            modifier = hideBehindOverlay,
                            miniPlayerPull = playerSheetMotion,
                            foldingScrollConnection = foldingScrollConnection,
                        )
                    }
                }
            }
            }

            val activeOverlayHazeState: HazeState? = when {
                nowPlayingOpen -> if (playerHazeSourceActive) playerHazeState else null
                rootHazeSourceActive -> hazeState
                else -> null
            }

            if (nowPlayingMounted) {
                Box(modifier = Modifier.fillMaxSize().then(hideBehindModal)) {
                    NowPlayingOverlayHost(
                        vm = vm,
                        playerState = playerState,
                        likedIds = likedIds,
                        settings = settings,
                        effectiveReduceAnimation = effectiveReduceAnimation,
                        audioOutputSnapshot = audioOutputSnapshot,
                        playerHazeState = if (playerHazeSourceActive) {
                            playerHazeState
                        } else {
                            null
                        },
                        onDismiss = { playerSheetMotion.close() },
                        onOpenMoreActions = onOpenPlayerSongMore,
                        onOpenLyricsProviders = { overlay.showLyricsProviderSheet = true },
                        onOpenLyricsOffset = { overlay.showLyricsOffsetSheet = true },
                        onOpenLyricsShare = { song, lines, bmp ->
                            overlay.lyricsShareRequest = LyricsShareRequest(song, lines, bmp)
                        },
                        onOpenAudioOutput = openAudioOutput,
                        sheetMotion = playerSheetMotion,
                    )
                }
            }

            MusicaModalSheetsHost(
                vm = vm,
                overlay = overlay,
                playerState = playerState,
                settings = settings,
                likedIds = likedIds,
                dislikedIds = dislikedIds,
                subscribedArtistIds = subscribedArtistIds,
                savedCollectionIds = savedCollectionIds,
                downloadedIds = downloadedIds,
                availableUpdate = availableUpdate,
                updateDownloadState = updateDownloadState,
                showUpdateDialog = showUpdateDialog,
                pendingBackupImport = pendingBackupImport,
                audioOutputSnapshot = audioOutputSnapshot,
                activeOverlayHazeState = activeOverlayHazeState,
                onCollapseNowPlaying = { playerSheetMotion.close() },
                onRequestNotificationsOnce = requestDownloadNotifications,
                onPlayNextWithToast = onPlayNextWithToast,
                onAddToQueueWithToast = onAddToQueueWithToast,
                onShareSong = onShareSong,
                onExecuteBackupImport = backupActions.executeImport,
                onShowSnackbar = showSnackbar,
            )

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
