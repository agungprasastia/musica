package com.music.musica.data.innertube

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MusicaInnertubeClientTest {

    private lateinit var server: MockWebServer
    private lateinit var testHttp: HttpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        testHttp = HttpClient(OkHttp) {
            engine {
                preconfigured = OkHttpClient.Builder()
                    .retryOnConnectionFailure(false)
                    .build()
            }
            expectSuccess = false
        }
    }

    @After
    fun tearDown() {
        testHttp.close()
        server.shutdown()
    }

    @Test
    fun browseHome_sendsWebRemixContextLocaleAndSapisidAuthWhenSignedIn() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"responseContext":{"visitorData":"VIS_99"},"contents":{}}"""),
        )

        var capturedVisitor: String? = null
        val client = MusicaInnertubeClient(
            http = testHttp,
            baseUrl = server.url("/youtubei/v1").toString(),
            cookieProvider = { "SAPISID=my_secret_sid; SID=123" },
            visitorDataProvider = { "OLD_VIS" },
            onVisitorDataUpdated = { capturedVisitor = it },
            languageProvider = { "id" },
            regionProvider = { "ID" },
        )

        client.browseHome()

        val req = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull("Expected HTTP request to /youtubei/v1/browse", req)
        assertTrue(req!!.path!!.startsWith("/youtubei/v1/browse"))
        val auth = req.getHeader("Authorization")
        assertNotNull(auth)
        assertTrue(auth!!.startsWith("SAPISIDHASH "))
        assertEquals("https://music.youtube.com", req.getHeader("X-Origin"))
        val body = req.body.readUtf8()
        assertTrue(body.contains("\"clientName\":\"WEB_REMIX\""))
        assertTrue(body.contains("\"hl\":\"id\""))
        assertTrue(body.contains("\"gl\":\"ID\""))
        assertEquals("VIS_99", capturedVisitor)
    }

    @Test
    fun browseHome_continuationSendsTokenDirectlyWithoutRedundantFirstRequest() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"continuationContents":{"sectionListContinuation":{"contents":[]}}}"""),
        )
        val client = MusicaInnertubeClient(
            baseUrl = server.url("/youtubei/v1").toString(),
        )

        client.browseHome(continuation = "NEXT_PAGE_TOKEN")

        val req = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(req)
        assertTrue(req!!.path!!.contains("continuation=NEXT_PAGE_TOKEN"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun remotePlaylistAndLibraryMutationsSendExpectedEndpointsAndPayloads() = runTest {
        repeat(6) {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"status":"STATUS_SUCCEEDED"}"""),
            )
        }
        val client = MusicaInnertubeClient(
            baseUrl = server.url("/youtubei/v1").toString(),
            cookieProvider = { "SAPISID=my_sid; SID=abc" },
        )

        assertTrue(client.renamePlaylist("VLPL_123", "Renamed Mix", "Chill"))
        assertTrue(client.removeSongFromPlaylist("VLPL_123", "vid_1", "set_99"))
        assertTrue(client.deletePlaylist("VLPL_123"))
        assertTrue(client.setSubscribed("UC_artist", subscribe = true))
        assertTrue(client.ratePlaylist("VLPL_456", like = false))

        val rRename = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertTrue(rRename.path!!.startsWith("/youtubei/v1/browse/edit_playlist"))
        val renameBody = rRename.body.readUtf8()
        assertTrue(renameBody.contains("\"playlistId\":\"PL_123\""))
        assertTrue(renameBody.contains("ACTION_SET_PLAYLIST_NAME"))

        val rRemove = server.takeRequest(2, TimeUnit.SECONDS)!!
        val removeBody = rRemove.body.readUtf8()
        assertTrue(removeBody.contains("ACTION_REMOVE_VIDEO"))
        assertTrue(removeBody.contains("set_99"))

        val rDelete = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertTrue(rDelete.path!!.startsWith("/youtubei/v1/playlist/delete"))
        assertTrue(rDelete.body.readUtf8().contains("\"playlistId\":\"PL_123\""))

        val rSub = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertTrue(rSub.path!!.startsWith("/youtubei/v1/subscription/subscribe"))
        assertTrue(rSub.body.readUtf8().contains("UC_artist"))

        val rRate = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertTrue(rRate.path!!.startsWith("/youtubei/v1/like/removelike"))
        assertTrue(rRate.body.readUtf8().contains("\"playlistId\":\"PL_456\""))
    }

    @Test
    fun mutations_returnFalseWhenHttp200ContainsErrorBodyOrStatusFailed() = runTest {
        val errorBody = """{"error":{"code":403,"message":"Request had insufficient authentication scopes.","status":"PERMISSION_DENIED"}}"""
        repeat(7) {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(errorBody),
            )
        }
        repeat(2) {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"status":"STATUS_FAILED"}"""),
            )
        }
        val client = MusicaInnertubeClient(
            baseUrl = server.url("/youtubei/v1").toString(),
            cookieProvider = { "SAPISID=my_sid; SID=abc" },
        )

        assertFalse(client.setLikeStatus("vid_1", com.music.musica.core.model.LikeStatus.LIKE))
        assertFalse(client.addSongToPlaylistWithSetVideoId("VLPL_123", "vid_1").first)
        assertFalse(client.deletePlaylist("VLPL_123"))
        assertFalse(client.renamePlaylist("VLPL_123", "New Name"))
        assertFalse(client.removeSongFromPlaylist("VLPL_123", "vid_1", "set_1"))
        assertFalse(client.setSubscribed("UC_artist", subscribe = true))
        assertFalse(client.ratePlaylist("VLPL_123", like = true))

        assertFalse(client.addSongToPlaylistWithSetVideoId("VLPL_123", "vid_2").first)
        assertFalse(client.renamePlaylist("VLPL_123", "Blocked Rename"))
    }

    @Test
    fun createPlaylist_returnsNullWhenHttp200ContainsErrorBody() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"error":{"code":400,"message":"Invalid playlist title"},"playlistId":"SHOULD_IGNORE"}"""),
        )
        val client = MusicaInnertubeClient(
            baseUrl = server.url("/youtubei/v1").toString(),
            cookieProvider = { "SAPISID=my_sid; SID=abc" },
        )

        assertNull(client.createPlaylist("Bad"))
    }

    @Test
    fun browseHomeSearchAndDetail_throwIoExceptionOnHttpFailureOrErrorBodyInsteadOfEmptySuccess() = runTest {
        server.enqueue(MockResponse().setResponseCode(503).setBody("Service Unavailable"))
        server.enqueue(MockResponse().setResponseCode(429).setBody("Too Many Requests"))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"error":{"code":500,"message":"Internal backend error"}}"""),
        )
        val client = MusicaInnertubeClient(
            baseUrl = server.url("/youtubei/v1").toString(),
        )

        var homeThrew = false
        try {
            client.browseHome()
        } catch (_: java.io.IOException) {
            homeThrew = true
        }
        assertTrue("browseHome must throw IOException on HTTP 503 instead of empty BrowsePage", homeThrew)

        var searchThrew = false
        try {
            client.search("radiohead")
        } catch (_: java.io.IOException) {
            searchThrew = true
        }
        assertTrue("search must throw IOException on HTTP 429 instead of empty SearchPage", searchThrew)

        var detailThrew = false
        try {
            client.browseDetail("MPREb_test")
        } catch (_: java.io.IOException) {
            detailThrew = true
        }
        assertTrue("browseDetail must throw IOException on HTTP 200 error payload", detailThrew)
    }

    @Test
    fun searchTypeahead_anonymousRequestNeverOverwritesSignedInVisitorData() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"responseContext":{"visitorData":"ANON_VISITOR_999"},"contents":{}}"""),
        )

        var updatedVisitor: String? = null
        val client = MusicaInnertubeClient(
            http = testHttp,
            baseUrl = server.url("/youtubei/v1").toString(),
            cookieProvider = { "SAPISID=signed_in_sid; SID=abc" },
            visitorDataProvider = { "SIGNED_IN_VISITOR_123" },
            onVisitorDataUpdated = { updatedVisitor = it },
        )

        client.searchTypeahead("daft punk")

        val req = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertNull("Anonymous typeahead must not send Cookie header", req.getHeader("Cookie"))
        assertNull("Anonymous typeahead must not send Authorization header", req.getHeader("Authorization"))
        assertNull("Anonymous typeahead must NEVER overwrite signed-in visitorData", updatedVisitor)
    }

    @Test
    fun ensureVisitorData_bootstrapsFromSwJsDataWhenMissing() = runTest {
        val mintedVisitor = "CgtBQkNERUZHSElKS0xNTk9QUVJTVFVWV1hZWjAxMjM0NTY3ODkw"
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody(")]}'\n[[\"sw\",[\"$mintedVisitor\"]]]"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"contents":{}}"""),
        )

        var persistedVisitor: String? = null
        val client = MusicaInnertubeClient(
            http = testHttp,
            baseUrl = server.url("/youtubei/v1").toString(),
            swJsDataUrl = server.url("/sw.js_data").toString(),
            visitorDataProvider = { persistedVisitor },
            onVisitorDataUpdated = { persistedVisitor = it },
        )

        client.browseHome()

        val swReq = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/sw.js_data", swReq.path)
        assertEquals(mintedVisitor, persistedVisitor)

        val browseReq = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals(mintedVisitor, browseReq.getHeader("X-Goog-Visitor-Id"))
        assertTrue(browseReq.body.readUtf8().contains(mintedVisitor))
    }

    @Test
    fun fetchSessionScope_cachesLoggedOutSentinelUntilClearedOrCookieChanges() = runTest {
        val signedOutHtml = """<html><script>ytcfg.set({"LOGGED_IN":false,"INNERTUBE_CLIENT_VERSION":"1.20260501.01.00"});</script></html>"""
        val signedInHtml = """<html><script>ytcfg.set({"LOGGED_IN":true,"DATASYNC_ID":"ds_123||","DELEGATED_SESSION_ID":"page_456","SESSION_INDEX":"1","VISITOR_DATA":"VIS_SHELL_1","INNERTUBE_CLIENT_VERSION":"1.20260502.01.00"});</script></html>"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(signedOutHtml))
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody("""{"contents":{}}"""))
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody("""{"contents":{}}"""))
        // After clearSessionScope(), shell is fetched again
        server.enqueue(MockResponse().setResponseCode(200).setBody(signedInHtml))
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody("""{"contents":{}}"""))

        var cookie = "SAPISID=expired_sid; SID=1"
        var capturedVisitor: String? = null
        val client = MusicaInnertubeClient(
            http = testHttp,
            baseUrl = server.url("/youtubei/v1").toString(),
            originUrl = server.url("").toString().trimEnd('/'),
            cookieProvider = { cookie },
            onVisitorDataUpdated = { capturedVisitor = it },
        )

        client.browseHome()
        client.browseHome()

        // Only 1 shell fetch + 2 browse requests = 3 total (NOT 2 shell fetches)
        val req1 = server.takeRequest(2, TimeUnit.SECONDS)!!
        val req2 = server.takeRequest(2, TimeUnit.SECONDS)!!
        val req3 = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/", req1.path)
        assertTrue(req2.path!!.startsWith("/youtubei/v1/browse"))
        assertTrue(req3.path!!.startsWith("/youtubei/v1/browse"))
        assertEquals("1.20260501.01.00", req2.getHeader("X-YouTube-Client-Version"))
        assertNull(capturedVisitor)

        // Reset cache on auth/session change and verify shell is re-fetched
        cookie = "SAPISID=fresh_sid; SID=2"
        client.clearSessionScope()
        client.browseHome()

        val req4 = server.takeRequest(2, TimeUnit.SECONDS)!!
        val req5 = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/", req4.path)
        assertTrue(req5.path!!.startsWith("/youtubei/v1/browse"))
        assertEquals("page_456", req5.getHeader("X-Goog-PageId"))
        assertEquals("1", req5.getHeader("X-Goog-AuthUser"))
        assertEquals("VIS_SHELL_1", capturedVisitor)
    }

    @Test
    fun pingTrackingUrl_doesNotDropParamsOnSubstringCollisionWithExistingQueryKeys() = runTest {
        server.enqueue(MockResponse().setResponseCode(204))

        val base = server.url("/").toString().trimEnd('/')
        val client = MusicaInnertubeClient(
            http = testHttp,
            baseUrl = "$base/youtubei/v1",
            cookieProvider = { "SAPISID=test_sid; SID=abc" },
        )

        // Existing query contains `list=` (ends with `st=`), `cver=` (ends with `ver=`),
        // `doc=` (ends with `c=`), and `set=` (ends with `et=`).
        val trackingUrl = "$base/api/stats/watchtime?ns=yt&list=RDAMVM123&cver=1.20260101.01.00&doc=abc&set=xyz"
        val status = client.pingTrackingUrl(
            baseUrl = trackingUrl,
            queryParams = mapOf(
                "cpn" to "CPN_COLLISION_1",
                "st" to "10",
                "et" to "40",
                "cmt" to "40",
                "ver" to "2",
                "c" to "WEB_REMIX",
            ),
        )
        assertEquals(204, status)

        val req = server.takeRequest(2, TimeUnit.SECONDS)!!
        val parsed = req.requestUrl!!
        assertEquals("10", parsed.queryParameter("st"))
        assertEquals("40", parsed.queryParameter("et"))
        assertEquals("2", parsed.queryParameter("ver"))
        assertEquals("WEB_REMIX", parsed.queryParameter("c"))
        assertEquals("CPN_COLLISION_1", parsed.queryParameter("cpn"))
        // Existing `cver` must NOT be duplicated
        assertEquals(listOf("1.20260101.01.00"), parsed.queryParameterValues("cver"))
    }

    @Test
    fun nonIdempotentPlaylistMutations_doNotRetryOnTransientIoError() = runTest {
        server.enqueue(
            MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST),
        )
        server.enqueue(
            MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST),
        )
        val client = MusicaInnertubeClient(
            http = testHttp,
            baseUrl = server.url("/youtubei/v1").toString(),
            cookieProvider = { "SAPISID=my_sid; SID=abc" },
        )

        var createThrew = false
        try {
            client.createPlaylist("No Duplicate")
        } catch (_: java.io.IOException) {
            createThrew = true
        }
        assertTrue("createPlaylist should propagate IOException without retrying", createThrew)
        assertEquals("createPlaylist must only attempt 1 HTTP request", 1, server.requestCount)

        var addThrew = false
        try {
            client.addSongToPlaylistWithSetVideoId("VLPL_123", "vid_dup_check")
        } catch (_: java.io.IOException) {
            addThrew = true
        }
        assertTrue("addSongToPlaylistWithSetVideoId should propagate IOException without retrying", addThrew)
        assertEquals("addSongToPlaylistWithSetVideoId must only attempt 1 HTTP request", 2, server.requestCount)
    }

    @Test
    fun browseHistory_throwsIoExceptionOnHttpErrorInsteadOfReturningEmptyList() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("Internal Server Error"))
        val client = MusicaInnertubeClient(
            http = testHttp,
            baseUrl = server.url("/youtubei/v1").toString(),
            cookieProvider = { "SAPISID=my_sid; SID=abc" },
        )

        var threw = false
        try {
            client.browseHistory()
        } catch (_: java.io.IOException) {
            threw = true
        }
        assertTrue("browseHistory must throw IOException on HTTP 500 instead of returning emptyList", threw)
    }

    @Test
    fun ensureVisitorDataInternal_doesNotLeakGuestVisitorOrCooldownAcrossSessionChange() = runTest {
        val guestVisitor = "CgtHVUVTVF9WSVNJVE9SXzAxMjM0NTY3ODkwMTIzNDU2Nzg5MDEyMw%3D%3D"
        val signedVisitor = "CgtTSUdORURfVklTSVRPUl8wMTIzNDU2Nzg5MDEyMzQ1Njc4OTAxMjM%3D"
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBodyDelay(250, TimeUnit.MILLISECONDS)
                .addHeader("Content-Type", "application/json")
                .setBody(")]}'\n[[\"sw\",[\"$guestVisitor\"]]]"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody(")]}'\n[[\"sw\",[\"$signedVisitor\"]]]"),
        )

        var activeCookie: String? = null
        var persistedVisitor: String? = null
        val client = MusicaInnertubeClient(
            http = testHttp,
            baseUrl = server.url("/youtubei/v1").toString(),
            swJsDataUrl = server.url("/sw.js_data").toString(),
            cookieProvider = { activeCookie },
            visitorDataProvider = { persistedVisitor },
            onVisitorDataUpdated = { persistedVisitor = it },
        )

        val guestJob = async(Dispatchers.IO) {
            client.ensureVisitorDataInternal(refresh = true, persistToAuthStore = true)
        }
        // Wait for /sw.js_data request to be received, then simulate sign-in before response finishes
        val req1 = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/sw.js_data", req1.path)
        activeCookie = "SAPISID=new_signed_in; SID=1"
        client.clearSessionScope()

        assertNull("Guest bootstrap racing session change must discard stale visitorData", guestJob.await())
        assertNull("Guest visitorData must NOT be persisted for new session", persistedVisitor)

        val signedResult = client.ensureVisitorDataInternal(refresh = false, persistToAuthStore = true)
        assertEquals(signedVisitor, signedResult)
        assertEquals(signedVisitor, persistedVisitor)
    }

    @Test
    fun postMusic_401RetryDoesNotWipeNewAccountScopeOrReplayMutationUnderNewCookie() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBodyDelay(250, TimeUnit.MILLISECONDS)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"error":{"code":401}}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"playlistId":"PL_WRONG_ACCOUNT"}"""),
        )

        var activeCookie = "SAPISID=account_a; SID=1"
        val client = MusicaInnertubeClient(
            http = testHttp,
            baseUrl = server.url("/youtubei/v1").toString(),
            originUrl = server.url("/").toString(),
            cookieProvider = { activeCookie },
            visitorDataProvider = { "CgtWSVNJVE9SXzAxMjM0NTY3ODkwMTIzNDU2Nzg5MDEyMzQ1Njc4OTAx" },
        )
        client.adoptSessionScope(
            cookie = activeCookie,
            dataSyncId = "ds_a",
            pageId = "brand_a",
            persistVisitorData = false,
        )

        val accountACall = async(Dispatchers.IO) {
            client.createPlaylist("Account A Playlist")
        }
        val req1 = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("SAPISID=account_a; SID=1", req1.getHeader("Cookie"))

        // Switch to Account B while Account A's mutation is in flight
        activeCookie = "SAPISID=account_b; SID=2"
        client.adoptSessionScope(
            cookie = activeCookie,
            dataSyncId = "ds_b",
            pageId = "brand_b",
            persistVisitorData = false,
        )

        assertNull("Account A 401 after switch must NOT replay mutation under Account B", accountACall.await())
        assertEquals("No 401 retry request may be sent after account switch", 1, server.requestCount)
    }

    @Test
    fun postMusic_403OnBrandChannelPreservesAdoptedScopeAndDoesNotRetryMutations() = runTest {
        // 1. Non-idempotent mutation returning 403 must NOT clear Brand Channel scope or retry
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":403}}"""))
        // 2. Subsequent browse after mutation 403 must still send adopted Brand Channel headers
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"contents":{}}"""),
        )
        // 3. Idempotent browse hitting 403 refreshes shell (sending adopted headers) and preserves pageId/authUser even if shell returns personal channel 0
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":403}}"""))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"LOGGED_IN":true,"SESSION_INDEX":"0","INNERTUBE_CLIENT_VERSION":"1.20260401.01.00"}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"contents":{}}"""),
        )

        val client = MusicaInnertubeClient(
            http = testHttp,
            baseUrl = server.url("/youtubei/v1").toString(),
            originUrl = server.url("/").toString(),
            cookieProvider = { "SAPISID=brand_sid; SID=1" },
            visitorDataProvider = { "CgtWSVNJVE9SXzAxMjM0NTY3ODkwMTIzNDU2Nzg5MDEyMzQ1Njc4OTAx" },
        )
        client.adoptSessionScope(
            cookie = "SAPISID=brand_sid; SID=1",
            dataSyncId = "108999999",
            pageId = "108999999",
            authUser = "1",
            persistVisitorData = false,
        )

        // Mutation 403: must return null without shell fetch or retry
        assertNull(client.createPlaylist("Read-only target"))
        val mutReq = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("108999999", mutReq.getHeader("X-Goog-PageId"))
        assertEquals("1", mutReq.getHeader("X-Goog-AuthUser"))

        // Next browse still carries exact Brand Channel headers (no scope loss)
        client.browseHome()
        val browseAfterMut = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("108999999", browseAfterMut.getHeader("X-Goog-PageId"))
        assertEquals("1", browseAfterMut.getHeader("X-Goog-AuthUser"))

        // Idempotent browse 403 -> shell refresh -> retry keeps adopted Brand Channel scope
        client.browseHome()
        val first403 = server.takeRequest(2, TimeUnit.SECONDS)!!
        val shellRefresh = server.takeRequest(2, TimeUnit.SECONDS)!!
        val retriedBrowse = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("108999999", first403.getHeader("X-Goog-PageId"))
        assertEquals("/", shellRefresh.path)
        assertEquals("108999999", shellRefresh.getHeader("X-Goog-PageId"))
        assertEquals("1", shellRefresh.getHeader("X-Goog-AuthUser"))
        assertEquals("108999999", retriedBrowse.getHeader("X-Goog-PageId"))
        assertEquals("1", retriedBrowse.getHeader("X-Goog-AuthUser"))
    }

    @Test
    fun browseHome_runsParsingAndVisitorDataPersistenceOnInjectedIoDispatcher() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"responseContext":{"visitorData":"CgtOT1RfT05fTUFJTl8xMjM0NTY3ODkwMTIzNDU2Nzg5MDEyMzQ1Njc4OTA="},"contents":{}}"""),
        )
        val ioExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "innertube-test-io")
        }
        try {
            val callbackThreads = mutableListOf<String>()
            val client = MusicaInnertubeClient(
                http = testHttp,
                baseUrl = server.url("/youtubei/v1").toString(),
                originUrl = server.url("/").toString(),
                onVisitorDataUpdated = { callbackThreads += Thread.currentThread().name },
                ioDispatcher = ioExecutor.asCoroutineDispatcher(),
            )
            client.browseHome()
            assertEquals(1, callbackThreads.size)
            assertTrue(
                "Expected visitorData callback on IO dispatcher, got ${callbackThreads.single()}",
                callbackThreads.single().startsWith("innertube-test-io"),
            )
        } finally {
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun isAllowedTrackingUrl_enforcesHttpsPort443NoUserinfoAndTrustedHost() {
        val client = MusicaInnertubeClient(http = testHttp)
        assertTrue(client.isAllowedTrackingUrl("https://s.youtube.com/api/stats/playback?ns=yt"))
        assertTrue(client.isAllowedTrackingUrl("https://music.youtube.com/api/stats/atr"))
        assertFalse(client.isAllowedTrackingUrl("https://music.youtube.com:8443/api/stats/playback"))
        assertFalse(client.isAllowedTrackingUrl("https://user:pass@music.youtube.com/api/stats/playback"))
        assertFalse(client.isAllowedTrackingUrl("http://music.youtube.com/api/stats/playback"))
        assertFalse(client.isAllowedTrackingUrl("https://evil.example/api/stats/playback"))
    }
}
