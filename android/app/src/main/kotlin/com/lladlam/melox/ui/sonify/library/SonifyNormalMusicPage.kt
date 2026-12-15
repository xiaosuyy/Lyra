/*
 * Sonify NormalMusic page (GPL-3.0), adapted for MeloX.
 *
 * Upstream: yos/music/player/ui/pages/library/NormalMusic.kt (master @ 209e1aa).
 * Preserved: large-title scaffold, search, sort menu, alphabet index bar,
 * play / shuffle action row, 64dp song rows and dividers.
 *
 * MeloX replacements:
 *   MusicLibrary.songs / SettingsLibrary -> caller-supplied SearchSong list and
 *   Sonify local sort state; MediaController.prepare -> PlaybackCommands.
 */
package com.lladlam.melox.ui.sonify.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import com.lladlam.melox.R
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.music.provider.MeloXUnifiedFavorites
import com.lladlam.melox.playback.PlaybackCommands
import com.lladlam.melox.ui.glass.MeloXGlassAlert
import com.lladlam.melox.ui.glass.MeloXSongActionMenuItem
import com.lladlam.melox.ui.sharing.MusicShareData
import com.lladlam.melox.ui.sharing.MusicShareManager
import com.lladlam.melox.ui.sharing.MusicSharePreviewDialog
import com.lladlam.melox.ui.glass.MeloXSongActionsMenu
import com.lladlam.melox.ui.glass.MeloXSymbol
import com.lladlam.melox.ui.glass.MeloXSwipeRevealMoreRow
import com.lladlam.melox.ui.sonify.Title
import com.lladlam.melox.ui.sonify.rememberIndexScrollOffsetPx
import com.lladlam.melox.ui.sonify.scrollToIndexedItem
import com.lladlam.melox.ui.sonify.withNight
import kotlinx.coroutines.launch

private enum class SonifySongSort {
    Name,
    Artist,
    Duration,
}

/** 「尚未选择排序」：保持调用方给的顺序（我喜欢 = 最近加入在前）。 */
private const val NoSortOrdinal = -1

@Composable
internal fun SonifyNormalMusicPage(
    title: String,
    songs: List<SearchSong>,
    emptyText: String = "暂无歌曲",
    loading: Boolean = false,
    error: String? = null,
    onBack: () -> Unit,
    onPlay: (List<SearchSong>, Int) -> Unit,
    onMore: (SearchSong, List<SearchSong>) -> Unit,
    onAddToPlaylist: ((SearchSong, List<SearchSong>) -> Unit)? = null,
    onDeleteSong: ((SearchSong) -> Unit)? = null,
    onRefresh: (() -> Unit)? = null,
    refreshing: Boolean = false,
    onRetry: (() -> Unit)? = null,
    preserveOrder: Boolean = false,
    /**
     * 首次进入时保持调用方给的顺序（默认仍按歌名排序）。
     *
     * 「我喜欢」这类按加入时间倒序的列表用它：新收藏的歌排在最上面，同时排序
     * 菜单里的 名称/歌手/时长 依然可用（用户手动选过排序后以用户选择为准）。
     */
    defaultCallerOrder: Boolean = false,
    onScan: (() -> Unit)? = null,
) {
    var pendingDelete by remember(title) { mutableStateOf<SearchSong?>(null) }
    var searchText by rememberSaveable(title) { mutableStateOf("") }
    var sortOrdinal by rememberSaveable(title) {
        mutableIntStateOf(
            if (defaultCallerOrder || preserveOrder) NoSortOrdinal else SonifySongSort.Name.ordinal,
        )
    }
    // 菜单文案与 SonifySongSort 一一对应；「默认排序」= 调用方顺序
    // （我喜欢即加入时间倒序，可从其它排序切回）。
    val songSortOptions = if (preserveOrder) {
        listOf(NoSortOrdinal to "按播放时间")
    } else {
        listOf(
            NoSortOrdinal to "默认排序",
            SonifySongSort.Name.ordinal to "按名称排序",
            SonifySongSort.Artist.ordinal to "按歌手排序",
            SonifySongSort.Duration.ordinal to "按时长排序",
        )
    }
    var descending by rememberSaveable(title) { mutableStateOf(false) }
    var swipeRevealedKey by remember(title) { mutableStateOf<String?>(null) }

    val filtered = remember(songs, searchText) {
        if (searchText.isBlank()) songs else songs.filter { song ->
            song.name.contains(searchText, true) ||
                song.artists.contains(searchText, true) ||
                song.album.contains(searchText, true)
        }
    }
    val indexed = remember(filtered, sortOrdinal, descending, searchText, preserveOrder) {
        if (preserveOrder) {
            // 最近播放等按时间排列的列表不能按字母重排。
            com.lladlam.melox.ui.sonify.IndexedListResult(filtered, emptyList(), emptyList())
        } else when (sortOrdinal) {
            NoSortOrdinal -> com.lladlam.melox.ui.sonify.IndexedListResult(
                filtered, emptyList(), emptyList(),
            )

            SonifySongSort.Artist.ordinal -> sonifyAlphabetIndex(
                items = filtered,
                descending = descending,
                isSearching = searchText.isNotBlank(),
                keySelector = { it.artists.substringBefore(" / ") },
            )

            SonifySongSort.Duration.ordinal -> {
                val sorted = filtered.sortedBy { it.durationMs }
                com.lladlam.melox.ui.sonify.IndexedListResult(
                    if (descending) sorted.asReversed() else sorted,
                    emptyList(),
                    emptyList(),
                )
            }

            else -> sonifyAlphabetIndex(
                items = filtered,
                descending = descending,
                isSearching = searchText.isNotBlank(),
                keySelector = { it.name },
            )
        }
    }
    val currentItems = indexed.sortedItems
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val topBarHeightPx = rememberIndexScrollOffsetPx()
    val hasSearch = remember { derivedStateOf { searchText.isNotEmpty() } }

    if (songs.isEmpty() && (loading || error != null)) {
        Title(title = title, onBack = onBack, onRefresh = onRefresh, refreshing = refreshing) {
            item("Status") {
                Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
                    SonifyOnlineStatusItem(
                        status = error?.let { "error:$it" } ?: "loading",
                        loadingText = "加载中…",
                        emptyText = emptyText,
                    )
                    if (error != null && onRetry != null) {
                        Text(
                            "重试",
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clickable(onClick = onRetry)
                                .padding(vertical = 8.dp),
                        )
                    }
                }
            }
        }
        return
    }
    if (songs.isEmpty()) {
        // 空态也要带右上角菜单栏：本地歌曲页的「导入本地歌曲」入口在这里，
        // 提前 return 不带菜单会导致空曲库时无法发起导入。
        Title(title = title, onBack = onBack, onRefresh = onRefresh, refreshing = refreshing, rightBarIcon = {
            if (onScan != null) {
                SonifyLibrarySortMenuButton(
                    selectedSort = { sortOrdinal },
                    onSelectSort = { sortOrdinal = it },
                    descending = { descending },
                    onSelectDescending = { descending = it },
                    supportsSongCount = false,
                    sortOptions = songSortOptions,
                    leadingAction = SonifyMenuAction("导入本地歌曲") { onScan() },
                )
            }
        }) {
            item("Empty") {
                Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
                    SonifyEmptyStatus(emptyText, horizontalPadding = 0.dp)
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
                    supportsSongCount = false,
                    sortOptions = songSortOptions,
                    leadingAction = if (onScan != null) SonifyMenuAction("导入本地歌曲") { onScan() } else null,
                )
            },
        indexBarLabels = indexed.labels,
        onIndexSelect = { index ->
            val target = indexed.firstItemIndices.getOrNull(index) ?: return@Title
            scope.launch { listState.scrollToIndexedItem(3 + target, topBarHeightPx) }
        },
        onRefresh = onRefresh,
        refreshing = refreshing,
    ) {
        item("SearchField") {
            val keyboard = LocalSoftwareKeyboardController.current
            SonifySearchTextField(
                text = searchText,
                placeholder = "搜索歌曲",
                onValueChange = { searchText = it },
                onSearch = { if (hasSearch.value) keyboard?.hide() },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(top = 5.dp),
            )
        }
        item("Options") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(top = 12.dp, bottom = 15.dp),
            ) {
                SonifyNormalButton(
                    symbol = MeloXSymbol.Play,
                    label = "播放",
                    modifier = Modifier.weight(1f),
                ) {
                    if (currentItems.isNotEmpty()) onPlay(currentItems, 0)
                }
                Spacer(Modifier.width(15.dp))
                SonifyNormalButton(
                    symbol = MeloXSymbol.Shuffle,
                    label = "随机播放",
                    modifier = Modifier.weight(1f),
                ) {
                    if (currentItems.isNotEmpty()) {
                        onPlay(currentItems.shuffled(), 0)
                    }
                }
            }
        }
        if (currentItems.isEmpty()) {
            item("SearchEmpty") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp)) {
                    SonifyEmptyStatus(
                        if (searchText.isNotBlank()) "没有匹配的歌曲" else emptyText,
                        horizontalPadding = 0.dp,
                    )
                }
            }
        }
        itemsIndexed(
            currentItems,
            key = { index, song -> "sonify-normal-$index-${song.id}" },
            contentType = { _, _ -> "normal_music_item" },
        ) { index, song ->
            SonifySwipableSongRow(
                song = song,
                index = index,
                swipeExpanded = swipeRevealedKey == "$index-${song.id}",
                onSwipeExpandedChange = { expanded ->
                    swipeRevealedKey = if (expanded) "$index-${song.id}" else null
                },
                onClick = { onPlay(currentItems, index) },
                onMore = { onMore(song, currentItems) },
                onAddToPlaylist = onAddToPlaylist?.let { { it(song, currentItems) } },
                onDelete = onDeleteSong?.let { { pendingDelete = song } },
            )
            if (index < currentItems.lastIndex) {
                Spacer(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 88.dp, end = 16.dp)
                        .height(0.5.dp)
                        .background((Color.Black withNight Color.White).copy(alpha = 0.15f)),
                )
            }
        }
    }

    pendingDelete?.let { song ->
        MeloXGlassAlert(
            visible = true,
            title = "删除歌曲",
            message = "确定要从本地曲库移除「${song.name.ifBlank { stringResource(R.string.player_unknown_song) }}」吗？设备上的音频文件不会被删除。",
            confirmTitle = "删除",
            onConfirm = {
                pendingDelete = null
                onDeleteSong?.invoke(song)
            },
            onDismiss = { pendingDelete = null },
        )
    }
}

/**
 * 左滑露出「更多」的歌曲行：点更多弹出 Lyra 风格的小菜单
 * （下一首播放 / 加入队列 / 喜欢 / 更多操作），不再是播放详情的整屏弹窗。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SonifySwipableSongRow(
    song: SearchSong,
    index: Int = 0,
    swipeExpanded: Boolean,
    onSwipeExpandedChange: (Boolean) -> Unit,
    onClick: () -> Unit,
    onMore: () -> Unit,
    onAddToPlaylist: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var showMenu by remember(index, song.id) { mutableStateOf(false) }
    var shareData by remember(index, song.id) { mutableStateOf<MusicShareData?>(null) }
    LaunchedEffect(swipeExpanded) { if (!swipeExpanded) showMenu = false }
    val favTrack = song.providerTrack ?: MeloXUnifiedFavorites.fromNetease(song)
    var favorite by remember(index, song.id, MeloXUnifiedFavorites.revision) {
        mutableStateOf(MeloXUnifiedFavorites.contains(context, favTrack))
    }
    var favoriteBusy by remember(index, song.id) { mutableStateOf(false) }
    MeloXSwipeRevealMoreRow(
        expanded = swipeExpanded,
        onExpandedChange = onSwipeExpandedChange,
        revealWidth = 48.dp,
        slideWidth = 52.dp,
        swipeEnabled = true,
        rowModifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .combinedClickable(onClick = onClick, onLongClick = { showMenu = true })
            .padding(horizontal = 22.dp),
        onMoreClick = { showMenu = true },
        leading = {
            SonifyArtwork(
                url = song.artworkUrl,
                modifier = Modifier.size(52.dp),
                cornerRadius = com.lladlam.melox.ui.glass.MeloXRowCover.radius,
                contentDescription = null,
            )
        },
        moreMenu = {
            MeloXSongActionsMenu(
                expanded = showMenu,
                actions = listOfNotNull(
                    MeloXSongActionMenuItem(stringResource(R.string.player_play_next), MeloXSymbol.Next) {
                        PlaybackCommands.playNext(context, song)
                    },
                    MeloXSongActionMenuItem(stringResource(R.string.player_add_to_queue), MeloXSymbol.Queue) {
                        PlaybackCommands.addToQueue(context, song)
                    },
                    MeloXSongActionMenuItem(stringResource(if (favorite) R.string.player_unlike else R.string.player_like), MeloXSymbol.Heart) {
                        if (!favoriteBusy) {
                            favoriteBusy = true
                            try {
                                // desired 现读统一收藏，不用可能陈旧的 UI 状态推导；
                                // 走 setFavorite 门面（本地 + 网易镜像 outbox）。
                                val desired = !MeloXUnifiedFavorites.contains(context, favTrack)
                                favorite = MeloXUnifiedFavorites.setFavorite(
                                    context = context,
                                    track = favTrack,
                                    favorite = desired,
                                    neteaseAccountId = MeloXUnifiedFavorites
                                        .currentNeteaseAccount(context)
                                        .takeIf { it > 0L },
                                )
                            } finally {
                                favoriteBusy = false
                            }
                        }
                    },
                    onAddToPlaylist?.let {
                        MeloXSongActionMenuItem(stringResource(R.string.player_add_to_playlist), MeloXSymbol.AddToPlaylist) { it() }
                    },
                    MeloXSongActionMenuItem(stringResource(R.string.action_share), MeloXSymbol.Share) {
                        showMenu = false
                        shareData = MusicShareManager.dataFor(song)
                    },
                    onDelete?.let {
                        MeloXSongActionMenuItem(
                            stringResource(R.string.provider_delete),
                            MeloXSymbol.Trash,
                            tint = com.lladlam.melox.ui.glass.MeloXDestructiveRed,
                        ) { it() }
                    },
                    MeloXSongActionMenuItem(stringResource(R.string.action_more), MeloXSymbol.MoreVertical) {
                        onMore()
                    },
                ),
                onDismissRequest = { showMenu = false },
            )
        },
    ) {
        Column(
            Modifier
                .weight(1f)
                .padding(start = 16.dp),
        ) {
            Text(
                text = song.name.ifBlank { "未知歌曲" },
                modifier = Modifier.padding(bottom = 1.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 16.sp,
                lineHeight = 16.sp,
            )
            Text(
                text = song.artists.ifBlank { "未知歌手" },
                color = LocalContentColor.current.copy(alpha = 0.5f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 13.sp,
                lineHeight = 13.sp,
            )
        }
    }
    shareData?.let { data ->
        MusicSharePreviewDialog(data) { shareData = null }
    }
}
