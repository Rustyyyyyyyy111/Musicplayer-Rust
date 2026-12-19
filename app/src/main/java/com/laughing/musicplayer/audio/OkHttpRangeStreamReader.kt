package com.laughing.musicplayer.audio

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class NonSeekableStreamException(message: String, val httpStatus: Int) : IOException(message)

class RangeStreamHttpException(
    val httpStatus: Int,
    message: String
) : IOException(message)

data class RangeStreamMetadata(
    val httpStatus: Int,
    val totalLength: Long,
    val seekSupported: Boolean,
    val ttfbMs: Long
)

/**
 * Shared OkHttp progressive HTTP Range reader with connection reuse, proxy/cookie support
 * (via the supplied [OkHttpClient]), immediate socket cancellation, and explicit
 * `seekSupported` detection from HTTP `206` / `Accept-Ranges: bytes` / `Content-Range`.
 *
 * Pure JVM (no Android SDK imports) so it can be verified directly against an in-process
 * mock HTTP byte-range server in unit tests.
 */
class OkHttpRangeStreamReader(
    private val httpClient: OkHttpClient,
    private val url: String,
    private val headers: Map<String, String> = emptyMap(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val onMetadata: ((RangeStreamMetadata) -> Unit)? = null
) : Closeable {

    private val lock = Any()
    private val cancelled = AtomicBoolean(false)
    private val activeCallRef = AtomicReference<Call?>(null)

    private var activeResponse: Response? = null
    private var activeStream: InputStream? = null
    private var currentPos: Long = -1L
    private var openedOnce: Boolean = false

    @Volatile
    var totalLength: Long = -1L
        private set

    @Volatile
    var seekSupported: Boolean = false
        private set

    @Volatile
    var lastHttpStatus: Int = 0
        private set

    @Volatile
    var lastOpenTtfbMs: Long = -1L
        private set

    @Volatile
    var lastSeekLatencyMs: Long = -1L
        private set

    @Volatile
    var firstByteAtMs: Long = -1L
        private set

    fun isCancelled(): Boolean = cancelled.get()

    /**
     * Opens the stream starting at [startOffset] (default `0L`) using an HTTP `Range` request.
     * Returns parsed [RangeStreamMetadata] including exact `ttfbMs` and `seekSupported`.
     */
    fun open(startOffset: Long = 0L): RangeStreamMetadata {
        synchronized(lock) {
            return openLocked(startOffset.coerceAtLeast(0L), isSeek = startOffset > 0L && openedOnce)
        }
    }

    /**
     * Reads up to [size] bytes starting at [position] into [buffer] at [offset].
     * Reuses the active HTTP stream for sequential reads and issues a `Range: bytes=position-`
     * request only when jumping non-sequentially on a seekable stream.
     *
     * Returns bytes read, or `-1` on EOF / cancelled / non-seekable jump.
     */
    fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (cancelled.get()) return -1
        if (size <= 0) return 0
        if (position < 0L) return -1

        synchronized(lock) {
            if (cancelled.get()) return -1
            if (totalLength in 1..position) return -1

            val needReopen = !openedOnce || activeStream == null || position != currentPos
            if (needReopen) {
                if (openedOnce && !seekSupported && position != currentPos) {
                    return -1
                }
                val isSeek = openedOnce && position != currentPos
                val seekStart = if (isSeek) clockMs() else 0L
                openLocked(position, isSeek = isSeek)
                if (isSeek) {
                    lastSeekLatencyMs = (clockMs() - seekStart).coerceAtLeast(0L)
                }
            }

            val stream = activeStream ?: return -1
            return try {
                val read = stream.read(buffer, offset, size)
                if (read > 0) {
                    if (firstByteAtMs < 0L) {
                        firstByteAtMs = clockMs()
                    }
                    currentPos += read
                    read
                } else {
                    -1
                }
            } catch (err: IOException) {
                if (cancelled.get()) -1 else throw err
            }
        }
    }

    /**
     * Reads sequentially from the currently open response stream (used by progressive feeders).
     */
    fun readNext(buffer: ByteArray, offset: Int = 0, size: Int = buffer.size - offset): Int {
        if (cancelled.get()) return -1
        if (size <= 0) return 0
        val stream = synchronized(lock) {
            if (!openedOnce || activeStream == null) {
                openLocked(0L, isSeek = false)
            }
            activeStream
        } ?: return -1

        return try {
            val read = stream.read(buffer, offset, size)
            if (read > 0) {
                synchronized(lock) {
                    if (firstByteAtMs < 0L) {
                        firstByteAtMs = clockMs()
                    }
                    currentPos += read
                }
                read
            } else {
                -1
            }
        } catch (err: IOException) {
            if (cancelled.get()) -1 else throw err
        }
    }

    private fun openLocked(startOffset: Long, isSeek: Boolean): RangeStreamMetadata {
        if (cancelled.get()) {
            throw IOException("Range stream cancelled")
        }
        closeCurrentLocked()

        val reqBuilder = Request.Builder().url(url)
        headers.forEach { (k, v) ->
            if (v.isNotBlank()) {
                reqBuilder.header(k, v)
            }
        }
        // Always request bytes=startOffset- so servers capable of seeking return 206 + Content-Range.
        reqBuilder.header("Range", "bytes=$startOffset-")
        reqBuilder.header("Accept-Encoding", "identity")

        val tStart = clockMs()
        val call = httpClient.newCall(reqBuilder.build())
        activeCallRef.set(call)

        val response = try {
            call.execute()
        } catch (err: IOException) {
            activeCallRef.compareAndSet(call, null)
            throw err
        }

        val ttfb = (clockMs() - tStart).coerceAtLeast(0L)
        lastOpenTtfbMs = ttfb
        lastHttpStatus = response.code

        if (cancelled.get()) {
            response.close()
            activeCallRef.compareAndSet(call, null)
            throw IOException("Range stream cancelled")
        }

        if (!response.isSuccessful) {
            val code = response.code
            response.close()
            activeCallRef.compareAndSet(call, null)
            throw RangeStreamHttpException(code, "HTTP $code while opening Range stream at offset=$startOffset")
        }

        val contentRange = response.header("Content-Range")
        val acceptRanges = response.header("Accept-Ranges")
        val parsedTotal = parseTotalLengthFromContentRange(contentRange)
            ?: response.body?.contentLength()?.takeIf { it > 0L }?.let { len ->
                if (response.code == 206) startOffset + len else len
            }
            ?: -1L

        val rangeSupported = when {
            response.code == 206 -> true
            acceptRanges.equals("bytes", ignoreCase = true) && parsedTotal > 0L -> true
            else -> false
        }

        // If caller explicitly sought past byte 0 and server ignored Range (200 OK),
        // refuse to silently restart from byte 0!
        if (isSeek && startOffset > 0L && response.code != 206) {
            seekSupported = false
            response.close()
            activeCallRef.compareAndSet(call, null)
            throw NonSeekableStreamException(
                "Server ignored Range header (HTTP ${response.code}); refusing reset to 0",
                httpStatus = response.code
            )
        }

        totalLength = if (parsedTotal > 0L) parsedTotal else totalLength
        seekSupported = rangeSupported
        activeResponse = response
        activeStream = response.body?.byteStream()
        currentPos = if (response.code == 206) startOffset else 0L
        openedOnce = true

        val meta = RangeStreamMetadata(
            httpStatus = response.code,
            totalLength = totalLength,
            seekSupported = seekSupported,
            ttfbMs = ttfb
        )
        onMetadata?.invoke(meta)
        return meta
    }

    private fun closeCurrentLocked() {
        runCatching { activeStream?.close() }
        runCatching { activeResponse?.close() }
        activeStream = null
        activeResponse = null
        activeCallRef.getAndSet(null)?.cancel()
    }

    fun cancel() {
        cancelled.set(true)
        // Cancel the active OkHttp call immediately WITHOUT waiting for `lock` so blocked reads abort fast.
        activeCallRef.getAndSet(null)?.cancel()
        runCatching { activeStream?.close() }
        runCatching { activeResponse?.close() }
    }

    override fun close() {
        cancel()
        synchronized(lock) {
            closeCurrentLocked()
        }
    }

    companion object {
        private val CONTENT_RANGE_TOTAL_REGEX = Regex("""bytes\s+\d+-\d+/(\d+)""", RegexOption.IGNORE_CASE)

        fun parseTotalLengthFromContentRange(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val match = CONTENT_RANGE_TOTAL_REGEX.find(header.trim()) ?: return null
            return match.groupValues.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L }
        }
    }
}
