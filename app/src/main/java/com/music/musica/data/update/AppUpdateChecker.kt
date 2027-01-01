package com.music.musica.data.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.music.musica.BuildConfig
import com.music.musica.R
import com.music.musica.core.network.HttpClients
import com.music.musica.core.network.toFriendlyMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class UpdateInfo(
    val version: String,
    val releaseUrl: String,
    val apkName: String? = null,
    val apkUrl: String? = null,
    /** Lowercase 64-char hex SHA-256 without `sha256:` prefix when published. */
    val apkSha256: String? = null,
    val checksumsUrl: String? = null,
    val apkSize: Long? = null,
    val notes: String? = null,
)

sealed interface UpdateDownloadState {
    data object Idle : UpdateDownloadState
    data class Downloading(
        val fraction: Float,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : UpdateDownloadState
    data object Verifying : UpdateDownloadState
    data class Ready(
        val file: File,
        val sha256: String = "",
    ) : UpdateDownloadState
    data class Failed(val message: String) : UpdateDownloadState
}

internal enum class UpdateFailureReason {
    MISSING_APK_URL,
    CHECKSUM_UNAVAILABLE,
    CHECKSUM_MISMATCH,
}

sealed interface UpdateCheckResult {
    data class Available(val info: UpdateInfo) : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data class Failed(val message: String) : UpdateCheckResult
}

enum class InstallLaunchResult {
    LAUNCHED_INSTALLER,
    NEEDS_INSTALL_PERMISSION,
    FAILED,
}

/**
 * Checks GitHub Releases for newer Musica APKs, streams downloads to app cache with
 * strict host + redirect validation and SHA-256 verification, and verifies package identity,
 * signing certificate digest, and non-downgrade version code before launching Android's installer.
 */
class AppUpdateChecker internal constructor(
    okHttp: OkHttpClient = HttpClients.okHttp,
    private val latestReleaseUrl: String = DEFAULT_LATEST_RELEASE_URL,
    private val allowLoopbackHttpForTesting: Boolean = false,
) {
    constructor(
        okHttp: OkHttpClient = HttpClients.okHttp,
        latestReleaseUrl: String = DEFAULT_LATEST_RELEASE_URL,
    ) : this(
        okHttp = okHttp,
        latestReleaseUrl = latestReleaseUrl,
        allowLoopbackHttpForTesting = false,
    )

    // Disable automatic redirects so every redirect hop is explicitly checked against the GitHub host allowlist.
    private val updateClient: OkHttpClient = okHttp.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val _availableUpdate = MutableStateFlow<UpdateInfo?>(null)
    val availableUpdate: StateFlow<UpdateInfo?> = _availableUpdate.asStateFlow()

    private val _downloadState = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val downloadState: StateFlow<UpdateDownloadState> = _downloadState.asStateFlow()

    private val callLock = Any()
    private val downloadMutex = Mutex()
    private val downloadAttemptSeq = AtomicLong(0L)
    @Volatile
    private var activeAttemptId: Long = 0L
    @Volatile
    private var cancelledAttemptId: Long = -1L
    private var activeCall: Call? = null
    private var activeCallAttemptId: Long = 0L

    private fun executeWithValidatedRedirects(
        initialRequest: Request,
        attemptId: Long? = null,
    ): Response {
        var currentRequest = initialRequest
        var hops = 0
        while (true) {
            if (!isValidDownloadUrl(currentRequest.url.toString(), allowLoopbackHttpForTesting)) {
                throw SecurityException("Blocked untrusted update URL host: ${currentRequest.url.host}")
            }
            val call = updateClient.newCall(currentRequest)
            if (attemptId != null) {
                synchronized(callLock) {
                    if (attemptId <= cancelledAttemptId) {
                        throw IOException("Update download cancelled")
                    }
                    activeCall = call
                    activeCallAttemptId = attemptId
                }
            }
            val response = call.execute()
            if (response.code in REDIRECT_STATUS_CODES) {
                val location = response.header("Location")
                response.close()
                if (location.isNullOrBlank()) {
                    throw IOException("Update redirect response ${response.code} missing Location header")
                }
                if (++hops > MAX_REDIRECT_HOPS) {
                    throw IOException("Too many update redirects (>$MAX_REDIRECT_HOPS)")
                }
                val nextUrl = currentRequest.url.resolve(location)
                    ?: throw SecurityException("Invalid update redirect target: $location")
                if (!isValidDownloadUrl(nextUrl.toString(), allowLoopbackHttpForTesting)) {
                    throw SecurityException("Blocked redirect to untrusted host: ${nextUrl.host}")
                }
                currentRequest = Request.Builder()
                    .url(nextUrl)
                    .header("User-Agent", currentRequest.header("User-Agent") ?: "Musica/${BuildConfig.VERSION_NAME}")
                    .apply {
                        currentRequest.header("Accept")?.let { header("Accept", it) }
                    }
                    .get()
                    .build()
                continue
            }
            return response
        }
    }

    suspend fun checkForUpdate(
        context: Context,
        currentVersion: String = BuildConfig.VERSION_NAME,
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(latestReleaseUrl)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Musica/$currentVersion")
                .build()
            executeWithValidatedRedirects(request).use { response ->
                if (response.code == 404) {
                    _availableUpdate.value = null
                    return@withContext UpdateCheckResult.UpToDate
                }
                if (!response.isSuccessful) {
                    return@withContext UpdateCheckResult.Failed(
                        IllegalStateException("HTTP ${response.code}").toFriendlyMessage(context),
                    )
                }
                val body = readBoundedBodyText(response.body.byteStream(), MAX_RELEASE_JSON_BYTES)
                    ?: return@withContext UpdateCheckResult.Failed(
                        IllegalStateException("Release metadata exceeds size limit").toFriendlyMessage(context),
                    )
                val info = parseLatestRelease(
                    body = body,
                    currentVersion = currentVersion,
                    supportedAbis = Build.SUPPORTED_ABIS.toList(),
                )
                if (info != null) {
                    val prev = _availableUpdate.value
                    _availableUpdate.value = info
                    if (prev?.version != info.version &&
                        _downloadState.value !is UpdateDownloadState.Downloading &&
                        _downloadState.value !is UpdateDownloadState.Verifying
                    ) {
                        _downloadState.value = UpdateDownloadState.Idle
                    }
                    UpdateCheckResult.Available(info)
                } else {
                    _availableUpdate.value = null
                    UpdateCheckResult.UpToDate
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            UpdateCheckResult.Failed(e.toFriendlyMessage(context))
        }
    }

    suspend fun downloadApk(
        context: Context,
        info: UpdateInfo,
    ): File? = downloadApkToCacheDir(
        cacheDir = context.cacheDir,
        info = info,
        resolveMessage = { reason ->
            when (reason) {
                UpdateFailureReason.MISSING_APK_URL -> context.getString(R.string.update_failed_download)
                UpdateFailureReason.CHECKSUM_UNAVAILABLE -> context.getString(R.string.update_checksum_unavailable)
                UpdateFailureReason.CHECKSUM_MISMATCH -> context.getString(R.string.update_checksum_failed)
            }
        },
        formatError = { error -> error.toFriendlyMessage(context) },
    )

    internal suspend fun downloadApkToCacheDir(
        cacheDir: File,
        info: UpdateInfo,
        resolveMessage: (UpdateFailureReason) -> String,
        formatError: (Throwable) -> String = { it.message ?: "Download error" },
    ): File? = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            if (!isActive) return@withLock null
            val url = info.apkUrl?.takeIf {
                it.isNotBlank() && isValidDownloadUrl(it, allowLoopbackHttpForTesting)
            } ?: run {
                _downloadState.value = UpdateDownloadState.Failed(
                    resolveMessage(UpdateFailureReason.MISSING_APK_URL),
                )
                return@withLock null
            }

            val attemptId = synchronized(callLock) {
                val next = downloadAttemptSeq.incrementAndGet()
                activeAttemptId = next
                next
            }
            fun isCancelled(): Boolean = !isActive || attemptId <= cancelledAttemptId

            val updatesDir = File(cacheDir, CACHE_SUBDIR).apply { mkdirs() }
            val safeVersion = info.version.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val partFile = File(updatesDir, "musica-v$safeVersion.apk.part")
            val finalFile = File(updatesDir, "musica-v$safeVersion.apk")

            try {
                // Fail closed: require a valid 64-char SHA-256 checksum before downloading or installing.
                _downloadState.value = UpdateDownloadState.Verifying
                val expectedSha256 = resolveExpectedSha256(info, attemptId)
                    ?.trim()
                    ?.takeIf { HEX_64_REGEX.matches(it) }
                    ?.lowercase(Locale.ROOT)
                if (isCancelled()) {
                    partFile.delete()
                    finalFile.delete()
                    _downloadState.value = UpdateDownloadState.Idle
                    return@withLock null
                }
                if (expectedSha256 == null) {
                    partFile.delete()
                    finalFile.delete()
                    _downloadState.value = UpdateDownloadState.Failed(
                        resolveMessage(UpdateFailureReason.CHECKSUM_UNAVAILABLE),
                    )
                    return@withLock null
                }

                _downloadState.value = UpdateDownloadState.Downloading(0f, 0L, info.apkSize ?: -1L)

                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Musica/${BuildConfig.VERSION_NAME}")
                    .build()

                executeWithValidatedRedirects(request, attemptId = attemptId).use { response ->
                    if (!response.isSuccessful) {
                        _downloadState.value = UpdateDownloadState.Failed(
                            formatError(IllegalStateException("HTTP ${response.code}")),
                        )
                        return@withLock null
                    }
                    val body = response.body
                    val totalBytes = body.contentLength().takeIf { it > 0L } ?: (info.apkSize ?: -1L)
                    if (totalBytes > MAX_APK_BYTES) {
                        _downloadState.value = UpdateDownloadState.Failed(
                            formatError(IllegalStateException("APK exceeds maximum allowed size")),
                        )
                        return@withLock null
                    }
                    val digest = MessageDigest.getInstance("SHA-256")
                    var downloaded = 0L
                    var lastReportedMs = 0L

                    partFile.outputStream().buffered().use { out ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                if (isCancelled()) {
                                    partFile.delete()
                                    _downloadState.value = UpdateDownloadState.Idle
                                    return@withLock null
                                }
                                val read = input.read(buffer)
                                if (read <= 0) break
                                downloaded += read
                                if (downloaded > MAX_APK_BYTES) {
                                    throw IllegalStateException("APK exceeds maximum allowed size")
                                }
                                out.write(buffer, 0, read)
                                digest.update(buffer, 0, read)
                                val now = System.currentTimeMillis()
                                if (now - lastReportedMs >= 80L || (totalBytes > 0L && downloaded >= totalBytes)) {
                                    lastReportedMs = now
                                    val fraction = if (totalBytes > 0L) {
                                        (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                    } else {
                                        0f
                                    }
                                    _downloadState.value = UpdateDownloadState.Downloading(
                                        fraction = fraction,
                                        downloadedBytes = downloaded,
                                        totalBytes = totalBytes,
                                    )
                                }
                            }
                        }
                    }

                    if (isCancelled()) {
                        partFile.delete()
                        _downloadState.value = UpdateDownloadState.Idle
                        return@withLock null
                    }

                    _downloadState.value = UpdateDownloadState.Verifying
                    val expectedSize = info.apkSize?.takeIf { it > 0L }
                    if (expectedSize != null && downloaded != expectedSize) {
                        partFile.delete()
                        finalFile.delete()
                        _downloadState.value = UpdateDownloadState.Failed(
                            resolveMessage(UpdateFailureReason.CHECKSUM_MISMATCH),
                        )
                        return@withLock null
                    }

                    val actualSha256 = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
                    if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
                        partFile.delete()
                        finalFile.delete()
                        _downloadState.value = UpdateDownloadState.Failed(
                            resolveMessage(UpdateFailureReason.CHECKSUM_MISMATCH),
                        )
                        return@withLock null
                    }

                    if (isCancelled()) {
                        partFile.delete()
                        _downloadState.value = UpdateDownloadState.Idle
                        return@withLock null
                    }

                    if (finalFile.exists()) finalFile.delete()
                    if (!partFile.renameTo(finalFile)) {
                        try {
                            partFile.copyTo(finalFile, overwrite = true)
                        } catch (copyErr: Throwable) {
                            finalFile.delete()
                            throw copyErr
                        } finally {
                            partFile.delete()
                        }
                    }
                    _downloadState.value = UpdateDownloadState.Ready(finalFile, actualSha256)
                    finalFile
                }
            } catch (ce: CancellationException) {
                partFile.delete()
                _downloadState.value = UpdateDownloadState.Idle
                throw ce
            } catch (e: Throwable) {
                partFile.delete()
                if (isCancelled()) {
                    _downloadState.value = UpdateDownloadState.Idle
                } else {
                    _downloadState.value = UpdateDownloadState.Failed(formatError(e))
                }
                null
            } finally {
                synchronized(callLock) {
                    if (activeCallAttemptId == attemptId) {
                        activeCall = null
                        activeCallAttemptId = 0L
                    }
                }
            }
        }
    }

    private fun resolveExpectedSha256(info: UpdateInfo, attemptId: Long): String? {
        info.apkSha256
            ?.trim()
            ?.removePrefix("sha256:")
            ?.takeIf { HEX_64_REGEX.matches(it) }
            ?.lowercase(Locale.ROOT)
            ?.let { return it }
        val checksumsUrl = info.checksumsUrl?.takeIf {
            it.isNotBlank() && isValidDownloadUrl(it, allowLoopbackHttpForTesting)
        } ?: return null
        val assetName = info.apkName?.takeIf { it.isNotBlank() } ?: return null
        return runCatching {
            val req = Request.Builder()
                .url(checksumsUrl)
                .header("User-Agent", "Musica/${BuildConfig.VERSION_NAME}")
                .build()
            executeWithValidatedRedirects(req, attemptId = attemptId).use { res ->
                if (!res.isSuccessful) return@use null
                val raw = readBoundedBodyText(res.body.byteStream(), MAX_CHECKSUMS_BYTES) ?: return@use null
                parseChecksumForAsset(raw, assetName)
            }
        }.getOrNull()
    }

    fun cancelDownload() {
        val toCancel = synchronized(callLock) {
            cancelledAttemptId = maxOf(cancelledAttemptId, activeAttemptId)
            activeCall
        }
        runCatching { toCancel?.cancel() }
    }

    fun resetDownloadState() {
        _downloadState.value = UpdateDownloadState.Idle
    }

    /**
     * Verifies APK integrity and package identity on [Dispatchers.IO] before launching Android's
     * system package installer on the main thread (never hashing 30–100 MB APKs on Main).
     */
    suspend fun installApkAsync(
        context: Context,
        file: File,
        expectedSha256: String? = (downloadState.value as? UpdateDownloadState.Ready)
            ?.takeIf { it.file == file }
            ?.sha256,
    ): InstallLaunchResult = downloadMutex.withLock {
        val verified = withContext(Dispatchers.IO) {
            verifyApkAndPackageForInstall(context, file, expectedSha256)
        }
        if (!verified) {
            withContext(Dispatchers.IO) {
                try {
                    file.delete()
                } catch (_: Throwable) {
                }
            }
            _downloadState.value = UpdateDownloadState.Failed(
                context.getString(R.string.update_install_failed),
            )
            return@withLock InstallLaunchResult.FAILED
        }
        withContext(Dispatchers.Main.immediate) {
            launchInstallerIntent(context, file)
        }
    }

    private fun launchInstallerIntent(context: Context, file: File): InstallLaunchResult {
        if (!context.packageManager.canRequestPackageInstalls()) {
            return runCatching {
                val settingsIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    "package:${context.packageName}".toUri(),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(settingsIntent)
                InstallLaunchResult.NEEDS_INSTALL_PERMISSION
            }.getOrDefault(InstallLaunchResult.FAILED)
        }
        return runCatching {
            val apkUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(installIntent)
            InstallLaunchResult.LAUNCHED_INSTALLER
        }.getOrDefault(InstallLaunchResult.FAILED)
    }

    suspend fun clearStaleCache(context: Context) = downloadMutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                File(context.cacheDir, CACHE_SUBDIR).listFiles()?.forEach { it.delete() }
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        const val DEFAULT_LATEST_RELEASE_URL =
            "https://api.github.com/repos/agungprasastia/musica/releases/latest"
        private const val CACHE_SUBDIR = "updates"
        private const val EXPECTED_REPO_PATH_PREFIX = "/agungprasastia/musica/"
        private const val EXPECTED_API_REPO_PATH_PREFIX = "/repos/agungprasastia/musica/"
        private const val MAX_RELEASE_JSON_BYTES = 1024 * 1024
        private const val MAX_CHECKSUMS_BYTES = 256 * 1024
        private const val MAX_APK_BYTES = 250L * 1024L * 1024L
        private const val MAX_REDIRECT_HOPS = 5
        private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)
        private val ALLOWED_DOWNLOAD_HOSTS = setOf(
            "github.com",
            "api.github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
        )
        private val HEX_64_REGEX = Regex("^[0-9a-fA-F]{64}$")

        fun isTrustedReleasePageUrl(url: String?): Boolean {
            val parsed = url?.trim()?.toHttpUrlOrNull() ?: return false
            if (!parsed.isHttps || parsed.port != 443) return false
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
            val host = parsed.host.lowercase(Locale.ROOT)
            return host == "github.com" &&
                parsed.encodedPath.startsWith(EXPECTED_REPO_PATH_PREFIX, ignoreCase = true)
        }

        internal fun isValidDownloadUrl(
            url: String,
            allowLoopbackHttp: Boolean = false,
        ): Boolean {
            val parsed = url.trim().toHttpUrlOrNull() ?: return false
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
            val host = parsed.host.lowercase(Locale.ROOT)
            if (parsed.isHttps) {
                if (parsed.port != 443 || host !in ALLOWED_DOWNLOAD_HOSTS) return false
                return when (host) {
                    "github.com" -> parsed.encodedPath.startsWith(EXPECTED_REPO_PATH_PREFIX, ignoreCase = true)
                    "api.github.com" -> parsed.encodedPath.startsWith(EXPECTED_API_REPO_PATH_PREFIX, ignoreCase = true)
                    else -> true
                }
            }
            return allowLoopbackHttp && (host == "127.0.0.1" || host == "localhost")
        }

        private fun readBoundedBodyText(stream: java.io.InputStream, maxBytes: Int): String? {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8 * 1024)
            var total = 0
            stream.use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) return null
                    out.write(buf, 0, read)
                }
            }
            return out.toString(Charsets.UTF_8.name())
        }

        private fun extractAssetAbi(assetName: String): String? {
            // Match longest/most-specific ABI first so "x86_64" never collides with 32-bit "x86".
            val orderedAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
            for (abi in orderedAbis) {
                val pattern = Regex(
                    """(?:^|[-_.])(${Regex.escape(abi)})(?:\.apk$|[-.](?!64)|$)""",
                    RegexOption.IGNORE_CASE,
                )
                if (pattern.containsMatchIn(assetName)) return abi
            }
            return null
        }

        internal data class ReleaseApkAsset(
            val name: String,
            val url: String,
            val sha256: String?,
            val size: Long?,
        )

        internal fun parseLatestRelease(
            body: String,
            currentVersion: String,
            supportedAbis: List<String> = emptyList(),
        ): UpdateInfo? {
            val root = runCatching { HttpClients.json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return null
            if (root["draft"]?.jsonPrimitive?.booleanOrNull == true) return null
            if (root["prerelease"]?.jsonPrimitive?.booleanOrNull == true) return null

            val rawTag = root["tag_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val releaseUrl = root["html_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (rawTag.isBlank() || releaseUrl.isBlank()) return null
            if (!isTrustedReleasePageUrl(releaseUrl)) return null

            val latestVersion = rawTag.removePrefix("v").removePrefix("V")
            if (!isNewerVersion(latestVersion, currentVersion)) return null

            val assets = root["assets"]?.let { runCatching { it.jsonArray }.getOrNull() }
            val apkAsset = assets?.let { selectReleaseApkAsset(it, supportedAbis) }
            val checksumsUrl = assets?.firstNotNullOfOrNull { el ->
                val obj = runCatching { el.jsonObject }.getOrNull() ?: return@firstNotNullOfOrNull null
                val state = obj["state"]?.jsonPrimitive?.contentOrNull
                if (state != null && !state.equals("uploaded", ignoreCase = true)) return@firstNotNullOfOrNull null
                val name = obj["name"]?.jsonPrimitive?.contentOrNull?.lowercase(Locale.ROOT) ?: return@firstNotNullOfOrNull null
                if (name == "checksums.txt" || name == "sha256sums.txt") {
                    obj["browser_download_url"]?.jsonPrimitive?.contentOrNull
                        ?.takeIf { isValidDownloadUrl(it) }
                } else {
                    null
                }
            }
            val notes = root["body"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }

            return UpdateInfo(
                version = latestVersion,
                releaseUrl = releaseUrl,
                apkName = apkAsset?.name,
                apkUrl = apkAsset?.url,
                apkSha256 = apkAsset?.sha256,
                checksumsUrl = checksumsUrl,
                apkSize = apkAsset?.size,
                notes = notes,
            )
        }

        internal fun selectReleaseApkAsset(
            assets: JsonArray,
            supportedAbis: List<String>,
            preferredPrefix: String = "musica",
        ): ReleaseApkAsset? {
            val parsed = assets.mapNotNull { element ->
                val obj = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
                val state = obj["state"]?.jsonPrimitive?.contentOrNull
                if (state != null && !state.equals("uploaded", ignoreCase = true)) return@mapNotNull null
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                if (!name.endsWith(".apk", ignoreCase = true)) return@mapNotNull null
                val url = obj["browser_download_url"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { isValidDownloadUrl(it) }
                    ?: return@mapNotNull null
                val rawDigest = obj["digest"]?.jsonPrimitive?.contentOrNull?.trim()
                val sha256 = rawDigest
                    ?.removePrefix("sha256:")
                    ?.takeIf { HEX_64_REGEX.matches(it) }
                    ?.lowercase(Locale.ROOT)
                val size = obj["size"]?.jsonPrimitive?.longOrNull
                ReleaseApkAsset(name = name, url = url, sha256 = sha256, size = size)
            }
            if (parsed.isEmpty()) return null

            val scoped = parsed.filter { it.name.startsWith(preferredPrefix, ignoreCase = true) }
            if (scoped.isEmpty()) return null

            for (abi in supportedAbis) {
                val abiMatch = scoped.firstOrNull {
                    extractAssetAbi(it.name).equals(abi, ignoreCase = true)
                }
                if (abiMatch != null) return abiMatch
            }
            // Fall back ONLY to a universal APK (never an incompatible ABI split).
            return scoped.firstOrNull { asset ->
                extractAssetAbi(asset.name) == null
            }
        }

        internal data class ApkPackageMetadata(
            val packageName: String,
            val longVersionCode: Long,
            val signingCertSha256Digests: Set<String>,
        )

        internal fun verifyPackageMetadataForInstall(
            archive: ApkPackageMetadata,
            installed: ApkPackageMetadata,
        ): Boolean {
            if (archive.packageName != installed.packageName) return false
            if (archive.longVersionCode < installed.longVersionCode) return false
            if (installed.signingCertSha256Digests.isEmpty() || archive.signingCertSha256Digests.isEmpty()) {
                return false
            }
            return archive.signingCertSha256Digests == installed.signingCertSha256Digests
        }

        internal fun verifyApkAndPackageForInstall(
            context: Context,
            file: File,
            expectedSha256: String?,
        ): Boolean {
            if (!verifyApkForInstall(file, expectedSha256)) return false
            val archiveMeta = readArchivePackageMetadata(context.packageManager, file) ?: return false
            val installedMeta = readInstalledPackageMetadata(context.packageManager, context.packageName) ?: return false
            return verifyPackageMetadataForInstall(archive = archiveMeta, installed = installedMeta)
        }

        private fun readArchivePackageMetadata(
            pm: PackageManager,
            file: File,
        ): ApkPackageMetadata? {
            val info = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    @Suppress("DEPRECATION")
                    val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
                    pm.getPackageArchiveInfo(
                        file.absolutePath,
                        PackageManager.PackageInfoFlags.of(flags.toLong()),
                    )
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    @Suppress("DEPRECATION")
                    val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
                    pm.getPackageArchiveInfo(file.absolutePath, flags)
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNATURES)
                }
            }.getOrNull() ?: return null
            return extractPackageMetadata(info)
        }

        private fun readInstalledPackageMetadata(
            pm: PackageManager,
            packageName: String,
        ): ApkPackageMetadata? {
            val info = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    @Suppress("DEPRECATION")
                    val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
                    pm.getPackageInfo(
                        packageName,
                        PackageManager.PackageInfoFlags.of(flags.toLong()),
                    )
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    @Suppress("DEPRECATION")
                    val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
                    pm.getPackageInfo(packageName, flags)
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
                }
            }.getOrNull() ?: return null
            return extractPackageMetadata(info)
        }

        private fun extractPackageMetadata(info: PackageInfo): ApkPackageMetadata? {
            val pkg = info.packageName.takeIf { it.isNotBlank() } ?: return null
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val signingInfo = info.signingInfo
                if (signingInfo != null) {
                    if (signingInfo.hasMultipleSigners()) {
                        signingInfo.apkContentsSigners
                    } else {
                        signingInfo.apkContentsSigners?.takeIf { it.isNotEmpty() }
                            ?: signingInfo.signingCertificateHistory
                    }
                } else {
                    @Suppress("DEPRECATION")
                    info.signatures
                }
            } else {
                @Suppress("DEPRECATION")
                info.signatures
            } ?: return null
            val digests = signatures.mapNotNullTo(LinkedHashSet()) { sig ->
                runCatching {
                    val bytes = sig.toByteArray()
                    if (bytes.isEmpty()) return@runCatching null
                    MessageDigest.getInstance("SHA-256")
                        .digest(bytes)
                        .joinToString("") { "%02x".format(Locale.ROOT, it) }
                }.getOrNull()
            }
            if (digests.isEmpty()) return null
            return ApkPackageMetadata(
                packageName = pkg,
                longVersionCode = versionCode,
                signingCertSha256Digests = digests,
            )
        }

        internal fun verifyApkForInstall(file: File, expectedSha256: String?): Boolean {
            if (!file.isFile) return false
            val normalizedExpected = expectedSha256
                ?.trim()
                ?.removePrefix("sha256:")
                ?.takeIf { HEX_64_REGEX.matches(it) }
                ?: return false
            val actual = computeFileSha256(file) ?: return false
            return actual.equals(normalizedExpected, ignoreCase = true)
        }

        internal fun computeFileSha256(file: File): String? {
            if (!file.isFile) return null
            return runCatching {
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().buffered().use { input ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        digest.update(buffer, 0, read)
                    }
                }
                digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
            }.getOrNull()
        }

        internal fun parseChecksumForAsset(checksumsText: String, assetName: String): String? {
            val targetName = assetName.trim()
            if (targetName.isBlank()) return null
            for (rawLine in checksumsText.lineSequence()) {
                val line = rawLine.trim()
                if (line.isBlank()) continue
                val parts = line.split(Regex("\\s+"), limit = 2)
                if (parts.size < 2) continue
                val hash = parts[0].trim()
                val fileName = parts[1].trim().removePrefix("*").removePrefix("./")
                if (HEX_64_REGEX.matches(hash) && fileName.equals(targetName, ignoreCase = true)) {
                    return hash.lowercase(Locale.ROOT)
                }
            }
            return null
        }

        internal fun isNewerVersion(latest: String, current: String): Boolean {
            val latestParsed = parseSemVer(latest) ?: return false
            val currentParsed = parseSemVer(current) ?: return false
            val maxLen = maxOf(latestParsed.numbers.size, currentParsed.numbers.size)
            for (i in 0 until maxLen) {
                val l = latestParsed.numbers.getOrElse(i) { 0 }
                val c = currentParsed.numbers.getOrElse(i) { 0 }
                if (l != c) return l > c
            }
            // Same core version: stable (no prerelease) > prerelease
            val lp = latestParsed.preRelease
            val cp = currentParsed.preRelease
            if (lp == null && cp == null) return false
            if (lp == null) return true
            if (cp == null) return false
            return comparePreRelease(lp, cp) > 0
        }

        private data class ParsedSemVer(
            val numbers: List<Int>,
            val preRelease: String?,
        )

        private fun parseSemVer(raw: String): ParsedSemVer? {
            val clean = raw.trim().removePrefix("v").removePrefix("V").substringBefore('+')
            if (clean.isBlank()) return null
            val dashIdx = clean.indexOf('-')
            val corePart = if (dashIdx >= 0) clean.substring(0, dashIdx) else clean
            val prePart = if (dashIdx >= 0) clean.substring(dashIdx + 1).ifBlank { null } else null
            val nums = corePart.split('.').map { it.toIntOrNull() ?: return null }
            return ParsedSemVer(nums, prePart)
        }

        private fun comparePreRelease(a: String, b: String): Int {
            val partsA = a.split('.')
            val partsB = b.split('.')
            val len = maxOf(partsA.size, partsB.size)
            for (i in 0 until len) {
                val pa = partsA.getOrNull(i) ?: return -1
                val pb = partsB.getOrNull(i) ?: return 1
                val na = pa.toIntOrNull()
                val nb = pb.toIntOrNull()
                val cmp = when {
                    na != null && nb != null -> na.compareTo(nb)
                    na != null -> -1
                    nb != null -> 1
                    else -> pa.compareTo(pb, ignoreCase = true)
                }
                if (cmp != 0) return cmp
            }
            return 0
        }
    }
}
