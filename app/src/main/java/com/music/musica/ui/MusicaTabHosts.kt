package com.music.musica.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.musica.R
import com.music.musica.core.auth.GoogleSession
import com.music.musica.core.model.ShelfItem
import com.music.musica.core.model.Song
import com.music.musica.core.model.TopPick
import com.music.musica.core.model.UserPlaylist
import com.music.musica.core.network.NetworkType
import com.music.musica.core.settings.UserSettings
import com.music.musica.data.repository.ReplayPassSection
import com.music.musica.ui.components.resolveMemberSinceMs
import com.music.musica.ui.screens.ExploreScreen
import com.music.musica.ui.screens.HomeScreen
import com.music.musica.ui.screens.LibraryScreen
import com.music.musica.ui.screens.MixesScreen
import com.music.musica.ui.screens.SearchScreen
import dev.chrisbanes.haze.HazeState

// Per-tab scoped state collectors isolate recomposition so each tab only subscribes to its own flows.

@Composable
internal fun HomeTabHost(
    vm: MainViewModel,
    authSession: GoogleSession?,
    activeVideoId: String?,
    isPlaying: Boolean,
    downloadedIds: Set<String>,
    hazeState: HazeState,
    settings: UserSettings,
    effectiveReduceAnimation: Boolean,
    artworkMotionEnabled: Boolean,
    bottomPadding: Dp,
    listState: LazyListState,
    onTopPickLongClick: (TopPick) -> Unit,
    onBrowseLongClick: (ShelfItem) -> Unit,
    onSongMore: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onAddToQueue: (Song) -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLogin: () -> Unit,
    onShowSnackbar: (String, String?, (() -> Unit)?) -> Unit,
) {
    val resources = LocalResources.current
    val homeState by vm.homeState.collectAsStateWithLifecycle()
    val homeRefreshing by vm.homeRefreshing.collectAsStateWithLifecycle()
    val homeLoadingMore by vm.homeLoadingMore.collectAsStateWithLifecycle()
    val homeLoadMoreError by vm.homeLoadMoreError.collectAsStateWithLifecycle()
    val topPicks by vm.topPicks.collectAsStateWithLifecycle()
    val topPicksLoading by vm.topPicksLoading.collectAsStateWithLifecycle()
    val activeTopPickLoadingKey by vm.activeTopPickLoadingKey.collectAsStateWithLifecycle()
    val recentlyPlayed by vm.recentlyPlayedSongs.collectAsStateWithLifecycle()
    val networkType by vm.networkType.collectAsStateWithLifecycle()
    val authLoaded by vm.authLoaded.collectAsStateWithLifecycle()
    val onHomeRefresh: () -> Unit = remember(vm, resources, onShowSnackbar) {
        {
            vm.loadHome(isRefresh = true) {
                onShowSnackbar(
                    resources.getString(R.string.home_refresh_failed),
                    resources.getString(R.string.action_retry),
                ) {
                    vm.loadHome(isRefresh = true)
                }
            }
        }
    }
    HomeScreen(
        state = homeState,
        topPicks = topPicks,
        topPicksLoading = topPicksLoading,
        activeTopPickLoadingKey = activeTopPickLoadingKey,
        hideTopPicks = settings.hideTopPicks,
        artworkMotionEnabled = artworkMotionEnabled,
        recentlyPlayed = recentlyPlayed,
        profile = authSession?.profile,
        isSignedIn = authSession?.isSignedIn == true,
        authLoaded = authLoaded,
        activeVideoId = activeVideoId,
        isPlaying = isPlaying,
        downloadedIds = downloadedIds,
        isRefreshing = homeRefreshing,
        hazeState = hazeState,
        frostedGlassEnabled = settings.frostedGlassEnabled,
        reduceAnimation = effectiveReduceAnimation,
        bottomPadding = bottomPadding,
        listState = listState,
        onRefresh = onHomeRefresh,
        onLoadMore = vm::loadMoreHome,
        onTopPickClick = { pick, captionTitle ->
            vm.openTopPick(pick, captionTitle) {
                onShowSnackbar(resources.getString(R.string.top_pick_load_failed), null, null)
            }
        },
        onTopPickLongClick = onTopPickLongClick,
        onItemClick = { vm.handleShelfItemClick(it) },
        onBrowseLongClick = onBrowseLongClick,
        onSongMore = onSongMore,
        onPlayNext = onPlayNext,
        onAddToQueue = onAddToQueue,
        onOpenHistory = onOpenHistory,
        onOpenDownloads = onOpenDownloads,
        onOpenSettings = onOpenSettings,
        onOpenLogin = onOpenLogin,
        hasUpdate = vm.availableUpdate.collectAsStateWithLifecycle().value != null,
        onOpenUpdate = vm::openUpdateDialog,
        signInBannerDismissed = settings.homeSignInBannerDismissed,
        onDismissSignInBanner = vm::dismissHomeSignInBanner,
        isOffline = networkType == NetworkType.OFFLINE,
        isLoadingMore = homeLoadingMore,
        loadMoreError = homeLoadMoreError,
    )
}

@Composable
internal fun ExploreTabHost(
    vm: MainViewModel,
    hazeState: HazeState,
    settings: UserSettings,
    effectiveReduceAnimation: Boolean,
    bottomPadding: Dp,
    listState: LazyListState,
) {
    val exploreState by vm.exploreState.collectAsStateWithLifecycle()
    val exploreRefreshing by vm.exploreRefreshing.collectAsStateWithLifecycle()
    ExploreScreen(
        state = exploreState,
        isRefreshing = exploreRefreshing,
        hazeState = hazeState,
        frostedGlassEnabled = settings.frostedGlassEnabled,
        reduceAnimation = effectiveReduceAnimation,
        bottomPadding = bottomPadding,
        listState = listState,
        onRefresh = { vm.loadExplore(isRefresh = true) },
        onCategoryClick = { cat -> vm.openDetail(cat.browseId, cat.params) },
    )
}

@Composable
internal fun MixesTabHost(
    vm: MainViewModel,
    isSignedIn: Boolean,
    activeVideoId: String?,
    isPlaying: Boolean,
    downloadedIds: Set<String>,
    hazeState: HazeState,
    settings: UserSettings,
    effectiveReduceAnimation: Boolean,
    bottomPadding: Dp,
    listState: LazyListState,
    onBrowseLongClick: (ShelfItem) -> Unit,
    onSongMore: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onAddToQueue: (Song) -> Unit,
    onSignIn: () -> Unit,
) {
    val mixesState by vm.mixesState.collectAsStateWithLifecycle()
    val mixesRefreshing by vm.mixesRefreshing.collectAsStateWithLifecycle()
    MixesScreen(
        state = mixesState,
        isSignedIn = isSignedIn,
        activeVideoId = activeVideoId,
        isPlaying = isPlaying,
        downloadedIds = downloadedIds,
        isRefreshing = mixesRefreshing,
        hazeState = hazeState,
        frostedGlassEnabled = settings.frostedGlassEnabled,
        reduceAnimation = effectiveReduceAnimation,
        bottomPadding = bottomPadding,
        listState = listState,
        onRefresh = { vm.loadMixes(isRefresh = true) },
        onItemClick = { vm.handleShelfItemClick(it) },
        onBrowseLongClick = onBrowseLongClick,
        onSongMore = onSongMore,
        onPlayNext = onPlayNext,
        onAddToQueue = onAddToQueue,
        onSignIn = onSignIn,
    )
}

@Composable
internal fun LibraryTabHost(
    vm: MainViewModel,
    isSignedIn: Boolean,
    listenerName: String?,
    activeVideoId: String?,
    isPlaying: Boolean,
    downloadedIds: Set<String>,
    hazeState: HazeState,
    settings: UserSettings,
    effectiveReduceAnimation: Boolean,
    bottomPadding: Dp,
    listState: LazyListState,
    onOpenReplay: (ReplayPassSection) -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenLogin: () -> Unit,
    onRequestCreatePlaylist: () -> Unit,
    onBrowseLongClick: (ShelfItem) -> Unit,
    onPlaylistLongClick: (UserPlaylist) -> Unit,
    onSongMore: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onAddToQueue: (Song) -> Unit,
) {
    val likedSongs by vm.likedSongs.collectAsStateWithLifecycle()
    val likedSongsLabel = stringResource(R.string.library_liked_songs)
    val localPlaylists by vm.localPlaylists.collectAsStateWithLifecycle()
    val savedCollections by vm.savedCollections.collectAsStateWithLifecycle()
    val subscribedArtists by vm.subscribedArtists.collectAsStateWithLifecycle()
    val remoteLibrary by vm.remoteLibrary.collectAsStateWithLifecycle()
    val replaySummary by vm.allTimeReplaySummary.collectAsStateWithLifecycle()
    val libraryRefreshing by vm.libraryRefreshing.collectAsStateWithLifecycle()
    val memberSinceMs = remember(settings.memberSinceMs, replaySummary.firstPlayedAtMs, vm.appInstalledAtMs) {
        resolveMemberSinceMs(
            persistedMemberSinceMs = settings.memberSinceMs,
            firstPlayedAtMs = replaySummary.firstPlayedAtMs,
            packageFirstInstallMs = vm.appInstalledAtMs,
        )
    }
    LibraryScreen(
        likedSongs = likedSongs,
        playlists = localPlaylists,
        savedCollections = savedCollections,
        subscribedArtists = subscribedArtists,
        remoteLibraryShelves = remoteLibrary,
        replaySummary = replaySummary,
        listenerName = listenerName,
        memberSinceMs = memberSinceMs,
        downloadedCount = downloadedIds.size,
        isSignedIn = isSignedIn,
        activeVideoId = activeVideoId,
        downloadedIds = downloadedIds,
        isRefreshing = libraryRefreshing,
        hazeState = hazeState,
        frostedGlassEnabled = settings.frostedGlassEnabled,
        reduceAnimation = effectiveReduceAnimation,
        bottomPadding = bottomPadding,
        listState = listState,
        onRefresh = vm::refreshLibrary,
        onPlayLiked = { idx ->
            vm.playTracks(likedSongs, idx, shuffled = null, sourceLabel = likedSongsLabel)
        },
        onOpenLikedSongs = { vm.openLikedSongs(likedSongsLabel) },
        onOpenPlaylist = vm::openLocalPlaylist,
        onRequestCreatePlaylist = onRequestCreatePlaylist,
        onPlaylistLongClick = onPlaylistLongClick,
        onOpenDownloads = onOpenDownloads,
        onOpenHistory = onOpenHistory,
        onOpenReplay = onOpenReplay,
        onOpenLogin = onOpenLogin,
        onItemClick = { vm.handleShelfItemClick(it) },
        onBrowseLongClick = onBrowseLongClick,
        onSongMore = onSongMore,
        onPlayNext = onPlayNext,
        onAddToQueue = onAddToQueue,
        isPlaying = isPlaying,
    )
}

@Composable
internal fun SearchTabHost(
    vm: MainViewModel,
    activeVideoId: String?,
    isPlaying: Boolean,
    downloadedIds: Set<String>,
    hazeState: HazeState,
    settings: UserSettings,
    effectiveReduceAnimation: Boolean,
    bottomPadding: Dp,
    listState: LazyListState,
    onPlayBrowse: (ShelfItem) -> Unit,
    onBrowseLongClick: (ShelfItem) -> Unit,
    onSongMore: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onAddToQueue: (Song) -> Unit,
) {
    val searchQuery by vm.searchQuery.collectAsStateWithLifecycle()
    val searchFilter by vm.searchFilter.collectAsStateWithLifecycle()
    val searchSuggestions by vm.searchSuggestions.collectAsStateWithLifecycle()
    val searchTypeaheadItems by vm.searchTypeaheadItems.collectAsStateWithLifecycle()
    val recentSearches by vm.recentSearches.collectAsStateWithLifecycle()
    val searchResults by vm.searchResults.collectAsStateWithLifecycle()
    val searchHasMore by vm.searchHasMore.collectAsStateWithLifecycle()
    val searchLoadingMore by vm.searchLoadingMore.collectAsStateWithLifecycle()
    val searchLoadMoreError by vm.searchLoadMoreError.collectAsStateWithLifecycle()
    SearchScreen(
        query = searchQuery,
        filter = searchFilter,
        suggestions = searchSuggestions,
        typeaheadItems = searchTypeaheadItems,
        recentItems = recentSearches,
        results = searchResults,
        hasMore = searchHasMore,
        isLoadingMore = searchLoadingMore,
        loadMoreError = searchLoadMoreError,
        activeVideoId = activeVideoId,
        isPlaying = isPlaying,
        downloadedIds = downloadedIds,
        hazeState = hazeState,
        frostedGlassEnabled = settings.frostedGlassEnabled,
        reduceAnimation = effectiveReduceAnimation,
        bottomPadding = bottomPadding,
        listState = listState,
        onQueryChange = vm::onSearchQueryChange,
        onSubmitQuery = { q -> vm.submitSearch(q) },
        onLoadMore = vm::loadMoreSearch,
        onFilterSelect = vm::selectSearchFilter,
        onClearRecent = vm::clearRecentSearches,
        onDeleteRecent = vm::deleteRecentSearch,
        onRecentClick = vm::handleRecentSearchClick,
        onItemClick = vm::handleSearchResultClick,
        onPlayBrowse = onPlayBrowse,
        onBrowseLongClick = onBrowseLongClick,
        onSongMore = onSongMore,
        onPlayNext = onPlayNext,
        onAddToQueue = onAddToQueue,
    )
}
