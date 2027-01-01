package com.music.musica.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.music.musica.core.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch

/**
 * Bridges UI composables and ViewModels with [MusicaPlaybackService] using Media3's official
 * [MediaController] and [SessionCommand] IPC transport.
 *
 * Avoids raw `startForegroundService()` calls and busy-wait polling loops so Android 8–15
 * handles background/foreground lifecycle cleanly and never throws
 * `ForegroundServiceDidNotStartInTimeException`.
 */
class PlayerController(
    private val appContext: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var controllerFuture: ListenableFuture<MediaController>? = null

    val state: StateFlow<PlayerUiState> = MusicaPlaybackService.stateFlow
    val progress: StateFlow<PlaybackProgress> = MusicaPlaybackService.progressFlow

    fun connect() {
        scope.launch {
            ensureControllerFuture()
        }
    }

    /**
     * Releases the active [MediaController] binding so [MusicaPlaybackService] can cleanly
     * enter [MusicaPlaybackService.onDestroy] when idle/removed from Recents. Future commands
     * reconnect lazily via [ensureControllerFuture].
     */
    fun disconnect() {
        val toRelease = synchronized(this) {
            val existing = controllerFuture
            controllerFuture = null
            existing
        }
        if (toRelease != null) {
            try {
                MediaController.releaseFuture(toRelease)
            } catch (_: Throwable) {
                // Ignore if already released/disconnected.
            }
        }
    }

    @Synchronized
    private fun ensureControllerFuture(): ListenableFuture<MediaController> {
        val existing = controllerFuture
        if (existing != null && !existing.isCancelled) {
            if (!existing.isDone) return existing
            val healthy = runCatching { existing.get() }.getOrNull()?.isConnected == true
            if (healthy) return existing
            controllerFuture = null
            runCatching { MediaController.releaseFuture(existing) }
        }
        val token = SessionToken(appContext, ComponentName(appContext, MusicaPlaybackService::class.java))
        val future = MediaController.Builder(appContext, token).buildAsync()
        controllerFuture = future
        return future
    }

    private fun evictControllerFutureIfSame(future: ListenableFuture<MediaController>) {
        val removed = synchronized(this) {
            if (controllerFuture === future) {
                controllerFuture = null
                true
            } else {
                false
            }
        }
        if (removed) {
            runCatching { MediaController.releaseFuture(future) }
        }
    }

    private fun dispatchCommand(
        action: String,
        args: Bundle = Bundle.EMPTY,
        connectIfNeeded: Boolean = false,
        onAbandoned: (() -> Unit)? = null,
    ) {
        scope.launch {
            val future = if (connectIfNeeded) ensureControllerFuture() else synchronized(this@PlayerController) { controllerFuture }
            if (future == null) {
                onAbandoned?.invoke()
                return@launch
            }

            val command = SessionCommand(action, Bundle.EMPTY)

            suspend fun sendAndVerify(controller: MediaController): Boolean {
                val result = runCatching { controller.sendCustomCommand(command, args).await() }.getOrNull()
                return result?.resultCode == SessionResult.RESULT_SUCCESS
            }

            val controller = runCatching { future.await() }.getOrNull()
            if (controller != null && controller.isConnected && sendAndVerify(controller)) {
                return@launch
            }
            evictControllerFutureIfSame(future)
            if (connectIfNeeded) {
                val retryFuture = ensureControllerFuture()
                val retry = runCatching { retryFuture.await() }.getOrNull()
                if (retry != null && retry.isConnected && sendAndVerify(retry)) {
                    return@launch
                }
                evictControllerFutureIfSame(retryFuture)
            }
            onAbandoned?.invoke()
        }
    }

    private fun hasLoadedQueue(): Boolean = state.value.currentSong != null

    fun playQueue(
        songs: List<Song>,
        startIndex: Int = 0,
        shuffled: Boolean? = null,
        sourceLabel: String? = null,
        sourceBrowseId: String? = null,
    ) {
        if (songs.isEmpty()) return
        val handoffId = MusicaSessionCommands.putQueuePayload(
            songs = songs,
            startIndex = startIndex,
            shuffled = shuffled,
            sourceLabel = sourceLabel,
            sourceBrowseId = sourceBrowseId,
        )
        dispatchCommand(
            action = MusicaSessionCommands.CMD_PLAY_QUEUE,
            args = Bundle().apply { putString(MusicaSessionCommands.ARG_HANDOFF_ID, handoffId) },
            connectIfNeeded = true,
            onAbandoned = { MusicaSessionCommands.discardQueuePayload(handoffId) },
        )
    }

    fun playSong(
        song: Song,
        sourceLabel: String? = null,
        sourceBrowseId: String? = null,
    ) = playQueue(
        songs = listOf(song),
        startIndex = 0,
        shuffled = null,
        sourceLabel = sourceLabel,
        sourceBrowseId = sourceBrowseId,
    )

    fun setPreferredAudioDevice(deviceId: Int?) = dispatchCommand(
        action = MusicaSessionCommands.CMD_SET_PREFERRED_AUDIO_DEVICE,
        args = Bundle().apply { putInt(MusicaSessionCommands.ARG_DEVICE_ID, deviceId ?: -1) },
        connectIfNeeded = hasLoadedQueue(),
    )

    fun selectQueueIndex(index: Int) = dispatchCommand(
        action = MusicaSessionCommands.CMD_SELECT_INDEX,
        args = Bundle().apply { putInt(MusicaSessionCommands.ARG_INDEX, index) },
        connectIfNeeded = true,
    )

    fun playNext(song: Song) {
        val handoffId = MusicaSessionCommands.putSongPayload(song)
        dispatchCommand(
            action = MusicaSessionCommands.CMD_PLAY_NEXT,
            args = Bundle().apply { putString(MusicaSessionCommands.ARG_HANDOFF_ID, handoffId) },
            connectIfNeeded = true,
            onAbandoned = { MusicaSessionCommands.discardSongPayload(handoffId) },
        )
    }

    fun playNextAll(songs: List<Song>) {
        if (songs.isEmpty()) return
        val handoffId = MusicaSessionCommands.putQueuePayload(songs, 0, null)
        dispatchCommand(
            action = MusicaSessionCommands.CMD_PLAY_NEXT_LIST,
            args = Bundle().apply { putString(MusicaSessionCommands.ARG_HANDOFF_ID, handoffId) },
            connectIfNeeded = true,
            onAbandoned = { MusicaSessionCommands.discardQueuePayload(handoffId) },
        )
    }

    fun addToQueue(song: Song) {
        val handoffId = MusicaSessionCommands.putSongPayload(song)
        dispatchCommand(
            action = MusicaSessionCommands.CMD_ADD_TO_QUEUE,
            args = Bundle().apply { putString(MusicaSessionCommands.ARG_HANDOFF_ID, handoffId) },
            connectIfNeeded = true,
            onAbandoned = { MusicaSessionCommands.discardSongPayload(handoffId) },
        )
    }

    fun addAllToQueue(songs: List<Song>) {
        if (songs.isEmpty()) return
        val handoffId = MusicaSessionCommands.putQueuePayload(songs, 0, null)
        dispatchCommand(
            action = MusicaSessionCommands.CMD_ADD_TO_QUEUE_LIST,
            args = Bundle().apply { putString(MusicaSessionCommands.ARG_HANDOFF_ID, handoffId) },
            connectIfNeeded = true,
            onAbandoned = { MusicaSessionCommands.discardQueuePayload(handoffId) },
        )
    }

    fun moveQueueItem(from: Int, to: Int) = dispatchCommand(
        action = MusicaSessionCommands.CMD_MOVE_ITEM,
        args = Bundle().apply {
            putInt(MusicaSessionCommands.ARG_FROM_INDEX, from)
            putInt(MusicaSessionCommands.ARG_TO_INDEX, to)
        },
        connectIfNeeded = hasLoadedQueue(),
    )

    fun removeQueueItem(index: Int) = dispatchCommand(
        action = MusicaSessionCommands.CMD_REMOVE_ITEM,
        args = Bundle().apply { putInt(MusicaSessionCommands.ARG_INDEX, index) },
        connectIfNeeded = hasLoadedQueue(),
    )

    fun clearUpcomingQueue() = dispatchCommand(
        action = MusicaSessionCommands.CMD_CLEAR_UPCOMING,
        connectIfNeeded = hasLoadedQueue(),
    )

    fun clearUserQueue() = dispatchCommand(
        action = MusicaSessionCommands.CMD_CLEAR_USER_QUEUE,
        connectIfNeeded = hasLoadedQueue(),
    )

    fun clearPlaybackQueue() {
        MusicaPlaybackService.clearStaticQueueState()
        if (MusicaPlaybackService.instance == null) return
        dispatchCommand(
            action = MusicaSessionCommands.CMD_CLEAR_PLAYBACK_QUEUE,
            connectIfNeeded = true,
        )
    }

    fun togglePlayPause() = dispatchCommand(
        action = MusicaSessionCommands.CMD_TOGGLE_PLAY_PAUSE,
        connectIfNeeded = true,
    )

    fun skipNext() = dispatchCommand(
        action = MusicaSessionCommands.CMD_SKIP_NEXT,
        connectIfNeeded = true,
    )

    fun skipPrevious() = dispatchCommand(
        action = MusicaSessionCommands.CMD_SKIP_PREVIOUS,
        connectIfNeeded = true,
    )

    fun seekTo(positionMs: Long) = dispatchCommand(
        action = MusicaSessionCommands.CMD_SEEK_TO,
        args = Bundle().apply { putLong(MusicaSessionCommands.ARG_POSITION_MS, positionMs) },
        connectIfNeeded = true,
    )

    fun toggleShuffle() = dispatchCommand(
        action = MusicaSessionCommands.CMD_TOGGLE_SHUFFLE,
        connectIfNeeded = true,
    )

    fun toggleAutoplay() = dispatchCommand(
        action = MusicaSessionCommands.CMD_TOGGLE_AUTOPLAY,
        connectIfNeeded = true,
    )

    fun cycleRepeatMode() = dispatchCommand(
        action = MusicaSessionCommands.CMD_CYCLE_REPEAT,
        connectIfNeeded = true,
    )

    fun setPlaybackSpeed(speed: Float) = dispatchCommand(
        action = MusicaSessionCommands.CMD_SET_SPEED,
        args = Bundle().apply { putFloat(MusicaSessionCommands.ARG_SPEED, speed) },
        connectIfNeeded = hasLoadedQueue(),
    )

    fun setSkipSilence(enabled: Boolean) = dispatchCommand(
        action = MusicaSessionCommands.CMD_SET_SKIP_SILENCE,
        args = Bundle().apply { putBoolean(MusicaSessionCommands.ARG_ENABLED, enabled) },
        connectIfNeeded = hasLoadedQueue(),
    )

    fun clearError() {
        MusicaPlaybackService.clearErrorState()
        dispatchCommand(
            action = MusicaSessionCommands.CMD_CLEAR_ERROR,
            connectIfNeeded = false,
        )
    }
}
