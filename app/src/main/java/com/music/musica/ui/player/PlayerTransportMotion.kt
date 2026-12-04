package com.music.musica.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.isFinished
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.musica.R

private const val PLAY_PRESS_SCALE = 0.90f
private const val PLAY_SPRING_DAMPING = 0.68f
private const val PLAY_SPRING_STIFFNESS = 170f
private const val SKIP_CONVEYOR_MS = 600
private const val SKIP_FRONT_GONE = 0.35f
private const val SKIP_SETTLED = 0.90f
private const val SKIP_NEW_ONSET = 0.28f
private const val SKIP_MAX_START_SLOPE = 2f
private const val FULL_BLEED_FADE_FRACTION = 0.42f

internal fun smootherStepCurve(t: Float): Float {
    val c = t.coerceIn(0f, 1f)
    return c * c * c * (c * (c * 6f - 15f) + 10f)
}

/** Keep the interrupted cycle and at most one pending cycle so rapid skips never build a backlog. */
internal fun nextSkipTargetCycles(currentCycles: Float, existingTarget: Float): Float {
    val boundary = currentCycles - (currentCycles % 1f) + 1f
    return if (currentCycles < existingTarget) boundary + 1f else boundary
}

private val FULL_BLEED_BOTTOM_FADE_BRUSH: Brush = Brush.verticalGradient(
    colorStops = arrayOf(
        0f to Color.Black,
        *Array(16) { idx ->
            val local = idx / 15f
            val fadeStart = (1f - FULL_BLEED_FADE_FRACTION).coerceIn(0f, 0.99f)
            val pos = fadeStart + local * (1f - fadeStart)
            val alpha = 1f - smootherStepCurve(local)
            pos to Color.Black.copy(alpha = alpha)
        },
    ),
)

/**
 * 16-stop `smootherStep` `DstIn` alpha fade across the bottom `42%` of full-bleed cover artwork.
 * Tightens seamlessly to zero fade as [collapseProgress] moves `0f -> 1f` so the collapsed 54dp
 * header thumbnail renders completely crisp. Reuses a prebuilt steady-state [Brush] at `fadeAmount == 1f`
 * so playback frames incur zero per-frame gradient allocations.
 */
internal fun Modifier.artworkBottomFade(
    enabled: Boolean,
    collapseProgress: () -> Float,
): Modifier {
    if (!enabled) return this
    return this
        .graphicsLayer {
            compositingStrategy = CompositingStrategy.Offscreen
        }
        .drawWithContent {
            drawContent()
            val p = collapseProgress().coerceIn(0f, 1f)
            val fadeAmount = (1f - p * 1.45f).coerceIn(0f, 1f)
            if (fadeAmount <= 0.005f) return@drawWithContent
            val brush = if (fadeAmount >= 0.999f) {
                FULL_BLEED_BOTTOM_FADE_BRUSH
            } else {
                val fadeFraction = FULL_BLEED_FADE_FRACTION * fadeAmount
                val fadeStart = (1f - fadeFraction).coerceIn(0f, 0.99f)
                val stops = Array(16) { idx ->
                    val local = idx / 15f
                    val pos = fadeStart + local * (1f - fadeStart)
                    val alpha = 1f - smootherStepCurve(local) * fadeAmount
                    pos to Color.Black.copy(alpha = alpha)
                }
                Brush.verticalGradient(
                    colorStops = arrayOf(0f to Color.Black, *stops),
                    startY = 0f,
                    endY = size.height,
                )
            }
            drawRect(
                brush = brush,
                blendMode = BlendMode.DstIn,
            )
        }
}

/**
 * Tactile Play/Pause button (`70.dp` contour-morph glyph in a `78.dp` hit zone):
 * - Spring press scale (`0.90f`, damping `0.68f`, stiffness `170f`)
 * - Feathered radial circular press halo disc
 * - True 256-sample vector contour morph + pinch-rebound pulse + API 31+ in-layer blur morph
 */
@Composable
internal fun TactilePlayPauseButton(
    isPlaying: Boolean,
    isBuffering: Boolean,
    reduceAnimation: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    val pressScale by animateFloatAsState(
        targetValue = if (pressed) PLAY_PRESS_SCALE else 1f,
        animationSpec = if (reduceAnimation) {
            tween(0)
        } else {
            spring(dampingRatio = PLAY_SPRING_DAMPING, stiffness = PLAY_SPRING_STIFFNESS)
        },
        label = "play_press_scale",
    )
    val discAlpha by animateFloatAsState(
        targetValue = if (pressed) 0.16f else 0f,
        animationSpec = tween(durationMillis = if (pressed) 55 else 150),
        label = "play_press_disc",
    )

    val playLabel = stringResource(if (isPlaying) R.string.action_pause else R.string.action_play)

    Box(
        modifier = modifier
            .size(78.dp)
            .drawWithCache {
                val radius = size.minDimension * 0.48f
                val brush = Brush.radialGradient(
                    0f to Color.White,
                    0.90f to Color.White,
                    1f to Color.Transparent,
                    center = Offset(size.width * 0.5f, size.height * 0.5f),
                    radius = radius,
                )
                onDrawBehind {
                    val a = discAlpha
                    if (a > 0.005f) {
                        drawCircle(brush = brush, radius = radius, alpha = a)
                    }
                }
            }
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClickLabel = playLabel,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (isBuffering) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 3.dp,
                modifier = Modifier.size(34.dp),
            )
        } else {
            PlayPauseMorphGlyph(
                isPlaying = isPlaying,
                tint = Color.White,
                contentDescription = playLabel,
                reduceAnimation = reduceAnimation,
                enableBlurMorph = true,
                modifier = Modifier.size(64.dp),
            )
        }
    }
}

/**
 * Tactile double-arrowhead Skip button with `AnimationState` + monotone cubic Hermite velocity
 * continuation across rapid taps:
 * - Front arrowhead shrinks out forward (`0..0.35`)
 * - Back arrowhead glides into the front slot on a smooth cubic Hermite trip (`0..0.90`)
 * - New arrowhead grows into the back slot (`0.28..0.90`)
 */
@Composable
internal fun SkipConveyorButton(
    isNext: Boolean,
    contentDescription: String,
    reduceAnimation: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconSize: Dp = 53.dp,
    hitSize: Dp = 64.dp,
    tint: Color = Color.White,
    showPressDisc: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    var cycles by remember { mutableStateOf(AnimationState(0f)) }
    var targetCycles by remember { mutableFloatStateOf(0f) }
    var triggerCount by remember { mutableIntStateOf(0) }

    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = if (reduceAnimation) tween(0) else spring(dampingRatio = 0.72f, stiffness = 260f),
        label = "skip_press_scale",
    )
    val discAlpha by animateFloatAsState(
        targetValue = if (pressed && showPressDisc) 0.14f else 0f,
        animationSpec = tween(durationMillis = if (pressed) 50 else 130),
        label = "skip_press_disc",
    )

    LaunchedEffect(triggerCount, reduceAnimation) {
        val target = targetCycles
        val distance = target - cycles.value
        if (reduceAnimation) {
            cycles = AnimationState(target)
        } else if (distance > 0.001f) {
            val continuing = !cycles.isFinished
            val velocity = if (continuing && cycles.velocity > 0f) {
                cycles.velocity
            } else {
                distance * 1000f / SKIP_CONVEYOR_MS
            }
            val duration = minOf(
                SKIP_CONVEYOR_MS,
                (SKIP_MAX_START_SLOPE * distance * 1000f / velocity).toInt(),
            ).coerceAtLeast(1)
            val slope = (velocity * duration / (distance * 1000f)).coerceIn(0f, SKIP_MAX_START_SLOPE)
            cycles.animateTo(
                targetValue = target,
                animationSpec = tween(
                    durationMillis = duration,
                    easing = Easing { t ->
                        (slope - 1f) * t * t * t + 2f * (1f - slope) * t * t + slope * t
                    },
                ),
                sequentialAnimation = continuing,
            )
        }
    }

    val arrowPath = remember { Path() }

    Box(
        modifier = modifier
            .size(hitSize)
            .semantics { this.contentDescription = contentDescription }
            .drawWithCache {
                val radius = size.minDimension * 0.47f
                val brush = Brush.radialGradient(
                    0f to tint,
                    0.90f to tint,
                    1f to Color.Transparent,
                    center = Offset(size.width * 0.5f, size.height * 0.5f),
                    radius = radius,
                )
                onDrawBehind {
                    val a = discAlpha
                    if (showPressDisc && a > 0.005f) {
                        drawCircle(brush = brush, radius = radius, alpha = a)
                    }
                }
            }
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClickLabel = contentDescription,
                onClick = {
                    if (!reduceAnimation) {
                        targetCycles = nextSkipTargetCycles(cycles.value, targetCycles)
                        triggerCount++
                    }
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier
                .size(iconSize)
                .graphicsLayer {
                    scaleY = 0.85f
                    if (!isNext) scaleX = -1f
                },
        ) {
            val w = size.width
            val h = size.height
            val triW = w * 0.40f
            val triH = h * 0.62f
            val cy = h * 0.5f
            val backCx = w * 0.30f
            val frontCx = w * 0.68f
            val step = frontCx - backCx
            val p = cycles.value % 1f

            fun drawArrowhead(cx: Float, scale: Float, alpha: Float) {
                if (scale <= 0.02f || alpha <= 0.02f) return
                arrowPath.reset()
                val hw = triW * 0.5f
                val hh = triH * 0.5f
                val corner = hh * 0.14f
                arrowPath.moveTo(cx - hw, cy - hh + corner)
                arrowPath.quadraticTo(cx - hw, cy - hh, cx - hw + corner, cy - hh + corner * 0.5f)
                arrowPath.lineTo(cx + hw - corner, cy - corner * 0.6f)
                arrowPath.quadraticTo(cx + hw, cy, cx + hw - corner, cy + corner * 0.6f)
                arrowPath.lineTo(cx - hw + corner, cy + hh - corner * 0.5f)
                arrowPath.quadraticTo(cx - hw, cy + hh, cx - hw, cy + hh - corner)
                arrowPath.close()
                withTransform({
                    scale(scaleX = scale, scaleY = scale, pivot = Offset(cx, cy))
                }) {
                    drawPath(path = arrowPath, color = tint.copy(alpha = alpha * tint.alpha))
                }
            }

            if (p <= 0.001f || p >= SKIP_SETTLED) {
                drawArrowhead(backCx, 1f, 1f)
                drawArrowhead(frontCx, 1f, 1f)
            } else {
                val contraction = (p / SKIP_FRONT_GONE).coerceIn(0f, 1f)
                val frontSmooth = contraction * contraction * (3f - 2f * contraction)
                val frontScale = 1f - frontSmooth
                val c2 = contraction * contraction
                val frontAlpha = 1f - c2 * c2 * (3f - 2f * c2)

                val tTravel = (p / SKIP_SETTLED).coerceIn(0f, 1f)
                val survivorTravel = tTravel + tTravel * tTravel * (1f - tTravel)

                val tGrow = ((p - SKIP_NEW_ONSET) / (SKIP_SETTLED - SKIP_NEW_ONSET)).coerceIn(0f, 1f)
                val growth = tGrow * tGrow * (3f - 2f * tGrow)

                drawArrowhead(
                    cx = frontCx + step * 0.14f * frontSmooth,
                    scale = frontScale,
                    alpha = frontAlpha,
                )
                drawArrowhead(
                    cx = backCx + step * survivorTravel,
                    scale = 1f,
                    alpha = 1f,
                )
                drawArrowhead(
                    cx = backCx - step * 0.14f * (1f - growth),
                    scale = growth,
                    alpha = growth,
                )
            }
        }
    }
}

/**
 * Horizontal swipe metadata slide for track title & artist credits:
 * tracks live drag offset 1:1 and animates a crisp directional slide whenever [trackKey] changes.
 */
@Composable
internal fun SongInfoTransition(
    trackKey: String,
    dragOffsetPx: () -> Float,
    lastSwipeDirection: Int,
    reduceAnimation: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val settleOffset = remember { Animatable(0f) }
    var previousKey by remember { mutableStateOf(trackKey) }

    LaunchedEffect(trackKey) {
        if (previousKey != trackKey) {
            previousKey = trackKey
            if (!reduceAnimation && lastSwipeDirection != 0) {
                val enterFrom = if (lastSwipeDirection < 0) 64f else -64f
                settleOffset.snapTo(enterFrom)
                settleOffset.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
                )
            } else {
                settleOffset.snapTo(0f)
            }
        }
    }

    Box(
        modifier = modifier.graphicsLayer {
            val drag = dragOffsetPx() * 0.45f
            val totalX = drag + settleOffset.value
            translationX = totalX
            val fade = (1f - (kotlin.math.abs(totalX) / 260f)).coerceIn(0.35f, 1f)
            alpha = fade
        },
    ) {
        content()
    }
}
