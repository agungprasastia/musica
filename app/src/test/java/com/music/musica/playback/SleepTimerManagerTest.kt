package com.music.musica.playback

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SleepTimerManagerTest {

    private class InMemorySleepTimerStore : SleepTimerStore {
        var saved: PersistedSleepTimer? = null
        override fun load(): PersistedSleepTimer? = saved
        override fun save(state: PersistedSleepTimer) {
            saved = state
        }
        override fun clear() {
            saved = null
        }
    }

    @Test
    fun startDuration_countsDownAndTriggersFinishCallback() = runTest {
        var finished = false
        val timer = SleepTimerManager(
            scope = this,
            clockMs = { testScheduler.currentTime },
            wallClockMs = { 1_000_000L + testScheduler.currentTime },
            onTimerFinished = { finished = true },
        )

        timer.startDurationMs(3_000L)
        assertTrue(timer.state.value.isActive)

        advanceTimeBy(2_000L)
        runCurrent()
        assertFalse(finished)

        advanceTimeBy(1_500L)
        runCurrent()
        assertTrue(finished)
        assertFalse(timer.state.value.isActive)
        assertNull(timer.state.value.remainingMs)
    }

    @Test
    fun stopAfterTrack_andCancel_updateStateProperly() = runTest {
        val store = InMemorySleepTimerStore()
        val timer = SleepTimerManager(
            scope = this,
            clockMs = { testScheduler.currentTime },
            wallClockMs = { 1_000_000L + testScheduler.currentTime },
            store = store,
        )
        timer.setStopAfterCurrentTrack()
        assertTrue(timer.state.value.stopAfterCurrentTrack)
        assertTrue(timer.state.value.isActive)
        assertNotNull(store.saved)

        timer.cancel()
        assertFalse(timer.state.value.isActive)
        assertFalse(timer.state.value.stopAfterCurrentTrack)
        assertNull(store.saved)
    }

    @Test
    fun persistedTimer_survivesProcessDeathAndIgnoresWallClockJump() = runTest {
        val store = InMemorySleepTimerStore()
        var elapsed = 10_000L
        var wall = 1_700_000_000_000L

        val firstInstance = SleepTimerManager(
            scope = this,
            clockMs = { elapsed + testScheduler.currentTime },
            wallClockMs = { wall + testScheduler.currentTime },
            store = store,
        )
        firstInstance.startDurationMs(10_000L)
        assertNotNull(store.saved)

        // Simulate process death + 4s elapsed + user manually changing wall clock by +2 hours
        elapsed += 4_000L
        wall += 7_204_000L
        firstInstance.cancelJobOnlyForTest(store)

        var finished = false
        val restored = SleepTimerManager(
            scope = this,
            clockMs = { elapsed + testScheduler.currentTime },
            wallClockMs = { wall + testScheduler.currentTime },
            store = store,
            onTimerFinished = { finished = true },
        )
        // Monotonic elapsedRealtime still has 6_000ms remaining despite wall-clock forward jump
        assertTrue(restored.state.value.isActive)
        assertEquals(6_000L, restored.state.value.remainingMs)

        advanceTimeBy(5_000L)
        runCurrent()
        assertFalse(finished)

        advanceTimeBy(1_500L)
        runCurrent()
        assertTrue(finished)
        assertNull(store.saved)
    }

    @Test
    fun persistedTimer_firesImmediatelyIfExpiredDuringDozeOrDeath() = runTest {
        val store = InMemorySleepTimerStore().apply {
            saved = PersistedSleepTimer(
                endElapsedRealtimeMs = 50_000L,
                wallEndAtMs = 1_700_000_050_000L,
                stopAfterCurrentTrack = false,
            )
        }
        var finished = false
        val restored = SleepTimerManager(
            scope = this,
            clockMs = { 65_000L },
            wallClockMs = { 1_700_000_065_000L },
            store = store,
            onTimerFinished = { finished = true },
        )
        assertTrue(finished)
        assertFalse(restored.state.value.isActive)
        assertNull(store.saved)
    }

    @Test
    fun persistedStopAfterTrack_restoresAcrossProcessRestart() = runTest {
        val store = InMemorySleepTimerStore()
        val first = SleepTimerManager(scope = this, clockMs = { 1_000L }, store = store)
        first.setStopAfterCurrentTrack()

        val restored = SleepTimerManager(scope = this, clockMs = { 5_000L }, store = store)
        assertTrue(restored.state.value.stopAfterCurrentTrack)
        assertTrue(restored.state.value.isActive)
    }

    @Test
    fun finishedEvents_emitsWhenTimerCompletesSoServiceCanObserveDirectly() = runTest {
        val timer = SleepTimerManager(
            scope = this,
            clockMs = { testScheduler.currentTime },
            wallClockMs = { 1_000_000L + testScheduler.currentTime },
        )
        var eventCount = 0
        val collectJob = launch {
            timer.finishedEvents.collect { eventCount++ }
        }
        runCurrent()

        timer.startDurationMs(2_000L)
        advanceTimeBy(2_500L)
        runCurrent()

        assertEquals(1, eventCount)
        assertFalse(timer.state.value.isActive)
        collectJob.cancel()
    }

    private fun SleepTimerManager.cancelJobOnlyForTest(store: InMemorySleepTimerStore) {
        val snapshot = store.saved
        cancel()
        store.saved = snapshot
    }
}
