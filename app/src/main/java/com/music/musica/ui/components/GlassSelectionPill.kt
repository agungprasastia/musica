package com.music.musica.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.music.musica.ui.components.backdrop.Api33Shaders
import com.music.musica.ui.components.backdrop.AppBackdropLayer
import com.music.musica.ui.components.backdrop.LocalAppBackdrop
import com.music.musica.ui.components.backdrop.LocalGlassPerformanceMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sign

/** How much taller than its resting slot the pill inflates while lifted during travel or scrub. */
internal val PILL_GROW_HEIGHT = 9.dp
private val PILL_LENS_HEIGHT = 12.dp
private val PILL_LENS_AMOUNT = 14.dp

/**
 * Pure semi-implicit Euler 1/240s substepped spring integrator — stable across arbitrary frame
 * drops and directly JVM unit-testable.
 */
internal fun stepSpringEuler(
    x: Double,
    vel: Double,
    target: Double,
    dt: Double,
    stiffness: Double,
    damping: Double,
): Pair<Double, Double> {
    var remaining = dt.coerceIn(0.0, 0.1)
    var px = x
    var pv = vel
    while (remaining > 0.0) {
        val step = if (remaining > 1.0 / 240.0) 1.0 / 240.0 else remaining
        val accel = -stiffness * (px - target) - damping * pv
        pv += accel * step
        px += pv * step
        remaining -= step
    }
    return px to pv
}

/**
 * Pure 2nd-derivative acceleration squash model tuned in dp/s² (±12% max deformation):
 * stretches wide and flat on launch, squashes narrow and tall while braking.
 */
internal class PillSquashModel {
    private val history = ArrayList<Pair<Double, Double>>(24)
    var isTracking: Boolean = false
        private set
    private var value: Double = 0.0

    fun start() {
        history.clear()
        value = 0.0
        isTracking = true
    }

    fun stop() {
        isTracking = false
        history.clear()
        value = 0.0
    }

    fun track(xDp: Double, nowSec: Double, dtSec: Double): Double {
        if (!isTracking) return value
        history.add(xDp to nowSec)
        val cutoff = nowSec - SAMPLE_WINDOW
        history.removeAll { it.second < cutoff }
        val raw = (averageAcceleration() * SENSITIVITY).coerceIn(-MAX_DEFORMATION, MAX_DEFORMATION)
        val ease = (dtSec / RESPONSE_TIME).coerceIn(0.0, 1.0)
        value += (raw - value) * ease
        return value
    }

    private fun averageAcceleration(): Double {
        if (history.size < 3) return 0.0
        val velocities = ArrayList<Pair<Double, Double>>(history.size)
        for (i in 1 until history.size) {
            val dt = history[i].second - history[i - 1].second
            if (dt <= 0.0) continue
            velocities.add(
                (history[i].first - history[i - 1].first) / dt to
                    (history[i].second + history[i - 1].second) * 0.5,
            )
        }
        if (velocities.size < 2) return 0.0
        var total = 0.0
        var count = 0
        for (i in 1 until velocities.size) {
            val dt = velocities[i].second - velocities[i - 1].second
            if (dt <= 0.0) continue
            total += (velocities[i].first - velocities[i - 1].first) / dt
            count++
        }
        return if (count == 0) 0.0 else total / count
    }

    internal companion object {
        const val SAMPLE_WINDOW = 0.3
        const val SENSITIVITY = 0.00007
        const val MAX_DEFORMATION = 0.12
        const val RESPONSE_TIME = 0.18
    }
}

/**
 * 3-spring selection pill physics (`withFrameNanos` driven only while active; 0 background ticks
 * when [isFlat] is true):
 * - Travel spring (`280 / 31.4`)
 * - Dual-axis under-damped lift springs (`250 / 19.0` X and `250 / 22.1` Y)
 * - Fast critically-damped material spring (`1000 / 63.3`)
 * - Acceleration squash (`±12%`) + seamless hand-off back to flat pill at `92%` travel
 */
@Stable
internal class GlassPillMotion(
    private val scope: CoroutineScope,
    initialIndex: Int,
    private val autoStartLoop: Boolean = true,
) {
    var position by mutableFloatStateOf(initialIndex.toFloat())
        private set
    var liftX by mutableFloatStateOf(0f)
        private set
    var liftY by mutableFloatStateOf(0f)
        private set
    var material by mutableFloatStateOf(0f)
        private set
    var deviation by mutableFloatStateOf(0f)
        private set
    var glassPresence by mutableFloatStateOf(0f)
        private set
    var isFlat by mutableStateOf(true)
        private set

    var index: Int = initialIndex
        private set
    var stepDp: Float = 0f
    var reduceMotion: Boolean = false

    private var travelPos = initialIndex.toDouble()
    private var travelVel = 0.0
    private var travelTarget = travelPos
    private var travelFrom = travelPos
    private var travelActive = false

    private var lifted = false
    private var liftXPos = 0.0
    private var liftXVel = 0.0
    private var liftYPos = 0.0
    private var liftYVel = 0.0
    private var liftPos = 0.0
    private var liftVel = 0.0

    private var dragging = false
    private var dragTarget = initialIndex.toDouble()
    private var dragFollow = initialIndex.toDouble()

    private var travelSign = 0.0
    private var travelSignEased = 0.0
    private var handover = 1.0
    private var squash = 0.0
    private val squashModel = PillSquashModel()
    private var running = false

    fun animateTo(next: Int) {
        if (next == index && !dragging) return
        if (reduceMotion) {
            snapTo(next)
            return
        }
        index = next
        travelActive = true
        lifted = true
        travelFrom = travelPos
        travelTarget = next.toDouble()
        travelSign = signOfTravel(travelTarget - travelFrom)
        isFlat = false
        startLoop()
    }

    fun snapTo(target: Int) {
        index = target
        travelPos = target.toDouble()
        travelTarget = travelPos
        travelFrom = travelPos
        travelVel = 0.0
        travelActive = false
        dragging = false
        dragFollow = travelPos
        dragTarget = travelPos
        lifted = false
        liftXPos = 0.0; liftXVel = 0.0
        liftYPos = 0.0; liftYVel = 0.0
        liftPos = 0.0; liftVel = 0.0
        handover = 1.0
        squash = 0.0
        squashModel.stop()
        travelSign = 0.0
        travelSignEased = 0.0
        publish()
        isFlat = true
    }

    fun startDrag(atPosition: Float = travelPos.toFloat()) {
        dragging = true
        travelActive = false
        lifted = !reduceMotion
        travelSign = 0.0
        dragFollow = atPosition.toDouble()
        dragTarget = atPosition.toDouble()
        travelPos = dragFollow
        travelVel = 0.0
        isFlat = false
        startLoop()
    }

    fun dragTo(pos: Float) {
        if (dragging) dragTarget = pos.toDouble()
    }

    fun release(next: Int) {
        if (!dragging) return
        val from = dragFollow
        dragging = false
        index = next
        if (reduceMotion) {
            snapTo(next)
            return
        }
        travelActive = true
        travelPos = from
        travelVel = 0.0
        travelFrom = from
        travelTarget = next.toDouble()
        travelSign = signOfTravel(travelTarget - travelFrom)
        startLoop()
    }

    fun liveSize(rest: Size, liftedSize: Size): Size {
        val w = (rest.width + (liftedSize.width - rest.width) * liftX).coerceAtLeast(1f)
        val h = (rest.height + (liftedSize.height - rest.height) * liftY).coerceAtLeast(1f)
        return Size(w * (1f + deviation), h * (1f - deviation))
    }

    private fun startLoop() {
        if (!autoStartLoop || running) return
        running = true
        scope.launch {
            var last = -1L
            try {
                while (true) {
                    val now = withFrameNanos { it }
                    val dt = if (last < 0L) 0.0 else (now - last) / 1e9
                    last = now
                    if (!stepFrame(dt, now / 1e9)) break
                }
            } finally {
                running = false
            }
        }
    }

    /** Exposed internal for deterministic JVM physics tests. Returns true while still in motion. */
    internal fun stepFrame(dt: Double, nowSec: Double): Boolean {
        var travelSettled = true
        if (travelActive) {
            val r = stepSpringEuler(travelPos, travelVel, travelTarget, dt, TRAVEL_STIFFNESS, TRAVEL_DAMPING)
            travelPos = r.first
            travelVel = r.second
            travelSettled = abs(travelPos - travelTarget) < 0.003 && abs(travelVel) < 0.05
            if (travelSettled) {
                travelPos = travelTarget
                travelVel = 0.0
            }
        }

        if (dragging) {
            dragFollow += if (reduceMotion || dt <= 0.0) {
                dragTarget - dragFollow
            } else {
                (dragTarget - dragFollow) * (1.0 - exp(-dt / FOLLOW_TAU))
            }
        }

        if (!dragging && (travelSettled || travelProgress() >= HANDOVER_START)) {
            lifted = false
        }
        val liftTarget = if (lifted) 1.0 else 0.0
        stepLift(liftXPos, liftXVel, liftTarget, dt, LIFT_STIFFNESS, LIFT_DAMPING_X).let {
            liftXPos = it.first; liftXVel = it.second
        }
        stepLift(liftYPos, liftYVel, liftTarget, dt, LIFT_STIFFNESS, LIFT_DAMPING_Y).let {
            liftYPos = it.first; liftYVel = it.second
        }
        stepLift(liftPos, liftVel, liftTarget, dt, MATERIAL_STIFFNESS, MATERIAL_DAMPING).let {
            liftPos = it.first; liftVel = it.second
        }
        val liftSettled = !lifted && liftXPos == 0.0 && liftYPos == 0.0 && liftPos == 0.0

        if (travelActive && travelSettled && liftSettled && !dragging) {
            travelActive = false
        }

        val frac = if (dragging) dragFollow else travelPos
        if (stepDp > 0f && dt > 0.0) {
            if (!squashModel.isTracking) squashModel.start()
            squash = squashModel.track(frac * stepDp, nowSec, dt)
            if (travelSignEased == 0.0) {
                travelSignEased = travelSign
            } else if (travelSignEased != travelSign) {
                travelSignEased += (travelSign - travelSignEased) * (1.0 - exp(-dt / SIGN_TAU))
                if (abs(travelSign - travelSignEased) < 0.01) travelSignEased = travelSign
            }
            val key = travelSignEased
            if (key != 0.0) squash = squash * (1.0 - abs(key)) - key * abs(squash)
        }

        val handoverTarget = if (lifted) 0.0 else 1.0
        val tau = if (handoverTarget > handover) HANDOVER_TAU else GLASS_RETURN_TAU
        if (dt > 0.0) {
            handover += (handoverTarget - handover) * (1.0 - exp(-dt / tau))
        }
        if (abs(handoverTarget - handover) < 0.002) handover = handoverTarget

        val settled = !travelActive && !dragging && liftSettled &&
            abs(squash) < 0.0005 && handover >= 1.0
        if (settled) {
            squashModel.stop()
            squash = 0.0
            travelSign = 0.0
            travelSignEased = 0.0
        }
        publish()
        isFlat = settled
        return !settled
    }

    private fun publish() {
        position = (if (dragging) dragFollow else travelPos).toFloat()
        liftX = liftXPos.toFloat()
        liftY = liftYPos.toFloat()
        material = liftPos.coerceIn(0.0, 1.0).toFloat()
        deviation = squash.toFloat()
        glassPresence = (1.0 - handover).coerceIn(0.0, 1.0).toFloat()
    }

    private fun travelProgress(): Double {
        val span = abs(travelTarget - travelFrom)
        if (span < 1e-6) return 1.0
        return (1.0 - abs(travelTarget - travelPos) / span).coerceIn(0.0, 1.0)
    }

    private fun signOfTravel(span: Double): Double = if (abs(span) < 1e-6) 0.0 else sign(span)

    internal companion object {
        const val TRAVEL_STIFFNESS = 280.0
        const val TRAVEL_DAMPING = 31.4
        const val LIFT_STIFFNESS = 250.0
        const val LIFT_DAMPING_X = 19.0
        const val LIFT_DAMPING_Y = 22.1
        const val MATERIAL_STIFFNESS = 1000.0
        const val MATERIAL_DAMPING = 63.3
        const val HANDOVER_START = 0.92
        const val HANDOVER_TAU = 0.09
        const val GLASS_RETURN_TAU = 0.05
        const val FOLLOW_TAU = 0.05
        const val SIGN_TAU = 0.25

        private fun stepLift(
            x: Double,
            vel: Double,
            target: Double,
            dt: Double,
            stiffness: Double,
            damping: Double,
        ): Pair<Double, Double> {
            val r = stepSpringEuler(x, vel, target, dt, stiffness, damping)
            return if (abs(r.first - target) < 0.0008 && abs(r.second) < 0.01) target to 0.0 else r
        }
    }
}

/**
 * Places the lifted selection pill centered on [center] at [size] without affecting parent size.
 * Strictly reads motion states in layout phase (zero recompositions per frame).
 */
internal fun Modifier.pillPlacement(center: () -> Offset, size: () -> Size): Modifier =
    layout { measurable, constraints ->
        val s = size()
        val w = s.width.roundToInt().coerceAtLeast(1)
        val h = s.height.roundToInt().coerceAtLeast(1)
        val placeable = measurable.measure(Constraints.fixed(w, h))
        layout(constraints.minWidth, constraints.minHeight) {
            val c = center()
            placeable.place((c.x - w * 0.5f).roundToInt(), (c.y - h * 0.5f).roundToInt())
        }
    }

private fun pillRimPresence(glassPresence: Float): Float =
    ((glassPresence - 0.45f) / 0.55f).coerceIn(0f, 1f)

/**
 * Raised magnifying refractive selection pill drawn above the tab row ONLY while in motion
 * (`!motion.isFlat`). On API 33+ (default mode), refracts the 4-layer stack (`page + barGlass +
 * fadingSelectionFill + recordedTabRow`) through `ROUNDED_RECT_DISPERSION_AGSL` and seamlessly
 * sheds its rim and refraction at `92%` travel so the flat resting pill takes over invisibly.
 */
@Composable
internal fun GlassSelectionPill(
    motion: GlassPillMotion,
    fillColor: Color,
    barGlass: AppBackdropLayer?,
    tabRow: AppBackdropLayer?,
    frostedGlassEnabled: Boolean,
    onDarkBackdrop: Boolean,
    modifier: Modifier = Modifier,
) {
    val pageBackdrop = LocalAppBackdrop.current
    val performanceMode = LocalGlassPerformanceMode.current
    val isDark = onDarkBackdrop || MaterialTheme.colorScheme.background.luminance() < 0.5f
    val shape = remember { RoundedCornerShape(percent = 50) }

    val opticalLens = frostedGlassEnabled &&
        !performanceMode &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        pageBackdrop != null &&
        barGlass != null &&
        tabRow != null

    if (!opticalLens) {
        val rimColor = if (isDark) Color.White.copy(alpha = 0.32f) else Color.Black.copy(alpha = 0.14f)
        Box(
            modifier = modifier
                .shadow(elevation = 6.dp, shape = shape, clip = false)
                .background(fillColor, shape)
                .border(0.85.dp, rimColor, shape),
        )
        return
    }

    val lensLayer = rememberGraphicsLayer()
    val clipPathObj = remember { Path() }
    var clipPathW by remember { mutableFloatStateOf(Float.NaN) }
    var clipPathH by remember { mutableFloatStateOf(Float.NaN) }
    var clipPathDir by remember { mutableStateOf<androidx.compose.ui.unit.LayoutDirection?>(null) }
    var selfCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val dispersionShader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Api33Shaders.createDispersionShader()
        } else null
    }
    val highlightShader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Api33Shaders.createHighlightShader()
        } else null
    }
    val highlightBrush = remember(highlightShader) {
        if (highlightShader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ShaderBrush(highlightShader)
        } else null
    }

    Box(
        modifier = modifier
            .onGloballyPositioned { selfCoords = it }
            .drawBehind {
                val myCoords = selfCoords
                if (
                    myCoords == null ||
                    !myCoords.isAttached ||
                    size.width < 2f ||
                    size.height < 2f ||
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                    dispersionShader == null
                ) {
                    drawRect(fillColor)
                    return@drawBehind
                }

                val myRoot = myCoords.positionInRoot()
                val wPx = size.width.roundToInt().coerceAtLeast(1)
                val hPx = size.height.roundToInt().coerceAtLeast(1)
                val fillAlphaFactor = (1f - motion.material).coerceIn(0f, 1f)
                val activeFill = fillColor.copy(alpha = fillColor.alpha * fillAlphaFactor)

                // Record the 4-layer stack beneath the magnifying pill: pageBackdrop -> barGlass -> fill -> tabRow
                lensLayer.record(size = IntSize(wPx, hPx)) {
                    val pageCoords = pageBackdrop.coordinates
                    if (pageBackdrop.hasRecorded && pageCoords != null && pageCoords.isAttached) {
                        val rel = runCatching { myCoords.localPositionOf(pageCoords, Offset.Zero) }
                            .getOrElse { pageCoords.positionInRoot() - myRoot }
                        translate(left = rel.x, top = rel.y) {
                            drawLayer(pageBackdrop.graphicsLayer)
                        }
                    }
                    val barCoords = barGlass.coordinates
                    if (barGlass.hasRecorded && barCoords != null && barCoords.isAttached) {
                        val rel = runCatching { myCoords.localPositionOf(barCoords, Offset.Zero) }
                            .getOrElse { barCoords.positionInRoot() - myRoot }
                        translate(left = rel.x, top = rel.y) {
                            drawLayer(barGlass.graphicsLayer)
                        }
                    }
                    if (activeFill.alpha > 0.004f) {
                        drawRect(
                            color = activeFill,
                            topLeft = Offset(-size.width, -size.height),
                            size = Size(size.width * 3f, size.height * 3f),
                        )
                    }
                    val rowCoords = tabRow.coordinates
                    if (tabRow.hasRecorded && rowCoords != null && rowCoords.isAttached) {
                        val rel = runCatching { myCoords.localPositionOf(rowCoords, Offset.Zero) }
                            .getOrElse { rowCoords.positionInRoot() - myRoot }
                        translate(left = rel.x, top = rel.y) {
                            drawLayer(tabRow.graphicsLayer)
                        }
                    }
                }

                val r = minOf(size.width, size.height) * 0.5f
                val refrHeight = (PILL_LENS_HEIGHT.toPx() * motion.glassPresence).coerceIn(0f, r)
                val refrAmount = (PILL_LENS_AMOUNT.toPx() * motion.material).coerceAtLeast(0f)

                lensLayer.renderEffect = if (refrHeight > 0.5f && refrAmount > 0.25f) {
                    Api33Shaders.chainDispersion(
                        shader = dispersionShader,
                        input = null,
                        width = size.width,
                        height = size.height,
                        tl = r,
                        tr = r,
                        br = r,
                        bl = r,
                        refractionHeight = refrHeight,
                        refractionAmount = refrAmount,
                        depthEffect = 0.75f,
                        chromaticAberration = 1f,
                    ).asComposeRenderEffect()
                } else {
                    null
                }

                if (clipPathW != size.width || clipPathH != size.height || clipPathDir != layoutDirection) {
                    clipPathObj.rewind()
                    clipPathObj.addOutline(shape.createOutline(size, layoutDirection, this))
                    clipPathW = size.width
                    clipPathH = size.height
                    clipPathDir = layoutDirection
                }
                clipPath(clipPathObj) {
                    drawLayer(lensLayer)
                }

                val rimAlpha = (motion.material * pillRimPresence(motion.glassPresence)).coerceIn(0f, 1f)
                if (rimAlpha > 0.02f && highlightShader != null && highlightBrush != null) {
                    val rimColor = Color.White.copy(alpha = (if (isDark) 0.62f else 0.92f) * rimAlpha)
                    Api33Shaders.updateHighlightUniforms(
                        shader = highlightShader,
                        width = size.width,
                        height = size.height,
                        tl = r,
                        tr = r,
                        br = r,
                        bl = r,
                        colorArgb = rimColor.toArgb(),
                    )
                    drawPath(
                        path = clipPathObj,
                        brush = highlightBrush,
                        style = Stroke(width = 1.4.dp.toPx()),
                        blendMode = BlendMode.Plus,
                    )
                }
            },
    )
}
