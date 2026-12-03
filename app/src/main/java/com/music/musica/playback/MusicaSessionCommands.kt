package com.music.musica.playback

import android.os.Bundle
import androidx.media3.session.SessionCommand
import com.music.musica.core.model.Song
import java.util.UUID

/**
 * Media3 [SessionCommand] definitions and in-process queue payload handoff for
 * [PlayerController] <-> [MusicaPlaybackService] communication.
 *
 * Large song queues are handed off by UUID token instead of serializing thousands of tracks
 * over Binder, preventing `TransactionTooLargeException` while keeping command dispatch on
 * the official Media3 [androidx.media3.session.MediaController] session transport.
 */
internal object MusicaSessionCommands {
    const val CMD_PLAY_QUEUE = "com.music.musica.cmd.PLAY_QUEUE"
    const val CMD_SELECT_INDEX = "com.music.musica.cmd.SELECT_INDEX"
    const val CMD_PLAY_NEXT = "com.music.musica.cmd.PLAY_NEXT"
    const val CMD_PLAY_NEXT_LIST = "com.music.musica.cmd.PLAY_NEXT_LIST"
    const val CMD_ADD_TO_QUEUE = "com.music.musica.cmd.ADD_TO_QUEUE"
    const val CMD_ADD_TO_QUEUE_LIST = "com.music.musica.cmd.ADD_TO_QUEUE_LIST"
    const val CMD_MOVE_ITEM = "com.music.musica.cmd.MOVE_ITEM"
    const val CMD_REMOVE_ITEM = "com.music.musica.cmd.REMOVE_ITEM"
    const val CMD_CLEAR_UPCOMING = "com.music.musica.cmd.CLEAR_UPCOMING"
    const val CMD_CLEAR_USER_QUEUE = "com.music.musica.cmd.CLEAR_USER_QUEUE"
    const val CMD_CLEAR_PLAYBACK_QUEUE = "com.music.musica.cmd.CLEAR_PLAYBACK_QUEUE"
    const val CMD_TOGGLE_PLAY_PAUSE = "com.music.musica.cmd.TOGGLE_PLAY_PAUSE"
    const val CMD_SKIP_NEXT = "com.music.musica.cmd.SKIP_NEXT"
    const val CMD_SKIP_PREVIOUS = "com.music.musica.cmd.SKIP_PREVIOUS"
    const val CMD_SEEK_TO = "com.music.musica.cmd.SEEK_TO"
    const val CMD_TOGGLE_SHUFFLE = "com.music.musica.cmd.TOGGLE_SHUFFLE"
    const val CMD_TOGGLE_AUTOPLAY = "com.music.musica.cmd.TOGGLE_AUTOPLAY"
    const val CMD_TOGGLE_FAVORITE = "com.music.musica.cmd.TOGGLE_FAVORITE"
    const val CMD_CYCLE_REPEAT = "com.music.musica.cmd.CYCLE_REPEAT"
    const val CMD_SET_SPEED = "com.music.musica.cmd.SET_SPEED"
    const val CMD_SET_SKIP_SILENCE = "com.music.musica.cmd.SET_SKIP_SILENCE"
    const val CMD_CLEAR_ERROR = "com.music.musica.cmd.CLEAR_ERROR"
    const val CMD_SET_PREFERRED_AUDIO_DEVICE = "com.music.musica.cmd.SET_PREFERRED_AUDIO_DEVICE"

    const val ARG_HANDOFF_ID = "handoff_id"
    const val ARG_INDEX = "index"
    const val ARG_FROM_INDEX = "from_index"
    const val ARG_TO_INDEX = "to_index"
    const val ARG_POSITION_MS = "position_ms"
    const val ARG_SPEED = "speed"
    const val ARG_ENABLED = "enabled"
    const val ARG_DEVICE_ID = "device_id"

    val ALL_COMMAND_ACTIONS: List<String> = listOf(
        CMD_PLAY_QUEUE,
        CMD_SELECT_INDEX,
        CMD_PLAY_NEXT,
        CMD_PLAY_NEXT_LIST,
        CMD_ADD_TO_QUEUE,
        CMD_ADD_TO_QUEUE_LIST,
        CMD_MOVE_ITEM,
        CMD_REMOVE_ITEM,
        CMD_CLEAR_UPCOMING,
        CMD_CLEAR_USER_QUEUE,
        CMD_CLEAR_PLAYBACK_QUEUE,
        CMD_TOGGLE_PLAY_PAUSE,
        CMD_SKIP_NEXT,
        CMD_SKIP_PREVIOUS,
        CMD_SEEK_TO,
        CMD_TOGGLE_SHUFFLE,
        CMD_TOGGLE_AUTOPLAY,
        CMD_TOGGLE_FAVORITE,
        CMD_CYCLE_REPEAT,
        CMD_SET_SPEED,
        CMD_SET_SKIP_SILENCE,
        CMD_CLEAR_ERROR,
        CMD_SET_PREFERRED_AUDIO_DEVICE,
    )

    val NOTIFICATION_COMMAND_ACTIONS: Set<String> = setOf(
        CMD_TOGGLE_FAVORITE,
        CMD_TOGGLE_SHUFFLE,
    )

    val NOTIFICATION_COMMANDS: List<SessionCommand> by lazy {
        NOTIFICATION_COMMAND_ACTIONS.map { SessionCommand(it, Bundle.EMPTY) }
    }

    val ALL_COMMANDS: List<SessionCommand> by lazy {
        ALL_COMMAND_ACTIONS.map { SessionCommand(it, Bundle.EMPTY) }
    }

    data class QueuePayload(
        val songs: List<Song>,
        val startIndex: Int = 0,
        val shuffled: Boolean? = null,
        val sourceLabel: String? = null,
        val sourceBrowseId: String? = null,
    )

    private val payloadLock = Any()
    private val queuePayloads = object : LinkedHashMap<String, QueuePayload>(16, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, QueuePayload>?): Boolean =
            size > 16
    }
    private val songPayloads = object : LinkedHashMap<String, Song>(32, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Song>?): Boolean =
            size > 32
    }

    fun putQueuePayload(
        songs: List<Song>,
        startIndex: Int,
        shuffled: Boolean?,
        sourceLabel: String? = null,
        sourceBrowseId: String? = null,
    ): String {
        val id = UUID.randomUUID().toString()
        synchronized(payloadLock) {
            queuePayloads[id] = QueuePayload(songs, startIndex, shuffled, sourceLabel, sourceBrowseId)
        }
        return id
    }

    fun takeQueuePayload(id: String?): QueuePayload? {
        if (id == null) return null
        return synchronized(payloadLock) { queuePayloads.remove(id) }
    }

    fun discardQueuePayload(id: String?) {
        if (id == null) return
        synchronized(payloadLock) { queuePayloads.remove(id) }
    }

    fun putSongPayload(song: Song): String {
        val id = UUID.randomUUID().toString()
        synchronized(payloadLock) {
            songPayloads[id] = song
        }
        return id
    }

    fun takeSongPayload(id: String?): Song? {
        if (id == null) return null
        return synchronized(payloadLock) { songPayloads.remove(id) }
    }

    fun discardSongPayload(id: String?) {
        if (id == null) return
        synchronized(payloadLock) { songPayloads.remove(id) }
    }
}
