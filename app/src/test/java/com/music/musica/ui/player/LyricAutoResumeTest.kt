package com.music.musica.ui.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LyricAutoResumeTest {

    @Test
    fun awayTimer_completesAt5sEvenWhenLyricLinesAdvanceRepeatedlyOffScreen() = runTest {
        val focusVisible = MutableStateFlow(false)
        var resumedCount = 0

        val job = launch {
            awaitLyricAutoResume(
                focusVisibleFlow = focusVisible,
                visibleDelayMs = BROWSING_RESUME_VISIBLE_MS,
                awayDelayMs = BROWSING_RESUME_AWAY_MS,
                onResume = { resumedCount++ },
            )
        }
        runCurrent()

        // Simulate dense song where active lyric line changes every 1.5s while user scrolled away:
        // focusVisible remains false, so the 5s away deadline must NEVER be starved or reset.
        repeat(3) {
            advanceTimeBy(1_500L)
            focusVisible.value = false
            runCurrent()
            assertEquals("Must not resume before 5s away deadline", 0, resumedCount)
        }

        // Remaining 500ms completes the 5_000ms away timer cleanly.
        advanceTimeBy(500L)
        runCurrent()
        assertEquals(1, resumedCount)
        assertTrue(job.isCompleted)
    }

    @Test
    fun visibleTimer_snapsBackIn600msWhenActiveLineIsInViewport() = runTest {
        val focusVisible = MutableStateFlow(true)
        var resumedCount = 0

        val job = launch {
            awaitLyricAutoResume(
                focusVisibleFlow = focusVisible,
                visibleDelayMs = BROWSING_RESUME_VISIBLE_MS,
                awayDelayMs = BROWSING_RESUME_AWAY_MS,
                onResume = { resumedCount++ },
            )
        }
        runCurrent()

        advanceTimeBy(599L)
        runCurrent()
        assertEquals(0, resumedCount)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(1, resumedCount)
        assertTrue(job.isCompleted)
    }

    @Test
    fun visibilityTransition_acceleratesSnapBackWhenActiveLineEntersViewport() = runTest {
        val focusVisible = MutableStateFlow(false)
        var resumedCount = 0

        val job = launch {
            awaitLyricAutoResume(
                focusVisibleFlow = focusVisible,
                visibleDelayMs = BROWSING_RESUME_VISIBLE_MS,
                awayDelayMs = BROWSING_RESUME_AWAY_MS,
                onResume = { resumedCount++ },
            )
        }
        runCurrent()

        // User scrolled away for 1.2s, then playback catches up and active line enters viewport
        advanceTimeBy(1_200L)
        runCurrent()
        assertEquals(0, resumedCount)

        focusVisible.value = true
        runCurrent()

        advanceTimeBy(599L)
        runCurrent()
        assertEquals(0, resumedCount)
        assertFalse(job.isCompleted)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(1, resumedCount)
        assertTrue(job.isCompleted)
    }
}
