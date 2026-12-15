package com.lladlam.melox.core.provider.kuwo

import com.lladlam.melox.core.music.model.AudioQualityTier
import org.json.JSONObject

internal data class KuwoQualityHint(
    val tier: AudioQualityTier,
    val bitrate: Int?,
)

/**
 * The only Kuwo playback endpoint this provider can actually resolve
 * (`antiserver.kuwo.cn/anti.s?type=convert_url3`) serves ~128 kbps MP3/AAC
 * regardless of login state or requested tier. Search metadata (`N_MINFO`)
 * advertises the catalogue's FLAC/320k formats, but claiming them made Kuwo
 * win cross-source dedupe/ranking as a "lossless" source and then deliver
 * 128k. Every quality signal leaving this provider is therefore capped at
 * Standard / 128 kbps — the tier that can honestly be delivered.
 */
internal const val KUWO_MAX_BITRATE_BPS = 128_000
internal val KUWO_MAX_TIER = AudioQualityTier.Standard

/** Clamp any Kuwo quality claim (incl. legacy persisted tracks) to the cap. */
internal fun kuwoCappedQuality(tier: AudioQualityTier?, bitrate: Int?): KuwoQualityHint? {
    if (tier == null && bitrate == null) return null
    return KuwoQualityHint(
        tier = KUWO_MAX_TIER,
        bitrate = bitrate?.takeIf { it > 0 }?.coerceAtMost(KUWO_MAX_BITRATE_BPS)
            ?: KUWO_MAX_BITRATE_BPS,
    )
}

/**
 * Kuwo encodes its catalogue formats in `N_MINFO`, for example:
 * `level:ff,bitrate:1000,format:flac;level:p,bitrate:320,format:mp3`.
 * Presence of any entry only proves the track exists in the catalogue; the
 * deliverable quality is capped (see [KUWO_MAX_TIER]), so this returns the
 * cap whenever a format is advertised and null when nothing is known.
 */
internal fun kuwoSearchQuality(item: JSONObject): KuwoQualityHint? {
    val info = item.optString("N_MINFO")
        .ifBlank { item.optString("MINFO") }
        .ifBlank { item.optString("n_minfo") }
    val advertised = info.split(';').any { entry ->
        entry.split(',').any { part ->
            val index = part.indexOf(':')
            index > 0 && part.substring(0, index).trim().lowercase() in setOf("format", "bitrate", "br")
        }
    } || item.optString("FORMAT").isNotBlank() ||
        item.optInt("BITRATE", 0) > 0 || item.optInt("bitrate", 0) > 0
    return if (advertised) KuwoQualityHint(KUWO_MAX_TIER, KUWO_MAX_BITRATE_BPS) else null
}
