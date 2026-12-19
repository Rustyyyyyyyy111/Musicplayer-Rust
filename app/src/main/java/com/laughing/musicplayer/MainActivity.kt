package com.laughing.musicplayer

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.laughing.musicplayer.audio.VoicePlaybackRequest
import com.laughing.musicplayer.audio.VoicePlaybackResolver
import com.laughing.musicplayer.core.model.TelegramChatType
import com.laughing.musicplayer.core.model.ThemeMode
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.model.UnifiedSearchTab
import com.laughing.musicplayer.data.youtube.YouTubeCollectionResult
import com.laughing.musicplayer.data.youtube.YouTubeSearchTab
import com.laughing.musicplayer.ui.components.AppleMusicSurfaceBackground
import com.laughing.musicplayer.ui.components.AutoCollapsingVinylMiniPlayer
import com.laughing.musicplayer.ui.components.FirstLaunchPermissionsDialog
import com.laughing.musicplayer.ui.components.LocalMiniPlayerBottomClearance
import com.laughing.musicplayer.ui.components.LocalMiniPlayerCollapseState
import com.laughing.musicplayer.ui.components.MINI_PLAYER_INACTIVITY_TIMEOUT_MS
import com.laughing.musicplayer.ui.components.MINI_PLAYER_VINYL_SIZE
import com.laughing.musicplayer.ui.components.MiniPlayerCollapseState
import com.laughing.musicplayer.ui.components.rememberMiniPlayerCollapseState
import com.laughing.musicplayer.ui.screens.ActivityLogsScreen
import com.laughing.musicplayer.ui.screens.CarModeScreen
import com.laughing.musicplayer.ui.screens.DownloadsManagerScreen
import com.laughing.musicplayer.ui.screens.EqualizerScreen
import com.laughing.musicplayer.ui.screens.LayoutCustomizationScreen
import com.laughing.musicplayer.ui.screens.LibraryScreen
import com.laughing.musicplayer.ui.screens.ListenNowScreen
import com.laughing.musicplayer.ui.screens.NowPlayingSheet
import com.laughing.musicplayer.ui.screens.SearchScreen
import com.laughing.musicplayer.ui.screens.SettingsScreen
import com.laughing.musicplayer.ui.screens.TelegramAuthScreen
import com.laughing.musicplayer.ui.screens.TelegramSourcePickerScreen
import com.laughing.musicplayer.ui.screens.TopicTracksScreen
import com.laughing.musicplayer.ui.screens.YouTubeAuthScreen
import com.laughing.musicplayer.ui.screens.YouTubePlaylistDetailScreen
import com.laughing.musicplayer.ui.theme.AppleMotion
import com.laughing.musicplayer.ui.theme.LocalMusicPlayerColors
import com.laughing.musicplayer.ui.theme.MusicPlayerTheme
import com.laughing.musicplayer.ui.theme.rememberReducedMotionEnabled
import com.laughing.musicplayer.ui.viewmodel.MusicPlayerViewModel
import kotlinx.serialization.Serializable

@Serializable object ListenNowRoute
@Serializable object LibraryRoute
@Serializable object SearchRoute
@Serializable object SettingsRoute
@Serializable object TelegramAuthRoute
@Serializable object YouTubeAuthRoute
@Serializable data class TelegramSourcePickerRoute(val filterTypeName: String? = null)
@Serializable data class TopicTracksRoute(val chatId: Long, val threadId: Long, val topicTitle: String)
@Serializable data class YouTubePlaylistDetailRoute(
    val id: String,
    val title: String,
    val subtitle: String,
    val artworkUrl: String?,
    val url: String,
    val kindName: String
)
@Serializable object EqualizerRoute
@Serializable object DownloadsRoute
@Serializable object CarModeRoute
@Serializable object ActivityLogsRoute
@Serializable object LayoutCustomizationRoute

private data class BottomNavTab(
    val label: String,
    val icon: ImageVector,
    val route: Any,
    val testTag: String
)

class MainActivity : ComponentActivity() {
    private var widgetTrackTrigger by mutableStateOf<Pair<Long, String>?>(null)
    private var voicePlayTrigger by mutableStateOf<Pair<Long, VoicePlaybackRequest>?>(null)

    private fun captureIncomingIntent(incoming: Intent?) {
        incoming ?: return
        incoming.getStringExtra("widget_play_track_id")?.takeIf { it.isNotBlank() }?.let { id ->
            widgetTrackTrigger = System.nanoTime() to id
        }
        VoicePlaybackResolver.extractFromIntent(incoming)?.let { voiceReq ->
            voicePlayTrigger = System.nanoTime() to voiceReq
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        captureIncomingIntent(intent)
        setContent {
            val vm: MusicPlayerViewModel = viewModel(
                factory = remember(application) {
                    ViewModelProvider.AndroidViewModelFactory(application)
                }
            )
            LaunchedEffect(Unit) {
                withFrameNanos { }
                vm.onFirstFrameRendered()
            }
            LaunchedEffect(widgetTrackTrigger) {
                val trackId = widgetTrackTrigger?.second
                if (!trackId.isNullOrBlank()) {
                    vm.playTrackByIdFromWidget(trackId)
                    widgetTrackTrigger = null
                }
            }
            LaunchedEffect(voicePlayTrigger) {
                val voiceReq = voicePlayTrigger?.second
                if (voiceReq != null) {
                    vm.handleVoicePlayFromSearch(voiceReq)
                    voicePlayTrigger = null
                }
            }
            MusicPlayerRoot(viewModel = vm)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureIncomingIntent(intent)
    }
}

@Immutable
private data class RootPlaybackUiSlice(
    val currentTrack: Track? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val durationMs: Long = 0L
)

@Composable
fun MusicPlayerRoot(
    viewModel: MusicPlayerViewModel,
    miniPlayerInactivityTimeoutMs: Long = MINI_PLAYER_INACTIVITY_TIMEOUT_MS
) {
    val themeModeFlow = remember(viewModel) {
        viewModel.preferences
            .map { it.themeMode }
            .distinctUntilChanged()
    }
    val rootPlaybackFlow = remember(viewModel) {
        viewModel.playbackState
            .map { state ->
                RootPlaybackUiSlice(
                    currentTrack = state.currentTrack,
                    isPlaying = state.isPlaying,
                    isBuffering = state.isBuffering,
                    durationMs = state.durationMs
                )
            }
            .distinctUntilChanged()
    }
    val themeMode by themeModeFlow.collectAsStateWithLifecycle(initialValue = ThemeMode.LIQUID_GLASS)
    val layoutConfig by viewModel.layoutConfig.collectAsStateWithLifecycle()
    val playback by rootPlaybackFlow.collectAsStateWithLifecycle(initialValue = RootPlaybackUiSlice())
    val liquidPalette by viewModel.liquidGlassPalette.collectAsStateWithLifecycle()
    val liquidArtwork by viewModel.liquidGlassArtwork.collectAsStateWithLifecycle()
    val permissionsOnboardingCompleted by viewModel.permissionsOnboardingCompleted.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var showNowPlaying by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.toastEvents.collect { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearToast()
        }
    }

    MusicPlayerTheme(
        themeMode = themeMode,
        liquidGlassPalette = liquidPalette
    ) {
        val colors = LocalMusicPlayerColors.current
        val navController = rememberNavController()
        val backStackEntry by navController.currentBackStackEntryAsState()
        val currentDestination = backStackEntry?.destination
        val isCarMode = currentDestination?.hasRoute<CarModeRoute>() == true

        val primaryTabs = remember(layoutConfig.navTabOrder, layoutConfig.hiddenNavTabs) {
            layoutConfig.visibleNavTabs.map { navTab ->
                when (navTab) {
                    com.laughing.musicplayer.core.model.NavTab.LISTEN_NOW ->
                        BottomNavTab(navTab.labelVi, Icons.Filled.PlayCircle, ListenNowRoute, "nav_listen_now")
                    com.laughing.musicplayer.core.model.NavTab.LIBRARY ->
                        BottomNavTab(navTab.labelVi, Icons.Filled.LibraryMusic, LibraryRoute, "nav_library")
                    com.laughing.musicplayer.core.model.NavTab.SEARCH ->
                        BottomNavTab(navTab.labelVi, Icons.Filled.Search, SearchRoute, "nav_search")
                    com.laughing.musicplayer.core.model.NavTab.SETTINGS ->
                        BottomNavTab(navTab.labelVi, Icons.Filled.Settings, SettingsRoute, "nav_settings")
                }
            }
        }

        fun navigateTopTab(route: Any) {
            navController.navigate(route) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        }

        val reducedMotion = rememberReducedMotionEnabled()

        AppleMusicSurfaceBackground(
            artworkUri = playback.currentTrack?.artworkUri,
            blurredArtwork = liquidArtwork
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val useNavRail = maxWidth >= 600.dp && !isCarMode
                    val isLandscapeLayout = maxWidth > maxHeight
                    val isCompactLandscape = isLandscapeLayout && maxHeight < 560.dp
                    val density = LocalDensity.current
                    val isImeVisible = WindowInsets.ime.getBottom(density) > 0
                    val miniPlayerCollapseState = rememberMiniPlayerCollapseState(
                        currentTrackId = playback.currentTrack?.id,
                        isPlaying = playback.isPlaying,
                        isNowPlayingOpen = showNowPlaying,
                        inactivityTimeoutMs = miniPlayerInactivityTimeoutMs
                    )
                    val isMiniPlayerVisible = playback.currentTrack != null &&
                        !showNowPlaying &&
                        !isCarMode &&
                        !isImeVisible
                    var miniPlayerOverlayHeightPx by remember { mutableIntStateOf(0) }
                    val navBarBottomInsetDp = if (useNavRail && !isCarMode) {
                        with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
                    } else {
                        0.dp
                    }
                    val measuredMiniOverlayDp = with(density) { miniPlayerOverlayHeightPx.toDp() }
                    val targetMiniClearance = if (isMiniPlayerVisible) {
                        val effectiveOverlayDp = if (miniPlayerOverlayHeightPx > 0) {
                            measuredMiniOverlayDp
                        } else if (miniPlayerCollapseState.isExpanded) {
                            (if (isLandscapeLayout) 54.dp else 72.dp) + navBarBottomInsetDp
                        } else {
                            MINI_PLAYER_VINYL_SIZE + navBarBottomInsetDp
                        }
                        effectiveOverlayDp + if (isLandscapeLayout) 10.dp else 14.dp
                    } else {
                        navBarBottomInsetDp + if (isCompactLandscape) 8.dp else 16.dp
                    }
                    val miniPlayerBottomClearance by animateDpAsState(
                        targetValue = targetMiniClearance,
                        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 200),
                        label = "mini_player_bottom_clearance"
                    )

                    val unselectedNavContentColor = if (colors.themeMode == ThemeMode.LIQUID_GLASS) {
                        Color(0xFFD6D6DE)
                    } else {
                        colors.textSecondary
                    }
                    val selectedNavLabelColor = if (colors.isDark) Color.White else colors.accent

                    Row(modifier = Modifier.fillMaxSize()) {
                        if (useNavRail && isLandscapeLayout) {
                            Surface(
                                color = colors.navBarSurface,
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .windowInsetsPadding(
                                        WindowInsets.safeDrawing.only(
                                            WindowInsetsSides.Vertical + WindowInsetsSides.Start
                                        )
                                    )
                                    .width(56.dp)
                                    .testTag("compact_landscape_nav_rail")
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .verticalScroll(rememberScrollState())
                                        .padding(vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)
                                ) {
                                    primaryTabs.forEach { tab ->
                                        val isTabSelected = when (tab.route) {
                                            is ListenNowRoute -> currentDestination?.hasRoute<ListenNowRoute>() == true
                                            is LibraryRoute -> currentDestination?.hasRoute<LibraryRoute>() == true
                                            is SearchRoute -> currentDestination?.hasRoute<SearchRoute>() == true
                                            is SettingsRoute -> currentDestination?.hasRoute<SettingsRoute>() == true
                                            else -> false
                                        }
                                        val iconScale by animateFloatAsState(
                                            targetValue = if (isTabSelected && !reducedMotion) 1.08f else 1.0f,
                                            animationSpec = tween(
                                                durationMillis = if (reducedMotion) 0 else AppleMotion.ICON_DURATION_MS,
                                                easing = AppleMotion.EaseOut
                                            ),
                                            label = "compact_rail_icon_scale"
                                        )
                                        Box(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(RoundedCornerShape(14.dp))
                                                .semantics {
                                                    selected = isTabSelected
                                                    contentDescription = tab.label
                                                }
                                                .clickable(role = Role.Tab) { navigateTopTab(tab.route) }
                                                .testTag(tab.testTag),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(width = 40.dp, height = 32.dp)
                                                    .clip(RoundedCornerShape(16.dp))
                                                    .background(
                                                        if (isTabSelected) colors.accent else Color.Transparent
                                                    ),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    tab.icon,
                                                    contentDescription = null,
                                                    tint = if (isTabSelected) Color.White else unselectedNavContentColor,
                                                    modifier = Modifier
                                                        .size(22.dp)
                                                        .scale(iconScale)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else if (useNavRail) {
                            NavigationRail(
                                containerColor = colors.navBarSurface,
                                windowInsets = WindowInsets(0, 0, 0, 0),
                                modifier = Modifier.windowInsetsPadding(
                                    WindowInsets.safeDrawing.only(
                                        WindowInsetsSides.Vertical + WindowInsetsSides.Start
                                    )
                                )
                            ) {
                                Column(
                                    modifier = Modifier
                                        .verticalScroll(rememberScrollState())
                                        .padding(vertical = 4.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    primaryTabs.forEach { tab ->
                                        val selected = when (tab.route) {
                                            is ListenNowRoute -> currentDestination?.hasRoute<ListenNowRoute>() == true
                                            is LibraryRoute -> currentDestination?.hasRoute<LibraryRoute>() == true
                                            is SearchRoute -> currentDestination?.hasRoute<SearchRoute>() == true
                                            is SettingsRoute -> currentDestination?.hasRoute<SettingsRoute>() == true
                                            else -> false
                                        }
                                        val iconScale by animateFloatAsState(
                                            targetValue = if (selected && !reducedMotion) 1.08f else 1.0f,
                                            animationSpec = tween(
                                                durationMillis = if (reducedMotion) 0 else AppleMotion.ICON_DURATION_MS,
                                                easing = AppleMotion.EaseOut
                                            ),
                                            label = "rail_icon_scale"
                                        )
                                        NavigationRailItem(
                                            selected = selected,
                                            onClick = { navigateTopTab(tab.route) },
                                            icon = {
                                                Icon(
                                                    tab.icon,
                                                    contentDescription = tab.label,
                                                    modifier = Modifier.scale(iconScale)
                                                )
                                            },
                                            label = { Text(tab.label, maxLines = 1) },
                                            colors = NavigationRailItemDefaults.colors(
                                                selectedIconColor = Color.White,
                                                selectedTextColor = selectedNavLabelColor,
                                                unselectedIconColor = unselectedNavContentColor,
                                                unselectedTextColor = unselectedNavContentColor,
                                                indicatorColor = colors.accent
                                            ),
                                            modifier = Modifier.testTag(tab.testTag)
                                        )
                                    }
                                }
                            }
                        }

                        Scaffold(
                            modifier = Modifier.weight(1f).fillMaxSize(),
                            containerColor = Color.Transparent,
                            contentWindowInsets = WindowInsets(0, 0, 0, 0),
                            bottomBar = {
                                if (!isCarMode && !useNavRail) {
                                    NavigationBar(
                                        containerColor = colors.navBarSurface,
                                        tonalElevation = 0.dp,
                                        windowInsets = NavigationBarDefaults.windowInsets
                                    ) {
                                        primaryTabs.forEach { tab ->
                                            val selected = when (tab.route) {
                                                is ListenNowRoute -> currentDestination?.hasRoute<ListenNowRoute>() == true
                                                is LibraryRoute -> currentDestination?.hasRoute<LibraryRoute>() == true
                                                is SearchRoute -> currentDestination?.hasRoute<SearchRoute>() == true
                                                is SettingsRoute -> currentDestination?.hasRoute<SettingsRoute>() == true
                                                else -> false
                                            }
                                            val iconScale by animateFloatAsState(
                                                targetValue = if (selected && !reducedMotion) 1.08f else 1.0f,
                                                animationSpec = tween(
                                                    durationMillis = if (reducedMotion) 0 else AppleMotion.ICON_DURATION_MS,
                                                    easing = AppleMotion.EaseOut
                                                ),
                                                label = "nav_icon_scale"
                                            )
                                            NavigationBarItem(
                                                selected = selected,
                                                onClick = { navigateTopTab(tab.route) },
                                                icon = {
                                                    Icon(
                                                        tab.icon,
                                                        contentDescription = tab.label,
                                                        modifier = Modifier.scale(iconScale)
                                                    )
                                                },
                                                label = { Text(tab.label, maxLines = 1) },
                                                colors = NavigationBarItemDefaults.colors(
                                                    selectedIconColor = Color.White,
                                                    selectedTextColor = selectedNavLabelColor,
                                                    unselectedIconColor = unselectedNavContentColor,
                                                    unselectedTextColor = unselectedNavContentColor,
                                                    indicatorColor = colors.accent
                                                ),
                                                modifier = Modifier.testTag(tab.testTag)
                                            )
                                        }
                                    }
                                }
                            }
                        ) { innerPadding ->
                            val contentSafeSides = if (useNavRail) {
                                WindowInsetsSides.Top + WindowInsetsSides.End
                            } else {
                                WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                                    .then(
                                        if (!isCarMode) {
                                            Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(contentSafeSides))
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .nestedScroll(miniPlayerCollapseState.nestedScrollConnection)
                            ) {
                                CompositionLocalProvider(
                                    LocalMiniPlayerBottomClearance provides miniPlayerBottomClearance,
                                    LocalMiniPlayerCollapseState provides miniPlayerCollapseState
                                ) {
                                NavHost(
                                    navController = navController,
                                    startDestination = ListenNowRoute,
                                    enterTransition = {
                                        if (reducedMotion) {
                                            EnterTransition.None
                                        } else if (isTopLevelTab(initialState.destination) && isTopLevelTab(targetState.destination)) {
                                            fadeIn(tween(durationMillis = AppleMotion.ICON_DURATION_MS, easing = AppleMotion.EaseOut))
                                        } else {
                                            fadeIn(AppleMotion.navSpec(false)) +
                                                slideInHorizontally(AppleMotion.navSpec(false)) { it / 16 }
                                        }
                                    },
                                    exitTransition = {
                                        if (reducedMotion) {
                                            ExitTransition.None
                                        } else if (isTopLevelTab(initialState.destination) && isTopLevelTab(targetState.destination)) {
                                            fadeOut(tween(durationMillis = 150, easing = AppleMotion.StandardEase))
                                        } else {
                                            fadeOut(AppleMotion.navSpec(false)) +
                                                slideOutHorizontally(AppleMotion.navSpec(false)) { -it / 20 }
                                        }
                                    },
                                    popEnterTransition = {
                                        if (reducedMotion) {
                                            EnterTransition.None
                                        } else if (isTopLevelTab(initialState.destination) && isTopLevelTab(targetState.destination)) {
                                            fadeIn(tween(durationMillis = AppleMotion.ICON_DURATION_MS, easing = AppleMotion.EaseOut))
                                        } else {
                                            fadeIn(AppleMotion.navSpec(false)) +
                                                slideInHorizontally(AppleMotion.navSpec(false)) { -it / 16 }
                                        }
                                    },
                                    popExitTransition = {
                                        if (reducedMotion) {
                                            ExitTransition.None
                                        } else if (isTopLevelTab(initialState.destination) && isTopLevelTab(targetState.destination)) {
                                            fadeOut(tween(durationMillis = 150, easing = AppleMotion.StandardEase))
                                        } else {
                                            fadeOut(AppleMotion.navSpec(false)) +
                                                slideOutHorizontally(AppleMotion.navSpec(false)) { it / 12 }
                                        }
                                    }
                                ) {
                                composable<ListenNowRoute> {
                                    ListenNowScreen(viewModel = viewModel)
                                }

                                composable<LibraryRoute> {
                                    LibraryScreen(
                                        viewModel = viewModel,
                                        onOpenSearch = { navigateTopTab(SearchRoute) }
                                    )
                                }

                                composable<SearchRoute> {
                                    SearchScreen(
                                        viewModel = viewModel,
                                        onOpenPlaylist = { collection ->
                                            viewModel.openYouTubePlaylist(collection)
                                            navController.navigate(
                                                YouTubePlaylistDetailRoute(
                                                    id = collection.id,
                                                    title = collection.title,
                                                    subtitle = collection.subtitle,
                                                    artworkUrl = collection.artworkUrl,
                                                    url = collection.url,
                                                    kindName = collection.kind.name
                                                )
                                            )
                                        }
                                    )
                                }

                                composable<SettingsRoute> {
                                    SettingsScreen(
                                        viewModel = viewModel,
                                        onOpenTelegramAuth = { navController.navigate(TelegramAuthRoute) },
                                        onOpenYouTubeAuth = { navController.navigate(YouTubeAuthRoute) },
                                        onOpenSourcePicker = { chatType ->
                                            navController.navigate(TelegramSourcePickerRoute(chatType?.name))
                                        },
                                        onOpenYouTubeSearch = {
                                            viewModel.selectSearchTab(UnifiedSearchTab.YOUTUBE_MUSIC)
                                            navigateTopTab(SearchRoute)
                                        },
                                        onOpenEqualizer = { navController.navigate(EqualizerRoute) },
                                        onOpenCarMode = { navController.navigate(CarModeRoute) },
                                        onOpenDownloads = { navController.navigate(DownloadsRoute) },
                                        onOpenActivityLogs = { navController.navigate(ActivityLogsRoute) },
                                        onOpenNowPlaying = {
                                            if (playback.currentTrack != null) {
                                                showNowPlaying = true
                                            } else {
                                                navigateTopTab(LibraryRoute)
                                            }
                                        },
                                        onOpenLayoutCustomization = {
                                            navController.navigate(LayoutCustomizationRoute)
                                        }
                                    )
                                }

                                composable<LayoutCustomizationRoute> {
                                    LayoutCustomizationScreen(
                                        viewModel = viewModel,
                                        onBack = { navController.popBackStack() }
                                    )
                                }

                                composable<TelegramAuthRoute> {
                                    TelegramAuthScreen(
                                        viewModel = viewModel,
                                        onBack = { navController.popBackStack() },
                                        onOpenSourcePicker = { navController.navigate(TelegramSourcePickerRoute()) }
                                    )
                                }

                                composable<YouTubeAuthRoute> {
                                    YouTubeAuthScreen(
                                        viewModel = viewModel,
                                        onBack = { navController.popBackStack() }
                                    )
                                }

                                composable<TelegramSourcePickerRoute> { entry ->
                                    val args = entry.toRoute<TelegramSourcePickerRoute>()
                                    val filter = args.filterTypeName?.let {
                                        runCatching { TelegramChatType.valueOf(it) }.getOrNull()
                                    }
                                    TelegramSourcePickerScreen(
                                        viewModel = viewModel,
                                        initialFilterType = filter,
                                        onBack = { navController.popBackStack() },
                                        onOpenTopicTracks = { chatId, threadId, title ->
                                            navController.navigate(TopicTracksRoute(chatId, threadId, title))
                                        }
                                    )
                                }

                                composable<TopicTracksRoute> { entry ->
                                    val args = entry.toRoute<TopicTracksRoute>()
                                    TopicTracksScreen(
                                        viewModel = viewModel,
                                        chatId = args.chatId,
                                        threadId = args.threadId,
                                        topicTitle = args.topicTitle,
                                        onBack = { navController.popBackStack() }
                                    )
                                }

                                composable<YouTubePlaylistDetailRoute> { entry ->
                                    val args = entry.toRoute<YouTubePlaylistDetailRoute>()
                                    val collection = YouTubeCollectionResult(
                                        id = args.id,
                                        title = args.title,
                                        subtitle = args.subtitle,
                                        artworkUrl = args.artworkUrl,
                                        url = args.url,
                                        kind = runCatching { YouTubeSearchTab.valueOf(args.kindName) }
                                            .getOrDefault(YouTubeSearchTab.PLAYLISTS)
                                    )
                                    YouTubePlaylistDetailScreen(
                                        viewModel = viewModel,
                                        collection = collection,
                                        onBack = { navController.popBackStack() }
                                    )
                                }

                                composable<EqualizerRoute> {
                                    EqualizerScreen(
                                        viewModel = viewModel,
                                        onBack = { navController.popBackStack() }
                                    )
                                }

                                composable<DownloadsRoute> {
                                    DownloadsManagerScreen(
                                        viewModel = viewModel,
                                        onBack = { navController.popBackStack() }
                                    )
                                }

                                composable<CarModeRoute> {
                                    CarModeScreen(
                                        viewModel = viewModel,
                                        onBack = { navController.popBackStack() }
                                    )
                                }

                                composable<ActivityLogsRoute> {
                                    ActivityLogsScreen(
                                        viewModel = viewModel,
                                        onBack = { navController.popBackStack() }
                                    )
                                }
                            }
                                }

                                // Auto-collapsing Vinyl Mini Player anchored cleanly bottom-right inside content pane
                                androidx.compose.animation.AnimatedVisibility(
                                    visible = isMiniPlayerVisible,
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .fillMaxWidth(),
                                    enter = if (reducedMotion) {
                                        EnterTransition.None
                                    } else {
                                        fadeIn(AppleMotion.navSpec(false)) +
                                            slideInVertically(AppleMotion.navSpec(false)) { it / 2 }
                                    },
                                    exit = if (reducedMotion) {
                                        ExitTransition.None
                                    } else {
                                        fadeOut(tween(120, easing = AppleMotion.StandardEase)) +
                                            slideOutVertically(tween(120, easing = AppleMotion.StandardEase)) { it / 2 }
                                    }
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .onSizeChanged { miniPlayerOverlayHeightPx = it.height }
                                            .then(if (useNavRail) Modifier.navigationBarsPadding() else Modifier)
                                            .padding(
                                                bottom = if (useNavRail) {
                                                    if (isLandscapeLayout) 6.dp else 10.dp
                                                } else {
                                                    10.dp
                                                }
                                            ),
                                        contentAlignment = Alignment.BottomEnd
                                    ) {
                                        MiniPlayerProgressHost(
                                            viewModel = viewModel,
                                            track = playback.currentTrack,
                                            isPlaying = playback.isPlaying,
                                            isBuffering = playback.isBuffering,
                                            fallbackDurationMs = playback.durationMs,
                                            collapseState = miniPlayerCollapseState,
                                            onOpenNowPlaying = { showNowPlaying = true },
                                            compact = isLandscapeLayout,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                        }
                    }
                }

                    // Full-screen Now Playing Overlay with lightweight vertical slide + subtle scale transition
                    AnimatedVisibility(
                        visible = showNowPlaying && playback.currentTrack != null,
                        enter = if (reducedMotion) {
                            EnterTransition.None
                        } else {
                            slideInVertically(AppleMotion.mediaSpec(false)) { (it / 5).coerceAtMost(240) } +
                                scaleIn(initialScale = 0.96f, animationSpec = AppleMotion.mediaSpec(false)) +
                                fadeIn(AppleMotion.mediaSpec(false))
                        },
                        exit = if (reducedMotion) {
                            ExitTransition.None
                        } else {
                            slideOutVertically(AppleMotion.mediaSpec(false)) { (it / 5).coerceAtMost(240) } +
                                scaleOut(targetScale = 0.96f, animationSpec = AppleMotion.mediaSpec(false)) +
                                fadeOut(AppleMotion.mediaSpec(false))
                        }
                    ) {
                        NowPlayingSheet(
                            viewModel = viewModel,
                            onDismiss = { showNowPlaying = false },
                            onOpenEqualizer = {
                                showNowPlaying = false
                                navController.navigate(EqualizerRoute)
                            },
                            artworkSharedModifier = Modifier
                        )
                    }

                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .statusBarsPadding()
                            .padding(top = 8.dp)
                    )
                    if (!permissionsOnboardingCompleted) {
                        FirstLaunchPermissionsDialog(
                            onDismissLater = { viewModel.markPermissionsOnboardingCompleted() },
                            onCompleted = { viewModel.markPermissionsOnboardingCompleted() },
                            onPermissionsRefreshed = { viewModel.refreshPermissionStates() }
                        )
                    }
                }
            }
        }
    }

@Composable
private fun MiniPlayerProgressHost(
    viewModel: MusicPlayerViewModel,
    track: com.laughing.musicplayer.core.model.Track?,
    isPlaying: Boolean,
    isBuffering: Boolean,
    fallbackDurationMs: Long,
    collapseState: MiniPlayerCollapseState,
    onOpenNowPlaying: () -> Unit,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val progressState by viewModel.playbackProgress.collectAsStateWithLifecycle()
    val durationMs = progressState.durationMs.takeIf { it > 0L } ?: fallbackDurationMs
    val progress = if (durationMs > 0L) {
        (progressState.positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    AutoCollapsingVinylMiniPlayer(
        track = track,
        isPlaying = isPlaying,
        isBuffering = isBuffering,
        progress = progress,
        collapseState = collapseState,
        onOpenNowPlaying = onOpenNowPlaying,
        onTogglePlayPause = { viewModel.togglePlayPause() },
        onSkipNext = { viewModel.skipNext() },
        compact = compact,
        modifier = modifier
    )
}

private fun isTopLevelTab(destination: androidx.navigation.NavDestination?): Boolean {
    if (destination == null) return false
    return destination.hasRoute<ListenNowRoute>() ||
        destination.hasRoute<LibraryRoute>() ||
        destination.hasRoute<SearchRoute>() ||
        destination.hasRoute<SettingsRoute>()
}
