package com.music.musica.data.repository

import com.music.musica.data.innertube.MusicaInnertubeClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun browseLibraryAllPagesResult_reportsReachedEndAccuratelyAcrossGridContinuationsAndPageCap() = runTest {
        val page1 = """
        {
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [{
                "tabRenderer": {
                  "content": {
                    "sectionListRenderer": {
                      "contents": [{
                        "gridRenderer": {
                          "items": [{
                            "musicTwoRowItemRenderer": {
                              "title": { "runs": [{ "text": "Album 1" }] },
                              "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_1" } }
                            }
                          }],
                          "continuations": [{ "nextContinuationData": { "continuation": "CONT_P2" } }]
                        }
                      }]
                    }
                  }
                }
              }]
            }
          }
        }
        """.trimIndent()
        val page2WithMore = """
        {
          "continuationContents": {
            "gridContinuation": {
              "items": [{
                "musicTwoRowItemRenderer": {
                  "title": { "runs": [{ "text": "Album 2" }] },
                  "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_2" } }
                }
              }],
              "continuations": [{ "nextContinuationData": { "continuation": "CONT_P3" } }]
            }
          }
        }
        """.trimIndent()
        val page3Final = """
        {
          "continuationContents": {
            "gridContinuation": {
              "items": [{
                "musicTwoRowItemRenderer": {
                  "title": { "runs": [{ "text": "Album 3" }] },
                  "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_3" } }
                }
              }]
            }
          }
        }
        """.trimIndent()

        // Case 1: Truncated at maxPages = 2 while CONT_P3 remains -> reachedEnd == false
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody(page1))
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody(page2WithMore))
        val client = MusicaInnertubeClient(baseUrl = server.url("/youtubei/v1").toString())
        val repo = YtMusicRepository(client = client)

        val partial = repo.browseLibraryAllPagesResult("FEmusic_liked_albums", maxPages = 2)
        assertFalse("Truncated pagination must report reachedEnd = false", partial.reachedEnd)
        assertEquals(2, partial.shelves.flatMap { it.items }.size)

        // Case 2: Reaches final page (no continuation) -> reachedEnd == true
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody(page1))
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody(page2WithMore))
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody(page3Final))

        val complete = repo.browseLibraryAllPagesResult("FEmusic_liked_albums", maxPages = 5)
        assertTrue("Exhausted pagination must report reachedEnd = true", complete.reachedEnd)
        assertEquals(3, complete.shelves.flatMap { it.items }.size)
    }

    @Test
    fun loadRemoteHistory_usesInjectableClockAndDoesNotCacheErrors() = runTest {
        val historyPayload = """
        {
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [{
                "tabRenderer": {
                  "content": {
                    "sectionListRenderer": {
                      "contents": [{
                        "musicShelfRenderer": {
                          "contents": [{
                            "musicResponsiveListItemRenderer": {
                              "playlistItemData": { "videoId": "hist_vid_1" },
                              "flexColumns": [
                                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "History Track" }] } } }
                              ]
                            }
                          }]
                        }
                      }]
                    }
                  }
                }
              }]
            }
          }
        }
        """.trimIndent()
        // 1st call fails with 500 -> must NOT be cached
        server.enqueue(MockResponse().setResponseCode(500).setBody("Server Error"))
        // 2nd call succeeds -> cached until clockMs advances past 120s
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody(historyPayload))
        // 3rd call after TTL expires -> refetches
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody(historyPayload))

        var now = 5_000L
        val client = MusicaInnertubeClient(
            baseUrl = server.url("/youtubei/v1").toString(),
            cookieProvider = { "SAPISID=my_sid; SID=abc" },
        )
        val repo = YtMusicRepository(client = client, clockMs = { now })

        val failed = repo.loadRemoteHistory()
        assertTrue("HTTP 500 must fail and not poison historyMemo", failed.isFailure)

        val fetched = repo.loadRemoteHistory().getOrThrow()
        assertEquals(listOf("hist_vid_1"), fetched.map { it.videoId })
        assertEquals(2, server.requestCount)

        now += 60_000L
        val memoized = repo.loadRemoteHistory().getOrThrow()
        assertEquals(listOf("hist_vid_1"), memoized.map { it.videoId })
        assertEquals("History should be served from memo within 120s", 2, server.requestCount)

        now += 65_000L
        repo.loadRemoteHistory().getOrThrow()
        assertEquals("History should refetch after 120s according to clockMs", 3, server.requestCount)
    }

    @Test
    fun repositorySuspendMethods_rethrowCancellationException() = runTest {
        val client = MusicaInnertubeClient(baseUrl = server.url("/youtubei/v1").toString())
        val repo = YtMusicRepository(client = client)
        var returnedNormally = false
        var caughtCancellation = false
        val job = launch {
            kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.cancel()
            try {
                repo.loadHome()
                returnedNormally = true
            } catch (ce: CancellationException) {
                caughtCancellation = true
                throw ce
            }
        }
        job.join()
        assertFalse("loadHome must not swallow CancellationException into Result.failure", returnedNormally)
        assertTrue("loadHome must rethrow CancellationException", caughtCancellation)
    }

    @Test
    fun clearCache_preventsInFlightLoadRemoteHistoryAndDetailFromPoisoningNextAccount() = runTest {
        val historyPayload = """
        {
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [{
                "tabRenderer": {
                  "content": {
                    "sectionListRenderer": {
                      "contents": [{
                        "musicShelfRenderer": {
                          "contents": [{
                            "musicResponsiveListItemRenderer": {
                              "playlistItemData": { "videoId": "accountA_secret_song" },
                              "flexColumns": [
                                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Account A Song" }] } } }
                              ]
                            }
                          }]
                        }
                      }]
                    }
                  }
                }
              }]
            }
          }
        }
        """.trimIndent()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBodyDelay(250, java.util.concurrent.TimeUnit.MILLISECONDS)
                .addHeader("Content-Type", "application/json")
                .setBody(historyPayload),
        )

        var cookie: String? = "SAPISID=accountA; SID=1"
        val client = MusicaInnertubeClient(
            baseUrl = server.url("/youtubei/v1").toString(),
            cookieProvider = { cookie },
        )
        val repo = YtMusicRepository(client = client, clockMs = { 10_000L })

        val inFlight = async(Dispatchers.IO) {
            repo.loadRemoteHistory()
        }
        server.takeRequest(2, java.util.concurrent.TimeUnit.SECONDS)!!
        // Sign out while Account A's history request is in flight
        cookie = null
        repo.clearCache()

        inFlight.await().getOrThrow()
        // Guest mode must NOT read Account A's stale historyMemo!
        val guestHistory = repo.loadRemoteHistory().getOrThrow()
        assertTrue("Guest session must not see Account A's in-flight historyMemo", guestHistory.isEmpty())
    }
}
