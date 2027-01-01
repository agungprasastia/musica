package com.music.musica.data.repository

import android.util.Log
import androidx.room.withTransaction
import com.music.musica.core.database.MusicaDatabase
import com.music.musica.core.database.PlayHistoryEntity
import com.music.musica.core.database.PlayHistoryWithSong
import com.music.musica.core.database.PlaylistEntity
import com.music.musica.core.database.PlaylistSongCrossRef
import com.music.musica.core.database.PlaylistWithCount
import com.music.musica.core.database.SavedCollectionEntity
import com.music.musica.core.database.SearchHistoryEntity
import com.music.musica.core.database.SongEntity
import com.music.musica.core.database.SubscribedArtistEntity
import com.music.musica.core.model.BrowseType
import com.music.musica.core.model.DetailPage
import com.music.musica.core.model.LikeStatus
import com.music.musica.core.model.ReplayPeriod
import com.music.musica.core.model.ShelfItem
import com.music.musica.core.model.Song
import com.music.musica.core.model.UserPlaylist
import com.music.musica.core.network.HttpClients
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import java.util.Calendar
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class PlaylistCreateResult(
    val playlist: UserPlaylist,
    val fellBackToLocal: Boolean = false,
)

internal interface LibraryStoreGateway {
    suspend fun <T> withTransaction(block: suspend () -> T): T

    fun observeLikedSongs(): Flow<List<SongEntity>>
    fun observeLikedIds(): Flow<List<String>>
    fun observeDislikedIds(): Flow<List<String>>
    fun observePlaylistsWithCounts(): Flow<List<PlaylistWithCount>>
    fun observeRecentHistory(limit: Int): Flow<List<PlayHistoryWithSong>>
    fun observeAllHistory(): Flow<List<PlayHistoryWithSong>>
    fun observeHistorySince(sinceMs: Long): Flow<List<PlayHistoryWithSong>>
    fun observeRecentSearchEntities(): Flow<List<SearchHistoryEntity>>
    fun observeSubscribedArtistIds(): Flow<List<String>>
    fun observeSubscribedArtists(): Flow<List<SubscribedArtistEntity>>
    fun observeSavedCollectionIds(): Flow<List<String>>
    fun observeSavedCollections(): Flow<List<SavedCollectionEntity>>

    suspend fun insertSongIgnore(song: SongEntity): Long
    suspend fun updateSongMetadata(
        videoId: String,
        title: String,
        artistsJson: String,
        albumName: String?,
        albumBrowseId: String?,
        durationMs: Long,
        thumbnailUrl: String?,
        isExplicit: Boolean,
    )
    suspend fun getSongById(videoId: String): SongEntity?
    suspend fun getAllSongs(): List<SongEntity>
    suspend fun setSongLiked(videoId: String, liked: Boolean, likedAtMs: Long)
    suspend fun setSongDisliked(videoId: String, disliked: Boolean)
    suspend fun clearAllSongPreferenceFlags()

    suspend fun getPlaylist(playlistId: String): PlaylistEntity?
    suspend fun getAllPlaylists(): List<PlaylistEntity>
    suspend fun upsertPlaylist(playlist: PlaylistEntity)
    suspend fun deletePlaylist(playlistId: String)
    suspend fun deleteRemoteYtmPlaylists()
    suspend fun setPlaylistPinned(playlistId: String, pinned: Boolean, pinnedAtMs: Long)
    suspend fun renamePlaylist(playlistId: String, title: String, description: String, updatedAtMs: Long)
    suspend fun addSongToPlaylist(ref: PlaylistSongCrossRef)
    suspend fun removeSongFromPlaylist(playlistId: String, videoId: String)
    suspend fun nextPlaylistPosition(playlistId: String): Int
    suspend fun getSongsInPlaylist(playlistId: String): List<SongEntity>
    suspend fun getCrossRefsForPlaylist(playlistId: String): List<PlaylistSongCrossRef>
    suspend fun getCrossRef(playlistId: String, videoId: String): PlaylistSongCrossRef?

    suspend fun getSubscribedArtist(browseId: String): SubscribedArtistEntity?
    suspend fun getAllSubscribedArtists(): List<SubscribedArtistEntity>
    suspend fun upsertSubscribedArtist(artist: SubscribedArtistEntity)
    suspend fun deleteSubscribedArtist(browseId: String)
    suspend fun clearSubscribedArtists()

    suspend fun getSavedCollection(browseId: String): SavedCollectionEntity?
    suspend fun getAllSavedCollections(): List<SavedCollectionEntity>
    suspend fun upsertSavedCollection(collection: SavedCollectionEntity)
    suspend fun deleteSavedCollection(browseId: String)
    suspend fun clearSavedCollections()

    suspend fun insertHistory(entry: PlayHistoryEntity): Long
    suspend fun updateHistoryDuration(id: Long, listenedDurationMs: Long)
    suspend fun updateHistorySession(id: Long, playedAtMs: Long, listenedDurationMs: Long)
    suspend fun getLatestHistoryEntry(): PlayHistoryEntity?
    suspend fun clearHistory()

    suspend fun upsertSearchHistory(entry: SearchHistoryEntity)
    suspend fun pruneSearchHistory(maxEntries: Int)
    suspend fun deleteSearchHistoryById(id: String)
    suspend fun clearSearchHistory()
}

internal interface LibraryRemoteGateway {
    suspend fun setSubscribed(browseId: String, subscribe: Boolean): Boolean
    suspend fun loadDetail(browseId: String): Result<DetailPage>
    suspend fun ratePlaylist(playlistId: String, like: Boolean): Boolean
    suspend fun setLike(videoId: String, status: LikeStatus): Boolean
    fun invalidateDetail(browseId: String)
    suspend fun renameRemotePlaylist(playlistId: String, title: String, description: String): Boolean
    suspend fun removeSongFromRemotePlaylist(playlistId: String, videoId: String, setVideoId: String?): Boolean
    suspend fun loadLikedSongs(continuation: String?): Result<Pair<List<Song>, String?>>
    suspend fun loadRemoteSavedAlbumsResult(): Result<Pair<List<ShelfItem.Album>, Boolean>>
    suspend fun loadRemoteSubscribedArtistsResult(): Result<Pair<List<ShelfItem.Artist>, Boolean>>
    suspend fun loadRemoteLibraryResult(browseId: String): Result<LibraryBrowseResult>
    suspend fun createRemotePlaylist(title: String, description: String): String?
    suspend fun deleteRemotePlaylist(playlistId: String): Boolean
    suspend fun addSongToRemotePlaylistWithSetVideoId(playlistId: String, videoId: String): Pair<Boolean, String?>
}

private class RoomLibraryStoreGateway(
    private val db: MusicaDatabase,
) : LibraryStoreGateway {
    override suspend fun <T> withTransaction(block: suspend () -> T): T = db.withTransaction { block() }

    override fun observeLikedSongs(): Flow<List<SongEntity>> = db.songDao().observeLikedSongs()
    override fun observeLikedIds(): Flow<List<String>> = db.songDao().observeLikedIds()
    override fun observeDislikedIds(): Flow<List<String>> = db.songDao().observeDislikedIds()
    override fun observePlaylistsWithCounts(): Flow<List<PlaylistWithCount>> = db.playlistDao().observePlaylistsWithCounts()
    override fun observeRecentHistory(limit: Int): Flow<List<PlayHistoryWithSong>> = db.historyDao().observeRecentHistory(limit)
    override fun observeAllHistory(): Flow<List<PlayHistoryWithSong>> = db.historyDao().observeAllHistory()
    override fun observeHistorySince(sinceMs: Long): Flow<List<PlayHistoryWithSong>> = db.historyDao().observeHistorySince(sinceMs)
    override fun observeRecentSearchEntities(): Flow<List<SearchHistoryEntity>> = db.searchHistoryDao().observeRecentEntities()
    override fun observeSubscribedArtistIds(): Flow<List<String>> = db.subscribedArtistDao().observeIds()
    override fun observeSubscribedArtists(): Flow<List<SubscribedArtistEntity>> = db.subscribedArtistDao().observeAll()
    override fun observeSavedCollectionIds(): Flow<List<String>> = db.savedCollectionDao().observeIds()
    override fun observeSavedCollections(): Flow<List<SavedCollectionEntity>> = db.savedCollectionDao().observeAll()

    override suspend fun insertSongIgnore(song: SongEntity): Long = db.songDao().insertIgnore(song)
    override suspend fun updateSongMetadata(
        videoId: String,
        title: String,
        artistsJson: String,
        albumName: String?,
        albumBrowseId: String?,
        durationMs: Long,
        thumbnailUrl: String?,
        isExplicit: Boolean,
    ) = db.songDao().updateMetadata(videoId, title, artistsJson, albumName, albumBrowseId, durationMs, thumbnailUrl, isExplicit)
    override suspend fun getSongById(videoId: String): SongEntity? = db.songDao().getById(videoId)
    override suspend fun getAllSongs(): List<SongEntity> = db.songDao().getAllSongs()
    override suspend fun setSongLiked(videoId: String, liked: Boolean, likedAtMs: Long) = db.songDao().setLiked(videoId, liked, likedAtMs)
    override suspend fun setSongDisliked(videoId: String, disliked: Boolean) = db.songDao().setDisliked(videoId, disliked)
    override suspend fun clearAllSongPreferenceFlags() = db.songDao().clearAllPreferenceFlags()

    override suspend fun getPlaylist(playlistId: String): PlaylistEntity? = db.playlistDao().getPlaylist(playlistId)
    override suspend fun getAllPlaylists(): List<PlaylistEntity> = db.playlistDao().getAllPlaylists()
    override suspend fun upsertPlaylist(playlist: PlaylistEntity) = db.playlistDao().upsertPlaylist(playlist)
    override suspend fun deletePlaylist(playlistId: String) = db.playlistDao().deletePlaylist(playlistId)
    override suspend fun deleteRemoteYtmPlaylists() = db.playlistDao().deleteRemoteYtmPlaylists()
    override suspend fun setPlaylistPinned(playlistId: String, pinned: Boolean, pinnedAtMs: Long) =
        db.playlistDao().setPinned(playlistId, pinned, pinnedAtMs)
    override suspend fun renamePlaylist(playlistId: String, title: String, description: String, updatedAtMs: Long) =
        db.playlistDao().renamePlaylist(playlistId, title, description, updatedAtMs)
    override suspend fun addSongToPlaylist(ref: PlaylistSongCrossRef) = db.playlistDao().addSongToPlaylist(ref)
    override suspend fun removeSongFromPlaylist(playlistId: String, videoId: String) =
        db.playlistDao().removeSongFromPlaylist(playlistId, videoId)
    override suspend fun nextPlaylistPosition(playlistId: String): Int = db.playlistDao().nextPosition(playlistId)
    override suspend fun getSongsInPlaylist(playlistId: String): List<SongEntity> = db.playlistDao().getSongsInPlaylist(playlistId)
    override suspend fun getCrossRefsForPlaylist(playlistId: String): List<PlaylistSongCrossRef> =
        db.playlistDao().getCrossRefsForPlaylist(playlistId)
    override suspend fun getCrossRef(playlistId: String, videoId: String): PlaylistSongCrossRef? =
        db.playlistDao().getCrossRef(playlistId, videoId)

    override suspend fun getSubscribedArtist(browseId: String): SubscribedArtistEntity? = db.subscribedArtistDao().getById(browseId)
    override suspend fun getAllSubscribedArtists(): List<SubscribedArtistEntity> = db.subscribedArtistDao().getAll()
    override suspend fun upsertSubscribedArtist(artist: SubscribedArtistEntity) = db.subscribedArtistDao().upsert(artist)
    override suspend fun deleteSubscribedArtist(browseId: String) = db.subscribedArtistDao().delete(browseId)
    override suspend fun clearSubscribedArtists() = db.subscribedArtistDao().clearAll()

    override suspend fun getSavedCollection(browseId: String): SavedCollectionEntity? = db.savedCollectionDao().getById(browseId)
    override suspend fun getAllSavedCollections(): List<SavedCollectionEntity> = db.savedCollectionDao().getAll()
    override suspend fun upsertSavedCollection(collection: SavedCollectionEntity) = db.savedCollectionDao().upsert(collection)
    override suspend fun deleteSavedCollection(browseId: String) = db.savedCollectionDao().delete(browseId)
    override suspend fun clearSavedCollections() = db.savedCollectionDao().clearAll()

    override suspend fun insertHistory(entry: PlayHistoryEntity): Long = db.historyDao().insert(entry)
    override suspend fun updateHistoryDuration(id: Long, listenedDurationMs: Long) =
        db.historyDao().updateDuration(id, listenedDurationMs)
    override suspend fun updateHistorySession(id: Long, playedAtMs: Long, listenedDurationMs: Long) =
        db.historyDao().updateSession(id, playedAtMs, listenedDurationMs)
    override suspend fun getLatestHistoryEntry(): PlayHistoryEntity? = db.historyDao().getLatestEntry()
    override suspend fun clearHistory() = db.historyDao().clearAll()

    override suspend fun upsertSearchHistory(entry: SearchHistoryEntity) = db.searchHistoryDao().upsert(entry)
    override suspend fun pruneSearchHistory(maxEntries: Int) = db.searchHistoryDao().pruneOldest(maxEntries)
    override suspend fun deleteSearchHistoryById(id: String) = db.searchHistoryDao().deleteById(id)
    override suspend fun clearSearchHistory() = db.searchHistoryDao().clearAll()
}

private class YtMusicLibraryRemoteGateway(
    private val ytMusicRepository: YtMusicRepository,
) : LibraryRemoteGateway {
    override suspend fun setSubscribed(browseId: String, subscribe: Boolean): Boolean =
        ytMusicRepository.setSubscribed(browseId, subscribe)
    override suspend fun loadDetail(browseId: String): Result<DetailPage> = ytMusicRepository.loadDetail(browseId)
    override suspend fun ratePlaylist(playlistId: String, like: Boolean): Boolean =
        ytMusicRepository.ratePlaylist(playlistId, like = like)
    override suspend fun setLike(videoId: String, status: LikeStatus): Boolean = ytMusicRepository.setLike(videoId, status)
    override fun invalidateDetail(browseId: String) = ytMusicRepository.invalidateDetail(browseId)
    override suspend fun renameRemotePlaylist(playlistId: String, title: String, description: String): Boolean =
        ytMusicRepository.renameRemotePlaylist(playlistId, title, description)
    override suspend fun removeSongFromRemotePlaylist(playlistId: String, videoId: String, setVideoId: String?): Boolean =
        ytMusicRepository.removeSongFromRemotePlaylist(playlistId, videoId, setVideoId)
    override suspend fun loadLikedSongs(continuation: String?): Result<Pair<List<Song>, String?>> =
        ytMusicRepository.loadLikedSongs(continuation)
    override suspend fun loadRemoteSavedAlbumsResult(): Result<Pair<List<ShelfItem.Album>, Boolean>> =
        ytMusicRepository.loadRemoteSavedAlbumsResult()
    override suspend fun loadRemoteSubscribedArtistsResult(): Result<Pair<List<ShelfItem.Artist>, Boolean>> =
        ytMusicRepository.loadRemoteSubscribedArtistsResult()
    override suspend fun loadRemoteLibraryResult(browseId: String): Result<LibraryBrowseResult> =
        ytMusicRepository.loadRemoteLibraryResult(browseId)
    override suspend fun createRemotePlaylist(title: String, description: String): String? =
        ytMusicRepository.createRemotePlaylist(title, description)
    override suspend fun deleteRemotePlaylist(playlistId: String): Boolean = ytMusicRepository.deleteRemotePlaylist(playlistId)
    override suspend fun addSongToRemotePlaylistWithSetVideoId(playlistId: String, videoId: String): Pair<Boolean, String?> =
        ytMusicRepository.addSongToRemotePlaylistWithSetVideoId(playlistId, videoId)
}

class LibraryRepository internal constructor(
    private val store: LibraryStoreGateway,
    private val remote: LibraryRemoteGateway,
    private val isSignedIn: () -> Boolean,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    constructor(
        db: MusicaDatabase,
        ytMusicRepository: YtMusicRepository,
        isSignedIn: () -> Boolean,
    ) : this(
        store = RoomLibraryStoreGateway(db),
        remote = YtMusicLibraryRemoteGateway(ytMusicRepository),
        isSignedIn = isSignedIn,
    )

    private val accountGeneration = AtomicLong(0L)
    private val toggleGenSeq = AtomicLong(0L)
    private val syncMutex = kotlinx.coroutines.sync.Mutex()
    private val songToggleGen = ConcurrentHashMap<String, Long>()
    private val artistToggleGen = ConcurrentHashMap<String, Long>()
    private val collectionToggleGen = ConcurrentHashMap<String, Long>()
    private val playlistMutationGen = ConcurrentHashMap<String, Long>()
    private val addedCrossRefGen = ConcurrentHashMap<Pair<String, String>, Long>()

    // Per-playlist generation of the last sync that replaced the stored
    // remoteSongCount with a server-reported total. Add/remove operations
    // snapshot it before their remote call; if a sync replaced the count
    // meanwhile, the sync snapshot wins and the operation must not apply
    // its own count adjustment on top of it (a failed add would otherwise
    // roll back an increment the snapshot no longer contains, and a
    // removal would decrement a total that already excludes the song).
    private val playlistCountSyncGen = ConcurrentHashMap<String, Long>()

    // Per-operation rollback tokens for removeSongFromPlaylist, keyed by
    // (playlistId, videoId) and valued by the generation of the operation
    // that deleted that cross-ref. A failed removal may restore its
    // cross-ref only while its own token is still current, so unrelated
    // playlist mutations in between (another song removed, a rename) never
    // cancel the rollback, while a re-add of the same song (which clears
    // the token in addSongToPlaylist) still wins.
    private val removedCrossRefGen = ConcurrentHashMap<Pair<String, String>, Long>()

    // (playlistId, videoId, setVideoId) entries with a removal currently in
    // flight. A second removal of the exact same playlist entry is rejected
    // instead of issuing a duplicate remote call; distinct duplicate entries
    // (different setVideoId) are not blocked.
    private val inFlightRemovals = ConcurrentHashMap.newKeySet<Triple<String, String, String>>()

    val likedSongs: Flow<List<Song>> = store.observeLikedSongs().map { list ->
        list.map { it.toSong() }
    }.flowOn(Dispatchers.Default)

    val likedIds: Flow<Set<String>> = store.observeLikedIds().map { it.toSet() }
        .flowOn(Dispatchers.Default)

    val dislikedIds: Flow<Set<String>> = store.observeDislikedIds().map { it.toSet() }
        .flowOn(Dispatchers.Default)

    val localPlaylists: Flow<List<UserPlaylist>> = store.observePlaylistsWithCounts().map { list ->
        list.map { it.playlist.toUserPlaylist(it.songCount) }
    }.flowOn(Dispatchers.Default)

    val recentHistory: Flow<List<PlayEvent>> = store.observeRecentHistory(200).map { rows ->
        mapHistoryRowsMemoized(rows)
    }.flowOn(Dispatchers.Default)

    val recentlyPlayedSongs: Flow<List<Song>> = recentHistory.map { events ->
        events.map { it.song }.distinctBy { it.videoId }.take(20)
    }.flowOn(Dispatchers.Default)

    val allPlayEvents: Flow<List<PlayEvent>> = store.observeAllHistory().map { rows ->
        mapHistoryRowsMemoized(rows)
    }.flowOn(Dispatchers.Default)

    val recentSearchEntities: Flow<List<SearchHistoryEntity>> = store.observeRecentSearchEntities()

    val subscribedArtistIds: Flow<Set<String>> = store.observeSubscribedArtistIds().map { it.toSet() }
        .flowOn(Dispatchers.Default)

    val subscribedArtists: Flow<List<ShelfItem.Artist>> = store.observeSubscribedArtists().map { rows ->
        rows.map { row ->
            ShelfItem.Artist(
                browseId = row.browseId,
                title = row.name,
                subtitle = null,
                thumbnailUrl = row.thumbnailUrl,
            )
        }
    }.flowOn(Dispatchers.Default)

    val savedCollectionIds: Flow<Set<String>> = store.observeSavedCollectionIds().map { it.toSet() }
        .flowOn(Dispatchers.Default)

    val savedCollections: Flow<List<ShelfItem>> = store.observeSavedCollections().map { rows ->
        rows.map { row ->
            when (runCatching { BrowseType.valueOf(row.type) }.getOrDefault(BrowseType.ALBUM)) {
                BrowseType.PLAYLIST -> ShelfItem.Playlist(
                    browseId = row.browseId,
                    title = row.title,
                    subtitle = row.subtitle,
                    thumbnailUrl = row.thumbnailUrl,
                )
                else -> ShelfItem.Album(
                    browseId = row.browseId,
                    title = row.title,
                    subtitle = row.subtitle,
                    thumbnailUrl = row.thumbnailUrl,
                )
            }
        }
    }.flowOn(Dispatchers.Default)

    private fun mapHistoryRowsMemoized(rows: List<PlayHistoryWithSong>): List<PlayEvent> {
        if (rows.isEmpty()) return emptyList()
        val decodedSongs = HashMap<String, Song>(minOf(rows.size, 256))
        val result = ArrayList<PlayEvent>(rows.size)
        for (row in rows) {
            val entity = row.song ?: continue
            val song = decodedSongs.getOrPut(entity.videoId) { entity.toSong() }
            result.add(
                PlayEvent(
                    song = song,
                    playedAtMs = row.history.playedAtMs,
                    listenedDurationMs = row.history.listenedDurationMs,
                ),
            )
        }
        return result
    }

    private suspend fun findPlaylistNormalized(playlistId: String): PlaylistEntity? {
        val cleanId = playlistId.removePrefix("VL")
        return store.getPlaylist(playlistId)
            ?: if (cleanId != playlistId) store.getPlaylist(cleanId) else null
    }

    suspend fun togglePlaylistPin(playlistId: String) {
        store.withTransaction {
            val current = findPlaylistNormalized(playlistId) ?: return@withTransaction
            val nextPinned = !current.isPinned
            store.setPlaylistPinned(
                playlistId = current.playlistId,
                pinned = nextPinned,
                pinnedAtMs = if (nextPinned) clockMs() else 0L,
            )
        }
    }

    suspend fun toggleArtistSubscribed(browseId: String, name: String, thumbnailUrl: String?): Boolean {
        val opAccountGen = accountGeneration.get()
        val gen = toggleGenSeq.incrementAndGet()
        artistToggleGen[browseId] = gen
        val (previous, next) = store.withTransaction {
            val prev = store.getSubscribedArtist(browseId)
            val willSubscribe = prev == null
            if (willSubscribe) {
                store.upsertSubscribedArtist(
                    SubscribedArtistEntity(
                        browseId = browseId,
                        name = name,
                        thumbnailUrl = thumbnailUrl,
                        subscribedAtMs = clockMs(),
                    ),
                )
            } else {
                store.deleteSubscribedArtist(browseId)
            }
            prev to willSubscribe
        }
        if (isSignedIn()) {
            val remoteOk = remote.setSubscribed(browseId, next)
            if (!remoteOk) {
                if (artistToggleGen[browseId] == gen && accountGeneration.get() == opAccountGen) {
                    store.withTransaction {
                        if (artistToggleGen[browseId] != gen || accountGeneration.get() != opAccountGen) {
                            return@withTransaction
                        }
                        if (previous != null) {
                            store.upsertSubscribedArtist(previous)
                        } else {
                            store.deleteSubscribedArtist(browseId)
                        }
                    }
                }
                return false
            }
        }
        return true
    }

    suspend fun toggleSaveCollection(
        browseId: String,
        type: BrowseType,
        title: String,
        subtitle: String?,
        thumbnailUrl: String?,
    ): Boolean {
        val opAccountGen = accountGeneration.get()
        val gen = toggleGenSeq.incrementAndGet()
        collectionToggleGen[browseId] = gen
        val (previous, next) = store.withTransaction {
            val prev = store.getSavedCollection(browseId)
            val willSave = prev == null
            if (willSave) {
                store.upsertSavedCollection(
                    SavedCollectionEntity(
                        browseId = browseId,
                        type = type.name,
                        title = title,
                        subtitle = subtitle,
                        thumbnailUrl = thumbnailUrl,
                        savedAtMs = clockMs(),
                    ),
                )
            } else {
                store.deleteSavedCollection(browseId)
            }
            prev to willSave
        }
        if (isSignedIn()) {
            val remotePlaylistId = when {
                type == BrowseType.ALBUM && browseId.startsWith("MPREb_") ->
                    remote.loadDetail(browseId).getOrNull()?.audioPlaylistId
                else -> browseId
            }
            val remoteOk = if (!remotePlaylistId.isNullOrBlank()) {
                remote.ratePlaylist(remotePlaylistId, like = next)
            } else {
                false
            }
            if (!remoteOk) {
                if (collectionToggleGen[browseId] == gen && accountGeneration.get() == opAccountGen) {
                    store.withTransaction {
                        if (collectionToggleGen[browseId] != gen || accountGeneration.get() != opAccountGen) {
                            return@withTransaction
                        }
                        if (previous != null) {
                            store.upsertSavedCollection(previous)
                        } else {
                            store.deleteSavedCollection(browseId)
                        }
                    }
                }
                return false
            }
        }
        return true
    }

    suspend fun toggleDislike(song: Song): Boolean {
        val opAccountGen = accountGeneration.get()
        val gen = toggleGenSeq.incrementAndGet()
        songToggleGen[song.videoId] = gen
        var prevDisliked = false
        var prevLiked = false
        var prevLikedAtMs = 0L
        var nowDisliked = false
        store.withTransaction {
            upsertSongMetadataInternal(song)
            val existing = store.getSongById(song.videoId)
            prevDisliked = existing?.isDisliked ?: false
            prevLiked = existing?.isLiked ?: false
            prevLikedAtMs = existing?.likedAtMs ?: 0L
            nowDisliked = !prevDisliked
            store.setSongDisliked(song.videoId, nowDisliked)
        }
        if (isSignedIn()) {
            val remoteOk = remote.setLike(
                song.videoId,
                if (nowDisliked) LikeStatus.DISLIKE else LikeStatus.INDIFFERENT,
            )
            if (!remoteOk) {
                if (songToggleGen[song.videoId] == gen && accountGeneration.get() == opAccountGen) {
                    store.withTransaction {
                        if (songToggleGen[song.videoId] != gen || accountGeneration.get() != opAccountGen) {
                            return@withTransaction
                        }
                        store.setSongDisliked(song.videoId, prevDisliked)
                        if (prevLiked) {
                            store.setSongLiked(song.videoId, true, prevLikedAtMs)
                        }
                    }
                }
                return false
            }
        }
        return true
    }

    suspend fun renamePlaylist(playlistId: String, newTitle: String, description: String? = null): Boolean {
        val cleanTitle = newTitle.trim()
        if (cleanTitle.isEmpty()) return false
        val opAccountGen = accountGeneration.get()
        var existing: PlaylistEntity? = null
        var targetId = playlistId.removePrefix("VL")
        var nextDescription = description?.trim().orEmpty()
        var opMutationGen = 0L
        store.withTransaction {
            val found = findPlaylistNormalized(playlistId)
            existing = found
            targetId = found?.playlistId ?: playlistId.removePrefix("VL")
            opMutationGen = toggleGenSeq.incrementAndGet()
            playlistMutationGen[targetId] = opMutationGen
            nextDescription = description?.trim() ?: found?.description.orEmpty()
            store.renamePlaylist(
                playlistId = targetId,
                title = cleanTitle,
                description = nextDescription,
                updatedAtMs = clockMs(),
            )
        }
        val prev = existing
        if (prev?.isRemoteYtm == true && isSignedIn()) {
            val remoteOk = remote.renameRemotePlaylist(targetId, cleanTitle, nextDescription)
            if (!remoteOk) {
                if (accountGeneration.get() == opAccountGen && playlistMutationGen[targetId] == opMutationGen) {
                    store.withTransaction {
                        if (accountGeneration.get() == opAccountGen &&
                            playlistMutationGen[targetId] == opMutationGen &&
                            store.getPlaylist(targetId) != null
                        ) {
                            store.renamePlaylist(
                                playlistId = targetId,
                                title = prev.title,
                                description = prev.description,
                                updatedAtMs = prev.updatedAtMs,
                            )
                        }
                    }
                }
                return false
            }
        }
        return true
    }

    /**
     * Pulls remote YouTube Music account library state into local Room tables:
     * - Liked Songs (`VLLM`, paginated with cycle detection, preserving local timestamps & pruning remote unlikes)
     * - Saved Albums (`FEmusic_liked_albums`)
     * - Subscribed Artists (`FEmusic_library_corpus_artists`)
     * - Remote Playlists (`FEmusic_liked_playlists`)
     *
     * Safety invariants:
     * - Destructive pruning of local rows is STRICTLY gated on `reachedEnd == true` so partial
     *   paginations or truncated network responses never wipe page 2+ items (#12).
     * - Pruning is also skipped when the remote section comes back empty while local rows
     *   exist: an empty-but-successful response is indistinguishable from a parser/session
     *   break, and wiping the whole local library on it is unrecoverable. Deliberate
     *   trade-off: deleting every item of a section on YouTube Music itself no longer
     *   propagates locally until at least one item exists remotely again.
     * - Guarded by [accountGeneration] so a slow sync from Account A never re-inserts data after
     *   [clearSignedInAccountData] / account switch (#10, L-16).
     * - Guarded by per-item optimistic toggle generations so in-flight user taps are never clobbered.
     */
    suspend fun syncFromYouTubeMusic() = syncMutex.withLock {
        if (!isSignedIn()) return@withLock
        val syncAccountGen = accountGeneration.get()
        // Capture baseline once before any remote sync section starts so optimistic user taps
        // (like/dislike/subscribe/save) made while an earlier section is in flight are never clobbered.
        val toggleBaseline = toggleGenSeq.get()

        fun isSyncStillCurrent(): Boolean =
            isSignedIn() && accountGeneration.get() == syncAccountGen

        // 1. Pull Liked Songs (VLLM)
        try {
            val liked = mutableListOf<Song>()
            val seenTokens = HashSet<String>()
            var cont: String? = null
            var pages = 0
            var reachedEnd = false
            while (pages < MAX_LIKED_SYNC_PAGES) {
                if (!isSyncStillCurrent()) return@withLock
                val batchRes = remote.loadLikedSongs(cont)
                val pair = batchRes.getOrNull() ?: break
                liked += pair.first
                pages++
                val rawNext = pair.second?.takeIf { it.isNotBlank() }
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

            if (!isSyncStillCurrent()) return@withLock
            val now = clockMs()
            val remoteLikedIds = liked.mapTo(HashSet(liked.size)) { it.videoId }
            store.withTransaction {
                if (!isSyncStillCurrent()) return@withTransaction
                val existingById = store.getAllSongs().associateBy { it.videoId }
                liked.forEachIndexed { idx, song ->
                    upsertSongMetadataInternal(song)
                    if ((songToggleGen[song.videoId] ?: 0L) > toggleBaseline) return@forEachIndexed
                    val prev = existingById[song.videoId]
                    val preservedLikedAt = prev?.likedAtMs?.takeIf { prev.isLiked && it > 0L }
                        ?: (now - idx * 1_000L)
                    store.setSongLiked(
                        videoId = song.videoId,
                        liked = true,
                        likedAtMs = preservedLikedAt,
                    )
                }
                if (reachedEnd && remoteLikedIds.isNotEmpty()) {
                    existingById.values
                        .filter { it.isLiked && it.videoId !in remoteLikedIds }
                        .forEach { stale ->
                            if ((songToggleGen[stale.videoId] ?: 0L) > toggleBaseline) return@forEach
                            store.setSongLiked(stale.videoId, liked = false, likedAtMs = 0L)
                        }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Log.w(TAG, "YTM liked songs sync failed: ${err.message}")
        }

        if (!isSyncStillCurrent()) return@withLock

        // 2. Pull Saved Albums
        try {
            val albumsRes = remote.loadRemoteSavedAlbumsResult()
            val (albums, reachedEnd) = albumsRes.getOrNull() ?: (null to false)
            if (albums != null && isSyncStillCurrent()) {
                val now = clockMs()
                val remoteIds = albums.mapTo(HashSet(albums.size)) { it.browseId }
                store.withTransaction {
                    if (!isSyncStillCurrent()) return@withTransaction
                    val existingById = store.getAllSavedCollections().associateBy { it.browseId }
                    albums.forEachIndexed { idx, album ->
                        if ((collectionToggleGen[album.browseId] ?: 0L) > toggleBaseline) return@forEachIndexed
                        val prev = existingById[album.browseId]
                        store.upsertSavedCollection(
                            SavedCollectionEntity(
                                browseId = album.browseId,
                                type = BrowseType.ALBUM.name,
                                title = album.title,
                                subtitle = album.subtitle,
                                thumbnailUrl = album.thumbnailUrl,
                                savedAtMs = prev?.savedAtMs?.takeIf { it > 0L } ?: (now - idx * 1_000L),
                            ),
                        )
                    }
                    if (reachedEnd && remoteIds.isNotEmpty()) {
                        existingById.values
                            .filter { it.type == BrowseType.ALBUM.name && it.browseId !in remoteIds }
                            .forEach { stale ->
                                if ((collectionToggleGen[stale.browseId] ?: 0L) > toggleBaseline) return@forEach
                                store.deleteSavedCollection(stale.browseId)
                            }
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Log.w(TAG, "YTM saved albums sync failed: ${err.message}")
        }

        if (!isSyncStillCurrent()) return@withLock

        // 3. Pull Subscribed Artists
        try {
            val artistsRes = remote.loadRemoteSubscribedArtistsResult()
            val (artists, reachedEnd) = artistsRes.getOrNull() ?: (null to false)
            if (artists != null && isSyncStillCurrent()) {
                val now = clockMs()
                val remoteIds = artists.mapTo(HashSet(artists.size)) { it.browseId }
                store.withTransaction {
                    if (!isSyncStillCurrent()) return@withTransaction
                    val existingById = store.getAllSubscribedArtists().associateBy { it.browseId }
                    artists.forEachIndexed { idx, artist ->
                        if ((artistToggleGen[artist.browseId] ?: 0L) > toggleBaseline) return@forEachIndexed
                        val prev = existingById[artist.browseId]
                        store.upsertSubscribedArtist(
                            SubscribedArtistEntity(
                                browseId = artist.browseId,
                                name = artist.title,
                                thumbnailUrl = artist.thumbnailUrl,
                                subscribedAtMs = prev?.subscribedAtMs?.takeIf { it > 0L } ?: (now - idx * 1_000L),
                            ),
                        )
                    }
                    if (reachedEnd && remoteIds.isNotEmpty()) {
                        existingById.values
                            .filter { it.browseId !in remoteIds }
                            .forEach { stale ->
                                if ((artistToggleGen[stale.browseId] ?: 0L) > toggleBaseline) return@forEach
                                store.deleteSubscribedArtist(stale.browseId)
                            }
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Log.w(TAG, "YTM subscribed artists sync failed: ${err.message}")
        }

        if (!isSyncStillCurrent()) return@withLock

        // 4. Pull Remote YTM Playlists
        try {
            val browseResult = remote.loadRemoteLibraryResult("FEmusic_liked_playlists").getOrNull()
            if (browseResult != null && isSyncStillCurrent()) {
                val remotePlaylists = browseResult.shelves.flatMap { it.items }
                    .filterIsInstance<ShelfItem.Playlist>()
                    .filter { pl ->
                        val raw = pl.browseId.removePrefix("VL")
                        raw.isNotBlank() && raw != "LM" && raw != "LL" && raw != "SE" && !raw.startsWith("RD")
                    }
                val remoteIds = remotePlaylists.mapTo(HashSet(remotePlaylists.size)) { it.browseId.removePrefix("VL") }
                val now = clockMs()
                store.withTransaction {
                    if (!isSyncStillCurrent()) return@withTransaction
                    val existingAll = store.getAllPlaylists()
                    val existingById = existingAll.associateBy { it.playlistId }
                    remotePlaylists.forEachIndexed { idx, pl ->
                        val cleanId = pl.browseId.removePrefix("VL")
                        if ((playlistMutationGen[cleanId] ?: 0L) > toggleBaseline) return@forEachIndexed
                        val existing = existingById[cleanId]
                        val parsedSongCount = parseRemotePlaylistSongCount(pl.subtitle)
                        if (parsedSongCount != null) {
                            playlistCountSyncGen[cleanId] = toggleGenSeq.incrementAndGet()
                        }
                        store.upsertPlaylist(
                            PlaylistEntity(
                                playlistId = cleanId,
                                title = pl.title,
                                description = existing?.description.orEmpty(),
                                thumbnailUrl = pl.thumbnailUrl ?: existing?.thumbnailUrl,
                                isRemoteYtm = true,
                                updatedAtMs = existing?.updatedAtMs ?: (now - idx * 1_000L),
                                isPinned = existing?.isPinned ?: false,
                                pinnedAtMs = existing?.pinnedAtMs ?: 0L,
                                remoteSongCount = parsedSongCount ?: existing?.remoteSongCount,
                            ),
                        )
                    }
                    if (browseResult.reachedEnd && remoteIds.isNotEmpty()) {
                        existingAll
                            .filter {
                                it.isRemoteYtm &&
                                    !it.playlistId.startsWith("local_") &&
                                    it.playlistId !in remoteIds &&
                                    (playlistMutationGen[it.playlistId] ?: 0L) <= toggleBaseline
                            }
                            .forEach { stale -> store.deletePlaylist(stale.playlistId) }
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Log.w(TAG, "YTM remote playlists sync failed: ${err.message}")
        }
    }

    /**
     * Clears all remote-synced account state (liked/disliked flags, saved collections,
     * subscribed artists, and remote YTM playlists) on sign-out or account switch while
     * preserving local-only playlists, downloads, and on-device listening history.
     *
     * Increments [accountGeneration] immediately so any in-flight sync or rollback from the
     * previous account cannot write stale data back into Room.
     */
    suspend fun clearSignedInAccountData() {
        accountGeneration.incrementAndGet()
        songToggleGen.clear()
        artistToggleGen.clear()
        collectionToggleGen.clear()
        playlistMutationGen.clear()
        playlistCountSyncGen.clear()
        removedCrossRefGen.clear()
        store.withTransaction {
            store.deleteRemoteYtmPlaylists()
            store.clearSubscribedArtists()
            store.clearSavedCollections()
            store.clearAllSongPreferenceFlags()
        }
    }

    private suspend fun upsertSongMetadataInternal(song: Song) {
        val inserted = store.insertSongIgnore(SongEntity.fromSong(song))
        if (inserted == -1L) {
            store.updateSongMetadata(
                videoId = song.videoId,
                title = song.title,
                artistsJson = HttpClients.json.encodeToString(song.artists),
                albumName = song.album?.name,
                albumBrowseId = song.album?.browseId,
                durationMs = song.durationMs,
                thumbnailUrl = song.thumbnailUrl,
                isExplicit = song.isExplicit,
            )
        }
    }

    suspend fun upsertSongMetadata(song: Song) {
        store.withTransaction {
            upsertSongMetadataInternal(song)
        }
    }

    suspend fun toggleLike(song: Song): Boolean {
        val opAccountGen = accountGeneration.get()
        val gen = toggleGenSeq.incrementAndGet()
        songToggleGen[song.videoId] = gen
        var prevLiked = false
        var prevLikedAtMs = 0L
        var prevDisliked = false
        var nowLiked = false
        store.withTransaction {
            upsertSongMetadataInternal(song)
            val existing = store.getSongById(song.videoId)
            prevLiked = existing?.isLiked ?: false
            prevLikedAtMs = existing?.likedAtMs ?: 0L
            prevDisliked = existing?.isDisliked ?: false
            nowLiked = !prevLiked
            store.setSongLiked(
                videoId = song.videoId,
                liked = nowLiked,
                likedAtMs = if (nowLiked) clockMs() else 0L,
            )
        }
        if (isSignedIn()) {
            val remoteOk = remote.setLike(
                song.videoId,
                if (nowLiked) LikeStatus.LIKE else LikeStatus.INDIFFERENT,
            )
            if (!remoteOk) {
                if (songToggleGen[song.videoId] == gen && accountGeneration.get() == opAccountGen) {
                    store.withTransaction {
                        if (songToggleGen[song.videoId] != gen || accountGeneration.get() != opAccountGen) {
                            return@withTransaction
                        }
                        store.setSongLiked(
                            videoId = song.videoId,
                            liked = prevLiked,
                            likedAtMs = prevLikedAtMs,
                        )
                        if (prevDisliked) {
                            store.setSongDisliked(song.videoId, true)
                        }
                    }
                }
                return false
            }
            remote.invalidateDetail("VLLM")
        }
        return true
    }

    suspend fun createPlaylistWithStatus(title: String, description: String = ""): PlaylistCreateResult {
        val opAccountGen = accountGeneration.get()
        val signedIn = isSignedIn()
        val remoteId = if (signedIn) remote.createRemotePlaylist(title, description) else null
        val id = remoteId ?: "local_${UUID.randomUUID().toString().take(8)}"
        val entity = PlaylistEntity(
            playlistId = id,
            title = title.trim(),
            description = description.trim(),
            isRemoteYtm = remoteId != null,
            updatedAtMs = clockMs(),
        )
        if (remoteId != null) {
            store.withTransaction {
                if (accountGeneration.get() != opAccountGen) return@withTransaction
                playlistMutationGen[id] = toggleGenSeq.incrementAndGet()
                store.upsertPlaylist(entity)
            }
        } else {
            store.upsertPlaylist(entity)
        }
        return PlaylistCreateResult(
            playlist = entity.toUserPlaylist(0),
            fellBackToLocal = signedIn && remoteId == null,
        )
    }

    /** Creates a strictly local-only playlist (never calls remote YTM; Wave 2 hook for undo-delete restore). */
    suspend fun createLocalOnlyPlaylist(title: String, description: String = ""): UserPlaylist {
        val id = "local_${UUID.randomUUID().toString().take(8)}"
        val entity = PlaylistEntity(
            playlistId = id,
            title = title.trim(),
            description = description.trim(),
            isRemoteYtm = false,
            updatedAtMs = clockMs(),
        )
        store.upsertPlaylist(entity)
        return entity.toUserPlaylist(0)
    }

    suspend fun createPlaylist(title: String, description: String = ""): UserPlaylist =
        createPlaylistWithStatus(title, description).playlist

    suspend fun deletePlaylist(playlistId: String): Boolean {
        val opAccountGen = accountGeneration.get()
        var existing: PlaylistEntity? = null
        var targetId = playlistId.removePrefix("VL")
        var existingRefs: List<PlaylistSongCrossRef> = emptyList()
        var opMutationGen = 0L
        store.withTransaction {
            val found = findPlaylistNormalized(playlistId)
            existing = found
            targetId = found?.playlistId ?: playlistId.removePrefix("VL")
            opMutationGen = toggleGenSeq.incrementAndGet()
            playlistMutationGen[targetId] = opMutationGen
            existingRefs = if (found != null) store.getCrossRefsForPlaylist(targetId) else emptyList()
            store.deletePlaylist(targetId)
        }
        val prev = existing
        if (prev?.isRemoteYtm == true && isSignedIn()) {
            val remoteOk = remote.deleteRemotePlaylist(targetId)
            if (!remoteOk) {
                if (accountGeneration.get() == opAccountGen && playlistMutationGen[targetId] == opMutationGen) {
                    store.withTransaction {
                        if (accountGeneration.get() == opAccountGen && playlistMutationGen[targetId] == opMutationGen) {
                            store.upsertPlaylist(prev)
                            existingRefs.forEach { ref -> store.addSongToPlaylist(ref) }
                        }
                    }
                }
                return false
            }
        }
        return true
    }

    suspend fun addSongToPlaylist(playlistId: String, song: Song): Boolean {
        val opAccountGen = accountGeneration.get()
        var previousPlaylist: PlaylistEntity? = null
        var previousRef: PlaylistSongCrossRef? = null
        var targetId = playlistId.removePrefix("VL")
        var addedPosition = 0
        var assignedThumbnail: String? = null
        var countSyncGenAtAdd = 0L
        var addOpGen = 0L
        val remoteTarget = store.withTransaction {
            val playlist = findPlaylistNormalized(playlistId) ?: return@withTransaction null
            targetId = playlist.playlistId
            // Register the addition like rename/delete/remove do, so a sync
            // already in flight cannot overwrite the incremented count with
            // its stale server total.
            addOpGen = toggleGenSeq.incrementAndGet()
            playlistMutationGen[targetId] = addOpGen
            addedCrossRefGen[targetId to song.videoId] = addOpGen
            countSyncGenAtAdd = playlistCountSyncGen[targetId] ?: 0L
            previousPlaylist = playlist
            previousRef = store.getCrossRef(targetId, song.videoId)
            // A re-add supersedes any pending remove rollback for this song.
            removedCrossRefGen.remove(targetId to song.videoId)
            upsertSongMetadataInternal(song)
            val nextPos = store.nextPlaylistPosition(targetId)
            addedPosition = nextPos
            store.addSongToPlaylist(
                PlaylistSongCrossRef(
                    playlistId = targetId,
                    videoId = song.videoId,
                    position = nextPos,
                    setVideoId = song.setVideoId,
                ),
            )
            if (playlist.thumbnailUrl == null && !song.thumbnailUrl.isNullOrBlank()) {
                assignedThumbnail = song.thumbnailUrl
            }
            store.upsertPlaylist(
                playlist.copy(
                    thumbnailUrl = playlist.thumbnailUrl ?: song.thumbnailUrl,
                    updatedAtMs = clockMs(),
                    remoteSongCount = playlist.remoteSongCount?.plus(1),
                ),
            )
            playlist.takeIf { it.isRemoteYtm }
        }
        if (previousPlaylist == null) return false
        if (remoteTarget != null && isSignedIn()) {
            val (remoteOk, returnedSetVideoId) = remote.addSongToRemotePlaylistWithSetVideoId(
                targetId,
                song.videoId,
            )
            if (!remoteOk) {
                if (accountGeneration.get() == opAccountGen &&
                    addedCrossRefGen[targetId to song.videoId] == addOpGen
                ) {
                    store.withTransaction {
                        if (accountGeneration.get() != opAccountGen ||
                            addedCrossRefGen[targetId to song.videoId] != addOpGen
                        ) {
                            return@withTransaction
                        }
                        addedCrossRefGen.remove(targetId to song.videoId, addOpGen)
                        // Guard against concurrent playlist deletion (prevents FK crash & resurrection)
                        // and preserve any newer title/pin mutations instead of overwriting with previousPlaylist.
                        val currentPlaylist = store.getPlaylist(targetId) ?: return@withTransaction
                        val prevRef = previousRef
                        if (prevRef != null) {
                            store.addSongToPlaylist(prevRef)
                        } else {
                            store.removeSongFromPlaylist(targetId, song.videoId)
                        }
                        store.upsertPlaylist(
                            currentPlaylist.copy(
                                thumbnailUrl = if (
                                    assignedThumbnail != null &&
                                    currentPlaylist.thumbnailUrl == assignedThumbnail
                                ) {
                                    previousPlaylist?.thumbnailUrl
                                } else {
                                    currentPlaylist.thumbnailUrl
                                },
                                // Undo this add's increment only if no sync
                                // replaced the count during the remote call;
                                // a replaced snapshot no longer contains the
                                // increment, so decrementing it would store
                                // one less than the server total.
                                remoteSongCount = if (
                                    (playlistCountSyncGen[targetId] ?: 0L) == countSyncGenAtAdd
                                ) {
                                    currentPlaylist.remoteSongCount
                                        ?.minus(1)?.coerceAtLeast(0)
                                } else {
                                    currentPlaylist.remoteSongCount
                                },
                            ),
                        )
                    }
                }
                return false
            }
            if (!returnedSetVideoId.isNullOrBlank() &&
                accountGeneration.get() == opAccountGen &&
                addedCrossRefGen[targetId to song.videoId] == addOpGen
            ) {
                store.withTransaction {
                    if (accountGeneration.get() != opAccountGen ||
                        addedCrossRefGen[targetId to song.videoId] != addOpGen
                    ) {
                        return@withTransaction
                    }
                    addedCrossRefGen.remove(targetId to song.videoId, addOpGen)
                    if (store.getPlaylist(targetId) == null) return@withTransaction
                    if (store.getCrossRef(targetId, song.videoId) == null) return@withTransaction
                    store.addSongToPlaylist(
                        PlaylistSongCrossRef(
                            playlistId = targetId,
                            videoId = song.videoId,
                            position = addedPosition,
                            setVideoId = returnedSetVideoId,
                        ),
                    )
                }
            } else {
                addedCrossRefGen.remove(targetId to song.videoId, addOpGen)
            }
        }
        return true
    }

    /**
     * Removes [song] from a local or owned remote (YouTube Music) playlist.
     *
     * The local cross-ref (position + setVideoId) is snapshotted and deleted in one transaction.
     * Remote playlists synced from YTM only mirror playlist metadata locally, so the cross-ref may
     * legitimately be absent for tracks that were never added through Musica; in that case the
     * [Song.setVideoId] parsed from the remote detail page identifies the playlist entry.
     * The clicked row's [Song.setVideoId] always wins over the stored cross-ref's: when a remote
     * playlist contains the same song twice, the stored cross-ref describes only one of the
     * instances, and preferring it would remove the instance the user did not click. The stored
     * id is only a fallback for rows that carry none. For the same reason the local cross-ref is
     * deleted only when it describes the clicked instance; if it belongs to the other duplicate
     * instance it stays mirrored.
     * When the remote removal fails, the exact cross-ref this operation deleted is restored —
     * unless the account changed, the playlist was deleted, or the song was re-added in the
     * meantime (its newer cross-ref must not be overwritten). Unrelated playlist mutations in
     * between (removing another song, renaming) do not cancel the rollback: it is keyed to this
     * operation via [removedCrossRefGen], not to the playlist's latest mutation.
     */
    suspend fun removeSongFromPlaylist(playlistId: String, song: Song): Boolean {
        // Ownership guard, defense in depth behind the UI menu gating: Liked
        // Songs removal means unliking, not playlist editing, and only
        // playlists mirrored locally (local, or remote playlists synced from
        // the signed-in account) may be edited. An unknown playlist id is
        // rejected below before any remote call, so another user's playlist
        // can never be edited through this path even if a caller bypasses
        // the UI. (Owned-vs-saved for synced remote playlists is only known
        // from the detail header, which the UI already checks.)
        val cleanId = playlistId.removePrefix("VL")
        if (cleanId == "LM" || cleanId == "LL" || playlistId == "local_liked_songs") {
            return false
        }
        val opAccountGen = accountGeneration.get()
        var playlist: PlaylistEntity? = null
        var previousRef: PlaylistSongCrossRef? = null
        var deletedRef: PlaylistSongCrossRef? = null
        var targetId = cleanId
        var opMutationGen = 0L
        var countSyncGenAtRemove = 0L
        var effectiveSetVideoId: String? = null
        var inFlightKey: Triple<String, String, String>? = null
        var duplicateInFlight = false
        try {
            store.withTransaction {
                val found = findPlaylistNormalized(playlistId) ?: return@withTransaction
                playlist = found
                targetId = found.playlistId
                previousRef = store.getCrossRef(targetId, song.videoId)
                val clickedSetVideoId = song.setVideoId?.takeIf { it.isNotBlank() }
                val storedSetVideoId = previousRef?.setVideoId?.takeIf { it.isNotBlank() }
                effectiveSetVideoId = clickedSetVideoId ?: storedSetVideoId
                val key = Triple(targetId, song.videoId, effectiveSetVideoId.orEmpty())
                if (!inFlightRemovals.add(key)) {
                    duplicateInFlight = true
                    return@withTransaction
                }
                inFlightKey = key
                opMutationGen = toggleGenSeq.incrementAndGet()
                playlistMutationGen[targetId] = opMutationGen
                // Removing this song supersedes any in-flight addSongToPlaylist rollback or setVideoId writeback.
                addedCrossRefGen.remove(targetId to song.videoId)
                countSyncGenAtRemove = playlistCountSyncGen[targetId] ?: 0L
                // Delete the local cross-ref only when it describes the
                // clicked instance. When both ids are known and differ, the
                // cross-ref belongs to the other duplicate instance, which
                // remains in the playlist and must remain mirrored.
                if (previousRef != null &&
                    (clickedSetVideoId == null || storedSetVideoId == null ||
                        clickedSetVideoId == storedSetVideoId)
                ) {
                    deletedRef = previousRef
                    removedCrossRefGen[targetId to song.videoId] = opMutationGen
                    store.removeSongFromPlaylist(targetId, song.videoId)
                }
            }
            if (duplicateInFlight) return false
            val target = playlist ?: return false
            if (!target.isRemoteYtm || !isSignedIn()) {
                // Local playlist, or (mirroring add/delete/rename) no session:
                // only the local mirror can change.
                return deletedRef != null
            }
            val remoteOk = remote.removeSongFromRemotePlaylist(
                targetId,
                song.videoId,
                effectiveSetVideoId,
            )
            if (remoteOk) {
                store.withTransaction {
                    if (accountGeneration.get() != opAccountGen) return@withTransaction
                    // Decrement only if no sync replaced the count during
                    // the remote call; a replaced snapshot may already
                    // exclude the removed song, and decrementing it again
                    // would store one less than the server total.
                    if ((playlistCountSyncGen[targetId] ?: 0L) != countSyncGenAtRemove) {
                        return@withTransaction
                    }
                    val current = store.getPlaylist(targetId) ?: return@withTransaction
                    if (current.remoteSongCount != null) {
                        store.upsertPlaylist(
                            current.copy(
                                remoteSongCount = (current.remoteSongCount - 1).coerceAtLeast(0),
                            ),
                        )
                    }
                }
            }
            if (!remoteOk) {
                val refToRestore = deletedRef
                if (refToRestore != null &&
                    accountGeneration.get() == opAccountGen &&
                    removedCrossRefGen[targetId to song.videoId] == opMutationGen
                ) {
                    store.withTransaction {
                        if (accountGeneration.get() != opAccountGen ||
                            removedCrossRefGen[targetId to song.videoId] != opMutationGen
                        ) {
                            return@withTransaction
                        }
                        // Guard against concurrent playlist deletion (FK crash /
                        // resurrection) and against overwriting a newer cross-ref
                        // from a re-add of the same song.
                        if (store.getPlaylist(targetId) == null) return@withTransaction
                        if (store.getCrossRef(targetId, song.videoId) != null) return@withTransaction
                        store.addSongToPlaylist(refToRestore)
                    }
                }
                return false
            }
            return true
        } finally {
            inFlightKey?.let { inFlightRemovals.remove(it) }
            if (deletedRef != null) {
                removedCrossRefGen.remove(targetId to song.videoId, opMutationGen)
            }
        }
    }

    suspend fun loadLocalPlaylistDetail(playlistId: String): DetailPage? {
        val entity = findPlaylistNormalized(playlistId) ?: return null
        val targetId = entity.playlistId
        val refsByVideoId = store.getCrossRefsForPlaylist(targetId).associateBy { it.videoId }
        val tracks = store.getSongsInPlaylist(targetId).map { songEntity ->
            val setId = refsByVideoId[songEntity.videoId]?.setVideoId
            songEntity.toSong().copy(setVideoId = setId)
        }
        return DetailPage(
            browseId = entity.playlistId,
            type = BrowseType.PLAYLIST,
            title = entity.title,
            subtitle = "${tracks.size} songs",
            description = entity.description.takeIf { it.isNotBlank() },
            thumbnailUrl = entity.thumbnailUrl ?: tracks.firstOrNull()?.thumbnailUrl,
            tracks = tracks,
        )
    }

    suspend fun startPlaySession(
        song: Song,
        playedAtMs: Long = clockMs(),
        initialListenedMs: Long = 0L,
    ): Long = store.withTransaction {
        upsertSongMetadataInternal(song)
        store.insertHistory(
            PlayHistoryEntity(
                videoId = song.videoId,
                playedAtMs = playedAtMs,
                listenedDurationMs = initialListenedMs.coerceAtLeast(0L),
            ),
        )
    }

    suspend fun updatePlaySessionDuration(historyRowId: Long, listenedMs: Long) {
        if (historyRowId <= 0L) return
        store.updateHistoryDuration(historyRowId, listenedMs.coerceAtLeast(0L))
    }

    suspend fun refreshPlaySession(historyRowId: Long, playedAtMs: Long, listenedMs: Long) {
        if (historyRowId <= 0L) return
        store.updateHistorySession(
            id = historyRowId,
            playedAtMs = playedAtMs,
            listenedDurationMs = listenedMs.coerceAtLeast(0L),
        )
    }

    suspend fun getLatestPlaySession(): com.music.musica.playback.LatestHistorySession? =
        store.getLatestHistoryEntry()?.let { entry ->
            com.music.musica.playback.LatestHistorySession(
                rowId = entry.id,
                videoId = entry.videoId,
                playedAtMs = entry.playedAtMs,
                listenedDurationMs = entry.listenedDurationMs,
            )
        }

    suspend fun recordPlay(song: Song, listenedMs: Long): Long =
        startPlaySession(song = song, initialListenedMs = listenedMs)

    suspend fun clearHistory() {
        store.clearHistory()
    }

    suspend fun recordSearchEntity(item: ShelfItem) {
        val entity = SearchHistoryEntity.fromShelfItem(item, searchedAtMs = clockMs())
        if (entity.id.isNotBlank() && entity.title.isNotBlank()) {
            store.withTransaction {
                store.upsertSearchHistory(entity)
                store.pruneSearchHistory(MAX_SEARCH_HISTORY_ENTRIES)
            }
        }
    }

    suspend fun recordSearchEntity(entity: SearchHistoryEntity) {
        if (entity.id.isNotBlank() && entity.title.isNotBlank()) {
            store.withTransaction {
                store.upsertSearchHistory(entity.copy(searchedAtMs = clockMs()))
                store.pruneSearchHistory(MAX_SEARCH_HISTORY_ENTRIES)
            }
        }
    }

    suspend fun deleteRecentSearch(id: String) {
        store.deleteSearchHistoryById(id)
    }

    suspend fun clearSearchHistory() {
        store.clearSearchHistory()
    }

    fun observeReplay(period: ReplayPeriod): Flow<ReplaySummary> {
        val sinceMs = when (period) {
            ReplayPeriod.THIS_MONTH -> Calendar.getInstance().apply {
                timeInMillis = clockMs()
                set(Calendar.DAY_OF_MONTH, 1)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            ReplayPeriod.THIS_YEAR -> Calendar.getInstance().apply {
                timeInMillis = clockMs()
                set(Calendar.DAY_OF_YEAR, 1)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            ReplayPeriod.ALL_TIME -> 0L
        }
        val historyFlow = if (sinceMs > 0L) {
            store.observeHistorySince(sinceMs)
        } else {
            store.observeAllHistory()
        }
        return historyFlow.map { rows ->
            val events = mapHistoryRowsMemoized(rows)
            HistoryReplayAggregator.summarize(events, sinceMs = sinceMs)
        }.flowOn(Dispatchers.Default)
    }

    private companion object {
        const val TAG = "MusicaLibrary"
        const val MAX_SYNC_PAGES = 20
        const val MAX_LIKED_SYNC_PAGES = 150
        const val MAX_SEARCH_HISTORY_ENTRIES = 100
    }
}

private val REMOTE_PLAYLIST_SONG_COUNT_REGEX =
    Regex("""(\d[\d.,]*)\s*(?:songs?|lagu|tracks?)\b""", RegexOption.IGNORE_CASE)

/**
 * Extracts the song count YouTube Music reports in a library playlist subtitle
 * (e.g. "Playlist • 24 songs" or "Playlist • 24 lagu"). Returns null when the
 * subtitle carries no count, so callers can keep the previously synced value.
 */
internal fun parseRemotePlaylistSongCount(subtitle: String?): Int? {
    val match = subtitle?.let { REMOTE_PLAYLIST_SONG_COUNT_REGEX.find(it) } ?: return null
    return match.groupValues[1].replace(".", "").replace(",", "").toIntOrNull()
}
