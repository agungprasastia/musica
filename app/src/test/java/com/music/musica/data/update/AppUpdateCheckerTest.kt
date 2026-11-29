package com.music.musica.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateCheckerTest {

    @Test
    fun isNewerVersion_comparesNumericAndPrereleaseSemVerCorrectly() {
        assertTrue(AppUpdateChecker.isNewerVersion("1.0.1", "1.0.0"))
        assertTrue(AppUpdateChecker.isNewerVersion("v1.10.0", "v1.2.0"))
        assertTrue(AppUpdateChecker.isNewerVersion("2.0.0", "1.9.9"))
        assertTrue(AppUpdateChecker.isNewerVersion("1.0.0", "1.0.0-rc.1"))
        assertTrue(AppUpdateChecker.isNewerVersion("1.0.0-rc.2", "1.0.0-rc.1"))

        assertFalse(AppUpdateChecker.isNewerVersion("1.0.0", "1.0.0"))
        assertFalse(AppUpdateChecker.isNewerVersion("1.0.0", "1.0.1"))
        assertFalse(AppUpdateChecker.isNewerVersion("1.0.0-rc.1", "1.0.0"))
        assertFalse(AppUpdateChecker.isNewerVersion("invalid", "1.0.0"))
    }

    @Test
    fun parseLatestRelease_extractsUniversalApkDigestAndChecksumsFallback() {
        val digestHex = "a".repeat(64)
        val payload = """
            {
              "tag_name": "v1.1.0",
              "html_url": "https://github.com/agungprasastia/musica/releases/tag/v1.1.0",
              "draft": false,
              "prerelease": false,
              "body": "## Added\n- In-app auto update",
              "assets": [
                {
                  "name": "checksums.txt",
                  "browser_download_url": "https://example.com/checksums.txt",
                  "size": 128
                },
                {
                  "name": "musica-v1.1.0.apk",
                  "browser_download_url": "https://example.com/musica-v1.1.0.apk",
                  "digest": "sha256:$digestHex",
                  "size": 9900000
                }
              ]
            }
        """.trimIndent()

        val info = AppUpdateChecker.parseLatestRelease(
            body = payload,
            currentVersion = "1.0.0",
            supportedAbis = listOf("arm64-v8a"),
        )
        assertNotNull(info)
        assertEquals("1.1.0", info!!.version)
        assertEquals("musica-v1.1.0.apk", info.apkName)
        assertEquals("https://example.com/musica-v1.1.0.apk", info.apkUrl)
        assertEquals(digestHex, info.apkSha256)
        assertEquals("https://example.com/checksums.txt", info.checksumsUrl)
        assertEquals(9900000L, info.apkSize)
        assertEquals("## Added\n- In-app auto update", info.notes)
    }

    @Test
    fun parseLatestRelease_prefersMatchingAbiSplitOverUniversal() {
        val payload = """
            {
              "tag_name": "v1.2.0",
              "html_url": "https://github.com/agungprasastia/musica/releases/tag/v1.2.0",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "musica-v1.2.0.apk",
                  "browser_download_url": "https://example.com/universal.apk",
                  "size": 12000000
                },
                {
                  "name": "musica-v1.2.0-arm64-v8a.apk",
                  "browser_download_url": "https://example.com/arm64.apk",
                  "size": 8000000
                }
              ]
            }
        """.trimIndent()

        val armInfo = AppUpdateChecker.parseLatestRelease(payload, "1.0.0", listOf("arm64-v8a"))
        assertEquals("https://example.com/arm64.apk", armInfo?.apkUrl)

        val x86Info = AppUpdateChecker.parseLatestRelease(payload, "1.0.0", listOf("x86_64"))
        assertEquals("https://example.com/universal.apk", x86Info?.apkUrl)
    }

    @Test
    fun parseLatestRelease_skipsDraftPrereleaseAndOlderVersions() {
        val sameVersion = """{"tag_name":"v1.0.0","html_url":"https://example.com","draft":false,"prerelease":false,"assets":[]}"""
        val draftRelease = """{"tag_name":"v2.0.0","html_url":"https://example.com","draft":true,"prerelease":false,"assets":[]}"""
        val prerelease = """{"tag_name":"v2.0.0-beta.1","html_url":"https://example.com","draft":false,"prerelease":true,"assets":[]}"""

        assertNull(AppUpdateChecker.parseLatestRelease(sameVersion, "1.0.0"))
        assertNull(AppUpdateChecker.parseLatestRelease(draftRelease, "1.0.0"))
        assertNull(AppUpdateChecker.parseLatestRelease(prerelease, "1.0.0"))
    }

    @Test
    fun parseChecksumForAsset_matchesSha256sumOutput() {
        val expectedHash = "0123456789abcdef".repeat(4)
        val checksums = """
            $expectedHash  musica-v1.1.0.apk
            ${"f".repeat(64)} *other-file.apk
        """.trimIndent()

        assertEquals(expectedHash, AppUpdateChecker.parseChecksumForAsset(checksums, "musica-v1.1.0.apk"))
        assertEquals("f".repeat(64), AppUpdateChecker.parseChecksumForAsset(checksums, "other-file.apk"))
        assertNull(AppUpdateChecker.parseChecksumForAsset(checksums, "missing.apk"))
    }
}
