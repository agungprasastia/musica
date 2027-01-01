package com.music.musica.playback

import com.music.musica.core.model.Song
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

data class LatestHistorySession(
    val rowId: Long,
    val videoId: String,
    val playedAtMs: Long,
    val listenedDurationMs: Long,
)

/**
 * Coordinates live playback-history persistence so every played track appears in Listening History
 * immediately when playback starts, while its `listenedDurationMs` is updated in-place as playback
 * progresses (no duplicate rows on pause/resume, app-restart resume, or rapid re-taps, and no lost
 * plays when only one song is played).
 */
class PlayHistorySessionTracker(
    private val onInsertSession: suspend (song: Song, playedAtMs: Long, initialListenedMs: Long) -> Long,
    private val onUpdateDuration: suspend (rowId: Long, listenedMs: Long) -> Unit,
    private val onFindLatestSession: suspend () -> LatestHistorySession? = { null },
    private val onRefreshSession: suspend (rowId: Long, playedAtMs: Long, listenedMs: Long) -> Unit = { rowId, _, listenedMs ->
        onUpdateDuration(rowId, listenedMs)
    },
) {
    private data class ActiveRow(
        val rowId: Long,
        val baseListenedMs: Long,
    )

    private val mutex = Mutex()
    private val nextTokenCounter = AtomicLong(1L)
    private val activeRows = LinkedHashMap<Long, ActiveRow>()

    /** Allocates a process-wide unique session token so warm service restarts never collide. */
    fun nextSessionToken(): Long = nextTokenCounter.getAndIncrement()

    suspend fun onSessionStarted(
        sessionToken: Long,
        song: Song,
        playedAtMs: Long = System.currentTimeMillis(),
        resumeExisting: Boolean = false,
    ): Long = mutex.withLock {
        activeRows[sessionToken]?.let { return@withLock it.rowId }

        val latest = onFindLatestSession()
        val canReuseLatest = latest != null &&
            latest.rowId > 0L &&
            latest.videoId == song.videoId && (
                resumeExisting ||
                    latest.listenedDurationMs < SHORT_STUB_THRESHOLD_MS ||
                    (playedAtMs - latest.playedAtMs) in 0L..DUPLICATE_SESSION_WINDOW_MS
            )

        if (canReuseLatest) {
            val baseMs = latest.listenedDurationMs.coerceAtLeast(0L)
            onRefreshSession(latest.rowId, playedAtMs, baseMs)
            activeRows[sessionToken] = ActiveRow(rowId = latest.rowId, baseListenedMs = baseMs)
            return@withLock latest.rowId
        }

        val rowId = onInsertSession(song, playedAtMs, 0L)
        if (rowId > 0L) {
            activeRows[sessionToken] = ActiveRow(rowId = rowId, baseListenedMs = 0L)
        }
        rowId
    }

    suspend fun onSessionProgress(
        sessionToken: Long,
        song: Song,
        listenedMs: Long,
        finalize: Boolean = false,
        playedAtMs: Long = System.currentTimeMillis(),
    ) = mutex.withLock {
        val safeMs = listenedMs.coerceAtLeast(0L)
        val existing = activeRows[sessionToken]
        if (existing != null) {
            onUpdateDuration(existing.rowId, existing.baseListenedMs + safeMs)
            if (finalize) {
                activeRows.remove(sessionToken)
            }
        } else if (safeMs > 0L) {
            val insertedId = onInsertSession(song, playedAtMs, safeMs)
            if (!finalize && insertedId > 0L) {
                activeRows[sessionToken] = ActiveRow(rowId = insertedId, baseListenedMs = 0L)
            }
        }
    }

    suspend fun clearActiveSessions() = mutex.withLock {
        activeRows.clear()
    }

    companion object {
        internal const val SHORT_STUB_THRESHOLD_MS = 15_000L
        internal const val DUPLICATE_SESSION_WINDOW_MS = 30_000L
    }
}
