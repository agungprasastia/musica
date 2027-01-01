package com.music.musica.ui.viewmodel

import com.music.musica.R
import com.music.musica.core.model.AlbumRef
import com.music.musica.core.model.BrowseType
import com.music.musica.core.model.DetailPage
import com.music.musica.core.model.HomeShelf
import com.music.musica.core.model.ReplayPeriod
import com.music.musica.core.model.ShelfItem
import com.music.musica.core.model.Song
import com.music.musica.core.model.UiState
import com.music.musica.core.model.UserPlaylist
import com.music.musica.data.repository.ReplayPassSection
import com.music.musica.data.repository.ReplaySummary
import com.music.musica.ui.DeletedLocalPlaylistSnapshot
import com.music.musica.ui.LOCAL_LIKED_SONGS_BROWSE_ID
import com.music.musica.ui.components.BrowseActionTarget
import com.music.musica.ui.navigation.AppNavigator
import com.music.musica.ui.navigation.AppRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Constructor-injected state holder owning the unified [AppNavigator] back stack,
 * release/artist/playlist detail loading & pagination, Library & Playlist mutations,
 * Downloads actions, and Replay period summaries.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DetailAndLibraryController(
    private val scope: CoroutineScope,
    private val library: LibraryPort,
    private val player: PlayerPort,
    private val isSignedIn: () -> Boolean,
    private val getString: (Int) -> String,
    private val formatError: (Throwable) -> String,
) {
    val likedSongs = library.likedSongs.stateIn(scope, SharingStarted.Eagerly, emptyList())
    val likedIds = library.likedIds.stateIn(scope, SharingStarted.Eagerly, emptySet())
    val dislikedIds = library.dislikedIds.stateIn(scope, SharingStarted.Eagerly, emptySet())
    val localPlaylists = library.localPlaylists.stateIn(scope, SharingStarted.Eagerly, emptyList())
    val subscribedArtistIds = library.subscribedArtistIds.stateIn(scope, SharingStarted.Eagerly, emptySet())
    val subscribedArtists = library.subscribedArtists.stateIn(scope, SharingStarted.Eagerly, emptyList())
    val savedCollectionIds = library.savedCollectionIds.stateIn(scope, SharingStarted.Eagerly, emptySet())
    val savedCollections = library.savedCollections.stateIn(scope, SharingStarted.Eagerly, emptyList())
    val recentHistory = library.recentHistory.stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())
    val recentlyPlayedSongs = library.recentlyPlayedSongs.stateIn(scope, SharingStarted.Eagerly, emptyList())
    val recentSearches = library.recentSearchEntities.stateIn(scope, SharingStarted.Eagerly, emptyList())
    val downloads = library.downloads.stateIn(scope, SharingStarted.Eagerly, emptyList())
    val downloadedIds = library.downloadedIds.stateIn(scope, SharingStarted.Eagerly, emptySet())

    private val _remoteLibrary = MutableStateFlow<List<HomeShelf>>(emptyList())
    val remoteLibrary: StateFlow<List<HomeShelf>> = _remoteLibrary.asStateFlow()
    private val _libraryRefreshing = MutableStateFlow(false)
    val libraryRefreshing: StateFlow<Boolean> = _libraryRefreshing.asStateFlow()
    private var remoteLibraryLoaded = false

    // Detail states indexed by AppRoute.Detail.entryId (single source of truth is AppNavigator)
    private val _detailStates = MutableStateFlow<Map<Long, UiState<DetailPage>>>(emptyMap())
    val detailStates: StateFlow<Map<Long, UiState<DetailPage>>> = _detailStates.asStateFlow()
    private val _detailLoadingMore = MutableStateFlow(false)
    val detailLoadingMore: StateFlow<Boolean> = _detailLoadingMore.asStateFlow()
    private val _detailLoadMoreError = MutableStateFlow<String?>(null)
    val detailLoadMoreError: StateFlow<String?> = _detailLoadMoreError.asStateFlow()
    private val _libraryNotice = MutableStateFlow<String?>(null)
    val libraryNotice: StateFlow<String?> = _libraryNotice.asStateFlow()
    private var detailLoadMoreJob: Job? = null
    private var librarySyncJob: Job? = null
    private var pendingPlayJob: Job? = null
    private val detailFetchJobs = ConcurrentHashMap<Long, Job>()
    private var consecutiveEmptyDetailPages = 0
    private val detailEntrySeq = AtomicLong(0L)
    // (playlistId, videoId, setVideoId) removals currently in flight, so a
    // double-tap on the same playlist entry cannot trigger a second
    // removal (or a spurious failure notice) while the first is running.
    private val inFlightPlaylistRemovals =
        ConcurrentHashMap.newKeySet<Triple<String, String, String>>()

    fun consumeLibraryNotice() {
        _libraryNotice.value = null
    }

    private fun cancelAllDetailFetchJobs() {
        detailFetchJobs.values.forEach { it.cancel() }
        detailFetchJobs.clear()
    }

    val navigator: AppNavigator = AppNavigator(
        onDetailPopped = { popped ->
            detailFetchJobs.remove(popped.entryId)?.cancel()
            detailLoadMoreJob?.cancel()
            _detailLoadingMore.value = false
            _detailLoadMoreError.value = null
            consecutiveEmptyDetailPages = 0
            _detailStates.update { it - popped.entryId }
        },
        onCleared = {
            cancelAllDetailFetchJobs()
            detailLoadMoreJob?.cancel()
            _detailLoadingMore.value = false
            _detailLoadMoreError.value = null
            consecutiveEmptyDetailPages = 0
            _detailStates.value = emptyMap()
        },
    )

    private val _replayPeriod = MutableStateFlow(ReplayPeriod.ALL_TIME)
    val replayPeriod: StateFlow<ReplayPeriod> = _replayPeriod.asStateFlow()
    private val _replayLandingSection = MutableStateFlow(ReplayPassSection.MINUTES)
    val replayLandingSection: StateFlow<ReplayPassSection> = _replayLandingSection.asStateFlow()
    val allTimeReplaySummary: StateFlow<ReplaySummary> = library
        .observeReplay(ReplayPeriod.ALL_TIME)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), ReplaySummary())
    val replaySummary: StateFlow<ReplaySummary> = _replayPeriod
        .flatMapLatest { period ->
            if (period == ReplayPeriod.ALL_TIME) allTimeReplaySummary else library.observeReplay(period)
        }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), ReplaySummary())

    init {
        observeLikedSongsForOpenDetails()
    }

    private fun observeLikedSongsForOpenDetails() {
        scope.launch {
            likedSongs.collect { songs ->
                val openLikedIds = navigator.entries
                    .map { it.route }
                    .filterIsInstance<AppRoute.Detail>()
                    .filter { it.browseId == LOCAL_LIKED_SONGS_BROWSE_ID }
                if (openLikedIds.isEmpty()) return@collect
                _detailStates.update { map ->
                    var next = map
                    openLikedIds.forEach { detailRoute ->
                        val title = (next[detailRoute.entryId] as? UiState.Success)?.data?.title
                            ?: getString(R.string.library_liked_songs)
                        next = next + (detailRoute.entryId to UiState.Success(buildLikedSongsPage(title, songs)))
                    }
                    next
                }
            }
        }
    }

    private fun buildLikedSongsPage(title: String, songs: List<Song>): DetailPage = DetailPage(
        browseId = LOCAL_LIKED_SONGS_BROWSE_ID,
        type = BrowseType.PLAYLIST,
        title = title,
        subtitle = null,
        thumbnailUrl = songs.firstOrNull()?.thumbnailUrl,
        tracks = songs,
    )

    fun ensureRemoteLibraryLoaded() {
        if (remoteLibraryLoaded || !isSignedIn()) return
        refreshLibrary()
    }

    fun prepareForAccountTransition() {
        librarySyncJob?.cancel()
        librarySyncJob = null
        pendingPlayJob?.cancel()
        pendingPlayJob = null
        detailLoadMoreJob?.cancel()
        cancelAllDetailFetchJobs()
        _libraryRefreshing.value = false
        remoteLibraryLoaded = false
        _remoteLibrary.value = emptyList()
        navigator.removeDetailsMatching { !it.isLocalPlaylist }
    }

    /**
     * Cancels in-flight library syncs/detail fetches and awaits full Room account-data wipe BEFORE
     * any new account sync or reload starts (#10).
     */
    suspend fun clearAccountDataSynchronously() {
        prepareForAccountTransition()
        library.clearActiveHistorySessions()
        library.clearSignedInAccountData()
    }

    /**
     * Clears stale detail pages/caches and refreshes Library after a `BackupImportMode.REPLACE`
     * restore so open detail screens and library state immediately match the restored snapshot (L-21).
     */
    fun onBackupReplaced() {
        detailLoadMoreJob?.cancel()
        cancelAllDetailFetchJobs()
        _detailLoadingMore.value = false
        _detailLoadMoreError.value = null
        navigator.removeDetailsMatching { true }
        remoteLibraryLoaded = false
        _remoteLibrary.value = emptyList()
        if (isSignedIn()) {
            refreshLibrary()
        }
    }

    fun syncSignedInLibrary() {
        if (!isSignedIn()) return
        librarySyncJob?.cancel()
        librarySyncJob = scope.launch {
            library.syncFromYouTubeMusic()
            library.loadRemoteLibrary().onSuccess { shelves ->
                remoteLibraryLoaded = true
                _remoteLibrary.value = shelves
            }
        }
    }

    fun refreshLibrary() {
        librarySyncJob?.cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            _libraryRefreshing.value = true
            try {
                if (isSignedIn()) {
                    library.syncFromYouTubeMusic()
                    library.loadRemoteLibrary().onSuccess {
                        remoteLibraryLoaded = true
                        _remoteLibrary.value = it
                    }
                }
            } finally {
                if (librarySyncJob === coroutineContext[Job]) {
                    _libraryRefreshing.value = false
                }
            }
        }
        librarySyncJob = job
        job.start()
    }

    fun openDetail(browseId: String, params: String? = null) {
        val isLocal = browseId == LOCAL_LIKED_SONGS_BROWSE_ID || browseId.startsWith("local_")
        val top = navigator.currentRoute()
        if (top is AppRoute.Detail && top.browseId == browseId && top.params == params && top.isLocalPlaylist == isLocal) {
            return
        }
        detailLoadMoreJob?.cancel()
        _detailLoadingMore.value = false
        _detailLoadMoreError.value = null
        consecutiveEmptyDetailPages = 0
        val id = detailEntrySeq.incrementAndGet()
        _detailStates.update { it + (id to UiState.Loading) }
        navigator.push(AppRoute.Detail(entryId = id, browseId = browseId, params = params, isLocalPlaylist = isLocal))
        fetchDetailForEntry(id, browseId, params, isLocal = isLocal, forceRefresh = isLocal)
    }

    fun openLocalPlaylist(playlist: UserPlaylist) {
        if (playlist.isRemoteYtm && !playlist.playlistId.startsWith("local_")) {
            val browseId = if (playlist.playlistId.startsWith("VL")) playlist.playlistId else "VL${playlist.playlistId}"
            openDetail(browseId)
            return
        }
        val top = navigator.currentRoute()
        if (top is AppRoute.Detail && top.browseId == playlist.playlistId && top.isLocalPlaylist) {
            return
        }
        detailLoadMoreJob?.cancel()
        _detailLoadingMore.value = false
        _detailLoadMoreError.value = null
        consecutiveEmptyDetailPages = 0
        val id = detailEntrySeq.incrementAndGet()
        _detailStates.update { it + (id to UiState.Loading) }
        navigator.push(AppRoute.Detail(entryId = id, browseId = playlist.playlistId, isLocalPlaylist = true))
        fetchDetailForEntry(id, playlist.playlistId, null, isLocal = true, forceRefresh = true)
    }

    fun openLikedSongs(title: String = getString(R.string.library_liked_songs)) {
        val top = navigator.currentRoute()
        if (top is AppRoute.Detail && top.browseId == LOCAL_LIKED_SONGS_BROWSE_ID) return
        detailLoadMoreJob?.cancel()
        _detailLoadingMore.value = false
        _detailLoadMoreError.value = null
        consecutiveEmptyDetailPages = 0
        val id = detailEntrySeq.incrementAndGet()
        _detailStates.update { it + (id to UiState.Success(buildLikedSongsPage(title, likedSongs.value))) }
        navigator.push(AppRoute.Detail(entryId = id, browseId = LOCAL_LIKED_SONGS_BROWSE_ID, isLocalPlaylist = true))
    }

    fun retryTopDetail() {
        detailLoadMoreJob?.cancel()
        _detailLoadingMore.value = false
        _detailLoadMoreError.value = null
        consecutiveEmptyDetailPages = 0
        val top = navigator.currentRoute() as? AppRoute.Detail ?: return
        _detailStates.update { it + (top.entryId to UiState.Loading) }
        fetchDetailForEntry(top.entryId, top.browseId, top.params, top.isLocalPlaylist, forceRefresh = true)
    }

    fun loadMoreDetail() {
        if (_detailLoadingMore.value) return
        val top = navigator.currentRoute() as? AppRoute.Detail ?: return
        if (top.isLocalPlaylist) return
        val currentPage = (_detailStates.value[top.entryId] as? UiState.Success)?.data ?: return
        val token = currentPage.continuation?.takeIf { it.isNotBlank() } ?: return

        _detailLoadingMore.value = true
        _detailLoadMoreError.value = null
        val fallbackAlbum = if (currentPage.type == BrowseType.ALBUM && currentPage.title.isNotBlank()) {
            AlbumRef(currentPage.title, currentPage.browseId)
        } else null
        detailLoadMoreJob?.cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                library.loadDetailContinuation(
                    browseId = top.browseId,
                    continuation = token,
                    fallbackCover = currentPage.thumbnailUrl,
                    fallbackAlbum = fallbackAlbum,
                    fallbackArtist = currentPage.artist,
                )
                    .onSuccess { (moreTracks, nextToken) ->
                        _detailStates.update { map ->
                            val latest = (map[top.entryId] as? UiState.Success)?.data ?: return@update map
                            fun trackKey(song: Song): String =
                                song.setVideoId?.takeIf { it.isNotBlank() } ?: song.videoId
                            val seenIds = latest.tracks.mapTo(HashSet(latest.tracks.size)) { trackKey(it) }
                            val fresh = moreTracks.filter { seenIds.add(trackKey(it)) }
                            if (fresh.isNotEmpty()) {
                                consecutiveEmptyDetailPages = 0
                            } else {
                                consecutiveEmptyDetailPages++
                            }
                            val effectiveNext = nextToken?.takeIf {
                                it.isNotBlank() && it != token && consecutiveEmptyDetailPages < MAX_CONSECUTIVE_EMPTY_PAGES
                            }
                            map + (
                                top.entryId to UiState.Success(
                                    latest.copy(tracks = latest.tracks + fresh, continuation = effectiveNext),
                                )
                                )
                        }
                    }
                    .onFailure { err ->
                        // Preserve continuation token so the user can retry without reloading the entire page.
                        _detailLoadMoreError.value = formatError(err)
                    }
            } finally {
                if (detailLoadMoreJob === coroutineContext[Job]) {
                    _detailLoadingMore.value = false
                }
            }
        }
        detailLoadMoreJob = job
        job.start()
    }

    private fun fetchDetailForEntry(
        entryId: Long,
        browseId: String,
        params: String?,
        isLocal: Boolean,
        forceRefresh: Boolean,
    ) {
        detailFetchJobs.remove(entryId)?.cancel()
        val job = scope.launch {
            val result = if (browseId == LOCAL_LIKED_SONGS_BROWSE_ID) {
                Result.success(buildLikedSongsPage(getString(R.string.library_liked_songs), likedSongs.value))
            } else if (isLocal) {
                val page = library.loadLocalPlaylistDetail(browseId)
                if (page != null) Result.success(page) else Result.failure(IllegalStateException("Playlist not found"))
            } else {
                library.loadDetail(browseId, params, forceRefresh)
            }
            _detailStates.update { map ->
                if (entryId !in map) return@update map
                val nextState = result.fold(
                    onSuccess = { UiState.Success(it) },
                    onFailure = { UiState.Error(formatError(it), it) },
                )
                map + (entryId to nextState)
            }
        }
        detailFetchJobs[entryId] = job
        job.invokeOnCompletion { detailFetchJobs.remove(entryId, job) }
    }

    fun handleShelfItemClick(
        item: ShelfItem,
        contextTracks: List<Song> = emptyList(),
        sourceLabel: String? = null,
        sourceBrowseId: String? = null,
    ) {
        when (item) {
            is ShelfItem.Track -> {
                pendingPlayJob?.cancel()
                val effectiveLabel = sourceLabel ?: item.song.album?.name
                val effectiveBrowseId = sourceBrowseId ?: item.song.album?.browseId
                if (contextTracks.isNotEmpty()) {
                    val idx = contextTracks.indexOfFirst { it.videoId == item.song.videoId }.coerceAtLeast(0)
                    player.playQueue(contextTracks, idx, null, effectiveLabel, effectiveBrowseId)
                } else {
                    player.playSong(item.song, effectiveLabel, effectiveBrowseId)
                }
            }
            is ShelfItem.Album -> openDetail(item.browseId)
            is ShelfItem.Artist -> openDetail(item.browseId)
            is ShelfItem.Playlist -> openDetail(item.browseId, item.params)
        }
    }

    fun playTracks(
        tracks: List<Song>,
        startIndex: Int,
        shuffled: Boolean? = null,
        sourceLabel: String? = null,
        sourceBrowseId: String? = null,
    ) {
        if (tracks.isEmpty()) return
        pendingPlayJob?.cancel()
        player.playQueue(tracks, startIndex, shuffled, sourceLabel, sourceBrowseId)
    }

    fun toggleLike(song: Song) {
        scope.launch {
            if (!library.toggleLike(song)) {
                _libraryNotice.value = getString(R.string.library_sync_action_failed)
            }
        }
    }

    fun toggleDislike(song: Song) {
        scope.launch {
            if (!library.toggleDislike(song)) {
                _libraryNotice.value = getString(R.string.library_sync_action_failed)
            }
        }
    }

    fun startRadio(song: Song) {
        pendingPlayJob?.cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val related = library.upNext(song.videoId, "RDAMVM${song.videoId}")
                .filterNot { it.videoId == song.videoId }
            player.playQueue(listOf(song) + related, 0, false, "${song.title} Radio")
        }
        pendingPlayJob = job
        job.start()
    }

    fun createPlaylist(title: String) {
        scope.launch {
            val created = library.createPlaylistWithStatus(title)
            if (created.fellBackToLocal) {
                _libraryNotice.value = getString(R.string.library_playlist_created_local_only)
            }
        }
    }

    fun renamePlaylist(playlistId: String, newTitle: String) {
        scope.launch {
            val clean = newTitle.trim()
            if (clean.isEmpty()) return@launch
            if (!library.renamePlaylist(playlistId, clean)) {
                _libraryNotice.value = getString(R.string.library_sync_action_failed)
                return@launch
            }
            library.invalidateDetail(playlistId)
            val cleanId = playlistId.removePrefix("VL")
            val matchingIds = navigator.entries.map { it.route }
                .filterIsInstance<AppRoute.Detail>()
                .filter { it.browseId.removePrefix("VL") == cleanId }
                .map { it.entryId }
            if (matchingIds.isNotEmpty()) {
                _detailStates.update { map ->
                    var next = map
                    matchingIds.forEach { id ->
                        val page = (next[id] as? UiState.Success)?.data
                        if (page != null) next = next + (id to UiState.Success(page.copy(title = clean)))
                    }
                    next
                }
            }
            if (isSignedIn()) {
                library.loadRemoteLibrary().onSuccess { _remoteLibrary.value = it }
            }
        }
    }

    fun deletePlaylist(
        playlistId: String,
        onDeleted: ((DeletedLocalPlaylistSnapshot?) -> Unit)? = null,
    ) {
        scope.launch {
            val snapshot = if (playlistId.startsWith("local_")) {
                library.loadLocalPlaylistDetail(playlistId)?.let {
                    DeletedLocalPlaylistSnapshot(title = it.title, tracks = it.tracks)
                }
            } else null
            if (!library.deletePlaylist(playlistId)) {
                _libraryNotice.value = getString(R.string.library_sync_action_failed)
                return@launch
            }
            library.invalidateDetail(playlistId)
            val cleanId = playlistId.removePrefix("VL")
            navigator.removeDetailsMatching { it.browseId.removePrefix("VL") == cleanId }
            if (isSignedIn()) {
                library.loadRemoteLibrary().onSuccess { _remoteLibrary.value = it }
            }
            onDeleted?.invoke(snapshot)
        }
    }

    fun restoreDeletedPlaylist(snapshot: DeletedLocalPlaylistSnapshot) {
        scope.launch {
            val created = library.createLocalOnlyPlaylist(snapshot.title)
            snapshot.tracks.forEach { song -> library.addSongToPlaylist(created.playlistId, song) }
            library.invalidateDetail(created.playlistId)
        }
    }

    fun togglePlaylistPin(playlistId: String) { scope.launch { library.togglePlaylistPin(playlistId) } }

    fun toggleArtistSubscribed(browseId: String, name: String, thumbnailUrl: String?) {
        scope.launch {
            if (!library.toggleArtistSubscribed(browseId, name, thumbnailUrl)) {
                _libraryNotice.value = getString(R.string.library_sync_action_failed)
            }
        }
    }

    fun toggleSaveCollection(
        browseId: String,
        type: BrowseType,
        title: String,
        subtitle: String?,
        thumbnailUrl: String?,
    ) {
        scope.launch {
            if (!library.toggleSaveCollection(browseId, type, title, subtitle, thumbnailUrl)) {
                _libraryNotice.value = getString(R.string.library_sync_action_failed)
            }
        }
    }

    private suspend fun resolveTracksForTarget(target: BrowseActionTarget): List<Song> {
        val localPlaylist = target.userPlaylist
        if (localPlaylist != null && (!localPlaylist.isRemoteYtm || localPlaylist.playlistId.startsWith("local_"))) {
            return library.loadLocalPlaylistDetail(localPlaylist.playlistId)?.tracks.orEmpty()
        }
        val browseId = if (localPlaylist != null && !localPlaylist.playlistId.startsWith("VL")) {
            "VL${localPlaylist.playlistId}"
        } else target.browseId
        return library.loadDetail(browseId, target.params).getOrNull()?.tracks.orEmpty()
    }

    fun playBrowseTarget(target: BrowseActionTarget, shuffled: Boolean, onResult: ((Boolean) -> Unit)? = null) {
        pendingPlayJob?.cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val tracks = resolveTracksForTarget(target)
            if (tracks.isNotEmpty()) {
                player.playQueue(tracks, 0, shuffled, target.title, target.browseId)
            }
            onResult?.invoke(tracks.isNotEmpty())
        }
        pendingPlayJob = job
        job.start()
    }

    fun queueBrowseTarget(target: BrowseActionTarget, playNext: Boolean, onResult: ((Boolean) -> Unit)? = null) {
        scope.launch {
            val tracks = resolveTracksForTarget(target)
            if (tracks.isEmpty()) {
                onResult?.invoke(false)
                return@launch
            }
            if (playNext) player.playNextAll(tracks) else player.addAllToQueue(tracks)
            onResult?.invoke(true)
        }
    }

    fun downloadBrowseTarget(target: BrowseActionTarget, onResult: ((Boolean) -> Unit)? = null) {
        scope.launch {
            val tracks = resolveTracksForTarget(target)
            if (tracks.isNotEmpty()) library.downloadSongs(tracks, target.browseId, target.title)
            onResult?.invoke(tracks.isNotEmpty())
        }
    }

    fun addSongToPlaylist(playlistId: String, song: Song) {
        scope.launch {
            if (!library.addSongToPlaylist(playlistId, song)) {
                _libraryNotice.value = getString(R.string.library_sync_action_failed)
                return@launch
            }
            library.invalidateDetail(playlistId)
            refreshOpenPlaylistDetails(playlistId, addedSong = song)
        }
    }

    fun removeSongFromPlaylist(playlistId: String, song: Song) {
        val key = Triple(playlistId.removePrefix("VL"), song.videoId, song.setVideoId.orEmpty())
        if (!inFlightPlaylistRemovals.add(key)) return
        scope.launch {
            try {
                if (!library.removeSongFromPlaylist(playlistId, song)) {
                    _libraryNotice.value = getString(R.string.library_remove_from_playlist_failed)
                    return@launch
                }
                library.invalidateDetail(playlistId)
                removeTrackFromOpenDetails(playlistId, song)
                refreshOpenLocalPlaylist(playlistId)
                _libraryNotice.value = getString(R.string.toast_removed_from_playlist)
            } finally {
                inFlightPlaylistRemovals.remove(key)
            }
        }
    }

    /**
     * Drops the removed entry from every open detail page for [playlistId] (local `local_…` or
     * remote `VL…` route) so the list updates immediately without a refetch. Only one instance is
     * removed: a remote playlist may contain the same videoId twice, distinguished by setVideoId.
     */
    private fun removeTrackFromOpenDetails(playlistId: String, song: Song) {
        val cleanId = playlistId.removePrefix("VL")
        val matchingIds = navigator.entries.map { it.route }
            .filterIsInstance<AppRoute.Detail>()
            .filter { it.browseId.removePrefix("VL") == cleanId }
            .map { it.entryId }
        if (matchingIds.isEmpty()) return
        _detailStates.update { map ->
            var next = map
            matchingIds.forEach { id ->
                val page = (next[id] as? UiState.Success)?.data ?: return@forEach
                val removeIndex = page.tracks.indexOfFirst { track ->
                    track.videoId == song.videoId &&
                        (song.setVideoId.isNullOrBlank() || track.setVideoId == song.setVideoId)
                }.takeIf { it >= 0 }
                    ?: page.tracks.indexOfFirst { it.videoId == song.videoId }.takeIf { it >= 0 }
                    ?: return@forEach
                next = next + (
                    id to UiState.Success(
                        page.copy(tracks = page.tracks.filterIndexed { index, _ -> index != removeIndex }),
                    )
                    )
            }
            next
        }
    }

    fun createPlaylistAndAddSong(title: String, song: Song) {
        scope.launch {
            val created = library.createPlaylistWithStatus(title)
            if (created.fellBackToLocal) {
                _libraryNotice.value = getString(R.string.library_playlist_created_local_only)
            }
            if (!library.addSongToPlaylist(created.playlist.playlistId, song)) {
                _libraryNotice.value = getString(R.string.library_sync_action_failed)
                return@launch
            }
            library.invalidateDetail(created.playlist.playlistId)
            refreshOpenLocalPlaylist(created.playlist.playlistId)
        }
    }

    private suspend fun refreshOpenPlaylistDetails(playlistId: String, addedSong: Song? = null) {
        refreshOpenLocalPlaylist(playlistId)
        val cleanId = playlistId.removePrefix("VL")
        val openRemoteRoutes = navigator.entries.map { it.route }
            .filterIsInstance<AppRoute.Detail>()
            .filter { !it.isLocalPlaylist && it.browseId.removePrefix("VL") == cleanId }
        if (openRemoteRoutes.isEmpty()) return
        if (addedSong != null) {
            _detailStates.update { map ->
                var next = map
                openRemoteRoutes.forEach { route ->
                    val page = (next[route.entryId] as? UiState.Success)?.data ?: return@forEach
                    next = next + (route.entryId to UiState.Success(page.copy(tracks = page.tracks + addedSong)))
                }
                next
            }
        }
        openRemoteRoutes.forEach { route ->
            library.loadDetail(route.browseId, route.params, forceRefresh = true).onSuccess { refreshed ->
                if (addedSong != null && refreshed.tracks.isEmpty()) return@onSuccess
                _detailStates.update { map ->
                    if (route.entryId !in map) return@update map
                    map + (route.entryId to UiState.Success(refreshed))
                }
            }
        }
    }

    private suspend fun refreshOpenLocalPlaylist(playlistId: String) {
        val matchingIds = navigator.entries.map { it.route }
            .filterIsInstance<AppRoute.Detail>()
            .filter { it.isLocalPlaylist && it.browseId == playlistId }
            .map { it.entryId }
        if (matchingIds.isEmpty()) return
        val refreshed = library.loadLocalPlaylistDetail(playlistId) ?: return
        _detailStates.update { map ->
            var next = map
            matchingIds.forEach { id -> next = next + (id to UiState.Success(refreshed)) }
            next
        }
    }

    fun toggleDownload(song: Song) {
        if (song.videoId in downloadedIds.value) {
            library.removeDownload(song.videoId)
        } else {
            library.downloadSong(song)
        }
    }

    fun downloadAll(songs: List<Song>, collectionId: String? = null, collectionTitle: String? = null) =
        library.downloadSongs(songs, collectionId, collectionTitle)

    fun retryDownload(song: Song) = library.retryDownload(song)
    fun onNetworkRecovered(isWifi: Boolean, wifiOnlyDownloads: Boolean) =
        library.retryFailedDownloadsOnNetworkRecovered(isWifi, wifiOnlyDownloads)
    fun cancelDownload(videoId: String) = library.cancelDownload(videoId)
    fun removeDownload(videoId: String) = library.removeDownload(videoId)

    fun clearHistory() {
        scope.launch {
            library.clearActiveHistorySessions()
            library.clearHistory()
        }
    }

    fun selectReplayPeriod(period: ReplayPeriod) { _replayPeriod.value = period }

    fun prepareReplayLaunch(section: ReplayPassSection) {
        _replayPeriod.value = ReplayPeriod.ALL_TIME
        _replayLandingSection.value = section
    }

    companion object {
        private const val MAX_CONSECUTIVE_EMPTY_PAGES = 3
    }
}
