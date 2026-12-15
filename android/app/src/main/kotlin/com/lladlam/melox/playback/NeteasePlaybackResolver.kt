package com.lladlam.melox.playback

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import com.lladlam.melox.core.audio.MusicQuality
import com.lladlam.melox.core.audio.MusicQualityRuntime
import com.lladlam.melox.core.audio.MeloXPlaybackUnavailableException
import com.lladlam.melox.core.audio.NeteaseQualityClient
import com.lladlam.melox.core.audio.NeteasePlaybackUnavailableException
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import com.lladlam.melox.core.network.NeteaseSearchClient
import com.lladlam.melox.core.network.SsrfGuard
import com.lladlam.melox.core.music.provider.PlaybackAccountStore
import java.io.IOException
import java.util.LinkedHashMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Why a NetEase resolution failed, where the data allows distinguishing. */
enum class NeteasePlaybackFailureKind {
    /** VIP/membership or trial-only: full audio needs entitlement. */
    Membership,
    Region,
    Copyright,
    /** Rights/membership/region could not be separated from available data. */
    MembershipOrRights,
    Unavailable,
}

class NeteasePlaybackFailureException(
    val kind: NeteasePlaybackFailureKind,
    message: String,
    cause: Throwable? = null,
) : MeloXPlaybackUnavailableException(message, cause)

@OptIn(UnstableApi::class)
class NeteasePlaybackResolver(
    private val cookieProvider: () -> String = { "" },
    @Suppress("UNUSED_PARAMETER")
    private val client: NeteaseSearchClient = NeteaseSearchClient(cookieProvider = cookieProvider),
    private val localSourceProvider: (Long) -> Uri? = { null },
    private val providerLocalSourceProvider: (MusicResourceId) -> Uri? = { null },
    private val crossProviderFallback: CrossProviderPlaybackFallbackResolver? = null,
    private val providerPlaybackEnabled: (com.lladlam.melox.core.music.model.MusicSource) -> Boolean = { true },
    private val thirdPartySourcesEnabled: () -> Boolean = { true },
    private val thirdPartyResolver: ThirdPartyPlaybackResolver? = null,
    private val secondaryResolver: PlaybackSecondaryResolver? = null,
    /** See ProviderPlaybackResolver.onAuthFailure (playback-slot bypass + one main retry). */
    private val onAuthFailure: (MusicSource) -> Boolean = { false },
    /** See ProviderPlaybackResolver.onSessionExpired (SessionExpiry surface). */
    private val onSessionExpired: (MusicSource) -> Unit = {},
    /** See ProviderPlaybackResolver.spotifySessionRefresher. */
    private val spotifySessionRefresher: (suspend () -> Unit)? = null,
) : ResolvingDataSource.Resolver {
    private data class ResolveKey(
        val songId: Long,
        val quality: MusicQuality,
        val cookieHeader: String,
        val fallbackIdentity: String,
        val metadataIdentity: String,
    )
    private data class ResolvedRequest(
        val uri: Uri,
        val headers: Map<String, String> = emptyMap(),
        val expiresAtEpochMs: Long? = null,
        val cacheIdentity: String = "netease",
        val requiresPublicOnlyClient: Boolean = false,
        val sourceLabel: String = "netease",
        val isPreview: Boolean = false,
        val previewDurationMs: Long? = null,
        val isDegraded: Boolean = false,
        val matchVerified: Boolean = true,
        val noticeMessage: String? = null,
        val actualQuality: AudioQualityTier? = null,
    )
    private data class RecentFailure(val error: Throwable, val atMs: Long)

    private val cacheLock = Any()
    private val resolvedUris = object : LinkedHashMap<ResolveKey, ResolvedRequest>(MAX_RESOLVED_URIS, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ResolveKey, ResolvedRequest>?): Boolean =
            size > MAX_RESOLVED_URIS
    }
    private val inFlight = ConcurrentHashMap<ResolveKey, CompletableFuture<ResolvedRequest>>()

    /** 429/transport cooldown, epoch ms, scoped to account identity. */
    private val providerCooldownUntilMs = ConcurrentHashMap<String, Long>()

    private fun cooldownKey(): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(cookieProvider().toByteArray())
            .joinToString("") { "%02x".format(it) }

    private val probeClient by lazy { SsrfGuard.publicOnlyMediaClient() }

    /**
     * Drop cached resolutions so the next prepare re-resolves. Engine hook:
     * on HTTP 403/410 from the CDN call [invalidate] for the track (or
     * [invalidateAll]) and re-prepare instead of retrying the dead URL.
     */
    fun invalidate(songId: Long) {
        synchronized(cacheLock) {
            resolvedUris.keys.removeAll { it.songId == songId }
            recentFailures.keys.removeAll { it.songId == songId }
        }
        PlaybackResolutionNotice.clear("netease:$songId")
    }

    fun invalidate(trackKey: String) {
        val uri = runCatching { Uri.parse(trackKey) }.getOrNull()
        val songId = uri?.lastPathSegment?.toLongOrNull()
        if (uri?.host == SONG_HOST && songId != null) {
            invalidate(songId)
            return
        }
        providerDelegate?.invalidate(trackKey)
    }

    fun invalidateAll() {
        synchronized(cacheLock) {
            resolvedUris.clear()
            recentFailures.clear()
        }
        providerDelegate?.invalidateAll()
        PlaybackResolutionNotice.clear()
    }

    /**
     * 「音源不可用」短期冷却表。
     *
     * ExoPlayer 在数据源解析失败后会**反复重试**，而每次重试都会重跑整条降级链
     * （官方 → 跨平台兜底，含多处十几秒超时）。2026-09-30 真机实测：
     * 同一首歌 22 秒内跑了两轮完整兜底，播放器一直停在 `STATE_BUFFERING`，
     * 用户看到的就是「进度条一直转、没有任何提示」。
     *
     * 把这类失败记住 [FAILURE_COOLDOWN_MS]，重试时立刻抛出，让 `onPlayerError`
     * 尽快触发（从而给出跳过/提示），而不是让用户干等。
     * 只记「音源不可用」语义的异常；网络抖动等仍走正常重试。
     */
    private val recentFailures = object : LinkedHashMap<ResolveKey, RecentFailure>(MAX_RESOLVED_URIS, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ResolveKey, RecentFailure>?): Boolean =
            size > MAX_RESOLVED_URIS
    }

    private val qualityClient = NeteaseQualityClient(cookieProvider = cookieProvider)

    private val fallbackChain = PlaybackFallbackChain(crossProviderFallback, thirdPartyResolver, secondaryResolver)

    @Volatile
    private var providerDelegate: ProviderPlaybackResolver? = null

    /**
     * Resolves the same source used by ExoPlayer for offline analysis. Keeping
     * this path in the resolver guarantees that AutoMix never analyses a
     * different quality (or a stale anonymous URL) from the playing deck.
     */
    fun resolveSongUri(
        songId: Long,
        quality: MusicQuality = MusicQualityRuntime.selected,
    ): Uri = resolveSongRequest(
        songId, quality, fallbackRequest = null, manualPlay = false,
    ).uri

    private fun resolveSongRequest(
        songId: Long,
        quality: MusicQuality,
        fallbackRequest: CrossProviderFallbackRequest?,
        manualPlay: Boolean = true,
    ): ResolvedRequest {
        localSourceProvider(songId)?.let { return ResolvedRequest(it) }
        val cookieHeader = cookieProvider()
        val key = ResolveKey(
            songId = songId,
            quality = quality,
            cookieHeader = cookieHeader,
            fallbackIdentity = fallbackChain.cacheIdentity(),
            metadataIdentity = fallbackRequest?.let {
                "${it.title}\u001f${it.artist}\u001f${it.durationMs.orZero()}"
            }.orEmpty(),
        )
        cached(key)?.let { return it }
        recentFailure(key)?.let { throw it }
        // Manual play penetrates cooldown; prefetch/analysis respects it.
        if (!manualPlay) {
            providerCooldownUntilMs[cooldownKey()]?.let { until ->
                if (System.currentTimeMillis() < until) {
                    throw PlaybackHoldException(
                        PlaybackFailureReason.RateLimited,
                        "网易云音乐请求过于频繁或网络不可用，请稍后重试",
                    )
                }
            }
        }
        // Whole-chain deadline: native + fallback share one budget.
        val chainDeadlineMs = System.currentTimeMillis() + WHOLE_CHAIN_BUDGET_MS
        val pending = CompletableFuture<ResolvedRequest>()
        val existing = inFlight.putIfAbsent(key, pending)
        if (existing != null) {
            if (existing.isCompletedExceptionally) {
                inFlight.remove(key, existing)
            } else {
                // Waiter must not remove the leader on timeout.
                return runCatching {
                    existing.get(
                        (chainDeadlineMs - System.currentTimeMillis())
                            .coerceAtLeast(1_000L),
                        TimeUnit.MILLISECONDS,
                    )
                }.getOrElse {
                    throw IOException("Unable to resolve playback source", it.cause ?: it)
                }
            }
        }
        var degradedNative: ResolvedRequest? = null
        var degradedActual: AudioQualityTier? = null
        var transportError: Throwable? = null
        return try {
            val resolved = try {
                // One main-account retry when the playback slot fails auth,
                // or serves preview/degraded while main may do better;
                // cookieProvider re-reads the (now bypassed) slot selection.
                var retriedWithMain = false
                var slotSource: com.lladlam.melox.core.audio.NeteasePlaybackSource? = null
                var resolvedSource: com.lladlam.melox.core.audio.NeteasePlaybackSource? = null
                while (resolvedSource == null) {
                    val candidate = try {
                        qualityClient.playbackSourceBlocking(
                            songId = songId,
                            requestedQuality = quality,
                        )
                    } catch (error: Throwable) {
                        if (!retriedWithMain && looksLikeAuthFailure(error) &&
                            runCatching { onAuthFailure(MusicSource.Netease) }.getOrDefault(false)
                        ) {
                            retriedWithMain = true
                            Log.i(TAG, "NetEase playback slot auth failed; retrying with main account")
                            continue
                        }
                        if (looksLikeAuthFailure(error)) {
                            runCatching { onSessionExpired(MusicSource.Netease) }
                        }
                        recordProviderCooldown(error)
                        slotSource?.let { resolvedSource = it }
                        if (resolvedSource == null) {
                            // Transport failure enters fallback (Smart);
                            // MembershipOnly does not bypass for it.
                            if (error is IOException &&
                                error !is MeloXPlaybackUnavailableException &&
                                !looksLikeAuthFailure(error)
                            ) {
                                transportError = error
                                throw NeteasePlaybackFailureException(
                                    NeteasePlaybackFailureKind.Unavailable,
                                    "网易云网络错误",
                                    error,
                                )
                            }
                            throw error
                        }
                        break
                    }
                    val candidateActual = PlaybackQualityHonesty.honestActualQuality(
                        MusicSource.Netease,
                        candidate.quality?.toCommonTier(),
                        candidate.bitrate,
                        candidate.format,
                    )
                    val candidateDegraded = PlaybackQualityHonesty.isDegraded(
                        MusicSource.Netease, quality.toCommonTier(), candidateActual,
                    )
                    if (!retriedWithMain && candidateDegraded &&
                        runCatching { onAuthFailure(MusicSource.Netease) }.getOrDefault(false)
                    ) {
                        slotSource = candidate
                        retriedWithMain = true
                        Log.i(TAG, "NetEase playback slot degraded; retrying with main account")
                        continue
                    }
                    // Keep the better of slot/main when both degraded.
                    val slotActual = slotSource?.let {
                        PlaybackQualityHonesty.honestActualQuality(
                            MusicSource.Netease, it.quality?.toCommonTier(),
                            it.bitrate, it.format,
                        )
                    }
                    resolvedSource = if (
                        slotSource != null && slotActual != null &&
                        (candidateActual == null ||
                            slotActual.ordinal > candidateActual.ordinal)
                    ) {
                        slotSource
                    } else {
                        candidate
                    }
                }
                val source = resolvedSource!!
                if (quality == MusicQualityRuntime.selected) {
                    CrossProviderPlaybackRuntime.clear(songId)
                }
                // Anonymous outer-url is a blind redirect: probe it before
                // caching/returning so a VIP/region/copyright dead end (or a
                // trial clip) goes to fallback instead of failing in-player.
                if (isAnonymousOuterUrl(source.url)) {
                    try {
                        probeAnonymousOuterUrl(source.url, fallbackRequest?.durationMs)
                    } catch (error: IOException) {
                        if (error is MeloXPlaybackUnavailableException) throw error
                        transportError = error
                        throw NeteasePlaybackFailureException(
                            NeteasePlaybackFailureKind.Unavailable,
                            "网易云网络错误",
                            error,
                        )
                    }
                }
                val actual = PlaybackQualityHonesty.honestActualQuality(
                    MusicSource.Netease,
                    source.quality?.toCommonTier(),
                    source.bitrate,
                    source.format,
                )
                val degraded = PlaybackQualityHonesty.isDegraded(
                    MusicSource.Netease, quality.toCommonTier(), actual,
                )
                val native = ResolvedRequest(
                    uri = Uri.parse(source.url),
                    headers = neteaseCdnHeaders(source.url),
                    expiresAtEpochMs = neteaseExpiry(source.url),
                    sourceLabel = "netease",
                    isDegraded = degraded,
                    noticeMessage = if (degraded) {
                        "当前仅能以较低音质播放，登录或开通会员后可听更高音质"
                    } else {
                        null
                    },
                    actualQuality = actual,
                )
                if (actual != null && quality == MusicQualityRuntime.selected) {
                    MusicQualityRuntime.recordActual(
                        songId = songId,
                        requested = quality,
                        actual = actual.toMusicQuality(quality),
                    )
                }
                if (degraded) {
                    // Native degraded is flagged and enters fallback as a
                    // membership failure; kept only if nothing proven
                    // better exists. Never cached under the lossless key.
                    degradedNative = native
                    degradedActual = actual
                    throw NeteasePlaybackFailureException(
                        NeteasePlaybackFailureKind.Membership,
                        "网易云当前仅能以较低音质播放",
                    )
                }
                native
            } catch (error: MeloXPlaybackUnavailableException) {
                run {
                val track = fallbackTrack(songId, fallbackRequest)
                // Membership semantics: only membership/region/copyright
                // (incl. degraded/preview) bypass MembershipOnly. A plain
                // unavailable/non-membership failure must not.
                val kind = (error as? NeteasePlaybackFailureException)?.kind
                val membershipFailure = when (kind) {
                    NeteasePlaybackFailureKind.Membership,
                    NeteasePlaybackFailureKind.Region,
                    NeteasePlaybackFailureKind.Copyright,
                    NeteasePlaybackFailureKind.MembershipOrRights,
                    -> true
                    else -> degradedNative != null
                }
                val outcome = track?.let {
                    fallbackChain.resolveOutcome(
                        it, quality.toCommonTier(), membershipFailure,
                        deadlineMs = chainDeadlineMs,
                        manualPlay = manualPlay,
                    )
                }
                val fallback = outcome?.resolution
                if (fallback == null) {
                    degradedNative?.let { return@run it }
                    val reason = when (kind) {
                        NeteasePlaybackFailureKind.Membership ->
                            PlaybackFailureReason.Membership
                        NeteasePlaybackFailureKind.Region ->
                            PlaybackFailureReason.Region
                        NeteasePlaybackFailureKind.Copyright ->
                            PlaybackFailureReason.Copyright
                        NeteasePlaybackFailureKind.MembershipOrRights ->
                            PlaybackFailureReason.Membership
                        else -> transportError?.let(::classifyPlaybackFailure)
                            ?.takeIf {
                                it == PlaybackFailureReason.Network ||
                                    it == PlaybackFailureReason.Offline ||
                                    it == PlaybackFailureReason.RateLimited ||
                                    it == PlaybackFailureReason.Timeout
                            }
                            ?: outcome?.reason
                            ?: PlaybackFailureReason.Unavailable
                    }
                    throw playbackFailureException(reason, "网易云音乐", error)
                }
                // Degraded native full track beats a preview/unverified
                // or unknown/not-better fallback.
                if (degradedNative != null &&
                    (fallback.isPreview || !fallback.matchVerified ||
                        degradedActual == null ||
                        !PlaybackQualityHonesty.candidateBeatsKnown(
                            fallback.actualQuality, degradedActual!!,
                        ))
                ) {
                    return@run degradedNative!!
                }
                val nowMs = System.currentTimeMillis()
                // Expired fallback URL discarded, never revived.
                val reportedExpiry = fallback.expiresAtEpochMs
                if (reportedExpiry != null && reportedExpiry <= nowMs) {
                    degradedNative?.let { return@run it }
                    throw playbackFailureException(
                        PlaybackFailureReason.Unavailable, "网易云音乐", error,
                    )
                }
                fallback.crossProvider?.let { cross ->
                    cross.reportedActualQuality?.let { reported ->
                        MusicQualityRuntime.recordActual(
                            songId = songId,
                            requested = quality,
                            actual = reported.toMusicQuality(quality),
                        )
                    }
                    if (quality == MusicQualityRuntime.selected) {
                        CrossProviderPlaybackRuntime.record(songId, cross.source)
                    }
                }
                val isThirdParty = fallback.thirdParty != null
                if (isThirdParty &&
                    !SsrfGuard.isAllowedLiteralUrl(fallback.url, SsrfGuard.Policy.PublicOnly)
                ) {
                    degradedNative?.let { return@run it }
                    throw error
                }
                // Legacy preview TTL capped at 5 minutes, never 30.
                val ttlCapMs = if (fallback.isPreview) {
                    PREVIEW_URL_TTL_MS
                } else {
                    SIGNED_URL_TTL_MS
                }
                val fallbackDegraded = PlaybackQualityHonesty.isDegraded(
                    fallback.crossProvider?.source,
                    quality.toCommonTier(),
                    fallback.actualQuality,
                )
                ResolvedRequest(
                    uri = Uri.parse(fallback.url),
                    headers = if (isThirdParty) {
                        PluginResolverSource.sanitizePluginHeaders(fallback.url, fallback.requestHeaders)
                    } else {
                        fallback.requestHeaders.filterKeys {
                            !it.equals("Range", ignoreCase = true)
                        }
                    },
                    expiresAtEpochMs = fallback.expiresAtEpochMs
                        ?.let { minOf(it, nowMs + ttlCapMs) }
                        ?: (nowMs + ttlCapMs),
                    cacheIdentity = fallback.cacheIdentity,
                    requiresPublicOnlyClient = isThirdParty,
                    sourceLabel = fallback.thirdParty?.sourceLabel
                        ?: fallback.crossProvider?.source?.storageValue
                        ?: "fallback",
                    isPreview = fallback.isPreview,
                    previewDurationMs = fallback.previewDurationMs,
                    isDegraded = fallbackDegraded,
                    matchVerified = fallback.matchVerified,
                    noticeMessage = when {
                        fallback.isPreview ->
                            "当前仅能试听片段，登录或开通会员后可听完整版"
                        !fallback.matchVerified ->
                            "当前为未严格验证的同名匹配，版本可能与原曲不同"
                        fallbackDegraded ->
                            "当前仅能以较低音质播放，登录或开通会员后可听更高音质"
                        else -> null
                    },
                    actualQuality = fallback.actualQuality,
                )
                }
            }
            // Record for download reuse with quality+account keys; actual
            // is the proven tier or null (unknown), never backfilled.
            LastPlayableSourceStore.record(
                id = MusicResourceId(MusicSource.Netease, songId.toString()),
                url = resolved.uri.toString(),
                headers = resolved.headers,
                expiresAtMs = resolved.expiresAtEpochMs,
                isPreview = resolved.isPreview,
                requestedQuality = quality.toCommonTier(),
                actualQuality = resolved.actualQuality,
                accountKey = ProviderPlaybackRuntime.authKey(MusicSource.Netease)
                    .takeIf(String::isNotBlank),
            )
            synchronized(cacheLock) {
                recentFailures.remove(key)
                // Preview/degraded never cached as the full tier.
                if (!resolved.isPreview && !resolved.isDegraded) {
                    resolvedUris[key] = resolved
                }
            }
            pending.complete(resolved)
            resolved
        } catch (error: Throwable) {
            if (error.blocksPlaybackSource()) {
                synchronized(cacheLock) {
                    recentFailures[key] = RecentFailure(error, System.currentTimeMillis())
                }
            }
            pending.completeExceptionally(error)
            throw error
        } finally {
            inFlight.remove(key, pending)
        }
    }

    override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
        val uri = dataSpec.uri
        if (ProviderPlaybackResolver.isProviderTrackUri(uri)) {
            val delegate = providerDelegate()
                ?: throw IOException("MeloX provider playback runtime is not initialized")
            return delegate.resolveDataSpec(dataSpec)
        }
        if (uri.scheme != MELOX_SCHEME || uri.host != SONG_HOST) {
            return dataSpec
        }

        val songId = uri.lastPathSegment?.toLongOrNull()
            ?: throw IOException("Invalid MeloX song URI: $uri")
        localSourceProvider(songId)?.let { local ->
            return dataSpec.withUri(local)
        }
        val requestedQuality = MusicQuality.fromApiLevel(uri.getQueryParameter(QUALITY_QUERY))
            ?: MusicQualityRuntime.selected
        val currentCookieHeader = cookieProvider()
        val fallbackRequest = fallbackRequest(uri, songId, requestedQuality)
        val key = resolveKey(songId, requestedQuality, currentCookieHeader, fallbackRequest)

        val resolved = resolveSongRequest(songId, requestedQuality, fallbackRequest)

        val info = ResolvedPlaybackInfo(
            trackKey = "netease:$songId",
            sourceLabel = resolved.sourceLabel,
            isPreview = resolved.isPreview,
            previewDurationMs = resolved.previewDurationMs,
            actualQuality = resolved.actualQuality,
            expiresAtEpochMs = resolved.expiresAtEpochMs,
            requiresPublicOnlyClient = resolved.requiresPublicOnlyClient,
            message = resolved.noticeMessage,
            matchVerified = resolved.matchVerified,
            isDegraded = resolved.isDegraded,
        )
        PlaybackResolutionNotice.record(info)
        return dataSpec.buildUpon()
            .setUri(resolved.uri)
            .setHttpRequestHeaders(dataSpec.httpRequestHeaders + resolved.headers)
            .setCustomData(info)
            // No setKey: the canonical v3 cache key
            // (MeloXMediaCache.buildKey, account+URI-quality+actual-source)
            // is built and pinned by the playback service's routing layer
            // from [info]. A resolver-local key here (old netease:v4 hash)
            // never reached CacheDataSource — its key factory sees the
            // pre-resolution spec — and the routing layer superseded any
            // non-v3 key, so it was dead weight that only looked like the
            // cache identity. Preview/degraded bypass is via [info].
            .build()
    }

    override fun resolveReportedUri(uri: Uri): Uri {
        if (ProviderPlaybackResolver.isProviderTrackUri(uri)) {
            return providerDelegate()?.resolveReportedUri(uri) ?: uri
        }
        if (uri.scheme != MELOX_SCHEME || uri.host != SONG_HOST) return uri
        val songId = uri.lastPathSegment?.toLongOrNull() ?: return uri
        localSourceProvider(songId)?.let { return it }
        val requestedQuality = MusicQuality.fromApiLevel(uri.getQueryParameter(QUALITY_QUERY))
            ?: MusicQualityRuntime.selected
        val currentCookieHeader = cookieProvider()
        val fallbackRequest = fallbackRequest(uri, songId, requestedQuality)
        return cached(resolveKey(songId, requestedQuality, currentCookieHeader, fallbackRequest))?.uri ?: uri
    }

    fun prefetch(uri: Uri) {
        if (ProviderPlaybackResolver.isProviderTrackUri(uri)) {
            providerDelegate()?.prefetch(uri)
            return
        }
        if (uri.scheme != MELOX_SCHEME || uri.host != SONG_HOST) return
        val songId = uri.lastPathSegment?.toLongOrNull() ?: return
        val quality = MusicQuality.fromApiLevel(uri.getQueryParameter(QUALITY_QUERY))
            ?: MusicQualityRuntime.selected
        resolveSongRequest(
            songId, quality, fallbackRequest(uri, songId, quality),
            manualPlay = false,
        )
    }

    private fun resolveKey(
        songId: Long,
        quality: MusicQuality,
        cookieHeader: String,
        fallbackRequest: CrossProviderFallbackRequest?,
    ) = ResolveKey(
        songId = songId,
        quality = quality,
        cookieHeader = cookieHeader,
        fallbackIdentity = fallbackChain.cacheIdentity(),
        metadataIdentity = fallbackRequest?.let {
            "${it.title}\u001f${it.artist}\u001f${it.durationMs.orZero()}"
        }.orEmpty(),
    )

    private fun fallbackRequest(
        uri: Uri,
        songId: Long,
        quality: MusicQuality,
    ): CrossProviderFallbackRequest? {
        val title = uri.getQueryParameter(TITLE_QUERY)?.takeIf(String::isNotBlank) ?: return null
        val artist = uri.getQueryParameter(ARTIST_QUERY)?.takeIf(String::isNotBlank) ?: return null
        return CrossProviderFallbackRequest(
            songId = songId,
            title = title,
            artist = artist,
            durationMs = uri.getQueryParameter(DURATION_QUERY)?.toLongOrNull()?.takeIf { it > 0L },
            quality = quality.toCommonTier(),
        )
    }

    private fun cached(key: ResolveKey): ResolvedRequest? = synchronized(cacheLock) {
        resolvedUris[key]?.also { cached ->
            if (cached.expiresAtEpochMs?.let { System.currentTimeMillis() >= it } == true) {
                resolvedUris.remove(key)
                return@synchronized null
            }
        }
    }

    /**
     * Third-party stage for a legacy NetEase song. CHKSZ resolves by song ID;
     * LX scripts use their own source selection and may also match by metadata.
     */
    private fun fallbackTrack(
        songId: Long,
        request: CrossProviderFallbackRequest?,
    ): MusicTrack? {
        return MusicTrack(
            id = MusicResourceId(MusicSource.Netease, songId.toString()),
            title = request?.title.orEmpty(),
            artists = request?.artist.orEmpty()
                .let(CrossProviderPlaybackFallbackResolver::splitArtists)
                .map { MusicArtistRef(name = it) },
            durationMs = request?.durationMs,
            providerMetadata = ProviderTrackMetadata.Netease(songId),
        )
    }

    /** 命中冷却期内的失败则原样抛出；过期则清除。 */
    private fun recentFailure(key: ResolveKey): Throwable? = synchronized(cacheLock) {
        val recent = recentFailures[key] ?: return@synchronized null
        if (System.currentTimeMillis() - recent.atMs > FAILURE_COOLDOWN_MS) {
            recentFailures.remove(key)
            return@synchronized null
        }
        Log.i(TAG, "Resolve skipped (recent source failure) song=${key.songId} quality=${key.quality}")
        recent.error
    }

    private fun isAnonymousOuterUrl(url: String): Boolean =
        url.contains("/song/media/outer/url")

    /**
     * Probe the anonymous outer-url redirect before trusting it: status,
     * content type and total length. A trial clip is detected when the total
     * length cannot hold the known track duration even at ~48kbps. Failures
     * throw [NeteasePlaybackFailureException] so the fallback chain runs and
     * the failure kind (membership vs rights) is not flattened. Probe
     * transport errors are NOT treated as no-source: they propagate as
     * IOException so the queue does not skip on a network blip.
     */
    private fun probeAnonymousOuterUrl(url: String, durationMs: Long?) {
        val request = okhttp3.Request.Builder()
            .url(url)
            .header("Range", "bytes=0-1023")
            .header("Referer", "https://music.163.com/")
            .build()
        val response = try {
            probeClient.newCall(request).execute()
        } catch (error: IOException) {
            recordProviderCooldown(error)
            throw error
        }
        response.use {
            val code = it.code
            if (code == 401 || code == 403) {
                throw NeteasePlaybackFailureException(
                    NeteasePlaybackFailureKind.MembershipOrRights,
                    "网易云匿名音源被拒绝（会员/地区/版权限制）",
                )
            }
            if (code == 404 || code == 410) {
                throw NeteasePlaybackFailureException(
                    NeteasePlaybackFailureKind.Unavailable,
                    "网易云匿名音源不存在或已失效",
                )
            }
            if (code == 429) {
                providerCooldownUntilMs[cooldownKey()] =
                    System.currentTimeMillis() + RATE_LIMIT_COOLDOWN_MS
                throw IOException("网易云音乐请求过于频繁，请稍后重试")
            }
            if (!it.isSuccessful) {
                throw NeteasePlaybackFailureException(
                    NeteasePlaybackFailureKind.Unavailable,
                    "网易云匿名音源探测失败（HTTP $code）",
                )
            }
            val contentType = it.header("Content-Type")?.lowercase(java.util.Locale.ROOT).orEmpty()
            val audioLike = contentType.startsWith("audio/") ||
                contentType.contains("octet-stream") || contentType.isBlank()
            if (!audioLike) {
                // HTML/JSON error page behind a 200: not playable audio.
                throw NeteasePlaybackFailureException(
                    NeteasePlaybackFailureKind.MembershipOrRights,
                    "网易云匿名音源返回的不是音频（会员/地区/版权限制）",
                )
            }
            val totalBytes = it.header("Content-Range")
                ?.substringAfter('/', "")
                ?.toLongOrNull()
                ?: it.header("Content-Length")?.toLongOrNull()
                    ?.takeIf { code == 200 }
            val durationSec = durationMs?.takeIf { it > 0L }?.div(1_000L)
            if (totalBytes != null && durationSec != null && durationSec > 45L &&
                totalBytes < durationSec * 6_000L
            ) {
                throw NeteasePlaybackFailureException(
                    NeteasePlaybackFailureKind.Membership,
                    "网易云匿名音源仅为试听片段，需要会员或登录后播放完整版",
                )
            }
        }
    }

    /**
     * Expiry for a NetEase URL: server `expi`/`expire`/`deadline` parameter
     * (absolute epoch s/ms) when present and sooner, else 30 minutes. The
     * quality client does not surface the payload `expi` field, so the URL
     * parameter + conservative cap is what the resolver can honestly use.
     */
    private fun neteaseExpiry(url: String): Long {
        val nowMs = System.currentTimeMillis()
        val query = url.substringAfter('?', "").substringBefore('#')
        var known: Long? = null
        for (part in query.split('&')) {
            val name = part.substringBefore('=').lowercase(java.util.Locale.ROOT)
            if (name !in setOf("expi", "expire", "expires", "deadline")) continue
            val value = part.substringAfter('=', "").toLongOrNull() ?: continue
            known = when {
                value > 100_000_000_000L -> value
                value > 1_000_000_000L -> value * 1_000L
                // Small expi = seconds-from-now in some NetEase payloads.
                value in 1..86_400L -> nowMs + value * 1_000L
                else -> continue
            }
            break
        }
        val cap = nowMs + SIGNED_URL_TTL_MS
        return minOf(known?.takeIf { it > nowMs } ?: cap, cap)
    }

    /** Default Referer only for NetEase CDN hosts, never globally. */
    private fun neteaseCdnHeaders(url: String): Map<String, String> {
        val host = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("")
        val isNeteaseCdn = host == "music.163.com" || host.endsWith(".music.126.net") ||
            host.endsWith(".126.net")
        return if (isNeteaseCdn) mapOf("Referer" to "https://music.163.com/") else emptyMap()
    }

    private fun looksLikeAuthFailure(error: Throwable?): Boolean {
        val text = generateSequence(error) { it.cause }
            .mapNotNull { it.message }
            .joinToString(" ")
            .lowercase(java.util.Locale.ROOT)
        return listOf(
            "401", "403", "unauthorized", "forbidden", "未登录", "登录已过期", "登录状态无效",
            "登录状态已失效", "登录失效", "请重新登录", "music_u", "session expired",
            // QQ / Bilibili / Spotify / Jellyfin / Apple auth-expiry shapes.
            "invalid_grant", "token expired", "access token expired",
            "refresh token", "sessdata", "-101", "账号未登录", "login required",
            "authkey", "music-user-token", "invalid token", "token无效", "令牌已过期",
        ).any { it in text }
    }

    private fun recordProviderCooldown(error: Throwable) {
        val text = generateSequence(error) { it.cause }
            .mapNotNull { it.message }
            .joinToString(" ")
        val cooldownMs = when {
            "429" in text -> RATE_LIMIT_COOLDOWN_MS
            error is java.net.UnknownHostException ||
                error is java.net.SocketTimeoutException ||
                error is java.net.ConnectException ||
                error is java.net.NoRouteToHostException ||
                error is javax.net.ssl.SSLException -> TRANSPORT_COOLDOWN_MS
            else -> return
        }
        providerCooldownUntilMs[cooldownKey()] =
            System.currentTimeMillis() + cooldownMs
    }

    private fun providerDelegate(): ProviderPlaybackResolver? {
        providerDelegate?.let { return it }
        val registry = ProviderPlaybackRuntime.registryOrNull() ?: return null
        return synchronized(this) {
            providerDelegate ?: ProviderPlaybackResolver(
                neteaseResolver = this,
                providers = registry,
                localSourceProvider = providerLocalSourceProvider,
                authKeyProvider = ProviderPlaybackRuntime::authKey,
                providerPlaybackEnabled = providerPlaybackEnabled,
                thirdPartySourcesEnabled = thirdPartySourcesEnabled,
                crossProviderFallback = crossProviderFallback,
                thirdPartyResolver = thirdPartyResolver,
                secondaryResolver = secondaryResolver,
                onAuthFailure = onAuthFailure,
                onSessionExpired = onSessionExpired,
                spotifySessionRefresher = spotifySessionRefresher,
            ).also { providerDelegate = it }
        }
    }

    companion object {
        private const val MELOX_SCHEME = "melox"
        private const val SONG_HOST = "song"
        private const val QUALITY_QUERY = "quality"
        private const val TITLE_QUERY = "title"
        private const val ARTIST_QUERY = "artist"
        private const val DURATION_QUERY = "durationMs"
        private const val TAG = "MeloXNeteaseResolver"
        private const val MAX_RESOLVED_URIS = 96

        /** 「音源不可用」失败的冷却时长：重试期间不重复跑整条降级链。 */
        private const val FAILURE_COOLDOWN_MS = 15_000L

        /** Signed NetEase/third-party URLs: conservative 30 minutes. */
        private const val SIGNED_URL_TTL_MS = 30L * 60L * 1_000L
        private const val PREVIEW_URL_TTL_MS = 5L * 60L * 1_000L
        private const val WHOLE_CHAIN_BUDGET_MS = 20_000L
        private const val RATE_LIMIT_COOLDOWN_MS = 60_000L
        private const val TRANSPORT_COOLDOWN_MS = 15_000L

        fun uriForSong(
            songId: Long,
            quality: MusicQuality = MusicQualityRuntime.selected,
            title: String? = null,
            artist: String? = null,
            durationMs: Long? = null,
        ): Uri = Uri.Builder()
            .scheme(MELOX_SCHEME)
            .authority(SONG_HOST)
            .appendPath(songId.toString())
            .appendQueryParameter(QUALITY_QUERY, quality.apiLevel)
            .apply {
                title?.takeIf(String::isNotBlank)?.let { appendQueryParameter(TITLE_QUERY, it) }
                artist?.takeIf(String::isNotBlank)?.let { appendQueryParameter(ARTIST_QUERY, it) }
                durationMs?.takeIf { it > 0L }?.let { appendQueryParameter(DURATION_QUERY, it.toString()) }
            }
            .build()
    }
}

private fun Long?.orZero(): Long = this ?: 0L

/**
 * 该异常是否表示「音源本身不可用」（网易云无版权/会员/地区限制，或降级链也没拿到链接），
 * 而不是网络抖动。只有这类失败才值得记入冷却表。
 */
private fun Throwable.blocksPlaybackSource(): Boolean {
    var cursor: Throwable? = this
    var depth = 0
    while (cursor != null && depth++ < 8) {
        if (cursor is NeteasePlaybackUnavailableException || cursor is MeloXPlaybackUnavailableException) return true
        cursor = cursor.cause
    }
    return false
}

private fun AudioQualityTier.toMusicQuality(requested: MusicQuality): MusicQuality = when (this) {
    AudioQualityTier.Standard -> MusicQuality.Standard
    AudioQualityTier.High -> MusicQuality.High
    AudioQualityTier.Lossless -> MusicQuality.Lossless
    AudioQualityTier.HiResolution -> MusicQuality.HiResolution
    AudioQualityTier.Immersive -> requested.takeIf {
        it == MusicQuality.HighDefinitionSurround || it == MusicQuality.ImmersiveSurround
    } ?: MusicQuality.ImmersiveSurround
    AudioQualityTier.Master -> MusicQuality.UltraClearMaster
}
