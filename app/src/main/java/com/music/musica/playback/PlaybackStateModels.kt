package com.music.musica.playback

import androidx.compose.runtime.Immutable
import com.music.musica.core.model.NerdStats
import com.music.musica.core.model.QueueTier
import com.music.musica.core.model.RepeatMode
import com.music.musica.core.model.Song

/**
 * One entry in the live playback queue carrying its stable identity, [QueueTier],
 * and optional canonical collection index (used for deterministic unshuffle).
 *
 * [playedInSession] is true only once this entry has actually been the current
 * track and playback moved on to another entry. Tracks that merely sit before
 * the current index (e.g. the user tapped mid-playlist) stay false, so the
 * queue panel can tell real history apart from earlier unplayed context.
 */
@Immutable
data class QueueItem(
    val song: Song,
    val tier: QueueTier = QueueTier.CONTEXT,
    val entryId: String = "",
    val canonicalIndex: Int? = null,
    val playedInSession: Boolean = false,
)

/**
 * High-frequency playback progress ticks (~4 Hz) isolated from [PlayerUiState] so root chrome
 * (`MiniPlayer`, `FloatingGlassNavBar`, `MusicaAppRoot`) never recomposes on progress updates.
 */
@Immutable
data class PlaybackProgress(
    val videoId: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedMs: Long = 0L,
    val sampledAtNanos: Long = System.nanoTime(),
    val seekGeneration: Int = 0,
)

/**
 * Low-frequency playback metadata and transport state.
 * High-frequency position/duration/buffered values live exclusively in [PlaybackProgress].
 */
@Immutable
data class PlayerUiState(
    val currentSong: Song? = null,
    val queue: List<Song> = emptyList(),
    val queueItems: List<QueueItem> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val playbackSpeed: Float = 1.0f,
    val skipSilence: Boolean = false,
    val autoplayEnabled: Boolean = true,
    val crossfadeSeconds: Int = 0,
    val sleepTimerRemainingMs: Long? = null,
    val sleepAfterTrack: Boolean = false,
    val audioSessionId: Int = 0,
    val nerdStats: NerdStats = NerdStats(),
    val errorMessage: String? = null,
    val playbackSourceLabel: String? = null,
    val playbackSourceBrowseId: String? = null,
    val preferredAudioDeviceId: Int? = null,
)
