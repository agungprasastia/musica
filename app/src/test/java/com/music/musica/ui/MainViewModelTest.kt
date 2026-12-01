package com.music.musica.ui

import com.music.musica.core.auth.AuthStoreNotice
import com.music.musica.core.auth.GoogleSession
import com.music.musica.core.database.SearchHistoryEntity
import com.music.musica.core.model.AccountProfile
import com.music.musica.core.model.AlbumRef
import com.music.musica.core.model.AppLanguage
import com.music.musica.core.model.ArtistRef
import com.music.musica.core.model.AudioQuality
import com.music.musica.core.model.BrowsePage
import com.music.musica.core.model.BrowseType
import com.music.musica.core.model.DetailPage
import com.music.musica.core.model.ExploreFeed
import com.music.musica.core.model.HomeShelf
import com.music.musica.core.model.LyricsSourceId
import com.music.musica.core.model.MixesFeed
import com.music.musica.core.model.PlayerTheme
import com.music.musica.core.model.ReplayPeriod
import com.music.musica.core.model.SearchFilter
import com.music.musica.core.model.SearchPage
import com.music.musica.core.model.ShelfItem
import com.music.musica.core.model.Song
import com.music.musica.core.model.ThemeMode
import com.music.musica.core.model.TopPick
import com.music.musica.core.model.UiState
import com.music.musica.core.model.UserPlaylist
import com.music.musica.core.network.NetworkType
import com.music.musica.core.settings.UserSettings
import com.music.musica.data.backup.BackupImportMode
import com.music.musica.data.backup.BackupImportResult
import com.music.musica.data.download.DownloadedTrackItem
import com.music.musica.data.innertube.InnertubeParsers
import com.music.musica.data.lyrics.LyricLine
import com.music.musica.data.lyrics.LyricsProviderStatus
import com.music.musica.data.lyrics.LyricsQuery
import com.music.musica.data.lyrics.LyricsResult
import com.music.musica.data.lyrics.LyricsTranslationOutcome
import com.music.musica.data.repository.PlayEvent
import com.music.musica.data.repository.ReplaySummary
import com.music.musica.data.repository.StoredTopPicks
import com.music.musica.data.repository.TopPicksEngine
import com.music.musica.data.update.InstallLaunchResult
import com.music.musica.data.update.UpdateCheckResult
import com.music.musica.data.update.UpdateDownloadState
import com.music.musica.data.update.UpdateInfo
import com.music.musica.playback.EqualizerMode
import com.music.musica.playback.EqualizerPreset
import com.music.musica.playback.PlaybackProgress
import com.music.musica.playback.PlayerUiState
import com.music.musica.ui.navigation.AppRoute
import com.music.musica.ui.viewmodel.BrowseFeedPort
import com.music.musica.ui.viewmodel.LibraryPort
import com.music.musica.ui.viewmodel.LyricsPort
import com.music.musica.ui.viewmodel.MainViewModelDeps
import com.music.musica.ui.viewmodel.PlayerPort
import com.music.musica.ui.viewmodel.SearchPort
import com.music.musica.ui.viewmodel.SettingsAndUpdatesPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun sampleSong(id: String, title: String = "Track $id") = Song(
        videoId = id,
        title = title,
        artists = listOf(ArtistRef("Artist $id", "UC_$id")),
        durationMs = 180_000L,
        thumbnailUrl = null,
    )

    private fun createVm(deps: FakeMainViewModelDeps = FakeMainViewModelDeps()): Pair<MainViewModel, FakeMainViewModelDeps> {
        val vm = MainViewModel(
            deps = deps,
            ioDispatcher = testDispatcher,
            suggestionDebounceMs = 0L,
        )
        return vm to deps
    }

    @Test
    fun init_connectsPlayerAndLoadsHomeWithPagination() = runTest(testDispatcher) {
        val song1 = sampleSong("s1")
        val song2 = sampleSong("s2")
        val deps = FakeMainViewModelDeps().apply {
            browse.homePages[null] = Result.success(
                BrowsePage(
                    shelves = listOf(HomeShelf(title = "Quick Picks", items = listOf(ShelfItem.Track(song1)))),
                    continuation = "token_page_2",
                ),
            )
            browse.homePages["token_page_2"] = Result.success(
                BrowsePage(
                    shelves = listOf(HomeShelf(title = "Listen Again", items = listOf(ShelfItem.Track(song2)))),
                    continuation = null,
                ),
            )
        }

        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        assertEquals(1, deps.player.connectCount)
        val initialHome = vm.homeState.value as UiState.Success
        assertEquals(1, initialHome.data.size)
        assertEquals("Quick Picks", initialHome.data.first().title)

        vm.loadMoreHome()
        advanceUntilIdle()

        val paginatedHome = vm.homeState.value as UiState.Success
        assertEquals(2, paginatedHome.data.size)
        assertEquals("Listen Again", paginatedHome.data[1].title)
    }

    @Test
    fun searchFlow_fetchesSuggestionsSubmitsQueryAndPaginates() = runTest(testDispatcher) {
        val song1 = sampleSong("q1", "Midnight City")
        val song2 = sampleSong("q2", "Midnight Echo")
        val deps = FakeMainViewModelDeps().apply {
            search.suggestionResult = InnertubeParsers.SearchSuggestionBundle(
                queries = listOf("midnight city", "midnight rain"),
                entities = listOf(ShelfItem.Track(song1)),
            )
            search.pages[Triple("midnight", SearchFilter.ALL, null)] = Result.success(
                SearchPage(items = listOf(ShelfItem.Track(song1)), continuation = "next_search"),
            )
            search.pages[Triple("midnight", SearchFilter.ALL, "next_search")] = Result.success(
                SearchPage(items = listOf(ShelfItem.Track(song2)), continuation = null),
            )
        }

        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.onSearchQueryChange("mid")
        advanceUntilIdle()
        assertEquals(listOf("midnight city", "midnight rain"), vm.searchSuggestions.value)
        assertEquals(1, vm.searchTypeaheadItems.value.size)

        vm.submitSearch("midnight")
        advanceUntilIdle()
        val firstPage = vm.searchResults.value as UiState.Success
        assertEquals(1, firstPage.data.size)
        assertTrue(vm.searchHasMore.value)

        vm.loadMoreSearch()
        advanceUntilIdle()
        val secondPage = vm.searchResults.value as UiState.Success
        assertEquals(2, secondPage.data.size)
        assertFalse(vm.searchHasMore.value)
    }

    @Test
    fun unifiedNavigator_interleavesUtilityRoutesAndDetails_andCleansDeletedPlaylist() = runTest(testDispatcher) {
        val track = sampleSong("p1")
        val playlist = UserPlaylist(playlistId = "local_42", title = "Road Trip", songCount = 1)
        val deps = FakeMainViewModelDeps().apply {
            library.detailPages["MPRE_album"] = Result.success(
                DetailPage(
                    browseId = "MPRE_album",
                    type = BrowseType.ALBUM,
                    title = "Album Title",
                    tracks = listOf(track),
                ),
            )
            library.localPlaylistDetails["local_42"] = DetailPage(
                browseId = "local_42",
                type = BrowseType.PLAYLIST,
                title = "Road Trip",
                tracks = listOf(track),
            )
        }

        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.navigator.push(AppRoute.Settings)
        vm.openDetail("MPRE_album")
        advanceUntilIdle()

        val albumRoute = vm.navigator.currentRoute() as AppRoute.Detail
        assertEquals("MPRE_album", albumRoute.browseId)
        val albumState = vm.detailStates.value[albumRoute.entryId] as UiState.Success
        assertEquals("Album Title", albumState.data.title)

        vm.openLocalPlaylist(playlist)
        advanceUntilIdle()
        val plRoute = vm.navigator.currentRoute() as AppRoute.Detail
        assertTrue(plRoute.isLocalPlaylist)
        assertEquals("local_42", plRoute.browseId)

        var deletedSnapshot: DeletedLocalPlaylistSnapshot? = null
        vm.deletePlaylist("local_42") { deletedSnapshot = it }
        advanceUntilIdle()

        assertEquals("Road Trip", deletedSnapshot?.title)
        assertEquals(albumRoute, vm.navigator.currentRoute())
        assertNull(vm.detailStates.value[plRoute.entryId])

        assertTrue(vm.navigator.pop())
        assertNull(vm.detailStates.value[albumRoute.entryId])
        assertEquals(AppRoute.Settings, vm.navigator.currentRoute())
    }

    @Test
    fun openLikedSongs_tracksLiveLikedSongsUpdates() = runTest(testDispatcher) {
        val songA = sampleSong("like_a")
        val songB = sampleSong("like_b")
        val deps = FakeMainViewModelDeps().apply {
            library.likedSongsFlow.value = listOf(songA)
        }

        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.openLikedSongs("Liked Songs")
        advanceUntilIdle()

        val route = vm.navigator.currentRoute() as AppRoute.Detail
        assertEquals(LOCAL_LIKED_SONGS_BROWSE_ID, route.browseId)
        val initial = vm.detailStates.value[route.entryId] as UiState.Success
        assertEquals(listOf(songA), initial.data.tracks)

        deps.library.likedSongsFlow.value = listOf(songA, songB)
        advanceUntilIdle()

        val updated = vm.detailStates.value[route.entryId] as UiState.Success
        assertEquals(listOf(songA, songB), updated.data.tracks)
    }

    @Test
    fun lyricsController_loadsOnTrackChangeAndPersistsOffset() = runTest(testDispatcher) {
        val song = sampleSong("lyr_1", "Starlight")
        val lyrics = LyricsResult(
            source = LyricsSourceId.LRCLIB,
            lines = listOf(LyricLine(startMs = 1_000L, endMs = 4_000L, text = "Hold you in my arms")),
            isSynced = true,
            isWordSynced = false,
            offsetMs = 0L,
        )
        val deps = FakeMainViewModelDeps().apply {
            lyricsPort.resultByVideoId["lyr_1"] = lyrics
        }

        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        deps.player.stateFlow.value = PlayerUiState(currentSong = song, isPlaying = true)
        advanceUntilIdle()

        val loaded = vm.lyricsState.value as UiState.Success
        assertEquals("Hold you in my arms", loaded.data?.lines?.first()?.text)

        vm.updateLyricsOffset(350L)
        advanceUntilIdle()

        assertEquals(350L, deps.lyricsPort.savedOffsets["lyr_1"])
        assertEquals(350L, (vm.lyricsState.value as UiState.Success).data?.offsetMs)
    }

    @Test
    fun settingsAndAuth_propagateChangesAndClearCachesOnSignOut() = runTest(testDispatcher) {
        val deps = FakeMainViewModelDeps().apply {
            settingsPort.authNoticeFlow.value = AuthStoreNotice.SESSION_UNREADABLE
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.setCrossfadeSeconds(5)
        vm.setPlaybackSpeed(1.25f)
        vm.consumeAuthNotice()
        advanceUntilIdle()

        assertEquals(5, deps.settingsPort.settingsFlow.value.crossfadeSeconds)
        assertEquals(1.25f, deps.player.lastPlaybackSpeed, 0.001f)
        assertNull(vm.authNotice.value)

        vm.onGoogleCookieCaptured("SAPISID=abc")
        advanceUntilIdle()
        assertTrue(deps.settingsPort.isSignedIn)
        assertEquals(1, deps.library.syncCount)

        vm.signOut()
        advanceUntilIdle()
        assertFalse(deps.settingsPort.isSignedIn)
        assertEquals(1, deps.settingsPort.clearWebViewCookiesCount)
        assertEquals(1, deps.library.clearRemotePlaylistsCount)
    }

    @Test
    fun equalizerDragMutations_debounceDataStoreWritesAndCancelStaleDragOnPreset() = runTest(testDispatcher) {
        val deps = FakeMainViewModelDeps()
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        // Rapid drag events on bands, tone, and balance must NOT write DataStore per frame
        for (step in 1..20) {
            vm.setEqualizerBands(listOf(step * 0.25f, 0f, 0f, 0f, 0f, 0f, 0f))
            vm.setEqualizerTone(step % 5 - 2, 1)
            vm.setEqualizerBalance((step - 10) * 0.05f)
            advanceTimeBy(15L)
            runCurrent()
        }

        assertEquals(0, deps.settingsPort.eqBandsWriteCount)
        assertEquals(0, deps.settingsPort.eqToneWriteCount)
        assertEquals(0, deps.settingsPort.eqBalanceWriteCount)

        // Once drag settles past 200ms debounce, only the final value is persisted once each
        advanceTimeBy(250L)
        runCurrent()

        assertEquals(1, deps.settingsPort.eqBandsWriteCount)
        assertEquals(listOf(5.0f, 0f, 0f, 0f, 0f, 0f, 0f), deps.settingsPort.lastEqBands)
        assertEquals(1, deps.settingsPort.eqToneWriteCount)
        assertEquals(-2 to 1, deps.settingsPort.lastEqTone)
        assertEquals(1, deps.settingsPort.eqBalanceWriteCount)
        assertEquals(0.5f, deps.settingsPort.lastEqBalance, 0.001f)

        // Tapping a preset while a band drag write is queued cancels the stale queued drag write
        vm.setEqualizerBands(listOf(9f, 9f, 9f, 9f, 9f, 9f, 9f))
        advanceTimeBy(50L)
        runCurrent()
        vm.setEqualizerPreset(EqualizerPreset.VOCAL)
        advanceUntilIdle()

        assertEquals(1, deps.settingsPort.eqBandsWriteCount)
        assertEquals(EqualizerPreset.VOCAL, deps.settingsPort.lastEqPreset)
    }

    @Test
    fun networkRecovery_triggersFailedDownloadAutoRetryAndRefreshReportsDownloadSize() = runTest(testDispatcher) {
        val deps = FakeMainViewModelDeps().apply {
            settingsPort.networkTypeFlow.value = NetworkType.OFFLINE
            settingsPort.fakeStreamCacheBytes = 12_000_000L
            settingsPort.fakeDownloadCacheBytes = 48_000_000L
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.refreshAudioCacheSize()
        advanceUntilIdle()
        assertEquals(12_000_000L, vm.audioCacheBytes.value)
        assertEquals(48_000_000L, vm.downloadCacheBytes.value)

        deps.settingsPort.networkTypeFlow.value = NetworkType.WIFI
        advanceUntilIdle()
        assertEquals(listOf(true to false), deps.library.downloadRecoveryCalls)
    }

    @Test
    fun lyricsController_emitsErrorOnAllTransportFailuresAndRecoversOnRetry() = runTest(testDispatcher) {
        val song = sampleSong("lyr_err_1", "Offline Track")
        val recoveredLyrics = LyricsResult(
            source = LyricsSourceId.LRCLIB,
            lines = listOf(LyricLine(500L, 2_500L, "Back online")),
            isSynced = true,
            isWordSynced = false,
        )
        val deps = FakeMainViewModelDeps().apply {
            lyricsPort.transportErrorVideoIds += "lyr_err_1"
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        deps.player.stateFlow.value = PlayerUiState(currentSong = song, isPlaying = true)
        advanceUntilIdle()

        assertTrue("Expected UiState.Error when all providers fail transport", vm.lyricsState.value is UiState.Error)

        deps.lyricsPort.transportErrorVideoIds -= "lyr_err_1"
        deps.lyricsPort.resultByVideoId["lyr_err_1"] = recoveredLyrics
        vm.retryLyrics()
        advanceUntilIdle()

        val success = vm.lyricsState.value as UiState.Success
        assertEquals("Back online", success.data?.lines?.first()?.text)
    }

    @Test
    fun libraryMutations_surfaceRollbackNoticeAndPlaylistLocalFallbackNotice() = runTest(testDispatcher) {
        val song = sampleSong("mut_1", "Sync Track")
        val deps = FakeMainViewModelDeps().apply {
            library.failMutations = true
            library.fellBackToLocalOnCreate = true
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.toggleLike(song)
        advanceUntilIdle()
        assertEquals("res_${com.music.musica.R.string.library_sync_action_failed}", vm.libraryNotice.value)
        vm.consumeLibraryNotice()
        assertNull(vm.libraryNotice.value)

        vm.createPlaylist("Roadtrip")
        advanceUntilIdle()
        assertEquals("res_${com.music.musica.R.string.library_playlist_created_local_only}", vm.libraryNotice.value)
    }

    @Test
    fun paginationFailure_preservesContinuationTokenForRetryAndSurvivesDuplicateOnlyPage() = runTest(testDispatcher) {
        val song1 = sampleSong("p1", "Track 1")
        val song2 = sampleSong("p2", "Track 2")
        val deps = FakeMainViewModelDeps().apply {
            library.detailPages["VL_LONG"] = Result.success(
                DetailPage(
                    browseId = "VL_LONG",
                    type = BrowseType.PLAYLIST,
                    title = "Long Playlist",
                    tracks = listOf(song1),
                    continuation = "TOK_2",
                ),
            )
            // First attempt at TOK_2 fails; second attempt returns duplicate-only page pointing to TOK_3; TOK_3 returns song2
            library.detailContinuationResults["TOK_2"] = ArrayDeque(
                listOf(
                    Result.failure(java.io.IOException("transient timeout")),
                    Result.success(listOf(song1) to "TOK_3"),
                ),
            )
            library.detailContinuationResults["TOK_3"] = ArrayDeque(
                listOf(Result.success(listOf(song2) to null)),
            )

            search.pages[Triple("muse", SearchFilter.ALL, null)] = Result.success(
                SearchPage(items = listOf(ShelfItem.Track(song1)), continuation = "STOK_2"),
            )
            search.continuationQueue["STOK_2"] = ArrayDeque(
                listOf(
                    Result.failure(java.io.IOException("search timeout")),
                    Result.success(SearchPage(items = listOf(ShelfItem.Track(song2)), continuation = null)),
                ),
            )
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        // 1. Detail pagination: failure must NOT burn TOK_2
        vm.openDetail("VL_LONG")
        advanceUntilIdle()
        val entryId = (vm.navigator.currentRoute() as AppRoute.Detail).entryId

        vm.loadMoreDetail()
        advanceUntilIdle()
        assertNotNull("Expected load-more error banner after failure", vm.detailLoadMoreError.value)
        assertEquals(
            "TOK_2",
            (vm.detailStates.value[entryId] as UiState.Success).data.continuation,
        )

        // Retry TOK_2 -> duplicate-only page must NOT stop pagination (advances to TOK_3)
        vm.loadMoreDetail()
        advanceUntilIdle()
        assertNull(vm.detailLoadMoreError.value)
        assertEquals(
            "TOK_3",
            (vm.detailStates.value[entryId] as UiState.Success).data.continuation,
        )

        // Load TOK_3 -> appends song2 cleanly
        vm.loadMoreDetail()
        advanceUntilIdle()
        assertEquals(
            listOf(song1, song2),
            (vm.detailStates.value[entryId] as UiState.Success).data.tracks,
        )

        // 2. Search pagination: failure must preserve hasMore + STOK_2 for retry
        vm.submitSearch("muse")
        advanceUntilIdle()
        vm.loadMoreSearch()
        advanceUntilIdle()
        assertNotNull(vm.searchLoadMoreError.value)
        assertTrue("Search hasMore must remain true so user can retry", vm.searchHasMore.value)

        vm.loadMoreSearch()
        advanceUntilIdle()
        assertNull(vm.searchLoadMoreError.value)
        val items = (vm.searchResults.value as UiState.Success).data
        assertEquals(2, items.size)
    }

    @Test
    fun networkRecovery_reloadsEmptyHomeSuccessAsWellAsError() = runTest(testDispatcher) {
        val deps = FakeMainViewModelDeps().apply {
            settingsPort.networkTypeFlow.value = NetworkType.OFFLINE
            browse.homePages[null] = Result.success(BrowsePage(emptyList()))
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()
        assertEquals(emptyList<HomeShelf>(), (vm.homeState.value as UiState.Success).data)

        val recoveredShelf = HomeShelf(title = "Fresh Picks", items = listOf(ShelfItem.Track(sampleSong("r1", "Recovered"))))
        deps.browse.homePages[null] = Result.success(BrowsePage(listOf(recoveredShelf)))
        deps.settingsPort.networkTypeFlow.value = NetworkType.WIFI
        advanceUntilIdle()

        assertEquals(listOf(recoveredShelf), (vm.homeState.value as UiState.Success).data)
    }
}

private class FakeMainViewModelDeps : MainViewModelDeps {
    override val browse = FakeBrowseFeedPort()
    override val search = FakeSearchPort()
    override val library = FakeLibraryPort()
    override val player = FakePlayerPort()
    val lyricsPort = FakeLyricsPort()
    override val lyrics: LyricsPort get() = lyricsPort
    val settingsPort = FakeSettingsAndUpdatesPort()
    override val settingsAndUpdates: SettingsAndUpdatesPort get() = settingsPort

    override fun formatError(error: Throwable): String = error.message ?: "error"
    override fun getString(resId: Int, vararg args: Any): String = "res_$resId"
}

private class FakeBrowseFeedPort : BrowseFeedPort {
    override var isSignedIn: Boolean = false
    override var authIdentityKey: String = "guest"
    val homePages = mutableMapOf<String?, Result<BrowsePage>>()
    var exploreResult: Result<ExploreFeed> = Result.success(ExploreFeed())
    var mixesResult: Result<MixesFeed> = Result.success(MixesFeed())

    override suspend fun loadHome(continuation: String?): Result<BrowsePage> =
        homePages[continuation] ?: Result.success(BrowsePage(emptyList()))
    override suspend fun loadExploreFeed(): Result<ExploreFeed> = exploreResult
    override suspend fun fetchCategoryCover(browseId: String, params: String?): String? = null
    override suspend fun loadMixesFeed(isSignedIn: Boolean, isEnglishLocale: Boolean): Result<MixesFeed> = mixesResult
    override suspend fun loadTopPicksCache(): StoredTopPicks? = null
    override suspend fun saveTopPicksCache(stored: StoredTopPicks) = Unit
    override fun seedArtistPortraits(photos: Map<String, String>) = Unit
    override fun snapshotArtistPortraits(): Map<String, String> = emptyMap()
    override suspend fun buildTopPicks(
        homeShelves: List<HomeShelf>,
        local: TopPicksEngine.LocalTaste,
        isSignedIn: Boolean,
        isEnglishLocale: Boolean,
    ): List<TopPick> = emptyList()
    override suspend fun resolveTopPickQueue(pick: TopPick, localHistorySongs: List<Song>): Result<List<Song>> =
        Result.success(emptyList())
    override fun observeReplay(period: ReplayPeriod): Flow<ReplaySummary> = flowOf(ReplaySummary())
}

private class FakeSearchPort : SearchPort {
    var suggestionResult = InnertubeParsers.SearchSuggestionBundle(emptyList(), emptyList())
    val pages = mutableMapOf<Triple<String, SearchFilter, String?>, Result<SearchPage>>()
    val continuationQueue = mutableMapOf<String, ArrayDeque<Result<SearchPage>>>()

    override suspend fun search(query: String, filter: SearchFilter, continuation: String?): Result<SearchPage> {
        if (continuation != null) {
            continuationQueue[continuation]?.removeFirstOrNull()?.let { return it }
        }
        return pages[Triple(query, filter, continuation)] ?: Result.success(SearchPage(emptyList()))
    }
    override suspend fun suggestionBundle(query: String): InnertubeParsers.SearchSuggestionBundle = suggestionResult
    override suspend fun recordSearchEntity(item: ShelfItem) = Unit
    override suspend fun recordSearchEntity(entity: SearchHistoryEntity) = Unit
    override suspend fun deleteRecentSearch(id: String) = Unit
    override suspend fun clearSearchHistory() = Unit
}

private class FakeLibraryPort : LibraryPort {
    val likedSongsFlow = MutableStateFlow<List<Song>>(emptyList())
    val likedIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    val dislikedIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    val playlistsFlow = MutableStateFlow<List<UserPlaylist>>(emptyList())
    val subscribedArtistIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    val subscribedArtistsFlow = MutableStateFlow<List<ShelfItem.Artist>>(emptyList())
    val savedCollectionIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    val savedCollectionsFlow = MutableStateFlow<List<ShelfItem>>(emptyList())
    val recentHistoryFlow = MutableStateFlow<List<PlayEvent>>(emptyList())
    val recentlyPlayedFlow = MutableStateFlow<List<Song>>(emptyList())
    val recentSearchesFlow = MutableStateFlow<List<SearchHistoryEntity>>(emptyList())
    val downloadsFlow = MutableStateFlow<List<DownloadedTrackItem>>(emptyList())
    val downloadedIdsFlow = MutableStateFlow<Set<String>>(emptySet())

    val detailPages = mutableMapOf<String, Result<DetailPage>>()
    val detailContinuationResults = mutableMapOf<String, ArrayDeque<Result<Pair<List<Song>, String?>>>>()
    val localPlaylistDetails = mutableMapOf<String, DetailPage>()
    var syncCount = 0
    var clearRemotePlaylistsCount = 0
    var failMutations = false
    var fellBackToLocalOnCreate = false

    override val likedSongs: Flow<List<Song>> = likedSongsFlow
    override val likedIds: Flow<Set<String>> = likedIdsFlow
    override val dislikedIds: Flow<Set<String>> = dislikedIdsFlow
    override val localPlaylists: Flow<List<UserPlaylist>> = playlistsFlow
    override val subscribedArtistIds: Flow<Set<String>> = subscribedArtistIdsFlow
    override val subscribedArtists: Flow<List<ShelfItem.Artist>> = subscribedArtistsFlow
    override val savedCollectionIds: Flow<Set<String>> = savedCollectionIdsFlow
    override val savedCollections: Flow<List<ShelfItem>> = savedCollectionsFlow
    override val recentHistory: Flow<List<PlayEvent>> = recentHistoryFlow
    override val recentlyPlayedSongs: Flow<List<Song>> = recentlyPlayedFlow
    override val recentSearchEntities: Flow<List<SearchHistoryEntity>> = recentSearchesFlow
    override val downloads: Flow<List<DownloadedTrackItem>> = downloadsFlow
    override val downloadedIds: Flow<Set<String>> = downloadedIdsFlow

    override suspend fun loadDetail(browseId: String, params: String?, forceRefresh: Boolean): Result<DetailPage> =
        detailPages[browseId] ?: Result.failure(IllegalArgumentException("Missing $browseId"))
    override suspend fun loadDetailContinuation(
        browseId: String,
        continuation: String,
        fallbackCover: String?,
        fallbackAlbum: AlbumRef?,
        fallbackArtist: ArtistRef?,
    ): Result<Pair<List<Song>, String?>> =
        detailContinuationResults[continuation]?.removeFirstOrNull()
            ?: Result.success(emptyList<Song>() to null)
    override suspend fun loadLocalPlaylistDetail(playlistId: String): DetailPage? = localPlaylistDetails[playlistId]
    override suspend fun loadRemoteLibrary(): Result<List<HomeShelf>> = Result.success(emptyList())
    override fun invalidateDetail(browseId: String) = Unit
    override suspend fun toggleLike(song: Song): Boolean = !failMutations
    override suspend fun toggleDislike(song: Song): Boolean = !failMutations
    override suspend fun upNext(videoId: String, playlistId: String?): List<Song> = emptyList()
    override suspend fun createPlaylist(title: String): UserPlaylist =
        UserPlaylist(playlistId = "pl_new", title = title, songCount = 0)
    override suspend fun createPlaylistWithStatus(title: String): com.music.musica.data.repository.PlaylistCreateResult =
        com.music.musica.data.repository.PlaylistCreateResult(
            playlist = createPlaylist(title),
            fellBackToLocal = fellBackToLocalOnCreate,
        )
    override suspend fun renamePlaylist(playlistId: String, newTitle: String): Boolean = !failMutations
    override suspend fun deletePlaylist(playlistId: String): Boolean {
        if (failMutations) return false
        localPlaylistDetails.remove(playlistId)
        return true
    }
    override suspend fun togglePlaylistPin(playlistId: String) = Unit
    override suspend fun toggleArtistSubscribed(browseId: String, name: String, thumbnailUrl: String?): Boolean = !failMutations
    override suspend fun toggleSaveCollection(
        browseId: String,
        type: BrowseType,
        title: String,
        subtitle: String?,
        thumbnailUrl: String?,
    ): Boolean = !failMutations
    override suspend fun addSongToPlaylist(playlistId: String, song: Song): Boolean = !failMutations
    override suspend fun syncFromYouTubeMusic() { syncCount++ }
    override suspend fun clearRemoteYtmPlaylists() { clearRemotePlaylistsCount++ }
    override suspend fun clearHistory() = Unit
    override suspend fun clearActiveHistorySessions() = Unit
    override fun observeReplay(period: ReplayPeriod): Flow<ReplaySummary> = flowOf(ReplaySummary())
    val downloadRecoveryCalls = mutableListOf<Pair<Boolean, Boolean>>()

    override fun downloadSong(song: Song, collectionId: String?, collectionTitle: String?) = Unit
    override fun downloadSongs(songs: List<Song>, collectionId: String?, collectionTitle: String?) = Unit
    override fun retryDownload(song: Song) = Unit
    override fun retryFailedDownloadsOnNetworkRecovered(isWifi: Boolean, wifiOnly: Boolean) {
        downloadRecoveryCalls += isWifi to wifiOnly
    }
    override fun cancelDownload(videoId: String) = Unit
    override fun removeDownload(videoId: String) = Unit
}

private class FakePlayerPort : PlayerPort {
    val stateFlow = MutableStateFlow(PlayerUiState())
    val progressFlow = MutableStateFlow(PlaybackProgress())
    override val state: StateFlow<PlayerUiState> = stateFlow
    override val progress: StateFlow<PlaybackProgress> = progressFlow

    var connectCount = 0
    var lastPlaybackSpeed = 1f

    override fun connect() { connectCount++ }
    override fun playQueue(
        songs: List<Song>,
        startIndex: Int,
        shuffled: Boolean?,
        sourceLabel: String?,
        sourceBrowseId: String?,
    ) = Unit
    override fun playSong(song: Song, sourceLabel: String?, sourceBrowseId: String?) = Unit
    override fun playNext(song: Song) = Unit
    override fun playNextAll(songs: List<Song>) = Unit
    override fun addToQueue(song: Song) = Unit
    override fun addAllToQueue(songs: List<Song>) = Unit
    override fun moveQueueItem(from: Int, to: Int) = Unit
    override fun removeQueueItem(index: Int) = Unit
    override fun clearUpcomingQueue() = Unit
    override fun selectQueueIndex(index: Int) = Unit
    override fun togglePlayPause() = Unit
    override fun skipNext() = Unit
    override fun skipPrevious() = Unit
    override fun seekTo(positionMs: Long) = Unit
    override fun toggleShuffle() = Unit
    override fun cycleRepeatMode() = Unit
    override fun setPlaybackSpeed(speed: Float) { lastPlaybackSpeed = speed }
    override fun setSkipSilence(enabled: Boolean) = Unit
    override fun setPreferredAudioDevice(deviceId: Int?) = Unit
    override fun clearError() = Unit
    override fun startSleepMinutes(minutes: Int) = Unit
    override fun setSleepAfterTrack() = Unit
    override fun cancelSleepTimer() = Unit
}

private class FakeLyricsPort : LyricsPort {
    val resultByVideoId = mutableMapOf<String, LyricsResult>()
    val transportErrorVideoIds = mutableSetOf<String>()
    val savedOffsets = mutableMapOf<String, Long>()

    override suspend fun fetchLyrics(
        query: LyricsQuery,
        enabledSources: Set<LyricsSourceId>,
        priorityOrder: List<LyricsSourceId>,
        preferWordSynced: Boolean,
        forceSource: LyricsSourceId?,
        onProviderStatus: (LyricsSourceId, LyricsProviderStatus, LyricsResult?) -> Unit,
    ): LyricsResult? {
        val result = resultByVideoId[query.videoId]
        if (result != null) {
            onProviderStatus(result.source, LyricsProviderStatus.FOUND, result)
        }
        return result
    }

    override suspend fun fetchLyricsDetailed(
        query: LyricsQuery,
        enabledSources: Set<LyricsSourceId>,
        priorityOrder: List<LyricsSourceId>,
        preferWordSynced: Boolean,
        forceSource: LyricsSourceId?,
        onProviderStatus: (LyricsSourceId, LyricsProviderStatus, LyricsResult?) -> Unit,
    ): com.music.musica.data.lyrics.LyricsFetchOutcome {
        if (query.videoId in transportErrorVideoIds) {
            return com.music.musica.data.lyrics.LyricsFetchOutcome(
                result = null,
                allFailedDueToTransport = true,
                lastError = java.io.IOException("All lyrics providers unreachable"),
            )
        }
        val res = fetchLyrics(query, enabledSources, priorityOrder, preferWordSynced, forceSource, onProviderStatus)
        return com.music.musica.data.lyrics.LyricsFetchOutcome(result = res)
    }

    override suspend fun fetchSingleProvider(query: LyricsQuery, source: LyricsSourceId): LyricsResult? =
        resultByVideoId[query.videoId]
    override suspend fun persistSelection(videoId: String, result: LyricsResult) = Unit
    override suspend fun saveOffset(videoId: String, offsetMs: Long) { savedOffsets[videoId] = offsetMs }
    override suspend fun romanize(trackId: String, lines: List<LyricLine>): LyricsTranslationOutcome =
        LyricsTranslationOutcome.AlreadyRomanized
    override suspend fun translate(
        trackId: String,
        lines: List<LyricLine>,
        targetLanguageCode: String,
        targetDisplayName: String,
    ): LyricsTranslationOutcome = LyricsTranslationOutcome.AlreadyInTargetLanguage(targetDisplayName)
}

private class FakeSettingsAndUpdatesPort : SettingsAndUpdatesPort {
    val settingsFlow = MutableStateFlow(UserSettings(onboardingCompleted = true))
    val loadedSettingsFlow = MutableStateFlow<UserSettings?>(settingsFlow.value)
    val authSessionFlow = MutableStateFlow<GoogleSession?>(null)
    val authNoticeFlow = MutableStateFlow<AuthStoreNotice?>(null)
    val networkTypeFlow = MutableStateFlow(NetworkType.WIFI)
    val availableUpdateFlow = MutableStateFlow<UpdateInfo?>(null)
    val updateDownloadStateFlow = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)

    var clearWebViewCookiesCount = 0
    var eqBandsWriteCount = 0
    var eqToneWriteCount = 0
    var eqBalanceWriteCount = 0
    var lastEqBands: List<Float> = emptyList()
    var lastEqTone: Pair<Int, Int>? = null
    var lastEqBalance: Float = 0f
    var lastEqPreset: EqualizerPreset? = null

    override val loadedSettings: StateFlow<UserSettings?> = loadedSettingsFlow
    override val settings: StateFlow<UserSettings> = settingsFlow
    override val authSession: StateFlow<GoogleSession?> = authSessionFlow
    override val authNotice: StateFlow<AuthStoreNotice?> = authNoticeFlow
    override val networkType: StateFlow<NetworkType> = networkTypeFlow
    override val availableUpdate: StateFlow<UpdateInfo?> = availableUpdateFlow
    override val updateDownloadState: StateFlow<UpdateDownloadState> = updateDownloadStateFlow
    override val appInstalledAtMs: Long = 1_700_000_000_000L
    override val isSignedIn: Boolean get() = authSessionFlow.value?.isSignedIn == true

    override fun saveSession(session: GoogleSession): Boolean {
        authSessionFlow.value = session
        return true
    }
    override fun clearSession() { authSessionFlow.value = null }
    override fun consumeAuthNotice() { authNoticeFlow.value = null }
    override fun updateProfile(profile: AccountProfile) = Unit
    override suspend fun fetchAccountProfile(): AccountProfile? = null
    override fun clearNetworkSessionCaches() = Unit
    override fun clearStreamAndBrowseCaches() = Unit
    override fun clearBrowseCache() = Unit
    override fun clearStreamCache() = Unit
    override fun clearWebViewCookies() { clearWebViewCookiesCount++ }

    override suspend fun setOnboardingCompleted(completed: Boolean) {
        settingsFlow.value = settingsFlow.value.copy(onboardingCompleted = completed)
    }
    override suspend fun setHomeSignInBannerDismissed(dismissed: Boolean) = Unit
    override suspend fun setThemeMode(mode: ThemeMode) = Unit
    override suspend fun setPlayerTheme(theme: PlayerTheme) = Unit
    override suspend fun setFullBleedCoverArt(enabled: Boolean) = Unit
    override suspend fun setShowVolumeSlider(enabled: Boolean) = Unit
    override suspend fun setShowRemainingTime(enabled: Boolean) = Unit
    override suspend fun setBlurUnfocusedLyrics(enabled: Boolean) = Unit
    override suspend fun setShowLyricsPreviewStrip(enabled: Boolean) = Unit
    override suspend fun setSleepTimerFadeOut(enabled: Boolean) = Unit
    override suspend fun setAudioCacheLimitMb(mb: Int) = Unit
    override suspend fun setFrostedGlass(enabled: Boolean) = Unit
    override suspend fun setGlassPerformanceMode(enabled: Boolean) = Unit
    override suspend fun setReduceAnimation(enabled: Boolean) = Unit
    override suspend fun setHideTopPicks(hidden: Boolean) = Unit
    override suspend fun setSyncPlaybackHistoryToYtm(enabled: Boolean) = Unit
    override suspend fun setCrossfadeSeconds(seconds: Int) {
        settingsFlow.value = settingsFlow.value.copy(crossfadeSeconds = seconds)
    }
    override suspend fun setSkipSilence(enabled: Boolean) = Unit
    override suspend fun setAutoplay(enabled: Boolean) = Unit
    override suspend fun setPlaybackSpeed(speed: Float) {
        settingsFlow.value = settingsFlow.value.copy(playbackSpeed = speed)
    }
    override suspend fun setWifiQuality(quality: AudioQuality) = Unit
    override suspend fun setCellularQuality(quality: AudioQuality) = Unit
    override suspend fun setDownloadQuality(quality: AudioQuality) = Unit
    override suspend fun setWifiOnlyDownloads(enabled: Boolean) = Unit
    override fun applyWifiOnlyRequirement(enabled: Boolean) = Unit
    override suspend fun setPreferWordSyncedLyrics(prefer: Boolean) = Unit
    override suspend fun setTranslationLanguage(languageCode: String) = Unit
    override suspend fun setShowLyricsCardLogo(show: Boolean) = Unit
    override suspend fun setEqualizerEnabled(enabled: Boolean) = Unit
    override suspend fun setEqualizerMode(mode: EqualizerMode) = Unit
    override suspend fun setEqualizerTone(x: Int, y: Int) {
        eqToneWriteCount++
        lastEqTone = x to y
    }
    override suspend fun setEqualizerFocused(focused: Boolean) = Unit
    override suspend fun setEqualizerBalance(balance: Float) {
        eqBalanceWriteCount++
        lastEqBalance = balance
    }
    override suspend fun setEqualizerBands(bands: List<Float>) {
        eqBandsWriteCount++
        lastEqBands = bands
    }
    override suspend fun setEqualizerPreset(preset: EqualizerPreset) {
        lastEqPreset = preset
    }
    override suspend fun toggleLyricsSource(src: LyricsSourceId, enabled: Boolean) = Unit
    override suspend fun setLyricsSourceOrder(order: List<LyricsSourceId>) = Unit
    override suspend fun setAppLanguage(language: AppLanguage) = Unit

    var fakeStreamCacheBytes = 0L
    var fakeDownloadCacheBytes = 0L

    override fun streamCacheSizeBytes(): Long = fakeStreamCacheBytes
    override fun downloadCacheSizeBytes(): Long = fakeDownloadCacheBytes
    override fun updateStreamCacheLimitMb(mb: Int) = Unit
    override fun clearStreamDiskCache() = Unit
    override fun clearImageCache() = Unit
    override suspend fun exportFullBackupJson(currentSettings: UserSettings): String = "{}"
    override suspend fun importBackupJson(raw: String, mode: BackupImportMode): BackupImportResult =
        BackupImportResult.Success(
            schemaVersion = 2,
            mode = mode,
            songsImported = 0,
            playlistsImported = 0,
            historyImported = 0,
            artistsImported = 0,
            collectionsImported = 0,
            restoredLanguage = AppLanguage.SYSTEM,
        )

    override suspend fun clearStaleUpdateCache() = Unit
    override suspend fun checkForUpdate(): UpdateCheckResult = UpdateCheckResult.UpToDate
    override suspend fun downloadUpdateApk(info: UpdateInfo) = Unit
    override fun cancelUpdateDownload() = Unit
    override fun installUpdateApk(file: File, expectedSha256: String): InstallLaunchResult =
        InstallLaunchResult.LAUNCHED_INSTALLER
}
