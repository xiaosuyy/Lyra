package com.lladlam.melox.ui.library

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.lladlam.melox.R
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.library.NeteaseLibraryClient
import com.lladlam.melox.core.library.NeteasePlaylistSummary
import com.lladlam.melox.core.network.NeteaseMusicOperationsClient
import com.lladlam.melox.core.network.NeteaseSearchClient
import com.lladlam.melox.ui.glass.MeloXFrostedGlassSpec
import com.lladlam.melox.ui.glass.MeloXGlassMaterial
import com.lladlam.melox.ui.glass.MeloXGlassMenuActionRow
import com.lladlam.melox.ui.glass.MeloXGlassSheet
import com.lladlam.melox.ui.glass.MeloXIosListRow
import com.lladlam.melox.ui.glass.MeloXPressSlideMenu
import com.lladlam.melox.ui.glass.MeloXTypography
import com.lladlam.melox.ui.glass.MeloXSymbol
import com.lladlam.melox.ui.glass.MeloXSymbolIcon
import com.lladlam.melox.ui.glass.meloXGlassMenuSurfaceColor
import com.lladlam.melox.ui.glass.meloXGlassPopupRimColor
import com.lladlam.melox.ui.glass.meloXGlassSurface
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
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val client = remember(app) { NeteaseLibraryClient(cookieProvider = { NeteaseSessionStore.readCookie(app) }) }
    val operations = remember(app) { NeteaseMusicOperationsClient(cookieProvider = { NeteaseSessionStore.readCookie(app) }) }
    val account = remember(app) { NeteaseSearchClient(cookieProvider = { NeteaseSessionStore.readCookie(app) }) }
    var subscribed by remember(playlist.id, visible) { mutableStateOf<Boolean?>(null) }
    var busy by remember(playlist.id, visible) { mutableStateOf(false) }
    var message by remember(playlist.id, visible) { mutableStateOf<String?>(null) }
    var sortMenuVisible by remember(playlist.id, visible) { mutableStateOf(false) }

    LaunchedEffect(visible, playlist.id) {
        if (!visible || providerCollection || !playlistManagement) return@LaunchedEffect
        runCatching {
            val profile = account.accountProfile()
            withContext(Dispatchers.IO) { client.userPlaylistsBlocking(profile.userId) }.any { it.id == playlist.id }
        }.onSuccess { subscribed = it }
    }
    BackHandler(enabled = visible, onBack = onDismiss)

    val density = LocalDensity.current
    val sortModes = MeloXPlaylistSortMode.entries
    val sortTitles = sortModes.map { stringResource(it.titleRes) }
    // Hoisted so the panel width can be measured before the popup is laid out:
    // the menu sizes itself to the longest label instead of padding a fixed box.
    val actions = buildList {
        add(PlaylistActionSpec(stringResource(R.string.playlist_share), MeloXSymbol.Share) {
            if (onShare != null) onShare() else scope.launch { sharePlaylistFromDetail(context, playlist) }
            onDismiss()
        })
        if (canDownload) add(PlaylistActionSpec(stringResource(R.string.playlist_batch_download), MeloXSymbol.Download) { onDismiss(); onBatchDownload() })
        if (!providerCollection && playlistManagement) {
            add(PlaylistActionSpec(stringResource(R.string.playlist_analyze), MeloXSymbol.Refresh) { onDismiss(); onAnalyzePlaylist() })
        }
        onEdit?.let { edit ->
            add(PlaylistActionSpec(stringResource(R.string.playlist_actions), MeloXSymbol.Ellipsis) { onDismiss(); edit() })
        }
        if (!providerCollection && playlistManagement) {
            add(
                PlaylistActionSpec(
                    title = stringResource(if (subscribed == true) R.string.playlist_unsubscribe else R.string.playlist_subscribe),
                    symbol = if (subscribed == true) MeloXSymbol.Check else MeloXSymbol.Plus,
                    enabled = !busy,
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
                            else error.message ?: "订阅操作失败"
                        } finally {
                            busy = false
                        }
                    }
                },
            )
        }
        add(PlaylistActionSpec(stringResource(R.string.action_refresh), MeloXSymbol.Refresh) { onRefresh(); onDismiss() })
        add(PlaylistActionSpec(stringResource(R.string.playlist_sort, stringResource(sortMode.titleRes)), MeloXSymbol.ArrowDown) { sortMenuVisible = true })
    }
    val textMeasurer = rememberTextMeasurer()
    val menuWidth = remember(actions, sortTitles, density, textMeasurer) {
        val labelWidthPx = (actions.map { it.title } + sortTitles).maxOfOrNull { label ->
            textMeasurer.measure(
                text = label,
                style = MeloXTypography.body,
                maxLines = 1,
                softWrap = false,
            ).size.width
        } ?: 0
        val horizontalPaddingPx = with(density) { (16.dp * 2 + 22.dp + 12.dp).roundToPx() }
        // 排序子菜单的 ✓ 钉在右缘，给最长的行预留一个对勾的宽度。
        val trailingAllowancePx = with(density) { 20.dp.roundToPx() }
        with(density) {
            (labelWidthPx + horizontalPaddingPx + trailingAllowancePx).toDp().coerceIn(104.dp, 300.dp)
        }
    }
    if (visible) Popup(
        popupPositionProvider = remember(density) {
            PlaylistMenuPositionProvider(
                gapPx = with(density) { 6.dp.roundToPx() },
                marginPx = with(density) { 10.dp.roundToPx() },
            )
        },
        onDismissRequest = onDismiss,
        properties = PopupProperties(
            focusable = true,
            dismissOnClickOutside = true,
            dismissOnBackPress = true,
            usePlatformDefaultWidth = false,
        ),
    ) {
        // Anchored "more" panel: one continuous glass surface. The rows sit
        // directly on the frost (no inner card) so the menu never reads as two
        // stacked panels.
        Column(
            Modifier
                .width(menuWidth)
                .heightIn(max = 380.dp)
                .meloXGlassSurface(
                    shape = RoundedCornerShape(20.dp),
                    material = MeloXGlassMaterial.Regular,
                    tint = Color.Transparent,
                    surfaceColor = meloXGlassMenuSurfaceColor(),
                    spec = MeloXFrostedGlassSpec,
                )
                .clip(RoundedCornerShape(20.dp))
                .border(0.5.dp, meloXGlassPopupRimColor(), RoundedCornerShape(20.dp)),
        ) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 4.dp),
            ) {
            message?.let {
                Text(
                    it,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
            val slideState = rememberMeloXPressSlideMenuState()
            val sortSlideState = rememberMeloXPressSlideMenuState()
            MeloXPressSlideMenu(
                state = slideState,
                onActivate = { index ->
                    actions.getOrNull(index)?.takeIf { it.enabled }?.let { it.onClick() }
                },
            ) {
                actions.forEachIndexed { index, action ->
                    MeloXGlassMenuActionRow(
                        title = action.title,
                        modifier = Modifier.meloXPressSlideItem(slideState, index, action.enabled),
                        enabled = action.enabled,
                        showTopSeparator = index > 0,
                        icon = {
                            MeloXSymbolIcon(
                                action.symbol,
                                Modifier.size(22.dp),
                                MaterialTheme.colorScheme.onSurface,
                                iconSize = 21.sp,
                            )
                        },
                    )
                }
            }
            if (busy) Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), color = MaterialTheme.colorScheme.primary, strokeWidth = 2.dp)
                Spacer(Modifier.size(10.dp))
                Text(stringResource(R.string.playlist_working), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .6f))
            }
            // Sort options expand inside the same glass panel (no Material
            // DropdownMenu window) so the menu keeps one continuous surface.
            if (sortMenuVisible) {
                Spacer(Modifier.height(6.dp))
                MeloXPressSlideMenu(
                    state = sortSlideState,
                    onActivate = { index ->
                        sortModes.getOrNull(index)?.let { candidate ->
                            onSortModeChanged(candidate)
                            sortMenuVisible = false
                            onDismiss()
                        }
                    },
                ) {
                    sortModes.forEachIndexed { index, candidate ->
                        MeloXGlassMenuActionRow(
                            title = stringResource(candidate.titleRes),
                            modifier = Modifier.meloXPressSlideItem(sortSlideState, index),
                            trailing = if (candidate == sortMode) {
                                { Text("✓", color = MaterialTheme.colorScheme.primary) }
                            } else null,
                            showTopSeparator = index > 0,
                        )
                    }
                }
            }
        }
    }
}
}

private data class PlaylistActionSpec(
    val title: String,
    val symbol: MeloXSymbol,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

private fun sharePlaylist(context: Context, playlist: NeteasePlaylistSummary) {
    runCatching {
        context.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "${playlist.name}\nhttps://music.163.com/playlist?id=${playlist.id}"),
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
    BackHandler(onBack = onDismiss)
    MeloXGlassSheet(
        visible = true,
        onDismiss = onDismiss,
        modifier = Modifier.heightIn(
            max = with(LocalConfiguration.current) { screenHeightDp.dp * 0.86f },
        ),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp),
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
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            if (canRename) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    singleLine = true,
                    label = { Text(stringResource(R.string.player_playlist_name)) },
                )
            }
            Spacer(Modifier.height(12.dp))
            val slideState = rememberMeloXPressSlideMenuState()
            val actions = buildList {
                if (canRename) {
                    add(PlaylistActionSpec(stringResource(R.string.player_rename_playlist), MeloXSymbol.Check, enabled = !busy) {
                        if (!busy && name.isNotBlank()) onRename(name.trim())
                    })
                }
                if (canDelete) {
                    add(PlaylistActionSpec(stringResource(R.string.player_delete_playlist), MeloXSymbol.Trash, enabled = !busy) {
                        if (!busy) onDelete()
                    })
                }
                if (canMoveUp) {
                    add(PlaylistActionSpec(stringResource(R.string.player_move_up), MeloXSymbol.ArrowDown, enabled = !busy) {
                        if (!busy) onMoveUp()
                    })
                }
                if (canMoveDown) {
                    add(PlaylistActionSpec(stringResource(R.string.player_move_down), MeloXSymbol.ArrowDown, enabled = !busy) {
                        if (!busy) onMoveDown()
                    })
                }
                if (canRemove) {
                    add(PlaylistActionSpec(stringResource(R.string.player_remove_from_playlist), MeloXSymbol.Trash, enabled = !busy) {
                        if (!busy) onRemove()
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
                                MaterialTheme.colorScheme.onSurface,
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

/** 右对齐、优先向下展开的 Popup 定位器（对齐 Lyra 的锚定菜单）。 */
private class PlaylistMenuPositionProvider(
    private val gapPx: Int,
    private val marginPx: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width - marginPx).coerceAtLeast(marginPx)
        val x = (anchorBounds.right - popupContentSize.width).coerceIn(marginPx, maxX)
        val maxY = (windowSize.height - popupContentSize.height - marginPx).coerceAtLeast(marginPx)
        val below = anchorBounds.bottom + gapPx
        val above = anchorBounds.top - gapPx - popupContentSize.height
        val y = when {
            below <= maxY -> below
            above >= marginPx -> above
            else -> below.coerceIn(marginPx, maxY)
        }
        return IntOffset(x, y)
    }
}
