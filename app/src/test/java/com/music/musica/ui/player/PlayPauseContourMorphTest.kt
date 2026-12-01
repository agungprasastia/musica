package com.music.musica.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PlayPauseContourMorphTest {

    @Test
    fun buildContours_producesTwo256SampleContoursInsideViewport() {
        val contours = PlayPauseContourGeometry.buildContours()
        assertEquals(2, contours.size)
        for (pair in contours) {
            assertEquals(PLAY_PAUSE_CONTOUR_SAMPLES * 2, pair.from.size)
            assertEquals(PLAY_PAUSE_CONTOUR_SAMPLES * 2, pair.to.size)
            for (v in pair.from) {
                assertTrue("Play coordinate out of bounds: $v", v.isFinite() && v in 0f..PLAY_PAUSE_VIEWPORT)
            }
            for (v in pair.to) {
                assertTrue("Pause coordinate out of bounds: $v", v.isFinite() && v in 0f..PLAY_PAUSE_VIEWPORT)
            }
        }
    }

    @Test
    fun endpoints_meetCleanlyAtPlayAndSeparateAtPause() {
        val contours = PlayPauseContourGeometry.buildContours()
        val left = contours[0]
        val right = contours[1]

        val scratchLeft = FloatArray(PLAY_PAUSE_CONTOUR_SAMPLES * 2)
        val scratchRight = FloatArray(PLAY_PAUSE_CONTOUR_SAMPLES * 2)

        // At t = 0 (Play triangle), left half's max X and right half's min X meet on the cut line.
        PlayPauseContourGeometry.interpolateInto(left, 0f, scratchLeft)
        PlayPauseContourGeometry.interpolateInto(right, 0f, scratchRight)
        val playLeftMaxX = maxX(scratchLeft)
        val playRightMinX = minX(scratchRight)
        assertTrue(
            "Expected Play halves to touch cleanly at cutX, gap was ${abs(playRightMinX - playLeftMaxX)}",
            abs(playRightMinX - playLeftMaxX) < 0.05f,
        )

        // At t = 1 (Pause bars), bars separate cleanly with a visible central gap (~3.4 units).
        PlayPauseContourGeometry.interpolateInto(left, 1f, scratchLeft)
        PlayPauseContourGeometry.interpolateInto(right, 1f, scratchRight)
        val pauseLeftMaxX = maxX(scratchLeft)
        val pauseRightMinX = minX(scratchRight)
        val gap = pauseRightMinX - pauseLeftMaxX
        assertTrue("Expected visible Pause gap >= 3.0f, got $gap", gap >= 3.0f)
    }

    @Test
    fun midMorph_isContinuousAndFinite() {
        val contours = PlayPauseContourGeometry.buildContours()
        val out = FloatArray(PLAY_PAUSE_CONTOUR_SAMPLES * 2)
        for (pair in contours) {
            PlayPauseContourGeometry.interpolateInto(pair, 0.5f, out)
            for (v in out) {
                assertTrue("Mid-morph coordinate invalid: $v", v.isFinite() && v in 0f..PLAY_PAUSE_VIEWPORT)
            }
        }
    }

    private fun minX(xy: FloatArray): Float {
        var m = Float.POSITIVE_INFINITY
        var i = 0
        while (i < xy.size) {
            if (xy[i] < m) m = xy[i]
            i += 2
        }
        return m
    }

    private fun maxX(xy: FloatArray): Float {
        var m = Float.NEGATIVE_INFINITY
        var i = 0
        while (i < xy.size) {
            if (xy[i] > m) m = xy[i]
            i += 2
        }
        return m
    }
}
