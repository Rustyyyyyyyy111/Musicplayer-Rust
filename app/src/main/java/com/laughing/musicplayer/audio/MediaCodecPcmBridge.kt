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

/**
 * Fallback decoder bridge using Android [MediaExtractor] + [MediaCodec] to decode
 * Opus, WebM, HE-AAC, ALAC, APE, or any format rejected by Symphonia into PCM16 LE
 * pushed over a zero-copy [ByteBuffer.allocateDirect] into Rust `ExternalPcmFeed`.
 */
@UnstableApi
class MediaCodecPcmBridge(
    private val context: Context,
    private val telegramCore: TelegramCore,
    private val telegramFileResolver: TelegramFileResolver,
    private val cacheManager: CacheManager,
    private val logger: ActivityLogger,
    private val scope: CoroutineScope
) {
    private class SlotTask(
        val job: Job,
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        val pendingSeekMs: AtomicLong = AtomicLong(-1L),
        val playbackPositionMs: AtomicLong = AtomicLong(0L)
    )

    private val slotTasks = arrayOfNulls<SlotTask>(2)
    private val lock = Any()

    fun startDecodingSlot(
        engineHandle: Long,
        slot: Int,
        uri: String,
        knownDurationMs: Long,
        initialSeekMs: Long,
        makeActive: Boolean,
        onError: (String) -> Unit
    ) {
        val safeSlot = slot.coerceIn(0, 1)
        cancelSlot(safeSlot)

        val cancelled = AtomicBoolean(false)
        val pendingSeek = AtomicLong(if (initialSeekMs > 0L) initialSeekMs else -1L)
        val playbackPos = AtomicLong(initialSeekMs.coerceAtLeast(0L))

        val job = scope.launch(Dispatchers.IO) {
            var extractor: MediaExtractor? = null
            var codec: MediaCodec? = null
            var tgDataSource: TelegramAudioDataSource? = null
            try {
                extractor = MediaExtractor()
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
                        extractor.setDataSource(object : MediaDataSource() {
                            private var currentPos = 0L
                            private val singleReadLock = Any()

                            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                                if (cancelled.get() || size <= 0) return 0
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
                    }
                    uri.startsWith("http://") || uri.startsWith("https://") -> {
                        extractor.setDataSource(
                            uri,
                            mapOf("User-Agent" to YouTubeSessionCookieManager.DEFAULT_USER_AGENT)
                        )
                    }
                    uri.startsWith("content://") -> {
                        extractor.setDataSource(context, Uri.parse(uri), null)
                    }
                    uri.startsWith("file://") -> {
                        val path = Uri.parse(uri).path ?: uri
                        extractor.setDataSource(path)
                    }
                    else -> {
                        extractor.setDataSource(File(uri).absolutePath)
                    }
                }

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
                var pushedAudioMs = initialSeekMs.coerceAtLeast(0L)
                val bufferInfo = MediaCodec.BufferInfo()
                val directPcm = ByteBuffer.allocateDirect(DIRECT_PCM_CAPACITY).order(ByteOrder.LITTLE_ENDIAN)

                if (initialSeekMs > 0L) {
                    extractor.seekTo(initialSeekMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    val actualMs = (extractor.sampleTime / 1000L).coerceAtLeast(0L)
                    RustCoreBridge.engineConfigureExternalPcm(
                        engineHandle,
                        safeSlot,
                        activeSampleRate,
                        activeChannels,
                        actualMs
                    )
                    pushedAudioMs = actualMs
                    pendingSeek.set(-1L)
                }

                while (isActive && !cancelled.get() && !outputDone) {
                    val seekTargetMs = pendingSeek.getAndSet(-1L)
                    if (seekTargetMs >= 0L) {
                        extractor.seekTo(seekTargetMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                        codec.flush()
                        inputDone = false
                        outputDone = false
                        val actualMs = (extractor.sampleTime / 1000L).coerceAtLeast(0L)
                        RustCoreBridge.engineConfigureExternalPcm(
                            engineHandle,
                            safeSlot,
                            activeSampleRate,
                            activeChannels,
                            actualMs
                        )
                        pushedAudioMs = actualMs
                    }

                    // Keep decoded buffer ~4s ahead of playback cursor so RAM stays bounded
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
                runCatching { tgDataSource?.close() }
            }
        }

        synchronized(lock) {
            slotTasks[safeSlot] = SlotTask(
                job = job,
                cancelled = cancelled,
                pendingSeekMs = pendingSeek,
                playbackPositionMs = playbackPos
            )
        }
    }

    fun requestSeek(slot: Int, positionMs: Long) {
        val safeSlot = slot.coerceIn(0, 1)
        synchronized(lock) {
            slotTasks[safeSlot]?.let { task ->
                task.playbackPositionMs.set(positionMs.coerceAtLeast(0L))
                task.pendingSeekMs.set(positionMs.coerceAtLeast(0L))
            }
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
