package com.lladlam.melox.core.provider.kugou

import android.util.Log
import com.lladlam.melox.core.lyrics.KugouKrcLyricsParser
import com.lladlam.melox.core.lyrics.LrcLyricsParser
import com.lladlam.melox.core.lyrics.LyricsDocument
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicAlbumRef
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.PlaybackResolution
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import com.lladlam.melox.core.music.model.TrackAvailability
import com.lladlam.melox.core.music.model.optJsonString
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** Direct Android implementation of the request shapes from MakcRe/KuGouMusicApi. */
class KugouApiClient(
    private val sessionProvider: () -> KugouSession,
    private val httpClient: OkHttpClient = com.lladlam.melox.core.network.MeloXHttpClient.shared,
) {
    private val requests = KugouRequestClient(sessionProvider, httpClient)
    private val anonymousPlayback = KugouAnonymousPlaybackClient(httpClient)

    suspend fun searchSongs(
        query: String,
        page: Int = 1,
        pageSize: Int = 30,
    ): MusicPage<MusicTrack> {
        val normalized = query.trim()
        val safePage = page.coerceAtLeast(1)
        val safeSize = pageSize.coerceIn(1, 50)
        if (normalized.isBlank()) return MusicPage(emptyList(), safePage, safeSize, 0)
        val response = requests.get(
            path = "/complexsearch/v3/search/song",
            params = mapOf(
                "userid" to "0",
                "area_code" to "1",
                "appid" to "1005",
                "dopicfull" to "1",
                "page" to safePage.toString(),
                "token" to "0",
                "privilegefilter" to "0",
                "requestid" to "0",
                "pagesize" to safeSize.toString(),
                "user_labels" to "",
                "clienttime" to "0",
                "sec_aggre" to "1",
                "iscorrection" to "1",
                "uuid" to "0",
                "mid" to "0",
                "keyword" to normalized,
                "dfid" to "-",
                "clientver" to "11409",
                "platform" to "AndroidFilter",
                "tag" to "",
            ),
            headers = mapOf(
                "x-router" to "complexsearch.kugou.com",
                "Referer" to "https://kugou.com",
                "User-Agent" to "Mozilla/5.0 (iPhone; CPU iPhone OS 9_1 like Mac OS X) AppleWebKit/601.1.46 (KHTML, like Gecko) Version/9.0 Mobile/13B143 Safari/601.1",
            ),
            includeDefaults = false,
        )
        val data = response.optJSONObject("data") ?: response
        val list = data.optJSONArray("lists")
            ?: data.optJSONArray("list")
            ?: data.optJSONArray("info")
            ?: JSONArray()
        val tracks = buildList {
            for (index in 0 until list.length()) {
                val item = list.optJSONObject(index) ?: continue
                parseSearchTrack(item)?.let(::add)
                val groups = item.optJSONArray("Grp") ?: item.optJSONArray("grp")
                for (groupIndex in 0 until (groups?.length() ?: 0)) {
                    groups?.optJSONObject(groupIndex)?.let(::parseSearchTrack)?.let(::add)
                }
            }
        }.distinctBy { it.id.value }
        val total = firstLong(data, "total", "total_count", "totalnum").takeIf { it >= 0L }
        return MusicPage(
            items = tracks,
            page = safePage,
            pageSize = safeSize,
            total = total,
        )
    }

    suspend fun lyrics(track: MusicTrack): LyricsDocument {
        val metadata = track.requireKugouMetadata()
        val search = requests.get(
            baseUrl = "https://lyrics.kugou.com",
            path = "/v1/search",
            params = buildMap {
                put("album_audio_id", (metadata.albumAudioId ?: 0L).toString())
                put("appid", KugouRequestClient.AppId.toString())
                put("clientver", KugouRequestClient.ClientVersion.toString())
                put("duration", ((track.durationMs ?: 0L) / 1_000L).toString())
                put("hash", metadata.hash)
                put("keyword", "${track.artistText} - ${track.title}")
                put("lrctxt", "1")
                put("man", "no")
            },
            includeDefaults = false,
            sign = false,
        )
        val candidates = search.optJSONArray("candidates")
            ?: search.optJSONObject("data")?.optJSONArray("candidates")
            ?: JSONArray()
        val candidate = (0 until candidates.length())
            .mapNotNull(candidates::optJSONObject)
            .maxByOrNull { it.optInt("score", 0) }
            ?: return LyricsDocument(emptyList())
        val id = candidate.optJsonString("id") ?: candidate.optLong("id", 0L).takeIf { it > 0L }?.toString().orEmpty()
        val accessKey = candidate.optString("accesskey")
            .ifBlank { candidate.optString("access_key") }
        if (id.isBlank() || id == "0" || accessKey.isBlank()) return LyricsDocument(emptyList())

        val downloaded = requests.get(
            baseUrl = "https://lyrics.kugou.com",
            path = "/download",
            params = mapOf(
                "ver" to "1",
                "client" to "android",
                "id" to id,
                "accesskey" to accessKey,
                "fmt" to "krc",
                "charset" to "utf8",
            ),
        )
        val content = downloaded.optString("content")
            .ifBlank { downloaded.optJSONObject("data")?.optString("content").orEmpty() }
        if (content.isBlank()) return LyricsDocument(emptyList())
        val contentType = downloaded.optInt(
            "contenttype",
            downloaded.optJSONObject("data")?.optInt("contenttype", 0) ?: 0,
        )
        return if (contentType == 0) {
            KugouKrcLyricsParser.decodeAndParse(content)
        } else {
            LrcLyricsParser.parse(decodeBase64Utf8(content))
        }
    }

    suspend fun resolvePlayback(
        track: MusicTrack,
        quality: AudioQualityTier,
    ): PlaybackResolution {
        val metadata = track.requireKugouMetadata()
        val session = sessionProvider()
        val hash = metadata.hash.lowercase()
        // 未登录：先走无需账号的公共 tracker。免费曲目返回完整音频；会员/版权
        // 曲目服务端会返回 status != 1，因此这条路径不会绕过任何限制。
        if (!session.isLoggedIn) {
            val anonymous = runCatching {
                anonymousPlayback.resolve(hash, quality, track.durationMs)
            }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.onFailure {
                Log.w(TAG, "Anonymous playback failed: hash=$hash", it)
            }.getOrNull()
            if (anonymous != null) {
                Log.i(
                    TAG,
                    "Anonymous playback URL resolved: hash=$hash bitrate=${anonymous.bitRate} format=${anonymous.format}",
                )
                return PlaybackResolution.Playable(
                    url = anonymous.url,
                    requestedQuality = quality,
                    actualQuality = kugouAnonymousActualTier(anonymous.bitRate, anonymous.format),
                    bitrate = anonymous.bitRate,
                    format = anonymous.format,
                    requestHeaders = mapOf(
                        "User-Agent" to KugouRequestClient.UserAgent,
                        "Referer" to "https://www.kugou.com/",
                        "Accept" to "*/*",
                        "Accept-Encoding" to "identity",
                    ),
                )
            }
        }
        val key = md5Hex(
            hash + "57ae12eb6890223e355ccfcb74edf70d" +
                KugouRequestClient.AppId + session.mid + session.userId,
        )
        var lastError: IOException? = null
        var preview: KugouResolvedUrl? = null
        for (candidate in quality.kugouPlaybackCandidates()) {
            val response = runCatching {
                requests.get(
                    path = "/v5/url",
                    params = mapOf(
                        "album_id" to (metadata.albumId?.toLongOrNull() ?: 0L).toString(),
                        "area_code" to "1",
                        "hash" to hash,
                        "ssa_flag" to "is_fromtrack",
                        "version" to "11430",
                        "page_id" to "151369488",
                        "quality" to candidate.apiValue,
                        "album_audio_id" to (metadata.albumAudioId ?: 0L).toString(),
                        "behavior" to "play",
                        "pid" to "2",
                        "cmd" to "26",
                        "pidversion" to "3001",
                        "IsFreePart" to "0",
                        "ppage_id" to "463467626,350369493,788954147",
                        "cdnBackup" to "1",
                        "module" to "",
                        "clientver" to "11430",
                        "key" to key,
                    ),
                    headers = mapOf("x-router" to "trackercdn.kugou.com"),
                )
            }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrElse { error ->
                lastError = IOException(error.message ?: "酷狗音乐请求失败", error)
                Log.w(TAG, "Playback unavailable: hash=$hash quality=${candidate.apiValue}", error)
                null
            } ?: continue
            val resolved = parseResolvedUrl(response, track.durationMs)
            val url = resolved?.url
            if (resolved != null && !resolved.full) {
                // A preview at this tier does not end the search: a lower
                // tier may still be full. Remember it and keep going so the
                // final result is an honest Preview, never a Playable that
                // stops after 30 seconds (and never a downloaded fragment).
                preview = preview ?: resolved
                lastError = IOException("酷狗音乐只返回了试听音源")
                continue
            }
            if (url == null) {
                lastError = IOException("酷狗音乐没有返回 ${candidate.apiValue} 可播放链接")
                Log.w(TAG, "Playback returned no URL: hash=$hash quality=${candidate.apiValue}")
                continue
            }
            if (candidate != quality.kugouQuality()) {
                Log.i(TAG, "Playback quality fallback: hash=$hash requested=${quality.name} actual=${candidate.actualTier}")
            }
            Log.i(
                TAG,
                "Playback URL resolved: hash=$hash quality=${candidate.apiValue} " +
                    "format=${formatFromUrl(url)} endpoint=${url.redactedEndpoint()}",
            )
            // No Cookie header: the resolved CDN/backup URL is self-authorized
            // (the anonymous path above already plays without one), and the
            // full session cookie must not leak to media CDN hosts.
            return PlaybackResolution.Playable(
                url = secureUrl(url),
                requestedQuality = quality,
                actualQuality = candidate.actualTier,
                format = formatFromUrl(url),
                requestHeaders = mapOf(
                    "User-Agent" to KugouRequestClient.UserAgent,
                    "Referer" to "https://www.kugou.com/",
                    "Accept" to "*/*",
                    "Accept-Encoding" to "identity",
                ),
            )
        }
        val legacy = runCatching {
            resolveLegacyPlaybackUrl(metadata, session, track.durationMs)
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.onFailure { error ->
            Log.w(TAG, "Legacy playback fallback failed: hash=$hash", error)
        }.getOrNull()
        if (legacy != null && !legacy.full) preview = preview ?: legacy
        val legacyUrl = legacy?.takeIf { it.full }?.url
        if (!legacyUrl.isNullOrBlank()) {
            Log.i(TAG, "Legacy playback URL resolved: hash=$hash endpoint=${legacyUrl.redactedEndpoint()}")
            return PlaybackResolution.Playable(
                url = secureUrl(legacyUrl),
                requestedQuality = quality,
                // Legacy endpoint bitrate unknown; do not claim a tier.
                actualQuality = null,
                format = formatFromUrl(legacyUrl),
                requestHeaders = mapOf(
                    "User-Agent" to KugouRequestClient.UserAgent,
                    "Referer" to "https://www.kugou.com/",
                    "Accept" to "*/*",
                    "Accept-Encoding" to "identity",
                ),
            )
        }

        preview?.let { return PlaybackResolution.Preview(secureUrl(it.url), it.durationMs) }
        val message = lastError?.message ?: "酷狗音乐没有返回可播放链接"
        val normalized = message.lowercase()
        return when {
            !session.isLoggedIn && message.requiresKugouLogin() ->
                PlaybackResolution.LoginRequired
            "地区" in normalized || "region" in normalized ->
                PlaybackResolution.RegionRestricted
            "版权" in normalized || "copyright" in normalized ->
                PlaybackResolution.CopyrightRestricted
            "vip" in normalized || "会员" in normalized || "付费" in normalized ->
                PlaybackResolution.SubscriptionRequired
            else -> PlaybackResolution.Unavailable(message)
        }
    }

    private fun parseSearchTrack(item: JSONObject): MusicTrack? {
        val hash = kugouFirstString(item, "FileHash", "Hash", "hash", "filehash").uppercase()
        if (hash.isBlank()) return null
        val (title, singerName) = recoverKugouTrackText(
            kugouFirstString(item, "SongName", "songname", "AudioName", "audio_name", "FileName", "filename"),
            kugouSingerName(item, "SingerName", "singername", "SingerName2", "author_name", "AuthorName"),
        ).let { (value, singer) -> (value.ifBlank { "未知歌曲" }) to singer }
        val artistNames = singerName
            .split(Regex("\\s*(?:、|/|&|,|;|；)\\s*"))
            .map(String::trim)
            .filter(String::isNotBlank)
            .ifEmpty { listOf("未知歌手") }
        val albumName = kugouFirstString(item, "AlbumName", "album_name", "albumname")
        val albumId = kugouFirstString(item, "AlbumID", "album_id", "albumid").takeIf(String::isNotBlank)
        val albumAudioId = kugouFirstLong(
            item,
            "album_audio_id",
            "MixSongID",
            "mixsongid",
            "AlbumAudioID",
            "Audioid",
            "audio_id",
        ).takeIf { it > 0L }
        val durationSeconds = kugouFirstLong(item, "Duration", "duration", "time_length").takeIf { it > 0L }
        val artwork = kugouArtworkUrl(item)
        val quality = kugouSearchQuality(item)
        return MusicTrack(
            id = MusicResourceId(MusicSource.Kugou, hash),
            title = title,
            artists = artistNames.map { MusicArtistRef(name = it) },
            album = albumName.takeIf(String::isNotBlank)?.let {
                MusicAlbumRef(
                    id = albumId?.let { value -> MusicResourceId(MusicSource.Kugou, value) },
                    name = it,
                    artworkUrl = artwork,
                )
            },
            artworkUrl = artwork,
            durationMs = durationSeconds?.times(1_000L),
            availability = TrackAvailability.Playable,
            providerMetadata = ProviderTrackMetadata.Kugou(
                hash = hash,
                albumAudioId = albumAudioId,
                albumId = albumId,
            ),
            bestQuality = quality?.tier,
            bestBitrate = quality?.bitrate,
        )
    }

    private data class KugouResolvedUrl(
        val url: String,
        val full: Boolean,
        val durationMs: Long?,
    )

    /**
     * Extract a playback URL from a /v5/url-style payload and classify
     * full vs preview. Only known URL-bearing keys are consulted — the old
     * recursive "first http string anywhere" grab could return a cover,
     * lyric or unrelated CDN link and call it audio.
     */
    private fun parseResolvedUrl(response: JSONObject, trackDurationMs: Long?): KugouResolvedUrl? {
        val url = findPlaybackUrl(response) ?: return null
        val fullFlag = response.optInt("is_full_audio", -1)
        val durationSeconds = listOf("timeLength", "timelength", "duration")
            .firstNotNullOfOrNull { key ->
                response.optLong(key, 0L).takeIf { it > 0L }
            }
        val durationMs = durationSeconds?.times(1_000L)
        val fileSize = listOf("fileSize", "filesize", "size")
            .firstNotNullOfOrNull { key -> response.optLong(key, 0L).takeIf { it > 0L } }
        val bitRate = listOf("bitRate", "bitrate", "br")
            .firstNotNullOfOrNull { key ->
                response.optInt(key, 0).takeIf { it > 0 }
                    ?.let { if (it < 10_000) it * 1_000 else it }
            }
        val full = when {
            fullFlag == 1 -> true
            fullFlag == 0 -> false
            "/p_0_" in url -> false
            durationMs != null && trackDurationMs != null &&
                durationMs + 2_000L < trackDurationMs -> false
            !kugouAnonymousLooksComplete(fileSize, bitRate, trackDurationMs) -> false
            else -> true
        }
        return KugouResolvedUrl(url, full, durationMs)
    }

    private fun findPlaybackUrl(root: JSONObject): String? {
        val containers = listOfNotNull(
            root,
            root.optJSONObject("data"),
            root.optJSONObject("data")?.optJSONObject("data"),
        )
        val preferredKeys = listOf(
            "url", "play_url", "playUrl", "backup_url", "backupUrl",
            "backupUrlList", "url_list", "urls",
        )
        for (container in containers) {
            for (key in preferredKeys) {
                when (val value = container.opt(key)) {
                    is String -> value.takeIf(::isValidatedPlaybackUrl)?.let { return it }
                    is JSONArray -> for (index in 0 until value.length()) {
                        val entry = value.opt(index)
                        val candidate = when (entry) {
                            is String -> entry
                            is JSONObject -> preferredKeys.firstNotNullOfOrNull { inner ->
                                entry.optString(inner).takeIf(String::isNotBlank)
                            }
                            else -> null
                        }
                        candidate?.takeIf(::isValidatedPlaybackUrl)?.let { return it }
                    }
                }
            }
        }
        return null
    }

    private fun isValidatedPlaybackUrl(value: String): Boolean {
        if (!value.isPlaybackUrl()) return false
        val uri = runCatching { java.net.URI(value) }.getOrNull() ?: return false
        if (uri.userInfo != null) return false
        // Literal private/loopback hosts are never a Kugou CDN.
        return com.lladlam.melox.core.network.SsrfGuard.isAllowedLiteralHost(
            uri.host,
            com.lladlam.melox.core.network.SsrfGuard.Policy.PublicOnly,
        )
    }

    /** Older free tracks are still returned by Kugou's mobile playInfo endpoint. */
    private fun resolveLegacyPlaybackUrl(
        metadata: ProviderTrackMetadata.Kugou,
        session: KugouSession,
        trackDurationMs: Long?,
    ): KugouResolvedUrl? {
        val url = "https://m.kugou.com/app/i/getSongInfo.php".toHttpUrl().newBuilder()
            .addQueryParameter("cmd", "playInfo")
            .addQueryParameter("hash", metadata.hash)
            .addQueryParameter("appid", KugouRequestClient.AppId.toString())
            .addQueryParameter("mid", session.mid)
            .addQueryParameter("dfid", session.dfid.ifBlank { "-" })
            .addQueryParameter("userid", session.userId.toString())
            .addQueryParameter("token", session.token)
            .addQueryParameter("album_audio_id", (metadata.albumAudioId ?: 0L).toString())
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", KugouRequestClient.UserAgent)
            .header("Accept", "application/json, text/plain, */*")
            .get()
            .build()
        return httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val json = runCatching { JSONObject(response.body.string()) }.getOrNull() ?: return@use null
            parseResolvedUrl(json, trackDurationMs)
        }
    }

    private fun firstString(value: JSONObject, vararg keys: String): String =
        keys.asSequence().map(value::optString).firstOrNull(String::isNotBlank).orEmpty()

    private fun firstLong(value: JSONObject, vararg keys: String): Long =
        keys.asSequence().mapNotNull { key ->
            when (val raw = value.opt(key)) {
                is Number -> raw.toLong()
                is String -> raw.toLongOrNull()
                else -> null
            }
        }.firstOrNull() ?: -1L

    private fun decodeBase64Utf8(value: String): String = runCatching {
        String(Base64.getDecoder().decode(value), Charsets.UTF_8)
    }.getOrDefault("")

    private fun secureUrl(value: String): String =
        if (value.startsWith("http://", ignoreCase = true)) "https://${value.substringAfter("://")}" else value

    private fun formatFromUrl(url: String): String? =
        url.substringBefore('?').substringAfterLast('.', "").takeIf(String::isNotBlank)

    private fun md5Hex(value: String): String =
        MessageDigest.getInstance("MD5")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }

    private companion object {
        const val TAG = "MeloXKugou"
    }
}

private data class KugouQuality(
    val apiValue: String,
    val actualTier: AudioQualityTier,
)

private fun AudioQualityTier.kugouQuality(): KugouQuality = when (this) {
    AudioQualityTier.Standard -> KugouQuality("128", AudioQualityTier.Standard)
    AudioQualityTier.High -> KugouQuality("320", AudioQualityTier.High)
    AudioQualityTier.Lossless -> KugouQuality("flac", AudioQualityTier.Lossless)
    AudioQualityTier.HiResolution -> KugouQuality("high", AudioQualityTier.HiResolution)
    AudioQualityTier.Immersive,
    AudioQualityTier.Master -> KugouQuality("high", AudioQualityTier.HiResolution)
}

private fun AudioQualityTier.kugouPlaybackCandidates(): List<KugouQuality> = when (this) {
    AudioQualityTier.Standard -> listOf(AudioQualityTier.Standard.kugouQuality())
    AudioQualityTier.High -> listOf(AudioQualityTier.High.kugouQuality(), AudioQualityTier.Standard.kugouQuality())
    AudioQualityTier.Lossless -> listOf(
        AudioQualityTier.Lossless.kugouQuality(),
        AudioQualityTier.High.kugouQuality(),
        AudioQualityTier.Standard.kugouQuality(),
    )
    AudioQualityTier.HiResolution,
    AudioQualityTier.Immersive,
    AudioQualityTier.Master,
    -> listOf(
        AudioQualityTier.HiResolution.kugouQuality(),
        AudioQualityTier.Lossless.kugouQuality(),
        AudioQualityTier.High.kugouQuality(),
        AudioQualityTier.Standard.kugouQuality(),
    )
}

private fun String.requiresKugouLogin(): Boolean {
    val normalized = lowercase()
    return "登录" in normalized || "login" in normalized || "token" in normalized || "userid" in normalized
}

private fun String.isPlaybackUrl(): Boolean {
    if (!startsWith("http://") && !startsWith("https://")) return false
    return formatFromPlaybackUrl() in setOf(
        "mp3", "flac", "m4a", "aac", "ogg", "opus", "wav",
    )
}

private fun String.formatFromPlaybackUrl(): String? =
    substringBefore('?').substringAfterLast('.', "").lowercase().takeIf(String::isNotBlank)

private fun String.redactedEndpoint(): String = runCatching {
    val parsed = java.net.URI(this)
    "${parsed.host ?: "unknown"}${parsed.path ?: "/"}"
}.getOrDefault("invalid")

private fun MusicTrack.requireKugouMetadata(): ProviderTrackMetadata.Kugou {
    require(id.source == MusicSource.Kugou) {
        "KugouApiClient cannot handle ${id.source.storageValue} track"
    }
    return (providerMetadata as? ProviderTrackMetadata.Kugou)
        ?: ProviderTrackMetadata.Kugou(hash = id.value)
}
