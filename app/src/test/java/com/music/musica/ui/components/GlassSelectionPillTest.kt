package com.music.musica.ui.components

import com.music.musica.ui.components.backdrop.GlassRenderTier
import com.music.musica.ui.components.backdrop.resolveGlassRenderTier
import com.music.musica.ui.components.backdrop.shouldActivateRootHazeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GlassSelectionPillTest {

    @Test
    fun eulerSpringStep_convergesStablyEvenWithLongFrameDelta() {
        var x = 0.0
        var v = 0.0
        // Simulate 1.2s with occasional dropped 50ms frames
        repeat(30) {
            val res = stepSpringEuler(x, v, target = 1.0, dt = 0.04, stiffness = 280.0, damping = 31.4)
            x = res.first
            v = res.second
            assertTrue("Position blew up: $x", x.isFinite())
            assertTrue("Velocity blew up: $v", v.isFinite())
        }
        assertEquals(1.0, x, 0.02)
    }

    @Test
    fun pillMotion_liftsSquashesAndSettlesBackToFlat() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val motion = GlassPillMotion(scope, initialIndex = 0, autoStartLoop = false).apply {
                stepDp = 72f
                reduceMotion = false
            }
            assertTrue(motion.isFlat)

            // Trigger travel directly via snap/drag/release or deterministic stepFrame without Android Choreographer
            motion.startDrag(0f)
            motion.dragTo(1.5f)
            var now = 0.0
            var sawLifted = false
            var sawMaterial = false
            repeat(20) {
                now += 1.0 / 60.0
                motion.stepFrame(1.0 / 60.0, now)
                if (motion.liftX > 0.2f && motion.liftY > 0.2f) sawLifted = true
                if (motion.material > 0.5f) sawMaterial = true
                assertTrue("Deviation exceeded ±12%: ${motion.deviation}", abs(motion.deviation) <= 0.121f)
            }
            assertTrue("Expected pill to lift during drag", sawLifted)
            assertTrue("Expected glass material to engage", sawMaterial)
            assertFalse(motion.isFlat)

            // Release onto tab 3 and advance until settled
            motion.release(3)
            var stillRunning = true
            var frames = 0
            while (stillRunning && frames < 300) {
                now += 1.0 / 60.0
                stillRunning = motion.stepFrame(1.0 / 60.0, now)
                assertTrue("Deviation out of bounds: ${motion.deviation}", abs(motion.deviation) <= 0.121f)
                frames++
            }

            assertFalse("Pill failed to settle within 5s", stillRunning)
            assertTrue("Pill should hand off cleanly to flat state", motion.isFlat)
            assertEquals(3f, motion.position, 0.005f)
            assertEquals(0f, motion.deviation, 0.001f)
            assertEquals(0f, motion.glassPresence, 0.005f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun pillMotion_reduceMotionSnapsImmediatelyToFlat() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val motion = GlassPillMotion(scope, initialIndex = 0, autoStartLoop = false).apply {
                reduceMotion = true
            }
            motion.animateTo(4)
            assertTrue(motion.isFlat)
            assertEquals(4f, motion.position, 0.0001f)
            assertEquals(0f, motion.liftX, 0.0001f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun resolveGlassRenderTier_selectsProperTierPerApiAndSettings() {
        assertEquals(
            GlassRenderTier.OPTICAL_AGSL,
            resolveGlassRenderTier(frostedEnabled = true, performanceMode = false, hasBackdrop = true, sdkInt = 33),
        )
        assertEquals(
            GlassRenderTier.LIGHTWEIGHT_GLASS,
            resolveGlassRenderTier(frostedEnabled = true, performanceMode = true, hasBackdrop = true, sdkInt = 35),
        )
        assertEquals(
            GlassRenderTier.LIGHTWEIGHT_GLASS,
            resolveGlassRenderTier(frostedEnabled = true, performanceMode = true, hasBackdrop = false, sdkInt = 31),
        )
        assertEquals(
            GlassRenderTier.FROST_RENDER_EFFECT,
            resolveGlassRenderTier(frostedEnabled = true, performanceMode = false, hasBackdrop = true, sdkInt = 31),
        )
        assertEquals(
            GlassRenderTier.SOLID,
            resolveGlassRenderTier(frostedEnabled = true, performanceMode = false, hasBackdrop = true, sdkInt = 30),
        )
        assertEquals(
            GlassRenderTier.HAZE_FALLBACK,
            resolveGlassRenderTier(frostedEnabled = true, performanceMode = false, hasBackdrop = false, sdkInt = 35),
        )
        assertEquals(
            GlassRenderTier.SOLID,
            resolveGlassRenderTier(frostedEnabled = false, performanceMode = false, hasBackdrop = true, sdkInt = 35),
        )
    }

    @Test
    fun isLiveHazeGlassEnabled_disablesEmptySourceHazeOnApi26To30() {
        assertFalse(isLiveHazeGlassEnabled(enabled = true, sdkInt = 26))
        assertFalse(isLiveHazeGlassEnabled(enabled = true, sdkInt = 30))
        assertTrue(isLiveHazeGlassEnabled(enabled = true, sdkInt = 31))
        assertTrue(isLiveHazeGlassEnabled(enabled = true, sdkInt = 35))
        assertFalse(isLiveHazeGlassEnabled(enabled = false, sdkInt = 35))
    }

    @Test
    fun shouldActivateRootHazeSource_skipsRedundantPhoneCaptureWhenNoOverlay() {
        assertFalse(
            shouldActivateRootHazeSource(
                appHazeSourceActive = true,
                renderEffectSupported = true,
                showWideRail = false,
                hasModalOverlay = false,
                hasActiveSnackbar = false,
                performanceMode = false,
            ),
        )
        assertTrue(
            shouldActivateRootHazeSource(
                appHazeSourceActive = true,
                renderEffectSupported = true,
                showWideRail = false,
                hasModalOverlay = true,
                hasActiveSnackbar = false,
                performanceMode = false,
            ),
        )
        assertTrue(
            shouldActivateRootHazeSource(
                appHazeSourceActive = true,
                renderEffectSupported = true,
                showWideRail = false,
                hasModalOverlay = false,
                hasActiveSnackbar = true,
                performanceMode = false,
            ),
        )
        assertTrue(
            shouldActivateRootHazeSource(
                appHazeSourceActive = true,
                renderEffectSupported = true,
                showWideRail = true,
                hasModalOverlay = false,
                hasActiveSnackbar = false,
                performanceMode = false,
            ),
        )
        assertFalse(
            shouldActivateRootHazeSource(
                appHazeSourceActive = true,
                renderEffectSupported = true,
                showWideRail = true,
                hasModalOverlay = false,
                hasActiveSnackbar = false,
                performanceMode = true,
            ),
        )
        assertFalse(
            shouldActivateRootHazeSource(
                appHazeSourceActive = true,
                renderEffectSupported = false,
                showWideRail = true,
                hasModalOverlay = true,
                hasActiveSnackbar = true,
                performanceMode = false,
            ),
        )
        assertFalse(
            shouldActivateRootHazeSource(
                appHazeSourceActive = false,
                renderEffectSupported = true,
                showWideRail = true,
                hasModalOverlay = true,
                hasActiveSnackbar = true,
                performanceMode = false,
            ),
        )
    }
}
