package com.lladlam.melox.ui.search

import com.lladlam.melox.ui.meloXUserMessage

import com.lladlam.melox.ui.glass.MeloXAsyncImage
import com.lladlam.melox.ui.glass.MeloXToast
import com.lladlam.melox.ui.glass.MeloXUndoSnackbar

import com.lladlam.melox.ui.state.rememberRetainedPageState

import com.lladlam.melox.ui.layout.LocalMeloXListDetail
import com.lladlam.melox.ui.layout.rememberMeloXDetailSelection
import com.lladlam.melox.ui.library.MeloXProviderArtistDetailScreen
import com.lladlam.melox.ui.library.providerAccountKey
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import com.lladlam.melox.ui.layout.rememberMeloXStableStatusBarHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.lladlam.melox.R
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.download.MeloXProviderDownloadStore
import com.lladlam.melox.core.library.NeteaseLibraryClient
import com.lladlam.melox.core.library.NeteasePlaylistSummary
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.provider.AlbumCapability
import com.lladlam.melox.core.music.provider.ArtistCapability
import com.lladlam.melox.core.music.provider.CatalogSearchCapability
import com.lladlam.melox.core.music.provider.FavoriteCapability
import com.lladlam.melox.core.music.provider.FavoriteStateCapability
import com.lladlam.melox.core.music.provider.MeloXMusicProviders
import com.lladlam.melox.core.music.provider.loadAllPlaylistTracks
import com.lladlam.melox.core.music.provider.MusicProviderSelectionStore
import com.lladlam.melox.core.music.provider.PlaylistCapability
import com.lladlam.melox.core.music.provider.SearchCapability
import com.lladlam.melox.core.music.provider.UnifiedMusicService
import com.lladlam.melox.core.network.MeloXSearchKind
import com.lladlam.melox.core.network.MeloXSearchMediaItem
import com.lladlam.melox.core.network.NeteaseMusicOperationsClient
import com.lladlam.melox.core.network.NeteaseSearchClient
import com.lladlam.melox.core.network.NeteaseUniversalSearchClient
import com.lladlam.melox.core.music.provider.MeloXUnifiedFavorites
import com.lladlam.melox.core.provider.local.LocalMusicRepository
import com.lladlam.melox.core.provider.local.LocalProvider
import com.lladlam.melox.core.search.MeloXSearchHistoryStore
import com.lladlam.melox.core.sync.webdav.WebDavCloudPlaylistsStore
import com.lladlam.melox.core.sync.webdav.WebDavLyraCodec
import com.lladlam.melox.playback.PlaybackCommands
import com.lladlam.melox.playback.ProviderPlaybackCommands
import com.lladlam.melox.ui.MeloXBottomContentClearance
import com.lladlam.melox.ui.animation.MeloXMotion
import com.lladlam.melox.ui.animation.MeloXPageSpec
import com.lladlam.melox.ui.animation.MeloXPageBoundsTransform
import com.lladlam.melox.ui.MeloXInterruptiblePage
import com.lladlam.melox.ui.animation.meloXSettledMillis
import com.lladlam.melox.ui.meloXPageRecede
import com.lladlam.melox.ui.account.MeloXAccountActivity
import com.lladlam.melox.ui.collection.MeloXCollectionDetailActivity
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXGlassTextField
import com.lladlam.melox.ui.glass.MeloXShapes
import com.lladlam.melox.ui.glass.MeloXTypography
import com.lladlam.melox.ui.glass.meloXContentSurface
import com.lladlam.melox.ui.glass.MeloXIosTopBar
import com.lladlam.melox.ui.glass.MeloXBrandRed
import com.lladlam.melox.ui.glass.MeloXDestructiveRed
import com.lladlam.melox.ui.glass.MeloXSymbol
import com.lladlam.melox.ui.glass.MeloXSearchBackMorphIcon
import com.lladlam.melox.ui.glass.MeloXSymbolIcon
import com.lladlam.melox.ui.glass.MeloXSystemColors
import com.lladlam.melox.ui.glass.MeloXSwipeAction
import com.lladlam.melox.ui.glass.MeloXSwipeActionRow
import com.lladlam.melox.ui.library.MeloXUnifiedPlaylistDetailScreen
import com.lladlam.melox.ui.library.MeloXUnifiedProviderAlbumDetailScreen
import com.lladlam.melox.core.music.provider.MeloXLegacyUiBridge
import com.lladlam.melox.ui.settings.MeloXSettingsRuntime
import com.lladlam.melox.ui.meloXEdgeOverscrollHaptic
import com.lladlam.melox.ui.settings.MeloXSwipeFullAction
import com.lladlam.melox.ui.player.MeloXSongActionsOverlay
import com.lladlam.melox.ui.layout.rememberMeloXWindowInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SearchBackAction { ClearOverlay, ClearQuery, SwitchToHome }

data class MeloXSearchLaunch(val query: String, val kind: MeloXSearchKind, val nonce: Long = System.nanoTime())
object MeloXSearchLaunchBus {
    var request by mutableStateOf<MeloXSearchLaunch?>(null)
        private set
    fun post(query: String, kind: MeloXSearchKind) { request = MeloXSearchLaunch(query, kind) }
    fun consume(request: MeloXSearchLaunch) { if (this.request == request) this.request = null }
}

private val SearchAccent = MeloXSystemColors.Blue

// 搜索页可折叠头部尺寸（对齐发现页 EXPLORE_* 同一套节奏）：
// 折叠行程 74dp（114 → 40）。40dp 已接近下限：标题缩到 24sp 后渲染盒约 31dp，
// 再压缩会让描边被 Box 裁掉；后续要更大行程只能改「折叠态不保留标题、让标题完全
// 让位」（另做 MEMO）。
private val SearchHeaderTopSpaceExpanded = 36.dp
private val SearchHeaderTopSpaceCollapsed = 4.dp
private val SearchTitleBlockExpanded = 62.dp
private val SearchTitleBlockCollapsed = 30.dp
private val SearchTitleGapExpanded = 16.dp
private val SearchTitleGapCollapsed = 6.dp
// 详情覆盖层过渡的收尾余量：动画时长之外再留一点，等 sharedElement 的 overlay
// 层真正收干净，再解锁并放开卡片。给少了会在切换瞬间看到 overlay 残影。
private const val OverlayTransitionSettleMillis = 60L
// 整页子页推入的收尾余量（2026-10-09）。推入弹簧是 ζ=1、k=800（ω≈28.3）⇒ 1px 收敛
// ≈0.27~0.34s、标称 350ms；再留 80ms 确保「组合真页面」发生在动画**完全落定之后**，
// 不会和最后几帧抢 UI 线程。⚠ 走 `meloXSettledMillis` ⇒ 自动跟随系统动画缩放。
private const val SubPageComposeSettleMillis = 80L

private sealed interface ProviderSearchDestination {
    val source: com.lladlam.melox.core.music.model.SourceId
    val key: String
    val kind: MeloXSearchKind
    val title: String
    val subtitle: String
    val artworkUrl: String?

    data class Playlist(val value: MusicPlaylistSummary) : ProviderSearchDestination {
        override val source = value.id.sourceId
        override val key = "playlist:${source.value}:${value.id.value}"
        override val kind = MeloXSearchKind.Playlists
        override val title = value.title
        override val subtitle = value.creatorName.orEmpty()
        override val artworkUrl = value.artworkUrl
    }

    data class Album(val value: MusicAlbumSummary) : ProviderSearchDestination {
        override val source = value.id.sourceId
        override val key = "album:${source.value}:${value.id.value}"
        override val kind = MeloXSearchKind.Albums
        override val title = value.title
        override val subtitle = value.artists.joinToString(" / ") { it.name }
        override val artworkUrl = value.artworkUrl
    }

    data class Artist(val value: MusicArtistSummary) : ProviderSearchDestination {
        override val source = value.id.sourceId
        override val key = "artist:${source.value}:${value.id.value}"
        override val kind = MeloXSearchKind.Artists
        override val title = value.name
        override val subtitle = buildList {
            value.songCount?.let { add("$it 首歌曲") }
            value.albumCount?.let { add("$it 张专辑") }
        }.joinToString(" · ")
        override val artworkUrl = value.artworkUrl
    }
}

/** 本地自建 / WebDAV 云端歌单在搜索结果中的一行（歌曲已在本机解析好）。 */
private data class SearchLocalPlaylist(
    val key: String,
    val title: String,
    /** 「本地」或「云端」，行内与详情都必须标明来源域。 */
    val label: String,
    val artworkUrl: String?,
    val songs: List<SearchSong>,
)

private sealed interface SearchDetailDestination {
    val key: String
    val kind: MeloXSearchKind
    val title: String
    val subtitle: String
    val artworkUrl: String?

    data class Netease(val value: MeloXSearchMediaItem) : SearchDetailDestination {
        override val key = "netease:${value.kind}:${value.id}"
        override val kind = value.kind
        override val title = value.title
        override val subtitle = value.subtitle
        override val artworkUrl = value.artworkUrl
    }

    data class Provider(val value: ProviderSearchDestination) : SearchDetailDestination {
        override val key = value.key
        override val kind = value.kind
        override val title = value.title
        override val subtitle = value.subtitle
        override val artworkUrl = value.artworkUrl
    }

    data class LocalPlaylist(val value: SearchLocalPlaylist) : SearchDetailDestination {
        override val key = value.key
        override val kind = MeloXSearchKind.Playlists
        override val title = value.title
        override val subtitle = "${value.label} · ${value.songs.size} 首"
        override val artworkUrl = value.artworkUrl
    }
}

/**
 * 有没有可 morph 的 hero 封面 —— 决定这个目的地走「带一镜到底的详情覆盖层」还是
 * 「整页子页面」。
 *
 * 网易云专辑/歌手/播客根本不会走到这里（它们在 `SearchMediaResults` 里直接
 * `MeloXCollectionDetailActivity.launch`，是另一个 Activity）；provider 歌手详情
 * 只有标题 + 歌曲列表、没有 hero，所以归到整页子页面。
 */
private fun SearchDetailDestination.hasHeroOverlay(): Boolean = when (this) {
    is SearchDetailDestination.Netease -> value.kind == MeloXSearchKind.Playlists
    is SearchDetailDestination.Provider ->
        value is ProviderSearchDestination.Playlist || value is ProviderSearchDestination.Album
    // Local/cloud playlists render in the generic detail below (songs are
    // already resolved on-device); no hero morph.
    is SearchDetailDestination.LocalPlaylist -> false
}

/**
 * 搜索页的「整页子页面」（没有 hero 的 provider 歌手详情）：从搜索主页推进去、返回时退回。
 * 走整页推入（`meloXPageEnter`/`meloXPageExit` + 自绘不透明背板），不用共享元素。
 *
 * ⚠ 这里的 `destination` 是**内容**，打开时写入、返回时不清 —— 可见性由
 * `subPageOpen` 实时推导。两边共用一个 state 的话，返回瞬间内容会先变空，子页面
 * 直接消失、退场动画什么都画不出来（和详情覆盖层同一个坑）。
 */
private sealed interface SearchSubPage {
    data class Detail(val destination: SearchDetailDestination) : SearchSubPage
}

/**
 * Search swipe-to-favorite, routed exactly like the player favorite button:
 * unified favorites on -> the [MeloXUnifiedFavorites] facade (local write +
 * account-bound NetEase mirror outbox, desired state computed atomically);
 * off + NetEase -> direct NetEase write; off + other source -> the
 * provider's favorite capability when it has one, otherwise an explicit
 * local-favorites fallback. Previously search always wrote unified
 * favorites, silently ignoring the user's unified-favorites toggle.
 * Returns the toast message.
 */
private suspend fun toggleSearchFavorite(
    appContext: android.content.Context,
    song: SearchSong,
): String {
    val track = song.providerTrack ?: MeloXUnifiedFavorites.fromNetease(song)
    if (MeloXUnifiedFavorites.enabled(appContext)) {
        val accountId = withContext(Dispatchers.IO) {
            val session = NeteaseSessionStore(appContext)
            if (session.profile == null) session.refreshProfile()
            session.profile?.userId
        }?.takeIf { it > 0L }
            ?: MeloXUnifiedFavorites.currentNeteaseAccount(appContext).takeIf { it > 0L }
        val desired = MeloXUnifiedFavorites.toggle(
            appContext,
            track,
            neteaseAccountId = accountId,
        )
        MeloXUnifiedFavorites.flushMirrorOutbox(appContext)
        MeloXUnifiedFavorites.consumeMirrorNotice(appContext)?.let { return it }
        val mirrorPending = MeloXUnifiedFavorites.pendingMirrorEntries(appContext)
            .any { it.songId == song.id }
        return when {
            mirrorPending && desired -> "已收藏，同步到网易云待重试"
            mirrorPending -> "已取消收藏，同步到网易云待重试"
            desired -> "已添加到「我喜欢」"
            else -> "已从「我喜欢」移除"
        }
    }
    if (track.id.sourceId.builtIn == MusicSource.Netease) {
        if (!NeteaseSessionStore.containsMusicU(NeteaseSessionStore.readCookie(appContext))) {
            error("未登录网易云，无法收藏（可在设置中开启统一收藏）")
        }
        val session = NeteaseSessionStore(appContext)
        if (session.profile == null) session.refreshProfile()
        val userId = session.profile?.userId ?: error("网易云账号状态未知，请重新登录")
        MeloXUnifiedFavorites.noteCurrentNeteaseAccount(appContext, userId)
        val songId = track.id.value.toLongOrNull()?.takeIf { it > 0L } ?: song.id
        val current = withContext(Dispatchers.IO) {
            NeteaseLibraryClient(
                cookieProvider = { NeteaseSessionStore.readCookie(appContext) },
            ).likedSongIdsBlocking(userId).contains(songId)
        }
        val desired = !current
        NeteaseMusicOperationsClient(
            cookieProvider = { NeteaseSessionStore.readCookie(appContext) },
        ).setSongLiked(songId, desired)
        return if (desired) "已收藏到网易云「我喜欢」" else "已取消网易云收藏"
    }
    val provider = MeloXMusicProviders.create(appContext)[track.id.sourceId]
    val capability = provider as? FavoriteCapability
    if (capability == null) {
        val desired = MeloXUnifiedFavorites.toggle(appContext, track)
        return if (desired) "已收藏到本地「我喜欢」" else "已取消本地收藏"
    }
    val current = if (capability is FavoriteStateCapability) {
        capability.isFavorite(track)
    } else {
        MeloXUnifiedFavorites.contains(appContext, track)
    }
    val desired = !current
    capability.setFavorite(track, desired)
    return if (desired) {
        "已收藏到${track.id.sourceId.displayName}"
    } else {
        "已取消${track.id.sourceId.displayName}收藏"
    }
}

@Composable
fun SearchScreen(
    source: MusicSource = MusicSource.Netease,
    backClearSignal: MutableState<SearchBackAction> = remember { mutableStateOf(SearchBackAction.SwitchToHome) },
    onSearchBackState: (SearchBackAction) -> Unit = {},
    onSearchExit: () -> Unit = {},
    pluginSourceId: String? = null,
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val scope = rememberCoroutineScope()
    val songClient = remember(appContext) { NeteaseSearchClient(cookieProvider = { NeteaseSessionStore.readCookie(appContext) }) }
    val universal = remember(appContext) { NeteaseUniversalSearchClient(cookieProvider = { NeteaseSessionStore.readCookie(appContext) }) }
    val library = remember(appContext) { NeteaseLibraryClient({ NeteaseSessionStore.readCookie(appContext) }) }
    val providerRegistry = remember(appContext) { MeloXMusicProviders.create(appContext) }
    val currentProvider = remember(source, providerRegistry) { providerRegistry.require(source) }
    val providerSongSearch = currentProvider as? SearchCapability
    val providerCatalog = currentProvider as? CatalogSearchCapability
    val unifiedService = remember(providerRegistry) { UnifiedMusicService(providerRegistry) }
    val unifiedEnabled = MusicProviderSelectionStore.unifiedEnabled(appContext)
    val unifiedSources = MusicProviderSelectionStore.unifiedSourceIds(appContext)

    val availableKinds = remember(source, providerCatalog) {
        if (source == MusicSource.Netease) {
            MeloXSearchKind.entries.filter { it != MeloXSearchKind.Podcasts || MeloXSettingsRuntime.podcastsEnabled }
        } else {
            buildList {
                add(MeloXSearchKind.Songs)
                if (providerCatalog != null) {
                    add(MeloXSearchKind.Playlists)
                    add(MeloXSearchKind.Albums)
                    add(MeloXSearchKind.Artists)
                }
            }
        }
    }

    // Retained 搜索状态按「音源 + 该音源账号」隔离：换账号后旧账号的结果/详情
    // 不能被恢复出来继续点播或写收藏。统一 ProviderAccountManager accountId
    // （非网易源此前恒 0，切号不失效）+ 回前台重读。
    var resumeTick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumeTick++ }
    val accountKey = remember(source, resumeTick) {
        providerAccountKey(appContext, source)
    }
    var query by rememberSaveable(source.name, accountKey) { mutableStateOf("") }
    var selectedPlugin by rememberSaveable(source.name, pluginSourceId) { mutableStateOf(pluginSourceId) }
    val pluginGeneration by providerRegistry.changes.collectAsStateWithLifecycle()
    // Capture the generation-dependent list outside LazyRow's skippable content lambda.
    // Otherwise a cold-start restore can leave its source chips at the initial empty list.
    val enabledPluginProviders = remember(providerRegistry, pluginGeneration) {
        providerRegistry.enabledDynamicProviders().filter {
            it.supports(com.lladlam.melox.core.music.provider.MusicCapability.Search)
        }
    }
    var searchTrigger by rememberSaveable(source.name, accountKey) { mutableIntStateOf(0) }
    var skipSearchDebounce by rememberSaveable(source.name, accountKey) { mutableStateOf(false) }
    var kind by rememberSaveable(source.name, accountKey) { mutableStateOf(MeloXSearchKind.Songs) }
    var songs by rememberRetainedPageState(source, accountKey) { mutableStateOf<List<SearchSong>>(emptyList()) }
    var providerSongs by rememberRetainedPageState(source, accountKey) { mutableStateOf<List<MusicTrack>>(emptyList()) }
    var providerPlaylists by rememberRetainedPageState(source, accountKey) { mutableStateOf<List<MusicPlaylistSummary>>(emptyList()) }
    var providerAlbums by rememberRetainedPageState(source, accountKey) { mutableStateOf<List<MusicAlbumSummary>>(emptyList()) }
    var providerArtists by rememberRetainedPageState(source, accountKey) { mutableStateOf<List<MusicArtistSummary>>(emptyList()) }
    var unifiedFailures by remember(source, accountKey) { mutableStateOf<List<UnifiedMusicService.SearchFailure>>(emptyList()) }
    var providerSearchPage by rememberRetainedPageState(source, accountKey, kind, query, unifiedSources, selectedPlugin) { mutableStateOf(1) }
    var providerSearchHasMore by rememberRetainedPageState(source, accountKey, kind, query, unifiedSources, selectedPlugin) { mutableStateOf(false) }
    var media by rememberRetainedPageState(source, accountKey) { mutableStateOf<List<MeloXSearchMediaItem>>(emptyList()) }
    var selectedDetail by rememberRetainedPageState(source, accountKey) { mutableStateOf<SearchDetailDestination?>(null) }
    // 详情覆盖层的内容与可见性必须拆成两个 state：返回时只关 selectedDetail，
    // overlayDetail 一直保留到退出过渡跑完。否则返回瞬间 let 取到空、详情子树被
    // 立刻拆掉，共享元素封面就只有进入、没有返回。
    var overlayDetail by remember(source, accountKey) { mutableStateOf(selectedDetail) }
    // 卡片可见性直接用 `selectedDetail?.key` 驱动，与详情 hero 的 visible 完全同步
    // （进入即退出、返回即进入），确保 sharedElement 两端同时处于过渡、能一镜到底配对。
    // ⚠ 不再用 busy/排队串行化：`MeloXInterruptiblePage` 已支持在途改向（弹簧继承值与速度），
    //   退出途中再点卡直接改向即可 —— 排队会把点击压到 ~350ms 后才响应（＝「退出后不能立刻点击」）。
    // 整页子页面（分类页 / 播客页 / 没有 hero 的详情页）的**内容**：同样的道理，
    // 打开时写入、返回时不清，可见性由 subPageOpen 实时推导。
    var subPageContent by rememberRetainedPageState(source, accountKey) { mutableStateOf<SearchSubPage?>(null) }
    val detailBackProgress = remember { Animatable(0f) }
    var loading by remember(source, accountKey) { mutableStateOf(false) }
    var error by remember(source, accountKey) { mutableStateOf<String?>(null) }
    var selectedActionSong by rememberRetainedPageState(source, accountKey) { mutableStateOf<SearchSong?>(null) }
    val launchRequest = MeloXSearchLaunchBus.request
    var loadedSearch by rememberRetainedPageState(source, accountKey) { mutableStateOf<List<Any?>?>(null) }

    val visibleSongs = songs
    val visibleProviderSongs = providerSongs
    // 搜索代次：旧搜索（哪怕底层调用不响应取消）回来时不得覆盖新搜索的
    // 结果 / 错误 / loading。每次 effect 启动自增，写入前校验。
    val searchGeneration = remember { mutableIntStateOf(0) }
    // 当前结果列表归属（关键词+分类+音源…）：分页追加只允许接在同一归属的
    // 列表后面，retained 恢复出旧页码时先复位到第 1 页重取，避免串表。
    var resultsOwnerKey by rememberRetainedPageState(source, accountKey) { mutableStateOf<String?>(null) }
    var likeBusyIds by remember(source, accountKey) { mutableStateOf<Set<Long>>(emptySet()) }
    // 本地自建 + WebDAV 云端歌单（歌单分类时加载一次，按关键词过滤展示）。
    var localCloudPlaylists by remember(source, accountKey) { mutableStateOf<List<SearchLocalPlaylist>>(emptyList()) }
    val localCloudMatches = remember(query, localCloudPlaylists) {
        val keyword = query.trim()
        if (keyword.isBlank()) emptyList()
        else localCloudPlaylists.filter { it.title.contains(keyword, ignoreCase = true) }
    }

    fun likeSong(song: SearchSong) {
        if (song.id in likeBusyIds) return
        likeBusyIds = likeBusyIds + song.id
        scope.launch {
            try {
                val message = toggleSearchFavorite(appContext, song)
                MeloXToast.show(appContext, message)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // 失败只提示，不把整个结果列表换成错误页。
                MeloXToast.show(appContext, "收藏失败：${failure.meloXUserMessage("请稍后重试")}")
            } finally {
                likeBusyIds = likeBusyIds - song.id
            }
        }
    }

    fun retrySearch() {
        loadedSearch = null
        skipSearchDebounce = true
        searchTrigger += 1
    }

    fun loadMoreSearch() {
        if (loading || !providerSearchHasMore) return
        skipSearchDebounce = true
        providerSearchPage += 1
    }

    // 顶部折叠头驱动 —— 复刻 [ExploreCollapsingHeader] 的精确逻辑：折叠进度直接由
    // 子列表自身的 firstVisibleItemScrollOffset 驱动（与发现页同款），不依赖嵌套滚动
    // 连接。首屏内随 offset 从 0→1 收缩；越过首屏（index>0）后强制保持折叠、不回弹。
    val density = LocalDensity.current
    val collapseDistancePx = with(density) { 120.dp.toPx() }
    val listState = rememberLazyListState()
    // ⚠⚠ 这里**故意不** `by` 展开成 Float：折叠进度随滚动每帧变化，一旦在 SearchScreen
    //   主体的组合期读取，整个页面（含下方结果列表 `Box(weight(1f))`）就会每帧重组 ——
    //   滚动时的稳定掉帧源。改为把 State 对象往下传给独立的 [SearchCollapsingTitle]，
    //   由那个小组件自己订阅；主体只在传 lambda，不订阅。
    val collapseState = remember(listState, collapseDistancePx) {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 1f
            else (listState.firstVisibleItemScrollOffset / collapseDistancePx).coerceIn(0f, 1f)
        }
    }

    LaunchedEffect(source, availableKinds) {
        if (kind !in availableKinds) kind = MeloXSearchKind.Songs
    }

    LaunchedEffect(launchRequest, source) {
        launchRequest?.let { request ->
            skipSearchDebounce = true
            query = request.query
            kind = request.kind.takeIf { it in availableKinds } ?: MeloXSearchKind.Songs
            MeloXSearchLaunchBus.consume(request)
        }
    }

    // 本地自建 + WebDAV 云端歌单：进入歌单分类时在 IO 线程解析一次，
    // 之后按关键词过滤；不随每次击键重读 store / 重解码云端歌曲。
    LaunchedEffect(kind, selectedPlugin, source, accountKey) {
        if (kind != MeloXSearchKind.Playlists || selectedPlugin != null) return@LaunchedEffect
        try {
            localCloudPlaylists = withContext(Dispatchers.IO) {
                val localProvider = LocalProvider(appContext)
                val local = LocalMusicRepository(appContext).playlists().map { playlist ->
                    val playlistSongs = localProvider.resolvedPlaylistTracks(playlist)
                        .map(MeloXLegacyUiBridge::track)
                    SearchLocalPlaylist(
                        key = "local-playlist:${playlist.id}",
                        title = playlist.name,
                        label = "本地",
                        artworkUrl = playlistSongs.firstNotNullOfOrNull { it.artworkUrl?.takeIf(String::isNotBlank) },
                        songs = playlistSongs,
                    )
                }
                val cloud = WebDavCloudPlaylistsStore.entries(appContext)
                    .filterNot { item ->
                        item.isDeleted ||
                            item.id == WebDavLyraCodec.FAVORITES_PLAYLIST_ID ||
                            item.id == WebDavCloudPlaylistsStore.LOCAL_FILES_PLAYLIST_ID
                    }
                    .map { item ->
                        val playlistSongs = buildList {
                            for (index in 0 until item.songs.length()) {
                                item.songs.optJSONObject(index)
                                    ?.let(WebDavLyraCodec::decodeSong)
                                    ?.let(MeloXLegacyUiBridge::track)
                                    ?.let(::add)
                            }
                        }
                        SearchLocalPlaylist(
                            key = "cloud-playlist:${item.id}",
                            title = item.name,
                            label = "云端",
                            artworkUrl = playlistSongs.firstNotNullOfOrNull { it.artworkUrl?.takeIf(String::isNotBlank) },
                            songs = playlistSongs,
                        )
                    }
                local + cloud
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 本地/云端段加载失败不拖垮在线搜索结果；保留上次成功的数据。
        }
    }

    LaunchedEffect(query, kind, source, unifiedEnabled, unifiedSources, searchTrigger, selectedPlugin, providerSearchPage, pluginGeneration) {
        val requestKey = listOf(query, kind, source, unifiedEnabled, unifiedSources, searchTrigger, selectedPlugin, providerSearchPage, pluginGeneration)
        if (loadedSearch == requestKey) return@LaunchedEffect
        val generation = ++searchGeneration.intValue
        fun isCurrent() = searchGeneration.intValue == generation
        // 插件 chip 是页内状态：切到插件时不清空内置源的查询/结果，
        // 切回来 requestKey 与 loadedSearch 相同直接命中上面的早退恢复。
        if (selectedPlugin != null) {
            loading = false
            return@LaunchedEffect
        }
        val keyword = query.trim()
        if (keyword.isBlank()) {
            songs = emptyList()
            providerSongs = emptyList()
            providerPlaylists = emptyList()
            providerAlbums = emptyList()
            providerArtists = emptyList()
            unifiedFailures = emptyList()
            media = emptyList()
            providerSearchHasMore = false
            resultsOwnerKey = null
            error = null
            loading = false
            return@LaunchedEffect
        }
        val ownerKey = listOf(keyword, kind, source, unifiedEnabled, unifiedSources, selectedPlugin).joinToString("|")
        if (providerSearchPage > 1 && resultsOwnerKey != ownerKey) {
            // retained 恢复的页码与当前结果列表不是同一归属：复位重取第 1 页，
            // 本次 effect 随页码变化被取消重启。
            providerSearchPage = 1
            return@LaunchedEffect
        }
        val append = providerSearchPage > 1
        var effectiveRequestKey: List<Any?> = requestKey
        // 先亮「搜索中」反馈再防抖；分类切换/翻页/提交已置 skip，不等防抖。
        loading = true
        error = null
        try {
            val skipDebounce = skipSearchDebounce
            skipSearchDebounce = false
            if (!skipDebounce) delay(350)
            if (!isCurrent()) return@LaunchedEffect

            val linkedId = if (source == MusicSource.Netease) parseSongLink(keyword) else null
            if (linkedId != null) {
                val linked = universal.songDetail(linkedId)
                if (!isCurrent()) return@LaunchedEffect
                providerSongs = emptyList()
                unifiedFailures = emptyList()
                songs = listOfNotNull(linked)
                media = emptyList()
                providerSearchHasMore = false
                if (linked == null) error = "无法读取歌曲链接"
                // 切到歌曲分类会重启 effect：把 loadedSearch 记成新分类的 key，
                // 否则重启后会拿链接文本再搜一遍覆盖掉这首歌。
                effectiveRequestKey = requestKey.toMutableList().also { it[1] = MeloXSearchKind.Songs }
                kind = MeloXSearchKind.Songs
            } else when (kind) {
                MeloXSearchKind.Songs -> {
                    media = emptyList()
                    providerPlaylists = emptyList()
                    providerAlbums = emptyList()
                    providerArtists = emptyList()
                    if (unifiedEnabled && unifiedSources.size > 1) {
                        songs = emptyList()
                        val result = withContext(Dispatchers.IO) {
                            unifiedService.searchSourceIds(
                                query = keyword,
                                sources = unifiedSources,
                                page = providerSearchPage,
                                pageSizePerProvider = 25,
                            )
                        }
                        if (!isCurrent()) return@LaunchedEffect
                        val pageTracks = result.aggregated.mapNotNull { it.recommendation?.track }.ifEmpty { result.tracks }
                        providerSongs = if (append) {
                            (providerSongs + pageTracks).distinctBy { "${it.id.sourceId.value}:${it.id.value}" }
                        } else {
                            pageTracks
                        }
                        unifiedFailures = result.failures
                        providerSearchHasMore = result.pages.values.any { it.hasMore }
                    } else if (source == MusicSource.Netease) {
                        providerSongs = emptyList()
                        unifiedFailures = emptyList()
                        // 网易云搜索客户端只有 limit（上限 50、无 offset）：
                        // 「加载更多」加大 limit 重取超集，再到顶时 UI 明示上限。
                        val limit = if (providerSearchPage <= 1) 30 else 50
                        val result = songClient.ensureArtwork(songClient.searchSongs(keyword, limit = limit))
                        if (!isCurrent()) return@LaunchedEffect
                        songs = result
                        providerSearchHasMore = result.size >= limit && limit < 50
                    } else {
                        songs = emptyList()
                        unifiedFailures = emptyList()
                        val capability = providerSongSearch
                            ?: throw IllegalStateException("${source.displayName} 当前没有歌曲搜索能力")
                        val result = withContext(Dispatchers.IO) {
                            capability.searchSongs(keyword, page = providerSearchPage, pageSize = 50)
                        }
                        if (!isCurrent()) return@LaunchedEffect
                        providerSongs = if (append) {
                            (providerSongs + result.items).distinctBy { "${it.id.sourceId.value}:${it.id.value}" }
                        } else {
                            result.items
                        }
                        providerSearchHasMore = result.hasMore
                    }
                }

                MeloXSearchKind.Playlists -> {
                    songs = emptyList(); providerSongs = emptyList(); unifiedFailures = emptyList()
                    if (source == MusicSource.Netease) {
                        providerPlaylists = emptyList()
                        val limit = if (providerSearchPage <= 1) 30 else 50
                        val result = universal.searchMedia(keyword, kind, limit = limit)
                        if (!isCurrent()) return@LaunchedEffect
                        media = result
                        providerSearchHasMore = result.size >= limit && limit < 50
                    } else {
                        media = emptyList()
                        val capability = providerCatalog
                        if (capability == null || currentProvider !is PlaylistCapability) {
                            throw IllegalStateException("${source.displayName} 当前没有可用的歌单详情能力")
                        }
                        val result = withContext(Dispatchers.IO) {
                            capability.searchPlaylists(keyword, page = providerSearchPage, pageSize = 40)
                        }
                        if (!isCurrent()) return@LaunchedEffect
                        providerPlaylists = if (append) {
                            (providerPlaylists + result.items).distinctBy { "${it.id.sourceId.value}:${it.id.value}" }
                        } else {
                            result.items
                        }
                        providerSearchHasMore = result.hasMore
                    }
                }

                MeloXSearchKind.Albums -> {
                    songs = emptyList(); providerSongs = emptyList(); unifiedFailures = emptyList()
                    if (source == MusicSource.Netease) {
                        providerAlbums = emptyList()
                        val limit = if (providerSearchPage <= 1) 30 else 50
                        val result = universal.searchMedia(keyword, kind, limit = limit)
                        if (!isCurrent()) return@LaunchedEffect
                        media = result
                        providerSearchHasMore = result.size >= limit && limit < 50
                    } else {
                        media = emptyList()
                        val capability = providerCatalog
                        if (capability == null || currentProvider !is AlbumCapability) {
                            throw IllegalStateException("${source.displayName} 当前没有可用的专辑详情能力")
                        }
                        val result = withContext(Dispatchers.IO) {
                            capability.searchAlbums(keyword, page = providerSearchPage, pageSize = 40)
                        }
                        if (!isCurrent()) return@LaunchedEffect
                        providerAlbums = if (append) {
                            (providerAlbums + result.items).distinctBy { "${it.id.sourceId.value}:${it.id.value}" }
                        } else {
                            result.items
                        }
                        providerSearchHasMore = result.hasMore
                    }
                }

                MeloXSearchKind.Artists -> {
                    songs = emptyList(); providerSongs = emptyList(); unifiedFailures = emptyList()
                    if (source == MusicSource.Netease) {
                        providerArtists = emptyList()
                        val limit = if (providerSearchPage <= 1) 30 else 50
                        val result = universal.searchMedia(keyword, kind, limit = limit)
                        if (!isCurrent()) return@LaunchedEffect
                        media = result
                        providerSearchHasMore = result.size >= limit && limit < 50
                    } else {
                        media = emptyList()
                        val capability = providerCatalog
                        if (capability == null || currentProvider !is ArtistCapability) {
                            throw IllegalStateException("${source.displayName} 当前没有可用的歌手详情能力")
                        }
                        val result = withContext(Dispatchers.IO) {
                            capability.searchArtists(keyword, page = providerSearchPage, pageSize = 40)
                        }
                        if (!isCurrent()) return@LaunchedEffect
                        providerArtists = if (append) {
                            (providerArtists + result.items).distinctBy { "${it.id.sourceId.value}:${it.id.value}" }
                        } else {
                            result.items
                        }
                        providerSearchHasMore = result.hasMore
                    }
                }

                else -> {
                    providerSongs = emptyList(); unifiedFailures = emptyList()
                    if (source != MusicSource.Netease) {
                        media = emptyList()
                        throw IllegalStateException("${source.displayName} 不提供${kind.title}搜索")
                    }
                    val limit = if (providerSearchPage <= 1) 30 else 50
                    val result = universal.searchMedia(keyword, kind, limit = limit)
                    if (!isCurrent()) return@LaunchedEffect
                    media = result
                    songs = emptyList()
                    providerSearchHasMore = result.size >= limit && limit < 50
                }
            }
            if (!isCurrent()) return@LaunchedEffect
            if (error == null) {
                loadedSearch = effectiveRequestKey
                resultsOwnerKey = ownerKey
                // 历史只记提交（见 onSearch）或真正搜到结果的成功搜索；
                // 半截词/失败/无结果不进历史，分享链接也不进。
                val hasResults = songs.isNotEmpty() || providerSongs.isNotEmpty() ||
                    providerPlaylists.isNotEmpty() || providerAlbums.isNotEmpty() ||
                    providerArtists.isNotEmpty() || media.isNotEmpty()
                if (linkedId == null && hasResults) {
                    MeloXSearchHistoryStore.record(appContext, keyword)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (isCurrent()) {
                error = failure.meloXUserMessage("搜索失败")
                // 加载更多失败时保留已有列表与 hasMore，可直接重试；
                // 首屏失败才清 hasMore，避免对空列表翻页。
                if (!append) providerSearchHasMore = false
            }
        } finally {
            if (isCurrent()) loading = false
        }
    }

    // 走「右侧滑入覆盖层」的详情：封面能从搜索结果卡片一镜到底接进详情 hero 的那几类。
    // 网易云专辑/歌手/播客打开的是另一个 Activity（共享元素不能跨 Activity 配对），
    // provider 歌手详情没有 hero 封面 —— 都不在此列，改走下面的整页子页面层。
    val overlayDestination = selectedDetail?.takeIf { it.hasHeroOverlay() }
    // 整页子页面是否展开（实时可见性；内容在 subPageContent 那一侧保留）。
    val subPageOpen = selectedDetail != null && overlayDestination == null
    // 手势返回走完后位移停在 1（页面已在屏外）。下一次进入必须归零，
    // 否则新页面会带着满位移进来、永远停在屏幕右侧外面。
    LaunchedEffect(overlayDestination) {
        if (overlayDestination != null) detailBackProgress.snapTo(0f)
    }
    // 「推入动画期间不组合重子页面」闸门：provider 歌手详情首屏带重脚手架，
    // 组合本身落在推入动画窗口里就会掉帧，所以等推入落定后再组合真页面。
    // ⚠ 关页时**不**复位：退场动画期间必须继续画真页面，复位会把它换成占位、滑出去时闪一下。
    //   复位交给下一次打开（`subPageOpen` 变 true 时先置 false）。
    var subPageComposed by remember(source) { mutableStateOf(false) }
    LaunchedEffect(subPageOpen) {
        if (subPageOpen) {
            subPageComposed = false
            delay(meloXSettledMillis(MeloXMotion.PageEnterMillis, SubPageComposeSettleMillis))
            subPageComposed = true
        }
    }
    // 打开详情时可见性（selectedDetail）与内容（overlayDetail）同时写入。
    // 返回只清 selectedDetail，内容留到退出过渡跑完再自然 dispose。
    val onDetailSelected = rememberMeloXDetailSelection()
    fun applyDetail(destination: SearchDetailDestination) {
        onDetailSelected()
        selectedDetail = destination
        overlayDetail = destination
        // 没有 hero 的详情（provider 歌手）落在整页子页面层，内容同样要留到退场结束。
        if (!destination.hasHeroOverlay()) subPageContent = SearchSubPage.Detail(destination)
    }
    // ⚠ 立即执行、不排队：退场途中再点卡由 MeloXInterruptiblePage 的弹簧在途改向
    //   （继承当前位移与速度），点下去即响应 —— 这正是「退出后能立刻点击」。
    //   直接执行旧过渡会被取消，但那是弹簧改向该做的事（位置/速度双连续，无卡死态）。
    fun openDetail(destination: SearchDetailDestination) = applyDetail(destination)
    // 详情覆盖层的内容生命周期：只做「退场跑完再释放 overlayDetail」——
    // 退场期间详情子树仍在组合，封面才有机会一镜到底 morph 回结果卡片。
    // 途中再打开会让 overlayDestination 立刻变非空 ⇒ 本 effect 取消重启，内容不被清、直接续上。
    LaunchedEffect(overlayDestination) {
        if (overlayDestination == null && overlayDetail != null) {
            delay(meloXSettledMillis(MeloXMotion.PageExitMillis, OverlayTransitionSettleMillis))
            overlayDetail = null
        }
    }
    // The host-level BackHandler always wins over the system back button, so the
    // search page reports its current back action to the host through
    // onSearchBackState. The host reads it inside its own BackHandler and either
    // clears the query/overlay (via backClearSignal) or switches to the home
    // page. The search page never writes backClearSignal itself, otherwise
    // reacting to an overlay would clear the overlay and loop forever.
    LaunchedEffect(query, selectedDetail, overlayDestination) {
        onSearchBackState(
            when {
                overlayDestination != null || selectedDetail != null -> SearchBackAction.ClearOverlay
                query.isNotBlank() -> SearchBackAction.ClearQuery
                else -> SearchBackAction.SwitchToHome
            },
        )
    }
    var backActionConsumed by remember { mutableStateOf(SearchBackAction.SwitchToHome) }
    LaunchedEffect(backClearSignal.value, backActionConsumed) {
        val action = backClearSignal.value
        if (action == SearchBackAction.SwitchToHome || action == backActionConsumed) return@LaunchedEffect
        backActionConsumed = action
        when (action) {
            SearchBackAction.ClearOverlay -> {
                selectedDetail = null
                error = null
            }
            SearchBackAction.ClearQuery -> {
                query = ""
                skipSearchDebounce = false
                searchTrigger += 1
            }
            SearchBackAction.SwitchToHome -> Unit
        }
        backClearSignal.value = SearchBackAction.SwitchToHome
    }
    PredictiveBackHandler(enabled = overlayDestination != null) {
        try {
            it.collect { event -> detailBackProgress.snapTo(event.progress) }
            // 先启动退出过渡：此刻位移仍停在手势落点上，封面从这里一镜到底
            // morph 回结果卡片，剩余位移随后收尾。不能在关闭详情之后 snapTo(0f)：
            // 那会在页面已经在屏外时把位移瞬间归零，满屏不透明的详情页会闪回
            // 屏幕正中再滑出去。
            selectedDetail = null
            detailBackProgress.animateTo(1f, tween(160))
        } catch (_: CancellationException) {
            detailBackProgress.animateTo(0f, tween(160))
        }
    }
    BackHandler(enabled = overlayDestination == null && selectedDetail != null) {
        selectedDetail = null
    }

    // 顶层提供共享元素作用域：下面的结果卡片与右侧滑入的详情 hero 都在它里面，
    // 封面才能从卡片位置一镜到底 morph 到详情。
    SharedTransitionLayout(Modifier.fillMaxSize()) {
    val searchSharedScope = this
    Box(Modifier.fillMaxSize()) {
        // 搜索主页层。整页子页面推进来时**下沉 + 压暗 + 左移视差**（iOS 纵深），退回时反向复位。
        // ⚠ 有 hero 的详情（overlayDestination）打开时 subPageOpen 仍为 false ⇒ 主页保持静止；
        //   那是共享元素 morph 的必要条件（旧页一动、封面就错位），详见 [meloXPageRecede]。
        // ⚠⚠ **绝不能写 `by`**：委托会在组合作用域取 `State.value` ⇒ 搜索主页（含折叠头、
        //   分类行、结果列表）在整段推入/退回里**每帧重组**，真机读成掉帧。保留 State 对象、
        //   在 `meloXPageRecede { … }` 的 lambda 里读 `.value`，读取才落在 graphicsLayer
        //   阶段（只失效图层，不重组）。详见 [meloXPageRecede]。
        // ⚠ 时长/缓动**必须与推入页完全一致**：子页层已改为 `AnimatedContent` +
        //   `meloXPagePushSpec()`（ζ=1、k=800 临界阻尼弹簧），主页退让用**同一条**弹簧才严格互补
        //   （「子页滑出 (1→0)」与「主页回位 (…→0)」同曲线）；任何一侧换了参数，两页之间那条缝会忽宽忽窄。
        // ⚠ 统一走 `MeloXPageSpec`（同一条弹簧的 Float 通道）：被打断时弹簧继承当前速度
        //   ⇒ 主页平滑反转，无瞬移。旧版「snap 到起点再重放」会把主页从半路瞬移，正是顿挫来源，已废。
        val homeRecede = remember { Animatable(if (subPageOpen) 1f else 0f) }
        LaunchedEffect(subPageOpen) {
            val target = if (subPageOpen) 1f else 0f
            if (homeRecede.value == target) return@LaunchedEffect // 首帧 / 已到位：不重播
            homeRecede.animateTo(target, MeloXPageSpec)
        }
        // ⚠ 主页被整页子页盖住（已下沉）时，它的卡片**不能再占用共享元素 key** —— 否则会与
        //   子页/详情里的同名卡片构成**重复 shared key**，morph 的起点会错位（`SearchCardVisibility`
        //   正是靠 `destinationKey != selectedKey` 让被选中那张卡进入 exit 过渡）。
        val homeSelectedKey = if (subPageOpen) null else selectedDetail?.key
        AnimatedVisibility(
            // 旧页始终在场，退让交给 [meloXPageRecede]（不再走 enter/exit 的淡出）。
            visible = true,
            modifier = Modifier
                .fillMaxSize()
                .meloXPageRecede { homeRecede.value }
                // 被覆盖时屏蔽主页的无障碍节点（与设置列表同款），否则读屏会同时读出两层。
                .then(if (subPageOpen && !LocalMeloXListDetail.current) Modifier.clearAndSetSemantics { } else Modifier),
        ) {
                val window = rememberMeloXWindowInfo()
                Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = rememberMeloXStableStatusBarHeight())
            .padding(top = 26.dp)
            .padding(horizontal = if (window.supportsTwoPane) window.gutter else 0.dp),
                ) {
        // 顶部折叠头拆成独立组件（见 `SearchCollapsingTitle`）：折叠进度在**它内部**读，
        // 本页主体（搜索框、分类行、下方结果列表）完全不订阅那个每帧变化的 State。
        SearchCollapsingTitle(collapseProgress = { collapseState.value })
        SearchField(
            value = query,
            onValueChange = { query = it; skipSearchDebounce = false },
            onSearch = {
                // 提交即记历史（分享链接除外）；自动搜索只在搜到结果时记。
                val keyword = query.trim()
                if (keyword.isNotBlank() && parseSongLink(keyword) == null) {
                    MeloXSearchHistoryStore.record(appContext, keyword)
                }
                skipSearchDebounce = true
                searchTrigger += 1
            },
            source = source,
            onBack = { if (query.isNotBlank()) query = "" else onSearchExit() },
        )
        if (enabledPluginProviders.isNotEmpty() || selectedPlugin != null) {
            // 插件 chip 只是页内切换：不写全局 selectedSource、不丢查询词与
            // 内置源结果；点回内置 chip 即恢复之前的源与结果。
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp)) {
                item {
                    androidx.compose.material3.TextButton(onClick = { selectedPlugin = null }) {
                        Text(if (selectedPlugin == null) "✓ ${source.displayName}" else source.displayName)
                    }
                }
                itemsIndexed(enabledPluginProviders, key = { index, provider -> "plugin-provider-$index-${provider.sourceId.value}" }) { _, provider ->
                    androidx.compose.material3.TextButton(onClick = { selectedPlugin = provider.sourceId.value }) {
                        Text(if (selectedPlugin == provider.sourceId.value) "✓ ${provider.displayName}" else provider.displayName)
                    }
                }
            }
        }
        if (selectedPlugin == null) {
            // 分类 chip 在输入前就可见、可预选；切换分类不等防抖。
            SearchScopes(
                kind = kind,
                availableKinds = availableKinds,
                onKind = { skipSearchDebounce = true; kind = it },
            )
        }
        if (query.isBlank() && selectedPlugin == null) {
            SearchHistoryRow(
                onSearch = { keyword ->
                    query = keyword
                    skipSearchDebounce = true
                    searchTrigger += 1
                },
            )
        }

        val hasVisibleResults = when (kind) {
            MeloXSearchKind.Songs ->
                if ((unifiedEnabled && unifiedSources.size > 1) || source != MusicSource.Netease) {
                    providerSongs.isNotEmpty()
                } else {
                    songs.isNotEmpty()
                }
            MeloXSearchKind.Playlists ->
                (if (source == MusicSource.Netease) media.isNotEmpty() else providerPlaylists.isNotEmpty()) ||
                    localCloudMatches.isNotEmpty()
            MeloXSearchKind.Albums ->
                if (source == MusicSource.Netease) media.isNotEmpty() else providerAlbums.isNotEmpty()
            MeloXSearchKind.Artists ->
                if (source == MusicSource.Netease) media.isNotEmpty() else providerArtists.isNotEmpty()
            else -> media.isNotEmpty()
        }
        if (loading && selectedPlugin == null && query.isNotBlank()) {
            // 有旧结果时保留列表、只在顶部给进度；无结果时下方转圈。
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                color = SearchAccent,
            )
        }
        if (error != null && hasVisibleResults && selectedPlugin == null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    error.orEmpty(),
                    modifier = Modifier.weight(1f),
                    color = MeloXDestructiveRed,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = { retrySearch() }) { Text("重试") }
            }
        }
        if (kind == MeloXSearchKind.Playlists && selectedPlugin == null && query.isNotBlank() && localCloudMatches.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Text(
                    "本地 / 云端歌单",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f),
                    modifier = Modifier.padding(vertical = 6.dp),
                )
                localCloudMatches.take(10).forEach { playlist ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { openDetail(SearchDetailDestination.LocalPlaylist(playlist)) }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MeloXAsyncImage(
                            playlist.artworkUrl,
                            null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(com.lladlam.melox.ui.glass.MeloXRowCover.size).clip(RoundedCornerShape(com.lladlam.melox.ui.glass.MeloXRowCover.radius)),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(playlist.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 17.sp)
                            Text(
                                "${playlist.label} · ${playlist.songs.size} 首",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f),
                                fontSize = 13.sp,
                            )
                        }
                        MeloXSymbolIcon(MeloXSymbol.ChevronRight, Modifier.size(18.dp), MaterialTheme.colorScheme.onSurface.copy(alpha = .3f), iconSize = 20.sp)
                    }
                }
                if (localCloudMatches.size > 10) {
                    Text(
                        "仅显示前 10 个本地 / 云端歌单（共 ${localCloudMatches.size} 个匹配）",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = .08f))
            }
        }

        Box(Modifier.weight(1f)) {
            when {
                selectedPlugin != null -> PluginSearchResults(providerRegistry, selectedPlugin!!, query, pluginGeneration)
                query.isBlank() -> Box(Modifier.fillMaxSize())
                loading && !hasVisibleResults -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = SearchAccent)
                }
                error != null && !hasVisibleResults -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("搜索失败", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Text(
                            error.orEmpty(),
                            color = MeloXDestructiveRed,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(top = 6.dp, start = 28.dp, end = 28.dp),
                        )
                        TextButton(onClick = { retrySearch() }, modifier = Modifier.padding(top = 8.dp)) {
                            Text("重试")
                        }
                    }
                }
                // The render branch must use the same predicate as the fetch branch
                // (unifiedEnabled && unifiedSources.size > 1). Otherwise enabling unified
                // search with a single source renders an empty provider list while the
                // legacy NetEase results were fetched successfully and discarded.
                kind == MeloXSearchKind.Songs &&
                    ((unifiedEnabled && unifiedSources.size > 1) || source != MusicSource.Netease) ->
                    ProviderSearchSongResults(
                        state = listState,
                        values = visibleProviderSongs,
                        failures = unifiedFailures,
                        // 歌曲行恒显示来源，聚合/单源都一样。
                        showSource = true,
                        emptyMessage = "没有找到与「${query.trim()}」相关的歌曲",
                        onPlay = { track ->
                            ProviderPlaybackCommands.playQueue(
                                context = context,
                                tracks = visibleProviderSongs,
                                selectedTrackId = track.id,
                                onFailure = { failure ->
                                    MeloXToast.show(appContext, failure.meloXUserMessage("播放失败"))
                                },
                            )
                        },
                    )
                kind == MeloXSearchKind.Songs -> SearchSongResults(
                    state = listState,
                    values = visibleSongs,
                    emptyMessage = "没有找到与「${query.trim()}」相关的歌曲",
                    onPlay = { song -> PlaybackCommands.playQueue(context, visibleSongs, song.id) },
                    onMore = { selectedActionSong = it },
                    onLike = { song -> likeSong(song) },
                )
                source != MusicSource.Netease && kind == MeloXSearchKind.Playlists -> ProviderSearchMediaResults(
                    state = listState,
                    values = providerPlaylists.map { ProviderSearchDestination.Playlist(it) },
                    onOpen = { openDetail(SearchDetailDestination.Provider(it)) },
                    sharedTransitionScope = searchSharedScope,
                    selectedKey = homeSelectedKey,
                    suppressEmpty = localCloudMatches.isNotEmpty(),
                    emptyMessage = "没有找到与「${query.trim()}」相关的歌单",
                )
                source != MusicSource.Netease && kind == MeloXSearchKind.Albums -> ProviderSearchMediaResults(
                    state = listState,
                    values = providerAlbums.map { ProviderSearchDestination.Album(it) },
                    onOpen = { openDetail(SearchDetailDestination.Provider(it)) },
                    sharedTransitionScope = searchSharedScope,
                    selectedKey = homeSelectedKey,
                    emptyMessage = "没有找到与「${query.trim()}」相关的专辑",
                )
                source != MusicSource.Netease && kind == MeloXSearchKind.Artists -> ProviderSearchMediaResults(
                    state = listState,
                    values = providerArtists.map { ProviderSearchDestination.Artist(it) },
                    onOpen = { openDetail(SearchDetailDestination.Provider(it)) },
                    emptyMessage = "没有找到与「${query.trim()}」相关的歌手",
                )
                else -> SearchMediaResults(
                    state = listState,
                    values = media,
                    onOpen = { item ->
                        when (item.kind) {
                            MeloXSearchKind.Albums, MeloXSearchKind.Artists, MeloXSearchKind.Podcasts -> MeloXCollectionDetailActivity.launch(context, item)
                            MeloXSearchKind.Users -> MeloXAccountActivity.launch(context, item.id)
                            else -> openDetail(SearchDetailDestination.Netease(item))
                        }
                    },
                    sharedTransitionScope = searchSharedScope,
                    selectedKey = homeSelectedKey,
                    suppressEmpty = kind == MeloXSearchKind.Playlists && localCloudMatches.isNotEmpty(),
                    emptyMessage = "没有找到与「${query.trim()}」相关的${kind.title}",
                )
            }
        }
        if (selectedPlugin == null && query.isNotBlank() && hasVisibleResults) {
            val cappedCount = when {
                providerSearchHasMore -> null
                source == MusicSource.Netease && kind == MeloXSearchKind.Songs &&
                    !(unifiedEnabled && unifiedSources.size > 1) && songs.size >= 50 -> songs.size
                source == MusicSource.Netease && kind != MeloXSearchKind.Songs && media.size >= 50 -> media.size
                else -> null
            }
            if (providerSearchHasMore || cappedCount != null) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = MeloXBottomContentClearance),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (providerSearchHasMore) {
                        TextButton(enabled = !loading, onClick = { loadMoreSearch() }) {
                            Text(if (loading) "加载中…" else "加载更多")
                        }
                    } else if (cappedCount != null) {
                        Text(
                            "仅显示前 $cappedCount 条（网易云搜索上限）",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                }
            }
        }
            }
        }
        // 整页子页面层：没有 hero 的详情页（provider 歌手）走「整页推入」：
        // 自带不透明背板 + 从右侧满宽滑入盖住主页，主页同步向左视差退让；退回时反向滑出。
        // ⚠ 背板必须在这里自己画：MeloX 的页面本身都是透明底、不透明背板只在 MeloXApp 根部
        //   画一次；不补背板，整页滑入的全程会把下层列表透出来，观感是撕裂而不是推入。
        // 内容取 subPageContent（返回时不清），退场动画期间才有东西可画。
        MeloXInterruptiblePage(
            visible = subPageOpen,
            onBack = { selectedDetail = null },
            retreatProgress = { 0f },
            modifier = Modifier.fillMaxSize().zIndex(1f),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
            ) {
            when (val page = subPageContent) {
                // provider 歌手详情同样「推入里没有 sharedElement 两端」⇒ 同样可以晚组合。
                is SearchSubPage.Detail -> if (subPageComposed) SearchCollectionDetail(
                    destination = page.destination,
                    universal = universal,
                    library = library,
                    providerRegistry = providerRegistry,
                    onBack = { selectedDetail = null },
                ) else MeloXSubPagePlaceholder()
                null -> Unit
            }
            }
        }
        // 详情覆盖层。zIndex 要压在整页子页面层之上（从分类页点歌单时两层同时在场）。
        // visible 只由 selectedDetail 驱动，内容取 overlayDetail（返回时不清），
        // 于是退出过渡期间详情子树仍在组合里，封面才有机会一镜到底 morph 回结果卡片。
        MeloXInterruptiblePage(
            visible = overlayDestination != null,
            onBack = { selectedDetail = null },
            retreatProgress = { detailBackProgress.value },
            modifier = Modifier.fillMaxSize().zIndex(2f),
        ) {
            val detailVisibilityScope = this
            overlayDetail?.let { destination ->
                SearchCollectionDetail(
                    destination = destination,
                    universal = universal,
                    library = library,
                    providerRegistry = providerRegistry,
                    onBack = { selectedDetail = null },
                    sharedTransitionScope = searchSharedScope,
                    animatedVisibilityScope = detailVisibilityScope,
                    artworkSharedKey = searchArtworkSharedKey(destination),
                )
            }
        }
    }
    } // SharedTransitionLayout
    selectedActionSong?.let { song ->
        MeloXSongActionsOverlay(
            song = song,
            queue = visibleSongs,
            visible = true,
            onDismiss = { selectedActionSong = null },
        )
    }
}

@Composable
private fun PluginSearchResults(
    registry: com.lladlam.melox.core.music.provider.MusicProviderRegistry,
    sourceValue: String,
    query: String,
    generation: Long,
) {
    val context = LocalContext.current
    val state = rememberLazyListState()
    PluginCatalogBrowser(registry, sourceValue, query, generation) { tracks ->
        ProviderSearchSongResults(state, tracks, emptyList(), true) { track ->
            ProviderPlaybackCommands.playQueue(context, tracks, track.id)
        }
    }
}

/**
 * 结果卡片封面与详情 hero 共用的配对 key。带前缀是为了避免同一作用域内撞 key
 * （「热门推荐」与结果列表可能含同一个歌单）。key 直接复用
 * [SearchDetailDestination.key]，于是「点了哪张卡」和「详情开到哪个目的地」
 * 必然算出同一个 key。
 */
private const val SearchArtworkKeyPrefix = "search-collection-artwork-"

private fun searchArtworkSharedKey(destination: SearchDetailDestination): String =
    SearchArtworkKeyPrefix + destination.key

private fun searchArtworkSharedKey(destinationKey: String): String =
    SearchArtworkKeyPrefix + destinationKey

/**
 * 把结果卡片封面挂到宿主顶层的 SharedTransitionLayout 上，使搜索页打开歌单/专辑时
 * 封面能从卡片位置一镜到底 morph 到详情 hero。scope 为空（未接入共享元素的场景）
 * 时原样返回，不影响常规渲染。
 */
@Composable
@OptIn(ExperimentalSharedTransitionApi::class)
private fun Modifier.meloXSearchSharedArtwork(
    sharedTransitionScope: SharedTransitionScope?,
    animatedVisibilityScope: AnimatedVisibilityScope?,
    key: String,
): Modifier {
    if (LocalMeloXListDetail.current || sharedTransitionScope == null || animatedVisibilityScope == null) return this
    return with(sharedTransitionScope) {
        this@meloXSearchSharedArtwork.sharedElement(
            sharedContentState = rememberSharedContentState(key = key),
            animatedVisibilityScope = animatedVisibilityScope,
            // ⚠ 必须显式传：默认是渐近弹簧，会「追动靶」并在整页滑入结束的瞬间被硬切补齐
            //   —— 用户报的「最后一帧横移调整位置」。见 [MeloXPageBoundsTransform] 的完整推导。
            boundsTransform = MeloXPageBoundsTransform,
            // 过渡期间封面留在共享 overlay 层，避免被列表/详情的裁剪吃掉。
            renderInOverlayDuringTransition = true,
            zIndexInOverlay = 1f,
        )
    }
}

/**
 * 被点选中的那张卡必须真的进入 exit 过渡，共享元素才会配对：
 * 恒可见（`AnimatedVisibility(visible = true)`）是配不上的。
 */
@Composable
private fun SearchCardVisibility(
    destinationKey: String,
    selectedKey: String?,
    modifier: Modifier = Modifier,
    content: @Composable AnimatedVisibilityScope.() -> Unit,
) {
    AnimatedVisibility(
        visible = LocalMeloXListDetail.current || destinationKey != selectedKey,
        enter = fadeIn() + scaleIn(),
        exit = fadeOut() + scaleOut(),
        modifier = modifier,
        label = "search-card-$destinationKey",
        content = content,
    )
}

@Composable
private fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    onSearch: () -> Unit,
    source: MusicSource,
    onBack: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val clearDescription = stringResource(R.string.search_clear)
    MeloXGlassTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier
            .padding(horizontal = 20.dp),
        leadingContent = {
            MeloXSearchBackMorphIcon(
                focused = focused,
                modifier = Modifier
                    .size(44.dp)
                    .clickable(role = Role.Button, onClick = onBack)
                    .padding(11.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .58f),
                contentDescription = stringResource(if (focused) R.string.action_back else R.string.tab_search),
            )
        },
        trailingContent = {
            Row {
                if (value.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clickable(role = Role.Button) { onSearch() }
                            .semantics { contentDescription = "搜索" },
                        contentAlignment = Alignment.Center,
                    ) {
                        MeloXSymbolIcon(
                            symbol = MeloXSymbol.Search,
                            modifier = Modifier.size(18.dp),
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .56f),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clickable(role = Role.Button) { onValueChange("") }
                            .semantics { contentDescription = clearDescription },
                        contentAlignment = Alignment.Center,
                    ) {
                        MeloXSymbolIcon(
                            symbol = MeloXSymbol.Xmark,
                            modifier = Modifier.size(15.dp),
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .56f),
                        )
                    }
                }
            }
        },
        textStyle = androidx.compose.ui.text.TextStyle(
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 17.sp,
            lineHeight = 22.sp,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        onFocusChanged = { focused = it },
    )
}

@Composable
private fun SearchScopes(
    kind: MeloXSearchKind,
    availableKinds: List<MeloXSearchKind>,
    onKind: (MeloXSearchKind) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(availableKinds) { item ->
            MeloXGlassButton(
                onClick = { onKind(item) },
                modifier = Modifier
                    .height(44.dp)
                    .padding(horizontal = 0.dp),
                style = MeloXGlassButtonStyle.Bordered,
                shape = MeloXShapes.capsule,
                tint = if (item == kind) MeloXSystemColors.Blue.copy(alpha = .28f) else Color.Transparent,
                surfaceColor = if (item == kind) MeloXSystemColors.Blue.copy(alpha = .16f) else MaterialTheme.colorScheme.onBackground.copy(alpha = .045f),
                contentPadding = PaddingValues(horizontal = 15.dp),
            ) {
                Text(
                    item.title,
                    color = if (item == kind) SearchAccent else MaterialTheme.colorScheme.onSurface,
                    fontWeight = if (item == kind) FontWeight.SemiBold else FontWeight.Medium,
                )
            }
        }
    }
}

/**
 * 空态搜索页只保留历史记录（对齐 Lyra）：无关键词时不展示分类与歌单推荐。
 * revision 只在**本行**读取，避免记录历史时重组成整个搜索页。
 */
@Composable
private fun SearchHistoryRow(
    onSearch: (String) -> Unit,
) {
    val context = LocalContext.current
    val revision = MeloXSearchHistoryStore.revision
    val history = remember(revision) { MeloXSearchHistoryStore.entries(context) }
    if (history.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MeloXSymbolIcon(
                symbol = MeloXSymbol.Clock,
                modifier = Modifier.size(15.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "搜索历史",
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f),
            )
            Spacer(Modifier.weight(1f))
            TextButton(onClick = {
                // Reversible: clear immediately, undo restores the snapshot
                // (record() prepends, so replay in reverse to keep order).
                val snapshot = history
                MeloXSearchHistoryStore.clear(context)
                MeloXUndoSnackbar.show("已清除搜索历史") {
                    snapshot.asReversed().forEach { MeloXSearchHistoryStore.record(context, it) }
                }
            }) {
                Text("清除", fontSize = 14.sp, color = SearchAccent)
            }
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(history, key = { index, item -> "history-$index-$item" }) { _, item ->
                Row(
                    Modifier
                        .height(36.dp)
                        .clip(MeloXShapes.capsule)
                        .background(MaterialTheme.colorScheme.onBackground.copy(alpha = .045f))
                        .clickable(role = Role.Button) { onSearch(item) }
                        .padding(start = 14.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        item,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .82f),
                    )
                    Spacer(Modifier.width(4.dp))
                    Box(
                        Modifier
                            .size(24.dp)
                            .clickable(role = Role.Button) {
                                // Store 无单删 API：清掉后按原序回填其余条目。
                                val rest = MeloXSearchHistoryStore.entries(context)
                                    .filterNot { it.equals(item, ignoreCase = true) }
                                MeloXSearchHistoryStore.clear(context)
                                rest.asReversed().forEach { MeloXSearchHistoryStore.record(context, it) }
                            }
                            .semantics { contentDescription = "删除搜索历史 $item" },
                        contentAlignment = Alignment.Center,
                    ) {
                        MeloXSymbolIcon(
                            symbol = MeloXSymbol.Xmark,
                            modifier = Modifier.size(11.dp),
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ProviderSearchSongResults(
    state: LazyListState = rememberLazyListState(),
    values: List<MusicTrack>,
    failures: List<UnifiedMusicService.SearchFailure>,
    showSource: Boolean,
    emptyMessage: String? = null,
    onPlay: (MusicTrack) -> Unit,
) {
    val context = LocalContext.current
    val providerDownloads = remember(context) { MeloXProviderDownloadStore.get(context) }
    val providers = remember(context) { MeloXMusicProviders.create(context) }
    var actionTrack by remember { mutableStateOf<MusicTrack?>(null) }
    LazyColumn(
        state = state,
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = MeloXBottomContentClearance),
    ) {
        if (failures.isNotEmpty()) {
            item {
                Text(
                    failures.joinToString("；") { "${it.sourceId.displayName}：${it.message}" },
                    modifier = Modifier.padding(vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }
        if (values.isEmpty()) {
            item { SearchEmptyInline(emptyMessage ?: stringResource(R.string.search_no_songs)) }
        } else {
            itemsIndexed(values, key = { index, track -> "provider:$index:${track.id.sourceId.value}:${track.id.value}" }) { _, track ->
                SearchSwipeSongRow(
                    song = MeloXLegacyUiBridge.track(track),
                    onPlay = { onPlay(track) },
                    onMore = { actionTrack = track },
                    // Same gate as the song-actions overlay / batch sheet:
                    // declared Download capability for built-ins too
                    // (Spotify implements DownloadCapability only to refuse
                    // and must not be downloadable via a built-in bypass),
                    // or the Qishui playback-resolution path.
                    endAction = if (providers[track.id.sourceId]?.let { provider ->
                            (provider is com.lladlam.melox.core.music.provider.DownloadCapability &&
                                provider.supports(com.lladlam.melox.core.music.provider.MusicCapability.Download)) ||
                                (provider is com.lladlam.melox.core.music.provider.PlaybackCapability &&
                                    provider !is com.lladlam.melox.core.music.provider.DownloadCapability &&
                                    track.id.sourceId.builtIn == MusicSource.Qishui)
                        } == true) MeloXSwipeAction(stringResource(R.string.search_download_local), MeloXSymbol.Download, Color(0xFF0EA5E9)) {
                        providerDownloads.start(track)
                    } else null,
                    sourceLabel = track.id.sourceId.displayName.takeIf { showSource },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = .08f))
            }
        }
    }
    actionTrack?.let { track ->
        MeloXSongActionsOverlay(
            song = MeloXLegacyUiBridge.track(track),
            queue = values.map(MeloXLegacyUiBridge::track),
            visible = true,
            onDismiss = { actionTrack = null },
        )
    }
}

@Composable
private fun ProviderSearchMediaResults(
    state: LazyListState = rememberLazyListState(),
    values: List<ProviderSearchDestination>,
    onOpen: (ProviderSearchDestination) -> Unit,
    sharedTransitionScope: SharedTransitionScope? = null,
    selectedKey: String? = null,
    suppressEmpty: Boolean = false,
    emptyMessage: String? = null,
) {
    if (values.isEmpty()) {
        if (!suppressEmpty) SearchEmpty(emptyMessage ?: stringResource(R.string.search_no_results))
        return
    }
    LazyColumn(
        state = state,
        // 触顶/触底橡胶回弹触感。
        modifier = Modifier.meloXEdgeOverscrollHaptic(state),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = MeloXBottomContentClearance),
    ) {
        itemsIndexed(values, key = { index, item -> "destination-$index-${item.key}" }) { _, item ->
            val artworkShape = if (item.kind == MeloXSearchKind.Artists) CircleShape else RoundedCornerShape(8.dp)
            SearchCardVisibility(
                destinationKey = item.key,
                selectedKey = selectedKey,
                modifier = Modifier.animateItem(),
            ) {
                val cardVisibilityScope = this
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onOpen(item) }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .meloXSearchSharedArtwork(
                                sharedTransitionScope = sharedTransitionScope,
                                animatedVisibilityScope = cardVisibilityScope,
                                key = searchArtworkSharedKey(item.key),
                            )
                            .size(54.dp)
                            .clip(artworkShape),
                    ) {
                        MeloXAsyncImage(item.artworkUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 17.sp)
                        Text(
                            item.subtitle.ifBlank { item.kind.title },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f),
                            fontSize = 13.sp,
                        )
                    }
                    MeloXSymbolIcon(MeloXSymbol.ChevronRight, Modifier.size(18.dp), MaterialTheme.colorScheme.onSurface.copy(alpha = .3f), iconSize = 20.sp)
                }
            }
        }
    }
}

@Composable
private fun SearchSongResults(
    state: LazyListState = rememberLazyListState(),
    values: List<SearchSong>,
    emptyMessage: String? = null,
    onPlay: (SearchSong) -> Unit,
    onMore: (SearchSong) -> Unit,
    onLike: (SearchSong) -> Unit,
) {
    if (values.isEmpty()) { SearchEmpty(emptyMessage ?: stringResource(R.string.search_no_songs)); return }
    LazyColumn(
        state = state,
        // 触顶/触底橡胶回弹触感。
        modifier = Modifier.meloXEdgeOverscrollHaptic(state),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = MeloXBottomContentClearance),
    ) {
        itemsIndexed(values, key = { index, song -> "search-song-$index-${song.id}" }) { _, song ->
            SearchSwipeSongRow(
                song = song,
                onPlay = { onPlay(song) },
                onMore = { onMore(song) },
                endAction = MeloXSwipeAction(stringResource(R.string.artist_add_library), MeloXSymbol.Heart, MeloXBrandRed) { onLike(song) },
                sourceLabel = "网易云",
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = .08f))
        }
    }
}

@Composable
private fun SearchSwipeSongRow(
    song: SearchSong,
    onPlay: () -> Unit,
    onMore: (() -> Unit)?,
    endAction: MeloXSwipeAction?,
    sourceLabel: String? = null,
) {
    val context = LocalContext.current
    MeloXSwipeActionRow(
        startActions = listOf(
            MeloXSwipeAction(stringResource(R.string.player_play_next), MeloXSymbol.Next, Color(0xFF8E5AF7)) { PlaybackCommands.playNext(context, song) },
            MeloXSwipeAction(stringResource(R.string.artist_play_later), MeloXSymbol.Queue, Color(0xFFFF9F0A)) { PlaybackCommands.addToQueue(context, song) },
        ),
        endActions = listOfNotNull(endAction),
        startFullSwipeActionIndex = if (MeloXSettingsRuntime.swipeFullAction == MeloXSwipeFullAction.AddToQueue) 1 else 0,
        onClick = onPlay,
        onLongClick = onMore,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MeloXAsyncImage(song.artworkUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.size(com.lladlam.melox.ui.glass.MeloXRowCover.size).clip(RoundedCornerShape(com.lladlam.melox.ui.glass.MeloXRowCover.radius)))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(song.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                Text(
                    buildList {
                        // Source first, then the artist: aggregation picks one
                        // source per identical song, so the choice must be
                        // visible before the artist rather than after it.
                        sourceLabel?.let(::add)
                        add(song.artists)
                        song.album.takeIf(String::isNotBlank)?.let(::add)
                    }.joinToString(" · "),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f),
                )
            }
            // Gesture map: visible more button, same actions as long-press.
            if (onMore != null) {
                Box(
                    Modifier
                        .size(38.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = androidx.compose.ui.semantics.Role.Button,
                            onClickLabel = stringResource(R.string.action_more),
                            onClick = onMore,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    MeloXSymbolIcon(
                        MeloXSymbol.MoreVertical,
                        Modifier.size(20.dp),
                        MaterialTheme.colorScheme.onSurface.copy(alpha = .45f),
                        iconSize = 20.sp,
                        contentDescription = stringResource(R.string.action_more),
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchMediaResults(
    state: LazyListState = rememberLazyListState(),
    values: List<MeloXSearchMediaItem>,
    onOpen: (MeloXSearchMediaItem) -> Unit,
    sharedTransitionScope: SharedTransitionScope? = null,
    selectedKey: String? = null,
    suppressEmpty: Boolean = false,
    emptyMessage: String? = null,
) {
    if (values.isEmpty()) {
        if (!suppressEmpty) SearchEmpty(emptyMessage ?: stringResource(R.string.search_no_results))
        return
    }
    // 播客行内直接短路 launch（OneShot），需要 Activity context。
    val context = LocalContext.current
    LazyColumn(
        state = state,
        // 触顶/触底橡胶回弹触感。
        modifier = Modifier.meloXEdgeOverscrollHaptic(state),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = MeloXBottomContentClearance),
    ) {
        itemsIndexed(values, key = { index, item -> "collection-$index-${item.kind}-${item.id}" }) { _, item ->
            val destinationKey = SearchDetailDestination.Netease(item).key
            val artworkShape = if (item.kind == MeloXSearchKind.Artists || item.kind == MeloXSearchKind.Users) CircleShape else RoundedCornerShape(8.dp)
            SearchCardVisibility(
                destinationKey = destinationKey,
                selectedKey = selectedKey,
                modifier = Modifier.animateItem(),
            ) {
                val cardVisibilityScope = this
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onOpen(item) }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .meloXSearchSharedArtwork(
                                sharedTransitionScope = sharedTransitionScope,
                                animatedVisibilityScope = cardVisibilityScope,
                                key = searchArtworkSharedKey(destinationKey),
                            )
                            .size(54.dp)
                            .clip(artworkShape),
                    ) {
                        MeloXAsyncImage(item.artworkUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 17.sp)
                        Text(item.subtitle.ifBlank { if (item.trackCount > 0) "${item.trackCount} 首" else item.kind.title }, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f), fontSize = 13.sp)
                    }
                    MeloXSymbolIcon(MeloXSymbol.ChevronRight, Modifier.size(18.dp), MaterialTheme.colorScheme.onSurface.copy(alpha = .3f), iconSize = 20.sp)
                }
            }
        }
    }
}

/**
 * **整页子页在「推入动画期间」的轻量占位。**
 *
 * ### 为什么需要它（2026-10-09，修「搜索-浏览类别-播客」一顿一顿）
 * 推入动画的目标帧率是 120fps（8.3ms/帧预算）——
 * 任何重脚手架只要落在动画窗口里就会把帧顶到 16.7ms+，读成顿挫。而播客首屏自带
 * **嵌套 `SharedTransitionLayout` + `PullToRefreshBox` + 无限进度动画**，一组合就占住 UI 线程。
 * 占位里**只有**一个（宿主已画的）背板 + 一个进度指示器 ⇒ 逐帧成本可忽略。
 * 推入落定后由真页面替换（判据见 `SearchScreen` 的 `subPageComposed`）。
 *
 * ⛔ 只给「推入期间没有任何 sharedElement 两端」的子页用 —— 分类页 / 详情覆盖层必须全程在场，
 *   晚组合一步共享元素就配不上对、morph 直接断。
 */
@Composable
private fun MeloXSubPagePlaceholder() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = SearchAccent)
    }
}

@Composable
private fun SearchCollectionDetail(
    destination: SearchDetailDestination,
    universal: NeteaseUniversalSearchClient,
    library: NeteaseLibraryClient,
    providerRegistry: com.lladlam.melox.core.music.provider.MusicProviderRegistry,
    onBack: () -> Unit,
    // 覆盖层打开时把宿主的共享元素作用域与配对 key 透传给详情 hero，封面才能
    // 从结果卡片一镜到底 morph 进来/回去。不传则保持「自建作用域 + 淡入」。
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    artworkSharedKey: String? = null,
) {
    when (destination) {
        is SearchDetailDestination.Netease -> if (destination.value.kind == MeloXSearchKind.Playlists) {
            val value = destination.value
            MeloXUnifiedPlaylistDetailScreen(
                playlist = com.lladlam.melox.core.library.NeteasePlaylistSummary(
                    id = value.id,
                    name = value.title,
                    coverUrl = value.artworkUrl,
                    trackCount = value.trackCount,
                    creatorName = value.subtitle,
                ),
                onBack = onBack,
                sharedTransitionScope = sharedTransitionScope,
                animatedVisibilityScope = animatedVisibilityScope,
                artworkSharedKey = artworkSharedKey,
            )
            return
        }
        is SearchDetailDestination.Provider -> {
            val value = destination.value
            if (value is ProviderSearchDestination.Playlist) {
                MeloXUnifiedPlaylistDetailScreen(
                    playlist = MeloXLegacyUiBridge.playlist(value.value),
                    onBack = onBack,
                    sharedTransitionScope = sharedTransitionScope,
                    animatedVisibilityScope = animatedVisibilityScope,
                    artworkSharedKey = artworkSharedKey,
                )
                return
            }
            if (value is ProviderSearchDestination.Album) {
                MeloXUnifiedProviderAlbumDetailScreen(
                    album = value.value,
                    onBack = onBack,
                    sharedTransitionScope = sharedTransitionScope,
                    animatedVisibilityScope = animatedVisibilityScope,
                    artworkSharedKey = artworkSharedKey,
                )
                return
            }
            if (value is ProviderSearchDestination.Artist) {
                MeloXProviderArtistDetailScreen(artist = value.value, onBack = onBack)
                return
            }
        }
        // Local/cloud playlist: fall through to the generic detail below,
        // which seeds its song list from destination.value.songs.
        is SearchDetailDestination.LocalPlaylist -> Unit
    }
    val context = LocalContext.current
    val appContext = context.applicationContext
    val scope = rememberCoroutineScope()
    val providers = remember(context) { MeloXMusicProviders.create(context) }
    val localPlaylist = (destination as? SearchDetailDestination.LocalPlaylist)?.value
    var songs by remember(destination.key) {
        mutableStateOf<List<SearchSong>>(localPlaylist?.songs.orEmpty())
    }
    var providerTracks by remember(destination.key) { mutableStateOf<List<MusicTrack>>(emptyList()) }
    var loading by remember(destination.key) { mutableStateOf(localPlaylist == null) }
    var error by remember(destination.key) { mutableStateOf<String?>(null) }
    var selectedActionSong by remember(destination.key) { mutableStateOf<SearchSong?>(null) }
    var reloadTick by remember(destination.key) { mutableIntStateOf(0) }
    var likeBusyIds by remember(destination.key) { mutableStateOf<Set<Long>>(emptySet()) }
    val detailGeneration = remember { mutableIntStateOf(0) }

    fun likeSong(song: SearchSong) {
        if (song.id in likeBusyIds) return
        likeBusyIds = likeBusyIds + song.id
        scope.launch {
            try {
                val message = toggleSearchFavorite(appContext, song)
                MeloXToast.show(appContext, message)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                MeloXToast.show(appContext, "收藏失败：${failure.meloXUserMessage("请稍后重试")}")
            } finally {
                likeBusyIds = likeBusyIds - song.id
            }
        }
    }

    LaunchedEffect(destination.key, reloadTick) {
        if (localPlaylist != null) {
            songs = localPlaylist.songs
            loading = false
            error = null
            return@LaunchedEffect
        }
        val generation = ++detailGeneration.intValue
        fun isCurrent() = detailGeneration.intValue == generation
        loading = true
        error = null
        try {
            val (neteaseSongs, commonTracks) =
            withContext(Dispatchers.IO) {
                when (destination) {
                    is SearchDetailDestination.Netease -> {
                        val item = destination.value
                        val values = if (item.kind == MeloXSearchKind.Playlists) {
                            library.playlistDetail(item.id).songs
                        } else {
                            universal.collectionSongs(item)
                        }
                        values to emptyList<MusicTrack>()
                    }
                    is SearchDetailDestination.Provider -> {
                        val item = destination.value
                        val provider = providerRegistry[item.source] ?: error("音源已禁用或卸载：${item.source.value}")
                        val tracks = when (item) {
                            is ProviderSearchDestination.Playlist -> {
                                val capability = provider as? PlaylistCapability
                                    ?: throw IllegalStateException("${item.source.displayName} 当前不提供歌单详情")
                                capability.loadAllPlaylistTracks(item.value, pageSize = 200).tracks
                            }
                            is ProviderSearchDestination.Album -> {
                                val capability = provider as? AlbumCapability
                                    ?: throw IllegalStateException("${item.source.displayName} 当前不提供专辑详情")
                                capability.albumDetail(item.value, page = 1, pageSize = 150).tracks
                            }
                            is ProviderSearchDestination.Artist -> {
                                val capability = provider as? ArtistCapability
                                    ?: throw IllegalStateException("${item.source.displayName} 当前不提供歌手详情")
                                capability.artistDetail(item.value, page = 1, pageSize = 150).tracks
                            }
                        }
                        emptyList<SearchSong>() to tracks
                    }
                    is SearchDetailDestination.LocalPlaylist ->
                        destination.value.songs to emptyList<MusicTrack>()
                }
            }
            if (!isCurrent()) return@LaunchedEffect
            songs = neteaseSongs
            providerTracks = commonTracks
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (isCurrent()) error = failure.meloXUserMessage("内容加载失败")
        } finally {
            if (isCurrent()) loading = false
        }
    }

    Column(Modifier.fillMaxSize().padding(top = rememberMeloXStableStatusBarHeight()).padding(top = 16.dp)) {
        SearchDetailHeader(destination.title, onBack)
        LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = MeloXBottomContentClearance)) {
            item {
                Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    MeloXAsyncImage(
                        destination.artworkUrl,
                        null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(210.dp).clip(if (destination.kind == MeloXSearchKind.Artists) CircleShape else RoundedCornerShape(15.dp)),
                    )
                    Text(
                        destination.title,
                        modifier = Modifier.padding(top = 16.dp),
                        fontSize = 23.sp,
                        lineHeight = 28.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (destination.subtitle.isNotBlank()) {
                        Text(destination.subtitle, modifier = Modifier.padding(top = 5.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f))
                    }
                    val hasTracks = songs.isNotEmpty() || providerTracks.isNotEmpty()
                    if (hasTracks) {
                        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            SearchPlayButton(stringResource(R.string.search_shuffle)) {
                                if (providerTracks.isNotEmpty()) {
                                    val shuffled = providerTracks.shuffled()
                                    shuffled.firstOrNull()?.let { ProviderPlaybackCommands.playQueue(context, shuffled, it.id) }
                                } else {
                                    val shuffled = songs.shuffled()
                                    shuffled.firstOrNull()?.let { PlaybackCommands.playQueue(context, shuffled, it.id) }
                                }
                            }
                            SearchPlayButton(stringResource(R.string.action_play)) {
                                if (providerTracks.isNotEmpty()) {
                                    providerTracks.firstOrNull()?.let { ProviderPlaybackCommands.playQueue(context, providerTracks, it.id) }
                                } else {
                                    songs.firstOrNull()?.let { PlaybackCommands.playQueue(context, songs, it.id) }
                                }
                            }
                        }
                    }
                }
            }
            when {
                loading -> item { Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
                error != null -> item {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("加载失败", fontWeight = FontWeight.SemiBold)
                        Text(error.orEmpty(), color = MeloXDestructiveRed, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                        TextButton(onClick = { reloadTick += 1 }) { Text("重试") }
                    }
                }
                songs.isEmpty() && providerTracks.isEmpty() -> item {
                    SearchEmptyInline("这里暂时没有歌曲")
                }
                providerTracks.isNotEmpty() -> {
                    itemsIndexed(providerTracks, key = { index, track -> "detail:$index:${track.id.sourceId.value}:${track.id.value}" }) { _, track ->
                    SearchSwipeSongRow(
                        song = MeloXLegacyUiBridge.track(track),
                        onPlay = { ProviderPlaybackCommands.playQueue(context, providerTracks, track.id) },
                        onMore = { selectedActionSong = MeloXLegacyUiBridge.track(track) },
                        // Same Download-capability gate as the results
                        // list: no built-in bypass (Spotify), Qishui via
                        // its playback-resolution path only.
                        endAction = if (providers[track.id.sourceId]?.let { provider ->
                                (provider is com.lladlam.melox.core.music.provider.DownloadCapability &&
                                    provider.supports(com.lladlam.melox.core.music.provider.MusicCapability.Download)) ||
                                    (provider is com.lladlam.melox.core.music.provider.PlaybackCapability &&
                                        provider !is com.lladlam.melox.core.music.provider.DownloadCapability &&
                                        track.id.sourceId.builtIn == MusicSource.Qishui)
                            } == true) MeloXSwipeAction(stringResource(R.string.search_download_local), MeloXSymbol.Download, Color(0xFF0EA5E9)) {
                            MeloXProviderDownloadStore.get(context).start(track)
                        } else null,
                        sourceLabel = track.id.sourceId.displayName,
                    )
                    }
                    if (providerTracks.size >= 150) {
                        item {
                            Text(
                                "仅显示前 ${providerTracks.size} 首",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                        }
                    }
                }
                else -> itemsIndexed(songs, key = { index, song -> "detail-song-$index-${song.id}" }) { _, song ->
                    SearchSwipeSongRow(
                        song = song,
                        onPlay = { PlaybackCommands.playQueue(context, songs, song.id) },
                        onMore = { selectedActionSong = song },
                        endAction = MeloXSwipeAction(stringResource(R.string.artist_add_library), MeloXSymbol.Heart, MeloXBrandRed) {
                            likeSong(song)
                        },
                        sourceLabel = song.providerTrack?.id?.sourceId?.displayName
                            ?: localPlaylist?.label
                            ?: "网易云",
                    )
                }
            }
        }
    }
    selectedActionSong?.let { song ->
        MeloXSongActionsOverlay(
            song = song,
            queue = songs,
            visible = true,
            onDismiss = { selectedActionSong = null },
        )
    }
}

@Composable
private fun SearchDetailHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        MeloXGlassButton(
            onClick = onBack,
            modifier = Modifier.size(44.dp),
            shape = CircleShape,
            contentPadding = PaddingValues(11.dp),
        ) {
            MeloXSymbolIcon(MeloXSymbol.ChevronLeft, Modifier.fillMaxSize(), MaterialTheme.colorScheme.onSurface)
        }
        Spacer(Modifier.width(12.dp))
        Text(title, Modifier.weight(1f), style = MeloXTypography.title2, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SearchPlayButton(title: String, onClick: () -> Unit) {
    MeloXGlassButton(
        onClick = onClick,
        modifier = Modifier.height(44.dp).width(120.dp),
        style = MeloXGlassButtonStyle.BorderedProminent,
        shape = MeloXShapes.capsule,
        contentPadding = PaddingValues(horizontal = 16.dp),
    ) {
        Text(title, fontWeight = FontWeight.SemiBold, color = Color.White)
    }
}

@Composable
private fun SearchEmpty(message: String) {
    Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
        Text(message, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f))
    }
}

@Composable
private fun SearchEmptyInline(message: String) {
    Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
        Text(message, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f))
    }
}

private fun parseSongLink(value: String): Long? {
    val patterns = listOf(Regex("[?&]id=(\\d+)"), Regex("/song/(\\d+)"))
    return patterns.firstNotNullOfOrNull { it.find(value)?.groupValues?.getOrNull(1)?.toLongOrNull() }
}

/**
 * 搜索页顶部折叠头（大标题 + 两个会收缩的间距）。
 *
 * ⚠ 独立成组件的唯一原因：**折叠进度只能在它内部读**。它随滚动每帧变化，
 *   若在 `SearchScreen` 主体里读取（哪怕只是为了算 Spacer 高度），整页 ——
 *   包括下方那份结果列表 —— 都会每帧重组，滚动时就是稳定掉帧。
 *   这里订阅、这里重组，代价只有三个叶子节点 + 一次必要的重排。
 *
 * 复刻 [ExploreCollapsingHeader] 的完整逻辑：**布局高度**随折叠进度收缩
 * （而不是只做绘制期缩放），所以下方的搜索框、分类行、结果区会整体上移，
 * 正是「搜索框跟着一起上移」的来源。头部共收缩 74dp（36→4 + 62→30 + 16→6）。
 */
@Composable
private fun SearchCollapsingTitle(collapseProgress: () -> Float) {
    val progress = collapseProgress()
    Spacer(
        Modifier.height(
            lerp(SearchHeaderTopSpaceExpanded, SearchHeaderTopSpaceCollapsed, progress),
        ),
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(lerp(SearchTitleBlockExpanded, SearchTitleBlockCollapsed, progress))
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = stringResource(R.string.tab_search),
            fontSize = 34.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                // 关键①：不写 lineHeight。34sp 的自然行高已经大于 44sp 指定的额外 leading，
                //   那部分 leading 不计进 Text 的布局盒，墨迹会被整体往下推约一行高 ——
                //   标题就画到了块外、被块底切掉下半截（发现页能容忍是因为它的折叠块
                //   有 38dp，比 30dp 的墨迹高；这里不能这么写）。
                // 关键②：unbounded 让折叠后的 30dp 标题块**不能反向压缩** Text 自己的
                //   布局盒。Box 本身不裁剪，所以盒子溢出到块外是安全的；绘制又被
                //   graphicsLayer 等比缩到 24sp 等效，始终落在块内。
                .wrapContentSize(unbounded = true)
                .graphicsLayer {
                    // 34sp → 24sp 等效缩放，左侧锚定（transformOrigin x=0）不横向漂移。
                    val scale = 1f + (24f / 34f - 1f) * progress
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = TransformOrigin(0f, 0.5f)
                    alpha = 1f - 0.15f * progress
                },
        )
    }
    Spacer(
        Modifier.height(
            lerp(SearchTitleGapExpanded, SearchTitleGapCollapsed, progress),
        ),
    )
}
