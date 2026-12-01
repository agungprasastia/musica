package com.music.musica.ui.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerSheetMotionTest {

    @Test
    fun releaseDecision_respectsUpwardAndDownwardFlicks() {
        // Near bottom (offset 900/1000) but flicked upward faster than threshold -> opens
        assertTrue(
            shouldOpenPlayerOnRelease(
                offsetPx = 900f,
                travelPx = 1000f,
                velocityPxPerSec = -2600f,
                flingVelocityPxPerSec = 2400f,
            ),
        )
        // Near top (offset 100/1000) but flicked downward faster than threshold -> closes
        assertFalse(
            shouldOpenPlayerOnRelease(
                offsetPx = 100f,
                travelPx = 1000f,
                velocityPxPerSec = 2600f,
                flingVelocityPxPerSec = 2400f,
            ),
        )
    }

    @Test
    fun releaseDecision_usesMidpointWhenSlow() {
        assertTrue(
            shouldOpenPlayerOnRelease(
                offsetPx = 420f,
                travelPx = 1000f,
                velocityPxPerSec = 200f,
                flingVelocityPxPerSec = 2400f,
            ),
        )
        assertFalse(
            shouldOpenPlayerOnRelease(
                offsetPx = 580f,
                travelPx = 1000f,
                velocityPxPerSec = -200f,
                flingVelocityPxPerSec = 2400f,
            ),
        )
        assertFalse(shouldOpenPlayerOnRelease(0f, 0f, -3000f, 2400f))
    }

    @Test
    fun effectiveReleaseVelocity_usesPullAverageForShortFastFlick() {
        // Tracker reports 0 on lift, but finger pulled 300px up in 0.1s -> -3000 px/s
        val speed = effectiveReleaseVelocity(
            trackerVelocity = 0f,
            startOffsetPx = 1000f,
            endOffsetPx = 700f,
            elapsedNanos = 100_000_000L,
        )
        assertEquals(-3000f, speed, 1f)

        // When tracker velocity has higher magnitude, keep tracker velocity
        val trackerWins = effectiveReleaseVelocity(
            trackerVelocity = -4200f,
            startOffsetPx = 1000f,
            endOffsetPx = 900f,
            elapsedNanos = 200_000_000L,
        )
        assertEquals(-4200f, trackerWins, 1f)
    }

    @Test
    fun playerDock_openFractionAndCoversMiniArt() {
        val dock = PlayerDock()
        assertEquals(0f, dock.openFraction(), 0.0001f)
        assertFalse(dock.coversMiniArt)

        var currentOffset by mutableFloatStateOf(1000f)
        dock.sheetTravel = 1000f
        dock.sheetOffset = { currentOffset }
        dock.attached = true

        assertEquals(0f, dock.openFraction(), 0.0001f)
        assertFalse(dock.coversMiniArt)

        currentOffset = 500f
        assertEquals(0.5f, dock.openFraction(), 0.0001f)
        assertTrue(dock.coversMiniArt)

        currentOffset = 0f
        assertEquals(1f, dock.openFraction(), 0.0001f)
        assertTrue(dock.coversMiniArt)

        currentOffset = Float.NaN
        assertEquals(0f, dock.openFraction(), 0.0001f)
        assertFalse(dock.coversMiniArt)
    }

    @Test
    fun nextSkipTargetCycles_capsPendingBacklogToOneCycle() {
        // Resting at 0 -> targets 1
        assertEquals(1f, nextSkipTargetCycles(0f, 0f), 0.0001f)
        // Mid-flight at 0.3 with target 1 -> caps at boundary(1) + 1 = 2
        assertEquals(2f, nextSkipTargetCycles(0.3f, 1f), 0.0001f)
        // Spamming again at 0.35 while target is already 2 -> STILL 2 (never 3, 4, 5...)
        assertEquals(2f, nextSkipTargetCycles(0.35f, 2f), 0.0001f)
    }
}
