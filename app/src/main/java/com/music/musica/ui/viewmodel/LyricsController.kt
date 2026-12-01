package com.music.musica.ui.viewmodel

import com.music.musica.R
import com.music.musica.core.model.LyricsSourceId
import com.music.musica.core.model.Song
import com.music.musica.core.model.UiState
import com.music.musica.core.settings.UserSettings
import com.music.musica.data.lyrics.LyricLine
import com.music.musica.data.lyrics.LyricsDisplayMode
import com.music.musica.data.lyrics.LyricsProviderStatus
import com.music.musica.data.lyrics.LyricsQuery
import com.music.musica.data.lyrics.LyricsResult
import com.music.musica.data.lyrics.LyricsTranslationEngine
import com.music.musica.data.lyrics.LyricsTranslationOutcome
import com.music.musica.playback.PlayerUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Constructor-injected state holder for multi-provider lyrics fetching, manual provider
 * switching, timing offset adjustments, and romanization/translation sub-lines.
 */
class LyricsController(
    private val scope: CoroutineScope,
    private val port: LyricsPort,
    private val playerState: StateFlow<PlayerUiState>,
    private val settings: StateFlow<UserSettings>,
    private val getString: (Int, Array<out Any>) -> String,
) {
    private val _lyricsState = MutableStateFlow<UiState<LyricsResult?>>(UiState.Success(null))
    val lyricsState: StateFlow<UiState<LyricsResult?>> = _lyricsState.asStateFlow()

    private val _providerStatuses = MutableStateFlow<Map<LyricsSourceId, LyricsProviderStatus>>(emptyMap())
    val providerStatuses: StateFlow<Map<LyricsSourceId, LyricsProviderStatus>> = _providerStatuses.asStateFlow()

    private val providerResults = ConcurrentHashMap<LyricsSourceId, LyricsResult>()
    private var activeVideoId: String? = null
    private var lyricsJob: Job? = null
    private var singleProviderJob: Job? = null

    private val _displayMode = MutableStateFlow(LyricsDisplayMode.ORIGINAL)
    val displayMode: StateFlow<LyricsDisplayMode> = _displayMode.asStateFlow()

    private val _subLines = MutableStateFlow<List<LyricLine>?>(null)
    val subLines: StateFlow<List<LyricLine>?> = _subLines.asStateFlow()

    private val _translationLoading = MutableStateFlow(false)
    val translationLoading: StateFlow<Boolean> = _translationLoading.asStateFlow()

    private val _translationNotice = MutableStateFlow<String?>(null)
    val translationNotice: StateFlow<String?> = _translationNotice.asStateFlow()

    private var translationJob: Job? = null
    private var noticeClearJob: Job? = null

    init {
        scope.launch {
            playerState
                .map { it.currentSong }
                .distinctUntilChanged { old, new -> old?.videoId == new?.videoId }
                .collect { song ->
                    if (song == null) {
                        _lyricsState.value = UiState.Success(null)
                    } else {
                        loadLyricsFor(song, forceSource = null)
                    }
                }
        }
    }

    fun loadLyricsFor(song: Song, forceSource: LyricsSourceId? = null) {
        lyricsJob?.cancel()
        singleProviderJob?.cancel()
        resetTranslationState()

        if (activeVideoId != song.videoId) {
            activeVideoId = song.videoId
            providerResults.clear()
            _providerStatuses.value = emptyMap()
        }

        _lyricsState.value = UiState.Loading
        lyricsJob = scope.launch {
            val s = settings.value
            val query = LyricsQuery(
                videoId = song.videoId,
                title = song.title,
                artist = song.artists.firstOrNull()?.name ?: song.artistText,
                album = song.album?.name,
                durationMs = song.durationMs,
            )
            val outcome = port.fetchLyricsDetailed(
                query = query,
                enabledSources = s.enabledLyricsSources,
                priorityOrder = s.lyricsSourceOrder,
                preferWordSynced = s.preferWordSyncedLyrics,
                forceSource = forceSource,
                onProviderStatus = { src, status, res ->
                    if (activeVideoId == song.videoId) {
                        if (res != null) providerResults[src] = res
                        _providerStatuses.update { it + (src to status) }
                    }
                },
            )
            if (activeVideoId == song.videoId) {
                val result = outcome.result
                if (result != null) {
                    providerResults[result.source] = result
                    _providerStatuses.update { it + (result.source to LyricsProviderStatus.FOUND) }
                    _lyricsState.value = UiState.Success(result)
                } else if (outcome.allFailedDueToTransport) {
                    _lyricsState.value = UiState.Error(
                        message = getString(R.string.lyrics_load_error, emptyArray()),
                        cause = outcome.lastError,
                    )
                } else {
                    _lyricsState.value = UiState.Success(null)
                }
            }
        }
    }

    fun retryLyrics() {
        val currentSong = playerState.value.currentSong ?: return
        loadLyricsFor(currentSong, forceSource = null)
    }

    fun selectOrFetchProvider(song: Song, source: LyricsSourceId) {
        lyricsJob?.cancel()
        val cached = providerResults[source]
        if (cached != null && activeVideoId == song.videoId) {
            singleProviderJob?.cancel()
            resetTranslationState()
            val curOffset = (_lyricsState.value as? UiState.Success)?.data?.offsetMs ?: cached.offsetMs
            val applied = cached.copy(offsetMs = curOffset)
            _lyricsState.value = UiState.Success(applied)
            scope.launch { port.persistSelection(song.videoId, applied) }
            return
        }
        singleProviderJob?.cancel()
        _providerStatuses.update { it + (source to LyricsProviderStatus.FETCHING) }
        singleProviderJob = scope.launch {
            try {
                val query = LyricsQuery(
                    videoId = song.videoId,
                    title = song.title,
                    artist = song.artists.firstOrNull()?.name ?: song.artistText,
                    album = song.album?.name,
                    durationMs = song.durationMs,
                )
                val fetched = port.fetchSingleProvider(query, source)
                if (activeVideoId != song.videoId) return@launch
                if (fetched != null) {
                    val curOffset = (_lyricsState.value as? UiState.Success)?.data?.offsetMs ?: 0L
                    val applied = fetched.copy(offsetMs = curOffset)
                    providerResults[source] = applied
                    _providerStatuses.update { it + (source to LyricsProviderStatus.FOUND) }
                    resetTranslationState()
                    _lyricsState.value = UiState.Success(applied)
                    port.persistSelection(song.videoId, applied)
                } else {
                    _providerStatuses.update { it + (source to LyricsProviderStatus.NOT_FOUND) }
                }
            } catch (ce: CancellationException) {
                if (activeVideoId == song.videoId &&
                    _providerStatuses.value[source] == LyricsProviderStatus.FETCHING
                ) {
                    _providerStatuses.update { it + (source to LyricsProviderStatus.NOT_FETCHED) }
                }
                throw ce
            }
        }
    }

    fun toggleRomanization() {
        val currentSong = playerState.value.currentSong ?: return
        val currentLines = (_lyricsState.value as? UiState.Success)?.data?.lines.orEmpty()
        if (currentLines.isEmpty()) return

        if (_displayMode.value == LyricsDisplayMode.ROMANIZED) {
            resetTranslationState()
            return
        }

        translationJob?.cancel()
        _displayMode.value = LyricsDisplayMode.ROMANIZED
        _subLines.value = null
        _translationLoading.value = true
        _translationNotice.value = getString(R.string.lyrics_romanizing, emptyArray())

        translationJob = scope.launch {
            val outcome = port.romanize(currentSong.videoId, currentLines)
            _translationLoading.value = false
            when (outcome) {
                is LyricsTranslationOutcome.Success -> {
                    _subLines.value = outcome.lines
                    _translationNotice.value = getString(R.string.lyrics_romanized, emptyArray())
                }
                LyricsTranslationOutcome.AlreadyRomanized -> {
                    _displayMode.value = LyricsDisplayMode.ORIGINAL
                    _subLines.value = null
                    _translationNotice.value = getString(R.string.lyrics_already_romanized, emptyArray())
                    scheduleTransientNoticeClear()
                }
                is LyricsTranslationOutcome.AlreadyInTargetLanguage,
                is LyricsTranslationOutcome.Failure,
                -> {
                    _displayMode.value = LyricsDisplayMode.ORIGINAL
                    _subLines.value = null
                    _translationNotice.value = getString(R.string.lyrics_translation_failed, emptyArray())
                    scheduleTransientNoticeClear()
                }
            }
        }
    }

    fun toggleTranslation() {
        val currentSong = playerState.value.currentSong ?: return
        val currentLines = (_lyricsState.value as? UiState.Success)?.data?.lines.orEmpty()
        if (currentLines.isEmpty()) return

        if (_displayMode.value == LyricsDisplayMode.TRANSLATED) {
            resetTranslationState()
            return
        }

        translationJob?.cancel()
        val s = settings.value
        val targetCode = LyricsTranslationEngine.resolveTargetLanguageCode(
            explicitSetting = s.translationLanguage,
            appLanguageTag = s.appLanguage.tag,
        )
        val targetLang = LyricsTranslationEngine.LANGUAGES.firstOrNull { it.code.equals(targetCode, ignoreCase = true) }
        val targetName = targetLang?.displayName() ?: Locale.forLanguageTag(targetCode).displayName.ifBlank { targetCode }

        _displayMode.value = LyricsDisplayMode.TRANSLATED
        _subLines.value = null
        _translationLoading.value = true
        _translationNotice.value = getString(R.string.lyrics_translating_to, arrayOf(targetName))

        translationJob = scope.launch {
            val outcome = port.translate(currentSong.videoId, currentLines, targetCode, targetName)
            _translationLoading.value = false
            when (outcome) {
                is LyricsTranslationOutcome.Success -> {
                    _subLines.value = outcome.lines
                    _translationNotice.value = getString(R.string.lyrics_translated_to, arrayOf(targetName))
                }
                is LyricsTranslationOutcome.AlreadyInTargetLanguage -> {
                    _displayMode.value = LyricsDisplayMode.ORIGINAL
                    _subLines.value = null
                    _translationNotice.value = getString(R.string.lyrics_already_in_language, arrayOf(outcome.targetDisplayName))
                    scheduleTransientNoticeClear()
                }
                LyricsTranslationOutcome.AlreadyRomanized,
                is LyricsTranslationOutcome.Failure,
                -> {
                    _displayMode.value = LyricsDisplayMode.ORIGINAL
                    _subLines.value = null
                    _translationNotice.value = getString(R.string.lyrics_translation_failed, emptyArray())
                    scheduleTransientNoticeClear()
                }
            }
        }
    }

    fun updateOffset(offsetMs: Long) {
        val clamped = offsetMs.coerceIn(-5_000L, 5_000L)
        val song = playerState.value.currentSong ?: return
        val current = (_lyricsState.value as? UiState.Success)?.data ?: return
        _lyricsState.value = UiState.Success(current.copy(offsetMs = clamped))
        scope.launch { port.saveOffset(song.videoId, clamped) }
    }

    private fun scheduleTransientNoticeClear() {
        noticeClearJob?.cancel()
        noticeClearJob = scope.launch {
            delay(4_000L)
            if (_displayMode.value == LyricsDisplayMode.ORIGINAL && !_translationLoading.value) {
                _translationNotice.value = null
            }
        }
    }

    private fun resetTranslationState() {
        translationJob?.cancel()
        noticeClearJob?.cancel()
        _displayMode.value = LyricsDisplayMode.ORIGINAL
        _subLines.value = null
        _translationLoading.value = false
        _translationNotice.value = null
    }
}
