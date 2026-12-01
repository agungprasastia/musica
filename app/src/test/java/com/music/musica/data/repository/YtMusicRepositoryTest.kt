package com.music.musica.data.repository

import com.music.musica.data.innertube.MusicaInnertubeClient
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class YtMusicRepositoryTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun detailResponse(title: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .addHeader("Content-Type", "application/json")
        .setBody(
            """
            {
              "header": {
                "musicDetailHeaderRenderer": {
                  "title": { "runs": [ { "text": "$title" } ] }
                }
              }
            }
            """.trimIndent(),
        )

    @Test
    fun loadDetail_servesCacheWithinTtlAndRefetchesAfterTtlExpires() = runTest {
        server.enqueue(detailResponse("Album v1"))
        server.enqueue(detailResponse("Album v2"))

        var now = 10_000L
        val client = MusicaInnertubeClient(baseUrl = server.url("/youtubei/v1").toString())
        val repo = YtMusicRepository(
            client = client,
            clockMs = { now },
            detailCacheTtlMs = 5 * 60_000L,
        )

        val first = repo.loadDetail("MPREb_ttl").getOrThrow()
        assertEquals("Album v1", first.title)
        assertEquals(1, server.requestCount)

        // Within 5-minute TTL -> served from cache without hitting server
        now += 4 * 60_000L
        val cached = repo.loadDetail("MPREb_ttl").getOrThrow()
        assertEquals("Album v1", cached.title)
        assertEquals(1, server.requestCount)

        // Past 5-minute TTL -> stale entry evicted and fresh response fetched
        now += 60_001L
        val refreshed = repo.loadDetail("MPREb_ttl").getOrThrow()
        assertEquals("Album v2", refreshed.title)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun loadHome_returnsFailureOnHttpErrorSoUiCanAutoRecover() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("Server Error"))
        val client = MusicaInnertubeClient(baseUrl = server.url("/youtubei/v1").toString())
        val repo = YtMusicRepository(client = client)

        val res = repo.loadHome()
        assertTrue("HTTP 500 must surface as Result.failure, not empty Success", res.isFailure)
    }
}
