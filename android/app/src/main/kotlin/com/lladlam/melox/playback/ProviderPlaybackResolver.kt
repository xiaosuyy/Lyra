package com.lladlam.melox.playback


import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import com.lladlam.melox.core.audio.MeloXPlaybackUnavailableException
import com.lladlam.melox.core.audio.MusicQualityRuntime
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.cleanTrackId
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.PlaybackResolution
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import com.lladlam.melox.core.music.model.SourceId
import com.lladlam.melox.core.network.SsrfGuard
import com.lladlam.melox.core.plugin.PluginMusicProvider
import com.lladlam.melox.core.music.provider.MusicProviderRegistry
import com.lladlam.melox.core.music.provider.PlaybackCapability
import java.io.IOException
import java.util.LinkedHashMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.util.concurrent.TimeUnit

/** Hard bound for a single provider resolution attempt. */
private const val PROVIDER_RESOLVE_TIMEOUT_MS = 20_000L

/**
 * Spotify resolution downloads the whole track before returning a file URI,
 * so it gets a download-sized budget instead of the resolve budget; a 20s
 * cap made slow-network Spotify tracks always skip.
 */
private const val SPOTIFY_DOWNLOAD_TIMEOUT_MS = 120_000L
private const val SPOTIFY_TOKEN_REFRESH_TIMEOUT_MS = 10_000L

/** Whole-chain budget: native slice + fallback share this deadline. */
private const val WHOLE_CHAIN_BUDGET_MS = 20_000L

/** Minimum fallback slice reserved inside the whole-chain deadline. */
private const val FALLBACK_RESERVE_MS = 5_000L

/**
 * Facts about a resolved playback URL that the engine/UI must not guess.
 *
 * Attached as [DataSpec.customData] for built-in provider tracks and mirrored
 * into [PlaybackResolutionNotice] for every resolution (including plugin
 * tracks, whose customData slot already carries the plugin media policy).
 *
 * - [isPreview]: only a trial clip will play. Never present as full track;
 *   the resolver already tried the full-audio fallback before returning it.
 * - [actualQuality]: null = unknown/unproven. Never echoes the requested
 *   tier; UI should show "未知" instead of a tier badge.
 * - [expiresAtEpochMs]: conservative URL expiry; after it the resolver
 *   re-resolves instead of handing out the dead signed URL.
 * - [matchVerified]: false for an unverified title/artist match (e.g.
 *   CHKSZ cross-source without duration proof); [message] labels it so the
 *   UI never presents it as the verified original recording.
 * - [requiresPublicOnlyClient]: third-party/LX/plugin URL. The engine must
 *   fetch it through `MeloXHttpClient.publicOnlyMedia` (public-address DNS
 *   guard + cross-host credential stripping), not the LAN-capable client.
 */
data class ResolvedPlaybackInfo(
    val trackKey: String,
    val sourceLabel: String,
    val isPreview: Boolean = false,
    val previewDurationMs: Long? = null,
    val actualQuality: AudioQualityTier? = null,
    val expiresAtEpochMs: Long? = null,
    val requiresPublicOnlyClient: Boolean = false,
    val message: String? = null,
    val matchVerified: Boolean = true,
    /** Equivalent backup CDN URLs; engine fails over on open/read errors. */
    val backupUrls: List<String> = emptyList(),
    /** CUE window inside the resolved URL, when this is a split track. */
    val clipStartMs: Long? = null,
    val clipEndMs: Long? = null,
    /**
     * Served below the requested tier (rights-limited degradation that no
     * fallback could beat). Preview/degraded bytes must bypass the shared
     * byte cache; [message] labels the degradation for the user.
     */
    val isDegraded: Boolean = false,
    /** Monotonic notice sequence: replaying a track re-notifies. */
    val noticeSeq: Long = 0L,
) {
    /** Actual tier unproven: UI must show 未知, never the requested tier. */
    val qualityUnknown: Boolean get() = actualQuality == null && !isPreview

    /** Bytes that must not enter / be served from the full-track cache. */
    val bypassCache: Boolean get() = isPreview || isDegraded
}

/**
 * Latest resolver notice (preview / degraded / unverified match / unknown
 * quality) for UI. [state] is the observable form the player UI can collect
 * (badge/banner); [latest] is the synchronous snapshot the service reads on
 * actual play start to toast preview/degraded/unverified — never silent.
 */
object PlaybackResolutionNotice {
    private val mutableState =
        kotlinx.coroutines.flow.MutableStateFlow<ResolvedPlaybackInfo?>(null)

    val state: kotlinx.coroutines.flow.StateFlow<ResolvedPlaybackInfo?> = mutableState

    val latest: ResolvedPlaybackInfo? get() = mutableState.value

    /**
     * Per-track notices: prefetching the next track must not overwrite
     * the currently playing track's preview/degraded notice, and replay
     * must re-notify (sequence bump defeats StateFlow conflation).
     */
    private val byTrackKey = object : LinkedHashMap<String, ResolvedPlaybackInfo>(32, .75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, ResolvedPlaybackInfo>?,
        ): Boolean = size > 32
    }
    private val seq = java.util.concurrent.atomic.AtomicLong(0L)

    fun record(info: ResolvedPlaybackInfo, current: Boolean = true) {
        val stamped = info.copy(noticeSeq = seq.incrementAndGet())
        synchronized(byTrackKey) { byTrackKey[stamped.trackKey] = stamped }
        if (current) mutableState.value = stamped
    }

    fun forTrack(trackKey: String): ResolvedPlaybackInfo? =
        synchronized(byTrackKey) { byTrackKey[trackKey] }

    fun clear(trackKey: String? = null) {
        if (trackKey == null) {
            synchronized(byTrackKey) { byTrackKey.clear() }
            mutableState.value = null
        } else {
            synchronized(byTrackKey) { byTrackKey.remove(trackKey) }
            if (latest?.trackKey == trackKey) mutableState.value = null
        }
    }
}

/**
 * Adds provider-aware `melox://track/...` URIs while delegating every legacy
 * `melox://song/<Long>` URI to the untouched NetEase resolver.
 */
@OptIn(UnstableApi::class)
class ProviderPlaybackResolver(
    private val neteaseResolver: NeteasePlaybackResolver,
    private val providers: MusicProviderRegistry,
    private val localSourceProvider: (MusicResourceId) -> Uri? = { null },
    private val authKeyProvider: (MusicSource) -> String = { "" },
    private val providerPlaybackEnabled: (MusicSource) -> Boolean = { true },
    private val fallbackEnabled: () -> Boolean = { true },
    private val crossProviderFallback: CrossProviderPlaybackFallbackResolver? = null,
    private val thirdPartyResolver: ThirdPartyPlaybackResolver? = null,
    private val secondaryResolver: PlaybackSecondaryResolver? = null,
    /**
     * Auth/login failure hook: return true when a playback-account slot was
     * in effect and has been bypassed (wire to
     * `PlaybackAccountStore.markPlaybackSlotAuthFailure(context, source)`),
     * and the resolver retries this track once with the main account.
     */
    private val onAuthFailure: (MusicSource) -> Boolean = { false },
    /**
     * Session-expired surface hook (wire to
     * `SessionExpiry.markExpired(context, source)`) so account UI shows
     * 登录已过期 instead of a generic playback failure.
     */
    private val onSessionExpired: (MusicSource) -> Unit = {},
    /**
     * Spotify token refresh before play (wire to
     * `SpotifyOAuth(context, clientId, http).refresh(SpotifySessionStore.read(context))`
     * guarded by `session.needsRefresh()`); the resolver has no Context or
     * client id of its own. Best-effort: failures fall through to resolve.
     */
    private val spotifySessionRefresher: (suspend () -> Unit)? = null,
) : ResolvingDataSource.Resolver {
    private data class ResolveKey(
        val requestUri: String,
        val authKey: String,
        val quality: AudioQualityTier,
        val fallbackIdentity: String,
    )
    private data class ResolvedRequest(
        val uri: Uri,
        val headers: Map<String, String>,
        val expiresAtEpochMs: Long? = null,
        val isPreview: Boolean = false,
        val previewDurationMs: Long? = null,
        val actualQuality: AudioQualityTier? = null,
        val requiresPublicOnlyClient: Boolean = false,
        val sourceLabel: String = "",
        val matchVerified: Boolean = true,
        /** Preview / unverified-match label for the notice; null when clean. */
        val noticeMessage: String? = null,
        val backupUrls: List<String> = emptyList(),
        val clipStartMs: Long? = null,
        val clipEndMs: Long? = null,
        val isDegraded: Boolean = false,
    )

    private val cacheLock = Any()
    private val resolvedUris = object : LinkedHashMap<ResolveKey, ResolvedRequest>(MAX_RESOLVED_URIS, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ResolveKey, ResolvedRequest>?): Boolean =
            size > MAX_RESOLVED_URIS
    }
    private val inFlight = ConcurrentHashMap<ResolveKey, CompletableFuture<ResolvedRequest>>()

    /**
     * Failure cooldown (429 / transport), epoch ms, scoped to
     * source+account identity: one account's 429 must not ban the
     * provider for a different account, and there is no global ban.
     */
    private val providerCooldownUntilMs = ConcurrentHashMap<String, Long>()

    private fun cooldownKey(source: MusicSource): String =
        "${source.storageValue}|${authKeyProvider(source)}"

    private val fallbackChain = PlaybackFallbackChain(crossProviderFallback, thirdPartyResolver, secondaryResolver)

    /**
     * Drop cached resolutions for one track so the next prepare re-resolves.
     * Engine hook: on HTTP 403/410 from the media CDN, call this (or
     * [invalidateAll]) and re-prepare instead of retrying the dead URL.
     * [trackKey] accepts the `melox://track/<source>/<id>` URI string or
     * `<sourceStorageValue>:<resourceId>`.
     */
    fun invalidate(trackKey: String) {
        val uri = runCatching { Uri.parse(trackKey) }.getOrNull()
        val source = uri?.let(::parseSource)
        val resourceId = uri?.pathSegments?.getOrNull(1)?.let(Uri::decode)
        if (source != null && !resourceId.isNullOrBlank()) {
            invalidate(source, resourceId)
            return
        }
        synchronized(cacheLock) {
            resolvedUris.keys.removeAll { it.requestUri == trackKey }
        }
        PlaybackResolutionNotice.clear(trackKey)
    }

    fun invalidate(source: MusicSource, resourceId: String) {
        val prefix = "melox://track/${source.storageValue}/"
        synchronized(cacheLock) {
            resolvedUris.keys.removeAll { key ->
                key.requestUri.startsWith(prefix) &&
                    Uri.parse(key.requestUri).pathSegments.getOrNull(1)?.let(Uri::decode) == resourceId
            }
        }
        PlaybackResolutionNotice.clear("${source.storageValue}:$resourceId")
    }

    /** Drop every cached resolution (account switch, 403 storm, settings change). */
    fun invalidateAll() {
        synchronized(cacheLock) { resolvedUris.clear() }
        PlaybackResolutionNotice.clear()
    }

    override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
        val uri = dataSpec.uri
        if (uri.scheme != MeloXScheme) return dataSpec
        if (uri.host == LegacySongHost) return neteaseResolver.resolveDataSpec(dataSpec)
        if (uri.host != ProviderTrackHost) return dataSpec
        // 旧版 WebDAV 同步把 Lyra 的 "tencent" 渠道原样写进了队列/最近播放，
        // 解析时按渠道别名修回 QQ 音乐，旧队列无需用户手动重排。
        val repaired = repairLyraChannelAlias(uri)
        if (repaired != uri) return resolveDataSpec(dataSpec.buildUpon().setUri(repaired).build())
        val dynamicSource = uri.pathSegments.firstOrNull()?.let(SourceId::parse)?.takeIf { it.builtIn == null }
        if (dynamicSource != null) return resolveDynamicRequest(dataSpec, dynamicSource)
        val resolved = resolveProviderRequest(uri)
        val source = parseSource(uri)
        val resourceId = uri.pathSegments.getOrNull(1)?.let(Uri::decode).orEmpty()
        val info = ResolvedPlaybackInfo(
            trackKey = "${source?.storageValue}:$resourceId",
            sourceLabel = resolved.sourceLabel.ifBlank { source?.storageValue.orEmpty() },
            isPreview = resolved.isPreview,
            previewDurationMs = resolved.previewDurationMs,
            actualQuality = resolved.actualQuality,
            expiresAtEpochMs = resolved.expiresAtEpochMs,
            requiresPublicOnlyClient = resolved.requiresPublicOnlyClient,
            message = resolved.noticeMessage
                ?: if (resolved.isPreview) PREVIEW_MESSAGE else null,
            matchVerified = resolved.matchVerified,
            backupUrls = resolved.backupUrls,
            clipStartMs = resolved.clipStartMs,
            clipEndMs = resolved.clipEndMs,
            isDegraded = resolved.isDegraded,
        )
        PlaybackResolutionNotice.record(info)
        return dataSpec.buildUpon()
            .setUri(resolved.uri)
            .setHttpRequestHeaders(dataSpec.httpRequestHeaders + resolved.headers)
            .setCustomData(info)
            // No setKey: the canonical v3 cache key
            // (MeloXMediaCache.buildKey, account+URI-quality+actual-source
            // from [info]) is built and pinned by the playback service's
            // routing layer. The old resolver-local "provider:v3" hash
            // never reached CacheDataSource (its key factory sees the
            // pre-resolution spec) and routing superseded any non-v3|u=
            // key, so it was not the cache identity it looked like;
            // account/tier/preview separation is the service key's job,
            // with preview/degraded bypass via [info].
            .build()
    }

    private fun resolveDynamicRequest(dataSpec: DataSpec, source: SourceId, expected: PluginMusicProvider? = null): DataSpec {
        val uri = dataSpec.uri
        val value = uri.pathSegments.getOrNull(1)?.takeIf { it.isNotBlank() }
            ?: throw IOException("Invalid plugin resource ID")
        // A downloaded plugin track has to play from the local file, exactly
        // like the built-in sources do. The local copy wins and the plugin is
        // only asked when there is no local file (otherwise the download is
        // useless and offline playback of a plugin track fails).
        if (expected == null) {
            localSourceProvider(MusicResourceId(source, value))?.let { local ->
                // Local file: routing bypasses the byte cache; no setKey.
                return dataSpec.buildUpon().setUri(local).build()
            }
        }
        if (providers[source] == null) providers.awaitPluginRestore()
        val generation = providers.generation
        val provider = providers[source] as? PluginMusicProvider
            ?: throw IOException("Music source ${source.value} is missing or disabled")
        if (expected != null && provider !== expected) throw IOException("Plugin account or package changed before retry")
        if (!provider.supports(com.lladlam.melox.core.music.provider.MusicCapability.Playback))
            throw IOException("Plugin does not support playback")
        val restored = uri.getQueryParameter("standardTrack")?.let { raw ->
            runCatching {
                com.lladlam.melox.core.plugin.PluginJson.check(raw)
                com.lladlam.melox.core.music.model.MeloXTrackJson.decode(org.json.JSONObject(raw))
            }.getOrNull()?.takeIf { it.id == MusicResourceId(source, value) }
        }
        val track = restored ?: MusicTrack(MusicResourceId(source, value), uri.getQueryParameter(TrackTitleQuery).orEmpty(),
            uri.getQueryParameter(TrackArtistsQuery).orEmpty().split('\u001f').filter { it.isNotBlank() }
                .map { com.lladlam.melox.core.music.model.MusicArtistRef(name = it) },
            durationMs = uri.getQueryParameter(TrackDurationQuery)?.toLongOrNull())
        val resolution = runBlocking(Dispatchers.IO) {
            kotlinx.coroutines.withTimeout(PROVIDER_RESOLVE_TIMEOUT_MS) {
                provider.resolvePlayback(track, currentQuality(uri))
            }
        }
        if (providers.generation != generation || providers[source] !== provider) throw IOException("Plugin changed during resolution")
        val isPreview = resolution is PlaybackResolution.Preview
        val (url, rawHeaders) = when (resolution) {
            is PlaybackResolution.Playable -> resolution.url to resolution.requestHeaders
            is PlaybackResolution.Preview -> resolution.url to emptyMap()
            else -> throw IOException("Plugin audio unavailable: ${resolution.javaClass.simpleName}")
        }
        if ((url.startsWith("http://") || url.startsWith("https://")) &&
            !SsrfGuard.isAllowedLiteralUrl(url, SsrfGuard.Policy.PublicOnly)
        ) throw IOException("Plugin audio URL blocked by public-only policy")
        // Plugin headers may not inject Range/framing headers; credential
        // headers do not travel over cleartext. Plugin media is untrusted:
        // it must be fetched through the public-only client (PluginMediaDataSource
        // policy + requiresPublicOnlyClient notice below).
        val headers = PluginResolverSource.sanitizePluginHeaders(url, rawHeaders)
        val nowMs = System.currentTimeMillis()
        val expiresAt = minOf(
            (resolution as? PlaybackResolution.Playable)?.expiresAtEpochMs ?: Long.MAX_VALUE,
            nowMs + PluginResolverSource.PLUGIN_URL_TTL_MS,
        )
        // Self-reported plugin quality is unproven; show unknown, not a tier.
        ProviderPlaybackQualityRuntime.clear(MusicResourceId(source, value))
        PlaybackResolutionNotice.record(
            ResolvedPlaybackInfo(
                trackKey = "${source.value}:$value",
                sourceLabel = source.value,
                isPreview = isPreview,
                previewDurationMs = (resolution as? PlaybackResolution.Preview)?.durationMs,
                actualQuality = null,
                expiresAtEpochMs = expiresAt,
                requiresPublicOnlyClient = true,
                message = if (isPreview) PREVIEW_MESSAGE else null,
            ),
        )
        return dataSpec.buildUpon().setUri(url).setHttpRequestHeaders(headers)
            .setCustomData(PluginMediaRequest(provider, providers, generation, (resolution as? PlaybackResolution.Playable)?.credentialReference == "active",
                reResolve = { resolveDynamicRequest(dataSpec, source, provider) }))
            // No setKey: dynamic-plugin items bypass the byte cache in
            // routing, so the old "plugin:v2" hash was never a cache key.
            .build()
    }

    override fun resolveReportedUri(uri: Uri): Uri {
        if (uri.scheme != MeloXScheme) return uri
        if (uri.host == LegacySongHost) return neteaseResolver.resolveReportedUri(uri)
        if (uri.host != ProviderTrackHost) return uri
        val target = repairLyraChannelAlias(uri)
        val source = parseSource(target) ?: return target
        val resourceValue = target.pathSegments.getOrNull(1)?.let(Uri::decode)?.takeIf(String::isNotBlank)
        if (resourceValue != null) {
            localSourceProvider(MusicResourceId(source, resourceValue))?.let { return it }
        }
        val quality = currentQuality(target)
        return cached(ResolveKey(target.toString(), authKeyProvider(source), quality, fallbackIdentity()))?.uri ?: target
    }

    /** Lyra 渠道别名（tencent -> qq_music）在播放时兜底修复旧队列 URI。 */
    private fun repairLyraChannelAlias(uri: Uri): Uri {
        val channel = uri.pathSegments.firstOrNull() ?: return uri
        if (!channel.equals("tencent", ignoreCase = true)) return uri
        val rebuilt = uri.buildUpon()
            .path("/qq_music/" + uri.pathSegments.drop(1).joinToString("/"))
            .build()
        return rebuilt
    }

    internal fun prefetch(uri: Uri) {
        if (uri.pathSegments.firstOrNull()?.let(SourceId::parse)?.builtIn == null) return
        // Prefetch respects cooldown and never overwrites the current
        // track's notice; only an actual play penetrates cooldown.
        if (isProviderTrackUri(uri)) resolveProviderRequest(uri, manualPlay = false)
    }

    private fun resolveProviderRequest(
        uri: Uri,
        manualPlay: Boolean = true,
    ): ResolvedRequest {
        val source = parseSource(uri)
            ?: throw IOException("Invalid MeloX provider source: $uri")
        val resourceValue = uri.pathSegments.getOrNull(1)
            ?.let(Uri::decode)
            ?.cleanTrackId()
            ?: throw MeloXPlaybackUnavailableException("歌曲音源标识无效")
        val id = MusicResourceId(source, resourceValue)
        // 本地绑定/已下载文件拥有最高优先级，绕过在线 URL 缓存，绑定与解绑均即时生效。
        // Local actual quality is unknown here (no file metadata in the URI);
        // never leave a previous stream's tier badge on a local file.
        localSourceProvider(id)?.let { local ->
            ProviderPlaybackQualityRuntime.clear(id)
            return ResolvedRequest(local, emptyMap(), sourceLabel = "local")
        }
        if (!providerPlaybackEnabled(source)) {
            throw IOException("${source.displayName} 播放接口已由远程兼容性配置临时关闭")
        }
        val quality = currentQuality(uri)
        var key = ResolveKey(uri.toString(), authKeyProvider(source), quality, fallbackIdentity())
        cached(key)?.let { return it }
        // Whole-chain deadline includes the native slice: native +
        // fallback share one budget instead of stacking (20s native +
        // 15s fallback; Spotify download + 15s fallback).
        val chainStartedAtMs = System.currentTimeMillis()
        val chainDeadlineMs = chainStartedAtMs + if (source == MusicSource.Spotify) {
            SPOTIFY_DOWNLOAD_TIMEOUT_MS + FALLBACK_RESERVE_MS
        } else {
            WHOLE_CHAIN_BUDGET_MS
        }
        // Failure cooldown: after 429/transport, background prefetch
        // fails fast instead of storming the provider once per queued
        // track. A manual play penetrates: the user explicitly asked.
        if (!manualPlay) {
            providerCooldownUntilMs[cooldownKey(source)]?.let { until ->
                if (System.currentTimeMillis() < until) {
                    throw PlaybackHoldException(
                        PlaybackFailureReason.RateLimited,
                        "${source.displayName} 请求过于频繁或网络不可用，请稍后重试",
                    )
                }
                providerCooldownUntilMs.remove(cooldownKey(source), until)
            }
        }
        val resolveTimeoutMs = if (source == MusicSource.Spotify) {
            SPOTIFY_DOWNLOAD_TIMEOUT_MS
        } else {
            // Native slice leaves the fallback reserve inside the chain.
            minOf(
                PROVIDER_RESOLVE_TIMEOUT_MS,
                (chainDeadlineMs - FALLBACK_RESERVE_MS - chainStartedAtMs)
                    .coerceAtLeast(1_000L),
            )
        }
        val pending = CompletableFuture<ResolvedRequest>()
        val inFlightKey = key
        val existing = inFlight.putIfAbsent(key, pending)
        if (existing != null) return runCatching {
            // A provider that never completes must not block the resolver
            // thread forever; the waiting caller gets a bounded failure.
            existing.get(resolveTimeoutMs + 5_000L, TimeUnit.MILLISECONDS)
        }.getOrElse { error ->
            // Waiter timeout/failure must not remove the leader: the
            // leader still owns the entry and removes it itself.
            throw IOException("Unable to resolve provider playback source", error.cause ?: error)
        }

        return try {
            val track = MusicTrack(
                id = id,
                title = uri.getQueryParameter(TrackTitleQuery).orEmpty(),
                artists = uri.getQueryParameter(TrackArtistsQuery).orEmpty().split('\u001f')
                    .filter(String::isNotBlank)
                    .map { com.lladlam.melox.core.music.model.MusicArtistRef(name = it) },
                durationMs = uri.getQueryParameter(TrackDurationQuery)?.toLongOrNull(),
                providerMetadata = providerMetadata(uri, id),
                bestBitrate = uri.getQueryParameter(TrackBestBitrateQuery)
                    ?.toIntOrNull()?.takeIf { it > 0 },
            )
            Log.d(TAG, "resolve detail source=${source.storageValue} id=${resourceValue.take(8)} title=${track.title.take(40)} " +
                "artists=${track.artistText.take(60)} durationMs=${track.durationMs} metadata=${track.providerMetadata.javaClass.simpleName}")
            Log.i(TAG, "Resolve start source=${source.storageValue} quality=${quality.name} fallback=${fallbackEnabled()}")
            val provider = providers.require(source)
            val playback = provider as? PlaybackCapability
                ?: throw IOException("${provider.displayName} 当前没有实现播放能力")

            // Spotify: refresh an expiring token before play (best-effort),
            // with its own short budget separate from the download budget.
            if (source == MusicSource.Spotify && spotifySessionRefresher != null) {
                runCatching {
                    runBlocking(Dispatchers.IO) {
                        kotlinx.coroutines.withTimeout(SPOTIFY_TOKEN_REFRESH_TIMEOUT_MS) {
                            spotifySessionRefresher?.invoke()
                        }
                    }
                }.onFailure { Log.w(TAG, "Spotify token refresh failed: ${it.javaClass.simpleName}") }
            }

            /**
             * Resolve once, with exactly one main-account retry when the
             * playback-account slot fails auth/login. No per-tier or
             * transport retries here: 429/offline/timeout go to cooldown.
             */
            fun resolveWithAccountRetry(): PlaybackResolution {
                var retriedWithMain = false
                var slotResult: PlaybackResolution? = null
                fun isDegradedPlayable(resolution: PlaybackResolution): Boolean {
                    val playable = resolution as? PlaybackResolution.Playable
                        ?: return false
                    if (!playable.url.startsWith("http://") &&
                        !playable.url.startsWith("https://")
                    ) {
                        return false
                    }
                    return PlaybackQualityHonesty.isDegraded(
                        source, quality,
                        PlaybackQualityHonesty.honestActualQuality(
                            source, playable.actualQuality, playable.bitrate,
                            playable.format, track.bestBitrate,
                        ),
                    )
                }
                fun betterOf(
                    slot: PlaybackResolution,
                    main: PlaybackResolution,
                ): PlaybackResolution {
                    fun rank(resolution: PlaybackResolution): Int = when (resolution) {
                        is PlaybackResolution.Playable ->
                            100 + (PlaybackQualityHonesty.honestActualQuality(
                                source, resolution.actualQuality, resolution.bitrate,
                                resolution.format, track.bestBitrate,
                            )?.ordinal ?: -1)
                        is PlaybackResolution.Preview -> 10
                        else -> 0
                    }
                    return if (rank(slot) > rank(main)) slot else main
                }
                while (true) {
                    // Native attempts share the native slice of the
                    // whole-chain deadline; the account retry does not
                    // get a fresh timeout.
                    val attemptTimeoutMs = minOf(
                        resolveTimeoutMs,
                        chainDeadlineMs - FALLBACK_RESERVE_MS -
                            System.currentTimeMillis(),
                    )
                    if (attemptTimeoutMs <= 0L) {
                        slotResult?.let { return it }
                        throw PlaybackHoldException(
                            PlaybackFailureReason.Timeout,
                            playbackFailureMessage(
                                PlaybackFailureReason.Timeout, provider.displayName,
                            ),
                        )
                    }
                    val resolution = try {
                        runBlocking(Dispatchers.IO) {
                            kotlinx.coroutines.withTimeout(attemptTimeoutMs) {
                                builtInPlaybackResult(fallbackEnabled()) {
                                    playback.resolvePlayback(track, quality)
                                }
                            }
                        }
                    } catch (error: Throwable) {
                        if (!retriedWithMain && looksLikeAuthFailure(error) &&
                            runCatching { onAuthFailure(source) }.getOrDefault(false)
                        ) {
                            retriedWithMain = true
                            key = ResolveKey(uri.toString(), authKeyProvider(source), quality, fallbackIdentity())
                            Log.i(TAG, "Playback slot auth failed for ${source.storageValue}; retrying with main account")
                            continue
                        }
                        if (looksLikeAuthFailure(error)) {
                            // Only reached when no slot bypass was possible
                            // or the main account itself failed: marking
                            // the main session expired is then correct.
                            runCatching { onSessionExpired(source) }
                        }
                        recordProviderCooldown(source, error)
                        slotResult?.let { return it }
                        throw error
                    }
                    if (resolution == PlaybackResolution.LoginRequired && !retriedWithMain &&
                        runCatching { onAuthFailure(source) }.getOrDefault(false)
                    ) {
                        retriedWithMain = true
                        key = ResolveKey(uri.toString(), authKeyProvider(source), quality, fallbackIdentity())
                        Log.i(TAG, "Playback slot login required for ${source.storageValue}; retrying with main account")
                        continue
                    }
                    if (resolution == PlaybackResolution.LoginRequired) {
                        runCatching { onSessionExpired(source) }
                        slotResult?.let { return it }
                        return resolution
                    }
                    // Account-slot fallback also on preview/degraded: a
                    // non-VIP playback slot must not shadow a VIP main
                    // account. One main retry; keep whichever is better.
                    if (!retriedWithMain &&
                        (resolution is PlaybackResolution.Preview ||
                            isDegradedPlayable(resolution)) &&
                        runCatching { onAuthFailure(source) }.getOrDefault(false)
                    ) {
                        slotResult = resolution
                        retriedWithMain = true
                        key = ResolveKey(uri.toString(), authKeyProvider(source), quality, fallbackIdentity())
                        Log.i(TAG, "Playback slot preview/degraded for ${source.storageValue}; retrying with main account")
                        continue
                    }
                    slotResult?.let { return betterOf(it, resolution) }
                    return resolution
                }
            }
            /** Account key at record time (main account after a slot bypass). */
            fun accountKey(): String? = authKeyProvider(source).takeIf(String::isNotBlank)

            /**
             * Playback order: current provider → strict full-audio match from
             * another built-in source → user-configured third-party resolvers.
             *
             * The cross-provider stage only runs when the user enabled
             * "fetch unavailable resources from other platforms"; the final
             * stage only runs when a third-party source is configured and its
             * consent switch is on.
             *
             * Returns the converted request (possibly a flagged preview or
             * unverified match — callers decide), the chain's last error and
             * its structured reason (Offline/RateLimited/ModeOff/…), so a
             * connectivity failure is never collapsed into skip-the-track.
             */
            fun fallbackOrNull(
                membershipFailure: Boolean,
            ): Triple<ResolvedRequest?, Throwable?, PlaybackFailureReason?> {
                val outcome = runCatching {
                    fallbackChain.resolveOutcome(
                        track, quality, membershipFailure,
                        deadlineMs = chainDeadlineMs,
                        manualPlay = manualPlay,
                    )
                }.onFailure { Log.w(TAG, "Playback fallback failed", it) }
                    .getOrDefault(PlaybackFallbackOutcome(null, null))
                val fallback = outcome.resolution
                    ?: return Triple(null, outcome.error, outcome.reason)
                val nowMs = System.currentTimeMillis()
                // Expired fallback URL discarded, never revived +30min.
                val reportedExpiry = fallback.expiresAtEpochMs
                if (reportedExpiry != null && reportedExpiry <= nowMs) {
                    Log.w(TAG, "Fallback URL already expired; discarding")
                    return Triple(null, outcome.error, PlaybackFailureReason.Unavailable)
                }
                val isThirdParty = fallback.thirdParty != null
                val url = if (isThirdParty) {
                    fallback.url
                } else {
                    upgradeToHttps(fallback.crossProvider?.source ?: source, fallback.url)
                }
                if (isThirdParty &&
                    !SsrfGuard.isAllowedLiteralUrl(url, SsrfGuard.Policy.PublicOnly)
                ) {
                    Log.w(TAG, "Third-party fallback URL blocked by public-only policy")
                    return Triple(null, outcome.error, outcome.reason)
                }
                // Cross-provider actual comes from a built-in provider and is
                // capped by that source's honesty rules. Third-party/LX/plugin
                // actualQuality reaching here is already probe/bitrate-proven
                // (the race nulls self-reported tiers); keep it, or a proven
                // LX lossless stream could never beat a degraded native tier
                // and the badge/record would claim unknown for a measured tier.
                val actual = fallback.crossProvider?.let { cross ->
                    PlaybackQualityHonesty.honestActualQuality(
                        cross.source, cross.reportedActualQuality,
                        cross.bitrate, cross.format, cross.sourceBitrate,
                    )
                } ?: fallback.actualQuality
                if (actual != null) {
                    ProviderPlaybackQualityRuntime.recordActual(id, quality, actual)
                } else {
                    ProviderPlaybackQualityRuntime.clear(id)
                }
                val headers = normalizeHeaders(
                    source = fallback.crossProvider?.source ?: source,
                    url = url,
                    // Untrusted resolver headers go through the same final
                    // whitelist as plugin/LX media (Referer/Cookie/UA/Origin/
                    // Accept + non-credential X-*): Authorization and
                    // credential X-* from a third-party result must not reach
                    // the player just because this path normalized loosely.
                    headers = if (isThirdParty) {
                        PluginResolverSource.sanitizePluginHeaders(url, fallback.requestHeaders)
                    } else {
                        fallback.requestHeaders
                    },
                    untrusted = isThirdParty,
                )
                // A preview clip gets the short preview TTL, never the
                // full-track one, and is recorded as preview so download
                // reuse (requireFull) can never take it as the full track.
                val ttlCapMs = if (fallback.isPreview) PREVIEW_URL_TTL_MS else THIRD_PARTY_URL_TTL_MS
                val expiresAt = fallback.expiresAtEpochMs
                    ?.let { minOf(it, nowMs + ttlCapMs) }
                    ?: (nowMs + ttlCapMs)
                LastPlayableSourceStore.record(
                    id = id,
                    url = url,
                    headers = headers,
                    expiresAtMs = expiresAt,
                    isPreview = fallback.isPreview,
                    requestedQuality = quality,
                    actualQuality = actual,
                    accountKey = accountKey(),
                )
                if (fallback.isPreview || !fallback.matchVerified) {
                    Log.i(
                        TAG,
                        "Fallback last-resort preview=${fallback.isPreview} " +
                            "verified=${fallback.matchVerified} source=${source.storageValue}",
                    )
                }
                return Triple(
                    ResolvedRequest(
                        uri = Uri.parse(url),
                        headers = headers,
                        expiresAtEpochMs = expiresAt,
                        isPreview = fallback.isPreview,
                        previewDurationMs = fallback.previewDurationMs,
                        actualQuality = actual,
                        requiresPublicOnlyClient = isThirdParty,
                        sourceLabel = fallback.thirdParty?.sourceLabel
                            ?: fallback.crossProvider?.source?.storageValue
                            ?: "fallback",
                        matchVerified = fallback.matchVerified,
                        isDegraded = PlaybackQualityHonesty.isDegraded(
                            fallback.crossProvider?.source, quality, actual,
                        ),
                        noticeMessage = when {
                            fallback.isPreview && !fallback.matchVerified ->
                                "$PREVIEW_MESSAGE；$UNVERIFIED_MESSAGE"
                            fallback.isPreview -> PREVIEW_MESSAGE
                            !fallback.matchVerified -> UNVERIFIED_MESSAGE
                            PlaybackQualityHonesty.isDegraded(
                                fallback.crossProvider?.source, quality, actual,
                            ) -> DEGRADED_MESSAGE
                            else -> null
                        },
                    ),
                    outcome.error,
                    outcome.reason,
                )
            }

            fun fallbackOrThrow(
                message: String,
                membershipFailure: Boolean,
                nativeReason: PlaybackFailureReason? = null,
            ): ResolvedRequest {
                val (fallback, error, reason) = fallbackOrNull(membershipFailure)
                if (fallback != null) return fallback
                // Structured reason preserved to UI, distinct per kind:
                // membership/region/copyright/login/mode/consent/network/
                // offline/rate/timeout are never flattened. Hold-class
                // (login/offline/network/rate/timeout) does not skip;
                // skip-class carries its reason in PlaybackSkipException.
                val effective = reason ?: nativeReason
                    ?: if (isConnectivityError(error)) {
                        PlaybackFailureReason.Network
                    } else {
                        PlaybackFailureReason.Unavailable
                    }
                // Mode/consent gates mean fallback never ran: surface the
                // native reason (membership etc.), not the gate, when we
                // have one; the gate reason stays distinct otherwise.
                val surfaced = if (
                    (effective == PlaybackFailureReason.ModeOff ||
                        effective == PlaybackFailureReason.ConsentOff ||
                        effective == PlaybackFailureReason.MembershipOnlyRestricted) &&
                    nativeReason != null
                ) {
                    nativeReason
                } else {
                    effective
                }
                throw playbackFailureException(surfaced, provider.displayName, error)
                    .also { if (message.isNotBlank()) Log.i(TAG, "Fallback failed: $message reason=$surfaced") }
            }

            /** Cache + complete; previews are never cached as a full track. */
            fun finish(result: ResolvedRequest): ResolvedRequest {
                // Preview/degraded bytes never cached as the full tier:
                // opening membership must re-resolve, not replay 128k.
                if (!result.isPreview && !result.isDegraded) {
                    synchronized(cacheLock) { resolvedUris[key] = result }
                }
                pending.complete(result)
                return result
            }

            // Native transport failure mirrors
            // PlaybackFallbackChain.resolveNativeErrorOutcome: network-class
            // errors enter fallback (Smart semantics, membershipFailure =
            // false so MembershipOnly keeps its promise); a full fallback
            // wins, otherwise the original error is rethrown so offline
            // never skips through the queue. A preview-only fallback does
            // not mask a transient network/login state.
            val resolution = try {
                resolveWithAccountRetry()
            } catch (error: Throwable) {
                val reason = when {
                    error is kotlinx.coroutines.TimeoutCancellationException ->
                        PlaybackFailureReason.Timeout
                    looksLikeAuthFailure(error) ->
                        PlaybackFailureReason.LoginRequired
                    else -> classifyPlaybackFailure(error)
                }
                if (reason == PlaybackFailureReason.Network ||
                    reason == PlaybackFailureReason.Offline ||
                    reason == PlaybackFailureReason.RateLimited ||
                    reason == PlaybackFailureReason.Timeout ||
                    reason == PlaybackFailureReason.LoginRequired
                ) {
                    val (fallback, _, _) = fallbackOrNull(membershipFailure = false)
                    if (fallback != null && !fallback.isPreview) {
                        return finish(fallback)
                    }
                    // Structured hold: offline/network/rate/timeout
                    // distinct in UI and never skip the queue.
                    throw playbackFailureException(reason, provider.displayName, error)
                }
                throw error
            }

            // Native outcomes mirror PlaybackFallbackChain.resolveNativeOutcome
            // (kept local so native bitrate/format/expiry honesty rules stay
            // in this file): degraded/preview/login/membership/network-class
            // results enter fallback instead of counting as success or
            // failing outright.
            val result = when (resolution) {
                is PlaybackResolution.Playable -> {
                    val url = upgradeToHttps(source, resolution.url)
                    val actual = PlaybackQualityHonesty.honestActualQuality(
                        source, resolution.actualQuality, resolution.bitrate,
                        resolution.format, track.bestBitrate,
                    )
                    val headers = normalizeHeaders(source, url, resolution.requestHeaders, untrusted = false)
                    // Known-expired signed URL discarded, not revived.
                    val knownExpiry = listOfNotNull(
                        resolution.expiresAtEpochMs, urlExpiryEpochMs(url),
                    ).minOrNull()
                    if (knownExpiry != null &&
                        knownExpiry <= System.currentTimeMillis() &&
                        (url.startsWith("http://") || url.startsWith("https://"))
                    ) {
                        fallbackOrThrow(
                            "${provider.displayName} 音源链接已过期",
                            membershipFailure = false,
                            nativeReason = PlaybackFailureReason.Unavailable,
                        )
                    } else {
                    val expiresAt = conservativeExpiry(source, url, resolution.expiresAtEpochMs)
                    // Rights-limited degradation (e.g. Standard served while
                    // Lossless was requested) is not silent success: fallback
                    // gets a chance at a better tier, as a membership
                    // failure for the MembershipOnly gate. Local/downloaded
                    // files (file:/content:) are never swapped out.
                    // Known source caps are not degradation (no fallback
                    // round); unknown candidate never beats known tier.
                    val degraded = PlaybackQualityHonesty.isDegraded(
                        source, quality, actual,
                    ) && (url.startsWith("http://") || url.startsWith("https://"))
                    val better = if (degraded && actual != null) {
                        val (fallback, _, _) = fallbackOrNull(membershipFailure = true)
                        fallback?.takeIf { candidate ->
                            !candidate.isPreview && candidate.matchVerified &&
                                PlaybackQualityHonesty.candidateBeatsKnown(
                                    candidate.actualQuality, actual,
                                )
                        }
                    } else {
                        null
                    }
                    if (better != null) {
                        better
                    } else {
                        if (actual != null) {
                            ProviderPlaybackQualityRuntime.recordActual(id, quality, actual)
                        } else {
                            // Unknown actual: clear any stale tier instead of
                            // echoing the requested tier as if it were delivered.
                            ProviderPlaybackQualityRuntime.clear(id)
                        }
                        LastPlayableSourceStore.record(
                            id = id,
                            url = url,
                            headers = headers,
                            expiresAtMs = expiresAt,
                            requestedQuality = quality,
                            actualQuality = actual,
                            accountKey = accountKey(),
                        )
                        ResolvedRequest(
                            uri = Uri.parse(url),
                            headers = headers,
                            expiresAtEpochMs = expiresAt,
                            actualQuality = actual,
                            sourceLabel = source.storageValue,
                            // Backup CDNs (Bilibili backup_url): engine
                            // fails over mid-stream instead of skipping.
                            backupUrls = resolution.backupUrls
                                .map { upgradeToHttps(source, it) }
                                .filter { it != url }
                                .distinct(),
                            clipStartMs = resolution.clipStartMs,
                            clipEndMs = resolution.clipEndMs,
                            isDegraded = degraded,
                            noticeMessage = if (degraded) DEGRADED_MESSAGE else null,
                        )
                    }
                    }
                }
                is PlaybackResolution.Preview -> {
                    // Preview is NOT success: a full-audio fallback gets its
                    // chance first (this is also what stops Spotify's
                    // internal fallback / Qishui SEO preview / KugouLite VIP
                    // clips from silently playing 30s and stopping). Only
                    // when no full source exists do we return the clip,
                    // explicitly flagged as preview everywhere. A fallback
                    // preview does not replace the native preview.
                    val (fallback, _, _) = fallbackOrNull(membershipFailure = true)
                    if (fallback != null && !fallback.isPreview) {
                        fallback
                    } else {
                        val url = upgradeToHttps(source, resolution.url)
                        val expiresAt = System.currentTimeMillis() + PREVIEW_URL_TTL_MS
                        ProviderPlaybackQualityRuntime.clear(id)
                        LastPlayableSourceStore.record(
                            id = id,
                            url = url,
                            headers = emptyMap(),
                            expiresAtMs = expiresAt,
                            isPreview = true,
                            requestedQuality = quality,
                            actualQuality = null,
                            accountKey = accountKey(),
                        )
                        Log.i(TAG, "Preview only source=${source.storageValue} id=${resourceValue.take(8)}")
                        ResolvedRequest(
                            uri = Uri.parse(url),
                            headers = normalizeHeaders(source, url, emptyMap(), untrusted = false),
                            expiresAtEpochMs = expiresAt,
                            isPreview = true,
                            previewDurationMs = resolution.durationMs,
                            actualQuality = null,
                            sourceLabel = source.storageValue,
                            noticeMessage = PREVIEW_MESSAGE,
                        )
                    }
                }
                // ⚠ 以下「拿不到链接」的分支必须用 `MeloXPlaybackUnavailableException`
                //   而不是普通 `IOException`（2026-09-28 修「切到无音源的歌会弹回原曲」）：
                //   服务端的 `onPlayerError` 靠这个类型把它和「网络抖动」区分开，
                //   从而**向前跳过**而不是卡在错误态等一个永远不会来的重试。
                //   注意 `LoginRequired` **不**归这一类 —— 登录态是全局的，一旦缺失
                //   整队都播不了，逐个跳过只会把整个队列清空，应该保留现曲目等人处理。
                PlaybackResolution.LoginRequired -> {
                    // Login state is global, but a full fallback source can
                    // still play this track; only a preview-only/no fallback
                    // keeps the login error (no skip). MembershipOnly does
                    // not trigger: membershipFailure = false.
                    val (fallback, _, _) = fallbackOrNull(membershipFailure = false)
                    if (fallback != null && !fallback.isPreview) {
                        fallback
                    } else {
                        throw playbackFailureException(
                            PlaybackFailureReason.LoginRequired, provider.displayName,
                        )
                    }
                }
                PlaybackResolution.SubscriptionRequired -> fallbackOrThrow(
                    "${provider.displayName} 当前歌曲需要对应会员权益",
                    membershipFailure = true,
                    nativeReason = PlaybackFailureReason.Membership,
                )
                PlaybackResolution.RegionRestricted -> fallbackOrThrow(
                    "${provider.displayName} 当前地区不可播放",
                    membershipFailure = true,
                    nativeReason = PlaybackFailureReason.Region,
                )
                PlaybackResolution.CopyrightRestricted -> fallbackOrThrow(
                    "${provider.displayName} 当前版权不可播放",
                    membershipFailure = true,
                    nativeReason = PlaybackFailureReason.Copyright,
                )
                is PlaybackResolution.Unavailable -> fallbackOrThrow(
                    resolution.reason ?: "${provider.displayName} 暂时没有可播放音源",
                    membershipFailure = false,
                    nativeReason = PlaybackFailureReason.Unavailable,
                )
            }
            finish(result)
        } catch (error: Throwable) {
            pending.completeExceptionally(error)
            throw error
        } finally {
            inFlight.remove(inFlightKey, pending)
        }
    }

    /** 只把「连不上/超时/TLS」归类为网络错误；HTTP 状态码类失败仍算无音源。 */
    private fun isConnectivityError(error: Throwable?): Boolean {
        var current = error
        var depth = 0
        while (current != null && depth < 6) {
            when (current) {
                is java.net.UnknownHostException,
                is java.net.SocketTimeoutException,
                is java.net.ConnectException,
                is java.net.NoRouteToHostException,
                is javax.net.ssl.SSLException -> return true
            }
            current = current.cause
            depth++
        }
        return false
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
     * Conservative expiry for a resolved URL. Server-reported expiry (or an
     * `expire`/`deadline`/`expi` URL parameter, epoch s or ms) wins when it
     * is sooner; otherwise a per-source cap applies so a signed URL is never
     * cached for the life of the process. Local files do not expire.
     */
    private fun conservativeExpiry(source: MusicSource, url: String, reported: Long?): Long? {
        if (url.startsWith("file:") || url.startsWith("content:")) return null
        val nowMs = System.currentTimeMillis()
        val urlExpiry = urlExpiryEpochMs(url)
        val known = listOfNotNull(reported, urlExpiry).filter { it > nowMs }.minOrNull()
        val capMs = when (source) {
            MusicSource.Netease, MusicSource.QQMusic, MusicSource.Kugou,
            MusicSource.KugouLite, MusicSource.Kuwo, MusicSource.Qishui,
            MusicSource.AppleMusic, MusicSource.Spotify,
            -> nowMs + SIGNED_URL_TTL_MS
            // Bilibili: per-URL deadline when present, else conservative cap.
            MusicSource.Bilibili -> known ?: (nowMs + SIGNED_URL_TTL_MS)
            // YouTube Music: parsed `expire` when present, else 60 minutes.
            MusicSource.YouTubeMusic -> known ?: (nowMs + YTM_URL_TTL_MS)
            MusicSource.Jellyfin -> nowMs + YTM_URL_TTL_MS
            MusicSource.Local -> return null
        }
        // Expired known expiry is handled by the caller (discard +
        // fallback); never revive it here with a grace TTL.
        return minOf(known ?: capMs, capMs)
    }

    private fun urlExpiryEpochMs(url: String): Long? {
        val query = url.substringAfter('?', "").substringBefore('#')
        if (query.isBlank()) return null
        for (part in query.split('&')) {
            val name = part.substringBefore('=').lowercase(java.util.Locale.ROOT)
            if (name !in setOf("expire", "expires", "deadline", "expi", "expiration")) continue
            val value = part.substringAfter('=', "").toLongOrNull() ?: continue
            // Epoch seconds vs milliseconds; NetEase `expi` is seconds-from-now
            // in some payloads, but in a URL it is an absolute epoch when large.
            return when {
                value > 100_000_000_000L -> value
                value > 1_000_000_000L -> value * 1_000L
                else -> continue
            }
        }
        return null
    }

    /** Kugou/Bilibili/Kuwo CDNs serve the same signed path over HTTPS. */
    private fun upgradeToHttps(source: MusicSource, url: String): String =
        if (source in setOf(MusicSource.Kugou, MusicSource.KugouLite, MusicSource.Bilibili, MusicSource.Kuwo) &&
            url.startsWith("http://")
        ) {
            "https://" + url.removePrefix("http://")
        } else {
            url
        }

    /**
     * Header hygiene for resolved media: nobody may inject `Range` (player /
     * cache owns byte ranges) or framing headers; untrusted (third-party)
     * credential headers do not travel over cleartext; the default NetEase
     * Referer is added only for NetEase CDN hosts, never globally.
     */
    private fun normalizeHeaders(
        source: MusicSource,
        url: String,
        headers: Map<String, String>,
        untrusted: Boolean,
    ): Map<String, String> {
        var result = headers.filterKeys {
            it.lowercase(java.util.Locale.ROOT) !in BlockedMediaHeaders
        }
        if (untrusted) result = SsrfGuard.stripSensitiveHeaders(url, result)
        val host = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("")
        val isNeteaseCdn = host == "music.163.com" || host.endsWith(".music.126.net") ||
            host.endsWith(".126.net")
        if (source == MusicSource.Netease && isNeteaseCdn &&
            result.keys.none { it.equals("Referer", ignoreCase = true) }
        ) {
            result = result + ("Referer" to "https://music.163.com/")
        }
        return result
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

    /**
     * Cooldown after rate-limit / transport / timeout failures. Deliberately
     * not recorded for per-track outcomes (no source, membership, region),
     * which the fallback chain already handled.
     */
    private fun recordProviderCooldown(source: MusicSource, error: Throwable) {
        val text = generateSequence(error) { it.cause }
            .mapNotNull { it.message }
            .joinToString(" ")
        val cooldownMs = when {
            "429" in text -> RATE_LIMIT_COOLDOWN_MS
            // Deadline cancellation is our own budget, not transport.
            error is kotlinx.coroutines.TimeoutCancellationException -> return
            error is PlaybackHoldException &&
                error.reason == PlaybackFailureReason.Timeout -> return
            isConnectivityError(error) -> TRANSPORT_COOLDOWN_MS
            else -> return
        }
        providerCooldownUntilMs[cooldownKey(source)] =
            System.currentTimeMillis() + cooldownMs
        Log.w(TAG, "Provider ${source.storageValue} cooldown ${cooldownMs}ms after ${error.javaClass.simpleName}")
    }

    /** Settings that change the fallback chain must invalidate resolved URLs too. */
    private fun fallbackIdentity(): String = fallbackChain.cacheIdentity()

    private fun currentQuality(uri: Uri): AudioQualityTier {
        // The quality selector updates this runtime before Media3 prepare(). That
        // allows a stable provider media identity to request a fresh VKey at the
        // newly selected tier instead of reusing its initial query parameter.
        val runtime = MusicQualityRuntime.selected.toCommonTier()
        return runtime.takeIf { MusicQualityRuntime.selected.apiLevel.isNotBlank() }
            ?: uri.getQueryParameter(QualityQuery)
                ?.let { raw -> AudioQualityTier.entries.firstOrNull { it.name == raw } }
            ?: AudioQualityTier.Standard
    }

    private fun parseSource(uri: Uri): MusicSource? {
        val raw = uri.pathSegments.firstOrNull() ?: return null
        return MusicSource.entries.firstOrNull { it.storageValue == raw }
    }

    private fun providerMetadata(uri: Uri, id: MusicResourceId): ProviderTrackMetadata = when (id.source) {
        MusicSource.Netease -> ProviderTrackMetadata.Netease(
            numericId = id.value.toLongOrNull()
                ?: throw MeloXPlaybackUnavailableException("歌曲音源标识无效：${id.value}"),
        )
        MusicSource.QQMusic -> ProviderTrackMetadata.QQMusic(
            songMid = id.value,
            mediaMid = uri.getQueryParameter(QQMediaMidQuery)?.takeIf(String::isNotBlank),
            numericSongId = uri.getQueryParameter(QQNumericIdQuery)?.toLongOrNull(),
        )
        MusicSource.Kugou,
        MusicSource.KugouLite,
        -> ProviderTrackMetadata.Kugou(
            hash = id.value,
            albumAudioId = uri.getQueryParameter(KugouAlbumAudioIdQuery)?.toLongOrNull(),
            albumId = uri.getQueryParameter(KugouAlbumIdQuery)?.takeIf(String::isNotBlank),
        )
        MusicSource.Kuwo -> ProviderTrackMetadata.Kuwo(
            mid = id.value.toLongOrNull()
                ?: throw MeloXPlaybackUnavailableException("歌曲音源标识无效：${id.value}"),
        )
        MusicSource.AppleMusic -> ProviderTrackMetadata.AppleMusic(
            // Library tracks carry a library id (i.…) as resource id; the
            // catalog id travels separately and is what catalog playback /
            // preview lookup must use.
            catalogId = uri.getQueryParameter(AppleCatalogIdQuery)
                ?.takeIf(String::isNotBlank) ?: id.value,
            storefront = uri.getQueryParameter(AppleStorefrontQuery).orEmpty().ifBlank { "us" },
            previewUrl = uri.getQueryParameter(ApplePreviewUrlQuery)?.takeIf(String::isNotBlank),
        )
        MusicSource.Bilibili -> {
            val (bvid, cid) = com.lladlam.melox.core.provider.bilibili.BilibiliProvider.parseIdentity(id.value)
                ?: throw MeloXPlaybackUnavailableException("歌曲音源标识无效")
            ProviderTrackMetadata.Bilibili(bvid, cid)
        }
        MusicSource.Spotify -> ProviderTrackMetadata.Spotify(
            id.value,
            uri.getQueryParameter(SpotifyIsrcQuery)?.takeIf(String::isNotBlank),
        )
        MusicSource.YouTubeMusic -> ProviderTrackMetadata.Empty
        MusicSource.Qishui -> ProviderTrackMetadata.Empty
        MusicSource.Jellyfin -> ProviderTrackMetadata.Empty
        MusicSource.Local -> ProviderTrackMetadata.Local(
            contentUri = uri.getQueryParameter("localContentUri").orEmpty(),
            fileKey = id.value,
            cueStartMs = uri.getQueryParameter(LocalCueStartQuery)?.toLongOrNull(),
            cueEndMs = uri.getQueryParameter(LocalCueEndQuery)?.toLongOrNull(),
        )
    }

    companion object {
        private const val MeloXScheme = "melox"
        private const val LegacySongHost = "song"
        private const val ProviderTrackHost = "track"
        private const val QualityQuery = "qualityTier"
        private const val QQMediaMidQuery = "qqMediaMid"
        private const val QQNumericIdQuery = "qqNumericId"
        private const val KugouAlbumAudioIdQuery = "kgAlbumAudioId"
        private const val KugouAlbumIdQuery = "kgAlbumId"
        private const val AppleStorefrontQuery = "appleStorefront"
        private const val ApplePreviewUrlQuery = "applePreviewUrl"
        private const val AppleCatalogIdQuery = "appleCatalogId"
        private const val LocalCueStartQuery = "localCueStartMs"
        private const val LocalCueEndQuery = "localCueEndMs"
        private const val SpotifyTitleQuery = "spotifyTitle"
        private const val SpotifyArtistsQuery = "spotifyArtists"
        private const val SpotifyDurationQuery = "spotifyDurationMs"
        private const val SpotifyIsrcQuery = "spotifyIsrc"
        private const val TrackTitleQuery = "trackTitle"
        private const val TrackArtistsQuery = "trackArtists"
        private const val TrackDurationQuery = "trackDurationMs"
        private const val TrackBestBitrateQuery = "trackBestBitrate"
        private const val TAG = "MeloXThirdParty"
        private const val MAX_RESOLVED_URIS = 96
        private const val PREVIEW_MESSAGE = "当前仅能试听片段，登录或开通会员后可听完整版"
        private const val UNVERIFIED_MESSAGE = "当前为未严格验证的同名匹配，版本可能与原曲不同"
        private const val DEGRADED_MESSAGE = "当前仅能以较低音质播放，登录或开通会员后可听更高音质"
        /** NetEase/QQ/Kugou/Kuwo/Qishui signed URLs: conservative 30 minutes. */
        private const val SIGNED_URL_TTL_MS = 30L * 60L * 1_000L
        private const val THIRD_PARTY_URL_TTL_MS = 30L * 60L * 1_000L
        private const val YTM_URL_TTL_MS = 60L * 60L * 1_000L
        private const val PREVIEW_URL_TTL_MS = 5L * 60L * 1_000L
        private const val RATE_LIMIT_COOLDOWN_MS = 60_000L
        private const val TRANSPORT_COOLDOWN_MS = 15_000L
        private val BlockedMediaHeaders = setOf(
            "range", "host", "content-length", "connection", "transfer-encoding",
            "keep-alive", "te", "trailer", "upgrade", "proxy-authorization",
        )

        fun isProviderTrackUri(uri: Uri): Boolean =
            uri.scheme == MeloXScheme && uri.host == ProviderTrackHost

        fun uriForTrack(
            track: MusicTrack,
            quality: AudioQualityTier,
        ): Uri = Uri.Builder()
            .scheme(MeloXScheme)
            .authority(ProviderTrackHost)
            .appendPath(track.id.sourceId.value)
            .appendPath(track.id.value)
            .appendQueryParameter(QualityQuery, quality.name)
            .appendQueryParameter(TrackTitleQuery, track.title)
            .appendQueryParameter(TrackArtistsQuery, track.artists.joinToString("\u001f") { it.name })
            .apply { track.durationMs?.let { appendQueryParameter(TrackDurationQuery, it.toString()) } }
            .apply {
                track.bestBitrate?.takeIf { it > 0 }?.let {
                    appendQueryParameter(TrackBestBitrateQuery, it.toString())
                }
            }
            .apply { if (track.id.sourceId.builtIn == null) appendQueryParameter("standardTrack",
                com.lladlam.melox.core.music.model.MeloXTrackJson.encode(track).toString()) }
            .apply {
                when (val metadata = track.providerMetadata) {
                    is ProviderTrackMetadata.QQMusic -> {
                        metadata.mediaMid?.takeIf(String::isNotBlank)?.let {
                            appendQueryParameter(QQMediaMidQuery, it)
                        }
                        metadata.numericSongId?.let {
                            appendQueryParameter(QQNumericIdQuery, it.toString())
                        }
                    }
                    is ProviderTrackMetadata.Kugou -> {
                        metadata.albumAudioId?.let {
                            appendQueryParameter(KugouAlbumAudioIdQuery, it.toString())
                        }
                        metadata.albumId?.takeIf(String::isNotBlank)?.let {
                            appendQueryParameter(KugouAlbumIdQuery, it)
                        }
                    }
                    is ProviderTrackMetadata.AppleMusic -> {
                        appendQueryParameter(AppleStorefrontQuery, metadata.storefront)
                        metadata.catalogId.takeIf(String::isNotBlank)?.let {
                            appendQueryParameter(AppleCatalogIdQuery, it)
                        }
                        metadata.previewUrl?.takeIf(String::isNotBlank)?.let {
                            appendQueryParameter(ApplePreviewUrlQuery, it)
                        }
                    }
                    is ProviderTrackMetadata.Bilibili -> Unit
                    is ProviderTrackMetadata.Spotify -> {
                        appendQueryParameter(SpotifyTitleQuery, track.title)
                        appendQueryParameter(
                            SpotifyArtistsQuery,
                            track.artists.joinToString("\u001f") { it.name },
                        )
                        track.durationMs?.let { appendQueryParameter(SpotifyDurationQuery, it.toString()) }
                        metadata.isrc?.takeIf(String::isNotBlank)?.let {
                            appendQueryParameter(SpotifyIsrcQuery, it)
                        }
                    }
                    is ProviderTrackMetadata.Local -> {
                        appendQueryParameter("localContentUri", metadata.contentUri)
                        metadata.cueStartMs?.let {
                            appendQueryParameter(LocalCueStartQuery, it.toString())
                        }
                        metadata.cueEndMs?.let {
                            appendQueryParameter(LocalCueEndQuery, it.toString())
                        }
                    }
                    else -> Unit
                }
            }
            .build()
    }
}
