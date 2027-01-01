package com.music.musica.data.download

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import java.util.TreeSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock

/**
 * LRU [CacheEvictor] whose ceiling can change at runtime without reopening [SimpleCache].
 * Also shields track opening spans (within [headBytes]) up to [headBudgetBytes] so normal
 * playback tails do not evict cached track headers prematurely.
 */
@UnstableApi
class DynamicLruCacheEvictor(
    @Volatile var maxBytes: Long,
    private val headBytes: Long = DEFAULT_HEAD_BYTES,
    private val headBudgetBytes: Long = DEFAULT_HEAD_BUDGET_BYTES,
) : CacheEvictor {

    private val lock = Any()
    private val evictLock = ReentrantLock()
    private val evictRequested = AtomicBoolean(false)
    private val pendingRequiredSpace = AtomicLong(0L)
    private val leastRecentlyUsed = TreeSet<CacheSpan>(::compareSpans)
    private val protectedHeads = TreeSet<CacheSpan>(::compareSpans)
    private val liveSpans = HashSet<CacheSpan>()
    private val spanCountsByKey = ConcurrentHashMap<String, AtomicInteger>()
    private var protectedSize = 0L
    private var currentSize = 0L

    /** Lock-free O(1) presence query safe to call from the Main thread without acquiring SimpleCache's monitor. */
    fun containsKey(key: String): Boolean = (spanCountsByKey[key]?.get() ?: 0) > 0

    private fun isHead(span: CacheSpan): Boolean = span.position < headBytes

    override fun requiresCacheSpanTouches(): Boolean = true

    override fun onCacheInitialized() = Unit

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        if (length != C.LENGTH_UNSET.toLong()) {
            evictCache(cache, length, waitForLock = false)
        }
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        synchronized(lock) {
            if (!liveSpans.add(span)) return
            spanCountsByKey.computeIfAbsent(span.key) { AtomicInteger(0) }.incrementAndGet()
            val effectiveHeadBudget = headBudgetBytes.coerceAtMost(maxBytes.coerceAtLeast(0L))
            if (isHead(span) && span.length <= effectiveHeadBudget) {
                while (protectedSize + span.length > effectiveHeadBudget && protectedHeads.isNotEmpty()) {
                    val oldestHead = protectedHeads.pollFirst() ?: break
                    protectedSize = (protectedSize - oldestHead.length).coerceAtLeast(0L)
                    leastRecentlyUsed.add(oldestHead)
                }
                if (protectedSize + span.length <= effectiveHeadBudget) {
                    protectedHeads.add(span)
                    protectedSize += span.length
                } else {
                    leastRecentlyUsed.add(span)
                }
            } else {
                leastRecentlyUsed.add(span)
            }
            currentSize += span.length
        }
        evictCache(cache, 0L, waitForLock = false)
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        synchronized(lock) {
            if (!liveSpans.remove(span)) return
            spanCountsByKey[span.key]?.let { count ->
                if (count.decrementAndGet() <= 0) {
                    spanCountsByKey.remove(span.key, count)
                }
            }
            if (protectedHeads.remove(span)) {
                protectedSize = (protectedSize - span.length).coerceAtLeast(0L)
            } else {
                leastRecentlyUsed.remove(span)
            }
            currentSize = (currentSize - span.length).coerceAtLeast(0L)
        }
    }

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        onSpanRemoved(cache, oldSpan)
        onSpanAdded(cache, newSpan)
    }

    /** Immediately trims the cache (and protected head budget) if [maxBytes] was lowered by the user. */
    fun applyNow(cache: Cache) {
        synchronized(lock) {
            val effectiveHeadBudget = headBudgetBytes.coerceAtMost(maxBytes.coerceAtLeast(0L))
            while (protectedSize > effectiveHeadBudget && protectedHeads.isNotEmpty()) {
                val oldestHead = protectedHeads.pollFirst() ?: break
                protectedSize = (protectedSize - oldestHead.length).coerceAtLeast(0L)
                leastRecentlyUsed.add(oldestHead)
            }
            // Re-promote surviving head spans if budget grew or locked heads were previously demoted.
            if (protectedSize < effectiveHeadBudget && leastRecentlyUsed.isNotEmpty()) {
                val eligibleHeads = leastRecentlyUsed.descendingIterator()
                val toPromote = ArrayList<CacheSpan>()
                var projected = protectedSize
                while (eligibleHeads.hasNext()) {
                    val span = eligibleHeads.next()
                    if (isHead(span) && projected + span.length <= effectiveHeadBudget) {
                        toPromote.add(span)
                        projected += span.length
                    }
                }
                for (span in toPromote) {
                    if (leastRecentlyUsed.remove(span)) {
                        protectedHeads.add(span)
                        protectedSize += span.length
                    }
                }
            }
        }
        evictCache(cache, 0L, waitForLock = true)
    }

    /**
     * Serializes eviction passes so parallel callers (e.g. [applyNow] alongside [onSpanAdded])
     * never observe an artificially empty [leastRecentlyUsed] set and drain [protectedHeads].
     *
     * Internal Media3 callbacks ([waitForLock] = false) hold `SimpleCache`'s monitor and use
     * non-blocking `tryLock()` + handoff flags so they can never deadlock against external
     * [applyNow] calls that acquire `SimpleCache`'s monitor inside `cache.removeSpan(...)`.
     */
    private fun evictCache(cache: Cache, requiredSpace: Long, waitForLock: Boolean) {
        var localRequiredSpace = requiredSpace
        while (true) {
            if (waitForLock) {
                evictLock.lock()
            } else if (!evictLock.tryLock()) {
                if (localRequiredSpace > 0L) {
                    pendingRequiredSpace.accumulateAndGet(localRequiredSpace, ::maxOf)
                }
                evictRequested.set(true)
                if (!evictLock.tryLock()) return
            }
            try {
                var space = maxOf(localRequiredSpace, pendingRequiredSpace.getAndSet(0L))
                localRequiredSpace = 0L
                evictRequested.set(false)
                do {
                    evictPass(cache, space)
                    space = pendingRequiredSpace.getAndSet(0L)
                } while (evictRequested.getAndSet(false) || space > 0L)
            } finally {
                evictLock.unlock()
            }
            if (!evictRequested.get() && pendingRequiredSpace.get() <= 0L) return
        }
    }

    private fun evictPass(cache: Cache, requiredSpace: Long) {
        val limit = maxBytes.coerceAtLeast(0L)
        var maxIterations = synchronized(lock) {
            (liveSpans.size * 2 + 64).coerceAtLeast(MIN_EVICT_ITERATIONS)
        }
        val skippedLru = ArrayList<CacheSpan>()
        val skippedProtected = ArrayList<CacheSpan>()
        try {
            while (maxIterations-- > 0) {
                val picked: Pair<CacheSpan, Boolean> = synchronized(lock) {
                    if (currentSize + requiredSpace <= limit) return
                    if (leastRecentlyUsed.isNotEmpty()) {
                        leastRecentlyUsed.first() to false
                    } else {
                        val oldestHead = protectedHeads.pollFirst() ?: return
                        protectedSize = (protectedSize - oldestHead.length).coerceAtLeast(0L)
                        leastRecentlyUsed.add(oldestHead)
                        oldestHead to true
                    }
                }
                val (candidate, wasProtectedHead) = picked
                try {
                    cache.removeSpan(candidate)
                } catch (_: Cache.CacheException) {
                    // Span could not be evicted (e.g. transient I/O or lock); skip for this pass
                } catch (_: RuntimeException) {
                    // Defensive catch so a single faulty span never aborts the entire trim pass
                }
                val removed = synchronized(lock) {
                    if (candidate !in liveSpans) {
                        true
                    } else {
                        // Span is currently locked by an active reader; set aside for this pass
                        if (leastRecentlyUsed.remove(candidate)) {
                            if (wasProtectedHead) {
                                skippedProtected.add(candidate)
                            } else {
                                skippedLru.add(candidate)
                            }
                        }
                        false
                    }
                }
                if (!removed && synchronized(lock) { leastRecentlyUsed.isEmpty() && protectedHeads.isEmpty() }) {
                    return
                }
            }
        } finally {
            if (skippedLru.isNotEmpty() || skippedProtected.isNotEmpty()) {
                synchronized(lock) {
                    val effectiveHeadBudget = headBudgetBytes.coerceAtMost(maxBytes.coerceAtLeast(0L))
                    for (span in skippedProtected) {
                        if (span in liveSpans) {
                            if (isHead(span) && protectedSize + span.length <= effectiveHeadBudget) {
                                protectedHeads.add(span)
                                protectedSize += span.length
                            } else {
                                leastRecentlyUsed.add(span)
                            }
                        }
                    }
                    for (span in skippedLru) {
                        // Only re-insert spans that were NOT concurrently removed by onSpanRemoved
                        if (span in liveSpans) {
                            leastRecentlyUsed.add(span)
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val DEFAULT_HEAD_BYTES = 2L * 1024L * 1024L
        const val DEFAULT_HEAD_BUDGET_BYTES = 48L * 1024L * 1024L
        const val MIN_EVICT_ITERATIONS = 2_048

        fun compareSpans(lhs: CacheSpan, rhs: CacheSpan): Int {
            val delta = lhs.lastTouchTimestamp - rhs.lastTouchTimestamp
            return when {
                delta == 0L -> lhs.compareTo(rhs)
                delta < 0L -> -1
                else -> 1
            }
        }
    }
}
