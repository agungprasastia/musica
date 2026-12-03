package com.music.musica.playback

import java.util.concurrent.atomic.AtomicBoolean

enum class CrossfadePhase {
    IDLE,
    ARMING,
    FADING,
    SWAPPING,
    SWAPPED,
}

data class CrossfadeStatus(
    val phase: CrossfadePhase = CrossfadePhase.IDLE,
    val targetIndex: Int? = null,
    val targetEntryId: String? = null,
    val progress: Float = 0f,
    val outgoingGain: Float = 1f,
    val incomingGain: Float = 0f,
    val headroomTrim: Float = 1f,
) {
    val effectiveOutgoingGain: Float get() = outgoingGain * headroomTrim
    val effectiveIncomingGain: Float get() = incomingGain * headroomTrim
}

/**
 * Deterministic state machine governing dual-ExoPlayer crossfade transitions:
 * - [CrossfadePhase.ARMING] reserves the transition while the standby player resolves and buffers;
 *   swapping is strictly forbidden during [CrossfadePhase.ARMING] so a track ending early falls
 *   back cleanly to normal playback rather than swapping into a silent empty player.
 * - [CrossfadePhase.FADING] runs equal-power gains plus smooth blend headroom trim once standby
 *   reaches `STATE_READY`.
 * - [tryClaimSwap] enforces a single-owner gate across all swap entry paths.
 */
class CrossfadeStateMachine {
    private val swapClaimed = AtomicBoolean(false)

    @Volatile
    var status: CrossfadeStatus = CrossfadeStatus()
        private set

    val isActive: Boolean
        get() = status.phase == CrossfadePhase.ARMING || status.phase == CrossfadePhase.FADING

    fun canStart(
        crossfadeSeconds: Int,
        isPlaying: Boolean,
        repeatOne: Boolean,
        sleepAfterTrack: Boolean,
        durationMs: Long,
        positionMs: Long,
        nextIndex: Int?,
        playbackSpeed: Float = 1f,
        currentIndex: Int = -1,
        leadTimeMs: Long = 0L,
    ): Boolean {
        if (status.phase != CrossfadePhase.IDLE) return false
        if (crossfadeSeconds <= 0 || !isPlaying || repeatOne || sleepAfterTrack || nextIndex == null) {
            return false
        }
        if (currentIndex >= 0 && nextIndex == currentIndex) return false
        val speed = playbackSpeed.coerceIn(0.25f, 4f)
        val fadeWallMs = crossfadeSeconds * 1000L
        val safeLeadMs = leadTimeMs.coerceIn(0L, 3_000L)
        val fadeMediaMs = (fadeWallMs * speed).toLong().coerceAtLeast(500L)
        if (durationMs <= fadeMediaMs + 3_000L) return false
        val remainingMediaMs = durationMs - positionMs
        val remainingWallMs = (remainingMediaMs / speed).toLong()
        return remainingWallMs in 500L..(fadeWallMs + safeLeadMs)
    }

    @Synchronized
    fun beginArming(targetIndex: Int, targetEntryId: String? = null) {
        swapClaimed.set(false)
        status = CrossfadeStatus(
            phase = CrossfadePhase.ARMING,
            targetIndex = targetIndex,
            targetEntryId = targetEntryId,
            progress = 0f,
            outgoingGain = 1f,
            incomingGain = 0f,
            headroomTrim = 1f,
        )
    }

    @Synchronized
    fun markReadyAndBeginFade(
        expectedTargetIndex: Int,
        expectedEntryId: String? = null,
    ): Boolean {
        val current = status
        val entryMatches = expectedEntryId == null || current.targetEntryId == expectedEntryId
        if (current.phase != CrossfadePhase.ARMING || current.targetIndex != expectedTargetIndex || !entryMatches) {
            return false
        }
        status = current.copy(
            phase = CrossfadePhase.FADING,
            progress = 0f,
            outgoingGain = 1f,
            incomingGain = 0f,
            headroomTrim = 1f,
        )
        return true
    }

    @Synchronized
    fun advance(progress: Float): Boolean {
        if (status.phase != CrossfadePhase.FADING) return false
        val clamped = progress.coerceIn(0f, 1f)
        val gains = CrossfadeCurve.equalPowerGains(clamped)
        if (clamped >= 1f) {
            status = status.copy(
                phase = CrossfadePhase.SWAPPED,
                progress = 1f,
                outgoingGain = 0f,
                incomingGain = 1f,
                headroomTrim = 1f,
            )
            return true
        }
        status = status.copy(
            progress = clamped,
            outgoingGain = gains.outgoingGain,
            incomingGain = gains.incomingGain,
            headroomTrim = gains.headroomTrim,
        )
        return false
    }

    /**
     * Single-owner gate for [MusicaPlaybackService.completeCrossfadeSwap].
     * Reachable from fade completion, auto media-item transition, or STATE_ENDED;
     * strictly one caller can acquire ownership for a given fade cycle.
     */
    @Synchronized
    fun tryClaimSwap(
        expectedTargetIndex: Int,
        expectedEntryId: String? = null,
    ): Boolean {
        val current = status
        val eligiblePhase = current.phase == CrossfadePhase.FADING || current.phase == CrossfadePhase.SWAPPED
        val targetMatches = if (expectedEntryId != null && current.targetEntryId != null) {
            current.targetEntryId == expectedEntryId
        } else {
            current.targetIndex == expectedTargetIndex
        }
        if (!eligiblePhase || !targetMatches) return false
        if (!swapClaimed.compareAndSet(false, true)) return false
        status = current.copy(phase = CrossfadePhase.SWAPPING)
        return true
    }

    @Synchronized
    fun resetAfterSwap() {
        swapClaimed.set(false)
        status = CrossfadeStatus()
    }

    @Synchronized
    fun cancel() {
        swapClaimed.set(false)
        status = CrossfadeStatus()
    }
}
