package com.laughing.musicplayer

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.laughing.musicplayer.audio.CastPlaybackCoordinator
import com.laughing.musicplayer.audio.DualPlayerCrossfadeController
import com.laughing.musicplayer.audio.MusicLibraryService
import com.laughing.musicplayer.audio.PlaybackDiagnostics
import com.laughing.musicplayer.audio.PlaybackFailureCategory
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.util.ActivityLogger
import com.laughing.musicplayer.core.util.SecureCredentialStore
import com.laughing.musicplayer.data.local.ListeningBehaviorStore
import com.laughing.musicplayer.data.local.MusicPlayerDatabase
import com.laughing.musicplayer.data.local.SettingsDataStore
import com.laughing.musicplayer.data.storage.AudioTagEditor
import com.laughing.musicplayer.data.storage.CacheManager
import com.laughing.musicplayer.data.storage.OfflineMusicRepository
import com.laughing.musicplayer.data.storage.UnifiedStorageManager
import com.laughing.musicplayer.data.telegram.TelegramAuthentication
import com.laughing.musicplayer.data.telegram.TelegramChatBrowser
import com.laughing.musicplayer.data.telegram.TelegramCore
import com.laughing.musicplayer.data.telegram.TelegramFileResolver
import com.laughing.musicplayer.data.telegram.TelegramForumTopics
import com.laughing.musicplayer.data.telegram.TelegramMessageScanner
import com.laughing.musicplayer.data.telegram.TelegramMusicRepository
import com.laughing.musicplayer.data.telegram.TelegramRateLimiter
import com.laughing.musicplayer.data.youtube.YouTubeDownloadManager
import com.laughing.musicplayer.data.youtube.YouTubeMusicRepository
import com.laughing.musicplayer.data.youtube.YouTubeSessionCookieManager
import com.laughing.musicplayer.integrations.AiSmartMixEngine
import com.laughing.musicplayer.integrations.AndroidNetworkMonitor
import com.laughing.musicplayer.integrations.NetworkProxyManager
import com.laughing.musicplayer.integrations.PlaylistAndSmartMixManager
import com.laughing.musicplayer.lyrics.LyricsEngine
import com.laughing.musicplayer.nativebridge.RustCoreBridge
import com.laughing.musicplayer.ui.theme.ArtworkEffectsCache
import com.laughing.musicplayer.widget.WidgetStateManager
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi
import java.util.concurrent.atomic.AtomicBoolean

@UnstableApi
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database = MusicPlayerDatabase.getInstance(appContext)
    val credentialStore = SecureCredentialStore(appContext)
    val settingsDataStore = SettingsDataStore(appContext, credentialStore)
    val activityLogger = ActivityLogger(database.activityLogDao())

    val storageManager = UnifiedStorageManager(appContext, settingsDataStore, activityLogger)
    val cacheManager = CacheManager(appContext, database.downloadCacheDao(), settingsDataStore, activityLogger)
    val youTubeCookieManager = YouTubeSessionCookieManager(
        appContext,
        credentialStore,
        settingsDataStore,
        activityLogger
    )
    val networkProxyManager = NetworkProxyManager(settingsDataStore, youTubeCookieManager, activityLogger)

    val offlineMusicRepository by lazy {
        OfflineMusicRepository(
            appContext,
            database.trackDao(),
            storageManager,
            settingsDataStore,
            activityLogger
        )
    }

    val telegramRateLimiter = TelegramRateLimiter(settingsDataStore, activityLogger)
    val telegramCore = TelegramCore(appContext, credentialStore, activityLogger, telegramRateLimiter)
    val telegramAuthentication = TelegramAuthentication(
        telegramCore,
        settingsDataStore,
        activityLogger
    ) {
        database.trackDao().deletePersonalTelegramTracks()
        database.telegramDao().clearAllSources()
        database.telegramDao().clearAllTopics()
        database.telegramDao().clearAllCheckpoints()
        activityLogger.log("TG_AUTH", "INFO", "Đã dọn dữ liệu Telegram khi đăng xuất")
    }
    val telegramFileResolver = TelegramFileResolver(
        telegramCore,
        database.trackDao(),
        storageManager,
        activityLogger
    )
    val telegramForumTopics by lazy {
        TelegramForumTopics(
            telegramCore,
            database.telegramDao(),
            database.trackDao(),
            activityLogger,
            telegramRateLimiter
        )
    }
    val telegramChatBrowser by lazy {
        TelegramChatBrowser(
            telegramCore,
            telegramForumTopics,
            database.telegramDao(),
            database.trackDao(),
            activityLogger,
            telegramRateLimiter
        )
    }
    val telegramMessageScanner by lazy {
        TelegramMessageScanner(
            telegramCore,
            telegramForumTopics,
            database.trackDao(),
            database.telegramDao(),
            settingsDataStore,
            storageManager,
            activityLogger,
            telegramRateLimiter
        )
    }
    val telegramMusicRepository by lazy {
        TelegramMusicRepository(
            appContext,
            telegramCore,
            telegramFileResolver,
            telegramChatBrowser,
            telegramMessageScanner,
            database.trackDao(),
            database.downloadCacheDao(),
            storageManager,
            activityLogger,
            telegramRateLimiter
        )
    }

    val youTubeMusicRepository = YouTubeMusicRepository(networkProxyManager, database.trackDao(), activityLogger)
    val youTubeDownloadManager by lazy {
        YouTubeDownloadManager(
            appContext,
            database.trackDao(),
            database.downloadCacheDao(),
            storageManager,
            activityLogger
        )
    }

    val playlistAndSmartMixManager = PlaylistAndSmartMixManager(
        database.playlistDao(),
        database.trackDao(),
        activityLogger
    )

    val listeningBehaviorStore = ListeningBehaviorStore(appContext)
    val aiSmartMixEngine by lazy { AiSmartMixEngine(youTubeMusicRepository, activityLogger) }
    val networkMonitor = AndroidNetworkMonitor(appContext, activityLogger)

    val lyricsEngine by lazy {
        LyricsEngine(
            storageManager,
            { networkProxyManager.getHttpClient() },
            activityLogger
        )
    }

    val playerController = DualPlayerCrossfadeController(
        appContext,
        telegramCore,
        telegramFileResolver,
        cacheManager,
        youTubeMusicRepository,
        database.trackDao(),
        settingsDataStore,
        playlistAndSmartMixManager,
        networkProxyManager,
        activityLogger,
        ioScope = appScope,
        behaviorStore = listeningBehaviorStore,
        networkMonitor = networkMonitor
    )

    val audioTagEditor by lazy {
        AudioTagEditor(
            appContext,
            database.trackDao(),
            activityLogger
        )
    }

    val albumArtworkManager by lazy {
        com.laughing.musicplayer.data.storage.AlbumArtworkManager(
            appContext,
            database.trackDao(),
            { networkProxyManager.getHttpClient() },
            activityLogger
        )
    }

    val castPlaybackCoordinator by lazy {
        CastPlaybackCoordinator(
            appContext,
            playerController,
            activityLogger
        )
    }

    @Volatile
    private var mediaControllerFuture: ListenableFuture<MediaController>? = null
    private val hasTriggeredSessionAutoSync = AtomicBoolean(false)
    private val postFrameInitDone = AtomicBoolean(false)

    init {
        playerController.onEnsureMediaSessionConnected = { connectMediaSessionService() }
        installDefaultAutoExpandHandler(preserveRadioFlag = false)
        appScope.launch {
            playerController.playbackState
                .map { state ->
                    Triple(
                        state.currentTrack?.id to state.isPlaying,
                        state.currentTrack,
                        state.queue
                    )
                }
                .distinctUntilChanged { a, b ->
                    a.first == b.first &&
                        a.second?.artworkUri == b.second?.artworkUri &&
                        a.third.size == b.third.size
                }
                .collect { (_, track, queue) ->
                    WidgetStateManager.publishPlaybackSnapshot(
                        context = appContext,
                        currentTrack = track,
                        queue = queue,
                        isPlaying = playerController.playbackState.value.isPlaying,
                        httpClient = networkProxyManager.getHttpClient()
                    )
                }
        }
    }

    fun onFirstFrameRendered() {
        if (!postFrameInitDone.compareAndSet(false, true)) return
        playerController.restoreLastPlaybackCheckpointIfNeeded()
        appScope.launch(Dispatchers.IO) {
            RustCoreBridge.ensureInitialized(activityLogger)
            youTubeCookieManager.warmUp()
            networkProxyManager.warmUp()
            telegramAuthentication.ensureStarted()
            observeTelegramStartupAutoSync()
        }
        castPlaybackCoordinator.ensureInitialized()
    }

    private fun observeTelegramStartupAutoSync() {
        if (isRobolectricEnvironment()) return
        appScope.launch {
            telegramCore.authState.collect { state ->
                if (state is TdApi.AuthorizationStateReady) {
                    if (!hasTriggeredSessionAutoSync.getAndSet(true)) {
                        val prefs = settingsDataStore.preferencesFlow.first()
                        if (prefs.autoSyncTelegram) {
                            runCatching {
                                val synced = telegramMusicRepository.syncSelectedSources(fullRescan = false)
                                activityLogger.log(
                                    "TG_SYNC",
                                    "INFO",
                                    "Đồng bộ tự động khi khởi động hoàn tất: $synced bài hát"
                                )
                            }.onFailure { err ->
                                activityLogger.log(
                                    "TG_SYNC",
                                    "WARN",
                                    "Đồng bộ tự động khi khởi động bỏ qua: ${err.message}"
                                )
                            }
                        }
                    }
                } else if (state !is TdApi.AuthorizationStateReady) {
                    hasTriggeredSessionAutoSync.set(false)
                }
            }
        }
    }

    private fun isRobolectricEnvironment(): Boolean {
        return Build.FINGERPRINT.equals("robolectric", ignoreCase = true) ||
            Build.HARDWARE.equals("robolectric", ignoreCase = true)
    }

    fun installDefaultAutoExpandHandler(preserveRadioFlag: Boolean = false) {
        playerController.isContinuousRadioActive = { preserveRadioFlag }
        playerController.onAutoExpandQueue = { currentTrack: Track, excludeIds: Set<String> ->
            withContext(Dispatchers.IO) {
                val related = if (currentTrack.source == MusicSource.YOUTUBE_MUSIC) {
                    youTubeMusicRepository.fetchRelatedTracks(
                        seedTrack = currentTrack,
                        excludeIds = excludeIds,
                        limit = 15
                    ).getOrDefault(emptyList())
                } else {
                    emptyList()
                }
                if (related.isNotEmpty()) {
                    related
                } else {
                    val (fallback, source) = playlistAndSmartMixManager.suggestLocalThenTelegramFallback(
                        currentTrack = currentTrack,
                        alreadyQueuedIds = excludeIds,
                        limit = 10
                    )
                    if (fallback.isNotEmpty()) {
                        activityLogger.log(
                            "UP_NEXT_FALLBACK",
                            "INFO",
                            "Hết hàng đợi (nền) — phát tiếp từ thư viện ${source?.labelVi ?: "nội bộ"} (${fallback.size} bài)"
                        )
                    }
                    fallback
                }
            }
        }
    }

    @Synchronized
    fun connectMediaSessionService() {
        if (isRobolectricEnvironment()) {
            return
        }
        val existing = mediaControllerFuture
        if (existing != null) {
            if (!existing.isDone) return
            val stillConnected = runCatching { existing.get().isConnected }.getOrDefault(false)
            if (stillConnected) return
            mediaControllerFuture = null
        }
        if (playerController.hasActiveOrPendingPlayback()) {
            runCatching {
                ContextCompat.startForegroundService(
                    appContext,
                    Intent(appContext, MusicLibraryService::class.java)
                )
            }.onFailure { err ->
                PlaybackDiagnostics.logPlaybackEvent(
                    logger = activityLogger,
                    category = PlaybackFailureCategory.BACKGROUND_EXECUTION,
                    level = "WARN",
                    trackId = playerController.playbackState.value.currentTrack?.id,
                    source = playerController.playbackState.value.currentTrack?.source,
                    format = playerController.playbackState.value.currentTrack?.format,
                    detail = "startForegroundService deferred to MediaController binding: ${err.message}"
                )
            }
        }
        runCatching {
            val sessionToken = SessionToken(
                appContext,
                ComponentName(appContext, MusicLibraryService::class.java)
            )
            val future = MediaController.Builder(appContext, sessionToken).buildAsync()
            mediaControllerFuture = future
            future.addListener(
                {
                    val ok = runCatching { future.get().isConnected }.getOrDefault(false)
                    if (!ok && mediaControllerFuture === future) {
                        mediaControllerFuture = null
                    }
                },
                ContextCompat.getMainExecutor(appContext)
            )
        }.onFailure { err ->
            mediaControllerFuture = null
            PlaybackDiagnostics.logPlaybackEvent(
                logger = activityLogger,
                category = PlaybackFailureCategory.BACKGROUND_EXECUTION,
                level = "WARN",
                trackId = playerController.playbackState.value.currentTrack?.id,
                source = playerController.playbackState.value.currentTrack?.source,
                format = playerController.playbackState.value.currentTrack?.format,
                detail = "Failed to bind MediaLibraryService: ${err.message}"
            )
        }
    }

    internal fun releaseForProcessExit() {
        appScope.cancel()
        networkMonitor.release()
        listeningBehaviorStore.close()
        runCatching { playerController.release() }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MusicPlayerApplication : Application(), androidx.work.Configuration.Provider {
    lateinit var container: AppContainer
        private set

    override val workManagerConfiguration: androidx.work.Configuration
        get() = androidx.work.Configuration.Builder().build()

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        ArtworkEffectsCache.trimMemory(level)
    }

    override fun onTerminate() {
        if (::container.isInitialized) {
            container.releaseForProcessExit()
        }
        super.onTerminate()
    }
}
