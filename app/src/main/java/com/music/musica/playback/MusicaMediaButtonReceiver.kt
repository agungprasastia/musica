package com.music.musica.playback

import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver
import com.music.musica.core.auth.KeystoreAuthStore
import java.io.File

/**
 * Guards cold-start `ACTION_MEDIA_BUTTON` foreground service launches so Android never throws
 * `ForegroundServiceDidNotStartInTimeException` when Musica has no resumable queue or has a
 * pending account transition cleanup.
 */
@OptIn(UnstableApi::class)
class MusicaMediaButtonReceiver : MediaButtonReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        try {
            super.onReceive(context, intent)
        } catch (_: RuntimeException) {
            // Defend exported receiver against malformed third-party Parcelable extras.
        }
    }

    override fun shouldStartForegroundService(context: Context, intent: Intent): Boolean {
        val superAllows = runCatching { super.shouldStartForegroundService(context, intent) }
            .getOrDefault(false)
        if (!superAllows) return false
        val appContext = context.applicationContext
        val lastPlayedFile = File(appContext.filesDir, LAST_PLAYED_FILE_NAME)
        val hasPendingAccountClear = !appContext
            .getSharedPreferences(KeystoreAuthStore.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KeystoreAuthStore.KEY_PENDING_ACCOUNT_CLEAR, null)
            .isNullOrBlank()
        return hasPlayableResumptionState(
            lastPlayedFile = lastPlayedFile,
            hasPendingAccountClear = hasPendingAccountClear,
        )
    }

    internal companion object {
        private const val LAST_PLAYED_FILE_NAME = "last_played.json"

        internal fun hasPlayableResumptionState(
            lastPlayedFile: File,
            hasPendingAccountClear: Boolean,
        ): Boolean = !hasPendingAccountClear && lastPlayedFile.isFile && lastPlayedFile.length() > 0L
    }
}
