package com.music.musica.data.stream

import android.content.Context
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import com.music.musica.R
import kotlinx.coroutines.TimeoutCancellationException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Typed stream resolution and playback availability error.
 * Permanent errors are never retried; all except [LoginRequired] may be
 * auto-skipped past within the auto-skip budget.
 */
sealed class StreamError(
    val isPermanent: Boolean,
    val reason: String? = null,
) {
    class AgeRestricted(reason: String? = null) : StreamError(isPermanent = true, reason = reason)
    class LoginRequired(reason: String? = null) : StreamError(isPermanent = true, reason = reason)
    class GeoBlocked(reason: String? = null) : StreamError(isPermanent = true, reason = reason)
    class NotFound(reason: String? = null) : StreamError(isPermanent = true, reason = reason)
    class Expired(reason: String? = null) : StreamError(isPermanent = false, reason = reason)
    class Network(reason: String? = null) : StreamError(isPermanent = false, reason = reason)

    @StringRes
    fun stringRes(): Int = when (this) {
        is AgeRestricted -> R.string.stream_error_age_restricted
        is LoginRequired -> R.string.stream_error_login_required
        is GeoBlocked -> R.string.stream_error_geo_blocked
        is NotFound -> R.string.stream_error_not_found
        is Expired -> R.string.stream_error_expired
        is Network -> R.string.stream_error_network
    }

    fun toUserMessage(context: Context): String = context.getString(stringRes())
}

class StreamException(
    val streamError: StreamError,
    message: String = streamError.reason ?: streamError::class.simpleName.orEmpty(),
    cause: Throwable? = null,
) : IOException(message, cause)

object PlayabilityStatusParser {

    fun findStreamError(error: Throwable?): StreamError? {
        var cur = error
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur is StreamException) return cur.streamError
            cur = cur.cause
            depth++
        }
        return classifyGenericThrowable(error)
    }

    private val EXPIRED_HTTP_CODE_REGEX = Regex("""\b(403|410)\b""")

    @OptIn(UnstableApi::class)
    private fun classifyGenericThrowable(error: Throwable?): StreamError? {
        var cur = error
        var depth = 0
        while (cur != null && depth < 8) {
            when (cur) {
                is HttpDataSource.InvalidResponseCodeException -> {
                    if (cur.responseCode == 403 || cur.responseCode == 410) {
                        return StreamError.Expired("HTTP ${cur.responseCode}")
                    }
                    if (cur.responseCode in 500..599 || cur.responseCode == 429) {
                        return StreamError.Network("HTTP ${cur.responseCode}")
                    }
                }
                is UnknownHostException,
                is ConnectException,
                is NoRouteToHostException,
                is SocketTimeoutException,
                is TimeoutCancellationException,
                -> return StreamError.Network(cur.message)
            }
            val msg = cur.message.orEmpty()
            if (EXPIRED_HTTP_CODE_REGEX.containsMatchIn(msg) || msg.contains("expired", ignoreCase = true)) {
                return StreamError.Expired(msg)
            }
            if (msg.contains("resolve host", ignoreCase = true) ||
                msg.contains("failed to connect", ignoreCase = true) ||
                msg.contains("timed out", ignoreCase = true) ||
                msg.contains("network is unreachable", ignoreCase = true)
            ) {
                return StreamError.Network(msg)
            }
            cur = cur.cause
            depth++
        }
        return null
    }
}
