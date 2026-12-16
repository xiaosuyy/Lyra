package com.lladlam.melox.core.provider.lxuser

import android.util.Log
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import com.lladlam.melox.core.provider.thirdparty.resolverQualityFallbacks
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * Optional third-party resolver backed by api.chksz.com.
 *
 * Hardening over the naive client:
 * - cross-source matches are strict (title + version tags + artist, and
 *   duration within ±3s whenever the target duration is known); a match
 *   whose duration could not be verified is flagged low-confidence so the
 *   race layer cannot let it beat a strict match;
 * - response bodies are size-capped and JSON depth/node-capped (no OOM);
 * - the apikey never travels over cleartext HTTP: an http endpoint is
 *   upgraded to HTTPS when that is unambiguous, otherwise refused;
 * - worst-case request count per cross-source resolve is bounded, thread
 *   interruption / [cancelActive] cancels in-flight calls, and HTTP 429
 *   Retry-After is honored with an identity-scoped cooldown (endpoint +
 *   apikey): one key's 429 never bans another identity, and a manual
 *   play penetrates the cooldown while prefetch respects it.
 */
class ChkszApiClient(
    private val apiKeyProvider: () -> String,
    private val httpClient: OkHttpClient = com.lladlam.melox.core.network.MeloXHttpClient.thirdPartyAndMedia,
    private val baseUrlProvider: () -> String = { "https://api.chksz.com" },
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()

    /** Cancels every in-flight CHKSZ call (race abandon). */
    fun cancelActive() {
        activeCalls.forEach { it.cancel() }
    }

    fun resolveNetease(songId: Long, quality: AudioQualityTier): String? =
        request(
            endpoint = "163_music",
            params = mapOf(
                "id" to songId.toString(),
                "level" to quality.toChkszLevel(),
                "type" to "json",
            ),
        )

    /**
     * CHKSZ also exposes QQ Music and KuGou. When a NetEase song is unavailable
     * at CHKSZ's NetEase endpoint, search those two catalogues and resolve the
     * strict title/artist(/duration) match through the same API key.
     *
     * @param durationMs target duration; when known, candidates must carry a
     *   duration within ±3s or they are rejected outright. When unknown the
     *   result is flagged [ChkszMatchConfidence.Low] instead of pretending
     *   to be a strict match.
     */
    internal fun resolveCrossSource(
        title: String,
        artist: String,
        quality: AudioQualityTier,
        durationMs: Long? = null,
        penetrateCooldown: Boolean = false,
        deadlineMs: Long = Long.MAX_VALUE,
    ): ChkszResolvedUrl? {
        if (title.isBlank() || artist.isBlank()) return null
        // The race budget (3s) bounds this too: the old fixed 10s budget
        // kept burning API requests long after the race discarded the
        // over-budget result.
        val deadlineMs = minOf(nowMs() + CrossSourceBudgetMs, deadlineMs)
        var requestsLeft = MaxCrossSourceRequests
        for (platform in listOf(ChkszPlatform.QQMusic, ChkszPlatform.Kugou)) {
            if (requestsLeft <= 0 || nowMs() >= deadlineMs || Thread.currentThread().isInterrupted) break
            if (!penetrateCooldown && cooldownRemainingMs(nowMs()) > 0L) break
            requestsLeft -= 1
            val matches = runCatching {
                search(platform, "$title $artist", limit = 10, penetrateCooldown = penetrateCooldown, deadlineMs = deadlineMs)
            }
                .getOrDefault(emptyList())
            val match = selectChkszMatchDetailed(title, artist, matches, durationMs) ?: continue
            // Lazy quality fallbacks: stop at the first URL that resolves.
            for (candidate in resolverQualityFallbacks(quality).asSequence()) {
                if (requestsLeft <= 0 || nowMs() >= deadlineMs || Thread.currentThread().isInterrupted) break
                if (!penetrateCooldown && cooldownRemainingMs(nowMs()) > 0L) break
                requestsLeft -= 1
                resolve(platform, match.item.id, candidate, penetrateCooldown, deadlineMs)?.let { url ->
                    return ChkszResolvedUrl(
                        url = url,
                        quality = candidate,
                        strictMatch = match.strictMatch,
                        confidence = match.confidence,
                        actualQuality = null,
                        probed = false,
                        expiresAtEpochMs = nowMs() + ChkszUrlTtlMs,
                    )
                }
            }
        }
        return null
    }

    internal fun search(
        platform: ChkszPlatform,
        keyword: String,
        limit: Int = 10,
        penetrateCooldown: Boolean = false,
        deadlineMs: Long = Long.MAX_VALUE,
    ): List<ChkszSearchItem> {
        val key = apiKeyProvider().trim().takeIf(String::isNotBlank) ?: return emptyList()
        val url = apiUrl(
            platform.endpoint,
            mapOf(
                "msg" to keyword,
                "num" to limit.coerceIn(1, 20).toString(),
                "type" to "json",
            ),
            key,
        ) ?: return emptyList()
        val root = fetchJson(buildRequest(url, key), penetrateCooldown, deadlineMs) ?: return emptyList()
        val list = root.optJSONArray("list") ?: return emptyList()
        return (0 until minOf(list.length(), 50)).mapNotNull { index ->
            val item = list.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString(platform.idParameter).takeIf(String::isNotBlank)
                ?: return@mapNotNull null
            ChkszSearchItem(
                id = id,
                name = item.optString("name"),
                singer = item.optString("singer"),
                durationMs = parseChkszDurationMs(item),
            )
        }
    }

    internal fun resolve(
        platform: ChkszPlatform,
        id: String,
        quality: AudioQualityTier,
        penetrateCooldown: Boolean = false,
        deadlineMs: Long = Long.MAX_VALUE,
    ): String? = request(
        endpoint = platform.endpoint,
        params = mapOf(
            platform.idParameter to id,
            "size" to quality.toChkszSize(),
            "type" to "json",
        ),
        sourceCode = if (platform == ChkszPlatform.Kugou) "kg" else null,
        penetrateCooldown = penetrateCooldown,
        deadlineMs = deadlineMs,
    )

    fun resolveTrack(track: MusicTrack, quality: AudioQualityTier): String? = when (val metadata = track.providerMetadata) {
        is ProviderTrackMetadata.Netease -> resolveNetease(metadata.numericId, quality)
        is ProviderTrackMetadata.QQMusic -> request("qq_music", mapOf(
            "mid" to metadata.songMid,
            "size" to quality.toChkszSize(),
            "type" to "json",
        ))
        is ProviderTrackMetadata.Kugou -> request("kugou_music", mapOf(
            "id" to metadata.hash,
            "size" to quality.toChkszSize(),
            "type" to "json",
        ), sourceCode = "kg")
        else -> null
    }

    private fun request(
        endpoint: String,
        params: Map<String, String>,
        sourceCode: String? = null,
        penetrateCooldown: Boolean = false,
        deadlineMs: Long = Long.MAX_VALUE,
    ): String? {
        val key = apiKeyProvider().trim().takeIf(String::isNotBlank) ?: return null
        val url = apiUrl(endpoint, params, key) ?: return null
        val root = fetchJson(buildRequest(url, key), penetrateCooldown, deadlineMs) ?: return null
        // The endpoint is user-configured, but the returned media URL is
        // server-supplied: it must be a public internet address, not a
        // loopback/private/link-local SSRF target. Runs on resolver IO
        // threads, so the DNS check here is safe.
        val guard = com.lladlam.melox.core.network.SsrfGuard
        return findUrl(root)
            ?.let { upgradeKnownCdnToHttps(it, sourceCode) }
            ?.takeIf { guard.isAllowedResolvingUrl(it, com.lladlam.melox.core.network.SsrfGuard.Policy.PublicOnly) }
    }

    private fun buildRequest(url: HttpUrl, apiKey: String): Request = Request.Builder().url(url)
        .tag(String::class.java, url.toString())
        .header("User-Agent", "MeloX/Android")
        .header("Accept", "application/json, text/plain, */*")
        // Header copy for endpoints that accept it; the query parameter is
        // kept only because api.chksz.com documents it, and only over HTTPS
        // (see apiUrl) so it is never sent in cleartext.
        .header("X-Api-Key", apiKey)
        .build()

    /**
     * Builds the API URL with the apikey attached, or null when attaching it
     * would leak it: an http endpoint is upgraded to HTTPS only when the
     * port is the default (unambiguous); http with an explicit non-default
     * port (e.g. a LAN box) is refused rather than sending the key in
     * cleartext or guessing a TLS port.
     */
    private fun apiUrl(endpoint: String, params: Map<String, String>, apiKey: String): HttpUrl? {
        val rawBase = baseUrlProvider().trim().ifBlank { "https://api.chksz.com" }.trimEnd('/')
        val base = rawBase.toHttpUrlOrNull() ?: run {
            Log.w(TAG, "CHKSZ endpoint is not a valid URL; refusing request")
            return null
        }
        val secureBase = when {
            base.scheme == "https" -> base
            base.port == 80 -> base.newBuilder().scheme("https").port(443).build()
            else -> {
                Log.w(TAG, "CHKSZ endpoint is http with a non-default port; refusing to send apikey in cleartext")
                return null
            }
        }
        val path = secureBase.encodedPath.trimEnd('/')
        return secureBase.newBuilder()
            .encodedPath("$path${if (path.endsWith("/api")) "" else "/api"}/$endpoint")
            .query(null)
            .apply {
                params.forEach { (name, value) -> addQueryParameter(name, value) }
                addQueryParameter("apikey", apiKey)
            }
            .build()
    }

    /** Cooldown identity: endpoint + apikey, hashed (never stored raw). */
    private fun cooldownIdentity(): String {
        val raw = baseUrlProvider().trim().lowercase(Locale.ROOT) + "|" +
            apiKeyProvider().trim()
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun cooldownRemainingMs(nowMs: Long): Long =
        ((cooldownUntilByIdentity[cooldownIdentity()] ?: 0L) - nowMs).coerceAtLeast(0L)

    private fun recordCooldown(untilMs: Long) {
        cooldownUntilByIdentity.merge(cooldownIdentity(), untilMs) { old, new ->
            maxOf(old, new)
        }
    }

    /**
     * One bounded JSON GET: identity-scoped 429 cooldown, per-call timeout, body size
     * cap and JSON depth cap. Returns null on any failure; abandonment is
     * checked before each new request and [cancelActive] cancels in-flight.
     */
    private fun fetchJson(request: Request, penetrateCooldown: Boolean = false, deadlineMs: Long = Long.MAX_VALUE): JSONObject? {
        if (!penetrateCooldown && cooldownRemainingMs(nowMs()) > 0L) return null
        if (Thread.currentThread().isInterrupted) return null
        val client = httpClient.newBuilder()
            // X-Api-Key is scoped to the configured endpoint host: strip it
            // (and any credential header) on cross-host/downgrade redirects,
            // and never follow a redirect into non-public space. The apikey
            // query parameter is not forwarded by OkHttp redirects.
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                val origin = request.tag(String::class.java)?.toHttpUrlOrNull()
                // Judge the real destination, not the restricted client's
                // synthetic cleartext alias host (see ResolverApiClient).
                val realUrl = request.tag(
                    com.lladlam.melox.core.network.RestrictedHttpClient.RealUrlTag::class.java,
                )?.url ?: request.url
                if (origin == null || origin.host == realUrl.host) {
                    chain.proceed(request)
                } else {
                    val guard = com.lladlam.melox.core.network.SsrfGuard
                    if (!guard.isAllowedResolvingUrl(
                            realUrl.toString(),
                            com.lladlam.melox.core.network.SsrfGuard.Policy.PublicOnly)) {
                        throw java.io.IOException("CHKSZ redirect to non-public host blocked")
                    }
                    val builder = request.newBuilder()
                    request.headers.names()
                        .filter { it.lowercase(Locale.ROOT) in
                            com.lladlam.melox.core.network.SsrfGuard.CrossHostSensitiveHeaders }
                        .forEach(builder::removeHeader)
                    chain.proceed(builder.build())
                }
            }
            // One request must not overrun the caller's deadline by a
            // full call timeout after the race already gave up.
            .callTimeout(
                minOf(CallTimeoutMs, (deadlineMs - nowMs()).coerceAtLeast(1L)),
                TimeUnit.MILLISECONDS,
            )
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
        val call = client.newCall(request)
        activeCalls += call
        return try {
            call.execute().use { response ->
                if (response.code == 429) {
                    val cooldownMs = parseRetryAfterMs(response.header("Retry-After"), nowMs())
                    recordCooldown(nowMs() + cooldownMs)
                    Log.w(TAG, "CHKSZ rate limited; cooling down ${cooldownMs / 1_000}s")
                    return@use null
                }
                if (!response.isSuccessful) return@use null
                val body = readBodyCapped(response) ?: return@use null
                if (jsonDepthExceeded(body)) return@use null
                runCatching { JSONObject(body) }.getOrNull()
            }
        } catch (error: Exception) {
            if (Thread.currentThread().isInterrupted) Thread.currentThread().interrupt()
            null
        } finally {
            activeCalls -= call
        }
    }

    /** Reads at most [MaxBodyBytes]; an oversized body is rejected, never buffered whole. */
    private fun readBodyCapped(response: okhttp3.Response): String? {
        val body = response.body
        if (body.contentLength() > MaxBodyBytes) return null
        val source = body.source()
        // request() buffers up to the cap + 1 without reading an unbounded body.
        if (source.request(MaxBodyBytes + 1L)) return null
        return source.buffer.readUtf8()
    }

    /**
     * Bounded iterative URL search: depth and node caps stop a hostile or
     * broken payload from recursing/expanding without limit, and non-audio
     * fields (covers, lyrics, avatars) are never mistaken for the song URL.
     */
    private fun findUrl(root: JSONObject): String? {
        val audioKeys = listOf("url", "playUrl", "play_url", "downloadUrl", "audioUrl", "audio_url")
        val skipKeys = setOf(
            "pic", "picurl", "cover", "coverurl", "artwork", "artworkurl", "image", "img",
            "avatar", "lyric", "lrc", "background",
        )
        val nonAudioExtensions = setOf("jpg", "jpeg", "png", "webp", "gif", "svg", "bmp", "lrc", "html", "json")
        fun audioUrl(value: Any?): String? {
            val text = (value as? String)?.trim() ?: return null
            if (!text.startsWith("http://") && !text.startsWith("https://")) return null
            val extension = text.substringBefore('?').substringAfterLast('.', "").lowercase(Locale.ROOT)
            return text.takeIf { extension !in nonAudioExtensions }
        }
        var nodesLeft = MaxUrlSearchNodes
        val stack = ArrayDeque<Pair<Any?, Int>>()
        stack.addLast(root to 0)
        while (stack.isNotEmpty()) {
            if (nodesLeft-- <= 0) return null
            val (value, depth) = stack.removeLast()
            if (depth > MaxUrlSearchDepth) continue
            when (value) {
                is JSONObject -> {
                    audioKeys.asSequence().mapNotNull { audioUrl(value.opt(it)) }.firstOrNull()
                        ?.let { return it }
                    val keys = value.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        if (key.lowercase(Locale.ROOT) in skipKeys) continue
                        val child = value.opt(key)
                        if (child is JSONObject || child is JSONArray) {
                            stack.addLast(child to depth + 1)
                        }
                    }
                }
                is JSONArray -> {
                    for (index in 0 until minOf(value.length(), 20)) {
                        val child = value.opt(index)
                        if (child is JSONObject || child is JSONArray) {
                            stack.addLast(child to depth + 1)
                        }
                    }
                }
            }
        }
        return null
    }

    private companion object {
        const val TAG = "MeloXChksz"
        const val CallTimeoutMs = 6_000L
        const val CrossSourceBudgetMs = 10_000L
        /** 2 searches + quality attempts, hard-capped across both platforms. */
        const val MaxCrossSourceRequests = 8
        const val MaxBodyBytes = 512L * 1024
        const val MaxUrlSearchDepth = 6
        const val MaxUrlSearchNodes = 256
        /** Signed CDN URLs are short-lived; 30 minutes is the conservative ceiling. */
        const val ChkszUrlTtlMs = 30 * 60_000L

        /**
         * 429 cooldown per identity (endpoint + apikey fingerprint),
         * shared across instances of that identity only: switching key
         * or endpoint is a different identity and is not banned by the
         * previous one's 429. No global ban.
         */
        val cooldownUntilByIdentity = ConcurrentHashMap<String, Long>()
    }
}

/** Retry-After as delta-seconds or HTTP-date, clamped to a sane cooldown. */
internal fun parseRetryAfterMs(header: String?, nowMs: Long): Long {
    val fallbackMs = 30_000L
    val value = header?.trim().orEmpty()
    if (value.isEmpty()) return fallbackMs
    value.toLongOrNull()?.let { seconds ->
        return (seconds * 1_000L).coerceIn(5_000L, 300_000L)
    }
    val dateMs = runCatching {
        java.time.ZonedDateTime.parse(
            value,
            java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME,
        ).toInstant().toEpochMilli()
    }.getOrNull() ?: return fallbackMs
    return (dateMs - nowMs).coerceIn(5_000L, 300_000L)
}

internal enum class ChkszPlatform(val endpoint: String, val idParameter: String) {
    QQMusic("qq_music", "mid"),
    Kugou("kugou_music", "id"),
}

internal data class ChkszSearchItem(
    val id: String,
    val name: String,
    val singer: String,
    /** Candidate duration when the search payload carries one; null = unverifiable. */
    val durationMs: Long? = null,
)

internal enum class ChkszMatchConfidence {
    /** Title, version, artist and duration (±3s) all verified. */
    Strict,

    /** Title/version/artist verified but duration could not be; must not beat a strict match in a race. */
    Low,
}

internal data class ChkszResolvedUrl(
    val url: String,
    /** Tier requested from the API; not proof of the delivered tier. */
    val quality: AudioQualityTier,
    val strictMatch: Boolean = false,
    val confidence: ChkszMatchConfidence = ChkszMatchConfidence.Low,
    /** CHKSZ does not prove the delivered tier; unknown stays null. */
    val actualQuality: AudioQualityTier? = null,
    /** This client does not probe; the race layer still must. */
    val probed: Boolean = false,
    val expiresAtEpochMs: Long? = null,
    val requestHeaders: Map<String, String> = emptyMap(),
)

internal data class ChkszMatch(
    val item: ChkszSearchItem,
    val strictMatch: Boolean,
    val confidence: ChkszMatchConfidence,
)

internal fun selectChkszMatch(
    title: String,
    artist: String,
    items: List<ChkszSearchItem>,
    durationMs: Long? = null,
): ChkszSearchItem? = selectChkszMatchDetailed(title, artist, items, durationMs)?.item

/**
 * Strict cross-source match. Title base and version tags (live/伴奏/翻唱/
 * remix/...) must agree exactly and the artist must match; a same-name
 * live/伴奏/翻唱 candidate is rejected, never first-hit accepted. When the
 * target duration is known the candidate must carry a duration within ±3s.
 * When it is unknown, the best title/version/artist match is returned as
 * low-confidence so callers can rank it below any strict match.
 */
internal fun selectChkszMatchDetailed(
    title: String,
    artist: String,
    items: List<ChkszSearchItem>,
    durationMs: Long? = null,
): ChkszMatch? {
    val wanted = chkszTitleIdentity(title)
    if (wanted.base.isBlank()) return null
    val wantedArtists = artist.split(Regex("\\s*(?:/|、|，|,|;|；)\\s*"))
        .map(::normalizeChkszText)
        .filter(String::isNotBlank)
    if (wantedArtists.isEmpty()) return null
    val wantedArtistFull = normalizeChkszText(artist)
    val candidates = items.filter { item ->
        if (item.singer.isBlank()) return@filter false
        val candidate = chkszTitleIdentity(item.name)
        if (candidate.base.isBlank() || candidate.base != wanted.base) return@filter false
        if (candidate.versionTags != wanted.versionTags) return@filter false
        val singer = normalizeChkszText(item.singer)
        singer.isNotBlank() && wantedArtists.any { wantedArtist ->
            singer.contains(wantedArtist) || wantedArtistFull.contains(singer)
        }
    }
    if (candidates.isEmpty()) return null
    if (durationMs != null && durationMs > 0L) {
        val strict = candidates
            .filter { item ->
                val candidateDuration = item.durationMs ?: return@filter false
                candidateDuration > 0L &&
                    kotlin.math.abs(candidateDuration - durationMs) <= ChkszDurationToleranceMs
            }
            .minByOrNull { item -> kotlin.math.abs((item.durationMs ?: 0L) - durationMs) }
            ?: return null
        return ChkszMatch(strict, strictMatch = true, confidence = ChkszMatchConfidence.Strict)
    }
    return ChkszMatch(candidates.first(), strictMatch = false, confidence = ChkszMatchConfidence.Low)
}

private const val ChkszDurationToleranceMs = 3_000L

private data class ChkszTitleIdentity(val base: String, val versionTags: Set<String>)

private val ChkszVersionPatterns: List<Pair<String, Regex>> = listOf(
    "live" to Regex("(?i)\\blive\\b|现场|演唱会|音乐节"),
    "instrumental" to Regex("(?i)instrumental|伴奏|纯音乐|off\\s*vocal|karaoke"),
    "cover" to Regex("(?i)\\bcover\\b|翻唱"),
    "remix" to Regex("(?i)remix|重混|混音版"),
    "dj" to Regex("(?i)(?:^|[^a-z])dj(?:[^a-z]|$)|电音|舞曲"),
    "acoustic" to Regex("(?i)acoustic|不插电"),
    "demo" to Regex("(?i)\\bdemo\\b|小样"),
    "speed" to Regex("(?i)sped\\s*up|slowed|加速版|减速版"),
)

private fun chkszTitleIdentity(title: String): ChkszTitleIdentity {
    var base = title
    val tags = mutableSetOf<String>()
    for ((tag, pattern) in ChkszVersionPatterns) {
        if (pattern.containsMatchIn(base)) {
            tags += tag
            base = pattern.replace(base, " ")
        }
    }
    // Drop bracketed leftovers emptied by version stripping, e.g. "歌 ()".
    base = base.replace(Regex("[（(【\\[]\\s*[）)】\\]]"), " ")
    return ChkszTitleIdentity(normalizeChkszText(base), tags)
}

/** Duration from the varied search payload shapes: ms, seconds, or mm:ss text. */
internal fun parseChkszDurationMs(item: JSONObject): Long? {
    for (key in listOf("durationMs", "duration_ms", "duration", "interval", "time", "length", "durationSeconds")) {
        val value = item.opt(key) ?: continue
        val parsed = when (value) {
            is Number -> {
                val number = value.toLong()
                when {
                    number <= 0L -> null
                    // Explicit *Ms keys are already milliseconds; bare
                    // duration/interval numbers are seconds unless huge.
                    key.contains("Ms") || key.contains("_ms") -> number
                    number <= 3_600L -> number * 1_000L
                    else -> number
                }
            }
            is String -> parseChkszDurationText(value)
            else -> null
        }
        if (parsed != null && parsed > 0L) return parsed
    }
    return null
}

private fun parseChkszDurationText(value: String): Long? {
    val text = value.trim()
    if (text.isEmpty()) return null
    if (":" in text) {
        val parts = text.split(":").map { it.trim().toLongOrNull() ?: return null }
        if (parts.size !in 2..3 || parts.any { it < 0L }) return null
        val seconds = parts.fold(0L) { total, part -> total * 60L + part }
        return (seconds * 1_000L).takeIf { it > 0L }
    }
    val number = text.toLongOrNull() ?: text.toDoubleOrNull()?.toLong() ?: return null
    return when {
        number <= 0L -> null
        number <= 3_600L -> number * 1_000L
        else -> number
    }
}

private fun normalizeChkszText(value: String): String =
    value.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

private fun AudioQualityTier.toChkszLevel(): String = when (this) {
    AudioQualityTier.Standard -> "standard"
    AudioQualityTier.High -> "exhigh"
    AudioQualityTier.Lossless -> "lossless"
    AudioQualityTier.HiResolution -> "hires"
    AudioQualityTier.Immersive -> "jyeffect"
    AudioQualityTier.Master -> "jymaster"
}

private fun AudioQualityTier.toChkszSize(): String = when (this) {
    AudioQualityTier.Standard -> "128k"
    AudioQualityTier.High -> "320k"
    AudioQualityTier.Lossless -> "flac"
    AudioQualityTier.HiResolution -> "hires"
    AudioQualityTier.Immersive, AudioQualityTier.Master -> "master"
}
