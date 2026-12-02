package com.music.musica.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.music.musica.R
import com.music.musica.core.model.QueueTier
import com.music.musica.core.model.RepeatMode
import com.music.musica.core.model.Song
import com.music.musica.playback.QueueItem
import com.music.musica.ui.components.ArtworkImage
import com.music.musica.ui.components.ContinuousCornerShape
import com.music.musica.ui.components.ExplicitSongTitle
import com.music.musica.ui.components.LocalReduceAnimation
import com.music.musica.ui.haptics.LocalMusicaHaptics
import com.music.musica.ui.haptics.MusicaHaptic
import com.music.musica.ui.theme.MusicaAccentRed
import kotlinx.coroutines.launch
import kotlin.math.abs

private val QUEUE_ROW_MOTION = tween<IntOffset>(durationMillis = 200, easing = FastOutSlowInEasing)

private data class QueueRowModel(
    val timelineIndex: Int,
    val item: QueueItem,
    val key: String,
)

private data class SectionedQueue(
    val history: List<QueueRowModel> = emptyList(),
    val userQueue: List<QueueRowModel> = emptyList(),
    val context: List<QueueRowModel> = emptyList(),
    val autoplay: List<QueueRowModel> = emptyList(),
)

private fun splitQueueSections(
    items: List<QueueItem>,
    currentIndex: Int,
): SectionedQueue {
    if (items.isEmpty() || currentIndex !in items.indices) return SectionedQueue()
    val seen = HashMap<String, Int>(items.size)
    val usedKeys = HashSet<String>(items.size)

    fun row(index: Int, prefix: String): QueueRowModel {
        val item = items[index]
        val occ = seen.getOrDefault(item.song.videoId, 0)
        seen[item.song.videoId] = occ + 1
        val base = "${prefix}_${item.entryId.ifBlank { "${item.song.videoId}#$occ" }}"
        var key = base
        var suffix = 1
        while (!usedKeys.add(key)) key = "${base}~${suffix++}"
        return QueueRowModel(timelineIndex = index, item = item, key = key)
    }

    val history = (0 until currentIndex).map { row(it, "history") }
    val userQueue = ArrayList<QueueRowModel>()
    val context = ArrayList<QueueRowModel>()
    val autoplay = ArrayList<QueueRowModel>()
    for (i in (currentIndex + 1) until items.size) {
        when (items[i].tier) {
            QueueTier.USER_QUEUE -> userQueue += row(i, "user")
            QueueTier.CONTEXT -> context += row(i, "context")
            QueueTier.AUTOPLAY -> autoplay += row(i, "autoplay")
        }
    }
    return SectionedQueue(
        history = history,
        userQueue = userQueue,
        context = context,
        autoplay = autoplay,
    )
}

/**
 * Interactive three-tier Queue Panel matching BitChord's `InlineQueue`:
 * - Splits the live queue into `Previously played`, `Next in queue` (`USER_QUEUE`, with Clear),
 *   `Next from: <source>` (`CONTEXT`), and `AutoPlay` (`AUTOPLAY`, with ∞ header & live status).
 * - Starts anchored at the first upcoming section while keeping history smoothly scrollable above.
 * - Swipe-left-to-remove with red reveal and haptic confirmation.
 * - Section-bounded drag-handle vertical reordering with tactile haptic ticks on each slot swap.
 * - 24dp top & bottom DstIn fading edges.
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
    queueItems: List<QueueItem> = emptyList(),
    isPlaying: Boolean = true,
    repeatMode: RepeatMode = RepeatMode.OFF,
    playbackSourceLabel: String? = null,
    onClearUpcoming: () -> Unit = {},
) {
    val effectiveItems = remember(queue, queueItems) {
        if (queueItems.size == queue.size && queueItems.isNotEmpty()) {
            queueItems
        } else {
            queue.mapIndexed { idx, song ->
                QueueItem(
                    song = song,
                    tier = QueueTier.CONTEXT,
                    entryId = "fallback_${song.videoId}_$idx",
                )
            }
        }
    }
    val sections = remember(effectiveItems, currentIndex) {
        splitQueueSections(effectiveItems, currentIndex)
    }
    val currentSong = effectiveItems.getOrNull(currentIndex)?.song
    val contextTitle = playbackSourceLabel?.takeIf { it.isNotBlank() }
        ?: currentSong?.album?.name?.takeIf { it.isNotBlank() }
    val showAutoplaySection = (autoplayEnabled && repeatMode != RepeatMode.ALL) || sections.autoplay.isNotEmpty()
    val reduceAnimation = LocalReduceAnimation.current
    val listState = rememberLazyListState()

    val upcomingStartSlot = remember(sections.history.size) {
        if (sections.history.isEmpty()) 0 else 1 + sections.history.size
    }
    var hasScrolledOnce by remember { mutableStateOf(false) }
    val currentEntryKey = effectiveItems.getOrNull(currentIndex)?.entryId
    LaunchedEffect(currentIndex, currentEntryKey) {
        if (currentIndex >= 0) {
            if (hasScrolledOnce) {
                if (listState.firstVisibleItemIndex != upcomingStartSlot || listState.firstVisibleItemScrollOffset != 0) {
                    listState.animateScrollToItem(upcomingStartSlot)
                }
            } else {
                listState.scrollToItem(upcomingStartSlot)
                hasScrolledOnce = true
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.player_queue),
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                modifier = Modifier.weight(1f),
            )
        }

        LazyColumn(
            state = listState,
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
            contentPadding = PaddingValues(top = 4.dp, bottom = 28.dp),
        ) {
            if (sections.history.isNotEmpty()) {
                item(key = "header-history") {
                    QueueSectionHeading(
                        title = stringResource(R.string.queue_previously_played),
                        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                    )
                }
                itemsIndexed(
                    items = sections.history,
                    key = { _, row -> row.key },
                ) { _, row ->
                    QueueSwipeDragRow(
                        row = row,
                        sectionRows = sections.history,
                        positionInSection = -1,
                        draggable = false,
                        onClick = { onSelectIndex(row.timelineIndex) },
                        onMove = onMoveItem,
                        onRemove = { onRemoveItem(row.timelineIndex) },
                        modifier = queueRowMotion(reduceAnimation),
                    )
                }
            }

            if (sections.userQueue.isNotEmpty()) {
                item(key = "header-user-queue") {
                    QueueSectionHeading(
                        title = stringResource(R.string.queue_next_in_queue),
                        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                        trailing = {
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 36.dp)
                                    .clip(RoundedCornerShape(percent = 50))
                                    .clickable(role = Role.Button, onClick = onClearUpcoming)
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = stringResource(R.string.action_clear),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Color.White.copy(alpha = 0.78f),
                                )
                            }
                        },
                    )
                }
                sectionRows(
                    rows = sections.userQueue,
                    reduceAnimation = reduceAnimation,
                    onSelectIndex = onSelectIndex,
                    onMoveItem = onMoveItem,
                    onRemoveItem = onRemoveItem,
                )
            }

            if (sections.context.isNotEmpty()) {
                item(key = "header-context") {
                    QueueSectionHeading(
                        title = if (contextTitle != null) {
                            stringResource(R.string.queue_next_from, contextTitle)
                        } else {
                            stringResource(R.string.player_queue)
                        },
                        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                    )
                }
                sectionRows(
                    rows = sections.context,
                    reduceAnimation = reduceAnimation,
                    onSelectIndex = onSelectIndex,
                    onMoveItem = onMoveItem,
                    onRemoveItem = onRemoveItem,
                )
            }

            if (showAutoplaySection) {
                item(key = "header-autoplay") {
                    AutoplaySectionHeading(
                        hasTracks = sections.autoplay.isNotEmpty(),
                        modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
                    )
                }
                if (sections.autoplay.isNotEmpty()) {
                    sectionRows(
                        rows = sections.autoplay,
                        reduceAnimation = reduceAnimation,
                        onSelectIndex = onSelectIndex,
                        onMoveItem = onMoveItem,
                        onRemoveItem = onRemoveItem,
                    )
                }
            }
        }
    }
}

private fun LazyItemScope.queueRowMotion(reduceAnimation: Boolean): Modifier =
    if (reduceAnimation) {
        Modifier
    } else {
        Modifier.animateItem(
            fadeInSpec = tween(160),
            fadeOutSpec = null,
            placementSpec = QUEUE_ROW_MOTION,
        )
    }

private fun LazyListScope.sectionRows(
    rows: List<QueueRowModel>,
    reduceAnimation: Boolean,
    onSelectIndex: (Int) -> Unit,
    onMoveItem: (Int, Int) -> Unit,
    onRemoveItem: (Int) -> Unit,
) {
    itemsIndexed(
        items = rows,
        key = { _, row -> row.key },
    ) { posInSection, row ->
        QueueSwipeDragRow(
            row = row,
            sectionRows = rows,
            positionInSection = posInSection,
            draggable = rows.size > 1,
            onClick = { onSelectIndex(row.timelineIndex) },
            onMove = onMoveItem,
            onRemove = { onRemoveItem(row.timelineIndex) },
            modifier = queueRowMotion(reduceAnimation),
        )
    }
}

@Composable
private fun QueueSectionHeading(
    title: String,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = Color.White.copy(alpha = 0.78f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        trailing()
    }
}

@Composable
private fun AutoplaySectionHeading(
    hasTracks: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.AllInclusive,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.78f),
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.player_autoplay),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
            )
            Text(
                text = stringResource(
                    if (hasTracks) R.string.queue_autoplay_active_desc else R.string.queue_autoplay_empty_desc,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.58f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun QueueSwipeDragRow(
    row: QueueRowModel,
    sectionRows: List<QueueRowModel>,
    positionInSection: Int,
    draggable: Boolean,
    onClick: () -> Unit,
    onMove: (Int, Int) -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val song = row.item.song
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
    var livePosInSection by remember { mutableIntStateOf(positionInSection) }
    val currentSectionRows by rememberUpdatedState(sectionRows)
    val currentPosInSection by rememberUpdatedState(positionInSection)
    val currentOnMove by rememberUpdatedState(onMove)
    val currentOnRemove by rememberUpdatedState(onRemove)
    val currentSwipeX: () -> Float = { if (isSwiping) liveSwipeX else settleSwipeX.value }

    val rowCustomActions = remember(positionInSection, sectionRows.size, draggable, moveUpLabel, moveDownLabel, removeLabel) {
        buildList {
            if (draggable && positionInSection > 0) {
                add(
                    CustomAccessibilityAction(moveUpLabel) {
                        val rows = currentSectionRows
                        val pos = currentPosInSection
                        if (pos in 1 until rows.size) {
                            currentOnMove(rows[pos].timelineIndex, rows[pos - 1].timelineIndex)
                        }
                        true
                    },
                )
            }
            if (draggable && positionInSection in 0 until sectionRows.lastIndex) {
                add(
                    CustomAccessibilityAction(moveDownLabel) {
                        val rows = currentSectionRows
                        val pos = currentPosInSection
                        if (pos in 0 until rows.lastIndex) {
                            currentOnMove(rows[pos].timelineIndex, rows[pos + 1].timelineIndex)
                        }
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
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 2.dp)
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
                .background(Color.White.copy(alpha = 0.04f))
                .semantics { customActions = rowCustomActions }
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ArtworkImage(
                url = song.thumbnailUrl,
                contentDescription = null,
                size = 44.dp,
                cornerRadius = 8.dp,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                ExplicitSongTitle(
                    title = song.title,
                    isExplicit = song.isExplicit,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold,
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

            if (draggable) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .pointerInput(Unit) {
                            try {
                                detectVerticalDragGestures(
                                    onDragStart = {
                                        dragAccumY = 0f
                                        livePosInSection = currentPosInSection
                                        haptics.play(MusicaHaptic.Tick)
                                    },
                                    onDragEnd = { dragAccumY = 0f },
                                    onDragCancel = { dragAccumY = 0f },
                                    onVerticalDrag = { change, dragAmount ->
                                        change.consume()
                                        dragAccumY += dragAmount
                                        val rows = currentSectionRows
                                        if (dragAccumY >= slotHeightPx && livePosInSection in 0 until rows.lastIndex) {
                                            dragAccumY -= slotHeightPx
                                            val fromTimeline = rows[livePosInSection].timelineIndex
                                            val toTimeline = rows[livePosInSection + 1].timelineIndex
                                            haptics.play(MusicaHaptic.Tick)
                                            currentOnMove(fromTimeline, toTimeline)
                                            livePosInSection += 1
                                        } else if (dragAccumY <= -slotHeightPx && livePosInSection in 1 until rows.size) {
                                            dragAccumY += slotHeightPx
                                            val fromTimeline = rows[livePosInSection].timelineIndex
                                            val toTimeline = rows[livePosInSection - 1].timelineIndex
                                            haptics.play(MusicaHaptic.Tick)
                                            currentOnMove(fromTimeline, toTimeline)
                                            livePosInSection -= 1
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
}
