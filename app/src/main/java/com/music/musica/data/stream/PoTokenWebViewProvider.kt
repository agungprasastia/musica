package com.music.musica.data.stream

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.MainThread
import com.metrolist.innertubex.extraction.PoTokenResult
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.innertubex.extraction.TokenProviderCapabilities
import com.metrolist.innertubex.extraction.strategy.PoTokenProviderKind
import com.music.musica.core.network.HttpClients
import com.music.musica.core.network.monotonicNowMs
import com.music.musica.data.stream.potoken.BOTGUARD_PAGE_HTML
import com.music.musica.data.stream.potoken.BotGuardCodec
import com.music.musica.data.stream.potoken.BotGuardException
import com.music.musica.data.stream.potoken.UnusableWebViewException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal interface PoTokenMinter {
    val isExpired: Boolean
    val isDead: Boolean
    suspend fun mint(identifier: String): String
    fun close()
}

/**
 * Real BotGuard WebView PoToken provider for InnerTubeX web clients.
 *
 * Fetches the BotGuard challenge via YouTube's WAA endpoints (`Create` + `GenerateIT`),
 * executes the BotGuard interpreter inside a network-blocked offscreen WebView, caches
 * the reusable minter + session streaming token until expiration, and mints per-video
 * player tokens on demand. Automatically evicts the offscreen WebView after [idleTimeoutMs]
 * of inactivity (or on memory trim via [evictIfIdle]) to release ~45-55 MB of Chromium native
 * memory while transparently recreating it on the next [getPoToken] request. Safely degrades
 * to `null` if WebView is absent, crashes, or times out so playback still falls back smoothly.
 */
class PoTokenWebViewProvider internal constructor(
    private val minterFactory: suspend () -> PoTokenMinter,
    private val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
    idleScope: CoroutineScope? = null,
    private val clockMs: () -> Long = ::monotonicNowMs,
    private val outerTimeoutMs: Long = OUTER_TIMEOUT_MS,
) : TokenProvider {

    constructor(
        appContext: Context,
        httpClient: OkHttpClient = HttpClients.okHttp,
        idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
    ) : this(
        minterFactory = { BotGuardWebViewMinter.create(appContext, httpClient) },
        idleTimeoutMs = idleTimeoutMs,
        idleScope = null,
        clockMs = ::monotonicNowMs,
        outerTimeoutMs = OUTER_TIMEOUT_MS,
    )

    private val ownsIdleScope = idleScope == null
    private val evictionScope: CoroutineScope =
        idleScope ?: CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val mutex = Mutex()

    @Volatile
    private var webViewUnusable = false

    @Volatile
    private var closed = false

    @Volatile
    private var failureCooldownUntilMs: Long? = null

    private val sessionGeneration = AtomicLong(0L)
    private var minterGeneration: Long = -1L
    private var activeSessionId: String? = null
    private var sessionStreamingToken: String? = null
    private var minter: PoTokenMinter? = null
    private val inFlightRequests = AtomicInteger(0)
    private var idleEvictJob: Job? = null

    override val capabilities: TokenProviderCapabilities = TokenProviderCapabilities(
        providers = setOf(PoTokenProviderKind.WEB_BOTGUARD),
        usesWebView = true,
    )

    override suspend fun getPoToken(
        videoId: String,
        visitorData: String,
        cookie: String?,
    ): PoTokenResult? {
        if (closed || webViewUnusable || visitorData.isBlank()) return null
        val cooldownUntil = failureCooldownUntilMs
        if (cooldownUntil != null && clockMs() < cooldownUntil) return null

        val startedGen = sessionGeneration.get()
        val touchedMinter = AtomicReference<PoTokenMinter?>(null)
        inFlightRequests.incrementAndGet()
        return try {
            val result = withTimeoutOrNull(outerTimeoutMs) {
                mintTokenPair(
                    videoId = videoId,
                    sessionId = visitorData,
                    failedMinter = null,
                    requestGen = startedGen,
                    touchedMinter = touchedMinter,
                )
            }
            if (result == null) {
                Log.w(TAG, "PoToken mint timed out after ${outerTimeoutMs}ms; continuing without token")
                if (sessionGeneration.get() == startedGen) {
                    failureCooldownUntilMs = clockMs() + FAILURE_COOLDOWN_MS
                }
                val timedOut = touchedMinter.get()
                if (timedOut != null) {
                    withContext(NonCancellable) {
                        clearMinterOnTimeout(
                            timedOutMinter = timedOut,
                            startedGen = startedGen,
                        )
                    }
                }
            }
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnusableWebViewException) {
            Log.w(TAG, "WebView unavailable for BotGuard PoToken: ${e.message}")
            webViewUnusable = true
            withContext(NonCancellable) { clearMinter() }
            null
        } catch (e: Throwable) {
            Log.w(TAG, "PoToken generation failed (${e::class.simpleName}): ${e.message}")
            if (sessionGeneration.get() == startedGen) {
                failureCooldownUntilMs = clockMs() + FAILURE_COOLDOWN_MS
            }
            null
        } finally {
            val remaining = inFlightRequests.updateAndGet { (it - 1).coerceAtLeast(0) }
            if (remaining == 0) {
                withContext(NonCancellable) {
                    mutex.withLock {
                        val active = minter
                        if (inFlightRequests.get() == 0 && active != null) {
                            scheduleIdleEvictionLocked(active)
                        }
                    }
                }
            }
        }
    }

    /**
     * Immediately destroys the cached offscreen WebView if no token mint is currently in flight.
     * Safe to invoke from [android.app.Application.onTrimMemory].
     */
    fun evictIfIdle() {
        evictionScope.launch {
            mutex.withLock {
                if (inFlightRequests.get() == 0 && minter != null) {
                    Log.d(TAG, "Evicting idle BotGuard WebView on memory trim")
                    clearMinterLocked()
                }
            }
        }
    }

    /**
     * Clears cached session token & minter when account cookies/session change.
     * Increments [sessionGeneration] synchronously so any immediate subsequent [getPoToken]
     * call recreates for the new session and cannot be clobbered by the async cleanup.
     */
    fun resetForSessionChange() {
        val targetGen = sessionGeneration.incrementAndGet()
        failureCooldownUntilMs = null
        if (closed) return
        evictionScope.launch {
            mutex.withLock {
                if (minter != null && minterGeneration < targetGen) {
                    clearMinterLocked()
                }
            }
        }
    }

    override suspend fun close() {
        closed = true
        sessionGeneration.incrementAndGet()
        clearMinter()
        if (ownsIdleScope) {
            evictionScope.cancel()
        }
    }

    private suspend fun clearMinterOnTimeout(
        timedOutMinter: PoTokenMinter?,
        startedGen: Long,
    ) {
        mutex.withLock {
            val active = minter ?: return@withLock
            // Never stomp a minter created for a newer session.
            if (sessionGeneration.get() != startedGen || minterGeneration > startedGen) {
                return@withLock
            }
            // Only clear if the active minter is dead or is the exact instance this timed-out call used.
            if (active.isDead || (timedOutMinter != null && active === timedOutMinter)) {
                clearMinterLocked()
            }
        }
    }

    private suspend fun clearMinter(expected: PoTokenMinter? = null) {
        mutex.withLock {
            if (expected != null && minter != null && minter !== expected) {
                return@withLock
            }
            clearMinterLocked()
        }
    }

    private fun clearMinterLocked() {
        idleEvictJob?.cancel()
        idleEvictJob = null
        runCatching { minter?.close() }
        minter = null
        minterGeneration = -1L
        sessionStreamingToken = null
        activeSessionId = null
    }

    private fun scheduleIdleEvictionLocked(target: PoTokenMinter) {
        idleEvictJob?.cancel()
        idleEvictJob = null
        if (idleTimeoutMs <= 0L) return
        idleEvictJob = evictionScope.launch {
            delay(idleTimeoutMs)
            mutex.withLock {
                if (inFlightRequests.get() == 0 && minter === target) {
                    Log.d(TAG, "Evicting idle BotGuard WebView after ${idleTimeoutMs}ms")
                    clearMinterLocked()
                }
            }
        }
    }

    private suspend fun mintTokenPair(
        videoId: String,
        sessionId: String,
        failedMinter: PoTokenMinter?,
        requestGen: Long,
        touchedMinter: AtomicReference<PoTokenMinter?>,
    ): PoTokenResult {
        val (activeMinter, streamingPot, wasRecreated) = mutex.withLock {
            idleEvictJob?.cancel()
            idleEvictJob = null
            if (closed) {
                throw BotGuardException("PoTokenWebViewProvider is closed")
            }
            if (sessionGeneration.get() != requestGen) {
                throw BotGuardException("Session changed before BotGuard minter acquisition")
            }
            val current = minter
            val shouldRecreate = (failedMinter != null && current === failedMinter) ||
                current == null ||
                current.isExpired ||
                current.isDead ||
                activeSessionId != sessionId ||
                minterGeneration != requestGen

            if (shouldRecreate) {
                clearMinterLocked()

                val created = minterFactory()
                touchedMinter.set(created)
                val sessionToken = try {
                    created.mint(sessionId)
                } catch (t: Throwable) {
                    runCatching { created.close() }
                    throw t
                }
                if (closed || sessionGeneration.get() != requestGen) {
                    runCatching { created.close() }
                    throw BotGuardException("Session changed while creating BotGuard minter")
                }
                minter = created
                minterGeneration = requestGen
                sessionStreamingToken = sessionToken
                activeSessionId = sessionId
            } else {
                touchedMinter.set(current)
            }
            Triple(requireNotNull(minter), requireNotNull(sessionStreamingToken), shouldRecreate)
        }

        val contentToken = try {
            activeMinter.mint(videoId)
        } catch (t: Throwable) {
            if (wasRecreated || failedMinter != null || closed || sessionGeneration.get() != requestGen || t is CancellationException) {
                throw t
            }
            return mintTokenPair(
                videoId = videoId,
                sessionId = sessionId,
                failedMinter = activeMinter,
                requestGen = requestGen,
                touchedMinter = touchedMinter,
            )
        }

        return PoTokenResult(
            playerRequestToken = streamingPot,
            streamingDataToken = contentToken,
            visitorData = sessionId,
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    private class BotGuardWebViewMinter private constructor(
        context: Context,
        private val httpClient: OkHttpClient,
        private val initContinuation: Continuation<BotGuardWebViewMinter>,
    ) : PoTokenMinter {
        private val webView = WebView(context)
        private val scope = MainScope()
        private val initResumed = AtomicBoolean(false)
        private val harnessReadyHandled = AtomicBoolean(false)
        private val snapshotHandled = AtomicBoolean(false)
        private val pendingMints = ConcurrentHashMap<String, Continuation<String>>()
        private val requestCounter = AtomicLong()

        @Volatile
        private var closed = false

        @Volatile
        override var isDead: Boolean = false
            private set

        @Volatile
        private var expiresAtMs: Long = Long.MAX_VALUE

        override val isExpired: Boolean
            get() = monotonicNowMs() >= expiresAtMs

        private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
            failInitialization(throwable)
        }

        init {
            webView.settings.apply {
                javaScriptEnabled = true
                userAgentString = USER_AGENT
                blockNetworkLoads = true
                allowFileAccess = false
                allowContentAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
                domStorageEnabled = false
                @Suppress("DEPRECATION")
                databaseEnabled = false
                @Suppress("DEPRECATION")
                setGeolocationEnabled(false)
            }
            try {
                android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false)
            } catch (_: Throwable) {
                // Ignore if CookieManager is unavailable on minimal test/ROM WebViews.
            }
            webView.addJavascriptInterface(this, JS_BRIDGE)

            webView.webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                    val msg = consoleMessage.message().orEmpty()
                    if (msg.contains("Uncaught")) {
                        val detail = "\"$msg\" (${consoleMessage.lineNumber()})"
                        isDead = true
                        // Remote BotGuard JS / transient WebView update errors are transient;
                        // never permanently disable PoToken for the whole process on JS exceptions.
                        val err = BotGuardException("BotGuard JS error: $detail")
                        if (initResumed.get()) {
                            close()
                        } else {
                            failInitialization(err)
                        }
                        drainPendingMints(err)
                    }
                    return true
                }
            }

            webView.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: android.webkit.WebResourceRequest?,
                ): Boolean = true

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?,
                ): Boolean {
                    val crashed = runCatching { detail?.didCrash() }.getOrNull()
                    Log.w(TAG, "BotGuard WebView render process gone (crashed=$crashed)")
                    isDead = true
                    val err = BotGuardException("WebView render process gone (crashed=$crashed)")
                    failInitialization(err)
                    drainPendingMints(err)
                    return true
                }
            }
        }

        private fun start() {
            scope.launch(exceptionHandler) {
                val html = BOTGUARD_PAGE_HTML.replaceFirst(
                    "</script>",
                    "\n$JS_BRIDGE.onHarnessReady()</script>",
                )
                webView.loadDataWithBaseURL("https://www.youtube.com", html, "text/html", "utf-8", null)
            }
        }

        @JavascriptInterface
        fun onHarnessReady() {
            if (closed || isDead || !harnessReadyHandled.compareAndSet(false, true)) return
            postBotGuardRequest(
                url = "https://www.youtube.com/api/jnn/v1/Create",
                bodyJson = """["$REQUEST_KEY"]""",
            ) { responseBody ->
                val challengeJs = withContext(Dispatchers.Default) {
                    BotGuardCodec.parseChallengeData(responseBody)
                }
                if (closed || isDead) return@postBotGuardRequest
                webView.evaluateJavascript(
                    """try {
                        var challenge = $challengeJs;
                        runBotGuard(challenge).then(function (result) {
                            window.__musicaWebPoSignalOutput = result.webPoSignalOutput;
                            $JS_BRIDGE.onBotGuardSnapshot(result.botguardResponse);
                        }, function (error) {
                            $JS_BRIDGE.onInitError(String(error));
                        });
                    } catch (error) {
                        $JS_BRIDGE.onInitError(String(error));
                    }""",
                    null,
                )
            }
        }

        @JavascriptInterface
        fun onBotGuardSnapshot(botguardResponse: String) {
            if (closed || isDead || !snapshotHandled.compareAndSet(false, true)) return
            if (botguardResponse.isBlank() || botguardResponse.length > MAX_BOTGUARD_SNAPSHOT_CHARS) {
                failInitialization(BotGuardException("Invalid BotGuard snapshot size: ${botguardResponse.length}"))
                return
            }
            val encodedBody = HttpClients.json.encodeToString(listOf(REQUEST_KEY, botguardResponse))
            postBotGuardRequest(
                url = "https://www.youtube.com/api/jnn/v1/GenerateIT",
                bodyJson = encodedBody,
            ) { responseBody ->
                val (integrityTokenJs, ttlSec) = withContext(Dispatchers.Default) {
                    BotGuardCodec.parseIntegrityTokenData(responseBody)
                }
                val safeTtlSec = clampIntegrityTtlSec(ttlSec)
                expiresAtMs = monotonicNowMs() + safeTtlSec * 1_000L

                if (closed || isDead) return@postBotGuardRequest
                webView.evaluateJavascript(
                    """try {
                        var tokenBytes = $integrityTokenJs;
                        createPoTokenMinter(window.__musicaWebPoSignalOutput, tokenBytes).then(function () {
                            $JS_BRIDGE.onMinterReady();
                        }).catch(function (error) {
                            $JS_BRIDGE.onInitError(String(error));
                        });
                    } catch (error) {
                        $JS_BRIDGE.onInitError(String(error));
                    }""",
                    null,
                )
            }
        }

        @JavascriptInterface
        fun onMinterReady() {
            if (initResumed.compareAndSet(false, true)) {
                initContinuation.resume(this)
            }
        }

        @JavascriptInterface
        fun onInitError(error: String) {
            // Remote JS payload errors (including SyntaxError/ReferenceError) are transient;
            // only local WebView construction failure marks WebView permanently unusable.
            failInitialization(BotGuardException(error))
        }

        override suspend fun mint(identifier: String): String {
            if (isDead || closed) {
                throw BotGuardException("BotGuard WebView minter is closed or dead")
            }
            val requestId = "${identifier.hashCode()}_${requestCounter.incrementAndGet()}"
            val minted = withTimeoutOrNull(MINT_TIMEOUT_MS) {
                withContext(Dispatchers.Main) {
                    if (isDead || closed) {
                        throw BotGuardException("BotGuard WebView minter is closed or dead")
                    }
                    suspendCancellableCoroutine { cont ->
                        if (isDead || closed) {
                            cont.resumeWithException(BotGuardException("BotGuard WebView minter is closed or dead"))
                            return@suspendCancellableCoroutine
                        }
                        pendingMints[requestId] = cont
                        cont.invokeOnCancellation { pendingMints.remove(requestId) }
                        if (isDead || closed) {
                            pendingMints.remove(requestId)
                            if (cont.isActive) {
                                cont.resumeWithException(BotGuardException("BotGuard WebView minter is closed or dead"))
                            }
                            return@suspendCancellableCoroutine
                        }
                        val u8Arg = BotGuardCodec.stringToJsUint8Array(identifier)
                        webView.evaluateJavascript(
                            """(function () {
                                var reqId = "$requestId";
                                try {
                                    obtainPoToken($u8Arg).then(function (u8) {
                                        $JS_BRIDGE.onMintResult(reqId, u8.join(","));
                                    }).catch(function (error) {
                                        $JS_BRIDGE.onMintError(reqId, String(error));
                                    });
                                } catch (error) {
                                    $JS_BRIDGE.onMintError(reqId, String(error));
                                }
                            })();""",
                            null,
                        )
                    }
                }
            }
            if (minted == null) {
                isDead = true
                pendingMints.remove(requestId)
                throw BotGuardException("PoToken mint timed out after ${MINT_TIMEOUT_MS}ms")
            }
            return minted
        }

        @JavascriptInterface
        fun onMintResult(requestId: String, csvBytes: String) {
            val cont = pendingMints.remove(requestId) ?: return
            runCatching { BotGuardCodec.u8CsvToUrlSafeBase64(csvBytes) }
                .onSuccess { token -> runCatching { cont.resume(token) } }
                .onFailure { err -> runCatching { cont.resumeWithException(err) } }
        }

        @JavascriptInterface
        fun onMintError(requestId: String, error: String) {
            pendingMints.remove(requestId)?.let { cont ->
                runCatching { cont.resumeWithException(BotGuardException(error)) }
            }
        }

        private fun postBotGuardRequest(
            url: String,
            bodyJson: String,
            onSuccess: suspend (String) -> Unit,
        ) {
            scope.launch(exceptionHandler) {
                val request = Request.Builder()
                    .url(url)
                    .post(bodyJson.toRequestBody())
                    .headers(
                        mapOf(
                            "User-Agent" to USER_AGENT,
                            "Accept" to "application/json",
                            "Content-Type" to "application/json+protobuf",
                            "x-goog-api-key" to GOOGLE_API_KEY,
                            "x-user-agent" to "grpc-web-javascript/0.1",
                        ).toHeaders(),
                    )
                    .build()

                val callClient = httpClient.newBuilder()
                    .callTimeout(HTTP_CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
                    .build()
                val (code, payload) = suspendCancellableCoroutine<Pair<Int, String?>> { cont ->
                    val call = callClient.newCall(request)
                    cont.invokeOnCancellation { call.cancel() }
                    call.enqueue(
                        object : Callback {
                            override fun onFailure(call: Call, e: IOException) {
                                if (cont.isActive) cont.resumeWithException(e)
                            }

                            override fun onResponse(call: Call, response: Response) {
                                try {
                                    response.use { resp ->
                                        val bodyText = if (resp.code == 200) {
                                            readBoundedResponseText(resp.body.byteStream(), MAX_BOTGUARD_RESPONSE_BYTES)
                                        } else {
                                            null
                                        }
                                        val result = resp.code to bodyText
                                        if (cont.isActive) cont.resume(result)
                                    }
                                } catch (t: Throwable) {
                                    if (cont.isActive) cont.resumeWithException(t)
                                }
                            }
                        },
                    )
                }
                if (payload.isNullOrEmpty()) {
                    failInitialization(BotGuardException("BotGuard HTTP $code from $url"))
                } else {
                    onSuccess(payload)
                }
            }
        }

        private fun failInitialization(error: Throwable) {
            close()
            if (initResumed.compareAndSet(false, true)) {
                runCatching { initContinuation.resumeWithException(error) }
            }
        }

        private fun drainPendingMints(error: Throwable) {
            val snapshot = pendingMints.values.toList()
            pendingMints.clear()
            snapshot.forEach { cont -> runCatching { cont.resumeWithException(error) } }
        }

        override fun close() {
            if (closed) return
            closed = true
            isDead = true
            drainPendingMints(BotGuardException("BotGuard WebView minter closed"))
            scope.cancel()
            if (Looper.myLooper() == Looper.getMainLooper()) {
                destroyWebView()
            } else {
                Handler(Looper.getMainLooper()).post { destroyWebView() }
            }
        }

        @MainThread
        private fun destroyWebView() {
            drainPendingMints(BotGuardException("BotGuard WebView minter destroyed"))
            runCatching {
                webView.clearHistory()
                // Do NOT call webView.clearCache(true): it wipes the app-wide Chromium disk cache
                // shared with the login WebView on every idle eviction.
                webView.loadUrl("about:blank")
                webView.onPause()
                webView.removeAllViews()
                webView.destroy()
            }
        }

        companion object {
            private const val GOOGLE_API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
            private const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
            private const val JS_BRIDGE = "MusicaBotGuard"
            private const val EXPIRY_MARGIN_SEC = 600L
            private const val MIN_TTL_SEC = 60L
            private const val MAX_TTL_SEC = 86_400L
            private const val MAX_BOTGUARD_SNAPSHOT_CHARS = 64 * 1024
            private const val MAX_BOTGUARD_RESPONSE_BYTES = 2 * 1024 * 1024
            private const val INIT_TIMEOUT_MS = 10_000L

            internal fun clampIntegrityTtlSec(rawTtlSec: Long): Long {
                val adjusted = if (rawTtlSec <= Long.MIN_VALUE + EXPIRY_MARGIN_SEC) {
                    MIN_TTL_SEC
                } else {
                    rawTtlSec - EXPIRY_MARGIN_SEC
                }
                return adjusted.coerceIn(MIN_TTL_SEC, MAX_TTL_SEC)
            }

            private fun readBoundedResponseText(input: java.io.InputStream, maxBytes: Int): String? {
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8 * 1024)
                var total = 0
                input.use { stream ->
                    while (true) {
                        val read = stream.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > maxBytes) return null
                        out.write(buf, 0, read)
                    }
                }
                return out.toString(Charsets.UTF_8.name())
            }
            private const val MINT_TIMEOUT_MS = 5_000L
            private const val HTTP_CALL_TIMEOUT_SEC = 6L
            private const val USER_AGENT =
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

            suspend fun create(
                context: Context,
                httpClient: OkHttpClient,
            ): BotGuardWebViewMinter {
                var instance: BotGuardWebViewMinter? = null
                return try {
                    withTimeoutOrNull(INIT_TIMEOUT_MS) {
                        withContext(Dispatchers.Main) {
                            suspendCancellableCoroutine { cont ->
                                val minter = try {
                                    BotGuardWebViewMinter(context, httpClient, cont)
                                } catch (err: Throwable) {
                                    if (isWebViewUpdatingError(err)) {
                                        throw BotGuardException("WebView is currently being updated: ${err.message}", err)
                                    }
                                    throw UnusableWebViewException("WebView creation failed: ${err.message}")
                                }
                                instance = minter
                                minter.start()
                            }
                        }
                    } ?: throw BotGuardException("BotGuard WebView init timed out after ${INIT_TIMEOUT_MS}ms")
                } catch (e: Throwable) {
                    withContext(NonCancellable + Dispatchers.Main) {
                        instance?.initResumed?.set(true)
                        instance?.close()
                    }
                    throw e
                }
            }
        }
    }

    companion object {
        private const val TAG = "MusicaPoToken"
        private const val OUTER_TIMEOUT_MS = 15_000L
        private const val FAILURE_COOLDOWN_MS = 15_000L
        const val DEFAULT_IDLE_TIMEOUT_MS = 180_000L
        internal fun isWebViewUpdatingError(err: Throwable): Boolean =
            generateSequence(err) { it.cause }
                .take(12)
                .any { it.message?.contains("being updated", ignoreCase = true) == true }
    }
}
