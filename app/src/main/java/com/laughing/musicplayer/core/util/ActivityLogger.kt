package com.laughing.musicplayer.core.util

import com.laughing.musicplayer.core.model.ActivityLogItem
import com.laughing.musicplayer.data.local.ActivityLogDao
import com.laughing.musicplayer.data.local.ActivityLogEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class ActivityLogger(private val dao: ActivityLogDao) {
    private val logDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + logDispatcher)
    private val insertCount = AtomicInteger(0)
    private val logMutex = Mutex()
    private val logChannel = Channel<ActivityLogEntity>(
        capacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private val sensitivePatterns = listOf(
        Regex("(?i)(api_hash|password|otp|code|token|secret|session|cookie|set-cookie|authorization|proxy_pass)\\s*[:=]\\s*\\S+"),
        Regex("(?i)([?&](?:sig|s|lsig|token|key|sparams|mime)=)[^&\\s]+"),
        Regex("(?i)Bearer\\s+\\S+"),
        Regex("\\+?\\d{9,15}")
    )

    init {
        scope.launch {
            for (entity in logChannel) {
                logMutex.withLock {
                    runCatching {
                        dao.insertLog(entity)
                        if (insertCount.incrementAndGet() % 50 == 0) {
                            dao.trimToRingBufferLimit()
                        }
                    }
                }
            }
        }
    }

    val recentLogs: Flow<List<ActivityLogItem>> = dao.observeRecentLogs()
        .map { list -> list.map { it.toDomain() } }
        .flowOn(Dispatchers.Default)

    fun log(category: String, level: String = "INFO", message: String) {
        val sanitized = sanitize(message)
        logChannel.trySend(
            ActivityLogEntity(
                timestampMs = System.currentTimeMillis(),
                category = category,
                level = level,
                message = sanitized
            )
        )
    }

    suspend fun exportFormattedLogs(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        val logs = withContext(logDispatcher) {
            logMutex.withLock { dao.getRecentLogsOnce().asReversed() }
        }
        val errorCount = logs.count { it.level.equals("ERROR", ignoreCase = true) }
        val warnCount = logs.count { it.level.equals("WARN", ignoreCase = true) }
        val byCategory = logs.groupingBy { it.category }.eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(8)
            .joinToString(", ") { "${it.key}:${it.value}" }
        return buildString {
            appendLine("=== Music Player Activity Logs (${logs.size} entries) ===")
            appendLine("Summary: ERROR=$errorCount, WARN=$warnCount${if (byCategory.isNotEmpty()) ", Categories=[$byCategory]" else ""}")
            logs.forEach { entry ->
                appendLine("[${fmt.format(Date(entry.timestampMs))}] [${entry.level}] [${entry.category}] ${entry.message}")
            }
        }
    }

    suspend fun clear() {
        withContext(logDispatcher) {
            logMutex.withLock { dao.clearLogs() }
        }
    }

    private fun sanitize(raw: String): String {
        var result = raw
        sensitivePatterns.forEach { regex ->
            result = regex.replace(result) { "[REDACTED]" }
        }
        return result.take(500)
    }
}
