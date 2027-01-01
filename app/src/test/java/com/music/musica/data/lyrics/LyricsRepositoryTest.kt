package com.music.musica.data.lyrics

import com.music.musica.core.model.LyricsSourceId
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

@OptIn(ExperimentalCoroutinesApi::class)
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

    @Test
    fun lyricsPlusProvider_singleDeadMirrorDoesNotCancelHealthySiblings() = runTest {
        val validBody = """
            {
              "lyrics": [
                {
                  "time": 1000,
                  "duration": 2000,
                  "text": "Hello world"
                }
              ]
            }
        """.trimIndent()
        val provider = LyricsPlusProvider { url ->
            if (url.contains("lyricsplus.prjktla.my.id")) {
                throw IOException("mirror 1 down")
            }
            if (url.contains("lyricsplus.atomix.one")) {
                delay(20L)
                validBody
            } else {
                delay(50L)
                null
            }
        }

        val res = provider.fetch(LyricsQuery("vid1", "Hello", "World", durationMs = 180_000L))
        assertNotNull("Healthy sibling mirror must survive a dead first mirror", res)
        assertEquals("Hello world", res!!.lines.single().text)
    }

    @Test
    fun lrclibProvider_missingDurationDoesNotOutrankExactDurationMatch() = runTest {
        val searchPayload = """
            [
              {
                "trackName": "Starlight",
                "artistName": "Muse",
                "duration": 0,
                "syncedLyrics": "[00:01.00]Wrong zero-duration remix"
              },
              {
                "trackName": "Starlight",
                "artistName": "Muse",
                "duration": 240,
                "syncedLyrics": "[00:01.00]Exact studio version"
              },
              {
                "trackName": "Starlight",
                "artistName": "Muse",
                "duration": 360,
                "syncedLyrics": "[00:01.00]Way too long live version"
              }
            ]
        """.trimIndent()
        val provider = LrclibProvider { url ->
            if (url.contains("/api/get?")) null else searchPayload
        }

        val res = provider.fetch(LyricsQuery("vid1", "Starlight", "Muse", durationMs = 240_000L))
        assertNotNull(res)
        assertEquals("Exact studio version", res!!.lines.single().text)
    }

    @Test
    fun lrcRedProvider_parsesHitsObjectAndFallbackArray() = runTest {
        val ttml = """
            <tt xmlns="http://www.w3.org/ns/ttml">
              <body><div>
                <p begin="00:00:01.000" end="00:00:03.000">
                  <span begin="00:00:01.000" end="00:00:02.000">Star</span><span begin="00:00:02.000" end="00:00:03.000">light</span>
                </p>
              </div></body>
            </tt>
        """.trimIndent()
        val hitsObject = """
            {
              "hits": [
                {
                  "isrc": "GBAHT0600001",
                  "title": "Starlight - 2011 Remaster",
                  "artist": "Muse",
                  "duration": 240.2
                }
              ],
              "next": null
            }
        """.trimIndent()
        val provider = LrcRedProvider { url ->
            when {
                url.contains("/search.json") -> hitsObject
                url == "https://lrc.red/s/GBAHT0600001.ttml" -> ttml
                else -> null
            }
        }
        val res = provider.fetch(LyricsQuery("vid1", "Starlight", "Muse", durationMs = 240_000L))
        assertNotNull("LrcRed must parse {\"hits\": [...]} search responses", res)
        assertEquals(LyricsSourceId.LRC_RED, res!!.source)
        assertTrue(res.isWordSynced)
        assertEquals("Starlight", res.lines.single().text)
    }

    @Test
    fun lrclibProvider_rejectsMismatchedArtistAndVersionInFuzzySearch() = runTest {
        val searchPayload = """
            [
              {
                "trackName": "Starlight",
                "artistName": "Wrong Artist",
                "duration": 240,
                "syncedLyrics": "[00:01.00]Wrong artist lyrics"
              },
              {
                "trackName": "Starlight (Live)",
                "artistName": "Muse",
                "duration": 240,
                "syncedLyrics": "[00:01.00]Wrong live version"
              }
            ]
        """.trimIndent()
        val provider = LrclibProvider { url ->
            if (url.contains("/api/get?")) null else searchPayload
        }
        val res = provider.fetch(LyricsQuery("vid1", "Starlight", "Muse", durationMs = 240_000L))
        assertNull("LRCLIB fuzzy search must reject wrong artist and wrong version hits", res)
    }

    @Test
    fun kugouProvider_triesSubsequentHashesWhenFirstHashHasNoLyrics() = runTest {
        val lrcB64 = java.util.Base64.getEncoder().encodeToString("[00:01.00]Found on hash 2".toByteArray())
        val provider = KuGouProvider { url ->
            when {
                url.contains("mobileservice.kugou.com/api/v3/search/song") ->
                    """{"data":{"info":[{"hash":"HASH1","duration":200},{"hash":"HASH2","duration":201}]}}"""
                url.contains("hash=HASH1") -> """{"candidates":[]}"""
                url.contains("hash=HASH2") -> """{"candidates":[{"id":"42","accesskey":"KEY"}]}"""
                url.contains("lyrics.kugou.com/download") -> """{"content":"$lrcB64"}"""
                else -> null
            }
        }
        val res = provider.fetch(LyricsQuery("vid1", "Song", "Artist", durationMs = 200_000L))
        assertNotNull("KuGou must iterate past empty hashes", res)
        assertEquals("Found on hash 2", res!!.lines.single().text)
    }

    @Test
    fun lyricsPlusProvider_mapsAgentAliasesForDuetAlignment() {
        val provider = LyricsPlusProvider(httpFetch = { null })
        val payload = """
            {
              "metadata": {
                "agents": {
                  "agent_group": { "type": "group", "alias": "chorus" },
                  "agent_1": { "type": "person", "alias": "singerA" },
                  "agent_2": { "type": "person", "alias": "singerB" }
                }
              },
              "lyrics": [
                { "time": 1000, "duration": 1000, "text": "Line A", "element": { "singer": "singerA" } },
                { "time": 2000, "duration": 1000, "text": "Line B", "element": { "singer": "singerB" } },
                { "time": 3000, "duration": 1000, "text": "All together", "element": { "singer": "chorus" } }
              ]
            }
        """.trimIndent()
        val res = provider.parseLyricsPlusJson(payload)
        assertNotNull(res)
        assertEquals(LyricAlignment.START, res!!.lines[0].alignment)
        assertEquals(LyricAlignment.END, res.lines[1].alignment)
        assertEquals(LyricAlignment.START, res.lines[2].alignment)
    }

    @Test
    fun fetchLyrics_cacheRespectsPreferWordSyncedPriorityAndForceRefresh() = runTest {
        val lineSynced = LyricsResult(
            source = LyricsSourceId.LRCLIB,
            lines = listOf(LyricLine(1000L, 2000L, "Cached line")),
            isSynced = true,
            isWordSynced = false,
        )
        val wordSynced = LyricsResult(
            source = LyricsSourceId.LRC_RED,
            lines = listOf(LyricLine(1000L, 2000L, "Fresh word", words = listOf(LyricWord(1000L, 2000L, "Fresh")))),
            isSynced = true,
            isWordSynced = true,
        )
        var stored: LyricsResult? = lineSynced
        val lrcRed = FakeLyricsProvider(LyricsSourceId.LRC_RED, result = wordSynced)
        val lrclib = FakeLyricsProvider(LyricsSourceId.LRCLIB, result = lineSynced)
        val repo = LyricsRepository(
            providers = listOf(lrcRed, lrclib),
            cacheRead = { stored },
            cacheWrite = { _, res -> stored = res },
            staggerStepMs = 0L,
        )

        // Cached LRCLIB is line-synced while preferWordSynced=true and LRC_RED is enabled -> upgrades!
        val upgraded = repo.fetchLyrics(
            query = LyricsQuery("vid_upgrade", "Song", "Artist"),
            enabledSources = setOf(LyricsSourceId.LRC_RED, LyricsSourceId.LRCLIB),
            priorityOrder = listOf(LyricsSourceId.LRCLIB, LyricsSourceId.LRC_RED),
            preferWordSynced = true,
        )
        assertEquals(LyricsSourceId.LRC_RED, upgraded?.source)
        assertEquals(1, lrcRed.calls)

        // forceRefresh=true bypasses cache and queries providers again
        val refreshed = repo.fetchLyrics(
            query = LyricsQuery("vid_upgrade", "Song", "Artist"),
            enabledSources = setOf(LyricsSourceId.LRC_RED, LyricsSourceId.LRCLIB),
            priorityOrder = listOf(LyricsSourceId.LRC_RED, LyricsSourceId.LRCLIB),
            preferWordSynced = true,
            forceRefresh = true,
        )
        assertEquals(LyricsSourceId.LRC_RED, refreshed?.source)
        assertEquals(2, lrcRed.calls)
    }

    @Test
    fun sharedDocumentsIoException_doesNotCrashOrCancelSiblingProviders_andUpgradePreservesOffset() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cachedLineSynced = LyricsResult(
            source = LyricsSourceId.LRCLIB,
            lines = listOf(LyricLine(1000L, 2000L, "Cached line")),
            isSynced = true,
            isWordSynced = false,
            offsetMs = 600L,
        )
        val wordSynced = LyricsResult(
            source = LyricsSourceId.BETTER_LYRICS,
            lines = listOf(LyricLine(1000L, 2000L, "Fresh word", words = listOf(LyricWord(1000L, 2000L, "Fresh")))),
            isSynced = true,
            isWordSynced = true,
            offsetMs = 0L,
        )
        val throwingSharedDocProvider = LrcRedProvider(httpFetch = { null })
        val healthySibling = FakeLyricsProvider(
            sourceId = LyricsSourceId.BETTER_LYRICS,
            delayMs = 50L,
            result = wordSynced,
        )
        val repo = LyricsRepository(
            providers = listOf(throwingSharedDocProvider, healthySibling),
            cacheRead = { cachedLineSynced },
            documentFetcher = { throw IOException("Lyrics HTTP 500") },
            ioDispatcher = dispatcher,
            priorityGraceWindowMs = 200L,
            staggerStepMs = 0L,
        )

        val outcome = repo.fetchLyricsDetailed(
            query = LyricsQuery("vid_shared_500", "Song", "Artist", isrc = "USRC17607839"),
            enabledSources = setOf(LyricsSourceId.LRC_RED, LyricsSourceId.BETTER_LYRICS, LyricsSourceId.LRCLIB),
            priorityOrder = listOf(LyricsSourceId.LRC_RED, LyricsSourceId.BETTER_LYRICS, LyricsSourceId.LRCLIB),
            preferWordSynced = true,
        )
        assertEquals(LyricsSourceId.BETTER_LYRICS, outcome.result?.source)
        assertEquals("Upgrading cached lyrics must preserve user offsetMs", 600L, outcome.result?.offsetMs)
    }

    @Test
    fun sharedDocuments_cancelledImmediatelyOnFastWinner_andForceRefreshPreservesOffset() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cachedWithOffset = LyricsResult(
            source = LyricsSourceId.LRCLIB,
            lines = listOf(LyricLine(1000L, 2000L, "Cached")),
            isSynced = true,
            isWordSynced = false,
            offsetMs = 750L,
        )
        val wordSynced = LyricsResult(
            source = LyricsSourceId.BETTER_LYRICS,
            lines = listOf(LyricLine(1000L, 2000L, "Fresh", words = listOf(LyricWord(1000L, 2000L, "Fresh")))),
            isSynced = true,
            isWordSynced = true,
            offsetMs = 0L,
        )
        var docCancelled = false
        val slowSharedProvider = LrcRedProvider(httpFetch = { null })
        val fastProvider = FakeLyricsProvider(
            sourceId = LyricsSourceId.BETTER_LYRICS,
            delayMs = 20L,
            result = wordSynced,
        )
        val repo = LyricsRepository(
            providers = listOf(slowSharedProvider, fastProvider),
            cacheRead = { cachedWithOffset },
            documentFetcher = {
                try {
                    kotlinx.coroutines.awaitCancellation()
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    docCancelled = true
                    throw ce
                }
            },
            ioDispatcher = dispatcher,
            priorityGraceWindowMs = 100L,
            staggerStepMs = 0L,
        )

        val outcome = repo.fetchLyricsDetailed(
            query = LyricsQuery("vid_cancel_shared", "Song", "Artist", isrc = "USRC17607839"),
            enabledSources = setOf(LyricsSourceId.LRC_RED, LyricsSourceId.BETTER_LYRICS),
            priorityOrder = listOf(LyricsSourceId.LRC_RED, LyricsSourceId.BETTER_LYRICS),
            preferWordSynced = true,
            forceRefresh = true,
        )
        assertEquals(LyricsSourceId.BETTER_LYRICS, outcome.result?.source)
        assertTrue("Slow SharedDocuments fetch must be cancelled when fast winner returns", docCancelled)
        assertEquals("forceRefresh must preserve existing cached offsetMs in returned result", 750L, outcome.result?.offsetMs)
    }

    @Test
    fun lrcRedAndBiniProviders_normalizeRelativeHttpsUrlsAndRejectCleartextHttp() = runTest {
        val lrcRedRelative = LrcRedProvider { url ->
            when {
                url.contains("/search") ->
                    """[{"title":"Starlight","artist":"Muse","duration":240,"url":"/s/US123.ttml"}]"""
                url == "https://lrc.red/s/US123.ttml" ->
                    """<tt><body><div><p begin="1.0s" end="3.0s">Starlight</p></div></body></tt>"""
                else -> null
            }
        }
        val relResult = lrcRedRelative.fetch(LyricsQuery("vid1", "Starlight", "Muse", durationMs = 240_000L))
        assertNotNull("LrcRed must normalize relative /s/... URLs to https://lrc.red", relResult)

        val fetchedUrls = mutableListOf<String>()
        val lrcRedCleartext = LrcRedProvider { url ->
            fetchedUrls += url
            if (url.contains("/search")) {
                """[{"title":"Starlight","artist":"Muse","duration":240,"url":"http://insecure.example.com/a.ttml"}]"""
            } else {
                null
            }
        }
        assertNull("LrcRed must skip http:// candidate URLs", lrcRedCleartext.fetch(LyricsQuery("vid2", "Starlight", "Muse", durationMs = 240_000L)))
        assertFalse(fetchedUrls.any { it.startsWith("http://") })

        val biniCleartext = BiniLyricsProvider { url ->
            if (url.contains("lyrics-api.binimum.org")) {
                """{"results":[{"isrc":"US1234567890","lyricsUrl":"http://insecure.example.com/a.ttml"}]}"""
            } else {
                error("Unexpected fetch to cleartext URL: $url")
            }
        }
        assertNull("BiniLyrics must skip http:// lyricsUrl", biniCleartext.identify(LyricsQuery("vid3", "Starlight", "Muse")))
    }

    @Test
    fun musixmatchProvider_propagatesCancellationExceptionDuringSecretFetch() = runTest {
        var fetchCount = 0
        val provider = MusixmatchProvider(
            httpFetch = { url, _ ->
                fetchCount++
                if (url.contains("musixmatch.com/search")) {
                    throw kotlinx.coroutines.CancellationException("cancelled")
                }
                null
            },
        )
        var propagated = false
        try {
            provider.fetch(LyricsQuery("vid1", "Song", "Artist"))
        } catch (_: kotlinx.coroutines.CancellationException) {
            propagated = true
        }
        assertTrue("CancellationException must not be swallowed in MusixmatchProvider.ensureSecret", propagated)
        assertEquals("Cancellation during secret scrape must abort before token.get", 1, fetchCount)
    }

    @Test
    fun circuitBreaker_staysClosedAfterSingleFailureWhenMonotonicClockIsNegative() = runTest {
        var now = -50_000L
        var calls = 0
        val failingProvider = object : LyricsProvider {
            override val sourceId = LyricsSourceId.LRCLIB
            override suspend fun fetch(query: LyricsQuery): LyricsResult? {
                calls++
                throw java.io.IOException("transient timeout")
            }
        }
        val repo = LyricsRepository(
            providers = listOf(failingProvider),
            clockMs = { now },
        )

        val query = LyricsQuery("neg_clock_1", "Song", "Artist")
        repo.fetchLyrics(query, setOf(LyricsSourceId.LRCLIB), listOf(LyricsSourceId.LRCLIB), preferWordSynced = false)
        assertFalse("1 failure under negative clock must NOT open circuit", repo.isCircuitOpen(LyricsSourceId.LRCLIB, now))

        repo.fetchLyrics(query.copy(videoId = "neg_clock_2"), setOf(LyricsSourceId.LRCLIB), listOf(LyricsSourceId.LRCLIB), preferWordSynced = false)
        assertFalse("2 failures under negative clock must NOT open circuit", repo.isCircuitOpen(LyricsSourceId.LRCLIB, now))

        repo.fetchLyrics(query.copy(videoId = "neg_clock_3"), setOf(LyricsSourceId.LRCLIB), listOf(LyricsSourceId.LRCLIB), preferWordSynced = false)
        assertTrue("3 failures must open circuit even under negative clock", repo.isCircuitOpen(LyricsSourceId.LRCLIB, now))
        assertEquals(3, calls)
    }

    @Test
    fun persistSelectionAndSaveOffset_propagateCancellationException() = runTest {
        val repo = LyricsRepository(
            providers = emptyList(),
            cacheWrite = { _, _ -> throw kotlinx.coroutines.CancellationException("cancelled write") },
            offsetWrite = { _, _ -> throw kotlinx.coroutines.CancellationException("cancelled offset") },
        )
        val dummy = LyricsResult(
            source = LyricsSourceId.LRCLIB,
            lines = listOf(LyricLine(0L, 1000L, "Hello")),
            isSynced = true,
            isWordSynced = false,
        )

        var selectionCancelled = false
        try {
            repo.persistSelection("vid1", dummy)
        } catch (_: kotlinx.coroutines.CancellationException) {
            selectionCancelled = true
        }
        assertTrue("persistSelection must propagate CancellationException", selectionCancelled)

        var offsetCancelled = false
        try {
            repo.saveOffset("vid1", 250L)
        } catch (_: kotlinx.coroutines.CancellationException) {
            offsetCancelled = true
        }
        assertTrue("saveOffset must propagate CancellationException", offsetCancelled)
    }

    @Test
    fun biniLyricsIdentifyMiss_doesNotCallIdentifyTwiceAndFetchSingleProviderSkipsCacheWrite() = runTest {
        var identifyCalls = 0
        val bini = BiniLyricsProvider { _ ->
            identifyCalls++
            """{"results":[]}"""
        }
        var cacheWrites = 0
        val lrclib = object : LyricsProvider {
            override val sourceId = LyricsSourceId.LRCLIB
            override suspend fun fetch(query: LyricsQuery): LyricsResult =
                LyricsResult(LyricsSourceId.LRCLIB, listOf(LyricLine(0L, 1_000L, "Hi")), isSynced = true, isWordSynced = false)
        }
        val repo = LyricsRepository(
            providers = listOf(bini, lrclib),
            cacheWrite = { _, _ -> cacheWrites++ },
            staggerStepMs = 0L,
        )

        val query = LyricsQuery("vid_bini_once", "Song", "Artist")
        repo.fetchLyrics(
            query = query,
            enabledSources = setOf(LyricsSourceId.BINI_LYRICS, LyricsSourceId.LRCLIB),
            priorityOrder = listOf(LyricsSourceId.BINI_LYRICS, LyricsSourceId.LRCLIB),
            preferWordSynced = true,
        )
        assertEquals("BiniLyrics.identify must only be called once on a miss", 1, identifyCalls)
        assertEquals(1, cacheWrites)

        // Auditioning via fetchSingleProvider must NOT overwrite Room cache before persistSelection
        val single = repo.fetchSingleProvider(query, LyricsSourceId.LRCLIB)
        assertTrue(single != null)
        assertEquals("fetchSingleProvider must not write directly to Room cache", 1, cacheWrites)
    }
}
