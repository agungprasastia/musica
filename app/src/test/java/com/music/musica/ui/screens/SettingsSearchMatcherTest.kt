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

    @Test
    fun shouldShowSettingsRow_filtersIndividualRowsUnlessSectionTitleMatchesOrBlank() {
        assertTrue(shouldShowSettingsRow("", sectionTitleMatches = false, listOf("Tema")))
        assertTrue(shouldShowSettingsRow("tampilan", sectionTitleMatches = true, listOf("Tema")))
        assertTrue(shouldShowSettingsRow("kaca", sectionTitleMatches = false, listOf("Mode Performa Kaca")))
        assertFalse(shouldShowSettingsRow("kaca", sectionTitleMatches = false, listOf("Tema", "Gelap", "Terang")))
    }

    @Test
    fun shouldShowSettingsRow_matchesSectionPlusRowMultiWordQueriesOnlyForMatchingRows() {
        val playbackSection = listOf("Pemutaran", "playback pemutaran")
        assertTrue(
            shouldShowSettingsRow(
                query = "playback equalizer",
                sectionTitleMatches = false,
                rowSearchableTexts = listOf("Equalizer", "equalizer eq bass"),
                sectionSearchableTexts = playbackSection,
            ),
        )
        assertFalse(
            shouldShowSettingsRow(
                query = "playback equalizer",
                sectionTitleMatches = false,
                rowSearchableTexts = listOf("Crossfade", "crossfade fade"),
                sectionSearchableTexts = playbackSection,
            ),
        )

        val lyricsSection = listOf("Lirik", "lyrics lirik")
        assertTrue(
            shouldShowSettingsRow(
                query = "lirik musixmatch",
                sectionTitleMatches = false,
                rowSearchableTexts = listOf("Musixmatch", "lyrics provider"),
                sectionSearchableTexts = lyricsSection,
            ),
        )
        assertFalse(
            shouldShowSettingsRow(
                query = "lirik musixmatch",
                sectionTitleMatches = false,
                rowSearchableTexts = listOf("LRCLIB", "lyrics provider"),
                sectionSearchableTexts = lyricsSection,
            ),
        )
    }
}
