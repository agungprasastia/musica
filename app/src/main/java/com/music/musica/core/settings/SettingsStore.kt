package com.music.musica.core.settings

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.compose.runtime.Immutable
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.music.musica.core.model.AppLanguage
import com.music.musica.core.model.AudioQuality
import com.music.musica.core.model.LyricsSourceId
import com.music.musica.core.model.PlayerTheme
import com.music.musica.core.model.RepeatMode
import com.music.musica.core.model.ThemeMode
import com.music.musica.playback.EqCurve
import com.music.musica.playback.EqLayout
import com.music.musica.playback.EqualizerMode
import com.music.musica.playback.EqualizerPreset
import com.music.musica.playback.manualCurve
import com.music.musica.playback.toneCurve
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.IOException

private fun Float.finiteCoerceIn(min: Float, max: Float, fallback: Float): Float =
    if (isFinite()) coerceIn(min, max) else fallback

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "musica_settings",
    corruptionHandler = ReplaceFileCorruptionHandler {
        emptyPreferences()
    },
)

@Immutable
@Serializable
data class UserSettings(
    val onboardingCompleted: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val playerTheme: PlayerTheme = PlayerTheme.DEFAULT,
    val fullBleedCoverArt: Boolean = true,
    val showVolumeSlider: Boolean = true,
    val showRemainingTime: Boolean = true,
    val blurUnfocusedLyrics: Boolean = true,
    val showLyricsPreviewStrip: Boolean = true,
    val sleepTimerFadeOut: Boolean = true,
    val audioCacheLimitMb: Int = 512,
    val frostedGlassEnabled: Boolean = true,
    val glassPerformanceMode: Boolean = false,
    val reduceAnimation: Boolean = false,
    val hideTopPicks: Boolean = false,
    val homeSignInBannerDismissed: Boolean = false,
    val appLanguage: AppLanguage = AppLanguage.SYSTEM,
    val wifiQuality: AudioQuality = AudioQuality.MAX,
    val cellularQuality: AudioQuality = AudioQuality.MEDIUM,
    val downloadQuality: AudioQuality = AudioQuality.HIGH,
    val wifiOnlyDownloads: Boolean = false,
    val syncPlaybackHistoryToYtm: Boolean = true,
    val crossfadeSeconds: Int = 0,
    val skipSilence: Boolean = false,
    val autoplayEnabled: Boolean = true,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val playbackSpeed: Float = 1.0f,
    val preferWordSyncedLyrics: Boolean = true,
    val enabledLyricsSources: Set<LyricsSourceId> = LyricsSourceId.entries.toSet(),
    val lyricsSourceOrder: List<LyricsSourceId> = LyricsSourceId.entries.toList(),
    val translationLanguage: String = "",
    val showLyricsCardLogo: Boolean = true,
    val equalizerEnabled: Boolean = false,
    val equalizerMode: EqualizerMode = EqualizerMode.DYNAMIC,
    val equalizerToneX: Int = 0,
    val equalizerToneY: Int = 0,
    val equalizerFocused: Boolean = false,
    val equalizerBalance: Float = 0f,
    val equalizerBands: List<Float> = EqualizerPreset.FLAT.bands,
    val memberSinceMs: Long = 0L,
) {
    val equalizerPreset: EqualizerPreset
        get() = EqualizerPreset.matching(equalizerBands)

    fun toEqCurve(): EqCurve = when (equalizerMode) {
        EqualizerMode.DYNAMIC -> toneCurve(equalizerToneX, equalizerToneY, equalizerFocused)
        EqualizerMode.MANUAL -> manualCurve(equalizerBands)
    }
}

internal interface WifiOnlyDownloadsMirror {
    fun hasValue(): Boolean
    fun read(defaultWhenUnset: Boolean): Boolean
    fun write(enabled: Boolean)
}

private class SharedPrefsWifiOnlyMirror(
    private val prefs: SharedPreferences,
) : WifiOnlyDownloadsMirror {
    override fun hasValue(): Boolean = prefs.contains(SettingsStore.KEY_WIFI_ONLY_MIRROR)
    override fun read(defaultWhenUnset: Boolean): Boolean =
        if (prefs.contains(SettingsStore.KEY_WIFI_ONLY_MIRROR)) {
            prefs.getBoolean(SettingsStore.KEY_WIFI_ONLY_MIRROR, defaultWhenUnset)
        } else {
            defaultWhenUnset
        }

    @SuppressLint("ApplySharedPref")
    override fun write(enabled: Boolean) {
        prefs.edit(commit = true) { putBoolean(SettingsStore.KEY_WIFI_ONLY_MIRROR, enabled) }
    }
}

class SettingsStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val wifiOnlyMirror: WifiOnlyDownloadsMirror? = null,
    private val maxIoReadRetries: Int = DEFAULT_IO_READ_RETRIES,
    private val ioRetryDelayMs: Long = DEFAULT_IO_RETRY_DELAY_MS,
) {
    constructor(context: Context) : this(
        dataStore = context.settingsDataStore,
        wifiOnlyMirror = SharedPrefsWifiOnlyMirror(
            context.applicationContext.getSharedPreferences(DOWNLOAD_PREFS_NAME, Context.MODE_PRIVATE),
        ),
    )

    private val wifiOnlyMirrorLock = Any()
    private val wifiOnlyWriteMutex = Mutex()

    private fun syncWifiOnlyMirror(enabled: Boolean) {
        val mirror = wifiOnlyMirror ?: return
        synchronized(wifiOnlyMirrorLock) {
            if (!mirror.hasValue() || mirror.read(defaultWhenUnset = !enabled) != enabled) {
                mirror.write(enabled)
            }
        }
    }

    /** Seeds the mirror only if unset so cold Flow.map emissions can never clobber a newer write. */
    private fun seedWifiOnlyMirrorIfUnset(enabled: Boolean) {
        val mirror = wifiOnlyMirror ?: return
        synchronized(wifiOnlyMirrorLock) {
            if (!mirror.hasValue()) {
                mirror.write(enabled)
            }
        }
    }

    /**
     * Synchronous read of the `wifiOnlyDownloads` SharedPreferences mirror so cold-start
     * download services never fail open before DataStore finishes its async disk load.
     * Defaults fail-closed (`true`) when the mirror has not yet been seeded.
     */
    fun readWifiOnlyDownloadsSync(defaultWhenUnset: Boolean = true): Boolean =
        wifiOnlyMirror?.read(defaultWhenUnset) ?: defaultWhenUnset

    fun writeWifiOnlyDownloadsSync(enabled: Boolean) {
        syncWifiOnlyMirror(enabled)
    }

    private object Keys {
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val PLAYER_THEME = stringPreferencesKey("player_theme")
        val FULL_BLEED_COVER = booleanPreferencesKey("full_bleed_cover")
        val SHOW_VOLUME_SLIDER = booleanPreferencesKey("show_volume_slider")
        val SHOW_REMAINING_TIME = booleanPreferencesKey("show_remaining_time")
        val BLUR_UNFOCUSED_LYRICS = booleanPreferencesKey("blur_unfocused_lyrics")
        val SHOW_LYRICS_PREVIEW = booleanPreferencesKey("show_lyrics_preview")
        val SLEEP_FADE_OUT = booleanPreferencesKey("sleep_fade_out")
        val AUDIO_CACHE_LIMIT_MB = intPreferencesKey("audio_cache_limit_mb")
        val FROSTED_GLASS = booleanPreferencesKey("frosted_glass")
        val GLASS_PERFORMANCE_MODE = booleanPreferencesKey("glass_performance_mode")
        val REDUCE_ANIMATION = booleanPreferencesKey("reduce_animation")
        val HIDE_TOP_PICKS = booleanPreferencesKey("hide_top_picks")
        val HOME_SIGNIN_BANNER_DISMISSED = booleanPreferencesKey("home_signin_banner_dismissed")
        val APP_LANGUAGE = stringPreferencesKey("app_language")
        val WIFI_QUALITY = stringPreferencesKey("wifi_quality")
        val CELLULAR_QUALITY = stringPreferencesKey("cellular_quality")
        val DOWNLOAD_QUALITY = stringPreferencesKey("download_quality")
        val WIFI_ONLY_DOWNLOADS = booleanPreferencesKey("wifi_only_downloads")
        val SYNC_PLAYBACK_HISTORY_YTM = booleanPreferencesKey("sync_playback_history_ytm")
        val CROSSFADE_SECONDS = intPreferencesKey("crossfade_seconds")
        val SKIP_SILENCE = booleanPreferencesKey("skip_silence")
        val AUTOPLAY = booleanPreferencesKey("autoplay")
        val SHUFFLE_ENABLED = booleanPreferencesKey("shuffle_enabled")
        val REPEAT_MODE = stringPreferencesKey("repeat_mode")
        val PLAYBACK_SPEED = floatPreferencesKey("playback_speed")
        val PREFER_WORD_LYRICS = booleanPreferencesKey("prefer_word_lyrics")
        val ENABLED_LYRICS = stringPreferencesKey("enabled_lyrics")
        val LYRICS_ORDER = stringPreferencesKey("lyrics_order")
        val TRANSLATION_LANGUAGE = stringPreferencesKey("translation_language")
        val SHOW_LYRICS_CARD_LOGO = booleanPreferencesKey("show_lyrics_card_logo")
        val LYRICS_SOURCES_MIGRATED_V2 = booleanPreferencesKey("lyrics_sources_v2")
        val EQ_ENABLED = booleanPreferencesKey("eq_enabled")
        val EQ_MODE = stringPreferencesKey("eq_mode")
        val EQ_TONE_X = intPreferencesKey("eq_tone_x")
        val EQ_TONE_Y = intPreferencesKey("eq_tone_y")
        val EQ_FOCUSED = booleanPreferencesKey("eq_focused")
        val EQ_BALANCE = floatPreferencesKey("eq_balance")
        val EQ_BANDS = stringPreferencesKey("eq_bands")
        val MEMBER_SINCE_MS = longPreferencesKey("member_since_ms")
    }

    val settings: Flow<UserSettings> = dataStore.data
        .map { prefs -> prefs to true }
        .retryWhen { cause, attempt ->
            if (cause is IOException && attempt < maxIoReadRetries) {
                emit(emptyPreferences() to false)
                if (ioRetryDelayMs > 0L) delay(ioRetryDelayMs * (attempt + 1))
                true
            } else {
                false
            }
        }
        .catch { err ->
            if (err is IOException) {
                emit(emptyPreferences() to false)
            } else {
                throw err
            }
        }
        .map { (prefs, isPersisted) ->
            val wifiOnly = if (isPersisted) {
                val persisted = prefs[Keys.WIFI_ONLY_DOWNLOADS]
                if (persisted != null) {
                    persisted.also { seedWifiOnlyMirrorIfUnset(it) }
                } else {
                    // Preserve mirror if DataStore was reset by corruption handler before user toggled again
                    val mirrored = wifiOnlyMirror?.takeIf { it.hasValue() }?.read(defaultWhenUnset = false)
                    (mirrored ?: false).also { seedWifiOnlyMirrorIfUnset(it) }
                }
            } else {
                wifiOnlyMirror?.takeIf { it.hasValue() }?.read(defaultWhenUnset = true) ?: false
            }
            val enabledRaw = prefs[Keys.ENABLED_LYRICS]
        val migratedV2 = prefs[Keys.LYRICS_SOURCES_MIGRATED_V2] ?: false
        val enabledLyrics = if (enabledRaw == null) {
            LyricsSourceId.entries.toSet()
        } else {
            val saved = enabledRaw.split(",")
                .filter { it.isNotBlank() }
                .mapNotNull { runCatching { LyricsSourceId.valueOf(it) }.getOrNull() }
                .toMutableSet()
            if (!migratedV2) {
                // Enable newly introduced keyless providers automatically when upgrading from the 4-provider schema.
                val legacyIds = setOf(
                    LyricsSourceId.BETTER_LYRICS,
                    LyricsSourceId.LYRICS_PLUS,
                    LyricsSourceId.LRCLIB,
                    LyricsSourceId.YOUTUBE,
                )
                LyricsSourceId.entries.forEach { src ->
                    if (src !in legacyIds) saved.add(src)
                }
            }
            saved
        }

        val orderRaw = prefs[Keys.LYRICS_ORDER]
        val savedOrder = orderRaw?.split(",")
            ?.filter { it.isNotBlank() }
            ?.mapNotNull { runCatching { LyricsSourceId.valueOf(it) }.getOrNull() }
            .orEmpty()
        val fullOrder = LyricsSourceId.mergeOrder(savedOrder)

        UserSettings(
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            themeMode = prefs[Keys.THEME_MODE]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
                ?: ThemeMode.SYSTEM,
            playerTheme = prefs[Keys.PLAYER_THEME]?.let { runCatching { PlayerTheme.valueOf(it) }.getOrNull() }
                ?: PlayerTheme.DEFAULT,
            fullBleedCoverArt = prefs[Keys.FULL_BLEED_COVER] ?: true,
            showVolumeSlider = prefs[Keys.SHOW_VOLUME_SLIDER] ?: true,
            showRemainingTime = prefs[Keys.SHOW_REMAINING_TIME] ?: true,
            blurUnfocusedLyrics = prefs[Keys.BLUR_UNFOCUSED_LYRICS] ?: true,
            showLyricsPreviewStrip = prefs[Keys.SHOW_LYRICS_PREVIEW] ?: true,
            sleepTimerFadeOut = prefs[Keys.SLEEP_FADE_OUT] ?: true,
            audioCacheLimitMb = (prefs[Keys.AUDIO_CACHE_LIMIT_MB] ?: 512).coerceIn(128, 4096),
            frostedGlassEnabled = prefs[Keys.FROSTED_GLASS] ?: true,
            glassPerformanceMode = prefs[Keys.GLASS_PERFORMANCE_MODE] ?: false,
            reduceAnimation = prefs[Keys.REDUCE_ANIMATION] ?: false,
            hideTopPicks = prefs[Keys.HIDE_TOP_PICKS] ?: false,
            homeSignInBannerDismissed = prefs[Keys.HOME_SIGNIN_BANNER_DISMISSED] ?: false,
            appLanguage = prefs[Keys.APP_LANGUAGE]?.let { runCatching { AppLanguage.valueOf(it) }.getOrNull() }
                ?: AppLanguage.SYSTEM,
            wifiQuality = prefs[Keys.WIFI_QUALITY]?.let { runCatching { AudioQuality.valueOf(it) }.getOrNull() }
                ?: AudioQuality.MAX,
            cellularQuality = prefs[Keys.CELLULAR_QUALITY]?.let { runCatching { AudioQuality.valueOf(it) }.getOrNull() }
                ?: AudioQuality.MEDIUM,
            downloadQuality = prefs[Keys.DOWNLOAD_QUALITY]?.let { runCatching { AudioQuality.valueOf(it) }.getOrNull() }
                ?: AudioQuality.HIGH,
            wifiOnlyDownloads = wifiOnly,
            syncPlaybackHistoryToYtm = prefs[Keys.SYNC_PLAYBACK_HISTORY_YTM] ?: true,
            crossfadeSeconds = (prefs[Keys.CROSSFADE_SECONDS] ?: 0).coerceIn(0, 12),
            skipSilence = prefs[Keys.SKIP_SILENCE] ?: false,
            autoplayEnabled = prefs[Keys.AUTOPLAY] ?: true,
            shuffleEnabled = prefs[Keys.SHUFFLE_ENABLED] ?: false,
            repeatMode = prefs[Keys.REPEAT_MODE]?.let { runCatching { RepeatMode.valueOf(it) }.getOrNull() }
                ?: RepeatMode.OFF,
            playbackSpeed = (prefs[Keys.PLAYBACK_SPEED] ?: 1.0f).finiteCoerceIn(0.5f, 2.0f, 1.0f),
            preferWordSyncedLyrics = prefs[Keys.PREFER_WORD_LYRICS] ?: true,
            enabledLyricsSources = enabledLyrics,
            lyricsSourceOrder = fullOrder,
            translationLanguage = (prefs[Keys.TRANSLATION_LANGUAGE] ?: "").trim().take(MAX_TRANSLATION_LANGUAGE_LEN),
            showLyricsCardLogo = prefs[Keys.SHOW_LYRICS_CARD_LOGO] ?: true,
            equalizerEnabled = prefs[Keys.EQ_ENABLED] ?: false,
            equalizerMode = prefs[Keys.EQ_MODE]?.let { runCatching { EqualizerMode.valueOf(it) }.getOrNull() }
                ?: EqualizerMode.DYNAMIC,
            equalizerToneX = (prefs[Keys.EQ_TONE_X] ?: 0).coerceIn(-EqLayout.TONE_STEPS, EqLayout.TONE_STEPS),
            equalizerToneY = (prefs[Keys.EQ_TONE_Y] ?: 0).coerceIn(-EqLayout.TONE_STEPS, EqLayout.TONE_STEPS),
            equalizerFocused = prefs[Keys.EQ_FOCUSED] ?: false,
            equalizerBalance = (prefs[Keys.EQ_BALANCE] ?: 0f).finiteCoerceIn(-1f, 1f, 0f),
            equalizerBands = parseEqualizerBands(prefs[Keys.EQ_BANDS]),
            memberSinceMs = (prefs[Keys.MEMBER_SINCE_MS] ?: 0L).coerceAtLeast(0L),
        )
    }.flowOn(Dispatchers.IO)

    /**
     * Records the earliest known install / membership timestamp in DataStore so the Replay Pass
     * "Member since" MM/YY badge survives app reinstalls (Android Auto Backup) and local backup
     * restores without ever regressing to a newer reinstall date.
     */
    suspend fun ensureMemberSinceAtMost(candidateMs: Long) {
        if (candidateMs <= 0L) return
        dataStore.edit { prefs ->
            val current = prefs[Keys.MEMBER_SINCE_MS] ?: 0L
            if (current <= 0L || candidateMs < current) {
                prefs[Keys.MEMBER_SINCE_MS] = candidateMs
            }
        }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        dataStore.edit { it[Keys.ONBOARDING_COMPLETED] = completed }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setPlayerTheme(theme: PlayerTheme) {
        dataStore.edit { it[Keys.PLAYER_THEME] = theme.name }
    }

    suspend fun setFullBleedCoverArt(enabled: Boolean) {
        dataStore.edit { it[Keys.FULL_BLEED_COVER] = enabled }
    }

    suspend fun setShowVolumeSlider(enabled: Boolean) {
        dataStore.edit { it[Keys.SHOW_VOLUME_SLIDER] = enabled }
    }

    suspend fun setShowRemainingTime(enabled: Boolean) {
        dataStore.edit { it[Keys.SHOW_REMAINING_TIME] = enabled }
    }

    suspend fun setBlurUnfocusedLyrics(enabled: Boolean) {
        dataStore.edit { it[Keys.BLUR_UNFOCUSED_LYRICS] = enabled }
    }

    suspend fun setShowLyricsPreviewStrip(enabled: Boolean) {
        dataStore.edit { it[Keys.SHOW_LYRICS_PREVIEW] = enabled }
    }

    suspend fun setSleepTimerFadeOut(enabled: Boolean) {
        dataStore.edit { it[Keys.SLEEP_FADE_OUT] = enabled }
    }

    suspend fun setAudioCacheLimitMb(mb: Int) {
        dataStore.edit { it[Keys.AUDIO_CACHE_LIMIT_MB] = mb.coerceIn(128, 4096) }
    }

    suspend fun setFrostedGlass(enabled: Boolean) {
        dataStore.edit { it[Keys.FROSTED_GLASS] = enabled }
    }

    suspend fun setGlassPerformanceMode(enabled: Boolean) {
        dataStore.edit { it[Keys.GLASS_PERFORMANCE_MODE] = enabled }
    }

    suspend fun setReduceAnimation(enabled: Boolean) {
        dataStore.edit { it[Keys.REDUCE_ANIMATION] = enabled }
    }

    suspend fun setHideTopPicks(hidden: Boolean) {
        dataStore.edit { it[Keys.HIDE_TOP_PICKS] = hidden }
    }

    suspend fun setHomeSignInBannerDismissed(dismissed: Boolean) {
        dataStore.edit { it[Keys.HOME_SIGNIN_BANNER_DISMISSED] = dismissed }
    }

    suspend fun setAppLanguage(language: AppLanguage) {
        dataStore.edit { it[Keys.APP_LANGUAGE] = language.name }
    }

    suspend fun setWifiQuality(quality: AudioQuality) {
        dataStore.edit { it[Keys.WIFI_QUALITY] = quality.name }
    }

    suspend fun setCellularQuality(quality: AudioQuality) {
        dataStore.edit { it[Keys.CELLULAR_QUALITY] = quality.name }
    }

    suspend fun setDownloadQuality(quality: AudioQuality) {
        dataStore.edit { it[Keys.DOWNLOAD_QUALITY] = quality.name }
    }

    suspend fun setWifiOnlyDownloads(enabled: Boolean) {
        wifiOnlyWriteMutex.withLock {
            dataStore.edit { it[Keys.WIFI_ONLY_DOWNLOADS] = enabled }
            withContext(Dispatchers.IO) {
                syncWifiOnlyMirror(enabled)
            }
        }
    }

    suspend fun setSyncPlaybackHistoryToYtm(enabled: Boolean) {
        dataStore.edit { it[Keys.SYNC_PLAYBACK_HISTORY_YTM] = enabled }
    }

    suspend fun setCrossfadeSeconds(seconds: Int) {
        dataStore.edit { it[Keys.CROSSFADE_SECONDS] = seconds.coerceIn(0, 12) }
    }

    suspend fun setSkipSilence(enabled: Boolean) {
        dataStore.edit { it[Keys.SKIP_SILENCE] = enabled }
    }

    suspend fun setAutoplay(enabled: Boolean) {
        dataStore.edit { it[Keys.AUTOPLAY] = enabled }
    }

    suspend fun setShuffleEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.SHUFFLE_ENABLED] = enabled }
    }

    suspend fun setRepeatMode(mode: RepeatMode) {
        dataStore.edit { it[Keys.REPEAT_MODE] = mode.name }
    }

    suspend fun setPlaybackSpeed(speed: Float) {
        dataStore.edit { it[Keys.PLAYBACK_SPEED] = speed.finiteCoerceIn(0.5f, 2.0f, 1.0f) }
    }

    suspend fun setPreferWordSyncedLyrics(prefer: Boolean) {
        dataStore.edit { it[Keys.PREFER_WORD_LYRICS] = prefer }
    }

    suspend fun toggleLyricsSource(source: LyricsSourceId, enabled: Boolean) {
        dataStore.edit { prefs ->
            val current = prefs[Keys.ENABLED_LYRICS]
                ?.split(",")
                ?.filter { it.isNotBlank() }
                ?.mapNotNull { runCatching { LyricsSourceId.valueOf(it) }.getOrNull() }
                ?.toMutableSet()
                ?: LyricsSourceId.entries.toMutableSet()
            if (prefs[Keys.LYRICS_SOURCES_MIGRATED_V2] != true && prefs[Keys.ENABLED_LYRICS] != null) {
                val legacyIds = setOf(
                    LyricsSourceId.BETTER_LYRICS,
                    LyricsSourceId.LYRICS_PLUS,
                    LyricsSourceId.LRCLIB,
                    LyricsSourceId.YOUTUBE,
                )
                LyricsSourceId.entries.forEach { if (it !in legacyIds) current.add(it) }
            }
            if (enabled) current.add(source) else current.remove(source)
            prefs[Keys.ENABLED_LYRICS] = current.joinToString(",") { it.name }
            prefs[Keys.LYRICS_SOURCES_MIGRATED_V2] = true
        }
    }

    suspend fun setLyricsSourceOrder(order: List<LyricsSourceId>) {
        dataStore.edit {
            it[Keys.LYRICS_ORDER] = LyricsSourceId.mergeOrder(order).joinToString(",") { src -> src.name }
        }
    }

    suspend fun setTranslationLanguage(languageCode: String) {
        dataStore.edit { it[Keys.TRANSLATION_LANGUAGE] = languageCode.trim().take(MAX_TRANSLATION_LANGUAGE_LEN) }
    }

    suspend fun setShowLyricsCardLogo(show: Boolean) {
        dataStore.edit { it[Keys.SHOW_LYRICS_CARD_LOGO] = show }
    }

    suspend fun setEqualizerEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.EQ_ENABLED] = enabled }
    }

    suspend fun setEqualizerMode(mode: EqualizerMode) {
        dataStore.edit { it[Keys.EQ_MODE] = mode.name }
    }

    suspend fun setEqualizerTone(x: Int, y: Int) {
        val clampedX = x.coerceIn(-EqLayout.TONE_STEPS, EqLayout.TONE_STEPS)
        val clampedY = y.coerceIn(-EqLayout.TONE_STEPS, EqLayout.TONE_STEPS)
        dataStore.edit {
            it[Keys.EQ_TONE_X] = clampedX
            it[Keys.EQ_TONE_Y] = clampedY
        }
    }

    suspend fun setEqualizerFocused(focused: Boolean) {
        dataStore.edit { it[Keys.EQ_FOCUSED] = focused }
    }

    suspend fun setEqualizerBalance(balance: Float) {
        dataStore.edit { it[Keys.EQ_BALANCE] = balance.finiteCoerceIn(-1f, 1f, 0f) }
    }

    suspend fun setEqualizerBands(bands: List<Float>) {
        val normalized = normalizeEqualizerBands(bands)
        dataStore.edit { it[Keys.EQ_BANDS] = normalized.joinToString(",") }
    }

    suspend fun setEqualizerPreset(preset: EqualizerPreset) {
        if (preset == EqualizerPreset.CUSTOM) return
        setEqualizerBands(preset.bands)
    }

    private fun parseEqualizerBands(raw: String?): List<Float> {
        if (raw.isNullOrBlank()) return EqualizerPreset.FLAT.bands
        val parsed = raw.split(",").mapNotNull { it.trim().toFloatOrNull()?.takeIf { v -> v.isFinite() } }
        return if (parsed.size == EqLayout.MANUAL_COUNT) {
            normalizeEqualizerBands(parsed)
        } else {
            EqualizerPreset.FLAT.bands
        }
    }

    private fun normalizeEqualizerBands(bands: List<Float>): List<Float> =
        List(EqLayout.MANUAL_COUNT) { idx ->
            bands.getOrElse(idx) { 0f }.finiteCoerceIn(-EqLayout.MANUAL_RANGE_DB, EqLayout.MANUAL_RANGE_DB, 0f)
        }

    suspend fun restoreFrom(
        restored: UserSettings,
        exactMemberSinceOverwrite: Boolean = false,
    ) = wifiOnlyWriteMutex.withLock {
        dataStore.edit { prefs ->
            prefs[Keys.ONBOARDING_COMPLETED] = restored.onboardingCompleted
            prefs[Keys.HOME_SIGNIN_BANNER_DISMISSED] = restored.homeSignInBannerDismissed
            prefs[Keys.THEME_MODE] = restored.themeMode.name
            prefs[Keys.PLAYER_THEME] = restored.playerTheme.name
            prefs[Keys.FULL_BLEED_COVER] = restored.fullBleedCoverArt
            prefs[Keys.SHOW_VOLUME_SLIDER] = restored.showVolumeSlider
            prefs[Keys.SHOW_REMAINING_TIME] = restored.showRemainingTime
            prefs[Keys.BLUR_UNFOCUSED_LYRICS] = restored.blurUnfocusedLyrics
            prefs[Keys.SHOW_LYRICS_PREVIEW] = restored.showLyricsPreviewStrip
            prefs[Keys.SLEEP_FADE_OUT] = restored.sleepTimerFadeOut
            prefs[Keys.AUDIO_CACHE_LIMIT_MB] = restored.audioCacheLimitMb.coerceIn(128, 4096)
            prefs[Keys.FROSTED_GLASS] = restored.frostedGlassEnabled
            prefs[Keys.GLASS_PERFORMANCE_MODE] = restored.glassPerformanceMode
            prefs[Keys.REDUCE_ANIMATION] = restored.reduceAnimation
            prefs[Keys.HIDE_TOP_PICKS] = restored.hideTopPicks
            prefs[Keys.APP_LANGUAGE] = restored.appLanguage.name
            prefs[Keys.WIFI_QUALITY] = restored.wifiQuality.name
            prefs[Keys.CELLULAR_QUALITY] = restored.cellularQuality.name
            prefs[Keys.DOWNLOAD_QUALITY] = restored.downloadQuality.name
            prefs[Keys.WIFI_ONLY_DOWNLOADS] = restored.wifiOnlyDownloads
            prefs[Keys.SYNC_PLAYBACK_HISTORY_YTM] = restored.syncPlaybackHistoryToYtm
            prefs[Keys.CROSSFADE_SECONDS] = restored.crossfadeSeconds.coerceIn(0, 12)
            prefs[Keys.SKIP_SILENCE] = restored.skipSilence
            prefs[Keys.AUTOPLAY] = restored.autoplayEnabled
            prefs[Keys.SHUFFLE_ENABLED] = restored.shuffleEnabled
            prefs[Keys.REPEAT_MODE] = restored.repeatMode.name
            prefs[Keys.PLAYBACK_SPEED] = restored.playbackSpeed.finiteCoerceIn(0.5f, 2.0f, 1.0f)
            prefs[Keys.PREFER_WORD_LYRICS] = restored.preferWordSyncedLyrics
            prefs[Keys.ENABLED_LYRICS] = restored.enabledLyricsSources.joinToString(",") { it.name }
            prefs[Keys.LYRICS_ORDER] = LyricsSourceId.mergeOrder(restored.lyricsSourceOrder).joinToString(",") { it.name }
            prefs[Keys.TRANSLATION_LANGUAGE] = restored.translationLanguage.trim().take(MAX_TRANSLATION_LANGUAGE_LEN)
            prefs[Keys.SHOW_LYRICS_CARD_LOGO] = restored.showLyricsCardLogo
            prefs[Keys.LYRICS_SOURCES_MIGRATED_V2] = true
            prefs[Keys.EQ_ENABLED] = restored.equalizerEnabled
            prefs[Keys.EQ_MODE] = restored.equalizerMode.name
            prefs[Keys.EQ_TONE_X] = restored.equalizerToneX.coerceIn(-EqLayout.TONE_STEPS, EqLayout.TONE_STEPS)
            prefs[Keys.EQ_TONE_Y] = restored.equalizerToneY.coerceIn(-EqLayout.TONE_STEPS, EqLayout.TONE_STEPS)
            prefs[Keys.EQ_FOCUSED] = restored.equalizerFocused
            prefs[Keys.EQ_BALANCE] = restored.equalizerBalance.finiteCoerceIn(-1f, 1f, 0f)
            prefs[Keys.EQ_BANDS] = normalizeEqualizerBands(restored.equalizerBands).joinToString(",")
            if (exactMemberSinceOverwrite) {
                val exact = restored.memberSinceMs.coerceAtLeast(0L)
                if (exact > 0L) {
                    prefs[Keys.MEMBER_SINCE_MS] = exact
                } else {
                    prefs.remove(Keys.MEMBER_SINCE_MS)
                }
            } else {
                val earliestMemberSince = earliestPositiveTimestamp(
                    prefs[Keys.MEMBER_SINCE_MS],
                    restored.memberSinceMs,
                )
                if (earliestMemberSince > 0L) {
                    prefs[Keys.MEMBER_SINCE_MS] = earliestMemberSince
                }
            }
        }
        withContext(Dispatchers.IO) {
            syncWifiOnlyMirror(restored.wifiOnlyDownloads)
        }
    }

    companion object {
        internal const val DOWNLOAD_PREFS_NAME = "musica_download_prefs"
        internal const val KEY_WIFI_ONLY_MIRROR = "wifi_only_downloads"
        private const val MAX_TRANSLATION_LANGUAGE_LEN = 16
        internal const val DEFAULT_IO_READ_RETRIES = 3
        internal const val DEFAULT_IO_RETRY_DELAY_MS = 250L

        fun hasWifiOnlyDownloadsMirror(context: Context): Boolean =
            context.applicationContext
                .getSharedPreferences(DOWNLOAD_PREFS_NAME, Context.MODE_PRIVATE)
                .contains(KEY_WIFI_ONLY_MIRROR)

        fun readWifiOnlyDownloadsSync(
            context: Context,
            defaultWhenUnset: Boolean = true,
        ): Boolean {
            val prefs = context.applicationContext
                .getSharedPreferences(DOWNLOAD_PREFS_NAME, Context.MODE_PRIVATE)
            return if (prefs.contains(KEY_WIFI_ONLY_MIRROR)) {
                prefs.getBoolean(KEY_WIFI_ONLY_MIRROR, defaultWhenUnset)
            } else {
                defaultWhenUnset
            }
        }

        @SuppressLint("ApplySharedPref")
        fun writeWifiOnlyDownloadsSync(context: Context, enabled: Boolean) {
            context.applicationContext
                .getSharedPreferences(DOWNLOAD_PREFS_NAME, Context.MODE_PRIVATE)
                .edit(commit = true) {
                    putBoolean(KEY_WIFI_ONLY_MIRROR, enabled)
                }
        }
    }
}

internal fun earliestPositiveTimestamp(vararg timestamps: Long?): Long =
    timestamps.asSequence().filterNotNull().filter { it > 0L }.minOrNull() ?: 0L
