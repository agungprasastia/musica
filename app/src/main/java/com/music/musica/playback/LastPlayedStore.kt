package com.music.musica.playback

import android.content.Context
import android.util.Log
import com.music.musica.core.model.QueueTier
import com.music.musica.core.model.RepeatMode
import com.music.musica.core.model.Song
import com.music.musica.core.network.HttpClients
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.concurrent.atomic.AtomicLong

@Serializable
data class LastPlayedSnapshot(
    val version: Int = CURRENT_VERSION,
    val queue: List<Song> = emptyList(),
    val queueTiers: List<QueueTier> = emptyList(),
    val queueEntryIds: List<String> = emptyList(),
    val canonicalIndices: List<Int> = emptyList(),
    val originalOrderKeys: List<String> = emptyList(),
    // Per-entry played-in-session flags, parallel to [queue]. Default empty so
    // snapshots written before this field existed still decode (all unplayed).
    val queuePlayedFlags: List<Boolean> = emptyList(),
    val currentIndex: Int = -1,
    val positionMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val savedAtMs: Long = 0L,
) {
    val currentSong: Song?
        get() = queue.getOrNull(currentIndex)

    companion object {
        const val CURRENT_VERSION = 1
    }
}

/**
 * Atomic JSON store for the user's last playback queue, active track, and timestamp.
 *
 * Caps persisted queues to [MAX_PERSISTED_TRACKS] tracks centered around `currentIndex`
 * so startup restoration stays instantaneous even for 1,000+ track playlists.
 */
class LastPlayedStore internal constructor(
    private val storageFile: File,
) {
    constructor(context: Context) : this(File(context.filesDir, FILE_NAME))

    private val generationCounter = AtomicLong(0L)
    private var lastAppliedGeneration: Long = -1L

    /**
     * Allocates a strictly monotonic generation token owned by this process-wide store so
     * warm service restarts never reset generation numbering back to 0 and silently drop saves.
     */
    fun nextGeneration(): Long = generationCounter.incrementAndGet()

    @Synchronized
    fun saveIfLatest(generation: Long, snapshot: LastPlayedSnapshot) {
        if (generation < lastAppliedGeneration) return
        lastAppliedGeneration = generation
        advanceGenerationAtLeast(generation)
        save(snapshot)
    }

    @Synchronized
    fun clearIfLatest(generation: Long) {
        if (generation < lastAppliedGeneration) return
        lastAppliedGeneration = generation
        advanceGenerationAtLeast(generation)
        clear()
    }

    private fun advanceGenerationAtLeast(generation: Long) {
        while (true) {
            val current = generationCounter.get()
            if (current >= generation) return
            if (generationCounter.compareAndSet(current, generation)) return
        }
    }

    @Synchronized
    fun save(snapshot: LastPlayedSnapshot) {
        if (snapshot.queue.isEmpty() || snapshot.currentIndex !in snapshot.queue.indices) {
            clear()
            return
        }
        val bounded = boundSnapshot(snapshot)
        runCatching {
            storageFile.parentFile?.mkdirs()
            val payload = HttpClients.json.encodeToString(bounded)
            val tmpFile = File(storageFile.parentFile, "${storageFile.name}.tmp")
            java.io.FileOutputStream(tmpFile).use { fos ->
                fos.write(payload.toByteArray(Charsets.UTF_8))
                fos.flush()
                try {
                    fos.fd.sync()
                } catch (_: Throwable) {
                }
            }
            if (!tmpFile.renameTo(storageFile)) {
                // On platforms where renameTo does not overwrite an existing destination
                if (storageFile.exists()) storageFile.delete()
                if (!tmpFile.renameTo(storageFile)) {
                    java.io.FileOutputStream(storageFile).use { fos ->
                        fos.write(payload.toByteArray(Charsets.UTF_8))
                        fos.flush()
                        try {
                            fos.fd.sync()
                        } catch (_: Throwable) {
                        }
                    }
                    tmpFile.delete()
                }
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed to persist last played snapshot: ${err.message}")
        }
    }

    @Synchronized
    fun load(): LastPlayedSnapshot? {
        if (!storageFile.isFile) return null
        return runCatching {
            val raw = storageFile.readText(Charsets.UTF_8)
            if (raw.isBlank()) return null
            val parsed = HttpClients.json.decodeFromString<LastPlayedSnapshot>(raw)
            if (parsed.queue.isEmpty() || parsed.currentIndex !in parsed.queue.indices) {
                null
            } else {
                parsed.copy(positionMs = parsed.positionMs.coerceAtLeast(0L))
            }
        }.onFailure { err ->
            Log.w(TAG, "Ignoring unreadable last played snapshot: ${err.message}")
        }.getOrNull()
    }

    @Synchronized
    fun clear() {
        runCatching { storageFile.delete() }
    }

    companion object {
        private const val TAG = "MusicaLastPlayed"
        private const val FILE_NAME = "last_played.json"
        const val MAX_PERSISTED_TRACKS = 100
        private const val HISTORY_LEAD_WINDOW = 25

        internal fun boundSnapshot(
            snapshot: LastPlayedSnapshot,
            maxTracks: Int = MAX_PERSISTED_TRACKS,
        ): LastPlayedSnapshot {
            val queue = snapshot.queue
            if (queue.size <= maxTracks) {
                return snapshot.copy(positionMs = snapshot.positionMs.coerceAtLeast(0L))
            }
            val safeCurrent = snapshot.currentIndex.coerceIn(0, queue.lastIndex)
            val idealStart = (safeCurrent - HISTORY_LEAD_WINDOW).coerceAtLeast(0)
            val maxStart = (queue.size - maxTracks).coerceAtLeast(0)
            val windowStart = idealStart.coerceAtMost(maxStart)
            val windowEnd = (windowStart + maxTracks).coerceAtMost(queue.size)
            val boundedTiers = if (snapshot.queueTiers.size == queue.size) {
                snapshot.queueTiers.subList(windowStart, windowEnd)
            } else {
                emptyList()
            }
            val boundedEntryIds = if (snapshot.queueEntryIds.size == queue.size) {
                snapshot.queueEntryIds.subList(windowStart, windowEnd)
            } else {
                emptyList()
            }
            val boundedCanonical = if (snapshot.canonicalIndices.size == queue.size) {
                snapshot.canonicalIndices.subList(windowStart, windowEnd)
            } else {
                emptyList()
            }
            val boundedPlayedFlags = if (snapshot.queuePlayedFlags.size == queue.size) {
                snapshot.queuePlayedFlags.subList(windowStart, windowEnd)
            } else {
                emptyList()
            }
            val boundedOrigKeys = if (boundedEntryIds.isNotEmpty() && snapshot.originalOrderKeys.isNotEmpty()) {
                val kept = boundedEntryIds.toHashSet()
                snapshot.originalOrderKeys.filter { it in kept }
            } else {
                emptyList()
            }
            return snapshot.copy(
                queue = queue.subList(windowStart, windowEnd),
                queueTiers = boundedTiers,
                queueEntryIds = boundedEntryIds,
                canonicalIndices = boundedCanonical,
                originalOrderKeys = boundedOrigKeys,
                queuePlayedFlags = boundedPlayedFlags,
                currentIndex = safeCurrent - windowStart,
                positionMs = snapshot.positionMs.coerceAtLeast(0L),
            )
        }
    }
}
