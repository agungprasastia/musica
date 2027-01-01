package com.music.musica.data.download

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

@OptIn(UnstableApi::class)
class DynamicLruCacheEvictorTest {

    private fun span(
        key: String,
        position: Long,
        length: Long,
        touchedAt: Long,
    ): CacheSpan = CacheSpan(key, position, length, touchedAt, File("$key-$position"))

    private fun fakeCache(evictor: DynamicLruCacheEvictor, removed: MutableList<CacheSpan>): Cache {
        lateinit var proxy: Cache
        proxy = Proxy.newProxyInstance(
            Cache::class.java.classLoader,
            arrayOf(Cache::class.java),
        ) { _, method, args ->
            when (method.name) {
                "removeSpan" -> {
                    val s = args[0] as CacheSpan
                    removed.add(s)
                    evictor.onSpanRemoved(proxy, s)
                    null
                }
                else -> throw UnsupportedOperationException("Unexpected Cache method: ${method.name}")
            }
        } as Cache
        return proxy
    }

    @Test
    fun loweringMaxBytesAndCallingApplyNowEvictsOldestNonHeadSpansFirst() {
        val evictor = DynamicLruCacheEvictor(
            maxBytes = 100L,
            headBytes = 10L,
            headBudgetBytes = 25L,
        )
        val removed = mutableListOf<CacheSpan>()
        val cache = fakeCache(evictor, removed)

        val head1 = span("trackA", position = 0L, length = 20L, touchedAt = 1L)
        val tail1 = span("trackA", position = 20L, length = 30L, touchedAt = 2L)
        val tail2 = span("trackB", position = 20L, length = 30L, touchedAt = 3L)

        evictor.onSpanAdded(cache, head1)
        evictor.onSpanAdded(cache, tail1)
        evictor.onSpanAdded(cache, tail2)
        assertTrue(removed.isEmpty())

        // Lower ceiling from 100 -> 50: must evict oldest tail (tail1) while keeping protected head1
        evictor.maxBytes = 50L
        evictor.applyNow(cache)

        assertEquals(listOf(tail1), removed)
        assertFalse(head1 in removed)
    }

    @Test
    fun loweringMaxBytesBelowProtectedHeadsReleasesOldestProtectedHead() {
        val evictor = DynamicLruCacheEvictor(
            maxBytes = 100L,
            headBytes = 10L,
            headBudgetBytes = 25L,
        )
        val removed = mutableListOf<CacheSpan>()
        val cache = fakeCache(evictor, removed)

        val headOld = span("old", position = 0L, length = 12L, touchedAt = 10L)
        val headNew = span("new", position = 0L, length = 12L, touchedAt = 20L)

        evictor.onSpanAdded(cache, headOld)
        evictor.onSpanAdded(cache, headNew)
        assertTrue(removed.isEmpty())

        // Lower ceiling below combined protected heads -> oldest protected head must be evicted
        evictor.maxBytes = 12L
        evictor.applyNow(cache)

        assertEquals(listOf(headOld), removed)
    }

    @Test
    fun onStartFileEvictsRoomForIncomingWrite() {
        val evictor = DynamicLruCacheEvictor(
            maxBytes = 50L,
            headBytes = 0L,
            headBudgetBytes = 0L,
        )
        val removed = mutableListOf<CacheSpan>()
        val cache = fakeCache(evictor, removed)

        val s1 = span("a", position = 0L, length = 20L, touchedAt = 1L)
        val s2 = span("b", position = 0L, length = 20L, touchedAt = 2L)
        evictor.onSpanAdded(cache, s1)
        evictor.onSpanAdded(cache, s2)

        evictor.onStartFile(cache, "c", 0L, 25L)

        assertEquals(listOf(s1), removed)
    }

    @Test
    fun evictCacheTerminatesWhenCacheDoesNotRemoveSpan() {
        val evictor = DynamicLruCacheEvictor(
            maxBytes = 10L,
            headBytes = 0L,
            headBudgetBytes = 0L,
        )
        var calls = 0
        val stubbornCache = Proxy.newProxyInstance(
            Cache::class.java.classLoader,
            arrayOf(Cache::class.java),
        ) { _, method, _ ->
            if (method.name == "removeSpan") {
                calls++
                null // intentionally does NOT invoke evictor.onSpanRemoved
            } else {
                throw UnsupportedOperationException(method.name)
            }
        } as Cache

        evictor.onSpanAdded(stubbornCache, span("stuck", position = 0L, length = 30L, touchedAt = 1L))
        assertEquals(1, calls)
    }

    @Test
    fun lockedSpanSkippedDuringEvictionRemainsTrackedOnceUnlocked() {
        val evictor = DynamicLruCacheEvictor(
            maxBytes = 25L,
            headBytes = 0L,
            headBudgetBytes = 0L,
        )
        var locked = true
        val removed = mutableListOf<CacheSpan>()
        lateinit var proxy: Cache
        proxy = Proxy.newProxyInstance(
            Cache::class.java.classLoader,
            arrayOf(Cache::class.java),
        ) { _, method, args ->
            if (method.name == "removeSpan") {
                val s = args[0] as CacheSpan
                if (!locked) {
                    removed.add(s)
                    evictor.onSpanRemoved(proxy, s)
                }
                null
            } else {
                throw UnsupportedOperationException("Unexpected Cache method: ${method.name}")
            }
        } as Cache

        val s1 = span("locked_track", position = 0L, length = 30L, touchedAt = 1L)
        evictor.onSpanAdded(proxy, s1)
        assertTrue(removed.isEmpty())

        // Once unlocked, subsequent applyNow must still know about s1 and evict it
        locked = false
        evictor.applyNow(proxy)
        assertEquals(listOf(s1), removed)
    }

    @Test
    fun concurrentExternalRemovalDuringEvictionDoesNotReinsertGhostSpan() {
        val evictor = DynamicLruCacheEvictor(
            maxBytes = 25L,
            headBytes = 0L,
            headBudgetBytes = 0L,
        )
        val removed = mutableListOf<CacheSpan>()
        lateinit var proxy: Cache
        var externallyRemovedDuringCall = false
        proxy = Proxy.newProxyInstance(
            Cache::class.java.classLoader,
            arrayOf(Cache::class.java),
        ) { _, method, args ->
            if (method.name == "removeSpan") {
                val s = args[0] as CacheSpan
                if (!externallyRemovedDuringCall) {
                    // Simulate another thread deleting the span while removeSpan is in flight,
                    // followed by removeSpan throwing/failing without re-invoking onSpanRemoved.
                    externallyRemovedDuringCall = true
                    evictor.onSpanRemoved(proxy, s)
                } else {
                    removed.add(s)
                    evictor.onSpanRemoved(proxy, s)
                }
                null
            } else {
                throw UnsupportedOperationException("Unexpected Cache method: ${method.name}")
            }
        } as Cache

        val s1 = span("ghost_race", position = 0L, length = 30L, touchedAt = 1L)
        evictor.onSpanAdded(proxy, s1)

        // A subsequent applyNow must NOT try to evict s1 again as a ghost entry
        evictor.applyNow(proxy)
        assertTrue("Externally removed span must not be re-inserted as a ghost entry: $removed", removed.isEmpty())
    }

    @Test
    fun applyNow_evictsMoreThan2048SpansWhenCeilingLoweredDramatically() {
        val totalSpans = 2_600
        val evictor = DynamicLruCacheEvictor(
            maxBytes = 10_000L,
            headBytes = 0L,
            headBudgetBytes = 0L,
        )
        val removed = mutableListOf<CacheSpan>()
        val cache = fakeCache(evictor, removed)

        for (i in 1..totalSpans) {
            evictor.onSpanAdded(cache, span("k$i", position = 0L, length = 1L, touchedAt = i.toLong()))
        }
        assertTrue(removed.isEmpty())

        // Lower ceiling from 10_000 -> 100 (requires evicting 2_500 spans, exceeding old 2_048 hard cap)
        evictor.maxBytes = 100L
        evictor.applyNow(cache)

        assertEquals(2_500, removed.size)
    }

    @Test
    fun evictCache_catchesCacheExceptionAndContinuesEvictingRemainingSpans() {
        val evictor = DynamicLruCacheEvictor(
            maxBytes = 100L,
            headBytes = 0L,
            headBudgetBytes = 0L,
        )
        val removed = mutableListOf<CacheSpan>()
        lateinit var proxy: Cache
        proxy = Proxy.newProxyInstance(
            Cache::class.java.classLoader,
            arrayOf(Cache::class.java),
        ) { _, method, args ->
            if (method.name == "removeSpan") {
                val s = args[0] as CacheSpan
                if (s.key == "failing_span") {
                    throw Cache.CacheException("Simulated disk error")
                }
                removed.add(s)
                evictor.onSpanRemoved(proxy, s)
                null
            } else {
                throw UnsupportedOperationException("Unexpected Cache method: ${method.name}")
            }
        } as Cache

        val bad = span("failing_span", position = 0L, length = 40L, touchedAt = 1L)
        val good = span("good_span", position = 0L, length = 40L, touchedAt = 2L)
        evictor.onSpanAdded(proxy, bad)
        evictor.onSpanAdded(proxy, good)

        evictor.maxBytes = 50L
        evictor.applyNow(proxy)

        assertEquals(listOf(good), removed)
    }

    @Test
    fun protectedHeadLockedDuringEvictionRemainsProtectedWhenUnlockedLater() {
        val evictor = DynamicLruCacheEvictor(
            maxBytes = 50L,
            headBytes = 10L,
            headBudgetBytes = 25L,
        )
        var headLocked = true
        val removed = mutableListOf<CacheSpan>()
        lateinit var proxy: Cache
        proxy = Proxy.newProxyInstance(
            Cache::class.java.classLoader,
            arrayOf(Cache::class.java),
        ) { _, method, args ->
            if (method.name == "removeSpan") {
                val s = args[0] as CacheSpan
                if (s.key == "head_a" && headLocked) {
                    return@newProxyInstance null
                }
                removed.add(s)
                evictor.onSpanRemoved(proxy, s)
                null
            } else {
                throw UnsupportedOperationException(method.name)
            }
        } as Cache

        val headA = span("head_a", position = 0L, length = 20L, touchedAt = 1L)
        evictor.onSpanAdded(proxy, headA)

        // Attempt to shrink below headA while headA is locked; skipped protected head is restored cleanly
        evictor.maxBytes = 10L
        evictor.applyNow(proxy)
        assertTrue(removed.isEmpty())

        // Restore ceiling and add a tail; when trimming to 30, tail must be evicted before headA
        headLocked = false
        evictor.maxBytes = 50L
        val tailB = span("tail_b", position = 20L, length = 20L, touchedAt = 2L)
        evictor.onSpanAdded(proxy, tailB)
        evictor.maxBytes = 25L
        evictor.applyNow(proxy)
        assertEquals(listOf(tailB), removed)
    }

    @Test
    fun saturatedHeadBudgetDemotesOldestHeadAndTracksLockFreeKeyPresence() {
        val evictor = DynamicLruCacheEvictor(
            maxBytes = 30L,
            headBytes = 100L,
            headBudgetBytes = 20L,
        )
        val removed = mutableListOf<CacheSpan>()
        val cache = fakeCache(evictor, removed)

        val head1 = span("old_head", position = 0L, length = 10L, touchedAt = 1L)
        val head2 = span("mid_head", position = 0L, length = 10L, touchedAt = 2L)
        val head3 = span("new_head", position = 0L, length = 10L, touchedAt = 3L)
        val head4 = span("newest_head", position = 0L, length = 10L, touchedAt = 4L)

        evictor.onSpanAdded(cache, head1)
        evictor.onSpanAdded(cache, head2)
        evictor.onSpanAdded(cache, head3)
        assertTrue(evictor.containsKey("old_head"))
        assertTrue(evictor.containsKey("new_head"))

        // Adding head4 exceeds maxBytes=30; old_head (demoted from protectedHeads) must be evicted, NOT new_head
        evictor.onSpanAdded(cache, head4)
        assertEquals(listOf(head1), removed)
        assertTrue(!evictor.containsKey("old_head"))
        assertTrue(evictor.containsKey("newest_head"))

        // Removing an already-absent span must be a safe no-op
        evictor.onSpanRemoved(cache, head1)
        assertTrue(evictor.containsKey("newest_head"))
    }
}
