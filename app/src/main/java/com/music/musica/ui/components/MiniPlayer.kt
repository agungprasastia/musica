package com.music.musica.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.musica.R
import com.music.musica.playback.PlayerUiState
import com.music.musica.ui.components.backdrop.opticalLiquidGlass
import com.music.musica.ui.haptics.LocalMusicaHaptics
import com.music.musica.ui.haptics.MusicaHaptic
import com.music.musica.ui.player.LocalPlayerDock
import com.music.musica.ui.player.MiniPlayerPull
import com.music.musica.ui.player.PlayPauseMorphGlyph
import com.music.musica.ui.player.SkipConveyorButton
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Musica floating Liquid Glass capsule MiniPlayer:
 * - Sleek 50dp expanded capsule (48dp inline collapsed mode) with 32dp rounded artwork
 * - Crisp adaptive high-contrast title (13.5sp Bold) & artist (12sp) with smooth DstIn fade-out
 * - Apple-style Play/Pause (28dp) + double-triangle FastForward (26dp) transport controls
 * - Tactile 1.03x press scale response, horizontal swipe to skip Next/Prev, continuous upward
 *   drag into [MiniPlayerPull] with shared artwork flight via [LocalPlayerDock]
 */
@Composable
fun MiniPlayer(
    playerState: PlayerUiState,
    hazeState: HazeState,
    frostedGlassEnabled: Boolean,
    onExpand: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    modifier: Modifier = Modifier,
    onDarkBackdrop: Boolean = false,
    pullHandler: MiniPlayerPull? = null,
    inlineMode: Boolean = false,
) {
    val song = playerState.currentSong ?: return
    val shape = remember { RoundedCornerShape(percent = 50) }
    val scope = rememberCoroutineScope()
    val haptics = LocalMusicaHaptics.current
    val dock = LocalPlayerDock.current
    val density = LocalDensity.current
    val reduceAnimation = LocalReduceAnimation.current
    val skipThresholdPx = with(density) { 68.dp.toPx() }
    val expandThresholdPx = with(density) { 44.dp.toPx() }

    val dragOffsetX = remember { Animatable(0f) }
    val dragOffsetY = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf(false) }
    var liveDragX by remember { mutableFloatStateOf(0f) }
    var liveDragY by remember { mutableFloatStateOf(0f) }
    var reportedArtCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    DisposableEffect(dock) {
        onDispose {
            reportedArtCoords?.let { dock?.releaseMiniArt(it) }
        }
    }

    val currentOnSkipNext by rememberUpdatedState(onSkipNext)
    val currentOnSkipPrevious by rememberUpdatedState(onSkipPrevious)
    val currentOnExpand by rememberUpdatedState(onExpand)
    val currentPullHandler by rememberUpdatedState(pullHandler)

    val pressSource = remember { MutableInteractionSource() }
    val isPressed by pressSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed && !reduceAnimation) 1.03f else 1f,
        animationSpec = if (reduceAnimation) snap() else spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.72f),
        label = "mini_player_press",
    )

    val contentColor = when {
        onDarkBackdrop -> Color.White
        frostedGlassEnabled -> glassContentColor()
        else -> MaterialTheme.colorScheme.onSurface
    }
    val secondaryColor = contentColor.copy(alpha = 0.80f)
    val barMinHeight = if (inlineMode) 48.dp else 50.dp
    val artSize = if (inlineMode) 30.dp else 32.dp
    val artCorner = 6.dp
    val glyphSlot = 48.dp
    val playGlyphSize = if (inlineMode) 24.dp else 28.dp

    val titleStyle = MaterialTheme.typography.titleMedium.copy(
        fontSize = if (inlineMode) 13.sp else 13.5.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.15.sp,
    )
    val artistStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = 11.5.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.25.sp,
    )
    val expandLabel = stringResource(R.string.a11y_expand_player)

    Box(
        modifier = modifier
            .then(
                if (inlineMode) {
                    Modifier
                } else {
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = FLOATING_BAR_GUTTER)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .then(if (inlineMode) Modifier.fillMaxWidth() else Modifier.widthIn(max = FLOATING_BAR_MAX_WIDTH).fillMaxWidth())
                .heightIn(min = barMinHeight)
                .offset {
                    val x = if (dragging) liveDragX else dragOffsetX.value
                    val y = if (dragging) liveDragY else dragOffsetY.value
                    IntOffset(x.roundToInt(), y.roundToInt())
                }
                .graphicsLayer {
                    scaleX = pressScale
                    scaleY = pressScale
                }
                .then(
                    if (!frostedGlassEnabled) {
                        Modifier.shadow(
                            elevation = 12.dp,
                            shape = shape,
                            ambientColor = Color.Black.copy(alpha = 0.28f),
                            spotColor = Color.Black.copy(alpha = 0.28f),
                        )
                    } else {
                        Modifier
                    },
                )
                .opticalLiquidGlass(
                    shape = shape,
                    hazeState = hazeState,
                    enabled = frostedGlassEnabled,
                    onDarkBackdrop = onDarkBackdrop,
                    interactive = true,
                    interactionSource = pressSource,
                )
                .pointerInput(reduceAnimation) {
                    val velocityTracker = VelocityTracker()
                    var trackedX = 0f
                    var trackedY = 0f
                    var axisLocked = 0 // 0 = undecided, 1 = horizontal, 2 = vertical
                    var continuousPull = false
                    try {
                        detectDragGestures(
                            onDragStart = {
                                velocityTracker.resetTracking()
                                trackedX = 0f
                                trackedY = 0f
                                axisLocked = 0
                                continuousPull = false
                                liveDragX = dragOffsetX.value
                                liveDragY = dragOffsetY.value
                                dragging = true
                            },
                            onDragEnd = {
                                val dx = liveDragX
                                val dy = liveDragY
                                val velocity = velocityTracker.calculateVelocity()
                                dragging = false
                                liveDragX = 0f
                                liveDragY = 0f
                                if (continuousPull) {
                                    currentPullHandler?.release(velocity.y)
                                    continuousPull = false
                                } else if (axisLocked == 1 && abs(dx) >= skipThresholdPx) {
                                    val next = dx < 0f
                                    haptics.play(if (next) MusicaHaptic.SkipNext else MusicaHaptic.SkipPrevious)
                                    if (next) currentOnSkipNext() else currentOnSkipPrevious()
                                } else if (axisLocked == 2 && dy <= -expandThresholdPx) {
                                    haptics.play(MusicaHaptic.Expand)
                                    currentOnExpand()
                                }
                                scope.launch {
                                    dragOffsetX.snapTo(dx)
                                    if (reduceAnimation) {
                                        dragOffsetX.snapTo(0f)
                                    } else {
                                        dragOffsetX.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 420f))
                                    }
                                }
                                scope.launch {
                                    dragOffsetY.snapTo(dy)
                                    if (reduceAnimation) {
                                        dragOffsetY.snapTo(0f)
                                    } else {
                                        dragOffsetY.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 420f))
                                    }
                                }
                            },
                            onDragCancel = {
                                val dx = liveDragX
                                val dy = liveDragY
                                dragging = false
                                liveDragX = 0f
                                liveDragY = 0f
                                if (continuousPull) {
                                    currentPullHandler?.release(0f)
                                    continuousPull = false
                                }
                                scope.launch {
                                    dragOffsetX.snapTo(dx)
                                    if (reduceAnimation) dragOffsetX.snapTo(0f) else dragOffsetX.animateTo(0f, spring())
                                }
                                scope.launch {
                                    dragOffsetY.snapTo(dy)
                                    if (reduceAnimation) dragOffsetY.snapTo(0f) else dragOffsetY.animateTo(0f, spring())
                                }
                            },
                            onDrag = { change, dragAmount ->
                                trackedX += dragAmount.x
                                trackedY += dragAmount.y
                                velocityTracker.addPosition(change.uptimeMillis, androidx.compose.ui.geometry.Offset(trackedX, trackedY))
                                if (axisLocked == 0) {
                                    axisLocked = if (abs(dragAmount.x) > abs(dragAmount.y) * 1.15f) 1 else 2
                                }
                                change.consume()
                                if (axisLocked == 1) {
                                    liveDragX = (liveDragX + dragAmount.x * 0.65f)
                                        .coerceIn(-skipThresholdPx * 1.35f, skipThresholdPx * 1.35f)
                                } else {
                                    val pull = currentPullHandler
                                    if (pull != null && !reduceAnimation) {
                                        if (!continuousPull && dragAmount.y < 0f) {
                                            continuousPull = true
                                        }
                                        if (continuousPull) {
                                            pull.drag(dragAmount.y)
                                        }
                                    } else if (dragAmount.y < 0f || liveDragY < 0f) {
                                        liveDragY = (liveDragY + dragAmount.y * 0.55f)
                                            .coerceIn(-expandThresholdPx * 1.5f, 0f)
                                    }
                                }
                            },
                        )
                    } finally {
                        dragging = false
                        liveDragX = 0f
                        liveDragY = 0f
                        if (continuousPull) {
                            currentPullHandler?.release(0f)
                        }
                    }
                }
                .clickable(
                    interactionSource = pressSource,
                    indication = null,
                    onClickLabel = expandLabel,
                    onClick = onExpand,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = if (inlineMode) 10.dp else 14.dp,
                        end = if (inlineMode) 2.dp else 4.dp,
                        top = if (inlineMode) 2.dp else 4.dp,
                        bottom = if (inlineMode) 2.dp else 4.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ArtworkImage(
                    url = song.thumbnailUrl,
                    contentDescription = null,
                    size = artSize,
                    cornerRadius = artCorner,
                    modifier = Modifier
                        .onGloballyPositioned { coords ->
                            reportedArtCoords = coords
                            dock?.reportMiniArt(coords, artCorner)
                        }
                        .graphicsLayer {
                            alpha = if (dock?.coversMiniArt == true) 0f else 1f
                        },
                )
                Spacer(Modifier.width(if (inlineMode) 8.dp else 9.dp))
                Column(modifier = Modifier.weight(1f).fadingEndEdge(18.dp)) {
                    ExplicitSongTitle(
                        title = song.title,
                        isExplicit = song.isExplicit,
                        style = titleStyle,
                        color = contentColor,
                        badgeTint = secondaryColor,
                    )
                    Text(
                        text = song.artistText,
                        style = artistStyle,
                        color = secondaryColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                val playPauseLabel = stringResource(
                    if (playerState.isPlaying) R.string.action_pause else R.string.action_play,
                )
                Box(
                    modifier = Modifier
                        .size(glyphSlot)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClickLabel = playPauseLabel) {
                            haptics.play(if (playerState.isPlaying) MusicaHaptic.Pause else MusicaHaptic.Resume)
                            onTogglePlayPause()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (playerState.isBuffering) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = contentColor,
                        )
                    } else {
                        PlayPauseMorphGlyph(
                            isPlaying = playerState.isPlaying,
                            tint = contentColor,
                            contentDescription = playPauseLabel,
                            reduceAnimation = reduceAnimation,
                            enableBlurMorph = false,
                            modifier = Modifier.size(playGlyphSize),
                        )
                    }
                }

                if (!inlineMode) {
                    SkipConveyorButton(
                        isNext = true,
                        contentDescription = stringResource(R.string.action_next),
                        reduceAnimation = reduceAnimation,
                        onClick = {
                            haptics.play(MusicaHaptic.SkipNext)
                            onSkipNext()
                        },
                        iconSize = 26.dp,
                        hitSize = glyphSlot,
                        tint = contentColor,
                        showPressDisc = false,
                    )
                }
            }
        }
    }
}
