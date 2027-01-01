package com.music.musica.data.backup

import com.music.musica.core.database.PlayHistoryEntity
import com.music.musica.core.database.PlaylistEntity
import com.music.musica.core.database.PlaylistSongCrossRef
import com.music.musica.core.database.SavedCollectionEntity
import com.music.musica.core.database.SongEntity
import com.music.musica.core.database.SubscribedArtistEntity
import com.music.musica.core.model.AppLanguage
import com.music.musica.core.model.ArtistRef
import com.music.musica.core.model.AudioQuality
import com.music.musica.core.model.ThemeMode
import com.music.musica.core.network.HttpClients
import com.music.musica.core.settings.UserSettings
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class FullBackupSerializerTest {

    private class FakeDbGateway(
        var failCommitWith: Throwable? = null,
    ) : BackupDatabaseGateway {
        val songs = linkedMapOf<String, SongEntity>()
        val playlists = linkedMapOf<String, PlaylistEntity>()
        val crossRefs = mutableListOf<PlaylistSongCrossRef>()
        val history = mutableListOf<PlayHistoryEntity>()
        val artists = linkedMapOf<String, SubscribedArtistEntity>()
        val collections = linkedMapOf<String, SavedCollectionEntity>()

        override suspend fun <T> runInTransaction(block: suspend () -> T): T {
            val snapSongs = LinkedHashMap(songs)
            val snapPlaylists = LinkedHashMap(playlists)
            val snapCrossRefs = ArrayList(crossRefs)
            val snapHistory = ArrayList(history)
            val snapArtists = LinkedHashMap(artists)
            val snapCollections = LinkedHashMap(collections)
            return try {
                val res = block()
                failCommitWith?.let { throw it }
                res
            } catch (t: Throwable) {
                songs.clear(); songs.putAll(snapSongs)
                playlists.clear(); playlists.putAll(snapPlaylists)
                crossRefs.clear(); crossRefs.addAll(snapCrossRefs)
                history.clear(); history.addAll(snapHistory)
                artists.clear(); artists.putAll(snapArtists)
                collections.clear(); collections.putAll(snapCollections)
                throw t
            }
        }

        override suspend fun clearAllForReplace() {
            crossRefs.clear()
            playlists.clear()
            history.clear()
            artists.clear()
            collections.clear()
            songs.clear()
        }

        override suspend fun getAllSongs(): List<SongEntity> = songs.values.toList()
        override suspend fun getAllPlaylists(): List<PlaylistEntity> = playlists.values.toList()
        override suspend fun getAllCrossRefs(): List<PlaylistSongCrossRef> = crossRefs.toList()

        override suspend fun upsertSong(entity: SongEntity) {
            songs[entity.videoId] = entity
        }

        override suspend fun upsertPlaylist(entity: PlaylistEntity) {
            playlists[entity.playlistId] = entity
        }

        override suspend fun clearSongsInPlaylist(playlistId: String) {
            crossRefs.removeAll { it.playlistId == playlistId }
        }

        override suspend fun addSongToPlaylist(ref: PlaylistSongCrossRef) {
            crossRefs.add(ref)
        }

        override suspend fun getAllHistoryRaw(): List<PlayHistoryEntity> = history.toList()

        override suspend fun insertHistory(entry: PlayHistoryEntity) {
            history.add(entry)
        }

        override suspend fun upsertSubscribedArtist(entity: SubscribedArtistEntity) {
            artists[entity.browseId] = entity
        }

        override suspend fun upsertSavedCollection(entity: SavedCollectionEntity) {
            collections[entity.browseId] = entity
        }
    }

    private class FakeSettingsGateway(
        var current: UserSettings = UserSettings(),
        var failRestoreWith: Throwable? = null,
    ) : BackupSettingsGateway {
        var lastExactMemberSinceOverwrite: Boolean? = null
        override suspend fun readCurrent(): UserSettings = current
        override suspend fun restoreFrom(restored: UserSettings, exactMemberSinceOverwrite: Boolean) {
            failRestoreWith?.let { throw it }
            lastExactMemberSinceOverwrite = exactMemberSinceOverwrite
            val nextMemberSince = if (exactMemberSinceOverwrite) {
                restored.memberSinceMs.coerceAtLeast(0L)
            } else {
                com.music.musica.core.settings.earliestPositiveTimestamp(
                    current.memberSinceMs,
                    restored.memberSinceMs,
                )
            }
            current = restored.copy(memberSinceMs = nextMemberSince)
        }
    }

    @Test
    fun roundTripsFullV2BackupIncludingSettingsLibraryPlaylistsHistoryAndCollections() {
        val original = MusicaBackupV2(
            exportedAtMs = 1_750_000_000_000L,
            settings = UserSettings(
                onboardingCompleted = true,
                themeMode = ThemeMode.DARK,
                audioCacheLimitMb = 1024,
                downloadQuality = AudioQuality.MAX,
                wifiOnlyDownloads = true,
                syncPlaybackHistoryToYtm = false,
                glassPerformanceMode = true,
            ),
            songs = listOf(
                SongBackup(
                    videoId = "abc12345678",
                    title = "Midnight Echo",
                    artists = listOf(ArtistRef("Luna", "UC_luna")),
                    albumName = "After Hours",
                    albumBrowseId = "MPREb_1",
                    durationMs = 215_000L,
                    isLiked = true,
                    likedAtMs = 1_700_000_000_000L,
                ),
            ),
            playlists = listOf(
                PlaylistBackup(
                    playlistId = "local_001",
                    title = "Late Night Drive",
                    isPinned = true,
                    pinnedAtMs = 1_710_000_000_000L,
                    trackVideoIds = listOf("abc12345678", "xyz98765432"),
                    trackSetVideoIds = mapOf("abc12345678" to "SET_VID_1"),
                ),
            ),
            playHistory = listOf(
                PlayHistoryBackup(videoId = "abc12345678", playedAtMs = 1_720_000_000_000L, listenedDurationMs = 180_000L),
            ),
            subscribedArtists = listOf(
                SubscribedArtistBackup(browseId = "UC_luna", name = "Luna", subscribedAtMs = 1_700_000_000_000L),
            ),
            savedCollections = listOf(
                SavedCollectionBackup(browseId = "MPREb_1", type = "ALBUM", title = "After Hours"),
            ),
        )

        val encoded = FullBackupSerializer.encodeV2(original)
        val parsed = FullBackupSerializer.parse(encoded)
        assertTrue(parsed is ParsedBackup.FullV2)

        val decoded = (parsed as ParsedBackup.FullV2).data
        assertEquals(MusicaBackupV2.SCHEMA_VERSION, decoded.schemaVersion)
        assertTrue(decoded.settings.onboardingCompleted)
        assertEquals(ThemeMode.DARK, decoded.settings.themeMode)
        assertEquals(1024, decoded.settings.audioCacheLimitMb)
        assertEquals(AudioQuality.MAX, decoded.settings.downloadQuality)
        assertTrue(decoded.settings.wifiOnlyDownloads)
        assertEquals(false, decoded.settings.syncPlaybackHistoryToYtm)
        assertTrue(decoded.settings.glassPerformanceMode)
        assertEquals(1, decoded.songs.size)
        assertTrue(decoded.songs[0].isLiked)
        assertEquals(1, decoded.playlists.size)
        assertTrue(decoded.playlists[0].isPinned)
        assertEquals(listOf("abc12345678", "xyz98765432"), decoded.playlists[0].trackVideoIds)
        assertEquals("SET_VID_1", decoded.playlists[0].trackSetVideoIds["abc12345678"])
        assertEquals(1, decoded.playHistory.size)
        assertEquals(1, decoded.subscribedArtists.size)
        assertEquals(1, decoded.savedCollections.size)
    }

    @Test
    fun parsesLegacyV1SettingsOnlyBackupCleanly() {
        val v1Settings = UserSettings(
            themeMode = ThemeMode.LIGHT,
            crossfadeSeconds = 8,
            audioCacheLimitMb = 768,
            skipSilence = true,
        )
        val legacyJson = HttpClients.json.encodeToString(v1Settings)

        val parsed = FullBackupSerializer.parse(legacyJson)
        assertTrue(parsed is ParsedBackup.SettingsOnlyV1)
        val settings = (parsed as ParsedBackup.SettingsOnlyV1).settings
        assertEquals(ThemeMode.LIGHT, settings.themeMode)
        assertEquals(8, settings.crossfadeSeconds)
        assertEquals(768, settings.audioCacheLimitMb)
        assertTrue(settings.skipSilence)
        assertFalse(settings.glassPerformanceMode)
    }

    @Test
    fun parsesV1SettingsContainingOnlyEqualizerKeys() {
        val eqOnlyJson = """{"equalizerEnabled":true,"equalizerMode":"MANUAL","equalizerBalance":0.25}"""
        val parsed = FullBackupSerializer.parse(eqOnlyJson)
        assertTrue(parsed is ParsedBackup.SettingsOnlyV1)
        val settings = (parsed as ParsedBackup.SettingsOnlyV1).settings
        assertTrue(settings.equalizerEnabled)
        assertEquals(0.25f, settings.equalizerBalance, 0.001f)
    }

    @Test(expected = UnsupportedBackupVersionException::class)
    fun parse_rejectsFutureSchemaVersionAboveUpperBound() {
        FullBackupSerializer.parse("""{"schemaVersion":3,"settings":{}}""")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEmptyObjectJsonAsBackup() {
        FullBackupSerializer.parse("{}")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnrelatedJsonObjectAsBackup() {
        FullBackupSerializer.parse("""{"foo":"bar","count":42}""")
    }

    @Test
    fun import_mergeKeepsExistingLocalItemsAndDeduplicatesHistory() = runTest {
        val db = FakeDbGateway()
        db.songs["local_keep"] = SongEntity("local_keep", "Local Only", "[]", null, null, 120_000L, null, false, true, 1L, false)
        db.playlists["pl_local"] = PlaylistEntity("pl_local", "Local PL", "", null, false, 1L, false, 0L)
        db.history += PlayHistoryEntity(videoId = "s1", playedAtMs = 1_000L, listenedDurationMs = 90_000L)
        val settings = FakeSettingsGateway()

        val backup = MusicaBackupV2(
            settings = UserSettings(onboardingCompleted = true, appLanguage = AppLanguage.INDONESIAN),
            songs = listOf(SongBackup(videoId = "s1", title = "Backed Up", isLiked = true)),
            playlists = listOf(PlaylistBackup(playlistId = "pl_bak", title = "Backup PL", trackVideoIds = listOf("s1"))),
            playHistory = listOf(
                PlayHistoryBackup(videoId = "s1", playedAtMs = 1_000L, listenedDurationMs = 90_000L), // duplicate
                PlayHistoryBackup(videoId = "s1", playedAtMs = 2_000L, listenedDurationMs = 60_000L), // new
            ),
        )

        val result = FullBackupSerializer.importWithGateways(
            db = db,
            settings = settings,
            rawJson = FullBackupSerializer.encodeV2(backup),
            mode = BackupImportMode.MERGE,
        )

        assertTrue(result is BackupImportResult.Success)
        val ok = result as BackupImportResult.Success
        assertEquals(BackupImportMode.MERGE, ok.mode)
        assertEquals(1, ok.songsImported)
        assertEquals(1, ok.playlistsImported)
        assertEquals(1, ok.historyImported) // deduplicated!
        assertEquals(AppLanguage.INDONESIAN, ok.restoredLanguage)
        assertTrue("Local song preserved in MERGE", db.songs.containsKey("local_keep"))
        assertTrue("Local playlist preserved in MERGE", db.playlists.containsKey("pl_local"))
        assertTrue(db.songs.containsKey("s1"))
        assertTrue(db.playlists.containsKey("pl_bak"))
        assertEquals(2, db.history.size)
        assertTrue(settings.current.onboardingCompleted)
    }

    @Test
    fun import_replaceClearsExistingLocalDataBeforeRestoring() = runTest {
        val db = FakeDbGateway()
        db.songs["stale_song"] = SongEntity("stale_song", "Stale", "[]", null, null, 120_000L, null, false, true, 1L, false)
        db.playlists["stale_pl"] = PlaylistEntity("stale_pl", "Stale PL", "", null, false, 1L, false, 0L)
        db.history += PlayHistoryEntity(videoId = "stale_song", playedAtMs = 500L, listenedDurationMs = 30_000L)
        val settings = FakeSettingsGateway()

        val backup = MusicaBackupV2(
            settings = UserSettings(themeMode = ThemeMode.LIGHT),
            songs = listOf(SongBackup(videoId = "fresh_song", title = "Fresh")),
            playlists = listOf(PlaylistBackup(playlistId = "fresh_pl", title = "Fresh PL", trackVideoIds = listOf("fresh_song"))),
        )

        val result = FullBackupSerializer.importWithGateways(
            db = db,
            settings = settings,
            rawJson = FullBackupSerializer.encodeV2(backup),
            mode = BackupImportMode.REPLACE,
        )

        assertTrue(result is BackupImportResult.Success)
        assertFalse(db.songs.containsKey("stale_song"))
        assertFalse(db.playlists.containsKey("stale_pl"))
        assertEquals(setOf("fresh_song"), db.songs.keys)
        assertEquals(setOf("fresh_pl"), db.playlists.keys)
        assertEquals(0, db.history.size)
        assertEquals(ThemeMode.LIGHT, settings.current.themeMode)
    }

    @Test
    fun import_settingsFailureRollsBackDatabaseTransactionAtomically() = runTest {
        val db = FakeDbGateway()
        db.songs["orig"] = SongEntity("orig", "Original", "[]", null, null, 100_000L, null, false, true, 1L, false)
        val settings = FakeSettingsGateway(
            current = UserSettings(themeMode = ThemeMode.DARK),
            failRestoreWith = IOException("DataStore disk full"),
        )

        val backup = MusicaBackupV2(
            settings = UserSettings(themeMode = ThemeMode.LIGHT),
            songs = listOf(SongBackup(videoId = "new_song", title = "New")),
        )

        val result = FullBackupSerializer.importWithGateways(
            db = db,
            settings = settings,
            rawJson = FullBackupSerializer.encodeV2(backup),
            mode = BackupImportMode.REPLACE,
        )

        assertTrue(result is BackupImportResult.Failure)
        val failure = result as BackupImportResult.Failure
        assertEquals(BackupImportErrorKind.SETTINGS_ERROR, failure.kind)
        assertTrue(failure.detail.contains("disk full"))
        // DB must be completely unchanged (rolled back!)
        assertEquals(setOf("orig"), db.songs.keys)
        assertEquals(ThemeMode.DARK, settings.current.themeMode)
    }

    @Test
    fun import_databaseCommitFailureRollsBackRestoredSettingsAtomically() = runTest {
        val db = FakeDbGateway(failCommitWith = IOException("SQLite commit failed"))
        val settings = FakeSettingsGateway(current = UserSettings(themeMode = ThemeMode.DARK))
        val backup = MusicaBackupV2(
            settings = UserSettings(themeMode = ThemeMode.LIGHT),
            songs = listOf(SongBackup(videoId = "s1", title = "Song")),
        )

        val result = FullBackupSerializer.importWithGateways(
            db = db,
            settings = settings,
            rawJson = FullBackupSerializer.encodeV2(backup),
            mode = BackupImportMode.MERGE,
        )

        assertTrue(result is BackupImportResult.Failure)
        assertEquals(BackupImportErrorKind.DATABASE_ERROR, (result as BackupImportResult.Failure).kind)
        // Settings must be rolled back to DARK!
        assertEquals(ThemeMode.DARK, settings.current.themeMode)
    }

    @Test
    fun import_unsupportedSchemaVersionReturnsTypedFailure() = runTest {
        val result = FullBackupSerializer.importWithGateways(
            db = FakeDbGateway(),
            settings = FakeSettingsGateway(),
            rawJson = """{"schemaVersion":99,"settings":{}}""",
        )
        assertTrue(result is BackupImportResult.Failure)
        val fail = result as BackupImportResult.Failure
        assertEquals(BackupImportErrorKind.UNSUPPORTED_VERSION, fail.kind)
        assertEquals(99, fail.foundVersion)
    }

    @Test
    fun import_mergePreservesNewerLocalPlaylistSongsMetadataAndSongPreferences() = runTest {
        val db = FakeDbGateway()
        // Existing newer local playlist with a newly added track ("local_new_track") and renamed title
        db.playlists["pl_shared"] = PlaylistEntity(
            playlistId = "pl_shared",
            title = "Renamed Yesterday",
            description = "Fresh local desc",
            thumbnailUrl = "https://local/thumb",
            isRemoteYtm = false,
            updatedAtMs = 5_000L,
            isPinned = true,
            pinnedAtMs = 4_500L,
        )
        db.crossRefs += PlaylistSongCrossRef("pl_shared", "s1", position = 0, setVideoId = null)
        db.crossRefs += PlaylistSongCrossRef("pl_shared", "local_new_track", position = 1, setVideoId = null)

        // Local song with newer likedAtMs (5000 > 1000) and another song where backup is newer (8000 > 2000)
        db.songs["s_local_newer"] = SongEntity(
            videoId = "s_local_newer",
            title = "Local Newer Title",
            artistsJson = "[]",
            albumName = "Local Album",
            albumBrowseId = null,
            durationMs = 200_000L,
            thumbnailUrl = null,
            isExplicit = false,
            isLiked = true,
            likedAtMs = 5_000L,
            isDisliked = false,
        )
        db.songs["s_backup_newer"] = SongEntity(
            videoId = "s_backup_newer",
            title = "Old Local",
            artistsJson = "[]",
            albumName = null,
            albumBrowseId = null,
            durationMs = 180_000L,
            thumbnailUrl = null,
            isExplicit = false,
            isLiked = false,
            likedAtMs = 2_000L,
            isDisliked = false,
        )

        val backup = MusicaBackupV2(
            settings = UserSettings(),
            songs = listOf(
                SongBackup(videoId = "s1", title = "Shared Track"),
                SongBackup(videoId = "backup_only_track", title = "Backup Only Track"),
                SongBackup(
                    videoId = "s_local_newer",
                    title = "Old Backup Title",
                    isLiked = false,
                    likedAtMs = 1_000L,
                    isDisliked = true,
                ),
                SongBackup(
                    videoId = "s_backup_newer",
                    title = "Backup Newer",
                    isLiked = true,
                    likedAtMs = 8_000L,
                    isDisliked = false,
                ),
            ),
            playlists = listOf(
                PlaylistBackup(
                    playlistId = "pl_shared",
                    title = "Old Backup Playlist Name",
                    description = "Stale desc",
                    updatedAtMs = 1_000L,
                    isPinned = false,
                    pinnedAtMs = 500L,
                    trackVideoIds = listOf("s1", "backup_only_track"),
                ),
            ),
        )

        val result = FullBackupSerializer.importWithGateways(
            db = db,
            settings = FakeSettingsGateway(),
            rawJson = FullBackupSerializer.encodeV2(backup),
            mode = BackupImportMode.MERGE,
        )

        assertTrue(result is BackupImportResult.Success)
        // Newer local playlist title, description, and pin state must NOT be overwritten by older backup
        val mergedPl = db.playlists["pl_shared"]!!
        assertEquals("Renamed Yesterday", mergedPl.title)
        assertEquals("Fresh local desc", mergedPl.description)
        assertTrue(mergedPl.isPinned)
        assertEquals(5_000L, mergedPl.updatedAtMs)

        // Playlist tracks must be union-merged (existing local_new_track kept, backup_only_track appended, s1 not duplicated)
        val mergedTrackIds = db.crossRefs
            .filter { it.playlistId == "pl_shared" }
            .sortedBy { it.position }
            .map { it.videoId }
        assertEquals(listOf("s1", "local_new_track", "backup_only_track"), mergedTrackIds)

        // Newer local song preference wins; newer backup song preference wins
        val localNewer = db.songs["s_local_newer"]!!
        assertTrue(localNewer.isLiked)
        assertFalse(localNewer.isDisliked)
        assertEquals(5_000L, localNewer.likedAtMs)

        val backupNewer = db.songs["s_backup_newer"]!!
        assertTrue(backupNewer.isLiked)
        assertEquals(8_000L, backupNewer.likedAtMs)
    }

    @Test
    fun readBoundedUtf8AndParse_rejectOversizedPayloadWithBackupTooLargeException() = runTest {
        val oversized = ByteArray(2048) { 'a'.code.toByte() }
        var threw = false
        try {
            FullBackupSerializer.readBoundedUtf8(oversized.inputStream(), maxBytes = 1024L)
        } catch (e: BackupTooLargeException) {
            threw = true
            assertEquals(1024L, e.maxBytes)
        }
        assertTrue("readBoundedUtf8 must abort stream exceeding maxBytes", threw)

        var parseThrew = false
        try {
            FullBackupSerializer.parse("{\"schemaVersion\":2,\"songs\":[]}", maxBytes = 10L)
        } catch (_: BackupTooLargeException) {
            parseThrew = true
        }
        assertTrue("parse must also enforce maxBytes guard", parseThrew)
    }

    @Test
    fun parseAndImport_skipsMalformedItemInsteadOfAbortingEntireRestore() = runTest {
        val jsonWithCorruptSong = """
            {
              "schemaVersion": 2,
              "exportedAtMs": 1750000000000,
              "settings": {},
              "songs": [
                { "videoId": "valid_1", "title": "Intact Song", "isLiked": true, "likedAtMs": 5000 },
                { "videoId": "broken_missing_title" },
                { "videoId": "", "title": "Blank ID" }
              ],
              "playlists": [
                { "playlistId": "pl_good", "title": "Good Playlist", "trackVideoIds": ["valid_1"] },
                { "playlistId": "pl_bad" }
              ]
            }
        """.trimIndent()

        val db = FakeDbGateway()
        val result = FullBackupSerializer.importWithGateways(
            db = db,
            settings = FakeSettingsGateway(),
            rawJson = jsonWithCorruptSong,
            mode = BackupImportMode.MERGE,
        )

        assertTrue("Expected Success skipping corrupt entries, got $result", result is BackupImportResult.Success)
        val ok = result as BackupImportResult.Success
        assertEquals(1, ok.songsImported)
        assertEquals(1, ok.playlistsImported)
        assertEquals(3, ok.skippedEntries)
        assertTrue("valid_1" in db.songs)
        assertTrue("pl_good" in db.playlists)
    }

    @Test
    fun import_recoversEarliestMemberSinceFromLegacyBackupMissingField() = runTest {
        val oct2026 = 1_792_000_000_000L
        val nov2026 = 1_795_600_000_000L
        val legacyBackup = MusicaBackupV2(
            exportedAtMs = nov2026,
            settings = UserSettings(memberSinceMs = 0L),
            songs = listOf(SongBackup(videoId = "s1", title = "Song 1", isLiked = true, likedAtMs = nov2026)),
            playHistory = listOf(PlayHistoryBackup(videoId = "s1", playedAtMs = oct2026, listenedDurationMs = 120_000L)),
        )

        val settings = FakeSettingsGateway(current = UserSettings(memberSinceMs = 1_796_120_000_000L))
        val result = FullBackupSerializer.importWithGateways(
            db = FakeDbGateway(),
            settings = settings,
            rawJson = FullBackupSerializer.encodeV2(legacyBackup),
            mode = BackupImportMode.REPLACE,
        )

        assertTrue(result is BackupImportResult.Success)
        assertEquals(oct2026, settings.current.memberSinceMs)
    }

    @Test
    fun import_filtersOrphanPlaylistAndHistoryVideoIdsReferencingMissingSongs() = runTest {
        val db = FakeDbGateway()
        val settings = FakeSettingsGateway()
        val backup = MusicaBackupV2(
            songs = listOf(
                SongBackup(videoId = "valid_1", title = "Valid Song"),
            ),
            playlists = listOf(
                PlaylistBackup(
                    playlistId = "pl_1",
                    title = "Mixed Playlist",
                    trackVideoIds = listOf("valid_1", "missing_orphan_1", "missing_orphan_2"),
                ),
            ),
            playHistory = listOf(
                PlayHistoryBackup(videoId = "valid_1", playedAtMs = 1_000L, listenedDurationMs = 60_000L),
                PlayHistoryBackup(videoId = "missing_orphan_hist", playedAtMs = 2_000L, listenedDurationMs = 60_000L),
            ),
        )

        val result = FullBackupSerializer.importParsedWithGateways(
            db = db,
            settings = settings,
            parsed = ParsedBackup.FullV2(backup),
            mode = BackupImportMode.REPLACE,
        )

        assertTrue(result is BackupImportResult.Success)
        val ok = result as BackupImportResult.Success
        assertEquals(1, ok.songsImported)
        assertEquals(1, ok.historyImported)
        assertEquals(3, ok.skippedEntries)
        assertEquals(listOf("valid_1"), db.crossRefs.map { it.videoId })
        assertEquals(listOf("valid_1"), db.history.map { it.videoId })
    }

    @Test
    fun import_databaseCommitFailureRollsBackMemberSinceWithExactOverwrite() = runTest {
        val nov2026 = 1_795_600_000_000L
        val oct2026 = 1_792_000_000_000L
        val db = FakeDbGateway(failCommitWith = IOException("SQLite commit failed"))
        val settings = FakeSettingsGateway(current = UserSettings(themeMode = ThemeMode.DARK, memberSinceMs = nov2026))
        val backup = MusicaBackupV2(
            exportedAtMs = oct2026,
            settings = UserSettings(themeMode = ThemeMode.LIGHT, memberSinceMs = oct2026),
            songs = listOf(SongBackup(videoId = "s1", title = "Song")),
        )

        val result = FullBackupSerializer.importParsedWithGateways(
            db = db,
            settings = settings,
            parsed = ParsedBackup.FullV2(backup),
            mode = BackupImportMode.MERGE,
        )

        assertTrue(result is BackupImportResult.Failure)
        assertEquals(BackupImportErrorKind.DATABASE_ERROR, (result as BackupImportResult.Failure).kind)
        assertEquals(true, settings.lastExactMemberSinceOverwrite)
        assertEquals(ThemeMode.DARK, settings.current.themeMode)
        assertEquals(
            "Rollback must restore exact pre-import memberSinceMs instead of keeping earlier failed backup timestamp",
            nov2026,
            settings.current.memberSinceMs,
        )
    }

    @Test
    fun parse_capsExcessivePlaylistTracksAgainstDos() {
        val hugeTrackList = (1..(FullBackupSerializer.MAX_PLAYLIST_TRACKS_COUNT + 50)).map { "v_$it" }
        val backup = MusicaBackupV2(
            playlists = listOf(
                PlaylistBackup(
                    playlistId = "pl_huge",
                    title = "Huge",
                    trackVideoIds = hugeTrackList,
                ),
            ),
        )
        val parsed = FullBackupSerializer.parse(FullBackupSerializer.encodeV2(backup)) as ParsedBackup.FullV2
        assertEquals(FullBackupSerializer.MAX_PLAYLIST_TRACKS_COUNT, parsed.data.playlists.first().trackVideoIds.size)
        assertEquals(50, parsed.skippedEntries)
    }

    @Test
    fun parse_rejectsMalformedNonIntSchemaVersionAndUnrelatedSettingsJson() {
        val invalidPayloads = listOf(
            """{"schemaVersion": 3.0, "settings": {}}""",
            """{"schemaVersion": "3", "settings": {}}""",
            """{"schemaVersion": 9999999999, "settings": {}}""",
            """{"settings": {"editor.fontSize": 14}}""",
            """{"settings": "off"}""",
            """{"schemaVersion": 1, "settings": {}}""",
        )
        for (payload in invalidPayloads) {
            var threw = false
            try {
                FullBackupSerializer.parse(payload)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Must reject invalid/unrelated backup payload: $payload", threw)
        }
    }

    @Test
    fun import_preservesOnboardingCompletedWhenBackupOmitsOrClearsIt() = runTest {
        val db = FakeDbGateway()
        val settings = FakeSettingsGateway(current = UserSettings(onboardingCompleted = true))

        val v1Result = FullBackupSerializer.importWithGateways(
            db = db,
            settings = settings,
            rawJson = """{"equalizerEnabled":true,"equalizerMode":"MANUAL"}""",
            mode = BackupImportMode.MERGE,
        )
        assertTrue(v1Result is BackupImportResult.Success)
        assertTrue("Partial V1 backup must not eject an already-onboarded user", settings.current.onboardingCompleted)
        assertTrue(settings.current.equalizerEnabled)

        val v2Json = FullBackupSerializer.encodeV2(
            MusicaBackupV2(
                settings = UserSettings(onboardingCompleted = false, frostedGlassEnabled = false),
            ),
        )
        val v2Result = FullBackupSerializer.importWithGateways(
            db = db,
            settings = settings,
            rawJson = v2Json,
            mode = BackupImportMode.MERGE,
        )
        assertTrue(v2Result is BackupImportResult.Success)
        assertTrue("V2 backup with onboardingCompleted=false must keep onboarded user inside app", settings.current.onboardingCompleted)
        assertFalse(settings.current.frostedGlassEnabled)
    }

    @Test
    fun parse_sanitizesUntrustedFieldsPreservesRemoteSongCountAndAvoidsQuadraticSettingsDecode() {
        val unknownKeys = (1..5_000).joinToString(",") { "\"unknown_$it\":$it" }
        val payload = """
            {
              "schemaVersion": 2,
              "exportedAtMs": 1700000000000,
              "settings": {
                "themeMode": "FUTURE_UNKNOWN_MODE",
                "frostedGlassEnabled": false,
                "translationLanguage": "${"x".repeat(500)}",
                $unknownKeys
              },
              "songs": [
                {
                  "videoId": "valid_id_1",
                  "title": "Safe Song",
                  "durationMs": -5000,
                  "thumbnailUrl": "file:///data/data/com.music.musica/databases/musica.db",
                  "isLiked": true,
                  "isDisliked": true
                },
                {
                  "videoId": "bad&id=evil",
                  "title": "Injected ID"
                }
              ],
              "playlists": [
                {
                  "playlistId": "VLPL123",
                  "title": "Remote List",
                  "isRemoteYtm": true,
                  "remoteSongCount": 42,
                  "thumbnailUrl": "content://com.android.providers/secret",
                  "trackVideoIds": ["valid_id_1", "bad&id=evil"]
                }
              ],
              "playHistory": [
                {"videoId": "valid_id_1", "playedAtMs": 1700000001000, "listenedDurationMs": -999}
              ]
            }
        """.trimIndent()

        val startMs = System.currentTimeMillis()
        val parsed = FullBackupSerializer.parse(payload) as ParsedBackup.FullV2
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue("Resilient settings decode with 5k unknown keys should stay fast (<2000ms), took ${elapsedMs}ms", elapsedMs < 2_000L)
        assertFalse(parsed.data.settings.frostedGlassEnabled)
        assertEquals(FullBackupSerializer.MAX_TRANSLATION_LANGUAGE_LENGTH, parsed.data.settings.translationLanguage.length)

        assertEquals(1, parsed.data.songs.size)
        val song = parsed.data.songs.single()
        assertEquals("valid_id_1", song.videoId)
        assertEquals(0L, song.durationMs)
        assertEquals(null, song.thumbnailUrl)
        assertTrue(song.isLiked)
        assertFalse("isLiked && isDisliked must be normalized to mutually exclusive", song.isDisliked)

        val playlist = parsed.data.playlists.single()
        assertEquals(42, playlist.remoteSongCount)
        assertEquals(null, playlist.thumbnailUrl)
        assertEquals(listOf("valid_id_1"), playlist.trackVideoIds)

        assertEquals(0L, parsed.data.playHistory.single().listenedDurationMs)
    }
}
