package com.music.musica.data.stream

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

@OptIn(UnstableApi::class)
class ChunkedDataSourceTest {

    private lateinit var server: MockWebServer
    private val httpClient = OkHttpClient()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun extractContentLengthFromUrlParsesClenInAnyQueryPosition() {
        assertEquals(
            4_194_304L,
            ChunkedDataSource.extractContentLengthFromUrl(
                "https://rr1.googlevideo.com/videoplayback?expire=123&clen=4194304&mime=audio%2Fwebm",
            ),
        )
        assertEquals(
            2_500L,
            ChunkedDataSource.extractContentLengthFromUrl(
                "https://rr1.googlevideo.com/videoplayback?clen=2500",
            ),
        )
        assertNull(
            ChunkedDataSource.extractContentLengthFromUrl(
                "https://example.com/live/playlist.m3u8?token=abc",
            ),
        )
        assertNull(
            ChunkedDataSource.extractContentLengthFromUrl(
                "https://example.com/audio.mp3",
            ),
        )
    }

    @Test
    fun isGoogleVideoUrl_restrictsChunkingStrictlyToGoogleVideoHosts() {
        assertTrue(ChunkedDataSource.isGoogleVideoUrl("https://googlevideo.com/videoplayback?clen=1000"))
        assertTrue(ChunkedDataSource.isGoogleVideoUrl("https://rr3---sn-abc.googlevideo.com/videoplayback?clen=1000"))
        assertFalse(ChunkedDataSource.isGoogleVideoUrl("https://example.com/videoplayback?clen=1000"))
        assertFalse(ChunkedDataSource.isGoogleVideoUrl("https://evil-googlevideo.com/videoplayback?clen=1000"))
        assertFalse(ChunkedDataSource.isGoogleVideoUrl("https://googlevideo.com.evil.com/videoplayback?clen=1000"))
    }

    @Test
    fun resolveChunkBytesForUrl_enforcesNarrowClientCapWithMinOfAndHostGuard() {
        val vrUrl = "https://rr1.googlevideo.com/videoplayback?c=ANDROID_VR&clen=4000000"
        val tvSimplyUrl = "https://rr1.googlevideo.com/videoplayback?c=TVHTML5_SIMPLY_EMBEDDED_PLAYER&clen=4000000"
        val iosUrl = "https://rr1.googlevideo.com/videoplayback?c=IOS&clen=4000000"
        val thirdPartyUrl = "https://cdn.example.com/audio.mp3?c=ANDROID_VR&clen=4000000"

        // Narrow clients MUST be capped at 512 KiB even when configuredChunkBytes is larger (e.g. 2 MiB)
        assertEquals(
            ChunkedDataSource.SMALL_CLIENT_CHUNK_BYTES,
            ChunkedDataSource.resolveChunkBytesForUrl(vrUrl, configuredChunkBytes = 2L * 1024L * 1024L),
        )
        assertEquals(
            ChunkedDataSource.SMALL_CLIENT_CHUNK_BYTES,
            ChunkedDataSource.resolveChunkBytesForUrl(tvSimplyUrl, configuredChunkBytes = 2L * 1024L * 1024L),
        )
        // Smaller configured chunk size still wins via minOf
        assertEquals(
            128L * 1024L,
            ChunkedDataSource.resolveChunkBytesForUrl(vrUrl, configuredChunkBytes = 128L * 1024L),
        )
        // Standard googlevideo client capped at 1 MiB
        assertEquals(
            ChunkedDataSource.DEFAULT_CHUNK_BYTES,
            ChunkedDataSource.resolveChunkBytesForUrl(iosUrl, configuredChunkBytes = 2L * 1024L * 1024L),
        )
        // Non-googlevideo host returns Long.MAX_VALUE (no googlevideo chunking)
        assertEquals(
            Long.MAX_VALUE,
            ChunkedDataSource.resolveChunkBytesForUrl(thirdPartyUrl, configuredChunkBytes = 1024L * 1024L),
        )
    }

    @Test
    fun chunkedEngine_guardsAgainstLongOverflowAndClosesUpstreamAfterOpenFailure() {
        var openedPos = -1L
        var openedLen = -1L
        var closedCount = 0
        val overflowEngine = ChunkedRangeEngine(
            chunkBytes = 1_024L,
            openRange = { pos, len ->
                openedPos = pos
                openedLen = len
            },
            readRange = { _, _, _ -> C.RESULT_END_OF_INPUT },
            closeRange = { closedCount++ },
        )
        // safeStart + Long.MAX_VALUE would overflow to negative without overflow guard
        val remaining = overflowEngine.open(
            startPosition = 100L,
            requestedLength = Long.MAX_VALUE,
            totalContentLength = 1_000L,
        )
        assertEquals(900L, remaining)
        assertEquals(100L, openedPos)
        assertEquals(900L, openedLen)
        overflowEngine.close()
        assertEquals(1, closedCount)

        // When openRange throws, close() must still invoke closeRange() per Media3 DataSource contract
        var closeAfterFailureCount = 0
        val failingEngine = ChunkedRangeEngine(
            chunkBytes = 1_024L,
            openRange = { _, _ -> throw IOException("403 Forbidden") },
            readRange = { _, _, _ -> C.RESULT_END_OF_INPUT },
            closeRange = { closeAfterFailureCount++ },
        )
        val caught = runCatching {
            failingEngine.open(startPosition = 0L, requestedLength = null, totalContentLength = 2_048L)
        }.exceptionOrNull()
        assertTrue(caught is IOException)
        failingEngine.close()
        assertEquals(1, closeAfterFailureCount)
    }

    @Test
    fun chunkedEngineIssuesBoundedRangeRequestsAndReassemblesExactPayload() {
        val payload = ByteArray(2_500) { idx -> (idx * 31 + 7).toByte() }
        val observedRanges = mutableListOf<String?>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val rangeHeader = request.getHeader("Range")
                observedRanges.add(rangeHeader)
                if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                    val parts = rangeHeader.removePrefix("bytes=").split("-")
                    val start = parts[0].toInt()
                    val end = parts[1].toInt().coerceAtMost(payload.lastIndex)
                    val slice = payload.copyOfRange(start, end + 1)
                    return MockResponse()
                        .setResponseCode(206)
                        .addHeader("Content-Range", "bytes $start-$end/${payload.size}")
                        .setBody(Buffer().write(slice))
                }
                return MockResponse()
                    .setResponseCode(200)
                    .setBody(Buffer().write(payload))
            }
        }

        val url = server.url("/videoplayback?clen=${payload.size}").toString()
        val clen = ChunkedDataSource.extractContentLengthFromUrl(url)!!

        var currentStream: InputStream? = null
        val engine = ChunkedRangeEngine(
            chunkBytes = 1_024L,
            openRange = { pos, len ->
                val endInclusive = pos + len - 1
                val req = Request.Builder()
                    .url(url)
                    .header("Range", "bytes=$pos-$endInclusive")
                    .build()
                val resp = httpClient.newCall(req).execute()
                currentStream = resp.body.byteStream()
            },
            readRange = { buf, off, len ->
                val n = currentStream?.read(buf, off, len) ?: -1
                if (n < 0) C.RESULT_END_OF_INPUT else n
            },
            closeRange = {
                currentStream?.close()
                currentStream = null
            },
        )

        val totalBytes = engine.open(startPosition = 0L, requestedLength = null, totalContentLength = clen)
        assertEquals(2_500L, totalBytes)

        val out = ByteArrayOutputStream()
        val scratch = ByteArray(333)
        while (true) {
            val read = engine.read(scratch, 0, scratch.size)
            if (read == C.RESULT_END_OF_INPUT) break
            out.write(scratch, 0, read)
        }
        engine.close()

        assertArrayEquals(payload, out.toByteArray())
        assertEquals(
            listOf("bytes=0-1023", "bytes=1024-2047", "bytes=2048-2499"),
            observedRanges,
        )
    }

    @Test
    fun chunkedEngineRecoversFromTruncatedRangeResponse() {
        val payload = ByteArray(1_600) { idx -> (idx % 251).toByte() }
        var firstChunkTruncated = false
        val observedRanges = mutableListOf<String>()

        var offsetInSlice = 0
        var activeSlice = ByteArray(0)
        val engine = ChunkedRangeEngine(
            chunkBytes = 1_000L,
            openRange = { pos, len ->
                observedRanges.add("$pos-${pos + len - 1}")
                val actualLen = if (!firstChunkTruncated) {
                    firstChunkTruncated = true
                    400
                } else {
                    len.toInt()
                }
                activeSlice = payload.copyOfRange(pos.toInt(), (pos + actualLen).toInt())
                offsetInSlice = 0
            },
            readRange = { buf, off, len ->
                if (offsetInSlice >= activeSlice.size) {
                    C.RESULT_END_OF_INPUT
                } else {
                    val count = minOf(len, activeSlice.size - offsetInSlice)
                    System.arraycopy(activeSlice, offsetInSlice, buf, off, count)
                    offsetInSlice += count
                    count
                }
            },
            closeRange = {
                activeSlice = ByteArray(0)
                offsetInSlice = 0
            },
        )

        assertEquals(1_600L, engine.open(startPosition = 0L, requestedLength = null, totalContentLength = 1_600L))
        val out = ByteArrayOutputStream()
        val buf = ByteArray(512)
        while (true) {
            val read = engine.read(buf, 0, buf.size)
            if (read == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, read)
        }
        engine.close()

        assertArrayEquals(payload, out.toByteArray())
        assertEquals(listOf("0-999", "400-1399", "1400-1599"), observedRanges)
    }

    @Test(expected = java.io.EOFException::class)
    fun chunkedEngineThrowsEofWhenRepeatedEmptyRangesLeaveBytesRemaining() {
        val engine = ChunkedRangeEngine(
            chunkBytes = 1_000L,
            openRange = { _, _ -> },
            readRange = { _, _, _ -> C.RESULT_END_OF_INPUT },
            closeRange = {},
        )
        assertEquals(2_000L, engine.open(startPosition = 0L, requestedLength = null, totalContentLength = 2_000L))
        engine.read(ByteArray(512), 0, 512)
    }
}
