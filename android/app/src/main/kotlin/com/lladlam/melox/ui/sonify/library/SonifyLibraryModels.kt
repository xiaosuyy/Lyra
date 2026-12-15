/*
 * Sonify library navigation/data models, MeloX-specific.
 *
 * These are presentation-only adapters over MeloX data:
 *   SearchSong / NeteasePlaylistSummary / MeloXAlbumSummary / MusicAlbumSummary
 *   / MusicArtistSummary.
 * No Sonify KugouRepository, DiscoveryObject, MusicLibrary or SettingsLibrary
 * objects are imported.
 */
package com.lladlam.melox.ui.sonify.library

import com.lladlam.melox.core.library.NeteasePlaylistSummary
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.network.MeloXAlbumSummary

internal data class SonifyAlbumTarget(
    val title: String,
    val artistText: String,
    val artworkUrl: String?,
    val neteaseAlbumId: Long? = null,
    val providerAlbum: MusicAlbumSummary? = null,
    val localSongs: List<SearchSong> = emptyList(),
    val trackCount: Int = localSongs.size,
)

internal data class SonifyAlbumData(
    val title: String,
    val artistText: String,
    val artworkUrl: String?,
    val description: String?,
    val songs: List<SearchSong>,
    val trackNumbers: List<Int?> = emptyList(),
    val subscribed: Boolean? = null,
)

internal data class SonifyArtistData(
    val artist: com.lladlam.melox.core.network.MeloXArtistDetail,
    val allSongs: List<SearchSong>,
    val canFollow: Boolean,
    /** provider 专辑：artist.albums 里的条目 id 是此 map 的键（负哈希），点击时还原。 */
    val providerAlbums: Map<Long, com.lladlam.melox.core.music.model.MusicAlbumSummary> =
        emptyMap(),
    /** 同名/仅名字匹配等身份不确定性说明；非空时必须展示，不能静默当作本人。 */
    val identityNotice: String? = null,
)

internal data class SonifyPlaylistData(
    val name: String,
    val artworkUrl: String?,
    val description: String?,
    val songs: List<SearchSong>,
    val trackCount: Int = songs.size,
    val creatorName: String? = null,
    val subscribed: Boolean? = null,
)

internal data class SonifyAlbumCard(
    val title: String,
    val artistText: String,
    val artworkUrl: String?,
    val songCount: Int,
    val target: SonifyAlbumTarget,
)

internal data class SonifyArtistTarget(
    val name: String,
    val artworkUrl: String? = null,
    val neteaseArtistId: Long? = null,
    val providerArtist: MusicArtistSummary? = null,
    /** WebDAV 同步落库的来源标识（neteaseArtist/tencentArtist/…），用于跨平台匹配真实艺人档案。 */
    val syncSource: String? = null,
    /** 同步库里的平台艺人 id；有 id 时按 id 匹配，绝不退回同名猜测。 */
    val syncResourceId: String? = null,
)

internal data class SonifyLocalAlbum(
    val name: String,
    val artistText: String,
    val artworkUrl: String?,
    val songs: List<SearchSong>,
)

internal data class SonifyLocalArtist(
    val name: String,
    val artworkUrl: String?,
    val songs: List<SearchSong>,
    val neteaseArtistId: Long? = null,
)

internal data class SonifyPlaylistTarget(
    val summary: NeteasePlaylistSummary,
    val providedSongs: List<SearchSong>? = null,
    val isLikedSongs: Boolean = false,
    /** 自建本地歌单的仓库 id（UUID）；非空表示可重命名/删除。 */
    val localPlaylistKey: String? = null,
    /**
     * WebDAV 云端歌单 id（正数，与网易云歌单 id 同域，必须显式区分）；
     * 非空表示云端镜像歌单，可经 WebDavCloudPlaylistsStore 改名/删除/删歌，
     * 绝不能把 summary.id 当网易云歌单 id 请求订阅/心动/分析接口。
     */
    val cloudPlaylistId: Long? = null,
    /** 域徽标文案（本地/云端/WebDAV/平台名）；null 时按字段推导。 */
    val domainLabel: String? = null,
) {
    /** 列表行域徽标：本地 / 云端 · WebDAV / 平台名 / 网易云。 */
    val resolvedDomainLabel: String
        get() = domainLabel ?: when {
            cloudPlaylistId != null -> "云端 · WebDAV"
            localPlaylistKey != null -> "本地"
            isLikedSongs -> "本地"
            summary.isMeloXLocal -> "本地"
            summary.providerPlaylist != null ->
                summary.providerPlaylist.id.sourceId.displayName
            else -> "网易云"
        }

    val isCloudPlaylist: Boolean get() = cloudPlaylistId != null
    val isLocalPlaylist: Boolean get() = localPlaylistKey != null

    /** 真·网易云在线歌单（可走网易云订阅/删除接口）。 */
    val isNeteaseOnlinePlaylist: Boolean
        get() = cloudPlaylistId == null && localPlaylistKey == null &&
            !summary.isMeloXLocal && summary.providerPlaylist == null && summary.id > 0L
}

internal sealed interface SonifyLibraryRoute {
    data object Hub : SonifyLibraryRoute

    data object DailyRecommendations : SonifyLibraryRoute
    data object CollectedAlbums : SonifyLibraryRoute
    data class Album(val target: SonifyAlbumTarget) : SonifyLibraryRoute
    data object OnlineArtists : SonifyLibraryRoute
    data object LibraryArtists : SonifyLibraryRoute
    data class Artist(val target: SonifyArtistTarget) : SonifyLibraryRoute
    data object Playlists : SonifyLibraryRoute
    data object OnlinePlaylists : SonifyLibraryRoute
    data object LocalSongs : SonifyLibraryRoute
    data object RecentSongs : SonifyLibraryRoute
    data object DownloadProgress : SonifyLibraryRoute
    data class Playlist(val target: SonifyPlaylistTarget) : SonifyLibraryRoute
}

/** 稳定页面标识：只随真正换页变化，内容字段原地更新时不触发转场动画。 */
internal val SonifyLibraryRoute.contentKey: String
    get() = when (this) {
        SonifyLibraryRoute.Hub -> "hub"
        SonifyLibraryRoute.DailyRecommendations -> "daily"
        SonifyLibraryRoute.CollectedAlbums -> "collected-albums"
        is SonifyLibraryRoute.Album -> when {
            target.neteaseAlbumId != null -> "album:netease:${target.neteaseAlbumId}"
            target.providerAlbum != null ->
                "album:${target.providerAlbum.id.sourceId.value}:${target.providerAlbum.id.value}"
            else -> "album:local:${target.title}|${target.artistText}"
        }
        SonifyLibraryRoute.OnlineArtists -> "online-artists"
        SonifyLibraryRoute.LibraryArtists -> "library-artists"
        is SonifyLibraryRoute.Artist -> when {
            target.providerArtist != null ->
                "artist:${target.providerArtist.id.sourceId.value}:${target.providerArtist.id.value}"
            target.neteaseArtistId != null -> "artist:netease:${target.neteaseArtistId}"
            else -> "artist:sync:${target.syncSource.orEmpty()}:${target.syncResourceId ?: target.name}"
        }
        SonifyLibraryRoute.Playlists -> "playlists"
        SonifyLibraryRoute.OnlinePlaylists -> "online-playlists"
        SonifyLibraryRoute.LocalSongs -> "local-songs"
        SonifyLibraryRoute.RecentSongs -> "recent-songs"
        SonifyLibraryRoute.DownloadProgress -> "download-progress"
        is SonifyLibraryRoute.Playlist -> when {
            target.cloudPlaylistId != null -> "playlist:cloud:${target.cloudPlaylistId}"
            target.localPlaylistKey != null -> "playlist:local:${target.localPlaylistKey}"
            target.summary.providerPlaylist != null ->
                "playlist:${target.summary.providerPlaylist.id.sourceId.value}:" +
                    target.summary.providerPlaylist.id.value
            target.summary.isMeloXLocal -> "playlist:local-favorites:${target.summary.id}"
            else -> "playlist:netease:${target.summary.id}"
        }
    }

private fun Long?.orEmpty(): String = this?.toString().orEmpty()

internal fun MeloXAlbumSummary.asSonifyTarget(): SonifyAlbumTarget = SonifyAlbumTarget(
    title = name,
    artistText = artistText,
    artworkUrl = artworkUrl,
    neteaseAlbumId = id,
)

internal fun MusicAlbumSummary.asSonifyTarget(): SonifyAlbumTarget = SonifyAlbumTarget(
    title = title,
    artistText = artists.joinToString(" / ") { it.name }.ifBlank { "未知歌手" },
    artworkUrl = artworkUrl,
    providerAlbum = this,
    trackCount = trackCount?.toInt() ?: 0,
)

internal fun MusicArtistSummary.asSonifyTarget(): SonifyArtistTarget = SonifyArtistTarget(
    name = name,
    artworkUrl = artworkUrl,
    providerArtist = this,
)
