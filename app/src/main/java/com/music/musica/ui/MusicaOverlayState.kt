package com.music.musica.ui

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.music.musica.core.model.Song
import com.music.musica.ui.components.BrowseActionTarget
import com.music.musica.ui.components.HeldMenuHostState
import com.music.musica.ui.components.PlaylistMenuContext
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
 *
 * Simple sheet/dialog visibility flags survive configuration changes via [rememberMusicaOverlayState]
 * (`rememberSaveable`), while parsed backup previews avoid retaining raw 25 MB JSON strings (#17, L-26).
 */
@Stable
internal class MusicaOverlayState(
    initialShowSpeedSheet: Boolean = false,
    initialShowSleepSheet: Boolean = false,
    initialShowStatsDialog: Boolean = false,
    initialShowLyricsOffsetSheet: Boolean = false,
    initialShowLyricsProviderSheet: Boolean = false,
    initialShowAudioOutputSheet: Boolean = false,
    initialShowCreatePlaylistDialog: Boolean = false,
    initialShowClearHistoryConfirm: Boolean = false,
) {
    var actionMenuSong by mutableStateOf<Song?>(null)
    var actionMenuFromPlayer by mutableStateOf(false)
    var actionMenuPlaylistContext by mutableStateOf<PlaylistMenuContext?>(null)
    var browseActionTarget by mutableStateOf<BrowseActionTarget?>(null)
    var playlistPickerSong by mutableStateOf<Song?>(null)
    var showSpeedSheet by mutableStateOf(initialShowSpeedSheet)
    var showSleepSheet by mutableStateOf(initialShowSleepSheet)
    var showStatsDialog by mutableStateOf(initialShowStatsDialog)
    var showLyricsOffsetSheet by mutableStateOf(initialShowLyricsOffsetSheet)
    var showLyricsProviderSheet by mutableStateOf(initialShowLyricsProviderSheet)
    var showAudioOutputSheet by mutableStateOf(initialShowAudioOutputSheet)
    var settingsModal by mutableStateOf<SettingsModalRequest?>(null)
    var showCreatePlaylistDialog by mutableStateOf(initialShowCreatePlaylistDialog)
    var showClearHistoryConfirm by mutableStateOf(initialShowClearHistoryConfirm)
    var detailSortMenu by mutableStateOf<DetailSortMenuRequest?>(null)
    var lyricsShareRequest by mutableStateOf<LyricsShareRequest?>(null)
    val heldMenu = HeldMenuHostState()

    fun openSongActions(
        song: Song,
        fromPlayer: Boolean,
        playlistContext: PlaylistMenuContext? = null,
    ) {
        actionMenuFromPlayer = fromPlayer
        actionMenuPlaylistContext = playlistContext
        actionMenuSong = song
    }

    fun dismissSongActions() {
        actionMenuSong = null
        actionMenuFromPlayer = false
        actionMenuPlaylistContext = null
    }

    fun hasModalOverlay(
        showUpdateDialog: Boolean,
        hasAvailableUpdate: Boolean,
        hasPendingBackupImport: Boolean = false,
    ): Boolean =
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
            hasPendingBackupImport ||
            heldMenu.isOverlayVisible ||
            (showUpdateDialog && hasAvailableUpdate)

    companion object {
        val Saver = listSaver<MusicaOverlayState, Boolean>(
            save = {
                listOf(
                    it.showSpeedSheet,
                    it.showSleepSheet,
                    it.showStatsDialog,
                    it.showLyricsOffsetSheet,
                    it.showLyricsProviderSheet,
                    it.showAudioOutputSheet,
                    it.showCreatePlaylistDialog,
                    it.showClearHistoryConfirm,
                )
            },
            restore = { saved ->
                MusicaOverlayState(
                    initialShowSpeedSheet = saved.getOrElse(0) { false },
                    initialShowSleepSheet = saved.getOrElse(1) { false },
                    initialShowStatsDialog = saved.getOrElse(2) { false },
                    initialShowLyricsOffsetSheet = saved.getOrElse(3) { false },
                    initialShowLyricsProviderSheet = saved.getOrElse(4) { false },
                    initialShowAudioOutputSheet = saved.getOrElse(5) { false },
                    initialShowCreatePlaylistDialog = saved.getOrElse(6) { false },
                    initialShowClearHistoryConfirm = saved.getOrElse(7) { false },
                )
            },
        )
    }
}

@Composable
internal fun rememberMusicaOverlayState(): MusicaOverlayState =
    rememberSaveable(saver = MusicaOverlayState.Saver) { MusicaOverlayState() }
