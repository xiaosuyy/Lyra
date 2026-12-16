package com.lladlam.melox.core.provider.qqmusic

import android.util.Log
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.PlaybackResolution
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * QQ Music playback resolver following the current music.vkey.GetVkey/UrlGetVkey
 * request shape. The candidate list is ordered from the requested tier down to a
 * safe fallback and the returned PlaybackResolution reports the tier that really
 * produced a purl instead of pretending the requested tier succeeded.
 */
class QQMusicPlaybackVkeyClient(
    private val sessionProvider: () -> QQMusicSession,
    private val httpClient: OkHttpClient = com.lladlam.melox.core.network.MeloXHttpClient.shared,
) {
    suspend fun resolve(
        track: MusicTrack,
        requestedQuality: AudioQualityTier,
    ): PlaybackResolution = withContext(Dispatchers.IO) {
        require(track.id.source == MusicSource.QQMusic)
        val metadata = (track.providerMetadata as? ProviderTrackMetadata.QQMusic)
            ?: ProviderTrackMetadata.QQMusic(songMid = track.id.value)
        val songMid = metadata.songMid.takeIf(String::isNotBlank) ?: track.id.value
        val session = sessionProvider()
        // 1.0.3 behavior (revert-to-working): probe the tiers even when the
        // local session looks logged out — anonymous/free tracks can still
        // return a purl, and a stale/partial session classification must
        // not hard-gate playback before QQ itself answers. LoginRequired
        // is only the terminal classification when no tier produced a URL.
        val candidates = requestedQuality.qqPlaybackCandidates()

        var lastReason: String? = null
        val businessCodes = linkedSetOf<Int>()
        for (candidate in candidates) {
            val result = runCatching {
                requestUrl(
                    songMid = songMid,
                    mediaMid = metadata.mediaMid,
                    candidate = candidate,
                    session = session,
                )
            }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            val url = result.getOrNull()
            if (!url.isNullOrBlank()) {
                return@withContext PlaybackResolution.Playable(
                    url = url,
                    // QQ CDN anti-leech keys on the signed vkey/guid query,
                    // but serve the stream under the same identity that
                    // minted it instead of whatever default UA the engine
                    // happens to send (NetEase gets its Referer the same
                    // way in ProviderPlaybackResolver.normalizeHeaders).
                    requestHeaders = mapOf(
                        "Referer" to "https://y.qq.com/",
                        "User-Agent" to "QQMusic 14090008(android 15)",
                    ),
                    requestedQuality = requestedQuality,
                    actualQuality = candidate.actualTier,
                    bitrate = candidate.bitrate,
                    format = candidate.extension.removePrefix("."),
                )
            }
            when (val failure = result.exceptionOrNull()) {
                is QQVkeyBusinessException -> {
                    businessCodes += failure.businessCode
                    lastReason = failure.message
                }
                null -> Unit
                else -> lastReason = failure.message ?: lastReason
            }
        }

        if (!session.isLoggedIn) {
            PlaybackResolution.LoginRequired
        } else {
            // 业务码决定"到底是会员受限还是版权受限"：只有翻译成
            // SubscriptionRequired / CopyrightRestricted，播放器的兜底链路才知道
            // 这是"官方音源拿不到"，用户打开的「遇到会员歌曲时再调用（第三方解析）」
            // 才会真正触发。之前一律报 Unavailable，会员兜底开关形同虚设
            //（2026-11-29：QQ 源播放会员歌《晴天》时第三方解析完全不启动）。
            Log.i(
                TAG,
                "QQ vkey failed codes=$businessCodes lastReason=$lastReason requested=${requestedQuality.name}",
            )
            qqVkeyFailureResolution(businessCodes, lastReason, requestedQuality)
        }
    }

    private fun requestUrl(
        songMid: String,
        mediaMid: String?,
        candidate: QQPlaybackCandidate,
        session: QQMusicSession,
    ): String? {
        val guid = Random.nextLong(1_000_000_000L, 9_999_999_999L).toString()
        val filename = candidate.fileName(songMid, mediaMid)
        val param = JSONObject()
            .put("uin", session.uin.ifBlank { "0" })
            .put("filename", JSONArray().put(filename))
            .put("guid", guid)
            .put("songmid", JSONArray().put(songMid))
            .put("songtype", JSONArray().put(0))
            .put("ctx", 0)
        val payload = JSONObject()
            .put(
                "comm",
                JSONObject()
                    .put("ct", 11)
                    .put("cv", 14_090_008)
                    .put("v", 14_090_008)
                    .put("qq", session.uin.ifBlank { "0" })
                    .put("authst", session.musicKey)
                    .put("tmeAppID", "qqmusic")
                    .put("format", "json"),
            )
            .put(
                "req_0",
                JSONObject()
                    .put("module", "music.vkey.GetVkey")
                    .put("method", "UrlGetVkey")
                    .put("param", param),
            )

        val request = Request.Builder()
            .url("https://u.y.qq.com/cgi-bin/musicu.fcg")
            .header("User-Agent", "QQMusic 14090008(android 15)")
            .header("Accept", "application/json, text/plain, */*")
            .apply { if (session.cookie.isNotBlank()) header("Cookie", session.cookie) }
            .post(payload.toString().toRequestBody(JsonMediaType))
            .build()

        httpClient.newCall(request).execute().use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) throw IOException("QQ音乐音源请求失败：HTTP ${response.code}")
            if (body.isBlank()) throw IOException("QQ音乐音源返回空响应")
            val root = JSONObject(body)
            val req = root.optJSONObject("req_0") ?: throw IOException("QQ音乐音源响应缺少 req_0")
            val code = req.optInt("code", 0)
            if (code != 0) {
                throw IOException(
                    req.optString("message")
                        .ifBlank { req.optString("msg") }
                        .ifBlank { "QQ音乐音源错误码 $code" },
                )
            }
            val data = req.optJSONObject("data") ?: return null
            val midUrl = data.optJSONArray("midurlinfo")?.optJSONObject(0) ?: return null
            val businessCode = midUrl.optInt("result", 0)
            if (businessCode != 0) throw QQVkeyBusinessException(businessCode)
            val purl = midUrl.optString("purl").trim()
            if (purl.isBlank()) return null
            if (purl.startsWith("https://") || purl.startsWith("http://")) return secureUrl(purl)
            val sip = data.optJSONArray("sip") ?: JSONArray()
            val domain = (0 until sip.length())
                .mapNotNull { index -> sip.optString(index).trim().takeIf(String::isNotBlank) }
                .firstOrNull { !it.startsWith("http://ws", ignoreCase = true) }
                ?: (0 until sip.length())
                    .mapNotNull { index -> sip.optString(index).trim().takeIf(String::isNotBlank) }
                    .firstOrNull()
                ?: "https://isure.stream.qqmusic.qq.com/"
            // sip entries normally end in "/" and purl never starts with
            // one; join defensively so a slash-less sip cannot produce a
            // malformed host+path concatenation.
            val joined = when {
                domain.endsWith("/") || purl.startsWith("/") -> domain + purl
                else -> "$domain/$purl"
            }
            return secureUrl(joined)
        }
    }

    private fun secureUrl(value: String): String =
        if (value.startsWith("http://", ignoreCase = true)) {
            "https://${value.substringAfter("://")}" 
        } else {
            value
        }

    private companion object {
        const val TAG = "MeloXThirdParty"
        val JsonMediaType = "application/json; charset=utf-8".toMediaType()
    }
}

internal class QQVkeyBusinessException(
    val businessCode: Int,
) : IOException(qqVkeyBusinessReason(businessCode))

internal fun qqVkeyBusinessReason(code: Int): String = when (code) {
    104003 -> "当前 QQ音乐账号没有该音源的播放权限（104003）"
    104004 -> "QQ音乐 VKey 获取失败（104004）"
    104013 -> "QQ音乐当前播放设备受限（104013）"
    else -> "QQ音乐音源授权失败（$code）"
}

/**
 * Terminal classification when no candidate produced a purl.
 *
 * 104004 (VKey 获取失败） with no 104003 anywhere is an auth-shaped failure:
 * an expired musickey still parses as "logged in" locally, so QQ answers
 * 104004 for every tier instead of a login error. Mapping it to
 * [PlaybackResolution.LoginRequired] is what lets the resolver retry with
 * the main account (playback-slot bypass) and surface 登录已过期； as plain
 * Unavailable it did neither and every QQ track failed identically.
 * 104003 stays SubscriptionRequired (genuine VIP gating looks the same).
 */
internal fun qqVkeyFailureResolution(
    businessCodes: Set<Int>,
    lastReason: String?,
    requestedQuality: AudioQualityTier,
): PlaybackResolution = when {
    104003 in businessCodes -> PlaybackResolution.SubscriptionRequired
    101404 in businessCodes -> PlaybackResolution.CopyrightRestricted
    businessCodes == setOf(104004) -> PlaybackResolution.LoginRequired
    else -> PlaybackResolution.Unavailable(
        reason = businessCodes.qqVkeyFinalReason()
            ?: lastReason
            ?: "QQ音乐没有返回可播放的 ${requestedQuality.qqDisplayName()} 音源",
    )
}

internal fun Set<Int>.qqVkeyFinalReason(): String? = when {
    104013 in this -> qqVkeyBusinessReason(104013)
    104003 in this -> qqVkeyBusinessReason(104003)
    104004 in this -> qqVkeyBusinessReason(104004)
    isNotEmpty() -> qqVkeyBusinessReason(first())
    else -> null
}

internal data class QQPlaybackCandidate(
    val prefix: String,
    val extension: String,
    val actualTier: AudioQualityTier,
    val bitrate: Int? = null,
) {
    /**
     * Current QQMusicApi semantics:
     * - with media_mid: prefix + media_mid + extension
     * - without media_mid: prefix + songMid + songMid + extension
     */
    fun fileName(songMid: String, mediaMid: String?): String {
        val media = mediaMid?.takeIf(String::isNotBlank)
        return if (media != null) {
            "$prefix$media$extension"
        } else {
            "$prefix$songMid$songMid$extension"
        }
    }
}

internal fun AudioQualityTier.qqPlaybackCandidates(): List<QQPlaybackCandidate> = when (this) {
    AudioQualityTier.Standard -> listOf(
        QQPlaybackCandidate("M500", ".mp3", AudioQualityTier.Standard, 128_000),
    )
    AudioQualityTier.High -> listOf(
        QQPlaybackCandidate("M800", ".mp3", AudioQualityTier.High, 320_000),
        QQPlaybackCandidate("M500", ".mp3", AudioQualityTier.Standard, 128_000),
    )
    AudioQualityTier.Lossless -> listOf(
        QQPlaybackCandidate("F000", ".flac", AudioQualityTier.Lossless),
        QQPlaybackCandidate("M800", ".mp3", AudioQualityTier.High, 320_000),
        QQPlaybackCandidate("M500", ".mp3", AudioQualityTier.Standard, 128_000),
    )
    AudioQualityTier.HiResolution -> listOf(
        // QQ does not expose a generic "Hi-Res" file code matching MeloX's
        // NetEase tier. Prefer its highest ordinary lossless representation and
        // report the actual tier honestly rather than labelling FLAC as Hi-Res.
        QQPlaybackCandidate("F000", ".flac", AudioQualityTier.Lossless),
        QQPlaybackCandidate("M800", ".mp3", AudioQualityTier.High, 320_000),
        QQPlaybackCandidate("M500", ".mp3", AudioQualityTier.Standard, 128_000),
    )
    AudioQualityTier.Immersive -> listOf(
        QQPlaybackCandidate("Q001", ".flac", AudioQualityTier.Immersive),
        QQPlaybackCandidate("Q000", ".flac", AudioQualityTier.Immersive),
        QQPlaybackCandidate("F000", ".flac", AudioQualityTier.Lossless),
        QQPlaybackCandidate("M800", ".mp3", AudioQualityTier.High, 320_000),
        QQPlaybackCandidate("M500", ".mp3", AudioQualityTier.Standard, 128_000),
    )
    AudioQualityTier.Master -> listOf(
        QQPlaybackCandidate("AI00", ".flac", AudioQualityTier.Master),
        QQPlaybackCandidate("F000", ".flac", AudioQualityTier.Lossless),
        QQPlaybackCandidate("M800", ".mp3", AudioQualityTier.High, 320_000),
        QQPlaybackCandidate("M500", ".mp3", AudioQualityTier.Standard, 128_000),
    )
}

private fun AudioQualityTier.qqDisplayName(): String = when (this) {
    AudioQualityTier.Standard -> "标准"
    AudioQualityTier.High -> "高品质"
    AudioQualityTier.Lossless -> "无损"
    AudioQualityTier.HiResolution -> "Hi-Res"
    AudioQualityTier.Immersive -> "沉浸/臻品"
    AudioQualityTier.Master -> "母带"
}
