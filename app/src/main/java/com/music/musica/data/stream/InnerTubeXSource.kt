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
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.models.YouTubeLocale
import com.music.musica.core.network.HttpClients
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Primary YouTube stream extractor backed by the open-source InnerTubeX library.
 */
class InnerTubeXSource(
    context: Context,
    private val cookieProvider: () -> String?,
    private val visitorDataProvider: () -> String?,
    private val languageProvider: () -> String = { "en" },
    private val regionProvider: () -> String = { "US" },
    tokenProvider: TokenProvider,
) : StreamSource {

    override val name: String = "InnerTubeX"

    private val prefs = context.getSharedPreferences("musica_itx_config", Context.MODE_PRIVATE)
    private val playerCacheDir = File(context.filesDir, "itx_players").apply { mkdirs() }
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

    private val excludedClients = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()
    private val lastProfileByVideo = ConcurrentHashMap<String, String>()

    fun prewarmAsync() {
        scope.launch {
            runCatching {
                cipherService.setPreprocessedPlayerCache(::readPlayerCache, ::writePlayerCache)
                syncContext()
                extractor.prewarm()
            }.onFailure { Log.w(TAG, "Prewarm skipped: ${it.message}") }
        }
    }

    override fun onStreamRefused(videoId: String, stream: ResolvedStream) {
        val profileId = lastProfileByVideo[videoId]
            ?: stream.sourceClient.removePrefix("InnerTubeX:").takeIf { it.isNotBlank() && it != stream.sourceClient }
            ?: return
        val now = System.currentTimeMillis()
        val perVideo = excludedClients.computeIfAbsent(videoId) { ConcurrentHashMap() }
        perVideo[profileId] = now + EXCLUDED_CLIENT_TTL_MS
        if (excludedClients.size > MAX_TRACKED_EXCLUSIONS) {
            excludedClients.entries.removeIf { entry ->
                entry.value.entries.removeIf { it.value <= now }
                entry.value.isEmpty()
            }
        }
        Log.w(TAG, "Excluding refused InnerTubeX client profile '$profileId' for $videoId")
    }

    private fun activeExcludedClients(videoId: String): Set<String> {
        val map = excludedClients[videoId] ?: return emptySet()
        val now = System.currentTimeMillis()
        map.entries.removeIf { it.value <= now }
        if (map.isEmpty()) {
            excludedClients.remove(videoId, map)
            return emptySet()
        }
        return map.keys.toSet()
    }

    override suspend fun resolve(videoId: String, maxKbps: Int): ResolvedStream? {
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
                excludedClients = activeExcludedClients(videoId),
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
        } catch (t: Throwable) {
            Log.w(TAG, "InnerTubeExtractor error for $videoId (${t::class.simpleName}): ${t.message}")
            return null
        } ?: return null

        if (stream.sabrBootstrap != null) {
            Log.w(TAG, "Skipping unsupported SABR stream from ${stream.profileId} for $videoId")
            return null
        }

        lastProfileByVideo[videoId] = stream.profileId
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
    private fun syncContext() {
        innerTube.cookie = cookieProvider()
        innerTube.visitorData = visitorDataProvider()
        innerTube.locale = YouTubeLocale(gl = regionProvider(), hl = languageProvider())
    }

    @Synchronized
    private fun readPlayerCache(key: String): String? =
        File(playerCacheDir, key).takeIf { it.isFile }?.readText()

    @Synchronized
    private fun writePlayerCache(key: String, value: String?) {
        val target = File(playerCacheDir, key)
        if (value == null) {
            target.delete()
            return
        }
        val tmp = File(playerCacheDir, "$key.tmp")
        tmp.writeText(value)
        tmp.renameTo(target)
        playerCacheDir.listFiles()
            ?.filter { !it.name.endsWith(".tmp") }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(3)
            ?.forEach { it.delete() }
    }

    internal sealed interface PlayabilityRotationOutcome<out T> {
        data class Playable<T>(val client: T) : PlayabilityRotationOutcome<T>
        data class Unplayable(val error: StreamError) : PlayabilityRotationOutcome<Nothing>
        data object CheckSkipped : PlayabilityRotationOutcome<Nothing>
    }

    companion object {
        private const val TAG = "MusicaITX"
        private const val DEFAULT_CONFIG_URL =
            "https://raw.githubusercontent.com/MetrolistGroup/innertubex/main/config/player-config.json"
        private const val EXCLUDED_CLIENT_TTL_MS = 10 * 60 * 1000L
        private const val MAX_TRACKED_EXCLUSIONS = 128

        internal val AGE_GATE_ROTATION_CLIENTS: List<YouTubeClient> = listOf(
            YouTubeClient.WEB_REMIX,
            YouTubeClient.ANDROID_MUSIC,
            YouTubeClient.WEB,
        )

        internal suspend fun <T> resolvePlayabilityWithRotation(
            clients: List<T>,
            checker: suspend (T) -> PlayabilityCheckResult?,
        ): PlayabilityRotationOutcome<T> {
            var lastRetriableError: StreamError? = null
            for (client in clients) {
                when (val result = checker(client)) {
                    null -> return if (lastRetriableError != null) {
                        PlayabilityRotationOutcome.Unplayable(lastRetriableError)
                    } else {
                        PlayabilityRotationOutcome.CheckSkipped
                    }
                    PlayabilityCheckResult.Playable -> return PlayabilityRotationOutcome.Playable(client)
                    is PlayabilityCheckResult.Unplayable -> {
                        val err = result.error
                        if (err is StreamError.AgeRestricted || !err.isPermanent) {
                            lastRetriableError = err
                            continue
                        }
                        return PlayabilityRotationOutcome.Unplayable(err)
                    }
                }
            }
            return if (lastRetriableError != null) {
                PlayabilityRotationOutcome.Unplayable(lastRetriableError)
            } else {
                PlayabilityRotationOutcome.CheckSkipped
            }
        }
    }
}
