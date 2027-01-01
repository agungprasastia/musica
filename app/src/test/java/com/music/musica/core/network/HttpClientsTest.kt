package com.music.musica.core.network

import com.music.musica.core.network.HttpClients.withCrossOriginAuthGuard
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpClientsTest {

    @Test
    fun isTrustedGoogleHost_acceptsOfficialDomainsAndRejectsLookalikes() {
        assertTrue(HttpClients.isTrustedGoogleHost("music.youtube.com"))
        assertTrue(HttpClients.isTrustedGoogleHost("youtube.com"))
        assertTrue(HttpClients.isTrustedGoogleHost("rr1.googlevideo.com"))
        assertTrue(HttpClients.isTrustedGoogleHost("accounts.google.com"))
        assertTrue(HttpClients.isTrustedGoogleHost("youtubei.googleapis.com"))

        assertFalse(HttpClients.isTrustedGoogleHost("evil-youtube.com"))
        assertFalse(HttpClients.isTrustedGoogleHost("youtube.com.evil.com"))
        assertFalse(HttpClients.isTrustedGoogleHost("googlevideo.com.attacker.net"))
        assertFalse(HttpClients.isTrustedGoogleHost(null))
        assertFalse(HttpClients.isTrustedGoogleHost(""))
    }

    @Test
    fun withCrossOriginAuthGuard_stripsAuthHeadersOnCleartextHttpAndRedirects() {
        val server = MockWebServer()
        server.start()
        try {
            val client = OkHttpClient.Builder()
                .followRedirects(true)
                .withCrossOriginAuthGuard()
                .build()

            // 1. Direct cleartext HTTP request must strip Cookie / Authorization / Google auth headers
            server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
            val directReq = Request.Builder()
                .url(server.url("/direct"))
                .header("Cookie", "SAPISID=secret")
                .header("Authorization", "SAPISIDHASH 123_abc")
                .header("Proxy-Authorization", "Basic secret")
                .header("X-Goog-AuthUser", "0")
                .header("X-Goog-PageId", "12345")
                .header("X-Goog-Visitor-Id", "CgVISITOR")
                .header("X-Custom-Safe", "keep-me")
                .build()
            client.newCall(directReq).execute().use { resp ->
                assertTrue(resp.isSuccessful)
            }
            val recordedDirect = server.takeRequest()
            assertNull(recordedDirect.getHeader("Cookie"))
            assertNull(recordedDirect.getHeader("Authorization"))
            assertNull(recordedDirect.getHeader("Proxy-Authorization"))
            assertNull(recordedDirect.getHeader("X-Goog-AuthUser"))
            assertNull(recordedDirect.getHeader("X-Goog-PageId"))
            assertNull(recordedDirect.getHeader("X-Goog-Visitor-Id"))
            assertTrue(recordedDirect.getHeader("X-Custom-Safe") == "keep-me")

            // 2. Redirect to cleartext HTTP must also strip auth headers
            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", server.url("/final").toString()),
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody("landed"))
            val redirectReq = Request.Builder()
                .url(server.url("/start"))
                .header("Cookie", "SAPISID=secret")
                .header("Authorization", "SAPISIDHASH 123_abc")
                .build()
            client.newCall(redirectReq).execute().use { resp ->
                assertTrue(resp.isSuccessful)
            }
            server.takeRequest() // /start
            val recordedFinal = server.takeRequest()
            assertNull(recordedFinal.getHeader("Cookie"))
            assertNull(recordedFinal.getHeader("Authorization"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun shouldStripAuthHeaders_allowsHttpsTrustedGoogleAndStripsHttpsUntrustedCrossOrigin() {
        // HTTPS same-host allowed
        assertFalse(
            HttpClients.shouldStripAuthHeaders(
                originHost = "music.youtube.com",
                url = "https://music.youtube.com/youtubei/v1/browse".toHttpUrl(),
            ),
        )
        // HTTPS trusted Google cross-host redirect allowed
        assertFalse(
            HttpClients.shouldStripAuthHeaders(
                originHost = "music.youtube.com",
                url = "https://rr1.googlevideo.com/videoplayback".toHttpUrl(),
            ),
        )
        assertFalse(
            HttpClients.shouldStripAuthHeaders(
                originHost = "www.youtube.com",
                url = "https://youtubei.googleapis.com/youtubei/v1/player".toHttpUrl(),
            ),
        )
        // HTTPS cross-origin untrusted host MUST strip auth
        assertTrue(
            HttpClients.shouldStripAuthHeaders(
                originHost = "music.youtube.com",
                url = "https://cdn.attacker.example/steal".toHttpUrl(),
            ),
        )
        assertTrue(
            HttpClients.shouldStripAuthHeaders(
                originHost = "music.youtube.com",
                url = "https://youtube.com.evil.example/steal".toHttpUrl(),
            ),
        )
        // Cleartext HTTP MUST strip even on trusted Google host
        assertTrue(
            HttpClients.shouldStripAuthHeaders(
                originHost = "music.youtube.com",
                url = "http://music.youtube.com/youtubei/v1/browse".toHttpUrl(),
            ),
        )
        // Cross-origin port change MUST strip even on same host or trusted Google host
        assertTrue(
            HttpClients.shouldStripAuthHeaders(
                originHost = "api.example.com",
                originPort = 443,
                url = "https://api.example.com:8443/steal".toHttpUrl(),
            ),
        )
        assertTrue(
            HttpClients.shouldStripAuthHeaders(
                originHost = "music.youtube.com",
                originPort = 443,
                url = "https://www.youtube.com:8443/steal".toHttpUrl(),
            ),
        )
        // Missing origin tag must fail closed
        assertTrue(
            HttpClients.shouldStripAuthHeaders(
                originHost = null,
                url = "https://music.youtube.com/youtubei/v1/browse".toHttpUrl(),
            ),
        )
    }
}
