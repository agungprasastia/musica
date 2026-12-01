package com.music.musica.ui.player

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Critically damped Apple Music sheet settle spring (`DampingRatioNoBouncy`, stiffness `195f`):
 * leaves briskly under finger momentum and settles gracefully with zero overshoot.
 */
internal const val PLAYER_SLIDE_STIFFNESS = 195f
internal const val PLAYER_SLIDE_SETTLED_PX = 0.5f

/** Upward pull multiplier on the compact MiniPlayer so a relaxed thumb lift opens smoothly. */
internal const val MINI_PLAYER_PULL_BIAS = 1.5f

/** Pull-up contract connecting the MiniPlayer gesture surface to [PlayerSheetMotion]. */
interface MiniPlayerPull {
    fun drag(deltaPx: Float)
    fun release(velocityPxPerSec: Float)
}

/**
 * Pure release decision for open vs close: a deliberate velocity flick decides immediately;
 * otherwise position past the midpoint decides.
 */
internal fun shouldOpenPlayerOnRelease(
    offsetPx: Float,
    travelPx: Float,
    velocityPxPerSec: Float,
    flingVelocityPxPerSec: Float,
): Boolean {
    if (travelPx <= 0f) return false
    if (abs(velocityPxPerSec) >= flingVelocityPxPerSec) {
        return velocityPxPerSec < 0f
    }
    return offsetPx < travelPx * 0.5f
}

/**
 * Combines instantaneous tracker velocity with whole-gesture average speed so very short, fast
 * thumb flicks (where Android's [androidx.compose.ui.input.pointer.util.VelocityTracker] can
 * report near-zero on lift) still carry authentic flick momentum.
 */
internal fun effectiveReleaseVelocity(
    trackerVelocity: Float,
    startOffsetPx: Float,
    endOffsetPx: Float,
    elapsedNanos: Long,
): Float {
    val average = if (elapsedNanos > 1_000_000L) {
        (endOffsetPx - startOffsetPx) / (elapsedNanos / 1e9f)
    } else {
        0f
    }
    return if (abs(average) > abs(trackerVelocity)) average else trackerVelocity
}

/**
 * Single continuous physics coordinator (`0f..travelPx`) driving tap-to-open, continuous MiniPlayer
 * upward pull, interactive NowPlaying downward drag, interruptible mid-flight reopen, and touch
 * pass-through while closing.
 */
@Stable
class PlayerSheetMotion(
    private val scope: CoroutineScope,
    val dock: PlayerDock,
    private val reduceMotion: () -> Boolean,
    private val onExpandedChanged: (Boolean) -> Unit,
) : MiniPlayerPull {
    /** True while [NowPlayingSheet] should remain mounted in composition. */
    var isVisible by mutableStateOf(false)
        private set

    /**
     * True while the sheet is gliding down toward closed. While closing, pointer handlers on the
     * sheet yield so touches pass straight through to the underlying page without waiting for
     * the tail of the spring.
     */
    var isClosing by mutableStateOf(false)
        private set

    /** Sheet vertical offset below open (`0f` = open, `travelPx` = closed, `NaN` = unmounted). */
    var offsetPx by mutableFloatStateOf(Float.NaN)
        private set

    /** Container height in pixels; synced into [PlayerDock.sheetTravel]. */
    var travelPx: Float = 0f
        set(value) {
            val safe = value.coerceAtLeast(0f)
            field = safe
            dock.sheetTravel = safe
            if (isVisible && !offsetPx.isNaN() && safe > 0f && offsetPx > safe) {
                offsetPx = safe
            }
        }

    /** Velocity threshold in px/s that qualifies as a flick gesture. */
    var flingVelocityPx: Float = 2_400f

    private var settleJob: Job? = null
    private var pullStartOffset: Float = 0f
    private var pullStartNanos: Long = 0L

    init {
        dock.sheetOffset = { offsetPx }
    }

    private fun currentTravel(): Float = travelPx.coerceAtLeast(1f)

    fun currentOffsetPx(): Float = offsetPx.takeUnless { it.isNaN() } ?: currentTravel()

    /** Opens on tap, or seamlessly reverses a mid-flight close back up to fully open. */
    fun open() {
        val travel = currentTravel()
        if (reduceMotion()) {
            settleJob?.cancel()
            isClosing = false
            offsetPx = 0f
            isVisible = true
            onExpandedChanged(true)
            return
        }
        if (isVisible) {
            if (isClosing || currentOffsetPx() > 0.5f) {
                settleJob?.cancel()
                isClosing = false
                onExpandedChanged(true)
                val from = currentOffsetPx()
                settleJob = scope.launch {
                    slide(from = from, to = 0f, initialVelocity = 0f)
                }
            }
            return
        }
        settleJob?.cancel()
        isClosing = false
        offsetPx = travel
        isVisible = true
        onExpandedChanged(true)
        settleJob = scope.launch {
            // Yield one composition/layout frame so NowPlayingSheet attaches before starting flight.
            withFrameNanos { }
            slide(from = travel, to = 0f, initialVelocity = 0f)
        }
    }

    /** Closes smoothly from the current offset, ignoring duplicate close triggers while closing. */
    fun close(initialVelocityPx: Float = 0f) {
        if (!isVisible || isClosing) return
        if (reduceMotion()) {
            snapClosed()
            return
        }
        isClosing = true
        onExpandedChanged(false)
        settleJob?.cancel()
        val from = currentOffsetPx()
        val travel = currentTravel()
        settleJob = scope.launch {
            slide(from = from, to = travel, initialVelocity = initialVelocityPx.coerceAtLeast(0f))
            finishClosed()
        }
    }

    /** Immediately collapses and unmounts (e.g. when playback stops or queue clears). */
    fun snapClosed() {
        settleJob?.cancel()
        isClosing = false
        isVisible = false
        offsetPx = Float.NaN
        dock.attached = false
        onExpandedChanged(false)
    }

    /** Restores expanded state across configuration changes without replaying entry flight. */
    fun syncRestoredExpanded(expanded: Boolean) {
        if (expanded && !isVisible) {
            settleJob?.cancel()
            isClosing = false
            offsetPx = 0f
            isVisible = true
        } else if (!expanded && isVisible && !isClosing) {
            snapClosed()
        }
    }

    override fun drag(deltaPx: Float) {
        val travel = currentTravel()
        if (!isVisible) {
            if (deltaPx >= 0f) return
            settleJob?.cancel()
            isClosing = false
            offsetPx = travel
            pullStartOffset = travel
            pullStartNanos = System.nanoTime()
            isVisible = true
        } else if (isClosing) {
            settleJob?.cancel()
            isClosing = false
            pullStartOffset = currentOffsetPx()
            pullStartNanos = System.nanoTime()
        } else {
            settleJob?.cancel()
        }
        val next = (currentOffsetPx() + deltaPx * MINI_PLAYER_PULL_BIAS).coerceIn(0f, travel)
        offsetPx = next
    }

    override fun release(velocityPxPerSec: Float) {
        if (!isVisible) return
        val travel = currentTravel()
        val endOffset = currentOffsetPx()
        val speed = effectiveReleaseVelocity(
            trackerVelocity = velocityPxPerSec * MINI_PLAYER_PULL_BIAS,
            startOffsetPx = pullStartOffset,
            endOffsetPx = endOffset,
            elapsedNanos = System.nanoTime() - pullStartNanos,
        )
        val open = shouldOpenPlayerOnRelease(
            offsetPx = endOffset,
            travelPx = travel,
            velocityPxPerSec = speed,
            flingVelocityPxPerSec = flingVelocityPx,
        )
        settleAfterDrag(open = open, from = endOffset, velocity = speed)
    }

    /** Begins an interactive downward drag directly on the open [NowPlayingSheet]. */
    fun beginSheetDrag() {
        if (!isVisible) return
        settleJob?.cancel()
        isClosing = false
        pullStartOffset = currentOffsetPx()
        pullStartNanos = System.nanoTime()
    }

    /** Updates sheet offset synchronously during a downward drag inside [NowPlayingSheet]. */
    fun dragSheetBy(deltaPx: Float) {
        if (!isVisible) return
        val travel = currentTravel()
        offsetPx = (currentOffsetPx() + deltaPx).coerceIn(0f, travel)
    }

    /** Settles a sheet downward drag into open or closed while preserving finger velocity. */
    fun endSheetDrag(velocityPxPerSec: Float, dismissDistanceThresholdPx: Float) {
        if (!isVisible) return
        val travel = currentTravel()
        val endOffset = currentOffsetPx()
        val speed = effectiveReleaseVelocity(
            trackerVelocity = velocityPxPerSec,
            startOffsetPx = pullStartOffset,
            endOffsetPx = endOffset,
            elapsedNanos = System.nanoTime() - pullStartNanos,
        )
        val dismiss = endOffset >= dismissDistanceThresholdPx ||
            (endOffset > 24f && speed >= flingVelocityPx) ||
            !shouldOpenPlayerOnRelease(endOffset, travel, speed, flingVelocityPx)
        settleAfterDrag(open = !dismiss, from = endOffset, velocity = speed)
    }

    fun cancelSheetDrag() {
        if (!isVisible) return
        settleAfterDrag(open = true, from = currentOffsetPx(), velocity = 0f)
    }

    private fun settleAfterDrag(open: Boolean, from: Float, velocity: Float) {
        val travel = currentTravel()
        if (reduceMotion()) {
            if (open) {
                offsetPx = 0f
                isClosing = false
                onExpandedChanged(true)
            } else {
                snapClosed()
            }
            return
        }
        isClosing = !open
        onExpandedChanged(open)
        settleJob?.cancel()
        settleJob = scope.launch {
            slide(
                from = from,
                to = if (open) 0f else travel,
                initialVelocity = velocity,
            )
            if (!open) {
                finishClosed()
            }
        }
    }

    private suspend fun slide(from: Float, to: Float, initialVelocity: Float) {
        val travel = currentTravel()
        animate(
            initialValue = from,
            targetValue = to,
            initialVelocity = initialVelocity,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = PLAYER_SLIDE_STIFFNESS,
                visibilityThreshold = PLAYER_SLIDE_SETTLED_PX,
            ),
        ) { value, _ ->
            offsetPx = value.coerceIn(0f, travel)
        }
        offsetPx = to.coerceIn(0f, travel)
    }

    private fun finishClosed() {
        isClosing = false
        isVisible = false
        offsetPx = Float.NaN
        dock.attached = false
    }
}
