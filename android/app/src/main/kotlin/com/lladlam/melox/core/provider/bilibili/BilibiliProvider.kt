package com.lladlam.melox.core.provider.bilibili

import com.lladlam.melox.core.lyrics.LyricLine
import com.lladlam.melox.core.lyrics.LyricQuality
import com.lladlam.melox.core.lyrics.LyricTimingKind
import com.lladlam.melox.core.lyrics.LyricsDocument
import com.lladlam.melox.core.music.model.*
import com.lladlam.melox.core.music.provider.*
import com.lladlam.melox.core.network.readBoundedBytes
import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive

private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
private const val MAX_JSON_DEPTH = 48

class BilibiliProvider(
    private val sessionProvider: () -> BilibiliSession,
    private val httpClient: OkHttpClient = com.lladlam.melox.core.network.MeloXHttpClient.shared,
    private val associationProvider: (String, Long) -> BilibiliPlaybackAssociation? = { _, _ -> null },
    private val apiCache: BilibiliApiCache? = null,
    private val sessionRevisionProvider: () -> Long = { 0L },
    /**
     * 「B 站定向流量（实验性）」当前是否生效（开关打开 + 移动数据）。
     *
     * 默认关闭，保持既有选线行为；开启后只在候选地址之间挑选官方 CDN 线路，
     * 不会改写 WBI 请求的平台身份，也不会动 Cookie / Referer / User-Agent。
     */
    private val directedTrafficProvider: () -> Boolean = { false },
    /** Removes a persisted lyric-alignment association (revert / dead replacement). */
    private val associationRemover: ((String, Long) -> Unit)? = null,
    /** Sticky per-track opt-out on user revert; defaults to [associationRemover]. */
    private val associationOptOut: ((String, Long) -> Unit)? = null,
    /** Non-sticky removal for a dead replacement; defaults to [associationRemover]. */
    private val associationClearer: ((String, Long) -> Unit)? = null,
) : MusicProvider, SearchCapability, PlaybackCapability, DownloadCapability, LyricsCapability,
    UserLibraryCapability, PlaylistCapability, CatalogVerification {
    override val source = MusicSource.Bilibili
    override val displayName = source.displayName
    override val capabilities = setOf(
        MusicCapability.Search, MusicCapability.Playback, MusicCapability.Download,
        MusicCapability.Lyrics, MusicCapability.Library, MusicCapability.Playlists,
    )

    override suspend fun accountSummary(): MusicAccountSummary? {
        val session = sessionProvider()
        if (!session.isLoggedIn) return null
        val data = runCatching {
            cachedGet("account", "/x/web-interface/nav", emptyMap(), BilibiliApiCache.Account).data()
        }.getOrNull()
        val mid = data?.optLong("mid")?.takeIf { it > 0 }?.toString()
            ?: session.userId
        return MusicAccountSummary(
            source,
            mid,
            data?.optString("uname").orEmpty().ifBlank { "Bilibili 用户 $mid" },
            secure(data?.optString("face").orEmpty()),
        )
    }

    override suspend fun userPlaylists(page: Int, pageSize: Int): MusicPage<MusicPlaylistSummary> {
        val session = sessionProvider()
        if (!session.isLoggedIn) return MusicPage(emptyList(), page, pageSize, 0)
        val created = cachedGet(
            "folders", "/x/v3/fav/folder/created/list-all",
            mapOf("up_mid" to session.userId, "type" to "2"), BilibiliApiCache.Folders,
        ).data().optJSONArray("list") ?: JSONArray()
        // The library must also show folders collected from other users. The
        // old implementation only read `created/list-all`, so an account whose
        // favorites were all collected appeared as an empty playlist page.
        val collected = buildList {
            var page = 1
            while (page <= 5) {
                val response = runCatching {
                    cachedGet(
                        "folders-collected",
                        "/x/v3/fav/folder/collected/list",
                        mapOf(
                            "up_mid" to session.userId,
                            "pn" to page.toString(),
                            "ps" to "40",
                            "platform" to "web",
                        ),
                        BilibiliApiCache.Folders,
                    )
                }.getOrNull() ?: break
                val pageItems = response.data().optJSONArray("list") ?: JSONArray()
                if (pageItems.length() == 0) break
                addAll(pageItems.objects())
                if (pageItems.length() < 40) break
                page++
            }
        }
        val list = JSONArray().also { array ->
            created.objects().forEach { array.put(it) }
            collected.forEach { array.put(it) }
        }
        val all = list.objects().mapNotNull { item ->
            val id = item.optLong("id").takeIf { it > 0 } ?: return@mapNotNull null
            val season = item.optInt("type") == 21
            val owner = item.optLong("mid", item.optJSONObject("upper")?.optLong("mid") ?: 0)
            val value = if (season) "season:$owner:$id" else id.toString()
            MusicPlaylistSummary(
                MusicResourceId(source, value), item.optString("title"), secure(item.optString("cover")),
                trackCount = item.optInt("media_count"),
                creatorName = item.optJSONObject("upper")?.optString("name"),
                isEditable = false,
            )
        }.distinctBy { it.id }
        val start = ((page.coerceAtLeast(1) - 1) * pageSize).coerceAtMost(all.size)
        val selected = all.drop(start).take(pageSize).map { playlist ->
            runCatching { playlistSummaryWithCover(playlist) }.getOrDefault(playlist)
        }
        return MusicPage(selected, page, pageSize, all.size.toLong())
    }

    override suspend fun playlistDetail(playlist: MusicPlaylistSummary, page: Int, pageSize: Int): MusicPlaylistDetail {
        require(playlist.id.source == source)
        if (playlist.id.value.startsWith("season:")) return seasonDetail(playlist, page, pageSize)
        val params = mapOf(
            "media_id" to playlist.id.value, "pn" to page.toString(), "ps" to pageSize.coerceIn(1, 20).toString(),
            "order" to "mtime", "tid" to "0", "type" to "0", "platform" to "web",
        )
        val data = cachedGet("folder-detail", "/x/v3/fav/resource/list", params, BilibiliApiCache.FolderDetail).data()
        val medias = data.optJSONArray("medias") ?: JSONArray()
        val tracks = favoriteTracks(medias)
        val info = data.optJSONObject("info")
        val summary = playlist.copy(
            title = info?.optString("title").orEmpty().ifBlank { playlist.title },
            artworkUrl = secure(info?.optString("cover").orEmpty())
                ?: secure(medias.optJSONObject(0)?.optString("cover").orEmpty())
                ?: playlist.artworkUrl,
            creatorName = info?.optJSONObject("upper")?.optString("name").orEmpty()
                .ifBlank { playlist.creatorName.orEmpty() }
                .ifBlank { null },
            description = info?.optString("intro").orEmpty()
                .ifBlank { playlist.description.orEmpty() }
                .ifBlank { null },
            trackCount = info?.optInt("media_count")?.takeIf { it >= 0 } ?: playlist.trackCount,
        )
        return MusicPlaylistDetail(summary, tracks, info?.optLong("media_count"), data.optBoolean("has_more", medias.length() >= pageSize.coerceIn(1, 20)))
    }

    private fun seasonDetail(playlist: MusicPlaylistSummary, page: Int, pageSize: Int): MusicPlaylistDetail {
        val identity = playlist.id.value.split(':')
        require(identity.size == 3 && identity[1].toLongOrNull()?.let { it > 0 } == true && identity[2].toLongOrNull()?.let { it > 0 } == true) { "Bilibili 合集身份不完整" }
        val size = pageSize.coerceIn(1, 20)
        val data = cachedGet("season-detail", "/x/polymer/web-space/seasons_archives_list", mapOf(
            "mid" to identity[1], "season_id" to identity[2], "page_num" to page.coerceAtLeast(1).toString(),
            "page_size" to size.toString(), "sort_reverse" to "false",
        ), BilibiliApiCache.FolderDetail).data()
        val archives = data.optJSONArray("archives") ?: JSONArray()
        val meta = data.optJSONObject("meta")
        val total = data.optJSONObject("page")?.optLong("total") ?: meta?.optLong("total") ?: playlist.trackCount?.toLong()
        val summary = playlist.copy(
            title = meta?.optString("name").orEmpty().ifBlank { playlist.title },
            artworkUrl = secure(meta?.optString("cover").orEmpty()) ?: playlist.artworkUrl,
            description = meta?.optString("description").orEmpty().ifBlank { playlist.description },
            trackCount = total?.toInt(),
        )
        return MusicPlaylistDetail(summary, favoriteTracks(archives), total,
            if (total != null) page.toLong() * size < total else archives.length() >= size)
    }

    private fun favoriteTracks(medias: JSONArray): List<MusicTrack> = medias.objects().flatMap { media ->
        if (media.optInt("type", 2) != 2) return@flatMap emptyList()
        val bvid = media.optString("bvid").ifBlank { media.optString("bv_id") }
        if (bvid.isBlank()) return@flatMap emptyList()
        val cid = media.optJSONObject("ugc")?.optLong("first_cid")?.takeIf { it > 0 }
            ?: media.optLong("cid").takeIf { it > 0 }
        val owner = media.optJSONObject("upper")?.optString("name")
        if (cid != null && media.optInt("page", 1) <= 1) {
            listOf(mapTrack(media, bvid, cid, media.optLong("id", media.optLong("aid")), 1,
                durationMs = media.optLong("duration").takeIf { it > 0 }?.times(1_000), owner = owner))
        } else {
            try {
                videoTracks(bvid, media)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                // A deleted/private video must not discard every other item in the folder.
                // Multi-part fallback: media duration is the whole video,
                // not part 1 — unknown is honest, total is a lie.
                if (cid == null) emptyList() else listOf(mapTrack(media, bvid, cid, media.optLong("id"), 1,
                    durationMs = null, owner = owner, allowDurationFallback = false))
            }
        }
    }

    private fun playlistSummaryWithCover(playlist: MusicPlaylistSummary): MusicPlaylistSummary {
        if (!playlist.artworkUrl.isNullOrBlank()) return playlist
        if (playlist.id.value.startsWith("season:")) return playlist
        val params = mapOf(
            "media_id" to playlist.id.value, "pn" to "1", "ps" to "20",
            "order" to "mtime", "tid" to "0", "type" to "0", "platform" to "web",
        )
        val data = cachedGet("folder-detail", "/x/v3/fav/resource/list", params, BilibiliApiCache.FolderDetail).data()
        val cover = secure(data.optJSONObject("info")?.optString("cover").orEmpty())
            ?: secure(data.optJSONArray("medias")?.optJSONObject(0)?.optString("cover").orEmpty())
        return playlist.copy(artworkUrl = cover)
    }

    override suspend fun searchSongs(query: String, page: Int, pageSize: Int): MusicPage<MusicTrack> {
        if (query.isBlank()) return MusicPage(emptyList(), page, pageSize, 0)
        val params = mapOf(
            "keyword" to BilibiliApiCache.normalizeSearchQuery(query), "search_type" to "video",
            "page" to page.toString(), "page_size" to pageSize.toString(),
        )
        val data = cachedWbiGet("search", "/x/web-interface/wbi/search/type", params, BilibiliApiCache.Search).data()
        val results = data.optJSONArray("result") ?: JSONArray()
        // Expand multi-part results in parallel (one cached `view` per
        // video): serial expansion made a 20-result page 20 round-trips.
        // Cancellation is respected, not swallowed into empty results.
        val tracks = coroutineScope {
            results.objects().map { item ->
                async(Dispatchers.IO) {
                    ensureActive()
                    val bvid = item.optString("bvid").takeIf(String::isNotBlank)
                        ?: return@async emptyList()
                    // The search payload's duration is the whole multi-part
                    // video and it carries no per-part cid, so expand via
                    // `view` (cached): each part becomes its own track with
                    // its own duration instead of a P1-only track labelled
                    // with the total runtime.
                    val expanded = try {
                        videoTracks(bvid, item)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    ensureActive()
                    if (!expanded.isNullOrEmpty()) return@async expanded
                    val cid = item.optLong("cid").takeIf { it > 0 }
                    if (cid == null) emptyList()
                    else listOf(
                        mapTrack(
                            item, bvid, cid, item.optLong("aid"), 1,
                            allowDurationFallback = false,
                        ),
                    )
                }
            }.awaitAll().flatten()
        }
        return MusicPage(tracks, page, pageSize, data.optLong("numResults").takeIf { it > 0 })
    }

    suspend fun searchReplacementCandidates(query: String, pageSize: Int = 20): List<MusicTrack> =
        searchSongs(query, page = 1, pageSize = pageSize.coerceIn(1, 50)).items

    override suspend fun resolvePlayback(track: MusicTrack, quality: AudioQualityTier): PlaybackResolution {
        val metadata = track.providerMetadata as? ProviderTrackMetadata.Bilibili
            ?: parseIdentity(track.id.value)?.let { ProviderTrackMetadata.Bilibili(it.first, it.second) }
            ?: return PlaybackResolution.Unavailable("Bilibili 资源身份缺少 bvid+cid")
        val association = associationProvider(metadata.bvid, metadata.cid)
        if (association == null) return resolvePhysical(metadata.bvid, metadata.cid, quality)
        val replaced = resolvePhysical(association.replacementBvid, association.replacementCid, quality)
        if (replaced is PlaybackResolution.Playable) return replaced
        // Any replacement failure falls back to the original video for this
        // play: a risk-control/login/network hiccup on the replacement
        // must not brick a track whose original is playable. Only a
        // deletion-class failure drops the association; other failures
        // keep it (they say nothing about the replacement's existence).
        if (bilibiliReplacementGone(replaced)) {
            android.util.Log.i(
                "MeloXBilibiliPlayback",
                "replacement gone, reverting to original bvid=${metadata.bvid} cid=${metadata.cid}",
            )
            (associationClearer ?: associationRemover)?.invoke(metadata.bvid, metadata.cid)
        }
        val original = resolvePhysical(metadata.bvid, metadata.cid, quality)
        return if (original is PlaybackResolution.Playable) original else replaced
    }

    /** True when a lyric-alignment replacement is active for [track]. */
    fun hasLyricAlignment(track: MusicTrack): Boolean {
        val metadata = track.providerMetadata as? ProviderTrackMetadata.Bilibili
            ?: parseIdentity(track.id.value)?.let { ProviderTrackMetadata.Bilibili(it.first, it.second) }
            ?: return false
        return associationProvider(metadata.bvid, metadata.cid) != null
    }

    /**
     * Reverts the lyric-alignment source switch for [track]: the original
     * video becomes the playback/download source again. Returns false when
     * no association existed (or no remover was wired).
     */
    fun revertLyricAlignment(track: MusicTrack): Boolean {
        val metadata = track.providerMetadata as? ProviderTrackMetadata.Bilibili
            ?: parseIdentity(track.id.value)?.let { ProviderTrackMetadata.Bilibili(it.first, it.second) }
            ?: return false
        if (associationProvider(metadata.bvid, metadata.cid) == null) return false
        // Sticky opt-out, not a plain delete: the lyrics loader would
        // otherwise re-create the switch on the next play.
        val optOut = associationOptOut ?: associationRemover ?: return false
        optOut(metadata.bvid, metadata.cid)
        return true
    }

    /** Metadata of the video whose audio will actually be heard/downloaded. */
    data class ActualSource(
        val title: String,
        val artist: String,
        val artworkUrl: String?,
        val album: String = "",
        val durationMs: Long? = null,
    )

    /**
     * When lyric alignment swapped the source, download tags must describe
     * the replacement video, not the original track. Null when no swap is
     * active (tags then come from the track itself).
     */
    fun actualSourceMetadata(track: MusicTrack): ActualSource? {
        val metadata = track.providerMetadata as? ProviderTrackMetadata.Bilibili
            ?: parseIdentity(track.id.value)?.let { ProviderTrackMetadata.Bilibili(it.first, it.second) }
            ?: return null
        val association = associationProvider(metadata.bvid, metadata.cid) ?: return null
        val view = runCatching { view(association.replacementBvid) }.getOrNull()
        if (view == null) {
            // View lookup failed: tags must still describe the replacement
            // (association title), not silently revert to the original
            // track's title/artist/cover. The download tagger embeds
            // text tags even without artwork and uses ActualSource.album.
            return ActualSource(
                title = association.title.ifBlank { track.title },
                artist = track.artists.joinToString(" / ") { it.name }
                    .ifBlank { "未知 UP 主" },
                artworkUrl = track.artworkUrl,
                album = track.album?.name.orEmpty(),
                durationMs = association.replacementCatalogDurationMs,
            )
        }
        val page = view.optJSONArray("pages")?.objects()
            ?.firstOrNull { it.optLong("cid") == association.replacementCid }
        val part = page?.optString("part")?.takeIf(String::isNotBlank)
        val baseTitle = cleanTitle(view.optString("title")).ifBlank { association.title }
        return ActualSource(
            title = part?.takeIf { it != baseTitle }?.let { "$baseTitle - $it" } ?: baseTitle,
            artist = cleanTitle(view.optJSONObject("owner")?.optString("name").orEmpty())
                .ifBlank { "未知 UP 主" },
            artworkUrl = secure(view.optString("pic")) ?: track.artworkUrl,
            album = baseTitle,
            durationMs = page?.optLong("duration")?.takeIf { it > 0L }?.times(1_000L)
                ?: association.replacementCatalogDurationMs,
        )
    }

    override suspend fun resolveDownload(track: MusicTrack, quality: AudioQualityTier): PlaybackResolution {
        val resolution = resolvePlayback(track, quality)
        if (resolution !is PlaybackResolution.Playable || resolution.backupUrls.isEmpty()) return resolution
        // Downloads have no mid-stream failover, so probe the primary CDN
        // (one Range byte) and promote a working backup before handing the
        // URL to the downloader.
        if (probeMediaUrl(resolution.url, resolution.requestHeaders)) return resolution
        val working = resolution.backupUrls.firstOrNull { probeMediaUrl(it, resolution.requestHeaders) }
            ?: return resolution
        return resolution.copy(
            url = working,
            backupUrls = (listOf(resolution.url) + resolution.backupUrls).filter { it != working },
        )
    }

    /**
     * One-byte Range probe for download failover. A backup only counts as
     * working when it actually serves bytes: 206 with a Content-Range
     * starting at 0, or 200 (Range ignored — usable for a fresh download
     * from byte 0, but the body must not be an immediate EOF). An
     * error page / empty body / truncated EOF is not a working backup.
     * Mid-stream download failover likewise treats Range-ignored 200
     * and truncated EOF as failover triggers, not successful resumes.
     */
    private fun probeMediaUrl(url: String, headers: Map<String, String>): Boolean = runCatching {
        val request = Request.Builder().url(url)
            .header("Range", "bytes=0-0")
            .apply { headers.forEach { (key, value) -> header(key, value) } }
            .build()
        httpClient.newBuilder()
            .callTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .build()
            .newCall(request).execute().use { response ->
                when (response.code) {
                    206 -> {
                        val range = response.header("Content-Range").orEmpty()
                        val startsAtZero = range.startsWith("bytes 0-")
                        startsAtZero && response.body.byteStream().read() >= 0
                    }
                    200 -> response.body.byteStream().read() >= 0
                    else -> false
                }
            }
    }.getOrDefault(false)

    /**
     * CC subtitles as lyrics, from the video whose audio actually plays
     * (replacement when lyric alignment swapped the source). Empty when the
     * video has no subtitles or they require login.
     */
    override suspend fun lyrics(track: MusicTrack): LyricsDocument {
        val metadata = track.providerMetadata as? ProviderTrackMetadata.Bilibili
            ?: parseIdentity(track.id.value)?.let { ProviderTrackMetadata.Bilibili(it.first, it.second) }
            ?: return LyricsDocument(emptyList())
        val association = associationProvider(metadata.bvid, metadata.cid)
        val bvid = association?.replacementBvid ?: metadata.bvid
        val cid = association?.replacementCid ?: metadata.cid
        val data = runCatching {
            get("/x/player/v2", mapOf("bvid" to bvid, "cid" to cid.toString())).data()
        }.getOrNull() ?: return LyricsDocument(emptyList())
        val subtitles = data.optJSONObject("subtitle")?.optJSONArray("subtitles")?.objects()
            .orEmpty()
            .filter { it.optString("subtitle_url").isNotBlank() }
        if (subtitles.isEmpty()) return LyricsDocument(emptyList())
        val preferred = listOf("zh-CN", "zh-Hans", "ai-zh", "zh", "zh-TW", "zh-Hant")
        val chosen = preferred.firstNotNullOfOrNull { lan ->
            subtitles.firstOrNull { it.optString("lan").equals(lan, ignoreCase = true) }
        } ?: subtitles.first()
        val subtitleUrl = secure(chosen.optString("subtitle_url")) ?: return LyricsDocument(emptyList())
        val body = runCatching {
            val request = Request.Builder().url(subtitleUrl)
                .header("User-Agent", UserAgent)
                .header("Referer", "https://www.bilibili.com/video/$bvid")
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val text = response.body.byteStream()
                    .readBoundedBytes(MAX_RESPONSE_BYTES)
                    .toString(Charsets.UTF_8)
                requireBoundedJsonDepth(text)
                JSONObject(text).optJSONArray("body")
            }
        }.getOrNull() ?: return LyricsDocument(emptyList())
        val lines = body.objects().mapNotNull { line ->
            val text = line.optString("content").trim()
            if (text.isBlank()) return@mapNotNull null
            val fromMs = (line.optDouble("from", -1.0) * 1_000).toLong()
            if (fromMs < 0L) return@mapNotNull null
            val toMs = (line.optDouble("to", -1.0) * 1_000).toLong()
            LyricLine(
                timeMs = fromMs,
                durationMs = (toMs - fromMs).takeIf { it > 0L },
                text = text,
                timingKind = LyricTimingKind.LineSynchronized,
            )
        }.sortedBy(LyricLine::timeMs)
        return LyricsDocument(lines, quality = LyricQuality.LineSynchronized)
    }

    private fun resolvePhysical(bvid: String, cid: Long, quality: AudioQualityTier): PlaybackResolution {
        val loggedIn = sessionProvider().isLoggedIn
        val params = mapOf(
            "bvid" to bvid, "cid" to cid.toString(), "qn" to "127", "fnval" to "4048",
            "fnver" to "0", "fourk" to "1",
        )
        val response = try {
            var result = wbiGet("/x/player/wbi/playurl", params, retry403 = false)
            if (result.optInt("code") == -403) {
                apiCache?.invalidateMixin(sessionScope())
                result = wbiGet("/x/player/wbi/playurl", params, retry403 = false)
            }
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            // HTTP-level failures (412 risk control, 429, 404...) used to
            // escape as exceptions and stall the queue; classify them so the
            // resolver can skip/fall back instead.
            return bilibiliHttpFailure(error.message, loggedIn)
        }
        val responseCode = response.optInt("code")
        if (responseCode != 0) {
            return bilibiliApiFailure(responseCode, response.optString("message"), loggedIn)
        }
        val data = response.optJSONObject("data") ?: JSONObject()
        val directedTrafficActive = directedTrafficProvider()
        val candidates = buildList {
            addAudio(data.optJSONObject("dash")?.optJSONArray("audio"))
            addAudio(data.optJSONObject("dash")?.optJSONObject("flac")?.opt("audio"))
            addAudio(data.optJSONObject("dash")?.optJSONObject("dolby")?.optJSONArray("audio"))
        }.distinctBy { it.id to it.urls }
            .filter { it.id in SafeAndroidAudioIds }
        // The signed media URL is already authorized by the playurl response;
        // the CDN only needs Referer/User-Agent. Never send the full login
        // Cookie to media CDN hosts (playback and downloads share these
        // headers, and redirects would carry it cross-host).
        val requestHeaders = mapOf(
            "Referer" to "https://www.bilibili.com/video/$bvid",
            "User-Agent" to UserAgent,
        )
        val selected = quality.bilibiliAudioPreference()
            .firstNotNullOfOrNull { preferredId ->
                val group = candidates.filter { it.id == preferredId }
                // 定向流量生效时，同音质优先选带官方 CDN 线路的候选。
                if (directedTrafficActive) {
                    group.firstOrNull { BilibiliDirectedTrafficPolicy.hasOfficialCandidate(it.urls) }
                        ?: group.firstOrNull()
                } else {
                    group.firstOrNull()
                }
            }
            ?: candidates.maxByOrNull { it.bandwidth ?: 0 }
        if (selected == null) {
            // No DASH audio: some videos only expose progressive `durl`
            // (muxed mp4). Playing that beats a blanket LoginRequired.
            val durl = data.optJSONArray("durl")?.optJSONObject(0)
            val durlUrls = buildList {
                durl?.optString("url")?.takeIf(String::isNotBlank)?.let(::add)
                val backups = durl?.optJSONArray("backup_url")
                if (backups != null) {
                    for (index in 0 until backups.length()) {
                        backups.optString(index).takeIf(String::isNotBlank)?.let(::add)
                    }
                }
            }.distinct()
            val mediaUrl = BilibiliDirectedTrafficPolicy.selectMediaUrl(durlUrls, directedTrafficActive)
            if (mediaUrl != null) {
                return PlaybackResolution.Playable(
                    url = mediaUrl,
                    requestHeaders = requestHeaders,
                    requestedQuality = quality,
                    // Muxed durl bitrate is unknown; do not claim a tier.
                    actualQuality = null,
                    format = "mp4",
                    expiresAtEpochMs = BilibiliApiCache.playbackExpiry(mediaUrl),
                    backupUrls = durlUrls.filter { it != mediaUrl },
                )
            }
            return if (loggedIn) {
                PlaybackResolution.Unavailable("$BILIBILI_NO_AUDIO: 该视频没有可播放的音频流")
            } else {
                PlaybackResolution.LoginRequired
            }
        }
        val mediaUrl = BilibiliDirectedTrafficPolicy.selectMediaUrl(selected.urls, directedTrafficActive)
            ?: return PlaybackResolution.Unavailable("$BILIBILI_NO_AUDIO: 音频流地址为空")
        // Backup CDN URLs for the same audio id, exposed for player/resolver
        // failover when the primary errors mid-stream.
        val backupUrls = (selected.urls + candidates.filter { it.id == selected.id }.flatMap { it.urls })
            .distinct()
            .filter { it != mediaUrl }
        android.util.Log.i(
            "MeloXBilibiliPlayback",
            "selected bvid=$bvid cid=$cid requested=$quality " +
                "audioId=${selected.id} mime=${selected.mime} bandwidth=${selected.bandwidth} " +
                "backups=${backupUrls.size} directedTraffic=$directedTrafficActive",
        )
        return PlaybackResolution.Playable(
            url = mediaUrl,
            requestHeaders = requestHeaders,
            requestedQuality = quality,
            actualQuality = bilibiliAudioTier(selected.id, selected.bandwidth, selected.mime),
            bitrate = selected.bandwidth,
            format = selected.mime,
            expiresAtEpochMs = BilibiliApiCache.playbackExpiry(mediaUrl),
            backupUrls = backupUrls,
        )
    }

    private fun videoTracks(bvid: String, fallback: JSONObject): List<MusicTrack> {
        val view = view(bvid)
        val pages = view.optJSONArray("pages") ?: JSONArray()
        return pages.objects().mapIndexedNotNull { index, page ->
            val cid = page.optLong("cid").takeIf { it > 0 } ?: return@mapIndexedNotNull null
            mapTrack(
                fallback, bvid, cid, view.optLong("aid"), page.optInt("page", index + 1),
                page.optString("part").takeIf(String::isNotBlank), page.optLong("duration").takeIf { it > 0 }?.times(1000),
                view.optJSONObject("owner")?.optString("name"), view.optString("pic"),
                // Per-part track: the fallback item's duration is the whole
                // video total and must never label a single part.
                allowDurationFallback = false,
            )
        }
    }

    private fun view(bvid: String) = cachedGet(
        "view", "/x/web-interface/view", mapOf("bvid" to bvid), BilibiliApiCache.View,
    ).data()

    /**
     * 跨源兜底的二次校验：用 `view` 的真实标题/时长核对候选，避免把伴奏、别的歌
     * 或剪辑片段当成原曲播放。`view` 走 [BilibiliApiCache.View] 缓存，同一投稿
     * 再次校验 ≈ 0 网络请求。
     */
    override suspend fun verifyCatalogIdentity(
        track: MusicTrack,
        expectedTitle: String,
        expectedArtist: String,
        expectedDurationMs: Long?,
    ): Boolean? {
        val metadata = track.providerMetadata as? ProviderTrackMetadata.Bilibili ?: return null
        val data = runCatching { view(metadata.bvid) }.getOrNull() ?: return null
        val actualTitle = cleanTitle(data.optString("title"))
        if (actualTitle.isBlank()) return null
        val expected = TrackAggregation.normalize(expectedTitle)
        val actual = TrackAggregation.normalize(actualTitle)
        if (expected.isBlank()) return null
        val titleOk = actual.contains(expected) || expected.contains(actual)
        // Per-part duration: the top-level `duration` is the whole
        // multi-part video, which would reject every part of a compilation.
        val pages = data.optJSONArray("pages")?.objects().orEmpty()
        val actualSeconds = if (pages.isNotEmpty()) {
            // Multi-part: only this part's duration counts; a missing part
            // is unknown, not the whole-video total.
            pages.firstOrNull { it.optLong("cid") == metadata.cid }
                ?.optLong("duration", 0L)?.takeIf { it > 0L }
        } else {
            data.optLong("duration", 0L).takeIf { it > 0L }
        }
        if (expectedDurationMs != null && expectedDurationMs > 0L) {
            // Duration check is mandatory when an expectation exists:
            // unknown actual duration cannot verify identity.
            val actualMs = actualSeconds?.times(1_000L) ?: return null
            if (kotlin.math.abs(actualMs - expectedDurationMs) > 2_000L) return false
        }
        return titleOk
    }

    private fun mapTrack(item: JSONObject, bvid: String, cid: Long, aid: Long, page: Int, part: String? = null,
                         durationMs: Long? = null, owner: String? = null, pic: String? = null,
                         allowDurationFallback: Boolean = true): MusicTrack {
        val baseTitle = cleanTitle(item.optString("title").ifBlank { "Bilibili 视频" })
        val title = part?.takeIf { it != baseTitle }?.let { "$baseTitle - $it" } ?: baseTitle
        val artist = cleanTitle(
            owner.orEmpty().ifBlank {
                item.optString("author").ifBlank { item.optString("upper_name") }
            },
        ).ifBlank { "未知 UP 主" }
        return MusicTrack(
            MusicResourceId(source, "$bvid:$cid"), title, listOf(MusicArtistRef(name = artist)),
            artworkUrl = secure(pic.orEmpty().ifBlank { item.optString("pic").ifBlank { item.optString("cover") } }),
            durationMs = durationMs
                ?: parseDuration(item.optString("duration")).takeIf { allowDurationFallback },
            availability = TrackAvailability.Playable,
            providerMetadata = ProviderTrackMetadata.Bilibili(bvid, cid, aid.takeIf { it > 0 }, page),
            // Deliverable tier is known only from playurl (64k..FLAC);
            // claiming High/192k for every video was恒 High dishonesty.
            bestQuality = null,
            bestBitrate = null,
        )
    }

    private fun get(path: String, params: Map<String, String> = emptyMap()): JSONObject = request(path, params)
    private fun cachedGet(operation: String, path: String, params: Map<String, String>, policy: BilibiliApiCache.Policy): JSONObject {
        val cache = apiCache ?: return get(path, params)
        return cache.getOrLoad(BilibiliApiCache.cacheKey(sessionScope(), operation, params), policy) {
            request(path, params)
        }
    }
    private fun cachedWbiGet(operation: String, path: String, params: Map<String, String>, policy: BilibiliApiCache.Policy): JSONObject {
        val cache = apiCache ?: return wbiGet(path, params)
        return cache.getOrLoad(BilibiliApiCache.cacheKey(sessionScope(), operation, params), policy) {
            wbiGet(path, params)
        }
    }
    private fun wbiGet(path: String, params: Map<String, String>, retry403: Boolean = true): JSONObject {
        val signed = BilibiliWbiSigner.sign(params, currentMixinKey(), System.currentTimeMillis() / 1000)
        val result = request(path, signed)
        if (retry403 && result.optInt("code") == -403) {
            apiCache?.invalidateMixin(sessionScope())
            return wbiGet(path, params, false)
        }
        return result
    }

    private fun currentMixinKey(): String {
        val loader = {
            // The anonymous nav response is `code=-101` (not logged in), but it
            // still contains the public wbi_img keys. Do not run it through the
            // success-only API cache or every anonymous Bilibili search fails
            // before WBI signing.
            val nav = request("/x/web-interface/nav", emptyMap())
            nav.optJSONObject("data")?.optJSONObject("wbi_img")?.let {
                BilibiliWbiSigner.mixinKey(it.optString("img_url"), it.optString("sub_url"))
            }?.takeIf(String::isNotBlank) ?: throw IOException("无法获取 Bilibili WBI key")
        }
        return apiCache?.mixinKey(sessionScope(), loader) ?: loader()
    }

    private fun sessionScope(): String {
        val session = sessionProvider()
        return BilibiliSessionStore.scope(session.userId, sessionRevisionProvider())
    }

    private fun request(path: String, params: Map<String, String>): JSONObject {
        val url = "https://api.bilibili.com$path".toHttpUrl().newBuilder().apply { params.toSortedMap().forEach(::addQueryParameter) }.build()
        val session = sessionProvider()
        val request = Request.Builder().url(url).header("User-Agent", UserAgent).header("Referer", "https://www.bilibili.com/").apply {
            session.cookie.takeIf(String::isNotBlank)?.let { header("Cookie", it) }
        }.build()
        return httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Bilibili HTTP ${response.code}")
            val body = response.body
            if (body.contentLength() > MAX_RESPONSE_BYTES) {
                throw IOException("Bilibili response is too large")
            }
            val text = body.byteStream()
                .readBoundedBytes(MAX_RESPONSE_BYTES)
                .toString(Charsets.UTF_8)
            requireBoundedJsonDepth(text)
            JSONObject(text)
        }
    }

    /** Reject hostile/deep JSON before org.json's recursive parser can exhaust the stack/heap. */
    private fun requireBoundedJsonDepth(text: String) {
        var depth = 0
        var quoted = false
        var escaped = false
        for (character in text) {
            if (quoted) {
                if (escaped) escaped = false
                else if (character == '\\') escaped = true
                else if (character == '"') quoted = false
            } else when (character) {
                '"' -> quoted = true
                '{', '[' -> if (++depth > MAX_JSON_DEPTH) throw IOException("Bilibili JSON is too deeply nested")
                '}', ']' -> if (--depth < 0) throw IOException("Bilibili JSON is malformed")
            }
        }
        if (quoted || depth != 0) throw IOException("Bilibili JSON is incomplete")
    }

    private fun JSONObject.data(): JSONObject {
        val code = optInt("code")
        if (code != 0) throw IOException(optString("message").ifBlank { "Bilibili API $code" })
        return optJSONObject("data") ?: JSONObject()
    }

    /** 一条 DASH 音频轨：`urls` 为 `base_url` + 全部 `backup_url`（按服务端顺序）。 */
    private data class Audio(val id: Int, val urls: List<String>, val bandwidth: Int?, val mime: String?)
    private fun MutableList<Audio>.addAudio(value: Any?) {
        when (value) {
            is JSONArray -> addAudio(value)
            is JSONObject -> addAudio(value)
        }
    }
    private fun MutableList<Audio>.addAudio(array: JSONArray?) {
        if (array == null) return
        array.objects().forEach { addAudio(it) }
    }
    private fun MutableList<Audio>.addAudio(item: JSONObject) {
        val backups = item.optJSONArray("backup_url") ?: item.optJSONArray("backupUrl")
        val urls = buildList {
            item.optString("base_url").ifBlank { item.optString("baseUrl") }
                .takeIf(String::isNotBlank)?.let(::add)
            if (backups != null) {
                for (index in 0 until backups.length()) {
                    val value = backups.optString(index).orEmpty()
                    if (value.isNotBlank()) add(value)
                }
            }
        }.distinct()
        if (urls.isEmpty()) return
        add(
            Audio(
                item.optInt("id"),
                urls,
                item.optInt("bandwidth").takeIf { it > 0 },
                item.optString("mime_type").ifBlank { item.optString("mimeType") },
            ),
        )
    }

    companion object {
        const val UserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36"
        // 30251 (Hi-Res FLAC) deliberately excluded, as in 1.0.3: Android's
        // platform FLAC decoder can expose only a 32 KiB input buffer and
        // 30251 frames exceed it, putting Media3 in a fatal state.
        private val SafeAndroidAudioIds = setOf(30216, 30232, 30280, 30250)
        fun cleanTitle(value: String) = value.replace(Regex("</?em[^>]*>", RegexOption.IGNORE_CASE), "").trim()
        fun parseDuration(value: String): Long? {
            val parts = value.trim().split(':').mapNotNull(String::toLongOrNull)
            if (parts.size !in 2..3) return null
            return parts.fold(0L) { total, part -> total * 60 + part } * 1000
        }
        fun parseIdentity(value: String): Pair<String, Long>? {
            val separator = value.lastIndexOf(':')
            if (separator <= 0) return null
            return value.substring(0, separator) to (value.substring(separator + 1).toLongOrNull() ?: return null)
        }
    }
}

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull(::optJSONObject)
private fun secure(value: String): String? = when {
    value.startsWith("//") -> "https:$value"
    value.startsWith("http://", ignoreCase = true) -> "https://${value.substring(7)}"
    else -> value
}
    .takeIf(String::isNotBlank)
private fun AudioQualityTier.bilibiliAudioPreference() = when (this) {
    AudioQualityTier.Standard -> listOf(30216, 30232)
    AudioQualityTier.High -> listOf(30280, 30232, 30216)
    // 30251 FLAC excluded (see SafeAndroidAudioIds): 1.0.3 preference.
    // 30280 is 192 kbps AAC — High, never Lossless.
    AudioQualityTier.Lossless,
    AudioQualityTier.HiResolution,
    AudioQualityTier.Master -> listOf(30280, 30232, 30216)
    AudioQualityTier.Immersive -> listOf(30250, 30280, 30232, 30216)
}

/** Honest tier for a DASH audio id: only FLAC/Dolby claim above High. */
internal fun bilibiliAudioTier(id: Int, bandwidth: Int?, mime: String?): AudioQualityTier = when {
    id == 30250 -> AudioQualityTier.Immersive
    id == 30251 || mime.orEmpty().contains("flac", ignoreCase = true) ->
        if ((bandwidth ?: 0) > 1_500_000) AudioQualityTier.HiResolution else AudioQualityTier.Lossless
    id == 30280 -> AudioQualityTier.High
    (bandwidth ?: 0) >= 160_000 -> AudioQualityTier.High
    else -> AudioQualityTier.Standard
}

internal const val BILIBILI_RISK_CONTROL = "BILIBILI_RISK_CONTROL"
internal const val BILIBILI_VIDEO_UNAVAILABLE = "BILIBILI_VIDEO_UNAVAILABLE"
internal const val BILIBILI_NO_AUDIO = "BILIBILI_NO_AUDIO_STREAM"
internal const val BILIBILI_FORBIDDEN = "BILIBILI_FORBIDDEN"

/**
 * Failure classification. Previously every non-zero code (and no-DASH)
 * became LoginRequired, which stalls the whole queue even when logged in.
 * Only a genuine not-logged-in state is LoginRequired; risk control,
 * deleted/private videos and missing audio are distinct skip-able
 * [PlaybackResolution.Unavailable] reasons the resolver can fall back from.
 */
internal fun bilibiliApiFailure(code: Int, message: String, loggedIn: Boolean): PlaybackResolution {
    val detail = message.ifBlank { "Bilibili API $code" }
    return when {
        code == -101 -> PlaybackResolution.LoginRequired
        code == -352 || code == -412 || bilibiliRiskMessage(message) ->
            PlaybackResolution.Unavailable("$BILIBILI_RISK_CONTROL: $detail")
        message.contains("地区") -> PlaybackResolution.RegionRestricted
        code == -404 || code == 62002 || code == 62004 ->
            PlaybackResolution.Unavailable("$BILIBILI_VIDEO_UNAVAILABLE: $detail")
        code == -403 ->
            if (loggedIn) PlaybackResolution.Unavailable("$BILIBILI_FORBIDDEN: $detail")
            else PlaybackResolution.LoginRequired
        else -> PlaybackResolution.Unavailable(detail)
    }
}

internal fun bilibiliHttpFailure(message: String?, loggedIn: Boolean): PlaybackResolution {
    val httpCode = message?.let { Regex("HTTP (\\d{3})").find(it)?.groupValues?.get(1)?.toIntOrNull() }
    return when (httpCode) {
        412, 429 -> PlaybackResolution.Unavailable("$BILIBILI_RISK_CONTROL: Bilibili HTTP $httpCode")
        404 -> PlaybackResolution.Unavailable("$BILIBILI_VIDEO_UNAVAILABLE: Bilibili HTTP 404")
        401 -> PlaybackResolution.LoginRequired
        403 -> if (loggedIn) {
            PlaybackResolution.Unavailable("$BILIBILI_FORBIDDEN: Bilibili HTTP 403")
        } else {
            PlaybackResolution.LoginRequired
        }
        else -> PlaybackResolution.Unavailable(message ?: "Bilibili 请求失败")
    }
}

private fun bilibiliRiskMessage(message: String): Boolean =
    listOf("风控", "验证码", "captcha", "risk", "拦截", "请求被").any {
        message.contains(it, ignoreCase = true)
    }

/** Replacement-dead signals that justify reverting to the original video. */
internal fun bilibiliReplacementGone(resolution: PlaybackResolution): Boolean =
    resolution is PlaybackResolution.Unavailable && resolution.reason?.let { reason ->
        reason.startsWith(BILIBILI_VIDEO_UNAVAILABLE) || reason.startsWith(BILIBILI_NO_AUDIO)
    } == true
