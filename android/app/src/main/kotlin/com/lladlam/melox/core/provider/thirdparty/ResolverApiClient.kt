package com.lladlam.melox.core.provider.thirdparty

import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.network.MeloXHttpClient
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.LinkedHashMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject

internal const val ResolverResponsePreviewChars = 4_096

/**
 * Outcome of one configured-resolver request, so callers can tell a
 * rate-limit / auth / server failure apart from "this track has no URL"
 * instead of retrying every quality tier against a failing identity.
 */
internal data class ResolverResolveOutcome(
    val url: String? = null,
    val httpStatus: Int? = null,
    val retryAfterMs: Long? = null,
    /** True when the identity is in graded cooldown and no request was sent. */
    val coolingDown: Boolean = false,
    /** True for transport failures (DNS/connect/timeout/TLS), false for HTTP/business. */
    val transportFailure: Boolean = false,
    /** Server marked the URL as a trial/preview clip. */
    val isPreview: Boolean = false,
    /** Clip/track duration the server reported, when present. */
    val previewDurationMs: Long? = null,
)

internal data class ResolverTestResult(
    val url: String? = null,
    val httpStatus: Int? = null,
    val contentType: String? = null,
    val responseBody: String? = null,
    val responseTruncated: Boolean = false,
    val requestError: String? = null,
    val isPreview: Boolean = false,
    val previewDurationMs: Long? = null,
)

/** Bounded, cookie-free API traffic; never alters the official providers' HTTP client. */
internal class ResolverApiClient(
    private val http: OkHttpClient = MeloXHttpClient.thirdPartyAndMedia.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS).retryOnConnectionFailure(false).build(),
    private val now: () -> Long = System::currentTimeMillis,
    private val report: (String) -> Unit = {},
) {
    // Redirect hops to a different host must not land on private/loopback
    // space (the configured endpoint itself may legitimately be LAN), and
    // credential headers never follow cross-host. Query credentials are
    // not forwarded by OkHttp redirects.
    private val guardedHttp: OkHttpClient = http.newBuilder()
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            val origin = request.tag(String::class.java)
            if (origin != null) {
                val originUrl = origin.toHttpUrlOrNull()
                // The restricted media client rewrites cleartext hosts to a
                // synthetic alias before network interceptors run; judge the
                // real destination it tagged, not the alias (comparing the
                // alias against the origin made every cleartext request —
                // including the initial same-host one — look like a
                // cross-host redirect into unresolvable space).
                val realUrl = request.tag(
                    com.lladlam.melox.core.network.RestrictedHttpClient.RealUrlTag::class.java,
                )?.url ?: request.url
                val sameHost = originUrl?.host == realUrl.host
                if (!sameHost) {
                    val guard = com.lladlam.melox.core.network.SsrfGuard
                    if (!guard.isAllowedResolvingUrl(
                            realUrl.toString(),
                            com.lladlam.melox.core.network.SsrfGuard.Policy.PublicOnly)) {
                        throw IOException("resolver redirect to non-public host blocked")
                    }
                    val builder = request.newBuilder()
                    request.headers.names()
                        .filter { it.lowercase(Locale.ROOT) in
                            com.lladlam.melox.core.network.SsrfGuard.CrossHostSensitiveHeaders }
                        .forEach(builder::removeHeader)
                    return@addNetworkInterceptor chain.proceed(builder.build())
                }
            }
            chain.proceed(request)
        }
        .build()
    private data class Entry(val url: String?, val expires: Long, val isPreview: Boolean = false, val previewDurationMs: Long? = null)
    private val lock = Any()
    private val cache = object : LinkedHashMap<String, Entry>(128, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > 128
    }
    private val blocked = object : LinkedHashMap<String, Long>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 16
    }
    private val pending = ConcurrentHashMap<String, CompletableFuture<ResolverResolveOutcome>>()
    /** Consecutive 401/403 count per identity; one track must not ban the resolver. */
    private val authFailureStreak = HashMap<String, Int>()

    /** Explicit tests always make a fresh request and never log response bodies. */
    fun test(settings: ResolverSettings, track: MusicTrack, quality: AudioQualityTier): ResolverTestResult {
        val rawUrl = resolverRequestUrl(settings, track, quality) ?: return ResolverTestResult()
        val url = secureApiKeyUrl(rawUrl) ?: return ResolverTestResult(
            requestError = "Refusing to send apikey over cleartext HTTP to a non-default port",
        )
        var status: Int? = null
        var contentType: String? = null
        val result = try {
            guardedHttp.newCall(buildRequest(url)).execute().use { response ->
                status = response.code
                contentType = response.body.contentType()?.let { "${it.type}/${it.subtype}" }
                readResolverTestResponse(response)
            }
        } catch (error: IOException) {
            ResolverTestResult(httpStatus = status, contentType = contentType,
                requestError = "${error.javaClass.simpleName}: ${error.message.orEmpty()}")
        }
        return result.forDisplay(settings)
    }

    fun resolve(settings: ResolverSettings, track: MusicTrack, quality: AudioQualityTier): String? =
        resolveOutcome(settings, track, quality).url

    /**
     * Graded failure handling (a single track must not take the whole
     * resolver identity offline):
     * - 401/403: per-track negative cache only; identity cooldown (60 s)
     *   only after [AuthFailureBanThreshold] consecutive auth failures,
     *   which indicates a bad credential rather than one rights-blocked song;
     * - 429: identity cooldown honoring Retry-After (default 60 s, clamped);
     * - 5xx / transport: short 10 s cooldown, no retry storm;
     * - 200 with no URL: business "no source", per-track negative cache only.
     *
     * [deadlineMs] caps both the leader's OkHttp call (via call timeout, so
     * abandoning really cancels the socket) and a dedupe waiter's wait.
     * A waiter that times out returns without removing or cancelling the
     * leader; only the leader removes its own pending entry.
     */
    fun resolveOutcome(
        settings: ResolverSettings,
        track: MusicTrack,
        quality: AudioQualityTier,
        deadlineMs: Long = Long.MAX_VALUE,
        /**
         * Manual play penetrates this identity's cooldown (and its
         * negative cache entry); prefetch respects both. A fresh 429
         * still re-arms the identity cooldown either way.
         */
        penetrateCooldown: Boolean = false,
    ): ResolverResolveOutcome {
        val rawUrl = resolverRequestUrl(settings, track, quality) ?: return ResolverResolveOutcome()
        val url = secureApiKeyUrl(rawUrl) ?: run {
            report("${settings.kind.label}: refusing to send apikey over cleartext HTTP")
            return ResolverResolveOutcome()
        }
        val identity = settings.cacheIdentity()
        val key = "$identity:${track.id.sourceId.value}:${track.id.value}:${quality.name}"
        synchronized(lock) {
            cache[key]?.takeIf { now() < it.expires && (it.url != null || !penetrateCooldown) }
                ?.let { return ResolverResolveOutcome(url = it.url, isPreview = it.isPreview, previewDurationMs = it.previewDurationMs) }
            val blockedUntil = blocked[identity] ?: 0L
            if (!penetrateCooldown && now() < blockedUntil) {
                return ResolverResolveOutcome(coolingDown = true, retryAfterMs = blockedUntil - now())
            }
        }
        val future = CompletableFuture<ResolverResolveOutcome>()
        val existing = pending.putIfAbsent(key, future)
        if (existing != null) {
            val waitMs = minOf(9_000L, deadlineMs - now()).coerceAtLeast(0L)
            return try {
                existing.get(waitMs, TimeUnit.MILLISECONDS)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                ResolverResolveOutcome(transportFailure = true)
            } catch (_: Exception) {
                // Waiter timeout/failure never removes or cancels the leader.
                ResolverResolveOutcome(transportFailure = true)
            }
        }

        try {
            // Another owner may have completed between our initial cache check
            // and putIfAbsent. Do not issue the same request a second time.
            synchronized(lock) {
                cache[key]?.takeIf { now() < it.expires && (it.url != null || !penetrateCooldown) }?.let {
                    val outcome = ResolverResolveOutcome(url = it.url, isPreview = it.isPreview, previewDurationMs = it.previewDurationMs)
                    future.complete(outcome)
                    return outcome
                }
                val blockedUntil = blocked[identity] ?: 0L
                if (!penetrateCooldown && now() < blockedUntil) {
                    val outcome = ResolverResolveOutcome(
                        coolingDown = true,
                        retryAfterMs = blockedUntil - now(),
                    )
                    future.complete(outcome)
                    return outcome
                }
            }
            val outcome = executeResolve(settings, identity, url, deadlineMs)
            synchronized(lock) {
                cache[key] = Entry(
                    outcome.url,
                    now() + when {
                        outcome.url != null -> ResolverUrlTtlMs
                        // Transport/rate-limit negatives expire with the short
                        // cooldown instead of pinning the track for 30 s.
                        outcome.transportFailure || outcome.httpStatus == 429 ||
                            (outcome.httpStatus ?: 0) >= 500 -> ShortCooldownMs
                        else -> 30_000L
                    },
                    isPreview = outcome.isPreview,
                    previewDurationMs = outcome.previewDurationMs,
                )
            }
            future.complete(outcome)
            return outcome
        } finally {
            // Do not leave concurrent readers hanging if a programming error escapes.
            future.complete(ResolverResolveOutcome(transportFailure = true))
            pending.remove(key, future)
        }
    }

    private fun executeResolve(
        settings: ResolverSettings,
        identity: String,
        url: HttpUrl,
        deadlineMs: Long,
    ): ResolverResolveOutcome {
        val call = guardedHttp.newCall(buildRequest(url))
        val remainingMs = deadlineMs - now()
        if (remainingMs <= 0L) return ResolverResolveOutcome(transportFailure = true)
        // Abandoning the race must cancel the socket, not just the wait:
        // the call timeout fires at the caller's deadline.
        call.timeout().timeout(minOf(remainingMs, MaxCallMs), TimeUnit.MILLISECONDS)
        return try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val retryAfterMs = parseRetryAfterMs(response.header("Retry-After"))
                    applyFailureCooldown(identity, response.code, retryAfterMs)
                    val detail = runCatching {
                        response.peekBody(512).string()
                            .replace(Regex("\\s+"), " ")
                            .trim()
                            .take(160)
                    }.getOrNull()?.let { redactResolverCredential(it, settings.credential) }
                    report(
                        "${settings.kind.label}: HTTP ${response.code}" +
                            (detail?.takeIf(String::isNotBlank)?.let { ": $it" } ?: ""),
                    )
                    ResolverResolveOutcome(httpStatus = response.code, retryAfterMs = retryAfterMs)
                } else {
                    val parsed = readResolverTestResponse(response)
                    if (parsed.url != null) synchronized(lock) { authFailureStreak.remove(identity) }
                    ResolverResolveOutcome(
                        url = parsed.url, httpStatus = response.code,
                        isPreview = parsed.isPreview,
                        previewDurationMs = parsed.previewDurationMs)
                }
            }
        } catch (_: IOException) {
            // Deadline cancellation (call timeout fired at the caller's
            // deadline) is our own budget, not a transport failure: it
            // must not cool the identity down.
            if (now() >= deadlineMs) {
                return ResolverResolveOutcome(transportFailure = true)
            }
            // Transport failure: short cooldown only, distinct from business
            // "no source" so callers do not treat offline as unavailable-skip.
            block(identity, ShortCooldownMs)
            report("${settings.kind.label}: request failed; cooling down")
            ResolverResolveOutcome(transportFailure = true)
        }
    }

    private fun applyFailureCooldown(identity: String, status: Int, retryAfterMs: Long?) {
        when {
            status == 429 -> block(
                identity,
                (retryAfterMs ?: DefaultRateLimitCooldownMs)
                    .coerceIn(MinRateLimitCooldownMs, MaxRateLimitCooldownMs),
            )
            status == 401 || status == 403 -> synchronized(lock) {
                val streak = (authFailureStreak[identity] ?: 0) + 1
                if (streak >= AuthFailureBanThreshold) {
                    authFailureStreak.remove(identity)
                    blocked[identity] = now() + AuthCooldownMs
                } else {
                    authFailureStreak[identity] = streak
                }
            }
            status >= 500 -> block(identity, ShortCooldownMs)
            // Other 4xx are per-track business failures: no identity ban.
            else -> Unit
        }
    }

    private fun parseRetryAfterMs(value: String?): Long? {
        val text = value?.trim().orEmpty()
        if (text.isEmpty()) return null
        text.toLongOrNull()?.takeIf { it >= 0L }?.let { return it * 1_000L }
        // HTTP-date form: cooldown until that instant.
        val dateMs = runCatching {
            java.time.ZonedDateTime.parse(
                text,
                java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME,
            ).toInstant().toEpochMilli()
        }.getOrNull() ?: return null
        return (dateMs - now()).coerceAtLeast(0L)
    }

    private fun buildRequest(url: HttpUrl): Request = Request.Builder().url(url)
        .tag(String::class.java, url.toString())
        .header("User-Agent", "MeloX-Android")
        .header("Accept", "application/json, text/plain, audio/*;q=0.9, */*;q=0.1").build()

    private fun block(identity: String, cooldownMs: Long) = synchronized(lock) {
        val until = now() + cooldownMs
        if (until > (blocked[identity] ?: 0L)) blocked[identity] = until
    }

    private companion object {
        const val MaxCallMs = 8_000L
        const val ShortCooldownMs = 10_000L
        const val AuthCooldownMs = 60_000L
        const val AuthFailureBanThreshold = 3
        const val DefaultRateLimitCooldownMs = 60_000L
        const val MinRateLimitCooldownMs = 5_000L
        const val MaxRateLimitCooldownMs = 600_000L
    }
}

/**
 * An apikey must never travel in a cleartext query string. An http URL
 * carrying one is upgraded to HTTPS when the port is the default
 * (unambiguous); with an explicit non-default port it is refused (null)
 * rather than guessing a TLS port or leaking the key.
 */
internal fun secureApiKeyUrl(url: HttpUrl): HttpUrl? {
    if (url.scheme != "http") return url
    // Meting `auth` is a credential exactly like CHKSZ `apikey`: neither
    // may travel in a cleartext query string.
    val carriesApiKey = url.queryParameterNames.any {
        it.lowercase(Locale.ROOT) in setOf(
            "apikey", "api_key", "auth", "token", "access_token", "key", "secret")
    }
    if (!carriesApiKey) return url
    if (url.port != 80) return null
    return url.newBuilder().scheme("https").port(443).build()
}

internal fun readResolverResponse(response: Response): String? = readResolverTestResponse(response).url

private fun readResolverTestResponse(response: Response): ResolverTestResult {
    val mime = response.body.contentType()?.let { "${it.type}/${it.subtype}" }.orEmpty().lowercase()
    val result = ResolverTestResult(httpStatus = response.code, contentType = mime.ifBlank { null })
    if (mime.startsWith("audio/") || mime in setOf(
            "application/octet-stream", "application/vnd.apple.mpegurl", "application/x-mpegurl", "video/mp4",
        )) {
        // Redirects are handled by upstream's isolated media client. Closing the
        // response immediately is essential: never download a song as JSON/text.
        return result.copy(url = if (response.isSuccessful) ResolverAudioUrl.valid(response.request.url.toString()) else null)
    }
    if (mime.startsWith("image/")) return result
    val limit = 64L * 1024
    val source = response.body.source()
    if (response.body.contentLength() > limit) {
        source.request(ResolverResponsePreviewChars.toLong())
        return result.copy(responseBody = source.buffer.clone().readUtf8(minOf(source.buffer.size, ResolverResponsePreviewChars.toLong())),
            responseTruncated = true)
    }
    if (source.request(limit + 1)) {
        return result.copy(responseBody = source.buffer.clone().readUtf8(limit), responseTruncated = true)
    }
    // PHP APIs sometimes leave the default text/html MIME type even for JSON
    // or a plain URL. Parse the bounded body, not the MIME label; real HTML
    // markup is not a valid resolver payload and will be rejected by the parser.
    val body = response.body.string()
    val url = if (response.isSuccessful) ResolverAudioUrl.parse(body) else null
    val (preview, previewDurationMs) = if (url == null) false to null
        else detectResolverPreview(body)
    return result.copy(url = url, responseBody = if (url == null) body else null,
        isPreview = preview, previewDurationMs = previewDurationMs)
}

private fun ResolverTestResult.forDisplay(settings: ResolverSettings): ResolverTestResult {
    val sensitiveNames = setOf("auth", "apikey", "api_key", "token", "access_token", "key", "secret")
    val endpointCredentials = settings.endpoint.toHttpUrlOrNull()?.let { endpoint ->
        endpoint.queryParameterNames.filter { it.lowercase() in sensitiveNames }
            .flatMap { endpoint.queryParameterValues(it) }.filterNotNull()
    }.orEmpty()
    val credentials = (listOf(settings.credential) + endpointCredentials).filter { it.isNotBlank() }.distinct().sortedByDescending { it.length }
    fun redact(text: String) = credentials.fold(text) { result, credential -> redactResolverCredential(result, credential) }
    val body = responseBody?.let(::redact)
    val error = requestError?.let(::redact)
    return copy(responseBody = body?.take(ResolverResponsePreviewChars),
        responseTruncated = responseTruncated || (body?.length ?: 0) > ResolverResponsePreviewChars,
        requestError = error?.take(ResolverResponsePreviewChars))
}

private fun redactResolverCredential(text: String, credential: String): String {
    if (credential.isBlank()) return text
    val encoded = URLEncoder.encode(credential, "UTF-8")
    val variants = listOf(credential, encoded, encoded.replace("+", "%20"),
        JSONObject.quote(credential).removeSurrounding("\"")).distinct().sortedByDescending { it.length }
    return variants.fold(text) { redacted, value -> redacted.replace(value, "[redacted]") }
}

/**
 * Conservative preview marking from a resolver JSON body: explicit
 * preview/trial flags or a freeTrialInfo object. A bare short duration is
 * reported for the caller to compare against the track duration; it is
 * not by itself proof of a preview (short songs exist).
 */
internal fun detectResolverPreview(body: String): Pair<Boolean, Long?> {
    val text = body.trim()
    if (!text.startsWith("{") && !text.startsWith("[")) return false to null
    val root = runCatching { org.json.JSONTokener(text).nextValue() }.getOrNull()
        ?: return false to null
    var preview = false
    var durationMs: Long? = null
    var nodesLeft = 256
    val stack = ArrayDeque<Any?>()
    stack.addLast(root)
    while (stack.isNotEmpty() && nodesLeft-- > 0) {
        when (val value = stack.removeLast()) {
            is JSONObject -> {
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val child = value.opt(key)
                    when (key.lowercase(Locale.ROOT)) {
                        "preview", "ispreview", "is_preview", "trial", "istrial" ->
                            if (child == true) preview = true
                        "freetrialinfo", "free_trial_info" ->
                            if (child != null && child != JSONObject.NULL &&
                                child.toString().isNotBlank() &&
                                child.toString() != "{}") preview = true
                        "durationms", "duration_ms" ->
                            (child as? Number)?.toLong()?.takeIf { it > 0L }
                                ?.let { durationMs = durationMs ?: it }
                        "duration", "length" ->
                            (child as? Number)?.toLong()?.takeIf { it in 1..3_600L }
                                ?.let { durationMs = durationMs ?: it * 1_000L }
                    }
                    if (child is JSONObject || child is org.json.JSONArray) {
                        stack.addLast(child)
                    }
                }
            }
            is org.json.JSONArray ->
                for (i in 0 until minOf(value.length(), 20)) stack.addLast(value.opt(i))
            else -> Unit
        }
    }
    return preview to durationMs
}
