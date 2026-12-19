package com.laughing.musicplayer.ui.screens

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.laughing.musicplayer.ui.components.AppleAlertDialog
import com.laughing.musicplayer.ui.components.AppleModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.laughing.musicplayer.R
import com.laughing.musicplayer.audio.PlaybackProgress
import com.laughing.musicplayer.audio.PlaybackState
import com.laughing.musicplayer.core.model.DownloadStatus
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.RepeatMode
import com.laughing.musicplayer.core.model.SleepTimerMode
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.model.LyricLine
import com.laughing.musicplayer.data.storage.AudioTagEditRequest
import com.laughing.musicplayer.data.storage.AudioTagEditResult
import com.laughing.musicplayer.ui.components.AddToPlaylistDialog
import com.laughing.musicplayer.ui.components.AdvancedQueueSheet
import com.laughing.musicplayer.ui.components.AlbumArtworkManagerSheet
import com.laughing.musicplayer.ui.components.ArtworkImage
import com.laughing.musicplayer.ui.components.AudioQualityBadge
import com.laughing.musicplayer.ui.components.CastPickerSheet
import com.laughing.musicplayer.ui.components.EditTagsSheet
import com.laughing.musicplayer.ui.components.ImmersivePlayerOverlay
import com.laughing.musicplayer.ui.components.NowPlayingMoreSheet
import com.laughing.musicplayer.ui.components.SleepModeSheet
import com.laughing.musicplayer.ui.components.SleepTimerAppleSheet
import com.laughing.musicplayer.ui.components.TrackInfoSheet
import com.laughing.musicplayer.ui.components.formatDurationMs
import com.laughing.musicplayer.ui.theme.AppleMotion
import com.laughing.musicplayer.ui.theme.ArtworkEffectsCache
import com.laughing.musicplayer.ui.theme.LiquidGlassBase
import com.laughing.musicplayer.ui.theme.LocalLiquidGlassPalette
import com.laughing.musicplayer.ui.theme.LocalMusicPlayerColors
import com.laughing.musicplayer.ui.theme.applePressScale
import com.laughing.musicplayer.ui.theme.rememberReducedMotionEnabled
import com.laughing.musicplayer.ui.viewmodel.LyricsUiState
import com.laughing.musicplayer.ui.viewmodel.MusicPlayerViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingSheet(
    viewModel: MusicPlayerViewModel,
    onDismiss: () -> Unit,
    onOpenEqualizer: () -> Unit,
    artworkSharedModifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colors = LocalMusicPlayerColors.current
    val palette = LocalLiquidGlassPalette.current
    val reducedMotion = rememberReducedMotionEnabled()
    val playback by viewModel.playbackState.collectAsStateWithLifecycle()
    val liquidArtwork by viewModel.liquidGlassArtwork.collectAsStateWithLifecycle()
    val resolvedCurrentTrack by viewModel.currentResolvedTrack.collectAsStateWithLifecycle()
    val lyricsState by viewModel.lyricsState.collectAsStateWithLifecycle()
    val castState by viewModel.castUiState.collectAsStateWithLifecycle()
    val sleepCalmLockEnabled by viewModel.sleepCalmLockEnabled.collectAsStateWithLifecycle()
    val trackTechnicalInfo by viewModel.trackTechnicalInfo.collectAsStateWithLifecycle()
    val isSavingTags by viewModel.isSavingTrackTags.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val layoutConfig by viewModel.layoutConfig.collectAsStateWithLifecycle()
    val rawTrack = playback.currentTrack ?: return
    val track = resolvedCurrentTrack?.takeIf { it.id == rawTrack.id } ?: rawTrack

    var showLyricsView by rememberSaveable { mutableStateOf(false) }
    var showImmersiveMode by rememberSaveable { mutableStateOf(false) }
    var showQueueSheet by rememberSaveable { mutableStateOf(false) }
    var showMoreSheet by rememberSaveable { mutableStateOf(false) }
    var showSleepTimerSheet by remember { mutableStateOf(false) }
    var showTrackInfoSheet by remember { mutableStateOf(false) }
    var showSleepModeSheet by remember { mutableStateOf(false) }
    var showEditTagsSheet by remember { mutableStateOf(false) }
    var showCastPickerSheet by remember { mutableStateOf(false) }
    var showLyricsSearchDialog by remember { mutableStateOf(false) }
    var showAddToPlaylistDialog by remember { mutableStateOf(false) }
    var showArtworkManagerSheet by remember { mutableStateOf(false) }
    var pendingTagEditRetry by remember { mutableStateOf<Pair<Track, AudioTagEditRequest>?>(null) }

    val tagWritePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { activityResult ->
        val pending = pendingTagEditRetry
        pendingTagEditRetry = null
        if (activityResult.resultCode == Activity.RESULT_OK && pending != null) {
            viewModel.saveOfflineTrackTags(pending.first, pending.second) { retryResult ->
                if (retryResult is AudioTagEditResult.Success) {
                    showEditTagsSheet = false
                }
            }
        } else if (pending != null) {
            viewModel.postStatusMessage("Chưa cấp quyền ghi tệp âm thanh")
        }
    }

    BackHandler(enabled = true) {
        when {
            sleepCalmLockEnabled -> viewModel.postStatusMessage("Nhấn giữ nút Mở khóa 1.5 giây để tắt Chế độ ngủ dịu mắt")
            showAddToPlaylistDialog -> showAddToPlaylistDialog = false
            showArtworkManagerSheet -> showArtworkManagerSheet = false
            showCastPickerSheet -> showCastPickerSheet = false
            showEditTagsSheet -> showEditTagsSheet = false
            showSleepModeSheet -> showSleepModeSheet = false
            showTrackInfoSheet -> showTrackInfoSheet = false
            showSleepTimerSheet -> showSleepTimerSheet = false
            showMoreSheet -> showMoreSheet = false
            showQueueSheet -> showQueueSheet = false
            showImmersiveMode -> showImmersiveMode = false
            else -> onDismiss()
        }
    }

    DisposableEffect(showCastPickerSheet) {
        if (showCastPickerSheet) {
            viewModel.startCastDiscovery()
        }
        onDispose {
            if (showCastPickerSheet) {
                viewModel.stopCastDiscovery()
            }
        }
    }

    val artworkScale by animateFloatAsState(
        targetValue = if (reducedMotion || playback.isPlaying) 1.0f else 0.90f,
        animationSpec = if (reducedMotion) AppleMotion.mediaSpec(true) else spring(dampingRatio = 0.72f),
        label = "art_scale"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(LiquidGlassBase)
            .testTag("now_playing_sheet")
    ) {
        // Pre-blurred cached artwork backdrop for smooth 120fps transitions
        val defaultBlurred by produceState<ImageBitmap?>(initialValue = null) {
            value = ArtworkEffectsCache.getDefaultBlurredArtwork(
                context,
                R.drawable.img_default_artwork_1794853244685
            )
        }
        val displayBlurred = liquidArtwork ?: defaultBlurred
        Crossfade(
            targetState = displayBlurred,
            animationSpec = tween(durationMillis = if (reducedMotion) 0 else 360),
            label = "now_playing_blurred_bg"
        ) { bmp ->
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            palette.dominant.copy(alpha = 0.78f),
                            palette.muted.copy(alpha = 0.85f),
                            LiquidGlassBase.copy(alpha = 0.94f)
                        )
                    )
                )
        )

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 10.dp)
        ) {
            val isLandscapeSplit = maxWidth > maxHeight && (maxWidth >= 560.dp || maxHeight < 500.dp)
            val isCompactLandscape = isLandscapeSplit && maxHeight < 420.dp

            val topHeader: @Composable () -> Unit = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Thu gọn", tint = Color.White)
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = track.source.labelVi.uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.80f)
                        )
                        val spec = buildString {
                            append(track.format.extension.uppercase())
                            if (track.bitrateKbps > 0) append(" • ${track.bitrateKbps} kbps")
                            if (track.bitDepth != null) append(" • ${track.bitDepth}-bit")
                        }
                        Text(text = spec, style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.60f))
                    }
                    val timerOrSleepActive = playback.sleepTimerMode != SleepTimerMode.OFF || sleepCalmLockEnabled
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { showImmersiveMode = true },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("now_playing_immersive_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Fullscreen,
                                contentDescription = "Chế độ toàn màn hình",
                                tint = Color.White
                            )
                        }
                        IconButton(
                            onClick = { showMoreSheet = true },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("now_playing_more_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.MoreHoriz,
                                contentDescription = "Tùy chọn khác",
                                tint = if (timerOrSleepActive) colors.accent else Color.White
                            )
                        }
                    }
                }
                if (playback.sleepTimerMode != SleepTimerMode.OFF || castState.connectedDeviceName != null) {
                    NowPlayingStatusBadge(
                        playback = playback,
                        progressFlow = viewModel.playbackProgress,
                        castDeviceName = castState.connectedDeviceName,
                        accentColor = colors.accent,
                        onClick = {
                            if (playback.sleepTimerMode != SleepTimerMode.OFF) {
                                showSleepTimerSheet = true
                            } else {
                                viewModel.refreshCastAndAudioOutputs()
                                showCastPickerSheet = true
                            }
                        }
                    )
                }
            }

            val artworkOrLyricsPane: @Composable (Modifier) -> Unit = { paneModifier ->
                if (!showLyricsView) {
                    BoxWithConstraints(
                        modifier = paneModifier,
                        contentAlignment = Alignment.Center
                    ) {
                        val artSize = if (isLandscapeSplit) {
                            minOf(maxWidth, maxHeight, 320.dp).coerceAtLeast(120.dp)
                        } else {
                            minOf(maxWidth, maxHeight, 300.dp).coerceAtLeast(160.dp)
                        }
                        Surface(
                            modifier = Modifier
                                .size(artSize)
                                .then(artworkSharedModifier)
                                .scale(artworkScale),
                            shape = RoundedCornerShape(24.dp),
                            shadowElevation = if (playback.isPlaying) 22.dp else 10.dp,
                            color = Color.Transparent
                        ) {
                            AnimatedContent(
                                targetState = track.id,
                                transitionSpec = {
                                    if (reducedMotion) {
                                        EnterTransition.None togetherWith ExitTransition.None
                                    } else {
                                        fadeIn(AppleMotion.mediaSpec(false)) togetherWith
                                            fadeOut(AppleMotion.mediaSpec(false))
                                    }
                                },
                                label = "now_playing_artwork"
                            ) { animatedTrackId ->
                                val renderedTrack = if (animatedTrackId == track.id) track else {
                                    playback.queue.firstOrNull { it.id == animatedTrackId } ?: track
                                }
                                ArtworkImage(
                                    artworkUri = renderedTrack.artworkUri,
                                    contentDescription = renderedTrack.title,
                                    modifier = Modifier.fillMaxSize(),
                                    cornerRadius = 24.dp,
                                    decodeSizePx = 720
                                )
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = paneModifier.padding(vertical = if (isCompactLandscape) 2.dp else 8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Lời bài hát (${lyricsState.result?.sourceLabel ?: "Chưa có"})",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(
                                    onClick = { viewModel.adjustLyricsOffset(-500L) },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text("-0.5s", color = Color.White)
                                }
                                TextButton(
                                    onClick = { viewModel.adjustLyricsOffset(500L) },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text("+0.5s", color = Color.White)
                                }
                                IconButton(onClick = { showLyricsSearchDialog = true }) {
                                    Icon(Icons.Filled.Search, contentDescription = "Tìm lời thủ công", tint = Color.White)
                                }
                            }
                        }

                        val lines = lyricsState.result?.lines.orEmpty()
                        NowPlayingLyricsBody(
                            lines = lines,
                            lyricsState = lyricsState,
                            progressFlow = viewModel.playbackProgress,
                            accentColor = colors.accent,
                            onOpenSearch = { showLyricsSearchDialog = true },
                            onSeekTo = { pos -> viewModel.seekTo(pos) },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        )
                    }
                }
            }

            val controlsColumn: @Composable (Modifier) -> Unit = { controlsModifier ->
                val playButtonSize = if (isCompactLandscape) 62.dp else 72.dp
                val playIconSize = if (isCompactLandscape) 34.dp else 40.dp
                Column(
                    modifier = controlsModifier,
                    verticalArrangement = Arrangement.spacedBy(if (isCompactLandscape) 8.dp else 12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AnimatedContent(
                            targetState = track.id,
                            transitionSpec = {
                                if (reducedMotion) {
                                    EnterTransition.None togetherWith ExitTransition.None
                                } else {
                                    fadeIn(AppleMotion.mediaSpec(false)) togetherWith
                                        fadeOut(AppleMotion.mediaSpec(false))
                                }
                            },
                            modifier = Modifier.weight(1f),
                            label = "now_playing_meta"
                        ) { animatedTrackId ->
                            val renderedTrack = if (animatedTrackId == track.id) track else {
                                playback.queue.firstOrNull { it.id == animatedTrackId } ?: track
                            }
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = renderedTrack.title,
                                    style = if (isCompactLandscape) {
                                        MaterialTheme.typography.titleLarge
                                    } else {
                                        MaterialTheme.typography.headlineMedium
                                    },
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = listOfNotNull(track.artist, track.telegramTopicName).distinct().joinToString(" • "),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Color.White.copy(alpha = 0.80f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (track.source != MusicSource.OFFLINE &&
                            layoutConfig.isNowPlayingActionVisible(com.laughing.musicplayer.core.model.NowPlayingAction.DOWNLOAD)
                        ) {
                            NowPlayingDownloadActionButton(
                                status = track.downloadStatus,
                                progress = track.downloadProgress,
                                onStartDownload = { viewModel.downloadTrack(track) },
                                onCancelDownload = { viewModel.cancelDownload(track) }
                            )
                        }
                        IconButton(onClick = { viewModel.toggleFavorite(track) }, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = if (track.isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                                contentDescription = "Yêu thích",
                                tint = if (track.isFavorite) colors.accent else Color.White
                            )
                        }
                    }

                    // Seekbar with isolated progress ticks
                    NowPlayingSeekBar(
                        track = track,
                        fallbackDurationMs = playback.durationMs,
                        progressFlow = viewModel.playbackProgress,
                        onSeekTo = { pos -> viewModel.seekTo(pos) }
                    )

                    // Transport Controls
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { viewModel.toggleShuffle() }, modifier = Modifier.size(48.dp)) {
                            Icon(
                                Icons.Filled.Shuffle,
                                contentDescription = "Ngẫu nhiên",
                                tint = if (playback.shuffleEnabled) colors.accent else Color.White.copy(alpha = 0.74f)
                            )
                        }
                        IconButton(onClick = { viewModel.skipPrevious() }, modifier = Modifier.size(56.dp)) {
                            Icon(Icons.Filled.SkipPrevious, contentDescription = "Bài trước", tint = Color.White, modifier = Modifier.size(38.dp))
                        }
                        val playBtnInteraction = remember { MutableInteractionSource() }
                        Surface(
                            modifier = Modifier
                                .size(playButtonSize)
                                .applePressScale(playBtnInteraction, reducedMotion = reducedMotion, targetScale = 0.94f)
                                .clip(CircleShape)
                                .clickable(
                                    interactionSource = playBtnInteraction,
                                    indication = LocalIndication.current
                                ) { viewModel.togglePlayPause() }
                                .testTag("now_playing_play_pause"),
                            shape = CircleShape,
                            color = Color.White
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                val playButtonState = when {
                                    playback.isBuffering -> 0
                                    playback.isPlaying -> 1
                                    else -> 2
                                }
                                AnimatedContent(
                                    targetState = playButtonState,
                                    transitionSpec = {
                                        if (reducedMotion) {
                                            EnterTransition.None togetherWith ExitTransition.None
                                        } else {
                                            (fadeIn(AppleMotion.navSpec(false)) + scaleIn(initialScale = 0.84f)) togetherWith
                                                (fadeOut(AppleMotion.navSpec(false)) + scaleOut(targetScale = 0.84f))
                                        }
                                    },
                                    label = "now_playing_play_pause_icon"
                                ) { state ->
                                    when (state) {
                                        0 -> CircularProgressIndicator(
                                            modifier = Modifier
                                                .size(30.dp)
                                                .testTag("now_playing_loading_spinner"),
                                            strokeWidth = 3.dp,
                                            color = Color.Black
                                        )
                                        1 -> Icon(
                                            imageVector = Icons.Filled.Pause,
                                            contentDescription = "Tạm dừng",
                                            tint = Color.Black,
                                            modifier = Modifier.size(playIconSize)
                                        )
                                        else -> Icon(
                                            imageVector = Icons.Filled.PlayArrow,
                                            contentDescription = "Phát",
                                            tint = Color.Black,
                                            modifier = Modifier.size(playIconSize)
                                        )
                                    }
                                }
                            }
                        }
                        IconButton(onClick = { viewModel.skipNext() }, modifier = Modifier.size(56.dp)) {
                            Icon(Icons.Filled.SkipNext, contentDescription = "Bài tiếp theo", tint = Color.White, modifier = Modifier.size(38.dp))
                        }
                        IconButton(onClick = { viewModel.cycleRepeat() }, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = if (playback.repeatMode == RepeatMode.ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                                contentDescription = "Lặp lại",
                                tint = if (playback.repeatMode != RepeatMode.OFF) colors.accent else Color.White.copy(alpha = 0.74f)
                            )
                        }
                    }

                    // Bottom Utility Row: Lyrics, EQ, Cast, Queue (respecting layout customization)
                    val showLyricsBtn = layoutConfig.isNowPlayingActionVisible(com.laughing.musicplayer.core.model.NowPlayingAction.LYRICS)
                    val showEqBtn = layoutConfig.isNowPlayingActionVisible(com.laughing.musicplayer.core.model.NowPlayingAction.EQUALIZER)
                    val showCastBtn = layoutConfig.isNowPlayingActionVisible(com.laughing.musicplayer.core.model.NowPlayingAction.CAST)
                    val showQueueBtn = layoutConfig.isNowPlayingActionVisible(com.laughing.musicplayer.core.model.NowPlayingAction.QUEUE)
                    if (showLyricsBtn || showEqBtn || showCastBtn || showQueueBtn) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceAround,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (showLyricsBtn) {
                                IconButton(onClick = { showLyricsView = !showLyricsView }, modifier = Modifier.size(48.dp)) {
                                    Icon(
                                        Icons.Filled.Lyrics,
                                        contentDescription = "Lời bài hát",
                                        tint = if (showLyricsView) colors.accent else Color.White.copy(alpha = 0.80f)
                                    )
                                }
                            }
                            if (showEqBtn) {
                                IconButton(
                                    onClick = onOpenEqualizer,
                                    modifier = Modifier.size(48.dp).testTag("now_playing_eq_btn")
                                ) {
                                    Icon(Icons.Filled.GraphicEq, contentDescription = "Equalizer", tint = Color.White.copy(alpha = 0.80f))
                                }
                            }
                            if (showCastBtn) {
                                IconButton(
                                    onClick = {
                                        viewModel.refreshCastAndAudioOutputs()
                                        showCastPickerSheet = true
                                    },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("now_playing_cast_btn")
                                ) {
                                    Icon(
                                        imageVector = if (castState.connectedDeviceName != null) {
                                            Icons.Filled.CastConnected
                                        } else {
                                            Icons.Filled.Cast
                                        },
                                        contentDescription = "Chromecast / Thiết bị",
                                        tint = if (castState.connectedDeviceName != null) {
                                            colors.accent
                                        } else {
                                            Color.White.copy(alpha = 0.80f)
                                        }
                                    )
                                }
                            }
                            if (showQueueBtn) {
                                IconButton(onClick = { showQueueSheet = true }, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = "Hàng đợi", tint = Color.White.copy(alpha = 0.80f))
                                }
                            }
                        }
                    }
                }
            }

            if (isLandscapeSplit) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("now_playing_landscape_split")
                ) {
                    topHeader()
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        artworkOrLyricsPane(
                            Modifier
                                .weight(0.45f)
                                .fillMaxHeight()
                        )
                        Box(
                            modifier = Modifier
                                .weight(0.55f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                            contentAlignment = Alignment.Center
                        ) {
                            controlsColumn(Modifier.fillMaxWidth())
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    topHeader()
                    artworkOrLyricsPane(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                    controlsColumn(Modifier.fillMaxWidth())
                }
            }
        }

        // Optional Immersive Full-Screen Player Overlay
        if (showImmersiveMode) {
            val queueUndoBanner by viewModel.queueUndoBanner.collectAsStateWithLifecycle()
            ImmersivePlayerOverlay(
                track = track,
                playback = playback,
                progressFlow = viewModel.playbackProgress,
                liquidArtwork = liquidArtwork,
                lyricsState = lyricsState,
                playlists = playlists,
                queueUndoBannerMessage = queueUndoBanner?.first,
                compactQueueDensity = layoutConfig.isCompactDensity,
                onDismiss = { showImmersiveMode = false },
                onTogglePlayPause = { viewModel.togglePlayPause() },
                onSkipPrevious = { viewModel.skipPrevious() },
                onSkipNext = { viewModel.skipNext() },
                onSeekTo = { pos -> viewModel.seekTo(pos) },
                onToggleFavorite = { viewModel.toggleFavorite(track) },
                onSelectQueueTrack = { item -> viewModel.selectTrackInCurrentQueue(item) },
                onMoveQueueItem = { fromIdx, toIdx -> viewModel.moveQueueItem(fromIdx, toIdx) },
                onRemoveQueueIndices = { indices -> viewModel.removeQueueItemsWithUndo(indices) },
                onClearUpcomingQueue = { viewModel.clearUpcomingQueueWithUndo() },
                onUndoQueueChange = { viewModel.undoLastQueueChange() },
                onDismissQueueUndo = { viewModel.dismissQueueUndoBanner() },
                onBatchFavorite = { tracks, fav -> viewModel.setFavoritesBatch(tracks, fav) },
                onBatchAddToPlaylist = { playlistId, tracks -> viewModel.addTracksToPlaylist(playlistId, tracks) },
                onCreatePlaylistAndAdd = { name, first, remaining ->
                    viewModel.createPlaylistAndAddTracks(name, listOf(first) + remaining)
                }
            )
        }

        // Sleep Mode Dim & Hold-to-Unlock Accidental-Touch Shield
        if (sleepCalmLockEnabled) {
            SleepCalmLockOverlay(
                trackTitle = track.title,
                trackArtist = track.artist,
                playback = playback,
                progressFlow = viewModel.playbackProgress,
                accentColor = colors.accent,
                onUnlock = { viewModel.setSleepCalmLockEnabled(false) }
            )
        }
    }

    if (showQueueSheet) {
        val queueUndoBanner by viewModel.queueUndoBanner.collectAsStateWithLifecycle()
        AdvancedQueueSheet(
            queue = playback.queue,
            currentIndex = playback.currentIndex,
            playlists = playlists,
            undoBannerMessage = queueUndoBanner?.first,
            compactDensity = layoutConfig.isCompactDensity,
            onDismiss = { showQueueSheet = false },
            onSelectTrack = { item ->
                viewModel.selectTrackInCurrentQueue(item)
                showQueueSheet = false
            },
            onMoveItem = { fromIdx, toIdx ->
                viewModel.moveQueueItem(fromIdx, toIdx)
            },
            onRemoveIndices = { indices ->
                viewModel.removeQueueItemsWithUndo(indices)
            },
            onClearUpcoming = {
                viewModel.clearUpcomingQueueWithUndo()
            },
            onUndo = {
                viewModel.undoLastQueueChange()
            },
            onDismissUndo = {
                viewModel.dismissQueueUndoBanner()
            },
            onBatchFavorite = { tracks, fav ->
                viewModel.setFavoritesBatch(tracks, fav)
            },
            onBatchAddToPlaylist = { playlistId, tracks ->
                viewModel.addTracksToPlaylist(playlistId, tracks)
            },
            onCreatePlaylistAndAdd = { name, first, remaining ->
                viewModel.createPlaylistAndAddTracks(name, listOf(first) + remaining)
            }
        )
    }

    if (showMoreSheet) {
        val progressState by viewModel.playbackProgress.collectAsStateWithLifecycle()
        NowPlayingMoreSheet(
            track = track,
            playback = playback,
            sleepCalmLockEnabled = sleepCalmLockEnabled,
            remainingTimerMs = progressState.sleepTimerRemainingMs,
            onDismiss = { showMoreSheet = false },
            onOpenSleepTimer = {
                showMoreSheet = false
                showSleepTimerSheet = true
            },
            onOpenTrackInfo = {
                showMoreSheet = false
                viewModel.inspectTrackTechnicalInfo(track)
                showTrackInfoSheet = true
            },
            onOpenSleepMode = {
                showMoreSheet = false
                showSleepModeSheet = true
            },
            onOpenEditTags = {
                showMoreSheet = false
                showEditTagsSheet = true
            },
            onAddToPlaylist = {
                showMoreSheet = false
                showAddToPlaylistDialog = true
            },
            onOpenArtworkManager = {
                showMoreSheet = false
                viewModel.resetArtworkSearchState()
                showArtworkManagerSheet = true
            }
        )
    }

    if (showArtworkManagerSheet) {
        val artSearchState by viewModel.artworkSearchState.collectAsStateWithLifecycle()
        val artLocalCandidates by viewModel.artworkLocalCandidates.collectAsStateWithLifecycle()
        val isApplyingArt by viewModel.isApplyingArtwork.collectAsStateWithLifecycle()
        AlbumArtworkManagerSheet(
            track = track,
            searchState = artSearchState,
            localCandidates = artLocalCandidates,
            isApplying = isApplyingArt,
            onDismiss = { showArtworkManagerSheet = false },
            onLoadLocalCandidates = { viewModel.loadArtworkLocalCandidates(it) },
            onSearchOnline = { query, artist, album -> viewModel.searchOnlineArtwork(query, artist, album) },
            onApplyCandidate = { t, cand, toAlbum, embed, cb ->
                viewModel.applyArtworkCandidate(t, cand, toAlbum, embed, cb)
            },
            onApplyLocalUri = { t, uri, toAlbum, embed, cb ->
                viewModel.applyLocalArtworkUri(t, uri, toAlbum, embed, cb)
            },
            onRestoreOriginal = { t, cb -> viewModel.restoreOriginalArtwork(t, cb) },
            onRemoveArtwork = { t, toAlbum, cb -> viewModel.removeTrackArtwork(t, toAlbum, cb) },
            onRefreshCache = { viewModel.refreshArtworkCache(it) }
        )
    }

    if (showSleepTimerSheet) {
        val progressState by viewModel.playbackProgress.collectAsStateWithLifecycle()
        SleepTimerAppleSheet(
            playback = playback,
            remainingTimerMs = progressState.sleepTimerRemainingMs,
            onDismiss = { showSleepTimerSheet = false },
            onSelectMinutes = { min -> viewModel.setSleepTimerMinutes(min) },
            onSelectEndOfTrack = { viewModel.setSleepTimerEndOfTrack() },
            onSelectAfterTracks = { count -> viewModel.setSleepTimerAfterTracks(count) },
            onCancelTimer = { viewModel.cancelSleepTimer() }
        )
    }

    if (showTrackInfoSheet) {
        TrackInfoSheet(
            track = track,
            info = trackTechnicalInfo,
            onDismiss = { showTrackInfoSheet = false },
            onEditTagsClick = {
                showTrackInfoSheet = false
                showEditTagsSheet = true
            }
        )
    }

    if (showSleepModeSheet) {
        SleepModeSheet(
            playback = playback,
            sleepCalmLockEnabled = sleepCalmLockEnabled,
            onDismiss = { showSleepModeSheet = false },
            onToggleFadeOut = { enabled -> viewModel.setSleepFadeOutEnabled(enabled) },
            onToggleCalmLock = { enabled -> viewModel.setSleepCalmLockEnabled(enabled) },
            onStart30MinSleepMode = {
                viewModel.setSleepFadeOutEnabled(true)
                viewModel.setSleepTimerMinutes(30)
            },
            onStartEndOfTrackSleepMode = {
                viewModel.setSleepFadeOutEnabled(true)
                viewModel.setSleepTimerEndOfTrack()
            }
        )
    }

    if (showEditTagsSheet) {
        EditTagsSheet(
            track = track,
            isSaving = isSavingTags,
            onDismiss = {
                pendingTagEditRetry = null
                showEditTagsSheet = false
            },
            onDownloadOfflineFirst = { viewModel.downloadTrack(track) },
            onSaveTags = { req ->
                viewModel.saveOfflineTrackTags(track, req) { result ->
                    when (result) {
                        is AudioTagEditResult.Success -> {
                            pendingTagEditRetry = null
                            showEditTagsSheet = false
                        }
                        is AudioTagEditResult.RequiresPermission -> {
                            pendingTagEditRetry = track to req
                            runCatching {
                                tagWritePermissionLauncher.launch(
                                    IntentSenderRequest.Builder(result.intentSender).build()
                                )
                            }.onFailure {
                                pendingTagEditRetry = null
                                viewModel.postStatusMessage("Không thể mở hộp thoại cấp quyền ghi tệp")
                            }
                        }
                        else -> Unit
                    }
                }
            }
        )
    }

    if (showCastPickerSheet) {
        CastPickerSheet(
            castState = castState,
            onDismiss = { showCastPickerSheet = false },
            onRefresh = { viewModel.refreshCastAndAudioOutputs() },
            onSelectCastRoute = { routeId -> viewModel.selectCastRoute(routeId) },
            onDisconnectCast = { viewModel.disconnectCast() },
            onOpenSystemAudioOutput = { viewModel.openSystemAudioOutput(context) },
            onOpenBluetoothSettings = { viewModel.openBluetoothSettings(context) }
        )
    }

    if (showAddToPlaylistDialog) {
        AddToPlaylistDialog(
            track = track,
            playlists = playlists,
            onDismiss = { showAddToPlaylistDialog = false },
            onSelectPlaylist = { pl -> viewModel.addTrackToPlaylist(pl.id, track) },
            onCreateAndAdd = { name -> viewModel.createPlaylistAndAddTrack(name, track) }
        )
    }

    if (showLyricsSearchDialog) {
        var q by remember { mutableStateOf("${track.title} ${track.artist}") }
        AppleAlertDialog(
            onDismissRequest = { showLyricsSearchDialog = false },
            title = { Text("Tìm kiếm lời bài hát (LRCLIB)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = q, onValueChange = { q = it }, singleLine = true)
                    Button(onClick = { viewModel.searchLyricsManual(q) }) { Text("Tìm lời") }
                    LazyColumn(modifier = Modifier.height(200.dp)) {
                        itemsIndexed(lyricsState.searchResults) { _, res ->
                            TextButton(onClick = {
                                viewModel.applyManualLyrics(res)
                                showLyricsSearchDialog = false
                            }) {
                                Text("${res.sourceLabel} (${if (res.isSynced) "Đồng bộ" else "Thường"})")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLyricsSearchDialog = false }) { Text("Đóng") }
            }
        )
    }
}

@Composable
private fun NowPlayingStatusBadge(
    playback: PlaybackState,
    progressFlow: StateFlow<PlaybackProgress>,
    castDeviceName: String?,
    accentColor: Color,
    onClick: () -> Unit
) {
    val progress by progressFlow.collectAsStateWithLifecycle()
    val badgeText = buildList {
        when (playback.sleepTimerMode) {
            SleepTimerMode.AFTER_MINUTES -> add(
                if (playback.sleepFadeOutActive) {
                    "Giảm dần âm lượng • còn ${formatDurationMs(progress.sleepTimerRemainingMs)}"
                } else {
                    "Hẹn tắt còn ${formatDurationMs(progress.sleepTimerRemainingMs)}"
                }
            )
            SleepTimerMode.END_OF_CURRENT_TRACK -> add("Tắt sau bài hát hiện tại")
            SleepTimerMode.AFTER_N_TRACKS -> add("Tắt sau ${playback.sleepTimerRemainingTracks} bài nữa")
            SleepTimerMode.OFF -> Unit
        }
        castDeviceName?.let { add("Cast: $it") }
    }.joinToString(" • ")

    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.Center
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = accentColor.copy(alpha = 0.24f),
            modifier = Modifier.clickable(onClick = onClick)
        ) {
            Text(
                text = badgeText,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun NowPlayingLyricsBody(
    lines: List<LyricLine>,
    lyricsState: LyricsUiState,
    progressFlow: StateFlow<PlaybackProgress>,
    accentColor: Color,
    onOpenSearch: () -> Unit,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    if (lines.isEmpty()) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "Chưa có lời bài hát cho bài này",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White.copy(alpha = 0.80f)
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = onOpenSearch,
                    colors = ButtonDefaults.buttonColors(containerColor = accentColor)
                ) {
                    Text("Tìm lời bài hát thủ công")
                }
            }
        }
    } else {
        val progress by progressFlow.collectAsStateWithLifecycle()
        val effectivePos = progress.positionMs + lyricsState.offsetMs
        val activeIdx = lines.indexOfLast { it.timestampMs <= effectivePos }.coerceAtLeast(0)
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            itemsIndexed(
                items = lines,
                key = { idx, line -> "lyr_${idx}_${line.timestampMs}" },
                contentType = { _, _ -> "lyric_line" }
            ) { idx, line ->
                val isActive = idx == activeIdx
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSeekTo(line.timestampMs) }
                ) {
                    Text(
                        text = line.text,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                        color = if (isActive) Color.White else Color.White.copy(alpha = 0.48f)
                    )
                    if (lyricsState.showRomanization && !line.romanization.isNullOrBlank()) {
                        Text(
                            text = line.romanization,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isActive) Color.White.copy(alpha = 0.86f) else Color.White.copy(alpha = 0.35f)
                        )
                    }
                    if (lyricsState.showTranslation && !line.translation.isNullOrBlank()) {
                        Text(
                            text = line.translation,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.68f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NowPlayingSeekBar(
    track: Track,
    fallbackDurationMs: Long,
    progressFlow: StateFlow<PlaybackProgress>,
    onSeekTo: (Long) -> Unit
) {
    val progress by progressFlow.collectAsStateWithLifecycle()
    val dur = (progress.durationMs.takeIf { it > 0L } ?: fallbackDurationMs).coerceAtLeast(1L)
    var draggingPos by remember(track.id) { mutableStateOf<Float?>(null) }
    val sliderVal = draggingPos ?: (progress.positionMs.toFloat() / dur).coerceIn(0f, 1f)

    Column {
        Slider(
            value = sliderVal,
            onValueChange = { draggingPos = it },
            onValueChangeFinished = {
                draggingPos?.let { onSeekTo((it * dur).toLong()) }
                draggingPos = null
            },
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(alpha = 0.28f)
            )
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = formatDurationMs(progress.positionMs),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.74f)
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                AudioQualityBadge(
                    track = track,
                    onDarkSurface = true
                )
            }
            Text(
                text = formatDurationMs(dur.takeIf { progress.durationMs > 0L || fallbackDurationMs > 0L } ?: 0L),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.74f)
            )
        }
    }
}

@Composable
private fun SleepCalmLockOverlay(
    trackTitle: String,
    trackArtist: String,
    playback: PlaybackState,
    progressFlow: StateFlow<PlaybackProgress>,
    accentColor: Color,
    onUnlock: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val progress by progressFlow.collectAsStateWithLifecycle()
    var holdProgress by remember { mutableFloatStateOf(0f) }
    var isHolding by remember { mutableStateOf(false) }

    val timerText = when (playback.sleepTimerMode) {
        SleepTimerMode.AFTER_MINUTES -> "Tắt nhạc sau ${formatDurationMs(progress.sleepTimerRemainingMs)}"
        SleepTimerMode.END_OF_CURRENT_TRACK -> "Sẽ dừng sau bài hát hiện tại"
        SleepTimerMode.AFTER_N_TRACKS -> "Sẽ dừng sau ${playback.sleepTimerRemainingTracks} bài nữa"
        SleepTimerMode.OFF -> "Chế độ ngủ dịu mắt đang bật"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.84f))
            .pointerInput(Unit) {
                detectTapGestures { /* Absorb stray taps while Sleep Calm Lock is active */ }
            }
            .testTag("sleep_calm_lock_overlay"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Bedtime,
                contentDescription = "Chế độ ngủ",
                tint = Color.White.copy(alpha = 0.65f),
                modifier = Modifier.size(38.dp)
            )
            Text(
                text = timerText,
                style = MaterialTheme.typography.labelLarge,
                color = accentColor.copy(alpha = 0.90f),
                textAlign = TextAlign.Center
            )
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = trackTitle,
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = trackArtist,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.52f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Surface(
                shape = RoundedCornerShape(28.dp),
                color = Color.White.copy(alpha = if (isHolding) 0.18f else 0.10f),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.24f)),
                modifier = Modifier
                    .heightIn(min = 56.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onPress = {
                                isHolding = true
                                val holdJob = scope.launch {
                                    val totalMs = 1500L
                                    val stepMs = 40L
                                    var elapsed = 0L
                                    while (elapsed < totalMs) {
                                        delay(stepMs)
                                        elapsed += stepMs
                                        holdProgress = (elapsed.toFloat() / totalMs).coerceIn(0f, 1f)
                                    }
                                    onUnlock()
                                }
                                val released = tryAwaitRelease()
                                holdJob.cancel()
                                isHolding = false
                                if (released || holdProgress < 1f) {
                                    holdProgress = 0f
                                }
                            }
                        )
                    }
                    .testTag("sleep_calm_unlock_btn")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(26.dp)) {
                        CircularProgressIndicator(
                            progress = { if (isHolding) holdProgress else 0f },
                            modifier = Modifier.size(26.dp),
                            strokeWidth = 2.5.dp,
                            color = accentColor,
                            trackColor = Color.White.copy(alpha = 0.22f)
                        )
                        Icon(
                            imageVector = Icons.Filled.LockOpen,
                            contentDescription = "Mở khóa",
                            tint = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(14.dp)
                        )
                    }
                    Text(
                        text = if (isHolding) "Đang mở khóa..." else "Nhấn giữ 1.5s để mở khóa",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White.copy(alpha = 0.88f)
                    )
                }
            }
        }
    }
}

@Composable
fun NowPlayingDownloadActionButton(
    status: DownloadStatus,
    progress: Float,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    modifier: Modifier = Modifier
) {
    when (status) {
        DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING -> {
            val pct = (progress.coerceIn(0f, 1f) * 100f).toInt().coerceIn(0, 100)
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Color.White.copy(alpha = 0.14f),
                border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.28f)),
                modifier = modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .clickable(onClick = onCancelDownload)
                    .semantics { contentDescription = "Hủy tải về ($pct%)" }
                    .testTag("now_playing_download_progress")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (status == DownloadStatus.DOWNLOADING && progress > 0f) {
                        CircularProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.5.dp,
                            color = Color.White,
                            trackColor = Color.White.copy(alpha = 0.28f)
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.5.dp,
                            color = Color.White
                        )
                    }
                    Text(
                        text = "$pct%",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier.testTag("now_playing_download_percent")
                    )
                }
            }
        }
        DownloadStatus.COMPLETED -> {
            IconButton(
                onClick = {},
                enabled = false,
                colors = IconButtonDefaults.iconButtonColors(
                    disabledContentColor = Color(0xFF4ADE80)
                ),
                modifier = modifier
                    .size(48.dp)
                    .testTag("now_playing_downloaded_btn")
            ) {
                Icon(
                    imageVector = Icons.Rounded.OfflinePin,
                    contentDescription = "Đã tải về"
                )
            }
        }
        else -> {
            IconButton(
                onClick = onStartDownload,
                modifier = modifier
                    .size(48.dp)
                    .testTag("now_playing_download_btn")
            ) {
                Icon(
                    imageVector = Icons.Filled.Download,
                    contentDescription = "Tải về",
                    tint = Color.White
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingQueueSheet(
    queue: List<Track>,
    currentIndex: Int,
    onDismiss: () -> Unit,
    onSelectTrack: (Track) -> Unit
) {
    val colors = LocalMusicPlayerColors.current
    AppleModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(16.dp)
        ) {
            Text(
                "Hàng đợi phát",
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary
            )
            Spacer(modifier = Modifier.height(10.dp))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 340.dp)
            ) {
                itemsIndexed(
                    items = queue,
                    key = { idx, item -> "q_${idx}_${item.id}" },
                    contentType = { _, _ -> "queue_item" }
                ) { idx, item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { onSelectTrack(item) }
                            .padding(vertical = 8.dp)
                            .testTag("queue_item_row_$idx"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ArtworkImage(item.artworkUri, item.title, Modifier.size(42.dp), 10.dp)
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.title,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .basicMarquee()
                                    .testTag("queue_item_title_$idx"),
                                fontWeight = if (idx == currentIndex) FontWeight.Bold else FontWeight.Normal,
                                color = if (idx == currentIndex) colors.accent else colors.textPrimary
                            )
                            Text(
                                text = item.artist,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textSecondary,
                                modifier = Modifier.testTag("queue_item_artist_$idx")
                            )
                        }
                    }
                }
            }
        }
    }
}
