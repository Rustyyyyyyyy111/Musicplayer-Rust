package com.laughing.musicplayer.audio

import android.content.Context
import android.net.Uri
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.EqState
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.util.ActivityLogger
import com.laughing.musicplayer.data.storage.CacheManager
import com.laughing.musicplayer.data.telegram.TelegramCore
import com.laughing.musicplayer.data.telegram.TelegramFileResolver
import com.laughing.musicplayer.integrations.NetworkProxyManager
import com.laughing.musicplayer.nativebridge.RustCoreBridge
import com.laughing.musicplayer.nativebridge.RustEngineSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

sealed interface RustSeekResult {
    data class Accepted(val seq: Long, val targetMs: Long) : RustSeekResult
    data class RejectedNonSeekable(val preservedMs: Long) : RustSeekResult
    data class Failed(val preservedMs: Long, val reason: String) : RustSeekResult
}

/**
 * Coordinates the Rust-first dual-deck audio engine (`libmusicplayer_core.so`) with
 * Oboe/AAudio/OpenSL ES native output, Symphonia decoding, OkHttp Range streaming feeds,
 * and [MediaCodecPcmBridge] fallback for Opus/HE-AAC/ALAC/WebM tracks.
 *
 * All native initialization and teardown are safe to run off the Main thread with
 * explicit timeouts, `generationId`/`sessionId` callback fencing, and latest-wins seeking.
 */
@UnstableApi
class RustAudioEngineController(
    context: Context,
    telegramCore: TelegramCore,
    telegramFileResolver: TelegramFileResolver,
    cacheManager: CacheManager,
    proxyManager: NetworkProxyManager,
    private val logger: ActivityLogger,
    private val scope: CoroutineScope
) {
    data class SlotMedia(
        val sessionId: Long,
        val track: Track,
        val uri: String,
        val mimeType: String? = null,
        val extHint: String = "",
        val durationMs: Long = 0L,
        val initialSeekMs: Long = 0L,
        val replayGainDb: Float = 0f,
        val usingMediaCodec: Boolean = false,
        val codecFallbackTriggered: Boolean = false,
        val isLocalFile: Boolean = false,
        val totalStreamBytes: Long = -1L,
        val seekSupported: Boolean = false
    )

    private val streamFeeder = RustStreamFeeder(
        context = context,
        proxyManager = proxyManager,
        telegramCore = telegramCore,
        telegramFileResolver = telegramFileResolver,
        cacheManager = cacheManager,
        logger = logger,
        scope = scope
    )

    private val mediaCodecBridge = MediaCodecPcmBridge(
        context = context,
        proxyManager = proxyManager,
        telegramCore = telegramCore,
        telegramFileResolver = telegramFileResolver,
        cacheManager = cacheManager,
        logger = logger,
        scope = scope
    )

    private val initMutex = Mutex()
    private val initLock = Any()
    private val sessionCounter = AtomicLong(0L)
    private val seekSeqCounter = AtomicLong(0L)
    private val asyncOpenPending = AtomicBoolean(false)

    @Volatile
    private var engineHandle: Long = 0L

    @Volatile
    private var activeSlotIndex: Int = 0

    @Volatile
    private var activeGenerationId: Long = 0L

    @Volatile
    private var activeSessionId: Long = 0L

    @Volatile
    private var activeSeekSupported: Boolean = true

    @Volatile
    private var lastReportedSeekErrorCode: Int = RustEngineSnapshot.ERROR_NONE

    private val slotMedia = arrayOfNulls<SlotMedia>(2)
    private val snapshotBuffer = LongArray(RustEngineSnapshot.WIRE_FIELD_COUNT)

    private val _snapshot = MutableStateFlow(RustEngineSnapshot())
    internal val snapshot: StateFlow<RustEngineSnapshot> = _snapshot.asStateFlow()

    var onSlotError: ((sessionId: Long, slot: Int, message: String, throwable: Throwable?) -> Unit)? = null
    var onSeekCapabilityChanged: ((sessionId: Long, seekSupported: Boolean, httpStatus: Int, ttfbMs: Long) -> Unit)? = null
    var onFirstAudioReady: ((sessionId: Long, firstAudioMs: Long) -> Unit)? = null
    var onSeekApplied: ((sessionId: Long, seq: Long, actualMs: Long, elapsedMs: Long) -> Unit)? = null
    var onSeekRejected: ((sessionId: Long, seq: Long, preservedPosMs: Long, reason: String) -> Unit)? = null

    fun setGenerationId(generationId: Long) {
        activeGenerationId = generationId
    }

    fun currentGenerationId(): Long = activeGenerationId

    fun currentSessionId(): Long = activeSessionId

    fun isAsyncOpenPending(): Boolean = asyncOpenPending.get()

    fun isActiveStreamSeekSupported(): Boolean = activeSeekSupported

    /**
     * Initializes the native Rust audio engine off the Main thread with an explicit timeout.
     * Single-flight guarded so concurrent callers share one initialization attempt.
     */
    suspend fun ensureInitializedAsync(timeoutMs: Long = INIT_TIMEOUT_MS): Boolean {
        if (!RustCoreBridge.isNativeAvailable()) return false
        if (engineHandle > 0L) return true
        return initMutex.withLock {
            if (engineHandle > 0L) return@withLock true
            val result = withTimeoutOrNull(timeoutMs) {
                withContext(Dispatchers.IO) {
                    ensureInitialized()
                }
            }
            if (result == null) {
                logger.log("RUST_AUDIO", "ERROR", "Rust Audio Engine init timed out after ${timeoutMs}ms")
                false
            } else {
                result
            }
        }
    }

    fun ensureInitialized(): Boolean {
        if (!RustCoreBridge.isNativeAvailable()) return false
        if (engineHandle > 0L) return true
        return synchronized(initLock) {
            if (engineHandle > 0L) return@synchronized true
            val start = System.currentTimeMillis()
            val handle = RustCoreBridge.createAudioEngine(48_000) ?: return@synchronized false
            engineHandle = handle
            val snap = pollSnapshot()
            val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(0L)
            logger.log(
                "RUST_AUDIO",
                "INFO",
                "Rust Audio Engine initialized in ${elapsed}ms (handle=$handle, backend=${snap.backendLabel}, sr=${snap.sampleRateHz}Hz)"
            )
            true
        }
    }

    fun isInitialized(): Boolean = engineHandle > 0L && RustCoreBridge.isNativeAvailable()

    fun activeSlot(): Int = activeSlotIndex

    fun activeSlotMedia(): SlotMedia? = slotMedia[activeSlotIndex]

    fun slotMedia(slot: Int): SlotMedia? = slotMedia[slot.coerceIn(0, 1)]

    fun loadActiveTrack(
        track: Track,
        uri: String,
        mimeType: String?,
        seekToMs: Long,
        replayGainDb: Float,
        eqState: EqState,
        generationId: Long = activeGenerationId
    ): Boolean {
        activeGenerationId = generationId
        return loadSlot(
            slot = activeSlotIndex,
            track = track,
            uri = uri,
            mimeType = mimeType,
            seekToMs = seekToMs,
            replayGainDb = replayGainDb,
            eqState = eqState,
            makeActive = true
        )
    }

    fun loadStandbyTrack(
        track: Track,
        uri: String,
        mimeType: String?,
        replayGainDb: Float,
        eqState: EqState
    ): Pair<Int, Boolean> {
        val standbySlot = 1 - activeSlotIndex
        val ok = loadSlot(
            slot = standbySlot,
            track = track,
            uri = uri,
            mimeType = mimeType,
            seekToMs = 0L,
            replayGainDb = replayGainDb,
            eqState = eqState,
            makeActive = false
        )
        return standbySlot to ok
    }

    private fun loadSlot(
        slot: Int,
        track: Track,
        uri: String,
        mimeType: String?,
        seekToMs: Long,
        replayGainDb: Float,
        eqState: EqState,
        makeActive: Boolean
    ): Boolean {
        if (!ensureInitialized()) return false
        val handle = engineHandle
        val safeSlot = slot.coerceIn(0, 1)
        val sessionId = sessionCounter.incrementAndGet()
        streamFeeder.cancelSlot(safeSlot)
        mediaCodecBridge.cancelSlot(safeSlot)

        val localFilePath = resolveLocalFilePath(uri)
        val isLocal = localFilePath != null || uri.startsWith("content://")
        val durationMs = track.durationMs.coerceAtLeast(0L)
        val extHint = resolveExtHint(track, uri, mimeType)
        val preferMediaCodec = shouldPreferMediaCodec(track, uri, mimeType, extHint)

        if (makeActive) {
            activeSlotIndex = safeSlot
            activeSessionId = sessionId
            asyncOpenPending.set(true)
            activeSeekSupported = isLocal
            lastReportedSeekErrorCode = RustEngineSnapshot.ERROR_NONE
        }

        val info = SlotMedia(
            sessionId = sessionId,
            track = track,
            uri = uri,
            mimeType = mimeType,
            extHint = extHint,
            durationMs = durationMs,
            initialSeekMs = seekToMs.coerceAtLeast(0L),
            replayGainDb = replayGainDb,
            usingMediaCodec = preferMediaCodec,
            codecFallbackTriggered = preferMediaCodec,
            isLocalFile = isLocal,
            seekSupported = isLocal
        )
        slotMedia[safeSlot] = info
        syncEqAndReplayGain(eqState)

        if (preferMediaCodec) {
            logger.log(
                "RUST_AUDIO",
                "INFO",
                "Routing '${track.title}' ($extHint) via OkHttp Range + MediaCodec PCM16 -> Rust Engine (slot=$safeSlot, session=$sessionId)"
            )
            mediaCodecBridge.startDecodingSlot(
                engineHandle = handle,
                slot = safeSlot,
                sessionId = sessionId,
                uri = uri,
                knownDurationMs = durationMs,
                initialSeekMs = seekToMs.coerceAtLeast(0L),
                makeActive = makeActive,
                onSeekSupportChanged = { sid, supported, httpStatus, ttfbMs ->
                    if (sid == activeSessionId && makeActive) {
                        activeSeekSupported = supported
                        slotMedia[safeSlot] = slotMedia[safeSlot]?.copy(seekSupported = supported)
                        onSeekCapabilityChanged?.invoke(sid, supported, httpStatus, ttfbMs)
                    }
                },
                onFirstPcm = { sid, firstPcmMs ->
                    if (sid == activeSessionId && makeActive) {
                        asyncOpenPending.set(false)
                        onFirstAudioReady?.invoke(sid, firstPcmMs)
                    }
                },
                onSeekApplied = { sid, seq, actualMs, elapsedMs ->
                    if (sid == activeSessionId) {
                        onSeekApplied?.invoke(sid, seq, actualMs, elapsedMs)
                    }
                },
                onSeekRejected = { sid, seq, preservedMs, reason ->
                    if (sid == activeSessionId) {
                        onSeekRejected?.invoke(sid, seq, preservedMs, reason)
                    }
                },
                onError = { msg ->
                    if (sessionId == activeSessionId) asyncOpenPending.set(false)
                    onSlotError?.invoke(sessionId, safeSlot, msg, null)
                }
            )
            return true
        }

        if (localFilePath != null) {
            val loaded = RustCoreBridge.engineLoadFile(
                handle = handle,
                slot = safeSlot,
                path = localFilePath,
                extHint = extHint,
                knownDurationMs = durationMs,
                makeActive = makeActive
            )
            if (loaded && makeActive) {
                asyncOpenPending.set(false)
                activeSeekSupported = true
                onSeekCapabilityChanged?.invoke(sessionId, true, 0, 0L)
                if (seekToMs > 0L) {
                    RustCoreBridge.engineSeekMs(handle, seekToMs)
                }
            } else if (!loaded && makeActive) {
                asyncOpenPending.set(false)
            }
            return loaded
        }

        streamFeeder.startFeedingSlot(
            engineHandle = handle,
            slot = safeSlot,
            sessionId = sessionId,
            uri = uri,
            extHint = extHint,
            knownDurationMs = durationMs,
            makeActive = makeActive,
            startByteOffset = 0L,
            onMetadata = { meta ->
                if (sessionId == activeSessionId && makeActive) {
                    activeSeekSupported = meta.seekSupported
                    slotMedia[safeSlot] = slotMedia[safeSlot]?.copy(
                        totalStreamBytes = meta.totalLength,
                        seekSupported = meta.seekSupported
                    )
                    onSeekCapabilityChanged?.invoke(sessionId, meta.seekSupported, meta.httpStatus, meta.ttfbMs)
                }
            },
            onFirstBytes = { elapsedMs ->
                if (sessionId == activeSessionId && makeActive) {
                    asyncOpenPending.set(false)
                    onFirstAudioReady?.invoke(sessionId, elapsedMs)
                }
            },
            onStreamError = { err ->
                if (sessionId == activeSessionId) asyncOpenPending.set(false)
                onSlotError?.invoke(sessionId, safeSlot, err.message ?: "Stream error", err)
            }
        )
        return true
    }

    fun play(): Boolean {
        val handle = engineHandle
        if (handle <= 0L) return false
        return RustCoreBridge.enginePlay(handle)
    }

    fun pause(): Boolean {
        val handle = engineHandle
        if (handle <= 0L) return false
        return RustCoreBridge.enginePause(handle)
    }

    /**
     * Cancels active stream/MediaCodec feeders immediately and stops Rust decks on IO.
     */
    suspend fun stopAsync(timeoutMs: Long = STOP_TIMEOUT_MS) {
        activeSessionId = sessionCounter.incrementAndGet()
        asyncOpenPending.set(false)
        streamFeeder.cancelAll()
        mediaCodecBridge.cancelAll()
        slotMedia[0] = null
        slotMedia[1] = null
        val handle = engineHandle
        if (handle > 0L) {
            val ok = withTimeoutOrNull(timeoutMs) {
                withContext(Dispatchers.IO) {
                    RustCoreBridge.engineStop(handle)
                }
            }
            if (ok == null) {
                logger.log("RUST_AUDIO", "WARN", "Rust engineStop timed out after ${timeoutMs}ms")
            }
        }
        _snapshot.value = _snapshot.value.copy(
            engineState = RustEngineSnapshot.STATE_IDLE,
            isCrossfading = false,
            positionMs = 0L
        )
    }

    fun stop() {
        activeSessionId = sessionCounter.incrementAndGet()
        asyncOpenPending.set(false)
        streamFeeder.cancelAll()
        mediaCodecBridge.cancelAll()
        slotMedia[0] = null
        slotMedia[1] = null
        val handle = engineHandle
        if (handle > 0L) {
            RustCoreBridge.engineStop(handle)
        }
        _snapshot.value = _snapshot.value.copy(
            engineState = RustEngineSnapshot.STATE_IDLE,
            isCrossfading = false,
            positionMs = 0L
        )
    }

    fun clearStandbySlot() {
        val standbySlot = 1 - activeSlotIndex
        streamFeeder.cancelSlot(standbySlot)
        mediaCodecBridge.cancelSlot(standbySlot)
        slotMedia[standbySlot] = null
        val handle = engineHandle
        if (handle > 0L) {
            RustCoreBridge.engineClearSlot(handle, standbySlot)
        }
    }

    fun seekTo(positionMs: Long): Boolean {
        return requestSeek(positionMs) is RustSeekResult.Accepted
    }

    fun requestSeek(positionMs: Long): RustSeekResult {
        val handle = engineHandle
        val preservedPos = _snapshot.value.positionMs.coerceAtLeast(0L)
        if (handle <= 0L) {
            return RustSeekResult.Failed(preservedPos, "engine_not_initialized")
        }
        val media = slotMedia[activeSlotIndex]
        val clamped = positionMs.coerceAtLeast(0L)

        if (media != null && RustPlaybackStatePolicy.shouldRejectSeek(activeSeekSupported, media.isLocalFile)) {
            logger.log(
                "RUST_SEEK",
                "WARN",
                "Seek rejected (non-seekable stream) session=${media.sessionId} preserved_ms=$preservedPos"
            )
            return RustSeekResult.RejectedNonSeekable(preservedPos)
        }

        if (mediaCodecBridge.isSlotActive(activeSlotIndex)) {
            val req = mediaCodecBridge.requestSeek(activeSlotIndex, clamped)
                ?: return RustSeekResult.RejectedNonSeekable(preservedPos)
            return RustSeekResult.Accepted(req.seq, req.targetMs)
        }

        // For progressive HTTP Symphonia streams (non-local, non-MediaCodec), re-open Range if known byte length.
        if (media != null && !media.isLocalFile && !media.usingMediaCodec) {
            val totalBytes = media.totalStreamBytes
            val durMs = media.durationMs.takeIf { it > 0L } ?: _snapshot.value.durationMs
            if (media.seekSupported && totalBytes > 0L && durMs > 0L &&
                (media.uri.startsWith("http://") || media.uri.startsWith("https://"))
            ) {
                val targetByte = ((clamped.toDouble() / durMs.toDouble()) * totalBytes.toDouble())
                    .toLong()
                    .coerceIn(0L, (totalBytes - 1L).coerceAtLeast(0L))
                val seq = seekSeqCounter.incrementAndGet()
                val seekStart = System.currentTimeMillis()
                streamFeeder.startFeedingSlot(
                    engineHandle = handle,
                    slot = activeSlotIndex,
                    sessionId = media.sessionId,
                    uri = media.uri,
                    extHint = media.extHint,
                    knownDurationMs = durMs,
                    makeActive = true,
                    startByteOffset = targetByte,
                    onFirstBytes = {
                        val elapsed = (System.currentTimeMillis() - seekStart).coerceAtLeast(0L)
                        onSeekApplied?.invoke(media.sessionId, seq, clamped, elapsed)
                    },
                    onStreamError = { err ->
                        onSeekRejected?.invoke(media.sessionId, seq, preservedPos, err.message ?: "range_seek_failed")
                    }
                )
                return RustSeekResult.Accepted(seq, clamped)
            }
            return RustSeekResult.RejectedNonSeekable(preservedPos)
        }

        val seq = seekSeqCounter.incrementAndGet()
        val ok = RustCoreBridge.engineSeekMs(handle, clamped)
        return if (ok) {
            RustSeekResult.Accepted(seq, clamped)
        } else {
            RustSeekResult.Failed(preservedPos, "native_seek_failed")
        }
    }

    fun setVolume(volume: Float): Boolean {
        val handle = engineHandle
        if (handle <= 0L) return false
        return RustCoreBridge.engineSetVolume(handle, volume.coerceIn(0f, 1.5f))
    }

    fun setCrossfadeSeconds(seconds: Int): Boolean {
        val handle = engineHandle
        if (handle <= 0L) return false
        return RustCoreBridge.engineSetCrossfadeSec(handle, seconds.coerceIn(0, 12))
    }

    fun triggerCrossfadeToSlot(targetSlot: Int): Boolean {
        val handle = engineHandle
        if (handle <= 0L) return false
        return RustCoreBridge.engineTriggerCrossfade(handle, targetSlot.coerceIn(0, 1))
    }

    fun switchActiveSlot(targetSlot: Int): Boolean {
        val handle = engineHandle
        if (handle <= 0L) return false
        val safe = targetSlot.coerceIn(0, 1)
        activeSlotIndex = safe
        return RustCoreBridge.engineSwitchActiveSlot(handle, safe)
    }

    fun updateSlotReplayGain(slot: Int, replayGainDb: Float, eqState: EqState) {
        val safe = slot.coerceIn(0, 1)
        slotMedia[safe] = slotMedia[safe]?.copy(replayGainDb = replayGainDb)
        syncEqAndReplayGain(eqState)
    }

    fun syncEqAndReplayGain(eqState: EqState): Boolean {
        val handle = engineHandle
        if (handle <= 0L) return false
        val gains = FloatArray(10) { idx -> eqState.bandGainsDb.getOrElse(idx) { 0f } }
        val rg0 = slotMedia[0]?.replayGainDb ?: 0f
        val rg1 = slotMedia[1]?.replayGainDb ?: 0f
        return RustCoreBridge.engineUpdateEqSettings(
            handle = handle,
            enabled = eqState.enabled,
            bandGainsDb = gains,
            preampDb = eqState.preampDb,
            clippingProtection = eqState.clippingProtection,
            loudnessNormalization = eqState.loudnessNormalization,
            rgDbSlot0 = rg0,
            rgDbSlot1 = rg1
        )
    }

    internal fun pollSnapshot(): RustEngineSnapshot {
        val handle = engineHandle
        if (handle <= 0L || !RustCoreBridge.enginePollSnapshot(handle, snapshotBuffer)) {
            return _snapshot.value
        }
        val snap = RustEngineSnapshot.fromLongArray(snapshotBuffer)
        activeSlotIndex = snap.activeSlot.coerceIn(0, 1)
        if (mediaCodecBridge.isSlotActive(activeSlotIndex)) {
            mediaCodecBridge.updatePlaybackPosition(activeSlotIndex, snap.positionMs)
        }
        if (snap.engineState == RustEngineSnapshot.STATE_PLAYING && asyncOpenPending.get()) {
            asyncOpenPending.set(false)
        }
        if (snap.engineState == RustEngineSnapshot.STATE_NEEDS_EXTERNAL_CODEC) {
            triggerReactiveMediaCodecFallback(activeSlotIndex)
        }
        if (snap.lastErrorCode == RustEngineSnapshot.ERROR_SEEK_UNSUPPORTED ||
            snap.lastErrorCode == RustEngineSnapshot.ERROR_SEEK_FAILED
        ) {
            if (snap.lastErrorCode != lastReportedSeekErrorCode) {
                lastReportedSeekErrorCode = snap.lastErrorCode
                val reason = if (snap.lastErrorCode == RustEngineSnapshot.ERROR_SEEK_UNSUPPORTED) {
                    "native_seek_unsupported"
                } else {
                    "native_seek_failed"
                }
                if (snap.lastErrorCode == RustEngineSnapshot.ERROR_SEEK_UNSUPPORTED) {
                    activeSeekSupported = false
                    onSeekCapabilityChanged?.invoke(activeSessionId, false, 0, -1L)
                }
                onSeekRejected?.invoke(activeSessionId, snap.seekSeqApplied, snap.positionMs, reason)
            }
        }
        _snapshot.value = snap
        return snap
    }

    private fun triggerReactiveMediaCodecFallback(slot: Int) {
        val handle = engineHandle
        if (handle <= 0L) return
        val current = slotMedia[slot] ?: return
        if (current.codecFallbackTriggered) return
        slotMedia[slot] = current.copy(usingMediaCodec = true, codecFallbackTriggered = true)
        streamFeeder.cancelSlot(slot)
        asyncOpenPending.set(true)
        logger.log(
            "RUST_CODEC",
            "INFO",
            "Symphonia requested MediaCodec PCM fallback for '${current.track.title}' (${current.track.format.name})"
        )
        mediaCodecBridge.startDecodingSlot(
            engineHandle = handle,
            slot = slot,
            sessionId = current.sessionId,
            uri = current.uri,
            knownDurationMs = current.durationMs,
            initialSeekMs = _snapshot.value.positionMs.takeIf { it > 0L } ?: current.initialSeekMs,
            makeActive = slot == activeSlotIndex,
            onSeekSupportChanged = { sid, supported, httpStatus, ttfbMs ->
                if (sid == activeSessionId) {
                    activeSeekSupported = supported
                    slotMedia[slot] = slotMedia[slot]?.copy(seekSupported = supported)
                    onSeekCapabilityChanged?.invoke(sid, supported, httpStatus, ttfbMs)
                }
            },
            onFirstPcm = { sid, firstPcmMs ->
                if (sid == activeSessionId) {
                    asyncOpenPending.set(false)
                    onFirstAudioReady?.invoke(sid, firstPcmMs)
                }
            },
            onSeekApplied = { sid, seq, actualMs, elapsedMs ->
                if (sid == activeSessionId) {
                    onSeekApplied?.invoke(sid, seq, actualMs, elapsedMs)
                }
            },
            onSeekRejected = { sid, seq, preservedMs, reason ->
                if (sid == activeSessionId) {
                    onSeekRejected?.invoke(sid, seq, preservedMs, reason)
                }
            },
            onError = { msg ->
                if (current.sessionId == activeSessionId) asyncOpenPending.set(false)
                onSlotError?.invoke(current.sessionId, slot, msg, null)
            }
        )
    }

    fun release() {
        activeSessionId = sessionCounter.incrementAndGet()
        asyncOpenPending.set(false)
        streamFeeder.cancelAll()
        mediaCodecBridge.cancelAll()
        val handle = engineHandle
        engineHandle = 0L
        if (handle > 0L) {
            RustCoreBridge.destroyAudioEngine(handle)
        }
    }

    private fun resolveLocalFilePath(uri: String): String? {
        return when {
            uri.startsWith("file://") -> Uri.parse(uri).path
            uri.startsWith("/") -> File(uri).takeIf { it.exists() }?.absolutePath
            else -> null
        }
    }

    private fun resolveExtHint(track: Track, uri: String, mimeType: String?): String {
        val pathExt = uri.substringBefore('?').substringAfterLast('.', "").lowercase()
        if (pathExt in setOf("mp3", "flac", "wav", "ogg", "opus", "webm", "m4a", "mp4", "aac", "alac", "ape")) {
            return pathExt
        }
        val mime = (mimeType ?: track.mimeType).orEmpty().lowercase()
        return when {
            mime.contains("webm") -> "webm"
            mime.contains("opus") -> "opus"
            mime.contains("flac") -> "flac"
            mime.contains("ogg") -> "ogg"
            mime.contains("mp4") || mime.contains("m4a") -> "m4a"
            mime.contains("aac") -> "aac"
            mime.contains("mpeg") || mime.contains("mp3") -> "mp3"
            mime.contains("wav") -> "wav"
            else -> track.format.extension.lowercase()
        }
    }

    private fun shouldPreferMediaCodec(
        track: Track,
        uri: String,
        mimeType: String?,
        extHint: String
    ): Boolean {
        val mime = (mimeType ?: track.mimeType).orEmpty().lowercase()
        return extHint == "opus" ||
            extHint == "webm" ||
            extHint == "alac" ||
            extHint == "ape" ||
            track.format == AudioFormat.OPUS ||
            track.format == AudioFormat.ALAC ||
            track.format == AudioFormat.APE ||
            mime == MimeTypes.AUDIO_WEBM ||
            mime.contains("opus") ||
            uri.contains("mime=audio%2Fwebm", ignoreCase = true)
    }

    companion object {
        const val INIT_TIMEOUT_MS = 4_000L
        const val STOP_TIMEOUT_MS = 2_500L
    }
}
