package com.music.musica.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.musica.R
import com.music.musica.core.model.Song
import com.music.musica.ui.components.AnimatedPlayingBars
import com.music.musica.ui.components.ArtworkImage
import com.music.musica.ui.components.ContinuousCornerShape
import com.music.musica.ui.components.ExplicitSongTitle
import com.music.musica.ui.components.LocalReduceAnimation
import com.music.musica.ui.haptics.LocalMusicaHaptics
import com.music.musica.ui.haptics.MusicaHaptic
import com.music.musica.ui.theme.MusicaAccentRed
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Interactive Queue Panel featuring:
 * - Section header with Clear upcoming button & Autoplay status
 * - Swipe-left-to-remove with red reveal and haptic confirmation
 * - Drag-handle vertical reordering with tactile haptic ticks on each slot swap
 * - 28dp top & bottom DstIn fading edges
 */
@Composable
fun QueuePanel(
    queue: List<Song>,
    currentIndex: Int,
    autoplayEnabled: Boolean,
    onSelectIndex: (Int) -> Unit,
    onMoveItem: (Int, Int) -> Unit,
    onRemoveItem: (Int) -> Unit,
    modifier: Modifier = Modifier,
    isPlaying: Boolean = true,
    onClearUpcoming: () -> Unit = {},
) {
    val hasUpcoming = currentIndex >= 0 && currentIndex < queue.lastIndex

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.player_queue),
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White,
                )
                Text(
                    text = if (autoplayEnabled) {
                        stringResource(R.string.player_autoplay_subtitle)
                    } else {
                        stringResource(R.string.player_autoplay_off_hint)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.66f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (hasUpcoming) {
                Spacer(Modifier.width(10.dp))
                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(percent = 50))
                        .clickable(role = Role.Button, onClick = onClearUpcoming),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(percent = 50))
                            .background(Color.White.copy(alpha = 0.16f))
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.action_clear),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                        )
                    }
                }
            }
        }

        val stableKeys = remember(queue) {
            val counts = HashMap<String, Int>(queue.size)
            queue.map { s ->
                val occ = counts.getOrDefault(s.videoId, 0)
                counts[s.videoId] = occ + 1
                "q_${s.videoId}_$occ"
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val edgePx = 24.dp.toPx().coerceAtMost(size.height * 0.18f)
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black),
                            startY = 0f,
                            endY = edgePx,
                        ),
                        size = Size(size.width, edgePx),
                        blendMode = BlendMode.DstIn,
                    )
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color.Black, Color.Transparent),
                            startY = size.height - edgePx,
                            endY = size.height,
                        ),
                        topLeft = Offset(0f, size.height - edgePx),
                        size = Size(size.width, edgePx),
                        blendMode = BlendMode.DstIn,
                    )
                },
            contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp),
        ) {
            itemsIndexed(
                items = queue,
                key = { idx, _ -> stableKeys[idx] },
            ) { index, song ->
                QueueSwipeDragRow(
                    song = song,
                    index = index,
                    totalCount = queue.size,
                    isCurrent = index == currentIndex,
                    isPlaying = isPlaying,
                    onClick = { onSelectIndex(index) },
                    onMove = { from, to -> onMoveItem(from, to) },
                    onRemove = { onRemoveItem(index) },
                )
            }
        }
    }
}

@Composable
private fun QueueSwipeDragRow(
    song: Song,
    index: Int,
    totalCount: Int,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onMove: (Int, Int) -> Unit,
    onRemove: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalMusicaHaptics.current
    val density = LocalDensity.current
    val reduceAnimation = LocalReduceAnimation.current
    val removeThresholdPx = with(density) { 88.dp.toPx() }
    val slotHeightPx = with(density) { 62.dp.toPx() }
    val moveUpLabel = stringResource(R.string.a11y_move_up)
    val moveDownLabel = stringResource(R.string.a11y_move_down)
    val removeLabel = stringResource(R.string.a11y_remove_from_queue)
    val rowShape = remember { ContinuousCornerShape(14.dp) }

    val settleSwipeX = remember { Animatable(0f) }
    var isSwiping by remember { mutableStateOf(false) }
    var liveSwipeX by remember { mutableFloatStateOf(0f) }
    var dragAccumY by remember { mutableFloatStateOf(0f) }
    var liveIdx by remember { mutableIntStateOf(index) }
    val currentIndex by androidx.compose.runtime.rememberUpdatedState(index)
    val currentTotalCount by androidx.compose.runtime.rememberUpdatedState(totalCount)
    val currentOnMove by androidx.compose.runtime.rememberUpdatedState(onMove)
    val currentOnRemove by androidx.compose.runtime.rememberUpdatedState(onRemove)
    val currentSwipeX: () -> Float = { if (isSwiping) liveSwipeX else settleSwipeX.value }

    val rowCustomActions = remember(index, totalCount, moveUpLabel, moveDownLabel, removeLabel) {
        buildList {
            if (index > 0) {
                add(
                    CustomAccessibilityAction(moveUpLabel) {
                        currentOnMove(currentIndex, currentIndex - 1)
                        true
                    },
                )
            }
            if (index < totalCount - 1) {
                add(
                    CustomAccessibilityAction(moveDownLabel) {
                        currentOnMove(currentIndex, currentIndex + 1)
                        true
                    },
                )
            }
            add(
                CustomAccessibilityAction(removeLabel) {
                    currentOnRemove()
                    true
                },
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 3.dp)
            .clip(rowShape)
            .pointerInput(reduceAnimation) {
                try {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            liveSwipeX = settleSwipeX.value
                            isSwiping = true
                        },
                        onDragEnd = {
                            val released = liveSwipeX
                            isSwiping = false
                            liveSwipeX = 0f
                            if (released <= -removeThresholdPx) {
                                haptics.play(MusicaHaptic.Slam)
                                scope.launch { settleSwipeX.snapTo(0f) }
                                currentOnRemove()
                            } else {
                                scope.launch {
                                    settleSwipeX.snapTo(released)
                                    if (reduceAnimation) {
                                        settleSwipeX.snapTo(0f)
                                    } else {
                                        settleSwipeX.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 420f))
                                    }
                                }
                            }
                        },
                        onDragCancel = {
                            val released = liveSwipeX
                            isSwiping = false
                            liveSwipeX = 0f
                            scope.launch {
                                settleSwipeX.snapTo(released)
                                if (reduceAnimation) settleSwipeX.snapTo(0f) else settleSwipeX.animateTo(0f, spring())
                            }
                        },
                        onHorizontalDrag = { _, dragAmount ->
                            liveSwipeX = (liveSwipeX + dragAmount).coerceIn(-removeThresholdPx * 1.4f, 0f)
                        },
                    )
                } finally {
                    isSwiping = false
                    liveSwipeX = 0f
                }
            },
    ) {
        // Draw-phase red swipe-to-remove backdrop (zero recomposition per drag pixel)
        Box(
            modifier = Modifier
                .matchParentSize()
                .drawBehind {
                    val sx = currentSwipeX()
                    if (sx < -1.5f) {
                        val p = (abs(sx) / removeThresholdPx).coerceIn(0f, 1f)
                        drawRect(MusicaAccentRed.copy(alpha = 0.35f + 0.55f * p))
                    }
                }
                .padding(end = 20.dp),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = stringResource(R.string.action_delete),
                tint = Color.White,
                modifier = Modifier
                    .size(22.dp)
                    .graphicsLayer {
                        val sx = currentSwipeX()
                        val p = if (sx < -1.5f) (abs(sx) / removeThresholdPx).coerceIn(0f, 1f) else 0f
                        alpha = if (p > 0.01f) 1f else 0f
                        val s = 0.8f + 0.25f * p
                        scaleX = s
                        scaleY = s
                    },
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { translationX = currentSwipeX() }
                .clip(rowShape)
                .background(
                    if (isCurrent) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.04f),
                )
                .semantics { customActions = rowCustomActions }
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(contentAlignment = Alignment.Center) {
                ArtworkImage(
                    url = song.thumbnailUrl,
                    contentDescription = null,
                    size = 46.dp,
                    cornerRadius = 8.dp,
                )
                if (isCurrent) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black.copy(alpha = 0.36f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        AnimatedPlayingBars(
                            isPlaying = isPlaying,
                            color = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                ExplicitSongTitle(
                    title = song.title,
                    isExplicit = song.isExplicit,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                    ),
                    color = Color.White,
                    badgeTint = Color.White.copy(alpha = 0.72f),
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = song.artistText,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.70f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Drag handle for vertical slot reordering (48dp hit target)
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .pointerInput(Unit) {
                        try {
                            detectVerticalDragGestures(
                                onDragStart = {
                                    dragAccumY = 0f
                                    liveIdx = currentIndex
                                    haptics.play(MusicaHaptic.Tick)
                                },
                                onDragEnd = { dragAccumY = 0f },
                                onDragCancel = { dragAccumY = 0f },
                                onVerticalDrag = { change, dragAmount ->
                                    change.consume()
                                    dragAccumY += dragAmount
                                    val count = currentTotalCount
                                    if (dragAccumY >= slotHeightPx && liveIdx < count - 1) {
                                        dragAccumY -= slotHeightPx
                                        val nextIdx = liveIdx + 1
                                        haptics.play(MusicaHaptic.Tick)
                                        currentOnMove(liveIdx, nextIdx)
                                        liveIdx = nextIdx
                                    } else if (dragAccumY <= -slotHeightPx && liveIdx > 0) {
                                        dragAccumY += slotHeightPx
                                        val prevIdx = liveIdx - 1
                                        haptics.play(MusicaHaptic.Tick)
                                        currentOnMove(liveIdx, prevIdx)
                                        liveIdx = prevIdx
                                    }
                                },
                            )
                        } finally {
                            dragAccumY = 0f
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DragHandle,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.56f),
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}
