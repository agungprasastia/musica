package com.music.musica.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

@OptIn(UnstableApi::class)
class EqualizerEngineTest {

    @Test
    fun presetMatching_findsExactPresetsAndFallsBackToCustom() {
        assertEquals(EqualizerPreset.FLAT, EqualizerPreset.matching(EqualizerPreset.FLAT.bands))
        assertEquals(EqualizerPreset.BASS_BOOST, EqualizerPreset.matching(EqualizerPreset.BASS_BOOST.bands))
        assertEquals(EqualizerPreset.VOCAL, EqualizerPreset.matching(EqualizerPreset.VOCAL.bands))
        assertEquals(EqualizerPreset.CUSTOM, EqualizerPreset.matching(listOf(1f, 2f, 3f, 0f, 0f, 0f, 0f)))
    }

    @Test
    fun toneCurve_tiltsWarmAndBrightAndAppliesPartialMakeupPreamp() {
        val warm = toneCurve(x = -4, y = 0, focused = false)
        assertTrue(warm.gainsDb[EqLayout.TONE_LOW] > 0f)
        assertTrue(warm.gainsDb[EqLayout.TONE_HIGH] < 0f)
        assertEquals(0f, warm.gainsDb[EqLayout.TONE_MID], 1e-4f)
        assertTrue("Boosted tone curve should apply negative makeup preamp", warm.preampDb < 0f)

        val focusedBright = toneCurve(x = 3, y = 2, focused = true)
        assertTrue(focusedBright.gainsDb[EqLayout.TONE_HIGH] > 0f)
        assertTrue(focusedBright.gainsDb[EqLayout.TONE_MID] > 0f)
        assertEquals(2.2f, focusedBright.qs[EqLayout.TONE_MID], 1e-4f)
    }

    @Test
    fun peakLimiter_clampsOversAboveCeilingAndReleasesSmoothly() {
        val limiter = PeakLimiter()
        limiter.configure(48_000)
        assertEquals(1f, limiter.gainFor(0.5f), 1e-5f)

        val g = limiter.gainFor(2.0f)
        assertEquals(PeakLimiter.CEILING / 2.0f, g, 1e-4f)
        val released = limiter.gainFor(0.2f)
        assertTrue("Limiter must release gradually, not jump to 1.0 in one sample", released > g && released < 1f)
    }

    @Test
    fun processor_flatBypassPreservesPcm16SamplesBitForBit() {
        val processor = EqualizerProcessor()
        processor.setTuning(enabled = false, curve = EqCurve.FLAT, balance = 0f)
        val fmt = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        assertEquals(fmt, processor.configure(fmt))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val frames = 256
        val input = ByteBuffer.allocateDirect(frames * 2 * 2).order(ByteOrder.nativeOrder())
        val expected = ShortArray(frames * 2) { i -> ((i * 137) % 16000 - 8000).toShort() }
        expected.forEach { input.putShort(it) }
        input.flip()

        processor.queueInput(input)
        val output = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(frames * 4, output.remaining())
        for (i in expected.indices) {
            assertEquals(expected[i], output.short)
        }
    }

    @Test
    fun processor_bassBoostRaises60HzEnergyRelativeTo10kHz() {
        val sampleRate = 48_000
        val subEnergyFlat = measureSineRms(sampleRate, 35.0, enabled = false, curve = manualCurve(EqualizerPreset.FLAT.bands))
        val subEnergyBoost = measureSineRms(sampleRate, 35.0, enabled = true, curve = manualCurve(EqualizerPreset.BASS_BOOST.bands))
        val lowEnergyBoost = measureSineRms(sampleRate, 60.0, enabled = true, curve = manualCurve(EqualizerPreset.BASS_BOOST.bands))
        val highEnergyBoost = measureSineRms(sampleRate, 10_000.0, enabled = true, curve = manualCurve(EqualizerPreset.BASS_BOOST.bands))

        assertTrue("Bass boost should lift 60 Hz strongly relative to 10 kHz", lowEnergyBoost > highEnergyBoost * 1.4)
        assertTrue("Low shelf passband (35 Hz) should remain boosted above flat even after makeup preamp", subEnergyBoost > subEnergyFlat * 1.1)
    }

    @Test
    fun processor_balanceHardRightSilencesLeftChannelOnPcm16AndFloat() {
        for (encoding in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT)) {
            val processor = EqualizerProcessor()
            processor.setTuning(enabled = true, curve = EqCurve.FLAT, balance = 1.0f)
            val fmt = AudioProcessor.AudioFormat(48_000, 2, encoding)
            assertEquals(fmt, processor.configure(fmt))
            processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

            val frames = 2048
            val bytesPerSample = if (encoding == C.ENCODING_PCM_16BIT) 2 else 4
            val input = ByteBuffer.allocateDirect(frames * 2 * bytesPerSample).order(ByteOrder.nativeOrder())
            for (f in 0 until frames) {
                val s = (0.3 * sin(2.0 * PI * 440.0 * f / 48_000.0)).toFloat()
                if (encoding == C.ENCODING_PCM_16BIT) {
                    val v = (s * 32767f).toInt().toShort()
                    input.putShort(v)
                    input.putShort(v)
                } else {
                    input.putFloat(s)
                    input.putFloat(s)
                }
            }
            input.flip()

            processor.queueInput(input)
            val out = processor.output.order(ByteOrder.nativeOrder())
            var leftPeak = 0f
            var rightPeak = 0f
            for (f in 0 until frames) {
                val l = if (encoding == C.ENCODING_PCM_16BIT) abs(out.short / 32768f) else abs(out.float)
                val r = if (encoding == C.ENCODING_PCM_16BIT) abs(out.short / 32768f) else abs(out.float)
                if (f > frames / 2) {
                    if (l > leftPeak) leftPeak = l
                    if (r > rightPeak) rightPeak = r
                }
            }
            assertTrue("Hard-right balance should mute left channel (encoding=$encoding, leftPeak=$leftPeak)", leftPeak < 0.005f)
            assertTrue("Hard-right balance should preserve right channel (encoding=$encoding, rightPeak=$rightPeak)", rightPeak > 0.25f)
            assertFalse(leftPeak.isNaN())
            assertFalse(rightPeak.isNaN())
        }
    }

    private fun measureSineRms(sampleRate: Int, hz: Double, enabled: Boolean, curve: EqCurve): Double {
        val processor = EqualizerProcessor()
        processor.setTuning(enabled = enabled, curve = curve, balance = 0f)
        val fmt = AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT)
        processor.configure(fmt)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val frames = 4096
        val input = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        for (f in 0 until frames) {
            val s = (0.25 * sin(2.0 * PI * hz * f / sampleRate) * 32767.0).toInt().toShort()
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
            out.short // skip R
            if (f >= frames / 2) {
                sumSq += l * l
                count++
            }
        }
        return sqrt(sumSq / count)
    }

    @Test
    fun processor_seedFromOutgoingGlidesSmoothlyInsteadOfSnapping() {
        val fmt = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        val outgoing = EqualizerProcessor()
        outgoing.setTuning(enabled = true, curve = manualCurve(EqualizerPreset.BASS_BOOST.bands), balance = 0.6f)
        outgoing.configure(fmt)
        outgoing.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val incoming = EqualizerProcessor()
        // Incoming targets flat/centered, but is seeded from outgoing Bass Boost + 0.6 balance
        incoming.setTuning(enabled = false, curve = EqCurve.FLAT, balance = 0f)
        incoming.seedFrom(outgoing)
        incoming.configure(fmt)
        incoming.flush(AudioProcessor.StreamMetadata.DEFAULT)

        // Immediately after configure + flush, seeded parameters are preserved (not snapped to 0)
        assertEquals(0.6f, incoming.currentBalanceSnapshot(), 1e-4f)
        assertTrue(incoming.currentGainDbSnapshot()[0] > 3f)

        // Feed one 64-frame block: balance should glide partway toward 0 instead of jumping to 0
        val oneBlock = ByteBuffer.allocateDirect(64 * 4).order(ByteOrder.nativeOrder())
        repeat(64 * 2) { oneBlock.putShort(1000) }
        oneBlock.flip()
        incoming.queueInput(oneBlock)
        val afterOneBlock = incoming.currentBalanceSnapshot()
        assertTrue("Expected smooth glide partway from 0.6 toward 0, got $afterOneBlock", afterOneBlock in 0.45f..0.58f)

        // Feed enough blocks to settle smoothly to 0
        val longBuf = ByteBuffer.allocateDirect(64 * 80 * 4).order(ByteOrder.nativeOrder())
        repeat(64 * 80 * 2) { longBuf.putShort(1000) }
        longBuf.flip()
        incoming.queueInput(longBuf)
        assertEquals(0f, incoming.currentBalanceSnapshot(), 0.01f)
    }
}
