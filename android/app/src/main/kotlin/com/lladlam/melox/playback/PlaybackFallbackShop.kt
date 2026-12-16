package com.lladlam.melox.playback

import android.content.Context
import android.util.Log
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.PlaybackResolution
import com.lladlam.melox.core.music.provider.MusicCapability
import com.lladlam.melox.core.plugin.PluginMusicProvider

/**
 * 下载用的兜底取链入口。
 *
 * 播放链路的跨源兜底（B 站/酷我/…）和第三方解析（Meting / CHX / LX 脚本）原本只
 * 挂在播放服务的 Media3 `ResolvingDataSource` 上；下载是另一条独立路径，只调用
 * `provider.resolvePlayback()` —— 于是「播放能靠 B 站/LX 出完整音频，下载却报
 * DOWNLOAD_FAILED」：QQ 会员曲直接 104003、没有可下载地址。
 *
 * 这里用与播放完全相同的 [PlaybackFallbackChain] 给下载补一次取链机会，保证
 * 「播的是什么音源，下下来的就是什么音源」。
 */
object PlaybackFallbackShop {
    private const val TAG = "MeloXDownloadFallback"

    fun resolve(
        context: Context,
        track: MusicTrack,
        quality: AudioQualityTier,
        membershipFailure: Boolean,
    ): PlaybackResolution.Playable? {
        val app = context.applicationContext
        return runCatching {
            ProviderPlaybackRuntime.initialize(app)
            val crossProvider = CrossProviderPlaybackFallbackResolver(
                enabledProvider = { PlaybackFallbackModeStore.enabled(app) },
                registryProvider = ProviderPlaybackRuntime::registryOrNull,
                cacheIdentityProvider = {
                    CrossProviderPlaybackFallbackResolver.EligibleSources
                        .sortedBy(MusicSource::storageValue)
                        .joinToString("|") { source ->
                            "${source.storageValue}:${ProviderPlaybackRuntime.authKey(source)}"
                        }
                },
                eventLogger = { message -> Log.i(TAG, "Cross-provider fallback: $message") },
            )
            val thirdPartyResolver = ThirdPartyPlaybackResolver(
                context = app,
                enabledProvider = {
                    // Consent as in 1.0.3; agreement-version check
                    // silently disabled download fallback.
                    com.lladlam.melox.core.music.provider.ThirdPartyMusicSourceConsentStore.enabled(app) &&
                        PlaybackFallbackModeStore.enabled(app)
                },
                membershipOnlyProvider = { PlaybackFallbackModeStore.membershipOnly(app) },
                pluginResolvers = {
                    ProviderPlaybackRuntime.registryOrNull()
                        ?.enabledDynamicProviders()
                        ?.filterIsInstance<PluginMusicProvider>()
                        ?.filter { it.supports(MusicCapability.Resolver) }
                        .orEmpty()
                },
            )
            // LX cross-platform secondary, same wiring as the playback
            // service: without it a track playback rescues via LX on
            // another platform could not be downloaded at all.
            val secondaryResolver = object : PlaybackDeadlineSecondaryResolver {
                override fun resolve(
                    track: MusicTrack,
                    quality: AudioQualityTier,
                    deadlineMs: Long,
                ): ThirdPartyTrack? =
                    LxUserPlaybackResolver(app)
                        .resolve(track, quality, crossSources = true, deadlineMs = deadlineMs)
                        ?.let { resolved ->
                            ThirdPartyTrack(
                                url = resolved.url,
                                requestHeaders = resolved.requestHeaders,
                                sourceLabel = "lx:${resolved.sourceId}",
                                sourceQuality = resolved.sourceQuality,
                                actualQuality = resolved.actualQuality,
                                expiresAtEpochMs = resolved.expiresAtEpochMs,
                                probed = resolved.probed,
                            )
                        }
            }
            val chain = PlaybackFallbackChain(
                crossProvider,
                thirdPartyResolver,
                secondaryResolver,
                preferCrossProvider = true,
                // Download order is cross (<=9s) -> third-party race
                // (<=5.5s) -> LX cross-platform; the 15s playback budget
                // would leave the LX stage almost nothing. Downloads are
                // not latency-critical, so the chain gets 30s.
                totalBudgetMs = 30_000L,
            )
            val outcome = chain.resolveOutcome(track, quality, membershipFailure)
            val result = outcome.resolution ?: return@runCatching null
            // Expired URL discarded, never revived for a download.
            val expiry = result.expiresAtEpochMs
            if (expiry != null && expiry <= System.currentTimeMillis()) {
                Log.w(TAG, "download fallback rejected expired url")
                return@runCatching null
            }
            // Downloads must never take a preview clip or an unverified
            // title/artist match: both are playback-only last resorts.
            if (result.isPreview || !result.matchVerified) {
                Log.w(
                    TAG,
                    "download fallback rejected preview=${result.isPreview} " +
                        "verified=${result.matchVerified} reason=${outcome.reason}",
                )
                return@runCatching null
            }
            PlaybackResolution.Playable(
                url = result.url,
                requestHeaders = result.requestHeaders,
                requestedQuality = quality,
                // Honest actual quality: unknown stays null, never echo the
                // requested tier as if it were measured.
                actualQuality = result.actualQuality,
                expiresAtEpochMs = result.expiresAtEpochMs,
            )
        }.onFailure {
            Log.w(TAG, "download fallback failed: ${it.javaClass.simpleName} ${it.message}")
        }.getOrNull()
    }

    /**
     * Download fallback judged from the native resolution itself, so
     * MembershipOnly semantics cover region and preview/degraded too —
     * callers previously passed only Subscription/Copyright, so a
     * region-restricted or preview-only track never entered fallback
     * under MembershipOnly, and a degraded native stream was downloaded
     * at the low tier without trying for better.
     */
    fun resolveForNative(
        context: Context,
        track: MusicTrack,
        quality: AudioQualityTier,
        native: PlaybackResolution,
    ): PlaybackResolution.Playable? {
        val membershipFailure = when (native) {
            PlaybackResolution.SubscriptionRequired,
            PlaybackResolution.RegionRestricted,
            PlaybackResolution.CopyrightRestricted,
            is PlaybackResolution.Preview,
            -> true
            is PlaybackResolution.Playable -> PlaybackQualityHonesty.isDegraded(
                track.id.sourceId.builtIn,
                quality,
                PlaybackQualityHonesty.honestActualQuality(
                    track.id.sourceId.builtIn,
                    native.actualQuality,
                    native.bitrate,
                    native.format,
                    track.bestBitrate,
                ),
            )
            else -> false
        }
        return resolve(context, track, quality, membershipFailure)
    }

    /**
     * A degraded native stream (rights-limited Standard while Lossless was
     * requested for download) gets the same better-tier fallback chance as
     * playback; only a proven-better full result replaces it. Previously
     * [resolveForNative] had no caller and downloads silently kept the
     * degraded tier.
     */
    fun resolveBetterThanDegraded(
        context: Context,
        track: MusicTrack,
        quality: AudioQualityTier,
        native: PlaybackResolution.Playable,
    ): PlaybackResolution.Playable? {
        if (!native.url.startsWith("http://") && !native.url.startsWith("https://")) {
            return null
        }
        val actual = PlaybackQualityHonesty.honestActualQuality(
            track.id.sourceId.builtIn,
            native.actualQuality,
            native.bitrate,
            native.format,
            track.bestBitrate,
        ) ?: return null
        if (!PlaybackQualityHonesty.isDegraded(track.id.sourceId.builtIn, quality, actual)) {
            return null
        }
        return resolveForNative(context, track, quality, native)
            ?.takeIf { PlaybackQualityHonesty.candidateBeatsKnown(it.actualQuality, actual) }
    }
}
