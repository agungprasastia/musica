package com.music.musica.data.repository

import com.music.musica.core.model.AccountProfile
import com.music.musica.core.model.BrowsePage
import com.music.musica.core.model.DetailPage
import com.music.musica.core.model.ExploreFeed
import com.music.musica.core.model.HomeShelf
import com.music.musica.core.model.LikeStatus
import com.music.musica.core.model.MixEntry
import com.music.musica.core.model.MixesFeed
import com.music.musica.core.model.SearchFilter
import com.music.musica.core.model.SearchPage
import com.music.musica.core.model.Song
import com.music.musica.core.model.WatchTarget
import com.music.musica.data.innertube.InnertubeParsers
import com.music.musica.data.innertube.MusicaInnertubeClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import com.music.musica.core.network.monotonicNowMs
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class LibraryBrowseResult(
    val shelves: List<HomeShelf>,
    val reachedEnd: Boolean,
)

class YtMusicRepository(
    private val client: MusicaInnertubeClient,
    private val clockMs: () -> Long = ::monotonicNowMs,
    private val detailCacheTtlMs: Long = DEFAULT_DETAIL_CACHE_TTL_MS,
) {
    private data class CachedDetail(
        val page: DetailPage,
        val cachedAtMs: Long,
    )

    private val cacheGeneration = AtomicLong(0L)
    private val detailInvalidationGen = AtomicLong(0L)
    private val detailCache = ConcurrentHashMap<String, CachedDetail>()
    private val categoryCoverCache = ConcurrentHashMap<String, String>()
    private val historyMutex = Mutex()
    @Volatile
    private var historyMemo: Pair<Long, List<Song>>? = null

    private inline fun <T> runSuspendCatching(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    suspend fun loadHome(continuation: String? = null): Result<BrowsePage> = runSuspendCatching {
        client.browseHome(continuation)
    }

    suspend fun loadExploreFeed(): Result<ExploreFeed> = runSuspendCatching {
        coroutineScope {
            val moodsDef = async { runSuspendCatching { client.browseMoodsAndGenres().shelves } }
            val exploreDef = async { runSuspendCatching { client.browseExplore().shelves } }
            val moodsRes = moodsDef.await()
            val exploreRes = exploreDef.await()
            if (moodsRes.isFailure && exploreRes.isFailure) {
                throw moodsRes.exceptionOrNull() ?: exploreRes.exceptionOrNull()!!
            }
            val feed = ExploreAndMixesOrganizer.buildExploreFeed(
                exploreShelves = exploreRes.getOrDefault(emptyList()),
                moodsShelves = moodsRes.getOrDefault(emptyList()),
            )
            // Apply any already-cached covers immediately so pull-to-refresh never flashes empty art
            feed.copy(
                categories = feed.categories.map { cat ->
                    if (cat.thumbnailUrl.isNullOrBlank()) {
                        cat.copy(thumbnailUrl = categoryCoverCache[cat.key])
                    } else {
                        cat
                    }
                },
            )
        }
    }

    suspend fun fetchCategoryCover(browseId: String, params: String?): String? {
        val key = if (params.isNullOrBlank()) browseId else "$browseId|$params"
        categoryCoverCache[key]?.let { return it }
        val startGen = cacheGeneration.get()
        val page = loadDetail(browseId, params).getOrNull() ?: return null
        val thumb = page.thumbnailUrl?.takeIf { it.isNotBlank() }
            ?: page.sections.asSequence()
                .flatMap { it.items.asSequence() }
                .mapNotNull { it.thumbnailUrl?.takeIf { url -> url.isNotBlank() } }
                .firstOrNull()
            ?: page.tracks.firstNotNullOfOrNull { it.thumbnailUrl?.takeIf { url -> url.isNotBlank() } }
        if (thumb != null && cacheGeneration.get() == startGen) {
            if (categoryCoverCache.size >= MAX_CATEGORY_COVER_CACHE_ENTRIES) {
                categoryCoverCache.keys.firstOrNull()?.let { categoryCoverCache.remove(it) }
            }
            categoryCoverCache[key] = thumb
        }
        return thumb
    }

    suspend fun loadMixedForYouKeyed(isEnglishLocale: Boolean): Result<List<MixEntry>> = runSuspendCatching {
        coroutineScope {
            val localizedDef = async { client.browseMixedForYou() }
            val englishDef = if (!isEnglishLocale) {
                async { runSuspendCatching { client.browseMixedForYou(languageOverride = "en") }.getOrDefault(emptyList()) }
            } else {
                null
            }
            val localized = localizedDef.await()
            val englishById = englishDef?.await().orEmpty().associate { it.id to it.title }
            localized.map { item -> MixEntry(item = item, englishTitle = englishById[item.id] ?: item.title) }
        }
    }

    suspend fun loadMixesFeed(isSignedIn: Boolean, isEnglishLocale: Boolean): Result<MixesFeed> = runSuspendCatching {
        val personalized = if (isSignedIn) {
            val entries = loadMixedForYouKeyed(isEnglishLocale).getOrThrow()
            ExploreAndMixesOrganizer.groupPersonalizedMixes(entries)
        } else {
            null
        }

        if (personalized != null && (
                personalized.featured.isNotEmpty() ||
                    personalized.moodShelves.isNotEmpty() ||
                    personalized.stations.size >= 4
                )
        ) {
            return@runSuspendCatching personalized
        }

        // Guest mode or new/sparse signed-in account (e.g. only 1 station so far):
        // preserve any real personalized stations on top and enrich with live Home & Explore mixes
        val curated = coroutineScope {
            val homeDef = async { runSuspendCatching { client.browseHome(null).shelves } }
            val exploreDef = async { runSuspendCatching { client.browseExplore().shelves } }
            val homeRes = homeDef.await()
            val exploreRes = exploreDef.await()
            if (homeRes.isFailure && exploreRes.isFailure && (personalized == null || personalized.isEmpty)) {
                throw homeRes.exceptionOrNull() ?: exploreRes.exceptionOrNull()!!
            }
            ExploreAndMixesOrganizer.buildCuratedGuestMixes(
                homeShelves = homeRes.getOrDefault(emptyList()),
                exploreShelves = exploreRes.getOrDefault(emptyList()),
            )
        }

        if (personalized != null && !personalized.isEmpty) {
            ExploreAndMixesOrganizer.enrichSparsePersonalizedMixes(personalized, curated)
        } else {
            curated
        }
    }

    suspend fun browseLibraryAllPagesResult(
        browseId: String,
        maxPages: Int = DEFAULT_LIBRARY_MAX_PAGES,
    ): LibraryBrowseResult {
        val limit = maxPages.coerceAtLeast(1)
        val shelves = mutableListOf<HomeShelf>()
        val seenTokens = HashSet<String>()
        var cont: String? = null
        var pages = 0
        var reachedEnd = false
        while (pages < limit) {
            val page = client.browseLibrary(browseId, cont)
            shelves += page.shelves
            pages++
            val rawNext = page.continuation?.takeIf { it.isNotBlank() }
            if (rawNext == null) {
                reachedEnd = true
                break
            }
            if (!seenTokens.add(rawNext)) {
                reachedEnd = false
                break
            }
            cont = rawNext
        }
        return LibraryBrowseResult(shelves = shelves, reachedEnd = reachedEnd)
    }

    private suspend fun browseLibraryAllPages(
        browseId: String,
        maxPages: Int = DEFAULT_LIBRARY_MAX_PAGES,
    ): List<HomeShelf> = browseLibraryAllPagesResult(browseId, maxPages).shelves

    suspend fun loadRemoteLibraryResult(
        browseId: String = "FEmusic_liked_playlists",
        maxPages: Int = DEFAULT_LIBRARY_MAX_PAGES,
    ): Result<LibraryBrowseResult> = runSuspendCatching {
        browseLibraryAllPagesResult(browseId, maxPages)
    }

    suspend fun loadRemoteLibrary(browseId: String = "FEmusic_liked_playlists"): Result<List<HomeShelf>> =
        runSuspendCatching {
            browseLibraryAllPages(browseId)
        }

    suspend fun loadLikedSongs(continuation: String? = null): Result<Pair<List<Song>, String?>> =
        runSuspendCatching {
            client.browseLikedSongs(continuation)
        }

    suspend fun loadRemoteSavedAlbumsResult(
        maxPages: Int = DEFAULT_LIBRARY_MAX_PAGES,
    ): Result<Pair<List<com.music.musica.core.model.ShelfItem.Album>, Boolean>> = runSuspendCatching {
        val result = browseLibraryAllPagesResult("FEmusic_liked_albums", maxPages)
        val albums = result.shelves
            .flatMap { it.items }
            .filterIsInstance<com.music.musica.core.model.ShelfItem.Album>()
            .distinctBy { it.browseId }
        albums to result.reachedEnd
    }

    suspend fun loadRemoteSubscribedArtistsResult(
        maxPages: Int = DEFAULT_LIBRARY_MAX_PAGES,
    ): Result<Pair<List<com.music.musica.core.model.ShelfItem.Artist>, Boolean>> = runSuspendCatching {
        val result = browseLibraryAllPagesResult("FEmusic_library_corpus_artists", maxPages)
        val artists = result.shelves
            .flatMap { it.items }
            .filterIsInstance<com.music.musica.core.model.ShelfItem.Artist>()
            .distinctBy { it.browseId }
        artists to result.reachedEnd
    }

    suspend fun loadDetail(browseId: String, params: String? = null, forceRefresh: Boolean = false): Result<DetailPage> =
        runSuspendCatching {
            val cacheKey = "$browseId:${params.orEmpty()}"
            val now = clockMs()
            if (!forceRefresh) {
                val entry = detailCache[cacheKey]
                if (entry != null) {
                    if (now - entry.cachedAtMs < detailCacheTtlMs) {
                        return@runSuspendCatching entry.page
                    }
                    detailCache.remove(cacheKey, entry)
                }
            }
            val startGen = cacheGeneration.get()
            val startDetailGen = detailInvalidationGen.get()
            client.browseDetail(browseId, params).also { page ->
                if (cacheGeneration.get() == startGen &&
                    detailInvalidationGen.get() == startDetailGen &&
                    (page.title.isNotBlank() || page.tracks.isNotEmpty())
                ) {
                    if (detailCache.size >= MAX_DETAIL_CACHE_ENTRIES) {
                        detailCache.entries.minByOrNull { it.value.cachedAtMs }?.key?.let { oldestKey ->
                            detailCache.remove(oldestKey)
                        }
                    }
                    detailCache[cacheKey] = CachedDetail(page = page, cachedAtMs = clockMs())
                }
            }
        }

    suspend fun loadDetailContinuation(
        browseId: String,
        continuation: String,
        fallbackCover: String? = null,
        fallbackAlbum: com.music.musica.core.model.AlbumRef? = null,
        fallbackArtist: com.music.musica.core.model.ArtistRef? = null,
    ): Result<Pair<List<Song>, String?>> =
        runSuspendCatching {
            client.browseDetailContinuation(
                browseId = browseId,
                continuation = continuation,
                fallbackCover = fallbackCover,
                fallbackAlbum = fallbackAlbum,
                fallbackArtist = fallbackArtist,
            )
        }

    suspend fun search(query: String, filter: SearchFilter, continuation: String? = null): Result<SearchPage> =
        runSuspendCatching {
            client.search(query, filter, continuation)
        }

    suspend fun searchTypeahead(query: String): Result<SearchPage> =
        runSuspendCatching {
            client.searchTypeahead(query)
        }

    suspend fun suggestionBundle(query: String): InnertubeParsers.SearchSuggestionBundle =
        runSuspendCatching { client.searchSuggestionBundle(query) }
            .getOrDefault(InnertubeParsers.SearchSuggestionBundle())

    suspend fun upNext(videoId: String, playlistId: String? = null): List<Song> =
        runSuspendCatching { client.upNext(videoId, playlistId) }.getOrDefault(emptyList())

    /**
     * Fetches the YouTube Music radio mix (`RDAMVM<videoId>`) for AutoPlay suggestions,
     * preferring official audio catalogue cuts over music video uploads (matching BitChord).
     */
    suspend fun radio(videoId: String): List<Song> =
        runSuspendCatching {
            client.nextWatchQueue(
                playlistId = "RDAMVM$videoId",
                videoId = videoId,
                params = null,
                preferAudio = true,
            )
        }.getOrDefault(emptyList())

    suspend fun loadWatchQueue(target: WatchTarget, preferAudio: Boolean = false): Result<List<Song>> =
        runSuspendCatching {
            client.nextWatchQueue(
                playlistId = target.playlistId,
                videoId = target.videoId,
                params = target.params,
                preferAudio = preferAudio,
            )
        }

    suspend fun loadMoodCategoryShelves(params: String): Result<List<HomeShelf>> =
        runSuspendCatching { client.browseMoodCategory(params) }

    suspend fun loadRemoteHistory(forceRefresh: Boolean = false): Result<List<Song>> = runSuspendCatching {
        historyMutex.withLock {
            val now = clockMs()
            val cached = historyMemo
            if (!forceRefresh && cached != null && now - cached.first < REMOTE_HISTORY_MEMO_MS) {
                return@withLock cached.second
            }
            val startGen = cacheGeneration.get()
            val songs = client.browseHistory()
            if (cacheGeneration.get() == startGen) {
                historyMemo = clockMs() to songs
            }
            songs
        }
    }

    suspend fun setLike(videoId: String, status: LikeStatus): Boolean =
        runSuspendCatching { client.setLikeStatus(videoId, status) }.getOrDefault(false)

    suspend fun fetchAccountProfile(): AccountProfile? =
        runSuspendCatching { client.getAccountProfile() }.getOrNull()

    suspend fun createRemotePlaylist(title: String, description: String = ""): String? =
        runSuspendCatching { client.createPlaylist(title, description) }.getOrNull()

    suspend fun addSongToRemotePlaylistWithSetVideoId(playlistId: String, videoId: String): Pair<Boolean, String?> =
        runSuspendCatching { client.addSongToPlaylistWithSetVideoId(playlistId, videoId) }.getOrDefault(false to null)

    suspend fun deleteRemotePlaylist(playlistId: String): Boolean =
        runSuspendCatching { client.deletePlaylist(playlistId) }.getOrDefault(false)

    suspend fun renameRemotePlaylist(playlistId: String, title: String, description: String = ""): Boolean =
        runSuspendCatching { client.renamePlaylist(playlistId, title, description) }.getOrDefault(false)

    suspend fun removeSongFromRemotePlaylist(playlistId: String, videoId: String, setVideoId: String?): Boolean =
        runSuspendCatching { client.removeSongFromPlaylist(playlistId, videoId, setVideoId) }.getOrDefault(false)

    suspend fun setSubscribed(channelId: String, subscribe: Boolean): Boolean =
        runSuspendCatching { client.setSubscribed(channelId, subscribe) }.getOrDefault(false)

    suspend fun ratePlaylist(playlistId: String, like: Boolean): Boolean =
        runSuspendCatching { client.ratePlaylist(playlistId, like) }.getOrDefault(false)

    fun invalidateDetail(browseId: String) {
        detailInvalidationGen.incrementAndGet()
        val clean = browseId.removePrefix("VL")
        detailCache.keys.removeIf { key ->
            key.startsWith("$browseId:") ||
                key.startsWith("$clean:") ||
                key.startsWith("VL$clean:")
        }
    }

    fun clearCache() {
        cacheGeneration.incrementAndGet()
        detailCache.clear()
        categoryCoverCache.clear()
        historyMemo = null
    }

    companion object {
        private const val REMOTE_HISTORY_MEMO_MS = 120_000L
        internal const val DEFAULT_DETAIL_CACHE_TTL_MS = 5 * 60_000L
        internal const val DEFAULT_LIBRARY_MAX_PAGES = 20
        private const val MAX_DETAIL_CACHE_ENTRIES = 64
        private const val MAX_CATEGORY_COVER_CACHE_ENTRIES = 128
    }
}
