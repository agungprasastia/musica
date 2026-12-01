package com.music.musica.data.innertube

import kotlinx.coroutines.test.runTest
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

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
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
        assertTrue(client.movePlaylistItem("VLPL_123", "set_99", "set_01"))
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

        val rMove = server.takeRequest(2, TimeUnit.SECONDS)!!
        val moveBody = rMove.body.readUtf8()
        assertTrue(moveBody.contains("ACTION_MOVE_VIDEO_BEFORE"))
        assertTrue(moveBody.contains("set_01"))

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
        repeat(8) {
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
        assertFalse(client.addSongToPlaylist("VLPL_123", "vid_1"))
        assertFalse(client.deletePlaylist("VLPL_123"))
        assertFalse(client.renamePlaylist("VLPL_123", "New Name"))
        assertFalse(client.removeSongFromPlaylist("VLPL_123", "vid_1", "set_1"))
        assertFalse(client.movePlaylistItem("VLPL_123", "set_1", "set_2"))
        assertFalse(client.setSubscribed("UC_artist", subscribe = true))
        assertFalse(client.ratePlaylist("VLPL_123", like = true))

        assertFalse(client.addSongToPlaylist("VLPL_123", "vid_2"))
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
}
