package com.laughing.musicplayer.audio

import android.content.Context
import android.media.AudioFormat as AndroidAudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Fallback decoder bridge using Android [MediaExtractor] + [MediaCodec] to decode
 * Opus, WebM, HE-AAC, ALAC, APE, or any format rejected by Symphonia into PCM16 LE
 * pushed over a zero-copy [ByteBuffer.allocateDirect] into Rust `ExternalPcmFeed`.
 *
 * HTTP/YouTube Music streams are fed through [OkHttpRangeStreamReader] wrapped in a
 * custom [MediaDataSource] — eliminating raw `MediaExtractor.setDataSource(url)` stalls,
 * honoring cookies/proxy/pooling, reporting `seekSupported`, and never clamping
 * `sampleTime == -1` to `0L`.
 */
@UnstableApi
class MediaCodecPcmBridge(
    private val context: Context,
    private val proxyManager: NetworkProxyManager,
    private val telegramCore: TelegramCore,
    private val telegramFileResolver: TelegramFileResolver,
    private val cacheManager: CacheManager,
    private val logger: ActivityLogger,
    private val scope: CoroutineScope
) {
    private class SlotTask(
        val sessionId: Long,
        val job: Job,
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        val seekCoalescer: SeekRequestCoalescer = SeekRequestCoalescer(),
        val playbackPositionMs: AtomicLong = AtomicLong(0L),
        val activeRangeReader: AtomicReference<OkHttpRangeStreamReader?> = AtomicReference(null),
        @Volatile var seekSupported: Boolean = false
    )

    private val slotTasks = arrayOfNulls<SlotTask>(2)
    private val lock = Any()

    fun startDecodingSlot(
        engineHandle: Long,
        slot: Int,
        sessionId: Long,
        uri: String,
        knownDurationMs: Long,
        initialSeekMs: Long,
        makeActive: Boolean,
        onSeekSupportChanged: ((sessionId: Long, seekSupported: Boolean, httpStatus: Int, ttfbMs: Long) -> Unit)? = null,
        onFirstPcm: ((sessionId: Long, firstPcmMs: Long) -> Unit)? = null,
        onSeekApplied: ((sessionId: Long, seq: Long, actualMs: Long, seekElapsedMs: Long) -> Unit)? = null,
        onSeekRejected: ((sessionId: Long, seq: Long, preservedPosMs: Long, reason: String) -> Unit)? = null,
        onError: (String) -> Unit
    ) {
        val safeSlot = slot.coerceIn(0, 1)
        cancelSlot(safeSlot)

        val cancelled = AtomicBoolean(false)
        val coalescer = SeekRequestCoalescer()
        if (initialSeekMs > 0L) {
            coalescer.enqueue(initialSeekMs)
        }
        val playbackPos = AtomicLong(initialSeekMs.coerceAtLeast(0L))
        val activeReaderRef = AtomicReference<OkHttpRangeStreamReader?>(null)
        val startedAtMs = System.currentTimeMillis()
        var firstPcmReported = false

        lateinit var task: SlotTask

        val job = scope.launch(Dispatchers.IO) {
            var extractor: MediaExtractor? = null
            var codec: MediaCodec? = null
            var tgDataSource: TelegramAudioDataSource? = null
            var httpRangeReader: OkHttpRangeStreamReader? = null
            try {
                extractor = MediaExtractor()
                var sourceSeekSupported = true

                when {
                    uri.startsWith("tg://") -> {
                        val ds = TelegramAudioDataSource(
                            core = telegramCore,
                            fileResolver = telegramFileResolver,
                            cacheManager = cacheManager,
                            logger = logger,
                            externalScope = scope
                        )
                        tgDataSource = ds
                        val totalLen = ds.open(DataSpec(Uri.parse(uri)))
                        sourceSeekSupported = totalLen > 0L
                        extractor.setDataSource(object : MediaDataSource() {
                            private var currentPos = 0L
                            private val singleReadLock = Any()

                            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                                if (cancelled.get() || size <= 0) return -1
                                synchronized(singleReadLock) {
                                    if (position != currentPos) {
                                        ds.close()
                                        ds.open(
                                            DataSpec.Builder()
                                                .setUri(Uri.parse(uri))
                                                .setPosition(position)
                                                .build()
                                        )
                                        currentPos = position
                                    }
                                    val read = ds.read(buffer, offset, size)
                                    if (read == C.RESULT_END_OF_INPUT) return -1
                                    if (read > 0) currentPos += read
                                    return read
                                }
                            }

                            override fun getSize(): Long = if (totalLen > 0L) totalLen else -1L

                            override fun close() {
                                runCatching { ds.close() }
                            }
                        })
                        onSeekSupportChanged?.invoke(sessionId, sourceSeekSupported, 0, -1L)
                    }
                    uri.startsWith("http://") || uri.startsWith("https://") -> {
                        val reader = OkHttpRangeStreamReader(
                            httpClient = proxyManager.getStreamHttpClient(),
                            url = uri,
                            headers = mapOf("User-Agent" to YouTubeSessionCookieManager.DEFAULT_USER_AGENT)
                        )
                        httpRangeReader = reader
                        activeReaderRef.set(reader)
                        val meta = reader.open(0L)
                        sourceSeekSupported = meta.seekSupported
                        onSeekSupportChanged?.invoke(sessionId, meta.seekSupported, meta.httpStatus, meta.ttfbMs)
                        logger.log(
                            "RUST_CODEC",
                            "INFO",
                            "MediaCodec OkHttp Range opened slot=$safeSlot session=$sessionId status=${meta.httpStatus} ttfb_ms=${meta.ttfbMs} totalBytes=${meta.totalLength} seek_supported=${meta.seekSupported}"
                        )
                        extractor.setDataSource(object : MediaDataSource() {
                            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                                if (cancelled.get()) return -1
                                return reader.readAt(position, buffer, offset, size)
                            }

                            override fun getSize(): Long = if (reader.totalLength > 0L) reader.totalLength else -1L

                            override fun close() {
                                reader.close()
                            }
                        })
                    }
                    uri.startsWith("content://") -> {
                        extractor.setDataSource(context, Uri.parse(uri), null)
                        sourceSeekSupported = true
                        onSeekSupportChanged?.invoke(sessionId, true, 0, -1L)
                    }
                    uri.startsWith("file://") -> {
                        val path = Uri.parse(uri).path ?: uri
                        extractor.setDataSource(path)
                        sourceSeekSupported = true
                        onSeekSupportChanged?.invoke(sessionId, true, 0, -1L)
                    }
                    else -> {
                        extractor.setDataSource(File(uri).absolutePath)
                        sourceSeekSupported = true
                        onSeekSupportChanged?.invoke(sessionId, true, 0, -1L)
                    }
                }

                synchronized(lock) {
                    if (slotTasks[safeSlot]?.sessionId == sessionId) {
                        slotTasks[safeSlot]?.seekSupported = sourceSeekSupported
                    }
                }

                if (cancelled.get()) return@launch

                var audioTrackIndex = -1
                var inputFormat: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("audio/")) {
                        audioTrackIndex = i
                        inputFormat = fmt
                        break
                    }
                }
                if (audioTrackIndex < 0 || inputFormat == null) {
                    if (!cancelled.get()) onError("Không tìm thấy luồng âm thanh trong tệp MediaCodec")
                    return@launch
                }

                extractor.selectTrack(audioTrackIndex)
                val mime = inputFormat.getString(MediaFormat.KEY_MIME).orEmpty()
                val initialSampleRate = runCatching { inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) }
                    .getOrDefault(48_000)
                val initialChannels = runCatching { inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }
                    .getOrDefault(2)
                val formatDurationMs = runCatching {
                    inputFormat.getLong(MediaFormat.KEY_DURATION) / 1000L
                }.getOrDefault(0L)
                val resolvedDurationMs = if (knownDurationMs > 0L) knownDurationMs else formatDurationMs

                codec = MediaCodec.createDecoderByType(mime)
                codec.configure(inputFormat, null, null, 0)
                codec.start()

                if (!RustCoreBridge.engineLoadExternalPcm(
                        handle = engineHandle,
                        slot = safeSlot,
                        sampleRateHz = initialSampleRate,
                        channels = initialChannels,
                        knownDurationMs = resolvedDurationMs,
                        makeActive = makeActive
                    )
                ) {
                    if (!cancelled.get()) onError("Không thể khởi tạo ExternalPcm deck trên Rust engine")
                    return@launch
                }

                var activeSampleRate = initialSampleRate
                var activeChannels = initialChannels
                var inputDone = false
                var outputDone = false
                var pushedAudioMs = playbackPos.get().coerceAtLeast(0L)
                val bufferInfo = MediaCodec.BufferInfo()
                val directPcm = ByteBuffer.allocateDirect(DIRECT_PCM_CAPACITY).order(ByteOrder.LITTLE_ENDIAN)

                // Handle initial seek cleanly without ever clamping sampleTime == -1 to 0L
                coalescer.consumeLatest()?.let { req ->
                    val seekStart = System.currentTimeMillis()
                    if (!sourceSeekSupported) {
                        onSeekRejected?.invoke(sessionId, req.seq, playbackPos.get(), "stream_not_seekable")
                    } else {
                        val applied = executeExtractorSeek(
                            extractor = extractor,
                            codec = codec,
                            flushCodec = false,
                            targetMs = req.targetMs,
                            seekSupported = true
                        )
                        val elapsed = (System.currentTimeMillis() - seekStart).coerceAtLeast(0L)
                        if (applied != null) {
                            RustCoreBridge.engineConfigureExternalPcm(
                                engineHandle,
                                safeSlot,
                                activeSampleRate,
                                activeChannels,
                                applied
                            )
                            pushedAudioMs = applied
                            playbackPos.set(applied)
                            coalescer.markApplied(req.seq)
                            onSeekApplied?.invoke(sessionId, req.seq, applied, elapsed)
                        } else {
                            onSeekRejected?.invoke(sessionId, req.seq, playbackPos.get(), "extractor_sample_time_unknown")
                        }
                    }
                }

                while (isActive && !cancelled.get() && !outputDone) {
                    coalescer.consumeLatest()?.let { req ->
                        val seekStart = System.currentTimeMillis()
                        if (!sourceSeekSupported) {
                            logger.log(
                                "RUST_SEEK",
                                "WARN",
                                "Seek rejected (non-seekable) session=$sessionId seq=${req.seq} preserved_ms=${playbackPos.get()}"
                            )
                            onSeekRejected?.invoke(sessionId, req.seq, playbackPos.get(), "stream_not_seekable")
                        } else {
                            val applied = executeExtractorSeek(
                                extractor = extractor,
                                codec = codec,
                                flushCodec = true,
                                targetMs = req.targetMs,
                                seekSupported = true
                            )
                            val elapsed = (System.currentTimeMillis() - seekStart).coerceAtLeast(0L)
                            if (applied != null && coalescer.isLatest(req.seq)) {
                                inputDone = false
                                outputDone = false
                                RustCoreBridge.engineConfigureExternalPcm(
                                    engineHandle,
                                    safeSlot,
                                    activeSampleRate,
                                    activeChannels,
                                    applied
                                )
                                pushedAudioMs = applied
                                playbackPos.set(applied)
                                coalescer.markApplied(req.seq)
                                logger.log(
                                    "RUST_SEEK",
                                    "INFO",
                                    "Seek applied session=$sessionId seq=${req.seq} target_ms=${req.targetMs} actual_ms=$applied seek_ms=$elapsed"
                                )
                                onSeekApplied?.invoke(sessionId, req.seq, applied, elapsed)
                            } else if (applied == null) {
                                logger.log(
                                    "RUST_SEEK",
                                    "WARN",
                                    "Seek failed (sampleTime=-1) session=$sessionId seq=${req.seq} preserved_ms=${playbackPos.get()} seek_ms=$elapsed"
                                )
                                onSeekRejected?.invoke(sessionId, req.seq, playbackPos.get(), "extractor_sample_time_unknown")
                            }
                        }
                    }

                    // Keep decoded buffer ~4.5s ahead of playback cursor so RAM stays bounded
                    val curPosMs = playbackPos.get()
                    if (pushedAudioMs - curPosMs > MAX_AHEAD_DECODED_MS) {
                        delay(20L)
                        continue
                    }

                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                inBuf.clear()
                                val sampleSize = extractor.readSampleData(inBuf, 0)
                                if (sampleSize < 0) {
                                    codec.queueInputBuffer(
                                        inIdx,
                                        0,
                                        0,
                                        0L,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                    )
                                    inputDone = true
                                } else {
                                    val ptsUs = extractor.sampleTime.coerceAtLeast(0L)
                                    codec.queueInputBuffer(inIdx, 0, sampleSize, ptsUs, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = codec.outputFormat
                            val sr = runCatching { outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) }
                                .getOrDefault(activeSampleRate)
                            val ch = runCatching { outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }
                                .getOrDefault(activeChannels)
                            val enc = runCatching { outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING) }
                                .getOrDefault(AndroidAudioFormat.ENCODING_PCM_16BIT)
                            if (enc == AndroidAudioFormat.ENCODING_PCM_16BIT &&
                                (sr != activeSampleRate || ch != activeChannels)
                            ) {
                                activeSampleRate = sr
                                activeChannels = ch
                                RustCoreBridge.engineConfigureExternalPcm(
                                    engineHandle,
                                    safeSlot,
                                    sr,
                                    ch,
                                    pushedAudioMs
                                )
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0 &&
                                (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                            ) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                var remaining = bufferInfo.size
                                while (remaining > 0 && !cancelled.get()) {
                                    val chunkSize = minOf(remaining, DIRECT_PCM_CAPACITY)
                                    directPcm.clear()
                                    val prevLimit = outBuf.limit()
                                    outBuf.limit(outBuf.position() + chunkSize)
                                    directPcm.put(outBuf)
                                    outBuf.limit(prevLimit)
                                    directPcm.flip()
                                    if (!RustCoreBridge.enginePushExternalPcmDirect(
                                            handle = engineHandle,
                                            slot = safeSlot,
                                            directBuffer = directPcm,
                                            byteOffset = 0,
                                            byteLength = chunkSize
                                        )
                                    ) {
                                        cancelled.set(true)
                                        break
                                    }
                                    if (!firstPcmReported) {
                                        firstPcmReported = true
                                        val firstPcmMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
                                        logger.log(
                                            "RUST_CODEC",
                                            "INFO",
                                            "First PCM pushed slot=$safeSlot session=$sessionId first_pcm_ms=$firstPcmMs seek_supported=$sourceSeekSupported"
                                        )
                                        onFirstPcm?.invoke(sessionId, firstPcmMs)
                                    }
                                    val bytesPerFrame = (activeChannels.coerceAtLeast(1) * 2).toLong()
                                    val frames = chunkSize.toLong() / bytesPerFrame
                                    pushedAudioMs += (frames * 1000L) / activeSampleRate.coerceAtLeast(8_000)
                                    remaining -= chunkSize
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }

                if (!cancelled.get()) {
                    RustCoreBridge.engineFinishExternalPcm(engineHandle, safeSlot)
                }
            } catch (err: Throwable) {
                if (!cancelled.get()) {
                    logger.log("RUST_CODEC", "ERROR", "MediaCodec PCM fallback lỗi: ${err.message}")
                    onError(err.message ?: "Lỗi giải mã MediaCodec")
                }
            } finally {
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                runCatching { extractor?.release() }
                runCatching { httpRangeReader?.close() }
                activeReaderRef.set(null)
                runCatching { tgDataSource?.close() }
            }
        }

        task = SlotTask(
            sessionId = sessionId,
            job = job,
            cancelled = cancelled,
            seekCoalescer = coalescer,
            playbackPositionMs = playbackPos,
            activeRangeReader = activeReaderRef
        )
        synchronized(lock) {
            slotTasks[safeSlot] = task
        }
    }

    private fun executeExtractorSeek(
        extractor: MediaExtractor,
        codec: MediaCodec,
        flushCodec: Boolean,
        targetMs: Long,
        seekSupported: Boolean
    ): Long? {
        if (!seekSupported) return null
        return try {
            extractor.seekTo(targetMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            if (flushCodec) {
                codec.flush()
            }
            // CRITICAL: Do NOT clamp `-1` to `0L`! Return null so caller preserves current position.
            RustPlaybackStatePolicy.resolveSeekAppliedMs(
                extractorSampleTimeUs = extractor.sampleTime,
                seekSupported = seekSupported
            )
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Enqueues a latest-wins seek request for [slot]. Returns `false` if stream is known non-seekable.
     */
    fun requestSeek(slot: Int, positionMs: Long): SeekRequestCoalescer.SeekRequest? {
        val safeSlot = slot.coerceIn(0, 1)
        synchronized(lock) {
            val task = slotTasks[safeSlot] ?: return null
            if (!task.seekSupported) return null
            return task.seekCoalescer.enqueue(positionMs.coerceAtLeast(0L))
        }
    }

    fun isSlotSeekSupported(slot: Int): Boolean {
        val safeSlot = slot.coerceIn(0, 1)
        synchronized(lock) {
            return slotTasks[safeSlot]?.seekSupported == true
        }
    }

    fun updatePlaybackPosition(slot: Int, positionMs: Long) {
        val safeSlot = slot.coerceIn(0, 1)
        synchronized(lock) {
            slotTasks[safeSlot]?.playbackPositionMs?.set(positionMs.coerceAtLeast(0L))
        }
    }

    fun isSlotActive(slot: Int): Boolean {
        val safeSlot = slot.coerceIn(0, 1)
        synchronized(lock) {
            return slotTasks[safeSlot]?.job?.isActive == true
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
        old?.activeRangeReader?.getAndSet(null)?.cancel()
        old?.job?.cancel()
    }

    fun cancelAll() {
        cancelSlot(0)
        cancelSlot(1)
    }

    companion object {
        private const val DIRECT_PCM_CAPACITY = 64 * 1024
        private const val CODEC_TIMEOUT_US = 10_000L
        private const val MAX_AHEAD_DECODED_MS = 4_500L
    }
}
