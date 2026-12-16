package com.lladlam.melox.core.provider.lxuser

import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Builds the flat musicInfo object that real LX hosts hand to user scripts.
 *
 * lx-music-mobile converts its internal nested model at the script boundary
 * (`toOldMusicInfo`, src/utils/index.ts): source song ids, album and artwork
 * fields sit at the TOP level — e.g. tx `strMediaMid`/`albumMid`/numeric
 * `songId`, kg `hash`/`albumId`, mg `copyrightId`, `songmid = meta.songId`,
 * `img`, `types`/`_types`, `typeUrl` — and there is no `meta` key. Official
 * sources destructure these directly (`musicUrl({ songmid, strMediaMid })`),
 * so every flat-contract field MUST be present here.
 *
 * MeloX-only extras (`meta`, `id`, `title`, `duration`, ...) are kept as an
 * additive superset but never replace the flat contract fields.
 */
internal fun buildLxMusicInfo(
    track: MusicTrack,
    sourceCode: String?,
    quality: String,
): Map<String, Any?> {
    val durationSeconds = track.durationMs?.coerceAtLeast(0L)?.div(1_000L)
    val interval = durationSeconds?.let { seconds ->
        String.format(Locale.ROOT, "%02d:%02d", seconds / 60L, seconds % 60L)
    }
    val songId = track.id.value
    val albumId = track.album?.id?.value.orEmpty()
    val qualityEntry = listOf(mapOf("type" to quality, "size" to null))
    val qualityMap = mapOf(quality to mapOf<String, Any?>("size" to null))

    // Per-source flat fields, mirroring toOldMusicInfo's switch blocks.
    val sourceFields: Map<String, Any?> = when (val provider = track.providerMetadata) {
        is ProviderTrackMetadata.QQMusic -> mapOf(
            // tx scripts build the vkey filename from strMediaMid and some
            // read the numeric songId / albumMid separately.
            "songId" to (provider.numericSongId ?: songId),
            "strMediaMid" to (provider.mediaMid ?: provider.songMid),
            "albumMid" to (track.album?.id?.value ?: ""),
        )
        is ProviderTrackMetadata.Kugou -> mapOf(
            "hash" to provider.hash,
            "albumId" to (provider.albumId ?: albumId),
        )
        // mg's contract field is copyrightId; MeloX has no Migu provider yet,
        // so a mg probe only ever receives the generic songmid.
        is ProviderTrackMetadata.Kuwo -> mapOf("songId" to provider.mid)
        else -> emptyMap()
    }

    val nestedMeta = buildMap {
        put("songId", songId)
        put("albumName", track.album?.name ?: "")
        put("picUrl", track.artworkUrl)
        put("qualitys", qualityEntry)
        put("_qualitys", qualityMap)
        put("albumId", sourceFields["albumId"] ?: albumId)
        when (val provider = track.providerMetadata) {
            is ProviderTrackMetadata.QQMusic -> {
                put("strMediaMid", provider.mediaMid ?: provider.songMid)
                put("albumMid", track.album?.id?.value ?: "")
                put("id", provider.numericSongId)
            }
            is ProviderTrackMetadata.Kugou -> put("hash", provider.hash)
            is ProviderTrackMetadata.Kuwo -> put("songId", provider.mid)
            else -> Unit
        }
    }

    return mapOf(
        // Flat LX contract fields (toOldMusicInfo).
        "name" to track.title,
        "singer" to track.artistText,
        "source" to sourceCode,
        "songmid" to songId,
        "interval" to interval,
        "albumName" to (track.album?.name ?: ""),
        "img" to (track.artworkUrl ?: ""),
        "typeUrl" to emptyMap<String, Any?>(),
        "albumId" to (sourceFields["albumId"] ?: albumId),
        "types" to qualityEntry,
        "_types" to qualityMap,
    ) + sourceFields + mapOf(
        // MeloX/compat superset; not part of the flat LX contract.
        "id" to songId,
        "mid" to songId,
        "artist" to track.artistText,
        "title" to track.title,
        "duration" to durationSeconds,
        "durationMs" to track.durationMs,
        "quality" to quality,
        "meta" to nestedMeta,
    )
}

/**
 * Lower-cased header names with comma-joined values, matching the
 * `Record<string, string>` shape LX scripts receive from the fetch layer
 * (`resp.headers.cookie` must be a string, never a list).
 */
internal fun flattenLxResponseHeaders(headers: Map<String, List<String>>): Map<String, String> {
    val flattened = LinkedHashMap<String, String>()
    headers.forEach { (name, values) ->
        if (values.isEmpty()) return@forEach
        val key = name.lowercase(Locale.ROOT)
        val joined = values.joinToString(", ")
        flattened[key] = flattened[key]?.let { "$it, $joined" } ?: joined
    }
    return flattened
}

/**
 * Script-supplied playback headers, allowlisted. LX scripts may return
 * `{url, headers}` for CDNs that require a Referer/Cookie/User-Agent (and
 * occasionally Origin/Accept, the same standard names the plugin media
 * whitelist forwards); those are the only names forwarded to the
 * probe/player. Everything else —
 * Range, Host, Authorization and any other injection attempt — is dropped.
 * Values with control characters (header splitting) are rejected, lengths
 * are capped, Referer must be a plain http(s) URL without userinfo, and a
 * Cookie never travels over cleartext HTTP.
 */
internal fun sanitizeLxPlaybackHeaders(raw: Any?, url: String): Map<String, String> {
    val entries: List<Pair<String, String>> = when (raw) {
        is Map<*, *> -> raw.entries.mapNotNull { (name, value) ->
            val key = name?.toString() ?: return@mapNotNull null
            val text = value?.toString() ?: return@mapNotNull null
            key to text
        }
        is List<*> -> raw.mapNotNull { line ->
            val text = line?.toString() ?: return@mapNotNull null
            val separator = text.indexOf(':')
            if (separator <= 0) null else text.substring(0, separator) to text.substring(separator + 1)
        }
        else -> emptyList()
    }
    val https = url.startsWith("https://", ignoreCase = true)
    val sanitized = LinkedHashMap<String, String>()
    for ((name, rawValue) in entries) {
        val canonical = when (name.trim().lowercase(Locale.ROOT)) {
            "referer" -> "Referer"
            "cookie" -> "Cookie"
            "user-agent" -> "User-Agent"
            "origin" -> "Origin"
            "accept" -> "Accept"
            else -> continue
        }
        if (canonical in sanitized) continue
        val value = rawValue.trim()
        if (value.isEmpty() || value.any { it.code < 0x20 || it.code == 0x7f }) continue
        val accepted = when (canonical) {
            "Referer", "Origin" -> value.length <= 2_048 && isPlainHttpUrl(value)
            "Cookie" -> https && value.length <= 4_096
            else -> value.length <= 512
        }
        if (accepted) sanitized[canonical] = value
    }
    return sanitized
}

private fun isPlainHttpUrl(value: String): Boolean {
    val uri = runCatching { java.net.URI(value) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank() && uri.userInfo == null
}

/** True only for NetEase's own CDN hosts — the only hosts that may receive a default NetEase Referer. */
internal fun isNeteaseCdnUrl(url: String): Boolean {
    val host = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ?: return false
    return host == "music.163.com" || host.endsWith(".music.163.com") ||
        host == "music.126.net" || host.endsWith(".music.126.net")
}

/**
 * KuGou/Bilibili CDNs serve the same signed paths over HTTPS; upgrade
 * cleartext URLs from those hosts (or an LX `kg` source) so cookies and
 * signed query strings are not exposed on the wire. Other hosts are left
 * untouched — guessing TLS support there would break playback.
 */
internal fun upgradeKnownCdnToHttps(url: String, sourceCode: String? = null): String {
    val parsed = url.trim().toHttpUrlOrNull() ?: return url
    if (parsed.scheme != "http") return url
    val host = parsed.host.lowercase(Locale.ROOT)
    val knownCdn = sourceCode == "kg" || listOf(
        "kugou.com", "kglcdn.com", "bilivideo.com", "bilivideo.cn", "hdslb.com", "bilibili.com",
    ).any { suffix -> host == suffix || host.endsWith(".$suffix") }
    if (!knownCdn) return url
    return parsed.newBuilder()
        .scheme("https")
        .apply { if (parsed.port == 80) port(443) }
        .build()
        .toString()
}

/**
 * Cheap bracket-depth scan run before org.json recursively builds a tree:
 * a byte cap alone still permits thousands of nested brackets (stack
 * overflow / OOM) inside a small body.
 */
internal fun jsonDepthExceeded(text: String, maxDepth: Int = 64): Boolean {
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
            '{', '[' -> if (++depth > maxDepth) return true
            '}', ']' -> if (--depth < 0) return true
        }
    }
    return quoted || depth != 0
}
