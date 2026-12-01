package com.music.musica.data.backup

import androidx.room.withTransaction
import com.music.musica.core.database.MusicaDatabase
import com.music.musica.core.database.PlayHistoryEntity
import com.music.musica.core.database.PlaylistEntity
import com.music.musica.core.database.PlaylistSongCrossRef
import com.music.musica.core.database.SavedCollectionEntity
import com.music.musica.core.database.SongEntity
import com.music.musica.core.database.SubscribedArtistEntity
import com.music.musica.core.model.AppLanguage
import com.music.musica.core.model.ArtistRef
import com.music.musica.core.network.HttpClients
import com.music.musica.core.settings.SettingsStore
import com.music.musica.core.settings.UserSettings
import com.music.musica.core.settings.earliestPositiveTimestamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.ByteArrayOutputStream
import java.io.InputStream

@Serializable
data class SongBackup(
    val videoId: String,
    val title: String,
    val artists: List<ArtistRef> = emptyList(),
    val albumName: String? = null,
    val albumBrowseId: String? = null,
    val durationMs: Long = 0L,
    val thumbnailUrl: String? = null,
    val isExplicit: Boolean = false,
    val isLiked: Boolean = false,
    val likedAtMs: Long = 0L,
    val isDisliked: Boolean = false,
)

@Serializable
data class PlaylistBackup(
    val playlistId: String,
    val title: String,
    val description: String = "",
    val thumbnailUrl: String? = null,
    val isRemoteYtm: Boolean = false,
    val updatedAtMs: Long = 0L,
    val isPinned: Boolean = false,
    val pinnedAtMs: Long = 0L,
    val trackVideoIds: List<String> = emptyList(),
    val trackSetVideoIds: Map<String, String> = emptyMap(),
)

@Serializable
data class PlayHistoryBackup(
    val videoId: String,
    val playedAtMs: Long,
    val listenedDurationMs: Long,
)

@Serializable
data class SubscribedArtistBackup(
    val browseId: String,
    val name: String,
    val thumbnailUrl: String? = null,
    val subscribedAtMs: Long = 0L,
)

@Serializable
data class SavedCollectionBackup(
    val browseId: String,
    val type: String,
    val title: String,
    val subtitle: String? = null,
    val thumbnailUrl: String? = null,
    val savedAtMs: Long = 0L,
)

@Serializable
data class MusicaBackupV2(
    val schemaVersion: Int = SCHEMA_VERSION,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val settings: UserSettings = UserSettings(),
    val songs: List<SongBackup> = emptyList(),
    val playlists: List<PlaylistBackup> = emptyList(),
    val playHistory: List<PlayHistoryBackup> = emptyList(),
    val subscribedArtists: List<SubscribedArtistBackup> = emptyList(),
    val savedCollections: List<SavedCollectionBackup> = emptyList(),
) {
    companion object {
        const val SCHEMA_VERSION = 2
    }
}

sealed interface ParsedBackup {
    data class FullV2(
        val data: MusicaBackupV2,
        val skippedEntries: Int = 0,
    ) : ParsedBackup
    data class SettingsOnlyV1(val settings: UserSettings) : ParsedBackup
}

enum class BackupImportMode {
    /** Keeps existing local playlists/songs not in the backup and deduplicates history. */
    MERGE,
    /** Clears existing backed-up tables before writing the backup snapshot cleanly. */
    REPLACE,
}

enum class BackupImportErrorKind {
    UNSUPPORTED_VERSION,
    FILE_TOO_LARGE,
    INVALID_FORMAT,
    DATABASE_ERROR,
    SETTINGS_ERROR,
    IO_ERROR,
}

sealed interface BackupImportResult {
    data class Success(
        val schemaVersion: Int,
        val mode: BackupImportMode,
        val songsImported: Int,
        val playlistsImported: Int,
        val historyImported: Int,
        val artistsImported: Int,
        val collectionsImported: Int,
        val restoredLanguage: AppLanguage,
        val skippedEntries: Int = 0,
    ) : BackupImportResult

    data class Failure(
        val kind: BackupImportErrorKind,
        val detail: String,
        val foundVersion: Int? = null,
        val maxSupportedVersion: Int = MusicaBackupV2.SCHEMA_VERSION,
    ) : BackupImportResult
}

class UnsupportedBackupVersionException(
    val foundVersion: Int,
    val maxSupportedVersion: Int,
) : IllegalArgumentException(
    "Unsupported backup schemaVersion $foundVersion (max supported: $maxSupportedVersion)",
)

class BackupTooLargeException(
    val actualBytes: Long,
    val maxBytes: Long,
) : IllegalArgumentException(
    "Backup file exceeds maximum allowed size (${maxBytes / (1024 * 1024)} MB)",
)

internal class BackupSettingsRestoreException(cause: Throwable) :
    RuntimeException("Failed to restore settings: ${cause.message}", cause)

internal interface BackupDatabaseGateway {
    suspend fun <T> runInTransaction(block: suspend () -> T): T
    suspend fun clearAllForReplace()
    suspend fun getAllSongs(): List<SongEntity>
    suspend fun getAllPlaylists(): List<PlaylistEntity>
    suspend fun getAllCrossRefs(): List<PlaylistSongCrossRef>
    suspend fun upsertSong(entity: SongEntity)
    suspend fun upsertPlaylist(entity: PlaylistEntity)
    suspend fun clearSongsInPlaylist(playlistId: String)
    suspend fun addSongToPlaylist(ref: PlaylistSongCrossRef)
    suspend fun getAllHistoryRaw(): List<PlayHistoryEntity>
    suspend fun insertHistory(entry: PlayHistoryEntity)
    suspend fun upsertSubscribedArtist(entity: SubscribedArtistEntity)
    suspend fun upsertSavedCollection(entity: SavedCollectionEntity)
}

internal interface BackupSettingsGateway {
    suspend fun readCurrent(): UserSettings
    suspend fun restoreFrom(restored: UserSettings)
}

private class RoomBackupDatabaseGateway(
    private val db: MusicaDatabase,
) : BackupDatabaseGateway {
    override suspend fun <T> runInTransaction(block: suspend () -> T): T =
        db.withTransaction { block() }

    override suspend fun clearAllForReplace() {
        db.playlistDao().clearAllCrossRefs()
        db.playlistDao().clearAllPlaylists()
        db.historyDao().clearAll()
        db.subscribedArtistDao().clearAll()
        db.savedCollectionDao().clearAll()
        db.songDao().deleteNonDownloaded()
        db.songDao().clearAllPreferenceFlags()
    }

    override suspend fun getAllSongs(): List<SongEntity> = db.songDao().getAllSongs()
    override suspend fun getAllPlaylists(): List<PlaylistEntity> = db.playlistDao().getAllPlaylists()
    override suspend fun getAllCrossRefs(): List<PlaylistSongCrossRef> = db.playlistDao().getAllCrossRefs()
    override suspend fun upsertSong(entity: SongEntity) = db.songDao().upsert(entity)
    override suspend fun upsertPlaylist(entity: PlaylistEntity) = db.playlistDao().upsertPlaylist(entity)
    override suspend fun clearSongsInPlaylist(playlistId: String) = db.playlistDao().clearSongsInPlaylist(playlistId)
    override suspend fun addSongToPlaylist(ref: PlaylistSongCrossRef) = db.playlistDao().addSongToPlaylist(ref)
    override suspend fun getAllHistoryRaw(): List<PlayHistoryEntity> = db.historyDao().getAllHistoryRaw()
    override suspend fun insertHistory(entry: PlayHistoryEntity) {
        db.historyDao().insert(entry)
    }
    override suspend fun upsertSubscribedArtist(entity: SubscribedArtistEntity) = db.subscribedArtistDao().upsert(entity)
    override suspend fun upsertSavedCollection(entity: SavedCollectionEntity) = db.savedCollectionDao().upsert(entity)
}

private class DataStoreBackupSettingsGateway(
    private val settingsStore: SettingsStore,
) : BackupSettingsGateway {
    override suspend fun readCurrent(): UserSettings = settingsStore.settings.first()
    override suspend fun restoreFrom(restored: UserSettings) = settingsStore.restoreFrom(restored)
}

/**
 * Versioned local JSON backup serializer supporting full Musica v2 backups
 * (settings, liked/disliked songs, playlists with pins & order, listening history,
 * subscribed artists, saved collections) as well as backward-compatible v1 settings imports.
 *
 * Offline downloaded audio files, search history, cached lyrics, and active playback queue
 * are excluded from JSON backups.
 */
object FullBackupSerializer {

    private val KNOWN_V1_SETTINGS_KEYS = setOf(
        "onboardingCompleted",
        "themeMode",
        "playerTheme",
        "fullBleedCoverArt",
        "showVolumeSlider",
        "showRemainingTime",
        "blurUnfocusedLyrics",
        "showLyricsPreviewStrip",
        "sleepTimerFadeOut",
        "audioCacheLimitMb",
        "frostedGlassEnabled",
        "reduceAnimation",
        "hideTopPicks",
        "appLanguage",
        "wifiQuality",
        "cellularQuality",
        "downloadQuality",
        "wifiOnlyDownloads",
        "syncPlaybackHistoryToYtm",
        "crossfadeSeconds",
        "skipSilence",
        "autoplayEnabled",
        "playbackSpeed",
        "preferWordSyncedLyrics",
        "enabledLyricsSources",
        "lyricsSourceOrder",
        "translationLanguage",
        "showLyricsCardLogo",
        "equalizerEnabled",
        "equalizerMode",
        "equalizerToneX",
        "equalizerToneY",
        "equalizerFocused",
        "equalizerBalance",
        "equalizerBands",
        "memberSinceMs",
    )

    const val MAX_BACKUP_FILE_BYTES: Long = 25L * 1024L * 1024L

    /**
     * Reads UTF-8 text from [input] in bounded chunks, aborting immediately with
     * [BackupTooLargeException] if the stream exceeds [maxBytes] (preventing OOM on hostile/corrupt files).
     */
    fun readBoundedUtf8(input: InputStream, maxBytes: Long = MAX_BACKUP_FILE_BYTES): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw BackupTooLargeException(actualBytes = total, maxBytes = maxBytes)
            }
            out.write(buffer, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    fun encodeV2(backup: MusicaBackupV2): String =
        HttpClients.json.encodeToString(backup)

    fun parse(rawJson: String, maxBytes: Long = MAX_BACKUP_FILE_BYTES): ParsedBackup {
        if (rawJson.length.toLong() > maxBytes) {
            throw BackupTooLargeException(actualBytes = rawJson.length.toLong(), maxBytes = maxBytes)
        }
        val cleaned = rawJson.removePrefix("\uFEFF").trim()
        val element = HttpClients.json.parseToJsonElement(cleaned)
        val obj = element as? JsonObject
            ?: throw IllegalArgumentException("Backup JSON must be an object")

        val version = (obj["schemaVersion"] as? JsonPrimitive)?.intOrNull
        if (version != null && version > MusicaBackupV2.SCHEMA_VERSION) {
            throw UnsupportedBackupVersionException(version, MusicaBackupV2.SCHEMA_VERSION)
        }
        if (version != null && version < 1) {
            throw IllegalArgumentException("Invalid backup schemaVersion: $version")
        }

        return if (version == MusicaBackupV2.SCHEMA_VERSION || obj.containsKey("settings")) {
            parseResilientV2(obj, version ?: MusicaBackupV2.SCHEMA_VERSION)
        } else {
            if (obj.keys.none { it in KNOWN_V1_SETTINGS_KEYS }) {
                throw IllegalArgumentException("Unrecognized backup JSON format")
            }
            val v1Settings = HttpClients.json.decodeFromJsonElement<UserSettings>(obj)
            ParsedBackup.SettingsOnlyV1(v1Settings)
        }
    }

    private inline fun <reified T> decodeListResilient(
        array: JsonArray?,
        isValid: (T) -> Boolean = { true },
    ): Pair<List<T>, Int> {
        if (array == null) return emptyList<T>() to 0
        val out = ArrayList<T>(array.size)
        var skipped = 0
        for (elem in array) {
            val decoded = runCatching { HttpClients.json.decodeFromJsonElement<T>(elem) }.getOrNull()
            if (decoded != null && isValid(decoded)) {
                out += decoded
            } else {
                skipped++
            }
        }
        return out to skipped
    }

    private fun parseResilientV2(obj: JsonObject, version: Int): ParsedBackup.FullV2 {
        val exportedAtMs = (obj["exportedAtMs"] as? JsonPrimitive)?.longOrNull ?: System.currentTimeMillis()
        val settingsObj = obj["settings"]
        val settings = if (settingsObj != null) {
            HttpClients.json.decodeFromJsonElement<UserSettings>(settingsObj)
        } else {
            UserSettings()
        }
        val (songs, skippedSongs) = decodeListResilient<SongBackup>(obj["songs"] as? JsonArray) {
            it.videoId.isNotBlank() && it.title.isNotBlank()
        }
        val (playlists, skippedPlaylists) = decodeListResilient<PlaylistBackup>(obj["playlists"] as? JsonArray) {
            it.playlistId.isNotBlank() && it.title.isNotBlank()
        }
        val (history, skippedHistory) = decodeListResilient<PlayHistoryBackup>(obj["playHistory"] as? JsonArray) {
            it.videoId.isNotBlank() && it.playedAtMs > 0L
        }
        val (artists, skippedArtists) = decodeListResilient<SubscribedArtistBackup>(obj["subscribedArtists"] as? JsonArray) {
            it.browseId.isNotBlank() && it.name.isNotBlank()
        }
        val (collections, skippedCollections) = decodeListResilient<SavedCollectionBackup>(obj["savedCollections"] as? JsonArray) {
            it.browseId.isNotBlank() && it.title.isNotBlank()
        }
        val totalSkipped = skippedSongs + skippedPlaylists + skippedHistory + skippedArtists + skippedCollections
        return ParsedBackup.FullV2(
            data = MusicaBackupV2(
                schemaVersion = version,
                exportedAtMs = exportedAtMs,
                settings = settings,
                songs = songs,
                playlists = playlists,
                playHistory = history,
                subscribedArtists = artists,
                savedCollections = collections,
            ),
            skippedEntries = totalSkipped,
        )
    }

    suspend fun exportFromDatabase(
        db: MusicaDatabase,
        settings: UserSettings,
    ): String {
        val backup = db.withTransaction {
            val songs = db.songDao().getAllSongs().map { entity ->
                val artists = runCatching {
                    HttpClients.json.decodeFromString<List<ArtistRef>>(entity.artistsJson)
                }.getOrDefault(emptyList())
                SongBackup(
                    videoId = entity.videoId,
                    title = entity.title,
                    artists = artists,
                    albumName = entity.albumName,
                    albumBrowseId = entity.albumBrowseId,
                    durationMs = entity.durationMs,
                    thumbnailUrl = entity.thumbnailUrl,
                    isExplicit = entity.isExplicit,
                    isLiked = entity.isLiked,
                    likedAtMs = entity.likedAtMs,
                    isDisliked = entity.isDisliked,
                )
            }

            val crossRefsByPlaylist = db.playlistDao().getAllCrossRefs().groupBy { it.playlistId }
            val playlists = db.playlistDao().getAllPlaylists().map { pl ->
                val orderedRefs = crossRefsByPlaylist[pl.playlistId]
                    .orEmpty()
                    .sortedBy { it.position }
                PlaylistBackup(
                    playlistId = pl.playlistId,
                    title = pl.title,
                    description = pl.description,
                    thumbnailUrl = pl.thumbnailUrl,
                    isRemoteYtm = pl.isRemoteYtm,
                    updatedAtMs = pl.updatedAtMs,
                    isPinned = pl.isPinned,
                    pinnedAtMs = pl.pinnedAtMs,
                    trackVideoIds = orderedRefs.map { it.videoId },
                    trackSetVideoIds = orderedRefs.mapNotNull { ref ->
                        ref.setVideoId?.takeIf { it.isNotBlank() }?.let { ref.videoId to it }
                    }.toMap(),
                )
            }

            val history = db.historyDao().getAllHistoryRaw().map { h ->
                PlayHistoryBackup(
                    videoId = h.videoId,
                    playedAtMs = h.playedAtMs,
                    listenedDurationMs = h.listenedDurationMs,
                )
            }

            val artists = db.subscribedArtistDao().getAll().map { a ->
                SubscribedArtistBackup(
                    browseId = a.browseId,
                    name = a.name,
                    thumbnailUrl = a.thumbnailUrl,
                    subscribedAtMs = a.subscribedAtMs,
                )
            }

            val collections = db.savedCollectionDao().getAll().map { c ->
                SavedCollectionBackup(
                    browseId = c.browseId,
                    type = c.type,
                    title = c.title,
                    subtitle = c.subtitle,
                    thumbnailUrl = c.thumbnailUrl,
                    savedAtMs = c.savedAtMs,
                )
            }

            val exportMemberSince = earliestPositiveTimestamp(
                settings.memberSinceMs,
                history.minOfOrNull { it.playedAtMs },
                songs.mapNotNull { it.likedAtMs.takeIf { ts -> ts > 0L } }.minOrNull(),
                artists.mapNotNull { it.subscribedAtMs.takeIf { ts -> ts > 0L } }.minOrNull(),
                collections.mapNotNull { it.savedAtMs.takeIf { ts -> ts > 0L } }.minOrNull(),
            )

            MusicaBackupV2(
                settings = settings.copy(memberSinceMs = exportMemberSince),
                songs = songs,
                playlists = playlists,
                playHistory = history,
                subscribedArtists = artists,
                savedCollections = collections,
            )
        }
        return encodeV2(backup)
    }

    suspend fun importIntoDatabase(
        db: MusicaDatabase,
        settingsStore: SettingsStore,
        rawJson: String,
        mode: BackupImportMode = BackupImportMode.MERGE,
    ): BackupImportResult = importWithGateways(
        db = RoomBackupDatabaseGateway(db),
        settings = DataStoreBackupSettingsGateway(settingsStore),
        rawJson = rawJson,
        mode = mode,
    )

    internal suspend fun importWithGateways(
        db: BackupDatabaseGateway,
        settings: BackupSettingsGateway,
        rawJson: String,
        mode: BackupImportMode = BackupImportMode.MERGE,
    ): BackupImportResult {
        val parsed = try {
            parse(rawJson)
        } catch (ce: CancellationException) {
            throw ce
        } catch (u: UnsupportedBackupVersionException) {
            return BackupImportResult.Failure(
                kind = BackupImportErrorKind.UNSUPPORTED_VERSION,
                detail = u.message ?: "Unsupported backup version ${u.foundVersion}",
                foundVersion = u.foundVersion,
                maxSupportedVersion = u.maxSupportedVersion,
            )
        } catch (large: BackupTooLargeException) {
            return BackupImportResult.Failure(
                kind = BackupImportErrorKind.FILE_TOO_LARGE,
                detail = large.message ?: "Backup file is too large",
            )
        } catch (e: Throwable) {
            return BackupImportResult.Failure(
                kind = BackupImportErrorKind.INVALID_FORMAT,
                detail = e.message ?: "Invalid backup JSON",
            )
        }

        return when (parsed) {
            is ParsedBackup.SettingsOnlyV1 -> {
                try {
                    settings.restoreFrom(parsed.settings)
                    BackupImportResult.Success(
                        schemaVersion = 1,
                        mode = mode,
                        songsImported = 0,
                        playlistsImported = 0,
                        historyImported = 0,
                        artistsImported = 0,
                        collectionsImported = 0,
                        restoredLanguage = parsed.settings.appLanguage,
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Throwable) {
                    BackupImportResult.Failure(
                        kind = BackupImportErrorKind.SETTINGS_ERROR,
                        detail = e.message ?: "Failed to restore settings",
                    )
                }
            }

            is ParsedBackup.FullV2 -> importV2Atomically(db, settings, parsed.data, mode, parsed.skippedEntries)
        }
    }

    private suspend fun importV2Atomically(
        db: BackupDatabaseGateway,
        settings: BackupSettingsGateway,
        data: MusicaBackupV2,
        mode: BackupImportMode,
        skippedEntries: Int = 0,
    ): BackupImportResult {
        val previousSettings = runCatching { settings.readCurrent() }.getOrNull()
        var settingsApplied = false

        return try {
            var historyImported = 0
            db.runInTransaction {
                if (mode == BackupImportMode.REPLACE) {
                    db.clearAllForReplace()
                }

                val existingSongsById = if (mode == BackupImportMode.MERGE) {
                    db.getAllSongs().associateBy { it.videoId }
                } else {
                    emptyMap()
                }
                val existingPlaylistsById = if (mode == BackupImportMode.MERGE) {
                    db.getAllPlaylists().associateBy { it.playlistId }
                } else {
                    emptyMap()
                }
                val existingRefsByPlaylist = if (mode == BackupImportMode.MERGE) {
                    db.getAllCrossRefs().groupBy { it.playlistId }
                } else {
                    emptyMap()
                }

                data.songs.forEach { s ->
                    val existing = existingSongsById[s.videoId]
                    val merged = if (existing == null || mode == BackupImportMode.REPLACE) {
                        SongEntity(
                            videoId = s.videoId,
                            title = s.title,
                            artistsJson = HttpClients.json.encodeToString(s.artists),
                            albumName = s.albumName,
                            albumBrowseId = s.albumBrowseId,
                            durationMs = s.durationMs,
                            thumbnailUrl = s.thumbnailUrl,
                            isExplicit = s.isExplicit,
                            isLiked = s.isLiked,
                            likedAtMs = s.likedAtMs,
                            isDisliked = s.isDisliked,
                        )
                    } else {
                        mergeSongEntity(existing = existing, incoming = s)
                    }
                    db.upsertSong(merged)
                }

                data.playlists.forEach { pl ->
                    val existing = existingPlaylistsById[pl.playlistId]
                    val incomingUpdatedAt = pl.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                    val mergedPlaylist = if (existing == null || mode == BackupImportMode.REPLACE) {
                        PlaylistEntity(
                            playlistId = pl.playlistId,
                            title = pl.title,
                            description = pl.description,
                            thumbnailUrl = pl.thumbnailUrl,
                            isRemoteYtm = pl.isRemoteYtm,
                            updatedAtMs = incomingUpdatedAt,
                            isPinned = pl.isPinned,
                            pinnedAtMs = pl.pinnedAtMs,
                        )
                    } else {
                        mergePlaylistEntity(existing = existing, incoming = pl, incomingUpdatedAt = incomingUpdatedAt)
                    }
                    db.upsertPlaylist(mergedPlaylist)

                    if (mode == BackupImportMode.REPLACE || existing == null) {
                        db.clearSongsInPlaylist(pl.playlistId)
                        pl.trackVideoIds.forEachIndexed { idx, videoId ->
                            db.addSongToPlaylist(
                                PlaylistSongCrossRef(
                                    playlistId = pl.playlistId,
                                    videoId = videoId,
                                    position = idx,
                                    setVideoId = pl.trackSetVideoIds[videoId],
                                ),
                            )
                        }
                    } else {
                        val existingRefs = existingRefsByPlaylist[pl.playlistId].orEmpty().sortedBy { it.position }
                        val seenVideoIds = existingRefs.mapTo(HashSet(existingRefs.size)) { it.videoId }
                        var nextPosition = (existingRefs.maxOfOrNull { it.position } ?: -1) + 1
                        pl.trackVideoIds.forEach { videoId ->
                            if (seenVideoIds.add(videoId)) {
                                db.addSongToPlaylist(
                                    PlaylistSongCrossRef(
                                        playlistId = pl.playlistId,
                                        videoId = videoId,
                                        position = nextPosition++,
                                        setVideoId = pl.trackSetVideoIds[videoId],
                                    ),
                                )
                            }
                        }
                    }
                }

                val existingKeys = db.getAllHistoryRaw()
                    .map { "${it.videoId}|${it.playedAtMs}" }
                    .toHashSet()
                data.playHistory.forEach { h ->
                    val key = "${h.videoId}|${h.playedAtMs}"
                    if (existingKeys.add(key)) {
                        db.insertHistory(
                            PlayHistoryEntity(
                                videoId = h.videoId,
                                playedAtMs = h.playedAtMs,
                                listenedDurationMs = h.listenedDurationMs,
                            ),
                        )
                        historyImported++
                    }
                }

                data.subscribedArtists.forEach { a ->
                    db.upsertSubscribedArtist(
                        SubscribedArtistEntity(
                            browseId = a.browseId,
                            name = a.name,
                            thumbnailUrl = a.thumbnailUrl,
                            subscribedAtMs = a.subscribedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        ),
                    )
                }

                data.savedCollections.forEach { c ->
                    db.upsertSavedCollection(
                        SavedCollectionEntity(
                            browseId = c.browseId,
                            type = c.type,
                            title = c.title,
                            subtitle = c.subtitle,
                            thumbnailUrl = c.thumbnailUrl,
                            savedAtMs = c.savedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        ),
                    )
                }

                // Restore settings INSIDE the Room transaction so a settings failure rolls back
                // all SQLite changes automatically (preventing DB-yes / settings-no partial restores).
                val restoredMemberSince = earliestPositiveTimestamp(
                    data.settings.memberSinceMs,
                    data.playHistory.minOfOrNull { it.playedAtMs },
                    data.songs.mapNotNull { it.likedAtMs.takeIf { ts -> ts > 0L } }.minOrNull(),
                    data.subscribedArtists.mapNotNull { it.subscribedAtMs.takeIf { ts -> ts > 0L } }.minOrNull(),
                    data.savedCollections.mapNotNull { it.savedAtMs.takeIf { ts -> ts > 0L } }.minOrNull(),
                    data.exportedAtMs,
                )
                try {
                    settings.restoreFrom(data.settings.copy(memberSinceMs = restoredMemberSince))
                    settingsApplied = true
                } catch (ce: CancellationException) {
                    throw ce
                } catch (se: Throwable) {
                    throw BackupSettingsRestoreException(se)
                }
            }

            BackupImportResult.Success(
                schemaVersion = data.schemaVersion,
                mode = mode,
                songsImported = data.songs.size,
                playlistsImported = data.playlists.size,
                historyImported = historyImported,
                artistsImported = data.subscribedArtists.size,
                collectionsImported = data.savedCollections.size,
                restoredLanguage = data.settings.appLanguage,
                skippedEntries = skippedEntries,
            )
        } catch (ce: CancellationException) {
            if (settingsApplied && previousSettings != null) {
                runCatching { settings.restoreFrom(previousSettings) }
            }
            throw ce
        } catch (se: BackupSettingsRestoreException) {
            BackupImportResult.Failure(
                kind = BackupImportErrorKind.SETTINGS_ERROR,
                detail = se.cause?.message ?: se.message ?: "Failed to restore settings",
            )
        } catch (e: Throwable) {
            // If DB transaction commit failed after settings were written, roll back settings too.
            if (settingsApplied && previousSettings != null) {
                runCatching { settings.restoreFrom(previousSettings) }
            }
            BackupImportResult.Failure(
                kind = BackupImportErrorKind.DATABASE_ERROR,
                detail = e.message ?: "Database import error",
            )
        }
    }

    private fun mergeSongEntity(existing: SongEntity, incoming: SongBackup): SongEntity {
        val backupIsNewer = incoming.likedAtMs > existing.likedAtMs
        val localHasPreference = existing.isLiked || existing.isDisliked
        val useIncomingPreference = when {
            existing.likedAtMs > incoming.likedAtMs -> false
            backupIsNewer -> true
            localHasPreference -> false
            else -> incoming.isLiked || incoming.isDisliked
        }
        val incomingArtistsJson = HttpClients.json.encodeToString(incoming.artists)
        return existing.copy(
            title = existing.title.ifBlank { incoming.title },
            artistsJson = if (existing.artistsJson.isBlank() || existing.artistsJson == "[]") incomingArtistsJson else existing.artistsJson,
            albumName = existing.albumName ?: incoming.albumName,
            albumBrowseId = existing.albumBrowseId ?: incoming.albumBrowseId,
            durationMs = if (existing.durationMs > 0L) existing.durationMs else incoming.durationMs,
            thumbnailUrl = existing.thumbnailUrl ?: incoming.thumbnailUrl,
            isExplicit = existing.isExplicit || incoming.isExplicit,
            isLiked = if (useIncomingPreference) incoming.isLiked else existing.isLiked,
            likedAtMs = if (useIncomingPreference) incoming.likedAtMs else existing.likedAtMs,
            isDisliked = if (useIncomingPreference) incoming.isDisliked else existing.isDisliked,
        )
    }

    private fun mergePlaylistEntity(
        existing: PlaylistEntity,
        incoming: PlaylistBackup,
        incomingUpdatedAt: Long,
    ): PlaylistEntity {
        val incomingMetadataNewer = incoming.updatedAtMs > 0L && incoming.updatedAtMs > existing.updatedAtMs
        val incomingPinNewer = incoming.pinnedAtMs > existing.pinnedAtMs
        return existing.copy(
            title = if (incomingMetadataNewer && incoming.title.isNotBlank()) incoming.title else existing.title,
            description = if (incomingMetadataNewer) incoming.description else existing.description.ifBlank { incoming.description },
            thumbnailUrl = if (incomingMetadataNewer) (incoming.thumbnailUrl ?: existing.thumbnailUrl) else (existing.thumbnailUrl ?: incoming.thumbnailUrl),
            isRemoteYtm = existing.isRemoteYtm || incoming.isRemoteYtm,
            updatedAtMs = maxOf(existing.updatedAtMs, incomingUpdatedAt),
            isPinned = if (incomingPinNewer) incoming.isPinned else existing.isPinned,
            pinnedAtMs = if (incomingPinNewer) incoming.pinnedAtMs else existing.pinnedAtMs,
        )
    }
}
