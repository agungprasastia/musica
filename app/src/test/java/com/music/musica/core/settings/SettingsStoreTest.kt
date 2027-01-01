package com.music.musica.core.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.music.musica.core.model.AppLanguage
import com.music.musica.core.model.AudioQuality
import com.music.musica.core.model.LyricsSourceId
import com.music.musica.core.model.PlayerTheme
import com.music.musica.core.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SettingsStoreTest {

    private class FakePreferencesDataStore : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(emptyPreferences())

        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            mutex.withLock {
                val updated = transform(state.value)
                state.value = updated
                updated
            }
    }

    private fun createStore(): SettingsStore = SettingsStore(FakePreferencesDataStore())

    @Test
    fun freshStoreEmitsDefaultUserSettings() = runTest {
        val store = createStore()
        val defaults = store.settings.first()

        assertEquals(UserSettings(), defaults)
        assertFalse(defaults.onboardingCompleted)
        assertEquals(ThemeMode.SYSTEM, defaults.themeMode)
        assertTrue(defaults.fullBleedCoverArt)
        assertEquals(512, defaults.audioCacheLimitMb)
        assertEquals(1.0f, defaults.playbackSpeed, 0.001f)
        assertTrue(defaults.sleepTimerFadeOut)
        assertEquals(LyricsSourceId.entries.toSet(), defaults.enabledLyricsSources)
        assertEquals(LyricsSourceId.entries.toList(), defaults.lyricsSourceOrder)
    }

    @Test
    fun mutatorsPersistValuesAndClampOutOfRangeInputs() = runTest {
        val store = createStore()

        store.setOnboardingCompleted(true)
        store.setThemeMode(ThemeMode.DARK)
        store.setPlayerTheme(PlayerTheme.LEGACY)
        store.setFullBleedCoverArt(false)
        store.setSleepTimerFadeOut(false)
        store.setAudioCacheLimitMb(99_999) // clamped to 4096
        store.setCrossfadeSeconds(42)      // clamped to 12
        store.setPlaybackSpeed(0.1f)       // clamped to 0.5f
        store.setAppLanguage(AppLanguage.INDONESIAN)
        store.setWifiQuality(AudioQuality.HIGH)
        store.setCellularQuality(AudioQuality.LOW)

        val updated = store.settings.first()
        assertTrue(updated.onboardingCompleted)
        assertEquals(ThemeMode.DARK, updated.themeMode)
        assertEquals(PlayerTheme.LEGACY, updated.playerTheme)
        assertFalse(updated.fullBleedCoverArt)
        assertFalse(updated.sleepTimerFadeOut)
        assertEquals(4096, updated.audioCacheLimitMb)
        assertEquals(12, updated.crossfadeSeconds)
        assertEquals(0.5f, updated.playbackSpeed, 0.001f)
        assertEquals(AppLanguage.INDONESIAN, updated.appLanguage)
        assertEquals(AudioQuality.HIGH, updated.wifiQuality)
        assertEquals(AudioQuality.LOW, updated.cellularQuality)

        // Download quality & Wi-Fi-only download controls
        assertEquals(AudioQuality.HIGH, updated.downloadQuality)
        assertFalse(updated.wifiOnlyDownloads)
        store.setDownloadQuality(AudioQuality.MAX)
        store.setWifiOnlyDownloads(true)
        val dlUpdated = store.settings.first()
        assertEquals(AudioQuality.MAX, dlUpdated.downloadQuality)
        assertTrue(dlUpdated.wifiOnlyDownloads)
        assertTrue(dlUpdated.syncPlaybackHistoryToYtm)
        store.setSyncPlaybackHistoryToYtm(false)
        assertFalse(store.settings.first().syncPlaybackHistoryToYtm)
        assertFalse(store.settings.first().homeSignInBannerDismissed)
        store.setHomeSignInBannerDismissed(true)
        assertTrue(store.settings.first().homeSignInBannerDismissed)
        assertFalse(store.settings.first().glassPerformanceMode)
        store.setGlassPerformanceMode(true)
        assertTrue(store.settings.first().glassPerformanceMode)

        // Lower / upper bound clamping
        store.setAudioCacheLimitMb(10)
        store.setCrossfadeSeconds(-5)
        store.setPlaybackSpeed(5.0f)
        val clamped = store.settings.first()
        assertEquals(128, clamped.audioCacheLimitMb)
        assertEquals(0, clamped.crossfadeSeconds)
        assertEquals(2.0f, clamped.playbackSpeed, 0.001f)
    }

    @Test
    fun lyricsSourceToggleOrderAndRestoreFromWorkDeterministically() = runTest {
        val store = createStore()

        store.toggleLyricsSource(LyricsSourceId.YOUTUBE, enabled = false)
        store.setLyricsSourceOrder(listOf(LyricsSourceId.LRCLIB, LyricsSourceId.BETTER_LYRICS))

        val mid = store.settings.first()
        assertFalse(LyricsSourceId.YOUTUBE in mid.enabledLyricsSources)
        // Missing entries are merged around their declared priority neighbors while preserving relative user order
        assertEquals(LyricsSourceId.entries.size, mid.lyricsSourceOrder.size)
        assertTrue(mid.lyricsSourceOrder.indexOf(LyricsSourceId.LRCLIB) < mid.lyricsSourceOrder.indexOf(LyricsSourceId.BETTER_LYRICS))

        val backup = UserSettings(
            themeMode = ThemeMode.LIGHT,
            appLanguage = AppLanguage.INDONESIAN,
            audioCacheLimitMb = 1024,
            crossfadeSeconds = 6,
            playbackSpeed = 1.25f,
            frostedGlassEnabled = false,
            glassPerformanceMode = true,
            skipSilence = true,
            enabledLyricsSources = setOf(LyricsSourceId.LRCLIB),
            lyricsSourceOrder = listOf(
                LyricsSourceId.LRCLIB,
                LyricsSourceId.YOUTUBE,
                LyricsSourceId.BETTER_LYRICS,
                LyricsSourceId.LYRICS_PLUS,
            ),
        )
        store.restoreFrom(backup)

        val restored = store.settings.first()
        assertEquals(ThemeMode.LIGHT, restored.themeMode)
        assertEquals(AppLanguage.INDONESIAN, restored.appLanguage)
        assertEquals(1024, restored.audioCacheLimitMb)
        assertEquals(6, restored.crossfadeSeconds)
        assertEquals(1.25f, restored.playbackSpeed, 0.001f)
        assertFalse(restored.frostedGlassEnabled)
        assertTrue(restored.glassPerformanceMode)
        assertTrue(restored.skipSilence)
        assertEquals(setOf(LyricsSourceId.LRCLIB), restored.enabledLyricsSources)
        assertEquals(LyricsSourceId.mergeOrder(backup.lyricsSourceOrder), restored.lyricsSourceOrder)
    }

    @Test
    fun ensureMemberSinceAtMost_persistsEarliestInstallAndNeverRegressesToNewerReinstallDate() = runTest {
        val store = createStore()
        assertEquals(0L, store.settings.first().memberSinceMs)

        // First install in Nov 2026
        val nov2026 = 1_795_600_000_000L
        val dec2026 = 1_796_120_000_000L
        val oct2026 = 1_792_000_000_000L

        store.ensureMemberSinceAtMost(nov2026)
        assertEquals(nov2026, store.settings.first().memberSinceMs)

        // Reinstalling later in Dec 2026 must NOT overwrite the earlier Nov 2026 date
        store.ensureMemberSinceAtMost(dec2026)
        assertEquals(nov2026, store.settings.first().memberSinceMs)

        // Restoring a backup with a newer/missing memberSinceMs preserves Nov 2026
        store.restoreFrom(UserSettings(memberSinceMs = 0L))
        assertEquals(nov2026, store.settings.first().memberSinceMs)
        store.restoreFrom(UserSettings(memberSinceMs = dec2026))
        assertEquals(nov2026, store.settings.first().memberSinceMs)

        // Restoring an older backup from Oct 2026 moves memberSinceMs back to Oct 2026
        store.restoreFrom(UserSettings(memberSinceMs = oct2026))
        assertEquals(oct2026, store.settings.first().memberSinceMs)

        // Exact overwrite rollback restores Nov 2026 (or 0L) even when current value is earlier
        store.restoreFrom(UserSettings(memberSinceMs = nov2026), exactMemberSinceOverwrite = true)
        assertEquals(nov2026, store.settings.first().memberSinceMs)
        store.restoreFrom(UserSettings(memberSinceMs = 0L), exactMemberSinceOverwrite = true)
        assertEquals(0L, store.settings.first().memberSinceMs)
    }

    @Test
    fun ioExceptionOnDataStoreRead_recoversWithDefaultSettingsInsteadOfCrashing() = runTest {
        val failingDataStore = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow {
                throw IOException("Corrupt protobuf file")
            }

            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                throw IOException("Corrupt protobuf file")
        }

        val store = SettingsStore(failingDataStore)
        assertEquals(UserSettings(), store.settings.first())
    }

    @Test
    fun wifiOnlyMirror_defaultsFailClosedWhenUnsetAndSyncsSynchronouslyOnUpdates() = runTest {
        val mirror = object : WifiOnlyDownloadsMirror {
            var stored: Boolean? = null
            override fun hasValue(): Boolean = stored != null
            override fun read(defaultWhenUnset: Boolean): Boolean = stored ?: defaultWhenUnset
            override fun write(enabled: Boolean) { stored = enabled }
        }
        val store = SettingsStore(FakePreferencesDataStore(), wifiOnlyMirror = mirror)

        // Before DataStore has emitted or been written, sync mirror defaults fail-closed (true)
        assertTrue(store.readWifiOnlyDownloadsSync())

        // Initial DataStore read seeds the mirror with DataStore's value (false)
        assertFalse(store.settings.first().wifiOnlyDownloads)
        assertFalse(store.readWifiOnlyDownloadsSync())

        // Toggling updates mirror synchronously
        store.setWifiOnlyDownloads(true)
        assertTrue(store.readWifiOnlyDownloadsSync())

        // Restore updates mirror synchronously too
        store.restoreFrom(UserSettings(wifiOnlyDownloads = false))
        assertFalse(store.readWifiOnlyDownloadsSync())
    }

    @Test
    fun transientIoExceptionAfterPersistedEmission_doesNotOverwriteWifiOnlyMirror() = runTest {
        val prefsKey = androidx.datastore.preferences.core.booleanPreferencesKey("wifi_only_downloads")
        val mirror = object : WifiOnlyDownloadsMirror {
            var stored: Boolean? = null
            override fun hasValue(): Boolean = stored != null
            override fun read(defaultWhenUnset: Boolean): Boolean = stored ?: defaultWhenUnset
            override fun write(enabled: Boolean) { stored = enabled }
        }
        val flakyDataStore = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow {
                emit(androidx.datastore.preferences.core.preferencesOf(prefsKey to true))
                throw IOException("Transient read error")
            }

            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                throw IOException("Read-only")
        }

        val store = SettingsStore(flakyDataStore, wifiOnlyMirror = mirror, maxIoReadRetries = 0)
        val emitted = mutableListOf<UserSettings>()
        store.settings.collect { emitted += it }

        assertEquals(2, emitted.size)
        assertTrue("First persisted emission sets mirror = true", emitted[0].wifiOnlyDownloads)
        assertTrue("Transient IOException must keep mirrored wifiOnlyDownloads=true instead of failing open", emitted[1].wifiOnlyDownloads)
        assertTrue("Transient IOException must NOT clobber persisted wifiOnlyMirror with false", store.readWifiOnlyDownloadsSync())
    }

    @Test
    fun transientIoException_recoversAutomaticallyWhenSubsequentReadSucceeds() = runTest {
        val prefsKey = androidx.datastore.preferences.core.booleanPreferencesKey("frosted_glass")
        var attempt = 0
        val recoveringDataStore = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow {
                attempt++
                if (attempt == 1) {
                    throw IOException("Transient disk error")
                }
                emit(androidx.datastore.preferences.core.preferencesOf(prefsKey to false))
            }

            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                throw UnsupportedOperationException()
        }

        val store = SettingsStore(recoveringDataStore, maxIoReadRetries = 2, ioRetryDelayMs = 0L)
        val emitted = mutableListOf<UserSettings>()
        store.settings.collect { emitted += it }

        assertEquals(2, emitted.size)
        assertTrue("Fallback emitted during transient IOException", emitted[0].frostedGlassEnabled)
        assertFalse("Recovered emission must restore persisted setting", emitted[1].frostedGlassEnabled)
    }

    @Test
    fun floatSettings_sanitizeNaNAndInfinityInsteadOfBypassingClamps() = runTest {
        val store = SettingsStore(FakePreferencesDataStore())
        store.setPlaybackSpeed(Float.NaN)
        store.setEqualizerBalance(Float.POSITIVE_INFINITY)
        store.setEqualizerBands(listOf(Float.NaN, Float.NEGATIVE_INFINITY, 3f, 0f, 0f, 0f, 0f))

        val loaded = store.settings.first()
        assertEquals(1.0f, loaded.playbackSpeed, 0.001f)
        assertEquals(0.0f, loaded.equalizerBalance, 0.001f)
        assertEquals(0.0f, loaded.equalizerBands[0], 0.001f)
        assertEquals(0.0f, loaded.equalizerBands[1], 0.001f)
        assertEquals(3.0f, loaded.equalizerBands[2], 0.001f)
    }
}
