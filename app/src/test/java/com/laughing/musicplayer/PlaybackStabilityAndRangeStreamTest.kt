package com.laughing.musicplayer

import com.laughing.musicplayer.audio.EngineSwitchCoordinator
import com.laughing.musicplayer.audio.NonSeekableStreamException
import com.laughing.musicplayer.audio.OkHttpRangeStreamReader
import com.laughing.musicplayer.audio.PlaybackLifecycleState
import com.laughing.musicplayer.audio.RangeStreamHttpException
import com.laughing.musicplayer.audio.RustPlaybackStatePolicy
import com.laughing.musicplayer.audio.SeekRequestCoalescer
import com.laughing.musicplayer.core.model.PlaybackEngineMode
import com.laughing.musicplayer.nativebridge.RustEngineSnapshot
import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Automated JVM baseline tests covering:
 * - Local mock HTTP `206 Partial Content` byte-range streaming & forward/backward seeks
 * - Delayed TTFB startup measurement & instant socket cancellation
 * - Non-seekable `200 OK` streams refusing resets to byte 0
 * - State machine reconciliation (Play never snaps back to Pause during async open/buffering)
 * - `sampleTime == -1` regression guard (never clamps to 0L)
 * - Latest-wins seek coalescing & single-flight engine-switch debouncing
 * - Backward-compatible 10-long & 13-long `RustEngineSnapshot` wire formats
 */
class PlaybackStabilityAndRangeStreamTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private lateinit var httpClient: OkHttpClient
    private lateinit var payload: ByteArray
    private val rangeRequestCount = AtomicInteger(0)

    @Before
    fun setUp() {
        payload = ByteArray(256 * 1024) { idx -> ((idx * 31 + 17) and 0xFF).toByte() }
        rangeRequestCount.set(0)

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()

        // 1. Standard HTTP 206 byte-range endpoint
        server.createContext("/range.bin") { exchange ->
            val count = rangeRequestCount.incrementAndGet()
            val rangeHeader = exchange.requestHeaders.getFirst("Range")
            val total = payload.size
            val start = if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                rangeHeader.removePrefix("bytes=").substringBefore('-').toIntOrNull()?.coerceIn(0, total - 1) ?: 0
            } else {
                0
            }
            val end = total - 1
            val sliceLen = (end - start) + 1
            exchange.responseHeaders.add("Accept-Ranges", "bytes")
            exchange.responseHeaders.add("Content-Range", "bytes $start-$end/$total")
            exchange.responseHeaders.add("X-Request-Count", count.toString())
            exchange.sendResponseHeaders(206, sliceLen.toLong())
            exchange.responseBody.use { out ->
                out.write(payload, start, sliceLen)
            }
        }

        // 2. Non-seekable HTTP 200 OK endpoint (ignores Range header)
        server.createContext("/nonseekable.bin") { exchange ->
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { out ->
                out.write(payload)
            }
        }

        // 3. Slow TTFB endpoint
        server.createContext("/slow.bin") { exchange ->
            val delayMs = exchange.requestURI.rawQuery
                ?.substringAfter("delayMs=", "300")
                ?.substringBefore('&')
                ?.toLongOrNull() ?: 300L
            try {
                Thread.sleep(delayMs)
            } catch (_: InterruptedException) {
                exchange.close()
                return@createContext
            }
            exchange.responseHeaders.add("Accept-Ranges", "bytes")
            exchange.responseHeaders.add("Content-Range", "bytes 0-${payload.size - 1}/${payload.size}")
            exchange.sendResponseHeaders(206, payload.size.toLong())
            exchange.responseBody.use { out ->
                out.write(payload)
            }
        }

        // 4. Expired URL (HTTP 403)
        server.createContext("/expired.bin") { exchange ->
            exchange.sendResponseHeaders(403, -1)
            exchange.close()
        }

        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
        httpClient = OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    @After
    fun tearDown() {
        server.stop(0)
        httpClient.dispatcher.executorService.shutdownNow()
        httpClient.connectionPool.evictAll()
    }

    @Test
    fun range206_supportsSequentialReuseAndRandomForwardBackwardSeek() {
        val reader = OkHttpRangeStreamReader(httpClient = httpClient, url = "$baseUrl/range.bin")
        reader.use {
            val meta = it.open(0L)
            assertEquals(206, meta.httpStatus)
            assertTrue(meta.seekSupported)
            assertEquals(payload.size.toLong(), meta.totalLength)

            // Two sequential reads reuse the same HTTP socket
            val first = ByteArray(4096)
            assertEquals(4096, it.readAt(0L, first, 0, first.size))
            assertArrayEquals(payload.copyOfRange(0, 4096), first)

            val second = ByteArray(4096)
            assertEquals(4096, it.readAt(4096L, second, 0, second.size))
            assertArrayEquals(payload.copyOfRange(4096, 8192), second)
            assertEquals(1, rangeRequestCount.get())

            // Forward seek issues a single new Range request
            val jumped = ByteArray(1024)
            val jumpPos = 150_000
            assertEquals(1024, it.readAt(jumpPos.toLong(), jumped, 0, jumped.size))
            assertArrayEquals(payload.copyOfRange(jumpPos, jumpPos + 1024), jumped)
            assertEquals(2, rangeRequestCount.get())
            assertTrue(it.lastSeekLatencyMs >= 0L)

            // Backward seek lands accurately instead of jumping to 0
            val back = ByteArray(512)
            val backPos = 12_345
            assertEquals(512, it.readAt(backPos.toLong(), back, 0, back.size))
            assertArrayEquals(payload.copyOfRange(backPos, backPos + 512), back)
            assertEquals(3, rangeRequestCount.get())
        }
    }

    @Test
    fun nonSeekable200_reportsUnsupportedAndRefusesResetToZero() {
        val reader = OkHttpRangeStreamReader(httpClient = httpClient, url = "$baseUrl/nonseekable.bin")
        reader.use {
            val meta = it.open(0L)
            assertEquals(200, meta.httpStatus)
            assertFalse(meta.seekSupported)

            val first = ByteArray(1024)
            assertEquals(1024, it.readAt(0L, first, 0, first.size))
            assertArrayEquals(payload.copyOfRange(0, 1024), first)

            // Random seek on non-seekable stream must return -1, never byte 0
            val seekAttempt = ByteArray(512)
            assertEquals(-1, it.readAt(64_000L, seekAttempt, 0, seekAttempt.size))

            // Explicit reopen at offset > 0 must throw NonSeekableStreamException
            var threwNonSeekable = false
            try {
                it.open(64_000L)
            } catch (_: NonSeekableStreamException) {
                threwNonSeekable = true
            }
            assertTrue("Expected NonSeekableStreamException when server returns 200 for Range > 0", threwNonSeekable)
        }
    }

    @Test
    fun slowTtfb_measuresLatencyAndCancelsPromptly() {
        val slowReader = OkHttpRangeStreamReader(httpClient = httpClient, url = "$baseUrl/slow.bin?delayMs=250")
        slowReader.use {
            val meta = it.open(0L)
            assertEquals(206, meta.httpStatus)
            assertTrue("Expected ttfbMs >= 200 but was ${meta.ttfbMs}", meta.ttfbMs >= 200L)
        }

        val cancelReader = OkHttpRangeStreamReader(httpClient = httpClient, url = "$baseUrl/slow.bin?delayMs=4000")
        val finished = CountDownLatch(1)
        val startedAt = System.currentTimeMillis()
        var caughtIo = false
        val worker = Thread {
            try {
                cancelReader.open(0L)
            } catch (_: IOException) {
                caughtIo = true
            } finally {
                finished.countDown()
            }
        }
        worker.start()
        Thread.sleep(100L)
        cancelReader.cancel()
        assertTrue("Cancelled HTTP stream must abort quickly", finished.await(1500, TimeUnit.MILLISECONDS))
        val elapsed = System.currentTimeMillis() - startedAt
        assertTrue("Expected fast cancel (<1500ms), got ${elapsed}ms", elapsed < 1500L)
        assertTrue(caughtIo || cancelReader.isCancelled())
    }

    @Test
    fun expiredUrl_throwsTypedHttp403Exception() {
        val reader = OkHttpRangeStreamReader(httpClient = httpClient, url = "$baseUrl/expired.bin")
        var code = -1
        try {
            reader.open(0L)
        } catch (err: RangeStreamHttpException) {
            code = err.httpStatus
        }
        assertEquals(403, code)
    }

    @Test
    fun statePolicy_neverSnapsPlayBackToPauseDuringAsyncOpenOrUnderrun() {
        // 1. Async open still in progress -> Rust reports STATE_IDLE -> MUST stay LOADING with isPlaying=true
        val duringAsyncOpen = RustPlaybackStatePolicy.reconcileSnapshot(
            snapshot = RustEngineSnapshot(engineState = RustEngineSnapshot.STATE_IDLE),
            snapshotGenerationId = 2L,
            activeGenerationId = 2L,
            snapshotSessionId = 5L,
            activeSessionId = 5L,
            playIntent = true,
            userPaused = false,
            audioFocusSuppressed = false,
            isAsyncLoadPending = true
        )
        assertFalse(duringAsyncOpen.ignoreSnapshot)
        assertEquals(PlaybackLifecycleState.LOADING, duringAsyncOpen.lifecycle)
        assertTrue(duringAsyncOpen.isPlaying)
        assertTrue(duringAsyncOpen.isBuffering)

        // 2. Network underrun -> Rust reports STATE_BUFFERING -> keep Play engaged!
        val duringUnderrun = RustPlaybackStatePolicy.reconcileSnapshot(
            snapshot = RustEngineSnapshot(engineState = RustEngineSnapshot.STATE_BUFFERING),
            snapshotGenerationId = 2L,
            activeGenerationId = 2L,
            snapshotSessionId = 5L,
            activeSessionId = 5L,
            playIntent = true,
            userPaused = false,
            audioFocusSuppressed = false,
            isAsyncLoadPending = false
        )
        assertEquals(PlaybackLifecycleState.BUFFERING, duringUnderrun.lifecycle)
        assertTrue(duringUnderrun.isPlaying)
        assertTrue(duringUnderrun.isBuffering)

        // 3. Stale snapshot from previous engine generation MUST be ignored
        val stale = RustPlaybackStatePolicy.reconcileSnapshot(
            snapshot = RustEngineSnapshot(engineState = RustEngineSnapshot.STATE_PAUSED),
            snapshotGenerationId = 1L,
            activeGenerationId = 2L,
            snapshotSessionId = 5L,
            activeSessionId = 5L,
            playIntent = true,
            userPaused = false,
            audioFocusSuppressed = false,
            isAsyncLoadPending = false
        )
        assertTrue(stale.ignoreSnapshot)
        assertTrue(stale.isPlaying)

        // 4. Explicit user pause MUST transition to PAUSED (isPlaying=false)
        val paused = RustPlaybackStatePolicy.reconcileSnapshot(
            snapshot = RustEngineSnapshot(engineState = RustEngineSnapshot.STATE_PAUSED),
            snapshotGenerationId = 2L,
            activeGenerationId = 2L,
            snapshotSessionId = 5L,
            activeSessionId = 5L,
            playIntent = false,
            userPaused = true,
            audioFocusSuppressed = false,
            isAsyncLoadPending = false
        )
        assertEquals(PlaybackLifecycleState.PAUSED, paused.lifecycle)
        assertFalse(paused.isPlaying)
    }

    @Test
    fun seekRegression_sampleTimeMinusOneNeverClampsToZero() {
        assertNull(RustPlaybackStatePolicy.resolveSeekAppliedMs(extractorSampleTimeUs = -1L, seekSupported = true))
        assertNull(RustPlaybackStatePolicy.resolveSeekAppliedMs(extractorSampleTimeUs = 45_000_000L, seekSupported = false))
        assertEquals(45_500L, RustPlaybackStatePolicy.resolveSeekAppliedMs(extractorSampleTimeUs = 45_500_000L, seekSupported = true))
        assertTrue(RustPlaybackStatePolicy.shouldRejectSeek(seekSupported = false, isLocalFile = false))
        assertFalse(RustPlaybackStatePolicy.shouldRejectSeek(seekSupported = false, isLocalFile = true))
    }

    @Test
    fun seekCoalescer_keepsLatestSeekAndRejectsStaleSeq() {
        val coalescer = SeekRequestCoalescer()
        val r1 = coalescer.enqueue(10_000L)
        val r2 = coalescer.enqueue(25_000L)
        val r3 = coalescer.enqueue(90_000L)
        val r4 = coalescer.enqueue(62_000L)

        assertFalse(coalescer.isLatest(r1.seq))
        assertFalse(coalescer.isLatest(r2.seq))
        assertFalse(coalescer.isLatest(r3.seq))
        assertTrue(coalescer.isLatest(r4.seq))

        val consumed = coalescer.consumeLatest()
        assertNotNull(consumed)
        assertEquals(r4.seq, consumed!!.seq)
        assertEquals(62_000L, consumed.targetMs)
        assertNull(coalescer.consumeLatest())

        assertTrue(coalescer.markApplied(r4.seq))
        assertFalse(coalescer.markApplied(r2.seq))
    }

    @Test
    fun engineSwitchCoordinator_debouncesRapidTogglesAndFencesStaleGen() {
        val now = AtomicLong(1_000L)
        val coord = EngineSwitchCoordinator(debounceWindowMs = 300L, clockMs = { now.get() })

        // Same engine is a no-op
        assertNull(coord.tryBeginSwitch(PlaybackEngineMode.EXOPLAYER, PlaybackEngineMode.EXOPLAYER))

        // Begin switch to Rust
        val gen1 = coord.tryBeginSwitch(PlaybackEngineMode.EXOPLAYER, PlaybackEngineMode.RUST_ENGINE)
        assertNotNull(gen1)
        assertTrue(coord.isCurrent(gen1!!))

        // Duplicate tap while in flight is ignored
        assertNull(coord.tryBeginSwitch(PlaybackEngineMode.EXOPLAYER, PlaybackEngineMode.RUST_ENGINE))
        // Rapid reverse tap inside debounce window is ignored
        now.set(1_100L)
        assertNull(coord.tryBeginSwitch(PlaybackEngineMode.EXOPLAYER, PlaybackEngineMode.EXOPLAYER))

        // Force newer generation -> old gen1 completion is rejected
        val gen2 = coord.forceNextGeneration()
        assertFalse(coord.isCurrent(gen1))
        assertFalse(coord.completeSwitch(gen1))
        assertTrue(coord.completeSwitch(gen2))
    }

    @Test
    fun rustEngineSnapshot_supportsBoth10And13FieldLayouts() {
        val legacy = RustEngineSnapshot.fromLongArray(
            longArrayOf(
                RustEngineSnapshot.STATE_PLAYING.toLong(),
                1L, 0L, 0L, 12_345L, 180_000L, 450L, 2L, 48_000L, 1L
            )
        )
        assertEquals(RustEngineSnapshot.STATE_PLAYING, legacy.engineState)
        assertEquals(12_345L, legacy.positionMs)
        assertFalse(legacy.seekSupported)
        assertEquals(0, legacy.lastErrorCode)

        val extended = RustEngineSnapshot.fromLongArray(
            longArrayOf(
                RustEngineSnapshot.STATE_PLAYING.toLong(),
                1L, 0L, 0L, 54_321L, 180_000L, 380L, 0L, 48_000L, 0L,
                1L, RustEngineSnapshot.ERROR_SEEK_FAILED.toLong(), 7L
            )
        )
        assertTrue(extended.seekSupported)
        assertEquals(RustEngineSnapshot.ERROR_SEEK_FAILED, extended.lastErrorCode)
        assertEquals(7L, extended.seekSeqApplied)
    }
}
