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
import com.music.musica.data.backup.MusicaBackupV2
import com.music.musica.data.backup.ParsedBackup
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
import com.music.musica.ui.onboarding.YtMusicCapturedSession
import com.music.musica.ui.viewmodel.BrowseFeedPort
import com.music.musica.ui.viewmodel.LibraryPort
import com.music.musica.ui.viewmodel.LyricsPort
import com.music.musica.ui.viewmodel.MainViewModelDeps
import com.music.musica.ui.viewmodel.PlayerPort
import com.music.musica.ui.viewmodel.SearchPort
import com.music.musica.ui.viewmodel.SettingsAndUpdatesPort
import kotlinx.coroutines.CompletableDeferred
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
    fun signOut_clearSessionFailureKeepsTransitionJournalPending() = runTest(testDispatcher) {
        val deps = FakeMainViewModelDeps().apply {
            settingsPort.authSessionFlow.value = GoogleSession(cookie = "SAPISID=signed_in")
            settingsPort.clearSessionShouldSucceed = false
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.signOut()
        advanceUntilIdle()

        assertTrue("beginAccountTransition:signout" in deps.eventLog)
        assertTrue("clearSession" in deps.eventLog)
        assertFalse(
            "Journal must stay pending when the persisted session could not be cleared",
            "completeAccountTransition" in deps.eventLog,
        )
    }

    @Test
    fun signOut_journalAndClearBothFail_retriesJournalSoRestartCanFinishSignOut() = runTest(testDispatcher) {
        val deps = FakeMainViewModelDeps().apply {
            settingsPort.authSessionFlow.value = GoogleSession(cookie = "SAPISID=signed_in")
            settingsPort.clearSessionShouldSucceed = false
            settingsPort.beginTransitionShouldSucceed = false
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.signOut()
        advanceUntilIdle()

        assertEquals(
            "Journal must be retried when neither it nor the session clear persisted",
            2,
            deps.eventLog.count { it == "beginAccountTransition:signout" },
        )
        assertFalse("completeAccountTransition" in deps.eventLog)
    }

    @Test
    fun accountSwitch_journalFailureAbortsBeforeWipingCurrentAccount() = runTest(testDispatcher) {
        val deps = FakeMainViewModelDeps().apply {
            settingsPort.authSessionFlow.value = GoogleSession(cookie = "SAPISID=account_a")
            settingsPort.beginTransitionShouldSucceed = false
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()
        deps.eventLog.clear()

        vm.onGoogleSessionCaptured(YtMusicCapturedSession(cookie = "SAPISID=account_b"))
        advanceUntilIdle()

        // No destructive clear and no save without a persisted journal:
        // Account A remains signed in and untouched; user can retry.
        assertTrue("beginAccountTransition:switch" in deps.eventLog)
        assertFalse("clearSignedInAccountData" in deps.eventLog)
        assertFalse(deps.eventLog.any { it.startsWith("saveSession") })
        assertEquals("SAPISID=account_a", deps.settingsPort.authSessionFlow.value?.cookie)
    }

    @Test
    fun guestSignIn_journalFailureStillSignsIn() = runTest(testDispatcher) {
        val deps = FakeMainViewModelDeps().apply {
            settingsPort.beginTransitionShouldSucceed = false
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.onGoogleSessionCaptured(YtMusicCapturedSession(cookie = "SAPISID=guest_new"))
        advanceUntilIdle()

        // Guest sign-in wipes no account data, so a journal failure must not
        // lock the user out of signing in.
        assertTrue(deps.settingsPort.isSignedIn)
        assertEquals("SAPISID=guest_new", deps.settingsPort.authSessionFlow.value?.cookie)
    }

    @Test
    fun signInSaveFailure_restoresPendingSignOutJournalInsteadOfCompletingIt() = runTest(testDispatcher) {
        val deps = FakeMainViewModelDeps().apply {
            // Previous sign-out could not clear the persisted session.
            settingsPort.pendingTransitionReason = "signout"
            settingsPort.saveSessionShouldSucceed = false
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()
        deps.eventLog.clear()

        vm.onGoogleSessionCaptured(YtMusicCapturedSession(cookie = "SAPISID=new_user"))
        advanceUntilIdle()

        assertFalse(
            "Completing the journal would resurrect the uncleared old session",
            "completeAccountTransition" in deps.eventLog,
        )
        assertEquals("signout", deps.settingsPort.pendingTransitionReason)
        assertTrue(
            deps.eventLog.lastIndexOf("beginAccountTransition:signout") >
                deps.eventLog.indexOf("beginAccountTransition:signin"),
        )
    }

    @Test
    fun signInSuccess_journalRemovalFailureDowngradesPendingSignOutJournal() = runTest(testDispatcher) {
        val deps = FakeMainViewModelDeps().apply {
            settingsPort.pendingTransitionReason = "signout"
            settingsPort.completeTransitionShouldSucceed = false
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.onGoogleSessionCaptured(YtMusicCapturedSession(cookie = "SAPISID=new_user"))
        advanceUntilIdle()

        assertTrue(deps.settingsPort.isSignedIn)
        assertEquals(
            "Stale sign-out journal must not clear the newly saved session next launch",
            "signin",
            deps.settingsPort.pendingTransitionReason,
        )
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
    fun removeSongFromPlaylist_localDetail_updatesTracksAndShowsSuccessNotice() = runTest(testDispatcher) {
        val keep = sampleSong("keep_1")
        val remove = sampleSong("remove_1")
        val deps = FakeMainViewModelDeps().apply {
            library.localPlaylistDetails["local_7"] = DetailPage(
                browseId = "local_7",
                type = BrowseType.PLAYLIST,
                title = "Road Trip",
                tracks = listOf(remove, keep),
            )
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.openDetail("local_7")
        advanceUntilIdle()
        val route = vm.navigator.currentRoute() as AppRoute.Detail

        vm.removeSongFromPlaylist("local_7", remove)
        advanceUntilIdle()

        val page = (vm.detailStates.value[route.entryId] as UiState.Success).data
        assertEquals(listOf(keep), page.tracks)
        assertEquals(listOf("local_7" to "remove_1"), deps.library.removeSongFromPlaylistCalls)
        assertEquals(
            "res_${com.music.musica.R.string.toast_removed_from_playlist}",
            vm.libraryNotice.value,
        )
    }

    @Test
    fun removeSongFromPlaylist_remoteDetail_removesOneInstanceAndInvalidates() = runTest(testDispatcher) {
        val duplicateA = sampleSong("dup_1").copy(setVideoId = "SET_A")
        val duplicateB = sampleSong("dup_1").copy(setVideoId = "SET_B")
        val keep = sampleSong("keep_2")
        val deps = FakeMainViewModelDeps().apply {
            library.detailPages["VLPL_remote"] = Result.success(
                DetailPage(
                    browseId = "VLPL_remote",
                    type = BrowseType.PLAYLIST,
                    title = "Remote Mix",
                    tracks = listOf(duplicateA, keep, duplicateB),
                    isOwnedPlaylist = true,
                ),
            )
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.openDetail("VLPL_remote")
        advanceUntilIdle()
        val route = vm.navigator.currentRoute() as AppRoute.Detail

        vm.removeSongFromPlaylist("VLPL_remote", duplicateB)
        advanceUntilIdle()

        val page = (vm.detailStates.value[route.entryId] as UiState.Success).data
        assertEquals(
            "Only the instance with the matching setVideoId may be removed",
            listOf(duplicateA, keep),
            page.tracks,
        )
        assertTrue("VLPL_remote" in deps.library.invalidatedDetailIds)
        assertEquals(
            "res_${com.music.musica.R.string.toast_removed_from_playlist}",
            vm.libraryNotice.value,
        )
    }

    @Test
    fun removeSongFromPlaylist_failure_keepsTracksAndShowsFailureNotice() = runTest(testDispatcher) {
        val song = sampleSong("stay_1")
        val deps = FakeMainViewModelDeps().apply {
            library.failMutations = true
            library.localPlaylistDetails["local_8"] = DetailPage(
                browseId = "local_8",
                type = BrowseType.PLAYLIST,
                title = "Keep Mix",
                tracks = listOf(song),
            )
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.openDetail("local_8")
        advanceUntilIdle()
        val route = vm.navigator.currentRoute() as AppRoute.Detail

        vm.removeSongFromPlaylist("local_8", song)
        advanceUntilIdle()

        val page = (vm.detailStates.value[route.entryId] as UiState.Success).data
        assertEquals(listOf(song), page.tracks)
        assertEquals(
            "res_${com.music.musica.R.string.library_remove_from_playlist_failed}",
            vm.libraryNotice.value,
        )
    }

    @Test
    fun removeSongFromPlaylist_doubleTapWhileInFlight_onlyOneRemovalRuns() = runTest(testDispatcher) {
        val song = sampleSong("dup_tap").copy(setVideoId = "SET_1")
        val gate = CompletableDeferred<Boolean>()
        val deps = FakeMainViewModelDeps().apply {
            library.removeSongHandler = { gate.await() }
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.removeSongFromPlaylist("VLPL_remote", song)
        runCurrent()
        // Second tap on the same entry while the remote removal is running.
        vm.removeSongFromPlaylist("VLPL_remote", song)
        runCurrent()

        assertEquals(
            "Double-tap must not start a second removal",
            listOf("VLPL_remote" to "dup_tap"),
            deps.library.removeSongFromPlaylistCalls,
        )

        gate.complete(true)
        advanceUntilIdle()
        assertEquals(
            "res_${com.music.musica.R.string.toast_removed_from_playlist}",
            vm.libraryNotice.value,
        )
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

    @Test
    fun equalizerLiveOverlay_updatesSettingsImmediatelyBeforePersistenceDebounceCompletes() = runTest(testDispatcher) {
        val deps = FakeMainViewModelDeps()
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        // Dragging EQ Tone Pad must update vm.settings immediately via live overlay BEFORE the 200ms DataStore write
        vm.setEqualizerTone(x = 6, y = -4)
        runCurrent()
        assertEquals(6, vm.settings.value.equalizerToneX)
        assertEquals(-4, vm.settings.value.equalizerToneY)
        assertEquals("DataStore must still be waiting on 200ms debounce", 0, deps.settingsPort.eqToneWriteCount)

        // Dragging manual bands and balance must also reflect immediately before debounce completes
        val customBands = listOf(4f, 2f, 0f, -1f, 1f, 3f, 5f)
        vm.setEqualizerBands(customBands)
        vm.setEqualizerBalance(0.35f)
        runCurrent()
        assertEquals(customBands, vm.settings.value.equalizerBands)
        assertEquals(0.35f, vm.settings.value.equalizerBalance, 0.001f)
        assertEquals(0, deps.settingsPort.eqBalanceWriteCount)

        // After debounce completes, DataStore persists the same values cleanly
        advanceUntilIdle()
        assertEquals(6 to -4, deps.settingsPort.lastEqTone)
        assertEquals(customBands, deps.settingsPort.lastEqBands)
        assertEquals(0.35f, deps.settingsPort.lastEqBalance, 0.001f)
    }

    @Test
    fun accountSwitch_serializesJournalClearBeforeSaveAdoptAndSync_andClearsSearchAndQueue() = runTest(testDispatcher) {
        val deps = FakeMainViewModelDeps()
        val events = deps.eventLog
        deps.settingsPort.authSessionFlow.value = GoogleSession(cookie = "SAPISID=account_a")
        deps.settingsPort.profileToReturn = AccountProfile(name = "Brand Channel B", handle = "@brandb")
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        // Seed stale search & explore state from Account A
        vm.submitSearch("account a query")
        vm.ensureExploreLoaded()
        advanceUntilIdle()
        assertEquals("account a query", vm.searchQuery.value)
        assertNotNull(vm.searchResults.value)
        events.clear()

        vm.onGoogleSessionCaptured(
            YtMusicCapturedSession(
                cookie = "SAPISID=account_b",
                visitorData = "VIS_B",
                dataSyncId = "12345||",
                delegatedSessionId = "brand_page_99",
                authUser = "1",
                clientVersion = "1.20260401.01.00",
            ),
        )
        advanceUntilIdle()

        assertEquals("", vm.searchQuery.value)
        assertNull(vm.searchResults.value)
        assertEquals(1, deps.search.clearSearchHistoryCount)
        assertEquals(1, deps.browse.clearTopPicksCacheCount)
        assertEquals(1, deps.player.clearPlaybackQueueCount)
        assertEquals(1, deps.settingsPort.resetPoTokenCount)
        assertEquals(1, deps.settingsPort.clearLastPlayedCount)
        assertEquals("brand_page_99", deps.settingsPort.lastAdoptedPageId)
        assertEquals("12345||", deps.settingsPort.lastAdoptedDataSyncId)
        assertEquals("VIS_B", deps.settingsPort.lastAdoptedVisitorData)
        assertEquals("SAPISID=account_b", deps.settingsPort.lastProfileExpectedCookie)

        // Ordering invariants (#10): journal -> clearSignedInAccountData -> saveSession -> adoptSessionScope -> complete -> sync
        val idxBegin = events.indexOf("beginAccountTransition:switch")
        val idxClearDb = events.indexOf("clearSignedInAccountData")
        val idxClearQueue = events.indexOf("clearPlaybackQueue")
        val idxSave = events.indexOf("saveSession:SAPISID=account_b")
        val idxAdopt = events.indexOf("adoptSessionScope:brand_page_99")
        val idxComplete = events.indexOf("completeAccountTransition")
        val idxSync = events.indexOf("syncFromYouTubeMusic")

        assertTrue("Expected beginAccountTransition before DB clear: $events", idxBegin in 0 until idxClearDb)
        assertTrue("Expected clearPlaybackQueue before saveSession: $events", idxClearQueue in 0 until idxSave)
        assertTrue("Expected clearSignedInAccountData before saveSession: $events", idxClearDb in 0 until idxSave)
        assertTrue("Expected saveSession before adoptSessionScope: $events", idxSave < idxAdopt)
        assertTrue("Expected adoptSessionScope before completeAccountTransition: $events", idxAdopt < idxComplete)
        assertTrue("Expected completeAccountTransition before syncFromYouTubeMusic: $events", idxComplete < idxSync)
    }

    @Test
    fun lyricsController_discardsStaleRapidSkip_waitsForDuration_andPassesForceRefreshOnRetry() = runTest(testDispatcher) {
        val songA = sampleSong("skip_a", "Song A")
        val songB = sampleSong("skip_b", "Song B")
        val gateA = CompletableDeferred<LyricsResult?>()
        val lyricsA = LyricsResult(
            source = LyricsSourceId.LRCLIB,
            lines = listOf(LyricLine(0L, 2_000L, "Stale A")),
            isSynced = true,
            isWordSynced = false,
        )
        val lyricsB = LyricsResult(
            source = LyricsSourceId.LRCLIB,
            lines = listOf(LyricLine(0L, 2_000L, "Fresh B")),
            isSynced = true,
            isWordSynced = false,
        )
        val deps = FakeMainViewModelDeps().apply {
            lyricsPort.deferredByVideoId["skip_a"] = gateA
            lyricsPort.resultByVideoId["skip_b"] = lyricsB
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        // Start Track A (suspended), then rapidly skip to Track B before A completes
        deps.player.stateFlow.value = PlayerUiState(currentSong = songA, isPlaying = true)
        runCurrent()
        deps.player.stateFlow.value = PlayerUiState(currentSong = songB, isPlaying = true)
        advanceUntilIdle()

        assertEquals("Fresh B", (vm.lyricsState.value as UiState.Success).data?.lines?.first()?.text)

        // Now complete Track A's stale deferred — it must NOT clobber Track B's lyrics
        gateA.complete(lyricsA)
        advanceUntilIdle()
        assertEquals("Fresh B", (vm.lyricsState.value as UiState.Success).data?.lines?.first()?.text)

        // Explicit retryLyrics must pass forceRefresh = true
        vm.retryLyrics()
        advanceUntilIdle()
        assertEquals(true, deps.lyricsPort.lastForceRefresh)

        // Track with durationMs == 0L waits until playbackProgress reports real duration
        val zeroDurSong = sampleSong("zero_dur", "Unknown Duration").copy(durationMs = 0L)
        deps.lyricsPort.resultByVideoId["zero_dur"] = lyricsB
        deps.player.progressFlow.value = PlaybackProgress(positionMs = 0L, durationMs = 0L)
        deps.player.stateFlow.value = PlayerUiState(currentSong = zeroDurSong, isPlaying = true)
        advanceTimeBy(200L)
        runCurrent()
        assertTrue(
            "Lyrics fetch should wait briefly while durationMs == 0L",
            deps.lyricsPort.recordedQueries.none { it.videoId == "zero_dur" },
        )

        deps.player.progressFlow.value = PlaybackProgress(positionMs = 100L, durationMs = 215_000L)
        advanceUntilIdle()
        val zeroQuery = deps.lyricsPort.recordedQueries.last { it.videoId == "zero_dur" }
        assertEquals(215_000L, zeroQuery.durationMs)
    }

    @Test
    fun lyricsController_manualProviderTap_keepsBackgroundRaceAlive() = runTest(testDispatcher) {
        val song = sampleSong("race_1", "Race Track")
        val raceGate = CompletableDeferred<LyricsResult?>()
        val manualResult = LyricsResult(
            source = LyricsSourceId.GENIUS,
            lines = listOf(LyricLine(0L, 1_000L, "Manual Genius")),
            isSynced = false,
            isWordSynced = false,
        )
        val bgResult = LyricsResult(
            source = LyricsSourceId.LRCLIB,
            lines = listOf(LyricLine(0L, 1_000L, "Background LRCLIB")),
            isSynced = true,
            isWordSynced = false,
        )
        val deps = FakeMainViewModelDeps().apply {
            lyricsPort.deferredByVideoId["race_1"] = raceGate
            lyricsPort.singleProviderBySource[LyricsSourceId.GENIUS] = manualResult
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        deps.player.stateFlow.value = PlayerUiState(currentSong = song, isPlaying = true)
        runCurrent()

        // Tapping a manual provider while background race is active applies manual result WITHOUT cancelling race
        vm.selectOrFetchLyricsProvider(song, LyricsSourceId.GENIUS)
        advanceUntilIdle()
        assertEquals(LyricsSourceId.GENIUS, (vm.lyricsState.value as UiState.Success).data?.source)
        assertFalse("Background race job must remain alive after manual provider tap", deps.lyricsPort.lastFetchCancelled)

        // When background race later finishes, it populates provider status without overwriting manual choice
        raceGate.complete(bgResult)
        advanceUntilIdle()
        assertEquals(LyricsProviderStatus.FOUND, vm.lyricsProviderStatuses.value[LyricsSourceId.LRCLIB])
        assertEquals(LyricsSourceId.GENIUS, (vm.lyricsState.value as UiState.Success).data?.source)
    }

    @Test
    fun streamingQualityChange_evictsDiskAndMemoryStreamCaches_andWifiOnlyAppliesRequirement() = runTest(testDispatcher) {
        val deps = FakeMainViewModelDeps()
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.setWifiQuality(AudioQuality.HIGH)
        advanceUntilIdle()
        assertEquals(1, deps.settingsPort.clearStreamDiskCacheCount)
        assertEquals(1, deps.settingsPort.clearStreamCacheCount)

        vm.setCellularQuality(AudioQuality.LOW)
        advanceUntilIdle()
        assertEquals(2, deps.settingsPort.clearStreamDiskCacheCount)
        assertEquals(2, deps.settingsPort.clearStreamCacheCount)

        vm.setWifiOnlyDownloads(true)
        advanceUntilIdle()
        assertEquals(listOf(true), deps.settingsPort.appliedWifiOnlyValues)
    }

    @Test
    fun replaceBackupImport_reloadsFeedsClearsStaleDetails_andSurfacesSkippedEntries() = runTest(testDispatcher) {
        val deps = FakeMainViewModelDeps().apply {
            library.detailPages["MPRE_old"] = Result.success(
                DetailPage(
                    browseId = "MPRE_old",
                    type = BrowseType.ALBUM,
                    title = "Old Album",
                ),
            )
            settingsPort.parsedImportResult = BackupImportResult.Success(
                schemaVersion = 2,
                mode = BackupImportMode.REPLACE,
                songsImported = 10,
                playlistsImported = 2,
                historyImported = 25,
                artistsImported = 3,
                collectionsImported = 1,
                restoredLanguage = AppLanguage.SYSTEM,
                skippedEntries = 4,
            )
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.openDetail("MPRE_old")
        advanceUntilIdle()
        assertTrue(vm.navigator.currentRoute() is AppRoute.Detail)
        val homeLoadsBefore = deps.browse.homeLoadCount

        val parsed = ParsedBackup.FullV2(data = MusicaBackupV2(), skippedEntries = 4)
        val result = vm.importParsedBackup(parsed, BackupImportMode.REPLACE)
        advanceUntilIdle()

        assertTrue(result is BackupImportResult.Success)
        assertEquals(4, (result as BackupImportResult.Success).skippedEntries)
        assertTrue("Stale detail pages must be cleared on REPLACE restore", vm.navigator.isEmpty)
        assertTrue("Home must reload after REPLACE restore", deps.browse.homeLoadCount > homeLoadsBefore)
        assertTrue("TopPicks cache must clear after REPLACE restore", deps.browse.clearTopPicksCacheCount >= 1)
    }

    @Test
    fun databaseRecoveryNotice_isSurfacedOnceAndConsumed_andRestoreDeletedPlaylistStaysLocal() = runTest(testDispatcher) {
        val deps = FakeMainViewModelDeps().apply {
            settingsPort.pendingDatabaseRecoveryNotice = true
            settingsPort.authSessionFlow.value = GoogleSession(cookie = "SAPISID=signed_in")
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        assertTrue("Expected DB recovery notice on startup", vm.databaseRecoveredNotice.value)
        vm.consumeDatabaseRecoveredNotice()
        assertFalse(vm.databaseRecoveredNotice.value)

        // L-16: restoring a deleted local playlist must use createLocalOnlyPlaylist, never remote createPlaylist
        val snapshot = DeletedLocalPlaylistSnapshot(title = "Local Mix", tracks = listOf(sampleSong("t1")))
        vm.restoreDeletedPlaylist(snapshot)
        advanceUntilIdle()
        assertEquals(1, deps.library.createLocalOnlyPlaylistCount)
        assertEquals(0, deps.library.createRemoteOrStatusPlaylistCount)
    }

    @Test
    fun saveSessionFailure_completesJournalAndRecoversFeedsOnSignInAndAccountSwitch() = runTest(testDispatcher) {
        // Case 1: Guest -> Sign-in saveSession failure must NOT strand Home/Explore/Mixes on Loading
        val guestDeps = FakeMainViewModelDeps().apply {
            settingsPort.saveSessionShouldSucceed = false
        }
        val (guestVm, _) = createVm(guestDeps)
        advanceUntilIdle()
        val guestHomeLoadsBefore = guestDeps.browse.homeLoadCount

        guestVm.onGoogleSessionCaptured(YtMusicCapturedSession(cookie = "SAPISID=new_user"))
        advanceUntilIdle()

        assertTrue("completeAccountTransition must run on guest sign-in failure", "completeAccountTransition" in guestDeps.eventLog)
        assertTrue("Home must reload instead of stranding on Loading", guestDeps.browse.homeLoadCount > guestHomeLoadsBefore)
        assertTrue(guestVm.homeState.value is UiState.Success)

        // Case 2: Account A -> Account B switch saveSession failure must clear journal & recover Account A
        val switchDeps = FakeMainViewModelDeps().apply {
            settingsPort.authSessionFlow.value = GoogleSession(cookie = "SAPISID=account_a")
            settingsPort.saveSessionShouldSucceed = false
        }
        val (switchVm, _) = createVm(switchDeps)
        advanceUntilIdle()
        val switchHomeLoadsBefore = switchDeps.browse.homeLoadCount

        switchVm.onGoogleSessionCaptured(YtMusicCapturedSession(cookie = "SAPISID=account_b"))
        advanceUntilIdle()

        assertTrue(
            "completeAccountTransition must run on failed switch so next launch doesn't wipe Account A",
            "completeAccountTransition" in switchDeps.eventLog,
        )
        assertTrue("Must re-adopt preserved Account A scope", "adoptPersistedBrandChannelScope" in switchDeps.eventLog)
        assertTrue("Must re-sync preserved Account A library", switchDeps.library.syncCount >= 1)
        assertTrue("Home must reload on failed account switch", switchDeps.browse.homeLoadCount > switchHomeLoadsBefore)
        assertTrue(switchVm.homeState.value is UiState.Success)
    }

    @Test
    fun accountSwitch_notifiesStreamSessionChangedStrictlyAfterSaveSessionAndAdoptScope() = runTest(testDispatcher) {
        val deps = FakeMainViewModelDeps().apply {
            settingsPort.authSessionFlow.value = GoogleSession(cookie = "SAPISID=old_acct")
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()
        deps.eventLog.clear()

        vm.onGoogleSessionCaptured(
            YtMusicCapturedSession(
                cookie = "SAPISID=new_acct",
                delegatedSessionId = "brand_99",
            ),
        )
        advanceUntilIdle()

        val saveIdx = deps.eventLog.indexOf("saveSession:SAPISID=new_acct")
        val adoptIdx = deps.eventLog.indexOf("adoptSessionScope:brand_99")
        val notifyIdx = deps.eventLog.indexOf("notifyStreamSessionChanged")
        assertTrue("saveSession must run before adoptSessionScope", saveIdx >= 0 && adoptIdx > saveIdx)
        assertTrue("notifyStreamSessionChanged must run strictly after adoptSessionScope", notifyIdx > adoptIdx)
    }

    @Test
    fun lyricsController_ignoresPreviousTrackDurationWhenCurrentTrackDurationIsZero() = runTest(testDispatcher) {
        val deps = FakeMainViewModelDeps()
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        // Previous track A left durationMs = 240_000L in playbackProgress
        deps.player.progressFlow.value = PlaybackProgress(videoId = "track_a", positionMs = 239_000L, durationMs = 240_000L)
        val trackB = sampleSong("track_b").copy(durationMs = 0L)
        deps.lyricsPort.resultByVideoId["track_b"] = LyricsResult(
            source = LyricsSourceId.LRCLIB,
            lines = listOf(LyricLine(0L, 1_000L, "Track B lyric")),
            isSynced = true,
            isWordSynced = false,
        )

        deps.player.stateFlow.value = PlayerUiState(currentSong = trackB)
        advanceTimeBy(200L)
        // Track B's own duration arrives before timeout
        deps.player.progressFlow.value = PlaybackProgress(videoId = "track_b", positionMs = 200L, durationMs = 155_000L)
        advanceUntilIdle()

        val query = deps.lyricsPort.recordedQueries.lastOrNull { it.videoId == "track_b" }
        assertNotNull("Expected lyrics fetch for track_b", query)
        assertEquals("Must wait for track_b duration instead of using stale track_a 240s", 155_000L, query!!.durationMs)
    }

    @Test
    fun liveEqOverlay_togglePreservesPendingEditsAndCustomPresetIsNoOp() = runTest(testDispatcher) {
        val deps = FakeMainViewModelDeps().apply {
            settingsPort.settingsFlow.value = UserSettings(
                equalizerEnabled = true,
                equalizerMode = EqualizerMode.MANUAL,
                equalizerBands = listOf(4f, 3f, 2f, 1f, 0f, 0f, -1f, -2f, 1f, 2f),
            )
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        // Tweak balance, then A/B toggle EQ off within 50ms -> pending balance write MUST NOT be cancelled!
        vm.setEqualizerBalance(0.45f)
        advanceTimeBy(50L)
        vm.setEqualizerEnabled(false)
        advanceUntilIdle()

        assertEquals("A/B toggling EQ must not drop pending balance write", 1, deps.settingsPort.eqBalanceWriteCount)
        assertEquals(0.45f, deps.settingsPort.lastEqBalance, 0.001f)

        // Tweak Tone Pad, then switch Dynamic -> Manual within 50ms -> pending tone write MUST NOT be dropped!
        vm.setEqualizerTone(2, -1)
        advanceTimeBy(50L)
        vm.setEqualizerMode(EqualizerMode.MANUAL)
        advanceUntilIdle()

        assertEquals("Switching EQ mode must not drop pending tone write", 1, deps.settingsPort.eqToneWriteCount)
        assertEquals(2 to -1, deps.settingsPort.lastEqTone)

        // Selecting EqualizerPreset.CUSTOM must NOT overwrite live sliders with flat zeros
        val beforeBands = vm.settings.value.equalizerBands
        vm.setEqualizerPreset(EqualizerPreset.CUSTOM)
        advanceUntilIdle()
        assertEquals("CUSTOM preset must not flatten UI sliders to zeros", beforeBands, vm.settings.value.equalizerBands)
        assertNull("CUSTOM preset must not dispatch redundant persist", deps.settingsPort.lastEqPreset)
    }

    @Test
    fun sameAccountBrandChannelRelogin_saveSessionFailureRestoresScopeAndRemoteLibrary() = runTest {
        val deps = FakeMainViewModelDeps().apply {
            settingsPort.authSessionFlow.value = GoogleSession(
                cookie = "SAPISID=same_cookie; SID=1",
                delegatedSessionId = "brand_original",
            )
            settingsPort.saveSessionShouldSucceed = false
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()
        deps.eventLog.clear()

        vm.onGoogleSessionCaptured(
            YtMusicCapturedSession(
                cookie = "SAPISID=same_cookie; SID=1",
                delegatedSessionId = "brand_new",
            ),
        )
        advanceUntilIdle()

        assertTrue("Failed same-account re-login must complete journal", "completeAccountTransition" in deps.eventLog)
        assertTrue(
            "Failed same-account re-login must restore original Brand Channel scope",
            "adoptPersistedBrandChannelScope" in deps.eventLog,
        )
        assertTrue(
            "Failed same-account re-login must re-sync signed-in library",
            "syncFromYouTubeMusic" in deps.eventLog,
        )
    }

    @Test
    fun openDetail_withLocalPlaylistId_opensLocalWithoutCallingRemoteApi() = runTest {
        val deps = FakeMainViewModelDeps().apply {
            library.localPlaylistDetails["local_abc"] = DetailPage(
                browseId = "local_abc",
                type = BrowseType.PLAYLIST,
                title = "Local Mix",
            )
        }
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.openDetail("local_abc")
        advanceUntilIdle()

        val route = vm.navigator.currentRoute() as AppRoute.Detail
        assertTrue("local_* browseId must open with isLocalPlaylist = true", route.isLocalPlaylist)
        assertTrue("Must NOT call remote loadDetail for local_* playlist", deps.library.loadDetailCalls.isEmpty())
    }

    @Test
    fun playTracksAndShelfTap_withDefaultNullShuffled_passesNullInsteadOfForcingFalse() = runTest {
        val deps = FakeMainViewModelDeps()
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        val tracks = listOf(Song(videoId = "s1", title = "S1"), Song(videoId = "s2", title = "S2"))
        vm.playTracks(tracks, startIndex = 1)
        assertEquals(1, deps.player.playQueueCalls)
        assertNull("playTracks default shuffled must pass null to preserve active shuffle", deps.player.lastShuffled)

        vm.handleShelfItemClick(ShelfItem.Track(tracks[0]), contextTracks = tracks)
        assertEquals(2, deps.player.playQueueCalls)
        assertNull("Tapping track in shelf must pass shuffled = null", deps.player.lastShuffled)
    }

    @Test
    fun backupImportStateAndNotice_surviveControllerLifecycleAndReloadOnLanguageChange() = runTest {
        val deps = FakeMainViewModelDeps()
        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        val preview = ParsedBackup.FullV2(
            data = MusicaBackupV2(
                settings = UserSettings(appLanguage = AppLanguage.INDONESIAN),
                songs = listOf(com.music.musica.data.backup.SongBackup(videoId = "b1", title = "Backup Song")),
            ),
            skippedEntries = 2,
        )
        vm.setPendingBackupImport(preview)
        assertEquals(preview, vm.pendingBackupImport.value)
        vm.clearPendingBackupImport()
        assertNull(vm.pendingBackupImport.value)

        vm.postBackupNotice("Restored with 2 skipped")
        assertEquals("Restored with 2 skipped", vm.backupNotice.value)
        vm.consumeBackupNotice()
        assertNull(vm.backupNotice.value)

        deps.browse.homeLoadCount = 0
        deps.settingsPort.parsedImportResult = BackupImportResult.Success(
            schemaVersion = 2,
            mode = BackupImportMode.MERGE,
            songsImported = 1,
            playlistsImported = 0,
            historyImported = 0,
            artistsImported = 0,
            collectionsImported = 0,
            restoredLanguage = AppLanguage.INDONESIAN,
        )
        vm.importParsedBackup(preview, BackupImportMode.MERGE)
        advanceUntilIdle()
        assertTrue(
            "MERGE import that changes appLanguage must reload localized feeds",
            deps.browse.homeLoadCount > 0,
        )
    }

    @Test
    fun coldStart_defersTopPicksRefreshAndMixesAndLibraryUntilStartupReadyCompletes() = runTest {
        val startupGate = CompletableDeferred<Unit>()
        val deps = FakeMainViewModelDeps().apply {
            settingsPort.startupReadyGate = startupGate
            settingsPort.authLoadedFlow.value = false
        }
        val (vm, _) = createVm(deps)
        runCurrent()

        // Simulate ON_RESUME + rapid Mixes & Library tab clicks before KeystoreAuthStore finishes loading.
        vm.refreshTopPicksIfStale()
        vm.ensureMixesLoaded()
        vm.ensureRemoteLibraryLoaded()
        runCurrent()

        assertEquals("ON_RESUME must NOT trigger guest Top Picks build before initial startup load", 0, deps.browse.buildTopPicksCalls)
        assertEquals("Mixes tab must wait for startupReady before loading", 0, deps.browse.loadMixesSignedInCalls.size)
        assertEquals("Remote library must wait for startupReady before checking isSignedIn", 0, deps.library.loadRemoteLibraryCalls)

        // Complete startup with a signed-in account.
        deps.settingsPort.authSessionFlow.value = GoogleSession(cookie = "SAPISID=cold_signed_in")
        deps.browse.isSignedIn = true
        deps.browse.authIdentityKey = "signed:abc"
        deps.settingsPort.authLoadedFlow.value = true
        startupGate.complete(Unit)
        advanceUntilIdle()

        assertEquals("Mixes must load ONCE with signed-in state after startupReady", listOf(true), deps.browse.loadMixesSignedInCalls)
        assertEquals("Remote library must load once signed-in auth is settled", 1, deps.library.loadRemoteLibraryCalls)
        assertTrue("Top Picks must build after startupReady completes", deps.browse.buildTopPicksCalls >= 1)
    }

    @Test
    fun coldStart_defersSignOutAndEnsureExploreLoadedUntilStartupReady() = runTest {
        val startupGate = CompletableDeferred<Unit>()
        val deps = FakeMainViewModelDeps().apply {
            settingsPort.startupReadyGate = startupGate
            settingsPort.authSessionFlow.value = GoogleSession(cookie = "SAPISID=initial")
            browse.isSignedIn = true
        }
        val (vm, _) = createVm(deps)
        runCurrent()

        vm.ensureExploreLoaded()
        vm.signOut()
        runCurrent()

        assertEquals("Explore must wait for startupReady", 0, deps.browse.exploreLoadCount)
        assertFalse("signOut must wait for startupReady before clearing session", deps.eventLog.contains("clearSession"))

        startupGate.complete(Unit)
        advanceUntilIdle()

        assertTrue("Explore should load after startupReady", deps.browse.exploreLoadCount >= 1)
        assertTrue("signOut should execute after startupReady", deps.eventLog.contains("clearSession"))
    }

    @Test
    fun loadMoreDetail_preservesDuplicateSongsWithDistinctSetVideoId() = runTest {
        val deps = FakeMainViewModelDeps()
        val firstSong = Song(videoId = "dup_vid", title = "Duplicate", setVideoId = "set_1")
        val secondOccurrence = Song(videoId = "dup_vid", title = "Duplicate", setVideoId = "set_2")
        deps.library.detailPages["VLPL_dup"] = Result.success(
            DetailPage(
                browseId = "VLPL_dup",
                type = BrowseType.PLAYLIST,
                title = "Playlist",
                tracks = listOf(firstSong),
                continuation = "CONT_1",
            ),
        )
        deps.library.detailContinuationResults["CONT_1"] = ArrayDeque(
            listOf(Result.success(listOf(firstSong, secondOccurrence) to null)),
        )

        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.openDetail("VLPL_dup")
        advanceUntilIdle()
        vm.loadMoreDetail()
        advanceUntilIdle()

        val top = vm.navigator.currentRoute() as com.music.musica.ui.navigation.AppRoute.Detail
        val tracks = (vm.detailStates.value[top.entryId] as UiState.Success).data.tracks
        assertEquals(listOf("set_1", "set_2"), tracks.map { it.setVideoId })
    }

    @Test
    fun addSongToPlaylist_updatesOpenRemotePlaylistDetailRoute() = runTest {
        val deps = FakeMainViewModelDeps()
        val existing = Song(videoId = "v1", title = "Song 1", setVideoId = "s1")
        val added = Song(videoId = "v2", title = "Song 2")
        deps.library.detailPages["VLPL_remote"] = Result.success(
            DetailPage(
                browseId = "VLPL_remote",
                type = BrowseType.PLAYLIST,
                title = "Remote Playlist",
                tracks = listOf(existing),
            ),
        )

        val (vm, _) = createVm(deps)
        advanceUntilIdle()

        vm.openDetail("VLPL_remote")
        advanceUntilIdle()

        // Make next loadDetail return empty so optimistic append must stay intact (or server result when present)
        deps.library.detailPages["VLPL_remote"] = Result.success(
            DetailPage(
                browseId = "VLPL_remote",
                type = BrowseType.PLAYLIST,
                title = "Remote Playlist",
                tracks = listOf(existing, added.copy(setVideoId = "s2")),
            ),
        )

        vm.addSongToPlaylist("PL_remote", added)
        advanceUntilIdle()

        val top = vm.navigator.currentRoute() as com.music.musica.ui.navigation.AppRoute.Detail
        val tracks = (vm.detailStates.value[top.entryId] as UiState.Success).data.tracks
        assertEquals(listOf("v1", "v2"), tracks.map { it.videoId })
    }
}

private class FakeMainViewModelDeps : MainViewModelDeps {
    val eventLog = mutableListOf<String>()
    override val browse = FakeBrowseFeedPort()
    override val search = FakeSearchPort()
    override val library = FakeLibraryPort(eventLog)
    override val player = FakePlayerPort(eventLog)
    val lyricsPort = FakeLyricsPort()
    override val lyrics: LyricsPort get() = lyricsPort
    val settingsPort = FakeSettingsAndUpdatesPort(eventLog)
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
    var homeLoadCount = 0
    var exploreLoadCount = 0
    var clearTopPicksCacheCount = 0
    var buildTopPicksCalls = 0
    val loadMixesSignedInCalls = mutableListOf<Boolean>()

    override suspend fun loadHome(continuation: String?): Result<BrowsePage> {
        homeLoadCount++
        return homePages[continuation] ?: Result.success(BrowsePage(emptyList()))
    }
    override suspend fun loadExploreFeed(): Result<ExploreFeed> {
        exploreLoadCount++
        return exploreResult
    }
    override suspend fun fetchCategoryCover(browseId: String, params: String?): String? = null
    override suspend fun loadMixesFeed(isSignedIn: Boolean, isEnglishLocale: Boolean): Result<MixesFeed> {
        loadMixesSignedInCalls += isSignedIn
        return mixesResult
    }
    override suspend fun loadTopPicksCache(): StoredTopPicks? = null
    override suspend fun saveTopPicksCache(stored: StoredTopPicks) = Unit
    override suspend fun clearTopPicksCache() { clearTopPicksCacheCount++ }
    override fun seedArtistPortraits(photos: Map<String, String>) = Unit
    override fun snapshotArtistPortraits(): Map<String, String> = emptyMap()
    override suspend fun buildTopPicks(
        homeShelves: List<HomeShelf>,
        local: TopPicksEngine.LocalTaste,
        isSignedIn: Boolean,
        isEnglishLocale: Boolean,
    ): List<TopPick> {
        buildTopPicksCalls++
        return emptyList()
    }
    override suspend fun resolveTopPickQueue(
        pick: TopPick,
        localHistorySongs: List<Song>,
        isSignedIn: Boolean,
    ): Result<List<Song>> =
        Result.success(emptyList())
    override fun observeReplay(period: ReplayPeriod): Flow<ReplaySummary> = flowOf(ReplaySummary())
}

private class FakeSearchPort : SearchPort {
    var suggestionResult = InnertubeParsers.SearchSuggestionBundle(emptyList(), emptyList())
    val pages = mutableMapOf<Triple<String, SearchFilter, String?>, Result<SearchPage>>()
    val continuationQueue = mutableMapOf<String, ArrayDeque<Result<SearchPage>>>()
    var clearSearchHistoryCount = 0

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
    override suspend fun clearSearchHistory() { clearSearchHistoryCount++ }
}

private class FakeLibraryPort(
    private val eventLog: MutableList<String>,
) : LibraryPort {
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
    val loadDetailCalls = mutableListOf<String>()
    var syncCount = 0
    var loadRemoteLibraryCalls = 0
    var clearRemotePlaylistsCount = 0
    var createLocalOnlyPlaylistCount = 0
    var createRemoteOrStatusPlaylistCount = 0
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

    override suspend fun loadDetail(browseId: String, params: String?, forceRefresh: Boolean): Result<DetailPage> {
        loadDetailCalls += browseId
        return detailPages[browseId] ?: Result.failure(IllegalArgumentException("Missing $browseId"))
    }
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
    override suspend fun loadRemoteLibrary(): Result<List<HomeShelf>> {
        loadRemoteLibraryCalls++
        return Result.success(emptyList())
    }
    override fun invalidateDetail(browseId: String) {
        invalidatedDetailIds += browseId
    }
    override suspend fun toggleLike(song: Song): Boolean = !failMutations
    override suspend fun toggleDislike(song: Song): Boolean = !failMutations
    override suspend fun upNext(videoId: String, playlistId: String?): List<Song> = emptyList()
    override suspend fun createPlaylist(title: String): UserPlaylist =
        UserPlaylist(playlistId = "pl_new", title = title, songCount = 0)
    override suspend fun createPlaylistWithStatus(title: String): com.music.musica.data.repository.PlaylistCreateResult {
        createRemoteOrStatusPlaylistCount++
        return com.music.musica.data.repository.PlaylistCreateResult(
            playlist = createPlaylist(title),
            fellBackToLocal = fellBackToLocalOnCreate,
        )
    }
    override suspend fun createLocalOnlyPlaylist(title: String): UserPlaylist {
        createLocalOnlyPlaylistCount++
        return UserPlaylist(playlistId = "local_restored", title = title, songCount = 0, isRemoteYtm = false)
    }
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
    val removeSongFromPlaylistCalls = mutableListOf<Pair<String, String>>()
    val invalidatedDetailIds = mutableListOf<String>()
    var removeSongHandler: (suspend () -> Boolean)? = null
    override suspend fun removeSongFromPlaylist(playlistId: String, song: Song): Boolean {
        removeSongFromPlaylistCalls += playlistId to song.videoId
        removeSongHandler?.let { return it() }
        if (failMutations) return false
        localPlaylistDetails[playlistId]?.let { page ->
            localPlaylistDetails[playlistId] = page.copy(
                tracks = page.tracks.filterNot { it.videoId == song.videoId },
            )
        }
        return true
    }
    override suspend fun syncFromYouTubeMusic() {
        syncCount++
        eventLog += "syncFromYouTubeMusic"
    }
    override suspend fun clearSignedInAccountData() {
        clearRemotePlaylistsCount++
        eventLog += "clearSignedInAccountData"
    }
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

private class FakePlayerPort(
    private val eventLog: MutableList<String>,
) : PlayerPort {
    val stateFlow = MutableStateFlow(PlayerUiState())
    val progressFlow = MutableStateFlow(PlaybackProgress())
    override val state: StateFlow<PlayerUiState> = stateFlow
    override val progress: StateFlow<PlaybackProgress> = progressFlow

    var connectCount = 0
    var lastPlaybackSpeed = 1f
    var clearPlaybackQueueCount = 0
    var playQueueCalls = 0
    var lastShuffled: Boolean? = false

    override fun connect() { connectCount++ }
    override fun playQueue(
        songs: List<Song>,
        startIndex: Int,
        shuffled: Boolean?,
        sourceLabel: String?,
        sourceBrowseId: String?,
    ) {
        playQueueCalls++
        lastShuffled = shuffled
    }
    override fun playSong(song: Song, sourceLabel: String?, sourceBrowseId: String?) = Unit
    override fun playNext(song: Song) = Unit
    override fun playNextAll(songs: List<Song>) = Unit
    override fun addToQueue(song: Song) = Unit
    override fun addAllToQueue(songs: List<Song>) = Unit
    override fun moveQueueItem(from: Int, to: Int) = Unit
    override fun removeQueueItem(index: Int) = Unit
    override fun clearUpcomingQueue() = Unit
    override fun clearPlaybackQueue() {
        clearPlaybackQueueCount++
        eventLog += "clearPlaybackQueue"
    }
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
    val deferredByVideoId = mutableMapOf<String, CompletableDeferred<LyricsResult?>>()
    val singleProviderBySource = mutableMapOf<LyricsSourceId, LyricsResult>()
    val transportErrorVideoIds = mutableSetOf<String>()
    val savedOffsets = mutableMapOf<String, Long>()
    val recordedQueries = mutableListOf<LyricsQuery>()
    var lastForceRefresh: Boolean? = null
    var lastFetchCancelled: Boolean = false

    override suspend fun fetchLyrics(
        query: LyricsQuery,
        enabledSources: Set<LyricsSourceId>,
        priorityOrder: List<LyricsSourceId>,
        preferWordSynced: Boolean,
        forceSource: LyricsSourceId?,
        onProviderStatus: (LyricsSourceId, LyricsProviderStatus, LyricsResult?) -> Unit,
        forceRefresh: Boolean,
    ): LyricsResult? {
        recordedQueries += query
        lastForceRefresh = forceRefresh
        val deferred = deferredByVideoId[query.videoId]
        val result = if (deferred != null) {
            try {
                deferred.await()
            } catch (ce: kotlinx.coroutines.CancellationException) {
                lastFetchCancelled = true
                throw ce
            }
        } else {
            resultByVideoId[query.videoId]
        }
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
        forceRefresh: Boolean,
    ): com.music.musica.data.lyrics.LyricsFetchOutcome {
        if (query.videoId in transportErrorVideoIds) {
            recordedQueries += query
            lastForceRefresh = forceRefresh
            return com.music.musica.data.lyrics.LyricsFetchOutcome(
                result = null,
                allFailedDueToTransport = true,
                lastError = java.io.IOException("All lyrics providers unreachable"),
            )
        }
        val res = fetchLyrics(
            query = query,
            enabledSources = enabledSources,
            priorityOrder = priorityOrder,
            preferWordSynced = preferWordSynced,
            forceSource = forceSource,
            onProviderStatus = onProviderStatus,
            forceRefresh = forceRefresh,
        )
        return com.music.musica.data.lyrics.LyricsFetchOutcome(result = res)
    }

    override suspend fun fetchSingleProvider(query: LyricsQuery, source: LyricsSourceId): LyricsResult? =
        singleProviderBySource[source] ?: resultByVideoId[query.videoId]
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

private class FakeSettingsAndUpdatesPort(
    private val eventLog: MutableList<String>,
) : SettingsAndUpdatesPort {
    val settingsFlow = MutableStateFlow(UserSettings(onboardingCompleted = true))
    val loadedSettingsFlow = MutableStateFlow<UserSettings?>(settingsFlow.value)
    val authSessionFlow = MutableStateFlow<GoogleSession?>(null)
    val authNoticeFlow = MutableStateFlow<AuthStoreNotice?>(null)
    val networkTypeFlow = MutableStateFlow(NetworkType.WIFI)
    val availableUpdateFlow = MutableStateFlow<UpdateInfo?>(null)
    val updateDownloadStateFlow = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)

    var saveSessionShouldSucceed = true
    var clearSessionShouldSucceed = true
    var beginTransitionShouldSucceed = true
    var completeTransitionShouldSucceed = true
    var pendingTransitionReason: String? = null
    var clearWebViewCookiesCount = 0
    var clearStreamCacheCount = 0
    var clearStreamDiskCacheCount = 0
    var resetPoTokenCount = 0
    var clearLastPlayedCount = 0
    var pendingDatabaseRecoveryNotice = false
    var profileToReturn: AccountProfile? = null
    var lastProfileExpectedCookie: String? = null
    var lastAdoptedPageId: String? = null
    var lastAdoptedDataSyncId: String? = null
    var lastAdoptedVisitorData: String? = null
    val appliedWifiOnlyValues = mutableListOf<Boolean>()
    var parsedImportResult: BackupImportResult = BackupImportResult.Success(
        schemaVersion = 2,
        mode = BackupImportMode.MERGE,
        songsImported = 0,
        playlistsImported = 0,
        historyImported = 0,
        artistsImported = 0,
        collectionsImported = 0,
        restoredLanguage = AppLanguage.SYSTEM,
    )

    var eqBandsWriteCount = 0
    var eqToneWriteCount = 0
    var eqBalanceWriteCount = 0
    var lastEqBands: List<Float> = emptyList()
    var lastEqTone: Pair<Int, Int>? = null
    var lastEqBalance: Float = 0f
    var lastEqPreset: EqualizerPreset? = null

    val authLoadedFlow = MutableStateFlow(true)
    var startupReadyGate: CompletableDeferred<Unit>? = null

    override val loadedSettings: StateFlow<UserSettings?> = loadedSettingsFlow
    override val settings: StateFlow<UserSettings> = settingsFlow
    override val authSession: StateFlow<GoogleSession?> = authSessionFlow
    override val authLoaded: StateFlow<Boolean> = authLoadedFlow
    override val authNotice: StateFlow<AuthStoreNotice?> = authNoticeFlow
    override val networkType: StateFlow<NetworkType> = networkTypeFlow
    override val availableUpdate: StateFlow<UpdateInfo?> = availableUpdateFlow
    override val updateDownloadState: StateFlow<UpdateDownloadState> = updateDownloadStateFlow
    override val appInstalledAtMs: Long = 1_700_000_000_000L
    override val isSignedIn: Boolean get() = authSessionFlow.value?.isSignedIn == true

    override suspend fun awaitStartupReady() {
        startupReadyGate?.await()
    }

    override fun beginAccountTransition(reason: String): Boolean {
        eventLog += "beginAccountTransition:$reason"
        if (beginTransitionShouldSucceed) pendingTransitionReason = reason
        return beginTransitionShouldSucceed
    }
    override fun pendingAccountTransitionReason(): String? = pendingTransitionReason
    override fun completeAccountTransition(): Boolean {
        eventLog += "completeAccountTransition"
        return true
    }
    override fun adoptPersistedBrandChannelScopeIfPresent() {
        eventLog += "adoptPersistedBrandChannelScope"
    }
    override fun adoptSessionScope(
        cookie: String,
        dataSyncId: String?,
        pageId: String?,
        authUser: String?,
        visitorData: String?,
        clientVersion: String?,
        loggedIn: Boolean,
    ) {
        lastAdoptedPageId = pageId
        lastAdoptedDataSyncId = dataSyncId
        lastAdoptedVisitorData = visitorData
        eventLog += "adoptSessionScope:${pageId.orEmpty()}"
    }
    override fun saveSession(session: GoogleSession): Boolean {
        if (!saveSessionShouldSucceed) {
            eventLog += "saveSessionFailed:${session.cookie}"
            return false
        }
        authSessionFlow.value = session
        eventLog += "saveSession:${session.cookie}"
        return true
    }
    override fun clearSession(): Boolean {
        authSessionFlow.value = null
        eventLog += "clearSession"
        return clearSessionShouldSucceed
    }
    override fun consumeAuthNotice() { authNoticeFlow.value = null }
    override fun updateProfile(profile: AccountProfile, expectedCookie: String?) {
        lastProfileExpectedCookie = expectedCookie
    }
    override suspend fun fetchAccountProfile(): AccountProfile? = profileToReturn
    override fun clearNetworkSessionCaches() = Unit
    override fun clearStreamAndBrowseCaches() = Unit
    override fun notifyStreamSessionChanged() {
        eventLog += "notifyStreamSessionChanged"
    }
    override fun clearBrowseCache() = Unit
    override fun clearStreamCache() { clearStreamCacheCount++ }
    override fun resetPoTokenForSessionChange() { resetPoTokenCount++ }
    override fun clearLastPlayedSnapshot() { clearLastPlayedCount++ }
    override fun clearWebViewCookies() { clearWebViewCookiesCount++ }
    override fun consumeDatabaseRecoveryNotice(): Boolean {
        val had = pendingDatabaseRecoveryNotice
        pendingDatabaseRecoveryNotice = false
        return had
    }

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
    override fun applyWifiOnlyRequirement(enabled: Boolean) {
        appliedWifiOnlyValues += enabled
    }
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
    override fun clearStreamDiskCache() { clearStreamDiskCacheCount++ }
    override fun clearImageCache() = Unit
    override suspend fun exportFullBackupJson(currentSettings: UserSettings): String = "{}"
    override suspend fun importParsedBackup(parsed: ParsedBackup, mode: BackupImportMode): BackupImportResult = parsedImportResult

    override suspend fun clearStaleUpdateCache() = Unit
    override suspend fun checkForUpdate(): UpdateCheckResult = UpdateCheckResult.UpToDate
    override suspend fun downloadUpdateApk(info: UpdateInfo) = Unit
    override fun cancelUpdateDownload() = Unit
    override suspend fun installUpdateApkAsync(file: File, expectedSha256: String): InstallLaunchResult =
        InstallLaunchResult.LAUNCHED_INSTALLER
}
