package com.music.musica.data.update

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest

class AppUpdateCheckerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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

    @Test
    fun downloadApk_failsClosedWhenNoChecksumAvailable() = runTest {
        val apkBytes = "fake-apk-payload".toByteArray()
        withHttpServer(mapOf("/musica-v1.1.0.apk" to apkBytes)) { baseUrl ->
            val checker = AppUpdateChecker(okHttp = OkHttpClient())
            val cacheDir = tempFolder.newFolder("cache-no-checksum")
            val info = UpdateInfo(
                version = "1.1.0",
                releaseUrl = "$baseUrl/release",
                apkName = "musica-v1.1.0.apk",
                apkUrl = "$baseUrl/musica-v1.1.0.apk",
                apkSha256 = null,
                checksumsUrl = null,
                apkSize = apkBytes.size.toLong(),
            )

            val file = checker.downloadApkToCacheDir(
                cacheDir = cacheDir,
                info = info,
                resolveMessage = { it.name },
            )

            assertNull(file)
            assertEquals(
                UpdateDownloadState.Failed(UpdateFailureReason.CHECKSUM_UNAVAILABLE.name),
                checker.downloadState.value,
            )
            val updatesDir = File(cacheDir, "updates")
            assertTrue(updatesDir.listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun downloadApk_rejectsChecksumMismatchAndDeletesPartFile() = runTest {
        val apkBytes = "tampered-apk-payload".toByteArray()
        val wrongHash = "0".repeat(64)
        withHttpServer(mapOf("/musica-v1.1.0.apk" to apkBytes)) { baseUrl ->
            val checker = AppUpdateChecker(okHttp = OkHttpClient())
            val cacheDir = tempFolder.newFolder("cache-mismatch")
            val info = UpdateInfo(
                version = "1.1.0",
                releaseUrl = "$baseUrl/release",
                apkName = "musica-v1.1.0.apk",
                apkUrl = "$baseUrl/musica-v1.1.0.apk",
                apkSha256 = wrongHash,
                apkSize = apkBytes.size.toLong(),
            )

            val file = checker.downloadApkToCacheDir(
                cacheDir = cacheDir,
                info = info,
                resolveMessage = { it.name },
            )

            assertNull(file)
            assertEquals(
                UpdateDownloadState.Failed(UpdateFailureReason.CHECKSUM_MISMATCH.name),
                checker.downloadState.value,
            )
            val updatesDir = File(cacheDir, "updates")
            assertTrue(updatesDir.listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun downloadApk_verifiesSha256FromChecksumsFallbackAndTransitionsToReady() = runTest {
        val apkBytes = "verified-release-apk-bytes".toByteArray()
        val validSha = sha256Hex(apkBytes)
        val checksumsBody = "$validSha  musica-v1.2.0.apk\n".toByteArray()
        withHttpServer(
            mapOf(
                "/musica-v1.2.0.apk" to apkBytes,
                "/checksums.txt" to checksumsBody,
            ),
        ) { baseUrl ->
            val checker = AppUpdateChecker(okHttp = OkHttpClient())
            val cacheDir = tempFolder.newFolder("cache-valid")
            val info = UpdateInfo(
                version = "1.2.0",
                releaseUrl = "$baseUrl/release",
                apkName = "musica-v1.2.0.apk",
                apkUrl = "$baseUrl/musica-v1.2.0.apk",
                apkSha256 = null,
                checksumsUrl = "$baseUrl/checksums.txt",
                apkSize = apkBytes.size.toLong(),
            )

            val file = checker.downloadApkToCacheDir(
                cacheDir = cacheDir,
                info = info,
                resolveMessage = { it.name },
            )

            assertNotNull(file)
            assertTrue(file!!.isFile)
            assertEquals(UpdateDownloadState.Ready(file, validSha), checker.downloadState.value)
            assertTrue(AppUpdateChecker.verifyApkForInstall(file, validSha))
            assertFalse(AppUpdateChecker.verifyApkForInstall(file, null))
            assertFalse(AppUpdateChecker.verifyApkForInstall(file, ""))
            assertFalse(AppUpdateChecker.verifyApkForInstall(file, "f".repeat(64)))
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private suspend fun withHttpServer(
        routes: Map<String, ByteArray>,
        block: suspend (baseUrl: String) -> Unit,
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        routes.forEach { (path, payload) ->
            server.createContext(path) { exchange ->
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
        }
    }
}
