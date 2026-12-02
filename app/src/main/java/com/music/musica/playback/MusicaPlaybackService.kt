package com.music.musica.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.Immutable
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.music.musica.MainActivity
import com.music.musica.MusicaApplication
import com.music.musica.R
import com.music.musica.core.model.NerdStats
import com.music.musica.core.model.PlaybackSourceMode
import com.music.musica.core.model.RepeatMode
import com.music.musica.core.model.Song
import com.music.musica.core.network.toFriendlyMessage
import com.music.musica.data.stream.ResolvedStream
import com.music.musica.data.stream.StreamError
import com.music.musica.data.stream.StreamException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Foreground Media3 MediaSessionService featuring:
 * - Multi-item gapless ExoPlayer Timeline with proactive next-track stream pre-resolution
 * - Bounded-range ChunkedDataSource anti-throttling beneath completed-only offline/LRU caching
 * - Dual-ExoPlayer equal-power crossfade & sleep-timer cosine fade-out
 * - Bounded per-track retry + auto-skip resilience past consecutive unplayable tracks
 * - Official Media3 SessionCommand IPC and paused LastPlayed session restoration
 */
@OptIn(UnstableApi::class)
class MusicaPlaybackService : MediaSessionService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var activePlayer: ExoPlayer
    private var standbyPlayer: ExoPlayer? = null
    private lateinit var activeEqProcessor: EqualizerProcessor
    private var standbyEqProcessor: EqualizerProcessor? = null
    private var activeStandbyListener: Player.Listener? = null
    private var mediaSession: MediaSession? = null

    private val queueManager = QueueManager()
    private val crossfadeStateMachine = CrossfadeStateMachine()
    private val resolvedMetadata = ConcurrentHashMap<String, ResolvedStream>()

    private var positionJob: Job? = null
    private var crossfadeJob: Job? = null
    private var autoplayJob: Job? = null
    private var retryJob: Job? = null
    private var resolveJob: Job? = null
    private var sleepFadeJob: Job? = null
    private var prefetchJob: Job? = null
    private var saveLastPlayedJob: Job? = null
    private var isResolvingCurrent: Boolean = false

    // Accurate listening-time tracker (counts only actual playing time, not paused intervals)
    private var accumulatedPlayMs: Long = 0L
    private var playSegmentStartMs: Long = 0L
    private var nextHistorySessionToken: Long = 1L
    private var activeHistorySessionToken: Long = 0L
    private var activeHistorySong: Song? = null
    private var lastHistoryCheckpointMs: Long = 0L
    private var pendingResumeHistoryContinuation: Boolean = false

    // Bounded per-track retry & consecutive bad-track auto-skip guards
    private var lastRetriedVideoId: String? = null
    private var retryCountForCurrent: Int = 0
    private var consecutiveAutoSkips: Int = 0

    // Cold-start restored resume position (applied lazily when user first taps Play)
    private var pendingResumePositionMs: Long = 0L

    private var seekGeneration: Int = 0
    private var sharedAudioSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private val tickerWakeSignal = MutableStateFlow(0)

    // Tracks the sleepAfterTrack value already applied to ExoPlayer's timeline
    private var appliedSleepAfterTrack: Boolean = false

    // Tracks AutoPlay preference transitions and upcoming AutoPlay count for tail-shrink top-ups
    private var lastObservedAutoplayEnabled: Boolean? = null
    private var autoplayAheadSeen: Int = 0

    // Origin metadata ("Playing from ...") and preferred ExoPlayer audio output device
    private var currentSourceLabel: String? = null
    private var currentSourceBrowseId: String? = null
    private var preferredAudioDeviceId: Int? = null

    // Tracks the last videoId whose stream resolution threw so onPlayerError does not blame currentSong
    @Volatile
    private var lastResolveFailedVideoId: String? = null

    @Volatile
    private var lastResolveFailedAtMs: Long = 0L

    private var cachedLikedIds: Set<String> = emptySet()
    private var lastNotificationLayoutKey: Triple<Boolean, Boolean, Boolean>? = null

    private val container by lazy { (application as MusicaApplication).container }

    private val mediaAudioAttributes = AudioAttributes.Builder()
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .setUsage(C.USAGE_MEDIA)
        .build()

    private val sessionCallback = object : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            // Do NOT call super.onConnect() in Media3 1.11+: its deprecated sentinel returns
            // Player.Commands.EMPTY, stripping Play/Pause/Skip/Seek and preventing Media3's
            // MediaNotificationController from posting a foreground media notification.
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                .buildUpon()
                .apply { MusicaSessionCommands.ALL_COMMANDS.forEach { add(it) } }
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder()
                .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
                .setAvailableSessionCommands(sessionCommands)
                .build()
        }

        override fun onPostConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ) {
            if (session.isMediaNotificationController(controller)) {
                refreshNotificationCustomLayout(force = true)
            }
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            handleSessionCommand(customCommand.customAction, args)
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelId(PLAYBACK_NOTIFICATION_CHANNEL_ID)
                .setChannelName(R.string.playback_notification_channel)
                .build()
                .apply { setSmallIcon(R.drawable.ic_notification_musica) },
        )

        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        sharedAudioSessionId = am?.generateAudioSessionId()
            ?.takeIf { it != AudioManager.ERROR && it > 0 }
            ?: C.AUDIO_SESSION_ID_UNSET

        val (primaryPlayer, primaryEq) = createExoPlayer(handleAudioFocus = true)
        val (secondaryPlayer, secondaryEq) = createExoPlayer(handleAudioFocus = false)
        activePlayer = primaryPlayer
        activeEqProcessor = primaryEq
        standbyPlayer = secondaryPlayer
        standbyEqProcessor = secondaryEq
        if (sharedAudioSessionId != C.AUDIO_SESSION_ID_UNSET) {
            runCatching { activePlayer.setAudioSessionId(sharedAudioSessionId) }
                .onFailure { Log.w(TAG, "Failed to bind active audioSessionId: ${it.message}") }
            runCatching { standbyPlayer?.setAudioSessionId(sharedAudioSessionId) }
                .onFailure { Log.w(TAG, "Failed to bind standby audioSessionId: ${it.message}") }
            broadcastAudioEffectSession(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION, sharedAudioSessionId)
        }
        attachPlayerListeners(activePlayer)

        if (am != null) {
            val cb = object : AudioDeviceCallback() {
                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                    val prefId = preferredAudioDeviceId ?: return
                    if (removedDevices?.any { it.id == prefId } == true) {
                        setPreferredAudioDevice(null)
                    }
                }
            }
            audioDeviceCallback = cb
            runCatching { am.registerAudioDeviceCallback(cb, Handler(Looper.getMainLooper())) }
        }

        mediaSession = MediaSession.Builder(this, createSessionForwardingPlayer(activePlayer))
            .setCallback(sessionCallback)
            .setSessionActivity(createSessionActivity())
            .setSessionExtras(transportSlotReservations())
            .build()
        refreshNotificationCustomLayout(force = true)

        instance = this
        hydrateFromRestoredSnapshotIfNeeded()
        observeSettings()
        observeLikedSongs()
        startPositionTicker()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        checkpointActiveHistorySession()
        persistLastPlayedNow()
        if (!activePlayer.playWhenReady || activePlayer.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        buildLastPlayedSnapshot()?.let { snapshot ->
            pendingRestoredSnapshot = snapshot
        }
        persistLastPlayedNow()
        container.playbackTracker.onTrackEnded(activePlayer.currentPosition.coerceAtLeast(0L) / 1_000L)
        recordCompletedListeningSession()
        cancelCrossfade()
        cancelSleepFade()
        positionJob?.cancel()
        autoplayJob?.cancel()
        retryJob?.cancel()
        resolveJob?.cancel()
        prefetchJob?.cancel()
        saveLastPlayedJob?.cancel()
        mediaSession?.release()
        mediaSession = null
        audioDeviceCallback?.let { cb ->
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            runCatching { am?.unregisterAudioDeviceCallback(cb) }
        }
        audioDeviceCallback = null
        val closingSessionId = activePlayer.audioSessionId.takeIf { it != C.AUDIO_SESSION_ID_UNSET && it > 0 }
            ?: sharedAudioSessionId.takeIf { it > 0 }
            ?: 0
        if (closingSessionId > 0) {
            broadcastAudioEffectSession(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION, closingSessionId)
        }
        activePlayer.release()
        standbyPlayer?.release()
        standbyPlayer = null
        serviceScope.cancel()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun hydrateFromRestoredSnapshotIfNeeded() {
        val pending = consumePendingSnapshot()
        if (pending != null) {
            applyRestoredSnapshot(pending)
            return
        }
        serviceScope.launch(Dispatchers.IO) {
            val loaded = container.lastPlayedStore.load() ?: return@launch
            launch(Dispatchers.Main.immediate) {
                if (queueManager.queue.isEmpty()) {
                    applyRestoredSnapshot(loaded)
                }
            }
        }
    }

    private fun applyRestoredSnapshot(restored: LastPlayedSnapshot) {
        if (queueManager.queue.isNotEmpty()) return
        queueManager.restore(
            songs = restored.queue,
            currentIndex = restored.currentIndex,
            shuffleEnabled = restored.shuffleEnabled,
            repeatMode = restored.repeatMode,
            tiers = restored.queueTiers,
            entryIds = restored.queueEntryIds,
        )
        autoplayAheadSeen = queueManager.upcomingAutoplayCount
        pendingResumePositionMs = restored.positionMs.coerceAtLeast(0L)
        val song = queueManager.currentSong
        if (song != null) {
            container.autoplayController.recordPlayed(song)
            _progress.value = PlaybackProgress(
                positionMs = pendingResumePositionMs,
                durationMs = song.durationMs,
                bufferedMs = 0L,
            )
            updateNerdStatsBase(song.videoId)
        }
        syncUiState()
    }

    private fun handleSessionCommand(action: String, args: Bundle) {
        when (action) {
            MusicaSessionCommands.CMD_PLAY_QUEUE -> {
                val payload = MusicaSessionCommands.takeQueuePayload(
                    args.getString(MusicaSessionCommands.ARG_HANDOFF_ID),
                ) ?: return
                playQueue(
                    songs = payload.songs,
                    startIndex = payload.startIndex,
                    shuffled = payload.shuffled,
                    sourceLabel = payload.sourceLabel,
                    sourceBrowseId = payload.sourceBrowseId,
                )
            }

            MusicaSessionCommands.CMD_SELECT_INDEX -> {
                selectQueueIndex(args.getInt(MusicaSessionCommands.ARG_INDEX, 0))
            }

            MusicaSessionCommands.CMD_PLAY_NEXT -> {
                val song = MusicaSessionCommands.takeSongPayload(
                    args.getString(MusicaSessionCommands.ARG_HANDOFF_ID),
                ) ?: return
                playNext(song)
            }

            MusicaSessionCommands.CMD_PLAY_NEXT_LIST -> {
                val payload = MusicaSessionCommands.takeQueuePayload(
                    args.getString(MusicaSessionCommands.ARG_HANDOFF_ID),
                ) ?: return
                playNextAll(payload.songs)
            }

            MusicaSessionCommands.CMD_ADD_TO_QUEUE -> {
                val song = MusicaSessionCommands.takeSongPayload(
                    args.getString(MusicaSessionCommands.ARG_HANDOFF_ID),
                ) ?: return
                addToQueue(song)
            }

            MusicaSessionCommands.CMD_ADD_TO_QUEUE_LIST -> {
                val payload = MusicaSessionCommands.takeQueuePayload(
                    args.getString(MusicaSessionCommands.ARG_HANDOFF_ID),
                ) ?: return
                addAllToQueue(payload.songs)
            }

            MusicaSessionCommands.CMD_MOVE_ITEM -> {
                moveQueueItem(
                    args.getInt(MusicaSessionCommands.ARG_FROM_INDEX, -1),
                    args.getInt(MusicaSessionCommands.ARG_TO_INDEX, -1),
                )
            }

            MusicaSessionCommands.CMD_REMOVE_ITEM -> {
                removeQueueItem(args.getInt(MusicaSessionCommands.ARG_INDEX, -1))
            }

            MusicaSessionCommands.CMD_CLEAR_UPCOMING -> clearUpcomingQueue()
            MusicaSessionCommands.CMD_CLEAR_USER_QUEUE -> clearUserQueue()
            MusicaSessionCommands.CMD_TOGGLE_PLAY_PAUSE -> togglePlayPause()
            MusicaSessionCommands.CMD_SKIP_NEXT -> skipNext(manual = true)
            MusicaSessionCommands.CMD_SKIP_PREVIOUS -> skipPrevious()
            MusicaSessionCommands.CMD_SEEK_TO -> {
                seekTo(args.getLong(MusicaSessionCommands.ARG_POSITION_MS, 0L))
            }

            MusicaSessionCommands.CMD_TOGGLE_SHUFFLE -> toggleShuffle()
            MusicaSessionCommands.CMD_TOGGLE_AUTOPLAY -> toggleAutoplay()
            MusicaSessionCommands.CMD_TOGGLE_FAVORITE -> toggleCurrentSongFavorite()
            MusicaSessionCommands.CMD_CYCLE_REPEAT -> cycleRepeatMode()
            MusicaSessionCommands.CMD_SET_SPEED -> {
                setPlaybackSpeed(args.getFloat(MusicaSessionCommands.ARG_SPEED, 1.0f))
            }

            MusicaSessionCommands.CMD_SET_SKIP_SILENCE -> {
                setSkipSilence(args.getBoolean(MusicaSessionCommands.ARG_ENABLED, false))
            }

            MusicaSessionCommands.CMD_PAUSE_SLEEP_TIMER -> pauseForSleepTimer()
            MusicaSessionCommands.CMD_CLEAR_ERROR -> clearError()
            MusicaSessionCommands.CMD_UPDATE_SLEEP_UI -> {
                val hasRem = args.getBoolean(MusicaSessionCommands.ARG_HAS_REMAINING, false)
                val rem = if (hasRem) args.getLong(MusicaSessionCommands.ARG_REMAINING_MS, 0L) else null
                val afterTrack = args.getBoolean(MusicaSessionCommands.ARG_AFTER_TRACK, false)
                updateSleepTimerUi(rem, afterTrack)
            }

            MusicaSessionCommands.CMD_SET_PREFERRED_AUDIO_DEVICE -> {
                val rawId = args.getInt(MusicaSessionCommands.ARG_DEVICE_ID, -1)
                setPreferredAudioDevice(if (rawId < 0) null else rawId)
            }
        }
    }

    // ---- Playback API ----

    fun playQueue(
        songs: List<Song>,
        startIndex: Int = 0,
        shuffled: Boolean? = null,
        sourceLabel: String? = null,
        sourceBrowseId: String? = null,
    ) {
        if (songs.isEmpty()) return
        recordCompletedListeningSession()
        cancelCrossfade()
        cancelSleepFade()
        autoplayJob?.cancel()
        autoplayJob = null
        retryJob?.cancel()
        pendingResumePositionMs = 0L
        consecutiveAutoSkips = 0
        currentSourceLabel = sourceLabel?.takeIf { it.isNotBlank() }
        currentSourceBrowseId = sourceBrowseId?.takeIf { it.isNotBlank() }
        container.autoplayController.clearSeed()
        if (shuffled != null) {
            serviceScope.launch { container.settingsStore.setShuffleEnabled(shuffled) }
        }
        queueManager.setQueue(songs, startIndex, shuffled)
        queueManager.currentSong?.let { container.autoplayController.recordPlayed(it) }
        autoplayAheadSeen = queueManager.upcomingAutoplayCount
        loadCurrentFromQueue(autoPlay = true)
        syncUiState()
        maybeFetchAutoplay()
        scheduleSaveLastPlayed(immediate = true)
    }

    fun setPreferredAudioDevice(deviceId: Int?) {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val target: AudioDeviceInfo? = if (deviceId != null && am != null) {
            runCatching {
                am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.id == deviceId }
            }.getOrNull()
        } else {
            null
        }
        preferredAudioDeviceId = target?.id
        runCatching { activePlayer.setPreferredAudioDevice(target) }
        runCatching { standbyPlayer?.setPreferredAudioDevice(target) }
        syncUiState()
    }

    fun selectQueueIndex(index: Int) {
        recordCompletedListeningSession()
        cancelCrossfade()
        cancelSleepFade()
        autoplayJob?.cancel()
        autoplayJob = null
        retryJob?.cancel()
        pendingResumePositionMs = 0L
        consecutiveAutoSkips = 0
        if (queueManager.jumpToQueueIndex(index) != null) {
            queueManager.consumePlayedUserQueue()
            container.autoplayController.clearSeed()
            queueManager.currentSong?.let { container.autoplayController.recordPlayed(it) }
            autoplayAheadSeen = queueManager.upcomingAutoplayCount
            loadCurrentFromQueue(autoPlay = true)
            syncUiState()
            maybeFetchAutoplay()
            scheduleSaveLastPlayed(immediate = true)
        }
    }

    fun playNext(song: Song) {
        cancelCrossfade()
        val wasEmpty = queueManager.queue.isEmpty()
        queueManager.playNext(song)
        if (!wasEmpty) {
            syncUpcomingTimelineItems()
            prefetchNextTrack()
        }
        syncUiState()
        scheduleSaveLastPlayed()
    }

    fun playNextAll(songs: List<Song>) {
        if (songs.isEmpty()) return
        cancelCrossfade()
        val wasEmpty = queueManager.queue.isEmpty()
        queueManager.playNextAll(songs)
        if (!wasEmpty) {
            syncUpcomingTimelineItems()
            prefetchNextTrack()
        }
        syncUiState()
        scheduleSaveLastPlayed()
    }

    fun addToQueue(song: Song) {
        val wasEmpty = queueManager.queue.isEmpty()
        queueManager.addToQueue(song)
        if (!wasEmpty) {
            syncUpcomingTimelineItems()
            prefetchNextTrack()
        }
        syncUiState()
        scheduleSaveLastPlayed()
    }

    fun addAllToQueue(songs: List<Song>) {
        if (songs.isEmpty()) return
        val wasEmpty = queueManager.queue.isEmpty()
        queueManager.addAllToQueue(songs)
        if (!wasEmpty) {
            syncUpcomingTimelineItems()
            prefetchNextTrack()
        }
        syncUiState()
        scheduleSaveLastPlayed()
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        cancelCrossfade()
        queueManager.move(fromIndex, toIndex)
        syncUpcomingTimelineItems()
        prefetchNextTrack()
        syncUiState()
        scheduleSaveLastPlayed()
    }

    fun removeQueueItem(index: Int) {
        val removingCurrent = index == queueManager.currentIndex
        if (removingCurrent) {
            recordCompletedListeningSession()
        }
        cancelCrossfade()
        queueManager.removeAt(index)
        if (removingCurrent) {
            autoplayJob?.cancel()
            autoplayJob = null
            container.autoplayController.clearSeed()
            retryJob?.cancel()
            pendingResumePositionMs = 0L
            if (queueManager.currentSong != null) {
                queueManager.consumePlayedUserQueue()
                queueManager.currentSong?.let { container.autoplayController.recordPlayed(it) }
                loadCurrentFromQueue(autoPlay = activePlayer.playWhenReady)
            } else {
                activePlayer.stop()
                activePlayer.clearMediaItems()
                container.lastPlayedStore.clear()
            }
        } else {
            syncUpcomingTimelineItems()
            prefetchNextTrack()
        }
        syncUiState()
        refreshAutoplayIfQueueEmpty()
        scheduleSaveLastPlayed()
    }

    fun clearUserQueue() {
        cancelCrossfade()
        if (queueManager.clearUserQueue()) {
            syncUpcomingTimelineItems()
            prefetchNextTrack()
            syncUiState()
            refreshAutoplayIfQueueEmpty()
            scheduleSaveLastPlayed()
        }
    }

    fun clearUpcomingQueue() {
        cancelCrossfade()
        if (queueManager.clearUpcomingQueue()) {
            syncUpcomingTimelineItems()
            syncUiState()
            refreshAutoplayIfQueueEmpty()
            scheduleSaveLastPlayed()
        }
    }

    fun togglePlayPause() {
        cancelCrossfade()
        cancelSleepFade()
        if (activePlayer.playWhenReady && activePlayer.playbackState != Player.STATE_ENDED) {
            activePlayer.pause()
            scheduleSaveLastPlayed(immediate = true)
        } else {
            when {
                activePlayer.playbackState == Player.STATE_IDLE && queueManager.currentSong != null -> {
                    val resumeMs = pendingResumePositionMs
                    pendingResumePositionMs = 0L
                    consecutiveAutoSkips = 0
                    loadCurrentFromQueue(autoPlay = true, resumeAtMs = resumeMs)
                    maybeFetchAutoplay()
                }
                activePlayer.playbackState == Player.STATE_ENDED && queueManager.currentSong != null -> {
                    activePlayer.seekTo(0L)
                    activePlayer.play()
                }
                else -> activePlayer.play()
            }
        }
        syncUiState()
    }

    fun skipNext(manual: Boolean = true, resetAutoSkip: Boolean = true) {
        recordCompletedListeningSession()
        cancelCrossfade()
        cancelSleepFade()
        autoplayJob?.cancel()
        autoplayJob = null
        retryJob?.cancel()
        pendingResumePositionMs = 0L
        if (resetAutoSkip) consecutiveAutoSkips = 0
        val next = queueManager.nextIndex(manualSkip = manual)
        if (next != null) {
            queueManager.selectIndex(next)
            queueManager.consumePlayedUserQueue()
            container.autoplayController.clearSeed()
            queueManager.currentSong?.let { container.autoplayController.recordPlayed(it) }
            autoplayAheadSeen = queueManager.upcomingAutoplayCount
            loadCurrentFromQueue(autoPlay = true)
            syncUiState()
            maybeFetchAutoplay()
            scheduleSaveLastPlayed(immediate = true)
        } else if (stateFlow.value.autoplayEnabled && queueManager.repeatMode != RepeatMode.ALL) {
            container.autoplayController.clearSeed()
            maybeFetchAutoplay(playWhenLoaded = true)
        }
    }

    fun skipPrevious() {
        cancelCrossfade()
        cancelSleepFade()
        consecutiveAutoSkips = 0
        val currentPos = if (activePlayer.playbackState == Player.STATE_IDLE) {
            pendingResumePositionMs
        } else {
            activePlayer.currentPosition
        }
        if (currentPos > 3_500L) {
            seekGeneration++
            if (activePlayer.playbackState == Player.STATE_IDLE) {
                pendingResumePositionMs = 0L
                _progress.update {
                    it.copy(
                        positionMs = 0L,
                        sampledAtNanos = System.nanoTime(),
                        seekGeneration = seekGeneration,
                    )
                }
                scheduleSaveLastPlayed()
            } else {
                activePlayer.seekTo(0L)
            }
            return
        }
        recordCompletedListeningSession()
        retryJob?.cancel()
        pendingResumePositionMs = 0L
        val prev = queueManager.previousIndex()
        if (prev != null) {
            queueManager.selectIndex(prev)
            loadCurrentFromQueue(autoPlay = true)
            syncUiState()
            scheduleSaveLastPlayed(immediate = true)
        }
    }

    fun seekTo(positionMs: Long) {
        cancelCrossfade()
        cancelSleepFade()
        seekGeneration++
        val target = positionMs.coerceAtLeast(0L)
        if (activePlayer.playbackState == Player.STATE_IDLE && queueManager.currentSong != null) {
            pendingResumePositionMs = target
        } else {
            activePlayer.seekTo(target)
        }
        _progress.update {
            it.copy(
                positionMs = target,
                sampledAtNanos = System.nanoTime(),
                seekGeneration = seekGeneration,
            )
        }
        syncUiState()
        scheduleSaveLastPlayed()
    }

    private fun isNextTransitionImminent(): Boolean {
        if (crossfadeStateMachine.isActive) return true
        val duration = activePlayer.duration
        val position = activePlayer.currentPosition
        if (duration > 0L && duration != C.TIME_UNSET && position >= 0L) {
            val remaining = duration - position
            if (remaining in 0L..IMMINENT_TRANSITION_WINDOW_MS) return true
        }
        return false
    }

    fun toggleShuffle() {
        val imminent = isNextTransitionImminent()
        if (!imminent) {
            cancelCrossfade()
        }
        val enabled = queueManager.toggleShuffle(preserveImmediateNext = imminent)
        serviceScope.launch { container.settingsStore.setShuffleEnabled(enabled) }
        syncUpcomingTimelineItems()
        prefetchNextTrack()
        syncUiState()
        scheduleSaveLastPlayed()
    }

    fun cycleRepeatMode() {
        cancelCrossfade()
        val previous = queueManager.repeatMode
        val next = queueManager.cycleRepeatMode()
        serviceScope.launch { container.settingsStore.setRepeatMode(next) }
        when {
            next == RepeatMode.ALL -> {
                autoplayJob?.cancel()
                autoplayJob = null
                queueManager.stashAutoplayTracks()
                autoplayAheadSeen = queueManager.upcomingAutoplayCount
            }
            previous == RepeatMode.ALL -> {
                queueManager.restoreAutoplayTracks(autoplayEnabled = _uiState.value.autoplayEnabled)
                autoplayAheadSeen = queueManager.upcomingAutoplayCount
                autoplayJob?.cancel()
                autoplayJob = null
                container.autoplayController.clearSeed()
            }
        }
        syncUpcomingTimelineItems()
        prefetchNextTrack()
        syncUiState()
        scheduleSaveLastPlayed()
        if (next != RepeatMode.ALL) {
            maybeFetchAutoplay()
        }
    }

    fun toggleAutoplay() {
        val next = !_uiState.value.autoplayEnabled
        lastObservedAutoplayEnabled = next
        _uiState.update { it.copy(autoplayEnabled = next) }
        serviceScope.launch { container.settingsStore.setAutoplay(next) }
        onAutoplaySettingChanged(next)
    }

    private fun onAutoplaySettingChanged(enabled: Boolean) {
        autoplayJob?.cancel()
        autoplayJob = null
        container.autoplayController.clearSeed()
        if (enabled) {
            maybeFetchAutoplay()
        } else {
            val dropped = queueManager.dropAutoplayTracks()
            queueManager.clearAutoplayStash()
            autoplayAheadSeen = queueManager.upcomingAutoplayCount
            if (dropped.isNotEmpty()) {
                syncUpcomingTimelineItems()
                prefetchNextTrack()
                syncUiState()
                scheduleSaveLastPlayed()
            }
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        activePlayer.playbackParameters = PlaybackParameters(clamped)
        standbyPlayer?.playbackParameters = PlaybackParameters(clamped)
        _uiState.update { it.copy(playbackSpeed = clamped) }
    }

    fun setSkipSilence(enabled: Boolean) {
        activePlayer.skipSilenceEnabled = enabled
        standbyPlayer?.skipSilenceEnabled = enabled
        _uiState.update { it.copy(skipSilence = enabled) }
    }

    fun pauseForSleepTimer() {
        cancelCrossfade()
        cancelSleepFade()
        val fadeEnabled = container.settingsState.value.sleepTimerFadeOut
        if (!fadeEnabled || !activePlayer.isPlaying) {
            activePlayer.pause()
            activePlayer.volume = 1f
            syncUiState()
            scheduleSaveLastPlayed(immediate = true)
            return
        }
        val targetPlayer = activePlayer
        sleepFadeJob = serviceScope.launch {
            val startAt = System.currentTimeMillis()
            while (isActive && targetPlayer === activePlayer && targetPlayer.isPlaying) {
                val elapsed = System.currentTimeMillis() - startAt
                val progress = (elapsed.toFloat() / SLEEP_FADE_DURATION_MS).coerceIn(0f, 1f)
                val gain = kotlin.math.cos(progress * (Math.PI / 2.0)).toFloat().coerceIn(0f, 1f)
                targetPlayer.volume = gain
                if (progress >= 1f) break
                delay(40L)
            }
            if (targetPlayer === activePlayer) {
                targetPlayer.pause()
                targetPlayer.volume = 1f
                syncUiState()
                scheduleSaveLastPlayed(immediate = true)
            }
            sleepFadeJob = null
        }
    }

    private fun cancelSleepFade() {
        if (sleepFadeJob != null) {
            sleepFadeJob?.cancel()
            sleepFadeJob = null
            if (crossfadeStateMachine.status.phase == CrossfadePhase.IDLE) {
                activePlayer.volume = 1f
            }
        }
    }

    fun updateSleepTimerUi(remainingMs: Long?, afterTrack: Boolean) {
        val prevAfterTrack = appliedSleepAfterTrack
        appliedSleepAfterTrack = afterTrack
        _uiState.update { it.copy(sleepTimerRemainingMs = remainingMs, sleepAfterTrack = afterTrack) }
        if (remainingMs == null && !afterTrack) {
            cancelSleepFade()
        }
        if (prevAfterTrack != afterTrack) {
            syncUpcomingTimelineItems()
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    // ---- ForwardingPlayer for Notification / Lockscreen / Bluetooth ----

    private fun createSessionForwardingPlayer(delegate: ExoPlayer): ForwardingPlayer {
        return object : ForwardingPlayer(delegate) {
            override fun getAvailableCommands(): Player.Commands =
                super.getAvailableCommands().buildUpon()
                    .add(Player.COMMAND_SEEK_TO_NEXT)
                    .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .build()

            override fun isCommandAvailable(command: Int): Boolean = when (command) {
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> queueManager.queue.isNotEmpty()
                else -> super.isCommandAvailable(command)
            }

            override fun hasNextMediaItem(): Boolean = queueManager.nextIndex(manualSkip = true) != null
            override fun hasPreviousMediaItem(): Boolean = queueManager.queue.isNotEmpty()

            override fun play() {
                if ((activePlayer.playbackState == Player.STATE_IDLE || activePlayer.playbackState == Player.STATE_ENDED) &&
                    queueManager.currentSong != null
                ) {
                    togglePlayPause()
                } else {
                    cancelSleepFade()
                    super.play()
                }
            }

            override fun seekToNext() = skipNext(manual = true)
            override fun seekToNextMediaItem() = skipNext(manual = true)
            override fun seekToPrevious() = skipPrevious()
            override fun seekToPreviousMediaItem() = skipPrevious()
            override fun seekTo(positionMs: Long) {
                this@MusicaPlaybackService.seekTo(positionMs)
            }
        }
    }

    // ---- Internals ----

    private fun observeSettings() {
        serviceScope.launch {
            container.settingsStore.settings.collect { settings ->
                val prevCrossfade = _uiState.value.crossfadeSeconds
                val prevAutoplay = lastObservedAutoplayEnabled
                lastObservedAutoplayEnabled = settings.autoplayEnabled
                if (prevAutoplay == null && queueManager.queue.isEmpty()) {
                    queueManager.setInitialModes(
                        shuffleEnabled = settings.shuffleEnabled,
                        repeatMode = settings.repeatMode,
                    )
                }
                if (settings.crossfadeSeconds <= 0 && crossfadeStateMachine.isActive) {
                    cancelCrossfade()
                }
                activePlayer.playbackParameters = PlaybackParameters(settings.playbackSpeed)
                standbyPlayer?.playbackParameters = PlaybackParameters(settings.playbackSpeed)
                activePlayer.skipSilenceEnabled = settings.skipSilence
                standbyPlayer?.skipSilenceEnabled = settings.skipSilence
                val eqCurve = settings.toEqCurve()
                activeEqProcessor.setTuning(
                    enabled = settings.equalizerEnabled,
                    curve = eqCurve,
                    balance = settings.equalizerBalance,
                )
                standbyEqProcessor?.setTuning(
                    enabled = settings.equalizerEnabled,
                    curve = eqCurve,
                    balance = settings.equalizerBalance,
                )
                _uiState.update {
                    it.copy(
                        playbackSpeed = settings.playbackSpeed,
                        skipSilence = settings.skipSilence,
                        autoplayEnabled = settings.autoplayEnabled,
                        shuffleEnabled = queueManager.shuffleEnabled,
                        repeatMode = queueManager.repeatMode,
                        crossfadeSeconds = settings.crossfadeSeconds,
                    )
                }
                if (prevAutoplay != null && prevAutoplay != settings.autoplayEnabled) {
                    onAutoplaySettingChanged(settings.autoplayEnabled)
                }
                if ((prevCrossfade > 0) != (settings.crossfadeSeconds > 0)) {
                    syncUpcomingTimelineItems()
                }
            }
        }
    }

    private fun createExoPlayer(handleAudioFocus: Boolean): Pair<ExoPlayer, EqualizerProcessor> {
        val resolvingFactory = ResolvingDataSource.Factory(
            container.audioCacheProvider.chunkedHttpFactory,
            object : ResolvingDataSource.Resolver {
                override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
                    val uri = dataSpec.uri
                    if (uri.scheme != MUSICA_SCHEME) return dataSpec
                    val videoId = uri.lastPathSegment
                        ?: throw IOException("Missing videoId in URI: $uri")

                    // Only verified-complete downloads bypass network resolution.
                    if (container.audioCacheProvider.isDownloadCompleted(videoId)) {
                        if (lastResolveFailedVideoId == videoId) lastResolveFailedVideoId = null
                        return dataSpec.buildUpon()
                            .setKey(videoId)
                            .build()
                    }

                    // Non-blocking O(1) cache lookup on ExoPlayer's data-loading thread.
                    // Tracks are pre-resolved asynchronously before setMediaItems() or via prefetch.
                    val resolved = container.streamResolver.peekCached(videoId) ?: run {
                        lastResolveFailedVideoId = videoId
                        lastResolveFailedAtMs = System.currentTimeMillis()
                        throw StreamException(
                            StreamError.Expired("Stream not yet pre-resolved for $videoId"),
                        )
                    }

                    if (lastResolveFailedVideoId == videoId) lastResolveFailedVideoId = null
                    resolvedMetadata[videoId] = resolved
                    val headers = dataSpec.httpRequestHeaders.toMutableMap().apply {
                        putAll(resolved.headers)
                    }
                    return dataSpec.buildUpon()
                        .setUri(resolved.url.toUri())
                        .setKey(videoId)
                        .setHttpRequestHeaders(headers)
                        .build()
                }
            },
        )

        val cachedDataSourceFactory: DataSource.Factory =
            container.audioCacheProvider.buildPlaybackDataSourceFactory(resolvingFactory)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 60_000, 1_500, 3_000)
            .build()

        val eqProcessor = EqualizerProcessor()
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setAudioProcessors(arrayOf(eqProcessor))
                .build()
        }

        val player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(cachedDataSourceFactory))
            .setLoadControl(loadControl)
            .setAudioAttributes(mediaAudioAttributes, handleAudioFocus)
            .setHandleAudioBecomingNoisy(handleAudioFocus)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        return player to eqProcessor
    }

    private fun attachPlayerListeners(player: ExoPlayer) {
        player.addListener(playerListener)
        player.addAnalyticsListener(analyticsListener)
    }

    private fun detachPlayerListeners(player: ExoPlayer) {
        player.removeListener(playerListener)
        player.removeAnalyticsListener(analyticsListener)
    }

    private val playerListener = object : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            syncUiState()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            val internalForward = reason == Player.DISCONTINUITY_REASON_INTERNAL &&
                newPosition.positionMs >= oldPosition.positionMs
            if (!internalForward) {
                seekGeneration++
                _progress.update {
                    it.copy(
                        positionMs = newPosition.positionMs.coerceAtLeast(0L),
                        sampledAtNanos = System.nanoTime(),
                        seekGeneration = seekGeneration,
                    )
                }
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady && crossfadeStateMachine.isActive) {
                cancelCrossfade()
            }
            syncUiState()
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            if (playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
                crossfadeStateMachine.isActive
            ) {
                cancelCrossfade()
            }
            syncUiState()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                consecutiveAutoSkips = 0
                playSegmentStartMs = System.currentTimeMillis()
                queueManager.currentSong?.let { song ->
                    ensureActiveHistorySessionStarted(song)
                    container.playbackTracker.onPlaying(song.videoId)
                }
            } else {
                flushPlaySegment()
                checkpointActiveHistorySession()
                if (crossfadeStateMachine.isActive &&
                    activePlayer.playbackState != Player.STATE_ENDED
                ) {
                    cancelCrossfade()
                }
                scheduleSaveLastPlayed(immediate = true)
            }
            syncUiState()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (mediaItem == null) return

            when (reason) {
                Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> {
                    recordCompletedListeningSession()
                    accumulatedPlayMs = 0L
                    playSegmentStartMs = if (activePlayer.isPlaying) System.currentTimeMillis() else 0L
                    if (activePlayer.isPlaying) {
                        queueManager.currentSong?.let { song ->
                            ensureActiveHistorySessionStarted(song)
                            container.playbackTracker.onPlaying(song.videoId)
                        }
                    }
                    syncUiState()
                }

                Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> {
                    if (_uiState.value.sleepAfterTrack || sleepFadeJob?.isActive == true) {
                        container.sleepTimerManager.cancel()
                        cancelCrossfade()
                        cancelSleepFade()
                        activePlayer.pause()
                        activePlayer.volume = 1f
                        syncUiState()
                        scheduleSaveLastPlayed(immediate = true)
                        return
                    }
                    val fadingTarget = crossfadeStateMachine.status.targetIndex
                    if (crossfadeStateMachine.status.phase == CrossfadePhase.ARMING) {
                        cancelCrossfade()
                    } else if (crossfadeStateMachine.status.phase == CrossfadePhase.FADING &&
                        fadingTarget != null &&
                        isStandbyReadyForSwap()
                    ) {
                        crossfadeJob?.cancel()
                        crossfadeJob = null
                        completeCrossfadeSwap(fadingTarget)
                        return
                    } else if (crossfadeStateMachine.isActive) {
                        cancelCrossfade()
                    }
                    // Gapless 0ms transition to the next item already prepared in ExoPlayer's Timeline!
                    recordCompletedListeningSession()
                    val transitionedId = mediaItem.mediaId
                    val targetIdx = resolveTransitionedQueueIndex(transitionedId)
                    if (targetIdx != null) {
                        queueManager.selectIndex(targetIdx)
                        queueManager.consumePlayedUserQueue()
                    }
                    autoplayJob?.cancel()
                    autoplayJob = null
                    container.autoplayController.clearSeed()
                    accumulatedPlayMs = 0L
                    playSegmentStartMs = if (activePlayer.isPlaying) System.currentTimeMillis() else 0L
                    lastRetriedVideoId = null
                    retryCountForCurrent = 0
                    consecutiveAutoSkips = 0

                    queueManager.currentSong?.let { song ->
                        container.autoplayController.recordPlayed(song)
                        applyTrackLoudnessGain(activeEqProcessor, song.videoId, snap = true)
                        updateNerdStatsBase(song.videoId)
                        if (activePlayer.isPlaying) {
                            ensureActiveHistorySessionStarted(song)
                            container.playbackTracker.onPlaying(song.videoId)
                        }
                    }
                    autoplayAheadSeen = queueManager.upcomingAutoplayCount
                    val remainingInTimeline = activePlayer.mediaItemCount - 1 - activePlayer.currentMediaItemIndex
                    if (remainingInTimeline <= TIMELINE_TOP_UP_THRESHOLD) {
                        syncUpcomingTimelineItems()
                    }
                    syncUiState()
                    prefetchNextTrack()
                    maybeFetchAutoplay()
                    scheduleSaveLastPlayed(immediate = true)
                }

                else -> Unit
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                consecutiveAutoSkips = 0
                prefetchNextTrack()
            } else if (playbackState == Player.STATE_ENDED) {
                if (_uiState.value.sleepAfterTrack || sleepFadeJob?.isActive == true) {
                    container.sleepTimerManager.cancel()
                    cancelCrossfade()
                    cancelSleepFade()
                    activePlayer.pause()
                    activePlayer.volume = 1f
                    syncUiState()
                    scheduleSaveLastPlayed(immediate = true)
                    return
                }
                val fadingTarget = crossfadeStateMachine.status.targetIndex
                if (crossfadeStateMachine.status.phase == CrossfadePhase.FADING &&
                    fadingTarget != null &&
                    isStandbyReadyForSwap()
                ) {
                    crossfadeJob?.cancel()
                    crossfadeJob = null
                    completeCrossfadeSwap(fadingTarget)
                    return
                }
                if (crossfadeStateMachine.isActive) {
                    cancelCrossfade()
                }
                if (crossfadeStateMachine.status.phase == CrossfadePhase.IDLE) {
                    skipNext(manual = false)
                }
            }
            syncUiState()
        }

        override fun onPlayerError(error: PlaybackException) {
            val song = queueManager.currentSong ?: return
            val resumePosition = activePlayer.currentPosition.coerceAtLeast(0L)
            Log.w(TAG, "ExoPlayer error for ${song.videoId}: ${error.errorCodeName}", error)

            // Guard: if ExoPlayer failed while pre-buffering an UPCOMING timeline item (e.g., an
            // un-downloaded track while offline or a geo-blocked next track), do NOT blame or skip
            // the currently playing track — strip upcoming items and continue playing currentSong.
            val failedVid = lastResolveFailedVideoId
            val failedUpcoming = failedVid != null &&
                failedVid != song.videoId &&
                (System.currentTimeMillis() - lastResolveFailedAtMs) < 5_000L
            if (failedUpcoming) {
                lastResolveFailedVideoId = null
                Log.w(TAG, "Ignoring upcoming prebuffer failure ($failedVid) while playing ${song.videoId}")
                activePlayer.setMediaItems(listOf(song.toMediaItem()), 0, resumePosition)
                applyExoRepeatMode()
                activePlayer.prepare()
                activePlayer.playWhenReady = true
                return
            }

            val currentTrackRetries = if (lastRetriedVideoId == song.videoId) retryCountForCurrent else 0
            val nextIdx = queueManager.nextIndex(manualSkip = false)
            val hasDifferentNext = nextIdx != null && nextIdx != queueManager.currentIndex

            val decision = PlaybackErrorPolicy.evaluate(
                error = error,
                isDownloaded = container.audioCacheProvider.isDownloadCompleted(song.videoId),
                retryCountForTrack = currentTrackRetries,
                maxRetriesPerTrack = MAX_RETRIES_PER_TRACK,
                consecutiveAutoSkips = consecutiveAutoSkips,
                maxConsecutiveAutoSkips = MAX_CONSECUTIVE_AUTO_SKIPS,
                hasDifferentNext = hasDifferentNext,
            )

            when (decision) {
                PlaybackErrorDecision.Retry,
                PlaybackErrorDecision.EvictDownloadAndRetry,
                -> {
                    val isSameTrack = lastRetriedVideoId == song.videoId
                    lastRetriedVideoId = song.videoId
                    retryCountForCurrent = if (isSameTrack) retryCountForCurrent + 1 else 1
                    val evictCorruptDownload = decision == PlaybackErrorDecision.EvictDownloadAndRetry
                    retryJob?.cancel()
                    retryJob = serviceScope.launch {
                        if (evictCorruptDownload) {
                            Log.w(TAG, "Evicting corrupt offline download for ${song.videoId} and falling back to stream")
                            container.downloadRepository.markCorruptDownload(song.videoId)
                        }
                        container.streamResolver.invalidate(song.videoId)
                        container.audioCacheProvider.evictStreamTrack(song.videoId)
                        val refreshed = container.streamResolver.resolve(song.videoId, forceRefresh = true)
                        if (queueManager.currentSong?.videoId != song.videoId) return@launch
                        if (refreshed.isSuccess) {
                            loadCurrentFromQueue(autoPlay = true, resumeAtMs = resumePosition, resetRetry = false)
                        } else {
                            handleUnrecoverableTrackError(song, refreshed.exceptionOrNull() ?: error)
                        }
                    }
                }
                is PlaybackErrorDecision.AutoSkip -> {
                    consecutiveAutoSkips++
                    val reasonText = decision.streamError?.toUserMessage(this@MusicaPlaybackService)
                        ?: "Skipped unavailable track: ${song.title}"
                    Log.w(
                        TAG,
                        "Auto-skipping unplayable track ${song.videoId} ($consecutiveAutoSkips/$MAX_CONSECUTIVE_AUTO_SKIPS): $reasonText",
                    )
                    _uiState.update { it.copy(errorMessage = reasonText) }
                    skipNext(manual = false, resetAutoSkip = false)
                }
                is PlaybackErrorDecision.StopWithError -> {
                    val reasonText = decision.streamError?.toUserMessage(this@MusicaPlaybackService)
                        ?: error.toFriendlyMessage(this@MusicaPlaybackService)
                    Log.w(
                        TAG,
                        "Stopping on unplayable track ${song.videoId} (permanent=${decision.isPermanent}): $reasonText",
                    )
                    _uiState.update { it.copy(errorMessage = reasonText) }
                }
            }
        }
    }

    private fun handleUnrecoverableTrackError(song: Song, error: Throwable) {
        val nextIdx = queueManager.nextIndex(manualSkip = false)
        val hasDifferentNext = nextIdx != null && nextIdx != queueManager.currentIndex
        val decision = PlaybackErrorPolicy.evaluate(
            error = error,
            isDownloaded = true,
            retryCountForTrack = MAX_RETRIES_PER_TRACK,
            maxRetriesPerTrack = MAX_RETRIES_PER_TRACK,
            consecutiveAutoSkips = consecutiveAutoSkips,
            maxConsecutiveAutoSkips = MAX_CONSECUTIVE_AUTO_SKIPS,
            hasDifferentNext = hasDifferentNext,
        )
        when (decision) {
            is PlaybackErrorDecision.AutoSkip -> {
                consecutiveAutoSkips++
                val reasonText = decision.streamError?.toUserMessage(this)
                    ?: "Skipped unavailable track: ${song.title}"
                Log.w(
                    TAG,
                    "Auto-skipping unplayable track ${song.videoId} ($consecutiveAutoSkips/$MAX_CONSECUTIVE_AUTO_SKIPS): $reasonText",
                )
                _uiState.update { it.copy(errorMessage = reasonText) }
                skipNext(manual = false, resetAutoSkip = false)
            }
            is PlaybackErrorDecision.StopWithError,
            PlaybackErrorDecision.Retry,
            PlaybackErrorDecision.EvictDownloadAndRetry,
            -> {
                val streamErr = (decision as? PlaybackErrorDecision.StopWithError)?.streamError
                val reasonText = streamErr?.toUserMessage(this) ?: error.toFriendlyMessage(this)
                _uiState.update { it.copy(errorMessage = reasonText) }
            }
        }
    }

    private fun resolveTransitionedQueueIndex(videoId: String): Int? {
        val queue = queueManager.queue
        val expected = queueManager.nextIndex(manualSkip = false)
        if (expected != null && queue.getOrNull(expected)?.videoId == videoId) {
            return expected
        }
        val cur = queueManager.currentIndex
        for (i in (cur + 1) until queue.size) {
            if (queue[i].videoId == videoId) return i
        }
        return queue.indexOfFirst { it.videoId == videoId }.takeIf { it >= 0 }
    }

    private val analyticsListener = object : AnalyticsListener {
        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            updateNerdStatsFromFormat(format)
        }
    }

    private fun loadCurrentFromQueue(
        autoPlay: Boolean,
        resumeAtMs: Long = 0L,
        resetRetry: Boolean = true,
    ) {
        cancelSleepFade()
        resolveJob?.cancel()
        resolveJob = null
        val song = queueManager.currentSong ?: return
        if (resetRetry) {
            accumulatedPlayMs = 0L
            playSegmentStartMs = 0L
            activeHistorySessionToken = 0L
            activeHistorySong = null
            lastHistoryCheckpointMs = 0L
            pendingResumeHistoryContinuation = resumeAtMs > 0L
            lastRetriedVideoId = null
            retryCountForCurrent = 0
        }
        _uiState.update { it.copy(errorMessage = null) }

        val readyLocally = container.audioCacheProvider.isDownloadCompleted(song.videoId) ||
            container.streamResolver.isCacheFresh(song.videoId)
        if (readyLocally) {
            isResolvingCurrent = false
            applyPreparedTimeline(song, autoPlay, resumeAtMs)
            return
        }

        // Pre-resolve asynchronously before setMediaItems() so ExoPlayer's loader thread never blocks.
        isResolvingCurrent = true
        activePlayer.pause()
        syncUiState()
        resolveJob = serviceScope.launch {
            val result = withContext(Dispatchers.IO) {
                container.streamResolver.resolve(song.videoId)
            }
            if (!isActive || queueManager.currentSong?.videoId != song.videoId) return@launch
            isResolvingCurrent = false
            result.onSuccess { resolved ->
                resolvedMetadata[song.videoId] = resolved
                applyPreparedTimeline(song, autoPlay, resumeAtMs)
            }.onFailure { err ->
                lastResolveFailedVideoId = song.videoId
                lastResolveFailedAtMs = System.currentTimeMillis()
                handleAsyncResolveFailure(song, err, autoPlay, resumeAtMs)
            }
        }
    }

    private fun applyPreparedTimeline(
        song: Song,
        autoPlay: Boolean,
        resumeAtMs: Long,
    ) {
        val timelineItems = buildTimelineWindowFromCurrent()
        activePlayer.volume = 1f
        activeEqProcessor.setBlendHeadroomTrim(1f)
        applyTrackLoudnessGain(activeEqProcessor, song.videoId, snap = true)
        activePlayer.setMediaItems(timelineItems, /* startIndex = */ 0, resumeAtMs)
        applyExoRepeatMode()
        activePlayer.prepare()
        activePlayer.playWhenReady = autoPlay
        updateNerdStatsBase(song.videoId)
        syncUiState()
        prefetchNextTrack()
    }

    private fun handleAsyncResolveFailure(
        song: Song,
        error: Throwable,
        autoPlay: Boolean,
        resumeAtMs: Long,
    ) {
        val currentTrackRetries = if (lastRetriedVideoId == song.videoId) retryCountForCurrent else 0
        val nextIdx = queueManager.nextIndex(manualSkip = false)
        val hasDifferentNext = nextIdx != null && nextIdx != queueManager.currentIndex
        val decision = PlaybackErrorPolicy.evaluate(
            error = error,
            isDownloaded = container.audioCacheProvider.isDownloadCompleted(song.videoId),
            retryCountForTrack = currentTrackRetries,
            maxRetriesPerTrack = MAX_RETRIES_PER_TRACK,
            consecutiveAutoSkips = consecutiveAutoSkips,
            maxConsecutiveAutoSkips = MAX_CONSECUTIVE_AUTO_SKIPS,
            hasDifferentNext = hasDifferentNext,
        )
        when (decision) {
            PlaybackErrorDecision.Retry,
            PlaybackErrorDecision.EvictDownloadAndRetry,
            -> {
                val isSameTrack = lastRetriedVideoId == song.videoId
                lastRetriedVideoId = song.videoId
                retryCountForCurrent = if (isSameTrack) retryCountForCurrent + 1 else 1
                val evictCorruptDownload = decision == PlaybackErrorDecision.EvictDownloadAndRetry
                retryJob?.cancel()
                retryJob = serviceScope.launch {
                    if (evictCorruptDownload) {
                        container.downloadRepository.markCorruptDownload(song.videoId)
                    }
                    container.streamResolver.invalidate(song.videoId)
                    container.audioCacheProvider.evictStreamTrack(song.videoId)
                    val refreshed = withContext(Dispatchers.IO) {
                        container.streamResolver.resolve(song.videoId, forceRefresh = true)
                    }
                    if (!isActive || queueManager.currentSong?.videoId != song.videoId) return@launch
                    refreshed.onSuccess { resolved ->
                        resolvedMetadata[song.videoId] = resolved
                        applyPreparedTimeline(song, autoPlay, resumeAtMs)
                    }.onFailure { retryErr ->
                        handleUnrecoverableTrackError(song, retryErr)
                    }
                }
            }
            is PlaybackErrorDecision.AutoSkip -> {
                consecutiveAutoSkips++
                val reasonText = decision.streamError?.toUserMessage(this)
                    ?: "Skipped unavailable track: ${song.title}"
                _uiState.update { it.copy(errorMessage = reasonText, isBuffering = false) }
                skipNext(manual = false, resetAutoSkip = false)
            }
            is PlaybackErrorDecision.StopWithError -> {
                val reasonText = decision.streamError?.toUserMessage(this) ?: error.toFriendlyMessage(this)
                _uiState.update { it.copy(errorMessage = reasonText, isBuffering = false) }
            }
        }
    }

    private fun shouldIsolateSingleTrackTimeline(): Boolean =
        _uiState.value.sleepAfterTrack || _uiState.value.crossfadeSeconds > 0

    private fun canPreloadUpcomingTrack(song: Song): Boolean =
        container.audioCacheProvider.isDownloadCompleted(song.videoId) ||
            (container.networkMonitor.isOnline && container.streamResolver.peekCached(song.videoId) != null)

    private fun buildTimelineWindowFromCurrent(): List<MediaItem> {
        val queue = queueManager.queue
        val cur = queueManager.currentIndex
        if (cur !in queue.indices) return emptyList()
        if (shouldIsolateSingleTrackTimeline()) {
            return listOf(queue[cur].toMediaItem())
        }
        val endExclusive = minOf(queue.size, cur + 1 + UPCOMING_TIMELINE_COUNT)
        val items = ArrayList<MediaItem>(endExclusive - cur)
        items.add(queue[cur].toMediaItem())
        for (i in (cur + 1) until endExclusive) {
            if (!canPreloadUpcomingTrack(queue[i])) break
            items.add(queue[i].toMediaItem())
        }
        // When Repeat ALL is active and the queue wraps within our window, append head tracks seamlessly
        if (queueManager.repeatMode == RepeatMode.ALL && queue.size > 1 && items.size == endExclusive - cur && endExclusive == queue.size) {
            val wrapCount = minOf(cur, UPCOMING_TIMELINE_COUNT - (items.size - 1)).coerceAtLeast(0)
            for (i in 0 until wrapCount) {
                if (!canPreloadUpcomingTrack(queue[i])) break
                items.add(queue[i].toMediaItem())
            }
        }
        return items
    }

    /**
     * Synchronizes upcoming ExoPlayer Timeline items after the currently playing index
     * without disturbing or rebuffering the active track.
     */
    private fun syncUpcomingTimelineItems() {
        if (activePlayer.mediaItemCount == 0 || queueManager.currentIndex !in queueManager.queue.indices) {
            return
        }
        val curWindow = activePlayer.currentMediaItemIndex
        if (curWindow < 0 || curWindow >= activePlayer.mediaItemCount) return

        // Trim any stale items before curWindow to keep the timeline compact without resetting playback
        if (curWindow > MAX_PAST_TIMELINE_ITEMS) {
            activePlayer.removeMediaItems(0, curWindow - MAX_PAST_TIMELINE_ITEMS)
        }
        val updatedCur = activePlayer.currentMediaItemIndex
        if (activePlayer.mediaItemCount > updatedCur + 1) {
            activePlayer.removeMediaItems(updatedCur + 1, activePlayer.mediaItemCount)
        }

        if (!shouldIsolateSingleTrackTimeline()) {
            val queue = queueManager.queue
            val cur = queueManager.currentIndex
            val endExclusive = minOf(queue.size, cur + 1 + UPCOMING_TIMELINE_COUNT)
            val upcoming = ArrayList<MediaItem>()
            var hitUnreachableOffline = false
            for (i in (cur + 1) until endExclusive) {
                if (!canPreloadUpcomingTrack(queue[i])) {
                    hitUnreachableOffline = true
                    break
                }
                upcoming.add(queue[i].toMediaItem())
            }
            if (!hitUnreachableOffline && queueManager.repeatMode == RepeatMode.ALL && queue.size > 1 && endExclusive == queue.size) {
                val wrapCount = minOf(cur, UPCOMING_TIMELINE_COUNT - upcoming.size).coerceAtLeast(0)
                for (i in 0 until wrapCount) {
                    if (!canPreloadUpcomingTrack(queue[i])) break
                    upcoming.add(queue[i].toMediaItem())
                }
            }
            if (upcoming.isNotEmpty()) {
                activePlayer.addMediaItems(upcoming)
            }
        }
        applyExoRepeatMode()
    }

    private fun applyExoRepeatMode() {
        activePlayer.repeatMode = when (queueManager.repeatMode) {
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
            RepeatMode.ALL -> if (queueManager.queue.size == 1) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
        }
    }

    /**
     * Proactively resolves upcoming queue tracks (+1..+PREFETCH_AHEAD_COUNT) asynchronously
     * so gapless ExoPlayer transitions and crossfade standby preparation hit memory cache
     * without blocking the loader thread.
     */
    private fun prefetchNextTrack() {
        val upcoming = collectUpcomingSongsForPrefetch(PREFETCH_AHEAD_COUNT)
        if (upcoming.isEmpty()) return

        prefetchJob?.cancel()
        prefetchJob = serviceScope.launch(Dispatchers.IO) {
            for (song in upcoming) {
                if (!isActive) break
                if (container.audioCacheProvider.isDownloadCompleted(song.videoId)) continue
                if (container.streamResolver.isCacheFresh(song.videoId)) continue
                val result = container.streamResolver.resolve(song.videoId)
                val resolved = result.getOrNull() ?: continue
                resolvedMetadata[song.videoId] = resolved
                withContext(Dispatchers.Main) {
                    if (isActive && !isResolvingCurrent) {
                        syncUpcomingTimelineItems()
                    }
                }
            }
        }
    }

    private fun collectUpcomingSongsForPrefetch(limit: Int): List<Song> {
        val queue = queueManager.queue
        val cur = queueManager.currentIndex
        if (cur !in queue.indices || queue.size <= 1) return emptyList()
        val result = ArrayList<Song>(limit)
        val seen = HashSet<String>(limit + 1).apply { add(queue[cur].videoId) }
        for (offset in 1..limit) {
            val idx = cur + offset
            val candidate = when {
                idx < queue.size -> queue[idx]
                queueManager.repeatMode == RepeatMode.ALL -> queue[idx % queue.size]
                else -> null
            } ?: break
            if (seen.add(candidate.videoId)) {
                result += candidate
            }
        }
        return result
    }

    private fun startPositionTicker() {
        positionJob?.cancel()
        positionJob = serviceScope.launch {
            while (isActive) {
                val active = activePlayer.isPlaying || activePlayer.playbackState == Player.STATE_BUFFERING
                if (active || queueManager.currentSong != null) {
                    val isIdleRestored = activePlayer.playbackState == Player.STATE_IDLE && pendingResumePositionMs > 0L
                    val duration = activePlayer.duration.takeIf { it > 0L }
                        ?: queueManager.currentSong?.durationMs ?: 0L
                    val position = if (isIdleRestored) {
                        pendingResumePositionMs
                    } else {
                        activePlayer.currentPosition.coerceAtLeast(0L)
                    }
                    val buffered = activePlayer.bufferedPosition.coerceAtLeast(0L)

                    val cur = _progress.value
                    val changed = active ||
                        cur.positionMs != position ||
                        cur.durationMs != duration ||
                        cur.bufferedMs != buffered ||
                        cur.seekGeneration != seekGeneration
                    if (changed) {
                        _progress.value = PlaybackProgress(
                            positionMs = position,
                            durationMs = duration,
                            bufferedMs = buffered,
                            sampledAtNanos = System.nanoTime(),
                            seekGeneration = seekGeneration,
                        )
                    }
                    if (active) {
                        maybeTriggerCrossfade(position, duration)
                        if (activePlayer.isPlaying) {
                            queueManager.currentSong?.let { song ->
                                ensureActiveHistorySessionStarted(song)
                                if (currentSessionListenedMs() - lastHistoryCheckpointMs >= HISTORY_CHECKPOINT_INTERVAL_MS) {
                                    checkpointActiveHistorySession()
                                }
                                container.playbackTracker.onProgress(song.videoId, position / 1_000L)
                            }
                        }
                    }
                }
                if (active) {
                    delay(250L)
                } else {
                    val seen = tickerWakeSignal.value
                    tickerWakeSignal.first { it != seen }
                }
            }
        }
    }

    private fun maybeTriggerCrossfade(positionMs: Long, durationMs: Long) {
        if (sleepFadeJob != null) return
        val fadeSec = _uiState.value.crossfadeSeconds
        val nextIdx = queueManager.nextIndex(manualSkip = false)
        val speed = _uiState.value.playbackSpeed.coerceAtLeast(0.5f)
        val canStart = crossfadeStateMachine.canStart(
            crossfadeSeconds = fadeSec,
            isPlaying = activePlayer.isPlaying,
            repeatOne = queueManager.repeatMode == RepeatMode.ONE,
            sleepAfterTrack = _uiState.value.sleepAfterTrack,
            durationMs = durationMs,
            positionMs = positionMs,
            nextIndex = nextIdx,
            playbackSpeed = speed,
        )
        if (!canStart || nextIdx == null) return
        val nextSong = queueManager.queue.getOrNull(nextIdx) ?: return
        val standby = standbyPlayer ?: return
        val wallRemainingMs = ((durationMs - positionMs) / speed).toLong().coerceAtLeast(500L)
        val fadeMs = (fadeSec * 1000L).coerceAtMost((wallRemainingMs - 150L).coerceAtLeast(500L))
        startDualPlayerCrossfade(standby, nextIdx, nextSong, fadeMs)
    }

    private suspend fun awaitStandbyReady(standby: ExoPlayer, timeoutMs: Long): Boolean {
        if (standby.playerError != null) return false
        if (standby.playbackState == Player.STATE_READY) return true
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val listener = object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        when (playbackState) {
                            Player.STATE_READY -> {
                                standby.removeListener(this)
                                if (cont.isActive) cont.resume(true)
                            }
                            Player.STATE_IDLE, Player.STATE_ENDED -> {
                                standby.removeListener(this)
                                if (cont.isActive) cont.resume(false)
                            }
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        Log.w(TAG, "Standby crossfade prepare error: ${error.errorCodeName}", error)
                        standby.removeListener(this)
                        if (cont.isActive) cont.resume(false)
                    }
                }
                standby.addListener(listener)
                cont.invokeOnCancellation { standby.removeListener(listener) }
                // Re-check immediately after registering to avoid missing a synchronous transition.
                if (standby.playerError != null) {
                    standby.removeListener(listener)
                    if (cont.isActive) cont.resume(false)
                } else if (standby.playbackState == Player.STATE_READY) {
                    standby.removeListener(listener)
                    if (cont.isActive) cont.resume(true)
                }
            }
        } ?: false
    }

    private fun detachStandbyListener(player: ExoPlayer? = standbyPlayer) {
        activeStandbyListener?.let { listener ->
            player?.removeListener(listener)
        }
        activeStandbyListener = null
    }

    private fun applyTrackLoudnessGain(
        processor: EqualizerProcessor?,
        videoId: String?,
        snap: Boolean,
    ) {
        if (processor == null) return
        val loudnessDb = videoId?.let { id ->
            resolvedMetadata[id]?.loudnessDb ?: container.streamResolver.peekCached(id)?.loudnessDb
        }
        processor.setLoudnessGain(
            gain = LoudnessNormalizer.linearGainFor(loudnessDb),
            snap = snap,
        )
    }

    private fun isStandbyReadyForSwap(player: ExoPlayer? = standbyPlayer): Boolean =
        player != null &&
            player.mediaItemCount > 0 &&
            player.playbackState == Player.STATE_READY &&
            player.playerError == null

    private fun startDualPlayerCrossfade(
        standby: ExoPlayer,
        nextIdx: Int,
        nextSong: Song,
        fadeDurationMs: Long,
    ) {
        crossfadeStateMachine.beginArming(nextIdx)
        standbyEqProcessor?.seedFrom(activeEqProcessor)
        standbyEqProcessor?.setBlendHeadroomTrim(1f)
        detachStandbyListener(standby)
        standby.volume = 0f

        crossfadeJob?.cancel()
        crossfadeJob = serviceScope.launch {
            if (!container.audioCacheProvider.isDownloadCompleted(nextSong.videoId) &&
                container.streamResolver.peekCached(nextSong.videoId) == null
            ) {
                val prefetched = withContext(Dispatchers.IO) {
                    container.streamResolver.resolve(nextSong.videoId)
                }
                if (!isActive || prefetched.isFailure) {
                    prefetched.exceptionOrNull()?.let { err ->
                        Log.w(TAG, "Crossfade prefetch failed for ${nextSong.videoId}: ${err.message}")
                    }
                    cancelCrossfade()
                    return@launch
                }
                prefetched.getOrNull()?.let { resolvedMetadata[nextSong.videoId] = it }
            }

            applyTrackLoudnessGain(standbyEqProcessor, nextSong.videoId, snap = true)
            standby.setMediaItem(nextSong.toMediaItem())
            standby.prepare()
            standby.playWhenReady = true

            val ready = awaitStandbyReady(standby, timeoutMs = 2_500L)
            if (!isActive || !ready || !isStandbyReadyForSwap(standby)) {
                cancelCrossfade()
                return@launch
            }
            if (!crossfadeStateMachine.markReadyAndBeginFade(nextIdx)) {
                cancelCrossfade()
                return@launch
            }

            // Observe standby failures/stops immediately via Player.Listener throughout the fade ramp.
            val fadeGuardListener = object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    Log.w(TAG, "Standby crossfade mid-fade error: ${error.errorCodeName}", error)
                    cancelCrossfade()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                        if (crossfadeStateMachine.status.phase == CrossfadePhase.FADING) {
                            cancelCrossfade()
                        }
                    }
                }
            }
            activeStandbyListener = fadeGuardListener
            standby.addListener(fadeGuardListener)

            // Recompute remaining wall time after standby finishes buffering so the swap completes
            // before activePlayer reaches EOF.
            val speed = _uiState.value.playbackSpeed.coerceAtLeast(0.5f)
            val remainingNowMs = if (activePlayer.duration > 0L) {
                ((activePlayer.duration - activePlayer.currentPosition).coerceAtLeast(0L) / speed).toLong()
            } else {
                fadeDurationMs
            }
            val effectiveFadeMs = fadeDurationMs
                .coerceAtMost((remainingNowMs - 150L).coerceAtLeast(400L))
                .coerceAtLeast(400L)

            val startAt = SystemClock.elapsedRealtime()
            while (isActive && crossfadeStateMachine.status.phase == CrossfadePhase.FADING) {
                val elapsed = SystemClock.elapsedRealtime() - startAt
                val progress = (elapsed.toFloat() / effectiveFadeMs).coerceIn(0f, 1f)
                val completed = crossfadeStateMachine.advance(progress)
                val st = crossfadeStateMachine.status
                activePlayer.volume = st.outgoingGain
                standby.volume = st.incomingGain
                activeEqProcessor.setBlendHeadroomTrim(st.headroomTrim)
                standbyEqProcessor?.setBlendHeadroomTrim(st.headroomTrim)

                if (completed) {
                    completeCrossfadeSwap(nextIdx)
                    break
                }
                delay(40L)
            }
        }
    }

    private fun completeCrossfadeSwap(nextIdx: Int) {
        val incoming = standbyPlayer
        if (!isStandbyReadyForSwap(incoming)) {
            cancelCrossfade()
            return
        }
        val readyIncoming = incoming ?: return
        if (!crossfadeStateMachine.tryClaimSwap(nextIdx)) return
        val outgoing = activePlayer

        detachStandbyListener(readyIncoming)
        recordCompletedListeningSession()

        detachPlayerListeners(outgoing)
        outgoing.setAudioAttributes(mediaAudioAttributes, /* handleAudioFocus = */ false)
        outgoing.setHandleAudioBecomingNoisy(false)
        outgoing.stop()
        outgoing.clearMediaItems()
        outgoing.volume = 1f

        readyIncoming.volume = 1f
        readyIncoming.setAudioAttributes(mediaAudioAttributes, /* handleAudioFocus = */ true)
        readyIncoming.setHandleAudioBecomingNoisy(true)
        attachPlayerListeners(readyIncoming)

        activePlayer = readyIncoming
        standbyPlayer = outgoing
        val previousActiveEq = activeEqProcessor
        standbyEqProcessor?.let { incomingEq ->
            activeEqProcessor = incomingEq
            standbyEqProcessor = previousActiveEq
        }
        activeEqProcessor.setBlendHeadroomTrim(1f)
        standbyEqProcessor?.setBlendHeadroomTrim(1f)

        mediaSession?.player = createSessionForwardingPlayer(activePlayer)
        preferredAudioDeviceId?.let { devId -> setPreferredAudioDevice(devId) }

        queueManager.selectIndex(nextIdx)
        queueManager.consumePlayedUserQueue()
        autoplayJob?.cancel()
        autoplayJob = null
        container.autoplayController.clearSeed()
        accumulatedPlayMs = 0L
        playSegmentStartMs = if (activePlayer.isPlaying) System.currentTimeMillis() else 0L
        lastRetriedVideoId = null
        retryCountForCurrent = 0
        consecutiveAutoSkips = 0
        crossfadeStateMachine.resetAfterSwap()
        syncUpcomingTimelineItems()
        queueManager.currentSong?.let { song ->
            container.autoplayController.recordPlayed(song)
            applyTrackLoudnessGain(activeEqProcessor, song.videoId, snap = false)
            updateNerdStatsBase(song.videoId)
            if (activePlayer.isPlaying) {
                ensureActiveHistorySessionStarted(song)
                container.playbackTracker.onPlaying(song.videoId)
            }
        }
        autoplayAheadSeen = queueManager.upcomingAutoplayCount
        syncUiState()
        prefetchNextTrack()
        maybeFetchAutoplay()
        scheduleSaveLastPlayed(immediate = true)
    }

    private fun cancelCrossfade() {
        crossfadeJob?.cancel()
        crossfadeJob = null
        crossfadeStateMachine.cancel()
        detachStandbyListener()
        activePlayer.volume = 1f
        activeEqProcessor.setBlendHeadroomTrim(1f)
        standbyEqProcessor?.setBlendHeadroomTrim(1f)
        standbyPlayer?.let {
            it.setAudioAttributes(mediaAudioAttributes, /* handleAudioFocus = */ false)
            it.setHandleAudioBecomingNoisy(false)
            it.stop()
            it.clearMediaItems()
            it.volume = 1f
        }
    }

    /**
     * BitChord-exact AutoPlay top-up loader:
     * - Maintains up to [QueueBuilder.MAX_QUEUED_AUTOPLAY] AutoPlay tracks ahead of the current track.
     * - Strictly disabled while [RepeatMode.ALL] is active (stashed tracks return when the loop ends).
     * - Retries on empty radio responses when stuck at the end of the queue and falls back to earlier
     *   seeds on a bounded watchdog only while playing at the end of the queue.
     */
    private fun maybeFetchAutoplay(playWhenLoaded: Boolean = false) {
        if (!_uiState.value.autoplayEnabled || queueManager.repeatMode == RepeatMode.ALL) return
        val current = queueManager.currentSong ?: return
        container.autoplayController.recordPlayed(current)

        val queuedAutoplay = queueManager.upcomingAutoplayCount
        val needed = QueueBuilder.MAX_QUEUED_AUTOPLAY - queuedAutoplay
        if (needed <= 0 && !playWhenLoaded) return
        if (!playWhenLoaded && container.autoplayController.currentSeedVideoId() == current.videoId) return

        container.autoplayController.markSeedLoading(current.videoId)
        autoplayJob?.cancel()
        autoplayJob = serviceScope.launch {
            var remaining = needed.coerceAtLeast(if (playWhenLoaded) QueueBuilder.MAX_QUEUED_AUTOPLAY else 0)
            var emptyRefreshesRemaining = MAX_AUTOPLAY_EMPTY_REFRESHES
            var seedBack = 0
            while (isActive) {
                if (!_uiState.value.autoplayEnabled ||
                    queueManager.repeatMode == RepeatMode.ALL ||
                    queueManager.currentSong?.videoId != current.videoId
                ) {
                    return@launch
                }
                val queueSnapshot = queueManager.queue
                val curIdx = queueManager.currentIndex
                val seedSong = if (seedBack == 0) {
                    current
                } else {
                    queueSnapshot.getOrNull(curIdx - seedBack) ?: current
                }
                val fetched = withContext(Dispatchers.IO) {
                    runCatching {
                        container.autoplayController.fetchNextSuggestions(
                            seed = seedSong,
                            existingQueue = queueSnapshot,
                            limit = remaining,
                        )
                    }.getOrDefault(emptyList())
                }
                if (!_uiState.value.autoplayEnabled ||
                    queueManager.repeatMode == RepeatMode.ALL ||
                    queueManager.currentSong?.videoId != current.videoId
                ) {
                    return@launch
                }
                if (fetched.isNotEmpty()) {
                    val wasAtEnd = queueManager.currentIndex == queueManager.queue.lastIndex
                    val added = queueManager.appendAutoplaySongs(fetched)
                    if (added.isNotEmpty()) {
                        container.autoplayController.recordSuggested(added.map { it.song })
                        autoplayAheadSeen = queueManager.upcomingAutoplayCount
                        if (playWhenLoaded && wasAtEnd && queueManager.currentIndex + 1 < queueManager.queue.size) {
                            queueManager.selectIndex(queueManager.currentIndex + 1)
                            queueManager.currentSong?.let { container.autoplayController.recordPlayed(it) }
                            loadCurrentFromQueue(autoPlay = true)
                        } else {
                            syncUpcomingTimelineItems()
                            prefetchNextTrack()
                        }
                        syncUiState()
                        scheduleSaveLastPlayed()
                    }
                    return@launch
                }

                // Empty/failed response while at the very end of the queue: retry once quickly,
                // then walk back to earlier seeds on a bounded watchdog while actively playing.
                val at = queueManager.currentIndex
                if (at < 0 || at != queueManager.queue.lastIndex) return@launch
                if (emptyRefreshesRemaining-- > 0) {
                    delay(AUTOPLAY_EMPTY_REFRESH_DELAY_MS)
                } else {
                    delay(AUTOPLAY_WATCHDOG_MS)
                    while (isActive && !activePlayer.playWhenReady) {
                        delay(AUTOPLAY_WATCHDOG_MS)
                    }
                    seedBack = if (at - (seedBack + 1) >= 0) seedBack + 1 else 0
                }
                remaining = QueueBuilder.MAX_QUEUED_AUTOPLAY
            }
        }
    }

    /** Re-arms AutoPlay when a queue edit empties or shrinks its AutoPlay tail. */
    private fun refreshAutoplayIfQueueEmpty() {
        val aheadNow = queueManager.upcomingAutoplayCount
        val tailShrank = aheadNow < autoplayAheadSeen
        autoplayAheadSeen = aheadNow
        val enabled = _uiState.value.autoplayEnabled
        val repeatAll = queueManager.repeatMode == RepeatMode.ALL
        val loadInProgress = autoplayJob?.isActive == true
        val needsEmptyRefresh = QueueBuilder.autoplayQueueNeedsRefresh(
            enabled = enabled,
            repeatAll = repeatAll,
            currentIndex = queueManager.currentIndex,
            itemCount = queueManager.queue.size,
            loadInProgress = loadInProgress,
        )
        val needsShrinkTopUp = tailShrank &&
            aheadNow < QueueBuilder.MAX_QUEUED_AUTOPLAY &&
            enabled &&
            !repeatAll &&
            !loadInProgress
        if (!needsEmptyRefresh && !needsShrinkTopUp) return
        autoplayJob = null
        container.autoplayController.clearSeed()
        maybeFetchAutoplay()
    }

    private fun scheduleSaveLastPlayed(immediate: Boolean = false) {
        saveLastPlayedJob?.cancel()
        if (immediate) {
            val snapshot = buildLastPlayedSnapshot() ?: return
            serviceScope.launch(Dispatchers.IO) {
                container.lastPlayedStore.save(snapshot)
            }
            return
        }
        saveLastPlayedJob = serviceScope.launch {
            delay(1_500L)
            val snapshot = buildLastPlayedSnapshot() ?: return@launch
            launch(Dispatchers.IO) {
                container.lastPlayedStore.save(snapshot)
            }
        }
    }

    private fun persistLastPlayedNow() {
        val snapshot = buildLastPlayedSnapshot() ?: return
        container.appScope.launch {
            container.lastPlayedStore.save(snapshot)
        }
    }

    private fun buildLastPlayedSnapshot(): LastPlayedSnapshot? {
        val items = queueManager.items
        val idx = queueManager.currentIndex
        if (items.isEmpty() || idx !in items.indices) return null
        val position = if (activePlayer.playbackState == Player.STATE_IDLE) {
            pendingResumePositionMs
        } else {
            activePlayer.currentPosition.coerceAtLeast(0L)
        }
        return LastPlayedSnapshot(
            queue = items.map { it.song },
            queueTiers = items.map { it.tier },
            queueEntryIds = items.map { it.entryId },
            currentIndex = idx,
            positionMs = position,
            shuffleEnabled = queueManager.shuffleEnabled,
            repeatMode = queueManager.repeatMode,
            savedAtMs = System.currentTimeMillis(),
        )
    }

    private fun flushPlaySegment() {
        if (playSegmentStartMs > 0L) {
            accumulatedPlayMs += (System.currentTimeMillis() - playSegmentStartMs).coerceAtLeast(0L)
            playSegmentStartMs = 0L
        }
    }

    private fun currentSessionListenedMs(): Long {
        val liveSegment = if (playSegmentStartMs > 0L) {
            (System.currentTimeMillis() - playSegmentStartMs).coerceAtLeast(0L)
        } else {
            0L
        }
        return accumulatedPlayMs + liveSegment
    }

    private fun ensureActiveHistorySessionStarted(song: Song) {
        if (activeHistorySessionToken != 0L && activeHistorySong?.videoId == song.videoId) return
        val token = nextHistorySessionToken++
        activeHistorySessionToken = token
        activeHistorySong = song
        lastHistoryCheckpointMs = 0L
        val resumeExisting = pendingResumeHistoryContinuation
        pendingResumeHistoryContinuation = false
        container.onTrackSessionStarted(token, song, resumeExisting = resumeExisting)
    }

    private fun checkpointActiveHistorySession() {
        val token = activeHistorySessionToken
        val song = activeHistorySong ?: queueManager.currentSong ?: return
        if (token == 0L) return
        val totalMs = currentSessionListenedMs()
        if (totalMs <= lastHistoryCheckpointMs) return
        lastHistoryCheckpointMs = totalMs
        container.onTrackSessionProgress(token, song, totalMs, finalize = false)
    }

    private fun recordCompletedListeningSession() {
        flushPlaySegment()
        val song = activeHistorySong ?: queueManager.currentSong ?: return
        val listenedMs = accumulatedPlayMs
        val token = activeHistorySessionToken
        accumulatedPlayMs = 0L
        activeHistorySessionToken = 0L
        activeHistorySong = null
        lastHistoryCheckpointMs = 0L
        container.playbackTracker.onTrackEnded(
            (activePlayer.currentPosition.takeIf { it > 0L } ?: listenedMs) / 1_000L,
        )
        if (token != 0L) {
            container.onTrackSessionProgress(token, song, listenedMs, finalize = true)
        } else if (listenedMs >= 5_000L) {
            container.onTrackPlayed(song, listenedMs)
        }
    }

    private fun updateNerdStatsBase(videoId: String) {
        val stream = resolvedMetadata[videoId]
        val mode = when {
            container.audioCacheProvider.isDownloadCompleted(videoId) -> PlaybackSourceMode.OFFLINE
            container.audioCacheProvider.isStreamCached(videoId) -> PlaybackSourceMode.CACHED
            else -> PlaybackSourceMode.STREAMING
        }
        _uiState.update {
            it.copy(
                nerdStats = NerdStats(
                    videoId = videoId,
                    mimeType = stream?.mimeType.orEmpty(),
                    codecs = stream?.codecs.orEmpty(),
                    bitrateKbps = stream?.bitrateKbps ?: 0,
                    sampleRateHz = stream?.sampleRateHz ?: 0,
                    channelCount = stream?.channelCount ?: 2,
                    loudnessDb = stream?.loudnessDb,
                    sourceClient = stream?.sourceClient.orEmpty().ifBlank { if (mode == PlaybackSourceMode.OFFLINE) "Offline" else "YouTube" },
                    sourceMode = mode,
                ),
            )
        }
    }

    private fun updateNerdStatsFromFormat(format: Format) {
        val song = queueManager.currentSong ?: return
        val resolved = resolvedMetadata[song.videoId]
        val mode = when {
            container.audioCacheProvider.isDownloadCompleted(song.videoId) -> PlaybackSourceMode.OFFLINE
            container.audioCacheProvider.isStreamCached(song.videoId) -> PlaybackSourceMode.CACHED
            else -> PlaybackSourceMode.STREAMING
        }
        _uiState.update { state ->
            state.copy(
                nerdStats = state.nerdStats.copy(
                    videoId = song.videoId,
                    mimeType = format.sampleMimeType ?: format.containerMimeType ?: resolved?.mimeType ?: state.nerdStats.mimeType,
                    codecs = format.codecs ?: resolved?.codecs ?: state.nerdStats.codecs,
                    bitrateKbps = (format.bitrate.takeIf { it > 0 }?.div(1000)) ?: resolved?.bitrateKbps ?: state.nerdStats.bitrateKbps,
                    sampleRateHz = format.sampleRate.takeIf { it > 0 } ?: state.nerdStats.sampleRateHz,
                    channelCount = format.channelCount.takeIf { it > 0 } ?: state.nerdStats.channelCount,
                    loudnessDb = resolved?.loudnessDb ?: state.nerdStats.loudnessDb,
                    sourceClient = resolved?.sourceClient?.takeIf { it.isNotBlank() } ?: state.nerdStats.sourceClient,
                    sourceMode = mode,
                ),
            )
        }
    }

    private fun broadcastAudioEffectSession(action: String, sessionId: Int) {
        if (sessionId <= 0) return
        runCatching {
            sendBroadcast(
                Intent(action).apply {
                    putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                    putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
                    putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
                },
            )
        }
    }

    private fun syncUiState() {
        val resolvedSessionId = activePlayer.audioSessionId
            .takeIf { id -> id != C.AUDIO_SESSION_ID_UNSET && id > 0 }
            ?: sharedAudioSessionId.takeIf { id -> id > 0 }
            ?: 0
        _uiState.update {
            it.copy(
                currentSong = queueManager.currentSong,
                queue = queueManager.queue,
                queueItems = queueManager.items,
                currentIndex = queueManager.currentIndex,
                isPlaying = activePlayer.isPlaying,
                isBuffering = isResolvingCurrent || activePlayer.playbackState == Player.STATE_BUFFERING,
                shuffleEnabled = queueManager.shuffleEnabled,
                repeatMode = queueManager.repeatMode,
                audioSessionId = resolvedSessionId,
                playbackSourceLabel = currentSourceLabel,
                playbackSourceBrowseId = currentSourceBrowseId,
                preferredAudioDeviceId = preferredAudioDeviceId,
            )
        }
        tickerWakeSignal.value++
        refreshNotificationCustomLayout()
    }

    private fun transportSlotReservations(): Bundle = Bundle().apply {
        putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_PREV, true)
        putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_NEXT, true)
    }

    private fun createSessionActivity(): PendingIntent {
        // ACTION_MAIN + CATEGORY_LAUNCHER + NEW_TASK ensures OEM media chips (Samsung One UI Now Bar,
        // ColorOS Live Alerts, Xiaomi HyperIsland) always recognize and resume the app's singleTask,
        // while EXTRA_OPEN_PLAYER opens the full Now Playing sheet cleanly.
        val launchIntent = Intent(this, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(PlayerDeepLink.EXTRA_OPEN_PLAYER, true)
        return PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun observeLikedSongs() {
        serviceScope.launch {
            container.libraryRepository.likedIds.collect { ids ->
                cachedLikedIds = ids
                refreshNotificationCustomLayout()
            }
        }
    }

    private fun toggleCurrentSongFavorite() {
        val song = queueManager.currentSong ?: return
        serviceScope.launch {
            runCatching { container.libraryRepository.toggleLike(song) }
                .onFailure { Log.w(TAG, "Notification favorite toggle failed: ${it.message}") }
        }
    }

    private fun refreshNotificationCustomLayout(force: Boolean = false) {
        val session = mediaSession ?: return
        val currentSong = queueManager.currentSong
        val hasCurrentSong = currentSong != null
        val liked = currentSong != null && currentSong.videoId in cachedLikedIds
        val shuffleEnabled = queueManager.shuffleEnabled
        val key = Triple(hasCurrentSong, liked, shuffleEnabled)
        if (!force && key == lastNotificationLayoutKey) return
        lastNotificationLayoutKey = key

        val buttons = buildMediaNotificationButtons(
            hasCurrentSong = hasCurrentSong,
            liked = liked,
            shuffleEnabled = shuffleEnabled,
            favoriteLabel = getString(R.string.notification_action_favorite),
            shuffleOnLabel = getString(R.string.notification_action_shuffle_on),
            shuffleOffLabel = getString(R.string.notification_action_shuffle_off),
        )
        session.setCustomLayout(buttons)
        // Per-controller update republishes platform MediaSession state immediately for OEM islands/Now Bar.
        session.getMediaNotificationControllerInfo()?.let { session.setCustomLayout(it, buttons) }
    }

    private fun Song.toMediaItem(): MediaItem = MediaItem.Builder()
        .setMediaId(videoId)
        .setUri("$MUSICA_SCHEME://track/$videoId")
        .setCustomCacheKey(videoId)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artistText)
                .setAlbumTitle(album?.name)
                .setArtworkUri(artworkAt(544)?.let(Uri::parse))
                .build(),
        )
        .build()

    companion object {
        private const val TAG = "MusicaPlayback"
        private const val PLAYBACK_NOTIFICATION_CHANNEL_ID = "musica_playback_channel"
        private const val MAX_RETRIES_PER_TRACK = 1
        private const val MAX_CONSECUTIVE_AUTO_SKIPS = 3
        private const val SLEEP_FADE_DURATION_MS = 3_000L
        private const val UPCOMING_TIMELINE_COUNT = 25
        private const val PREFETCH_AHEAD_COUNT = 3
        private const val TIMELINE_TOP_UP_THRESHOLD = 5
        private const val MAX_PAST_TIMELINE_ITEMS = 3
        private const val HISTORY_CHECKPOINT_INTERVAL_MS = 5_000L
        private const val IMMINENT_TRANSITION_WINDOW_MS = 5_000L
        private const val AUTOPLAY_EMPTY_REFRESH_DELAY_MS = 2_000L
        private const val MAX_AUTOPLAY_EMPTY_REFRESHES = 1
        private const val AUTOPLAY_WATCHDOG_MS = 15_000L
        const val MUSICA_SCHEME = "musica"

        @Volatile
        internal var instance: MusicaPlaybackService? = null

        @Volatile
        private var pendingRestoredSnapshot: LastPlayedSnapshot? = null

        private val _uiState = MutableStateFlow(PlayerUiState())
        val stateFlow: StateFlow<PlayerUiState> = _uiState.asStateFlow()

        private val _progress = MutableStateFlow(PlaybackProgress())
        val progressFlow: StateFlow<PlaybackProgress> = _progress.asStateFlow()

        /**
         * Seeds UI state with the last persisted playback session in PAUSED state on cold start.
         * Never starts ExoPlayer or triggers network fetches until the user explicitly taps Play.
         */
        fun seedRestoredSnapshot(snapshot: LastPlayedSnapshot) {
            val song = snapshot.currentSong ?: return
            if (_uiState.value.currentSong != null || instance != null) return
            pendingRestoredSnapshot = snapshot
            _uiState.update { state ->
                if (state.currentSong != null) return@update state
                val validTiers = snapshot.queueTiers.size == snapshot.queue.size
                val validIds = snapshot.queueEntryIds.size == snapshot.queue.size
                val items = snapshot.queue.mapIndexed { idx, s ->
                    QueueItem(
                        song = s,
                        tier = if (validTiers) snapshot.queueTiers[idx] else com.music.musica.core.model.QueueTier.CONTEXT,
                        entryId = if (validIds && snapshot.queueEntryIds[idx].isNotBlank()) {
                            snapshot.queueEntryIds[idx]
                        } else {
                            "restored_${s.videoId}_$idx"
                        },
                    )
                }
                state.copy(
                    currentSong = song,
                    queue = snapshot.queue,
                    queueItems = items,
                    currentIndex = snapshot.currentIndex,
                    isPlaying = false,
                    isBuffering = false,
                    shuffleEnabled = snapshot.shuffleEnabled,
                    repeatMode = snapshot.repeatMode,
                )
            }
            _progress.value = PlaybackProgress(
                positionMs = snapshot.positionMs.coerceAtLeast(0L),
                durationMs = song.durationMs,
                bufferedMs = 0L,
            )
        }

        private fun consumePendingSnapshot(): LastPlayedSnapshot? {
            val snapshot = pendingRestoredSnapshot
            pendingRestoredSnapshot = null
            return snapshot
        }

        internal fun clearErrorState() {
            _uiState.update { it.copy(errorMessage = null) }
        }

        internal fun updateSleepTimerState(remainingMs: Long?, afterTrack: Boolean) {
            _uiState.update { it.copy(sleepTimerRemainingMs = remainingMs, sleepAfterTrack = afterTrack) }
        }

        internal data class NotificationButtonSpec(
            val media3Icon: Int,
            val customIconResId: Int,
            val action: String,
            val displayName: String,
        )

        internal fun mediaNotificationButtonSpecs(
            hasCurrentSong: Boolean,
            liked: Boolean,
            shuffleEnabled: Boolean,
            favoriteLabel: String,
            shuffleOnLabel: String,
            shuffleOffLabel: String,
        ): List<NotificationButtonSpec> {
            val favorite = if (!hasCurrentSong) {
                null
            } else {
                NotificationButtonSpec(
                    media3Icon = if (liked) CommandButton.ICON_STAR_FILLED else CommandButton.ICON_STAR_UNFILLED,
                    customIconResId = if (liked) R.drawable.ic_notification_star_filled else R.drawable.ic_notification_star,
                    action = MusicaSessionCommands.CMD_TOGGLE_FAVORITE,
                    displayName = favoriteLabel,
                )
            }
            val shuffle = NotificationButtonSpec(
                media3Icon = if (shuffleEnabled) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF,
                customIconResId = if (shuffleEnabled) R.drawable.ic_notification_shuffle else R.drawable.ic_notification_shuffle_off,
                action = MusicaSessionCommands.CMD_TOGGLE_SHUFFLE,
                displayName = if (shuffleEnabled) shuffleOffLabel else shuffleOnLabel,
            )
            return listOfNotNull(favorite, shuffle)
        }

        internal fun buildMediaNotificationButtons(
            hasCurrentSong: Boolean,
            liked: Boolean,
            shuffleEnabled: Boolean,
            favoriteLabel: String,
            shuffleOnLabel: String,
            shuffleOffLabel: String,
        ): List<CommandButton> = mediaNotificationButtonSpecs(
            hasCurrentSong = hasCurrentSong,
            liked = liked,
            shuffleEnabled = shuffleEnabled,
            favoriteLabel = favoriteLabel,
            shuffleOnLabel = shuffleOnLabel,
            shuffleOffLabel = shuffleOffLabel,
        ).map { spec ->
            CommandButton.Builder(spec.media3Icon)
                .setCustomIconResId(spec.customIconResId)
                .setSessionCommand(SessionCommand(spec.action, Bundle.EMPTY))
                .setDisplayName(spec.displayName)
                .build()
        }
    }
}
