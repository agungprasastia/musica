package com.music.musica.ui.viewmodel

import com.music.musica.BuildConfig
import com.music.musica.R
import com.music.musica.core.model.AppLanguage
import com.music.musica.core.model.AudioQuality
import com.music.musica.core.model.LyricsSourceId
import com.music.musica.core.model.PlayerTheme
import com.music.musica.core.model.ThemeMode
import com.music.musica.core.settings.UserSettings
import com.music.musica.data.backup.BackupImportMode
import com.music.musica.data.backup.BackupImportResult
import com.music.musica.data.backup.ParsedBackup
import com.music.musica.data.update.InstallLaunchResult
import com.music.musica.data.update.UpdateCheckResult
import com.music.musica.data.update.UpdateDownloadState
import com.music.musica.playback.EqCurve
import com.music.musica.playback.EqualizerMode
import com.music.musica.playback.EqualizerPreset
import com.music.musica.playback.MusicaPlaybackService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Constructor-injected state holder for user settings mutations, cache maintenance,
 * full JSON backup export/import, and in-app GitHub Releases auto-update flows.
 */
class SettingsAndUpdatesController(
    private val scope: CoroutineScope,
    private val port: SettingsAndUpdatesPort,
    private val player: PlayerPort,
    private val onLanguageChanged: (AppLanguage) -> Unit,
    private val getString: (Int, Array<out Any>) -> String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val eqPersistDebounceMs: Long = DEFAULT_EQ_PERSIST_DEBOUNCE_MS,
    private val onBackupReplaced: (AppLanguage) -> Unit = {},
    private val onLiveEqPreview: (enabled: Boolean, curve: EqCurve, balance: Float) -> Unit = { enabled, curve, balance ->
        MusicaPlaybackService.applyLiveEqualizerPreview(enabled, curve, balance)
    },
) {
    val availableUpdate = port.availableUpdate
    val updateDownloadState = port.updateDownloadState

    private val _checkingUpdate = MutableStateFlow(false)
    val checkingUpdate: StateFlow<Boolean> = _checkingUpdate.asStateFlow()

    private val _showUpdateDialog = MutableStateFlow(false)
    val showUpdateDialog: StateFlow<Boolean> = _showUpdateDialog.asStateFlow()

    private val _audioCacheBytes = MutableStateFlow(0L)
    val audioCacheBytes: StateFlow<Long> = _audioCacheBytes.asStateFlow()

    private val _downloadCacheBytes = MutableStateFlow(0L)
    val downloadCacheBytes: StateFlow<Long> = _downloadCacheBytes.asStateFlow()

    private val _pendingBackupImport = MutableStateFlow<ParsedBackup.FullV2?>(null)
    val pendingBackupImport: StateFlow<ParsedBackup.FullV2?> = _pendingBackupImport.asStateFlow()

    private val _backupNotice = MutableStateFlow<String?>(null)
    val backupNotice: StateFlow<String?> = _backupNotice.asStateFlow()

    fun setPendingBackupImport(parsed: ParsedBackup.FullV2) {
        _pendingBackupImport.value = parsed
    }

    fun clearPendingBackupImport() {
        _pendingBackupImport.value = null
    }

    fun postBackupNotice(message: String) {
        _backupNotice.value = message
    }

    fun consumeBackupNotice() {
        _backupNotice.value = null
    }

    private data class LiveEqOverlay(
        val enabled: Boolean? = null,
        val mode: EqualizerMode? = null,
        val focused: Boolean? = null,
        val toneX: Int? = null,
        val toneY: Int? = null,
        val bands: List<Float>? = null,
        val balance: Float? = null,
    ) {
        val isEmpty: Boolean
            get() = enabled == null &&
                mode == null &&
                focused == null &&
                toneX == null &&
                toneY == null &&
                bands == null &&
                balance == null
    }

    private val liveEqOverlay = MutableStateFlow(LiveEqOverlay())

    private fun mergeEqOverlay(base: UserSettings, ov: LiveEqOverlay): UserSettings =
        if (ov.isEmpty) {
            base
        } else {
            base.copy(
                equalizerEnabled = ov.enabled ?: base.equalizerEnabled,
                equalizerMode = ov.mode ?: base.equalizerMode,
                equalizerFocused = ov.focused ?: base.equalizerFocused,
                equalizerToneX = ov.toneX ?: base.equalizerToneX,
                equalizerToneY = ov.toneY ?: base.equalizerToneY,
                equalizerBands = ov.bands ?: base.equalizerBands,
                equalizerBalance = ov.balance ?: base.equalizerBalance,
            )
        }

    /**
     * Merged settings flow applying live in-memory EQ drag values immediately on top of
     * persisted DataStore settings so puck/fader/balance controls never snap back during the
     * 200ms persistence debounce window or while waiting for DataStore to re-emit.
     */
    val settings: StateFlow<UserSettings> = combine(port.settings, liveEqOverlay) { base, ov ->
        mergeEqOverlay(base, ov)
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = port.settings.value,
    )

    private var updateDownloadJob: Job? = null
    private var updateInstallJob: Job? = null
    private var eqBandsDebounceJob: Job? = null
    private var eqToneDebounceJob: Job? = null
    private var eqBalanceDebounceJob: Job? = null

    init {
        // Reconcile liveEqOverlay entries only after DataStore actually reflects the persisted values
        // so clearing an overlay field never flickers back to stale port.settings.value (L-22).
        scope.launch {
            port.settings.collect { base ->
                liveEqOverlay.update { ov ->
                    if (ov.isEmpty) {
                        ov
                    } else {
                        ov.copy(
                            enabled = ov.enabled?.takeUnless { it == base.equalizerEnabled },
                            mode = ov.mode?.takeUnless { it == base.equalizerMode },
                            focused = ov.focused?.takeUnless { it == base.equalizerFocused },
                            toneX = if (ov.toneX == base.equalizerToneX && ov.toneY == base.equalizerToneY && eqToneDebounceJob?.isActive != true) {
                                null
                            } else {
                                ov.toneX
                            },
                            toneY = if (ov.toneX == base.equalizerToneX && ov.toneY == base.equalizerToneY && eqToneDebounceJob?.isActive != true) {
                                null
                            } else {
                                ov.toneY
                            },
                            bands = if (ov.bands == base.equalizerBands && eqBandsDebounceJob?.isActive != true) {
                                null
                            } else {
                                ov.bands
                            },
                            balance = if (ov.balance == base.equalizerBalance && eqBalanceDebounceJob?.isActive != true) {
                                null
                            } else {
                                ov.balance
                            },
                        )
                    }
                }
            }
        }
    }

    private fun cancelAllEqDebounceJobs() {
        eqBandsDebounceJob?.cancel()
        eqToneDebounceJob?.cancel()
        eqBalanceDebounceJob?.cancel()
    }

    private fun pushLiveEqualizerPreview(overlaySnapshot: LiveEqOverlay = liveEqOverlay.value) {
        val preview = mergeEqOverlay(port.settings.value, overlaySnapshot)
        onLiveEqPreview(
            preview.equalizerEnabled,
            preview.toEqCurve(),
            preview.equalizerBalance,
        )
    }

    fun checkForUpdateOnLaunch() {
        scope.launch {
            port.clearStaleUpdateCache()
            port.checkForUpdate()
        }
    }

    fun refreshAudioCacheSize() {
        scope.launch(ioDispatcher) {
            _audioCacheBytes.value = port.streamCacheSizeBytes()
            _downloadCacheBytes.value = port.downloadCacheSizeBytes()
        }
    }

    fun completeOnboarding() { scope.launch { port.setOnboardingCompleted(true) } }
    fun dismissHomeSignInBanner() { scope.launch { port.setHomeSignInBannerDismissed(true) } }
    fun setThemeMode(mode: ThemeMode) = scope.launch { port.setThemeMode(mode) }
    fun setPlayerTheme(theme: PlayerTheme) = scope.launch { port.setPlayerTheme(theme) }
    fun setFullBleedCoverArt(enabled: Boolean) = scope.launch { port.setFullBleedCoverArt(enabled) }
    fun setShowVolumeSlider(enabled: Boolean) = scope.launch { port.setShowVolumeSlider(enabled) }
    fun setShowRemainingTime(enabled: Boolean) = scope.launch { port.setShowRemainingTime(enabled) }
    fun setBlurUnfocusedLyrics(enabled: Boolean) = scope.launch { port.setBlurUnfocusedLyrics(enabled) }
    fun setShowLyricsPreviewStrip(enabled: Boolean) = scope.launch { port.setShowLyricsPreviewStrip(enabled) }
    fun setSleepTimerFadeOut(enabled: Boolean) = scope.launch { port.setSleepTimerFadeOut(enabled) }

    fun setAudioCacheLimitMb(mb: Int) = scope.launch {
        port.setAudioCacheLimitMb(mb)
        withContext(ioDispatcher) {
            port.updateStreamCacheLimitMb(mb)
            _audioCacheBytes.value = port.streamCacheSizeBytes()
        }
    }

    fun setFrostedGlass(enabled: Boolean) = scope.launch { port.setFrostedGlass(enabled) }
    fun setGlassPerformanceMode(enabled: Boolean) = scope.launch { port.setGlassPerformanceMode(enabled) }
    fun setReduceAnimation(enabled: Boolean) = scope.launch { port.setReduceAnimation(enabled) }
    fun setHideTopPicks(hidden: Boolean) = scope.launch { port.setHideTopPicks(hidden) }
    fun setSyncPlaybackHistoryToYtm(enabled: Boolean) = scope.launch { port.setSyncPlaybackHistoryToYtm(enabled) }
    fun setCrossfadeSeconds(seconds: Int) = scope.launch { port.setCrossfadeSeconds(seconds) }

    fun setSkipSilence(enabled: Boolean) = scope.launch {
        port.setSkipSilence(enabled)
        player.setSkipSilence(enabled)
    }

    fun setAutoplay(enabled: Boolean) = scope.launch { port.setAutoplay(enabled) }

    fun setPlaybackSpeed(speed: Float) = scope.launch {
        port.setPlaybackSpeed(speed)
        player.setPlaybackSpeed(speed)
    }

    fun setWifiQuality(quality: AudioQuality) = scope.launch {
        port.setWifiQuality(quality)
        withContext(ioDispatcher) {
            port.clearStreamDiskCache()
            port.clearStreamCache()
            _audioCacheBytes.value = port.streamCacheSizeBytes()
        }
    }

    fun setCellularQuality(quality: AudioQuality) = scope.launch {
        port.setCellularQuality(quality)
        withContext(ioDispatcher) {
            port.clearStreamDiskCache()
            port.clearStreamCache()
            _audioCacheBytes.value = port.streamCacheSizeBytes()
        }
    }

    fun setDownloadQuality(quality: AudioQuality) = scope.launch { port.setDownloadQuality(quality) }

    fun setWifiOnlyDownloads(enabled: Boolean) = scope.launch {
        port.setWifiOnlyDownloads(enabled)
        port.applyWifiOnlyRequirement(enabled)
    }

    fun setPreferWordLyrics(prefer: Boolean) = scope.launch { port.setPreferWordSyncedLyrics(prefer) }
    fun setTranslationLanguage(languageCode: String) = scope.launch { port.setTranslationLanguage(languageCode) }
    fun setShowLyricsCardLogo(show: Boolean) = scope.launch { port.setShowLyricsCardLogo(show) }

    fun setEqualizerEnabled(enabled: Boolean) = scope.launch {
        val updated = liveEqOverlay.updateAndGetCompat { it.copy(enabled = enabled) }
        pushLiveEqualizerPreview(updated)
        port.setEqualizerEnabled(enabled)
    }

    fun setEqualizerMode(mode: EqualizerMode) = scope.launch {
        val updated = liveEqOverlay.updateAndGetCompat { it.copy(mode = mode) }
        pushLiveEqualizerPreview(updated)
        port.setEqualizerMode(mode)
    }

    fun setEqualizerTone(x: Int, y: Int) {
        val updated = liveEqOverlay.updateAndGetCompat { it.copy(toneX = x, toneY = y) }
        pushLiveEqualizerPreview(updated)
        eqToneDebounceJob?.cancel()
        eqToneDebounceJob = scope.launch {
            if (eqPersistDebounceMs > 0L) delay(eqPersistDebounceMs)
            port.setEqualizerTone(x, y)
            if (port.settings.value.equalizerToneX == x && port.settings.value.equalizerToneY == y) {
                liveEqOverlay.update { ov ->
                    if (ov.toneX == x && ov.toneY == y) ov.copy(toneX = null, toneY = null) else ov
                }
            }
        }
    }

    fun setEqualizerFocused(focused: Boolean) = scope.launch {
        val updated = liveEqOverlay.updateAndGetCompat { it.copy(focused = focused) }
        pushLiveEqualizerPreview(updated)
        port.setEqualizerFocused(focused)
    }

    fun setEqualizerBalance(balance: Float) {
        val updated = liveEqOverlay.updateAndGetCompat { it.copy(balance = balance) }
        pushLiveEqualizerPreview(updated)
        eqBalanceDebounceJob?.cancel()
        eqBalanceDebounceJob = scope.launch {
            if (eqPersistDebounceMs > 0L) delay(eqPersistDebounceMs)
            port.setEqualizerBalance(balance)
            if (port.settings.value.equalizerBalance == balance) {
                liveEqOverlay.update { ov ->
                    if (ov.balance == balance) ov.copy(balance = null) else ov
                }
            }
        }
    }

    fun setEqualizerBands(bands: List<Float>) {
        val snapshot = bands.toList()
        val updated = liveEqOverlay.updateAndGetCompat { it.copy(bands = snapshot) }
        pushLiveEqualizerPreview(updated)
        eqBandsDebounceJob?.cancel()
        eqBandsDebounceJob = scope.launch {
            if (eqPersistDebounceMs > 0L) delay(eqPersistDebounceMs)
            port.setEqualizerBands(snapshot)
            if (port.settings.value.equalizerBands == snapshot) {
                liveEqOverlay.update { ov ->
                    if (ov.bands == snapshot) ov.copy(bands = null) else ov
                }
            }
        }
    }

    fun setEqualizerPreset(preset: EqualizerPreset) = scope.launch {
        if (preset == EqualizerPreset.CUSTOM) return@launch
        eqBandsDebounceJob?.cancel()
        val updated = liveEqOverlay.updateAndGetCompat {
            it.copy(bands = preset.bands)
        }
        pushLiveEqualizerPreview(updated)
        port.setEqualizerPreset(preset)
    }

    private inline fun MutableStateFlow<LiveEqOverlay>.updateAndGetCompat(
        transform: (LiveEqOverlay) -> LiveEqOverlay,
    ): LiveEqOverlay {
        while (true) {
            val prev = value
            val next = transform(prev)
            if (compareAndSet(prev, next)) return next
        }
    }

    fun toggleLyricsSource(src: LyricsSourceId, enabled: Boolean) = scope.launch {
        port.toggleLyricsSource(src, enabled)
    }

    fun moveLyricsSourceUp(src: LyricsSourceId) = scope.launch {
        val order = port.settings.value.lyricsSourceOrder.toMutableList()
        val idx = order.indexOf(src)
        if (idx > 0) {
            order.removeAt(idx)
            order.add(idx - 1, src)
            port.setLyricsSourceOrder(order)
        }
    }

    fun setAppLanguage(language: AppLanguage) = scope.launch {
        port.setAppLanguage(language)
        port.clearBrowseCache()
        onLanguageChanged(language)
    }

    fun clearAudioCache() {
        scope.launch(ioDispatcher) {
            port.clearStreamDiskCache()
            port.clearStreamCache()
            _audioCacheBytes.value = port.streamCacheSizeBytes()
        }
    }

    fun clearImageCache() {
        scope.launch(ioDispatcher) { port.clearImageCache() }
    }

    suspend fun exportFullBackupJson(): String = port.exportFullBackupJson(port.settings.value)

    suspend fun importBackupJson(
        raw: String,
        mode: BackupImportMode = BackupImportMode.MERGE,
    ): BackupImportResult {
        val prevLanguage = port.settings.value.appLanguage
        val result = withContext(ioDispatcher) { port.importBackupJson(raw, mode) }
        handlePostBackupImport(result, mode, prevLanguage)
        return result
    }

    suspend fun importParsedBackup(
        parsed: ParsedBackup,
        mode: BackupImportMode = BackupImportMode.MERGE,
    ): BackupImportResult {
        val prevLanguage = port.settings.value.appLanguage
        val result = withContext(ioDispatcher) { port.importParsedBackup(parsed, mode) }
        handlePostBackupImport(result, mode, prevLanguage)
        return result
    }

    private fun handlePostBackupImport(
        result: BackupImportResult,
        mode: BackupImportMode,
        prevLanguage: AppLanguage,
    ) {
        if (result is BackupImportResult.Success) {
            cancelAllEqDebounceJobs()
            liveEqOverlay.value = LiveEqOverlay()
            if (mode == BackupImportMode.REPLACE) {
                onBackupReplaced(result.restoredLanguage)
            } else if (result.restoredLanguage != prevLanguage) {
                onLanguageChanged(result.restoredLanguage)
            }
        }
    }

    fun checkForUpdatesManually(onMessage: (String) -> Unit) {
        if (_checkingUpdate.value) return
        scope.launch {
            _checkingUpdate.value = true
            try {
                when (val result = port.checkForUpdate()) {
                    is UpdateCheckResult.Available -> _showUpdateDialog.value = true
                    UpdateCheckResult.UpToDate -> {
                        onMessage(getString(R.string.update_up_to_date, arrayOf(BuildConfig.VERSION_NAME)))
                    }
                    is UpdateCheckResult.Failed -> onMessage(result.message)
                }
            } finally {
                _checkingUpdate.value = false
            }
        }
    }

    fun openUpdateDialog() {
        if (availableUpdate.value != null) _showUpdateDialog.value = true
    }

    fun dismissUpdateDialog() {
        val currentState = updateDownloadState.value
        if (currentState !is UpdateDownloadState.Downloading && currentState !is UpdateDownloadState.Verifying) {
            _showUpdateDialog.value = false
        }
    }

    fun downloadAvailableUpdate() {
        val info = availableUpdate.value ?: return
        if (updateDownloadJob?.isActive == true) return
        updateDownloadJob = scope.launch { port.downloadUpdateApk(info) }
    }

    fun cancelUpdateDownload() {
        port.cancelUpdateDownload()
        updateDownloadJob?.cancel()
        updateDownloadJob = null
    }

    fun installDownloadedUpdate(
        onPermissionNeeded: () -> Unit,
        onFailed: () -> Unit,
    ) {
        val ready = updateDownloadState.value as? UpdateDownloadState.Ready ?: return
        if (updateInstallJob?.isActive == true) return
        updateInstallJob = scope.launch {
            when (port.installUpdateApkAsync(ready.file, ready.sha256)) {
                InstallLaunchResult.LAUNCHED_INSTALLER -> Unit
                InstallLaunchResult.NEEDS_INSTALL_PERMISSION -> onPermissionNeeded()
                InstallLaunchResult.FAILED -> onFailed()
            }
        }
    }

    companion object {
        internal const val DEFAULT_EQ_PERSIST_DEBOUNCE_MS = 200L
    }
}
