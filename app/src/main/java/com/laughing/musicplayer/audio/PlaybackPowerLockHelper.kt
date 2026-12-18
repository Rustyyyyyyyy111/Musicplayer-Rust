package com.laughing.musicplayer.audio

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import com.laughing.musicplayer.core.util.ActivityLogger

/**
 * Manages scoped PowerManager.WakeLock (PARTIAL_WAKE_LOCK) and WifiManager.WifiLock
 * ONLY while active playback, crossfade, online stream loading, or active network recovery
 * is in progress. Never holds permanent wake locks when paused, stopped, or idle.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PlaybackPowerLockHelper(
    context: Context,
    private val logger: ActivityLogger
) {
    private val appContext = context.applicationContext
    private val lock = Any()

    private val wakeLock: PowerManager.WakeLock? by lazy {
        runCatching {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)?.apply {
                setReferenceCounted(false)
            }
        }.getOrNull()
    }

    private val wifiLock: WifiManager.WifiLock? by lazy {
        runCatching {
            val wm = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wm?.createWifiLock(mode, WIFI_LOCK_TAG)?.apply {
                setReferenceCounted(false)
            }
        }.getOrNull()
    }

    @Volatile
    private var activeHeld = false

    @Volatile
    private var wifiHeld = false

    @Volatile
    private var lastRenewedAtMs = 0L

    @Volatile
    private var lastReason: String = "idle"

    fun syncLocks(
        shouldHoldWakeLock: Boolean,
        shouldHoldWifiLock: Boolean,
        reason: String
    ) {
        synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            if (shouldHoldWakeLock) {
                val lockHeldByOs = wakeLock?.isHeld ?: true
                val needsRenew = !activeHeld ||
                    !lockHeldByOs ||
                    now < lastRenewedAtMs ||
                    (now - lastRenewedAtMs >= RENEW_INTERVAL_MS)
                if (needsRenew) {
                    runCatching {
                        wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS)
                    }
                    val wasHeld = activeHeld && lockHeldByOs
                    activeHeld = wakeLock?.isHeld ?: true
                    lastRenewedAtMs = now
                    lastReason = reason
                    if (!wasHeld) {
                        PlaybackDiagnostics.logPlaybackEvent(
                            logger = logger,
                            category = PlaybackFailureCategory.BACKGROUND_EXECUTION,
                            level = "INFO",
                            trackId = null,
                            source = null,
                            format = null,
                            detail = "Acquired scoped PARTIAL_WAKE_LOCK ($reason)"
                        )
                    }
                }
            } else if (activeHeld || wakeLock?.isHeld == true) {
                releaseWakeLockLocked(reason)
            }

            if (shouldHoldWifiLock) {
                val wifiHeldByOs = wifiLock?.isHeld ?: true
                if (!wifiHeld || !wifiHeldByOs) {
                    runCatching {
                        wifiLock?.acquire()
                    }
                    wifiHeld = wifiLock?.isHeld ?: true
                }
            } else if (wifiHeld || wifiLock?.isHeld == true) {
                releaseWifiLockLocked()
            }
        }
    }

    fun releaseAll(reason: String = "release") {
        synchronized(lock) {
            if (activeHeld || wakeLock?.isHeld == true) {
                releaseWakeLockLocked(reason)
            }
            if (wifiHeld || wifiLock?.isHeld == true) {
                releaseWifiLockLocked()
            }
            lastReason = reason
        }
    }

    private fun releaseWakeLockLocked(reason: String) {
        runCatching {
            val wl = wakeLock
            if (wl != null && wl.isHeld) {
                wl.release()
            }
        }
        activeHeld = false
        lastRenewedAtMs = 0L
        lastReason = reason
        PlaybackDiagnostics.logPlaybackEvent(
            logger = logger,
            category = PlaybackFailureCategory.BACKGROUND_EXECUTION,
            level = "INFO",
            trackId = null,
            source = null,
            format = null,
            detail = "Released PARTIAL_WAKE_LOCK ($reason)"
        )
    }

    private fun releaseWifiLockLocked() {
        runCatching {
            val wl = wifiLock
            if (wl != null && wl.isHeld) {
                wl.release()
            }
        }
        wifiHeld = false
    }

    fun isWakeLockActive(): Boolean = activeHeld && (wakeLock?.isHeld ?: true)
    fun isWifiLockActive(): Boolean = wifiHeld && (wifiLock?.isHeld ?: true)
    fun getLastReason(): String = lastReason

    companion object {
        private const val WAKE_LOCK_TAG = "MusicPlayer:PlaybackWakeLock"
        private const val WIFI_LOCK_TAG = "MusicPlayer:PlaybackWifiLock"
        private const val WAKE_LOCK_TIMEOUT_MS = 10L * 60L * 1000L
        private const val RENEW_INTERVAL_MS = 5L * 60L * 1000L
    }
}
