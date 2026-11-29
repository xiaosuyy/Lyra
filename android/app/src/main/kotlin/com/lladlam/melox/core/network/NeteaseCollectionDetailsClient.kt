package com.lladlam.melox.core.network

import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

data class MeloXAlbumSummary(
    val id: Long,
    val name: String,
    val artworkUrl: String?,
    val artistText: String,
    val type: String?,
    val releaseDate: String? = null,
)

data class MeloXAlbumDetail(
    val album: MeloXAlbumSummary,
    val description: String?,
    val songs: List<SearchSong>,
    val subscribed: Boolean?,
)

data class MeloXArtistDetail(
    val id: Long,
    val name: String,
    val artworkUrl: String?,
    val coverUrl: String?,
    val aliases: List<String>,
    val description: String?,
    val musicSize: Int,
    val albumSize: Int,
    val mvSize: Int,
    val followed: Boolean?,
    val hotSongs: List<SearchSong>,
    val albums: List<MeloXAlbumSummary>,
)

class NeteaseCollectionDetailsClient(
    cookieProvider: () -> String,
    httpClient: OkHttpClient = MeloXHttpClient.shared,
) {
    private val cookieProvider = cookieProvider
    private val httpClient = httpClient
    private val eapi = NeteaseAuthenticatedEapi(cookieProvider, httpClient)
    private val weapi = NeteaseAuthenticatedWeapi(cookieProvider, httpClient)

    private companion object {
        /** `/api/mine/rn/resource/list` 的 pageType：3 = 收藏专辑。 */
        const val ALBUM_PAGE_TYPE = "3"
    }

    suspend fun albumDetail(id: Long): MeloXAlbumDetail = withContext(Dispatchers.IO) {
        val logged = NeteaseSessionStore.containsMusicU(cookieProvider())
        val response = eapi.post("/api/v1/album/$id", authenticated = logged)
        val value = response.optJSONObject("album") ?: throw IOException("网易云没有返回专辑信息")
        val album = parseAlbum(value) ?: throw IOException("无法解析专辑")
        val songs = parseSongs(response.optJSONArray("songs"))
        val subscribed = if (logged) runCatching {
            val data = JSONObject().put("id", id)
            val dynamic = try {
                weapi.post("/api/album/detail/dynamic", data)
            } catch (error: IOException) {
                if (!error.message.orEmpty().contains("空响应")) throw error
                eapi.post("/api/album/detail/dynamic", data)
            }
            dynamic.optBoolean("isSub", false)
        }.getOrNull() else null
        MeloXAlbumDetail(
            album = album,
            description = value.optString("description").takeIf(String::isNotBlank)
                ?: value.optString("briefDesc").takeIf(String::isNotBlank),
            songs = songs,
            subscribed = subscribed,
        )
    }

    suspend fun setAlbumSubscribed(id: Long, subscribed: Boolean) = withContext(Dispatchers.IO) {
        val path = if (subscribed) "/api/album/sub" else "/api/album/unsub"
        val data = JSONObject().put("id", id)
        try {
            weapi.post(path, data)
        } catch (error: IOException) {
            if (!error.message.orEmpty().contains("空响应")) throw error
            eapi.post(path, data)
        }
        Unit
    }

    suspend fun artistDetail(id: Long): MeloXArtistDetail = withContext(Dispatchers.IO) {
        val logged = NeteaseSessionStore.containsMusicU(cookieProvider())
        val songsResponse = eapi.post("/api/v1/artist/$id", authenticated = logged)
        val legacyArtist = songsResponse.optJSONObject("artist")
            ?: throw IOException("网易云没有返回歌手信息")
        val headData = runCatching {
            eapi.post(
                "/api/artist/head/info/get",
                JSONObject().put("id", id.toString()),
                logged,
            ).optJSONObject("data")
        }.getOrNull()
        val richArtist = headData?.optJSONObject("artist")
        val artist = richArtist ?: legacyArtist
        val albumsResponse = eapi.post(
            "/api/artist/albums/$id",
            JSONObject().put("limit", 100).put("offset", 0).put("total", true),
            logged,
        )
        val aliasesJson = artist.optJSONArray("alias") ?: artist.optJSONArray("transNames") ?: JSONArray()
        val aliases = buildList {
            for (index in 0 until aliasesJson.length()) {
                aliasesJson.optString(index).takeIf(String::isNotBlank)?.let(::add)
            }
        }
        val albumsJson = albumsResponse.optJSONArray("hotAlbums") ?: JSONArray()
        val albums = buildList {
            for (index in 0 until albumsJson.length()) parseAlbum(albumsJson.optJSONObject(index))?.let(::add)
        }
        MeloXArtistDetail(
            id = artist.optLong("id", id),
            name = artist.optString("name").ifBlank { "未知歌手" },
            artworkUrl = secure(
                artist.optString("avatar").takeIf(String::isNotBlank)
                    ?: artist.optString("picUrl").takeIf(String::isNotBlank)
                    ?: artist.optString("img1v1Url").takeIf(String::isNotBlank),
            ),
            coverUrl = secure(
                artist.optString("cover").takeIf(String::isNotBlank)
                    ?: headData?.optJSONObject("user")?.optString("backgroundUrl")?.takeIf(String::isNotBlank)
                    ?: artist.optString("picUrl").takeIf(String::isNotBlank),
            ),
            aliases = aliases,
            description = artist.optString("briefDesc").takeIf(String::isNotBlank),
            musicSize = artist.optInt("musicSize", songsResponse.optJSONArray("hotSongs")?.length() ?: 0),
            albumSize = artist.optInt("albumSize", albums.size),
            mvSize = artist.optInt("mvSize", 0),
            followed = headData?.optJSONObject("user")?.takeIf { it.has("followed") }?.optBoolean("followed"),
            hotSongs = parseSongs(songsResponse.optJSONArray("hotSongs")),
            albums = albums,
        )
    }

    suspend fun setArtistFollowed(id: Long, followed: Boolean) = withContext(Dispatchers.IO) {
        val path = if (followed) "/api/artist/sub" else "/api/artist/unsub"
        eapi.post(
            path,
            JSONObject().put("artistId", id).put("artistIds", "[$id]"),
            authenticated = true,
        )
        Unit
    }

    /**
     * 收藏专辑。
     *
     * Lyra 的「专辑」页读的是账号收藏聚合接口
     * `https://interface3.music.163.com/eapi/mine/rn/resource/list`
     * （userId + pageType=3 + includeStarPodcast），专辑在
     * `data.mainCollectInfo.mineAllTabDto.dataList[].dataInfo.data`，
     * 封面在同级 `dataInfo.picUrl`。
     *
     * 之前用 `/api/album/sublist`：该接口在 EAPI 变体下会回 200 + 空 data，
     * 于是"账号里明明有收藏专辑"却在页面上显示成"暂无收藏专辑"。现在以
     * Lyra 的聚合接口为主，老接口仅在主接口失败/为空时兜底，不会再出现
     * 静默空列表。
     */
    suspend fun savedAlbums(
        userId: Long = 0L,
        limit: Int = 1000,
        offset: Int = 0,
    ): List<MeloXAlbumSummary> = withContext(Dispatchers.IO) {
        val uid = userId.takeIf { it > 0L }
            ?: NeteaseSearchClient(httpClient = httpClient, cookieProvider = cookieProvider)
                .accountProfile().userId
        val data = JSONObject()
            .put("userId", uid.toString())
            .put("offset", offset.toString())
            .put("limit", limit.toString())
            .put("pageType", ALBUM_PAGE_TYPE)
            .put("needRcmd", "0")
            .put("isVistor", "false")
            .put("includeStarPodcast", "true")
        val primary = runCatching {
            parseMineResourceAlbums(
                eapi.post(
                    uri = "/api/mine/rn/resource/list",
                    data = data,
                    authenticated = true,
                    domain = "https://interface3.music.163.com",
                ),
            )
        }
        val albums = primary.getOrDefault(emptyList())
        if (albums.isNotEmpty()) return@withContext albums
        legacyAlbumSublist(limit = limit.coerceAtMost(100), offset = offset)
    }

    /**
     * 兜底：老的 WEAPI `/api/album/sublist`（EAPI 变体只作为最后手段）。
     * 主接口一旦报错就把错误抛出去，不再用空列表掩盖真实失败原因。
     */
    private suspend fun legacyAlbumSublist(limit: Int, offset: Int): List<MeloXAlbumSummary> {
        val logged = NeteaseSessionStore.containsMusicU(cookieProvider())
        val data = JSONObject().put("limit", limit).put("offset", offset).put("total", true)
        var firstFailure: IOException? = null
        try {
            val albums = parseAlbumList(weapi.post("/api/album/sublist", data))
            if (albums.isNotEmpty()) return albums
        } catch (error: IOException) {
            firstFailure = error
        }
        return try {
            parseAlbumList(eapi.post("/api/album/sublist", data, logged))
        } catch (error: IOException) {
            throw firstFailure ?: error
        }
    }

    private fun parseAlbumList(response: JSONObject?): List<MeloXAlbumSummary> {
        val values = response?.optJSONArray("data")
            ?: response?.optJSONArray("albums")
            ?: JSONArray()
        return buildList {
            for (index in 0 until values.length()) {
                val album = parseAlbum(values.optJSONObject(index)) ?: continue
                if (none { it.id == album.id }) add(album)
            }
        }
    }

    /** 解析 `/api/mine/rn/resource/list` 的收藏专辑列表（结构见 Lyra LibraryViewModel）。 */
    private fun parseMineResourceAlbums(response: JSONObject?): List<MeloXAlbumSummary> {
        val values = response?.optJSONObject("data")
            ?.optJSONObject("mainCollectInfo")
            ?.optJSONObject("mineAllTabDto")
            ?.optJSONArray("dataList")
            ?: return emptyList()
        return buildList {
            for (index in 0 until values.length()) {
                val item = values.optJSONObject(index) ?: continue
                val info = item.optJSONObject("dataInfo") ?: continue
                val album = info.optJSONObject("data") ?: continue
                val id = album.optLong("id", -1L)
                if (id <= 0L || any { it.id == id }) continue
                val name = album.optString("name").takeIf(String::isNotBlank) ?: continue
                val artistsJson = album.optJSONArray("artists") ?: album.optJSONArray("ar")
                val artistNames = buildList {
                    if (artistsJson != null) {
                        for (artistIndex in 0 until artistsJson.length()) {
                            artistsJson.optJSONObject(artistIndex)
                                ?.optString("name")
                                ?.takeIf(String::isNotBlank)
                                ?.let(::add)
                        }
                    }
                }.joinToString(" / ")
                add(
                    MeloXAlbumSummary(
                        id = id,
                        name = name,
                        artworkUrl = secure(
                            info.optString("picUrl").takeIf(String::isNotBlank)
                                ?: album.optString("picUrl").takeIf(String::isNotBlank)
                                ?: album.optString("blurPicUrl").takeIf(String::isNotBlank)
                                ?: album.optString("coverUrl").takeIf(String::isNotBlank),
                        ),
                        artistText = artistNames.ifBlank {
                            album.optJSONObject("artist")?.optString("name").orEmpty().ifBlank { "未知歌手" }
                        },
                        type = album.optString("type").takeIf(String::isNotBlank),
                        releaseDate = album.optLong("publishTime", 0L)
                            .takeIf { it > 0L }
                            ?.let(::formatReleaseDate),
                    ),
                )
            }
        }
    }

    /**
     * 关注歌手（/api/artist/sublist）。
     *
     * Used only by the Sonify OnlineArtists page. Other providers expose
     * followedArtists through LibraryCollectionCapability; NetEase does not yet,
     * so this real endpoint is kept next to the existing follow/unfollow calls.
     */
    suspend fun followedArtists(limit: Int = 100, offset: Int = 0): List<MusicArtistSummary> =
        withContext(Dispatchers.IO) {
            val logged = NeteaseSessionStore.containsMusicU(cookieProvider())
            val data = JSONObject().put("limit", limit).put("offset", offset).put("total", true)
            // 同 savedAlbums：/artist/sublist 也属于 WEAPI，EAPI 变体可能静默返回空。
            var weapiFailed = false
            val primary = try {
                parseArtistList(weapi.post("/api/artist/sublist", data))
            } catch (error: IOException) {
                if (!error.message.orEmpty().contains("空响应")) throw error
                weapiFailed = true
                emptyList()
            }
            if (primary.isNotEmpty() || !weapiFailed) return@withContext primary
            parseArtistList(eapi.post("/api/artist/sublist", data, logged))
        }

    private fun parseArtistList(response: JSONObject?): List<MusicArtistSummary> {
        val values = response?.optJSONArray("data")
            ?: response?.optJSONArray("artists")
            ?: JSONArray()
        return buildList {
            for (index in 0 until values.length()) {
                val value = values.optJSONObject(index) ?: continue
                val id = value.optLong("id", -1L)
                if (id <= 0L) continue
                val name = value.optString("name").takeIf(String::isNotBlank) ?: continue
                val aliases = value.optJSONArray("alias") ?: JSONArray()
                val aliasText = buildList {
                    for (aliasIndex in 0 until aliases.length()) {
                        aliases.optString(aliasIndex).takeIf(String::isNotBlank)?.let(::add)
                    }
                }.joinToString(" / ")
                add(
                    MusicArtistSummary(
                        id = MusicResourceId(MusicSource.Netease, id.toString()),
                        name = name,
                        artworkUrl = secure(
                            value.optString("picUrl").takeIf(String::isNotBlank)
                                ?: value.optString("img1v1Url").takeIf(String::isNotBlank),
                        ),
                        description = aliasText.takeIf(String::isNotBlank),
                    ),
                )
            }
        }
    }

    suspend fun artistSongs(id: Long, limit: Int, offset: Int): List<SearchSong> = withContext(Dispatchers.IO) {
        val logged = NeteaseSessionStore.containsMusicU(cookieProvider())
        val response = eapi.post(
            "/api/v1/artist/songs",
            JSONObject().put("id", id).put("order", "hot")
                .put("limit", limit).put("offset", offset).put("total", true),
            logged,
        )
        val songs = response.optJSONArray("songs") ?: JSONArray()
        parseSongs(songs)
    }

    private fun parseSongs(values: JSONArray?): List<SearchSong> = buildList {
        val songs = values ?: JSONArray()
        for (index in 0 until songs.length()) parseSong(songs.optJSONObject(index))?.let(::add)
    }

    private fun parseAlbum(value: JSONObject?): MeloXAlbumSummary? {
        value ?: return null
        val id = value.optLong("id", -1L)
        if (id <= 0L) return null
        val artistsJson = value.optJSONArray("artists") ?: value.optJSONArray("ar") ?: JSONArray()
        val artists = buildList {
            for (index in 0 until artistsJson.length()) {
                artistsJson.optJSONObject(index)?.optString("name")?.takeIf(String::isNotBlank)?.let(::add)
            }
        }.joinToString(" / ")
        return MeloXAlbumSummary(
            id = id,
            name = value.optString("name").ifBlank { "未命名专辑" },
            artworkUrl = secure(
                value.optString("picUrl").takeIf(String::isNotBlank)
                    ?: value.optString("blurPicUrl").takeIf(String::isNotBlank),
            ),
            artistText = artists.ifBlank {
                value.optJSONObject("artist")?.optString("name").orEmpty().ifBlank { "未知歌手" }
            },
            type = value.optString("type").takeIf(String::isNotBlank),
            releaseDate = value.optLong("publishTime", 0L).takeIf { it > 0L }?.let(::formatReleaseDate),
        )
    }

    private fun formatReleaseDate(epochMillis: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
            .format(java.util.Date(epochMillis))

    private fun parseSong(value: JSONObject?): SearchSong? {
        value ?: return null
        val id = value.optLong("id", -1L)
        if (id <= 0L) return null
        val artistsJson = value.optJSONArray("ar") ?: value.optJSONArray("artists") ?: JSONArray()
        val artists = buildList {
            for (index in 0 until artistsJson.length()) {
                artistsJson.optJSONObject(index)?.optString("name")?.takeIf(String::isNotBlank)?.let(::add)
            }
        }.joinToString(" / ")
        val artistId = if (artistsJson.length() > 0) artistsJson.optJSONObject(0)?.optLong("id")?.takeIf { it > 0 } else null
        val album = value.optJSONObject("al") ?: value.optJSONObject("album")
        val albumId = album?.optLong("id")?.takeIf { it > 0 }
        return SearchSong(
            id = id,
            name = value.optString("name").ifBlank { "未知歌曲" },
            artists = artists.ifBlank { "未知歌手" },
            album = album?.optString("name").orEmpty(),
            albumId = albumId,
            artistId = artistId,
            artworkUrl = secure(
                album?.optString("picUrl")?.takeIf(String::isNotBlank)
                    ?: album?.optString("blurPicUrl")?.takeIf(String::isNotBlank),
            ),
            durationMs = value.optLong("dt", value.optLong("duration", 0L)).coerceAtLeast(0L),
        )
    }

    private fun secure(value: String?): String? = value?.let {
        if (it.startsWith("http://", true)) "https://${it.substringAfter("://")}" else it
    }
}
