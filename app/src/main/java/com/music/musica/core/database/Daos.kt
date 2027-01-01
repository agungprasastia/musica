package com.music.musica.core.database

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

data class PlayHistoryWithSong(
    @Embedded val history: PlayHistoryEntity,
    @Relation(parentColumn = "videoId", entityColumn = "videoId")
    val song: SongEntity?,
)

data class DownloadWithSong(
    @Embedded val download: DownloadEntity,
    @Relation(parentColumn = "videoId", entityColumn = "videoId")
    val song: SongEntity?,
)

data class PlaylistWithCount(
    @Embedded val playlist: PlaylistEntity,
    val songCount: Int,
)

@Dao
interface SongDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(song: SongEntity): Long

    @Query(
        """
        UPDATE songs
        SET title = :title, artistsJson = :artistsJson,
            albumName = COALESCE(:albumName, albumName),
            albumBrowseId = COALESCE(:albumBrowseId, albumBrowseId),
            durationMs = CASE WHEN :durationMs > 0 THEN :durationMs ELSE durationMs END,
            thumbnailUrl = COALESCE(:thumbnailUrl, thumbnailUrl), isExplicit = :isExplicit
        WHERE videoId = :videoId
          AND (
              title != :title OR
              artistsJson != :artistsJson OR
              (:albumName IS NOT NULL AND (albumName IS NULL OR albumName != :albumName)) OR
              (:albumBrowseId IS NOT NULL AND (albumBrowseId IS NULL OR albumBrowseId != :albumBrowseId)) OR
              (:durationMs > 0 AND durationMs != :durationMs) OR
              (:thumbnailUrl IS NOT NULL AND (thumbnailUrl IS NULL OR thumbnailUrl != :thumbnailUrl)) OR
              isExplicit != :isExplicit
          )
        """,
    )
    suspend fun updateMetadata(
        videoId: String,
        title: String,
        artistsJson: String,
        albumName: String?,
        albumBrowseId: String?,
        durationMs: Long,
        thumbnailUrl: String?,
        isExplicit: Boolean,
    )

    @Query("SELECT * FROM songs WHERE videoId = :videoId LIMIT 1")
    suspend fun getById(videoId: String): SongEntity?

    @Query("UPDATE songs SET isLiked = :liked, likedAtMs = :likedAtMs, isDisliked = CASE WHEN :liked = 1 THEN 0 ELSE isDisliked END WHERE videoId = :videoId")
    suspend fun setLiked(videoId: String, liked: Boolean, likedAtMs: Long)

    @Query("UPDATE songs SET isDisliked = :disliked, isLiked = CASE WHEN :disliked = 1 THEN 0 ELSE isLiked END, likedAtMs = CASE WHEN :disliked = 1 THEN 0 ELSE likedAtMs END WHERE videoId = :videoId")
    suspend fun setDisliked(videoId: String, disliked: Boolean)

    @Query("SELECT videoId FROM songs WHERE isDisliked = 1")
    fun observeDislikedIds(): Flow<List<String>>

    @Query("SELECT * FROM songs WHERE isLiked = 1 ORDER BY likedAtMs DESC")
    fun observeLikedSongs(): Flow<List<SongEntity>>

    @Query("SELECT videoId FROM songs WHERE isLiked = 1")
    fun observeLikedIds(): Flow<List<String>>

    @Query("SELECT * FROM songs")
    suspend fun getAllSongs(): List<SongEntity>

    @Upsert
    suspend fun upsert(song: SongEntity)

    @Query("DELETE FROM songs WHERE videoId NOT IN (SELECT videoId FROM downloads)")
    suspend fun deleteNonDownloaded()

    @Query("UPDATE songs SET isLiked = 0, likedAtMs = 0, isDisliked = 0")
    suspend fun clearAllPreferenceFlags()
}

@Dao
interface PlaylistDao {
    @Upsert
    suspend fun upsertPlaylist(playlist: PlaylistEntity)

    @Query("DELETE FROM playlists WHERE playlistId = :playlistId")
    suspend fun deletePlaylist(playlistId: String)

    @Query("DELETE FROM playlists WHERE isRemoteYtm = 1")
    suspend fun deleteRemoteYtmPlaylists()

    @Query(
        """
        SELECT p.*, COUNT(ps.videoId) AS songCount
        FROM playlists p
        LEFT JOIN playlist_songs ps ON p.playlistId = ps.playlistId
        GROUP BY p.playlistId
        ORDER BY p.isPinned DESC, p.pinnedAtMs DESC, p.updatedAtMs DESC
        """,
    )
    fun observePlaylistsWithCounts(): Flow<List<PlaylistWithCount>>

    @Query("UPDATE playlists SET isPinned = :pinned, pinnedAtMs = :pinnedAtMs WHERE playlistId = :playlistId")
    suspend fun setPinned(playlistId: String, pinned: Boolean, pinnedAtMs: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addSongToPlaylist(ref: PlaylistSongCrossRef)

    @Query("DELETE FROM playlist_songs WHERE playlistId = :playlistId AND videoId = :videoId")
    suspend fun removeSongFromPlaylist(playlistId: String, videoId: String)

    @Query("DELETE FROM playlist_songs WHERE playlistId = :playlistId")
    suspend fun clearSongsInPlaylist(playlistId: String)

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_songs WHERE playlistId = :playlistId")
    suspend fun nextPosition(playlistId: String): Int

    @Query(
        """
        SELECT s.* FROM songs s
        INNER JOIN playlist_songs ps ON s.videoId = ps.videoId
        WHERE ps.playlistId = :playlistId
        ORDER BY ps.position ASC
        """,
    )
    suspend fun getSongsInPlaylist(playlistId: String): List<SongEntity>

    @Query("SELECT * FROM playlists WHERE playlistId = :playlistId LIMIT 1")
    suspend fun getPlaylist(playlistId: String): PlaylistEntity?

    @Query("UPDATE playlists SET title = :title, description = :description, updatedAtMs = :updatedAtMs WHERE playlistId = :playlistId")
    suspend fun renamePlaylist(playlistId: String, title: String, description: String, updatedAtMs: Long)

    @Query("SELECT * FROM playlists")
    suspend fun getAllPlaylists(): List<PlaylistEntity>

    @Query("SELECT * FROM playlist_songs ORDER BY playlistId ASC, position ASC")
    suspend fun getAllCrossRefs(): List<PlaylistSongCrossRef>

    @Query("SELECT * FROM playlist_songs WHERE playlistId = :playlistId ORDER BY position ASC")
    suspend fun getCrossRefsForPlaylist(playlistId: String): List<PlaylistSongCrossRef>

    @Query("SELECT * FROM playlist_songs WHERE playlistId = :playlistId AND videoId = :videoId LIMIT 1")
    suspend fun getCrossRef(playlistId: String, videoId: String): PlaylistSongCrossRef?

    @Query("DELETE FROM playlist_songs")
    suspend fun clearAllCrossRefs()

    @Query("DELETE FROM playlists")
    suspend fun clearAllPlaylists()
}

@Dao
interface HistoryDao {
    @Insert
    suspend fun insert(entry: PlayHistoryEntity): Long

    @Query("UPDATE play_history SET listenedDurationMs = :listenedDurationMs WHERE id = :id")
    suspend fun updateDuration(id: Long, listenedDurationMs: Long)

    @Query("UPDATE play_history SET playedAtMs = :playedAtMs, listenedDurationMs = :listenedDurationMs WHERE id = :id")
    suspend fun updateSession(id: Long, playedAtMs: Long, listenedDurationMs: Long)

    @Query("SELECT * FROM play_history ORDER BY playedAtMs DESC, id DESC LIMIT 1")
    suspend fun getLatestEntry(): PlayHistoryEntity?

    @Transaction
    @Query("SELECT * FROM play_history ORDER BY playedAtMs DESC LIMIT :limit")
    fun observeRecentHistory(limit: Int = 200): Flow<List<PlayHistoryWithSong>>

    @Transaction
    @Query("SELECT * FROM play_history ORDER BY playedAtMs DESC")
    fun observeAllHistory(): Flow<List<PlayHistoryWithSong>>

    @Transaction
    @Query("SELECT * FROM play_history WHERE playedAtMs >= :sinceMs ORDER BY playedAtMs DESC")
    fun observeHistorySince(sinceMs: Long): Flow<List<PlayHistoryWithSong>>

    @Query("DELETE FROM play_history")
    suspend fun clearAll()

    @Query("SELECT * FROM play_history ORDER BY playedAtMs ASC")
    suspend fun getAllHistoryRaw(): List<PlayHistoryEntity>
}

@Dao
interface SearchHistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: SearchHistoryEntity)

    @Query("SELECT * FROM search_history ORDER BY searchedAtMs DESC LIMIT 20")
    fun observeRecentEntities(): Flow<List<SearchHistoryEntity>>

    @Query("DELETE FROM search_history WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM search_history")
    suspend fun clearAll()

    @Query(
        """
        DELETE FROM search_history
        WHERE id NOT IN (
            SELECT id FROM search_history
            ORDER BY searchedAtMs DESC
            LIMIT :maxEntries
        )
        """,
    )
    suspend fun pruneOldest(maxEntries: Int = 100)
}

@Dao
interface LyricsCacheDao {
    @Query("SELECT * FROM cached_lyrics WHERE videoId = :videoId LIMIT 1")
    suspend fun get(videoId: String): CachedLyricsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: CachedLyricsEntity)

    @Query("UPDATE cached_lyrics SET offsetMs = :offsetMs WHERE videoId = :videoId")
    suspend fun updateOffset(videoId: String, offsetMs: Long)

    @Query(
        """
        DELETE FROM cached_lyrics
        WHERE videoId NOT IN (
            SELECT videoId FROM cached_lyrics
            ORDER BY cachedAtMs DESC
            LIMIT :maxEntries
        )
        """,
    )
    suspend fun pruneOldest(maxEntries: Int = 500)

    @Transaction
    suspend fun upsertPreservingOffsetAndPrune(
        entity: CachedLyricsEntity,
        maxEntries: Int = 500,
        preserveExistingOffset: Boolean = true,
    ) {
        val existingOffset = if (preserveExistingOffset) get(entity.videoId)?.offsetMs ?: 0L else 0L
        val effectiveOffset = if (preserveExistingOffset && entity.offsetMs == 0L) existingOffset else entity.offsetMs
        upsert(entity.copy(offsetMs = effectiveOffset))
        pruneOldest(maxEntries)
    }
}

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads WHERE videoId = :videoId LIMIT 1")
    suspend fun get(videoId: String): DownloadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DownloadEntity)

    @Query("DELETE FROM downloads WHERE videoId = :videoId")
    suspend fun delete(videoId: String)

    @Transaction
    @Query("SELECT * FROM downloads ORDER BY updatedAtMs DESC")
    fun observeDownloads(): Flow<List<DownloadWithSong>>

    @Query("SELECT videoId FROM downloads WHERE status = 'COMPLETED'")
    fun observeCompletedIds(): Flow<List<String>>

    @Query("SELECT videoId FROM downloads WHERE status = 'COMPLETED'")
    suspend fun getCompletedIds(): List<String>

    @Query("SELECT videoId FROM downloads WHERE status IN ('QUEUED', 'DOWNLOADING')")
    suspend fun getIncompleteIds(): List<String>

    @Query("SELECT videoId FROM downloads")
    suspend fun getAllIds(): List<String>

    @Transaction
    @Query("SELECT * FROM downloads WHERE status = 'FAILED' ORDER BY updatedAtMs DESC")
    suspend fun getFailedDownloads(): List<DownloadWithSong>
}

@Dao
interface SubscribedArtistDao {
    @Upsert
    suspend fun upsert(artist: SubscribedArtistEntity)

    @Query("DELETE FROM subscribed_artists WHERE browseId = :browseId")
    suspend fun delete(browseId: String)

    @Query("SELECT * FROM subscribed_artists ORDER BY subscribedAtMs DESC")
    fun observeAll(): Flow<List<SubscribedArtistEntity>>

    @Query("SELECT browseId FROM subscribed_artists")
    fun observeIds(): Flow<List<String>>

    @Query("SELECT EXISTS(SELECT 1 FROM subscribed_artists WHERE browseId = :browseId)")
    suspend fun isSubscribed(browseId: String): Boolean

    @Query("SELECT * FROM subscribed_artists WHERE browseId = :browseId LIMIT 1")
    suspend fun getById(browseId: String): SubscribedArtistEntity?

    @Query("SELECT * FROM subscribed_artists ORDER BY subscribedAtMs DESC")
    suspend fun getAll(): List<SubscribedArtistEntity>

    @Query("DELETE FROM subscribed_artists")
    suspend fun clearAll()
}

@Dao
interface SavedCollectionDao {
    @Upsert
    suspend fun upsert(collection: SavedCollectionEntity)

    @Query("DELETE FROM saved_collections WHERE browseId = :browseId")
    suspend fun delete(browseId: String)

    @Query("SELECT * FROM saved_collections ORDER BY savedAtMs DESC")
    fun observeAll(): Flow<List<SavedCollectionEntity>>

    @Query("SELECT browseId FROM saved_collections")
    fun observeIds(): Flow<List<String>>

    @Query("SELECT EXISTS(SELECT 1 FROM saved_collections WHERE browseId = :browseId)")
    suspend fun isSaved(browseId: String): Boolean

    @Query("SELECT * FROM saved_collections WHERE browseId = :browseId LIMIT 1")
    suspend fun getById(browseId: String): SavedCollectionEntity?

    @Query("SELECT * FROM saved_collections ORDER BY savedAtMs DESC")
    suspend fun getAll(): List<SavedCollectionEntity>

    @Query("DELETE FROM saved_collections")
    suspend fun clearAll()
}
