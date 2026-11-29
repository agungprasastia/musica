package com.music.musica.core.network

import android.content.Context
import androidx.annotation.StringRes
import com.music.musica.R
import kotlinx.coroutines.TimeoutCancellationException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

internal enum class FriendlyErrorKind {
    NO_INTERNET,
    TIMEOUT,
    REJECTED,
    GENERIC,
}

internal fun classifyFriendlyError(error: Throwable): FriendlyErrorKind {
    var cur: Throwable? = error
    var depth = 0
    while (cur != null && depth < 5) {
        when (cur) {
            is UnknownHostException,
            is ConnectException,
            is NoRouteToHostException,
            -> return FriendlyErrorKind.NO_INTERNET
            is SocketTimeoutException,
            is TimeoutCancellationException,
            -> return FriendlyErrorKind.TIMEOUT
        }
        val msg = cur.message.orEmpty()
        if (msg.isNotBlank()) {
            when {
                msg.contains("resolve host", ignoreCase = true) ||
                    msg.contains("unable to resolve", ignoreCase = true) ||
                    msg.contains("failed to connect", ignoreCase = true) ||
                    msg.contains("network is unreachable", ignoreCase = true) ||
                    msg.contains("connection refused", ignoreCase = true) ||
                    msg.contains("connection reset", ignoreCase = true) ||
                    msg.contains("no internet", ignoreCase = true) -> return FriendlyErrorKind.NO_INTERNET
                msg.contains("timed out", ignoreCase = true) ||
                    msg.contains("timeout", ignoreCase = true) -> return FriendlyErrorKind.TIMEOUT
                HTTP_AUTH_ERROR_REGEX.containsMatchIn(msg) -> return FriendlyErrorKind.REJECTED
            }
        }
        cur = cur.cause
        depth++
    }
    return FriendlyErrorKind.GENERIC
}

@StringRes
internal fun FriendlyErrorKind.stringRes(): Int = when (this) {
    FriendlyErrorKind.NO_INTERNET -> R.string.error_no_internet
    FriendlyErrorKind.TIMEOUT -> R.string.error_connection_timeout
    FriendlyErrorKind.REJECTED -> R.string.error_request_rejected
    FriendlyErrorKind.GENERIC -> R.string.state_error_generic
}

fun Throwable.toFriendlyMessage(context: Context): String =
    context.getString(classifyFriendlyError(this).stringRes())

private val HTTP_AUTH_ERROR_REGEX = Regex("""\b(401|403)\b""")
