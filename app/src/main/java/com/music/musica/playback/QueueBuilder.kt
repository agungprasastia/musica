package com.music.musica.playback

import com.music.musica.core.model.Song
import java.util.Locale

/**
 * Pure queue-extension, recording deduplication, per-artist diversity capping, and
 * AutoPlay refresh predicates matching BitChord's `QueueBuilder` & `Autoplay` rules.
 */
object QueueBuilder {

    /** Maximum AutoPlay-suggested tracks kept queued ahead of the current track at once. */
    const val MAX_QUEUED_AUTOPLAY = 10

    /** Maximum tracks by any single non-seed artist in one AutoPlay batch. */
    const val PER_ARTIST_LIMIT = 2

    /** Maximum tracks by the seed song's artist in one AutoPlay batch. */
    const val SEED_ARTIST_LIMIT = 4

    /**
     * Returns up to [limit] tracks from [candidates] that are not already present in [existing]
     * (by `videoId` OR normalized title + shared artist) while respecting per-artist diversity caps.
     */
    fun extend(
        existing: List<Song>,
        candidates: List<Song>,
        limit: Int = MAX_QUEUED_AUTOPLAY,
    ): List<Song> {
        if (limit <= 0 || candidates.isEmpty()) return emptyList()
        val taken = existing.toMutableList()
        val perArtist = mutableMapOf<String, Int>()
        val seedArtists = existing.lastOrNull()?.let { artistSet(it.artistText) }.orEmpty()
        val out = mutableListOf<Song>()

        for (candidate in candidates) {
            if (out.size >= limit) break
            if (taken.any { isSameRecording(it, candidate) }) continue

            val artists = artistSet(candidate.artistText)
            val key = artists.minOrNull()
            if (key != null) {
                val cap = if (artists.any { it in seedArtists }) {
                    SEED_ARTIST_LIMIT
                } else {
                    PER_ARTIST_LIMIT
                }
                val played = perArtist[key] ?: 0
                if (played >= cap) continue
                perArtist[key] = played + 1
            }

            taken += candidate
            out += candidate
        }
        return out
    }

    /**
     * Whether two [Song] entries represent the same recording (catches official audio vs
     * official music video uploads that carry different `videoId`s).
     */
    fun isSameRecording(a: Song, b: Song): Boolean {
        if (a.videoId == b.videoId) return true
        val title = normalisedTitle(a.title)
        if (title.isEmpty() || title != normalisedTitle(b.title)) return false
        val left = artistSet(a.artistText)
        val right = artistSet(b.artistText)
        return left.isEmpty() || right.isEmpty() || left.any { it in right }
    }

    /**
     * Strips upload noise such as `(Official Video)`, `(Lyrics)`, `(From "...")`, and `[HD]`
     * while deliberately keeping remix/cover/acoustic markers distinct.
     */
    fun normalisedTitle(raw: String): String = raw.lowercase(Locale.ROOT)
        .substringBefore(" | ")
        .replace(NOISE, " ")
        .replace(PUNCTUATION, " ")
        .replace(SPACES, " ")
        .trim()

    /** Splits a billed artist credit into normalized artist tokens so credit ordering does not matter. */
    fun artistSet(raw: String): Set<String> = raw.lowercase(Locale.ROOT)
        .replace(TOPIC, " ")
        .split(",", "&", "·", "•", ";", " feat", " ft.", " ft ", " x ", " with ")
        .map { it.replace(PUNCTUATION, " ").replace(SPACES, " ").trim() }
        .filter { it.isNotEmpty() && it != "unknown artist" }
        .toSet()

    /**
     * Whether AutoPlay should forget its memoized seed and immediately top up the queue again
     * (e.g. after queue edits or `STATE_ENDED` left the current track at the very end).
     */
    fun autoplayQueueNeedsRefresh(
        enabled: Boolean,
        repeatAll: Boolean,
        currentIndex: Int,
        itemCount: Int,
        loadInProgress: Boolean,
    ): Boolean = enabled &&
        !repeatAll &&
        !loadInProgress &&
        currentIndex >= 0 &&
        currentIndex == itemCount - 1

    private val NOISE = Regex(
        """\((?:official|lyric|lyrics|lyrical|audio|video|visuali[sz]er|full song|hd|4k)[^)]*\)""" +
            """|\(from[^)]*\)""" +
            """|\[[^]]*]""" +
            """|\b(?:official (?:video|audio|music video)|lyrical video|full video|4k video)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val TOPIC = Regex("""\s*-\s*topic\b""", RegexOption.IGNORE_CASE)
    private val PUNCTUATION = Regex("""[^\p{L}\p{N}]+""")
    private val SPACES = Regex("""\s+""")
}
