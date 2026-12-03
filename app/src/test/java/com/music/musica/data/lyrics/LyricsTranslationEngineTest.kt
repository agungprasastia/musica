package com.music.musica.data.lyrics

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class LyricsTranslationEngineTest {

    @Test
    fun romanize_fastExitsAlreadyRomanizedForPureLatinLines() = runTest {
        var calls = 0
        val engine = LyricsTranslationEngine(
            translateBatchTransport = { _, _, _, _ ->
                calls++
                null
            },
        )
        val lines = listOf(LyricLine(1_000L, 3_000L, "Let down and hanging around"))
        val outcome = engine.romanize("vid1", lines)
        assertTrue(outcome is LyricsTranslationOutcome.AlreadyRomanized)
        assertEquals(0, calls)
    }

    @Test
    fun translate_preservesTimingSourceBackgroundAndUsesGzipDiskCache() = runTest {
        val tmpDir = Files.createTempDirectory("musica_tr_test").toFile()
        try {
            var networkCalls = 0
            val origLine = LyricLine(
                startMs = 2_000L,
                endMs = 6_000L,
                text = "夜に駆ける",
                words = listOf(LyricWord(2_000L, 6_000L, "夜に駆ける", trailingSpace = false)),
                sungUntilMs = 6_000L,
                background = LyricLine(4_000L, 6_000L, "(走る)", isBackgroundVocal = true),
            )
            val lines = listOf(
                LyricLine(0L, 2_000L, ""), // gap
                origLine,
            )

            val transport: suspend (String, String, String, String) -> LyricsTranslationEngine.TranslateBatchResponse =
                { text, _, _, _ ->
                    networkCalls++
                    val out = text
                        .replace("夜に駆ける", "Racing into the night")
                        .replace("走る", "Running")
                    LyricsTranslationEngine.TranslateBatchResponse(
                        translatedText = out,
                        romanizedText = "",
                        detectedSourceLang = "ja",
                    )
                }

            val engine1 = LyricsTranslationEngine(cacheDir = tmpDir, translateBatchTransport = transport)
            val res1 = engine1.translate("vid_jp", lines, targetLanguageCode = "en", targetDisplayName = "English")
            assertTrue(res1 is LyricsTranslationOutcome.Success)
            val translated = (res1 as LyricsTranslationOutcome.Success).lines
            assertEquals(2, translated.size)
            assertTrue(translated[0].isGap)
            assertEquals("Racing into the night", translated[1].text)
            assertSame(origLine, translated[1].timingSource)
            assertEquals("Running", translated[1].background?.text)
            assertEquals(1, networkCalls)

            // Fresh engine reading same disk cache hits 0 network calls
            val engine2 = LyricsTranslationEngine(cacheDir = tmpDir, translateBatchTransport = transport)
            val res2 = engine2.translate("vid_jp", lines, targetLanguageCode = "en", targetDisplayName = "English")
            assertTrue(res2 is LyricsTranslationOutcome.Success)
            assertEquals("Racing into the night", (res2 as LyricsTranslationOutcome.Success).lines[1].text)
            assertEquals(1, networkCalls)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun normalizeLanguageTag_handlesLegacyAndChineseScripts() {
        assertEquals("id", LyricsTranslationEngine.normalizeLanguageTag("in-ID"))
        assertEquals("he", LyricsTranslationEngine.normalizeLanguageTag("iw"))
        assertEquals("zh-TW", LyricsTranslationEngine.normalizeLanguageTag("zh-Hant-TW"))
        assertEquals("zh-CN", LyricsTranslationEngine.normalizeLanguageTag("zh-CN"))
    }

    @Test
    fun splitDelimitedSlots_recoversWhenTranslateDropsOpeningOrClosingPuaMarker() {
        val engine = LyricsTranslationEngine()
        val fallback = listOf("One day", "A chemical reaction", "Hysterical and useless")
        val mangledResponse =
            "\uE0000000\uE001Suatu hari\n" +
                "0001\uE001Reaksi kimia\n" +
                "\uE0000002 Histeris dan tidak berguna"

        val parsed = engine.splitDelimitedSlots(mangledResponse, fallback)
        assertEquals(
            listOf("Suatu hari", "Reaksi kimia", "Histeris dan tidak berguna"),
            parsed,
        )
    }

    @Test
    fun romanize_returnsFailureWithoutCachingWhenEndpointReturnsBlankOrUnchangedText() = runTest {
        val tmpDir = Files.createTempDirectory("musica_rom_fail").toFile()
        try {
            var calls = 0
            val engine = LyricsTranslationEngine(
                cacheDir = tmpDir,
                translateBatchTransport = { text, _, _, _ ->
                    calls++
                    // Endpoint echoes back non-Latin script unchanged without transliteration
                    LyricsTranslationEngine.TranslateBatchResponse(
                        translatedText = "",
                        romanizedText = text,
                        detectedSourceLang = "ja",
                    )
                },
            )
            val lines = listOf(LyricLine(1_000L, 4_000L, "夜に駆ける"))
            val first = engine.romanize("vid_jp_fail", lines)
            assertTrue(first is LyricsTranslationOutcome.Failure)
            assertEquals(1, calls)

            // Must NOT have cached the failed result; retrying invokes transport again
            val second = engine.romanize("vid_jp_fail", lines)
            assertTrue(second is LyricsTranslationOutcome.Failure)
            assertEquals(2, calls)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun splitDelimitedSlots_returnsNullInsteadOfShiftingWhenGoogleMergesLines() = runTest {
        val engine = LyricsTranslationEngine(maxBatchAttempts = 1, retryDelayMs = 0L)
        val fallback = listOf("Line one", "Line two", "Line three", "Line four")
        // Only 2 of 4 markers survived and lines were merged — old code shifted slots positionally
        val mergedOutput = "\uE0000000\uE001Baris satu dua\n\uE0000002\uE001Baris tiga empat"
        assertNull(
            "Mismatched slot count must fail cleanly instead of shifting lines onto wrong timestamps",
            engine.splitDelimitedSlots(mergedOutput, fallback),
        )
    }

    @Test
    fun translate_retriesOnlyFailedBatchInsteadOfFailingWholeSong() = runTest {
        // Build enough lines (> 3,500 chars) to force 2 separate translation batches
        val lines = (0 until 45).map { idx ->
            LyricLine(
                startMs = idx * 2_000L,
                endMs = (idx + 1) * 2_000L,
                text = "Original lyric line $idx " + "x".repeat(90),
            )
        }
        val attemptsByBatch = java.util.concurrent.ConcurrentHashMap<Int, java.util.concurrent.atomic.AtomicInteger>()
        val engine = LyricsTranslationEngine(
            maxBatchAttempts = 3,
            retryDelayMs = 0L,
            translateBatchTransport = { joined, _, _, _ ->
                val batchIndex = if (joined.lineSequence().first().contains("Original lyric line 0 ")) 0 else 1
                val attempt = attemptsByBatch
                    .computeIfAbsent(batchIndex) { java.util.concurrent.atomic.AtomicInteger(0) }
                    .incrementAndGet()

                // Fail the 2nd batch on its 1st attempt; 1st batch succeeds immediately
                if (batchIndex == 1 && attempt == 1) {
                    return@LyricsTranslationEngine null
                }
                LyricsTranslationEngine.TranslateBatchResponse(
                    translatedText = joined.replace("Original lyric line", "Baris lirik"),
                    romanizedText = "",
                    detectedSourceLang = "en",
                )
            },
        )

        val outcome = engine.translate("vid_multi_batch", lines, targetLanguageCode = "id", targetDisplayName = "Indonesian")
        assertTrue("Expected Success after single-batch retry, got $outcome", outcome is LyricsTranslationOutcome.Success)
        val translated = (outcome as LyricsTranslationOutcome.Success).lines
        assertEquals(lines.size, translated.size)
        assertTrue(translated.first().text.startsWith("Baris lirik 0 "))
        assertTrue(translated.last().text.startsWith("Baris lirik 44 "))
        assertEquals("Expected 2 batches", 2, attemptsByBatch.size)
        assertEquals("Healthy first batch must not be re-requested", 1, attemptsByBatch[0]?.get())
        assertEquals("Failed second batch must retry once and succeed", 2, attemptsByBatch[1]?.get())
    }

    @Test
    fun buildGoogleInputToolsRequest_sendsPayloadInPostFormBodyNotUrlQuery() {
        val engine = LyricsTranslationEngine()
        val largePayload = (0 until 120).joinToString("\n") { "tera hone laga hoon line $it" }
        val req = engine.buildGoogleInputToolsRequest(largePayload, "hi")

        assertEquals("POST", req.method)
        assertEquals("https://inputtools.google.com/request", req.url.toString())
        assertNull("Input Tools URL must not carry text in query string (avoids HTTP 414)", req.url.query)
        val body = req.body as okhttp3.FormBody
        val fields = (0 until body.size).associate { i -> body.name(i) to body.value(i) }
        assertEquals(largePayload, fields["text"])
        assertEquals("hi-t-i0-und", fields["itc"])
        assertEquals("utf-8", fields["ie"])
    }

    @Test
    fun splitDelimitedSlots_handlesDevanagariArabicDigitsAndChineseDoubleMarker() {
        val engine = LyricsTranslationEngine()
        val fallback = listOf("line 1", "line 2", "line 3")

        val devanagari = "\uE000००००\uE001तेरा होने लगा हूँ\n\uE000०००१\uE001खोने लगा हूँ\n\uE000०००२\uE001जब से मिला हूँ"
        assertEquals(
            listOf("तेरा होने लगा हूँ", "खोने लगा हूँ", "जब से मिला हूँ"),
            engine.splitDelimitedSlots(devanagari, fallback),
        )

        val arabicIndic = "\uE000٠٠٠٠\uE001السطر الأول\n٠٠٠١\uE001السطر الثاني\n\uE000٠٠٠٢ السطر الثالث"
        assertEquals(
            listOf("السطر الأول", "السطر الثاني", "السطر الثالث"),
            engine.splitDelimitedSlots(arabicIndic, fallback),
        )

        val chineseDoubleOpen = "\uE0000000\uE000第一行\n\uE0000001\uE000第二行\n\uE0000002\uE000第三行"
        assertEquals(
            listOf("第一行", "第二行", "第三行"),
            engine.splitDelimitedSlots(chineseDoubleOpen, fallback),
        )
    }
}
