package com.music.musica.ui.player

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import com.music.musica.core.model.PlayerTheme
import com.music.musica.core.model.Song
import com.music.musica.core.model.UiState
import com.music.musica.core.model.upsizeArtworkUrl
import kotlinx.coroutines.CancellationException
import com.music.musica.data.lyrics.LyricsResult
import com.music.musica.playback.AudioOutputDevice
import com.music.musica.playback.PlaybackProgress
import com.music.musica.playback.PlayerUiState
import com.music.musica.ui.components.ContinuousCornerShape
import com.music.musica.ui.components.PlayerBackdrop
import com.music.musica.ui.components.rememberArtworkTopBandLuminance
import com.music.musica.ui.components.thumbnailBorder
import com.music.musica.ui.haptics.LocalMusicaHaptics
import com.music.musica.ui.haptics.MusicaHaptic
import com.music.musica.ui.theme.rememberArtworkPalette
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

enum class NowPlayingTab {
    ARTWORK,
    LYRICS,
    QUEUE,
}

private const val LYRICS_DECK_IDLE_HIDE_MS = 5_000L
private val TOP_STRIP_HEIGHT = 32.dp
private val COLLAPSED_THUMB_SIZE = 54.dp
private val COLLAPSED_HEADER_GAP = 12.dp
private val CREDITS_COLLAPSED_INSET = COLLAPSED_THUMB_SIZE + COLLAPSED_HEADER_GAP

/**
 * Full-bleed editorial Now Playing sheet coordinating [PlayerBackdrop], cross-layout MiniPlayer
 * artwork flight via [LocalPlayerDock] and [PlayerSheetMotion], [NowPlayingTopHeader], credits
 * row, Lyrics/Queue subviews, and [NowPlayingLowerDeck].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NowPlayingSheet(
    playerState: PlayerUiState,
    progressProvider: () -> PlaybackProgress,
    isLiked: Boolean,
    lyricsState: UiState<LyricsResult?> = UiState.Success(null),
    lyricsTranslationNotice: String? = null,
    activeAudioOutput: AudioOutputDevice? = null,
    playerTheme: PlayerTheme = PlayerTheme.DEFAULT,
    fullBleedCoverArt: Boolean = true,
    showVolumeSlider: Boolean = true,
    showRemainingTime: Boolean = true,
    showLyricsPreviewStrip: Boolean = true,
    reduceAnimation: Boolean,
    playerHazeState: HazeState? = null,
    lyricsPickingActive: Boolean = false,
    onLyricsPickingChange: (Boolean) -> Unit = {},
    lyricsContent: @Composable (modifier: Modifier, captureBackdrop: suspend () -> Bitmap?) -> Unit,
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleLike: () -> Unit,
    onToggleAutoplay: (Boolean) -> Unit,
    onToggleRemainingTime: () -> Unit = {},
    onSelectQueueIndex: (Int) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onRemoveQueueItem: (Int) -> Unit,
    onClearUpcomingQueue: () -> Unit = {},
    onGoToArtist: ((String) -> Unit)? = null,
    onGoToAlbum: ((String) -> Unit)? = null,
    onOpenSourceBrowse: ((String) -> Unit)? = null,
    onOpenMoreActions: (Song) -> Unit,
    onOpenLyricsProviders: () -> Unit = {},
    onOpenAudioOutput: () -> Unit = {},
    sheetMotion: PlayerSheetMotion? = null,
) {
    val song = playerState.currentSong ?: return
    val palette = rememberArtworkPalette(
        imageUrl = song.thumbnailUrl,
        dark = true,
        reduceAnimation = reduceAnimation,
    )
    val topBandLuminance = rememberArtworkTopBandLuminance(song.thumbnailUrl)
    val haptics = LocalMusicaHaptics.current
    val dock = LocalPlayerDock.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val platformContext = LocalPlatformContext.current
    val backdropLayer = rememberGraphicsLayer()
    var backdropCaptureRequested by remember { mutableStateOf(false) }
    val isClosing = sheetMotion?.isClosing == true

    DisposableEffect(dock, reduceAnimation) {
        dock?.attached = !reduceAnimation
        onDispose {
            dock?.attached = false
        }
    }

    var activeTab by rememberSaveable { mutableStateOf(NowPlayingTab.ARTWORK) }
    var scrubbing by remember(song.videoId) { mutableStateOf(false) }
    var scrubValue by remember(song.videoId) { mutableFloatStateOf(0f) }
    var lyricsDeckVisible by remember { mutableStateOf(true) }
    var lyricsDeckInteractionTick by remember { mutableIntStateOf(0) }
    var lastSwipeDirection by remember { mutableIntStateOf(0) }
    var measuredDeckHeightPx by remember(showVolumeSlider, showLyricsPreviewStrip, density.fontScale) {
        mutableFloatStateOf(0f)
    }
    var measuredSubviewDeckHeightPx by remember(
        activeTab == NowPlayingTab.LYRICS,
        showLyricsPreviewStrip,
        density.fontScale,
    ) {
        mutableFloatStateOf(0f)
    }
    var measuredCreditsHeightPx by remember { mutableFloatStateOf(0f) }
    var lastLoadedArtworkKey by remember { mutableStateOf<MemoryCache.Key?>(null) }

    val dismissOffsetY = remember { Animatable(0f) }
    val artSwipeX = remember { Animatable(0f) }
    val collapseAnim = remember { Animatable(0f) }
    val queuePullAnim = remember { Animatable(0f) }

    var draggingArt by remember { mutableStateOf(false) }
    var liveArtSwipeX by remember { mutableFloatStateOf(0f) }
    var liveDismissY by remember { mutableFloatStateOf(0f) }
    var liveQueuePull by remember { mutableFloatStateOf(0f) }

    val dismissThresholdPx = with(density) { 150.dp.toPx() }
    val dismissFlingVelocityPx = with(density) { 900.dp.toPx() }
    val skipThresholdPx = with(density) { 72.dp.toPx() }
    val skipFlingVelocityPx = with(density) { 680.dp.toPx() }
    val queuePullRangePx = with(density) { 210.dp.toPx() }
    val queueFlingVelocityPx = with(density) { 450.dp.toPx() }

    val targetCollapse = if (activeTab != NowPlayingTab.ARTWORK) 1f else 0f
    LaunchedEffect(targetCollapse, reduceAnimation) {
        if (targetCollapse == 1f) {
            val start = maxOf(collapseAnim.value, queuePullAnim.value).coerceIn(0f, 1f)
            collapseAnim.snapTo(start)
            queuePullAnim.snapTo(0f)
        }
        if (reduceAnimation) {
            collapseAnim.snapTo(targetCollapse)
        } else {
            collapseAnim.animateTo(
                targetValue = targetCollapse,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = 220f,
                    visibilityThreshold = 0.001f,
                ),
            )
        }
        if (targetCollapse == 0f) {
            queuePullAnim.snapTo(0f)
        }
    }

    LaunchedEffect(activeTab) {
        if (activeTab != NowPlayingTab.LYRICS) {
            lyricsDeckVisible = true
            if (lyricsPickingActive) onLyricsPickingChange(false)
        } else {
            lyricsDeckVisible = true
            lyricsDeckInteractionTick++
        }
    }

    LaunchedEffect(lyricsTranslationNotice) {
        if (!lyricsTranslationNotice.isNullOrBlank() && activeTab == NowPlayingTab.LYRICS) {
            lyricsDeckVisible = true
            lyricsDeckInteractionTick++
        }
    }

    LaunchedEffect(activeTab, lyricsDeckVisible, lyricsDeckInteractionTick, scrubbing, lyricsPickingActive) {
        if (activeTab == NowPlayingTab.LYRICS && lyricsDeckVisible && !scrubbing && !lyricsPickingActive) {
            delay(LYRICS_DECK_IDLE_HIDE_MS)
            lyricsDeckVisible = false
        }
    }

    BackHandler(enabled = !isClosing) {
        when {
            lyricsPickingActive -> onLyricsPickingChange(false)
            activeTab != NowPlayingTab.ARTWORK -> activeTab = NowPlayingTab.ARTWORK
            else -> onDismiss()
        }
    }

    val lyricsData = (lyricsState as? UiState.Success)?.data
    val syncedResult = lyricsData?.takeIf { it.isSynced && it.lines.isNotEmpty() }
    val previewClock = rememberLyricClock(
        trackKey = song.videoId,
        progressProvider = progressProvider,
        offsetMs = lyricsData?.offsetMs ?: 0L,
        isPlaying = playerState.isPlaying,
        playbackSpeed = playerState.playbackSpeed,
        // Only run VSync frame pacing when a word-synced line is sweeping and motion is enabled;
        // line-synced lyrics and Reduce Animation still advance cleanly on 4Hz player progress ticks.
        active = activeTab != NowPlayingTab.LYRICS &&
            showLyricsPreviewStrip &&
            syncedResult != null &&
            syncedResult.isWordSynced &&
            !reduceAnimation,
        minFrameIntervalNanos = 30_000_000L,
    )

    val showDeckInLyrics = activeTab != NowPlayingTab.LYRICS || (lyricsDeckVisible && !lyricsPickingActive)
    val deckVisibilityAnim by animateFloatAsState(
        targetValue = if (showDeckInLyrics) 1f else 0f,
        animationSpec = if (reduceAnimation) tween(0) else tween(320, easing = FastOutSlowInEasing),
        label = "sliding_deck_visibility",
    )

    val pauseBreathTarget = when {
        playerState.isPlaying || reduceAnimation -> 1f
        fullBleedCoverArt -> 0.985f
        else -> 0.86f
    }
    val pauseBreathScale by animateFloatAsState(
        targetValue = pauseBreathTarget,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow),
        label = "art_pause_breath_scale",
    )

    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnSkipNext by rememberUpdatedState(onSkipNext)
    val currentOnSkipPrevious by rememberUpdatedState(onSkipPrevious)
    val currentSheetMotion by rememberUpdatedState(sheetMotion)

    val currentDismissY: () -> Float = { if (draggingArt) liveDismissY else dismissOffsetY.value }
    val currentArtSwipeX: () -> Float = { if (draggingArt) liveArtSwipeX else artSwipeX.value }
    val currentQueuePull: () -> Float = { if (draggingArt) liveQueuePull else queuePullAnim.value }
    val openFractionProvider: () -> Float = {
        if (sheetMotion != null && dock != null && !reduceAnimation) {
            dock.openFraction()
        } else {
            1f
        }
    }

    CompositionLocalProvider(LocalPlayerVibrancy provides true) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .then(if (playerHazeState != null) Modifier.hazeSource(playerHazeState) else Modifier),
    ) {
        val screenW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val screenH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val fontScale = density.fontScale.coerceAtLeast(1f)
        val statusTopPx = WindowInsets.statusBars.getTop(density).toFloat()
        val navBottomPx = WindowInsets.navigationBars.getBottom(density).toFloat()
        val topStripHeightDp = maxOf(TOP_STRIP_HEIGHT, (19f + 13f * fontScale).dp)
        val topStripHeightPx = with(density) { topStripHeightDp.toPx() }
        val horizontalPadPx = with(density) { 26.dp.toPx() }
        val collapsedThumbPx = with(density) { COLLAPSED_THUMB_SIZE.toPx() }
        val collapsedThumbX = horizontalPadPx
        val collapsedThumbY = statusTopPx + topStripHeightPx + with(density) { 4.dp.toPx() }
        val creditsRowEstPx = if (measuredCreditsHeightPx > 0f) {
            measuredCreditsHeightPx
        } else {
            maxOf(collapsedThumbPx, with(density) { (46f * fontScale + 12f).dp.toPx() })
        }
        val collapsedHeaderBottomPx = collapsedThumbY +
            maxOf(collapsedThumbPx, creditsRowEstPx * 0.88f) +
            with(density) { 12.dp.toPx() }

        val volumeBonusDp = if (showVolumeSlider) 54.dp else 0.dp
        val estimatedArtworkDeckPx = with(density) { (272.dp + volumeBonusDp).toPx() } + navBottomPx
        val estimatedSubviewDeckPx = with(density) { 272.dp.toPx() } + navBottomPx
        val fullDeckPx = if (measuredDeckHeightPx > 0f) measuredDeckHeightPx else estimatedArtworkDeckPx
        val subviewDeckPx = if (measuredSubviewDeckHeightPx > 0f) measuredSubviewDeckHeightPx else estimatedSubviewDeckPx
        val minCreditsY = statusTopPx + topStripHeightPx + with(density) { 4.dp.toPx() }
        val availableAboveDeckPx = (screenH - fullDeckPx).coerceAtLeast(minCreditsY + creditsRowEstPx)

        val fullBleedArtH = minOf(screenW * 1.04f, (availableAboveDeckPx + with(density) { 36.dp.toPx() }))
            .coerceAtLeast(with(density) { 160.dp.toPx() })
        val framedSizeMaxW = (screenW - with(density) { 56.dp.toPx() }).coerceAtLeast(160f)
        val framedSizeMaxH = (availableAboveDeckPx - statusTopPx - topStripHeightPx - creditsRowEstPx - with(density) { 24.dp.toPx() })
            .coerceAtLeast(with(density) { 96.dp.toPx() })
        val framedSize = minOf(framedSizeMaxW, framedSizeMaxH)

        val expArtX = if (fullBleedCoverArt) 0f else (screenW - framedSize) * 0.5f
        val expArtY = if (fullBleedCoverArt) 0f else statusTopPx + topStripHeightPx + ((framedSizeMaxH - framedSize) * 0.5f + with(density) { 10.dp.toPx() })
        val expArtW = if (fullBleedCoverArt) screenW else framedSize
        val expArtH = if (fullBleedCoverArt) fullBleedArtH else framedSize

        val maxCreditsY = (screenH - fullDeckPx - creditsRowEstPx - with(density) { 4.dp.toPx() })
            .coerceAtLeast(minCreditsY)
        val rawExpCreditsY = if (fullBleedCoverArt) {
            (availableAboveDeckPx - creditsRowEstPx - with(density) { 2.dp.toPx() })
                .coerceAtLeast(fullBleedArtH - with(density) { 64.dp.toPx() })
        } else {
            (availableAboveDeckPx - creditsRowEstPx - with(density) { 4.dp.toPx() })
                .coerceAtLeast(expArtY + expArtH + with(density) { 12.dp.toPx() })
        }
        val expCreditsY = rawExpCreditsY.coerceIn(minCreditsY, maxCreditsY)

        val collapseProgress: () -> Float = {
            maxOf(collapseAnim.value, currentQueuePull()).coerceIn(0f, 1f)
        }
        val sheetSurfaceModifier = Modifier.graphicsLayer {
            val openP = openFractionProvider()
            val standaloneDy = if (sheetMotion == null) currentDismissY() else 0f
            val flightDy = (1f - openP) * screenH
            val dy = flightDy + standaloneDy
            translationY = dy
            alpha = if (sheetMotion != null && !reduceAnimation) {
                ((openP - 0.02f) / 0.24f).coerceIn(0f, 1f)
            } else {
                1f
            }
            val cornerFactor = if (sheetMotion != null) {
                ((1f - openP) * 3f).coerceIn(0f, 1f)
            } else {
                (standaloneDy / dismissThresholdPx).coerceIn(0f, 1f)
            }
            val cornerPx = cornerFactor * 32.dp.toPx()
            shape = RoundedCornerShape(topStart = cornerPx, topEnd = cornerPx)
            clip = cornerPx > 0.5f
        }
        val chromeFadeModifier = Modifier.graphicsLayer {
            val openP = openFractionProvider()
            val standaloneDy = if (sheetMotion == null) currentDismissY() else 0f
            translationY = (1f - openP) * screenH + standaloneDy
            alpha = if (sheetMotion != null && !reduceAnimation) {
                ((openP - 0.16f) / 0.50f).coerceIn(0f, 1f)
            } else {
                1f
            }
        }

        // 1. Seamless Backdrop + touch absorption while open (passes touches through while closing!)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(sheetSurfaceModifier)
                .then(
                    if (isClosing) {
                        Modifier
                    } else {
                        Modifier.pointerInput(Unit) { detectTapGestures {} }
                    },
                )
                .drawWithContent {
                    if (activeTab == NowPlayingTab.LYRICS && (lyricsPickingActive || backdropCaptureRequested)) {
                        backdropLayer.record { this@drawWithContent.drawContent() }
                        drawLayer(backdropLayer)
                    } else {
                        drawContent()
                    }
                },
        ) {
            PlayerBackdrop(
                imageUrl = song.thumbnailUrl,
                meshColors = palette.meshColors,
                theme = playerTheme,
                reduceAnimation = reduceAnimation,
                dimMore = activeTab != NowPlayingTab.ARTWORK,
                seamYPx = if (fullBleedCoverArt) expArtH else -1f,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 2. Subview Layer (Lyrics or Queue)
        val showingQueuePull by remember {
            derivedStateOf { activeTab == NowPlayingTab.ARTWORK && currentQueuePull() > 0.02f }
        }
        val effectiveSubview = when {
            activeTab != NowPlayingTab.ARTWORK -> activeTab
            showingQueuePull -> NowPlayingTab.QUEUE
            else -> null
        }

        if (effectiveSubview != null) {
            val scrollSlopPx = with(density) { 20.dp.toPx() }
            val currentActiveTab by rememberUpdatedState(activeTab)
            val currentPicking by rememberUpdatedState(lyricsPickingActive)
            val currentDeckVisible by rememberUpdatedState(lyricsDeckVisible)
            val lyricsNestedScroll = remember(scrollSlopPx) {
                var accumY = 0f
                object : NestedScrollConnection {
                    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                        if (source == NestedScrollSource.UserInput && currentActiveTab == NowPlayingTab.LYRICS && !currentPicking) {
                            if ((available.y < 0f && accumY > 0f) || (available.y > 0f && accumY < 0f)) {
                                accumY = 0f
                            }
                            accumY += available.y
                            if (accumY <= -scrollSlopPx && currentDeckVisible) {
                                lyricsDeckVisible = false
                                accumY = 0f
                            } else if (accumY >= scrollSlopPx && !currentDeckVisible) {
                                lyricsDeckVisible = true
                                lyricsDeckInteractionTick++
                                accumY = 0f
                            }
                        }
                        return Offset.Zero
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(chromeFadeModifier)
                    .layout { measurable, constraints ->
                        val topY = collapsedHeaderBottomPx.roundToInt()
                        val reservedBottom = (subviewDeckPx * deckVisibilityAnim).roundToInt()
                            .coerceAtLeast(navBottomPx.roundToInt())
                        val h = (constraints.maxHeight - topY - reservedBottom).coerceAtLeast(0)
                        val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth, h))
                        layout(constraints.maxWidth, constraints.maxHeight) {
                            placeable.place(0, topY)
                        }
                    }
                    .graphicsLayer {
                        val p = collapseProgress()
                        alpha = ((p - 0.18f) / 0.82f).coerceIn(0f, 1f)
                        translationY = (1f - p) * 28.dp.toPx()
                    }
                    .nestedScroll(lyricsNestedScroll)
                    .pointerInput(activeTab, lyricsDeckVisible, lyricsPickingActive) {
                        if (activeTab == NowPlayingTab.LYRICS && !lyricsDeckVisible && !lyricsPickingActive) {
                            detectTapGestures {
                                lyricsDeckVisible = true
                                lyricsDeckInteractionTick++
                            }
                        }
                    },
            ) {
                when (effectiveSubview) {
                    NowPlayingTab.LYRICS -> {
                        lyricsContent(
                            Modifier.fillMaxSize(),
                            suspend {
                                backdropCaptureRequested = true
                                try {
                                    withFrameNanos {}
                                    try {
                                        backdropLayer.toImageBitmap().asAndroidBitmap()
                                    } catch (ce: CancellationException) {
                                        throw ce
                                    } catch (_: Throwable) {
                                        null
                                    }
                                } finally {
                                    backdropCaptureRequested = false
                                }
                            },
                        )
                    }
                    NowPlayingTab.QUEUE -> {
                        QueuePanel(
                            queue = playerState.queue,
                            queueItems = playerState.queueItems,
                            currentIndex = playerState.currentIndex,
                            isPlaying = playerState.isPlaying,
                            autoplayEnabled = playerState.autoplayEnabled,
                            repeatMode = playerState.repeatMode,
                            playbackSourceLabel = playerState.playbackSourceLabel,
                            onSelectIndex = { idx ->
                                lastSwipeDirection = 0
                                onSelectQueueIndex(idx)
                            },
                            onMoveItem = onMoveQueueItem,
                            onRemoveItem = onRemoveQueueItem,
                            onClearUpcoming = onClearUpcomingQueue,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    NowPlayingTab.ARTWORK -> Unit
                }
            }
        }

        // 3. Shared-Element Artwork Portal (flies directly from MiniPlayer cover rect to full cover)
        // Coil's global YouTubeThumbnailFallback interceptor handles maxresdefault -> sddefault -> hqdefault.
        val fullCoverUrl = remember(song.thumbnailUrl, fullBleedCoverArt) {
            song.thumbnailUrl?.takeIf { it.isNotBlank() }?.let {
                upsizeArtworkUrl(it, if (fullBleedCoverArt) 1200 else 800) ?: it
            }
        }
        val artworkDecodePx = maxOf(expArtW, expArtH).roundToInt().coerceIn(720, 1200)
        val artworkRequest = remember(fullCoverUrl, artworkDecodePx, lastLoadedArtworkKey, platformContext) {
            ImageRequest.Builder(platformContext)
                .data(fullCoverUrl)
                .size(artworkDecodePx)
                .apply {
                    lastLoadedArtworkKey?.let { placeholderMemoryCacheKey(it) }
                }
                .build()
        }

        Box(
            modifier = Modifier
                .layout { measurable, _ ->
                    val collapseP = collapseProgress()
                    val openP = openFractionProvider()
                    val targetW = expArtW + (collapsedThumbPx - expArtW) * collapseP
                    val targetH = expArtH + (collapsedThumbPx - expArtH) * collapseP
                    val targetX = expArtX + (collapsedThumbX - expArtX) * collapseP
                    val targetY = expArtY + (collapsedThumbY - expArtY) * collapseP

                    val mini = if (openP < 0.999f && !reduceAnimation) dock?.miniArtInRoot() else null
                    val wPx: Float
                    val hPx: Float
                    val xPx: Float
                    val yPx: Float
                    if (mini != null) {
                        wPx = lerp(mini.width, targetW, openP)
                        hPx = lerp(mini.height, targetH, openP)
                        xPx = lerp(mini.left, targetX, openP)
                        yPx = lerp(mini.top, targetY, openP)
                    } else {
                        val standaloneDy = if (sheetMotion == null) currentDismissY() else 0f
                        wPx = targetW
                        hPx = targetH
                        xPx = targetX
                        yPx = targetY + (1f - openP) * screenH + standaloneDy
                    }
                    val w = wPx.roundToInt().coerceAtLeast(1)
                    val h = hPx.roundToInt().coerceAtLeast(1)
                    val placeable = measurable.measure(Constraints.fixed(w, h))
                    layout(w, h) {
                        placeable.place(xPx.roundToInt(), yPx.roundToInt())
                    }
                }
                .graphicsLayer {
                    val collapseP = collapseProgress()
                    val openP = openFractionProvider()
                    val restFactor = ((openP - 0.85f) / 0.15f).coerceIn(0f, 1f) * (1f - collapseP)
                    val breath = 1f + (pauseBreathScale - 1f) * restFactor
                    scaleX = breath
                    scaleY = breath
                    translationX = currentArtSwipeX() * (1f - collapseP) * openP
                    val fullBleedPauseCorner = if (fullBleedCoverArt && breath < 0.999f) {
                        ((1f - breath) / 0.015f).coerceIn(0f, 1f) * 10.dp.toPx()
                    } else 0f
                    val cornerStart = if (fullBleedCoverArt) fullBleedPauseCorner else 12.dp.toPx()
                    val cornerEnd = 10.dp.toPx()
                    val targetRadius = cornerStart + (cornerEnd - cornerStart) * collapseP
                    val miniCornerPx = dock?.miniArtCorner()?.toPx() ?: 6.dp.toPx()
                    val radius = if (openP < 0.999f && dock?.hasMiniArt() == true && !reduceAnimation) {
                        lerp(miniCornerPx, targetRadius, openP)
                    } else {
                        targetRadius
                    }
                    shape = RoundedCornerShape(radius)
                    clip = radius > 0.5f || !fullBleedCoverArt || collapseP > 0.01f || openP < 0.999f
                    shadowElevation = if (!fullBleedCoverArt) {
                        ((if (playerState.isPlaying) 24.dp else 10.dp).toPx()) * (1f - collapseP) * openP
                    } else {
                        (10.dp.toPx()) * collapseP * openP
                    }
                }
                .then(
                    if (!fullBleedCoverArt) Modifier.thumbnailBorder(ContinuousCornerShape(12.dp)) else Modifier,
                )
                .artworkBottomFade(
                    enabled = fullBleedCoverArt,
                    collapseProgress = {
                        val flightSuppress = ((1f - openFractionProvider()) * 2.2f).coerceIn(0f, 1f)
                        maxOf(collapseProgress(), flightSuppress).coerceIn(0f, 1f)
                    },
                )
                .then(
                    if (isClosing) {
                        Modifier
                    } else {
                        Modifier.pointerInput(activeTab, reduceAnimation) {
                            if (activeTab != NowPlayingTab.ARTWORK) {
                                detectTapGestures(onTap = { activeTab = NowPlayingTab.ARTWORK })
                            } else {
                                val velocityTracker = VelocityTracker()
                                var accumX = 0f
                                var accumY = 0f
                                var lockedAxis = 0
                                var draggingSheetDown = false
                                try {
                                    detectDragGestures(
                                        onDragStart = {
                                            velocityTracker.resetTracking()
                                            accumX = 0f
                                            accumY = 0f
                                            lockedAxis = 0
                                            draggingSheetDown = false
                                            liveArtSwipeX = artSwipeX.value
                                            liveDismissY = dismissOffsetY.value
                                            liveQueuePull = queuePullAnim.value
                                            draggingArt = true
                                        },
                                        onDragEnd = {
                                            val dx = liveArtSwipeX
                                            val dy = liveDismissY
                                            val qPull = liveQueuePull
                                            val velocity = velocityTracker.calculateVelocity()
                                            draggingArt = false
                                            liveArtSwipeX = 0f
                                            liveDismissY = 0f
                                            liveQueuePull = 0f
                                            var dismissed = false
                                            var openedQueue = false
                                            val motion = currentSheetMotion
                                            when {
                                                draggingSheetDown && motion != null -> {
                                                    draggingSheetDown = false
                                                    motion.endSheetDrag(velocity.y, dismissThresholdPx)
                                                }
                                                lockedAxis == 1 && (abs(dx) >= skipThresholdPx || abs(velocity.x) >= skipFlingVelocityPx) -> {
                                                    val forward = if (abs(dx) > 4f) dx < 0f else velocity.x < 0f
                                                    haptics.play(if (forward) MusicaHaptic.SkipNext else MusicaHaptic.SkipPrevious)
                                                    lastSwipeDirection = if (forward) -1 else 1
                                                    if (forward) currentOnSkipNext() else currentOnSkipPrevious()
                                                }
                                                lockedAxis == 2 && motion == null && (dy >= dismissThresholdPx || (dy > 24f && velocity.y >= dismissFlingVelocityPx)) -> {
                                                    dismissed = true
                                                    scope.launch { dismissOffsetY.snapTo(dy) }
                                                    currentOnDismiss()
                                                }
                                                lockedAxis == 2 && (qPull >= 0.34f || (qPull > 0.08f && velocity.y <= -queueFlingVelocityPx)) -> {
                                                    openedQueue = true
                                                    haptics.play(MusicaHaptic.Select)
                                                    scope.launch { queuePullAnim.snapTo(qPull) }
                                                    activeTab = NowPlayingTab.QUEUE
                                                }
                                            }
                                            scope.launch {
                                                artSwipeX.snapTo(dx)
                                                if (reduceAnimation) {
                                                    artSwipeX.snapTo(0f)
                                                } else {
                                                    artSwipeX.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 420f))
                                                }
                                            }
                                            if (!dismissed && motion == null) {
                                                scope.launch {
                                                    dismissOffsetY.snapTo(dy)
                                                    if (reduceAnimation) {
                                                        dismissOffsetY.snapTo(0f)
                                                    } else {
                                                        dismissOffsetY.animateTo(
                                                            0f,
                                                            initialVelocity = velocity.y.coerceAtMost(0f),
                                                            animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
                                                        )
                                                    }
                                                }
                                            }
                                            if (!openedQueue && activeTab == NowPlayingTab.ARTWORK) {
                                                scope.launch {
                                                    queuePullAnim.snapTo(qPull)
                                                    if (reduceAnimation) {
                                                        queuePullAnim.snapTo(0f)
                                                    } else {
                                                        queuePullAnim.animateTo(0f, spring(dampingRatio = 0.80f, stiffness = 380f))
                                                    }
                                                }
                                            }
                                        },
                                        onDragCancel = {
                                            val dx = liveArtSwipeX
                                            val dy = liveDismissY
                                            val qPull = liveQueuePull
                                            draggingArt = false
                                            liveArtSwipeX = 0f
                                            liveDismissY = 0f
                                            liveQueuePull = 0f
                                            if (draggingSheetDown) {
                                                draggingSheetDown = false
                                                currentSheetMotion?.cancelSheetDrag()
                                            }
                                            scope.launch {
                                                artSwipeX.snapTo(dx)
                                                if (reduceAnimation) artSwipeX.snapTo(0f) else artSwipeX.animateTo(0f, spring())
                                            }
                                            if (currentSheetMotion == null) {
                                                scope.launch {
                                                    dismissOffsetY.snapTo(dy)
                                                    if (reduceAnimation) dismissOffsetY.snapTo(0f) else dismissOffsetY.animateTo(0f, spring())
                                                }
                                            }
                                            scope.launch {
                                                queuePullAnim.snapTo(qPull)
                                                if (reduceAnimation) queuePullAnim.snapTo(0f) else queuePullAnim.animateTo(0f, spring())
                                            }
                                        },
                                        onDrag = { change, dragAmount ->
                                            change.consume()
                                            accumX += dragAmount.x
                                            accumY += dragAmount.y
                                            velocityTracker.addPosition(change.uptimeMillis, Offset(accumX, accumY))
                                            if (lockedAxis == 0 && (abs(accumX) > 10f || abs(accumY) > 10f)) {
                                                lockedAxis = if (abs(accumX) > abs(accumY)) 1 else 2
                                            }
                                            if (lockedAxis == 1) {
                                                liveArtSwipeX = (liveArtSwipeX + dragAmount.x * 0.75f)
                                                    .coerceIn(-skipThresholdPx * 1.6f, skipThresholdPx * 1.6f)
                                            } else if (lockedAxis == 2) {
                                                val motion = currentSheetMotion
                                                if (accumY > 0f && liveQueuePull <= 0.01f) {
                                                    if (motion != null) {
                                                        if (!draggingSheetDown) {
                                                            draggingSheetDown = true
                                                            motion.beginSheetDrag()
                                                        }
                                                        motion.dragSheetBy(dragAmount.y)
                                                    } else {
                                                        liveDismissY = (liveDismissY + dragAmount.y).coerceAtLeast(0f)
                                                    }
                                                } else if (accumY < 0f && !draggingSheetDown && liveDismissY <= 1f) {
                                                    liveQueuePull = (-accumY / queuePullRangePx).coerceIn(0f, 1f)
                                                } else if (draggingSheetDown && motion != null) {
                                                    motion.dragSheetBy(dragAmount.y)
                                                }
                                            }
                                        },
                                    )
                                } finally {
                                    draggingArt = false
                                    liveArtSwipeX = 0f
                                    liveDismissY = 0f
                                    liveQueuePull = 0f
                                    if (draggingSheetDown) {
                                        currentSheetMotion?.cancelSheetDrag()
                                    }
                                }
                            }
                        }
                    },
                ),
        ) {
            AsyncImage(
                model = artworkRequest,
                contentDescription = song.title,
                contentScale = ContentScale.Crop,
                onSuccess = { state -> lastLoadedArtworkKey = state.result.memoryCacheKey },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 4. Adaptive Top Status-Bar Scrim + Dismiss Strip + Credits + Lower Deck (fade cleanly with sheet flight)
        Box(modifier = Modifier.fillMaxSize().then(chromeFadeModifier)) {
            NowPlayingTopHeader(
                song = song,
                playerState = playerState,
                activeTab = activeTab,
                topBandLuminance = topBandLuminance,
                statusTopPx = statusTopPx,
                topStripHeightDp = topStripHeightDp,
                topStripHeightPx = topStripHeightPx,
                collapseProgress = collapseProgress,
                dismissOffsetY = dismissOffsetY,
                dismissThresholdPx = dismissThresholdPx,
                reduceAnimation = reduceAnimation,
                onDismiss = onDismiss,
                onOpenSourceBrowse = onOpenSourceBrowse,
                onToggleQueueTab = {
                    activeTab = if (activeTab == NowPlayingTab.QUEUE) NowPlayingTab.ARTWORK else NowPlayingTab.QUEUE
                },
                sheetMotion = sheetMotion,
            )

            // 5. Shared Credits Row
            NowPlayingCreditsRow(
                song = song,
                isLiked = isLiked,
                activeTab = activeTab,
                lyricsPickingActive = lyricsPickingActive,
                reduceAnimation = reduceAnimation,
                lastSwipeDirection = lastSwipeDirection,
                expCreditsY = expCreditsY,
                collapsedThumbY = collapsedThumbY,
                collapsedThumbSize = COLLAPSED_THUMB_SIZE,
                collapsedInsetPx = with(density) { CREDITS_COLLAPSED_INSET.toPx() },
                collapseProgress = collapseProgress,
                artSwipeXProvider = currentArtSwipeX,
                onMeasuredHeight = { measuredCreditsHeightPx = it },
                onCollapseToArtwork = { activeTab = NowPlayingTab.ARTWORK },
                onDismiss = onDismiss,
                onGoToAlbum = onGoToAlbum,
                onGoToArtist = onGoToArtist,
                onToggleLike = onToggleLike,
                onLyricsPickingChange = onLyricsPickingChange,
                onOpenMoreActions = onOpenMoreActions,
            )

            // 6. Sliding Lower Player Deck
            NowPlayingLowerDeck(
                song = song,
                playerState = playerState,
                progressProvider = progressProvider,
                activeTab = activeTab,
                lyricsState = lyricsState,
                lyricsTranslationNotice = lyricsTranslationNotice,
                activeAudioOutput = activeAudioOutput,
                showVolumeSlider = showVolumeSlider,
                showRemainingTime = showRemainingTime,
                showLyricsPreviewStrip = showLyricsPreviewStrip,
                reduceAnimation = reduceAnimation,
                previewClock = previewClock,
                scrubbing = scrubbing,
                scrubValue = scrubValue,
                deckVisibilityAnim = deckVisibilityAnim,
                fullDeckPx = fullDeckPx,
                navBottomPx = navBottomPx,
                onMeasuredHeight = { h ->
                    if (activeTab == NowPlayingTab.ARTWORK) {
                        if (h > measuredDeckHeightPx) measuredDeckHeightPx = h
                    } else if (measuredSubviewDeckHeightPx <= 0f || h < measuredSubviewDeckHeightPx) {
                        measuredSubviewDeckHeightPx = h
                    }
                },
                onScrubChange = { next ->
                    scrubbing = true
                    scrubValue = next
                    lyricsDeckInteractionTick++
                },
                onScrubFinish = { seekMs ->
                    onSeekTo(seekMs)
                    scrubbing = false
                    lyricsDeckInteractionTick++
                },
                onScrubCancel = { scrubbing = false },
                onToggleRemainingTime = onToggleRemainingTime,
                onTogglePlayPause = onTogglePlayPause,
                onSkipPrevious = {
                    lastSwipeDirection = 1
                    onSkipPrevious()
                },
                onSkipNext = {
                    lastSwipeDirection = -1
                    onSkipNext()
                },
                onToggleShuffle = onToggleShuffle,
                onCycleRepeat = onCycleRepeat,
                onToggleAutoplay = onToggleAutoplay,
                onToggleLyricsTab = {
                    activeTab = if (activeTab == NowPlayingTab.LYRICS) NowPlayingTab.ARTWORK else NowPlayingTab.LYRICS
                },
                onToggleQueueTab = {
                    activeTab = if (activeTab == NowPlayingTab.QUEUE) NowPlayingTab.ARTWORK else NowPlayingTab.QUEUE
                },
                onOpenLyricsProviders = onOpenLyricsProviders,
                onOpenAudioOutput = onOpenAudioOutput,
                onDeckInteraction = { lyricsDeckInteractionTick++ },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
    }
}
