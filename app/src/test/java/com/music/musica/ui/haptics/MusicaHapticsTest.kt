package com.music.musica.ui.haptics

import org.junit.Assert.assertTrue
import org.junit.Test

class MusicaHapticsTest {

    @Test
    fun allRhythmsAreNonEmptyShortAndValidlyScaled() {
        for (haptic in MusicaHaptic.entries) {
            val beats = rhythmFor(haptic)
            assertTrue("Expected at least 1 beat for $haptic", beats.isNotEmpty())
            val duration = totalRhythmDurationMs(beats)
            assertTrue("Expected $haptic duration ($duration ms) <= 65ms", duration in 1L..65L)
            beats.forEach { beat ->
                assertTrue("Expected valid scale for $haptic", beat.scale in 0.1f..1.0f)
                assertTrue("Expected non-negative gap for $haptic", beat.gapMs >= 0L)
            }
        }
    }
}
