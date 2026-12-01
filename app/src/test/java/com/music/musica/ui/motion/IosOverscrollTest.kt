package com.music.musica.ui.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class IosOverscrollTest {

    @Test
    fun zeroDistanceProducesZeroOffset() {
        assertEquals(0f, computeRubberBandOffset(0f, 1000f), 0.0001f)
        assertEquals(0f, computeRubberBandOffset(Float.NaN, 1000f), 0.0001f)
    }

    @Test
    fun rubberBandIsSymmetricMonotonicAndAsymptoticallyCapped() {
        val dim = 1000f
        val d1 = computeRubberBandOffset(100f, dim)
        val d2 = computeRubberBandOffset(500f, dim)
        val d3 = computeRubberBandOffset(50_000f, dim)
        val neg = computeRubberBandOffset(-500f, dim)

        assertTrue("Expected positive displacement", d1 > 0f && d1 < 100f)
        assertTrue("Expected monotonic growth", d2 > d1 && d3 > d2)
        assertTrue("Expected asymptotic cap below dim / c", d3 < dim / IOS_RUBBER_BAND_CONSTANT)
        assertEquals(-d2, neg, 0.001f)
        assertTrue("Resistance should dampen large pulls strongly", abs(d2) < 500f)
    }
}
