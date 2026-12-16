package com.lladlam.melox.ui.library

import com.lladlam.melox.ui.meloXUserMessage

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lladlam.melox.R
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.library.NeteaseLibraryClient
import com.lladlam.melox.core.library.NeteasePlaylistSummary
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.provider.MeloXUnifiedFavorites
import com.lladlam.melox.core.network.NeteaseMusicOperationsClient
import com.lladlam.melox.core.network.NeteaseSearchClient
import com.lladlam.melox.core.sync.webdav.WebDavCloudPlaylistsStore
import com.lladlam.melox.core.sync.webdav.WebDavLyraCodec
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXGlassDialog
import com.lladlam.melox.ui.glass.MeloXDestructiveRed
import com.lladlam.melox.ui.glass.MeloXGlassMenu
import com.lladlam.melox.ui.glass.MeloXGlassMenuItem
import com.lladlam.melox.ui.glass.MeloXGlassSheet
import com.lladlam.melox.ui.glass.MeloXGlassTextField
import com.lladlam.melox.ui.glass.MeloXIosListRow
import com.lladlam.melox.ui.glass.MeloXPressSlideMenu
import com.lladlam.melox.ui.glass.MeloXSymbol
import com.lladlam.melox.ui.glass.MeloXSymbolIcon
import com.lladlam.melox.ui.glass.meloXPressSlideItem
import com.lladlam.melox.ui.glass.rememberMeloXPressSlideMenuState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import androidx.compose.ui.res.stringResource

internal enum class MeloXPlaylistSortMode(val titleRes: Int) {
    Original(R.string.playlist_sort_original),
    Title(R.string.playlist_sort_title),
    Artist(R.string.playlist_sort_artist),
    Album(R.string.playlist_sort_album),
}

@Composable
internal fun MeloXPlaylistActionsOverlay(
    playlist: NeteasePlaylistSummary,
    visible: Boolean,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onBatchDownload: () -> Unit,
    onAnalyzePlaylist: () -> Unit,
    sortMode: MeloXPlaylistSortMode = MeloXPlaylistSortMode.Original,
    onSortModeChanged: (MeloXPlaylistSortMode) -> Unit = {},
    providerCollection: Boolean = false,
    canDownload: Boolean = true,
    onEdit: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    playlistManagement: Boolean = true,
    /** 入口显式域判定；false 时绝不显示网易云订阅/分析，true 时信任入口。 */
    isNeteasePlaylist: Boolean? = null,
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val client = remember(app) { NeteaseLibraryClient(cookieProvider = { NeteaseSessionStore.readCookie(app) }) }
    val operations = remember(app) { NeteaseMusicOperationsClient(cookieProvider = { NeteaseSessionStore.readCookie(app) }) }
    val account = remember(app) { NeteaseSearchClient(cookieProvider = { NeteaseSessionStore.readCookie(app) }) }
    var subscribed by remember(playlist.id, visible) { mutableStateOf(playlist.subscribed) }
    var busy by remember(playlist.id, visible) { mutableStateOf(false) }
    var message by remember(playlist.id, visible) { mutableStateOf<String?>(null) }
    var sortMenuVisible by remember(playlist.id, visible) { mutableStateOf(false) }
    var isOwnPlaylist by remember(playlist.id, visible) { mutableStateOf(false) }
    var accountChecked by remember(playlist.id, visible) { mutableStateOf(false) }
    var cloudPlaylistId by remember(playlist.id, visible) { mutableStateOf<Long?>(null) }
    var cloudChecked by remember(playlist.id, visible) { mutableStateOf(false) }
    var showCloudRename by remember(playlist.id, visible) { mutableStateOf(false) }
    var showCloudDelete by remember(playlist.id, visible) { mutableStateOf(false) }
    var cloudRenameText by remember(playlist.id, visible) { mutableStateOf(playlist.name) }

    // Explicit domain derivation from playlist flags/store membership — never
    // from the first track's source. Local/cloud/favorites/provider playlists
    // must not expose NetEase subscribe/analyze entries (their ids are not
    // NetEase playlist ids; cloud ids in particular look like positive
    // NetEase ids).
    val domain = when {
        isNeteasePlaylist == true && playlist.id > 0L -> PlaylistDomain.NeteaseOnline
        playlist.id == MeloXUnifiedFavorites.LegacyPlaylistId -> PlaylistDomain.Favorites
        playlist.providerPlaylist != null &&
            playlist.providerPlaylist.id.sourceId.builtIn != MusicSource.Local ->
            PlaylistDomain.Provider
        cloudPlaylistId != null -> PlaylistDomain.Cloud
        playlist.providerPlaylist?.id?.sourceId?.builtIn == MusicSource.Local ->
            PlaylistDomain.Local
        playlist.isMeloXLocal -> PlaylistDomain.Local
        // Positive id + no provider backing = NetEase online, regardless of
        // what the first track's source suggested to the caller. Until the
        // cloud-mirror check lands, stay Local so no NetEase entry flashes
        // for a cloud playlist.
        playlist.id > 0L && cloudChecked && isNeteasePlaylist != false ->
            PlaylistDomain.NeteaseOnline
        playlist.id > 0L -> PlaylistDomain.Local
        providerCollection -> PlaylistDomain.Provider
        else -> PlaylistDomain.Local
    }
    val isNeteaseOnline = domain == PlaylistDomain.NeteaseOnline

    LaunchedEffect(visible, playlist.id) {
        if (!visible) return@LaunchedEffect
        // Cloud mirror membership check (store read is JSON parsing: IO).
        cloudPlaylistId = withContext(Dispatchers.IO) {
            WebDavCloudPlaylistsStore.entries(app).firstOrNull { entry ->
                entry.id == playlist.id && !entry.isDeleted &&
                    entry.id != WebDavLyraCodec.FAVORITES_PLAYLIST_ID &&
                    entry.id != WebDavCloudPlaylistsStore.LOCAL_FILES_PLAYLIST_ID
            }?.id
        }
        cloudChecked = true
    }
    LaunchedEffect(visible, playlist.id, isNeteaseOnline) {
        if (!visible || !isNeteaseOnline || !playlistManagement) return@LaunchedEffect
        runCatching {
            val profile = account.accountProfile()
            isOwnPlaylist = playlist.creatorUserId == profile.userId ||
                playlist.specialType == 5
            withContext(Dispatchers.IO) { client.userPlaylistsBlocking(profile.userId) }
                .any { it.id == playlist.id }
        }.onSuccess { inUserPlaylists ->
            // Own playlists appear in userPlaylists too; that is ownership,
            // not a subscription that can be cancelled.
            subscribed = inUserPlaylists && !isOwnPlaylist
            accountChecked = true
        }
    }
    BackHandler(enabled = visible, onBack = onDismiss)
    // Cloud playlist rename/delete, wired to the mirror store (edits bump
    // modifiedAt so WebDAV merge carries them to other devices).
    if (showCloudRename && visible) {
        MeloXGlassDialog(
            visible = true,
            onDismiss = { showCloudRename = false },
            busy = busy,
        ) {
            Text("重命名云端歌单", fontWeight = FontWeight.Bold)
            MeloXGlassTextField(
                value = cloudRenameText,
                onValueChange = { cloudRenameText = it },
                singleLine = true,
                enabled = !busy,
                placeholder = { Text(stringResource(R.string.player_playlist_name)) },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
            if (cloudRenameText.trim().length > 40) {
                Text(
                    "歌单名不能超过 40 个字符（当前 ${cloudRenameText.trim().length} 个）",
                    color = MeloXDestructiveRed,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MeloXGlassButton(
                    onClick = { showCloudRename = false },
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                    contentPadding = PaddingValues(vertical = 11.dp),
                ) { Text(stringResource(android.R.string.cancel)) }
                MeloXGlassButton(
                    onClick = {
                        val cloudId = cloudPlaylistId ?: return@MeloXGlassButton
                        val name = cloudRenameText.trim()
                        if (name.isEmpty() || name.length > 40 || busy) return@MeloXGlassButton
                        busy = true
                        scope.launch {
                            val renamed = withContext(Dispatchers.IO) {
                                WebDavCloudPlaylistsStore.rename(app, cloudId, name)
                            }
                            busy = false
                            if (renamed) {
                                showCloudRename = false
                                onRefresh()
                                onDismiss()
                            } else {
                                message = "重命名失败，歌单可能已被删除"
                                showCloudRename = false
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !busy && cloudRenameText.isNotBlank() &&
                        cloudRenameText.trim().length <= 40,
                    style = MeloXGlassButtonStyle.BorderedProminent,
                    contentPadding = PaddingValues(vertical = 11.dp),
                ) { Text("重命名") }
            }
        }
    }
    if (showCloudDelete && visible) {
        MeloXGlassDialog(
            visible = true,
            onDismiss = { showCloudDelete = false },
            busy = busy,
        ) {
            Text("删除云端歌单？", fontWeight = FontWeight.Bold)
            Text(
                "「${playlist.name}」将从云端歌单中删除，并同步到其他设备。",
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .62f),
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
            Row(
                Modifier.fillMaxWidth().padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MeloXGlassButton(
                    onClick = { showCloudDelete = false },
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                    contentPadding = PaddingValues(vertical = 11.dp),
                ) { Text(stringResource(android.R.string.cancel)) }
                MeloXGlassButton(
                    onClick = {
                        val cloudId = cloudPlaylistId ?: return@MeloXGlassButton
                        if (busy) return@MeloXGlassButton
                        busy = true
                        scope.launch {
                            val deleted = withContext(Dispatchers.IO) {
                                WebDavCloudPlaylistsStore.delete(app, cloudId)
                            }
                            busy = false
                            if (deleted) {
                                showCloudDelete = false
                                onRefresh()
                                onDismiss()
                            } else {
                                message = "删除失败，歌单可能已被删除"
                                showCloudDelete = false
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                    style = MeloXGlassButtonStyle.Destructive,
                    contentPadding = PaddingValues(vertical = 11.dp),
                ) { Text("删除") }
            }
        }
    }

    val sortModes = MeloXPlaylistSortMode.entries
    // Hoisted so the panel width can be measured before the popup is laid out:
    // the menu sizes itself to the longest label instead of padding a fixed box.
    val actions = buildList {
        add(PlaylistActionSpec(stringResource(R.string.playlist_share), MeloXSymbol.Share) {
            if (onShare != null) {
                onShare()
            } else if (isNeteaseOnline) {
                scope.launch { sharePlaylistFromDetail(context, playlist) }
            } else {
                sharePlaylist(context, playlist, isNeteaseOnline)
            }
            onDismiss()
        })
        if (canDownload && playlist.trackCount > 0) add(PlaylistActionSpec(stringResource(R.string.playlist_batch_download), MeloXSymbol.Download) { onDismiss(); onBatchDownload() })
        if (isNeteaseOnline && playlistManagement) {
            add(PlaylistActionSpec(stringResource(R.string.playlist_analyze), MeloXSymbol.Refresh) { onDismiss(); onAnalyzePlaylist() })
        }
        if (domain == PlaylistDomain.Cloud) {
            add(PlaylistActionSpec("重命名云端歌单", MeloXSymbol.Ellipsis, keepOpen = true) {
                cloudRenameText = playlist.name
                showCloudRename = true
            })
            add(PlaylistActionSpec("删除云端歌单", MeloXSymbol.Trash, destructive = true, keepOpen = true) { showCloudDelete = true })
        }
        onEdit?.let { edit ->
            add(PlaylistActionSpec(stringResource(R.string.playlist_actions), MeloXSymbol.Ellipsis) { onDismiss(); edit() })
        }
        // Subscribe only for other people's NetEase online playlists: never
        // for self-created, local, cloud, favorites or provider playlists.
        if (isNeteaseOnline && playlistManagement && accountChecked && !isOwnPlaylist && playlist.specialType != 5) {
            add(
                PlaylistActionSpec(
                    title = stringResource(if (subscribed == true) R.string.playlist_unsubscribe else R.string.playlist_subscribe),
                    symbol = if (subscribed == true) MeloXSymbol.Check else MeloXSymbol.Plus,
                    enabled = !busy,
                    keepOpen = true,
                ) {
                    if (busy) return@PlaylistActionSpec
                    val desired = subscribed != true
                    busy = true
                    scope.launch {
                        try {
                            // 超时保护 + finally 复位（2026-10-09）：此前 busy 无 finally，
                            // eapi 挂起时永久 true ⇒ 之后点不动。
                            withTimeout(15_000) { operations.setPlaylistSubscribed(playlist.id, desired) }
                            subscribed = desired
                        } catch (error: Exception) {
                            message = if (error is TimeoutCancellationException) "操作超时，请重试"
                            else error.meloXUserMessage("订阅操作失败")
                        } finally {
                            busy = false
                        }
                    }
                },
            )
        }
        add(PlaylistActionSpec(stringResource(R.string.action_refresh), MeloXSymbol.Refresh) { onRefresh(); onDismiss() })
        add(PlaylistActionSpec(stringResource(R.string.playlist_sort, stringResource(sortMode.titleRes)), MeloXSymbol.ArrowDown, keepOpen = true) { sortMenuVisible = !sortMenuVisible })
    }
    // One anchored-menu primitive (MeloXGlassMenu): message header, busy
    // footer, and the sort options expand as checked items in the same
    // panel. Rename/delete dialogs hide the menu instead of stacking
    // scrims; cancelling the dialog brings the menu back (keepOpen items).
    val menuIconTint = MaterialTheme.colorScheme.onSurface
    MeloXGlassMenu(
        expanded = visible && !showCloudRename && !showCloudDelete,
        items = buildList {
            actions.forEach { action ->
                add(
                    MeloXGlassMenuItem(
                        label = action.title,
                        symbol = action.symbol,
                        tint = menuIconTint,
                        enabled = action.enabled,
                        destructive = action.destructive,
                        keepOpen = action.keepOpen,
                        onClick = action.onClick,
                    ),
                )
            }
            if (sortMenuVisible) {
                sortModes.forEach { candidate ->
                    add(
                        MeloXGlassMenuItem(
                            label = stringResource(candidate.titleRes),
                            checked = candidate == sortMode,
                        ) {
                            onSortModeChanged(candidate)
                            sortMenuVisible = false
                            onDismiss()
                        },
                    )
                }
            }
        },
        onDismissRequest = onDismiss,
        header = message?.let { text ->
            {
                Text(
                    text,
                    color = MeloXDestructiveRed,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
        },
        footer = if (busy) {
            {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        Modifier.size(18.dp),
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.size(10.dp))
                    Text(
                        stringResource(R.string.playlist_working),
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .6f),
                    )
                }
            }
        } else {
            null
        },
    )
}

private data class PlaylistActionSpec(
    val title: String,
    val symbol: MeloXSymbol,
    val enabled: Boolean = true,
    val destructive: Boolean = false,
    val keepOpen: Boolean = false,
    val onClick: () -> Unit,
)

private enum class PlaylistDomain { Local, Cloud, Favorites, Provider, NeteaseOnline }

private fun sharePlaylist(
    context: Context,
    playlist: NeteasePlaylistSummary,
    isNeteaseOnline: Boolean,
) {
    // A NetEase URL is only meaningful for NetEase online playlists; local /
    // cloud / provider ids must never be dressed up as music.163.com links.
    val text = if (isNeteaseOnline) {
        "${playlist.name}\nhttps://music.163.com/playlist?id=${playlist.id}"
    } else {
        playlist.name
    }
    runCatching {
        context.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text),
                context.getString(R.string.library_share_playlist),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

@Composable
internal fun MeloXProviderPlaylistSyncSheet(
    title: String,
    trackName: String?,
    canRename: Boolean,
    canDelete: Boolean,
    canRemove: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    busy: Boolean,
    error: String?,
    onRename: (String) -> Unit,
    onDelete: () -> Unit,
    onRemove: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember(title) { mutableStateOf(title) }
    var confirmDelete by remember(title) { mutableStateOf(false) }
    var confirmRemove by remember(title, trackName) { mutableStateOf(false) }
    // Two-step inline confirms disarm themselves: an armed delete must not
    // stay live indefinitely for a later stray tap.
    LaunchedEffect(confirmDelete) {
        if (confirmDelete) { kotlinx.coroutines.delay(4_000L); confirmDelete = false }
    }
    LaunchedEffect(confirmRemove) {
        if (confirmRemove) { kotlinx.coroutines.delay(4_000L); confirmRemove = false }
    }
    val nameError = when {
        !canRename -> null
        name.isBlank() -> "歌单名不能为空"
        name.trim().length > 40 -> "歌单名不能超过 40 个字符（当前 ${name.trim().length} 个）"
        else -> null
    }
    MeloXGlassSheet(
        visible = true,
        onDismiss = onDismiss,
        modifier = Modifier.heightIn(
            max = with(LocalConfiguration.current) { screenHeightDp.dp * 0.86f },
        ),
    ) {
        // 注册在 sheet 的 Dialog 窗口内才收得到系统返回。
        BackHandler(onBack = onDismiss)
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 18.dp),
        ) {
            Text(
                trackName ?: title,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
            )
            error?.let { message ->
                Text(
                    message,
                    color = MeloXDestructiveRed,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            if (canRename) {
                MeloXGlassTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    singleLine = true,
                    enabled = !busy,
                    placeholder = { Text(stringResource(R.string.player_playlist_name)) },
                )
                nameError?.let { message ->
                    Text(
                        message,
                        color = MeloXDestructiveRed,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
            if (confirmDelete) {
                Text(
                    "确定删除歌单「$title」吗？此操作不可恢复。",
                    color = MeloXDestructiveRed,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            if (confirmRemove) {
                Text(
                    "确定把《${trackName.orEmpty()}》从歌单中移除吗？",
                    color = MeloXDestructiveRed,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
            val slideState = rememberMeloXPressSlideMenuState()
            val actions = buildList {
                if (canRename) {
                    add(PlaylistActionSpec(stringResource(R.string.player_rename_playlist), MeloXSymbol.Check, enabled = !busy && nameError == null) {
                        if (!busy && nameError == null) onRename(name.trim())
                    })
                }
                if (canDelete) {
                    add(PlaylistActionSpec(
                        if (confirmDelete) "确认删除歌单" else stringResource(R.string.player_delete_playlist),
                        MeloXSymbol.Trash, enabled = !busy, destructive = true,
                    ) {
                        if (!busy) {
                            if (confirmDelete) onDelete() else confirmDelete = true
                        }
                    })
                }
                if (canMoveUp) {
                    add(PlaylistActionSpec(stringResource(R.string.player_move_up), MeloXSymbol.ArrowUp, enabled = !busy) {
                        if (!busy) onMoveUp()
                    })
                }
                if (canMoveDown) {
                    add(PlaylistActionSpec(stringResource(R.string.player_move_down), MeloXSymbol.ArrowDown, enabled = !busy) {
                        if (!busy) onMoveDown()
                    })
                }
                if (canRemove) {
                    add(PlaylistActionSpec(
                        if (confirmRemove) "确认移除" else stringResource(R.string.player_remove_from_playlist),
                        MeloXSymbol.Trash, enabled = !busy, destructive = true,
                    ) {
                        if (!busy) {
                            if (confirmRemove) onRemove() else confirmRemove = true
                        }
                    })
                }
            }
            MeloXPressSlideMenu(
                state = slideState,
                onActivate = { index ->
                    actions.getOrNull(index)?.takeIf { it.enabled }?.let { it.onClick() }
                },
            ) {
                actions.forEachIndexed { index, action ->
                    MeloXIosListRow(
                        title = action.title,
                        modifier = Modifier.meloXPressSlideItem(slideState, index, action.enabled),
                        leading = {
                            MeloXSymbolIcon(
                                action.symbol,
                                Modifier.size(22.dp),
                                if (action.destructive) {
                                    MeloXDestructiveRed
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                iconSize = 21.sp,
                            )
                        },
                        showTopSeparator = index > 0,
                        onClick = null,
                    )
                }
            }
            if (busy) {
                CircularProgressIndicator(
                    Modifier.padding(top = 12.dp).size(18.dp),
                    color = MaterialTheme.colorScheme.primary,
                    strokeWidth = 2.dp,
                )
            }
        }
    }
}
