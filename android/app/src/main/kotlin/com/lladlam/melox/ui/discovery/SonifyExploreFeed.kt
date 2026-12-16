package com.lladlam.melox.ui.discovery

import com.lladlam.melox.ui.meloXUserMessage

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lladlam.melox.R
import com.lladlam.melox.core.library.NeteasePlaylistSummary
import com.lladlam.melox.ui.MeloXBottomContentClearance
import com.lladlam.melox.ui.animation.meloXPageEnter
import com.lladlam.melox.ui.animation.meloXPageExit
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXSymbol
import com.lladlam.melox.ui.glass.MeloXSymbolIcon
import com.lladlam.melox.ui.glass.MeloXTypography
import com.lladlam.melox.ui.podcast.MeloXPodcastScreen
import kotlinx.coroutines.launch
import com.lladlam.melox.ui.glass.MeloXAsyncImage

/**
 * Hero-card artwork treatment (local tokens — this gradient sits over cover
 * art, not a theme surface, so it intentionally does not follow light/dark):
 * a bottom scrim that keeps the white editorial text readable on any cover.
 */
private val ExploreHeroScrimGradient = Brush.verticalGradient(
    0.35f to Color.Transparent,
    1f to Color.Black.copy(alpha = .92f),
)
private val ExploreOnArtwork = Color.White
private val ExploreOnArtworkSecondary = Color.White.copy(alpha = .68f)

/**
 * Apple Music "New" feed: every discovery category is a section with a
 * horizontal rail of large editorial cards and a chevron that opens the full
 * category grid.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SonifyExploreFeed(
    // 账号隔离：换账号后旧账号的发现 feed 不得继续展示。
    accountKey: String = "",
    categories: List<String>,
    load: suspend (String) -> List<NeteasePlaylistSummary>,
    onCollection: (DiscoveryCollection) -> Unit,
    // 经典发现页的「播客」分类在 Sonify 的对应入口（分区行 → 播客页）。
    showPodcast: Boolean = false,
) {
    val data = remember(accountKey) { mutableStateMapOf<String, List<NeteasePlaylistSummary>>() }
    val loading = remember(accountKey) { mutableStateMapOf<String, Boolean>() }
    val errors = remember(accountKey) { mutableStateMapOf<String, String?>() }
    var moreCategory by rememberSaveable(accountKey) { mutableStateOf<String?>(null) }
    // 下拉刷新代次：经典发现页可下拉刷新，Sonify 此前数据拉一次就定死在
    // 账号会话内。刷新清缓存并靠 key 重建各分区重新拉取。
    var refreshToken by remember(accountKey) { mutableStateOf(0) }

    BackHandler(enabled = moreCategory != null) { moreCategory = null }
    val pageBackground = MaterialTheme.colorScheme.background
    AnimatedContent(
        targetState = moreCategory,
        transitionSpec = {
            if (targetState != null) {
                (meloXPageEnter(veilColor = pageBackground) togetherWith
                    meloXPageExit(toRight = false)).using(null)
            } else {
                (meloXPageEnter(fromRight = false, veilColor = pageBackground) togetherWith
                    meloXPageExit(toRight = true)).using(null)
            }
        },
        label = "SonifyExplorePage",
    ) { selectedCategory ->
        if (selectedCategory == SonifyExplorePodcastCategory) {
            Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(42.dp).clickable { moreCategory = null },
                        contentAlignment = Alignment.Center,
                    ) {
                        MeloXSymbolIcon(
                            MeloXSymbol.ChevronLeft,
                            Modifier.size(22.dp),
                            MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Text("播客", fontSize = 27.sp, fontWeight = FontWeight.Bold)
                }
                MeloXPodcastScreen(
                    modifier = Modifier.weight(1f),
                    bottomPadding = 32.dp,
                )
            }
        } else if (selectedCategory != null) {
            SonifyExploreCategoryPage(
                category = selectedCategory,
                items = data[selectedCategory].orEmpty(),
                loading = loading[selectedCategory] == true,
                error = errors[selectedCategory],
                onBack = { moreCategory = null },
                onCollection = onCollection,
                load = load,
                onLoaded = { data[selectedCategory] = it },
            )
        } else {
                PullToRefreshBox(
                    isRefreshing = loading.values.any { it },
                    onRefresh = {
                        data.clear()
                        errors.clear()
                        refreshToken++
                    },
                    modifier = Modifier.fillMaxSize(),
                ) {
                LazyColumn(
                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding(),
                    contentPadding = PaddingValues(bottom = MeloXBottomContentClearance + 90.dp),
                    verticalArrangement = Arrangement.spacedBy(26.dp),
                ) {
                    item("ExploreTitle") {
                        Text(
                            "新发现",
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                            fontSize = 40.sp,
                            lineHeight = 44.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-1.2).sp,
                        )
                    }
                    categories.forEach { category ->
                        item("section-$refreshToken-$category") {
                            ExploreCategorySection(
                                category = category,
                                items = data[category],
                                loading = loading[category] == true,
                                error = errors[category],
                                onCollection = onCollection,
                                onMore = { moreCategory = category },
                                onLoad = {
                                    if (!data[category].isNullOrEmpty() || loading[category] == true) return@ExploreCategorySection
                                    loading[category] = true
                                    errors.remove(category)
                                    runCatching { load(category) }
                                        .onSuccess { data[category] = it }
                                        .onFailure { errors[category] = it.meloXUserMessage("加载失败") }
                                    loading[category] = false
                                },
                            )
                        }
                    }
                    if (showPodcast) {
                        item("section-podcast") {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 20.dp)
                                    .clickable { moreCategory = SonifyExplorePodcastCategory },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "播客",
                                    fontSize = 23.sp,
                                    lineHeight = 27.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f),
                                )
                                MeloXSymbolIcon(
                                    symbol = MeloXSymbol.ChevronRight,
                                    modifier = Modifier.height(20.dp).width(20.dp),
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f),
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "订阅与精选播客",
                                modifier = Modifier.padding(horizontal = 20.dp),
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f),
                                fontSize = 13.sp,
                            )
                        }
                    }
                }
                }
            }
        }
    }


@Composable
private fun ExploreCategorySection(
    category: String,
    items: List<NeteasePlaylistSummary>?,
    loading: Boolean,
    error: String?,
    onCollection: (DiscoveryCollection) -> Unit,
    onMore: () -> Unit,
    onLoad: suspend () -> Unit,
) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(category) { onLoad() }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp).clickable(onClick = onMore),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            category.removeSuffix("歌单"),
            fontSize = 23.sp,
            lineHeight = 27.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        MeloXSymbolIcon(
            symbol = MeloXSymbol.ChevronRight,
            modifier = Modifier.height(20.dp).width(20.dp),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f),
        )
    }
    Spacer(Modifier.height(10.dp))
    when {
        !items.isNullOrEmpty() -> {
            val pager = rememberPagerState(pageCount = { items.size })
            val screenWidth = LocalConfiguration.current.screenWidthDp.dp
            val factor = if (category == "推荐歌单") .90f else (1f / 3f)
            val cardWidth = ((screenWidth - 40.dp) * factor).coerceAtLeast(60.dp)
            val compact = factor < .5f
            HorizontalPager(
                state = pager,
                pageSize = PageSize.Fixed(cardWidth),
                contentPadding = PaddingValues(horizontal = 20.dp),
                pageSpacing = 12.dp,
                key = { page -> "explore-hero-$page-${items[page].id}" },
            ) { page ->
                ExploreHeroCard(items[page], category, cardWidth, compact, onCollection)
            }
        }
        loading -> Box(
            Modifier.fillMaxWidth().height(180.dp),
            contentAlignment = Alignment.Center,
        ) { CircularProgressIndicator(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f)) }
        error != null -> Column(Modifier.padding(horizontal = 20.dp)) {
            Text(error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            MeloXGlassButton(
                onClick = { scope.launch { onLoad() } },
                modifier = Modifier.padding(top = 10.dp),
                style = MeloXGlassButtonStyle.Bordered,
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            ) { Text("重试") }
        }
        items != null -> Column(Modifier.padding(horizontal = 20.dp)) {
            Text("暂无内容", color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f), fontSize = 13.sp)
            MeloXGlassButton(
                onClick = { scope.launch { onLoad() } },
                modifier = Modifier.padding(top = 10.dp),
                style = MeloXGlassButtonStyle.Bordered,
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            ) { Text("重试") }
        }
    }
}

@Composable
private fun ExploreHeroCard(
    playlist: NeteasePlaylistSummary,
    category: String,
    cardWidth: androidx.compose.ui.unit.Dp,
    compact: Boolean,
    onCollection: (DiscoveryCollection) -> Unit,
) {
    Box(
        Modifier
            .width(cardWidth)
            .aspectRatio(300f / 356f)
            .clip(RoundedCornerShape(16.dp))
            .clickable { onCollection(DiscoveryCollection.Netease(playlist)) },
    ) {
        MeloXAsyncImage(
            model = playlist.coverUrl,
            contentDescription = playlist.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Box(Modifier.fillMaxSize().background(ExploreHeroScrimGradient))
        Column(
            Modifier.align(Alignment.BottomStart).padding(if (compact) 8.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 4.dp),
        ) {
            Text(
                category.removeSuffix("歌单").uppercase(),
                color = ExploreOnArtworkSecondary,
                fontSize = if (compact) 7.sp else 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = .6.sp,
            )
            Text(
                playlist.name,
                color = ExploreOnArtwork,
                fontSize = if (compact) 12.sp else 21.sp,
                lineHeight = if (compact) 14.sp else 25.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SonifyExploreCategoryPage(
    category: String,
    items: List<NeteasePlaylistSummary>,
    loading: Boolean,
    error: String?,
    onBack: () -> Unit,
    onCollection: (DiscoveryCollection) -> Unit,
    load: suspend (String) -> List<NeteasePlaylistSummary>,
    onLoaded: (List<NeteasePlaylistSummary>) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var loadError by remember(category) { mutableStateOf<String?>(null) }
    var reloading by remember(category) { mutableStateOf(false) }
    fun reload() {
        if (reloading) return
        scope.launch {
            reloading = true
            runCatching { load(category) }
                .onSuccess {
                    loadError = null
                    onLoaded(it)
                }
                .onFailure { loadError = it.meloXUserMessage("加载失败") }
            reloading = false
        }
    }
    LaunchedEffect(category) {
        if (items.isEmpty()) reload()
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(42.dp).clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                MeloXSymbolIcon(
                    MeloXSymbol.ChevronLeft,
                    Modifier.size(22.dp),
                    MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(category.removeSuffix("歌单"), fontSize = 27.sp, fontWeight = FontWeight.Bold)
        }
        if (items.isEmpty() && loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (items.isEmpty()) {
            Column(Modifier.padding(20.dp)) {
                Text(
                    loadError ?: error ?: "暂无内容",
                    color = if (loadError != null || error != null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = .5f)
                    },
                )
                MeloXGlassButton(
                    onClick = { reload() },
                    modifier = Modifier.padding(top = 12.dp),
                    style = MeloXGlassButtonStyle.Bordered,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                ) { Text("重试") }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(20.dp, 8.dp, 20.dp, MeloXBottomContentClearance),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                itemsIndexed(items, key = { index, playlist -> "explore-$index-${playlist.id}" }) { _, playlist ->
                    Column(
                        Modifier.clickable { onCollection(DiscoveryCollection.Netease(playlist)) },
                    ) {
                        MeloXAsyncImage(
                            model = playlist.coverUrl,
                            contentDescription = playlist.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(10.dp)),
                        )
                        Text(
                            playlist.name,
                            modifier = Modifier.padding(top = 6.dp),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            playlist.creatorName,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }
    }
}

private const val SonifyExplorePodcastCategory = "__podcast__"
