/*
 * Sonify OnlinePlaylists page (GPL-3.0), adapted for MeloX.
 *
 * Upstream: ui/pages/library/playlists/OnlinePlaylists.kt (master @ 209e1aa).
 * Kept: large-title list, 64dp rows / 52dp artwork, status row, sort menu,
 * create-playlist entry, long-press delete and pull-to-refresh.
 *
 * MeloX replacement: KugouRepository/PendingPlaylistStore -> host callbacks
 * backed by NeteaseMusicOperationsClient (NetEase) or PlaylistSyncCapability
 * (other providers). No pending-cloud propagation cache is copied; mutations
 * simply refresh the MeloX library snapshot.
 */
package com.lladlam.melox.ui.sonify.library

import com.lladlam.melox.ui.meloXUserMessage

import com.lladlam.melox.ui.settings.MeloXSettingsRuntime
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.lladlam.melox.ui.glass.MeloXGlassConfirmDialog
import com.lladlam.melox.ui.glass.MeloXGlassTextField
import com.lladlam.melox.ui.glass.MeloXTypography
import com.lladlam.melox.ui.glass.inheritAmbientFamily
import com.lladlam.melox.ui.sonify.Title
import com.lladlam.melox.ui.sonify.rememberIndexScrollOffsetPx
import com.lladlam.melox.ui.sonify.scrollToIndexedItem
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SonifyOnlinePlaylistsPage(
    playlists: List<SonifyPlaylistTarget>,
    onBack: () -> Unit,
    onOpenPlaylist: (SonifyPlaylistTarget) -> Unit,
    onRefresh: (() -> Unit)? = null,
    refreshing: Boolean = false,
    loading: Boolean = false,
    error: String? = null,
    canCreate: Boolean = false,
    onCreate: (suspend (String) -> Result<Unit>)? = null,
    canDelete: (SonifyPlaylistTarget) -> Boolean = { false },
    onDelete: (suspend (SonifyPlaylistTarget) -> Result<Unit>)? = null,
) {
    var sortOrdinal by rememberSaveable { mutableIntStateOf(SonifyLibrarySort.Name.ordinal) }
    var descending by rememberSaveable { mutableStateOf(false) }
    var showCreate by remember { mutableStateOf(false) }
    var createName by remember { mutableStateOf("") }
    var createBusy by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<SonifyPlaylistTarget?>(null) }
    var deleteBusy by remember { mutableStateOf(false) }
    var deleteError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val indexed = remember(playlists, sortOrdinal, descending) {
        sonifySortAndIndex(
            items = playlists,
            sortOrdinal = sortOrdinal,
            descending = descending,
            isSearching = false,
            nameSelector = { it.summary.name },
            songCountSelector = { it.summary.trackCount },
        )
    }
    val listState = rememberLazyListState()
    val topBarHeightPx = rememberIndexScrollOffsetPx()

    Title(
        title = "我的在线歌单",
        onBack = onBack,
        listState = listState,
        rightBarIcon = {
            SonifyLibrarySortMenuButton(
                selectedSort = { sortOrdinal },
                onSelectSort = { sortOrdinal = it },
                descending = { descending },
                onSelectDescending = { descending = it },
                leadingAction = if (canCreate && onCreate != null) {
                    SonifyMenuAction("新建歌单") {
                        createName = ""
                        createError = null
                        showCreate = true
                    }
                } else null,
            )
        },
        onRefresh = onRefresh,
        refreshing = refreshing,
        indexBarLabels = indexed.labels,
        onIndexSelect = { index ->
            val target = indexed.firstItemIndices.getOrNull(index) ?: return@Title
            scope.launch { listState.scrollToIndexedItem(2 + target, topBarHeightPx) }
        },
    ) {
        item("Status") {
            SonifyOnlineStatusItem(
                status = error?.let { "error:$it" }
                    ?: when {
                        playlists.isNotEmpty() -> "ok"
                        loading -> "loading"
                        else -> "empty"
                    },
                loadingText = "加载歌单…",
                emptyText = "暂无在线歌单",
            )
        }
        itemsIndexed(
            indexed.sortedItems,
            key = { index, item -> "online-playlist-$index-${item.summary.id}" },
            contentType = { _, _ -> "online_playlist_item" },
        ) { index, target ->
            Row(
                modifier = Modifier
                    .height(64.dp)
                    .fillMaxWidth()
                    .combinedClickable(
                        onClick = { onOpenPlaylist(target) },
                        onLongClick = {
                            if (canDelete(target) && onDelete != null) deleteError = null; deleteTarget = target
                        },
                    )
                    .padding(horizontal = 22.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (MeloXSettingsRuntime.playlistShowArtwork) {
                    SonifyArtwork(
                        url = target.summary.coverUrl,
                        modifier = Modifier.size(52.dp),
                        cornerRadius = com.lladlam.melox.ui.glass.MeloXRowCover.radius,
                        contentDescription = target.summary.name,
                    )
                }
                Column(
                    Modifier
                        .weight(1f)
                        .padding(start = if (MeloXSettingsRuntime.playlistShowArtwork) 16.dp else 0.dp),
                ) {
                    Text(
                        text = target.summary.name,
                        modifier = Modifier.padding(bottom = 1.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 16.sp,
                        lineHeight = 16.sp,
                    )
                    Text(
                        text = "${target.summary.trackCount} 首",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 13.sp,
                        lineHeight = 13.sp,
                        modifier = Modifier.alpha(0.5f),
                    )
                }
            }
            if (index < indexed.sortedItems.lastIndex) {
                SonifyListDivider(startPadding = 90.dp)
            }
        }
    }

    if (showCreate) {
        MeloXGlassConfirmDialog(
            title = "新建歌单",
            confirmLabel = "创建",
            busy = createBusy,
            busyLabel = "创建中…",
            error = createError,
            confirmEnabled = createName.isNotBlank() && onCreate != null,
            onConfirm = {
                if (createBusy || createName.isBlank()) return@MeloXGlassConfirmDialog
                val create = onCreate ?: return@MeloXGlassConfirmDialog
                createBusy = true
                createError = null
                scope.launch {
                    create(createName.trim())
                        .onSuccess {
                            showCreate = false
                            createName = ""
                        }
                        .onFailure { createError = it.meloXUserMessage("创建歌单失败") }
                    createBusy = false
                }
            },
            onDismiss = { if (!createBusy) showCreate = false },
            extraContent = {
                MeloXGlassTextField(
                    value = createName,
                    onValueChange = {
                        createName = it
                        createError = null
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    placeholder = { Text("歌单名称") },
                )
            },
        )
    }
    deleteTarget?.let { target ->
        MeloXGlassConfirmDialog(
            title = "删除歌单",
            body = "确定删除「${target.summary.name}」？此操作不可撤销。",
            confirmLabel = "删除",
            destructive = true,
            busy = deleteBusy,
            busyLabel = "删除中…",
            error = deleteError,
            onConfirm = {
                if (deleteBusy || onDelete == null) return@MeloXGlassConfirmDialog
                val remove = onDelete
                deleteBusy = true
                deleteError = null
                scope.launch {
                    remove(target)
                        .onSuccess { deleteTarget = null }
                        .onFailure { deleteError = it.meloXUserMessage("删除歌单失败") }
                    deleteBusy = false
                }
            },
            onDismiss = {
                if (!deleteBusy) {
                    deleteTarget = null
                    deleteError = null
                }
            },
        )
    }
}
