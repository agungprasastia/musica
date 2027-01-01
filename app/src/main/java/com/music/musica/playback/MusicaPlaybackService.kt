package com.music.musica.playback

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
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
import androidx.media3.common.Timeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionError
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
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Collections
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
    private lateinit var stableSessionPlayer: StableSessionPlayer
    private var activeStandbyListener: Player.Listener? = null
    private var mediaSession: MediaSession? = null

    private val queueManager = QueueManager()
    private val crossfadeStateMachine = CrossfadeStateMachine()
    private val resolvedMetadata: MutableMap<String, ResolvedStream> = Collections.synchronizedMap(
        object : LinkedHashMap<String, ResolvedStream>(MAX_RESOLVED_METADATA_ENTRIES, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ResolvedStream>?): Boolean =
                size > MAX_RESOLVED_METADATA_ENTRIES
        },
    )

    private var positionJob: Job? = null
    private var crossfadeJob: Job? = null
    private var autoplayJob: Job? = null
    private var retryJob: Job? = null
    private var resolveJob: Job? = null
    private var sleepFadeJob: Job? = null
    private var prefetchJob: Job? = null
    private var saveLastPlayedJob: Job? = null
    private var isResolvingCurrent: Boolean = false
    private var resolveGeneration: Long = 0L
    private var pendingResolveAutoPlay: Boolean = false
    private var pendingResolveResumeMs: Long = 0L

    // Accurate listening-time tracker (monotonic elapsedRealtime, immune to wall-clock jumps)
    private var accumulatedPlayMs: Long = 0L
    private var playSegmentStartMs: Long = 0L
    private var lastSampledPositionMs: Long = 0L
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
    private var resumptionFallbackForegroundActive: Boolean = false
    private var suppressNextFallbackPlay: Boolean = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private var seekGeneration: Int = 0
    private var sharedAudioSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var lastBroadcastAudioSessionId: Int = 0
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private val tickerWakeSignal = MutableStateFlow(0)

    // Tracks the sleepAfterTrack value already applied to ExoPlayer's timeline
    private var appliedSleepAfterTrack: Boolean = false

    // Prevents retrying a failing crossfade target every 250ms until EOF
    private var failedCrossfadeTargetKey: String? = null

    // Tracks last applied playback/DSP settings to avoid redundant work in observeSettings()
    private data class EqSettingsKey(
        val enabled: Boolean,
        val mode: EqualizerMode,
        val toneX: Int,
        val toneY: Int,
        val focused: Boolean,
        val bands: List<Float>,
        val balance: Float,
    )
    private var lastAppliedPlaybackSpeed: Float? = null
    private var lastAppliedSkipSilence: Boolean? = null
    private var lastAppliedEqKey: EqSettingsKey? = null

    // Tracks AutoPlay preference transitions and upcoming AutoPlay count for tail-shrink top-ups
    private var lastObservedAutoplayEnabled: Boolean? = null
    private var pendingAutoplayOverride: Boolean? = null
    private var autoplayAheadSeen: Int = 0

    // Origin metadata ("Playing from ...") and preferred ExoPlayer audio output device
    private var currentSourceLabel: String? = null
    private var currentSourceBrowseId: String? = null
    private var preferredAudioDeviceId: Int? = null

    // Tracks the last videoId whose stream resolution or load threw so onPlayerError does not blame currentSong
    @Volatile
    private var lastResolveFailedVideoId: String? = null

    @Volatile
    private var lastResolveFailedAtElapsedMs: Long = 0L

    @Volatile
    private var lastLoadErrorVideoId: String? = null

    @Volatile
    private var lastLoadErrorAtElapsedMs: Long = 0L

    private var cachedLikedIds: Set<String> = emptySet()
    private var cachedDownloadedIds: Set<String> = emptySet()
    private var lastNotificationLayoutKey: Triple<Boolean, Boolean, Boolean>? = null

    private val container by lazy { (application as MusicaApplication).container }

    private val mediaAudioAttributes = AudioAttributes.Builder()
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .setUsage(C.USAGE_MEDIA)
        .build()

    private val sessionCallback = object : MediaSession.Callback {
        private fun isControllerSystemApp(controllerPackage: String): Boolean {
            if (controllerPackage.isBlank()) return false
            val flags = runCatching {
                packageManager.getApplicationInfo(controllerPackage, 0).flags
            }.getOrNull() ?: return false
            return (flags and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or
                android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
        }

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            // Do NOT call super.onConnect() in Media3 1.11+: its deprecated sentinel returns
            // Player.Commands.EMPTY, stripping Play/Pause/Skip/Seek and preventing Media3's
            // MediaNotificationController from posting a foreground media notification.
            val access = evaluateControllerAccess(
                controllerPackage = controller.packageName,
                ownPackage = packageName,
                isMediaNotificationController = session.isMediaNotificationController(controller),
                uid = controller.uid,
                ownUid = Process.myUid(),
                isTrusted = controller.isTrusted,
                isAutomotive = session.isAutomotiveController(controller),
                isAutoCompanion = session.isAutoCompanionController(controller),
                isPackageNameVerified = controller.isPackageNameVerified,
                isSystemApp = isControllerSystemApp(controller.packageName),
            )
            return when (access) {
                ControllerAccess.SELF -> {
                    val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                        .buildUpon()
                        .apply { MusicaSessionCommands.ALL_COMMANDS.forEach { add(it) } }
                        .build()
                    MediaSession.ConnectionResult.AcceptedResultBuilder()
                        .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
                        .setAvailableSessionCommands(sessionCommands)
                        .build()
                }
                ControllerAccess.NOTIFICATION,
                ControllerAccess.TRUSTED_SYSTEM,
                -> {
                    val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                        .buildUpon()
                        .apply { MusicaSessionCommands.NOTIFICATION_COMMANDS.forEach { add(it) } }
                        .build()
                    MediaSession.ConnectionResult.AcceptedResultBuilder()
                        .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
                        .setAvailableSessionCommands(sessionCommands)
                        .build()
                }
                ControllerAccess.REJECTED -> {
                    Log.w(TAG, "Rejected untrusted MediaSession controller: ${controller.packageName} (uid=${controller.uid})")
                    MediaSession.ConnectionResult.reject()
                }
            }
        }

        override fun onPostConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ) {
            val access = evaluateControllerAccess(
                controllerPackage = controller.packageName,
                ownPackage = packageName,
                isMediaNotificationController = session.isMediaNotificationController(controller),
                uid = controller.uid,
                ownUid = Process.myUid(),
                isTrusted = controller.isTrusted,
                isAutomotive = session.isAutomotiveController(controller),
                isAutoCompanion = session.isAutoCompanionController(controller),
                isPackageNameVerified = controller.isPackageNameVerified,
                isSystemApp = isControllerSystemApp(controller.packageName),
            )
            if (access == ControllerAccess.NOTIFICATION || access == ControllerAccess.TRUSTED_SYSTEM) {
                refreshNotificationCustomLayout(force = true, targetController = controller)
            }
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            val access = evaluateControllerAccess(
                controllerPackage = controller.packageName,
                ownPackage = packageName,
                isMediaNotificationController = session.isMediaNotificationController(controller),
                uid = controller.uid,
                ownUid = Process.myUid(),
                isTrusted = controller.isTrusted,
                isAutomotive = session.isAutomotiveController(controller),
                isAutoCompanion = session.isAutoCompanionController(controller),
                isPackageNameVerified = controller.isPackageNameVerified,
                isSystemApp = isControllerSystemApp(controller.packageName),
            )
            val action = customCommand.customAction
            val permitted = when (access) {
                ControllerAccess.SELF -> true
                ControllerAccess.NOTIFICATION,
                ControllerAccess.TRUSTED_SYSTEM,
                -> action in MusicaSessionCommands.NOTIFICATION_COMMAND_ACTIONS
                ControllerAccess.REJECTED -> false
            }
            if (!permitted) {
                Log.w(TAG, "Blocked unauthorized custom command '$action' from ${controller.packageName}")
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            }
            handleSessionCommand(action, args)
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = serviceScope.future {
            // Wait for AppContainer's off-Main KeystoreAuthStore load + pending account-clear replay
            // so signed-in cookies and pending-clear guards are settled before resuming playback.
            withTimeoutOrNull(1_500L) { container.startupReady.await() }
            if (withContext(Dispatchers.IO) { container.authStore.hasPendingAccountClear() }) {
                if (isForPlayback) {
                    abortResumptionForPlayback("Pending account clear blocks playback resumption")
                }
                return@future MediaSession.MediaItemsWithStartPosition(emptyList(), 0, 0L)
            }
            if (queueManager.queue.isEmpty()) {
                val pending = consumePendingSnapshot()
                if (pending != null) {
                    applyRestoredSnapshot(pending)
                } else {
                    val (loaded, pendingClearAfterLoad) = withContext(Dispatchers.IO) {
                        container.lastPlayedStore.load() to container.authStore.hasPendingAccountClear()
                    }
                    if (loaded != null && queueManager.queue.isEmpty() && !pendingClearAfterLoad) {
                        applyRestoredSnapshot(loaded)
                    }
                }
            }
            val song = queueManager.currentSong ?: run {
                if (isForPlayback) {
                    abortResumptionForPlayback("No saved track for playback resumption")
                }
                return@future MediaSession.MediaItemsWithStartPosition(emptyList(), 0, 0L)
            }
            val resumePos = if (isLoadedTrackCurrent() && activePlayer.playbackState != Player.STATE_IDLE) {
                activePlayer.currentPosition.coerceAtLeast(0L)
            } else {
                pendingResumePositionMs.coerceAtLeast(0L)
            }
            if (!isForPlayback) {
                // SystemUI Android 13+ metadata query: return restored item & position without
                // network fetches, side effects, or wiping pendingResumePositionMs.
                return@future MediaSession.MediaItemsWithStartPosition(
                    listOf(song.toMediaItem()),
                    0,
                    resumePos,
                )
            }
            val isLocal = withContext(Dispatchers.IO) {
                container.downloadRepository.awaitDownloadIndexReady()
                container.audioCacheProvider.isDownloadCompleted(song.videoId)
            }
            if (isLocal) {
                cachedDownloadedIds = cachedDownloadedIds + song.videoId
            } else if (!container.streamResolver.isCacheFresh(song.videoId)) {
                if (!container.networkMonitor.isOnline) {
                    abortResumptionForPlayback("Offline without local copy for resumption: ${song.videoId}")
                }
                val resolved = withTimeoutOrNull(RESUMPTION_RESOLVE_TIMEOUT_MS) {
                    withContext(Dispatchers.IO) { container.streamResolver.resolve(song.videoId) }
                }?.getOrNull()
                if (resolved != null) {
                    resolvedMetadata[song.videoId] = resolved
                } else {
                    Log.w(TAG, "Resumption stream prefetch timed out for ${song.videoId}; promoting fallback FGS and deferring resolve")
                    if (!isPlaybackOngoing() && !resumptionFallbackForegroundActive) {
                        promoteResumptionFallbackForeground()
                    }
                }
            }
            pendingResumePositionMs = 0L
            applyTrackLoudnessGain(activeEqProcessor, song.videoId, snap = true)
            applyExoRepeatMode()
            updateNerdStatsBase(song.videoId)
            prefetchNextTrack()
            maybeFetchAutoplay()
            MediaSession.MediaItemsWithStartPosition(
                buildTimelineWindowFromCurrent(),
                0,
                resumePos,
            )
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
            lastBroadcastAudioSessionId = sharedAudioSessionId
            broadcastAudioEffectSession(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION, sharedAudioSessionId)
        }
        attachPlayerListeners(activePlayer)

        if (am != null) {
            val cb = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                    if (preferredAudioDeviceId == null || addedDevices == null) return
                    val externalOutputAdded = addedDevices.any { dev ->
                        dev.isSink && isRemovableOutputDeviceType(dev.type)
                    }
                    if (externalOutputAdded) {
                        setPreferredAudioDevice(null)
                    }
                }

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

        stableSessionPlayer = StableSessionPlayer(createSessionForwardingPlayer(activePlayer))
        mediaSession = MediaSession.Builder(this, stableSessionPlayer)
            .setCallback(sessionCallback)
            .setSessionActivity(createSessionActivity())
            .setSessionExtras(transportSlotReservations())
            .build()
        refreshNotificationCustomLayout(force = true)

        synchronized(restoreLock) {
            instance = this
        }
        hydrateFromRestoredSnapshotIfNeeded()
        observeSleepTimer()
        observeSettings()
        observeLikedSongs()
        observeDownloadedIds()
        startPositionTicker()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onUpdateNotificationAsync(
        session: MediaSession,
        startInForegroundRequired: Boolean,
    ): ListenableFuture<Void?> {
        if (resumptionFallbackForegroundActive && isResolvingCurrent) {
            // Keep deferred fallback FGS alive while async cold-start resumption resolves the
            // track, preventing Media3's empty-timeline teardown from breaking Android 12+ FGS.
            return Futures.immediateVoidFuture()
        }
        val future = super.onUpdateNotificationAsync(session, startInForegroundRequired)
        if (resumptionFallbackForegroundActive) {
            future.addListener(
                {
                    if (resumptionFallbackForegroundActive && !isResolvingCurrent) {
                        resumptionFallbackForegroundActive = false
                        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                        runCatching { nm?.cancel(RESUMPTION_FALLBACK_NOTIFICATION_ID) }
                    }
                },
                ContextCompat.getMainExecutor(this),
            )
        }
        return future
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        checkpointActiveHistorySession()
        persistLastPlayedNow()
        val keepAlive = shouldKeepServiceAliveOnTaskRemoved(
            isPlaybackOngoing = isPlaybackOngoing(),
            isPlaying = activePlayer.isPlaying,
            playWhenReady = activePlayer.playWhenReady,
            playbackState = activePlayer.playbackState,
            playbackSuppressionReason = activePlayer.playbackSuppressionReason,
            mediaItemCount = activePlayer.mediaItemCount,
        )
        if (!keepAlive) {
            // Release Application-scoped MediaController binding first so Android can actually
            // destroy MusicaPlaybackService and reclaim ExoPlayer/MediaSession instances.
            container.playerController.disconnect()
            pauseAllPlayersAndStopSelf()
        }
    }

    private fun abortResumptionForPlayback(reason: String): Nothing {
        // Media3 MediaSessionImpl.onFailure() still dispatches Util.handlePlayButtonAction() ->
        // prepare()+play() synchronously on Main; suppress that single fallback dispatch so a
        // rejected/offline resumption never starts loadCurrentFromQueue() or auto-skips tracks.
        suppressNextFallbackPlay = true
        mainHandler.post { suppressNextFallbackPlay = false }
        stopResumptionServiceSafely()
        throw IllegalStateException(reason)
    }

    private fun promoteResumptionFallbackForeground() {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (nm != null &&
                nm.getNotificationChannel(PLAYBACK_NOTIFICATION_CHANNEL_ID) == null
            ) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        PLAYBACK_NOTIFICATION_CHANNEL_ID,
                        getString(R.string.playback_notification_channel),
                        NotificationManager.IMPORTANCE_LOW,
                    ),
                )
            }
            val notification = NotificationCompat.Builder(this, PLAYBACK_NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_musica)
                .setContentTitle(getString(R.string.app_name))
                .setSilent(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
                .build()
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }
            ServiceCompat.startForeground(this, RESUMPTION_FALLBACK_NOTIFICATION_ID, notification, fgsType)
            resumptionFallbackForegroundActive = true
        }
    }

    private fun clearResumptionFallbackForegroundIfIdle() {
        if (!resumptionFallbackForegroundActive) return
        resumptionFallbackForegroundActive = false
        if (!isPlaybackOngoing()) {
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        runCatching { nm?.cancel(RESUMPTION_FALLBACK_NOTIFICATION_ID) }
    }

    private fun stopResumptionServiceSafely() {
        if (!isPlaybackOngoing()) {
            // Satisfy startForegroundService() contract even if Media3 cannot post a media notification
            // on an empty/failed resumption future, then immediately demote/remove notification & stop
            // without calling pauseAllPlayersAndStopSelf() (which permanently disables Media3's FGS pause timeout).
            if (!resumptionFallbackForegroundActive) {
                promoteResumptionFallbackForeground()
            }
            resumptionFallbackForegroundActive = false
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            runCatching { stopSelf() }
        }
    }

    override fun onDestroy() {
        buildLastPlayedSnapshot()?.let { snapshot ->
            synchronized(restoreLock) {
                pendingRestoredSnapshot = snapshot
            }
        }
        persistLastPlayedNow()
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
        if (::stableSessionPlayer.isInitialized) {
            stableSessionPlayer.detach()
        }
        audioDeviceCallback?.let { cb ->
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            runCatching { am?.unregisterAudioDeviceCallback(cb) }
        }
        audioDeviceCallback = null
        // onDestroy can run before onCreate finished initializing the lateinit
        // players (e.g. createExoPlayer threw); never touch them unguarded here.
        val activeSessionId = if (::activePlayer.isInitialized) {
            activePlayer.audioSessionId.takeIf { it != C.AUDIO_SESSION_ID_UNSET && it > 0 }
        } else {
            null
        }
        val closingSessionId = lastBroadcastAudioSessionId.takeIf { it > 0 }
            ?: activeSessionId
            ?: sharedAudioSessionId.takeIf { it > 0 }
            ?: 0
        if (closingSessionId > 0) {
            broadcastAudioEffectSession(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION, closingSessionId)
            lastBroadcastAudioSessionId = 0
        }
        if (::activePlayer.isInitialized) {
            activePlayer.release()
        }
        standbyPlayer?.release()
        standbyPlayer = null
        serviceScope.cancel()
        isResolvingCurrent = false
        clearResumptionFallbackForegroundIfIdle()
        _uiState.update {
            it.copy(
                isPlaying = false,
                isBuffering = false,
                audioSessionId = 0,
            )
        }
        synchronized(restoreLock) {
            if (instance === this) instance = null
        }
        super.onDestroy()
    }

    private fun hydrateFromRestoredSnapshotIfNeeded() {
        serviceScope.launch(Dispatchers.IO) {
            withTimeoutOrNull(1_500L) { container.startupReady.await() }
            if (container.authStore.hasPendingAccountClear()) return@launch
            val pending = consumePendingSnapshot()
            val loaded = pending ?: container.lastPlayedStore.load() ?: return@launch
            if (container.authStore.hasPendingAccountClear()) return@launch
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
            canonicalIndices = restored.canonicalIndices,
            originalOrderKeys = restored.originalOrderKeys,
            playedFlags = restored.queuePlayedFlags,
        )
        if (lastObservedAutoplayEnabled == false && queueManager.upcomingAutoplayCount > 0) {
            queueManager.dropAutoplayTracks()
            queueManager.clearAutoplayStash()
        }
        autoplayAheadSeen = queueManager.upcomingAutoplayCount
        pendingResumePositionMs = restored.positionMs.coerceAtLeast(0L)
        val song = queueManager.currentSong
        if (song != null) {
            container.autoplayController.recordPlayed(song)
            _progress.value = PlaybackProgress(
                videoId = song.videoId,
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
            MusicaSessionCommands.CMD_CLEAR_PLAYBACK_QUEUE -> clearPlaybackQueue()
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

            MusicaSessionCommands.CMD_CLEAR_ERROR -> clearError()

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

    private fun onQueueSeededFromEmpty() {
        pendingResumePositionMs = 0L
        lastSampledPositionMs = 0L
        seekGeneration++
        val song = queueManager.currentSong
        _progress.value = PlaybackProgress(
            videoId = song?.videoId,
            positionMs = 0L,
            durationMs = song?.durationMs ?: 0L,
            bufferedMs = 0L,
            sampledAtNanos = System.nanoTime(),
            seekGeneration = seekGeneration,
        )
        song?.let {
            container.autoplayController.recordPlayed(it)
            updateNerdStatsBase(it.videoId)
        }
        autoplayAheadSeen = queueManager.upcomingAutoplayCount
        syncUpcomingTimelineItems()
        prefetchNextTrack()
    }

    fun playNext(song: Song) {
        failedCrossfadeTargetKey = null
        cancelCrossfade()
        val wasEmpty = queueManager.queue.isEmpty()
        queueManager.playNext(song)
        if (wasEmpty) {
            onQueueSeededFromEmpty()
        } else {
            syncUpcomingTimelineItems()
            prefetchNextTrack()
        }
        syncUiState()
        scheduleSaveLastPlayed()
    }

    fun playNextAll(songs: List<Song>) {
        if (songs.isEmpty()) return
        failedCrossfadeTargetKey = null
        cancelCrossfade()
        val wasEmpty = queueManager.queue.isEmpty()
        queueManager.playNextAll(songs)
        if (wasEmpty) {
            onQueueSeededFromEmpty()
        } else {
            syncUpcomingTimelineItems()
            prefetchNextTrack()
        }
        syncUiState()
        scheduleSaveLastPlayed()
    }

    fun addToQueue(song: Song) {
        failedCrossfadeTargetKey = null
        val wasEmpty = queueManager.queue.isEmpty()
        queueManager.addToQueue(song)
        cancelCrossfadeIfTargetDisplaced()
        if (wasEmpty) {
            onQueueSeededFromEmpty()
        } else {
            syncUpcomingTimelineItems()
            prefetchNextTrack()
        }
        syncUiState()
        scheduleSaveLastPlayed()
    }

    fun addAllToQueue(songs: List<Song>) {
        if (songs.isEmpty()) return
        failedCrossfadeTargetKey = null
        val wasEmpty = queueManager.queue.isEmpty()
        queueManager.addAllToQueue(songs)
        cancelCrossfadeIfTargetDisplaced()
        if (wasEmpty) {
            onQueueSeededFromEmpty()
        } else {
            syncUpcomingTimelineItems()
            prefetchNextTrack()
        }
        syncUiState()
        scheduleSaveLastPlayed()
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        failedCrossfadeTargetKey = null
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
        failedCrossfadeTargetKey = null
        cancelCrossfade()
        queueManager.removeAt(index)
        if (removingCurrent) {
            autoplayJob?.cancel()
            autoplayJob = null
            container.autoplayController.clearSeed()
            retryJob?.cancel()
            pendingResumePositionMs = 0L
            if (queueManager.currentSong != null) {
                val shouldAutoPlay = if (isResolvingCurrent) pendingResolveAutoPlay else activePlayer.playWhenReady
                queueManager.consumePlayedUserQueue()
                queueManager.currentSong?.let { container.autoplayController.recordPlayed(it) }
                loadCurrentFromQueue(autoPlay = shouldAutoPlay)
            } else {
                resolveGeneration++
                resolveJob?.cancel()
                resolveJob = null
                isResolvingCurrent = false
                pendingResolveAutoPlay = false
                clearResumptionFallbackForegroundIfIdle()
                activePlayer.stop()
                activePlayer.clearMediaItems()
                _progress.value = PlaybackProgress()
                saveLastPlayedJob?.cancel()
                saveLastPlayedJob = null
                val gen = container.lastPlayedStore.nextGeneration()
                container.appScope.launch(Dispatchers.IO) {
                    container.lastPlayedStore.clearIfLatest(gen)
                }
            }
        } else {
            syncUpcomingTimelineItems()
            prefetchNextTrack()
        }
        syncUiState()
        refreshAutoplayIfQueueEmpty()
        if (queueManager.currentSong != null) {
            scheduleSaveLastPlayed()
        }
    }

    fun clearUserQueue() {
        failedCrossfadeTargetKey = null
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
        failedCrossfadeTargetKey = null
        cancelCrossfade()
        if (queueManager.clearUpcomingQueue()) {
            syncUpcomingTimelineItems()
            syncUiState()
            refreshAutoplayIfQueueEmpty()
            scheduleSaveLastPlayed()
        }
    }

    fun clearPlaybackQueue() {
        // Finalize the listening session while the queue still knows the track;
        // clearing first would lose the history record and leak session state
        // (accumulated time / token) into whatever plays next.
        recordCompletedListeningSession()
        accumulatedPlayMs = 0L
        playSegmentStartMs = 0L
        activeHistorySessionToken = 0L
        activeHistorySong = null
        lastHistoryCheckpointMs = 0L
        lastSampledPositionMs = 0L
        pendingResumeHistoryContinuation = false
        failedCrossfadeTargetKey = null
        cancelCrossfade()
        resolveGeneration++
        resolveJob?.cancel()
        resolveJob = null
        isResolvingCurrent = false
        pendingResolveAutoPlay = false
        clearResumptionFallbackForegroundIfIdle()
        autoplayJob?.cancel()
        autoplayJob = null
        container.autoplayController.clearSeed()
        retryJob?.cancel()
        pendingResumePositionMs = 0L
        currentSourceLabel = null
        currentSourceBrowseId = null
        queueManager.setQueue(emptyList(), preserveUserQueue = false)
        activePlayer.stop()
        activePlayer.clearMediaItems()
        standbyPlayer?.stop()
        standbyPlayer?.clearMediaItems()
        saveLastPlayedJob?.cancel()
        saveLastPlayedJob = null
        val gen = container.lastPlayedStore.nextGeneration()
        container.appScope.launch(Dispatchers.IO) {
            container.lastPlayedStore.clearIfLatest(gen)
        }
        _progress.value = PlaybackProgress()
        syncUiState()
    }

    private fun isLoadedTrackCurrent(): Boolean {
        val currentVid = queueManager.currentSong?.videoId ?: return false
        if (!::activePlayer.isInitialized) return false
        return !isResolvingCurrent &&
            activePlayer.mediaItemCount > 0 &&
            activePlayer.currentMediaItem?.mediaId == currentVid
    }

    private fun ensureRestoredTrackLoadedIfIdle(autoPlay: Boolean): Boolean {
        val song = queueManager.currentSong ?: return false
        if (isResolvingCurrent) {
            if (autoPlay) pendingResolveAutoPlay = true
            return true
        }
        // If onPlaybackResumption() already installed the pre-resolved/downloaded track & start
        // position on activePlayer (still STATE_IDLE until Media3 calls prepare()), let super.prepare()
        // proceed directly instead of reloading and wiping the resumed timestamp.
        val readyInIdleTimeline = activePlayer.mediaItemCount > 0 &&
            activePlayer.currentMediaItem?.mediaId == song.videoId &&
            activePlayer.playerError == null &&
            (song.videoId in cachedDownloadedIds || container.streamResolver.isCacheFresh(song.videoId))
        if (readyInIdleTimeline) {
            return false
        }
        if (activePlayer.mediaItemCount == 0 ||
            activePlayer.playbackState == Player.STATE_IDLE ||
            activePlayer.currentMediaItem?.mediaId != song.videoId
        ) {
            val resumeMs = if (pendingResumePositionMs > 0L) {
                pendingResumePositionMs
            } else if (activePlayer.currentMediaItem?.mediaId == song.videoId) {
                activePlayer.currentPosition.coerceAtLeast(0L)
            } else {
                0L
            }
            pendingResumePositionMs = 0L
            consecutiveAutoSkips = 0
            loadCurrentFromQueue(autoPlay = autoPlay, resumeAtMs = resumeMs)
            maybeFetchAutoplay()
            return true
        }
        return false
    }

    fun togglePlayPause() {
        cancelCrossfade()
        cancelSleepFade()
        if (isResolvingCurrent) {
            // Never play/pause stale audio while an async stream resolve is in flight.
            pendingResolveAutoPlay = !pendingResolveAutoPlay
            syncUiState()
            return
        }
        // After StopWithError the player is STATE_IDLE with playWhenReady still
        // true; the decision policy routes that tap to LOAD_CURRENT (retry)
        // instead of a no-visible-effect pause. See PlaybackTransitionPolicy.
        when (
            PlaybackTransitionPolicy.decideTogglePlayPause(
                isLoadedTrackCurrent = isLoadedTrackCurrent(),
                playWhenReady = activePlayer.playWhenReady,
                isIdle = activePlayer.playbackState == Player.STATE_IDLE,
                isEnded = activePlayer.playbackState == Player.STATE_ENDED,
                hasPlayerError = activePlayer.playerError != null,
                hasCurrentSong = queueManager.currentSong != null,
            )
        ) {
            PlaybackTransitionPolicy.TogglePlayPauseAction.PAUSE -> {
                activePlayer.pause()
                scheduleSaveLastPlayed(immediate = true)
            }
            PlaybackTransitionPolicy.TogglePlayPauseAction.LOAD_CURRENT -> {
                val resumeMs = pendingResumePositionMs
                pendingResumePositionMs = 0L
                consecutiveAutoSkips = 0
                loadCurrentFromQueue(autoPlay = true, resumeAtMs = resumeMs)
                maybeFetchAutoplay()
            }
            PlaybackTransitionPolicy.TogglePlayPauseAction.RESTART_ENDED -> {
                activePlayer.seekTo(0L)
                activePlayer.play()
            }
            PlaybackTransitionPolicy.TogglePlayPauseAction.PLAY_LOADED -> activePlayer.play()
            PlaybackTransitionPolicy.TogglePlayPauseAction.NO_OP -> Unit
        }
        syncUiState()
    }

    fun skipNext(
        manual: Boolean = true,
        resetAutoSkip: Boolean = true,
        autoPlay: Boolean = true,
    ) {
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
            loadCurrentFromQueue(autoPlay = autoPlay)
            syncUiState()
            maybeFetchAutoplay()
            scheduleSaveLastPlayed(immediate = true)
        } else if (stateFlow.value.autoplayEnabled && queueManager.repeatMode != RepeatMode.ALL) {
            container.autoplayController.clearSeed()
            maybeFetchAutoplay(playWhenLoaded = autoPlay)
        } else {
            resolveGeneration++
            resolveJob?.cancel()
            resolveJob = null
            isResolvingCurrent = false
            pendingResolveAutoPlay = false
            clearResumptionFallbackForegroundIfIdle()
            syncUiState()
        }
    }

    fun skipPrevious() {
        cancelCrossfade()
        cancelSleepFade()
        consecutiveAutoSkips = 0
        val trackLoaded = isLoadedTrackCurrent() && activePlayer.playbackState != Player.STATE_IDLE
        val currentPos = if (trackLoaded) {
            activePlayer.currentPosition.coerceAtLeast(0L)
        } else if (isResolvingCurrent) {
            pendingResolveResumeMs
        } else {
            pendingResumePositionMs
        }
        if (currentPos > 3_500L) {
            seekGeneration++
            lastSampledPositionMs = 0L
            if (!trackLoaded) {
                pendingResumePositionMs = 0L
                if (isResolvingCurrent) {
                    pendingResolveResumeMs = 0L
                }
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
        val prev = queueManager.previousIndex()
        if (prev != null) {
            // Avoid full ExoPlayer reload when pressing Previous at index 0 (<= 3.5s) on an already-loaded track.
            if (prev == queueManager.currentIndex && trackLoaded) {
                seekGeneration++
                lastSampledPositionMs = 0L
                activePlayer.seekTo(0L)
                if (!activePlayer.playWhenReady) {
                    activePlayer.play()
                }
                _progress.update {
                    it.copy(
                        positionMs = 0L,
                        sampledAtNanos = System.nanoTime(),
                        seekGeneration = seekGeneration,
                    )
                }
                syncUiState()
                scheduleSaveLastPlayed()
                return
            }
            recordCompletedListeningSession()
            autoplayJob?.cancel()
            autoplayJob = null
            container.autoplayController.clearSeed()
            retryJob?.cancel()
            pendingResumePositionMs = 0L
            queueManager.selectIndex(prev)
            queueManager.normalizeUpcomingTierOrder()
            autoplayAheadSeen = queueManager.upcomingAutoplayCount
            loadCurrentFromQueue(autoPlay = true)
            syncUiState()
            scheduleSaveLastPlayed(immediate = true)
        }
    }

    fun seekTo(positionMs: Long) {
        failedCrossfadeTargetKey = null
        cancelCrossfade()
        cancelSleepFade()
        seekGeneration++
        val target = positionMs.coerceAtLeast(0L)
        lastSampledPositionMs = target
        if (isResolvingCurrent) {
            pendingResolveResumeMs = target
        } else if (!isLoadedTrackCurrent() || activePlayer.playbackState == Player.STATE_IDLE) {
            if (queueManager.currentSong != null) {
                pendingResumePositionMs = target
            }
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
        failedCrossfadeTargetKey = null
        val imminent = isNextTransitionImminent()
        if (!imminent) {
            cancelCrossfade()
        }
        val enabled = queueManager.toggleShuffle(preserveImmediateNext = imminent)
        if (imminent) {
            cancelCrossfadeIfTargetDisplaced()
        }
        serviceScope.launch { container.settingsStore.setShuffleEnabled(enabled) }
        syncUpcomingTimelineItems()
        prefetchNextTrack()
        syncUiState()
        scheduleSaveLastPlayed()
    }

    fun cycleRepeatMode() {
        val next = when (queueManager.repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        applyRepeatModeChange(next)
    }

    private fun applyRepeatModeChange(next: RepeatMode) {
        val previous = queueManager.repeatMode
        if (previous == next) return
        failedCrossfadeTargetKey = null
        cancelCrossfade()
        queueManager.setRepeatMode(next)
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
        pendingAutoplayOverride = next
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
            failedCrossfadeTargetKey = null
            val dropped = queueManager.dropAutoplayTracks()
            queueManager.clearAutoplayStash()
            autoplayAheadSeen = queueManager.upcomingAutoplayCount
            if (dropped.isNotEmpty()) {
                cancelCrossfadeIfTargetDisplaced()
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
        if (sleepFadeJob?.isActive == true) return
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
            val startAt = SystemClock.elapsedRealtime()
            while (isActive && targetPlayer === activePlayer && targetPlayer.isPlaying) {
                val elapsed = SystemClock.elapsedRealtime() - startAt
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
            if (crossfadeStateMachine.status.phase == CrossfadePhase.IDLE &&
                ::activePlayer.isInitialized
            ) {
                activePlayer.volume = 1f
            }
        }
    }

    fun updateSleepTimerUi(remainingMs: Long?, afterTrack: Boolean) {
        val prevAfterTrack = appliedSleepAfterTrack
        appliedSleepAfterTrack = afterTrack
        _uiState.update { it.copy(sleepTimerRemainingMs = remainingMs, sleepAfterTrack = afterTrack) }
        // Cancel any in-progress fade-out whether the timer was cleared OR extended/restarted.
        if ((remainingMs == null && !afterTrack) || (remainingMs != null && remainingMs > 0L) || afterTrack) {
            cancelSleepFade()
        }
        if (PlaybackTransitionPolicy.shouldCancelCrossfadeForSleepAfterTrack(
                previousAfterTrack = prevAfterTrack,
                newAfterTrack = afterTrack,
                crossfadeActive = crossfadeStateMachine.isActive,
            )
        ) {
            // canStart() only blocks new fades; a fade already arming/fading
            // would still swap into the next track and defeat sleep-after-track.
            cancelCrossfade()
        }
        if (prevAfterTrack != afterTrack) {
            syncUpcomingTimelineItems()
            applyExoRepeatMode()
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    // ---- ForwardingPlayer for Notification / Lockscreen / Bluetooth ----

    private fun RepeatMode.toPlayerRepeatMode(): Int = when (this) {
        RepeatMode.OFF -> Player.REPEAT_MODE_OFF
        RepeatMode.ALL -> Player.REPEAT_MODE_ALL
        RepeatMode.ONE -> Player.REPEAT_MODE_ONE
    }

    private fun Int.toAppRepeatMode(): RepeatMode = when (this) {
        Player.REPEAT_MODE_ALL -> RepeatMode.ALL
        Player.REPEAT_MODE_ONE -> RepeatMode.ONE
        else -> RepeatMode.OFF
    }

    private fun createSessionForwardingPlayer(delegate: ExoPlayer): ForwardingPlayer {
        return object : ForwardingPlayer(delegate) {
            override fun getAvailableCommands(): Player.Commands {
                val base = super.getAvailableCommands()
                val builder = base.buildUpon()
                    .add(Player.COMMAND_SET_SHUFFLE_MODE)
                    .add(Player.COMMAND_SET_REPEAT_MODE)
                if (queueManager.queue.isNotEmpty()) {
                    builder
                        .add(Player.COMMAND_PLAY_PAUSE)
                        .add(Player.COMMAND_PREPARE)
                        .add(Player.COMMAND_SEEK_TO_NEXT)
                        .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                        .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                        .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                }
                return builder.build()
            }

            override fun isCommandAvailable(command: Int): Boolean = when (command) {
                Player.COMMAND_SET_SHUFFLE_MODE,
                Player.COMMAND_SET_REPEAT_MODE,
                -> true
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_PREPARE,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                -> queueManager.queue.isNotEmpty()
                else -> super.isCommandAvailable(command)
            }

            override fun getShuffleModeEnabled(): Boolean = queueManager.shuffleEnabled

            override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
                if (shuffleModeEnabled != queueManager.shuffleEnabled) {
                    toggleShuffle()
                }
            }

            override fun getRepeatMode(): Int = queueManager.repeatMode.toPlayerRepeatMode()

            override fun setRepeatMode(repeatMode: Int) {
                applyRepeatModeChange(repeatMode.toAppRepeatMode())
            }

            override fun prepare() {
                if (suppressNextFallbackPlay) return
                if (ensureRestoredTrackLoadedIfIdle(autoPlay = false)) return
                if (isResolvingCurrent) return
                super.prepare()
            }

            override fun play() {
                if (suppressNextFallbackPlay) return
                if (ensureRestoredTrackLoadedIfIdle(autoPlay = true)) return
                if (isResolvingCurrent) {
                    pendingResolveAutoPlay = true
                    return
                }
                if (activePlayer.playbackState == Player.STATE_ENDED && queueManager.currentSong != null) {
                    activePlayer.seekTo(0L)
                    cancelSleepFade()
                    super.play()
                    return
                }
                if (!isLoadedTrackCurrent()) return
                cancelSleepFade()
                super.play()
            }

            override fun pause() {
                if (isResolvingCurrent) {
                    pendingResolveAutoPlay = false
                    syncUiState()
                    return
                }
                super.pause()
            }

            override fun setPlayWhenReady(playWhenReady: Boolean) {
                if (playWhenReady) play() else pause()
            }

            override fun seekToNext() = skipNext(manual = true)
            override fun seekToNextMediaItem() = skipNext(manual = true)
            override fun seekToPrevious() = skipPrevious()
            override fun seekToPreviousMediaItem() = skipPrevious()
            override fun seekTo(positionMs: Long) {
                this@MusicaPlaybackService.seekTo(positionMs)
            }

            override fun seekToDefaultPosition() {
                this@MusicaPlaybackService.seekTo(0L)
            }

            override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
                routeExternalWindowSeek(mediaItemIndex, positionMs)
            }

            override fun seekToDefaultPosition(mediaItemIndex: Int) {
                routeExternalWindowSeek(mediaItemIndex, C.TIME_UNSET)
            }

            override fun seekBack() {
                val base = if (isResolvingCurrent) {
                    pendingResolveResumeMs
                } else {
                    activePlayer.currentPosition.coerceAtLeast(0L)
                }
                this@MusicaPlaybackService.seekTo((base - activePlayer.seekBackIncrement).coerceAtLeast(0L))
            }

            override fun seekForward() {
                val base = if (isResolvingCurrent) {
                    pendingResolveResumeMs
                } else {
                    activePlayer.currentPosition.coerceAtLeast(0L)
                }
                val dur = activePlayer.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                this@MusicaPlaybackService.seekTo((base + activePlayer.seekForwardIncrement).coerceAtMost(dur))
            }

            private fun routeExternalWindowSeek(mediaItemIndex: Int, positionMs: Long) {
                if (mediaItemIndex == C.INDEX_UNSET || mediaItemIndex == activePlayer.currentMediaItemIndex) {
                    val targetPos = if (positionMs == C.TIME_UNSET) 0L else positionMs
                    this@MusicaPlaybackService.seekTo(targetPos)
                    return
                }
                val targetMediaId = if (mediaItemIndex in 0 until activePlayer.mediaItemCount) {
                    activePlayer.getMediaItemAt(mediaItemIndex).mediaId
                } else {
                    null
                } ?: return
                val queue = queueManager.queue
                val curQueueIdx = queueManager.currentIndex
                val delta = mediaItemIndex - activePlayer.currentMediaItemIndex
                val relativeIdx = when {
                    curQueueIdx !in queue.indices -> null
                    (curQueueIdx + delta) in queue.indices && queue[curQueueIdx + delta].videoId == targetMediaId ->
                        curQueueIdx + delta
                    delta > 0 && queueManager.repeatMode == RepeatMode.ALL && queue.isNotEmpty() -> {
                        val wrapped = (curQueueIdx + delta).mod(queue.size)
                        wrapped.takeIf { queue[it].videoId == targetMediaId }
                    }
                    else -> null
                }
                val queueIdx = relativeIdx
                    ?: resolveTransitionedQueueIndex(targetMediaId)
                    ?: queue.indexOfFirst { it.videoId == targetMediaId }.takeIf { it >= 0 }
                    ?: return
                selectQueueIndex(queueIdx)
                if (positionMs != C.TIME_UNSET && positionMs > 0L) {
                    this@MusicaPlaybackService.seekTo(positionMs)
                }
            }
        }
    }

    // ---- Internals ----

    private fun observeSettings() {
        serviceScope.launch {
            container.settingsStore.settings.collect { settings ->
                val prevCrossfade = _uiState.value.crossfadeSeconds
                val prevAutoplay = lastObservedAutoplayEnabled
                val pendingOverride = pendingAutoplayOverride
                val effectiveAutoplay = if (pendingOverride != null && settings.autoplayEnabled != pendingOverride) {
                    pendingOverride
                } else {
                    if (pendingOverride != null) pendingAutoplayOverride = null
                    settings.autoplayEnabled
                }
                lastObservedAutoplayEnabled = effectiveAutoplay
                if (prevAutoplay == null && queueManager.queue.isEmpty()) {
                    queueManager.setInitialModes(
                        shuffleEnabled = settings.shuffleEnabled,
                        repeatMode = settings.repeatMode,
                    )
                }
                if (settings.crossfadeSeconds <= 0 && crossfadeStateMachine.isActive) {
                    cancelCrossfade()
                }
                if (prevCrossfade != settings.crossfadeSeconds) {
                    failedCrossfadeTargetKey = null
                }
                if (lastAppliedPlaybackSpeed != settings.playbackSpeed) {
                    lastAppliedPlaybackSpeed = settings.playbackSpeed
                    val params = PlaybackParameters(settings.playbackSpeed)
                    activePlayer.playbackParameters = params
                    standbyPlayer?.playbackParameters = params
                }
                if (lastAppliedSkipSilence != settings.skipSilence) {
                    lastAppliedSkipSilence = settings.skipSilence
                    activePlayer.skipSilenceEnabled = settings.skipSilence
                    standbyPlayer?.skipSilenceEnabled = settings.skipSilence
                }
                val eqKey = EqSettingsKey(
                    enabled = settings.equalizerEnabled,
                    mode = settings.equalizerMode,
                    toneX = settings.equalizerToneX,
                    toneY = settings.equalizerToneY,
                    focused = settings.equalizerFocused,
                    bands = settings.equalizerBands,
                    balance = settings.equalizerBalance,
                )
                if (lastAppliedEqKey != eqKey) {
                    lastAppliedEqKey = eqKey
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
                }
                _uiState.update {
                    it.copy(
                        playbackSpeed = settings.playbackSpeed,
                        skipSilence = settings.skipSilence,
                        autoplayEnabled = effectiveAutoplay,
                        shuffleEnabled = queueManager.shuffleEnabled,
                        repeatMode = queueManager.repeatMode,
                        crossfadeSeconds = settings.crossfadeSeconds,
                    )
                }
                if ((prevAutoplay != null && prevAutoplay != effectiveAutoplay) ||
                    (prevAutoplay == null && !effectiveAutoplay && queueManager.upcomingAutoplayCount > 0)
                ) {
                    onAutoplaySettingChanged(effectiveAutoplay)
                }
                if ((prevCrossfade > 0) != (settings.crossfadeSeconds > 0)) {
                    syncUpcomingTimelineItems()
                }
            }
        }
    }

    private class PostSilenceEqProcessorChain(
        private val eqProcessor: EqualizerProcessor,
        private val silenceSkipping: SilenceSkippingAudioProcessor = SilenceSkippingAudioProcessor(),
        private val sonic: SonicAudioProcessor = SonicAudioProcessor(),
    ) : AudioProcessorChain {
        private val processors: Array<AudioProcessor> = arrayOf(silenceSkipping, sonic, eqProcessor)

        override fun getAudioProcessors(): Array<AudioProcessor> = processors

        override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters {
            sonic.setSpeed(playbackParameters.speed)
            sonic.setPitch(playbackParameters.pitch)
            return playbackParameters
        }

        override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean): Boolean {
            silenceSkipping.setEnabled(skipSilenceEnabled)
            return skipSilenceEnabled
        }

        override fun getMediaDuration(playoutDuration: Long): Long =
            if (sonic.isActive) sonic.getMediaDuration(playoutDuration) else playoutDuration

        override fun getSkippedOutputFrameCount(): Long = silenceSkipping.skippedFrames
    }

    private fun createExoPlayer(handleAudioFocus: Boolean): Pair<ExoPlayer, EqualizerProcessor> {
        val ownerPlayerRef = java.util.concurrent.atomic.AtomicReference<ExoPlayer?>(null)
        val resolvingFactory = ResolvingDataSource.Factory(
            container.audioCacheProvider.chunkedHttpFactory,
            object : ResolvingDataSource.Resolver {
                override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
                    val uri = dataSpec.uri
                    if (uri.scheme != MUSICA_SCHEME) return dataSpec
                    val videoId = uri.lastPathSegment
                        ?: throw IOException("Missing videoId in URI: $uri")

                    // CacheDataSource(downloadCache) serves healthy complete downloads directly from
                    // disk without calling resolveDataSpec(). Reaching this point while marked completed
                    // means the cached span is missing/truncated: fail fast with FileNotFoundException so
                    // LoadErrorHandlingPolicy skips 6s backoff and PlaybackErrorPolicy evicts immediately.
                    if (container.audioCacheProvider.isDownloadCompleted(videoId)) {
                        throw FileNotFoundException("Incomplete or missing offline download cache for $videoId")
                    }

                    // Non-blocking O(1) cache lookup on ExoPlayer's data-loading thread.
                    // Tracks are pre-resolved asynchronously before setMediaItems() or via prefetch.
                    val isActiveOwner = ::activePlayer.isInitialized && ownerPlayerRef.get() === activePlayer
                    val resolved = container.streamResolver.peekCached(videoId) ?: run {
                        if (isActiveOwner) {
                            lastResolveFailedVideoId = videoId
                            lastResolveFailedAtElapsedMs = SystemClock.elapsedRealtime()
                        }
                        throw StreamException(
                            StreamError.Expired("Stream not yet pre-resolved for $videoId"),
                        )
                    }

                    if (isActiveOwner && lastResolveFailedVideoId == videoId) lastResolveFailedVideoId = null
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
                .setAudioProcessorChain(PostSilenceEqProcessorChain(eqProcessor))
                .build()
        }

        val mediaSourceFactory = DefaultMediaSourceFactory(cachedDataSourceFactory)
            .setLoadErrorHandlingPolicy(MusicaLoadErrorHandlingPolicy())

        val player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(mediaAudioAttributes, handleAudioFocus)
            .setHandleAudioBecomingNoisy(handleAudioFocus)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        ownerPlayerRef.set(player)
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
            if (audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId > 0 && audioSessionId != lastBroadcastAudioSessionId) {
                if (lastBroadcastAudioSessionId > 0) {
                    broadcastAudioEffectSession(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION, lastBroadcastAudioSessionId)
                }
                lastBroadcastAudioSessionId = audioSessionId
                broadcastAudioEffectSession(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION, audioSessionId)
            }
            syncUiState()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION && oldPosition.positionMs > 0L) {
                // Capture the outgoing track's exact end position before ExoPlayer resets to 0.
                lastSampledPositionMs = oldPosition.positionMs
            }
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
                playSegmentStartMs = SystemClock.elapsedRealtime()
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
                    failedCrossfadeTargetKey = null
                    cancelCrossfade()
                    recordCompletedListeningSession(endedPositionMs = lastSampledPositionMs)
                    if (_uiState.value.sleepAfterTrack || sleepFadeJob?.isActive == true) {
                        cancelSleepFade()
                        activePlayer.pause()
                        activePlayer.volume = 1f
                        container.sleepTimerManager.cancel()
                        syncUiState()
                        scheduleSaveLastPlayed(immediate = true)
                        return
                    }
                    accumulatedPlayMs = 0L
                    playSegmentStartMs = if (activePlayer.isPlaying) SystemClock.elapsedRealtime() else 0L
                    lastRetriedVideoId = null
                    retryCountForCurrent = 0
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
                        recordCompletedListeningSession(endedPositionMs = lastSampledPositionMs)
                        val transitionedId = mediaItem.mediaId
                        resolveTransitionedQueueIndex(transitionedId)?.let { idx ->
                            queueManager.selectIndex(idx)
                            queueManager.consumePlayedUserQueue()
                        }
                        accumulatedPlayMs = 0L
                        playSegmentStartMs = 0L
                        cancelCrossfade()
                        cancelSleepFade()
                        activePlayer.pause()
                        activePlayer.volume = 1f
                        container.sleepTimerManager.cancel()
                        queueManager.currentSong?.let { song ->
                            applyTrackLoudnessGain(activeEqProcessor, song.videoId, snap = false)
                            updateNerdStatsBase(song.videoId)
                            _progress.value = PlaybackProgress(
                                videoId = song.videoId,
                                positionMs = 0L,
                                durationMs = song.durationMs.coerceAtLeast(0L),
                                bufferedMs = 0L,
                                sampledAtNanos = System.nanoTime(),
                                seekGeneration = seekGeneration,
                            )
                        }
                        syncUiState()
                        scheduleSaveLastPlayed(immediate = true)
                        return
                    }
                    val fadingStatus = crossfadeStateMachine.status
                    val fadingTarget = fadingStatus.targetIndex
                    if (fadingStatus.phase == CrossfadePhase.ARMING) {
                        cancelCrossfade()
                    } else if (fadingStatus.phase == CrossfadePhase.FADING &&
                        fadingTarget != null &&
                        isStandbyReadyForSwap()
                    ) {
                        crossfadeJob?.cancel()
                        crossfadeJob = null
                        completeCrossfadeSwap(fadingTarget, fadingStatus.targetEntryId)
                        return
                    } else if (crossfadeStateMachine.isActive) {
                        cancelCrossfade()
                    }
                    // Gapless 0ms transition to the next item already prepared in ExoPlayer's Timeline!
                    failedCrossfadeTargetKey = null
                    lastLoadErrorVideoId = null
                    lastResolveFailedVideoId = null
                    pendingResumePositionMs = 0L
                    recordCompletedListeningSession(endedPositionMs = lastSampledPositionMs)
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
                    playSegmentStartMs = if (activePlayer.isPlaying) SystemClock.elapsedRealtime() else 0L
                    lastRetriedVideoId = null
                    retryCountForCurrent = 0

                    queueManager.currentSong?.let { song ->
                        container.autoplayController.recordPlayed(song)
                        // Glide smoothly rather than snapping on gapless transition (onMediaItemTransition
                        // fires after the AudioTrack buffer latency).
                        applyTrackLoudnessGain(activeEqProcessor, song.videoId, snap = false)
                        updateNerdStatsBase(song.videoId)
                        lastSampledPositionMs = 0L
                        val liveDur = activePlayer.duration.takeIf { it > 0L } ?: song.durationMs.coerceAtLeast(0L)
                        _progress.value = PlaybackProgress(
                            videoId = song.videoId,
                            positionMs = activePlayer.currentPosition.coerceAtLeast(0L),
                            durationMs = liveDur,
                            bufferedMs = activePlayer.bufferedPosition.coerceAtLeast(0L),
                            sampledAtNanos = System.nanoTime(),
                            seekGeneration = seekGeneration,
                        )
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
                prefetchNextTrack()
            } else if (playbackState == Player.STATE_ENDED) {
                // Guard: a 0-item ExoPlayer transitions straight to STATE_ENDED on prepare(); never skipNext.
                if (activePlayer.mediaItemCount == 0) {
                    syncUiState()
                    return
                }
                if (_uiState.value.sleepAfterTrack || sleepFadeJob?.isActive == true) {
                    recordCompletedListeningSession()
                    cancelCrossfade()
                    cancelSleepFade()
                    activePlayer.pause()
                    activePlayer.volume = 1f
                    container.sleepTimerManager.cancel()
                    syncUiState()
                    scheduleSaveLastPlayed(immediate = true)
                    return
                }
                val fadingStatus = crossfadeStateMachine.status
                val fadingTarget = fadingStatus.targetIndex
                if (fadingStatus.phase == CrossfadePhase.FADING &&
                    fadingTarget != null &&
                    isStandbyReadyForSwap()
                ) {
                    crossfadeJob?.cancel()
                    crossfadeJob = null
                    completeCrossfadeSwap(fadingTarget, fadingStatus.targetEntryId)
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
            val wasPlaying = activePlayer.playWhenReady
            Log.w(TAG, "ExoPlayer error for ${song.videoId}: ${error.errorCodeName}", error)

            // Guard: if ExoPlayer failed while pre-buffering an UPCOMING timeline item (whether in
            // resolveDataSpec OR in OkHttp/DataSource load tracked via AnalyticsListener.onLoadError),
            // never blame, evict, or skip the currently playing track — strip upcoming items and continue.
            val isIoLoadError = error.errorCode in 2000..2999
            val nowElapsed = SystemClock.elapsedRealtime()
            val recentLoadErrorId = lastLoadErrorVideoId
                ?.takeIf { (nowElapsed - lastLoadErrorAtElapsedMs) < UPCOMING_ERROR_WINDOW_MS }
            val recentResolveErrorId = lastResolveFailedVideoId
                ?.takeIf { (nowElapsed - lastResolveFailedAtElapsedMs) < UPCOMING_ERROR_WINDOW_MS }
            val failedVid = if (!isIoLoadError) {
                null
            } else when {
                recentLoadErrorId != null && recentResolveErrorId != null ->
                    if (lastResolveFailedAtElapsedMs >= lastLoadErrorAtElapsedMs) recentResolveErrorId else recentLoadErrorId
                recentLoadErrorId != null -> recentLoadErrorId
                else -> recentResolveErrorId
            }
            val failedUpcoming = failedVid != null && failedVid != song.videoId
            if (failedUpcoming) {
                lastLoadErrorVideoId = null
                lastResolveFailedVideoId = null
                Log.w(TAG, "Ignoring upcoming prebuffer failure ($failedVid) while playing ${song.videoId}")
                activePlayer.setMediaItems(listOf(song.toMediaItem()), 0, resumePosition)
                applyExoRepeatMode()
                activePlayer.prepare()
                activePlayer.playWhenReady = wasPlaying
                return
            }

            dispatchPlaybackErrorDecision(
                song = song,
                error = error,
                resumePosition = resumePosition,
                autoPlay = wasPlaying,
                allowRetry = true,
            )
        }
    }

    private fun dispatchPlaybackErrorDecision(
        song: Song,
        error: Throwable,
        resumePosition: Long,
        autoPlay: Boolean,
        allowRetry: Boolean,
    ) {
        val currentTrackRetries = if (!allowRetry) {
            MAX_RETRIES_PER_TRACK
        } else if (lastRetriedVideoId == song.videoId) {
            retryCountForCurrent
        } else {
            0
        }
        val nextIdx = queueManager.nextIndex(manualSkip = false)
        val hasDifferentNext = nextIdx != null && nextIdx != queueManager.currentIndex
        val isDownloaded = song.videoId in cachedDownloadedIds ||
            container.audioCacheProvider.isDownloadCompleted(song.videoId)

        val decision = PlaybackErrorPolicy.evaluate(
            error = error,
            isDownloaded = isDownloaded,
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
                val myGen = ++resolveGeneration
                isResolvingCurrent = true
                pendingResolveAutoPlay = autoPlay
                pendingResolveResumeMs = resumePosition
                syncUiState()
                retryJob?.cancel()
                retryJob = serviceScope.launch {
                    try {
                        val retryLocalOnly = withContext(Dispatchers.IO) {
                            container.downloadRepository.awaitDownloadIndexReady()
                            !evictCorruptDownload && container.audioCacheProvider.isDownloadCompleted(song.videoId)
                        }
                        if (!isActive || resolveGeneration != myGen || queueManager.currentSong?.videoId != song.videoId) {
                            return@launch
                        }
                        if (retryLocalOnly) {
                            cachedDownloadedIds = cachedDownloadedIds + song.videoId
                            isResolvingCurrent = false
                            applyPreparedTimeline(
                                song = song,
                                autoPlay = pendingResolveAutoPlay,
                                resumeAtMs = pendingResolveResumeMs,
                            )
                            return@launch
                        }
                        val refreshed = withContext(Dispatchers.IO) {
                            if (evictCorruptDownload && container.audioCacheProvider.isDownloadCompleted(song.videoId)) {
                                Log.w(TAG, "Evicting corrupt offline download for ${song.videoId} and falling back to stream")
                                container.downloadRepository.markCorruptDownload(song.videoId)
                            }
                            container.streamResolver.invalidate(song.videoId)
                            container.audioCacheProvider.evictStreamTrack(song.videoId)
                            container.streamResolver.resolve(song.videoId, forceRefresh = true)
                        }
                        if (!isActive || resolveGeneration != myGen || queueManager.currentSong?.videoId != song.videoId) {
                            return@launch
                        }
                        isResolvingCurrent = false
                        refreshed.onSuccess { resolved ->
                            resolvedMetadata[song.videoId] = resolved
                            applyPreparedTimeline(
                                song = song,
                                autoPlay = pendingResolveAutoPlay,
                                resumeAtMs = pendingResolveResumeMs,
                            )
                        }.onFailure { retryErr ->
                            dispatchPlaybackErrorDecision(
                                song = song,
                                error = retryErr,
                                resumePosition = pendingResolveResumeMs,
                                autoPlay = pendingResolveAutoPlay,
                                allowRetry = false,
                            )
                        }
                    } finally {
                        if (resolveGeneration == myGen && isResolvingCurrent) {
                            isResolvingCurrent = false
                            syncUiState()
                        }
                    }
                }
            }
            is PlaybackErrorDecision.AutoSkip -> {
                consecutiveAutoSkips++
                val reasonText = decision.streamError?.toUserMessage(this)
                    ?: "Skipped unavailable track: ${song.title}"
                Log.w(
                    TAG,
                    "Auto-skipping unplayable track ${song.videoId} ($consecutiveAutoSkips/$MAX_CONSECUTIVE_AUTO_SKIPS): $reasonText",
                )
                _uiState.update { it.copy(errorMessage = reasonText, isBuffering = false) }
                skipNext(manual = false, resetAutoSkip = false, autoPlay = autoPlay)
            }
            is PlaybackErrorDecision.StopWithError -> {
                if ((!isLoadedTrackCurrent() || activePlayer.playbackState == Player.STATE_IDLE) &&
                    resumePosition > 0L &&
                    pendingResumePositionMs == 0L
                ) {
                    pendingResumePositionMs = resumePosition
                }
                val reasonText = decision.streamError?.toUserMessage(this)
                    ?: error.toFriendlyMessage(this)
                Log.w(
                    TAG,
                    "Stopping on unplayable track ${song.videoId} (permanent=${decision.isPermanent}): $reasonText",
                )
                _uiState.update { it.copy(errorMessage = reasonText, isBuffering = false) }
                if (resumptionFallbackForegroundActive && !isPlaybackOngoing()) {
                    stopResumptionServiceSafely()
                }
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

    private fun resolveMediaIdForLoadEvent(
        eventTime: AnalyticsListener.EventTime,
        loadEventInfo: LoadEventInfo,
    ): String? {
        loadEventInfo.dataSpec.key?.takeIf { it.isNotBlank() }?.let { return it }
        val timeline = eventTime.timeline
        if (!timeline.isEmpty && eventTime.windowIndex in 0 until timeline.windowCount) {
            val mediaId = runCatching {
                timeline.getWindow(eventTime.windowIndex, Timeline.Window()).mediaItem.mediaId
            }.getOrNull()
            if (!mediaId.isNullOrBlank()) return mediaId
        }
        val uri = loadEventInfo.dataSpec.uri
        if (uri.scheme == MUSICA_SCHEME) {
            return uri.lastPathSegment?.takeIf { it.isNotBlank() }
        }
        return null
    }

    private val analyticsListener = object : AnalyticsListener {
        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            updateNerdStatsFromFormat(format)
        }

        override fun onLoadError(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
            error: IOException,
            wasCanceled: Boolean,
        ) {
            if (wasCanceled) return
            val failedId = resolveMediaIdForLoadEvent(eventTime, loadEventInfo)
            if (failedId != null) {
                lastLoadErrorVideoId = failedId
                lastLoadErrorAtElapsedMs = SystemClock.elapsedRealtime()
            }
        }
    }

    private fun loadCurrentFromQueue(
        autoPlay: Boolean,
        resumeAtMs: Long = 0L,
        resetRetry: Boolean = true,
    ) {
        failedCrossfadeTargetKey = null
        lastLoadErrorVideoId = null
        lastResolveFailedVideoId = null
        cancelSleepFade()
        val myGen = ++resolveGeneration
        resolveJob?.cancel()
        resolveJob = null
        val song = queueManager.currentSong ?: return
        if (resetRetry) {
            if (activeHistorySessionToken != 0L) {
                recordCompletedListeningSession()
            }
            accumulatedPlayMs = 0L
            playSegmentStartMs = 0L
            lastSampledPositionMs = resumeAtMs.coerceAtLeast(0L)
            activeHistorySessionToken = 0L
            activeHistorySong = null
            lastHistoryCheckpointMs = 0L
            pendingResumeHistoryContinuation = resumeAtMs > 0L
            lastRetriedVideoId = null
            retryCountForCurrent = 0
        }
        _uiState.update { it.copy(errorMessage = null) }

        val readyLocally = song.videoId in cachedDownloadedIds ||
            container.streamResolver.isCacheFresh(song.videoId)
        if (readyLocally) {
            isResolvingCurrent = false
            pendingResolveAutoPlay = autoPlay
            pendingResolveResumeMs = resumeAtMs
            applyPreparedTimeline(song, autoPlay, resumeAtMs)
            return
        }

        // Stop and clear any previous track before async resolution so Track A can never play
        // back as ghost audio while Track B is resolving or after a resolution failure.
        isResolvingCurrent = true
        pendingResolveAutoPlay = autoPlay
        pendingResolveResumeMs = resumeAtMs
        activePlayer.stop()
        activePlayer.clearMediaItems()
        seekGeneration++
        _progress.value = PlaybackProgress(
            videoId = song.videoId,
            positionMs = resumeAtMs.coerceAtLeast(0L),
            durationMs = song.durationMs,
            bufferedMs = 0L,
            sampledAtNanos = System.nanoTime(),
            seekGeneration = seekGeneration,
        )
        updateNerdStatsBase(song.videoId)
        syncUiState()

        resolveJob = serviceScope.launch {
            try {
                val isDownloadedOnDisk = withContext(Dispatchers.IO) {
                    container.downloadRepository.awaitDownloadIndexReady()
                    container.audioCacheProvider.isDownloadCompleted(song.videoId)
                }
                if (!isActive || resolveGeneration != myGen || queueManager.currentSong?.videoId != song.videoId) {
                    return@launch
                }
                if (isDownloadedOnDisk) {
                    cachedDownloadedIds = cachedDownloadedIds + song.videoId
                    isResolvingCurrent = false
                    applyPreparedTimeline(song, pendingResolveAutoPlay, pendingResolveResumeMs)
                    return@launch
                }
                val result = withContext(Dispatchers.IO) {
                    container.streamResolver.resolve(song.videoId)
                }
                if (!isActive || resolveGeneration != myGen || queueManager.currentSong?.videoId != song.videoId) {
                    return@launch
                }
                isResolvingCurrent = false
                result.onSuccess { resolved ->
                    resolvedMetadata[song.videoId] = resolved
                    applyPreparedTimeline(song, pendingResolveAutoPlay, pendingResolveResumeMs)
                }.onFailure { err ->
                    lastResolveFailedVideoId = song.videoId
                    lastResolveFailedAtElapsedMs = SystemClock.elapsedRealtime()
                    dispatchPlaybackErrorDecision(
                        song = song,
                        error = err,
                        resumePosition = pendingResolveResumeMs,
                        autoPlay = pendingResolveAutoPlay,
                        allowRetry = true,
                    )
                }
            } finally {
                if (resolveGeneration == myGen && isResolvingCurrent) {
                    isResolvingCurrent = false
                    syncUiState()
                }
            }
        }
    }

    private fun applyPreparedTimeline(
        song: Song,
        autoPlay: Boolean,
        resumeAtMs: Long,
    ) {
        pendingResumePositionMs = 0L
        val timelineItems = buildTimelineWindowFromCurrent()
        activePlayer.volume = 1f
        activeEqProcessor.setBlendHeadroomTrim(1f)
        applyTrackLoudnessGain(activeEqProcessor, song.videoId, snap = true)
        activePlayer.setMediaItems(timelineItems, /* startIndex = */ 0, resumeAtMs)
        applyExoRepeatMode()
        activePlayer.prepare()
        activePlayer.playWhenReady = autoPlay
        seekGeneration++
        lastSampledPositionMs = resumeAtMs.coerceAtLeast(0L)
        _progress.value = PlaybackProgress(
            videoId = song.videoId,
            positionMs = resumeAtMs.coerceAtLeast(0L),
            durationMs = song.durationMs.coerceAtLeast(0L),
            bufferedMs = 0L,
            sampledAtNanos = System.nanoTime(),
            seekGeneration = seekGeneration,
        )
        updateNerdStatsBase(song.videoId)
        syncUiState()
        prefetchNextTrack()
    }

    private fun shouldIsolateSingleTrackTimeline(): Boolean =
        _uiState.value.sleepAfterTrack || _uiState.value.crossfadeSeconds > 0

    private fun canPreloadUpcomingTrack(song: Song): Boolean =
        song.videoId in cachedDownloadedIds ||
            (container.networkMonitor.isOnline && container.streamResolver.peekCached(song.videoId) != null)

    private fun collectUpcomingTimelineItems(): List<MediaItem> {
        if (shouldIsolateSingleTrackTimeline()) return emptyList()
        val queue = queueManager.queue
        val cur = queueManager.currentIndex
        if (cur !in queue.indices) return emptyList()
        val endExclusive = minOf(queue.size, cur + 1 + UPCOMING_TIMELINE_COUNT)
        val upcoming = ArrayList<MediaItem>(UPCOMING_TIMELINE_COUNT)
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
        return upcoming
    }

    private fun buildTimelineWindowFromCurrent(): List<MediaItem> {
        val current = queueManager.currentSong ?: return emptyList()
        val upcoming = collectUpcomingTimelineItems()
        val items = ArrayList<MediaItem>(1 + upcoming.size)
        items.add(current.toMediaItem())
        items.addAll(upcoming)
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
        val upcoming = collectUpcomingTimelineItems()
        val desiredIds = upcoming.map { it.mediaId }
        val existingUpcomingStart = updatedCur + 1
        val existingCount = (activePlayer.mediaItemCount - existingUpcomingStart).coerceAtLeast(0)
        val existingIds = List(existingCount) { offset ->
            activePlayer.getMediaItemAt(existingUpcomingStart + offset).mediaId
        }
        when {
            existingIds == desiredIds -> Unit
            existingIds.size < desiredIds.size && desiredIds.subList(0, existingIds.size) == existingIds -> {
                // Append only the newly resolved suffix so already-prebuffered tracks stay intact.
                activePlayer.addMediaItems(upcoming.subList(existingIds.size, upcoming.size))
            }
            else -> {
                if (activePlayer.mediaItemCount > existingUpcomingStart) {
                    activePlayer.removeMediaItems(existingUpcomingStart, activePlayer.mediaItemCount)
                }
                if (upcoming.isNotEmpty()) {
                    activePlayer.addMediaItems(upcoming)
                }
            }
        }
        applyExoRepeatMode()
    }

    private fun applyExoRepeatMode() {
        activePlayer.repeatMode = if (_uiState.value.sleepAfterTrack) {
            Player.REPEAT_MODE_OFF
        } else {
            when (queueManager.repeatMode) {
                RepeatMode.ONE -> Player.REPEAT_MODE_ONE
                RepeatMode.ALL -> if (queueManager.queue.size == 1) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                RepeatMode.OFF -> Player.REPEAT_MODE_OFF
            }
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
            container.downloadRepository.awaitDownloadIndexReady()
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
                    val currentSong = queueManager.currentSong
                    val isIdleRestored = activePlayer.playbackState == Player.STATE_IDLE && pendingResumePositionMs > 0L
                    val duration = if (isLoadedTrackCurrent()) {
                        activePlayer.duration.takeIf { it > 0L } ?: currentSong?.durationMs ?: 0L
                    } else {
                        currentSong?.durationMs ?: 0L
                    }
                    val position = if (isIdleRestored) {
                        pendingResumePositionMs
                    } else if (isResolvingCurrent) {
                        pendingResolveResumeMs.coerceAtLeast(0L)
                    } else {
                        activePlayer.currentPosition.coerceAtLeast(0L)
                    }
                    if (!isIdleRestored && isLoadedTrackCurrent() && position > 0L) {
                        lastSampledPositionMs = position
                    }
                    val buffered = activePlayer.bufferedPosition.coerceAtLeast(0L)

                    val cur = _progress.value
                    val changed = active ||
                        cur.videoId != currentSong?.videoId ||
                        cur.positionMs != position ||
                        cur.durationMs != duration ||
                        cur.bufferedMs != buffered ||
                        cur.seekGeneration != seekGeneration
                    if (changed) {
                        _progress.value = PlaybackProgress(
                            videoId = currentSong?.videoId,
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
                                if ((consecutiveAutoSkips > 0 || retryCountForCurrent > 0) &&
                                    PlaybackErrorPolicy.shouldResetAutoSkipBudget(currentSessionListenedMs())
                                ) {
                                    consecutiveAutoSkips = 0
                                    retryCountForCurrent = 0
                                    lastRetriedVideoId = null
                                }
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

    private fun cancelCrossfadeIfTargetDisplaced() {
        if (!crossfadeStateMachine.isActive) return
        val expectedEntryId = crossfadeStateMachine.status.targetEntryId ?: return
        val nextIdx = queueManager.nextIndex(manualSkip = false)
        val liveNextEntryId = nextIdx?.let { queueManager.items.getOrNull(it)?.entryId }
        if (liveNextEntryId == null || liveNextEntryId != expectedEntryId) {
            cancelCrossfade()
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
            currentIndex = queueManager.currentIndex,
            leadTimeMs = CROSSFADE_ARM_LEAD_MS,
        )
        if (!canStart || nextIdx == null) return
        val nextItem = queueManager.items.getOrNull(nextIdx) ?: return
        val targetKey = "${queueManager.currentItem?.entryId.orEmpty()}:${nextItem.entryId}"
        if (targetKey == failedCrossfadeTargetKey) return
        val standby = standbyPlayer ?: return
        val wallRemainingMs = ((durationMs - positionMs) / speed).toLong().coerceAtLeast(500L)
        val requestedFadeMs = (fadeSec * 1000L).coerceAtMost((wallRemainingMs - 150L).coerceAtLeast(500L))
        // Cap by the incoming track's own duration: a short interlude must not
        // end mid-fade, or the fade guard cancels and the advance reloads it.
        // Null = too short to fade into; let it play once via gapless advance.
        val fadeMs = PlaybackTransitionPolicy.cappedCrossfadeFadeMs(
            requestedFadeMs = requestedFadeMs,
            nextDurationMs = nextItem.song.durationMs,
            playbackSpeed = speed,
        ) ?: return
        startDualPlayerCrossfade(standby, nextIdx, nextItem, targetKey, fadeMs)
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
                            Player.STATE_BUFFERING -> Unit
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

    private fun isStandbyReadyForSwap(
        player: ExoPlayer? = standbyPlayer,
        allowMidFadeBuffering: Boolean = false,
    ): Boolean =
        player != null &&
            player.mediaItemCount > 0 &&
            player.playerError == null &&
            (player.playbackState == Player.STATE_READY ||
                (allowMidFadeBuffering && player.playbackState == Player.STATE_BUFFERING && player.currentPosition > 0L))

    private fun startDualPlayerCrossfade(
        standby: ExoPlayer,
        nextIdx: Int,
        nextItem: QueueItem,
        targetKey: String,
        fadeDurationMs: Long,
    ) {
        val nextSong = nextItem.song
        crossfadeStateMachine.beginArming(nextIdx, nextItem.entryId)
        standbyEqProcessor?.seedFrom(activeEqProcessor)
        standbyEqProcessor?.setBlendHeadroomTrim(1f)
        detachStandbyListener(standby)
        standby.volume = 0f

        crossfadeJob?.cancel()
        crossfadeJob = serviceScope.launch {
            val isDownloaded = nextSong.videoId in cachedDownloadedIds ||
                withContext(Dispatchers.IO) {
                    container.downloadRepository.awaitDownloadIndexReady()
                    container.audioCacheProvider.isDownloadCompleted(nextSong.videoId)
                }
            if (!isActive) return@launch
            if (!isDownloaded && container.streamResolver.peekCached(nextSong.videoId) == null) {
                val prefetched = withContext(Dispatchers.IO) {
                    container.streamResolver.resolve(nextSong.videoId)
                }
                if (!isActive) return@launch
                if (prefetched.isFailure) {
                    prefetched.exceptionOrNull()?.let { err ->
                        Log.w(TAG, "Crossfade prefetch failed for ${nextSong.videoId}: ${err.message}")
                    }
                    failedCrossfadeTargetKey = targetKey
                    cancelCrossfade()
                    return@launch
                }
                prefetched.getOrNull()?.let { resolvedMetadata[nextSong.videoId] = it }
            }

            // Prepare standby paused so incoming audio does not advance silently during buffering/lead-in.
            applyTrackLoudnessGain(standbyEqProcessor, nextSong.videoId, snap = true)
            standby.playWhenReady = false
            standby.setMediaItem(nextSong.toMediaItem())
            standby.prepare()

            val ready = awaitStandbyReady(standby, timeoutMs = 2_500L)
            if (!isActive) return@launch
            if (!ready || !isStandbyReadyForSwap(standby)) {
                failedCrossfadeTargetKey = targetKey
                cancelCrossfade()
                return@launch
            }

            // Hold standby ready until playback enters the configured fade window.
            val speed = _uiState.value.playbackSpeed.coerceAtLeast(0.5f)
            while (isActive && activePlayer.isPlaying && isStandbyReadyForSwap(standby)) {
                val dur = activePlayer.duration
                if (dur <= 0L) break
                val wallLeftMs = ((dur - activePlayer.currentPosition).coerceAtLeast(0L) / speed).toLong()
                if (wallLeftMs <= fadeDurationMs) break
                delay(40L.coerceAtMost(wallLeftMs - fadeDurationMs))
            }
            if (!isActive) return@launch
            if (!activePlayer.isPlaying || !isStandbyReadyForSwap(standby)) {
                cancelCrossfade()
                return@launch
            }
            if (!crossfadeStateMachine.markReadyAndBeginFade(nextIdx, nextItem.entryId)) {
                cancelCrossfade()
                return@launch
            }
            standby.playWhenReady = true

            // Observe standby failures/stops immediately via Player.Listener throughout the fade ramp.
            val fadeGuardListener = object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    Log.w(TAG, "Standby crossfade mid-fade error: ${error.errorCodeName}", error)
                    failedCrossfadeTargetKey = targetKey
                    cancelCrossfade()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                        if (crossfadeStateMachine.status.phase == CrossfadePhase.FADING) {
                            failedCrossfadeTargetKey = targetKey
                            cancelCrossfade()
                        }
                    }
                }
            }
            activeStandbyListener = fadeGuardListener
            standby.addListener(fadeGuardListener)

            // Recompute remaining wall time after standby finishes buffering so the swap completes
            // before activePlayer reaches EOF.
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
                    completeCrossfadeSwap(nextIdx, nextItem.entryId)
                    break
                }
                delay(40L)
            }
        }
    }

    private fun completeCrossfadeSwap(
        fallbackIdx: Int,
        expectedEntryId: String? = null,
    ) {
        if (appliedSleepAfterTrack) {
            // Sleep-after-track was enabled after this fade started (the
            // updateSleepTimerUi cancel normally catches it first); never swap
            // into the next track — the outgoing track must be the last one.
            cancelCrossfade()
            return
        }
        val incoming = standbyPlayer
        if (!isStandbyReadyForSwap(incoming, allowMidFadeBuffering = true)) {
            cancelCrossfade()
            return
        }
        val readyIncoming = incoming ?: return
        val liveIdx = expectedEntryId?.let { id ->
            queueManager.items.indexOfFirst { it.entryId == id }.takeIf { it >= 0 }
        } ?: fallbackIdx
        if (liveIdx !in queueManager.items.indices || liveIdx == queueManager.currentIndex) {
            cancelCrossfade()
            return
        }
        if (!crossfadeStateMachine.tryClaimSwap(fallbackIdx, expectedEntryId)) return
        val outgoing = activePlayer

        failedCrossfadeTargetKey = null
        lastLoadErrorVideoId = null
        lastResolveFailedVideoId = null
        pendingResumePositionMs = 0L
        detachStandbyListener(readyIncoming)
        recordCompletedListeningSession()

        detachPlayerListeners(outgoing)
        readyIncoming.volume = 1f
        readyIncoming.setAudioAttributes(mediaAudioAttributes, /* handleAudioFocus = */ true)
        readyIncoming.setHandleAudioBecomingNoisy(true)
        attachPlayerListeners(readyIncoming)
        val swappedSessionId = readyIncoming.audioSessionId
        if (swappedSessionId != C.AUDIO_SESSION_ID_UNSET &&
            swappedSessionId > 0 &&
            swappedSessionId != lastBroadcastAudioSessionId
        ) {
            if (lastBroadcastAudioSessionId > 0) {
                broadcastAudioEffectSession(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION, lastBroadcastAudioSessionId)
            }
            lastBroadcastAudioSessionId = swappedSessionId
            broadcastAudioEffectSession(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION, swappedSessionId)
        }

        outgoing.setAudioAttributes(mediaAudioAttributes, /* handleAudioFocus = */ false)
        outgoing.setHandleAudioBecomingNoisy(false)
        outgoing.stop()
        outgoing.clearMediaItems()
        outgoing.volume = 1f

        activePlayer = readyIncoming
        standbyPlayer = outgoing
        val previousActiveEq = activeEqProcessor
        standbyEqProcessor?.let { incomingEq ->
            activeEqProcessor = incomingEq
            standbyEqProcessor = previousActiveEq
        }
        activeEqProcessor.setBlendHeadroomTrim(1f)
        standbyEqProcessor?.setBlendHeadroomTrim(1f)

        // Advance queue index, progress, audioFormat, and timeline BEFORE swapping the session delegate
        // so controllers and lyrics never see an inconsistent index/position pair across the handoff.
        queueManager.selectIndex(liveIdx)
        queueManager.consumePlayedUserQueue()
        autoplayJob?.cancel()
        autoplayJob = null
        container.autoplayController.clearSeed()
        accumulatedPlayMs = 0L
        playSegmentStartMs = if (activePlayer.isPlaying) SystemClock.elapsedRealtime() else 0L
        lastRetriedVideoId = null
        retryCountForCurrent = 0
        crossfadeStateMachine.resetAfterSwap()

        val incomingPos = readyIncoming.currentPosition.coerceAtLeast(0L)
        val incomingDur = readyIncoming.duration.takeIf { it > 0L }
            ?: queueManager.currentSong?.durationMs ?: 0L
        val incomingBuf = readyIncoming.bufferedPosition.coerceAtLeast(0L)
        seekGeneration++
        lastSampledPositionMs = incomingPos
        _progress.value = PlaybackProgress(
            videoId = queueManager.currentSong?.videoId,
            positionMs = incomingPos,
            durationMs = incomingDur,
            bufferedMs = incomingBuf,
            sampledAtNanos = System.nanoTime(),
            seekGeneration = seekGeneration,
        )

        syncUpcomingTimelineItems()
        queueManager.currentSong?.let { song ->
            container.autoplayController.recordPlayed(song)
            applyTrackLoudnessGain(activeEqProcessor, song.videoId, snap = false)
            updateNerdStatsBase(song.videoId)
            readyIncoming.audioFormat?.let { fmt -> updateNerdStatsFromFormat(fmt) }
            if (activePlayer.isPlaying) {
                ensureActiveHistorySessionStarted(song)
                container.playbackTracker.onPlaying(song.videoId)
            }
        }
        autoplayAheadSeen = queueManager.upcomingAutoplayCount
        if (::stableSessionPlayer.isInitialized) {
            stableSessionPlayer.switchTo(createSessionForwardingPlayer(activePlayer))
        }
        preferredAudioDeviceId?.let { devId -> setPreferredAudioDevice(devId) }
        syncUiState()
        refreshNotificationCustomLayout(force = true)
        prefetchNextTrack()
        maybeFetchAutoplay()
        scheduleSaveLastPlayed(immediate = true)
    }

    private fun cancelCrossfade() {
        crossfadeJob?.cancel()
        crossfadeJob = null
        crossfadeStateMachine.cancel()
        detachStandbyListener()
        // Guarded: cancelCrossfade is reachable from onDestroy even when
        // onCreate never finished initializing the lateinit player/EQ.
        if (::activePlayer.isInitialized) {
            activePlayer.volume = 1f
        }
        if (::activeEqProcessor.isInitialized) {
            activeEqProcessor.setBlendHeadroomTrim(1f)
        }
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
            var appendedAny = false
            var shouldPlayWhenLoaded = playWhenLoaded
            try {
                var remaining = needed.coerceAtLeast(if (shouldPlayWhenLoaded) QueueBuilder.MAX_QUEUED_AUTOPLAY else 0)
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
                        }.getOrElse { error ->
                            // Never swallow cancellation: a superseded fetch must
                            // not fall through and append stale suggestions.
                            if (error is CancellationException) throw error
                            emptyList()
                        }
                    }
                    if (!isActive ||
                        !_uiState.value.autoplayEnabled ||
                        queueManager.repeatMode == RepeatMode.ALL ||
                        queueManager.currentSong?.videoId != current.videoId
                    ) {
                        return@launch
                    }
                    if (fetched.isNotEmpty()) {
                        val wasAtEnd = queueManager.currentIndex == queueManager.queue.lastIndex
                        val added = queueManager.appendAutoplaySongs(fetched)
                        if (added.isNotEmpty()) {
                            appendedAny = true
                            container.autoplayController.recordSuggested(added.map { it.song })
                            autoplayAheadSeen = queueManager.upcomingAutoplayCount
                            if (shouldPlayWhenLoaded && wasAtEnd && queueManager.currentIndex + 1 < queueManager.queue.size) {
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
                    // Never abruptly yank playback minutes later after entering background retries.
                    shouldPlayWhenLoaded = false
                    val at = queueManager.currentIndex
                    if (at < 0 || at != queueManager.queue.lastIndex) return@launch
                    if (emptyRefreshesRemaining-- > 0) {
                        delay(AUTOPLAY_EMPTY_REFRESH_DELAY_MS)
                    } else {
                        if (activePlayer.playbackState == Player.STATE_ENDED ||
                            activePlayer.playbackState == Player.STATE_IDLE
                        ) {
                            return@launch
                        }
                        delay(AUTOPLAY_WATCHDOG_MS)
                        while (isActive && !activePlayer.playWhenReady) {
                            if (activePlayer.playbackState == Player.STATE_ENDED ||
                                activePlayer.playbackState == Player.STATE_IDLE
                            ) {
                                return@launch
                            }
                            delay(AUTOPLAY_WATCHDOG_MS)
                        }
                        if (activePlayer.playbackState == Player.STATE_ENDED ||
                            activePlayer.playbackState == Player.STATE_IDLE
                        ) {
                            return@launch
                        }
                        seedBack = if (at - (seedBack + 1) >= 0) seedBack + 1 else 0
                    }
                    remaining = QueueBuilder.MAX_QUEUED_AUTOPLAY
                }
            } finally {
                if (!appendedAny) {
                    container.autoplayController.clearSeedIf(current.videoId)
                }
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
            val gen = container.lastPlayedStore.nextGeneration()
            serviceScope.launch(Dispatchers.IO) {
                container.lastPlayedStore.saveIfLatest(gen, snapshot)
            }
            return
        }
        saveLastPlayedJob = serviceScope.launch {
            delay(1_500L)
            val snapshot = buildLastPlayedSnapshot() ?: return@launch
            val gen = container.lastPlayedStore.nextGeneration()
            launch(Dispatchers.IO) {
                container.lastPlayedStore.saveIfLatest(gen, snapshot)
            }
        }
    }

    private fun persistLastPlayedNow() {
        val snapshot = buildLastPlayedSnapshot() ?: return
        val gen = container.lastPlayedStore.nextGeneration()
        container.appScope.launch {
            container.lastPlayedStore.saveIfLatest(gen, snapshot)
        }
    }

    private fun buildLastPlayedSnapshot(): LastPlayedSnapshot? {
        val items = queueManager.items
        val idx = queueManager.currentIndex
        if (items.isEmpty() || idx !in items.indices) return null
        val position = if (isResolvingCurrent) {
            pendingResolveResumeMs.coerceAtLeast(0L)
        } else if (!isLoadedTrackCurrent() || activePlayer.playbackState == Player.STATE_IDLE) {
            pendingResumePositionMs
        } else {
            activePlayer.currentPosition.coerceAtLeast(0L)
        }
        return LastPlayedSnapshot(
            queue = items.map { it.song },
            queueTiers = items.map { it.tier },
            queueEntryIds = items.map { it.entryId },
            canonicalIndices = queueManager.exportCanonicalIndices(),
            originalOrderKeys = queueManager.exportOriginalOrderKeys(),
            queuePlayedFlags = items.map { it.playedInSession },
            currentIndex = idx,
            positionMs = position,
            shuffleEnabled = queueManager.shuffleEnabled,
            repeatMode = queueManager.repeatMode,
            savedAtMs = System.currentTimeMillis(),
        )
    }

    private fun flushPlaySegment() {
        if (playSegmentStartMs > 0L) {
            accumulatedPlayMs += (SystemClock.elapsedRealtime() - playSegmentStartMs).coerceAtLeast(0L)
            playSegmentStartMs = 0L
        }
    }

    private fun currentSessionListenedMs(): Long {
        val liveSegment = if (playSegmentStartMs > 0L) {
            (SystemClock.elapsedRealtime() - playSegmentStartMs).coerceAtLeast(0L)
        } else {
            0L
        }
        return accumulatedPlayMs + liveSegment
    }

    private fun ensureActiveHistorySessionStarted(song: Song) {
        if (activeHistorySessionToken != 0L && activeHistorySong?.videoId == song.videoId) return
        val token = container.playHistorySessionTracker.nextSessionToken()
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

    private fun recordCompletedListeningSession(endedPositionMs: Long? = null) {
        flushPlaySegment()
        val song = activeHistorySong ?: queueManager.currentSong ?: return
        val listenedMs = accumulatedPlayMs
        val token = activeHistorySessionToken
        accumulatedPlayMs = 0L
        activeHistorySessionToken = 0L
        activeHistorySong = null
        lastHistoryCheckpointMs = 0L
        val livePos = if (isLoadedTrackCurrent()) activePlayer.currentPosition.coerceAtLeast(0L) else 0L
        val reportedPositionMs = endedPositionMs?.takeIf { it > 0L }
            ?: livePos.takeIf { it > 0L }
            ?: lastSampledPositionMs.takeIf { it > 0L }
            ?: listenedMs
        lastSampledPositionMs = 0L
        container.playbackTracker.onTrackEnded(reportedPositionMs / 1_000L)
        if (token != 0L) {
            container.onTrackSessionProgress(token, song, listenedMs, finalize = true)
        } else if (listenedMs >= 5_000L) {
            container.onTrackPlayed(song, listenedMs)
        }
    }

    private fun updateNerdStatsBase(videoId: String) {
        val stream = resolvedMetadata[videoId]
        val mode = when {
            videoId in cachedDownloadedIds -> PlaybackSourceMode.OFFLINE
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
            song.videoId in cachedDownloadedIds -> PlaybackSourceMode.OFFLINE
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
        if (::stableSessionPlayer.isInitialized) {
            stableSessionPlayer.notifyStateChanged()
        }
        tickerWakeSignal.value++
        refreshNotificationCustomLayout()
    }

    private fun observeSleepTimer() {
        serviceScope.launch {
            container.sleepTimerManager.state.collect { st ->
                updateSleepTimerUi(st.remainingMs, st.stopAfterCurrentTrack)
            }
        }
        serviceScope.launch {
            container.sleepTimerManager.finishedEvents.collect {
                pauseForSleepTimer()
            }
        }
    }

    private fun observeDownloadedIds() {
        serviceScope.launch {
            container.downloadRepository.downloadedIds.collect { ids ->
                val changed = ids != cachedDownloadedIds
                cachedDownloadedIds = ids
                if (changed && queueManager.currentSong != null) {
                    syncUpcomingTimelineItems()
                    queueManager.currentSong?.videoId?.let { vid ->
                        if (vid in ids && _uiState.value.nerdStats.sourceMode != PlaybackSourceMode.OFFLINE) {
                            updateNerdStatsBase(vid)
                        }
                    }
                }
            }
        }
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

    private fun refreshNotificationCustomLayout(
        force: Boolean = false,
        targetController: MediaSession.ControllerInfo? = null,
    ) {
        val session = mediaSession ?: return
        val currentSong = queueManager.currentSong
        val hasCurrentSong = currentSong != null
        val liked = currentSong != null && currentSong.videoId in cachedLikedIds
        val shuffleEnabled = queueManager.shuffleEnabled
        val key = Triple(hasCurrentSong, liked, shuffleEnabled)
        if (!force && targetController == null && key == lastNotificationLayoutKey) return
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
        if (targetController != null) {
            session.setCustomLayout(targetController, buttons)
        }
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

    /**
     * Fails fast ([C.TIME_UNSET]) on [StreamException] and non-recoverable HTTP 403/410/404
     * responses so Media3 does not stall 6 seconds (1s+2s+3s) before Musica's own stream
     * re-resolution and recovery runs.
     */
    internal class MusicaLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            if (shouldFailImmediately(loadErrorInfo.exception)) return C.TIME_UNSET
            return super.getRetryDelayMsFor(loadErrorInfo)
        }

        companion object {
            private const val MAX_CAUSE_DEPTH = 8

            internal fun shouldFailImmediately(error: Throwable?): Boolean {
                var cause = error
                var depth = 0
                while (cause != null && depth++ < MAX_CAUSE_DEPTH) {
                    if (cause is StreamException) return true
                    if (cause is HttpDataSource.InvalidResponseCodeException &&
                        (cause.responseCode == 403 || cause.responseCode == 410 || cause.responseCode == 404)
                    ) {
                        return true
                    }
                    cause = cause.cause?.takeIf { it !== cause }
                }
                return false
            }
        }
    }

    companion object {
        private const val TAG = "MusicaPlayback"
        private const val PLAYBACK_NOTIFICATION_CHANNEL_ID = "musica_playback_channel"
        private const val RESUMPTION_FALLBACK_NOTIFICATION_ID = 2041
        private const val RESUMPTION_RESOLVE_TIMEOUT_MS = 3_000L
        private const val MAX_RETRIES_PER_TRACK = 1
        private const val MAX_CONSECUTIVE_AUTO_SKIPS = 3
        private const val SLEEP_FADE_DURATION_MS = 3_000L
        private const val UPCOMING_TIMELINE_COUNT = 25
        private const val PREFETCH_AHEAD_COUNT = 3
        private const val TIMELINE_TOP_UP_THRESHOLD = 5
        private const val MAX_PAST_TIMELINE_ITEMS = 3
        private const val HISTORY_CHECKPOINT_INTERVAL_MS = 5_000L
        private const val IMMINENT_TRANSITION_WINDOW_MS = 5_000L
        private const val UPCOMING_ERROR_WINDOW_MS = 5_000L
        private const val CROSSFADE_ARM_LEAD_MS = 1_500L
        private const val AUTOPLAY_EMPTY_REFRESH_DELAY_MS = 2_000L
        private const val MAX_AUTOPLAY_EMPTY_REFRESHES = 1
        private const val AUTOPLAY_WATCHDOG_MS = 15_000L
        private const val MAX_RESOLVED_METADATA_ENTRIES = 256
        const val MUSICA_SCHEME = "musica"

        private const val LEGACY_CONTROLLER_PACKAGE = "android.media.session.MediaController"

        private val TRUSTED_SYSTEM_PACKAGES = setOf(
            "android",
            "com.android.systemui",
            "com.android.bluetooth",
            "com.google.android.bluetooth",
            "com.google.android.gms",
            "com.google.android.projection.gearhead",
            "com.android.car.media",
            "com.android.car.radio",
            "com.google.android.wearable.app",
            "com.google.android.apps.wear.companion",
            "com.samsung.android.app.watchmanager",
            "com.android.settings",
            "com.google.android.googlequicksearchbox",
        )

        internal enum class ControllerAccess {
            SELF,
            NOTIFICATION,
            TRUSTED_SYSTEM,
            REJECTED,
        }

        internal fun evaluateControllerAccess(
            controllerPackage: String,
            ownPackage: String,
            isMediaNotificationController: Boolean,
            uid: Int,
            ownUid: Int = Process.myUid(),
            isTrusted: Boolean = false,
            isAutomotive: Boolean = false,
            isAutoCompanion: Boolean = false,
            isPackageNameVerified: Boolean = false,
            isSystemApp: Boolean = false,
            sdkInt: Int = android.os.Build.VERSION.SDK_INT,
        ): ControllerAccess = when {
            isMediaNotificationController && uid == ownUid -> ControllerAccess.NOTIFICATION
            uid == ownUid && controllerPackage == ownPackage -> ControllerAccess.SELF
            isTrusted ||
                uid == Process.SYSTEM_UID ||
                (isPackageNameVerified && (isAutomotive || isAutoCompanion || (isSystemApp && controllerPackage in TRUSTED_SYSTEM_PACKAGES))) ||
                (sdkInt < android.os.Build.VERSION_CODES.P && uid == -1 && controllerPackage == LEGACY_CONTROLLER_PACKAGE) ->
                ControllerAccess.TRUSTED_SYSTEM
            else -> ControllerAccess.REJECTED
        }

        private fun isRemovableOutputDeviceType(type: Int): Boolean = when (type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioOutputRouter.TYPE_LINE_ANALOG,
            AudioOutputRouter.TYPE_AUX_LINE,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            -> true
            else -> (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P &&
                type == AudioDeviceInfo.TYPE_HEARING_AID) ||
                (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                    (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
        }

        private val restoreLock = Any()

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
            synchronized(restoreLock) {
                if (_uiState.value.currentSong != null || instance != null) return
                pendingRestoredSnapshot = snapshot
                var seeded = false
                _uiState.update { state ->
                    if (state.currentSong != null) return@update state
                    seeded = true
                    val validTiers = snapshot.queueTiers.size == snapshot.queue.size
                    val validIds = snapshot.queueEntryIds.size == snapshot.queue.size
                    val validPlayedFlags = snapshot.queuePlayedFlags.size == snapshot.queue.size
                    val items = snapshot.queue.mapIndexed { idx, s ->
                        QueueItem(
                            song = s,
                            tier = if (validTiers) snapshot.queueTiers[idx] else com.music.musica.core.model.QueueTier.CONTEXT,
                            entryId = if (validIds && snapshot.queueEntryIds[idx].isNotBlank()) {
                                snapshot.queueEntryIds[idx]
                            } else {
                                "restored_${s.videoId}_$idx"
                            },
                            playedInSession = validPlayedFlags && snapshot.queuePlayedFlags[idx],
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
                if (seeded) {
                    _progress.value = PlaybackProgress(
                        videoId = song.videoId,
                        positionMs = snapshot.positionMs.coerceAtLeast(0L),
                        durationMs = song.durationMs,
                        bufferedMs = 0L,
                    )
                }
            }
        }

        private fun consumePendingSnapshot(): LastPlayedSnapshot? = synchronized(restoreLock) {
            val snapshot = pendingRestoredSnapshot
            pendingRestoredSnapshot = null
            snapshot
        }

        internal fun clearErrorState() {
            _uiState.update { it.copy(errorMessage = null) }
        }

        internal fun clearStaticQueueState() {
            synchronized(restoreLock) {
                pendingRestoredSnapshot = null
                _uiState.update {
                    it.copy(
                        currentSong = null,
                        queue = emptyList(),
                        queueItems = emptyList(),
                        currentIndex = -1,
                        isPlaying = false,
                        isBuffering = false,
                        errorMessage = null,
                        playbackSourceLabel = null,
                        playbackSourceBrowseId = null,
                    )
                }
                _progress.value = PlaybackProgress()
            }
        }

        internal fun shouldKeepServiceAliveOnTaskRemoved(
            isPlaybackOngoing: Boolean,
            isPlaying: Boolean,
            playWhenReady: Boolean,
            playbackState: Int,
            playbackSuppressionReason: Int,
            mediaItemCount: Int,
        ): Boolean {
            if (!isPlaybackOngoing || mediaItemCount <= 0) return false
            if (isPlaying) return true
            if (!playWhenReady) return false
            return playbackState == Player.STATE_BUFFERING ||
                playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
        }

        internal fun updateSleepTimerState(remainingMs: Long?, afterTrack: Boolean) {
            _uiState.update { it.copy(sleepTimerRemainingMs = remainingMs, sleepAfterTrack = afterTrack) }
        }

        /**
         * Applies live in-memory EQ tuning while the user drags Tone Pad / faders / balance,
         * avoiding 200ms DataStore debounce lag so audio auditions smoothly in real time.
         */
        internal fun applyLiveEqualizerPreview(
            enabled: Boolean,
            curve: EqCurve,
            balance: Float,
        ) {
            val svc = instance ?: return
            svc.activeEqProcessor.setTuning(enabled = enabled, curve = curve, balance = balance)
            svc.standbyEqProcessor?.setTuning(enabled = enabled, curve = curve, balance = balance)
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
