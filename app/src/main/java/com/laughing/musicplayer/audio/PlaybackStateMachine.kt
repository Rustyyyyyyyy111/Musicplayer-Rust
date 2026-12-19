package com.laughing.musicplayer.audio

import com.laughing.musicplayer.core.model.PlaybackEngineMode
import com.laughing.musicplayer.nativebridge.RustEngineSnapshot
import java.util.concurrent.atomic.AtomicLong

/**
 * Explicit unified playback lifecycle shared between Kotlin controller,
 * UI controls, and the Rust Audio Engine.
 */
enum class PlaybackLifecycleState {
    IDLE,
    LOADING,
    BUFFERING,
    READY,
    PLAYING,
    PAUSED,
    ERROR
}

/**
 * Result of reconciling a Rust engine snapshot against the controller's explicit play intent.
 */
data class ReconciledRustState(
    val lifecycle: PlaybackLifecycleState,
    val isPlaying: Boolean,
    val isBuffering: Boolean,
    val ignoreSnapshot: Boolean = false
)

/**
 * Pure, JVM-testable rules that prevent transient `STATE_IDLE` / empty-deck / underrun
 * callbacks from snapping UI playback back to Pause while the user intends to play.
 */
object RustPlaybackStatePolicy {

    internal fun reconcileSnapshot(
        snapshot: RustEngineSnapshot,
        snapshotGenerationId: Long,
        activeGenerationId: Long,
        snapshotSessionId: Long,
        activeSessionId: Long,
        playIntent: Boolean,
        userPaused: Boolean,
        audioFocusSuppressed: Boolean,
        isAsyncLoadPending: Boolean
    ): ReconciledRustState {
        // Ignore stale snapshots from an older engine generation or track load session.
        if (snapshotGenerationId != activeGenerationId || snapshotSessionId != activeSessionId) {
            return ReconciledRustState(
                lifecycle = PlaybackLifecycleState.IDLE,
                isPlaying = playIntent && !userPaused && !audioFocusSuppressed,
                isBuffering = isAsyncLoadPending,
                ignoreSnapshot = true
            )
        }

        val wantsPlayback = playIntent && !userPaused && !audioFocusSuppressed

        return when (snapshot.engineState) {
            RustEngineSnapshot.STATE_PLAYING -> ReconciledRustState(
                lifecycle = PlaybackLifecycleState.PLAYING,
                isPlaying = true,
                isBuffering = false
            )
            RustEngineSnapshot.STATE_BUFFERING -> ReconciledRustState(
                lifecycle = PlaybackLifecycleState.BUFFERING,
                // Keep Play icon engaged during transient buffering/underrun when playIntent is active!
                isPlaying = wantsPlayback,
                isBuffering = true
            )
            RustEngineSnapshot.STATE_IDLE -> {
                if (wantsPlayback && isAsyncLoadPending) {
                    // Deck has not finished async HTTP/MediaCodec open yet — stay in LOADING/BUFFERING,
                    // never snap back to Pause!
                    ReconciledRustState(
                        lifecycle = PlaybackLifecycleState.LOADING,
                        isPlaying = true,
                        isBuffering = true
                    )
                } else if (wantsPlayback) {
                    ReconciledRustState(
                        lifecycle = PlaybackLifecycleState.BUFFERING,
                        isPlaying = true,
                        isBuffering = true
                    )
                } else {
                    ReconciledRustState(
                        lifecycle = PlaybackLifecycleState.IDLE,
                        isPlaying = false,
                        isBuffering = false
                    )
                }
            }
            RustEngineSnapshot.STATE_READY -> {
                if (wantsPlayback) {
                    ReconciledRustState(
                        lifecycle = PlaybackLifecycleState.BUFFERING,
                        isPlaying = true,
                        isBuffering = isAsyncLoadPending
                    )
                } else {
                    ReconciledRustState(
                        lifecycle = PlaybackLifecycleState.READY,
                        isPlaying = false,
                        isBuffering = false
                    )
                }
            }
            RustEngineSnapshot.STATE_PAUSED -> {
                if (wantsPlayback && isAsyncLoadPending) {
                    ReconciledRustState(
                        lifecycle = PlaybackLifecycleState.LOADING,
                        isPlaying = true,
                        isBuffering = true
                    )
                } else {
                    ReconciledRustState(
                        lifecycle = PlaybackLifecycleState.PAUSED,
                        isPlaying = false,
                        isBuffering = false
                    )
                }
            }
            RustEngineSnapshot.STATE_ENDED -> ReconciledRustState(
                lifecycle = PlaybackLifecycleState.PAUSED,
                isPlaying = false,
                isBuffering = false
            )
            RustEngineSnapshot.STATE_ERROR -> ReconciledRustState(
                lifecycle = PlaybackLifecycleState.ERROR,
                isPlaying = false,
                isBuffering = false
            )
            RustEngineSnapshot.STATE_NEEDS_EXTERNAL_CODEC -> ReconciledRustState(
                lifecycle = PlaybackLifecycleState.BUFFERING,
                isPlaying = wantsPlayback,
                isBuffering = true
            )
            else -> ReconciledRustState(
                lifecycle = if (wantsPlayback) PlaybackLifecycleState.BUFFERING else PlaybackLifecycleState.IDLE,
                isPlaying = wantsPlayback,
                isBuffering = wantsPlayback && isAsyncLoadPending
            )
        }
    }

    /**
     * Resolves the real applied seek timestamp from `MediaExtractor.sampleTime`.
     * NEVER clamps `-1` (unknown/non-seekable) to `0L`.
     */
    fun resolveSeekAppliedMs(
        extractorSampleTimeUs: Long,
        seekSupported: Boolean
    ): Long? {
        if (!seekSupported) return null
        if (extractorSampleTimeUs < 0L) return null
        return extractorSampleTimeUs / 1_000L
    }

    /**
     * Determines whether a seek target should be ignored because stream seeking is unsupported.
     */
    fun shouldRejectSeek(seekSupported: Boolean, isLocalFile: Boolean): Boolean {
        return !isLocalFile && !seekSupported
    }
}

/**
 * Latest-wins seek request holder that prevents rapid scrubbing from triggering stale
 * seeks or rolling the UI slider backward.
 */
class SeekRequestCoalescer {
    data class SeekRequest(val seq: Long, val targetMs: Long)

    private val seqCounter = AtomicLong(0L)
    @Volatile
    private var latestPending: SeekRequest? = null
    @Volatile
    var lastAppliedSeq: Long = 0L
        private set

    fun enqueue(targetMs: Long): SeekRequest {
        val req = SeekRequest(
            seq = seqCounter.incrementAndGet(),
            targetMs = targetMs.coerceAtLeast(0L)
        )
        latestPending = req
        return req
    }

    fun consumeLatest(): SeekRequest? {
        val current = latestPending ?: return null
        latestPending = null
        return current
    }

    fun isLatest(seq: Long): Boolean = seq >= seqCounter.get()

    fun markApplied(seq: Long): Boolean {
        if (seq < lastAppliedSeq) return false
        lastAppliedSeq = seq
        return true
    }

    fun reset() {
        latestPending = null
        lastAppliedSeq = 0L
        seqCounter.set(0L)
    }
}

/**
 * Single-flight generation guard & debounce window for engine switching in Settings.
 */
class EngineSwitchCoordinator(
    private val debounceWindowMs: Long = 300L,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val generationCounter = AtomicLong(0L)
    private var lastRequestAtMs: Long = 0L
    @Volatile
    var currentGenerationId: Long = 0L
        private set
    @Volatile
    var inFlightTarget: PlaybackEngineMode? = null
        private set

    fun tryBeginSwitch(
        currentMode: PlaybackEngineMode,
        targetMode: PlaybackEngineMode
    ): Long? {
        synchronized(this) {
            val now = clockMs()
            if (inFlightTarget == targetMode) return null
            if (inFlightTarget == null && currentMode == targetMode) return null
            if (now - lastRequestAtMs < debounceWindowMs && inFlightTarget != null) {
                return null
            }
            lastRequestAtMs = now
            inFlightTarget = targetMode
            val gen = generationCounter.incrementAndGet()
            currentGenerationId = gen
            return gen
        }
    }

    fun forceNextGeneration(): Long {
        synchronized(this) {
            val gen = generationCounter.incrementAndGet()
            currentGenerationId = gen
            return gen
        }
    }

    fun completeSwitch(generationId: Long): Boolean {
        synchronized(this) {
            if (generationId != currentGenerationId) return false
            inFlightTarget = null
            return true
        }
    }

    fun isCurrent(generationId: Long): Boolean = generationId == currentGenerationId
}
