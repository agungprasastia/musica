package com.music.musica.data.repository

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistPortraitResolverTest {

    @Test
    fun isPortraitUrl_requiresHttpsMzstaticHostAndAllowedBucket() {
        assertTrue(
            ArtistPortraitResolver.isPortraitUrl(
                "https://is1-ssl.mzstatic.com/image/thumb/Features126/v4/aa/bb/cc/portrait.jpg/1000x1000cc.jpg",
            ),
        )
        assertTrue(
            ArtistPortraitResolver.isPortraitUrl(
                "https://is3-ssl.mzstatic.com/image/thumb/AMCArtistImages221/v4/11/22/artist.jpg/800x800.jpg",
            ),
        )

        // Substring spoofing on attacker host must be rejected
        assertFalse(
            ArtistPortraitResolver.isPortraitUrl(
                "https://evil.example.com/mzstatic.com/image/thumb/Features126/spoof.jpg",
            ),
        )
        assertFalse(
            ArtistPortraitResolver.isPortraitUrl(
                "https://evil.example.com/?next=https://is1-ssl.mzstatic.com/image/thumb/Features126/spoof.jpg",
            ),
        )
        // Cleartext HTTP must be rejected
        assertFalse(
            ArtistPortraitResolver.isPortraitUrl(
                "http://is1-ssl.mzstatic.com/image/thumb/Features126/v4/aa/portrait.jpg",
            ),
        )
        // Non-portrait album art bucket must be rejected
        assertFalse(
            ArtistPortraitResolver.isPortraitUrl(
                "https://is1-ssl.mzstatic.com/image/thumb/Music126/v4/aa/album.jpg",
            ),
        )
    }

    @Test
    fun photoFor_doesNotNegativeCacheHttp429AndSucceedsOnSubsequentRetry() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("").toString().removeSuffix("/")
            val portraitUrl = "https://is1-ssl.mzstatic.com/image/thumb/AMCArtistImages221/v4/ab/cd/portrait.jpg"

            // First call hits HTTP 429 rate limit
            server.enqueue(MockResponse().setResponseCode(429).setBody("Rate limited"))

            // Second call succeeds across search -> lookup -> page head og:image
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "results": [
                        {
                          "artistId": 12345,
                          "artistName": "Radiohead",
                          "artistLinkUrl": "$baseUrl/artist/radiohead/12345"
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "results": [
                        { "trackName": "Paranoid Android" }
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """<html><head><meta property="og:image" content="$portraitUrl"></head><body></body></html>""",
                ),
            )

            val resolver = ArtistPortraitResolver(
                baseClient = OkHttpClient(),
                itunesBaseUrl = baseUrl,
                allowUntrustedPageHostsForTesting = true,
            )

            val firstAttempt = resolver.photoFor("Radiohead") { listOf("Paranoid Android") }
            assertNull("HTTP 429 should return null", firstAttempt)
            assertTrue("HTTP 429 must NOT be negative-cached", resolver.snapshot().isEmpty())

            val retryAttempt = resolver.photoFor("Radiohead") { listOf("Paranoid Android") }
            assertEquals(portraitUrl, retryAttempt)
            assertEquals(portraitUrl, resolver.snapshot()["v1|radiohead"])
        } finally {
            server.shutdown()
        }
    }
}
