package com.laughing.musicplayer.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.laughing.musicplayer.BuildConfig
import com.laughing.musicplayer.core.model.CacheLimitOption
import com.laughing.musicplayer.core.model.DownloadStatus
import com.laughing.musicplayer.core.model.EqPreset
import com.laughing.musicplayer.core.model.PlaybackEngineMode
import com.laughing.musicplayer.core.model.ProxyConfig
import com.laughing.musicplayer.core.model.ProxyType
import com.laughing.musicplayer.core.model.TelegramChatType
import com.laughing.musicplayer.core.model.ThemeMode
import com.laughing.musicplayer.data.telegram.TelegramAuthUiState
import com.laughing.musicplayer.ui.components.AppleAlertDialog
import com.laughing.musicplayer.ui.components.AppleCard
import com.laughing.musicplayer.ui.components.AppleModalBottomSheet
import com.laughing.musicplayer.ui.components.ArtworkImage
import com.laughing.musicplayer.ui.components.LocalMiniPlayerBottomClearance
import com.laughing.musicplayer.ui.components.appleFilterChipBorder
import com.laughing.musicplayer.ui.components.appleFilterChipColors
import com.laughing.musicplayer.ui.components.rememberLocalMusicScannerLauncher
import com.laughing.musicplayer.ui.theme.LocalMusicPlayerColors
import com.laughing.musicplayer.ui.viewmodel.MusicPlayerViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: MusicPlayerViewModel,
    onOpenTelegramAuth: () -> Unit,
    onOpenYouTubeAuth: () -> Unit,
    onOpenSourcePicker: (TelegramChatType?) -> Unit,
    onOpenYouTubeSearch: () -> Unit,
    onOpenEqualizer: () -> Unit,
    onOpenCarMode: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenActivityLogs: () -> Unit,
    onOpenNowPlaying: () -> Unit
) {
    val context = LocalContext.current
    val colors = LocalMusicPlayerColors.current
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()
    val cacheSizeBytes by viewModel.cacheSizeBytes.collectAsStateWithLifecycle()
    val tgAuth by viewModel.telegramAuthState.collectAsStateWithLifecycle()
    val isScanningTg by viewModel.isScanningTelegram.collectAsStateWithLifecycle()
    val isYouTubeLoggedIn by viewModel.isYouTubeLoggedIn.collectAsStateWithLifecycle()
    val proxyTestResult by viewModel.proxyTestResult.collectAsStateWithLifecycle()
    val offlineScanState by viewModel.offlineScanState.collectAsStateWithLifecycle()
    val isExportingLogs by viewModel.isExportingLogs.collectAsStateWithLifecycle()
    val isResettingPersonalization by viewModel.isResettingPersonalization.collectAsStateWithLifecycle()
    val rustBridgeStatus = remember(playbackState.activeEngineMode, prefs.playbackEngineMode) {
        viewModel.getRustBridgeStatus()
    }
    val openScannerSheet = rememberLocalMusicScannerLauncher(viewModel)

    LaunchedEffect(viewModel) {
        viewModel.exportLogIntentEvents.collect { share ->
            runCatching {
                context.startActivity(Intent.createChooser(share, "Xuất nhật ký Music Player"))
            }.onFailure {
                viewModel.postStatusMessage("Không tìm thấy ứng dụng để chia sẻ tệp nhật ký")
            }
        }
    }

    var showAppearanceSheet by remember { mutableStateOf(false) }
    var showCacheLimitDialog by remember { mutableStateOf(false) }
    var showProxyDialog by remember { mutableStateOf(false) }
    var showVersionDialog by remember { mutableStateOf(false) }
    var showResetPersonalizationDialog by rememberSaveable { mutableStateOf(false) }
    var hasAllFilesAccess by remember { mutableStateOf(viewModel.hasAllFilesAccessPermission()) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasAllFilesAccess = viewModel.hasAllFilesAccessPermission()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val safTreeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                context.contentResolver.takePersistableUriPermission(uri, flags)
            }
            viewModel.setSafTreeUri(uri)
        }
    }

    val bottomClearance = LocalMiniPlayerBottomClearance.current

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isLandscape = maxWidth >= 600.dp

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag("settings_screen"),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = if (isLandscape) 12.dp else 16.dp,
                bottom = bottomClearance
            ),
            verticalArrangement = Arrangement.spacedBy(if (isLandscape) 14.dp else 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            item {
                Text(
                    text = "Cài đặt",
                    style = if (isLandscape) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.displayLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 760.dp)
                )
            }

            // Section 1: Hiển thị (single consolidated Appearance entry)
            item {
                Column(modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp)) {
                    SettingsSectionHeader("Hiển thị")
                    AppleCard(cornerRadius = 22.dp) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showAppearanceSheet = true }
                                .padding(horizontal = 16.dp, vertical = 14.dp)
                                .testTag("setting_appearance_row"),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = colors.accent.copy(alpha = if (colors.isDark) 0.24f else 0.14f),
                                modifier = Modifier.size(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Filled.Palette,
                                        contentDescription = "Giao diện",
                                        tint = if (colors.themeMode == ThemeMode.LIQUID_GLASS) Color.White else colors.accent,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Giao diện",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.textPrimary
                                )
                                Text(
                                    text = "Chủ đề ứng dụng: ${prefs.themeMode.labelVi}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = when (colors.themeMode) {
                                    ThemeMode.LIQUID_GLASS -> colors.accent
                                    ThemeMode.DARK -> colors.accent.copy(alpha = 0.24f)
                                    ThemeMode.LIGHT -> colors.accent.copy(alpha = 0.14f)
                                },
                                border = BorderStroke(
                                    0.75.dp,
                                    if (colors.themeMode == ThemeMode.LIQUID_GLASS) {
                                        Color.White.copy(alpha = 0.28f)
                                    } else {
                                        colors.accent.copy(alpha = 0.35f)
                                    }
                                ),
                                modifier = Modifier
                                    .semantics(mergeDescendants = true) {}
                                    .testTag("setting_active_theme_badge")
                            ) {
                                Text(
                                    text = prefs.themeMode.labelVi,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (colors.isDark) Color.White else colors.accent,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = colors.textSecondary
                            )
                        }
                    }
                }
            }

        // Section 2: Nguồn nhạc
        item {
            Column(modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp)) {
            SettingsSectionHeader("Nguồn nhạc")
            AppleCard(cornerRadius = 22.dp) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    val tgSubtitle = when (val st = tgAuth) {
                        is TelegramAuthUiState.Authenticated -> "Đã đăng nhập: ${st.displayName}"
                        is TelegramAuthUiState.Unconfigured -> "Chưa cấu hình khóa API"
                        else -> "Đăng nhập Telegram cá nhân (TDLib)"
                    }
                    SettingsNavRow(
                        icon = Icons.AutoMirrored.Filled.Send,
                        title = "Đăng nhập",
                        subtitle = tgSubtitle,
                        onClick = onOpenTelegramAuth,
                        testTag = "setting_tg_login"
                    )
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Filled.CloudSync,
                        title = "Chọn kênh / nhóm / trò chuyện lấy nhạc",
                        subtitle = "Kênh, Siêu nhóm, Forum Topics & Tin nhắn riêng",
                        onClick = { onOpenSourcePicker(null) },
                        testTag = "setting_tg_sources"
                    )
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Filled.Sync,
                        title = if (isScanningTg) "Đang đồng bộ..." else "Đồng bộ ngay",
                        subtitle = if (isScanningTg) {
                            "Đang quét danh sách bài hát mới từ Telegram"
                        } else {
                            "Quét thủ công các nguồn Telegram đã chọn"
                        },
                        onClick = {
                            if (!isScanningTg) viewModel.scanSelectedTelegramSources()
                        },
                        testTag = "setting_tg_sync_now"
                    )
                    SettingsDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenYouTubeAuth)
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                            .testTag("setting_yt_login"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AccountCircle,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Đăng nhập YouTube",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.textPrimary
                            )
                            Text(
                                text = if (isYouTubeLoggedIn) "Đã đăng nhập" else "Chưa đăng nhập",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isYouTubeLoggedIn) colors.accent else colors.textSecondary
                            )
                        }
                        if (isYouTubeLoggedIn) {
                            TextButton(
                                onClick = { viewModel.logoutYouTube() },
                                modifier = Modifier.testTag("setting_yt_logout")
                            ) {
                                Text("Đăng xuất", color = colors.accent)
                            }
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = colors.textSecondary
                            )
                        }
                    }
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Filled.PlayArrow,
                        title = "YouTube Music",
                        subtitle = "Tìm kiếm & tải về MP3/M4A/OPUS",
                        onClick = onOpenYouTubeSearch,
                        testTag = "setting_yt_music"
                    )
                    SettingsDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !offlineScanState.isScanning) { openScannerSheet() }
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                            .testTag("setting_scan_local_music"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.accent.copy(alpha = 0.16f),
                            modifier = Modifier.size(40.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Filled.FolderOpen,
                                    contentDescription = "Quét nhạc trong máy",
                                    tint = colors.accent,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Quét nhạc trong máy",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary
                            )
                            Text(
                                text = when {
                                    offlineScanState.isScanning -> {
                                        val current = offlineScanState.currentTitle
                                            .takeIf { it.isNotBlank() }
                                            ?.let { " • $it" }
                                            .orEmpty()
                                        "Đang quét (${offlineScanState.scannedCount} bài hát)$current"
                                    }
                                    !offlineScanState.lastSummaryMessage.isNullOrBlank() ->
                                        offlineScanState.lastSummaryMessage!!
                                    else -> "Quét toàn bộ thiết bị hoặc chọn thư mục (.mp3, .m4a, .flac, .opus, .wav, .ogg)"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (!offlineScanState.lastSummaryMessage.isNullOrBlank() || offlineScanState.isScanning) {
                                    colors.accent
                                } else {
                                    colors.textSecondary
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = when (colors.themeMode) {
                                ThemeMode.LIQUID_GLASS -> colors.accent
                                ThemeMode.DARK -> colors.accent.copy(alpha = 0.24f)
                                ThemeMode.LIGHT -> colors.accent.copy(alpha = 0.14f)
                            },
                            border = BorderStroke(
                                0.75.dp,
                                if (colors.themeMode == ThemeMode.LIQUID_GLASS) {
                                    Color.White.copy(alpha = 0.28f)
                                } else {
                                    colors.accent.copy(alpha = 0.35f)
                                }
                            )
                        ) {
                            Text(
                                text = if (offlineScanState.isScanning) "Đang quét" else "Quét ngay",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (colors.isDark) Color.White else colors.accent,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                    if (offlineScanState.isScanning) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                                .height(3.dp)
                                .testTag("setting_scan_progress"),
                            color = colors.accent,
                            trackColor = colors.divider
                        )
                    }
                    SettingsDivider()
                    SettingsToggleRow(
                        title = "Đồng bộ tự động",
                        subtitle = "Tự động quét bài hát mới từ Telegram bằng WorkManager",
                        checked = prefs.autoSyncTelegram,
                        onCheckedChange = { viewModel.setAutoSync(it) },
                        testTag = "setting_auto_sync"
                    )
                    SettingsDivider()
                    SettingsToggleRow(
                        title = "Bao gồm tin nhắn thoại",
                        subtitle = "Lập chỉ mục cả Voice Note / tin nhắn thoại Telegram",
                        checked = prefs.includeVoiceMessages,
                        onCheckedChange = { viewModel.setIncludeVoice(it) }
                    )
                }
            }
            }
        }

        // Section 3: Nhạc và phát lại
        item {
            Column(modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp)) {
            SettingsSectionHeader("Nhạc và phát lại")
            AppleCard(cornerRadius = 22.dp) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                            .testTag("setting_playback_engine_card"),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.GraphicEq,
                                    contentDescription = "Động cơ phát nhạc",
                                    tint = colors.accent,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(14.dp))
                                Column {
                                    Text(
                                        text = "Động cơ phát nhạc",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = colors.textPrimary
                                    )
                                    Text(
                                        text = if (playbackState.engineSwitchInProgress) {
                                            "Đang chuyển: ${playbackState.activeEngineBackendLabel}"
                                        } else {
                                            "Đang chạy: ${playbackState.activeEngineBackendLabel} • Lõi: ${rustBridgeStatus.backendLabel}"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val isExoSelected = prefs.playbackEngineMode == PlaybackEngineMode.EXOPLAYER
                            val isRustSelected = prefs.playbackEngineMode == PlaybackEngineMode.RUST_ENGINE
                            val switching = playbackState.engineSwitchInProgress
                            FilterChip(
                                selected = isExoSelected,
                                enabled = !switching,
                                onClick = { viewModel.setPlaybackEngineMode(PlaybackEngineMode.EXOPLAYER) },
                                label = {
                                    Text(
                                        text = "ExoPlayer (Media3)",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                colors = appleFilterChipColors(),
                                border = appleFilterChipBorder(isExoSelected),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("engine_mode_exoplayer")
                            )
                            FilterChip(
                                selected = isRustSelected,
                                enabled = !switching,
                                onClick = { viewModel.setPlaybackEngineMode(PlaybackEngineMode.RUST_ENGINE) },
                                label = {
                                    Text(
                                        text = "Rust Audio Engine",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                colors = appleFilterChipColors(),
                                border = appleFilterChipBorder(isRustSelected),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("engine_mode_rust")
                            )
                        }
                    }
                    SettingsDivider()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                            .testTag("setting_crossfade")
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.GraphicEq,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(14.dp))
                                Column {
                                    Text(
                                        text = "Crossfade",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = colors.textPrimary
                                    )
                                    Text(
                                        text = "Chuyển mượt giữa các bài hát (0–12 giây)",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.textSecondary
                                    )
                                }
                            }
                            Text(
                                text = if (prefs.crossfadeSeconds == 0) "Tắt" else "${prefs.crossfadeSeconds} giây",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.accent
                            )
                        }
                        Slider(
                            value = prefs.crossfadeSeconds.toFloat(),
                            onValueChange = { viewModel.setCrossfadeSeconds(it.roundToInt().coerceIn(0, 12)) },
                            valueRange = 0f..12f,
                            steps = 11,
                            colors = SliderDefaults.colors(
                                thumbColor = colors.accent,
                                activeTrackColor = colors.accent,
                                inactiveTrackColor = colors.divider
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                                .testTag("setting_crossfade_slider")
                        )
                    }
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Filled.GraphicEq,
                        title = "Equalizer",
                        subtitle = if (prefs.eqState.enabled) "Bật • ${prefs.eqState.preset.displayNameVi}" else "Đang tắt",
                        onClick = onOpenEqualizer,
                        testTag = "setting_equalizer"
                    )
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Filled.Lyrics,
                        title = "Lyrics",
                        subtitle = "Đồng bộ LRC, LRCLIB & căn chỉnh độ trễ",
                        onClick = onOpenNowPlaying,
                        testTag = "setting_lyrics"
                    )
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Filled.DirectionsCar,
                        title = "Chế độ lái xe",
                        subtitle = "Giao diện tương phản cao, nút điều khiển lớn",
                        onClick = onOpenCarMode,
                        testTag = "setting_car_mode"
                    )
                    SettingsDivider()
                    SettingsToggleRow(
                        title = "Lời bài hát trên Màn hình khóa & Thông báo",
                        subtitle = "Hiển thị trực tiếp từng câu lời bài hát (.lrc) theo thời gian thực trên MediaStyle Notification",
                        checked = prefs.showLyricsOnLockScreen,
                        onCheckedChange = { viewModel.setShowLyricsOnLockScreen(it) },
                        testTag = "setting_lockscreen_lyrics"
                    )
                    SettingsDivider()
                    SettingsToggleRow(
                        title = "Tự động phát bài tiếp theo",
                        subtitle = "Phát liên tục hoặc tự gợi ý bài phù hợp khi hết hàng đợi",
                        checked = prefs.autoPlayNext,
                        onCheckedChange = { viewModel.setAutoPlayNext(it) },
                        testTag = "setting_auto_next"
                    )
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Filled.Refresh,
                        title = "Đặt lại đề xuất & lịch sử nghe",
                        subtitle = if (isResettingPersonalization) {
                            "Đang đặt lại dữ liệu cá nhân hóa..."
                        } else {
                            "Xóa lịch sử nghe, lượt phát và dữ liệu cá nhân hóa đề xuất"
                        },
                        enabled = !isResettingPersonalization,
                        onClick = { showResetPersonalizationDialog = true },
                        testTag = "setting_reset_personalization"
                    )
                }
            }
            }
        }

        // Section 4: Bộ nhớ
        item {
            Column(modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp)) {
            SettingsSectionHeader("Bộ nhớ")
            AppleCard(cornerRadius = 22.dp) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SettingsNavRow(
                        icon = Icons.Filled.Folder,
                        title = "Thư mục tải nhạc",
                        subtitle = if (prefs.safTreeUri != null) {
                            "SAF tùy chỉnh (Mặc định: ${viewModel.getUnifiedDownloadDisplayPath()})"
                        } else {
                            viewModel.getUnifiedDownloadDisplayPath()
                        },
                        onClick = { safTreeLauncher.launch(null) },
                        testTag = "setting_download_dir"
                    )
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Filled.FolderOpen,
                        title = "Quyền lưu trữ trực tiếp (All Files)",
                        subtitle = if (hasAllFilesAccess) {
                            "Đã cấp quyền ghi thẳng vào /sdcard/Music/Musicplayer/"
                        } else {
                            "Nhấn để cấp quyền lưu trực tiếp vào /sdcard/Music/Musicplayer/"
                        },
                        onClick = {
                            runCatching { context.startActivity(viewModel.buildAllFilesAccessIntent()) }
                        },
                        testTag = "setting_manage_storage_perm"
                    )
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Filled.Storage,
                        title = "Dung lượng cache",
                        subtitle = formatBytesReadable(cacheSizeBytes),
                        onClick = { showCacheLimitDialog = true },
                        testTag = "setting_cache_size"
                    )
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Filled.Storage,
                        title = "Giới hạn cache",
                        subtitle = formatBytesReadable(prefs.cacheLimitBytes),
                        onClick = { showCacheLimitDialog = true },
                        testTag = "setting_cache_limit"
                    )
                    SettingsDivider()
                    SettingsToggleRow(
                        title = "Tự tải trước",
                        subtitle = "Tải trước bài kế tiếp để chuyển bài không giật lag",
                        checked = prefs.preloadNextTrack,
                        onCheckedChange = { viewModel.setPreloadNext(it) },
                        testTag = "setting_preload_next"
                    )
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Filled.CleaningServices,
                        title = "Dọn bộ đệm",
                        subtitle = "Chỉ xóa cache tạm, giữ nguyên bài hát đã lưu",
                        onClick = { viewModel.clearTemporaryCache() },
                        testTag = "setting_clear_cache"
                    )
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Filled.Download,
                        title = "Quản lý bài tải",
                        subtitle = "Xem tiến độ, tạm dừng, thử lại hoặc xóa tệp cục bộ",
                        onClick = onOpenDownloads,
                        testTag = "setting_manage_offline"
                    )
                }
            }
            }
        }

        // Section 5: Hệ thống
        item {
            Column(modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp)) {
            SettingsSectionHeader("Hệ thống")
            AppleCard(cornerRadius = 22.dp) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SettingsNavRow(
                        icon = Icons.Filled.BugReport,
                        title = "Nhật ký hoạt động",
                        subtitle = "Ghi nhận tối đa 1.000 sự kiện đã lọc thông tin nhạy cảm",
                        onClick = onOpenActivityLogs,
                        testTag = "setting_activity_logs"
                    )
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Filled.Share,
                        title = "Xuất log",
                        subtitle = if (isExportingLogs) "Đang tạo tệp nhật ký..." else "Chia sẻ tệp nhật ký lỗi (.txt)",
                        enabled = !isExportingLogs,
                        onClick = { viewModel.exportLogs() },
                        testTag = "setting_export_logs"
                    )
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Filled.VpnLock,
                        title = "Proxy HTTP / SOCKS5",
                        subtitle = if (prefs.proxyConfig.type == ProxyType.NONE) "Không dùng Proxy" else "${prefs.proxyConfig.type.name}: ${prefs.proxyConfig.host}:${prefs.proxyConfig.port}",
                        onClick = { showProxyDialog = true },
                        testTag = "setting_proxy"
                    )
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Filled.Info,
                        title = "Thông tin phiên bản",
                        subtitle = "Music Player v${BuildConfig.VERSION_NAME} (arm64-v8a)",
                        onClick = { showVersionDialog = true },
                        testTag = "setting_version_info"
                    )
                }
            }
            }
        }
    }
    }

    if (showAppearanceSheet) {
        AppleModalBottomSheet(onDismissRequest = { showAppearanceSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp)
                    .testTag("appearance_selector_sheet"),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Chọn giao diện",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary
                )
                Text(
                    text = "Tùy chỉnh phong cách hiển thị và hiệu ứng nền phát nhạc.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary
                )

                val themeOptions = listOf(
                    Triple(ThemeMode.LIGHT, "Chế độ sáng", "Nền sáng tinh tế kiểu Apple Music") to (Icons.Filled.BrightnessHigh to "setting_theme_light"),
                    Triple(ThemeMode.DARK, "Chế độ tối", "Nền đen OLED thuần túy tiết kiệm pin") to (Icons.Filled.DarkMode to "setting_theme_dark"),
                    Triple(ThemeMode.LIQUID_GLASS, "Liquid Glass", "Nền mờ chuyển sắc theo ảnh bìa bài hát") to (Icons.Filled.AutoAwesome to "setting_theme_liquid_glass")
                )

                themeOptions.forEach { (modeInfo, iconAndTag) ->
                    val (mode, label, desc) = modeInfo
                    val (icon, tag) = iconAndTag
                    val selected = prefs.themeMode == mode
                    Surface(
                        onClick = { viewModel.setThemeMode(mode) },
                        shape = RoundedCornerShape(16.dp),
                        color = colors.modalCardSurface,
                        border = BorderStroke(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) colors.accent else colors.modalBorder
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(tag)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) colors.accent.copy(alpha = 0.18f) else colors.modalSurface,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = label,
                                        tint = if (selected) colors.accent else colors.textSecondary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.textPrimary
                                )
                                Text(
                                    text = desc,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textSecondary
                                )
                            }
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = "Đang chọn",
                                    tint = colors.accent
                                )
                            }
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.modalCardSurface,
                    border = BorderStroke(1.dp, colors.modalBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    SettingsToggleRow(
                        title = "Lời bài hát trên Màn hình khóa",
                        subtitle = "Hiển thị lời bài hát đồng bộ trên thông báo phát nhạc",
                        checked = prefs.showLyricsOnLockScreen,
                        onCheckedChange = { viewModel.setShowLyricsOnLockScreen(it) }
                    )
                }

                TextButton(
                    onClick = { showAppearanceSheet = false },
                    modifier = Modifier
                        .align(Alignment.End)
                        .heightIn(min = 48.dp)
                        .testTag("appearance_sheet_close_btn")
                ) {
                    Text("Đóng", color = colors.accent, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    if (showCacheLimitDialog) {
        var customMb by remember { mutableStateOf("4096") }
        AppleAlertDialog(
            onDismissRequest = { showCacheLimitDialog = false },
            title = { Text("Giới hạn bộ nhớ đệm (Cache)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        CacheLimitOption.GB_1,
                        CacheLimitOption.GB_2,
                        CacheLimitOption.GB_3,
                        CacheLimitOption.GB_5
                    ).forEach { opt ->
                        TextButton(onClick = {
                            viewModel.setCacheLimitBytes(opt.bytes)
                            showCacheLimitDialog = false
                        }) { Text(opt.labelVi) }
                    }
                    OutlinedTextField(
                        value = customMb,
                        onValueChange = { customMb = it },
                        label = { Text("Tùy chỉnh (MB)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true
                    )
                    Button(onClick = {
                        val mb = customMb.toLongOrNull()?.coerceAtLeast(128L) ?: 2048L
                        viewModel.setCacheLimitBytes(mb * 1024L * 1024L)
                        showCacheLimitDialog = false
                    }) { Text("Áp dụng tùy chỉnh") }
                }
            },
            confirmButton = { TextButton(onClick = { showCacheLimitDialog = false }) { Text("Đóng") } }
        )
    }

    if (showProxyDialog) {
        var pType by remember { mutableStateOf(prefs.proxyConfig.type) }
        var host by remember { mutableStateOf(prefs.proxyConfig.host) }
        var port by remember { mutableStateOf(prefs.proxyConfig.port.toString()) }
        var user by remember { mutableStateOf(prefs.proxyConfig.username) }
        var pass by remember { mutableStateOf(prefs.proxyConfig.password) }

        AppleAlertDialog(
            onDismissRequest = { showProxyDialog = false },
            title = { Text("Cấu hình Proxy") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ProxyType.entries.forEach { t ->
                            val selected = pType == t
                            FilterChip(
                                selected = selected,
                                onClick = { pType = t },
                                label = { Text(t.name) },
                                colors = appleFilterChipColors(),
                                border = appleFilterChipBorder(selected)
                            )
                        }
                    }
                    OutlinedTextField(value = host, onValueChange = { host = it }, label = { Text("Máy chủ (Host)") }, singleLine = true)
                    OutlinedTextField(
                        value = port,
                        onValueChange = { port = it },
                        label = { Text("Cổng (Port)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true
                    )
                    OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text("Tên đăng nhập (Tùy chọn)") }, singleLine = true)
                    OutlinedTextField(
                        value = pass,
                        onValueChange = { pass = it },
                        label = { Text("Mật khẩu (Tùy chọn)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                    proxyTestResult?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.accent)
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        viewModel.testProxyConnection(
                            ProxyConfig(pType, host.trim(), port.toIntOrNull() ?: 1080, user.trim(), pass)
                        )
                    }) { Text("Kiểm tra") }
                    Button(onClick = {
                        viewModel.updateProxyConfig(
                            ProxyConfig(pType, host.trim(), port.toIntOrNull() ?: 1080, user.trim(), pass)
                        )
                        showProxyDialog = false
                    }) { Text("Lưu") }
                }
            },
            dismissButton = { TextButton(onClick = { showProxyDialog = false }) { Text("Đóng") } }
        )
    }

    if (showVersionDialog) {
        AppleAlertDialog(
            onDismissRequest = { showVersionDialog = false },
            title = { Text("Music Player v${BuildConfig.VERSION_NAME}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Ngôn ngữ mặc định: Tiếng Việt (vi-VN)")
                    Text("Kiến trúc bản dựng: arm64-v8a (không tương thích máy 32-bit hoặc giả lập x86/x86_64)")
                    Text("Động cơ âm thanh: ${playbackState.activeEngineBackendLabel} + Rust Core (${rustBridgeStatus.backendLabel}) + 10-Band Biquad EQ + Dual-Deck Crossfade + Telegram TDLib")
                }
            },
            confirmButton = {
                TextButton(onClick = { showVersionDialog = false }) { Text("Đóng") }
            }
        )
    }

    if (showResetPersonalizationDialog) {
        AppleAlertDialog(
            onDismissRequest = {
                if (!isResettingPersonalization) {
                    showResetPersonalizationDialog = false
                }
            },
            title = { Text("Đặt lại đề xuất & lịch sử nghe?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Thao tác này sẽ xóa toàn bộ lịch sử nghe gần đây, lượt phát của bài hát, dữ liệu hành vi cá nhân hóa, Mix Cá Nhân AI đã tạo và bộ đệm đề xuất YouTube.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "Danh sách Yêu thích, các playlist do bạn tạo, tệp nhạc Offline, phiên Telegram/YouTube và cài đặt âm thanh vẫn được giữ nguyên.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isResettingPersonalization,
                    onClick = {
                        viewModel.resetRecommendationsAndHistory()
                        showResetPersonalizationDialog = false
                    },
                    modifier = Modifier.testTag("confirm_reset_personalization_btn")
                ) {
                    Text("Đặt lại", color = colors.accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isResettingPersonalization,
                    onClick = { showResetPersonalizationDialog = false },
                    modifier = Modifier.testTag("cancel_reset_personalization_btn")
                ) {
                    Text("Hủy")
                }
            }
        )
    }
}

@Composable
fun DownloadsManagerScreen(
    viewModel: MusicPlayerViewModel,
    onBack: () -> Unit
) {
    val colors = LocalMusicPlayerColors.current
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val allTracks by viewModel.allTracks.collectAsStateWithLifecycle()
    var filterStatus by remember { mutableStateOf<DownloadStatus?>(null) }

    val filtered = remember(downloads, filterStatus) {
        if (filterStatus == null) downloads else downloads.filter { it.status == filterStatus }
    }

    val downloadsBottomClearance = LocalMiniPlayerBottomClearance.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("downloads_manager_screen")
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại", tint = colors.accent)
                }
                Text("Quản lý bài tải", style = MaterialTheme.typography.headlineMedium, color = colors.textPrimary)
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    val selected = filterStatus == null
                    FilterChip(
                        selected = selected,
                        onClick = { filterStatus = null },
                        label = { Text("Tất cả (${downloads.size})") },
                        colors = appleFilterChipColors(),
                        border = appleFilterChipBorder(selected)
                    )
                }
                items(
                    listOf(
                        DownloadStatus.DOWNLOADING,
                        DownloadStatus.QUEUED,
                        DownloadStatus.COMPLETED,
                        DownloadStatus.PAUSED,
                        DownloadStatus.FAILED
                    )
                ) { st ->
                    val selected = filterStatus == st
                    FilterChip(
                        selected = selected,
                        onClick = { filterStatus = st },
                        label = { Text(st.labelVi) },
                        colors = appleFilterChipColors(),
                        border = appleFilterChipBorder(selected)
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = downloadsBottomClearance),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (filtered.isEmpty()) {
                item {
                    AppleCard(cornerRadius = 20.dp) {
                        Text(
                            text = "Không có tác vụ tải về nào. Tệp đã lưu được đặt tại /sdcard/Music/Musicplayer/.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(20.dp)
                        )
                    }
                }
            } else {
                items(filtered, key = { it.id }) { item ->
                    val linkedTrack = allTracks.firstOrNull { it.id == item.trackId }
                    AppleCard(cornerRadius = 18.dp) {
                        Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.title, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${item.artist} • ${item.source.labelVi} • ${item.status.labelVi}", style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
                                }
                                Row {
                                    if (item.status == DownloadStatus.DOWNLOADING && linkedTrack != null) {
                                        IconButton(onClick = { viewModel.pauseDownload(linkedTrack) }) {
                                            Icon(Icons.Filled.Pause, contentDescription = "Tạm dừng", tint = colors.accent)
                                        }
                                    }
                                    if (item.status == DownloadStatus.FAILED || item.status == DownloadStatus.PAUSED) {
                                        IconButton(onClick = { viewModel.retryDownload(item) }) {
                                            Icon(Icons.Filled.Refresh, contentDescription = "Thử lại", tint = colors.accent)
                                        }
                                    }
                                    if (linkedTrack != null && item.status == DownloadStatus.COMPLETED) {
                                        IconButton(onClick = { viewModel.deleteLocalTrackOnly(linkedTrack) }) {
                                            Icon(Icons.Filled.DeleteOutline, contentDescription = "Xóa bản cục bộ", tint = colors.textSecondary)
                                        }
                                    }
                                }
                            }
                            if (item.totalBytes > 0) {
                                val pct = (item.bytesDownloaded.toFloat() / item.totalBytes.toFloat()).coerceIn(0f, 1f)
                                LinearProgressIndicator(
                                    progress = { pct },
                                    modifier = Modifier.fillMaxWidth().height(4.dp),
                                    color = colors.accent,
                                    trackColor = colors.divider
                                )
                            }
                            if (!item.errorMessage.isNullOrBlank()) {
                                Text(item.errorMessage, style = MaterialTheme.typography.labelMedium, color = colors.accent)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CarModeScreen(
    viewModel: MusicPlayerViewModel,
    onBack: () -> Unit
) {
    val colors = LocalMusicPlayerColors.current
    val playback by viewModel.playbackState.collectAsStateWithLifecycle()
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val track = playback.currentTrack

    Surface(
        modifier = Modifier.fillMaxSize().testTag("car_mode_screen"),
        color = Color.Black
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(onClick = onBack, modifier = Modifier.height(52.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = Color.White)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Thoát Chế độ xe", color = Color.White)
                }
                OutlinedButton(
                    onClick = {
                        val targetPreset = if (prefs.eqState.preset == EqPreset.CAR_AUDIO) EqPreset.FLAT else EqPreset.CAR_AUDIO
                        viewModel.selectEqPreset(targetPreset)
                    },
                    modifier = Modifier.height(52.dp)
                ) {
                    Icon(Icons.Filled.GraphicEq, contentDescription = null, tint = colors.accent)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        if (prefs.eqState.preset == EqPreset.CAR_AUDIO) "Car EQ: Bật" else "Bật Car EQ",
                        color = Color.White
                    )
                }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                ArtworkImage(
                    artworkUri = track?.artworkUri,
                    contentDescription = track?.title ?: "Music Player",
                    modifier = Modifier.size(180.dp),
                    cornerRadius = 28.dp
                )
                Text(
                    text = track?.title ?: "Chưa phát bài hát",
                    style = MaterialTheme.typography.headlineLarge,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = track?.artist ?: "Chọn bài từ hàng đợi",
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.LightGray,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    modifier = Modifier
                        .size(84.dp)
                        .clip(CircleShape)
                        .clickable { viewModel.skipPrevious() },
                    shape = CircleShape,
                    color = Color.DarkGray
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.SkipPrevious, contentDescription = "Bài trước", tint = Color.White, modifier = Modifier.size(44.dp))
                    }
                }
                Surface(
                    modifier = Modifier
                        .size(104.dp)
                        .clip(CircleShape)
                        .clickable { viewModel.togglePlayPause() }
                        .testTag("car_mode_play_pause"),
                    shape = CircleShape,
                    color = colors.accent
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (playback.isBuffering) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .size(46.dp)
                                    .testTag("car_mode_loading_spinner"),
                                strokeWidth = 4.dp,
                                color = Color.White
                            )
                        } else {
                            Icon(
                                imageVector = if (playback.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (playback.isPlaying) "Tạm dừng" else "Phát",
                                tint = Color.White,
                                modifier = Modifier.size(54.dp)
                            )
                        }
                    }
                }
                Surface(
                    modifier = Modifier
                        .size(84.dp)
                        .clip(CircleShape)
                        .clickable { viewModel.skipNext() },
                    shape = CircleShape,
                    color = Color.DarkGray
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.SkipNext, contentDescription = "Bài tiếp theo", tint = Color.White, modifier = Modifier.size(44.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun ActivityLogsScreen(
    viewModel: MusicPlayerViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val colors = LocalMusicPlayerColors.current
    val logs by viewModel.activityLogs.collectAsStateWithLifecycle()
    val isExportingLogs by viewModel.isExportingLogs.collectAsStateWithLifecycle()
    val formatter = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    var selectedFilter by remember { mutableStateOf("ALL") }

    val filteredLogs = remember(logs, selectedFilter) {
        when (selectedFilter) {
            "ERRORS" -> logs.filter { it.level.equals("ERROR", true) || it.level.equals("WARN", true) }
            "TELEGRAM" -> logs.filter { it.category.contains("TG", true) || it.category.contains("TELEGRAM", true) }
            "YOUTUBE" -> logs.filter { it.category.contains("YT", true) || it.category.contains("YOUTUBE", true) }
            "PLAYBACK" -> logs.filter {
                it.category.contains("PLAY", true) || it.category.contains("AUDIO", true) ||
                    it.category.contains("AUTO", true) || it.category.contains("CAST", true)
            }
            "STORAGE" -> logs.filter {
                it.category.contains("OFFLINE", true) || it.category.contains("STORAGE", true) ||
                    it.category.contains("CACHE", true) || it.category.contains("DOWNLOAD", true) ||
                    it.category.contains("TAG", true)
            }
            else -> logs
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.exportLogIntentEvents.collect { share ->
            runCatching {
                context.startActivity(Intent.createChooser(share, "Xuất log Music Player"))
            }.onFailure {
                viewModel.postStatusMessage("Không tìm thấy ứng dụng để chia sẻ tệp nhật ký")
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("activity_logs_screen")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại", tint = colors.accent)
                }
                Text("Nhật ký (${filteredLogs.size})", style = MaterialTheme.typography.headlineMedium, color = colors.textPrimary)
            }
            Row {
                TextButton(onClick = { viewModel.clearActivityLogs() }) { Text("Xóa", color = colors.textSecondary) }
                TextButton(
                    onClick = { viewModel.exportLogs() },
                    enabled = !isExportingLogs
                ) {
                    Text(
                        text = if (isExportingLogs) "Đang xuất..." else "Xuất log",
                        color = if (isExportingLogs) colors.textSecondary else colors.accent
                    )
                }
            }
        }

        val filterChips = remember {
            listOf(
                "ALL" to "Tất cả",
                "ERRORS" to "Lỗi / Cảnh báo",
                "TELEGRAM" to "Telegram",
                "YOUTUBE" to "YouTube",
                "PLAYBACK" to "Phát nhạc",
                "STORAGE" to "Lưu trữ & Tải"
            )
        }
        val logsBottomClearance = LocalMiniPlayerBottomClearance.current
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(filterChips, key = { it.first }) { (key, label) ->
                val selected = selectedFilter == key
                FilterChip(
                    selected = selected,
                    onClick = { selectedFilter = key },
                    label = { Text(label) },
                    colors = appleFilterChipColors(),
                    border = appleFilterChipBorder(selected)
                )
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = logsBottomClearance),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (filteredLogs.isEmpty()) {
                item {
                    AppleCard(cornerRadius = 16.dp) {
                        Text(
                            text = "Không có sự kiện nào trong mục lọc này.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            } else {
                items(filteredLogs, key = { "${it.id}_${it.timestampMs}" }) { log ->
                    AppleCard(cornerRadius = 14.dp) {
                        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "[${log.level}] ${log.category}",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (log.level == "ERROR") colors.accent else colors.textPrimary
                                )
                                Text(
                                    text = formatter.format(Date(log.timestampMs)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(log.message, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionHeader(title: String) {
    val colors = LocalMusicPlayerColors.current
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = colors.textPrimary,
        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
    )
}

@Composable
private fun SettingsDivider() {
    val colors = LocalMusicPlayerColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 52.dp)
            .height(0.5.dp)
            .background(colors.divider)
    )
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    testTag: String? = null
) {
    val colors = LocalMusicPlayerColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = colors.accent, modifier = Modifier.size(22.dp))
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = colors.textSecondary)
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String? = null
) {
    val colors = LocalMusicPlayerColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = colors.accent)
        )
    }
}

private fun formatBytesReadable(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        String.format(Locale.US, "%.2f GB", mb / 1024.0)
    } else {
        String.format(Locale.US, "%.1f MB", mb)
    }
}
