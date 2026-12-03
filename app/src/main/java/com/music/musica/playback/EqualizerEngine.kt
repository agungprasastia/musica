package com.music.musica.playback

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

@Serializable
enum class EqualizerMode {
    DYNAMIC,
    MANUAL,
}

enum class FilterKind {
    BELL,
    LOW_SHELF,
    HIGH_SHELF,
}

data class FilterSlot(
    val kind: FilterKind,
    val frequencyHz: Float,
)

/**
 * Fixed 10-slot filter cascade shared by both Dynamic and Manual equalizer tabs.
 *
 * Keeping all 10 filter identities fixed and holding inactive slots at 0 dB ensures
 * switching modes or presets glides filter gains cleanly without recreating the cascade
 * or causing mid-stream audio clicks.
 */
object EqLayout {
    val MANUAL_BANDS_HZ = floatArrayOf(60f, 150f, 400f, 1_000f, 2_500f, 6_000f, 14_000f)

    const val MANUAL_Q = 1.0f
    const val MANUAL_FIRST = 0
    const val MANUAL_COUNT = 7

    const val TONE_LOW = 7
    const val TONE_MID = 8
    const val TONE_HIGH = 9
    const val SLOTS = 10

    const val MANUAL_RANGE_DB = 12f
    const val TONE_STEPS = 5
    const val TONE_DB_PER_STEP = 1.2f

    val slots: List<FilterSlot> = buildList {
        MANUAL_BANDS_HZ.forEachIndexed { index, hz ->
            val kind = when (index) {
                0 -> FilterKind.LOW_SHELF
                MANUAL_BANDS_HZ.lastIndex -> FilterKind.HIGH_SHELF
                else -> FilterKind.BELL
            }
            add(FilterSlot(kind, hz))
        }
        add(FilterSlot(FilterKind.LOW_SHELF, 250f))
        add(FilterSlot(FilterKind.BELL, 1_000f))
        add(FilterSlot(FilterKind.HIGH_SHELF, 4_000f))
    }
}

@Serializable
enum class EqualizerPreset(vararg val bandsDb: Float) {
    FLAT(0f, 0f, 0f, 0f, 0f, 0f, 0f),
    ACOUSTIC(3f, 1.5f, 0f, 1.5f, 2.5f, 2f, 1f),
    BASS_BOOST(6f, 4f, 1.5f, 0f, 0f, 0f, 0f),
    BASS_CUT(-6f, -4f, -1.5f, 0f, 0f, 0f, 0f),
    VOCAL(-3f, -1.5f, 1f, 3.5f, 3f, 1f, -1f),
    TREBLE_BOOST(0f, 0f, 0f, 0f, 1.5f, 3.5f, 5f),
    TREBLE_CUT(0f, 0f, 0f, 0f, -1.5f, -3.5f, -5f),
    LOUDNESS(6f, 3.5f, 0f, -1.5f, -1f, 2f, 5f),
    SPOKEN_WORD(-5f, -2.5f, 1.5f, 4f, 3.5f, 1.5f, -2f),
    ELECTRONIC(5f, 3f, -1f, 0f, 1f, 3f, 4f),
    ROCK(4f, 2.5f, -1f, -1.5f, 1f, 3f, 3.5f),
    HIP_HOP(6f, 4f, 0.5f, -1f, 0.5f, 2f, 2.5f),
    JAZZ(3f, 1.5f, 0f, 1f, 1.5f, 2f, 2.5f),
    CLASSICAL(3f, 2f, 0f, 0f, 1f, 2.5f, 3f),
    SMALL_SPEAKERS(5f, 4f, 2f, 0.5f, 0f, -1f, -2f),
    LATE_NIGHT(3f, 1f, 0f, 1.5f, 1f, -1f, -3f),
    CUSTOM,
    ;

    val bands: List<Float> get() = bandsDb.toList()

    companion object {
        fun matching(bandsDb: List<Float>): EqualizerPreset = entries.firstOrNull { preset ->
            preset != CUSTOM && preset.bandsDb.size == bandsDb.size &&
                preset.bandsDb.indices.all { abs(preset.bandsDb[it] - bandsDb[it]) < 0.05f }
        } ?: CUSTOM
    }
}

class EqCurve(
    val gainsDb: FloatArray,
    val qs: FloatArray,
    val preampDb: Float,
) {
    companion object {
        val FLAT = of(FloatArray(EqLayout.SLOTS), FloatArray(EqLayout.SLOTS) { 0.707f })

        fun of(gainsDb: FloatArray, qs: FloatArray): EqCurve =
            EqCurve(gainsDb, qs, preampFor(gainsDb, qs))
    }
}

fun manualCurve(bandsDb: List<Float>): EqCurve {
    val gains = FloatArray(EqLayout.SLOTS)
    val qs = FloatArray(EqLayout.SLOTS) { 0.707f }
    for (band in 0 until EqLayout.MANUAL_COUNT) {
        gains[EqLayout.MANUAL_FIRST + band] =
            bandsDb.getOrElse(band) { 0f }.coerceIn(-EqLayout.MANUAL_RANGE_DB, EqLayout.MANUAL_RANGE_DB)
        qs[EqLayout.MANUAL_FIRST + band] = EqLayout.MANUAL_Q
    }
    return EqCurve.of(gains, qs)
}

/**
 * Computes the Dynamic Tone Pad curve.
 * [x] tilts warm (left) to bright (right); [y] scoops (down) or lifts (up) the midrange;
 * [focused] narrows bandwidth (higher Q) for tighter tonal shaping.
 */
fun toneCurve(x: Int, y: Int, focused: Boolean): EqCurve {
    val gains = FloatArray(EqLayout.SLOTS)
    val qs = FloatArray(EqLayout.SLOTS) { 0.707f }
    val steps = EqLayout.TONE_STEPS
    val tilt = x.coerceIn(-steps, steps) * EqLayout.TONE_DB_PER_STEP
    val contour = y.coerceIn(-steps, steps) * EqLayout.TONE_DB_PER_STEP

    gains[EqLayout.TONE_LOW] = -tilt
    gains[EqLayout.TONE_HIGH] = tilt
    gains[EqLayout.TONE_MID] = contour

    val shelfQ = if (focused) 0.9f else 0.5f
    val bellQ = if (focused) 2.2f else 0.7f
    qs[EqLayout.TONE_LOW] = shelfQ
    qs[EqLayout.TONE_HIGH] = shelfQ
    qs[EqLayout.TONE_MID] = bellQ
    return EqCurve.of(gains, qs)
}

private fun preampFor(gainsDb: FloatArray, qs: FloatArray): Float {
    var peak = 0f
    for (point in 0 until RESPONSE_POINTS) {
        val hz = responseFrequency(point)
        var sum = 0f
        for (slot in 0 until EqLayout.SLOTS) {
            sum += sectionGainDb(EqLayout.slots[slot], gainsDb[slot], qs[slot], hz)
        }
        if (sum > peak) peak = sum
    }
    return -peak * MAKEUP_FRACTION
}

private fun responseFrequency(point: Int): Float {
    val fraction = point.toDouble() / (RESPONSE_POINTS - 1)
    return (20.0 * 1_000.0.pow(fraction)).toFloat()
}

internal fun sectionGainDb(slot: FilterSlot, gainDb: Float, q: Float, hz: Float): Float {
    if (abs(gainDb) < 0.01f) return 0f
    val a = 10.0.pow(gainDb / 40.0)
    val a2 = a * a
    val x = (hz / slot.frequencyHz).toDouble()
    val x2 = x * x
    val qq = (q * q).toDouble()
    val magnitude = when (slot.kind) {
        FilterKind.BELL -> {
            val flat = (1 - x2) * (1 - x2)
            sqrt((flat + x2 * a2 / qq) / (flat + x2 / (a2 * qq)))
        }
        FilterKind.LOW_SHELF -> {
            val common = x2 * a / qq
            a * sqrt(((a - x2) * (a - x2) + common) / ((1 - a * x2) * (1 - a * x2) + common))
        }
        FilterKind.HIGH_SHELF -> {
            val common = x2 * a / qq
            a * sqrt(((1 - a * x2) * (1 - a * x2) + common) / ((a - x2) * (a - x2) + common))
        }
    }
    return (20.0 * log10(magnitude)).toFloat()
}

/**
 * Stereo-linked peak catcher preventing clipping from partial make-up attenuation.
 * Instant attack with smooth 100 ms release so bass boosts stay clean without audible grit.
 */
class PeakLimiter {
    private var releaseCoef = 1f
    private var reduction = 1f

    val isSettled: Boolean
        get() = reduction >= PARK_REDUCTION

    fun configure(sampleRate: Int) {
        releaseCoef = if (sampleRate <= 0) {
            1f
        } else {
            (1.0 - exp(-1.0 / (RELEASE_SECONDS * sampleRate))).toFloat()
        }
        reduction = 1f
    }

    fun reset() {
        reduction = 1f
    }

    fun gainFor(peak: Float): Float {
        val wanted = if (peak > CEILING) CEILING / peak else 1f
        reduction = if (wanted < reduction) wanted else reduction + (wanted - reduction) * releaseCoef
        return reduction
    }

    companion object {
        const val CEILING = 0.985f

        /**
         * Reduction level (~0.25 dB) below which the limiter is still actively releasing.
         * Kept safely below [CEILING] so modern 0 dBFS masters do not pin [isSettled] false
         * and trap [EqualizerProcessor] out of bit-exact bypass when EQ/normalization is off.
         */
        const val PARK_REDUCTION = 0.97f
        private const val RELEASE_SECONDS = 0.1
    }
}

private const val MAKEUP_FRACTION = 0.5f
private const val RESPONSE_POINTS = 96
