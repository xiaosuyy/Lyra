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
import com.lladlam.melox.ui.state.rememberRetainedPageState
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
    var selectedSong by remember { mutableStateOf<SearchSong?>(null) }
    var selectedQueue by remember { mutableStateOf<List<SearchSong>>(emptyList()) }
    val target = remember(name, sourceValue, artworkUrl) {
        SonifyArtistTarget(name = name, artworkUrl = artworkUrl, syncSource = sourceValue)
    }
    val setFollowEnabled = syncArtistSource(sourceValue) != null

    SonifyArtistPage(
        target = target,
        onBack = onExit,
        onPlay = { queue, index ->
            val song = queue.getOrNull(index) ?: return@SonifyArtistPage
            PlaybackCommands.playQueue(context, queue, song.id)
        },
        onMoreSong = { song, queue ->
            selectedSong = song
            selectedQueue = queue
        },
        onOpenAlbum = { },
        loadArtist = {
            loadSonifyArtist(
                context = app,
                target = target,
                detailsClient = detailsClient,
                artistCapability = null,
                followedInSyncStore = com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore
                    .entries(app)
                    .any { it.name.equals(name, ignoreCase = true) },
            )
        },
        setFollowed = if (setFollowEnabled) {
            { followed ->
                runCatching {
                    if (followed) {
                        com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore.add(app, name)
                    } else {
                        com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore.entries(app)
                            .firstOrNull { it.name.equals(name, ignoreCase = true) }
                            ?.let { com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore.remove(app, it.key) }
                    }
                }.map { }
            }
        } else {
            null
        },
    )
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
