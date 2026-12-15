/*
 * Sonify PlayLists page (GPL-3.0), adapted for MeloX.
 *
 * Upstream: ui/pages/library/playlists/PlayLists.kt (master @ 209e1aa).
 * Kept: large-title list, 80dp rows with 64dp artwork, sort menu, alphabet
 * index and dividers. The local "add playlist" and local-DB favorite rows are
 * omitted because MeloX playlists are provider-backed; the app-owned "我喜欢"
 * collection is still shown when the host supplies it.
 */
package com.lladlam.melox.ui.sonify.library

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lladlam.melox.ui.glass.MeloXGlassMenu
import com.lladlam.melox.ui.glass.MeloXGlassMenuItem
import com.lladlam.melox.ui.glass.MeloXSymbol
import com.lladlam.melox.ui.glass.MeloXSymbolIcon
import com.lladlam.melox.ui.glass.MeloXSwipeRevealMoreRow
import com.lladlam.melox.ui.settings.MeloXSettingsRuntime
import com.lladlam.melox.ui.sonify.Title
import com.lladlam.melox.ui.sonify.rememberIndexScrollOffsetPx
import com.lladlam.melox.ui.sonify.scrollToIndexedItem
import com.lladlam.melox.ui.sonify.withNight
import kotlinx.coroutines.launch

@Composable
internal fun SonifyPlaylistsPage(
    playlists: List<SonifyPlaylistTarget>,
    onBack: () -> Unit,
    onOpenPlaylist: (SonifyPlaylistTarget) -> Unit,
    onRefresh: (() -> Unit)? = null,
    refreshing: Boolean = false,
    loading: Boolean = false,
    error: String? = null,
    onAddPlaylist: (() -> Unit)? = null,
    onImportPlaylist: (() -> Unit)? = null,
    onParsePlaylist: (() -> Unit)? = null,
    onRenamePlaylist: ((SonifyPlaylistTarget) -> Unit)? = null,
    onDeletePlaylist: ((SonifyPlaylistTarget) -> Unit)? = null,
    title: String = "歌单",
    emptyText: String = "暂无歌单",
) {
    var sortOrdinal by rememberSaveable { mutableIntStateOf(SonifyLibrarySort.Default.ordinal) }
    var descending by rememberSaveable { mutableStateOf(false) }
    var swipeRevealedKey by remember { mutableStateOf<String?>(null) }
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
    val sorted = indexed.sortedItems
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val topBarHeightPx = rememberIndexScrollOffsetPx()

    if (playlists.isEmpty()) {
        // 空态同样带右上角菜单：新建 / 导入 / 解析歌单的入口都在这里。
        Title(
            title = title,
            onBack = onBack,
            onRefresh = onRefresh,
            refreshing = refreshing,
            rightBarIcon = {
                SonifyLibrarySortMenuButton(
                    selectedSort = { sortOrdinal },
                    onSelectSort = { sortOrdinal = it },
                    descending = { descending },
                    onSelectDescending = { descending = it },
                    supportsSongCount = false,
                    leadingActions = listOfNotNull(
                        onAddPlaylist?.let { SonifyMenuAction("新建歌单") { it() } },
                        onImportPlaylist?.let { SonifyMenuAction("导入歌单") { it() } },
                        onParsePlaylist?.let { SonifyMenuAction("解析歌单") { it() } },
                    ),
                )
            },
        ) {
            item("Status") {
                Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
                    SonifyOnlineStatusItem(
                        status = error?.let { "error:$it" } ?: if (loading) "loading" else "empty",
                        loadingText = "加载歌单…",
                        emptyText = emptyText,
                    )
                    if (error != null && onRefresh != null) {
                        Text(
                            "重试",
                            color = androidx.compose.material3.MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clickable(onClick = onRefresh)
                                .padding(vertical = 8.dp),
                        )
                    }
                }
            }
        }
        return
    }

    Title(
        title = title,
        onBack = onBack,
        listState = listState,
        rightBarIcon = {
            SonifyLibrarySortMenuButton(
                selectedSort = { sortOrdinal },
                onSelectSort = { sortOrdinal = it },
                descending = { descending },
                onSelectDescending = { descending = it },
                leadingActions = listOfNotNull(
                    onAddPlaylist?.let { SonifyMenuAction("新建歌单") { it() } },
                    onImportPlaylist?.let { SonifyMenuAction("导入歌单") { it() } },
                    onParsePlaylist?.let { SonifyMenuAction("解析歌单") { it() } },
                ),
            )
        },
        onRefresh = onRefresh,
        refreshing = refreshing,
        indexBarLabels = indexed.labels,
        onIndexSelect = { index ->
            val target = indexed.firstItemIndices.getOrNull(index) ?: return@Title
            scope.launch { listState.scrollToIndexedItem(1 + target, topBarHeightPx) }
        },
    ) {
        itemsIndexed(
            sorted,
            key = { index, item -> "playlist-$index-${item.summary.id}" },
            contentType = { _, _ -> "playlist_item" },
        ) { index, target ->
            SonifyPlaylistRow(
                target = target,
                swipeExpanded = swipeRevealedKey == "$index-${target.contentKeyForRow()}",
                onSwipeExpandedChange = { expanded ->
                    swipeRevealedKey = if (expanded) "$index-${target.contentKeyForRow()}" else null
                },
                onClick = { onOpenPlaylist(target) },
                onRename = onRenamePlaylist?.let { { it(target) } },
                onDelete = onDeletePlaylist?.let { { it(target) } },
            )
            if (index < sorted.lastIndex) {
                Spacer(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 102.dp, end = 16.dp)
                        .alpha(0.15f)
                        .height(0.5.dp)
                        .background(Color.Black withNight Color.White),
                )
            }
        }
    }
}

/**
 * 可管理歌单：左滑露出「更多」、行尾常驻「更多」、长按，三者打开同一个
 * 完整菜单（重命名 / 删除，删除由宿主确认）；「我喜欢」保持普通行。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SonifyPlaylistRow(
    target: SonifyPlaylistTarget,
    swipeExpanded: Boolean,
    onSwipeExpandedChange: (Boolean) -> Unit,
    onClick: () -> Unit,
    onRename: (() -> Unit)?,
    onDelete: (() -> Unit)?,
) {
    // 本地/云端/在线歌单都可管理（具体域分发在宿主）；「我喜欢」不可删改。
    val manageable = !target.isLikedSongs &&
        target.summary.id != com.lladlam.melox.core.music.provider.MeloXUnifiedFavorites.LegacyPlaylistId &&
        (onRename != null || onDelete != null)
    if (!manageable) {
        Row(
            Modifier
                .height(80.dp)
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(start = 22.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MeloXPlaylistRowContent(target)
        }
        return
    }
    var showMenu by remember(target.contentKeyForRow()) { mutableStateOf(false) }
    LaunchedEffect(swipeExpanded) { if (!swipeExpanded) showMenu = false }
    MeloXSwipeRevealMoreRow(
        expanded = swipeExpanded,
        onExpandedChange = onSwipeExpandedChange,
        revealWidth = 48.dp,
        slideWidth = 52.dp,
        swipeEnabled = true,
        rowModifier = Modifier
            .fillMaxWidth()
            .height(80.dp)
            // Gesture map: long-press opens the same full playlist menu as
            // swipe-reveal / visible more (rename + delete, delete confirms
            // in the host).
            .combinedClickable(onClick = onClick, onLongClick = { showMenu = true })
            .padding(start = 22.dp, end = 10.dp),
        onMoreClick = { showMenu = true },
        leading = {
            if (MeloXSettingsRuntime.playlistShowArtwork) {
                SonifyArtwork(
                    url = target.summary.coverUrl,
                    modifier = Modifier.size(64.dp),
                    cornerRadius = 4.dp,
                    contentDescription = target.summary.name,
                )
            }
        },
        moreMenu = {
            MeloXGlassMenu(
                expanded = showMenu,
                items = listOfNotNull(
                    onRename?.let {
                        MeloXGlassMenuItem("重命名", MeloXSymbol.MusicNote) { it() }
                    },
                    onDelete?.let {
                        MeloXGlassMenuItem(
                            "删除",
                            MeloXSymbol.Trash,
                            destructive = true,
                        ) { it() }
                    },
                ),
                onDismissRequest = { showMenu = false },
            )
        },
    ) {
        Column(
            Modifier
                .padding(start = 16.dp)
                .weight(1f),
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
                text = "${target.summary.trackCount} 首 · ${target.resolvedDomainLabel}",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 13.sp,
                lineHeight = 13.sp,
                modifier = Modifier.alpha(0.5f),
            )
        }
    }
}

@Composable
private fun RowScope.MeloXPlaylistRowContent(target: SonifyPlaylistTarget) {
    if (MeloXSettingsRuntime.playlistShowArtwork) {
        SonifyArtwork(
            url = target.summary.coverUrl,
            modifier = Modifier.size(64.dp),
            cornerRadius = 4.dp,
            contentDescription = target.summary.name,
        )
    }
    Column(
        Modifier
            .padding(start = if (MeloXSettingsRuntime.playlistShowArtwork) 16.dp else 0.dp)
            .weight(1f),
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
            text = "${target.summary.trackCount} 首 · ${target.resolvedDomainLabel}",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontSize = 13.sp,
            lineHeight = 13.sp,
            modifier = Modifier.alpha(0.5f),
        )
    }
    MeloXSymbolIcon(
        symbol = MeloXSymbol.ChevronRight,
        modifier = Modifier.height(12.dp).alpha(0.3f),
        color = LocalContentColor.current,
    )
}

/** 行级稳定键：域 + id，避免云端正 id 与网易云歌单 id 撞键。 */
private fun SonifyPlaylistTarget.contentKeyForRow(): String = when {
    cloudPlaylistId != null -> "cloud:$cloudPlaylistId"
    localPlaylistKey != null -> "local:$localPlaylistKey"
    summary.providerPlaylist != null ->
        "${summary.providerPlaylist.id.sourceId.value}:${summary.providerPlaylist.id.value}"
    summary.isMeloXLocal -> "local-favorites:${summary.id}"
    else -> "netease:${summary.id}"
}
