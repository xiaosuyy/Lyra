/*
 * Sonify library navigation host (GPL-3.0), adapted for MeloX.
 *
 * This is the replacement for Sonify's NavHost + LibraryObject route table.
 * It keeps a small in-memory page stack so every Sonify library row opens a
 * Sonify page and Back returns to the Sonify hub, never to the MeloX segmented
 * library UI.
 *
 * Data sources are MeloX-only:
 *   NeteaseLibrarySnapshot / NeteaseLibraryClient / NeteaseCollectionDetailsClient
 *   NeteaseMusicOperationsClient
 *   MusicProvider, PlaylistCapability, AlbumCapability, ArtistCapability,
 *   PlaylistSyncCapability, MeloXUnifiedFavorites
 *   PlaybackCommands
 */
package com.lladlam.melox.ui.sonify.library

import com.lladlam.melox.ui.meloXUserMessage

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.download.MeloXDownloadStore
import com.lladlam.melox.core.library.NeteaseLibraryClient
import com.lladlam.melox.core.library.NeteaseLibrarySnapshot
import com.lladlam.melox.core.library.NeteasePlaylistSummary
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.TrackDedupe
import com.lladlam.melox.core.music.provider.AlbumCapability
import com.lladlam.melox.core.music.provider.ArtistCapability
import com.lladlam.melox.core.music.provider.MeloXLegacyUiBridge
import com.lladlam.melox.core.music.provider.CatalogSearchCapability
import com.lladlam.melox.core.music.provider.MeloXMusicProviders
import com.lladlam.melox.core.music.provider.MeloXUnifiedFavorites
import com.lladlam.melox.core.music.provider.LibraryCollectionCapability
import com.lladlam.melox.core.music.provider.PlaylistCapability
import com.lladlam.melox.core.music.provider.PlaylistSyncCapability
import com.lladlam.melox.core.music.provider.loadAllAlbumTracks
import com.lladlam.melox.core.music.provider.loadAllArtistTracks
import com.lladlam.melox.core.music.provider.loadAllMusicPages
import com.lladlam.melox.core.music.provider.loadAllPlaylistTracks
import com.lladlam.melox.core.network.NeteaseCollectionDetailsClient
import com.lladlam.melox.core.network.NeteaseMusicOperationsClient
import com.lladlam.melox.core.sync.webdav.WebDavCloudPlaylistsStore
import com.lladlam.melox.core.sync.webdav.WebDavLyraCodec
import com.lladlam.melox.core.provider.local.LocalMusicRepository
import com.lladlam.melox.core.provider.local.LocalProvider
import com.lladlam.melox.core.provider.local.LocalMediaScanner
import com.lladlam.melox.playback.MeloXRecentPlayStore
import com.lladlam.melox.playback.PlaybackCommands
import com.lladlam.melox.ui.animation.meloXPageEnter
import com.lladlam.melox.ui.animation.meloXPageExit
import com.lladlam.melox.ui.glass.LocalMeloXIconScale
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXGlassConfirmDialog
import com.lladlam.melox.ui.glass.MeloXGlassDialog
import com.lladlam.melox.ui.glass.MeloXGlassTextField
import com.lladlam.melox.ui.glass.MeloXToast
import com.lladlam.melox.ui.glass.MeloXSymbol
import com.lladlam.melox.ui.glass.MeloXTypography
import com.lladlam.melox.ui.glass.inheritAmbientFamily
import androidx.compose.ui.text.font.FontWeight
import com.lladlam.melox.ui.library.MeloXUnifiedAlbumDetailScreen
import com.lladlam.melox.ui.library.providerAccountKey
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.lladlam.melox.ui.library.MeloXUnifiedPlaylistDetailScreen
import com.lladlam.melox.ui.library.MeloXUnifiedSongListDetailScreen
import com.lladlam.melox.ui.player.MeloXSongActionsOverlay
import com.lladlam.melox.ui.sonify.SonifyLibraryEntry
import com.lladlam.melox.ui.sonify.SonifyLibraryPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SonifyLibraryHost(
    source: MusicSource,
    session: NeteaseSessionStore,
    snapshot: NeteaseLibrarySnapshot?,
    providerAlbums: List<MusicAlbumSummary>,
    providerArtists: List<MusicArtistSummary>,
    onlineAvailable: Boolean,
    loading: Boolean,
    errorMessage: String?,
    onRefresh: () -> Unit,
    onOpenSettings: (() -> Unit)? = null,
    /** Real login entry for the online section (NetEase login / services page). */
    onLogin: (() -> Unit)? = null,
    /**
     * Forced entry page (e.g. the Downloads tab passes "Downloads"). Must
     * win over remember-last-page/default-page: without this the Downloads
     * tab rendered the plain library hub, identical to the Library tab.
     */
    forcedPageName: String? = null,
    /** Mirrors classic: full player / modal owns Back while visible. */
    playlistBackEnabled: Boolean = true,
    onModalVisibilityChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val scope = rememberCoroutineScope()
    val detailsClient = remember(appContext) {
        NeteaseCollectionDetailsClient(cookieProvider = { NeteaseSessionStore.readCookie(appContext) })
    }
    val libraryClient = remember(appContext) {
        NeteaseLibraryClient(cookieProvider = { NeteaseSessionStore.readCookie(appContext) })
    }
    val provider = remember(source, appContext) {
        if (source == MusicSource.Netease) null else runCatching {
            MeloXMusicProviders.create(appContext).require(source)
        }.getOrNull()
    }
    val playlistCapability = provider as? PlaylistCapability
    val albumCapability = provider as? AlbumCapability
    val artistCapability = provider as? ArtistCapability
    val playlistSyncCapability = provider as? PlaylistSyncCapability
    val libraryCollectionCapability = provider as? LibraryCollectionCapability
    val operationsClient = remember(appContext) {
        NeteaseMusicOperationsClient(cookieProvider = { NeteaseSessionStore.readCookie(appContext) })
    }
    // 账号指纹：切账号后所有账号相关缓存（每日推荐/收藏专辑/关注艺人）失效，
    // 旧账号数据不能在新账号下展示或被操作。统一 ProviderAccountManager
    // accountId（非网易源切号同样失效）+ 回前台重读（换号在别的 Activity）。
    var resumeTick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        resumeTick++
        session.reloadFromStorage()
    }
    val accountKey = remember(source, resumeTick, session.cookie, session.profile?.userId) {
        providerAccountKey(appContext, source)
    }
    fun toast(message: String) {
        MeloXToast.show(context, message)
    }

    // 导航栈随音源重置：切服务后旧服务的深层页面不能残留（能力对象已换新服务，
    // 拿旧 id 查询必然报错/错位）。
    val stack = remember(source, accountKey, forcedPageName) {
        // Consume 设置「资料库默认页」 in Sonify too. Remember-last-page is
        // handled by the retained host stack while the process lives; the
        // default page is the cold-entry route. Podcasts/Cloud have no
        // Sonify route and fall back to the hub.
        fun routeFor(name: String): SonifyLibraryRoute? = when (name) {
            "Songs", "LocalSongs" -> SonifyLibraryRoute.LocalSongs
            "Playlists" -> SonifyLibraryRoute.Playlists
            "OnlinePlaylists" -> SonifyLibraryRoute.OnlinePlaylists
            "History", "RecentSongs" -> SonifyLibraryRoute.RecentSongs
            "Downloads", "DownloadProgress" -> SonifyLibraryRoute.DownloadProgress
            "Artists", "LibraryArtists" -> SonifyLibraryRoute.LibraryArtists
            "Albums", "CollectedAlbums" -> SonifyLibraryRoute.CollectedAlbums
            else -> null
        }
        // A forced entry (Downloads tab) wins over both; otherwise
        // remember-last-page wins over the default page (same interplay as
        // the classic appearance); default applies on first entry.
        val initial = routeFor(forcedPageName.orEmpty()) ?: if (
            com.lladlam.melox.ui.settings.MeloXSettingsRuntime.rememberLibraryPage
        ) {
            routeFor(
                com.lladlam.melox.ui.settings.MeloXSettingsPreferences
                    .string(appContext, "library_last_page_sonify", ""),
            ) ?: routeFor(
                com.lladlam.melox.ui.settings.MeloXSettingsRuntime.defaultLibraryPage,
            )
        } else {
            routeFor(
                com.lladlam.melox.ui.settings.MeloXSettingsRuntime.defaultLibraryPage,
            )
        }
        // Forced entry (Downloads tab / detail tool page) must not park the
        // library hub underneath: Back there should leave the tab/detail
        // page, not reveal a second library hub inside the Downloads tab.
        // Default/remembered entry keeps Hub underneath as its back target.
        if (forcedPageName != null && initial != null) {
            mutableStateListOf(initial)
        } else {
            mutableStateListOf<SonifyLibraryRoute>(
                SonifyLibraryRoute.Hub,
                *listOfNotNull(initial).toTypedArray(),
            )
        }
    }
    var navForward by remember(source, accountKey) { mutableStateOf(true) }
    var lastPushAtMs by remember(source, accountKey) { mutableStateOf(0L) }
    var lastPushKey by remember(source, accountKey) { mutableStateOf<String?>(null) }
    fun push(route: SonifyLibraryRoute) {
        val now = System.currentTimeMillis()
        val key = route.contentKey
        // 防抖：300ms 内重复 push 同一页（连点）只进一层；栈顶已是该页也不重复压。
        if (stack.lastOrNull()?.contentKey == key) return
        if (key == lastPushKey && now - lastPushAtMs < 300L) return
        lastPushAtMs = now
        lastPushKey = key
        navForward = true
        stack.add(route)
    }
    /** 按页面自身所属音源取 provider，而不是当前选中的服务。 */
    fun providerFor(sourceId: com.lladlam.melox.core.music.model.SourceId) =
        runCatching { MeloXMusicProviders.create(appContext)[sourceId] }.getOrNull()
    val backDispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current
        ?.onBackPressedDispatcher
    fun pop() {
        if (stack.size > 1) {
            navForward = false
            stack.removeAt(stack.lastIndex)
        } else {
            // Root of a forced entry: the on-screen back arrow must do what
            // system Back does (leave tab / close detail page), not no-op.
            backDispatcher?.onBackPressed()
        }
    }
    BackHandler(enabled = playlistBackEnabled && stack.size > 1) { pop() }

    var selectedSong by remember(source, accountKey) { mutableStateOf<SearchSong?>(null) }
    var selectedQueue by remember(source, accountKey) { mutableStateOf<List<SearchSong>>(emptyList()) }
    var openAddToPlaylistFlag by remember(source, accountKey) { mutableStateOf(false) }

    // 新建歌单命名 / 歌单重命名对话框状态。createOnline=false 建本地歌单，
    // true 建当前音源的在线歌单（网易云/Spotify/YouTube/Jellyfin 等）。
    var showCreatePlaylistDialog by remember(source, accountKey) { mutableStateOf(false) }
    var createOnlinePlaylist by remember(source, accountKey) { mutableStateOf(false) }
    var createPlaylistName by remember(source, accountKey) { mutableStateOf("") }
    var createPlaylistError by remember(source, accountKey) { mutableStateOf<String?>(null) }
    var createPlaylistBusy by remember(source, accountKey) { mutableStateOf(false) }
    var renamingTarget by remember(source, accountKey) { mutableStateOf<SonifyPlaylistTarget?>(null) }
    var renamePlaylistName by remember(source, accountKey) { mutableStateOf("") }
    var renamePlaylistError by remember(source, accountKey) { mutableStateOf<String?>(null) }
    var renamePlaylistBusy by remember(source, accountKey) { mutableStateOf(false) }
    var deletingTarget by remember(source, accountKey) { mutableStateOf<SonifyPlaylistTarget?>(null) }
    var deletePlaylistBusy by remember(source, accountKey) { mutableStateOf(false) }
    var deletePlaylistError by remember(source, accountKey) { mutableStateOf<String?>(null) }

    // 「导入本地歌曲」候选扫描与勾选导入。
    var showImportDialog by remember(source, accountKey) { mutableStateOf(false) }
    var importCandidates by remember(source, accountKey) { mutableStateOf<List<com.lladlam.melox.core.provider.local.LocalTrackRecord>>(emptyList()) }
    var importSelected by remember(source, accountKey) { mutableStateOf<Set<String>>(emptySet()) }
    var importLoading by remember(source, accountKey) { mutableStateOf(false) }

    var dailySongs by remember(source, accountKey) { mutableStateOf<List<SearchSong>>(emptyList()) }
    var dailyLoading by remember(source, accountKey) { mutableStateOf(false) }
    var dailyError by remember(source, accountKey) { mutableStateOf<String?>(null) }

    var neteaseAlbums by remember(source, accountKey) {
        mutableStateOf<List<com.lladlam.melox.core.network.MeloXAlbumSummary>?>(null)
    }
    var neteaseAlbumsLoading by remember(source, accountKey) { mutableStateOf(false) }
    var neteaseAlbumsError by remember(source, accountKey) { mutableStateOf<String?>(null) }

    var neteaseArtists by remember(source, accountKey) { mutableStateOf<List<MusicArtistSummary>?>(null) }
    var neteaseArtistsLoading by remember(source, accountKey) { mutableStateOf(false) }
    var neteaseArtistsError by remember(source, accountKey) { mutableStateOf<String?>(null) }

    // Report host-owned modals like classic does, so the shell can raise
    // the library above the dock/miniplayer while a sheet/dialog is open.
    // Detail screens report their own modals via the same callback.
    val hostModalVisible = selectedSong != null || showCreatePlaylistDialog ||
        renamingTarget != null || deletingTarget != null || showImportDialog
    DisposableEffect(hostModalVisible) {
        onModalVisibilityChanged(hostModalVisible)
        onDispose { if (hostModalVisible) onModalVisibilityChanged(false) }
    }

    val current = stack.last()
    LaunchedEffect(current) {
        val name = when (current) {
            SonifyLibraryRoute.LocalSongs -> "LocalSongs"
            SonifyLibraryRoute.Playlists -> "Playlists"
            SonifyLibraryRoute.OnlinePlaylists -> "OnlinePlaylists"
            SonifyLibraryRoute.RecentSongs -> "RecentSongs"
            SonifyLibraryRoute.DownloadProgress -> "DownloadProgress"
            SonifyLibraryRoute.LibraryArtists -> "LibraryArtists"
            SonifyLibraryRoute.CollectedAlbums -> "CollectedAlbums"
            else -> null
        }
        // A forced entry (Downloads tab) must not become the library's
        // remembered page, or the Library tab would reopen on Downloads.
        if (name != null && forcedPageName == null) {
            com.lladlam.melox.ui.settings.MeloXSettingsPreferences
                .setString(appContext, "library_last_page_sonify", name)
        }
    }
    LaunchedEffect(current) {
        when (current) {
            SonifyLibraryRoute.DailyRecommendations -> {
                if (dailySongs.isNotEmpty() || dailyLoading) return@LaunchedEffect
                dailyLoading = true
                runCatching { libraryClient.dailyRecommendedSongs() }
                    .onSuccess {
                        dailySongs = it
                        dailyError = null
                    }
                    .onFailure { dailyError = it.meloXUserMessage("每日推荐加载失败") }
                dailyLoading = false
            }

            SonifyLibraryRoute.CollectedAlbums -> {
                if (source != MusicSource.Netease || neteaseAlbums != null || neteaseAlbumsLoading) return@LaunchedEffect
                neteaseAlbumsLoading = true
                runCatching { detailsClient.savedAlbums(userId = session.profile?.userId ?: 0L) }
                    .onSuccess {
                        neteaseAlbums = it
                        neteaseAlbumsError = null
                    }
                    .onFailure { neteaseAlbumsError = it.meloXUserMessage("收藏专辑加载失败") }
                neteaseAlbumsLoading = false
            }

            SonifyLibraryRoute.OnlineArtists -> {
                if (source != MusicSource.Netease || !session.isLoggedIn || neteaseArtists != null || neteaseArtistsLoading) {
                    return@LaunchedEffect
                }
                neteaseArtistsLoading = true
                runCatching { detailsClient.followedArtists() }
                    .onSuccess {
                        neteaseArtists = it
                        neteaseArtistsError = null
                    }
                    .onFailure { neteaseArtistsError = it.meloXUserMessage("关注艺人加载失败") }
                neteaseArtistsLoading = false
            }

            else -> Unit
        }
    }

    val likedSongs = snapshot?.likedSongs.orEmpty()
    val downloadStore = remember(appContext) { MeloXDownloadStore.get(appContext) }
    val providerDownloadStore = remember(appContext) {
        com.lladlam.melox.core.download.MeloXProviderDownloadStore.get(appContext)
    }
    // 下载入口计数含 provider 任务与暂停任务，不能只有暂停/provider 时消失。
    val activeDownloadCount = downloadStore.activeDownloads.size +
        downloadStore.pausedDownloads.size +
        providerDownloadStore.activeDownloads.count { it.value } +
        providerDownloadStore.downloadErrors.size
    // 收藏曲库/摘要读 SharedPreferences JSON，数据多时是可感知的 IO：必须在后台
    // 线程读，组合期同步读会卡滑动与页面切换的首帧。
    var unifiedFavoriteTracks by remember { mutableStateOf<List<SearchSong>>(emptyList()) }
    var favoriteSummary by remember { mutableStateOf<com.lladlam.melox.core.music.model.MusicPlaylistSummary?>(null) }
    LaunchedEffect(MeloXUnifiedFavorites.revision) {
        val pair = withContext(Dispatchers.IO) {
            // 与经典外观一致：统一收藏关闭时「我喜欢」不展示其曲目。
            if (MeloXUnifiedFavorites.enabled(appContext)) {
                MeloXUnifiedFavorites.tracksNewestFirst(appContext)
                    .map(MeloXLegacyUiBridge::track) to
                    MeloXUnifiedFavorites.playlistSummary(appContext)
            } else {
                emptyList<SearchSong>() to null
            }
        }
        unifiedFavoriteTracks = pair.first
        favoriteSummary = pair.second
    }

    // 歌曲 = 设备里的本地音乐（LocalProvider 扫描结果），不是下载缓存。
    // 自建本地歌单也一并读取，供「歌单」行使用（与 Lyra 的本地歌单一致）。
    val localProvider = remember(appContext) { LocalProvider(appContext) }
    val localMusicRepository = remember(appContext) { LocalMusicRepository(appContext) }
    val localMediaScanner = remember(appContext) { LocalMediaScanner(appContext, localMusicRepository) }
    var localSongs by remember { mutableStateOf<List<SearchSong>?>(null) }
    var localPlaylistTargets by remember { mutableStateOf<List<SonifyPlaylistTarget>>(emptyList()) }
    var localSongsError by remember { mutableStateOf<String?>(null) }
    var localSongsRevision by remember { mutableIntStateOf(0) }

    // MediaStore 全量扫描需要音频读取权限：targetSdk 33+ 用 READ_MEDIA_AUDIO，
    // 旧系统用 READ_EXTERNAL_STORAGE。未授权时 MediaStore 只返回 App 自己贡献
    // 的条目——症状就是「只扫到刚下载的那一首」。
    val audioPermission = if (Build.VERSION.SDK_INT >= 33) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    fun hasAudioPermission(): Boolean = ContextCompat.checkSelfPermission(
        context, audioPermission,
    ) == PackageManager.PERMISSION_GRANTED
    fun startImportScan() {
        if (importLoading) return
        scope.launch {
            importLoading = true
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val candidates = localMediaScanner.scanCandidates()
                    val existing = localMusicRepository.tracks().map { it.fileKey }.toSet()
                    candidates to existing
                }
            }
            importLoading = false
            result.onSuccess { (candidates, existing) ->
                importCandidates = candidates
                // 默认只勾选「新增」的歌（本机还没进曲库的），已导入的默认不勾。
                importSelected = candidates.map { it.fileKey }.filter { it !in existing }.toSet()
                showImportDialog = true
            }.onFailure { failure ->
                localSongsError = failure.message
                    ?: localProvider.scanGuidance()?.message
                    ?: "扫描本地歌曲失败"
                toast(localSongsError.orEmpty())
            }
        }
    }
    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            startImportScan()
        } else {
            localSongsError = localProvider.scanGuidance()?.message
                ?: "需要音乐读取权限才能扫描本地歌曲，请在系统设置中允许"
        }
    }
    fun requestImportScan() {
        if (hasAudioPermission()) {
            startImportScan()
        } else {
            audioPermissionLauncher.launch(audioPermission)
        }
    }
    // 下载完成会把歌同步进本地曲库，版本号一变就重新读一次「歌曲」列表。
    val downloadLibraryRevision = com.lladlam.melox.core.download.MeloXDownloadLibraryExport.revision
    LaunchedEffect(localSongsRevision, downloadLibraryRevision) {
        localSongsError = null
        runCatching {
            withContext(Dispatchers.IO) {
                // 全量分页：只取第一页会让本地歌曲静默截断在 1000 首。
                val songs = loadAllMusicPages(key = { it.id }) { page ->
                    localProvider.aggregationTracks(page = page, pageSize = 1000)
                }.map(MeloXLegacyUiBridge::track)
                val playlists = localMusicRepository.playlists().map { playlist ->
                    val tracks = localProvider.resolvedPlaylistTracks(playlist)
                    val songs = tracks.map(MeloXLegacyUiBridge::track)
                    SonifyPlaylistTarget(
                        summary = NeteasePlaylistSummary(
                            id = localPlaylistLegacyId(playlist.id),
                            name = playlist.name,
                            coverUrl = songs.firstNotNullOfOrNull { song ->
                                song.artworkUrl?.takeIf(String::isNotBlank)
                            },
                            trackCount = songs.size,
                            creatorName = "本地",
                            isMeloXLocal = true,
                        ),
                        providedSongs = songs,
                        localPlaylistKey = playlist.id,
                        domainLabel = "本地",
                    )
                }
                Triple(songs, playlists, localProvider.scanGuidance())
            }
        }.onSuccess { (songs, playlists, guidance) ->
            localSongs = songs
            localPlaylistTargets = playlists
            // Permission-loss / failed-scan recovery guidance instead of a
            // silently empty local library.
            if (songs.isEmpty() && guidance != null) {
                localSongsError = guidance.message
            }
        }.onFailure {
            localSongs = emptyList()
            localPlaylistTargets = emptyList()
            localSongsError = it.message
                ?: localProvider.scanGuidance()?.message
                ?: "本地歌曲加载失败"
        }
    }

    // 最近播放 = 本机记录的所有渠道播放 + 网易云服务端最近播放（未在本机记录过的）。
    // 本机 store 读在后台线程（同上，主线程读会卡帧）。
    var localRecentSongs by remember(accountKey) { mutableStateOf<List<SearchSong>>(emptyList()) }
    // 服务端最近播放先转成 Entry 再走 mergedDisplayEntries：本地删除墓碑
    // 必须压住服务端副本，否则删掉的记录立刻从服务端列表重现。
    val serverRecentEntries = remember(snapshot, source, onlineAvailable, accountKey) {
        if (source == MusicSource.Netease && onlineAvailable) {
            snapshot?.recentSongs.orEmpty().mapIndexed { index, song ->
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
                    // 服务端列表无播放时间：用递减的伪时间保持其相对顺序，
                    // 且不晚于本机真实记录的合并裁决（墓碑比较仍生效）。
                    playedAtMs = 1L + (snapshot?.recentSongs.orEmpty().size - index),
                )
            }
        } else {
            emptyList()
        }
    }
    LaunchedEffect(MeloXRecentPlayStore.revision, serverRecentEntries, accountKey) {
        localRecentSongs = withContext(Dispatchers.IO) {
            MeloXRecentPlayStore.mergedDisplayEntries(appContext, serverRecentEntries)
                .mapNotNull { entry -> entry.toMusicTrack()?.let(MeloXLegacyUiBridge::track) }
        }
    }
    val recentSongs = localRecentSongs

    // 歌单 = 自建/收藏歌单（不含「我喜欢的音乐」与本地收藏）。
    val onlinePlaylistTargets = remember(snapshot, likedSongs, onlineAvailable) {
        if (!onlineAvailable) {
            emptyList()
        } else {
            buildSonifyPlaylistTargets(snapshot, likedSongs).filterNot { target ->
                target.isLikedSongs ||
                    target.summary.isMeloXLocal ||
                    target.summary.id == snapshot?.likedPlaylistId ||
                    target.summary.specialType == 5
            }
        }
    }
    // WebDAV 云端歌单镜像：同步落地的 Lyra 自建歌单，歌曲从 SyncSong JSON 重建。
    // store 读 + 逐首 decodeSong 是重 JSON 活，放后台线程。
    val cloudPlaylistRevision = com.lladlam.melox.core.sync.webdav.WebDavCloudPlaylistsStore.revision
    var cloudPlaylistTargets by remember { mutableStateOf<List<SonifyPlaylistTarget>>(emptyList()) }
    LaunchedEffect(cloudPlaylistRevision) {
        cloudPlaylistTargets = withContext(Dispatchers.IO) {
            com.lladlam.melox.core.sync.webdav.WebDavCloudPlaylistsStore.entries(appContext)
                .filterNot { playlist ->
                    playlist.id == com.lladlam.melox.core.sync.webdav.WebDavLyraCodec.FAVORITES_PLAYLIST_ID ||
                        playlist.id == com.lladlam.melox.core.sync.webdav.WebDavCloudPlaylistsStore.LOCAL_FILES_PLAYLIST_ID ||
                        playlist.isDeleted
                }
                .map { item ->
                    val songs = buildList {
                        for (index in 0 until item.songs.length()) {
                            item.songs.optJSONObject(index)?.let { json ->
                                com.lladlam.melox.core.sync.webdav.WebDavLyraCodec
                                    .decodeSong(json)
                                    ?.let(MeloXLegacyUiBridge::track)
                                    ?.let(::add)
                            }
                        }
                    }
                    SonifyPlaylistTarget(
                        summary = NeteasePlaylistSummary(
                            id = item.id,
                            name = item.name,
                            coverUrl = songs.firstNotNullOfOrNull { it.artworkUrl },
                            trackCount = songs.size,
                            creatorName = "云端",
                            isMeloXLocal = true,
                        ),
                        providedSongs = songs,
                        cloudPlaylistId = item.id,
                        domainLabel = "云端 · WebDAV",
                    )
                }
        }
    }
    // 歌单分层：「歌单」页 = 本地自建歌单 + **WebDAV 同步来的歌单**（用户自己的歌单，
    // 跨设备同步到本机，心智上就是"我的歌单"）；「在线歌单」页只放音源平台的在线歌单。
    val libraryPlaylistTargets = remember(localPlaylistTargets, cloudPlaylistTargets) {
        localPlaylistTargets + cloudPlaylistTargets
    }
    val cloudAndOnlinePlaylistTargets = remember(onlinePlaylistTargets) {
        onlinePlaylistTargets
    }
    // 艺人分两层，互不混入：
    //  - 本地区「艺人」= WebDAV 同步 / 手动关注的艺人，**跨音源混排**（同步库里
    //    网易云、QQ 等各渠道关注的艺人都列出来，不做当前音源过滤）。详情页按每条
    //    记录的来源标识去对应平台匹配真实档案，所以混排也不会打不开；
    //  - 在线区「在线艺人」= 当前音源平台账号里实际关注的艺人。
    // 之前把同步艺人合并进在线页，导致网易云在线艺人里出现 WebDAV 本地数据。
    val followedArtistsRevision = com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore.revision
    var syncedArtistTargets by remember { mutableStateOf<List<SonifyArtistTarget>>(emptyList()) }
    LaunchedEffect(followedArtistsRevision) {
        syncedArtistTargets = withContext(Dispatchers.IO) {
            com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore
                .entries(appContext)
                .map { artist ->
                    SonifyArtistTarget(
                        name = artist.name,
                        artworkUrl = artist.artworkUrl,
                        neteaseArtistId = artist.resourceId.toLongOrNull()
                            ?.takeIf { artist.sourceValue.equals("neteaseArtist", ignoreCase = true) },
                        syncSource = artist.sourceValue,
                        syncResourceId = artist.resourceId.takeIf(String::isNotBlank),
                    )
                }
        }
    }
    val localArtistTargets: List<SonifyArtistTarget> = remember(syncedArtistTargets) {
        // 同名不同人（不同平台 id）不能按名字吞掉；无 id 的手动条目才按名字去重。
        val seen = HashSet<String>()
        syncedArtistTargets.filter { target ->
            val identity = target.syncResourceId?.let { "${target.syncSource}:$it" }
                ?: target.neteaseArtistId?.let { "netease:$it" }
                ?: "name:${target.name.lowercase()}"
            seen.add(identity)
        }
    }
    val onlineArtistTargets: List<SonifyArtistTarget> = remember(source, providerArtists, neteaseArtists) {
        if (source == MusicSource.Netease) {
            neteaseArtists.orEmpty().map { artist ->
                SonifyArtistTarget(
                    name = artist.name,
                    artworkUrl = artist.artworkUrl,
                    neteaseArtistId = artist.id.value.toLongOrNull(),
                )
            }
        } else {
            providerArtists.map { it.asSonifyTarget() }
        }
    }
    val collectedAlbumCards: List<SonifyAlbumCard> = remember(source, providerAlbums, neteaseAlbums) {
        if (source == MusicSource.Netease) {
            neteaseAlbums.orEmpty().map { album ->
                SonifyAlbumCard(
                    title = album.name,
                    artistText = album.artistText,
                    artworkUrl = album.artworkUrl,
                    songCount = 0,
                    target = album.asSonifyTarget(),
                )
            }
        } else {
            providerAlbums.map { album ->
                SonifyAlbumCard(
                    title = album.title,
                    artistText = album.artists.joinToString(" / ") { it.name },
                    artworkUrl = album.artworkUrl,
                    songCount = album.trackCount?.toInt() ?: 0,
                    target = album.asSonifyTarget(),
                )
            }
        }
    }

    // —— 歌单管理按域分发：本地 / 云端(WebDAV) / provider 在线 / 网易云在线。
    // 任何一域都不许落到另一域的接口（尤其云端正 id 不能当网易云歌单 id）。
    // 能力门控前置：不支持在线新建/重命名的域在打开表单前就说明。
    // 网易云在线歌单无可用重命名接口 ⇒ 不给入口。
    fun onlineCreateUnsupportedReason(): String? = when {
        source == MusicSource.Netease ->
            if (session.isLoggedIn) null else "请先登录网易云再新建在线歌单"
        playlistSyncCapability != null -> null
        else -> "${source.displayName} 不支持新建在线歌单，可在「歌单」页新建本地歌单"
    }

    fun renameUnsupportedReason(target: SonifyPlaylistTarget): String? = when {
        target.cloudPlaylistId != null || target.localPlaylistKey != null -> null
        target.summary.providerPlaylist != null -> {
            val backing = target.summary.providerPlaylist
            if (providerFor(backing.id.sourceId) is PlaylistSyncCapability) {
                null
            } else {
                "${backing.id.sourceId.displayName} 不支持重命名歌单"
            }
        }
        target.isNeteaseOnlinePlaylist -> "网易云歌单暂不支持在 Lyra 内重命名"
        else -> "该歌单不支持重命名"
    }

    fun validatePlaylistName(name: String): String? = when {
        name.isBlank() -> "歌单名称不能为空"
        name.length > 40 -> "歌单名称不能超过 40 个字符（当前 ${name.length} 个）"
        else -> null
    }

    fun renamePlaylistTarget(target: SonifyPlaylistTarget, name: String, onDone: (String?) -> Unit) {
        scope.launch {
            val failure = runCatching {
                withContext(Dispatchers.IO) {
                    when {
                        target.cloudPlaylistId != null -> {
                            if (!WebDavCloudPlaylistsStore.rename(appContext, target.cloudPlaylistId, name)) {
                                error("云端歌单重命名失败")
                            }
                        }
                        target.localPlaylistKey != null -> localProvider.renamePlaylist(
                            com.lladlam.melox.core.music.model.MusicPlaylistSummary(
                                id = com.lladlam.melox.core.music.model.MusicResourceId(
                                    MusicSource.Local, target.localPlaylistKey,
                                ),
                                title = target.summary.name,
                                trackCount = target.summary.trackCount,
                            ),
                            name,
                        )
                        target.summary.providerPlaylist != null -> {
                            val backing = target.summary.providerPlaylist
                            val sync = providerFor(backing.id.sourceId) as? PlaylistSyncCapability
                                ?: error("${backing.id.sourceId.displayName} 不支持重命名歌单")
                            sync.renamePlaylist(backing, name)
                        }
                        target.isNeteaseOnlinePlaylist ->
                            error("网易云歌单暂不支持在 Lyra 内重命名")
                        else -> error("该歌单不支持重命名")
                    }
                }
            }.exceptionOrNull()
            if (failure == null) {
                localSongsRevision++
                onRefresh()
            }
            onDone(failure?.meloXUserMessage("重命名失败"))
        }
    }

    fun deletePlaylistTarget(target: SonifyPlaylistTarget, onDone: (String?) -> Unit) {
        scope.launch {
            val failure = runCatching {
                withContext(Dispatchers.IO) {
                    when {
                        target.cloudPlaylistId != null -> {
                            if (!WebDavCloudPlaylistsStore.delete(appContext, target.cloudPlaylistId)) {
                                error("云端歌单删除失败")
                            }
                        }
                        target.localPlaylistKey != null -> localProvider.deletePlaylist(
                            com.lladlam.melox.core.music.model.MusicPlaylistSummary(
                                id = com.lladlam.melox.core.music.model.MusicResourceId(
                                    MusicSource.Local, target.localPlaylistKey,
                                ),
                                title = target.summary.name,
                                trackCount = target.summary.trackCount,
                            ),
                        )
                        target.summary.providerPlaylist != null -> {
                            val backing = target.summary.providerPlaylist
                            val sync = providerFor(backing.id.sourceId) as? PlaylistSyncCapability
                                ?: error("${backing.id.sourceId.displayName} 不支持删除歌单")
                            if (!sync.canDeletePlaylists) {
                                error("${backing.id.sourceId.displayName} 不支持删除歌单")
                            }
                            sync.deletePlaylist(backing)
                        }
                        target.isNeteaseOnlinePlaylist -> {
                            val uid = session.profile?.userId
                            if (uid == null || target.summary.creatorUserId == null ||
                                target.summary.creatorUserId == uid
                            ) {
                                operationsClient.deletePlaylist(target.summary.id)
                            } else {
                                operationsClient.setPlaylistSubscribed(target.summary.id, false)
                            }
                        }
                        else -> error("该歌单不支持删除")
                    }
                }
            }.exceptionOrNull()
            if (failure == null) {
                localSongsRevision++
                onRefresh()
            }
            onDone(failure?.meloXUserMessage("删除失败"))
        }
    }

    fun createPlaylistTarget(name: String, online: Boolean, onDone: (String?) -> Unit) {
        scope.launch {
            val failure = runCatching {
                withContext(Dispatchers.IO) {
                    if (!online) {
                        localProvider.createPlaylist(name)
                    } else if (source == MusicSource.Netease) {
                        if (!session.isLoggedIn) error("请先登录网易云")
                        operationsClient.createPlaylist(name, privatePlaylist = false)
                    } else {
                        val sync = playlistSyncCapability
                            ?: error("${source.displayName} 不支持新建在线歌单")
                        sync.createPlaylist(name)
                    }
                }
            }.exceptionOrNull()
            if (failure == null) {
                localSongsRevision++
                onRefresh()
            }
            onDone(failure?.meloXUserMessage("新建歌单失败"))
        }
    }

    val pageBackground = MaterialTheme.colorScheme.background
    AnimatedContent(
        targetState = current,
        transitionSpec = {
            if (navForward) {
                (meloXPageEnter(veilColor = pageBackground) togetherWith
                    meloXPageExit(toRight = false)).using(null)
            } else {
                (meloXPageEnter(fromRight = false, veilColor = pageBackground) togetherWith
                    meloXPageExit(toRight = true)).using(null)
            }
        },
        contentKey = { route -> route.contentKey },
        label = "SonifyLibraryPage",
    ) { route ->
        CompositionLocalProvider(
            LocalMeloXIconScale provides if (route == SonifyLibraryRoute.Hub) 1f else 0.85f,
        ) {
            when (route) {
        SonifyLibraryRoute.Hub -> {
            // 本地区恒有五条（我喜欢 / 歌曲 / 艺人 / 歌单 / 最近播放），映射 Lyra
            // 曲库：我喜欢的音乐、本地歌曲、关注艺人、自建/收藏歌单（不含我喜欢的
            // 音乐）、覆盖所有渠道的最近播放。不登录也照常展示，点进去是空态。
            val favoriteTarget = SonifyPlaylistTarget(
                summary = NeteasePlaylistSummary(
                    id = MeloXUnifiedFavorites.LegacyPlaylistId,
                    name = "我喜欢",
                    coverUrl = favoriteSummary?.artworkUrl
                        ?: unifiedFavoriteTracks.firstNotNullOfOrNull { it.artworkUrl },
                    trackCount = unifiedFavoriteTracks.size,
                    creatorName = "本地",
                    providerPlaylist = favoriteSummary,
                    isMeloXLocal = true,
                ),
                providedSongs = unifiedFavoriteTracks,
                domainLabel = "本地",
            )
            val localEntries = buildList {
                add(
                    SonifyLibraryEntry(label = "我喜欢", icon = MeloXSymbol.Heart) {
                        push(SonifyLibraryRoute.Playlist(favoriteTarget))
                    },
                )
                add(
                    SonifyLibraryEntry("歌曲", icon = MeloXSymbol.MusicNote) {
                        push(SonifyLibraryRoute.LocalSongs)
                    },
                )
                add(
                    SonifyLibraryEntry("艺人", icon = MeloXSymbol.Person) {
                        push(SonifyLibraryRoute.LibraryArtists)
                    },
                )
                add(
                    SonifyLibraryEntry("歌单", icon = MeloXSymbol.List) {
                        push(SonifyLibraryRoute.Playlists)
                    },
                )
                add(
                    SonifyLibraryEntry("最近播放", icon = MeloXSymbol.Clock) {
                        push(SonifyLibraryRoute.RecentSongs)
                    },
                )
                val completedDownloadCount = downloadStore.downloads.size +
                    providerDownloadStore.downloads.size
                if (activeDownloadCount > 0 || completedDownloadCount > 0) add(
                    SonifyLibraryEntry(
                        label = "下载",
                        subtitle = if (activeDownloadCount > 0) {
                            "$activeDownloadCount 首下载任务"
                        } else {
                            "$completedDownloadCount 首已下载"
                        },
                        icon = MeloXSymbol.Download,
                    ) {
                        push(SonifyLibraryRoute.DownloadProgress)
                    },
                )
            }
            // 在线区依赖账号：未登录时展示登录引导（而不是整段消失让用户
            // 以为歌单丢了）；艺人/专辑入口按 LibraryCollectionCapability
            // 门控——QQ 有该能力就展示，无能力的源不给恒空入口。
            val onlineEntries = buildList {
                if (!onlineAvailable) {
                    if (source != MusicSource.Local) {
                        add(
                            SonifyLibraryEntry(
                                label = "在线音乐",
                                subtitle = "登录 ${source.displayName} 后显示在线歌单、艺人与专辑",
                                icon = MeloXSymbol.Person,
                            ) {
                                if (onLogin != null) onLogin()
                                else toast("请先在「音乐服务」中登录 ${source.displayName}")
                            },
                        )
                    }
                } else {
                    if (source == MusicSource.Netease) {
                        add(
                            SonifyLibraryEntry("每日推荐", icon = MeloXSymbol.Calendar) {
                                push(SonifyLibraryRoute.DailyRecommendations)
                            },
                        )
                    }
                    add(
                        SonifyLibraryEntry("在线歌单", icon = MeloXSymbol.List) {
                            push(SonifyLibraryRoute.OnlinePlaylists)
                        },
                    )
                    val hasCollections = source == MusicSource.Netease ||
                        libraryCollectionCapability != null
                    if (hasCollections) {
                        add(
                            SonifyLibraryEntry("在线艺人", icon = MeloXSymbol.Person) {
                                push(SonifyLibraryRoute.OnlineArtists)
                            },
                        )
                        add(
                            SonifyLibraryEntry("专辑", icon = MeloXSymbol.MusicNote) {
                                push(SonifyLibraryRoute.CollectedAlbums)
                            },
                        )
                    }
                }
            }
            SonifyLibraryPage(
                localEntries = localEntries,
                onlineEntries = onlineEntries,
                onOpenSettings = onOpenSettings ?: {},
            )
        }

        SonifyLibraryRoute.RecentSongs -> SonifyNormalMusicPage(
            title = "最近播放",
            songs = recentSongs,
            emptyText = "还没有播放记录",
            loading = loading && recentSongs.isEmpty(),
            error = errorMessage.takeIf { recentSongs.isEmpty() },
            onBack = { pop() },
            onPlay = { queue, index ->
                val song = queue.getOrNull(index) ?: return@SonifyNormalMusicPage
                PlaybackCommands.playQueue(context, queue.rotatedAt(index), song.id)
            },
            onMore = { song, queue ->
                selectedSong = song
                selectedQueue = queue
                openAddToPlaylistFlag = false
            },
            onAddToPlaylist = { song, queue ->
                selectedSong = song
                selectedQueue = queue
                openAddToPlaylistFlag = true
            },
            onRefresh = onRefresh,
            refreshing = loading,
            onRetry = onRefresh,
            preserveOrder = true,
        )

        SonifyLibraryRoute.DailyRecommendations -> SonifyNormalMusicPage(
            title = "每日推荐",
            songs = dailySongs,
            emptyText = "今日暂无推荐",
            loading = dailyLoading,
            error = dailyError,
            onBack = { pop() },
            onPlay = { queue, index ->
                val song = queue.getOrNull(index) ?: return@SonifyNormalMusicPage
                PlaybackCommands.playQueue(context, queue.rotatedAt(index), song.id)
            },
            onMore = { song, queue ->
                selectedSong = song
                selectedQueue = queue
                openAddToPlaylistFlag = false
            },
            onAddToPlaylist = { song, queue ->
                selectedSong = song
                selectedQueue = queue
                openAddToPlaylistFlag = true
            },
            onRefresh = {
                scope.launch {
                    dailyLoading = true
                    dailyError = null
                    runCatching { libraryClient.dailyRecommendedSongs() }
                        .onSuccess { dailySongs = it }
                        .onFailure { dailyError = it.meloXUserMessage("每日推荐加载失败") }
                    dailyLoading = false
                }
            },
            refreshing = dailyLoading,
            onRetry = {
                dailySongs = emptyList()
                dailyError = null
                scope.launch {
                    dailyLoading = true
                    runCatching { libraryClient.dailyRecommendedSongs() }
                        .onSuccess { dailySongs = it }
                        .onFailure { dailyError = it.meloXUserMessage("每日推荐加载失败") }
                    dailyLoading = false
                }
            },
        )

        SonifyLibraryRoute.LocalSongs -> SonifyNormalMusicPage(
            title = "歌曲",
            songs = localSongs.orEmpty(),
            emptyText = "还没有本地歌曲",
            loading = localSongs == null,
            error = localSongsError,
            onBack = { pop() },
            onPlay = { queue, index ->
                val song = queue.getOrNull(index) ?: return@SonifyNormalMusicPage
                PlaybackCommands.playQueue(context, queue.rotatedAt(index), song.id)
            },
            onMore = { song, queue ->
                selectedSong = song
                selectedQueue = queue
                openAddToPlaylistFlag = false
            },
            onAddToPlaylist = { song, queue ->
                selectedSong = song
                selectedQueue = queue
                openAddToPlaylistFlag = true
            },
            onDeleteSong = { song ->
                scope.launch {
                    val failure = runCatching {
                        withContext(Dispatchers.IO) {
                            val key = song.providerTrack?.id?.value
                                ?: error("这首歌没有本地曲目记录")
                            localMusicRepository.removeTrack(key)
                        }
                    }.exceptionOrNull()
                    if (failure != null) toast(failure.meloXUserMessage("删除失败"))
                    localSongsRevision++
                }
            },
            onRefresh = { localSongsRevision++ },
            refreshing = false,
            onRetry = { localSongsRevision++ },
            onScan = { requestImportScan() },
        )

        SonifyLibraryRoute.CollectedAlbums -> SonifyCollectedAlbumsPage(
            albums = collectedAlbumCards,
            onBack = { pop() },
            onOpenAlbum = { push(SonifyLibraryRoute.Album(it)) },
            onRefresh = {
                if (source == MusicSource.Netease) {
                    neteaseAlbums = null
                    neteaseAlbumsError = null
                    scope.launch {
                        neteaseAlbumsLoading = true
                        runCatching { detailsClient.savedAlbums(userId = session.profile?.userId ?: 0L) }
                            .onSuccess { neteaseAlbums = it }
                            .onFailure { neteaseAlbumsError = it.meloXUserMessage("收藏专辑加载失败") }
                        neteaseAlbumsLoading = false
                    }
                } else {
                    onRefresh()
                }
            },
            refreshing = if (source == MusicSource.Netease) neteaseAlbumsLoading else loading,
            loading = if (source == MusicSource.Netease) neteaseAlbumsLoading else loading && providerAlbums.isEmpty(),
            error = if (source == MusicSource.Netease) neteaseAlbumsError else errorMessage.takeIf { providerAlbums.isEmpty() },
        )

        is SonifyLibraryRoute.Album -> {
            val target = route.target
            var loadedProviderSongs by remember(target) {
                mutableStateOf<List<SearchSong>?>(target.localSongs.takeIf { it.isNotEmpty() })
            }
            var albumLoadError by remember(target) { mutableStateOf<String?>(null) }
            var albumReloadToken by remember(target) { mutableIntStateOf(0) }
            LaunchedEffect(target, albumReloadToken) {
                if (target.neteaseAlbumId == null && target.localSongs.isEmpty() && loadedProviderSongs == null) {
                    // 查专辑所属音源的 provider，不用当前选中服务的能力对象。
                    val ownCapability = target.providerAlbum?.let { album ->
                        providerFor(album.id.sourceId) as? AlbumCapability
                    } ?: albumCapability
                    loadSonifyAlbum(
                        target = target,
                        detailsClient = detailsClient,
                        albumCapability = ownCapability,
                    ).onSuccess { loadedProviderSongs = it.songs }
                        .onFailure { albumLoadError = it.meloXUserMessage("专辑加载失败") }
                }
            }
            when {
                albumLoadError != null && loadedProviderSongs == null -> SonifyNormalMusicPage(
                    title = target.title,
                    songs = emptyList(),
                    emptyText = "专辑暂无歌曲",
                    error = albumLoadError,
                    onBack = { pop() },
                    onPlay = { _, _ -> },
                    onMore = { _, _ -> },
                    onRetry = {
                        albumLoadError = null
                        albumReloadToken++
                    },
                )
                target.neteaseAlbumId != null -> MeloXUnifiedAlbumDetailScreen(
                    albumId = target.neteaseAlbumId,
                    onBack = { pop() },
                    onModalVisibilityChanged = onModalVisibilityChanged,
                )
                else -> {
                    val songs = loadedProviderSongs.orEmpty()
                    MeloXUnifiedSongListDetailScreen(
                        playlist = NeteasePlaylistSummary(
                            id = -target.title.hashCode().toLong().let { if (it == 0L) -1L else it },
                            name = target.title,
                            coverUrl = target.artworkUrl,
                            trackCount = songs.size,
                            creatorName = target.artistText,
                        ),
                        songs = songs,
                        onBack = { pop() },
                        source = target.providerAlbum?.id?.sourceId?.builtIn,
                        onModalVisibilityChanged = onModalVisibilityChanged,
                    )
                }
            }
        }

        SonifyLibraryRoute.LibraryArtists -> SonifyOnlineArtistsPage(
            artists = localArtistTargets,
            onBack = { pop() },
            onOpenArtist = { push(SonifyLibraryRoute.Artist(it)) },
            emptyText = "暂无艺人",
        )

        SonifyLibraryRoute.OnlineArtists -> SonifyOnlineArtistsPage(
            artists = onlineArtistTargets,
            onBack = { pop() },
            onOpenArtist = { push(SonifyLibraryRoute.Artist(it)) },
            onRefresh = {
                if (source == MusicSource.Netease) {
                    neteaseArtists = null
                    neteaseArtistsError = null
                    scope.launch {
                        neteaseArtistsLoading = true
                        runCatching { detailsClient.followedArtists() }
                            .onSuccess { neteaseArtists = it }
                            .onFailure { neteaseArtistsError = it.meloXUserMessage("关注艺人加载失败") }
                        neteaseArtistsLoading = false
                    }
                } else {
                    onRefresh()
                }
            },
            refreshing = if (source == MusicSource.Netease) neteaseArtistsLoading else loading,
            loading = if (source == MusicSource.Netease) neteaseArtistsLoading else loading && providerArtists.isEmpty(),
            error = if (source == MusicSource.Netease) neteaseArtistsError else errorMessage.takeIf { providerArtists.isEmpty() },
        )

        is SonifyLibraryRoute.Artist -> SonifyArtistPage(
            target = route.target,
            onBack = { pop() },
            onPlay = { queue, index ->
                val song = queue.getOrNull(index) ?: return@SonifyArtistPage
                PlaybackCommands.playQueue(context, queue.rotatedAt(index), song.id)
            },
            onMoreSong = { song, queue ->
                selectedSong = song
                selectedQueue = queue
            },
            onOpenAlbum = { album -> push(SonifyLibraryRoute.Album(album.asSonifyTarget())) },
            onOpenProviderAlbum = { album -> push(SonifyLibraryRoute.Album(album.asSonifyTarget())) },
            loadArtist = {
                loadSonifyArtist(
                    context = context,
                    target = route.target,
                    detailsClient = detailsClient,
                    artistCapability = route.target.providerArtist?.let { artist ->
                        providerFor(artist.id.sourceId) as? ArtistCapability
                    } ?: artistCapability,
                    // 关注联动按身份匹配：有平台 id 只认 id；无 id 的手动条目
                    // 才按名字（同名不同人不能互相冒充已关注）。
                    followedInSyncStore = com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore
                        .entries(appContext)
                        .any { entry ->
                            val target = route.target
                            when {
                                target.syncResourceId != null ->
                                    entry.resourceId == target.syncResourceId &&
                                        entry.sourceValue.equals(target.syncSource.orEmpty(), ignoreCase = true)
                                target.neteaseArtistId != null ->
                                    entry.resourceId == target.neteaseArtistId.toString() ||
                                        // 本页关注只写 manual 条目（store 无带 id 的 add）：
                                        // 不认 manual 同名条目，关注后重进永远显示未关注。
                                        (entry.resourceId.isBlank() &&
                                            entry.name.equals(target.name, ignoreCase = true))
                                target.providerArtist != null ->
                                    entry.resourceId == target.providerArtist.id.value ||
                                        (entry.resourceId.isBlank() &&
                                            entry.name.equals(target.name, ignoreCase = true))
                                else -> entry.resourceId.isBlank() &&
                                    entry.name.equals(target.name, ignoreCase = true)
                            }
                        },
                )
            },
            // 关注/取关只写本地关注列表（随 WebDAV 同步），不触碰任何在线平台的
            // 真实关注状态——这是明示的本地关注，操作后 toast 说明，不静默。
            // 取关只删身份匹配的那条，同名不同人不连带。
            setFollowed = { followed ->
                runCatching {
                    if (followed) {
                        com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore.add(appContext, route.target.name)
                        toast("已本地关注「${route.target.name}」（未同步到平台账号）")
                    } else {
                        val target = route.target
                        val entry = com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore
                            .entries(appContext)
                            .firstOrNull { candidate ->
                                when {
                                    target.syncResourceId != null ->
                                        candidate.resourceId == target.syncResourceId &&
                                            candidate.sourceValue.equals(target.syncSource.orEmpty(), ignoreCase = true)
                                    target.neteaseArtistId != null ->
                                        candidate.resourceId == target.neteaseArtistId.toString() ||
                                            (candidate.resourceId.isBlank() &&
                                                candidate.name.equals(target.name, ignoreCase = true))
                                    target.providerArtist != null ->
                                        candidate.resourceId == target.providerArtist.id.value ||
                                            (candidate.resourceId.isBlank() &&
                                                candidate.name.equals(target.name, ignoreCase = true))
                                    else -> candidate.resourceId.isBlank() &&
                                        candidate.name.equals(target.name, ignoreCase = true)
                                }
                            }
                        entry?.let { com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore.remove(appContext, it.key) }
                        toast("已取消本地关注「${route.target.name}」")
                    }
                }.map { }
            },
        )

        SonifyLibraryRoute.DownloadProgress -> SonifyDownloadProgressPage(
            downloads = downloadStore,
            onBack = { pop() },
        )

        SonifyLibraryRoute.OnlinePlaylists -> SonifyPlaylistsPage(
            playlists = cloudAndOnlinePlaylistTargets,
            onBack = { pop() },
            onOpenPlaylist = { target -> push(SonifyLibraryRoute.Playlist(target)) },
            onRefresh = onRefresh,
            refreshing = loading,
            loading = loading && cloudAndOnlinePlaylistTargets.isEmpty(),
            error = errorMessage.takeIf { cloudAndOnlinePlaylistTargets.isEmpty() && onlineAvailable },
            title = "在线歌单",
            emptyText = if (onlineAvailable) {
                "暂无在线歌单"
            } else {
                "登录 ${source.displayName} 后显示在线歌单"
            },
            onAddPlaylist = {
                val unsupported = onlineCreateUnsupportedReason()
                if (unsupported != null) {
                    toast(unsupported)
                } else {
                    createOnlinePlaylist = true
                    createPlaylistName = ""
                    createPlaylistError = null
                    showCreatePlaylistDialog = true
                }
            },
            onRenamePlaylist = { target ->
                val unsupported = renameUnsupportedReason(target)
                if (unsupported != null) {
                    toast(unsupported)
                } else {
                    renamingTarget = target
                    renamePlaylistName = target.summary.name
                    renamePlaylistError = null
                }
            },
            onDeletePlaylist = { target -> deletePlaylistError = null; deletingTarget = target },
        )

        SonifyLibraryRoute.Playlists -> SonifyPlaylistsPage(
            playlists = libraryPlaylistTargets,
            onBack = { pop() },
            onOpenPlaylist = { target -> push(SonifyLibraryRoute.Playlist(target)) },
            onRefresh = onRefresh,
            refreshing = loading,
            loading = loading && libraryPlaylistTargets.isEmpty(),
            error = errorMessage.takeIf { libraryPlaylistTargets.isEmpty() && onlineAvailable },
            onAddPlaylist = {
                createOnlinePlaylist = false
                createPlaylistName = ""
                createPlaylistError = null
                showCreatePlaylistDialog = true
            },
            onRenamePlaylist = { target ->
                val unsupported = renameUnsupportedReason(target)
                if (unsupported != null) {
                    toast(unsupported)
                } else {
                    renamingTarget = target
                    renamePlaylistName = target.summary.name
                    renamePlaylistError = null
                }
            },
            onDeletePlaylist = { target -> deletePlaylistError = null; deletingTarget = target },
        )

        is SonifyLibraryRoute.Playlist -> {
            val target = route.target
            val provided = target.providedSongs
            if (provided != null) {
                MeloXUnifiedSongListDetailScreen(
                    playlist = target.summary,
                    songs = provided,
                    onBack = { pop() },
                    // 域由 target 显式决定，不从第一首歌的来源推导。
                    source = target.summary.providerPlaylist?.id?.sourceId?.builtIn,
                    domainLabel = target.resolvedDomainLabel,
                    isNeteasePlaylist = target.isNeteaseOnlinePlaylist,
                    onModalVisibilityChanged = onModalVisibilityChanged,
                    onRemoveFromPlaylist = if (
                        target.localPlaylistKey != null || target.cloudPlaylistId != null
                    ) {
                        { song ->
                            scope.launch {
                                val failure = runCatching {
                                    withContext(Dispatchers.IO) {
                                        when {
                                            target.cloudPlaylistId != null -> {
                                                val stableKey = song.providerTrack?.let { track ->
                                                    WebDavLyraCodec.stableKeyOf(track)
                                                } ?: WebDavLyraCodec.stableKeyOf(
                                                    "netease", song.id.toString(),
                                                )
                                                if (!WebDavCloudPlaylistsStore.removeTrack(
                                                        appContext, target.cloudPlaylistId, stableKey,
                                                    )
                                                ) {
                                                    error("云端歌单移除歌曲失败")
                                                }
                                            }
                                            target.localPlaylistKey != null -> {
                                                val track = song.providerTrack
                                                    ?: error("这首歌没有本地曲目记录，无法移除")
                                                localProvider.removeTrackFromPlaylist(
                                                    track,
                                                    com.lladlam.melox.core.music.model.MusicPlaylistSummary(
                                                        id = com.lladlam.melox.core.music.model.MusicResourceId(
                                                            MusicSource.Local, target.localPlaylistKey,
                                                        ),
                                                        title = target.summary.name,
                                                        trackCount = target.summary.trackCount,
                                                    ),
                                                )
                                            }
                                            else -> error("该歌单不支持移除歌曲")
                                        }
                                    }
                                }.exceptionOrNull()
                                if (failure != null) {
                                    // 失败不做乐观移除：列表保持原样并明确报错。
                                    toast(failure.meloXUserMessage("移除失败"))
                                } else {
                                    val index = stack.indexOfLast {
                                        it is SonifyLibraryRoute.Playlist &&
                                            it.contentKey == route.contentKey
                                    }
                                    if (index >= 0) {
                                        val currentRoute = stack[index] as SonifyLibraryRoute.Playlist
                                        val current = currentRoute.target
                                        val before = current.providedSongs.orEmpty()
                                        // 本地/云端移除按歌曲身份删全部副本，计数按实际移除数扣。
                                        val remaining = before.filterNot { it.id == song.id }
                                        val removedCount = before.size - remaining.size
                                        stack[index] = currentRoute.copy(
                                            target = current.copy(
                                                summary = current.summary.copy(
                                                    trackCount = (current.summary.trackCount - removedCount)
                                                        .coerceAtLeast(0),
                                                    coverUrl = remaining.firstNotNullOfOrNull { item ->
                                                        item.artworkUrl?.takeIf(String::isNotBlank)
                                                    },
                                                ),
                                                providedSongs = remaining,
                                            ),
                                        )
                                    }
                                    localSongsRevision++
                                }
                            }
                        }
                    } else {
                        null
                    },
                )
            } else {
                MeloXUnifiedPlaylistDetailScreen(
                    playlist = target.summary,
                    onBack = { pop() },
                    onModalVisibilityChanged = onModalVisibilityChanged,
                    domainLabel = target.resolvedDomainLabel,
                    isNeteasePlaylist = target.isNeteaseOnlinePlaylist,
                )
            }
        }
                }
        }
    }

    selectedSong?.let { song ->
        MeloXSongActionsOverlay(
            song = song,
            queue = selectedQueue.ifEmpty { listOf(song) },
            visible = true,
            onDismiss = {
                selectedSong = null
                openAddToPlaylistFlag = false
            },
            openAddToPlaylist = openAddToPlaylistFlag,
        )
    }

    if (showCreatePlaylistDialog) {
        val existingNames = (libraryPlaylistTargets + onlinePlaylistTargets)
            .map { it.summary.name }
        val duplicateName = createPlaylistName.trim().isNotEmpty() &&
            existingNames.any { it.equals(createPlaylistName.trim(), ignoreCase = true) }
        MeloXGlassDialog(
            visible = true,
            onDismiss = { if (!createPlaylistBusy) showCreatePlaylistDialog = false },
        ) {
            Text(
                if (createOnlinePlaylist) "新建在线歌单" else "新建歌单",
                style = MeloXTypography.title2.inheritAmbientFamily(),
                fontWeight = FontWeight.Bold,
            )
            Text(
                if (createOnlinePlaylist) {
                    onlineCreateUnsupportedReason()
                        ?: "将在 ${source.displayName} 创建，不会改建本地歌单。"
                } else {
                    "本地歌单只保存在本机，不会同步到云端。"
                },
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                modifier = Modifier.padding(top = 6.dp),
            )
            MeloXGlassTextField(
                value = createPlaylistName,
                onValueChange = {
                    createPlaylistName = it
                    createPlaylistError = null
                },
                placeholder = { Text("歌单名称") },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
            if (duplicateName) {
                Text(
                    "已有同名歌单，创建后将出现两个同名歌单（靠域徽标区分）。",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            createPlaylistError?.let { message ->
                Text(
                    message,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MeloXGlassButton(
                    onClick = { showCreatePlaylistDialog = false },
                    modifier = Modifier.weight(1f),
                    enabled = !createPlaylistBusy,
                    contentPadding = PaddingValues(vertical = 11.dp),
                ) { Text("取消") }
                MeloXGlassButton(
                    onClick = {
                        val name = createPlaylistName.trim()
                        val invalid = validatePlaylistName(name)
                        if (invalid != null) {
                            createPlaylistError = invalid
                        } else if (!createPlaylistBusy) {
                            createPlaylistBusy = true
                            createPlaylistTarget(name, createOnlinePlaylist) { failure ->
                                createPlaylistBusy = false
                                if (failure == null) {
                                    showCreatePlaylistDialog = false
                                } else {
                                    createPlaylistError = failure
                                }
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !createPlaylistBusy,
                    style = MeloXGlassButtonStyle.BorderedProminent,
                    contentPadding = PaddingValues(vertical = 11.dp),
                ) { Text(if (createPlaylistBusy) "创建中…" else "创建") }
            }
        }
    }

    renamingTarget?.let { target ->
        MeloXGlassDialog(
            visible = true,
            onDismiss = { if (!renamePlaylistBusy) renamingTarget = null },
        ) {
            Text("重命名歌单", style = MeloXTypography.title2.inheritAmbientFamily(), fontWeight = FontWeight.Bold)
            Text(
                "${target.resolvedDomainLabel} · ${target.summary.name}",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                modifier = Modifier.padding(top = 6.dp),
            )
            MeloXGlassTextField(
                value = renamePlaylistName,
                onValueChange = {
                    renamePlaylistName = it
                    renamePlaylistError = null
                },
                placeholder = { Text("歌单名称") },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
            renamePlaylistError?.let { message ->
                Text(
                    message,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MeloXGlassButton(
                    onClick = { renamingTarget = null },
                    modifier = Modifier.weight(1f),
                    enabled = !renamePlaylistBusy,
                    contentPadding = PaddingValues(vertical = 11.dp),
                ) { Text("取消") }
                MeloXGlassButton(
                    onClick = {
                        val name = renamePlaylistName.trim()
                        val invalid = validatePlaylistName(name)
                        if (invalid != null) {
                            renamePlaylistError = invalid
                        } else if (!renamePlaylistBusy) {
                            renamePlaylistBusy = true
                            renamePlaylistTarget(target, name) { failure ->
                                renamePlaylistBusy = false
                                if (failure == null) {
                                    renamingTarget = null
                                } else {
                                    renamePlaylistError = failure
                                }
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !renamePlaylistBusy,
                    style = MeloXGlassButtonStyle.BorderedProminent,
                    contentPadding = PaddingValues(vertical = 11.dp),
                ) { Text(if (renamePlaylistBusy) "保存中…" else "确定") }
            }
        }
    }

    deletingTarget?.let { target ->
        MeloXGlassConfirmDialog(
            title = "删除歌单",
            body = "确定删除${target.resolvedDomainLabel}歌单「${target.summary.name}」吗？" +
                if (target.isNeteaseOnlinePlaylist &&
                    target.summary.creatorUserId != null &&
                    session.profile?.userId != null &&
                    target.summary.creatorUserId != session.profile?.userId
                ) {
                    "这将取消收藏该歌单。"
                } else {
                    "歌单内的歌曲记录将一并移除，此操作不可撤销。"
                },
            confirmLabel = "删除",
            destructive = true,
            busy = deletePlaylistBusy,
            busyLabel = "删除中…",
            // Parity with classic: failure stays inline in the dialog with
            // retry, never toast-and-close.
            error = deletePlaylistError,
            onConfirm = {
                if (!deletePlaylistBusy) {
                    deletePlaylistBusy = true
                    deletePlaylistError = null
                    deletePlaylistTarget(target) { failure ->
                        deletePlaylistBusy = false
                        if (failure == null) {
                            deletingTarget = null
                        } else {
                            deletePlaylistError = failure
                        }
                    }
                }
            },
            onDismiss = {
                if (!deletePlaylistBusy) {
                    deletingTarget = null
                    deletePlaylistError = null
                }
            },
        )
    }
    if (showImportDialog) {
        MeloXGlassDialog(
            visible = true,
            onDismiss = { if (!importLoading) showImportDialog = false },
            maxHeightFraction = .92f,
        ) {
            Text("导入本地歌曲", style = MeloXTypography.title2.inheritAmbientFamily(), fontWeight = FontWeight.Bold)
            Column(Modifier.fillMaxWidth().heightIn(max = 400.dp).padding(top = 8.dp)) {
                Text(
                    "扫描到 ${importCandidates.size} 首，已勾选 ${importSelected.size} 首",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                MeloXGlassButton(
                    onClick = {
                        importSelected = if (importSelected.size == importCandidates.size) {
                            emptySet()
                        } else {
                            importCandidates.map { it.fileKey }.toSet()
                        }
                    },
                    style = MeloXGlassButtonStyle.Plain,
                ) {
                    Text(
                        if (importCandidates.isNotEmpty() &&
                            importSelected.size == importCandidates.size
                        ) "取消全选" else "全选",
                        fontSize = 14.sp,
                    )
                }
                LazyColumn {
                    itemsIndexed(importCandidates, key = { index, track -> "import-$index-${track.fileKey}" }) { _, track ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = track.fileKey in importSelected,
                                onCheckedChange = { checked ->
                                    importSelected = if (checked) {
                                        importSelected + track.fileKey
                                    } else {
                                        importSelected - track.fileKey
                                    }
                                },
                            )
                            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                Text(
                                    track.title.ifBlank { track.displayName.substringBeforeLast('.') },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontSize = 15.sp,
                                )
                                Text(
                                    track.artist,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                )
                            }
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MeloXGlassButton(
                    onClick = { showImportDialog = false },
                    modifier = Modifier.weight(1f),
                    enabled = !importLoading,
                    contentPadding = PaddingValues(vertical = 11.dp),
                ) { Text("取消") }
                MeloXGlassButton(
                    onClick = {
                        if (!importLoading) {
                            val selectedTracks = importCandidates.filter { it.fileKey in importSelected }
                            importLoading = true
                            scope.launch {
                                // 全部 IO 在后台线程；完成消息只在真正导入结束后发。
                                val result = runCatching {
                                    withContext(Dispatchers.IO) {
                                        val before = localMusicRepository.tracks()
                                            .map { it.fileKey }.toSet()
                                        val added = selectedTracks.count { it.fileKey !in before }
                                        localMusicRepository.mergeTracks(selectedTracks)
                                        // scanCandidates 不提取封面：导入后同步提取内嵌封面，
                                        // 完成后再刷新列表，避免「导入了但没封面」。
                                        localMediaScanner.extractArtworkNow(selectedTracks)
                                        added
                                    }
                                }
                                importLoading = false
                                result.onSuccess { added ->
                                    showImportDialog = false
                                    localSongsRevision++
                                    toast("已导入 ${selectedTracks.size} 首，新增 $added 首")
                                }.onFailure { failure ->
                                    toast(failure.meloXUserMessage("导入本地歌曲失败"))
                                }
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !importLoading && importSelected.isNotEmpty(),
                    style = MeloXGlassButtonStyle.BorderedProminent,
                    contentPadding = PaddingValues(vertical = 11.dp),
                ) { Text(if (importLoading) "导入中…" else "导入") }
            }
        }
    }
}

/**
 * 队列从被点中的那一首开始：playQueue 按 id 定位，重复歌会定位到第一份；
 * 旋转队列后被点中的副本成为队首，后续顺序不变，前面的歌排到队尾，
 * 完整队列不丢失。
 */
internal fun List<SearchSong>.rotatedAt(index: Int): List<SearchSong> =
    if (index <= 0 || index >= size) this else drop(index) + take(index)

/** Stable negative legacy id for a local (not provider-backed) playlist. */
private fun localPlaylistLegacyId(value: String): Long {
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

/** Cross-channel identity used to merge local history with NetEase recents. */
private fun List<SearchSong>.dedupeRecentSongs(): List<SearchSong> {
    if (size <= 1) return this
    val best = LinkedHashMap<String, SearchSong>()
    forEach { song ->
        val key = TrackDedupe.songKey(song.name, song.artists, song.durationMs.takeIf { it > 0L })
        val current = best[key]
        if (current == null) {
            best[key] = song
            return@forEach
        }
        if (song.recentQualityScore() > current.recentQualityScore()) best[key] = song
    }
    return best.values.toList()
}

private fun SearchSong.recentQualityScore(): Long {
    val bitrate = bestBitrate?.toLong() ?: 0L
    val tier = bestQuality ?: return if (bitrate > 0L) bitrate else -1L
    return (tier.ordinal + 1) * 1_000_000L + bitrate
}

private fun SearchSong.recentPlayKey(): String =
    providerTrack?.let { "${it.id.sourceId.value}:${it.id.value}" } ?: "netease:$id"

private fun buildSonifyPlaylistTargets(
    snapshot: NeteaseLibrarySnapshot?,
    likedSongs: List<SearchSong>,
): List<SonifyPlaylistTarget> {
    if (snapshot == null) return emptyList()
    val existingLiked = snapshot.playlists.firstOrNull { it.id == snapshot.likedPlaylistId }
        ?: snapshot.playlists.firstOrNull { it.specialType == 5 }
    val syntheticLiked = if (
        existingLiked == null &&
        (likedSongs.isNotEmpty() || snapshot.likedPlaylistId != null)
    ) {
        NeteasePlaylistSummary(
            id = snapshot.likedPlaylistId ?: -1L,
            name = "我喜欢的音乐",
            coverUrl = likedSongs.firstNotNullOfOrNull { it.artworkUrl },
            trackCount = likedSongs.size,
            specialType = 5,
            creatorName = "网易云音乐",
        )
    } else {
        null
    }
    val likedSummary = existingLiked ?: syntheticLiked
    val likedTarget = likedSummary?.let { summary ->
        SonifyPlaylistTarget(
            summary = summary.copy(
                trackCount = summary.trackCount.takeIf { it > 0 } ?: likedSongs.size,
            ),
            providedSongs = likedSongs,
            isLikedSongs = true,
        )
    }
    val rest = snapshot.playlists
        .filterNot { likedSummary != null && it.id == likedSummary.id }
        .map { SonifyPlaylistTarget(summary = it) }
    return listOfNotNull(likedTarget) + rest
}

private suspend fun loadSonifyAlbum(
    target: SonifyAlbumTarget,
    detailsClient: NeteaseCollectionDetailsClient,
    albumCapability: AlbumCapability?,
): Result<SonifyAlbumData> = runCatching {
    val neteaseId = target.neteaseAlbumId
    when {
        neteaseId != null -> {
            val detail = detailsClient.albumDetail(neteaseId)
            SonifyAlbumData(
                title = detail.album.name,
                artistText = detail.album.artistText,
                artworkUrl = detail.album.artworkUrl ?: target.artworkUrl,
                description = detail.description,
                songs = detail.songs,
                subscribed = detail.subscribed,
            )
        }

        target.providerAlbum != null -> {
            val capability = albumCapability ?: error("这个音源没有专辑详情能力")
            val detail = capability.loadAllAlbumTracks(target.providerAlbum)
            SonifyAlbumData(
                title = detail.summary.title,
                artistText = detail.summary.artists.joinToString(" / ") { it.name },
                artworkUrl = detail.summary.artworkUrl,
                description = null,
                songs = detail.tracks.map(MeloXLegacyUiBridge::track),
            )
        }

        target.localSongs.isNotEmpty() -> SonifyAlbumData(
            title = target.title,
            artistText = target.artistText,
            artworkUrl = target.artworkUrl,
            description = null,
            songs = target.localSongs,
        )

        else -> error("专辑不可用")
    }
}

private suspend fun loadSonifyPlaylist(
    target: SonifyPlaylistTarget,
    libraryClient: NeteaseLibraryClient,
    playlistCapability: PlaylistCapability?,
    likedSongs: List<SearchSong>,
    context: android.content.Context,
): Result<SonifyPlaylistData> = runCatching {
    if (target.isLikedSongs) {
        return@runCatching SonifyPlaylistData(
            name = target.summary.name,
            artworkUrl =
                target.summary.coverUrl ?: (target.providedSongs ?: likedSongs).firstNotNullOfOrNull { it.artworkUrl },
            description = target.summary.description,
            songs = target.providedSongs ?: likedSongs,
            creatorName = target.summary.creatorName,
        )
    }
    if (target.providedSongs != null) {
        // 本地/云端/我喜欢都由宿主提供歌曲；不能把所有 isMeloXLocal
        // 都当成统一收藏（云端/本地歌单会串成我喜欢）。
        return@runCatching SonifyPlaylistData(
            name = target.summary.name,
            artworkUrl = target.summary.coverUrl,
            description = target.summary.description,
            songs = target.providedSongs,
            creatorName = target.summary.creatorName,
        )
    }
    if (target.summary.isMeloXLocal) {
        return@runCatching SonifyPlaylistData(
            name = target.summary.name,
            artworkUrl = target.summary.coverUrl,
            description = target.summary.description,
            songs = MeloXUnifiedFavorites.tracksNewestFirst(context).map(MeloXLegacyUiBridge::track),
            creatorName = target.summary.creatorName,
        )
    }
    val providerPlaylist = target.summary.providerPlaylist
    if (providerPlaylist != null) {
        val capability = playlistCapability ?: error("这个音源没有歌单详情能力")
        val detail = capability.loadAllPlaylistTracks(providerPlaylist)
        return@runCatching SonifyPlaylistData(
            name = detail.summary.title,
            artworkUrl = detail.summary.artworkUrl ?: target.summary.coverUrl,
            description = detail.summary.description ?: target.summary.description,
            songs = detail.tracks.map(MeloXLegacyUiBridge::track),
            creatorName = detail.summary.creatorName,
        )
    }
    if (target.summary.id <= 0L) error("歌单不可用")
    val detail = libraryClient.playlistDetail(target.summary.id)
    SonifyPlaylistData(
        name = detail.summary.name,
        artworkUrl = detail.summary.coverUrl,
        description = detail.summary.description,
        songs = detail.songs,
        creatorName = detail.summary.creatorName,
        subscribed = detail.summary.subscribed,
    )
}

