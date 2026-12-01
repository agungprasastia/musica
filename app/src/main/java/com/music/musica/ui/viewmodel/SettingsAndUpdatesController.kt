package com.music.musica.ui.viewmodel

import com.music.musica.BuildConfig
import com.music.musica.R
import com.music.musica.core.model.AppLanguage
import com.music.musica.core.model.AudioQuality
import com.music.musica.core.model.LyricsSourceId
import com.music.musica.core.model.PlayerTheme
import com.music.musica.core.model.ThemeMode
import com.music.musica.data.backup.BackupImportMode
import com.music.musica.data.backup.BackupImportResult
import com.music.musica.data.update.InstallLaunchResult
import com.music.musica.data.update.UpdateCheckResult
import com.music.musica.data.update.UpdateDownloadState
import com.music.musica.playback.EqualizerMode
import com.music.musica.playback.EqualizerPreset
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    private val onLanguageChanged: () -> Unit,
    private val getString: (Int, Array<out Any>) -> String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val eqPersistDebounceMs: Long = DEFAULT_EQ_PERSIST_DEBOUNCE_MS,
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

    private var updateDownloadJob: Job? = null
    private var eqBandsDebounceJob: Job? = null
    private var eqToneDebounceJob: Job? = null
    private var eqBalanceDebounceJob: Job? = null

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
        port.clearStreamCache()
    }

    fun setCellularQuality(quality: AudioQuality) = scope.launch {
        port.setCellularQuality(quality)
        port.clearStreamCache()
    }

    fun setDownloadQuality(quality: AudioQuality) = scope.launch { port.setDownloadQuality(quality) }

    fun setWifiOnlyDownloads(enabled: Boolean) = scope.launch {
        port.setWifiOnlyDownloads(enabled)
        port.applyWifiOnlyRequirement(enabled)
    }

    fun setPreferWordLyrics(prefer: Boolean) = scope.launch { port.setPreferWordSyncedLyrics(prefer) }
    fun setTranslationLanguage(languageCode: String) = scope.launch { port.setTranslationLanguage(languageCode) }
    fun setShowLyricsCardLogo(show: Boolean) = scope.launch { port.setShowLyricsCardLogo(show) }
    fun setEqualizerEnabled(enabled: Boolean) = scope.launch { port.setEqualizerEnabled(enabled) }

    fun setEqualizerMode(mode: EqualizerMode) = scope.launch {
        eqBandsDebounceJob?.cancel()
        eqToneDebounceJob?.cancel()
        port.setEqualizerMode(mode)
    }

    fun setEqualizerTone(x: Int, y: Int) {
        eqToneDebounceJob?.cancel()
        eqToneDebounceJob = scope.launch {
            if (eqPersistDebounceMs > 0L) delay(eqPersistDebounceMs)
            port.setEqualizerTone(x, y)
        }
    }

    fun setEqualizerFocused(focused: Boolean) = scope.launch { port.setEqualizerFocused(focused) }

    fun setEqualizerBalance(balance: Float) {
        eqBalanceDebounceJob?.cancel()
        eqBalanceDebounceJob = scope.launch {
            if (eqPersistDebounceMs > 0L) delay(eqPersistDebounceMs)
            port.setEqualizerBalance(balance)
        }
    }

    fun setEqualizerBands(bands: List<Float>) {
        val snapshot = bands.toList()
        eqBandsDebounceJob?.cancel()
        eqBandsDebounceJob = scope.launch {
            if (eqPersistDebounceMs > 0L) delay(eqPersistDebounceMs)
            port.setEqualizerBands(snapshot)
        }
    }

    fun setEqualizerPreset(preset: EqualizerPreset) = scope.launch {
        eqBandsDebounceJob?.cancel()
        eqToneDebounceJob?.cancel()
        port.setEqualizerPreset(preset)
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
        onLanguageChanged()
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
    ): BackupImportResult = port.importBackupJson(raw, mode)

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
        when (port.installUpdateApk(ready.file, ready.sha256)) {
            InstallLaunchResult.LAUNCHED_INSTALLER -> Unit
            InstallLaunchResult.NEEDS_INSTALL_PERMISSION -> onPermissionNeeded()
            InstallLaunchResult.FAILED -> onFailed()
        }
    }

    companion object {
        internal const val DEFAULT_EQ_PERSIST_DEBOUNCE_MS = 200L
    }
}
