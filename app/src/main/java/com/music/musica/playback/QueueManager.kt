package com.music.musica.playback

import com.music.musica.core.model.QueueTier
import com.music.musica.core.model.RepeatMode
import com.music.musica.core.model.Song
import java.util.UUID
import kotlin.random.Random

/**
 * Pure, deterministic three-tier queue manager matching BitChord's queue engine:
 * - Tiers strictly ordered in upcoming playback: `USER_QUEUE -> CONTEXT -> AUTOPLAY`
 * - "Play Next" inserts at the head of `USER_QUEUE` (immediately after `currentIndex`)
 * - "Add to Queue" inserts at the tail of `USER_QUEUE` (ahead of `CONTEXT` and `AUTOPLAY`)
 * - Starting a new queue preserves unplayed upcoming `USER_QUEUE` right after the tapped song
 * - Shuffle pins `USER_QUEUE` in exact order, shuffles upcoming `CONTEXT` with anti-identity
 *   protection, and keeps `AUTOPLAY` at the tail. Played history stays put; unplayed `CONTEXT`
 *   stranded before the current track is pulled into the shuffled upcoming only when fewer
 *   than two upcoming `CONTEXT` tracks can be shuffled (e.g. current track at the queue end),
 *   so Shuffle never appears dead while mid-queue history semantics stay unchanged
 * - Unshuffle restores canonical collection order around the active track without resurrecting
 *   removed/trimmed tracks or interrupting playback
 * - Repeat-All stashes upcoming `AUTOPLAY` tracks and restores them cleanly when Repeat-All ends
 * - Consuming a `CONTEXT` track prunes already-played `USER_QUEUE` history so Repeat-All loops
 *   only the active collection
 */
class QueueManager(
    private val random: Random = Random.Default,
) {
    private val _items = mutableListOf<QueueItem>()

    // Canonical collection order for deterministic Shuffle -> Unshuffle restoration
    private var canonicalByEntryId: MutableMap<String, Int> = mutableMapOf()
    private var canonicalByVideoId: MutableMap<String, Int> = mutableMapOf()
    private var canonicalSize: Int = 0

    // Pre-shuffle entry ID snapshot for ad-hoc/radio queues without canonical context
    private var originalOrderKeys: List<String> = emptyList()

    // Stashed AUTOPLAY tail held while RepeatMode.ALL is active
    private var repeatAllStash: List<QueueItem> = emptyList()
    private var repeatAllStashSeedVideoId: String? = null

    val items: List<QueueItem>
        get() = _items.toList()

    val queue: List<Song>
        get() = _items.map { it.song }

    var currentIndex: Int = -1
        private set

    private var pendingWrapConsume: Boolean = false

    val currentItem: QueueItem?
        get() = _items.getOrNull(currentIndex)

    val currentSong: Song?
        get() = currentItem?.song

    var shuffleEnabled: Boolean = false
        private set

    var repeatMode: RepeatMode = RepeatMode.OFF
        private set

    val upcomingAutoplayCount: Int
        get() = if (currentIndex in _items.indices) {
            ((currentIndex + 1) until _items.size).count { _items[it].tier == QueueTier.AUTOPLAY }
        } else {
            0
        }

    val upcomingUserQueueCount: Int
        get() = if (currentIndex in _items.indices) {
            ((currentIndex + 1) until _items.size).count { _items[it].tier == QueueTier.USER_QUEUE }
        } else {
            0
        }

    val hasStashedAutoplay: Boolean
        get() = repeatAllStash.isNotEmpty()

    fun setQueue(
        songs: List<Song>,
        startIndex: Int = 0,
        shuffled: Boolean? = null,
        preserveUserQueue: Boolean = true,
    ) {
        val preservedUserQueue = if (preserveUserQueue && currentIndex in _items.indices) {
            _items.subList(currentIndex + 1, _items.size)
                .filter { it.tier == QueueTier.USER_QUEUE }
        } else {
            emptyList()
        }

        _items.clear()
        clearCanonicalContext()
        originalOrderKeys = emptyList()
        clearAutoplayStash()
        pendingWrapConsume = false

        if (shuffled != null) {
            shuffleEnabled = shuffled
        }
        if (songs.isEmpty()) {
            currentIndex = -1
            return
        }

        val contextItems = songs.mapIndexed { idx, song ->
            QueueItem(
                song = song,
                tier = QueueTier.CONTEXT,
                entryId = newEntryId(),
                canonicalIndex = idx,
            )
        }
        recordCanonicalContext(contextItems)

        if (shuffleEnabled && contextItems.size > 1) {
            val leadIndex = if (shuffled == true) {
                random.nextInt(contextItems.size)
            } else {
                startIndex.coerceIn(0, contextItems.lastIndex)
            }
            val lead = contextItems[leadIndex]
            val rest = contextItems.filterIndexed { i, _ -> i != leadIndex }
            val shuffledRest = avoidIdentityShuffle(rest, rest.shuffled(random))
            _items.add(lead)
            _items.addAll(preservedUserQueue)
            _items.addAll(shuffledRest)
            currentIndex = 0
            originalOrderKeys = contextItems.map { it.entryId }
        } else {
            val safeStart = startIndex.coerceIn(0, contextItems.lastIndex)
            _items.addAll(contextItems.subList(0, safeStart))
            _items.add(contextItems[safeStart])
            _items.addAll(preservedUserQueue)
            _items.addAll(contextItems.subList(safeStart + 1, contextItems.size))
            currentIndex = safeStart
        }
    }

    /**
     * Restores a previously persisted queue snapshot verbatim (preserving saved tiers,
     * entry IDs, canonical shuffle order, played-in-session flags, shuffle state, active
     * index, and repeat mode without re-shuffling).
     */
    fun restore(
        songs: List<Song>,
        currentIndex: Int,
        shuffleEnabled: Boolean,
        repeatMode: RepeatMode,
        tiers: List<QueueTier> = emptyList(),
        entryIds: List<String> = emptyList(),
        canonicalIndices: List<Int> = emptyList(),
        originalOrderKeys: List<String> = emptyList(),
        playedFlags: List<Boolean> = emptyList(),
    ) {
        _items.clear()
        clearCanonicalContext()
        this.originalOrderKeys = emptyList()
        clearAutoplayStash()

        val validTiers = tiers.size == songs.size
        val validEntryIds = entryIds.size == songs.size
        val validCanonical = canonicalIndices.size == songs.size && canonicalIndices.any { it >= 0 }
        // Snapshots saved before played flags existed carry none: every entry
        // restores as unplayed rather than guessing history from position.
        val validPlayedFlags = playedFlags.size == songs.size
        var contextOrd = 0
        val restoredItems = songs.mapIndexed { idx, song ->
            val tier = if (validTiers) tiers[idx] else QueueTier.CONTEXT
            val entryId = if (validEntryIds && entryIds[idx].isNotBlank()) entryIds[idx] else newEntryId()
            val canonical = when {
                tier != QueueTier.CONTEXT -> null
                validCanonical -> canonicalIndices[idx].takeIf { it >= 0 }
                !shuffleEnabled -> contextOrd++
                else -> null
            }
            QueueItem(
                song = song,
                tier = tier,
                entryId = entryId,
                canonicalIndex = canonical,
                playedInSession = validPlayedFlags && playedFlags[idx],
            )
        }
        _items.addAll(restoredItems)
        if (validCanonical) {
            var maxCanonical = -1
            for (item in restoredItems) {
                val cIdx = item.canonicalIndex ?: continue
                canonicalByEntryId[item.entryId] = cIdx
                canonicalByVideoId.putIfAbsent(item.song.videoId, cIdx)
                if (cIdx > maxCanonical) maxCanonical = cIdx
            }
            canonicalSize = maxCanonical + 1
        } else if (!shuffleEnabled) {
            val ctxItems = restoredItems.filter { it.tier == QueueTier.CONTEXT }
            if (ctxItems.isNotEmpty()) {
                recordCanonicalContext(ctxItems)
            }
        }
        if (shuffleEnabled && originalOrderKeys.isNotEmpty()) {
            this.originalOrderKeys = originalOrderKeys
        }
        this.shuffleEnabled = shuffleEnabled
        this.repeatMode = repeatMode
        this.currentIndex = if (_items.isEmpty()) -1 else currentIndex.coerceIn(0, _items.lastIndex)
        this.pendingWrapConsume = false
    }

    fun exportCanonicalIndices(): List<Int> =
        _items.map { item ->
            if (item.tier == QueueTier.CONTEXT) resolveCanonicalIndex(item) ?: -1 else -1
        }

    fun exportOriginalOrderKeys(): List<String> = originalOrderKeys.toList()

    /**
     * Applies initial persisted playback mode defaults (from DataStore) before any queue is loaded.
     */
    fun setInitialModes(shuffleEnabled: Boolean, repeatMode: RepeatMode) {
        if (_items.isNotEmpty()) return
        this.shuffleEnabled = shuffleEnabled
        this.repeatMode = repeatMode
    }

    /** Inserts [song] at the head of `USER_QUEUE` (immediately after `currentIndex`). */
    fun playNext(song: Song) {
        if (_items.isEmpty()) {
            initFromEmptyQueue(listOf(song))
            return
        }
        val insertAt = (currentIndex + 1).coerceIn(0, _items.size)
        _items.add(
            insertAt,
            QueueItem(song = song, tier = QueueTier.USER_QUEUE, entryId = newEntryId()),
        )
    }

    /** Inserts [songs] in order at the head of `USER_QUEUE` (immediately after `currentIndex`). */
    fun playNextAll(songs: List<Song>) {
        if (songs.isEmpty()) return
        if (_items.isEmpty()) {
            initFromEmptyQueue(songs)
            return
        }
        val insertAt = (currentIndex + 1).coerceIn(0, _items.size)
        val entries = songs.map { QueueItem(song = it, tier = QueueTier.USER_QUEUE, entryId = newEntryId()) }
        _items.addAll(insertAt, entries)
    }

    /**
     * Inserts [song] at the tail of `USER_QUEUE` (after existing user-queued tracks,
     * strictly ahead of upcoming `CONTEXT` and `AUTOPLAY` tracks — matching BitChord).
     */
    fun addToQueue(song: Song) {
        if (_items.isEmpty()) {
            initFromEmptyQueue(listOf(song))
            return
        }
        val insertAt = findUserQueueTailInsertionIndex()
        _items.add(
            insertAt,
            QueueItem(song = song, tier = QueueTier.USER_QUEUE, entryId = newEntryId()),
        )
    }

    /** Inserts [songs] in order at the tail of `USER_QUEUE` (ahead of `CONTEXT` and `AUTOPLAY`). */
    fun addAllToQueue(songs: List<Song>) {
        if (songs.isEmpty()) return
        if (_items.isEmpty()) {
            initFromEmptyQueue(songs)
            return
        }
        val insertAt = findUserQueueTailInsertionIndex()
        val entries = songs.map { QueueItem(song = it, tier = QueueTier.USER_QUEUE, entryId = newEntryId()) }
        _items.addAll(insertAt, entries)
    }

    private fun initFromEmptyQueue(songs: List<Song>) {
        val preservedShuffle = shuffleEnabled
        setQueue(songs, startIndex = 0, shuffled = false, preserveUserQueue = false)
        shuffleEnabled = preservedShuffle
        if (preservedShuffle && _items.isNotEmpty()) {
            originalOrderKeys = _items.map { it.entryId }
        }
    }

    /**
     * Appends AutoPlay suggestions at the tail of the queue as [QueueTier.AUTOPLAY],
     * deduplicating against currently queued recordings and enforcing [maxUpcomingAutoplay].
     */
    fun appendAutoplaySongs(
        songs: List<Song>,
        maxUpcomingAutoplay: Int = QueueBuilder.MAX_QUEUED_AUTOPLAY,
    ): List<QueueItem> {
        if (songs.isEmpty() || _items.isEmpty()) return emptyList()
        val room = (maxUpcomingAutoplay - upcomingAutoplayCount).coerceAtLeast(0)
        if (room <= 0) return emptyList()
        val existingSongs = _items.map { it.song }
        val fresh = mutableListOf<QueueItem>()
        for (candidate in songs) {
            if (fresh.size >= room) break
            if (existingSongs.any { QueueBuilder.isSameRecording(it, candidate) }) continue
            if (fresh.any { QueueBuilder.isSameRecording(it.song, candidate) }) continue
            fresh += QueueItem(
                song = candidate,
                tier = QueueTier.AUTOPLAY,
                entryId = newEntryId(),
                canonicalIndex = null,
            )
        }
        if (fresh.isNotEmpty()) {
            _items.addAll(fresh)
        }
        return fresh
    }

    /**
     * Removes all upcoming [QueueTier.AUTOPLAY] items strictly after [currentIndex]
     * and returns them in queue order.
     */
    fun dropAutoplayTracks(): List<QueueItem> {
        if (currentIndex !in _items.indices) return emptyList()
        val dropped = mutableListOf<QueueItem>()
        for (i in _items.lastIndex downTo currentIndex + 1) {
            if (_items[i].tier == QueueTier.AUTOPLAY) {
                dropped += _items.removeAt(i)
            }
        }
        return dropped.reversed()
    }

    /**
     * Stashes upcoming [QueueTier.AUTOPLAY] tracks out of the live queue for the duration of
     * [RepeatMode.ALL]. Does not overwrite an already-held stash on repeated mode changes.
     */
    fun stashAutoplayTracks(): Boolean {
        if (repeatAllStash.isNotEmpty()) return false
        val dropped = dropAutoplayTracks()
        if (dropped.isEmpty()) return false
        repeatAllStash = dropped
        repeatAllStashSeedVideoId = currentSong?.videoId
        return true
    }

    /**
     * Restores stashed [QueueTier.AUTOPLAY] tracks when leaving [RepeatMode.ALL], provided
     * [autoplayEnabled] is still true and playback is still on the track the stash was taken behind.
     */
    fun restoreAutoplayTracks(autoplayEnabled: Boolean): Boolean {
        val stashed = repeatAllStash
        val seed = repeatAllStashSeedVideoId
        repeatAllStash = emptyList()
        repeatAllStashSeedVideoId = null
        if (stashed.isEmpty() || !autoplayEnabled) return false
        if (currentSong?.videoId != seed) return false

        val existingSongs = _items.map { it.song }
        val toRestore = stashed.filterNot { candidate ->
            existingSongs.any { QueueBuilder.isSameRecording(it, candidate.song) }
        }
        if (toRestore.isEmpty()) return false
        _items.addAll(toRestore)
        return true
    }

    /** Discards any stashed AutoPlay tracks (e.g. when AutoPlay is switched OFF). */
    fun clearAutoplayStash() {
        repeatAllStash = emptyList()
        repeatAllStashSeedVideoId = null
    }

    /**
     * Clears only upcoming [QueueTier.USER_QUEUE] items (matching BitChord's "Clear" action
     * on the "Next in queue" section). `CONTEXT` and `AUTOPLAY` remain untouched.
     */
    fun clearUserQueue(): Boolean {
        if (currentIndex !in _items.indices) return false
        var removed = false
        for (i in _items.lastIndex downTo currentIndex + 1) {
            if (_items[i].tier == QueueTier.USER_QUEUE) {
                val entry = _items.removeAt(i)
                originalOrderKeys = originalOrderKeys.filterNot { it == entry.entryId }
                removed = true
            }
        }
        return removed
    }

    /** Clears all upcoming items after [currentIndex]. */
    fun clearUpcomingQueue(): Boolean {
        if (currentIndex !in _items.indices || currentIndex >= _items.lastIndex) return false
        val removedIds = _items.subList(currentIndex + 1, _items.size).mapTo(HashSet()) { it.entryId }
        _items.subList(currentIndex + 1, _items.size).clear()
        originalOrderKeys = originalOrderKeys.filterNot { it in removedIds }
        return true
    }

    /**
     * Prunes played [QueueTier.USER_QUEUE] items before [currentIndex] once playback enters
     * a [QueueTier.CONTEXT] item, so `REPEAT_MODE_ALL` loops only collection tracks.
     */
    fun consumePlayedUserQueue(): Boolean {
        val wrapped = pendingWrapConsume
        pendingWrapConsume = false
        if (currentIndex !in _items.indices) return false
        if (_items[currentIndex].tier != QueueTier.CONTEXT) return false
        var removedCount = 0
        for (i in (currentIndex - 1) downTo 0) {
            if (_items[i].tier == QueueTier.USER_QUEUE) {
                val entry = _items.removeAt(i)
                originalOrderKeys = originalOrderKeys.filterNot { it == entry.entryId }
                removedCount++
            }
        }
        if (removedCount > 0) {
            currentIndex -= removedCount
        }
        var removedWrapped = false
        if (wrapped) {
            for (i in _items.lastIndex downTo (currentIndex + 1)) {
                if (_items[i].tier == QueueTier.USER_QUEUE) {
                    val entry = _items.removeAt(i)
                    originalOrderKeys = originalOrderKeys.filterNot { it == entry.entryId }
                    removedWrapped = true
                }
            }
        }
        return removedCount > 0 || removedWrapped
    }

    fun move(fromIndex: Int, toIndex: Int) {
        if (fromIndex !in _items.indices || toIndex !in _items.indices || fromIndex == toIndex) return
        pendingWrapConsume = false
        val rawItem = _items.removeAt(fromIndex)
        _items.add(toIndex, rawItem)
        currentIndex = when {
            currentIndex == fromIndex -> toIndex
            fromIndex < currentIndex && toIndex >= currentIndex -> currentIndex - 1
            fromIndex > currentIndex && toIndex <= currentIndex -> currentIndex + 1
            else -> currentIndex
        }
        // Keep the three-tier upcoming order invariant (USER_QUEUE -> CONTEXT -> AUTOPLAY)
        // when an item is dragged across section boundaries.
        var placedItem = rawItem
        if (toIndex > currentIndex && currentIndex >= 0) {
            val prevTier = if (toIndex - 1 > currentIndex) _items[toIndex - 1].tier else null
            val nextTier = if (toIndex + 1 < _items.size) _items[toIndex + 1].tier else null
            val adjustedTier = when {
                prevTier != null && nextTier != null && prevTier == nextTier -> prevTier
                prevTier != null && tierRank(rawItem.tier) < tierRank(prevTier) -> prevTier
                nextTier != null && tierRank(rawItem.tier) > tierRank(nextTier) -> nextTier
                else -> rawItem.tier
            }
            if (adjustedTier != rawItem.tier) {
                placedItem = rawItem.copy(
                    tier = adjustedTier,
                    canonicalIndex = if (adjustedTier == QueueTier.CONTEXT) rawItem.canonicalIndex else null,
                )
                _items[toIndex] = placedItem
            }
        }
        if (!shuffleEnabled && (rawItem.tier == QueueTier.CONTEXT || placedItem.tier == QueueTier.CONTEXT)) {
            rebuildCanonicalFromCurrentContext()
        }
    }

    private fun tierRank(tier: QueueTier): Int = when (tier) {
        QueueTier.USER_QUEUE -> 0
        QueueTier.CONTEXT -> 1
        QueueTier.AUTOPLAY -> 2
    }

    fun removeAt(index: Int) {
        if (index !in _items.indices) return
        pendingWrapConsume = false
        val removed = _items.removeAt(index)
        originalOrderKeys = originalOrderKeys.filterNot { it == removed.entryId }
        currentIndex = when {
            _items.isEmpty() -> -1
            index < currentIndex -> currentIndex - 1
            index == currentIndex -> currentIndex.coerceAtMost(_items.lastIndex)
            else -> currentIndex
        }
    }

    /**
     * In-place Shuffle / Unshuffle toggle:
     * - Turning Shuffle ON pins `USER_QUEUE` immediately after the current track, shuffles
     *   upcoming `CONTEXT` with anti-identity protection, and leaves `AUTOPLAY` at the tail.
     *   Played history (`playedInSession`) always stays before the current track. Unplayed
     *   `CONTEXT` stranded before it (the "Earlier in queue" section) is pulled into the
     *   shuffled upcoming only when fewer than two upcoming `CONTEXT` tracks are shuffleable
     *   — otherwise Shuffle would visibly do nothing, e.g. when the current track sits at the
     *   very end of the queue. Mid-queue, earlier tracks keep their place exactly as before.
     * - Turning Shuffle OFF restores canonical collection order around the active track without
     *   resurrecting removed/trimmed history, keeping `USER_QUEUE` pinned and `AUTOPLAY` at tail.
     *   Pulled earlier tracks return to their canonical slots before the current track.
     * - When [preserveImmediateNext] is true (e.g. within 5s of track end or crossfade active),
     *   `currentIndex + 1` is kept in place to avoid tearing down a prebuffered/blending transition.
     */
    fun toggleShuffle(preserveImmediateNext: Boolean = false): Boolean {
        if (!isCanonicalContextValid()) {
            clearCanonicalContext()
        }
        if (shuffleEnabled) {
            restoreFromShuffle(preserveImmediateNext)
        } else {
            applyShuffle(preserveImmediateNext)
        }
        return shuffleEnabled
    }

    fun cycleRepeatMode(): RepeatMode {
        repeatMode = when (repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        return repeatMode
    }

    fun setRepeatMode(mode: RepeatMode) {
        repeatMode = mode
    }

    fun nextIndex(manualSkip: Boolean = false): Int? {
        if (_items.isEmpty() || currentIndex !in _items.indices) return null
        if (repeatMode == RepeatMode.ONE && !manualSkip) return currentIndex
        return when {
            currentIndex + 1 < _items.size -> currentIndex + 1
            repeatMode == RepeatMode.ALL -> 0
            else -> null
        }
    }

    fun previousIndex(): Int? {
        if (_items.isEmpty() || currentIndex !in _items.indices) return null
        return when {
            currentIndex - 1 >= 0 -> currentIndex - 1
            repeatMode == RepeatMode.ALL -> _items.lastIndex
            else -> 0
        }
    }

    /** Pure index move used by automatic transitions, skips, and crossfade handoff. */
    fun selectIndex(index: Int): Song? {
        if (index !in _items.indices) return null
        pendingWrapConsume =
            repeatMode == RepeatMode.ALL &&
                index == 0 &&
                currentIndex > 0 &&
                currentIndex == _items.lastIndex
        if (index != currentIndex) markCurrentPlayed()
        currentIndex = index
        return _items[index].song
    }

    /**
     * Records that the outgoing current entry was actually played this session.
     * Called on every transition away from it (never for a same-index reselect,
     * e.g. Repeat-One), so position alone never fabricates history. The flag
     * lives on the entry itself, so move/remove/shuffle carry it along.
     */
    private fun markCurrentPlayed() {
        val outgoing = _items.getOrNull(currentIndex) ?: return
        if (!outgoing.playedInSession) {
            _items[currentIndex] = outgoing.copy(playedInSession = true)
        }
    }

    /**
     * Ensures upcoming items after [currentIndex] strictly respect
     * `USER_QUEUE -> CONTEXT -> AUTOPLAY` ordering (e.g. after skipping backward into history).
     * Returns `true` if any upcoming item changed position.
     */
    fun normalizeUpcomingTierOrder(): Boolean {
        pendingWrapConsume = false
        if (currentIndex !in _items.indices || currentIndex + 1 >= _items.size) return false
        val upcoming = _items.subList(currentIndex + 1, _items.size).toList()
        val reordered = upcoming.filter { it.tier == QueueTier.USER_QUEUE } +
            upcoming.filter { it.tier == QueueTier.CONTEXT } +
            upcoming.filter { it.tier == QueueTier.AUTOPLAY }
        if (reordered == upcoming) return false
        _items.subList(currentIndex + 1, _items.size).clear()
        _items.addAll(reordered)
        return true
    }

    /**
     * BitChord-exact semantic queue jump when a user taps a row in the Queue panel:
     * - History or same row (`targetIndex <= currentIndex`): pure select.
     * - Upcoming `CONTEXT`: if any `USER_QUEUE` rows were crossed, preserves them pinned right
     *   after the tapped track instead of dropping/bypassing them.
     * - Upcoming `USER_QUEUE`: prunes bypassed `USER_QUEUE` rows before target while preserving
     *   subsequent `USER_QUEUE`, `CONTEXT`, and `AUTOPLAY`.
     * - Upcoming `AUTOPLAY`: promotes tapped track to `CONTEXT` (station pivot), preserves
     *   upcoming `USER_QUEUE` behind it, and drops old context & bypassed autoplay.
     */
    fun jumpToQueueIndex(targetIndex: Int): Song? {
        if (currentIndex !in _items.indices || targetIndex !in _items.indices) return null
        pendingWrapConsume = false
        // Mark before restructuring so the outgoing entry keeps its played flag
        // in whichever history list the branches below rebuild. Bypassed tracks
        // are never marked: they were not played.
        if (targetIndex != currentIndex) markCurrentPlayed()
        if (targetIndex <= currentIndex) {
            currentIndex = targetIndex
            normalizeUpcomingTierOrder()
            return _items[targetIndex].song
        }

        val target = _items[targetIndex]
        when (target.tier) {
            QueueTier.CONTEXT -> {
                val crossedUserQueue = ((currentIndex + 1) until targetIndex)
                    .filter { _items[it].tier == QueueTier.USER_QUEUE }
                if (crossedUserQueue.isEmpty()) {
                    currentIndex = targetIndex
                    return _items[targetIndex].song
                }
                val precedingHistory = _items.subList(0, currentIndex + 1).toList()
                val bypassedContext = ((currentIndex + 1) until targetIndex)
                    .filter { _items[it].tier == QueueTier.CONTEXT }
                    .map { _items[it] }
                val followingUserQueue = ((targetIndex + 1) until _items.size)
                    .filter { _items[it].tier == QueueTier.USER_QUEUE }
                    .map { _items[it] }
                val allUpcomingUserQueue = crossedUserQueue.map { _items[it] } + followingUserQueue
                val followingContext = ((targetIndex + 1) until _items.size)
                    .filter { _items[it].tier == QueueTier.CONTEXT }
                    .map { _items[it] }
                val followingAutoplay = ((targetIndex + 1) until _items.size)
                    .filter { _items[it].tier == QueueTier.AUTOPLAY }
                    .map { _items[it] }

                _items.clear()
                _items.addAll(precedingHistory)
                _items.addAll(bypassedContext)
                _items.add(target)
                _items.addAll(allUpcomingUserQueue)
                _items.addAll(followingContext)
                _items.addAll(followingAutoplay)
                currentIndex = precedingHistory.size + bypassedContext.size
            }

            QueueTier.USER_QUEUE -> {
                val history = _items.subList(0, currentIndex + 1).toList()
                val subsequentUserQueue = ((targetIndex + 1) until _items.size)
                    .filter { _items[it].tier == QueueTier.USER_QUEUE }
                    .map { _items[it] }
                val upcomingContext = ((currentIndex + 1) until _items.size)
                    .filter { _items[it].tier == QueueTier.CONTEXT }
                    .map { _items[it] }
                val upcomingAutoplay = ((currentIndex + 1) until _items.size)
                    .filter { _items[it].tier == QueueTier.AUTOPLAY }
                    .map { _items[it] }

                _items.clear()
                _items.addAll(history)
                _items.add(target)
                _items.addAll(subsequentUserQueue)
                _items.addAll(upcomingContext)
                _items.addAll(upcomingAutoplay)
                currentIndex = history.size
            }

            QueueTier.AUTOPLAY -> {
                val history = _items.subList(0, currentIndex + 1).toList()
                val promotedTarget = target.copy(tier = QueueTier.CONTEXT, canonicalIndex = null)
                val preservedUserQueue = ((currentIndex + 1) until _items.size)
                    .filter { _items[it].tier == QueueTier.USER_QUEUE }
                    .map { _items[it] }
                val subsequentAutoplay = ((targetIndex + 1) until _items.size)
                    .filter { _items[it].tier == QueueTier.AUTOPLAY }
                    .map { _items[it] }

                clearCanonicalContext()
                _items.clear()
                _items.addAll(history)
                _items.add(promotedTarget)
                _items.addAll(preservedUserQueue)
                _items.addAll(subsequentAutoplay)
                currentIndex = history.size
            }
        }
        return _items.getOrNull(currentIndex)?.song
    }

    // ---- Internal Shuffle / Canonical Context Helpers ----

    private fun applyShuffle(preserveImmediateNext: Boolean) {
        originalOrderKeys = _items.map { it.entryId }

        if (currentIndex !in _items.indices) {
            shuffleEnabled = true
            return
        }

        if (canonicalSize == 0) {
            rebuildCanonicalFromCurrentContext()
        }

        val cur = currentIndex
        val currentEntry = _items[cur]
        // The imminent next track stays exactly where it is; it is excluded
        // from the shuffleable pool below just like before.
        val pinnedNext = if (preserveImmediateNext) _items.getOrNull(cur + 1) else null
        val upcoming = _items.subList(cur + 1, _items.size)
            .filter { it.entryId != pinnedNext?.entryId }
        val userQueue = upcoming.filter { it.tier == QueueTier.USER_QUEUE }
        val upcomingContext = upcoming.filter { it.tier == QueueTier.CONTEXT }
        val autoplay = upcoming.filter { it.tier == QueueTier.AUTOPLAY }

        // Shuffle must never appear dead: with fewer than two shuffleable
        // upcoming CONTEXT tracks (current track at/near the queue end, or
        // only USER_QUEUE/AUTOPLAY ahead), pull unplayed CONTEXT stranded
        // before the current track into the shuffled upcoming. Played
        // history and non-CONTEXT entries before the current track stay put,
        // and mid-queue (two or more shuffleable) nothing is pulled, so the
        // established history semantics are unchanged there.
        val before = _items.subList(0, cur).toList()
        val pulledEarlier = if (upcomingContext.size < 2) {
            before.filter { it.tier == QueueTier.CONTEXT && !it.playedInSession }
        } else {
            emptyList()
        }
        val pulledIds = pulledEarlier.mapTo(HashSet()) { it.entryId }
        val history = before.filter { it.entryId !in pulledIds }

        // Anti-identity is judged against the pre-shuffle relative order of
        // the whole shuffleable pool (pulled earlier tracks came first).
        val contextPool = pulledEarlier + upcomingContext
        val shuffledContext = if (contextPool.size > 1) {
            avoidIdentityShuffle(contextPool, contextPool.shuffled(random))
        } else {
            contextPool
        }

        _items.clear()
        _items.addAll(history)
        _items.add(currentEntry)
        if (pinnedNext != null) _items.add(pinnedNext)
        _items.addAll(userQueue)
        _items.addAll(shuffledContext)
        _items.addAll(autoplay)
        currentIndex = history.size
        shuffleEnabled = true
    }

    private fun restoreFromShuffle(preserveImmediateNext: Boolean) {
        val cur = currentIndex
        if (cur !in _items.indices || _items.size <= 1) {
            originalOrderKeys = emptyList()
            shuffleEnabled = false
            return
        }

        val currentEntry = _items[cur]
        val isCurrentContext = currentEntry.tier == QueueTier.CONTEXT
        var resolvedCanonical: Int? = null

        if (isCurrentContext) {
            resolvedCanonical = resolveCanonicalIndex(currentEntry)
        } else {
            for (i in (cur - 1) downTo 0) {
                val entry = _items[i]
                if (entry.tier == QueueTier.CONTEXT) {
                    val cIdx = resolveCanonicalIndex(entry)
                    if (cIdx != null) {
                        resolvedCanonical = cIdx
                        break
                    }
                }
            }
            if (resolvedCanonical == null) {
                for (i in (cur + 1) until _items.size) {
                    val entry = _items[i]
                    if (entry.tier == QueueTier.CONTEXT) {
                        val cIdx = resolveCanonicalIndex(entry)
                        if (cIdx != null) {
                            resolvedCanonical = cIdx - 1
                            break
                        }
                    }
                }
            }
        }

        if (resolvedCanonical == null || canonicalSize == 0) {
            // Ad-hoc / radio fallback: restore upcoming strictly forward after current
            val from = if (preserveImmediateNext) cur + 2 else cur + 1
            if (from < _items.size) {
                val upcoming = _items.subList(from, _items.size).toList()
                val anchorKey = if (preserveImmediateNext) _items[cur + 1].entryId else currentEntry.entryId
                val restoredIndices = restoreForwardOrder(
                    upcomingKeys = upcoming.map { it.entryId },
                    originalKeys = originalOrderKeys,
                    anchorKey = anchorKey,
                )
                val sectioned = restoredIndices.filter { upcoming[it].tier == QueueTier.USER_QUEUE } +
                    restoredIndices.filter { upcoming[it].tier == QueueTier.CONTEXT } +
                    restoredIndices.filter { upcoming[it].tier == QueueTier.AUTOPLAY }
                val reordered = sectioned.map { upcoming[it] }
                _items.subList(from, _items.size).clear()
                _items.addAll(reordered)
            }
            originalOrderKeys = emptyList()
            shuffleEnabled = false
            return
        }

        val existingByCanonical = HashMap<Int, QueueItem>()
        val unplacedHistory = ArrayList<QueueItem>()
        val unplacedUpcoming = ArrayList<QueueItem>()

        for (i in _items.indices) {
            if (i == cur) continue
            val entry = _items[i]
            if (entry.tier == QueueTier.CONTEXT) {
                val idx = resolveCanonicalIndex(entry)
                if (idx != null && idx in 0 until canonicalSize && !existingByCanonical.containsKey(idx)) {
                    existingByCanonical[idx] = entry
                } else if (i < cur) {
                    unplacedHistory += entry
                } else {
                    unplacedUpcoming += entry
                }
            }
        }

        val precedingRange = if (isCurrentContext) {
            0 until resolvedCanonical
        } else {
            0 until (resolvedCanonical + 1).coerceAtLeast(0)
        }
        val followingRange = (resolvedCanonical + 1).coerceAtLeast(0) until canonicalSize

        val precedingContext = unplacedHistory + precedingRange.mapNotNull { existingByCanonical[it] }
        val followingContext = followingRange.mapNotNull { existingByCanonical[it] } + unplacedUpcoming
        val historyUserQueue = _items.subList(0, cur).filter { it.tier == QueueTier.USER_QUEUE }
        val historyAutoplay = _items.subList(0, cur).filter { it.tier == QueueTier.AUTOPLAY }
        val upcomingUserQueue = _items.subList(cur + 1, _items.size).filter { it.tier == QueueTier.USER_QUEUE }
        val upcomingAutoplay = _items.subList(cur + 1, _items.size).filter { it.tier == QueueTier.AUTOPLAY }

        if (preserveImmediateNext && cur + 1 < _items.size) {
            val nextEntry = _items[cur + 1]
            val nextId = nextEntry.entryId
            val cleanHistory = historyUserQueue + precedingContext.filter { it.entryId != nextId } + historyAutoplay
            val cleanUpcoming = upcomingUserQueue.filter { it.entryId != nextId } +
                followingContext.filter { it.entryId != nextId } +
                upcomingAutoplay.filter { it.entryId != nextId }

            _items.clear()
            _items.addAll(cleanHistory)
            _items.add(currentEntry)
            _items.add(nextEntry)
            _items.addAll(cleanUpcoming)
            currentIndex = cleanHistory.size
        } else {
            val newHistory = historyUserQueue + precedingContext + historyAutoplay
            val newUpcoming = upcomingUserQueue + followingContext + upcomingAutoplay

            _items.clear()
            _items.addAll(newHistory)
            _items.add(currentEntry)
            _items.addAll(newUpcoming)
            currentIndex = newHistory.size
        }

        originalOrderKeys = emptyList()
        shuffleEnabled = false
    }

    private fun findUserQueueTailInsertionIndex(): Int {
        if (_items.isEmpty()) return 0
        val start = (currentIndex + 1).coerceIn(0, _items.size)
        for (i in start until _items.size) {
            if (_items[i].tier != QueueTier.USER_QUEUE) return i
        }
        return _items.size
    }

    private fun recordCanonicalContext(contextItems: List<QueueItem>) {
        canonicalByEntryId = HashMap(contextItems.size)
        canonicalByVideoId = HashMap(contextItems.size)
        contextItems.forEachIndexed { idx, item ->
            canonicalByEntryId[item.entryId] = idx
            canonicalByVideoId.putIfAbsent(item.song.videoId, idx)
        }
        canonicalSize = contextItems.size
    }

    private fun rebuildCanonicalFromCurrentContext() {
        var idx = 0
        val byEntry = HashMap<String, Int>()
        val byVideo = HashMap<String, Int>()
        for (i in _items.indices) {
            val item = _items[i]
            if (item.tier == QueueTier.CONTEXT) {
                val stamped = item.copy(canonicalIndex = idx)
                _items[i] = stamped
                byEntry[stamped.entryId] = idx
                byVideo.putIfAbsent(stamped.song.videoId, idx)
                idx++
            }
        }
        canonicalByEntryId = byEntry
        canonicalByVideoId = byVideo
        canonicalSize = idx
    }

    private fun clearCanonicalContext() {
        canonicalByEntryId.clear()
        canonicalByVideoId.clear()
        canonicalSize = 0
    }

    private fun isCanonicalContextValid(): Boolean {
        if (canonicalSize == 0) return false
        val current = currentItem ?: return true
        if (current.tier != QueueTier.CONTEXT) return true
        return current.canonicalIndex != null ||
            canonicalByEntryId.containsKey(current.entryId) ||
            canonicalByVideoId.containsKey(current.song.videoId)
    }

    private fun resolveCanonicalIndex(item: QueueItem): Int? {
        item.canonicalIndex?.takeIf { it >= 0 }?.let { return it }
        canonicalByEntryId[item.entryId]?.let { return it }
        return canonicalByVideoId[item.song.videoId]
    }

    private fun <T> avoidIdentityShuffle(original: List<T>, shuffled: List<T>): List<T> {
        if (original.size <= 1 || shuffled != original) return shuffled
        return shuffled.drop(1) + shuffled.first()
    }

    private fun newEntryId(): String = UUID.randomUUID().toString()

    companion object {
        /**
         * Restores [upcomingKeys] strictly forward after [anchorKey] using [originalKeys]
         * without wrapping around to already-played history.
         */
        internal fun restoreForwardOrder(
            upcomingKeys: List<String>,
            originalKeys: List<String>,
            anchorKey: String?,
        ): List<Int> {
            val positions = HashMap<String, ArrayDeque<Int>>(upcomingKeys.size)
            upcomingKeys.forEachIndexed { index, key ->
                positions.getOrPut(key) { ArrayDeque() }.addLast(index)
            }
            val placed = BooleanArray(upcomingKeys.size)
            val out = ArrayList<Int>(upcomingKeys.size)

            val anchorIdx = if (anchorKey != null) originalKeys.indexOf(anchorKey) else -1
            val searchOrder: Iterable<String> = if (anchorIdx in originalKeys.indices) {
                originalKeys.subList(anchorIdx + 1, originalKeys.size)
            } else {
                originalKeys
            }

            for (key in searchOrder) {
                val index = positions[key]?.removeFirstOrNull() ?: continue
                placed[index] = true
                out += index
            }
            for (index in upcomingKeys.indices) {
                if (!placed[index]) out += index
            }
            return out
        }
    }
}
