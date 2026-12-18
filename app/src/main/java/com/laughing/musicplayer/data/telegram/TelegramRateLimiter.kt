package com.laughing.musicplayer.data.telegram

import com.laughing.musicplayer.core.util.ActivityLogger
import com.laughing.musicplayer.data.local.SettingsDataStore
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates strict Anti-Ban & Rate-Limit protection for all Telegram TDLib metadata calls:
 * - Sequential execution via [metadataMutex] (max 1 concurrent metadata call at a time)
 * - Minimum inter-request spacing ([MIN_METADATA_REQUEST_GAP_MS] = 500ms, within 400-600ms)
 * - Minimum automatic background sync cooldown ([AUTO_SYNC_COOLDOWN_MS] = 12 minutes, within 10-15m)
 * - Persisted `429 / FLOOD_WAIT_X` backoff + safety buffer circuit breaker pausing background scans
 *   while keeping local Room DB browsing and cached/offline playback uninterrupted, scoped per account slot.
 */
class TelegramRateLimiter(
    private val settingsDataStore: SettingsDataStore,
    private val logger: ActivityLogger,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val minMetadataGapMs: Long = MIN_METADATA_REQUEST_GAP_MS,
    private val autoSyncCooldownMs: Long = AUTO_SYNC_COOLDOWN_MS
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val metadataMutex = Mutex()
    private val syncMutex = Mutex()

    private val hydrated = AtomicBoolean(false)
    private val floodWaitUntilMsBySlot = ConcurrentHashMap<Int, Long>()
    private val lastAutoSyncAtMsBySlot = ConcurrentHashMap<Int, Long>()

    @Volatile
    private var activeAccountSlot: Int = 0

    @Volatile
    private var lastMetadataCompletedAtMs: Long = 0L

    fun getActiveAccountSlot(): Int = activeAccountSlot

    fun setActiveAccountSlot(slot: Int) {
        val cleanSlot = slot.coerceAtLeast(0)
        val prev = activeAccountSlot
        activeAccountSlot = cleanSlot
        if (cleanSlot != prev && hydrated.get()) {
            val slotFlood = floodWaitUntilMsBySlot[cleanSlot] ?: 0L
            val slotSync = lastAutoSyncAtMsBySlot[cleanSlot] ?: 0L
            scope.launch {
                runCatching {
                    settingsDataStore.setTelegramFloodWaitUntil(slotFlood)
                    settingsDataStore.setLastTelegramAutoSyncEpochMs(slotSync)
                }
            }
        }
    }

    private suspend fun ensureHydrated() {
        if (!hydrated.compareAndSet(false, true)) return
        val prefs = runCatching { settingsDataStore.preferencesFlow.first() }.getOrNull()
        if (prefs != null) {
            val savedSlot = prefs.activeTelegramAccountId.coerceAtLeast(0)
            if (prefs.floodWaitUntilEpochMs > 0L) {
                floodWaitUntilMsBySlot.merge(savedSlot, prefs.floodWaitUntilEpochMs, ::maxOf)
            }
            if (prefs.lastTelegramAutoSyncEpochMs > 0L) {
                lastAutoSyncAtMsBySlot.merge(savedSlot, prefs.lastTelegramAutoSyncEpochMs, ::maxOf)
            }
        }
    }

    private fun currentFloodWaitUntilMs(slot: Int = activeAccountSlot): Long =
        floodWaitUntilMsBySlot[slot] ?: 0L

    private fun currentLastAutoSyncAtMs(slot: Int = activeAccountSlot): Long =
        lastAutoSyncAtMsBySlot[slot] ?: 0L

    suspend fun getRemainingFloodWaitMs(): Long {
        ensureHydrated()
        val now = clockMs()
        return (currentFloodWaitUntilMs() - now).coerceAtLeast(0L)
    }

    suspend fun isCircuitBreakerOpen(): Boolean = getRemainingFloodWaitMs() > 0L

    fun isCircuitBreakerOpenFast(): Boolean = (currentFloodWaitUntilMs() - clockMs()) > 0L

    suspend fun canRunAutomaticSync(): Boolean {
        ensureHydrated()
        if (isCircuitBreakerOpen()) return false
        val lastSync = currentLastAutoSyncAtMs()
        val elapsed = clockMs() - lastSync
        return lastSync == 0L || elapsed >= autoSyncCooldownMs
    }

    suspend fun getRemainingAutoSyncCooldownMs(): Long {
        ensureHydrated()
        val lastSync = currentLastAutoSyncAtMs()
        if (lastSync == 0L) return 0L
        return (autoSyncCooldownMs - (clockMs() - lastSync)).coerceAtLeast(0L)
    }

    suspend fun markAutoSyncCompleted() {
        val now = clockMs()
        val slot = activeAccountSlot
        lastAutoSyncAtMsBySlot[slot] = now
        hydrated.set(true)
        runCatching { settingsDataStore.setLastTelegramAutoSyncEpochMs(now) }
    }

    /**
     * Serializes metadata requests (GetChatHistory, GetForumTopics, GetForumTopicHistory,
     * GetChat, GetSupergroup, repair GetMessage) with >= [minMetadataGapMs] delay between calls.
     * Immediately throws [FloodWaitActiveException] if the circuit breaker is open.
     */
    suspend fun <T> withThrottledMetadataCall(block: suspend () -> T): T {
        ensureHydrated()
        val floodRemaining = getRemainingFloodWaitMs()
        if (floodRemaining > 0L) {
            throw FloodWaitActiveException((floodRemaining / 1000L).coerceAtLeast(1L))
        }
        return metadataMutex.withLock {
            val recheckFlood = getRemainingFloodWaitMs()
            if (recheckFlood > 0L) {
                throw FloodWaitActiveException((recheckFlood / 1000L).coerceAtLeast(1L))
            }
            val now = clockMs()
            val sinceLast = now - lastMetadataCompletedAtMs
            if (lastMetadataCompletedAtMs > 0L && sinceLast in 0L until minMetadataGapMs) {
                delay(minMetadataGapMs - sinceLast)
            }
            try {
                block()
            } finally {
                lastMetadataCompletedAtMs = clockMs()
            }
        }
    }

    /**
     * Ensures at most one Telegram source sync executes at a time.
     */
    suspend fun <T> withExclusiveSync(block: suspend () -> T): T {
        return syncMutex.withLock { block() }
    }

    /**
     * Synchronously trips the in-memory circuit breaker from TDLib callback threads and persists it.
     */
    fun reportTdErrorIfRateLimitedAsync(code: Int, message: String?): Long? {
        val waitSec = parseFloodWaitSeconds(code, message) ?: return null
        val totalWaitSec = waitSec + FLOOD_WAIT_SAFETY_BUFFER_SECONDS
        val until = clockMs() + (totalWaitSec * 1000L)
        val slot = activeAccountSlot
        var updated = false
        floodWaitUntilMsBySlot.compute(slot) { _, prev ->
            if (until > (prev ?: 0L)) {
                updated = true
                until
            } else {
                prev
            }
        }
        if (updated) {
            hydrated.set(true)
            scope.launch {
                runCatching { settingsDataStore.setTelegramFloodWaitUntil(until) }
                logger.log(
                    "ANTI_FLOOD",
                    "WARN",
                    "Telegram báo giới hạn tốc độ (${message ?: code}). Tạm ngưng quét nền trong ${totalWaitSec}s (giữ nguyên phát cục bộ)."
                )
            }
        }
        return totalWaitSec
    }

    suspend fun reportTdErrorIfRateLimited(code: Int, message: String?): Long? {
        val waitSec = parseFloodWaitSeconds(code, message) ?: return null
        val totalWaitSec = waitSec + FLOOD_WAIT_SAFETY_BUFFER_SECONDS
        val until = clockMs() + (totalWaitSec * 1000L)
        val slot = activeAccountSlot
        var updated = false
        floodWaitUntilMsBySlot.compute(slot) { _, prev ->
            if (until > (prev ?: 0L)) {
                updated = true
                until
            } else {
                prev
            }
        }
        if (updated) {
            hydrated.set(true)
            runCatching { settingsDataStore.setTelegramFloodWaitUntil(until) }
            logger.log(
                "ANTI_FLOOD",
                "WARN",
                "Telegram báo giới hạn tốc độ (${message ?: code}). Tạm ngưng quét nền trong ${totalWaitSec}s (giữ nguyên phát cục bộ)."
            )
        }
        return totalWaitSec
    }

    suspend fun clearFloodWaitForTesting() {
        floodWaitUntilMsBySlot.clear()
        lastAutoSyncAtMsBySlot.clear()
        hydrated.set(true)
        runCatching {
            settingsDataStore.setTelegramFloodWaitUntil(0L)
            settingsDataStore.setLastTelegramAutoSyncEpochMs(0L)
        }
    }

    class FloodWaitActiveException(val remainingSeconds: Long) :
        IllegalStateException("Telegram đang tạm nghỉ chống Flood (${remainingSeconds}s còn lại)")

    companion object {
        const val MIN_METADATA_REQUEST_GAP_MS = 500L
        const val AUTO_SYNC_COOLDOWN_MS = 12L * 60L * 1000L // 12 minutes
        const val FLOOD_WAIT_SAFETY_BUFFER_SECONDS = 5L
        private const val DEFAULT_429_WAIT_SECONDS = 30L

        fun parseFloodWaitSeconds(code: Int, message: String?): Long? {
            val raw = message.orEmpty()
            val explicitPattern = Regex("(?:FLOOD_WAIT_|RETRY_AFTER_|retry after\\s+)(\\d+)", RegexOption.IGNORE_CASE)
            explicitPattern.find(raw)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { sec ->
                return sec.coerceAtLeast(1L)
            }
            val isRateLimited = code == 429 ||
                raw.contains("FLOOD_WAIT", ignoreCase = true) ||
                raw.contains("Too Many Requests", ignoreCase = true)
            if (!isRateLimited) return null
            val fallbackNum = Regex("(\\d+)").find(raw)?.groupValues?.getOrNull(1)?.toLongOrNull()
            return (fallbackNum ?: DEFAULT_429_WAIT_SECONDS).coerceAtLeast(1L)
        }
    }
}
