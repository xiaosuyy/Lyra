package com.lladlam.melox.ui.player

import com.lladlam.melox.ui.meloXUserMessage

import com.lladlam.melox.ui.glass.MeloXAsyncImage

import androidx.lifecycle.compose.collectAsStateWithLifecycle

import androidx.compose.runtime.saveable.rememberSaveable
import com.lladlam.melox.ui.state.rememberRetainedPageState

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lladlam.melox.R
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.audio.MusicQualityPreferences
import com.lladlam.melox.core.download.MeloXDownloadPlaylistRef
import com.lladlam.melox.core.download.MeloXDownloadStore
import com.lladlam.melox.core.library.NeteaseLibraryClient
import com.lladlam.melox.core.library.NeteasePlaylistSummary
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.provider.MeloXMusicProviders
import com.lladlam.melox.core.music.provider.loadAllMusicPages
import com.lladlam.melox.core.provider.local.LocalProvider
import com.lladlam.melox.core.music.provider.MeloXUnifiedFavorites
import com.lladlam.melox.core.network.MeloXCommentRepliesPage
import com.lladlam.melox.core.network.MeloXListenTogetherRoom
import com.lladlam.melox.core.network.MeloXMusicComment
import com.lladlam.melox.core.network.MeloXSearchKind
import com.lladlam.melox.core.network.MeloXUserPlayRecord
import com.lladlam.melox.core.network.MeloXUserPlayRecordPeriod
import com.lladlam.melox.ui.song.MeloXSongDetailActivity
import com.lladlam.melox.ui.song.MeloXSongWikiActivity
import com.lladlam.melox.core.network.MeloXWikiSection
import com.lladlam.melox.core.network.NeteaseMusicOperationsClient
import com.lladlam.melox.core.network.NeteaseSearchClient
import com.lladlam.melox.core.network.NeteaseSocialExtrasClient
import com.lladlam.melox.playback.MeloXListenTogetherCoordinator
import com.lladlam.melox.playback.PlaybackCommands
import com.lladlam.melox.ui.glass.MeloXBrandRed
import com.lladlam.melox.ui.glass.MeloXGlassConfirmDialog
import com.lladlam.melox.ui.glass.MeloXInlineMessage
import com.lladlam.melox.ui.glass.MeloXInlineMessageText
import com.lladlam.melox.ui.glass.MeloXToast
import com.lladlam.melox.ui.glass.MeloXUndoSnackbar
import com.lladlam.melox.ui.glass.MeloXGlassSheet
import com.lladlam.melox.ui.glass.MeloXIosListRow
import com.lladlam.melox.ui.glass.MeloXSymbol
import com.lladlam.melox.ui.glass.MeloXSymbolIcon
import com.lladlam.melox.ui.glass.MeloXQuickActionTile
import com.lladlam.melox.ui.animation.meloXPanelEnter
import com.lladlam.melox.ui.animation.meloXPanelExit
import com.lladlam.melox.ui.sharing.MusicShareData
import com.lladlam.melox.ui.sharing.MusicShareManager
import com.lladlam.melox.ui.sharing.MusicSharePreviewDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class SongActionPage {
    Main,
    Sleep,
    AddToPlaylist,
    CreatePlaylist,
    Comments,
    CommentReplies,
    ShareContacts,
    ListeningRank,
    Wiki,
    ListenTogether,
}

private data class MeloXMoreAction(
    val title: String,
    val symbol: MeloXSymbol,
    val onClick: () -> Unit,
)

@Composable
fun MeloXSongActionsOverlay(
    song: SearchSong,
    queue: List<SearchSong>,
    visible: Boolean,
    onDismiss: () -> Unit,
    playbackState: MeloXPlaybackUiState? = null,
    onNavigateSearch: ((String, MeloXSearchKind) -> Unit)? = null,
    sourcePlaylist: MeloXDownloadPlaylistRef? = null,
    sourceOwnedPlaylistId: Long? = null,
    onSourcePlaylistChanged: (() -> Unit)? = null,
    // ★ 「天际歌词」入口（2026-10-07）。只有平板双栏传得进来，见
    //   [MeloXNowPlayingActionsSheet] 同名声明的注释；为 null 时本行不渲染。
    onShowSkyline: (() -> Unit)? = null,
    onEditPlaylistTrack: (() -> Unit)? = null,
    onCollapsePlayer: (() -> Unit)? = null,
    // ★ 列表左滑菜单点「添加到歌单」时置 true，打开后直接停在本地面板的「加入歌单」页。
    openAddToPlaylist: Boolean = false,
) {
    // Route by SOURCE, not by providerTrack presence: the same NetEase song
    // must get one menu and one download store no matter which entry built
    // the SearchSong. A NetEase providerTrack carries the numeric song id in
    // track.id.value while song.id is a legacy hash — normalize to the real
    // id and fall through to the full NetEase menu below.
    val providerTrack = song.providerTrack
    val neteaseNumericId = providerTrack
        ?.takeIf { it.id.sourceId.builtIn == MusicSource.Netease }
        ?.id?.value?.toLongOrNull()?.takeIf { it > 0L }
    if (providerTrack != null && neteaseNumericId == null) {
        MeloXProviderSongActionsOverlay(
            state = playbackState,
            identity = providerTrack.id,
            track = providerTrack,
            visible = visible,
            onDismiss = onDismiss,
            onNavigateSearch = onNavigateSearch,
            onShowSkyline = onShowSkyline,
            onEditPlaylistTrack = onEditPlaylistTrack,
            // 左滑「添加到歌单」直达加歌单页：provider 分支此前丢掉这个参数，
            // 点下去只开主菜单，用户还要再点一次「加入歌单」。
            openAddToPlaylist = openAddToPlaylist,
        )
        return
    }
    @Suppress("NAME_SHADOWING")
    val song = if (neteaseNumericId != null && song.id != neteaseNumericId) {
        song.copy(id = neteaseNumericId)
    } else {
        song
    }
    // Favorite writes use the provider track when present (richer metadata,
    // same identity); otherwise synthesize the NetEase track.
    val favoriteTrack = providerTrack ?: MeloXUnifiedFavorites.fromNetease(song)
    val context = LocalContext.current
    val resources = LocalResources.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val cookieProvider = remember(app) { { NeteaseSessionStore.readCookie(app) } }
    val library = remember(app) { NeteaseLibraryClient(cookieProvider = cookieProvider) }
    val ops = remember(app) { NeteaseMusicOperationsClient(cookieProvider = cookieProvider) }
    val social = remember(app) { NeteaseSocialExtrasClient(cookieProvider = cookieProvider) }
    val account = remember(app) { NeteaseSearchClient(cookieProvider = cookieProvider) }
    val downloads = remember(app) { MeloXDownloadStore.get(app) }
    val localProvider = remember(app) {
        MeloXMusicProviders.create(app)[MusicSource.Local] as? LocalProvider
    }

    var page by rememberSaveable(song.id, visible) { mutableStateOf(SongActionPage.Main) }
    var busy by remember(song.id, visible) { mutableStateOf(false) }
    var message by remember(song.id, visible) { mutableStateOf<String?>(null) }
    // Success/info line, rendered neutrally (message above is the error line).
    var notice by remember(song.id, visible) { mutableStateOf<String?>(null) }
    var liked by remember(song.id, visible) { mutableStateOf<Boolean?>(null) }
    var favoriteBusy by remember(song.id, visible) { mutableStateOf(false) }
    var neteaseAccountId by remember(song.id, visible) { mutableStateOf<Long?>(null) }
    var writablePlaylists by remember(song.id, visible) { mutableStateOf<List<MusicPlaylistSummary>>(emptyList()) }
    var neteasePlaylists by remember(song.id, visible) { mutableStateOf<List<NeteasePlaylistSummary>>(emptyList()) }
    var localPlaylistContains by remember(song.id, visible) { mutableStateOf<Set<String>>(emptySet()) }
    var addedPlaylistKeys by remember(song.id, visible) { mutableStateOf<Set<String>>(emptySet()) }
    var playlistsFailed by remember(song.id, visible) { mutableStateOf(false) }
    var createOnNetease by rememberSaveable(song.id, visible) { mutableStateOf(false) }
    var showDeleteDownloadConfirm by remember(song.id, visible) { mutableStateOf(false) }
    var showNotInterestedConfirm by remember(song.id, visible) { mutableStateOf(false) }
    var newPlaylistName by rememberSaveable(song.id, visible) { mutableStateOf("") }
    var newPlaylistPrivate by rememberSaveable(song.id, visible) { mutableStateOf(false) }
    var hotComments by rememberRetainedPageState(song.id, visible) { mutableStateOf<List<MeloXMusicComment>>(emptyList()) }
    var comments by rememberRetainedPageState(song.id, visible) { mutableStateOf<List<MeloXMusicComment>>(emptyList()) }
    var commentsPage by rememberRetainedPageState(song.id, visible) { mutableStateOf<com.lladlam.melox.core.network.MeloXCommentsPage?>(null) }
    var selectedComment by rememberRetainedPageState(song.id, visible) { mutableStateOf<MeloXMusicComment?>(null) }
    var repliesPage by rememberRetainedPageState(song.id, visible) { mutableStateOf<MeloXCommentRepliesPage?>(null) }
    var shareContacts by remember(song.id, visible) { mutableStateOf<List<com.lladlam.melox.core.network.MeloXMessageContact>>(emptyList()) }
    var playRecordPeriod by rememberSaveable(song.id, visible) { mutableStateOf(MeloXUserPlayRecordPeriod.Week) }
    var playRecords by rememberRetainedPageState(song.id, visible) { mutableStateOf<List<MeloXUserPlayRecord>>(emptyList()) }
    var wiki by rememberRetainedPageState(song.id, visible) { mutableStateOf<List<MeloXWikiSection>>(emptyList()) }
    val togetherState by MeloXListenTogetherCoordinator.state(app).collectAsStateWithLifecycle()
    val listenRoom = togetherState.room
    var invitationText by remember(visible) { mutableStateOf("") }
    var shareData by remember(song.id, visible) { mutableStateOf<MusicShareData?>(null) }

    val unifiedFavoritesEnabled = MeloXUnifiedFavorites.enabled(app)
    val unifiedFavoritesRevision = MeloXUnifiedFavorites.revision
    LaunchedEffect(visible, song.id, unifiedFavoritesRevision) {
        if (!visible) return@LaunchedEffect
        if (unifiedFavoritesEnabled) {
            // 喜欢状态以本地「我喜欢」为准（不依赖任何音源账号）。
            liked = MeloXUnifiedFavorites.contains(app, favoriteTrack)
        } else if (NeteaseSessionStore.containsMusicU(NeteaseSessionStore.readCookie(app))) {
            // Unified favorites off: the row writes NetEase directly, so the
            // initial state must come from NetEase, not the local store.
            runCatching {
                val profile = account.accountProfile()
                neteaseAccountId = profile.userId
                withContext(Dispatchers.IO) { library.likedSongIdsBlocking(profile.userId) }
                    .contains(song.id)
            }.onSuccess { liked = it }
                .onFailure { liked = null }
        } else {
            liked = null
        }
        // Resolve the acting account once so mirror entries bind to it.
        if (neteaseAccountId == null &&
            NeteaseSessionStore.containsMusicU(NeteaseSessionStore.readCookie(app))
        ) {
            runCatching { account.accountProfile().userId }
                .onSuccess { neteaseAccountId = it }
        }
    }
    // Download failures must surface here, not vanish into the store.
    LaunchedEffect(visible, downloads.errorMessage) {
        if (visible) downloads.errorMessage?.let { message = it }
    }
    LaunchedEffect(visible, playbackState != null) { if (!visible) return@LaunchedEffect; if (playbackState != null) MeloXListenTogetherCoordinator.ensureStarted(app) }

    suspend fun loadOwnedPlaylists() {
        busy = true
        message = null
        playlistsFailed = false
        // Local playlists, with already-in-playlist state resolved up front so
        // a duplicate add is never reported as a fresh success.
        runCatching {
            val provider = localProvider
            if (provider != null) {
                withContext(Dispatchers.IO) {
                    val playlists = loadAllMusicPages(key = { it.id }) { page ->
                        provider.writablePlaylists(page = page, pageSize = 50)
                    }
                    val contains = playlists.filter { playlist ->
                        runCatching {
                            provider.playlistDetail(playlist, page = 1, pageSize = 1_000)
                                .tracks.any { it.id == favoriteTrack.id }
                        }.getOrDefault(false)
                    }.map { it.id.value }.toSet()
                    playlists to contains
                }
            } else {
                emptyList<MusicPlaylistSummary>() to emptySet()
            }
        }.onSuccess { (playlists, contains) ->
            writablePlaylists = playlists
            localPlaylistContains = contains
        }.onFailure {
            playlistsFailed = true
            message = it.meloXUserMessage(resources.getString(R.string.player_playlists_failed))
        }
        // NetEase online playlists the user owns (writable). Subscribed
        // playlists and the liked-songs playlist are not add targets.
        if (NeteaseSessionStore.containsMusicU(NeteaseSessionStore.readCookie(app))) {
            runCatching {
                val profile = account.accountProfile()
                neteaseAccountId = profile.userId
                withContext(Dispatchers.IO) { library.userPlaylistsBlocking(profile.userId) }
                    .filter { it.creatorUserId == profile.userId && it.specialType != 5 }
            }.onSuccess { neteasePlaylists = it }
                .onFailure {
                    neteasePlaylists = emptyList()
                    playlistsFailed = true
                    message = it.meloXUserMessage(resources.getString(R.string.player_playlists_failed))
                }
        } else {
            neteasePlaylists = emptyList()
        }
        busy = false
    }

    // 列表左滑菜单「添加到歌单」直接落到加歌单页。
    LaunchedEffect(visible, openAddToPlaylist) {
        if (visible && openAddToPlaylist) {
            page = SongActionPage.AddToPlaylist
            loadOwnedPlaylists()
        }
    }

    suspend fun loadComments(append: Boolean = false) { busy = true; message = null; val current = commentsPage; val offset = if (append) current?.nextOffset ?: comments.size else 0; val before = if (append) current?.beforeTime ?: 0L else 0L; runCatching { social.songComments(song.id, offset, before) }.onSuccess { loaded -> if (append) comments = (comments + loaded.comments).distinctBy(MeloXMusicComment::id) else { hotComments = loaded.hotComments; comments = loaded.comments }; commentsPage = loaded.copy(comments = comments, nextOffset = comments.size) }.onFailure { message = it.meloXUserMessage(resources.getString(R.string.player_comments_failed)) }; busy = false }
    suspend fun loadShareContacts() { busy = true; message = null; runCatching { val profile = account.accountProfile(); ops.messageContacts(profile.userId) }.onSuccess { shareContacts = it }.onFailure { message = it.meloXUserMessage(resources.getString(R.string.player_contacts_failed)) }; busy = false }

    suspend fun loadReplies(parent: MeloXMusicComment, append: Boolean) {
        busy = true
        message = null
        val current = repliesPage
        val requestTime = if (append) current?.nextTime ?: -1L else -1L
        runCatching { social.songCommentReplies(song.id, parent.id, requestTime) }
            .onSuccess { loaded ->
                repliesPage = if (!append || current == null) {
                    loaded
                } else {
                    loaded.copy(
                        ownerComment = loaded.ownerComment ?: current.ownerComment,
                        replies = (current.replies + loaded.replies).distinctBy(MeloXMusicComment::id),
                        totalCount = maxOf(current.totalCount, loaded.totalCount),
                    )
                }
            }
            .onFailure { message = it.meloXUserMessage(resources.getString(R.string.player_replies_failed)) }
        busy = false
    }

    suspend fun loadPlayRecords(period: MeloXUserPlayRecordPeriod) {
        busy = true
        message = null
        playRecordPeriod = period
        runCatching {
            val profile = account.accountProfile()
            social.userPlayRecords(profile.userId, period)
        }.onSuccess { playRecords = it }
            .onFailure { message = it.meloXUserMessage(resources.getString(R.string.player_rank_failed)) }
        busy = false
    }

    suspend fun loadWiki() {
        busy = true
        message = null
        runCatching { ops.songWiki(song.id) }
            .onSuccess { wiki = it }
            .onFailure { message = it.meloXUserMessage(resources.getString(R.string.player_wiki_failed)) }
        busy = false
    }

    // 海报预览替换操作面板；取消/完成分享只收起预览，回到操作面板
    // （page 状态未动，停在进预览前那一页），不再连操作层一起关。
    shareData?.let { data ->
        MusicSharePreviewDialog(data) {
            shareData = null
        }
    }

    // iOS-style floating action sheet on the shared glass layer. The panel
    // keeps the previous draggable-sheet silhouette (grabber + bottom dock)
    // but now samples the player behind it instead of an opaque surface.
    MeloXGlassSheet(
        visible = visible && shareData == null,
        onDismiss = onDismiss,
        modifier = Modifier.heightIn(
            max = with(LocalConfiguration.current) { screenHeightDp.dp * 0.86f },
        ),
    ) {
        // 系统返回先回子页上一级、主页才收起整层。必须注册在 sheet 的
        // Dialog 窗口内：注册在 Activity 窗口时返回先被 Dialog 的
        // onDismissRequest 消费，子页会被整层关闭。scrim 点按/下滑仍
        // 直接收起整层（与返回分工不同，是有意为之）。
        BackHandler {
            page = when (page) {
                SongActionPage.CommentReplies -> SongActionPage.Comments
                SongActionPage.CreatePlaylist -> SongActionPage.AddToPlaylist
                SongActionPage.Main -> {
                    onDismiss()
                    SongActionPage.Main
                }
                else -> SongActionPage.Main
            }
        }
        AnimatedContent(
                    targetState = page,
                    transitionSpec = {
                        meloXPanelEnter() togetherWith meloXPanelExit()
                    },
            modifier = Modifier.fillMaxWidth(),
            label = "song-action-page",
        ) { target ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp, vertical = 18.dp),
                    ) {
                        // 「歌曲操作 + 歌名」页头已删除：更多面板直接给选项（歌名在播放页已经可见）。
                        // 二三级页只保留页名，作为返回层级内的标题。
                        if (target != SongActionPage.Main) {
                            PageHeading(
                                when (target) {
                                    SongActionPage.Sleep -> stringResource(R.string.player_sleep_timer)
                                    SongActionPage.AddToPlaylist -> stringResource(R.string.player_add_to_playlist)
                                    SongActionPage.CreatePlaylist -> stringResource(R.string.player_create_playlist)
                                    SongActionPage.Comments -> stringResource(R.string.player_comments)
                                    SongActionPage.CommentReplies -> stringResource(R.string.player_comment_replies)
                                    SongActionPage.ShareContacts -> stringResource(R.string.player_share_netease_friends)
                                    SongActionPage.ListeningRank -> stringResource(R.string.player_listening_rank)
                                    SongActionPage.Wiki -> stringResource(R.string.player_wiki)
                                    SongActionPage.ListenTogether -> stringResource(R.string.player_listen_together)
                                    SongActionPage.Main -> ""
                                },
                            )
                        }
                        message?.let {
                            MeloXInlineMessageText(
                                MeloXInlineMessage.error(it), fontSizeSp = 12,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                        }
                        notice?.let {
                            MeloXInlineMessageText(
                                MeloXInlineMessage.success(it), fontSizeSp = 12,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                        }

                        when (target) {
                            SongActionPage.Main -> {
                                // Lyra 风格顶部快捷操作（定时/下载/加入歌单），对齐 MoreOptionsMainContent。
                                Row(
                                    Modifier.fillMaxWidth().padding(bottom = 14.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    MeloXQuickActionTile(
                                        label = stringResource(R.string.player_sleep_timer),
                                        symbol = MeloXSymbol.Moon,
                                        onClick = { page = SongActionPage.Sleep },
                                        modifier = Modifier.weight(1f),
                                    )
                                    MeloXQuickActionTile(
                                        label = when {
                                            downloads.activeDownloads[song.id]?.queued == true -> "排队中"
                                            downloads.activeDownloads[song.id] != null -> {
                                                val fraction = downloads.activeDownloads[song.id]?.fractionCompleted
                                                if (fraction != null) "下载中 ${(fraction * 100).toInt()}%" else stringResource(R.string.player_downloading)
                                            }
                                            downloads.downloads.any { it.song.id == song.id } -> stringResource(R.string.player_delete_download)
                                            downloads.pausedDownloads[song.id] != null -> "继续下载"
                                            else -> stringResource(R.string.player_download_song)
                                        },
                                        symbol = if (downloads.downloads.any { it.song.id == song.id }) MeloXSymbol.Trash else MeloXSymbol.Download,
                                        onClick = {
                                            when {
                                                // Downloading: show progress/cancel, never
                                                // re-start with a fake "queued" toast.
                                                downloads.activeDownloads[song.id] != null -> {
                                                    // Reversible: cancel now (same as
                                                    // the downloads list), undo restarts.
                                                    val quality = downloads
                                                        .activeDownloads[song.id]?.quality
                                                        ?: com.lladlam.melox.core.download
                                                            .DownloadQualityPreferences.read(app)
                                                    downloads.cancel(song.id)
                                                    notice = null
                                                    MeloXUndoSnackbar.show(
                                                        "已取消下载「${song.name}」",
                                                    ) {
                                                        downloads.start(song, quality, sourcePlaylist)
                                                    }
                                                }
                                                downloads.downloads.any { it.song.id == song.id } ->
                                                    showDeleteDownloadConfirm = true
                                                else -> {
                                                    downloads.start(song, com.lladlam.melox.core.download.DownloadQualityPreferences.read(app), sourcePlaylist)
                                                    notice = if (downloads.activeDownloads[song.id] != null) {
                                                        "已加入下载队列"
                                                    } else {
                                                        null
                                                    }
                                                    if (downloads.activeDownloads[song.id] == null &&
                                                        !downloads.downloads.any { it.song.id == song.id }
                                                    ) {
                                                        message = downloads.errorMessage ?: "下载未能开始，请重试"
                                                    }
                                                }
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                    MeloXQuickActionTile(
                                        label = stringResource(R.string.player_add_to_playlist),
                                        symbol = MeloXSymbol.AddToPlaylist,
                                        onClick = {
                                            page = SongActionPage.AddToPlaylist
                                            scope.launch { loadOwnedPlaylists() }
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                // 下载中实时进度条（对齐 Lyra DownloadProgressContent）。
                                // Queued and unknown-total states are indeterminate,
                                // never a fake "下载中 0%".
                                val activeDownloadNow = downloads.activeDownloads[song.id]
                                if (activeDownloadNow != null) {
                                    val fractionNow = activeDownloadNow.fractionCompleted
                                    Column(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
                                        Text(
                                            when {
                                                activeDownloadNow.queued -> "排队中"
                                                fractionNow != null -> "下载中 ${(fractionNow * 100).toInt()}%"
                                                else -> "下载中（总大小未知）"
                                            },
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                            modifier = Modifier.padding(bottom = 4.dp),
                                        )
                                        if (!activeDownloadNow.queued && fractionNow != null) {
                                            LinearProgressIndicator(
                                                progress = { fractionNow },
                                                modifier = Modifier.fillMaxWidth().height(4.dp),
                                            )
                                        } else {
                                            LinearProgressIndicator(
                                                modifier = Modifier.fillMaxWidth().height(4.dp),
                                            )
                                        }
                                    }
                                }
                                if (showDeleteDownloadConfirm) {
                                    MeloXGlassConfirmDialog(
                                        title = "删除这首歌的下载？",
                                        body = "${song.name}\n本地文件将一并删除，此操作不可撤销。",
                                        confirmLabel = "删除",
                                        destructive = true,
                                        onConfirm = {
                                            downloads.remove(song.id)
                                            notice = "已删除下载"
                                            showDeleteDownloadConfirm = false
                                        },
                                        onDismiss = { showDeleteDownloadConfirm = false },
                                    )
                                }
                                if (showNotInterestedConfirm) {
                                    // markSongNotInterested is write-only on
                                    // NetEase (no un-mark API), so this keeps
                                    // a confirm instead of an undo snackbar.
                                    MeloXGlassConfirmDialog(
                                        title = "不感兴趣",
                                        body = "将《${song.name}》标记为不感兴趣？网易云推荐会避开它，此操作无法撤销。",
                                        confirmLabel = "不感兴趣",
                                        destructive = true,
                                        busy = busy,
                                        onConfirm = {
                                            busy = true
                                            scope.launch {
                                                runCatching { ops.markSongNotInterested(song.id) }
                                                    .onSuccess {
                                                        notice = resources.getString(
                                                            R.string.player_not_interested_done,
                                                        )
                                                        showNotInterestedConfirm = false
                                                    }
                                                    .onFailure {
                                                        message = it.meloXUserMessage(
                                                            resources.getString(
                                                                R.string.player_not_interested_failed,
                                                            ),
                                                        )
                                                        showNotInterestedConfirm = false
                                                    }
                                                busy = false
                                            }
                                        },
                                        onDismiss = {
                                            if (!busy) showNotInterestedConfirm = false
                                        },
                                    )
                                }
                                Text(stringResource(R.string.player_more_actions), Modifier.padding(bottom = 10.dp), fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                // ★ 平板双栏专属：⋯ 里补一条进「天际歌词」的通道（2026-10-07）。
                                //   放**第一条** —— 它切的是"整屏呈现方式"，与下面那一串歌曲操作不是
                                //   一类，混在中间会找不到。`onShowSkyline == null`（手机 / 竖屏）时
                                //   `listOfNotNull` 直接滤掉 ⇒ 那两端的菜单逐像素不变。
                                val actions = listOfNotNull(
                                    onShowSkyline?.let { openSkyline ->
                                        MeloXMoreAction(stringResource(R.string.player_skyline_lyrics), MeloXSymbol.Lyrics) {
                                            openSkyline()
                                            onDismiss()
                                        }
                                    },
                                    MeloXMoreAction(stringResource(R.string.player_play_next), MeloXSymbol.Next) {
                                        // 播放页内（playbackState != null）此前只关面板、不入队，
                                        // 是死点击；与下方「加入队列」同口径走 addCurrentToQueue
                                        // （手动队列块 FIFO 插入，playNext/addToQueue 本就是同一实现）。
                                        if (playbackState != null) playbackState.addCurrentToQueue(playNext = true)
                                        else PlaybackCommands.playNext(context, song)
                                        onDismiss()
                                    },
                                    MeloXMoreAction(stringResource(R.string.player_add_to_queue), MeloXSymbol.AddToPlaylist) {
                                        if (playbackState != null) playbackState.addCurrentToQueue() else PlaybackCommands.addToQueue(context, song)
                                        onDismiss()
                                    },
                                    MeloXMoreAction(
                                        when {
                                            favoriteBusy -> "更新收藏中…"
                                            liked == true -> stringResource(R.string.player_unlike)
                                            liked == false -> stringResource(R.string.player_like)
                                            else -> "喜欢（状态未知）"
                                        },
                                        MeloXSymbol.Heart,
                                    ) {
                                        if (favoriteBusy) return@MeloXMoreAction
                                        favoriteBusy = true
                                        message = null
                                        notice = null
                                        scope.launch {
                                            try {
                                                if (unifiedFavoritesEnabled) {
                                                    // Single facade: local write + persistent
                                                    // NetEase mirror outbox. Desired state is
                                                    // read fresh from the store, never from a
                                                    // stale UI snapshot, and the result of the
                                                    // write is what the UI shows.
                                                    val desired = !MeloXUnifiedFavorites.contains(app, favoriteTrack)
                                                    liked = MeloXUnifiedFavorites.setFavorite(
                                                        app,
                                                        favoriteTrack,
                                                        desired,
                                                        neteaseAccountId = neteaseAccountId,
                                                    )
                                                    MeloXUnifiedFavorites.flushMirrorOutbox(app)
                                                    val mirrorPending = MeloXUnifiedFavorites
                                                        .pendingMirrorEntries(app)
                                                        .any { it.songId == song.id }
                                                    notice = when {
                                                        mirrorPending && liked == true ->
                                                            "已收藏，同步到网易云待重试"
                                                        mirrorPending ->
                                                            "已取消收藏，同步到网易云待重试"
                                                        liked == true -> "已添加到「我喜欢」"
                                                        else -> "已从「我喜欢」移除"
                                                    }
                                                } else {
                                                    // Unified favorites off: write NetEase
                                                    // directly; the row stays available.
                                                    if (!NeteaseSessionStore.containsMusicU(
                                                            NeteaseSessionStore.readCookie(app),
                                                        )
                                                    ) {
                                                        message = "未登录网易云，无法收藏（可在设置中开启统一收藏）"
                                                        return@launch
                                                    }
                                                    val current = liked ?: runCatching {
                                                        val profile = account.accountProfile()
                                                        neteaseAccountId = profile.userId
                                                        withContext(Dispatchers.IO) {
                                                            library.likedSongIdsBlocking(profile.userId)
                                                        }.contains(song.id)
                                                    }.getOrElse { failure ->
                                                        message = failure.meloXUserMessage("收藏状态获取失败")
                                                        return@launch
                                                    }
                                                    val desired = !current
                                                    ops.setSongLiked(song.id, desired)
                                                    liked = desired
                                                    notice = if (desired) {
                                                        "已收藏到网易云「我喜欢」"
                                                    } else {
                                                        "已取消网易云收藏"
                                                    }
                                                }
                                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                                throw cancelled
                                            } catch (failure: Exception) {
                                                message = failure.meloXUserMessage("收藏失败，请重试")
                                            } finally {
                                                favoriteBusy = false
                                            }
                                        }
                                    },
                                    MeloXMoreAction(stringResource(R.string.player_system_share), MeloXSymbol.Share) { shareData = MusicShareManager.dataFor(song) },
                                    MeloXMoreAction(stringResource(R.string.player_share_netease_friends), MeloXSymbol.Mail) { page = SongActionPage.ShareContacts; scope.launch { loadShareContacts() } },
                                    MeloXMoreAction(stringResource(R.string.player_share_timeline), MeloXSymbol.Message) {
                                        if (!busy) {
                                            busy = true
                                            scope.launch {
                                                runCatching { social.shareSongToTimeline(song.id) }
                                                    .onSuccess { notice = resources.getString(R.string.player_shared_timeline) }
                                                    .onFailure { message = it.meloXUserMessage(resources.getString(R.string.player_share_timeline_failed)) }
                                                busy = false
                                            }
                                        }
                                    },
                                    MeloXMoreAction(stringResource(R.string.player_view_comments), MeloXSymbol.Comment) { page = SongActionPage.Comments; scope.launch { loadComments(false) } },
                                    MeloXMoreAction(stringResource(R.string.player_not_interested), MeloXSymbol.Xmark) {
                                        showNotInterestedConfirm = true
                                    },
                                    MeloXMoreAction(stringResource(R.string.player_listening_rank), MeloXSymbol.Clock) { page = SongActionPage.ListeningRank; scope.launch { loadPlayRecords(MeloXUserPlayRecordPeriod.Week) } },
                                    MeloXMoreAction(stringResource(R.string.song_detail_title), MeloXSymbol.Info) {
                                        MeloXSongDetailActivity.launch(context, song)
                                        onDismiss()
                                    },
                                    MeloXMoreAction(stringResource(R.string.player_album), MeloXSymbol.MusicNote) {
                                        // Collapse the full player first so the inline album
                                        // page animates over a stable dock/mini-player.
                                        val albumId = song.albumId?.takeIf { it > 0L }
                                        if (albumId == null) {
                                            message = "该歌曲没有专辑信息，无法打开专辑"
                                        } else {
                                            onDismiss()
                                            onCollapsePlayer?.invoke()
                                            scope.launch {
                                                kotlinx.coroutines.delay(320)
                                                com.lladlam.melox.ui.collection.MeloXCollectionDetailActivity.launchAlbum(
                                                    context,
                                                    com.lladlam.melox.core.network.MeloXAlbumSummary(
                                                        id = albumId,
                                                        name = song.album.ifBlank { song.name },
                                                        artworkUrl = song.artworkUrl,
                                                        artistText = song.artists,
                                                        type = null,
                                                    ),
                                                )
                                            }
                                        }
                                    },
                                    MeloXMoreAction(stringResource(R.string.player_wiki), MeloXSymbol.Book) {
                                        onDismiss()
                                        onCollapsePlayer?.invoke()
                                        scope.launch {
                                            kotlinx.coroutines.delay(320)
                                            MeloXSongWikiActivity.launch(context, song)
                                        }
                                    },
                                )
                                sourceOwnedPlaylistId?.let { playlistId ->
                                    ActionItem(stringResource(R.string.player_remove_from_playlist), MeloXSymbol.Trash) {
                                        if (!busy) {
                                            busy = true
                                            scope.launch {
                                                // Reversible via addSongToPlaylist:
                                                // remove now, undo re-adds.
                                                runCatching { ops.removeSongFromPlaylist(song.id, playlistId) }
                                                    .onSuccess {
                                                        onSourcePlaylistChanged?.invoke()
                                                        onDismiss()
                                                        MeloXUndoSnackbar.show(
                                                            "已从歌单移除《${song.name}》",
                                                        ) {
                                                            scope.launch {
                                                                runCatching {
                                                                    ops.addSongToPlaylist(song.id, playlistId)
                                                                }.onSuccess {
                                                                    onSourcePlaylistChanged?.invoke()
                                                                }.onFailure {
                                                                    MeloXToast.show(
                                                                        context,
                                                                        it.meloXUserMessage("恢复失败，请重新添加"),
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }
                                                    .onFailure { message = it.meloXUserMessage(resources.getString(R.string.player_remove_song_failed)) }
                                                busy = false
                                            }
                                        }
                                    }
                                }
                                if (playbackState != null) {
                                    ActionItem(stringResource(R.string.player_listen_together), MeloXSymbol.Message) { page = SongActionPage.ListenTogether }
                                }
                                // Rows sit directly on the sheet glass — an inner
                                // grouped card here read as a second panel.
                                actions.forEachIndexed { index, action ->
                                    MeloXIosListRow(
                                        title = action.title,
                                        leading = { MeloXSymbolIcon(action.symbol, Modifier.size(22.dp), MaterialTheme.colorScheme.onSurface, iconSize = 21.sp) },
                                        showTopSeparator = index > 0,
                                        onClick = action.onClick,
                                    )
                                }
                            }

                            SongActionPage.Sleep -> {
                                val state = playbackState
                                if (state != null) {
                                    listOf(15, 30, 45, 60, 90).forEach { minutes ->
                                        ActionItem(stringResource(R.string.player_sleep_minutes, minutes), MeloXSymbol.Clock) { state.setSleepTimer(minutes); onDismiss() }
                                    }
                                    ActionItem("播完本曲后暂停", MeloXSymbol.Clock) { state.setSleepTimerEndOfTrack(); onDismiss() }
                                    if (state.sleepTimerEndOfTrack) {
                                        ActionItem("已设置：播完本曲后暂停", MeloXSymbol.Clock)
                                        ActionItem(stringResource(R.string.player_cancel_sleep), MeloXSymbol.Xmark) { state.cancelSleepTimer(); onDismiss() }
                                    }
                                    if (state.sleepTimerEndRealtimeMs > 0L) {
                                        val remainingMinutes = com.lladlam.melox.playback.MeloXSleepTimer
                                            .remainingMinutesCeil(state.sleepTimerEndRealtimeMs)
                                        ActionItem(stringResource(R.string.player_sleep_remaining, remainingMinutes), MeloXSymbol.Clock)
                                        ActionItem(
                                            stringResource(
                                                R.string.player_sleep_end_at,
                                                android.text.format.DateFormat.getTimeFormat(context)
                                                    .format(java.util.Date(state.sleepTimerEndRealtimeMs)),
                                            ),
                                            MeloXSymbol.Clock,
                                        )
                                        ActionItem(stringResource(R.string.player_cancel_sleep), MeloXSymbol.Xmark) { state.cancelSleepTimer(); onDismiss() }
                                    }
                                }
                                ActionItem(stringResource(R.string.player_back), MeloXSymbol.ChevronLeft) { page = SongActionPage.Main }
                            }

                            SongActionPage.AddToPlaylist -> {
                                if (busy) LoadingRow(stringResource(R.string.player_loading_playlists))
                                if (playlistsFailed && !busy) {
                                    ActionItem("歌单加载失败，点击重试", MeloXSymbol.Refresh) {
                                        scope.launch { loadOwnedPlaylists() }
                                    }
                                }
                                ActionItem(stringResource(R.string.player_new_playlist), MeloXSymbol.Plus) {
                                    message = null
                                    page = SongActionPage.CreatePlaylist
                                }
                                // 歌单列表自带限高滚动区：歌单再多也只滚列表，
                                // 下面的「返回」始终在屏内可达，不被顶出 sheet。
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
                                if (writablePlaylists.isNotEmpty()) {
                                    PageHeading("本地歌单")
                                }
                                writablePlaylists.forEach { playlist ->
                                    val alreadyIn = playlist.id.value in localPlaylistContains ||
                                        "local:${playlist.id.value}" in addedPlaylistKeys
                                    Row(
                                        Modifier.fillMaxWidth().height(58.dp).clickable(enabled = !busy) {
                                            if (alreadyIn) {
                                                notice = "已在歌单「${playlist.title}」中"
                                                return@clickable
                                            }
                                            busy = true
                                            message = null
                                            scope.launch {
                                                runCatching {
                                                    val provider = localProvider ?: error("本地歌单不可用")
                                                    withContext(Dispatchers.IO) {
                                                        provider.addTrackToPlaylist(favoriteTrack, playlist)
                                                    }
                                                }.onSuccess {
                                                    addedPlaylistKeys = addedPlaylistKeys + "local:${playlist.id.value}"
                                                    notice = "已添加到「${playlist.title}」"
                                                    onDismiss()
                                                }.onFailure { message = it.meloXUserMessage("添加失败，请重试") }
                                                busy = false
                                            }
                                        },
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        MeloXAsyncImage(
                                            playlist.artworkUrl,
                                            null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.size(46.dp).padding(2.dp),
                                        )
                                        Spacer(Modifier.size(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(playlist.title, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                if (alreadyIn) "已在歌单中" else stringResource(R.string.player_track_count, playlist.trackCount ?: 0),
                                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f),
                                                fontSize = 12.sp,
                                            )
                                        }
                                        if (alreadyIn) {
                                            MeloXSymbolIcon(MeloXSymbol.Check, Modifier.size(20.dp), MeloXBrandRed, iconSize = 17.sp)
                                        }
                                    }
                                }
                                if (neteasePlaylists.isNotEmpty()) {
                                    PageHeading("网易云歌单")
                                }
                                neteasePlaylists.forEach { playlist ->
                                    val alreadyIn = "netease:${playlist.id}" in addedPlaylistKeys
                                    Row(
                                        Modifier.fillMaxWidth().height(58.dp).clickable(enabled = !busy) {
                                            if (alreadyIn) {
                                                notice = "已在歌单「${playlist.name}」中"
                                                return@clickable
                                            }
                                            busy = true
                                            message = null
                                            scope.launch {
                                                runCatching { ops.addSongToPlaylist(song.id, playlist.id) }
                                                    .onSuccess {
                                                        addedPlaylistKeys = addedPlaylistKeys + "netease:${playlist.id}"
                                                        notice = "已添加到网易云歌单「${playlist.name}」"
                                                        onDismiss()
                                                    }
                                                    .onFailure {
                                                        // Duplicate / rejected adds surface here;
                                                        // never a fake success + dismiss.
                                                        message = it.meloXUserMessage("添加失败（可能已在歌单中）")
                                                    }
                                                busy = false
                                            }
                                        },
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        MeloXAsyncImage(
                                            playlist.coverUrl,
                                            null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.size(46.dp).padding(2.dp),
                                        )
                                        Spacer(Modifier.size(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(playlist.name, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                if (alreadyIn) "已在歌单中" else stringResource(R.string.player_track_count, playlist.trackCount),
                                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f),
                                                fontSize = 12.sp,
                                            )
                                        }
                                        if (alreadyIn) {
                                            MeloXSymbolIcon(MeloXSymbol.Check, Modifier.size(20.dp), MeloXBrandRed, iconSize = 17.sp)
                                        }
                                    }
                                }
                                if (!NeteaseSessionStore.containsMusicU(NeteaseSessionStore.readCookie(app))) {
                                    Text(
                                        "未登录网易云，仅显示本地歌单；登录后可添加至网易云歌单",
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f),
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(12.dp),
                                    )
                                }
                                if (!busy && writablePlaylists.isEmpty() && neteasePlaylists.isEmpty() && !playlistsFailed) {
                                    Text(stringResource(R.string.player_no_writable_playlists), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f), modifier = Modifier.padding(12.dp))
                                }
                                }
                                ActionItem(stringResource(R.string.player_back), MeloXSymbol.ChevronLeft) { page = SongActionPage.Main }
                            }

                            SongActionPage.CreatePlaylist -> {
                                Text(
                                    stringResource(R.string.player_create_playlist),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 21.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .08f), RoundedCornerShape(14.dp))
                                        .padding(horizontal = 14.dp),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    if (newPlaylistName.isBlank()) {
                                        Text(stringResource(R.string.player_playlist_name), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f), fontSize = 16.sp)
                                    }
                                    BasicTextField(
                                        value = newPlaylistName,
                                        onValueChange = { newPlaylistName = it.take(40) },
                                        enabled = !busy,
                                        singleLine = true,
                                        textStyle = androidx.compose.ui.text.TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                // Explicit target: local playlists have no public/
                                // private concept, so the privacy toggle only
                                // exists (and is actually passed) for NetEase.
                                ActionItem(
                                    if (createOnNetease) "创建位置：网易云歌单" else "创建位置：本地歌单",
                                    MeloXSymbol.Switch,
                                ) {
                                    if (NeteaseSessionStore.containsMusicU(NeteaseSessionStore.readCookie(app))) {
                                        createOnNetease = !createOnNetease
                                    } else {
                                        message = "未登录网易云，只能创建本地歌单"
                                    }
                                }
                                if (createOnNetease) {
                                    ActionItem(
                                        if (newPlaylistPrivate) stringResource(R.string.player_playlist_private) else stringResource(R.string.player_playlist_public),
                                        if (newPlaylistPrivate) MeloXSymbol.Person else MeloXSymbol.Explore,
                                    ) { newPlaylistPrivate = !newPlaylistPrivate }
                                }
                                ActionItem(stringResource(R.string.player_create_and_add), MeloXSymbol.Check) {
                                    if (!busy && newPlaylistName.isNotBlank()) {
                                        busy = true
                                        message = null
                                        val playlistName = newPlaylistName.trim()
                                        scope.launch {
                                            var createdName: String? = null
                                            runCatching {
                                                if (createOnNetease) {
                                                    val created = ops.createPlaylist(playlistName, newPlaylistPrivate)
                                                    createdName = created.name
                                                    ops.addSongToPlaylist(song.id, created.id)
                                                } else {
                                                    val provider = localProvider ?: error("本地歌单不可用")
                                                    withContext(Dispatchers.IO) {
                                                        val created = provider.createPlaylist(playlistName)
                                                        createdName = created.title
                                                        provider.addTrackToPlaylist(favoriteTrack, created)
                                                    }
                                                }
                                            }.onSuccess {
                                                onSourcePlaylistChanged?.invoke()
                                                notice = "已创建歌单并添加歌曲"
                                                onDismiss()
                                            }.onFailure { failure ->
                                                // Create succeeded but add failed: say so and
                                                // refresh the list instead of silently
                                                // leaving an empty playlist behind.
                                                message = if (createdName != null) {
                                                    "歌单「$createdName」已创建，但添加歌曲失败：${failure.meloXUserMessage("请重试")}"
                                                } else {
                                                    failure.meloXUserMessage(resources.getString(R.string.player_playlist_create_failed))
                                                }
                                                if (createdName != null) {
                                                    page = SongActionPage.AddToPlaylist
                                                    loadOwnedPlaylists()
                                                }
                                            }
                                            busy = false
                                        }
                                    }
                                }
                                ActionItem(stringResource(R.string.player_back_to_playlists), MeloXSymbol.ChevronLeft) { page = SongActionPage.AddToPlaylist }
                            }

                            SongActionPage.Comments -> {
                                if (busy && comments.isEmpty() && hotComments.isEmpty()) LoadingRow(stringResource(R.string.player_loading_comments))
                                // No comment like/reply write API: label honestly as read-only.
                                Text("评论仅查看 · 点按查看回复", color = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f), fontSize = 12.sp)
                                if (!busy && comments.isEmpty() && hotComments.isEmpty()) {
                                    Text(if (message != null) "评论加载失败" else "暂无评论", color = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f), fontSize = 13.sp)
                                    ActionItem("重试", MeloXSymbol.Refresh) { if (!busy) scope.launch { loadComments(false) } }
                                }
                                if (hotComments.isNotEmpty()) Text(stringResource(R.string.player_hot_comments), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f), fontSize = 12.sp)
                                // Latest excludes hot ids so the same comment never renders twice.
                                val latestComments = comments.filterNot { c -> hotComments.any { it.id == c.id } }
                                LazyColumn(Modifier.fillMaxWidth().height(360.dp)) {
                                    itemsIndexed(hotComments, key = { index, c -> "hot-$index-${c.id}" }) { _, c -> Column(Modifier.fillMaxWidth().clickable { selectedComment = c; repliesPage = null; page = SongActionPage.CommentReplies; scope.launch { loadReplies(c, false) } }.padding(vertical = 9.dp)) { CommentRow(c) } }
                                    if (latestComments.isNotEmpty()) item { Text(stringResource(R.string.player_latest_comments, commentsPage?.totalCount ?: comments.size), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f), fontSize = 12.sp) }
                                    itemsIndexed(latestComments, key = { index, c -> "latest-$index-${c.id}" }) { _, c -> Column(Modifier.fillMaxWidth().clickable { selectedComment = c; repliesPage = null; page = SongActionPage.CommentReplies; scope.launch { loadReplies(c, false) } }.padding(vertical = 9.dp)) { CommentRow(c) } }
                                }
                                if (commentsPage?.hasMore == true) ActionItem(stringResource(R.string.player_load_more_comments), MeloXSymbol.Plus) { if (!busy) scope.launch { loadComments(true) } }
                                ActionItem(stringResource(R.string.player_back), MeloXSymbol.ChevronLeft) { page = SongActionPage.Main }
                            }
                            SongActionPage.ShareContacts -> {
                                if (busy && shareContacts.isEmpty()) LoadingRow(stringResource(R.string.player_loading_contacts))
                                LazyColumn(Modifier.fillMaxWidth().height(350.dp)) { itemsIndexed(shareContacts, key = { index, contact -> "share-$index-${contact.id}" }) { _, contact -> Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { busy = true; scope.launch { runCatching { social.sendSongToUser(song.id, contact.id) }.onSuccess { notice = resources.getString(R.string.player_sent_to, contact.name); page = SongActionPage.Main }.onFailure { message = it.meloXUserMessage(resources.getString(R.string.player_send_failed)) }; busy = false } }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) { MeloXAsyncImage(contact.avatarUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.size(44.dp)); Column(Modifier.weight(1f).padding(start = 10.dp)) { Text(contact.name, color = Color.White); if (contact.signature.isNotBlank()) Text(contact.signature, color = Color.White.copy(alpha = 0.62f), fontSize = 11.sp, maxLines = 1) } } } }
                                ActionItem(stringResource(R.string.player_back), MeloXSymbol.ChevronLeft) { page = SongActionPage.Main }
                            }
                            SongActionPage.CommentReplies -> {
                                val parent = selectedComment
                                val replies = repliesPage
                                if (parent != null) {
                                        Text(stringResource(R.string.player_original_comment), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f), fontSize = 12.sp)
                                    CommentRow(replies?.ownerComment ?: parent)
                                }
                                if (busy && replies == null) LoadingRow(stringResource(R.string.player_loading_replies))
                                LazyColumn(Modifier.fillMaxWidth().height(280.dp)) {
                                    itemsIndexed(replies?.replies.orEmpty(), key = { index, reply -> "reply-$index-${reply.id}" }) { _, reply -> CommentRow(reply) }
                                }
                                replies?.let {
                                    Text(
                                        if (it.totalCount > 0) stringResource(R.string.player_all_replies, it.totalCount) else stringResource(R.string.player_no_replies),
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f),
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                                    )
                                    if (it.hasMore && parent != null) {
                                        ActionItem(stringResource(R.string.player_load_more_replies), MeloXSymbol.Plus) {
                                            if (!busy) scope.launch { loadReplies(parent, append = true) }
                                        }
                                    }
                                }
                                ActionItem(stringResource(R.string.player_back_to_comments), MeloXSymbol.ChevronLeft) { page = SongActionPage.Comments }
                            }

                            SongActionPage.ListeningRank -> {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    RankPeriodButton(
                                        title = stringResource(R.string.player_rank_week),
                                        selected = playRecordPeriod == MeloXUserPlayRecordPeriod.Week,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        if (!busy) scope.launch { loadPlayRecords(MeloXUserPlayRecordPeriod.Week) }
                                    }
                                    RankPeriodButton(
                                        title = stringResource(R.string.player_rank_all_time),
                                        selected = playRecordPeriod == MeloXUserPlayRecordPeriod.AllTime,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        if (!busy) scope.launch { loadPlayRecords(MeloXUserPlayRecordPeriod.AllTime) }
                                    }
                                }
                                if (busy) LoadingRow(stringResource(R.string.player_loading_rank))
                                LazyColumn(Modifier.fillMaxWidth().height(330.dp)) {
                                    itemsIndexed(playRecords, key = { index, record -> "play-record-$index-${record.song.id}" }) { _, record ->
                                        Row(
                                            Modifier.fillMaxWidth().clickable {
                                                val songs = playRecords.map(MeloXUserPlayRecord::song)
                                                PlaybackCommands.playQueue(context, songs, record.song.id)
                                                onDismiss()
                                            }.padding(vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            MeloXAsyncImage(
                                                record.song.artworkUrl,
                                                null,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.size(44.dp).padding(2.dp),
                                            )
                                            Spacer(Modifier.size(10.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(record.song.name, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(record.song.artists, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            Text(stringResource(R.string.player_play_count, record.playCount), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .65f), fontSize = 12.sp)
                                        }
                                    }
                                }
                                if (!busy && playRecords.isEmpty() && message == null) {
                                    Text(stringResource(R.string.player_rank_empty), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f), modifier = Modifier.padding(12.dp))
                                }
                                ActionItem(stringResource(R.string.player_back), MeloXSymbol.ChevronLeft) { page = SongActionPage.Main }
                            }

                            SongActionPage.Wiki -> {
                                if (busy) LoadingRow(stringResource(R.string.player_loading_wiki))
                                LazyColumn(Modifier.fillMaxWidth().height(360.dp)) {
                                    itemsIndexed(wiki, key = { index, section -> "wiki-$index-${section.title}-${section.lines.hashCode()}" }) { _, section ->
                                        Column(Modifier.fillMaxWidth().padding(vertical = 9.dp)) {
                                            Text(section.title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                            section.lines.forEach { line ->
                                                Text(line, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .70f), fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                                            }
                                        }
                                    }
                                }
                                if (!busy && wiki.isEmpty() && message == null) {
                                    Text(stringResource(R.string.player_wiki_empty), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f), modifier = Modifier.padding(12.dp))
                                }
                                ActionItem(stringResource(R.string.player_back), MeloXSymbol.ChevronLeft) { page = SongActionPage.Main }
                            }

                            SongActionPage.ListenTogether -> {
                                val room = listenRoom
                                if (room == null) {
                                    Text(
                                        stringResource(R.string.player_listen_together_hint),
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .62f),
                                        fontSize = 13.sp,
                                        modifier = Modifier.padding(6.dp, 6.dp, 6.dp, 12.dp),
                                    )
                                    ActionItem(stringResource(R.string.player_listen_together_start), MeloXSymbol.Message) {
                                        if (!busy) {
                                            busy = true
                                            message = null
                                            scope.launch {
                                                runCatching {
                                                    val created = ops.createListenTogetherRoom()
                                                    val profile = account.accountProfile()
                                                    val ids = queue.mapNotNull { entry ->
                                                        entry.providerTrack
                                                            ?.takeIf { it.id.sourceId.builtIn == MusicSource.Netease }
                                                            ?.id?.value?.toLongOrNull()?.takeIf { it > 0L }
                                                            ?: entry.id.takeIf { it > 0L && entry.providerTrack == null }
                                                    }.ifEmpty { listOf(song.id) }
                                                    ops.reportListenTogetherPlaylist(created.id, profile.userId, ids, 1)
                                                    created
                                                }.onSuccess { MeloXListenTogetherCoordinator.adoptRoom(app, it) }.onFailure { message = it.meloXUserMessage(resources.getString(R.string.player_room_create_failed)) }
                                                busy = false
                                            }
                                        }
                                    }
                                    BasicTextField(
                                        value = invitationText,
                                        onValueChange = { invitationText = it },
                                        singleLine = true,
                                        // ⚠ 底色是 onSurface 派生的（随主题反色），占位符也走 onSurface；
                                        // 输入文字写死白色 ⇒ 浅色主题下白字压在浅灰胶囊上看不见。
                                        textStyle = androidx.compose.ui.text.TextStyle(
                                            color = MaterialTheme.colorScheme.onSurface,
                                            fontSize = 14.sp,
                                        ),
                                        cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                                        decorationBox = { inner ->
                                            Box(
                                                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp)
                                                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .08f), RoundedCornerShape(14.dp))
                                                    .padding(horizontal = 12.dp, vertical = 11.dp),
                                            ) {
                                                if (invitationText.isBlank()) {
                                                    Text(stringResource(R.string.player_invite_placeholder), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f), fontSize = 14.sp)
                                                }
                                                inner()
                                            }
                                        },
                                    )
                                    ActionItem(stringResource(R.string.player_join_room), MeloXSymbol.ChevronRight) {
                                        val parsed = parseListenTogetherInvitation(invitationText)
                                        if (parsed == null) message = resources.getString(R.string.player_invite_invalid)
                                        else if (!busy) {
                                            busy = true
                                            message = null
                                            scope.launch {
                                                runCatching { ops.joinListenTogetherRoom(parsed.first, parsed.second) }
                                                    .onSuccess { MeloXListenTogetherCoordinator.adoptRoom(app, it) }
                                                    .onFailure { message = it.meloXUserMessage(resources.getString(R.string.player_join_room_failed)) }
                                                busy = false
                                            }
                                        }
                                    }
                                } else {
                                    Text(
                                        stringResource(R.string.player_room_members, room.id, room.users.size.coerceAtLeast(1)),
                                         color = MaterialTheme.colorScheme.onSurface.copy(alpha = .72f),
                                        fontSize = 13.sp,
                                        modifier = Modifier.padding(6.dp),
                                    )
                                    room.users.forEach { member ->
                                        Text("• ${member.name}", color = MaterialTheme.colorScheme.onSurface.copy(alpha = .58f), fontSize = 12.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp))
                                    }
                                    Text(
                                        when (togetherState.phase) { MeloXListenTogetherCoordinator.Phase.Reconnecting -> stringResource(R.string.player_reconnecting, togetherState.consecutiveFailures); MeloXListenTogetherCoordinator.Phase.Connected -> stringResource(R.string.player_sync_enabled); MeloXListenTogetherCoordinator.Phase.Idle -> stringResource(R.string.player_restoring_room) },
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f),
                                        fontSize = 11.sp,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    )
                                    ActionItem(stringResource(R.string.player_share_room), MeloXSymbol.Share) { shareListenTogether(context, song.id, room) }
                                    ActionItem(stringResource(R.string.player_end_room), MeloXSymbol.Xmark) {
                                        if (!busy) {
                                            busy = true
                                            scope.launch {
                                                runCatching { ops.endListenTogetherRoom(room.id) }
                                                    .onSuccess { MeloXListenTogetherCoordinator.clearRoom(app) }
                                                    .onFailure { message = it.meloXUserMessage(resources.getString(R.string.player_end_room_failed)) }
                                                busy = false
                                            }
                                        }
                                    }
                                }
                                if (busy) LoadingRow(stringResource(R.string.player_connecting_together))
                                ActionItem(stringResource(R.string.player_back), MeloXSymbol.ChevronLeft) { page = SongActionPage.Main }
                            }
                        }
        }
    }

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
private fun ActionItem(title: String, symbol: MeloXSymbol, onClick: (() -> Unit)? = null) {
    val foreground = MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth().height(46.dp).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
            MeloXSymbolIcon(
                symbol = symbol,
                modifier = Modifier.size(20.dp),
                color = foreground.copy(alpha = 0.86f),
                iconSize = 20.sp,
            )
        }
        Text(title, color = foreground, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun CommentRow(comment: MeloXMusicComment) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 6.dp)) {
        Text(comment.user, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        Text(comment.content, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .9f), fontSize = 14.sp, modifier = Modifier.padding(top = 3.dp))
        if (comment.timeText.isNotBlank() || comment.likedCount > 0L || comment.replyCount > 0) {
            Text(
                listOf(
                    comment.timeText.takeIf(String::isNotBlank),
                    "${comment.likedCount} 喜欢".takeIf { comment.likedCount > 0L },
                    "${comment.replyCount} 条回复".takeIf { comment.replyCount > 0 },
                ).filterNotNull().joinToString(" · "),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun RankPeriodButton(
    title: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = if (selected) .18f else .07f), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(title, color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (selected) 1f else .6f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun LoadingRow(text: String) {
    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(20.dp), color = MaterialTheme.colorScheme.primary, strokeWidth = 2.dp)
        Spacer(Modifier.size(10.dp))
        Text(text, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .7f))
    }
}

private fun parseListenTogetherInvitation(value: String): Pair<String, String>? =
    com.lladlam.melox.core.network.parseNeteaseListenTogetherInvitation(value)
        ?.let { it.roomId to it.inviterId }

private fun shareListenTogether(context: Context, songId: Long, room: MeloXListenTogetherRoom) {
    val inviter = room.creatorId.ifBlank { room.users.firstOrNull()?.id.orEmpty() }
    val url = "https://st.music.163.com/listen-together/share/?songId=$songId&roomId=${Uri.encode(room.id)}&inviterId=${Uri.encode(inviter)}"
    runCatching {
        context.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url),
                context.getString(R.string.player_share_together_invite),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
