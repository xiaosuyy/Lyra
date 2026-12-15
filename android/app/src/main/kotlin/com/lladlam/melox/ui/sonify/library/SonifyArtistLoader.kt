/*
 * Sonify artist detail loader (GPL-3.0), adapted for MeloX.
 *
 * Shared by the library host (关注艺人列表) and the generic artist activity
 * (播放页其它音源歌的「去歌手主页」)，保证两条入口的详情数据一致。
 */
package com.lladlam.melox.ui.sonify.library

import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.network.MeloXAlbumSummary
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.provider.ArtistCapability
import com.lladlam.melox.core.music.provider.CatalogSearchCapability
import com.lladlam.melox.core.music.provider.MeloXLegacyUiBridge
import com.lladlam.melox.core.music.provider.MeloXMusicProviders
import com.lladlam.melox.core.music.provider.loadAllArtistTracks
import com.lladlam.melox.core.network.MeloXArtistDetail
import com.lladlam.melox.core.network.NeteaseCollectionDetailsClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 同步艺人来源标识 -> MeloX 音源（用于跨平台匹配真实艺人档案）。 */
internal fun syncArtistSource(sourceValue: String): MusicSource? {
    // WebDAV 关注库的来源标识（"neteaseArtist"/"tencentArtist"/…）优先。
    when {
        sourceValue.equals("neteaseArtist", ignoreCase = true) -> return MusicSource.Netease
        sourceValue.equals("tencentArtist", ignoreCase = true) ||
            sourceValue.equals("qqMusicArtist", ignoreCase = true) -> return MusicSource.QQMusic
        sourceValue.equals("kugouArtist", ignoreCase = true) -> return MusicSource.Kugou
        sourceValue.equals("kugouLiteArtist", ignoreCase = true) -> return MusicSource.KugouLite
        sourceValue.equals("kuwoArtist", ignoreCase = true) -> return MusicSource.Kuwo
        sourceValue.equals("ytmArtist", ignoreCase = true) ||
            sourceValue.equals("youtubeMusicArtist", ignoreCase = true) -> return MusicSource.YouTubeMusic
        sourceValue.equals("spotifyArtist", ignoreCase = true) -> return MusicSource.Spotify
        sourceValue.equals("bilibiliArtist", ignoreCase = true) -> return MusicSource.Bilibili
        sourceValue.equals("appleMusicArtist", ignoreCase = true) -> return MusicSource.AppleMusic
    }
    // 播放页通用入口直接传音源存储名（"qq_music"/"kugou"/…）。必须**精确匹配**：
    // fromStorageValue 对未知值兜底返回 Netease（曾把 tencentArtist 错配到网易云，
    // 网易云 provider 又没有搜索目录能力 → 详情永远 0）。
    val source = MusicSource.entries.firstOrNull {
        it.storageValue.equals(sourceValue, ignoreCase = true)
    }
    return source?.takeIf { it != MusicSource.Local }
}

internal suspend fun loadSonifyArtist(
    context: android.content.Context,
    target: SonifyArtistTarget,
    detailsClient: NeteaseCollectionDetailsClient,
    artistCapability: ArtistCapability?,
    /** 同步/手动关注库里已有同名艺人：任一平台关注过就显示已关注，避免跨平台重复。 */
    followedInSyncStore: Boolean = false,
): Result<SonifyArtistData> = runCatching {
    val neteaseId = target.neteaseArtistId
    if (neteaseId != null) {
        // 所有网络调用统一进 IO：provider 客户端（QQMusicCatalogClient 等）是同步
        // OkHttp execute，直接跑在 Compose 调度器上会抛 NetworkOnMainThreadException
        //（艺人详情曾因此永远 0）。
        val artist = withContext(Dispatchers.IO) { detailsClient.artistDetail(neteaseId) }
        val songs = buildList {
            var offset = 0
            while (offset < 500) {
                val page = withContext(Dispatchers.IO) { detailsClient.artistSongs(neteaseId, 100, offset) }
                if (page.isEmpty()) break
                addAll(page)
                if (page.size < 100) break
                offset += page.size
            }
        }
        val allSongs = if (songs.isNotEmpty()) songs else artist.hotSongs
        return@runCatching SonifyArtistData(
            artist = artist.copy(followed = artist.followed == true || followedInSyncStore),
            allSongs = allSongs,
            canFollow = true,
        )
    }
    val summary = target.providerArtist
    if (summary != null) {
        val capability = artistCapability ?: error("这个音源没有歌手详情能力")
        val detail = withContext(Dispatchers.IO) { capability.loadAllArtistTracks(summary) }
        val songs = detail.tracks.map(MeloXLegacyUiBridge::track)
        val providerAlbums = deriveProviderAlbums(detail.tracks, detail.summary.name)
        return@runCatching SonifyArtistData(
            artist = MeloXArtistDetail(
                id = summary.id.value.hashCode().toLong(),
                name = detail.summary.name,
                artworkUrl = detail.summary.artworkUrl,
                coverUrl = detail.summary.artworkUrl,
                aliases = emptyList(),
                description = detail.summary.description,
                musicSize = detail.totalTracks?.toInt() ?: songs.size,
                albumSize = detail.summary.albumCount?.toInt()?.takeIf { it > 0 } ?: providerAlbums.size,
                mvSize = 0,
                followed = followedInSyncStore,
                hotSongs = songs.take(20),
                albums = providerAlbums.keys.map { key ->
                    val album = providerAlbums.getValue(key)
                    MeloXAlbumSummary(key, album.title, album.artworkUrl, detail.summary.name, null)
                },
            ),
            allSongs = songs,
            canFollow = true,
            providerAlbums = providerAlbums,
        )
    }
    // WebDAV 同步/手动添加的艺人：按来源标识找到对应音源，用平台搜索匹配真实
    // 艺人档案后走该平台的详情（热门歌曲/专辑），不再全是 0；匹配失败保持空态。
    val providerSource = syncArtistSource(target.syncSource.orEmpty())
    if (providerSource != null) {
        val provider = runCatching {
            MeloXMusicProviders.create(context)[providerSource]
        }.getOrNull()
        val catalog = provider as? CatalogSearchCapability
        val summaries: List<MusicArtistSummary> = if (catalog != null) {
            try {
                withContext(Dispatchers.IO) { catalog.searchArtists(target.name).items }
            } catch (error: Exception) {
                android.util.Log.i("LyraArtistDebug", "search '${target.name}' on $providerSource failed", error)
                emptyList()
            }
        } else {
            emptyList()
        }
        // 身份匹配：有平台 id 按 id；否则只认精确同名，且同名多位时不猜
        // （此前 firstOrNull 会把搜索第一名、甚至不同名的人当成本人）。
        val resourceId = target.syncResourceId?.takeIf(String::isNotBlank)
        val exactNameMatches = summaries.filter { it.name.equals(target.name, ignoreCase = true) }
        val match = if (resourceId != null) {
            summaries.firstOrNull { it.id.value == resourceId }
        } else {
            exactNameMatches.singleOrNull()
        }
        val identityNotice = when {
            match != null && resourceId == null ->
                "仅按名字匹配到该艺人档案，未经平台 id 核实；同名艺人可能不是同一人。"
            match == null && resourceId == null && exactNameMatches.size > 1 ->
                "该音源有 ${exactNameMatches.size} 位同名艺人「${target.name}」，无法仅凭名字确定是哪一位，已不自动匹配。"
            match == null && resourceId != null ->
                "未能按平台 id 匹配到该艺人档案，已不按同名猜测。"
            else -> null
        }
        val capability = provider as? ArtistCapability
        android.util.Log.i(
            "LyraArtistDebug",
            "generic artist '${target.name}' source=$providerSource provider=${provider != null} " +
                "catalog=${catalog != null} results=${summaries.size} match=${match?.name ?: "none"}",
        )
        if (match != null && capability != null) {
            val detail = withContext(Dispatchers.IO) { capability.loadAllArtistTracks(match) }
            val songs = detail.tracks.map(MeloXLegacyUiBridge::track)
            val providerAlbums = deriveProviderAlbums(detail.tracks, detail.summary.name)
            return@runCatching SonifyArtistData(
                artist = MeloXArtistDetail(
                    id = match.id.value.hashCode().toLong(),
                    name = detail.summary.name,
                    artworkUrl = detail.summary.artworkUrl,
                    coverUrl = detail.summary.artworkUrl,
                    aliases = emptyList(),
                    description = listOfNotNull(identityNotice, detail.summary.description)
                        .joinToString("\n").ifBlank { null },
                    musicSize = detail.totalTracks?.toInt() ?: songs.size,
                    albumSize = detail.summary.albumCount?.toInt()?.takeIf { it > 0 } ?: providerAlbums.size,
                    mvSize = 0,
                    followed = followedInSyncStore,
                    hotSongs = songs.take(20),
                    albums = providerAlbums.keys.map { key ->
                        val album = providerAlbums.getValue(key)
                        MeloXAlbumSummary(key, album.title, album.artworkUrl, detail.summary.name, null)
                    },
                ),
                allSongs = songs,
                canFollow = true,
                providerAlbums = providerAlbums,
                identityNotice = identityNotice,
            )
        }
        if (match != null && capability == null) {
            return@runCatching SonifyArtistData(
                artist = MeloXArtistDetail(
                    id = match.id.value.hashCode().toLong(),
                    name = match.name,
                    artworkUrl = match.artworkUrl ?: target.artworkUrl,
                    coverUrl = match.artworkUrl ?: target.artworkUrl,
                    aliases = emptyList(),
                    description = listOfNotNull(identityNotice, "该音源没有歌手详情能力")
                        .joinToString("\n"),
                    musicSize = 0,
                    albumSize = 0,
                    mvSize = 0,
                    followed = followedInSyncStore,
                    hotSongs = emptyList(),
                    albums = emptyList(),
                ),
                allSongs = emptyList(),
                canFollow = false,
                identityNotice = identityNotice,
            )
        }
        if (identityNotice != null) {
            // 同名多位/ id 对不上：空态说明原因，且不给关注入口——否则关注
            // 只会按名字落本地，静默关注到可能错误的人。
            return@runCatching SonifyArtistData(
                artist = MeloXArtistDetail(
                    id = target.name.hashCode().toLong(),
                    name = target.name,
                    artworkUrl = target.artworkUrl,
                    coverUrl = target.artworkUrl,
                    aliases = emptyList(),
                    description = identityNotice,
                    musicSize = 0,
                    albumSize = 0,
                    mvSize = 0,
                    followed = followedInSyncStore,
                    hotSongs = emptyList(),
                    albums = emptyList(),
                ),
                allSongs = emptyList(),
                canFollow = false,
                identityNotice = identityNotice,
            )
        }
    }
    // 无对应音源或匹配失败：显示名字与头像的空态详情，不当作错误。
    // 身份未核实 ⇒ 不给关注入口，避免静默的仅本地按名关注。
    SonifyArtistData(
        artist = MeloXArtistDetail(
            id = target.name.hashCode().toLong(),
            name = target.name,
            artworkUrl = target.artworkUrl,
            coverUrl = target.artworkUrl,
            aliases = emptyList(),
            description = "未能从该音源匹配到这位艺人的在线档案（音源未配置或搜索无结果），身份未核实，暂不能关注",
            musicSize = 0,
            albumSize = 0,
            mvSize = 0,
            followed = followedInSyncStore,
            hotSongs = emptyList(),
            albums = emptyList(),
        ),
        allSongs = emptyList(),
        canFollow = false,
        identityNotice = "身份未核实",
    )
}

/**
 * 从艺人曲目的 album 引用派生专辑列表（Jellyfin/Kugou 等 provider 详情
 * 不直接给 albums）。键是负哈希，仅作 UI 关联，点击时还原 MusicAlbumSummary，
 * 绝不把哈希当网易云专辑 id 用。
 */
private fun deriveProviderAlbums(
    tracks: List<MusicTrack>,
    artistName: String,
): Map<Long, MusicAlbumSummary> {
    val albums = LinkedHashMap<Long, MusicAlbumSummary>()
    tracks.forEach { track ->
        val ref = track.album ?: return@forEach
        val albumId = ref.id ?: return@forEach
        val key = "${albumId.sourceId.value}:${albumId.value}".hashCode().toLong()
            .let { if (it >= 0L) -it - 1L else it }
        val existing = albums[key]
        albums[key] = MusicAlbumSummary(
            id = albumId,
            title = ref.name,
            artworkUrl = ref.artworkUrl ?: track.artworkUrl,
            artists = listOf(MusicArtistRef(name = artistName)),
            trackCount = (existing?.trackCount ?: 0L) + 1L,
        )
    }
    return albums
}
