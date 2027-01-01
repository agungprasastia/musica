package com.music.musica.playback

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Coordinates external requests (from the media notification, ColorOS Live Alerts,
 * Xiaomi HyperIsland, or Samsung Now Bar) to open the full Now Playing sheet.
 *
 * Because [com.music.musica.MainActivity] uses `singleTask`, launch intents arrive via
 * `onCreate` on cold start and `onNewIntent` while alive. Stripping [EXTRA_OPEN_PLAYER]
 * on consume prevents theme/locale/configuration recreations from re-opening the sheet.
 */
object PlayerDeepLink {

    const val EXTRA_OPEN_PLAYER = "com.music.musica.extra.OPEN_PLAYER"

    private val _pending = MutableStateFlow(false)
    val pending: StateFlow<Boolean> = _pending.asStateFlow()

    fun consume(intent: Intent?): Boolean {
        if (intent == null) return false
        val requested = runCatching { intent.getBooleanExtra(EXTRA_OPEN_PLAYER, false) }
            .getOrDefault(false)
        return consumeFlag(
            requested = requested,
            clearExtra = {
                try {
                    intent.removeExtra(EXTRA_OPEN_PLAYER)
                } catch (_: RuntimeException) {
                    // Malformed third-party Parcelable extras must never crash exported MainActivity.
                }
            },
        )
    }

    internal fun consumeFlag(requested: Boolean, clearExtra: () -> Unit): Boolean {
        if (!requested) return false
        clearExtra()
        _pending.value = true
        return true
    }

    fun handled() {
        _pending.value = false
    }
}
