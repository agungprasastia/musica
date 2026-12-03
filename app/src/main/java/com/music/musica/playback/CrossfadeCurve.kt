package com.music.musica.playback

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

data class CrossfadeGains(
    val outgoingGain: Float,
    val incomingGain: Float,
    val headroomTrim: Float = CrossfadeCurve.blendHeadroomTrim(outgoingGain, incomingGain),
) {
    val effectiveOutgoingGain: Float get() = outgoingGain * headroomTrim
    val effectiveIncomingGain: Float get() = incomingGain * headroomTrim
}

/**
 * Equal-power crossfade curve with smooth blend headroom trim (`1 / (out + in)`)
 * so two overlapping 0 dBFS masters stay strictly at or below 1.00x combined peak
 * instead of clipping in the system mixer.
 */
object CrossfadeCurve {
    const val MIN_HEADROOM_TRIM = 0.5f

    fun blendHeadroomTrim(outgoingGain: Float, incomingGain: Float): Float {
        val sum = (outgoingGain.coerceAtLeast(0f) + incomingGain.coerceAtLeast(0f)).coerceAtLeast(1f)
        return (1f / sum).coerceIn(MIN_HEADROOM_TRIM, 1f)
    }

    fun equalPowerGains(progress: Float): CrossfadeGains {
        val t = progress.coerceIn(0f, 1f).toDouble()
        val angle = t * (PI / 2.0)
        val outGain = cos(angle).toFloat().coerceIn(0f, 1f)
        val inGain = sin(angle).toFloat().coerceIn(0f, 1f)
        return CrossfadeGains(
            outgoingGain = outGain,
            incomingGain = inGain,
            headroomTrim = blendHeadroomTrim(outGain, inGain),
        )
    }
}
