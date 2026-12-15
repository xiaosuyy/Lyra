package com.lladlam.melox.ui.player

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.lladlam.melox.R
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import com.lladlam.melox.core.music.provider.FavoriteCapability
import com.lladlam.melox.core.music.provider.DownloadCapability
import com.lladlam.melox.core.music.provider.MeloXMusicProviders
import com.lladlam.melox.core.music.provider.MeloXUnifiedFavorites
import com.lladlam.melox.core.music.provider.PlaybackCapability
import com.lladlam.melox.core.music.provider.PlaylistSyncCapability
import com.lladlam.melox.core.music.provider.PlaylistWriteCapability
import com.lladlam.melox.core.music.provider.ProviderAccountManager
import com.lladlam.melox.core.music.provider.loadAllMusicPages
import com.lladlam.melox.core.music.provider.MeloXLegacyUiBridge
import com.lladlam.melox.playback.PlaybackCommands
import com.lladlam.melox.core.network.MeloXSearchKind
import com.lladlam.melox.core.provider.bilibili.BilibiliLyricOffsetStore
import com.lladlam.melox.core.provider.local.LocalRecognitionCoordinator
import com.lladlam.melox.core.download.MeloXProviderDownloadStore
import com.lladlam.melox.ui.glass.MeloXActionIcon
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXGlassDialog
import com.lladlam.melox.ui.glass.MeloXSymbol
import com.lladlam.melox.ui.glass.MeloXQuickActionTile
import com.lladlam.melox.ui.animation.meloXPanelEnter
import com.lladlam.melox.ui.animation.meloXPanelExit
import com.lladlam.melox.ui.glass.MeloXGlassSheet
import com.lladlam.melox.ui.glass.MeloXIosListRow
import com.lladlam.melox.ui.glass.MeloXLiquidSlider
import com.lladlam.melox.ui.search.MeloXSearchLaunchBus
import com.lladlam.melox.ui.sharing.MusicShareData
import com.lladlam.melox.ui.sharing.MusicShareManager
import com.lladlam.melox.ui.sharing.MusicSharePreviewDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.res.stringResource

private enum class ProviderSongActionPage {
    Main,
    Sleep,
    Playlists,
}

/**
 * Actions valid for non-NetEase provider tracks. Remote writes only appear when
 * the active provider exposes an explicit capability backed by a real platform
 * API. QQ uses FavoriteCapability; Kugou uses PlaylistWriteCapability.
 */
@Composable
internal fun MeloXProviderSongActionsOverlay(
    state: MeloXPlaybackUiState?,
    identity: MusicResourceId,
    visible: Boolean,
    onDismiss: () -> Unit,
    onNavigateSearch: ((String, MeloXSearchKind) -> Unit)? = null,
    onLocalMetadataChanged: () -> Unit = {},
    // ★ 「天际歌词」入口（2026-10-07）。只有平板双栏传得进来，见
    //   [MeloXNowPlayingActionsSheet] 同名声明的注释；为 null 时本行不渲染。
    onShowSkyline: (() -> Unit)? = null,
    track: MusicTrack? = null,
    onEditPlaylistTrack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val registry = remember(context) { MeloXMusicProviders.create(context) }
    val generation by registry.changes.collectAsState()
    val provider = remember(identity.sourceId, generation) { registry[identity.sourceId] }
    val favoriteCapability = (provider as? FavoriteCapability)?.takeIf {
        identity.sourceId.builtIn != null || provider.supports(com.lladlam.melox.core.music.provider.MusicCapability.Favorites)
    }
    val downloadCapability = (provider as? DownloadCapability)?.takeIf {
        identity.sourceId.builtIn != null || provider.supports(com.lladlam.melox.core.music.provider.MusicCapability.Download)
    }
    // 没有原生下载接口的音源（QQ / 酷狗 / 酷我 / 汽水 / B站 / Jellyfin）直接用播放解析
    // 的地址下载 —— 播的是哪个音源，下下来的就是哪个音源；本地歌曲本身已是文件，不再提供。
    val playbackCapability = provider as? PlaybackCapability
    val canDownload = identity.sourceId.builtIn != MusicSource.Local &&
        (downloadCapability != null || playbackCapability != null)
    val downloadStore = remember { MeloXProviderDownloadStore.get(context) }
    val localPlaylistProvider = remember(context) {
        registry[MusicSource.Local] as? com.lladlam.melox.core.provider.local.LocalProvider
    }
    val playlistWriteCapability = (provider as? PlaylistWriteCapability)?.takeIf {
        identity.sourceId.builtIn != MusicSource.Local
    }
    val playlistSyncCapability = (provider as? PlaylistSyncCapability)?.takeIf {
        identity.sourceId.builtIn != MusicSource.Local
    }
    val accountManager = remember { ProviderAccountManager(context) }
    val providerLoggedIn = remember(identity.sourceId, visible, generation) {
        identity.sourceId.builtIn?.let { accountManager.state(it).loggedIn } ?: (provider != null)
    }
    val actionTrack = remember(identity, track, state?.title, state?.artist, state?.album, state?.durationMs) {
        track ?: MusicTrack(
            id = identity,
            title = state?.title.orEmpty().ifBlank { "未知歌曲" },
            artists = listOf(
                MusicArtistRef(name = state?.artist.orEmpty().ifBlank { "未知歌手" }),
            ),
            album = state?.album?.takeIf(String::isNotBlank)?.let { com.lladlam.melox.core.music.model.MusicAlbumRef(name = it) },
            artworkUrl = state?.artworkUrl,
            durationMs = state?.durationMs?.takeIf { it > 0L },
            providerMetadata = when (identity.sourceId.builtIn) {
                MusicSource.Kugou -> ProviderTrackMetadata.Kugou(hash = identity.value)
                MusicSource.Kuwo -> ProviderTrackMetadata.Kuwo(mid = identity.value.toLongOrNull() ?: 0L)
                else -> ProviderTrackMetadata.Empty
            },
        )
    }

    val unifiedFavoritesEnabled = MeloXUnifiedFavorites.enabled(context)
    val unifiedFavoritesRevision = MeloXUnifiedFavorites.revision
    var page by androidx.compose.runtime.saveable.rememberSaveable(identity, visible) { mutableStateOf(ProviderSongActionPage.Main) }
    var favoriteKnownState by remember(identity) { mutableStateOf<Boolean?>(null) }
    var favoriteWorking by remember(identity) { mutableStateOf(false) }
    var writablePlaylists by remember(identity) { mutableStateOf<List<MusicPlaylistSummary>>(emptyList()) }
    var localPlaylists by remember(identity) { mutableStateOf<List<MusicPlaylistSummary>>(emptyList()) }
    var createPlaylistLocally by remember(identity) { mutableStateOf(true) }
    var showCreatePlaylist by remember(identity, visible, page) { mutableStateOf(false) }
    var newPlaylistName by androidx.compose.runtime.saveable.rememberSaveable(identity, visible, page) { mutableStateOf("") }
    var playlistsLoading by remember(identity) { mutableStateOf(false) }
    var playlistWriteWorking by remember(identity) { mutableStateOf(false) }
    var actionStatus by remember(identity) { mutableStateOf<String?>(null) }
    var actionError by remember(identity) { mutableStateOf<String?>(null) }
    var recognitionWorking by remember(identity) { mutableStateOf(false) }
    var nativeFavoriteOpen by remember(identity, visible) { mutableStateOf(false) }
    var shareData by remember(identity, visible) { mutableStateOf<MusicShareData?>(null) }
    if (nativeFavoriteOpen && provider is com.lladlam.melox.core.plugin.PluginMusicProvider && favoriteCapability != null) {
        com.lladlam.melox.ui.search.PluginFavoriteDialog(provider, actionTrack) { nativeFavoriteOpen = false }
    }
    val downloaded = downloadStore.isDownloaded(identity)
    val downloading = downloadStore.isDownloading(identity)
    val bilibiliOffsetState = if (identity.sourceId.builtIn == MusicSource.Bilibili) {
        BilibiliLyricOffsetStore.state(context, identity.value)
    } else null

    LaunchedEffect(identity, visible, unifiedFavoritesEnabled, unifiedFavoritesRevision) {
        if (visible && unifiedFavoritesEnabled) {
            favoriteKnownState = MeloXUnifiedFavorites.contains(context, actionTrack)
        }
        if (visible && !unifiedFavoritesEnabled && favoriteCapability is com.lladlam.melox.core.music.provider.FavoriteStateCapability) {
            try { favoriteKnownState = favoriteCapability.isFavorite(actionTrack) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { actionError = failure.message }
        }
    }

    BackHandler(enabled = visible) {
        if (page == ProviderSongActionPage.Main) onDismiss() else page = ProviderSongActionPage.Main
    }

    // 海报预览替换操作面板，关闭预览后才真正收起整个弹窗。
    shareData?.let { data ->
        MusicSharePreviewDialog(data) {
            shareData = null
            onDismiss()
        }
    }

    // Same floating glass action sheet as the NetEase overlay.
    MeloXGlassSheet(
        visible = visible && shareData == null,
        onDismiss = onDismiss,
        modifier = Modifier.heightIn(
            max = with(LocalConfiguration.current) { screenHeightDp.dp * 0.86f },
        ),
    ) {
        AnimatedContent(
                    targetState = page,
                    transitionSpec = {
                        meloXPanelEnter() togetherWith meloXPanelExit()
                    },
            modifier = Modifier.fillMaxWidth(),
            label = "provider-song-action-page",
        ) { target ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        // 与网易云浮层一致：主页面不再显示「音源 / 歌名」页头，
                        // 二三级页只保留页名。
                        if (target != ProviderSongActionPage.Main) {
                            PageHeading(
                                when (target) {
                                    ProviderSongActionPage.Sleep -> stringResource(R.string.player_sleep_timer)
                                    ProviderSongActionPage.Playlists -> stringResource(R.string.player_choose_playlist)
                                    ProviderSongActionPage.Main -> ""
                                },
                            )
                        }

                        // Rows sit directly on the sheet glass — an inner grouped
                        // card here read as a second panel.
                        when (target) {
                            ProviderSongActionPage.Main -> {
                                // Lyra 风格顶部快捷操作（定时/下载/加入歌单）。
                                Row(
                                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    if (state != null) {
                                        MeloXQuickActionTile(
                                            label = stringResource(R.string.player_sleep_timer),
                                            symbol = MeloXSymbol.Moon,
                                            onClick = { page = ProviderSongActionPage.Sleep },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    if (canDownload) {
                                        MeloXQuickActionTile(
                                            label = when {
                                                downloadStore.downloads.any { it.track.id == identity } -> stringResource(R.string.player_delete_download)
                                                else -> {
                                                    val p = downloadStore.downloadProgress["${identity.sourceId.value}:${identity.value}"]
                                                    when {
                                                        p != null && p >= 0f -> "下载中 ${(p * 100).toInt()}%"
                                                        downloadStore.isDownloading(identity) -> stringResource(R.string.player_downloading)
                                                        else -> stringResource(R.string.player_download_local)
                                                    }
                                                }
                                            },
                                            symbol = if (downloadStore.downloads.any { it.track.id == identity }) MeloXSymbol.Trash else MeloXSymbol.Download,
                                            onClick = {
                                                if (downloadStore.downloads.any { it.track.id == identity }) downloadStore.remove(identity) else {
                                                    downloadStore.start(actionTrack)
                                                    actionStatus = context.getString(R.string.player_download_queued, identity.sourceId.displayName)
                                                }
                                            },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    MeloXQuickActionTile(
                                        label = stringResource(R.string.player_add_to_playlist),
                                        symbol = MeloXSymbol.AddToPlaylist,
                                        onClick = {
                                            page = ProviderSongActionPage.Playlists
                                            playlistsLoading = true
                                            actionStatus = null
                                            actionError = null
                                            scope.launch {
                                                val localProvider = localPlaylistProvider
                                                runCatching {
                                                    withContext(Dispatchers.IO) {
                                                        if (localProvider != null) {
                                                            loadAllMusicPages(key = { it.id }) { p ->
                                                                localProvider.writablePlaylists(page = p, pageSize = 50)
                                                            }
                                                        } else {
                                                            emptyList()
                                                        }
                                                    }
                                                }.onSuccess { playlists ->
                                                    localPlaylists = playlists
                                                }.onFailure { failure ->
                                                    localPlaylists = emptyList()
                                                    actionError = failure.message ?: context.getString(R.string.player_writable_playlists_failed)
                                                }
                                                val providerCapability = playlistWriteCapability
                                                if (providerCapability != null && providerLoggedIn) {
                                                    runCatching {
                                                        withContext(Dispatchers.IO) {
                                                            loadAllMusicPages(key = { it.id }) { p ->
                                                                providerCapability.writablePlaylists(page = p, pageSize = 50)
                                                            }
                                                        }
                                                    }.onSuccess { playlists ->
                                                        writablePlaylists = playlists
                                                        if (playlists.isEmpty() && localPlaylists.isEmpty()) {
                                                            actionError = context.getString(R.string.player_no_user_playlists)
                                                        }
                                                    }.onFailure { failure ->
                                                        writablePlaylists = emptyList()
                                                        actionError = failure.message ?: context.getString(R.string.player_writable_playlists_failed)
                                                    }
                                                } else {
                                                    writablePlaylists = emptyList()
                                                }
                                                playlistsLoading = false
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                // 下载中实时进度条（B站 / QQ 等三方音源，播哪个下哪个）。
                                val providerProgressNow = downloadStore.downloadProgress["${identity.sourceId.value}:${identity.value}"]
                                if (providerProgressNow != null && providerProgressNow >= 0f && downloadStore.isDownloading(identity)) {
                                    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                                        LinearProgressIndicator(
                                            progress = { providerProgressNow },
                                            modifier = Modifier.fillMaxWidth().height(4.dp),
                                        )
                                    }
                                }
                                // ★ 平板双栏专属：⋯ 里补一条进「天际歌词」的通道（2026-10-07）。
                                //   放**第一条**（与 `MeloXSongActionsOverlay` 同位置）—— 它切的是
                                //   "整屏呈现方式"，与下面那一串歌曲操作不是一类。`onShowSkyline`
                                //   为 null（手机 / 竖屏）时整行不渲染，旧菜单逐像素不变。
                                onShowSkyline?.let { openSkyline ->
                                    ProviderActionItem(stringResource(R.string.player_skyline_lyrics), "☰") {
                                        openSkyline()
                                        onDismiss()
                                    }
                                }
                                if (identity.sourceId.builtIn == MusicSource.Local) {
                                    ProviderActionItem(
                                        title = if (recognitionWorking) stringResource(R.string.player_recognizing) else stringResource(R.string.player_recognize),
                                        symbol = "⌁",
                                        enabled = !recognitionWorking,
                                    ) {
                                        recognitionWorking = true
                                        actionStatus = null
                                        actionError = null
                                        scope.launch {
                                            runCatching {
                                                LocalRecognitionCoordinator(context).recognize(identity.value)
                                            }.onSuccess { outcome ->
                                                actionStatus = outcome.matched?.let {
                                                    context.getString(R.string.player_matched, it.name, it.artists)
                                                } ?: context.getString(R.string.player_no_match)
                                                onLocalMetadataChanged()
                                            }.onFailure {
                                                actionError = it.message ?: context.getString(R.string.player_recognize_failed)
                                            }
                                            recognitionWorking = false
                                        }
                                    }
                                }
                                if (favoriteCapability != null || unifiedFavoritesEnabled) {
                                    if (provider is com.lladlam.melox.core.plugin.PluginMusicProvider) {
                                        if (favoriteCapability != null) ProviderActionItem("音源收藏状态", "♡") { nativeFavoriteOpen = true }
                                    }
                                    ProviderActionItem(
                                        title = when {
                                            !unifiedFavoritesEnabled && !providerLoggedIn ->
                                                stringResource(R.string.player_login_for_favorites, identity.sourceId.displayName)
                                            favoriteWorking -> stringResource(R.string.player_updating_favorites)
                                            favoriteKnownState == true -> stringResource(R.string.player_remove_favorite)
                                            else -> stringResource(R.string.player_add_favorite)
                                        },
                                        symbol = if (favoriteKnownState == true) "♥" else "♡",
                                        enabled = (unifiedFavoritesEnabled || providerLoggedIn) && !favoriteWorking,
                                    ) {
                                        val targetFavorite = favoriteKnownState != true
                                        if (unifiedFavoritesEnabled) {
                                            favoriteKnownState = MeloXUnifiedFavorites.toggle(context, actionTrack)
                                            favoriteWorking = true
                                            actionError = null
                                            // Mirror into the owning provider as well. NetEase's
                                            // library refresh reads /api/song/like/get, so a
                                            // local-only write disappeared on the next refresh.
                                            scope.launch {
                                                runCatching {
                                                    if (identity.sourceId.builtIn == MusicSource.Netease) {
                                                        com.lladlam.melox.core.network.NeteaseMusicOperationsClient(
                                                            cookieProvider = { NeteaseSessionStore.readCookie(context) },
                                                        ).setSongLiked(identity.value.toLong(), targetFavorite)
                                                    }
                                                }
                                                favoriteWorking = false
                                            }
                                            actionStatus = if (favoriteKnownState == true) {
                                                context.getString(R.string.player_added_favorite, "Lyra「我喜欢」")
                                            } else {
                                                context.getString(R.string.player_removed_favorite, "Lyra「我喜欢」")
                                            }
                                            return@ProviderActionItem
                                        }
                                        val capability = favoriteCapability ?: return@ProviderActionItem
                                        favoriteWorking = true
                                        actionStatus = null
                                        actionError = null
                                        scope.launch {
                                            runCatching {
                                                capability.setFavorite(actionTrack, targetFavorite)
                                            }.onSuccess {
                                                favoriteKnownState = targetFavorite
                                                actionStatus = if (targetFavorite) {
                                                    context.getString(R.string.player_added_favorite, identity.sourceId.displayName)
                                                } else {
                                                    context.getString(R.string.player_removed_favorite, identity.sourceId.displayName)
                                                }
                                            }.onFailure { failure ->
                                                actionError = failure.message ?: context.getString(R.string.player_favorite_failed)
                                            }
                                            favoriteWorking = false
                                        }
                                    }
                                }

                                ProviderActionItem(stringResource(R.string.player_play_next), "▷") {
                                    PlaybackCommands.playNext(context, MeloXLegacyUiBridge.track(actionTrack))
                                    onDismiss()
                                }
                                ProviderActionItem(stringResource(R.string.player_add_to_queue), "+") {
                                    PlaybackCommands.addToQueue(context, MeloXLegacyUiBridge.track(actionTrack))
                                    onDismiss()
                                }
                                ProviderActionItem(stringResource(R.string.player_system_share), "↗") {
                                    shareData = MusicShareManager.dataFor(actionTrack)
                                }
                                onEditPlaylistTrack?.let { edit ->
                                    ProviderActionItem(stringResource(R.string.playlist_actions), "•••") { onDismiss(); edit() }
                                }
                                if (identity.sourceId.builtIn != MusicSource.Bilibili && !actionTrack.album?.name.isNullOrBlank() && onNavigateSearch != null) {
                                    ProviderActionItem(stringResource(R.string.player_go_album, actionTrack.album!!.name), "▣") {
                                        val target = actionTrack.album.name
                                        MeloXSearchLaunchBus.post(target, MeloXSearchKind.Albums)
                                        onDismiss()
                                        onNavigateSearch(target, MeloXSearchKind.Albums)
                                    }
                                }
                                if (identity.sourceId.builtIn != MusicSource.Bilibili && actionTrack.artists.isNotEmpty() && onNavigateSearch != null) {
                                    ProviderActionItem(stringResource(R.string.player_go_artist, actionTrack.artistText), "♬") {
                                        val target = actionTrack.artists.first().name
                                        MeloXSearchLaunchBus.post(target, MeloXSearchKind.Artists)
                                        onDismiss()
                                        onNavigateSearch(target, MeloXSearchKind.Artists)
                                    }
                                }

                            }

                            ProviderSongActionPage.Sleep -> {
                                listOf(15, 30, 45, 60, 90).forEach { minutes ->
                                    ProviderActionItem(stringResource(R.string.player_sleep_minutes, minutes), "◷") {
                                        state?.setSleepTimer(minutes)
                                        onDismiss()
                                    }
                                }
                                if (state != null && state.sleepTimerEndRealtimeMs > 0L) {
                                    val remainingMinutes = ((state.sleepTimerEndRealtimeMs - System.currentTimeMillis()) / 60_000L)
                                        .coerceAtLeast(1L).toInt()
                                    ProviderActionItem(
                                        stringResource(R.string.player_sleep_remaining, remainingMinutes),
                                        "◷",
                                    ) {}
                                    ProviderActionItem(
                                        stringResource(
                                            R.string.player_sleep_end_at,
                                            android.text.format.DateFormat.getTimeFormat(context)
                                                .format(java.util.Date(state.sleepTimerEndRealtimeMs)),
                                        ),
                                        "◷",
                                    ) {}
                                    ProviderActionItem(stringResource(R.string.player_cancel_sleep), "×") {
                                        state.cancelSleepTimer()
                                        onDismiss()
                                    }
                                }
                                ProviderActionItem(stringResource(R.string.player_back), "‹") { page = ProviderSongActionPage.Main }
                            }

                            ProviderSongActionPage.Playlists -> {
                                ProviderActionItem(
                                    title = stringResource(R.string.player_new_playlist),
                                    symbol = "＋",
                                    enabled = !playlistWriteWorking,
                                ) {
                                    createPlaylistLocally = true
                                    newPlaylistName = ""
                                    showCreatePlaylist = true
                                }
                                if (playlistSyncCapability != null && providerLoggedIn) {
                                    ProviderActionItem(
                                        title = "${stringResource(R.string.player_new_playlist)} · ${identity.sourceId.displayName}",
                                        symbol = "＋",
                                        enabled = !playlistWriteWorking,
                                    ) {
                                        createPlaylistLocally = false
                                        newPlaylistName = ""
                                        showCreatePlaylist = true
                                    }
                                }
                                if (playlistsLoading) {
                                    ProviderActionItem(stringResource(R.string.player_loading_writable), "…", enabled = false) {}
                                } else {
                                    if (localPlaylists.isNotEmpty()) {
                                        PageHeading(stringResource(R.string.player_local_playlists))
                                        localPlaylists.forEach { playlist ->
                                            ProviderActionItem(
                                                title = playlist.title,
                                                symbol = "▣",
                                                enabled = !playlistWriteWorking,
                                            ) {
                                                val provider = localPlaylistProvider ?: return@ProviderActionItem
                                                playlistWriteWorking = true
                                                actionError = null
                                                actionStatus = null
                                                scope.launch {
                                                    runCatching {
                                                        withContext(Dispatchers.IO) {
                                                            provider.addTrackToPlaylist(actionTrack, playlist)
                                                        }
                                                    }.onSuccess {
                                                        actionStatus = context.getString(R.string.player_added_to_playlist, playlist.title)
                                                        page = ProviderSongActionPage.Main
                                                    }.onFailure { failure ->
                                                        actionError = failure.message ?: context.getString(R.string.player_add_playlist_failed)
                                                    }
                                                    playlistWriteWorking = false
                                                }
                                            }
                                        }
                                    }
                                    if (writablePlaylists.isNotEmpty()) {
                                        PageHeading(identity.sourceId.displayName)
                                        writablePlaylists.forEach { playlist ->
                                            ProviderActionItem(
                                                title = playlist.title,
                                                symbol = "▣",
                                                enabled = !playlistWriteWorking,
                                            ) {
                                                val capability = playlistWriteCapability ?: return@ProviderActionItem
                                                playlistWriteWorking = true
                                                actionError = null
                                                actionStatus = null
                                                scope.launch {
                                                    runCatching {
                                                        withContext(Dispatchers.IO) {
                                                            capability.addTrackToPlaylist(actionTrack, playlist)
                                                        }
                                                    }.onSuccess {
                                                        actionStatus = context.getString(R.string.player_added_to_playlist, playlist.title)
                                                        page = ProviderSongActionPage.Main
                                                    }.onFailure { failure ->
                                                        actionError = failure.message ?: context.getString(R.string.player_add_playlist_failed)
                                                    }
                                                    playlistWriteWorking = false
                                                }
                                            }
                                        }
                                    }
                                    if (localPlaylists.isEmpty() && writablePlaylists.isEmpty()) {
                                        ProviderActionItem(stringResource(R.string.player_no_writable), "—", enabled = false) {}
                                    }
                                }
                                ProviderActionItem(stringResource(R.string.player_back), "‹") { page = ProviderSongActionPage.Main }
                            }
                        }
                        if (target == ProviderSongActionPage.Main && identity.sourceId.builtIn == MusicSource.Bilibili) {
                            val persistedOffset = bilibiliOffsetState?.value ?: 0
                            var displayedOffset by remember(identity.value, persistedOffset) {
                                mutableIntStateOf(persistedOffset)
                            }
                            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(stringResource(R.string.player_lyric_offset), fontWeight = FontWeight.SemiBold)
                                    Text(
                                        when {
                                            displayedOffset == 0 -> stringResource(R.string.player_lyric_sync)
                                            displayedOffset > 0 -> stringResource(R.string.player_lyric_ahead, displayedOffset)
                                            else -> stringResource(R.string.player_lyric_behind, displayedOffset)
                                        },
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .62f),
                                        fontSize = 12.sp,
                                    )
                                }
                                MeloXLiquidSlider(
                                    value = displayedOffset.toFloat(),
                                    onTransientValueChange = { raw ->
                                        displayedOffset = raw.toInt()
                                    },
                                    onValueChange = { quantized ->
                                        displayedOffset = quantized.toInt()
                                        BilibiliLyricOffsetStore.write(context, identity.value, quantized.toInt())
                                    },
                                    valueRange = -5_000f..5_000f,
                                    stepSize = 100f,
                                    visibilityThreshold = 1f,
                                    contentDescription = stringResource(R.string.player_lyric_offset),
                                )
                            }
                        }
                        ProviderActionStatus(actionStatus, actionError)
                        if (showCreatePlaylist) {
                            MeloXGlassDialog(
                                visible = true,
                                onDismiss = { if (!playlistWriteWorking) showCreatePlaylist = false },
                            ) {
                                Text(
                                    stringResource(R.string.player_new_playlist),
                                    fontWeight = FontWeight.Bold,
                                )
                                OutlinedTextField(
                                    value = newPlaylistName,
                                    onValueChange = { newPlaylistName = it },
                                    singleLine = true,
                                    label = { Text(stringResource(R.string.player_playlist_name)) },
                                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                                )
                                Row(
                                    Modifier.fillMaxWidth().padding(top = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    MeloXGlassButton(
                                        onClick = { if (!playlistWriteWorking) showCreatePlaylist = false },
                                        modifier = Modifier.weight(1f),
                                        enabled = !playlistWriteWorking,
                                        contentPadding = PaddingValues(vertical = 11.dp),
                                    ) { Text(stringResource(android.R.string.cancel)) }
                                    MeloXGlassButton(
                                        onClick = {
                                            if (playlistWriteWorking) return@MeloXGlassButton
                                            val name = newPlaylistName.trim().ifBlank {
                                                context.getString(R.string.player_new_playlist)
                                            }
                                            playlistWriteWorking = true
                                            actionError = null
                                            actionStatus = null
                                            scope.launch {
                                                runCatching {
                                                    withContext(Dispatchers.IO) {
                                                        if (createPlaylistLocally) {
                                                            val local = localPlaylistProvider
                                                                ?: error("本地歌单不可用")
                                                            val created = local.createPlaylist(name)
                                                            local.addTrackToPlaylist(actionTrack, created)
                                                            created
                                                        } else {
                                                            val sync = playlistSyncCapability
                                                                ?: error("当前音源不支持创建歌单")
                                                            val write = playlistWriteCapability
                                                                ?: error("当前音源不支持添加歌曲到歌单")
                                                            val created = sync.createPlaylist(name)
                                                            write.addTrackToPlaylist(actionTrack, created)
                                                            created
                                                        }
                                                    }
                                                }.onSuccess { created ->
                                                    showCreatePlaylist = false
                                                    actionStatus = context.getString(R.string.player_added_to_playlist, created.title)
                                                    page = ProviderSongActionPage.Main
                                                }.onFailure { failure ->
                                                    actionError = failure.message ?: context.getString(R.string.player_playlist_create_failed)
                                                }
                                                playlistWriteWorking = false
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        enabled = !playlistWriteWorking,
                                        style = MeloXGlassButtonStyle.BorderedProminent,
                                        contentPadding = PaddingValues(vertical = 11.dp),
                                    ) { Text(stringResource(R.string.player_create_and_add)) }
                                }
                            }
                        }
        }
    }
}

}

@Composable
private fun ProviderActionStatus(
    status: String?,
    error: String?,
) {
    status?.let { message ->
        Text(
            message,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.66f),
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
        )
    }
    error?.let { message ->
        Text(
            message,
            color = Color(0xFFFF8A80),
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun PageHeading(title: String) {
    Text(
        title,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .58f),
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(bottom = 10.dp),
    )
}

@Composable
private fun ProviderActionItem(
    title: String,
    symbol: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val foreground = MaterialTheme.colorScheme.onSurface
    MeloXIosListRow(
        title = title,
        leading = {
            MeloXActionIcon(
                token = symbol,
                color = foreground.copy(alpha = if (enabled) .82f else .31f),
                enabled = enabled,
                modifier = Modifier.size(22.dp),
            )
        },
        onClick = if (enabled) onClick else null,
        showTopSeparator = true,
    )
}

