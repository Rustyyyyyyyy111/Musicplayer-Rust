package com.laughing.musicplayer.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.glance.appwidget.updateAll
import com.laughing.musicplayer.core.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

@Serializable
data class WidgetQueueEntry(
    val id: String,
    val title: String,
    val artist: String,
    val sourceLabel: String
)

@Serializable
data class WidgetSnapshot(
    val trackId: String? = null,
    val title: String = "Chưa phát bài hát",
    val artist: String = "Music Player",
    val sourceLabel: String = "Apple Music Style",
    val artworkUri: String? = null,
    val isPlaying: Boolean = false,
    val queue: List<WidgetQueueEntry> = emptyList(),
    val updatedAtEpochMs: Long = 0L
)

object WidgetStateManager {
    private val json = Json { ignoreUnknownKeys = true }
    private const val SNAPSHOT_FILE = "glance_widget_snapshot.json"
    private const val ARTWORK_CACHE_DIR = "widget_artwork_cache"
    private const val MAX_CACHE_FILES = 24
    private const val MAX_CACHE_BYTES = 12L * 1024L * 1024L
    private const val MAX_SINGLE_ARTWORK_BYTES = 3L * 1024L * 1024L
    private const val CACHE_TTL_MS = 7L * 24L * 60L * 60L * 1000L
    private const val FAILED_URL_COOLDOWN_MS = 10L * 60L * 1000L
    private const val REMOTE_FETCH_TIMEOUT_MS = 4_500L

    private val failedRemoteUrls = ConcurrentHashMap<String, Long>()

    private val fallbackHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun readSnapshot(context: Context): WidgetSnapshot {
        val file = File(context.filesDir, SNAPSHOT_FILE)
        if (!file.exists()) return WidgetSnapshot()
        return runCatching {
            json.decodeFromString<WidgetSnapshot>(file.readText())
        }.getOrDefault(WidgetSnapshot())
    }

    suspend fun publishPlaybackSnapshot(
        context: Context,
        currentTrack: Track?,
        queue: List<Track>,
        isPlaying: Boolean,
        httpClient: OkHttpClient? = null
    ) {
        val artUri = currentTrack?.artworkUri
        val snapshot = WidgetSnapshot(
            trackId = currentTrack?.id,
            title = currentTrack?.title ?: "Chưa phát bài hát",
            artist = currentTrack?.artist ?: "Mở Music Player để bắt đầu",
            sourceLabel = currentTrack?.let {
                "${it.source.labelVi} • ${it.format.extension.uppercase()}"
            } ?: "Telegram • YouTube • Offline",
            artworkUri = artUri,
            isPlaying = isPlaying,
            queue = queue.take(8).map {
                WidgetQueueEntry(
                    id = it.id,
                    title = it.title,
                    artist = it.artist,
                    sourceLabel = it.source.labelVi
                )
            },
            updatedAtEpochMs = System.currentTimeMillis()
        )
        runCatching {
            File(context.filesDir, SNAPSHOT_FILE).writeText(json.encodeToString(snapshot))
        }
        updateWidgetsSafely(context)

        if (!artUri.isNullOrBlank() && isRemoteHttpUrl(artUri) &&
            findCachedRemoteArtworkFile(context, artUri) == null
        ) {
            val fetched = withTimeoutOrNull(REMOTE_FETCH_TIMEOUT_MS) {
                prefetchAndCacheRemoteArtwork(context, artUri, httpClient)
            }
            if (fetched != null) {
                updateWidgetsSafely(context)
            }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private suspend fun updateWidgetsSafely(context: Context) {
        runCatching { MiniPlayerGlanceWidget().updateAll(context) }
        runCatching { LiquidGlassPlaylistGlanceWidget().updateAll(context) }
    }

    /**
     * Decodes a safe downsampled RGB_565 bitmap (max 144x144px) for Glance RemoteViews memory compliance.
     * Remote HTTPS artwork must be read strictly from the pre-populated disk cache to never block widget rendering.
     */
    fun decodeWidgetArtwork(context: Context, artworkUri: String?, maxDimPx: Int = 144): Bitmap? {
        if (artworkUri.isNullOrBlank()) return null
        if (isRemoteHttpUrl(artworkUri)) {
            val cachedFile = findCachedRemoteArtworkFile(context, artworkUri) ?: return null
            return decodeFileDownsampled(cachedFile, maxDimPx)
        }
        return runCatching {
            val uri = Uri.parse(artworkUri)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            openUriStream(context, uri, artworkUri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sampleSize = 1
            while ((bounds.outWidth / sampleSize) > maxDimPx * 2 || (bounds.outHeight / sampleSize) > maxDimPx * 2) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            openUriStream(context, uri, artworkUri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull()
    }

    internal suspend fun prefetchAndCacheRemoteArtwork(
        context: Context,
        artworkUrl: String,
        httpClient: OkHttpClient? = null,
        nowMs: Long = System.currentTimeMillis()
    ): File? = withContext(Dispatchers.IO) {
        if (!isRemoteHttpUrl(artworkUrl)) return@withContext null
        findCachedRemoteArtworkFile(context, artworkUrl, nowMs)?.let { existing ->
            existing.setLastModified(nowMs)
            return@withContext existing
        }
        val failedAt = failedRemoteUrls[artworkUrl]
        if (failedAt != null && (nowMs - failedAt) < FAILED_URL_COOLDOWN_MS) {
            return@withContext null
        }

        val cacheDir = getArtworkCacheDir(context)
        val targetFile = cacheFileForUrl(cacheDir, artworkUrl)
        val tmpFile = File(cacheDir, "${targetFile.name}.part")
        val client = httpClient ?: fallbackHttpClient

        try {
            val req = Request.Builder().url(artworkUrl).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    failedRemoteUrls[artworkUrl] = nowMs
                    return@withContext null
                }
                val body = resp.body ?: run {
                    failedRemoteUrls[artworkUrl] = nowMs
                    return@withContext null
                }
                val len = body.contentLength()
                if (len > MAX_SINGLE_ARTWORK_BYTES) {
                    failedRemoteUrls[artworkUrl] = nowMs
                    return@withContext null
                }
                var written = 0L
                body.byteStream().use { inp ->
                    FileOutputStream(tmpFile).use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val r = inp.read(buf)
                            if (r <= 0) break
                            written += r
                            if (written > MAX_SINGLE_ARTWORK_BYTES) {
                                tmpFile.delete()
                                failedRemoteUrls[artworkUrl] = nowMs
                                return@withContext null
                            }
                            out.write(buf, 0, r)
                        }
                    }
                }
                if (written < 128L) {
                    tmpFile.delete()
                    failedRemoteUrls[artworkUrl] = nowMs
                    return@withContext null
                }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                tmpFile.inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                    tmpFile.delete()
                    failedRemoteUrls[artworkUrl] = nowMs
                    return@withContext null
                }
                if (targetFile.exists()) targetFile.delete()
                if (!tmpFile.renameTo(targetFile)) {
                    tmpFile.copyTo(targetFile, overwrite = true)
                    tmpFile.delete()
                }
                targetFile.setLastModified(nowMs)
                failedRemoteUrls.remove(artworkUrl)
                pruneArtworkCache(cacheDir)
                targetFile
            }
        } catch (_: Throwable) {
            tmpFile.delete()
            failedRemoteUrls[artworkUrl] = nowMs
            null
        }
    }

    internal fun findCachedRemoteArtworkFile(
        context: Context,
        artworkUrl: String,
        nowMs: Long = System.currentTimeMillis()
    ): File? {
        val dir = File(context.cacheDir, ARTWORK_CACHE_DIR)
        if (!dir.exists()) return null
        val file = cacheFileForUrl(dir, artworkUrl)
        if (!file.exists() || !file.isFile || file.length() < 128L) return null
        if ((nowMs - file.lastModified()) > CACHE_TTL_MS) {
            file.delete()
            return null
        }
        return file
    }

    internal fun clearFailureCacheForTesting() {
        failedRemoteUrls.clear()
    }

    private fun decodeFileDownsampled(file: File, maxDimPx: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            file.inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sampleSize = 1
            while ((bounds.outWidth / sampleSize) > maxDimPx * 2 || (bounds.outHeight / sampleSize) > maxDimPx * 2) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            file.inputStream().use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull()
    }

    private fun getArtworkCacheDir(context: Context): File =
        File(context.cacheDir, ARTWORK_CACHE_DIR).apply { if (!exists()) mkdirs() }

    private fun cacheFileForUrl(dir: File, url: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }.take(32)
        return File(dir, "art_$hex.img")
    }

    private fun pruneArtworkCache(dir: File) {
        val files = dir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") }
            ?.sortedBy { it.lastModified() }
            ?.toMutableList()
            ?: return
        var totalBytes = files.sumOf { it.length() }
        while (files.size > MAX_CACHE_FILES || totalBytes > MAX_CACHE_BYTES) {
            val oldest = files.removeAt(0)
            totalBytes -= oldest.length()
            oldest.delete()
        }
    }

    private fun isRemoteHttpUrl(raw: String): Boolean {
        return raw.startsWith("http://", ignoreCase = true) ||
            raw.startsWith("https://", ignoreCase = true)
    }

    private fun openUriStream(context: Context, uri: Uri, raw: String) = when {
        raw.startsWith("content://") -> context.contentResolver.openInputStream(uri)
        raw.startsWith("file://") -> File(uri.path ?: "").takeIf { it.exists() }?.inputStream()
        raw.startsWith("/") -> File(raw).takeIf { it.exists() }?.inputStream()
        else -> null
    }
}
