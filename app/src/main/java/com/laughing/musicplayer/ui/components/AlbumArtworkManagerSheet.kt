package com.laughing.musicplayer.ui.components

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ImageSearch
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.data.storage.ArtworkApplyResult
import com.laughing.musicplayer.data.storage.ArtworkCandidate
import com.laughing.musicplayer.data.storage.ArtworkSearchState
import com.laughing.musicplayer.data.storage.SafeArtworkEmbedder
import com.laughing.musicplayer.ui.theme.LocalMusicPlayerColors
import android.graphics.BitmapFactory

private sealed interface PendingArtworkAction {
    data class FromCandidate(val candidate: ArtworkCandidate) : PendingArtworkAction
    data class FromUri(val uri: Uri) : PendingArtworkAction
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumArtworkManagerSheet(
    track: Track,
    searchState: ArtworkSearchState,
    localCandidates: List<ArtworkCandidate>,
    isApplying: Boolean,
    onDismiss: () -> Unit,
    onLoadLocalCandidates: (Track) -> Unit,
    onSearchOnline: (query: String, artistHint: String, albumHint: String) -> Unit,
    onApplyCandidate: (Track, ArtworkCandidate, Boolean, Boolean, (ArtworkApplyResult) -> Unit) -> Unit,
    onApplyLocalUri: (Track, Uri, Boolean, Boolean, (ArtworkApplyResult) -> Unit) -> Unit,
    onRestoreOriginal: (Track, (ArtworkApplyResult) -> Unit) -> Unit,
    onRemoveArtwork: (Track, Boolean, (ArtworkApplyResult) -> Unit) -> Unit,
    onRefreshCache: (String?) -> Unit
) {
    val colors = LocalMusicPlayerColors.current
    val initialQuery = remember(track.id) {
        val albumClean = track.album.takeIf { it.isNotBlank() && !it.equals("Offline", ignoreCase = true) }.orEmpty()
        if (albumClean.isNotBlank()) "$albumClean ${track.artist}".trim() else "${track.title} ${track.artist}".trim()
    }
    var searchQuery by remember(track.id) { mutableStateOf(initialQuery) }
    var applyToAlbum by remember { mutableStateOf(false) }
    var embedInFile by remember { mutableStateOf(false) }
    var pendingConfirmAction by remember { mutableStateOf<PendingArtworkAction?>(null) }
    var pendingPermissionRetry by remember { mutableStateOf<PendingArtworkAction?>(null) }

    val canEmbed = track.source == MusicSource.OFFLINE &&
        !track.localPath.isNullOrBlank() &&
        SafeArtworkEmbedder.isSupportedFormat(track.format)

    LaunchedEffect(track.id) {
        onLoadLocalCandidates(track)
    }

    val executeAction: (PendingArtworkAction) -> Unit = { action ->
        val callback: (ArtworkApplyResult) -> Unit = { result ->
            when (result) {
                is ArtworkApplyResult.Success -> {
                    pendingPermissionRetry = null
                    onDismiss()
                }
                is ArtworkApplyResult.RequiresPermission -> {
                    pendingPermissionRetry = action
                }
                is ArtworkApplyResult.Error -> {
                    pendingPermissionRetry = null
                }
            }
        }
        when (action) {
            is PendingArtworkAction.FromCandidate ->
                onApplyCandidate(track, action.candidate, applyToAlbum, embedInFile && canEmbed, callback)
            is PendingArtworkAction.FromUri ->
                onApplyLocalUri(track, action.uri, applyToAlbum, embedInFile && canEmbed, callback)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val retry = pendingPermissionRetry
        pendingPermissionRetry = null
        if (result.resultCode == Activity.RESULT_OK && retry != null) {
            executeAction(retry)
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            val action = PendingArtworkAction.FromUri(uri)
            if (embedInFile && canEmbed) {
                pendingConfirmAction = action
            } else {
                executeAction(action)
            }
        }
    }

    // Launch IntentSender whenever we get a recoverable permission request
    val runActionWithPermissionHook: (PendingArtworkAction) -> Unit = { action ->
        val callback: (ArtworkApplyResult) -> Unit = { result ->
            when (result) {
                is ArtworkApplyResult.Success -> onDismiss()
                is ArtworkApplyResult.RequiresPermission -> {
                    pendingPermissionRetry = action
                    runCatching {
                        permissionLauncher.launch(IntentSenderRequest.Builder(result.intentSender).build())
                    }
                }
                is ArtworkApplyResult.Error -> Unit
            }
        }
        when (action) {
            is PendingArtworkAction.FromCandidate ->
                onApplyCandidate(track, action.candidate, applyToAlbum, embedInFile && canEmbed, callback)
            is PendingArtworkAction.FromUri ->
                onApplyLocalUri(track, action.uri, applyToAlbum, embedInFile && canEmbed, callback)
        }
    }

    AppleModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("album_artwork_manager_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ArtworkImage(
                    artworkUri = track.artworkUri,
                    contentDescription = track.title,
                    modifier = Modifier.size(64.dp),
                    cornerRadius = 14.dp
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Quản lý ảnh bìa",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "${track.title} • ${track.album.ifBlank { track.artist }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = { onRefreshCache(track.artworkUri) },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("artwork_refresh_cache_btn")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Làm mới bộ nhớ đệm ảnh bìa",
                        tint = colors.textSecondary
                    )
                }
            }

            // Scope & optional embedding controls
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !applyToAlbum,
                    onClick = { applyToAlbum = false },
                    label = { Text("Chỉ bài này") },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("artwork_scope_track")
                )
                FilterChip(
                    selected = applyToAlbum,
                    onClick = { applyToAlbum = true },
                    enabled = track.album.isNotBlank(),
                    label = { Text("Cả album") },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("artwork_scope_album")
                )
            }

            if (canEmbed) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { embedInFile = !embedInFile }
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = embedInFile,
                        onCheckedChange = { embedInFile = it },
                        modifier = Modifier.testTag("artwork_embed_checkbox")
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Nhúng ảnh vào tệp nhạc (${track.format.extension.uppercase()})",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "Mặc định chỉ lưu trong bộ nhớ ảnh bìa ứng dụng. Sẽ hỏi xác nhận trước khi ghi tệp.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary
                        )
                    }
                }
            }

            // Primary actions: Pick local photo / Restore / Remove
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    enabled = !isApplying,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("artwork_pick_photo_btn")
                ) {
                    Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Chọn ảnh", maxLines = 1)
                }
                OutlinedButton(
                    onClick = {
                        onRestoreOriginal(track) { res ->
                            if (res is ArtworkApplyResult.Success) onDismiss()
                        }
                    },
                    enabled = !isApplying && track.source == MusicSource.OFFLINE,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("artwork_restore_btn")
                ) {
                    Icon(Icons.Rounded.Restore, contentDescription = "Khôi phục ảnh gốc", modifier = Modifier.size(18.dp))
                }
                OutlinedButton(
                    onClick = {
                        onRemoveArtwork(track, applyToAlbum) { res ->
                            if (res is ArtworkApplyResult.Success) onDismiss()
                        }
                    },
                    enabled = !isApplying && !track.artworkUri.isNullOrBlank(),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("artwork_remove_btn")
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Xóa ảnh bìa", modifier = Modifier.size(18.dp))
                }
            }

            // Online search (MusicBrainz + Cover Art Archive)
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text("Tìm bìa trên MusicBrainz / Cover Art Archive") },
                singleLine = true,
                trailingIcon = {
                    IconButton(
                        onClick = { onSearchOnline(searchQuery, track.artist, track.album) },
                        enabled = searchState !is ArtworkSearchState.Searching,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("artwork_online_search_btn")
                    ) {
                        Icon(Icons.Rounded.Search, contentDescription = "Tìm ảnh bìa online")
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("artwork_search_input")
            )

            if (isApplying) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Đang áp dụng ảnh bìa...", color = colors.textSecondary)
                }
            }

            // Online results
            when (searchState) {
                is ArtworkSearchState.Searching -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(10.dp))
                        Text("Đang tìm từ Cover Art Archive...", color = colors.textSecondary)
                    }
                }
                is ArtworkSearchState.Error -> {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = searchState.messageVi,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textPrimary,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
                is ArtworkSearchState.Results -> {
                    Text(
                        text = "Kết quả online (${searchState.candidates.size})",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary
                    )
                    ArtworkCandidateGrid(
                        candidates = searchState.candidates,
                        enabled = !isApplying,
                        onSelect = { cand ->
                            val action = PendingArtworkAction.FromCandidate(cand)
                            if (embedInFile && canEmbed) {
                                pendingConfirmAction = action
                            } else {
                                runActionWithPermissionHook(action)
                            }
                        }
                    )
                }
                is ArtworkSearchState.Idle -> {
                    OutlinedButton(
                        onClick = { onSearchOnline(searchQuery, track.artist, track.album) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.ImageSearch, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Tìm ảnh bìa độ nét cao online")
                    }
                }
            }

            // Local / Embedded candidates
            if (localCandidates.isNotEmpty()) {
                Text(
                    text = "Ảnh có sẵn trong máy / thư viện",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary
                )
                ArtworkCandidateGrid(
                    candidates = localCandidates,
                    enabled = !isApplying,
                    onSelect = { cand ->
                        val action = PendingArtworkAction.FromCandidate(cand)
                        if (embedInFile && canEmbed) {
                            pendingConfirmAction = action
                        } else {
                            runActionWithPermissionHook(action)
                        }
                    }
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
        }
    }

    pendingConfirmAction?.let { action ->
        AlertDialog(
            onDismissRequest = { pendingConfirmAction = null },
            title = { Text("Xác nhận nhúng ảnh vào tệp nhạc") },
            text = {
                Text(
                    "Ảnh bìa mới sẽ được ghi trực tiếp vào tệp ${track.format.extension.uppercase()} hiện tại " +
                        "(qua tệp tạm an toàn để giữ nguyên thẻ cũ). Bạn có muốn tiếp tục?"
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingConfirmAction = null
                        runActionWithPermissionHook(action)
                    },
                    modifier = Modifier.testTag("artwork_confirm_embed_btn")
                ) {
                    Text("Ghi tệp", color = colors.accent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingConfirmAction = null }) {
                    Text("Hủy")
                }
            }
        )
    }
}

@Composable
private fun ArtworkCandidateGrid(
    candidates: List<ArtworkCandidate>,
    enabled: Boolean,
    onSelect: (ArtworkCandidate) -> Unit
) {
    val colors = LocalMusicPlayerColors.current
    val gridHeight = (((candidates.size + 1) / 2) * 188).coerceAtMost(380).dp
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier
            .fillMaxWidth()
            .height(gridHeight),
        contentPadding = PaddingValues(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(items = candidates, key = { it.id }) { candidate ->
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.elevatedSurface,
                border = BorderStroke(0.5.dp, colors.divider),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = enabled) { onSelect(candidate) }
                    .testTag("artwork_candidate_${candidate.id}")
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.groupedSurface),
                        contentAlignment = Alignment.Center
                    ) {
                        val embBmp = remember(candidate.embeddedBytes) {
                            candidate.embeddedBytes?.let { bytes ->
                                runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
                            }
                        }
                        if (embBmp != null) {
                            Image(
                                bitmap = embBmp,
                                contentDescription = candidate.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            ArtworkImage(
                                artworkUri = candidate.thumbnailUrl ?: candidate.localUri,
                                contentDescription = candidate.title,
                                modifier = Modifier.fillMaxSize(),
                                cornerRadius = 10.dp,
                                decodeSizePx = 360
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = candidate.title,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${candidate.sourceLabel} • ${candidate.subtitle}",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
