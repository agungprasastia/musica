package com.music.musica.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Zero-allocation Media3 [BaseAudioProcessor] implementing a 10-slot trapezoidal
 * State-Variable Filter (SVF) equalizer, partial make-up preamp, stereo L/R balance,
 * smooth parameter gliding, and stereo-linked [PeakLimiter].
 *
 * Supports both 16-bit integer PCM ([C.ENCODING_PCM_16BIT]) and 32-bit float PCM
 * ([C.ENCODING_PCM_FLOAT]).
 */
@UnstableApi
class EqualizerProcessor : BaseAudioProcessor() {

    private class Tuning(val curve: EqCurve, val balance: Float) {
        companion object {
            val OFF = Tuning(EqCurve.FLAT, 0f)
        }
    }

    private class LoudnessTarget(val gain: Float, val snapSeq: Long)

    @Volatile
    private var target: Tuning = Tuning.OFF

    private val snapSeqGen = AtomicLong(0L)

    @Volatile
    private var loudnessTarget: LoudnessTarget = LoudnessTarget(1f, 0L)

    private var appliedSnapSeq: Long = 0L

    @Volatile
    private var targetBlendTrim: Float = 1f

    private var inBypass: Boolean = false
    private var currentMasterGain: Float = 1f

    internal class GlideSnapshot(
        val gainsDb: FloatArray,
        val qs: FloatArray,
        val preampDb: Float,
        val balance: Float,
    )

    @Volatile
    private var pendingSeed: GlideSnapshot? = null

    private val snapshotLock = Any()
    private val publishedGainDb = FloatArray(EqLayout.SLOTS)
    private val publishedQ = FloatArray(EqLayout.SLOTS) { 0.707f }
    private var publishedPreampDb = 0f
    private var publishedBalance = 0f

    private var encoding: Int = C.ENCODING_INVALID
    private var channelCount: Int = 0
    private var sampleRate: Int = 0

    private val currentGainDb = FloatArray(EqLayout.SLOTS)
    private val currentQ = FloatArray(EqLayout.SLOTS) { 0.707f }
    private var currentPreampDb = 0f
    private var currentBalance = 0f
    private var currentLoudnessGain = 1f
    private var currentBlendTrim = 1f

    private val coeffA1 = FloatArray(EqLayout.SLOTS)
    private val coeffA2 = FloatArray(EqLayout.SLOTS)
    private val coeffA3 = FloatArray(EqLayout.SLOTS)
    private val mixInput = FloatArray(EqLayout.SLOTS)
    private val mixBand = FloatArray(EqLayout.SLOTS)
    private val mixLow = FloatArray(EqLayout.SLOTS)

    private val activeSlots = IntArray(EqLayout.SLOTS)
    private val running = BooleanArray(EqLayout.SLOTS)

    private var state = FloatArray(0)
    private var channelGain = FloatArray(0)
    private var frame = FloatArray(0)

    private val limiter = PeakLimiter()

    /**
     * Updates target EQ curve and balance from the UI/settings thread.
     * Setting [enabled] = false targets a flat curve and centered balance so the processor
     * glides smoothly to bypass rather than clicking mid-audio.
     */
    fun setTuning(enabled: Boolean, curve: EqCurve, balance: Float) {
        target = if (enabled) Tuning(curve, balance.coerceIn(-1f, 1f)) else Tuning.OFF
    }

    /**
     * Sets per-track linear loudness normalization gain (computed from YouTube's `loudnessDb`).
     * Applied inside this player's DSP chain ahead of [PeakLimiter] so each player in a dual-player
     * crossfade levels its own track independently without clipping.
     */
    fun setLoudnessGain(gain: Float, snap: Boolean = false) {
        val safe = if (gain.isFinite()) gain.coerceIn(MIN_LOUDNESS_LINEAR, MAX_LOUDNESS_LINEAR) else 1f
        val seq = if (snap) snapSeqGen.incrementAndGet() else loudnessTarget.snapSeq
        loudnessTarget = LoudnessTarget(safe, seq)
    }

    /**
     * Sets temporary headroom attenuation applied during equal-power crossfade overlap
     * (`1 / sqrt(outGain + inGain)`), smoothly glided on the audio thread.
     */
    fun setBlendHeadroomTrim(trim: Float) {
        val safe = if (trim.isFinite()) trim.coerceIn(CrossfadeCurve.MIN_HEADROOM_TRIM, 1f) else 1f
        targetBlendTrim = safe
    }

    val isEnabled: Boolean
        get() = target !== Tuning.OFF

    /**
     * Captures the instantaneous smoothed parameter state of this processor so an incoming
     * crossfade standby processor can glide continuously from the outgoing state instead of
     * snapping cold on configure/flush.
     */
    internal fun captureGlideSnapshot(): GlideSnapshot = synchronized(snapshotLock) {
        GlideSnapshot(
            gainsDb = publishedGainDb.copyOf(),
            qs = publishedQ.copyOf(),
            preampDb = publishedPreampDb,
            balance = publishedBalance,
        )
    }

    private fun publishGlideSnapshot() {
        synchronized(snapshotLock) {
            currentGainDb.copyInto(publishedGainDb)
            currentQ.copyInto(publishedQ)
            publishedPreampDb = currentPreampDb
            publishedBalance = currentBalance
        }
    }

    /**
     * Seeds this processor's starting glide parameters from [outgoing] so its next
     * `onConfigure` / `onFlush` smoothly glides into [target] without a step discontinuity.
     */
    fun seedFrom(outgoing: EqualizerProcessor) {
        val snap = outgoing.captureGlideSnapshot()
        pendingSeed = snap
        synchronized(snapshotLock) {
            snap.gainsDb.copyInto(publishedGainDb)
            snap.qs.copyInto(publishedQ)
            publishedPreampDb = snap.preampDb
            publishedBalance = snap.balance
        }
    }

    internal fun currentGainDbSnapshot(): FloatArray = synchronized(snapshotLock) { publishedGainDb.copyOf() }

    internal fun currentBalanceSnapshot(): Float = synchronized(snapshotLock) { publishedBalance }

    internal fun currentLoudnessGainSnapshot(): Float = currentLoudnessGain

    internal fun currentBlendTrimSnapshot(): Float = currentBlendTrim

    internal fun isInBypassSnapshot(): Boolean = inBypass

    internal fun isFilterStateZeroed(): Boolean = state.all { it == 0f } && running.none { it }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val supported = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (!supported || inputAudioFormat.channelCount < 1 || inputAudioFormat.sampleRate <= 0) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        // Keep onConfigure pure: DefaultAudioSink invokes configure(newFormat) before draining the
        // outgoing gapless track's remaining PCM buffers; BaseAudioProcessor promotes pending
        // format to super.inputAudioFormat right before onFlush().
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        val fmt = super.inputAudioFormat
        if (fmt != AudioProcessor.AudioFormat.NOT_SET && fmt.channelCount >= 1 && fmt.sampleRate > 0) {
            encoding = fmt.encoding
            sampleRate = fmt.sampleRate
            channelCount = fmt.channelCount

            val requiredStateSize = channelCount * EqLayout.SLOTS * 2
            if (state.size != requiredStateSize) state = FloatArray(requiredStateSize) else state.fill(0f)
            if (channelGain.size != channelCount) channelGain = FloatArray(channelCount) { 1f }
            if (frame.size != channelCount) frame = FloatArray(channelCount)
            limiter.configure(sampleRate)
        } else {
            state.fill(0f)
            limiter.reset()
        }
        running.fill(false)
        inBypass = false
        applySeedOrSnapToTarget()
    }

    override fun onReset() {
        state = FloatArray(0)
        channelGain = FloatArray(0)
        frame = FloatArray(0)
        running.fill(false)
        inBypass = false
        limiter.reset()
        encoding = C.ENCODING_INVALID
        channelCount = 0
        sampleRate = 0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytesPerSample = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_FLOAT -> 4
            else -> return
        }
        val bytesPerFrame = bytesPerSample * channelCount
        if (bytesPerFrame == 0) return
        val frameCount = inputBuffer.remaining() / bytesPerFrame
        if (frameCount == 0) return

        val outputBytes = frameCount * bytesPerFrame
        val outputBuffer = replaceOutputBuffer(outputBytes)
        pendingSeed = null
        val lt = loudnessTarget
        val trimTarget = targetBlendTrim
        if (lt.snapSeq != appliedSnapSeq) {
            currentLoudnessGain = lt.gain
            currentBlendTrim = trimTarget
            appliedSnapSeq = lt.snapSeq
        }
        val tuning = target
        val loudnessTargetGain = lt.gain
        if (isFlat(tuning, loudnessTargetGain, trimTarget) && isSettled(tuning, loudnessTargetGain, trimTarget)) {
            if (!inBypass) {
                state.fill(0f)
                running.fill(false)
                snapToTarget(tuning, loudnessTargetGain, trimTarget)
                publishGlideSnapshot()
                inBypass = true
            }
            limiter.reset()
            val savedLimit = inputBuffer.limit()
            inputBuffer.limit(inputBuffer.position() + outputBytes)
            outputBuffer.put(inputBuffer)
            inputBuffer.limit(savedLimit)
            outputBuffer.flip()
            return
        }
        if (inBypass) {
            state.fill(0f)
            running.fill(false)
            inBypass = false
        }

        inputBuffer.order(ByteOrder.nativeOrder())
        outputBuffer.order(ByteOrder.nativeOrder())

        when (encoding) {
            C.ENCODING_PCM_16BIT -> processPcm16(inputBuffer, outputBuffer, frameCount, tuning, loudnessTargetGain, trimTarget)
            C.ENCODING_PCM_FLOAT -> processPcmFloat(inputBuffer, outputBuffer, frameCount, tuning, loudnessTargetGain, trimTarget)
        }
        publishGlideSnapshot()
        outputBuffer.flip()
    }

    private fun processPcm16(
        inputBuffer: ByteBuffer,
        outputBuffer: ByteBuffer,
        frameCount: Int,
        tuning: Tuning,
        loudnessTargetGain: Float,
        trimTarget: Float,
    ) {
        val invScale = 1.0f / 32768.0f
        var remaining = frameCount
        while (remaining > 0) {
            val block = min(remaining, GLIDE_FRAMES)
            glideTowards(tuning, loudnessTargetGain, trimTarget)
            val active = prepareSections()
            prepareChannelGains()
            val needsLimiter = active > 0 || currentMasterGain > 1.0001f || !limiter.isSettled
            if (!needsLimiter) {
                limiter.reset()
            }

            repeat(block) {
                var peak = 0f
                for (channel in 0 until channelCount) {
                    var sample = inputBuffer.short.toFloat() * invScale
                    for (index in 0 until active) {
                        sample = section(activeSlots[index], channel, sample)
                    }
                    sample *= channelGain[channel]
                    frame[channel] = sample
                    if (needsLimiter) {
                        val mag = abs(sample)
                        if (mag > peak) peak = mag
                    }
                }
                val gain = if (needsLimiter) limiter.gainFor(peak) else 1f
                for (channel in 0 until channelCount) {
                    outputBuffer.putShort(clampPcm16(frame[channel] * gain))
                }
            }
            flushDenormals(active)
            remaining -= block
        }
    }

    private fun processPcmFloat(
        inputBuffer: ByteBuffer,
        outputBuffer: ByteBuffer,
        frameCount: Int,
        tuning: Tuning,
        loudnessTargetGain: Float,
        trimTarget: Float,
    ) {
        var remaining = frameCount
        while (remaining > 0) {
            val block = min(remaining, GLIDE_FRAMES)
            glideTowards(tuning, loudnessTargetGain, trimTarget)
            val active = prepareSections()
            prepareChannelGains()
            val needsLimiter = active > 0 || currentMasterGain > 1.0001f || !limiter.isSettled
            if (!needsLimiter) {
                limiter.reset()
            }

            repeat(block) {
                var peak = 0f
                for (channel in 0 until channelCount) {
                    val raw = inputBuffer.float
                    var sample = if (raw.isFinite()) raw else 0f
                    for (index in 0 until active) {
                        sample = section(activeSlots[index], channel, sample)
                    }
                    sample *= channelGain[channel]
                    frame[channel] = sample
                    if (needsLimiter) {
                        val mag = abs(sample)
                        if (mag > peak) peak = mag
                    }
                }
                val gain = if (needsLimiter) limiter.gainFor(peak) else 1f
                for (channel in 0 until channelCount) {
                    outputBuffer.putFloat((frame[channel] * gain).coerceIn(-1f, 1f))
                }
            }
            flushDenormals(active)
            remaining -= block
        }
    }

    private fun applySeedOrSnapToTarget() {
        val lt = loudnessTarget
        val trim = targetBlendTrim
        val seed = pendingSeed
        if (seed != null) {
            seed.gainsDb.copyInto(currentGainDb)
            seed.qs.copyInto(currentQ)
            currentPreampDb = seed.preampDb
            currentBalance = seed.balance
        } else {
            snapToTarget(target, lt.gain, trim)
        }
        // Incoming track always starts at its own loudness & blend trim (never inherited from outgoing).
        currentLoudnessGain = lt.gain
        currentBlendTrim = trim
        appliedSnapSeq = lt.snapSeq
        publishGlideSnapshot()
    }

    private fun snapToTarget(
        tuning: Tuning = target,
        loudnessGain: Float = loudnessTarget.gain,
        blendTrim: Float = targetBlendTrim,
    ) {
        tuning.curve.gainsDb.copyInto(currentGainDb)
        tuning.curve.qs.copyInto(currentQ)
        currentPreampDb = tuning.curve.preampDb
        currentBalance = tuning.balance
        currentLoudnessGain = loudnessGain
        currentBlendTrim = blendTrim
    }

    private fun glideTowards(tuning: Tuning, loudnessTargetGain: Float, trimTarget: Float) {
        for (slot in 0 until EqLayout.SLOTS) {
            currentGainDb[slot] = linearGlide(currentGainDb[slot], tuning.curve.gainsDb[slot])
            currentQ[slot] = geometricGlide(currentQ[slot], tuning.curve.qs[slot])
        }
        currentPreampDb = linearGlide(currentPreampDb, tuning.curve.preampDb)
        currentBalance = linearGlide(currentBalance, tuning.balance)
        currentLoudnessGain = linearGlide(currentLoudnessGain, loudnessTargetGain)
        currentBlendTrim = linearGlide(currentBlendTrim, trimTarget)
    }

    private fun linearGlide(current: Float, target: Float): Float =
        current + (target - current) * GLIDE_RATE

    private fun geometricGlide(current: Float, target: Float): Float {
        val from = ln(current.coerceAtLeast(MIN_Q))
        val to = ln(target.coerceAtLeast(MIN_Q))
        return exp(from + (to - from) * GLIDE_RATE)
    }

    private fun isFlat(tuning: Tuning, loudnessTarget: Float, trimTarget: Float): Boolean =
        abs(tuning.balance) < SETTLED_BALANCE &&
            abs(tuning.curve.preampDb) < SETTLED_DB &&
            abs(loudnessTarget - 1f) < SETTLED_GAIN &&
            abs(trimTarget - 1f) < SETTLED_GAIN &&
            tuning.curve.gainsDb.all { abs(it) < SETTLED_DB }

    private fun isSettled(tuning: Tuning, loudnessTarget: Float, trimTarget: Float): Boolean {
        if (!limiter.isSettled) return false
        if (abs(currentBalance - tuning.balance) >= SETTLED_BALANCE) return false
        if (abs(currentPreampDb - tuning.curve.preampDb) >= SETTLED_DB) return false
        if (abs(currentLoudnessGain - loudnessTarget) >= SETTLED_GAIN) return false
        if (abs(currentBlendTrim - trimTarget) >= SETTLED_GAIN) return false
        for (slot in 0 until EqLayout.SLOTS) {
            if (abs(currentGainDb[slot] - tuning.curve.gainsDb[slot]) >= SETTLED_DB) return false
        }
        return true
    }

    private fun prepareSections(): Int {
        var active = 0
        for (slot in 0 until EqLayout.SLOTS) {
            if (abs(currentGainDb[slot]) >= SETTLED_DB) {
                updateCoefficients(slot)
                activeSlots[active++] = slot
                running[slot] = true
            } else if (running[slot]) {
                clearState(slot)
                running[slot] = false
            }
        }
        return active
    }

    private fun updateCoefficients(slot: Int) {
        if (sampleRate <= 0) return
        val spec = EqLayout.slots[slot]
        val a = 10f.pow(currentGainDb[slot] / 40f)
        val q = currentQ[slot].coerceAtLeast(MIN_Q)
        val hz = spec.frequencyHz.coerceIn(MIN_HZ, sampleRate * MAX_FREQUENCY_FRACTION)
        val base = tan(Math.PI * hz / sampleRate).toFloat()
        val g: Float
        val k: Float
        when (spec.kind) {
            FilterKind.BELL -> {
                g = base
                k = 1f / (q * a)
                mixInput[slot] = 1f
                mixBand[slot] = k * (a * a - 1f)
                mixLow[slot] = 0f
            }
            FilterKind.LOW_SHELF -> {
                g = base / sqrt(a)
                k = 1f / q
                mixInput[slot] = 1f
                mixBand[slot] = k * (a - 1f)
                mixLow[slot] = a * a - 1f
            }
            FilterKind.HIGH_SHELF -> {
                g = base * sqrt(a)
                k = 1f / q
                mixInput[slot] = a * a
                mixBand[slot] = k * (1f - a) * a
                mixLow[slot] = 1f - a * a
            }
        }
        val d = 1f / (1f + g * (g + k))
        coeffA1[slot] = d
        coeffA2[slot] = g * d
        coeffA3[slot] = g * (g * d)
    }

    private fun prepareChannelGains() {
        val masterGain = 10f.pow(currentPreampDb / 20f) * currentLoudnessGain * currentBlendTrim
        currentMasterGain = masterGain
        if (channelCount == 2) {
            channelGain[0] = masterGain * min(1f, 1f - currentBalance)
            channelGain[1] = masterGain * min(1f, 1f + currentBalance)
        } else {
            channelGain.fill(masterGain)
        }
    }

    private fun section(slot: Int, channel: Int, input: Float): Float {
        val i = (channel * EqLayout.SLOTS + slot) * 2
        val ic1 = state[i]
        val ic2 = state[i + 1]
        val v3 = input - ic2
        val v1 = coeffA1[slot] * ic1 + coeffA2[slot] * v3
        val v2 = ic2 + coeffA2[slot] * ic1 + coeffA3[slot] * v3
        state[i] = 2f * v1 - ic1
        state[i + 1] = 2f * v2 - ic2
        return mixInput[slot] * input + mixBand[slot] * v1 + mixLow[slot] * v2
    }

    private fun clearState(slot: Int) {
        for (channel in 0 until channelCount) {
            val i = (channel * EqLayout.SLOTS + slot) * 2
            state[i] = 0f
            state[i + 1] = 0f
        }
    }

    private fun flushDenormals(active: Int) {
        for (index in 0 until active) {
            val slot = activeSlots[index]
            for (channel in 0 until channelCount) {
                val i = (channel * EqLayout.SLOTS + slot) * 2
                if (abs(state[i]) < DENORMAL_FLOOR) state[i] = 0f
                if (abs(state[i + 1]) < DENORMAL_FLOOR) state[i + 1] = 0f
            }
        }
    }

    private fun clampPcm16(sample: Float): Short {
        if (!sample.isFinite()) return 0
        val scaled = (sample * 32768f).roundToInt()
        return scaled.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }

    companion object {
        private const val GLIDE_FRAMES = 64
        private const val GLIDE_RATE = 0.08f
        private const val SETTLED_DB = 0.01f
        private const val SETTLED_BALANCE = 0.0005f
        private const val SETTLED_GAIN = 0.0005f
        private const val MIN_LOUDNESS_LINEAR = 0.15f
        private const val MAX_LOUDNESS_LINEAR = 2.0f
        private const val MIN_Q = 0.05f
        private const val MIN_HZ = 10f
        private const val MAX_FREQUENCY_FRACTION = 0.45f
        private const val DENORMAL_FLOOR = 1e-12f
    }
}
