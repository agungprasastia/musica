package com.music.musica.ui.player

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

internal const val PLAY_PAUSE_VIEWPORT = 24f
internal const val PLAY_PAUSE_CONTOUR_SAMPLES = 256
private const val PLAY_PAUSE_MORPH_THRESHOLD = 0.0001f
private const val PLAY_PAUSE_DIP_SCALE = 0.16f
private const val PLAY_PAUSE_DIP_STIFFNESS = 2500f
private const val PLAY_PAUSE_DIP_DAMPING = 1f
private const val PLAY_PAUSE_DIP_RETURN_THRESHOLD = 0.03f
private const val PLAY_PAUSE_RETURN_STIFFNESS = 322f
private const val PLAY_PAUSE_RETURN_DAMPING = 0.68f

internal data class MorphContourPair(
    val from: FloatArray,
    val to: FloatArray,
)

/**
 * Pure JVM-testable 256-sample contour interpolation geometry morphing an Apple-proportioned
 * rounded Play triangle continuously into two rounded Pause bars with zero twist.
 *
 * The Play triangle is split along its horizontal midpoint (`cutX`), yielding a left half whose
 * outer chain runs `bottomCut -> outer -> topCut` and a right half whose outer chain runs
 * `topCut -> tip -> bottomCut`. Closing each chain draws the interior cut seamlessly at `t = 0f`
 * and opens it cleanly into the Pause bar gap as `t -> 1f`.
 */
internal object PlayPauseContourGeometry {
    val contours: List<MorphContourPair> by lazy { buildContours() }

    internal fun buildContours(): List<MorphContourPair> {
        val playOutline = sampleRoundedPolygon(
            vertices = listOf(
                Offset(6.4f, 4.3f),
                Offset(19.6f, 12.0f),
                Offset(6.4f, 19.7f),
            ),
            cornerRadius = 1.55f,
            samplesPerSegment = 64,
        )
        var minX = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        for (p in playOutline) {
            if (p.x < minX) minX = p.x
            if (p.x > maxX) maxX = p.x
        }
        val cutX = (minX + maxX) * 0.5f

        val leftBar = sampleRoundedRect(
            left = 5.8f,
            top = 4.6f,
            right = 10.3f,
            bottom = 19.4f,
            radius = 1.35f,
            samplesPerSegment = 48,
        )
        val rightBar = sampleRoundedRect(
            left = 13.7f,
            top = 4.6f,
            right = 18.2f,
            bottom = 19.4f,
            radius = 1.35f,
            samplesPerSegment = 48,
        )
        val bars = listOf(leftBar, rightBar)
        val faceTopY = 6.2f
        val faceBottomY = 17.8f

        return List(2) { side ->
            val leftSide = side == 0
            val half = clipConvexPolygonAtX(playOutline, cutX, keepLeft = leftSide)
            var topCut = half.first()
            var bottomCut = half.first()
            var foundCut = false
            for (pt in half) {
                if (abs(pt.x - cutX) <= 1e-3f) {
                    if (!foundCut || pt.y < topCut.y) topCut = pt
                    if (!foundCut || pt.y > bottomCut.y) bottomCut = pt
                    foundCut = true
                }
            }
            val bar = bars[side]
            val faceX = if (leftSide) 10.3f else 13.7f
            val faceTop = Offset(faceX, faceTopY)
            val faceBottom = Offset(faceX, faceBottomY)

            val fromChain = if (leftSide) {
                resampleOuterChain(half, start = bottomCut, end = topCut, samples = PLAY_PAUSE_CONTOUR_SAMPLES)
            } else {
                resampleOuterChain(half, start = topCut, end = bottomCut, samples = PLAY_PAUSE_CONTOUR_SAMPLES)
            }
            val toChain = if (leftSide) {
                resampleOuterChain(bar, start = faceBottom, end = faceTop, samples = PLAY_PAUSE_CONTOUR_SAMPLES)
            } else {
                resampleOuterChain(bar, start = faceTop, end = faceBottom, samples = PLAY_PAUSE_CONTOUR_SAMPLES)
            }
            MorphContourPair(from = fromChain, to = toChain)
        }
    }

    internal fun interpolateInto(
        pair: MorphContourPair,
        fraction: Float,
        out: FloatArray,
    ) {
        val p = fraction.coerceIn(0f, 1f)
        val from = pair.from
        val to = pair.to
        val count = minOf(from.size, to.size, out.size)
        var i = 0
        while (i < count) {
            out[i] = from[i] + (to[i] - from[i]) * p
            i++
        }
    }

    private fun sampleRoundedRect(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radius: Float,
        samplesPerSegment: Int,
    ): List<Offset> = sampleRoundedPolygon(
        vertices = listOf(
            Offset(left, top),
            Offset(right, top),
            Offset(right, bottom),
            Offset(left, bottom),
        ),
        cornerRadius = radius,
        samplesPerSegment = samplesPerSegment,
    )

    private fun sampleRoundedPolygon(
        vertices: List<Offset>,
        cornerRadius: Float,
        samplesPerSegment: Int,
    ): List<Offset> {
        val n = vertices.size
        val result = ArrayList<Offset>(n * samplesPerSegment * 2)
        for (i in 0 until n) {
            val prev = vertices[(i + n - 1) % n]
            val curr = vertices[i]
            val next = vertices[(i + 1) % n]

            val v1x = prev.x - curr.x
            val v1y = prev.y - curr.y
            val len1 = hypot(v1x, v1y).coerceAtLeast(1e-4f)
            val u1x = v1x / len1
            val u1y = v1y / len1

            val v2x = next.x - curr.x
            val v2y = next.y - curr.y
            val len2 = hypot(v2x, v2y).coerceAtLeast(1e-4f)
            val u2x = v2x / len2
            val u2y = v2y / len2

            val dot = (u1x * u2x + u1y * u2y).coerceIn(-0.999f, 0.999f)
            val halfAngle = kotlin.math.acos(dot) * 0.5f
            val tanHalf = kotlin.math.tan(halfAngle).coerceAtLeast(1e-4f)
            val dist = minOf(cornerRadius / tanHalf, len1 * 0.42f, len2 * 0.42f)
            val actualR = dist * tanHalf

            val startPt = Offset(curr.x + u1x * dist, curr.y + u1y * dist)
            val endPt = Offset(curr.x + u2x * dist, curr.y + u2y * dist)

            // Bisector direction pointing inside the corner
            val bx = u1x + u2x
            val by = u1y + u2y
            val bLen = hypot(bx, by).coerceAtLeast(1e-4f)
            val centerDist = actualR / kotlin.math.sin(halfAngle).coerceAtLeast(1e-4f)
            val cx = curr.x + (bx / bLen) * centerDist
            val cy = curr.y + (by / bLen) * centerDist

            val startAngle = atan2(startPt.y - cy, startPt.x - cx)
            val endAngle = atan2(endPt.y - cy, endPt.x - cx)
            var sweep = endAngle - startAngle
            while (sweep > PI) sweep -= (2.0 * PI).toFloat()
            while (sweep < -PI) sweep += (2.0 * PI).toFloat()

            for (s in 0 until samplesPerSegment) {
                val frac = s.toFloat() / samplesPerSegment.toFloat()
                val angle = startAngle + sweep * frac
                result.add(Offset(cx + cos(angle) * actualR, cy + sin(angle) * actualR))
            }
            // Add midpoint anchors along straight edge to the next corner
            val nextPrev = vertices[(i + 1) % n]
            val nextNext = vertices[(i + 2) % n]
            val nv1x = curr.x - nextPrev.x
            val nv1y = curr.y - nextPrev.y
            val nLen1 = hypot(nv1x, nv1y).coerceAtLeast(1e-4f)
            val nv2x = nextNext.x - nextPrev.x
            val nv2y = nextNext.y - nextPrev.y
            val nLen2 = hypot(nv2x, nv2y).coerceAtLeast(1e-4f)
            val nDot = ((nv1x / nLen1) * (nv2x / nLen2) + (nv1y / nLen1) * (nv2y / nLen2)).coerceIn(-0.999f, 0.999f)
            val nHalf = kotlin.math.acos(nDot) * 0.5f
            val nDist = minOf(cornerRadius / kotlin.math.tan(nHalf).coerceAtLeast(1e-4f), nLen1 * 0.42f, nLen2 * 0.42f)
            val nextStart = Offset(nextPrev.x + (nv1x / nLen1) * nDist, nextPrev.y + (nv1y / nLen1) * nDist)

            for (s in 0 until samplesPerSegment) {
                val frac = s.toFloat() / samplesPerSegment.toFloat()
                result.add(
                    Offset(
                        endPt.x + (nextStart.x - endPt.x) * frac,
                        endPt.y + (nextStart.y - endPt.y) * frac,
                    ),
                )
            }
        }
        return ensureClockwise(result)
    }

    private fun ensureClockwise(points: List<Offset>): List<Offset> {
        var area = 0f
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            area += a.x * b.y - a.y * b.x
        }
        // In Android screen coordinates (+Y downward), positive shoelace sum is clockwise.
        return if (area < 0f) points.asReversed() else points
    }

    private fun clipConvexPolygonAtX(points: List<Offset>, cutX: Float, keepLeft: Boolean): List<Offset> {
        val out = ArrayList<Offset>(points.size)
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            val aIn = if (keepLeft) a.x <= cutX else a.x >= cutX
            val bIn = if (keepLeft) b.x <= cutX else b.x >= cutX
            if (aIn) out.add(a)
            if (aIn != bIn) {
                val denom = b.x - a.x
                val t = if (abs(denom) > 1e-6f) (cutX - a.x) / denom else 0f
                out.add(Offset(cutX, a.y + (b.y - a.y) * t))
            }
        }
        return out
    }

    private fun resampleOuterChain(
        polygon: List<Offset>,
        start: Offset,
        end: Offset,
        samples: Int,
    ): FloatArray {
        fun nearestIdx(target: Offset): Int {
            var best = 0
            var bestDist = Float.POSITIVE_INFINITY
            for (i in polygon.indices) {
                val dx = polygon[i].x - target.x
                val dy = polygon[i].y - target.y
                val d = dx * dx + dy * dy
                if (d < bestDist) {
                    bestDist = d
                    best = i
                }
            }
            return best
        }

        val chain = ArrayList<Offset>(polygon.size + 2)
        chain.add(start)
        var idx = nearestIdx(start)
        val endIdx = nearestIdx(end)
        var guard = 0
        while (idx != endIdx && guard < polygon.size) {
            chain.add(polygon[idx])
            idx = (idx + 1) % polygon.size
            guard++
        }
        chain.add(end)

        val distances = FloatArray(chain.size)
        for (i in 1 until chain.size) {
            val dx = chain[i].x - chain[i - 1].x
            val dy = chain[i].y - chain[i - 1].y
            distances[i] = distances[i - 1] + sqrt(dx * dx + dy * dy)
        }
        val total = distances.last().coerceAtLeast(1e-5f)
        val out = FloatArray(samples * 2)
        var seg = 1
        for (j in 0 until samples) {
            val targetDist = total * j / (samples - 1).coerceAtLeast(1)
            while (seg < distances.size - 1 && distances[seg] < targetDist) {
                seg++
            }
            val span = distances[seg] - distances[seg - 1]
            val frac = if (span > 1e-6f) ((targetDist - distances[seg - 1]) / span).coerceIn(0f, 1f) else 0f
            out[2 * j] = chain[seg - 1].x + (chain[seg].x - chain[seg - 1].x) * frac
            out[2 * j + 1] = chain[seg - 1].y + (chain[seg].y - chain[seg - 1].y) * frac
        }
        return out
    }
}

@Stable
internal class PlayPauseContourMotion(
    initialPlaying: Boolean,
) {
    val morph = Animatable(if (initialPlaying) 1f else 0f, visibilityThreshold = PLAY_PAUSE_MORPH_THRESHOLD)
    val pulse = Animatable(1f, visibilityThreshold = PLAY_PAUSE_MORPH_THRESHOLD)
    var previousPlaying = initialPlaying
    var morphVelocity = 0f
    var pulseVelocity = 0f
}

@Composable
internal fun rememberPlayPauseContourMotion(
    isPlaying: Boolean,
    reduceAnimation: Boolean,
): PlayPauseContourMotion {
    val motion = remember { PlayPauseContourMotion(isPlaying) }
    val currentReduce by rememberUpdatedState(reduceAnimation)

    LaunchedEffect(isPlaying, reduceAnimation) {
        val changed = isPlaying != motion.previousPlaying
        motion.previousPlaying = isPlaying
        val target = if (isPlaying) 1f else 0f
        if (!changed || currentReduce) {
            motion.morph.snapTo(target)
            motion.pulse.snapTo(1f)
            motion.morphVelocity = 0f
            motion.pulseVelocity = 0f
            return@LaunchedEffect
        }
        coroutineScope {
            launch {
                motion.morph.animateTo(
                    targetValue = target,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioLowBouncy,
                        stiffness = Spring.StiffnessLow,
                        visibilityThreshold = PLAY_PAUSE_MORPH_THRESHOLD,
                    ),
                    initialVelocity = motion.morphVelocity,
                ) {
                    motion.morphVelocity = velocity
                }
                motion.morphVelocity = 0f
            }
            launch {
                launch {
                    motion.pulse.animateTo(
                        targetValue = PLAY_PAUSE_DIP_SCALE,
                        animationSpec = spring(
                            dampingRatio = PLAY_PAUSE_DIP_DAMPING,
                            stiffness = PLAY_PAUSE_DIP_STIFFNESS,
                            visibilityThreshold = PLAY_PAUSE_MORPH_THRESHOLD,
                        ),
                        initialVelocity = motion.pulseVelocity,
                    ) {
                        motion.pulseVelocity = velocity
                    }
                }
                snapshotFlow {
                    abs(motion.pulse.value - PLAY_PAUSE_DIP_SCALE) <= PLAY_PAUSE_DIP_RETURN_THRESHOLD
                }.first { it }
                motion.pulse.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = PLAY_PAUSE_RETURN_DAMPING,
                        stiffness = PLAY_PAUSE_RETURN_STIFFNESS,
                        visibilityThreshold = PLAY_PAUSE_MORPH_THRESHOLD,
                    ),
                    initialVelocity = motion.pulseVelocity,
                ) {
                    motion.pulseVelocity = velocity
                }
                motion.pulseVelocity = 0f
            }
        }
    }
    return motion
}

/**
 * Draws the true 256-sample morphing Play <-> Pause vector contour with velocity-preserving
 * pinch-rebound scale and optional API 31+ in-layer mid-transition Gaussian blur (never toggling
 * `Modifier.blur` dynamically).
 */
@Composable
internal fun PlayPauseMorphGlyph(
    isPlaying: Boolean,
    tint: Color,
    contentDescription: String,
    reduceAnimation: Boolean,
    modifier: Modifier = Modifier,
    enableBlurMorph: Boolean = false,
) {
    val motion = rememberPlayPauseContourMotion(isPlaying = isPlaying, reduceAnimation = reduceAnimation)
    val contours = remember { PlayPauseContourGeometry.contours }
    val path = remember { Path() }
    val scratch = remember { FloatArray(PLAY_PAUSE_CONTOUR_SAMPLES * 2) }

    Canvas(
        modifier = modifier
            .semantics { this.contentDescription = contentDescription }
            .graphicsLayer {
                val pulse = if (reduceAnimation) 1f else motion.pulse.value
                scaleX = pulse
                scaleY = pulse
                if (enableBlurMorph && !reduceAnimation && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val p = motion.morph.value.coerceIn(0f, 1f)
                    val mid = 1f - abs(p * 2f - 1f)
                    val blurPx = mid * 5.5f * density
                    renderEffect = if (blurPx > 0.6f) {
                        BlurEffect(blurPx, blurPx, TileMode.Decal)
                    } else {
                        null
                    }
                }
            },
    ) {
        val p = if (reduceAnimation) {
            if (isPlaying) 1f else 0f
        } else {
            motion.morph.value.coerceIn(0f, 1f)
        }
        path.rewind()
        for (pair in contours) {
            PlayPauseContourGeometry.interpolateInto(pair, p, scratch)
            var i = 0
            while (i < scratch.size) {
                val x = scratch[i]
                val y = scratch[i + 1]
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                i += 2
            }
            path.close()
        }
        scale(
            scaleX = size.width / PLAY_PAUSE_VIEWPORT,
            scaleY = size.height / PLAY_PAUSE_VIEWPORT,
            pivot = Offset.Zero,
        ) {
            drawPath(path = path, color = tint)
        }
    }
}
