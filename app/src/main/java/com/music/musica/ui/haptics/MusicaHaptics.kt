package com.music.musica.ui.haptics

import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Semantic tactile vocabulary tuned to Apple Music / Taptic Engine phrasing:
 * every rhythm completes in under 65ms so tactile feedback finishes synchronously with motion.
 */
enum class MusicaHaptic {
    Tick,
    Tap,
    Select,
    ToggleOn,
    ToggleOff,
    SkipNext,
    SkipPrevious,
    Resume,
    Pause,
    Expand,
    Slam,
}

internal enum class HapticBeatKind(
    val pulseMs: Long,
    val nominalAmplitude: Int,
) {
    Tick(pulseMs = 8L, nominalAmplitude = 110),
    LowTick(pulseMs = 10L, nominalAmplitude = 95),
    Click(pulseMs = 14L, nominalAmplitude = 210),
}

@Immutable
internal data class HapticBeat(
    val kind: HapticBeatKind,
    val scale: Float,
    val gapMs: Long,
)

internal fun rhythmFor(haptic: MusicaHaptic): List<HapticBeat> = when (haptic) {
    MusicaHaptic.Tick -> listOf(
        HapticBeat(HapticBeatKind.Tick, 0.35f, 0L),
    )
    MusicaHaptic.Tap -> listOf(
        HapticBeat(HapticBeatKind.Click, 0.50f, 0L),
    )
    MusicaHaptic.Select -> listOf(
        HapticBeat(HapticBeatKind.Tick, 0.40f, 0L),
        HapticBeat(HapticBeatKind.Click, 0.75f, 18L),
    )
    MusicaHaptic.ToggleOn -> listOf(
        HapticBeat(HapticBeatKind.Tick, 0.40f, 0L),
        HapticBeat(HapticBeatKind.Click, 0.90f, 14L),
    )
    MusicaHaptic.ToggleOff -> listOf(
        HapticBeat(HapticBeatKind.Click, 0.75f, 0L),
        HapticBeat(HapticBeatKind.Tick, 0.30f, 14L),
    )
    MusicaHaptic.SkipNext -> listOf(
        HapticBeat(HapticBeatKind.Tick, 0.40f, 0L),
        HapticBeat(HapticBeatKind.Tick, 0.55f, 16L),
        HapticBeat(HapticBeatKind.Click, 0.70f, 16L),
    )
    MusicaHaptic.SkipPrevious -> listOf(
        HapticBeat(HapticBeatKind.Click, 0.70f, 0L),
        HapticBeat(HapticBeatKind.Tick, 0.55f, 16L),
        HapticBeat(HapticBeatKind.Tick, 0.40f, 16L),
    )
    MusicaHaptic.Resume -> listOf(
        HapticBeat(HapticBeatKind.LowTick, 0.50f, 0L),
        HapticBeat(HapticBeatKind.Click, 0.85f, 22L),
    )
    MusicaHaptic.Pause -> listOf(
        HapticBeat(HapticBeatKind.Click, 0.85f, 0L),
        HapticBeat(HapticBeatKind.LowTick, 0.40f, 22L),
    )
    MusicaHaptic.Expand -> listOf(
        HapticBeat(HapticBeatKind.Tick, 0.30f, 0L),
        HapticBeat(HapticBeatKind.Tick, 0.45f, 12L),
        HapticBeat(HapticBeatKind.Click, 0.60f, 12L),
    )
    MusicaHaptic.Slam -> listOf(
        HapticBeat(HapticBeatKind.Click, 1.00f, 0L),
        HapticBeat(HapticBeatKind.LowTick, 0.60f, 24L),
    )
}

internal fun totalRhythmDurationMs(beats: List<HapticBeat>): Long {
    if (beats.isEmpty()) return 0L
    var total = 0L
    beats.forEachIndexed { idx, beat ->
        if (idx > 0) total += beat.gapMs
        total += beat.kind.pulseMs
    }
    return total
}

interface MusicaHaptics {
    fun play(haptic: MusicaHaptic)
}

object NoOpMusicaHaptics : MusicaHaptics {
    override fun play(haptic: MusicaHaptic) = Unit
}

val LocalMusicaHaptics = staticCompositionLocalOf<MusicaHaptics> { NoOpMusicaHaptics }

private class AndroidMusicaHaptics(context: Context) : MusicaHaptics {
    private val appContext = context.applicationContext

    override fun play(haptic: MusicaHaptic) {
        HapticMotor.of(appContext)?.play(haptic)
    }
}

@Composable
fun rememberMusicaHaptics(): MusicaHaptics {
    val context = LocalContext.current
    return remember(context) { AndroidMusicaHaptics(context) }
}

private class HapticMotor private constructor(
    private val vibrator: Vibrator,
    private val effects: Map<MusicaHaptic, VibrationEffect>,
    private val enabled: AtomicBoolean,
) {
    fun play(haptic: MusicaHaptic) {
        if (!enabled.get()) return
        val effect = effects[haptic] ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vibrator.vibrate(effect, Api33TouchAttributes.instance)
            } else {
                vibrator.vibrate(effect)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private object Api33TouchAttributes {
        val instance: VibrationAttributes = VibrationAttributes.Builder()
            .setUsage(VibrationAttributes.USAGE_TOUCH)
            .build()
    }

    companion object {
        @Volatile
        private var cached: HapticMotor? = null

        @Volatile
        private var probed = false

        fun of(context: Context): HapticMotor? {
            if (probed) return cached
            synchronized(this) {
                if (probed) return cached
                cached = runCatching { build(context.applicationContext) }.getOrNull()
                probed = true
                return cached
            }
        }

        private fun build(appContext: Context): HapticMotor? {
            val vibrator = resolveVibrator(appContext) ?: return null
            if (!vibrator.hasVibrator()) return null

            val supportsAmplitude = vibrator.hasAmplitudeControl()
            val compiled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && supportsPrimitives(vibrator)) {
                MusicaHaptic.entries.associateWith { compileComposition(rhythmFor(it)) }
            } else if (supportsAmplitude) {
                MusicaHaptic.entries.associateWith { compileAmplitudeWaveform(rhythmFor(it)) }
            } else {
                MusicaHaptic.entries.associateWith { compileCoarseWaveform(rhythmFor(it)) }
            }

            val enabledFlag = AtomicBoolean(readSystemHapticsEnabled(appContext))
            runCatching {
                @Suppress("DEPRECATION")
                val uri = Settings.System.getUriFor(Settings.System.HAPTIC_FEEDBACK_ENABLED)
                val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        enabledFlag.set(readSystemHapticsEnabled(appContext))
                    }
                }
                appContext.contentResolver.registerContentObserver(uri, false, observer)
            }

            return HapticMotor(vibrator, compiled, enabledFlag)
        }

        @RequiresApi(Build.VERSION_CODES.R)
        private fun supportsPrimitives(vibrator: Vibrator): Boolean = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                vibrator.areAllPrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_TICK,
                    VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                    VibrationEffect.Composition.PRIMITIVE_CLICK,
                )
            } else {
                vibrator.areAllPrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_TICK,
                    VibrationEffect.Composition.PRIMITIVE_CLICK,
                )
            }
        }.getOrDefault(false)

        private fun resolveVibrator(context: Context): Vibrator? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)
            }

        private fun readSystemHapticsEnabled(context: Context): Boolean =
            runCatching {
                @Suppress("DEPRECATION")
                Settings.System.getInt(
                    context.contentResolver,
                    Settings.System.HAPTIC_FEEDBACK_ENABLED,
                    1,
                ) != 0
            }.getOrDefault(true)

        @RequiresApi(Build.VERSION_CODES.R)
        private fun compileComposition(beats: List<HapticBeat>): VibrationEffect {
            val comp = VibrationEffect.startComposition()
            beats.forEachIndexed { idx, beat ->
                val primitive = when (beat.kind) {
                    HapticBeatKind.Tick -> VibrationEffect.Composition.PRIMITIVE_TICK
                    HapticBeatKind.LowTick -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        VibrationEffect.Composition.PRIMITIVE_LOW_TICK
                    } else {
                        VibrationEffect.Composition.PRIMITIVE_TICK
                    }
                    HapticBeatKind.Click -> VibrationEffect.Composition.PRIMITIVE_CLICK
                }
                comp.addPrimitive(
                    primitive,
                    beat.scale.coerceIn(0.05f, 1f),
                    if (idx == 0) 0 else beat.gapMs.toInt().coerceAtLeast(0),
                )
            }
            return comp.compose()
        }

        private fun compileAmplitudeWaveform(beats: List<HapticBeat>): VibrationEffect {
            val timings = LongArray(beats.size * 2)
            val amplitudes = IntArray(beats.size * 2)
            beats.forEachIndexed { idx, beat ->
                timings[idx * 2] = if (idx == 0) 0L else beat.gapMs
                amplitudes[idx * 2] = 0
                timings[idx * 2 + 1] = beat.kind.pulseMs
                amplitudes[idx * 2 + 1] = (beat.kind.nominalAmplitude * beat.scale)
                    .toInt()
                    .coerceIn(1, 255)
            }
            return VibrationEffect.createWaveform(timings, amplitudes, -1)
        }

        private fun compileCoarseWaveform(beats: List<HapticBeat>): VibrationEffect {
            val chosen = if (beats.size <= 2) beats else listOf(beats.first(), beats.last())
            val timings = LongArray(chosen.size * 2)
            chosen.forEachIndexed { idx, beat ->
                timings[idx * 2] = if (idx == 0) 0L else maxOf(beat.gapMs, 18L)
                timings[idx * 2 + 1] = beat.kind.pulseMs
            }
            return VibrationEffect.createWaveform(timings, -1)
        }
    }
}
