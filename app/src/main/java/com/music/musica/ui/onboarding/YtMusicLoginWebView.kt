package com.music.musica.ui.onboarding

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import com.music.musica.R
import com.music.musica.core.auth.SapisidHashSigner
import com.music.musica.core.network.HttpClients
import com.music.musica.ui.components.FrostedCircleButton
import com.music.musica.ui.theme.MusicaAccentRed
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

private const val YTM_ORIGIN = "https://music.youtube.com"
private const val YTM_SIGN_IN_URL =
    "https://accounts.google.com/ServiceLogin?service=youtube&ltmpl=music&prompt=select_account&continue=https%3A%2F%2Fmusic.youtube.com%2F"

private val ALLOWED_EXACT_OR_SUBDOMAIN_HOSTS = listOf(
    "youtube.com",
)

private val GOOGLE_SUPPORTED_DOMAIN_SUFFIXES = setOf(
    "com", "cat",
    "ad", "ae", "al", "am", "as", "at", "az", "ba", "be", "bf", "bg", "bi", "bj", "bs", "bt", "by",
    "ca", "cd", "cf", "cg", "ch", "ci", "cl", "cm", "cn", "cv", "cz", "de", "dj", "dk", "dm", "dz",
    "ee", "es", "fi", "fm", "fr", "ga", "ge", "gg", "gl", "gm", "gp", "gr", "gy", "hn", "hr", "ht",
    "hu", "ie", "im", "iq", "is", "it", "je", "jo", "kg", "ki", "kz", "la", "li", "lk", "lt", "lu",
    "lv", "md", "me", "mg", "mk", "ml", "mn", "ms", "mu", "mv", "mw", "ne", "nl", "no", "nr", "nu",
    "pl", "pn", "ps", "pt", "ro", "rs", "ru", "rw", "sc", "se", "sh", "si", "sk", "sm", "sn", "so",
    "sr", "st", "td", "tg", "tk", "tl", "tm", "tn", "to", "tt", "vg", "vu", "ws",
    "co.ao", "co.bw", "co.ck", "co.cr", "co.id", "co.il", "co.in", "co.jp", "co.ke", "co.kr",
    "co.ls", "co.ma", "co.mz", "co.nz", "co.th", "co.tz", "co.ug", "co.uk", "co.uz", "co.ve",
    "co.vi", "co.za", "co.zm", "co.zw",
    "com.af", "com.ag", "com.ai", "com.ar", "com.au", "com.bd", "com.bh", "com.bn", "com.bo",
    "com.br", "com.bz", "com.co", "com.cu", "com.cy", "com.do", "com.ec", "com.eg", "com.et",
    "com.fj", "com.gh", "com.gi", "com.gt", "com.hk", "com.jm", "com.kh", "com.kw", "com.lb",
    "com.ly", "com.mm", "com.mt", "com.mx", "com.my", "com.na", "com.ng", "com.ni", "com.np",
    "com.om", "com.pa", "com.pe", "com.pg", "com.ph", "com.pk", "com.pr", "com.py", "com.qa",
    "com.sa", "com.sb", "com.sg", "com.sl", "com.sv", "com.tj", "com.tr", "com.tw", "com.ua",
    "com.uy", "com.vc", "com.vn",
)

private fun isOfficialGoogleHost(host: String): Boolean {
    val suffix = when {
        host.startsWith("google.") -> host.removePrefix("google.")
        else -> {
            val idx = host.indexOf(".google.")
            if (idx <= 0) return false
            host.substring(idx + ".google.".length)
        }
    }
    return suffix in GOOGLE_SUPPORTED_DOMAIN_SUFFIXES
}

private const val YTCFG_PROBE_JS = """
(function () {
  try {
    if (!window.ytcfg || !window.ytcfg.get) return null;
    var get = function (key) {
      var value = window.ytcfg.get(key);
      return (value === undefined || value === null || value === '') ? null : String(value);
    };
    return {
      loggedIn: String(!!window.ytcfg.get('LOGGED_IN')),
      visitorData: get('VISITOR_DATA'),
      dataSyncId: get('DATASYNC_ID'),
      delegatedSessionId: get('DELEGATED_SESSION_ID'),
      authUser: get('SESSION_INDEX'),
      clientVersion: get('INNERTUBE_CLIENT_VERSION')
    };
  } catch (e) {
    return null;
  }
})()
"""

/**
 * Rich session payload lifted from the live YouTube Music page's `ytcfg` alongside the
 * authenticated WebView cookie jar. Passed to `onSessionCaptured` (Wave 2 hook) so callers can
 * persist Brand Channel identity (`delegatedSessionId` / `dataSyncId`) and `visitorData`.
 */
data class YtMusicCapturedSession(
    val cookie: String,
    val visitorData: String? = null,
    val dataSyncId: String? = null,
    val delegatedSessionId: String? = null,
    val authUser: String? = null,
    val clientVersion: String? = null,
)

internal data class YtCfgIdentity(
    val loggedIn: Boolean,
    val visitorData: String?,
    val dataSyncId: String?,
    val delegatedSessionId: String?,
    val authUser: String?,
    val clientVersion: String?,
)

/**
 * Restricts in-app sign-in WebView navigation strictly to HTTPS Google / YouTube / YouTube Music
 * authentication and account hosts.
 */
internal fun isAllowedLoginUrl(rawUrl: String?): Boolean {
    if (rawUrl.isNullOrBlank()) return false
    val url = rawUrl.trim().toHttpUrlOrNull() ?: return false
    if (!url.isHttps || url.port != 443) return false
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return false
    val host = url.host.trimEnd('.').lowercase(Locale.ROOT).takeIf { it.isNotEmpty() } ?: return false
    if (isOfficialGoogleHost(host)) return true
    return ALLOWED_EXACT_OR_SUBDOMAIN_HOSTS.any { allowed ->
        host == allowed || host.endsWith(".$allowed")
    }
}

/**
 * Parses the JSON object returned by `WebView.evaluateJavascript(YTCFG_PROBE_JS)`.
 */
internal fun parseYtCfgProbeJson(rawJsResult: String?): YtCfgIdentity? {
    val trimmed = rawJsResult?.trim().orEmpty()
    if (trimmed.isEmpty() || trimmed == "null" || trimmed == "undefined") return null
    val obj = runCatching {
        HttpClients.json.parseToJsonElement(trimmed) as? JsonObject
    }.getOrNull() ?: return null

    fun str(key: String): String? =
        (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    val loggedIn = str("loggedIn").equals("true", ignoreCase = true)
    return YtCfgIdentity(
        loggedIn = loggedIn,
        visitorData = str("visitorData"),
        dataSyncId = str("dataSyncId"),
        delegatedSessionId = str("delegatedSessionId"),
        authUser = str("authUser"),
        clientVersion = str("clientVersion"),
    )
}

internal fun clearGoogleWebSession(onComplete: (() -> Unit)? = null) {
    try {
        WebStorage.getInstance().deleteAllData()
    } catch (_: Throwable) {
        // Ignore if WebView storage is unavailable on minimal devices.
    }
    val callbackInvoked = AtomicBoolean(false)
    val finish = {
        if (callbackInvoked.compareAndSet(false, true)) {
            onComplete?.invoke()
        }
    }
    val started = runCatching {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies {
            try {
                cm.flush()
            } catch (_: Throwable) {
            }
            finish()
        }
    }.isSuccess
    if (!started) {
        finish()
    }
}

/**
 * In-app WebView sign-in flow for YouTube Music:
 * - Clears Google cookies synchronously before loading `accounts.google.com` so sign-in never races
 *   with stale cookies and auto-logs back into the previous account.
 * - Restricts navigation strictly to HTTPS Google / YouTube / YouTube Music allowlisted hosts.
 * - Waits for explicit confirmation once signed in on `music.youtube.com` so multi-channel / Brand
 *   Channel users can select the desired channel before capturing cookies and `ytcfg` identity.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YtMusicLoginWebView(
    onCookieCaptured: (String) -> Unit,
    onDismiss: () -> Unit,
    onSessionCaptured: ((YtMusicCapturedSession) -> Unit)? = null,
) {
    var captured by remember { mutableStateOf(false) }
    var readyToConfirm by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(true) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var loadFailed by remember { mutableStateOf(false) }
    var retryAttempt by remember { mutableIntStateOf(0) }
    val currentOnCookieCaptured by rememberUpdatedState(onCookieCaptured)
    val currentOnSessionCaptured by rememberUpdatedState(onSessionCaptured)
    val hostActivity = LocalActivity.current

    DisposableEffect(hostActivity) {
        val window = hostActivity?.window
        val hadFlagSecure = window != null &&
            (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            if (window != null && !hadFlagSecure) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    fun captureCurrentSession(view: WebView) {
        if (captured || view !== webViewRef) return
        val currentUrl = view.url?.trim()?.toHttpUrlOrNull()
        val onMusicOrigin = currentUrl != null &&
            currentUrl.isHttps &&
            currentUrl.port == 443 &&
            currentUrl.host.equals("music.youtube.com", ignoreCase = true)
        if (!onMusicOrigin) {
            readyToConfirm = false
            return
        }
        val cm = runCatching { CookieManager.getInstance() }.getOrNull() ?: return
        try {
            cm.flush()
        } catch (_: Throwable) {
        }
        val cookie = cm.getCookie(YTM_ORIGIN)
        if (cookie.isNullOrBlank() || SapisidHashSigner.extractSapisid(cookie) == null) {
            readyToConfirm = false
            return
        }
        view.evaluateJavascript(YTCFG_PROBE_JS) { raw ->
            if (captured || view !== webViewRef) return@evaluateJavascript
            val identity = parseYtCfgProbeJson(raw)
            if (identity == null || !identity.loggedIn) {
                readyToConfirm = false
                return@evaluateJavascript
            }
            captured = true
            val session = YtMusicCapturedSession(
                cookie = cookie,
                visitorData = identity.visitorData,
                dataSyncId = identity.dataSyncId,
                delegatedSessionId = identity.delegatedSessionId,
                authUser = identity.authUser,
                clientVersion = identity.clientVersion,
            )
            clearGoogleWebSession()
            val sessionCallback = currentOnSessionCaptured
            if (sessionCallback != null) {
                sessionCallback(session)
            } else {
                currentOnCookieCaptured(session.cookie)
            }
        }
    }

    BackHandler(enabled = canGoBack) {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            canGoBack = false
            onDismiss()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            clearGoogleWebSession()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FrostedCircleButton(
                icon = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.action_close),
                onClick = onDismiss,
            )
            Text(
                text = stringResource(R.string.auth_login_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (readyToConfirm && !captured) {
                Button(
                    onClick = { webViewRef?.let(::captureCurrentSession) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MusicaAccentRed,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    shape = RoundedCornerShape(percent = 50),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.onboarding_next),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            key(retryAttempt) {
            val attemptReleased = remember { AtomicBoolean(false) }
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    var createdWebView: WebView? = null
                    runCatching {
                        val cookieManager = CookieManager.getInstance()
                        cookieManager.setAcceptCookie(true)

                        WebView(ctx).apply {
                            createdWebView = this
                            webViewRef = this
                            cookieManager.setAcceptThirdPartyCookies(this, true)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    loadProgress = newProgress
                                    if (newProgress >= 100) isLoading = false
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean =
                                    !isAllowedLoginUrl(request?.url?.toString())

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    isLoading = true
                                    loadFailed = false
                                    readyToConfirm = false
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?,
                                ) {
                                    if (request?.isForMainFrame == true) {
                                        isLoading = false
                                        loadFailed = true
                                        readyToConfirm = false
                                    }
                                }

                                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                    canGoBack = view?.canGoBack() == true
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    isLoading = false
                                    canGoBack = view?.canGoBack() == true
                                    if (captured || url == null || view == null) return
                                    val uri = runCatching { url.toUri() }.getOrNull()
                                    val onMusicOrigin = uri != null &&
                                        uri.scheme.equals("https", ignoreCase = true) &&
                                        uri.host.equals("music.youtube.com", ignoreCase = true)
                                    if (!onMusicOrigin) {
                                        readyToConfirm = false
                                        return
                                    }
                                    // Reaching music.youtube.com enables confirmation only after ytcfg
                                    // reports LOGGED_IN and SAPISID is present, leaving Brand Channel
                                    // users free to switch accounts before confirming.
                                    val cookie = cookieManager.getCookie(YTM_ORIGIN)
                                    if (SapisidHashSigner.extractSapisid(cookie) == null || cookie.isNullOrBlank()) {
                                        readyToConfirm = false
                                        return
                                    }
                                    view.evaluateJavascript(YTCFG_PROBE_JS) { raw ->
                                        if (captured || attemptReleased.get()) return@evaluateJavascript
                                        val identity = parseYtCfgProbeJson(raw)
                                        readyToConfirm = identity?.loggedIn == true
                                    }
                                }
                            }

                            // Wait for cookie removal to finish before loading sign-in URL so stale
                            // cookies cannot silently auto-login the previous Google account.
                            clearGoogleWebSession {
                                post {
                                    if (!attemptReleased.get()) {
                                        clearCache(true)
                                        clearHistory()
                                        clearFormData()
                                        loadUrl(YTM_SIGN_IN_URL)
                                    }
                                }
                            }
                        }
                    }.getOrElse {
                        val partial = createdWebView
                        if (partial != null) {
                            if (webViewRef === partial) webViewRef = null
                            runCatching { partial.destroy() }
                        }
                        loadFailed = true
                        isLoading = false
                        View(ctx)
                    }
                },
                update = { view ->
                    view.visibility = if (loadFailed) View.INVISIBLE else View.VISIBLE
                },
                onRelease = { view ->
                    attemptReleased.set(true)
                    val webView = view as? WebView ?: return@AndroidView
                    if (webViewRef === webView) webViewRef = null
                    webView.stopLoading()
                    try {
                        webView.clearCache(true)
                        webView.clearHistory()
                        webView.clearFormData()
                    } catch (_: Throwable) {
                    }
                    webView.destroy()
                },
            )
            }

            if (isLoading && !loadFailed) {
                if (loadProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { loadProgress / 100f },
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .height(3.dp),
                        color = MusicaAccentRed,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        drawStopIndicator = {},
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .height(3.dp),
                        color = MusicaAccentRed,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    )
                }
            }

            if (loadFailed) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .padding(horizontal = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(R.string.auth_login_error),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Button(
                        onClick = {
                            loadFailed = false
                            isLoading = true
                            loadProgress = 0
                            val wv = webViewRef
                            if (wv != null) {
                                wv.loadUrl(YTM_SIGN_IN_URL)
                            } else {
                                retryAttempt++
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        shape = RoundedCornerShape(percent = 50),
                    ) {
                        Text(stringResource(R.string.action_retry))
                    }
                }
            }
        }
    }
}
