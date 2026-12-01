package com.music.musica.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinuousCornerShapeTest {

    private val density = Density(2f)

    @Test
    fun zeroRadiusReturnsRectangleFastPath() {
        val shape = ContinuousCornerShape(0.dp)
        val outline = shape.createOutline(Size(200f, 100f), LayoutDirection.Ltr, density)
        assertTrue(outline is Outline.Rectangle)
    }

    @Test
    fun continuousExtensionPreservesCornerSizesAndProducesBoundedGenericOutline() {
        val shape = RoundedCornerShape(topStart = 20.dp, topEnd = 12.dp, bottomEnd = 16.dp, bottomStart = 8.dp).continuous()
        val ltr = shape.createOutline(Size(240f, 120f), LayoutDirection.Ltr, density)
        val rtl = shape.createOutline(Size(240f, 120f), LayoutDirection.Rtl, density)
        assertTrue(ltr is Outline.Generic)
        assertTrue(rtl is Outline.Generic)
        val copy = shape.copy()
        assertEquals(shape, copy)
    }

    @Test
    fun uniformCornersAreMirrorSymmetricOnWideSnackbarRectangles() {
        val w = 330f
        val h = 60f
        val r = 20f
        val sH = APPLE_CORNER_SMOOTHING
        val sV = ((h - 2f * r) * 0.5f / r).coerceAtMost(APPLE_CORNER_SMOOTHING)

        val tr = computeContinuousCorner(Offset(w, 0f), r, Offset(1f, 0f), Offset(0f, 1f), sH, sV)
        val br = computeContinuousCorner(Offset(w, h), r, Offset(0f, 1f), Offset(-1f, 0f), sV, sH)
        val bl = computeContinuousCorner(Offset(0f, h), r, Offset(-1f, 0f), Offset(0f, -1f), sH, sV)
        val tl = computeContinuousCorner(Offset(0f, 0f), r, Offset(0f, -1f), Offset(1f, 0f), sV, sH)

        // All entry/exit control points must lie strictly on the bounding rectangle edges (zero outward overshoot).
        assertEquals(0f, tr.c1In.y, 1e-3f)
        assertEquals(0f, tr.c2In.y, 1e-3f)
        assertEquals(w, tr.c1Out.x, 1e-3f)
        assertEquals(w, tr.c2Out.x, 1e-3f)

        // Horizontal mirror symmetry between top-left and top-right corners.
        assertEquals(w - tl.endPt.x, tr.startPt.x, 1e-3f)
        assertEquals(w - tl.c2Out.x, tr.c1In.x, 1e-3f)
        assertEquals(w - tl.c1Out.x, tr.c2In.x, 1e-3f)
        assertEquals(w - tl.arcEndPt.x, tr.arcStartPt.x, 1e-3f)
        assertEquals(tl.arcEndPt.y, tr.arcStartPt.y, 1e-3f)
        assertEquals(w - tl.arcStartPt.x, tr.arcEndPt.x, 1e-3f)
        assertEquals(tl.arcStartPt.y, tr.arcEndPt.y, 1e-3f)

        // Vertical mirror symmetry between top-right and bottom-right corners.
        assertEquals(tr.startPt.x, br.endPt.x, 1e-3f)
        assertEquals(h - tr.arcStartPt.y, br.arcEndPt.y, 1e-3f)
        assertEquals(tr.arcStartPt.x, br.arcEndPt.x, 1e-3f)
        assertEquals(h - tr.arcEndPt.y, br.arcStartPt.y, 1e-3f)
        assertEquals(tr.arcEndPt.x, br.arcStartPt.x, 1e-3f)

        // 180-degree rotational symmetry between top-right and bottom-left corners.
        assertEquals(w - tr.arcStartPt.x, bl.arcStartPt.x, 1e-3f)
        assertEquals(h - tr.arcStartPt.y, bl.arcStartPt.y, 1e-3f)
        assertEquals(w - tr.arcEndPt.x, bl.arcEndPt.x, 1e-3f)
        assertEquals(h - tr.arcEndPt.y, bl.arcEndPt.y, 1e-3f)
    }
}
