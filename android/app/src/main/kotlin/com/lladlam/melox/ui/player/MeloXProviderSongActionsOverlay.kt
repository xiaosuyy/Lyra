package com.lladlam.melox.ui.player

import com.lladlam.melox.ui.meloXUserMessage

import androidx.lifecycle.compose.collectAsStateWithLifecycle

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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.lladlam.melox.R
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
import com.lladlam.melox.core.provider.local.LocalRecognitionCoordinator
import com.lladlam.melox.core.download.MeloXProviderDownloadStore
import com.lladlam.melox.ui.glass.MeloXSymbolIcon
import com.lladlam.melox.ui.glass.MeloXGlassConfirmDialog
import com.lladlam.melox.ui.glass.MeloXGlassTextField
import com.lladlam.melox.ui.glass.MeloXInlineMessage
import com.lladlam.melox.ui.glass.MeloXInlineMessageText
import com.lladlam.melox.ui.glass.MeloXUndoSnackbar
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
    // 与网易云浮层同名参数：左滑「添加到歌单」打开后直接停在加歌单页。
    openAddToPlaylist: Boolean = false,
) {
    // Route by SOURCE: a NetEase track always gets the full NetEase menu and
    // the NetEase download store, even if an entry point handed it here.
    val neteaseNumericId = identity
        .takeIf { it.sourceId.builtIn == MusicSource.Netease }
        ?.value?.toLongOrNull()?.takeIf { it > 0L }
    if (neteaseNumericId != null) {
        MeloXSongActionsOverlay(
            song = com.lladlam.melox.core.model.SearchSong(
                id = neteaseNumericId,
                name = track?.title ?: state?.title.orEmpty().ifBlank { "未知歌曲" },
                artists = track?.artistText ?: state?.artist.orEmpty(),
                album = track?.album?.name ?: state?.album.orEmpty(),
                albumId = track?.album?.id?.value?.toLongOrNull(),
                artworkUrl = track?.artworkUrl ?: state?.artworkUrl,
                durationMs = track?.durationMs ?: state?.durationMs ?: 0L,
                providerTrack = track,
            ),
            queue = emptyList(),
            visible = visible,
            onDismiss = onDismiss,
            playbackState = state,
            onNavigateSearch = onNavigateSearch,
            onShowSkyline = onShowSkyline,
            onEditPlaylistTrack = onEditPlaylistTrack,
            openAddToPlaylist = openAddToPlaylist,
        )
        return
    }
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val registry = remember(context) { MeloXMusicProviders.create(context) }
    val generation by registry.changes.collectAsStateWithLifecycle()
    val provider = remember(identity.sourceId, generation) { registry[identity.sourceId] }
    val favoriteCapability = (provider as? FavoriteCapability)?.takeIf {
        identity.sourceId.builtIn != null || provider.supports(com.lladlam.melox.core.music.provider.MusicCapability.Favorites)
    }
    // Download gate is the declared capability, for built-ins too: Spotify
    // implements DownloadCapability only to refuse (no Download in its
    // capability set), and the old built-in bypass offered a download that
    // then cross-source substituted audio under a Spotify label.
    val downloadCapability = (provider as? DownloadCapability)?.takeIf {
        provider.supports(com.lladlam.melox.core.music.provider.MusicCapability.Download)
    }
    // Playback-resolution download only for providers with no download
    // interface at all that are known to allow it (Qishui). Providers that
    // implement DownloadCapability without declaring Download (Spotify),
    // preview-only sources (Apple Music) and plugins without the Download
    // capability must not be offered a download via the playback path.
    val playbackCapability = (provider as? PlaybackCapability)?.takeIf {
        provider !is DownloadCapability &&
            identity.sourceId.builtIn == MusicSource.Qishui
    }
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
    var playlistsFailed by remember(identity) { mutableStateOf(false) }
    var localPlaylistContains by remember(identity) { mutableStateOf<Set<String>>(emptySet()) }
    var addedPlaylistKeys by remember(identity) { mutableStateOf<Set<String>>(emptySet()) }
    var showDeleteDownloadConfirm by remember(identity, visible) { mutableStateOf(false) }
    var playlistWriteWorking by remember(identity) { mutableStateOf(false) }
    var actionStatus by remember(identity) { mutableStateOf<String?>(null) }
    var actionError by remember(identity) { mutableStateOf<String?>(null) }
    var recognitionWorking by remember(identity) { mutableStateOf(false) }
    var nativeFavoriteOpen by remember(identity, visible) { mutableStateOf(false) }
    var shareData by remember(identity, visible) { mutableStateOf<MusicShareData?>(null) }
    if (provider is com.lladlam.melox.core.plugin.PluginMusicProvider && favoriteCapability != null) {
        com.lladlam.melox.ui.search.PluginFavoriteDialog(
            provider, actionTrack,
            dismiss = { nativeFavoriteOpen = false },
            visible = nativeFavoriteOpen,
        )
    }
    val downloaded = downloadStore.isDownloaded(identity)
    val downloading = downloadStore.isDownloading(identity)
    // Per-track lyric offset is available for every source now.
    val bilibiliOffsetState = LyricOffsetStore.state(context, identity)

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

    suspend fun loadPlaylists() {
        playlistsLoading = true
        playlistsFailed = false
        actionStatus = null
        actionError = null
        val localProvider = localPlaylistProvider
        runCatching {
            withContext(Dispatchers.IO) {
                if (localProvider != null) {
                    val playlists = loadAllMusicPages(key = { it.id }) { p ->
                        localProvider.writablePlaylists(page = p, pageSize = 50)
                    }
                    val contains = playlists.filter { playlist ->
                        runCatching {
                            localProvider.playlistDetail(playlist, page = 1, pageSize = 1_000)
                                .tracks.any { it.id == actionTrack.id }
                        }.getOrDefault(false)
                    }.map { it.id.value }.toSet()
                    playlists to contains
                } else {
                    emptyList<MusicPlaylistSummary>() to emptySet()
                }
            }
        }.onSuccess { (playlists, contains) ->
            localPlaylists = playlists
            localPlaylistContains = contains
        }.onFailure { failure ->
            localPlaylists = emptyList()
            playlistsFailed = true
            actionError = failure.meloXUserMessage(resources.getString(R.string.player_writable_playlists_failed))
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
            }.onFailure { failure ->
                writablePlaylists = emptyList()
                playlistsFailed = true
                actionError = failure.meloXUserMessage(resources.getString(R.string.player_writable_playlists_failed))
            }
        } else {
            writablePlaylists = emptyList()
        }
        playlistsLoading = false
    }

    // 左滑「添加到歌单」直接落到加歌单页（与网易云浮层同口径）。
    LaunchedEffect(visible, openAddToPlaylist) {
        if (visible && openAddToPlaylist) {
            page = ProviderSongActionPage.Playlists
            loadPlaylists()
        }
    }

    // 海报预览替换操作面板；取消/完成分享只收起预览，回到操作面板，
    // 不再连操作层一起关。
    shareData?.let { data ->
        MusicSharePreviewDialog(data) {
            shareData = null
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
        // 系统返回先回主页、主页才收起整层。必须注册在 sheet 的 Dialog
        // 窗口内，Activity 窗口的 BackHandler 收不到 Dialog 的返回。
        // scrim 点按/下滑仍直接收起整层。
        BackHandler {
            if (page == ProviderSongActionPage.Main) {
                onDismiss()
            } else {
                page = ProviderSongActionPage.Main
            }
        }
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
                                                downloadStore.isDownloaded(identity) -> stringResource(R.string.player_delete_download)
                                                downloadStore.isDownloading(identity) -> {
                                                    val p = downloadStore.downloadProgress["${identity.sourceId.value}:${identity.value}"]
                                                    when {
                                                        // -1f = unknown total; never a fake 0%.
                                                        p != null && p > 0f -> "下载中 ${(p * 100).toInt()}%"
                                                        else -> stringResource(R.string.player_downloading)
                                                    }
                                                }
                                                else -> stringResource(R.string.player_download_local)
                                            },
                                            symbol = if (downloadStore.isDownloaded(identity)) MeloXSymbol.Trash else MeloXSymbol.Download,
                                            onClick = {
                                                when {
                                                    // Downloading: progress/cancel, never a
                                                    // re-start with a fake "queued" message.
                                                    downloadStore.isDownloading(identity) -> {
                                                        // Reversible: cancel now, undo restarts.
                                                        downloadStore.cancel(identity)
                                                        actionStatus = null
                                                        MeloXUndoSnackbar.show(
                                                            "已取消下载「${actionTrack.title}」",
                                                        ) {
                                                            downloadStore.start(actionTrack)
                                                        }
                                                    }
                                                    downloadStore.isDownloaded(identity) ->
                                                        showDeleteDownloadConfirm = true
                                                    else -> {
                                                        actionError = null
                                                        downloadStore.start(actionTrack)
                                                        actionStatus = if (downloadStore.isDownloading(identity)) {
                                                            resources.getString(R.string.player_download_queued, identity.sourceId.displayName)
                                                        } else {
                                                            null
                                                        }
                                                        if (!downloadStore.isDownloading(identity) &&
                                                            !downloadStore.isDownloaded(identity)
                                                        ) {
                                                            actionError = downloadStore.errorFor(identity)
                                                                ?: "下载未能开始，请重试"
                                                        }
                                                    }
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
                                            scope.launch { loadPlaylists() }
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                // 下载中实时进度条（B站 / QQ 等三方音源，播哪个下哪个）。
                                // Unknown total (-1f) renders indeterminate.
                                val providerProgressNow = downloadStore.downloadProgress["${identity.sourceId.value}:${identity.value}"]
                                if (downloadStore.isDownloading(identity)) {
                                    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                                        Text(
                                            when {
                                                providerProgressNow != null && providerProgressNow > 0f ->
                                                    "下载中 ${(providerProgressNow * 100).toInt()}%"
                                                providerProgressNow != null && providerProgressNow < 0f ->
                                                    "下载中（总大小未知）"
                                                else -> "下载中…"
                                            },
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                            modifier = Modifier.padding(bottom = 4.dp),
                                        )
                                        if (providerProgressNow != null && providerProgressNow >= 0f) {
                                            LinearProgressIndicator(
                                                progress = { providerProgressNow.coerceIn(0f, 1f) },
                                                modifier = Modifier.fillMaxWidth().height(4.dp),
                                            )
                                        } else {
                                            LinearProgressIndicator(
                                                modifier = Modifier.fillMaxWidth().height(4.dp),
                                            )
                                        }
                                    }
                                }
                                // Download errors surface with a retry entry.
                                val downloadErrorNow = downloadStore.errorFor(identity)
                                if (downloadErrorNow != null && !downloadStore.isDownloading(identity)) {
                                    MeloXInlineMessageText(
                                        MeloXInlineMessage.error("下载失败：$downloadErrorNow"),
                                        fontSizeSp = 12,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                    ProviderActionItem("重试下载", MeloXSymbol.Refresh) {
                                        actionError = null
                                        downloadStore.retry(identity)
                                        actionStatus = if (downloadStore.isDownloading(identity)) {
                                            resources.getString(R.string.player_download_queued, identity.sourceId.displayName)
                                        } else {
                                            null
                                        }
                                    }
                                }
                                if (showDeleteDownloadConfirm) {
                                    MeloXGlassConfirmDialog(
                                        title = "删除这首歌的下载？",
                                        body = "${actionTrack.title}\n本地文件将一并删除，此操作不可撤销。",
                                        confirmLabel = "删除",
                                        destructive = true,
                                        onConfirm = {
                                            downloadStore.remove(identity)
                                            actionStatus = "已删除下载"
                                            showDeleteDownloadConfirm = false
                                        },
                                        onDismiss = { showDeleteDownloadConfirm = false },
                                    )
                                }
                                // ★ 平板双栏专属：⋯ 里补一条进「天际歌词」的通道（2026-10-07）。
                                //   放**第一条**（与 `MeloXSongActionsOverlay` 同位置）—— 它切的是
                                //   "整屏呈现方式"，与下面那一串歌曲操作不是一类。`onShowSkyline`
                                //   为 null（手机 / 竖屏）时整行不渲染，旧菜单逐像素不变。
                                onShowSkyline?.let { openSkyline ->
                                    ProviderActionItem(stringResource(R.string.player_skyline_lyrics), MeloXSymbol.Lyrics) {
                                        openSkyline()
                                        onDismiss()
                                    }
                                }
                                if (identity.sourceId.builtIn == MusicSource.Local) {
                                    ProviderActionItem(
                                        title = if (recognitionWorking) stringResource(R.string.player_recognizing) else stringResource(R.string.player_recognize),
                                        symbol = MeloXSymbol.Microphone,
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
                                                    resources.getString(R.string.player_matched, it.name, it.artists)
                                                } ?: resources.getString(R.string.player_no_match)
                                                onLocalMetadataChanged()
                                            }.onFailure {
                                                actionError = it.meloXUserMessage(resources.getString(R.string.player_recognize_failed))
                                            }
                                            recognitionWorking = false
                                        }
                                    }
                                }
                                // Favorite row always present. Modes:
                                //  - unified on: facade (local + NetEase mirror outbox)
                                //  - unified off + state capability: platform state/write
                                //  - unified off + write-only capability: honest
                                //    "状态未知" until our own write establishes state
                                //  - unified off + no capability / not logged in:
                                //    explicit local-favorites fallback (toggleable)
                                run {
                                    val useLocalFallback = !unifiedFavoritesEnabled &&
                                        (favoriteCapability == null || !providerLoggedIn)
                                    val localFavoriteState = if (useLocalFallback) {
                                        MeloXUnifiedFavorites.contains(context, actionTrack)
                                    } else {
                                        null
                                    }
                                    if (provider is com.lladlam.melox.core.plugin.PluginMusicProvider &&
                                        favoriteCapability != null
                                    ) {
                                        ProviderActionItem("音源收藏状态", MeloXSymbol.Heart) { nativeFavoriteOpen = true }
                                    }
                                    ProviderActionItem(
                                        title = when {
                                            favoriteWorking -> stringResource(R.string.player_updating_favorites)
                                            useLocalFallback && localFavoriteState == true ->
                                                "取消收藏（本地「我喜欢」）"
                                            useLocalFallback && favoriteCapability != null && !providerLoggedIn ->
                                                "收藏到本地「我喜欢」（未登录${identity.sourceId.displayName}）"
                                            useLocalFallback -> "收藏到本地「我喜欢」"
                                            favoriteKnownState == true -> stringResource(R.string.player_remove_favorite)
                                            favoriteKnownState == false -> stringResource(R.string.player_add_favorite)
                                            else -> "收藏到${identity.sourceId.displayName}（状态未知）"
                                        },
                                        symbol = MeloXSymbol.Heart,
                                        enabled = !favoriteWorking,
                                    ) {
                                        if (favoriteWorking) return@ProviderActionItem
                                        favoriteWorking = true
                                        actionStatus = null
                                        actionError = null
                                        scope.launch {
                                            try {
                                                when {
                                                    unifiedFavoritesEnabled || useLocalFallback -> {
                                                        // Desired state read fresh from the
                                                        // store; UI shows the write result.
                                                        val pendingBefore = MeloXUnifiedFavorites
                                                            .pendingMirrorEntries(context)
                                                            .map { it.songId to it.liked }.toSet()
                                                        val desired = !MeloXUnifiedFavorites
                                                            .contains(context, actionTrack)
                                                        val result = MeloXUnifiedFavorites.setFavorite(
                                                            context,
                                                            actionTrack,
                                                            desired,
                                                        )
                                                        favoriteKnownState = result
                                                        MeloXUnifiedFavorites.flushMirrorOutbox(context)
                                                        val mirrorPending = MeloXUnifiedFavorites
                                                            .pendingMirrorEntries(context)
                                                            .any { (it.songId to it.liked) !in pendingBefore }
                                                        actionStatus = when {
                                                            mirrorPending && result ->
                                                                "已收藏，同步到网易云待重试"
                                                            mirrorPending ->
                                                                "已取消收藏，同步到网易云待重试"
                                                            result ->
                                                                resources.getString(R.string.player_added_favorite, "Lyra「我喜欢」")
                                                            else ->
                                                                resources.getString(R.string.player_removed_favorite, "Lyra「我喜欢」")
                                                        }
                                                    }
                                                    else -> {
                                                        val capability = favoriteCapability
                                                            ?: error("当前音源不支持收藏")
                                                        // State capability: re-query so the
                                                        // desired state never comes from a
                                                        // stale snapshot. Write-only: unknown
                                                        // state first writes favorite=true
                                                        // (idempotent), after which our own
                                                        // write makes the state known and
                                                        // unfavorite becomes possible.
                                                        val current = if (capability is com.lladlam.melox.core.music.provider.FavoriteStateCapability) {
                                                            capability.isFavorite(actionTrack)
                                                        } else {
                                                            favoriteKnownState
                                                        }
                                                        val desired = current != true
                                                        capability.setFavorite(actionTrack, desired)
                                                        favoriteKnownState = desired
                                                        actionStatus = if (desired) {
                                                            resources.getString(R.string.player_added_favorite, identity.sourceId.displayName)
                                                        } else {
                                                            resources.getString(R.string.player_removed_favorite, identity.sourceId.displayName)
                                                        }
                                                    }
                                                }
                                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                                throw cancelled
                                            } catch (failure: Exception) {
                                                actionError = failure.message
                                                    ?: resources.getString(R.string.player_favorite_failed)
                                            } finally {
                                                favoriteWorking = false
                                            }
                                        }
                                    }
                                }
                                ProviderActionItem(stringResource(R.string.player_play_next), MeloXSymbol.Next) {
                                    PlaybackCommands.playNext(context, MeloXLegacyUiBridge.track(actionTrack))
                                    onDismiss()
                                }
                                ProviderActionItem(stringResource(R.string.player_add_to_queue), MeloXSymbol.Queue) {
                                    PlaybackCommands.addToQueue(context, MeloXLegacyUiBridge.track(actionTrack))
                                    onDismiss()
                                }
                                ProviderActionItem(stringResource(R.string.player_system_share), MeloXSymbol.Share) {
                                    shareData = MusicShareManager.dataFor(actionTrack)
                                }
                                onEditPlaylistTrack?.let { edit ->
                                    ProviderActionItem(stringResource(R.string.playlist_actions), MeloXSymbol.Ellipsis) { onDismiss(); edit() }
                                }
                                if (identity.sourceId.builtIn != MusicSource.Bilibili && !actionTrack.album?.name.isNullOrBlank() && onNavigateSearch != null) {
                                    ProviderActionItem(stringResource(R.string.player_go_album, actionTrack.album!!.name), MeloXSymbol.MusicNote) {
                                        val target = actionTrack.album.name
                                        MeloXSearchLaunchBus.post(target, MeloXSearchKind.Albums)
                                        onDismiss()
                                        onNavigateSearch(target, MeloXSearchKind.Albums)
                                    }
                                }
                                if (identity.sourceId.builtIn != MusicSource.Bilibili && actionTrack.artists.isNotEmpty() && onNavigateSearch != null) {
                                    ProviderActionItem(stringResource(R.string.player_go_artist, actionTrack.artistText), MeloXSymbol.Person) {
                                        val target = actionTrack.artists.first().name
                                        MeloXSearchLaunchBus.post(target, MeloXSearchKind.Artists)
                                        onDismiss()
                                        onNavigateSearch(target, MeloXSearchKind.Artists)
                                    }
                                }

                            }

                            ProviderSongActionPage.Sleep -> {
                                listOf(15, 30, 45, 60, 90).forEach { minutes ->
                                    ProviderActionItem(stringResource(R.string.player_sleep_minutes, minutes), MeloXSymbol.Clock) {
                                        state?.setSleepTimer(minutes)
                                        onDismiss()
                                    }
                                }
                                ProviderActionItem("播完本曲后暂停", MeloXSymbol.Clock) {
                                    state?.setSleepTimerEndOfTrack()
                                    onDismiss()
                                }
                                if (state != null && state.sleepTimerEndOfTrack) {
                                    ProviderActionItem("已设置：播完本曲后暂停", MeloXSymbol.Clock, enabled = false) {}
                                    ProviderActionItem(stringResource(R.string.player_cancel_sleep), MeloXSymbol.Xmark) {
                                        state.cancelSleepTimer()
                                        onDismiss()
                                    }
                                }
                                if (state != null && state.sleepTimerEndRealtimeMs > 0L) {
                                    val remainingMinutes = com.lladlam.melox.playback.MeloXSleepTimer
                                        .remainingMinutesCeil(state.sleepTimerEndRealtimeMs)
                                    ProviderActionItem(
                                        stringResource(R.string.player_sleep_remaining, remainingMinutes),
                                        MeloXSymbol.Clock,
                                        enabled = false,
                                    ) {}
                                    ProviderActionItem(
                                        stringResource(
                                            R.string.player_sleep_end_at,
                                            android.text.format.DateFormat.getTimeFormat(context)
                                                .format(java.util.Date(state.sleepTimerEndRealtimeMs)),
                                        ),
                                        MeloXSymbol.Clock,
                                        enabled = false,
                                    ) {}
                                    ProviderActionItem(stringResource(R.string.player_cancel_sleep), MeloXSymbol.Xmark) {
                                        state.cancelSleepTimer()
                                        onDismiss()
                                    }
                                }
                                ProviderActionItem(stringResource(R.string.player_back), MeloXSymbol.ChevronLeft) { page = ProviderSongActionPage.Main }
                            }

                            ProviderSongActionPage.Playlists -> {
                                ProviderActionItem(
                                    title = stringResource(R.string.player_new_playlist),
                                    symbol = MeloXSymbol.Plus,
                                    enabled = !playlistWriteWorking,
                                ) {
                                    createPlaylistLocally = true
                                    newPlaylistName = ""
                                    showCreatePlaylist = true
                                }
                                if (playlistSyncCapability != null && providerLoggedIn) {
                                    ProviderActionItem(
                                        title = "${stringResource(R.string.player_new_playlist)} · ${identity.sourceId.displayName}",
                                        symbol = MeloXSymbol.Plus,
                                        enabled = !playlistWriteWorking,
                                    ) {
                                        createPlaylistLocally = false
                                        newPlaylistName = ""
                                        showCreatePlaylist = true
                                    }
                                }
                                if (playlistsFailed && !playlistsLoading) {
                                    ProviderActionItem("歌单加载失败，点击重试", MeloXSymbol.Refresh) {
                                        scope.launch { loadPlaylists() }
                                    }
                                }
                                if (playlistWriteCapability != null && !providerLoggedIn) {
                                    Text(
                                        "未登录${identity.sourceId.displayName}，仅显示本地歌单；登录后可添加至${identity.sourceId.displayName}歌单",
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f),
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    )
                                } else if (playlistWriteCapability == null &&
                                    identity.sourceId.builtIn != MusicSource.Local
                                ) {
                                    Text(
                                        "${identity.sourceId.displayName}不支持在线歌单写入，仅显示本地歌单",
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f),
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    )
                                }
                                if (playlistsLoading) {
                                    ProviderActionItem(stringResource(R.string.player_loading_writable), MeloXSymbol.Ellipsis, enabled = false) {}
                                } else {
                                    // 歌单列表自带限高滚动区，「返回」始终在屏内。
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .heightIn(
                                                max = with(LocalConfiguration.current) {
                                                    screenHeightDp.dp * 0.48f
                                                },
                                            )
                                            .verticalScroll(rememberScrollState()),
                                    ) {
                                    if (localPlaylists.isNotEmpty()) {
                                        PageHeading(stringResource(R.string.player_local_playlists))
                                        localPlaylists.forEach { playlist ->
                                            val alreadyIn = playlist.id.value in localPlaylistContains ||
                                                "local:${playlist.id.value}" in addedPlaylistKeys
                                            ProviderActionItem(
                                                title = if (alreadyIn) "${playlist.title} · 已在歌单中" else playlist.title,
                                                symbol = if (alreadyIn) MeloXSymbol.Check else MeloXSymbol.List,
                                                enabled = !playlistWriteWorking,
                                            ) {
                                                if (alreadyIn) {
                                                    actionStatus = "已在歌单「${playlist.title}」中"
                                                    return@ProviderActionItem
                                                }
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
                                                        addedPlaylistKeys = addedPlaylistKeys + "local:${playlist.id.value}"
                                                        actionStatus = resources.getString(R.string.player_added_to_playlist, playlist.title)
                                                        page = ProviderSongActionPage.Main
                                                    }.onFailure { failure ->
                                                        actionError = failure.meloXUserMessage(resources.getString(R.string.player_add_playlist_failed))
                                                    }
                                                    playlistWriteWorking = false
                                                }
                                            }
                                        }
                                    }
                                    if (writablePlaylists.isNotEmpty()) {
                                        PageHeading(identity.sourceId.displayName)
                                        writablePlaylists.forEach { playlist ->
                                            val alreadyIn = "provider:${playlist.id.sourceId.value}:${playlist.id.value}" in addedPlaylistKeys
                                            ProviderActionItem(
                                                title = if (alreadyIn) "${playlist.title} · 已在歌单中" else playlist.title,
                                                symbol = if (alreadyIn) MeloXSymbol.Check else MeloXSymbol.List,
                                                enabled = !playlistWriteWorking,
                                            ) {
                                                if (alreadyIn) {
                                                    actionStatus = "已在歌单「${playlist.title}」中"
                                                    return@ProviderActionItem
                                                }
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
                                                        addedPlaylistKeys = addedPlaylistKeys +
                                                            "provider:${playlist.id.sourceId.value}:${playlist.id.value}"
                                                        actionStatus = resources.getString(R.string.player_added_to_playlist, playlist.title)
                                                        page = ProviderSongActionPage.Main
                                                    }.onFailure { failure ->
                                                        // Duplicate/rejected adds surface;
                                                        // never fake success.
                                                        actionError = failure.meloXUserMessage(resources.getString(R.string.player_add_playlist_failed))
                                                    }
                                                    playlistWriteWorking = false
                                                }
                                            }
                                        }
                                    }
                                    }
                                    if (localPlaylists.isEmpty() && writablePlaylists.isEmpty() && !playlistsFailed) {
                                        ProviderActionItem(stringResource(R.string.player_no_writable), MeloXSymbol.Unknown, enabled = false) {}
                                    }
                                }
                                ProviderActionItem(stringResource(R.string.player_back), MeloXSymbol.ChevronLeft) { page = ProviderSongActionPage.Main }
                            }
                        }
                        if (target == ProviderSongActionPage.Main) {
                            val persistedOffset = bilibiliOffsetState.value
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
                                        LyricOffsetStore.write(context, identity, quantized.toInt())
                                    },
                                    valueRange = -30_000f..30_000f,
                                    stepSize = 100f,
                                    visibilityThreshold = 1f,
                                    contentDescription = stringResource(R.string.player_lyric_offset),
                                )
                            }
                            // 歌词对齐换源可撤销：恢复原投稿作为播放/下载音源。
                            val bilibiliProvider = provider as? com.lladlam.melox.core.provider.bilibili.BilibiliProvider
                            var hasAlignment by remember(identity, visible) {
                                mutableStateOf(bilibiliProvider?.hasLyricAlignment(actionTrack) == true)
                            }
                            if (hasAlignment && bilibiliProvider != null) {
                                ProviderActionItem("恢复原视频音源（撤销歌词对齐换源）", MeloXSymbol.ChevronLeft) {
                                    if (bilibiliProvider.revertLyricAlignment(actionTrack)) {
                                        hasAlignment = false
                                        actionStatus = "已恢复原视频音源"
                                    }
                                }
                            }
                        }
                        ProviderActionStatus(actionStatus, actionError)
                        if (showCreatePlaylist) {
                            MeloXGlassConfirmDialog(
                                title = stringResource(R.string.player_new_playlist),
                                confirmLabel = stringResource(R.string.player_create_and_add),
                                busy = playlistWriteWorking,
                                busyLabel = "创建中…",
                                // Failure stays inline in the dialog; writing
                                // it to the sheet layer would hide it.
                                error = actionError,
                                onConfirm = {
                                    if (playlistWriteWorking) return@MeloXGlassConfirmDialog
                                    val name = newPlaylistName.trim().ifBlank {
                                        resources.getString(R.string.player_new_playlist)
                                    }
                                    playlistWriteWorking = true
                                    actionError = null
                                    actionStatus = null
                                    scope.launch {
                                        var createdTitle: String? = null
                                        runCatching {
                                            withContext(Dispatchers.IO) {
                                                if (createPlaylistLocally) {
                                                    val local = localPlaylistProvider
                                                        ?: error("本地歌单不可用")
                                                    val created = local.createPlaylist(name)
                                                    createdTitle = created.title
                                                    local.addTrackToPlaylist(actionTrack, created)
                                                    created
                                                } else {
                                                    val sync = playlistSyncCapability
                                                        ?: error("当前音源不支持创建歌单")
                                                    val write = playlistWriteCapability
                                                        ?: error("当前音源不支持添加歌曲到歌单")
                                                    val created = sync.createPlaylist(name)
                                                    createdTitle = created.title
                                                    write.addTrackToPlaylist(actionTrack, created)
                                                    created
                                                }
                                            }
                                        }.onSuccess { created ->
                                            showCreatePlaylist = false
                                            actionStatus = resources.getString(
                                                R.string.player_added_to_playlist, created.title,
                                            )
                                            page = ProviderSongActionPage.Main
                                        }.onFailure { failure ->
                                            actionError = if (createdTitle != null) {
                                                "歌单「$createdTitle」已创建，但添加歌曲失败：" +
                                                    failure.meloXUserMessage("请重试")
                                            } else {
                                                failure.meloXUserMessage(resources.getString(
                                                    R.string.player_playlist_create_failed,
                                                ))
                                            }
                                            if (createdTitle != null) {
                                                showCreatePlaylist = false
                                                loadPlaylists()
                                            }
                                        }
                                        playlistWriteWorking = false
                                    }
                                },
                                onDismiss = {
                                    if (!playlistWriteWorking) showCreatePlaylist = false
                                },
                                extraContent = {
                                    MeloXGlassTextField(
                                        value = newPlaylistName,
                                        onValueChange = {
                                            newPlaylistName = it
                                            actionError = null
                                        },
                                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                                        placeholder = {
                                            Text(stringResource(R.string.player_playlist_name))
                                        },
                                    )
                                },
                            )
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
        MeloXInlineMessageText(
            MeloXInlineMessage.success(message), fontSizeSp = 12,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
        )
    }
    error?.let { message ->
        MeloXInlineMessageText(
            MeloXInlineMessage.error(message), fontSizeSp = 12,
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
    symbol: MeloXSymbol,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val foreground = MaterialTheme.colorScheme.onSurface
    MeloXIosListRow(
        title = title,
        leading = {
            MeloXSymbolIcon(
                symbol = symbol,
                color = foreground.copy(alpha = if (enabled) .82f else .31f),
                modifier = Modifier.size(22.dp),
                iconSize = 21.sp,
            )
        },
        onClick = if (enabled) onClick else null,
        showTopSeparator = true,
    )
}

