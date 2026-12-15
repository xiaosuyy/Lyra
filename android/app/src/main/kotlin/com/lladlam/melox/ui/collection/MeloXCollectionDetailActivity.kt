package com.lladlam.melox.ui.collection

import com.lladlam.melox.ui.meloXUserMessage
import com.lladlam.melox.ui.state.rememberRetainedPageState
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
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
import com.lladlam.melox.core.download.MeloXDownloadStore
import com.lladlam.melox.core.download.MeloXDownloadPlaylistRef
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.network.*
import com.lladlam.melox.playback.PlaybackCommands
import com.lladlam.melox.ui.MeloXBottomContentClearance
import com.lladlam.melox.ui.prepareMeloXPageWindow
import com.lladlam.melox.ui.startMeloXPage
import com.lladlam.melox.ui.glass.MeloXSymbolIcon
import com.lladlam.melox.ui.glass.meloXLiquidButton
import com.lladlam.melox.ui.glass.MeloXAsyncImage
import com.lladlam.melox.ui.library.MeloXBatchDownloadSheet
import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.SourceId
import com.lladlam.melox.ui.library.MeloXUnifiedAlbumDetailScreen
import com.lladlam.melox.ui.library.MeloXUnifiedProviderAlbumDetailScreen
import com.lladlam.melox.ui.library.MeloXUnifiedPlaylistDetailScreen
import com.lladlam.melox.core.library.NeteasePlaylistSummary
import com.lladlam.melox.ui.podcast.MeloXPodcastScreen
import com.lladlam.melox.ui.sharing.MeloXNeteaseResourceShareActivity
import com.lladlam.melox.ui.MeloXPageHost
import com.lladlam.melox.ui.theme.MeloXTheme
import kotlinx.coroutines.launch

class MeloXCollectionDetailActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val id = intent.getLongExtra(EXTRA_ID, -1L)
        val isProgram = intent.getBooleanExtra(EXTRA_PROGRAM, false)
        val isProviderAlbum = intent.getBooleanExtra(EXTRA_PROVIDER_ALBUM, false)
        val kind = runCatching { MeloXSearchKind.valueOf(intent.getStringExtra(EXTRA_KIND).orEmpty()) }.getOrNull()
        if (!isProviderAlbum && (id <= 0L || (!isProgram && kind !in setOf(MeloXSearchKind.Albums, MeloXSearchKind.Artists, MeloXSearchKind.Podcasts, MeloXSearchKind.Playlists)))) {
            finish()
            return
        }
        prepareMeloXPageWindow()
        val onExit: () -> Unit = ::finish
        setContent {
            MeloXPageHost {
              MeloXTheme {
                MeloXCollectionDetailPage(intent, onExit)
              }
            }
        }
    }

    companion object {
        private const val EXTRA_ID = "id"
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_PROGRAM = "program"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_COVER = "cover"
        private const val EXTRA_COUNT = "count"
        private const val EXTRA_CREATOR = "creator"
        private const val EXTRA_PROVIDER_ALBUM = "providerAlbum"
        private const val EXTRA_SOURCE_ID = "sourceId"
        private const val EXTRA_ALBUM_ID = "albumId"
        private const val EXTRA_ARTIST = "artist"
        fun launch(context: Context, item: MeloXSearchMediaItem) = launch(context, item.id, item.kind)
        fun launchAlbum(context: Context, a: MeloXAlbumSummary) = launch(context, a.id, MeloXSearchKind.Albums)
        fun launchProviderAlbum(context: Context, album: MusicAlbumSummary) {
            val intent = Intent(context, MeloXCollectionDetailActivity::class.java)
                .putExtra(EXTRA_PROVIDER_ALBUM, true)
                .putExtra(EXTRA_SOURCE_ID, album.id.sourceId.value)
                .putExtra(EXTRA_ALBUM_ID, album.id.value)
                .putExtra(EXTRA_NAME, album.title)
                .putExtra(EXTRA_COVER, album.artworkUrl)
                .putExtra(EXTRA_ARTIST, album.artists.joinToString(" / ") { it.name })
                .putExtra(EXTRA_COUNT, (album.trackCount ?: 0L).toInt())
                .apply { if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startMeloXPage(intent)
        }
        fun launchPodcast(context: Context, id: Long) = launch(context, id, MeloXSearchKind.Podcasts)
        fun launchPodcastProgram(context: Context, id: Long) {
            val intent = Intent(context, MeloXCollectionDetailActivity::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_PROGRAM, true).apply { if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startMeloXPage(intent)
        }
        private fun launch(context: Context, id: Long, kind: MeloXSearchKind) {
            val intent = Intent(context, MeloXCollectionDetailActivity::class.java)
                .putExtra(EXTRA_ID, id)
                .putExtra(EXTRA_KIND, kind.name)
                .apply { if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startMeloXPage(intent)
        }
    }
}

@Composable
internal fun MeloXCollectionDetailPage(intent: Intent, onBack: () -> Unit) {
    val albumFallback = stringResource(R.string.library_album_fallback)
    val playlistFallback = stringResource(R.string.collection_playlist_fallback)
    if (intent.getBooleanExtra("providerAlbum", false)) {
        val sourceId = SourceId.parse(intent.getStringExtra("sourceId").orEmpty())
        val albumId = intent.getStringExtra("albumId").orEmpty()
        if (sourceId == null || albumId.isBlank()) return
        MeloXUnifiedProviderAlbumDetailScreen(
            album = MusicAlbumSummary(
                id = MusicResourceId(sourceId, albumId),
                title = intent.getStringExtra("name").orEmpty().ifBlank { albumFallback },
                artworkUrl = intent.getStringExtra("cover"),
                artists = intent.getStringExtra("artist")
                    ?.takeIf(String::isNotBlank)
                    ?.let { listOf(MusicArtistRef(name = it)) }
                    .orEmpty(),
                trackCount = intent.getIntExtra("count", 0).takeIf { it > 0 }?.toLong(),
            ),
            onBack = onBack,
        )
        return
    }
    val id = intent.getLongExtra("id", -1L)
    if (id <= 0L) return
    val kind = runCatching { MeloXSearchKind.valueOf(intent.getStringExtra("kind").orEmpty()) }.getOrNull()
    when {
        intent.getBooleanExtra("program", false) -> PodcastProgramScreen(id, onBack)
        kind == MeloXSearchKind.Albums -> MeloXUnifiedAlbumDetailScreen(id, onBack)
        kind == MeloXSearchKind.Artists -> MeloXArtistDetailScreen(id, onBack)
        kind == MeloXSearchKind.Playlists -> MeloXUnifiedPlaylistDetailScreen(
            playlist = NeteasePlaylistSummary(
                id = id,
                name = intent.getStringExtra("name").orEmpty().ifBlank { playlistFallback },
                coverUrl = intent.getStringExtra("cover"),
                trackCount = intent.getIntExtra("count", 0),
                creatorName = intent.getStringExtra("creator").orEmpty(),
            ),
            onBack = onBack,
        )
        kind == MeloXSearchKind.Podcasts -> MeloXPodcastScreen(initialPodcastId = id, onExit = onBack, bottomPadding = 32.dp)
    }
}
@Composable private fun Header(title: String, onBack: () -> Unit) = Row(Modifier.fillMaxWidth().height(58.dp), verticalAlignment = Alignment.CenterVertically) { val backLabel = stringResource(R.string.action_back); Box(Modifier.size(44.dp).meloXLiquidButton(shape = CircleShape).clickable(role = Role.Button, onClick = onBack).semantics { contentDescription = backLabel }, contentAlignment = Alignment.Center) { MeloXSymbolIcon(com.lladlam.melox.ui.glass.MeloXSymbol.ChevronLeft, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurface) }; Spacer(Modifier.width(12.dp)); Text(title, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
@Composable
private fun AlbumScreen(id: Long, onBack: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val app = context.applicationContext
    val client = remember(app) { NeteaseCollectionDetailsClient(cookieProvider = { NeteaseSessionStore.readCookie(app) }) }
    val downloads = remember(app) { MeloXDownloadStore.get(app) }
    val scope = rememberCoroutineScope()
    var detail by remember(id) { mutableStateOf<MeloXAlbumDetail?>(null) }
    var loading by remember(id) { mutableStateOf(true) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    var query by remember(id) { mutableStateOf("") }
    var subscribed by remember(id) { mutableStateOf<Boolean?>(null) }
    var showBatchDownload by remember(id) { mutableStateOf(false) }

    LaunchedEffect(id) {
        runCatching { client.albumDetail(id) }
            .onSuccess { detail = it; subscribed = it.subscribed }
            .onFailure { error = it.meloXUserMessage(resources.getString(R.string.artist_album_failed)) }
        loading = false
    }
    val songs = detail?.songs.orEmpty()
    val filtered = remember(songs, query) {
        val normalized = query.trim().lowercase()
        if (normalized.isBlank()) songs else songs.filter {
            it.name.lowercase().contains(normalized) || it.artists.lowercase().contains(normalized)
        }
    }

    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(20.dp, 8.dp, 20.dp, MeloXBottomContentClearance),
    ) {
        item { Header(detail?.album?.name ?: stringResource(R.string.artist_album), onBack) }
        detail?.let { value ->
            item {
                Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    MeloXAsyncImage(value.album.artworkUrl, value.album.name, contentScale = ContentScale.Crop, modifier = Modifier.size(210.dp).clip(RoundedCornerShape(16.dp)))
                    Text(value.album.name, Modifier.padding(top = 15.dp), fontSize = 23.sp, fontWeight = FontWeight.Bold, maxLines = 2)
                    Text(value.album.artistText, Modifier.padding(top = 5.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f))
                    value.album.releaseDate?.let {
                        Text(stringResource(R.string.collection_release_date, it), Modifier.padding(top = 3.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f), fontSize = 12.sp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Action(stringResource(R.string.artist_play)) { songs.firstOrNull()?.let { PlaybackCommands.playQueue(context, songs, it.id) } }
                        Action(stringResource(R.string.artist_shuffle)) { songs.shuffled().let { queue -> queue.firstOrNull()?.let { PlaybackCommands.playQueue(context, queue, it.id) } } }
                        subscribed?.let { state ->
                            Action(if (state) stringResource(R.string.artist_saved) else stringResource(R.string.artist_save)) {
                                val target = !state
                                scope.launch {
                                    runCatching { client.setAlbumSubscribed(id, target) }
                                        .onSuccess { subscribed = target }
                                        .onFailure { error = it.message }
                                }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Action(stringResource(R.string.artist_batch_download)) { showBatchDownload = true }
                        Action(stringResource(R.string.artist_share)) { MeloXNeteaseResourceShareActivity.launch(context, "album", id, value.album.name, "https://music.163.com/album?id=$id") }
                    }
                    value.description?.let { Text(it, Modifier.fillMaxWidth().padding(top = 12.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f), fontSize = 13.sp) }
                }
            }
        }
        item {
            BasicTextField(
                query,
                { query = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().meloXLiquidButton(shape = RoundedCornerShape(22.dp)).padding(horizontal = 14.dp, vertical = 11.dp),
                textStyle = androidx.compose.ui.text.TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp),
                decorationBox = { inner -> if (query.isBlank()) Text(stringResource(R.string.artist_search_in_album), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f)); inner() },
            )
        }
        if (loading) item { Box(Modifier.fillMaxWidth().height(150.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        itemsIndexed(filtered, key = { index, song -> "album-$index-${song.id}" }) { _, song ->
            Track(song, { PlaybackCommands.playQueue(context, songs, song.id) }) {
                downloads.start(song, MusicQualityPreferences.read(app))
            }
        }
    }
    MeloXBatchDownloadSheet(
        songs = songs,
        sourcePlaylist = detail?.album?.let { album -> MeloXDownloadPlaylistRef(album.id, album.name, album.artworkUrl) },
        visible = showBatchDownload,
        onDismiss = { showBatchDownload = false },
    )
}
@Composable private fun PodcastProgramScreen(id: Long, onBack: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val app = context.applicationContext
    val client = remember(app) { NeteaseUniversalSearchClient(cookieProvider = { NeteaseSessionStore.readCookie(app) }) }
    var program by rememberRetainedPageState(id) { mutableStateOf<MeloXPodcastProgram?>(null) }
    var loading by remember(id) { mutableStateOf(program == null) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    LaunchedEffect(id) {
        if (program != null) return@LaunchedEffect
        runCatching { client.podcastProgramDetail(id) }
            .onSuccess { program = it ?: run { error = resources.getString(R.string.artist_program_missing); null } }
            .onFailure { error = it.meloXUserMessage(resources.getString(R.string.artist_program_failed)) }
        loading = false
    }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(20.dp, 8.dp, 20.dp, MeloXBottomContentClearance)) {
        item { Header(program?.name ?: stringResource(R.string.artist_podcast_episode), onBack) }
        program?.let { value ->
            item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    MeloXAsyncImage(value.artworkUrl, value.name, contentScale = ContentScale.Crop, modifier = Modifier
                        .size(210.dp).clip(RoundedCornerShape(18.dp)))
                    Text(value.name, Modifier.padding(top = 14.dp), fontSize = 23.sp, fontWeight = FontWeight.Bold)
                    Text(value.radioName, Modifier.padding(top = 5.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f))
                    value.playbackSong?.let { song -> Action(stringResource(R.string.artist_play_episode)) { PlaybackCommands.playQueue(context, listOf(song), song.id) } }
                    value.description?.let { Text(it, Modifier.fillMaxWidth().padding(top = 12.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .62f)) }
                    Action(stringResource(R.string.artist_view_podcast)) { MeloXCollectionDetailActivity.launchPodcast(context, value.radioId) }
                }
            }
        }
        if (loading) item { CircularProgressIndicator() }
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
    }
}
@Composable private fun PodcastScreen(id: Long, onBack: () -> Unit) { val context = LocalContext.current; val resources = LocalResources.current; val app = context.applicationContext; val client = remember(app) { NeteaseUniversalSearchClient(cookieProvider = { NeteaseSessionStore.readCookie(app) }) }; val scope = rememberCoroutineScope(); var podcast by remember(id) { mutableStateOf<MeloXPodcast?>(null) }; var programs by remember(id) { mutableStateOf<List<MeloXPodcastProgram>>(emptyList()) }; var loading by remember(id) { mutableStateOf(true) }; var error by remember(id) { mutableStateOf<String?>(null) }; var subscribed by remember(id) { mutableStateOf(false) }; val podcastFallback = stringResource(R.string.artist_podcast); val playLabel = stringResource(R.string.artist_play); val subscribedLabel = stringResource(R.string.artist_subscribed); val subscribeLabel = stringResource(R.string.artist_subscribe); LaunchedEffect(id) { runCatching { client.podcastDetail(id) to client.podcastPrograms(id, limit = 100).values }.onSuccess { (p, list) -> podcast = p; subscribed = p?.subscribed == true; programs = list }.onFailure { error = it.meloXUserMessage(resources.getString(R.string.artist_podcast_failed)) }; loading = false }; BackHandler(onBack = onBack); val playable = programs.mapNotNull(MeloXPodcastProgram::playbackSong); LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(20.dp, 8.dp, 20.dp, MeloXBottomContentClearance)) { item { Header(podcast?.name ?: podcastFallback, onBack) }; podcast?.let { p -> item { Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) { MeloXAsyncImage(p.artworkUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.size(190.dp).clip(RoundedCornerShape(18.dp))); Text(p.name, Modifier.padding(top = 12.dp), fontSize = 23.sp, fontWeight = FontWeight.Bold); Row { Action(playLabel) { playable.firstOrNull()?.let { PlaybackCommands.playQueue(context, playable, it.id) } }; Action(if (subscribed) subscribedLabel else subscribeLabel) { scope.launch { runCatching { client.setPodcastSubscribed(id, !subscribed) }.onSuccess { subscribed = !subscribed }.onFailure { error = it.message } } } }; p.description?.let { Text(it, Modifier.padding(top = 10.dp)) } } } }; if (loading) item { CircularProgressIndicator() }; error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }; itemsIndexed(programs, key = { index, pr -> "program-$index-${pr.id}" }) { _, pr -> pr.playbackSong?.let { song -> Track(song, { PlaybackCommands.playQueue(context, playable, song.id) }) } ?: Text(pr.name) } } }
@Composable private fun Track(song: SearchSong, onPlay: () -> Unit, onDownload: (() -> Unit)? = null) {
    val downloadLabel = stringResource(R.string.action_download)
    Row(Modifier.fillMaxWidth().clickable(onClick = onPlay).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        MeloXAsyncImage(song.artworkUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)))
        Column(Modifier.weight(1f).padding(start = 10.dp)) { Text(song.name, maxLines = 1); Text(song.artists, fontSize = 12.sp) }
        onDownload?.let { download ->
            Box(
                Modifier.size(44.dp).clickable(role = Role.Button, onClick = download).semantics { contentDescription = downloadLabel },
                contentAlignment = Alignment.Center,
            ) { MeloXSymbolIcon(com.lladlam.melox.ui.glass.MeloXSymbol.Download, Modifier.size(20.dp), MaterialTheme.colorScheme.primary) }
        }
    }
}
@Composable private fun Action(title: String, onClick: () -> Unit) = Box(Modifier.padding(6.dp).meloXLiquidButton(shape = RoundedCornerShape(20.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp), contentAlignment = Alignment.Center) { Text(title, fontWeight = FontWeight.SemiBold, fontSize = 13.sp) }
