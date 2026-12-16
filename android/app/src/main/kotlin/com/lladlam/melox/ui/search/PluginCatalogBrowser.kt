package com.lladlam.melox.ui.search

import com.lladlam.melox.ui.glass.MeloXAsyncImage

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveable
import com.lladlam.melox.ui.state.rememberRetainedPageState

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.lladlam.melox.ui.glass.MeloXEmptyState
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXLoadingIndicator
import com.lladlam.melox.ui.glass.MeloXRowCover
import com.lladlam.melox.core.music.model.*
import com.lladlam.melox.core.music.provider.MusicProviderRegistry
import com.lladlam.melox.core.plugin.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Source-neutral collection navigation inside the existing Search screen. */
@Composable
internal fun PluginCatalogBrowser(
    registry: MusicProviderRegistry,
    sourceValue: String,
    query: String,
    generation: Long,
    initialSection: String = "songs",
    trackContent: @Composable (List<MusicTrack>) -> Unit,
) {
    val provider = SourceId.parse(sourceValue)?.let { registry[it] } as? PluginMusicProvider
    key(sourceValue, generation) {
        PluginCatalogContent(registry, sourceValue, query, generation, initialSection, provider, trackContent)
    }
}

@Composable
private fun PluginCatalogContent(
    registry: MusicProviderRegistry,
    sourceValue: String,
    query: String,
    generation: Long,
    initialSection: String,
    provider: PluginMusicProvider?,
    trackContent: @Composable (List<MusicTrack>) -> Unit,
) {
    var section by rememberSaveable(sourceValue, initialSection) { mutableStateOf(initialSection) }
    // collection 不随 query 变化：详情里打字不能把用户踢回列表。
    var collection by rememberRetainedPageState(sourceValue, generation, section) { mutableStateOf<Any?>(null) }
    val searchSections = setOf("songs", "playlists", "albums", "artists")
    // 只有「搜索类分区且不在详情里」时 query 才参与请求；榜单/推荐/我的歌单
    // 等无关分区打字不重取，详情内打字也不重取。
    val effectiveQuery = if (collection == null && section in searchSections) query.trim() else ""
    val collectionKey = when (val selected = collection) {
        is MusicPlaylistSummary -> "playlist:${selected.id.sourceId.value}:${selected.id.value}"
        is MusicAlbumSummary -> "album:${selected.id.sourceId.value}:${selected.id.value}"
        is MusicArtistSummary -> "artist:${selected.id.sourceId.value}:${selected.id.value}"
        is MusicRankingSummary -> "ranking:${selected.id.sourceId.value}:${selected.id.value}"
        else -> "list"
    }
    // 页码随分区/详情/有效关键词复位；加载更多时 append 而不是换页替换。
    var page by remember(sourceValue, section, collectionKey, effectiveQuery) { mutableIntStateOf(1) }
    // retained 随插件 generation 失效：插件重载/换号后旧账号行不恢复。
    var rows by rememberRetainedPageState(sourceValue, generation) { mutableStateOf<List<Any>>(emptyList()) }
    var tracks by rememberRetainedPageState(sourceValue, generation) { mutableStateOf<List<MusicTrack>>(emptyList()) }
    var hasMore by rememberRetainedPageState(sourceValue, generation) { mutableStateOf(false) }
    var loading by remember(sourceValue, generation) { mutableStateOf(false) }
    var error by remember(sourceValue, generation) { mutableStateOf<String?>(null) }
    var retryTick by remember(sourceValue, generation) { mutableIntStateOf(0) }
    var accountName by rememberSaveable(sourceValue, generation) { mutableStateOf<String?>(null) }
    var loadedRequest by rememberRetainedPageState(sourceValue, generation) { mutableStateOf<List<Any?>?>(null) }
    val loadGeneration = remember { mutableIntStateOf(0) }
    val sections = buildList {
        fun addIf(capability: PluginCapability, key: String, label: String) {
            if (provider?.manifest?.capabilities?.contains(capability) == true) add(key to label)
        }
        addIf(PluginCapability.Search, "songs", "歌曲")
        addIf(PluginCapability.Playlists, "playlists", "歌单")
        addIf(PluginCapability.Albums, "albums", "专辑")
        addIf(PluginCapability.Artists, "artists", "歌手")
        addIf(PluginCapability.Rankings, "rankings", "榜单")
        addIf(PluginCapability.HomeFeed, "home", "推荐")
        addIf(PluginCapability.UserLibrary, "library", "我的歌单")
        addIf(PluginCapability.UserLibrary, "savedAlbums", "收藏专辑")
        addIf(PluginCapability.UserLibrary, "followedArtists", "关注歌手")
    }
    LaunchedEffect(sourceValue, generation) {
        if (sections.none { it.first == section }) section = sections.firstOrNull()?.first ?: "songs"
    }
    LaunchedEffect(sourceValue, effectiveQuery, generation, section, collection, page, retryTick) {
        val requestKey = listOf(sourceValue, effectiveQuery, generation, section, collectionKey, page, retryTick)
        if (loadedRequest == requestKey) return@LaunchedEffect
        val loadGen = ++loadGeneration.intValue
        fun isCurrent() = loadGeneration.intValue == loadGen
        val append = page > 1
        if (!append) {
            rows = emptyList(); tracks = emptyList(); hasMore = false; accountName = null
        }
        error = null
        if (provider == null) { error = "这个音源已禁用或卸载，请返回重新选择音源"; return@LaunchedEffect }
        if (sections.none { it.first == section }) return@LaunchedEffect
        // 空关键词的搜索类分区不发空搜索（歌单分区空词是浏览，不在此列）。
        if (collection == null && section in setOf("songs", "albums", "artists") && effectiveQuery.isBlank()) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        try {
            // 只有打字搜索防抖；切分区/进详情/加载更多立即请求。
            if (collection == null && section in searchSections && page == 1 && effectiveQuery.isNotBlank()) {
                delay(300)
            }
            if (!isCurrent()) return@LaunchedEffect
            val size = 30
            fun rowKey(value: Any): String = when (value) {
                is MusicPlaylistSummary -> "playlist:${value.id.sourceId.value}:${value.id.value}"
                is MusicAlbumSummary -> "album:${value.id.sourceId.value}:${value.id.value}"
                is MusicArtistSummary -> "artist:${value.id.sourceId.value}:${value.id.value}"
                is MusicRankingSummary -> "ranking:${value.id.sourceId.value}:${value.id.value}"
                else -> value.toString()
            }
            fun applyRows(values: List<Any>) {
                rows = if (append) (rows + values).distinctBy(::rowKey) else values
            }
            fun applyTracks(values: List<MusicTrack>) {
                tracks = if (append) {
                    (tracks + values).distinctBy { "${it.id.sourceId.value}:${it.id.value}" }
                } else {
                    values
                }
            }
            fun <T> apply(result: MusicPage<T>) {
                if (!isCurrent()) return
                hasMore = result.hasMore
                val values = result.items
                if (values.all { it is MusicTrack }) applyTracks(values.filterIsInstance<MusicTrack>())
                else applyRows(values.filterNotNull())
            }
            when (val selected = collection) {
                is MusicPlaylistSummary -> provider.playlistDetail(selected, page, size).let { detail ->
                    if (!isCurrent()) return@LaunchedEffect
                    applyTracks(detail.tracks)
                    hasMore = detail.hasMore ?: (detail.total?.let { total -> page.toLong() * size < total } ?: (detail.tracks.size == size))
                }
                is MusicAlbumSummary -> provider.albumDetail(selected, page, size).let { detail ->
                    if (!isCurrent()) return@LaunchedEffect
                    applyTracks(detail.tracks)
                    hasMore = detail.hasMore ?: (detail.totalTracks?.let { total -> page.toLong() * size < total } ?: (detail.tracks.size == size))
                }
                is MusicArtistSummary -> provider.artistDetail(selected, page, size).let { detail ->
                    if (!isCurrent()) return@LaunchedEffect
                    applyTracks(detail.tracks)
                    hasMore = detail.hasMore ?: (detail.totalTracks?.let { total -> page.toLong() * size < total } ?: (detail.tracks.size == size))
                }
                is MusicRankingSummary -> apply(provider.rankingTracks(selected, page, size))
                else -> when (section) {
                    "songs" -> if (effectiveQuery.isNotBlank()) apply(provider.searchSongs(effectiveQuery, page, size))
                    "playlists" -> apply(if (effectiveQuery.isBlank()) provider.playlists(page, size) else provider.searchPlaylists(effectiveQuery, page, size))
                    "albums" -> if (effectiveQuery.isNotBlank()) apply(provider.searchAlbums(effectiveQuery, page, size))
                    "artists" -> if (effectiveQuery.isNotBlank()) apply(provider.searchArtists(effectiveQuery, page, size))
                    "rankings" -> apply(provider.rankings(page, size))
                    "home" -> provider.homeFeed(30, 30, 30).let { feed ->
                        if (!isCurrent()) return@LaunchedEffect
                        rows = feed.recommendedPlaylists + feed.rankings
                        tracks = feed.newSongs
                        hasMore = false
                    }
                    "library" -> {
                        val summary = provider.accountSummary()
                        if (!isCurrent()) return@LaunchedEffect
                        accountName = summary?.displayName
                        apply(provider.userPlaylists(page, size))
                    }
                    "savedAlbums" -> apply(provider.savedAlbums(page, size))
                    "followedArtists" -> apply(provider.followedArtists(page, size))
                }
            }
            if (!isCurrent()) return@LaunchedEffect
            if (registry.generation != generation || registry[provider.sourceId] !== provider) {
                rows = emptyList(); tracks = emptyList(); error = "音源状态已变化，请重试"
            }
            if (error == null) loadedRequest = requestKey
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            // 加载更多失败保留已有列表；重试会以同一页码重新 append（已去重）。
            if (isCurrent()) error = com.lladlam.melox.core.plugin.PluginErrors.describe(failure)
        }
        finally { if (isCurrent()) loading = false }
    }
    // 详情内系统返回先回列表（此前无 BackHandler，返回直接被宿主切 tab/
    // 退出吞掉，页面上的「返回列表」是唯一出路）。
    BackHandler(enabled = collection != null) { collection = null }
    Column(Modifier.fillMaxSize()) {
        // Glass pill tabs (audit #10: was Material TextButton + "✓ " prefix).
        // Sections can outnumber a segmented control's fixed slots, so each
        // tab is a glass capsule: prominent when selected, bordered otherwise.
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(sections) { (key, label) ->
                MeloXGlassButton(
                    onClick = { section = key },
                    style = if (section == key) MeloXGlassButtonStyle.BorderedProminent
                    else MeloXGlassButtonStyle.Bordered,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
                ) { Text(label) }
            }
        }
        if (collection != null) MeloXGlassButton(
            onClick = { collection = null },
            style = MeloXGlassButtonStyle.Plain,
            modifier = Modifier.padding(horizontal = 12.dp),
        ) { Text("返回列表") }
        accountName?.let { Text(it, Modifier.padding(horizontal = 20.dp)) }
        if (hasMore && section != "home") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                MeloXGlassButton(enabled = !loading, onClick = { page++ }, style = MeloXGlassButtonStyle.Bordered) {
                    if (loading) MeloXLoadingIndicator(compact = true) else Text("加载更多")
                }
            }
        }
        if (loading && rows.isEmpty() && tracks.isEmpty()) MeloXLoadingIndicator(Modifier.align(androidx.compose.ui.Alignment.CenterHorizontally).padding(vertical = 24.dp))
        error?.let { message ->
            Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                Text("加载失败：$message", color = MaterialTheme.colorScheme.error)
                MeloXGlassButton(enabled = !loading, onClick = { loadedRequest = null; retryTick++ }, style = MeloXGlassButtonStyle.BorderedProminent) {
                    Text("重试")
                }
            }
        }
        if (rows.isNotEmpty()) LazyColumn(Modifier.weight(if (tracks.isEmpty()) 1f else .45f)) {
            items(rows) { value ->
                val title = when (value) {
                        is MusicPlaylistSummary -> "歌单 · ${value.title}"
                        is MusicAlbumSummary -> "专辑 · ${value.title}"
                        is MusicArtistSummary -> "歌手 · ${value.name}"
                        is MusicRankingSummary -> "榜单 · ${value.title}"
                        else -> ""
                }
                val artwork = when (value) {
                    is MusicPlaylistSummary -> value.artworkUrl
                    is MusicAlbumSummary -> value.artworkUrl
                    is MusicArtistSummary -> value.artworkUrl
                    is MusicRankingSummary -> value.artworkUrl
                    else -> null
                }
                com.lladlam.melox.ui.glass.MeloXIosListRow(title = title, onClick = { collection = value }, leading = {
                    // Row cover geometry is shared (52dp/8dp); hero/grid covers elsewhere keep their own.
                    if (artwork != null) MeloXAsyncImage(model = artwork, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(MeloXRowCover.size).clip(RoundedCornerShape(MeloXRowCover.radius)))
                })
            }
        }
        if (!loading && error == null && rows.isEmpty() && tracks.isEmpty()) {
            val emptyText = when {
                sections.isEmpty() -> "此插件未提供可浏览的内容"
                collection != null -> "这个列表里暂时没有歌曲"
                section in setOf("songs", "albums", "artists") && effectiveQuery.isBlank() ->
                    "输入关键词后开始搜索"
                effectiveQuery.isNotBlank() -> "没有找到与「$effectiveQuery」相关的内容，换个关键词试试"
                else -> "这里暂时没有内容"
            }
            MeloXEmptyState(title = emptyText)
        }
        if (tracks.isNotEmpty()) Box(Modifier.weight(1f)) { trackContent(tracks) }
    }
}
