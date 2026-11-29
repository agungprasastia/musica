package com.music.musica.ui.screens

import com.music.musica.core.model.LyricsSourceId
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchMatcherTest {

    @Test
    fun blankQueryMatchesEverySection() {
        assertTrue(matchesSettingsQuery("", listOf("Audio Quality")))
        assertTrue(matchesSettingsQuery("   ", listOf("Audio Quality")))
    }

    @Test
    fun multiWordIndonesianAndEnglishQueriesMatchAllTokens() {
        val qualityFields = listOf(
            "Kualitas Audio",
            "Kualitas Wi-Fi",
            "Kualitas Data Seluler",
            "audio quality kualitas audio wifi cellular bitrate",
        )
        assertTrue(matchesSettingsQuery("kualitas audio", qualityFields))
        assertTrue(matchesSettingsQuery("WIFI BITRATE", qualityFields))
        assertFalse(matchesSettingsQuery("kualitas equalizer", qualityFields))

        val playbackFields = listOf("Pemutaran", "Lewati Hening", "skip silence crossfade equalizer")
        assertTrue(matchesSettingsQuery("skip silence", playbackFields))
        assertTrue(matchesSettingsQuery("lewati hening", playbackFields))
        assertFalse(matchesSettingsQuery("xyz123", playbackFields))
    }

    @Test
    fun lyricsProvidersMatchAllActiveDisplayNames() {
        val lyricsFields = listOf("Lirik", "Terjemahan") + LyricsSourceId.entries.map { it.displayName }
        assertTrue(matchesSettingsQuery("lrc.red", lyricsFields))
        assertTrue(matchesSettingsQuery("musixmatch", lyricsFields))
        assertTrue(matchesSettingsQuery("better lyrics", lyricsFields))
        assertFalse(matchesSettingsQuery("nonexistent_provider", lyricsFields))
    }
}
