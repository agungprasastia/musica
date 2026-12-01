package com.music.musica.data.stream

import com.music.musica.core.network.HttpClients
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.exceptions.UnsupportedContentInCountryException
import org.schabi.newpipe.extractor.exceptions.YoutubeMusicPremiumContentException
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import java.io.IOException

/**
 * Fallback YouTube stream source using NewPipeExtractor.
 * Supported on Android 8+ (API 26+) via the vendored API-1-safe
 * `org.schabi.newpipe.extractor.utils.Utils` URL encoding/decoding patch.
 */
class NewPipeFallbackSource(
    private val okHttp: OkHttpClient = HttpClients.okHttp,
) : StreamSource {

    override val name: String = "NewPipe"

    override suspend fun resolve(videoId: String, maxKbps: Int): ResolvedStream? = withContext(Dispatchers.IO) {
        ensureInitialized(okHttp)

        val url = "https://www.youtube.com/watch?v=$videoId"
        val extractor = ServiceList.YouTube.getStreamExtractor(url)
        try {
            extractor.fetchPage()
        } catch (e: AgeRestrictedContentException) {
            throw StreamException(StreamError.AgeRestricted(e.message), cause = e)
        } catch (e: GeographicRestrictionException) {
            throw StreamException(StreamError.GeoBlocked(e.message), cause = e)
        } catch (e: UnsupportedContentInCountryException) {
            throw StreamException(StreamError.GeoBlocked(e.message), cause = e)
        } catch (e: SignInConfirmNotBotException) {
            throw StreamException(StreamError.LoginRequired(e.message), cause = e)
        } catch (e: PaidContentException) {
            throw StreamException(StreamError.LoginRequired(e.message), cause = e)
        } catch (e: YoutubeMusicPremiumContentException) {
            throw StreamException(StreamError.LoginRequired(e.message), cause = e)
        } catch (e: PrivateContentException) {
            throw StreamException(StreamError.NotFound(e.message), cause = e)
        } catch (e: AccountTerminatedException) {
            throw StreamException(StreamError.NotFound(e.message), cause = e)
        } catch (e: ContentNotAvailableException) {
            val lower = e.message.orEmpty().lowercase()
            val error = if ("not available on this app" in lower || "latest version of youtube" in lower) {
                StreamError.Expired(e.message)
            } else {
                StreamError.NotFound(e.message)
            }
            throw StreamException(error, cause = e)
        } catch (e: ContentNotSupportedException) {
            throw StreamException(StreamError.NotFound(e.message), cause = e)
        } catch (e: IOException) {
            throw StreamException(StreamError.Network(e.message), cause = e)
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
            ?: return@withContext null

        ResolvedStream(
            videoId = videoId,
            url = best.content,
            mimeType = best.format?.mimeType ?: "audio/mp4",
            codecs = best.codec.orEmpty(),
            bitrateKbps = best.averageBitrate.coerceAtLeast(64),
            sourceClient = "NewPipeFallback",
        )
    }

    private class MusicaNewPipeDownloader(
        private val client: OkHttpClient,
    ) : Downloader() {
        override fun execute(request: Request): Response {
            if ("/youtubei/v1/next" in request.url()) {
                return Response(200, "OK", emptyMap(), EMPTY_NEXT_JSON, request.url())
            }
            val method = request.httpMethod().uppercase()
            val body = when (method) {
                "POST", "PUT", "PATCH" -> (request.dataToSend() ?: ByteArray(0)).toRequestBody()
                else -> null
            }
            val builder = okhttp3.Request.Builder()
                .url(request.url())
                .method(method, body)
                .header("User-Agent", USER_AGENT)
            request.headers().forEach { (key, values) ->
                if (key.equals("User-Agent", ignoreCase = true)) {
                    values.firstOrNull()?.let { builder.header("User-Agent", it) }
                } else {
                    values.forEach { value -> builder.addHeader(key, value) }
                }
            }
            client.newCall(builder.build()).execute().use { resp ->
                return Response(
                    resp.code,
                    resp.message,
                    resp.headers.toMultimap(),
                    resp.body.string(),
                    resp.request.url.toString(),
                )
            }
        }
    }

    companion object {
        @Volatile
        private var initialized = false
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val EMPTY_NEXT_JSON =
            """{"responseContext":{},"contents":{},"currentVideoEndpoint":{},"trackingParams":""}"""

        @Synchronized
        private fun ensureInitialized(okHttp: OkHttpClient) {
            if (!initialized) {
                NewPipe.init(MusicaNewPipeDownloader(okHttp))
                initialized = true
            }
        }
    }
}
