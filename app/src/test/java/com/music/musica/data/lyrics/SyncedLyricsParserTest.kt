package com.music.musica.data.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncedLyricsParserTest {

    @Test
    fun parseLrc_parsesStandardAndEnhancedWordTimestampsAndHtmlEntities() {
        val lrc = """
            [ti:Test Song]
            [00:12.50]Hello &amp; world &#x27;test&#39;
            [00:16.00]<00:16.00>Shine <00:16.50>bright <00:17.20>tonight
            [00:20.00]
        """.trimIndent()

        val lines = SyncedLyricsParser.parseLrc(lrc)
        assertEquals(2, lines.size)
        assertEquals(12_500L, lines[0].startMs)
        assertEquals("Hello & world 'test'", lines[0].text)
        assertFalse(lines[0].isWordSynced)

        assertEquals(16_000L, lines[1].startMs)
        assertTrue(lines[1].isWordSynced)
        assertEquals(3, lines[1].words.size)
        assertEquals("Shine", lines[1].words[0].text)
        assertEquals(16_000L, lines[1].words[0].startMs)
        assertEquals(16_500L, lines[1].words[0].endMs)
    }

    @Test
    fun parseTtml_extractsSyllablesBackgroundVocalsAndDuetAgents() {
        val ttml = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
              <head>
                <metadata>
                  <ttm:agent xml:id="v1" type="person" />
                  <ttm:agent xml:id="v2" type="person" />
                  <ttm:agent xml:id="v1000" type="group" />
                </metadata>
              </head>
              <body><div>
                <p ttm:agent="v1" begin="00:00:01.000" end="00:00:04.000">
                  <span begin="00:00:01.000" end="00:00:01.500">ber</span><span begin="00:00:01.500" end="00:00:02.000">sama</span>
                  <span ttm:role="x-bg" begin="00:00:02.000" end="00:00:04.000">
                    <span begin="00:00:02.000" end="00:00:03.000">(echo </span>
                    <span begin="00:00:03.000" end="00:00:04.000">vocal)</span>
                  </span>
                </p>
                <p ttm:agent="v2" begin="00:00:05.000" end="00:00:07.000">
                  <span begin="00:00:05.000" end="00:00:07.000">Answer</span>
                </p>
                <p ttm:agent="v1000" begin="00:00:08.000" end="00:00:10.000">
                  <span begin="00:00:08.000" end="00:00:10.000">Together</span>
                </p>
              </div></body>
            </tt>
        """.trimIndent()

        val lines = SyncedLyricsParser.parseTtml(ttml)
        assertEquals(3, lines.size)

        // Line 0: glued syllables + structural background vocal + START alignment
        assertEquals("bersama", lines[0].text)
        assertEquals(1, lines[0].words.size)
        assertEquals(2, lines[0].words[0].syllables.size)
        assertEquals(LyricAlignment.START, lines[0].alignment)
        val bg = lines[0].background
        assertNotNull(bg)
        assertEquals("(echo vocal)", bg!!.text)
        assertEquals("echo vocal", bg.withoutOuterParentheses().text)

        // Line 1: singer 2 flips to END
        assertEquals(LyricAlignment.END, lines[1].alignment)
        // Line 2: group aligns START
        assertEquals(LyricAlignment.START, lines[2].alignment)
    }

    @Test
    fun assignDuetAlignments_flipsMostlyRightSingleVoiceBackToStart() {
        val agents = List(10) { "v2000" } + listOf("v1")
        val aligned = SyncedLyricsParser.assignDuetAlignments(
            agents = agents,
            agentTypes = mapOf("v2000" to "other", "v1" to "person"),
        )
        assertEquals(LyricAlignment.START, aligned.first())
        assertEquals(LyricAlignment.END, aligned.last())
    }

    @Test
    fun parseKaraokeLrc_parsesQqQrcAndNeteaseYrcFormats() {
        val qrc = """
            [1000,3000]Hel(1000,500)lo (1500,500)world(2000,1000)
            [5000,2000](5000,1000)Next (6000,1000)line
        """.trimIndent()
        val lines = SyncedLyricsParser.parseKaraokeLrc(qrc)
        assertEquals(2, lines.size)
        assertTrue(lines[0].isWordSynced)
        assertEquals(1_000L, lines[0].startMs)
        assertTrue(lines[1].text.contains("Next"))
        assertTrue(lines[1].text.contains("line"))
    }

    @Test
    fun withBackgroundVocals_extractsBalancedTrailingParenthesesWithoutSplittingMidWord() {
        val input = listOf(
            LyricLine(1_000L, 4_000L, "Hold on (hold on)"),
            LyricLine(5_000L, 7_000L, "(Whole line parenthesized)"),
            LyricLine(8_000L, 10_000L, "Still wait(ing)"),
        )
        val out = SyncedLyricsParser.withBackgroundVocals(input)
        assertEquals("Hold on", out[0].text)
        assertEquals("(hold on)", out[0].background?.text)
        assertNull(out[1].background)
        assertNull(out[2].background)
    }

    @Test
    fun withInstrumentalGaps_insertsIntroAndMidSongGapsFor4sSilences() {
        val input = listOf(
            LyricLine(5_000L, 8_000L, "First", sungUntilMs = 8_000L),
            LyricLine(13_500L, 16_000L, "Second", sungUntilMs = 16_000L),
            LyricLine(17_000L, 20_000L, "Third", sungUntilMs = 20_000L),
        )
        val out = SyncedLyricsParser.withInstrumentalGaps(input)
        assertEquals(5, out.size)
        assertTrue(out[0].isGap)
        assertEquals(0L, out[0].startMs)
        assertEquals("First", out[1].text)
        assertTrue(out[2].isGap)
        assertEquals(8_000L, out[2].startMs)
        assertEquals("Second", out[3].text)
        assertEquals("Third", out[4].text)
    }

    @Test
    fun cleanTitleForLyrics_stripsPackagingAndFeatButPreservesVersionTags() {
        assertEquals(
            "Let Down (Acoustic)",
            SyncedLyricsParser.cleanTitleForLyrics("Let Down (Acoustic) (Official Music Video)"),
        )
        assertEquals(
            "Midnight City (Remix)",
            SyncedLyricsParser.cleanTitleForLyrics("Midnight City (Remix) (feat. Guest) [Official Audio]"),
        )
        assertEquals("Radiohead", SyncedLyricsParser.cleanArtistForLyrics("Radiohead - Topic"))
    }

    @Test
    fun activeLineIndex_handlesNegativeAndPositiveOffsetsSafely() {
        val lines = listOf(
            LyricLine(10_000L, 14_000L, "Line 1"),
            LyricLine(15_000L, 19_000L, "Line 2"),
        )
        assertEquals(-1, SyncedLyricsParser.activeLineIndex(emptyList(), 5_000L))
        assertEquals(-1, SyncedLyricsParser.activeLineIndex(lines, 5_000L, offsetMs = 0L))
        assertEquals(0, SyncedLyricsParser.activeLineIndex(lines, 11_000L, offsetMs = 0L))
        assertEquals(1, SyncedLyricsParser.activeLineIndex(lines, 11_000L, offsetMs = 5_000L))
        assertEquals(-1, SyncedLyricsParser.activeLineIndex(lines, 11_000L, offsetMs = -5_000L))
    }

    @Test
    fun isSectionHeader_detectsGeniusBracketSections() {
        assertTrue(SyncedLyricsParser.isSectionHeader("[Chorus]"))
        assertTrue(SyncedLyricsParser.isSectionHeader("[Verse 2: Radiohead]"))
        assertFalse(SyncedLyricsParser.isSectionHeader("Regular lyric line"))
    }

    @Test
    fun parseProviderPayload_detectsMultilineQrcAndRejectsHtmlAndErrorPages() {
        val multilineQrc = """
            [0,2000](0,1000)First (1000,1000)line
            [3000,2500](3000,1200)Second (4200,1300)line
        """.trimIndent()
        val parsedQrc = SyncedLyricsParser.parseProviderPayload(multilineQrc)
        assertEquals(2, parsedQrc.size)
        assertTrue("Multi-line QRC must parse as word-synced karaoke, not plain text", parsedQrc[0].isWordSynced)
        assertEquals(0L, parsedQrc[0].startMs)
        assertEquals(3_000L, parsedQrc[1].startMs)

        val cloudflareHtml = "<!DOCTYPE html><html><head><title>Just a moment...</title></head><body>Checking browser</body></html>"
        assertTrue(
            "HTML/Cloudflare error pages must be rejected",
            SyncedLyricsParser.parseProviderPayload(cloudflareHtml).isEmpty(),
        )
        assertTrue(
            "Plain error messages must be rejected",
            SyncedLyricsParser.parseProviderPayload("Lyrics not found").isEmpty(),
        )
        assertTrue(
            "JSON error envelopes must not fall through to plain text",
            SyncedLyricsParser.parseProviderPayload("""{"isError":true,"message":"not found"}""").isEmpty(),
        )
    }

    @Test
    fun parseTtml_preservesInnerSpanSpacesAndPunctuationTextNodes() {
        val ttml = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
              <body><div>
                <p begin="00:00:01.000" end="00:00:05.000">
                  <span begin="00:00:01.000" end="00:00:02.000">Hello </span><span begin="00:00:02.000" end="00:00:03.000">world</span>, <span begin="00:00:03.000" end="00:00:04.000">again</span>!
                  <span ttm:role="x-bg">(<span begin="00:00:04.000" end="00:00:04.500">oh</span> <span begin="00:00:04.500" end="00:00:05.000">yeah</span>)</span>
                </p>
              </div></body>
            </tt>
        """.trimIndent()
        val lines = SyncedLyricsParser.parseTtml(ttml)
        assertEquals(1, lines.size)
        assertEquals("Hello world, again!", lines[0].text)
        assertEquals(3, lines[0].words.size)
        assertEquals("Hello", lines[0].words[0].text)
        assertEquals("world,", lines[0].words[1].text)
        assertEquals("again!", lines[0].words[2].text)
        assertEquals("(oh yeah)", lines[0].background?.text)
    }

    @Test
    fun parseLrc_fixesElrcWordGluingTailCutoffAndRepeatedChorusTimestampShifts() {
        // 1. Unspaced Latin ELRC runs must stay separated by spaces (not glued into "Shinebrighttonight")
        val unspacedElrc = "[00:10.00]<00:10.00>Shine<00:10.50>bright<00:11.00>tonight\n[00:15.00]<00:15.00>Next"
        val unspacedLines = SyncedLyricsParser.parseLrc(unspacedElrc)
        assertEquals("Shine bright tonight", unspacedLines[0].text)
        assertEquals(3, unspacedLines[0].words.size)
        // 2. Last word of line 0 must NOT cut off at 11_000 + 800ms when next line begins at 15_000ms
        assertEquals(15_000L, unspacedLines[0].words.last().endMs)

        // 3. Repeated chorus multi-timestamp must shift word timestamps to match the 2nd occurrence
        val repeatedChorus = """
            [00:10.00][00:40.00]<00:10.00>Chorus <00:11.00>hook
            [00:14.00]Verse
            [00:45.00]Outro
        """.trimIndent()
        val chorusLines = SyncedLyricsParser.parseLrc(repeatedChorus)
        assertEquals(4, chorusLines.size)
        assertEquals(10_000L, chorusLines[0].words[0].startMs)
        assertEquals(11_000L, chorusLines[0].words[1].startMs)
        assertEquals(40_000L, chorusLines[2].startMs)
        assertEquals(40_000L, chorusLines[2].words[0].startMs)
        assertEquals(41_000L, chorusLines[2].words[1].startMs)
        assertEquals(45_000L, chorusLines[2].words[1].endMs)
    }

    @Test
    fun matchesCatalogCandidate_allowsRemasterAndDeluxeAndRejectsShortArtistCollisions() {
        assertTrue(
            "Remaster edition should match studio recording",
            SyncedLyricsParser.matchesCatalogCandidate(
                queryTitle = "Bohemian Rhapsody",
                queryArtist = "Queen",
                queryDurationMs = 354_000L,
                candTitle = "Bohemian Rhapsody - 2011 Remaster",
                candArtist = "Queen",
                candDurationMs = 355_000L,
            ),
        )
        assertTrue(
            "Deluxe tag should match studio recording",
            SyncedLyricsParser.matchesCatalogCandidate(
                queryTitle = "Starlight (Deluxe)",
                queryArtist = "Muse",
                queryDurationMs = 240_000L,
                candTitle = "Starlight",
                candArtist = "Muse",
                candDurationMs = 240_000L,
            ),
        )
        assertFalse(
            "Short 2-char artist must not substring-match unrelated artist",
            SyncedLyricsParser.matchesCatalogCandidate(
                queryTitle = "One",
                queryArtist = "U2",
                queryDurationMs = 276_000L,
                candTitle = "One",
                candArtist = "Studio U200 Orchestra",
                candDurationMs = 276_000L,
            ),
        )
    }

    @Test
    fun parseLrc_standardA2EnhancedLrcPreservesLeadingWordBeforeFirstInlineTag() {
        val a2Elrc = """
            [00:10.00]Hello <00:10.50>world <00:11.00>again
            [00:13.00]
        """.trimIndent()
        val lines = SyncedLyricsParser.parseLrc(a2Elrc)
        assertEquals(1, lines.size)
        val line = lines.single()
        assertEquals("Hello world again", line.text)
        assertEquals(listOf("Hello", "world", "again"), line.words.map { it.text })
        assertEquals(10_000L, line.words[0].startMs)
        assertEquals(10_500L, line.words[0].endMs)
        assertEquals(10_500L, line.words[1].startMs)
    }

    @Test
    fun parseLrc_multiTimestampA2ChorusAnchorsLeadingWordToMatchingTimestamp() {
        val chorus = """
            [00:10.00][00:40.00]Hello <00:40.50>world <00:41.00>
        """.trimIndent()
        val lines = SyncedLyricsParser.parseLrc(chorus)
        assertEquals(2, lines.size)
        assertEquals(10_000L, lines[0].startMs)
        assertEquals(10_000L, lines[0].words[0].startMs)
        assertEquals(10_500L, lines[0].words[0].endMs)
        assertEquals(10_500L, lines[0].words[1].startMs)
        assertEquals(11_000L, lines[0].words[1].endMs)

        assertEquals(40_000L, lines[1].startMs)
        assertEquals(40_000L, lines[1].words[0].startMs)
        assertEquals(40_500L, lines[1].words[0].endMs)
        assertEquals(40_500L, lines[1].words[1].startMs)
        assertEquals(41_000L, lines[1].words[1].endMs)
    }

    @Test
    fun stripHeaderCredits_removesProviderTitleAndCreditHeaderLines() {
        val lines = listOf(
            LyricLine(startMs = 0L, endMs = 1_000L, text = "Stuck - LANY"),
            LyricLine(
                startMs = 1_000L,
                endMs = 2_000L,
                text = "Lyrics by： Paul Jason Klein/Steph Jones/David Hodges",
            ),
            LyricLine(
                startMs = 2_000L,
                endMs = 3_000L,
                text = "Composed by： Paul Jason Klein/Steph Jones/David Hodges",
            ),
            LyricLine(startMs = 11_000L, endMs = 14_000L, text = "Take a deep breath"),
            LyricLine(startMs = 14_000L, endMs = 17_000L, text = "Drive around town"),
            LyricLine(startMs = 17_000L, endMs = 20_000L, text = "Let the credits roll"),
        )

        val stripped = SyncedLyricsParser.stripHeaderCredits(lines, title = "Stuck", artist = "LANY")

        assertEquals(
            listOf("Take a deep breath", "Drive around town", "Let the credits roll"),
            stripped.map { it.text },
        )
    }

    @Test
    fun stripHeaderCredits_removesCreditVariantsWithPlainAndFullwidthColons() {
        val credits = listOf(
            "Lyrics by: A Writer",
            "Music by： A Composer",
            "Words by: A Writer",
            "Arranged by： An Arranger",
            "Produced by: A Producer",
        )
        val lines = credits.mapIndexed { idx, text ->
            LyricLine(startMs = idx * 1_000L, endMs = (idx + 1) * 1_000L, text = text)
        } + listOf(
            LyricLine(startMs = 10_000L, endMs = 13_000L, text = "First real line"),
            LyricLine(startMs = 13_000L, endMs = 16_000L, text = "Second real line"),
            LyricLine(startMs = 16_000L, endMs = 19_000L, text = "Third real line"),
            LyricLine(startMs = 19_000L, endMs = 22_000L, text = "Fourth real line"),
        )

        val stripped = SyncedLyricsParser.stripHeaderCredits(lines, title = "Song", artist = "Artist")

        assertEquals(
            listOf("First real line", "Second real line", "Third real line", "Fourth real line"),
            stripped.map { it.text },
        )
    }

    @Test
    fun stripHeaderCredits_keepsRealLyricLinesThatResembleCredits() {
        val lines = listOf(
            LyricLine(startMs = 0L, endMs = 3_000L, text = "She wrote lyrics by the river"),
            LyricLine(startMs = 3_000L, endMs = 6_000L, text = "Lyrics by the river, we sang all night"),
            LyricLine(startMs = 6_000L, endMs = 9_000L, text = "Composed by the firelight, I found my name"),
            LyricLine(startMs = 9_000L, endMs = 12_000L, text = "Stuck - LANY"),
            LyricLine(startMs = 12_000L, endMs = 15_000L, text = "Take a deep breath"),
        )

        val stripped = SyncedLyricsParser.stripHeaderCredits(lines, title = "Stuck", artist = "LANY")

        // No colon after the credit-like phrases, and the title/artist line is
        // not the opening line, so nothing is removed.
        assertEquals(lines.map { it.text }, stripped.map { it.text })
    }

    @Test
    fun parseLrc_appliesOffsetHeaderTagAndClampsAtZero() {
        val raw = """
            [offset:+500]
            [00:01.00]First line
            [00:00.20]Very early
        """.trimIndent()
        val lines = SyncedLyricsParser.parseLrc(raw)
        assertEquals(2, lines.size)
        assertEquals(0L, lines[0].startMs)
        assertEquals("Very early", lines[0].text)
        assertEquals(500L, lines[1].startMs)
        assertEquals("First line", lines[1].text)
    }

    @Test
    fun parseQrc_linearScannerAvoidsQuadraticReDoSOnLongMalformedLines() {
        val payloads = listOf(
            "[0,1000]" + "a".repeat(60_000),
            "[0,1000]" + "a".repeat(60_000) + "(notdigits)",
            "[0,1000]" + "(".repeat(60_000),
        )
        for (payload in payloads) {
            val start = System.currentTimeMillis()
            val parsed = SyncedLyricsParser.parseProviderPayload(payload)
            val elapsed = System.currentTimeMillis() - start
            assertTrue("QRC parsing on 60KB malformed line must stay linear (<500ms), took ${elapsed}ms", elapsed < 500L)
            assertEquals(1, parsed.size)
        }
    }
}
