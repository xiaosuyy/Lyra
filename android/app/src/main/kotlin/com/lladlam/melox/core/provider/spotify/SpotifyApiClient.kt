package com.lladlam.melox.core.provider.spotify

import com.lladlam.melox.core.music.model.optJsonString

import android.content.Context
import com.lladlam.melox.core.music.model.MusicAccountSummary
import com.lladlam.melox.core.music.model.MusicAlbumDetail
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicAlbumRef
import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistDetail
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicPlaylistDetail
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import com.lladlam.melox.core.music.model.TrackAvailability
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal object SpotifyJsonMapper {
    fun track(value: JSONObject): MusicTrack? {
        if (value.optBoolean("is_local") || value.optString("type") == "local") return localTrack(value)
        if (value.optString("type") == "episode") return episodeTrack(value)
        val id = value?.optJsonString("id") ?: return null
        val title = value?.optJsonString("name") ?: return null
        val albumObject = value.optJSONObject("album")
        val artwork = imageUrl(albumObject?.optJSONArray("images"))
        val album = albumObject?.optJsonString("name")?.let { name ->
            MusicAlbumRef(
                id = albumObject?.optJsonString("id")
                    ?.let { MusicResourceId(MusicSource.Spotify, it) },
                name = name,
                artworkUrl = artwork,
            )
        }
        return MusicTrack(
            id = MusicResourceId(MusicSource.Spotify, id),
            title = title,
            artists = artists(value.optJSONArray("artists")),
            album = album,
            artworkUrl = artwork,
            durationMs = value.optLong("duration_ms").takeIf { it > 0L },
            availability = if (value.optBoolean("is_playable", true)) TrackAvailability.Playable
            else TrackAvailability.RegionRestricted,
            providerMetadata = ProviderTrackMetadata.Spotify(
                trackId = id,
                isrc = value.optJSONObject("external_ids")?.optString("isrc")?.takeIf(String::isNotBlank),
            ),
            // Delivered tier depends on account (Premium 320k vs free
            // lower) and the file actually selected; unknown until resolve.
            bestQuality = null,
            bestBitrate = null,
        )
    }

    fun playlist(value: JSONObject): MusicPlaylistSummary? {
        val id = value?.optJsonString("id") ?: return null
        val title = value?.optJsonString("name") ?: return null
        val count = value.optJSONObject("items")?.optInt("total")
            ?: value.optJSONObject("tracks")?.optInt("total")
        return MusicPlaylistSummary(
            id = MusicResourceId(MusicSource.Spotify, id),
            title = title,
            artworkUrl = imageUrl(value.optJSONArray("images")),
            creatorName = value.optJSONObject("owner")?.optString("display_name")?.takeIf(String::isNotBlank),
            description = value?.optJsonString("description"),
            trackCount = count?.takeIf { it >= 0 },
        )
    }

    fun album(value: JSONObject): MusicAlbumSummary? {
        val id = value?.optJsonString("id") ?: return null
        val title = value?.optJsonString("name") ?: return null
        return MusicAlbumSummary(
            id = MusicResourceId(MusicSource.Spotify, id),
            title = title,
            artworkUrl = imageUrl(value.optJSONArray("images")),
            artists = artists(value.optJSONArray("artists")),
            releaseDate = value?.optJsonString("release_date"),
            trackCount = value.optLong("total_tracks").takeIf { it > 0L },
        )
    }

    fun artist(value: JSONObject): MusicArtistSummary? {
        val id = value?.optJsonString("id") ?: return null
        val name = value?.optJsonString("name") ?: return null
        return MusicArtistSummary(
            id = MusicResourceId(MusicSource.Spotify, id),
            name = name,
            artworkUrl = imageUrl(value.optJSONArray("images")),
        )
    }

    fun playlistItem(value: JSONObject): MusicTrack? {
        val item = value.optJSONObject("item") ?: value.optJSONObject("track") ?: value
        return when {
            // Podcast episodes and local files appear in playlists but are not
            // streamable catalogue tracks. They used to be mapped as ordinary
            // tracks (episodes) or dropped silently (local files, id == null);
            // keep them visible with an unplayable id prefix so playback can
            // skip them with a classified reason.
            item.optBoolean("is_local") || item.optString("type") == "local" -> localTrack(item)
            item.optString("type") == "episode" -> episodeTrack(item)
            else -> track(item)
        }
    }

    private fun episodeTrack(value: JSONObject): MusicTrack? {
        val id = value.optJsonString("id") ?: return null
        val title = value.optJsonString("name") ?: return null
        val show = value.optJSONObject("show")
        val artwork = imageUrl(value.optJSONArray("images"))
            ?: imageUrl(show?.optJSONArray("images"))
        val prefixedId = SpotifyProvider.EPISODE_ID_PREFIX + id
        return MusicTrack(
            id = MusicResourceId(MusicSource.Spotify, prefixedId),
            title = title,
            artists = listOf(
                MusicArtistRef(name = show?.optJsonString("name") ?: "播客"),
            ),
            artworkUrl = artwork,
            durationMs = value.optLong("duration_ms").takeIf { it > 0L },
            availability = TrackAvailability.Unavailable,
            providerMetadata = ProviderTrackMetadata.Spotify(trackId = prefixedId),
            bestQuality = null,
            bestBitrate = null,
        )
    }

    private fun localTrack(value: JSONObject): MusicTrack? {
        val title = value.optJsonString("name") ?: return null
        val artistNames = artists(value.optJSONArray("artists"))
        // Local files have no catalogue id (id is null, uri is spotify:local:…);
        // derive a stable local identity from the uri/title instead.
        val identity = value.optJsonString("uri")
            ?: "$title|${artistNames.joinToString(",") { it.name }}"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(24)
        val prefixedId = SpotifyProvider.LOCAL_ID_PREFIX + digest
        val albumObject = value.optJSONObject("album")
        return MusicTrack(
            id = MusicResourceId(MusicSource.Spotify, prefixedId),
            title = title,
            artists = artistNames.ifEmpty { listOf(MusicArtistRef(name = "本地文件")) },
            album = albumObject?.optJsonString("name")?.let { MusicAlbumRef(name = it) },
            durationMs = value.optLong("duration_ms").takeIf { it > 0L },
            availability = TrackAvailability.Unavailable,
            providerMetadata = ProviderTrackMetadata.Spotify(trackId = prefixedId),
            bestQuality = null,
            bestBitrate = null,
        )
    }

    private fun artists(values: JSONArray?): List<MusicArtistRef> = values.objects().mapNotNull { value ->
        value?.optJsonString("name")?.let { name ->
            MusicArtistRef(
                id = value?.optJsonString("id")
                    ?.let { MusicResourceId(MusicSource.Spotify, it) },
                name = name,
            )
        }
    }

    private fun imageUrl(images: JSONArray?): String? = images?.optJSONObject(0)
        ?.optString("url")?.takeIf(String::isNotBlank)
}

class SpotifyApiClient(
    context: Context,
    private val clientId: String,
    private val httpClient: OkHttpClient,
) {
    private val appContext = context.applicationContext
    private val oauth = SpotifyOAuth(appContext, clientId, httpClient)
    private val refreshMutex = Mutex()

    suspend fun accountSummary(): MusicAccountSummary = withContext(Dispatchers.IO) {
        val root = get("me")
        val id = root?.optJsonString("id")
            ?: throw IOException("Spotify 账号响应缺少 id")
        SpotifySessionStore.updateAccountId(appContext, id)
        MusicAccountSummary(
            source = MusicSource.Spotify,
            id = id,
            displayName = root.optString("display_name").ifBlank { id },
            avatarUrl = root.optJSONArray("images")?.optJSONObject(0)?.optString("url")?.takeIf(String::isNotBlank),
            subtitle = root?.optJsonString("product"),
        )
    }

    suspend fun searchSongs(query: String, page: Int, pageSize: Int): MusicPage<MusicTrack> =
        search(query, page, pageSize, "track", "tracks", SpotifyJsonMapper::track)

    suspend fun searchPlaylists(query: String, page: Int, pageSize: Int): MusicPage<MusicPlaylistSummary> =
        search(query, page, pageSize, "playlist", "playlists", SpotifyJsonMapper::playlist)

    suspend fun searchAlbums(query: String, page: Int, pageSize: Int): MusicPage<MusicAlbumSummary> =
        search(query, page, pageSize, "album", "albums", SpotifyJsonMapper::album)

    suspend fun searchArtists(query: String, page: Int, pageSize: Int): MusicPage<MusicArtistSummary> =
        search(query, page, pageSize, "artist", "artists", SpotifyJsonMapper::artist)

    suspend fun userPlaylists(page: Int, pageSize: Int): MusicPage<MusicPlaylistSummary> = withContext(Dispatchers.IO) {
        val result = pageItems("me/playlists", page, pageSize, SpotifyJsonMapper::playlist)
        val items = if (page.coerceAtLeast(1) == 1) listOf(likedSongsPlaylist()) + result.items else result.items
        MusicPage(items, page.coerceAtLeast(1), pageSize.coerceAtLeast(1), result.total?.plus(1))
    }

    /** The account's saved tracks, which the Web API keeps off the playlist list. */
    private fun likedSongsPlaylist() = MusicPlaylistSummary(
        id = MusicResourceId(MusicSource.Spotify, LikedSongsPlaylistId),
        title = "Liked songs",
    )

    suspend fun writablePlaylists(page: Int, pageSize: Int): MusicPage<MusicPlaylistSummary> = withContext(Dispatchers.IO) {
        val accountId = accountSummary().id
        val requested = pageSize.coerceIn(1, 50)
        var offset = 0
        val writable = mutableListOf<MusicPlaylistSummary>()
        do {
            val root = get("me/playlists", mapOf("limit" to "50", "offset" to offset.toString()))
            val chunk = root.optJSONArray("items").objects()
            writable += chunk.filter { item ->
                item.optBoolean("collaborative") || item.optJSONObject("owner")?.optJsonString("id") == accountId
            }.mapNotNull(SpotifyJsonMapper::playlist)
            offset += chunk.size
            val total = root.optLong("total").coerceAtLeast(0L)
        } while (chunk.isNotEmpty() && offset < total)
        val from = ((page.coerceAtLeast(1) - 1) * requested).coerceAtMost(writable.size)
        val items = writable.drop(from).take(requested)
        MusicPage(items, page.coerceAtLeast(1), requested, writable.size.toLong())
    }

    suspend fun playlistDetail(
        playlist: MusicPlaylistSummary,
        page: Int,
        pageSize: Int,
    ): MusicPlaylistDetail = withContext(Dispatchers.IO) {
        if (playlist.id.value == LikedSongsPlaylistId) {
            val result = pageItems("me/tracks", page, pageSize, SpotifyJsonMapper::playlistItem)
            return@withContext MusicPlaylistDetail(likedSongsPlaylist(), result.items, result.total)
        }
        val root = get("playlists/${playlist.id.value}")
        val summary = SpotifyJsonMapper.playlist(root) ?: playlist
        val result = pageItems("playlists/${playlist.id.value}/items", page, pageSize, SpotifyJsonMapper::playlistItem)
        MusicPlaylistDetail(summary, result.items, result.total)
    }

    suspend fun albumDetail(album: MusicAlbumSummary, page: Int, pageSize: Int): MusicAlbumDetail =
        withContext(Dispatchers.IO) {
            val root = get("albums/${album.id.value}")
            val summary = SpotifyJsonMapper.album(root) ?: album
            val result = pageItems("albums/${album.id.value}/tracks", page, pageSize) { value ->
                SpotifyJsonMapper.track(value.apply {
                    if (!has("album")) put("album", JSONObject().put("id", album.id.value)
                        .put("name", summary.title).put("images", root.optJSONArray("images")))
                })
            }
            MusicAlbumDetail(summary, result.items, result.total)
        }

    suspend fun artistDetail(artist: MusicArtistSummary, page: Int, pageSize: Int): MusicArtistDetail =
        withContext(Dispatchers.IO) {
            val summary = SpotifyJsonMapper.artist(get("artists/${artist.id.value}")) ?: artist
            val tracks = get("artists/${artist.id.value}/top-tracks")
                .optJSONArray("tracks").objects().mapNotNull(SpotifyJsonMapper::track)
            val size = pageSize.coerceAtLeast(1)
            val offset = (page.coerceAtLeast(1) - 1) * size
            MusicArtistDetail(summary, tracks.drop(offset).take(size), tracks.size.toLong())
        }

    suspend fun setFavorite(track: MusicTrack, favorite: Boolean) = withContext(Dispatchers.IO) {
        require(track.id.source == MusicSource.Spotify) { "只能收藏 Spotify 曲目" }
        request(
            if (favorite) "PUT" else "DELETE",
            "me/library",
            query = mapOf("uris" to "spotify:track:${track.id.value}"),
        )
        Unit
    }

    suspend fun addTrackToPlaylist(track: MusicTrack, playlist: MusicPlaylistSummary) = withContext(Dispatchers.IO) {
        require(track.id.source == MusicSource.Spotify && playlist.id.source == MusicSource.Spotify) {
            "只能将 Spotify 曲目添加到 Spotify 歌单"
        }
        val body = JSONObject().put("uris", JSONArray().put("spotify:track:${track.id.value}"))
        request("POST", "playlists/${playlist.id.value}/items", body)
        Unit
    }

    suspend fun savedAlbums(page: Int, pageSize: Int): MusicPage<MusicAlbumSummary> = withContext(Dispatchers.IO) {
        val result = pageItems("me/albums", page, pageSize) { SpotifyJsonMapper.album(it.optJSONObject("album") ?: it) }
        MusicPage(result.items, page, pageSize, result.total)
    }

    private var followedArtistsCursor: String? = null

    suspend fun followedArtists(page: Int, pageSize: Int): MusicPage<MusicArtistSummary> = withContext(Dispatchers.IO) {
        val safePage = page.coerceAtLeast(1)
        if (safePage == 1) followedArtistsCursor = null
        // Spotify's following endpoint uses `after`, not numeric offsets. Walk the
        // cursor chain to the requested page rather than returning a fake empty page.
        repeat((safePage - 1).coerceAtMost(1_000)) {
            if (followedArtistsCursor == null) return@withContext MusicPage(emptyList(), safePage, pageSize, 0)
            readFollowedArtistsPage(pageSize)
        }
        val root = readFollowedArtistsPage(pageSize)
        val items = root.optJSONArray("items").objects().mapNotNull(SpotifyJsonMapper::artist)
        MusicPage(
            items,
            safePage,
            pageSize,
            root.optLong("total").takeIf { it >= 0L },
            hasMore = followedArtistsCursor != null,
        )
    }

    private suspend fun readFollowedArtistsPage(pageSize: Int): JSONObject {
        val root = get(
            "me/following",
            mapOf("type" to "artist", "limit" to pageSize.coerceIn(1, 50).toString()) +
                followedArtistsCursor?.let { mapOf("after" to it) }.orEmpty(),
        ).optJSONObject("artists") ?: JSONObject()
        followedArtistsCursor = root.optJSONObject("cursors")?.optString("after")?.takeIf(String::isNotBlank)
        return root
    }

    suspend fun createPlaylist(name: String): MusicPlaylistSummary = withContext(Dispatchers.IO) {
        val created = request("POST", "me/playlists", JSONObject().put("name", name.ifBlank { "New playlist" }))
        SpotifyJsonMapper.playlist(created)
            ?: MusicPlaylistSummary(
                MusicResourceId(
                    MusicSource.Spotify,
                    created.optJsonString("id") ?: throw IOException("Spotify 歌单响应缺少 id"),
                ),
                name,
            )
    }

    suspend fun renamePlaylist(playlist: MusicPlaylistSummary, name: String) = withContext(Dispatchers.IO) {
        request("PUT", "playlists/${playlist.id.value}", JSONObject().put("name", name))
        Unit
    }

    suspend fun deletePlaylist(playlist: MusicPlaylistSummary) = withContext(Dispatchers.IO) {
        if (playlist.id.value == LikedSongsPlaylistId) error("喜欢的歌曲不能删除")
        request("DELETE", "playlists/${playlist.id.value}/followers")
        Unit
    }

    suspend fun removeTrackFromPlaylist(track: MusicTrack, playlist: MusicPlaylistSummary) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("uris", JSONArray().put("spotify:track:${track.id.value}"))
        request("DELETE", "playlists/${playlist.id.value}/items", body)
        Unit
    }

    /**
     * Spotify counts [insert_before] against the list before the move, so a song
     * moving down has to aim one past the index the caller asked for.
     */
    suspend fun reorderPlaylistTrack(playlist: MusicPlaylistSummary, track: MusicTrack, newIndex: Int) =
        withContext(Dispatchers.IO) {
            val current = pageItems("playlists/${playlist.id.value}/items", 1, 100, SpotifyJsonMapper::playlistItem)
                .items.indexOfFirst { it.id.value == track.id.value }
            if (current < 0) error("这首歌不在歌单里，无法调整顺序")
            val insertBefore = if (newIndex > current) newIndex + 1 else newIndex
            request(
                "PUT",
                "playlists/${playlist.id.value}/items",
                JSONObject().put("range_start", current).put("insert_before", insertBefore.coerceAtLeast(0)).put("range_length", 1),
            )
            Unit
        }

    private suspend fun <T> search(
        query: String,
        page: Int,
        pageSize: Int,
        type: String,
        container: String,
        mapper: (JSONObject) -> T?,
    ): MusicPage<T> = withContext(Dispatchers.IO) {
        val safePage = page.coerceAtLeast(1)
        val safeSize = pageSize.coerceAtLeast(1)
        var offset = (safePage - 1) * safeSize
        var remaining = safeSize
        var total: Long? = null
        val items = mutableListOf<T>()
        while (remaining > 0 && offset <= MaximumSearchOffset) {
            val limit = remaining.coerceAtMost(MaximumSearchLimit)
            val root = get("search", mapOf(
                "q" to query.trim(),
                "type" to type,
                "market" to "from_token",
                "limit" to limit.toString(),
                "offset" to offset.toString(),
            )).optJSONObject(container) ?: JSONObject()
            total = root.optLong("total").takeIf { it >= 0L } ?: total
            val chunk = root.optJSONArray("items").objects()
            items += chunk.mapNotNull(mapper)
            if (chunk.size < limit) break
            offset += chunk.size
            remaining -= chunk.size
        }
        MusicPage(
            items,
            safePage,
            safeSize,
            total,
        )
    }

    private suspend fun <T> pageItems(
        path: String,
        page: Int,
        pageSize: Int,
        mapper: (JSONObject) -> T?,
    ): PageResult<T> {
        val safePage = page.coerceAtLeast(1)
        val safeSize = pageSize.coerceAtLeast(1)
        var offset = (safePage - 1) * safeSize
        var remaining = safeSize
        var total: Long? = null
        val items = mutableListOf<T>()
        while (remaining > 0) {
            val limit = remaining.coerceAtMost(50)
            val root = get(path, mapOf("limit" to limit.toString(), "offset" to offset.toString()))
            total = root.optLong("total").takeIf { it >= 0L } ?: total
            val chunk = root.optJSONArray("items").objects()
            items += chunk.mapNotNull(mapper)
            if (chunk.size < limit) break
            remaining -= chunk.size
            offset += chunk.size
        }
        return PageResult(items, total)
    }

    private suspend fun get(path: String, query: Map<String, String> = emptyMap()): JSONObject =
        request("GET", path, query = query)

    private suspend fun request(
        method: String,
        path: String,
        body: JSONObject? = null,
        query: Map<String, String> = emptyMap(),
        retried: Boolean = false,
    ): JSONObject {
        var session = SpotifySessionStore.read(appContext)
        if (!session.isLoggedIn) throw IOException("请先登录 Spotify")
        if (session.needsRefresh()) session = refresh(session.accessToken)
        val url = apiUrl(path, query)
        val requestBody = body?.toString()?.toRequestBody(JsonMediaType)
            ?: "".toRequestBody().takeIf { method == "PUT" }
        val request = Request.Builder().url(url)
            .header("Authorization", "Bearer ${session.accessToken}")
            .header("Accept", "application/json")
            .apply {
                if (method != "GET" && method != "HEAD") {
                    header(com.lladlam.melox.core.network.RetryInterceptor.NO_RETRY_HEADER, "true")
                }
            }
            .method(method, requestBody.takeIf { method != "GET" })
            .build()
        httpClient.newCall(request).execute().use { response ->
            val responseBody = response.body.string()
            if (response.code == 401 && !retried) {
                refresh(session.accessToken)
                return request(method, path, body, query, retried = true)
            }
            if (response.code == 429) {
                val retryAfter = response.header("Retry-After")?.let { value ->
                    value.toLongOrNull()?.let { "，请在 $it 秒后重试" } ?: "，请稍后重试（Retry-After: $value）"
                }.orEmpty()
                throw IOException("Spotify API 请求过于频繁$retryAfter")
            }
            if (!response.isSuccessful) {
                val apiMessage = runCatching {
                    JSONObject(responseBody).optJSONObject("error")?.optString("message")
                }.getOrNull()?.takeIf(String::isNotBlank)
                throw IOException("Spotify API ${response.code}: ${apiMessage ?: "请求失败"}")
            }
            return if (responseBody.isBlank()) JSONObject() else JSONObject(responseBody)
        }
    }

    private suspend fun refresh(failedAccessToken: String): SpotifySession = refreshMutex.withLock {
        val current = SpotifySessionStore.read(appContext)
        if (current.accessToken.isNotBlank() && current.accessToken != failedAccessToken && !current.needsRefresh()) {
            current
        } else {
            if (clientId.isBlank()) throw IOException("未配置 Spotify Client ID；请设置 Gradle property meloxSpotifyClientId")
            oauth.refresh(current)
        }
    }

    private fun apiUrl(path: String, query: Map<String, String>): HttpUrl = ApiBase.toHttpUrl().newBuilder()
        .addPathSegments(path.trim('/'))
        .apply { query.forEach { (name, value) -> addQueryParameter(name, value) } }
        .build()

    private data class PageResult<T>(val items: List<T>, val total: Long?)

    private companion object {
        const val ApiBase = "https://api.spotify.com/v1/"
        const val LikedSongsPlaylistId = "liked-songs"
        const val MaximumSearchLimit = 10
        const val MaximumSearchOffset = 1_000
        val JsonMediaType = "application/json; charset=utf-8".toMediaType()
    }
}

private fun JSONArray?.objects(): List<JSONObject> = buildList {
    if (this@objects == null) return@buildList
    for (index in 0 until length()) optJSONObject(index)?.let(::add)
}
