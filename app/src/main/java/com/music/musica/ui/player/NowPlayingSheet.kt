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
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import com.music.musica.R
import com.music.musica.core.model.PlayerTheme
import com.music.musica.core.model.Song
import com.music.musica.core.model.UiState
import com.music.musica.core.model.upsizeArtworkUrl
import com.music.musica.data.lyrics.LyricsResult
import com.music.musica.playback.AudioOutputDevice
import com.music.musica.playback.PlaybackProgress
import com.music.musica.playback.PlayerUiState
import com.music.musica.ui.components.ExplicitBadge
import com.music.musica.ui.components.PlayerBackdrop
import com.music.musica.ui.components.rememberArtworkTopBandLuminance
import com.music.musica.ui.components.thumbnailBorder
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

private const val COLLAPSE_DURATION_MS = 420
private const val LYRICS_DECK_IDLE_HIDE_MS = 5_000L
private val TOP_STRIP_HEIGHT = 96.dp
private val COLLAPSED_THUMB_SIZE = 54.dp
private val COLLAPSED_HEADER_GAP = 12.dp
private val CREDITS_COLLAPSED_INSET = COLLAPSED_THUMB_SIZE + COLLAPSED_HEADER_GAP

/**
 * Full-bleed editorial Now Playing sheet coordinating [PlayerBackdrop], shared-element artwork
 * collapse, [NowPlayingTopHeader], credits row, Lyrics/Queue subviews, and [NowPlayingLowerDeck].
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
) {
    val song = playerState.currentSong ?: return
    val palette = rememberArtworkPalette(
        imageUrl = song.thumbnailUrl,
        dark = true,
        reduceAnimation = reduceAnimation,
    )
    val topBandLuminance = rememberArtworkTopBandLuminance(song.thumbnailUrl)
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val platformContext = LocalPlatformContext.current
    val backdropLayer = rememberGraphicsLayer()

    var activeTab by remember { mutableStateOf(NowPlayingTab.ARTWORK) }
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

    val dismissThresholdPx = with(density) { 150.dp.toPx() }
    val skipThresholdPx = with(density) { 72.dp.toPx() }
    val queuePullRangePx = with(density) { 210.dp.toPx() }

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
                animationSpec = tween(durationMillis = COLLAPSE_DURATION_MS, easing = FastOutSlowInEasing),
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

    BackHandler {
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
        active = activeTab != NowPlayingTab.LYRICS && showLyricsPreviewStrip && syncedResult != null,
    )

    val showDeckInLyrics = activeTab != NowPlayingTab.LYRICS || (lyricsDeckVisible && !lyricsPickingActive)
    val deckVisibilityAnim by animateFloatAsState(
        targetValue = if (showDeckInLyrics) 1f else 0f,
        animationSpec = if (reduceAnimation) tween(0) else tween(320, easing = FastOutSlowInEasing),
        label = "sliding_deck_visibility",
    )

    val pauseBreathScale by animateFloatAsState(
        targetValue = if (playerState.isPlaying || reduceAnimation) 1f else 0.86f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow),
        label = "framed_art_pause_scale",
    )

    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnSkipNext by rememberUpdatedState(onSkipNext)
    val currentOnSkipPrevious by rememberUpdatedState(onSkipPrevious)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .offset { IntOffset(0, dismissOffsetY.value.roundToInt()) }
            .graphicsLayer {
                val cornerPx = ((dismissOffsetY.value / dismissThresholdPx).coerceIn(0f, 1f) * 32.dp.toPx())
                shape = RoundedCornerShape(topStart = cornerPx, topEnd = cornerPx)
                clip = cornerPx > 0.5f
            }
            .then(if (playerHazeState != null) Modifier.hazeSource(playerHazeState) else Modifier),
    ) {
        val screenW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val screenH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val fontScale = density.fontScale.coerceAtLeast(1f)
        val statusTopPx = WindowInsets.statusBars.getTop(density).toFloat()
        val navBottomPx = WindowInsets.navigationBars.getBottom(density).toFloat()
        val topStripHeightDp = maxOf(TOP_STRIP_HEIGHT, (48f + maxOf(48f, 24f * fontScale)).dp)
        val topStripHeightPx = with(density) { topStripHeightDp.toPx() }
        val horizontalPadPx = with(density) { 26.dp.toPx() }
        val collapsedThumbPx = with(density) { COLLAPSED_THUMB_SIZE.toPx() }
        val collapsedThumbX = horizontalPadPx
        val collapsedThumbY = statusTopPx + topStripHeightPx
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
            maxOf(collapseAnim.value, queuePullAnim.value).coerceIn(0f, 1f)
        }

        // 1. Seamless Backdrop
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    if (activeTab == NowPlayingTab.LYRICS && lyricsPickingActive) {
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
            derivedStateOf { activeTab == NowPlayingTab.ARTWORK && queuePullAnim.value > 0.02f }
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
                                runCatching { backdropLayer.toImageBitmap().asAndroidBitmap() }.getOrNull()
                            },
                        )
                    }
                    NowPlayingTab.QUEUE -> {
                        QueuePanel(
                            queue = playerState.queue,
                            currentIndex = playerState.currentIndex,
                            isPlaying = playerState.isPlaying,
                            autoplayEnabled = playerState.autoplayEnabled,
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

        // 3. Shared-Element Artwork
        val fullCoverUrl = remember(song.thumbnailUrl, fullBleedCoverArt) {
            upsizeArtworkUrl(song.thumbnailUrl, if (fullBleedCoverArt) 960 else 800)
        }
        val artworkRequest = remember(fullCoverUrl, lastLoadedArtworkKey, platformContext) {
            ImageRequest.Builder(platformContext)
                .data(fullCoverUrl)
                .apply {
                    lastLoadedArtworkKey?.let { placeholderMemoryCacheKey(it) }
                }
                .build()
        }

        Box(
            modifier = Modifier
                .layout { measurable, _ ->
                    val p = collapseProgress()
                    val w = (expArtW + (collapsedThumbPx - expArtW) * p).roundToInt().coerceAtLeast(1)
                    val h = (expArtH + (collapsedThumbPx - expArtH) * p).roundToInt().coerceAtLeast(1)
                    val x = (expArtX + (collapsedThumbX - expArtX) * p).roundToInt()
                    val y = (expArtY + (collapsedThumbY - expArtY) * p).roundToInt()
                    val placeable = measurable.measure(Constraints.fixed(w, h))
                    layout(w, h) {
                        placeable.place(x, y)
                    }
                }
                .graphicsLayer {
                    val p = collapseProgress()
                    val breath = if (!fullBleedCoverArt) {
                        pauseBreathScale + (1f - pauseBreathScale) * p
                    } else 1f
                    scaleX = breath
                    scaleY = breath
                    translationX = artSwipeX.value * (1f - p)
                    val cornerStart = if (fullBleedCoverArt) 0f else 12.dp.toPx()
                    val cornerEnd = 10.dp.toPx()
                    val radius = cornerStart + (cornerEnd - cornerStart) * p
                    shape = RoundedCornerShape(radius)
                    clip = radius > 0.5f || !fullBleedCoverArt || p > 0.01f
                    shadowElevation = if (!fullBleedCoverArt) {
                        ((if (playerState.isPlaying) 24.dp else 10.dp).toPx()) * (1f - p)
                    } else {
                        (10.dp.toPx()) * p
                    }
                }
                .then(
                    if (!fullBleedCoverArt) Modifier.thumbnailBorder(RoundedCornerShape(12.dp)) else Modifier,
                )
                .artworkBottomFade(
                    enabled = fullBleedCoverArt,
                    collapseProgress = collapseProgress,
                )
                .pointerInput(activeTab, reduceAnimation) {
                    if (activeTab != NowPlayingTab.ARTWORK) {
                        detectTapGestures(onTap = { activeTab = NowPlayingTab.ARTWORK })
                    } else {
                        var accumX = 0f
                        var accumY = 0f
                        var lockedAxis = 0
                        try {
                            detectDragGestures(
                                onDragStart = {
                                    accumX = 0f
                                    accumY = 0f
                                    lockedAxis = 0
                                },
                                onDragEnd = {
                                    val dx = artSwipeX.value
                                    val dy = dismissOffsetY.value
                                    val qPull = queuePullAnim.value
                                    var dismissed = false
                                    var openedQueue = false
                                    when {
                                        lockedAxis == 1 && abs(dx) >= skipThresholdPx -> {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            lastSwipeDirection = if (dx < 0f) -1 else 1
                                            if (dx < 0f) currentOnSkipNext() else currentOnSkipPrevious()
                                        }
                                        lockedAxis == 2 && dy >= dismissThresholdPx -> {
                                            dismissed = true
                                            currentOnDismiss()
                                        }
                                        lockedAxis == 2 && qPull >= 0.34f -> {
                                            openedQueue = true
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            activeTab = NowPlayingTab.QUEUE
                                        }
                                    }
                                    scope.launch {
                                        if (reduceAnimation) {
                                            artSwipeX.snapTo(0f)
                                        } else {
                                            artSwipeX.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 420f))
                                        }
                                    }
                                    if (!dismissed) {
                                        scope.launch {
                                            if (reduceAnimation) {
                                                dismissOffsetY.snapTo(0f)
                                            } else {
                                                dismissOffsetY.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 420f))
                                            }
                                        }
                                    }
                                    if (!openedQueue && activeTab == NowPlayingTab.ARTWORK) {
                                        scope.launch {
                                            if (reduceAnimation) {
                                                queuePullAnim.snapTo(0f)
                                            } else {
                                                queuePullAnim.animateTo(0f, spring(dampingRatio = 0.80f, stiffness = 380f))
                                            }
                                        }
                                    }
                                },
                                onDragCancel = {
                                    scope.launch {
                                        if (reduceAnimation) artSwipeX.snapTo(0f) else artSwipeX.animateTo(0f, spring())
                                    }
                                    scope.launch {
                                        if (reduceAnimation) dismissOffsetY.snapTo(0f) else dismissOffsetY.animateTo(0f, spring())
                                    }
                                    scope.launch {
                                        if (reduceAnimation) queuePullAnim.snapTo(0f) else queuePullAnim.animateTo(0f, spring())
                                    }
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    accumX += dragAmount.x
                                    accumY += dragAmount.y
                                    if (lockedAxis == 0 && (abs(accumX) > 10f || abs(accumY) > 10f)) {
                                        lockedAxis = if (abs(accumX) > abs(accumY)) 1 else 2
                                    }
                                    if (lockedAxis == 1) {
                                        val next = (artSwipeX.value + dragAmount.x * 0.75f)
                                            .coerceIn(-skipThresholdPx * 1.6f, skipThresholdPx * 1.6f)
                                        scope.launch { artSwipeX.snapTo(next) }
                                    } else if (lockedAxis == 2) {
                                        if (accumY > 0f && queuePullAnim.value <= 0.01f) {
                                            val nextY = (dismissOffsetY.value + dragAmount.y).coerceAtLeast(0f)
                                            scope.launch { dismissOffsetY.snapTo(nextY) }
                                        } else if (accumY < 0f && dismissOffsetY.value <= 1f) {
                                            val pull = (-accumY / queuePullRangePx).coerceIn(0f, 1f)
                                            scope.launch { queuePullAnim.snapTo(pull) }
                                        }
                                    }
                                },
                            )
                        } finally {
                            scope.launch { artSwipeX.snapTo(0f) }
                            scope.launch { dismissOffsetY.snapTo(0f) }
                            if (activeTab == NowPlayingTab.ARTWORK) {
                                scope.launch { queuePullAnim.snapTo(0f) }
                            }
                        }
                    }
                },
        ) {
            AsyncImage(
                model = artworkRequest,
                contentDescription = song.title,
                contentScale = ContentScale.Crop,
                onSuccess = { state -> lastLoadedArtworkKey = state.result.memoryCacheKey },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 4. Adaptive Top Status-Bar Scrim + Dismiss Strip
        NowPlayingTopHeader(
            song = song,
            playerState = playerState,
            activeTab = activeTab,
            topBandLuminance = topBandLuminance,
            statusTopPx = statusTopPx,
            topStripHeightDp = topStripHeightDp,
            topStripHeightPx = topStripHeightPx,
            dismissOffsetY = dismissOffsetY,
            dismissThresholdPx = dismissThresholdPx,
            reduceAnimation = reduceAnimation,
            onDismiss = onDismiss,
            onOpenSourceBrowse = onOpenSourceBrowse,
            onToggleQueueTab = {
                activeTab = if (activeTab == NowPlayingTab.QUEUE) NowPlayingTab.ARTWORK else NowPlayingTab.QUEUE
            },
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
            artSwipeXProvider = { artSwipeX.value },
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
