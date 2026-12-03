package com.music.musica.data.innertube

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class PlaybackTrackerTest {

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

    private suspend fun CoroutineScope.awaitChildren() {
        coroutineContext[Job]?.children?.toList()?.forEach { it.join() }
    }

    @Test
    fun emitsPlaybackAtrPeriodicWatchtimeAndFinalPingWithConsistentCpn() = runBlocking {
        val base = server.url("/").toString().trimEnd('/')
        val playerPayload = """
            {
              "playbackTracking": {
                "videostatsPlaybackUrl": { "baseUrl": "$base/api/stats/playback" },
                "atrUrl": { "baseUrl": "$base/api/stats/atr", "elapsedMediaTimeSeconds": 5 },
                "videostatsWatchtimeUrl": { "baseUrl": "$base/api/stats/watchtime" }
              }
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody(playerPayload))
        server.enqueue(MockResponse().setResponseCode(204)) // playback ping
        server.enqueue(MockResponse().setResponseCode(204)) // atr ping
        server.enqueue(MockResponse().setResponseCode(204)) // watchtime 30s
        server.enqueue(MockResponse().setResponseCode(204)) // final watchtime

        val trackerScope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val client = MusicaInnertubeClient(
                baseUrl = "$base/youtubei/v1",
                cookieProvider = { "SAPISID=test_sid; SID=abc" },
            )
            val tracker = PlaybackTracker(
                transport = InnertubeTrackingTransport(client),
                isSignedIn = { true },
                isOnline = { true },
                isSyncEnabled = { true },
                scope = trackerScope,
                cpnGenerator = { "FIXED_CPN_123456" },
            )

            val videoId = "dQw4w9WgXcQ"
            tracker.onPlaying(videoId)
            trackerScope.awaitChildren()

            tracker.onProgress(videoId, positionSeconds = 6L)
            trackerScope.awaitChildren()

            tracker.onProgress(videoId, positionSeconds = 32L)
            trackerScope.awaitChildren()

            tracker.onTrackEnded(positionSeconds = 95L)
            trackerScope.awaitChildren()

            val reqPlayer = server.takeRequest(2, TimeUnit.SECONDS)
            val reqPlayback = server.takeRequest(2, TimeUnit.SECONDS)
            val reqAtr = server.takeRequest(2, TimeUnit.SECONDS)
            val reqWatch30 = server.takeRequest(2, TimeUnit.SECONDS)
            val reqWatchFinal = server.takeRequest(2, TimeUnit.SECONDS)

            assertNotNull(reqPlayer)
            assertTrue(reqPlayer!!.path!!.startsWith("/youtubei/v1/player"))

            assertNotNull(reqPlayback)
            assertTrue(reqPlayback!!.path!!.startsWith("/api/stats/playback"))
            assertTrue(reqPlayback.path!!.contains("cpn=FIXED_CPN_123456"))

            assertNotNull(reqAtr)
            assertTrue(reqAtr!!.path!!.startsWith("/api/stats/atr"))
            assertTrue(reqAtr.path!!.contains("cpn=FIXED_CPN_123456"))

            assertNotNull(reqWatch30)
            assertTrue(reqWatch30!!.path!!.startsWith("/api/stats/watchtime"))
            assertTrue(reqWatch30.path!!.contains("cpn=FIXED_CPN_123456"))
            assertTrue(reqWatch30.path!!.contains("st=0"))
            assertTrue(reqWatch30.path!!.contains("et=32"))

            assertNotNull(reqWatchFinal)
            assertTrue(reqWatchFinal!!.path!!.startsWith("/api/stats/watchtime"))
            assertTrue(reqWatchFinal.path!!.contains("cpn=FIXED_CPN_123456"))
            assertTrue(reqWatchFinal.path!!.contains("st=32"))
            assertTrue(reqWatchFinal.path!!.contains("et=95"))
            assertTrue(reqWatchFinal.path!!.contains("final=1"))
        } finally {
            trackerScope.cancel()
        }
    }

    @Test
    fun guardsRejectInvalidIdsGuestsOfflineAndPrivacyOptOut() = runBlocking {
        var fetchCount = 0
        var pingCount = 0
        val spyTransport = object : PlaybackTrackingTransport {
            override suspend fun fetchTracking(videoId: String): PlaybackTrackingUrls {
                fetchCount++
                return PlaybackTrackingUrls("https://example/p", "https://example/a", "https://example/w")
            }

            override suspend fun ping(baseUrl: String, params: Map<String, String>): Int {
                pingCount++
                return 204
            }
        }

        val trackerScope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            // 1. Non-11-char ID (e.g. local/invalid)
            val tInvalid = PlaybackTracker(spyTransport, { true }, { true }, { true }, trackerScope)
            tInvalid.onPlaying("local_track_id_123")
            tInvalid.onPlaying("short")
            trackerScope.awaitChildren()
            assertEquals(0, fetchCount)

            // 2. Guest mode
            val tGuest = PlaybackTracker(spyTransport, { false }, { true }, { true }, trackerScope)
            tGuest.onPlaying("dQw4w9WgXcQ")
            trackerScope.awaitChildren()
            assertEquals(0, fetchCount)

            // 3. Offline mode
            val tOffline = PlaybackTracker(spyTransport, { true }, { false }, { true }, trackerScope)
            tOffline.onPlaying("dQw4w9WgXcQ")
            trackerScope.awaitChildren()
            assertEquals(0, fetchCount)

            // 4. User disabled privacy toggle
            val tOptOut = PlaybackTracker(spyTransport, { true }, { true }, { false }, trackerScope)
            tOptOut.onPlaying("dQw4w9WgXcQ")
            trackerScope.awaitChildren()
            assertEquals(0, fetchCount)
            assertEquals(0, pingCount)
        } finally {
            trackerScope.cancel()
        }
    }

    @Test
    fun rapidTrackChangeCancelsStaleOpenSession() = runBlocking {
        val pingedUrls = mutableListOf<String>()
        val slowTransport = object : PlaybackTrackingTransport {
            override suspend fun fetchTracking(videoId: String): PlaybackTrackingUrls {
                kotlinx.coroutines.delay(if (videoId == "FIRST111111") 120L else 10L)
                return PlaybackTrackingUrls(
                    playbackUrl = "https://example/playback/$videoId",
                    atrUrl = null,
                    watchtimeUrl = null,
                )
            }

            override suspend fun ping(baseUrl: String, params: Map<String, String>): Int {
                pingedUrls += baseUrl
                return 204
            }
        }

        val trackerScope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val tracker = PlaybackTracker(slowTransport, { true }, { true }, { true }, trackerScope)
            tracker.onPlaying("FIRST111111")
            tracker.onPlaying("SECOND22222")
            trackerScope.awaitChildren()

            assertEquals(listOf("https://example/playback/SECOND22222"), pingedUrls)
        } finally {
            trackerScope.cancel()
        }
    }

    @Test
    fun playerRequestSendsSts_atrOmitsDuplicateParams_untrustedHostRejected_andFailedWatchtimeRetriesFromPreviousOffset() = runBlocking {
        val base = server.url("/").toString().trimEnd('/')
        val playerPayload = """
            {
              "playbackTracking": {
                "videostatsPlaybackUrl": { "baseUrl": "$base/api/stats/playback" },
                "atrUrl": { "baseUrl": "$base/api/stats/atr?el=detailpage", "elapsedMediaTimeSeconds": 5 },
                "videostatsWatchtimeUrl": { "baseUrl": "$base/api/stats/watchtime" }
              }
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody(playerPayload))
        server.enqueue(MockResponse().setResponseCode(204)) // playback ping
        server.enqueue(MockResponse().setResponseCode(204)) // atr ping
        server.enqueue(MockResponse().setResponseCode(503)) // failed 30s watchtime -> must NOT advance reportedSeconds
        server.enqueue(MockResponse().setResponseCode(204)) // final watchtime -> must still start at st=0

        val trackerScope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val client = MusicaInnertubeClient(
                baseUrl = "$base/youtubei/v1",
                cookieProvider = { "SAPISID=test_sid; SID=abc" },
                signatureTimestampProvider = { 20123 },
            )
            // Untrusted tracking host must be refused before any network request is made
            assertEquals(0, client.pingTrackingUrl("https://evil.example/api/stats/playback", mapOf("cpn" to "BAD")))
            assertEquals(0, server.requestCount)

            val tracker = PlaybackTracker(
                transport = InnertubeTrackingTransport(client),
                isSignedIn = { true },
                isOnline = { true },
                isSyncEnabled = { true },
                scope = trackerScope,
                cpnGenerator = { "CPN_RETRY_TEST01" },
            )

            tracker.onPlaying("dQw4w9WgXcQ")
            trackerScope.awaitChildren()
            tracker.onProgress("dQw4w9WgXcQ", positionSeconds = 6L)
            trackerScope.awaitChildren()
            tracker.onProgress("dQw4w9WgXcQ", positionSeconds = 35L)
            trackerScope.awaitChildren()
            tracker.onTrackEnded(positionSeconds = 70L)
            trackerScope.awaitChildren()

            val reqPlayer = server.takeRequest(2, TimeUnit.SECONDS)!!
            val playerBody = reqPlayer.body.readUtf8()
            assertTrue("Expected signatureTimestamp in /player request", playerBody.contains("\"signatureTimestamp\":20123"))

            server.takeRequest(2, TimeUnit.SECONDS)!! // playback
            val reqAtr = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertTrue(reqAtr.path!!.contains("cpn=CPN_RETRY_TEST01"))
            assertTrue("atrUrl must not append duplicate ver/c params", !reqAtr.path!!.contains("c=WEB_REMIX"))

            val reqWatchFailed = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertTrue(reqWatchFailed.path!!.contains("st=0"))
            assertTrue(reqWatchFailed.path!!.contains("et=35"))

            val reqWatchFinal = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertTrue("Failed watchtime ping must not advance st offset", reqWatchFinal.path!!.contains("st=0"))
            assertTrue(reqWatchFinal.path!!.contains("et=70"))
            assertTrue(reqWatchFinal.path!!.contains("final=1"))
        } finally {
            trackerScope.cancel()
        }
    }

    @Test
    fun failedAtrIsCappedAndFailedWatchtimeUsesExponentialBackoffToPreventRetryStorm() = runBlocking {
        var atrCalls = 0
        var watchtimeCalls = 0
        var nowMs = 1_000L
        val failingTransport = object : PlaybackTrackingTransport {
            override suspend fun fetchTracking(videoId: String) = PlaybackTrackingUrls(
                playbackUrl = "https://example/api/stats/playback",
                atrUrl = "https://example/api/stats/atr",
                watchtimeUrl = "https://example/api/stats/watchtime",
                atrAfterSeconds = 5L,
            )

            override suspend fun ping(baseUrl: String, params: Map<String, String>): Int {
                return when {
                    baseUrl.endsWith("/playback") -> 204
                    baseUrl.endsWith("/atr") -> {
                        atrCalls++
                        503
                    }
                    baseUrl.endsWith("/watchtime") -> {
                        watchtimeCalls++
                        503
                    }
                    else -> 204
                }
            }
        }

        val trackerScope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val tracker = PlaybackTracker(
                transport = failingTransport,
                isSignedIn = { true },
                isOnline = { true },
                isSyncEnabled = { true },
                scope = trackerScope,
                cpnGenerator = { "CPN_BACKOFF_0001" },
                clockMs = { nowMs },
                atrRetryBaseBackoffMs = 15_000L,
                watchtimeRetryBaseBackoffMs = 15_000L,
            )

            val videoId = "dQw4w9WgXcQ"
            tracker.onPlaying(videoId)
            trackerScope.awaitChildren()

            // First ATR attempt at t=1_000 fails -> enters 15s backoff
            tracker.onProgress(videoId, positionSeconds = 6L)
            trackerScope.awaitChildren()
            assertEquals(1, atrCalls)

            // Rapid 250ms ticks during backoff must NOT storm ATR
            repeat(20) {
                nowMs += 250L
                tracker.onProgress(videoId, positionSeconds = 7L)
                trackerScope.awaitChildren()
            }
            assertEquals("ATR must respect backoff cooldown", 1, atrCalls)

            // After 15s backoff, 2nd (and final) ATR attempt runs and fails -> capped at 2
            nowMs = 17_000L
            tracker.onProgress(videoId, positionSeconds = 20L)
            trackerScope.awaitChildren()
            assertEquals(2, atrCalls)

            // Even far later, ATR must stay capped at 2 attempts
            nowMs = 100_000L
            tracker.onProgress(videoId, positionSeconds = 25L)
            trackerScope.awaitChildren()
            assertEquals("ATR must be capped at 2 attempts", 2, atrCalls)

            // First watchtime failure at t=100_000 -> 15s backoff (next allowed at 115_000)
            tracker.onProgress(videoId, positionSeconds = 35L)
            trackerScope.awaitChildren()
            assertEquals(1, watchtimeCalls)

            // Rapid 250ms ticks inside 15s backoff must NOT storm watchtime
            repeat(20) {
                nowMs += 250L
                tracker.onProgress(videoId, positionSeconds = 36L)
                trackerScope.awaitChildren()
            }
            assertEquals("Watchtime must not storm during 1st backoff", 1, watchtimeCalls)

            // At t=115_000 -> 2nd watchtime failure -> exponential 30s backoff (next allowed at 145_000)
            nowMs = 115_000L
            tracker.onProgress(videoId, positionSeconds = 50L)
            trackerScope.awaitChildren()
            assertEquals(2, watchtimeCalls)

            // At t=135_000 (only +20s < 30s) -> still backed off
            nowMs = 135_000L
            tracker.onProgress(videoId, positionSeconds = 65L)
            trackerScope.awaitChildren()
            assertEquals("Watchtime 2nd failure must apply 30s exponential backoff", 2, watchtimeCalls)

            // At t=145_000 (+30s) -> 3rd attempt allowed
            nowMs = 145_000L
            tracker.onProgress(videoId, positionSeconds = 80L)
            trackerScope.awaitChildren()
            assertEquals(3, watchtimeCalls)
        } finally {
            trackerScope.cancel()
        }
    }

    @Test
    fun openSessionRetryDelayDoesNotHoldMutexOrBlockFinalWatchtimeFlush() = runBlocking {
        val watchtimeFlushed = java.util.concurrent.atomic.AtomicBoolean(false)
        val openDelayStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val transport = object : PlaybackTrackingTransport {
            private var openAttempts = 0
            override suspend fun fetchTracking(videoId: String): PlaybackTrackingUrls? {
                if (videoId == "TRACK_A_111") {
                    return PlaybackTrackingUrls(
                        playbackUrl = "https://example/playback/A",
                        atrUrl = null,
                        watchtimeUrl = "https://example/watchtime/A",
                    )
                }
                openAttempts++
                if (openAttempts == 1) {
                    openDelayStarted.complete(Unit)
                    return null // triggers openRetryDelayMs delay
                }
                return PlaybackTrackingUrls(
                    playbackUrl = "https://example/playback/B",
                    atrUrl = null,
                    watchtimeUrl = null,
                )
            }

            override suspend fun ping(baseUrl: String, params: Map<String, String>): Int {
                if (baseUrl.endsWith("/watchtime/A")) {
                    watchtimeFlushed.set(true)
                }
                return 204
            }
        }

        val trackerScope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val tracker = PlaybackTracker(
                transport = transport,
                isSignedIn = { true },
                isOnline = { true },
                isSyncEnabled = { true },
                scope = trackerScope,
                openRetryDelayMs = 5_000L, // long retry delay that would deadlock if Mutex were held
            )

            // Open Track A cleanly
            tracker.onPlaying("TRACK_A_111")
            trackerScope.awaitChildren()

            // Start Track B whose first open attempt returns null and sleeps 5_000ms
            tracker.onPlaying("TRACK_B_222")
            openDelayStarted.await()

            // End Track A while Track B is sleeping in openSession retry delay; must NOT block!
            val elapsedMs = kotlin.system.measureTimeMillis {
                tracker.onTrackEnded(positionSeconds = 42L)
                // Wait briefly for the final watchtime ping coroutine only
                var waited = 0
                while (!watchtimeFlushed.get() && waited < 100) {
                    kotlinx.coroutines.delay(10L)
                    waited++
                }
            }
            assertTrue("Final watchtime flush must complete without waiting on openSession delay", watchtimeFlushed.get())
            assertTrue("Flush should complete immediately (<1000ms), took ${elapsedMs}ms", elapsedMs < 1_000L)
        } finally {
            trackerScope.cancel()
        }
    }
}
