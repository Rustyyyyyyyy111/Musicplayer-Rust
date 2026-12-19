package com.laughing.musicplayer.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.laughing.musicplayer.core.model.AppLayoutConfig
import com.laughing.musicplayer.core.model.DisplayStyle
import com.laughing.musicplayer.core.model.HomeSection
import com.laughing.musicplayer.core.model.LibraryCategory
import com.laughing.musicplayer.core.model.ListDensity
import com.laughing.musicplayer.core.model.NavTab
import com.laughing.musicplayer.core.model.NowPlayingAction
import com.laughing.musicplayer.ui.components.AppleCard
import com.laughing.musicplayer.ui.components.LocalMiniPlayerBottomClearance
import com.laughing.musicplayer.ui.theme.LocalMusicPlayerColors
import com.laughing.musicplayer.ui.viewmodel.MusicPlayerViewModel

@Composable
fun LayoutCustomizationScreen(
    viewModel: MusicPlayerViewModel,
    onBack: () -> Unit
) {
    val colors = LocalMusicPlayerColors.current
    val config by viewModel.layoutConfig.collectAsStateWithLifecycle()
    val bottomClearance = LocalMiniPlayerBottomClearance.current
    var showResetDialog by remember { mutableStateOf(false) }

    BackHandler(onBack = onBack)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("layout_customization_screen")
    ) {
        // Header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("layout_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Quay lại Cài đặt",
                    tint = colors.textPrimary
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Tùy chỉnh bố cục",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary
                )
                Text(
                    text = "Sắp xếp Trang chủ, Thư viện và thanh điều hướng",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = { showResetDialog = true },
                modifier = Modifier
                    .size(48.dp)
                    .testTag("layout_reset_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Restore,
                    contentDescription = "Khôi phục mặc định",
                    tint = colors.accent
                )
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = bottomClearance + 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Live Preview
            item(key = "preview") {
                Column(modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp)) {
                    LayoutSectionTitle("Xem trước trực tiếp")
                    Spacer(modifier = Modifier.height(6.dp))
                    LayoutLivePreviewCard(config = config)
                }
            }

            // Density & Display Style
            item(key = "density_display") {
                Column(modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp)) {
                    LayoutSectionTitle("Mật độ & kiểu hiển thị")
                    Spacer(modifier = Modifier.height(6.dp))
                    AppleCard(cornerRadius = 20.dp) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Mật độ danh sách bài hát",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.textSecondary
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ListDensity.entries.forEach { density ->
                                    FilterChip(
                                        selected = config.listDensity == density,
                                        onClick = { viewModel.updateLayoutConfig(config.copy(listDensity = density)) },
                                        label = { Text(density.labelVi) },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("layout_density_${density.name.lowercase()}")
                                    )
                                }
                            }
                            HorizontalDivider(color = colors.divider)
                            Text(
                                text = "Kiểu hiển thị album & mục khám phá",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.textSecondary
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                DisplayStyle.entries.forEach { style ->
                                    FilterChip(
                                        selected = config.displayStyle == style,
                                        onClick = { viewModel.updateLayoutConfig(config.copy(displayStyle = style)) },
                                        label = { Text(style.labelVi) },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("layout_display_${style.name.lowercase()}")
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Bottom Navigation Tabs
            item(key = "nav_tabs") {
                Column(modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp)) {
                    LayoutSectionTitle("Thanh điều hướng dưới cùng")
                    Text(
                        text = "Nghe nhạc, Thư viện và Cài đặt luôn được giữ bật.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                    AppleCard(cornerRadius = 20.dp) {
                        Column {
                            config.navTabOrder.forEachIndexed { idx, tab ->
                                val visible = tab.mandatory || tab !in config.hiddenNavTabs
                                LayoutReorderToggleRow(
                                    title = tab.labelVi,
                                    subtitle = if (tab.mandatory) "Bắt buộc" else if (visible) "Đang hiển thị" else "Đã ẩn",
                                    checked = visible,
                                    locked = tab.mandatory,
                                    canMoveUp = idx > 0,
                                    canMoveDown = idx < config.navTabOrder.lastIndex,
                                    onToggle = { enabled ->
                                        if (!tab.mandatory) {
                                            val nextHidden = if (enabled) config.hiddenNavTabs - tab else config.hiddenNavTabs + tab
                                            viewModel.updateLayoutConfig(config.copy(hiddenNavTabs = nextHidden))
                                        }
                                    },
                                    onMoveUp = {
                                        viewModel.updateLayoutConfig(
                                            config.copy(navTabOrder = AppLayoutConfig.moveItem(config.navTabOrder, idx, idx - 1))
                                        )
                                    },
                                    onMoveDown = {
                                        viewModel.updateLayoutConfig(
                                            config.copy(navTabOrder = AppLayoutConfig.moveItem(config.navTabOrder, idx, idx + 1))
                                        )
                                    },
                                    testTagPrefix = "layout_nav_${tab.name.lowercase()}"
                                )
                                if (idx < config.navTabOrder.lastIndex) {
                                    HorizontalDivider(color = colors.divider, modifier = Modifier.padding(horizontal = 14.dp))
                                }
                            }
                        }
                    }
                }
            }

            // Home Sections
            item(key = "home_sections") {
                Column(modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp)) {
                    LayoutSectionTitle("Mục trên Trang chủ (Nghe nhạc)")
                    Spacer(modifier = Modifier.height(6.dp))
                    AppleCard(cornerRadius = 20.dp) {
                        Column {
                            config.homeSectionOrder.forEachIndexed { idx, section ->
                                val visible = section !in config.hiddenHomeSections
                                LayoutReorderToggleRow(
                                    title = section.labelVi,
                                    subtitle = section.subtitleVi,
                                    checked = visible,
                                    locked = false,
                                    canMoveUp = idx > 0,
                                    canMoveDown = idx < config.homeSectionOrder.lastIndex,
                                    onToggle = { enabled ->
                                        val nextHidden = if (enabled) config.hiddenHomeSections - section else config.hiddenHomeSections + section
                                        viewModel.updateLayoutConfig(config.copy(hiddenHomeSections = nextHidden))
                                    },
                                    onMoveUp = {
                                        viewModel.updateLayoutConfig(
                                            config.copy(homeSectionOrder = AppLayoutConfig.moveItem(config.homeSectionOrder, idx, idx - 1))
                                        )
                                    },
                                    onMoveDown = {
                                        viewModel.updateLayoutConfig(
                                            config.copy(homeSectionOrder = AppLayoutConfig.moveItem(config.homeSectionOrder, idx, idx + 1))
                                        )
                                    },
                                    testTagPrefix = "layout_home_${section.name.lowercase()}"
                                )
                                if (idx < config.homeSectionOrder.lastIndex) {
                                    HorizontalDivider(color = colors.divider, modifier = Modifier.padding(horizontal = 14.dp))
                                }
                            }
                        }
                    }
                }
            }

            // Library Categories
            item(key = "library_categories") {
                Column(modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp)) {
                    LayoutSectionTitle("Danh mục Thư viện")
                    Spacer(modifier = Modifier.height(6.dp))
                    AppleCard(cornerRadius = 20.dp) {
                        Column {
                            config.libraryCategoryOrder.forEachIndexed { idx, cat ->
                                val locked = cat == LibraryCategory.ALL_SONGS
                                val visible = locked || cat !in config.hiddenLibraryCategories
                                LayoutReorderToggleRow(
                                    title = cat.labelVi,
                                    subtitle = if (locked) "Bắt buộc" else if (visible) "Hiển thị trong Thư viện" else "Đã ẩn",
                                    checked = visible,
                                    locked = locked,
                                    canMoveUp = idx > 0,
                                    canMoveDown = idx < config.libraryCategoryOrder.lastIndex,
                                    onToggle = { enabled ->
                                        if (!locked) {
                                            val nextHidden = if (enabled) config.hiddenLibraryCategories - cat else config.hiddenLibraryCategories + cat
                                            viewModel.updateLayoutConfig(config.copy(hiddenLibraryCategories = nextHidden))
                                        }
                                    },
                                    onMoveUp = {
                                        viewModel.updateLayoutConfig(
                                            config.copy(libraryCategoryOrder = AppLayoutConfig.moveItem(config.libraryCategoryOrder, idx, idx - 1))
                                        )
                                    },
                                    onMoveDown = {
                                        viewModel.updateLayoutConfig(
                                            config.copy(libraryCategoryOrder = AppLayoutConfig.moveItem(config.libraryCategoryOrder, idx, idx + 1))
                                        )
                                    },
                                    testTagPrefix = "layout_lib_${cat.name.lowercase()}"
                                )
                                if (idx < config.libraryCategoryOrder.lastIndex) {
                                    HorizontalDivider(color = colors.divider, modifier = Modifier.padding(horizontal = 14.dp))
                                }
                            }
                        }
                    }
                }
            }

            // Optional Now Playing Buttons
            item(key = "now_playing_actions") {
                Column(modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp)) {
                    LayoutSectionTitle("Nút tùy chọn trên màn hình Đang phát")
                    Spacer(modifier = Modifier.height(6.dp))
                    AppleCard(cornerRadius = 20.dp) {
                        Column {
                            NowPlayingAction.entries.forEachIndexed { idx, action ->
                                val visible = action !in config.hiddenNowPlayingActions
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 54.dp)
                                        .padding(horizontal = 14.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = action.labelVi,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = colors.textPrimary
                                    )
                                    Switch(
                                        checked = visible,
                                        onCheckedChange = { enabled ->
                                            val next = if (enabled) config.hiddenNowPlayingActions - action else config.hiddenNowPlayingActions + action
                                            viewModel.updateLayoutConfig(config.copy(hiddenNowPlayingActions = next))
                                        },
                                        modifier = Modifier.testTag("layout_np_switch_${action.name.lowercase()}")
                                    )
                                }
                                if (idx < NowPlayingAction.entries.lastIndex) {
                                    HorizontalDivider(color = colors.divider, modifier = Modifier.padding(horizontal = 14.dp))
                                }
                            }
                        }
                    }
                }
            }

            item(key = "reset_footer") {
                OutlinedButton(
                    onClick = { showResetDialog = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 760.dp)
                        .heightIn(min = 48.dp)
                        .testTag("layout_reset_footer_button")
                ) {
                    Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Khôi phục bố cục mặc định")
                }
            }
        }
    }

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            title = { Text("Khôi phục bố cục mặc định?") },
            text = { Text("Tất cả thứ tự mục, tab điều hướng, mật độ và nút tùy chọn sẽ quay về thiết lập ban đầu.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.resetLayoutConfig()
                        showResetDialog = false
                    },
                    modifier = Modifier.testTag("layout_reset_confirm_button")
                ) {
                    Text("Khôi phục", color = colors.accent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) {
                    Text("Hủy")
                }
            }
        )
    }
}

@Composable
private fun LayoutSectionTitle(text: String) {
    val colors = LocalMusicPlayerColors.current
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = colors.textPrimary,
        modifier = Modifier.padding(horizontal = 4.dp)
    )
}

@Composable
private fun LayoutLivePreviewCard(config: AppLayoutConfig) {
    val colors = LocalMusicPlayerColors.current
    val visibleSections = config.visibleHomeSections
    val visibleTabs = config.visibleNavTabs
    val rowHeight = if (config.isCompactDensity) 12.dp else 18.dp

    AppleCard(cornerRadius = 20.dp) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (visibleSections.isEmpty()) {
                Text(
                    text = "Tất cả mục trên Trang chủ đang ẩn.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            } else {
                visibleSections.forEach { section ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = colors.elevatedSurface,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = section.labelVi,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary
                            )
                            if (config.displayStyle == DisplayStyle.GRID && section != HomeSection.AI_SMART_MIX) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    repeat(3) {
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(rowHeight + 10.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(colors.accent.copy(alpha = 0.16f))
                                        )
                                    }
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(0.75f)
                                        .height(rowHeight)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(colors.accent.copy(alpha = 0.16f))
                                )
                            }
                        }
                    }
                }
            }
            HorizontalDivider(color = colors.divider)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                visibleTabs.forEach { tab ->
                    Text(
                        text = tab.labelVi,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (tab == NavTab.LISTEN_NOW) colors.accent else colors.textSecondary,
                        fontWeight = if (tab == NavTab.LISTEN_NOW) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun LayoutReorderToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    locked: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onToggle: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    testTagPrefix: String
) {
    val colors = LocalMusicPlayerColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (locked) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = "Bắt buộc",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(
            onClick = onMoveUp,
            enabled = canMoveUp,
            modifier = Modifier
                .size(48.dp)
                .testTag("${testTagPrefix}_up")
        ) {
            Icon(
                imageVector = Icons.Rounded.ArrowUpward,
                contentDescription = "Di chuyển $title lên",
                tint = if (canMoveUp) colors.textPrimary else colors.textSecondary.copy(alpha = 0.35f),
                modifier = Modifier.size(18.dp)
            )
        }
        IconButton(
            onClick = onMoveDown,
            enabled = canMoveDown,
            modifier = Modifier
                .size(48.dp)
                .testTag("${testTagPrefix}_down")
        ) {
            Icon(
                imageVector = Icons.Rounded.ArrowDownward,
                contentDescription = "Di chuyển $title xuống",
                tint = if (canMoveDown) colors.textPrimary else colors.textSecondary.copy(alpha = 0.35f),
                modifier = Modifier.size(18.dp)
            )
        }
        Switch(
            checked = checked,
            enabled = !locked,
            onCheckedChange = onToggle,
            modifier = Modifier.testTag("${testTagPrefix}_toggle")
        )
    }
}
