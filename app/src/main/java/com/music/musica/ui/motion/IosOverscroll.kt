package com.music.musica.ui.motion

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

internal const val IOS_RUBBER_BAND_CONSTANT = 0.55f
private const val FALLBACK_CONTAINER_PX = 2_000f
private const val MAX_BOUNCE_VELOCITY = 10_000f
private const val HIGH_VELOCITY_THRESHOLD = 5_000f
private const val NORMAL_BOUNCE_STIFFNESS = 247f
private const val FAST_BOUNCE_STIFFNESS = 130f

/**
 * UIKit UIScrollView self-limiting rubber-band curve:
 * `(1 - 1 / (d * c / dim + 1)) * dim / c` with `c = 0.55`.
 */
internal fun computeRubberBandOffset(rawDistance: Float, containerPx: Float): Float {
    if (!rawDistance.isFinite() || rawDistance == 0f) return 0f
    val dimension = if (containerPx.isFinite() && containerPx > 0f) containerPx else FALLBACK_CONTAINER_PX
    val distance = abs(rawDistance)
    val banded = (1f - 1f / (distance * IOS_RUBBER_BAND_CONSTANT / dimension + 1f)) *
        dimension / IOS_RUBBER_BAND_CONSTANT
    return banded * sign(rawDistance)
}

/**
 * Apple Music / UIScrollView-style rubber-band overscroll for Compose scroll containers:
 * - Resists drag asymptotically without stretching text/images like Android's stretch overscroll.
 * - Critically damps back to rest on release (`DampingRatioNoBouncy`) with velocity-adapted stiffness.
 * - Immediately catchable by a new finger touch mid-settle.
 * - Translates purely inside `placeWithLayer` (zero recomposition per frame).
 */
private class IosOverscrollEffect : OverscrollEffect {
    private val rawPullX = mutableFloatStateOf(0f)
    private val rawPullY = mutableFloatStateOf(0f)
    private var containerWidthPx = 0f
    private var containerHeightPx = 0f
    private var settleJobs: List<Job> = emptyList()

    override val isInProgress: Boolean
        get() = rawPullX.floatValue != 0f || rawPullY.floatValue != 0f

    override fun applyToScroll(
        delta: Offset,
        source: NestedScrollSource,
        performScroll: (Offset) -> Offset,
    ): Offset {
        if (source == NestedScrollSource.UserInput) stopSettling()

        val paidX = payDown(rawPullX, delta.x)
        val paidY = payDown(rawPullY, delta.y)
        val remaining = Offset(delta.x - paidX, delta.y - paidY)
        val consumed = performScroll(remaining)
        val leftover = remaining - consumed

        var stretchedX = 0f
        var stretchedY = 0f
        if (source == NestedScrollSource.UserInput) {
            if (leftover.x != 0f) {
                rawPullX.floatValue += leftover.x
                stretchedX = leftover.x
            }
            if (leftover.y != 0f) {
                rawPullY.floatValue += leftover.y
                stretchedY = leftover.y
            }
        }
        return Offset(consumed.x + paidX + stretchedX, consumed.y + paidY + stretchedY)
    }

    override suspend fun applyToFling(
        velocity: Velocity,
        performFling: suspend (Velocity) -> Velocity,
    ) {
        val consumed = performFling(velocity)
        val leftover = velocity - consumed
        stopSettling()
        if (!isInProgress && leftover == Velocity.Zero) return

        coroutineScope {
            val jobs = listOf(
                launch { settle(rawPullX, leftover.x) },
                launch { settle(rawPullY, leftover.y) },
            )
            settleJobs = jobs
            jobs.forEach { it.join() }
            if (settleJobs === jobs) settleJobs = emptyList()
        }
    }

    private fun stopSettling() {
        if (settleJobs.isEmpty()) return
        settleJobs.forEach { it.cancel() }
        settleJobs = emptyList()
    }

    private fun payDown(pull: MutableFloatState, delta: Float): Float {
        val current = pull.floatValue
        if (current == 0f || delta == 0f || sign(current) == sign(delta)) return 0f
        val target = current + delta
        val next = if (sign(target) != sign(current)) 0f else target
        pull.floatValue = next
        return next - current
    }

    private suspend fun settle(pull: MutableFloatState, leftoverVelocity: Float) {
        if (pull.floatValue == 0f && leftoverVelocity == 0f) return
        val velocity = leftoverVelocity.coerceIn(-MAX_BOUNCE_VELOCITY, MAX_BOUNCE_VELOCITY)
        val job = currentCoroutineContext()[Job]
        animate(
            initialValue = pull.floatValue,
            targetValue = 0f,
            initialVelocity = velocity,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = if (abs(velocity) > HIGH_VELOCITY_THRESHOLD) {
                    FAST_BOUNCE_STIFFNESS
                } else {
                    NORMAL_BOUNCE_STIFFNESS
                },
            ),
        ) { value, _ ->
            if (job?.isActive != false) pull.floatValue = value
        }
    }

    override val node: DelegatableNode = IosOverscrollNode(
        offsetX = { computeRubberBandOffset(rawPullX.floatValue, containerWidthPx) },
        offsetY = { computeRubberBandOffset(rawPullY.floatValue, containerHeightPx) },
        onMeasured = { w, h ->
            containerWidthPx = w
            containerHeightPx = h
        },
    )
}

private class IosOverscrollNode(
    private val offsetX: () -> Float,
    private val offsetY: () -> Float,
    private val onMeasured: (Float, Float) -> Unit,
) : Modifier.Node(), LayoutModifierNode {
    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        onMeasured(
            (if (constraints.hasBoundedWidth) constraints.maxWidth else placeable.width).toFloat(),
            (if (constraints.hasBoundedHeight) constraints.maxHeight else placeable.height).toFloat(),
        )
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) {
                translationX = offsetX()
                translationY = offsetY()
            }
        }
    }
}

private data object IosOverscrollFactory : OverscrollFactory {
    override fun createOverscrollEffect(): OverscrollEffect = IosOverscrollEffect()
}

/**
 * Provides iOS rubber-band overscroll across all descendant scrollable containers when [enabled],
 * or disables overscroll entirely (`null`) when Reduce Animation is active.
 */
@Composable
fun rememberIosOverscrollFactory(enabled: Boolean = true): OverscrollFactory? =
    remember(enabled) { if (enabled) IosOverscrollFactory else null }
