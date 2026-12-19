package com.laughing.musicplayer.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.laughing.musicplayer.core.model.PlaylistItem
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.ui.theme.LocalMusicPlayerColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdvancedQueueSheet(
    queue: List<Track>,
    currentIndex: Int,
    playlists: List<PlaylistItem>,
    undoBannerMessage: String?,
    compactDensity: Boolean = false,
    onDismiss: () -> Unit,
    onSelectTrack: (Track) -> Unit,
    onMoveItem: (fromIndex: Int, toIndex: Int) -> Boolean,
    onRemoveIndices: (Set<Int>) -> Unit,
    onClearUpcoming: () -> Unit,
    onUndo: () -> Unit,
    onDismissUndo: () -> Unit,
    onBatchFavorite: (List<Track>, Boolean) -> Unit,
    onBatchAddToPlaylist: (playlistId: String, List<Track>) -> Unit,
    onCreatePlaylistAndAdd: (name: String, firstTrack: Track, remaining: List<Track>) -> Unit
) {
    AppleModalBottomSheet(onDismissRequest = onDismiss) {
        AdvancedQueueContent(
            queue = queue,
            currentIndex = currentIndex,
            playlists = playlists,
            undoBannerMessage = undoBannerMessage,
            compactDensity = compactDensity,
            darkBackdrop = false,
            onSelectTrack = onSelectTrack,
            onMoveItem = onMoveItem,
            onRemoveIndices = onRemoveIndices,
            onClearUpcoming = onClearUpcoming,
            onUndo = onUndo,
            onDismissUndo = onDismissUndo,
            onBatchFavorite = onBatchFavorite,
            onBatchAddToPlaylist = onBatchAddToPlaylist,
            onCreatePlaylistAndAdd = onCreatePlaylistAndAdd,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .navigationBarsPadding()
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdvancedQueueContent(
    queue: List<Track>,
    currentIndex: Int,
    playlists: List<PlaylistItem>,
    undoBannerMessage: String?,
    compactDensity: Boolean = false,
    darkBackdrop: Boolean = false,
    onSelectTrack: (Track) -> Unit,
    onMoveItem: (fromIndex: Int, toIndex: Int) -> Boolean,
    onRemoveIndices: (Set<Int>) -> Unit,
    onClearUpcoming: () -> Unit,
    onUndo: () -> Unit,
    onDismissUndo: () -> Unit,
    onBatchFavorite: (List<Track>, Boolean) -> Unit,
    onBatchAddToPlaylist: (playlistId: String, List<Track>) -> Unit,
    onCreatePlaylistAndAdd: (name: String, firstTrack: Track, remaining: List<Track>) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalMusicPlayerColors.current
    val primaryText = if (darkBackdrop) Color.White else colors.textPrimary
    val secondaryText = if (darkBackdrop) Color.White.copy(alpha = 0.72f) else colors.textSecondary
    val cardSurface = if (darkBackdrop) Color.White.copy(alpha = 0.08f) else colors.elevatedSurface
    val activeBg = colors.accent.copy(alpha = if (darkBackdrop) 0.20f else 0.12f)
    val rowMinHeight = if (compactDensity) 52.dp else 64.dp
    val artworkSize = if (compactDensity) 38.dp else 46.dp

    val safeCurrentIndex = currentIndex.takeIf { it in queue.indices } ?: if (queue.isNotEmpty()) 0 else -1
    val currentTrack = queue.getOrNull(safeCurrentIndex)
    val upcomingCount = if (safeCurrentIndex >= 0 && safeCurrentIndex < queue.lastIndex) {
        queue.size - safeCurrentIndex - 1
    } else 0
    val historyCount = safeCurrentIndex.coerceAtLeast(0)

    var selectionMode by remember { mutableStateOf(false) }
    var selectedIndices by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var showHistory by remember { mutableStateOf(false) }
    var showBatchPlaylistDialog by remember { mutableStateOf(false) }

    // Prune out-of-range selected indices when queue changes
    LaunchedEffect(queue.size) {
        if (selectedIndices.isNotEmpty()) {
            val pruned = selectedIndices.filter { it in queue.indices }.toSet()
            selectedIndices = pruned
            if (pruned.isEmpty()) selectionMode = false
        }
    }

    // Drag reorder state
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val rowHeightPx = with(density) { (rowMinHeight + 6.dp).toPx() }
    var draggingQueueIndex by remember { mutableStateOf<Int?>(null) }
    var dragAccumulatedPx by remember { mutableFloatStateOf(0f) }
    val latestQueueSize by rememberUpdatedState(queue.size)
    val latestMoveItem by rememberUpdatedState(onMoveItem)

    val allUpcomingIndices = remember(queue.size, safeCurrentIndex) {
        if (safeCurrentIndex >= 0 && safeCurrentIndex < queue.lastIndex) {
            ((safeCurrentIndex + 1)..queue.lastIndex).toSet()
        } else emptySet()
    }
    val upcomingEntries = remember(queue, safeCurrentIndex) {
        val occMap = HashMap<String, Int>()
        if (safeCurrentIndex >= 0 && safeCurrentIndex < queue.lastIndex) {
            queue.subList(safeCurrentIndex + 1, queue.size).mapIndexed { offset, track ->
                val occ = occMap.getOrDefault(track.id, 0)
                occMap[track.id] = occ + 1
                Triple("qu_${track.id}_$occ", safeCurrentIndex + 1 + offset, track)
            }
        } else emptyList()
    }

    Column(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (selectionMode) "Đã chọn ${selectedIndices.size} bài" else "Hàng đợi phát",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${queue.size} bài hát • $upcomingCount tiếp theo",
                    style = MaterialTheme.typography.labelMedium,
                    color = secondaryText,
                    maxLines = 1
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (upcomingCount > 0 && !selectionMode) {
                    IconButton(
                        onClick = onClearUpcoming,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("queue_clear_upcoming_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = "Xóa danh sách chờ",
                            tint = secondaryText
                        )
                    }
                }
                if (queue.size > 1) {
                    TextButton(
                        onClick = {
                            if (selectionMode) {
                                selectionMode = false
                                selectedIndices = emptySet()
                            } else {
                                selectionMode = true
                            }
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("queue_toggle_select_button")
                    ) {
                        Text(
                            text = if (selectionMode) "Xong" else "Chọn",
                            color = colors.accent,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        // Inline Undo banner
        AnimatedVisibility(
            visible = undoBannerMessage != null,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp)
                    .testTag("queue_undo_banner"),
                shape = RoundedCornerShape(14.dp),
                color = colors.accent.copy(alpha = 0.16f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Undo,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = undoBannerMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = onUndo,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("queue_undo_button")
                    ) {
                        Text("Hoàn tác", color = colors.accent, fontWeight = FontWeight.Bold)
                    }
                    IconButton(
                        onClick = onDismissUndo,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Đóng thông báo hoàn tác",
                            tint = secondaryText,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        // Multi-select toolbar
        AnimatedVisibility(
            visible = selectionMode,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                shape = RoundedCornerShape(14.dp),
                color = cardSurface
            ) {
                val chosenTracks = remember(selectedIndices, queue) {
                    selectedIndices.sorted().mapNotNull { queue.getOrNull(it) }
                }
                val allSelected = allUpcomingIndices.isNotEmpty() && selectedIndices.containsAll(allUpcomingIndices)
                val allFav = chosenTracks.isNotEmpty() && chosenTracks.all { it.isFavorite }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = {
                            selectedIndices = if (allSelected) emptySet() else allUpcomingIndices
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("queue_select_all_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SelectAll,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = primaryText
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (allSelected) "Bỏ chọn" else "Chọn chờ",
                            style = MaterialTheme.typography.labelMedium,
                            color = primaryText
                        )
                    }
                    IconButton(
                        onClick = {
                            if (chosenTracks.isNotEmpty()) {
                                onBatchFavorite(chosenTracks, !allFav)
                            }
                        },
                        enabled = chosenTracks.isNotEmpty(),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("queue_batch_favorite_button")
                    ) {
                        Icon(
                            imageVector = if (allFav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = "Yêu thích các bài đã chọn",
                            tint = if (chosenTracks.isNotEmpty()) colors.accent else secondaryText
                        )
                    }
                    IconButton(
                        onClick = {
                            if (chosenTracks.isNotEmpty()) showBatchPlaylistDialog = true
                        },
                        enabled = chosenTracks.isNotEmpty(),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("queue_batch_playlist_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                            contentDescription = "Thêm các bài đã chọn vào playlist",
                            tint = if (chosenTracks.isNotEmpty()) primaryText else secondaryText
                        )
                    }
                    IconButton(
                        onClick = {
                            if (selectedIndices.isNotEmpty()) {
                                onRemoveIndices(selectedIndices)
                                selectedIndices = emptySet()
                                selectionMode = false
                            }
                        },
                        enabled = selectedIndices.isNotEmpty(),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("queue_batch_delete_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = "Xóa các bài đã chọn khỏi hàng đợi",
                            tint = if (selectedIndices.isNotEmpty()) MaterialTheme.colorScheme.error else secondaryText
                        )
                    }
                }
            }
        }

        if (queue.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .padding(vertical = 36.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                        contentDescription = null,
                        tint = secondaryText,
                        modifier = Modifier.size(40.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Hàng đợi đang trống",
                        style = MaterialTheme.typography.titleMedium,
                        color = primaryText
                    )
                    Text(
                        text = "Chọn một bài hát để bắt đầu phát",
                        style = MaterialTheme.typography.bodySmall,
                        color = secondaryText
                    )
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                contentPadding = PaddingValues(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Collapsible previously played section
                if (historyCount > 0) {
                    item(key = "header_history", contentType = "section_header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { showHistory = !showHistory }
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Đã phát ($historyCount)",
                                style = MaterialTheme.typography.labelLarge,
                                color = secondaryText,
                                fontWeight = FontWeight.SemiBold
                            )
                            Icon(
                                imageVector = if (showHistory) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = if (showHistory) "Thu gọn đã phát" else "Xem đã phát",
                                tint = secondaryText
                            )
                        }
                    }
                    if (showHistory) {
                        val historyItems = queue.subList(0, safeCurrentIndex)
                        itemsIndexed(
                            items = historyItems,
                            key = { idx, item -> "qh_${idx}_${item.id}" },
                            contentType = { _, _ -> "queue_history_item" }
                        ) { idx, item ->
                            QueueTrackRow(
                                item = item,
                                dragKey = "qh_${idx}_${item.id}",
                                queueIndex = idx,
                                isActive = false,
                                isSelected = idx in selectedIndices,
                                selectionMode = selectionMode,
                                isDragging = false,
                                dragOffsetY = 0f,
                                rowMinHeight = rowMinHeight,
                                artworkSize = artworkSize,
                                primaryText = secondaryText,
                                secondaryText = secondaryText.copy(alpha = 0.8f),
                                rowBackground = Color.Transparent,
                                accent = colors.accent,
                                showDragHandle = false,
                                onClick = {
                                    if (selectionMode) {
                                        selectedIndices = selectedIndices.toggle(idx)
                                    } else {
                                        onSelectTrack(item)
                                    }
                                },
                                onMoveUp = null,
                                onMoveDown = null,
                                onDragStart = {},
                                onDragDelta = {},
                                onDragEnd = {},
                                modifier = Modifier.animateItem()
                            )
                        }
                    }
                }

                // Active "Đang phát" section
                if (currentTrack != null) {
                    item(key = "header_active", contentType = "section_header") {
                        Text(
                            text = "Đang phát",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.accent,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
                        )
                    }
                    item(
                        key = "qa_${safeCurrentIndex}_${currentTrack.id}",
                        contentType = "queue_active_item"
                    ) {
                        QueueTrackRow(
                            item = currentTrack,
                            dragKey = "qa_${currentTrack.id}",
                            queueIndex = safeCurrentIndex,
                            isActive = true,
                            isSelected = safeCurrentIndex in selectedIndices,
                            selectionMode = selectionMode,
                            isDragging = false,
                            dragOffsetY = 0f,
                            rowMinHeight = rowMinHeight,
                            artworkSize = artworkSize,
                            primaryText = primaryText,
                            secondaryText = secondaryText,
                            rowBackground = activeBg,
                            accent = colors.accent,
                            showDragHandle = false,
                            onClick = {
                                if (selectionMode) {
                                    selectedIndices = selectedIndices.toggle(safeCurrentIndex)
                                } else {
                                    onSelectTrack(currentTrack)
                                }
                            },
                            onMoveUp = null,
                            onMoveDown = null,
                            onDragStart = {},
                            onDragDelta = {},
                            onDragEnd = {}
                        )
                    }
                }

                // Upcoming "Tiếp theo" section
                item(key = "header_upcoming", contentType = "section_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Tiếp theo ($upcomingCount)",
                            style = MaterialTheme.typography.labelLarge,
                            color = primaryText,
                            fontWeight = FontWeight.Bold
                        )
                        if (upcomingCount > 1 && !selectionMode) {
                            Text(
                                text = "Kéo để sắp xếp • Vuốt để xóa",
                                style = MaterialTheme.typography.labelSmall,
                                color = secondaryText
                            )
                        }
                    }
                }

                if (upcomingEntries.isEmpty()) {
                    item(key = "upcoming_empty", contentType = "empty") {
                        Text(
                            text = "Không còn bài nào trong danh sách chờ.",
                            style = MaterialTheme.typography.bodySmall,
                            color = secondaryText,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp)
                        )
                    }
                } else {
                    itemsIndexed(
                        items = upcomingEntries,
                        key = { _, entry -> entry.first },
                        contentType = { _, _ -> "queue_upcoming_item" }
                    ) { _, (stableKey, actualIdx, item) ->
                        val isDragging = draggingQueueIndex == actualIdx
                        val swipeEnabled = !selectionMode && !isDragging

                        val rowContent: @Composable () -> Unit = {
                            QueueTrackRow(
                                item = item,
                                dragKey = stableKey,
                                queueIndex = actualIdx,
                                isActive = false,
                                isSelected = actualIdx in selectedIndices,
                                selectionMode = selectionMode,
                                isDragging = isDragging,
                                dragOffsetY = if (isDragging) dragAccumulatedPx else 0f,
                                rowMinHeight = rowMinHeight,
                                artworkSize = artworkSize,
                                primaryText = primaryText,
                                secondaryText = secondaryText,
                                rowBackground = if (actualIdx in selectedIndices) activeBg else cardSurface.copy(alpha = if (darkBackdrop) 0.65f else 0.5f),
                                accent = colors.accent,
                                showDragHandle = !selectionMode && upcomingEntries.size > 1,
                                onClick = {
                                    if (selectionMode) {
                                        selectedIndices = selectedIndices.toggle(actualIdx)
                                    } else {
                                        onSelectTrack(item)
                                    }
                                },
                                onMoveUp = if (actualIdx > safeCurrentIndex + 1) {
                                    { onMoveItem(actualIdx, actualIdx - 1) }
                                } else null,
                                onMoveDown = if (actualIdx < queue.lastIndex) {
                                    { onMoveItem(actualIdx, actualIdx + 1) }
                                } else null,
                                onDragStart = {
                                    draggingQueueIndex = actualIdx
                                    dragAccumulatedPx = 0f
                                },
                                onDragDelta = { deltaY ->
                                    val cur = draggingQueueIndex ?: return@QueueTrackRow
                                    dragAccumulatedPx += deltaY
                                    val threshold = rowHeightPx * 0.72f
                                    if (dragAccumulatedPx > threshold && cur < latestQueueSize - 1) {
                                        val moved = latestMoveItem(cur, cur + 1)
                                        if (moved) {
                                            draggingQueueIndex = cur + 1
                                            dragAccumulatedPx -= rowHeightPx
                                        }
                                    } else if (dragAccumulatedPx < -threshold && cur > safeCurrentIndex + 1) {
                                        val moved = latestMoveItem(cur, cur - 1)
                                        if (moved) {
                                            draggingQueueIndex = cur - 1
                                            dragAccumulatedPx += rowHeightPx
                                        }
                                    }
                                },
                                onDragEnd = {
                                    draggingQueueIndex = null
                                    dragAccumulatedPx = 0f
                                }
                            )
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .zIndex(if (isDragging) 1f else 0f)
                                .then(if (isDragging) Modifier else Modifier.animateItem())
                        ) {
                            if (swipeEnabled) {
                                val dismissState = rememberSwipeToDismissBoxState()
                                LaunchedEffect(dismissState.currentValue) {
                                    if (dismissState.currentValue == SwipeToDismissBoxValue.EndToStart) {
                                        onRemoveIndices(setOf(actualIdx))
                                    }
                                }
                                SwipeToDismissBox(
                                    state = dismissState,
                                    enableDismissFromStartToEnd = false,
                                    enableDismissFromEndToStart = true,
                                    backgroundContent = {
                                        val bgColor by animateColorAsState(
                                            targetValue = if (dismissState.targetValue == SwipeToDismissBoxValue.EndToStart) {
                                                MaterialTheme.colorScheme.error.copy(alpha = 0.85f)
                                            } else {
                                                MaterialTheme.colorScheme.error.copy(alpha = 0.25f)
                                            },
                                            label = "queue_swipe_bg"
                                        )
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(bgColor)
                                                .padding(end = 20.dp),
                                            contentAlignment = Alignment.CenterEnd
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Delete,
                                                contentDescription = "Xóa khỏi hàng đợi",
                                                tint = Color.White
                                            )
                                        }
                                    }
                                ) {
                                    rowContent()
                                }
                            } else {
                                rowContent()
                            }
                        }
                    }
                }
            }
        }
    }

    if (showBatchPlaylistDialog) {
        val chosenTracks = selectedIndices.sorted().mapNotNull { queue.getOrNull(it) }
        if (chosenTracks.isNotEmpty()) {
            BatchAddToPlaylistDialog(
                tracks = chosenTracks,
                playlists = playlists,
                onDismiss = { showBatchPlaylistDialog = false },
                onSelectPlaylist = { pl ->
                    onBatchAddToPlaylist(pl.id, chosenTracks)
                    showBatchPlaylistDialog = false
                    selectedIndices = emptySet()
                    selectionMode = false
                },
                onCreateAndAdd = { name ->
                    onCreatePlaylistAndAdd(name, chosenTracks.first(), chosenTracks.drop(1))
                    showBatchPlaylistDialog = false
                    selectedIndices = emptySet()
                    selectionMode = false
                }
            )
        }
    }
}

@Composable
private fun QueueTrackRow(
    item: Track,
    dragKey: String,
    queueIndex: Int,
    isActive: Boolean,
    isSelected: Boolean,
    selectionMode: Boolean,
    isDragging: Boolean,
    dragOffsetY: Float,
    rowMinHeight: androidx.compose.ui.unit.Dp,
    artworkSize: androidx.compose.ui.unit.Dp,
    primaryText: Color,
    secondaryText: Color,
    rowBackground: Color,
    accent: Color,
    showDragHandle: Boolean,
    onClick: () -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    onDragStart: () -> Unit,
    onDragDelta: (Float) -> Unit,
    onDragEnd: () -> Unit,
    modifier: Modifier = Modifier
) {
    val elevation by animateDpAsState(
        targetValue = if (isDragging) 10.dp else 0.dp,
        animationSpec = spring(),
        label = "queue_row_elev"
    )
    val scale by animateFloatAsState(
        targetValue = if (isDragging) 1.02f else 1f,
        animationSpec = spring(),
        label = "queue_row_scale"
    )
    val latestOnDragStart by rememberUpdatedState(onDragStart)
    val latestOnDragDelta by rememberUpdatedState(onDragDelta)
    val latestOnDragEnd by rememberUpdatedState(onDragEnd)
    val accessibilityActions = remember(onMoveUp, onMoveDown) {
        buildList {
            if (onMoveUp != null) {
                add(CustomAccessibilityAction("Di chuyển lên") { onMoveUp(); true })
            }
            if (onMoveDown != null) {
                add(CustomAccessibilityAction("Di chuyển xuống") { onMoveDown(); true })
            }
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                translationY = dragOffsetY
                scaleX = scale
                scaleY = scale
            }
            .semantics {
                if (accessibilityActions.isNotEmpty()) {
                    customActions = accessibilityActions
                }
            },
        shape = RoundedCornerShape(14.dp),
        color = rowBackground,
        shadowElevation = elevation
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = rowMinHeight)
                .clickable(onClick = onClick)
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .testTag("queue_item_row_$queueIndex"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (selectionMode) {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(48.dp)
                        .testTag("queue_select_check_$queueIndex"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = if (isSelected) "Đã chọn ${item.title}" else "Chọn ${item.title}",
                        tint = if (isSelected) accent else secondaryText,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
            ArtworkImage(item.artworkUri, item.title, Modifier.size(artworkSize), 10.dp)
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .basicMarquee()
                        .testTag("queue_item_title_$queueIndex"),
                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                    color = if (isActive) accent else primaryText,
                    style = MaterialTheme.typography.bodyLarge
                )
                Text(
                    text = item.artist,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryText,
                    modifier = Modifier.testTag("queue_item_artist_$queueIndex")
                )
            }
            if (isActive) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = "Đang phát",
                    tint = accent,
                    modifier = Modifier
                        .padding(horizontal = 8.dp)
                        .size(22.dp)
                )
            } else if (showDragHandle) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .pointerInput(dragKey) {
                            detectVerticalDragGestures(
                                onDragStart = { latestOnDragStart() },
                                onDragEnd = { latestOnDragEnd() },
                                onDragCancel = { latestOnDragEnd() },
                                onVerticalDrag = { change, dragAmount ->
                                    change.consume()
                                    latestOnDragDelta(dragAmount)
                                }
                            )
                        }
                        .testTag("queue_drag_handle_$queueIndex"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DragHandle,
                        contentDescription = "Kéo để sắp xếp ${item.title}",
                        tint = secondaryText
                    )
                }
            }
        }
    }
}

@Composable
private fun BatchAddToPlaylistDialog(
    tracks: List<Track>,
    playlists: List<PlaylistItem>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (PlaylistItem) -> Unit,
    onCreateAndAdd: (String) -> Unit
) {
    val colors = LocalMusicPlayerColors.current
    var newName by remember { mutableStateOf("") }
    val userPlaylists = remember(playlists) { playlists.filter { !it.isSmartMix } }

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Thêm ${tracks.size} bài vào playlist",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("Tạo playlist mới") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (newName.isNotBlank()) {
                    Button(
                        onClick = { onCreateAndAdd(newName.trim()) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Tạo và thêm ${tracks.size} bài")
                    }
                }
                if (userPlaylists.isNotEmpty()) {
                    HorizontalDivider()
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                    ) {
                        itemsIndexed(
                            items = userPlaylists,
                            key = { _, pl -> pl.id }
                        ) { _, pl ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onSelectPlaylist(pl) }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = pl.name,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "${pl.trackCount} bài",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            OutlinedButton(onClick = onDismiss) {
                Text("Hủy")
            }
        }
    )
}

private fun Set<Int>.toggle(value: Int): Set<Int> {
    return if (contains(value)) minus(value) else plus(value)
}
