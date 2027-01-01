package com.music.musica.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.music.musica.core.model.AlbumRef
import com.music.musica.core.model.ArtistRef
import com.music.musica.core.model.DownloadState
import com.music.musica.core.model.Song
import com.music.musica.core.model.UserPlaylist
import com.music.musica.core.network.HttpClients
import kotlinx.serialization.encodeToString

@Entity(
    tableName = "songs",
    indices = [
        Index(value = ["isLiked", "likedAtMs"]),
        Index(value = ["isDisliked"]),
    ],
)
data class SongEntity(
    @PrimaryKey val videoId: String,
    val title: String,
    val artistsJson: String,
    val albumName: String? = null,
    val albumBrowseId: String? = null,
    val durationMs: Long = 0L,
    val thumbnailUrl: String? = null,
    val isExplicit: Boolean = false,
    val isLiked: Boolean = false,
    val likedAtMs: Long = 0L,
    @ColumnInfo(defaultValue = "0") val isDisliked: Boolean = false,
) {
    fun toSong(): Song {
        val artists = runCatching {
            HttpClients.json.decodeFromString<List<ArtistRef>>(artistsJson)
        }.getOrDefault(emptyList())
        return Song(
            videoId = videoId,
            title = title,
            artists = artists,
            album = albumName?.let { AlbumRef(it, albumBrowseId) },
            durationMs = durationMs,
            thumbnailUrl = thumbnailUrl,
            isExplicit = isExplicit,
        )
    }

    companion object {
        fun fromSong(song: Song, isLiked: Boolean = false, likedAtMs: Long = 0L): SongEntity = SongEntity(
            videoId = song.videoId,
            title = song.title,
            artistsJson = HttpClients.json.encodeToString(song.artists),
            albumName = song.album?.name,
            albumBrowseId = song.album?.browseId,
            durationMs = song.durationMs,
            thumbnailUrl = song.thumbnailUrl,
            isExplicit = song.isExplicit,
            isLiked = isLiked,
            likedAtMs = likedAtMs,
        )
    }
}

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey val playlistId: String,
    val title: String,
    val description: String = "",
    val thumbnailUrl: String? = null,
    val isRemoteYtm: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "0") val isPinned: Boolean = false,
    @ColumnInfo(defaultValue = "0") val pinnedAtMs: Long = 0L,
    /**
     * Song count reported by YouTube Music for remote playlists, parsed from the
     * library item subtitle during sync. Remote playlists only mirror metadata
     * locally (their tracks are not stored as cross-refs unless added through
     * Musica), so the local cross-ref count understates the real size. Null when
     * unknown (local playlists, or remote playlists not yet synced with a count).
     */
    val remoteSongCount: Int? = null,
) {
    fun toUserPlaylist(songCount: Int = 0): UserPlaylist = UserPlaylist(
        playlistId = playlistId,
        title = title,
        description = description,
        thumbnailUrl = thumbnailUrl,
        songCount = if (isRemoteYtm) remoteSongCount ?: songCount else songCount,
        isRemoteYtm = isRemoteYtm,
        isPinned = isPinned,
    )
}

@Entity(
    tableName = "playlist_songs",
    primaryKeys = ["playlistId", "videoId"],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["playlistId"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index("videoId"),
        Index(value = ["playlistId", "position"]),
    ],
)
data class PlaylistSongCrossRef(
    val playlistId: String,
    val videoId: String,
    val position: Int,
    val setVideoId: String? = null,
    val addedAtMs: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "play_history",
    indices = [Index("videoId"), Index("playedAtMs")],
)
data class PlayHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val videoId: String,
    val playedAtMs: Long,
    val listenedDurationMs: Long,
)

enum class SearchHistoryKind {
    TRACK,
    ALBUM,
    ARTIST,
    PLAYLIST,
    QUERY,
}

@Entity(tableName = "search_history")
data class SearchHistoryEntity(
    /** Stable key: videoId (TRACK), browseId (ALBUM/ARTIST/PLAYLIST), or "q:<query>" (legacy QUERY). */
    @PrimaryKey val id: String,
    val title: String,
    val subtitle: String = "",
    val thumbnailUrl: String? = null,
    val entityType: String = SearchHistoryKind.QUERY.name,
    val durationMs: Long = 0L,
    val isExplicit: Boolean = false,
    val artistId: String? = null,
    val albumId: String? = null,
    val albumName: String? = null,
    val searchedAtMs: Long = System.currentTimeMillis(),
) {
    val kind: SearchHistoryKind
        get() = runCatching { SearchHistoryKind.valueOf(entityType) }.getOrDefault(SearchHistoryKind.QUERY)

    fun toSongOrNull(): Song? {
        if (kind != SearchHistoryKind.TRACK || id.isBlank() || id.startsWith("q:")) return null
        val artistNames = subtitle
            .split("•", "·")
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals("Song", true) && !it.equals("Lagu", true) }
            .ifEmpty { listOf(subtitle.trim()).filter { it.isNotEmpty() } }
        val artists = if (artistNames.isEmpty()) {
            emptyList()
        } else {
            artistNames.mapIndexed { idx, name ->
                ArtistRef(name = name, browseId = if (idx == 0) artistId else null)
            }
        }
        val albumRef = albumName?.takeIf { it.isNotBlank() }?.let { AlbumRef(name = it, browseId = albumId) }
        return Song(
            videoId = id,
            title = title,
            artists = artists,
            album = albumRef,
            durationMs = durationMs,
            thumbnailUrl = thumbnailUrl,
            isExplicit = isExplicit,
        )
    }

    fun toShelfItemOrNull(): com.music.musica.core.model.ShelfItem? = when (kind) {
        SearchHistoryKind.TRACK -> toSongOrNull()?.let { com.music.musica.core.model.ShelfItem.Track(it) }
        SearchHistoryKind.ALBUM -> com.music.musica.core.model.ShelfItem.Album(
            browseId = id,
            title = title,
            subtitle = subtitle.takeIf { it.isNotBlank() },
            thumbnailUrl = thumbnailUrl,
        )
        SearchHistoryKind.ARTIST -> com.music.musica.core.model.ShelfItem.Artist(
            browseId = id,
            title = title,
            subtitle = subtitle.takeIf { it.isNotBlank() },
            thumbnailUrl = thumbnailUrl,
        )
        SearchHistoryKind.PLAYLIST -> com.music.musica.core.model.ShelfItem.Playlist(
            browseId = id,
            title = title,
            subtitle = subtitle.takeIf { it.isNotBlank() },
            thumbnailUrl = thumbnailUrl,
        )
        SearchHistoryKind.QUERY -> null
    }

    companion object {
        fun fromShelfItem(
            item: com.music.musica.core.model.ShelfItem,
            searchedAtMs: Long = System.currentTimeMillis(),
        ): SearchHistoryEntity = when (item) {
            is com.music.musica.core.model.ShelfItem.Track -> SearchHistoryEntity(
                id = item.song.videoId,
                title = item.song.title,
                subtitle = item.song.artistText,
                thumbnailUrl = item.song.thumbnailUrl,
                entityType = SearchHistoryKind.TRACK.name,
                durationMs = item.song.durationMs,
                isExplicit = item.song.isExplicit,
                artistId = item.song.primaryArtistId,
                albumId = item.song.album?.browseId,
                albumName = item.song.album?.name,
                searchedAtMs = searchedAtMs,
            )
            is com.music.musica.core.model.ShelfItem.Album -> SearchHistoryEntity(
                id = item.browseId,
                title = item.title,
                subtitle = item.subtitle.orEmpty(),
                thumbnailUrl = item.thumbnailUrl,
                entityType = SearchHistoryKind.ALBUM.name,
                searchedAtMs = searchedAtMs,
            )
            is com.music.musica.core.model.ShelfItem.Artist -> SearchHistoryEntity(
                id = item.browseId,
                title = item.title,
                subtitle = item.subtitle.orEmpty(),
                thumbnailUrl = item.thumbnailUrl,
                entityType = SearchHistoryKind.ARTIST.name,
                searchedAtMs = searchedAtMs,
            )
            is com.music.musica.core.model.ShelfItem.Playlist -> SearchHistoryEntity(
                id = item.browseId,
                title = item.title,
                subtitle = item.subtitle.orEmpty(),
                thumbnailUrl = item.thumbnailUrl,
                entityType = SearchHistoryKind.PLAYLIST.name,
                searchedAtMs = searchedAtMs,
            )
        }
    }
}

@Entity(tableName = "cached_lyrics")
data class CachedLyricsEntity(
    @PrimaryKey val videoId: String,
    val sourceName: String,
    val isSynced: Boolean,
    val isWordSynced: Boolean,
    val payloadJson: String,
    val offsetMs: Long = 0L,
    val cachedAtMs: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "downloads",
    indices = [
        Index(value = ["status", "updatedAtMs"]),
    ],
)
data class DownloadEntity(
    @PrimaryKey val videoId: String,
    val status: String = DownloadState.QUEUED.name,
    val progressPercent: Int = 0,
    val fileSizeBytes: Long = 0L,
    val qualityKbps: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val collectionId: String? = null,
    val collectionTitle: String? = null,
    val failureReason: String? = null,
) {
    val downloadState: DownloadState
        get() = runCatching { DownloadState.valueOf(status) }.getOrDefault(DownloadState.QUEUED)
}

@Entity(tableName = "subscribed_artists")
data class SubscribedArtistEntity(
    @PrimaryKey val browseId: String,
    val name: String,
    val thumbnailUrl: String? = null,
    val subscribedAtMs: Long = System.currentTimeMillis(),
)

@Entity(tableName = "saved_collections")
data class SavedCollectionEntity(
    @PrimaryKey val browseId: String,
    val type: String,
    val title: String,
    val subtitle: String? = null,
    val thumbnailUrl: String? = null,
    val savedAtMs: Long = System.currentTimeMillis(),
)
