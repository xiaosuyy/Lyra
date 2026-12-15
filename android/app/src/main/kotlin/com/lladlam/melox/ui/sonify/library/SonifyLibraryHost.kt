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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.lladlam.melox.core.music.provider.PlaylistCapability
import com.lladlam.melox.core.music.provider.loadAllAlbumTracks
import com.lladlam.melox.core.music.provider.loadAllArtistTracks
import com.lladlam.melox.core.music.provider.loadAllPlaylistTracks
import com.lladlam.melox.core.network.NeteaseCollectionDetailsClient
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
import com.lladlam.melox.ui.glass.MeloXGlassDialog
import com.lladlam.melox.ui.glass.MeloXSymbol
import com.lladlam.melox.ui.glass.MeloXTypography
import com.lladlam.melox.ui.glass.inheritAmbientFamily
import androidx.compose.ui.text.font.FontWeight
import com.lladlam.melox.ui.library.MeloXUnifiedAlbumDetailScreen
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

    val stack = remember { mutableStateListOf<SonifyLibraryRoute>(SonifyLibraryRoute.Hub) }
    var navForward by remember { mutableStateOf(true) }
    fun push(route: SonifyLibraryRoute) {
        navForward = true
        stack.add(route)
    }
    fun pop() {
        if (stack.size > 1) {
            navForward = false
            stack.removeAt(stack.lastIndex)
        }
    }
    BackHandler(enabled = stack.size > 1) { pop() }

    var selectedSong by remember { mutableStateOf<SearchSong?>(null) }
    var selectedQueue by remember { mutableStateOf<List<SearchSong>>(emptyList()) }
    var openAddToPlaylistFlag by remember { mutableStateOf(false) }

    // 新建歌单命名 / 本地歌单重命名对话框状态。
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var createPlaylistName by remember { mutableStateOf("") }
    var renamingTarget by remember { mutableStateOf<SonifyPlaylistTarget?>(null) }
    var renamePlaylistName by remember { mutableStateOf("") }

    // 「导入本地歌曲」候选扫描与勾选导入。
    var showImportDialog by remember { mutableStateOf(false) }
    var importCandidates by remember { mutableStateOf<List<com.lladlam.melox.core.provider.local.LocalTrackRecord>>(emptyList()) }
    var importSelected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var importLoading by remember { mutableStateOf(false) }

    var dailySongs by remember { mutableStateOf<List<SearchSong>>(emptyList()) }
    var dailyLoading by remember { mutableStateOf(false) }
    var dailyError by remember { mutableStateOf<String?>(null) }

    var neteaseAlbums by remember { mutableStateOf<List<com.lladlam.melox.core.network.MeloXAlbumSummary>?>(null) }
    var neteaseAlbumsLoading by remember { mutableStateOf(false) }
    var neteaseAlbumsError by remember { mutableStateOf<String?>(null) }

    var neteaseArtists by remember { mutableStateOf<List<MusicArtistSummary>?>(null) }
    var neteaseArtistsLoading by remember { mutableStateOf(false) }
    var neteaseArtistsError by remember { mutableStateOf<String?>(null) }

    val current = stack.last()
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
                    .onFailure { dailyError = it.message ?: "每日推荐加载失败" }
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
                    .onFailure { neteaseAlbumsError = it.message ?: "收藏专辑加载失败" }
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
                    .onFailure { neteaseArtistsError = it.message ?: "关注艺人加载失败" }
                neteaseArtistsLoading = false
            }

            else -> Unit
        }
    }

    val likedSongs = snapshot?.likedSongs.orEmpty()
    val downloadStore = remember(appContext) { MeloXDownloadStore.get(appContext) }
    val activeDownloadCount = downloadStore.activeDownloads.size + downloadStore.pausedDownloads.size
    // 收藏曲库/摘要读 SharedPreferences JSON，数据多时是可感知的 IO：必须在后台
    // 线程读，组合期同步读会卡滑动与页面切换的首帧。
    var unifiedFavoriteTracks by remember { mutableStateOf<List<SearchSong>>(emptyList()) }
    var favoriteSummary by remember { mutableStateOf<com.lladlam.melox.core.music.model.MusicPlaylistSummary?>(null) }
    LaunchedEffect(MeloXUnifiedFavorites.revision) {
        val pair = withContext(Dispatchers.IO) {
            MeloXUnifiedFavorites.tracksNewestFirst(appContext).map(MeloXLegacyUiBridge::track) to
                MeloXUnifiedFavorites.playlistSummary(appContext)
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
        scope.launch {
            importLoading = true
            val candidates = runCatching {
                withContext(Dispatchers.IO) { localMediaScanner.scanCandidates() }
            }.getOrNull().orEmpty()
            val existing = withContext(Dispatchers.IO) {
                localMusicRepository.tracks().map { it.fileKey }.toSet()
            }
            importCandidates = candidates
            // 默认只勾选「新增」的歌（本机还没进曲库的），已导入的默认不勾。
            importSelected = candidates.map { it.fileKey }.filter { it !in existing }.toSet()
            importLoading = false
            showImportDialog = true
        }
    }
    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            startImportScan()
        } else {
            localSongsError = "需要音乐读取权限才能扫描本地歌曲，请在系统设置中允许"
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
                val songs = localProvider.aggregationTracks(page = 1, pageSize = 1000)
                    .items
                    .map(MeloXLegacyUiBridge::track)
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
                    )
                }
                songs to playlists
            }
        }.onSuccess { (songs, playlists) ->
            localSongs = songs
            localPlaylistTargets = playlists
        }.onFailure {
            localSongs = emptyList()
            localPlaylistTargets = emptyList()
            localSongsError = it.message ?: "本地歌曲加载失败"
        }
    }

    // 最近播放 = 本机记录的所有渠道播放 + 网易云服务端最近播放（未在本机记录过的）。
    // 本机 store 读在后台线程（同上，主线程读会卡帧）。
    var localRecentSongs by remember { mutableStateOf<List<SearchSong>>(emptyList()) }
    LaunchedEffect(MeloXRecentPlayStore.revision) {
        localRecentSongs = withContext(Dispatchers.IO) {
            MeloXRecentPlayStore.dedupedEntries(appContext)
                .mapNotNull { entry -> entry.toMusicTrack()?.let(MeloXLegacyUiBridge::track) }
        }
    }
    val recentSongs = remember(localRecentSongs, snapshot, source, onlineAvailable) {
        val serverRecents = if (source == MusicSource.Netease && onlineAvailable) {
            snapshot?.recentSongs.orEmpty()
        } else {
            emptyList()
        }
        val seen = localRecentSongs.mapTo(mutableSetOf()) { it.recentPlayKey() }
        // 同步回来的记录 mediaId 可能和本机不同（数字 id vs melox: 前缀），
        // 仅按 mediaId 去重会出现「同一首歌两遍」；这里再按歌曲身份合并一次。
        (localRecentSongs + serverRecents.filter { seen.add(it.recentPlayKey()) }).dedupeRecentSongs()
    }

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
                    )
                }
        }
    }
    val localArtistTargets: List<SonifyArtistTarget> = remember(syncedArtistTargets) {
        val seen = HashSet<String>()
        syncedArtistTargets.filter { seen.add(it.name.lowercase()) }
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
                if (activeDownloadCount > 0) add(
                    SonifyLibraryEntry(
                        label = "下载",
                        subtitle = "$activeDownloadCount 首正在下载",
                        icon = MeloXSymbol.Download,
                    ) {
                        push(SonifyLibraryRoute.DownloadProgress)
                    },
                )
            }
            // 在线区依赖账号：未登录时整段不展示，本地区不受影响。
            val onlineEntries = buildList {
                if (onlineAvailable) {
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
                    // QQ 音乐的关注艺人接口只回名字不回头像，收藏专辑也常为空，
                    // 展示出来体验不好，先隐藏这两项（艺人/专辑数据仍同步保留）。
                    if (source != MusicSource.QQMusic) {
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
                PlaybackCommands.playQueue(context, queue, song.id)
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
                PlaybackCommands.playQueue(context, queue, song.id)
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
                        .onFailure { dailyError = it.message ?: "每日推荐加载失败" }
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
                        .onFailure { dailyError = it.message ?: "每日推荐加载失败" }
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
                PlaybackCommands.playQueue(context, queue, song.id)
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
                    withContext(Dispatchers.IO) {
                        song.providerTrack?.id?.value?.let(localMusicRepository::removeTrack)
                    }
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
                            .onFailure { neteaseAlbumsError = it.message ?: "收藏专辑加载失败" }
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
            LaunchedEffect(target) {
                if (target.neteaseAlbumId == null && target.localSongs.isEmpty() && loadedProviderSongs == null) {
                    loadSonifyAlbum(
                        target = target,
                        detailsClient = detailsClient,
                        albumCapability = albumCapability,
                    ).onSuccess { loadedProviderSongs = it.songs }
                }
            }
            when {
                target.neteaseAlbumId != null -> MeloXUnifiedAlbumDetailScreen(
                    albumId = target.neteaseAlbumId,
                    onBack = { pop() },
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
                            .onFailure { neteaseArtistsError = it.message ?: "关注艺人加载失败" }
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
                PlaybackCommands.playQueue(context, queue, song.id)
            },
            onMoreSong = { song, queue ->
                selectedSong = song
                selectedQueue = queue
            },
            onOpenAlbum = { album -> push(SonifyLibraryRoute.Album(album.asSonifyTarget())) },
            loadArtist = {
                loadSonifyArtist(
                    context = context,
                    target = route.target,
                    detailsClient = detailsClient,
                    artistCapability = artistCapability,
                    // 跨平台关注联动：同步/手动关注库里已有同名艺人即显示已关注。
                    followedInSyncStore = com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore
                        .entries(appContext)
                        .any { it.name.equals(route.target.name, ignoreCase = true) },
                )
            },
            // 关注/取关只写本地关注列表（随 WebDAV 同步），不触碰任何在线平台的
            // 真实关注状态；同一位歌手在哪个平台点效果一致，避免跨平台重复。
            setFollowed = { followed ->
                runCatching {
                    if (followed) {
                        com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore.add(appContext, route.target.name)
                    } else {
                        val entry = com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore
                            .entries(appContext)
                            .firstOrNull { it.name.equals(route.target.name, ignoreCase = true) }
                        entry?.let { com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore.remove(appContext, it.key) }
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
                createPlaylistName = ""
                showCreatePlaylistDialog = true
            },
            onRenamePlaylist = { target ->
                renamingTarget = target
                renamePlaylistName = target.summary.name
            },
            onDeletePlaylist = { target ->
                val key = target.localPlaylistKey ?: return@SonifyPlaylistsPage
                scope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            localProvider.deletePlaylist(
                                com.lladlam.melox.core.music.model.MusicPlaylistSummary(
                                    id = com.lladlam.melox.core.music.model.MusicResourceId(MusicSource.Local, key),
                                    title = target.summary.name,
                                    trackCount = target.summary.trackCount,
                                ),
                            )
                        }
                    }
                    localSongsRevision++
                }
            },
        )

        is SonifyLibraryRoute.Playlist -> {
            val provided = route.target.providedSongs
            val localPlaylistKey = route.target.localPlaylistKey
            if (provided != null) {
                MeloXUnifiedSongListDetailScreen(
                    playlist = route.target.summary,
                    songs = provided,
                    onBack = { pop() },
                    source = if (route.target.summary.isMeloXLocal) null else MusicSource.Local,
                    onRemoveFromPlaylist = localPlaylistKey?.let { key ->
                        { song ->
                            song.providerTrack?.let { track ->
                                scope.launch {
                                    runCatching {
                                        withContext(Dispatchers.IO) {
                                            localProvider.removeTrackFromPlaylist(
                                                track,
                                                com.lladlam.melox.core.music.model.MusicPlaylistSummary(
                                                    id = com.lladlam.melox.core.music.model.MusicResourceId(MusicSource.Local, key),
                                                    title = route.target.summary.name,
                                                    trackCount = route.target.summary.trackCount,
                                                ),
                                            )
                                        }
                                    }
                                    val index = stack.indexOfLast {
                                        it is SonifyLibraryRoute.Playlist && it.target.localPlaylistKey == key
                                    }
                                    if (index >= 0) {
                                        val currentRoute = stack[index] as SonifyLibraryRoute.Playlist
                                        val target = currentRoute.target
                                        val remaining = target.providedSongs?.filterNot { it.id == song.id }
                                        stack[index] = currentRoute.copy(
                                            target = target.copy(
                                                summary = target.summary.copy(
                                                    trackCount = (target.summary.trackCount - 1).coerceAtLeast(0),
                                                    coverUrl = remaining?.firstNotNullOfOrNull { item ->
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
                    },
                )
            } else {
                MeloXUnifiedPlaylistDetailScreen(
                    playlist = route.target.summary,
                    onBack = { pop() },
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
        MeloXGlassDialog(visible = true, onDismiss = { showCreatePlaylistDialog = false }) {
            Text("新建歌单", style = MeloXTypography.title2.inheritAmbientFamily(), fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = createPlaylistName,
                onValueChange = { createPlaylistName = it.take(40) },
                singleLine = true,
                label = { Text("歌单名称") },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
            Row(
                Modifier.fillMaxWidth().padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MeloXGlassButton(
                    onClick = { showCreatePlaylistDialog = false },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 11.dp),
                ) { Text("取消") }
                MeloXGlassButton(
                    onClick = {
                        val name = createPlaylistName.trim().ifBlank { "新建歌单" }
                        showCreatePlaylistDialog = false
                        scope.launch {
                            runCatching { withContext(Dispatchers.IO) { localProvider.createPlaylist(name) } }
                            localSongsRevision++
                        }
                    },
                    modifier = Modifier.weight(1f),
                    style = MeloXGlassButtonStyle.BorderedProminent,
                    contentPadding = PaddingValues(vertical = 11.dp),
                ) { Text("创建") }
            }
        }
    }

    renamingTarget?.let { target ->
        MeloXGlassDialog(visible = true, onDismiss = { renamingTarget = null }) {
            Text("重命名歌单", style = MeloXTypography.title2.inheritAmbientFamily(), fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = renamePlaylistName,
                onValueChange = { renamePlaylistName = it.take(40) },
                singleLine = true,
                label = { Text("歌单名称") },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
            Row(
                Modifier.fillMaxWidth().padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MeloXGlassButton(
                    onClick = { renamingTarget = null },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 11.dp),
                ) { Text("取消") }
                MeloXGlassButton(
                    onClick = {
                        val key = target.localPlaylistKey
                        val name = renamePlaylistName.trim().ifBlank { target.summary.name }
                        renamingTarget = null
                        if (key != null) {
                            scope.launch {
                                runCatching {
                                    withContext(Dispatchers.IO) {
                                        localProvider.renamePlaylist(
                                            com.lladlam.melox.core.music.model.MusicPlaylistSummary(
                                                id = com.lladlam.melox.core.music.model.MusicResourceId(MusicSource.Local, key),
                                                title = target.summary.name,
                                                trackCount = target.summary.trackCount,
                                            ),
                                            name,
                                        )
                                    }
                                }
                                localSongsRevision++
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    style = MeloXGlassButtonStyle.BorderedProminent,
                    contentPadding = PaddingValues(vertical = 11.dp),
                ) { Text("确定") }
            }
        }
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
                TextButton(
                    onClick = {
                        importSelected = if (importSelected.size == importCandidates.size) {
                            emptySet()
                        } else {
                            importCandidates.map { it.fileKey }.toSet()
                        }
                    },
                ) {
                    Text(if (importSelected.size == importCandidates.size) "取消全选" else "全选")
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
                        val before = localMusicRepository.tracks().map { it.fileKey }.toSet()
                        val selectedTracks = importCandidates.filter { it.fileKey in importSelected }
                        val added = selectedTracks.count { it.fileKey !in before }
                        showImportDialog = false
                        scope.launch {
                            withContext(Dispatchers.IO) { localMusicRepository.mergeTracks(selectedTracks) }
                            // scanCandidates 不提取封面：导入后同步提取内嵌封面，
                            // 完成后再刷新列表，避免「导入了但没封面」。
                            withContext(Dispatchers.IO) { localMediaScanner.extractArtworkNow(selectedTracks) }
                            localSongsRevision++
                        }
                        android.widget.Toast.makeText(
                            context,
                            "已导入 ${selectedTracks.size} 首，新增 $added 首",
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !importLoading,
                    style = MeloXGlassButtonStyle.BorderedProminent,
                    contentPadding = PaddingValues(vertical = 11.dp),
                ) { Text("导入") }
            }
        }
    }
}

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

