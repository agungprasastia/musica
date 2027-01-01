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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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
    val remoteSongCount: Int? = null,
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
    suspend fun restoreFrom(restored: UserSettings, exactMemberSinceOverwrite: Boolean = false)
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
    override suspend fun restoreFrom(restored: UserSettings, exactMemberSinceOverwrite: Boolean) =
        settingsStore.restoreFrom(restored, exactMemberSinceOverwrite = exactMemberSinceOverwrite)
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
        "homeSignInBannerDismissed",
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
        "glassPerformanceMode",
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
        "shuffleEnabled",
        "repeatMode",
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
    internal const val MAX_SONGS_COUNT = 50_000
    internal const val MAX_PLAYLISTS_COUNT = 2_000
    internal const val MAX_PLAYLIST_TRACKS_COUNT = 10_000
    internal const val MAX_HISTORY_COUNT = 100_000
    internal const val MAX_ARTISTS_COUNT = 10_000
    internal const val MAX_COLLECTIONS_COUNT = 10_000
    internal const val MAX_ID_LENGTH = 256
    internal const val MAX_TEXT_LENGTH = 1_024
    internal const val MAX_URL_LENGTH = 2_048
    internal const val MAX_ARTISTS_PER_SONG = 50
    internal const val MAX_TRANSLATION_LANGUAGE_LENGTH = 16
    private val importMutex = Mutex()
    private val SAFE_VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_\\-]{1,64}$")
    private val V2_COLLECTION_ARRAY_KEYS = setOf(
        "songs",
        "playlists",
        "playHistory",
        "subscribedArtists",
        "savedCollections",
    )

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

    private fun utf8ByteLength(text: String): Long {
        var bytes = 0L
        var i = 0
        val len = text.length
        while (i < len) {
            val c = text[i].code
            when {
                c < 0x80 -> bytes += 1L
                c < 0x800 -> bytes += 2L
                c in 0xD800..0xDBFF && i + 1 < len && text[i + 1].code in 0xDC00..0xDFFF -> {
                    bytes += 4L
                    i++
                }
                else -> bytes += 3L
            }
            i++
        }
        return bytes
    }

    private fun sanitizeHttpsUrl(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_URL_LENGTH } ?: return null
        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        if (!parsed.isHttps || parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
        return trimmed
    }

    private fun sanitizeId(raw: String?, maxLen: Int = MAX_ID_LENGTH): String? =
        raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= maxLen }

    private fun sanitizeVideoId(raw: String?): String? =
        raw?.trim()?.takeIf { SAFE_VIDEO_ID_REGEX.matches(it) }

    private fun sanitizeText(raw: String?, maxLen: Int = MAX_TEXT_LENGTH): String =
        raw?.trim()?.take(maxLen).orEmpty()

    private fun sanitizeSettings(settings: UserSettings): UserSettings {
        val cleanLang = settings.translationLanguage
            .trim()
            .take(MAX_TRANSLATION_LANGUAGE_LENGTH)
            .ifEmpty { "en" }
        return settings.copy(
            translationLanguage = cleanLang,
            audioCacheLimitMb = settings.audioCacheLimitMb.coerceIn(128, 4096),
            crossfadeSeconds = settings.crossfadeSeconds.coerceIn(0, 12),
            playbackSpeed = if (settings.playbackSpeed.isFinite()) settings.playbackSpeed.coerceIn(0.5f, 2.0f) else 1.0f,
            equalizerBalance = if (settings.equalizerBalance.isFinite()) settings.equalizerBalance.coerceIn(-1f, 1f) else 0f,
            memberSinceMs = settings.memberSinceMs.coerceAtLeast(0L),
        )
    }

    private fun decodeSettingsResilient(element: kotlinx.serialization.json.JsonElement): UserSettings {
        val direct = runCatching { HttpClients.json.decodeFromJsonElement<UserSettings>(element) }
        if (direct.isSuccess) return sanitizeSettings(direct.getOrThrow())
        val obj = element as? JsonObject ?: return UserSettings()
        // Drop only unrecognized/incompatible fields (e.g., future enum values) so the rest of
        // the user's backup restores cleanly with safe defaults. Filter to KNOWN_V1_SETTINGS_KEYS
        // first to avoid O(N) full UserSettings decodes on malicious/unknown keys.
        val validEntries = linkedMapOf<String, kotlinx.serialization.json.JsonElement>()
        for ((key, value) in obj) {
            if (key !in KNOWN_V1_SETTINGS_KEYS) continue
            val probe = JsonObject(mapOf(key to value))
            if (runCatching { HttpClients.json.decodeFromJsonElement<UserSettings>(probe) }.isSuccess) {
                validEntries[key] = value
            }
        }
        val decoded = runCatching {
            HttpClients.json.decodeFromJsonElement<UserSettings>(JsonObject(validEntries))
        }.getOrDefault(UserSettings())
        return sanitizeSettings(decoded)
    }

    fun parse(rawJson: String, maxBytes: Long = MAX_BACKUP_FILE_BYTES): ParsedBackup {
        val actualBytes = utf8ByteLength(rawJson)
        if (actualBytes > maxBytes) {
            throw BackupTooLargeException(actualBytes = actualBytes, maxBytes = maxBytes)
        }
        val cleaned = rawJson.removePrefix("\uFEFF").trim()
        val element = HttpClients.json.parseToJsonElement(cleaned)
        val obj = element as? JsonObject
            ?: throw IllegalArgumentException("Backup JSON must be an object")

        val version: Int? = if (obj.containsKey("schemaVersion")) {
            val rawVer = obj["schemaVersion"] as? JsonPrimitive
            val parsedVer = if (rawVer != null && !rawVer.isString) rawVer.intOrNull else null
            parsedVer ?: throw IllegalArgumentException("Invalid backup schemaVersion")
        } else {
            null
        }
        if (version != null && version > MusicaBackupV2.SCHEMA_VERSION) {
            throw UnsupportedBackupVersionException(version, MusicaBackupV2.SCHEMA_VERSION)
        }
        if (version != null && version < 1) {
            throw IllegalArgumentException("Invalid backup schemaVersion: $version")
        }

        val settingsNode = obj["settings"] as? JsonObject
        val hasKnownNestedSettings = settingsNode != null && settingsNode.keys.any { it in KNOWN_V1_SETTINGS_KEYS }
        val hasV2CollectionArray = V2_COLLECTION_ARRAY_KEYS.any { obj[it] is JsonArray }
        val isV2Shape = version == MusicaBackupV2.SCHEMA_VERSION ||
            (version == null && (hasKnownNestedSettings || hasV2CollectionArray))

        return if (isV2Shape) {
            parseResilientV2(obj, MusicaBackupV2.SCHEMA_VERSION)
        } else {
            if (obj.keys.none { it in KNOWN_V1_SETTINGS_KEYS }) {
                throw IllegalArgumentException("Unrecognized backup JSON format")
            }
            val v1Settings = decodeSettingsResilient(obj)
            ParsedBackup.SettingsOnlyV1(v1Settings)
        }
    }

    private inline fun <reified T> decodeListResilient(
        array: JsonArray?,
        maxElements: Int,
        isValid: (T) -> Boolean = { true },
    ): Pair<List<T>, Int> {
        if (array == null) return emptyList<T>() to 0
        val limit = minOf(array.size, maxElements)
        val out = ArrayList<T>(limit)
        var skipped = (array.size - limit).coerceAtLeast(0)
        for (i in 0 until limit) {
            val decoded = runCatching { HttpClients.json.decodeFromJsonElement<T>(array[i]) }.getOrNull()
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
            decodeSettingsResilient(settingsObj)
        } else {
            UserSettings()
        }
        val (rawSongs, skippedSongs) = decodeListResilient<SongBackup>(
            array = obj["songs"] as? JsonArray,
            maxElements = MAX_SONGS_COUNT,
        ) {
            sanitizeVideoId(it.videoId) != null && it.title.isNotBlank()
        }
        val songs = rawSongs.map { s ->
            val cleanLiked = s.isLiked
            val cleanDisliked = s.isDisliked && !cleanLiked
            s.copy(
                videoId = s.videoId.trim(),
                title = sanitizeText(s.title),
                artists = s.artists
                    .take(MAX_ARTISTS_PER_SONG)
                    .mapNotNull { a ->
                        val name = sanitizeText(a.name, 256)
                        if (name.isEmpty()) null else ArtistRef(name = name, browseId = sanitizeId(a.browseId))
                    },
                albumName = s.albumName?.let { sanitizeText(it, 512).ifEmpty { null } },
                albumBrowseId = sanitizeId(s.albumBrowseId),
                durationMs = s.durationMs.coerceAtLeast(0L),
                thumbnailUrl = sanitizeHttpsUrl(s.thumbnailUrl),
                isLiked = cleanLiked,
                likedAtMs = s.likedAtMs.coerceAtLeast(0L),
                isDisliked = cleanDisliked,
            )
        }
        var skippedPlaylistTracks = 0
        val (rawPlaylists, skippedPlaylists) = decodeListResilient<PlaylistBackup>(
            array = obj["playlists"] as? JsonArray,
            maxElements = MAX_PLAYLISTS_COUNT,
        ) {
            sanitizeId(it.playlistId) != null && it.title.isNotBlank()
        }
        val playlists = rawPlaylists.map { pl ->
            val boundedIds = if (pl.trackVideoIds.size > MAX_PLAYLIST_TRACKS_COUNT) {
                skippedPlaylistTracks += pl.trackVideoIds.size - MAX_PLAYLIST_TRACKS_COUNT
                pl.trackVideoIds.take(MAX_PLAYLIST_TRACKS_COUNT)
            } else {
                pl.trackVideoIds
            }
            val cleanTrackIds = boundedIds.mapNotNull { sanitizeVideoId(it) }
            skippedPlaylistTracks += (boundedIds.size - cleanTrackIds.size)
            val cleanTrackIdSet = cleanTrackIds.toHashSet()
            val cleanSetVideoIds = buildMap {
                for ((vid, setId) in pl.trackSetVideoIds) {
                    if (size >= MAX_PLAYLIST_TRACKS_COUNT) break
                    val cleanVid = sanitizeVideoId(vid) ?: continue
                    if (cleanVid !in cleanTrackIdSet) continue
                    val cleanSetId = sanitizeId(setId) ?: continue
                    put(cleanVid, cleanSetId)
                }
            }
            pl.copy(
                playlistId = pl.playlistId.trim(),
                title = sanitizeText(pl.title),
                description = sanitizeText(pl.description, 4_096),
                thumbnailUrl = sanitizeHttpsUrl(pl.thumbnailUrl),
                updatedAtMs = pl.updatedAtMs.coerceAtLeast(0L),
                pinnedAtMs = pl.pinnedAtMs.coerceAtLeast(0L),
                remoteSongCount = pl.remoteSongCount?.coerceAtLeast(0),
                trackVideoIds = cleanTrackIds,
                trackSetVideoIds = cleanSetVideoIds,
            )
        }
        val (rawHistory, skippedHistory) = decodeListResilient<PlayHistoryBackup>(
            array = obj["playHistory"] as? JsonArray,
            maxElements = MAX_HISTORY_COUNT,
        ) {
            sanitizeVideoId(it.videoId) != null && it.playedAtMs > 0L
        }
        val history = rawHistory.map { h ->
            h.copy(
                videoId = h.videoId.trim(),
                listenedDurationMs = h.listenedDurationMs.coerceAtLeast(0L),
            )
        }
        val (rawArtists, skippedArtists) = decodeListResilient<SubscribedArtistBackup>(
            array = obj["subscribedArtists"] as? JsonArray,
            maxElements = MAX_ARTISTS_COUNT,
        ) {
            sanitizeId(it.browseId) != null && it.name.isNotBlank()
        }
        val artists = rawArtists.map { a ->
            a.copy(
                browseId = a.browseId.trim(),
                name = sanitizeText(a.name, 512),
                thumbnailUrl = sanitizeHttpsUrl(a.thumbnailUrl),
                subscribedAtMs = a.subscribedAtMs.coerceAtLeast(0L),
            )
        }
        val (rawCollections, skippedCollections) = decodeListResilient<SavedCollectionBackup>(
            array = obj["savedCollections"] as? JsonArray,
            maxElements = MAX_COLLECTIONS_COUNT,
        ) {
            sanitizeId(it.browseId) != null && it.title.isNotBlank()
        }
        val collections = rawCollections.map { c ->
            c.copy(
                browseId = c.browseId.trim(),
                type = sanitizeText(c.type, 64),
                title = sanitizeText(c.title),
                subtitle = c.subtitle?.let { sanitizeText(it, 512).ifEmpty { null } },
                thumbnailUrl = sanitizeHttpsUrl(c.thumbnailUrl),
                savedAtMs = c.savedAtMs.coerceAtLeast(0L),
            )
        }
        val totalSkipped = skippedSongs + skippedPlaylists + skippedPlaylistTracks +
            skippedHistory + skippedArtists + skippedCollections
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
                    remoteSongCount = pl.remoteSongCount,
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

    /**
     * Imports an already-parsed [ParsedBackup] directly without retaining or re-parsing the
     * raw 25 MB JSON string (Wave 2 hook for `MusicaChrome.kt` / `SettingsAndUpdatesController.kt`).
     */
    suspend fun importIntoDatabase(
        db: MusicaDatabase,
        settingsStore: SettingsStore,
        parsed: ParsedBackup,
        mode: BackupImportMode = BackupImportMode.MERGE,
    ): BackupImportResult = importParsedWithGateways(
        db = RoomBackupDatabaseGateway(db),
        settings = DataStoreBackupSettingsGateway(settingsStore),
        parsed = parsed,
        mode = mode,
    )

    suspend fun importIntoDatabase(
        db: MusicaDatabase,
        settingsStore: SettingsStore,
        data: MusicaBackupV2,
        mode: BackupImportMode = BackupImportMode.MERGE,
        skippedEntries: Int = 0,
    ): BackupImportResult = importParsedWithGateways(
        db = RoomBackupDatabaseGateway(db),
        settings = DataStoreBackupSettingsGateway(settingsStore),
        parsed = ParsedBackup.FullV2(data = data, skippedEntries = skippedEntries),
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

        return importParsedWithGateways(db, settings, parsed, mode)
    }

    internal suspend fun importParsedWithGateways(
        db: BackupDatabaseGateway,
        settings: BackupSettingsGateway,
        parsed: ParsedBackup,
        mode: BackupImportMode = BackupImportMode.MERGE,
    ): BackupImportResult = importMutex.withLock {
        when (parsed) {
        is ParsedBackup.SettingsOnlyV1 -> {
            try {
                val previousSettings = runCatching { settings.readCurrent() }.getOrNull()
                val effectiveSettings = if (previousSettings?.onboardingCompleted == true && !parsed.settings.onboardingCompleted) {
                    parsed.settings.copy(onboardingCompleted = true)
                } else {
                    parsed.settings
                }
                settings.restoreFrom(effectiveSettings)
                BackupImportResult.Success(
                    schemaVersion = 1,
                    mode = mode,
                    songsImported = 0,
                    playlistsImported = 0,
                    historyImported = 0,
                    artistsImported = 0,
                    collectionsImported = 0,
                    restoredLanguage = effectiveSettings.appLanguage,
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

        // Restore DataStore settings BEFORE acquiring the SQLite write lock so DataStore disk I/O
        // never blocks Room transactions; if SQLite fails or cancels, settings are rolled back
        // with exact-overwrite semantics (including memberSinceMs).
        val restoredMemberSince = earliestPositiveTimestamp(
            data.settings.memberSinceMs,
            data.playHistory.minOfOrNull { it.playedAtMs },
            data.songs.mapNotNull { it.likedAtMs.takeIf { ts -> ts > 0L } }.minOrNull(),
            data.subscribedArtists.mapNotNull { it.subscribedAtMs.takeIf { ts -> ts > 0L } }.minOrNull(),
            data.savedCollections.mapNotNull { it.savedAtMs.takeIf { ts -> ts > 0L } }.minOrNull(),
            data.exportedAtMs,
        )
        try {
            val effectiveOnboarding = data.settings.onboardingCompleted || (previousSettings?.onboardingCompleted == true)
            settings.restoreFrom(
                restored = data.settings.copy(
                    memberSinceMs = restoredMemberSince,
                    onboardingCompleted = effectiveOnboarding,
                ),
                exactMemberSinceOverwrite = false,
            )
            settingsApplied = true
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: Throwable) {
            return BackupImportResult.Failure(
                kind = BackupImportErrorKind.SETTINGS_ERROR,
                detail = se.message ?: "Failed to restore settings",
            )
        }

        return try {
            var historyImported = 0
            var orphanSkipped = 0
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
                            isDisliked = s.isDisliked && !s.isLiked,
                        )
                    } else {
                        mergeSongEntity(existing = existing, incoming = s)
                    }
                    db.upsertSong(merged)
                }

                // Build the authoritative set of songs present in Room so orphan playlist/history
                // references pointing to missing songs are never inserted.
                val validSongIds = db.getAllSongs().mapTo(HashSet()) { it.videoId }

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
                            remoteSongCount = pl.remoteSongCount,
                        )
                    } else {
                        mergePlaylistEntity(existing = existing, incoming = pl, incomingUpdatedAt = incomingUpdatedAt)
                    }
                    db.upsertPlaylist(mergedPlaylist)

                    if (mode == BackupImportMode.REPLACE || existing == null) {
                        db.clearSongsInPlaylist(pl.playlistId)
                        var pos = 0
                        val seenInPlaylist = HashSet<String>(pl.trackVideoIds.size)
                        pl.trackVideoIds.forEach { videoId ->
                            if (videoId !in validSongIds) {
                                orphanSkipped++
                            } else if (seenInPlaylist.add(videoId)) {
                                db.addSongToPlaylist(
                                    PlaylistSongCrossRef(
                                        playlistId = pl.playlistId,
                                        videoId = videoId,
                                        position = pos++,
                                        setVideoId = pl.trackSetVideoIds[videoId],
                                    ),
                                )
                            }
                        }
                    } else {
                        val existingRefs = existingRefsByPlaylist[pl.playlistId].orEmpty().sortedBy { it.position }
                        val seenVideoIds = existingRefs.mapTo(HashSet(existingRefs.size)) { it.videoId }
                        var nextPosition = (existingRefs.maxOfOrNull { it.position } ?: -1) + 1
                        pl.trackVideoIds.forEach { videoId ->
                            if (videoId !in validSongIds) {
                                orphanSkipped++
                            } else if (seenVideoIds.add(videoId)) {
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
                    if (h.videoId !in validSongIds) {
                        orphanSkipped++
                        return@forEach
                    }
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
                skippedEntries = skippedEntries + orphanSkipped,
            )
        } catch (ce: CancellationException) {
            if (settingsApplied && previousSettings != null) {
                withContext(NonCancellable) {
                    runCatching {
                        settings.restoreFrom(previousSettings, exactMemberSinceOverwrite = true)
                    }
                }
            }
            throw ce
        } catch (e: Throwable) {
            // If DB transaction commit failed after settings were written, roll back settings exactly.
            if (settingsApplied && previousSettings != null) {
                withContext(NonCancellable) {
                    runCatching {
                        settings.restoreFrom(previousSettings, exactMemberSinceOverwrite = true)
                    }
                }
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
            isDisliked = if (useIncomingPreference) (incoming.isDisliked && !incoming.isLiked) else (existing.isDisliked && !existing.isLiked),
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
            remoteSongCount = if (incomingMetadataNewer) (incoming.remoteSongCount ?: existing.remoteSongCount) else (existing.remoteSongCount ?: incoming.remoteSongCount),
        )
    }
}
