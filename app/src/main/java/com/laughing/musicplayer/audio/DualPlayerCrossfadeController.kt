package com.laughing.musicplayer.audio

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.EqState
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.PlaybackEngineMode
import com.laughing.musicplayer.core.model.RepeatMode
import com.laughing.musicplayer.core.model.SleepTimerMode
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.nativebridge.RustCoreBridge
import com.laughing.musicplayer.nativebridge.RustEngineSnapshot
import com.laughing.musicplayer.core.util.ActivityLogger
import com.laughing.musicplayer.core.util.ReplayGainExtractor
import com.laughing.musicplayer.data.local.ListeningBehaviorStore
import com.laughing.musicplayer.data.local.SettingsDataStore
import com.laughing.musicplayer.data.local.TrackDao
import com.laughing.musicplayer.data.storage.CacheManager
import com.laughing.musicplayer.data.telegram.TelegramAudioDataSource
import com.laughing.musicplayer.data.telegram.TelegramCore
import com.laughing.musicplayer.data.telegram.TelegramFileResolver
import com.laughing.musicplayer.data.youtube.YouTubeAudioCandidate
import com.laughing.musicplayer.data.youtube.YouTubeAudioStreamResolver
import com.laughing.musicplayer.data.youtube.YouTubeMusicRepository
import com.laughing.musicplayer.data.youtube.YouTubeSessionCookieManager
import com.laughing.musicplayer.integrations.NetworkConnectivityMonitor
import com.laughing.musicplayer.integrations.NetworkProxyManager
import com.laughing.musicplayer.integrations.NetworkStatus
import com.laughing.musicplayer.integrations.PlaylistAndSmartMixManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

data class PlaybackProgress(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val sleepTimerRemainingMs: Long = 0L
)

data class PlaybackState(
    val currentTrack: Track? = null,
    val queue: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val sleepTimerRemainingMs: Long = 0L,
    val sleepTimerMode: SleepTimerMode = SleepTimerMode.OFF,
    val sleepTimerRemainingTracks: Int = 0,
    val sleepFadeOutEnabled: Boolean = true,
    val sleepFadeOutActive: Boolean = false,
    val effectiveReplayGainDb: Float = 0f,
    val crossfadeActive: Boolean = false,
    val errorMessage: String? = null,
    val activeEngineMode: PlaybackEngineMode = PlaybackEngineMode.EXOPLAYER,
    val activeEngineBackendLabel: String = "ExoPlayer (Media3)",
    val seekSupported: Boolean = true,
    val engineSwitchInProgress: Boolean = false,
    val lifecycleState: PlaybackLifecycleState = PlaybackLifecycleState.IDLE,
    val activeGenerationId: Long = 0L,
    val lastEngineFallbackNotice: String? = null
)

@UnstableApi
class DualPlayerCrossfadeController(
    private val context: Context,
    private val telegramCore: TelegramCore,
    private val telegramFileResolver: TelegramFileResolver,
    private val cacheManager: CacheManager,
    private val youTubeRepository: YouTubeMusicRepository,
    private val trackDao: TrackDao,
    private val settingsDataStore: SettingsDataStore,
    private val playlistManager: PlaylistAndSmartMixManager,
    private val proxyManager: NetworkProxyManager,
    private val logger: ActivityLogger,
    private val ioScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val behaviorStore: ListeningBehaviorStore? = null,
    private val networkMonitor: NetworkConnectivityMonitor? = null,
    private val streamResolverOverride: YouTubeAudioStreamResolver? = null,
    private val resolveTimeoutMs: Long = RESOLVE_TIMEOUT_MS,
    private val bufferingStallTimeoutMs: Long = BUFFERING_STALL_TIMEOUT_MS,
    private val retryBaseDelayMs: Long = RETRY_BASE_BACKOFF_MS,
    private val networkRestoreWaitTimeoutMs: Long = NETWORK_RESTORE_WAIT_TIMEOUT_MS,
    private val crossfadeReadyTimeoutMs: Long = CROSSFADE_READY_TIMEOUT_MS
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val powerLockHelper = PlaybackPowerLockHelper(context, logger)
    private val streamResolver: YouTubeAudioStreamResolver
        get() = streamResolverOverride ?: youTubeRepository

    internal val eqProcessorA = BiquadEqAudioProcessor()
    internal val eqProcessorB = BiquadEqAudioProcessor()
    val eqProcessor: BiquadEqAudioProcessor
        get() = if (activeSlotA) eqProcessorA else eqProcessorB
    internal val activeEqProcessor: BiquadEqAudioProcessor
        get() = if (activeSlotA) eqProcessorA else eqProcessorB
    internal val standbyEqProcessor: BiquadEqAudioProcessor
        get() = if (activeSlotA) eqProcessorB else eqProcessorA

    private val routingDataSourceFactory = object : DataSource.Factory {
        private val defaultFactory = DefaultDataSource.Factory(context)
        private val okHttpFactory = OkHttpDataSource.Factory { req ->
            proxyManager.getStreamHttpClient().newCall(req)
        }.setUserAgent(YouTubeSessionCookieManager.DEFAULT_USER_AGENT)
        private val tgFactory = TelegramAudioDataSource.Factory(
            telegramCore,
            telegramFileResolver,
            cacheManager,
            logger,
            externalScope = ioScope
        )

        override fun createDataSource(): DataSource {
            return object : DataSource {
                private var delegate: DataSource? = null
                private val listeners = mutableListOf<TransferListener>()

                override fun addTransferListener(transferListener: TransferListener) {
                    listeners += transferListener
                }

                override fun open(dataSpec: DataSpec): Long {
                    val chosen = when {
                        dataSpec.uri.scheme == "tg" -> tgFactory.createDataSource()
                        dataSpec.uri.scheme == "http" || dataSpec.uri.scheme == "https" ->
                            okHttpFactory.createDataSource()
                        else -> defaultFactory.createDataSource()
                    }
                    listeners.forEach { chosen.addTransferListener(it) }
                    delegate = chosen
                    return chosen.open(dataSpec)
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    return delegate?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT
                }

                override fun getUri(): Uri? = delegate?.uri

                override fun close() {
                    delegate?.close()
                    delegate = null
                }
            }
        }
    }

    @Volatile
    private var released = false

    val isReleased: Boolean
        get() = released

    private val mediaAudioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    private val playerA: ExoPlayer = buildExoPlayer(eqProcessorA)
    private val playerBDelegate = lazy(LazyThreadSafetyMode.NONE) {
        buildExoPlayer(eqProcessorB).also { attachListeners(it, isSlotA = false) }
    }
    private val playerB: ExoPlayer by playerBDelegate

    internal fun isStandbyPlayerInitialized(): Boolean = playerBDelegate.isInitialized()

    private var activeSlotA = true
    val activePlayer: ExoPlayer
        get() = if (activeSlotA) playerA else playerB
    private val standbyPlayer: ExoPlayer
        get() = if (activeSlotA) playerB else playerA
    private fun standbyIfAllocated(): ExoPlayer? =
        if (activeSlotA) {
            if (playerBDelegate.isInitialized()) playerB else null
        } else {
            playerA
        }

    private val _playbackState = MutableStateFlow(PlaybackState())
    val playbackState: StateFlow<PlaybackState> = _playbackState.asStateFlow()

    private val _playbackProgress = MutableStateFlow(PlaybackProgress())
    val playbackProgress: StateFlow<PlaybackProgress> = _playbackProgress.asStateFlow()

    var onActivePlayerChanged: ((ExoPlayer) -> Unit)? = null
    var onActiveMediaPlayerChanged: ((Player) -> Unit)? = null
    var onEnsureMediaSessionConnected: (() -> Unit)? = null
    var isContinuousRadioActive: (() -> Boolean)? = null
    var onAutoExpandQueue: (suspend (Track, Set<String>) -> List<Track>)? = null

    private val rustAudioEngine = RustAudioEngineController(
        context = context,
        telegramCore = telegramCore,
        telegramFileResolver = telegramFileResolver,
        cacheManager = cacheManager,
        proxyManager = proxyManager,
        logger = logger,
        scope = ioScope
    )
    private var rustPlayerAdapter: RustMedia3PlayerAdapter? = null
    private var requestedEngineMode: PlaybackEngineMode = PlaybackEngineMode.EXOPLAYER
    private var rustEndedHandledForSlotRequest = false
    private var rustCrossfadeTargetIndex: Int? = null
    private var rustCrossfadeIncomingTrack: Track? = null

    private val engineSwitchCoordinator = EngineSwitchCoordinator(debounceWindowMs = 350L)
    private var engineSwitchJob: Job? = null
    @Volatile
    private var rustForcedFallbackToExo = false
    @Volatile
    private var lastResolveStartedAtMs = 0L
    @Volatile
    private var lastResolveDurationMs = 0L
    @Volatile
    private var lastSeekRequestedAtMs = 0L
    var onEngineFallbackNotice: ((String) -> Unit)? = null

    private fun isUsingRustEngine(): Boolean {
        return requestedEngineMode == PlaybackEngineMode.RUST_ENGINE &&
            RustCoreBridge.isNativeAvailable() &&
            !rustForcedFallbackToExo
    }

    private fun ensureRustPlayerAdapter(): RustMedia3PlayerAdapter {
        return rustPlayerAdapter ?: RustMedia3PlayerAdapter(
            looper = mainHandler.looper,
            audioAttributes = mediaAudioAttributes,
            onPlayRequested = { if (!_playbackState.value.isPlaying) togglePlayPause() },
            onPauseRequested = { pausePlayback() },
            onStopRequested = { stopPlayback() },
            onSeekRequested = { posMs -> seekTo(posMs) },
            onNextRequested = { skipToNext() },
            onPreviousRequested = { skipToPrevious() },
            onRepeatModeRequested = { playerMode ->
                val mapped = when (playerMode) {
                    Player.REPEAT_MODE_ONE -> RepeatMode.ONE
                    Player.REPEAT_MODE_ALL -> RepeatMode.ALL
                    else -> RepeatMode.OFF
                }
                setRepeatMode(mapped)
            },
            onShuffleModeRequested = { enabled -> setShuffleEnabled(enabled) }
        ).also { rustPlayerAdapter = it }
    }

    val activeMediaPlayer: Player
        get() = if (isUsingRustEngine()) ensureRustPlayerAdapter() else activePlayer

    private var crossfadeSeconds = 2
    private var autoPlayNext = true
    private var sleepFadeOutEnabled = true
    private var latestEqState: EqState = EqState()
    private var isCrossfading = false
    private var tickerJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var activePlayJob: Job? = null
    private var bufferingWatchdogJob: Job? = null
    private var networkRecoveryJob: Job? = null
    private var cacheYouTubeJob: Job? = null
    private var crossfadeJob: Job? = null
    private var autoQueueJob: Job? = null
    private var replayGainJob: Job? = null
    private var networkObserverJob: Job? = null
    private var activeLoadAttempt = 0
    private val playbackRequestCounter = AtomicLong(0L)
    @Volatile
    private var activePlaybackRequestId = 0L
    @Volatile
    private var userPaused = false
    @Volatile
    private var audioFocusSuppressed = false
    private var consecutiveTrackFailures = 0
    private var bufferingStartedAtMs = 0L
    private var currentActiveResolvedMedia: ResolvedPlayableMedia? = null
    private val triedCandidateUrisForTrack = LinkedHashSet<String>()
    private var slotAReadyDeferred: CompletableDeferred<Result<Unit>>? = null
    private var slotBReadyDeferred: CompletableDeferred<Result<Unit>>? = null
    private var lastObservedNetworkGeneration = -1L

    private val checkpointRestoreStarted = AtomicBoolean(false)
    private var lastSavedCheckpointTrackId: String? = null
    private var lastSavedCheckpointPosMs: Long = -1L
    private var sessionTrackedId: String? = null
    private var sessionOutcomeRecorded: Boolean = false

    private var crossfadingIncomingTrack: Track? = null

    init {
        attachListeners(playerA, isSlotA = true)
        rustAudioEngine.onSlotError = { sessionId, slot, msg, err ->
            val currentSession = rustAudioEngine.currentSessionId()
            if (sessionId == currentSession && slot == rustAudioEngine.activeSlot() && isUsingRustEngine() && !released) {
                val track = _playbackState.value.currentTrack
                val resumePos = _playbackProgress.value.positionMs.coerceAtLeast(0L)
                val attemptAtError = activeLoadAttempt
                val reqId = activePlaybackRequestId
                scope.launch {
                    if (track == null) {
                        failPlayback(msg)
                    } else {
                        handleRecoverableTrackError(
                            track = track,
                            throwable = err ?: IllegalStateException(msg),
                            resumePositionMs = resumePos,
                            attempt = attemptAtError,
                            requestId = reqId
                        )
                    }
                }
            }
        }
        rustAudioEngine.onSeekCapabilityChanged = { sessionId, supported, httpStatus, ttfbMs ->
            if (sessionId == rustAudioEngine.currentSessionId() && isUsingRustEngine() && !released) {
                scope.launch {
                    if (sessionId == rustAudioEngine.currentSessionId() && _playbackState.value.seekSupported != supported) {
                        _playbackState.value = _playbackState.value.copy(seekSupported = supported)
                        syncRustMediaAdapter()
                    }
                    logger.log(
                        "PLAYBACK_METRICS",
                        "INFO",
                        "engine=RUST gen=${rustAudioEngine.currentGenerationId()} session=$sessionId http_status=$httpStatus ttfb_ms=$ttfbMs seek_supported=$supported resolve_ms=$lastResolveDurationMs"
                    )
                }
            }
        }
        rustAudioEngine.onFirstAudioReady = { sessionId, firstAudioMs ->
            if (sessionId == rustAudioEngine.currentSessionId() && isUsingRustEngine() && !released) {
                logger.log(
                    "PLAYBACK_METRICS",
                    "INFO",
                    "engine=RUST gen=${rustAudioEngine.currentGenerationId()} session=$sessionId resolve_ms=$lastResolveDurationMs first_pcm_ms=$firstAudioMs"
                )
            }
        }
        rustAudioEngine.onSeekApplied = { sessionId, seq, actualMs, elapsedMs ->
            if (sessionId == rustAudioEngine.currentSessionId() && isUsingRustEngine() && !released) {
                scope.launch {
                    if (sessionId == rustAudioEngine.currentSessionId()) {
                        _playbackProgress.value = _playbackProgress.value.copy(positionMs = actualMs)
                        _playbackState.value = _playbackState.value.copy(positionMs = actualMs)
                        syncRustMediaAdapter()
                        logger.log(
                            "PLAYBACK_METRICS",
                            "INFO",
                            "engine=RUST gen=${rustAudioEngine.currentGenerationId()} session=$sessionId seek_seq=$seq actual_ms=$actualMs seek_ms=$elapsedMs"
                        )
                    }
                }
            }
        }
        rustAudioEngine.onSeekRejected = { sessionId, seq, preservedMs, reason ->
            if (sessionId == rustAudioEngine.currentSessionId() && isUsingRustEngine() && !released) {
                scope.launch {
                    if (sessionId == rustAudioEngine.currentSessionId()) {
                        val safePos = preservedMs.coerceAtLeast(0L)
                        _playbackProgress.value = _playbackProgress.value.copy(positionMs = safePos)
                        _playbackState.value = _playbackState.value.copy(
                            positionMs = safePos,
                            seekSupported = if (reason.contains("non_seekable") || reason.contains("unsupported")) false else _playbackState.value.seekSupported
                        )
                        syncRustMediaAdapter()
                        logger.log(
                            "RUST_SEEK",
                            "WARN",
                            "engine=RUST gen=${rustAudioEngine.currentGenerationId()} session=$sessionId seek_seq=$seq rejected reason=$reason preserved_ms=$safePos"
                        )
                    }
                }
            }
        }
        observePreferences()
        observeNetworkChanges()
        startPositionTicker()
    }

    internal fun isWakeLockActiveForTest(): Boolean = powerLockHelper.isWakeLockActive()
    internal fun isWifiLockActiveForTest(): Boolean = powerLockHelper.isWifiLockActive()
    internal fun isUserPausedForTest(): Boolean = userPaused
    internal fun isAudioFocusSuppressedForTest(): Boolean = audioFocusSuppressed

    fun hasActiveOrPendingPlayback(): Boolean {
        if (released) return false
        val st = _playbackState.value
        if (st.isPlaying || st.isBuffering || isCrossfading) return true
        if (activePlayJob?.isActive == true || networkRecoveryJob?.isActive == true) return true
        if (isUsingRustEngine()) {
            val rustState = rustAudioEngine.snapshot.value.engineState
            return !userPaused && (rustState == RustEngineSnapshot.STATE_PLAYING || rustState == RustEngineSnapshot.STATE_BUFFERING)
        }
        return !userPaused && activePlayer.playWhenReady && activePlayer.mediaItemCount > 0
    }

    private fun isNetworkConnectedNow(): Boolean {
        return networkMonitor?.refreshCurrentStatus()?.isConnected ?: true
    }

    private fun syncPowerLocks(reason: String) {
        if (released) {
            powerLockHelper.releaseAll("controller_released")
            return
        }
        val st = _playbackState.value
        val curTrack = st.currentTrack
        val isOnlinePlayback = curTrack != null && curTrack.localPath.isNullOrBlank() &&
            (curTrack.source == MusicSource.YOUTUBE_MUSIC || curTrack.source == MusicSource.TELEGRAM)
        val activelyEngaged = !userPaused && !audioFocusSuppressed && (
            st.isPlaying ||
                activePlayer.isPlaying ||
                st.isBuffering ||
                isCrossfading ||
                activePlayJob?.isActive == true ||
                networkRecoveryJob?.isActive == true
            )
        powerLockHelper.syncLocks(
            shouldHoldWakeLock = activelyEngaged,
            shouldHoldWifiLock = activelyEngaged && (isOnlinePlayback || isCrossfading),
            reason = reason
        )
    }

    private fun observeNetworkChanges() {
        val monitor = networkMonitor ?: return
        lastObservedNetworkGeneration = monitor.status.value.generation
        networkObserverJob?.cancel()
        networkObserverJob = scope.launch {
            monitor.status.collect { status ->
                if (status.generation == lastObservedNetworkGeneration) return@collect
                val previousGen = lastObservedNetworkGeneration
                lastObservedNetworkGeneration = status.generation
                val st = _playbackState.value
                val track = st.currentTrack
                PlaybackDiagnostics.logPlaybackEvent(
                    logger = logger,
                    category = PlaybackFailureCategory.NETWORK_HTTP,
                    level = if (status.isConnected) "INFO" else "WARN",
                    trackId = track?.id,
                    source = track?.source,
                    format = track?.format,
                    detail = "Connectivity changed (gen=$previousGen->${status.generation}): connected=${status.isConnected}, transport=${status.transport}"
                )
                if (status.isConnected && !userPaused && !audioFocusSuppressed && track != null) {
                    val isOnline = track.localPath.isNullOrBlank() &&
                        (track.source == MusicSource.YOUTUBE_MUSIC || track.source == MusicSource.TELEGRAM)
                    if (isOnline && st.isBuffering && networkRecoveryJob?.isActive != true && activePlayJob?.isActive != true) {
                        val p = activePlayer
                        val stalledMs = if (bufferingStartedAtMs > 0L) System.currentTimeMillis() - bufferingStartedAtMs else 0L
                        if (stalledMs >= 2_500L || p.playbackState == Player.STATE_IDLE || p.playerError != null) {
                            val resumePos = p.currentPosition.coerceAtLeast(st.positionMs).coerceAtLeast(0L)
                            val expired = PlaybackDiagnostics.isStreamUrlExpiredOrNearExpiry(currentActiveResolvedMedia?.expiresAtEpochMs)
                            playTrackInternal(
                                track = track,
                                resetStandby = true,
                                seekToMs = resumePos,
                                attempt = (activeLoadAttempt + 1).coerceAtMost(MAX_RETRY_ATTEMPTS - 1),
                                forceYouTubeRefresh = expired
                            )
                        }
                    }
                }
            }
        }
    }

    private fun buildExoPlayer(processor: BiquadEqAudioProcessor): ExoPlayer {
        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf(processor))
                    .build()
            }
        }
        val audioAttributes = mediaAudioAttributes

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 12_000,
                /* maxBufferMs = */ 30_000,
                /* bufferForPlaybackMs = */ 600,
                /* bufferForPlaybackAfterRebufferMs = */ 1_200
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val loadErrorPolicy = object : DefaultLoadErrorHandlingPolicy(/* minimumLoadableRetryCount = */ 1) {
            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                val classified = PlaybackDiagnostics.classifyPlaybackError(
                    throwable = loadErrorInfo.exception,
                    isNetworkConnected = isNetworkConnectedNow()
                )
                // Do NOT let ExoPlayer's internal Loader block for 6+ seconds retrying HTTP 403/404/410/429
                // or offline sockets on the same stale URL; immediately surface to DualPlayerCrossfadeController
                // so it can switch OPUS->M4A fallback, force-refresh expired signatures, or await network restore.
                if (classified.kind.shouldRefreshUrl ||
                    classified.kind == PlaybackErrorKind.RATE_LIMITED ||
                    classified.kind == PlaybackErrorKind.NETWORK_OFFLINE ||
                    classified.kind == PlaybackErrorKind.TIMEOUT
                ) {
                    return C.TIME_UNSET
                }
                return super.getRetryDelayMsFor(loadErrorInfo)
            }
        }

        return ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(routingDataSourceFactory)
                    .setLoadErrorHandlingPolicy(loadErrorPolicy)
            )
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
    }

    private data class PlaybackPrefsSnapshot(
        val crossfadeSeconds: Int,
        val autoPlayNext: Boolean,
        val sleepFadeOutEnabled: Boolean,
        val eqState: EqState,
        val shuffleEnabled: Boolean,
        val repeatMode: RepeatMode,
        val playbackEngineMode: PlaybackEngineMode
    )

    private fun observePreferences() {
        scope.launch {
            settingsDataStore.preferencesFlow
                .map { prefs ->
                    PlaybackPrefsSnapshot(
                        crossfadeSeconds = prefs.crossfadeSeconds,
                        autoPlayNext = prefs.autoPlayNext,
                        sleepFadeOutEnabled = prefs.sleepFadeOutEnabled,
                        eqState = prefs.eqState,
                        shuffleEnabled = prefs.shuffleEnabled,
                        repeatMode = prefs.repeatMode,
                        playbackEngineMode = prefs.playbackEngineMode
                    )
                }
                .distinctUntilChanged()
                .collect { prefs ->
                    val prevMode = requestedEngineMode
                    val modeChanged = prevMode != prefs.playbackEngineMode
                    val prevUsingRust = isUsingRustEngine()
                    requestedEngineMode = prefs.playbackEngineMode

                    crossfadeSeconds = prefs.crossfadeSeconds
                    autoPlayNext = prefs.autoPlayNext
                    sleepFadeOutEnabled = prefs.sleepFadeOutEnabled
                    latestEqState = prefs.eqState
                    if (rustAudioEngine.isInitialized()) {
                        rustAudioEngine.setCrossfadeSeconds(prefs.crossfadeSeconds)
                    }

                    val currentTrack = _playbackState.value.currentTrack
                    applyTrackDspSettings(currentTrack, prefs.eqState)

                    _playbackState.value = _playbackState.value.copy(
                        shuffleEnabled = prefs.shuffleEnabled,
                        repeatMode = prefs.repeatMode,
                        sleepFadeOutEnabled = prefs.sleepFadeOutEnabled
                    )
                    if (!prefs.sleepFadeOutEnabled && _playbackState.value.sleepFadeOutActive) {
                        activePlayer.volume = 1f
                        standbyIfAllocated()?.volume = 1f
                        rustAudioEngine.setVolume(1f)
                        _playbackState.value = _playbackState.value.copy(sleepFadeOutActive = false)
                    }

                    if (modeChanged || (prefs.playbackEngineMode == PlaybackEngineMode.RUST_ENGINE && !RustCoreBridge.isNativeAvailable())) {
                        scheduleEngineSwitch(
                            targetMode = prefs.playbackEngineMode,
                            prevUsingRust = prevUsingRust
                        )
                    }
                }
        }
    }

    private fun scheduleEngineSwitch(
        targetMode: PlaybackEngineMode,
        prevUsingRust: Boolean
    ) {
        if (targetMode == PlaybackEngineMode.EXOPLAYER) {
            rustForcedFallbackToExo = false
        }
        val currentEffective = if (prevUsingRust) PlaybackEngineMode.RUST_ENGINE else PlaybackEngineMode.EXOPLAYER
        val gen = engineSwitchCoordinator.tryBeginSwitch(currentEffective, targetMode)
            ?: engineSwitchCoordinator.forceNextGeneration()

        engineSwitchJob?.cancel()
        val wasActivelyPlaying = (_playbackState.value.isPlaying || _playbackState.value.isBuffering) && !userPaused
        val resumeTrack = _playbackState.value.currentTrack
        val resumePos = _playbackProgress.value.positionMs.coerceAtLeast(0L)

        _playbackState.value = _playbackState.value.copy(
            engineSwitchInProgress = true,
            activeGenerationId = gen,
            activeEngineBackendLabel = when (targetMode) {
                PlaybackEngineMode.RUST_ENGINE -> "Đang chuyển sang Rust Engine..."
                PlaybackEngineMode.EXOPLAYER -> "Đang chuyển sang ExoPlayer..."
            }
        )
        logger.log(
            "ENGINE_SWITCH",
            "INFO",
            "switch_start gen=$gen from=$currentEffective to=$targetMode resumeTrack=${resumeTrack?.id} resumePosMs=$resumePos"
        )

        engineSwitchJob = scope.launch {
            val switchStartedMs = System.currentTimeMillis()
            if (prevUsingRust && targetMode != PlaybackEngineMode.RUST_ENGINE) {
                rustAudioEngine.stopAsync()
            } else if (!prevUsingRust && targetMode == PlaybackEngineMode.RUST_ENGINE) {
                runCatching {
                    activePlayer.stop()
                    activePlayer.clearMediaItems()
                    standbyIfAllocated()?.stop()
                    standbyIfAllocated()?.clearMediaItems()
                }
            }

            if (!engineSwitchCoordinator.isCurrent(gen) || released) return@launch

            if (targetMode == PlaybackEngineMode.RUST_ENGINE) {
                if (!RustCoreBridge.isNativeAvailable()) {
                    fallbackToExoPlayerWithNotice(
                        gen = gen,
                        reason = "Thiết bị chưa có thư viện native Rust — đã tự chuyển về ExoPlayer.",
                        backendLabel = "ExoPlayer (Fallback — no native lib)",
                        resumeTrack = resumeTrack,
                        resumePos = resumePos,
                        wasActivelyPlaying = wasActivelyPlaying
                    )
                    return@launch
                }

                rustForcedFallbackToExo = false
                val initOk = rustAudioEngine.ensureInitializedAsync(RustAudioEngineController.INIT_TIMEOUT_MS)
                if (!engineSwitchCoordinator.isCurrent(gen) || released) return@launch

                if (!initOk) {
                    fallbackToExoPlayerWithNotice(
                        gen = gen,
                        reason = "Rust Audio Engine khởi tạo quá hạn/lỗi — đã tự chuyển về ExoPlayer.",
                        backendLabel = "ExoPlayer (Fallback — Rust timeout)",
                        resumeTrack = resumeTrack,
                        resumePos = resumePos,
                        wasActivelyPlaying = wasActivelyPlaying
                    )
                    return@launch
                }

                rustAudioEngine.setGenerationId(gen)
                rustAudioEngine.setCrossfadeSeconds(crossfadeSeconds)
                val snap = rustAudioEngine.pollSnapshot()
                val label = "Rust Engine (${snap.backendLabel})"
                engineSwitchCoordinator.completeSwitch(gen)
                _playbackState.value = _playbackState.value.copy(
                    activeEngineMode = PlaybackEngineMode.RUST_ENGINE,
                    activeEngineBackendLabel = label,
                    engineSwitchInProgress = false,
                    activeGenerationId = gen,
                    lastEngineFallbackNotice = null
                )
                syncRustMediaAdapter()
                onActiveMediaPlayerChanged?.invoke(activeMediaPlayer)
                val elapsed = (System.currentTimeMillis() - switchStartedMs).coerceAtLeast(0L)
                logger.log(
                    "ENGINE_SWITCH",
                    "INFO",
                    "switch_complete gen=$gen engine=RUST elapsed_ms=$elapsed backend=${snap.backendLabel}"
                )
                if (wasActivelyPlaying && resumeTrack != null) {
                    playTrackInternal(
                        track = resumeTrack,
                        resetStandby = true,
                        seekToMs = resumePos
                    )
                }
            } else {
                rustForcedFallbackToExo = false
                engineSwitchCoordinator.completeSwitch(gen)
                _playbackState.value = _playbackState.value.copy(
                    activeEngineMode = PlaybackEngineMode.EXOPLAYER,
                    activeEngineBackendLabel = "ExoPlayer (Media3)",
                    engineSwitchInProgress = false,
                    seekSupported = true,
                    activeGenerationId = gen,
                    lastEngineFallbackNotice = null
                )
                onActiveMediaPlayerChanged?.invoke(activeMediaPlayer)
                val elapsed = (System.currentTimeMillis() - switchStartedMs).coerceAtLeast(0L)
                logger.log(
                    "ENGINE_SWITCH",
                    "INFO",
                    "switch_complete gen=$gen engine=EXOPLAYER elapsed_ms=$elapsed"
                )
                if (wasActivelyPlaying && resumeTrack != null) {
                    playTrackInternal(
                        track = resumeTrack,
                        resetStandby = true,
                        seekToMs = resumePos
                    )
                }
            }
        }
    }

    private fun fallbackToExoPlayerWithNotice(
        gen: Long,
        reason: String,
        backendLabel: String,
        resumeTrack: Track?,
        resumePos: Long,
        wasActivelyPlaying: Boolean
    ) {
        rustForcedFallbackToExo = true
        engineSwitchCoordinator.completeSwitch(gen)
        _playbackState.value = _playbackState.value.copy(
            activeEngineMode = PlaybackEngineMode.EXOPLAYER,
            activeEngineBackendLabel = backendLabel,
            engineSwitchInProgress = false,
            seekSupported = true,
            activeGenerationId = gen,
            lastEngineFallbackNotice = reason
        )
        onActiveMediaPlayerChanged?.invoke(activeMediaPlayer)
        onEngineFallbackNotice?.invoke(reason)
        logger.log("ENGINE_SWITCH", "WARN", "fallback_to_exo gen=$gen reason=$reason")
        if (wasActivelyPlaying && resumeTrack != null) {
            playTrackInternal(
                track = resumeTrack,
                resetStandby = true,
                seekToMs = resumePos
            )
        }
    }

    private fun resolveTrackEqAndGain(track: Track?, eqState: EqState): Pair<EqState, Float> {
        val resolvedEq = if (eqState.autoEqByGenre && track != null && eqState.enabled) {
            val preset = track.genre.defaultEqPreset
            eqState.copy(preset = preset, bandGainsDb = preset.gainsDb)
        } else {
            eqState
        }
        val rawGainDb = track?.let { ReplayGainExtractor.resolvePlaybackLoudnessGainDb(it) } ?: 0f
        return resolvedEq to rawGainDb
    }

    private fun applyTrackDspSettings(
        track: Track?,
        eqState: EqState,
        targetProcessor: BiquadEqAudioProcessor? = null
    ): Float {
        val (resolvedEq, rawGainDb) = resolveTrackEqAndGain(track, eqState)
        if (targetProcessor != null) {
            targetProcessor.updateSettings(resolvedEq, rawGainDb)
        } else {
            activeEqProcessor.updateSettings(resolvedEq, rawGainDb)
            if (isStandbyPlayerInitialized()) {
                val standbyTrack = if (isCrossfading) crossfadingIncomingTrack else track
                val (standbyEq, standbyGain) = resolveTrackEqAndGain(standbyTrack, eqState)
                standbyEqProcessor.updateSettings(standbyEq, standbyGain)
            }
            if (rustAudioEngine.isInitialized()) {
                rustAudioEngine.updateSlotReplayGain(rustAudioEngine.activeSlot(), rawGainDb, resolvedEq)
            }
        }
        val effectiveGain = if (eqState.loudnessNormalization) rawGainDb else 0f
        if ((targetProcessor == null || targetProcessor === activeEqProcessor) &&
            _playbackState.value.effectiveReplayGainDb != effectiveGain
        ) {
            _playbackState.value = _playbackState.value.copy(effectiveReplayGainDb = effectiveGain)
        }
        return effectiveGain
    }

    fun restoreLastPlaybackCheckpointIfNeeded() {
        if (!checkpointRestoreStarted.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            val prefs = settingsDataStore.preferencesFlow.first()
            val lastId = prefs.lastTrackId ?: return@launch
            val track = trackDao.getTrackById(lastId)?.toDomain() ?: return@launch
            val allTracks = trackDao.getAllTracksOnce().map { it.toDomain() }
            val queue = if (allTracks.isNotEmpty()) allTracks else listOf(track)
            val idx = queue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
            withContext(Dispatchers.Main) {
                if (_playbackState.value.currentTrack != null) return@withContext
                _playbackProgress.value = _playbackProgress.value.copy(
                    positionMs = prefs.lastPositionMs,
                    durationMs = track.durationMs
                )
                _playbackState.value = _playbackState.value.copy(
                    currentTrack = track,
                    queue = queue,
                    currentIndex = idx,
                    positionMs = prefs.lastPositionMs,
                    durationMs = track.durationMs
                )
            }
        }
    }

    fun playQueue(tracks: List<Track>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        userPaused = false
        audioFocusSuppressed = false
        consecutiveTrackFailures = 0
        val safeIdx = startIndex.coerceIn(0, tracks.lastIndex)
        val outgoing = _playbackState.value.currentTrack
        if (outgoing != null && outgoing.id != tracks[safeIdx].id) {
            recordOutgoingTrackOutcome(forceCompleted = false)
        }
        _playbackState.value = _playbackState.value.copy(
            queue = tracks,
            currentIndex = safeIdx,
            errorMessage = null
        )
        playTrackInternal(tracks[safeIdx], resetStandby = true)
    }

    fun playSingleTrack(track: Track) {
        userPaused = false
        audioFocusSuppressed = false
        consecutiveTrackFailures = 0
        val currentQueue = _playbackState.value.queue
        val existingIdx = currentQueue.indexOfFirst { it.id == track.id }
        if (existingIdx >= 0) {
            playQueue(currentQueue, existingIdx)
        } else {
            playQueue(listOf(track) + currentQueue, 0)
        }
    }

    fun addToQueueNext(track: Track) {
        val state = _playbackState.value
        val mutable = state.queue.toMutableList()
        val insertPos = (state.currentIndex + 1).coerceIn(0, mutable.size)
        mutable.add(insertPos, track)
        _playbackState.value = state.copy(queue = mutable)
    }

    /**
     * Smoothly appends Up Next recommendations to the active queue without interrupting current playback.
     * Returns the count of newly added tracks.
     */
    fun appendTracksToQueue(
        tracks: List<Track>,
        expectedCurrentTrackId: String? = null
    ): Int {
        if (tracks.isEmpty()) return 0
        val state = _playbackState.value
        if (expectedCurrentTrackId != null && state.currentTrack?.id != expectedCurrentTrackId) {
            return 0
        }
        val existingIds = state.queue.map { it.id }.toMutableSet()
        val existingSigs = state.queue.map {
            "${it.title.trim().lowercase()}|${it.artist.trim().lowercase()}"
        }.toMutableSet()
        val toAppend = tracks.filter { candidate ->
            val sig = "${candidate.title.trim().lowercase()}|${candidate.artist.trim().lowercase()}"
            existingIds.add(candidate.id) && existingSigs.add(sig)
        }
        if (toAppend.isEmpty()) return 0
        _playbackState.value = state.copy(queue = state.queue + toAppend)
        return toAppend.size
    }

    private fun recordOutgoingTrackOutcome(forceCompleted: Boolean) {
        val track = _playbackState.value.currentTrack ?: return
        if (sessionTrackedId == track.id && sessionOutcomeRecorded) return
        val posMs = _playbackProgress.value.positionMs.coerceAtLeast(activePlayer.currentPosition.coerceAtLeast(0L))
        val durMs = (_playbackProgress.value.durationMs.takeIf { it > 0L } ?: track.durationMs).coerceAtLeast(0L)
        val completed = forceCompleted || (durMs > 0L && posMs >= (durMs * 0.70f))
        val skippedEarly = !completed &&
            posMs >= 2_000L &&
            posMs < 30_000L &&
            (durMs <= 0L || posMs < (durMs * 0.30f))
        if (!completed && !skippedEarly) return
        sessionTrackedId = track.id
        sessionOutcomeRecorded = true
        val store = behaviorStore ?: return
        ioScope.launch {
            store.recordTrackOutcome(track = track, completed = completed, skippedEarly = skippedEarly)
        }
    }

    fun clearErrorMessage() {
        _playbackState.value = _playbackState.value.copy(errorMessage = null)
    }

    fun cancelActivePlaybackLoad() {
        userPaused = true
        activePlaybackRequestId = playbackRequestCounter.incrementAndGet()
        activePlayJob?.cancel()
        activePlayJob = null
        bufferingWatchdogJob?.cancel()
        bufferingWatchdogJob = null
        networkRecoveryJob?.cancel()
        networkRecoveryJob = null
        cacheYouTubeJob?.cancel()
        cacheYouTubeJob = null
        crossfadeJob?.cancel()
        crossfadeJob = null
        autoQueueJob?.cancel()
        autoQueueJob = null
        replayGainJob?.cancel()
        replayGainJob = null
        isCrossfading = false
        crossfadingIncomingTrack = null
        rustCrossfadeIncomingTrack = null
        rustCrossfadeTargetIndex = null
        currentActiveResolvedMedia = null
        activeLoadAttempt = 0
        runCatching {
            activePlayer.stop()
            activePlayer.clearMediaItems()
        }
        rustAudioEngine.stop()
        _playbackState.value = _playbackState.value.copy(
            isBuffering = false,
            isPlaying = false,
            crossfadeActive = false,
            errorMessage = null
        )
        syncRustMediaAdapter()
        syncPowerLocks("cancel_load")
        logger.log("PLAYER", "INFO", "Đã hủy tải luồng phát theo yêu cầu người dùng")
    }

    fun togglePlayPause() {
        val state = _playbackState.value
        if (state.isBuffering && activePlayJob?.isActive == true) {
            cancelActivePlaybackLoad()
            return
        }
        if (isUsingRustEngine()) {
            val snap = rustAudioEngine.pollSnapshot()
            val rustActive = state.isPlaying ||
                snap.engineState == RustEngineSnapshot.STATE_PLAYING ||
                isCrossfading ||
                (!userPaused && rustAudioEngine.isAsyncOpenPending())
            if (rustActive) {
                userPaused = true
                bufferingWatchdogJob?.cancel()
                networkRecoveryJob?.cancel()
                crossfadeJob?.cancel()
                crossfadeJob = null
                isCrossfading = false
                rustAudioEngine.pause()
                _playbackState.value = _playbackState.value.copy(
                    isPlaying = false,
                    isBuffering = false,
                    crossfadeActive = false,
                    lifecycleState = PlaybackLifecycleState.PAUSED
                )
                syncRustMediaAdapter()
                syncPowerLocks("rust_user_pause")
                return
            }
            userPaused = false
            audioFocusSuppressed = false
            consecutiveTrackFailures = 0
            val currentMedia = currentActiveResolvedMedia
            val expiredYouTubeStream = state.currentTrack?.source == MusicSource.YOUTUBE_MUSIC &&
                currentMedia != null &&
                PlaybackDiagnostics.isStreamUrlExpiredOrNearExpiry(currentMedia.expiresAtEpochMs)
            val asyncPending = rustAudioEngine.isAsyncOpenPending()
            val needsReload = !asyncPending && (
                rustAudioEngine.activeSlotMedia() == null ||
                    snap.engineState == RustEngineSnapshot.STATE_IDLE ||
                    snap.engineState == RustEngineSnapshot.STATE_ERROR ||
                    expiredYouTubeStream
                )
            if (needsReload) {
                val targetTrack = state.currentTrack
                    ?: state.queue.getOrNull(state.currentIndex.coerceIn(0, (state.queue.size - 1).coerceAtLeast(0)))
                    ?: return
                playTrackInternal(
                    track = targetTrack,
                    resetStandby = true,
                    seekToMs = _playbackProgress.value.positionMs.takeIf { it > 0L } ?: state.positionMs,
                    attempt = 0,
                    forceYouTubeRefresh = expiredYouTubeStream
                )
                return
            }
            if (snap.engineState == RustEngineSnapshot.STATE_ENDED) {
                rustAudioEngine.requestSeek(0L)
            }
            if (!_playbackState.value.sleepFadeOutActive) {
                rustAudioEngine.setVolume(1f)
            }
            onEnsureMediaSessionConnected?.invoke()
            rustAudioEngine.play()
            val stillBuffering = asyncPending || snap.engineState == RustEngineSnapshot.STATE_BUFFERING
            _playbackState.value = _playbackState.value.copy(
                isPlaying = true,
                isBuffering = stillBuffering,
                lifecycleState = if (stillBuffering) PlaybackLifecycleState.BUFFERING else PlaybackLifecycleState.PLAYING
            )
            syncRustMediaAdapter()
            syncPowerLocks("rust_user_resume")
            return
        }

        val p = activePlayer
        if (p.isPlaying || isCrossfading || (!userPaused && p.playWhenReady && state.isBuffering)) {
            userPaused = true
            bufferingWatchdogJob?.cancel()
            networkRecoveryJob?.cancel()
            if (isCrossfading) {
                crossfadeJob?.cancel()
                crossfadeJob = null
                abortCrossfadeCleanly(p, standbyIfAllocated(), "user_pause")
            }
            p.pause()
            _playbackState.value = _playbackState.value.copy(
                isPlaying = false,
                isBuffering = false,
                crossfadeActive = false
            )
            syncPowerLocks("user_pause")
            return
        }
        userPaused = false
        audioFocusSuppressed =
            p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS ||
            p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT
        consecutiveTrackFailures = 0
        val currentMedia = currentActiveResolvedMedia
        val expiredYouTubeStream = state.currentTrack?.source == MusicSource.YOUTUBE_MUSIC &&
            currentMedia != null &&
            PlaybackDiagnostics.isStreamUrlExpiredOrNearExpiry(currentMedia.expiresAtEpochMs)
        val needsReload = p.mediaItemCount == 0 ||
            p.playbackState == Player.STATE_IDLE ||
            p.playerError != null ||
            expiredYouTubeStream
        if (needsReload) {
            val targetTrack = state.currentTrack
                ?: state.queue.getOrNull(state.currentIndex.coerceIn(0, (state.queue.size - 1).coerceAtLeast(0)))
                ?: return
            playTrackInternal(
                track = targetTrack,
                resetStandby = true,
                seekToMs = _playbackProgress.value.positionMs.takeIf { it > 0L } ?: state.positionMs,
                attempt = 0,
                forceYouTubeRefresh = expiredYouTubeStream
            )
            return
        }
        if (p.playbackState == Player.STATE_ENDED) {
            p.seekTo(0L)
        }
        if (!_playbackState.value.sleepFadeOutActive) {
            p.volume = 1f
        }
        onEnsureMediaSessionConnected?.invoke()
        p.play()
        syncPowerLocks("user_resume")
    }

    /**
     * Cleanly pauses any active, buffering, resolving, or crossfading local playback while
     * preserving the current track, queue, and playback position (e.g. Cast handoff).
     */
    fun pausePlayback() {
        userPaused = true
        activePlaybackRequestId = playbackRequestCounter.incrementAndGet()
        activePlayJob?.cancel()
        activePlayJob = null
        bufferingWatchdogJob?.cancel()
        bufferingWatchdogJob = null
        networkRecoveryJob?.cancel()
        networkRecoveryJob = null
        if (isCrossfading) {
            crossfadeJob?.cancel()
            crossfadeJob = null
            if (!isUsingRustEngine()) {
                abortCrossfadeCleanly(activePlayer, standbyIfAllocated(), "external_pause")
            } else {
                isCrossfading = false
            }
        }
        if (isUsingRustEngine()) {
            rustAudioEngine.pause()
        } else {
            activePlayer.pause()
        }
        _playbackState.value = _playbackState.value.copy(
            isPlaying = false,
            isBuffering = false,
            crossfadeActive = false
        )
        syncRustMediaAdapter()
        syncPowerLocks("external_pause")
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        if (isUsingRustEngine()) {
            if (!_playbackState.value.seekSupported) {
                val preserved = _playbackProgress.value.positionMs.coerceAtLeast(0L)
                logger.log(
                    "RUST_SEEK",
                    "WARN",
                    "Seek ignored on non-seekable stream (requested_ms=$clamped preserved_ms=$preserved)"
                )
                return
            }
            lastSeekRequestedAtMs = System.currentTimeMillis()
            when (val res = rustAudioEngine.requestSeek(clamped)) {
                is RustSeekResult.Accepted -> {
                    _playbackProgress.value = _playbackProgress.value.copy(positionMs = res.targetMs)
                    _playbackState.value = _playbackState.value.copy(positionMs = res.targetMs)
                    syncRustMediaAdapter()
                }
                is RustSeekResult.RejectedNonSeekable -> {
                    val safe = res.preservedMs.coerceAtLeast(0L)
                    _playbackProgress.value = _playbackProgress.value.copy(positionMs = safe)
                    _playbackState.value = _playbackState.value.copy(
                        positionMs = safe,
                        seekSupported = false
                    )
                    syncRustMediaAdapter()
                }
                is RustSeekResult.Failed -> {
                    val safe = res.preservedMs.coerceAtLeast(0L)
                    _playbackProgress.value = _playbackProgress.value.copy(positionMs = safe)
                    _playbackState.value = _playbackState.value.copy(positionMs = safe)
                    syncRustMediaAdapter()
                }
            }
            return
        }
        activePlayer.seekTo(clamped)
        _playbackProgress.value = _playbackProgress.value.copy(positionMs = clamped)
        _playbackState.value = _playbackState.value.copy(positionMs = clamped)
        syncRustMediaAdapter()
    }

    fun skipToNext() {
        val state = _playbackState.value
        if (state.queue.isEmpty()) return
        userPaused = false
        audioFocusSuppressed = false
        consecutiveTrackFailures = 0
        recordOutgoingTrackOutcome(forceCompleted = false)
        val allowWrapToStart = !(state.repeatMode == RepeatMode.OFF && isContinuousRadioActive?.invoke() == true && autoPlayNext)
        val nextIdx = computeNextIndex(state, manualSkip = allowWrapToStart)
        if (nextIdx != null) {
            _playbackState.value = state.copy(currentIndex = nextIdx)
            playTrackInternal(state.queue[nextIdx], resetStandby = true)
        } else if (autoPlayNext && state.currentTrack != null) {
            launchAutoExpandAndPlayNext(
                currentTrack = state.currentTrack,
                queueSnapshot = state.queue,
                stopIfEmpty = false
            )
        }
    }

    private fun launchAutoExpandAndPlayNext(
        currentTrack: Track,
        queueSnapshot: List<Track>,
        stopIfEmpty: Boolean
    ) {
        autoQueueJob?.cancel()
        autoQueueJob = scope.launch(Dispatchers.IO) {
            val excludeIds = queueSnapshot.map { it.id }.toSet()
            val customSuggestions = runCatching {
                onAutoExpandQueue?.invoke(currentTrack, excludeIds)
            }.getOrNull().orEmpty()

            val suggestions = if (customSuggestions.isNotEmpty()) {
                customSuggestions
            } else {
                val (fallbackTracks, fallbackSource) = playlistManager.suggestLocalThenTelegramFallback(
                    currentTrack = currentTrack,
                    alreadyQueuedIds = excludeIds
                )
                if (fallbackTracks.isNotEmpty()) {
                    logger.log(
                        "UP_NEXT_FALLBACK",
                        "INFO",
                        "Hết hàng đợi — tự động phát tiếp từ thư viện ${fallbackSource?.labelVi ?: "nội bộ"} (${fallbackTracks.size} bài, nguồn dự phòng)"
                    )
                }
                fallbackTracks
            }

            withContext(Dispatchers.Main) {
                if (suggestions.isNotEmpty()) {
                    val latestState = _playbackState.value
                    val insertStartIndex = latestState.queue.size
                    val appendedCount = appendTracksToQueue(suggestions)
                    if (appendedCount > 0) {
                        val updatedQueue = _playbackState.value.queue
                        val newIdx = insertStartIndex.coerceAtMost(updatedQueue.lastIndex)
                        _playbackState.value = _playbackState.value.copy(currentIndex = newIdx)
                        playTrackInternal(updatedQueue[newIdx], resetStandby = true)
                        return@withContext
                    }
                }
                if (stopIfEmpty) {
                    stopPlayback()
                }
            }
        }
    }

    internal suspend fun awaitAutoQueueJobForTest() {
        autoQueueJob?.join()
    }

    fun skipToPrevious() {
        val state = _playbackState.value
        val curPos = if (isUsingRustEngine()) {
            _playbackProgress.value.positionMs
        } else {
            activePlayer.currentPosition
        }
        if (curPos > 3500L) {
            seekTo(0L)
            return
        }
        if (state.queue.isEmpty()) return
        userPaused = false
        audioFocusSuppressed = false
        consecutiveTrackFailures = 0
        recordOutgoingTrackOutcome(forceCompleted = false)
        val prevIdx = if (state.currentIndex > 0) state.currentIndex - 1 else state.queue.lastIndex
        _playbackState.value = state.copy(currentIndex = prevIdx)
        playTrackInternal(state.queue[prevIdx], resetStandby = true)
    }

    fun toggleShuffle() {
        setShuffleEnabled(!_playbackState.value.shuffleEnabled)
    }

    fun setShuffleEnabled(enabled: Boolean) {
        if (_playbackState.value.shuffleEnabled == enabled) return
        _playbackState.value = _playbackState.value.copy(shuffleEnabled = enabled)
        scope.launch {
            settingsDataStore.setRepeatAndShuffle(_playbackState.value.repeatMode, enabled)
        }
    }

    fun cycleRepeatMode() {
        val next = when (_playbackState.value.repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        setRepeatMode(next)
    }

    fun setRepeatMode(mode: RepeatMode) {
        if (_playbackState.value.repeatMode == mode) return
        _playbackState.value = _playbackState.value.copy(repeatMode = mode)
        scope.launch {
            settingsDataStore.setRepeatAndShuffle(mode, _playbackState.value.shuffleEnabled)
        }
    }

    fun setSleepTimer(minutes: Int) = setSleepTimerMinutes(minutes)

    fun setSleepTimerMinutes(minutes: Int) {
        sleepTimerJob?.cancel()
        if (minutes <= 0) {
            cancelSleepTimer()
            return
        }
        var remaining = minutes * 60_000L
        if (!sleepFadeOutEnabled || remaining > SLEEP_FADEOUT_DURATION_MS) {
            activePlayer.volume = 1f
        }
        _playbackProgress.value = _playbackProgress.value.copy(sleepTimerRemainingMs = remaining)
        _playbackState.value = _playbackState.value.copy(
            sleepTimerMode = SleepTimerMode.AFTER_MINUTES,
            sleepTimerRemainingMs = remaining,
            sleepTimerRemainingTracks = 0,
            sleepFadeOutActive = false
        )
        logger.log("SLEEP_TIMER", "INFO", "Hẹn giờ tắt nhạc sau $minutes phút (giảm dần âm lượng: $sleepFadeOutEnabled)")
        sleepTimerJob = scope.launch {
            while (remaining > 0L) {
                val stepMs = if (sleepFadeOutEnabled && remaining <= SLEEP_FADEOUT_DURATION_MS) 250L else 1000L
                delay(stepMs)
                remaining = (remaining - stepMs).coerceAtLeast(0L)
                val fadingNow = sleepFadeOutEnabled && remaining in 1L..SLEEP_FADEOUT_DURATION_MS
                    if (fadingNow && !isCrossfading) {
                        val norm = (remaining.toFloat() / SLEEP_FADEOUT_DURATION_MS.toFloat()).coerceIn(0f, 1f)
                        val vol = (norm * norm).coerceIn(0.02f, 1f)
                        if (isUsingRustEngine()) rustAudioEngine.setVolume(vol) else activePlayer.volume = vol
                    }
                    _playbackProgress.value = _playbackProgress.value.copy(sleepTimerRemainingMs = remaining)
                    if (_playbackState.value.sleepFadeOutActive != fadingNow) {
                        _playbackState.value = _playbackState.value.copy(
                            sleepTimerRemainingMs = remaining,
                            sleepFadeOutActive = fadingNow
                        )
                    }
                }
                triggerSleepTimerPause("Hẹn giờ tắt nhạc ($minutes phút) đã kích hoạt")
            }
        }

    fun setSleepTimerEndOfTrack() {
        sleepTimerJob?.cancel()
        if (isUsingRustEngine()) rustAudioEngine.setVolume(1f) else activePlayer.volume = 1f
        _playbackProgress.value = _playbackProgress.value.copy(sleepTimerRemainingMs = 0L)
        _playbackState.value = _playbackState.value.copy(
            sleepTimerMode = SleepTimerMode.END_OF_CURRENT_TRACK,
            sleepTimerRemainingMs = 0L,
            sleepTimerRemainingTracks = 1,
            sleepFadeOutActive = false
        )
        logger.log("SLEEP_TIMER", "INFO", "Hẹn giờ tắt nhạc sau bài hát hiện tại")
    }

    fun setSleepTimerAfterTracks(trackCount: Int) {
        sleepTimerJob?.cancel()
        if (trackCount <= 0) {
            cancelSleepTimer()
            return
        }
        if (isUsingRustEngine()) rustAudioEngine.setVolume(1f) else activePlayer.volume = 1f
        _playbackProgress.value = _playbackProgress.value.copy(sleepTimerRemainingMs = 0L)
        _playbackState.value = _playbackState.value.copy(
            sleepTimerMode = SleepTimerMode.AFTER_N_TRACKS,
            sleepTimerRemainingMs = 0L,
            sleepTimerRemainingTracks = trackCount,
            sleepFadeOutActive = false
        )
        logger.log("SLEEP_TIMER", "INFO", "Hẹn giờ tắt nhạc sau $trackCount bài tiếp theo")
    }

    fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        activePlayer.volume = 1f
        standbyIfAllocated()?.volume = 1f
        rustAudioEngine.setVolume(1f)
        _playbackProgress.value = _playbackProgress.value.copy(sleepTimerRemainingMs = 0L)
        _playbackState.value = _playbackState.value.copy(
            sleepTimerMode = SleepTimerMode.OFF,
            sleepTimerRemainingMs = 0L,
            sleepTimerRemainingTracks = 0,
            sleepFadeOutActive = false
        )
    }

    private fun triggerSleepTimerPause(logMessage: String) {
        userPaused = true
        bufferingWatchdogJob?.cancel()
        networkRecoveryJob?.cancel()
        activePlayer.pause()
        standbyIfAllocated()?.pause()
        activePlayer.volume = 1f
        standbyIfAllocated()?.volume = 1f
        rustAudioEngine.pause()
        rustAudioEngine.setVolume(1f)
        _playbackProgress.value = _playbackProgress.value.copy(sleepTimerRemainingMs = 0L)
        _playbackState.value = _playbackState.value.copy(
            isPlaying = false,
            isBuffering = false,
            sleepTimerMode = SleepTimerMode.OFF,
            sleepTimerRemainingMs = 0L,
            sleepTimerRemainingTracks = 0,
            sleepFadeOutActive = false
        )
        syncRustMediaAdapter()
        syncPowerLocks("sleep_timer")
        logger.log("PLAYER", "INFO", logMessage)
    }

    fun refreshTrackMetadata(updatedTrack: Track) {
        val state = _playbackState.value
        val updatedQueue = state.queue.map { if (it.id == updatedTrack.id) updatedTrack else it }
        val updatedCurrent = if (state.currentTrack?.id == updatedTrack.id) updatedTrack else state.currentTrack
        _playbackState.value = state.copy(
            currentTrack = updatedCurrent,
            queue = updatedQueue
        )
    }

    /**
     * Evaluates whether a track-based sleep timer should stop playback instead of advancing.
     * Returns true if playback was paused by the sleep timer.
     */
    internal fun consumeTrackSleepTimerOnEnd(): Boolean {
        val state = _playbackState.value
        return when (state.sleepTimerMode) {
            SleepTimerMode.END_OF_CURRENT_TRACK -> {
                triggerSleepTimerPause("Đã dừng phát sau khi kết thúc bài hát hiện tại")
                true
            }
            SleepTimerMode.AFTER_N_TRACKS -> {
                val left = state.sleepTimerRemainingTracks - 1
                if (left <= 0) {
                    triggerSleepTimerPause("Đã dừng phát sau khi hoàn tất số bài đã hẹn")
                    true
                } else {
                    _playbackState.value = state.copy(sleepTimerRemainingTracks = left)
                    false
                }
            }
            else -> false
        }
    }

    fun applyEqImmediate(eqState: EqState) {
        latestEqState = eqState
        applyTrackDspSettings(_playbackState.value.currentTrack, eqState)
    }

    private fun failPlayback(message: String) {
        activePlaybackRequestId = playbackRequestCounter.incrementAndGet()
        activePlayJob?.cancel()
        activePlayJob = null
        bufferingWatchdogJob?.cancel()
        bufferingWatchdogJob = null
        networkRecoveryJob?.cancel()
        networkRecoveryJob = null
        cacheYouTubeJob?.cancel()
        cacheYouTubeJob = null
        isCrossfading = false
        crossfadingIncomingTrack = null
        currentActiveResolvedMedia = null
        activeLoadAttempt = 0
        runCatching {
            activePlayer.stop()
            activePlayer.clearMediaItems()
        }
        _playbackState.value = _playbackState.value.copy(
            isBuffering = false,
            isPlaying = false,
            crossfadeActive = false,
            errorMessage = message
        )
        syncPowerLocks("fail_playback")
    }

    private fun playTrackInternal(
        track: Track,
        resetStandby: Boolean,
        seekToMs: Long = 0L,
        attempt: Int = 0,
        forceYouTubeRefresh: Boolean = false,
        preserveErrorMessage: Boolean = false,
        explicitCandidateOverride: YouTubeAudioCandidate? = null
    ) {
        if (attempt == 0 && explicitCandidateOverride == null) {
            triedCandidateUrisForTrack.clear()
        }
        val requestId = playbackRequestCounter.incrementAndGet()
        activePlaybackRequestId = requestId
        activePlayJob?.cancel()
        bufferingWatchdogJob?.cancel()
        networkRecoveryJob?.cancel()
        cacheYouTubeJob?.cancel()
        crossfadeJob?.cancel()
        autoQueueJob?.cancel()
        replayGainJob?.cancel()
        isCrossfading = false
        crossfadingIncomingTrack = null
        val preservedFallbackCandidates = currentActiveResolvedMedia?.fallbackCandidates.orEmpty()
        currentActiveResolvedMedia = null
        activeLoadAttempt = attempt
        sessionTrackedId = track.id
        sessionOutcomeRecorded = false
        lastResolveStartedAtMs = System.currentTimeMillis()
        bufferingStartedAtMs = lastResolveStartedAtMs
        if (resetStandby) {
            standbyIfAllocated()?.let { standby ->
                standby.stop()
                standby.clearMediaItems()
            }
        }
        runCatching {
            activePlayer.stop()
            activePlayer.clearMediaItems()
        }
        val initialDur = track.durationMs.coerceAtLeast(0L)
        _playbackProgress.value = _playbackProgress.value.copy(
            positionMs = seekToMs.coerceAtLeast(0L),
            durationMs = initialDur
        )
        _playbackState.value = _playbackState.value.copy(
            currentTrack = track,
            isBuffering = true,
            isPlaying = !userPaused,
            positionMs = seekToMs.coerceAtLeast(0L),
            durationMs = initialDur,
            errorMessage = if (preserveErrorMessage) _playbackState.value.errorMessage else null,
            crossfadeActive = false,
            sleepFadeOutActive = false,
            lifecycleState = PlaybackLifecycleState.LOADING,
            seekSupported = true
        )
        syncPowerLocks("load_track_${track.id}_attempt_$attempt")
        onEnsureMediaSessionConnected?.invoke()

        activePlayJob = scope.launch {
            val prefs = settingsDataStore.preferencesFlow.first()
            applyTrackDspSettings(track, prefs.eqState)
            launchReplayGainProbeIfNeeded(track)

            if (userPaused || audioFocusSuppressed || requestId != activePlaybackRequestId) {
                syncPowerLocks("aborted_before_resolve")
                return@launch
            }

            val resolvedResult = if (explicitCandidateOverride != null) {
                val updatedTrack = track.copy(
                    format = explicitCandidateOverride.format,
                    bitrateKbps = explicitCandidateOverride.bitrateKbps,
                    sampleRateHz = explicitCandidateOverride.sampleRateHz,
                    fileName = "${track.title}.${explicitCandidateOverride.format.extension}"
                )
                val mime = resolveMimeTypeForTrack(updatedTrack, explicitCandidateOverride.mimeType)
                Result.success(
                    ResolvedPlayableMedia(
                        uri = explicitCandidateOverride.streamUrl,
                        updatedTrack = updatedTrack,
                        mimeType = mime,
                        fallbackCandidates = preservedFallbackCandidates
                            .filterNot { it.streamUrl == explicitCandidateOverride.streamUrl },
                        expiresAtEpochMs = explicitCandidateOverride.expiresAtEpochMs
                    )
                )
            } else {
                try {
                    withTimeout(resolveTimeoutMs) {
                        resolvePlayableMedia(
                            track = track,
                            isExternalRequest = false,
                            forceRefresh = forceYouTubeRefresh
                        )
                    }
                } catch (timeout: TimeoutCancellationException) {
                    Result.failure(
                        RetryableYouTubeExtractionException(
                            kind = PlaybackErrorKind.TIMEOUT,
                            message = "Hết thời gian tải '${track.title}' (quá ${resolveTimeoutMs}ms)",
                            cause = timeout
                        )
                    )
                }
            }

            if (requestId != activePlaybackRequestId || userPaused || audioFocusSuppressed) {
                syncPowerLocks("aborted_after_resolve")
                return@launch
            }

            val resolvedMedia = resolvedResult.getOrElse { err ->
                handleRecoverableTrackError(
                    track = track,
                    throwable = err,
                    resumePositionMs = seekToMs,
                    attempt = attempt,
                    requestId = requestId
                )
                return@launch
            }

            prepareResolvedMediaOnActivePlayer(
                resolvedMedia = resolvedMedia,
                originalTrack = track,
                seekToMs = seekToMs,
                attempt = attempt,
                requestId = requestId
            )
        }
    }

    private fun prepareResolvedMediaOnActivePlayer(
        resolvedMedia: ResolvedPlayableMedia,
        originalTrack: Track,
        seekToMs: Long,
        attempt: Int,
        requestId: Long
    ) {
        if (requestId != activePlaybackRequestId || userPaused || audioFocusSuppressed) return
        val resolvedTrack = resolvedMedia.updatedTrack
        currentActiveResolvedMedia = resolvedMedia
        triedCandidateUrisForTrack.add(resolvedMedia.uri)

        if (resolvedTrack != originalTrack) {
            val updatedQueue = _playbackState.value.queue.map { q ->
                if (q.id == resolvedTrack.id) resolvedTrack else q
            }
            _playbackState.value = _playbackState.value.copy(
                currentTrack = resolvedTrack,
                queue = updatedQueue,
                durationMs = resolvedTrack.durationMs.takeIf { it > 0 } ?: _playbackState.value.durationMs
            )
        }

        lastResolveDurationMs = if (lastResolveStartedAtMs > 0L) {
            (System.currentTimeMillis() - lastResolveStartedAtMs).coerceAtLeast(0L)
        } else {
            0L
        }

        if (isUsingRustEngine()) {
            rustEndedHandledForSlotRequest = false
            rustCrossfadeIncomingTrack = null
            rustCrossfadeTargetIndex = null
            runCatching {
                activePlayer.stop()
                activePlayer.clearMediaItems()
                standbyIfAllocated()?.stop()
                standbyIfAllocated()?.clearMediaItems()
            }
            onEnsureMediaSessionConnected?.invoke()
            bufferingStartedAtMs = System.currentTimeMillis()
            val eqState = activeEqProcessorSnapshot()
            val rgDb = ReplayGainExtractor.resolvePlaybackLoudnessGainDb(resolvedTrack)
            val gen = engineSwitchCoordinator.currentGenerationId
            val isLocalUri = resolvedMedia.uri.startsWith("file://") ||
                resolvedMedia.uri.startsWith("/") ||
                resolvedMedia.uri.startsWith("content://")
            _playbackState.value = _playbackState.value.copy(
                isPlaying = !userPaused,
                isBuffering = true,
                lifecycleState = PlaybackLifecycleState.LOADING,
                seekSupported = isLocalUri,
                activeGenerationId = gen
            )
            rustAudioEngine.setVolume(1f)
            rustAudioEngine.setCrossfadeSeconds(crossfadeSeconds)
            val started = rustAudioEngine.loadActiveTrack(
                track = resolvedTrack,
                uri = resolvedMedia.uri,
                mimeType = resolvedMedia.mimeType,
                seekToMs = seekToMs,
                replayGainDb = rgDb,
                eqState = eqState,
                generationId = gen
            )
            if (started) {
                rustAudioEngine.play()
                onActiveMediaPlayerChanged?.invoke(activeMediaPlayer)
                syncRustMediaAdapter()
                startBufferingWatchdogIfNeeded(resolvedTrack, seekToMs, attempt, requestId)
                syncPowerLocks("rust_preparing_${resolvedTrack.id}")
                scope.launch(Dispatchers.IO) {
                    trackDao.markPlayed(resolvedTrack.id, System.currentTimeMillis())
                }
                PlaybackDiagnostics.logPlaybackEvent(
                    logger = logger,
                    category = PlaybackFailureCategory.EXOPLAYER_MEDIA3,
                    level = "INFO",
                    trackId = resolvedTrack.id,
                    source = resolvedTrack.source,
                    format = resolvedTrack.format,
                    retryCount = attempt,
                    redactedTarget = PlaybackDiagnostics.redactStreamUrlForLogs(
                        resolvedMedia.uri,
                        resolvedMedia.expiresAtEpochMs
                    ),
                    detail = "Prepared Rust Audio Engine gen=$gen resolve_ms=$lastResolveDurationMs (${rustAudioEngine.snapshot.value.backendLabel}) for '${resolvedTrack.title}'"
                )
                return
            } else {
                val notice = "Rust Audio Engine không thể mở luồng — đã tự chuyển sang ExoPlayer."
                rustForcedFallbackToExo = true
                _playbackState.value = _playbackState.value.copy(
                    activeEngineMode = PlaybackEngineMode.EXOPLAYER,
                    activeEngineBackendLabel = "ExoPlayer (Fallback — Rust open failed)",
                    seekSupported = true,
                    lastEngineFallbackNotice = notice
                )
                onEngineFallbackNotice?.invoke(notice)
                PlaybackDiagnostics.logPlaybackEvent(
                    logger = logger,
                    category = PlaybackFailureCategory.EXOPLAYER_MEDIA3,
                    level = "WARN",
                    trackId = resolvedTrack.id,
                    source = resolvedTrack.source,
                    format = resolvedTrack.format,
                    detail = "Rust Audio Engine open failed; transparently falling back to ExoPlayer"
                )
            }
        }

        val item = buildMediaItem(resolvedTrack, resolvedMedia.uri, resolvedMedia.mimeType)
        onEnsureMediaSessionConnected?.invoke()
        bufferingStartedAtMs = System.currentTimeMillis()
        activePlayer.setAudioAttributes(mediaAudioAttributes, true)
        activePlayer.volume = 1f
        activePlayer.setMediaItem(item)
        if (seekToMs > 0L) activePlayer.seekTo(seekToMs)
        activePlayer.prepare()
        activePlayer.play()
        startBufferingWatchdogIfNeeded(resolvedTrack, seekToMs, attempt, requestId)
        syncPowerLocks("preparing_${resolvedTrack.id}")

        scope.launch(Dispatchers.IO) {
            trackDao.markPlayed(resolvedTrack.id, System.currentTimeMillis())
        }
        PlaybackDiagnostics.logPlaybackEvent(
            logger = logger,
            category = PlaybackFailureCategory.EXOPLAYER_MEDIA3,
            level = "INFO",
            trackId = resolvedTrack.id,
            source = resolvedTrack.source,
            format = resolvedTrack.format,
            retryCount = attempt,
            redactedTarget = PlaybackDiagnostics.redactStreamUrlForLogs(resolvedMedia.uri, resolvedMedia.expiresAtEpochMs),
            detail = "Prepared active ExoPlayer item for '${resolvedTrack.title}'"
        )
    }

    private fun activeEqProcessorSnapshot(): EqState = latestEqState

    private fun syncRustMediaAdapter() {
        val adapter = rustPlayerAdapter ?: return
        val st = _playbackState.value
        val prog = _playbackProgress.value
        adapter.updateFromController(
            state = st,
            positionMs = prog.positionMs,
            durationMs = prog.durationMs,
            playWhenReady = !userPaused && !audioFocusSuppressed && (st.isPlaying || st.isBuffering)
        )
    }

    private suspend fun handleRecoverableTrackError(
        track: Track,
        throwable: Throwable,
        resumePositionMs: Long,
        attempt: Int,
        requestId: Long
    ) {
        if (requestId != activePlaybackRequestId || userPaused || audioFocusSuppressed || released) return
        val playbackException = throwable as? PlaybackException
        val classified = PlaybackDiagnostics.classifyPlaybackError(
            throwable = throwable,
            playbackException = playbackException,
            isNetworkConnected = isNetworkConnectedNow(),
            source = track.source
        )
        PlaybackDiagnostics.logPlaybackEvent(
            logger = logger,
            category = classified.category,
            level = if (classified.kind.isRetryable) "WARN" else "ERROR",
            trackId = track.id,
            source = track.source,
            format = track.format,
            httpCode = classified.httpStatusCode,
            retryCount = attempt,
            detail = "Playback recovery evaluated kind=${classified.kind} detail=${classified.technicalDetail}"
        )

        if (!classified.kind.isRetryable || !isRetryableTrack(track)) {
            advanceAfterUnrecoverableTrackFailure(track, classified.userMessageVi, requestId)
            return
        }

        // 1. Offline / connectivity dropped: suspend cleanly until network returns or timeout
        if (!isNetworkConnectedNow()) {
            awaitNetworkRestoreAndResume(
                track = track,
                resumePositionMs = resumePositionMs,
                attempt = attempt,
                requestId = requestId
            )
            return
        }

        // 2. Try OPUS -> M4A (or other remaining audio candidates) if error suggests format/404/empty stream
        val currentMedia = currentActiveResolvedMedia
        if (classified.kind.shouldTryFallbackFormat && currentMedia != null) {
            val nextCandidate = currentMedia.fallbackCandidates.firstOrNull { candidate ->
                candidate.streamUrl !in triedCandidateUrisForTrack &&
                    !PlaybackDiagnostics.isStreamUrlExpiredOrNearExpiry(candidate.expiresAtEpochMs)
            }
            if (nextCandidate != null) {
                triedCandidateUrisForTrack.add(nextCandidate.streamUrl)
                PlaybackDiagnostics.logPlaybackEvent(
                    logger = logger,
                    category = PlaybackFailureCategory.NEWPIPE_EXTRACTOR,
                    level = "WARN",
                    trackId = track.id,
                    source = track.source,
                    format = nextCandidate.format,
                    httpCode = classified.httpStatusCode,
                    retryCount = attempt,
                    detail = "Switching to fallback audio format ${nextCandidate.format.name} after ${classified.kind}"
                )
                playTrackInternal(
                    track = track,
                    resetStandby = true,
                    seekToMs = resumePositionMs,
                    attempt = attempt,
                    explicitCandidateOverride = nextCandidate
                )
                return
            }
        }

        // 3. Bounded retry with exponential backoff + jitter (force re-extraction if expired/403/404)
        if (attempt < MAX_RETRY_ATTEMPTS) {
            val nextAttempt = attempt + 1
            val delayMs = PlaybackDiagnostics.computeBackoffWithJitterMs(
                attemptIndex = attempt,
                baseMs = retryBaseDelayMs
            )
            if (classified.kind.shouldRefreshUrl && track.source == MusicSource.YOUTUBE_MUSIC) {
                val videoId = track.youtubeVideoId ?: track.streamUri
                if (!videoId.isNullOrBlank()) {
                    youTubeRepository.invalidateCachedStream(videoId)
                }
            }
            PlaybackDiagnostics.logPlaybackEvent(
                logger = logger,
                category = classified.category,
                level = "WARN",
                trackId = track.id,
                source = track.source,
                format = track.format,
                httpCode = classified.httpStatusCode,
                retryCount = nextAttempt,
                detail = "Scheduling retry #$nextAttempt/$MAX_RETRY_ATTEMPTS in ${delayMs}ms (forceRefresh=${classified.kind.shouldRefreshUrl})"
            )
            delay(delayMs)
            if (requestId != activePlaybackRequestId || userPaused || audioFocusSuppressed || released) return
            if (!isNetworkConnectedNow()) {
                awaitNetworkRestoreAndResume(track, resumePositionMs, attempt, requestId)
                return
            }
            playTrackInternal(
                track = track,
                resetStandby = true,
                seekToMs = resumePositionMs,
                attempt = nextAttempt,
                forceYouTubeRefresh = classified.kind.shouldRefreshUrl
            )
            return
        }

        advanceAfterUnrecoverableTrackFailure(track, classified.userMessageVi, requestId)
    }

    private fun awaitNetworkRestoreAndResume(
        track: Track,
        resumePositionMs: Long,
        attempt: Int,
        requestId: Long
    ) {
        if (requestId != activePlaybackRequestId || userPaused || audioFocusSuppressed || released) return
        networkRecoveryJob?.cancel()
        runCatching {
            activePlayer.stop()
            activePlayer.clearMediaItems()
        }
        _playbackState.value = _playbackState.value.copy(
            isPlaying = false,
            isBuffering = true,
            errorMessage = "Mất kết nối mạng — đang chờ kết nối lại..."
        )
        syncPowerLocks("await_network_${track.id}")
        networkRecoveryJob = scope.launch {
            val monitor = networkMonitor
            val restored = if (monitor != null) {
                withTimeoutOrNull(networkRestoreWaitTimeoutMs) {
                    monitor.status.first { it.isConnected }
                    true
                } ?: false
            } else {
                false
            }
            if (requestId != activePlaybackRequestId || userPaused || audioFocusSuppressed || released) return@launch
            if (restored) {
                PlaybackDiagnostics.logPlaybackEvent(
                    logger = logger,
                    category = PlaybackFailureCategory.NETWORK_HTTP,
                    level = "INFO",
                    trackId = track.id,
                    source = track.source,
                    format = track.format,
                    retryCount = attempt,
                    detail = "Network restored; resuming playback cleanly from ${resumePositionMs}ms"
                )
                val expired = PlaybackDiagnostics.isStreamUrlExpiredOrNearExpiry(currentActiveResolvedMedia?.expiresAtEpochMs)
                playTrackInternal(
                    track = track,
                    resetStandby = true,
                    seekToMs = resumePositionMs,
                    attempt = attempt.coerceAtMost(MAX_RETRY_ATTEMPTS - 1),
                    forceYouTubeRefresh = expired
                )
            } else {
                failPlayback("Mất kết nối mạng quá lâu khi phát '${track.title}'. Vui lòng kiểm tra Internet.")
            }
        }
    }

    private fun advanceAfterUnrecoverableTrackFailure(
        failedTrack: Track,
        reasonMessage: String,
        requestId: Long
    ) {
        if (requestId != activePlaybackRequestId || userPaused || audioFocusSuppressed || released) return
        consecutiveTrackFailures++
        val state = _playbackState.value
        val nextIdx = if (state.repeatMode != RepeatMode.ONE) {
            computeNextIndex(state, manualSkip = false)
        } else {
            null
        }
        val canAutoSkip = consecutiveTrackFailures < MAX_CONSECUTIVE_TRACK_FAILURES && nextIdx != null
        val displayMsg = if (canAutoSkip) {
            "Bỏ qua '${failedTrack.title}': $reasonMessage"
        } else {
            "Không thể phát '${failedTrack.title}': $reasonMessage"
        }
        PlaybackDiagnostics.logPlaybackEvent(
            logger = logger,
            category = PlaybackFailureCategory.QUEUE_CROSSFADE,
            level = "ERROR",
            trackId = failedTrack.id,
            source = failedTrack.source,
            format = failedTrack.format,
            retryCount = consecutiveTrackFailures,
            detail = "Track unrecoverable (consecutiveFailures=$consecutiveTrackFailures/$MAX_CONSECUTIVE_TRACK_FAILURES, canAutoSkip=$canAutoSkip): $reasonMessage"
        )
        if (consecutiveTrackFailures < MAX_CONSECUTIVE_TRACK_FAILURES && nextIdx != null) {
            _playbackState.value = state.copy(
                currentIndex = nextIdx,
                errorMessage = displayMsg
            )
            playTrackInternal(
                track = state.queue[nextIdx],
                resetStandby = true,
                preserveErrorMessage = true
            )
        } else {
            failPlayback(displayMsg)
        }
    }

    private fun isRetryableTrack(track: Track): Boolean {
        return track.source == MusicSource.TELEGRAM || track.source == MusicSource.YOUTUBE_MUSIC
    }

    private fun launchReplayGainProbeIfNeeded(track: Track) {
        if (track.loudnessGainDb != 0f && track.bpm > 0) return
        val localPath = track.localPath ?: return
        replayGainJob?.cancel()
        replayGainJob = scope.launch(Dispatchers.IO) {
            val analysis = when {
                localPath.startsWith("content://") -> {
                    val bytes = runCatching {
                        context.contentResolver.openInputStream(Uri.parse(localPath))?.use { stream ->
                            val buf = ByteArray(256 * 1024)
                            val n = stream.read(buf)
                            if (n > 0) buf.copyOf(n) else null
                        }
                    }.getOrNull()
                    if (bytes != null) ReplayGainExtractor.analyzeBytes(bytes, track.title, track.fileName)
                    else return@launch
                }
                localPath.startsWith("file://") -> {
                    val path = Uri.parse(localPath).path ?: return@launch
                    ReplayGainExtractor.analyzeFile(File(path), track.title, track.fileName)
                }
                else -> ReplayGainExtractor.analyzeFile(File(localPath), track.title, track.fileName)
            }

            val updatedGain = analysis.replayGainDb ?: track.loudnessGainDb
            val updatedBpm = if (analysis.bpm > 0) analysis.bpm else track.bpm
            if (analysis.replayGainDb != null || analysis.bpm > 0) {
                trackDao.updateTrackAnalysis(track.id, updatedGain, updatedBpm)
                val updatedTrack = track.copy(loudnessGainDb = updatedGain, bpm = updatedBpm)
                withContext(Dispatchers.Main) {
                    val current = _playbackState.value.currentTrack
                    if (current?.id == track.id) {
                        val prefs = settingsDataStore.preferencesFlow.first()
                        _playbackState.value = _playbackState.value.copy(currentTrack = updatedTrack)
                        applyTrackDspSettings(updatedTrack, prefs.eqState)
                    }
                }
            }
        }
    }

    internal data class ResolvedPlayableMedia(
        val uri: String,
        val updatedTrack: Track,
        val mimeType: String? = null,
        val fallbackCandidates: List<YouTubeAudioCandidate> = emptyList(),
        val expiresAtEpochMs: Long? = null,
        val deferredCacheAction: (suspend () -> Unit)? = null
    )

    private fun resolveMimeTypeForTrack(track: Track, rawMime: String?): String? {
        val mime = rawMime.orEmpty().lowercase()
        return when {
            mime.contains("flac") || track.format == AudioFormat.FLAC -> MimeTypes.AUDIO_FLAC
            mime.contains("mpeg") || mime.contains("mp3") || track.format == AudioFormat.MP3 -> MimeTypes.AUDIO_MPEG
            mime.contains("webm") -> MimeTypes.AUDIO_WEBM
            mime.contains("ogg") || mime.contains("opus") ||
                track.format == AudioFormat.OGG || track.format == AudioFormat.OPUS -> MimeTypes.AUDIO_OGG
            mime.contains("mp4") || mime.contains("m4a") ||
                track.format == AudioFormat.M4A || track.format == AudioFormat.ALAC -> MimeTypes.AUDIO_MP4
            mime.contains("aac") || track.format == AudioFormat.AAC -> MimeTypes.AUDIO_AAC
            mime.contains("wav") || track.format == AudioFormat.WAV -> MimeTypes.AUDIO_WAV
            else -> null
        }
    }

    internal suspend fun resolvePlayableMediaForExternal(track: Track): Result<ResolvedPlayableMedia> =
        resolvePlayableMedia(track, isExternalRequest = true)

    private suspend fun resolvePlayableMedia(
        track: Track,
        isExternalRequest: Boolean = false,
        forceRefresh: Boolean = false
    ): Result<ResolvedPlayableMedia> {
        val candidateLocal = track.localPath
        if (!candidateLocal.isNullOrBlank()) {
            if (candidateLocal.startsWith("content://")) {
                return Result.success(ResolvedPlayableMedia(candidateLocal, track))
            }
            val cleanFile = if (candidateLocal.startsWith("file://")) {
                Uri.parse(candidateLocal).path?.let(::File)
            } else {
                File(candidateLocal)
            }
            if (cleanFile != null && cleanFile.exists() && cleanFile.isFile && cleanFile.length() > 1024L) {
                return Result.success(ResolvedPlayableMedia(Uri.fromFile(cleanFile).toString(), track))
            }
        }
        if (track.source == MusicSource.YOUTUBE_MUSIC) {
            val videoId = track.youtubeVideoId ?: track.streamUri
                ?: return Result.failure(
                    PermanentYouTubeTrackException(
                        kind = PlaybackErrorKind.UNAVAILABLE_PERMANENT,
                        message = "Thiếu ID bài hát YouTube Music"
                    )
                )
            val cached = cacheManager.findValidCachedYouTubeFile(videoId)
            if (cached != null) {
                val cachedFormat = if (cached.extension.equals("opus", ignoreCase = true) ||
                    cached.extension.equals("webm", ignoreCase = true)
                ) {
                    AudioFormat.OPUS
                } else {
                    track.format
                }
                val cachedSampleRate = if (cachedFormat == AudioFormat.OPUS) 48000 else track.sampleRateHz
                val updated = track.copy(format = cachedFormat, sampleRateHz = cachedSampleRate)
                return Result.success(ResolvedPlayableMedia(Uri.fromFile(cached).toString(), updated))
            }
            val resolved = streamResolver.resolveAudioStream(
                videoUrlOrId = videoId,
                allowRetry = false,
                forceRefresh = forceRefresh
            ).getOrElse { err ->
                return Result.failure(err)
            }
            val updatedTrack = track.copy(
                format = resolved.format,
                bitrateKbps = resolved.bitrateKbps,
                sampleRateHz = resolved.sampleRateHz,
                durationMs = resolved.durationMs.takeIf { it > 0 } ?: track.durationMs,
                artworkUri = track.artworkUri ?: resolved.artworkUrl,
                fileName = "${track.title}.${resolved.format.extension}"
            )
            val cacheBlock: suspend () -> Unit = {
                trackDao.updateTrackAudioSpecs(
                    trackId = updatedTrack.id,
                    format = updatedTrack.format.name,
                    fileName = updatedTrack.fileName,
                    artworkUri = updatedTrack.artworkUri,
                    bitrateKbps = updatedTrack.bitrateKbps,
                    sampleRateHz = updatedTrack.sampleRateHz,
                    bitDepth = updatedTrack.bitDepth,
                    durationMs = updatedTrack.durationMs
                )
                cacheManager.cacheYouTubeStream(
                    track = updatedTrack,
                    streamUrl = resolved.streamUrl,
                    httpClient = proxyManager.getStreamHttpClient()
                )
            }
            if (isExternalRequest) {
                ioScope.launch { cacheBlock() }
            }
            val containerMime = resolveMimeTypeForTrack(updatedTrack, resolved.mimeType)
            return Result.success(
                ResolvedPlayableMedia(
                    uri = resolved.streamUrl,
                    updatedTrack = updatedTrack,
                    mimeType = containerMime,
                    fallbackCandidates = resolved.fallbackCandidates,
                    expiresAtEpochMs = resolved.expiresAtEpochMs,
                    deferredCacheAction = if (isExternalRequest) null else cacheBlock
                )
            )
        }
        if (track.source == MusicSource.TELEGRAM) {
            val latestTrack = withContext(Dispatchers.IO) {
                val dbTrack = trackDao.getTrackById(track.id)?.toDomain()
                    ?: if (track.telegramChatId != null && track.telegramMessageId != null) {
                        trackDao.findByTelegramMessage(track.telegramChatId, track.telegramMessageId)?.toDomain()
                    } else {
                        null
                    }
                if (dbTrack != null) {
                    track.copy(
                        localPath = dbTrack.localPath ?: track.localPath,
                        streamUri = dbTrack.streamUri ?: track.streamUri,
                        telegramChatId = dbTrack.telegramChatId ?: track.telegramChatId,
                        telegramMessageId = dbTrack.telegramMessageId ?: track.telegramMessageId,
                        telegramFileId = dbTrack.telegramFileId ?: track.telegramFileId,
                        telegramRemoteFileId = dbTrack.telegramRemoteFileId ?: track.telegramRemoteFileId,
                        telegramRemoteUniqueId = dbTrack.telegramRemoteUniqueId ?: track.telegramRemoteUniqueId,
                        mimeType = dbTrack.mimeType ?: track.mimeType,
                        fileSizeBytes = maxOf(dbTrack.fileSizeBytes, track.fileSizeBytes),
                        artworkUri = dbTrack.artworkUri ?: track.artworkUri
                    )
                } else {
                    track
                }
            }
            val progressive = withContext(Dispatchers.IO) {
                telegramFileResolver.resolveForProgressiveStream(latestTrack)
            }.getOrElse { err ->
                return Result.failure(err)
            }
            val containerMime = if (progressive.isLocalFile) {
                null
            } else {
                resolveMimeTypeForTrack(progressive.track, progressive.mimeType)
            }
            return Result.success(
                ResolvedPlayableMedia(
                    uri = progressive.playUri,
                    updatedTrack = progressive.track,
                    mimeType = containerMime
                )
            )
        }
        val uri = track.streamUri
            ?: return Result.failure(IllegalStateException("Không tìm thấy luồng phát cho '${track.title}'"))
        return Result.success(ResolvedPlayableMedia(uri, track))
    }

    private fun toArtworkUri(raw: String?): Uri? {
        if (raw.isNullOrBlank()) return null
        return if (raw.startsWith("/")) Uri.fromFile(File(raw)) else Uri.parse(raw)
    }

    internal fun syncExternalPlaybackSelection(
        tracks: List<Track>,
        startIndex: Int,
        startPositionMs: Long = 0L,
        append: Boolean = false
    ) {
        if (tracks.isEmpty()) return
        scope.launch(Dispatchers.Main.immediate) {
            if (append && _playbackState.value.queue.isNotEmpty()) {
                appendTracksToQueue(tracks)
                return@launch
            }
            activePlayJob?.cancel()
            activePlayJob = null
            bufferingWatchdogJob?.cancel()
            bufferingWatchdogJob = null
            crossfadeJob?.cancel()
            crossfadeJob = null
            autoQueueJob?.cancel()
            autoQueueJob = null
            replayGainJob?.cancel()
            replayGainJob = null
            isCrossfading = false
            crossfadingIncomingTrack = null
            activeLoadAttempt = 0
            standbyIfAllocated()?.let { standby ->
                standby.stop()
                standby.clearMediaItems()
            }
            val safeIdx = startIndex.coerceIn(0, tracks.lastIndex)
            val selected = tracks[safeIdx]
            val posMs = startPositionMs.coerceAtLeast(0L)
            val durMs = selected.durationMs.coerceAtLeast(0L)
            sessionTrackedId = selected.id
            sessionOutcomeRecorded = false
            _playbackProgress.value = _playbackProgress.value.copy(
                positionMs = posMs,
                durationMs = durMs
            )
            _playbackState.value = _playbackState.value.copy(
                currentTrack = selected,
                queue = tracks,
                currentIndex = safeIdx,
                isBuffering = true,
                positionMs = posMs,
                durationMs = durMs,
                errorMessage = null,
                crossfadeActive = false,
                sleepFadeOutActive = false
            )
            val prefs = settingsDataStore.preferencesFlow.first()
            applyTrackDspSettings(selected, prefs.eqState)
            launchReplayGainProbeIfNeeded(selected)
            ioScope.launch {
                trackDao.markPlayed(selected.id, System.currentTimeMillis())
            }
        }
    }

    internal fun buildMediaItem(track: Track, uri: String, mimeType: String? = null): MediaItem {
        val extras = buildMediaItemExtras(track, uri)
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)
            .setArtworkUri(toArtworkUri(track.artworkUri))
            .setExtras(extras)
            .build()
        return MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(uri)
            .apply {
                if (!mimeType.isNullOrBlank()) setMimeType(mimeType)
            }
            .setMediaMetadata(metadata)
            .build()
    }

    private fun startBufferingWatchdogIfNeeded(
        track: Track? = _playbackState.value.currentTrack,
        seekToMs: Long = _playbackState.value.positionMs,
        attempt: Int = activeLoadAttempt,
        requestId: Long = activePlaybackRequestId
    ) {
        bufferingWatchdogJob?.cancel()
        val target = track ?: return
        val usingRust = isUsingRustEngine()
        if (userPaused || audioFocusSuppressed || (!usingRust && !activePlayer.playWhenReady)) return
        val isOnlineStream = target.localPath.isNullOrBlank() &&
            (target.source == MusicSource.TELEGRAM || target.source == MusicSource.YOUTUBE_MUSIC)
        if (!isOnlineStream) return
        bufferingWatchdogJob = scope.launch {
            delay(bufferingStallTimeoutMs)
            val stillRust = isUsingRustEngine()
            if (requestId != activePlaybackRequestId || userPaused || audioFocusSuppressed || (!stillRust && !activePlayer.playWhenReady)) {
                return@launch
            }
            val current = _playbackState.value
            if (current.isBuffering && current.currentTrack?.id == target.id) {
                val stalledMs = if (bufferingStartedAtMs > 0L) System.currentTimeMillis() - bufferingStartedAtMs else bufferingStallTimeoutMs
                val stallException = RetryableYouTubeExtractionException(
                    kind = if (!isNetworkConnectedNow()) PlaybackErrorKind.NETWORK_OFFLINE else PlaybackErrorKind.TIMEOUT,
                    message = "Đệm '${target.title}' bị treo (${stalledMs}ms)"
                )
                val resumePos = if (stillRust) {
                    _playbackProgress.value.positionMs.coerceAtLeast(seekToMs).coerceAtLeast(0L)
                } else {
                    activePlayer.currentPosition.coerceAtLeast(seekToMs).coerceAtLeast(0L)
                }
                handleRecoverableTrackError(
                    track = target,
                    throwable = stallException,
                    resumePositionMs = resumePos,
                    attempt = attempt,
                    requestId = requestId
                )
            }
        }
    }

    private fun attachListeners(player: ExoPlayer, isSlotA: Boolean) {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isSlotA != activeSlotA) return
                _playbackState.value = _playbackState.value.copy(isPlaying = isPlaying)
                syncPowerLocks(if (isPlaying) "is_playing_true" else "is_playing_false")
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (isSlotA != activeSlotA) return
                when (reason) {
                    Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> {
                        userPaused = !playWhenReady
                        if (!playWhenReady) {
                            audioFocusSuppressed = false
                            bufferingWatchdogJob?.cancel()
                            networkRecoveryJob?.cancel()
                            if (isCrossfading) {
                                crossfadeJob?.cancel()
                                crossfadeJob = null
                                abortCrossfadeCleanly(player, standbyIfAllocated(), "user_pause_listener")
                            }
                        } else {
                            audioFocusSuppressed =
                                player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS ||
                                player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT
                        }
                    }
                    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> {
                        if (!playWhenReady) {
                            userPaused = true
                            bufferingWatchdogJob?.cancel()
                            networkRecoveryJob?.cancel()
                            if (isCrossfading) {
                                crossfadeJob?.cancel()
                                crossfadeJob = null
                                abortCrossfadeCleanly(player, standbyIfAllocated(), "audio_becoming_noisy")
                            }
                            PlaybackDiagnostics.logPlaybackEvent(
                                logger = logger,
                                category = PlaybackFailureCategory.AUDIO_FOCUS,
                                level = "INFO",
                                trackId = _playbackState.value.currentTrack?.id,
                                source = _playbackState.value.currentTrack?.source,
                                format = _playbackState.value.currentTrack?.format,
                                detail = "Playback paused automatically on AUDIO_BECOMING_NOISY (must not auto-resume)"
                            )
                        }
                    }
                    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> {
                        audioFocusSuppressed = !playWhenReady
                        if (!playWhenReady) {
                            bufferingWatchdogJob?.cancel()
                            if (isCrossfading) {
                                crossfadeJob?.cancel()
                                crossfadeJob = null
                                abortCrossfadeCleanly(player, standbyIfAllocated(), "audio_focus_loss")
                            }
                        }
                        PlaybackDiagnostics.logPlaybackEvent(
                            logger = logger,
                            category = PlaybackFailureCategory.AUDIO_FOCUS,
                            level = if (playWhenReady) "INFO" else "WARN",
                            trackId = _playbackState.value.currentTrack?.id,
                            source = _playbackState.value.currentTrack?.source,
                            format = _playbackState.value.currentTrack?.format,
                            detail = "Audio focus playWhenReady=$playWhenReady"
                        )
                    }
                }
                syncPowerLocks("playWhenReady_${playWhenReady}_reason_$reason")
            }

            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                if (isSlotA != activeSlotA) return
                val suppressed = playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS ||
                    playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT
                audioFocusSuppressed = suppressed
                if (suppressed) {
                    bufferingWatchdogJob?.cancel()
                    if (isCrossfading) {
                        crossfadeJob?.cancel()
                        crossfadeJob = null
                        abortCrossfadeCleanly(player, standbyIfAllocated(), "playback_suppressed_$playbackSuppressionReason")
                    }
                }
                PlaybackDiagnostics.logPlaybackEvent(
                    logger = logger,
                    category = PlaybackFailureCategory.AUDIO_FOCUS,
                    level = if (suppressed) "WARN" else "INFO",
                    trackId = _playbackState.value.currentTrack?.id,
                    source = _playbackState.value.currentTrack?.source,
                    format = _playbackState.value.currentTrack?.format,
                    detail = "Playback suppression reason=$playbackSuppressionReason"
                )
                syncPowerLocks("suppression_$playbackSuppressionReason")
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val readyDeferred = if (isSlotA) slotAReadyDeferred else slotBReadyDeferred
                if (playbackState == Player.STATE_READY) {
                    readyDeferred?.complete(Result.success(Unit))
                }
                if (isSlotA != activeSlotA) return
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        bufferingStartedAtMs = System.currentTimeMillis()
                        val curTrack = _playbackState.value.currentTrack
                        _playbackState.value = _playbackState.value.copy(isBuffering = true)
                        startBufferingWatchdogIfNeeded(
                            track = curTrack,
                            seekToMs = player.currentPosition.coerceAtLeast(0L),
                            attempt = activeLoadAttempt,
                            requestId = activePlaybackRequestId
                        )
                        syncPowerLocks("state_buffering")
                    }
                    Player.STATE_READY -> {
                        bufferingWatchdogJob?.cancel()
                        consecutiveTrackFailures = 0
                        activeLoadAttempt = 0
                        val bufMs = if (bufferingStartedAtMs > 0L) {
                            (System.currentTimeMillis() - bufferingStartedAtMs).coerceAtLeast(0L)
                        } else null
                        bufferingStartedAtMs = 0L
                        val dur = player.duration.takeIf { it > 0 }
                            ?: _playbackState.value.currentTrack?.durationMs ?: 0L
                        _playbackProgress.value = _playbackProgress.value.copy(durationMs = dur)
                        _playbackState.value = _playbackState.value.copy(
                            isBuffering = false,
                            durationMs = dur
                        )
                        val curTrack = _playbackState.value.currentTrack
                        PlaybackDiagnostics.logPlaybackEvent(
                            logger = logger,
                            category = PlaybackFailureCategory.EXOPLAYER_MEDIA3,
                            level = "INFO",
                            trackId = curTrack?.id,
                            source = curTrack?.source,
                            format = curTrack?.format,
                            bufferingMs = bufMs,
                            detail = "ExoPlayer STATE_READY (durationMs=$dur)"
                        )
                        // Start smart background cache ONLY after active ExoPlayer is READY (avoids HTTP bandwidth contention)
                        currentActiveResolvedMedia?.deferredCacheAction?.let { cacheAction ->
                            currentActiveResolvedMedia = currentActiveResolvedMedia?.copy(deferredCacheAction = null)
                            cacheYouTubeJob?.cancel()
                            cacheYouTubeJob = scope.launch(Dispatchers.IO) {
                                runCatching { cacheAction() }
                            }
                        }
                        syncPowerLocks("state_ready")
                    }
                    Player.STATE_ENDED -> {
                        bufferingWatchdogJob?.cancel()
                        if (!isCrossfading) {
                            handleTrackEnded()
                        }
                    }
                    Player.STATE_IDLE -> {
                        if (activePlayJob?.isActive != true && networkRecoveryJob?.isActive != true) {
                            bufferingWatchdogJob?.cancel()
                            syncPowerLocks("state_idle")
                        }
                    }
                    else -> Unit
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (isSlotA != activeSlotA || isCrossfading || mediaItem == null) return
                val state = _playbackState.value
                if (state.currentTrack?.id == mediaItem.mediaId) return
                val matchedIdx = state.queue.indexOfFirst { it.id == mediaItem.mediaId }
                if (matchedIdx < 0) return
                val nextTrack = state.queue[matchedIdx]
                sessionTrackedId = nextTrack.id
                sessionOutcomeRecorded = false
                _playbackProgress.value = _playbackProgress.value.copy(
                    positionMs = 0L,
                    durationMs = nextTrack.durationMs.coerceAtLeast(0L)
                )
                _playbackState.value = state.copy(
                    currentTrack = nextTrack,
                    currentIndex = matchedIdx,
                    positionMs = 0L,
                    durationMs = nextTrack.durationMs.coerceAtLeast(0L)
                )
                scope.launch {
                    val prefs = settingsDataStore.preferencesFlow.first()
                    applyTrackDspSettings(nextTrack, prefs.eqState)
                }
                launchReplayGainProbeIfNeeded(nextTrack)
                ioScope.launch {
                    trackDao.markPlayed(nextTrack.id, System.currentTimeMillis())
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val readyDeferred = if (isSlotA) slotAReadyDeferred else slotBReadyDeferred
                readyDeferred?.complete(Result.failure(error))
                if (isSlotA != activeSlotA) {
                    PlaybackDiagnostics.logPlaybackEvent(
                        logger = logger,
                        category = PlaybackFailureCategory.QUEUE_CROSSFADE,
                        level = "WARN",
                        trackId = crossfadingIncomingTrack?.id,
                        source = crossfadingIncomingTrack?.source,
                        format = crossfadingIncomingTrack?.format,
                        detail = "Standby player error during crossfade: ${error.errorCodeName}"
                    )
                    return
                }
                bufferingWatchdogJob?.cancel()
                val track = _playbackState.value.currentTrack
                val resumePos = player.currentPosition.coerceAtLeast(0L)
                val attemptAtError = activeLoadAttempt
                val reqId = activePlaybackRequestId
                if (track == null) {
                    failPlayback(error.cause?.message ?: error.errorCodeName)
                    return
                }
                scope.launch {
                    handleRecoverableTrackError(
                        track = track,
                        throwable = error,
                        resumePositionMs = resumePos,
                        attempt = attemptAtError,
                        requestId = reqId
                    )
                }
            }
        })
    }

    internal fun handleTrackEnded() {
        recordOutgoingTrackOutcome(forceCompleted = true)
        if (consumeTrackSleepTimerOnEnd()) return
        val state = _playbackState.value
        if (state.repeatMode == RepeatMode.ONE && state.currentTrack != null) {
            playTrackInternal(state.currentTrack, resetStandby = true)
            return
        }
        val nextIdx = computeNextIndex(state, manualSkip = false)
        if (nextIdx != null) {
            _playbackState.value = state.copy(currentIndex = nextIdx)
            playTrackInternal(state.queue[nextIdx], resetStandby = true)
        } else if (autoPlayNext && state.currentTrack != null) {
            launchAutoExpandAndPlayNext(
                currentTrack = state.currentTrack,
                queueSnapshot = state.queue,
                stopIfEmpty = true
            )
        } else {
            stopPlayback()
        }
    }

    private fun startPositionTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            var tickCount = 0
            while (true) {
                val usingRust = isUsingRustEngine() && rustAudioEngine.isInitialized()
                val pollIntervalMs = if (usingRust) {
                    if (_playbackState.value.isPlaying || isCrossfading) 150L else 500L
                } else {
                    if (_playbackState.value.isPlaying || activePlayer.isPlaying || isCrossfading) 250L else 750L
                }
                delay(pollIntervalMs)

                val st = _playbackState.value
                val pos: Long
                val dur: Long
                val currentlyPlaying: Boolean

                if (usingRust) {
                    val snapGen = rustAudioEngine.currentGenerationId()
                    val snapSession = rustAudioEngine.currentSessionId()
                    val snap = rustAudioEngine.pollSnapshot()
                    if (snap.gaplessAdvancedCount > 0 && rustCrossfadeIncomingTrack != null) {
                        commitRustCrossfadeTransition()
                    }
                    val asyncOpen = rustAudioEngine.isAsyncOpenPending()
                    val activeLoadRunning = activePlayJob?.isActive == true
                    val reconciled = RustPlaybackStatePolicy.reconcileSnapshot(
                        snapshot = snap,
                        snapshotGenerationId = snapGen,
                        activeGenerationId = engineSwitchCoordinator.currentGenerationId,
                        snapshotSessionId = snapSession,
                        activeSessionId = rustAudioEngine.currentSessionId(),
                        playIntent = !userPaused && _playbackState.value.currentTrack != null && !_playbackState.value.engineSwitchInProgress,
                        userPaused = userPaused,
                        audioFocusSuppressed = audioFocusSuppressed,
                        isAsyncLoadPending = asyncOpen || activeLoadRunning
                    )
                    if (reconciled.ignoreSnapshot) {
                        continue
                    }

                    val rawPos = snap.positionMs.coerceAtLeast(0L)
                    // Do not let an uninitialized 0ms deck wipe the saved resume position during async open.
                    pos = if (rawPos == 0L && (asyncOpen || activeLoadRunning) && _playbackProgress.value.positionMs > 0L) {
                        _playbackProgress.value.positionMs
                    } else {
                        rawPos
                    }
                    dur = snap.durationMs.takeIf { it > 0L } ?: _playbackState.value.durationMs
                    currentlyPlaying = reconciled.isPlaying
                    val rustBuffering = reconciled.isBuffering

                    if (snap.engineState == RustEngineSnapshot.STATE_PLAYING || snap.engineState == RustEngineSnapshot.STATE_READY) {
                        if (!asyncOpen) {
                            bufferingWatchdogJob?.cancel()
                            consecutiveTrackFailures = 0
                            activeLoadAttempt = 0
                            currentActiveResolvedMedia?.deferredCacheAction?.let { cacheAction ->
                                currentActiveResolvedMedia = currentActiveResolvedMedia?.copy(deferredCacheAction = null)
                                cacheYouTubeJob?.cancel()
                                cacheYouTubeJob = scope.launch(Dispatchers.IO) {
                                    runCatching { cacheAction() }
                                }
                            }
                        }
                    }
                    if (snap.engineState == RustEngineSnapshot.STATE_ENDED &&
                        !asyncOpen &&
                        !activeLoadRunning &&
                        !rustEndedHandledForSlotRequest &&
                        !userPaused &&
                        !isCrossfading
                    ) {
                        rustEndedHandledForSlotRequest = true
                        handleTrackEnded()
                    }
                    val backendLabel = "Rust Engine (${snap.backendLabel})"
                    val latestSt = _playbackState.value
                    val seekCap = rustAudioEngine.isActiveStreamSeekSupported()
                    if (latestSt.isPlaying != currentlyPlaying ||
                        latestSt.isBuffering != rustBuffering ||
                        latestSt.lifecycleState != reconciled.lifecycle ||
                        latestSt.crossfadeActive != snap.isCrossfading ||
                        latestSt.activeEngineBackendLabel != backendLabel ||
                        latestSt.seekSupported != seekCap ||
                        (dur > 0L && latestSt.durationMs != dur)
                    ) {
                        _playbackState.value = latestSt.copy(
                            durationMs = dur,
                            isPlaying = currentlyPlaying,
                            isBuffering = rustBuffering,
                            positionMs = pos,
                            crossfadeActive = snap.isCrossfading,
                            activeEngineMode = PlaybackEngineMode.RUST_ENGINE,
                            activeEngineBackendLabel = backendLabel,
                            seekSupported = seekCap,
                            lifecycleState = reconciled.lifecycle
                        )
                        isCrossfading = snap.isCrossfading
                        syncRustMediaAdapter()
                    }
                } else {
                    val p = activePlayer
                    pos = p.currentPosition.coerceAtLeast(0L)
                    currentlyPlaying = p.isPlaying
                    dur = p.duration.takeIf { it > 0 } ?: st.durationMs

                    if (st.isPlaying != currentlyPlaying || (dur > 0L && st.durationMs != dur)) {
                        _playbackState.value = st.copy(
                            durationMs = dur,
                            isPlaying = currentlyPlaying,
                            positionMs = pos
                        )
                    }
                }

                val prevProgress = _playbackProgress.value
                if (prevProgress.positionMs != pos || prevProgress.durationMs != dur) {
                    _playbackProgress.value = prevProgress.copy(positionMs = pos, durationMs = dur)
                    if (usingRust) syncRustMediaAdapter()
                }

                tickCount++
                if (tickCount % 60 == 0 && (currentlyPlaying || _playbackState.value.isBuffering || isCrossfading)) {
                    syncPowerLocks("periodic_renew")
                }
                if (tickCount % 10 == 0) {
                    val id = _playbackState.value.currentTrack?.id
                    val movedEnough = id != lastSavedCheckpointTrackId ||
                        abs(pos - lastSavedCheckpointPosMs) >= 1_500L
                    if (id != null && movedEnough && (currentlyPlaying || lastSavedCheckpointTrackId != id)) {
                        lastSavedCheckpointTrackId = id
                        lastSavedCheckpointPosMs = pos
                        launch(Dispatchers.IO) {
                            settingsDataStore.savePlaybackCheckpoint(id, pos)
                        }
                    }
                }

                val latest = _playbackState.value
                // Do not start crossfade if track-based sleep timer expects playback to stop after current track
                val shouldStopAfterThisTrack = latest.sleepTimerMode == SleepTimerMode.END_OF_CURRENT_TRACK ||
                    (latest.sleepTimerMode == SleepTimerMode.AFTER_N_TRACKS && latest.sleepTimerRemainingTracks <= 1)

                if (shouldStopAfterThisTrack && sleepFadeOutEnabled && !isCrossfading && currentlyPlaying && dur > SLEEP_FADEOUT_DURATION_MS + 3_000L) {
                    val remaining = dur - pos
                    if (remaining in 100L..SLEEP_FADEOUT_DURATION_MS) {
                        val norm = (remaining.toFloat() / SLEEP_FADEOUT_DURATION_MS.toFloat()).coerceIn(0f, 1f)
                        val vol = (norm * norm).coerceIn(0.02f, 1f)
                        if (usingRust) rustAudioEngine.setVolume(vol) else activePlayer.volume = vol
                        if (!latest.sleepFadeOutActive) {
                            _playbackState.value = _playbackState.value.copy(sleepFadeOutActive = true)
                        }
                    } else if (remaining > SLEEP_FADEOUT_DURATION_MS && latest.sleepFadeOutActive) {
                        if (usingRust) rustAudioEngine.setVolume(1f) else activePlayer.volume = 1f
                        _playbackState.value = _playbackState.value.copy(sleepFadeOutActive = false)
                    }
                }

                val fadeMs = crossfadeSeconds * 1000L
                if (!shouldStopAfterThisTrack && fadeMs > 0L && currentlyPlaying && !isCrossfading && dur > fadeMs + 2000L) {
                    val remaining = dur - pos
                    if (remaining in 400L..fadeMs) {
                        if (usingRust) {
                            triggerRustCrossfade(fadeMs)
                        } else {
                            triggerCrossfade(fadeMs)
                        }
                    }
                }
            }
        }
    }

    private fun triggerRustCrossfade(fadeMs: Long) {
        if (userPaused || audioFocusSuppressed || rustCrossfadeIncomingTrack != null) return
        val state = _playbackState.value
        if (state.repeatMode == RepeatMode.ONE) return
        val nextIdx = computeNextIndex(state, manualSkip = false) ?: return
        val nextTrack = state.queue[nextIdx]
        val requestId = activePlaybackRequestId
        isCrossfading = true
        rustCrossfadeTargetIndex = nextIdx
        rustCrossfadeIncomingTrack = nextTrack
        syncPowerLocks("rust_crossfade_prepare_${nextTrack.id}")

        crossfadeJob?.cancel()
        crossfadeJob = scope.launch {
            val resolvedNext = try {
                withTimeout(resolveTimeoutMs) { resolvePlayableMedia(nextTrack).getOrNull() }
            } catch (_: TimeoutCancellationException) {
                null
            }
            if (resolvedNext == null || requestId != activePlaybackRequestId || userPaused || audioFocusSuppressed) {
                isCrossfading = false
                rustCrossfadeTargetIndex = null
                rustCrossfadeIncomingTrack = null
                _playbackState.value = _playbackState.value.copy(crossfadeActive = false)
                return@launch
            }
            val eqState = settingsDataStore.preferencesFlow.first().eqState
            val resolvedTrack = resolvedNext.updatedTrack
            val rgDb = ReplayGainExtractor.resolvePlaybackLoudnessGainDb(resolvedTrack)
            val (standbySlot, loaded) = rustAudioEngine.loadStandbyTrack(
                track = resolvedTrack,
                uri = resolvedNext.uri,
                mimeType = resolvedNext.mimeType,
                replayGainDb = rgDb,
                eqState = eqState
            )
            if (!loaded) {
                isCrossfading = false
                rustCrossfadeTargetIndex = null
                rustCrossfadeIncomingTrack = null
                return@launch
            }
            rustCrossfadeIncomingTrack = resolvedTrack
            currentActiveResolvedMedia = resolvedNext
            rustAudioEngine.setCrossfadeSeconds((fadeMs / 1000L).toInt().coerceAtLeast(1))
            delay(200L)
            if (requestId == activePlaybackRequestId && !userPaused && !audioFocusSuppressed) {
                rustAudioEngine.triggerCrossfadeToSlot(standbySlot)
                _playbackState.value = _playbackState.value.copy(crossfadeActive = true)
            }
        }
    }

    private fun commitRustCrossfadeTransition() {
        val nextTrack = rustCrossfadeIncomingTrack ?: return
        val nextIdx = rustCrossfadeTargetIndex ?: _playbackState.value.currentIndex
        val outgoingTrack = _playbackState.value.currentTrack
        rustCrossfadeIncomingTrack = null
        rustCrossfadeTargetIndex = null
        rustEndedHandledForSlotRequest = false
        isCrossfading = false

        val updatedTimerLeft = if (_playbackState.value.sleepTimerMode == SleepTimerMode.AFTER_N_TRACKS) {
            (_playbackState.value.sleepTimerRemainingTracks - 1).coerceAtLeast(1)
        } else {
            _playbackState.value.sleepTimerRemainingTracks
        }
        _playbackState.value = _playbackState.value.copy(
            currentTrack = nextTrack,
            currentIndex = nextIdx,
            crossfadeActive = false,
            sleepTimerRemainingTracks = updatedTimerLeft
        )
        sessionTrackedId = nextTrack.id
        sessionOutcomeRecorded = false
        launchReplayGainProbeIfNeeded(nextTrack)
        syncRustMediaAdapter()
        scope.launch(Dispatchers.IO) {
            if (outgoingTrack != null) {
                behaviorStore?.recordTrackOutcome(outgoingTrack, completed = true, skippedEarly = false)
            }
            trackDao.markPlayed(nextTrack.id, System.currentTimeMillis())
        }
    }

    private fun triggerCrossfade(fadeMs: Long) {
        if (userPaused || audioFocusSuppressed) return
        val state = _playbackState.value
        if (state.repeatMode == RepeatMode.ONE) return
        val nextIdx = computeNextIndex(state, manualSkip = false) ?: return
        val nextTrack = state.queue[nextIdx]
        val requestId = activePlaybackRequestId
        isCrossfading = true
        syncPowerLocks("crossfade_prepare_${nextTrack.id}")

        crossfadeJob?.cancel()
        crossfadeJob = scope.launch {
            val resolvedNext = try {
                withTimeout(resolveTimeoutMs) { resolvePlayableMedia(nextTrack).getOrNull() }
            } catch (_: TimeoutCancellationException) {
                null
            }
            if (resolvedNext == null || requestId != activePlaybackRequestId || userPaused || audioFocusSuppressed) {
                isCrossfading = false
                crossfadingIncomingTrack = null
                _playbackState.value = _playbackState.value.copy(crossfadeActive = false)
                syncPowerLocks("crossfade_abort_resolve")
                return@launch
            }
            var currentResolvedNext = resolvedNext
            var resolvedNextTrack = resolvedNext.updatedTrack
            val outgoing = activePlayer
            val incoming = standbyPlayer
            val incomingIsSlotA = !activeSlotA
            val incomingProcessor = standbyEqProcessor
            crossfadingIncomingTrack = resolvedNextTrack
            val crossfadePrefs = settingsDataStore.preferencesFlow.first()
            applyTrackDspSettings(resolvedNextTrack, crossfadePrefs.eqState, targetProcessor = incomingProcessor)

            val standbyPrepared = prepareStandbyAndAwaitReady(
                incoming = incoming,
                incomingIsSlotA = incomingIsSlotA,
                resolvedNext = currentResolvedNext,
                requestId = requestId
            )
            if (standbyPrepared.isFailure &&
                currentResolvedNext.fallbackCandidates.isNotEmpty() &&
                requestId == activePlaybackRequestId &&
                !userPaused &&
                !audioFocusSuppressed
            ) {
                val fallback = currentResolvedNext.fallbackCandidates.first()
                val fallbackTrack = resolvedNextTrack.copy(
                    format = fallback.format,
                    bitrateKbps = fallback.bitrateKbps,
                    sampleRateHz = fallback.sampleRateHz,
                    fileName = "${resolvedNextTrack.title}.${fallback.format.extension}"
                )
                currentResolvedNext = currentResolvedNext.copy(
                    uri = fallback.streamUrl,
                    updatedTrack = fallbackTrack,
                    mimeType = resolveMimeTypeForTrack(fallbackTrack, fallback.mimeType),
                    expiresAtEpochMs = fallback.expiresAtEpochMs
                )
                resolvedNextTrack = fallbackTrack
                crossfadingIncomingTrack = fallbackTrack
                applyTrackDspSettings(fallbackTrack, crossfadePrefs.eqState, targetProcessor = incomingProcessor)
                val fallbackAttempt = prepareStandbyAndAwaitReady(
                    incoming = incoming,
                    incomingIsSlotA = incomingIsSlotA,
                    resolvedNext = currentResolvedNext,
                    requestId = requestId
                )
                if (fallbackAttempt.isFailure) {
                    abortCrossfadeCleanly(outgoing, incoming, "fallback_failed")
                    return@launch
                }
            } else if (standbyPrepared.isFailure) {
                abortCrossfadeCleanly(outgoing, incoming, "standby_not_ready")
                return@launch
            }

            if (requestId != activePlaybackRequestId || userPaused || audioFocusSuppressed) {
                abortCrossfadeCleanly(outgoing, incoming, "interrupted_before_fade")
                return@launch
            }

            // Prevent incoming standby player from requesting competing AUDIOFOCUS_GAIN while outgoing holds focus
            incoming.setAudioAttributes(mediaAudioAttributes, false)
            incoming.play()
            _playbackState.value = _playbackState.value.copy(crossfadeActive = true)
            PlaybackDiagnostics.logPlaybackEvent(
                logger = logger,
                category = PlaybackFailureCategory.QUEUE_CROSSFADE,
                level = "INFO",
                trackId = resolvedNextTrack.id,
                source = resolvedNextTrack.source,
                format = resolvedNextTrack.format,
                detail = "Crossfade started (${fadeMs}ms) from '${state.currentTrack?.title}' to '${resolvedNextTrack.title}'"
            )

            val steps = 20
            val stepDelay = (fadeMs / steps).coerceAtLeast(40L)
            for (i in 1..steps) {
                if (requestId != activePlaybackRequestId || userPaused || audioFocusSuppressed || incoming.playerError != null) {
                    abortCrossfadeCleanly(outgoing, incoming, "interrupted_mid_fade")
                    return@launch
                }
                val t = i.toFloat() / steps
                val angle = t * (Math.PI / 2.0)
                outgoing.volume = cos(angle).toFloat()
                incoming.volume = sin(angle).toFloat()
                delay(stepDelay)
            }

            if (requestId != activePlaybackRequestId || userPaused || audioFocusSuppressed || incoming.playerError != null) {
                abortCrossfadeCleanly(outgoing, incoming, "failed_before_commit")
                return@launch
            }

            // Hand off active slot & MediaSession BEFORE stopping outgoing player so notification never flashes STATE_IDLE
            incoming.volume = 1f
            currentActiveResolvedMedia = currentResolvedNext
            triedCandidateUrisForTrack.clear()
            triedCandidateUrisForTrack.add(currentResolvedNext.uri)
            activeSlotA = !activeSlotA
            isCrossfading = false
            crossfadingIncomingTrack = null
            onActivePlayerChanged?.invoke(activePlayer)
            onActiveMediaPlayerChanged?.invoke(activeMediaPlayer)

            outgoing.setAudioAttributes(mediaAudioAttributes, false)
            outgoing.stop()
            outgoing.clearMediaItems()
            outgoing.volume = 1f
            incoming.setAudioAttributes(mediaAudioAttributes, true)

            val updatedTimerLeft = if (_playbackState.value.sleepTimerMode == SleepTimerMode.AFTER_N_TRACKS) {
                (_playbackState.value.sleepTimerRemainingTracks - 1).coerceAtLeast(1)
            } else {
                _playbackState.value.sleepTimerRemainingTracks
            }

            val incomingBuffering = incoming.playbackState == Player.STATE_BUFFERING
            _playbackProgress.value = _playbackProgress.value.copy(
                positionMs = incoming.currentPosition.coerceAtLeast(0L),
                durationMs = resolvedNextTrack.durationMs.coerceAtLeast(0L)
            )
            _playbackState.value = _playbackState.value.copy(
                currentTrack = resolvedNextTrack,
                currentIndex = nextIdx,
                isPlaying = incoming.isPlaying,
                isBuffering = incomingBuffering,
                positionMs = incoming.currentPosition.coerceAtLeast(0L),
                durationMs = resolvedNextTrack.durationMs.coerceAtLeast(0L),
                crossfadeActive = false,
                sleepTimerRemainingTracks = updatedTimerLeft
            )
            if (incomingBuffering) {
                startBufferingWatchdogIfNeeded(resolvedNextTrack, incoming.currentPosition.coerceAtLeast(0L), 0, activePlaybackRequestId)
            }
            val prefs = settingsDataStore.preferencesFlow.first()
            applyTrackDspSettings(resolvedNextTrack, prefs.eqState)
            launchReplayGainProbeIfNeeded(resolvedNextTrack)
            val outgoingTrack = state.currentTrack
            sessionTrackedId = resolvedNextTrack.id
            sessionOutcomeRecorded = false
            currentResolvedNext.deferredCacheAction?.let { cacheAction ->
                currentActiveResolvedMedia = currentActiveResolvedMedia?.copy(deferredCacheAction = null)
                cacheYouTubeJob?.cancel()
                cacheYouTubeJob = scope.launch(Dispatchers.IO) {
                    runCatching { cacheAction() }
                }
            }
            syncPowerLocks("crossfade_complete_${resolvedNextTrack.id}")
            launch(Dispatchers.IO) {
                if (outgoingTrack != null) {
                    behaviorStore?.recordTrackOutcome(outgoingTrack, completed = true, skippedEarly = false)
                }
                trackDao.markPlayed(resolvedNextTrack.id, System.currentTimeMillis())
            }
        }
    }

    private suspend fun prepareStandbyAndAwaitReady(
        incoming: ExoPlayer,
        incomingIsSlotA: Boolean,
        resolvedNext: ResolvedPlayableMedia,
        requestId: Long
    ): Result<Unit> {
        val deferred = CompletableDeferred<Result<Unit>>()
        if (incomingIsSlotA) slotAReadyDeferred = deferred else slotBReadyDeferred = deferred
        incoming.volume = 0f
        incoming.playWhenReady = false
        incoming.setMediaItem(buildMediaItem(resolvedNext.updatedTrack, resolvedNext.uri, resolvedNext.mimeType))
        incoming.prepare()
        if (incoming.playbackState == Player.STATE_READY) {
            deferred.complete(Result.success(Unit))
        } else if (incoming.playerError != null) {
            deferred.complete(Result.failure(incoming.playerError!!))
        }
        val awaited = withTimeoutOrNull(crossfadeReadyTimeoutMs) {
            deferred.await()
        }
        if (incomingIsSlotA) {
            if (slotAReadyDeferred === deferred) slotAReadyDeferred = null
        } else {
            if (slotBReadyDeferred === deferred) slotBReadyDeferred = null
        }
        if (requestId != activePlaybackRequestId) {
            return Result.failure(IllegalStateException("Crossfade superseded"))
        }
        return awaited ?: Result.failure(IllegalStateException("Standby crossfade preparation timed out"))
    }

    private fun abortCrossfadeCleanly(outgoing: ExoPlayer, incoming: ExoPlayer?, reason: String) {
        runCatching {
            incoming?.let {
                it.stop()
                it.clearMediaItems()
                it.volume = 1f
                it.setAudioAttributes(mediaAudioAttributes, true)
            }
        }
        outgoing.volume = 1f
        isCrossfading = false
        crossfadingIncomingTrack = null
        _playbackState.value = _playbackState.value.copy(crossfadeActive = false)
        PlaybackDiagnostics.logPlaybackEvent(
            logger = logger,
            category = PlaybackFailureCategory.QUEUE_CROSSFADE,
            level = "WARN",
            trackId = _playbackState.value.currentTrack?.id,
            source = _playbackState.value.currentTrack?.source,
            format = _playbackState.value.currentTrack?.format,
            detail = "Crossfade aborted ($reason); kept outgoing track active"
        )
        syncPowerLocks("crossfade_aborted_$reason")
    }

    private fun computeNextIndex(state: PlaybackState, manualSkip: Boolean): Int? {
        if (state.queue.isEmpty()) return null
        if (state.shuffleEnabled && state.queue.size > 1) {
            var candidate: Int
            do {
                candidate = (state.queue.indices).random()
            } while (candidate == state.currentIndex)
            return candidate
        }
        val next = state.currentIndex + 1
        return when {
            next < state.queue.size -> next
            state.repeatMode == RepeatMode.ALL || manualSkip -> 0
            else -> null
        }
    }

    /**
     * Stops active playback and releases transient playback jobs/media items without destroying
     * the Application-scoped ExoPlayer instance so UI/service/widgets can resume later cleanly.
     */
    fun stopPlayback() {
        userPaused = true
        activePlaybackRequestId = playbackRequestCounter.incrementAndGet()
        activePlayJob?.cancel()
        activePlayJob = null
        bufferingWatchdogJob?.cancel()
        bufferingWatchdogJob = null
        networkRecoveryJob?.cancel()
        networkRecoveryJob = null
        cacheYouTubeJob?.cancel()
        cacheYouTubeJob = null
        crossfadeJob?.cancel()
        crossfadeJob = null
        autoQueueJob?.cancel()
        autoQueueJob = null
        replayGainJob?.cancel()
        replayGainJob = null
        isCrossfading = false
        crossfadingIncomingTrack = null
        rustCrossfadeIncomingTrack = null
        rustCrossfadeTargetIndex = null
        currentActiveResolvedMedia = null
        activeLoadAttempt = 0
        runCatching {
            activePlayer.stop()
            activePlayer.clearMediaItems()
            activePlayer.volume = 1f
            activePlayer.setAudioAttributes(mediaAudioAttributes, true)
        }
        runCatching {
            standbyIfAllocated()?.let {
                it.stop()
                it.clearMediaItems()
                it.volume = 1f
                it.setAudioAttributes(mediaAudioAttributes, true)
            }
        }
        if (rustAudioEngine.isInitialized()) {
            scope.launch {
                rustAudioEngine.stopAsync()
            }
        }
        _playbackProgress.value = _playbackProgress.value.copy(positionMs = 0L)
        _playbackState.value = _playbackState.value.copy(
            isPlaying = false,
            isBuffering = false,
            crossfadeActive = false,
            positionMs = 0L,
            lifecycleState = PlaybackLifecycleState.IDLE
        )
        syncRustMediaAdapter()
        syncPowerLocks("stop_playback")
    }

    internal fun clearStandbyIfIdle() {
        if (_playbackState.value.isPlaying || isCrossfading) return
        runCatching {
            standbyIfAllocated()?.let {
                it.stop()
                it.clearMediaItems()
                it.volume = 1f
            }
        }
        rustAudioEngine.clearStandbySlot()
    }

    fun release() {
        if (released) return
        released = true
        activePlaybackRequestId = playbackRequestCounter.incrementAndGet()
        activePlayJob?.cancel()
        bufferingWatchdogJob?.cancel()
        networkRecoveryJob?.cancel()
        cacheYouTubeJob?.cancel()
        crossfadeJob?.cancel()
        autoQueueJob?.cancel()
        replayGainJob?.cancel()
        networkObserverJob?.cancel()
        tickerJob?.cancel()
        sleepTimerJob?.cancel()
        powerLockHelper.releaseAll("controller_release")
        scope.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        playerA.release()
        if (playerBDelegate.isInitialized()) {
            playerB.release()
        }
        eqProcessorA.releaseNative()
        eqProcessorB.releaseNative()
        rustPlayerAdapter?.release()
        rustAudioEngine.release()
    }

    companion object {
        const val HTTP_CONNECT_TIMEOUT_MS = 6_000
        const val HTTP_READ_TIMEOUT_MS = 8_000
        const val RESOLVE_TIMEOUT_MS = 7_500L
        const val BUFFERING_STALL_TIMEOUT_MS = 7_500L
        const val RETRY_BASE_BACKOFF_MS = 600L
        const val NETWORK_RESTORE_WAIT_TIMEOUT_MS = 45_000L
        const val CROSSFADE_READY_TIMEOUT_MS = 4_000L
        const val MAX_RETRY_ATTEMPTS = 3
        const val MAX_CONSECUTIVE_TRACK_FAILURES = 3
        const val SLEEP_FADEOUT_DURATION_MS = 30_000L

        const val EXTRA_URI = "uri"
        const val EXTRA_FILE_ID = "fileId"
        const val EXTRA_CHAT_ID = "chatId"
        const val EXTRA_MESSAGE_ID = "messageId"
        const val EXTRA_TOTAL_FILE_SIZE = "totalFileSize"

        fun buildMediaItemExtras(track: Track, uri: String): Bundle {
            val parsedTarget = runCatching { TelegramFileResolver.parseTargetFromUri(Uri.parse(uri)) }.getOrNull()
            val resolvedFileId = track.telegramFileId?.takeIf { it > 0 } ?: parsedTarget?.fileId ?: 0
            val resolvedChatId = track.telegramChatId?.takeIf { it != 0L } ?: parsedTarget?.chatId ?: 0L
            val resolvedMessageId = track.telegramMessageId?.takeIf { it != 0L } ?: parsedTarget?.messageId ?: 0L
            val resolvedTotalSize = maxOf(track.fileSizeBytes, parsedTarget?.expectedSize ?: 0L)
            return Bundle().apply {
                putString(EXTRA_URI, uri)
                putInt(EXTRA_FILE_ID, resolvedFileId)
                putLong(EXTRA_CHAT_ID, resolvedChatId)
                putLong(EXTRA_MESSAGE_ID, resolvedMessageId)
                putLong(EXTRA_TOTAL_FILE_SIZE, resolvedTotalSize)
            }
        }
    }
}
