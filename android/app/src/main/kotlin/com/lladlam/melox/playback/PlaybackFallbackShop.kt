package com.lladlam.melox.playback

import android.content.Context
import android.util.Log
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.PlaybackResolution
import com.lladlam.melox.core.music.provider.MusicCapability
import com.lladlam.melox.core.music.provider.ThirdPartyMusicSourceConsentStore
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
                    ThirdPartyMusicSourceConsentStore.enabled(app) && PlaybackFallbackModeStore.enabled(app)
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
            val chain = PlaybackFallbackChain(crossProvider, thirdPartyResolver, preferCrossProvider = true)
            val result = chain.resolve(track, quality, membershipFailure) ?: return@runCatching null
            PlaybackResolution.Playable(
                url = result.url,
                requestHeaders = result.requestHeaders,
                requestedQuality = quality,
                actualQuality = result.thirdParty?.actualQuality
                    ?: result.crossProvider?.actualQuality
                    ?: quality,
                expiresAtEpochMs = result.expiresAtEpochMs,
            )
        }.onFailure {
            Log.w(TAG, "download fallback failed: ${it.javaClass.simpleName} ${it.message}")
        }.getOrNull()
    }
}
