package com.music.musica.data.stream

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PoTokenWebViewProviderTest {

    private class FakePoTokenMinter(
        val id: Int,
        private val onMint: suspend (String) -> String = { ident -> "tok_${id}_$ident" },
    ) : PoTokenMinter {
        override var isExpired: Boolean = false
        override var isDead: Boolean = false
        var closed: Boolean = false
            private set

        override suspend fun mint(identifier: String): String = onMint(identifier)

        override fun close() {
            closed = true
        }
    }

    @Test
    fun idleTimeout_evictsMinterAndRecreatesTransparentlyOnNextRequest() = runTest {
        val created = mutableListOf<FakePoTokenMinter>()
        val provider = PoTokenWebViewProvider(
            minterFactory = {
                FakePoTokenMinter(created.size + 1).also { created += it }
            },
            idleTimeoutMs = 10_000L,
            idleScope = backgroundScope,
        )

        val first = provider.getPoToken(videoId = "vid1", visitorData = "visitorA", cookie = null)
        assertNotNull(first)
        assertEquals("tok_1_visitorA", first!!.playerRequestToken)
        assertEquals("tok_1_vid1", first.streamingDataToken)
        assertEquals(1, created.size)
        assertFalse(created[0].closed)

        advanceTimeBy(9_999L)
        runCurrent()
        assertFalse(created[0].closed)

        advanceTimeBy(1L)
        runCurrent()
        assertTrue(created[0].closed)

        val second = provider.getPoToken(videoId = "vid2", visitorData = "visitorA", cookie = null)
        assertNotNull(second)
        assertEquals(2, created.size)
        assertEquals("tok_2_visitorA", second!!.playerRequestToken)
        assertEquals("tok_2_vid2", second.streamingDataToken)
        assertFalse(created[1].closed)

        provider.close()
        assertTrue(created[1].closed)
    }

    @Test
    fun subsequentMint_resetsIdleEvictionTimer() = runTest {
        val created = mutableListOf<FakePoTokenMinter>()
        val provider = PoTokenWebViewProvider(
            minterFactory = {
                FakePoTokenMinter(created.size + 1).also { created += it }
            },
            idleTimeoutMs = 10_000L,
            idleScope = backgroundScope,
        )

        assertNotNull(provider.getPoToken(videoId = "vid1", visitorData = "visitorA", cookie = null))
        advanceTimeBy(6_000L)
        runCurrent()
        assertFalse(created[0].closed)

        val second = provider.getPoToken(videoId = "vid2", visitorData = "visitorA", cookie = null)
        assertNotNull(second)
        assertEquals(1, created.size)
        assertEquals("tok_1_vid2", second!!.streamingDataToken)

        // 9.999s after the second mint (> 15s since first mint): minter must still be alive.
        advanceTimeBy(9_999L)
        runCurrent()
        assertFalse(created[0].closed)

        advanceTimeBy(1L)
        runCurrent()
        assertTrue(created[0].closed)
    }

    @Test
    fun inFlightMint_preventsEvictionAndEvictsAfterCompletion() = runTest {
        val gate = CompletableDeferred<String>()
        val created = mutableListOf<FakePoTokenMinter>()
        val provider = PoTokenWebViewProvider(
            minterFactory = {
                val id = created.size + 1
                FakePoTokenMinter(id) { ident ->
                    if (ident == "slowVid") gate.await() else "tok_${id}_$ident"
                }.also { created += it }
            },
            idleTimeoutMs = 5_000L,
            idleScope = backgroundScope,
        )

        assertNotNull(provider.getPoToken(videoId = "fastVid", visitorData = "visitorA", cookie = null))
        val inFlight = async {
            provider.getPoToken(videoId = "slowVid", visitorData = "visitorA", cookie = null)
        }
        runCurrent()

        // Memory trim & idle window while mint is in flight must NOT close the active minter.
        provider.evictIfIdle()
        advanceTimeBy(10_000L)
        runCurrent()
        assertFalse(created[0].closed)

        gate.complete("tok_slow_result")
        val slowResult = inFlight.await()
        assertNotNull(slowResult)
        assertEquals("tok_slow_result", slowResult!!.streamingDataToken)
        assertFalse(created[0].closed)

        // Now that no requests are in flight, idle eviction runs after idleTimeoutMs.
        advanceTimeBy(5_000L)
        runCurrent()
        assertTrue(created[0].closed)
    }

    @Test
    fun evictIfIdle_closesIdleMinterImmediately() = runTest {
        val created = mutableListOf<FakePoTokenMinter>()
        val provider = PoTokenWebViewProvider(
            minterFactory = {
                FakePoTokenMinter(created.size + 1).also { created += it }
            },
            idleTimeoutMs = 180_000L,
            idleScope = backgroundScope,
        )

        assertNotNull(provider.getPoToken(videoId = "vid1", visitorData = "visitorA", cookie = null))
        assertFalse(created[0].closed)

        provider.evictIfIdle()
        runCurrent()
        assertTrue(created[0].closed)
    }
}
