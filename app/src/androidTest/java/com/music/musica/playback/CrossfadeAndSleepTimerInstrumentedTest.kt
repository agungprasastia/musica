package com.music.musica.playback

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CrossfadeAndSleepTimerInstrumentedTest {

    private lateinit var context: Context
    private lateinit var store: SharedPrefsSleepTimerStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        store = SharedPrefsSleepTimerStore(context)
        store.clear()
    }

    @After
    fun tearDown() {
        store.clear()
    }

    @Test
    fun sharedPrefsSleepTimerStore_persistsAndRestoresAcrossManagerInstances() {
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            var monotonic = 100_000L
            var wall = 1_750_000_000_000L
            val manager1 = SleepTimerManager(
                scope = scope1,
                clockMs = { monotonic },
                wallClockMs = { wall },
                store = store,
            )
            manager1.startDurationMs(30_000L)
            scope1.cancel()

            monotonic += 5_000L
            wall += 5_000L
            val manager2 = SleepTimerManager(
                scope = scope2,
                clockMs = { monotonic },
                wallClockMs = { wall },
                store = store,
            )
            assertTrue(manager2.state.value.isActive)
            assertEquals(25_000L, manager2.state.value.remainingMs)
            manager2.cancel()
            assertFalse(manager2.state.value.isActive)
        } finally {
            scope1.cancel()
            scope2.cancel()
        }
    }

    @Test
    fun crossfadeStateMachine_interruptionsMidFadeCancelAndPreventDuplicateSwap() {
        val sm = CrossfadeStateMachine()
        // Simulate mid-fade interruption (pause / focus-loss / seek / skip)
        sm.beginArming(targetIndex = 2)
        assertTrue(sm.markReadyAndBeginFade(expectedTargetIndex = 2))
        sm.advance(0.45f)
        assertEquals(CrossfadePhase.FADING, sm.status.phase)

        // Focus loss or pause cancels cleanly and restores outgoing gain to 1.0
        sm.cancel()
        assertEquals(CrossfadePhase.IDLE, sm.status.phase)
        assertEquals(1f, sm.status.outgoingGain, 0.001f)
        assertFalse(sm.tryClaimSwap(2))

        // Next fade cycle completes with strict single-owner swap claim
        sm.beginArming(targetIndex = 3)
        assertTrue(sm.markReadyAndBeginFade(expectedTargetIndex = 3))
        assertTrue(sm.advance(1.0f))
        assertTrue(sm.tryClaimSwap(3))
        assertFalse(sm.tryClaimSwap(3))
        sm.resetAfterSwap()
        assertEquals(CrossfadePhase.IDLE, sm.status.phase)
    }
}
