package com.laughing.musicplayer.audio

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.laughing.musicplayer.MainActivity
import com.laughing.musicplayer.MusicPlayerApplication
import com.laughing.musicplayer.core.model.LyricLine
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.PlaylistItem
import com.laughing.musicplayer.core.model.RepeatMode
import com.laughing.musicplayer.core.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@UnstableApi
class MusicLibraryService : MediaLibraryService() {

    private var mediaLibrarySession: MediaLibrarySession? = null
    private var activeForwardingPlayer: LyricsForwardingPlayer? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var currentLyricLine: String? = null

    @Volatile
    private var showLyricsOnLockScreen: Boolean = true

    @Volatile
    private var cachedLyricsTrackId: String? = null
    @Volatile
    private var cachedLyricsLines: List<LyricLine> = emptyList()
    private var lyricsLoadJob: Job? = null

    internal fun getLibraryCallbackForTesting(): MediaLibrarySession.Callback = LibraryCallback()

    internal fun getSessionPlayerForTesting(): Player? = mediaLibrarySession?.player

    companion object {
        internal const val ROOT_ID = "root"
        internal const val NODE_LIBRARY = "node_library"
        internal const val NODE_ARTISTS = "node_artists"
        internal const val NODE_ALBUMS = "node_albums"
        internal const val NODE_PLAYLISTS = "node_playlists"
        internal const val NODE_FAVORITES = "node_favorites"
        internal const val NODE_QUEUE = "node_queue"
        internal const val PLAYLIST_PREFIX = "playlist:"
        private const val ARTIST_PREFIX = "artist:"
        private const val ALBUM_PREFIX = "album:"
        private const val EXTERNAL_RESOLVE_TIMEOUT_MS = 6_500L
        private const val MAX_LIVE_YOUTUBE_RESOLUTIONS_PER_BATCH = 3

        internal val ALWAYS_ENABLED_TRANSPORT_COMMANDS = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_STOP,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SET_SHUFFLE_MODE,
                Player.COMMAND_SET_REPEAT_MODE,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_METADATA
            )
            .build()

        internal fun augmentAvailableCommands(base: Player.Commands): Player.Commands {
            return base.buildUpon()
                .addAll(ALWAYS_ENABLED_TRANSPORT_COMMANDS)
                .build()
        }

        internal fun <T> paginate(items: List<T>, page: Int, pageSize: Int): List<T> {
            if (page < 0 || pageSize <= 0 || pageSize == Int.MAX_VALUE) {
                return items
            }
            val start = (page.toLong() * pageSize.toLong()).coerceAtMost(items.size.toLong()).toInt()
            if (start >= items.size) return emptyList()
            val end = ((page.toLong() + 1L) * pageSize.toLong()).coerceAtMost(items.size.toLong()).toInt()
            return items.subList(start, end)
        }

        internal fun buildCompactTransportButtons(showPauseButton: Boolean): ImmutableList<CommandButton> {
            val prevExtras = Bundle().apply {
                putInt(DefaultMediaNotificationProvider.COMMAND_KEY_COMPACT_VIEW_INDEX, 0)
            }
            val playPauseExtras = Bundle().apply {
                putInt(DefaultMediaNotificationProvider.COMMAND_KEY_COMPACT_VIEW_INDEX, 1)
            }
            val nextExtras = Bundle().apply {
                putInt(DefaultMediaNotificationProvider.COMMAND_KEY_COMPACT_VIEW_INDEX, 2)
            }

            val prevButton = CommandButton.Builder(CommandButton.ICON_PREVIOUS)
                .setPlayerCommand(Player.COMMAND_SEEK_TO_PREVIOUS)
                .setDisplayName("Bài trước")
                .setEnabled(true)
                .setExtras(prevExtras)
                .build()

            val playPauseButton = CommandButton.Builder(
                if (showPauseButton) CommandButton.ICON_PAUSE else CommandButton.ICON_PLAY
            )
                .setPlayerCommand(Player.COMMAND_PLAY_PAUSE)
                .setDisplayName(if (showPauseButton) "Tạm dừng" else "Phát")
                .setEnabled(true)
                .setExtras(playPauseExtras)
                .build()

            val nextButton = CommandButton.Builder(CommandButton.ICON_NEXT)
                .setPlayerCommand(Player.COMMAND_SEEK_TO_NEXT)
                .setDisplayName("Bài tiếp theo")
                .setEnabled(true)
                .setExtras(nextExtras)
                .build()

            return ImmutableList.of(prevButton, playPauseButton, nextButton)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val app = application as MusicPlayerApplication
        val controller = app.container.playerController

        setMediaNotificationProvider(LyricsMediaNotificationProvider(this))

        val launchIntent = Intent(this, MainActivity::class.java)
        val sessionActivityPendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val forwardingPlayer = LyricsForwardingPlayer(controller.activeMediaPlayer, controller)
        activeForwardingPlayer = forwardingPlayer
        val sessionContext = CarConnectionSafeContext.wrapIfNeeded(this)
        val bitmapLoader = DataSourceBitmapLoader.Builder(this)
            .setMaximumOutputDimension(MediaSession.getBitmapDimensionLimit(this) * 2 - 1)
            .build()
        mediaLibrarySession = MediaLibrarySession.Builder(
            sessionContext,
            forwardingPlayer,
            LibraryCallback()
        )
            .setBitmapLoader(bitmapLoader)
            .setSessionActivity(sessionActivityPendingIntent)
            .build()

        controller.onActiveMediaPlayerChanged = { newPlayer ->
            val updatedForwardingPlayer = LyricsForwardingPlayer(newPlayer, controller)
            activeForwardingPlayer = updatedForwardingPlayer
            mediaLibrarySession?.player = updatedForwardingPlayer
            triggerNotificationUpdate()
            PlaybackDiagnostics.logPlaybackEvent(
                logger = app.container.activityLogger,
                category = PlaybackFailureCategory.BACKGROUND_EXECUTION,
                level = "INFO",
                trackId = controller.playbackState.value.currentTrack?.id,
                source = controller.playbackState.value.currentTrack?.source,
                format = controller.playbackState.value.currentTrack?.format,
                detail = "MediaLibrarySession switched active player cleanly on crossfade/engine handoff"
            )
        }

        PlaybackDiagnostics.logPlaybackEvent(
            logger = app.container.activityLogger,
            category = PlaybackFailureCategory.BACKGROUND_EXECUTION,
            level = "INFO",
            trackId = controller.playbackState.value.currentTrack?.id,
            source = controller.playbackState.value.currentTrack?.source,
            format = controller.playbackState.value.currentTrack?.format,
            detail = "MusicLibraryService created (hasActiveOrPending=${controller.hasActiveOrPendingPlayback()})"
        )
        if (controller.hasActiveOrPendingPlayback()) {
            triggerNotificationUpdate()
        }

        observeLockScreenLyricPreferences(app)
        observePlaybackForSyncedLyrics(app)
        observePlaybackForTransitionContinuity(app)
    }

    private fun observePlaybackForTransitionContinuity(app: MusicPlayerApplication) {
        serviceScope.launch {
            app.container.playerController.playbackState.collect { state ->
                val player = activeForwardingPlayer ?: return@collect
                if (player.syncFromControllerState(state)) {
                    triggerNotificationUpdate()
                }
            }
        }
    }

    private fun observeLockScreenLyricPreferences(app: MusicPlayerApplication) {
        serviceScope.launch {
            app.container.settingsDataStore.preferencesFlow
                .map { it.showLyricsOnLockScreen }
                .distinctUntilChanged()
                .collect { enabled ->
                    showLyricsOnLockScreen = enabled
                    if (!enabled) {
                        currentLyricLine = null
                    }
                    triggerNotificationUpdate()
                }
        }
    }

    private fun observePlaybackForSyncedLyrics(app: MusicPlayerApplication) {
        serviceScope.launch {
            val controller = app.container.playerController
            combine(
                controller.playbackState
                    .map { it.currentTrack }
                    .distinctUntilChanged { a, b -> a?.id == b?.id },
                controller.playbackProgress
            ) { track, progress -> track to progress.positionMs }
                .collect { (track, positionMs) ->
                    if (track == null) {
                        lyricsLoadJob?.cancel()
                        lyricsLoadJob = null
                        cachedLyricsTrackId = null
                        cachedLyricsLines = emptyList()
                        if (currentLyricLine != null) {
                            currentLyricLine = null
                            triggerNotificationUpdate()
                        }
                        return@collect
                    }

                    if (cachedLyricsTrackId != track.id) {
                        val requestedTrackId = track.id
                        cachedLyricsTrackId = requestedTrackId
                        cachedLyricsLines = emptyList()
                        if (currentLyricLine != null) {
                            currentLyricLine = null
                            triggerNotificationUpdate()
                        }
                        lyricsLoadJob?.cancel()
                        lyricsLoadJob = launch(Dispatchers.IO) {
                            val res = app.container.lyricsEngine.loadLyricsForTrack(track)
                            val loadedLines = res?.lines.orEmpty()
                            withContext(Dispatchers.Main.immediate) {
                                if (cachedLyricsTrackId == requestedTrackId) {
                                    cachedLyricsLines = loadedLines
                                    val pos = controller.playbackProgress.value.positionMs
                                    val activeText = if (showLyricsOnLockScreen && loadedLines.isNotEmpty()) {
                                        loadedLines
                                            .lastOrNull { it.timestampMs <= pos }
                                            ?.text
                                            ?.takeIf { it.isNotBlank() }
                                    } else {
                                        null
                                    }
                                    if (activeText != currentLyricLine) {
                                        currentLyricLine = activeText
                                        triggerNotificationUpdate()
                                    }
                                }
                            }
                        }
                    }

                    if (!showLyricsOnLockScreen || cachedLyricsLines.isEmpty()) {
                        if (currentLyricLine != null) {
                            currentLyricLine = null
                            triggerNotificationUpdate()
                        }
                        return@collect
                    }

                    val activeText = cachedLyricsLines
                        .lastOrNull { it.timestampMs <= positionMs }
                        ?.text
                        ?.takeIf { it.isNotBlank() }

                    if (activeText != currentLyricLine) {
                        currentLyricLine = activeText
                        triggerNotificationUpdate()
                    }
                }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        return mediaLibrarySession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaLibrarySession?.player
        val app = application as? MusicPlayerApplication
        val controller = app?.container?.playerController
        val hasPendingOrActive = controller?.hasActiveOrPendingPlayback() == true ||
            (player != null && player.playWhenReady && player.mediaItemCount > 0)
        if (!hasPendingOrActive) {
            app?.container?.activityLogger?.let { logger ->
                PlaybackDiagnostics.logPlaybackEvent(
                    logger = logger,
                    category = PlaybackFailureCategory.BACKGROUND_EXECUTION,
                    level = "INFO",
                    trackId = controller?.playbackState?.value?.currentTrack?.id,
                    source = controller?.playbackState?.value?.currentTrack?.source,
                    format = controller?.playbackState?.value?.currentTrack?.format,
                    detail = "onTaskRemoved stopping idle MusicLibraryService"
                )
            }
            controller?.stopPlayback()
            stopSelf()
        } else if (app != null && controller != null) {
            PlaybackDiagnostics.logPlaybackEvent(
                logger = app.container.activityLogger,
                category = PlaybackFailureCategory.BACKGROUND_EXECUTION,
                level = "INFO",
                trackId = controller.playbackState.value.currentTrack?.id,
                source = controller.playbackState.value.currentTrack?.source,
                format = controller.playbackState.value.currentTrack?.format,
                detail = "onTaskRemoved preserving active/pending background playback service"
            )
            triggerNotificationUpdate()
        }
    }

    override fun onDestroy() {
        val app = application as? MusicPlayerApplication
        app?.container?.playerController?.let { controller ->
            PlaybackDiagnostics.logPlaybackEvent(
                logger = app.container.activityLogger,
                category = PlaybackFailureCategory.BACKGROUND_EXECUTION,
                level = "INFO",
                trackId = controller.playbackState.value.currentTrack?.id,
                source = controller.playbackState.value.currentTrack?.source,
                format = controller.playbackState.value.currentTrack?.format,
                detail = "MusicLibraryService destroyed"
            )
            controller.onActivePlayerChanged = null
            controller.onActiveMediaPlayerChanged = null
            controller.clearStandbyIfIdle()
        }
        lyricsLoadJob?.cancel()
        serviceScope.cancel()
        activeForwardingPlayer = null
        mediaLibrarySession?.run {
            release()
            mediaLibrarySession = null
        }
        super.onDestroy()
    }

    /**
     * Custom MediaNotification.Provider that projects the live synchronized `.lrc` line
     * and enforces 3-button compact transport controls: [Previous, Play/Pause, Next].
     */
    private inner class LyricsMediaNotificationProvider(context: Context) :
        DefaultMediaNotificationProvider(context) {

        override fun getMediaButtons(
            session: MediaSession,
            playerCommands: Player.Commands,
            mediaButtonPreferences: ImmutableList<CommandButton>,
            showPauseButton: Boolean
        ): ImmutableList<CommandButton> {
            return buildCompactTransportButtons(showPauseButton)
        }

        override fun getNotificationContentTitle(metadata: MediaMetadata): CharSequence? {
            return super.getNotificationContentTitle(metadata)
        }

        override fun getNotificationContentText(metadata: MediaMetadata): CharSequence? {
            val lyric = currentLyricLine
            return if (showLyricsOnLockScreen && !lyric.isNullOrBlank()) {
                "♪ $lyric"
            } else {
                super.getNotificationContentText(metadata)
            }
        }
    }

    /**
     * Non-destructive ForwardingPlayer that enriches MediaSession metadata with the active
     * synced lyric subtitle, exposes Next/Previous commands even on single-track queues,
     * and routes lock-screen Next/Previous taps into DualPlayerCrossfadeController.
     */
    internal inner class LyricsForwardingPlayer(
        player: Player,
        private val controller: DualPlayerCrossfadeController
    ) : ForwardingPlayer(player) {

        private val listenerWrappers = ConcurrentHashMap<Player.Listener, Player.Listener>()

        @Volatile
        private var latchedTransitionTrack: Track? = null

        @Volatile
        private var wasNotifiedInTransition: Boolean = false

        @Volatile
        private var lastSyncedShuffle: Boolean = controller.playbackState.value.shuffleEnabled

        @Volatile
        private var lastSyncedRepeat: RepeatMode = controller.playbackState.value.repeatMode

        private fun mapRepeatToPlayer(mode: RepeatMode): Int = when (mode) {
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
        }

        private fun mapPlayerToRepeat(mode: Int): RepeatMode = when (mode) {
            Player.REPEAT_MODE_ONE -> RepeatMode.ONE
            Player.REPEAT_MODE_ALL -> RepeatMode.ALL
            else -> RepeatMode.OFF
        }

        private fun resolveTransitionTrack(): Track? {
            if (super.getMediaItemCount() > 0) {
                latchedTransitionTrack = null
                wasNotifiedInTransition = false
                return null
            }
            val state = controller.playbackState.value
            if (state.isBuffering && state.currentTrack != null) {
                latchedTransitionTrack = state.currentTrack
                return state.currentTrack
            }
            return latchedTransitionTrack
        }

        private fun predictNextTrack(state: PlaybackState): Track? {
            if (state.queue.isEmpty()) return null
            if (state.shuffleEnabled && state.queue.size > 1) return null
            val nextIdx = state.currentIndex + 1
            return when {
                nextIdx < state.queue.size -> state.queue[nextIdx]
                state.repeatMode == RepeatMode.ALL || state.queue.isNotEmpty() -> state.queue[0]
                else -> null
            }
        }

        private fun predictPreviousTrack(state: PlaybackState): Track? {
            if (state.queue.isEmpty()) return null
            val prevIdx = if (state.currentIndex > 0) state.currentIndex - 1 else state.queue.lastIndex
            return state.queue.getOrNull(prevIdx)
        }

        private fun prepareSkipTransition(isNext: Boolean) {
            val state = controller.playbackState.value
            if (state.queue.isEmpty()) return
            val predicted = if (isNext) {
                predictNextTrack(state) ?: state.currentTrack
            } else {
                predictPreviousTrack(state) ?: state.currentTrack
            }
            if (predicted != null) {
                latchedTransitionTrack = predicted
                wasNotifiedInTransition = true
            }
        }

        internal fun syncFromControllerState(state: PlaybackState): Boolean {
            if (state.shuffleEnabled != lastSyncedShuffle) {
                lastSyncedShuffle = state.shuffleEnabled
                listenerWrappers.keys.toList().forEach {
                    it.onShuffleModeEnabledChanged(state.shuffleEnabled)
                }
            }
            if (state.repeatMode != lastSyncedRepeat) {
                lastSyncedRepeat = state.repeatMode
                val mapped = mapRepeatToPlayer(state.repeatMode)
                listenerWrappers.keys.toList().forEach {
                    it.onRepeatModeChanged(mapped)
                }
            }

            if (super.getMediaItemCount() > 0) {
                val cleared = latchedTransitionTrack != null || wasNotifiedInTransition
                latchedTransitionTrack = null
                wasNotifiedInTransition = false
                return cleared
            }
            val current = state.currentTrack
            if (state.isBuffering && current != null) {
                val trackChanged = latchedTransitionTrack?.id != current.id ||
                    latchedTransitionTrack?.title != current.title ||
                    latchedTransitionTrack?.artworkUri != current.artworkUri
                if (trackChanged || !wasNotifiedInTransition) {
                    latchedTransitionTrack = current
                    wasNotifiedInTransition = true
                    dispatchTransitionPresentationEvents(current)
                    return true
                }
                return false
            }
            if (!state.isBuffering && !state.isPlaying) {
                if (latchedTransitionTrack != null || wasNotifiedInTransition) {
                    latchedTransitionTrack = null
                    wasNotifiedInTransition = false
                    dispatchIdlePresentationEvents()
                    return true
                }
            }
            return false
        }

        private fun dispatchTransitionPresentationEvents(track: Track) {
            val timeline = track.toTransitionTimeline()
            val item = track.toTransitionMediaItem()
            val metadata = track.toTransitionMediaMetadata()
            val commands = availableCommands
            val events = Player.Events(
                FlagSet.Builder()
                    .addAll(
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_MEDIA_METADATA_CHANGED,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED,
                        Player.EVENT_PLAYBACK_STATE_CHANGED,
                        Player.EVENT_AVAILABLE_COMMANDS_CHANGED
                    )
                    .build()
            )
            listenerWrappers.keys.toList().forEach { listener ->
                listener.onAvailableCommandsChanged(commands)
                listener.onTimelineChanged(timeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
                listener.onMediaItemTransition(item, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
                listener.onMediaMetadataChanged(metadata)
                listener.onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                listener.onPlaybackStateChanged(Player.STATE_BUFFERING)
                listener.onEvents(this@LyricsForwardingPlayer, events)
            }
        }

        private fun dispatchIdlePresentationEvents() {
            val commands = availableCommands
            val playbackState = super.getPlaybackState()
            val playWhenReady = super.getPlayWhenReady()
            val events = Player.Events(
                FlagSet.Builder()
                    .addAll(
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_MEDIA_METADATA_CHANGED,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED,
                        Player.EVENT_PLAYBACK_STATE_CHANGED,
                        Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_AVAILABLE_COMMANDS_CHANGED
                    )
                    .build()
            )
            listenerWrappers.keys.toList().forEach { listener ->
                listener.onAvailableCommandsChanged(commands)
                listener.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
                listener.onMediaItemTransition(null, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
                listener.onMediaMetadataChanged(MediaMetadata.EMPTY)
                listener.onPlayWhenReadyChanged(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                listener.onPlaybackStateChanged(playbackState)
                listener.onIsPlayingChanged(false)
                listener.onEvents(this@LyricsForwardingPlayer, events)
            }
        }

        private fun effectiveCommands(base: Player.Commands): Player.Commands {
            val augmented = augmentAvailableCommands(base)
            return if (resolveTransitionTrack() != null) {
                augmented.buildUpon()
                    .addAll(
                        Player.COMMAND_PLAY_PAUSE,
                        Player.COMMAND_STOP,
                        Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                        Player.COMMAND_GET_TIMELINE,
                        Player.COMMAND_GET_METADATA
                    )
                    .build()
            } else {
                augmented
            }
        }

        override fun getAvailableCommands(): Player.Commands {
            return effectiveCommands(super.getAvailableCommands())
        }

        override fun isCommandAvailable(command: Int): Boolean {
            return when (command) {
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_STOP,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SET_SHUFFLE_MODE,
                Player.COMMAND_SET_REPEAT_MODE -> true
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_METADATA -> {
                    resolveTransitionTrack() != null || super.isCommandAvailable(command)
                }
                else -> super.isCommandAvailable(command)
            }
        }

        override fun getPlaybackState(): Int {
            return if (resolveTransitionTrack() != null) Player.STATE_BUFFERING else super.getPlaybackState()
        }

        override fun getPlayWhenReady(): Boolean {
            return if (resolveTransitionTrack() != null) true else super.getPlayWhenReady()
        }

        override fun isPlaying(): Boolean {
            return if (resolveTransitionTrack() != null) false else super.isPlaying()
        }

        override fun getMediaItemCount(): Int {
            return if (resolveTransitionTrack() != null) 1 else super.getMediaItemCount()
        }

        override fun getCurrentMediaItemIndex(): Int {
            return if (resolveTransitionTrack() != null) 0 else super.getCurrentMediaItemIndex()
        }

        override fun getCurrentPeriodIndex(): Int {
            return if (resolveTransitionTrack() != null) 0 else super.getCurrentPeriodIndex()
        }

        override fun getMediaItemAt(index: Int): MediaItem {
            val transition = resolveTransitionTrack()
            return if (transition != null && index == 0) {
                transition.toTransitionMediaItem()
            } else {
                super.getMediaItemAt(index)
            }
        }

        override fun getCurrentMediaItem(): MediaItem? {
            val transition = resolveTransitionTrack()
            return transition?.toTransitionMediaItem() ?: super.getCurrentMediaItem()
        }

        override fun getCurrentTimeline(): Timeline {
            val transition = resolveTransitionTrack()
            return transition?.toTransitionTimeline() ?: super.getCurrentTimeline()
        }

        override fun getDuration(): Long {
            val transition = resolveTransitionTrack()
            return if (transition != null) {
                transition.durationMs.takeIf { it > 0L } ?: C.TIME_UNSET
            } else {
                super.getDuration()
            }
        }

        override fun getCurrentPosition(): Long {
            return if (resolveTransitionTrack() != null) 0L else super.getCurrentPosition()
        }

        override fun getBufferedPosition(): Long {
            return if (resolveTransitionTrack() != null) 0L else super.getBufferedPosition()
        }

        override fun getContentPosition(): Long {
            return if (resolveTransitionTrack() != null) 0L else super.getContentPosition()
        }

        override fun getTotalBufferedDuration(): Long {
            return if (resolveTransitionTrack() != null) 0L else super.getTotalBufferedDuration()
        }

        override fun isCurrentMediaItemDynamic(): Boolean {
            return if (resolveTransitionTrack() != null) false else super.isCurrentMediaItemDynamic()
        }

        override fun isCurrentMediaItemLive(): Boolean {
            return if (resolveTransitionTrack() != null) false else super.isCurrentMediaItemLive()
        }

        override fun isCurrentMediaItemSeekable(): Boolean {
            return if (resolveTransitionTrack() != null) false else super.isCurrentMediaItemSeekable()
        }

        override fun hasNextMediaItem(): Boolean = true

        override fun hasPreviousMediaItem(): Boolean = true

        override fun seekToNext() {
            prepareSkipTransition(isNext = true)
            controller.skipToNext()
        }

        override fun seekToNextMediaItem() {
            prepareSkipTransition(isNext = true)
            controller.skipToNext()
        }

        override fun seekToPrevious() {
            if (super.getCurrentPosition() <= 3500L) {
                prepareSkipTransition(isNext = false)
            }
            controller.skipToPrevious()
        }

        override fun seekToPreviousMediaItem() {
            if (super.getCurrentPosition() <= 3500L) {
                prepareSkipTransition(isNext = false)
            }
            controller.skipToPrevious()
        }

        override fun play() {
            val state = controller.playbackState.value
            if (super.getMediaItemCount() == 0 && !state.isBuffering && state.currentTrack != null) {
                controller.togglePlayPause()
                return
            }
            super.play()
        }

        override fun setPlayWhenReady(playWhenReady: Boolean) {
            val state = controller.playbackState.value
            if (!playWhenReady && resolveTransitionTrack() != null && state.isBuffering) {
                pause()
                return
            }
            if (playWhenReady && super.getMediaItemCount() == 0 && !state.isBuffering && state.currentTrack != null) {
                controller.togglePlayPause()
                return
            }
            super.setPlayWhenReady(playWhenReady)
        }

        override fun pause() {
            if (resolveTransitionTrack() != null && controller.playbackState.value.isBuffering) {
                latchedTransitionTrack = null
                wasNotifiedInTransition = false
                controller.cancelActivePlaybackLoad()
                return
            }
            super.pause()
        }

        override fun seekTo(positionMs: Long) {
            val dur = duration.takeIf { it > 0L && it != C.TIME_UNSET }
            val clamped = if (dur != null) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
            controller.seekTo(clamped)
        }

        override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
            val dur = duration.takeIf { it > 0L && it != C.TIME_UNSET }
            val clamped = if (dur != null) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
            if (mediaItemCount > 0 && mediaItemIndex == currentMediaItemIndex) {
                controller.seekTo(clamped)
            } else {
                super.seekTo(mediaItemIndex, clamped)
            }
        }

        override fun seekForward() {
            val increment = seekForwardIncrement.takeIf { it > 0L } ?: 10_000L
            seekTo(currentPosition + increment)
        }

        override fun seekBack() {
            val increment = seekBackIncrement.takeIf { it > 0L } ?: 10_000L
            seekTo((currentPosition - increment).coerceAtLeast(0L))
        }

        override fun getShuffleModeEnabled(): Boolean = controller.playbackState.value.shuffleEnabled

        override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
            lastSyncedShuffle = shuffleModeEnabled
            controller.setShuffleEnabled(shuffleModeEnabled)
            listenerWrappers.keys.toList().forEach {
                it.onShuffleModeEnabledChanged(shuffleModeEnabled)
            }
        }

        override fun getRepeatMode(): Int = mapRepeatToPlayer(controller.playbackState.value.repeatMode)

        override fun setRepeatMode(repeatMode: Int) {
            val mapped = mapPlayerToRepeat(repeatMode)
            lastSyncedRepeat = mapped
            controller.setRepeatMode(mapped)
            val normalizedPlayerMode = mapRepeatToPlayer(mapped)
            listenerWrappers.keys.toList().forEach {
                it.onRepeatModeChanged(normalizedPlayerMode)
            }
        }

        override fun stop() {
            latchedTransitionTrack = null
            wasNotifiedInTransition = false
            controller.stopPlayback()
        }

        override fun addListener(listener: Player.Listener) {
            val wrapper = object : Player.Listener {
                override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                    listener.onAvailableCommandsChanged(effectiveCommands(availableCommands))
                }

                override fun onEvents(player: Player, events: Player.Events) {
                    listener.onEvents(this@LyricsForwardingPlayer, events)
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    val effectiveIsPlaying = if (resolveTransitionTrack() != null) false else isPlaying
                    listener.onIsPlayingChanged(effectiveIsPlaying)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    val effectiveState = if (resolveTransitionTrack() != null) {
                        Player.STATE_BUFFERING
                    } else {
                        playbackState
                    }
                    listener.onPlaybackStateChanged(effectiveState)
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    val effectivePlayWhenReady = if (resolveTransitionTrack() != null) true else playWhenReady
                    listener.onPlayWhenReadyChanged(effectivePlayWhenReady, reason)
                }

                override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                    val transition = resolveTransitionTrack()
                    val effectiveTimeline = transition?.toTransitionTimeline() ?: timeline
                    listener.onTimelineChanged(effectiveTimeline, reason)
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    val transition = resolveTransitionTrack()
                    val effectiveItem = transition?.toTransitionMediaItem() ?: mediaItem
                    listener.onMediaItemTransition(effectiveItem, reason)
                }

                override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                    listener.onMediaMetadataChanged(this@LyricsForwardingPlayer.mediaMetadata)
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int
                ) {
                    val transition = resolveTransitionTrack()
                    if (transition != null) {
                        val item = transition.toTransitionMediaItem()
                        val patchedNew = Player.PositionInfo(
                            newPosition.windowUid ?: item.mediaId,
                            0,
                            item,
                            newPosition.periodUid ?: item.mediaId,
                            0,
                            0L,
                            0L,
                            C.INDEX_UNSET,
                            C.INDEX_UNSET
                        )
                        listener.onPositionDiscontinuity(oldPosition, patchedNew, reason)
                    } else {
                        listener.onPositionDiscontinuity(oldPosition, newPosition, reason)
                    }
                }
            }
            listenerWrappers[listener] = wrapper
            super.addListener(wrapper)
        }

        override fun removeListener(listener: Player.Listener) {
            val wrapper = listenerWrappers.remove(listener)
            super.removeListener(wrapper ?: listener)
        }

        override fun getMediaMetadata(): MediaMetadata {
            val transition = resolveTransitionTrack()
            if (transition != null) {
                return transition.toTransitionMediaMetadata()
            }
            val base = super.getMediaMetadata()
            val lyric = currentLyricLine
            return if (showLyricsOnLockScreen && !lyric.isNullOrBlank()) {
                base.buildUpon()
                    .setSubtitle("♪ $lyric")
                    .build()
            } else {
                base
            }
        }
    }

    private fun Track.toTransitionMediaMetadata(): MediaMetadata {
        val artUri = artworkUri?.takeIf { it.isNotBlank() }?.let { raw ->
            if (raw.startsWith("/")) Uri.fromFile(File(raw)) else Uri.parse(raw)
        }
        return MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setAlbumTitle(album)
            .setArtworkUri(artUri)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .build()
    }

    private fun Track.toTransitionMediaItem(): MediaItem {
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(toTransitionMediaMetadata())
            .build()
    }

    private fun Track.toTransitionTimeline(): Timeline {
        val item = toTransitionMediaItem()
        val durationUs = if (durationMs > 0L) durationMs * 1_000L else C.TIME_UNSET
        return SinglePeriodTimeline(
            durationUs,
            /* isSeekable = */ false,
            /* isDynamic = */ false,
            /* useLiveConfiguration = */ false,
            /* manifest = */ null,
            item
        )
    }

    private data class ResolvedExternalBatch(
        val mediaItems: List<MediaItem>,
        val startIndex: Int,
        val startPositionMs: Long
    )

    private inner class LibraryCallback : MediaLibrarySession.Callback {

        private fun rootFolders(): List<MediaItem> = listOf(
            browsableItem(NODE_LIBRARY, "Thư viện nhạc", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
            browsableItem(NODE_ARTISTS, "Nghệ sĩ", MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS),
            browsableItem(NODE_ALBUMS, "Album", MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS),
            browsableItem(NODE_PLAYLISTS, "Playlist", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
            browsableItem(NODE_FAVORITES, "Yêu thích", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
            browsableItem(NODE_QUEUE, "Hàng đợi", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
        )

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val playerCommands = augmentAvailableCommands(
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
            )
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailablePlayerCommands(playerCommands)
                .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS)
                .build()
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val root = browsableItem(ROOT_ID, "Music Player", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            return Futures.immediateFuture(LibraryResult.ofItem(root, params))
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> {
            when (mediaId) {
                ROOT_ID -> return Futures.immediateFuture(
                    LibraryResult.ofItem(
                        browsableItem(ROOT_ID, "Music Player", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
                        null
                    )
                )
                NODE_LIBRARY, NODE_ARTISTS, NODE_ALBUMS, NODE_PLAYLISTS, NODE_FAVORITES, NODE_QUEUE -> {
                    val match = rootFolders().first { it.mediaId == mediaId }
                    return Futures.immediateFuture(LibraryResult.ofItem(match, null))
                }
            }
            if (mediaId.startsWith(ARTIST_PREFIX)) {
                val artist = mediaId.removePrefix(ARTIST_PREFIX)
                return Futures.immediateFuture(
                    LibraryResult.ofItem(browsableItem(mediaId, artist, MediaMetadata.MEDIA_TYPE_ARTIST), null)
                )
            }
            if (mediaId.startsWith(ALBUM_PREFIX)) {
                val album = mediaId.removePrefix(ALBUM_PREFIX)
                return Futures.immediateFuture(
                    LibraryResult.ofItem(browsableItem(mediaId, album, MediaMetadata.MEDIA_TYPE_ALBUM), null)
                )
            }

            val app = application as MusicPlayerApplication
            val future = SettableFuture.create<LibraryResult<MediaItem>>()
            serviceScope.launch(Dispatchers.IO) {
                try {
                    if (mediaId.startsWith(PLAYLIST_PREFIX)) {
                        val playlistId = mediaId.removePrefix(PLAYLIST_PREFIX)
                        val entity = app.container.database.playlistDao().getPlaylistById(playlistId)
                        if (entity == null) {
                            future.set(
                                LibraryResult.ofError(
                                    SessionError(SessionError.ERROR_BAD_VALUE, "Không tìm thấy playlist")
                                )
                            )
                        } else {
                            val count = app.container.database.playlistDao().countTracksInPlaylist(playlistId)
                            future.set(LibraryResult.ofItem(entity.toDomain(count).toBrowseMediaItem(), null))
                        }
                        return@launch
                    }

                    val track = app.container.database.trackDao().getTrackById(mediaId)?.toDomain()
                    if (track != null) {
                        future.set(LibraryResult.ofItem(track.toBrowseMediaItem(), null))
                    } else {
                        future.set(
                            LibraryResult.ofError(
                                SessionError(SessionError.ERROR_BAD_VALUE, "Không tìm thấy bài hát")
                            )
                        )
                    }
                } catch (t: Throwable) {
                    future.set(
                        LibraryResult.ofError(
                            SessionError(SessionError.ERROR_IO, t.message ?: "Lỗi đọc thư viện")
                        )
                    )
                }
            }
            return future
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            if (parentId == ROOT_ID) {
                val paged = paginate(rootFolders(), page, pageSize)
                return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(paged), params))
            }
            val app = application as MusicPlayerApplication
            val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            serviceScope.launch(Dispatchers.IO) {
                try {
                    val items: List<MediaItem> = when {
                        parentId == NODE_QUEUE -> {
                            app.container.playerController.playbackState.value.queue
                                .map { it.toBrowseMediaItem() }
                        }
                        parentId == NODE_PLAYLISTS -> {
                            app.container.playlistAndSmartMixManager.playlists.first()
                                .map { it.toBrowseMediaItem() }
                        }
                        parentId.startsWith(PLAYLIST_PREFIX) -> {
                            val playlistId = parentId.removePrefix(PLAYLIST_PREFIX)
                            app.container.database.playlistDao()
                                .getTracksForPlaylistOnce(playlistId)
                                .map { it.toDomain().toBrowseMediaItem() }
                        }
                        parentId == NODE_FAVORITES -> {
                            app.container.database.trackDao()
                                .observeFavorites()
                                .first()
                                .map { it.toDomain().toBrowseMediaItem() }
                        }
                        else -> {
                            val allTracks = app.container.database.trackDao()
                                .getAllTracksOnce()
                                .map { it.toDomain() }
                            when {
                                parentId == NODE_LIBRARY -> allTracks.map { it.toBrowseMediaItem() }
                                parentId == NODE_ARTISTS -> allTracks
                                    .groupBy { it.telegramTopicName ?: it.artist }
                                    .keys
                                    .map { artist ->
                                        browsableItem(
                                            "$ARTIST_PREFIX$artist",
                                            artist,
                                            MediaMetadata.MEDIA_TYPE_ARTIST
                                        )
                                    }
                                parentId == NODE_ALBUMS -> allTracks
                                    .groupBy { it.album }
                                    .keys
                                    .map { album ->
                                        browsableItem(
                                            "$ALBUM_PREFIX$album",
                                            album,
                                            MediaMetadata.MEDIA_TYPE_ALBUM
                                        )
                                    }
                                parentId.startsWith(ARTIST_PREFIX) -> {
                                    val target = parentId.removePrefix(ARTIST_PREFIX)
                                    allTracks
                                        .filter { (it.telegramTopicName ?: it.artist) == target }
                                        .map { it.toBrowseMediaItem() }
                                }
                                parentId.startsWith(ALBUM_PREFIX) -> {
                                    val target = parentId.removePrefix(ALBUM_PREFIX)
                                    allTracks
                                        .filter { it.album == target }
                                        .map { it.toBrowseMediaItem() }
                                }
                                else -> emptyList()
                            }
                        }
                    }
                    val paged = paginate(items, page, pageSize)
                    future.set(LibraryResult.ofItemList(ImmutableList.copyOf(paged), params))
                } catch (t: Throwable) {
                    future.set(errorResult(SessionError(SessionError.ERROR_IO, t.message ?: "Lỗi tải danh mục"), params))
                }
            }
            return future
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<Void>> {
            val app = application as MusicPlayerApplication
            val future = SettableFuture.create<LibraryResult<Void>>()
            serviceScope.launch(Dispatchers.IO) {
                try {
                    val count = findMatchingTracks(app, query).size
                    session.notifySearchResultChanged(browser, query, count, params)
                    future.set(LibraryResult.ofVoid(params))
                } catch (t: Throwable) {
                    future.set(errorResult(SessionError(SessionError.ERROR_IO, t.message ?: "Lỗi tìm kiếm"), params))
                }
            }
            return future
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val app = application as MusicPlayerApplication
            val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            serviceScope.launch(Dispatchers.IO) {
                try {
                    val matched = findMatchingTracks(app, query).map { it.toBrowseMediaItem() }
                    val paged = paginate(matched, page, pageSize)
                    future.set(LibraryResult.ofItemList(ImmutableList.copyOf(paged), params))
                } catch (t: Throwable) {
                    future.set(errorResult(SessionError(SessionError.ERROR_IO, t.message ?: "Lỗi lấy kết quả tìm kiếm"), params))
                }
            }
            return future
        }

        private fun <V : Any> errorResult(error: SessionError, params: LibraryParams?): LibraryResult<V> {
            return if (params != null) {
                LibraryResult.ofError<V>(error, params)
            } else {
                LibraryResult.ofError<V>(error)
            }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<MutableList<MediaItem>> {
            val future = SettableFuture.create<MutableList<MediaItem>>()
            resolveMediaItemsAsync(
                mediaItemsSnapshot = mediaItems.toList(),
                startIndex = 0,
                startPositionMs = 0L,
                isReplacingQueue = false
            ) { result ->
                result.onSuccess { batch ->
                    future.set(batch.mediaItems.toMutableList())
                }.onFailure { err ->
                    future.setException(err)
                }
            }
            return future
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            resolveMediaItemsAsync(
                mediaItemsSnapshot = mediaItems.toList(),
                startIndex = startIndex,
                startPositionMs = startPositionMs,
                isReplacingQueue = true
            ) { result ->
                result.onSuccess { batch ->
                    future.set(
                        MediaSession.MediaItemsWithStartPosition(
                            batch.mediaItems,
                            batch.startIndex,
                            batch.startPositionMs
                        )
                    )
                }.onFailure { err ->
                    future.setException(err)
                }
            }
            return future
        }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            val app = application as MusicPlayerApplication
            val trackDao = app.container.database.trackDao()
            val playerController = app.container.playerController
            val settingsDataStore = app.container.settingsDataStore

            serviceScope.launch(Dispatchers.IO) {
                try {
                    val allTracks = trackDao.getAllTracksOnce().map { it.toDomain() }
                    val resumeTracks = VoicePlaybackResolver.resolveResumeTracks(
                        libraryTracks = allTracks,
                        playerController = playerController,
                        settingsDataStore = settingsDataStore
                    )
                    if (resumeTracks.isEmpty()) {
                        future.setException(IllegalStateException("Chưa có bài hát nào để tiếp tục phát"))
                        return@launch
                    }
                    val savedPos = playerController.playbackProgress.value.positionMs
                        .takeIf { it > 0L }
                        ?: settingsDataStore.preferencesFlow.first().lastPositionMs
                    resolveMediaItemsAsync(
                        mediaItemsSnapshot = resumeTracks.take(10).map { it.toBrowseMediaItem() },
                        startIndex = 0,
                        startPositionMs = savedPos.coerceAtLeast(0L),
                        isReplacingQueue = true
                    ) { res ->
                        res.onSuccess { batch ->
                            future.set(
                                MediaSession.MediaItemsWithStartPosition(
                                    batch.mediaItems,
                                    batch.startIndex,
                                    batch.startPositionMs
                                )
                            )
                        }.onFailure { err ->
                            future.setException(err)
                        }
                    }
                } catch (t: Throwable) {
                    future.setException(t)
                }
            }
            return future
        }

        private suspend fun findMatchingTracks(app: MusicPlayerApplication, query: String): List<Track> {
            if (query.isBlank()) return emptyList()
            val allTracks = app.container.database.trackDao().getAllTracksOnce().map { it.toDomain() }
            return VoicePlaybackResolver.rankLibraryMatches(
                request = VoicePlaybackRequest(query = query),
                libraryTracks = allTracks
            )
        }

        private fun resolveMediaItemsAsync(
            mediaItemsSnapshot: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
            isReplacingQueue: Boolean,
            onComplete: (Result<ResolvedExternalBatch>) -> Unit
        ) {
            val app = application as MusicPlayerApplication
            val db = app.container.database
            val trackDao = db.trackDao()
            val playlistDao = db.playlistDao()
            val playerController = app.container.playerController
            val logger = app.container.activityLogger

            serviceScope.launch(Dispatchers.IO) {
                try {
                    if (mediaItemsSnapshot.isEmpty()) {
                        onComplete(Result.success(ResolvedExternalBatch(emptyList(), 0, 0L)))
                        return@launch
                    }

                    val directIds = mediaItemsSnapshot
                        .map { it.mediaId }
                        .filter { it.isNotBlank() && !it.startsWith(PLAYLIST_PREFIX) && it != NODE_FAVORITES && it != NODE_QUEUE }
                        .distinct()
                    val byId = if (directIds.isEmpty()) {
                        emptyMap()
                    } else {
                        trackDao.getTracksByIds(directIds).associate { it.id to it.toDomain() }
                    }

                    val candidates = mutableListOf<Pair<MediaItem, Track?>>()
                    var expandedStartIdx = if (startIndex == C.INDEX_UNSET || startIndex < 0) 0 else startIndex

                    mediaItemsSnapshot.forEachIndexed { originalIdx, item ->
                        if (originalIdx == expandedStartIdx) {
                            expandedStartIdx = candidates.size
                        }
                        val track = byId[item.mediaId]
                        when {
                            track != null -> candidates += item to track
                            item.mediaId.startsWith(PLAYLIST_PREFIX) -> {
                                val playlistTracks = playlistDao
                                    .getTracksForPlaylistOnce(item.mediaId.removePrefix(PLAYLIST_PREFIX))
                                    .map { it.toDomain() }
                                playlistTracks.forEach { t -> candidates += t.toBrowseMediaItem() to t }
                            }
                            item.mediaId == NODE_FAVORITES -> {
                                trackDao.observeFavorites().first()
                                    .map { it.toDomain() }
                                    .forEach { t -> candidates += t.toBrowseMediaItem() to t }
                            }
                            item.mediaId == NODE_QUEUE -> {
                                playerController.playbackState.value.queue
                                    .forEach { t -> candidates += t.toBrowseMediaItem() to t }
                            }
                            item.mediaId.isBlank() -> {
                                val voiceReq = VoicePlaybackResolver.extractFromMediaItem(item)
                                if (voiceReq != null) {
                                    when (val voiceRes = VoicePlaybackResolver.resolveTracksForVoiceRequest(
                                        request = voiceReq,
                                        trackDao = trackDao,
                                        playerController = playerController,
                                        settingsDataStore = app.container.settingsDataStore,
                                        youTubeRepository = app.container.youTubeMusicRepository
                                    )) {
                                        is VoiceResolutionResult.Matched -> {
                                            voiceRes.tracks.take(20).forEach { t ->
                                                candidates += t.toBrowseMediaItem() to t
                                            }
                                        }
                                        is VoiceResolutionResult.NotFound -> Unit
                                    }
                                } else {
                                    candidates += item to null
                                }
                            }
                            else -> candidates += item to null
                        }
                    }

                    if (candidates.isEmpty()) {
                        onComplete(Result.failure(IllegalStateException("Không tìm thấy bài hát phù hợp để phát")))
                        return@launch
                    }

                    val priorityIdx = expandedStartIdx.coerceIn(0, candidates.lastIndex)
                    val orderedIndices = buildList {
                        add(priorityIdx)
                        for (i in candidates.indices) {
                            if (i != priorityIdx) add(i)
                        }
                    }

                    val resolvedItemsByPos = arrayOfNulls<MediaItem>(candidates.size)
                    val resolvedTracksByPos = arrayOfNulls<Track>(candidates.size)
                    var liveYouTubeCount = 0

                    for (idx in orderedIndices) {
                        val (rawItem, track) = candidates[idx]
                        if (track == null) {
                            val rawUri = rawItem.localConfiguration?.uri?.toString()
                            if (!rawUri.isNullOrBlank() && !isUnplayableWatchUrl(rawUri)) {
                                resolvedItemsByPos[idx] = rawItem
                            }
                            continue
                        }

                        val needsLiveYouTube = track.source == MusicSource.YOUTUBE_MUSIC &&
                            !hasLocalOrCachedFile(app, track)
                        if (needsLiveYouTube && liveYouTubeCount >= MAX_LIVE_YOUTUBE_RESOLUTIONS_PER_BATCH) {
                            continue
                        }
                        if (needsLiveYouTube) {
                            liveYouTubeCount++
                        }

                        val timeoutMs = if (needsLiveYouTube) EXTERNAL_RESOLVE_TIMEOUT_MS else 15_000L
                        val resolution = withTimeoutOrNull(timeoutMs) {
                            playerController.resolvePlayableMediaForExternal(track)
                        }
                        val resolvedMedia = resolution?.getOrNull()
                        if (resolvedMedia == null) {
                            val errMsg = resolution?.exceptionOrNull()?.message ?: "Hết thời gian hoặc lỗi nguồn phát"
                            logger.log(
                                "AUTO",
                                "WARN",
                                "Android Auto bỏ qua '${track.title}' (${track.source.labelVi}): $errMsg"
                            )
                            continue
                        }
                        if (isUnplayableWatchUrl(resolvedMedia.uri)) {
                            logger.log(
                                "AUTO",
                                "WARN",
                                "Android Auto bỏ qua '${track.title}' vì URL chưa phân giải thành luồng âm thanh"
                            )
                            continue
                        }

                        resolvedTracksByPos[idx] = resolvedMedia.updatedTrack
                        resolvedItemsByPos[idx] = playerController.buildMediaItem(
                            resolvedMedia.updatedTrack,
                            resolvedMedia.uri,
                            resolvedMedia.mimeType
                        )
                    }

                    val finalMediaItems = mutableListOf<MediaItem>()
                    val finalTracks = mutableListOf<Track>()
                    var resolvedStartIndex = 0
                    for (idx in candidates.indices) {
                        val built = resolvedItemsByPos[idx] ?: continue
                        if (idx == priorityIdx) {
                            resolvedStartIndex = finalMediaItems.size
                        }
                        finalMediaItems += built
                        resolvedTracksByPos[idx]?.let { finalTracks += it }
                    }

                    if (finalMediaItems.isEmpty()) {
                        onComplete(
                            Result.failure(
                                IllegalStateException("Không thể phát bài hát đã chọn (cần đăng nhập hoặc kiểm tra mạng)")
                            )
                        )
                        return@launch
                    }

                    val safeStartPos = if (startPositionMs == C.TIME_UNSET || startPositionMs < 0L) 0L else startPositionMs
                    if (finalTracks.isNotEmpty()) {
                        playerController.syncExternalPlaybackSelection(
                            tracks = finalTracks,
                            startIndex = resolvedStartIndex.coerceIn(0, finalTracks.lastIndex),
                            startPositionMs = safeStartPos,
                            append = !isReplacingQueue
                        )
                    }

                    onComplete(
                        Result.success(
                            ResolvedExternalBatch(
                                mediaItems = finalMediaItems,
                                startIndex = resolvedStartIndex.coerceIn(0, finalMediaItems.lastIndex),
                                startPositionMs = safeStartPos
                            )
                        )
                    )
                } catch (t: Throwable) {
                    onComplete(Result.failure(t))
                }
            }
        }

        private suspend fun hasLocalOrCachedFile(app: MusicPlayerApplication, track: Track): Boolean {
            val local = track.localPath
            if (!local.isNullOrBlank()) {
                if (local.startsWith("content://")) return true
                val file = if (local.startsWith("file://")) Uri.parse(local).path?.let(::File) else File(local)
                if (file != null && file.exists() && file.length() > 1024L) return true
            }
            val videoId = track.youtubeVideoId ?: track.streamUri ?: return false
            return app.container.cacheManager.findValidCachedYouTubeFile(videoId) != null
        }

        private fun isUnplayableWatchUrl(uri: String): Boolean {
            val lower = uri.lowercase()
            return (lower.startsWith("http://") || lower.startsWith("https://")) &&
                (lower.contains("youtube.com/watch") || lower.contains("music.youtube.com/watch") || lower.contains("youtu.be/"))
        }
    }

    private fun browsableItem(
        id: String,
        title: String,
        type: Int,
        subtitle: String? = null,
        artworkUri: Uri? = null
    ): MediaItem {
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .apply {
                        if (!subtitle.isNullOrBlank()) setSubtitle(subtitle)
                        if (artworkUri != null) setArtworkUri(artworkUri)
                    }
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(type)
                    .build()
            )
            .build()
    }

    private fun PlaylistItem.toBrowseMediaItem(): MediaItem {
        val artUri = artworkUri?.takeIf { it.isNotBlank() }?.let { raw ->
            if (raw.startsWith("/")) Uri.fromFile(File(raw)) else Uri.parse(raw)
        }
        return browsableItem(
            id = "$PLAYLIST_PREFIX$id",
            title = name,
            type = MediaMetadata.MEDIA_TYPE_PLAYLIST,
            subtitle = "$trackCount bài hát",
            artworkUri = artUri
        )
    }

    private fun Track.toBrowseMediaItem(): MediaItem {
        val artUri = artworkUri?.takeIf { it.isNotBlank() }?.let { raw ->
            if (raw.startsWith("/")) Uri.fromFile(File(raw)) else Uri.parse(raw)
        }
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .setAlbumTitle(album)
                    .setArtworkUri(artUri)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build()
            )
            .build()
    }
}
