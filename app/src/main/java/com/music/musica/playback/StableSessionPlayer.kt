package com.music.musica.playback

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.ForwardingTimeline
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Stable [Player] wrapper exposed to [androidx.media3.session.MediaSession] for the lifetime of
 * [MusicaPlaybackService].
 *
 * Dual-player crossfade swaps replace [delegate] in-place via [switchTo] instead of reassigning
 * `mediaSession.player`, preventing OEM panels, Android Auto, smartwatches, and Bluetooth
 * controllers from losing bindings or holding a demoted ExoPlayer across transitions.
 */
@OptIn(UnstableApi::class)
internal class StableSessionPlayer(
    initial: Player,
    looper: Looper = Looper.getMainLooper(),
) : SimpleBasePlayer(looper) {

    @Volatile
    private var delegate: Player = initial

    @Volatile
    private var detached = false

    private var playWhenReadyReason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST

    private val relay = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            playWhenReadyReason = reason
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (!detached) {
                invalidateState()
            }
        }
    }

    init {
        delegate.addListener(relay)
    }

    fun switchTo(next: Player) {
        if (detached || next === delegate) return
        delegate.removeListener(relay)
        delegate = next
        next.addListener(relay)
        invalidateState()
    }

    fun notifyStateChanged() {
        if (!detached) {
            invalidateState()
        }
    }

    /** Detaches listener relay during service teardown without double-releasing ExoPlayers. */
    fun detach() {
        if (!detached) {
            detached = true
            delegate.removeListener(relay)
        }
    }

    override fun getState(): State {
        if (detached) return State.Builder().build()
        return buildStateFromDelegate(delegate, playWhenReadyReason) { delegate }
    }

    internal companion object {
        internal fun buildStateFromDelegate(
            p: Player,
            playWhenReadyReason: Int = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
            delegateProvider: () -> Player = { p },
        ): State {
            val timeline = p.currentTimeline
            val playbackState = p.playbackState.let { state ->
                if (timeline.isEmpty && state != Player.STATE_IDLE && state != Player.STATE_ENDED) {
                    Player.STATE_IDLE
                } else {
                    state
                }
            }
            val currentIndex = if (timeline.isEmpty) {
                C.INDEX_UNSET
            } else {
                p.currentMediaItemIndex.coerceIn(0, timeline.windowCount - 1)
            }
            val safeIsLoading = p.isLoading &&
                playbackState != Player.STATE_IDLE &&
                playbackState != Player.STATE_ENDED
            val safeError = if (playbackState == Player.STATE_IDLE) p.playerError else null
            return State.Builder()
                .setAvailableCommands(p.availableCommands)
                .setPlayWhenReady(p.playWhenReady, playWhenReadyReason)
                .setPlaybackState(playbackState)
                .setPlaybackSuppressionReason(p.playbackSuppressionReason)
                .setPlayerError(safeError)
                .setRepeatMode(p.repeatMode)
                .setShuffleModeEnabled(p.shuffleModeEnabled)
                .setIsLoading(safeIsLoading)
                .setSeekBackIncrementMs(p.seekBackIncrement)
                .setSeekForwardIncrementMs(p.seekForwardIncrement)
                .setMaxSeekToPreviousPositionMs(p.maxSeekToPreviousPosition)
                .setPlaybackParameters(p.playbackParameters)
                .setTrackSelectionParameters(p.trackSelectionParameters)
                .setAudioAttributes(p.audioAttributes)
                .setAudioSessionId(p.audioSessionId)
                .setVolume(p.volume)
                .setDeviceInfo(p.deviceInfo)
                .setDeviceVolume(p.deviceVolume)
                .setIsDeviceMuted(p.isDeviceMuted)
                .setPlaylist(
                    if (timeline.isEmpty) timeline else QueueOrderTimeline(timeline),
                    p.currentTracks,
                    p.mediaMetadata,
                )
                .setPlaylistMetadata(p.playlistMetadata)
                .setCurrentMediaItemIndex(currentIndex)
                .setContentPositionMs { delegateProvider().currentPosition }
                .setContentBufferedPositionMs { delegateProvider().bufferedPosition }
                .setTotalBufferedDurationMs { delegateProvider().totalBufferedDuration }
                .build()
        }
    }

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) delegate.play() else delegate.pause()
        return done()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        delegate.prepare()
        return done()
    }

    override fun handleStop(): ListenableFuture<*> {
        delegate.stop()
        return done()
    }

    override fun handleRelease(): ListenableFuture<*> {
        detach()
        return done()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        delegate.repeatMode = repeatMode
        return done()
    }

    override fun handleSetShuffleModeEnabled(enabled: Boolean): ListenableFuture<*> {
        delegate.shuffleModeEnabled = enabled
        return done()
    }

    override fun handleSetPlaybackParameters(parameters: PlaybackParameters): ListenableFuture<*> {
        delegate.playbackParameters = parameters
        return done()
    }

    override fun handleSetTrackSelectionParameters(parameters: TrackSelectionParameters): ListenableFuture<*> {
        delegate.trackSelectionParameters = parameters
        return done()
    }

    override fun handleSetPlaylistMetadata(metadata: MediaMetadata): ListenableFuture<*> {
        delegate.playlistMetadata = metadata
        return done()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun handleSetVolume(volume: Float): ListenableFuture<*> {
        delegate.volume = volume
        return done()
    }

    override fun handleSetVolume(volume: Float, flags: Int): ListenableFuture<*> {
        delegate.volume = volume
        return done()
    }

    override fun handleSetDeviceVolume(volume: Int, flags: Int): ListenableFuture<*> {
        delegate.setDeviceVolume(volume, flags)
        return done()
    }

    override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        delegate.increaseDeviceVolume(flags)
        return done()
    }

    override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        delegate.decreaseDeviceVolume(flags)
        return done()
    }

    override fun handleSetDeviceMuted(muted: Boolean, flags: Int): ListenableFuture<*> {
        delegate.setDeviceMuted(muted, flags)
        return done()
    }

    override fun handleSetAudioAttributes(
        audioAttributes: AudioAttributes,
        handleAudioFocus: Boolean,
    ): ListenableFuture<*> {
        delegate.setAudioAttributes(audioAttributes, handleAudioFocus)
        return done()
    }

    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> {
        if (startIndex == C.INDEX_UNSET) {
            delegate.setMediaItems(mediaItems, /* resetPosition = */ true)
        } else {
            delegate.setMediaItems(mediaItems, startIndex, startPositionMs)
        }
        return done()
    }

    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
        delegate.addMediaItems(index, mediaItems)
        return done()
    }

    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        delegate.moveMediaItems(fromIndex, toIndex, newIndex)
        return done()
    }

    override fun handleReplaceMediaItems(
        fromIndex: Int,
        toIndex: Int,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<*> {
        delegate.replaceMediaItems(fromIndex, toIndex, mediaItems)
        return done()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        delegate.removeMediaItems(fromIndex, toIndex)
        return done()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
    ): ListenableFuture<*> {
        val d = delegate
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT -> d.seekToNext()
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> d.seekToNextMediaItem()
            Player.COMMAND_SEEK_TO_PREVIOUS -> d.seekToPrevious()
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> d.seekToPreviousMediaItem()
            Player.COMMAND_SEEK_BACK -> d.seekBack()
            Player.COMMAND_SEEK_FORWARD -> d.seekForward()
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM -> d.seekTo(positionMs)
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION ->
                if (mediaItemIndex == C.INDEX_UNSET || mediaItemIndex == d.currentMediaItemIndex) {
                    d.seekToDefaultPosition()
                } else {
                    d.seekToDefaultPosition(mediaItemIndex)
                }
            else ->
                if (mediaItemIndex == C.INDEX_UNSET) d.seekTo(positionMs)
                else d.seekTo(mediaItemIndex, positionMs)
        }
        return done()
    }
}

/**
 * Exposes the delegate's timeline strictly in queue order regardless of [shuffleModeEnabled].
 *
 * Musica's [QueueManager] reorders the queue itself when shuffle is ON while ExoPlayer's own
 * shuffle stays OFF. Without this wrapper, [SimpleBasePlayer] would route next/previous window
 * calculations through ExoPlayer's unconfigured random shuffle order.
 */
@OptIn(UnstableApi::class)
internal class QueueOrderTimeline(timeline: Timeline) : ForwardingTimeline(timeline) {
    override fun getNextWindowIndex(windowIndex: Int, repeatMode: Int, shuffleModeEnabled: Boolean): Int =
        timeline.getNextWindowIndex(windowIndex, repeatMode, false)

    override fun getPreviousWindowIndex(windowIndex: Int, repeatMode: Int, shuffleModeEnabled: Boolean): Int =
        timeline.getPreviousWindowIndex(windowIndex, repeatMode, false)

    override fun getFirstWindowIndex(shuffleModeEnabled: Boolean): Int = timeline.getFirstWindowIndex(false)

    override fun getLastWindowIndex(shuffleModeEnabled: Boolean): Int = timeline.getLastWindowIndex(false)
}
