package com.music.musica.data.stream

import android.content.Context
import androidx.annotation.StringRes
import com.music.musica.R
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Typed stream resolution and playback availability error.
 * Permanent errors must not consume retry or auto-skip budget.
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

sealed interface PlayabilityCheckResult {
    data object Playable : PlayabilityCheckResult
    data class Unplayable(val error: StreamError) : PlayabilityCheckResult
}

object PlayabilityStatusParser {

    fun parse(root: JsonObject): PlayabilityCheckResult {
        val statusObj = root["playabilityStatus"]?.let { runCatching { it.jsonObject }.getOrNull() }
            ?: return PlayabilityCheckResult.Playable

        val status = statusObj["status"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase().orEmpty()
        if (status.isEmpty() || status == "OK") return PlayabilityCheckResult.Playable

        val reason = extractReasonText(statusObj)
        val lower = reason.lowercase()

        val error: StreamError = when (status) {
            "AGE_CHECK_REQUIRED",
            "CONTENT_CHECK_REQUIRED",
            "AGE_VERIFICATION_REQUIRED",
            -> StreamError.AgeRestricted(reason.ifBlank { status })

            "LOGIN_REQUIRED" -> when {
                isAgeReason(lower) -> StreamError.AgeRestricted(reason.ifBlank { status })
                isPrivateOrMissingReason(lower) -> StreamError.NotFound(reason.ifBlank { status })
                else -> StreamError.LoginRequired(reason.ifBlank { status })
            }

            "UNPLAYABLE",
            "ERROR",
            -> when {
                isGeoReason(lower) -> StreamError.GeoBlocked(reason.ifBlank { status })
                isAgeReason(lower) -> StreamError.AgeRestricted(reason.ifBlank { status })
                isLoginOrPremiumReason(lower) -> StreamError.LoginRequired(reason.ifBlank { status })
                isClientRestrictionReason(lower) -> StreamError.Expired(reason.ifBlank { status })
                else -> StreamError.NotFound(reason.ifBlank { status })
            }

            "LIVE_STREAM_OFFLINE" -> StreamError.NotFound(reason.ifBlank { status })

            else -> StreamError.NotFound(reason.ifBlank { status })
        }
        return PlayabilityCheckResult.Unplayable(error)
    }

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

    private fun classifyGenericThrowable(error: Throwable?): StreamError? {
        var cur = error
        var depth = 0
        while (cur != null && depth < 8) {
            when (cur) {
                is UnknownHostException,
                is ConnectException,
                is NoRouteToHostException,
                is SocketTimeoutException,
                is TimeoutCancellationException,
                -> return StreamError.Network(cur.message)
            }
            val msg = cur.message.orEmpty()
            if (msg.contains("403") || msg.contains("410") || msg.contains("expired", ignoreCase = true)) {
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

    private fun extractReasonText(statusObj: JsonObject): String {
        val direct = statusObj["reason"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val errorRenderer = statusObj["errorScreen"]
            ?.let { runCatching { it.jsonObject }.getOrNull() }
            ?.get("playerErrorMessageRenderer")
            ?.let { runCatching { it.jsonObject }.getOrNull() }

        val rendererReason = extractRunsOrSimpleText(errorRenderer?.get("reason"))
        val rendererSubreason = extractRunsOrSimpleText(errorRenderer?.get("subreason"))
        return listOf(direct, rendererReason, rendererSubreason)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" ")
    }

    private fun extractRunsOrSimpleText(element: kotlinx.serialization.json.JsonElement?): String {
        val obj = element?.let { runCatching { it.jsonObject }.getOrNull() } ?: return ""
        obj["simpleText"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        val runs: JsonArray = obj["runs"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: return ""
        return runs.mapNotNull { run ->
            runCatching { run.jsonObject["text"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        }.joinToString("").trim()
    }

    private fun isAgeReason(lower: String): Boolean =
        "confirm your age" in lower ||
            "age-restricted" in lower ||
            "age restricted" in lower ||
            "inappropriate for some users" in lower ||
            "verify your age" in lower

    private fun isGeoReason(lower: String): Boolean =
        "not available in your country" in lower ||
            "in your country" in lower ||
            "in your region" in lower ||
            "geographic" in lower ||
            "uploader has not made this video available" in lower ||
            "blocked it in your country" in lower

    private fun isLoginOrPremiumReason(lower: String): Boolean =
        "sign in" in lower ||
            "members-only" in lower ||
            "members only" in lower ||
            "music premium" in lower ||
            "membership" in lower ||
            "confirm you're not a bot" in lower

    private fun isPrivateOrMissingReason(lower: String): Boolean =
        "this is a private video" in lower ||
            "video is private" in lower ||
            "video is unavailable" in lower

    private fun isClientRestrictionReason(lower: String): Boolean =
        "not available on this app" in lower ||
            "latest version of youtube" in lower ||
            "watch on youtube" in lower ||
            "update your app" in lower ||
            "content isn't available" in lower ||
            "content is not available" in lower
}
