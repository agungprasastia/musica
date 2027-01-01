package com.music.musica.data.stream

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.StreamResolveException
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import com.metrolist.innertubex.extraction.generateClientPlaybackNonce
import com.metrolist.innertubex.models.YouTubeLocale
import com.music.musica.core.network.HttpClients
import com.music.musica.core.network.monotonicNowMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks InnerTubeX-minted URLs and per-video excluded client profiles using a monotonic clock.
 * Ensures a refusal for a fallback or stale URL never poisons an unrelated InnerTubeX profile.
 */
internal class MintedClientTracker(
    private val clockMs: () -> Long = ::monotonicNowMs,
    private val excludedTtlMs: Long = EXCLUDED_CLIENT_TTL_MS,
    private val maxTracked: Int = MAX_TRACKED_EXCLUSIONS,
    private val maxMintedUrls: Int = MAX_MINTED_URLS,
) {
    private data class MintedStream(val videoId: String, val profileId: String)

    private val excludedClients = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()
    private val mintedByUrlLock = Any()
    private val mintedByUrl = object : LinkedHashMap<String, MintedStream>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MintedStream>?): Boolean =
            size > maxMintedUrls
    }

    fun recordMinted(url: String, videoId: String, profileId: String) {
        if (url.isBlank() || profileId.isBlank()) return
        synchronized(mintedByUrlLock) {
            mintedByUrl[url] = MintedStream(videoId = videoId, profileId = profileId)
        }
    }

    /**
     * Records a server refusal for [url] only if it was actually minted by InnerTubeX for [videoId].
     * @return the excluded `profileId`, or `null` if [url] did not come from InnerTubeX for [videoId].
     */
    fun onRefused(videoId: String, url: String): String? {
        val minted = synchronized(mintedByUrlLock) {
            val existing = mintedByUrl[url] ?: return null
            if (existing.videoId != videoId) return null
            mintedByUrl.remove(url)
            existing
        }
        val now = clockMs()
        excludedClients.compute(videoId) { _, existing ->
            val map = existing ?: ConcurrentHashMap()
            map[minted.profileId] = now + excludedTtlMs
            map
        }
        if (excludedClients.size > maxTracked) {
            for (key in excludedClients.keys.toList()) {
                excludedClients.computeIfPresent(key) { _, map ->
                    map.entries.removeIf { it.value <= now }
                    if (map.isEmpty()) null else map
                }
            }
            if (excludedClients.size > maxTracked) {
                val eldestKey = excludedClients.entries
                    .asSequence()
                    .filter { it.key != videoId }
                    .minByOrNull { entry -> entry.value.values.maxOrNull() ?: Long.MIN_VALUE }
                    ?.key
                if (eldestKey != null) {
                    excludedClients.remove(eldestKey)
                }
            }
        }
        return minted.profileId
    }

    fun activeExcludedClients(videoId: String): Set<String> {
        val now = clockMs()
        var active: Set<String> = emptySet()
        excludedClients.computeIfPresent(videoId) { _, map ->
            map.entries.removeIf { it.value <= now }
            if (map.isEmpty()) {
                null
            } else {
                active = map.keys.toSet()
                map
            }
        }
        return active
    }

    fun clear() {
        excludedClients.clear()
        synchronized(mintedByUrlLock) {
            mintedByUrl.clear()
        }
    }

    companion object {
        const val EXCLUDED_CLIENT_TTL_MS = 10 * 60 * 1000L
        const val MAX_TRACKED_EXCLUSIONS = 128
        const val MAX_MINTED_URLS = 256
    }
}

/**
 * Primary YouTube stream extractor backed by the open-source InnerTubeX library.
 */
class InnerTubeXSource(
    context: Context,
    private val cookieProvider: () -> String?,
    private val visitorDataProvider: () -> String?,
    private val authUserProvider: () -> String? = { null },
    private val dataSyncIdProvider: () -> String? = { null },
    private val languageProvider: () -> String = { "en" },
    private val regionProvider: () -> String = { "US" },
    tokenProvider: TokenProvider,
    private val onSessionReset: () -> Unit = {},
) : StreamSource {

    override val name: String = "InnerTubeX"
    override val maxResolveAttempts: Int = 3

    private val prefs = context.getSharedPreferences("musica_itx_config", Context.MODE_PRIVATE)
    private val playerCacheDir = resolveNoBackupPlayerCacheDir(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val logger = InnerTubeLogger { event ->
        Log.d(TAG, "${event.tag}: ${event.message}")
    }

    private val configRepository = object : PlayerConfigRepository {
        override val enabled: Boolean = true
        override val sourceUrl: String = DEFAULT_CONFIG_URL
        override val defaultSourceUrl: String = DEFAULT_CONFIG_URL
        override var cachedJson: String
            get() = prefs.getString("json", "").orEmpty()
            set(value) { prefs.edit { putString("json", value) } }
        override var cachedAtMs: Long
            get() = prefs.getLong("cached_at", 0L)
            set(value) { prefs.edit { putLong("cached_at", value) } }
        override var cachedSourceUrl: String
            get() = prefs.getString("source_url", "").orEmpty()
            set(value) { prefs.edit { putString("source_url", value) } }
        override var cachedEtag: String
            get() = prefs.getString("etag", "").orEmpty()
            set(value) { prefs.edit { putString("etag", value) } }
    }

    private val innerTube = InnerTube(HttpClients.ktor, logger = logger)
    private val remoteStore = RemotePlayerConfigStore(HttpClients.ktor, configRepository, logger)
    private val cipherService = YouTubeCipherService(HttpClients.ktor, remoteStore, logger)
    private val extractor = InnerTubeExtractor(
        configParser = YtConfigParserImpl(HttpClients.ktor, innerTube, remoteStore, logger),
        cipherService = cipherService,
        innerTube = innerTube,
        tokenProvider = tokenProvider,
        logger = logger,
    )

    private val clientTracker = MintedClientTracker()
    private var lastSyncedCookie: String? = null
    private var lastSyncedAuthUser: String = "0"
    private var lastSyncedDataSyncId: String? = null

    private val playerCacheInitJob = scope.launch {
        runCatching {
            cipherService.setPreprocessedPlayerCache(::readPlayerCache, ::writePlayerCache)
        }
    }

    override fun onSessionChanged() {
        clientTracker.clear()
        clearInnerTubeSession()
        onSessionReset()
    }

    override fun onStreamRefused(videoId: String, stream: ResolvedStream) {
        val profileId = clientTracker.onRefused(videoId = videoId, url = stream.url) ?: return
        scope.launch {
            try {
                cipherService.refreshAfterStreamRejection()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Cipher refresh after rejection failed: ${e.message}")
            }
        }
        Log.w(TAG, "Excluding refused InnerTubeX client profile '$profileId' for $videoId")
    }

    override suspend fun resolve(videoId: String, maxKbps: Int): ResolvedStream? {
        playerCacheInitJob.join()
        syncContext()
        val quality = when {
            maxKbps <= 80 -> AudioQuality.LOW
            maxKbps >= 256 -> AudioQuality.HIGH
            else -> AudioQuality.AUTO
        }
        val hints = ContentHints()
            .withStreamCapabilities(allowHls = false, allowSabr = false, allowBoundedRange = true)

        val stream = try {
            extractor.extract(
                videoId = videoId,
                hints = hints,
                excludedClients = clientTracker.activeExcludedClients(videoId),
                audioQuality = quality,
                clientPlaybackNonce = generateClientPlaybackNonce(),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (sre: StreamResolveException) {
            Log.w(TAG, "InnerTubeExtractor failed for $videoId (reason=${sre.reason}): ${sre.message}")
            if (sre.reason == StreamResolveException.Reason.NETWORK) {
                throw StreamException(StreamError.Network(sre.message), cause = sre)
            }
            // Fall through to NewPipeFallbackSource instead of short-circuiting on client-catalog refusal.
            return null
        } catch (le: LinkageError) {
            Log.w(TAG, "InnerTubeExtractor linkage error for $videoId: ${le.message}")
            throw IOException("InnerTubeExtractor linkage failure", le)
        } catch (e: Exception) {
            Log.w(TAG, "InnerTubeExtractor error for $videoId (${e::class.simpleName}): ${e.message}")
            return null
        } ?: return null

        if (stream.sabrBootstrap != null) {
            Log.w(TAG, "Skipping unsupported SABR stream from ${stream.profileId} for $videoId")
            return null
        }

        clientTracker.recordMinted(url = stream.audioUrl, videoId = videoId, profileId = stream.profileId)
        return ResolvedStream(
            videoId = videoId,
            url = stream.audioUrl,
            mimeType = stream.mimeType ?: "audio/webm",
            codecs = stream.codecs ?: "opus",
            bitrateKbps = ((stream.bitrate ?: 128_000) / 1000).coerceAtLeast(32),
            loudnessDb = stream.loudnessDb,
            sourceClient = "InnerTubeX:${stream.clientName}",
            headers = stream.headers,
        )
    }

    @Synchronized
    private fun clearInnerTubeSession() {
        lastSyncedCookie = null
        lastSyncedAuthUser = "0"
        lastSyncedDataSyncId = null
        innerTube.cookie = null
        innerTube.visitorData = null
        innerTube.authUser = "0"
        innerTube.dataSyncId = null
    }

    @Synchronized
    private fun syncContext() {
        val cookie = cookieProvider()?.takeIf { it.isNotBlank() }
        val visitorData = visitorDataProvider()?.takeIf { it.isNotBlank() }
        val authUser = if (cookie != null) {
            authUserProvider()?.takeIf { it.isNotBlank() } ?: "0"
        } else {
            "0"
        }
        val dataSyncId = if (cookie != null) {
            dataSyncIdProvider()?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        if (cookie != lastSyncedCookie || authUser != lastSyncedAuthUser || dataSyncId != lastSyncedDataSyncId) {
            clientTracker.clear()
            lastSyncedCookie = cookie
            lastSyncedAuthUser = authUser
            lastSyncedDataSyncId = dataSyncId
        }
        innerTube.cookie = cookie
        // Explicitly sync null/defaults when absent so stale account/Brand Channel context is cleared cleanly.
        innerTube.visitorData = visitorData
        innerTube.authUser = authUser
        innerTube.dataSyncId = dataSyncId
        innerTube.locale = YouTubeLocale(gl = regionProvider(), hl = languageProvider())
    }

    @Synchronized
    private fun readPlayerCache(key: String): String? =
        readSafePlayerCacheFile(playerCacheDir, key)

    @Synchronized
    private fun writePlayerCache(key: String, value: String?) {
        writeSafePlayerCacheFile(playerCacheDir, key, value)
    }

    companion object {
        private const val TAG = "MusicaITX"
        internal const val MAX_PLAYER_CACHE_BYTES = 5 * 1024 * 1024

        internal fun safePlayerCacheFileName(key: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(key.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(Locale.ROOT, it) } + ".js"
        }

        internal fun resolveSafePlayerCacheFile(cacheDir: File, key: String): File? {
            if (key.isBlank()) return null
            val canonicalDir = runCatching { cacheDir.canonicalFile }.getOrNull() ?: return null
            val candidate = File(canonicalDir, safePlayerCacheFileName(key))
            val canonicalTarget = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
            return candidate.takeIf { canonicalTarget.parentFile == canonicalDir }
        }

        internal fun readSafePlayerCacheFile(
            cacheDir: File,
            key: String,
            maxBytes: Int = MAX_PLAYER_CACHE_BYTES,
        ): String? {
            val target = resolveSafePlayerCacheFile(cacheDir, key) ?: return null
            if (!target.isFile || target.length() > maxBytes.toLong()) return null
            return runCatching { target.readText(Charsets.UTF_8) }.getOrNull()
        }

        internal fun writeSafePlayerCacheFile(
            cacheDir: File,
            key: String,
            value: String?,
            maxBytes: Int = MAX_PLAYER_CACHE_BYTES,
            maxEntries: Int = 3,
        ) {
            val target = resolveSafePlayerCacheFile(cacheDir, key) ?: return
            if (value == null) {
                target.delete()
                return
            }
            val bytes = value.toByteArray(Charsets.UTF_8)
            if (bytes.size > maxBytes) return
            cacheDir.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            try {
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(target)) {
                    try {
                        tmp.copyTo(target, overwrite = true)
                    } catch (_: IOException) {
                        target.delete()
                    } finally {
                        tmp.delete()
                    }
                }
            } catch (_: IOException) {
                tmp.delete()
            }
            cacheDir.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(".tmp") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(maxEntries)
                ?.forEach { it.delete() }
        }

        /**
         * Faraday remote cipher registry URL matching `innertubex-android:v0.7.0`
         * (`RemotePlayerConfigStore` + `GitHubPlayerConfigClient` require `https://`,
         * `MetrolistGroup/faraday` host/path allowlist, and `/player_configs.json` suffix).
         */
        internal const val DEFAULT_CONFIG_URL =
            "https://cdn.jsdelivr.net/gh/MetrolistGroup/faraday@main/registry/player_configs.json"

        private fun resolveNoBackupPlayerCacheDir(context: Context): File {
            val target = File(context.noBackupFilesDir, "itx_players").apply { mkdirs() }
            val legacy = File(context.filesDir, "itx_players")
            if (legacy.isDirectory && legacy.absolutePath != target.absolutePath) {
                runCatching {
                    legacy.listFiles()?.forEach { file ->
                        val dest = File(target, file.name)
                        if (file.isFile && !dest.exists()) {
                            if (!file.renameTo(dest)) {
                                file.copyTo(dest, overwrite = true)
                                file.delete()
                            }
                        }
                    }
                    legacy.deleteRecursively()
                }
            }
            return target
        }
    }
}
