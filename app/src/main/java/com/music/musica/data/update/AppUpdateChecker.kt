package com.music.musica.data.update

import android.content.Context
import android.content.Intent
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
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.Locale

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
 * SHA-256 verification, and hands verified packages to Android's system package installer.
 */
class AppUpdateChecker(
    private val okHttp: OkHttpClient = HttpClients.okHttp,
    private val latestReleaseUrl: String = DEFAULT_LATEST_RELEASE_URL,
) {

    private val _availableUpdate = MutableStateFlow<UpdateInfo?>(null)
    val availableUpdate: StateFlow<UpdateInfo?> = _availableUpdate.asStateFlow()

    private val _downloadState = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val downloadState: StateFlow<UpdateDownloadState> = _downloadState.asStateFlow()

    @Volatile
    private var downloadCancelled: Boolean = false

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
            okHttp.newCall(request).execute().use { response ->
                if (response.code == 404) {
                    _availableUpdate.value = null
                    return@withContext UpdateCheckResult.UpToDate
                }
                if (!response.isSuccessful) {
                    return@withContext UpdateCheckResult.Failed(
                        IllegalStateException("HTTP ${response.code}").toFriendlyMessage(context),
                    )
                }
                val body = response.body.string()
                val info = parseLatestRelease(
                    body = body,
                    currentVersion = currentVersion,
                    supportedAbis = Build.SUPPORTED_ABIS.toList(),
                )
                if (info != null) {
                    val prev = _availableUpdate.value
                    _availableUpdate.value = info
                    if (prev?.version != info.version && _downloadState.value !is UpdateDownloadState.Downloading) {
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
        val url = info.apkUrl?.takeIf { it.isNotBlank() } ?: run {
            _downloadState.value = UpdateDownloadState.Failed(
                resolveMessage(UpdateFailureReason.MISSING_APK_URL),
            )
            return@withContext null
        }

        downloadCancelled = false
        val updatesDir = File(cacheDir, CACHE_SUBDIR).apply { mkdirs() }
        val safeVersion = info.version.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val partFile = File(updatesDir, "musica-v$safeVersion.apk.part")
        val finalFile = File(updatesDir, "musica-v$safeVersion.apk")

        try {
            // Fail closed: require a valid 64-char SHA-256 checksum before downloading or installing.
            val expectedSha256 = resolveExpectedSha256(info)
                ?.trim()
                ?.takeIf { HEX_64_REGEX.matches(it) }
                ?.lowercase(Locale.ROOT)
            if (expectedSha256 == null) {
                partFile.delete()
                finalFile.delete()
                _downloadState.value = UpdateDownloadState.Failed(
                    resolveMessage(UpdateFailureReason.CHECKSUM_UNAVAILABLE),
                )
                return@withContext null
            }

            _downloadState.value = UpdateDownloadState.Downloading(0f, 0L, info.apkSize ?: -1L)

            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "Musica/${BuildConfig.VERSION_NAME}")
                .build()

            okHttp.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    _downloadState.value = UpdateDownloadState.Failed(
                        formatError(IllegalStateException("HTTP ${response.code}")),
                    )
                    return@withContext null
                }
                val body = response.body
                val totalBytes = body.contentLength().takeIf { it > 0L } ?: (info.apkSize ?: -1L)
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                var lastReportedMs = 0L

                partFile.outputStream().buffered().use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            if (downloadCancelled) {
                                partFile.delete()
                                _downloadState.value = UpdateDownloadState.Idle
                                return@withContext null
                            }
                            val read = input.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloaded += read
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

                if (downloadCancelled) {
                    partFile.delete()
                    _downloadState.value = UpdateDownloadState.Idle
                    return@withContext null
                }

                _downloadState.value = UpdateDownloadState.Verifying
                val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
                    partFile.delete()
                    finalFile.delete()
                    _downloadState.value = UpdateDownloadState.Failed(
                        resolveMessage(UpdateFailureReason.CHECKSUM_MISMATCH),
                    )
                    return@withContext null
                }

                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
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
            if (downloadCancelled) {
                _downloadState.value = UpdateDownloadState.Idle
            } else {
                _downloadState.value = UpdateDownloadState.Failed(formatError(e))
            }
            null
        }
    }

    private fun resolveExpectedSha256(info: UpdateInfo): String? {
        info.apkSha256
            ?.trim()
            ?.removePrefix("sha256:")
            ?.takeIf { HEX_64_REGEX.matches(it) }
            ?.lowercase(Locale.ROOT)
            ?.let { return it }
        val checksumsUrl = info.checksumsUrl?.takeIf { it.isNotBlank() } ?: return null
        val assetName = info.apkName?.takeIf { it.isNotBlank() } ?: return null
        return runCatching {
            val req = Request.Builder()
                .url(checksumsUrl)
                .header("User-Agent", "Musica/${BuildConfig.VERSION_NAME}")
                .build()
            okHttp.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@use null
                parseChecksumForAsset(res.body.string(), assetName)
            }
        }.getOrNull()
    }

    fun cancelDownload() {
        downloadCancelled = true
    }

    fun resetDownloadState() {
        downloadCancelled = false
        _downloadState.value = UpdateDownloadState.Idle
    }

    fun installApk(
        context: Context,
        file: File,
        expectedSha256: String? = (downloadState.value as? UpdateDownloadState.Ready)
            ?.takeIf { it.file == file }
            ?.sha256,
    ): InstallLaunchResult {
        if (!verifyApkForInstall(file, expectedSha256)) return InstallLaunchResult.FAILED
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

    suspend fun clearStaleCache(context: Context) = withContext(Dispatchers.IO) {
        runCatching {
            File(context.cacheDir, CACHE_SUBDIR).listFiles()?.forEach { it.delete() }
        }
    }

    companion object {
        const val DEFAULT_LATEST_RELEASE_URL =
            "https://api.github.com/repos/agungprasastia/musica/releases/latest"
        private const val CACHE_SUBDIR = "updates"
        private val HEX_64_REGEX = Regex("^[0-9a-fA-F]{64}$")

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

            val latestVersion = rawTag.removePrefix("v").removePrefix("V")
            if (!isNewerVersion(latestVersion, currentVersion)) return null

            val assets = root["assets"]?.let { runCatching { it.jsonArray }.getOrNull() }
            val apkAsset = assets?.let { selectReleaseApkAsset(it, supportedAbis) }
            val checksumsUrl = assets?.firstNotNullOfOrNull { el ->
                val obj = runCatching { el.jsonObject }.getOrNull() ?: return@firstNotNullOfOrNull null
                val name = obj["name"]?.jsonPrimitive?.contentOrNull?.lowercase(Locale.ROOT) ?: return@firstNotNullOfOrNull null
                if (name == "checksums.txt" || name == "sha256sums.txt") {
                    obj["browser_download_url"]?.jsonPrimitive?.contentOrNull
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
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                if (!name.endsWith(".apk", ignoreCase = true)) return@mapNotNull null
                val url = obj["browser_download_url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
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
                .ifEmpty { parsed }

            val knownAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
            for (abi in supportedAbis) {
                val abiMatch = scoped.firstOrNull { it.name.contains(abi, ignoreCase = true) }
                if (abiMatch != null) return abiMatch
            }
            val universal = scoped.firstOrNull { asset ->
                knownAbis.none { abi -> asset.name.contains(abi, ignoreCase = true) }
            }
            return universal ?: scoped.first()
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
                digest.digest().joinToString("") { "%02x".format(it) }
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
