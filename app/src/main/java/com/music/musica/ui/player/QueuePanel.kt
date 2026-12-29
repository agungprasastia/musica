package com.music.musica.ui.player

import androidx.annotation.StringRes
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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private val QUEUE_ROW_MOTION = tween<IntOffset>(durationMillis = 200, easing = FastOutSlowInEasing)

internal data class QueueRowModel(
    val timelineIndex: Int,
    val item: QueueItem,
    val key: String,
)

internal data class SectionedQueue(
    val earlier: List<QueueRowModel> = emptyList(),
    val history: List<QueueRowModel> = emptyList(),
    val userQueue: List<QueueRowModel> = emptyList(),
    val context: List<QueueRowModel> = emptyList(),
    val autoplay: List<QueueRowModel> = emptyList(),
)

/**
 * Splits the queue around [currentIndex]. Entries before it are only
 * "Previously played" when they were actually played this session
 * ([QueueItem.playedInSession]); unplayed ones (e.g. tapping mid-playlist)
 * land in "Earlier in queue" instead of masquerading as history.
 */
internal fun splitQueueSections(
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

    val earlier = ArrayList<QueueRowModel>()
    val history = ArrayList<QueueRowModel>()
    for (i in 0 until currentIndex) {
        if (items[i].playedInSession) {
            history += row(i, "history")
        } else {
            earlier += row(i, "earlier")
        }
    }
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
        earlier = earlier,
        history = history,
        userQueue = userQueue,
        context = context,
        autoplay = autoplay,
    )
}

/**
 * Interactive three-tier Queue Panel matching BitChord's `InlineQueue`:
 * - Splits the live queue into `Earlier in queue` (unplayed entries before the current
 *   track), `Previously played` (entries actually played this session), `Next in queue`
 *   (`USER_QUEUE`, with Clear),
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

    // First upcoming slot sits below both past sections (header + rows each),
    // so the panel opens anchored on what's next with earlier/history above.
    val upcomingStartSlot = remember(sections.earlier.size, sections.history.size) {
        val earlierSlots = if (sections.earlier.isEmpty()) 0 else 1 + sections.earlier.size
        val historySlots = if (sections.history.isEmpty()) 0 else 1 + sections.history.size
        earlierSlots + historySlots
    }
    var hasScrolledOnce by remember { mutableStateOf(false) }
    var activeDraggingKey by remember { mutableStateOf<String?>(null) }
    val currentEntryKey = effectiveItems.getOrNull(currentIndex)?.entryId
    val currentEffectiveItems by rememberUpdatedState(effectiveItems)
    val currentOnSelectIndex by rememberUpdatedState(onSelectIndex)
    val currentOnMoveItem by rememberUpdatedState(onMoveItem)
    val currentOnRemoveItem by rememberUpdatedState(onRemoveItem)
    // Track in-flight removals by entryId so rapid swipes before IPC state refresh adjust
    // indices accurately and never remove the wrong track or double-remove the same entry.
    val queueScope = rememberCoroutineScope()
    var pendingRemovedEntryIds by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(effectiveItems) {
        if (pendingRemovedEntryIds.isNotEmpty()) {
            val liveIds = effectiveItems.mapTo(HashSet(effectiveItems.size)) { it.entryId }
            val stillPresent = pendingRemovedEntryIds.filterTo(HashSet()) { it in liveIds }
            if (stillPresent.size != pendingRemovedEntryIds.size) {
                pendingRemovedEntryIds = stillPresent
            }
        }
    }

    val selectByEntryId: (String) -> Unit = { entryId ->
        val idx = currentEffectiveItems.indexOfFirst { it.entryId == entryId }
        if (idx >= 0) currentOnSelectIndex(idx)
    }
    val moveByEntryIds: (String, String) -> Unit = { fromEntryId, toEntryId ->
        val items = currentEffectiveItems
        val fromIdx = items.indexOfFirst { it.entryId == fromEntryId }
        val toIdx = items.indexOfFirst { it.entryId == toEntryId }
        if (fromIdx >= 0 && toIdx >= 0 && fromIdx != toIdx) {
            currentOnMoveItem(fromIdx, toIdx)
        }
    }
    val removeByEntryId: (String) -> Unit = { entryId ->
        if (entryId !in pendingRemovedEntryIds) {
            val items = currentEffectiveItems
            val liveIdx = items.indexOfFirst { it.entryId == entryId }
            if (liveIdx >= 0) {
                var removedBefore = 0
                for (i in 0 until liveIdx) {
                    if (items[i].entryId in pendingRemovedEntryIds) removedBefore++
                }
                pendingRemovedEntryIds = pendingRemovedEntryIds + entryId
                queueScope.launch {
                    kotlinx.coroutines.delay(2_000L)
                    pendingRemovedEntryIds = pendingRemovedEntryIds - entryId
                }
                val adjustedIdx = (liveIdx - removedBefore).coerceAtLeast(0)
                currentOnRemoveItem(adjustedIdx)
            }
        }
    }
    // Key ONLY on currentEntryKey so deleting a "Previously played" history item (which shifts
    // currentIndex without changing the active song) never yanks the user away from history.
    LaunchedEffect(currentEntryKey) {
        if (currentEntryKey != null && activeDraggingKey == null) {
            if (hasScrolledOnce) {
                if (listState.firstVisibleItemIndex != upcomingStartSlot || listState.firstVisibleItemScrollOffset != 0) {
                    if (reduceAnimation) {
                        listState.scrollToItem(upcomingStartSlot)
                    } else {
                        listState.animateScrollToItem(upcomingStartSlot)
                    }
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
                .drawWithCache {
                    val edgePx = 24.dp.toPx().coerceAtMost(size.height * 0.18f)
                    val topBrush = Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black),
                        startY = 0f,
                        endY = edgePx,
                    )
                    val bottomBrush = Brush.verticalGradient(
                        colors = listOf(Color.Black, Color.Transparent),
                        startY = size.height - edgePx,
                        endY = size.height,
                    )
                    onDrawWithContent {
                        drawContent()
                        drawRect(
                            brush = topBrush,
                            size = Size(size.width, edgePx),
                            blendMode = BlendMode.DstIn,
                        )
                        drawRect(
                            brush = bottomBrush,
                            topLeft = Offset(0f, size.height - edgePx),
                            size = Size(size.width, edgePx),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                },
            contentPadding = PaddingValues(top = 4.dp, bottom = 28.dp),
        ) {
            if (sections.earlier.isNotEmpty()) {
                pastSection(
                    headerKey = "header-earlier",
                    titleRes = R.string.queue_earlier_in_queue,
                    rows = sections.earlier,
                    reduceAnimation = reduceAnimation,
                    onSelectByEntryId = selectByEntryId,
                    onMoveByEntryId = moveByEntryIds,
                    onRemoveByEntryId = removeByEntryId,
                )
            }

            if (sections.history.isNotEmpty()) {
                pastSection(
                    headerKey = "header-history",
                    titleRes = R.string.queue_previously_played,
                    rows = sections.history,
                    reduceAnimation = reduceAnimation,
                    onSelectByEntryId = selectByEntryId,
                    onMoveByEntryId = moveByEntryIds,
                    onRemoveByEntryId = removeByEntryId,
                )
            }

            if (sections.userQueue.isNotEmpty()) {
                item(key = "header-user-queue") {
                    QueueSectionHeading(
                        title = stringResource(R.string.queue_next_in_queue),
                        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                        trailing = {
                            Box(
                                modifier = Modifier
                                    .widthIn(min = 48.dp)
                                    .heightIn(min = 48.dp)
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
                    onSelectByEntryId = selectByEntryId,
                    onMoveByEntryId = moveByEntryIds,
                    onRemoveByEntryId = removeByEntryId,
                    onDragStateChange = { key, dragging ->
                        activeDraggingKey = if (dragging) key else if (activeDraggingKey == key) null else activeDraggingKey
                    },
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
                    onSelectByEntryId = selectByEntryId,
                    onMoveByEntryId = moveByEntryIds,
                    onRemoveByEntryId = removeByEntryId,
                    onDragStateChange = { key, dragging ->
                        activeDraggingKey = if (dragging) key else if (activeDraggingKey == key) null else activeDraggingKey
                    },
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
                        onSelectByEntryId = selectByEntryId,
                        onMoveByEntryId = moveByEntryIds,
                        onRemoveByEntryId = removeByEntryId,
                        onDragStateChange = { key, dragging ->
                            activeDraggingKey = if (dragging) key else if (activeDraggingKey == key) null else activeDraggingKey
                        },
                    )
                }
            }
        }
    }
}

private fun Modifier.queueRowMotion(
    itemScope: LazyItemScope,
    reduceAnimation: Boolean,
): Modifier = if (reduceAnimation) {
    this
} else {
    with(itemScope) {
        this@queueRowMotion.animateItem(
            fadeInSpec = tween(160),
            fadeOutSpec = null,
            placementSpec = QUEUE_ROW_MOTION,
        )
    }
}

/**
 * Non-draggable section for entries before the current track ("Earlier in
 * queue" / "Previously played"): tap to play, swipe to remove, no reordering.
 */
private fun LazyListScope.pastSection(
    headerKey: String,
    @StringRes titleRes: Int,
    rows: List<QueueRowModel>,
    reduceAnimation: Boolean,
    onSelectByEntryId: (String) -> Unit,
    onMoveByEntryId: (String, String) -> Unit,
    onRemoveByEntryId: (String) -> Unit,
) {
    item(key = headerKey) {
        QueueSectionHeading(
            title = stringResource(titleRes),
            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
        )
    }
    itemsIndexed(
        items = rows,
        key = { _, row -> row.key },
    ) { _, row ->
        QueueSwipeDragRow(
            row = row,
            sectionRows = rows,
            positionInSection = -1,
            draggable = false,
            onClick = { onSelectByEntryId(row.item.entryId) },
            onMoveByEntryId = onMoveByEntryId,
            onRemove = { onRemoveByEntryId(row.item.entryId) },
            modifier = Modifier.queueRowMotion(this, reduceAnimation),
        )
    }
}

private fun LazyListScope.sectionRows(
    rows: List<QueueRowModel>,
    reduceAnimation: Boolean,
    onSelectByEntryId: (String) -> Unit,
    onMoveByEntryId: (String, String) -> Unit,
    onRemoveByEntryId: (String) -> Unit,
    onDragStateChange: (String, Boolean) -> Unit,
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
            onClick = { onSelectByEntryId(row.item.entryId) },
            onMoveByEntryId = onMoveByEntryId,
            onRemove = { onRemoveByEntryId(row.item.entryId) },
            onDragStateChange = { dragging -> onDragStateChange(row.key, dragging) },
            modifier = Modifier.queueRowMotion(this, reduceAnimation),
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
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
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
                modifier = Modifier.semantics { heading() },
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
    onMoveByEntryId: (String, String) -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    onDragStateChange: (Boolean) -> Unit = {},
) {
    val song = row.item.song
    val entryId = row.item.entryId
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
    var rowWidthPx by remember { mutableFloatStateOf(0f) }
    var isSwiping by remember { mutableStateOf(false) }
    var pendingRemoval by remember { mutableStateOf(false) }
    var liveSwipeX by remember { mutableFloatStateOf(0f) }
    var isDraggingOrder by remember { mutableStateOf(false) }
    var dragAccumY by remember { mutableFloatStateOf(0f) }
    var awaitingTargetPos by remember { mutableStateOf<Int?>(null) }
    var awaitingFromPos by remember { mutableStateOf<Int?>(null) }
    var awaitingSinceNanos by remember { mutableLongStateOf(0L) }
    val currentSectionRows by rememberUpdatedState(sectionRows)
    val currentOnMoveByEntryId by rememberUpdatedState(onMoveByEntryId)
    val currentOnRemove by rememberUpdatedState(onRemove)
    val currentOnDragStateChange by rememberUpdatedState(onDragStateChange)
    val currentSwipeX: () -> Float = { if (isSwiping) liveSwipeX else settleSwipeX.value }

    // Clear awaitingTargetPos whenever the row lands at its target, shifts externally, or times out.
    LaunchedEffect(positionInSection, awaitingTargetPos) {
        val target = awaitingTargetPos ?: return@LaunchedEffect
        if (positionInSection == target || (awaitingFromPos != null && positionInSection != awaitingFromPos)) {
            awaitingTargetPos = null
            awaitingFromPos = null
        } else {
            delay(250L)
            if (awaitingTargetPos == target) {
                awaitingTargetPos = null
                awaitingFromPos = null
            }
        }
    }

    val rowCustomActions = remember(positionInSection, sectionRows.size, draggable, moveUpLabel, moveDownLabel, removeLabel) {
        buildList {
            if (draggable && positionInSection > 0) {
                add(
                    CustomAccessibilityAction(moveUpLabel) {
                        val rows = currentSectionRows
                        val pos = rows.indexOfFirst { it.item.entryId == entryId }
                        if (pos in 1 until rows.size) {
                            currentOnMoveByEntryId(rows[pos].item.entryId, rows[pos - 1].item.entryId)
                        }
                        true
                    },
                )
            }
            if (draggable && positionInSection in 0 until sectionRows.lastIndex) {
                add(
                    CustomAccessibilityAction(moveDownLabel) {
                        val rows = currentSectionRows
                        val pos = rows.indexOfFirst { it.item.entryId == entryId }
                        if (pos in 0 until rows.lastIndex) {
                            currentOnMoveByEntryId(rows[pos].item.entryId, rows[pos + 1].item.entryId)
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
            .zIndex(if (isDraggingOrder) 1f else 0f)
            .onSizeChanged { if (it.width > 0) rowWidthPx = it.width.toFloat() }
            .padding(horizontal = 14.dp, vertical = 2.dp)
            .clip(rowShape)
            .pointerInput(reduceAnimation) {
                try {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            if (pendingRemoval) return@detectHorizontalDragGestures
                            liveSwipeX = settleSwipeX.value
                            isSwiping = true
                        },
                        onDragEnd = {
                            if (!isSwiping) return@detectHorizontalDragGestures
                            val released = liveSwipeX
                            isSwiping = false
                            liveSwipeX = 0f
                            if (released <= -removeThresholdPx) {
                                pendingRemoval = true
                                haptics.play(MusicaHaptic.Slam)
                                val exitTarget = -maxOf(rowWidthPx, removeThresholdPx * 3f)
                                scope.launch {
                                    settleSwipeX.snapTo(released)
                                    if (reduceAnimation) {
                                        settleSwipeX.snapTo(exitTarget)
                                    } else {
                                        settleSwipeX.animateTo(exitTarget, tween(150, easing = FastOutSlowInEasing))
                                    }
                                    // Safety fallback: recover cleanly if IPC removal somehow failed
                                    delay(2_000L)
                                    pendingRemoval = false
                                    settleSwipeX.snapTo(0f)
                                }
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
                            if (!isSwiping) return@detectHorizontalDragGestures
                            val released = liveSwipeX
                            isSwiping = false
                            liveSwipeX = 0f
                            scope.launch {
                                settleSwipeX.snapTo(released)
                                if (reduceAnimation) settleSwipeX.snapTo(0f) else settleSwipeX.animateTo(0f, spring())
                            }
                        },
                        onHorizontalDrag = { _, dragAmount ->
                            if (!isSwiping || pendingRemoval) return@detectHorizontalDragGestures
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
                .graphicsLayer {
                    translationX = currentSwipeX()
                    if (isDraggingOrder) {
                        scaleX = 1.02f
                        scaleY = 1.02f
                    }
                }
                .clip(rowShape)
                .background(Color.White.copy(alpha = if (isDraggingOrder) 0.12f else 0.04f))
                .semantics { customActions = rowCustomActions }
                .clickable(enabled = !pendingRemoval, onClick = onClick)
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
                val draggedKey = row.key
                val draggedEntryId = row.item.entryId
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .pointerInput(draggedKey) {
                            try {
                                detectVerticalDragGestures(
                                    onDragStart = {
                                        dragAccumY = 0f
                                        awaitingTargetPos = null
                                        awaitingFromPos = null
                                        awaitingSinceNanos = 0L
                                        isDraggingOrder = true
                                        currentOnDragStateChange(true)
                                        haptics.play(MusicaHaptic.Tick)
                                    },
                                    onDragEnd = {
                                        dragAccumY = 0f
                                        awaitingTargetPos = null
                                        awaitingFromPos = null
                                        awaitingSinceNanos = 0L
                                        isDraggingOrder = false
                                        currentOnDragStateChange(false)
                                    },
                                    onDragCancel = {
                                        dragAccumY = 0f
                                        awaitingTargetPos = null
                                        awaitingFromPos = null
                                        awaitingSinceNanos = 0L
                                        isDraggingOrder = false
                                        currentOnDragStateChange(false)
                                    },
                                    onVerticalDrag = { change, dragAmount ->
                                        change.consume()
                                        dragAccumY += dragAmount
                                        val rows = currentSectionRows
                                        val actualPos = rows.indexOfFirst { it.item.entryId == draggedEntryId }
                                            .takeIf { it >= 0 }
                                            ?: rows.indexOfFirst { it.key == draggedKey }
                                        if (actualPos < 0) return@detectVerticalDragGestures
                                        // Wait briefly for previous async IPC swap to settle, but recover
                                        // immediately if indices shifted externally or 250ms elapsed.
                                        val pendingTarget = awaitingTargetPos
                                        if (pendingTarget != null) {
                                            val settled = actualPos == pendingTarget
                                            val shiftedExternally = awaitingFromPos != null && actualPos != awaitingFromPos
                                            val timedOut = (System.nanoTime() - awaitingSinceNanos) >= 250_000_000L
                                            if (!settled && !shiftedExternally && !timedOut) {
                                                return@detectVerticalDragGestures
                                            }
                                            awaitingTargetPos = null
                                            awaitingFromPos = null
                                        }
                                        if (dragAccumY >= slotHeightPx && actualPos in 0 until rows.lastIndex) {
                                            dragAccumY -= slotHeightPx
                                            val fromId = rows[actualPos].item.entryId
                                            val toId = rows[actualPos + 1].item.entryId
                                            awaitingFromPos = actualPos
                                            awaitingTargetPos = actualPos + 1
                                            awaitingSinceNanos = System.nanoTime()
                                            haptics.play(MusicaHaptic.Tick)
                                            currentOnMoveByEntryId(fromId, toId)
                                        } else if (dragAccumY <= -slotHeightPx && actualPos in 1 until rows.size) {
                                            dragAccumY += slotHeightPx
                                            val fromId = rows[actualPos].item.entryId
                                            val toId = rows[actualPos - 1].item.entryId
                                            awaitingFromPos = actualPos
                                            awaitingTargetPos = actualPos - 1
                                            awaitingSinceNanos = System.nanoTime()
                                            haptics.play(MusicaHaptic.Tick)
                                            currentOnMoveByEntryId(fromId, toId)
                                        }
                                    },
                                )
                            } finally {
                                dragAccumY = 0f
                                awaitingTargetPos = null
                                awaitingFromPos = null
                                awaitingSinceNanos = 0L
                                isDraggingOrder = false
                                currentOnDragStateChange(false)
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
