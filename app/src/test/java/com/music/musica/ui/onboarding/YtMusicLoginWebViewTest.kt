package com.music.musica.ui.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YtMusicLoginWebViewTest {

    @Test
    fun isAllowedLoginUrl_acceptsOfficialGoogleAndYouTubeHostsAndRejectsBypassLookalikes() {
        assertTrue(isAllowedLoginUrl("https://accounts.google.com/ServiceLogin"))
        assertTrue(isAllowedLoginUrl("https://music.youtube.com/"))
        assertTrue(isAllowedLoginUrl("https://www.youtube.com/signin"))
        assertTrue(isAllowedLoginUrl("https://accounts.google.co.id/signin"))
        assertTrue(isAllowedLoginUrl("https://accounts.google.com.br/signin"))
        assertTrue(isAllowedLoginUrl("https://accounts.google.de/signin"))
        assertTrue(isAllowedLoginUrl("https://accounts.google.com/v3/signin?dsh=S-123|456&x=[1]"))

        // Subresource CDN / user-content hosts and non-443 ports must be blocked for top-level login navigation
        assertFalse(isAllowedLoginUrl("https://storage.googleapis.com/attacker-bucket/phish.html"))
        assertFalse(isAllowedLoginUrl("https://lh3.googleusercontent.com/user-content"))
        assertFalse(isAllowedLoginUrl("https://www.gstatic.com/script.js"))
        assertFalse(isAllowedLoginUrl("https://youtu.be/dQw4w9WgXcQ"))
        assertFalse(isAllowedLoginUrl("https://accounts.google.com:8443/ServiceLogin"))
        assertFalse(isAllowedLoginUrl("https://music.youtube.com:8443/"))

        // Non-HTTPS schemes must be blocked
        assertFalse(isAllowedLoginUrl("http://accounts.google.com/ServiceLogin"))
        assertFalse(isAllowedLoginUrl("javascript:alert(1)"))
        assertFalse(isAllowedLoginUrl("file:///data/data/com.music.musica/shared_prefs/musica_secure_auth.xml"))
        assertFalse(isAllowedLoginUrl("data:text/html,<script>alert(1)</script>"))

        // Userinfo / lookalike / untrusted gTLD / dynamic-DNS suffix bypasses must be blocked
        assertFalse(isAllowedLoginUrl("https://accounts.google.com@evil.example/phish"))
        assertFalse(isAllowedLoginUrl("https://user:pass@accounts.google.com/ServiceLogin"))
        assertFalse(isAllowedLoginUrl("https://google.com.evil.example/login"))
        assertFalse(isAllowedLoginUrl("https://evil-youtube.com/"))
        assertFalse(isAllowedLoginUrl("https://google.us.to/phish"))
        assertFalse(isAllowedLoginUrl("https://google.uk.to/phish"))
        assertFalse(isAllowedLoginUrl("https://google.de.vu/phish"))
        assertFalse(isAllowedLoginUrl("https://accounts.google.co.vu/phish"))
        assertFalse(isAllowedLoginUrl("https://google.co.cc/phish"))
        assertFalse(isAllowedLoginUrl("https://google.xyz/phish"))
        assertFalse(isAllowedLoginUrl(null))
        assertFalse(isAllowedLoginUrl(""))
    }

    @Test
    fun parseYtCfgProbeJson_parsesBrandChannelIdentityAndRejectsInvalidPayloads() {
        val raw = """{"loggedIn":"true","visitorData":"CgVISITOR","dataSyncId":"ds_1||ds_2","delegatedSessionId":"1188223344","authUser":"1","clientVersion":"1.20260501.01.00"}"""
        val parsed = parseYtCfgProbeJson(raw)
        assertNotNull(parsed)
        assertTrue(parsed!!.loggedIn)
        assertEquals("CgVISITOR", parsed.visitorData)
        assertEquals("ds_1||ds_2", parsed.dataSyncId)
        assertEquals("1188223344", parsed.delegatedSessionId)
        assertEquals("1", parsed.authUser)
        assertEquals("1.20260501.01.00", parsed.clientVersion)

        assertNull(parseYtCfgProbeJson("null"))
        assertNull(parseYtCfgProbeJson(""))
        assertNull(parseYtCfgProbeJson("not-json"))
    }
}
