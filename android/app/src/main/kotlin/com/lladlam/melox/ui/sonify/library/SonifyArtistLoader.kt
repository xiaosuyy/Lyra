/*
 * Sonify artist detail loader (GPL-3.0), adapted for MeloX.
 *
 * Shared by the library host (关注艺人列表) and the generic artist activity
 * (播放页其它音源歌的「去歌手主页」)，保证两条入口的详情数据一致。
 */
package com.lladlam.melox.ui.sonify.library

import com.lladlam.melox.core.music.model.MusicArtistSummary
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
        return@runCatching SonifyArtistData(
            artist = MeloXArtistDetail(
                id = summary.id.value.hashCode().toLong(),
                name = detail.summary.name,
                artworkUrl = detail.summary.artworkUrl,
                coverUrl = detail.summary.artworkUrl,
                aliases = emptyList(),
                description = detail.summary.description,
                musicSize = detail.totalTracks?.toInt() ?: songs.size,
                albumSize = detail.summary.albumCount?.toInt() ?: 0,
                mvSize = 0,
                followed = followedInSyncStore,
                hotSongs = songs.take(20),
                albums = emptyList(),
            ),
            allSongs = songs,
            canFollow = true,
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
        val match = summaries.firstOrNull { it.name.equals(target.name, ignoreCase = true) }
            ?: summaries.firstOrNull()
        val capability = provider as? ArtistCapability
        android.util.Log.i(
            "LyraArtistDebug",
            "generic artist '${target.name}' source=$providerSource provider=${provider != null} " +
                "catalog=${catalog != null} results=${summaries.size} match=${match?.name ?: "none"}",
        )
        if (match != null && capability != null) {
            val detail = withContext(Dispatchers.IO) { capability.loadAllArtistTracks(match) }
            val songs = detail.tracks.map(MeloXLegacyUiBridge::track)
            return@runCatching SonifyArtistData(
                artist = MeloXArtistDetail(
                    id = match.id.value.hashCode().toLong(),
                    name = detail.summary.name,
                    artworkUrl = detail.summary.artworkUrl,
                    coverUrl = detail.summary.artworkUrl,
                    aliases = emptyList(),
                    description = detail.summary.description,
                    musicSize = detail.totalTracks?.toInt() ?: songs.size,
                    albumSize = detail.summary.albumCount?.toInt() ?: 0,
                    mvSize = 0,
                    followed = followedInSyncStore,
                    hotSongs = songs.take(20),
                    albums = emptyList(),
                ),
                allSongs = songs,
                canFollow = true,
            )
        }
    }
    // 无对应音源或匹配失败：显示名字与头像的空态详情，不当作错误。
    SonifyArtistData(
        artist = MeloXArtistDetail(
            id = target.name.hashCode().toLong(),
            name = target.name,
            artworkUrl = target.artworkUrl,
            coverUrl = target.artworkUrl,
            aliases = emptyList(),
            description = "未能从该音源匹配到这位艺人的在线档案（音源未配置或搜索无结果）",
            musicSize = 0,
            albumSize = 0,
            mvSize = 0,
            followed = followedInSyncStore,
            hotSongs = emptyList(),
            albums = emptyList(),
        ),
        allSongs = emptyList(),
        canFollow = true,
    )
}
