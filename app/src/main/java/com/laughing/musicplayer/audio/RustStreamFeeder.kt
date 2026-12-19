package com.laughing.musicplayer.audio

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import com.laughing.musicplayer.core.util.ActivityLogger
import com.laughing.musicplayer.data.storage.CacheManager
import com.laughing.musicplayer.data.telegram.TelegramAudioDataSource
import com.laughing.musicplayer.data.telegram.TelegramCore
import com.laughing.musicplayer.data.telegram.TelegramFileResolver
import com.laughing.musicplayer.data.youtube.YouTubeSessionCookieManager
import com.laughing.musicplayer.integrations.NetworkProxyManager
import com.laughing.musicplayer.nativebridge.RustCoreBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Streams raw encoded audio bytes (`http`/`https`, `tg://`, `content://`) into the Rust
 * decoder sliding-window buffer via a single reusable [ByteBuffer.allocateDirect] per slot.
 *
 * Uses [OkHttpRangeStreamReader] for HTTP/YouTube Music streams so proxy auth, session cookies,
 * connection pooling, `ttfb_ms` telemetry, `seekSupported` probing, and instant socket cancel work uniformly.
 */
@UnstableApi
class RustStreamFeeder(
    private val context: Context,
    private val proxyManager: NetworkProxyManager,
    private val telegramCore: TelegramCore,
    private val telegramFileResolver: TelegramFileResolver,
    private val cacheManager: CacheManager,
    private val logger: ActivityLogger,
    private val scope: CoroutineScope
) {
    private class FeederTask(
        val sessionId: Long,
        val job: Job,
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        val activeReader: AtomicReference<OkHttpRangeStreamReader?> = AtomicReference(null)
    )

    private val slotTasks = arrayOfNulls<FeederTask>(2)
    private val lock = Any()

    fun startFeedingSlot(
        engineHandle: Long,
        slot: Int,
        sessionId: Long,
        uri: String,
        extHint: String,
        knownDurationMs: Long,
        makeActive: Boolean,
        startByteOffset: Long = 0L,
        onMetadata: ((RangeStreamMetadata) -> Unit)? = null,
        onFirstBytes: ((firstChunkElapsedMs: Long) -> Unit)? = null,
        onStreamError: (Throwable) -> Unit
    ) {
        val safeSlot = slot.coerceIn(0, 1)
        cancelSlot(safeSlot)

        val cancelled = AtomicBoolean(false)
        val activeReaderRef = AtomicReference<OkHttpRangeStreamReader?>(null)
        val startedAtMs = System.currentTimeMillis()

        val job = scope.launch(Dispatchers.IO) {
            try {
                when {
                    uri.startsWith("http://") || uri.startsWith("https://") -> {
                        streamHttp(
                            engineHandle = engineHandle,
                            slot = safeSlot,
                            url = uri,
                            extHint = extHint,
                            knownDurationMs = knownDurationMs,
                            makeActive = makeActive,
                            startByteOffset = startByteOffset,
                            startedAtMs = startedAtMs,
                            cancelled = cancelled,
                            activeReaderRef = activeReaderRef,
                            onMetadata = onMetadata,
                            onFirstBytes = onFirstBytes
                        )
                    }
                    uri.startsWith("tg://") -> {
                        streamTelegram(
                            engineHandle = engineHandle,
                            slot = safeSlot,
                            uri = uri,
                            extHint = extHint,
                            knownDurationMs = knownDurationMs,
                            makeActive = makeActive,
                            startedAtMs = startedAtMs,
                            cancelled = cancelled,
                            onFirstBytes = onFirstBytes
                        )
                    }
                    uri.startsWith("content://") -> {
                        streamContentUri(
                            engineHandle = engineHandle,
                            slot = safeSlot,
                            uri = uri,
                            extHint = extHint,
                            knownDurationMs = knownDurationMs,
                            makeActive = makeActive,
                            startedAtMs = startedAtMs,
                            cancelled = cancelled,
                            onFirstBytes = onFirstBytes
                        )
                    }
                    else -> {
                        throw IOException("Unsupported stream URI scheme for Rust feeder: $uri")
                    }
                }
            } catch (err: Throwable) {
                if (!cancelled.get()) {
                    logger.log("RUST_STREAM", "WARN", "Lỗi cấp luồng Rust deck $safeSlot (session=$sessionId): ${err.message}")
                    onStreamError(err)
                }
            } finally {
                activeReaderRef.getAndSet(null)?.close()
            }
        }

        synchronized(lock) {
            slotTasks[safeSlot] = FeederTask(
                sessionId = sessionId,
                job = job,
                cancelled = cancelled,
                activeReader = activeReaderRef
            )
        }
    }

    private fun streamHttp(
        engineHandle: Long,
        slot: Int,
        url: String,
        extHint: String,
        knownDurationMs: Long,
        makeActive: Boolean,
        startByteOffset: Long,
        startedAtMs: Long,
        cancelled: AtomicBoolean,
        activeReaderRef: AtomicReference<OkHttpRangeStreamReader?>,
        onMetadata: ((RangeStreamMetadata) -> Unit)?,
        onFirstBytes: ((Long) -> Unit)?
    ) {
        val reader = OkHttpRangeStreamReader(
            httpClient = proxyManager.getStreamHttpClient(),
            url = url,
            headers = mapOf("User-Agent" to YouTubeSessionCookieManager.DEFAULT_USER_AGENT),
            onMetadata = onMetadata
        )
        activeReaderRef.set(reader)

        val meta = try {
            reader.open(startByteOffset.coerceAtLeast(0L))
        } catch (err: RangeStreamHttpException) {
            throw RetryableYouTubeExtractionException(
                kind = when (err.httpStatus) {
                    403, 410 -> PlaybackErrorKind.EXPIRED_URL
                    404 -> PlaybackErrorKind.HTTP_NOT_FOUND
                    429 -> PlaybackErrorKind.RATE_LIMITED
                    else -> PlaybackErrorKind.UNKNOWN
                },
                httpCode = err.httpStatus,
                message = "HTTP ${err.httpStatus} khi tải luồng phát cho Rust engine"
            )
        }

        logger.log(
            "RUST_STREAM",
            "INFO",
            "HTTP Range opened slot=$slot status=${meta.httpStatus} ttfb_ms=${meta.ttfbMs} totalBytes=${meta.totalLength} seek_supported=${meta.seekSupported}"
        )

        if (cancelled.get()) return

        if (!RustCoreBridge.engineLoadStream(
                handle = engineHandle,
                slot = slot,
                extHint = extHint,
                totalBytes = meta.totalLength,
                knownDurationMs = knownDurationMs,
                makeActive = makeActive
            )
        ) {
            throw IOException("Không thể mở Rust stream slot $slot")
        }

        val directBuf = ByteBuffer.allocateDirect(STREAM_CHUNK_BYTES)
        val byteBuf = ByteArray(STREAM_CHUNK_BYTES)
        var firstChunkReported = false
        while (!cancelled.get()) {
            val read = reader.readNext(byteBuf, 0, byteBuf.size)
            if (read < 0) break
            if (read == 0) continue
            if (!firstChunkReported) {
                firstChunkReported = true
                val elapsed = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
                onFirstBytes?.invoke(elapsed)
            }
            directBuf.clear()
            directBuf.put(byteBuf, 0, read)
            directBuf.flip()
            if (!RustCoreBridge.engineAppendStreamDirect(engineHandle, slot, directBuf, 0, read)) {
                break
            }
        }
        if (!cancelled.get()) {
            RustCoreBridge.engineFinishStream(engineHandle, slot)
        }
    }

    private fun streamTelegram(
        engineHandle: Long,
        slot: Int,
        uri: String,
        extHint: String,
        knownDurationMs: Long,
        makeActive: Boolean,
        startedAtMs: Long,
        cancelled: AtomicBoolean,
        onFirstBytes: ((Long) -> Unit)?
    ) {
        val ds = TelegramAudioDataSource(
            core = telegramCore,
            fileResolver = telegramFileResolver,
            cacheManager = cacheManager,
            logger = logger,
            externalScope = scope
        )
        try {
            val totalLen = ds.open(DataSpec(Uri.parse(uri))).takeIf { it > 0L } ?: -1L
            if (!RustCoreBridge.engineLoadStream(
                    handle = engineHandle,
                    slot = slot,
                    extHint = extHint,
                    totalBytes = totalLen,
                    knownDurationMs = knownDurationMs,
                    makeActive = makeActive
                )
            ) {
                throw IOException("Không thể mở Rust stream Telegram slot $slot")
            }
            val directBuf = ByteBuffer.allocateDirect(STREAM_CHUNK_BYTES)
            val byteBuf = ByteArray(STREAM_CHUNK_BYTES)
            var firstChunkReported = false
            while (!cancelled.get()) {
                val read = ds.read(byteBuf, 0, byteBuf.size)
                if (read == C.RESULT_END_OF_INPUT) break
                if (read <= 0) continue
                if (!firstChunkReported) {
                    firstChunkReported = true
                    onFirstBytes?.invoke((System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L))
                }
                directBuf.clear()
                directBuf.put(byteBuf, 0, read)
                directBuf.flip()
                if (!RustCoreBridge.engineAppendStreamDirect(engineHandle, slot, directBuf, 0, read)) {
                    break
                }
            }
            if (!cancelled.get()) {
                RustCoreBridge.engineFinishStream(engineHandle, slot)
            }
        } finally {
            runCatching { ds.close() }
        }
    }

    private fun streamContentUri(
        engineHandle: Long,
        slot: Int,
        uri: String,
        extHint: String,
        knownDurationMs: Long,
        makeActive: Boolean,
        startedAtMs: Long,
        cancelled: AtomicBoolean,
        onFirstBytes: ((Long) -> Unit)?
    ) {
        val parsed = Uri.parse(uri)
        val totalLen = runCatching {
            context.contentResolver.openAssetFileDescriptor(parsed, "r")?.use { it.length }
        }.getOrNull()?.takeIf { it > 0L } ?: -1L

        if (!RustCoreBridge.engineLoadStream(
                handle = engineHandle,
                slot = slot,
                extHint = extHint,
                totalBytes = totalLen,
                knownDurationMs = knownDurationMs,
                makeActive = makeActive
            )
        ) {
            throw IOException("Không thể mở Rust stream SAF slot $slot")
        }

        val input = context.contentResolver.openInputStream(parsed)
            ?: throw IOException("Không thể mở InputStream từ $uri")
        val directBuf = ByteBuffer.allocateDirect(STREAM_CHUNK_BYTES)
        val byteBuf = ByteArray(STREAM_CHUNK_BYTES)
        var firstChunkReported = false
        input.use { stream ->
            while (!cancelled.get()) {
                val read = stream.read(byteBuf)
                if (read < 0) break
                if (read == 0) continue
                if (!firstChunkReported) {
                    firstChunkReported = true
                    onFirstBytes?.invoke((System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L))
                }
                directBuf.clear()
                directBuf.put(byteBuf, 0, read)
                directBuf.flip()
                if (!RustCoreBridge.engineAppendStreamDirect(engineHandle, slot, directBuf, 0, read)) {
                    break
                }
            }
        }
        if (!cancelled.get()) {
            RustCoreBridge.engineFinishStream(engineHandle, slot)
        }
    }

    fun cancelSlot(slot: Int) {
        val safeSlot = slot.coerceIn(0, 1)
        val old = synchronized(lock) {
            val prev = slotTasks[safeSlot]
            slotTasks[safeSlot] = null
            prev
        }
        old?.cancelled?.set(true)
        old?.activeReader?.getAndSet(null)?.cancel()
        old?.job?.cancel()
    }

    fun cancelAll() {
        cancelSlot(0)
        cancelSlot(1)
    }

    companion object {
        private const val STREAM_CHUNK_BYTES = 64 * 1024
    }
}
