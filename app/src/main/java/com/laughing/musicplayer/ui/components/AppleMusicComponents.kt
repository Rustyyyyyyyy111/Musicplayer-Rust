package com.laughing.musicplayer.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.laughing.musicplayer.R
import com.laughing.musicplayer.core.model.DownloadStatus
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.PlaylistItem
import com.laughing.musicplayer.core.model.ThemeMode
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.model.toAudioQualityDisplay
import com.laughing.musicplayer.ui.theme.AppleMotion
import com.laughing.musicplayer.ui.theme.ArtworkEffectsCache
import com.laughing.musicplayer.ui.theme.LiquidGlassBase
import com.laughing.musicplayer.ui.theme.LocalLiquidGlassPalette
import com.laughing.musicplayer.ui.theme.LocalMusicPlayerColors
import com.laughing.musicplayer.ui.theme.applePressScale
import com.laughing.musicplayer.ui.theme.rememberReducedMotionEnabled
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs

val LocalMiniPlayerBottomClearance = compositionLocalOf { 24.dp }
val LocalMiniPlayerCollapseState = compositionLocalOf<MiniPlayerCollapseState?> { null }

const val MINI_PLAYER_INACTIVITY_TIMEOUT_MS = 3_500L
val MINI_PLAYER_VINYL_SIZE = 54.dp

@Stable
class MiniPlayerCollapseState internal constructor(
    initialExpanded: Boolean = true,
    private val scrollCollapseSlopPx: Float = 24f
) {
    var isExpanded by mutableStateOf(initialExpanded)
        internal set

    var isUserScrolling by mutableStateOf(false)
        internal set

    internal var interactionNonce by mutableIntStateOf(0)
    internal var accumulatedScrollPx by mutableFloatStateOf(0f)

    val rotationAnimatable = Animatable(0f)

    val currentRotationDegrees: Float
        get() = rotationAnimatable.value

    fun expandFromDisc() {
        isExpanded = true
        interactionNonce++
    }

    fun registerInteraction() {
        isExpanded = true
        interactionNonce++
    }

    fun collapseNow() {
        isExpanded = false
    }

    internal fun handleNewTrack(trackId: String?, previousTrackId: String?): String? {
        if (trackId == null) return null
        if (trackId != previousTrackId) {
            if (!isUserScrolling) {
                isExpanded = true
                interactionNonce++
            }
            return trackId
        }
        return previousTrackId
    }

    val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source == NestedScrollSource.UserInput) {
                val dy = abs(available.y)
                if (dy > 0.5f) {
                    accumulatedScrollPx += dy
                    if (accumulatedScrollPx >= scrollCollapseSlopPx) {
                        if (!isUserScrolling) isUserScrolling = true
                        if (isExpanded) {
                            isExpanded = false
                        }
                    }
                }
            }
            return Offset.Zero
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            accumulatedScrollPx = 0f
            isUserScrolling = false
            return Velocity.Zero
        }
    }
}

@Composable
fun rememberMiniPlayerCollapseState(
    currentTrackId: String?,
    isPlaying: Boolean,
    isNowPlayingOpen: Boolean,
    inactivityTimeoutMs: Long = MINI_PLAYER_INACTIVITY_TIMEOUT_MS
): MiniPlayerCollapseState {
    val density = LocalDensity.current
    val reducedMotion = rememberReducedMotionEnabled()
    val scrollSlopPx = with(density) { 8.dp.toPx() }

    var savedExpanded by rememberSaveable { mutableStateOf(true) }
    var savedLastTrackId by rememberSaveable { mutableStateOf<String?>(null) }
    var savedRotationDeg by rememberSaveable { mutableFloatStateOf(0f) }

    val state = remember(scrollSlopPx) {
        MiniPlayerCollapseState(
            initialExpanded = savedExpanded,
            scrollCollapseSlopPx = scrollSlopPx
        )
    }

    LaunchedEffect(Unit) {
        if (savedRotationDeg > 0f && state.rotationAnimatable.value == 0f) {
            state.rotationAnimatable.snapTo(savedRotationDeg % 360f)
        }
    }

    LaunchedEffect(state.isExpanded) {
        savedExpanded = state.isExpanded
    }

    DisposableEffect(state) {
        onDispose {
            savedRotationDeg = state.rotationAnimatable.value % 360f
        }
    }

    LaunchedEffect(currentTrackId) {
        savedLastTrackId = state.handleNewTrack(currentTrackId, savedLastTrackId)
    }

    // Defensive reset if a drag stops without triggering onPostFling
    LaunchedEffect(state.isUserScrolling) {
        if (state.isUserScrolling) {
            delay(650L)
            state.accumulatedScrollPx = 0f
            state.isUserScrolling = false
        }
    }

    // Inactivity countdown collapses bar into bottom-right vinyl disc
    LaunchedEffect(
        state.isExpanded,
        state.interactionNonce,
        currentTrackId,
        isNowPlayingOpen,
        inactivityTimeoutMs
    ) {
        if (currentTrackId == null || !state.isExpanded || isNowPlayingOpen) return@LaunchedEffect
        delay(inactivityTimeoutMs)
        state.collapseNow()
    }

    // Continuous vinyl rotation preserving exact angle on pause (zero reset to 0f)
    LaunchedEffect(currentTrackId != null, isPlaying, reducedMotion) {
        if (currentTrackId == null || !isPlaying || reducedMotion) return@LaunchedEffect
        while (isActive) {
            val startAngle = state.rotationAnimatable.value % 360f
            if (startAngle != state.rotationAnimatable.value) {
                state.rotationAnimatable.snapTo(startAngle)
            }
            val remainingFraction = ((360f - startAngle) / 360f).coerceIn(0.001f, 1f)
            val durationMs = (8_000f * remainingFraction).toInt().coerceAtLeast(16)
            state.rotationAnimatable.animateTo(
                targetValue = 360f,
                animationSpec = tween(durationMillis = durationMs, easing = LinearEasing)
            )
            state.rotationAnimatable.snapTo(0f)
        }
    }

    return state
}

@Composable
fun appleFilterChipColors(
    selectedContainerColor: Color? = null,
    selectedLabelColor: Color = Color.White
): SelectableChipColors {
    val colors = LocalMusicPlayerColors.current
    val activeContainer = selectedContainerColor ?: colors.accent
    val inactiveContainer = when (colors.themeMode) {
        ThemeMode.LIQUID_GLASS -> Color(0xBD181822)
        ThemeMode.DARK -> colors.elevatedSurface.copy(alpha = 0.72f)
        ThemeMode.LIGHT -> colors.elevatedSurface.copy(alpha = 0.85f)
    }
    val inactiveLabel = when (colors.themeMode) {
        ThemeMode.LIQUID_GLASS -> Color(0xFFF5F5FA)
        else -> colors.textPrimary
    }
    return FilterChipDefaults.filterChipColors(
        containerColor = inactiveContainer,
        labelColor = inactiveLabel,
        iconColor = colors.textSecondary,
        selectedContainerColor = activeContainer,
        selectedLabelColor = selectedLabelColor,
        selectedLeadingIconColor = selectedLabelColor
    )
}

@Composable
fun appleFilterChipBorder(selected: Boolean): BorderStroke {
    val colors = LocalMusicPlayerColors.current
    return FilterChipDefaults.filterChipBorder(
        enabled = true,
        selected = selected,
        borderColor = when (colors.themeMode) {
            ThemeMode.LIQUID_GLASS -> Color.White.copy(alpha = 0.28f)
            ThemeMode.DARK -> colors.divider
            ThemeMode.LIGHT -> colors.divider
        },
        selectedBorderColor = Color.Transparent,
        borderWidth = if (colors.themeMode == ThemeMode.LIQUID_GLASS) 0.85.dp else 0.75.dp
    )
}

@Composable
fun appleOutlinedTextFieldColors(): TextFieldColors {
    val colors = LocalMusicPlayerColors.current
    val container = when (colors.themeMode) {
        ThemeMode.LIQUID_GLASS -> Color(0xBA161620)
        ThemeMode.DARK -> colors.cardSurface
        ThemeMode.LIGHT -> colors.cardSurface
    }
    return OutlinedTextFieldDefaults.colors(
        focusedContainerColor = container,
        unfocusedContainerColor = container,
        focusedTextColor = colors.textPrimary,
        unfocusedTextColor = colors.textPrimary,
        focusedBorderColor = colors.accent,
        unfocusedBorderColor = if (colors.themeMode == ThemeMode.LIQUID_GLASS) {
            Color.White.copy(alpha = 0.28f)
        } else {
            colors.divider
        },
        focusedLeadingIconColor = colors.accent,
        unfocusedLeadingIconColor = colors.textSecondary,
        focusedTrailingIconColor = colors.textPrimary,
        unfocusedTrailingIconColor = colors.textSecondary,
        focusedPlaceholderColor = colors.textSecondary,
        unfocusedPlaceholderColor = colors.textSecondary,
        focusedLabelColor = colors.accent,
        unfocusedLabelColor = colors.textSecondary,
        cursorColor = colors.accent
    )
}

@Composable
fun AppleMusicSurfaceBackground(
    artworkUri: String?,
    modifier: Modifier = Modifier,
    blurredArtwork: ImageBitmap? = null,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colors = LocalMusicPlayerColors.current
    val palette = LocalLiquidGlassPalette.current

    Box(modifier = modifier.fillMaxSize()) {
        if (colors.themeMode == ThemeMode.LIQUID_GLASS) {
            val defaultBlurred by produceState<ImageBitmap?>(initialValue = null) {
                value = ArtworkEffectsCache.getDefaultBlurredArtwork(
                    context,
                    R.drawable.img_default_artwork_1794853244685
                )
            }
            val displayBitmap = blurredArtwork ?: defaultBlurred

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LiquidGlassBase)
            )
            Crossfade(
                targetState = displayBitmap,
                animationSpec = tween(durationMillis = 380),
                label = "surface_blurred_artwork"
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
                            colors = listOf(
                                palette.dominant.copy(alpha = 0.64f),
                                palette.muted.copy(alpha = 0.76f),
                                LiquidGlassBase.copy(alpha = 0.88f)
                            )
                        )
                    )
            )
            // Balanced dark frosted scrim prevents bright pink/peach artwork from washing out foreground text
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.42f),
                                Color.Black.copy(alpha = 0.46f),
                                Color.Black.copy(alpha = 0.60f)
                            )
                        )
                    )
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.pageBackground)
            )
        }
        content()
    }
}

@Composable
fun AppleCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 22.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val colors = LocalMusicPlayerColors.current
    val reducedMotion = rememberReducedMotionEnabled()
    val interactionSource = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(cornerRadius)
    val border = if (colors.themeMode == ThemeMode.LIQUID_GLASS) {
        BorderStroke(0.75.dp, colors.glassStroke)
    } else if (colors.themeMode == ThemeMode.LIGHT) {
        BorderStroke(0.5.dp, colors.divider)
    } else null

    Surface(
        modifier = if (onClick != null) {
            modifier
                .applePressScale(interactionSource = interactionSource, reducedMotion = reducedMotion)
                .clip(shape)
                .clickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    onClick = onClick
                )
        } else modifier,
        shape = shape,
        color = colors.cardSurface,
        border = border,
        shadowElevation = if (colors.themeMode == ThemeMode.LIGHT) 3.dp else 0.dp,
        tonalElevation = if (colors.themeMode == ThemeMode.LIGHT) 1.dp else 0.dp
    ) {
        content()
    }
}

@Composable
fun AudioQualityBadge(
    track: Track,
    onDarkSurface: Boolean = false,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = LocalMusicPlayerColors.current
    val quality = remember(track.format, track.audioCodec, track.bitrateKbps, track.sampleRateHz, track.bitDepth) {
        track.toAudioQualityDisplay()
    }
    val containerColor = when {
        onDarkSurface -> Color.White.copy(alpha = 0.14f)
        colors.themeMode == ThemeMode.LIQUID_GLASS -> Color.White.copy(alpha = 0.16f)
        colors.themeMode == ThemeMode.DARK -> Color.White.copy(alpha = 0.10f)
        else -> colors.elevatedSurface.copy(alpha = 0.85f)
    }
    val borderStroke = when {
        onDarkSurface -> BorderStroke(0.6.dp, Color.White.copy(alpha = 0.22f))
        colors.themeMode == ThemeMode.LIQUID_GLASS -> BorderStroke(0.6.dp, colors.glassStroke)
        else -> BorderStroke(0.5.dp, colors.divider)
    }
    val primaryTextColor = if (onDarkSurface) Color.White else colors.textPrimary
    val secondaryTextColor = if (onDarkSurface) Color.White.copy(alpha = 0.80f) else colors.textSecondary
    val accentTint = if (onDarkSurface) Color(0xFFFF6482) else colors.accent

    Surface(
        modifier = modifier.testTag("audio_quality_badge"),
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        border = borderStroke
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = if (compact) 7.dp else 10.dp,
                vertical = if (compact) 3.dp else 4.dp
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (quality.isLossless) {
                Icon(
                    imageVector = Icons.Filled.HighQuality,
                    contentDescription = "Lossless",
                    tint = accentTint,
                    modifier = Modifier.size(if (compact) 12.dp else 14.dp)
                )
                Text(
                    text = "Lossless",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = accentTint,
                    maxLines = 1
                )
                Text(
                    text = "•",
                    style = MaterialTheme.typography.labelSmall,
                    color = secondaryTextColor
                )
            }
            Text(
                text = quality.formatBadge,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = primaryTextColor,
                maxLines = 1
            )
            if (quality.specText.isNotBlank()) {
                Text(
                    text = "• ${quality.specText}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = secondaryTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun ArtworkImage(
    artworkUri: String?,
    contentDescription: String,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 14.dp,
    decodeSizePx: Int = 256
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(cornerRadius)
    if (artworkUri.isNullOrBlank()) {
        Image(
            painter = painterResource(R.drawable.img_default_artwork_1794853244685),
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = modifier.clip(shape)
        )
    } else {
        val request = remember(artworkUri, decodeSizePx, context) {
            ImageRequest.Builder(context)
                .data(artworkUri)
                .size(decodeSizePx)
                .precision(Precision.INEXACT)
                .crossfade(120)
                .build()
        }
        AsyncImage(
            model = request,
            contentDescription = contentDescription,
            placeholder = painterResource(R.drawable.img_default_artwork_1794853244685),
            error = painterResource(R.drawable.img_default_artwork_1794853244685),
            contentScale = ContentScale.Crop,
            modifier = modifier.clip(shape)
        )
    }
}

@Composable
fun AppleMusicSegmentedSwitcher(
    selectedSource: MusicSource,
    onSelect: (MusicSource) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val colors = LocalMusicPlayerColors.current
    val sources = MusicSource.entries
    val selectedIndex = sources.indexOf(selectedSource).coerceAtLeast(0)
    val outerHeight = if (compact) 36.dp else 44.dp
    val outerCorner = if (compact) 18.dp else 22.dp
    val innerHeight = if (compact) 28.dp else 36.dp
    val innerCorner = if (compact) 14.dp else 18.dp

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(outerHeight)
            .testTag("source_switcher"),
        shape = RoundedCornerShape(outerCorner),
        color = when (colors.themeMode) {
            ThemeMode.LIQUID_GLASS -> Color(0xC7161620)
            else -> colors.elevatedSurface
        },
        border = if (colors.themeMode == ThemeMode.LIQUID_GLASS) BorderStroke(0.9.dp, colors.glassStroke) else null
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(4.dp)) {
            val segmentWidth = maxWidth / sources.size
            val indicatorOffset by animateDpAsState(
                targetValue = segmentWidth * selectedIndex,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy),
                label = "seg_offset"
            )

            Surface(
                modifier = Modifier
                    .offset(x = indicatorOffset)
                    .width(segmentWidth)
                    .height(innerHeight),
                shape = RoundedCornerShape(innerCorner),
                color = if (colors.themeMode == ThemeMode.LIGHT) Color.White else colors.accent,
                shadowElevation = if (colors.themeMode == ThemeMode.LIGHT) 2.dp else 0.dp
            ) {}

            Row(modifier = Modifier.fillMaxSize()) {
                sources.forEach { src ->
                    val isSelected = src == selectedSource
                    val textColor by animateColorAsState(
                        targetValue = when {
                            isSelected && colors.themeMode == ThemeMode.LIGHT -> colors.accent
                            isSelected -> Color.White
                            colors.themeMode == ThemeMode.LIQUID_GLASS -> Color(0xFFEAEAF0)
                            else -> colors.textSecondary
                        },
                        label = "seg_text"
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .clip(RoundedCornerShape(innerCorner))
                            .clickable { onSelect(src) }
                            .testTag("source_tab_${src.name.lowercase()}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = src.labelVi,
                            style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                            color = textColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun FloatingMiniPlayer(
    track: Track?,
    isPlaying: Boolean,
    progress: Float,
    onTap: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    modifier: Modifier = Modifier,
    artworkModifier: Modifier = Modifier,
    isBuffering: Boolean = false,
    compact: Boolean = false
) {
    if (track == null) return
    val colors = LocalMusicPlayerColors.current
    val reducedMotion = rememberReducedMotionEnabled()
    val interactionSource = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(if (compact) 16.dp else 22.dp)
    val artSize = if (compact) 36.dp else 46.dp
    val artCorner = if (compact) 8.dp else 11.dp
    val verticalPadding = if (compact) 4.dp else 10.dp
    val horizontalPadding = if (compact) 10.dp else 12.dp

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .applePressScale(interactionSource = interactionSource, reducedMotion = reducedMotion)
            .clip(shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onTap
            )
            .testTag("floating_mini_player"),
        shape = shape,
        color = if (colors.themeMode == ThemeMode.LIQUID_GLASS) {
            Color(0xD114141C)
        } else {
            colors.cardSurface
        },
        border = BorderStroke(
            width = if (colors.themeMode == ThemeMode.LIQUID_GLASS) 1.dp else 0.75.dp,
            color = colors.glassStroke
        ),
        shadowElevation = 10.dp
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = horizontalPadding, vertical = verticalPadding),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(modifier = Modifier.size(artSize).then(artworkModifier)) {
                    AnimatedContent(
                        targetState = track,
                        contentKey = { it.id },
                        transitionSpec = {
                            if (reducedMotion) {
                                EnterTransition.None togetherWith ExitTransition.None
                            } else {
                                fadeIn(AppleMotion.mediaSpec(false)) togetherWith
                                    fadeOut(AppleMotion.mediaSpec(false))
                            }
                        },
                        label = "mini_art_change"
                    ) { animTrack ->
                        ArtworkImage(
                            artworkUri = animTrack.artworkUri,
                            contentDescription = animTrack.title,
                            modifier = Modifier.fillMaxSize(),
                            cornerRadius = artCorner
                        )
                    }
                }
                Spacer(modifier = Modifier.width(if (compact) 10.dp else 12.dp))
                AnimatedContent(
                    targetState = track,
                    contentKey = { it.id },
                    transitionSpec = {
                        if (reducedMotion) {
                            EnterTransition.None togetherWith ExitTransition.None
                        } else {
                            fadeIn(AppleMotion.mediaSpec(false)) togetherWith
                                fadeOut(AppleMotion.mediaSpec(false))
                        }
                    },
                    modifier = Modifier.weight(1f),
                    label = "mini_meta_change"
                ) { animTrack ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = animTrack.title,
                            style = if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${animTrack.artist} • ${animTrack.format.extension.uppercase()}",
                            style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier.size(48.dp).testTag("mini_play_pause")
                ) {
                    val btnState = when {
                        isBuffering -> 0
                        isPlaying -> 1
                        else -> 2
                    }
                    AnimatedContent(
                        targetState = btnState,
                        transitionSpec = {
                            if (reducedMotion) {
                                EnterTransition.None togetherWith ExitTransition.None
                            } else {
                                (fadeIn(AppleMotion.navSpec(false)) + scaleIn(initialScale = 0.85f)) togetherWith
                                    (fadeOut(AppleMotion.navSpec(false)) + scaleOut(targetScale = 0.85f))
                            }
                        },
                        label = "mini_play_pause_icon"
                    ) { state ->
                        when (state) {
                            0 -> CircularProgressIndicator(
                                modifier = Modifier
                                    .size(if (compact) 20.dp else 22.dp)
                                    .testTag("mini_loading_spinner"),
                                strokeWidth = 2.5.dp,
                                color = colors.accent
                            )
                            1 -> Icon(
                                imageVector = Icons.Filled.Pause,
                                contentDescription = "Tạm dừng",
                                tint = colors.textPrimary
                            )
                            else -> Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = "Phát",
                                tint = colors.textPrimary
                            )
                        }
                    }
                }
                IconButton(
                    onClick = onSkipNext,
                    modifier = Modifier.size(48.dp).testTag("mini_next")
                ) {
                    Icon(
                        imageVector = Icons.Filled.SkipNext,
                        contentDescription = "Bài tiếp theo",
                        tint = colors.textPrimary
                    )
                }
            }
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(if (compact) 2.dp else 2.5.dp),
                color = colors.accent,
                trackColor = colors.divider
            )
        }
    }
}

@Composable
fun AutoCollapsingVinylMiniPlayer(
    track: Track?,
    isPlaying: Boolean,
    progress: Float,
    collapseState: MiniPlayerCollapseState,
    onOpenNowPlaying: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    modifier: Modifier = Modifier,
    isBuffering: Boolean = false,
    compact: Boolean = false
) {
    if (track == null) return
    val colors = LocalMusicPlayerColors.current
    val reducedMotion = rememberReducedMotionEnabled()
    val interactionSource = remember { MutableInteractionSource() }
    val density = LocalDensity.current
    val swipeUpThresholdPx = with(density) { 28.dp.toPx() }
    val isExpanded = collapseState.isExpanded

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.BottomEnd
    ) {
        val expandedWidth = (maxWidth - 24.dp)
            .coerceAtMost(if (compact) 560.dp else 680.dp)
            .coerceAtLeast(180.dp)
        val expandedHeight = if (compact) 52.dp else 68.dp
        val morphSpec = tween<Dp>(
            durationMillis = if (reducedMotion) 0 else AppleMotion.NAV_DURATION_MS,
            easing = AppleMotion.EaseOut
        )
        val containerWidth by animateDpAsState(
            targetValue = if (isExpanded) expandedWidth else MINI_PLAYER_VINYL_SIZE,
            animationSpec = morphSpec,
            label = "vinyl_morph_width"
        )
        val containerHeight by animateDpAsState(
            targetValue = if (isExpanded) expandedHeight else MINI_PLAYER_VINYL_SIZE,
            animationSpec = morphSpec,
            label = "vinyl_morph_height"
        )
        val cornerRadius by animateDpAsState(
            targetValue = if (isExpanded) {
                if (compact) 16.dp else 22.dp
            } else {
                MINI_PLAYER_VINYL_SIZE / 2
            },
            animationSpec = morphSpec,
            label = "vinyl_morph_corner"
        )
        val endMargin by animateDpAsState(
            targetValue = if (isExpanded) 12.dp else 16.dp,
            animationSpec = morphSpec,
            label = "vinyl_morph_end_margin"
        )

        val shape = RoundedCornerShape(cornerRadius)
        val surfaceColor = if (colors.themeMode == ThemeMode.LIQUID_GLASS) {
            Color(0xD914141C)
        } else {
            colors.cardSurface
        }
        val activeBorder = if (isExpanded) {
            BorderStroke(
                width = if (colors.themeMode == ThemeMode.LIQUID_GLASS) 1.dp else 0.75.dp,
                color = colors.glassStroke
            )
        } else {
            BorderStroke(
                width = 1.dp,
                color = if (colors.themeMode == ThemeMode.LIGHT) colors.divider else Color.White.copy(alpha = 0.22f)
            )
        }

        Surface(
            modifier = Modifier
                .padding(end = endMargin)
                .width(containerWidth)
                .height(containerHeight)
                .applePressScale(interactionSource = interactionSource, reducedMotion = reducedMotion)
                .clip(shape)
                .pointerInput(isExpanded) {
                    var cumulativeDy = 0f
                    detectVerticalDragGestures(
                        onDragStart = { cumulativeDy = 0f },
                        onVerticalDrag = { _, dragAmount ->
                            cumulativeDy += dragAmount
                            if (cumulativeDy <= -swipeUpThresholdPx) {
                                cumulativeDy = 0f
                                onOpenNowPlaying()
                            }
                        }
                    )
                }
                .semantics {
                    contentDescription = if (isExpanded) {
                        "Đang phát ${track.title} của ${track.artist}. Chạm để mở trình phát toàn màn hình"
                    } else {
                        "Trình phát thu gọn ${track.title}. Chạm để mở rộng"
                    }
                }
                .clickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    role = Role.Button
                ) {
                    if (isExpanded) {
                        onOpenNowPlaying()
                    } else {
                        collapseState.expandFromDisc()
                    }
                }
                .testTag(if (isExpanded) "floating_mini_player" else "floating_mini_player_vinyl"),
            shape = shape,
            color = surfaceColor,
            border = activeBorder,
            shadowElevation = if (isExpanded) 10.dp else 12.dp
        ) {
            AnimatedContent(
                targetState = isExpanded,
                transitionSpec = {
                    if (reducedMotion) {
                        EnterTransition.None togetherWith ExitTransition.None
                    } else {
                        (fadeIn(tween(180, easing = AppleMotion.EaseOut)) +
                            scaleIn(initialScale = 0.92f, animationSpec = tween(180))) togetherWith
                            (fadeOut(tween(120, easing = AppleMotion.StandardEase)))
                    }
                },
                label = "mini_player_mode_content"
            ) { expanded ->
                if (expanded) {
                    val artSize = if (compact) 36.dp else 46.dp
                    val artCorner = if (compact) 8.dp else 11.dp
                    val verticalPad = if (compact) 4.dp else 9.dp
                    val horizontalPad = if (compact) 10.dp else 12.dp
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(horizontal = horizontalPad, vertical = verticalPad),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(modifier = Modifier.size(artSize)) {
                                AnimatedContent(
                                    targetState = track,
                                    contentKey = { it.id },
                                    transitionSpec = {
                                        if (reducedMotion) {
                                            EnterTransition.None togetherWith ExitTransition.None
                                        } else {
                                            fadeIn(AppleMotion.mediaSpec(false)) togetherWith
                                                fadeOut(AppleMotion.mediaSpec(false))
                                        }
                                    },
                                    label = "mini_exp_art_change"
                                ) { animTrack ->
                                    ArtworkImage(
                                        artworkUri = animTrack.artworkUri,
                                        contentDescription = animTrack.title,
                                        modifier = Modifier.fillMaxSize(),
                                        cornerRadius = artCorner
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(if (compact) 10.dp else 12.dp))
                            AnimatedContent(
                                targetState = track,
                                contentKey = { it.id },
                                transitionSpec = {
                                    if (reducedMotion) {
                                        EnterTransition.None togetherWith ExitTransition.None
                                    } else {
                                        fadeIn(AppleMotion.mediaSpec(false)) togetherWith
                                            fadeOut(AppleMotion.mediaSpec(false))
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                label = "mini_exp_meta_change"
                            ) { animTrack ->
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        text = animTrack.title,
                                        style = if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${animTrack.artist} • ${animTrack.format.extension.uppercase()}",
                                        style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    collapseState.registerInteraction()
                                    onTogglePlayPause()
                                },
                                modifier = Modifier.size(48.dp).testTag("mini_play_pause")
                            ) {
                                val btnState = when {
                                    isBuffering -> 0
                                    isPlaying -> 1
                                    else -> 2
                                }
                                AnimatedContent(
                                    targetState = btnState,
                                    transitionSpec = {
                                        if (reducedMotion) {
                                            EnterTransition.None togetherWith ExitTransition.None
                                        } else {
                                            (fadeIn(AppleMotion.navSpec(false)) + scaleIn(initialScale = 0.85f)) togetherWith
                                                (fadeOut(AppleMotion.navSpec(false)) + scaleOut(targetScale = 0.85f))
                                        }
                                    },
                                    label = "mini_exp_play_pause_icon"
                                ) { state ->
                                    when (state) {
                                        0 -> CircularProgressIndicator(
                                            modifier = Modifier
                                                .size(if (compact) 20.dp else 22.dp)
                                                .testTag("mini_loading_spinner"),
                                            strokeWidth = 2.5.dp,
                                            color = colors.accent
                                        )
                                        1 -> Icon(
                                            imageVector = Icons.Filled.Pause,
                                            contentDescription = "Tạm dừng",
                                            tint = colors.textPrimary
                                        )
                                        else -> Icon(
                                            imageVector = Icons.Filled.PlayArrow,
                                            contentDescription = "Phát",
                                            tint = colors.textPrimary
                                        )
                                    }
                                }
                            }
                            IconButton(
                                onClick = {
                                    collapseState.registerInteraction()
                                    onSkipNext()
                                },
                                modifier = Modifier.size(48.dp).testTag("mini_next")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.SkipNext,
                                    contentDescription = "Bài tiếp theo",
                                    tint = colors.textPrimary
                                )
                            }
                        }
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(if (compact) 2.dp else 2.5.dp),
                            color = colors.accent,
                            trackColor = colors.divider
                        )
                    }
                } else {
                    RotatingVinylDisc(
                        track = track,
                        progress = progress,
                        isBuffering = isBuffering,
                        rotationDegreesProvider = { collapseState.rotationAnimatable.value },
                        accentColor = colors.accent,
                        trackColor = colors.divider.copy(alpha = 0.6f),
                        spindleFillColor = if (colors.themeMode == ThemeMode.LIGHT) Color.White else Color(0xFF14141C)
                    )
                }
            }
        }
    }
}

@Composable
private fun RotatingVinylDisc(
    track: Track,
    progress: Float,
    isBuffering: Boolean,
    rotationDegreesProvider: () -> Float,
    accentColor: Color,
    trackColor: Color,
    spindleFillColor: Color
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        // Subtle vinyl outer ring + circular playback progress arc
        Canvas(modifier = Modifier.fillMaxSize().padding(2.dp)) {
            val strokePx = 2.5.dp.toPx()
            val arcDiameter = size.minDimension - strokePx
            val topLeft = Offset((size.width - arcDiameter) / 2f, (size.height - arcDiameter) / 2f)
            val arcSize = Size(arcDiameter, arcDiameter)
            drawArc(
                color = trackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokePx)
            )
            val clampedProgress = progress.coerceIn(0f, 1f)
            if (clampedProgress > 0f) {
                drawArc(
                    color = accentColor,
                    startAngle = -90f,
                    sweepAngle = 360f * clampedProgress,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                )
            }
        }

        // Continuously rotating circular artwork (angle read in draw phase via graphicsLayer)
        Box(
            modifier = Modifier
                .size(40.dp)
                .graphicsLayer { rotationZ = rotationDegreesProvider() }
                .clip(CircleShape)
                .testTag("mini_player_vinyl_artwork"),
            contentAlignment = Alignment.Center
        ) {
            ArtworkImage(
                artworkUri = track.artworkUri,
                contentDescription = track.title,
                modifier = Modifier.fillMaxSize(),
                cornerRadius = 20.dp
            )
        }

        // Tactile vinyl center spindle dot / buffering halo
        if (isBuffering) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = accentColor
            )
        } else {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(spindleFillColor.copy(alpha = 0.85f)),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(4.dp)
                        .clip(CircleShape)
                        .background(accentColor)
                )
            }
        }
    }
}

@Composable
fun TrackRowItem(
    track: Track,
    isCurrent: Boolean,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onDownload: () -> Unit,
    onAddToQueue: () -> Unit,
    onDeleteLocal: () -> Unit,
    onEditGenre: (() -> Unit)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = LocalMusicPlayerColors.current
    var menuExpanded by remember { mutableStateOf(false) }

    val quality = remember(track.format, track.audioCodec, track.bitrateKbps, track.sampleRateHz, track.bitDepth) {
        track.toAudioQualityDisplay()
    }
    val metadataLine = remember(track.artist, track.telegramTopicName, quality) {
        buildString {
            append(track.artist)
            if (!track.telegramTopicName.isNullOrBlank()) {
                append(" • ")
                append(track.telegramTopicName)
            }
            append(" • ")
            if (quality.isLossless) append("Lossless • ")
            append(quality.formatBadge)
            if (quality.specText.isNotBlank()) {
                append(" • ")
                append(quality.specText)
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (compact) Modifier.heightIn(min = 52.dp) else Modifier)
            .background(if (isCurrent) colors.accent.copy(alpha = 0.12f) else Color.Transparent)
            .clickable(onClick = onPlay)
            .testTag("track_row_${track.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (compact) Modifier.heightIn(min = 52.dp, max = 56.dp) else Modifier)
                .padding(
                    horizontal = if (compact) 12.dp else 16.dp,
                    vertical = if (compact) 2.dp else 8.dp
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ArtworkImage(
                artworkUri = track.artworkUri,
                contentDescription = track.title,
                modifier = Modifier.size(if (compact) 40.dp else 48.dp),
                cornerRadius = 8.dp,
                decodeSizePx = 160
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = if (compact) 10.dp else 12.dp, end = 6.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 2.dp)
            ) {
                Text(
                    text = track.title,
                    style = if (compact) {
                        MaterialTheme.typography.titleSmall.copy(
                            fontSize = 13.sp,
                            lineHeight = 17.sp
                        )
                    } else {
                        MaterialTheme.typography.titleMedium
                    },
                    fontWeight = FontWeight.SemiBold,
                    color = if (isCurrent) colors.accent else colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = metadataLine,
                    style = if (compact) {
                        MaterialTheme.typography.bodySmall.copy(
                            fontSize = 11.sp,
                            lineHeight = 14.sp
                        )
                    } else {
                        MaterialTheme.typography.bodySmall
                    },
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onToggleFavorite,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = if (track.isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        contentDescription = "Yêu thích",
                        tint = if (track.isFavorite) colors.accent else colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(48.dp).testTag("track_menu_${track.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = "Tùy chọn bài hát",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    AppleDropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Thêm vào phát tiếp theo") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onAddToQueue()
                            }
                        )
                        if (onAddToPlaylist != null) {
                            DropdownMenuItem(
                                text = { Text("Thêm vào Playlist") },
                                leadingIcon = {
                                    Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null)
                                },
                                modifier = Modifier.testTag("add_to_playlist_btn_${track.id}"),
                                onClick = {
                                    menuExpanded = false
                                    onAddToPlaylist()
                                }
                            )
                        }
                        if (track.source != MusicSource.OFFLINE) {
                            when (track.downloadStatus) {
                                DownloadStatus.COMPLETED -> {
                                    DropdownMenuItem(
                                        text = { Text("Đã lưu (${track.format.extension.uppercase()})") },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Filled.CloudDone,
                                                contentDescription = null,
                                                tint = colors.accent
                                            )
                                        },
                                        enabled = false,
                                        onClick = { menuExpanded = false }
                                    )
                                }
                                DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> {
                                    DropdownMenuItem(
                                        text = { Text("Đang tải ${(track.downloadProgress * 100).toInt()}%") },
                                        leadingIcon = { Icon(Icons.Filled.Download, contentDescription = null) },
                                        enabled = false,
                                        onClick = { menuExpanded = false }
                                    )
                                }
                                else -> {
                                    DropdownMenuItem(
                                        text = { Text("Tải về") },
                                        leadingIcon = { Icon(Icons.Filled.Download, contentDescription = null) },
                                        modifier = Modifier.testTag("download_btn_${track.id}"),
                                        onClick = {
                                            menuExpanded = false
                                            onDownload()
                                        }
                                    )
                                }
                            }
                        }
                        if (onEditGenre != null) {
                            DropdownMenuItem(
                                text = { Text("Đổi thể loại (${track.genre.displayNameVi})") },
                                onClick = {
                                    menuExpanded = false
                                    onEditGenre()
                                }
                            )
                        }
                        if (track.downloadStatus == DownloadStatus.COMPLETED || track.source == MusicSource.OFFLINE) {
                            DropdownMenuItem(
                                text = { Text("Xóa bản cục bộ") },
                                leadingIcon = { Icon(Icons.Filled.DeleteOutline, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onDeleteLocal()
                                }
                            )
                        }
                    }
                }
            }
        }
        androidx.compose.material3.HorizontalDivider(
            thickness = 0.5.dp,
            color = colors.divider.copy(alpha = 0.45f),
            modifier = Modifier.padding(start = if (compact) 60.dp else 76.dp, end = if (compact) 12.dp else 16.dp)
        )
    }
}

fun formatDurationMs(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSec = ms / 1000L
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%d:%02d".format(min, sec)
}

@Composable
fun AddToPlaylistDialog(
    track: Track,
    playlists: List<PlaylistItem>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (PlaylistItem) -> Unit,
    onCreateAndAdd: (String) -> Unit
) {
    val colors = LocalMusicPlayerColors.current
    var newPlaylistName by remember { mutableStateOf("") }
    val userPlaylists = remember(playlists) { playlists.filter { !it.isSmartMix } }

    AppleAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Thêm vào Playlist")
                Text(
                    text = "${track.title} • ${track.artist}",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("add_to_playlist_dialog"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = newPlaylistName,
                        onValueChange = { newPlaylistName = it },
                        label = { Text("Tạo playlist mới") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("playlist_create_inline_input")
                    )
                    IconButton(
                        onClick = {
                            val trimmed = newPlaylistName.trim()
                            if (trimmed.isNotEmpty()) {
                                onCreateAndAdd(trimmed)
                                onDismiss()
                            }
                        },
                        enabled = newPlaylistName.isNotBlank(),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("playlist_create_inline_confirm")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = "Tạo và thêm vào playlist",
                            tint = if (newPlaylistName.isNotBlank()) colors.accent else colors.textSecondary
                        )
                    }
                }

                HorizontalDivider(color = colors.divider)

                if (userPlaylists.isEmpty()) {
                    Text(
                        text = "Chưa có playlist nào. Nhập tên ở trên để tạo playlist mới.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                    ) {
                        items(userPlaylists, key = { it.id }) { pl ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        onSelectPlaylist(pl)
                                        onDismiss()
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                                    .testTag("add_to_playlist_option_${pl.id}"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                ArtworkImage(
                                    artworkUri = pl.artworkUri,
                                    contentDescription = pl.name,
                                    modifier = Modifier.size(40.dp),
                                    cornerRadius = 10.dp
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = pl.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${pl.trackCount} bài",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Đóng")
            }
        }
    )
}
