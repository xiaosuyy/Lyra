package com.lladlam.melox.core.provider.jellyfin

import android.content.Context
import com.lladlam.melox.core.lyrics.LyricLine
import com.lladlam.melox.core.lyrics.LyricQuality
import com.lladlam.melox.core.lyrics.LyricTimingKind
import com.lladlam.melox.core.lyrics.LyricsDocument
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.audioQualityForBitrate
import com.lladlam.melox.core.music.model.MusicAlbumRef
import com.lladlam.melox.core.music.model.MusicAlbumDetail
import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicArtistDetail
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicPlaylistDetail
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.PlaybackResolution
import com.lladlam.melox.core.music.model.TrackAvailability
import com.lladlam.melox.core.music.provider.MusicCapability
import com.lladlam.melox.core.music.provider.MusicProvider
import com.lladlam.melox.core.music.provider.PlaybackCapability
import com.lladlam.melox.core.music.provider.DownloadCapability
import com.lladlam.melox.core.music.provider.LyricsCapability
import com.lladlam.melox.core.music.provider.SearchCapability
import com.lladlam.melox.core.music.provider.CatalogSearchCapability
import com.lladlam.melox.core.music.provider.AlbumCapability
import com.lladlam.melox.core.music.provider.ArtistCapability
import com.lladlam.melox.core.music.provider.PlaylistCapability
import com.lladlam.melox.core.music.provider.UserLibraryCapability
import com.lladlam.melox.core.music.provider.FavoriteCapability
import com.lladlam.melox.core.music.provider.PlaylistWriteCapability
import com.lladlam.melox.core.music.provider.PlaylistSyncCapability
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

class JellyfinProvider(
    private val sessionProvider: () -> JellyfinSession,
    private val httpClient: OkHttpClient,
    /** Supplies app context for per-install prefs (DeviceId, force-transcode). */
    private val contextProvider: () -> Context? = { null },
) : MusicProvider, SearchCapability, PlaybackCapability, DownloadCapability, LyricsCapability,
    CatalogSearchCapability,
    AlbumCapability, ArtistCapability, PlaylistCapability, UserLibraryCapability, FavoriteCapability,
    PlaylistWriteCapability, PlaylistSyncCapability {
    private val api: JellyfinApiClient by lazy {
        JellyfinApiClient(
            httpClient,
            deviceId = contextProvider()?.let(JellyfinPreferences::deviceId)
                ?: UUID.randomUUID().toString(),
        )
    }
    private val reporter = JellyfinPlaybackReporter { api }

    enum class ReportEvent { Started, Progress, Stopped }

    /**
     * Playback reporting driven by the playback service's real player
     * callbacks (actual start / position / pause / stop). Resolution only
     * records the PlaySessionId/MediaSourceId/play method; a prefetched
     * but never played track reports nothing.
     */
    fun reportPlaybackEvent(
        itemId: String,
        positionMs: Long,
        event: ReportEvent,
        paused: Boolean = false,
    ) {
        val session = sessionProvider().takeIf { it.isLoggedIn } ?: return
        reporter.report(session, itemId, positionMs, event, paused)
    }

    override val source = MusicSource.Jellyfin
    override val displayName = source.displayName
    override val capabilities = setOf(
        MusicCapability.Search,
        MusicCapability.Playback,
        MusicCapability.Download,
        MusicCapability.Lyrics,
        MusicCapability.Library,
        MusicCapability.Albums,
        MusicCapability.Artists,
        MusicCapability.Playlists,
        MusicCapability.Favorites,
    )

    override suspend fun searchSongs(query: String, page: Int, pageSize: Int): MusicPage<MusicTrack> =
        withContext(Dispatchers.IO) {
            val session = requireSession()
            val size = pageSize.coerceIn(1, 100)
            val json = api.get(
                session,
                "/Users/${session.userId}/Items",
                mapOf(
                    "IncludeItemTypes" to "Audio",
                    "Recursive" to "true",
                    "SearchTerm" to query,
                    "StartIndex" to ((page - 1).coerceAtLeast(0) * size).toString(),
                    "Limit" to size.toString(),
                    "SortBy" to "SortName",
                    "Fields" to ITEM_FIELDS,
                ),
            )
            val items = json.optJSONArray("Items") ?: return@withContext MusicPage(emptyList(), page, size, 0L)
            val tracks = buildList {
                for (index in 0 until items.length()) items.optJSONObject(index)?.let { add(toTrack(it)) }
            }
            MusicPage(tracks, page, size, json.optLong("TotalRecordCount").takeIf { it > 0L })
        }

    override suspend fun resolvePlayback(track: MusicTrack, quality: AudioQualityTier): PlaybackResolution =
        withContext(Dispatchers.IO) {
            require(track.id.source == source) { "只能播放 Jellyfin 曲目" }
            val session = requireSession()
            resolveViaPlaybackInfo(session, track, quality)
                ?: resolveViaUniversal(session, track, quality)
        }

    override suspend fun resolveDownload(track: MusicTrack, quality: AudioQualityTier): PlaybackResolution =
        withContext(Dispatchers.IO) {
            require(track.id.source == source) { "只能下载 Jellyfin 曲目" }
            val session = requireSession()
            // Download must not pollute server playback state: no
            // IsPlayback session, no reporter facts, no play-count/resume.
            resolveViaPlaybackInfo(session, track, quality, forDownload = true)
                ?: resolveViaUniversal(session, track, quality, forDownload = true)
        }

    /**
     * PlaybackInfo negotiation: the server picks direct-play/direct-stream
     * vs transcode from the device profile, which is what makes
     * ALAC/APE/DSD libraries playable (transcoded to MP3) instead of
     * handing the player an undecodable static stream. Also yields the
     * real MediaSource codec/bitrate for honest quality labelling and the
     * PlaySessionId used for playback reporting.
     */
    private fun resolveViaPlaybackInfo(
        session: JellyfinSession,
        track: MusicTrack,
        quality: AudioQualityTier,
        forDownload: Boolean = false,
    ): PlaybackResolution.Playable? {
        val forceTranscode = contextProvider()?.let(JellyfinPreferences::forceTranscode) ?: false
        val bitrateCap = when (quality) {
            AudioQualityTier.Standard -> 128_000
            AudioQualityTier.High -> 320_000
            else -> null
        }
        val transcodeBitrate = minOf(bitrateCap ?: TRANSCODE_MAX_BITRATE, TRANSCODE_MAX_BITRATE)
        val body = JSONObject()
            .put("UserId", session.userId)
            .put("StartTimeTicks", 0)
            .put("IsPlayback", !forDownload)
            .put("AutoOpenLiveStream", !forDownload)
            .put("EnableDirectPlay", !forceTranscode)
            .put("EnableDirectStream", !forceTranscode)
            .put("EnableTranscoding", true)
            .put("AllowVideoStreamCopy", false)
            .put("AllowAudioStreamCopy", !forceTranscode)
            .put("MaxStreamingBitrate", bitrateCap ?: MAX_STREAMING_BITRATE)
            .put(
                "DeviceProfile",
                JSONObject()
                    .put("Name", "Lyra")
                    .put("MaxStreamingBitrate", bitrateCap ?: MAX_STREAMING_BITRATE)
                    .put("MusicStreamingTranscodingBitrate", transcodeBitrate)
                    .put(
                        "DirectPlayProfiles",
                        JSONArray().put(
                            JSONObject()
                                .put("Container", "mp3,aac,m4a,flac,ogg,opus,wav")
                                .put("Type", "Audio"),
                        ),
                    )
                    .put(
                        "TranscodingProfiles",
                        JSONArray().put(
                            JSONObject()
                                .put("Container", "mp3")
                                .put("Type", "Audio")
                                .put("AudioCodec", "mp3")
                                .put("Protocol", "http")
                                .put("Context", "Streaming")
                                .put("MaxAudioChannels", "2"),
                        ),
                    ),
            )
        val json = runCatching {
            api.post(session, "/Items/${track.id.value}/PlaybackInfo?UserId=${session.userId}", body)
        }.getOrNull() ?: return null
        val mediaSource = json.optJSONArray("MediaSources")?.optJSONObject(0) ?: return null
        val playSessionId = json.optString("PlaySessionId").takeIf(String::isNotBlank)
            ?: UUID.randomUUID().toString()
        val mediaSourceId = mediaSource.optString("Id").takeIf(String::isNotBlank)
        val audioStream = mediaSource.optJSONArray("MediaStreams")?.let { streams ->
            (0 until streams.length())
                .mapNotNull(streams::optJSONObject)
                .firstOrNull { it.optString("Type").equals("Audio", ignoreCase = true) }
        }
        val sourceBitrate = audioStream?.optLong("BitRate")?.takeIf { it > 0L }?.toInt()
            ?: mediaSource.optLong("Bitrate").takeIf { it > 0L }?.toInt()
        val sourceQuality = jellyfinSourceQuality(
            codec = audioStream?.optString("Codec"),
            bitrate = sourceBitrate,
            sampleRate = audioStream?.optInt("SampleRate")?.takeIf { it > 0 },
            bitDepth = audioStream?.optInt("BitDepth")?.takeIf { it > 0 },
        )
        val supportsDirectPlay = mediaSource.optBoolean("SupportsDirectPlay", false)
        val supportsDirectStream = mediaSource.optBoolean("SupportsDirectStream", false)
        val transcodingUrl = mediaSource.optString("TranscodingUrl").takeIf(String::isNotBlank)
        val directStreamUrl = mediaSource.optString("DirectStreamUrl").takeIf(String::isNotBlank)

        val playMethod: String
        val url: String
        val actualQuality: AudioQualityTier?
        val actualBitrate: Int?
        val format: String?
        when {
            !forceTranscode && supportsDirectPlay -> {
                playMethod = "DirectPlay"
                url = buildString {
                    append("${session.baseUrl}/Audio/${track.id.value}/stream")
                    append("?static=true")
                    mediaSourceId?.let { append("&mediaSourceId=$it") }
                    append("&playSessionId=$playSessionId")
                }
                actualQuality = sourceQuality ?: track.bestQuality
                actualBitrate = sourceBitrate ?: track.bestBitrate
                format = mediaSource.optString("Container").takeIf(String::isNotBlank)
                    ?: audioStream?.optString("Codec")?.takeIf(String::isNotBlank)
            }
            !forceTranscode && supportsDirectStream && directStreamUrl != null -> {
                playMethod = "DirectStream"
                url = absoluteUrl(session, directStreamUrl) ?: return null
                actualQuality = sourceQuality ?: track.bestQuality
                actualBitrate = sourceBitrate ?: track.bestBitrate
                format = mediaSource.optString("Container").takeIf(String::isNotBlank)
                    ?: audioStream?.optString("Codec")?.takeIf(String::isNotBlank)
            }
            transcodingUrl != null -> {
                playMethod = "Transcode"
                url = absoluteUrl(session, transcodingUrl) ?: return null
                actualQuality = audioQualityForBitrate(transcodeBitrate)
                actualBitrate = transcodeBitrate
                format = "mp3"
            }
            else -> return null
        }
        if (!forDownload) {
            reporter.start(
                session = session,
                itemId = track.id.value,
                playSessionId = playSessionId,
                mediaSourceId = mediaSourceId,
                playMethod = playMethod,
                durationMs = track.durationMs,
            )
        }
        return PlaybackResolution.Playable(
            url = url,
            requestHeaders = mapOf("X-Emby-Token" to session.accessToken),
            requestedQuality = quality,
            actualQuality = actualQuality,
            bitrate = actualBitrate,
            format = format,
        )
    }

    /** Legacy universal endpoint, only when PlaybackInfo is unavailable. */
    private fun resolveViaUniversal(
        session: JellyfinSession,
        track: MusicTrack,
        quality: AudioQualityTier,
        forDownload: Boolean = false,
    ): PlaybackResolution.Playable {
        val forceTranscode = contextProvider()?.let(JellyfinPreferences::forceTranscode) ?: false
        val bitrateCap = when {
            forceTranscode -> TRANSCODE_MAX_BITRATE
            quality == AudioQualityTier.Standard -> 128_000
            quality == AudioQualityTier.High -> 320_000
            else -> null
        }
        val playSessionId = UUID.randomUUID().toString()
        val url = buildString {
            append("${session.baseUrl}/Audio/${track.id.value}/universal")
            append("?UserId=${session.userId}")
            append("&DeviceId=${contextProvider()?.let(JellyfinPreferences::deviceId) ?: "lyra"}")
            append("&PlaySessionId=$playSessionId")
            append("&Container=mp3,aac,m4a,flac,ogg,opus,wav")
            append("&TranscodingContainer=mp3&TranscodingProtocol=http&AudioCodec=mp3")
            if (bitrateCap != null) append("&MaxStreamingBitrate=$bitrateCap")
            if (forceTranscode) append("&EnableDirectPlay=false&EnableDirectStream=false")
        }
        if (!forDownload) {
            reporter.start(
                session = session,
                itemId = track.id.value,
                playSessionId = playSessionId,
                mediaSourceId = null,
                playMethod = if (forceTranscode) "Transcode" else "DirectPlay",
                durationMs = track.durationMs,
            )
        }
        return PlaybackResolution.Playable(
            url = url,
            requestHeaders = mapOf("X-Emby-Token" to session.accessToken),
            requestedQuality = quality,
            // Legacy universal may transcode; without MediaSources the
            // delivered tier is unknown. Never fall back to the catalogue
            // bestQuality (Lossless claim for a possible MP3 transcode).
            actualQuality = bitrateCap?.let {
                audioQualityForBitrate(minOf(it, track.bestBitrate ?: it))
            },
            bitrate = bitrateCap?.let { minOf(it, track.bestBitrate ?: it) },
            format = "audio",
        )
    }

    /** Server-side lyrics (`/Audio/{id}/Lyrics`, Jellyfin 10.9+). */
    override suspend fun lyrics(track: MusicTrack): LyricsDocument = withContext(Dispatchers.IO) {
        if (track.id.source != source) return@withContext LyricsDocument(emptyList())
        val session = sessionProvider().takeIf { it.isLoggedIn }
            ?: return@withContext LyricsDocument(emptyList())
        registerTrustedHost(session)
        val json = runCatching { api.get(session, "/Audio/${track.id.value}/Lyrics") }
            .getOrNull() ?: return@withContext LyricsDocument(emptyList())
        val synced = json.optJSONObject("Metadata")?.optBoolean("IsSynced", true) ?: true
        val lines = json.optJSONArray("Lyrics")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                val line = array.optJSONObject(index) ?: return@mapNotNull null
                val text = line.optString("Text").trim()
                if (text.isBlank()) return@mapNotNull null
                // Start is in 100ns ticks; absent on unsynced lyrics.
                val startTicks = if (line.has("Start") && !line.isNull("Start")) {
                    line.optLong("Start", -1L)
                } else {
                    -1L
                }
                LyricLine(
                    timeMs = if (startTicks >= 0L) startTicks / 10_000L else 0L,
                    text = text,
                    timingKind = LyricTimingKind.LineSynchronized,
                )
            }
        }.orEmpty()
        LyricsDocument(
            lines = if (synced) lines.sortedBy(LyricLine::timeMs) else lines,
            quality = LyricQuality.LineSynchronized,
            isUnsynchronized = !synced,
        )
    }

    override suspend fun searchAlbums(query: String, page: Int, pageSize: Int): MusicPage<MusicAlbumSummary> =
        withContext(Dispatchers.IO) { itemPage("MusicAlbum", query, page, pageSize) { toAlbum(it) } }

    override suspend fun searchArtists(query: String, page: Int, pageSize: Int): MusicPage<MusicArtistSummary> =
        withContext(Dispatchers.IO) { itemPage("MusicArtist", query, page, pageSize) { toArtist(it) } }

    override suspend fun searchPlaylists(query: String, page: Int, pageSize: Int): MusicPage<MusicPlaylistSummary> =
        withContext(Dispatchers.IO) { itemPage("Playlist", query, page, pageSize) { toPlaylist(it) } }

    override suspend fun accountSummary() = sessionProvider().takeIf { it.isLoggedIn }?.let {
        com.lladlam.melox.core.music.model.MusicAccountSummary(source, it.userId, it.userName, subtitle = it.serverUrl)
    }

    override suspend fun userPlaylists(page: Int, pageSize: Int) =
        withContext(Dispatchers.IO) { itemPage("Playlist", "", page, pageSize) { toPlaylist(it) } }

    override suspend fun playlistDetail(playlist: MusicPlaylistSummary, page: Int, pageSize: Int): MusicPlaylistDetail =
        withContext(Dispatchers.IO) {
            val session = requireSession()
            val json = api.get(session, "/Playlists/${playlist.id.value}/Items", mapOf(
                "UserId" to session.userId,
                "StartIndex" to ((page - 1).coerceAtLeast(0) * pageSize).toString(),
                "Limit" to pageSize.toString(),
                "Fields" to ITEM_FIELDS,
            ))
            val tracks = json.optJSONArray("Items")?.let { array -> buildList {
                for (index in 0 until array.length()) array.optJSONObject(index)?.let { add(toTrack(it)) }
            } } ?: emptyList()
            MusicPlaylistDetail(playlist, tracks, json.optLong("TotalRecordCount").takeIf { it > 0 })
        }

    override suspend fun albumDetail(album: MusicAlbumSummary, page: Int, pageSize: Int): MusicAlbumDetail =
        withContext(Dispatchers.IO) {
            val result = queryTracks(mapOf("ParentId" to album.id.value), page, pageSize)
            MusicAlbumDetail(album, result.items, result.total ?: result.items.size.toLong())
        }

    override suspend fun artistDetail(artist: MusicArtistSummary, page: Int, pageSize: Int): MusicArtistDetail =
        withContext(Dispatchers.IO) {
            val result = queryTracks(mapOf("ArtistIds" to artist.id.value), page, pageSize)
            MusicArtistDetail(artist, result.items, result.total ?: result.items.size.toLong())
        }

    override suspend fun setFavorite(track: MusicTrack, favorite: Boolean) {
        withContext(Dispatchers.IO) {
            require(track.id.source == source) { "只能收藏 Jellyfin 曲目" }
            val session = requireSession()
            if (favorite) api.post(session, "/Users/${session.userId}/FavoriteItems/${track.id.value}")
            else api.delete(session, "/Users/${session.userId}/FavoriteItems/${track.id.value}")
        }
    }

    override suspend fun writablePlaylists(page: Int, pageSize: Int): MusicPage<MusicPlaylistSummary> =
        userPlaylists(page, pageSize)

    override suspend fun addTrackToPlaylist(track: MusicTrack, playlist: MusicPlaylistSummary) {
        withContext(Dispatchers.IO) {
            require(track.id.source == source && playlist.id.source == source) {
                "只能将 Jellyfin 曲目添加到 Jellyfin 歌单"
            }
            api.post(requireSession(), "/Playlists/${playlist.id.value}/Items?Ids=${track.id.value}")
        }
    }

    override suspend fun createPlaylist(name: String): MusicPlaylistSummary = withContext(Dispatchers.IO) {
        val session = requireSession()
        val json = api.post(session, "/Playlists?Name=${java.net.URLEncoder.encode(name, "UTF-8")}")
        toPlaylist(json)
    }

    override suspend fun renamePlaylist(playlist: MusicPlaylistSummary, name: String) {
        withContext(Dispatchers.IO) {
            api.post(requireSession(), "/Playlists/${playlist.id.value}", JSONObject().put("Name", name))
        }
    }

    override suspend fun removeTrackFromPlaylist(track: MusicTrack, playlist: MusicPlaylistSummary) {
        withContext(Dispatchers.IO) {
            require(track.id.source == source && playlist.id.source == source) {
                "只能从 Jellyfin 歌单移除 Jellyfin 曲目"
            }
            api.delete(requireSession(), "/Playlists/${playlist.id.value}/Items?EntryIds=${track.id.value}")
        }
    }

    override suspend fun reorderPlaylistTrack(playlist: MusicPlaylistSummary, track: MusicTrack, newIndex: Int) {
        withContext(Dispatchers.IO) {
            api.post(requireSession(), "/Playlists/${playlist.id.value}/Items/${track.id.value}/Move/$newIndex")
        }
    }

    private fun requireSession(): JellyfinSession = sessionProvider().takeIf { it.isLoggedIn }
        ?.also(::registerTrustedHost)
        ?: throw IllegalStateException("Jellyfin 尚未登录")

    /**
     * Self-signed playback: when the user opted into trusting this server at
     * login, register its exact host so the media/download/artwork clients
     * apply the same trust config as the login client.
     */
    private fun registerTrustedHost(session: JellyfinSession) {
        if (!session.trustUserServer) return
        // Origin-bound (scheme+host+port) with expiry, not bare hostname.
        JellyfinTrustRegistry.register(session.baseUrl)
    }

    private fun <T> itemPage(type: String, query: String, page: Int, pageSize: Int, map: (JSONObject) -> T): MusicPage<T> {
        val session = requireSession()
        val size = pageSize.coerceIn(1, 100)
        val json = api.get(session, "/Users/${session.userId}/Items", mapOf(
            "IncludeItemTypes" to type, "Recursive" to "true", "SearchTerm" to query,
            "StartIndex" to ((page - 1).coerceAtLeast(0) * size).toString(), "Limit" to size.toString(),
            "Fields" to ITEM_FIELDS,
        ))
        val array = json.optJSONArray("Items")
        val items = if (array == null) emptyList() else buildList {
            for (index in 0 until array.length()) array.optJSONObject(index)?.let { add(map(it)) }
        }
        return MusicPage(items, page, size, json.optLong("TotalRecordCount").takeIf { it > 0 })
    }

    private data class TrackQueryResult(val items: List<MusicTrack>, val total: Long?)

    private fun queryTracks(filters: Map<String, String>, page: Int, pageSize: Int): TrackQueryResult {
        val session = requireSession()
        val size = pageSize.coerceIn(1, 100)
        val json = api.get(session, "/Users/${session.userId}/Items", filters + mapOf(
            "IncludeItemTypes" to "Audio", "Recursive" to "true",
            "StartIndex" to ((page - 1).coerceAtLeast(0) * size).toString(), "Limit" to size.toString(),
            "Fields" to ITEM_FIELDS,
        ))
        val array = json.optJSONArray("Items")
        val items = if (array == null) emptyList() else buildList {
            for (index in 0 until array.length()) array.optJSONObject(index)?.let { add(toTrack(it)) }
        }
        return TrackQueryResult(items, json.optLong("TotalRecordCount").takeIf { it >= 0L })
    }

    private fun toTrack(item: JSONObject): MusicTrack {
        val itemId = item.optString("Id")
        val artistItems = item.optJSONArray("ArtistItems")
        val artist = item.optString("AlbumArtist").ifBlank { artistItems?.optJSONObject(0)?.optString("Name").orEmpty() }
        val artistName = artist.ifBlank { "未知歌手" }
        val album = item.optString("Album").takeIf(String::isNotBlank)
        val albumId = item.optString("AlbumId").takeIf(String::isNotBlank)
        // Credential-free artwork (header auth at fetch time); fall back to
        // the album cover when the track itself has no primary image.
        // Album-cover fallback only when the item proves the album has a
        // primary image (AlbumPrimaryImageTag); unverified fallback URLs
        // 404'd and shadowed any later real cover.
        val albumHasCover = item.optString("AlbumPrimaryImageTag").isNotBlank()
        val artwork = primaryImageUrl(itemId, item)
            ?: albumId?.takeIf { albumHasCover }?.let { primaryImageUrl(it, null) }
        val albumArtwork = albumId?.takeIf { albumHasCover }
            ?.let { primaryImageUrl(it, null) } ?: artwork
        val mediaSource = item.optJSONArray("MediaSources")?.optJSONObject(0)
        val audioStream = mediaSource?.optJSONArray("MediaStreams")?.let { streams ->
            (0 until streams.length())
                .mapNotNull(streams::optJSONObject)
                .firstOrNull { it.optString("Type").equals("Audio", ignoreCase = true) }
        } ?: item.optJSONArray("MediaStreams")?.let { streams ->
            (0 until streams.length())
                .mapNotNull(streams::optJSONObject)
                .firstOrNull { it.optString("Type").equals("Audio", ignoreCase = true) }
        }
        val bitrate = audioStream?.optLong("BitRate")?.takeIf { it > 0L }?.toInt()
            ?: mediaSource?.optLong("Bitrate")?.takeIf { it > 0L }?.toInt()
            ?: item.optLong("Bitrate").takeIf { it > 0L }?.toInt()
        return MusicTrack(
            id = MusicResourceId(MusicSource.Jellyfin, itemId),
            title = item.optString("Name").ifBlank { itemId },
            artists = listOf(MusicArtistRef(name = artistName)),
            album = album?.let {
                MusicAlbumRef(
                    id = albumId?.let { id -> MusicResourceId(MusicSource.Jellyfin, id) },
                    name = it,
                    artworkUrl = albumArtwork,
                )
            },
            artworkUrl = artwork,
            durationMs = item.optLong("RunTimeTicks").takeIf { it > 0L }?.div(10_000L),
            availability = TrackAvailability.Playable,
            bestBitrate = bitrate,
            // Real MediaSources quality; unknown stays unknown instead of
            // the previous blanket Lossless claim.
            bestQuality = jellyfinSourceQuality(
                codec = audioStream?.optString("Codec"),
                bitrate = bitrate,
                sampleRate = audioStream?.optInt("SampleRate")?.takeIf { it > 0 },
                bitDepth = audioStream?.optInt("BitDepth")?.takeIf { it > 0 },
            ),
        )
    }

    private fun toAlbum(item: JSONObject) = MusicAlbumSummary(
        MusicResourceId(source, item.optString("Id")), item.optString("Name"), imageUrl(item),
        listOf(MusicArtistRef(name = item.optString("AlbumArtist").ifBlank { "未知歌手" })),
        item.optString("PremiereDate").takeIf(String::isNotBlank), item.optLong("ChildCount").takeIf { it > 0 },
    )

    private fun toArtist(item: JSONObject) = MusicArtistSummary(
        MusicResourceId(source, item.optString("Id")), item.optString("Name"), imageUrl(item),
    )

    private fun toPlaylist(item: JSONObject) = MusicPlaylistSummary(
        MusicResourceId(source, item.optString("Id")), item.optString("Name"), imageUrl(item),
        trackCount = item.optInt("ChildCount").takeIf { it > 0 },
    )

    private fun imageUrl(item: JSONObject): String? =
        primaryImageUrl(item.optString("Id"), item)

    /**
     * Credential-free primary image URL, or null when the item is known to
     * have no primary image (ImageTags present without Primary).
     */
    private fun primaryImageUrl(itemId: String, item: JSONObject?): String? {
        if (itemId.isBlank()) return null
        val tags = item?.optJSONObject("ImageTags")
        if (tags != null && !tags.has("Primary")) return null
        val session = sessionProvider().takeIf { it.isLoggedIn } ?: return null
        registerTrustedHost(session)
        return "${session.baseUrl}/Items/$itemId/Images/Primary"
    }

    /**
     * Absolute same-origin URL, or null. The Playable carries the
     * X-Emby-Token header, so a server-supplied absolute URL on another
     * origin must never receive it — cross-origin stream URLs are
     * refused here (caller falls back) instead of leaking the token.
     */
    private fun absoluteUrl(session: JellyfinSession, url: String): String? {
        val absolute = if (url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)
        ) {
            url
        } else {
            session.baseUrl + "/" + url.trimStart('/')
        }
        if (!JellyfinTrustRegistry.isSameOrigin(session.baseUrl, absolute)) return null
        // TranscodingUrl can carry the session token as a query parameter;
        // header auth covers it, so never hand the credential out in a URL.
        return stripCredentialParams(absolute)
    }

    private companion object {
        const val ITEM_FIELDS = "MediaSources,MediaStreams,AlbumId,ImageTags,AlbumPrimaryImageTag,RunTimeTicks"
        const val TRANSCODE_MAX_BITRATE = 320_000
        const val MAX_STREAMING_BITRATE = 100_000_000
    }
}

/** Removes credential query parameters (`api_key`/`access_token`/`token`). */
internal fun stripCredentialParams(url: String): String {
    val queryStart = url.indexOf('?')
    if (queryStart < 0) return url
    val fragmentStart = url.indexOf('#', queryStart)
    val query = url.substring(queryStart + 1, if (fragmentStart < 0) url.length else fragmentStart)
    val kept = query.split('&').filter { param ->
        param.substringBefore('=').lowercase() !in setOf("api_key", "access_token", "token")
    }
    return buildString {
        append(url.substring(0, queryStart))
        if (kept.isNotEmpty()) append('?').append(kept.joinToString("&"))
        if (fragmentStart >= 0) append(url.substring(fragmentStart))
    }
}

private val JellyfinLosslessCodecs = setOf(
    "flac", "alac", "ape", "wav", "pcm_s16le", "pcm_s24le", "pcm_f32le",
    "dsd_lsbf", "dsd_msbf", "tta", "wv", "aiff",
)

/** Real quality from MediaSources codec/bitrate; null when unknown. */
internal fun jellyfinSourceQuality(
    codec: String?,
    bitrate: Int?,
    sampleRate: Int?,
    bitDepth: Int?,
): AudioQualityTier? {
    val normalized = codec?.trim()?.lowercase().orEmpty()
    if (normalized in JellyfinLosslessCodecs || normalized.startsWith("pcm")) {
        return if ((sampleRate ?: 0) > 48_000 || (bitDepth ?: 0) > 16) {
            AudioQualityTier.HiResolution
        } else {
            AudioQualityTier.Lossless
        }
    }
    return audioQualityForBitrate(bitrate)
}

/**
 * Playback reporting to the Jellyfin server (`/Sessions/Playing`,
 * `/Sessions/Playing/Progress`, `/Sessions/Playing/Stopped`) so play
 * counts / resume state stay in sync.
 *
 * [start] only records the session facts learned at resolve time
 * (PlaySessionId, MediaSourceId, play method); the actual reports are
 * sent by [report], driven by the playback service's real player
 * callbacks with real positions. The previous wall-clock loop reported
 * prefetched-but-never-played tracks and drifted on pause/seek.
 */
internal class JellyfinPlaybackReporter(
    private val apiProvider: () -> JellyfinApiClient,
) {
    private data class SessionFacts(
        val playSessionId: String,
        val mediaSourceId: String?,
        val playMethod: String,
        /** Account binding: origin + user. Reports for another account drop. */
        val accountKey: String,
        @Volatile var started: Boolean = false,
    )

    // Serialized: Started/Progress/Stopped must reach the server in order,
    // not race each other on a multi-thread IO dispatcher.
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(1),
    )
    private val facts = ConcurrentHashMap<String, SessionFacts>()

    private fun accountKey(session: JellyfinSession): String =
        "${JellyfinTrustRegistry.originOf(session.baseUrl)}|${session.userId}"

    fun start(
        session: JellyfinSession,
        itemId: String,
        playSessionId: String,
        mediaSourceId: String?,
        playMethod: String,
        durationMs: Long?,
    ) {
        // Record only; re-resolving (URL refresh) updates the facts so
        // later service reports use the live PlaySessionId. A re-resolve
        // under a different account replaces the binding outright.
        val key = accountKey(session)
        val existing = facts[itemId]
        facts[itemId] = SessionFacts(
            playSessionId, mediaSourceId, playMethod, key,
            started = existing?.takeIf {
                it.accountKey == key && it.playSessionId == playSessionId
            }?.started ?: false,
        )
    }

    fun report(
        session: JellyfinSession,
        itemId: String,
        positionMs: Long,
        event: JellyfinProvider.ReportEvent,
        paused: Boolean,
    ) {
        // No resolve-time facts => nothing truthful to report. Fabricating
        // a PlaySessionId/DirectPlay (the old behavior) polluted server
        // playback state for downloads, prefetches and post-stop events.
        val sessionFacts = facts[itemId] ?: return
        if (sessionFacts.accountKey != accountKey(session)) {
            // Account switched since resolve: never report the previous
            // account's session under the new account's token.
            facts.remove(itemId, sessionFacts)
            return
        }
        when (event) {
            JellyfinProvider.ReportEvent.Started -> {
                if (sessionFacts.started) return
                sessionFacts.started = true
            }
            JellyfinProvider.ReportEvent.Progress -> {
                if (!sessionFacts.started) return
            }
            JellyfinProvider.ReportEvent.Stopped -> Unit
        }
        val path = when (event) {
            JellyfinProvider.ReportEvent.Started -> "/Sessions/Playing"
            JellyfinProvider.ReportEvent.Progress -> "/Sessions/Playing/Progress"
            JellyfinProvider.ReportEvent.Stopped -> "/Sessions/Playing/Stopped"
        }
        val body = JSONObject()
            .put("ItemId", itemId)
            .put("PlaySessionId", sessionFacts.playSessionId)
            .put("MediaSourceId", sessionFacts.mediaSourceId ?: itemId)
            .put("PositionTicks", positionMs.coerceAtLeast(0L) * 10_000L)
            .put("IsPaused", paused)
            .put("CanSeek", true)
            .put("PlayMethod", sessionFacts.playMethod)
        scope.launch {
            runCatching { apiProvider().post(session, path, body) }
        }
        if (event == JellyfinProvider.ReportEvent.Stopped) {
            facts.remove(itemId, sessionFacts)
        }
    }
}
