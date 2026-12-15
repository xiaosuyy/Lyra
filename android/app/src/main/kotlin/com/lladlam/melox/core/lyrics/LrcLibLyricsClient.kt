package com.lladlam.melox.core.lyrics

import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Synced lyrics from LrcLib, for catalogues that do not ship their own.
 *
 * YouTube Music only returns lyrics to a Premium account, and Spotify's Web API
 * does not expose the line-synced lyric document at all. LrcLib is an open,
 * unauthenticated database keyed on title, artist and duration, so a miss is the
 * ordinary case and this answers an empty document rather than raising.
 *
 * Ported from Square's `LrcLib`.
 */
class LrcLibLyricsClient(
    private val httpClient: OkHttpClient = com.lladlam.melox.core.network.MeloXHttpClient.shared,
) {
    suspend fun lyrics(title: String, artist: String, durationMs: Long): LyricsDocument =
        withContext(Dispatchers.IO) {
            // Keep the full title, including "(Live)"/"(Remix)" suffixes:
            // stripping them used to fetch the studio recording's lyrics for
            // a live track, which were then persisted as downloaded lyrics.
            val queryTitle = title.trim().ifBlank { return@withContext LyricsDocument(emptyList()) }
            val body = get(url(queryTitle, artist, durationMs))
                ?: get(url(queryTitle, artist, durationMs = null))
                ?: return@withContext LyricsDocument(emptyList())
            val json = runCatching { JSONObject(body) }.getOrNull()
                ?: return@withContext LyricsDocument(emptyList())
            // LrcLib's /api/get is a fuzzy best match, not an identity proof.
            // A result whose duration or version tokens disagree with the
            // request is a different recording: reject it outright so it can
            // never be shown or persisted as this track's downloaded lyrics.
            if (!isAcceptableMatch(json, queryTitle, artist, durationMs)) {
                return@withContext LyricsDocument(emptyList())
            }
            json.optString("syncedLyrics").takeIf(String::isNotBlank)?.let(::parseLrc)
                ?: json.optString("plainLyrics").takeIf(String::isNotBlank)?.let { plain ->
                    LyricsDocument(
                        lines = plain.lines().filter(String::isNotBlank)
                            .map {
                                LyricLine(
                                    timeMs = 0L,
                                    text = it.trim(),
                                    timingKind = LyricTimingKind.LineSynchronized,
                                )
                            },
                        source = LyricSource.Local,
                        quality = LyricQuality.Fallback,
                        pseudoTimingAllowed = false,
                        isUnsynchronized = true,
                    )
                }
                ?: LyricsDocument(emptyList())
        }

    private fun isAcceptableMatch(
        json: JSONObject,
        requestedTitle: String,
        requestedArtist: String,
        requestedDurationMs: Long,
    ): Boolean {
        if (requestedDurationMs > 0L) {
            val resultDurationSec = json.optDouble("duration", Double.NaN)
            // Unknown result duration cannot be validated against a known
            // track duration; treat it as a mismatch rather than trusting it.
            if (resultDurationSec.isNaN() || resultDurationSec <= 0.0) return false
            val deltaMs = kotlin.math.abs(resultDurationSec * 1_000.0 - requestedDurationMs)
            if (deltaMs > DURATION_TOLERANCE_MS) return false
        }
        val resultTitle = json.optString("trackName")
        // Title body must agree, not just version tokens: /api/get is a
        // fuzzy best match and happily returns a different song by the
        // same artist with a similar duration.
        if (resultTitle.isBlank() || baseTitle(requestedTitle) != baseTitle(resultTitle)) {
            return false
        }
        if (versionTokens(requestedTitle) != versionTokens(resultTitle)) return false
        val resultArtist = json.optString("artistName")
        if (requestedArtist.isNotBlank() && resultArtist.isNotBlank()) {
            val wanted = normalize(requestedArtist.substringBefore(" /"))
            val actual = normalize(resultArtist)
            if (wanted.isNotBlank() && actual.isNotBlank() &&
                !actual.contains(wanted) && !wanted.contains(actual)
            ) return false
        }
        return true
    }

    /** Version markers that identify a different recording of the same song. */
    private fun versionTokens(title: String): Set<String> {
        val lower = title.lowercase()
        return VERSION_TOKENS.filterTo(mutableSetOf()) { token ->
            if (token.all { it.code < 128 }) {
                Regex("(?<![a-z])" + Regex.escape(token) + "(?![a-z])").containsMatchIn(lower)
            } else {
                lower.contains(token)
            }
        }
    }

    /** Title without bracket credits / feat suffix, script-folded. */
    private fun baseTitle(title: String): String {
        var stripped = title
        repeat(3) {
            stripped = stripped.replace(Regex("[（(【\\[][^）)】\\]]*[）)】\\]]"), " ")
        }
        stripped = stripped.replace(
            Regex("(?i)\\s+(?:feat\\.?|ft\\.?|featuring)\\s+.+$"), "",
        )
        val part = Regex("(?i)(?:part|pt\\.?)\\s*([0-9]+)")
            .find(title)?.groupValues?.get(1)?.let { "part$it" }.orEmpty()
        return normalize(stripped).ifBlank { normalize(title) } + part
    }

    private fun normalize(value: String): String =
        MeloXLyricScriptConverter.convertText(value, MeloXLyricScript.Simplified)
            .lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")

    private fun url(title: String, artist: String, durationMs: Long?): String = buildString {
        append("https://lrclib.net/api/get?track_name=")
        append(URLEncoder.encode(title, Charsets.UTF_8.name()))
        append("&artist_name=")
        append(URLEncoder.encode(artist, Charsets.UTF_8.name()))
        if (durationMs != null && durationMs > 0) append("&duration=").append(durationMs / 1000)
    }

    /** Null on anything but a 200, which includes LrcLib's 404 for "no match". */
    private fun get(url: String): String? = runCatching {
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) null else response.body.readLyricText()
        }
    }.getOrNull()

    /**
     * `[mm:ss.xx] words` per line. Blank timed lines are kept: they are the
     * instrumental gaps, and dropping them holds the previous line through a
     * stretch where nothing is being sung.
     */
    private fun parseLrc(raw: String): LyricsDocument {
        // [offset:+500] shifts lyrics 500ms earlier (display = tag - offset),
        // matching LyricifyLyricsParser's convention.
        val offsetMs = OFFSET_TAG.find(raw)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val lines = raw.lines().mapNotNull { line ->
            val match = LRC_LINE.find(line) ?: return@mapNotNull null
            val minutes = match.groupValues[1].toLong()
            val seconds = match.groupValues[2].toLong()
            val fraction = match.groupValues[3].padEnd(3, '0').take(3).toLong()
            LyricLine(
                timeMs = (minutes * 60_000 + seconds * 1_000 + fraction - offsetMs).coerceAtLeast(0L),
                text = match.groupValues[4].trim(),
                timingKind = LyricTimingKind.LineSynchronized,
            )
        }
        return LyricsDocument(
            lines = lines,
            source = LyricSource.Local,
            quality = if (lines.isEmpty()) LyricQuality.Fallback else LyricQuality.LineSynchronized,
            pseudoTimingAllowed = false,
        )
    }

    private companion object {
        val LRC_LINE = Regex("\\[(\\d{1,2}):(\\d{2})[.:](\\d{2,3})](.*)")
        val OFFSET_TAG = Regex("(?im)^\\[offset:([+-]?\\d+)]")
        const val DURATION_TOLERANCE_MS = 3_000.0
        val VERSION_TOKENS = listOf(
            "live", "remix", "acoustic", "instrumental", "karaoke", "demo",
            "现场", "演唱会", "伴奏", "纯音乐", "不插电",
        )
        const val USER_AGENT = "MeloX (https://github.com/MeloX-Third/MeloX-Android)"
    }
}
