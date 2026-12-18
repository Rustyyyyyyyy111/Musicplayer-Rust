package com.laughing.musicplayer.nativebridge

import com.laughing.musicplayer.core.util.ActivityLogger
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class NativeBridgeStatus(
    val attempted: Boolean = false,
    val isAvailable: Boolean = false,
    val bridgeVersion: Int = 0,
    val failureReason: String? = null
) {
    val backendLabel: String
        get() = if (isAvailable) "Rust Native (v$bridgeVersion)" else "Kotlin Fallback"
}

/**
 * Thread-safe Direct JNI + DirectByteBuffer bridge to `libmusicplayer_core.so`.
 * Guarantees graceful per-feature fallback to pure Kotlin when the native library
 * is absent (e.g. non-arm64 hosts, Robolectric JVM, or builds without NDK).
 */
object RustCoreBridge {

    const val NATIVE_LIB_NAME = "musicplayer_core"
    const val EXPECTED_BRIDGE_VERSION = 1

    private val initAttempted = AtomicBoolean(false)
    private val loggedOnce = AtomicBoolean(false)
    private val forceFallbackForTest = AtomicBoolean(false)
    private val _status = AtomicReference(NativeBridgeStatus())

    val status: NativeBridgeStatus
        get() = if (forceFallbackForTest.get()) {
            NativeBridgeStatus(
                attempted = true,
                isAvailable = false,
                bridgeVersion = 0,
                failureReason = "Forced fallback for test"
            )
        } else {
            _status.get()
        }

    fun isNativeAvailable(): Boolean {
        if (forceFallbackForTest.get()) return false
        if (!initAttempted.get()) {
            ensureInitialized()
        }
        return _status.get().isAvailable
    }

    @Synchronized
    fun ensureInitialized(logger: ActivityLogger? = null): NativeBridgeStatus {
        if (forceFallbackForTest.get()) {
            return status
        }
        if (!initAttempted.compareAndSet(false, true)) {
            val current = _status.get()
            logStatusOnce(logger, current)
            return current
        }

        val resolved = try {
            System.loadLibrary(NATIVE_LIB_NAME)
            val version = nativeGetBridgeVersion()
            if (version != EXPECTED_BRIDGE_VERSION) {
                NativeBridgeStatus(
                    attempted = true,
                    isAvailable = false,
                    bridgeVersion = version,
                    failureReason = "Bridge version mismatch: expected=$EXPECTED_BRIDGE_VERSION, actual=$version"
                )
            } else if (!nativeInitialize()) {
                NativeBridgeStatus(
                    attempted = true,
                    isAvailable = false,
                    bridgeVersion = version,
                    failureReason = "nativeInitialize() returned false"
                )
            } else {
                NativeBridgeStatus(
                    attempted = true,
                    isAvailable = true,
                    bridgeVersion = version,
                    failureReason = null
                )
            }
        } catch (err: UnsatisfiedLinkError) {
            NativeBridgeStatus(
                attempted = true,
                isAvailable = false,
                bridgeVersion = 0,
                failureReason = "Native library '$NATIVE_LIB_NAME' unavailable: ${err.message}"
            )
        } catch (err: Throwable) {
            NativeBridgeStatus(
                attempted = true,
                isAvailable = false,
                bridgeVersion = 0,
                failureReason = "Native bridge init failed: ${err.javaClass.simpleName}: ${err.message}"
            )
        }

        _status.set(resolved)
        logStatusOnce(logger, resolved)
        return resolved
    }

    private fun logStatusOnce(logger: ActivityLogger?, st: NativeBridgeStatus) {
        if (logger == null) return
        if (!loggedOnce.compareAndSet(false, true)) return
        if (st.isAvailable) {
            logger.log(
                "RUST_CORE",
                "INFO",
                "Rust Core native engine initialized (${st.backendLabel})"
            )
        } else {
            logger.log(
                "RUST_CORE",
                "INFO",
                "Rust Core native library not loaded; using Kotlin fallback (${st.failureReason ?: "unavailable"})"
            )
        }
    }

    internal fun setForceFallbackForTest(force: Boolean) {
        forceFallbackForTest.set(force)
    }

    internal fun resetForTest() {
        forceFallbackForTest.set(false)
        initAttempted.set(false)
        loggedOnce.set(false)
        _status.set(NativeBridgeStatus())
    }

    // Safe Kotlin wrappers for JNI entry points
    fun createEqProcessor(): Long? {
        if (!isNativeAvailable()) return null
        return runCatching { nativeCreateEqProcessor().takeIf { it > 0L } }.getOrNull()
    }

    fun configureEqProcessor(handle: Long, sampleRateHz: Int, channelCount: Int): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching { nativeConfigureEqProcessor(handle, sampleRateHz, channelCount) }
            .getOrDefault(false)
    }

    fun flushEqProcessor(handle: Long): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching { nativeFlushEqProcessor(handle) }.getOrDefault(false)
    }

    fun updateEqSettings(
        handle: Long,
        enabled: Boolean,
        bandGainsDb: FloatArray,
        preampDb: Float,
        clippingProtection: Boolean,
        loudnessNormalization: Boolean,
        trackLoudnessGainDb: Float
    ): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching {
            nativeUpdateEqSettings(
                handle,
                enabled,
                bandGainsDb,
                preampDb,
                clippingProtection,
                loudnessNormalization,
                trackLoudnessGainDb
            )
        }.getOrDefault(false)
    }

    fun processPcm16Direct(
        handle: Long,
        directBuffer: ByteBuffer,
        byteOffset: Int,
        byteLength: Int
    ): Int {
        if (handle <= 0L || !directBuffer.isDirect || !isNativeAvailable()) return -1
        return runCatching {
            nativeProcessPcm16Direct(handle, directBuffer, byteOffset, byteLength)
        }.getOrDefault(-1)
    }

    fun releaseEqProcessor(handle: Long): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching { nativeReleaseEqProcessor(handle) }.getOrDefault(false)
    }

    fun computeSha256File(path: String): String? {
        if (!isNativeAvailable()) return null
        return runCatching { nativeComputeSha256File(path)?.takeIf { it.length == 64 } }.getOrNull()
    }

    fun findDuplicatesNative(payload: ByteArray): ByteArray? {
        if (!isNativeAvailable()) return null
        return runCatching { nativeFindDuplicates(payload) }.getOrNull()
    }

    fun planSmartMixNative(payload: ByteArray): ByteArray? {
        if (!isNativeAvailable()) return null
        return runCatching { nativePlanSmartMix(payload) }.getOrNull()
    }

    fun parseLrcNative(lrcContent: String): ByteArray? {
        if (lrcContent.isBlank() || !isNativeAvailable()) return null
        return runCatching { nativeParseLrc(lrcContent) }.getOrNull()
    }

    fun queryTracksNative(payload: ByteArray): ByteArray? {
        if (!isNativeAvailable()) return null
        return runCatching { nativeQueryTracks(payload) }.getOrNull()
    }

    fun analyzeAudioHeadersNative(path: String): FloatArray? {
        if (path.isBlank() || !isNativeAvailable()) return null
        return runCatching { nativeAnalyzeAudioHeaders(path) }.getOrNull()
    }

    // Rust Audio Engine wrappers
    fun createAudioEngine(preferredSampleRateHz: Int = 48_000): Long? {
        if (!isNativeAvailable()) return null
        return runCatching { nativeCreateAudioEngine(preferredSampleRateHz).takeIf { it > 0L } }.getOrNull()
    }

    fun destroyAudioEngine(handle: Long): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching { nativeDestroyAudioEngine(handle) }.getOrDefault(false)
    }

    fun engineLoadFile(
        handle: Long,
        slot: Int,
        path: String,
        extHint: String,
        knownDurationMs: Long,
        makeActive: Boolean
    ): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching {
            nativeEngineLoadFile(handle, slot, path, extHint, knownDurationMs, makeActive)
        }.getOrDefault(false)
    }

    fun engineLoadStream(
        handle: Long,
        slot: Int,
        extHint: String,
        totalBytes: Long,
        knownDurationMs: Long,
        makeActive: Boolean
    ): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching {
            nativeEngineLoadStream(handle, slot, extHint, totalBytes, knownDurationMs, makeActive)
        }.getOrDefault(false)
    }

    fun engineLoadExternalPcm(
        handle: Long,
        slot: Int,
        sampleRateHz: Int,
        channels: Int,
        knownDurationMs: Long,
        makeActive: Boolean
    ): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching {
            nativeEngineLoadExternalPcm(handle, slot, sampleRateHz, channels, knownDurationMs, makeActive)
        }.getOrDefault(false)
    }

    fun engineAppendStreamDirect(
        handle: Long,
        slot: Int,
        directBuffer: ByteBuffer,
        byteOffset: Int,
        byteLength: Int
    ): Boolean {
        if (handle <= 0L || !directBuffer.isDirect || byteLength <= 0 || !isNativeAvailable()) return false
        return runCatching {
            nativeEngineAppendStreamDirect(handle, slot, directBuffer, byteOffset, byteLength)
        }.getOrDefault(false)
    }

    fun engineFinishStream(handle: Long, slot: Int): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching { nativeEngineFinishStream(handle, slot) }.getOrDefault(false)
    }

    fun enginePushExternalPcmDirect(
        handle: Long,
        slot: Int,
        directBuffer: ByteBuffer,
        byteOffset: Int,
        byteLength: Int
    ): Boolean {
        if (handle <= 0L || !directBuffer.isDirect || byteLength <= 0 || !isNativeAvailable()) return false
        return runCatching {
            nativeEnginePushExternalPcmDirect(handle, slot, directBuffer, byteOffset, byteLength)
        }.getOrDefault(false)
    }

    fun engineFinishExternalPcm(handle: Long, slot: Int): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching { nativeEngineFinishExternalPcm(handle, slot) }.getOrDefault(false)
    }

    fun engineConfigureExternalPcm(
        handle: Long,
        slot: Int,
        sampleRateHz: Int,
        channels: Int,
        basePosMs: Long
    ): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching {
            nativeEngineConfigureExternalPcm(handle, slot, sampleRateHz, channels, basePosMs)
        }.getOrDefault(false)
    }

    fun enginePlay(handle: Long): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching { nativeEnginePlay(handle) }.getOrDefault(false)
    }

    fun enginePause(handle: Long): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching { nativeEnginePause(handle) }.getOrDefault(false)
    }

    fun engineStop(handle: Long): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching { nativeEngineStop(handle) }.getOrDefault(false)
    }

    fun engineSeekMs(handle: Long, positionMs: Long): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching { nativeEngineSeekMs(handle, positionMs) }.getOrDefault(false)
    }

    fun engineSetVolume(handle: Long, volume: Float): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching { nativeEngineSetVolume(handle, volume) }.getOrDefault(false)
    }

    fun engineSetCrossfadeSec(handle: Long, sec: Int): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching { nativeEngineSetCrossfadeSec(handle, sec) }.getOrDefault(false)
    }

    fun engineTriggerCrossfade(handle: Long, targetSlot: Int): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching { nativeEngineTriggerCrossfade(handle, targetSlot) }.getOrDefault(false)
    }

    fun engineSwitchActiveSlot(handle: Long, targetSlot: Int): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching { nativeEngineSwitchActiveSlot(handle, targetSlot) }.getOrDefault(false)
    }

    fun engineClearSlot(handle: Long, slot: Int): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching { nativeEngineClearSlot(handle, slot) }.getOrDefault(false)
    }

    fun engineUpdateEqSettings(
        handle: Long,
        enabled: Boolean,
        bandGainsDb: FloatArray,
        preampDb: Float,
        clippingProtection: Boolean,
        loudnessNormalization: Boolean,
        rgDbSlot0: Float,
        rgDbSlot1: Float
    ): Boolean {
        if (handle <= 0L || !isNativeAvailable()) return false
        return runCatching {
            nativeEngineUpdateEqSettings(
                handle,
                enabled,
                bandGainsDb,
                preampDb,
                clippingProtection,
                loudnessNormalization,
                rgDbSlot0,
                rgDbSlot1
            )
        }.getOrDefault(false)
    }

    fun enginePollSnapshot(handle: Long, outSnapshot: LongArray): Boolean {
        if (handle <= 0L || outSnapshot.size < 10 || !isNativeAvailable()) return false
        return runCatching { nativeEnginePollSnapshot(handle, outSnapshot) }.getOrDefault(false)
    }

    // Direct JNI symbols (keep exact names in ProGuard/R8 & rust-core/src/bridge/jni_bridge.rs)
    @JvmStatic
    private external fun nativeGetBridgeVersion(): Int

    @JvmStatic
    private external fun nativeInitialize(): Boolean

    @JvmStatic
    private external fun nativeCreateEqProcessor(): Long

    @JvmStatic
    private external fun nativeConfigureEqProcessor(handle: Long, sampleRateHz: Int, channelCount: Int): Boolean

    @JvmStatic
    private external fun nativeFlushEqProcessor(handle: Long): Boolean

    @JvmStatic
    private external fun nativeUpdateEqSettings(
        handle: Long,
        enabled: Boolean,
        bandGainsDb: FloatArray,
        preampDb: Float,
        clippingProtection: Boolean,
        loudnessNormalization: Boolean,
        trackLoudnessGainDb: Float
    ): Boolean

    @JvmStatic
    private external fun nativeProcessPcm16Direct(
        handle: Long,
        directBuffer: ByteBuffer,
        byteOffset: Int,
        byteLength: Int
    ): Int

    @JvmStatic
    private external fun nativeReleaseEqProcessor(handle: Long): Boolean

    @JvmStatic
    private external fun nativeComputeSha256File(path: String): String?

    @JvmStatic
    private external fun nativeFindDuplicates(payload: ByteArray): ByteArray?

    @JvmStatic
    private external fun nativePlanSmartMix(payload: ByteArray): ByteArray?

    @JvmStatic
    private external fun nativeParseLrc(lrcContent: String): ByteArray?

    @JvmStatic
    private external fun nativeQueryTracks(payload: ByteArray): ByteArray?

    @JvmStatic
    private external fun nativeAnalyzeAudioHeaders(path: String): FloatArray?

    @JvmStatic
    private external fun nativeCreateAudioEngine(preferredSampleRateHz: Int): Long

    @JvmStatic
    private external fun nativeDestroyAudioEngine(handle: Long): Boolean

    @JvmStatic
    private external fun nativeEngineLoadFile(
        handle: Long,
        slot: Int,
        path: String,
        extHint: String,
        knownDurationMs: Long,
        makeActive: Boolean
    ): Boolean

    @JvmStatic
    private external fun nativeEngineLoadStream(
        handle: Long,
        slot: Int,
        extHint: String,
        totalBytes: Long,
        knownDurationMs: Long,
        makeActive: Boolean
    ): Boolean

    @JvmStatic
    private external fun nativeEngineLoadExternalPcm(
        handle: Long,
        slot: Int,
        sampleRateHz: Int,
        channels: Int,
        knownDurationMs: Long,
        makeActive: Boolean
    ): Boolean

    @JvmStatic
    private external fun nativeEngineAppendStreamDirect(
        handle: Long,
        slot: Int,
        directBuffer: ByteBuffer,
        byteOffset: Int,
        byteLength: Int
    ): Boolean

    @JvmStatic
    private external fun nativeEngineFinishStream(handle: Long, slot: Int): Boolean

    @JvmStatic
    private external fun nativeEnginePushExternalPcmDirect(
        handle: Long,
        slot: Int,
        directBuffer: ByteBuffer,
        byteOffset: Int,
        byteLength: Int
    ): Boolean

    @JvmStatic
    private external fun nativeEngineFinishExternalPcm(handle: Long, slot: Int): Boolean

    @JvmStatic
    private external fun nativeEngineConfigureExternalPcm(
        handle: Long,
        slot: Int,
        sampleRateHz: Int,
        channels: Int,
        basePosMs: Long
    ): Boolean

    @JvmStatic
    private external fun nativeEnginePlay(handle: Long): Boolean

    @JvmStatic
    private external fun nativeEnginePause(handle: Long): Boolean

    @JvmStatic
    private external fun nativeEngineStop(handle: Long): Boolean

    @JvmStatic
    private external fun nativeEngineSeekMs(handle: Long, positionMs: Long): Boolean

    @JvmStatic
    private external fun nativeEngineSetVolume(handle: Long, volume: Float): Boolean

    @JvmStatic
    private external fun nativeEngineSetCrossfadeSec(handle: Long, sec: Int): Boolean

    @JvmStatic
    private external fun nativeEngineTriggerCrossfade(handle: Long, targetSlot: Int): Boolean

    @JvmStatic
    private external fun nativeEngineSwitchActiveSlot(handle: Long, targetSlot: Int): Boolean

    @JvmStatic
    private external fun nativeEngineClearSlot(handle: Long, slot: Int): Boolean

    @JvmStatic
    private external fun nativeEngineUpdateEqSettings(
        handle: Long,
        enabled: Boolean,
        bandGainsDb: FloatArray,
        preampDb: Float,
        clippingProtection: Boolean,
        loudnessNormalization: Boolean,
        rgDbSlot0: Float,
        rgDbSlot1: Float
    ): Boolean

    @JvmStatic
    private external fun nativeEnginePollSnapshot(handle: Long, outSnapshot: LongArray): Boolean
}
