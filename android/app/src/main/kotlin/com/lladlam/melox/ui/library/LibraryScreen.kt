package com.lladlam.melox.ui.library

import com.lladlam.melox.ui.meloXUserMessage

import com.lladlam.melox.ui.glass.MeloXAsyncImage

import androidx.compose.runtime.saveable.rememberSaveable
import com.lladlam.melox.ui.state.rememberRetainedPageState

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import com.lladlam.melox.ui.animation.MeloXMotion
import com.lladlam.melox.ui.animation.MeloXPageBoundsTransform
import com.lladlam.melox.ui.layout.rememberMeloXStableStatusBarHeight
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import com.lladlam.melox.R
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.audio.MusicQualityPreferences
import com.lladlam.melox.core.download.MeloXDownloadStore
import com.lladlam.melox.core.download.MeloXDownloadPlaylistRef
import com.lladlam.melox.core.download.MeloXProviderDownloadStore
import com.lladlam.melox.core.library.NeteaseLibraryClient
import com.lladlam.melox.core.library.NeteaseLibraryCache
import com.lladlam.melox.core.library.NeteaseLibrarySnapshot
import com.lladlam.melox.core.library.NeteasePlaylistDetail
import com.lladlam.melox.core.library.NeteasePlaylistSummary
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.recommendation.LocalRecommendationStore
import com.lladlam.melox.playback.ProviderPlaybackCommands
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.music.model.MusicAccountSummary
import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.provider.MeloXLegacyUiBridge
import com.lladlam.melox.core.music.provider.MeloXMusicProviders
import com.lladlam.melox.core.music.provider.MeloXUnifiedFavorites
import com.lladlam.melox.core.music.provider.loadAllPlaylistTracks
import com.lladlam.melox.core.music.provider.AlbumCapability
import com.lladlam.melox.core.music.provider.ArtistCapability
import com.lladlam.melox.core.music.provider.LibraryCollectionCapability
import com.lladlam.melox.core.music.provider.MusicProvider
import com.lladlam.melox.core.music.provider.PlaylistCapability
import com.lladlam.melox.core.music.provider.PlaylistSyncCapability
import com.lladlam.melox.playback.MeloXPlaybackService
import com.lladlam.melox.core.music.provider.UserLibraryCapability
import com.lladlam.melox.core.music.provider.LocalAggregationCapability
import com.lladlam.melox.core.network.NeteaseMusicOperationsClient
import com.lladlam.melox.core.network.NeteaseCollectionDetailsClient
import com.lladlam.melox.core.network.NeteaseSearchClient
import com.lladlam.melox.playback.PlaybackCommands
import com.lladlam.melox.ui.MeloXBottomContentClearance
import com.lladlam.melox.ui.MeloXInterruptiblePage
import com.lladlam.melox.ui.layout.LocalMeloXListDetail
import com.lladlam.melox.ui.layout.LocalMeloXInDetailPane
import com.lladlam.melox.ui.layout.rememberMeloXDetailSelection
import com.lladlam.melox.core.music.provider.loadAllMusicPages
import com.lladlam.melox.core.music.provider.loadAllAlbumTracks
import com.lladlam.melox.core.music.provider.loadAllArtistTracks
import com.lladlam.melox.core.music.provider.DownloadCapability
import com.lladlam.melox.core.provider.youtubemusic.YouTubeSessionStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.lladlam.melox.ui.glass.meloXLiquidBottomBar
import com.lladlam.melox.ui.glass.HeartPulseVectorIcon
import com.lladlam.melox.ui.glass.MeloXBrandRed
import com.lladlam.melox.ui.glass.MeloXDestructiveRed
import com.lladlam.melox.ui.glass.MeloXGlassMenu
import com.lladlam.melox.ui.glass.MeloXGlassMenuItem
import com.lladlam.melox.ui.glass.MeloXSymbolIcon
import com.lladlam.melox.ui.sharing.MusicShareData
import com.lladlam.melox.ui.sharing.MusicShareManager
import com.lladlam.melox.ui.sharing.MusicSharePreviewDialog
import com.lladlam.melox.ui.glass.MeloXSwipeRevealMoreRow
import com.lladlam.melox.ui.glass.MeloXSymbol
import com.lladlam.melox.ui.glass.MeloXShapes
import com.lladlam.melox.ui.glass.MeloXTypography
import com.lladlam.melox.ui.glass.meloXContentSurface
import com.lladlam.melox.ui.glass.MeloXIosTopBar
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassConfirmDialog
import com.lladlam.melox.ui.glass.MeloXGlassTextField
import com.lladlam.melox.ui.glass.MeloXInlineMessage
import com.lladlam.melox.ui.glass.MeloXInlineMessageText
import com.lladlam.melox.ui.glass.MeloXToast
import com.lladlam.melox.ui.glass.MeloXUndoSnackbar
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.meloXLiquidButton
import com.lladlam.melox.ui.glass.meloXLiquidTabSelection
import com.lladlam.melox.ui.glass.meloXIconDrawingScale
import com.lladlam.melox.ui.player.MeloXFlowingLightBackdrop
import com.lladlam.melox.ui.player.MeloXSongActionsOverlay
import com.lladlam.melox.ui.sharing.MeloXNeteaseResourceShareActivity
import com.lladlam.melox.ui.settings.MeloXPageAppearance
import com.lladlam.melox.ui.settings.MeloXSettingsRuntime
import com.lladlam.melox.ui.sonify.library.SonifyLibraryHost
import com.lladlam.melox.ui.meloXEdgeOverscrollHaptic
import com.lladlam.melox.ui.settings.MeloXSwipeFullAction
import com.lladlam.melox.ui.layout.rememberMeloXWindowInfo
import com.lladlam.melox.ui.settings.MeloXSettingsPreferences
import com.lladlam.melox.ui.theme.isMeloXDarkTheme
import com.lladlam.melox.core.provider.local.LocalMusicRepository
import com.lladlam.melox.core.provider.local.LocalProvider
import com.lladlam.melox.core.sync.webdav.WebDavCloudPlaylistsStore
import com.lladlam.melox.core.sync.webdav.WebDavLyraCodec
import com.lladlam.melox.playback.MeloXRecentPlayStore
import com.lladlam.melox.ui.podcast.MeloXPodcastScreen
import com.lladlam.melox.ui.cloud.MeloXCloudMusicScreen
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.math.roundToInt

// 上游 0.6.2（5b7dcaa）：页面标题改走 StringRes，并新增「专辑 / 艺人」两页
// （仅在该 provider 支持时出现）。
private enum class MeloXLibraryPage(@androidx.annotation.StringRes val titleRes: Int) {
    Songs(R.string.library_page_songs),
    Playlists(R.string.library_page_playlists),
    Albums(R.string.library_browse_albums),
    Artists(R.string.library_browse_artists),
    Podcasts(R.string.library_page_podcasts),
    Cloud(R.string.library_page_cloud),
    History(R.string.library_page_history),
    Downloads(R.string.library_page_downloads);

    /** Mirrors iOS `LibraryView.searchable`: cloud has its own whole-drive search. */
    val supportsLibrarySearch: Boolean
        get() = this == Songs || this == Playlists || this == Albums ||
            this == Artists || this == History
}

/** 传统外观歌单页的本地/云端歌单（快照里没有，单独加载并带域徽标）。 */
private data class ClassicExtraPlaylist(
    val summary: NeteasePlaylistSummary,
    val songs: List<SearchSong>,
    val localKey: String? = null,
    val cloudId: Long? = null,
    val domainLabel: String,
)

@Composable
private fun MeloXLibrarySearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .fillMaxWidth()
            .meloXLiquidButton(
                shape = RoundedCornerShape(20.dp),
                surfaceColor = MaterialTheme.colorScheme.onBackground.copy(alpha = .055f),
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        if (query.isBlank()) {
            Text(
                stringResource(R.string.library_search_hint),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
            )
        }
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            // 占位符走 onSurface，输入文字也必须走，否则深色模式下是黑字
            textStyle = androidx.compose.ui.text.TextStyle(
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 15.sp,
            ),
        )
    }
}

private fun librarySearchMatches(query: String, vararg fields: String?): Boolean =
    query.isBlank() || fields.any { field ->
        field?.contains(query, ignoreCase = true) == true
    }

/**
 * Presentation capability gate only. A page is present when the active source
 * implements the corresponding capability, not because of a source name.
 */
private fun MeloXLibraryPage.isEnabled(source: MusicSource, provider: MusicProvider?): Boolean = when {
    source == MusicSource.Bilibili -> this == MeloXLibraryPage.Playlists || this == MeloXLibraryPage.Downloads
    source == MusicSource.Local -> this == MeloXLibraryPage.Songs || this == MeloXLibraryPage.Playlists
    source != MusicSource.Netease -> when (this) {
        MeloXLibraryPage.Playlists -> true
        MeloXLibraryPage.Albums, MeloXLibraryPage.Artists -> provider is LibraryCollectionCapability
        else -> false
    }
    // 经典外观网易云专辑/艺人：数据链（savedAlbums/followedArtists）与 Sonify
    // 共用，此前这里恒 false 把入口关死，经典外观永远进不去。
    this == MeloXLibraryPage.Albums || this == MeloXLibraryPage.Artists -> true
    this == MeloXLibraryPage.Podcasts -> MeloXSettingsRuntime.podcastsEnabled && MeloXSettingsRuntime.podcastsLibraryPlacement
    this == MeloXLibraryPage.History -> MeloXSettingsRuntime.listeningHistoryEnabled
    this == MeloXLibraryPage.Cloud -> MeloXSettingsRuntime.cloudMusicEnabled && MeloXSettingsRuntime.cloudLibraryPlacement
    this == MeloXLibraryPage.Downloads -> MeloXSettingsRuntime.downloadsEnabled && MeloXSettingsRuntime.downloadsLibraryPlacement
    else -> true
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun LibraryScreen(
    session: NeteaseSessionStore,
    onLogin: (() -> Unit)?,
    source: MusicSource = MusicSource.Netease,
    forcedPageName: String? = null,
    playlistBackEnabled: Boolean = true,
    onModalVisibilityChanged: (Boolean) -> Unit = {},
    onOpenSettings: (() -> Unit)? = null,
    onOpenPlayer: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val sonifyAppearance = MeloXSettingsRuntime.pageAppearance == MeloXPageAppearance.Sonify
    val window = rememberMeloXWindowInfo()
    val appContext = context.applicationContext
    val scope = rememberCoroutineScope()
    val client = remember(appContext) {
        NeteaseLibraryClient(
            cookieProvider = { NeteaseSessionStore.readCookie(appContext) },
        )
    }
    val collectionDetails = remember(appContext) {
        NeteaseCollectionDetailsClient(
            cookieProvider = { NeteaseSessionStore.readCookie(appContext) },
        )
    }
    // ★ 收藏列表左滑「取消收藏」用（2026-10-06）：真正写入网易云（t=2 取消订阅）。
    val playlistOperations = remember(appContext) {
        NeteaseMusicOperationsClient(
            cookieProvider = { NeteaseSessionStore.readCookie(appContext) },
        )
    }
    val provider = remember(source, appContext) {
        if (source == MusicSource.Netease) null else MeloXMusicProviders.create(appContext).require(source)
    }
    val providerLibrary = provider as? UserLibraryCapability
    val cache = remember(appContext) { NeteaseLibraryCache(appContext) }
    val downloadStore = remember(appContext) { MeloXDownloadStore.get(appContext) }
    val libraryPagePreferenceKey = if (source == MusicSource.Netease) {
        "library_last_page"
    } else {
        "library_last_page_${source.storageValue}"
    }

    val unifiedFavoritesAvailable = MeloXUnifiedFavorites.enabled(appContext)
    val initialLibraryPage = remember(
        source, forcedPageName, session.isLoggedIn, unifiedFavoritesAvailable,
        MeloXSettingsRuntime.defaultLibraryPage,
    ) {
        val fallback = if (source == MusicSource.Netease &&
            !session.isLoggedIn &&
            unifiedFavoritesAvailable
        ) {
            MeloXLibraryPage.Playlists
        } else if (source == MusicSource.Netease || source == MusicSource.Local) {
            MeloXLibraryPage.Songs
        } else {
            MeloXLibraryPage.Playlists
        }
        // 设置「资料库默认页」是初始页；开启记住上次页面时以上次页面为准。
        val defaultPageName = when (MeloXSettingsRuntime.defaultLibraryPage) {
            "Songs" -> MeloXLibraryPage.Songs.name
            "Playlists" -> MeloXLibraryPage.Playlists.name
            "Albums" -> MeloXLibraryPage.Albums.name
            "Artists" -> MeloXLibraryPage.Artists.name
            "Podcasts" -> MeloXLibraryPage.Podcasts.name
            "Cloud" -> MeloXLibraryPage.Cloud.name
            "History" -> MeloXLibraryPage.History.name
            "Downloads" -> MeloXLibraryPage.Downloads.name
            else -> MeloXSettingsRuntime.defaultLibraryPage
        }
        val name = forcedPageName ?: if (MeloXSettingsRuntime.rememberLibraryPage) {
            MeloXSettingsPreferences.string(appContext, libraryPagePreferenceKey, defaultPageName)
        } else defaultPageName
        runCatching { MeloXLibraryPage.valueOf(name) }
            .getOrDefault(fallback)
            .takeIf { forcedPageName != null || it.isEnabled(source, provider) }
            ?: fallback
    }
    val onDetailSelected = rememberMeloXDetailSelection()
    var selectedPage by rememberSaveable(source, forcedPageName) { mutableStateOf(initialLibraryPage) }
    var librarySearchQuery by rememberSaveable(source) { mutableStateOf("") }
    // 账号指纹进 retained key：切账号后旧账号的歌单/专辑/艺人/快照不残留，
    // 也不能拿旧账号内容对新 cookie 发删除等操作。统一走
    // ProviderAccountManager 的 accountId（非网易源切号同样失效），且回前台
    // 重读——换号发生在别的 Activity，只在首帧读一次永远察觉不到。
    var resumeTick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        resumeTick++
        session.reloadFromStorage()
    }
    val accountKey = remember(source, resumeTick, session.cookie, session.profile?.userId) {
        providerAccountKey(appContext, source)
    }
    var selectedPlaylist by rememberRetainedPageState(source, accountKey) { mutableStateOf<NeteasePlaylistSummary?>(null) }
    var savedAlbums by rememberRetainedPageState(source, accountKey) { mutableStateOf<List<MusicAlbumSummary>>(emptyList()) }
    var followedArtists by rememberRetainedPageState(source, accountKey) { mutableStateOf<List<MusicArtistSummary>>(emptyList()) }
    var collectionsLoadAttempted by remember(source, accountKey) { mutableStateOf(false) }
    var selectedAlbum by rememberRetainedPageState(source, accountKey) { mutableStateOf<MusicAlbumSummary?>(null) }
    var selectedArtist by rememberRetainedPageState(source, accountKey) { mutableStateOf<MusicArtistSummary?>(null) }
    var showLocalRecommendations by rememberSaveable(source) { mutableStateOf(false) }
    var snapshot by rememberRetainedPageState(source, accountKey) { mutableStateOf<NeteaseLibrarySnapshot?>(null) }
    var providerAccount by rememberRetainedPageState(source, accountKey) { mutableStateOf<MusicAccountSummary?>(null) }
    var loading by remember(source, accountKey) { mutableStateOf(source != MusicSource.Netease && snapshot == null) }
    var errorMessage by remember(source, accountKey) { mutableStateOf<String?>(null) }
    val playlistListState = rememberLazyListState()
    // 本地自建 + WebDAV 云端歌单（传统外观此前整体缺席）。
    var extraPlaylists by rememberRetainedPageState(source, accountKey) {
        mutableStateOf<List<ClassicExtraPlaylist>>(emptyList())
    }
    var selectedExtra by rememberRetainedPageState(source, accountKey) {
        mutableStateOf<ClassicExtraPlaylist?>(null)
    }
    var extraRevision by remember(source, accountKey) { mutableStateOf(0) }
    val cloudRevision = WebDavCloudPlaylistsStore.revision
    LaunchedEffect(extraRevision, cloudRevision, accountKey) {
        extraPlaylists = withContext(Dispatchers.IO) {
            runCatching {
                val repository = LocalMusicRepository(appContext)
                val localProvider = LocalProvider(appContext)
                val locals = repository.playlists().map { playlist ->
                    val songs = localProvider.resolvedPlaylistTracks(playlist)
                        .map(MeloXLegacyUiBridge::track)
                    ClassicExtraPlaylist(
                        summary = NeteasePlaylistSummary(
                            id = classicLocalPlaylistId(playlist.id),
                            name = playlist.name,
                            coverUrl = songs.firstNotNullOfOrNull {
                                it.artworkUrl?.takeIf(String::isNotBlank)
                            },
                            trackCount = songs.size,
                            creatorName = "本地",
                            isMeloXLocal = true,
                        ),
                        songs = songs,
                        localKey = playlist.id,
                        domainLabel = "本地",
                    )
                }
                val clouds = WebDavCloudPlaylistsStore.entries(appContext)
                    .filterNot {
                        it.id == WebDavLyraCodec.FAVORITES_PLAYLIST_ID ||
                            it.id == WebDavCloudPlaylistsStore.LOCAL_FILES_PLAYLIST_ID ||
                            it.isDeleted
                    }
                    .map { item ->
                        val songs = buildList {
                            for (index in 0 until item.songs.length()) {
                                item.songs.optJSONObject(index)?.let { json ->
                                    WebDavLyraCodec.decodeSong(json)
                                        ?.let(MeloXLegacyUiBridge::track)
                                        ?.let(::add)
                                }
                            }
                        }
                        ClassicExtraPlaylist(
                            summary = NeteasePlaylistSummary(
                                id = item.id,
                                name = item.name,
                                coverUrl = songs.firstNotNullOfOrNull { it.artworkUrl },
                                trackCount = songs.size,
                                creatorName = "云端",
                                isMeloXLocal = true,
                            ),
                            songs = songs,
                            cloudId = item.id,
                            domainLabel = "云端 · WebDAV",
                        )
                    }
                locals + clouds
            }.getOrDefault(emptyList())
        }
    }
    // 歌单管理对话框状态（删除确认 / 重命名 / 新建）。
    var pendingDeletePlaylist by remember(source, accountKey) {
        mutableStateOf<NeteasePlaylistSummary?>(null)
    }
    var renamingPlaylist by remember(source, accountKey) {
        mutableStateOf<NeteasePlaylistSummary?>(null)
    }
    var renameName by remember(source, accountKey) { mutableStateOf("") }
    var manageError by remember(source, accountKey) { mutableStateOf<String?>(null) }
    var manageBusy by remember(source, accountKey) { mutableStateOf(false) }
    var showCreatePlaylist by remember(source, accountKey) { mutableStateOf(false) }
    var createName by remember(source, accountKey) { mutableStateOf("") }
    var createOnline by remember(source, accountKey) { mutableStateOf(false) }
    // 本地推荐歌单：readRecommendedTracks() 要反序列化 candidate_tracks +
    // recommendations 两个大 JSON，绝不能写在组合体里（每次重组都跑且在主线程）。
    // 用 produceState 异步加载一次。
    val localRecommendations by produceState(initialValue = emptyList<MusicTrack>(), context, source) {
        value = withContext(Dispatchers.IO) {
            runCatching { LocalRecommendationStore.readRecommendedTracks(context) }.getOrDefault(emptyList())
        }
    }

    suspend fun refreshLibrary() {
        loading = true
        errorMessage = null
        if (source == MusicSource.Netease) {
            if (!session.isLoggedIn) {
                snapshot = NeteaseLibrarySnapshot(emptyList(), emptyList(), emptyList())
                    .withUnifiedFavorites(appContext)
                loading = false
                return
            }
            if (session.profile == null) session.refreshProfile(force = true)
            val userId = session.profile?.userId
            if (userId == null) {
                loading = false
                return
            }
            runCatching { client.snapshot(userId) }
                .onSuccess { fresh ->
                    // ⚠⚠ 自动刷新**不许凭空缩小收藏列表**（2026-10-19 用户报障
                    //   「在 MeloX 喜欢的歌曲，过一段时间就被移除」）。
                    //   上一版（2026-10-06）有两处洞，实测都没兜住：
                    //   ① `snapshot = fresh` 写在守卫**之前** ⇒ 即使守卫生效保住了磁盘缓存，
                    //      这一次的屏幕状态也已经被置成「少歌/空」版本 ⇒ 用户当场看到歌消失，
                    //      下次冷启动重新读到缓存才"回来一部分"，表现为「时不时被移除」；
                    //   ② 守卫条件要求 `likedPlaylistId == null` 才算不可信，但会话半失效时
                    //      `/api/user/playlist` 仍会正常返回「我喜欢的音乐」（它是公开数据），
                    //      于是守卫根本不触发，空/残缺的 ids 直接覆盖缓存。
                    //   ⇒ 现在先对账、再同时落到 UI 与磁盘，并用服务端自报的
                    //     `trackCount` 当裁决器（见 [reconcileLikedSongs]）。
                    val trusted = reconcileLikedSongs(fresh, cache.loadSnapshot(userId))
                    snapshot = trusted
                    cache.saveSnapshot(userId, trusted)
                    // 经典外观专辑/艺人页与 Sonify 共用这条链：两个列表都拉，
                    // 单个失败保留上一份（同账号 retained），不整表清空。
                    runCatching { withContext(Dispatchers.IO) { collectionDetails.savedAlbums() } }
                        .onSuccess { albums ->
                            savedAlbums = albums.map { album ->
                                MusicAlbumSummary(
                                    id = MusicResourceId(MusicSource.Netease, album.id.toString()),
                                    title = album.name,
                                    artworkUrl = album.artworkUrl,
                                    artists = listOf(MusicArtistRef(name = album.artistText)),
                                )
                            }
                        }
                    runCatching { withContext(Dispatchers.IO) { collectionDetails.followedArtists() } }
                        .onSuccess { artists -> followedArtists = artists }
                }
                .onFailure { errorMessage = it.meloXUserMessage("音乐库加载失败") }
        } else {
            if (source == MusicSource.Local) {
                runCatching {
                    withContext(Dispatchers.IO) {
                        val aggregation = provider as? LocalAggregationCapability
                            ?: error("本地音乐库能力不可用")
                        // 全量分页：只取第一页会让本地歌曲页静默截断在 200 首。
                        val tracks = loadAllMusicPages(key = { it.id }) { page ->
                            aggregation.aggregationTracks(page = page, pageSize = 200)
                        }
                        providerAccount = MusicAccountSummary(
                            source = MusicSource.Local,
                            id = "local",
                            displayName = "本地音乐库",
                            subtitle = "本地媒体文件",
                        )
                        snapshot = NeteaseLibrarySnapshot(
                            likedSongs = tracks.map(MeloXLegacyUiBridge::track),
                            playlists = emptyList(),
                            recentSongs = emptyList(),
                            likedPlaylistId = null,
                        ).withUnifiedFavorites(appContext)
                    }
                }.onFailure {
                    providerAccount = null
                    snapshot = null
                    errorMessage = it.meloXUserMessage("本地音乐库加载失败")
                }
                loading = false
                return
            }
            val capability = providerLibrary
            if (capability == null) {
                providerAccount = null
                snapshot = null
                errorMessage = "${source.displayName} 当前没有提供个人音乐库能力"
                loading = false
                return
            }
            runCatching {
                withContext(Dispatchers.IO) {
                    val account = capability.accountSummary()
                    val playlists = if (account != null && provider is PlaylistCapability) {
                        loadAllMusicPages(key = { it.id }) { page -> capability.userPlaylists(page = page, pageSize = 100) }
                    } else {
                        emptyList()
                    }
                    account to playlists
                }
            }.onSuccess { (account, playlists) ->
                providerAccount = account
                snapshot = if (account == null) null else {
                    MeloXLegacyUiBridge.library(playlists).withUnifiedFavorites(appContext)
                }
                val collections = provider as? LibraryCollectionCapability
                if (account != null && collections != null) {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            loadAllMusicPages(key = { it.id }) { page -> collections.savedAlbums(page = page, pageSize = 100) } to
                                loadAllMusicPages(key = { it.id }) { page -> collections.followedArtists(page = page, pageSize = 100) }
                        }
                    }.onSuccess { (albums, artists) ->
                        savedAlbums = albums
                        followedArtists = artists
                    }
                } else {
                    savedAlbums = emptyList()
                    followedArtists = emptyList()
                    // 空态要区分原因：未登录时引导登录，而不是让用户以为数据丢了。
                    errorMessage = if (account == null) {
                        "请先在「音乐服务」中登录 ${source.displayName}，登录后才会显示关注的艺人和收藏的专辑"
                    } else {
                        "${source.displayName} 暂未返回收藏专辑与关注艺人列表"
                    }
                }
            }.onFailure { failure ->
                providerAccount = null
                snapshot = null
                errorMessage = failure.meloXUserMessage("${source.displayName} 音乐库加载失败")
            }
        }
        loading = false
    }

    // —— 歌单管理按域分发（本地/云端/provider/网易云），失败必须可见。
    fun extraFor(playlist: NeteasePlaylistSummary): ClassicExtraPlaylist? =
        extraPlaylists.firstOrNull {
            it.summary.id == playlist.id && it.summary.name == playlist.name &&
                (it.cloudId != null || it.localKey != null)
        } ?: selectedExtra?.takeIf { it.summary.id == playlist.id }

    fun domainLabelFor(playlist: NeteasePlaylistSummary): String =
        extraFor(playlist)?.domainLabel ?: when {
            playlist.isMeloXLocal -> "本地"
            playlist.providerPlaylist != null ->
                playlist.providerPlaylist.id.sourceId.displayName
            else -> "网易云"
        }

    // 能力门控前置：不支持的域在打开表单前就说明，不让用户填完才报错。
    // 网易云在线歌单没有可用的重命名接口 ⇒ 不给重命名入口（删除/退订仍可）。
    fun renameUnsupportedReason(playlist: NeteasePlaylistSummary): String? {
        val extra = extraFor(playlist)
        return when {
            extra != null -> null
            playlist.isMeloXLocal -> "Lyra「我喜欢」不能重命名"
            playlist.providerPlaylist != null -> {
                val backing = playlist.providerPlaylist
                val sync = runCatching {
                    MeloXMusicProviders.create(appContext)[backing.id.sourceId]
                }.getOrNull() as? PlaylistSyncCapability
                if (sync == null) "${backing.id.sourceId.displayName} 不支持重命名歌单" else null
            }
            else -> "网易云歌单暂不支持在 Lyra 内重命名"
        }
    }

    /** 在线新建是否可用；null 表示可用，否则是打开表单前要说明的原因。 */
    fun onlineCreateUnsupportedReason(): String? = when {
        source == MusicSource.Netease ->
            if (session.isLoggedIn) null else "请先登录网易云再新建在线歌单"
        provider is PlaylistSyncCapability -> null
        else -> "${source.displayName} 不支持新建在线歌单，可新建本地歌单"
    }

    fun validatePlaylistName(name: String): String? = when {
        name.isBlank() -> "歌单名称不能为空"
        name.length > 40 -> "歌单名称不能超过 40 个字符（当前 ${name.length} 个）"
        else -> null
    }

    suspend fun deletePlaylistByDomain(playlist: NeteasePlaylistSummary) {
        val extra = extraFor(playlist)
        withContext(Dispatchers.IO) {
            when {
                extra?.cloudId != null -> {
                    if (!WebDavCloudPlaylistsStore.delete(appContext, extra.cloudId)) {
                        error("云端歌单删除失败")
                    }
                }
                extra?.localKey != null -> LocalProvider(appContext).deletePlaylist(
                    com.lladlam.melox.core.music.model.MusicPlaylistSummary(
                        id = MusicResourceId(MusicSource.Local, extra.localKey),
                        title = playlist.name,
                        trackCount = playlist.trackCount,
                    ),
                )
                playlist.isMeloXLocal -> error("Lyra「我喜欢」不能在这里删除")
                playlist.id == snapshot?.likedPlaylistId ->
                    error("「我喜欢的音乐」是系统歌单，无法删除")
                playlist.providerPlaylist != null -> {
                    val backing = playlist.providerPlaylist
                    val sync = MeloXMusicProviders.create(appContext)[backing.id.sourceId]
                        as? PlaylistSyncCapability
                        ?: error("${backing.id.sourceId.displayName} 不支持删除歌单")
                    if (!sync.canDeletePlaylists) {
                        error("${backing.id.sourceId.displayName} 不支持删除歌单")
                    }
                    sync.deletePlaylist(backing)
                }
                playlist.id > 0L -> {
                    val uid = session.profile?.userId
                    if (uid == null || playlist.creatorUserId == null ||
                        playlist.creatorUserId == uid
                    ) {
                        playlistOperations.deletePlaylist(playlist.id)
                    } else {
                        playlistOperations.setPlaylistSubscribed(playlist.id, false)
                    }
                }
                else -> error("该歌单不支持删除")
            }
        }
        extraRevision++
        refreshLibrary()
    }

    suspend fun renamePlaylistByDomain(playlist: NeteasePlaylistSummary, name: String) {
        val extra = extraFor(playlist)
        withContext(Dispatchers.IO) {
            when {
                extra?.cloudId != null -> {
                    if (!WebDavCloudPlaylistsStore.rename(appContext, extra.cloudId, name)) {
                        error("云端歌单重命名失败")
                    }
                }
                extra?.localKey != null -> LocalProvider(appContext).renamePlaylist(
                    com.lladlam.melox.core.music.model.MusicPlaylistSummary(
                        id = MusicResourceId(MusicSource.Local, extra.localKey),
                        title = playlist.name,
                        trackCount = playlist.trackCount,
                    ),
                    name,
                )
                playlist.providerPlaylist != null -> {
                    val backing = playlist.providerPlaylist
                    val sync = MeloXMusicProviders.create(appContext)[backing.id.sourceId]
                        as? PlaylistSyncCapability
                        ?: error("${backing.id.sourceId.displayName} 不支持重命名歌单")
                    sync.renamePlaylist(backing, name)
                }
                playlist.isMeloXLocal -> error("Lyra「我喜欢」不能重命名")
                else -> error("网易云歌单暂不支持在 Lyra 内重命名")
            }
        }
        extraRevision++
        refreshLibrary()
    }

    suspend fun createPlaylistByDomain(name: String, online: Boolean) {
        withContext(Dispatchers.IO) {
            if (!online) {
                LocalProvider(appContext).createPlaylist(name)
            } else if (source == MusicSource.Netease) {
                if (!session.isLoggedIn) error("请先登录网易云")
                playlistOperations.createPlaylist(name, privatePlaylist = false)
            } else {
                val sync = provider as? PlaylistSyncCapability
                    ?: error("${source.displayName} 不支持新建在线歌单")
                sync.createPlaylist(name)
            }
        }
        extraRevision++
        refreshLibrary()
    }

    fun removeExtraTrack(extra: ClassicExtraPlaylist, song: SearchSong) {
        scope.launch {
            val failure = runCatching {
                withContext(Dispatchers.IO) {
                    when {
                        extra.cloudId != null -> {
                            val stableKey = song.providerTrack?.let {
                                WebDavLyraCodec.stableKeyOf(it)
                            } ?: WebDavLyraCodec.stableKeyOf("netease", song.id.toString())
                            if (!WebDavCloudPlaylistsStore.removeTrack(
                                    appContext, extra.cloudId, stableKey,
                                )
                            ) {
                                error("云端歌单移除歌曲失败")
                            }
                        }
                        extra.localKey != null -> {
                            val track = song.providerTrack
                                ?: error("这首歌没有本地曲目记录，无法移除")
                            LocalProvider(appContext).removeTrackFromPlaylist(
                                track,
                                com.lladlam.melox.core.music.model.MusicPlaylistSummary(
                                    id = MusicResourceId(MusicSource.Local, extra.localKey),
                                    title = extra.summary.name,
                                    trackCount = extra.summary.trackCount,
                                ),
                            )
                        }
                        else -> error("该歌单不支持移除歌曲")
                    }
                }
            }.exceptionOrNull()
            if (failure != null) {
                val message = failure.meloXUserMessage("移除失败")
                errorMessage = message
                MeloXToast.show(context, message)
            } else {
                val remaining = extra.songs.filterNot { it.id == song.id }
                val removedCount = extra.songs.size - remaining.size
                val updated = extra.copy(
                    summary = extra.summary.copy(
                        trackCount = (extra.summary.trackCount - removedCount).coerceAtLeast(0),
                    ),
                    songs = remaining,
                )
                selectedExtra = updated
                selectedPlaylist = updated.summary
                extraRevision++
            }
        }
    }

    val youtubeSessionRevision by YouTubeSessionStore.revision.collectAsStateWithLifecycle()
    var loadedYoutubeRevision by rememberRetainedPageState(source, accountKey) { mutableStateOf<Long?>(null) }
    LaunchedEffect(source, accountKey, session.cookie, session.profile?.userId, youtubeSessionRevision.takeIf { source == MusicSource.YouTubeMusic }) {
        if (source == MusicSource.Netease) {
            val userId = session.profile?.userId
            if (userId == null) {
                if (MeloXUnifiedFavorites.enabled(appContext)) {
                    snapshot = NeteaseLibrarySnapshot(emptyList(), emptyList(), emptyList())
                        .withUnifiedFavorites(appContext)
                }
                loading = false
                return@LaunchedEffect
            }
            cache.loadSnapshot(userId)?.let { snapshot = it.withUnifiedFavorites(appContext) }
            if (snapshot == null || NeteaseLibraryCache.beginLibraryColdStartRefresh(userId, cache.cacheDir)) {
                refreshLibrary()
            }
        } else if (snapshot == null || (source == MusicSource.YouTubeMusic && loadedYoutubeRevision != youtubeSessionRevision)) {
            refreshLibrary()
            if (errorMessage == null) loadedYoutubeRevision = youtubeSessionRevision
        }
    }

    // The app-owned playlist can change from any source's song menu. Refresh
    // the injected Library row and its count without a network round trip.
    val unifiedFavoritesRevision = MeloXUnifiedFavorites.revision
    LaunchedEffect(unifiedFavoritesRevision, source) {
        val base = snapshot ?: if (source == MusicSource.Netease && !session.isLoggedIn) {
            NeteaseLibrarySnapshot(emptyList(), emptyList(), emptyList())
        } else {
            null
        }
        snapshot = base?.withUnifiedFavorites(appContext)
    }

    LaunchedEffect(source, selectedPage) {
        if (forcedPageName == null && MeloXSettingsRuntime.rememberLibraryPage) {
            MeloXSettingsPreferences.setString(appContext, libraryPagePreferenceKey, selectedPage.name)
        }
    }

    // 经典专辑/艺人只在 refreshLibrary 里填充；快照命中新鲜缓存时冷启动
    // 不刷新，两页会恒空且空态无重试。进入这两页且两表皆空时补拉一次
    // （attempted 防真空账号反复请求；下拉刷新仍可手动重试）。
    LaunchedEffect(selectedPage, source, accountKey, sonifyAppearance, loading) {
        if (!sonifyAppearance &&
            (selectedPage == MeloXLibraryPage.Albums ||
                selectedPage == MeloXLibraryPage.Artists) &&
            savedAlbums.isEmpty() && followedArtists.isEmpty() &&
            !collectionsLoadAttempted && !loading
        ) {
            collectionsLoadAttempted = true
            refreshLibrary()
        }
    }

    LaunchedEffect(
        source,
        MeloXSettingsRuntime.podcastsEnabled,
        MeloXSettingsRuntime.listeningHistoryEnabled,
        MeloXSettingsRuntime.cloudMusicEnabled,
        MeloXSettingsRuntime.downloadsEnabled,
    ) {
        if (forcedPageName == null && !selectedPage.isEnabled(source, provider)) {
            selectedPage = if (source == MusicSource.Netease || source == MusicSource.Local) MeloXLibraryPage.Songs else MeloXLibraryPage.Playlists
        }
    }

    BackHandler(enabled = playlistBackEnabled && selectedPlaylist != null) {
        selectedPlaylist = null
    }
    BackHandler(enabled = selectedAlbum != null) { selectedAlbum = null }
    BackHandler(enabled = selectedArtist != null) { selectedArtist = null }

    // Sonify 版音乐库恒有本地区五条（我喜欢/歌曲/艺人/歌单/最近播放），
    // 未登录也照常显示，所以登录占位只在传统外观下拦截。
    // 强制页（Downloads tab / 工具页）是本机数据，未登录也必须直达：
    // 登录门控在这里拦截会让下载页在经典外观下变成登录页（与 Sonify 不一致）。
    val forcedDownloads = forcedPageName == MeloXLibraryPage.Downloads.name
    if (!forcedDownloads && !sonifyAppearance && source == MusicSource.Netease && !session.isLoggedIn && !MeloXUnifiedFavorites.enabled(appContext)) {
        MeloXLibraryLoginUnavailable(onLogin, source)
        return
    }
    // 未登录门控：provider 无账号时直接给登录入口。旧条件要求
    // errorMessage == null，但 refreshLibrary 未登录时必写 errorMessage，
    // 门控永远不成立，用户只看到报错 + 重新加载的死胡同。
    if (!forcedDownloads && !sonifyAppearance && source != MusicSource.Netease && source != MusicSource.Local &&
        !loading && providerAccount == null && snapshot == null
    ) {
        MeloXLibraryLoginUnavailable(onLogin, source)
        return
    }
    val splitPlaylistDetail = LocalMeloXListDetail.current && !LocalMeloXInDetailPane.current
    // Keep the outgoing destination alive until the page container disposes it.
    val selection = Triple(selectedPlaylist, selectedAlbum, selectedArtist)
    val detailOpen = selectedPlaylist != null || selectedAlbum != null || selectedArtist != null || showLocalRecommendations
    var retainedSelection by remember(source, accountKey) { mutableStateOf(selection) }
    var retainedRecommendations by remember(source, accountKey) { mutableStateOf(showLocalRecommendations) }
    androidx.compose.runtime.SideEffect {
        if (detailOpen) {
            retainedSelection = selection
            retainedRecommendations = showLocalRecommendations
        }
    }
    val (detailPlaylist, detailAlbum, detailArtist) = if (detailOpen) selection else retainedSelection
    val detailRecommendations = if (detailOpen) showLocalRecommendations else retainedRecommendations
    PullToRefreshBox(
        isRefreshing = loading && snapshot != null,
        onRefresh = { scope.launch { refreshLibrary() } },
        modifier = Modifier.fillMaxSize(),
    ) {
      SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
          val sharedScope = this

        AnimatedContent(
            targetState = selectedPlaylist.takeUnless { splitPlaylistDetail },
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                (fadeIn(tween(MeloXMotion.ContentEnterMillis, easing = FastOutSlowInEasing)) togetherWith
                    fadeOut(tween(MeloXMotion.ContentExitMillis, easing = FastOutSlowInEasing))).apply {
                    targetContentZIndex = if (targetState != null) 2f else 0f
                }
            },
            contentKey = { playlist ->
                playlist?.let { "${domainLabelFor(it)}:${it.id}" } ?: "none"
            },
            label = "library-playlist-detail-transition",
        ) { targetPlaylist ->
            val playlistTransitionVisibilityScope = this
            if (targetPlaylist != null) {
                MeloXPlaylistDetailScreen(
                    initialPlaylist = targetPlaylist,
                    client = client,
                    onBack = { selectedPlaylist = null },
                    sharedTransitionScope = sharedScope,
                    animatedVisibilityScope = playlistTransitionVisibilityScope,
                    onModalVisibilityChanged = onModalVisibilityChanged,
                    onLibraryChanged = { scope.launch { refreshLibrary() } },
                    likedPlaylistId = snapshot?.likedPlaylistId,
                    providedSongs = selectedExtra?.takeIf {
                        it.summary.id == targetPlaylist.id
                    }?.songs,
                    domainLabel = domainLabelFor(targetPlaylist),
                    isNeteasePlaylist = selectedExtra == null &&
                        !targetPlaylist.isMeloXLocal &&
                        targetPlaylist.providerPlaylist == null &&
                        targetPlaylist.id > 0L,
                    onRemoveFromPlaylist = selectedExtra?.takeIf {
                        it.summary.id == targetPlaylist.id
                    }?.let { extra -> { song: SearchSong -> removeExtraTrack(extra, song) } },
                    onSongLikeChanged = { song, liked ->
                        val current = snapshot ?: return@MeloXPlaylistDetailScreen
                        val updated = current.withSongLiked(song, liked)
                        snapshot = updated
                        session.profile?.userId?.let { userId ->
                            scope.launch { cache.saveSnapshot(userId, updated) }
                        }
                    },
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        // ⚠ 稳定值：可见式 `statusBarsPadding()` 在沉浸切换时会 0↔真实高度跳。
                        // Sonify 的 Title 自己消费状态栏（大标题 spacer），这里不能再叠一层。
                        .padding(top = if (sonifyAppearance) 0.dp else rememberMeloXStableStatusBarHeight())
                        .padding(horizontal = if (window.supportsTwoPane) window.gutter else 0.dp),
                ) {
                    if (sonifyAppearance) {
                        SonifyLibraryHost(
                            source = source,
                            session = session,
                            snapshot = snapshot,
                            providerAlbums = savedAlbums,
                            providerArtists = followedArtists,
                            onlineAvailable = source != MusicSource.Local &&
                                if (source == MusicSource.Netease) {
                                    session.isLoggedIn
                                } else {
                                    providerAccount != null
                                },
                            loading = loading,
                            errorMessage = errorMessage,
                            onRefresh = { scope.launch { refreshLibrary() } },
                            onOpenSettings = onOpenSettings,
                            onLogin = onLogin,
                            forcedPageName = forcedPageName,
                            playlistBackEnabled = playlistBackEnabled,
                            onModalVisibilityChanged = onModalVisibilityChanged,
                        )
                        return@Column
                    }
                    MeloXIosTopBar(
                        title = stringResource(R.string.tab_library),
                    )
                    MeloXLibrarySegmentedPicker(
                        selected = selectedPage,
                        onSelected = { selectedPage = it },
                        source = source,
                        forcedPageName = forcedPageName,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                    // 网易云未登录但本地收藏可用时，库照常展示，同时给真实登录入口，
                    // 不能让用户以为在线歌单丢了。
                    if (source == MusicSource.Netease && !session.isLoggedIn) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "未登录网易云：仅显示本地内容，登录后显示在线歌单",
                                modifier = Modifier.weight(1f),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onBackground.copy(alpha = .55f),
                            )
                            if (onLogin != null) {
                                Text(
                                    stringResource(R.string.app_login_netease),
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable { onLogin() }
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }

                    if (selectedPage.supportsLibrarySearch) {
                        MeloXLibrarySearchField(
                            query = librarySearchQuery,
                            onQueryChange = { librarySearchQuery = it },
                            modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 6.dp),
                        )
                    }

                    // 下载页读本机 store，与在线快照无关：未登录/加载失败时
                    // 不能被整页错误或转圈拦截（强制 Downloads 入口尤其如此）。
                    if (selectedPage != MeloXLibraryPage.Downloads &&
                        errorMessage != null && snapshot == null
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = errorMessage.orEmpty(),
                                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.55f),
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    text = stringResource(R.string.library_reload),
                                    modifier = Modifier
                                        .padding(top = 12.dp)
                                        .clip(RoundedCornerShape(18.dp))
                                        .clickable { scope.launch { refreshLibrary() } }
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    } else if (selectedPage != MeloXLibraryPage.Downloads &&
                        loading && snapshot == null
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else {
                        val data = snapshot ?: NeteaseLibrarySnapshot(emptyList(), emptyList(), emptyList())
                        val libraryQuery = librarySearchQuery.trim()
                        val filteredLikedSongs = remember(data.likedSongs, libraryQuery) {
                            data.likedSongs.filter { song ->
                                librarySearchMatches(
                                    libraryQuery,
                                    song.name,
                                    song.artists,
                                    song.album,
                                )
                            }
                        }
                        val filteredRecentSongs = remember(data.recentSongs, libraryQuery) {
                            data.recentSongs.filter { song ->
                                librarySearchMatches(
                                    libraryQuery,
                                    song.name,
                                    song.artists,
                                    song.album,
                                )
                            }
                        }
                        val filteredPlaylists = remember(data.playlists, extraPlaylists, libraryQuery) {
                            val online = data.playlists.filter { playlist ->
                                librarySearchMatches(
                                    libraryQuery,
                                    playlist.name,
                                    playlist.creatorName,
                                    playlist.description,
                                    playlist.providerPlaylist?.description,
                                )
                            }
                            val extras = extraPlaylists
                                .filter { extra ->
                                    librarySearchMatches(
                                        libraryQuery, extra.summary.name, extra.domainLabel,
                                    )
                                }
                                .map { it.summary }
                            // 本地/云端歌单与在线歌单同列，靠域徽标区分。
                            online + extras
                        }
                        // 历史页：本地记录 + 服务端最近播放经 mergedDisplayEntries
                        // 合并，删除墓碑压住服务端副本。
                        val recentRevision = MeloXRecentPlayStore.revision
                        val mergedRecentSongs by produceState(
                            initialValue = emptyList<SearchSong>(),
                            data.recentSongs, recentRevision, accountKey, source,
                        ) {
                            value = withContext(Dispatchers.IO) {
                                val serverEntries = if (source == MusicSource.Netease) {
                                    data.recentSongs.mapIndexed { index, song ->
                                        MeloXRecentPlayStore.Entry(
                                            mediaId = song.id.toString(),
                                            sourceValue = "netease",
                                            resourceId = song.id.toString(),
                                            title = song.name,
                                            artist = song.artists,
                                            album = song.album,
                                            artworkUrl = song.artworkUrl,
                                            durationMs = song.durationMs,
                                            standardJson = null,
                                            playedAtMs = 1L + (data.recentSongs.size - index),
                                        )
                                    }
                                } else {
                                    emptyList()
                                }
                                MeloXRecentPlayStore.mergedDisplayEntries(appContext, serverEntries)
                                    .mapNotNull {
                                        it.toMusicTrack()?.let(MeloXLegacyUiBridge::track)
                                    }
                            }
                        }
                        val filteredMergedRecentSongs = remember(mergedRecentSongs, libraryQuery) {
                            mergedRecentSongs.filter { song ->
                                librarySearchMatches(
                                    libraryQuery, song.name, song.artists, song.album,
                                )
                            }
                        }
                        val filteredSavedAlbums = remember(savedAlbums, libraryQuery) {
                            savedAlbums.filter { album ->
                                librarySearchMatches(
                                    libraryQuery,
                                    album.title,
                                    album.artists.joinToString(" / ") { it.name },
                                )
                            }
                        }
                        val filteredFollowedArtists = remember(followedArtists, libraryQuery) {
                            followedArtists.filter { artist ->
                                librarySearchMatches(
                                    libraryQuery,
                                    artist.name,
                                    artist.description,
                                )
                            }
                        }
                        when (selectedPage) {
                            MeloXLibraryPage.Songs -> MeloXLibrarySongsPage(
                                songs = filteredLikedSongs,
                                onPlay = { index, song ->
                                    PlaybackCommands.playQueue(
                                        context = context,
                                        songs = filteredLikedSongs.rotatedAtClassic(index),
                                        selectedSongId = song.id,
                                        onFailure = { errorMessage = it.meloXUserMessage("播放失败") },
                                    )
                                },
                                onPlayAll = {
                                    PlaybackCommands.playAll(
                                        context = context,
                                        songs = filteredLikedSongs,
                                        onFailure = { errorMessage = it.meloXUserMessage("播放失败") },
                                    )
                                },
                                // 无系统喜欢歌单 id 时心动模式无从启动，不给死入口。
                                onHeartMode = if (source == MusicSource.Netease &&
                                    data.likedPlaylistId != null && data.likedSongs.isNotEmpty()
                                ) {
                                    {
                                        val seed = data.likedSongs.randomOrNull()
                                        val playlistId = data.likedPlaylistId
                                        if (seed != null && playlistId != null) scope.launch {
                                            runCatching { client.intelligenceModeSongs(seed.id, playlistId) }
                                                .onSuccess { songs -> PlaybackCommands.playAll(context, songs, heartMode = true) }
                                                .onFailure { errorMessage = it.meloXUserMessage("无法启动心动模式") }
                                        }
                                    }
                                } else null,
                            )

                            MeloXLibraryPage.Playlists -> MeloXLibraryPlaylistsPage(
                                playlists = filteredPlaylists,
                                localRecommendations = localRecommendations,
                                onLocalRecommendationsClick = {
                                    onDetailSelected()
                                    selectedPlaylist = null
                                    selectedAlbum = null
                                    selectedArtist = null
                                    showLocalRecommendations = true
                                },
                                onPlaylistClick = {
                                    onDetailSelected()
                                    selectedAlbum = null
                                    selectedArtist = null
                                    showLocalRecommendations = false
                                    selectedExtra = extraFor(it)
                                    selectedPlaylist = it
                                },
                                domainLabelFor = { domainLabelFor(it) },
                                onManagePlaylist = { target ->
                                    val unsupported = renameUnsupportedReason(target)
                                    if (unsupported != null) {
                                        MeloXToast.show(context, unsupported)
                                    } else {
                                        renamingPlaylist = target
                                        renameName = target.name
                                        manageError = null
                                    }
                                },
                                onCreatePlaylist = {
                                    createName = ""
                                    createOnline = false
                                    manageError = null
                                    showCreatePlaylist = true
                                },
                                // ★ 歌单删除 / 取消收藏（2026-10-07 修复「收藏的歌单删不掉」）：
                                //   资料库歌单列表来自 `/api/user/playlist`，只含两类内容 ——
                                //     ① 系统歌单「我喜欢的音乐」：网易云不允许删除或取关 ⇒ 直接提示，不发请求
                                //     ② 用户自创歌单：必须用 `/api/playlist/delete` 真正删除
                                //   此前一律调 `setPlaylistSubscribed(false)`（订阅 / 取消订阅**别人的**
                                //   歌单），对上面两类都是无效操作 ⇒ 点了没反应。
                                // 删除按域分发且先确认：provider 歌单走该
                                // provider 的 PlaylistSyncCapability，绝不拿
                                // 负哈希 id 调网易云接口；本地/云端走各自 store。
                                onRemovePlaylist = { target ->
                                    manageError = null
                                    val isUnsubscribe = target.providerPlaylist == null &&
                                        !target.isMeloXLocal && extraFor(target) == null &&
                                        target.creatorUserId != null &&
                                        session.profile?.userId != null &&
                                        target.creatorUserId != session.profile?.userId
                                    if (isUnsubscribe) {
                                        // Reversible (re-subscribe exists): no confirm,
                                        // undo snackbar instead.
                                        scope.launch {
                                            runCatching { deletePlaylistByDomain(target) }
                                                .onSuccess {
                                                    MeloXUndoSnackbar.show(
                                                        "已取消收藏「${target.name}」",
                                                    ) {
                                                        scope.launch {
                                                            runCatching {
                                                                playlistOperations
                                                                    .setPlaylistSubscribed(target.id, true)
                                                            }.onSuccess { refreshLibrary() }
                                                                .onFailure {
                                                                    MeloXToast.show(
                                                                        context,
                                                                        it.meloXUserMessage("恢复收藏失败"),
                                                                    )
                                                                }
                                                        }
                                                    }
                                                }
                                                .onFailure {
                                                    MeloXToast.show(
                                                        context, it.meloXUserMessage("取消收藏失败"),
                                                    )
                                                }
                                        }
                                    } else {
                                        pendingDeletePlaylist = target
                                    }
                                },
                                likedPlaylistId = snapshot?.likedPlaylistId,
                                listState = playlistListState,
                                sharedTransitionScope = sharedScope,
                                animatedVisibilityScope = playlistTransitionVisibilityScope,
                            )

                            MeloXLibraryPage.Podcasts -> MeloXPodcastScreen(subscriptionsOnly = true)

                            MeloXLibraryPage.Cloud -> Box(
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                            ) {
                                MeloXCloudMusicScreen(embedded = true)
                            }

                            MeloXLibraryPage.History -> MeloXLibrarySongsPage(
                                songs = filteredMergedRecentSongs,
                                onPlay = { index, song ->
                                    PlaybackCommands.playQueue(
                                        context = context,
                                        songs = filteredMergedRecentSongs.rotatedAtClassic(index),
                                        selectedSongId = song.id,
                                        onFailure = { errorMessage = it.meloXUserMessage("播放失败") },
                                    )
                                },
                                onPlayAll = {
                                    PlaybackCommands.playAll(
                                        context = context,
                                        songs = filteredMergedRecentSongs,
                                        onFailure = { errorMessage = it.meloXUserMessage("播放失败") },
                                    )
                                },
                            )

                            MeloXLibraryPage.Downloads -> MeloXLibraryDownloadsPage(downloadStore)

                            MeloXLibraryPage.Albums -> MeloXLibraryCoverListPage(
                                rows = filteredSavedAlbums.map { album ->
                                    MeloXLibraryCoverRow(
                                        key = album.id.value,
                                        title = album.title,
                                        subtitle = album.artists.joinToString(" / ") { it.name }
                                            .ifBlank { album.id.sourceId.displayName },
                                        artworkUrl = album.artworkUrl,
                                    )
                                },
                                emptyRes = R.string.library_no_albums,
                                onClick = { index ->
                                    onDetailSelected()
                                    selectedPlaylist = null
                                    selectedArtist = null
                                    showLocalRecommendations = false
                                    selectedAlbum = filteredSavedAlbums.getOrNull(index)
                                },
                            )

                            MeloXLibraryPage.Artists -> MeloXLibraryCoverListPage(
                                rows = filteredFollowedArtists.map { artist ->
                                    MeloXLibraryCoverRow(
                                        key = artist.id.value,
                                        title = artist.name,
                                        subtitle = artist.description?.takeIf { it.isNotBlank() }
                                            ?: artist.id.sourceId.displayName,
                                        artworkUrl = artist.artworkUrl,
                                    )
                                },
                                emptyRes = R.string.library_no_artists,
                                onClick = { index ->
                                    onDetailSelected()
                                    selectedPlaylist = null
                                    selectedAlbum = null
                                    showLocalRecommendations = false
                                    selectedArtist = filteredFollowedArtists.getOrNull(index)
                                },
                            )
                        }
                    }
                }
        }
      }
    }
    }
    MeloXInterruptiblePage(
        visible = (splitPlaylistDetail && selectedPlaylist != null) || selectedAlbum != null || selectedArtist != null || showLocalRecommendations,
        onBack = {
            when {
                selectedArtist != null -> selectedArtist = null
                selectedAlbum != null -> selectedAlbum = null
                selectedPlaylist != null -> selectedPlaylist = null
                else -> showLocalRecommendations = false
            }
        },
    ) {
        when {
            splitPlaylistDetail && detailPlaylist != null && detailAlbum == null && detailArtist == null -> {
                val playlist = detailPlaylist
                key(playlist.id) {
                SharedTransitionLayout(Modifier.fillMaxSize()) {
                    AnimatedVisibility(visible = true) {
                        MeloXPlaylistDetailScreen(
                            initialPlaylist = playlist,
                            client = client,
                            onBack = { selectedPlaylist = null },
                            sharedTransitionScope = this@SharedTransitionLayout,
                            animatedVisibilityScope = this,
                            onModalVisibilityChanged = onModalVisibilityChanged,
                            onLibraryChanged = { scope.launch { refreshLibrary() } },
                            likedPlaylistId = snapshot?.likedPlaylistId,
                            providedSongs = selectedExtra?.takeIf {
                                it.summary.id == playlist.id
                            }?.songs,
                            domainLabel = domainLabelFor(playlist),
                            isNeteasePlaylist = selectedExtra == null &&
                                !playlist.isMeloXLocal &&
                                playlist.providerPlaylist == null &&
                                playlist.id > 0L,
                            onRemoveFromPlaylist = selectedExtra?.takeIf {
                                it.summary.id == playlist.id
                            }?.let { extra ->
                                { song: SearchSong -> removeExtraTrack(extra, song) }
                            },
                            onSongLikeChanged = { song, liked ->
                                val current = snapshot ?: return@MeloXPlaylistDetailScreen
                                val updated = current.withSongLiked(song, liked)
                                snapshot = updated
                                session.profile?.userId?.let { userId ->
                                    scope.launch { cache.saveSnapshot(userId, updated) }
                                }
                            },
                        )
                    }
                }
                }
            }
            detailAlbum != null -> MeloXUnifiedProviderAlbumDetailScreen(
                album = detailAlbum, onBack = { selectedAlbum = null },
            )
            detailArtist != null -> MeloXProviderArtistDetailScreen(
                artist = detailArtist, onBack = { selectedArtist = null },
            )
            detailRecommendations -> LocalRecommendationPlaylistScreen(onBack = { showLocalRecommendations = false })
        }
    }
    // —— 歌单管理对话框：删除确认 / 重命名 / 新建（按域分发，失败留在对话框）。
    pendingDeletePlaylist?.let { target ->
        MeloXGlassConfirmDialog(
            title = "删除歌单",
            body = "确定删除${domainLabelFor(target)}歌单「${target.name}」吗？此操作不可撤销。",
            confirmLabel = "删除",
            destructive = true,
            busy = manageBusy,
            busyLabel = "删除中…",
            error = manageError,
            onConfirm = {
                manageBusy = true
                scope.launch {
                    runCatching { deletePlaylistByDomain(target) }
                        // List visibly updates; no success toast, and no undo
                        // (deleted playlists have no restore API).
                        .onSuccess { pendingDeletePlaylist = null }
                        .onFailure { manageError = it.meloXUserMessage("删除歌单失败") }
                    manageBusy = false
                }
            },
            onDismiss = { if (!manageBusy) pendingDeletePlaylist = null },
        )
    }
    renamingPlaylist?.let { target ->
        val duplicate = renameName.trim().isNotEmpty() &&
            (data0PlaylistsNames(extraPlaylists, snapshot)).any {
                it.equals(renameName.trim(), ignoreCase = true) &&
                    !it.equals(target.name, ignoreCase = true)
            }
        MeloXGlassConfirmDialog(
            title = "重命名歌单",
            confirmLabel = "确定",
            busy = manageBusy,
            busyLabel = "保存中…",
            error = manageError,
            onConfirm = {
                val name = renameName.trim()
                val invalid = validatePlaylistName(name)
                if (invalid != null) {
                    manageError = invalid
                } else {
                    manageBusy = true
                    scope.launch {
                        runCatching { renamePlaylistByDomain(target, name) }
                            .onSuccess { renamingPlaylist = null }
                            .onFailure { manageError = it.meloXUserMessage("重命名失败") }
                        manageBusy = false
                    }
                }
            },
            onDismiss = { if (!manageBusy) renamingPlaylist = null },
            extraContent = {
                Spacer(Modifier.height(8.dp))
                Text(
                    "${domainLabelFor(target)} · ${target.name}",
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = .6f),
                    fontSize = 13.sp,
                )
                MeloXGlassTextField(
                    value = renameName,
                    onValueChange = { renameName = it; manageError = null },
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    placeholder = { Text("歌单名称") },
                )
                if (duplicate) {
                    MeloXInlineMessageText(
                        MeloXInlineMessage.info(
                            "已有同名歌单，改名后将出现同名歌单（靠域徽标区分）。",
                        ),
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            },
        )
    }
    if (showCreatePlaylist) {
        val duplicate = createName.trim().isNotEmpty() &&
            data0PlaylistsNames(extraPlaylists, snapshot).any {
                it.equals(createName.trim(), ignoreCase = true)
            }
        val onlineUnsupported = onlineCreateUnsupportedReason()
        MeloXGlassConfirmDialog(
            title = "新建歌单",
            confirmLabel = "创建",
            busy = manageBusy,
            busyLabel = "创建中…",
            error = manageError,
            onConfirm = {
                val name = createName.trim()
                val invalid = validatePlaylistName(name)
                if (invalid != null) {
                    manageError = invalid
                } else {
                    manageBusy = true
                    scope.launch {
                        runCatching {
                            createPlaylistByDomain(
                                name, createOnline && onlineCreateUnsupportedReason() == null,
                            )
                        }
                            // New playlist appears in the list; no success toast.
                            .onSuccess { showCreatePlaylist = false }
                            .onFailure { manageError = it.meloXUserMessage("新建歌单失败") }
                        manageBusy = false
                    }
                }
            },
            onDismiss = { if (!manageBusy) showCreatePlaylist = false },
            extraContent = {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MeloXGlassButton(
                        onClick = { createOnline = false },
                        style = if (!createOnline) {
                            MeloXGlassButtonStyle.Bordered
                        } else {
                            MeloXGlassButtonStyle.Plain
                        },
                    ) {
                        if (!createOnline) {
                            MeloXSymbolIcon(MeloXSymbol.Check, Modifier.size(16.dp), MeloXBrandRed, iconSize = 14.sp)
                            Spacer(Modifier.width(4.dp))
                        }
                        Text("本地歌单", fontSize = 14.sp, fontWeight = if (!createOnline) FontWeight.SemiBold else null)
                    }
                    MeloXGlassButton(
                        onClick = { createOnline = true },
                        enabled = onlineUnsupported == null,
                        style = if (createOnline && onlineUnsupported == null) {
                            MeloXGlassButtonStyle.Bordered
                        } else {
                            MeloXGlassButtonStyle.Plain
                        },
                    ) {
                        if (createOnline && onlineUnsupported == null) {
                            MeloXSymbolIcon(MeloXSymbol.Check, Modifier.size(16.dp), MeloXBrandRed, iconSize = 14.sp)
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(
                            "${source.displayName} 在线歌单",
                            fontSize = 14.sp,
                            fontWeight = if (createOnline && onlineUnsupported == null) FontWeight.SemiBold else null,
                        )
                    }
                }
                Text(
                    when {
                        onlineUnsupported != null -> onlineUnsupported
                        createOnline -> "将在 ${source.displayName} 创建，不会改建本地歌单。"
                        else -> "本地歌单只保存在本机，不会同步到云端。"
                    },
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = .6f),
                    modifier = Modifier.padding(top = 8.dp),
                )
                MeloXGlassTextField(
                    value = createName,
                    onValueChange = { createName = it; manageError = null },
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    placeholder = { Text("歌单名称") },
                )
                if (duplicate) {
                    MeloXInlineMessageText(
                        MeloXInlineMessage.info(
                            "已有同名歌单，创建后将出现同名歌单（靠域徽标区分）。",
                        ),
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            },
        )
    }
}

private fun data0PlaylistsNames(
    extras: List<ClassicExtraPlaylist>,
    snapshot: NeteaseLibrarySnapshot?,
): List<String> = extras.map { it.summary.name } + snapshot?.playlists.orEmpty().map { it.name }

private enum class MeloXDownloadsPage { Root, Active, Playlists, PlaylistDetail }
private enum class MeloXLocalBrowseMode(val title: String) {
    Songs("歌曲"), Artists("艺术家"), Albums("专辑"), Folders("文件夹")
}

@Composable
private fun MeloXRowMoreButton(onClick: () -> Unit) {
    Box(
        Modifier
            .size(38.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClickLabel = stringResource(R.string.action_more),
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        MeloXSymbolIcon(
            MeloXSymbol.MoreVertical,
            Modifier.size(20.dp),
            MaterialTheme.colorScheme.onBackground.copy(alpha = .45f),
            iconSize = 20.sp,
            contentDescription = stringResource(R.string.action_more),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MeloXLibraryDownloadsPage(downloads: MeloXDownloadStore) {
    val context = LocalContext.current
    val providerDownloads = remember(context) { MeloXProviderDownloadStore.get(context) }
    var page by rememberSaveable { mutableStateOf(MeloXDownloadsPage.Root) }
    var selectedPlaylistId by rememberSaveable { mutableStateOf<Long?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var actionSong by remember { mutableStateOf<SearchSong?>(null) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var browseMode by rememberSaveable { mutableStateOf(MeloXLocalBrowseMode.Songs) }
    var browseGroup by rememberSaveable { mutableStateOf<String?>(null) }
    var exportMessage by remember { mutableStateOf<MeloXInlineMessage?>(null) }
    var pendingDeleteIds by remember { mutableStateOf<Set<Long>?>(null) }
    var pendingProviderDeleteKeys by remember { mutableStateOf<Set<String>?>(null) }
    // provider 选择态只属于一个来源分组：进入某组选择时清掉其它组的残留，
    // 全选/删除计数都只算当前组，不跨组误删。
    var providerSelectingGroup by remember { mutableStateOf<String?>(null) }
    var selectedProviderKeys by remember { mutableStateOf<Set<String>>(emptySet()) }

    val active = downloads.activeDownloads.values.toList()
    val paused = downloads.pausedDownloads.values.toList()
    val completed = downloads.downloads.toList()
    val providerCompleted = providerDownloads.downloads.toList()
    val providerAttempts = providerDownloads.attempts.toMap()
    val groups = downloads.downloadedPlaylists
    val browseGroups = remember(completed, browseMode) {
        when (browseMode) {
            MeloXLocalBrowseMode.Songs -> emptyMap()
            MeloXLocalBrowseMode.Artists -> completed.groupBy { it.song.artists.ifBlank { "未知艺术家" } }
            MeloXLocalBrowseMode.Albums -> completed.groupBy { it.song.album.ifBlank { "未知专辑" } }
            MeloXLocalBrowseMode.Folders -> mapOf("Music/Lyra" to completed)
        }.toSortedMap()
    }
    val visibleCompleted = remember(completed, browseMode, browseGroup, browseGroups) {
        if (browseMode == MeloXLocalBrowseMode.Songs) completed
        else browseGroup?.let { browseGroups[it].orEmpty() }.orEmpty()
    }

    fun exportSelected() {
        if (selectedIds.isEmpty()) return
        if (
            Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            (context as? Activity)?.let {
                ActivityCompat.requestPermissions(it, arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 4104)
            }
            exportMessage = MeloXInlineMessage.error("请授予存储权限后再次导出")
            return
        }
        downloads.exportToMusicLibrary(selectedIds) { result ->
            exportMessage = result.fold(
                onSuccess = { MeloXInlineMessage.success("已导出 $it 首到 Music/Lyra") },
                onFailure = { MeloXInlineMessage.error(it.meloXUserMessage("导出失败")) },
            )
        }
    }

    BackHandler(enabled = page != MeloXDownloadsPage.Root) {
        page = if (page == MeloXDownloadsPage.PlaylistDetail) MeloXDownloadsPage.Playlists else MeloXDownloadsPage.Root
        if (page != MeloXDownloadsPage.PlaylistDetail) selectedPlaylistId = null
    }
    // 根页内的浏览分组/选择态也是层级：返回先退分组/选择，不直接切 tab/退出。
    BackHandler(
        enabled = page == MeloXDownloadsPage.Root &&
            (browseGroup != null || selecting || providerSelectingGroup != null),
    ) {
        when {
            providerSelectingGroup != null -> {
                providerSelectingGroup = null
                selectedProviderKeys = emptySet()
            }
            selecting -> {
                selecting = false
                selectedIds = emptySet()
            }
            else -> {
                browseGroup = null
                selectedIds = emptySet()
            }
        }
    }

    pendingDeleteIds?.let { ids ->
        MeloXGlassConfirmDialog(
            title = "删除下载",
            body = "确定删除选中的 ${ids.size} 首已下载歌曲吗？本地文件将一并删除，此操作不可撤销。",
            confirmLabel = "删除",
            destructive = true,
            onConfirm = {
                downloads.removeMany(ids)
                selectedIds = selectedIds - ids
                if (selectedIds.isEmpty()) selecting = false
                pendingDeleteIds = null
            },
            onDismiss = { pendingDeleteIds = null },
        )
    }
    pendingProviderDeleteKeys?.let { keys ->
        MeloXGlassConfirmDialog(
            title = "删除下载",
            body = "确定删除选中的 ${keys.size} 首已下载歌曲吗？本地文件将一并删除，此操作不可撤销。",
            confirmLabel = "删除",
            destructive = true,
            onConfirm = {
                providerCompleted
                    .filter { "${it.track.id.sourceId.value}:${it.track.id.value}" in keys }
                    .forEach { providerDownloads.remove(it.track.id) }
                selectedProviderKeys = selectedProviderKeys - keys
                if (selectedProviderKeys.isEmpty()) providerSelectingGroup = null
                pendingProviderDeleteKeys = null
            },
            onDismiss = { pendingProviderDeleteKeys = null },
        )
    }
    val split = LocalMeloXListDetail.current && !LocalMeloXInDetailPane.current
    if (page == MeloXDownloadsPage.Root || split) LazyColumn(
  modifier = Modifier.fillMaxSize(),
  contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 146.dp),
  verticalArrangement = Arrangement.spacedBy(4.dp),
         ) {
  providerDownloads.taskRecoveryError?.let { message ->
      item { Text(message, color = MeloXDestructiveRed, modifier = Modifier.padding(vertical = 8.dp)) }
  }
  items(providerAttempts.entries.toList(), key = { "provider-attempt:${it.key}" }) { (key, attempt) ->
      val failure = providerDownloads.downloadErrors[key]
      val running = providerDownloads.activeDownloads[key] == true
      Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
          Text(attempt.track.title, style = MaterialTheme.typography.titleSmall)
          Text(attempt.track.id.sourceId.displayName, style = MaterialTheme.typography.bodySmall)
          val providerProgress = providerDownloads.downloadProgress[key]
          Text(
              failure ?: when {
                  !running -> "正在完成任务"
                  providerProgress == null || providerProgress < 0f -> "下载中（大小未知）"
                  providerProgress <= 0f -> "排队中 / 准备中"
                  else -> "下载中 ${(providerProgress.coerceIn(0f, 1f) * 100).toInt()}%"
              },
              color = if (failure != null) MeloXDestructiveRed else MaterialTheme.colorScheme.onSurfaceVariant,
          )
          if (running && failure == null) {
              if (providerProgress != null && providerProgress in 0f..1f) {
                  LinearProgressIndicator(
                      progress = { providerProgress.coerceIn(0f, 1f) },
                      modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                  )
              } else {
                  // -1f = 总大小未知：不确定进度，不能显示 -100%。
                  LinearProgressIndicator(
                      modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                  )
              }
          }
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              if (running) {
                  MeloXGlassButton(
                      onClick = {
                          providerDownloads.cancel(attempt.track.id)
                          MeloXUndoSnackbar.show("已取消下载「${attempt.track.title}」") {
                              // Restart after the cancelled job releases its slot.
                              providerDownloads.start(attempt.track)
                          }
                      },
                      style = MeloXGlassButtonStyle.Plain,
                  ) { Text("取消下载", fontSize = 14.sp) }
              } else if (failure != null) {
                  MeloXGlassButton(
                      onClick = { providerDownloads.retry(attempt.track.id) },
                      style = MeloXGlassButtonStyle.Plain,
                  ) { Text("重试", fontSize = 14.sp) }
                  MeloXGlassButton(
                      onClick = { providerDownloads.dismissError(attempt.track.id) },
                      style = MeloXGlassButtonStyle.Plain,
                  ) { Text("移除失败记录", fontSize = 14.sp) }
              }
          }
      }
  }
  if (active.isNotEmpty() || paused.isNotEmpty()) {
      item {
          DownloadNavigationCard(
              title = stringResource(R.string.library_downloading),
              subtitle = buildString {
                  if (active.isNotEmpty()) {
                      append("${formatDownloadSpeed(downloads.aggregateDownloadBytesPerSecond)} · 剩余 ${active.size} 首未完成")
                  }
                  if (paused.isNotEmpty()) {
                      if (isNotEmpty()) append(" · ")
                      append("已暂停 ${paused.size} 首")
                  }
              },
              onClick = { page = MeloXDownloadsPage.Active },
          )
      }
  }
  if (completed.isNotEmpty()) {
      item {
          Row(
              Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
          ) {
              Text(stringResource(R.string.library_downloaded), fontSize = 20.sp, fontWeight = FontWeight.Bold)
              Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                  if (selecting) {
                      // 全选只作用于当前浏览分组，避免在子分组里误删整个库。
                      val visibleIds = visibleCompleted.map { it.song.id }.toSet()
                      Text(
                          if (visibleIds.isNotEmpty() && selectedIds.containsAll(visibleIds)) stringResource(R.string.library_deselect_all) else stringResource(R.string.library_select_all),
                          color = MaterialTheme.colorScheme.primary,
                          fontWeight = FontWeight.SemiBold,
                          modifier = Modifier.clickable {
                              selectedIds = if (visibleIds.isNotEmpty() && selectedIds.containsAll(visibleIds)) {
                                  selectedIds - visibleIds
                              } else {
                                  selectedIds + visibleIds
                              }
                          },
                      )
                      Text(
                          stringResource(R.string.action_cancel),
                          color = MaterialTheme.colorScheme.primary,
                          fontWeight = FontWeight.SemiBold,
                          modifier = Modifier.clickable {
                              selecting = false
                              selectedIds = emptySet()
                          },
                      )
                  } else {
                      Text(
                          stringResource(R.string.library_select),
                          color = MaterialTheme.colorScheme.primary,
                          fontWeight = FontWeight.SemiBold,
                          modifier = Modifier.clickable { selecting = true },
                      )
                      Text(
                          stringResource(R.string.library_play_all),
                          color = MaterialTheme.colorScheme.primary,
                          fontWeight = FontWeight.SemiBold,
                          modifier = Modifier.clickable {
                              PlaybackCommands.playAll(context, downloads.downloadedSongs)
                          },
                      )
                  }
              }
          }
      }
      item {
          Row(
              Modifier.fillMaxWidth().padding(bottom = 8.dp),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
              MeloXLocalBrowseMode.entries.forEach { mode ->
                  Text(
                      mode.title,
                      color = if (browseMode == mode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground.copy(alpha = .55f),
                      fontWeight = if (browseMode == mode) FontWeight.Bold else FontWeight.Medium,
                      modifier = Modifier
                          .clip(RoundedCornerShape(14.dp))
                          .background(MaterialTheme.colorScheme.onBackground.copy(alpha = if (browseMode == mode) .10f else .04f))
                          .clickable {
                              browseMode = mode
                              browseGroup = null
                              selectedIds = emptySet()
                          }
                          .padding(horizontal = 12.dp, vertical = 7.dp),
                  )
              }
          }
      }
      exportMessage?.let { value ->
          item {
              MeloXInlineMessageText(
                  value, fontSizeSp = 12,
                  modifier = Modifier.padding(bottom = 8.dp),
              )
          }
      }
  if (groups.isNotEmpty()) {
      item {
          DownloadNavigationCard(
              title = stringResource(R.string.library_downloaded_playlists),
              subtitle = "${groups.size} 个歌单",
              onClick = { page = MeloXDownloadsPage.Playlists },
          )
      }
  }
      if (browseMode != MeloXLocalBrowseMode.Songs && browseGroup == null) {
          items(browseGroups.entries.toList(), key = { "browse-${browseMode.name}-${it.key}" }) { group ->
              DownloadNavigationCard(
                  title = group.key,
                  subtitle = "${group.value.size} 首歌曲",
                  onClick = { browseGroup = group.key; selectedIds = emptySet() },
              )
          }
      } else if (browseMode != MeloXLocalBrowseMode.Songs) {
          item { DownloadsSubpageHeader(browseGroup.orEmpty()) { browseGroup = null; selectedIds = emptySet() } }
      }
      itemsIndexed(visibleCompleted, key = { index, item -> "download-$index-${item.song.id}" }) { _, item ->
          val checked = item.song.id in selectedIds
          Row(
              Modifier
                  .fillMaxWidth()
                  .height(62.dp)
                  .combinedClickable(
                      onClick = {
                          if (selecting) {
                              selectedIds = if (checked) selectedIds - item.song.id else selectedIds + item.song.id
                          } else {
                              PlaybackCommands.playQueue(context, downloads.downloadedSongs, item.song.id)
                          }
                      },
                      onLongClick = if (selecting) null else ({ actionSong = item.song }),
                  ),
              verticalAlignment = Alignment.CenterVertically,
          ) {
              MeloXAsyncImage(
                  model = downloads.localArtworkUri(item.song.id) ?: item.song.artworkUrl,
                  contentDescription = null,
                  contentScale = ContentScale.Crop,
                  modifier = Modifier.size(48.dp).clip(RoundedCornerShape(9.dp)),
              )
              Column(Modifier.weight(1f).padding(start = 12.dp)) {
                  Text(item.song.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                  Text(
                      "${item.song.artists} · ${item.quality.title}",
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                      color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f),
                      fontSize = 12.sp,
                  )
              }
              if (selecting) {
                  Box(Modifier.padding(10.dp)) { MeloXSymbolIcon(if (checked) MeloXSymbol.CheckCircle else MeloXSymbol.Circle, Modifier.size(22.dp), if (checked) MeloXBrandRed else MaterialTheme.colorScheme.onSurface.copy(alpha = .45f), iconSize = 22.sp) }
              } else {
                  MeloXRowMoreButton { actionSong = item.song }
                  Text(stringResource(R.string.provider_delete), color = MeloXDestructiveRed, modifier = Modifier.clickable { pendingDeleteIds = setOf(item.song.id) }.padding(10.dp))
              }
          }
      }
      if (selecting) {
          item {
              val canDelete = selectedIds.isNotEmpty()
              Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                  Box(
                      Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(18.dp))
                          .background(MaterialTheme.colorScheme.primary.copy(alpha = if (canDelete) .14f else .05f))
                          .clickable(enabled = canDelete) { exportSelected() },
                      contentAlignment = Alignment.Center,
                  ) {
                      Text(stringResource(R.string.library_export_selected), color = MaterialTheme.colorScheme.primary.copy(alpha = if (canDelete) 1f else .4f), fontWeight = FontWeight.SemiBold)
                  }
                  Box(
                      Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(18.dp))
                          .background(MeloXDestructiveRed.copy(alpha = if (canDelete) .14f else .05f))
                          .clickable(enabled = canDelete) {
                              pendingDeleteIds = selectedIds
                          },
                      contentAlignment = Alignment.Center,
                  ) {
                      Text(
                          if (canDelete) "删除 ${selectedIds.size} 首" else stringResource(R.string.library_select_songs),
                          color = MeloXDestructiveRed.copy(alpha = if (canDelete) 1f else .4f),
                          fontWeight = FontWeight.SemiBold,
                      )
                  }
              }
          }
      }
  }

  if (providerCompleted.isNotEmpty()) {
      // 按实际来源分组标题，不再写死 Spotify / YouTube Music。
      // 按 sourceId 分组、displayName 展示；同名插件源不串组。
      val providerGroups = providerCompleted.groupBy { it.track.id.sourceId.value }
      providerGroups.forEach { (sourceIdValue, groupItems) ->
          val sourceName = groupItems.first().track.id.sourceId.displayName
          val providerSelecting = providerSelectingGroup == sourceIdValue
          val groupKeys = groupItems.map { "${it.track.id.sourceId.value}:${it.track.id.value}" }.toSet()
          item(key = "provider-group:$sourceIdValue") {
              Row(
                  Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp),
                  verticalAlignment = Alignment.CenterVertically,
              ) {
                  Text(sourceName, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                  if (providerSelecting) {
                      Text(
                          if (groupKeys.isNotEmpty() && selectedProviderKeys.containsAll(groupKeys)) {
                              stringResource(R.string.library_deselect_all)
                          } else {
                              stringResource(R.string.library_select_all)
                          },
                          color = MaterialTheme.colorScheme.primary,
                          fontWeight = FontWeight.SemiBold,
                          modifier = Modifier.clickable {
                              selectedProviderKeys =
                                  if (groupKeys.isNotEmpty() && selectedProviderKeys.containsAll(groupKeys)) {
                                      selectedProviderKeys - groupKeys
                                  } else {
                                      groupKeys
                                  }
                          }.padding(6.dp),
                      )
                  }
                  Text(
                      if (providerSelecting) stringResource(R.string.action_cancel) else stringResource(R.string.library_select),
                      color = MaterialTheme.colorScheme.primary,
                      fontWeight = FontWeight.SemiBold,
                      modifier = Modifier.clickable {
                          providerSelectingGroup = if (providerSelecting) null else sourceIdValue
                          // 选择只属于当前组：切换/取消都清残留。
                          selectedProviderKeys = emptySet()
                      }.padding(6.dp),
                  )
              }
              if (providerSelecting) {
                  Text(
                      "该来源下载暂不支持导出到 Music/Lyra，可批量删除",
                      color = MaterialTheme.colorScheme.onBackground.copy(alpha = .5f),
                      fontSize = 12.sp,
                  )
              }
          }
          itemsIndexed(
              groupItems,
              key = { index, item -> "provider-download-$sourceName-$index-${item.track.id.sourceId.value}:${item.track.id.value}" },
          ) { _, item ->
              val providerKey = "${item.track.id.sourceId.value}:${item.track.id.value}"
              val checked = providerKey in selectedProviderKeys
              Row(
                  Modifier.fillMaxWidth().height(62.dp).combinedClickable(
                      onClick = {
                          if (providerSelecting) {
                              selectedProviderKeys = if (checked) selectedProviderKeys - providerKey else selectedProviderKeys + providerKey
                          } else {
                              ProviderPlaybackCommands.playQueue(context, groupItems.map { it.track }, item.track.id)
                          }
                      },
                      onLongClick = if (providerSelecting) null else ({ actionSong = MeloXLegacyUiBridge.track(item.track) }),
                  ),
                  verticalAlignment = Alignment.CenterVertically,
              ) {
                  MeloXAsyncImage(
                      model = item.track.artworkUrl,
                      contentDescription = null,
                      contentScale = ContentScale.Crop,
                      modifier = Modifier.size(48.dp).clip(RoundedCornerShape(9.dp)),
                  )
                  Column(Modifier.weight(1f).padding(start = 12.dp)) {
                      Text(item.track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                      Text(
                          "${item.track.artistText} · ${item.track.id.sourceId.displayName}",
                          maxLines = 1,
                          overflow = TextOverflow.Ellipsis,
                          color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f),
                          fontSize = 12.sp,
                      )
                  }
                  if (providerSelecting) {
                      Box(Modifier.padding(10.dp)) { MeloXSymbolIcon(if (checked) MeloXSymbol.CheckCircle else MeloXSymbol.Circle, Modifier.size(22.dp), if (checked) MeloXBrandRed else MaterialTheme.colorScheme.onSurface.copy(alpha = .45f), iconSize = 22.sp) }
                  } else {
                      MeloXRowMoreButton { actionSong = MeloXLegacyUiBridge.track(item.track) }
                      Text(stringResource(R.string.provider_delete), color = MeloXDestructiveRed, modifier = Modifier.clickable { pendingProviderDeleteKeys = setOf(providerKey) }.padding(10.dp))
                  }
              }
          }
      }
      if (providerSelectingGroup != null && selectedProviderKeys.isNotEmpty()) {
          item(key = "provider-batch-delete") {
              Box(
                  Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(18.dp))
                      .background(MeloXDestructiveRed.copy(alpha = .14f))
                      .clickable {
                          // 只删当前选择组内的 key，防御任何跨组残留。
                          pendingProviderDeleteKeys = selectedProviderKeys.filter {
                              it.startsWith("${providerSelectingGroup}:")
                          }.toSet()
                      },
                  contentAlignment = Alignment.Center,
              ) {
                  Text("删除 ${selectedProviderKeys.size} 首", color = MeloXDestructiveRed, fontWeight = FontWeight.SemiBold)
              }
          }
      }
  }

  if (active.isEmpty() && paused.isEmpty() && completed.isEmpty() && providerCompleted.isEmpty() && providerAttempts.isEmpty()) {
      item {
          Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
              Column(horizontalAlignment = Alignment.CenterHorizontally) {
                  Text(stringResource(R.string.library_none_downloaded), fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                  Text(
                      stringResource(R.string.library_download_hint),
                      modifier = Modifier.padding(top = 7.dp),
                      color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f),
                      fontSize = 13.sp,
                  )
              }
          }
      }
  }
        }

    MeloXInterruptiblePage(
        visible = page != MeloXDownloadsPage.Root,
        onBack = {
            page = if (page == MeloXDownloadsPage.PlaylistDetail) MeloXDownloadsPage.Playlists else MeloXDownloadsPage.Root
        },
    ) {
      Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
       when (page) {
        MeloXDownloadsPage.Root -> Unit
        MeloXDownloadsPage.Active -> LazyColumn(
  modifier = Modifier.fillMaxSize(),
  contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 146.dp),
  verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
  item { DownloadsSubpageHeader(stringResource(R.string.library_downloading)) { page = MeloXDownloadsPage.Root } }
  item {
      Text(
          "${formatDownloadSpeed(downloads.aggregateDownloadBytesPerSecond)} · 剩余 ${active.size} 首未完成",
          color = MaterialTheme.colorScheme.onBackground.copy(alpha = .52f),
          fontSize = 13.sp,
          modifier = Modifier.padding(bottom = 10.dp),
      )
  }
  itemsIndexed(active, key = { index, item -> "active-$index-${item.song.id}" }) { _, item ->
      Row(Modifier.fillMaxWidth().height(66.dp), verticalAlignment = Alignment.CenterVertically) {
          MeloXAsyncImage(
              model = item.song.artworkUrl,
              contentDescription = null,
              contentScale = ContentScale.Crop,
              modifier = Modifier.size(48.dp).clip(RoundedCornerShape(9.dp)),
          )
          Column(Modifier.weight(1f).padding(start = 12.dp)) {
              Text(item.song.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
              val progress = when {
                  item.queued -> "排队中"
                  item.fractionCompleted != null -> "${(item.fractionCompleted!! * 100).toInt()}%"
                  else -> "下载中（大小未知）"
              }
              Text(
                  "$progress · ${formatDownloadSpeed(item.bytesPerSecond)} · ${item.quality.title}",
                  color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f),
                  fontSize = 12.sp,
              )
              if (!item.queued) {
                  val fraction = item.fractionCompleted
                  if (fraction != null) {
                      LinearProgressIndicator(
                          progress = { fraction.coerceIn(0f, 1f) },
                          modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                      )
                  } else {
                      LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                  }
              }
          }
          Text(stringResource(R.string.action_pause), color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { downloads.pause(item.song.id) }.padding(10.dp))
          Text(stringResource(R.string.action_cancel), color = MeloXDestructiveRed, modifier = Modifier.clickable { downloads.cancel(item.song.id) }.padding(10.dp))
      }
  }
  if (paused.isNotEmpty()) {
      item {
          Text(
              stringResource(R.string.library_paused),
              fontSize = 15.sp,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
          )
      }
      itemsIndexed(paused, key = { index, item -> "paused-$index-${item.song.id}" }) { _, item ->
          Row(Modifier.fillMaxWidth().height(66.dp), verticalAlignment = Alignment.CenterVertically) {
              MeloXAsyncImage(
                  model = item.song.artworkUrl,
                  contentDescription = null,
                  contentScale = ContentScale.Crop,
                  modifier = Modifier.size(48.dp).clip(RoundedCornerShape(9.dp)),
              )
              Column(Modifier.weight(1f).padding(start = 12.dp)) {
                  Text(item.song.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                  val progress = item.fractionCompleted?.let { "${(it * 100).toInt()}%" } ?: stringResource(R.string.library_preparing)
                  Text(
                      "$progress · ${item.quality.title}",
                      color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f),
                      fontSize = 12.sp,
                  )
              }
              Text(stringResource(R.string.action_resume), color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { downloads.resume(item.song.id) }.padding(10.dp))
              Text(stringResource(R.string.action_cancel), color = MeloXDestructiveRed, modifier = Modifier.clickable { downloads.cancel(item.song.id) }.padding(10.dp))
          }
      }
  }
  if (active.isEmpty() && paused.isEmpty()) {
      item { Text(stringResource(R.string.library_none_active), color = MaterialTheme.colorScheme.onBackground.copy(alpha = .5f), modifier = Modifier.padding(top = 24.dp)) }
  }
        }

        MeloXDownloadsPage.Playlists -> LazyColumn(
  modifier = Modifier.fillMaxSize(),
  contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 146.dp),
  verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
  item { DownloadsSubpageHeader(stringResource(R.string.library_downloaded_playlists)) { page = MeloXDownloadsPage.Root } }
  itemsIndexed(groups, key = { index, group -> "download-playlist-$index-${group.playlist.id}" }) { _, group ->
      Row(
          Modifier.fillMaxWidth().height(68.dp).clickable {
              selectedPlaylistId = group.playlist.id
              page = MeloXDownloadsPage.PlaylistDetail
          },
          verticalAlignment = Alignment.CenterVertically,
      ) {
          MeloXAsyncImage(
              model = downloads.localPlaylistArtworkUri(group.playlist.id) ?: group.playlist.artworkUrl,
              contentDescription = null,
              contentScale = ContentScale.Crop,
              modifier = Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)),
          )
          Column(Modifier.weight(1f).padding(start = 12.dp)) {
              Text(group.playlist.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
              Text("已下载 ${group.songs.size} 首", color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f), fontSize = 12.sp)
          }
          MeloXSymbolIcon(MeloXSymbol.ChevronRight, Modifier.size(18.dp), MaterialTheme.colorScheme.onBackground.copy(alpha = .4f), iconSize = 20.sp)
      }
  }
        }

        MeloXDownloadsPage.PlaylistDetail -> {
  val group = groups.firstOrNull { it.playlist.id == selectedPlaylistId }
  val songs = group?.songs?.map { it.song }.orEmpty()
  LazyColumn(
      modifier = Modifier.fillMaxSize(),
      contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 146.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
      item { DownloadsSubpageHeader(group?.playlist?.name ?: stringResource(R.string.library_downloaded_playlists)) { page = MeloXDownloadsPage.Playlists } }
      group?.let { existing ->
          item {
              Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                  MeloXAsyncImage(
                      model = downloads.localPlaylistArtworkUri(existing.playlist.id) ?: existing.playlist.artworkUrl,
                      contentDescription = null,
                      contentScale = ContentScale.Crop,
                      modifier = Modifier.size(72.dp).clip(RoundedCornerShape(12.dp)),
                  )
                  Column(Modifier.weight(1f).padding(start = 12.dp)) {
                      Text(existing.playlist.name, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                      Text("${songs.size} 首已下载歌曲", color = MaterialTheme.colorScheme.onBackground.copy(alpha = .5f), fontSize = 12.sp)
                  }
                  Text(
                      stringResource(R.string.library_play_all),
                      color = MaterialTheme.colorScheme.primary,
                      fontWeight = FontWeight.SemiBold,
                      modifier = Modifier.clickable {
                          PlaybackCommands.playAll(context, songs)
                      }.padding(8.dp),
                  )
              }
          }
      }
      itemsIndexed(group?.songs.orEmpty(), key = { index, item -> "playlist-song-$index-${item.song.id}" }) { _, item ->
          Row(
              Modifier.fillMaxWidth().height(62.dp).combinedClickable(
                  onClick = { PlaybackCommands.playQueue(context, songs, item.song.id) },
                  onLongClick = { actionSong = item.song },
              ),
              verticalAlignment = Alignment.CenterVertically,
          ) {
              MeloXAsyncImage(
                  model = downloads.localArtworkUri(item.song.id) ?: item.song.artworkUrl,
                  contentDescription = null,
                  contentScale = ContentScale.Crop,
                  modifier = Modifier.size(48.dp).clip(RoundedCornerShape(9.dp)),
              )
              Column(Modifier.weight(1f).padding(start = 12.dp)) {
                  Text(item.song.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                  Text(item.song.artists, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f), fontSize = 12.sp)
              }
              MeloXRowMoreButton { actionSong = item.song }
          }
      }
  }
        }
       }
      }
    }
    actionSong?.let { song ->
        MeloXSongActionsOverlay(
            song = song,
            queue = downloads.downloadedSongs,
            visible = true,
            onDismiss = { actionSong = null },
        )
    }
}

@Composable
private fun DownloadNavigationCard(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp).height(66.dp)
  .meloXContentSurface(
      shape = MeloXShapes.card,
      surfaceColor = MaterialTheme.colorScheme.onBackground.copy(alpha = .055f),
  )
  .clickable(onClick = onClick)
  .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
  Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
  Text(subtitle, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f), fontSize = 12.sp, modifier = Modifier.padding(top = 3.dp))
        }
        MeloXSymbolIcon(MeloXSymbol.ChevronRight, Modifier.size(18.dp), MaterialTheme.colorScheme.onBackground.copy(alpha = .42f), iconSize = 20.sp)
    }
}

@Composable
private fun DownloadsSubpageHeader(title: String, onBack: () -> Unit) {
    val backLabel = stringResource(R.string.action_back)
    Row(Modifier.fillMaxWidth().height(58.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clickable(role = Role.Button, onClick = onBack).semantics { contentDescription = backLabel }, contentAlignment = Alignment.Center) {
            MeloXSymbolIcon(MeloXSymbol.ChevronLeft, Modifier.size(20.dp), MaterialTheme.colorScheme.onBackground, iconSize = 22.sp)
        }
        Text(title, style = MeloXTypography.title2)
    }
}

private fun formatDownloadSpeed(bytesPerSecond: Long): String = when {
    bytesPerSecond >= 1024L * 1024L -> "%.1f MB/s".format(bytesPerSecond / (1024.0 * 1024.0))
    bytesPerSecond >= 1024L -> "%.0f KB/s".format(bytesPerSecond / 1024.0)
    bytesPerSecond > 0L -> "$bytesPerSecond B/s"
    else -> "0 KB/s"
}

@Composable
private fun MeloXLibraryLoginUnavailable(
    onLogin: (() -> Unit)?,
    source: MusicSource,
    forcedPageName: String? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            // ⚠ 稳定值：可见式 `statusBarsPadding()` 在沉浸切换时会 0↔真实高度跳。
            .padding(top = rememberMeloXStableStatusBarHeight())
            .padding(horizontal = 20.dp),
    ) {
        MeloXIosTopBar(
            title = stringResource(R.string.tab_library),
            contentPadding = PaddingValues(horizontal = 0.dp),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.library_login_required), fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    if (source == MusicSource.Netease) {
                        stringResource(R.string.library_login_netease_body)
                    } else {
                        "请先在设置中登录 ${source.displayName}，登录后可读取该平台提供的音乐库内容。"
                    },
                    modifier = Modifier.padding(top = 8.dp),
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.50f),
                    textAlign = TextAlign.Center,
                )
                if (onLogin != null) {
                    MeloXGlassButton(
                        onClick = onLogin,
                        modifier = Modifier.padding(top = 18.dp),
                        style = MeloXGlassButtonStyle.BorderedProminent,
                        shape = RoundedCornerShape(18.dp),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                    ) {
                        Text(
                            if (source == MusicSource.Netease) stringResource(R.string.app_login_netease) else "前往登录 ${source.displayName}",
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SonifyLibraryOverview(
    selected: MeloXLibraryPage,
    onSelected: (MeloXLibraryPage) -> Unit,
    source: MusicSource,
    forcedPageName: String? = null,
    likedCount: Int?,
    playlistCount: Int?,
    albumCount: Int?,
    artistCount: Int?,
    recentCount: Int?,
) {
    val pickerContext = LocalContext.current.applicationContext
    val pageProvider = remember(source, pickerContext) {
        if (source == MusicSource.Netease) null
        else runCatching { MeloXMusicProviders.create(pickerContext).require(source) }.getOrNull()
    }
    val pages = MeloXLibraryPage.entries.filter { it.isEnabled(source, pageProvider) || it.name == forcedPageName }
    val counts = mapOf(
        MeloXLibraryPage.Songs to likedCount,
        MeloXLibraryPage.Playlists to playlistCount,
        MeloXLibraryPage.Albums to albumCount,
        MeloXLibraryPage.Artists to artistCount,
        MeloXLibraryPage.History to recentCount,
    )
    LazyRow(
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(pages, key = { "sonify-library-${it.name}" }) { page ->
            val active = page == selected
            Column(
                modifier = Modifier
                    .width(148.dp)
                    .height(104.dp)
                    .background(
                        if (active) MaterialTheme.colorScheme.primary.copy(alpha = .20f)
                        else MaterialTheme.colorScheme.surface.copy(alpha = .10f),
                        RoundedCornerShape(22.dp),
                    )
                    .clickable { onSelected(page) }
                    .padding(16.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(page.titleRes),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                counts[page]?.let { count ->
                    Text("$count 首", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .52f))
                }
            }
        }
    }
}

@Composable
private fun MeloXLibrarySegmentedPicker(
    selected: MeloXLibraryPage,
    onSelected: (MeloXLibraryPage) -> Unit,
    source: MusicSource,
    forcedPageName: String? = null,
    modifier: Modifier = Modifier,
) {
    val pickerContext = LocalContext.current.applicationContext
    val pageProvider = remember(source, pickerContext) {
        if (source == MusicSource.Netease) {
            null
        } else {
            runCatching { MeloXMusicProviders.create(pickerContext).require(source) }.getOrNull()
        }
    }
    val pages = MeloXLibraryPage.entries.filter { it.isEnabled(source, pageProvider) || it.name == forcedPageName }
    val panelShape = MeloXShapes.compact
    val lensShape = RoundedCornerShape(15.dp)
    val panelBackdrop = rememberLayerBackdrop()
    val dark = isMeloXDarkTheme()
    val selectedIndex = pages.indexOf(selected).coerceAtLeast(0)
    val lensPosition by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = spring(
            dampingRatio = 1f,
            stiffness = 460f,
            visibilityThreshold = 0.001f,
        ),
        label = "library-segment-lens-position",
    )
    val panelTint = MaterialTheme.colorScheme.surface.copy(alpha = 0.10f)
    val panelSurface = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.055f)
    val selectionTint = if (dark) {
        Color.White.copy(alpha = 0.22f)
    } else {
        Color.White.copy(alpha = 0.72f)
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(30.dp)
            .meloXLiquidBottomBar(
                shape = panelShape,
                tint = panelTint,
                surfaceColor = panelSurface,
            ),
    ) {
        val panelWidthPx = constraints.maxWidth

        Row(
            modifier = Modifier
                .fillMaxSize()
                .alpha(0f)
                .layerBackdrop(panelBackdrop)
                .meloXLiquidBottomBar(
                    shape = panelShape,
                    tint = panelTint,
                    surfaceColor = panelSurface,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            pages.forEach { page ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(page.titleRes), fontSize = 13.sp)
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth(1f / pages.size)
                .fillMaxHeight()
                .offset {
                    IntOffset(
                        x = (lensPosition * panelWidthPx / pages.size).roundToInt(),
                        y = 0,
                    )
                }
                .padding(horizontal = 1.dp, vertical = 1.dp)
                .meloXLiquidTabSelection(
                    shape = lensShape,
                    selected = true,
                    tint = selectionTint,
                    panelBackdrop = panelBackdrop,
                ),
        )

        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            pages.forEach { page ->
                val isSelected = page == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onSelected(page) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(page.titleRes),
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }
        }
    }
}

@Composable
private fun MeloXLibrarySongsPage(
    songs: List<SearchSong>,
    onPlay: (Int, SearchSong) -> Unit,
    onPlayAll: () -> Unit,
    onHeartMode: (() -> Unit)? = null,
) {
    var actionSong by remember { mutableStateOf<SearchSong?>(null) }
    if (songs.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.library_no_songs),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f),
                fontSize = 17.sp,
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = MeloXBottomContentClearance),
    ) {
        item {
            MeloXPlayAllRow(onPlayAll)
            onHeartMode?.let { action ->
                Row(
                    Modifier.fillMaxWidth().height(52.dp).clickable(onClick = action).padding(start = 20.dp, end = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    HeartPulseVectorIcon(
                        modifier = Modifier.size(22.dp),
                        color = MeloXBrandRed,
                        contentDescription = "心动模式",
                    )
                    Text("心动模式", fontSize = 17.sp, color = MaterialTheme.colorScheme.onBackground)
                }
            }
            MeloXInsetDivider(leading = 68.dp)
        }
        itemsIndexed(songs, key = { index, song -> "liked-track-$index-${song.id}" }) { index, song ->
            MeloXLibraryTrackRow(
                song = song,
                index = index,
                onClick = { onPlay(index, song) },
                onMore = { actionSong = song },
            )
            MeloXInsetDivider(leading = 68.dp)
        }
    }
    actionSong?.let { song ->
        MeloXSongActionsOverlay(
            song = song,
            queue = songs,
            visible = true,
            onDismiss = { actionSong = null },
        )
    }
}

@Composable
private fun MeloXPlayAllRow(onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(58.dp)
            .clickable(onClick = onClick)
            .padding(start = 20.dp, end = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        MeloXPlayGlyph(
            modifier = Modifier.size(28.dp),
            color = MeloXBrandRed,
        )
        Text(
            text = stringResource(R.string.library_play_all),
            fontSize = 17.sp,
            fontWeight = FontWeight.Normal,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MeloXLibraryTrackRow(
    song: SearchSong,
    index: Int = 0,
    onClick: () -> Unit,
    onMore: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(66.dp)
            // Gesture map: tap plays, long-press = visible more button.
            .combinedClickable(onClick = onClick, onLongClick = onMore)
            .padding(start = 18.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 设置「歌单显示封面」：关时显示序号，开时显示封面。
        if (MeloXSettingsRuntime.playlistShowArtwork) {
            MeloXAsyncImage(
                model = song.artworkUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(6.dp)),
            )
        } else {
            Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                Text(
                    "${index + 1}",
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f),
                    fontSize = 15.sp,
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = song.name,
                fontSize = 17.sp,
                lineHeight = 21.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = song.artists,
                fontSize = 13.sp,
                lineHeight = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f),
            )
        }
        if (song.durationMs > 0L) {
            Text(
                text = formatDuration(song.durationMs),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f),
            )
        }
        if (onMore != null) {
            Box(
                Modifier
                    .size(38.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClickLabel = stringResource(R.string.action_more),
                        onClick = onMore,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                MeloXSymbolIcon(
                    MeloXSymbol.MoreVertical,
                    Modifier.size(20.dp),
                    MaterialTheme.colorScheme.onBackground.copy(alpha = .45f),
                    iconSize = 20.sp,
                    contentDescription = stringResource(R.string.action_more),
                )
            }
        }
    }
}

private data class MeloXLibraryCoverRow(
    val key: String,
    val title: String,
    val subtitle: String,
    val artworkUrl: String?,
)

@Composable
private fun MeloXLibraryCoverListPage(
    rows: List<MeloXLibraryCoverRow>,
    @androidx.annotation.StringRes emptyRes: Int,
    onClick: (Int) -> Unit,
) {
    if (rows.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                stringResource(emptyRes),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f),
                fontSize = 17.sp,
            )
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = MeloXBottomContentClearance),
    ) {
        items(rows.size, key = { index -> "$index:${rows[index].key}" }) { index ->
            val row = rows[index]
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(72.dp)
                    .clickable { onClick(index) }
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MeloXAsyncImage(
                    model = row.artworkUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(8.dp)),
                )
                Column(Modifier.padding(start = 14.dp).weight(1f)) {
                    Text(
                        row.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 16.sp,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    if (row.subtitle.isNotBlank()) {
                        Text(
                            row.subtitle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun MeloXProviderArtistDetailScreen(
    artist: MusicArtistSummary,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val capability = remember(artist.id.sourceId) {
        MeloXMusicProviders.create(context)[artist.id.sourceId] as? ArtistCapability
    }
    // retained 按账号隔离：同 id 艺人在新账号下不得恢复旧账号的曲目/已加载标记。
    var artistResumeTick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { artistResumeTick++ }
    val artistAccountKey = remember(artist.id.sourceId, artistResumeTick) {
        artist.id.sourceId.builtIn?.let { providerAccountKey(context.applicationContext, it) }
            ?: artist.id.sourceId.value
    }
    var songs by rememberRetainedPageState(artist.id, artistAccountKey) { mutableStateOf<List<SearchSong>>(emptyList()) }
    var loading by remember(artist.id, artistAccountKey) { mutableStateOf(songs.isEmpty()) }
    var errorMessage by remember(artist.id, artistAccountKey) { mutableStateOf<String?>(null) }
    var refreshVersion by rememberSaveable(artist.id, artistAccountKey) { mutableStateOf(0) }
    var loaded by rememberRetainedPageState(artist.id, artistAccountKey, refreshVersion) { mutableStateOf(false) }
    LaunchedEffect(artist.id, artistAccountKey, refreshVersion) {
        if (loaded) { loading = false; return@LaunchedEffect }
        loading = true
        val reader = capability
        // 网易云艺人没有 ArtistCapability：经典关注艺人点击曾恒报能力缺失
        // 且重试永远失败。网易云 id 走收藏详情客户端（与 Sonify 同链）。
        val neteaseArtistId = artist.id.takeIf {
            it.sourceId.builtIn == MusicSource.Netease
        }?.value?.toLongOrNull()?.takeIf { it > 0L }
        if (reader == null && neteaseArtistId == null) {
            loading = false
            errorMessage = resources.getString(R.string.library_capability_missing, artist.id.sourceId.displayName)
            return@LaunchedEffect
        }
        runCatching {
            withContext(Dispatchers.IO) {
                if (neteaseArtistId != null) {
                    val details = NeteaseCollectionDetailsClient(
                        cookieProvider = {
                            NeteaseSessionStore.readCookie(context.applicationContext)
                        },
                    )
                    buildList {
                        var offset = 0
                        while (offset < 500) {
                            val page = details.artistSongs(neteaseArtistId, 100, offset)
                            if (page.isEmpty()) break
                            addAll(page)
                            if (page.size < 100) break
                            offset += page.size
                        }
                    }.ifEmpty { details.artistDetail(neteaseArtistId).hotSongs }
                } else {
                    reader!!.loadAllArtistTracks(artist).tracks.map(MeloXLegacyUiBridge::track)
                }
            }
        }.onSuccess {
            songs = it
            loaded = true
            errorMessage = null
        }.onFailure { failure ->
            errorMessage = failure.message
        }
        loading = false
    }
    if (!loading && errorMessage == null) {
        SharedTransitionLayout(Modifier.fillMaxSize()) {
            AnimatedVisibility(visible = true) {
                MeloXUnifiedSongListDetailScreen(
                    playlist = NeteasePlaylistSummary(
                        id = artist.id.hashCode().toLong(),
                        name = artist.name,
                        coverUrl = artist.artworkUrl,
                        trackCount = songs.size,
                        creatorName = artist.id.sourceId.displayName,
                        description = artist.description,
                    ),
                    songs = songs,
                    onBack = onBack,
                    sharedTransitionScope = this@SharedTransitionLayout,
                    animatedVisibilityScope = this,
                    source = artist.id.sourceId.builtIn,
                    onRefresh = { refreshVersion++ },
                )
            }
        }
        return
    }
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(44.dp).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
                MeloXSymbolIcon(MeloXSymbol.ChevronLeft, Modifier.size(24.dp), MaterialTheme.colorScheme.onBackground, iconSize = 24.sp)
            }
            Text(
                artist.name,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            else -> Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(errorMessage.orEmpty(), color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f))
                Text(stringResource(R.string.account_retry), Modifier.clickable { refreshVersion++ }.padding(12.dp))
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalFoundationApi::class)
@Composable
private fun MeloXLibraryPlaylistsPage(
    playlists: List<NeteasePlaylistSummary>,
    localRecommendations: List<com.lladlam.melox.core.music.model.MusicTrack> = emptyList(),
    onLocalRecommendationsClick: () -> Unit = {},
    onPlaylistClick: (NeteasePlaylistSummary) -> Unit,
    // ★ 收藏的歌单无法删除（2026-10-06 用户报障）：原先本列表行没有任何
    //   删除/取消订阅入口。现在每行左滑/常驻「更多」/长按打开同一个完整
    //   菜单（重命名 + 删除），删除由调用方确认后真正调 API 并刷新列表。
    onRemovePlaylist: (NeteasePlaylistSummary) -> Unit = {},
    domainLabelFor: (NeteasePlaylistSummary) -> String = { playlist ->
        when {
            playlist.isMeloXLocal -> "本地"
            playlist.providerPlaylist != null ->
                playlist.providerPlaylist.id.sourceId.displayName
            else -> "网易云"
        }
    },
    onManagePlaylist: ((NeteasePlaylistSummary) -> Unit)? = null,
    onCreatePlaylist: (() -> Unit)? = null,
    // ★ 系统歌单「我喜欢的音乐」的 id：网易云不允许删除它，该行不给左滑删除入口。
    likedPlaylistId: Long? = null,
    listState: LazyListState,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
) {
    // 本地推荐行也在列表里：歌单为空但有推荐时不能整页空态把它吞掉。
    if (playlists.isEmpty() && localRecommendations.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    stringResource(R.string.library_no_playlists),
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f),
                    fontSize = 17.sp,
                )
                onCreatePlaylist?.let { create ->
                    Text(
                        "新建歌单",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .padding(top = 14.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .clickable { create() }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    )
                }
            }
        }
        return
    }

    var swipeRevealedKey by remember { mutableStateOf<String?>(null) }
    LazyColumn(
        state = listState,
        // 触顶/触底橡胶回弹触感。
        modifier = Modifier.fillMaxSize().meloXEdgeOverscrollHaptic(listState),
        contentPadding = PaddingValues(bottom = MeloXBottomContentClearance),
    ) {
        if (localRecommendations.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().height(66.dp).clickable(onClick = onLocalRecommendationsClick).padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MeloXAsyncImage(localRecommendations.firstOrNull()?.artworkUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.size(44.dp).clip(RoundedCornerShape(6.dp)))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.home_for_you_melox), fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("本地算法 · ${localRecommendations.size} 首 · 只读", fontSize = 12.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f))
                    }
                    MeloXSymbolIcon(MeloXSymbol.ChevronRight, Modifier.size(18.dp), MaterialTheme.colorScheme.onBackground.copy(alpha = .4f), iconSize = 20.sp)
                }
                MeloXInsetDivider(leading = 74.dp)
            }
        }
        item {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 18.dp, top = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.library_page_playlists),
                    modifier = Modifier.weight(1f),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.50f),
                )
                onCreatePlaylist?.let { create ->
                    Text(
                        "新建歌单",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { create() }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }
        itemsIndexed(
            playlists,
            key = { index, playlist -> "library-playlist-$index-${domainLabelFor(playlist)}-${playlist.id}" },
        ) { index, playlist ->
            // Gesture map (same as Sonify/online playlist rows): swipe
            // reveals more, the trailing more button is always visible,
            // and long-press opens the same full menu (rename + delete).
            // Delete only starts the host confirmation; the system
            // liked-songs playlist gets no menu at all.
            val removable = playlist.id != likedPlaylistId &&
                playlist.id != MeloXUnifiedFavorites.LegacyPlaylistId
            val rowKey = "$index-${domainLabelFor(playlist)}-${playlist.id}"
            var showMenu by remember(rowKey) { mutableStateOf(false) }
            val sharedArtworkModifier = with(sharedTransitionScope) {
                Modifier.sharedElement(
                    sharedContentState = rememberSharedContentState(
                        key = playlistArtworkSharedKey(playlist.id) +
                            ":${domainLabelFor(playlist)}:$index",
                    ),
                    animatedVisibilityScope = animatedVisibilityScope,
                    boundsTransform = MeloXPageBoundsTransform,
                    renderInOverlayDuringTransition = true,
                    zIndexInOverlay = 1f,
                )
            }
            val artwork: @Composable () -> Unit = {
                if (MeloXSettingsRuntime.playlistShowArtwork) {
                    MeloXAsyncImage(
                        model = playlist.coverUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = sharedArtworkModifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(6.dp)),
                    )
                } else {
                    Box(
                        sharedArtworkModifier.size(44.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "${index + 1}",
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f),
                            fontSize = 15.sp,
                        )
                    }
                }
            }
            val titles: @Composable (Modifier) -> Unit = { modifier ->
                Column(
                    modifier = modifier,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        playlist.name,
                        fontSize = 17.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${playlist.trackCount} 首歌曲 · ${domainLabelFor(playlist)}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f),
                    )
                }
            }
            if (!removable) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(66.dp)
                        .clickable { onPlaylistClick(playlist) }
                        .padding(start = 18.dp, end = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    artwork()
                    titles(Modifier.weight(1f))
                    MeloXSymbolIcon(
                        MeloXSymbol.ChevronRight,
                        Modifier.size(18.dp),
                        MaterialTheme.colorScheme.onBackground.copy(alpha = 0.40f),
                        iconSize = 20.sp,
                    )
                }
            } else {
                LaunchedEffect(swipeRevealedKey == rowKey) {
                    if (swipeRevealedKey != rowKey) showMenu = false
                }
                MeloXSwipeRevealMoreRow(
                    expanded = swipeRevealedKey == rowKey,
                    onExpandedChange = { expanded ->
                        swipeRevealedKey = if (expanded) rowKey else null
                    },
                    revealWidth = 48.dp,
                    slideWidth = 52.dp,
                    swipeEnabled = true,
                    rowModifier = Modifier
                        .fillMaxWidth()
                        .height(66.dp)
                        .combinedClickable(
                            onClick = { onPlaylistClick(playlist) },
                            onLongClick = { showMenu = true },
                        )
                        .padding(start = 18.dp, end = 10.dp),
                    onMoreClick = { showMenu = true },
                    moreTint = MaterialTheme.colorScheme.onBackground,
                    leading = artwork,
                    moreMenu = {
                        MeloXGlassMenu(
                            expanded = showMenu,
                            items = listOfNotNull(
                                onManagePlaylist?.let { manage ->
                                    MeloXGlassMenuItem("重命名", MeloXSymbol.MusicNote) {
                                        manage(playlist)
                                    }
                                },
                                MeloXGlassMenuItem(
                                    "删除歌单",
                                    MeloXSymbol.Trash,
                                    destructive = true,
                                ) { onRemovePlaylist(playlist) },
                            ),
                            onDismissRequest = { showMenu = false },
                        )
                    },
                ) {
                    titles(Modifier.weight(1f).padding(start = 12.dp))
                }
            }
            MeloXInsetDivider(leading = 84.dp)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LocalRecommendationPlaylistScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    // readRecommendedTracks() 是 JSON 反序列化重活，别直接写在组合体里
    // （每次重组都会跑，且在主线程）→ 用 produceState 异步加载。
    val tracks by produceState(initialValue = emptyList<MusicTrack>(), context) {
        value = withContext(Dispatchers.IO) {
            runCatching { LocalRecommendationStore.readRecommendedTracks(context) }.getOrDefault(emptyList())
        }
    }
    // ⚠ 稳定值：可见式 `statusBarsPadding()` 在沉浸切换时会 0↔真实高度跳。
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(top = rememberMeloXStableStatusBarHeight()),
    ) {
        MeloXPlaylistToolbar(
            foreground = MaterialTheme.colorScheme.onBackground,
            onBack = onBack,
            onShare = {},
            showMore = false,
            onMore = {},
        )
        Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
            Text(stringResource(R.string.home_for_you_melox), fontSize = 25.sp, fontWeight = FontWeight.Bold)
            Text("本地规则与轻量模型生成 · 只读内部歌单 · ${tracks.size} 首", modifier = Modifier.padding(top = 5.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .54f))
        }
        if (tracks.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("暂无达到相似度阈值的推荐歌曲\n请继续播放、收藏或完成歌曲后重新分析", textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .55f))
            }
            return
        }
        var actionTrack by remember { mutableStateOf<MusicTrack?>(null) }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = MeloXBottomContentClearance)) {
            itemsIndexed(tracks, key = { index, track -> "local-recommendation-$index-${track.id.sourceId.value}-${track.id.value}" }) { index, track ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            onClick = { ProviderPlaybackCommands.playQueue(context, tracks, track.id) },
                            onLongClick = { actionTrack = track },
                        )
                        .padding(start = 20.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${index + 1}", Modifier.width(38.dp), color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.62f), textAlign = TextAlign.Center)
                    MeloXAsyncImage(track.artworkUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)))
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                        Text("${track.artistText} · ${track.id.sourceId.displayName}", maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .5f))
                    }
                    Box(
                        Modifier
                            .size(38.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Button,
                                onClickLabel = stringResource(R.string.action_more),
                                onClick = { actionTrack = track },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        MeloXSymbolIcon(
                            MeloXSymbol.MoreVertical,
                            Modifier.size(20.dp),
                            MaterialTheme.colorScheme.onBackground.copy(alpha = .45f),
                            iconSize = 20.sp,
                            contentDescription = stringResource(R.string.action_more),
                        )
                    }
                }
            }
        }
        actionTrack?.let { track ->
            MeloXSongActionsOverlay(
                song = MeloXLegacyUiBridge.track(track),
                queue = tracks.map(MeloXLegacyUiBridge::track),
                visible = true,
                onDismiss = { actionTrack = null },
            )
        }
    }
}

@Composable
private fun MeloXInsetDivider(leading: androidx.compose.ui.unit.Dp) {
    HorizontalDivider(
        modifier = Modifier.padding(start = leading, end = 18.dp),
        thickness = 0.6.dp,
        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.12f),
    )
}

/** Canonical playlist detail used by Library, Home, Explore, Search and account entry points. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun MeloXUnifiedSongListDetailScreen(
    playlist: NeteasePlaylistSummary,
    songs: List<SearchSong>,
    onBack: () -> Unit,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    artworkSharedKey: String? = null,
    source: MusicSource? = null,
    onRefresh: (() -> Unit)? = null,
    onRemoveFromPlaylist: ((SearchSong) -> Unit)? = null,
    domainLabel: String? = null,
    isNeteasePlaylist: Boolean? = null,
    onModalVisibilityChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current.applicationContext
    val client = remember(context) {
        NeteaseLibraryClient(cookieProvider = { NeteaseSessionStore.readCookie(context) })
    }
    val content: @Composable (SharedTransitionScope, AnimatedVisibilityScope) -> Unit = { shared, visibility ->
      MeloXPlaylistDetailScreen(
        initialPlaylist = playlist,
        client = client,
        onBack = onBack,
        sharedTransitionScope = shared,
        animatedVisibilityScope = visibility,
        onModalVisibilityChanged = onModalVisibilityChanged,
        providedSongs = songs,
        providedSource = source,
        onRefreshProvidedSongs = onRefresh,
        onRemoveFromPlaylist = onRemoveFromPlaylist,
        artworkSharedKey = artworkSharedKey,
        domainLabel = domainLabel,
        isNeteasePlaylist = isNeteasePlaylist,
    )
    }
    if (!LocalMeloXListDetail.current && sharedTransitionScope != null && animatedVisibilityScope != null) {
        content(sharedTransitionScope, animatedVisibilityScope)
    } else {
        SharedTransitionLayout(Modifier.fillMaxSize()) {
            AnimatedVisibility(visible = true) { content(this@SharedTransitionLayout, this) }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun MeloXUnifiedPlaylistDetailScreen(
    playlist: NeteasePlaylistSummary,
    onBack: () -> Unit,
    onModalVisibilityChanged: (Boolean) -> Unit = {},
    // 入口页（首页/发现页/搜索）若要把列表卡片封面一镜到底地接到详情 hero，
    // 就把自己顶层 SharedTransitionLayout 的作用域与配对 key 传进来；
    // 不传则保持「自建作用域 + 淡入」的原有行为。
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    artworkSharedKey: String? = null,
    domainLabel: String? = null,
    isNeteasePlaylist: Boolean? = null,
) {
    val context = LocalContext.current.applicationContext
    val client = remember(context) {    NeteaseLibraryClient(cookieProvider = { NeteaseSessionStore.readCookie(context) })
    }
    if (!LocalMeloXListDetail.current && sharedTransitionScope != null && animatedVisibilityScope != null) {
        MeloXPlaylistDetailScreen(
            initialPlaylist = playlist,
            client = client,
            onBack = onBack,
            sharedTransitionScope = sharedTransitionScope,
            animatedVisibilityScope = animatedVisibilityScope,
            onModalVisibilityChanged = onModalVisibilityChanged,
            artworkSharedKey = artworkSharedKey,
            domainLabel = domainLabel,
            isNeteasePlaylist = isNeteasePlaylist,
        )
    } else {
        SharedTransitionLayout(Modifier.fillMaxSize()) {
            AnimatedVisibility(visible = true) {
                MeloXPlaylistDetailScreen(
                    initialPlaylist = playlist,
                    client = client,
                    onBack = onBack,
                    sharedTransitionScope = this@SharedTransitionLayout,
                    animatedVisibilityScope = this,
                    onModalVisibilityChanged = onModalVisibilityChanged,
                    artworkSharedKey = artworkSharedKey,
                    domainLabel = domainLabel,
                    isNeteasePlaylist = isNeteasePlaylist,
                )
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun MeloXUnifiedAlbumDetailScreen(
    albumId: Long,
    onBack: () -> Unit,
    onModalVisibilityChanged: (Boolean) -> Unit = {},
) {
    val placeholder = remember(albumId) {
        NeteasePlaylistSummary(
            id = albumId,
            name = "专辑",
            coverUrl = null,
            trackCount = 0,
            creatorName = "网易云音乐",
        )
    }
    val context = LocalContext.current.applicationContext
    val client = remember(context) {
        NeteaseLibraryClient(cookieProvider = { NeteaseSessionStore.readCookie(context) })
    }
    SharedTransitionLayout(Modifier.fillMaxSize()) {
        AnimatedVisibility(visible = true) {
            MeloXPlaylistDetailScreen(
                initialPlaylist = placeholder,
                client = client,
                onBack = onBack,
                sharedTransitionScope = this@SharedTransitionLayout,
                animatedVisibilityScope = this,
                onModalVisibilityChanged = onModalVisibilityChanged,
                albumId = albumId,
            )
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun MeloXUnifiedProviderAlbumDetailScreen(
    album: MusicAlbumSummary,
    onBack: () -> Unit,
    // 与 MeloXUnifiedPlaylistDetailScreen 同款：入口页（搜索页等）若要把结果卡片
    // 封面一镜到底接到详情 hero，就把自己顶层的 SharedTransitionLayout 作用域与
    // 配对 key 传进来；不传则维持「自建作用域 + 淡入」。
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    artworkSharedKey: String? = null,
    onModalVisibilityChanged: (Boolean) -> Unit = {},
) {
    // 网易云专辑没有 AlbumCapability（NeteaseProvider 不实现）：经典收藏
    // 专辑点击曾落到 provider 详情恒报「不提供专辑详情能力」。网易云 id
    // 直达统一专辑详情（与 Sonify CollectedAlbums 同一条链）。
    val neteaseAlbumId = album.id.takeIf {
        it.sourceId.builtIn == MusicSource.Netease
    }?.value?.toLongOrNull()?.takeIf { it > 0L }
    val legacyId = remember(album.id) {
        album.id.toString().hashCode().toLong().let { value -> if (value >= 0L) -value - 1L else value }
    }
    if (neteaseAlbumId != null) {
        MeloXUnifiedAlbumDetailScreen(
            albumId = neteaseAlbumId,
            onBack = onBack,
            onModalVisibilityChanged = onModalVisibilityChanged,
        )
        return
    }
    val placeholder = remember(album, legacyId) {
        NeteasePlaylistSummary(
            id = legacyId,
            name = album.title,
            coverUrl = album.artworkUrl,
            trackCount = album.trackCount?.toInt() ?: 0,
            creatorName = album.artists.joinToString(" / ") { it.name },
        )
    }
    val context = LocalContext.current.applicationContext
    val client = remember(context) {
        NeteaseLibraryClient(cookieProvider = { NeteaseSessionStore.readCookie(context) })
    }
    if (!LocalMeloXListDetail.current && sharedTransitionScope != null && animatedVisibilityScope != null) {
        MeloXPlaylistDetailScreen(
            initialPlaylist = placeholder,
            client = client,
            onBack = onBack,
            sharedTransitionScope = sharedTransitionScope,
            animatedVisibilityScope = animatedVisibilityScope,
            onModalVisibilityChanged = onModalVisibilityChanged,
            providerAlbum = album,
            artworkSharedKey = artworkSharedKey,
        )
    } else {
        SharedTransitionLayout(Modifier.fillMaxSize()) {
            AnimatedVisibility(visible = true) {
                MeloXPlaylistDetailScreen(
                    initialPlaylist = placeholder,
                    client = client,
                    onBack = onBack,
                    sharedTransitionScope = this@SharedTransitionLayout,
                    animatedVisibilityScope = this,
                    onModalVisibilityChanged = onModalVisibilityChanged,
                    providerAlbum = album,
                    artworkSharedKey = artworkSharedKey,
                )
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun MeloXPlaylistDetailScreen(
    initialPlaylist: NeteasePlaylistSummary,
    client: NeteaseLibraryClient,
    onBack: () -> Unit,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
    onModalVisibilityChanged: (Boolean) -> Unit,
    onSongLikeChanged: (SearchSong, Boolean) -> Unit = { _, _ -> },
    // ★ 取消收藏成功后回调，让资料库列表刷新（该歌单应从收藏列表消失）。
    onLibraryChanged: () -> Unit = {},
    albumId: Long? = null,
    providerAlbum: MusicAlbumSummary? = null,
    providedSongs: List<SearchSong>? = null,
    providedSource: MusicSource? = null,
    onRefreshProvidedSongs: (() -> Unit)? = null,
    onRemoveFromPlaylist: ((SearchSong) -> Unit)? = null,
    /**
     * 网易云系统歌单「我喜欢的音乐」的 id（来自资料库快照 `likedPlaylistId`）。
     * 它既不能删除也不能取消订阅，详情页据此隐藏收藏按钮。（2026-10-07）
     */
    likedPlaylistId: Long? = null,
    // 由入口页（首页/发现页/搜索）指定的共享元素 key，用于把列表卡片
    // 的封面一镜到底地 morph 到详情 hero。null 时退回本页默认 key。
    artworkSharedKey: String? = null,
    /** 域徽标（本地/云端 · WebDAV/平台名）；null 时按歌单字段推导。 */
    domainLabel: String? = null,
    /**
     * 是否真·网易云在线歌单。云端正 id、本地歌单、provider 歌单都不是；
     * null 时按字段保守推导（providedSongs 列表默认不是网易云歌单）。
     */
    isNeteasePlaylist: Boolean? = null,
) {
    val context = LocalContext.current
    val detailWindow = rememberMeloXWindowInfo()
    val appContext = context.applicationContext
    val scope = rememberCoroutineScope()
    val cache = remember(appContext) { NeteaseLibraryCache(appContext) }
    val accountClient = remember(appContext) {
        NeteaseSearchClient(cookieProvider = { NeteaseSessionStore.readCookie(appContext) })
    }
    val operationsClient = remember(appContext) {
        NeteaseMusicOperationsClient(cookieProvider = { NeteaseSessionStore.readCookie(appContext) })
    }
    val albumClient = remember(appContext) {
        NeteaseCollectionDetailsClient(cookieProvider = { NeteaseSessionStore.readCookie(appContext) })
    }
    val providerAlbumCapability = remember(providerAlbum?.id?.sourceId, appContext) {
        providerAlbum?.let { backing ->
            MeloXMusicProviders.create(appContext)[backing.id.sourceId] as? AlbumCapability
        }
    }
    val providerPlaylist = initialPlaylist.providerPlaylist
    val providerSyncCandidate = remember(providerPlaylist?.id?.sourceId, appContext) {
        providerPlaylist?.let { backing ->
            MeloXMusicProviders.create(appContext)[backing.id.sourceId] as? PlaylistSyncCapability
        }
    }
    val providerPlaylistCapability = remember(providerPlaylist?.id?.sourceId, appContext) {
        providerPlaylist?.let { backing ->
            MeloXMusicProviders.create(appContext)[backing.id.sourceId] as? PlaylistCapability
        }
    }
    val isProviderPlaylist = providerPlaylist != null
    val isAlbum = albumId != null || providerAlbum != null
    // 域不从第一首歌推导：空歌单/混源歌单都会误判。只认歌单自身字段与入口显式参数。
    val collectionSource = providerPlaylist?.id?.sourceId?.builtIn
        ?: providerAlbum?.id?.sourceId?.builtIn ?: providedSource
    val collectionSourceId = providerPlaylist?.id?.sourceId ?: providerAlbum?.id?.sourceId ?:
        providedSource?.let(com.lladlam.melox.core.music.model.SourceId::fromBuiltIn)
    val isProviderCollection = isProviderPlaylist || providerAlbum != null || collectionSource != null
    val canDownloadCollection = remember(collectionSourceId) {
        // Declared Download capability for built-ins too: Spotify
        // implements DownloadCapability only to refuse (no Download in
        // its capability set) and must not be downloadable via a
        // built-in bypass. Qishui keeps its playback-resolution path,
        // matching the song-actions overlay / batch sheet gate.
        collectionSourceId == null ||
            collectionSourceId.builtIn == MusicSource.Netease ||
            MeloXMusicProviders.create(appContext)[collectionSourceId]?.let { provider ->
                (provider is DownloadCapability &&
                    provider.supports(com.lladlam.melox.core.music.provider.MusicCapability.Download)) ||
                    (provider is com.lladlam.melox.core.music.provider.PlaybackCapability &&
                        provider !is DownloadCapability &&
                        collectionSourceId.builtIn == MusicSource.Qishui)
            } == true
    }
    // retained 详情按账号隔离 + 回前台重读：换号后同 id 歌单不得恢复旧账号详情，
    // 也不能拿旧详情对新账号发写操作。
    var detailResumeTick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { detailResumeTick++ }
    val detailAccountKey = remember(collectionSource, detailResumeTick) {
        providerAccountKey(appContext, collectionSource ?: MusicSource.Netease)
    }
    var detail by rememberRetainedPageState(
        initialPlaylist.id, collectionSourceId, domainLabel, isNeteasePlaylist, detailAccountKey,
    ) { mutableStateOf<NeteasePlaylistDetail?>(null) }
    var detailLoaded by rememberRetainedPageState(
        initialPlaylist.id, collectionSourceId, domainLabel, isNeteasePlaylist, detailAccountKey,
    ) { mutableStateOf(false) }
    val providerSync = providerSyncCandidate.takeUnless {
        (detail?.summary?.providerPlaylist ?: providerPlaylist)?.isEditable == false
    }
    var loading by remember(initialPlaylist.id) { mutableStateOf(detail == null) }
    val pagedBilibiliPlaylist = providerPlaylist?.id?.sourceId?.builtIn == MusicSource.Bilibili && providedSongs == null
    var providerPage by rememberRetainedPageState(initialPlaylist.id, detailAccountKey) { mutableStateOf(1) }
    var providerHasMore by rememberRetainedPageState(initialPlaylist.id, detailAccountKey) { mutableStateOf(false) }
    var providerLoadingMore by remember(initialPlaylist.id) { mutableStateOf(false) }
    var providerPageError by remember(initialPlaylist.id) { mutableStateOf<String?>(null) }
    var providerLoadGeneration by remember(initialPlaylist.id) { mutableStateOf(0) }
    var errorMessage by remember(initialPlaylist.id) { mutableStateOf<String?>(null) }
    var searchQuery by rememberSaveable(initialPlaylist.id) { mutableStateOf("") }
    var showPlaylistActions by remember(initialPlaylist.id) { mutableStateOf(false) }
    var showBatchDownload by remember(initialPlaylist.id) { mutableStateOf(false) }
    var selectedTrackAction by rememberRetainedPageState(initialPlaylist.id, detailAccountKey) { mutableStateOf<SearchSong?>(null) }
    var swipeRevealedKey by remember(initialPlaylist.id) { mutableStateOf<String?>(null) }
    var showProviderRename by remember(initialPlaylist.id) { mutableStateOf(false) }
    var providerSyncTrack by remember(initialPlaylist.id) { mutableStateOf<SearchSong?>(null) }
    var providerSyncBusy by remember(initialPlaylist.id) { mutableStateOf(false) }
    var providerSyncError by remember(initialPlaylist.id) { mutableStateOf<String?>(null) }
    var isSaved by remember(initialPlaylist.id) { mutableStateOf<Boolean?>(null) }
    // ★ 自创歌单标记（2026-10-09）：由 userPlaylists 查询结果确定，不依赖
    //   displayed.creatorUserId —— 从列表/首页进入详情时该字段常为 null，
    //   导致自创歌单取消收藏被误判成「退订别人的歌单」，走了无效的
    //   setPlaylistSubscribed(false) ⇒ 「收藏生效了，取消删除却不行」。
    var isOwnedPlaylist by remember(initialPlaylist.id) { mutableStateOf<Boolean?>(null) }
    var currentUserId by remember(initialPlaylist.id) { mutableStateOf<Long?>(null) }
    var savingPlaylist by remember(initialPlaylist.id) { mutableStateOf(false) }
    var palette by remember(initialPlaylist.coverUrl) { mutableStateOf(MeloXDetailPalette.LightFallback) }
    var sortMode by rememberSaveable(initialPlaylist.id) { mutableStateOf(MeloXPlaylistSortMode.Original) }
    var pendingRemoveTrack by remember(initialPlaylist.id) { mutableStateOf<SearchSong?>(null) }
    var showDeleteOwnPlaylistConfirm by remember(initialPlaylist.id) { mutableStateOf(false) }
    var deleteOwnPlaylistError by remember(initialPlaylist.id) { mutableStateOf<String?>(null) }

    DisposableEffect(showPlaylistActions, showBatchDownload, selectedTrackAction, showProviderRename, providerSyncTrack) {
        val visible = showProviderRename || providerSyncTrack != null ||
            showPlaylistActions || showBatchDownload || selectedTrackAction != null
        onModalVisibilityChanged(visible)
        onDispose {
            if (visible) onModalVisibilityChanged(false)
        }
    }

    suspend fun refreshSavedState() {
        if (isAlbum) return
        if (isNeteasePlaylist == false) {
            isSaved = null
            isOwnedPlaylist = false
            return
        }
        if (initialPlaylist.isMeloXLocal) {
            isSaved = null
            isOwnedPlaylist = false
            return
        }
        if (isProviderCollection) {
            isSaved = null
            return
        }
        // ⚠ 系统歌单「我喜欢的音乐」既不能删除也不能取消订阅 —— 网易云的
        //   `/api/playlist/subscribe` 与 `/api/playlist/delete` 对它都是无效操作，
        //   此前点了毫无反应。这里直接不给按钮（isSaved = null ⇒ showSaveAction = false）。
        if (likedPlaylistId != null && initialPlaylist.id == likedPlaylistId) {
            isSaved = null
            return
        }
        val cookie = NeteaseSessionStore.readCookie(appContext)
        if (!NeteaseSessionStore.containsMusicU(cookie)) {
            isSaved = null
            return
        }
        runCatching {
            val profile = accountClient.accountProfile(cookie)
            currentUserId = profile.userId
            val playlists = withContext(Dispatchers.IO) {
                client.userPlaylistsBlocking(profile.userId)
            }
            val saved = playlists.any { it.id == initialPlaylist.id }
            // ⚠ 收藏的别人歌单也会出现在 /api/user/playlist 返回里，
            //   不能只凭「在列表里」判自创 ⇒ 必须核对创建者就是当前用户（2026-10-09）。
            //   否则收藏的别人歌单取消收藏会误走 deletePlaylist ⇒ 网易云拒绝「无权操作歌单」。
            val owned = playlists.any { it.id == initialPlaylist.id && it.creatorUserId == profile.userId }
            saved to owned
        }.onSuccess { (saved, owned) ->
            isSaved = saved
            isOwnedPlaylist = owned
        }
    }

    suspend fun refreshPlaylist() {
        detailLoaded = false
        providerLoadGeneration++
        providerHasMore = false
        providerPageError = null
        loading = true
        errorMessage = null
        if (providedSongs != null) {
            detail = NeteasePlaylistDetail(summary = initialPlaylist, songs = providedSongs)
            detailLoaded = true
            // ⚠ 不在此清 isSaved（2026-10-06）：收藏态由**另一个** LaunchedEffect 的
            //   refreshSavedState() 异步查得。若这里写 isSaved = null，而 refreshPlaylist
            //   又后于它完成，就会把已查到的收藏态覆盖成 null ⇒ ✓ 按钮退回「＋」⇒
            //   再点是「再收藏一次」，收藏/取消收藏再也切不动（用户报的「再点一次勾应取消收藏」）。
            //   providedSongs 只提供歌曲列表，与收藏态无关，本来就不该碰它。
            loading = false
            return
        }
        if (providerAlbum != null) {
            val capability = providerAlbumCapability
            if (capability == null) {
                errorMessage = "${providerAlbum.id.sourceId.displayName} 当前不提供专辑详情能力"
                loading = false
                return
            }
            runCatching {
                withContext(Dispatchers.IO) { capability.loadAllAlbumTracks(providerAlbum) }
            }.onSuccess { album ->
                detail = NeteasePlaylistDetail(
                    summary = initialPlaylist.copy(
                        name = album.summary.title,
                        coverUrl = album.summary.artworkUrl,
                        trackCount = album.tracks.size,
                        creatorName = album.summary.artists.joinToString(" / ") { it.name },
                    ),
                    songs = album.tracks.map(MeloXLegacyUiBridge::track),
                )
            }.onFailure { errorMessage = it.meloXUserMessage("专辑加载失败") }
        } else if (albumId != null) {
            runCatching { albumClient.albumDetail(albumId) }
                .onSuccess { album ->
                    detail = NeteasePlaylistDetail(
                        summary = NeteasePlaylistSummary(
                            id = album.album.id,
                            name = album.album.name,
                            coverUrl = album.album.artworkUrl,
                            trackCount = album.songs.size,
                            creatorName = album.album.artistText,
                            description = listOfNotNull(
                                album.album.releaseDate?.let { "发行日期：$it" },
                                album.description,
                            ).joinToString("\n").takeIf(String::isNotBlank),
                        ),
                        songs = album.songs,
                    )
                    isSaved = album.subscribed
                }
                .onFailure { errorMessage = it.meloXUserMessage("专辑加载失败") }
        } else if (providerPlaylist != null) {
            val capability = providerPlaylistCapability
            if (capability == null) {
                errorMessage = "${providerPlaylist.id.sourceId.displayName} 当前不提供歌单详情能力"
                loading = false
                return
            }
            runCatching {
                withContext(Dispatchers.IO) {
                    if (pagedBilibiliPlaylist) capability.playlistDetail(providerPlaylist, page = 1, pageSize = 20)
                    else capability.loadAllPlaylistTracks(providerPlaylist, pageSize = 200)
                }
            }.onSuccess { providerDetail ->
                detail = MeloXLegacyUiBridge.playlistDetail(providerDetail)
                if (pagedBilibiliPlaylist) {
                    providerPage = 1
                    providerHasMore = providerDetail.hasMore ?: (providerDetail.tracks.size.toLong() < (providerDetail.total ?: 0L))
                }
            }.onFailure { errorMessage = it.meloXUserMessage("歌单加载失败") }
        } else {
            // Render the summary + first 100 tracks as soon as playlist/detail
            // returns, then fill the remaining track ids in parallel. Large
            // playlists used to keep the spinner until every 100-id batch
            // finished serially.
            val fast = runCatching {
                withContext(Dispatchers.IO) { client.playlistDetailFastBlocking(initialPlaylist.id) }
            }.getOrNull()
            if (fast != null) {
                detail = fast
                loading = false
            }
            runCatching { client.playlistDetail(initialPlaylist.id) }
                .onSuccess { fresh ->
                    // 同一道护栏：补齐失败的 id 不许把歌从列表里抹掉（见 [reconcilePlaylistDetail]）。
                    val trusted = reconcilePlaylistDetail(fresh, cache.loadPlaylistDetail(initialPlaylist.id))
                    detail = trusted
                    cache.savePlaylistDetail(initialPlaylist.id, trusted)
                }
                .onFailure { errorMessage = it.meloXUserMessage("歌单加载失败") }
        }
        detailLoaded = detail != null && errorMessage == null
        loading = false
    }

    suspend fun loadNextProviderPage() {
        val playlist = providerPlaylist ?: return
        val capability = providerPlaylistCapability ?: return
        if (!pagedBilibiliPlaylist || loading || providerLoadingMore || !providerHasMore) return
        val generation = providerLoadGeneration
        providerLoadingMore = true
        providerPageError = null
        try {
            val nextPage = providerPage + 1
            val next = withContext(Dispatchers.IO) { capability.playlistDetail(playlist, page = nextPage, pageSize = 20) }
            if (generation != providerLoadGeneration) return
            val mapped = MeloXLegacyUiBridge.playlistDetail(next)
            // 直接追加：歌单内同歌重复是合法出现，按 id 去重会误删。
            val merged = detail?.songs.orEmpty() + mapped.songs
            detail = mapped.copy(songs = merged)
            providerPage = nextPage
            providerHasMore = next.hasMore ?: next.tracks.isNotEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (generation == providerLoadGeneration) providerPageError = error.meloXUserMessage("下一页加载失败")
        } finally {
            providerLoadingMore = false
        }
    }

    LaunchedEffect(initialPlaylist.id, providerPlaylist?.id, providedSongs, detailAccountKey) {
        // Supplied lists (daily recommendations, charts, radar) are already loaded.
        // Their synthetic IDs have no disk cache and must never pass through the
        // process-wide network refresh gate: it suppresses the second open/restore.
        if (providedSongs != null) {
            // ⚠ 2026-10-18：外部已提供歌曲（每日推荐/热歌榜/私人雷达等一次性列表）必须
            //   直接采用，不走缓存/冷启动刷新。两个原因：
            //   ① 这里的 playlist 是「假歌单」（id 为负，由标题哈希生成），远端没有
            //      详情可拉；
            //   ② `refreshedPlaylists` 是进程内静态 Set——同 id 第二次进入时
            //      beginPlaylistColdStartRefresh 直接返回 false ⇒ refreshPlaylist
            //      不被调用 ⇒ loading 永远停在 true ⇒ 一直转圈（用户报「歌曲加载不出来」）。
            detail = NeteasePlaylistDetail(summary = initialPlaylist, songs = providedSongs)
            loading = false
        } else if (isAlbum || providerPlaylist != null) {
            if (detail == null || !detailLoaded) refreshPlaylist()
        } else {
            if (detail == null) cache.loadPlaylistDetail(initialPlaylist.id)?.let {
                detail = it
                detailLoaded = true
            }
            loading = detail == null
            if (detail == null || !detailLoaded || NeteaseLibraryCache.beginPlaylistColdStartRefresh(initialPlaylist.id, cache.cacheDir)) {
                refreshPlaylist()
            }
        }
    }

    LaunchedEffect(initialPlaylist.id, isProviderPlaylist, detailAccountKey) {
        refreshSavedState()
    }

    val displayed = detail?.summary ?: initialPlaylist
    // 真·网易云歌单判定：显式参数优先；否则只有非本地、非 provider、
    // 非 providedSongs 的正 id 才算（云端正 id/本地正哈希不算）。
    val resolvedIsNeteasePlaylist = isNeteasePlaylist ?: (
        !isAlbum && !initialPlaylist.isMeloXLocal && providerPlaylist == null &&
            providedSongs == null && displayed.id > 0L
        )
    val resolvedDomainLabel = domainLabel ?: when {
        isAlbum -> providerAlbum?.id?.sourceId?.displayName ?: "网易云"
        displayed.isMeloXLocal -> "本地"
        displayed.providerPlaylist != null ->
            displayed.providerPlaylist.id.sourceId.displayName
        else -> "网易云"
    }
    // 只有真·网易云歌单才走服务端「云端随机」/心动/订阅/分析。
    val cloudPlaylistId = if (resolvedIsNeteasePlaylist) {
        displayed.id.takeIf { it > 0L }
    } else {
        null
    }
    val songs = detail?.songs.orEmpty()
    val ownedPlaylistId = displayed.id.takeIf {
        resolvedIsNeteasePlaylist &&
        displayed.creatorUserId != null && displayed.creatorUserId == currentUserId
    }

    // Save toggle, graded by reversibility: deleting an OWN playlist is
    // irreversible and only runs after the destructive confirm below;
    // unsubscribing someone else's playlist / an album is reversible and
    // gets an undo snackbar; subscribing is silent (button flips).
    fun performToggleSaved(desired: Boolean, isOwnPlaylist: Boolean) {
        if (savingPlaylist) return
        savingPlaylist = true
        // Optimistic update; rolled back on failure.
        isSaved = desired
        val targetId = displayed.id
        val targetName = displayed.name
        scope.launch {
            try {
                withTimeout(15_000) {
                    if (isAlbum) {
                        albumClient.setAlbumSubscribed(targetId, desired)
                    } else if (isOwnPlaylist) {
                        operationsClient.deletePlaylist(targetId)
                    } else {
                        operationsClient.setPlaylistSubscribed(targetId, desired)
                    }
                }
                if (isOwnPlaylist) {
                    showDeleteOwnPlaylistConfirm = false
                    onLibraryChanged()
                    onBack()
                } else {
                    if (!desired) {
                        onLibraryChanged()
                        MeloXUndoSnackbar.show(
                            if (isAlbum) "已取消收藏专辑「$targetName」"
                            else "已取消收藏「$targetName」",
                        ) {
                            scope.launch {
                                runCatching {
                                    withTimeout(15_000) {
                                        if (isAlbum) {
                                            albumClient.setAlbumSubscribed(targetId, true)
                                        } else {
                                            operationsClient.setPlaylistSubscribed(targetId, true)
                                        }
                                    }
                                }.onSuccess {
                                    isSaved = true
                                    onLibraryChanged()
                                }.onFailure {
                                    MeloXToast.show(context, it.meloXUserMessage("恢复收藏失败"))
                                }
                            }
                        }
                    }
                }
            } catch (error: Exception) {
                isSaved = !desired
                val message = if (error is TimeoutCancellationException) {
                    if (isAlbum) "专辑收藏操作超时，请重试" else "歌单收藏操作超时，请重试"
                } else {
                    error.meloXUserMessage(if (isAlbum) "专辑收藏操作失败" else "歌单收藏操作失败")
                }
                errorMessage = message
                if (isOwnPlaylist) {
                    // Stay in the confirm dialog with the error inline so
                    // retry keeps its context.
                    deleteOwnPlaylistError = message
                } else {
                    MeloXToast.show(context, message)
                }
            } finally {
                savingPlaylist = false
            }
        }
    }

    LaunchedEffect(displayed.coverUrl) {
        palette = MeloXDetailPaletteProvider.paletteFor(displayed.coverUrl)
    }

    val foreground = if (palette.prefersDarkAppearance) Color.White else Color.Black
    val secondary = foreground.copy(alpha = 0.62f)
    val orderedSongs = remember(songs, sortMode) {
        when (sortMode) {
            MeloXPlaylistSortMode.Original -> songs
            MeloXPlaylistSortMode.Title -> songs.sortedBy { it.name.lowercase() }
            MeloXPlaylistSortMode.Artist -> songs.sortedWith(compareBy({ it.artists.lowercase() }, { it.name.lowercase() }))
            MeloXPlaylistSortMode.Album -> songs.sortedWith(compareBy({ it.album.lowercase() }, { it.name.lowercase() }))
        }
    }
    val filteredSongs = remember(orderedSongs, searchQuery) {
        val query = searchQuery.trim().lowercase()
        if (query.isEmpty()) orderedSongs else orderedSongs.filter { song ->
            song.name.lowercase().contains(query) ||
                song.artists.lowercase().contains(query) ||
                song.album.lowercase().contains(query)
        }
    }
    // 搜索结果每一行在完整（排序后）列表中的下标：点播从该次出现开始，
    // 队列仍是完整列表，不被搜索截断；重复歌曲点第 2 份从第 2 份开始。
    val filteredOriginalIndices = remember(orderedSongs, filteredSongs) {
        val used = BooleanArray(orderedSongs.size)
        filteredSongs.map { song ->
            var found = -1
            for (i in orderedSongs.indices) {
                if (!used[i] && orderedSongs[i] === song) { found = i; break }
            }
            if (found < 0) {
                for (i in orderedSongs.indices) {
                    if (!used[i] && orderedSongs[i].id == song.id) { found = i; break }
                }
            }
            if (found >= 0) used[found] = true
            found
        }
    }

    // ==========================================
    // 1. 下拉懸停搜索欄：核心物理阻力與動畫狀態
    // ==========================================
    val density = LocalDensity.current
    val searchBarMaxHeightPx = with(density) { 64.dp.toPx() }
    val searchOffset = remember { Animatable(0f) }

    val searchScrollConnection = remember(searchBarMaxHeightPx) {
        object : NestedScrollConnection {
            // 新增：追蹤手勢狀態，實現「硬停頓 (Hard Stop)」
            private var lastEventTime = 0L
            private var hasScrolledListInGesture = false

            private fun checkResetGesture() {
                val now = System.currentTimeMillis()
                // 如果距離上次接收到滑動事件超過 200 毫秒 (手指鬆開重新按下)，重置手勢狀態
                if (now - lastEventTime > 200L) {
                    hasScrolledListInGesture = false
                }
                lastEventTime = now
            }

            override fun onPreScroll(
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                checkResetGesture()

                // 1. 手指上滑時：絕對優先收起搜索欄
                if (available.y < 0 && searchOffset.value > 0f) {
                    val currentOffset = searchOffset.value
                    val newVal = currentOffset + available.y // available.y 是負數

                    if (newVal >= 0f) {
                        scope.launch { searchOffset.snapTo(newVal) }
                        return Offset(0f, available.y)
                    } else {
                        scope.launch { searchOffset.snapTo(0f) }
                        return Offset(0f, -currentOffset)
                    }
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                checkResetGesture()

                // 核心攔截邏輯：只要這個手勢曾經讓列表滾動過 (consumed.y != 0)，就立刻標記
                if (consumed.y != 0f) {
                    hasScrolledListInGesture = true
                }

                // 2. 下拉拉出搜尋欄：必須滿足「非慣性滑動」且「本次手勢完全沒有滾動過列表」
                if (available.y > 0 && !source.toString().contains("Fling")) {
                    if (!hasScrolledListInGesture) {
                        val currentOffset = searchOffset.value

                        if (currentOffset < searchBarMaxHeightPx) {
                            val effectiveDrag = available.y * 0.5f
                            val newVal = currentOffset + effectiveDrag

                            if (newVal <= searchBarMaxHeightPx) {
                                scope.launch { searchOffset.snapTo(newVal) }
                                return Offset(0f, available.y)
                            } else {
                                scope.launch { searchOffset.snapTo(searchBarMaxHeightPx) }
                                val consumedActualDrag = (searchBarMaxHeightPx - currentOffset) / 0.5f
                                return Offset(0f, consumedActualDrag)
                            }
                        }
                    }
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (searchOffset.value > 0f && searchOffset.value < searchBarMaxHeightPx) {
                    if (searchOffset.value > searchBarMaxHeightPx / 2 || available.y > 500f) {
                        searchOffset.animateTo(searchBarMaxHeightPx, tween(250))
                    } else {
                        searchOffset.animateTo(0f, tween(250))
                    }
                    return available
                }
                return Velocity.Zero
            }
        }
    }

    // Intercept the system / predictive back gesture so leaving the detail
    // returns to the previous screen instead of falling through to the OS
    // (which would drop the user to the launcher). Modal overlays declared
    // later in this composable register their own BackHandler and still win
    // while open, so this only fires when no sheet is showing.
    BackHandler(onBack = onBack)

    PullToRefreshBox(
        isRefreshing = loading && detail != null,
        onRefresh = { scope.launch { refreshPlaylist() } },
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // Keep the exact MeloX artwork-driven background renderer for every source.
        MeloXFlowingLightBackdrop(
            artworkUrl = displayed.coverUrl,
            isPlaying = false,
            modifier = Modifier.fillMaxSize(),
        )
        // The animated backdrop can drift darker or lighter than the source
        // artwork used by the palette sampler. Add Apple's legibility layer so
        // the chosen foreground remains readable throughout that motion.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    if (palette.prefersDarkAppearance) {
                        Color.Black.copy(alpha = 0.26f)
                    } else {
                        Color.White.copy(alpha = 0.46f)
                    },
                ),
        )

        // 【核心修改】：替换原本割裂的 Column，改用 Box 叠加布局，实现真正的全屏边缘沉浸感 (Edge-to-Edge)
        Box(
            modifier = Modifier
                .fillMaxSize()
                // ⚠ 用**稳定**的状态栏高度，不用 `statusBarsPadding()`：后者吃「可见值」，
                //   沉浸 `hide()` 时归 0、退出 `show()` 时弹回真实高度 ⇒ 页面跟着上下跳。
                //   改吃稳定值 ⇒ 位置恒定、不再跳。
                .padding(top = rememberMeloXStableStatusBarHeight())
                .let {
                    if (MeloXSettingsRuntime.playlistSearchBarHidden) it.nestedScroll(searchScrollConnection)
                    else it
                },
        ) {
            // 1. 顶部悬浮层：利用 zIndex(1f) 确保 Toolbar 和搜索栏永远盖在列表最上方
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .zIndex(1f)
            ) {
                MeloXPlaylistToolbar(
                    foreground = foreground,
                    onBack = onBack,
                    onShare = {
                        if (providerAlbum != null) {
                            shareProviderAlbum(context, providerAlbum)
                        } else if (isAlbum) {
                            MeloXNeteaseResourceShareActivity.launch(
                                context,
                                "album",
                                displayed.id,
                                displayed.name,
                                "https://music.163.com/album?id=${displayed.id}",
                            )
                        } else {
                            scope.launch { sharePlaylistFromDetail(context, displayed, collectionSource, songs) }
                        }
                    },
                    showMore = true,
                    onMore = {
                        showPlaylistActions = true
                    },
                    moreMenu = {
                        MeloXPlaylistActionsOverlay(
                            playlist = displayed,
                            visible = showPlaylistActions,
                            onDismiss = { showPlaylistActions = false },
                            onRefresh = { if (onRefreshProvidedSongs != null) onRefreshProvidedSongs() else scope.launch { refreshPlaylist() } },
                            onBatchDownload = { showBatchDownload = true },
                            onAnalyzePlaylist = {
                                ContextCompat.startForegroundService(
                                    context,
                                    Intent(context, MeloXPlaybackService::class.java).apply {
                                        action = MeloXPlaybackService.ACTION_ANALYZE_PLAYLIST
                                        putExtra(MeloXPlaybackService.EXTRA_INTERNAL_TOKEN, MeloXPlaybackService.internalActionToken)
                                        putExtra(MeloXPlaybackService.EXTRA_ANALYSIS_SOURCE, MusicSource.Netease.storageValue)
                                        putExtra(MeloXPlaybackService.EXTRA_ANALYSIS_PLAYLIST_ID, displayed.id.toString())
                                    },
                                )
                            },
                            sortMode = sortMode,
                            onSortModeChanged = { sortMode = it },
                            providerCollection = isProviderCollection || !resolvedIsNeteasePlaylist,
                            isNeteasePlaylist = resolvedIsNeteasePlaylist && !isAlbum,
                            canDownload = canDownloadCollection,
                            onEdit = if (providerSync != null && !isAlbum) ({ showProviderRename = true }) else null,
                            onShare = {
                                if (providerAlbum != null) {
                                    shareProviderAlbum(context, providerAlbum)
                                } else if (isAlbum) {
                                    MeloXNeteaseResourceShareActivity.launch(context, "album", displayed.id, displayed.name, "https://music.163.com/album?id=${displayed.id}")
                                } else {
                                    scope.launch { sharePlaylistFromDetail(context, displayed, collectionSource, songs) }
                                }
                            },
                            playlistManagement = !isAlbum && resolvedIsNeteasePlaylist,
                        )
                    },
                )

                if (MeloXSettingsRuntime.playlistSearchBarHidden) {
                    // 【隐藏式搜索栏】：利用动态 Height 实现完全折叠与展开
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(with(density) { searchOffset.value.toDp() })
                            .clipToBounds(),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        MeloXPlaylistSearchField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            foreground = foreground,
                            modifier = Modifier
                                .padding(start = 18.dp, end = 18.dp, bottom = 10.dp)
                                .height(44.dp)
                        )
                    }
                } else {
                    MeloXPlaylistSearchField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        foreground = foreground,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                    )
                }
            } // 悬浮层 Column 结束

            // 2. 原始的歌曲列表：利用 zIndex(0f) 放在底层，满铺全屏幕，滑动时内容自然穿透到悬浮层底部
            LazyVerticalGrid(
                columns = GridCells.Fixed(if (detailWindow.supportsTwoPane) 2 else 1),
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(0f)
                    .let {
                        if (MeloXSettingsRuntime.playlistSearchBarHidden) {
                            it.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                              .drawWithContent {
                                  drawContent()
                                  val topFadePx = 58.dp.toPx() + (64.dp.toPx() - searchOffset.value)
                                  val fadeFraction = (topFadePx / size.height).coerceIn(0f, 1f)
                                  drawRect(
                                      brush = Brush.verticalGradient(
                                          0.0f to Color.Transparent,
                                          fadeFraction to Color.Black,
                                          1.0f to Color.Black
                                      ),
                                      blendMode = BlendMode.DstIn
                                  )
                              }
                              .layout { measurable, constraints ->
                                  val searchBarMaxPx = 64.dp.toPx()
                                  val extraHeight = searchBarMaxPx.roundToInt()
                                  val collapseAmount = (searchBarMaxPx - searchOffset.value).roundToInt()
                                  val placeable = measurable.measure(
                                      constraints.copy(
                                          minHeight = constraints.minHeight + extraHeight,
                                          maxHeight = constraints.maxHeight + extraHeight
                                      )
                                  )
                                  layout(placeable.width, placeable.height - extraHeight) {
                                      placeable.place(0, -collapseAmount)
                                  }
                              }
                        } else {
                            // Classic Mode: Restrict the drawing bounds of the list to be exactly below the header.
                            it.padding(top = 122.dp)
                        }
                    },
                state = rememberLazyGridState(),
                contentPadding = PaddingValues(
                    start = if (detailWindow.supportsTwoPane) detailWindow.gutter else 0.dp,
                    end = if (detailWindow.supportsTwoPane) detailWindow.gutter else 0.dp,
                    top = if (MeloXSettingsRuntime.playlistSearchBarHidden) 122.dp else 0.dp,
                    bottom = MeloXBottomContentClearance + if (MeloXSettingsRuntime.playlistSearchBarHidden) 64.dp else 0.dp,
                ),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    MeloXStandardPlaylistHero(
                        playlist = displayed,
                        tracks = filteredSongs,
                        foreground = foreground,
                        secondary = secondary,
                        sourceLabel = resolvedDomainLabel,
                        onPlay = {
                            PlaybackCommands.playAll(
                                context = context,
                                songs = filteredSongs,
                                onFailure = { errorMessage = it.meloXUserMessage("播放失败") },
                                playlistId = cloudPlaylistId,
                            )
                        },
                        onShuffle = {
                            PlaybackCommands.playAll(
                                context = context,
                                songs = filteredSongs,
                                shuffle = true,
                                onFailure = { errorMessage = it.meloXUserMessage("播放失败") },
                                playlistId = cloudPlaylistId,
                            )
                        },
                        isSaved = isSaved == true,
                        // Playlist save state is a toggle, but a saved playlist's
                        // action is destructive (unsubscribe/delete). A checkmark
                        // reads as "already done", so show a trash glyph instead.
                        savedActionIsDestructive = !isAlbum,
                        // ★ 收藏态未知（isSaved == null）时**不显示**收藏/取消收藏钮（2026-10-06）。
                        //   原式 `!isProviderCollection && (!isAlbum || isSaved != null)` 对网易云歌单
                        //   恒为 true（isAlbum=false ⇒ !isAlbum=true），于是状态还没查回来就先把
                        //   按钮画出来，且画的是「＋ 未收藏」；点它走 `desired = isSaved != true`，
                        //   null 时 desired=true ⇒ 执行的是**再收藏一次** ⇒ 用户点「删除」却变成收藏，
                        //   表现为「收藏的歌单无法删除」。改成 null 时不渲染，等真实状态到位再显示。
                        showSaveAction = !isProviderCollection && isSaved != null &&
                            (isAlbum || resolvedIsNeteasePlaylist),
                        onToggleSaved = {
                            if (!isProviderPlaylist && !savingPlaylist) {
                                val desired = isSaved != true
                                // Own playlist "unfavorite" = irreversible
                                // delete: confirm FIRST, no optimistic flip.
                                val isOwnPlaylist = !desired && !isAlbum &&
                                    (isOwnedPlaylist == true ||
                                        (currentUserId != null &&
                                            displayed.creatorUserId == currentUserId))
                                if (isOwnPlaylist) {
                                    deleteOwnPlaylistError = null
                                    showDeleteOwnPlaylistConfirm = true
                                } else {
                                    performToggleSaved(desired, isOwnPlaylist = false)
                                }
                            }
                        },
                        sharedTransitionScope = sharedTransitionScope,
                        animatedVisibilityScope = animatedVisibilityScope,
                        artworkSharedKey = artworkSharedKey ?: playlistArtworkSharedKey(displayed.id),
                    )
                }

                when {
                    loading && songs.isEmpty() -> item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(180.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = foreground)
                        }
                    }
                    errorMessage != null && songs.isEmpty() -> item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(220.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                errorMessage.orEmpty(),
                                color = secondary,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                stringResource(R.string.account_retry),
                                modifier = Modifier
                                    .padding(top = 12.dp)
                                    .clickable {
                                        scope.launch {
                                            refreshPlaylist()
                                        }
                                    }
                                    .padding(8.dp),
                                color = foreground,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    filteredSongs.isEmpty() && !providerHasMore -> item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(180.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                if (searchQuery.isNotBlank()) "没有匹配的歌曲"
                                else stringResource(R.string.library_no_songs),
                                color = secondary,
                            )
                        }
                    }
                    else -> gridItemsIndexed(
                        items = filteredSongs,
                        key = { index, song -> "playlist-track-$index-${song.id}" },
                    ) { index, song ->
                        val occurrenceKey = "$index-${song.id}"
                        MeloXPlaylistTrackRow(
                            song = song,
                            index = index,
                            foreground = foreground,
                            swipeExpanded = swipeRevealedKey == occurrenceKey,
                            onSwipeExpandedChange = { expanded ->
                                swipeRevealedKey = if (expanded) occurrenceKey else null
                            },
                            onClick = {
                                val originalIndex = filteredOriginalIndices.getOrNull(index)
                                    ?.takeIf { it >= 0 } ?: index
                                PlaybackCommands.playQueue(
                                    context = context,
                                    songs = orderedSongs.rotatedAtClassic(originalIndex),
                                    selectedSongId = song.id,
                                    onFailure = { errorMessage = it.meloXUserMessage("播放失败") },
                                    playlistId = cloudPlaylistId,
                                )
                            },
                            onMore = {
                                selectedTrackAction = song
                            },
                            onPlayNext = { PlaybackCommands.playNext(context, song) },
                            onPlayLast = { PlaybackCommands.addToQueue(context, song) },
                            onRemoveFromPlaylist = onRemoveFromPlaylist?.let {
                                { pendingRemoveTrack = song }
                            },
                        )
                        if (index != filteredSongs.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 66.dp, end = 20.dp),
                                thickness = 0.6.dp,
                                color = foreground.copy(alpha = 0.12f),
                            )
                        }
                    }
                }
                if (pagedBilibiliPlaylist && providerHasMore && !loading) {
                    item(key = "provider-playlist-next-page", span = { GridItemSpan(maxLineSpan) }) {
                        LaunchedEffect(providerPage) {
                            if (providerPageError == null) loadNextProviderPage()
                        }
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (providerLoadingMore) CircularProgressIndicator(color = foreground)
                            providerPageError?.let { message ->
                                Text(message, color = secondary, textAlign = TextAlign.Center)
                                Text("重试加载下一页", color = foreground,
                                    modifier = Modifier.clickable { scope.launch { loadNextProviderPage() } }.padding(8.dp))
                            }
                        }
                    }
                }
            }
        }

        val sync = providerSync
        val backingPlaylist = providerPlaylist
        if (sync != null && backingPlaylist != null && (showProviderRename || providerSyncTrack != null)) {
            val track = providerSyncTrack
            val index = track?.let { selected -> filteredSongs.indexOfFirst { it.id == selected.id } } ?: -1
            val canReorder = sortMode == MeloXPlaylistSortMode.Original && searchQuery.isBlank()
            val mutatePlaylist: (suspend () -> Unit) -> Unit = { block ->
                if (!providerSyncBusy) {
                    providerSyncBusy = true
                    providerSyncError = null
                    scope.launch {
                        runCatching { withContext(Dispatchers.IO) { block() } }
                            .onSuccess {
                                showProviderRename = false
                                providerSyncTrack = null
                                refreshPlaylist()
                            }
                            .onFailure { providerSyncError = it.message }
                        providerSyncBusy = false
                    }
                }
            }
            MeloXProviderPlaylistSyncSheet(
                title = displayed.name,
                trackName = track?.name,
                canRename = track == null,
                canDelete = track == null && sync.canDeletePlaylists,
                onDelete = {
                    if (!providerSyncBusy) {
                        providerSyncBusy = true
                        providerSyncError = null
                        scope.launch {
                            runCatching { withContext(Dispatchers.IO) { sync.deletePlaylist(backingPlaylist) } }
                                .onSuccess {
                                    showProviderRename = false
                                    onBack()
                                }
                                .onFailure { providerSyncError = it.message }
                            providerSyncBusy = false
                        }
                    }
                },
                canRemove = track?.providerTrack != null,
                canMoveUp = canReorder && index > 0,
                canMoveDown = canReorder && index >= 0 && index < filteredSongs.lastIndex,
                busy = providerSyncBusy,
                error = providerSyncError,
                onRename = { name -> mutatePlaylist { sync.renamePlaylist(backingPlaylist, name) } },
                onRemove = {
                    track?.providerTrack?.let { current ->
                        mutatePlaylist { sync.removeTrackFromPlaylist(current, backingPlaylist) }
                    }
                },
                onMoveUp = {
                    track?.providerTrack?.let { current ->
                        mutatePlaylist { sync.reorderPlaylistTrack(backingPlaylist, current, index - 1) }
                    }
                },
                onMoveDown = {
                    track?.providerTrack?.let { current ->
                        mutatePlaylist { sync.reorderPlaylistTrack(backingPlaylist, current, index + 1) }
                    }
                },
                onDismiss = {
                    showProviderRename = false
                    providerSyncTrack = null
                    providerSyncError = null
                },
            )
        }

        if (showDeleteOwnPlaylistConfirm) {
            MeloXGlassConfirmDialog(
                title = "删除歌单",
                body = "确定删除歌单「${displayed.name}」吗？这是你创建的歌单，删除后不可撤销。",
                confirmLabel = "删除",
                destructive = true,
                busy = savingPlaylist,
                busyLabel = "删除中…",
                error = deleteOwnPlaylistError,
                onConfirm = {
                    deleteOwnPlaylistError = null
                    performToggleSaved(desired = false, isOwnPlaylist = true)
                },
                onDismiss = {
                    if (!savingPlaylist) showDeleteOwnPlaylistConfirm = false
                },
            )
        }

        pendingRemoveTrack?.let { track ->
            // No re-add inverse reaches this callback (local/cloud removal
            // drops every duplicate), so removal keeps its destructive
            // confirm instead of an undo snackbar.
            MeloXGlassConfirmDialog(
                title = "从歌单移除",
                body = "确定把《${track.name}》从「${displayed.name}」中移除吗？同名重复歌曲会一并移除。",
                confirmLabel = "移除",
                destructive = true,
                onConfirm = {
                    pendingRemoveTrack = null
                    onRemoveFromPlaylist?.invoke(track)
                },
                onDismiss = { pendingRemoveTrack = null },
            )
        }
        run {
            MeloXBatchDownloadSheet(
                songs = filteredSongs,
                scopeLabel = when {
                    searchQuery.isNotBlank() ->
                        "当前搜索结果 ${filteredSongs.size} 首（歌单共 ${songs.size} 首）"
                    sortMode != MeloXPlaylistSortMode.Original ->
                        "当前排序下的全部 ${filteredSongs.size} 首"
                    else -> "歌单全部 ${filteredSongs.size} 首"
                },
                sourcePlaylist = MeloXDownloadPlaylistRef(
                    id = displayed.id,
                    name = displayed.name,
                    artworkUrl = displayed.coverUrl,
                ),
                visible = showBatchDownload,
                onDismiss = { showBatchDownload = false },
            )
            val actionSong = selectedTrackAction
            if (actionSong != null) {
                MeloXSongActionsOverlay(
                    song = actionSong,
                    queue = songs,
                    visible = true,
                    onDismiss = { selectedTrackAction = null },
                    sourcePlaylist = MeloXDownloadPlaylistRef(
                        id = displayed.id,
                        name = displayed.name,
                        artworkUrl = displayed.coverUrl,
                    ),
                    sourceOwnedPlaylistId = ownedPlaylistId,
                    onEditPlaylistTrack = if (providerSync != null) ({ providerSyncTrack = actionSong }) else null,
                    onSourcePlaylistChanged = {
                        selectedTrackAction = null
                        scope.launch { refreshPlaylist() }
                    },
                )
            }
        }
    }
}

/**
 * Injects the app-owned favorites playlist at the top of Library → Playlists.
 * It is backed by [MeloXUnifiedFavorites] and is shown even when no provider is
 * logged in, so the local-only playlist never disappears with an account.
 */
private fun NeteaseLibrarySnapshot.withUnifiedFavorites(context: Context): NeteaseLibrarySnapshot {
    val summary = MeloXUnifiedFavorites.playlistSummary(context)
        ?: return copy(playlists = playlists.filterNot { it.isMeloXLocal })
    val local = NeteasePlaylistSummary(
        id = MeloXUnifiedFavorites.LegacyPlaylistId,
        name = summary.title,
        coverUrl = summary.artworkUrl,
        trackCount = summary.trackCount ?: 0,
        creatorName = summary.creatorName.orEmpty(),
        description = summary.description,
        providerPlaylist = summary,
        isMeloXLocal = true,
    )
    return copy(playlists = listOf(local) + playlists.filterNot { it.isMeloXLocal })
}

private fun NeteaseLibrarySnapshot.withSongLiked(song: SearchSong, liked: Boolean): NeteaseLibrarySnapshot =
    copy(
        likedSongs = if (liked) {
            listOf(song) + likedSongs.filterNot { it.id == song.id }
        } else {
            likedSongs.filterNot { it.id == song.id }
        },
    )

/**
 * 把「刚拉到的快照」与本机上次缓存对账，**禁止自动刷新无故缩小收藏列表**。
 *
 * 背景（2026-10-19 用户报障「在 MeloX 喜欢的歌曲，过一段时间就被移除」）：
 * 收藏列表只有两个数据源 —— `/api/song/like/get`（id 列表）与
 * `/api/v3/song/detail`（元数据）。两者都是网络读取，任何一次「少返回」都会被
 * 当成「用户取消了收藏」而**永久写进缓存**，于是歌就真的没了（下次刷新拿的是被
 * 污染的缓存基准，越滚越小）。
 *
 * 判据只看一件事：**服务端自己报的曲目数**。
 * 「我喜欢的音乐」歌单的 `trackCount` 由 `/api/user/playlist` 一并返回，和 ids 两次
 * 请求互不依赖。若它 ≥ 本次拿到的歌曲数，说明列表本应有这么多，是**本次快照残缺**，
 * 就保留缓存里缺失的那些；只有当服务端也认为「确实变少了」（`trackCount` ≤ 本次条数），
 * 才接受缩小 —— 这样「在别处取消收藏」照样能生效，不会留下幽灵。
 *
 * @param fresh 本次网络快照。
 * @param cached 本机上次成功落盘的快照（拿不到时为 null）。
 */
private fun reconcileLikedSongs(
    fresh: NeteaseLibrarySnapshot,
    cached: NeteaseLibrarySnapshot?,
): NeteaseLibrarySnapshot {
    val cachedSongs = cached?.likedSongs.orEmpty()
    // 没有基准，或本次没变少 ⇒ 直接信本次结果（正常路径零改动）。
    if (cachedSongs.isEmpty() || fresh.likedSongs.size >= cachedSongs.size) return fresh
    // 「我喜欢的音乐」是 specialType == 5 的系统歌单，比靠 playlists 列表顺序取
    // firstOrNull() 稳：顺序一旦变化就取错歌单，trackCount 判据随之全错，可能把
    // 缓存里的歌误判为「已移除」。先按 specialType 定位，找不到再退回 likedPlaylistId。
    val likedPlaylist = fresh.playlists.firstOrNull { it.specialType == 5 }
        ?: fresh.playlists.firstOrNull { it.id == fresh.likedPlaylistId }
    val serverCount = likedPlaylist?.trackCount
    // serverCount == null：连「我喜欢的音乐」都没解析到 ⇒ 本次快照不可信，宁可保留
    // 缓存里的歌（与之前一致：null 时不截断）。serverCount <= 本次条数：服务端自认
    // 完整 ⇒ 信本次，不回灌。
    if (serverCount != null && serverCount <= fresh.likedSongs.size) return fresh
    val present = fresh.likedSongs.mapTo(HashSet(fresh.likedSongs.size)) { it.id }
    val missing = cachedSongs.filterNot { it.id in present }
    if (missing.isEmpty()) return fresh
    return fresh.copy(likedSongs = fresh.likedSongs + missing)
}

/**
 * 歌单详情版的同一道护栏：`/api/v6/playlist/detail` 拿到 `trackIds` 后还要按批补
 * `song/detail`，任何一个 id 解析失败都会被 `mapNotNull` 静默丢掉。用在「我喜欢的音乐」
 * 这类用户天天看的大列表上，丢了就等于「歌被移除」⇒ 用缓存的详情把缺口补回来。
 *
 * 判据同样只有 `trackCount`：服务端认为还有更多（`trackCount > 本次条数`）才补。
 */
private fun reconcilePlaylistDetail(
    fresh: NeteasePlaylistDetail,
    cached: NeteasePlaylistDetail?,
): NeteasePlaylistDetail {
    val cachedSongs = cached?.songs.orEmpty()
    if (cachedSongs.isEmpty() || fresh.songs.size >= cachedSongs.size) return fresh
    if (fresh.summary.trackCount <= fresh.songs.size) return fresh
    val present = fresh.songs.mapTo(HashSet(fresh.songs.size)) { it.id }
    val missing = cachedSongs.filterNot { it.id in present }
    if (missing.isEmpty()) return fresh
    return fresh.copy(songs = fresh.songs + missing)
}

@Composable
private fun MeloXPlaylistToolbar(
    foreground: Color,
    onBack: () -> Unit,
    onShare: () -> Unit,
    showMore: Boolean = true,
    onMore: () -> Unit,
    moreMenu: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(58.dp)
            .padding(horizontal = 18.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        MeloXGlassCircleButton(
            foreground = foreground,
            size = 44.dp,
            onClick = onBack,
        ) {
            MeloXBackGlyph(Modifier.size(22.dp), foreground)
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MeloXGlassCircleButton(
                foreground = foreground,
                size = 44.dp,
                onClick = onShare,
            ) {
                MeloXShareGlyph(Modifier.size(19.8.dp), MeloXBrandRed)
            }
            if (showMore) {
                Box {
                    MeloXGlassCircleButton(
                        foreground = foreground,
                        size = 44.dp,
                        onClick = onMore,
                    ) {
                        Text(
                            "•••",
                            color = MeloXBrandRed,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                        )
                    }
                    moreMenu?.invoke()
                }
            }
        }
    }
}

@Composable
private fun MeloXPlaylistSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    foreground: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(glassColor(foreground)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MeloXSearchGlyph(
            modifier = Modifier
                .padding(start = 14.dp)
                .size(20.dp),
            color = foreground,
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    stringResource(R.string.library_search_in_playlist),
                    color = foreground.copy(alpha = 0.62f),
                    fontSize = 17.sp,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(
                    color = foreground,
                    fontSize = 17.sp,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun MeloXStandardPlaylistHero(
    playlist: NeteasePlaylistSummary,
    tracks: List<SearchSong>,
    foreground: Color,
    secondary: Color,
    sourceLabel: String,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    isSaved: Boolean,
    showSaveAction: Boolean,
    savedActionIsDestructive: Boolean = false,
    onToggleSaved: () -> Unit,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
    // 调用方可覆盖共享元素 key：首页/发现页的卡片与这里配对的 key
    // 必须带 collection 前缀，否则同一首页里两个 block 含同一歌单时
    // 同一作用域内会出现重复 key。
    artworkSharedKey: String = playlistArtworkSharedKey(playlist.id),
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val artworkSize = minOf(maxWidth * 0.68f, 300.dp)
        var descriptionExpanded by remember(playlist.id) { mutableStateOf(false) }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 26.dp, bottom = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val sharedArtworkModifier = with(sharedTransitionScope) {
                Modifier.sharedElement(
                    sharedContentState = rememberSharedContentState(
                        key = artworkSharedKey,
                    ),
                    animatedVisibilityScope = animatedVisibilityScope,
                    // ⚠ 必须显式传：默认是渐近弹簧，会「追动靶」并在整页滑入结束的瞬间被硬切
                    //   补齐 —— 用户报的「最后一帧横移调整位置」。见 [MeloXPageBoundsTransform]。
                    boundsTransform = MeloXPageBoundsTransform,
                    renderInOverlayDuringTransition = true,
                    zIndexInOverlay = 1f,
                )
            }

            // 阴影必须留在 sharedElement 修饰链之外。写在 sharedElement 之后的
            // elevation 会被当作元素内容一起画进过渡 overlay，返回时在封面四周
            // 留下一圈黑色投影（浅色背景上混成暗框）。外层 Box 承担阴影，
            // 静态观感不变，共享元素只剩图片本身。
            Box(
                modifier = Modifier
                    .size(artworkSize)
                    .shadow(
                        elevation = 12.dp,
                        shape = RoundedCornerShape(12.dp),
                        // clip=true keeps the platform shadow on the rounded
                        // outline instead of the rectangular layer bounds.
                        clip = true,
                        ambientColor = Color.Black.copy(alpha = 0.12f),
                        spotColor = Color.Black.copy(alpha = 0.12f),
                    ),
            ) {
                MeloXAsyncImage(
                    model = playlist.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = sharedArtworkModifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(12.dp)),
                )
            }

            Text(
                text = playlist.name,
                modifier = Modifier.padding(top = 24.dp, start = 24.dp, end = 24.dp),
                color = foreground,
                fontSize = 22.sp,
                lineHeight = 27.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Text(
                text = playlist.creatorName.ifBlank { sourceLabel },
                modifier = Modifier.padding(top = 8.dp),
                color = foreground,
                fontSize = 20.sp,
                lineHeight = 24.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Text(
                text = buildString {
                    append("${if (playlist.trackCount > 0) playlist.trackCount else tracks.size} 首歌曲")
                    if (MeloXSettingsRuntime.showPlaylistPlayCount && playlist.playCount > 0) append(" · ${compactPlayCount(playlist.playCount)} 次播放")
                },
                modifier = Modifier.padding(top = 7.dp),
                color = secondary,
                fontSize = 15.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )

            Row(
                modifier = Modifier.padding(top = 17.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                MeloXGlassCircleButton(
                    foreground = foreground,
                    size = 54.dp,
                    enabled = tracks.isNotEmpty(),
                    onClick = onShuffle,
                ) {
                    MeloXShuffleGlyph(Modifier.size(26.dp), foreground)
                }

                Box(
                    modifier = Modifier
                        .width(140.dp)
                        .height(50.dp)
                        .meloXLiquidButton(
                            shape = RoundedCornerShape(25.dp),
                            enabled = tracks.isNotEmpty(),
                            tint = if (foreground == Color.White) Color.White else Color.Black,
                            surfaceColor = if (foreground == Color.White) {
                                Color.White.copy(alpha = 0.82f)
                            } else {
                                Color.Black.copy(alpha = 0.82f)
                            },
                            lensRadius = 12.dp,
                            refractionHeight = 20.dp,
                        )
                        .clickable(enabled = tracks.isNotEmpty(), onClick = onPlay),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        MeloXPlayGlyph(
                            Modifier.size(19.dp),
                            if (foreground == Color.White) Color.Black else Color.White,
                        )
                        Text(
                            stringResource(R.string.action_play),
                            color = if (foreground == Color.White) Color.Black else Color.White,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }

                if (showSaveAction) {
                    MeloXGlassCircleButton(
                        foreground = foreground,
                        size = 54.dp,
                        onClick = onToggleSaved,
                    ) {
                        if (isSaved && savedActionIsDestructive) {
                            MeloXTrashGlyph(Modifier.size(22.dp), foreground)
                        } else if (isSaved) {
                            MeloXCheckGlyph(Modifier.size(24.dp), foreground)
                        } else {
                            MeloXPlusGlyph(Modifier.size(26.dp), foreground)
                        }
                    }
                }
            }

            playlist.description
                ?.takeUnless { description ->
                    description.isBlank() || description.equals("null", ignoreCase = true)
                }
                ?.let { description ->
                    Text(
                        text = description,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 20.dp, top = 24.dp)
                            .clickable { descriptionExpanded = !descriptionExpanded },
                        color = secondary,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        maxLines = if (descriptionExpanded) 12 else 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MeloXPlaylistTrackRow(
    song: SearchSong,
    index: Int = 0,
    foreground: Color,
    swipeExpanded: Boolean,
    onSwipeExpandedChange: (Boolean) -> Unit,
    onClick: () -> Unit,
    onMore: () -> Unit,
    onPlayNext: () -> Unit,
    onPlayLast: () -> Unit,
    onRemoveFromPlaylist: (() -> Unit)? = null,
) {
    // 菜单/分享状态按出现位置隔离，重复歌曲互不串扰。
    var showMoreMenu by remember(index, song.id) { mutableStateOf(false) }
    var shareData by remember(index, song.id) { mutableStateOf<MusicShareData?>(null) }
    LaunchedEffect(swipeExpanded) {
        if (!swipeExpanded) showMoreMenu = false
    }
    MeloXSwipeRevealMoreRow(
        expanded = swipeExpanded,
        onExpandedChange = onSwipeExpandedChange,
        revealWidth = 48.dp,
        slideWidth = 64.dp,
        swipeEnabled = true,
        rowModifier = Modifier
            .fillMaxWidth()
            // Gesture map: tap plays, long-press opens the same menu as
            // the visible more button / swipe reveal.
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
                onLongClick = { showMoreMenu = true },
            )
            .padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
        onMoreClick = { showMoreMenu = true },
        moreTint = foreground,
        moreContentDescription = stringResource(R.string.player_more_actions),
        leading = {
            if (MeloXSettingsRuntime.playlistShowArtwork) {
                MeloXAsyncImage(
                    model = optimized160Artwork(song.artworkUrl),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(10.dp)),
                )
            } else {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Text(
                        "${index + 1}",
                        color = foreground.copy(alpha = 0.62f),
                        fontSize = 15.sp,
                    )
                }
            }
        },
        moreMenu = {
            MeloXGlassMenu(
                expanded = showMoreMenu,
                items = listOfNotNull(
                    MeloXGlassMenuItem(stringResource(R.string.player_play_next), MeloXSymbol.Next) {
                        onPlayNext()
                    },
                    MeloXGlassMenuItem(stringResource(R.string.player_add_to_queue), MeloXSymbol.Queue) {
                        onPlayLast()
                    },
                    MeloXGlassMenuItem(stringResource(R.string.player_system_share), MeloXSymbol.Share) {
                        showMoreMenu = false
                        shareData = MusicShareManager.dataFor(song)
                    },
                    onRemoveFromPlaylist?.let { remove ->
                        MeloXGlassMenuItem(
                            "从此歌单中移除",
                            MeloXSymbol.Trash,
                            destructive = true,
                        ) {
                            showMoreMenu = false
                            remove()
                        }
                    },
                    MeloXGlassMenuItem(stringResource(R.string.player_more_actions), MeloXSymbol.MoreVertical) {
                        onMore()
                    },
                ),
                onDismissRequest = { showMoreMenu = false },
            )
        },
    ) {
        Column(
            modifier = Modifier.weight(1f).padding(start = 16.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = song.name,
                color = foreground,
                fontSize = 17.sp,
                lineHeight = 22.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = song.artists,
                color = foreground.copy(alpha = 0.62f),
                fontSize = 13.sp,
                lineHeight = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    shareData?.let { data ->
        MusicSharePreviewDialog(data) { shareData = null }
    }
}

@Composable
private fun MeloXGlassCircleButton(
    foreground: Color,
    size: Dp,
    enabled: Boolean = true,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(size)
            .meloXLiquidButton(
                shape = CircleShape,
                enabled = enabled,
                surfaceColor = glassColor(foreground).copy(alpha = 0.48f),
                lensRadius = 11.dp,
                refractionHeight = 18.dp,
            )
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

private fun glassColor(foreground: Color): Color =
    if (foreground == Color.White) Color.Black.copy(alpha = 0.22f)
    else Color.White.copy(alpha = 0.64f)

@Composable
private fun MeloXPlayGlyph(modifier: Modifier, color: Color) {
    Canvas(modifier.meloXIconDrawingScale()) {
        val path = Path().apply {
            moveTo(size.width * 0.24f, size.height * 0.12f)
            lineTo(size.width * 0.86f, size.height * 0.50f)
            lineTo(size.width * 0.24f, size.height * 0.88f)
            close()
        }
        drawPath(path, color)
    }
}

@Composable
private fun MeloXPlusGlyph(modifier: Modifier, color: Color) {
    Canvas(modifier.meloXIconDrawingScale()) {
        val stroke = size.minDimension * 0.11f
        val half = size.width * 0.30f
        drawLine(color, Offset(center.x - half, center.y), Offset(center.x + half, center.y), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(center.x, center.y - half), Offset(center.x, center.y + half), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
private fun MeloXCheckGlyph(modifier: Modifier, color: Color) {
    Canvas(modifier.meloXIconDrawingScale()) {
        val stroke = size.minDimension * 0.13f
        val p = Path().apply {
            moveTo(size.width * 0.22f, size.height * 0.53f)
            lineTo(size.width * 0.44f, size.height * 0.75f)
            lineTo(size.width * 0.80f, size.height * 0.25f)
        }
        drawPath(p, color, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun MeloXTrashGlyph(modifier: Modifier, color: Color) {
    Canvas(modifier.meloXIconDrawingScale()) {
        val stroke = size.minDimension * 0.11f
        // Lid + handle.
        drawLine(
            color,
            Offset(size.width * 0.18f, size.height * 0.27f),
            Offset(size.width * 0.82f, size.height * 0.27f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color,
            Offset(size.width * 0.40f, size.height * 0.27f),
            Offset(size.width * 0.44f, size.height * 0.17f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color,
            Offset(size.width * 0.60f, size.height * 0.27f),
            Offset(size.width * 0.56f, size.height * 0.17f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        // Tapered body: the sides narrow towards the bottom.
        val body = Path().apply {
            moveTo(size.width * 0.25f, size.height * 0.36f)
            lineTo(size.width * 0.75f, size.height * 0.36f)
            lineTo(size.width * 0.68f, size.height * 0.83f)
            lineTo(size.width * 0.32f, size.height * 0.83f)
            close()
        }
        drawPath(body, color, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun MeloXBackGlyph(modifier: Modifier, color: Color) {
    Canvas(modifier.meloXIconDrawingScale()) {
        val stroke = size.minDimension * 0.14f
        val p = Path().apply {
            moveTo(size.width * 0.67f, size.height * 0.14f)
            lineTo(size.width * 0.32f, size.height * 0.50f)
            lineTo(size.width * 0.67f, size.height * 0.86f)
        }
        drawPath(p, color, style = Stroke(width = stroke, cap = StrokeCap.Round))
    }
}

@Composable
private fun MeloXSearchGlyph(modifier: Modifier, color: Color) {
    Canvas(modifier.meloXIconDrawingScale()) {
        val stroke = size.minDimension * 0.11f
        drawCircle(
            color = color,
            radius = size.minDimension * 0.30f,
            center = Offset(size.width * 0.42f, size.height * 0.40f),
            style = Stroke(width = stroke),
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.62f, size.height * 0.61f),
            end = Offset(size.width * 0.86f, size.height * 0.85f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
private fun MeloXShareGlyph(modifier: Modifier, color: Color) {
    Canvas(modifier.meloXIconDrawingScale()) {
        val stroke = size.minDimension * 0.09f
        drawRoundRect(
            color = color,
            topLeft = Offset(size.width * 0.20f, size.height * 0.40f),
            size = androidx.compose.ui.geometry.Size(size.width * 0.60f, size.height * 0.50f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.width * 0.08f),
            style = Stroke(width = stroke),
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.50f, size.height * 0.63f),
            end = Offset(size.width * 0.50f, size.height * 0.12f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        val arrow = Path().apply {
            moveTo(size.width * 0.34f, size.height * 0.28f)
            lineTo(size.width * 0.50f, size.height * 0.11f)
            lineTo(size.width * 0.66f, size.height * 0.28f)
        }
        drawPath(arrow, color, style = Stroke(width = stroke, cap = StrokeCap.Round))
    }
}

@Composable
private fun MeloXShuffleGlyph(modifier: Modifier, color: Color) {
    Canvas(modifier.meloXIconDrawingScale()) {
        val stroke = size.minDimension * 0.095f
        val top = Path().apply {
            moveTo(size.width * 0.10f, size.height * 0.28f)
            cubicTo(
                size.width * 0.34f, size.height * 0.28f,
                size.width * 0.54f, size.height * 0.72f,
                size.width * 0.78f, size.height * 0.72f,
            )
        }
        val bottom = Path().apply {
            moveTo(size.width * 0.10f, size.height * 0.72f)
            cubicTo(
                size.width * 0.34f, size.height * 0.72f,
                size.width * 0.54f, size.height * 0.28f,
                size.width * 0.78f, size.height * 0.28f,
            )
        }
        drawPath(top, color, style = Stroke(width = stroke, cap = StrokeCap.Round))
        drawPath(bottom, color, style = Stroke(width = stroke, cap = StrokeCap.Round))
        val a1 = Path().apply {
            moveTo(size.width * 0.70f, size.height * 0.17f)
            lineTo(size.width * 0.89f, size.height * 0.28f)
            lineTo(size.width * 0.70f, size.height * 0.39f)
        }
        val a2 = Path().apply {
            moveTo(size.width * 0.70f, size.height * 0.61f)
            lineTo(size.width * 0.89f, size.height * 0.72f)
            lineTo(size.width * 0.70f, size.height * 0.83f)
        }
        drawPath(a1, color, style = Stroke(width = stroke, cap = StrokeCap.Round))
        drawPath(a2, color, style = Stroke(width = stroke, cap = StrokeCap.Round))
    }
}

/** 队列从被点中的副本开始（重复歌不定位到第一份），完整队列不丢失。 */
private fun List<SearchSong>.rotatedAtClassic(index: Int): List<SearchSong> =
    if (index <= 0 || index >= size) this else drop(index) + take(index)

/** 本地歌单在传统列表里的稳定负 id（与 Sonify 同算法，避免正 id 撞网易云/云端）。 */
private fun classicLocalPlaylistId(value: String): Long {
    var hash = -0x340d631b7bdddcdbL
    ("local-playlist:$value").forEach { char ->
        hash = hash xor char.code.toLong()
        hash *= 0x100000001b3L
    }
    return when {
        hash == Long.MIN_VALUE -> Long.MIN_VALUE + 1L
        hash > 0L -> -hash
        hash == 0L -> -1L
        else -> hash
    }
}

private fun playlistArtworkSharedKey(playlistId: Long): String =
    "library-playlist-artwork-$playlistId"

private fun formatDuration(milliseconds: Long): String {
    val totalSeconds = milliseconds.coerceAtLeast(0L) / 1_000L
    return "%d:%02d".format(totalSeconds / 60L, totalSeconds % 60L)
}

private fun compactPlayCount(value: Long): String = when {
    value >= 100_000_000L -> "%.1f 亿".format(value / 100_000_000.0)
    value >= 10_000L -> "%.1f 万".format(value / 10_000.0)
    else -> value.toString()
}

private fun optimized160Artwork(url: String?): String? {
    val source = url?.takeIf(String::isNotBlank) ?: return null
    if (!source.contains(".music.126.net")) return source
    val separator = if (source.contains('?')) '&' else '?'
    return if (source.contains("param=")) source else "$source${separator}param=160y160"
}

internal suspend fun sharePlaylistFromDetail(
    context: android.content.Context,
    playlist: NeteasePlaylistSummary,
    source: MusicSource? = null,
    songs: List<SearchSong>? = null,
) {
    val providerPlaylist = playlist.providerPlaylist

    // App-owned lists (我喜欢的音乐 / 本地自建歌单 / 云端歌单) export a CSV whose
    // columns mirror TuneMyMusic's own export, so the file can be re-imported
    // there and migrated to another platform.
    val localSongs = songs.orEmpty()
    // 真·网易云歌单（正 id、无 provider 背书）分享链接；只有 app 自有/
    // 合成列表（负 id）才导出 CSV。旧条件把已加载歌曲的网易云歌单也
    // 误判成本地列表，分享出去的是 CSV 而不是歌单链接。
    if (playlist.isMeloXLocal ||
        (providerPlaylist == null && source == null && playlist.id <= 0L)
    ) {
        if (localSongs.isEmpty()) {
            MeloXToast.show(context, "歌单还没有歌曲")
            return
        }
        runCatching { com.lladlam.melox.ui.sharing.PlaylistCsvExporter.share(context, playlist.name, localSongs) }
            .onFailure {
                MeloXToast.show(context, "歌单导出失败")
            }
        return
    }

    if (providerPlaylist == null && source == null) {
        com.lladlam.melox.ui.sharing.MeloXNeteaseResourceShareActivity.launch(
            context = context,
            type = "playlist",
            id = playlist.id,
            title = playlist.name,
            url = "https://music.163.com/playlist?id=${playlist.id}",
        )
        return
    }

    val text = buildString {
        append(providerPlaylist?.title ?: playlist.name)
        val creator = providerPlaylist?.creatorName ?: playlist.creatorName
        if (creator.isNotBlank()) append(" · ").append(creator)
        append('\n').append(providerPlaylist?.id?.sourceId?.displayName ?: source?.displayName.orEmpty())
    }
    val intent = android.content.Intent.createChooser(
        android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(android.content.Intent.EXTRA_TEXT, text)
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        },
        "分享歌单",
    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
}

private fun shareProviderAlbum(context: android.content.Context, album: MusicAlbumSummary) {
    val text = buildString {
        append(album.title)
        val artists = album.artists.joinToString(" / ") { it.name }
        if (artists.isNotBlank()) append(" · ").append(artists)
        append('\n').append(album.id.sourceId.displayName)
    }
    val intent = android.content.Intent.createChooser(
        android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(android.content.Intent.EXTRA_TEXT, text)
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        },
        "分享专辑",
    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
}
