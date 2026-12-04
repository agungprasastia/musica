package com.music.musica.data.stream

import com.music.musica.data.stream.potoken.BotGuardException
import com.music.musica.data.stream.potoken.UnusableWebViewException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

        provider.evictIfIdle()
        advanceTimeBy(10_000L)
        runCurrent()
        assertFalse(created[0].closed)

        gate.complete("tok_slow_result")
        val slowResult = inFlight.await()
        assertNotNull(slowResult)
        assertEquals("tok_slow_result", slowResult!!.streamingDataToken)
        assertFalse(created[0].closed)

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

    @Test
    fun unusableWebViewException_permanentlyDisablesSubsequentMinterRetries() = runTest {
        var factoryAttempts = 0
        val provider = PoTokenWebViewProvider(
            minterFactory = {
                factoryAttempts++
                throw UnusableWebViewException("Missing WebView package")
            },
            idleTimeoutMs = 60_000L,
            idleScope = backgroundScope,
        )

        val first = provider.getPoToken(videoId = "vid1", visitorData = "vis1", cookie = null)
        val second = provider.getPoToken(videoId = "vid2", visitorData = "vis1", cookie = null)
        assertEquals(null, first)
        assertEquals(null, second)
        assertEquals("Must stop retrying after UnusableWebViewException", 1, factoryAttempts)
    }

    @Test
    fun resetForSessionChange_incrementsGenerationSynchronouslyAndDoesNotDestroyNewSessionMinter() = runTest {
        val created = mutableListOf<FakePoTokenMinter>()
        val provider = PoTokenWebViewProvider(
            minterFactory = {
                FakePoTokenMinter(created.size + 1).also { created += it }
            },
            idleTimeoutMs = 60_000L,
            idleScope = backgroundScope,
        )

        val session1 = provider.getPoToken(videoId = "vid1", visitorData = "visitorA", cookie = null)
        assertEquals("tok_1_visitorA", session1!!.playerRequestToken)
        assertEquals(1, created.size)

        // Reset session synchronously; async cleanup coroutine has NOT run yet until runCurrent()
        provider.resetForSessionChange()

        // Immediate request (even with the same visitorData) MUST recreate minter 2 synchronously
        // because generation incremented synchronously, AND the deferred cleanup MUST NOT close minter 2.
        val session2 = provider.getPoToken(videoId = "vid2", visitorData = "visitorA", cookie = null)
        runCurrent()

        assertNotNull(session2)
        assertEquals("tok_2_visitorA", session2!!.playerRequestToken)
        assertEquals(2, created.size)
        assertTrue("Old session minter must be closed", created[0].closed)
        assertFalse("New session minter must NOT be clobbered by async reset", created[1].closed)
    }

    @Test
    fun transientBotGuardError_recoversAfterCooldownWithoutPermanentDisable() = runTest {
        var now = 1_000L
        var attempts = 0
        val provider = PoTokenWebViewProvider(
            minterFactory = {
                attempts++
                if (attempts == 1) {
                    throw BotGuardException("Remote BotGuard JS SyntaxError")
                }
                FakePoTokenMinter(attempts)
            },
            idleTimeoutMs = 60_000L,
            idleScope = backgroundScope,
            clockMs = { now },
        )

        assertNull(provider.getPoToken(videoId = "vid1", visitorData = "vis1", cookie = null))
        assertEquals(1, attempts)

        // During cooldown window, does not hammer factory
        now += 5_000L
        assertNull(provider.getPoToken(videoId = "vid1", visitorData = "vis1", cookie = null))
        assertEquals(1, attempts)

        // After cooldown elapses, recovers cleanly (NOT permanently disabled)
        now += 15_000L
        val recovered = provider.getPoToken(videoId = "vid1", visitorData = "vis1", cookie = null)
        assertNotNull(recovered)
        assertEquals("tok_2_vis1", recovered!!.playerRequestToken)
        assertEquals("tok_2_vid1", recovered.streamingDataToken)
        assertEquals(2, attempts)
    }

    @Test
    fun timeoutIdentityGuard_doesNotDestroyNewerSessionMinterAndClearsHungMinter() = runTest {
        val hangGate = CompletableDeferred<String>()
        val created = mutableListOf<FakePoTokenMinter>()
        var now = 1_000L
        val provider = PoTokenWebViewProvider(
            minterFactory = {
                val id = created.size + 1
                FakePoTokenMinter(id) { ident ->
                    if (id == 1 && ident == "hangVid") hangGate.await() else "tok_${id}_$ident"
                }.also { created += it }
            },
            idleTimeoutMs = 60_000L,
            idleScope = backgroundScope,
            clockMs = { now },
            outerTimeoutMs = 1_000L,
        )

        // Session 1 creates minter 1 and hangs while minting hangVid
        val session1Call = async { provider.getPoToken(videoId = "hangVid", visitorData = "visA", cookie = null) }
        runCurrent()
        assertEquals(1, created.size)

        // At t=400ms, session switches and Session 2 creates healthy minter 2
        advanceTimeBy(400L)
        now += 400L
        provider.resetForSessionChange()
        val session2Result = provider.getPoToken(videoId = "fastVid", visitorData = "visB", cookie = null)
        assertNotNull(session2Result)
        assertEquals("tok_2_visB", session2Result!!.playerRequestToken)
        assertEquals(2, created.size)
        assertFalse(created[1].closed)

        // At t=1_000ms, Session 1's hung call times out — must NOT close minter 2 or put Session 2 on cooldown
        advanceTimeBy(600L)
        now += 600L
        assertNull(session1Call.await())
        assertFalse("Timed-out old session must NOT destroy newer session's healthy minter", created[1].closed)

        // Session 2 can immediately mint again without hitting failure cooldown
        val session2Followup = provider.getPoToken(videoId = "fastVid2", visitorData = "visB", cookie = null)
        assertNotNull(session2Followup)
        assertEquals("tok_2_fastVid2", session2Followup!!.streamingDataToken)
        assertEquals(2, created.size)
    }

    @Test
    fun outerTimeout_propagatesCancellationInsteadOfBeingSwallowedAsPoTokenTimeout() = runTest {
        val gate = CompletableDeferred<String>()
        val provider = PoTokenWebViewProvider(
            minterFactory = { FakePoTokenMinter(1) { gate.await() } },
            idleTimeoutMs = 60_000L,
            idleScope = backgroundScope,
        )

        var outerTimedOut = false
        try {
            kotlinx.coroutines.withTimeout(1_000L) {
                provider.getPoToken(videoId = "vid1", visitorData = "vis1", cookie = null)
            }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            outerTimedOut = true
        }
        assertTrue("Outer timeout must propagate as cancellation rather than returning null", outerTimedOut)
    }

    @Test
    fun sessionGenerationChange_bailsOutInsteadOfPromotingStaleSessionOntoNewGeneration() = runTest {
        val gate = CompletableDeferred<Unit>()
        val created = mutableListOf<FakePoTokenMinter>()
        val provider = PoTokenWebViewProvider(
            minterFactory = {
                val id = created.size + 1
                FakePoTokenMinter(id) { ident ->
                    if (id == 1 && ident == "visA") gate.await()
                    "tok_${id}_$ident"
                }.also { created += it }
            },
            idleTimeoutMs = 60_000L,
            idleScope = backgroundScope,
        )

        // Start call 1 for Account A (sessionGen = 0)
        val call1 = async { provider.getPoToken(videoId = "v1", visitorData = "visA", cookie = null) }
        runCurrent()
        // Start call 2 for Account A queued behind mutex at sessionGen = 0
        val call2 = async { provider.getPoToken(videoId = "v2", visitorData = "visA", cookie = null) }
        runCurrent()

        // Switch account synchronously (sessionGen becomes 1) before call 2 acquires mutex
        provider.resetForSessionChange()
        gate.complete(Unit)

        assertNull("In-flight call 1 must discard minter after session change", call1.await())
        assertNull("Queued stale call 2 must bail instead of promoting Account A onto gen 1", call2.await())

        // Fresh Account B call at gen 1 creates clean minter
        val callB = provider.getPoToken(videoId = "v3", visitorData = "visB", cookie = null)
        assertNotNull(callB)
        assertEquals("tok_2_visB", callB!!.playerRequestToken)
    }

    @Test
    fun close_preventsRecreatingMinterWhenInFlightMintFails() = runTest {
        val started = CompletableDeferred<Unit>()
        val failGate = CompletableDeferred<Unit>()
        var factoryCalls = 0
        val provider = PoTokenWebViewProvider(
            minterFactory = {
                factoryCalls++
                FakePoTokenMinter(factoryCalls) { ident ->
                    if (ident == "vid1") {
                        started.complete(Unit)
                        failGate.await()
                        throw BotGuardException("minter closed")
                    }
                    "tok_${factoryCalls}_$ident"
                }
            },
            idleTimeoutMs = 60_000L,
            idleScope = backgroundScope,
        )

        val call = async { provider.getPoToken(videoId = "vid1", visitorData = "vis1", cookie = null) }
        started.await()
        provider.close()
        failGate.complete(Unit)

        assertNull(call.await())
        assertEquals("close() must prevent retry from spawning a leaked WebView minter", 1, factoryCalls)
        assertNull(provider.getPoToken(videoId = "vid2", visitorData = "vis1", cookie = null))
        assertEquals(1, factoryCalls)
    }

    @Test
    fun negativeClock_doesNotTriggerFalseFailureCooldown() = runTest {
        var now = -50_000L
        val provider = PoTokenWebViewProvider(
            minterFactory = { FakePoTokenMinter(1) },
            idleTimeoutMs = 60_000L,
            idleScope = backgroundScope,
            clockMs = { now },
        )

        val token = provider.getPoToken(videoId = "vidNeg", visitorData = "visNeg", cookie = null)
        assertNotNull("Negative monotonic clock must not trigger cooldown when no failure occurred", token)
    }

    @Test
    fun concurrentRetry_reusesSiblingsFreshMinterInsteadOfDestroyingIt() = runTest {
        val m1Ready = CompletableDeferred<Unit>()
        val m1Fail = CompletableDeferred<Unit>()
        val created = mutableListOf<FakePoTokenMinter>()
        var m1MintCalls = 0
        val provider = PoTokenWebViewProvider(
            minterFactory = {
                val id = created.size + 1
                FakePoTokenMinter(id) { ident ->
                    if (id == 1 && (ident == "v1" || ident == "v2")) {
                        m1MintCalls++
                        if (m1MintCalls == 2) m1Ready.complete(Unit)
                        m1Fail.await()
                        throw BotGuardException("M1 crashed")
                    }
                    "tok_${id}_$ident"
                }.also { created += it }
            },
            idleTimeoutMs = 60_000L,
            idleScope = backgroundScope,
        )

        // Warm up M1 so both concurrent callers reuse existing M1 (wasRecreated = false)
        assertNotNull(provider.getPoToken(videoId = "warmup", visitorData = "visShared", cookie = null))
        assertEquals(1, created.size)

        val call1 = async { provider.getPoToken(videoId = "v1", visitorData = "visShared", cookie = null) }
        val call2 = async { provider.getPoToken(videoId = "v2", visitorData = "visShared", cookie = null) }
        m1Ready.await()
        m1Fail.complete(Unit)

        val r1 = call1.await()
        val r2 = call2.await()
        assertNotNull("Caller 1 must succeed on M2", r1)
        assertNotNull("Caller 2 must reuse M2 instead of destroying it", r2)
        assertEquals("Only M1 and M2 should be created (no M3 thrash)", 2, created.size)
        assertFalse("Sibling's healthy M2 must remain open", created[1].closed)
    }

    @Test
    fun concurrentCaller_respectsOuterTimeoutWhileFirstCallerHoldsMutexDuringSlowInit() = runTest {
        val initGate = CompletableDeferred<Unit>()
        var now = 1_000L
        val provider = PoTokenWebViewProvider(
            minterFactory = {
                initGate.await()
                FakePoTokenMinter(1)
            },
            idleTimeoutMs = 60_000L,
            idleScope = backgroundScope,
            clockMs = { now },
            outerTimeoutMs = 500L,
        )

        val caller1 = async { provider.getPoToken(videoId = "v1", visitorData = "vis1", cookie = null) }
        runCurrent()

        // Caller 2 arrives while Caller 1 still holds mutex inside slow minterFactory();
        // Caller 2 must NOT hang indefinitely outside withTimeoutOrNull(outerTimeoutMs).
        val caller2 = async { provider.getPoToken(videoId = "v2", visitorData = "vis1", cookie = null) }
        advanceTimeBy(600L)
        now += 600L

        assertNull("Caller 1 must time out", caller1.await())
        assertNull("Caller 2 must also time out cleanly at outerTimeoutMs", caller2.await())
        initGate.complete(Unit)
    }

    @Test
    fun isWebViewUpdatingError_detectsUpdatingCauseChainAndIgnoresPermanentFailures() {
        val nestedUpdating = RuntimeException(
            "WebView init failed",
            IllegalStateException("Android System WebView is currently being updated"),
        )
        assertTrue(PoTokenWebViewProvider.isWebViewUpdatingError(nestedUpdating))
        assertFalse(PoTokenWebViewProvider.isWebViewUpdatingError(UnsupportedOperationException("No WebView installed")))
    }
}
