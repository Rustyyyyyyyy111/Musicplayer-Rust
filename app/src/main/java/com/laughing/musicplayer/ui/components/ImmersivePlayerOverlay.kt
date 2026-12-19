package com.laughing.musicplayer.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.laughing.musicplayer.R
import com.laughing.musicplayer.audio.PlaybackProgress
import com.laughing.musicplayer.audio.PlaybackState
import com.laughing.musicplayer.core.model.LyricLine
import com.laughing.musicplayer.core.model.PlaylistItem
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.ui.theme.ArtworkEffectsCache
import com.laughing.musicplayer.ui.theme.LiquidGlassBase
import com.laughing.musicplayer.ui.theme.LocalLiquidGlassPalette
import com.laughing.musicplayer.ui.theme.LocalMusicPlayerColors
import com.laughing.musicplayer.ui.theme.rememberReducedMotionEnabled
import com.laughing.musicplayer.ui.viewmodel.LyricsUiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

enum class ImmersivePane(val labelVi: String) {
    ARTWORK("Bìa nhạc"),
    LYRICS("Lời nhạc"),
    QUEUE("Hàng đợi")
}

internal fun shouldAnimateVinylRotation(
    isPlaying: Boolean,
    isLifecycleResumed: Boolean,
    reducedMotion: Boolean,
    vinylMode: Boolean
): Boolean {
    return vinylMode && isPlaying && isLifecycleResumed && !reducedMotion
}

internal fun resolveActiveLyricIndex(lines: List<LyricLine>, positionMs: Long): Int {
    if (lines.isEmpty()) return -1
    var found = -1
    for (i in lines.indices) {
        if (lines[i].timestampMs <= positionMs) found = i else break
    }
    return found
}

@Composable
fun ImmersivePlayerOverlay(
    track: Track,
    playback: PlaybackState,
    progressFlow: StateFlow<PlaybackProgress>,
    liquidArtwork: ImageBitmap?,
    lyricsState: LyricsUiState,
    playlists: List<PlaylistItem>,
    queueUndoBannerMessage: String?,
    compactQueueDensity: Boolean = false,
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleFavorite: () -> Unit,
    onSelectQueueTrack: (Track) -> Unit,
    onMoveQueueItem: (Int, Int) -> Boolean,
    onRemoveQueueIndices: (Set<Int>) -> Unit,
    onClearUpcomingQueue: () -> Unit,
    onUndoQueueChange: () -> Unit,
    onDismissQueueUndo: () -> Unit,
    onBatchFavorite: (List<Track>, Boolean) -> Unit,
    onBatchAddToPlaylist: (String, List<Track>) -> Unit,
    onCreatePlaylistAndAdd: (String, Track, List<Track>) -> Unit
) {
    val context = LocalContext.current
    val colors = LocalMusicPlayerColors.current
    val palette = LocalLiquidGlassPalette.current
    val reducedMotion = rememberReducedMotionEnabled()
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var isResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var vinylMode by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
    var interactionTick by remember { mutableIntStateOf(0) }
    var dismissDragPx by remember { mutableFloatStateOf(0f) }
    var isScrubbing by remember { mutableStateOf(false) }
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { ImmersivePane.entries.size })

    BackHandler(enabled = true) {
        onDismiss()
    }

    // Auto-hide controls after 4.5s while playing on the Artwork pane
    LaunchedEffect(controlsVisible, playback.isPlaying, isScrubbing, pagerState.currentPage, interactionTick) {
        if (controlsVisible && playback.isPlaying && !isScrubbing && pagerState.currentPage == 0) {
            delay(4_500L)
            controlsVisible = false
        }
    }

    // Smooth vinyl rotation paused automatically when paused, hidden, or under Reduced Motion
    val vinylAngle = remember { Animatable(0f) }
    val rotateActive = shouldAnimateVinylRotation(
        isPlaying = playback.isPlaying,
        isLifecycleResumed = isResumed,
        reducedMotion = reducedMotion,
        vinylMode = vinylMode
    )
    LaunchedEffect(rotateActive) {
        while (rotateActive) {
            val target = vinylAngle.value + 360f
            vinylAngle.animateTo(
                targetValue = target,
                animationSpec = tween(durationMillis = 18_000, easing = LinearEasing)
            )
            vinylAngle.snapTo(vinylAngle.value % 360f)
        }
    }

    val defaultBlurred by produceState<ImageBitmap?>(initialValue = null) {
        value = ArtworkEffectsCache.getDefaultBlurredArtwork(
            context,
            R.drawable.img_default_artwork_1794853244685
        )
    }
    val displayBlurred = liquidArtwork ?: defaultBlurred

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                translationY = dismissDragPx.coerceAtLeast(0f)
                alpha = (1f - (dismissDragPx / 900f)).coerceIn(0.65f, 1f)
            }
            .background(LiquidGlassBase)
            .pointerInput(Unit) {
                detectTapGestures(onTap = {
                    if (pagerState.currentPage == 0) {
                        controlsVisible = !controlsVisible
                        interactionTick++
                    } else {
                        controlsVisible = true
                        interactionTick++
                    }
                })
            }
            .pointerInput(pagerState.currentPage) {
                if (pagerState.currentPage == 0) {
                    detectVerticalDragGestures(
                        onDragEnd = {
                            if (dismissDragPx > 190f) {
                                onDismiss()
                            } else {
                                dismissDragPx = 0f
                            }
                        },
                        onDragCancel = { dismissDragPx = 0f },
                        onVerticalDrag = { _, dragAmount ->
                            val next = (dismissDragPx + dragAmount).coerceAtLeast(0f)
                            dismissDragPx = next
                        }
                    )
                }
            }
            .testTag("immersive_player_overlay")
    ) {
        // Reused pre-blurred backdrop (no per-frame RenderEffect blur)
        Crossfade(
            targetState = displayBlurred,
            animationSpec = tween(durationMillis = if (reducedMotion) 0 else 420),
            label = "immersive_blurred_bg"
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
                            palette.dominant.copy(alpha = 0.62f),
                            palette.muted.copy(alpha = 0.72f),
                            LiquidGlassBase.copy(alpha = 0.90f)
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
                .padding(horizontal = 20.dp, vertical = 10.dp)
        ) {
            val isLandscape = maxWidth > maxHeight && maxWidth >= 560.dp

            val topChrome: @Composable () -> Unit = {
                AnimatedVisibility(
                    visible = controlsVisible || pagerState.currentPage != 0,
                    enter = fadeIn() + slideInVertically { -it / 2 },
                    exit = fadeOut() + slideOutVertically { -it / 2 }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("immersive_exit_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FullscreenExit,
                                contentDescription = "Thoát chế độ toàn màn hình",
                                tint = Color.White
                            )
                        }

                        // Pane switcher pills
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color.White.copy(alpha = 0.14f)
                        ) {
                            Row(
                                modifier = Modifier.padding(3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ImmersivePane.entries.forEachIndexed { idx, pane ->
                                    val selected = pagerState.currentPage == idx
                                    Box(
                                        modifier = Modifier
                                            .heightIn(min = 42.dp)
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(if (selected) colors.accent else Color.Transparent)
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null
                                            ) {
                                                interactionTick++
                                                scope.launch { pagerState.animateScrollToPage(idx) }
                                            }
                                            .padding(horizontal = 12.dp, vertical = 6.dp)
                                            .testTag("immersive_pane_tab_${pane.name.lowercase()}"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = pane.labelVi,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            color = Color.White
                                        )
                                    }
                                }
                            }
                        }

                        IconButton(
                            onClick = {
                                vinylMode = !vinylMode
                                interactionTick++
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("immersive_vinyl_toggle_button")
                        ) {
                            Icon(
                                imageVector = if (vinylMode) Icons.Rounded.Image else Icons.Rounded.Album,
                                contentDescription = if (vinylMode) "Chuyển sang ảnh bìa vuông" else "Chuyển sang đĩa than xoay",
                                tint = if (vinylMode) colors.accent else Color.White
                            )
                        }
                    }
                }
            }

            val artworkCanvas: @Composable (Modifier) -> Unit = { mod ->
                BoxWithConstraints(
                    modifier = mod,
                    contentAlignment = Alignment.Center
                ) {
                    val artDim = minOf(maxWidth, maxHeight, 380.dp).coerceAtLeast(160.dp)
                    if (vinylMode) {
                        Box(
                            modifier = Modifier
                                .size(artDim)
                                .graphicsLayer { rotationZ = vinylAngle.value },
                            contentAlignment = Alignment.Center
                        ) {
                            // Outer vinyl disc with subtle grooves
                            Surface(
                                modifier = Modifier.fillMaxSize(),
                                shape = CircleShape,
                                color = Color.Black.copy(alpha = 0.88f),
                                shadowElevation = 24.dp
                            ) {
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    val r = size.minDimension / 2f
                                    for (i in 1..6) {
                                        drawCircle(
                                            color = Color.White.copy(alpha = if (i % 2 == 0) 0.06f else 0.03f),
                                            radius = r * (0.94f - i * 0.065f),
                                            style = Stroke(width = 1.5f)
                                        )
                                    }
                                    drawLine(
                                        color = Color.White.copy(alpha = 0.09f),
                                        start = Offset(size.width * 0.12f, size.height * 0.12f),
                                        end = Offset(size.width * 0.88f, size.height * 0.88f),
                                        strokeWidth = 28f
                                    )
                                }
                            }
                            ArtworkImage(
                                artworkUri = track.artworkUri,
                                contentDescription = track.title,
                                modifier = Modifier
                                    .size(artDim * 0.56f)
                                    .clip(CircleShape),
                                cornerRadius = artDim * 0.28f,
                                decodeSizePx = 720
                            )
                            Box(
                                modifier = Modifier
                                    .size(artDim * 0.09f)
                                    .clip(CircleShape)
                                    .background(LiquidGlassBase)
                            )
                        }
                    } else {
                        Surface(
                            modifier = Modifier.size(artDim),
                            shape = RoundedCornerShape(28.dp),
                            shadowElevation = 26.dp,
                            color = Color.Transparent
                        ) {
                            ArtworkImage(
                                artworkUri = track.artworkUri,
                                contentDescription = track.title,
                                modifier = Modifier.fillMaxSize(),
                                cornerRadius = 28.dp,
                                decodeSizePx = 800
                            )
                        }
                    }
                }
            }

            val bottomControls: @Composable (Modifier) -> Unit = { mod ->
                AnimatedVisibility(
                    visible = controlsVisible || pagerState.currentPage != 0,
                    enter = fadeIn() + slideInVertically { it / 2 },
                    exit = fadeOut() + slideOutVertically { it / 2 },
                    modifier = mod
                ) {
                    val progress by progressFlow.collectAsStateWithLifecycle()
                    val durMs = (progress.durationMs.takeIf { it > 0L } ?: track.durationMs).coerceAtLeast(0L)
                    var scrubPos by remember(track.id) { mutableFloatStateOf(progress.positionMs.toFloat()) }
                    val displayedPos = if (isScrubbing) scrubPos else progress.positionMs.toFloat()

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .basicMarquee()
                                        .testTag("immersive_track_title")
                                )
                                Text(
                                    text = track.artist,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = Color.White.copy(alpha = 0.78f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = {
                                    interactionTick++
                                    onToggleFavorite()
                                },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("immersive_favorite_button")
                            ) {
                                Icon(
                                    imageVector = if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                    contentDescription = if (track.isFavorite) "Bỏ yêu thích" else "Yêu thích",
                                    tint = if (track.isFavorite) colors.accent else Color.White
                                )
                            }
                        }

                        // Progress slider
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Slider(
                                value = displayedPos.coerceIn(0f, durMs.coerceAtLeast(1L).toFloat()),
                                onValueChange = {
                                    isScrubbing = true
                                    scrubPos = it
                                    interactionTick++
                                },
                                onValueChangeFinished = {
                                    isScrubbing = false
                                    onSeekTo(scrubPos.toLong())
                                    interactionTick++
                                },
                                valueRange = 0f..durMs.coerceAtLeast(1L).toFloat(),
                                colors = SliderDefaults.colors(
                                    thumbColor = Color.White,
                                    activeTrackColor = Color.White,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.28f)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = formatDurationMs(displayedPos.toLong()),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.76f)
                                )
                                Text(
                                    text = formatDurationMs(durMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.76f)
                                )
                            }
                        }

                        // Transport controls
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = {
                                    interactionTick++
                                    onSkipPrevious()
                                },
                                modifier = Modifier
                                    .size(56.dp)
                                    .testTag("immersive_prev_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SkipPrevious,
                                    contentDescription = "Bài trước",
                                    tint = Color.White,
                                    modifier = Modifier.size(38.dp)
                                )
                            }

                            Surface(
                                onClick = {
                                    interactionTick++
                                    onTogglePlayPause()
                                },
                                shape = CircleShape,
                                color = Color.White,
                                shadowElevation = 10.dp,
                                modifier = Modifier
                                    .size(72.dp)
                                    .testTag("immersive_play_pause_button")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    if (playback.isBuffering && !playback.isPlaying) {
                                        CircularProgressIndicator(
                                            color = LiquidGlassBase,
                                            strokeWidth = 3.dp,
                                            modifier = Modifier.size(28.dp)
                                        )
                                    } else {
                                        Icon(
                                            imageVector = if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                            contentDescription = if (playback.isPlaying) "Tạm dừng" else "Phát",
                                            tint = LiquidGlassBase,
                                            modifier = Modifier.size(40.dp)
                                        )
                                    }
                                }
                            }

                            IconButton(
                                onClick = {
                                    interactionTick++
                                    onSkipNext()
                                },
                                modifier = Modifier
                                    .size(56.dp)
                                    .testTag("immersive_next_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SkipNext,
                                    contentDescription = "Bài tiếp theo",
                                    tint = Color.White,
                                    modifier = Modifier.size(38.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (isLandscape) {
                Column(modifier = Modifier.fillMaxSize()) {
                    topChrome()
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        artworkCanvas(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                        Column(
                            modifier = Modifier
                                .weight(1.1f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            if (pagerState.currentPage == 0) {
                                Spacer(modifier = Modifier.weight(1f))
                                bottomControls(Modifier.fillMaxWidth())
                            } else {
                                HorizontalPager(
                                    state = pagerState,
                                    modifier = Modifier.weight(1f)
                                ) { page ->
                                    when (ImmersivePane.entries[page]) {
                                        ImmersivePane.ARTWORK -> Spacer(modifier = Modifier.fillMaxSize())
                                        ImmersivePane.LYRICS -> ImmersiveLyricsPane(
                                            lyricsState = lyricsState,
                                            progressFlow = progressFlow,
                                            accentColor = colors.accent,
                                            onSeekTo = onSeekTo
                                        )
                                        ImmersivePane.QUEUE -> AdvancedQueueContent(
                                            queue = playback.queue,
                                            currentIndex = playback.currentIndex,
                                            playlists = playlists,
                                            undoBannerMessage = queueUndoBannerMessage,
                                            compactDensity = compactQueueDensity,
                                            darkBackdrop = true,
                                            onSelectTrack = onSelectQueueTrack,
                                            onMoveItem = onMoveQueueItem,
                                            onRemoveIndices = onRemoveQueueIndices,
                                            onClearUpcoming = onClearUpcomingQueue,
                                            onUndo = onUndoQueueChange,
                                            onDismissUndo = onDismissQueueUndo,
                                            onBatchFavorite = onBatchFavorite,
                                            onBatchAddToPlaylist = onBatchAddToPlaylist,
                                            onCreatePlaylistAndAdd = onCreatePlaylistAndAdd,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                                bottomControls(Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    topChrome()
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) { page ->
                        when (ImmersivePane.entries[page]) {
                            ImmersivePane.ARTWORK -> artworkCanvas(
                                Modifier
                                    .fillMaxSize()
                                    .padding(vertical = 12.dp)
                            )
                            ImmersivePane.LYRICS -> ImmersiveLyricsPane(
                                lyricsState = lyricsState,
                                progressFlow = progressFlow,
                                accentColor = colors.accent,
                                onSeekTo = onSeekTo
                            )
                            ImmersivePane.QUEUE -> AdvancedQueueContent(
                                queue = playback.queue,
                                currentIndex = playback.currentIndex,
                                playlists = playlists,
                                undoBannerMessage = queueUndoBannerMessage,
                                compactDensity = compactQueueDensity,
                                darkBackdrop = true,
                                onSelectTrack = onSelectQueueTrack,
                                onMoveItem = onMoveQueueItem,
                                onRemoveIndices = onRemoveQueueIndices,
                                onClearUpcoming = onClearUpcomingQueue,
                                onUndo = onUndoQueueChange,
                                onDismissUndo = onDismissQueueUndo,
                                onBatchFavorite = onBatchFavorite,
                                onBatchAddToPlaylist = onBatchAddToPlaylist,
                                onCreatePlaylistAndAdd = onCreatePlaylistAndAdd,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    bottomControls(Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun ImmersiveLyricsPane(
    lyricsState: LyricsUiState,
    progressFlow: StateFlow<PlaybackProgress>,
    accentColor: Color,
    onSeekTo: (Long) -> Unit
) {
    val lines = lyricsState.result?.lines.orEmpty()
    val progress by progressFlow.collectAsStateWithLifecycle()
    val activeIdx = remember(lines, progress.positionMs) {
        resolveActiveLyricIndex(lines, progress.positionMs)
    }
    val listState = rememberLazyListState()

    LaunchedEffect(activeIdx) {
        if (activeIdx >= 0 && activeIdx < lines.size) {
            listState.animateScrollToItem((activeIdx - 2).coerceAtLeast(0))
        }
    }

    if (lyricsState.isLoading) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Color.White)
        }
    } else if (lines.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = "Chưa có lời bài hát cho bản nhạc này.",
                style = MaterialTheme.typography.titleMedium,
                color = Color.White.copy(alpha = 0.72f),
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.dp)
            )
        }
    } else {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            itemsIndexed(
                items = lines,
                key = { idx, line -> "imm_lyric_${idx}_${line.timestampMs}" }
            ) { idx, line ->
                val isCurrent = idx == activeIdx
                Text(
                    text = line.text,
                    style = if (isCurrent) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                    color = if (isCurrent) Color.White else Color.White.copy(alpha = 0.45f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isCurrent) accentColor.copy(alpha = 0.22f) else Color.Transparent)
                        .clickable {
                            if (line.timestampMs >= 0L) onSeekTo(line.timestampMs)
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                )
            }
        }
    }
}
