package com.music.musica.ui.viewmodel

import com.music.musica.core.model.ArtistRef
import com.music.musica.core.model.ExploreFeed
import com.music.musica.core.model.HomeShelf
import com.music.musica.core.model.MixesFeed
import com.music.musica.core.model.ReplayPeriod
import com.music.musica.core.model.Song
import com.music.musica.core.model.TopPick
import com.music.musica.core.model.TopPickKind
import com.music.musica.core.model.UiState
import com.music.musica.core.settings.UserSettings
import com.music.musica.data.repository.StoredTopPicks
import com.music.musica.data.repository.TopPicksCacheStore
import com.music.musica.data.repository.TopPicksEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Constructor-injected state holder for Home, Top Picks, Explore (+ lazy cover hydration),
 * and Mixes tabs.
 */
class BrowseFeedController(
    private val scope: CoroutineScope,
    private val port: BrowseFeedPort,
    private val player: PlayerPort,
    private val settings: StateFlow<UserSettings>,
    private val recentlyPlayedSongs: StateFlow<List<Song>>,
    private val openDetail: (browseId: String, params: String?) -> Unit,
    private val formatError: (Throwable) -> String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _homeState = MutableStateFlow<UiState<List<HomeShelf>>>(UiState.Loading)
    val homeState: StateFlow<UiState<List<HomeShelf>>> = _homeState.asStateFlow()
    private val _homeRefreshing = MutableStateFlow(false)
    val homeRefreshing: StateFlow<Boolean> = _homeRefreshing.asStateFlow()
    private var homeContinuation: String? = null
    private var loadingMoreHome = false
    private var homeJob: Job? = null
    private var homeLoadMoreJob: Job? = null

    private val _topPicks = MutableStateFlow<List<TopPick>?>(null)
    val topPicks: StateFlow<List<TopPick>?> = _topPicks.asStateFlow()
    private val _topPicksLoading = MutableStateFlow(false)
    val topPicksLoading: StateFlow<Boolean> = _topPicksLoading.asStateFlow()
    private val _activeTopPickLoadingKey = MutableStateFlow<String?>(null)
    val activeTopPickLoadingKey: StateFlow<String?> = _activeTopPickLoadingKey.asStateFlow()
    private var topPicksJob: Job? = null
    private var topPicksSlotShown: String? = null
    private var topPicksIdentityShown: String? = null
    private val topPickPlayGeneration = AtomicLong(0L)

    private val _exploreState = MutableStateFlow<UiState<ExploreFeed>>(UiState.Loading)
    val exploreState: StateFlow<UiState<ExploreFeed>> = _exploreState.asStateFlow()
    private val _exploreRefreshing = MutableStateFlow(false)
    val exploreRefreshing: StateFlow<Boolean> = _exploreRefreshing.asStateFlow()
    private var exploreJob: Job? = null
    private var exploreHydrationJob: Job? = null

    private val _mixesState = MutableStateFlow<UiState<MixesFeed>>(UiState.Loading)
    val mixesState: StateFlow<UiState<MixesFeed>> = _mixesState.asStateFlow()
    private val _mixesRefreshing = MutableStateFlow(false)
    val mixesRefreshing: StateFlow<Boolean> = _mixesRefreshing.asStateFlow()
    private var mixesJob: Job? = null

    private val _homeLoadMoreError = MutableStateFlow<String?>(null)
    val homeLoadMoreError: StateFlow<String?> = _homeLoadMoreError.asStateFlow()
    private val _homeLoadingMore = MutableStateFlow(false)
    val homeLoadingMore: StateFlow<Boolean> = _homeLoadingMore.asStateFlow()
    private var consecutiveEmptyHomePages = 0

    private var exploreLoaded = false
    private var mixesLoaded = false

    fun onNetworkRecovered() {
        val homeNeedsRecovery = _homeState.value is UiState.Error ||
            (_homeState.value as? UiState.Success)?.data?.isEmpty() == true
        if (homeNeedsRecovery) {
            loadHome(isRefresh = false)
        } else if (_homeLoadMoreError.value != null) {
            loadMoreHome()
        }

        val exploreNeedsRecovery = exploreLoaded && (
            _exploreState.value is UiState.Error ||
                (_exploreState.value as? UiState.Success)?.data?.categories?.isEmpty() == true
            )
        if (exploreNeedsRecovery) loadExplore(isRefresh = false)

        val mixesNeedsRecovery = mixesLoaded && (
            _mixesState.value is UiState.Error ||
                (_mixesState.value as? UiState.Success)?.data?.isEmpty == true
            )
        if (mixesNeedsRecovery) loadMixes(isRefresh = false)
    }

    fun ensureExploreLoaded() {
        if (exploreLoaded) return
        loadExplore(isRefresh = false)
    }

    fun ensureMixesLoaded() {
        if (mixesLoaded) return
        loadMixes(isRefresh = false)
    }

    fun loadHome(
        isRefresh: Boolean = true,
        onRefreshFailed: ((String) -> Unit)? = null,
    ) {
        homeJob?.cancel()
        homeLoadMoreJob?.cancel()
        loadingMoreHome = false
        _homeLoadMoreError.value = null
        consecutiveEmptyHomePages = 0
        homeJob = scope.launch {
            if (isRefresh && _homeState.value is UiState.Success) {
                _homeRefreshing.value = true
            } else {
                _homeState.value = UiState.Loading
            }
            homeContinuation = null
            port.loadHome(null)
                .onSuccess { page ->
                    homeContinuation = page.continuation
                    _homeState.value = UiState.Success(page.shelves)
                    if (page.shelves.isNotEmpty() && _topPicks.value.orEmpty().size <= 1 && topPicksJob?.isActive != true) {
                        loadTopPicks(rebuild = true)
                    }
                }
                .onFailure { err ->
                    val friendly = formatError(err)
                    if (_homeState.value !is UiState.Success) {
                        _homeState.value = UiState.Error(friendly, err)
                    } else if (isRefresh) {
                        onRefreshFailed?.invoke(friendly)
                    }
                }
            _homeRefreshing.value = false
            if (isRefresh && topPicksJob?.isActive != true) {
                loadTopPicks(rebuild = shouldRebuildFallbackPicks())
            }
        }
    }

    fun loadMoreHome() {
        val token = homeContinuation ?: return
        if (loadingMoreHome) return
        loadingMoreHome = true
        _homeLoadingMore.value = true
        _homeLoadMoreError.value = null
        homeLoadMoreJob?.cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                port.loadHome(token)
                    .onSuccess { page ->
                        val existing = (_homeState.value as? UiState.Success)?.data.orEmpty()
                        val seenTitles = existing.map { it.title }.toSet()
                        val added = page.shelves.filter { it.title.isBlank() || it.title !in seenTitles }
                        if (added.isNotEmpty()) {
                            consecutiveEmptyHomePages = 0
                            _homeState.value = UiState.Success(existing + added)
                        } else {
                            consecutiveEmptyHomePages++
                        }
                        homeContinuation = page.continuation?.takeIf {
                            it.isNotBlank() && it != token && consecutiveEmptyHomePages < MAX_CONSECUTIVE_EMPTY_PAGES
                        }
                    }
                    .onFailure { err ->
                        // Preserve homeContinuation intact so the next scroll/retry can resume cleanly.
                        _homeLoadMoreError.value = formatError(err)
                    }
            } finally {
                if (homeLoadMoreJob === coroutineContext[Job]) {
                    loadingMoreHome = false
                    _homeLoadingMore.value = false
                }
            }
        }
        homeLoadMoreJob = job
        job.start()
    }

    companion object {
        private const val MAX_CONSECUTIVE_EMPTY_PAGES = 3
    }

    private fun topPicksLanguageTag(): String =
        settings.value.appLanguage.tag.ifBlank { Locale.getDefault().language }

    private fun shouldRebuildFallbackPicks(): Boolean {
        val current = _topPicks.value.orEmpty()
        if (current.isEmpty()) return true
        val onlyFallbackOrMood = current.all { it.isFallbackPick || it.kind == TopPickKind.MOOD }
        return onlyFallbackOrMood && recentlyPlayedSongs.value.isNotEmpty()
    }

    fun refreshTopPicksIfStale() {
        if (topPicksJob?.isActive == true) return
        // Wait for the initial startup loadTopPicks() before ON_RESUME checks staleness,
        // preventing a cold-start guest rebuild before KeystoreAuthStore finishes loading.
        if (topPicksSlotShown == null || topPicksIdentityShown == null) return
        val identity = port.authIdentityKey
        val currentSlot = TopPicksCacheStore.hourSlotOf()
        val staleHour = topPicksSlotShown != currentSlot
        val identityChanged = topPicksIdentityShown != identity
        if (staleHour || identityChanged || shouldRebuildFallbackPicks()) {
            loadTopPicks(rebuild = identityChanged || shouldRebuildFallbackPicks())
        }
    }

    /**
     * Cancels all active feed jobs, clears cached feed states, and awaits Top Picks disk cache
     * clearing BEFORE starting a new-account reload/sync (#10).
     */
    suspend fun resetForAccountChange() {
        homeJob?.cancel()
        homeLoadMoreJob?.cancel()
        topPicksJob?.cancel()
        exploreJob?.cancel()
        exploreHydrationJob?.cancel()
        mixesJob?.cancel()
        loadingMoreHome = false
        _homeLoadingMore.value = false
        homeContinuation = null
        consecutiveEmptyHomePages = 0
        exploreLoaded = false
        mixesLoaded = false
        topPicksSlotShown = null
        topPicksIdentityShown = null
        _homeState.value = UiState.Loading
        _homeRefreshing.value = false
        _homeLoadMoreError.value = null
        _topPicks.value = null
        _topPicksLoading.value = false
        _exploreState.value = UiState.Loading
        _exploreRefreshing.value = false
        _mixesState.value = UiState.Loading
        _mixesRefreshing.value = false
        port.clearTopPicksCache()
    }

    /**
     * Resets home/top-picks state before reloading after an account or language transition so
     * [loadTopPicks] genuinely awaits the new Home shelves instead of poisoning the 1-hour disk
     * cache with stale pre-auth or pre-language shelves.
     */
    fun reloadForContextChange(
        clearTopPicksCache: Boolean,
        includeExplore: Boolean = false,
        languageTagOverride: String? = null,
    ) {
        homeJob?.cancel()
        homeLoadMoreJob?.cancel()
        loadingMoreHome = false
        _homeLoadingMore.value = false
        _homeLoadMoreError.value = null
        topPicksJob?.cancel()
        _homeState.value = UiState.Loading
        _homeRefreshing.value = false
        _topPicks.value = null
        topPicksSlotShown = null
        topPicksIdentityShown = null
        loadHome(isRefresh = false)
        loadTopPicks(
            rebuild = true,
            languageTagOverride = languageTagOverride,
            clearCacheFirst = clearTopPicksCache,
        )
        if (includeExplore) {
            loadExplore(isRefresh = false)
        }
        loadMixes(isRefresh = false)
    }

    fun loadTopPicks(
        rebuild: Boolean = false,
        languageTagOverride: String? = null,
        clearCacheFirst: Boolean = false,
    ) {
        topPicksJob?.cancel()
        val identity = port.authIdentityKey
        val langTag = languageTagOverride?.takeIf { it.isNotBlank() } ?: topPicksLanguageTag()
        val slot = TopPicksCacheStore.hourSlotOf()
        topPicksJob = scope.launch {
            if (clearCacheFirst) {
                port.clearTopPicksCache()
            }
            val stored = port.loadTopPicksCache()
                ?.takeIf { it.identity == identity && it.languageTag == langTag && it.picks.isNotEmpty() }
            stored?.let { port.seedArtistPortraits(it.artistPhotos) }

            if (stored != null && !rebuild) {
                _topPicks.value = stored.picks
                topPicksSlotShown = stored.hourSlot
                topPicksIdentityShown = identity
            } else if (stored == null) {
                _topPicks.value = null
            }

            if (!rebuild && stored?.hourSlot == slot && stored.picks.size > 1 && !shouldRebuildFallbackPicks()) {
                _topPicksLoading.value = false
                return@launch
            }

            _topPicksLoading.value = _topPicks.value == null
            val shelves = withTimeoutOrNull(15_000L) {
                _homeState.first { it !is UiState.Loading }
            }.let { (it as? UiState.Success)?.data.orEmpty() }

            val localTaste = collectLocalTaste()
            val isEnglish = langTag.startsWith("en", ignoreCase = true)
            val built = try {
                port.buildTopPicks(
                    homeShelves = shelves,
                    local = localTaste,
                    isSignedIn = port.isSignedIn,
                    isEnglishLocale = isEnglish,
                ).takeIf { it.isNotEmpty() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }

            if (identity != port.authIdentityKey) return@launch
            _topPicksLoading.value = false
            if (built == null) {
                if (_topPicks.value == null) _topPicks.value = emptyList()
                return@launch
            }

            _topPicks.value = built
            topPicksSlotShown = slot
            topPicksIdentityShown = identity
            if (built.size > 1 || shelves.isNotEmpty()) {
                port.saveTopPicksCache(
                    StoredTopPicks(
                        identity = identity,
                        hourSlot = slot,
                        languageTag = langTag,
                        picks = built,
                        artistPhotos = port.snapshotArtistPortraits(),
                    ),
                )
            }
        }
    }

    private suspend fun collectLocalTaste(): TopPicksEngine.LocalTaste {
        val month = try {
            port.observeReplay(ReplayPeriod.THIS_MONTH).first()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        val summary = if (month != null && (month.topArtists.isNotEmpty() || month.topSongs.isNotEmpty())) {
            month
        } else {
            try {
                port.observeReplay(ReplayPeriod.ALL_TIME).first()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
        } ?: return TopPicksEngine.LocalTaste()

        return TopPicksEngine.LocalTaste(
            artists = summary.topArtists.take(10).map { ArtistRef(name = it.name, browseId = it.browseId) },
            songs = summary.topSongs.take(5).map { it.song },
        )
    }

    fun openTopPick(pick: TopPick, sourceLabelOverride: String? = null, onFailure: () -> Unit) {
        val browseId = pick.browseId
        if (pick.kind == TopPickKind.LATEST_RELEASE && !browseId.isNullOrBlank()) {
            openDetail(browseId, pick.fallbackParams)
            return
        }
        val requestId = topPickPlayGeneration.incrementAndGet()
        val pickKey = pick.stableKey
        _activeTopPickLoadingKey.value = pickKey
        scope.launch {
            try {
                val songs = port.resolveTopPickQueue(pick, recentlyPlayedSongs.value, isSignedIn = port.isSignedIn)
                    .getOrNull()
                    .orEmpty()
                if (topPickPlayGeneration.get() != requestId) return@launch
                if (songs.isEmpty()) {
                    onFailure()
                } else {
                    val effectiveLabel = sourceLabelOverride?.takeIf { it.isNotBlank() }
                        ?: pick.title.takeIf { it.isNotBlank() }
                    player.playQueue(
                        songs = songs,
                        startIndex = 0,
                        shuffled = null,
                        sourceLabel = effectiveLabel,
                        sourceBrowseId = pick.browseId ?: pick.artistBrowseId,
                    )
                }
            } finally {
                if (_activeTopPickLoadingKey.value == pickKey && topPickPlayGeneration.get() == requestId) {
                    _activeTopPickLoadingKey.value = null
                }
            }
        }
    }

    fun loadExplore(isRefresh: Boolean = true) {
        exploreLoaded = true
        exploreJob?.cancel()
        exploreHydrationJob?.cancel()
        exploreJob = scope.launch {
            if (isRefresh && _exploreState.value is UiState.Success) {
                _exploreRefreshing.value = true
            } else {
                _exploreState.value = UiState.Loading
            }
            port.loadExploreFeed()
                .onSuccess { feed ->
                    _exploreState.value = UiState.Success(feed)
                    hydrateExploreCovers(feed)
                }
                .onFailure { err ->
                    if (_exploreState.value !is UiState.Success) {
                        _exploreState.value = UiState.Error(formatError(err), err)
                    }
                }
            _exploreRefreshing.value = false
        }
    }

    private fun hydrateExploreCovers(feed: ExploreFeed) {
        exploreHydrationJob?.cancel()
        val missing = feed.categories.filter { it.thumbnailUrl.isNullOrBlank() }.take(14)
        if (missing.isEmpty()) return

        exploreHydrationJob = scope.launch(ioDispatcher) {
            val gate = Semaphore(2)
            val resolved = ConcurrentHashMap<String, String>()
            missing.chunked(4).forEach { batch ->
                coroutineScope {
                    batch.forEach { cat ->
                        launch {
                            val thumb = gate.withPermit {
                                try {
                                    port.fetchCategoryCover(cat.browseId, cat.params)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Throwable) {
                                    null
                                }
                            }
                            if (!thumb.isNullOrBlank()) resolved[cat.key] = thumb
                        }
                    }
                }
                if (resolved.isNotEmpty()) {
                    val snapshot = resolved.toMap()
                    _exploreState.update { current ->
                        val success = current as? UiState.Success ?: return@update current
                        val updated = success.data.categories.map { existing ->
                            val found = snapshot[existing.key]
                            if (found != null && existing.thumbnailUrl.isNullOrBlank()) {
                                existing.copy(thumbnailUrl = found)
                            } else existing
                        }
                        UiState.Success(success.data.copy(categories = updated))
                    }
                }
            }
        }
    }

    fun loadMixes(isRefresh: Boolean = true) {
        mixesLoaded = true
        mixesJob?.cancel()
        mixesJob = scope.launch {
            if (isRefresh && _mixesState.value is UiState.Success) {
                _mixesRefreshing.value = true
            } else {
                _mixesState.value = UiState.Loading
            }
            val langTag = settings.value.appLanguage.tag.ifBlank { Locale.getDefault().language }
            val isEnglish = langTag.startsWith("en", ignoreCase = true)
            port.loadMixesFeed(isSignedIn = port.isSignedIn, isEnglishLocale = isEnglish)
                .onSuccess { _mixesState.value = UiState.Success(it) }
                .onFailure { err ->
                    if (_mixesState.value !is UiState.Success) {
                        _mixesState.value = UiState.Error(formatError(err), err)
                    }
                }
            _mixesRefreshing.value = false
        }
    }
}
