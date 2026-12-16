package com.lladlam.melox.core.provider.kuwo

import android.util.Log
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
import java.io.IOException
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** Native Kuwo provider using the legacy public search/playback endpoints. */
class KuwoApiClient(
    private val httpClient: OkHttpClient = com.lladlam.melox.core.network.MeloXHttpClient.shared,
) {
    private val requests = KuwoRequestClient(httpClient)
    private val probeClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .callTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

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
            baseUrl = "https://search.kuwo.cn",
            path = "/r.s",
            params = mapOf(
                "ft" to "music",
                "itemset" to "web_2013",
                "client" to "kt",
                "pn" to (safePage - 1).toString(),
                "rn" to safeSize.toString(),
                "encoding" to "utf8",
                "all" to normalized,
                "rformat" to "json",
            ),
        )

        val total = response.optString("TOTAL").toLongOrNull()
            ?: response.optString("HIT").toLongOrNull()
        val list = response.optJSONArray("abslist") ?: JSONArray()
        val tracks = buildList {
            for (index in 0 until list.length()) {
                list.optJSONObject(index)?.let(::parseSearchTrack)?.let(::add)
            }
        }
        return MusicPage(
            items = tracks,
            page = safePage,
            pageSize = safeSize,
            total = total,
        )
    }

    suspend fun resolvePlayback(
        track: MusicTrack,
        quality: AudioQualityTier,
    ): PlaybackResolution = resolve(track, quality)

    /**
     * Download resolution: a preview fragment must never be saved as the
     * full song. It is classified [PlaybackResolution.SubscriptionRequired]
     * so the download store runs the membership fallback chain instead of
     * persisting 30/60 seconds of audio under the track's name.
     */
    suspend fun resolveDownload(
        track: MusicTrack,
        quality: AudioQualityTier,
    ): PlaybackResolution = when (val resolution = resolve(track, quality, forDownload = true)) {
        is PlaybackResolution.Preview -> PlaybackResolution.SubscriptionRequired
        else -> resolution
    }

    private suspend fun resolve(
        track: MusicTrack,
        quality: AudioQualityTier,
        forDownload: Boolean = false,
    ): PlaybackResolution {
        val metadata = track.requireKuwoMetadata()
        val mid = metadata.mid

        var lastError: IOException? = null
        var preview: PlaybackResolution.Preview? = null
        for (candidate in quality.kuwoPlaybackCandidates()) {
            val response = runCatching {
                requests.get(
                    baseUrl = "https://antiserver.kuwo.cn",
                    path = "/anti.s",
                    params = mapOf(
                        "type" to "convert_url3",
                        "rid" to "MUSIC_$mid",
                        "format" to candidate,
                        "response" to "url",
                    ),
                )
            }.getOrElse { error ->
                if (error is CancellationException) throw error
                lastError = IOException(error.message ?: "酷我音乐请求失败", error)
                Log.w(TAG, "Playback unavailable: mid=$mid format=${candidate}", error)
                null
            } ?: continue

            if (response.optInt("code", -1) != 200) {
                val message = response.optString("msg").ifBlank { "酷我音乐没有返回 ${candidate} 可播放链接" }
                lastError = IOException(message)
                Log.w(TAG, "Playback refused: mid=$mid format=${candidate} message=$message")
                continue
            }

            val url = response.optString("url").takeIf { it.isNotBlank() }
            if (url == null) {
                lastError = IOException("酷我音乐没有返回 ${candidate} 可播放链接")
                Log.w(TAG, "Playback returned no URL: mid=$mid format=${candidate}")
                continue
            }
            val secure = secureUrl(url)
            val headers = mapOf(
                "User-Agent" to KuwoRequestClient.UserAgent,
                "Referer" to "http://www.kuwo.cn/",
                "Accept" to "*/*",
                "Accept-Encoding" to "identity",
            )

            // 1.0.3 behavior for playback (revert-to-working): the first
            // code=200 URL plays. The size-probe preview classification
            // (extra Range request + 128kbps size estimate) demoted full
            // tracks to Preview/fallback. Classification is kept only on
            // the download path, where saving a fragment is the harm.
            val explicitPreviewMs = if (forDownload) {
                kuwoPreviewDurationMs(response, secure, track.durationMs)
            } else {
                null
            }
            val probe = when {
                !forDownload -> ProbeResult.Clear
                explicitPreviewMs != null -> ProbeResult.Preview(explicitPreviewMs)
                else -> probePreview(secure, headers, track.durationMs)
            }
            if (probe is ProbeResult.Unknown && forDownload) {
                // Probe failure must not pass a download: an unverified
                // URL may be a 30/60s fragment that would be saved as the
                // full song. Playback may still try it (labelled by the
                // player's own duration), downloads may not.
                lastError = IOException("酷我音乐无法确认完整音频，已拒绝下载以免保存试听片段")
                continue
            }
            val previewMs = (probe as? ProbeResult.Preview)?.durationMs
            if (previewMs != null) {
                Log.i(TAG, "Preview fragment detected: mid=$mid format=${candidate} previewMs=$previewMs trackMs=${track.durationMs}")
                if (preview == null) preview = PlaybackResolution.Preview(secure, previewMs, requestHeaders = headers)
                continue
            }

            Log.i(TAG, "Playback URL resolved: mid=$mid format=${candidate} endpoint=${url.redactedEndpoint()}")
            return PlaybackResolution.Playable(
                url = secure,
                requestedQuality = quality,
                // Honest cap: this endpoint only ever delivers ~128 kbps,
                // whatever tier was requested or the catalogue advertises.
                actualQuality = KUWO_MAX_TIER,
                // Exact bitrate unknown (mp3 ~128k, aac may be lower).
                bitrate = null,
                format = candidate,
                // No expiry is exposed; a conservative TTL keeps a stale
                // signed URL from being replayed forever from cache.
                expiresAtEpochMs = System.currentTimeMillis() + PLAYBACK_URL_TTL_MS,
                requestHeaders = headers,
            )
        }

        preview?.let { return it }
        val message = lastError?.message ?: "酷我音乐没有返回可播放链接"
        return PlaybackResolution.Unavailable(message)
    }

    /**
     * Estimates the served duration from the total content length at the
     * known ~128 kbps rate (one Range byte; headers only). Returns the
     * estimated fragment length when it is clearly a preview, else null.
     * Probe failures never block playback.
     */
    private sealed interface ProbeResult {
        data class Preview(val durationMs: Long) : ProbeResult
        data object Clear : ProbeResult
        data object Unknown : ProbeResult
    }

    private fun probePreview(
        url: String,
        headers: Map<String, String>,
        trackDurationMs: Long?,
    ): ProbeResult {
        // Short tracks cannot be distinguished from fragments by size;
        // they are also not the paid-fragment shape. Treat as clear.
        if (trackDurationMs != null && trackDurationMs <= PREVIEW_PROBE_MIN_TRACK_MS) {
            return ProbeResult.Clear
        }
        val totalBytes = runCatching {
            val request = Request.Builder().url(url)
                .header("Range", "bytes=0-0")
                .apply { headers.forEach { (key, value) -> header(key, value) } }
                .build()
            probeClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val rangeTotal = response.header("Content-Range")
                    ?.substringAfter('/', "")
                    ?.toLongOrNull()
                rangeTotal ?: response.body.contentLength().takeIf { it > 0L }
            }
        }.getOrNull() ?: return ProbeResult.Unknown
        val estimatedMs = totalBytes * 8_000L / KUWO_MAX_BITRATE_BPS
        // False-positive guard: the estimate assumes 128 kbps, so a
        // low-bitrate (e.g. 64 kbps AAC) full track estimates at half its
        // duration. Only fragment-sized estimates (<=65s, the 30/60s
        // trial shape) count as preview evidence from size alone.
        return if (estimatedMs <= 65_000L && kuwoLooksLikePreview(estimatedMs, trackDurationMs)) {
            ProbeResult.Preview(estimatedMs)
        } else {
            ProbeResult.Clear
        }
    }

    private fun parseSearchTrack(item: JSONObject): MusicTrack? {
        val mid = item.optString("DC_TARGETID").toLongOrNull()
            ?: item.optString("MUSICRID").removePrefix("MUSIC_").toLongOrNull()
            ?: return null
        if (mid <= 0L) return null

        val title = decodeHtmlEntities(item.optString("NAME")).ifBlank { "未知歌曲" }
        val rawArtist = item.optString("ARTIST")
        val artistNames = decodeHtmlEntities(rawArtist)
            .split(Regex("\\s*(?:、|/|&|,|;|；)\\s*"))
            .map(String::trim)
            .filter(String::isNotBlank)
            .ifEmpty { listOf("未知歌手") }
        val albumName = decodeHtmlEntities(item.optString("ALBUM")).takeIf(String::isNotBlank)
        val albumId = item.optString("ALBUMID").takeIf(String::isNotBlank)
        val durationSeconds = item.optString("DURATION").toLongOrNull()?.takeIf { it > 0L }
        val artwork = normalizeAlbumArtwork(item.optString("web_albumpic_short"))
        val quality = kuwoSearchQuality(item)

        return MusicTrack(
            id = MusicResourceId(MusicSource.Kuwo, mid.toString()),
            title = title,
            artists = artistNames.map { MusicArtistRef(name = it) },
            album = albumName?.let {
                MusicAlbumRef(
                    id = albumId?.let { value -> MusicResourceId(MusicSource.Kuwo, value) },
                    name = it,
                    artworkUrl = artwork,
                )
            },
            artworkUrl = artwork,
            durationMs = durationSeconds?.times(1_000L),
            availability = if (kuwoSearchItemIsPaid(item)) {
                TrackAvailability.PreviewOnly
            } else {
                TrackAvailability.Playable
            },
            providerMetadata = ProviderTrackMetadata.Kuwo(mid = mid),
            // Capped at what playback can deliver, never the catalogue FLAC
            // claim — this is also the cross-source dedupe ranking input.
            bestQuality = quality?.tier,
            bestBitrate = quality?.bitrate,
        )
    }

    private fun normalizeAlbumArtwork(value: String): String? = value
        .trim()
        .takeIf(String::isNotBlank)
        ?.let { "https://img1.kuwo.cn/star/albumcover/$it" }

    private fun decodeHtmlEntities(value: String): String = value
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&apos;", "'")
        .replace("&quot;", "\"")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .trim()

    private fun secureUrl(value: String): String =
        if (value.startsWith("http://", ignoreCase = true)) "https://${value.substringAfter("://")}" else value

    private fun String.redactedEndpoint(): String =
        substringBefore('?').take(80)

    private fun MusicTrack.requireKuwoMetadata(): ProviderTrackMetadata.Kuwo {
        val metadata = providerMetadata
        require(metadata is ProviderTrackMetadata.Kuwo) { "track must carry Kuwo metadata" }
        return metadata
    }

    private companion object {
        const val TAG = "KuwoApiClient"
        const val PLAYBACK_URL_TTL_MS = 30 * 60_000L
        const val PREVIEW_PROBE_MIN_TRACK_MS = 45_000L
    }
}

/** Explicit paid flags in search payloads (`payInfo.pay` / `isPay`). */
internal fun kuwoSearchItemIsPaid(item: JSONObject): Boolean {
    val payInfo = item.optJSONObject("payInfo") ?: item.optJSONObject("payinfo")
    val pay = payInfo?.optString("pay")?.takeIf(String::isNotBlank)
        ?: item.optString("isPay").takeIf(String::isNotBlank)
        ?: item.optString("PAY").takeIf(String::isNotBlank)
    return pay == "1" || pay.equals("true", ignoreCase = true)
}

/**
 * Preview evidence carried by the resolve response itself: explicit flags,
 * a served-duration field far below the track duration, or preview markers
 * in the URL path. Returns the fragment length when known.
 */
internal fun kuwoPreviewDurationMs(
    response: JSONObject,
    url: String,
    trackDurationMs: Long?,
): Long? {
    val flagged = listOf("preview", "isPreview", "is_preview", "audition", "tryListen", "isTry")
        .any { key ->
            val value = response.opt(key)
            value == true || value?.toString() == "1" || value?.toString().equals("true", ignoreCase = true)
        }
    val servedMs = listOf("tryDuration", "previewDuration", "playDuration", "duration")
        .firstNotNullOfOrNull { key ->
            val raw = response.optLong(key, 0L).takeIf { it > 0L } ?: return@firstNotNullOfOrNull null
            // Seconds for small values, milliseconds for large ones.
            if (raw < 10_000L) raw * 1_000L else raw
        }
    if (servedMs != null && kuwoLooksLikePreview(servedMs, trackDurationMs)) return servedMs
    val path = url.substringBefore('?').lowercase()
    if (flagged || "preview" in path || "audition" in path || "/try/" in path) {
        return servedMs ?: DEFAULT_PREVIEW_MS
    }
    return null
}

/**
 * A served length is a preview fragment when it is at most ~95s and clearly
 * shorter than the track (≤65% and at least 45s short), or ≤31s when the
 * track duration is unknown. Full-length short songs stay playable.
 */
internal fun kuwoLooksLikePreview(servedMs: Long, trackDurationMs: Long?): Boolean {
    if (servedMs <= 0L) return false
    if (trackDurationMs == null || trackDurationMs <= 0L) return servedMs <= 31_000L
    return servedMs <= 95_000L &&
        servedMs * 100L <= trackDurationMs * 65L &&
        trackDurationMs - servedMs >= 45_000L
}

private const val DEFAULT_PREVIEW_MS = 30_000L

private fun AudioQualityTier.kuwoPlaybackCandidates(): List<String> = when (this) {
    AudioQualityTier.Standard -> listOf("mp3", "aac")
    AudioQualityTier.High,
    AudioQualityTier.Lossless,
    AudioQualityTier.HiResolution,
    AudioQualityTier.Immersive,
    AudioQualityTier.Master,
    -> listOf("mp3", "aac")
}
