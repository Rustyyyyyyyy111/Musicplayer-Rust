package com.laughing.musicplayer.data.youtube

import com.laughing.musicplayer.audio.PermanentYouTubeTrackException
import com.laughing.musicplayer.audio.PlaybackDiagnostics
import com.laughing.musicplayer.audio.PlaybackErrorKind
import com.laughing.musicplayer.audio.PlaybackFailureCategory
import com.laughing.musicplayer.audio.RetryableYouTubeExtractionException
import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.DownloadStatus
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.util.ActivityLogger
import com.laughing.musicplayer.core.util.AutoGenreClassifier
import com.laughing.musicplayer.core.util.VietnameseTextNormalizer
import com.laughing.musicplayer.data.local.TrackDao
import com.laughing.musicplayer.data.local.toEntity
import com.laughing.musicplayer.integrations.NetworkProxyManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ListExtractor
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NpRequest
import org.schabi.newpipe.extractor.downloader.Response as NpResponse
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamExtractor
import org.schabi.newpipe.extractor.stream.StreamInfoItem

enum class YouTubeSearchTab(val labelVi: String, val filterKey: String) {
    VIDEOS("Video", "videos"),
    CHANNELS("Kênh", "channels"),
    PLAYLISTS("Playlist", "playlists")
}

enum class YouTubeExploreMood(
    val labelVi: String,
    val songQuery: String,
    val playlistQuery: String
) {
    VPOP("V-Pop", "Nhạc V-Pop Hot Hit", "Playlist V-Pop Hot"),
    CHILL("Chill", "Nhạc Chill Thư Giãn", "Playlist Nhạc Chill"),
    BALLAD("Ballad", "Nhạc Ballad Việt Hay Nhất", "Playlist Ballad Việt"),
    ACOUSTIC("Acoustic", "Acoustic Mộc Nhẹ Nhàng", "Playlist Acoustic Việt"),
    LOFI("Lo-fi", "Lofi Chill Beat Nhẹ", "Lofi Study Chill Playlist"),
    WORKOUT("Tập luyện", "Nhạc Tập Gym Sôi Động", "Workout Gym Music Playlist"),
    EDM_REMIX("EDM / Remix", "Nhạc Remix Vinahouse EDM", "EDM Remix Playlist"),
    BOLERO("Bolero", "Nhạc Bolero Trữ Tình", "Playlist Bolero Hay Nhất")
}

data class YouTubeCollectionResult(
    val id: String,
    val title: String,
    val subtitle: String,
    val artworkUrl: String?,
    val url: String,
    val kind: YouTubeSearchTab
)

data class YouTubeSearchResult(
    val tracks: List<Track> = emptyList(),
    val collections: List<YouTubeCollectionResult> = emptyList()
)

data class YouTubeExploreData(
    val trendingTracks: List<Track> = emptyList(),
    val chartTracks: List<Track> = emptyList(),
    val featuredPlaylists: List<YouTubeCollectionResult> = emptyList(),
    val newReleases: List<YouTubeCollectionResult> = emptyList()
)

data class YouTubeMoodExploreData(
    val mood: YouTubeExploreMood,
    val tracks: List<Track> = emptyList(),
    val playlists: List<YouTubeCollectionResult> = emptyList()
)

interface YouTubeAudioStreamResolver {
    suspend fun resolveAudioStream(
        videoUrlOrId: String,
        allowRetry: Boolean = true,
        forceRefresh: Boolean = false
    ): Result<ResolvedYouTubeStream>
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class YouTubeMusicRepository(
    private val proxyManager: NetworkProxyManager,
    private val trackDao: TrackDao,
    private val logger: ActivityLogger,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val customStreamFetcher: (suspend (String) -> Result<ResolvedYouTubeStream>)? = null
) : YouTubeAudioStreamResolver {
    private data class CachedRelatedBatch(
        val tracks: List<Track>,
        val fetchedAtMs: Long
    )

    private data class CachedResolvedStream(
        val stream: ResolvedYouTubeStream,
        val cachedAtMs: Long
    )

    @Volatile
    private var initialized = false

    private val relatedCacheLock = Any()
    private val relatedCache = object : LinkedHashMap<String, CachedRelatedBatch>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedRelatedBatch>?): Boolean {
            return size > MAX_RELATED_CACHE_ENTRIES
        }
    }
    private val streamCacheLock = Any()
    private val streamCache = object : LinkedHashMap<String, CachedResolvedStream>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedResolvedStream>?): Boolean {
            return size > MAX_STREAM_CACHE_ENTRIES
        }
    }
    private data class InFlightStreamRequest(
        val deferred: Deferred<Result<ResolvedYouTubeStream>>,
        val waiters: AtomicInteger = AtomicInteger(0)
    )

    private val inFlightScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlightStreamMutex = Mutex()
    private val inFlightStreams = HashMap<String, InFlightStreamRequest>()
    private val relatedFetchMutex = Mutex()
    @Volatile
    private var lastDiscoveryRequestAtMs = 0L

    private fun ensureInitialized() {
        if (initialized) return
        synchronized(this) {
            if (!initialized) {
                val downloader = object : Downloader() {
                    override fun execute(request: NpRequest): NpResponse {
                        val builder = Request.Builder().url(request.url())
                        var hasUserAgent = false
                        var hasCookie = false
                        request.headers().forEach { (k, values) ->
                            if (k.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
                            if (k.equals("Cookie", ignoreCase = true)) hasCookie = true
                            values.forEach { v -> builder.addHeader(k, v) }
                        }
                        if (!hasUserAgent) {
                            builder.header("User-Agent", YouTubeSessionCookieManager.DEFAULT_USER_AGENT)
                        }
                        if (!hasCookie) {
                            proxyManager.getYouTubeCookieHeader(request.url())?.let { cookie ->
                                builder.header("Cookie", cookie)
                            }
                        }
                        val bodyBytes = request.dataToSend()
                        when (request.httpMethod()) {
                            "POST" -> builder.post((bodyBytes ?: ByteArray(0)).toRequestBody(null))
                            "PUT" -> builder.put((bodyBytes ?: ByteArray(0)).toRequestBody(null))
                            else -> builder.get()
                        }
                        val client = proxyManager.getHttpClient()
                        val call = client.newCall(builder.build())
                        if (Thread.currentThread().isInterrupted) {
                            call.cancel()
                            throw java.io.InterruptedIOException("Interrupted")
                        }
                        call.execute().use { resp ->
                            val bodyStr = resp.body?.string().orEmpty()
                            return NpResponse(
                                resp.code,
                                resp.message,
                                resp.headers.toMultimap(),
                                bodyStr,
                                resp.request.url.toString()
                            )
                        }
                    }
                }
                NewPipe.init(downloader, Localization("vi", "VN"), ContentCountry("VN"))
                initialized = true
            }
        }
    }

    suspend fun fetchSearchSuggestions(query: String): Result<List<String>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext Result.success(emptyList())
        try {
            withTimeout(SUGGESTION_TIMEOUT_MS) {
                proxyManager.refreshHttpClient()
                ensureInitialized()
                val rawSuggestions = runInterruptible {
                    ServiceList.YouTube.suggestionExtractor?.suggestionList(trimmed).orEmpty()
                }
                Result.success(normalizeSearchSuggestions(rawSuggestions))
            }
        } catch (_: TimeoutCancellationException) {
            Result.failure(IOException("Hết thời gian tải gợi ý tìm kiếm"))
        } catch (err: Exception) {
            if (err is kotlinx.coroutines.CancellationException) throw err
            Result.failure(err)
        }
    }

    suspend fun search(
        query: String,
        tab: YouTubeSearchTab
    ): Result<YouTubeSearchResult> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext Result.success(YouTubeSearchResult())
        executeWithSingleRetry(onRetryLog = {
            logger.log("YOUTUBE", "WARN", "Tìm kiếm YouTube Music chậm, đang tự thử lại 1 lần...")
        }) {
            try {
                withTimeout(SEARCH_FETCH_TIMEOUT_MS) {
                    proxyManager.refreshHttpClient()
                    ensureInitialized()
                    val raw = runInterruptible {
                        executeSearchInternal(
                            query = query.trim(),
                            tab = tab,
                            maxResults = YOUTUBE_SEARCH_MAX_RESULTS
                        )
                    }
                    val mergedTracks = mergeAndPersistTracks(raw.tracks)
                    logger.log("YOUTUBE", "INFO", "Tìm kiếm YouTube '$query' (${tab.labelVi}): ${mergedTracks.size} bài, ${raw.collections.size} bộ sưu tập")
                    Result.success(YouTubeSearchResult(tracks = mergedTracks, collections = raw.collections))
                }
            } catch (_: TimeoutCancellationException) {
                logger.log("YOUTUBE", "WARN", "Hết thời gian tìm kiếm YouTube (quá 15 giây)")
                Result.failure(IOException("Hết thời gian kết nối YouTube"))
            } catch (_: SocketTimeoutException) {
                logger.log("YOUTUBE", "WARN", "Timeout socket khi tìm YouTube")
                Result.failure(IOException("Mạng quá chậm, không thể tải kết quả YouTube"))
            } catch (err: Exception) {
                if (err is kotlinx.coroutines.CancellationException) throw err
                logger.log("YOUTUBE", "ERROR", "Lỗi tìm kiếm YouTube: ${err.message}")
                Result.failure(err)
            }
        }
    }

    suspend fun fetchExploreFeed(): Result<YouTubeExploreData> = withContext(Dispatchers.IO) {
        try {
            withTimeout(FEED_TIMEOUT_MS) {
                proxyManager.refreshHttpClient()
                ensureInitialized()
                coroutineScope {
                    val chartsDeferred = async {
                        runCatching {
                            runInterruptible {
                                executeSearchInternal(
                                    query = "Top 100 Nhạc Việt Remix Cover Hot",
                                    tab = YouTubeSearchTab.VIDEOS,
                                    applyDurationFilter = false
                                ).tracks
                            }
                        }.getOrDefault(emptyList())
                    }
                    val trendingDeferred = async {
                        runCatching {
                            runInterruptible {
                                executeSearchInternal(
                                    query = "Nhạc Việt Lofi Chill Live Thịnh Hành",
                                    tab = YouTubeSearchTab.VIDEOS,
                                    applyDurationFilter = false
                                ).tracks
                            }
                        }.getOrDefault(emptyList())
                    }
                    val playlistsDeferred = async {
                        runCatching {
                            runInterruptible {
                                executeSearchInternal(
                                    query = "Playlist Nhạc Việt Nổi Bật",
                                    tab = YouTubeSearchTab.PLAYLISTS,
                                    applyDurationFilter = false
                                ).collections
                            }
                        }.getOrDefault(emptyList())
                    }
                    val mixesDeferred = async {
                        runCatching {
                            runInterruptible {
                                executeSearchInternal(
                                    query = "Album Nhạc Mới Remix Lofi Playlist",
                                    tab = YouTubeSearchTab.PLAYLISTS,
                                    applyDurationFilter = false
                                ).collections
                            }
                        }.getOrDefault(emptyList())
                    }

                    val chartRaw = chartsDeferred.await().take(12)
                    val chartIds = chartRaw.map { it.id }.toSet()
                    val trendingRaw = trendingDeferred.await()
                        .filter { it.id !in chartIds }
                        .ifEmpty { trendingDeferred.await() }
                        .take(12)
                    val playlists = playlistsDeferred.await().take(15)
                    val newReleases = mixesDeferred.await().take(15)

                    if (chartRaw.isEmpty() && trendingRaw.isEmpty() && playlists.isEmpty() && newReleases.isEmpty()) {
                        throw IOException("Không thể tải dữ liệu Khám phá YouTube")
                    }

                    val persistedMap = mergeAndPersistTracks(chartRaw + trendingRaw).associateBy { it.id }
                    val charts = chartRaw.map { persistedMap[it.id] ?: it }
                    val trending = trendingRaw.map { persistedMap[it.id] ?: it }

                    logger.log(
                        "YOUTUBE",
                        "INFO",
                        "Tải Khám phá: ${charts.size} BXH, ${trending.size} thịnh hành, ${playlists.size} playlist, ${newReleases.size} phát hành mới"
                    )
                    Result.success(
                        YouTubeExploreData(
                            trendingTracks = trending,
                            chartTracks = charts,
                            featuredPlaylists = playlists,
                            newReleases = newReleases
                        )
                    )
                }
            }
        } catch (_: TimeoutCancellationException) {
            Result.failure(IOException("Hết thời gian tải Khám phá YouTube Music"))
        } catch (err: Exception) {
            if (err is kotlinx.coroutines.CancellationException) throw err
            logger.log("YOUTUBE", "ERROR", "Lỗi tải Khám phá YouTube Music: ${err.message}")
            Result.failure(err)
        }
    }

    suspend fun fetchMoodExplore(mood: YouTubeExploreMood): Result<YouTubeMoodExploreData> =
        withContext(Dispatchers.IO) {
            try {
                withTimeout(FEED_TIMEOUT_MS) {
                    proxyManager.refreshHttpClient()
                    ensureInitialized()
                    coroutineScope {
                        val songsDeferred = async {
                            runCatching {
                                runInterruptible {
                                    executeSearchInternal(
                                        query = mood.songQuery,
                                        tab = YouTubeSearchTab.VIDEOS,
                                        applyDurationFilter = false
                                    ).tracks
                                }
                            }.getOrDefault(emptyList())
                        }
                        val playlistsDeferred = async {
                            runCatching {
                                runInterruptible {
                                    executeSearchInternal(
                                        query = mood.playlistQuery,
                                        tab = YouTubeSearchTab.PLAYLISTS,
                                        applyDurationFilter = false
                                    ).collections
                                }
                            }.getOrDefault(emptyList())
                        }
                        val songs = mergeAndPersistTracks(songsDeferred.await().take(20))
                        val playlists = playlistsDeferred.await().take(12)
                        if (songs.isEmpty() && playlists.isEmpty()) {
                            throw IOException("Không tìm thấy nội dung cho ${mood.labelVi}")
                        }
                        Result.success(
                            YouTubeMoodExploreData(
                                mood = mood,
                                tracks = songs,
                                playlists = playlists
                            )
                        )
                    }
                }
            } catch (_: TimeoutCancellationException) {
                Result.failure(IOException("Hết thời gian tải mục ${mood.labelVi}"))
            } catch (err: Exception) {
                if (err is kotlinx.coroutines.CancellationException) throw err
                logger.log("YOUTUBE", "ERROR", "Lỗi tải chủ đề ${mood.labelVi}: ${err.message}")
                Result.failure(err)
            }
        }

    suspend fun fetchPlaylistTracks(collection: YouTubeCollectionResult): Result<List<Track>> =
        withContext(Dispatchers.IO) {
            try {
                withTimeout(FEED_TIMEOUT_MS) {
                    proxyManager.refreshHttpClient()
                    ensureInitialized()

                    val extractedTracks = if (collection.kind == YouTubeSearchTab.CHANNELS) {
                        runInterruptible {
                            executeSearchInternal(
                                query = collection.title,
                                tab = YouTubeSearchTab.VIDEOS,
                                applyDurationFilter = false
                            ).tracks
                        }
                    } else {
                        val playlistUrl = normalizePlaylistUrl(collection.url)
                        val playlistInfo = runCatching {
                            runInterruptible {
                                PlaylistInfo.getInfo(ServiceList.YouTube, playlistUrl)
                            }
                        }.getOrNull()
                        val streamItems = playlistInfo?.relatedItems
                            ?.filterIsInstance<StreamInfoItem>()
                            .orEmpty()
                        if (streamItems.isNotEmpty()) {
                            streamItems.map { item ->
                                mapStreamItemToTrack(
                                    item = item,
                                    albumName = collection.title.ifBlank { "YouTube" }
                                )
                            }
                        } else {
                            // Fallback to standard YouTube videos query if channel/browse URL isn't a classic list= URL
                            runInterruptible {
                                executeSearchInternal(
                                    query = collection.title,
                                    tab = YouTubeSearchTab.VIDEOS,
                                    applyDurationFilter = false
                                ).tracks
                            }
                        }
                    }

                    if (extractedTracks.isEmpty()) {
                        throw IOException("Playlist này hiện chưa có bài hát hỗ trợ")
                    }

                    val merged = mergeAndPersistTracks(extractedTracks)
                    logger.log("YOUTUBE", "INFO", "Tải playlist '${collection.title}': ${merged.size} bài hát")
                    Result.success(merged)
                }
            } catch (_: TimeoutCancellationException) {
                Result.failure(IOException("Hết thời gian tải danh sách phát"))
            } catch (err: Exception) {
                if (err is kotlinx.coroutines.CancellationException) throw err
                logger.log("YOUTUBE", "ERROR", "Lỗi tải playlist '${collection.title}': ${err.message}")
                Result.failure(err)
            }
        }

    private fun normalizePlaylistUrl(url: String): String {
        val listMatch = Regex("[?&]list=([^&]+)").find(url)?.groupValues?.getOrNull(1)
        return if (!listMatch.isNullOrBlank()) {
            "https://www.youtube.com/playlist?list=$listMatch"
        } else {
            url
        }
    }

    private fun executeSearchInternal(
        query: String,
        tab: YouTubeSearchTab,
        @Suppress("UNUSED_PARAMETER") applyDurationFilter: Boolean = false,
        maxResults: Int = DEFAULT_SINGLE_PAGE_MAX_RESULTS
    ): YouTubeSearchResult {
        val extractor = ServiceList.YouTube.getSearchExtractor(
            query,
            listOf(tab.filterKey),
            ""
        )
        extractor.fetchPage()
        val initial = extractor.initialPage
        val initialNext = if (maxResults > DEFAULT_SINGLE_PAGE_MAX_RESULTS && initial.hasNextPage()) {
            initial.nextPage
        } else {
            null
        }
        return collectPaginatedSearchResults(
            initialItems = initial.items,
            initialNextPage = initialNext,
            maxResults = maxResults,
            mapStreamItem = { streamItem -> mapStreamItemToTrack(streamItem, albumName = "YouTube") },
            fetchNextPage = { page -> extractor.getPage(page) }
        )
    }

    private fun mapStreamItemToTrack(
        item: StreamInfoItem,
        albumName: String
    ): Track {
        val videoId = extractVideoId(item.url)
        val thumb = item.thumbnails.maxByOrNull { it.width }?.url
        val artist = item.uploaderName.orEmpty().ifBlank { "YouTube Music" }
        val title = item.name.orEmpty()
        return Track(
            id = "yt_$videoId",
            title = title,
            artist = artist,
            album = albumName,
            source = MusicSource.YOUTUBE_MUSIC,
            durationMs = (item.duration.coerceAtLeast(0L)) * 1000L,
            format = AudioFormat.OPUS,
            bitrateKbps = 160,
            sampleRateHz = 48000,
            bitDepth = null,
            fileName = "$title.opus",
            artworkUri = thumb,
            streamUri = item.url,
            youtubeVideoId = videoId,
            genre = AutoGenreClassifier.classify(title, artist, albumName, title),
            downloadStatus = DownloadStatus.NONE
        )
    }

    private suspend fun mergeAndPersistTracks(tracks: List<Track>): List<Track> {
        if (tracks.isEmpty()) return emptyList()
        val distinctTracks = tracks.distinctBy { it.id }
        val existingMap = distinctTracks.map { it.id }
            .chunked(500)
            .flatMap { chunk -> trackDao.getTracksByIds(chunk) }
            .associateBy { it.id }
        val mergedDomain = distinctTracks.map { t ->
            val existing = existingMap[t.id]
            if (existing != null) {
                val existingStatus = runCatching { DownloadStatus.valueOf(existing.downloadStatus) }
                    .getOrDefault(DownloadStatus.NONE)
                val existingFmt = runCatching { AudioFormat.valueOf(existing.format) }
                    .getOrDefault(AudioFormat.OPUS)
                t.copy(
                    format = if (existingStatus == DownloadStatus.COMPLETED) existingFmt else AudioFormat.OPUS,
                    bitrateKbps = if (existingStatus == DownloadStatus.COMPLETED && existing.bitrateKbps > 0) existing.bitrateKbps else t.bitrateKbps,
                    sampleRateHz = if (existingStatus == DownloadStatus.COMPLETED && existing.sampleRateHz > 0) existing.sampleRateHz else t.sampleRateHz,
                    fileName = if (existingStatus == DownloadStatus.COMPLETED && existing.fileName.isNotBlank()) existing.fileName else t.fileName,
                    isFavorite = existing.isFavorite,
                    playCount = existing.playCount,
                    lastPlayedEpochMs = existing.lastPlayedEpochMs,
                    localPath = existing.localPath,
                    downloadStatus = existingStatus,
                    downloadProgress = existing.downloadProgress
                )
            } else {
                t
            }
        }
        val entities = mergedDomain.map { merged ->
            val blob = VietnameseTextNormalizer.normalize("${merged.title} ${merged.artist} ${merged.album}")
            merged.toEntity(blob)
        }
        trackDao.upsertTracks(entities)
        return mergedDomain
    }

    override suspend fun resolveAudioStream(
        videoUrlOrId: String,
        allowRetry: Boolean,
        forceRefresh: Boolean
    ): Result<ResolvedYouTubeStream> = resolveAudioStreamUrl(
        videoUrlOrId = videoUrlOrId,
        allowRetry = allowRetry,
        forceRefresh = forceRefresh
    )

    suspend fun resolveAudioStreamUrl(
        videoUrlOrId: String,
        allowRetry: Boolean = true,
        forceRefresh: Boolean = false
    ): Result<ResolvedYouTubeStream> = withContext(Dispatchers.IO) {
        val fullUrl = if (videoUrlOrId.startsWith("http")) {
            videoUrlOrId
        } else {
            "https://www.youtube.com/watch?v=$videoUrlOrId"
        }
        val videoId = extractVideoId(fullUrl).ifBlank { videoUrlOrId.trim() }

        if (forceRefresh) {
            invalidateCachedStream(videoId)
        } else {
            getValidCachedStream(videoId)?.let { cached ->
                PlaybackDiagnostics.logPlaybackEvent(
                    logger = logger,
                    category = PlaybackFailureCategory.NEWPIPE_EXTRACTOR,
                    level = "INFO",
                    trackId = "yt_$videoId",
                    source = MusicSource.YOUTUBE_MUSIC,
                    format = cached.format,
                    detail = "Reused valid cached YouTube stream URL (fallbacks=${cached.fallbackCandidates.size})",
                    redactedTarget = PlaybackDiagnostics.redactStreamUrlForLogs(cached.streamUrl, cached.expiresAtEpochMs)
                )
                return@withContext Result.success(cached.copy(fromStreamCache = true))
            }
        }

        val entry = inFlightStreamMutex.withLock {
            if (!forceRefresh) {
                getValidCachedStream(videoId)?.let { cached ->
                    return@withContext Result.success(cached.copy(fromStreamCache = true))
                }
            }
            val existing = inFlightStreams[videoId]
            val selected = if (existing != null && existing.deferred.isActive && !forceRefresh) {
                existing
            } else {
                val created = inFlightScope.async {
                    resolveAudioStreamInternal(
                        videoId = videoId,
                        fullUrl = fullUrl,
                        allowRetry = allowRetry
                    )
                }
                val newEntry = InFlightStreamRequest(created)
                inFlightStreams[videoId] = newEntry
                newEntry
            }
            selected.waiters.incrementAndGet()
            selected
        }

        try {
            val result = entry.deferred.await()
            result.onSuccess { resolved ->
                if (resolved.streamUrl.isNotBlank() &&
                    !PlaybackDiagnostics.isStreamUrlExpiredOrNearExpiry(
                        expiresAtEpochMs = resolved.expiresAtEpochMs,
                        nowEpochMs = clockMs(),
                        safetyMarginMs = STREAM_EXPIRY_SAFETY_MARGIN_MS
                    )
                ) {
                    putCachedStream(videoId, resolved)
                }
            }
            result
        } finally {
            withContext(NonCancellable) {
                inFlightStreamMutex.withLock {
                    if (entry.waiters.decrementAndGet() <= 0) {
                        if (inFlightStreams[videoId] === entry) {
                            inFlightStreams.remove(videoId)
                        }
                        if (entry.deferred.isActive) {
                            entry.deferred.cancel()
                        }
                    }
                }
            }
        }
    }

    private suspend fun resolveAudioStreamInternal(
        videoId: String,
        fullUrl: String,
        allowRetry: Boolean
    ): Result<ResolvedYouTubeStream> {
        val attemptBlock: suspend () -> Result<ResolvedYouTubeStream> = {
            if (customStreamFetcher != null) {
                customStreamFetcher.invoke(videoId)
            } else {
                extractWithNewPipe(videoId, fullUrl)
            }
        }

        if (!allowRetry) {
            return attemptBlock()
        }
        return executeWithSingleRetry(
            shouldRetry = { err ->
                val classified = PlaybackDiagnostics.classifyPlaybackError(err)
                classified.kind.isRetryable
            },
            onRetryLog = {
                PlaybackDiagnostics.logPlaybackEvent(
                    logger = logger,
                    category = PlaybackFailureCategory.NEWPIPE_EXTRACTOR,
                    level = "WARN",
                    trackId = "yt_$videoId",
                    source = MusicSource.YOUTUBE_MUSIC,
                    format = null,
                    retryCount = 1,
                    detail = "Extraction transient failure; performing single extraction retry"
                )
            },
            block = attemptBlock
        )
    }

    private suspend fun extractWithNewPipe(
        videoId: String,
        fullUrl: String
    ): Result<ResolvedYouTubeStream> {
        return try {
            withTimeout(STREAM_FETCH_TIMEOUT_MS) {
                proxyManager.refreshHttpClient()
                ensureInitialized()
                val streamExtractor: StreamExtractor = ServiceList.YouTube.getStreamExtractor(fullUrl)
                runInterruptible { streamExtractor.fetchPage() }
                val orderedAudioStreams = selectAudioCandidatesOpusFirst(streamExtractor.audioStreams)
                val candidates = orderedAudioStreams.mapNotNull { stream ->
                    toAudioCandidate(stream)
                }
                val primary = candidates.firstOrNull()
                    ?: throw PermanentYouTubeTrackException(
                        kind = PlaybackErrorKind.UNAVAILABLE_PERMANENT,
                        message = "Không tìm thấy luồng âm thanh hỗ trợ cho video này"
                    )
                val fallbacks = candidates.drop(1)
                val durationSeconds = runCatching { streamExtractor.length }.getOrDefault(0L).coerceAtLeast(0L)
                val artworkUrl = runCatching {
                    streamExtractor.thumbnails.maxByOrNull { it.width }?.url
                }.getOrNull()
                val relatedRaw = runCatching {
                    streamExtractor.relatedItems?.items
                        ?.filterIsInstance<StreamInfoItem>()
                        .orEmpty()
                        .filter { isPlayableSearchStreamItem(it) }
                        .map { mapStreamItemToTrack(it, albumName = "YouTube Radio") }
                        .filter { it.youtubeVideoId != videoId && it.id != "yt_$videoId" }
                        .distinctBy { "${it.title.lowercase()}|${it.artist.lowercase()}" }
                        .take(30)
                }.getOrDefault(emptyList())
                if (relatedRaw.isNotEmpty() && videoId.isNotBlank()) {
                    putRelatedCache(videoId, relatedRaw)
                }

                PlaybackDiagnostics.logPlaybackEvent(
                    logger = logger,
                    category = PlaybackFailureCategory.NEWPIPE_EXTRACTOR,
                    level = "INFO",
                    trackId = "yt_$videoId",
                    source = MusicSource.YOUTUBE_MUSIC,
                    format = primary.format,
                    detail = "Extracted audio-only ${primary.format.extension.uppercase()} (${primary.bitrateKbps} kbps, ${primary.sampleRateHz}Hz, fallbacks=${fallbacks.size})",
                    redactedTarget = PlaybackDiagnostics.redactStreamUrlForLogs(primary.streamUrl, primary.expiresAtEpochMs)
                )
                Result.success(
                    ResolvedYouTubeStream(
                        streamUrl = primary.streamUrl,
                        format = primary.format,
                        bitrateKbps = primary.bitrateKbps,
                        sampleRateHz = primary.sampleRateHz,
                        mimeType = primary.mimeType,
                        durationMs = durationSeconds * 1000L,
                        artworkUrl = artworkUrl,
                        relatedTracks = relatedRaw,
                        fallbackCandidates = fallbacks,
                        expiresAtEpochMs = primary.expiresAtEpochMs,
                        fromStreamCache = false
                    )
                )
            }
        } catch (timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            PlaybackDiagnostics.logPlaybackEvent(
                logger = logger,
                category = PlaybackFailureCategory.NEWPIPE_EXTRACTOR,
                level = "WARN",
                trackId = "yt_$videoId",
                source = MusicSource.YOUTUBE_MUSIC,
                format = null,
                detail = "Timed out extracting YouTube audio stream (>7.5s)"
            )
            Result.failure(
                RetryableYouTubeExtractionException(
                    kind = PlaybackErrorKind.TIMEOUT,
                    message = "Hết thời gian tải luồng YouTube",
                    cause = timeout
                )
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (socketTimeout: SocketTimeoutException) {
            PlaybackDiagnostics.logPlaybackEvent(
                logger = logger,
                category = PlaybackFailureCategory.NETWORK_HTTP,
                level = "WARN",
                trackId = "yt_$videoId",
                source = MusicSource.YOUTUBE_MUSIC,
                format = null,
                detail = "Socket timeout extracting YouTube audio stream"
            )
            Result.failure(
                RetryableYouTubeExtractionException(
                    kind = PlaybackErrorKind.TIMEOUT,
                    message = "Hết thời gian kết nối YouTube",
                    cause = socketTimeout
                )
            )
        } catch (err: Exception) {
            val classified = PlaybackDiagnostics.classifyPlaybackError(err)
            PlaybackDiagnostics.logPlaybackEvent(
                logger = logger,
                category = classified.category,
                level = "ERROR",
                trackId = "yt_$videoId",
                source = MusicSource.YOUTUBE_MUSIC,
                format = null,
                httpCode = classified.httpStatusCode,
                detail = "YouTube extraction error (${classified.kind}): ${classified.technicalDetail}"
            )
            val mappedErr: Throwable = if (!classified.kind.isRetryable) {
                PermanentYouTubeTrackException(
                    kind = classified.kind,
                    message = classified.userMessageVi,
                    cause = err
                )
            } else {
                RetryableYouTubeExtractionException(
                    kind = classified.kind,
                    httpCode = classified.httpStatusCode,
                    message = classified.userMessageVi,
                    cause = err
                )
            }
            Result.failure(mappedErr)
        }
    }

    private fun toAudioCandidate(stream: AudioStream): YouTubeAudioCandidate? {
        val url = stream.content?.takeIf { it.isNotBlank() } ?: return null
        val mime = stream.format?.mimeType.orEmpty()
        val isOpus = isOpusStreamCandidate(
            codec = stream.codec,
            mimeType = mime,
            formatName = stream.format?.name,
            mediaFormat = stream.format
        )
        val format = if (isOpus) AudioFormat.OPUS else AudioFormat.M4A
        val sampleRateHz = if (format == AudioFormat.OPUS) 48000 else 44100
        val bitrateKbps = stream.averageBitrate
            .takeIf { it > 0 }
            ?: stream.bitrate.takeIf { it > 0 }?.div(1000)
            ?: if (isOpus) 96 else 64
        val expiresAt = PlaybackDiagnostics.parseGoogleVideoExpireMs(url)
        return YouTubeAudioCandidate(
            streamUrl = url,
            format = format,
            bitrateKbps = bitrateKbps,
            sampleRateHz = sampleRateHz,
            mimeType = mime.ifBlank { if (isOpus) "audio/webm" else "audio/mp4" },
            expiresAtEpochMs = expiresAt
        )
    }

    fun getValidCachedStream(videoId: String): ResolvedYouTubeStream? {
        if (videoId.isBlank()) return null
        val now = clockMs()
        synchronized(streamCacheLock) {
            val entry = streamCache[videoId] ?: return null
            val expiredByParam = PlaybackDiagnostics.isStreamUrlExpiredOrNearExpiry(
                expiresAtEpochMs = entry.stream.expiresAtEpochMs,
                nowEpochMs = now,
                safetyMarginMs = STREAM_EXPIRY_SAFETY_MARGIN_MS
            )
            val expiredByAge = now - entry.cachedAtMs >= STREAM_CACHE_TTL_MS
            if (expiredByParam || expiredByAge) {
                streamCache.remove(videoId)
                return null
            }
            return entry.stream
        }
    }

    fun invalidateCachedStream(videoId: String) {
        if (videoId.isBlank()) return
        synchronized(streamCacheLock) {
            streamCache.remove(videoId)
        }
    }

    fun clearStreamCache() {
        synchronized(streamCacheLock) {
            streamCache.clear()
        }
    }

    private fun putCachedStream(videoId: String, stream: ResolvedYouTubeStream) {
        if (videoId.isBlank()) return
        synchronized(streamCacheLock) {
            streamCache[videoId] = CachedResolvedStream(
                stream = stream,
                cachedAtMs = clockMs()
            )
        }
    }

    private fun isLoginRequiredError(rawMsg: String): Boolean {
        return rawMsg.contains("Sign in", ignoreCase = true) ||
            rawMsg.contains("confirm you're not a bot", ignoreCase = true) ||
            rawMsg.contains("login", ignoreCase = true) ||
            rawMsg.contains("Vui lòng vào Cài đặt", ignoreCase = true)
    }

    private suspend fun <T> executeWithSingleRetry(
        shouldRetry: (Throwable) -> Boolean = { true },
        onRetryLog: () -> Unit,
        block: suspend () -> Result<T>
    ): Result<T> {
        val first = block()
        val firstErr = first.exceptionOrNull() ?: return first
        if (!shouldRetry(firstErr)) return first
        onRetryLog()
        delay(250L)
        return block()
    }

    private fun extractVideoId(url: String): String {
        val match = Regex("[?&]v=([^&]+)").find(url)
        return match?.groupValues?.getOrNull(1) ?: url.substringAfterLast('/').substringBefore('?')
    }

    fun getCachedRelatedTracks(videoId: String): List<Track>? {
        if (videoId.isBlank()) return null
        val now = System.currentTimeMillis()
        synchronized(relatedCacheLock) {
            val entry = relatedCache[videoId] ?: return null
            if (now - entry.fetchedAtMs > RELATED_CACHE_TTL_MS) {
                relatedCache.remove(videoId)
                return null
            }
            return entry.tracks
        }
    }

    private fun putRelatedCache(videoId: String, tracks: List<Track>) {
        if (videoId.isBlank() || tracks.isEmpty()) return
        synchronized(relatedCacheLock) {
            relatedCache[videoId] = CachedRelatedBatch(
                tracks = tracks,
                fetchedAtMs = System.currentTimeMillis()
            )
        }
    }

    fun clearRelatedCache() {
        synchronized(relatedCacheLock) {
            relatedCache.clear()
        }
    }

    private suspend fun enforceAntiBanSpacing() {
        val elapsed = System.currentTimeMillis() - lastDiscoveryRequestAtMs
        if (elapsed in 0 until MIN_ANTI_BAN_INTERVAL_MS) {
            delay(MIN_ANTI_BAN_INTERVAL_MS - elapsed)
        }
        lastDiscoveryRequestAtMs = System.currentTimeMillis()
    }

    /**
     * Fetches related / Up Next recommendations for a regular YouTube track using:
     * 1) In-memory TTL cache when enough unseen recommendations remain
     * 2) Regular YouTube StreamExtractor.relatedItems (related videos + related Mix playlists)
     * 3) Diversified regular YouTube video queries when initial related items are exhausted or filtered
     */
    suspend fun fetchRelatedTracks(
        seedTrack: Track,
        excludeIds: Set<String> = emptySet(),
        limit: Int = 15,
        variationSeed: Int = 0
    ): Result<List<Track>> = withContext(Dispatchers.IO) {
        val videoId = (seedTrack.youtubeVideoId ?: seedTrack.streamUri?.let(::extractVideoId)).orEmpty()
        val normalizedSeedSig = "${seedTrack.title.trim().lowercase()}|${seedTrack.artist.trim().lowercase()}"

        fun filterAndCap(candidates: List<Track>): List<Track> {
            val seenSigs = hashSetOf(normalizedSeedSig)
            return candidates.filter { item ->
                if (item.id == seedTrack.id || item.id in excludeIds) return@filter false
                if (videoId.isNotBlank() && item.youtubeVideoId == videoId) return@filter false
                val sig = "${item.title.trim().lowercase()}|${item.artist.trim().lowercase()}"
                seenSigs.add(sig)
            }.take(limit)
        }

        val cached = getCachedRelatedTracks(videoId)
        val unseenFromCache = if (!cached.isNullOrEmpty()) filterAndCap(cached) else emptyList()
        if (unseenFromCache.size >= minOf(limit, 8)) {
            val persisted = mergeAndPersistTracks(unseenFromCache)
            return@withContext Result.success(persisted)
        }

        relatedFetchMutex.withLock {
            // Re-check cache after waiting on mutex (covers concurrent stream resolution)
            val rechecked = getCachedRelatedTracks(videoId)
            val recheckedUnseen = if (!rechecked.isNullOrEmpty()) filterAndCap(rechecked) else emptyList()
            if (recheckedUnseen.size >= minOf(limit, 8)) {
                val persisted = mergeAndPersistTracks(recheckedUnseen)
                return@withContext Result.success(persisted)
            }

            try {
                withTimeout(STREAM_FETCH_TIMEOUT_MS + 4_500L) {
                    proxyManager.refreshHttpClient()
                    ensureInitialized()

                    val pool = mutableListOf<Track>()
                    rechecked?.let { pool += it }

                    var relatedPlaylistUrl: String? = null
                    if (videoId.isNotBlank() && rechecked.isNullOrEmpty()) {
                        enforceAntiBanSpacing()
                        runCatching {
                            val fullUrl = "https://www.youtube.com/watch?v=$videoId"
                            val extractor = ServiceList.YouTube.getStreamExtractor(fullUrl)
                            runInterruptible { extractor.fetchPage() }
                            val rawItems = extractor.relatedItems?.items.orEmpty()
                            rawItems.filterIsInstance<StreamInfoItem>()
                                .filter { isPlayableSearchStreamItem(it) }
                                .map { mapStreamItemToTrack(it, albumName = "YouTube Radio") }
                                .let { pool += it }
                            val mixPlaylist = rawItems.filterIsInstance<PlaylistInfoItem>()
                                .firstOrNull { !it.url.isNullOrBlank() && it.url.contains("list=", ignoreCase = true) }
                            relatedPlaylistUrl = mixPlaylist?.url
                        }
                    }

                    // If watch-page related videos alone don't yield enough unseen items, expand from a related YouTube Mix/playlist
                    if (filterAndCap(pool).size < limit && !relatedPlaylistUrl.isNullOrBlank()) {
                        enforceAntiBanSpacing()
                        runCatching {
                            val normalizedPlUrl = normalizePlaylistUrl(relatedPlaylistUrl!!)
                            val plInfo = runInterruptible {
                                PlaylistInfo.getInfo(ServiceList.YouTube, normalizedPlUrl)
                            }
                            plInfo.relatedItems
                                .filterIsInstance<StreamInfoItem>()
                                .filter { isPlayableSearchStreamItem(it) }
                                .map { mapStreamItemToTrack(it, albumName = "YouTube Radio") }
                                .let { pool += it }
                        }
                    }

                    // If unseen candidates remain sparse (e.g. long queue deduplication), query diversified regular YouTube video mixes
                    val queries = buildRelatedSearchQueries(seedTrack, variationSeed)
                    for (q in queries) {
                        if (filterAndCap(pool).size >= limit) break
                        if (q.isBlank()) continue
                        enforceAntiBanSpacing()
                        val searchHits = runCatching {
                            runInterruptible {
                                executeSearchInternal(
                                    query = q,
                                    tab = YouTubeSearchTab.VIDEOS
                                ).tracks
                            }
                        }.getOrDefault(emptyList())
                        pool += searchHits
                    }

                    if (videoId.isNotBlank() && pool.isNotEmpty()) {
                        putRelatedCache(videoId, pool.distinctBy { it.id }.take(45))
                    }
                    val ready = filterAndCap(pool)
                    val persisted = mergeAndPersistTracks(ready)
                    logger.log(
                        "YOUTUBE_RADIO",
                        "INFO",
                        "Up Next YouTube thường cho '${seedTrack.title}': tìm thấy ${persisted.size} bài gợi ý mới"
                    )
                    Result.success(persisted)
                }
            } catch (err: Exception) {
                if (err is kotlinx.coroutines.CancellationException) throw err
                val fallbackCached = filterAndCap(cached.orEmpty())
                if (fallbackCached.isNotEmpty()) {
                    val persisted = mergeAndPersistTracks(fallbackCached)
                    return@withContext Result.success(persisted)
                }
                logger.log("YOUTUBE_RADIO", "WARN", "Không thể tải Up Next cho '${seedTrack.title}': ${err.message}")
                Result.failure(err)
            }
        }
    }

    /**
     * Lightweight, failure-tolerant YouTube discovery search used by the AI Smart Playlist engine
     * to blend ~30% fresh tracks when online while working seamlessly offline.
     */
    suspend fun searchDiscoveryTracks(
        queries: List<String>,
        excludeIds: Set<String>,
        maxTracks: Int = 6
    ): List<Track> = withContext(Dispatchers.IO) {
        if (queries.isEmpty() || maxTracks <= 0) return@withContext emptyList()
        relatedFetchMutex.withLock {
            val collected = mutableListOf<Track>()
            val seenIds = excludeIds.toMutableSet()
            runCatching {
                withTimeout(DISCOVERY_SEARCH_TIMEOUT_MS) {
                    proxyManager.refreshHttpClient()
                    ensureInitialized()
                    for (query in queries.distinct().take(2)) {
                        if (collected.size >= maxTracks) break
                        if (query.isBlank()) continue
                        enforceAntiBanSpacing()
                        val raw = runCatching {
                            runInterruptible {
                                executeSearchInternal(query = query, tab = YouTubeSearchTab.VIDEOS).tracks
                            }
                        }.getOrDefault(emptyList())
                        raw.forEach { candidate ->
                            if (collected.size < maxTracks && seenIds.add(candidate.id)) {
                                collected += candidate
                            }
                        }
                    }
                }
            }
            if (collected.isNotEmpty()) {
                runCatching { mergeAndPersistTracks(collected) }.getOrDefault(collected)
            } else {
                emptyList()
            }
        }
    }

    companion object {
        const val STREAM_FETCH_TIMEOUT_MS = 7_500L
        const val SEARCH_FETCH_TIMEOUT_MS = 15_000L
        const val SUGGESTION_TIMEOUT_MS = 3_500L
        const val FEED_TIMEOUT_MS = 8_000L
        const val DISCOVERY_SEARCH_TIMEOUT_MS = 4_800L
        const val MIN_ANTI_BAN_INTERVAL_MS = 1_200L
        const val RELATED_CACHE_TTL_MS = 30L * 60L * 1000L
        const val MAX_RELATED_CACHE_ENTRIES = 48
        const val STREAM_CACHE_TTL_MS = 20L * 60L * 1000L
        const val STREAM_EXPIRY_SAFETY_MARGIN_MS = 90_000L
        const val MAX_STREAM_CACHE_ENTRIES = 24
        const val YOUTUBE_SEARCH_MAX_RESULTS = 50
        private const val DEFAULT_SINGLE_PAGE_MAX_RESULTS = 20
        private const val MAX_CONTINUATION_PAGES = 5
        const val MAX_SEARCH_SUGGESTIONS = 10

        internal fun normalizeSearchSuggestions(
            raw: List<String>,
            maxCount: Int = MAX_SEARCH_SUGGESTIONS
        ): List<String> {
            val seen = HashSet<String>()
            return raw.asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && seen.add(it.lowercase()) }
                .take(maxCount)
                .toList()
        }

        internal fun collectPaginatedSearchResults(
            initialItems: List<InfoItem>,
            initialNextPage: Page?,
            maxResults: Int = YOUTUBE_SEARCH_MAX_RESULTS,
            mapStreamItem: (StreamInfoItem) -> Track,
            fetchNextPage: (Page) -> ListExtractor.InfoItemsPage<InfoItem>?
        ): YouTubeSearchResult {
            val tracks = mutableListOf<Track>()
            val collections = mutableListOf<YouTubeCollectionResult>()
            val seenTrackIds = LinkedHashSet<String>()
            val seenCollectionIds = LinkedHashSet<String>()

            fun totalCollected(): Int = tracks.size + collections.size

            fun appendPageItems(items: List<InfoItem>): Int {
                var addedCount = 0
                for (item in items) {
                    if (totalCollected() >= maxResults) break
                    when (item) {
                        is StreamInfoItem -> {
                            if (isPlayableSearchStreamItem(item)) {
                                val mapped = mapStreamItem(item)
                                if (seenTrackIds.add(mapped.id)) {
                                    tracks += mapped
                                    addedCount++
                                }
                            }
                        }
                        is PlaylistInfoItem -> {
                            val id = item.url.orEmpty()
                            if (id.isNotBlank() && seenCollectionIds.add(id)) {
                                collections += YouTubeCollectionResult(
                                    id = id,
                                    title = item.name.orEmpty(),
                                    subtitle = buildString {
                                        val uploader = item.uploaderName.orEmpty().trim()
                                        if (uploader.isNotBlank()) append(uploader)
                                        if (item.streamCount > 0) {
                                            if (isNotEmpty()) append(" • ")
                                            append("${item.streamCount} video")
                                        }
                                        if (isEmpty()) append("Playlist YouTube")
                                    },
                                    artworkUrl = item.thumbnails.maxByOrNull { it.width }?.url,
                                    url = id,
                                    kind = YouTubeSearchTab.PLAYLISTS
                                )
                                addedCount++
                            }
                        }
                        is ChannelInfoItem -> {
                            val id = item.url.orEmpty()
                            if (id.isNotBlank() && seenCollectionIds.add(id)) {
                                collections += YouTubeCollectionResult(
                                    id = id,
                                    title = item.name.orEmpty(),
                                    subtitle = "Kênh YouTube",
                                    artworkUrl = item.thumbnails.maxByOrNull { it.width }?.url,
                                    url = id,
                                    kind = YouTubeSearchTab.CHANNELS
                                )
                                addedCount++
                            }
                        }
                    }
                }
                return addedCount
            }

            appendPageItems(initialItems)

            var nextPage = initialNextPage
            var pagesFetched = 0
            while (
                totalCollected() < maxResults &&
                nextPage != null &&
                pagesFetched < MAX_CONTINUATION_PAGES
            ) {
                val pageResult = runCatching { fetchNextPage(nextPage!!) }.getOrNull() ?: break
                val added = appendPageItems(pageResult.items)
                if (added == 0) break
                nextPage = if (pageResult.hasNextPage()) pageResult.nextPage else null
                pagesFetched++
            }

            return YouTubeSearchResult(tracks = tracks, collections = collections)
        }

        internal fun isPlayableSearchStreamItem(item: StreamInfoItem): Boolean {
            return !item.url.isNullOrBlank()
        }

        internal fun filterSearchStreamItems(items: List<StreamInfoItem>): List<StreamInfoItem> {
            return items.filter { isPlayableSearchStreamItem(it) }
        }

        internal fun buildRelatedSearchQuery(track: Track): String {
            val cleanArtist = track.artist
                .replace(Regex("(?i)\\s*-\\s*topic$"), "")
                .replace(Regex("(?i)official|vevo|channel"), "")
                .trim()
                .takeIf { it.isNotBlank() && !it.equals("YouTube Music", ignoreCase = true) }
            val cleanTitleWords = track.title
                .replace(Regex("\\[[^\\]]*]|\\([^)]*\\)"), " ")
                .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
                .split(Regex("\\s+"))
                .filter { it.length >= 2 }
                .take(4)
                .joinToString(" ")
            return when {
                !cleanArtist.isNullOrBlank() && cleanTitleWords.isNotBlank() -> "$cleanArtist $cleanTitleWords mix"
                !cleanArtist.isNullOrBlank() -> "$cleanArtist playlist"
                cleanTitleWords.isNotBlank() -> "$cleanTitleWords music mix"
                else -> "Nhạc hay tuyển chọn"
            }
        }

        internal fun buildRelatedSearchQueries(track: Track, variationSeed: Int = 0): List<String> {
            val cleanArtist = track.artist
                .replace(Regex("(?i)\\s*-\\s*topic$"), "")
                .replace(Regex("(?i)official|vevo|channel"), "")
                .trim()
                .takeIf { it.isNotBlank() && !it.equals("YouTube Music", ignoreCase = true) }
            val primary = buildRelatedSearchQuery(track)
            val genreLabel = track.genre.displayNameVi
            val candidates = buildList {
                add(primary)
                if (!cleanArtist.isNullOrBlank()) {
                    add("$cleanArtist nhạc hay tuyển chọn")
                    add("nhạc giống $cleanArtist")
                }
                if (genreLabel.isNotBlank()) {
                    add("$genreLabel hay nhất mix")
                }
                add("Nhạc Việt acoustic remix ballad tuyển chọn")
            }.distinct()
            if (candidates.size <= 1 || variationSeed <= 0) return candidates.take(2)
            val offset = variationSeed % candidates.size
            return (candidates.drop(offset) + candidates.take(offset)).take(2)
        }

        internal fun isOpusStreamCandidate(
            codec: String?,
            mimeType: String?,
            formatName: String?,
            mediaFormat: MediaFormat? = null
        ): Boolean {
            if (mediaFormat == MediaFormat.WEBMA_OPUS) return true
            return codec.orEmpty().contains("opus", ignoreCase = true) ||
                mimeType.orEmpty().contains("opus", ignoreCase = true) ||
                mimeType.orEmpty().contains("webm", ignoreCase = true) ||
                formatName.orEmpty().contains("opus", ignoreCase = true) ||
                formatName.orEmpty().contains("webm", ignoreCase = true)
        }

        internal fun isM4aStreamCandidate(
            codec: String?,
            mimeType: String?,
            formatName: String?,
            mediaFormat: MediaFormat? = null
        ): Boolean {
            if (mediaFormat == MediaFormat.M4A) return true
            return codec.orEmpty().contains("mp4a", ignoreCase = true) ||
                mimeType.orEmpty().contains("mp4", ignoreCase = true) ||
                mimeType.orEmpty().contains("m4a", ignoreCase = true) ||
                formatName.orEmpty().contains("m4a", ignoreCase = true)
        }

        internal fun selectAudioCandidatesOpusFirst(
            streams: List<AudioStream>
        ): List<AudioStream> {
            return streams
                .filter { !it.content.isNullOrBlank() }
                .sortedWith(
                    compareByDescending<AudioStream> { stream ->
                        when {
                            isOpusStreamCandidate(
                                codec = stream.codec,
                                mimeType = stream.format?.mimeType,
                                formatName = stream.format?.name,
                                mediaFormat = stream.format
                            ) -> 2
                            isM4aStreamCandidate(
                                codec = stream.codec,
                                mimeType = stream.format?.mimeType,
                                formatName = stream.format?.name,
                                mediaFormat = stream.format
                            ) -> 1
                            else -> 0
                        }
                    }.thenByDescending { it.averageBitrate.coerceAtLeast(it.bitrate) }
                )
                .distinctBy { it.content }
        }

        internal fun selectBestOpusFirstStream(
            streams: List<AudioStream>
        ): AudioStream? = selectAudioCandidatesOpusFirst(streams).firstOrNull()
    }
}

data class YouTubeAudioCandidate(
    val streamUrl: String,
    val format: AudioFormat,
    val bitrateKbps: Int,
    val sampleRateHz: Int,
    val mimeType: String,
    val expiresAtEpochMs: Long? = null
)

data class ResolvedYouTubeStream(
    val streamUrl: String,
    val format: AudioFormat,
    val bitrateKbps: Int,
    val sampleRateHz: Int,
    val mimeType: String,
    val durationMs: Long,
    val artworkUrl: String?,
    val relatedTracks: List<Track> = emptyList(),
    val fallbackCandidates: List<YouTubeAudioCandidate> = emptyList(),
    val expiresAtEpochMs: Long? = null,
    val fromStreamCache: Boolean = false
)
