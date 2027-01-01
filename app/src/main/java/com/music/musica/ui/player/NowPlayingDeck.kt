package com.music.musica.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import com.music.musica.R
import com.music.musica.core.model.RepeatMode
import com.music.musica.core.model.Song
import com.music.musica.core.model.UiState
import com.music.musica.data.lyrics.LyricsResult
import com.music.musica.playback.AudioOutputDevice
import com.music.musica.playback.PlaybackProgress
import com.music.musica.playback.PlayerUiState
import com.music.musica.ui.components.ExplicitBadge
import com.music.musica.ui.components.lightweightGlass
import com.music.musica.ui.haptics.LocalMusicaHaptics
import com.music.musica.ui.haptics.MusicaHaptic
import com.music.musica.ui.icons.MusicaIcons
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Tap-debounce windows matching BitChord's `PlayerControls`: prevents a quick double-tap
 * from racing an in-flight Shuffle reorder or AutoPlay teardown/fetch across the session boundary.
 */
private const val SHUFFLE_TAP_WINDOW_MS = 400L
private const val AUTOPLAY_TAP_WINDOW_MS = 700L

/**
 * Adaptive 8-step top status-bar scrim plus the interactive dismiss strip and
 * `"Playing from <source>"` caption.
 */
@Composable
internal fun NowPlayingTopHeader(
    song: Song,
    playerState: PlayerUiState,
    activeTab: NowPlayingTab,
    topBandLuminance: Float,
    statusTopPx: Float,
    topStripHeightDp: Dp,
    topStripHeightPx: Float,
    collapseProgress: () -> Float,
    dismissOffsetY: Animatable<Float, AnimationVector1D>,
    dismissThresholdPx: Float,
    reduceAnimation: Boolean,
    onDismiss: () -> Unit,
    onOpenSourceBrowse: ((String) -> Unit)?,
    onToggleQueueTab: () -> Unit,
    sheetMotion: PlayerSheetMotion? = null,
) {
    val density = LocalDensity.current
    val vibrancy = LocalPlayerVibrancy.current
    val scope = rememberCoroutineScope()
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentSheetMotion by rememberUpdatedState(sheetMotion)
    val currentCollapseProgress by rememberUpdatedState(collapseProgress)
    val isClosing = sheetMotion?.isClosing == true
    val showOriginCaption by remember { derivedStateOf { currentCollapseProgress() < 0.98f } }

    val scrimMaxAlpha by animateFloatAsState(
        targetValue = if (activeTab != NowPlayingTab.ARTWORK) {
            0.22f
        } else {
            (0.24f + topBandLuminance * 0.50f).coerceIn(0.24f, 0.70f)
        },
        animationSpec = tween(durationMillis = if (reduceAnimation) 0 else 360),
        label = "top_scrim_alpha",
    )
    val sourceLabel = playerState.playbackSourceLabel?.takeIf { it.isNotBlank() }
        ?: song.album?.name?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.player_source_queue)
    val sourceBrowseId = playerState.playbackSourceBrowseId ?: song.album?.browseId

    val scrimExtraDp = if (activeTab != NowPlayingTab.ARTWORK) 72.dp else 24.dp
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(with(density) { (statusTopPx + topStripHeightPx + scrimExtraDp.toPx()).toDp() })
            .background(
                Brush.verticalGradient(
                    colorStops = Array(8) { idx ->
                        val t = idx / 7f
                        t to Color.Black.copy(alpha = scrimMaxAlpha * (1f - smootherStepCurve(t)))
                    },
                ),
            ),
    )

    val collapsePlayerLabel = stringResource(R.string.a11y_collapse_player)
    val dismissFlingVelocityPx = with(density) { 900.dp.toPx() }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = with(density) { statusTopPx.toDp() })
            .height(topStripHeightDp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClickLabel = collapsePlayerLabel,
                onClick = onDismiss,
            )
            .semantics { contentDescription = collapsePlayerLabel }
            .then(
                if (isClosing) {
                    Modifier
                } else {
                    Modifier.pointerInput(reduceAnimation) {
                        val velocityTracker = VelocityTracker()
                        var trackedY = 0f
                        var localDragY = 0f
                        var activeSheetDrag = false
                        try {
                            detectVerticalDragGestures(
                                onDragStart = {
                                    velocityTracker.resetTracking()
                                    trackedY = 0f
                                    val motion = currentSheetMotion
                                    if (motion != null) {
                                        activeSheetDrag = true
                                        motion.beginSheetDrag()
                                    } else {
                                        activeSheetDrag = false
                                        localDragY = dismissOffsetY.value
                                    }
                                },
                                onDragEnd = {
                                    activeSheetDrag = false
                                    val vy = velocityTracker.calculateVelocity().y
                                    val motion = currentSheetMotion
                                    if (motion != null) {
                                        motion.endSheetDrag(vy, dismissThresholdPx)
                                    } else if (localDragY >= dismissThresholdPx || (localDragY > 24f && vy >= dismissFlingVelocityPx)) {
                                        currentOnDismiss()
                                    } else {
                                        scope.launch {
                                            if (reduceAnimation) {
                                                dismissOffsetY.snapTo(0f)
                                            } else {
                                                dismissOffsetY.animateTo(
                                                    0f,
                                                    initialVelocity = vy.coerceAtMost(0f),
                                                    animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
                                                )
                                            }
                                        }
                                    }
                                },
                                onDragCancel = {
                                    activeSheetDrag = false
                                    val motion = currentSheetMotion
                                    if (motion != null) {
                                        motion.cancelSheetDrag()
                                    } else {
                                        scope.launch {
                                            if (reduceAnimation) dismissOffsetY.snapTo(0f) else dismissOffsetY.animateTo(0f, spring())
                                        }
                                    }
                                },
                                onVerticalDrag = { change, dragAmount ->
                                    change.consume()
                                    trackedY += dragAmount
                                    velocityTracker.addPosition(change.uptimeMillis, Offset(0f, trackedY))
                                    val motion = currentSheetMotion
                                    if (motion != null) {
                                        motion.dragSheetBy(dragAmount)
                                    } else {
                                        localDragY = (localDragY + dragAmount).coerceAtLeast(0f)
                                        scope.launch { dismissOffsetY.snapTo(localDragY) }
                                    }
                                },
                            )
                        } finally {
                            if (activeSheetDrag) {
                                currentSheetMotion?.cancelSheetDrag()
                            }
                            if (currentSheetMotion == null) {
                                scope.launch { dismissOffsetY.snapTo(0f) }
                            }
                        }
                    }
                },
            ),
    ) {
        // Handle pill sits tightly 6.dp below the status bar above the origin caption,
        // then glides into the strip's vertical center as Lyrics or Queue takes over.
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset {
                    val collapsedY = ((topStripHeightDp - 5.dp) / 2f).coerceAtLeast(0.dp)
                    IntOffset(
                        x = 0,
                        y = lerp(6.dp, collapsedY, currentCollapseProgress()).roundToPx(),
                    )
                }
                .width(38.dp)
                .height(5.dp)
                .shadow(2.dp, RoundedCornerShape(3.dp), clip = false)
                .clip(RoundedCornerShape(3.dp))
                .additiveChrome(vibrancy)
                .background(vibrantChromeWhite(0.76f)),
        )

        if (showOriginCaption) {
            Text(
                text = stringResource(R.string.player_playing_from, sourceLabel),
                style = MaterialTheme.typography.labelSmall.copy(
                    shadow = Shadow(
                        color = Color.Black.copy(alpha = 0.55f),
                        offset = Offset(0f, 1f),
                        blurRadius = 4f,
                    ),
                ),
                color = Color.White.copy(alpha = if (vibrancy) 0.78f else 0.92f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .graphicsLayer { alpha = (1f - currentCollapseProgress()).coerceIn(0f, 1f) }
                    .additiveChrome(vibrancy)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                    ) {
                        if (!sourceBrowseId.isNullOrBlank() && onOpenSourceBrowse != null) {
                            onDismiss()
                            onOpenSourceBrowse(sourceBrowseId)
                        } else {
                            onToggleQueueTab()
                        }
                    }
                    .padding(start = 30.dp, end = 30.dp, bottom = 1.dp),
            )
        }
    }
}

/**
 * Sliding lower player deck: live lyrics strip, scrubber + timestamps, transport controls,
 * optional hardware volume slider, and the 3-slot bottom dock (Lyrics, Audio Output / Queue toggles,
 * Queue). Auto-hides smoothly in Lyrics mode when idle or scrolling down.
 */
@Composable
internal fun NowPlayingLowerDeck(
    song: Song,
    playerState: PlayerUiState,
    progressProvider: () -> PlaybackProgress,
    activeTab: NowPlayingTab,
    lyricsState: UiState<LyricsResult?>,
    lyricsTranslationNotice: String?,
    activeAudioOutput: AudioOutputDevice?,
    showVolumeSlider: Boolean,
    showRemainingTime: Boolean,
    showLyricsPreviewStrip: Boolean,
    reduceAnimation: Boolean,
    previewClock: MutableLongState,
    scrubbing: Boolean,
    scrubValue: Float,
    deckVisibilityAnim: Float,
    fullDeckPx: Float,
    navBottomPx: Float,
    onMeasuredHeight: (Float) -> Unit,
    onScrubChange: (Float) -> Unit,
    onScrubFinish: (Long) -> Unit,
    onScrubCancel: () -> Unit,
    onToggleRemainingTime: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleAutoplay: (Boolean) -> Unit,
    onToggleLyricsTab: () -> Unit,
    onToggleQueueTab: () -> Unit,
    onOpenLyricsProviders: () -> Unit,
    onOpenAudioOutput: () -> Unit,
    onDeckInteraction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val haptics = LocalMusicaHaptics.current
    val vibrancy = LocalPlayerVibrancy.current
    val isHighQuality = playerState.nerdStats.isHighQuality

    Column(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged {
                if (it.height > 0) {
                    onMeasuredHeight(it.height.toFloat())
                }
            }
            .graphicsLayer {
                val hidden = 1f - deckVisibilityAnim
                translationY = hidden * (fullDeckPx + 24.dp.toPx())
                alpha = (deckVisibilityAnim * 1.25f).coerceIn(0f, 1f)
            }
            .padding(horizontal = 26.dp)
            .padding(bottom = with(density) { navBottomPx.toDp() }),
    ) {
        CurrentLyricStrip(
            song = song,
            activeTab = activeTab,
            lyricsState = lyricsState,
            lyricsTranslationNotice = lyricsTranslationNotice,
            showPreviewStrip = showLyricsPreviewStrip,
            clock = previewClock,
            reduceAnimation = reduceAnimation,
            onOpenLyrics = onToggleLyricsTab,
            onOpenProviders = onOpenLyricsProviders,
        )

        NowPlayingScrubberSection(
            progressProvider = progressProvider,
            scrubbing = scrubbing,
            scrubValue = scrubValue,
            showRemainingTime = showRemainingTime,
            isHighQuality = isHighQuality,
            onScrubChange = onScrubChange,
            onScrubFinish = onScrubFinish,
            onScrubCancel = onScrubCancel,
            onToggleRemainingTime = {
                onDeckInteraction()
                onToggleRemainingTime()
            },
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SkipConveyorButton(
                isNext = false,
                contentDescription = stringResource(R.string.action_previous),
                reduceAnimation = reduceAnimation,
                onClick = {
                    haptics.play(MusicaHaptic.SkipPrevious)
                    onDeckInteraction()
                    onSkipPrevious()
                },
            )

            TactilePlayPauseButton(
                isPlaying = playerState.isPlaying,
                isBuffering = playerState.isBuffering,
                reduceAnimation = reduceAnimation,
                onClick = {
                    haptics.play(if (playerState.isPlaying) MusicaHaptic.Pause else MusicaHaptic.Resume)
                    onDeckInteraction()
                    onTogglePlayPause()
                },
            )

            SkipConveyorButton(
                isNext = true,
                contentDescription = stringResource(R.string.action_next),
                reduceAnimation = reduceAnimation,
                onClick = {
                    haptics.play(MusicaHaptic.SkipNext)
                    onDeckInteraction()
                    onSkipNext()
                },
            )
        }

        AnimatedVisibility(
            visible = showVolumeSlider && activeTab == NowPlayingTab.ARTWORK,
            enter = if (reduceAnimation) EnterTransition.None else fadeIn() + expandVertically(),
            exit = if (reduceAnimation) ExitTransition.None else fadeOut() + shrinkVertically(),
        ) {
            VolumeControlRow(
                tint = Color.White,
                modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
            )
        }

        Spacer(Modifier.height(6.dp))

        val outputLabel = activeAudioOutput?.name?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.player_this_phone)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp)
                .additiveChrome(vibrancy),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier.width(64.dp),
                contentAlignment = Alignment.TopCenter,
            ) {
                LyricsQuoteDockButton(
                    active = activeTab == NowPlayingTab.LYRICS,
                    contentDescription = stringResource(R.string.player_lyrics),
                    onClick = {
                        haptics.play(MusicaHaptic.Select)
                        onToggleLyricsTab()
                    },
                )
            }

            AnimatedContent(
                targetState = activeTab == NowPlayingTab.QUEUE,
                transitionSpec = {
                    if (reduceAnimation) {
                        fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                    } else {
                        fadeIn(tween(220)) togetherWith fadeOut(tween(180))
                    }
                },
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.TopCenter,
                label = "center_dock_morph",
            ) { queueMode ->
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    if (queueMode) {
                        val shuffleStateDesc = stringResource(
                            if (playerState.shuffleEnabled) {
                                R.string.notification_action_shuffle_on
                            } else {
                                R.string.notification_action_shuffle_off
                            },
                        )
                        val repeatStateDesc = when (playerState.repeatMode) {
                            RepeatMode.OFF -> stringResource(R.string.a11y_repeat_off)
                            RepeatMode.ALL -> stringResource(R.string.a11y_repeat_all)
                            RepeatMode.ONE -> stringResource(R.string.a11y_repeat_one)
                        }
                        val autoplayStateDesc = stringResource(
                            if (playerState.autoplayEnabled) {
                                R.string.a11y_autoplay_on
                            } else {
                                R.string.a11y_autoplay_off
                            },
                        )
                        Row(
                            modifier = Modifier
                                .lightweightGlass(RoundedCornerShape(percent = 50), onDarkBackdrop = true)
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CapsuleIconToggle(
                                icon = Icons.Rounded.Shuffle,
                                contentDescription = stringResource(R.string.action_shuffle),
                                active = playerState.shuffleEnabled,
                                stateDesc = shuffleStateDesc,
                                tapWindowMs = SHUFFLE_TAP_WINDOW_MS,
                                onClick = {
                                    haptics.play(if (playerState.shuffleEnabled) MusicaHaptic.ToggleOff else MusicaHaptic.ToggleOn)
                                    onToggleShuffle()
                                },
                            )
                            CapsuleIconToggle(
                                icon = if (playerState.repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                                contentDescription = stringResource(R.string.player_repeat),
                                active = playerState.repeatMode != RepeatMode.OFF,
                                stateDesc = repeatStateDesc,
                                onClick = {
                                    val repeatHaptic = when (playerState.repeatMode) {
                                        RepeatMode.OFF -> MusicaHaptic.ToggleOn
                                        RepeatMode.ONE -> MusicaHaptic.ToggleOff
                                        RepeatMode.ALL -> MusicaHaptic.Select
                                    }
                                    haptics.play(repeatHaptic)
                                    onCycleRepeat()
                                },
                            )
                            CapsuleIconToggle(
                                icon = Icons.Rounded.AllInclusive,
                                contentDescription = stringResource(R.string.player_autoplay),
                                active = playerState.autoplayEnabled,
                                stateDesc = autoplayStateDesc,
                                tapWindowMs = AUTOPLAY_TAP_WINDOW_MS,
                                onClick = {
                                    haptics.play(if (playerState.autoplayEnabled) MusicaHaptic.ToggleOff else MusicaHaptic.ToggleOn)
                                    onToggleAutoplay(!playerState.autoplayEnabled)
                                },
                            )
                        }
                    } else {
                        AudioOutputDockButton(
                            device = activeAudioOutput,
                            label = outputLabel,
                            onClick = {
                                haptics.play(MusicaHaptic.Tap)
                                onDeckInteraction()
                                onOpenAudioOutput()
                            },
                        )
                    }
                }
            }

            Box(
                modifier = Modifier.width(64.dp),
                contentAlignment = Alignment.TopCenter,
            ) {
                BottomDeckTileButton(
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    contentDescription = stringResource(R.string.player_queue),
                    active = activeTab == NowPlayingTab.QUEUE,
                    onClick = {
                        haptics.play(MusicaHaptic.Select)
                        onToggleQueueTab()
                    },
                )
            }
        }
    }
}

/**
 * Shared credits row gliding smoothly from below expanded artwork into the collapsed Lyrics/Queue
 * header alongside the frosted Star + More/Close buttons.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NowPlayingCreditsRow(
    song: Song,
    isLiked: Boolean,
    activeTab: NowPlayingTab,
    lyricsPickingActive: Boolean,
    reduceAnimation: Boolean,
    lastSwipeDirection: Int,
    expCreditsY: Float,
    collapsedThumbY: Float,
    collapsedThumbSize: Dp,
    collapsedInsetPx: Float,
    collapseProgress: () -> Float,
    artSwipeXProvider: () -> Float,
    onMeasuredHeight: (Float) -> Unit,
    onCollapseToArtwork: () -> Unit,
    onDismiss: () -> Unit,
    onGoToAlbum: ((String) -> Unit)?,
    onGoToArtist: ((String) -> Unit)?,
    onToggleLike: () -> Unit,
    onLyricsPickingChange: (Boolean) -> Unit,
    onOpenMoreActions: (Song) -> Unit,
) {
    val haptics = LocalMusicaHaptics.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .offset {
                val p = collapseProgress()
                val y = expCreditsY + (collapsedThumbY - expCreditsY) * p
                IntOffset(0, y.roundToInt())
            }
            .padding(horizontal = 26.dp)
            .heightIn(min = collapsedThumbSize)
            .onSizeChanged { onMeasuredHeight(it.height.toFloat()) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SongInfoTransition(
            trackKey = song.videoId,
            dragOffsetPx = { artSwipeXProvider() * (1f - collapseProgress()) },
            lastSwipeDirection = lastSwipeDirection,
            reduceAnimation = reduceAnimation,
            modifier = Modifier
                .weight(1f)
                .layout { measurable, constraints ->
                    val p = collapseProgress()
                    val startPad = (collapsedInsetPx * p).roundToInt()
                    val sc = (1f - 0.16f * p).coerceAtLeast(0.5f)
                    val maxW = ((constraints.maxWidth - startPad) / sc).roundToInt().coerceAtLeast(0)
                    val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = maxW))
                    layout(constraints.maxWidth, placeable.height) {
                        placeable.place(startPad, 0)
                    }
                }
                .graphicsLayer {
                    val p = collapseProgress()
                    val sc = 1f - 0.16f * p
                    scaleX = sc
                    scaleY = sc
                    transformOrigin = TransformOrigin(0f, 0.5f)
                }
                .then(
                    if (activeTab != NowPlayingTab.ARTWORK) {
                        Modifier.clickable(onClick = onCollapseToArtwork)
                    } else Modifier,
                ),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.let { mod ->
                        val albumId = song.album?.browseId
                        if (activeTab == NowPlayingTab.ARTWORK && albumId != null && onGoToAlbum != null) {
                            mod.clickable {
                                onDismiss()
                                onGoToAlbum(albumId)
                            }
                        } else mod
                    },
                ) {
                    if (song.isExplicit) {
                        ExplicitBadge(tint = Color.White.copy(alpha = 0.78f))
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = song.title,
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.3).sp,
                        ),
                        color = Color.White,
                        maxLines = 1,
                        overflow = if (reduceAnimation) TextOverflow.Ellipsis else TextOverflow.Clip,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (!reduceAnimation) {
                                    Modifier
                                        .fadingEndMarquee()
                                        .basicMarquee(
                                            iterations = Int.MAX_VALUE,
                                            initialDelayMillis = 3500,
                                            velocity = 28.dp,
                                        )
                                } else {
                                    Modifier
                                },
                            ),
                    )
                }
                Spacer(Modifier.height(2.dp))
                TappableArtistsLine(
                    song = song,
                    interactive = activeTab == NowPlayingTab.ARTWORK && onGoToArtist != null,
                    reduceAnimation = reduceAnimation,
                    onArtistClick = { artistId ->
                        onDismiss()
                        onGoToArtist?.invoke(artistId)
                    },
                )
            }
        }

        Spacer(Modifier.width(8.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
            GlassDiscButton(
                icon = if (isLiked) MusicaIcons.StarFilled else MusicaIcons.StarOutline,
                contentDescription = stringResource(if (isLiked) R.string.menu_unlike else R.string.menu_like),
                tint = Color.White,
                activeHighlight = isLiked,
                toggleableState = isLiked,
                onClick = {
                    haptics.play(if (isLiked) MusicaHaptic.ToggleOff else MusicaHaptic.ToggleOn)
                    onToggleLike()
                },
            )

            val rightIcon = if (lyricsPickingActive) Icons.Rounded.Close else MusicaIcons.MoreHoriz
            val rightDesc = stringResource(
                if (lyricsPickingActive) R.string.action_cancel else R.string.action_more,
            )
            GlassDiscButton(
                icon = rightIcon,
                contentDescription = rightDesc,
                tint = Color.White,
                activeHighlight = false,
                onClick = {
                    haptics.play(MusicaHaptic.Tap)
                    if (lyricsPickingActive) {
                        onLyricsPickingChange(false)
                    } else {
                        onOpenMoreActions(song)
                    }
                },
            )
        }
    }
}
