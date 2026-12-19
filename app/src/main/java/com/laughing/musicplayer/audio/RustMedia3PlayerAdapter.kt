package com.laughing.musicplayer.audio

import android.net.Uri
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.laughing.musicplayer.core.model.RepeatMode
import com.laughing.musicplayer.core.model.Track
import java.io.File

/**
 * Media3 [Player] adapter backed by [RustAudioEngineController] + [DualPlayerCrossfadeController],
 * allowing `MusicLibraryService` (`MediaLibrarySession`, notifications, lock screen, Android Auto,
 * Bluetooth AVRCP) to interact uniformly when the Rust audio engine is active.
 */
@UnstableApi
class RustMedia3PlayerAdapter(
    looper: Looper,
    private val audioAttributes: AudioAttributes,
    private val onPlayRequested: () -> Unit,
    private val onPauseRequested: () -> Unit,
    private val onStopRequested: () -> Unit,
    private val onSeekRequested: (Long) -> Unit,
    private val onNextRequested: () -> Unit,
    private val onPreviousRequested: () -> Unit,
    private val onRepeatModeRequested: (Int) -> Unit,
    private val onShuffleModeRequested: (Boolean) -> Unit
) : SimpleBasePlayer(looper) {

    @Volatile
    private var snapshotState: PlaybackState = PlaybackState()

    @Volatile
    private var snapshotPosMs: Long = 0L

    @Volatile
    private var snapshotDurationMs: Long = 0L

    @Volatile
    private var snapshotVolume: Float = 1f

    @Volatile
    private var snapshotPlayWhenReady: Boolean = false

    fun updateFromController(
        state: PlaybackState,
        positionMs: Long,
        durationMs: Long,
        playWhenReady: Boolean,
        volume: Float = snapshotVolume
    ) {
        snapshotState = state
        snapshotPosMs = positionMs.coerceAtLeast(0L)
        snapshotDurationMs = durationMs.coerceAtLeast(0L)
        snapshotPlayWhenReady = playWhenReady
        snapshotVolume = volume.coerceIn(0f, 1f)
        invalidateState()
    }

    override fun getState(): State {
        val st = snapshotState
        val track = st.currentTrack
        val mappedPlaybackState = when {
            track == null -> Player.STATE_IDLE
            st.isBuffering -> Player.STATE_BUFFERING
            else -> Player.STATE_READY
        }
        val canSeek = st.seekSupported && snapshotDurationMs > 0L
        val commandsBuilder = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_STOP,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SET_SHUFFLE_MODE,
                Player.COMMAND_SET_REPEAT_MODE,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_SET_VOLUME
            )
        if (canSeek) {
            commandsBuilder.addAll(
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD
            )
        }
        val commands = commandsBuilder.build()

        val repeat = when (st.repeatMode) {
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
        }

        val builder = State.Builder()
            .setAvailableCommands(commands)
            .setPlaybackState(mappedPlaybackState)
            .setPlayWhenReady(
                snapshotPlayWhenReady || st.isPlaying || st.isBuffering,
                Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
            )
            .setRepeatMode(repeat)
            .setShuffleModeEnabled(st.shuffleEnabled)
            .setAudioAttributes(audioAttributes)
            .setVolume(snapshotVolume)
            .setContentPositionMs(snapshotPosMs)

        if (track != null) {
            val item = track.toMediaItem()
            val durUs = if (snapshotDurationMs > 0L) snapshotDurationMs * 1_000L else C.TIME_UNSET
            val itemData = MediaItemData.Builder(track.id)
                .setMediaItem(item)
                .setMediaMetadata(item.mediaMetadata)
                .setDurationUs(durUs)
                .setIsSeekable(canSeek)
                .build()
            builder.setPlaylist(listOf(itemData))
            builder.setCurrentMediaItemIndex(0)
        } else {
            builder.setPlaylist(emptyList())
            builder.setCurrentMediaItemIndex(C.INDEX_UNSET)
        }

        return builder.build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) {
            onPlayRequested()
        } else {
            onPauseRequested()
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int
    ): ListenableFuture<*> {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> onNextRequested()
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> onPreviousRequested()
            else -> onSeekRequested(positionMs.coerceAtLeast(0L))
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        onStopRequested()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        onRepeatModeRequested(repeatMode)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        onShuffleModeRequested(shuffleModeEnabled)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetVolume(volume: Float): ListenableFuture<*> {
        snapshotVolume = volume.coerceIn(0f, 1f)
        return Futures.immediateVoidFuture()
    }

    private fun Track.toMediaItem(): MediaItem {
        val artUri = artworkUri?.takeIf { it.isNotBlank() }?.let { raw ->
            if (raw.startsWith("/")) Uri.fromFile(File(raw)) else Uri.parse(raw)
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setAlbumTitle(album)
            .setArtworkUri(artUri)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .build()
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(metadata)
            .build()
    }
}
