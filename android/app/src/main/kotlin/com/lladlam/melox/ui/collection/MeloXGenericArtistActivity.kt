package com.lladlam.melox.ui.collection

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.network.NeteaseCollectionDetailsClient
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.playback.PlaybackCommands
import com.lladlam.melox.ui.MeloXPageHost
import com.lladlam.melox.ui.prepareMeloXPageWindow
import com.lladlam.melox.ui.startMeloXPage
import com.lladlam.melox.ui.sonify.library.SonifyArtistPage
import com.lladlam.melox.ui.sonify.library.SonifyArtistTarget
import com.lladlam.melox.ui.sonify.library.loadSonifyArtist
import com.lladlam.melox.ui.sonify.library.syncArtistSource
import com.lladlam.melox.ui.theme.MeloXTheme

/**
 * 通用艺人详情宿主：播放页其它音源的歌点「去歌手主页」时，按歌手名 +
 * 来源音源搜索匹配真实艺人档案（与音乐库关注艺人详情同一条加载链路）。
 */
class MeloXGenericArtistActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val name = intent.getStringExtra(EXTRA_NAME).orEmpty()
        val sourceValue = intent.getStringExtra(EXTRA_SOURCE).orEmpty()
        val artworkUrl = intent.getStringExtra(EXTRA_COVER)
        if (name.isBlank()) {
            finish()
            return
        }
        prepareMeloXPageWindow()
        setContent {
            MeloXPageHost {
                MeloXTheme {
                    MeloXGenericArtistPage(name, sourceValue, artworkUrl, onExit = ::finish)
                }
            }
        }
    }

    companion object {
        private const val EXTRA_NAME = "name"
        private const val EXTRA_SOURCE = "source"
        private const val EXTRA_COVER = "cover"

        fun launch(context: Context, name: String, sourceValue: String, artworkUrl: String?) {
            val intent = Intent(context, MeloXGenericArtistActivity::class.java)
                .putExtra(EXTRA_NAME, name)
                .putExtra(EXTRA_SOURCE, sourceValue)
                .putExtra(EXTRA_COVER, artworkUrl)
                .apply { if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startMeloXPage(intent)
        }
    }
}

@Composable
private fun MeloXGenericArtistPage(
    name: String,
    sourceValue: String,
    artworkUrl: String?,
    onExit: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val app = context.applicationContext
    val detailsClient = remember(app) {
        NeteaseCollectionDetailsClient(cookieProvider = { NeteaseSessionStore.readCookie(app) })
    }
    val universal = remember(app) {
        com.lladlam.melox.core.network.NeteaseUniversalSearchClient(
            cookieProvider = { NeteaseSessionStore.readCookie(app) },
        )
    }
    var selectedSong by remember { mutableStateOf<SearchSong?>(null) }
    var selectedQueue by remember { mutableStateOf<List<SearchSong>>(emptyList()) }
    val target = remember(name, sourceValue, artworkUrl) {
        SonifyArtistTarget(name = name, artworkUrl = artworkUrl, syncSource = sourceValue)
    }
    val platformSource = syncArtistSource(sourceValue)
    // 只有网易云有艺人关注写接口；其它音源 provider 只有 followedArtists
    // 读能力，关注只能落本地并在页面明示「本地关注」。
    val canWriteThrough = platformSource == MusicSource.Netease
    var resolvedNeteaseArtistId by remember(name, sourceValue) { mutableStateOf<Long?>(null) }

    androidx.compose.foundation.layout.Column(
        androidx.compose.ui.Modifier.fillMaxSize(),
    ) {
        if (!canWriteThrough) {
            androidx.compose.material3.Text(
                "本地关注 · 该音源不支持把关注同步到平台",
                modifier = androidx.compose.ui.Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                fontSize = 12.sp,
                color = androidx.compose.material3.MaterialTheme.colorScheme.onSurface.copy(alpha = .55f),
            )
        }
        androidx.compose.foundation.layout.Box(
            androidx.compose.ui.Modifier.weight(1f),
        ) {
            SonifyArtistPage(
                target = target,
                onBack = onExit,
                onPlay = { queue, index ->
                    val song = queue.getOrNull(index) ?: return@SonifyArtistPage
                    val rotated = queue.drop(index) + queue.take(index)
                    PlaybackCommands.playQueue(context, rotated, song.id)
                },
                onMoreSong = { song, queue ->
                    selectedSong = song
                    selectedQueue = queue
                },
                onOpenAlbum = { album ->
                    // 专辑 id 来自下方网易云艺人详情补全，打开真实专辑详情。
                    if (album.id > 0L) {
                        MeloXCollectionDetailActivity.launchAlbum(context, album)
                    }
                },
                onOpenProviderAlbum = { album ->
                    // provider 专辑走通用专辑详情（按来源能力加载）。
                    MeloXCollectionDetailActivity.launchProviderAlbum(context, album)
                },
                loadArtist = {
                    val followedLocally = com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore
                        .entries(app)
                        .any { it.name.equals(name, ignoreCase = true) }
                    val base = loadSonifyArtist(
                        context = app,
                        target = target,
                        detailsClient = detailsClient,
                        artistCapability = null,
                        followedInSyncStore = followedLocally,
                    )
                    // 通用路径的 loader 不带专辑（provider 详情 albums 恒空）：
                    // 按艺人名精确匹配网易云艺人，补专辑列表（及空态时的歌曲/
                    // 简介/关注态），专辑点击才有真实目的地。
                    val neteaseDetail = try {
                        val match = universal
                            .searchMedia(name, com.lladlam.melox.core.network.MeloXSearchKind.Artists, limit = 10)
                            .firstOrNull { it.title.equals(name, ignoreCase = true) }
                        if (match == null) {
                            null
                        } else {
                            resolvedNeteaseArtistId = match.id
                            detailsClient.artistDetail(match.id)
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    if (neteaseDetail == null) {
                        base
                    } else {
                        base.map { data ->
                            val artist = data.artist
                            data.copy(
                                artist = artist.copy(
                                    albums = artist.albums.ifEmpty { neteaseDetail.albums },
                                    albumSize = if (artist.albumSize > 0) artist.albumSize else neteaseDetail.albumSize,
                                    description = artist.description?.takeIf(String::isNotBlank)
                                        ?: neteaseDetail.description,
                                    hotSongs = artist.hotSongs.ifEmpty { neteaseDetail.hotSongs },
                                    followed = artist.followed == true ||
                                        (canWriteThrough && neteaseDetail.followed == true),
                                ),
                                allSongs = data.allSongs.ifEmpty { neteaseDetail.hotSongs },
                            )
                        }
                    }
                },
                setFollowed = { followed ->
                    try {
                        // 网易云来源：先写平台，成功后再落本地，避免两域分叉；
                        // 其它音源无写能力，只落本地（页面已标注本地关注）。
                        val artistId = resolvedNeteaseArtistId
                        if (canWriteThrough && artistId != null && artistId > 0L) {
                            detailsClient.setArtistFollowed(artistId, followed)
                        }
                        if (followed) {
                            com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore.add(app, name)
                        } else {
                            com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore.entries(app)
                                .firstOrNull { it.name.equals(name, ignoreCase = true) }
                                ?.let { com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore.remove(app, it.key) }
                        }
                        Result.success(Unit)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Result.failure(failure)
                    }
                },
            )
        }
    }
    selectedSong?.let { song ->
        com.lladlam.melox.ui.player.MeloXSongActionsOverlay(
            song = song,
            queue = selectedQueue.ifEmpty { listOf(song) },
            visible = true,
            onDismiss = { selectedSong = null },
            openAddToPlaylist = false,
        )
    }
}
