package com.music.musica.data

import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class YouTubeThumbnailFallbackTest {

    private sealed interface FakeResult {
        data class Ok(val url: String) : FakeResult
        data class Err(val code: Int?) : FakeResult
    }

    @Before
    fun setUp() {
        YouTubeThumbnailFallback.clearKnownMissing()
    }

    @After
    fun tearDown() {
        YouTubeThumbnailFallback.clearKnownMissing()
    }

    @Test
    fun http404And410_stepsDownAndCachesDeadResolutionForSubsequentRequests() = runTest {
        val maxres = "https://i.ytimg.com/vi/abc12345678/maxresdefault.jpg"
        val sd = "https://i.ytimg.com/vi/abc12345678/sddefault.jpg"
        val hq = "https://i.ytimg.com/vi/abc12345678/hqdefault.jpg"

        val firstAttempts = mutableListOf<String>()
        val first = YouTubeThumbnailFallback.resolveUrlWithFallback(
            initialUrl = maxres,
            fetch = { url ->
                firstAttempts += url
                when (url) {
                    maxres -> FakeResult.Err(404)
                    sd -> FakeResult.Err(410)
                    else -> FakeResult.Ok(url)
                }
            },
            isError = { it is FakeResult.Err },
            httpErrorCode = { (it as? FakeResult.Err)?.code },
        )

        assertEquals(FakeResult.Ok(hq), first)
        assertEquals(listOf(maxres, sd, hq), firstAttempts)
        assertTrue(YouTubeThumbnailFallback.isKnownMissing(maxres))
        assertTrue(YouTubeThumbnailFallback.isKnownMissing(sd))
        assertFalse(YouTubeThumbnailFallback.isKnownMissing(hq))

        // Second request skips known-missing maxres and sd directly to hqdefault
        val secondAttempts = mutableListOf<String>()
        val second = YouTubeThumbnailFallback.resolveUrlWithFallback<FakeResult>(
            initialUrl = maxres,
            fetch = { url ->
                secondAttempts += url
                FakeResult.Ok(url)
            },
            isError = { it is FakeResult.Err },
            httpErrorCode = { (it as? FakeResult.Err)?.code },
        )
        assertEquals(FakeResult.Ok(hq), second)
        assertEquals(listOf(hq), secondAttempts)
    }

    @Test
    fun transientNetworkError_fallsBackForRequestWithoutPoisoningHighResCache() = runTest {
        val maxres = "https://i.ytimg.com/vi/xyz98765432/maxresdefault.jpg"
        val sd = "https://i.ytimg.com/vi/xyz98765432/sddefault.jpg"

        val firstAttempts = mutableListOf<String>()
        val first = YouTubeThumbnailFallback.resolveUrlWithFallback<FakeResult>(
            initialUrl = maxres,
            fetch = { url ->
                firstAttempts += url
                if (url == maxres) FakeResult.Err(503) else FakeResult.Ok(url)
            },
            isError = { it is FakeResult.Err },
            httpErrorCode = { (it as? FakeResult.Err)?.code },
        )
        assertEquals(FakeResult.Ok(sd), first)
        assertEquals(listOf(maxres, sd), firstAttempts)
        assertFalse("HTTP 503 must NOT permanently poison maxresdefault", YouTubeThumbnailFallback.isKnownMissing(maxres))

        // Next request retries maxresdefault first
        val secondAttempts = mutableListOf<String>()
        val second = YouTubeThumbnailFallback.resolveUrlWithFallback<FakeResult>(
            initialUrl = maxres,
            fetch = { url ->
                secondAttempts += url
                FakeResult.Ok(url)
            },
            isError = { it is FakeResult.Err },
            httpErrorCode = { (it as? FakeResult.Err)?.code },
        )
        assertEquals(FakeResult.Ok(maxres), second)
        assertEquals(listOf(maxres), secondAttempts)
    }

    @Test
    fun nonYouTubeUrl_passesThroughUntouched() = runTest {
        val url = "https://lh3.googleusercontent.com/cover-art-w544-h544"
        val attempts = mutableListOf<String>()
        val result = YouTubeThumbnailFallback.resolveUrlWithFallback<FakeResult>(
            initialUrl = url,
            fetch = {
                attempts += it
                FakeResult.Err(404)
            },
            isError = { it is FakeResult.Err },
            httpErrorCode = { (it as? FakeResult.Err)?.code },
        )
        assertEquals(FakeResult.Err(404), result)
        assertEquals(listOf(url), attempts)
        assertFalse(YouTubeThumbnailFallback.isKnownMissing(url))
    }
}
