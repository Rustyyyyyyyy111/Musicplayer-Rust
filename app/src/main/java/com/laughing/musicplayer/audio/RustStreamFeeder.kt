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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Streams raw encoded audio bytes (`http`/`https`, `tg://`, `content://`) into the Rust
 * decoder ring via a single reusable [ByteBuffer.allocateDirect] per active slot.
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
        val job: Job,
        val cancelled: AtomicBoolean = AtomicBoolean(false)
    )

    private val slotTasks = arrayOfNulls<FeederTask>(2)
    private val lock = Any()

    fun startFeedingSlot(
        engineHandle: Long,
        slot: Int,
        uri: String,
        extHint: String,
        knownDurationMs: Long,
        makeActive: Boolean,
        onStreamError: (Throwable) -> Unit
    ) {
        val safeSlot = slot.coerceIn(0, 1)
        cancelSlot(safeSlot)

        val cancelled = AtomicBoolean(false)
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
                            cancelled = cancelled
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
                            cancelled = cancelled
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
                            cancelled = cancelled
                        )
                    }
                    else -> {
                        throw IOException("Unsupported stream URI scheme for Rust feeder: $uri")
                    }
                }
            } catch (err: Throwable) {
                if (!cancelled.get()) {
                    logger.log("RUST_STREAM", "WARN", "Lỗi cấp luồng Rust deck $safeSlot: ${err.message}")
                    onStreamError(err)
                }
            }
        }

        synchronized(lock) {
            slotTasks[safeSlot] = FeederTask(job = job, cancelled = cancelled)
        }
    }

    private fun streamHttp(
        engineHandle: Long,
        slot: Int,
        url: String,
        extHint: String,
        knownDurationMs: Long,
        makeActive: Boolean,
        cancelled: AtomicBoolean
    ) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", YouTubeSessionCookieManager.DEFAULT_USER_AGENT)
            .build()
        val call = proxyManager.getStreamHttpClient().newCall(request)
        call.execute().use { response ->
            if (!response.isSuccessful) {
                throw RetryableYouTubeExtractionException(
                    kind = when (response.code) {
                        403, 410 -> PlaybackErrorKind.EXPIRED_URL
                        404 -> PlaybackErrorKind.HTTP_NOT_FOUND
                        429 -> PlaybackErrorKind.RATE_LIMITED
                        else -> PlaybackErrorKind.UNKNOWN
                    },
                    httpCode = response.code,
                    message = "HTTP ${response.code} khi tải luồng phát cho Rust engine"
                )
            }
            val body = response.body ?: throw IOException("Empty HTTP body")
            val contentLength = body.contentLength().takeIf { it > 0L } ?: -1L
            if (!RustCoreBridge.engineLoadStream(
                    handle = engineHandle,
                    slot = slot,
                    extHint = extHint,
                    totalBytes = contentLength,
                    knownDurationMs = knownDurationMs,
                    makeActive = makeActive
                )
            ) {
                throw IOException("Không thể mở Rust stream slot $slot")
            }

            val directBuf = ByteBuffer.allocateDirect(STREAM_CHUNK_BYTES)
            val byteBuf = ByteArray(STREAM_CHUNK_BYTES)
            body.byteStream().use { input ->
                while (!cancelled.get()) {
                    val read = input.read(byteBuf)
                    if (read < 0) break
                    if (read == 0) continue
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
    }

    private fun streamTelegram(
        engineHandle: Long,
        slot: Int,
        uri: String,
        extHint: String,
        knownDurationMs: Long,
        makeActive: Boolean,
        cancelled: AtomicBoolean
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
            while (!cancelled.get()) {
                val read = ds.read(byteBuf, 0, byteBuf.size)
                if (read == C.RESULT_END_OF_INPUT) break
                if (read <= 0) continue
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
        cancelled: AtomicBoolean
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
        input.use { stream ->
            while (!cancelled.get()) {
                val read = stream.read(byteBuf)
                if (read < 0) break
                if (read == 0) continue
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
