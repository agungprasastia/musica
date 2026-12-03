package com.music.musica.playback

import android.content.Context
import android.os.SystemClock
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SleepTimerState(
    val remainingMs: Long? = null,
    val stopAfterCurrentTrack: Boolean = false,
) {
    val isActive: Boolean get() = remainingMs != null || stopAfterCurrentTrack
}

data class PersistedSleepTimer(
    val savedAtElapsedRealtimeMs: Long? = null,
    val endElapsedRealtimeMs: Long? = null,
    val wallEndAtMs: Long? = null,
    val stopAfterCurrentTrack: Boolean = false,
)

interface SleepTimerStore {
    fun load(): PersistedSleepTimer?
    fun save(state: PersistedSleepTimer)
    fun clear()
}

class SharedPrefsSleepTimerStore(context: Context) : SleepTimerStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): PersistedSleepTimer? {
        if (!prefs.getBoolean(KEY_ACTIVE, false)) return null
        val stopAfter = prefs.getBoolean(KEY_STOP_AFTER_TRACK, false)
        val savedElapsed = prefs.getLong(KEY_SAVED_ELAPSED_MS, -1L).takeIf { it > 0L }
        val elapsedEnd = prefs.getLong(KEY_END_ELAPSED_MS, -1L).takeIf { it > 0L }
        val wallEnd = prefs.getLong(KEY_END_WALL_MS, -1L).takeIf { it > 0L }
        if (!stopAfter && elapsedEnd == null && wallEnd == null) return null
        return PersistedSleepTimer(
            savedAtElapsedRealtimeMs = savedElapsed,
            endElapsedRealtimeMs = elapsedEnd,
            wallEndAtMs = wallEnd,
            stopAfterCurrentTrack = stopAfter,
        )
    }

    override fun save(state: PersistedSleepTimer) {
        prefs.edit {
            putBoolean(KEY_ACTIVE, true)
            putBoolean(KEY_STOP_AFTER_TRACK, state.stopAfterCurrentTrack)
            if (state.savedAtElapsedRealtimeMs != null) {
                putLong(KEY_SAVED_ELAPSED_MS, state.savedAtElapsedRealtimeMs)
            } else {
                remove(KEY_SAVED_ELAPSED_MS)
            }
            if (state.endElapsedRealtimeMs != null) {
                putLong(KEY_END_ELAPSED_MS, state.endElapsedRealtimeMs)
            } else {
                remove(KEY_END_ELAPSED_MS)
            }
            if (state.wallEndAtMs != null) {
                putLong(KEY_END_WALL_MS, state.wallEndAtMs)
            } else {
                remove(KEY_END_WALL_MS)
            }
        }
    }

    override fun clear() {
        prefs.edit { clear() }
    }

    private companion object {
        const val PREFS_NAME = "musica_sleep_timer"
        const val KEY_ACTIVE = "active"
        const val KEY_STOP_AFTER_TRACK = "stop_after_track"
        const val KEY_SAVED_ELAPSED_MS = "saved_elapsed_ms"
        const val KEY_END_ELAPSED_MS = "end_elapsed_ms"
        const val KEY_END_WALL_MS = "end_wall_ms"
    }
}

/**
 * Monotonic sleep timer driven by [SystemClock.elapsedRealtime] (immune to wall-clock changes
 * and Doze drift) with optional [SleepTimerStore] persistence across process death.
 */
class SleepTimerManager(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
    private val store: SleepTimerStore? = null,
    private val onTimerFinished: () -> Unit = {},
    private val onStateChanged: (SleepTimerState) -> Unit = {},
) {
    private val _state = MutableStateFlow(SleepTimerState())
    val state: StateFlow<SleepTimerState> = _state.asStateFlow()

    private val _finishedEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val finishedEvents: SharedFlow<Unit> = _finishedEvents.asSharedFlow()

    private var timerJob: Job? = null

    init {
        restorePersisted()
    }

    fun startMinutes(minutes: Int) {
        if (minutes <= 0) {
            cancel()
            return
        }
        startDurationMs(minutes * 60_000L)
    }

    fun startDurationMs(durationMs: Long) {
        if (durationMs <= 0L) {
            cancel()
            return
        }
        val nowElapsed = clockMs()
        val endElapsed = nowElapsed + durationMs
        val wallEnd = wallClockMs() + durationMs
        store?.save(
            PersistedSleepTimer(
                savedAtElapsedRealtimeMs = nowElapsed,
                endElapsedRealtimeMs = endElapsed,
                wallEndAtMs = wallEnd,
                stopAfterCurrentTrack = false,
            ),
        )
        scheduleUntil(endElapsed = endElapsed, initialRemainingMs = durationMs)
    }

    fun setStopAfterCurrentTrack() {
        timerJob?.cancel()
        timerJob = null
        store?.save(PersistedSleepTimer(stopAfterCurrentTrack = true))
        publish(SleepTimerState(remainingMs = null, stopAfterCurrentTrack = true))
    }

    fun cancel() {
        timerJob?.cancel()
        timerJob = null
        store?.clear()
        publish(SleepTimerState())
    }

    /**
     * Re-hydrates an active timer after process death or Doze wake.
     * Uses monotonic `elapsedRealtime` whenever the boot session is unchanged (immune to manual
     * or NTP wall-clock jumps), and falls back to `wallEndAtMs` only if a device reboot reset
     * `elapsedRealtime` backwards past `savedAtElapsedRealtimeMs`.
     */
    fun restorePersisted() {
        val persisted = store?.load() ?: return
        if (persisted.stopAfterCurrentTrack) {
            timerJob?.cancel()
            timerJob = null
            publish(SleepTimerState(remainingMs = null, stopAfterCurrentTrack = true))
            return
        }
        val nowElapsed = clockMs()
        val nowWall = wallClockMs()
        val elapsedLeft = persisted.endElapsedRealtimeMs?.let { it - nowElapsed }
        val wallLeft = persisted.wallEndAtMs?.let { it - nowWall }
        val deviceRebooted = persisted.savedAtElapsedRealtimeMs != null &&
            nowElapsed < persisted.savedAtElapsedRealtimeMs

        val effectiveLeft = when {
            !deviceRebooted && elapsedLeft != null -> elapsedLeft
            wallLeft != null -> wallLeft
            else -> elapsedLeft
        } ?: return

        if (effectiveLeft <= 0L) {
            store.clear()
            publish(SleepTimerState())
            notifyTimerFinished()
            return
        }
        scheduleUntil(endElapsed = nowElapsed + effectiveLeft, initialRemainingMs = effectiveLeft)
    }

    private fun scheduleUntil(endElapsed: Long, initialRemainingMs: Long) {
        timerJob?.cancel()
        publish(SleepTimerState(remainingMs = initialRemainingMs, stopAfterCurrentTrack = false))
        timerJob = scope.launch {
            while (isActive) {
                val left = endElapsed - clockMs()
                if (left <= 0L) {
                    store?.clear()
                    publish(SleepTimerState())
                    notifyTimerFinished()
                    break
                }
                publish(SleepTimerState(remainingMs = left, stopAfterCurrentTrack = false))
                delay(1_000L.coerceAtMost(left))
            }
        }
    }

    private fun notifyTimerFinished() {
        _finishedEvents.tryEmit(Unit)
        onTimerFinished()
    }

    private fun publish(newState: SleepTimerState) {
        _state.value = newState
        onStateChanged(newState)
    }
}
