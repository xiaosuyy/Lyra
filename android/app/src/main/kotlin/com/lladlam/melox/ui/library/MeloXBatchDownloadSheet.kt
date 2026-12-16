package com.lladlam.melox.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lladlam.melox.R
import com.lladlam.melox.core.audio.MusicQuality
import com.lladlam.melox.core.download.DownloadQualityPreferences
import com.lladlam.melox.core.download.toProviderTier
import com.lladlam.melox.core.download.MeloXDownloadPlaylistRef
import com.lladlam.melox.core.download.MeloXDownloadStore
import com.lladlam.melox.core.download.MeloXProviderDownloadStore
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.provider.MeloXMusicProviders
import com.lladlam.melox.core.music.provider.DownloadCapability
import com.lladlam.melox.core.music.provider.PlaybackCapability
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXGlassSheet
import com.lladlam.melox.ui.glass.MeloXIosListRow
import com.lladlam.melox.ui.glass.MeloXSymbol
import com.lladlam.melox.ui.glass.MeloXSymbolIcon
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** NetEase numeric id for a song, whichever entry form built it; null otherwise. */
private fun batchNeteaseId(song: SearchSong): Long? {
    val track = song.providerTrack
    return if (track == null) {
        song.id.takeIf { it > 0L }
    } else {
        track.takeIf { it.id.sourceId.builtIn == MusicSource.Netease }
            ?.id?.value?.toLongOrNull()?.takeIf { it > 0L }
    }
}

/**
 * Selection identity: one logical song = one key, so the same NetEase song
 * arriving as a legacy row and as a providerTrack row (or duplicated inside
 * one playlist) selects, counts and enqueues exactly once.
 */
private fun batchSongKey(song: SearchSong): String {
    batchNeteaseId(song)?.let { return "netease:$it" }
    val track = song.providerTrack
    return if (track != null) {
        "${track.id.sourceId.value}:${track.id.value}"
    } else {
        "legacy:${song.id}"
    }
}

private fun batchSourceLabel(song: SearchSong): String {
    if (batchNeteaseId(song) != null) return MusicSource.Netease.displayName
    return song.providerTrack?.id?.sourceId?.displayName ?: MusicSource.Netease.displayName
}

/** Multi-selection and explicit quality gate shared by playlists, albums and rankings. */
@Composable
fun MeloXBatchDownloadSheet(
    songs: List<SearchSong>,
    sourcePlaylist: MeloXDownloadPlaylistRef? = null,
    visible: Boolean,
    onDismiss: () -> Unit,
    /** 范围说明（如当前搜索结果/全部）；null 时按全部歌曲说明。 */
    scopeLabel: String? = null,
) {
    // Stay composed (visible=false) so sheet enter/exit animations play;
    // heavy provider construction below is retained, not repeated hidden.
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val store = remember(context) { MeloXDownloadStore.get(context) }
    val providerStore = remember(context) { MeloXProviderDownloadStore.get(context) }
    // Same gate as the single-song menu: a provider with a playback resolver
    // can download what it can play; batch must not silently filter those out.
    var retainedDownloadable by remember { mutableStateOf<List<SearchSong>>(emptyList()) }
    val downloadableSongs = remember(songs, visible) {
        if (!visible) return@remember retainedDownloadable
        val providers = MeloXMusicProviders.create(context)
        songs.filter { song ->
            if (batchNeteaseId(song) != null) return@filter true
            // 无 provider 背书且无网易云正 id 的合成行下载不了，不能计入可选。
            val track = song.providerTrack ?: return@filter false
            if (track.id.sourceId.builtIn == MusicSource.Local) return@filter false
            val provider = providers[track.id.sourceId] ?: return@filter false
            // Same gate as the single-song menu: declared Download
            // capability (Spotify deliberately omits it and must not be
            // batch-downloaded via cross-source substitution), or the
            // Qishui playback-resolution path.
            (provider is DownloadCapability &&
                provider.supports(com.lladlam.melox.core.music.provider.MusicCapability.Download)) ||
                (provider is PlaybackCapability && provider !is DownloadCapability &&
                    track.id.sourceId.builtIn == MusicSource.Qishui)
        }.also { retainedDownloadable = it }
    }
    val unsupportedCount = songs.size - downloadableSongs.size
    // Per-song (unique key) state; duplicate rows share it. Read live from
    // the stores' snapshot collections on every recomposition (not cached in
    // remember): downloads finishing/progressing while the sheet is open
    // must update rows, counts and selectability immediately.
    val downloadedNeteaseIds = store.downloads.mapTo(HashSet()) { it.song.id }
    val downloadedProviderKeys = providerStore.downloads
        .mapTo(HashSet()) { "${it.track.id.sourceId.value}:${it.track.id.value}" }
    val downloadedKeys = downloadableSongs.filter { song ->
        val neteaseId = batchNeteaseId(song)
        if (neteaseId != null) {
            neteaseId in downloadedNeteaseIds
        } else {
            song.providerTrack?.let {
                "${it.id.sourceId.value}:${it.id.value}" in downloadedProviderKeys
            } ?: false
        }
    }.map(::batchSongKey).toSet()
    val activeKeys = downloadableSongs.filter { song ->
        val neteaseId = batchNeteaseId(song)
        if (neteaseId != null) {
            store.activeDownloads[neteaseId] != null || store.pausedDownloads[neteaseId] != null
        } else {
            song.providerTrack?.let { providerStore.isDownloading(it.id) } ?: false
        }
    }.map(::batchSongKey).toSet()
    val queuedKeys = downloadableSongs.filter { song ->
        batchNeteaseId(song)?.let { store.activeDownloads[it]?.queued == true } ?: false
    }.map(::batchSongKey).toSet()
    // Live per-song progress fraction (null = unknown size), for row labels.
    val progressByKey = downloadableSongs.mapNotNull { song ->
        val neteaseId = batchNeteaseId(song)
        val fraction = if (neteaseId != null) {
            store.activeDownloads[neteaseId]?.fractionCompleted
                ?: store.pausedDownloads[neteaseId]?.fractionCompleted
        } else {
            song.providerTrack?.let { track ->
                providerStore.downloadProgress["${track.id.sourceId.value}:${track.id.value}"]
                    ?.takeIf { it in 0f..1f }
            }
        }
        fraction?.let { batchSongKey(song) to it }
    }.toMap()
    val downloadableUniqueCount = remember(downloadableSongs) {
        downloadableSongs.map(::batchSongKey).toSet().size
    }
    val selectableKeys = downloadableSongs.map(::batchSongKey).toSet() - downloadedKeys - activeKeys
    var selectedKeys by remember(downloadableSongs) { mutableStateOf(selectableKeys) }
    // Songs that finished/started while open drop out of the selection so
    // the header/button counts never include already-handled songs.
    val effectiveSelectedKeys = selectedKeys intersect selectableKeys
    var quality by remember { mutableStateOf(DownloadQualityPreferences.read(context)) }
    var enqueuedCount by remember(downloadableSongs) { mutableStateOf<Int?>(null) }
    // Header count and button count are the same number: unique selected songs.
    val selectedUniqueSongs = downloadableSongs.distinctBy(::batchSongKey)
        .filter { batchSongKey(it) in effectiveSelectedKeys }

    MeloXGlassSheet(
        visible = visible,
        onDismiss = onDismiss,
        modifier = Modifier.fillMaxHeight(.88f),
    ) {
        Column(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 18.dp, vertical = 18.dp)) {
            Text(stringResource(R.string.download_options), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .58f), fontSize = 13.sp)
            Text(stringResource(R.string.download_batch), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 3.dp))
            Text(
                stringResource(R.string.download_batch_hint),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .52f),
                modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
            )
            Text(
                (scopeLabel ?: "全部 ${songs.size} 首") +
                    if (songs.size != downloadableUniqueCount + unsupportedCount) {
                        " · 重复歌曲按一首计"
                    } else {
                        ""
                    },
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .52f),
                fontSize = 13.sp,
                modifier = Modifier.padding(bottom = 12.dp),
            )
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    Text(stringResource(R.string.player_quality_title), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .58f), fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
                    // Directly on the sheet glass — no inner card layer.
                    // The choice persists via DownloadQualityPreferences and is
                    // the same pref single-song downloads read.
                    MusicQuality.entries.forEachIndexed { index, option ->
                        MeloXIosListRow(
                            title = option.title,
                            leading = { MeloXSymbolIcon(MeloXSymbol.MusicNote, Modifier.size(21.dp), MaterialTheme.colorScheme.onSurface, iconSize = 20.sp) },
                            trailing = { if (quality == option) MeloXSymbolIcon(MeloXSymbol.Check, Modifier.size(18.dp), MaterialTheme.colorScheme.primary, iconSize = 16.sp) },
                            showTopSeparator = index > 0,
                            onClick = {
                                quality = option
                                DownloadQualityPreferences.write(context, option)
                            },
                        )
                    }
                    if (unsupportedCount > 0) {
                        Text(
                            "$unsupportedCount 首不支持下载，已自动跳过",
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .52f),
                            fontSize = 13.sp,
                            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                        )
                    }
                    if (downloadableSongs.isEmpty()) {
                        Text(
                            if (songs.isEmpty()) {
                                "歌单为空，没有可下载的歌曲"
                            } else {
                                "没有可下载的歌曲（${songs.size} 首均不支持下载）"
                            },
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .52f),
                            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                        )
                    } else if (selectableKeys.isEmpty()) {
                        Text(
                            "可下载的歌曲都已下载或正在下载",
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .52f),
                            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                        )
                    }
                    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.download_song_progress, selectedUniqueSongs.size, downloadableUniqueCount), fontWeight = FontWeight.SemiBold)
                        Text(
                            if (effectiveSelectedKeys == selectableKeys && selectableKeys.isNotEmpty()) stringResource(R.string.library_deselect_all) else stringResource(R.string.library_select_all),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clickable(
                                enabled = enqueuedCount == null && selectableKeys.isNotEmpty(),
                            ) {
                                selectedKeys = if (effectiveSelectedKeys == selectableKeys) emptySet() else selectableKeys
                            },
                        )
                    }
                }
                itemsIndexed(downloadableSongs, key = { index, song -> "download-$index-${song.id}" }) { _, song ->
                    val key = batchSongKey(song)
                    val downloaded = key in downloadedKeys
                    val active = key in activeKeys
                    val selected = key in effectiveSelectedKeys
                    val progress = progressByKey[key]
                    val stateLabel = when {
                        downloaded -> "已下载"
                        key in queuedKeys -> "排队中"
                        active && progress != null -> "下载中 ${(progress * 100).toInt()}%"
                        active -> "下载中"
                        else -> null
                    }
                    MeloXIosListRow(
                        title = song.name,
                        subtitle = listOfNotNull(
                            song.artists.takeIf(String::isNotBlank),
                            batchSourceLabel(song),
                            stateLabel,
                        ).joinToString(" · "),
                        leading = { MeloXSymbolIcon(MeloXSymbol.Download, Modifier.size(21.dp), MaterialTheme.colorScheme.onSurface, iconSize = 20.sp) },
                        trailing = {
                            Text(
                                when {
                                    downloaded -> "已下载"
                                    active && progress != null -> "${(progress * 100).toInt()}%"
                                    active -> "…"
                                    selected -> "✓"
                                    else -> "○"
                                },
                                color = MaterialTheme.colorScheme.primary,
                            )
                        },
                        onClick = {
                            if (!downloaded && !active && enqueuedCount == null) {
                                selectedKeys = if (selected) selectedKeys - key else selectedKeys + key
                            }
                        },
                    )
                }
            }
            enqueuedCount?.let { count ->
                Text(
                    "已加入下载队列 $count 首",
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MeloXGlassButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    enabled = enqueuedCount == null,
                    style = MeloXGlassButtonStyle.Bordered,
                ) { Text(stringResource(R.string.action_cancel)) }
                MeloXGlassButton(
                    onClick = {
                        // Route by source: NetEase songs always go to the NetEase
                        // store (one store per song), others to the provider store.
                        selectedUniqueSongs.forEach { song ->
                            val neteaseId = batchNeteaseId(song)
                            val track = song.providerTrack
                            when {
                                neteaseId != null ->
                                    store.start(song.copy(id = neteaseId), quality, sourcePlaylist)
                                track != null ->
                                    providerStore.start(track, quality.toProviderTier())
                                else -> store.start(song, quality, sourcePlaylist)
                            }
                        }
                        // Feedback first, then close — never a silent dismiss.
                        enqueuedCount = selectedUniqueSongs.size
                        scope.launch {
                            delay(700)
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = selectedUniqueSongs.isNotEmpty() && enqueuedCount == null,
                    style = MeloXGlassButtonStyle.BorderedProminent,
                ) { Text(stringResource(R.string.download_count, selectedUniqueSongs.size)) }
            }
        }
    }
}
