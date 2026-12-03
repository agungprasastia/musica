package com.music.musica.playback

import androidx.annotation.OptIn
import androidx.media3.common.AdPlaybackState
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.lang.reflect.Proxy

@OptIn(UnstableApi::class)
class StableSessionPlayerTest {

    private class FakeTimeline(private val count: Int) : Timeline() {
        override fun getWindowCount(): Int = count
        override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window {
            return window.set(
                /* uid = */ "w_$windowIndex",
                /* mediaItem = */ MediaItem.Builder().setMediaId("vid_$windowIndex").build(),
                /* manifest = */ null,
                /* presentationStartTimeMs = */ C.TIME_UNSET,
                /* windowStartTimeMs = */ C.TIME_UNSET,
                /* elapsedRealtimeEpochOffsetMs = */ C.TIME_UNSET,
                /* isSeekable = */ true,
                /* isDynamic = */ false,
                /* liveConfiguration = */ null,
                /* defaultPositionUs = */ 0L,
                /* durationUs = */ 180_000_000L,
                /* firstPeriodIndex = */ windowIndex,
                /* lastPeriodIndex = */ windowIndex,
                /* positionInFirstPeriodUs = */ 0L,
            )
        }

        override fun getPeriodCount(): Int = count
        override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period {
            return period.set(
                /* id = */ if (setIds) "p_$periodIndex" else null,
                /* uid = */ if (setIds) "p_$periodIndex" else null,
                /* windowIndex = */ periodIndex,
                /* durationUs = */ 180_000_000L,
                /* positionInWindowUs = */ 0L,
                /* adPlaybackState = */ AdPlaybackState.NONE,
                /* isPlaceholder = */ false,
            )
        }

        override fun getIndexOfPeriod(uid: Any): Int =
            (uid as? String)?.removePrefix("p_")?.toIntOrNull() ?: C.INDEX_UNSET

        override fun getUidOfPeriod(periodIndex: Int): Any = "p_$periodIndex"

        override fun getNextWindowIndex(windowIndex: Int, repeatMode: Int, shuffleModeEnabled: Boolean): Int {
            // Simulate ExoPlayer returning a different order if shuffleModeEnabled were true
            if (shuffleModeEnabled) return (windowIndex + 2) % count
            return super.getNextWindowIndex(windowIndex, repeatMode, false)
        }
    }

    private fun fakePlayer(
        timeline: Timeline = Timeline.EMPTY,
        playbackState: Int = Player.STATE_IDLE,
        isLoading: Boolean = false,
        playerError: PlaybackException? = null,
        currentMediaItemIndex: Int = 0,
        playWhenReady: Boolean = false,
    ): Player = Proxy.newProxyInstance(
        Player::class.java.classLoader,
        arrayOf(Player::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "getCurrentTimeline" -> timeline
            "getPlaybackState" -> playbackState
            "isLoading" -> isLoading
            "getPlayerError" -> playerError
            "getCurrentMediaItemIndex" -> currentMediaItemIndex
            "getPlayWhenReady" -> playWhenReady
            "getPlaybackSuppressionReason" -> Player.PLAYBACK_SUPPRESSION_REASON_NONE
            "getAvailableCommands" -> Player.Commands.EMPTY
            "getRepeatMode" -> Player.REPEAT_MODE_OFF
            "getShuffleModeEnabled" -> false
            "getSeekBackIncrement" -> 5_000L
            "getSeekForwardIncrement" -> 15_000L
            "getMaxSeekToPreviousPosition" -> 3_000L
            "getPlaybackParameters" -> PlaybackParameters.DEFAULT
            "getTrackSelectionParameters" -> TrackSelectionParameters.DEFAULT
            "getAudioAttributes" -> AudioAttributes.DEFAULT
            "getAudioSessionId" -> C.AUDIO_SESSION_ID_UNSET
            "getVolume" -> 1f
            "getDeviceInfo" -> DeviceInfo.UNKNOWN
            "getDeviceVolume" -> 0
            "isDeviceMuted" -> false
            "getCurrentTracks" -> Tracks.EMPTY
            "getMediaMetadata" -> MediaMetadata.EMPTY
            "getPlaylistMetadata" -> MediaMetadata.EMPTY
            "getCurrentPosition", "getBufferedPosition", "getTotalBufferedDuration" -> 0L
            else -> null
        }
    } as Player

    @Test
    fun buildStateFromDelegate_emptyTimelineBufferingWithIsLoadingDoesNotThrowIllegalArgumentException() {
        val delegate = fakePlayer(
            timeline = Timeline.EMPTY,
            playbackState = Player.STATE_BUFFERING,
            isLoading = true,
            playWhenReady = true,
        )

        val state = StableSessionPlayer.buildStateFromDelegate(delegate)
        assertEquals(Player.STATE_IDLE, state.playbackState)
        assertFalse("isLoading must be coerced to false when state is coerced to STATE_IDLE", state.isLoading)
        assertEquals(C.INDEX_UNSET, state.currentMediaItemIndex)
    }

    @Test
    fun buildStateFromDelegate_nonIdleErrorIsStrippedToRespectSimpleBasePlayerInvariant() {
        val error = PlaybackException("stale error", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        val delegate = fakePlayer(
            timeline = FakeTimeline(2),
            playbackState = Player.STATE_READY,
            isLoading = true,
            playerError = error,
            currentMediaItemIndex = 0,
        )

        val state = StableSessionPlayer.buildStateFromDelegate(delegate)
        assertEquals(Player.STATE_READY, state.playbackState)
        assertNull("playerError must be cleared outside STATE_IDLE", state.playerError)
        assertEquals(true, state.isLoading)
    }

    @Test
    fun queueOrderTimeline_forcesSequentialQueueOrderEvenWhenShuffleFlagIsTrue() {
        val wrapped = QueueOrderTimeline(FakeTimeline(4))
        assertEquals(1, wrapped.getNextWindowIndex(0, Player.REPEAT_MODE_OFF, shuffleModeEnabled = true))
        assertEquals(2, wrapped.getNextWindowIndex(1, Player.REPEAT_MODE_OFF, shuffleModeEnabled = true))
        assertEquals(0, wrapped.getPreviousWindowIndex(1, Player.REPEAT_MODE_OFF, shuffleModeEnabled = true))
        assertEquals(0, wrapped.getFirstWindowIndex(shuffleModeEnabled = true))
        assertEquals(3, wrapped.getLastWindowIndex(shuffleModeEnabled = true))
    }
}
