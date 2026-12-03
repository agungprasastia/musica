package com.music.musica.data

import coil3.intercept.Interceptor
import coil3.network.HttpException
import coil3.request.ErrorResult
import coil3.request.ImageResult
import com.music.musica.core.model.nextYouTubeThumbnailFallback
import java.util.Collections

/**
 * Global Coil 3 [Interceptor] that steps down missing high-resolution YouTube video thumbnails
 * (`maxresdefault` -> `sddefault` -> `hqdefault`) transparently in a single image request.
 *
 * URLs that YouTube explicitly rejects with HTTP 404 are remembered in a bounded LRU set so
 * recompositions and recycled list rows skip dead resolutions immediately. Transient network
 * errors fall back for that request without permanently poisoning the high-res URL.
 */
class YouTubeThumbnailFallback : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val initialRequest = chain.request
        val initialUrl = initialRequest.data as? String ?: return chain.proceed()
        return resolveUrlWithFallback(
            initialUrl = initialUrl,
            fetch = { url ->
                val req = if (url == initialRequest.data) {
                    initialRequest
                } else {
                    initialRequest.newBuilder().data(url).build()
                }
                chain.withRequest(req).proceed()
            },
            isError = { it is ErrorResult },
            httpErrorCode = { ((it as? ErrorResult)?.throwable as? HttpException)?.response?.code },
        )
    }

    companion object {
        private const val MAX_MISSING_ENTRIES = 512

        private val missingUrls: MutableSet<String> = Collections.synchronizedSet(
            Collections.newSetFromMap(
                object : LinkedHashMap<String, Boolean>(MAX_MISSING_ENTRIES, 0.75f, true) {
                    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
                        size > MAX_MISSING_ENTRIES
                },
            ),
        )

        internal suspend fun <T> resolveUrlWithFallback(
            initialUrl: String,
            fetch: suspend (String) -> T,
            isError: (T) -> Boolean,
            httpErrorCode: (T) -> Int?,
        ): T {
            var currentUrl = initialUrl
            if (nextYouTubeThumbnailFallback(currentUrl) == null) {
                return fetch(currentUrl)
            }

            // Skip URLs already known to 404/410 on YouTube's CDN.
            while (currentUrl in missingUrls) {
                val next = nextYouTubeThumbnailFallback(currentUrl) ?: break
                currentUrl = next
            }

            while (true) {
                val result = fetch(currentUrl)
                if (!isError(result)) return result
                val nextUrl = nextYouTubeThumbnailFallback(currentUrl) ?: return result
                val code = httpErrorCode(result)
                if (code == 404 || code == 410) {
                    rememberMissing(currentUrl)
                }
                currentUrl = nextUrl
            }
        }

        internal fun rememberMissing(url: String) {
            missingUrls.add(url)
        }

        internal fun isKnownMissing(url: String): Boolean = url in missingUrls

        fun clearKnownMissing() {
            missingUrls.clear()
        }
    }
}
