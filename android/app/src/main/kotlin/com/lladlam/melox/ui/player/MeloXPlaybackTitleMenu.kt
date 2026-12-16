package com.lladlam.melox.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lladlam.melox.R
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.network.MeloXSearchKind
import com.lladlam.melox.core.network.MeloXSearchMediaItem
import com.lladlam.melox.core.network.NeteaseUniversalSearchClient
import com.lladlam.melox.playback.MeloXPlaybackModeRuntime
import com.lladlam.melox.playback.PlaybackTrackIdentity
import com.lladlam.melox.ui.collection.MeloXCollectionDetailActivity
import com.lladlam.melox.ui.glass.MeloXGlassMenu
import com.lladlam.melox.ui.glass.MeloXGlassMenuItem
import com.lladlam.melox.ui.glass.MeloXBrandRed
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Player hosts provide this so a title-menu destination can collapse first. */
internal val LocalMeloXPlayerCollapse = compositionLocalOf<(() -> Unit)?> { null }

/**
 * Tap on the now-playing title opens the iOS-style liquid-glass menu:
 * artist / album / current queue. The three destinations use the original
 * NetEase ids (resolved lazily) instead of search strings.
 */
@Composable
internal fun MeloXPlaybackTitleMenu(
    state: MeloXPlaybackUiState,
    onOpenQueue: () -> Unit,
    modifier: Modifier = Modifier,
    titleSize: TextUnit = 20.sp,
    titleLineHeight: TextUnit = 24.sp,
    artistSize: TextUnit = 18.sp,
    artistLineHeight: TextUnit = 22.sp,
    showHeartModeLabel: Boolean = false,
    horizontalPadding: Dp = 0.dp,
    // iOS 壳恒深色底 ⇒ 默认白字；Classic 壳跟随主题底色，调用方传 onSurface 系。
    titleColor: Color = Color.White,
    artistColor: Color = Color.White.copy(alpha = .64f),
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val collapsePlayer = LocalMeloXPlayerCollapse.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val client = remember(app) {
        NeteaseUniversalSearchClient(cookieProvider = { NeteaseSessionStore.readCookie(app) })
    }
    var expanded by remember { mutableStateOf(false) }
    var detail by remember(state.mediaId) { mutableStateOf<SearchSong?>(null) }
    var resolving by remember(state.mediaId) { mutableStateOf(false) }
    var failed by remember(state.mediaId) { mutableStateOf(false) }

    val neteaseId = remember(state.mediaId) {
        PlaybackTrackIdentity.decode(state.mediaId.orEmpty())
            ?.takeIf { it.sourceId.builtIn == com.lladlam.melox.core.music.model.MusicSource.Netease }
            ?.value?.toLongOrNull()
    }
    // 当前播放歌的音源与歌手名：非网易云歌的「去歌手主页」按这两个跨平台匹配。
    val currentSource = remember(state.mediaId) {
        PlaybackTrackIdentity.decode(state.mediaId.orEmpty())?.sourceId?.builtIn
    }
    val currentSourceArtistName = state.artist.takeIf(String::isNotBlank)
        .takeIf { currentSource != null && currentSource != com.lladlam.melox.core.music.model.MusicSource.Local }

    suspend fun resolvedDetail(): SearchSong? {
        detail?.let { return it }
        val id = neteaseId ?: return null
        resolving = true
        val loaded = runCatching { client.songDetail(id) }.getOrNull()
        detail = loaded
        failed = loaded == null
        resolving = false
        return loaded
    }

    LaunchedEffect(expanded, neteaseId) {
        if (expanded && neteaseId != null && detail == null) resolvedDetail()
    }

    Box(modifier) {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = neteaseId != null || state.queue.isNotEmpty(),
                ) { expanded = true }
                .padding(horizontal = horizontalPadding),
        ) {
            if (showHeartModeLabel && MeloXPlaybackModeRuntime.heartModeActive) {
                Text("心动模式", color = MeloXBrandRed, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
            Text(
                text = if (state.isInTransition) {
                    state.incomingTitle.ifBlank { state.title.ifBlank { "正在播放" } }
                } else {
                    state.title.ifBlank { "正在播放" }
                },
                color = titleColor,
                fontSize = titleSize,
                lineHeight = titleLineHeight,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (state.isInTransition) state.incomingArtist else state.artist,
                color = artistColor,
                fontSize = artistSize,
                lineHeight = artistLineHeight,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        MeloXGlassMenu(
            expanded = expanded,
            items = buildList {
                    add(
                        MeloXGlassMenuItem(
                            label = stringResource(R.string.player_go_artist_short) +
                                (detail?.artists ?: state.artist).takeIf(String::isNotBlank)?.let { " · $it" }
                                    .orEmpty(),
                            enabled = neteaseId != null || currentSourceArtistName?.isNotBlank() == true,
                        ) {
                            scope.launch {
                                // 先解析再收起播放页（与下方专辑项同口径）：解析失败/
                                // 无 artistId 时此前已把播放页收掉、菜单也关了，
                                // 用户只看到「点下去播放页没了」且无任何反馈。
                                val neteaseTarget = if (neteaseId != null) {
                                    val target = resolvedDetail() ?: return@launch
                                    if (target.artistId == null) return@launch
                                    target
                                } else {
                                    null
                                }
                                expanded = false
                                collapsePlayer?.invoke()
                                delay(320)
                                if (neteaseTarget != null) {
                                    val target = neteaseTarget
                                    val artistId = target.artistId ?: return@launch
                                    MeloXCollectionDetailActivity.launch(
                                        context,
                                        MeloXSearchMediaItem(
                                            id = artistId,
                                            kind = MeloXSearchKind.Artists,
                                            title = target.artists,
                                            artworkUrl = target.artworkUrl,
                                        ),
                                    )
                                } else {
                                    // 其它音源：按当前音源 + 第一位歌手名匹配真实艺人档案
                                    // （state.artist 是 "A / B" 复合串，整串搜不到）。
                                    val source = currentSource ?: return@launch
                                    val primaryArtist = state.artist
                                        .split('/')
                                        .map(String::trim)
                                        .firstOrNull(String::isNotBlank) ?: return@launch
                                    com.lladlam.melox.ui.collection.MeloXGenericArtistActivity.launch(
                                        context,
                                        primaryArtist,
                                        source.storageValue,
                                        state.artworkUrl,
                                    )
                                }
                            }
                        },
                    )
                    add(
                        MeloXGlassMenuItem(
                            label = stringResource(R.string.player_go_album_short) +
                                (detail?.album ?: state.album).takeIf(String::isNotBlank)?.let { " · $it" }
                                    .orEmpty(),
                            enabled = neteaseId != null,
                        ) {
                            scope.launch {
                                val target = resolvedDetail() ?: return@launch
                                val albumId = target.albumId ?: return@launch
                                expanded = false
                                collapsePlayer?.invoke()
                                delay(320)
                                MeloXCollectionDetailActivity.launch(
                                    context,
                                    MeloXSearchMediaItem(
                                        id = albumId,
                                        kind = MeloXSearchKind.Albums,
                                        title = target.album,
                                        subtitle = target.artists,
                                        artworkUrl = target.artworkUrl,
                                    ),
                                )
                            }
                        },
                    )
                    add(
                        MeloXGlassMenuItem(
                            label = stringResource(R.string.player_go_playlist_short),
                        ) {
                            expanded = false
                            onOpenQueue()
                        },
                    )
                    if (failed && !resolving) {
                        add(
                            MeloXGlassMenuItem(
                                label = stringResource(R.string.player_title_menu_failed),
                                enabled = false,
                                onClick = {},
                            ),
                        )
                    }
            },
            onDismissRequest = { expanded = false },
        )
    }
}
