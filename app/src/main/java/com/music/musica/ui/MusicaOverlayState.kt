package com.music.musica.ui

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.music.musica.core.model.Song
import com.music.musica.data.backup.MusicaBackupV2
import com.music.musica.ui.components.BrowseActionTarget
import com.music.musica.ui.components.HeldMenuHostState
import com.music.musica.ui.player.LyricsShareLine
import com.music.musica.ui.screens.SettingsModalRequest
import com.music.musica.ui.screens.TrackSortOrder

internal data class DetailSortMenuRequest(
    val current: TrackSortOrder,
    val onSelect: (TrackSortOrder) -> Unit,
)

internal data class LyricsShareRequest(
    val song: Song,
    val pickedLines: List<LyricsShareLine>,
    val backdropBitmap: Bitmap?,
)

/**
 * Mutable state holder for transient modal sheets, dialogs, and popovers layered over the root
 * scaffold. Keeps [MusicaAppRoot] focused on layout and navigation rather than 16 individual flags.
 */
@Stable
internal class MusicaOverlayState {
    var actionMenuSong by mutableStateOf<Song?>(null)
    var actionMenuFromPlayer by mutableStateOf(false)
    var browseActionTarget by mutableStateOf<BrowseActionTarget?>(null)
    var playlistPickerSong by mutableStateOf<Song?>(null)
    var showSpeedSheet by mutableStateOf(false)
    var showSleepSheet by mutableStateOf(false)
    var showStatsDialog by mutableStateOf(false)
    var showLyricsOffsetSheet by mutableStateOf(false)
    var showLyricsProviderSheet by mutableStateOf(false)
    var showAudioOutputSheet by mutableStateOf(false)
    var settingsModal by mutableStateOf<SettingsModalRequest?>(null)
    var showCreatePlaylistDialog by mutableStateOf(false)
    var showClearHistoryConfirm by mutableStateOf(false)
    var detailSortMenu by mutableStateOf<DetailSortMenuRequest?>(null)
    var lyricsShareRequest by mutableStateOf<LyricsShareRequest?>(null)
    var pendingBackupImport by mutableStateOf<Pair<String, MusicaBackupV2>?>(null)
    val heldMenu = HeldMenuHostState()

    fun openSongActions(song: Song, fromPlayer: Boolean) {
        actionMenuFromPlayer = fromPlayer
        actionMenuSong = song
    }

    fun dismissSongActions() {
        actionMenuSong = null
        actionMenuFromPlayer = false
    }

    fun hasModalOverlay(showUpdateDialog: Boolean, hasAvailableUpdate: Boolean): Boolean =
        actionMenuSong != null ||
            browseActionTarget != null ||
            playlistPickerSong != null ||
            showSpeedSheet ||
            showSleepSheet ||
            showStatsDialog ||
            showLyricsOffsetSheet ||
            showLyricsProviderSheet ||
            showAudioOutputSheet ||
            settingsModal != null ||
            showCreatePlaylistDialog ||
            showClearHistoryConfirm ||
            detailSortMenu != null ||
            lyricsShareRequest != null ||
            pendingBackupImport != null ||
            heldMenu.activeTarget != null ||
            (showUpdateDialog && hasAvailableUpdate)
}

@Composable
internal fun rememberMusicaOverlayState(): MusicaOverlayState = remember { MusicaOverlayState() }
