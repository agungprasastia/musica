package com.music.musica.data.repository

import com.music.musica.core.database.PlayHistoryEntity
import com.music.musica.core.database.PlayHistoryWithSong
import com.music.musica.core.database.PlaylistEntity
import com.music.musica.core.database.PlaylistSongCrossRef
import com.music.musica.core.database.PlaylistWithCount
import com.music.musica.core.database.SavedCollectionEntity
import com.music.musica.core.database.SearchHistoryEntity
import com.music.musica.core.database.SongEntity
import com.music.musica.core.database.SubscribedArtistEntity
import com.music.musica.core.model.ArtistRef
import com.music.musica.core.model.BrowseType
import com.music.musica.core.model.DetailPage
import com.music.musica.core.model.HomeShelf
import com.music.musica.core.model.LikeStatus
import com.music.musica.core.model.ReplayPeriod
import com.music.musica.core.model.ShelfItem
import com.music.musica.core.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class LibraryRepositoryTest {

    private fun sampleSong(id: String, title: String = "Song $id") = Song(
        videoId = id,
        title = title,
        artists = listOf(ArtistRef("Artist $id", "UC_$id")),
        durationMs = 180_000L,
    )

    @Test
    fun syncFromYouTubeMusic_partialPaginationReachedEndFalse_doesNotDeleteExistingAlbumsArtistsOrPlaylists() = runTest {
        val store = FakeLibraryStoreGateway().apply {
            savedCollections["MPREb_old_album"] = SavedCollectionEntity("MPREb_old_album", BrowseType.ALBUM.name, "Old Album")
            subscribedArtists["UC_old_artist"] = SubscribedArtistEntity("UC_old_artist", "Old Artist")
            playlists["PL_old_remote"] = PlaylistEntity("PL_old_remote", "Old Remote", isRemoteYtm = true)
            playlists["local_keep"] = PlaylistEntity("local_keep", "Local Mix", isRemoteYtm = false)
            songs["v_old_liked"] = SongEntity.fromSong(sampleSong("v_old_liked"), isLiked = true, likedAtMs = 1_000L)
        }
        val remote = FakeLibraryRemoteGateway().apply {
            // Liked songs fails on page 2 -> reachedEnd = false
            likedSongsHandler = { cont ->
                if (cont == null) Result.success(listOf(sampleSong("v_new_liked")) to "page2_token")
                else Result.failure(RuntimeException("Network dropped on page 2"))
            }
            // Albums, artists, playlists all return page 1 with reachedEnd = false
            savedAlbumsResult = Result.success(
                listOf(ShelfItem.Album("MPREb_new", "New Album", null, null)) to false,
            )
            subscribedArtistsResult = Result.success(
                listOf(ShelfItem.Artist("UC_new", "New Artist", null, null)) to false,
            )
            remotePlaylistsResult = Result.success(
                LibraryBrowseResult(
                    shelves = listOf(
                        HomeShelf(
                            title = "Playlists",
                            items = listOf(ShelfItem.Playlist("VLPL_new", "New Remote", null, null)),
                        ),
                    ),
                    reachedEnd = false,
                ),
            )
        }

        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })
        repo.syncFromYouTubeMusic()

        // New items were inserted, AND existing page 2+ items were NOT wiped because reachedEnd == false
        assertTrue("v_new_liked" in store.songs && store.songs["v_new_liked"]!!.isLiked)
        assertTrue("Partial liked sync must preserve existing liked song", store.songs["v_old_liked"]!!.isLiked)

        assertTrue("MPREb_new" in store.savedCollections)
        assertTrue("Partial albums sync must NOT delete existing album", "MPREb_old_album" in store.savedCollections)

        assertTrue("UC_new" in store.subscribedArtists)
        assertTrue("Partial artists sync must NOT delete existing artist", "UC_old_artist" in store.subscribedArtists)

        assertTrue("PL_new" in store.playlists)
        assertTrue("Partial playlists sync must NOT delete existing remote playlist", "PL_old_remote" in store.playlists)
        assertTrue("Local playlist must never be deleted", "local_keep" in store.playlists)
    }

    @Test
    fun parseRemotePlaylistSongCount_readsEnglishAndIndonesianSubtitles() {
        assertEquals(24, parseRemotePlaylistSongCount("Playlist • 24 songs"))
        assertEquals(24, parseRemotePlaylistSongCount("Playlist • 24 lagu"))
        assertEquals(1, parseRemotePlaylistSongCount("1 song"))
        assertEquals(1234, parseRemotePlaylistSongCount("Playlist • 1.234 lagu"))
        assertEquals(null, parseRemotePlaylistSongCount("Playlist"))
        assertEquals(null, parseRemotePlaylistSongCount(null))
    }

    @Test
    fun syncFromYouTubeMusic_storesRemoteSongCountFromSubtitle() = runTest {
        val store = FakeLibraryStoreGateway().apply {
            // Only 3 tracks were ever added through Musica, so the local
            // cross-ref count understates this 24-song remote playlist.
            playlists["PL_mine"] = PlaylistEntity("PL_mine", "Lagu Saya", isRemoteYtm = true)
            repeat(3) { i ->
                crossRefs.add(PlaylistSongCrossRef("PL_mine", "v$i", i))
            }
        }
        val remote = FakeLibraryRemoteGateway().apply {
            remotePlaylistsResult = Result.success(
                LibraryBrowseResult(
                    shelves = listOf(
                        HomeShelf(
                            title = "Playlists",
                            items = listOf(
                                ShelfItem.Playlist("VLPL_mine", "Lagu Saya", "Playlist • 24 lagu", null),
                            ),
                        ),
                    ),
                    reachedEnd = true,
                ),
            )
        }

        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })
        repo.syncFromYouTubeMusic()

        val synced = store.playlists.getValue("PL_mine")
        assertEquals(24, synced.remoteSongCount)
        // Display count prefers the remote total over the 3 local cross-refs.
        assertEquals(24, synced.toUserPlaylist(songCount = 3).songCount)
        // Local playlists keep using their local count.
        assertEquals(
            3,
            PlaylistEntity("local_x", "Local", isRemoteYtm = false)
                .toUserPlaylist(songCount = 3).songCount,
        )
    }

    private fun remotePlaylistsResultWithCount(subtitle: String) = Result.success(
        LibraryBrowseResult(
            shelves = listOf(
                HomeShelf(
                    title = "Playlists",
                    items = listOf(ShelfItem.Playlist("VLPL_mine", "Lagu Saya", subtitle, null)),
                ),
            ),
            reachedEnd = true,
        ),
    )

    @Test
    fun addSongToPlaylist_duringSync_staleSyncDoesNotOverwriteIncrementedCount() = runTest {
        val gate = CompletableDeferred<Unit>()
        val store = FakeLibraryStoreGateway().apply {
            playlists["PL_mine"] = PlaylistEntity(
                "PL_mine", "Lagu Saya", isRemoteYtm = true, remoteSongCount = 24,
            )
        }
        val remote = FakeLibraryRemoteGateway().apply {
            // Hold the sync in its first section so its playlist snapshot
            // (taken before the add, still reporting 24) lands afterwards.
            likedSongsHandler = {
                gate.await()
                Result.success(emptyList<Song>() to null)
            }
            remotePlaylistsResult = remotePlaylistsResultWithCount("Playlist • 24 lagu")
        }
        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })

        val syncJob = launch { repo.syncFromYouTubeMusic() }
        yield()

        assertTrue(repo.addSongToPlaylist("PL_mine", sampleSong("v_new")))
        assertEquals(25, store.playlists.getValue("PL_mine").remoteSongCount)

        gate.complete(Unit)
        syncJob.join()

        assertEquals(
            "Stale sync must not overwrite the count incremented by the add",
            25,
            store.playlists.getValue("PL_mine").remoteSongCount,
        )
    }

    @Test
    fun addSongToPlaylist_failedAfterInterleavedSync_keepsServerCount() = runTest {
        val gate = CompletableDeferred<Unit>()
        val store = FakeLibraryStoreGateway().apply {
            playlists["PL_mine"] = PlaylistEntity(
                "PL_mine", "Lagu Saya", isRemoteYtm = true, remoteSongCount = 24,
            )
        }
        val remote = FakeLibraryRemoteGateway().apply {
            addSongHandler = { _, _ ->
                gate.await()
                false to null
            }
            remotePlaylistsResult = remotePlaylistsResultWithCount("Playlist • 24 lagu")
        }
        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })

        val addJob = async { repo.addSongToPlaylist("PL_mine", sampleSong("v_new")) }
        yield()
        assertEquals(25, store.playlists.getValue("PL_mine").remoteSongCount)

        // A sync starting during the remote add replaces the optimistic 25
        // with the server total of 24, which excludes the pending add.
        repo.syncFromYouTubeMusic()
        assertEquals(24, store.playlists.getValue("PL_mine").remoteSongCount)

        gate.complete(Unit)
        assertFalse(addJob.await())

        assertEquals(
            "Rollback must not decrement a count a sync already replaced",
            24,
            store.playlists.getValue("PL_mine").remoteSongCount,
        )
        assertTrue(store.crossRefs.isEmpty())
    }

    @Test
    fun removeSongFromPlaylist_afterInterleavedSync_doesNotDoubleDecrement() = runTest {
        val gate = CompletableDeferred<Unit>()
        val store = FakeLibraryStoreGateway().apply {
            playlists["PL_mine"] = PlaylistEntity(
                "PL_mine", "Lagu Saya", isRemoteYtm = true, remoteSongCount = 24,
            )
            crossRefs += PlaylistSongCrossRef("PL_mine", "s1", position = 0, setVideoId = "SET_1")
        }
        val remote = FakeLibraryRemoteGateway().apply {
            removeSongHandler = { _, _, _ ->
                gate.await()
                true
            }
            // Sync snapshot taken after the server applied the removal.
            remotePlaylistsResult = remotePlaylistsResultWithCount("Playlist • 23 lagu")
        }
        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })

        val removeJob = async {
            repo.removeSongFromPlaylist("PL_mine", sampleSong("s1").copy(setVideoId = "SET_1"))
        }
        yield()

        repo.syncFromYouTubeMusic()
        assertEquals(23, store.playlists.getValue("PL_mine").remoteSongCount)

        gate.complete(Unit)
        assertTrue(removeJob.await())

        assertEquals(
            "Removal must not decrement a count a sync already replaced",
            23,
            store.playlists.getValue("PL_mine").remoteSongCount,
        )
    }

    @Test
    fun addAndRemoveSong_withoutInterleavedSync_adjustRemoteCount() = runTest {
        val store = FakeLibraryStoreGateway().apply {
            playlists["PL_mine"] = PlaylistEntity(
                "PL_mine", "Lagu Saya", isRemoteYtm = true, remoteSongCount = 24,
            )
        }
        val remote = FakeLibraryRemoteGateway().apply { removeSongResult = true }
        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })

        assertTrue(repo.addSongToPlaylist("PL_mine", sampleSong("s1")))
        assertEquals(25, store.playlists.getValue("PL_mine").remoteSongCount)

        assertTrue(repo.removeSongFromPlaylist("PL_mine", sampleSong("s1")))
        assertEquals(24, store.playlists.getValue("PL_mine").remoteSongCount)

        remote.addSongHandler = { _, _ -> false to null }
        assertFalse(repo.addSongToPlaylist("PL_mine", sampleSong("s2")))
        assertEquals(
            "Failed add without an interleaved sync still rolls its increment back",
            24,
            store.playlists.getValue("PL_mine").remoteSongCount,
        )
    }

    @Test
    fun syncFromYouTubeMusic_reachedEndTrue_prunesStaleRemoteRowsWhileKeepingLocalPlaylists() = runTest {
        val store = FakeLibraryStoreGateway().apply {
            savedCollections["MPREb_stale"] = SavedCollectionEntity("MPREb_stale", BrowseType.ALBUM.name, "Stale Album")
            subscribedArtists["UC_stale"] = SubscribedArtistEntity("UC_stale", "Stale Artist")
            playlists["PL_stale_remote"] = PlaylistEntity("PL_stale_remote", "Stale Remote", isRemoteYtm = true)
            playlists["local_keep"] = PlaylistEntity("local_keep", "Local Mix", isRemoteYtm = false)
            songs["v_stale_liked"] = SongEntity.fromSong(sampleSong("v_stale_liked"), isLiked = true, likedAtMs = 1_000L)
        }
        val remote = FakeLibraryRemoteGateway().apply {
            likedSongsHandler = { Result.success(listOf(sampleSong("v_fresh")) to null) }
            savedAlbumsResult = Result.success(
                listOf(ShelfItem.Album("MPREb_fresh", "Fresh Album", null, null)) to true,
            )
            subscribedArtistsResult = Result.success(
                listOf(ShelfItem.Artist("UC_fresh", "Fresh Artist", null, null)) to true,
            )
            remotePlaylistsResult = Result.success(
                LibraryBrowseResult(
                    shelves = listOf(
                        HomeShelf(
                            title = "Playlists",
                            items = listOf(ShelfItem.Playlist("VLPL_fresh", "Fresh Remote", null, null)),
                        ),
                    ),
                    reachedEnd = true,
                ),
            )
        }

        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })
        repo.syncFromYouTubeMusic()

        assertFalse("Unliked song must be cleared when reachedEnd=true", store.songs["v_stale_liked"]!!.isLiked)
        assertTrue(store.songs["v_fresh"]!!.isLiked)
        assertEquals(setOf("MPREb_fresh"), store.savedCollections.keys)
        assertEquals(setOf("UC_fresh"), store.subscribedArtists.keys)
        assertEquals(setOf("PL_fresh", "local_keep"), store.playlists.keys)
    }

    @Test
    fun syncFromYouTubeMusic_emptyRemoteSectionsReachedEnd_doNotPruneLocalRows() = runTest {
        val store = FakeLibraryStoreGateway().apply {
            savedCollections["MPREb_keep"] = SavedCollectionEntity("MPREb_keep", BrowseType.ALBUM.name, "Keep Album")
            subscribedArtists["UC_keep"] = SubscribedArtistEntity("UC_keep", "Keep Artist")
            playlists["PL_keep_remote"] = PlaylistEntity("PL_keep_remote", "Keep Remote", isRemoteYtm = true)
            playlists["local_keep"] = PlaylistEntity("local_keep", "Local Mix", isRemoteYtm = false)
            songs["v_keep_liked"] = SongEntity.fromSong(sampleSong("v_keep_liked"), isLiked = true, likedAtMs = 1_000L)
        }
        // Every remote section returns empty with reachedEnd = true (fake defaults),
        // as a parser/session break would: nothing local may be pruned.
        val remote = FakeLibraryRemoteGateway()

        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })
        repo.syncFromYouTubeMusic()

        assertTrue("Empty remote liked songs must not clear local likes", store.songs["v_keep_liked"]!!.isLiked)
        assertTrue("Empty remote albums must not delete local album", "MPREb_keep" in store.savedCollections)
        assertTrue("Empty remote artists must not delete local artist", "UC_keep" in store.subscribedArtists)
        assertTrue("Empty remote playlists must not delete local remote playlist", "PL_keep_remote" in store.playlists)
        assertTrue("Local playlist must never be deleted", "local_keep" in store.playlists)
    }

    @Test
    fun syncFromYouTubeMusic_generationGuardAbortsStaleWriteAfterAccountClear() = runTest {
        val store = FakeLibraryStoreGateway()
        val syncStarted = CompletableDeferred<Unit>()
        val releaseNetwork = CompletableDeferred<Unit>()
        val remote = FakeLibraryRemoteGateway().apply {
            likedSongsHandler = {
                syncStarted.complete(Unit)
                releaseNetwork.await()
                Result.success(listOf(sampleSong("acct_a_song")) to null)
            }
            savedAlbumsResult = Result.success(
                listOf(ShelfItem.Album("MPREb_acct_a", "Account A Album", null, null)) to true,
            )
        }

        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })
        val staleSyncJob = async { repo.syncFromYouTubeMusic() }
        syncStarted.await()

        // User switches account / clears Account A while Account A's sync is suspended on network
        repo.clearSignedInAccountData()
        releaseNetwork.complete(Unit)
        staleSyncJob.await()

        assertTrue("Stale sync from Account A must NOT re-insert songs after account clear", store.songs.isEmpty())
        assertTrue("Stale sync from Account A must NOT re-insert albums after account clear", store.savedCollections.isEmpty())
    }

    @Test
    fun syncFromYouTubeMusic_preservesOptimisticLikeAndSubscriptionTogglesMadeInFlight() = runTest {
        val store = FakeLibraryStoreGateway().apply {
            songs["v_tap"] = SongEntity.fromSong(sampleSong("v_tap"), isLiked = false, likedAtMs = 0L)
        }
        val syncEntered = CompletableDeferred<Unit>()
        val releaseSync = CompletableDeferred<Unit>()
        val remote = FakeLibraryRemoteGateway().apply {
            likedSongsHandler = {
                syncEntered.complete(Unit)
                releaseSync.await()
                // Stale remote snapshot does NOT include v_tap yet (reachedEnd = true)
                Result.success(emptyList<Song>() to null)
            }
            savedAlbumsResult = Result.success(emptyList<ShelfItem.Album>() to true)
            subscribedArtistsResult = Result.success(emptyList<ShelfItem.Artist>() to true)
            remotePlaylistsResult = Result.success(LibraryBrowseResult(emptyList(), reachedEnd = true))
        }

        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })
        val syncJob = async { repo.syncFromYouTubeMusic() }
        syncEntered.await()

        // User taps Like on v_tap and subscribes to UC_tap while sync is in flight
        assertTrue(repo.toggleLike(sampleSong("v_tap")))
        assertTrue(repo.toggleArtistSubscribed("UC_tap", "Tapped Artist", null))

        releaseSync.complete(Unit)
        syncJob.await()

        assertTrue("In-flight optimistic like must NOT be wiped by older sync snapshot", store.songs["v_tap"]!!.isLiked)
        assertTrue("In-flight optimistic subscription must NOT be wiped by older sync snapshot", "UC_tap" in store.subscribedArtists)
    }

    @Test
    fun syncFromYouTubeMusic_rethrowsCancellationException() = runTest {
        val store = FakeLibraryStoreGateway()
        val remote = FakeLibraryRemoteGateway().apply {
            likedSongsHandler = { throw CancellationException("Cancelled sync") }
        }
        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })

        var cancelled = false
        try {
            repo.syncFromYouTubeMusic()
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue("syncFromYouTubeMusic must rethrow CancellationException", cancelled)
    }

    @Test
    fun toggleLikeAndDeletePlaylist_rollBackAtomicallyOnRemoteFailure() = runTest {
        val store = FakeLibraryStoreGateway().apply {
            songs["s1"] = SongEntity.fromSong(sampleSong("s1"), isLiked = false, likedAtMs = 0L).copy(isDisliked = true)
            playlists["PL_remote"] = PlaylistEntity("PL_remote", "Remote PL", isRemoteYtm = true)
            crossRefs += PlaylistSongCrossRef("PL_remote", "s1", position = 0)
        }
        val remote = FakeLibraryRemoteGateway().apply {
            setLikeResult = false
            deletePlaylistResult = false
        }
        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })

        assertFalse(repo.toggleLike(sampleSong("s1")))
        assertFalse(store.songs["s1"]!!.isLiked)
        assertTrue("Previous dislike flag must be restored on rollback", store.songs["s1"]!!.isDisliked)

        assertFalse(repo.deletePlaylist("PL_remote"))
        assertNotNull("Remote playlist must be restored on failed remote delete", store.playlists["PL_remote"])
        assertEquals(1, store.crossRefs.count { it.playlistId == "PL_remote" })
    }

    @Test
    fun createLocalOnlyPlaylist_alwaysCreatesLocalPlaylistEvenWhenSignedIn() = runTest {
        val store = FakeLibraryStoreGateway()
        val remote = FakeLibraryRemoteGateway().apply {
            createdPlaylistId = "PL_SHOULD_NOT_BE_USED"
        }
        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })

        val local = repo.createLocalOnlyPlaylist("Restored Mix")
        assertTrue(local.playlistId.startsWith("local_"))
        assertFalse(local.isRemoteYtm)
        assertEquals(0, remote.createPlaylistCalls)
    }

    @Test
    fun observeReplay_usesPeriodFilteredHistoryQueryForThisMonth() = runTest {
        val fixedNow = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 15, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val inMonthMs = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 5, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val prevMonthMs = Calendar.getInstance().apply {
            set(2026, Calendar.NOVEMBER, 10, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val s1 = sampleSong("track_1", "December Track")
        val store = FakeLibraryStoreGateway().apply {
            songs["track_1"] = SongEntity.fromSong(s1)
            history += PlayHistoryEntity(id = 1, videoId = "track_1", playedAtMs = inMonthMs, listenedDurationMs = 120_000L)
            history += PlayHistoryEntity(id = 2, videoId = "track_1", playedAtMs = prevMonthMs, listenedDurationMs = 120_000L)
            emitHistory()
        }
        val repo = LibraryRepository(
            store = store,
            remote = FakeLibraryRemoteGateway(),
            isSignedIn = { false },
            clockMs = { fixedNow },
        )

        val monthSummary = repo.observeReplay(ReplayPeriod.THIS_MONTH).first()
        assertTrue("THIS_MONTH replay must query observeHistorySince(sinceMs > 0)", store.lastHistorySinceMs > 0L)
        assertEquals(1, monthSummary.totalTracksPlayed)

        val allTimeSummary = repo.observeReplay(ReplayPeriod.ALL_TIME).first()
        assertEquals(2, allTimeSummary.totalTracksPlayed)
    }

    @Test
    fun syncFromYouTubeMusic_preservesConcurrentPlaylistCreateRenameAndDelete() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val store = FakeLibraryStoreGateway().apply {
            playlists["PL_RENAME"] = PlaylistEntity(
                playlistId = "PL_RENAME",
                title = "Old Name",
                isRemoteYtm = true,
                updatedAtMs = 1_000L,
            )
            playlists["PL_DELETE"] = PlaylistEntity(
                playlistId = "PL_DELETE",
                title = "To Delete",
                isRemoteYtm = true,
                updatedAtMs = 1_000L,
            )
        }
        val remote = FakeLibraryRemoteGateway().apply {
            createdPlaylistId = "PL_NEW"
            likedSongsHandler = {
                gate.await()
                Result.success(emptyList<Song>() to null)
            }
            // Stale remote snapshot taken BEFORE user created PL_NEW, renamed PL_RENAME, and deleted PL_DELETE
            remotePlaylistsResult = Result.success(
                LibraryBrowseResult(
                    shelves = listOf(
                        HomeShelf(
                            title = "Playlists",
                            items = listOf(
                                ShelfItem.Playlist("VLPL_RENAME", "Old Name", null, null, null),
                                ShelfItem.Playlist("VLPL_DELETE", "To Delete", null, null, null),
                            ),
                        ),
                    ),
                    reachedEnd = true,
                ),
            )
        }
        val repo = LibraryRepository(
            store = store,
            remote = remote,
            isSignedIn = { true },
            clockMs = { 5_000L },
        )

        val syncJob = launch { repo.syncFromYouTubeMusic() }
        yield()

        // Perform playlist mutations while syncFromYouTubeMusic() is in flight
        val created = repo.createPlaylistWithStatus("Brand New")
        assertEquals("PL_NEW", created.playlist.playlistId)
        assertTrue(repo.renamePlaylist("PL_RENAME", "Fresh Name"))
        assertTrue(repo.deletePlaylist("PL_DELETE"))

        gate.complete(Unit)
        syncJob.join()

        assertEquals("Newly created remote playlist must not be deleted by stale sync", "Brand New", store.playlists["PL_NEW"]?.title)
        assertEquals("Renamed playlist must not revert to old name", "Fresh Name", store.playlists["PL_RENAME"]?.title)
        assertNull("Deleted playlist must not be resurrected by stale sync", store.playlists["PL_DELETE"])
    }

    @Test
    fun addSongToPlaylist_rollbackAfterConcurrentPlaylistDeletionDoesNotResurrectOrThrowFk() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val store = FakeLibraryStoreGateway().apply {
            playlists["PL_1"] = PlaylistEntity(
                playlistId = "PL_1",
                title = "Original",
                isRemoteYtm = true,
                updatedAtMs = 1_000L,
            )
        }
        val remote = FakeLibraryRemoteGateway().apply {
            addSongHandler = { _, _ ->
                gate.await()
                false to null
            }
        }
        val repo = LibraryRepository(
            store = store,
            remote = remote,
            isSignedIn = { true },
            clockMs = { 2_000L },
        )

        val addJob = async {
            repo.addSongToPlaylist("PL_1", sampleSong("v_track", "Track"))
        }
        yield()

        // Delete playlist while addSongToPlaylist network call is in flight
        assertTrue(repo.deletePlaylist("PL_1"))
        gate.complete(Unit)

        assertFalse(addJob.await())
        assertNull("Failed addSong rollback must NOT resurrect concurrently deleted playlist", store.playlists["PL_1"])
        assertTrue("No orphan cross-ref may be inserted into deleted playlist", store.crossRefs.isEmpty())
    }

    @Test
    fun removeSongFromPlaylist_localPlaylist_removesOnlyThatCrossRefWithoutRemoteCall() = runTest {
        val store = FakeLibraryStoreGateway().apply {
            playlists["local_1"] = PlaylistEntity("local_1", "Local Mix", isRemoteYtm = false)
            crossRefs += PlaylistSongCrossRef("local_1", "s1", position = 0, setVideoId = "SET_1")
            crossRefs += PlaylistSongCrossRef("local_1", "s2", position = 1)
        }
        val remote = FakeLibraryRemoteGateway()
        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })

        assertTrue(repo.removeSongFromPlaylist("local_1", sampleSong("s1")))
        assertEquals(listOf("s2"), store.crossRefs.map { it.videoId })
        assertTrue("Local removal must not call remote", remote.removeSongCalls.isEmpty())

        // Removing a song that is not in the playlist (or an unknown playlist) reports failure.
        assertFalse(repo.removeSongFromPlaylist("local_1", sampleSong("s1")))
        assertFalse(repo.removeSongFromPlaylist("local_missing", sampleSong("s2")))
        assertEquals(listOf("s2"), store.crossRefs.map { it.videoId })
    }

    @Test
    fun removeSongFromPlaylist_remoteDuplicate_removesClickedInstanceNotStoredOne() = runTest {
        // Regression: the remote playlist contains s1 twice. The stored
        // cross-ref describes instance A (SET_A); the user clicks instance B
        // (SET_B). The remote call must carry SET_B, and instance A's
        // cross-ref must stay mirrored because A is still in the playlist.
        // The old code preferred the stored id, so it removed A remotely
        // while reporting success for B.
        val refA = PlaylistSongCrossRef("PL_remote", "s1", position = 3, setVideoId = "SET_A")
        val store = FakeLibraryStoreGateway().apply {
            playlists["PL_remote"] = PlaylistEntity("PL_remote", "Remote PL", isRemoteYtm = true)
            crossRefs += refA
        }
        val remote = FakeLibraryRemoteGateway().apply { removeSongResult = true }
        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })

        assertTrue(
            repo.removeSongFromPlaylist(
                "VLPL_remote",
                sampleSong("s1").copy(setVideoId = "SET_B"),
            ),
        )
        assertEquals(
            "Remote removal must target the clicked instance B, not stored instance A",
            listOf(Triple("PL_remote", "s1", "SET_B")),
            remote.removeSongCalls,
        )
        assertEquals(
            "Instance A is still in the playlist, so its cross-ref must remain",
            listOf(refA),
            store.crossRefs,
        )

        // Removing instance A afterwards targets SET_A and drops the cross-ref.
        assertTrue(
            repo.removeSongFromPlaylist(
                "VLPL_remote",
                sampleSong("s1").copy(setVideoId = "SET_A"),
            ),
        )
        assertEquals(
            listOf(
                Triple("PL_remote", "s1", "SET_B"),
                Triple("PL_remote", "s1", "SET_A"),
            ),
            remote.removeSongCalls,
        )
        assertTrue(store.crossRefs.isEmpty())
    }

    @Test
    fun removeSongFromPlaylist_remotePlaylistClickedRowWithoutSetVideoId_fallsBackToStored() = runTest {
        // Rows that carry no setVideoId (e.g. local detail rows) still remove
        // the stored instance, and the VL prefix is normalized.
        val store = FakeLibraryStoreGateway().apply {
            playlists["PL_remote"] = PlaylistEntity("PL_remote", "Remote PL", isRemoteYtm = true)
            crossRefs += PlaylistSongCrossRef("PL_remote", "s1", position = 3, setVideoId = "SET_STORED")
        }
        val remote = FakeLibraryRemoteGateway().apply { removeSongResult = true }
        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })

        assertTrue(repo.removeSongFromPlaylist("VLPL_remote", sampleSong("s1")))
        assertTrue(store.crossRefs.isEmpty())
        assertEquals(
            listOf(Triple("PL_remote", "s1", "SET_STORED")),
            remote.removeSongCalls,
        )
    }

    @Test
    fun removeSongFromPlaylist_twoSequentialRemoteFailures_bothCrossRefsRestored() = runTest {
        // Regression: two removals in a row while offline. Both remote calls
        // fail, so both cross-refs must be restored. The old rollback was
        // keyed to the playlist's latest mutation generation, so the second
        // removal cancelled the first one's rollback and s1 vanished from
        // the local mirror while still existing on YouTube Music.
        val ref1 = PlaylistSongCrossRef("PL_remote", "s1", position = 0, setVideoId = "SET_1")
        val ref2 = PlaylistSongCrossRef("PL_remote", "s2", position = 1, setVideoId = "SET_2")
        val gate = CompletableDeferred<Unit>()
        val store = FakeLibraryStoreGateway().apply {
            playlists["PL_remote"] = PlaylistEntity("PL_remote", "Remote PL", isRemoteYtm = true)
            crossRefs += ref1
            crossRefs += ref2
        }
        val remote = FakeLibraryRemoteGateway().apply {
            removeSongHandler = { _, _, _ ->
                gate.await()
                false
            }
        }
        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })

        val first = async {
            repo.removeSongFromPlaylist("PL_remote", sampleSong("s1").copy(setVideoId = "SET_1"))
        }
        yield()
        val second = async {
            repo.removeSongFromPlaylist("PL_remote", sampleSong("s2").copy(setVideoId = "SET_2"))
        }
        yield()

        assertEquals(2, remote.removeSongCalls.size)
        assertTrue("Both cross-refs are optimistically deleted", store.crossRefs.isEmpty())

        gate.complete(Unit)
        assertFalse(first.await())
        assertFalse(second.await())

        assertEquals(
            "Both failed removals must roll back, not only the last one",
            setOf(ref1, ref2),
            store.crossRefs.toSet(),
        )
    }

    @Test
    fun removeSongFromPlaylist_sameEntryAlreadyInFlight_secondCallRejectedWithoutRemoteCall() = runTest {
        val gate = CompletableDeferred<Unit>()
        val store = FakeLibraryStoreGateway().apply {
            playlists["PL_remote"] = PlaylistEntity("PL_remote", "Remote PL", isRemoteYtm = true)
            crossRefs += PlaylistSongCrossRef("PL_remote", "s1", position = 0, setVideoId = "SET_1")
        }
        val remote = FakeLibraryRemoteGateway().apply {
            removeSongHandler = { _, _, _ ->
                gate.await()
                true
            }
        }
        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })
        val song = sampleSong("s1").copy(setVideoId = "SET_1")

        val first = async { repo.removeSongFromPlaylist("PL_remote", song) }
        yield()

        assertFalse(
            "Duplicate removal of the same entry must be rejected while in flight",
            repo.removeSongFromPlaylist("PL_remote", song),
        )
        assertEquals("Only one remote call may be issued", 1, remote.removeSongCalls.size)

        gate.complete(Unit)
        assertTrue(first.await())
        assertTrue(store.crossRefs.isEmpty())
    }

    @Test
    fun removeSongFromPlaylist_likedSongsAndUnknownPlaylist_rejectedWithoutRemoteCall() = runTest {
        // Repository-level ownership guard: Liked Songs (LM/LL, local liked)
        // is unliking, not playlist editing, and a playlist that is not
        // mirrored locally (e.g. another user's) must never reach remote.
        val store = FakeLibraryStoreGateway().apply {
            playlists["LM"] = PlaylistEntity("LM", "Liked Music", isRemoteYtm = true)
            crossRefs += PlaylistSongCrossRef("LM", "s1", position = 0, setVideoId = "SET_1")
        }
        val remote = FakeLibraryRemoteGateway().apply { removeSongResult = true }
        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })

        assertFalse(repo.removeSongFromPlaylist("VLLM", sampleSong("s1").copy(setVideoId = "SET_1")))
        assertFalse(repo.removeSongFromPlaylist("VLLL", sampleSong("s1")))
        assertFalse(repo.removeSongFromPlaylist("local_liked_songs", sampleSong("s1")))
        assertFalse(repo.removeSongFromPlaylist("VLPL_someone_elses", sampleSong("s1")))

        assertEquals(1, store.crossRefs.size)
        assertTrue("Rejected removals must not call remote", remote.removeSongCalls.isEmpty())
    }

    @Test
    fun removeSongFromPlaylist_remotePlaylistWithoutLocalCrossRef_usesDetailSetVideoId() = runTest {
        // Remote playlists only mirror metadata locally; tracks added outside Musica have no
        // local cross-ref, so removal must still reach YTM with the detail page's setVideoId.
        val store = FakeLibraryStoreGateway().apply {
            playlists["PL_remote"] = PlaylistEntity("PL_remote", "Remote PL", isRemoteYtm = true)
        }
        val remote = FakeLibraryRemoteGateway().apply { removeSongResult = true }
        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })

        assertTrue(
            repo.removeSongFromPlaylist(
                "VLPL_remote",
                sampleSong("s9").copy(setVideoId = "SET_FROM_DETAIL"),
            ),
        )
        assertEquals(
            listOf(Triple("PL_remote", "s9", "SET_FROM_DETAIL")),
            remote.removeSongCalls,
        )
    }

    @Test
    fun removeSongFromPlaylist_remoteFailure_restoresExactPositionAndSetVideoId() = runTest {
        val originalRef = PlaylistSongCrossRef("PL_remote", "s1", position = 3, setVideoId = "SET_STORED")
        val store = FakeLibraryStoreGateway().apply {
            playlists["PL_remote"] = PlaylistEntity("PL_remote", "Remote PL", isRemoteYtm = true)
            crossRefs += PlaylistSongCrossRef("PL_remote", "s0", position = 0)
            crossRefs += originalRef
            crossRefs += PlaylistSongCrossRef("PL_remote", "s2", position = 4)
        }
        val remote = FakeLibraryRemoteGateway().apply { removeSongResult = false }
        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })

        assertFalse(repo.removeSongFromPlaylist("VLPL_remote", sampleSong("s1")))

        assertEquals(
            "Failed remote removal must restore the exact cross-ref",
            originalRef,
            store.crossRefs.firstOrNull { it.videoId == "s1" },
        )
        assertEquals(3, store.crossRefs.size)
    }

    @Test
    fun removeSongFromPlaylist_accountSwitchMidFlight_doesNotRollBackIntoNewAccount() = runTest {
        val gate = CompletableDeferred<Unit>()
        val store = FakeLibraryStoreGateway().apply {
            playlists["PL_remote"] = PlaylistEntity("PL_remote", "Remote PL", isRemoteYtm = true)
            crossRefs += PlaylistSongCrossRef("PL_remote", "s1", position = 0, setVideoId = "SET_1")
        }
        val remote = FakeLibraryRemoteGateway().apply {
            removeSongHandler = { _, _, _ ->
                gate.await()
                false
            }
        }
        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })

        val removeJob = async { repo.removeSongFromPlaylist("PL_remote", sampleSong("s1")) }
        yield()

        // Sign out / switch account while the remote removal is in flight; this wipes the
        // remote playlist locally, and the failed removal must not resurrect its cross-ref.
        repo.clearSignedInAccountData()
        gate.complete(Unit)

        assertFalse(removeJob.await())
        assertNull(store.playlists["PL_remote"])
        assertTrue("Rollback must not write into the new account", store.crossRefs.isEmpty())
    }

    @Test
    fun removeSongFromPlaylist_remoteFailureAfterReAdd_keepsNewerCrossRef() = runTest {
        val gate = CompletableDeferred<Unit>()
        val store = FakeLibraryStoreGateway().apply {
            playlists["PL_remote"] = PlaylistEntity("PL_remote", "Remote PL", isRemoteYtm = true)
            crossRefs += PlaylistSongCrossRef("PL_remote", "s1", position = 0, setVideoId = "SET_OLD")
        }
        val remote = FakeLibraryRemoteGateway().apply {
            removeSongHandler = { _, _, _ ->
                gate.await()
                false
            }
        }
        val repo = LibraryRepository(store = store, remote = remote, isSignedIn = { true })

        val removeJob = async { repo.removeSongFromPlaylist("PL_remote", sampleSong("s1")) }
        yield()

        // Song re-added while removal is in flight: its newer cross-ref wins over the rollback.
        val newerRef = PlaylistSongCrossRef("PL_remote", "s1", position = 5, setVideoId = "SET_NEW")
        store.addSongToPlaylist(newerRef)
        gate.complete(Unit)

        assertFalse(removeJob.await())
        assertEquals(listOf(newerRef), store.crossRefs)
    }

    @Test
    fun createPlaylistWithStatus_accountSwitchMidFlightDoesNotInsertAccountAPlaylistIntoAccountB() = runTest {
        val gate = CompletableDeferred<Unit>()
        val store = FakeLibraryStoreGateway()
        val remote = FakeLibraryRemoteGateway().apply {
            createPlaylistHandler = { _, _ ->
                gate.await()
                "PL_ACCOUNT_A"
            }
        }
        val repo = LibraryRepository(
            store = store,
            remote = remote,
            isSignedIn = { true },
            clockMs = { 3_000L },
        )

        val createJob = async { repo.createPlaylistWithStatus("Account A List") }
        yield()

        // Sign out / switch account while remote createPlaylist is in flight
        repo.clearSignedInAccountData()
        gate.complete(Unit)
        createJob.await()

        assertNull(
            "In-flight remote createPlaylist from Account A must not be written after account switch",
            store.playlists["PL_ACCOUNT_A"],
        )
    }
}

private class FakeLibraryStoreGateway : LibraryStoreGateway {
    val songs = linkedMapOf<String, SongEntity>()
    val playlists = linkedMapOf<String, PlaylistEntity>()
    val crossRefs = mutableListOf<PlaylistSongCrossRef>()
    val subscribedArtists = linkedMapOf<String, SubscribedArtistEntity>()
    val savedCollections = linkedMapOf<String, SavedCollectionEntity>()
    val history = mutableListOf<PlayHistoryEntity>()
    val searchHistory = linkedMapOf<String, SearchHistoryEntity>()
    var lastHistorySinceMs: Long = -1L

    private val historyFlow = MutableStateFlow<List<PlayHistoryWithSong>>(emptyList())

    fun emitHistory() {
        historyFlow.value = history
            .sortedByDescending { it.playedAtMs }
            .map { PlayHistoryWithSong(it, songs[it.videoId]) }
    }

    override suspend fun <T> withTransaction(block: suspend () -> T): T = block()

    override fun observeLikedSongs(): Flow<List<SongEntity>> = MutableStateFlow(songs.values.filter { it.isLiked })
    override fun observeLikedIds(): Flow<List<String>> = MutableStateFlow(songs.values.filter { it.isLiked }.map { it.videoId })
    override fun observeDislikedIds(): Flow<List<String>> = MutableStateFlow(songs.values.filter { it.isDisliked }.map { it.videoId })
    override fun observePlaylistsWithCounts(): Flow<List<PlaylistWithCount>> = MutableStateFlow(emptyList())
    override fun observeRecentHistory(limit: Int): Flow<List<PlayHistoryWithSong>> = historyFlow.map { it.take(limit) }
    override fun observeAllHistory(): Flow<List<PlayHistoryWithSong>> = historyFlow
    override fun observeHistorySince(sinceMs: Long): Flow<List<PlayHistoryWithSong>> {
        lastHistorySinceMs = sinceMs
        return historyFlow.map { rows -> rows.filter { it.history.playedAtMs >= sinceMs } }
    }
    override fun observeRecentSearchEntities(): Flow<List<SearchHistoryEntity>> = MutableStateFlow(searchHistory.values.toList())
    override fun observeSubscribedArtistIds(): Flow<List<String>> = MutableStateFlow(subscribedArtists.keys.toList())
    override fun observeSubscribedArtists(): Flow<List<SubscribedArtistEntity>> = MutableStateFlow(subscribedArtists.values.toList())
    override fun observeSavedCollectionIds(): Flow<List<String>> = MutableStateFlow(savedCollections.keys.toList())
    override fun observeSavedCollections(): Flow<List<SavedCollectionEntity>> = MutableStateFlow(savedCollections.values.toList())

    override suspend fun insertSongIgnore(song: SongEntity): Long {
        if (songs.containsKey(song.videoId)) return -1L
        songs[song.videoId] = song
        return 1L
    }

    override suspend fun updateSongMetadata(
        videoId: String,
        title: String,
        artistsJson: String,
        albumName: String?,
        albumBrowseId: String?,
        durationMs: Long,
        thumbnailUrl: String?,
        isExplicit: Boolean,
    ) {
        val cur = songs[videoId] ?: return
        songs[videoId] = cur.copy(
            title = title,
            artistsJson = artistsJson,
            albumName = albumName ?: cur.albumName,
            albumBrowseId = albumBrowseId ?: cur.albumBrowseId,
            durationMs = if (durationMs > 0L) durationMs else cur.durationMs,
            thumbnailUrl = thumbnailUrl ?: cur.thumbnailUrl,
            isExplicit = isExplicit,
        )
    }

    override suspend fun getSongById(videoId: String): SongEntity? = songs[videoId]
    override suspend fun getAllSongs(): List<SongEntity> = songs.values.toList()
    override suspend fun setSongLiked(videoId: String, liked: Boolean, likedAtMs: Long) {
        val cur = songs[videoId] ?: return
        songs[videoId] = cur.copy(
            isLiked = liked,
            likedAtMs = likedAtMs,
            isDisliked = if (liked) false else cur.isDisliked,
        )
    }
    override suspend fun setSongDisliked(videoId: String, disliked: Boolean) {
        val cur = songs[videoId] ?: return
        songs[videoId] = cur.copy(
            isDisliked = disliked,
            isLiked = if (disliked) false else cur.isLiked,
            likedAtMs = if (disliked) 0L else cur.likedAtMs,
        )
    }
    override suspend fun clearAllSongPreferenceFlags() {
        songs.replaceAll { _, v -> v.copy(isLiked = false, likedAtMs = 0L, isDisliked = false) }
    }

    override suspend fun getPlaylist(playlistId: String): PlaylistEntity? = playlists[playlistId]
    override suspend fun getAllPlaylists(): List<PlaylistEntity> = playlists.values.toList()
    override suspend fun upsertPlaylist(playlist: PlaylistEntity) { playlists[playlist.playlistId] = playlist }
    override suspend fun deletePlaylist(playlistId: String) {
        playlists.remove(playlistId)
        crossRefs.removeAll { it.playlistId == playlistId }
    }
    override suspend fun deleteRemoteYtmPlaylists() {
        val remoteIds = playlists.values.filter { it.isRemoteYtm }.map { it.playlistId }
        remoteIds.forEach { deletePlaylist(it) }
    }
    override suspend fun setPlaylistPinned(playlistId: String, pinned: Boolean, pinnedAtMs: Long) {
        playlists[playlistId]?.let { playlists[playlistId] = it.copy(isPinned = pinned, pinnedAtMs = pinnedAtMs) }
    }
    override suspend fun renamePlaylist(playlistId: String, title: String, description: String, updatedAtMs: Long) {
        playlists[playlistId]?.let {
            playlists[playlistId] = it.copy(title = title, description = description, updatedAtMs = updatedAtMs)
        }
    }
    override suspend fun addSongToPlaylist(ref: PlaylistSongCrossRef) {
        crossRefs.removeAll { it.playlistId == ref.playlistId && it.videoId == ref.videoId }
        crossRefs.add(ref)
    }
    override suspend fun removeSongFromPlaylist(playlistId: String, videoId: String) {
        crossRefs.removeAll { it.playlistId == playlistId && it.videoId == videoId }
    }
    override suspend fun nextPlaylistPosition(playlistId: String): Int =
        (crossRefs.filter { it.playlistId == playlistId }.maxOfOrNull { it.position } ?: -1) + 1
    override suspend fun getSongsInPlaylist(playlistId: String): List<SongEntity> =
        crossRefs.filter { it.playlistId == playlistId }.sortedBy { it.position }.mapNotNull { songs[it.videoId] }
    override suspend fun getCrossRefsForPlaylist(playlistId: String): List<PlaylistSongCrossRef> =
        crossRefs.filter { it.playlistId == playlistId }.sortedBy { it.position }
    override suspend fun getCrossRef(playlistId: String, videoId: String): PlaylistSongCrossRef? =
        crossRefs.firstOrNull { it.playlistId == playlistId && it.videoId == videoId }

    override suspend fun getSubscribedArtist(browseId: String): SubscribedArtistEntity? = subscribedArtists[browseId]
    override suspend fun getAllSubscribedArtists(): List<SubscribedArtistEntity> = subscribedArtists.values.toList()
    override suspend fun upsertSubscribedArtist(artist: SubscribedArtistEntity) { subscribedArtists[artist.browseId] = artist }
    override suspend fun deleteSubscribedArtist(browseId: String) { subscribedArtists.remove(browseId) }
    override suspend fun clearSubscribedArtists() { subscribedArtists.clear() }

    override suspend fun getSavedCollection(browseId: String): SavedCollectionEntity? = savedCollections[browseId]
    override suspend fun getAllSavedCollections(): List<SavedCollectionEntity> = savedCollections.values.toList()
    override suspend fun upsertSavedCollection(collection: SavedCollectionEntity) { savedCollections[collection.browseId] = collection }
    override suspend fun deleteSavedCollection(browseId: String) { savedCollections.remove(browseId) }
    override suspend fun clearSavedCollections() { savedCollections.clear() }

    override suspend fun insertHistory(entry: PlayHistoryEntity): Long {
        val id = (history.maxOfOrNull { it.id } ?: 0L) + 1L
        history += entry.copy(id = id)
        emitHistory()
        return id
    }
    override suspend fun updateHistoryDuration(id: Long, listenedDurationMs: Long) {
        val idx = history.indexOfFirst { it.id == id }
        if (idx >= 0) history[idx] = history[idx].copy(listenedDurationMs = listenedDurationMs)
    }
    override suspend fun updateHistorySession(id: Long, playedAtMs: Long, listenedDurationMs: Long) {
        val idx = history.indexOfFirst { it.id == id }
        if (idx >= 0) history[idx] = history[idx].copy(playedAtMs = playedAtMs, listenedDurationMs = listenedDurationMs)
    }
    override suspend fun getLatestHistoryEntry(): PlayHistoryEntity? = history.maxByOrNull { it.playedAtMs }
    override suspend fun clearHistory() { history.clear(); emitHistory() }

    override suspend fun upsertSearchHistory(entry: SearchHistoryEntity) { searchHistory[entry.id] = entry }
    override suspend fun pruneSearchHistory(maxEntries: Int) {
        val keep = searchHistory.values.sortedByDescending { it.searchedAtMs }.take(maxEntries).map { it.id }.toSet()
        searchHistory.keys.retainAll(keep)
    }
    override suspend fun deleteSearchHistoryById(id: String) { searchHistory.remove(id) }
    override suspend fun clearSearchHistory() { searchHistory.clear() }
}

private class FakeLibraryRemoteGateway : LibraryRemoteGateway {
    var setSubscribedResult: Boolean = true
    var ratePlaylistResult: Boolean = true
    var setLikeResult: Boolean = true
    var renamePlaylistResult: Boolean = true
    var removeSongResult: Boolean = true
    var deletePlaylistResult: Boolean = true
    var createdPlaylistId: String? = "PL_CREATED"
    var createPlaylistHandler: (suspend (String, String) -> String?)? = null
    var createPlaylistCalls: Int = 0
    var likedSongsHandler: suspend (String?) -> Result<Pair<List<Song>, String?>> = { Result.success(emptyList<Song>() to null) }
    var savedAlbumsResult: Result<Pair<List<ShelfItem.Album>, Boolean>> = Result.success(emptyList<ShelfItem.Album>() to true)
    var subscribedArtistsResult: Result<Pair<List<ShelfItem.Artist>, Boolean>> = Result.success(emptyList<ShelfItem.Artist>() to true)
    var remotePlaylistsResult: Result<LibraryBrowseResult> = Result.success(LibraryBrowseResult(emptyList(), reachedEnd = true))

    override suspend fun setSubscribed(browseId: String, subscribe: Boolean): Boolean = setSubscribedResult
    override suspend fun loadDetail(browseId: String): Result<DetailPage> = Result.failure(UnsupportedOperationException())
    override suspend fun ratePlaylist(playlistId: String, like: Boolean): Boolean = ratePlaylistResult
    override suspend fun setLike(videoId: String, status: LikeStatus): Boolean = setLikeResult
    override fun invalidateDetail(browseId: String) = Unit
    override suspend fun renameRemotePlaylist(playlistId: String, title: String, description: String): Boolean = renamePlaylistResult
    var removeSongHandler: (suspend (String, String, String?) -> Boolean)? = null
    val removeSongCalls = mutableListOf<Triple<String, String, String?>>()
    override suspend fun removeSongFromRemotePlaylist(playlistId: String, videoId: String, setVideoId: String?): Boolean {
        removeSongCalls += Triple(playlistId, videoId, setVideoId)
        return removeSongHandler?.invoke(playlistId, videoId, setVideoId) ?: removeSongResult
    }
    override suspend fun loadLikedSongs(continuation: String?): Result<Pair<List<Song>, String?>> = likedSongsHandler(continuation)
    override suspend fun loadRemoteSavedAlbumsResult(): Result<Pair<List<ShelfItem.Album>, Boolean>> = savedAlbumsResult
    override suspend fun loadRemoteSubscribedArtistsResult(): Result<Pair<List<ShelfItem.Artist>, Boolean>> = subscribedArtistsResult
    override suspend fun loadRemoteLibraryResult(browseId: String): Result<LibraryBrowseResult> = remotePlaylistsResult
    override suspend fun createRemotePlaylist(title: String, description: String): String? {
        createPlaylistCalls++
        return createPlaylistHandler?.invoke(title, description) ?: createdPlaylistId
    }
    override suspend fun deleteRemotePlaylist(playlistId: String): Boolean = deletePlaylistResult
    var addSongHandler: suspend (String, String) -> Pair<Boolean, String?> = { _, _ -> true to "SET_1" }
    override suspend fun addSongToRemotePlaylistWithSetVideoId(playlistId: String, videoId: String): Pair<Boolean, String?> =
        addSongHandler(playlistId, videoId)
}
