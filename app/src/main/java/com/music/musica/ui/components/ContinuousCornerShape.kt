package com.music.musica.ui.components

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/** Standard Apple iOS / Figma G2 continuous corner smoothing factor (~60.7%). */
const val APPLE_CORNER_SMOOTHING = 0.607f

/**
 * Apple G2-continuous squircle corner shape extending [CornerBasedShape] so both Compose clip/border
 * and AGSL backdrop shaders inspect corner radii natively.
 *
 * Unlike circular [RoundedCornerShape] arcs (which jump abruptly in curvature where the arc meets a
 * straight edge), each corner eases curvature smoothly via cubic Bezier ramps flanking a central arc.
 */
class ContinuousCornerShape(
    topStart: CornerSize,
    topEnd: CornerSize,
    bottomEnd: CornerSize,
    bottomStart: CornerSize,
    val smoothing: Float = APPLE_CORNER_SMOOTHING,
) : CornerBasedShape(topStart, topEnd, bottomEnd, bottomStart) {

    constructor(size: Dp, smoothing: Float = APPLE_CORNER_SMOOTHING) :
        this(CornerSize(size), CornerSize(size), CornerSize(size), CornerSize(size), smoothing)

    constructor(percent: Int, smoothing: Float = APPLE_CORNER_SMOOTHING) :
        this(CornerSize(percent), CornerSize(percent), CornerSize(percent), CornerSize(percent), smoothing)

    override fun copy(
        topStart: CornerSize,
        topEnd: CornerSize,
        bottomEnd: CornerSize,
        bottomStart: CornerSize,
    ): CornerBasedShape = ContinuousCornerShape(topStart, topEnd, bottomEnd, bottomStart, smoothing)

    override fun createOutline(
        size: Size,
        topStart: Float,
        topEnd: Float,
        bottomEnd: Float,
        bottomStart: Float,
        layoutDirection: LayoutDirection,
    ): Outline {
        if (size.width <= 0f || size.height <= 0f) return Outline.Rectangle(size.toRect())
        if (topStart + topEnd + bottomEnd + bottomStart <= 0f) return Outline.Rectangle(size.toRect())

        val ltr = layoutDirection == LayoutDirection.Ltr
        val maxRadius = size.minDimension * 0.5f
        val tl = (if (ltr) topStart else topEnd).coerceIn(0f, maxRadius)
        val tr = (if (ltr) topEnd else topStart).coerceIn(0f, maxRadius)
        val br = (if (ltr) bottomEnd else bottomStart).coerceIn(0f, maxRadius)
        val bl = (if (ltr) bottomStart else bottomEnd).coerceIn(0f, maxRadius)

        val w = size.width
        val h = size.height
        val s = smoothing.coerceIn(0f, 1f)

        val tlOut = edgeSmoothing(s, tl, tr, w)
        val trIn = edgeSmoothing(s, tr, tl, w)
        val trOut = edgeSmoothing(s, tr, br, h)
        val brIn = edgeSmoothing(s, br, tr, h)
        val brOut = edgeSmoothing(s, br, bl, w)
        val blIn = edgeSmoothing(s, bl, br, w)
        val blOut = edgeSmoothing(s, bl, tl, h)
        val tlIn = edgeSmoothing(s, tl, bl, h)

        val path = Path().apply {
            moveTo(tl * (1f + tlOut), 0f)
            drawContinuousCorner(
                corner = Offset(w, 0f),
                radius = tr,
                inward = Offset(1f, 0f),
                outward = Offset(0f, 1f),
                smoothingIn = trIn,
                smoothingOut = trOut,
            )
            drawContinuousCorner(
                corner = Offset(w, h),
                radius = br,
                inward = Offset(0f, 1f),
                outward = Offset(-1f, 0f),
                smoothingIn = brIn,
                smoothingOut = brOut,
            )
            drawContinuousCorner(
                corner = Offset(0f, h),
                radius = bl,
                inward = Offset(-1f, 0f),
                outward = Offset(0f, -1f),
                smoothingIn = blIn,
                smoothingOut = blOut,
            )
            drawContinuousCorner(
                corner = Offset.Zero,
                radius = tl,
                inward = Offset(0f, -1f),
                outward = Offset(1f, 0f),
                smoothingIn = tlIn,
                smoothingOut = tlOut,
            )
            close()
        }
        return Outline.Generic(path)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ContinuousCornerShape) return false
        return topStart == other.topStart &&
            topEnd == other.topEnd &&
            bottomEnd == other.bottomEnd &&
            bottomStart == other.bottomStart &&
            smoothing == other.smoothing
    }

    override fun hashCode(): Int {
        var result = topStart.hashCode()
        result = 31 * result + topEnd.hashCode()
        result = 31 * result + bottomEnd.hashCode()
        result = 31 * result + bottomStart.hashCode()
        result = 31 * result + smoothing.hashCode()
        return result
    }
}

/** Converts any [RoundedCornerShape] into its G2-continuous Apple squircle equivalent. */
fun RoundedCornerShape.continuous(smoothing: Float = APPLE_CORNER_SMOOTHING): ContinuousCornerShape =
    ContinuousCornerShape(topStart, topEnd, bottomEnd, bottomStart, smoothing)

/** Limits smoothing on an edge to the remaining straight length beyond both corners' radii. */
private fun edgeSmoothing(smoothing: Float, radius: Float, peerRadius: Float, edgeLength: Float): Float {
    if (radius <= 0f || smoothing <= 0f) return 0f
    val straightAvailable = (edgeLength - radius - peerRadius).coerceAtLeast(0f)
    if (straightAvailable <= 0f) return 0f
    val share = if (peerRadius > 0f) straightAvailable * (radius / (radius + peerRadius)) else straightAvailable
    return min(smoothing, share / radius)
}

internal data class ContinuousCornerCurve(
    val startPt: Offset,
    val c1In: Offset,
    val c2In: Offset,
    val arcStartPt: Offset,
    val arcEndPt: Offset,
    val c1Out: Offset,
    val c2Out: Offset,
    val endPt: Offset,
    val arcStartDeg: Float,
    val centralArcDeg: Float,
    val center: Offset,
    val hasInCubic: Boolean,
    val hasOutCubic: Boolean,
)

internal fun computeContinuousCorner(
    corner: Offset,
    radius: Float,
    inward: Offset,
    outward: Offset,
    smoothingIn: Float,
    smoothingOut: Float,
): ContinuousCornerCurve {
    val sIn = smoothingIn.coerceIn(0f, 1f)
    val sOut = smoothingOut.coerceIn(0f, 1f)
    val pIn = radius * (1f + sIn)
    val pOut = radius * (1f + sOut)

    val startPt = corner - inward * pIn
    val endPt = corner + outward * pOut
    val center = corner - inward * radius + outward * radius

    // Base angle is measured from the un-smoothed circle tangent point (corner - inward * r),
    // whose vector from center is strictly -outward (never startPt - center, which tilts by atan(sIn)).
    val baseAngleRad = atan2Rad(-outward)
    val arcInRad = (45.0 * sIn * PI / 180.0).toFloat()
    val arcOutRad = (45.0 * sOut * PI / 180.0).toFloat()
    val centralArcDeg = ((PI * 0.5 - arcInRad - arcOutRad) * 180.0 / PI).toFloat().coerceAtLeast(0f)

    val arcStartAngleRad = baseAngleRad + arcInRad
    val arcEndAngleRad = baseAngleRad + (PI * 0.5).toFloat() - arcOutRad

    val arcStartPt = Offset(
        center.x + radius * cos(arcStartAngleRad),
        center.y + radius * sin(arcStartAngleRad),
    )
    val arcEndPt = Offset(
        center.x + radius * cos(arcEndAngleRad),
        center.y + radius * sin(arcEndAngleRad),
    )

    val inTanLen = (radius * tan(arcInRad * 0.5f)).coerceAtLeast(0f)
    val arcStartTangent = Offset(-sin(arcStartAngleRad), cos(arcStartAngleRad))
    val c1In = startPt + inward * (pIn - radius + inTanLen * 0.55f)
    val c2In = arcStartPt - arcStartTangent * inTanLen

    val outTanLen = (radius * tan(arcOutRad * 0.5f)).coerceAtLeast(0f)
    val arcEndTangent = Offset(-sin(arcEndAngleRad), cos(arcEndAngleRad))
    val c1Out = arcEndPt + arcEndTangent * outTanLen
    val c2Out = endPt - outward * (pOut - radius + outTanLen * 0.55f)

    return ContinuousCornerCurve(
        startPt = startPt,
        c1In = c1In,
        c2In = c2In,
        arcStartPt = arcStartPt,
        arcEndPt = arcEndPt,
        c1Out = c1Out,
        c2Out = c2Out,
        endPt = endPt,
        arcStartDeg = (arcStartAngleRad * 180.0 / PI).toFloat(),
        centralArcDeg = centralArcDeg,
        center = center,
        hasInCubic = sIn > 0.001f,
        hasOutCubic = sOut > 0.001f,
    )
}

/**
 * Draws a single G2-continuous corner around [corner] transitioning from direction [inward] to
 * [outward] (90° clockwise turn).
 */
private fun Path.drawContinuousCorner(
    corner: Offset,
    radius: Float,
    inward: Offset,
    outward: Offset,
    smoothingIn: Float,
    smoothingOut: Float,
) {
    if (radius <= 0f) {
        lineTo(corner.x, corner.y)
        return
    }
    val curve = computeContinuousCorner(corner, radius, inward, outward, smoothingIn, smoothingOut)
    lineTo(curve.startPt.x, curve.startPt.y)

    if (!curve.hasInCubic && !curve.hasOutCubic) {
        arcTo(
            rect = Rect(curve.center.x - radius, curve.center.y - radius, curve.center.x + radius, curve.center.y + radius),
            startAngleDegrees = angleDegOf(-outward),
            sweepAngleDegrees = 90f,
            forceMoveTo = false,
        )
        return
    }

    if (curve.hasInCubic) {
        cubicTo(curve.c1In.x, curve.c1In.y, curve.c2In.x, curve.c2In.y, curve.arcStartPt.x, curve.arcStartPt.y)
    }

    if (curve.centralArcDeg > 0.1f) {
        arcTo(
            rect = Rect(curve.center.x - radius, curve.center.y - radius, curve.center.x + radius, curve.center.y + radius),
            startAngleDegrees = curve.arcStartDeg,
            sweepAngleDegrees = curve.centralArcDeg,
            forceMoveTo = false,
        )
    }

    if (curve.hasOutCubic) {
        cubicTo(curve.c1Out.x, curve.c1Out.y, curve.c2Out.x, curve.c2Out.y, curve.endPt.x, curve.endPt.y)
    }
}

private fun atan2Rad(v: Offset): Float = kotlin.math.atan2(v.y, v.x)

private fun angleDegOf(v: Offset): Float = (kotlin.math.atan2(v.y, v.x) * 180.0 / PI).toFloat()
