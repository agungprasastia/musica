package com.music.musica.playback

import kotlin.math.abs
import kotlin.math.pow

/**
 * Computes per-track loudness normalization gain from YouTube's `loudnessDb` figure
 * (which measures integrated track loudness relative to YouTube's -14 LUFS target).
 *
 * Loud tracks (`loudnessDb > 0`) are attenuated up to [MIN_CORRECTION_DB] (-15 dB),
 * while quiet tracks (`loudnessDb < 0`) receive a conservative boost capped at
 * [MAX_CORRECTION_DB] (+3 dB) so the downstream stereo-linked [PeakLimiter] stays clean.
 */
object LoudnessNormalizer {
    const val MIN_CORRECTION_DB = -15.0
    const val MAX_CORRECTION_DB = 3.0
    private const val UNITY_DEADZONE_DB = 0.05

    fun correctionDbFor(loudnessDb: Double?): Double {
        if (loudnessDb == null || !loudnessDb.isFinite()) return 0.0
        return (-loudnessDb).coerceIn(MIN_CORRECTION_DB, MAX_CORRECTION_DB)
    }

    fun linearGainFor(loudnessDb: Double?): Float {
        val correctionDb = correctionDbFor(loudnessDb)
        if (abs(correctionDb) < UNITY_DEADZONE_DB) return 1f
        return 10.0.pow(correctionDb / 20.0).toFloat()
    }
}
