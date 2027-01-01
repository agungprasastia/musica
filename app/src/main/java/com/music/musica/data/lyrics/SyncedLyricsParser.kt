package com.music.musica.data.lyrics

import com.music.musica.core.network.HttpClients
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Full-featured lyrics parser & post-processor supporting:
 * - Apple Music TTML (word/syllable spans, `ttm:role="x-bg"` background vocals, `ttm:agent` duets)
 * - Standard LRC & Enhanced LRC A2 (`<mm:ss.xx>` word/syllable stamps, HTML entities, closing gaps)
 * - QQ QRC & NetEase YRC karaoke formats (`[lineStart,lineDur](start,dur)text`)
 * - Nested provider JSON envelopes & Genius plain text with `[Section]` headers
 * - Post-processing: CJK/Thai-aware syllable gluing, duet alternating alignment + mostly-right
 *   safeguard, trailing `(...)` background vocal extraction, `>= 4s` instrumental break insertion,
 *   and strict catalog title/artist/version query cleaning.
 */
object SyncedLyricsParser {

    data class TimedRun(
        val startMs: Long,
        val endMs: Long,
        val text: String,
    )

    private val LINE_TAG_REGEX = Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val LRC_OFFSET_TAG_REGEX = Regex("""(?i)^\[offset:\s*([+-]?\d+)\s*]$""")
    private val WORD_TAG_REGEX = Regex("""<(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?>([^<]*)""")
    private val QRC_LINE_REGEX = Regex("""^\[(\d+),(\d+)](.+)$""", RegexOption.MULTILINE)
    private val QRC_TIMING_TOKEN = Regex("""\((\d+),(\d+)(?:,\d+)?\)""")
    private val QRC_LYRIC_CONTENT_ATTR = Regex("""LyricContent="([^"]+)"""")

    private val BRACKET_FEAT_REGEX = Regex("""(?i)\s*[\[(](?:feat\.?|ft\.?|featuring|with)\s+[^)\]]+[)\]]""")
    private val TRAILING_FEAT_REGEX = Regex("""(?i)\s+(?:feat\.?|ft\.?|featuring)\s+.+$""")
    private val PACKAGING_TAG_REGEX = Regex(
        """(?i)\s*[\[(](?:official\s*(?:music\s*)?(?:video|audio|visualizer|lyric\s*video|mv)?|music\s*video|lyric\s*video|audio|visualizer|mv|hd|hq|4k|full\s*song|explicit|clean)[\])]""",
    )
    private val TRAILING_EDITION_SUFFIX_REGEX = Regex(
        """(?i)\s+-\s+(?:(?:\d{4}\s+)?remaster(?:ed)?(?:\s+\d{4})?|(?:super\s+)?deluxe(?:\s+edition)?|anniversary(?:\s+edition)?|expanded(?:\s+edition)?|special\s+edition|bonus\s+track(?:\s+version)?|mono|stereo|explicit|clean).*$""",
    )
    private val TOPIC_SUFFIX_REGEX = Regex("""(?i)\s*-\s*topic$""")
    private val HTML_HEX_ENTITY = Regex("""&#x([0-9a-fA-F]{1,6});""")
    private val HTML_DEC_ENTITY = Regex("""&#(\d{1,7});""")
    private val HTML_DOCUMENT_REGEX = Regex("""(?i)<!doctype\s+html|<html[\s>]|<head[\s>]|<body[\s>]|<script[\s>]|<style[\s>]""")
    private val ERROR_PHRASE_REGEX = Regex(
        """(?i)\b(?:lyrics?\s+(?:not\s+found|unavailable)|no\s+lyrics\s+(?:found|available)|just\s+a\s+moment|access\s+denied|bad\s+gateway|service\s+unavailable|rate\s+limit(?:ed)?|too\s+many\s+requests|cloudflare|404\s+not\s+found|502\s+bad\s+gateway|503\s+service\s+unavailable)\b""",
    )
    private val SHORT_ERROR_REGEX = Regex("""(?i)\b(?:error|not\s+found|forbidden|unauthorized|unavailable)\b""")
    private val CREDIT_LINE_REGEX = Regex("""^(?:作词|作曲|编曲|制作人|混音|母带|词|曲|演唱|歌手|lyricist|composer|arranger|producer|songwriter|(?:lyrics|music|words|composed|arranged|produced|written|mixed|mastered)\s+by)\s*[:：].+$""", RegexOption.IGNORE_CASE)
    private val INSTRUMENTAL_NOTICE_REGEX = Regex("""纯音乐.*欣赏|instrumental\s+only|no\s+lyrics\s+available""", RegexOption.IGNORE_CASE)
    private val SECTION_HEADER_REGEX = Regex("""^\[[^\]]{1,58}]$""")
    private val LRC_METADATA_TAG_REGEX = Regex("""^\[[A-Za-z]{2,12}:.*]$""")

    private val VERSION_WORDS = setOf(
        "live", "remix", "remixed", "mix", "acoustic", "sped", "slowed", "nightcore", "reverb",
        "instrumental", "karaoke", "cappella", "acapella", "demo", "unplugged", "radio", "edit",
        "extended", "stripped", "piano", "orchestral", "cover", "lofi", "version",
    )

    const val MIN_GAP_MS = 4_000L
    private const val TAIL_WORD_MS = 800L
    private const val MAX_UNMARKED_TAIL_MS = 6_000L
    private const val MOSTLY_RIGHT_RATIO = 0.85f

    // ---- Query Cleaning & Catalog Match Helpers -----------------------------

    fun cleanTitleForLyrics(raw: String): String {
        var s = raw.trim()
        s = BRACKET_FEAT_REGEX.replace(s, "")
        s = PACKAGING_TAG_REGEX.replace(s, "")
        s = TRAILING_FEAT_REGEX.replace(s, "")
        return s.replace(Regex("""\s{2,}"""), " ").trim()
    }

    fun cleanArtistForLyrics(raw: String): String =
        TOPIC_SUFFIX_REGEX.replace(raw.trim(), "").trim()

    fun normalizeCore(raw: String): String {
        val cleaned = cleanTitleForLyrics(raw)
            .replace(TRAILING_EDITION_SUFFIX_REGEX, "")
            .replace(Regex("""[\[(][^)\]]*[)\]]"""), " ")
            .lowercase(Locale.ROOT)
        return Normalizer.normalize(cleaned, Normalizer.Form.NFD)
            .filter { it.isLetterOrDigit() }
    }

    fun extractVersionWords(raw: String): Set<String> {
        val tokens = raw.lowercase(Locale.ROOT)
            .split(Regex("""[^a-z0-9]+"""))
            .filter { it in VERSION_WORDS }
        return tokens.toSet()
    }

    fun splitArtistsNormalized(raw: String): Set<String> =
        raw.split(Regex("""(?i)\s*(?:,|&|/|;|\bx\b|\bfeat\.?\b|\bft\.?\b|\band\b)\s*"""))
            .map { Normalizer.normalize(it.lowercase(Locale.ROOT), Normalizer.Form.NFD).filter { ch -> ch.isLetterOrDigit() } }
            .filter { it.isNotEmpty() }
            .toSet()

    fun matchesCatalogCandidate(
        queryTitle: String,
        queryArtist: String,
        queryDurationMs: Long,
        candTitle: String,
        candArtist: String,
        candDurationMs: Long,
        maxDurationDeltaMs: Long = 3_000L,
    ): Boolean {
        val qCore = normalizeCore(queryTitle.substringBefore(" - ").ifBlank { queryTitle })
        val cCore = normalizeCore(candTitle.substringBefore(" - ").ifBlank { candTitle })
        if (qCore.isEmpty() || qCore != cCore) return false
        if (extractVersionWords(queryTitle) != extractVersionWords(candTitle)) return false
        val qArtists = splitArtistsNormalized(cleanArtistForLyrics(queryArtist))
        val cArtists = splitArtistsNormalized(cleanArtistForLyrics(candArtist))
        if (qArtists.isNotEmpty() && cArtists.isNotEmpty()) {
            val shared = qArtists.any { qa ->
                cArtists.any { ca ->
                    qa == ca || (qa.length >= 3 && ca.length >= 3 && (qa.contains(ca) || ca.contains(qa)))
                }
            }
            if (!shared) return false
        }
        if (queryDurationMs > 0L && candDurationMs > 0L) {
            if (abs(queryDurationMs - candDurationMs) > maxDurationDeltaMs) return false
        }
        return true
    }

    // ---- Envelope Unwrapper -------------------------------------------------

    /**
     * Unwraps provider payloads (raw TTML, QRC/YRC, Enhanced LRC, standard LRC, or nested JSON
     * envelopes) into parsed [LyricLine]s.
     */
    fun parseProviderPayload(raw: String): List<LyricLine> {
        val stripped = stripBomAndFences(raw)
        if (stripped.isEmpty()) return emptyList()

        if (stripped.startsWith('{') || stripped.startsWith('[')) {
            val root = runCatching { HttpClients.json.parseToJsonElement(stripped) }.getOrNull()
            if (root is JsonObject || root is JsonArray) {
                return unwrapJsonPayload(root, depth = 0)
            }
        }

        val unescaped = if (stripped.contains("&lt;tt", ignoreCase = true)) {
            decodeHtmlEntities(stripped)
        } else {
            stripped
        }

        if ((unescaped.contains("<tt", ignoreCase = true) && unescaped.contains("<p", ignoreCase = true)) ||
            unescaped.contains("http://www.w3.org/ns/ttml", ignoreCase = true)
        ) {
            return parseTtml(unescaped)
        }
        if (unescaped.contains("LyricContent=") || QRC_LINE_REGEX.containsMatchIn(unescaped)) {
            val karaoke = parseKaraokeLrc(unescaped)
            if (karaoke.isNotEmpty()) return karaoke
        }
        if (looksLikeHtmlPayload(unescaped)) {
            return emptyList()
        }
        if (LINE_TAG_REGEX.containsMatchIn(unescaped)) {
            val lrc = parseLrc(unescaped)
            if (lrc.isNotEmpty()) return lrc
        }
        if (looksLikeErrorPayload(unescaped)) {
            return emptyList()
        }
        return parsePlainText(unescaped)
            .filterNot { LRC_METADATA_TAG_REGEX.matches(it.text) }
    }

    private fun looksLikeHtmlPayload(text: String): Boolean {
        val trimmed = text.trimStart()
        if (trimmed.startsWith("<")) return true
        return HTML_DOCUMENT_REGEX.containsMatchIn(trimmed)
    }

    private fun looksLikeErrorPayload(text: String): Boolean {
        val nonBlankLines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (nonBlankLines.isEmpty()) return true
        if (ERROR_PHRASE_REGEX.containsMatchIn(text)) return true
        if (nonBlankLines.size <= 4 && nonBlankLines.all { it.length <= 160 } && SHORT_ERROR_REGEX.containsMatchIn(text)) {
            return true
        }
        return false
    }

    private fun unwrapJsonPayload(element: JsonElement, depth: Int): List<LyricLine> {
        if (depth > 5) return emptyList()
        when (element) {
            is JsonPrimitive -> {
                val text = element.contentOrNull?.trim().orEmpty()
                if (text.isEmpty() || text.startsWith("http://") || text.startsWith("https://")) return emptyList()
                return parseProviderPayload(text)
            }
            is JsonObject -> {
                if ((element["isError"] as? JsonPrimitive)?.booleanOrNull == true) return emptyList()
                if ((element["ok"] as? JsonPrimitive)?.booleanOrNull == false) return emptyList()
                if ((element["success"] as? JsonPrimitive)?.booleanOrNull == false) return emptyList()
                val err = (element["error"] as? JsonPrimitive)?.contentOrNull
                if (!err.isNullOrBlank()) return emptyList()

                val priorityKeys = listOf(
                    "ttml", "ttmlContent", "richSyncLyrics", "syncedLyrics",
                    "lyrics", "lrc", "content", "data", "result", "response", "plainLyrics", "text",
                )
                for (key in priorityKeys) {
                    val child = element[key] ?: continue
                    val parsed = unwrapJsonPayload(child, depth + 1)
                    if (parsed.isNotEmpty()) return parsed
                }
            }
            is JsonArray -> {
                // Attempt structured line objects (`{ time/startTimeMs, text/words }`)
                val structured = element.mapNotNull { item ->
                    val obj = item as? JsonObject ?: return@mapNotNull null
                    val text = (obj["text"] as? JsonPrimitive)?.contentOrNull
                        ?: (obj["words"] as? JsonPrimitive)?.contentOrNull
                        ?: (obj["line"] as? JsonPrimitive)?.contentOrNull
                        ?: return@mapNotNull null
                    val startMs = (obj["time"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
                        ?: (obj["startTimeMs"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
                        ?: 0L
                    val durMs = (obj["duration"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
                    val endMs = (obj["endTimeMs"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
                        ?: durMs?.let { startMs + it }
                    val clean = text.trim()
                    if (clean.isEmpty()) null
                    else LyricLine(
                        startMs = startMs,
                        endMs = (endMs ?: (startMs + 4_000L)).coerceAtLeast(startMs),
                        text = clean,
                        sungUntilMs = endMs?.takeIf { it > startMs },
                    )
                }
                if (structured.isNotEmpty()) {
                    return if (structured.any { it.startMs > 0L }) {
                        normalizeEndTimes(structured.sortedBy { it.startMs })
                    } else {
                        structured
                    }
                }
                for (item in element) {
                    val parsed = unwrapJsonPayload(item, depth + 1)
                    if (parsed.isNotEmpty()) return parsed
                }
            }
        }
        return emptyList()
    }

    // ---- LRC & Enhanced LRC A2 Parser ---------------------------------------

    private data class PendingLrcLine(
        val startMs: Long,
        val text: String,
        val words: List<LyricWord>,
        val hasExplicitEnd: Boolean,
        val explicitEndMs: Long?,
    )

    private data class ParsedEnhancedWords(
        val words: List<LyricWord>,
        val hasExplicitClosingTag: Boolean,
    )

    fun parseLrc(raw: String): List<LyricLine> {
        if (raw.isBlank()) return emptyList()
        val pending = mutableListOf<PendingLrcLine>()
        val closingMarks = mutableListOf<Long>()
        var lrcOffsetMs = 0L

        raw.lineSequence().forEach { rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) return@forEach

            LRC_OFFSET_TAG_REGEX.matchEntire(trimmed)?.let { m ->
                lrcOffsetMs = (m.groupValues[1].toLongOrNull() ?: 0L).coerceIn(-60_000L, 60_000L)
                return@forEach
            }

            val firstMatch = LINE_TAG_REGEX.find(trimmed) ?: return@forEach
            if (firstMatch.range.first != 0) return@forEach
            val lineMatches = generateSequence(firstMatch) { prev ->
                LINE_TAG_REGEX.find(trimmed, prev.range.last + 1)?.takeIf {
                    trimmed.substring(prev.range.last + 1, it.range.first).isBlank()
                }
            }.toList()

            val contentStart = lineMatches.last().range.last + 1
            val rawBody = decodeHtmlEntities(trimmed.substring(contentStart)).trim()

            // Bare timestamp line acts as explicit end-of-phrase / instrumental gap marker
            if (rawBody.isEmpty()) {
                lineMatches.forEach { m ->
                    closingMarks += (toMillis(m.groupValues[1], m.groupValues[2], m.groupValues[3]) - lrcOffsetMs)
                        .coerceAtLeast(0L)
                }
                return@forEach
            }

            val rawLineTimes = lineMatches.map { m ->
                toMillis(m.groupValues[1], m.groupValues[2], m.groupValues[3])
            }
            val enhanced = parseEnhancedWordsWithEnd(rawBody, lineTimes = rawLineTimes)
            val cleanText = if (enhanced.words.isNotEmpty()) {
                buildWordText(enhanced.words)
            } else {
                rawBody
            }
            if (cleanText.isEmpty()) return@forEach

            val firstWordStart = enhanced.words.firstOrNull()?.startMs
            val anchorMs = if (firstWordStart != null && rawLineTimes.size > 1) {
                rawLineTimes.minByOrNull { abs(it - firstWordStart) } ?: rawLineTimes.first()
            } else {
                rawLineTimes.first()
            }

            rawLineTimes.forEach { rawStartMs ->
                val startMs = (rawStartMs - lrcOffsetMs).coerceAtLeast(0L)
                val shiftedWords = if (enhanced.words.isEmpty()) {
                    emptyList()
                } else {
                    val deltaMs = (rawStartMs - anchorMs) - lrcOffsetMs
                    if (deltaMs == 0L) enhanced.words else shiftWords(enhanced.words, deltaMs)
                }
                val explicitEnd = if (enhanced.hasExplicitClosingTag) {
                    shiftedWords.lastOrNull()?.endMs?.takeIf { it > startMs }
                } else {
                    null
                }
                pending += PendingLrcLine(
                    startMs = startMs,
                    text = cleanText,
                    words = shiftedWords,
                    hasExplicitEnd = explicitEnd != null,
                    explicitEndMs = explicitEnd,
                )
            }
        }

        val sorted = pending.sortedBy { it.startMs }
        val sortedMarks = closingMarks.sorted()

        val built = sorted.mapIndexed { idx, entry ->
            val nextStart = sorted.getOrNull(idx + 1)?.startMs
            val closingMark = sortedMarks.firstOrNull { mark ->
                mark > entry.startMs && (nextStart == null || mark <= nextStart)
            }

            val explicitEnd = when {
                closingMark != null && entry.explicitEndMs != null -> minOf(closingMark, entry.explicitEndMs)
                closingMark != null -> closingMark
                entry.explicitEndMs != null -> entry.explicitEndMs
                else -> null
            }

            val resolvedEnd = when {
                explicitEnd != null -> explicitEnd.coerceAtLeast(entry.startMs)
                entry.words.isNotEmpty() -> {
                    // No explicit end: the last word runs until the next line begins (bounded so a
                    // long instrumental never sweeps a single word across 30s), else a short beat.
                    val lastWord = entry.words.last()
                    val floor = maxOf(lastWord.endMs, lastWord.startMs + 1L)
                    if (nextStart != null && nextStart > lastWord.startMs) {
                        minOf(nextStart, lastWord.startMs + MAX_UNMARKED_TAIL_MS).coerceAtLeast(floor)
                    } else {
                        maxOf(floor, lastWord.startMs + TAIL_WORD_MS)
                    }
                }
                nextStart != null && nextStart > entry.startMs -> nextStart
                else -> entry.startMs + 4_000L
            }

            val finalWords = if (entry.words.isEmpty()) {
                emptyList()
            } else {
                val lastIdx = entry.words.lastIndex
                val lastWord = entry.words[lastIdx]
                val needsTailFix = !entry.hasExplicitEnd ||
                    (closingMark != null && closingMark < lastWord.endMs) ||
                    lastWord.endMs <= lastWord.startMs
                if (needsTailFix) {
                    val newLastEnd = resolvedEnd.coerceAtLeast(lastWord.startMs)
                    val fixedSyllables = if (lastWord.syllables.isEmpty()) {
                        emptyList()
                    } else {
                        lastWord.syllables.mapIndexed { sIdx, syl ->
                            if (sIdx == lastWord.syllables.lastIndex) {
                                syl.copy(endMs = newLastEnd.coerceAtLeast(syl.startMs))
                            } else {
                                syl
                            }
                        }
                    }
                    entry.words.toMutableList().apply {
                        this[lastIdx] = lastWord.copy(endMs = newLastEnd, syllables = fixedSyllables)
                    }
                } else {
                    entry.words
                }
            }

            LyricLine(
                startMs = entry.startMs,
                endMs = resolvedEnd.coerceAtLeast(entry.startMs),
                text = entry.text,
                words = finalWords,
                sungUntilMs = explicitEnd?.takeIf { it > entry.startMs },
            )
        }

        return normalizeEndTimes(built)
    }

    private fun shiftWords(words: List<LyricWord>, deltaMs: Long): List<LyricWord> =
        words.map { w ->
            val newStart = (w.startMs + deltaMs).coerceAtLeast(0L)
            val newEnd = (w.endMs + deltaMs).coerceAtLeast(newStart)
            val newSyllables = if (w.syllables.isEmpty()) {
                emptyList()
            } else {
                w.syllables.map { s ->
                    val sStart = (s.startMs + deltaMs).coerceAtLeast(0L)
                    val sEnd = (s.endMs + deltaMs).coerceAtLeast(sStart)
                    s.copy(startMs = sStart, endMs = sEnd)
                }
            }
            w.copy(startMs = newStart, endMs = newEnd, syllables = newSyllables)
        }

    // ---- QQ QRC / NetEase YRC Karaoke Parser --------------------------------

    fun parseKaraokeLrc(raw: String): List<LyricLine> {
        if (raw.isBlank()) return emptyList()
        val unwrapped = QRC_LYRIC_CONTENT_ATTR.find(raw)?.groupValues?.get(1)?.let(::decodeHtmlEntities) ?: raw
        val lines = mutableListOf<LyricLine>()

        unwrapped.lineSequence().forEach { rawLine ->
            val trimmed = rawLine.trim()
            val match = QRC_LINE_REGEX.matchEntire(trimmed) ?: return@forEach
            val lineStart = match.groupValues[1].toLongOrNull() ?: return@forEach
            val lineDur = match.groupValues[2].toLongOrNull() ?: 0L
            val body = decodeHtmlEntities(match.groupValues[3])
            val lineEnd = (lineStart + lineDur).coerceAtLeast(lineStart)

            val runs = parseQrcRunsLinear(body)

            if (runs.isNotEmpty()) {
                val words = wordsFromRuns(runs, spacingIsExplicit = false)
                val text = buildWordText(words)
                if (text.isNotEmpty()) {
                    lines += LyricLine(
                        startMs = lineStart,
                        endMs = maxOf(lineEnd, words.lastOrNull()?.endMs ?: lineEnd),
                        text = text,
                        words = words,
                        sungUntilMs = maxOf(lineEnd, words.lastOrNull()?.endMs ?: lineEnd).takeIf { it > lineStart },
                    )
                }
            } else {
                val plain = body.trim()
                if (plain.isNotEmpty()) {
                    lines += LyricLine(
                        startMs = lineStart,
                        endMs = lineEnd.coerceAtLeast(lineStart),
                        text = plain,
                        sungUntilMs = lineEnd.takeIf { it > lineStart },
                    )
                }
            }
        }
        return normalizeEndTimes(lines.sortedBy { it.startMs })
    }

    /**
     * Strictly O(N) QRC/YRC token extractor. Anchoring regex matching on literal `'('`
     * avoids quadratic start-index scanning on long malformed lines without timing tags.
     */
    private fun parseQrcRunsLinear(body: String): List<TimedRun> {
        if ('(' !in body) return emptyList()
        val tags = QRC_TIMING_TOKEN.findAll(body).toList()
        if (tags.isEmpty()) return emptyList()

        val prefixRuns = ArrayList<TimedRun>(tags.size)
        val suffixRuns = ArrayList<TimedRun>(tags.size)
        var prefixChars = 0
        var suffixChars = 0

        for (i in tags.indices) {
            val tag = tags[i]
            val start = tag.groupValues[1].toLongOrNull() ?: continue
            val dur = tag.groupValues[2].toLongOrNull() ?: 0L
            val end = (start + dur).coerceAtLeast(start)

            // Prefix format: (start,dur)text
            val afterStart = tag.range.last + 1
            var afterEnd = afterStart
            while (afterEnd < body.length) {
                val c = body[afterEnd]
                if (c == '(' || c == ')' || c == '\r' || c == '\n') break
                afterEnd++
            }
            if (afterEnd > afterStart) {
                val t = body.substring(afterStart, afterEnd)
                prefixChars += t.length
                prefixRuns += TimedRun(start, end, t)
            }

            // Suffix format: text(start,dur)
            val prevLimit = if (i == 0) 0 else tags[i - 1].range.last + 1
            val beforeEnd = tag.range.first
            var beforeStart = beforeEnd
            while (beforeStart > prevLimit) {
                val c = body[beforeStart - 1]
                if (c == '(' || c == ')' || c == '\r' || c == '\n') break
                beforeStart--
            }
            if (beforeEnd > beforeStart) {
                val t = body.substring(beforeStart, beforeEnd)
                suffixChars += t.length
                suffixRuns += TimedRun(start, end, t)
            }
        }

        return when {
            prefixChars >= suffixChars && prefixRuns.isNotEmpty() -> prefixRuns
            suffixRuns.isNotEmpty() -> suffixRuns
            else -> emptyList()
        }
    }

    // ---- Apple Music TTML Parser (Syllables + x-bg + Duet Agents) -----------

    fun parseTtml(raw: String): List<LyricLine> {
        if (raw.isBlank()) return emptyList()
        val doc = runCatching { Jsoup.parse(raw, "", Parser.xmlParser()) }.getOrNull() ?: return emptyList()

        // Map declared <ttm:agent xml:id="..." type="person|group|other">
        val agentTypes = HashMap<String, String>()
        doc.select("ttm|agent, agent").forEach { agent ->
            val id = agent.attrOrLocal("xml:id", "id").takeIf { it.isNotBlank() } ?: return@forEach
            val type = agent.attr("type").lowercase(Locale.ROOT).ifBlank { "person" }
            agentTypes[id] = type
        }

        val rawEntries = mutableListOf<Pair<String?, LyricLine>>()

        doc.select("p").forEach { p ->
            val lineBegin = parseTtmlTimestamp(p.attr("begin")) ?: return@forEach
            val explicitEnd = parseTtmlTimestamp(p.attr("end"))?.coerceAtLeast(lineBegin)
            val lineEnd = explicitEnd ?: (lineBegin + 4_000L)
            val pRole = p.attrOrLocal("ttm:role", "role").lowercase(Locale.ROOT)
            if (pRole == "x-translation" || pRole == "x-roman") return@forEach
            val isBgParagraph = pRole == "x-bg"
            val agentId = p.attrOrLocal("ttm:agent", "agent").takeIf { it.isNotBlank() }

            val leadRuns = mutableListOf<TimedRun>()
            val bgRuns = mutableListOf<TimedRun>()
            val bgPlainText = StringBuilder()
            val pendingLeadPrefix = StringBuilder()
            val pendingBgPrefix = StringBuilder()

            fun appendSeparatorToLast(target: MutableList<TimedRun>) {
                if (target.isNotEmpty() && !target.last().text.endsWith(' ')) {
                    val last = target.removeAt(target.lastIndex)
                    target += last.copy(text = last.text + " ")
                }
            }

            fun collectNodes(parent: Element, inBg: Boolean) {
                for (child: Node in parent.childNodes()) {
                    when (child) {
                        is TextNode -> {
                            val text = child.wholeText
                                .replace('\r', ' ')
                                .replace('\n', ' ')
                                .replace('\t', ' ')
                            if (text.isEmpty()) continue
                            val target = if (inBg) bgRuns else leadRuns
                            if (text.isBlank()) {
                                appendSeparatorToLast(target)
                            } else {
                                if (inBg) bgPlainText.append(text)
                                if (target.isNotEmpty()) {
                                    // Preserve trailing punctuation/spacing attached to the preceding timed span
                                    val last = target.removeAt(target.lastIndex)
                                    val startsWithWs = text.first().isWhitespace()
                                    val endsWithWs = text.last().isWhitespace()
                                    val trimmed = text.trim()
                                    val combined = buildString {
                                        append(last.text)
                                        if (startsWithWs && !last.text.endsWith(' ')) append(' ')
                                        append(trimmed)
                                        if (endsWithWs) append(' ')
                                    }
                                    target += last.copy(text = combined)
                                } else {
                                    // Leading punctuation before the first timed span (e.g. `(` in x-bg)
                                    val prefixBuf = if (inBg) pendingBgPrefix else pendingLeadPrefix
                                    prefixBuf.append(text.trimStart())
                                }
                            }
                        }
                        is Element -> {
                            if (child.tagName().equals("br", ignoreCase = true)) {
                                appendSeparatorToLast(if (inBg) bgRuns else leadRuns)
                                continue
                            }
                            if (!child.tagName().equals("span", ignoreCase = true)) {
                                collectNodes(child, inBg)
                                continue
                            }
                            val role = child.attrOrLocal("ttm:role", "role").lowercase(Locale.ROOT)
                            if (role == "x-translation" || role == "x-roman") continue
                            val childBg = inBg || role == "x-bg"
                            val hasNestedTimedSpan = child.select("span[begin]").any { it !== child }
                            val spanBegin = parseTtmlTimestamp(child.attr("begin"))
                            val spanEnd = parseTtmlTimestamp(child.attr("end"))
                            if (hasNestedTimedSpan) {
                                collectNodes(child, childBg)
                            } else if (spanBegin != null) {
                                val rawText = child.wholeText()
                                    .replace('\r', ' ')
                                    .replace('\n', ' ')
                                    .replace('\t', ' ')
                                val target = if (childBg) bgRuns else leadRuns
                                if (rawText.isBlank()) {
                                    if (rawText.isNotEmpty()) appendSeparatorToLast(target)
                                } else {
                                    val prefixBuf = if (childBg) pendingBgPrefix else pendingLeadPrefix
                                    val finalText = if (prefixBuf.isNotEmpty()) {
                                        val pref = prefixBuf.toString()
                                        prefixBuf.setLength(0)
                                        pref + rawText
                                    } else {
                                        rawText
                                    }
                                    target += TimedRun(
                                        startMs = spanBegin,
                                        endMs = (spanEnd ?: spanBegin).coerceAtLeast(spanBegin),
                                        text = finalText,
                                    )
                                }
                            } else {
                                collectNodes(child, childBg)
                            }
                        }
                    }
                }
            }

            collectNodes(p, inBg = isBgParagraph)

            val leadWords = if (leadRuns.isNotEmpty()) wordsFromRuns(leadRuns, spacingIsExplicit = true) else emptyList()
            val bgWords = if (bgRuns.isNotEmpty()) wordsFromRuns(bgRuns, spacingIsExplicit = true) else emptyList()

            val bgLine = when {
                bgWords.isNotEmpty() -> {
                    val bgText = buildWordText(bgWords)
                    val bgStart = bgWords.first().startMs
                    val bgEnd = bgWords.last().endMs.coerceAtLeast(bgStart)
                    if (bgText.isNotEmpty()) {
                        LyricLine(
                            startMs = bgStart,
                            endMs = bgEnd,
                            text = bgText,
                            words = bgWords,
                            isBackgroundVocal = true,
                            sungUntilMs = bgEnd.takeIf { it > bgStart },
                        )
                    } else null
                }
                bgPlainText.toString().trim().isNotEmpty() -> {
                    LyricLine(
                        startMs = lineBegin,
                        endMs = lineEnd,
                        text = bgPlainText.toString().trim(),
                        isBackgroundVocal = true,
                        sungUntilMs = explicitEnd?.takeIf { it > lineBegin },
                    )
                }
                else -> null
            }

            if (isBgParagraph && leadWords.isEmpty()) {
                // Standalone x-bg <p> element
                val text = bgLine?.text ?: p.text().trim()
                if (text.isNotEmpty()) {
                    rawEntries += agentId to LyricLine(
                        startMs = bgLine?.startMs ?: lineBegin,
                        endMs = bgLine?.endMs ?: lineEnd,
                        text = text,
                        words = bgLine?.words.orEmpty(),
                        isBackgroundVocal = true,
                        sungUntilMs = explicitEnd?.takeIf { it > lineBegin },
                    )
                }
                return@forEach
            }

            val fullLeadText = if (leadWords.isNotEmpty()) {
                buildWordText(leadWords)
            } else {
                // Strip any x-bg/x-translation/x-roman text when falling back to plain <p>
                val clone = p.clone()
                clone.select("span").forEach { sp ->
                    val r = sp.attrOrLocal("ttm:role", "role").lowercase(Locale.ROOT)
                    if (r == "x-bg" || r == "x-translation" || r == "x-roman") sp.remove()
                }
                clone.text().trim()
            }

            if (fullLeadText.isNotEmpty()) {
                rawEntries += agentId to LyricLine(
                    startMs = lineBegin,
                    endMs = lineEnd,
                    text = fullLeadText,
                    words = leadWords,
                    isBackgroundVocal = false,
                    sungUntilMs = explicitEnd?.takeIf { it > lineBegin } ?: leadWords.lastOrNull()?.endMs,
                    background = bgLine,
                )
            }
        }

        val sorted = rawEntries.sortedBy { it.second.startMs }
        val alignments = assignDuetAlignments(
            agents = sorted.map { it.first },
            agentTypes = agentTypes,
        )
        val aligned = sorted.mapIndexed { idx, (_, line) ->
            val align = alignments.getOrElse(idx) { LyricAlignment.START }
            line.copy(
                alignment = align,
                background = line.background?.copy(alignment = align),
            )
        }
        return normalizeEndTimes(aligned)
    }

    // ---- Plain Text & Utility Helpers ---------------------------------------

    fun parsePlainText(raw: String): List<LyricLine> =
        raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { LyricLine(startMs = 0L, endMs = 0L, text = it) }
            .toList()

    /**
     * Glues adjacent [TimedRun]s into [LyricWord]s carrying per-run [LyricSyllable]s when
     * no whitespace separates them, keeping unspaced CJK/Kana/Thai runs individual.
     */
    fun wordsFromRuns(runs: List<TimedRun>, spacingIsExplicit: Boolean): List<LyricWord> {
        if (runs.isEmpty()) return emptyList()
        val anySpaceInLine = runs.any { it.text.any(Char::isWhitespace) }
        val shouldGlue = spacingIsExplicit || anySpaceInLine

        val out = mutableListOf<LyricWord>()
        val curText = StringBuilder()
        val curSyllables = mutableListOf<LyricSyllable>()
        var curStart = 0L
        var curEnd = 0L

        fun flush(trailingSpace: Boolean) {
            val wordStr = curText.toString().trim()
            if (wordStr.isNotEmpty()) {
                val syllables = LyricSyllable.normalized(curSyllables, wordStr.length)
                out += LyricWord(
                    startMs = curStart,
                    endMs = curEnd.coerceAtLeast(curStart),
                    text = wordStr,
                    trailingSpace = trailingSpace,
                    syllables = syllables,
                )
            }
            curText.clear()
            curSyllables.clear()
        }

        for (i in runs.indices) {
            val run = runs[i]
            val raw = run.text
            if (raw.isBlank()) {
                if (curText.isNotEmpty()) flush(trailingSpace = true)
                continue
            }
            val leadingSpace = raw.first().isWhitespace()
            val trailingSpace = raw.last().isWhitespace()
            val piece = raw.trim()
            if (piece.isEmpty()) continue

            val unspacedScript = isUnspacedScript(piece)
            if (leadingSpace && curText.isNotEmpty()) {
                flush(trailingSpace = true)
            }
            if ((!shouldGlue || unspacedScript) && curText.isNotEmpty()) {
                val curIsUnspaced = isUnspacedScript(curText.toString())
                val pieceStartsWithClosingPunct = piece.first() in ",.!?;:)]}"
                flush(trailingSpace = !shouldGlue && !unspacedScript && !curIsUnspaced && !pieceStartsWithClosingPunct)
            }

            val startChar = curText.length
            if (curText.isEmpty()) {
                curStart = run.startMs
                curEnd = run.endMs
            } else {
                curStart = minOf(curStart, run.startMs)
                curEnd = maxOf(curEnd, run.endMs)
            }
            curText.append(piece)
            curSyllables += LyricSyllable(
                startMs = run.startMs,
                endMs = run.endMs.coerceAtLeast(run.startMs),
                startChar = startChar,
                endChar = curText.length,
            )

            if (trailingSpace || !shouldGlue || unspacedScript) {
                val hasNext = i < runs.lastIndex
                val nextPiece = if (hasNext) runs[i + 1].text.trim() else ""
                val nextIsUnspaced = nextPiece.isNotEmpty() && isUnspacedScript(nextPiece)
                val nextStartsWithClosingPunct = nextPiece.firstOrNull()?.let { it in ",.!?;:)]}" } == true
                val addImplicitSpace = !shouldGlue && !unspacedScript && !nextIsUnspaced && !nextStartsWithClosingPunct
                flush(trailingSpace = hasNext && (trailingSpace || addImplicitSpace))
            }
        }
        if (curText.isNotEmpty()) flush(trailingSpace = false)

        // Ensure trailingSpace is false on the final word
        if (out.isNotEmpty() && out.last().trailingSpace) {
            out[out.lastIndex] = out.last().copy(trailingSpace = false)
        }
        return out
    }

    /**
     * Computes duet alignments: alternates side each time the active singer changes (supporting 3+
     * vocalists cleanly), keeps `group` agents on [LyricAlignment.START] without flipping the turn,
     * and flips all lines if `>= 85%` landed on [LyricAlignment.END] (single-voice `other` guard).
     */
    fun assignDuetAlignments(
        agents: List<String?>,
        agentTypes: Map<String, String> = emptyMap(),
    ): List<LyricAlignment> {
        if (agents.isEmpty()) return emptyList()
        val distinctNonGroup = agents.filterNotNull()
            .filter { agentTypes[it] != "group" && it != "v1000" }
            .distinct()
        if (distinctNonGroup.size <= 1) {
            return List(agents.size) { LyricAlignment.START }
        }

        val out = MutableList(agents.size) { LyricAlignment.START }
        var currentSide = LyricAlignment.START
        var lastSinger: String? = null
        var placed = 0
        var rightward = 0

        for (i in agents.indices) {
            val id = agents[i]
            if (id.isNullOrBlank()) {
                out[i] = currentSide
                continue
            }
            val type = agentTypes[id] ?: when {
                id == "v1000" -> "group"
                id == "v2000" -> "other"
                else -> "person"
            }
            if (type == "group") {
                out[i] = LyricAlignment.START
                continue
            }
            if (lastSinger == null) {
                currentSide = if (type == "other") LyricAlignment.END else LyricAlignment.START
                lastSinger = id
            } else if (id != lastSinger) {
                currentSide = if (currentSide == LyricAlignment.START) LyricAlignment.END else LyricAlignment.START
                lastSinger = id
            }
            out[i] = currentSide
            placed++
            if (currentSide == LyricAlignment.END) rightward++
        }

        if (placed > 0 && (rightward.toFloat() / placed.toFloat()) >= MOSTLY_RIGHT_RATIO) {
            return out.map { if (it == LyricAlignment.END) LyricAlignment.START else LyricAlignment.END }
        }
        return out
    }

    /**
     * Splits balanced trailing parenthetical vocals `(...)` (e.g. `"Hold on (hold on)"`) into
     * [LyricLine.background] when no structural `x-bg` is already present. Never splits a whole
     * parenthesized line or mid-word suffixes like `wait(ing)`.
     */
    fun withBackgroundVocals(lines: List<LyricLine>): List<LyricLine> =
        lines.map { line ->
            if (line.isGap || line.background != null || line.isBackgroundVocal) return@map line
            val t = line.text.trimEnd()
            if (!t.endsWith(')')) return@map line
            var depth = 0
            var openIdx = -1
            for (i in t.lastIndex downTo 0) {
                when (t[i]) {
                    ')' -> depth++
                    '(' -> {
                        depth--
                        if (depth == 0) {
                            openIdx = i
                            break
                        }
                    }
                }
            }
            if (openIdx <= 0) return@map line
            if (!t[openIdx - 1].isWhitespace()) return@map line
            val leadPart = t.substring(0, openIdx).trimEnd()
            val bgPart = t.substring(openIdx).trim()
            if (leadPart.isEmpty() || bgPart.length < 3 || !bgPart.any(Char::isLetterOrDigit)) {
                return@map line
            }

            if (line.words.isEmpty()) {
                val bgLine = LyricLine(
                    startMs = line.startMs,
                    endMs = line.endMs,
                    text = bgPart,
                    isBackgroundVocal = true,
                    sungUntilMs = line.sungUntilMs,
                    alignment = line.alignment,
                )
                return@map line.copy(text = leadPart, background = bgLine)
            }

            val splitWordIdx = line.wordSpans.indexOfFirst { it.first >= openIdx }
            if (splitWordIdx <= 0 || splitWordIdx >= line.words.size) return@map line
            val leadWords = line.words.subList(0, splitWordIdx).toMutableList()
            if (leadWords.isNotEmpty()) {
                leadWords[leadWords.lastIndex] = leadWords.last().copy(trailingSpace = false)
            }
            val bgWords = line.words.subList(splitWordIdx, line.words.size)
            val bgStart = bgWords.first().startMs
            val bgEnd = bgWords.last().endMs.coerceAtLeast(bgStart)
            val bgLine = LyricLine(
                startMs = bgStart,
                endMs = bgEnd,
                text = buildWordText(bgWords),
                words = bgWords,
                isBackgroundVocal = true,
                sungUntilMs = bgEnd.takeIf { it > bgStart },
                alignment = line.alignment,
            )
            val leadEnd = leadWords.lastOrNull()?.endMs ?: line.endMs
            line.copy(
                endMs = maxOf(leadEnd, bgEnd),
                text = buildWordText(leadWords),
                words = leadWords,
                sungUntilMs = leadEnd.takeIf { it > line.startMs },
                background = bgLine,
            )
        }

    /**
     * Inserts empty instrumental gap markers (`text = ""`) for `>= 4s` intros and mid-song silences
     * so the synced lyrics UI renders smooth accordion 3-dot countdowns.
     */
    fun withInstrumentalGaps(lines: List<LyricLine>): List<LyricLine> {
        val nonGaps = lines.filterNot { it.isGap }
        if (nonGaps.isEmpty()) return emptyList()
        if (nonGaps.none { it.startMs > 0L }) return nonGaps

        val out = ArrayList<LyricLine>(nonGaps.size + 4)
        val first = nonGaps.first()
        if (first.startMs >= MIN_GAP_MS) {
            out += LyricLine(startMs = 0L, endMs = first.startMs, text = "")
        }
        for (i in nonGaps.indices) {
            val cur = nonGaps[i]
            out += cur
            val next = nonGaps.getOrNull(i + 1) ?: continue
            val curEnd = cur.effectiveEndMs
            if (cur.hasKnownEnd && curEnd > cur.startMs && (next.startMs - curEnd) >= MIN_GAP_MS) {
                out += LyricLine(startMs = curEnd, endMs = next.startMs, text = "")
            }
        }
        return out
    }

    /**
     * Drops provider credit lines near the edges (e.g. "Lyrics by： ..." /
     * "Composed by： ..." headers some catalogs embed as timed lines) and a
     * leading "Title - Artist" header line when [title]/[artist] are known.
     * Credit patterns are anchored to the start of a line and require a
     * colon, so real lyric lines that merely mention those words survive.
     */
    fun stripHeaderCredits(
        lines: List<LyricLine>,
        title: String? = null,
        artist: String? = null,
    ): List<LyricLine> {
        if (lines.size <= 3) return lines
        val titleArtistKeys = if (!title.isNullOrBlank() && !artist.isNullOrBlank()) {
            val cleanTitle = cleanTitleForLyrics(title)
            val cleanArtist = cleanArtistForLyrics(artist)
            setOf(
                normalizeCore("$cleanTitle $cleanArtist"),
                normalizeCore("$cleanArtist $cleanTitle"),
            ).filter { it.isNotEmpty() }.toSet()
        } else {
            emptySet()
        }
        val firstContentIdx = lines.indexOfFirst { it.text.isNotBlank() }
        val filtered = lines.filterIndexed { idx, line ->
            val nearEdges = idx < 12 || idx >= lines.size - 10
            val isCredit = nearEdges && CREDIT_LINE_REGEX.matches(line.text.trim())
            val isTitleArtistHeader = idx == firstContentIdx &&
                titleArtistKeys.isNotEmpty() &&
                normalizeCore(line.text) in titleArtistKeys
            !isCredit && !isTitleArtistHeader
        }
        return filtered.ifEmpty { lines }
    }

    fun isInstrumentalNotice(lines: List<LyricLine>): Boolean {
        val nonEmpty = lines.filter { it.text.isNotBlank() }
        if (nonEmpty.isEmpty() || nonEmpty.size > 3) return false
        return nonEmpty.any { INSTRUMENTAL_NOTICE_REGEX.containsMatchIn(it.text) }
    }

    fun isSectionHeader(text: String): Boolean =
        text.length in 3..60 && SECTION_HEADER_REGEX.matches(text.trim())

    fun activeLineIndex(lines: List<LyricLine>, positionMs: Long, offsetMs: Long = 0L): Int {
        if (lines.isEmpty()) return -1
        val effectivePos = positionMs + offsetMs
        if (effectivePos < lines.first().startMs) return -1

        var lo = 0
        var hi = lines.lastIndex
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].startMs <= effectivePos) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans
    }

    /**
     * Multi-row overlap focus: keeps every vocal row active simultaneously while still being sung
     * (`!isGap && hasKnownEnd && startMs <= pos < effectiveEndMs`), plus the latest started row.
     */
    fun activeLyricRows(lines: List<LyricLine>, effectivePosMs: Long): List<Int> {
        if (lines.isEmpty()) return emptyList()
        val latest = activeLineIndex(lines, effectivePosMs, offsetMs = 0L)
        if (latest < 0) return emptyList()

        val active = mutableListOf<Int>()
        val scanStart = (latest - 6).coerceAtLeast(0)
        for (i in scanStart..latest) {
            val line = lines[i]
            if (i == latest) {
                active += i
            } else if (!line.isGap && line.hasKnownEnd && line.startMs <= effectivePosMs && effectivePosMs < line.effectiveEndMs) {
                active += i
            }
        }
        return active
    }

    fun decodeHtmlEntities(raw: String): String {
        if (!raw.contains('&')) return raw
        var s = HTML_HEX_ENTITY.replace(raw) { m ->
            val cp = m.groupValues[1].toIntOrNull(16) ?: return@replace m.value
            if (Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else m.value
        }
        s = HTML_DEC_ENTITY.replace(s) { m ->
            val cp = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            if (Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else m.value
        }
        return s
            .replace("&apos;", "'")
            .replace("&quot;", "\"")
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
    }

    fun buildWordText(words: List<LyricWord>): String = buildString {
        words.forEachIndexed { idx, w ->
            append(w.text)
            if (w.trailingSpace && idx < words.lastIndex) append(' ')
        }
    }.trim()

    // ---- Internal Helpers ---------------------------------------------------

    private fun parseEnhancedWordsWithEnd(body: String, lineTimes: List<Long> = listOf(0L)): ParsedEnhancedWords {
        val matches = WORD_TAG_REGEX.findAll(body).toList()
        if (matches.isEmpty()) return ParsedEnhancedWords(emptyList(), hasExplicitClosingTag = false)
        val hasExplicitClosingTag = matches.last().groupValues[4].isBlank()
        val runs = mutableListOf<TimedRun>()
        // Standard A2 Enhanced LRC places the first word directly after `[mm:ss.xx]` before the
        // first inline `<mm:ss.xx>` tag (e.g. `[00:10.00]Hello <00:10.50>world`). For multi-timestamp
        // chorus lines (`[00:10.00][00:40.00]Hello <00:40.50>world`), anchor the leading word to the
        // line timestamp matching the inline tags rather than blindly using `lineTimes.first()`.
        val firstTagIdx = matches.first().range.first
        if (firstTagIdx > 0) {
            val leadingPrefix = body.substring(0, firstTagIdx)
            if (leadingPrefix.isNotBlank()) {
                val firstTagStart = toMillis(
                    matches.first().groupValues[1],
                    matches.first().groupValues[2],
                    matches.first().groupValues[3],
                )
                val leadingStart = lineTimes.filter { it <= firstTagStart }.maxOrNull()
                    ?: lineTimes.minByOrNull { abs(it - firstTagStart) }
                    ?: 0L
                runs += TimedRun(leadingStart, firstTagStart.coerceAtLeast(leadingStart), leadingPrefix)
            }
        }
        for (i in matches.indices) {
            val m = matches[i]
            val text = m.groupValues[4]
            if (text.isBlank()) continue
            val start = toMillis(m.groupValues[1], m.groupValues[2], m.groupValues[3])
            val nextStart = matches.getOrNull(i + 1)?.let { n ->
                toMillis(n.groupValues[1], n.groupValues[2], n.groupValues[3])
            } ?: start
            runs += TimedRun(start, nextStart.coerceAtLeast(start), text)
        }
        if (runs.isEmpty()) return ParsedEnhancedWords(emptyList(), hasExplicitClosingTag = false)
        return ParsedEnhancedWords(
            words = wordsFromRuns(runs, spacingIsExplicit = false),
            hasExplicitClosingTag = hasExplicitClosingTag,
        )
    }

    private fun normalizeEndTimes(lines: List<LyricLine>): List<LyricLine> {
        if (lines.isEmpty()) return emptyList()
        return lines.mapIndexed { idx, line ->
            val nextStart = lines.getOrNull(idx + 1)?.startMs
            val computedEnd = when {
                line.sungUntilMs != null -> line.sungUntilMs.coerceAtLeast(line.startMs)
                nextStart != null && nextStart > line.startMs -> minOf(line.endMs, nextStart)
                else -> line.endMs.coerceAtLeast(line.startMs)
            }
            val fixedWords = line.words.mapIndexed { wIdx, w ->
                val nextWordStart = line.words.getOrNull(wIdx + 1)?.startMs ?: computedEnd
                val wEnd = if (w.endMs <= w.startMs) nextWordStart.coerceAtLeast(w.startMs) else w.endMs
                w.copy(endMs = wEnd.coerceAtLeast(w.startMs))
            }
            line.copy(
                endMs = maxOf(computedEnd, line.background?.effectiveEndMs ?: computedEnd),
                words = fixedWords,
            )
        }
    }

    private fun Element.attrOrLocal(qualified: String, local: String): String =
        attr(qualified).ifBlank { attr(local) }

    private fun isUnspacedScript(text: String): Boolean = text.any { ch ->
        val c = ch.code
        c in 0x3000..0x30FF || c in 0x3400..0x9FFF || c in 0xFF00..0xFFEF || c in 0x0E00..0x0E7F
    }

    private fun stripBomAndFences(raw: String): String {
        var s = raw.removePrefix("\uFEFF").trim()
        if (s.startsWith("```")) {
            s = s.substringAfter('\n', "").substringBeforeLast("```").trim()
        }
        return s
    }

    private fun parseTtmlTimestamp(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val s = raw.trim()
        if (s.endsWith("ms")) return s.removeSuffix("ms").toDoubleOrNull()?.toLong()
        if (s.endsWith("s")) return (s.removeSuffix("s").toDoubleOrNull()?.times(1000.0))?.toLong()

        val parts = s.split(':')
        return when (parts.size) {
            2 -> {
                val min = parts[0].toLongOrNull() ?: return null
                val sec = parts[1].toDoubleOrNull() ?: return null
                min * 60_000L + (sec * 1000.0).toLong()
            }
            3 -> {
                val hrs = parts[0].toLongOrNull() ?: return null
                val min = parts[1].toLongOrNull() ?: return null
                val sec = parts[2].toDoubleOrNull() ?: return null
                hrs * 3_600_000L + min * 60_000L + (sec * 1000.0).toLong()
            }
            else -> s.toDoubleOrNull()?.times(1000.0)?.toLong()
        }
    }

    private fun toMillis(minStr: String, secStr: String, fracStr: String): Long {
        val min = minStr.toLongOrNull() ?: 0L
        val sec = secStr.toLongOrNull() ?: 0L
        val ms = when (fracStr.length) {
            0 -> 0L
            1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
            2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
            else -> fracStr.take(3).toLongOrNull() ?: 0L
        }
        return min * 60_000L + sec * 1000L + ms
    }
}
