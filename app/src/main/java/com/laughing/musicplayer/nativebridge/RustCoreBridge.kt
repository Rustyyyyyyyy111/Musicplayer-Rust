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
}
