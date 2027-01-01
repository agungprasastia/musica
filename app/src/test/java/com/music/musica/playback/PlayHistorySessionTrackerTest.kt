package com.music.musica.playback

import com.music.musica.core.model.ArtistRef
import com.music.musica.core.model.Song
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayHistorySessionTrackerTest {

    private data class FakeRow(
        val id: Long,
        val videoId: String,
        var playedAtMs: Long,
        var listenedDurationMs: Long,
    )

    private fun song(id: String) = Song(
        videoId = id,
        title = "Song $id",
        artists = listOf(ArtistRef("Artist $id")),
    )

    @Test
    fun startingSessionInsertsImmediatelyAndUpdatesInPlaceWithoutDuplicates() = runTest {
        val rows = mutableListOf<FakeRow>()
        var nextId = 1L
        val tracker = PlayHistorySessionTracker(
            onInsertSession = { song, playedAtMs, initialMs ->
                val row = FakeRow(nextId++, song.videoId, playedAtMs, initialMs)
                rows += row
                row.id
            },
            onUpdateDuration = { rowId, listenedMs ->
                rows.first { it.id == rowId }.listenedDurationMs = listenedMs
            },
        )

        val track = song("v1")
        val rowId = tracker.onSessionStarted(sessionToken = 1L, song = track, playedAtMs = 1_000L)
        assertEquals(1L, rowId)
        assertEquals(1, rows.size)
        assertEquals(0L, rows[0].listenedDurationMs)

        // Duplicate start for same token does not create a second row
        val sameRowId = tracker.onSessionStarted(sessionToken = 1L, song = track, playedAtMs = 2_000L)
        assertEquals(1L, sameRowId)
        assertEquals(1, rows.size)

        // Live 5s / pause checkpoints accumulate on the exact same row
        tracker.onSessionProgress(sessionToken = 1L, song = track, listenedMs = 10_000L, finalize = false)
        tracker.onSessionProgress(sessionToken = 1L, song = track, listenedMs = 25_000L, finalize = false)
        tracker.onSessionProgress(sessionToken = 1L, song = track, listenedMs = 45_000L, finalize = true)

        assertEquals(1, rows.size)
        assertEquals(45_000L, rows[0].listenedDurationMs)

        // A new session token (repeat play) inserts a second history row
        tracker.onSessionStarted(sessionToken = 2L, song = track, playedAtMs = 90_000L)
        tracker.onSessionProgress(sessionToken = 2L, song = track, listenedMs = 30_000L, finalize = true)
        assertEquals(2, rows.size)
        assertEquals(30_000L, rows[1].listenedDurationMs)
    }

    @Test
    fun clearActiveSessionsDetachesInFlightToken() = runTest {
        val rows = mutableListOf<FakeRow>()
        var nextId = 1L
        val tracker = PlayHistorySessionTracker(
            onInsertSession = { song, playedAtMs, initialMs ->
                val row = FakeRow(nextId++, song.videoId, playedAtMs, initialMs)
                rows += row
                row.id
            },
            onUpdateDuration = { rowId, listenedMs ->
                rows.first { it.id == rowId }.listenedDurationMs = listenedMs
            },
        )

        val track = song("v1")
        tracker.onSessionStarted(sessionToken = 7L, song = track, playedAtMs = 1_000L)
        rows.clear() // Simulate user clearing play_history table
        tracker.clearActiveSessions()

        // Subsequent progress creates a clean row rather than referencing deleted id
        tracker.onSessionProgress(sessionToken = 7L, song = track, listenedMs = 18_000L, finalize = false)
        assertEquals(1, rows.size)
        assertEquals(18_000L, rows[0].listenedDurationMs)
    }

    @Test
    fun resumingRestoredSession_reusesLatestSameSongRowWithoutDuplicateAndAccumulatesDuration() = runTest {
        val rows = mutableListOf(
            FakeRow(id = 42L, videoId = "v1", playedAtMs = 10_000L, listenedDurationMs = 55_000L),
        )
        var nextId = 43L
        val tracker = PlayHistorySessionTracker(
            onInsertSession = { song, playedAtMs, initialMs ->
                FakeRow(nextId++, song.videoId, playedAtMs, initialMs).also { rows += it }.id
            },
            onUpdateDuration = { rowId, listenedMs ->
                rows.first { it.id == rowId }.listenedDurationMs = listenedMs
            },
            onFindLatestSession = {
                rows.maxByOrNull { it.playedAtMs }?.let {
                    LatestHistorySession(it.id, it.videoId, it.playedAtMs, it.listenedDurationMs)
                }
            },
            onRefreshSession = { rowId, playedAtMs, listenedMs ->
                rows.first { it.id == rowId }.apply {
                    this.playedAtMs = playedAtMs
                    this.listenedDurationMs = listenedMs
                }
            },
        )

        // Simulates reopening the app hours later and hitting Play to resume mid-track.
        val resumedRowId = tracker.onSessionStarted(
            sessionToken = 1L,
            song = song("v1"),
            playedAtMs = 9_000_000L,
            resumeExisting = true,
        )
        assertEquals(42L, resumedRowId)
        assertEquals(1, rows.size)
        assertEquals(9_000_000L, rows[0].playedAtMs)

        // Additional 35s listened accumulates onto existing 55s -> 90s on the single row.
        tracker.onSessionProgress(sessionToken = 1L, song = song("v1"), listenedMs = 35_000L, finalize = true)
        assertEquals(1, rows.size)
        assertEquals(90_000L, rows[0].listenedDurationMs)
    }

    @Test
    fun rapidRestartOrShortStub_reusesLatestSameSongRowInsteadOfDuplicating() = runTest {
        val rows = mutableListOf<FakeRow>()
        var nextId = 1L
        val tracker = PlayHistorySessionTracker(
            onInsertSession = { song, playedAtMs, initialMs ->
                FakeRow(nextId++, song.videoId, playedAtMs, initialMs).also { rows += it }.id
            },
            onUpdateDuration = { rowId, listenedMs ->
                rows.first { it.id == rowId }.listenedDurationMs = listenedMs
            },
            onFindLatestSession = {
                rows.maxByOrNull { it.playedAtMs }?.let {
                    LatestHistorySession(it.id, it.videoId, it.playedAtMs, it.listenedDurationMs)
                }
            },
            onRefreshSession = { rowId, playedAtMs, listenedMs ->
                rows.first { it.id == rowId }.apply {
                    this.playedAtMs = playedAtMs
                    this.listenedDurationMs = listenedMs
                }
            },
        )

        val track = song("v1")
        // Initial short 4s attempt (abandoned stub < 15s)
        tracker.onSessionStarted(sessionToken = 1L, song = track, playedAtMs = 1_000L)
        tracker.onSessionProgress(sessionToken = 1L, song = track, listenedMs = 4_000L, finalize = true)

        // Restarting same track later reuses the short stub row instead of leaving a duplicate
        val reusedId = tracker.onSessionStarted(sessionToken = 2L, song = track, playedAtMs = 120_000L)
        assertEquals(1L, reusedId)
        assertEquals(1, rows.size)
        tracker.onSessionProgress(sessionToken = 2L, song = track, listenedMs = 20_000L, finalize = true)
        assertEquals(24_000L, rows[0].listenedDurationMs)

        // Rapid re-tap within 30s window still reuses the row
        val rapidId = tracker.onSessionStarted(sessionToken = 3L, song = track, playedAtMs = 140_000L)
        assertEquals(1L, rapidId)
        assertEquals(1, rows.size)
        tracker.onSessionProgress(sessionToken = 3L, song = track, listenedMs = 60_000L, finalize = true)

        // Legitimate replay after >=15s listen and >30s window inserts a distinct row for Replay counts
        val replayId = tracker.onSessionStarted(sessionToken = 4L, song = track, playedAtMs = 260_000L)
        assertEquals(2L, replayId)
        assertEquals(2, rows.size)
    }

    @Test
    fun nextSessionToken_allocatesProcessWideUniqueTokensPreventingWarmRestartCollision() = runTest {
        val rows = mutableListOf<FakeRow>()
        var nextId = 1L
        val tracker = PlayHistorySessionTracker(
            onInsertSession = { song, playedAtMs, initialMs ->
                FakeRow(nextId++, song.videoId, playedAtMs, initialMs).also { rows += it }.id
            },
            onUpdateDuration = { rowId, listenedMs ->
                rows.first { it.id == rowId }.listenedDurationMs = listenedMs
            },
        )

        val tokenA = tracker.nextSessionToken()
        val tokenB = tracker.nextSessionToken()
        assertEquals(tokenA + 1L, tokenB)

        // Even if Session A was never finalized before a warm service restart, Session B uses a distinct token
        tracker.onSessionStarted(sessionToken = tokenA, song = song("songA"), playedAtMs = 1_000L)
        tracker.onSessionStarted(sessionToken = tokenB, song = song("songB"), playedAtMs = 2_000L)
        tracker.onSessionProgress(sessionToken = tokenB, song = song("songB"), listenedMs = 30_000L, finalize = true)

        assertEquals(2, rows.size)
        assertEquals("songA", rows[0].videoId)
        assertEquals(0L, rows[0].listenedDurationMs)
        assertEquals("songB", rows[1].videoId)
        assertEquals(30_000L, rows[1].listenedDurationMs)
    }
}
