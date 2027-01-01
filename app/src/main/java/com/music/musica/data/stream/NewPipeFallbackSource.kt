package com.music.musica.data.stream

import android.util.Log
import com.music.musica.core.network.HttpClients
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.AccountTerminatedException
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ContentNotSupportedException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.exceptions.UnsupportedContentInCountryException
import org.schabi.newpipe.extractor.exceptions.YoutubeMusicPremiumContentException
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Fallback YouTube stream source using NewPipeExtractor.
 * Supported on Android 8+ (API 26+) via the vendored API-1-safe
 * `org.schabi.newpipe.extractor.utils.Utils` URL encoding/decoding patch.
 *
 * Uses an isolated short-keepalive OkHttp connection pool with HTTP/2 pings so stale sockets
 * from other app endpoints cannot stall extraction, retries transient watch-page / bot-check
 * failures up to 3 times outside [extractionGate], and dresses resolved URLs with matching
 * client headers (including `VISIONOS` and browser `Origin`/`Referer`).
 */
class NewPipeFallbackSource(
    okHttp: OkHttpClient = HttpClients.okHttp,
) : StreamSource {

    override val name: String = "NewPipe"

    private val newPipeHttp: OkHttpClient = okHttp.newBuilder()
        .connectionPool(ConnectionPool(4, POOL_KEEPALIVE_SEC, TimeUnit.SECONDS))
        .pingInterval(PING_INTERVAL_SEC, TimeUnit.SECONDS)
        .callTimeout(CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var cachedSignatureTimestamp: Int? = null

    /**
     * Returns YouTube's live `signatureTimestamp` required by `WEB_REMIX /player` so
     * authenticated playback-tracking requests return `playbackTracking` URLs instead of
     * HTTP 200 `UNPLAYABLE`.
     */
    suspend fun signatureTimestamp(videoId: String): Int? {
        cachedSignatureTimestamp?.let { return it }
        return withContext(Dispatchers.IO) {
            withCancellableExtractionGate {
                cachedSignatureTimestamp?.let { return@withCancellableExtractionGate it }
                ensureInitialized(newPipeHttp)
                try {
                    YoutubeJavaScriptPlayerManager.getSignatureTimestamp(videoId)
                        .also { cachedSignatureTimestamp = it }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    null
                }
            }
        }
    }

    override suspend fun resolve(videoId: String, maxKbps: Int): ResolvedStream? {
        var lastTransient: Exception? = null
        repeat(EXTRACTION_ATTEMPTS) { attempt ->
            if (attempt > 0) {
                delay(EXTRACTION_RETRY_MS * attempt)
            }
            try {
                return extractOnce(videoId, maxKbps)
            } catch (ce: CancellationException) {
                throw ce
            } catch (le: LinkageError) {
                throw IOException("NewPipeExtractor cannot run on this device: ${le.message}", le)
            } catch (se: StreamException) {
                if (se.streamError.isPermanent) {
                    throw se
                }
                Log.w(TAG, "NewPipe attempt ${attempt + 1}/$EXTRACTION_ATTEMPTS failed for $videoId: ${se.message}")
                lastTransient = se
            } catch (e: Exception) {
                val mapped = mapExtractorException(e)
                if (mapped != null && mapped.streamError.isPermanent) {
                    throw mapped
                }
                Log.w(TAG, "NewPipe attempt ${attempt + 1}/$EXTRACTION_ATTEMPTS failed for $videoId: ${e.message}")
                lastTransient = mapped ?: e
            }
        }
        lastTransient?.let { throw it }
        return null
    }

    private suspend fun extractOnce(videoId: String, maxKbps: Int): ResolvedStream? = withContext(Dispatchers.IO) {
        withCancellableExtractionGate {
            ensureInitialized(newPipeHttp)

            val url = "https://www.youtube.com/watch?v=$videoId"
            val extractor = ServiceList.YouTube.getStreamExtractor(url)
            try {
                extractor.fetchPage()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (activeExtractionCancelled.get()) {
                    throw CancellationException("NewPipe extraction cancelled", e)
                }
                throw mapExtractorException(e) ?: e
            }

            val streams = extractor.audioStreams
                .filter {
                    it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP &&
                        it.content.isNotBlank() &&
                        it.averageBitrate > 0
                }

            val best = streams
                .filter { it.averageBitrate <= maxKbps }
                .maxByOrNull { it.averageBitrate }
                ?: streams.minByOrNull { it.averageBitrate }
                ?: return@withCancellableExtractionGate null

            ResolvedStream(
                videoId = videoId,
                url = best.content,
                mimeType = best.format?.mimeType ?: "audio/mp4",
                codecs = best.codec.orEmpty(),
                bitrateKbps = best.averageBitrate.coerceAtLeast(64),
                sourceClient = "NewPipeFallback",
                headers = headersForStreamUrl(best.content),
            )
        }
    }

    private suspend inline fun <T> withCancellableExtractionGate(
        crossinline block: () -> T,
    ): T = extractionGate.withLock {
        activeExtractionCancelled.set(false)
        activeExtractionCall.set(null)
        val job = currentCoroutineContext()[Job]
        val handle = job?.invokeOnCompletion { cause ->
            if (cause != null) {
                activeExtractionCancelled.set(true)
                activeExtractionCall.getAndSet(null)?.cancel()
            }
        }
        try {
            block()
        } finally {
            handle?.dispose()
            activeExtractionCancelled.set(false)
            activeExtractionCall.set(null)
        }
    }

    internal class MusicaNewPipeDownloader(
        private val client: OkHttpClient,
    ) : Downloader() {
        override fun execute(request: Request): Response {
            if (activeExtractionCancelled.get()) {
                throw InterruptedIOException("NewPipe extraction cancelled")
            }
            if ("/youtubei/v1/next" in request.url()) {
                return Response(200, "OK", emptyMap(), EMPTY_NEXT_JSON, request.url())
            }
            val method = request.httpMethod().uppercase(Locale.ROOT)
            val body = when (method) {
                "POST", "PUT", "PATCH" -> (request.dataToSend() ?: ByteArray(0)).toRequestBody()
                else -> null
            }
            val builder = okhttp3.Request.Builder()
                .url(request.url())
                .method(method, body)
            var hasUserAgent = false
            request.headers().forEach { (key, values) ->
                if (key.equals("User-Agent", ignoreCase = true) && values.isNotEmpty()) {
                    hasUserAgent = true
                }
                when {
                    values.size > 1 -> {
                        builder.removeHeader(key)
                        values.forEach { value -> builder.addHeader(key, value) }
                    }
                    values.size == 1 -> builder.header(key, values[0])
                }
            }
            if (!hasUserAgent) {
                builder.header("User-Agent", WEB_USER_AGENT)
            }
            val call = client.newCall(builder.build())
            activeExtractionCall.set(call)
            if (activeExtractionCancelled.get()) {
                activeExtractionCall.compareAndSet(call, null)
                call.cancel()
                throw InterruptedIOException("NewPipe extraction cancelled")
            }
            try {
                call.execute().use { resp ->
                    if (resp.code == 429) {
                        throw ReCaptchaException("reCaptcha Challenge requested", request.url())
                    }
                    return Response(
                        resp.code,
                        resp.message,
                        resp.headers.toMultimap(),
                        resp.body.string(),
                        resp.request.url.toString(),
                    )
                }
            } finally {
                activeExtractionCall.compareAndSet(call, null)
            }
        }
    }

    companion object {
        private const val TAG = "MusicaNewPipe"
        private val extractionGate = Mutex()
        private val activeExtractionCall = AtomicReference<Call?>(null)
        private val activeExtractionCancelled = AtomicBoolean(false)

        @Volatile
        private var initialized = false

        private const val POOL_KEEPALIVE_SEC = 30L
        private const val PING_INTERVAL_SEC = 5L
        private const val CALL_TIMEOUT_SEC = 5L
        private const val EXTRACTION_ATTEMPTS = 3
        private const val EXTRACTION_RETRY_MS = 1_000L

        private const val MUSIC_ORIGIN = "https://music.youtube.com"
        private const val YOUTUBE_ORIGIN = "https://www.youtube.com"

        private const val WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
        private const val IOS_USER_AGENT =
            "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
        private const val IOS_RECENT_VERSION = "21.29.1"
        private const val IOS_RECENT_USER_AGENT =
            "com.google.ios.youtube/21.29.1 (iPhone16,2; U; CPU iOS 18_5 like Mac OS X;)"
        private const val ANDROID_VR_USER_AGENT =
            "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
        private const val ANDROID_VR_LEGACY_VERSION = "1.43.32"
        private const val ANDROID_VR_LEGACY_USER_AGENT =
            "com.google.android.apps.youtube.vr.oculus/1.43.32 (Linux; U; Android 12; en_US; Quest 3; Build/SQ3A.220605.009.A1; Cronet/107.0.5284.2)"
        private const val ANDROID_USER_AGENT =
            "com.google.android.youtube/21.26.364 (Linux; U; Android 15; en_US; Pixel 9 Pro; Build/AP4A.250205.002; Cronet/132.0.6834.79) gzip"
        private const val ANDROID_MUSIC_USER_AGENT =
            "com.google.android.apps.youtube.music/8.39.42 (Linux; U; Android 15; en_US; Pixel 9 Pro; Build/AP4A.250205.002) gzip"
        private const val TV_USER_AGENT =
            "Mozilla/5.0(SMART-TV; Linux; Tizen 4.0.0.2) AppleWebkit/605.1.15 (KHTML, like Gecko) SamsungBrowser/9.2 TV Safari/605.1.15"
        private const val VISIONOS_FALLBACK_USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15"

        private const val EMPTY_NEXT_JSON =
            """{"responseContext":{},"contents":{},"currentVideoEndpoint":{},"trackingParams":""}"""
        private val CLIENT_QUERY_REGEX = Regex("""(?:^|[?&])c=([^&]+)""")
        private val CVER_QUERY_REGEX = Regex("""(?:^|[?&])cver=([^&]+)""")

        /**
         * Maps NewPipe exceptions into typed [StreamException]s.
         * Bot-check and captcha challenges are explicitly treated as transient (`isPermanent = false`)
         * so they retry cleanly and never poison the permanent unplayable negative cache.
         */
        internal fun mapExtractorException(e: Exception): StreamException? = when (e) {
            is StreamException -> e
            is AgeRestrictedContentException -> StreamException(StreamError.AgeRestricted(e.message), cause = e)
            is GeographicRestrictionException -> StreamException(StreamError.GeoBlocked(e.message), cause = e)
            is UnsupportedContentInCountryException -> StreamException(StreamError.GeoBlocked(e.message), cause = e)
            is PaidContentException -> StreamException(StreamError.LoginRequired(e.message), cause = e)
            is YoutubeMusicPremiumContentException -> StreamException(StreamError.LoginRequired(e.message), cause = e)
            is PrivateContentException -> StreamException(StreamError.NotFound(e.message), cause = e)
            is AccountTerminatedException -> StreamException(StreamError.NotFound(e.message), cause = e)
            is SignInConfirmNotBotException -> StreamException(
                StreamError.Expired(e.message ?: "Bot check challenge"),
                cause = e,
            )
            is ReCaptchaException -> StreamException(
                StreamError.Expired(e.message ?: "Captcha challenge"),
                cause = e,
            )
            is ContentNotAvailableException -> {
                val lower = e.message.orEmpty().lowercase(Locale.ROOT)
                val error = if (
                    "not available on this app" in lower ||
                    "latest version of youtube" in lower ||
                    "confirm you're not a bot" in lower ||
                    "confirm you’re not a bot" in lower
                ) {
                    StreamError.Expired(e.message)
                } else {
                    StreamError.NotFound(e.message)
                }
                StreamException(error, cause = e)
            }
            is ContentNotSupportedException -> StreamException(StreamError.NotFound(e.message), cause = e)
            is IOException -> StreamException(StreamError.Network(e.message), cause = e)
            else -> null
        }

        internal fun headersForStreamUrl(url: String): Map<String, String> {
            val parsed = url.toHttpUrlOrNull()
            val clientTag = (parsed?.queryParameter("c") ?: CLIENT_QUERY_REGEX.find(url)?.groupValues?.getOrNull(1))
                ?.uppercase(Locale.ROOT)
            val cver = parsed?.queryParameter("cver") ?: CVER_QUERY_REGEX.find(url)?.groupValues?.getOrNull(1)

            return when {
                clientTag == null -> mapOf("User-Agent" to IOS_USER_AGENT)
                clientTag.startsWith("IOS") -> mapOf(
                    "User-Agent" to if (cver == IOS_RECENT_VERSION) IOS_RECENT_USER_AGENT else IOS_USER_AGENT,
                )
                clientTag == "ANDROID_VR" -> mapOf(
                    "User-Agent" to if (cver == ANDROID_VR_LEGACY_VERSION) ANDROID_VR_LEGACY_USER_AGENT else ANDROID_VR_USER_AGENT,
                )
                clientTag == "ANDROID_MUSIC" -> mapOf("User-Agent" to ANDROID_MUSIC_USER_AGENT)
                clientTag.startsWith("ANDROID") -> mapOf("User-Agent" to ANDROID_USER_AGENT)
                clientTag.startsWith("TVHTML5") -> browserHeaders(TV_USER_AGENT, YOUTUBE_ORIGIN)
                clientTag == "WEB_REMIX" -> browserHeaders(WEB_USER_AGENT, MUSIC_ORIGIN)
                clientTag.startsWith("WEB") || clientTag == "MWEB" -> browserHeaders(WEB_USER_AGENT, YOUTUBE_ORIGIN)
                clientTag == "VISIONOS" -> mapOf("User-Agent" to resolveVisionOsUserAgent())
                else -> mapOf("User-Agent" to IOS_USER_AGENT)
            }
        }

        private fun browserHeaders(userAgent: String, origin: String): Map<String, String> = mapOf(
            "User-Agent" to userAgent,
            "Origin" to origin,
            "Referer" to "$origin/",
        )

        private fun resolveVisionOsUserAgent(): String = runCatching {
            val loc = runCatching { NewPipe.getPreferredLocalization() }.getOrNull() ?: Localization.DEFAULT
            YoutubeParsingHelper.getVisionOsUserAgent(loc)
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: VISIONOS_FALLBACK_USER_AGENT

        @Synchronized
        private fun ensureInitialized(okHttp: OkHttpClient) {
            if (!initialized) {
                NewPipe.init(MusicaNewPipeDownloader(okHttp))
                initialized = true
            }
        }
    }
}
