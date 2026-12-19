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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Coordinates the Rust-first dual-deck audio engine (`libmusicplayer_core.so`) with
 * Oboe/AAudio/OpenSL ES native output, Symphonia decoding, streaming feeds, and
 * [MediaCodecPcmBridge] fallback for Opus/HE-AAC/ALAC/WebM tracks.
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
        val track: Track,
        val uri: String,
        val mimeType: String? = null,
        val durationMs: Long = 0L,
        val initialSeekMs: Long = 0L,
        val replayGainDb: Float = 0f,
        val usingMediaCodec: Boolean = false,
        val codecFallbackTriggered: Boolean = false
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
        telegramCore = telegramCore,
        telegramFileResolver = telegramFileResolver,
        cacheManager = cacheManager,
        logger = logger,
        scope = scope
    )

    @Volatile
    private var engineHandle: Long = 0L

    private var activeSlotIndex: Int = 0
    private val slotMedia = arrayOfNulls<SlotMedia>(2)
    private val snapshotBuffer = LongArray(10)

    private val _snapshot = MutableStateFlow(RustEngineSnapshot())
    internal val snapshot: StateFlow<RustEngineSnapshot> = _snapshot.asStateFlow()

    var onSlotError: ((slot: Int, message: String, throwable: Throwable?) -> Unit)? = null

    fun ensureInitialized(): Boolean {
        if (!RustCoreBridge.isNativeAvailable()) return false
        if (engineHandle > 0L) return true
        val handle = RustCoreBridge.createAudioEngine(48_000) ?: return false
        engineHandle = handle
        val snap = pollSnapshot()
        logger.log(
            "RUST_AUDIO",
            "INFO",
            "Rust Audio Engine initialized (handle=$handle, backend=${snap.backendLabel}, sr=${snap.sampleRateHz}Hz)"
        )
        return true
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
        eqState: EqState
    ): Boolean {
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
        streamFeeder.cancelSlot(safeSlot)
        mediaCodecBridge.cancelSlot(safeSlot)

        if (makeActive) {
            activeSlotIndex = safeSlot
        }

        val durationMs = track.durationMs.coerceAtLeast(0L)
        val extHint = resolveExtHint(track, uri, mimeType)
        val preferMediaCodec = shouldPreferMediaCodec(track, uri, mimeType, extHint)

        val info = SlotMedia(
            track = track,
            uri = uri,
            mimeType = mimeType,
            durationMs = durationMs,
            initialSeekMs = seekToMs.coerceAtLeast(0L),
            replayGainDb = replayGainDb,
            usingMediaCodec = preferMediaCodec,
            codecFallbackTriggered = preferMediaCodec
        )
        slotMedia[safeSlot] = info
        syncEqAndReplayGain(eqState)

        if (preferMediaCodec) {
            logger.log(
                "RUST_AUDIO",
                "INFO",
                "Routing '${track.title}' ($extHint) via MediaCodec PCM16 -> Rust Engine (slot=$safeSlot)"
            )
            mediaCodecBridge.startDecodingSlot(
                engineHandle = handle,
                slot = safeSlot,
                uri = uri,
                knownDurationMs = durationMs,
                initialSeekMs = seekToMs.coerceAtLeast(0L),
                makeActive = makeActive,
                onError = { msg -> onSlotError?.invoke(safeSlot, msg, null) }
            )
            return true
        }

        val localFilePath = resolveLocalFilePath(uri)
        if (localFilePath != null) {
            val loaded = RustCoreBridge.engineLoadFile(
                handle = handle,
                slot = safeSlot,
                path = localFilePath,
                extHint = extHint,
                knownDurationMs = durationMs,
                makeActive = makeActive
            )
            if (loaded && makeActive && seekToMs > 0L) {
                RustCoreBridge.engineSeekMs(handle, seekToMs)
            }
            return loaded
        }

        streamFeeder.startFeedingSlot(
            engineHandle = handle,
            slot = safeSlot,
            uri = uri,
            extHint = extHint,
            knownDurationMs = durationMs,
            makeActive = makeActive,
            onStreamError = { err ->
                onSlotError?.invoke(safeSlot, err.message ?: "Stream error", err)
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

    fun stop() {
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
        val handle = engineHandle
        if (handle <= 0L) return false
        val clamped = positionMs.coerceAtLeast(0L)
        if (mediaCodecBridge.isSlotActive(activeSlotIndex)) {
            mediaCodecBridge.requestSeek(activeSlotIndex, clamped)
        }
        return RustCoreBridge.engineSeekMs(handle, clamped)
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
        if (snap.engineState == RustEngineSnapshot.STATE_NEEDS_EXTERNAL_CODEC) {
            triggerReactiveMediaCodecFallback(activeSlotIndex)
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
        logger.log(
            "RUST_CODEC",
            "INFO",
            "Symphonia requested MediaCodec PCM fallback for '${current.track.title}' (${current.track.format.name})"
        )
        mediaCodecBridge.startDecodingSlot(
            engineHandle = handle,
            slot = slot,
            uri = current.uri,
            knownDurationMs = current.durationMs,
            initialSeekMs = _snapshot.value.positionMs.takeIf { it > 0L } ?: current.initialSeekMs,
            makeActive = slot == activeSlotIndex,
            onError = { msg -> onSlotError?.invoke(slot, msg, null) }
        )
    }

    fun release() {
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
}
