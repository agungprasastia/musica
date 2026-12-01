package com.music.musica.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

@OptIn(UnstableApi::class)
class LoudnessNormalizerTest {

    @Test
    fun linearGainFor_normalizesLoudAndQuietTracksWithinSafeBounds() {
        assertEquals(1f, LoudnessNormalizer.linearGainFor(null), 1e-5f)
        assertEquals(1f, LoudnessNormalizer.linearGainFor(Double.NaN), 1e-5f)
        assertEquals(1f, LoudnessNormalizer.linearGainFor(Double.POSITIVE_INFINITY), 1e-5f)
        assertEquals(1f, LoudnessNormalizer.linearGainFor(0.0), 1e-5f)

        // Loud master (+6 dB above YouTube -14 LUFS target) -> attenuated by -6 dB (~0.501x)
        val loudGain = LoudnessNormalizer.linearGainFor(6.0)
        assertEquals(10.0.pow(-6.0 / 20.0).toFloat(), loudGain, 1e-4f)

        // Quiet master (-2 dB below target) -> gently lifted by +2 dB (~1.259x)
        val quietGain = LoudnessNormalizer.linearGainFor(-2.0)
        assertEquals(10.0.pow(2.0 / 20.0).toFloat(), quietGain, 1e-4f)

        // Very quiet master (-10 dB) -> boost capped at +3 dB
        assertEquals(LoudnessNormalizer.MAX_CORRECTION_DB, LoudnessNormalizer.correctionDbFor(-10.0), 1e-5)
        assertEquals(10.0.pow(3.0 / 20.0).toFloat(), LoudnessNormalizer.linearGainFor(-10.0), 1e-4f)

        // Extremely loud master (+24 dB) -> attenuation capped at -15 dB
        assertEquals(LoudnessNormalizer.MIN_CORRECTION_DB, LoudnessNormalizer.correctionDbFor(24.0), 1e-5)
    }

    @Test
    fun processor_appliesPerPlayerLoudnessAndHeadroomTrimWithoutClipping() {
        val unityRms = measureRmsWithLoudnessAndTrim(loudnessDb = null, blendTrim = 1f, amplitude = 0.4)
        val loudTrackRms = measureRmsWithLoudnessAndTrim(loudnessDb = 6.0, blendTrim = 1f, amplitude = 0.4)
        val quietTrackRms = measureRmsWithLoudnessAndTrim(loudnessDb = -3.0, blendTrim = 1f, amplitude = 0.4)
        val trimmedRms = measureRmsWithLoudnessAndTrim(loudnessDb = null, blendTrim = 0.8409f, amplitude = 0.4)

        assertEquals(unityRms * 0.5012, loudTrackRms, 0.02)
        assertEquals(unityRms * 1.4125, quietTrackRms, 0.03)
        assertEquals(unityRms * 0.8409, trimmedRms, 0.02)
    }

    @Test
    fun processor_positiveLoudnessBoostOnHotSignalIsProtectedByPeakLimiter() {
        val processor = EqualizerProcessor()
        processor.setTuning(enabled = false, curve = EqCurve.FLAT, balance = 0f)
        processor.setLoudnessGain(LoudnessNormalizer.linearGainFor(-3.0), snap = true)
        val fmt = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
        processor.configure(fmt)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val frames = 2048
        val input = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder())
        for (f in 0 until frames) {
            val s = (0.90 * sin(2.0 * PI * 440.0 * f / 48_000.0)).toFloat()
            input.putFloat(s)
            input.putFloat(s)
        }
        input.flip()

        processor.queueInput(input)
        val out = processor.output.order(ByteOrder.nativeOrder())
        var maxPeak = 0f
        repeat(frames * 2) {
            val v = abs(out.float)
            if (v > maxPeak) maxPeak = v
        }
        assertTrue("Limiter must keep boosted peaks within <= 1.0 (got $maxPeak)", maxPeak <= 1.0f)
        assertTrue("Signal must still pass cleanly above 0.90 ceiling region (got $maxPeak)", maxPeak > 0.90f)
    }

    @Test
    fun processor_seedFromPreservesIncomingTracksOwnLoudnessGain() {
        val fmt = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        val outgoing = EqualizerProcessor()
        outgoing.setTuning(enabled = true, curve = manualCurve(EqualizerPreset.BASS_BOOST.bands), balance = 0.5f)
        outgoing.setLoudnessGain(LoudnessNormalizer.linearGainFor(8.0), snap = true)
        outgoing.configure(fmt)
        outgoing.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val incoming = EqualizerProcessor()
        val expectedIncomingGain = LoudnessNormalizer.linearGainFor(-2.0)
        incoming.setTuning(enabled = true, curve = manualCurve(EqualizerPreset.BASS_BOOST.bands), balance = 0.5f)
        incoming.setLoudnessGain(expectedIncomingGain, snap = true)
        incoming.seedFrom(outgoing)
        incoming.configure(fmt)
        incoming.flush(AudioProcessor.StreamMetadata.DEFAULT)

        assertEquals(0.5f, incoming.currentBalanceSnapshot(), 1e-4f)
        assertEquals(expectedIncomingGain, incoming.currentLoudnessGainSnapshot(), 1e-4f)
    }

    private fun measureRmsWithLoudnessAndTrim(
        loudnessDb: Double?,
        blendTrim: Float,
        amplitude: Double,
    ): Double {
        val processor = EqualizerProcessor()
        processor.setTuning(enabled = false, curve = EqCurve.FLAT, balance = 0f)
        processor.setLoudnessGain(LoudnessNormalizer.linearGainFor(loudnessDb), snap = true)
        processor.setBlendHeadroomTrim(blendTrim)
        val fmt = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        processor.configure(fmt)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val frames = 4096
        val input = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        for (f in 0 until frames) {
            val s = (amplitude * sin(2.0 * PI * 440.0 * f / 48_000.0) * 32767.0).toInt().toShort()
            input.putShort(s)
            input.putShort(s)
        }
        input.flip()

        processor.queueInput(input)
        val out = processor.output.order(ByteOrder.nativeOrder())
        var sumSq = 0.0
        var count = 0
        for (f in 0 until frames) {
            val l = out.short / 32768.0
            out.short
            if (f >= frames / 2) {
                sumSq += l * l
                count++
            }
        }
        return sqrt(sumSq / count)
    }
}
