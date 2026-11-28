package com.music.musica.core.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NerdStatsQualityTierTest {

    @Test
    fun standardYoutubeOpusAndBelow256Kbps_areNotHighQuality() {
        val opus144 = NerdStats(mimeType = "audio/opus", codecs = "opus", bitrateKbps = 144, sampleRateHz = 48_000)
        val opus160 = NerdStats(mimeType = "audio/webm", codecs = "opus", bitrateKbps = 160, sampleRateHz = 48_000)
        val aac128 = NerdStats(mimeType = "audio/mp4a-latm", codecs = "mp4a.40.2", bitrateKbps = 128, sampleRateHz = 44_100)
        val boundary255 = NerdStats(mimeType = "audio/mp4a-latm", bitrateKbps = 255)
        val low64 = NerdStats(mimeType = "audio/opus", codecs = "opus", bitrateKbps = 64, sampleRateHz = 48_000)
        val empty = NerdStats()

        assertFalse(opus144.isHighQuality)
        assertFalse(opus160.isHighQuality)
        assertFalse(aac128.isHighQuality)
        assertFalse(boundary255.isHighQuality)
        assertFalse(low64.isHighQuality)
        assertFalse(empty.isHighQuality)
    }

    @Test
    fun streamsAtOrAbove256Kbps_areHighQuality() {
        val aac256 = NerdStats(mimeType = "audio/mp4a-latm", codecs = "mp4a.40.2", bitrateKbps = 256, sampleRateHz = 44_100)
        val high320 = NerdStats(mimeType = "audio/mp4a-latm", bitrateKbps = 320, sampleRateHz = 44_100)

        assertTrue(aac256.isHighQuality)
        assertTrue(high320.isHighQuality)
    }
}
