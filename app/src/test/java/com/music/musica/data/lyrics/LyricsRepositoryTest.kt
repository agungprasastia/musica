package com.music.musica.data.lyrics

import com.music.musica.core.model.LyricsSourceId
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class LyricsRepositoryTest {

    private class FakeLyricsProvider(
        override val sourceId: LyricsSourceId,
        private val delayMs: Long = 0L,
        private val result: LyricsResult?,
        private val throwOnFetch: Throwable? = null,
    ) : LyricsProvider {
        var calls = 0
        override suspend fun fetch(query: LyricsQuery): LyricsResult? {
            calls++
            if (delayMs > 0L) delay(delayMs)
            throwOnFetch?.let { throw it }
            return result
        }
    }

    @Test
    fun fetchLyrics_respectsPriorityAndPrefersWordSyncedOverLineSynced() = runTest {
        val lineSynced = LyricsResult(
            source = LyricsSourceId.LRCLIB,
            lines = listOf(LyricLine(1000L, 2000L, "Line")),
            isSynced = true,
            isWordSynced = false,
        )
        val wordSynced = LyricsResult(
            source = LyricsSourceId.BETTER_LYRICS,
            lines = listOf(LyricLine(1000L, 2000L, "Word", words = listOf(LyricWord(1000L, 2000L, "Word")))),
            isSynced = true,
            isWordSynced = true,
        )

        val lrcProvider = FakeLyricsProvider(LyricsSourceId.LRCLIB, delayMs = 10L, result = lineSynced)
        val betterProvider = FakeLyricsProvider(LyricsSourceId.BETTER_LYRICS, delayMs = 80L, result = wordSynced)

        val repo = LyricsRepository(providers = listOf(lrcProvider, betterProvider))
        val res = repo.fetchLyrics(
            query = LyricsQuery("vid1", "Song", "Artist"),
            priorityOrder = listOf(LyricsSourceId.LRCLIB, LyricsSourceId.BETTER_LYRICS),
            preferWordSynced = true,
        )

        assertNotNull(res)
        assertEquals(LyricsSourceId.BETTER_LYRICS, res?.source)
        assertEquals(true, res?.isWordSynced)
    }

    @Test
    fun fetchLyrics_usesCacheBeforeContactingNetworkProviders() = runTest {
        val cached = LyricsResult(
            source = LyricsSourceId.LRCLIB,
            lines = listOf(LyricLine(0L, 1000L, "Cached")),
            isSynced = true,
            isWordSynced = false,
        )
        val provider = FakeLyricsProvider(LyricsSourceId.LRCLIB, result = cached)
        val repo = LyricsRepository(
            providers = listOf(provider),
            cacheRead = { cached },
        )

        val res = repo.fetchLyrics(LyricsQuery("vid1", "Song", "Artist"))
        assertEquals("Cached", res?.lines?.first()?.text)
        assertEquals(0, provider.calls)
    }

    @Test
    fun fetchLyrics_skipsLazyGeniusWhenSyncedFoundAndReportsProviderStatuses() = runTest {
        val synced = LyricsResult(
            source = LyricsSourceId.LRCLIB,
            lines = listOf(LyricLine(1000L, 3000L, "Synced line")),
            isSynced = true,
            isWordSynced = false,
        )
        val plain = LyricsResult(
            source = LyricsSourceId.GENIUS,
            lines = listOf(LyricLine(0L, 0L, "Plain genius")),
            isSynced = false,
            isWordSynced = false,
        )
        val lrcProvider = FakeLyricsProvider(LyricsSourceId.LRCLIB, delayMs = 10L, result = synced)
        val geniusProvider = FakeLyricsProvider(LyricsSourceId.GENIUS, delayMs = 5L, result = plain)
        val statuses = mutableMapOf<LyricsSourceId, LyricsProviderStatus>()

        val repo = LyricsRepository(providers = listOf(lrcProvider, geniusProvider))
        val res = repo.fetchLyrics(
            query = LyricsQuery("vid3", "Song", "Artist"),
            enabledSources = setOf(LyricsSourceId.LRCLIB, LyricsSourceId.GENIUS),
            priorityOrder = listOf(LyricsSourceId.LRCLIB, LyricsSourceId.GENIUS),
            preferWordSynced = false,
            onProviderStatus = { src, st, _ -> statuses[src] = st },
        )

        assertEquals(LyricsSourceId.LRCLIB, res?.source)
        assertEquals(0, geniusProvider.calls)
        assertEquals(LyricsProviderStatus.FOUND, statuses[LyricsSourceId.LRCLIB])
        assertEquals(LyricsProviderStatus.NOT_FETCHED, statuses[LyricsSourceId.GENIUS])
    }

    @Test
    fun mergeOrder_slotsNewlyAddedProvidersBehindDeclaredPredecessor() {
        val legacySaved = listOf(
            LyricsSourceId.BETTER_LYRICS,
            LyricsSourceId.LYRICS_PLUS,
            LyricsSourceId.LRCLIB,
            LyricsSourceId.YOUTUBE,
        )
        val merged = LyricsSourceId.mergeOrder(legacySaved)
        assertEquals(LyricsSourceId.entries.size, merged.size)
        // LRC_RED & BINI_LYRICS precede BETTER_LYRICS in declared order
        assertTrue(merged.indexOf(LyricsSourceId.LRC_RED) < merged.indexOf(LyricsSourceId.BETTER_LYRICS))
        assertTrue(merged.indexOf(LyricsSourceId.BINI_LYRICS) < merged.indexOf(LyricsSourceId.BETTER_LYRICS))
        // BETTER_LYRICS_PORTATO slots immediately after BETTER_LYRICS
        assertEquals(
            merged.indexOf(LyricsSourceId.BETTER_LYRICS) + 1,
            merged.indexOf(LyricsSourceId.BETTER_LYRICS_PORTATO),
        )
    }

    @Test
    fun fetchLyrics_fastWordSyncedWinsAfterGraceWindowWithoutWaitingForStalledHighPriority() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val slowPlain = LyricsResult(
            source = LyricsSourceId.LRC_RED,
            lines = listOf(LyricLine(0L, 0L, "Slow plain")),
            isSynced = false,
            isWordSynced = false,
        )
        val fastWordSynced = LyricsResult(
            source = LyricsSourceId.BETTER_LYRICS,
            lines = listOf(LyricLine(1000L, 2000L, "Fast word", words = listOf(LyricWord(1000L, 2000L, "Fast")))),
            isSynced = true,
            isWordSynced = true,
        )
        val slowP1 = FakeLyricsProvider(LyricsSourceId.LRC_RED, delayMs = 9_500L, result = slowPlain)
        val fastP2 = FakeLyricsProvider(LyricsSourceId.BETTER_LYRICS, delayMs = 150L, result = fastWordSynced)

        val repo = LyricsRepository(
            providers = listOf(slowP1, fastP2),
            ioDispatcher = dispatcher,
            clockMs = { testScheduler.currentTime },
            priorityGraceWindowMs = 800L,
            staggerStepMs = 0L,
        )

        val startMs = currentTime
        val res = repo.fetchLyrics(
            query = LyricsQuery("vidRace1", "Song", "Artist"),
            enabledSources = setOf(LyricsSourceId.LRC_RED, LyricsSourceId.BETTER_LYRICS),
            priorityOrder = listOf(LyricsSourceId.LRC_RED, LyricsSourceId.BETTER_LYRICS),
            preferWordSynced = true,
        )
        val elapsedMs = currentTime - startMs

        assertEquals(LyricsSourceId.BETTER_LYRICS, res?.source)
        assertTrue("Expected grace-window return (~950ms), got ${elapsedMs}ms", elapsedMs < 1_500L)
    }

    @Test
    fun fetchLyrics_higherPriorityWordSyncedWithinGraceWindowUpgradesWinner() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val p1Word = LyricsResult(
            source = LyricsSourceId.LRC_RED,
            lines = listOf(LyricLine(1000L, 2000L, "P1", words = listOf(LyricWord(1000L, 2000L, "P1")))),
            isSynced = true,
            isWordSynced = true,
        )
        val p2Word = LyricsResult(
            source = LyricsSourceId.BETTER_LYRICS,
            lines = listOf(LyricLine(1000L, 2000L, "P2", words = listOf(LyricWord(1000L, 2000L, "P2")))),
            isSynced = true,
            isWordSynced = true,
        )
        val p1 = FakeLyricsProvider(LyricsSourceId.LRC_RED, delayMs = 300L, result = p1Word)
        val p2 = FakeLyricsProvider(LyricsSourceId.BETTER_LYRICS, delayMs = 50L, result = p2Word)

        val repo = LyricsRepository(
            providers = listOf(p1, p2),
            ioDispatcher = dispatcher,
            clockMs = { testScheduler.currentTime },
            priorityGraceWindowMs = 800L,
            staggerStepMs = 0L,
        )

        val res = repo.fetchLyrics(
            query = LyricsQuery("vidRace2", "Song", "Artist"),
            enabledSources = setOf(LyricsSourceId.LRC_RED, LyricsSourceId.BETTER_LYRICS),
            priorityOrder = listOf(LyricsSourceId.LRC_RED, LyricsSourceId.BETTER_LYRICS),
            preferWordSynced = true,
        )
        assertEquals(LyricsSourceId.LRC_RED, res?.source)
    }

    @Test
    fun fetchLyrics_circuitBreakerBacksOffRepeatedlyFailingProvider() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var now = 1_000L
        val broken = FakeLyricsProvider(
            sourceId = LyricsSourceId.LRC_RED,
            result = null,
            throwOnFetch = IOException("502 Bad Gateway"),
        )
        val healthy = FakeLyricsProvider(
            sourceId = LyricsSourceId.LRCLIB,
            result = LyricsResult(
                source = LyricsSourceId.LRCLIB,
                lines = listOf(LyricLine(0L, 1000L, "OK")),
                isSynced = true,
                isWordSynced = false,
            ),
        )
        val repo = LyricsRepository(
            providers = listOf(broken, healthy),
            ioDispatcher = dispatcher,
            clockMs = { now },
            priorityGraceWindowMs = 50L,
            staggerStepMs = 0L,
        )

        repeat(LyricsRepository.CIRCUIT_FAILURE_THRESHOLD) { i ->
            repo.fetchLyrics(
                query = LyricsQuery("vidCb$i", "Song", "Artist"),
                enabledSources = setOf(LyricsSourceId.LRC_RED, LyricsSourceId.LRCLIB),
                priorityOrder = listOf(LyricsSourceId.LRC_RED, LyricsSourceId.LRCLIB),
            )
        }
        assertTrue(repo.isCircuitOpen(LyricsSourceId.LRC_RED, now))
        val callsBefore = broken.calls

        // Next lookup while circuit is open skips the broken provider completely
        val res = repo.fetchLyrics(
            query = LyricsQuery("vidCbNext", "Song", "Artist"),
            enabledSources = setOf(LyricsSourceId.LRC_RED, LyricsSourceId.LRCLIB),
            priorityOrder = listOf(LyricsSourceId.LRC_RED, LyricsSourceId.LRCLIB),
        )
        assertEquals(LyricsSourceId.LRCLIB, res?.source)
        assertEquals(callsBefore, broken.calls)

        // After backoff expires, circuit closes and retries again
        now += LyricsRepository.CIRCUIT_BASE_BACKOFF_MS + 1L
        assertFalse(repo.isCircuitOpen(LyricsSourceId.LRC_RED, now))
    }

    @Test
    fun sharedDocuments_evictsInFlightOnCompletionAndBoundsCache() = runTest {
        var fetches = 0
        val shared = SharedDocuments(
            fetcher = { url ->
                fetches++
                delay(10L)
                "body:$url"
            },
            maxCachedDocs = 8,
        )

        // Concurrent requests for the same URL share a single fetch
        val a = async { shared.get(this, "https://example.com/same.ttml") }
        val b = async { shared.get(this, "https://example.com/same.ttml") }
        assertEquals("body:https://example.com/same.ttml", a.await())
        assertEquals("body:https://example.com/same.ttml", b.await())
        assertEquals(1, fetches)
        assertEquals(0, shared.inFlightSize())

        // Long session of 50 unique URLs never grows inFlight and bounds recentDocs
        repeat(50) { i ->
            assertEquals("body:https://example.com/$i.ttml", shared.get(this, "https://example.com/$i.ttml"))
        }
        assertEquals(0, shared.inFlightSize())
        assertTrue(shared.cachedSize() <= 8)
    }

    @Test
    fun geniusProvider_rejectsWrongArtistAndTranslationPagesAndPicksBestMatch() {
        val provider = GeniusProvider(httpFetch = { null })
        val searchJson = """
            {
              "response": {
                "sections": [
                  {
                    "type": "song",
                    "hits": [
                      {
                        "type": "song",
                        "result": {
                          "url": "https://genius.com/Other-band-starlight-lyrics",
                          "title": "Starlight",
                          "artist_names": "Other Band"
                        }
                      },
                      {
                        "type": "song",
                        "result": {
                          "url": "https://genius.com/Genius-english-translations-muse-starlight-english-translation-lyrics",
                          "title": "Muse - Starlight (English Translation)",
                          "artist_names": "Genius English Translations"
                        }
                      },
                      {
                        "type": "song",
                        "result": {
                          "url": "https://genius.com/Muse-starlight-lyrics",
                          "title": "Starlight",
                          "artist_names": "Muse"
                        }
                      }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()

        val matched = provider.extractGeniusSongUrl(searchJson, LyricsQuery("v1", "Starlight", "Muse"))
        assertEquals("https://genius.com/Muse-starlight-lyrics", matched)

        val wrongArtistOnly = provider.extractGeniusSongUrl(searchJson, LyricsQuery("v2", "Starlight", "Taylor Swift"))
        assertNull("Must reject Genius hits whose artist does not match the query", wrongArtistOnly)
    }

    @Test
    fun fetchLyricsDetailed_distinguishesAllTransportFailureFromGenuineNotFound() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fail1 = FakeLyricsProvider(LyricsSourceId.LRCLIB, result = null, throwOnFetch = IOException("offline 1"))
        val fail2 = FakeLyricsProvider(LyricsSourceId.GENIUS, result = null, throwOnFetch = IOException("offline 2"))
        val cleanMiss = FakeLyricsProvider(LyricsSourceId.BETTER_LYRICS, result = null)

        val allFailedRepo = LyricsRepository(
            providers = listOf(fail1, fail2),
            ioDispatcher = dispatcher,
            staggerStepMs = 0L,
        )
        val errOutcome = allFailedRepo.fetchLyricsDetailed(
            query = LyricsQuery("vid_offline", "Song", "Artist"),
            enabledSources = setOf(LyricsSourceId.LRCLIB, LyricsSourceId.GENIUS),
            priorityOrder = listOf(LyricsSourceId.LRCLIB, LyricsSourceId.GENIUS),
        )
        assertNull(errOutcome.result)
        assertTrue(errOutcome.allFailedDueToTransport)
        assertNotNull(errOutcome.lastError)

        val partialMissRepo = LyricsRepository(
            providers = listOf(fail1, cleanMiss),
            ioDispatcher = dispatcher,
            staggerStepMs = 0L,
        )
        val notFoundOutcome = partialMissRepo.fetchLyricsDetailed(
            query = LyricsQuery("vid_instrumental", "Song", "Artist"),
            enabledSources = setOf(LyricsSourceId.LRCLIB, LyricsSourceId.BETTER_LYRICS),
            priorityOrder = listOf(LyricsSourceId.LRCLIB, LyricsSourceId.BETTER_LYRICS),
        )
        assertNull(notFoundOutcome.result)
        assertFalse(
            "When at least one provider responded cleanly with no lyrics, treat as genuine not-found",
            notFoundOutcome.allFailedDueToTransport,
        )
    }
}
