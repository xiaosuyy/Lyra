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
)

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
        is SonifyLibraryRoute.Album ->
            "album:${target.neteaseAlbumId ?: target.providerAlbum?.id?.value ?: "${target.title}|${target.artistText}"}"
        SonifyLibraryRoute.OnlineArtists -> "online-artists"
        SonifyLibraryRoute.LibraryArtists -> "library-artists"
        is SonifyLibraryRoute.Artist ->
            "artist:${target.providerArtist?.id?.value ?: target.name}|${target.neteaseArtistId.orEmpty()}"
        SonifyLibraryRoute.Playlists -> "playlists"
        SonifyLibraryRoute.OnlinePlaylists -> "online-playlists"
        SonifyLibraryRoute.LocalSongs -> "local-songs"
        SonifyLibraryRoute.RecentSongs -> "recent-songs"
        SonifyLibraryRoute.DownloadProgress -> "download-progress"
        is SonifyLibraryRoute.Playlist ->
            "playlist:${target.localPlaylistKey ?: target.summary.id}"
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
