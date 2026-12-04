package com.music.musica.ui.player

import android.graphics.Bitmap
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.musica.R
import com.music.musica.core.model.LyricsSourceId
import com.music.musica.core.model.Song
import com.music.musica.core.model.UiState
import com.music.musica.data.lyrics.LyricAlignment
import com.music.musica.data.lyrics.LyricLine
import com.music.musica.data.lyrics.LyricsDisplayMode
import com.music.musica.data.lyrics.LyricsProviderStatus
import com.music.musica.data.lyrics.LyricsResult
import com.music.musica.data.lyrics.SyncedLyricsParser
import com.music.musica.playback.PlaybackProgress
import com.music.musica.ui.components.LyricsSkeleton
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val LYRIC_SETTLE_MS = 400
private const val SCROLL_LEAD_MIN_MS = 350L
private const val SCROLL_LEAD_MAX_MS = 500L
private const val STAGGER_STEPS = 3
private const val STAGGER_FRACTION = 0.06f
internal const val BROWSING_RESUME_VISIBLE_MS = 600L
internal const val BROWSING_RESUME_AWAY_MS = 5_000L
private const val PARTICLE_DURATION_MS = 540

/**
 * Waits to resume automatic lyric following after manual scrolling:
 * - While the active line is off-screen, holds a fixed [awayDelayMs] deadline that is NOT reset
 *   when the active lyric line advances.
 * - Whenever the active line becomes visible in the viewport, schedules a faster [visibleDelayMs]
 *   snap-back and completes as soon as either timer fires.
 */
internal suspend fun awaitLyricAutoResume(
    focusVisibleFlow: Flow<Boolean>,
    visibleDelayMs: Long = BROWSING_RESUME_VISIBLE_MS,
    awayDelayMs: Long = BROWSING_RESUME_AWAY_MS,
    onResume: () -> Unit,
) = coroutineScope {
    val resumed = CompletableDeferred<Unit>()
    val trigger = {
        if (resumed.complete(Unit)) {
            onResume()
        }
    }
    val awayJob = launch {
        delay(awayDelayMs)
        trigger()
    }
    val visibleJob = launch {
        var snapJob: Job? = null
        focusVisibleFlow.distinctUntilChanged().collect { visible ->
            snapJob?.cancel()
            snapJob = if (visible) {
                launch {
                    delay(visibleDelayMs)
                    trigger()
                }
            } else {
                null
            }
        }
    }
    try {
        resumed.await()
    } finally {
        awayJob.cancel()
        visibleJob.cancel()
    }
}

private class HandoverRun(
    var focusIndex: Int = -1,
    var deltaPx: Float = 0f,
    var durationMs: Long = LYRIC_SETTLE_MS.toLong(),
)

/**
 * Zero-allocation active row bitmask: packs `(latestIndex << 8) | overlapMask` where bit `k`
 * (`k in 0..6`) indicates whether `latestIndex - k` is currently active. Returns `-1L` if none.
 */
private fun computeActiveRowMask(lines: List<LyricLine>, effectivePosMs: Long): Long {
    if (lines.isEmpty()) return -1L
    val latest = SyncedLyricsParser.activeLineIndex(lines, effectivePosMs, offsetMs = 0L)
    if (latest < 0) return -1L
    var mask = 1L
    val scanStart = (latest - 6).coerceAtLeast(0)
    for (i in scanStart until latest) {
        val line = lines[i]
        if (!line.isGap && line.hasKnownEnd && line.startMs <= effectivePosMs && effectivePosMs < line.effectiveEndMs) {
            mask = mask or (1L shl (latest - i))
        }
    }
    return (latest.toLong() shl 8) or mask
}

private fun isRowActiveInMask(packedMask: Long, index: Int): Boolean {
    if (packedMask < 0L) return false
    val latest = (packedMask ushr 8).toInt()
    val delta = latest - index
    if (delta !in 0..6) return false
    return ((packedMask ushr delta) and 1L) != 0L
}

private fun earliestActiveRowInMask(packedMask: Long): Int {
    if (packedMask < 0L) return -1
    val latest = (packedMask ushr 8).toInt()
    val bits = (packedMask and 0x7FL).toInt()
    for (delta in 6 downTo 0) {
        if (((bits ushr delta) and 1) != 0) return latest - delta
    }
    return latest
}

private fun firstActiveLyricRow(lines: List<LyricLine>, effectivePosMs: Long): Int {
    if (lines.isEmpty()) return -1
    val latest = SyncedLyricsParser.activeLineIndex(lines, effectivePosMs, offsetMs = 0L)
    if (latest < 0) return -1
    val scanStart = (latest - 6).coerceAtLeast(0)
    for (i in scanStart until latest) {
        val line = lines[i]
        if (!line.isGap && line.hasKnownEnd && line.startMs <= effectivePosMs && effectivePosMs < line.effectiveEndMs) {
            return i
        }
    }
    return latest
}

/**
 * 60fps synced lyrics list coordinating [rememberLyricClock], look-ahead scrolling, handover
 * stagger, [ProLyricLineRow], [InstrumentalAccordionDots], multi-line quote picking, and inline
 * romanize/translate controls.
 */
@Composable
fun SyncedLyricsPanel(
    song: Song?,
    lyricsState: UiState<LyricsResult?>,
    progressProvider: () -> PlaybackProgress,
    isPlaying: Boolean,
    playbackSpeed: Float,
    reduceAnimation: Boolean,
    providerStatuses: Map<LyricsSourceId, LyricsProviderStatus>,
    providerOrder: List<LyricsSourceId>,
    displayMode: LyricsDisplayMode,
    subLyricsLines: List<LyricLine>?,
    translationLoading: Boolean,
    translationNotice: String?,
    showLyricsCardLogo: Boolean,
    onSeekTo: (Long) -> Unit,
    onChangeOffset: (Long) -> Unit,
    onSelectProvider: (LyricsSourceId) -> Unit,
    onToggleRomanize: () -> Unit,
    onToggleTranslate: () -> Unit,
    onSetShowLyricsCardLogo: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    blurUnfocusedLyrics: Boolean = true,
    showInlineControls: Boolean = true,
    showInlineChips: Boolean = true,
    externalPickingActive: Boolean? = null,
    onPickingActiveChange: ((Boolean) -> Unit)? = null,
    captureBackdropBitmap: (suspend () -> Bitmap?)? = null,
    onRequestOpenProviderSheet: (() -> Unit)? = null,
    onRequestOpenOffsetSheet: (() -> Unit)? = null,
    onRequestOpenShareSheet: ((Song, List<LyricsShareLine>, Bitmap?) -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val view = LocalView.current

    DisposableEffect(view) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }

    var showOffsetSheet by remember { mutableStateOf(false) }
    var showProviderSheet by remember { mutableStateOf(false) }

    var internalPicking by remember(song?.videoId) { mutableStateOf(false) }
    val picking = externalPickingActive ?: internalPicking
    fun setPicking(active: Boolean) {
        internalPicking = active
        onPickingActiveChange?.invoke(active)
    }

    var selectedLineIndices by remember(song?.videoId) { mutableStateOf(emptySet<Int>()) }
    var sharePickedLines by remember { mutableStateOf<List<LyricsShareLine>?>(null) }
    var capturedBackdrop by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(picking) {
        if (!picking) selectedLineIndices = emptySet()
    }

    val lyricsData = (lyricsState as? UiState.Success)?.data
    val syncedResult = lyricsData?.takeIf { it.isSynced && it.lines.isNotEmpty() }

    val lyricClock = rememberLyricClock(
        trackKey = song?.videoId,
        progressProvider = progressProvider,
        offsetMs = lyricsData?.offsetMs ?: 0L,
        isPlaying = isPlaying,
        playbackSpeed = playbackSpeed,
        active = syncedResult != null && syncedResult.isWordSynced && !reduceAnimation,
        minFrameIntervalNanos = 14_000_000L,
    )

    val subReveal = remember { Animatable(0f) }
    val particleProgress = remember { Animatable(1f) }
    var renderedSubLines by remember(song?.videoId) { mutableStateOf<List<LyricLine>?>(null) }

    LaunchedEffect(displayMode, subLyricsLines) {
        if (displayMode == LyricsDisplayMode.ORIGINAL || subLyricsLines.isNullOrEmpty()) {
            subReveal.animateTo(
                0f,
                tween(durationMillis = if (reduceAnimation) 0 else 260, easing = FastOutSlowInEasing),
            )
            renderedSubLines = null
        } else {
            if (renderedSubLines != null && renderedSubLines !== subLyricsLines && !reduceAnimation) {
                subReveal.animateTo(0f, tween(durationMillis = 200, easing = FastOutSlowInEasing))
            }
            renderedSubLines = subLyricsLines
            if (reduceAnimation) {
                subReveal.snapTo(1f)
                particleProgress.snapTo(1f)
            } else {
                particleProgress.snapTo(0f)
                subReveal.animateTo(1f, tween(durationMillis = 460, easing = LYRIC_EASING))
            }
        }
    }

    LaunchedEffect(renderedSubLines, reduceAnimation) {
        if (renderedSubLines != null && !reduceAnimation) {
            particleProgress.snapTo(0f)
            particleProgress.animateTo(1f, tween(durationMillis = PARTICLE_DURATION_MS, easing = LinearEasing))
        }
    }

    val needsLocalHaze = onRequestOpenProviderSheet == null ||
        onRequestOpenOffsetSheet == null ||
        onRequestOpenShareSheet == null
    val lyricsHazeState = if (needsLocalHaze) rememberHazeState() else null

    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (lyricsHazeState != null) Modifier.hazeSource(lyricsHazeState) else Modifier),
        ) {
            when (lyricsState) {
                is UiState.Loading -> {
                    LyricsSkeleton(reduceAnimation = reduceAnimation)
                }

                is UiState.Error -> {
                    LyricsErrorNotice(
                        message = lyricsState.message,
                        onRetry = onRetry,
                        onOpenProviders = {
                            if (onRequestOpenProviderSheet != null) onRequestOpenProviderSheet() else showProviderSheet = true
                        },
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                is UiState.Success -> {
                    val result = lyricsState.data
                    if (result == null || result.lines.isEmpty()) {
                        EmptyLyricsNotice(
                            onOpenProviders = {
                                if (onRequestOpenProviderSheet != null) onRequestOpenProviderSheet() else showProviderSheet = true
                            },
                            modifier = Modifier.align(Alignment.Center),
                        )
                    } else {
                        val lines = result.lines
                        val isSynced = result.isSynced
                        val hasDuet = remember(lines) { lines.any { it.alignment == LyricAlignment.END } }
                        val listState = rememberLazyListState()
                        val density = LocalDensity.current

                        var browsingByDrag by remember(song?.videoId) { mutableStateOf(false) }
                        val browsing = browsingByDrag || picking

                        LaunchedEffect(listState) {
                            listState.interactionSource.interactions.collect { interaction ->
                                if (interaction is DragInteraction.Start) {
                                    browsingByDrag = true
                                }
                            }
                        }

                        val activeRowMask by remember(lines, isSynced) {
                            derivedStateOf(structuralEqualityPolicy()) {
                                if (!isSynced) -1L
                                else computeActiveRowMask(lines, lyricClock.longValue)
                            }
                        }
                        val scrollLine by remember(lines, isSynced) {
                            derivedStateOf(structuralEqualityPolicy()) {
                                earliestActiveRowInMask(activeRowMask)
                            }
                        }
                        val scrollLeadMs by remember(lines, isSynced) {
                            derivedStateOf(structuralEqualityPolicy()) {
                                val curIdx = scrollLine
                                if (!isSynced || curIdx !in lines.indices) return@derivedStateOf SCROLL_LEAD_MAX_MS
                                val cur = lines[curIdx]
                                val next = lines.getOrNull(curIdx + 1) ?: return@derivedStateOf SCROLL_LEAD_MAX_MS
                                (next.startMs - cur.effectiveEndMs).coerceIn(SCROLL_LEAD_MIN_MS, SCROLL_LEAD_MAX_MS)
                            }
                        }
                        val focusLine by remember(lines, isSynced) {
                            derivedStateOf(structuralEqualityPolicy()) {
                                if (!isSynced) return@derivedStateOf -1
                                val ahead = firstActiveLyricRow(lines, lyricClock.longValue + scrollLeadMs)
                                if (ahead >= 0) ahead else scrollLine
                            }
                        }

                        val focusVisible by remember(lines, isSynced) {
                            derivedStateOf(structuralEqualityPolicy()) {
                                focusLine >= 0 &&
                                    listState.layoutInfo.visibleItemsInfo.any { it.index == focusLine }
                            }
                        }

                        // Auto-resume follows two deadlines without keying on focusLine, so lyric line
                        // changes every 2-4s while scrolled away never starve the 5s snap-back timer.
                        LaunchedEffect(browsingByDrag, listState.isScrollInProgress, isPlaying) {
                            if (!browsingByDrag || listState.isScrollInProgress || !isPlaying) return@LaunchedEffect
                            awaitLyricAutoResume(
                                focusVisibleFlow = snapshotFlow { focusVisible },
                                onResume = { browsingByDrag = false },
                            )
                        }

                        val handoverRun = remember(song?.videoId) { HandoverRun() }
                        val handoverProgress = remember(song?.videoId) { Animatable(1f) }
                        var placedTrack by remember(song?.videoId) { mutableStateOf(false) }
                        val anchorOffsetPx = remember(density) { with(density) { 44.dp.roundToPx() } }

                        LaunchedEffect(focusLine, browsing, isSynced) {
                            if (!isSynced || focusLine !in lines.indices || browsing || listState.isScrollInProgress) return@LaunchedEffect
                            if (!placedTrack || reduceAnimation) {
                                listState.scrollToItem(focusLine, scrollOffset = -anchorOffsetPx)
                                placedTrack = true
                                handoverProgress.snapTo(1f)
                                return@LaunchedEffect
                            }
                            val visibleItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusLine }
                            if (visibleItem != null) {
                                val delta = (visibleItem.offset - anchorOffsetPx).toFloat()
                                if (abs(delta) > 2f) {
                                    val durMs = scrollLeadMs.coerceIn(SCROLL_LEAD_MIN_MS, SCROLL_LEAD_MAX_MS)
                                    handoverRun.focusIndex = focusLine
                                    handoverRun.deltaPx = delta
                                    handoverRun.durationMs = durMs
                                    handoverProgress.snapTo(0f)
                                    val staggerJob = launch {
                                        handoverProgress.animateTo(
                                            targetValue = 1f,
                                            animationSpec = tween(
                                                durationMillis = durMs.toInt().coerceAtLeast(250),
                                                easing = LinearEasing,
                                            ),
                                        )
                                    }
                                    try {
                                        listState.animateScrollBy(
                                            value = delta,
                                            animationSpec = tween(durationMillis = durMs.toInt(), easing = LYRIC_EASING),
                                        )
                                    } finally {
                                        staggerJob.cancel()
                                        handoverProgress.snapTo(1f)
                                    }
                                }
                            } else {
                                listState.animateScrollToItem(focusLine, scrollOffset = -anchorOffsetPx)
                            }
                        }

                        Column(modifier = Modifier.fillMaxSize()) {
                            if (showInlineChips) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 24.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    GlassChip(
                                        label = stringResource(R.string.lyrics_source_label, result.source.displayName),
                                        onClick = {
                                            if (onRequestOpenProviderSheet != null) onRequestOpenProviderSheet() else showProviderSheet = true
                                        },
                                    )
                                    if (isSynced) {
                                        val sign = if (result.offsetMs > 0) "+" else ""
                                        GlassChip(
                                            label = "$sign${"%.1f".format(result.offsetMs / 1000f)}s",
                                            onClick = {
                                                if (onRequestOpenOffsetSheet != null) onRequestOpenOffsetSheet() else showOffsetSheet = true
                                            },
                                        )
                                    }
                                    if (!translationNotice.isNullOrBlank()) {
                                        Text(
                                            text = translationNotice,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = Color.White.copy(alpha = 0.72f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }

                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                val cardFullToast = stringResource(R.string.lyrics_share_card_full)
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                                        .drawWithCache {
                                            val topEdgePx = 52.dp.toPx().coerceAtMost(size.height * 0.20f)
                                            val bottomEdgePx = 92.dp.toPx().coerceAtMost(size.height * 0.28f)
                                            val topBrush = Brush.verticalGradient(
                                                colorStops = arrayOf(
                                                    0.00f to Color.Transparent,
                                                    0.25f to Color.Black.copy(alpha = 0.14f),
                                                    0.55f to Color.Black.copy(alpha = 0.52f),
                                                    0.82f to Color.Black.copy(alpha = 0.88f),
                                                    1.00f to Color.Black,
                                                ),
                                                startY = 0f,
                                                endY = topEdgePx,
                                            )
                                            val bottomBrush = Brush.verticalGradient(
                                                colorStops = arrayOf(
                                                    0.00f to Color.Black,
                                                    0.18f to Color.Black.copy(alpha = 0.88f),
                                                    0.45f to Color.Black.copy(alpha = 0.52f),
                                                    0.75f to Color.Black.copy(alpha = 0.14f),
                                                    1.00f to Color.Transparent,
                                                ),
                                                startY = size.height - bottomEdgePx,
                                                endY = size.height,
                                            )
                                            onDrawWithContent {
                                                drawContent()
                                                drawRect(
                                                    brush = topBrush,
                                                    size = Size(size.width, topEdgePx),
                                                    blendMode = BlendMode.DstIn,
                                                )
                                                drawRect(
                                                    brush = bottomBrush,
                                                    topLeft = Offset(0f, size.height - bottomEdgePx),
                                                    size = Size(size.width, bottomEdgePx),
                                                    blendMode = BlendMode.DstIn,
                                                )
                                            }
                                        },
                                    contentPadding = PaddingValues(
                                        start = 26.dp - GLOW_ROOM,
                                        end = 26.dp - GLOW_ROOM,
                                        top = 52.dp,
                                        bottom = 200.dp,
                                    ),
                                    verticalArrangement = Arrangement.spacedBy(18.dp),
                                ) {
                                    itemsIndexed(
                                        items = lines,
                                        key = { idx, line -> "${idx}_${line.startMs}_${line.isGap}" },
                                    ) { index, line ->
                                        if (line.isGap && isSynced) {
                                            val nextLineStart = lines.getOrNull(index + 1)?.startMs ?: line.endMs
                                            val isGapActive = isRowActiveInMask(activeRowMask, index)
                                            InstrumentalAccordionDots(
                                                line = line,
                                                nextStartMs = nextLineStart.coerceAtLeast(line.startMs + 1L),
                                                isActive = isGapActive,
                                                clock = lyricClock,
                                                reduceAnimation = reduceAnimation,
                                                clickable = !picking,
                                                onClick = {
                                                    browsingByDrag = false
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    onSeekTo((line.startMs - result.offsetMs).coerceAtLeast(0L))
                                                },
                                            )
                                        } else {
                                            val isActive = isSynced && isRowActiveInMask(activeRowMask, index)
                                            val distance = if (scrollLine >= 0) abs(index - scrollLine) else 0
                                            val isSelected = index in selectedLineIndices
                                            val subLine = renderedSubLines?.getOrNull(index)?.takeIf {
                                                !it.isGap && !it.text.equals(line.text, ignoreCase = true)
                                            }
                                            val particleSeed = remember(index, line.text) { (index * 31 + line.text.hashCode()) }
                                            val showParticles = !reduceAnimation &&
                                                renderedSubLines != null &&
                                                ((isSynced && distance <= 1) || (!isSynced && index < 4))

                                            ProLyricLineRow(
                                                line = line,
                                                subLine = subLine,
                                                subRevealProvider = { subReveal.value },
                                                isSynced = isSynced,
                                                isActive = isActive,
                                                isFocusLine = index == focusLine,
                                                distanceFromActive = distance,
                                                hasDuet = hasDuet,
                                                clock = lyricClock,
                                                blurEnabled = blurUnfocusedLyrics && !browsing && isSynced,
                                                isBrowsing = browsing,
                                                picking = picking,
                                                selectedForShare = isSelected,
                                                reduceAnimation = reduceAnimation,
                                                handoverOffsetProvider = {
                                                    val p = handoverProgress.value
                                                    val behind = index - handoverRun.focusIndex
                                                    if (p >= 0.999f || behind !in 1..STAGGER_STEPS || handoverRun.focusIndex < 0) {
                                                        0f
                                                    } else {
                                                        val delayFrac = behind * STAGGER_FRACTION
                                                        val lead = LYRIC_EASING.transform(p.coerceIn(0f, 1f))
                                                        val lagged = LYRIC_EASING.transform(((p - delayFrac) / (1f - delayFrac)).coerceIn(0f, 1f))
                                                        handoverRun.deltaPx * (lead - lagged)
                                                    }
                                                },
                                                particleProgressProvider = if (showParticles) ({ particleProgress.value }) else null,
                                                particleSeed = particleSeed,
                                                onClick = {
                                                    if (picking) {
                                                        if (isSelected) {
                                                            selectedLineIndices = selectedLineIndices - index
                                                            if (selectedLineIndices.isEmpty()) setPicking(false)
                                                        } else {
                                                            val nextSet = selectedLineIndices + index
                                                            if (LyricsShareCardRenderer.charCountOf(lines, nextSet, renderedSubLines) > LyricsShareCardRenderer.SHARE_CHAR_BUDGET) {
                                                                Toast.makeText(context, cardFullToast, Toast.LENGTH_SHORT).show()
                                                            } else {
                                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                selectedLineIndices = nextSet
                                                            }
                                                        }
                                                    } else if (isSynced) {
                                                        browsingByDrag = false
                                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        onSeekTo((line.startMs - result.offsetMs).coerceAtLeast(0L))
                                                    }
                                                },
                                                onLongPress = {
                                                    if (song != null && !SyncedLyricsParser.isSectionHeader(line.text)) {
                                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        setPicking(true)
                                                        selectedLineIndices = setOf(index)
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }

                                androidx.compose.animation.AnimatedVisibility(
                                    visible = picking,
                                    enter = fadeIn(tween(180)),
                                    exit = fadeOut(tween(160)),
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(horizontal = 24.dp, vertical = 14.dp),
                                ) {
                                    LyricsPickBar(
                                        selectedCount = selectedLineIndices.size,
                                        onCancel = { setPicking(false) },
                                        onShare = {
                                            val picked = LyricsShareCardRenderer.buildPickedLines(
                                                lines = lines,
                                                subLines = renderedSubLines,
                                                selectedIndices = selectedLineIndices,
                                            )
                                            if (picked.isNotEmpty()) {
                                                // Keep picking active until backdropLayer capture finishes in LaunchedEffect
                                                sharePickedLines = picked
                                            }
                                        },
                                    )
                                }
                                androidx.compose.animation.AnimatedVisibility(
                                    visible = showInlineControls && !picking,
                                    enter = fadeIn(tween(200)),
                                    exit = fadeOut(tween(180)),
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .padding(horizontal = 22.dp, vertical = 12.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        LyricsCircleToggleButton(
                                            icon = Icons.Rounded.Language,
                                            contentDescription = stringResource(R.string.lyrics_romanize),
                                            active = displayMode == LyricsDisplayMode.ROMANIZED,
                                            loading = translationLoading && displayMode == LyricsDisplayMode.ROMANIZED,
                                            onClick = {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                onToggleRomanize()
                                            },
                                        )
                                        LyricsCircleToggleButton(
                                            icon = Icons.Rounded.Translate,
                                            contentDescription = stringResource(R.string.lyrics_translate),
                                            active = displayMode == LyricsDisplayMode.TRANSLATED,
                                            loading = translationLoading && displayMode == LyricsDisplayMode.TRANSLATED,
                                            onClick = {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                onToggleTranslate()
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        DisposableEffect(Unit) {
            onDispose {
                capturedBackdrop = null
            }
        }

        LaunchedEffect(sharePickedLines) {
            val picked = sharePickedLines
            if (picked != null) {
                val bmp = try {
                    captureBackdropBitmap?.invoke()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                setPicking(false)
                if (onRequestOpenShareSheet != null && song != null) {
                    sharePickedLines = null
                    onRequestOpenShareSheet(song, picked, bmp)
                } else {
                    capturedBackdrop = bmp
                }
            } else {
                capturedBackdrop = null
            }
        }

        if (showOffsetSheet) {
            val currentOffset = lyricsData?.offsetMs ?: 0L
            LyricsOffsetSheet(
                currentOffsetMs = currentOffset,
                hazeState = lyricsHazeState,
                onCommitOffset = onChangeOffset,
                onDismiss = { showOffsetSheet = false },
            )
        }

        if (showProviderSheet) {
            LyricsProviderSheet(
                currentSource = lyricsData?.source,
                providerOrder = providerOrder,
                providerStatuses = providerStatuses,
                hazeState = lyricsHazeState,
                onSelect = { src ->
                    onSelectProvider(src)
                    if (providerStatuses[src] == LyricsProviderStatus.FOUND) {
                        showProviderSheet = false
                    }
                },
                onDismiss = { showProviderSheet = false },
            )
        }

        val pendingShare = sharePickedLines
        if (pendingShare != null && song != null && onRequestOpenShareSheet == null) {
            LyricsShareSheet(
                song = song,
                pickedLines = pendingShare,
                backdropBitmap = capturedBackdrop,
                showLogo = showLyricsCardLogo,
                hazeState = lyricsHazeState,
                onToggleShowLogo = onSetShowLyricsCardLogo,
                onDismiss = { sharePickedLines = null },
            )
        }
    }
}
