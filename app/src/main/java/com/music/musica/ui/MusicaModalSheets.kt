package com.music.musica.ui

import android.content.Intent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueuePlayNext
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.musica.R
import com.music.musica.core.model.BrowseType
import com.music.musica.core.model.Song
import com.music.musica.core.model.UiState
import com.music.musica.core.model.formatDuration
import com.music.musica.core.settings.UserSettings
import com.music.musica.data.backup.BackupImportMode
import com.music.musica.data.backup.ParsedBackup
import com.music.musica.data.lyrics.LyricsProviderStatus
import com.music.musica.data.update.UpdateDownloadState
import com.music.musica.data.update.UpdateInfo
import com.music.musica.playback.AudioOutputSnapshot
import com.music.musica.playback.PlayerUiState
import com.music.musica.ui.components.BrowseActionsSheet
import com.music.musica.ui.components.GlassDialogButton
import com.music.musica.ui.components.HeldContextMenuOverlay
import com.music.musica.ui.components.HeldMenuActionRow
import com.music.musica.ui.components.HeldMenuDivider
import com.music.musica.ui.components.HeldMenuTarget
import com.music.musica.ui.components.LiquidGlassDialog
import com.music.musica.ui.components.LiquidGlassMenuRow
import com.music.musica.ui.components.LiquidGlassPopoverMenu
import com.music.musica.ui.components.SongActionsSheet
import com.music.musica.ui.components.UpdateAvailableDialog
import com.music.musica.ui.components.glassContentColor
import com.music.musica.ui.icons.MusicaIcons
import com.music.musica.ui.navigation.AppRoute
import com.music.musica.ui.player.AudioOutputSheet
import com.music.musica.ui.player.LyricsOffsetSheet
import com.music.musica.ui.player.LyricsProviderSheet
import com.music.musica.ui.player.LyricsShareSheet
import com.music.musica.ui.player.PlaybackSpeedSheet
import com.music.musica.ui.player.SleepTimerSheet
import com.music.musica.ui.player.StatsForNerdsDialog
import com.music.musica.ui.screens.CreatePlaylistDialog
import com.music.musica.ui.screens.PlaylistPickerSheet
import com.music.musica.ui.screens.SettingsModalOverlay
import com.music.musica.ui.screens.TrackSortOrder
import dev.chrisbanes.haze.HazeState
import kotlin.math.abs

/**
 * In-hierarchy Liquid Glass modal sheets, dialogs, and popovers rendered inside the root Box so
 * live Haze refracts the underlying page or NowPlaying album art.
 */
@Composable
internal fun MusicaModalSheetsHost(
    vm: MainViewModel,
    overlay: MusicaOverlayState,
    playerState: PlayerUiState,
    settings: UserSettings,
    likedIds: Set<String>,
    dislikedIds: Set<String>,
    subscribedArtistIds: Set<String>,
    savedCollectionIds: Set<String>,
    downloadedIds: Set<String>,
    availableUpdate: UpdateInfo?,
    updateDownloadState: UpdateDownloadState,
    showUpdateDialog: Boolean,
    audioOutputSnapshot: AudioOutputSnapshot,
    activeOverlayHazeState: HazeState?,
    onCollapseNowPlaying: () -> Unit,
    onRequestNotificationsOnce: () -> Unit,
    onPlayNextWithToast: (Song) -> Unit,
    onAddToQueueWithToast: (Song) -> Unit,
    onShareSong: (Song) -> Unit,
    onExecuteBackupImport: (ParsedBackup, BackupImportMode) -> Unit,
    onShowSnackbar: (String, String?, (() -> Unit)?) -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val navigator = vm.navigator

    overlay.actionMenuSong?.let { song ->
        val lyricsStateForBadge by vm.lyricsState.collectAsStateWithLifecycle()
        val lyricsOffsetMs = (lyricsStateForBadge as? UiState.Success)?.data?.offsetMs ?: 0L
        val sleepBadge = when {
            playerState.sleepAfterTrack -> stringResource(R.string.player_sleep_end_of_track_short)
            (playerState.sleepTimerRemainingMs ?: 0L) > 0L -> formatDuration(playerState.sleepTimerRemainingMs ?: 0L)
            else -> null
        }
        val speedBadge = if (abs(playerState.playbackSpeed - 1.0f) > 0.01f) {
            "${"%.2f".format(playerState.playbackSpeed).trimEnd('0').trimEnd('.', ',')}×"
        } else null
        val offsetBadge = if (lyricsOffsetMs != 0L) {
            val sign = if (lyricsOffsetMs > 0L) "+" else ""
            "$sign${"%.1f".format(lyricsOffsetMs / 1000f)}s"
        } else null

        SongActionsSheet(
            song = song,
            isLiked = song.videoId in likedIds,
            isDisliked = song.videoId in dislikedIds,
            isDownloaded = song.videoId in downloadedIds,
            hazeState = activeOverlayHazeState,
            isNowPlayingContext = overlay.actionMenuFromPlayer,
            sleepTimerBadge = sleepBadge,
            playbackSpeedBadge = speedBadge,
            lyricsOffsetBadge = offsetBadge,
            onDismiss = overlay::dismissSongActions,
            onPlayNext = { onPlayNextWithToast(song) },
            onAddToQueue = { onAddToQueueWithToast(song) },
            onStartRadio = {
                vm.startRadio(song)
                onShowSnackbar(resources.getString(R.string.toast_radio_started), null, null)
            },
            onToggleLike = { vm.toggleLike(song) },
            onToggleDislike = { vm.toggleDislike(song) },
            onAddToPlaylist = { overlay.playlistPickerSong = song },
            onRemoveFromPlaylist = overlay.actionMenuPlaylistContext?.let { playlistContext ->
                { vm.removeSongFromPlaylist(playlistContext.playlistId, song) }
            },
            onToggleDownload = {
                if (song.videoId !in downloadedIds) {
                    onRequestNotificationsOnce()
                }
                vm.toggleDownload(song)
                if (song.videoId !in downloadedIds) {
                    onShowSnackbar(resources.getString(R.string.toast_download_started), null, null)
                }
            },
            onGoToArtist = song.primaryArtistId?.let { artistId ->
                {
                    onCollapseNowPlaying()
                    vm.openDetail(artistId)
                }
            },
            onGoToAlbum = song.album?.browseId?.let { albumId ->
                {
                    onCollapseNowPlaying()
                    vm.openDetail(albumId)
                }
            },
            onShare = { onShareSong(song) },
            onShowStats = if (overlay.actionMenuFromPlayer || song.videoId == playerState.currentSong?.videoId) {
                { overlay.showStatsDialog = true }
            } else null,
            onOpenSleepTimer = if (overlay.actionMenuFromPlayer) ({ overlay.showSleepSheet = true }) else null,
            onOpenPlaybackSpeed = if (overlay.actionMenuFromPlayer) ({ overlay.showSpeedSheet = true }) else null,
            onOpenEqualizer = if (overlay.actionMenuFromPlayer) {
                {
                    onCollapseNowPlaying()
                    navigator.push(AppRoute.Equalizer)
                }
            } else null,
            onOpenLyricsOffset = if (
                overlay.actionMenuFromPlayer &&
                (lyricsStateForBadge as? UiState.Success)?.data?.isSynced == true
            ) ({ overlay.showLyricsOffsetSheet = true }) else null,
        )
    }

    overlay.browseActionTarget?.let { target ->
        val isSavedOrSubscribed = when (target.type) {
            BrowseType.ARTIST -> target.browseId in subscribedArtistIds
            else -> target.browseId in savedCollectionIds
        }
        BrowseActionsSheet(
            target = target,
            isSavedOrSubscribed = isSavedOrSubscribed,
            hazeState = activeOverlayHazeState,
            onDismiss = { overlay.browseActionTarget = null },
            onPlay = {
                vm.playBrowseTarget(target, shuffled = false) { ok ->
                    if (!ok) {
                        onShowSnackbar(resources.getString(R.string.toast_no_tracks_found), null, null)
                    }
                }
            },
            onShuffle = {
                vm.playBrowseTarget(target, shuffled = true) { ok ->
                    if (!ok) {
                        onShowSnackbar(resources.getString(R.string.toast_no_tracks_found), null, null)
                    }
                }
            },
            onPlayNext = {
                vm.queueBrowseTarget(target, playNext = true) { ok ->
                    val msg = if (ok) R.string.toast_added_play_next else R.string.toast_no_tracks_found
                    onShowSnackbar(resources.getString(msg), null, null)
                }
            },
            onAddToQueue = {
                vm.queueBrowseTarget(target, playNext = false) { ok ->
                    val msg = if (ok) R.string.toast_added_queue else R.string.toast_no_tracks_found
                    onShowSnackbar(resources.getString(msg), null, null)
                }
            },
            onToggleSaveOrSubscribe = {
                if (target.type == BrowseType.ARTIST) {
                    val wasSub = target.browseId in subscribedArtistIds
                    vm.toggleArtistSubscribed(target.browseId, target.title, target.thumbnailUrl)
                    val msg = if (wasSub) R.string.toast_unsubscribed else R.string.toast_subscribed
                    onShowSnackbar(resources.getString(msg), null, null)
                } else {
                    val wasSaved = target.browseId in savedCollectionIds
                    vm.toggleSaveCollection(
                        target.browseId,
                        target.type,
                        target.title,
                        target.subtitle,
                        target.thumbnailUrl,
                    )
                    val msg = if (wasSaved) R.string.toast_removed_library else R.string.toast_saved_library
                    onShowSnackbar(resources.getString(msg), null, null)
                }
            },
            onDownloadAll = if (target.type != BrowseType.ARTIST) {
                {
                    onRequestNotificationsOnce()
                    vm.downloadBrowseTarget(target) { ok ->
                        val msg = if (ok) R.string.toast_download_started else R.string.toast_no_tracks_found
                        onShowSnackbar(resources.getString(msg), null, null)
                    }
                }
            } else null,
            onShare = {
                val shareUrl = when {
                    target.type == BrowseType.PLAYLIST ->
                        "https://music.youtube.com/playlist?list=${target.browseId.removePrefix("VL")}"
                    target.type == BrowseType.ARTIST ->
                        "https://music.youtube.com/channel/${target.browseId}"
                    else ->
                        "https://music.youtube.com/browse/${target.browseId}"
                }
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "${target.title}\n$shareUrl")
                }
                context.startActivity(Intent.createChooser(shareIntent, target.title))
            },
            onTogglePinPlaylist = target.userPlaylist?.let { pl ->
                { vm.togglePlaylistPin(pl.playlistId) }
            },
            onRenamePlaylist = target.userPlaylist?.let { pl ->
                { newName -> vm.renamePlaylist(pl.playlistId, newName) }
            },
            onDeletePlaylist = target.userPlaylist?.let { pl ->
                {
                    vm.deletePlaylist(pl.playlistId) { snapshot ->
                        onShowSnackbar(
                            resources.getString(R.string.toast_playlist_deleted),
                            if (snapshot != null) resources.getString(R.string.action_undo) else null,
                        ) {
                            if (snapshot != null) {
                                vm.restoreDeletedPlaylist(snapshot)
                                onShowSnackbar(resources.getString(R.string.toast_playlist_restored), null, null)
                            }
                        }
                    }
                }
            },
        )
    }

    overlay.playlistPickerSong?.let { song ->
        val localPlaylists by vm.localPlaylists.collectAsStateWithLifecycle()
        PlaylistPickerSheet(
            playlists = localPlaylists,
            hazeState = activeOverlayHazeState,
            onSelectPlaylist = { playlist ->
                vm.addSongToPlaylist(playlist.playlistId, song)
                onShowSnackbar(
                    resources.getString(R.string.toast_added_playlist, playlist.title),
                    null,
                    null,
                )
            },
            onCreateAndAdd = { name ->
                vm.createPlaylistAndAddSong(name, song)
                onShowSnackbar(
                    resources.getString(R.string.toast_added_playlist, name),
                    null,
                    null,
                )
            },
            onDismiss = { overlay.playlistPickerSong = null },
        )
    }

    if (overlay.showSpeedSheet) {
        PlaybackSpeedSheet(
            currentSpeed = playerState.playbackSpeed,
            hazeState = activeOverlayHazeState,
            onSpeedChange = vm::setPlaybackSpeed,
            onDismiss = { overlay.showSpeedSheet = false },
        )
    }

    if (overlay.showSleepSheet) {
        SleepTimerSheet(
            remainingMs = playerState.sleepTimerRemainingMs ?: 0L,
            stopAfterTrack = playerState.sleepAfterTrack,
            fadeOutEnabled = settings.sleepTimerFadeOut,
            hazeState = activeOverlayHazeState,
            onToggleFadeOut = vm::setSleepTimerFadeOut,
            onSelectMinutes = { vm.player.startSleepMinutes(it) },
            onStopAfterTrack = { vm.player.setSleepAfterTrack() },
            onCancelTimer = { vm.player.cancelSleepTimer() },
            onDismiss = { overlay.showSleepSheet = false },
        )
    }

    if (overlay.showStatsDialog) {
        val progress by vm.playbackProgress.collectAsStateWithLifecycle()
        val liveStats = remember(playerState.nerdStats, progress.bufferedMs, progress.positionMs) {
            playerState.nerdStats.copy(
                bufferedMs = (progress.bufferedMs - progress.positionMs).coerceAtLeast(0L),
            )
        }
        StatsForNerdsDialog(
            stats = liveStats,
            hazeState = activeOverlayHazeState,
            onDismiss = { overlay.showStatsDialog = false },
        )
    }

    if (overlay.showLyricsOffsetSheet) {
        val lyricsStateForOffset by vm.lyricsState.collectAsStateWithLifecycle()
        val currentOffset = (lyricsStateForOffset as? UiState.Success)?.data?.offsetMs ?: 0L
        LyricsOffsetSheet(
            currentOffsetMs = currentOffset,
            hazeState = activeOverlayHazeState,
            onCommitOffset = vm::updateLyricsOffset,
            onDismiss = { overlay.showLyricsOffsetSheet = false },
        )
    }

    if (overlay.showLyricsProviderSheet) {
        val lyricsStateForProvider by vm.lyricsState.collectAsStateWithLifecycle()
        val providerStatuses by vm.lyricsProviderStatuses.collectAsStateWithLifecycle()
        val currentSong = playerState.currentSong
        LyricsProviderSheet(
            currentSource = (lyricsStateForProvider as? UiState.Success)?.data?.source,
            providerOrder = settings.lyricsSourceOrder,
            providerStatuses = providerStatuses,
            hazeState = activeOverlayHazeState,
            onSelect = { src ->
                if (currentSong != null) {
                    vm.selectOrFetchLyricsProvider(currentSong, src)
                    if (providerStatuses[src] == LyricsProviderStatus.FOUND) {
                        overlay.showLyricsProviderSheet = false
                    }
                }
            },
            onDismiss = { overlay.showLyricsProviderSheet = false },
        )
    }

    if (overlay.showAudioOutputSheet) {
        AudioOutputSheet(
            devices = audioOutputSnapshot.devices,
            activeDeviceId = audioOutputSnapshot.activeDevice?.id,
            hasPreferredOverride = playerState.preferredAudioDeviceId != null,
            hazeState = activeOverlayHazeState,
            onSelectDevice = vm::setPreferredAudioDevice,
            onDismiss = { overlay.showAudioOutputSheet = false },
        )
    }

    overlay.lyricsShareRequest?.let { req ->
        LyricsShareSheet(
            song = req.song,
            pickedLines = req.pickedLines,
            backdropBitmap = req.backdropBitmap,
            showLogo = settings.showLyricsCardLogo,
            hazeState = activeOverlayHazeState,
            onToggleShowLogo = vm::setShowLyricsCardLogo,
            onDismiss = { overlay.lyricsShareRequest = null },
        )
    }

    overlay.settingsModal?.let { modal ->
        SettingsModalOverlay(
            request = modal,
            settings = settings,
            hazeState = activeOverlayHazeState,
            onSignOut = vm::signOut,
            onSetWifiQuality = vm::setWifiQuality,
            onSetCellularQuality = vm::setCellularQuality,
            onSetTranslationLanguage = vm::setTranslationLanguage,
            onDismiss = { overlay.settingsModal = null },
        )
    }

    if (overlay.showCreatePlaylistDialog) {
        CreatePlaylistDialog(
            hazeState = activeOverlayHazeState,
            onCreate = { name ->
                overlay.showCreatePlaylistDialog = false
                vm.createPlaylist(name)
            },
            onDismiss = { overlay.showCreatePlaylistDialog = false },
        )
    }

    if (overlay.showClearHistoryConfirm) {
        LiquidGlassDialog(
            hazeState = activeOverlayHazeState,
            onDismiss = { overlay.showClearHistoryConfirm = false },
            title = stringResource(R.string.history_title),
            actions = {
                GlassDialogButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = { overlay.showClearHistoryConfirm = false },
                )
                GlassDialogButton(
                    text = stringResource(R.string.action_clear),
                    destructive = true,
                    onClick = {
                        overlay.showClearHistoryConfirm = false
                        vm.clearHistory()
                    },
                )
            },
        ) {
            Text(
                text = stringResource(R.string.history_clear_confirm),
                style = MaterialTheme.typography.bodyMedium,
                color = glassContentColor().copy(alpha = 0.80f),
            )
        }
    }

    val pendingBackupImport by vm.pendingBackupImport.collectAsStateWithLifecycle()
    pendingBackupImport?.let { pending ->
        val preview = pending.data
        LiquidGlassDialog(
            hazeState = activeOverlayHazeState,
            onDismiss = vm::clearPendingBackupImport,
            title = stringResource(R.string.backup_import_dialog_title),
            actions = {
                GlassDialogButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = vm::clearPendingBackupImport,
                )
                GlassDialogButton(
                    text = stringResource(R.string.backup_import_mode_replace),
                    destructive = true,
                    onClick = {
                        vm.clearPendingBackupImport()
                        onExecuteBackupImport(pending, BackupImportMode.REPLACE)
                    },
                )
                GlassDialogButton(
                    text = stringResource(R.string.backup_import_mode_merge),
                    primary = true,
                    onClick = {
                        vm.clearPendingBackupImport()
                        onExecuteBackupImport(pending, BackupImportMode.MERGE)
                    },
                )
            },
        ) {
            val summaryText = if (pending.skippedEntries > 0) {
                stringResource(
                    R.string.backup_import_dialog_summary_with_skipped,
                    preview.schemaVersion,
                    preview.songs.size,
                    preview.playlists.size,
                    preview.playHistory.size,
                    pending.skippedEntries,
                )
            } else {
                stringResource(
                    R.string.backup_import_dialog_summary,
                    preview.schemaVersion,
                    preview.songs.size,
                    preview.playlists.size,
                    preview.playHistory.size,
                )
            }
            Text(
                text = summaryText,
                style = MaterialTheme.typography.bodyMedium,
                color = glassContentColor().copy(alpha = 0.86f),
            )
        }
    }

    if (showUpdateDialog && availableUpdate != null) {
        UpdateAvailableDialog(
            info = availableUpdate,
            downloadState = updateDownloadState,
            hazeState = activeOverlayHazeState,
            onDismiss = vm::dismissUpdateDialog,
            onDownload = vm::downloadAvailableUpdate,
            onCancelDownload = vm::cancelUpdateDownload,
            onInstall = {
                vm.installDownloadedUpdate(
                    onPermissionNeeded = {
                        onShowSnackbar(resources.getString(R.string.update_permission_needed), null, null)
                    },
                    onFailed = {
                        onShowSnackbar(resources.getString(R.string.update_install_failed), null, null)
                    },
                )
            },
            onOpenReleasePage = {
                vm.dismissUpdateDialog()
                if (com.music.musica.data.update.AppUpdateChecker.isTrustedReleasePageUrl(availableUpdate.releaseUrl)) {
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, availableUpdate.releaseUrl.toUri())
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                }
            },
        )
    }

    overlay.detailSortMenu?.let { menu ->
        LiquidGlassPopoverMenu(
            hazeState = activeOverlayHazeState,
            onDismiss = { overlay.detailSortMenu = null },
        ) {
            LiquidGlassMenuRow(
                label = stringResource(R.string.detail_sort_default),
                selected = menu.current == TrackSortOrder.DEFAULT,
                onClick = {
                    menu.onSelect(TrackSortOrder.DEFAULT)
                    overlay.detailSortMenu = null
                },
            )
            LiquidGlassMenuRow(
                label = stringResource(R.string.detail_sort_title_asc),
                selected = menu.current == TrackSortOrder.TITLE_ASC,
                onClick = {
                    menu.onSelect(TrackSortOrder.TITLE_ASC)
                    overlay.detailSortMenu = null
                },
            )
            LiquidGlassMenuRow(
                label = stringResource(R.string.detail_sort_title_desc),
                selected = menu.current == TrackSortOrder.TITLE_DESC,
                onClick = {
                    menu.onSelect(TrackSortOrder.TITLE_DESC)
                    overlay.detailSortMenu = null
                },
            )
        }
    }

    HeldContextMenuOverlay(
        target = overlay.heldMenu.activeTarget,
        hazeState = activeOverlayHazeState,
        frostedGlassEnabled = settings.frostedGlassEnabled,
        onDismiss = overlay.heldMenu::dismiss,
        onExitFinished = overlay.heldMenu::onExitAnimationFinished,
    ) { target ->
        when (target) {
            is HeldMenuTarget.Track -> {
                val song = target.song
                val isLiked = song.videoId in likedIds
                val isDownloaded = song.videoId in downloadedIds
                HeldMenuActionRow(
                    label = stringResource(R.string.menu_play_next),
                    icon = Icons.Rounded.QueuePlayNext,
                    onClick = {
                        overlay.heldMenu.dismiss()
                        onPlayNextWithToast(song)
                    },
                )
                HeldMenuActionRow(
                    label = stringResource(R.string.menu_add_to_queue),
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    onClick = {
                        overlay.heldMenu.dismiss()
                        onAddToQueueWithToast(song)
                    },
                )
                HeldMenuActionRow(
                    label = stringResource(R.string.menu_start_radio),
                    icon = Icons.Rounded.Radio,
                    onClick = {
                        overlay.heldMenu.dismiss()
                        vm.startRadio(song)
                        onShowSnackbar(resources.getString(R.string.toast_radio_started), null, null)
                    },
                )
                HeldMenuDivider()
                HeldMenuActionRow(
                    label = stringResource(if (isLiked) R.string.action_liked else R.string.action_like),
                    icon = if (isLiked) MusicaIcons.StarFilled else MusicaIcons.StarOutline,
                    accent = isLiked,
                    onClick = {
                        overlay.heldMenu.dismiss()
                        vm.toggleLike(song)
                    },
                )
                HeldMenuActionRow(
                    label = stringResource(R.string.menu_add_playlist),
                    icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                    onClick = {
                        overlay.heldMenu.dismiss()
                        overlay.playlistPickerSong = song
                    },
                )
                target.playlistContext?.let { playlistContext ->
                    HeldMenuActionRow(
                        label = stringResource(R.string.menu_remove_from_playlist),
                        icon = Icons.Rounded.DeleteOutline,
                        destructive = true,
                        onClick = {
                            overlay.heldMenu.dismiss()
                            vm.removeSongFromPlaylist(playlistContext.playlistId, song)
                        },
                    )
                }
                HeldMenuActionRow(
                    label = stringResource(if (isDownloaded) R.string.action_delete else R.string.action_download),
                    icon = if (isDownloaded) Icons.Rounded.DeleteOutline else Icons.Rounded.Download,
                    onClick = {
                        overlay.heldMenu.dismiss()
                        if (!isDownloaded) onRequestNotificationsOnce()
                        vm.toggleDownload(song)
                        if (!isDownloaded) {
                            onShowSnackbar(resources.getString(R.string.toast_download_started), null, null)
                        }
                    },
                )
                song.primaryArtistId?.let { artistId ->
                    HeldMenuActionRow(
                        label = stringResource(R.string.menu_go_to_artist),
                        icon = Icons.Rounded.Person,
                        onClick = {
                            overlay.heldMenu.dismiss()
                            onCollapseNowPlaying()
                            vm.openDetail(artistId)
                        },
                    )
                }
                song.album?.browseId?.let { albumId ->
                    HeldMenuActionRow(
                        label = stringResource(R.string.menu_go_to_album),
                        icon = Icons.Rounded.Album,
                        onClick = {
                            overlay.heldMenu.dismiss()
                            onCollapseNowPlaying()
                            vm.openDetail(albumId)
                        },
                    )
                }
                HeldMenuDivider()
                HeldMenuActionRow(
                    label = stringResource(R.string.menu_share),
                    icon = Icons.Rounded.Share,
                    onClick = {
                        overlay.heldMenu.dismiss()
                        onShareSong(song)
                    },
                )
            }

            is HeldMenuTarget.Browse -> {
                val browse = target.target
                val isArtist = browse.type == BrowseType.ARTIST
                val isSavedOrSub = if (isArtist) {
                    browse.browseId in subscribedArtistIds
                } else {
                    browse.browseId in savedCollectionIds
                }
                HeldMenuActionRow(
                    label = stringResource(R.string.action_play),
                    icon = Icons.Rounded.PlayArrow,
                    accent = true,
                    onClick = {
                        overlay.heldMenu.dismiss()
                        vm.playBrowseTarget(browse, shuffled = false) { ok ->
                            if (!ok) {
                                onShowSnackbar(resources.getString(R.string.toast_no_tracks_found), null, null)
                            }
                        }
                    },
                )
                HeldMenuActionRow(
                    label = stringResource(R.string.action_shuffle),
                    icon = Icons.Rounded.Shuffle,
                    onClick = {
                        overlay.heldMenu.dismiss()
                        vm.playBrowseTarget(browse, shuffled = true) { ok ->
                            if (!ok) {
                                onShowSnackbar(resources.getString(R.string.toast_no_tracks_found), null, null)
                            }
                        }
                    },
                )
                HeldMenuActionRow(
                    label = stringResource(R.string.menu_play_next),
                    icon = Icons.Rounded.QueuePlayNext,
                    onClick = {
                        overlay.heldMenu.dismiss()
                        vm.queueBrowseTarget(browse, playNext = true) { ok ->
                            val msg = if (ok) R.string.toast_added_play_next else R.string.toast_no_tracks_found
                            onShowSnackbar(resources.getString(msg), null, null)
                        }
                    },
                )
                HeldMenuActionRow(
                    label = stringResource(R.string.menu_add_to_queue),
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    onClick = {
                        overlay.heldMenu.dismiss()
                        vm.queueBrowseTarget(browse, playNext = false) { ok ->
                            val msg = if (ok) R.string.toast_added_queue else R.string.toast_no_tracks_found
                            onShowSnackbar(resources.getString(msg), null, null)
                        }
                    },
                )
                HeldMenuDivider()
                if (browse.userPlaylist == null) {
                    HeldMenuActionRow(
                        label = stringResource(
                            when {
                                isArtist && isSavedOrSub -> R.string.menu_subscribed
                                isArtist -> R.string.menu_subscribe
                                isSavedOrSub -> R.string.action_saved
                                else -> R.string.action_save
                            },
                        ),
                        icon = when {
                            isArtist && isSavedOrSub -> MusicaIcons.StarFilled
                            isArtist -> MusicaIcons.StarOutline
                            isSavedOrSub -> Icons.Rounded.Bookmark
                            else -> Icons.Rounded.BookmarkBorder
                        },
                        accent = isSavedOrSub,
                        onClick = {
                            overlay.heldMenu.dismiss()
                            if (isArtist) {
                                val wasSub = browse.browseId in subscribedArtistIds
                                vm.toggleArtistSubscribed(browse.browseId, browse.title, browse.thumbnailUrl)
                                val msg = if (wasSub) R.string.toast_unsubscribed else R.string.toast_subscribed
                                onShowSnackbar(resources.getString(msg), null, null)
                            } else {
                                val wasSaved = browse.browseId in savedCollectionIds
                                vm.toggleSaveCollection(
                                    browse.browseId,
                                    browse.type,
                                    browse.title,
                                    browse.subtitle,
                                    browse.thumbnailUrl,
                                )
                                val msg = if (wasSaved) R.string.toast_removed_library else R.string.toast_saved_library
                                onShowSnackbar(resources.getString(msg), null, null)
                            }
                        },
                    )
                }
                if (!isArtist) {
                    HeldMenuActionRow(
                        label = stringResource(R.string.menu_download_all),
                        icon = Icons.Rounded.Download,
                        onClick = {
                            overlay.heldMenu.dismiss()
                            onRequestNotificationsOnce()
                            vm.downloadBrowseTarget(browse) { ok ->
                                val msg = if (ok) R.string.toast_download_started else R.string.toast_no_tracks_found
                                onShowSnackbar(resources.getString(msg), null, null)
                            }
                        },
                    )
                }
                HeldMenuActionRow(
                    label = stringResource(R.string.menu_share),
                    icon = Icons.Rounded.Share,
                    onClick = {
                        overlay.heldMenu.dismiss()
                        val shareUrl = when {
                            browse.type == BrowseType.PLAYLIST ->
                                "https://music.youtube.com/playlist?list=${browse.browseId.removePrefix("VL")}"
                            browse.type == BrowseType.ARTIST ->
                                "https://music.youtube.com/channel/${browse.browseId}"
                            else ->
                                "https://music.youtube.com/browse/${browse.browseId}"
                        }
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, "${browse.title}\n$shareUrl")
                        }
                        context.startActivity(Intent.createChooser(shareIntent, browse.title))
                    },
                )
            }
        }
    }
}
