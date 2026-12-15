package com.lladlam.melox.core.provider.applemusic

import com.lladlam.melox.core.music.model.optJsonString

import android.text.Html
import com.lladlam.melox.core.lyrics.LyricLine
import com.lladlam.melox.core.lyrics.LyricQuality
import com.lladlam.melox.core.lyrics.LyricSource
import com.lladlam.melox.core.lyrics.LyricSyllable
import com.lladlam.melox.core.lyrics.LyricsDocument
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicAlbumRef
import com.lladlam.melox.core.music.model.MusicAlbumDetail
import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistDetail
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicHomeFeed
import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicPlaylistDetail
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.PlaybackResolution
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import com.lladlam.melox.core.music.model.TrackAvailability
import com.lladlam.melox.core.music.model.MusicAccountSummary
import com.lladlam.melox.core.music.provider.CatalogSearchCapability
import com.lladlam.melox.core.music.provider.AlbumCapability
import com.lladlam.melox.core.music.provider.ArtistCapability
import com.lladlam.melox.core.music.provider.HomeFeedCapability
import com.lladlam.melox.core.music.provider.LyricsCapability
import com.lladlam.melox.core.music.provider.MusicCapability
import com.lladlam.melox.core.music.provider.MusicProvider
import com.lladlam.melox.core.music.provider.PlaybackCapability
import com.lladlam.melox.core.music.provider.PlaylistCapability
import com.lladlam.melox.core.music.provider.SearchCapability
import com.lladlam.melox.core.music.provider.UserLibraryCapability
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * Official Apple Music API adapter.
 *
 * Catalog/search/artwork/lyrics use the public REST API. Full-song playback is
 * deliberately delegated to Apple's official MusicKit playback AAR. Builds
 * without that AAR are honestly catalog + 30-second-preview only: the REST
 * preview URL is returned as a labelled [PlaybackResolution.Preview] (never
 * as a full Playable), so mixed queues play the preview through the normal
 * Media3 path instead of silently substituting another source.
 */
class AppleMusicApiClient(
    private val sessionProvider: () -> AppleMusicSession,
    private val httpClient: OkHttpClient = com.lladlam.melox.core.network.MeloXHttpClient.shared,
) : MusicProvider,
    SearchCapability,
    CatalogSearchCapability,
    AlbumCapability,
    ArtistCapability,
    LyricsCapability,
    PlaybackCapability,
    HomeFeedCapability,
    UserLibraryCapability,
    PlaylistCapability {
    override val source: MusicSource = MusicSource.AppleMusic
    override val displayName: String = source.displayName
    override val capabilities: Set<MusicCapability> = setOf(
        MusicCapability.Search,
        MusicCapability.Playback,
        MusicCapability.Lyrics,
        MusicCapability.Library,
        MusicCapability.Playlists,
        MusicCapability.Albums,
        MusicCapability.Artists,
        MusicCapability.HomeRecommendations,
    )

    override suspend fun searchSongs(query: String, page: Int, pageSize: Int): MusicPage<MusicTrack> =
        withContext(Dispatchers.IO) {
            val result = search(query, page, pageSize, "songs")
            MusicPage(result.items.mapNotNull(::parseTrack), page, pageSize, result.total)
        }

    override suspend fun searchPlaylists(query: String, page: Int, pageSize: Int): MusicPage<MusicPlaylistSummary> =
        withContext(Dispatchers.IO) {
            val result = search(query, page, pageSize, "playlists")
            MusicPage(result.items.mapNotNull(::parsePlaylist), page, pageSize, result.total)
        }

    override suspend fun searchAlbums(query: String, page: Int, pageSize: Int): MusicPage<MusicAlbumSummary> =
        withContext(Dispatchers.IO) {
            val result = search(query, page, pageSize, "albums")
            MusicPage(result.items.mapNotNull(::parseAlbum), page, pageSize, result.total)
        }

    override suspend fun searchArtists(query: String, page: Int, pageSize: Int): MusicPage<MusicArtistSummary> =
        withContext(Dispatchers.IO) {
            val result = search(query, page, pageSize, "artists")
            MusicPage(result.items.mapNotNull(::parseArtist), page, pageSize, result.total)
        }

    override suspend fun lyrics(track: MusicTrack): LyricsDocument = withContext(Dispatchers.IO) {
        require(track.id.source == MusicSource.AppleMusic) { "只能读取 Apple Music 曲目的歌词" }
        val metadata = track.providerMetadata as? ProviderTrackMetadata.AppleMusic
        val root = getJson(
            path = "v1/catalog/${sessionProvider().storefront}/songs/${metadata?.catalogId ?: track.id.value}",
            query = mapOf("include" to "lyrics"),
        )
        val lyrics = root.optJSONArray("data")?.optJSONObject(0)?.optJSONObject("relationships")
            ?.optJSONObject("lyrics")
            ?.optJSONArray("data")
            ?.optJSONObject(0)
            ?.optJSONObject("attributes")
            ?: return@withContext LyricsDocument(emptyList())
        parseLyrics(
            ttml = lyrics.optString("ttml"),
            text = lyrics.optString("text"),
        )
    }

    override suspend fun resolvePlayback(
        track: MusicTrack,
        quality: AudioQualityTier,
    ): PlaybackResolution {
        if (track.id.source != MusicSource.AppleMusic) {
            return PlaybackResolution.Unavailable("Apple Music provider 只能解析 Apple Music 曲目")
        }
        val metadata = track.providerMetadata as? ProviderTrackMetadata.AppleMusic
        val knownPreview = metadata?.previewUrl?.takeIf(String::isNotBlank)
        if (knownPreview != null) {
            return PlaybackResolution.Preview(knownPreview, PREVIEW_DURATION_MS)
        }
        // Playlist/album mappings may not carry the preview; fetch the
        // catalogue song once before declaring the track unplayable.
        val fetchedPreview = try {
            withContext(Dispatchers.IO) {
                val root = getJson(
                    path = "v1/catalog/${sessionProvider().storefront}/songs/${metadata?.catalogId ?: track.id.value}",
                )
                root.optJSONArray("data")?.optJSONObject(0)
                    ?.let(::parseTrack)
                    ?.providerMetadata as? ProviderTrackMetadata.AppleMusic
            }?.previewUrl?.takeIf(String::isNotBlank)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (fetchedPreview != null) {
            return PlaybackResolution.Preview(fetchedPreview, PREVIEW_DURATION_MS)
        }
        return PlaybackResolution.Unavailable(
            when {
                AppleMusicSdkBridge.isPlaybackSdkAvailable() ->
                    "Apple Music 全曲播放需通过 MusicKit 播放器，该曲目没有试听片段"
                AppleMusicSdkBridge.isPlaybackAarPresent() ->
                    "MusicKit 播放控制未接通，仅支持目录与 30 秒试听，该曲目没有试听片段"
                else -> "当前构建未集成 MusicKit，仅支持目录与 30 秒试听，该曲目没有试听片段"
            },
        )
    }

    override suspend fun homeFeed(
        playlistLimit: Int,
        newSongLimit: Int,
        rankingLimit: Int,
    ): MusicHomeFeed = withContext(Dispatchers.IO) {
        val root = getJson(
            path = "v1/catalog/${sessionProvider().storefront}/charts",
            query = mapOf(
                "types" to "playlists,songs",
                "limit" to maxOf(playlistLimit, newSongLimit, rankingLimit).coerceIn(1, 25).toString(),
            ),
        )
        val charts = root.optJSONObject("results")
        val playlists = charts?.optJSONArray("playlists")?.objects().orEmpty()
            .flatMap { it.optJSONArray("data")?.objects().orEmpty() }
            .mapNotNull(::parsePlaylist)
            .take(playlistLimit)
        val songs = charts?.optJSONArray("songs")?.objects().orEmpty()
            .flatMap { it.optJSONArray("data")?.objects().orEmpty() }
            .mapNotNull(::parseTrack)
            .take(newSongLimit)
        MusicHomeFeed(recommendedPlaylists = playlists, newSongs = songs)
    }

    override suspend fun accountSummary(): MusicAccountSummary? {
        val session = sessionProvider()
        return if (session.hasUserAuthorization) {
            MusicAccountSummary(
                source = MusicSource.AppleMusic,
                id = "apple-music-user",
                displayName = "Apple Music",
                subtitle = when {
                    AppleMusicSdkBridge.isPlaybackSdkAvailable() -> "MusicKit 全曲播放已集成"
                    AppleMusicSdkBridge.isPlaybackAarPresent() ->
                        "MusicKit 播放控制未接通：仅目录与 30 秒试听"
                    else -> "未集成 MusicKit：仅目录与 30 秒试听"
                },
            )
        } else null
    }

    override suspend fun userPlaylists(page: Int, pageSize: Int): MusicPage<MusicPlaylistSummary> = withContext(Dispatchers.IO) {
        requireUserAuthorization()
        val root = getJson(
            path = "v1/me/library/playlists",
            query = mapOf(
                "limit" to pageSize.coerceIn(1, 100).toString(),
                "offset" to ((page - 1).coerceAtLeast(0) * pageSize).toString(),
            ),
            userRequired = true,
        )
        val data = root.optJSONArray("data")?.objects().orEmpty().mapNotNull(::parsePlaylist)
        MusicPage(
            data,
            page,
            pageSize,
            root.optJSONObject("meta")?.optLong("total"),
            hasMore = root.optJsonString("next") != null,
        )
    }

    override suspend fun playlistDetail(
        playlist: MusicPlaylistSummary,
        page: Int,
        pageSize: Int,
    ): MusicPlaylistDetail = withContext(Dispatchers.IO) {
        require(playlist.id.source == MusicSource.AppleMusic) { "只能读取 Apple Music 歌单" }
        // userPlaylists() returns library IDs; those playlists are not catalog resources.
        val libraryPlaylist = playlist.creatorName.isNullOrBlank()
        val basePath = if (libraryPlaylist) {
            "v1/me/library/playlists/${playlist.id.value}"
        } else {
            "v1/catalog/${sessionProvider().storefront}/playlists/${playlist.id.value}"
        }
        val root = getJson(path = basePath, query = mapOf("include" to "tracks"), userRequired = libraryPlaylist)
        val summary = root.optJSONArray("data")?.optJSONObject(0)?.let(::parsePlaylist) ?: playlist
        // Walk every tracks page; the relationship embedded in the playlist
        // response is only the first page and used to truncate big playlists
        // while reporting the truncated count as the total.
        val allTracks = fetchAllRelationshipTracks(
            path = "$basePath/tracks",
            userRequired = libraryPlaylist,
            fallback = root.optJSONArray("data")?.optJSONObject(0)
                ?.relationshipData("tracks").orEmpty(),
        ).mapNotNull(::parseTrack)
        val safePage = page.coerceAtLeast(1)
        val safeSize = pageSize.coerceAtLeast(1)
        val from = ((safePage - 1) * safeSize).coerceAtMost(allTracks.size)
        val slice = allTracks.drop(from).take(safeSize)
        MusicPlaylistDetail(
            summary = summary,
            tracks = slice,
            total = allTracks.size.toLong(),
            hasMore = from + slice.size < allTracks.size,
        )
    }

    override suspend fun albumDetail(
        album: MusicAlbumSummary,
        page: Int,
        pageSize: Int,
    ): MusicAlbumDetail = withContext(Dispatchers.IO) {
        require(album.id.source == MusicSource.AppleMusic) { "只能读取 Apple Music 专辑" }
        val basePath = "v1/catalog/${sessionProvider().storefront}/albums/${album.id.value}"
        val root = getJson(path = basePath, query = mapOf("include" to "tracks"))
        val summary = root.optJSONArray("data")?.optJSONObject(0)?.let(::parseAlbum) ?: album
        val tracks = fetchAllRelationshipTracks(
            path = "$basePath/tracks",
            userRequired = false,
            fallback = root.optJSONArray("data")?.optJSONObject(0)
                ?.relationshipData("tracks").orEmpty(),
        ).mapNotNull(::parseTrack)
        MusicAlbumDetail(summary, tracks, tracks.size.toLong())
    }

    override suspend fun artistDetail(
        artist: MusicArtistSummary,
        page: Int,
        pageSize: Int,
    ): MusicArtistDetail = withContext(Dispatchers.IO) {
        require(artist.id.source == MusicSource.AppleMusic) { "只能读取 Apple Music 歌手" }
        val root = getJson(
            path = "v1/catalog/${sessionProvider().storefront}/artists/${artist.id.value}",
            query = mapOf("include" to "albums"),
        )
        val summary = root.optJSONArray("data")?.optJSONObject(0)?.let(::parseArtist) ?: artist
        MusicArtistDetail(summary, emptyList(), null)
    }

    private fun search(query: String, page: Int, pageSize: Int, type: String): SearchResponse {
        val safePage = page.coerceAtLeast(1)
        val safeSize = pageSize.coerceIn(1, 25)
        val root = getJson(
            path = "v1/catalog/${sessionProvider().storefront}/search",
            query = mapOf(
                "term" to query.trim(),
                "types" to type,
                "limit" to safeSize.toString(),
                "offset" to ((safePage - 1) * safeSize).toString(),
            ),
        )
        val result = root.optJSONObject("results")?.optJSONObject(type)
        return SearchResponse(
            items = result?.optJSONArray("data")?.objects().orEmpty(),
            total = result?.optJSONObject("meta")?.optLong("total"),
        )
    }

    private fun getJson(
        path: String,
        query: Map<String, String> = emptyMap(),
        userRequired: Boolean = false,
    ): JSONObject {
        val session = sessionProvider()
        if (!session.isConfigured) throw IOException("Apple Music 未配置 Developer Token")
        if (userRequired && !session.hasUserAuthorization) {
            throw IOException("Apple Music 未配置 Music User Token")
        }
        val urlBuilder = "https://api.music.apple.com/".toHttpUrl().newBuilder()
            .addPathSegments(path.trimStart('/'))
        query.forEach { (key, value) -> urlBuilder.addQueryParameter(key, value) }
        val requestBuilder = Request.Builder()
            .url(urlBuilder.build())
            .header("Authorization", "Bearer ${session.developerToken}")
            .header("Accept", "application/json")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.7")
        if (session.hasUserAuthorization) {
            // api.music.apple.com expects Music-User-Token. Media-User-Token
            // belongs to the amp-api/MusicKit-JS surface and is ignored here,
            // which silently broke every user-library request.
            requestBuilder.header("Music-User-Token", session.musicUserToken)
        }
        httpClient.newCall(requestBuilder.get().build()).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Apple Music API ${response.code}: ${body.take(240)}")
            }
            return JSONObject(body)
        }
    }

    /**
     * Fetches every page of a tracks relationship (limit/offset, following
     * the reported total / next link) instead of only the first embedded
     * page. Falls back to the embedded relationship data when the dedicated
     * tracks endpoint is unavailable for a resource.
     */
    private fun fetchAllRelationshipTracks(
        path: String,
        userRequired: Boolean,
        fallback: List<JSONObject>,
    ): List<JSONObject> {
        val collected = mutableListOf<JSONObject>()
        var offset = 0
        try {
            while (collected.size < MAX_RELATIONSHIP_TRACKS) {
                val root = getJson(
                    path = path,
                    query = mapOf(
                        "limit" to RELATIONSHIP_PAGE_SIZE.toString(),
                        "offset" to offset.toString(),
                    ),
                    userRequired = userRequired,
                )
                val batch = root.optJSONArray("data")?.objects().orEmpty()
                if (batch.isEmpty()) break
                collected += batch
                offset += batch.size
                val total = root.optJSONObject("meta")?.optLong("total")?.takeIf { it > 0L }
                val hasNext = root.optJsonString("next") != null
                if (!hasNext && (total == null || offset >= total)) break
                if (batch.size < RELATIONSHIP_PAGE_SIZE && !hasNext) break
            }
        } catch (failure: IOException) {
            if (collected.isEmpty() && fallback.isNotEmpty()) return fallback
            throw failure
        }
        return if (collected.isEmpty() && fallback.isNotEmpty()) fallback else collected
    }

    private fun requireUserAuthorization() {
        if (!sessionProvider().hasUserAuthorization) throw IOException("Apple Music 未授权个人音乐库")
    }

    private fun parseTrack(value: JSONObject): MusicTrack? {
        val id = value?.optJsonString("id") ?: return null
        val attributes = value.optJSONObject("attributes") ?: return null
        val title = attributes?.optJsonString("name") ?: return null
        val preview = attributes.optJSONArray("previews")?.optJSONObject(0)?.optString("url")
            ?.takeIf(String::isNotBlank)
        val artwork = artworkUrl(attributes.optJSONObject("artwork"))
        val artistName = attributes.optString("artistName").ifBlank { "未知歌手" }
        val albumName = attributes?.optJsonString("albumName")
        val storefront = sessionProvider().storefront
        val audioTraits = attributes.optJSONArray("audioTraits")?.let { traits ->
            (0 until traits.length()).mapNotNull { index -> traits.optString(index).takeIf(String::isNotBlank) }
        }.orEmpty().map(String::lowercase)
        // Without the MusicKit AAR this build can only play the 30-second
        // preview, so advertising the catalogue's lossless traits as the
        // deliverable quality would be a lie.
        val fullPlaybackAvailable = AppleMusicSdkBridge.isPlaybackSdkAvailable()
        val bestQuality = if (!fullPlaybackAvailable) {
            null
        } else when {
            audioTraits.any { it.contains("hi-res") || it.contains("hires") } -> AudioQualityTier.HiResolution
            audioTraits.any { it.contains("lossless") } -> AudioQualityTier.Lossless
            audioTraits.any { it.contains("atmos") || it.contains("spatial") } -> AudioQualityTier.Immersive
            else -> null
        }
        return MusicTrack(
            id = MusicResourceId(MusicSource.AppleMusic, id),
            title = title,
            artists = listOf(MusicArtistRef(name = artistName)),
            album = albumName?.let { MusicAlbumRef(name = it, artworkUrl = artwork) },
            artworkUrl = artwork,
            durationMs = attributes.optLong("durationInMillis").takeIf { it > 0L },
            availability = when {
                // A preview URL existing does not make the track preview-only
                // when full MusicKit playback is actually drivable.
                fullPlaybackAvailable && sessionProvider().hasUserAuthorization ->
                    TrackAvailability.Playable
                fullPlaybackAvailable -> TrackAvailability.SubscriptionRequired
                preview != null -> TrackAvailability.PreviewOnly
                else -> TrackAvailability.Unavailable
            },
            providerMetadata = ProviderTrackMetadata.AppleMusic(
                catalogId = attributes.optJSONObject("playParams")
                    ?.optJsonString("catalogId") ?: id,
                storefront = storefront,
                previewUrl = preview,
            ),
            bestQuality = bestQuality,
            // Catalog traits carry no bitrate; do not fabricate one.
            bestBitrate = null,
        )
    }

    private fun parsePlaylist(value: JSONObject): MusicPlaylistSummary? {
        val id = value?.optJsonString("id") ?: return null
        val attributes = value.optJSONObject("attributes") ?: return null
        val title = attributes?.optJsonString("name") ?: return null
        return MusicPlaylistSummary(
            id = MusicResourceId(MusicSource.AppleMusic, id),
            title = title,
            artworkUrl = artworkUrl(attributes.optJSONObject("artwork")),
            creatorName = attributes?.optJsonString("curatorName"),
            description = attributes.optJSONObject("description")?.optString("standard")
                ?.takeIf(String::isNotBlank),
            trackCount = attributes.optInt("trackCount").takeIf { it > 0 },
        )
    }

    private fun parseAlbum(value: JSONObject): MusicAlbumSummary? {
        val id = value?.optJsonString("id") ?: return null
        val attributes = value.optJSONObject("attributes") ?: return null
        val title = attributes?.optJsonString("name") ?: return null
        return MusicAlbumSummary(
            id = MusicResourceId(MusicSource.AppleMusic, id),
            title = title,
            artworkUrl = artworkUrl(attributes.optJSONObject("artwork")),
            artists = listOf(MusicArtistRef(name = attributes.optString("artistName").ifBlank { "未知歌手" })),
            releaseDate = attributes?.optJsonString("releaseDate"),
            trackCount = attributes.optInt("trackCount").takeIf { it > 0 }?.toLong(),
        )
    }

    private fun parseArtist(value: JSONObject): MusicArtistSummary? {
        val id = value?.optJsonString("id") ?: return null
        val attributes = value.optJSONObject("attributes") ?: return null
        val name = attributes?.optJsonString("name") ?: return null
        return MusicArtistSummary(
            id = MusicResourceId(MusicSource.AppleMusic, id),
            name = name,
            artworkUrl = artworkUrl(attributes.optJSONObject("artwork")),
        )
    }

    private fun artworkUrl(artwork: JSONObject?): String? {
        val template = artwork?.optJsonString("url") ?: return null
        return template.replace("{w}", "800").replace("{h}", "800").replace("{f}", "jpg")
    }

    /**
     * Parses Apple TTML preserving authored word timing and translations.
     * Regex-based on purpose: no XML parser, so no XXE surface. Word spans
     * (`<span begin end>`) become syllables, `<translation>`/`<transliteration>`
     * blocks keyed by `itunes:key` become line translation/romanization.
     */
    private fun parseLyrics(ttml: String, text: String): LyricsDocument {
        val translations = ttmlSideTexts(ttml, "translation")
        val romanizations = ttmlSideTexts(ttml, "transliteration")
        val lines = TtmlParagraph.findAll(ttml).mapNotNull { match ->
            val attrs = match.groupValues[1]
            val begin = attribute(attrs, "begin") ?: return@mapNotNull null
            val end = attribute(attrs, "end")
            val key = rawAttribute(attrs, "itunes:key") ?: rawAttribute(attrs, "xml:id")
            val syllables = TtmlSpan.findAll(match.groupValues[2]).mapNotNull { span ->
                val spanBegin = attribute(span.groupValues[1], "begin")
                    ?: return@mapNotNull null
                val spanText = decodeTtmlText(span.groupValues[2])
                if (spanText.isBlank()) return@mapNotNull null
                LyricSyllable(
                    text = spanText,
                    startTimeMs = spanBegin,
                    endTimeMs = attribute(span.groupValues[1], "end")
                        ?: end ?: (spanBegin + 300L),
                )
            }.toList()
            val content = if (syllables.isNotEmpty()) {
                syllables.joinToString(separator = "") { it.text }
                    .replace(Whitespace, " ").trim()
            } else {
                decodeTtmlText(match.groupValues[2]).replace(Whitespace, " ").trim()
            }
            content.takeIf(String::isNotBlank)?.let {
                LyricLine(
                    timeMs = begin,
                    durationMs = end?.minus(begin)?.takeIf { duration -> duration > 0L },
                    text = it,
                    syllables = syllables,
                    translation = key?.let(translations::get),
                    romanization = key?.let(romanizations::get),
                )
            }
        }.toList()
        if (lines.isNotEmpty()) {
            val wordTimed = lines.any { it.syllables.isNotEmpty() }
            return LyricsDocument(
                lines = lines,
                source = LyricSource.AppleMusic,
                quality = if (wordTimed) {
                    LyricQuality.WordSynchronized
                } else {
                    LyricQuality.LineSynchronized
                },
                pseudoTimingAllowed = !wordTimed,
            )
        }
        // Plain text has no clock: present it as an unsynced document instead
        // of inventing a 3-seconds-per-line timeline.
        val plain = text.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
        return LyricsDocument(
            lines = plain.map { LyricLine(timeMs = 0L, text = it) },
            source = LyricSource.AppleMusic,
            quality = LyricQuality.Fallback,
            pseudoTimingAllowed = false,
            isUnsynchronized = true,
        )
    }

    /** key -> text for TTML `<translation>` / `<transliteration>` blocks. */
    private fun ttmlSideTexts(ttml: String, blockName: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        val blockRegex = Regex(
            "<$blockName\\b([^>]*)>(.*?)</$blockName>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        for (block in blockRegex.findAll(ttml)) {
            val lang = rawAttribute(block.groupValues[1], "xml:lang").orEmpty().lowercase()
            val preferThis = lang.startsWith("zh")
            for (entry in TtmlTextEntry.findAll(block.groupValues[2])) {
                val key = rawAttribute(entry.groupValues[1], "for") ?: continue
                val value = decodeTtmlText(entry.groupValues[2])
                    .replace(Whitespace, " ").trim()
                if (value.isBlank()) continue
                if (preferThis || key !in result) result[key] = value
            }
        }
        return result
    }

    private fun decodeTtmlText(raw: String): String =
        Html.fromHtml(raw.replace(TtmlTag, ""), Html.FROM_HTML_MODE_LEGACY).toString()

    private fun rawAttribute(attributes: String, name: String): String? =
        Regex("(?:^|\\s)${Regex.escape(name)}\\s*=\\s*[\\\"']([^\\\"']+)[\\\"']", RegexOption.IGNORE_CASE)
            .find(attributes)?.groupValues?.getOrNull(1)

    private fun attribute(attributes: String, name: String): Long? {
        val raw = Regex("(?:^|\\s)$name\\s*=\\s*[\\\"']([^\\\"']+)[\\\"']", RegexOption.IGNORE_CASE)
            .find(attributes)?.groupValues?.getOrNull(1) ?: return null
        val parts = raw.split(":")
        val seconds = parts.lastOrNull()?.replace(',', '.')?.toDoubleOrNull() ?: return null
        val minutes = parts.dropLast(1).lastOrNull()?.toLongOrNull() ?: 0L
        val hours = parts.dropLast(2).lastOrNull()?.toLongOrNull() ?: 0L
        return ((hours * 3_600L + minutes * 60L) * 1_000L + (seconds * 1_000.0).toLong())
    }

    private data class SearchResponse(val items: List<JSONObject>, val total: Long?)

    private fun JSONObject.relationshipData(name: String): List<JSONObject> =
        optJSONObject("relationships")?.optJSONObject(name)?.optJSONArray("data")?.objects().orEmpty()

    private fun JSONArray.objects(): List<JSONObject> = buildList {
        for (index in 0 until length()) optJSONObject(index)?.let(::add)
    }

    private companion object {
        const val PREVIEW_DURATION_MS = 30_000L
        const val RELATIONSHIP_PAGE_SIZE = 100
        const val MAX_RELATIONSHIP_TRACKS = 10_000
        val TtmlParagraph = Regex("<p\\b([^>]*)>(.*?)</p>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val TtmlSpan = Regex("<span\\b([^>]*)>(.*?)</span>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val TtmlTextEntry = Regex("<text\\b([^>]*)>(.*?)</text>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val TtmlTag = Regex("<[^>]+>")
        val Whitespace = Regex("\\s+")
    }
}
