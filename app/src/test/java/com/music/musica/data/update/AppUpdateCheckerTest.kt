package com.music.musica.data.update

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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
                  "browser_download_url": "https://github.com/agungprasastia/musica/releases/download/v1.1.0/checksums.txt",
                  "size": 128
                },
                {
                  "name": "musica-v1.1.0.apk",
                  "browser_download_url": "https://github.com/agungprasastia/musica/releases/download/v1.1.0/musica-v1.1.0.apk",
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
        assertEquals("https://github.com/agungprasastia/musica/releases/download/v1.1.0/musica-v1.1.0.apk", info.apkUrl)
        assertEquals(digestHex, info.apkSha256)
        assertEquals("https://github.com/agungprasastia/musica/releases/download/v1.1.0/checksums.txt", info.checksumsUrl)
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
                  "browser_download_url": "https://github.com/agungprasastia/musica/releases/download/v1.2.0/universal.apk",
                  "size": 12000000
                },
                {
                  "name": "musica-v1.2.0-arm64-v8a.apk",
                  "browser_download_url": "https://objects.githubusercontent.com/musica/arm64.apk",
                  "size": 8000000
                }
              ]
            }
        """.trimIndent()

        val armInfo = AppUpdateChecker.parseLatestRelease(payload, "1.0.0", listOf("arm64-v8a"))
        assertEquals("https://objects.githubusercontent.com/musica/arm64.apk", armInfo?.apkUrl)

        val x86Info = AppUpdateChecker.parseLatestRelease(payload, "1.0.0", listOf("x86_64"))
        assertEquals("https://github.com/agungprasastia/musica/releases/download/v1.2.0/universal.apk", x86Info?.apkUrl)
    }

    @Test
    fun isValidDownloadUrl_enforcesStrictGithubAllowlistAndGatesLoopbackBehindTestFlag() {
        assertTrue(AppUpdateChecker.isValidDownloadUrl("https://github.com/agungprasastia/musica/releases/download/v1.1.0/app.apk"))
        assertTrue(AppUpdateChecker.isValidDownloadUrl("https://api.github.com/repos/agungprasastia/musica/releases/latest"))
        assertTrue(AppUpdateChecker.isValidDownloadUrl("https://objects.githubusercontent.com/github-production-release-asset/foo.apk"))
        assertTrue(AppUpdateChecker.isValidDownloadUrl("https://release-assets.githubusercontent.com/github-production-release-asset/foo.apk"))

        assertFalse("Arbitrary HTTPS host must be rejected", AppUpdateChecker.isValidDownloadUrl("https://evil.example.com/musica.apk"))
        assertFalse("Lookalike suffix host must be rejected", AppUpdateChecker.isValidDownloadUrl("https://evilgithub.com/musica.apk"))
        assertFalse("Cleartext github.com must be rejected", AppUpdateChecker.isValidDownloadUrl("http://github.com/musica.apk"))
        assertFalse("Loopback HTTP must be rejected in production", AppUpdateChecker.isValidDownloadUrl("http://127.0.0.1:8080/musica.apk"))
        assertFalse("localhost HTTP must be rejected in production", AppUpdateChecker.isValidDownloadUrl("http://localhost:8080/musica.apk"))

        assertTrue(AppUpdateChecker.isValidDownloadUrl("http://127.0.0.1:8080/musica.apk", allowLoopbackHttp = true))
        assertTrue(AppUpdateChecker.isValidDownloadUrl("http://localhost:8080/musica.apk", allowLoopbackHttp = true))
        assertFalse(AppUpdateChecker.isValidDownloadUrl("http://192.168.1.10:8080/musica.apk", allowLoopbackHttp = true))

        // Port, userinfo, subdomain, and repository path checks
        assertFalse(AppUpdateChecker.isValidDownloadUrl("https://github.com/otheruser/otherrepo/releases/download/v1.0.0/app.apk"))
        assertFalse(AppUpdateChecker.isValidDownloadUrl("https://github.com:8443/agungprasastia/musica/releases/download/v1.1.0/app.apk"))
        assertFalse(AppUpdateChecker.isValidDownloadUrl("https://user@github.com/agungprasastia/musica/releases/download/v1.1.0/app.apk"))
        assertTrue(AppUpdateChecker.isTrustedReleasePageUrl("https://github.com/agungprasastia/musica/releases/tag/v1.1.0"))
        assertFalse(AppUpdateChecker.isTrustedReleasePageUrl("https://gist.github.com/agungprasastia/12345"))
        assertFalse(AppUpdateChecker.isTrustedReleasePageUrl("https://github.com/other/repo/releases/tag/v1.1.0"))
        assertFalse(AppUpdateChecker.isTrustedReleasePageUrl("https://github.com:8443/agungprasastia/musica/releases/tag/v1.1.0"))
    }

    @Test
    fun parseLatestRelease_rejectsUntrustedAssetAndReleaseHosts() {
        val untrustedAssetPayload = """
            {
              "tag_name": "v1.4.0",
              "html_url": "https://github.com/agungprasastia/musica/releases/tag/v1.4.0",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "musica-v1.4.0.apk",
                  "browser_download_url": "https://evil.example.com/musica-v1.4.0.apk",
                  "size": 9000000
                },
                {
                  "name": "checksums.txt",
                  "browser_download_url": "https://evil.example.com/checksums.txt",
                  "size": 128
                }
              ]
            }
        """.trimIndent()

        val info = AppUpdateChecker.parseLatestRelease(untrustedAssetPayload, "1.0.0", listOf("arm64-v8a"))
        assertNotNull(info)
        assertNull("Untrusted APK asset host must be ignored", info?.apkUrl)
        assertNull("Untrusted checksums asset host must be ignored", info?.checksumsUrl)

        val untrustedReleasePage = untrustedAssetPayload.replace(
            "https://github.com/agungprasastia/musica/releases/tag/v1.4.0",
            "https://evil.example.com/releases/v1.4.0",
        )
        assertNull("Untrusted html_url must be rejected", AppUpdateChecker.parseLatestRelease(untrustedReleasePage, "1.0.0"))
    }

    @Test
    fun parseLatestRelease_exactAbiMatchingPreventsX86MatchingX8664AndRejectsIncompatibleSplitOrHttpReleaseUrl() {
        val x8664OnlyPayload = """
            {
              "tag_name": "v1.3.0",
              "html_url": "https://github.com/agungprasastia/musica/releases/tag/v1.3.0",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "musica-v1.3.0-x86_64.apk",
                  "browser_download_url": "https://github.com/agungprasastia/musica/releases/download/v1.3.0/musica-v1.3.0-x86_64.apk",
                  "state": "uploaded",
                  "size": 9000000
                }
              ]
            }
        """.trimIndent()

        val onX86 = AppUpdateChecker.parseLatestRelease(x8664OnlyPayload, "1.0.0", listOf("x86"))
        assertNotNull(onX86)
        assertNull("32-bit x86 must NOT match x86_64 split or fall back to incompatible ABI", onX86?.apkUrl)

        val onX8664 = AppUpdateChecker.parseLatestRelease(x8664OnlyPayload, "1.0.0", listOf("x86_64"))
        assertEquals("musica-v1.3.0-x86_64.apk", onX8664?.apkName)

        val insecureUrlPayload = x8664OnlyPayload.replace("https://github.com/agungprasastia/musica/releases/tag", "http://github.com/agungprasastia/musica/releases/tag")
        assertNull("Non-HTTPS html_url must be rejected", AppUpdateChecker.parseLatestRelease(insecureUrlPayload, "1.0.0", listOf("x86_64")))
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
            val checker = AppUpdateChecker(okHttp = OkHttpClient(), allowLoopbackHttpForTesting = true)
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
            val checker = AppUpdateChecker(okHttp = OkHttpClient(), allowLoopbackHttpForTesting = true)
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
            val checker = AppUpdateChecker(okHttp = OkHttpClient(), allowLoopbackHttpForTesting = true)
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

    @Test
    fun downloadApk_productionDefaultRejectsLoopbackCleartextUrl() = runTest {
        val apkBytes = "loopback-apk".toByteArray()
        val validSha = sha256Hex(apkBytes)
        withHttpServer(mapOf("/musica-v1.3.0.apk" to apkBytes)) { baseUrl ->
            // Production constructor has allowLoopbackHttpForTesting = false
            val checker = AppUpdateChecker(okHttp = OkHttpClient())
            val cacheDir = tempFolder.newFolder("cache-prod-loopback")
            val info = UpdateInfo(
                version = "1.3.0",
                releaseUrl = "https://github.com/agungprasastia/musica/releases/tag/v1.3.0",
                apkName = "musica-v1.3.0.apk",
                apkUrl = "$baseUrl/musica-v1.3.0.apk",
                apkSha256 = validSha,
                apkSize = apkBytes.size.toLong(),
            )

            val file = checker.downloadApkToCacheDir(
                cacheDir = cacheDir,
                info = info,
                resolveMessage = { it.name },
            )

            assertNull(file)
            assertEquals(
                UpdateDownloadState.Failed(UpdateFailureReason.MISSING_APK_URL.name),
                checker.downloadState.value,
            )
        }
    }

    @Test
    fun downloadApk_blocksRedirectToUntrustedHostAndAllowsTrustedRedirect() = runTest {
        val apkBytes = "redirected-release-apk".toByteArray()
        val validSha = sha256Hex(apkBytes)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/evil-redirect") { exchange ->
            exchange.responseHeaders.add("Location", "https://evil.example.com/malicious.apk")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/good-redirect") { exchange ->
            exchange.responseHeaders.add("Location", "/final.apk")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/final.apk") { exchange ->
            exchange.sendResponseHeaders(200, apkBytes.size.toLong())
            exchange.responseBody.use { it.write(apkBytes) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val checker = AppUpdateChecker(okHttp = OkHttpClient(), allowLoopbackHttpForTesting = true)

            val blockedDir = tempFolder.newFolder("cache-evil-redirect")
            val blocked = checker.downloadApkToCacheDir(
                cacheDir = blockedDir,
                info = UpdateInfo(
                    version = "1.5.0",
                    releaseUrl = "$baseUrl/release",
                    apkName = "musica-v1.5.0.apk",
                    apkUrl = "$baseUrl/evil-redirect",
                    apkSha256 = validSha,
                    apkSize = apkBytes.size.toLong(),
                ),
                resolveMessage = { it.name },
            )
            assertNull("Redirect to untrusted host must be blocked", blocked)
            assertTrue(checker.downloadState.value is UpdateDownloadState.Failed)
            assertTrue(
                (checker.downloadState.value as UpdateDownloadState.Failed).message.contains("untrusted", ignoreCase = true),
            )

            val allowedDir = tempFolder.newFolder("cache-good-redirect")
            val allowed = checker.downloadApkToCacheDir(
                cacheDir = allowedDir,
                info = UpdateInfo(
                    version = "1.5.0",
                    releaseUrl = "$baseUrl/release",
                    apkName = "musica-v1.5.0.apk",
                    apkUrl = "$baseUrl/good-redirect",
                    apkSha256 = validSha,
                    apkSize = apkBytes.size.toLong(),
                ),
                resolveMessage = { it.name },
            )
            assertNotNull("Redirect to allowed host must succeed", allowed)
            assertEquals(UpdateDownloadState.Ready(allowed!!, validSha), checker.downloadState.value)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun verifyPackageMetadataForInstall_enforcesPackageCertMatchAndBlocksDowngrade() {
        val certA = "a".repeat(64)
        val certB = "b".repeat(64)
        val installed = AppUpdateChecker.Companion.ApkPackageMetadata(
            packageName = "com.music.musica",
            longVersionCode = 5L,
            signingCertSha256Digests = setOf(certA),
        )

        // Upgrade with matching cert & package passes
        assertTrue(
            AppUpdateChecker.verifyPackageMetadataForInstall(
                archive = installed.copy(longVersionCode = 6L),
                installed = installed,
            ),
        )
        // Same versionCode with matching cert passes
        assertTrue(
            AppUpdateChecker.verifyPackageMetadataForInstall(
                archive = installed.copy(longVersionCode = 5L),
                installed = installed,
            ),
        )
        // Downgrade (archive < installed) MUST fail
        assertFalse(
            AppUpdateChecker.verifyPackageMetadataForInstall(
                archive = installed.copy(longVersionCode = 4L),
                installed = installed,
            ),
        )
        // Signing certificate mismatch MUST fail
        assertFalse(
            AppUpdateChecker.verifyPackageMetadataForInstall(
                archive = installed.copy(longVersionCode = 6L, signingCertSha256Digests = setOf(certB)),
                installed = installed,
            ),
        )
        // Empty signing certs MUST fail closed
        assertFalse(
            AppUpdateChecker.verifyPackageMetadataForInstall(
                archive = installed.copy(longVersionCode = 6L, signingCertSha256Digests = emptySet()),
                installed = installed,
            ),
        )
        // Package name mismatch MUST fail
        assertFalse(
            AppUpdateChecker.verifyPackageMetadataForInstall(
                archive = installed.copy(packageName = "com.evil.impostor", longVersionCode = 6L),
                installed = installed,
            ),
        )
    }

    @Test
    fun downloadApkToCacheDir_cancelDuringChecksumsFetchResetsToIdleInsteadOfChecksumUnavailable() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requestStarted = java.util.concurrent.CountDownLatch(1)
        val releaseServer = java.util.concurrent.CountDownLatch(1)
        server.createContext("/checksums.txt") { exchange ->
            requestStarted.countDown()
            releaseServer.await(2, java.util.concurrent.TimeUnit.SECONDS)
            val body = ByteArray(0)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.close()
        }
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val checker = AppUpdateChecker(allowLoopbackHttpForTesting = true)
            val cacheDir = tempFolder.newFolder("cache-cancel-checksum")
            val job = async(Dispatchers.IO) {
                checker.downloadApkToCacheDir(
                    cacheDir = cacheDir,
                    info = UpdateInfo(
                        version = "1.6.0",
                        releaseUrl = "$baseUrl/release",
                        apkName = "musica-v1.6.0.apk",
                        apkUrl = "$baseUrl/musica-v1.6.0.apk",
                        apkSha256 = null,
                        checksumsUrl = "$baseUrl/checksums.txt",
                        apkSize = 1024L,
                    ),
                    resolveMessage = { it.name },
                )
            }
            assertTrue(requestStarted.await(2, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(UpdateDownloadState.Verifying, checker.downloadState.value)
            checker.cancelDownload()
            releaseServer.countDown()
            assertNull(job.await())
            assertEquals(
                "Cancelled checksums fetch must reset downloadState to Idle instead of Failed(CHECKSUM_UNAVAILABLE)",
                UpdateDownloadState.Idle,
                checker.downloadState.value,
            )
        } finally {
            server.stop(0)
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
