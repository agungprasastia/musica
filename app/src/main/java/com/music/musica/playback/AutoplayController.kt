package com.music.musica.playback

import com.music.musica.core.model.Song
import com.music.musica.data.repository.YtMusicRepository

/**
 * Fetches diverse, deduplicated YouTube Music radio recommendations for AutoPlay,
 * tracking session-wide played/suggested history so AutoPlay never offers repeats
 * within a listening session (matching BitChord's AutoPlay controller).
 */
class AutoplayController(
    private val fetchRadio: suspend (videoId: String) -> List<Song>,
) {
    constructor(ytMusicRepository: YtMusicRepository) : this(
        fetchRadio = { videoId -> ytMusicRepository.radio(videoId) },
    )

    @Volatile
    private var lastSeedVideoId: String? = null

    private val sessionHistory = LinkedHashMap<String, Song>()

    @Synchronized
    fun recordPlayed(song: Song) {
        addToSessionHistory(song)
    }

    @Synchronized
    fun recordSuggested(songs: List<Song>) {
        songs.forEach(::addToSessionHistory)
    }

    @Synchronized
    fun currentSeedVideoId(): String? = lastSeedVideoId

    @Synchronized
    fun markSeedLoading(videoId: String) {
        lastSeedVideoId = videoId
    }

    /** Clears the memoized seed so the current track can immediately trigger a fresh fetch. */
    @Synchronized
    fun clearSeed() {
        lastSeedVideoId = null
    }

    /** Clears all session autoplay history and seed (used on sign-out / account scope switch). */
    @Synchronized
    fun clearSessionHistory() {
        sessionHistory.clear()
        lastSeedVideoId = null
    }

    /** Clears the memoized seed only if it still matches [videoId]. */
    @Synchronized
    fun clearSeedIf(videoId: String) {
        if (lastSeedVideoId == videoId) {
            lastSeedVideoId = null
        }
    }

    /**
     * Fetches up to [limit] AutoPlay suggestions seeded from [seed], deduplicated against
     * both [existingQueue] and all songs already played/suggested during this session.
     *
     * Always queries YouTube Music radio (`RDAMVM<videoId>`) rather than an album/playlist ID
     * so AutoPlay smoothly continues past the end of any album or playlist.
     */
    suspend fun fetchNextSuggestions(
        seed: Song,
        existingQueue: List<Song>,
        limit: Int = QueueBuilder.MAX_QUEUED_AUTOPLAY,
    ): List<Song> {
        if (limit <= 0) return emptyList()
        val fetched = fetchRadio(seed.videoId)
        if (fetched.isEmpty()) return emptyList()
        val historySnapshot = synchronized(this) { sessionHistory.values.toList() }
        // Place seed last in `existing` so QueueBuilder reads seed's artist for SEED_ARTIST_LIMIT.
        val existing = existingQueue + historySnapshot + seed
        return QueueBuilder.extend(
            existing = existing,
            candidates = fetched,
            limit = limit,
        )
    }

    private fun addToSessionHistory(song: Song) {
        if (sessionHistory.containsKey(song.videoId)) return
        sessionHistory[song.videoId] = song
        while (sessionHistory.size > MAX_SESSION_HISTORY) {
            val oldest = sessionHistory.keys.firstOrNull() ?: break
            sessionHistory.remove(oldest)
        }
    }

    companion object {
        private const val MAX_SESSION_HISTORY = 200
    }
}
