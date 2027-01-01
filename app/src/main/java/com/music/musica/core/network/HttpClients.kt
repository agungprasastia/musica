package com.music.musica.core.network

import android.os.SystemClock
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Monotonic milliseconds unaffected by wall-clock/NTP jumps.
 * Uses [SystemClock.elapsedRealtime] on Android (keeps counting through deep sleep) and falls back
 * to [System.nanoTime] in JVM unit tests where `elapsedRealtime()` returns default `0L`.
 */
internal fun monotonicNowMs(): Long {
    val elapsed = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
    return if (elapsed > 0L) elapsed else System.nanoTime() / 1_000_000L
}

object HttpClients {

    private data class OriginalRequestOrigin(val host: String, val port: Int)

    val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        isLenient = true
        encodeDefaults = true
    }

    fun isTrustedGoogleHost(host: String?): Boolean {
        val normalized = host?.trim()?.lowercase(Locale.ROOT) ?: return false
        return normalized == "youtube.com" ||
            normalized.endsWith(".youtube.com") ||
            normalized == "google.com" ||
            normalized.endsWith(".google.com") ||
            normalized == "googleapis.com" ||
            normalized.endsWith(".googleapis.com") ||
            normalized == "googlevideo.com" ||
            normalized.endsWith(".googlevideo.com")
    }

    internal fun shouldStripAuthHeaders(
        originHost: String?,
        url: HttpUrl,
        originPort: Int = 443,
    ): Boolean {
        if (!url.isHttps) return true
        if (originHost == null) return true
        if (originHost.equals(url.host, ignoreCase = true) && originPort == url.port) {
            return false
        }
        if (isTrustedGoogleHost(originHost) && isTrustedGoogleHost(url.host) && url.port == 443) {
            return false
        }
        return true
    }

    internal fun OkHttpClient.Builder.withCrossOriginAuthGuard(): OkHttpClient.Builder = this
        .addInterceptor { chain ->
            val req = chain.request()
            val tagged = if (req.tag(OriginalRequestOrigin::class.java) == null) {
                req.newBuilder()
                    .tag(OriginalRequestOrigin::class.java, OriginalRequestOrigin(req.url.host, req.url.port))
                    .build()
            } else {
                req
            }
            chain.proceed(tagged)
        }
        .addNetworkInterceptor { chain ->
            val req = chain.request()
            val origin = req.tag(OriginalRequestOrigin::class.java)
            if (shouldStripAuthHeaders(origin?.host, req.url, origin?.port ?: req.url.port)) {
                val sanitized = req.newBuilder()
                    .removeHeader("Cookie")
                    .removeHeader("Authorization")
                    .removeHeader("Proxy-Authorization")
                    .removeHeader("X-Goog-AuthUser")
                    .removeHeader("X-Goog-PageId")
                    .removeHeader("X-Goog-Visitor-Id")
                    .build()
                return@addNetworkInterceptor chain.proceed(sanitized)
            }
            chain.proceed(req)
        }

    val okHttp: OkHttpClient by lazy {
        val dispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 16
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .withCrossOriginAuthGuard()
            .build()
    }

    /** Dedicated HTTP pool for Coil artwork so fast-scrolling covers never starve playback or API calls. */
    val coilOkHttp: OkHttpClient by lazy {
        val dispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 16
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun createKtorClient(baseOkHttp: OkHttpClient = okHttp): HttpClient = HttpClient(OkHttp) {
        engine { preconfigured = baseOkHttp }
        // Required by InnerTubeX (serializes PlayerBody / NextBody via Ktor setBody + ContentNegotiation)
        install(ContentNegotiation) { json(json) }
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            requestTimeoutMillis = 30_000
            socketTimeoutMillis = 25_000
        }
        expectSuccess = false
    }

    val ktor: HttpClient by lazy { createKtorClient() }
}
