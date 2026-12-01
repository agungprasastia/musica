package com.music.musica.ui.player

import android.os.Build
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.musica.data.lyrics.CharGrowth
import com.music.musica.data.lyrics.GrowingWord
import com.music.musica.data.lyrics.LyricLine
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

internal val LYRIC_EASING = CubicBezierEasing(0.41f, 0f, 0.12f, 0.99f)
internal val GLOW_ROOM = 10.dp

private const val PHASE_BEFORE = 0
private const val PHASE_MOVING = 1
private const val PHASE_AFTER = 2
private const val PARTICLE_COUNT = 18

private val WORD_RISE = 2.dp
private val WIPE_FEATHER = 36.dp
private val GLOW_RADIUS = 6.dp
private const val GLOW_ALPHA = 0.62f
private val GAP_ROW_HEIGHT = 40.dp
private val GAP_ROW_SPACING = 16.dp
private val GAP_DOT_SIZE = 13.dp
private val GAP_DOT_GAP = 5.dp
private const val GAP_REST_SCALE = 0.76f

/**
 * 3-layer word-synced lyric line renderer: dim base with lift/wave, API 31+ bloom on held words,
 * and feathered horizontal sweep mask. Reused in both [SyncedLyricsPanel] and [CurrentLyricStrip].
 */
@Composable
internal fun SweptLyricLine(
    line: LyricLine,
    clock: MutableLongState,
    isSynced: Boolean,
    isActive: Boolean,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    fontWeight: FontWeight,
    textAlign: TextAlign,
    modifier: Modifier = Modifier,
    baseColor: Color = Color.White,
    unsungAlpha: Float = 0.45f,
    letterSpacing: TextUnit = (-0.45).sp,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    enableWordLift: Boolean = true,
    enableGrowingWave: Boolean = true,
    enableBloom: Boolean = true,
    roomPadding: Dp = GLOW_ROOM,
    verticalRoomPadding: Dp = roomPadding / 2,
    particleProgressProvider: (() -> Float)? = null,
    particleSeed: Int = 0,
) {
    // Zero-redraw phase gate: inactive rows detach from the 60fps clock completely
    val phase by remember(line, isSynced) {
        derivedStateOf(structuralEqualityPolicy()) {
            if (!isSynced || !line.isWordSynced) return@derivedStateOf PHASE_AFTER
            val now = clock.longValue
            when {
                now < line.animatesFromMs -> PHASE_BEFORE
                now > line.animatesUntilMs -> PHASE_AFTER
                else -> PHASE_MOVING
            }
        }
    }

    val isRtl = remember(line.text) { isRtlScript(line.text) }
    val textStyle = remember(fontSize, lineHeight, fontWeight, textAlign, letterSpacing, isRtl) {
        TextStyle(
            fontSize = fontSize,
            lineHeight = lineHeight,
            fontWeight = fontWeight,
            letterSpacing = letterSpacing,
            textAlign = textAlign,
            textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr,
        )
    }

    if (!isSynced || !line.isWordSynced) {
        val plainAlpha by animateFloatAsState(
            targetValue = if (!isSynced || isActive) 1f else unsungAlpha,
            animationSpec = tween(durationMillis = 360, easing = LYRIC_EASING),
            label = "plain_lyric_alpha",
        )
        Box(modifier = modifier.padding(horizontal = roomPadding, vertical = verticalRoomPadding)) {
            Text(
                text = line.text,
                style = textStyle,
                color = baseColor.copy(alpha = baseColor.alpha * plainAlpha),
                maxLines = maxLines,
                overflow = overflow,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        return
    }

    val dimAlpha by animateFloatAsState(
        targetValue = if (phase == PHASE_AFTER && isActive) 1f else unsungAlpha,
        animationSpec = tween(durationMillis = 360, easing = LYRIC_EASING),
        label = "swept_dim_alpha",
    )
    val litLayerAlpha by animateFloatAsState(
        targetValue = if (isActive && phase != PHASE_BEFORE) 1f else 0f,
        animationSpec = tween(durationMillis = 360, easing = LYRIC_EASING),
        label = "swept_lit_alpha",
    )
    val glowAlpha by animateFloatAsState(
        targetValue = if (enableBloom && isActive && phase == PHASE_MOVING && line.growingWords.isNotEmpty()) GLOW_ALPHA else 0f,
        animationSpec = tween(durationMillis = 420),
        label = "swept_glow_alpha",
    )

    var layoutResult by remember(line.text, fontSize) { mutableStateOf<TextLayoutResult?>(null) }
    val growthScratch = remember { CharGrowth() }
    val growingByWord = remember(line) { line.growingWords.associateBy { it.wordIndex } }
    val activeSlicesScratch = remember { ArrayList<Pair<Int, Rect>>(8) }

    Box(modifier = modifier.padding(horizontal = roomPadding, vertical = verticalRoomPadding)) {
        // 1. Dim base text with word lift / held-word growth
        Text(
            text = line.text,
            style = textStyle,
            color = baseColor.copy(alpha = baseColor.alpha * dimAlpha),
            maxLines = maxLines,
            overflow = overflow,
            onTextLayout = { layoutResult = it },
            modifier = Modifier
                .fillMaxWidth()
                .drawWithContent {
                    val layout = layoutResult
                    if (phase != PHASE_MOVING || layout == null || (!enableWordLift && !enableGrowingWave)) {
                        drawContent()
                    } else {
                        val now = clock.longValue
                        drawLiftedAndGrown(
                            line = line,
                            layout = layout,
                            nowMs = now,
                            enableLift = enableWordLift,
                            enableGrow = enableGrowingWave,
                            growingByWord = growingByWord,
                            activeSlices = activeSlicesScratch,
                            scratch = growthScratch,
                            drawContent = { drawContent() },
                        )
                    }
                },
        )

        // 2. Bloom glow layer scaled by each held word's live bloom envelope (API 31+)
        if (glowAlpha > 0.01f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val bloomPaint = remember { Paint() }
            Text(
                text = line.text,
                style = textStyle,
                color = baseColor.copy(alpha = glowAlpha),
                maxLines = maxLines,
                overflow = overflow,
                modifier = Modifier
                    .fillMaxWidth()
                    .blur(GLOW_RADIUS, BlurredEdgeTreatment.Unbounded)
                    .drawWithContent {
                        val layout = layoutResult ?: return@drawWithContent
                        val now = clock.longValue
                        val pad = GLOW_ROOM.toPx()
                        for (gw in line.growingWords) {
                            if (now !in gw.startMs..gw.restsAtMs) continue
                            var maxBloom = 0f
                            val charCount = (gw.textRange.last - gw.textRange.first).coerceAtLeast(0)
                            for (cIdx in 0..charCount) {
                                gw.sampleInto(cIdx, now, growthScratch)
                                if (growthScratch.bloom > maxBloom) maxBloom = growthScratch.bloom
                            }
                            if (maxBloom <= 0.01f) continue
                            val firstIdx = gw.textRange.first.coerceIn(0, line.text.lastIndex)
                            val lastIdx = gw.textRange.last.coerceIn(firstIdx, line.text.lastIndex)
                            val firstBox = runCatching { layout.getBoundingBox(firstIdx) }.getOrNull() ?: continue
                            val lastBox = runCatching { layout.getBoundingBox(lastIdx) }.getOrNull() ?: continue
                            val wordBounds = Rect(
                                left = minOf(firstBox.left, lastBox.left) - pad,
                                top = minOf(firstBox.top, lastBox.top) - pad,
                                right = maxOf(firstBox.right, lastBox.right) + pad,
                                bottom = maxOf(firstBox.bottom, lastBox.bottom) + pad,
                            )
                            bloomPaint.alpha = maxBloom.coerceIn(0f, 1f)
                            drawIntoCanvas { canvas ->
                                canvas.saveLayer(wordBounds, bloomPaint)
                                clipRect(
                                    left = wordBounds.left,
                                    top = wordBounds.top,
                                    right = wordBounds.right,
                                    bottom = wordBounds.bottom,
                                ) {
                                    this@drawWithContent.drawContent()
                                }
                                canvas.restore()
                            }
                        }
                    },
            )
        }

        // 3. Lit swept layer with pixel-constant syllable sweep + 36dp DstIn feather.
        // Smoothly fades back down once the line stops being active so past lines never overpower the active lyric.
        if (litLayerAlpha > 0.01f) {
            Text(
                text = line.text,
                style = textStyle,
                color = baseColor.copy(alpha = baseColor.alpha * litLayerAlpha),
                maxLines = maxLines,
                overflow = overflow,
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        if (phase == PHASE_MOVING) {
                            compositingStrategy = CompositingStrategy.Offscreen
                        }
                    }
                    .drawWithContent {
                        val layout = layoutResult
                        if (phase == PHASE_AFTER || layout == null) {
                            drawContent()
                            return@drawWithContent
                        }
                        val now = clock.longValue
                        val revealed = line.revealedChars(now)
                        if (revealed <= 0f) return@drawWithContent

                        drawLiftedAndGrown(
                            line = line,
                            layout = layout,
                            nowMs = now,
                            enableLift = enableWordLift,
                            enableGrow = enableGrowingWave,
                            growingByWord = growingByWord,
                            activeSlices = activeSlicesScratch,
                            scratch = growthScratch,
                            drawContent = { drawContent() },
                        )

                        val featherMaxPx = WIPE_FEATHER.toPx()
                        val charLen = line.text.length
                        val clampedPos = revealed.coerceIn(0f, charLen.toFloat())
                        val headRoom = WORD_RISE.toPx() * GrowingWord.GROW_HEADROOM + 4f

                        for (visualLine in 0 until layout.lineCount) {
                            val lineStart = layout.getLineStart(visualLine)
                            val lineEnd = layout.getLineEnd(visualLine, visibleEnd = true)
                            // Only extend above line 0 for upward lift/growth headroom; never extend
                            // into the previous visual line or DstIn will slice its lower glyphs off.
                            val top = if (visualLine == 0) {
                                minOf(layout.getLineTop(0) - headRoom, -headRoom)
                            } else {
                                layout.getLineTop(visualLine)
                            }
                            val bottom = if (visualLine == layout.lineCount - 1) {
                                maxOf(layout.getLineBottom(visualLine) + 4f, size.height)
                            } else {
                                layout.getLineBottom(visualLine)
                            }
                            val rowH = (bottom - top).coerceAtLeast(1f)
                            val dir = layout.getParagraphDirection(lineStart)
                            val rtlRow = dir == ResolvedTextDirection.Rtl

                            when {
                                clampedPos >= lineEnd -> Unit
                                clampedPos <= lineStart -> {
                                    drawRect(
                                        color = Color.Transparent,
                                        topLeft = Offset(0f, top),
                                        size = Size(size.width, rowH),
                                        blendMode = BlendMode.DstIn,
                                    )
                                }
                                else -> {
                                    val sweepX = horizontalAtCharPos(layout, line, visualLine, lineStart, lineEnd, clampedPos, rtlRow)
                                    val lineLeft = layout.getLineLeft(visualLine)
                                    val lineRight = layout.getLineRight(visualLine)
                                    if (!rtlRow) {
                                        val progressPx = (sweepX - lineLeft).coerceAtLeast(0f)
                                        val feather = progressPx.coerceAtMost(featherMaxPx)
                                        val fadeEnd = (sweepX + feather).coerceAtMost(size.width)
                                        if (fadeEnd > sweepX) {
                                            drawRect(
                                                brush = Brush.horizontalGradient(
                                                    colors = listOf(Color.Black, Color.Transparent),
                                                    startX = sweepX,
                                                    endX = fadeEnd,
                                                ),
                                                topLeft = Offset(sweepX, top),
                                                size = Size(fadeEnd - sweepX, rowH),
                                                blendMode = BlendMode.DstIn,
                                            )
                                        }
                                        if (fadeEnd < size.width) {
                                            drawRect(
                                                color = Color.Transparent,
                                                topLeft = Offset(fadeEnd, top),
                                                size = Size(size.width - fadeEnd, rowH),
                                                blendMode = BlendMode.DstIn,
                                            )
                                        }
                                    } else {
                                        val progressPx = (lineRight - sweepX).coerceAtLeast(0f)
                                        val feather = progressPx.coerceAtMost(featherMaxPx)
                                        val fadeStart = (sweepX - feather).coerceAtLeast(0f)
                                        if (sweepX > fadeStart) {
                                            drawRect(
                                                brush = Brush.horizontalGradient(
                                                    colors = listOf(Color.Transparent, Color.Black),
                                                    startX = fadeStart,
                                                    endX = sweepX,
                                                ),
                                                topLeft = Offset(fadeStart, top),
                                                size = Size(sweepX - fadeStart, rowH),
                                                blendMode = BlendMode.DstIn,
                                            )
                                        }
                                        if (fadeStart > 0f) {
                                            drawRect(
                                                color = Color.Transparent,
                                                topLeft = Offset(0f, top),
                                                size = Size(fadeStart, rowH),
                                                blendMode = BlendMode.DstIn,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    },
            )
        }

        if (particleProgressProvider != null) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val p = particleProgressProvider()
                if (p <= 0f || p >= 1f) return@Canvas
                val alphaEnv = sin(p * Math.PI).toFloat().coerceIn(0f, 1f)
                val riseMax = 24.dp.toPx()
                for (i in 0 until PARTICLE_COUNT) {
                    val h = ((particleSeed * 1103515245 + i * 12345) ushr 1)
                    val xFrac = ((h % 1000) / 1000f).coerceIn(0.04f, 0.96f)
                    val yFrac = (((h / 1000) % 1000) / 1000f).coerceIn(0.15f, 0.85f)
                    val driftX = (cos(i * 1.7 + p * 3.0) * 6.dp.toPx()).toFloat()
                    val cx = size.width * xFrac + driftX
                    val cy = size.height * yFrac - riseMax * p
                    val r = (2.2.dp.toPx() + (i % 3) * 0.8.dp.toPx()) * (1f - 0.35f * p)
                    drawCircle(
                        color = Color.White.copy(alpha = 0.22f * alphaEnv),
                        radius = r * 2.1f,
                        center = Offset(cx, cy),
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.68f * alphaEnv),
                        radius = r,
                        center = Offset(cx, cy),
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawLiftedAndGrown(
    line: LyricLine,
    layout: TextLayoutResult,
    nowMs: Long,
    enableLift: Boolean,
    enableGrow: Boolean,
    growingByWord: Map<Int, GrowingWord>,
    activeSlices: ArrayList<Pair<Int, Rect>>,
    scratch: CharGrowth,
    drawContent: () -> Unit,
) {
    val risePx = WORD_RISE.toPx()
    val headRoom = risePx * GrowingWord.GROW_HEADROOM + 4f
    val wordSpans = line.wordSpans
    if (wordSpans.isEmpty()) {
        drawContent()
        return
    }

    var anyActiveTransform = false
    for (i in wordSpans.indices) {
        if (enableLift && line.wordLift(i, nowMs) > 0.005f) {
            anyActiveTransform = true
            break
        }
        val gw = growingByWord[i]
        if (enableGrow && gw != null && nowMs in gw.startMs..gw.restsAtMs) {
            anyActiveTransform = true
            break
        }
    }
    if (!anyActiveTransform) {
        drawContent()
        return
    }

    val emPx = layout.layoutInput.style.fontSize.toPx().coerceAtLeast(16f)

    for (visualLine in 0 until layout.lineCount) {
        val vStart = layout.getLineStart(visualLine)
        val vEnd = layout.getLineEnd(visualLine, visibleEnd = true)
        val vTop = layout.getLineTop(visualLine)
        val vBottom = layout.getLineBottom(visualLine)
        val vLeft = layout.getLineLeft(visualLine)
        val vRight = layout.getLineRight(visualLine)
        val staticTop = if (visualLine == 0) vTop - 2f else vTop
        val staticBottom = if (visualLine == layout.lineCount - 1) vBottom + 2f else vBottom
        val activeClipTop = if (visualLine == 0) vTop - headRoom else vTop
        val activeClipBottom = if (visualLine == layout.lineCount - 1) vBottom + 4f else vBottom

        activeSlices.clear()
        for (wIdx in wordSpans.indices) {
            val span = wordSpans[wIdx]
            if (span.last < vStart || span.first >= vEnd) continue
            val lift = if (enableLift) line.wordLift(wIdx, nowMs) else 0f
            val gw = if (enableGrow) growingByWord[wIdx] else null
            val growingNow = gw != null && nowMs in gw.startMs..gw.restsAtMs
            if (lift <= 0.005f && !growingNow) continue

            val sChar = span.first.coerceIn(vStart, (vEnd - 1).coerceAtLeast(vStart))
            val eChar = span.last.coerceIn(sChar, (vEnd - 1).coerceAtLeast(sChar))
            val bStart = runCatching { layout.getBoundingBox(sChar) }.getOrNull() ?: continue
            val bEnd = runCatching { layout.getBoundingBox(eChar) }.getOrNull() ?: continue
            val left = minOf(bStart.left, bEnd.left)
            val right = maxOf(bStart.right, bEnd.right)
            activeSlices.add(wIdx to Rect(left, vTop, right, vBottom))
        }

        if (activeSlices.isEmpty()) {
            clipRect(left = vLeft - 2f, top = staticTop, right = vRight + 2f, bottom = staticBottom) {
                drawContent()
            }
            continue
        }

        if (activeSlices.size > 1) {
            activeSlices.sortBy { it.second.left }
        }
        var cursorX = vLeft - 2f
        for ((_, rect) in activeSlices) {
            if (rect.left > cursorX + 0.5f) {
                clipRect(left = cursorX, top = staticTop, right = rect.left, bottom = staticBottom) {
                    drawContent()
                }
            }
            cursorX = max(cursorX, rect.right)
        }
        if (cursorX < vRight + 2f) {
            clipRect(left = cursorX, top = staticTop, right = vRight + 2f, bottom = staticBottom) {
                drawContent()
            }
        }

        for ((wIdx, rect) in activeSlices) {
            val gw = if (enableGrow) growingByWord[wIdx] else null
            val lift = if (enableLift) line.wordLift(wIdx, nowMs) else 0f
            if (gw != null && nowMs in gw.startMs..gw.restsAtMs) {
                val span = wordSpans[wIdx]
                for (cIdx in 0..(span.last - span.first)) {
                    val textIdx = span.first + cIdx
                    if (textIdx < vStart || textIdx >= vEnd) continue
                    gw.sampleInto(cIdx, nowMs, scratch)
                    val cBox = runCatching { layout.getBoundingBox(textIdx) }.getOrNull() ?: continue
                    val effectiveRise = maxOf(lift, scratch.riseUnits * (if (nowMs > gw.endMs) lift else 1f))
                    val ty = -risePx * effectiveRise
                    val tx = scratch.shiftEm * emPx
                    withTransform({
                        translate(left = tx, top = ty)
                        scale(
                            scaleX = scratch.scale,
                            scaleY = scratch.scale,
                            pivot = Offset(cBox.center.x, cBox.center.y),
                        )
                    }) {
                        clipRect(
                            left = cBox.left - 1f,
                            top = activeClipTop,
                            right = cBox.right + 1f,
                            bottom = activeClipBottom,
                        ) {
                            drawContent()
                        }
                    }
                }
            } else {
                withTransform({ translate(top = -risePx * lift) }) {
                    clipRect(
                        left = rect.left - 1f,
                        top = activeClipTop,
                        right = rect.right + 1f,
                        bottom = activeClipBottom,
                    ) {
                        drawContent()
                    }
                }
            }
        }
    }
}

private fun horizontalAtCharPos(
    layout: TextLayoutResult,
    line: LyricLine,
    visualLine: Int,
    lineStart: Int,
    lineEnd: Int,
    charPos: Float,
    rtlRow: Boolean,
): Float {
    val maxIdx = (line.text.length - 1).coerceAtLeast(0)
    val intIdx = charPos.toInt().coerceIn(lineStart, (lineEnd - 1).coerceAtLeast(lineStart)).coerceAtMost(maxIdx)
    val span = line.sweepSpans.firstOrNull { intIdx in it }
    if (span != null && span.first >= lineStart && span.last < lineEnd) {
        val spanLen = (span.last - span.first + 1).coerceAtLeast(1)
        val frac = ((charPos - span.first) / spanLen.toFloat()).coerceIn(0f, 1f)
        val firstBox = runCatching { layout.getBoundingBox(span.first) }.getOrNull()
        val lastBox = runCatching { layout.getBoundingBox(span.last) }.getOrNull()
        if (firstBox != null && lastBox != null) {
            return if (!rtlRow) {
                val startX = minOf(firstBox.left, lastBox.left)
                val endX = maxOf(firstBox.right, lastBox.right)
                startX + (endX - startX) * frac
            } else {
                val startX = maxOf(firstBox.right, lastBox.right)
                val endX = minOf(firstBox.left, lastBox.left)
                startX + (endX - startX) * frac
            }
        }
    }
    val box = runCatching { layout.getBoundingBox(intIdx) }.getOrNull() ?: return layout.getLineLeft(visualLine)
    val charFrac = (charPos - intIdx).coerceIn(0f, 1f)
    return if (!rtlRow) {
        box.left + (box.right - box.left) * charFrac
    } else {
        box.right - (box.right - box.left) * charFrac
    }
}

@Composable
internal fun InstrumentalAccordionDots(
    line: LyricLine,
    nextStartMs: Long,
    isActive: Boolean,
    clock: MutableLongState,
    reduceAnimation: Boolean,
    clickable: Boolean,
    onClick: () -> Unit,
) {
    val swell by animateFloatAsState(
        targetValue = if (isActive) 1f else 0f,
        animationSpec = if (reduceAnimation) {
            tween(0)
        } else if (isActive) {
            tween(400, easing = LYRIC_EASING)
        } else {
            tween(350, easing = FastOutSlowInEasing)
        },
        label = "gap_dots_swell",
    )
    if (swell <= 0.005f) return

    val totalHeight = (GAP_ROW_HEIGHT + GAP_ROW_SPACING) * swell
    val scale = GAP_REST_SCALE + (1f - GAP_REST_SCALE) * swell
    val duration = (nextStartMs - line.startMs).coerceAtLeast(1L).toFloat()

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(totalHeight)
            .padding(horizontal = GLOW_ROOM)
            .then(if (clickable) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .size(width = GAP_DOT_SIZE * 3 + GAP_DOT_GAP * 2, height = GAP_DOT_SIZE)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    alpha = swell
                    transformOrigin = TransformOrigin(0f, 0.5f)
                }
                .drawBehind {
                    val now = clock.longValue
                    val through = ((now - line.startMs) / duration).coerceIn(0f, 1f)
                    val dotPx = GAP_DOT_SIZE.toPx()
                    val gapPx = GAP_DOT_GAP.toPx()
                    val r = dotPx / 2f
                    for (d in 0..2) {
                        val dotFill = (through * 3f - d).coerceIn(0f, 1f)
                        val dotAlpha = 0.25f + 0.75f * dotFill
                        drawCircle(
                            color = Color.White.copy(alpha = dotAlpha),
                            radius = r,
                            center = Offset(r + d * (dotPx + gapPx), size.height / 2f),
                        )
                    }
                },
        )
    }
}

internal fun Modifier.revealAccordion(progressProvider: () -> Float, alignEnd: Boolean): Modifier = this
    .layout { measurable, constraints ->
        val p = measurable.measure(constraints)
        val h = (p.height * progressProvider().coerceIn(0f, 1f)).roundToInt()
        layout(p.width, h) {
            p.place(0, 0)
        }
    }
    .graphicsLayer {
        val c = progressProvider().coerceIn(0f, 1f)
        alpha = (c * 1.6f).coerceAtMost(1f)
        val sc = 0.94f + 0.06f * c
        scaleX = sc
        scaleY = sc
        translationY = (6.dp.toPx()) * (1f - c)
        transformOrigin = TransformOrigin(if (alignEnd) 1f else 0f, 0f)
    }

internal fun isRtlScript(text: String): Boolean {
    for (ch in text) {
        val dir = Character.getDirectionality(ch)
        if (dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
            dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
        ) {
            return true
        }
        if (dir == Character.DIRECTIONALITY_LEFT_TO_RIGHT) return false
    }
    return false
}
