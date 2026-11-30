package com.lladlam.melox.playback

import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicTrack
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal data class PlaybackFallbackResolution(
    val url: String,
    val requestHeaders: Map<String, String>,
    val expiresAtEpochMs: Long?,
    val cacheIdentity: String,
    val crossProvider: CrossProviderFallbackResult?,
    val thirdParty: ThirdPartyTrack?,
)

internal data class PlaybackFallbackOutcome(
    val resolution: PlaybackFallbackResolution?,
    /** 阶段里最后一个真实异常；用于把「网络错误」和「确实无音源」区分开。 */
    val error: Throwable? = null,
)

/** 慢速阶段的备用解析器（当前是“允许跨平台的 LX”）。 */
fun interface PlaybackSecondaryResolver {
    fun resolve(track: MusicTrack, quality: AudioQualityTier): ThirdPartyTrack?
}

/**
 * 解析兜底的两段式策略：
 *
 * **快速段**（≤5.5s）：Meting / CHKSZ / UNM / Resolver 插件 / LX（仅原平台）竞速，
 * 先出可播链接者胜，立即开播。
 *
 * **慢速段**（≤12s，仅在快速段全败后）：跨平台严格匹配 与 LX 跨平台查找**并行**跑，
 * 谁先出可播链接用谁。这样“QQ 会员歌只有网易云同曲能出链接”这类情况不会被
 * 5.5s 预算误杀，同时不会让正常失败场景多等 12 秒。
 */
internal class PlaybackFallbackChain(
    private val crossProvider: CrossProviderPlaybackFallbackResolver?,
    private val thirdParty: ThirdPartyPlaybackResolver?,
    private val secondary: PlaybackSecondaryResolver? = null,
    private val preferCrossProvider: Boolean = false,
) {
    fun cacheIdentity(): String =
        "${crossProvider?.cacheIdentity().orEmpty()}:${thirdParty?.cacheIdentity().orEmpty()}:" +
            "secondary=${secondary != null}:crossFirst=$preferCrossProvider"

    fun resolve(
        track: MusicTrack,
        quality: AudioQualityTier,
        membershipFailure: Boolean,
    ): PlaybackFallbackResolution? = resolveOutcome(track, quality, membershipFailure).resolution

    fun resolveOutcome(
        track: MusicTrack,
        quality: AudioQualityTier,
        membershipFailure: Boolean,
    ): PlaybackFallbackOutcome {
        // Plugin transport and permissions never fall through into built-in/LX resolvers.
        val builtInSource = track.id.sourceId.builtIn ?: return PlaybackFallbackOutcome(null)
        var lastError: Throwable? = null

        fun thirdPartyStep(): PlaybackFallbackOutcome? {
            val third = runCatching {
                thirdParty?.resolveOutcome(track, quality, membershipFailure)
            }.getOrNull()
            third?.error?.let { lastError = lastError ?: it }
            val resolved = third?.result ?: return null
            return PlaybackFallbackOutcome(
                PlaybackFallbackResolution(
                    url = resolved.url,
                    requestHeaders = resolved.requestHeaders,
                    expiresAtEpochMs = resolved.expiresAtEpochMs ?: resolved.configuredResolverExpiry(),
                    cacheIdentity = "third:${resolved.sourceLabel}",
                    crossProvider = null,
                    thirdParty = resolved,
                ),
                lastError,
            )
        }

        fun crossRequest() = CrossProviderFallbackRequest(
            songId = track.id.value.toLongOrNull() ?: 0L,
            title = track.title,
            artist = track.artistText,
            durationMs = track.durationMs,
            quality = quality,
            source = builtInSource,
            resourceId = track.id.value,
        )

        fun crossOutcome(cross: CrossProviderFallbackResult?): PlaybackFallbackOutcome? {
            cross ?: return null
            return PlaybackFallbackOutcome(
                PlaybackFallbackResolution(
                    url = cross.url,
                    requestHeaders = cross.requestHeaders,
                    expiresAtEpochMs = cross.expiresAtEpochMs,
                    cacheIdentity = "${cross.source.storageValue}:${cross.resourceId}",
                    crossProvider = cross,
                    thirdParty = null,
                ),
                lastError,
            )
        }

        fun secondaryOutcome(resolved: ThirdPartyTrack?): PlaybackFallbackOutcome? {
            resolved ?: return null
            return PlaybackFallbackOutcome(
                PlaybackFallbackResolution(
                    url = resolved.url,
                    requestHeaders = resolved.requestHeaders,
                    expiresAtEpochMs = resolved.expiresAtEpochMs ?: resolved.configuredResolverExpiry(),
                    cacheIdentity = "secondary:${resolved.sourceLabel}",
                    crossProvider = null,
                    thirdParty = resolved,
                ),
                lastError,
            )
        }

        fun crossProviderStep(): PlaybackFallbackOutcome? {
            val cross = runCatching { crossProvider?.resolve(crossRequest()) }
                .onFailure { lastError = lastError ?: it }
                .getOrNull()
            return crossOutcome(cross)
        }

        /** 慢速段：跨平台匹配 与 LX 跨平台查找并行，先成功者胜。 */
        fun slowStep(): PlaybackFallbackOutcome? {
            val cross = crossProvider
            val extra = secondary
            if (cross == null && extra == null) return null
            if (cross == null) return secondaryOutcome(runCatching { extra?.resolve(track, quality) }.getOrNull())
            if (extra == null) return crossProviderStep()
            val pool = Executors.newFixedThreadPool(2) { runnable ->
                Thread(runnable, "melox-fallback-slow").apply { isDaemon = true }
            }
            val completion = ExecutorCompletionService<PlaybackFallbackOutcome>(pool)
            return try {
                completion.submit(Callable { crossOutcome(runCatching { cross.resolve(crossRequest()) }.getOrNull()) })
                completion.submit(Callable { secondaryOutcome(runCatching { extra.resolve(track, quality) }.getOrNull()) })
                val deadline = System.currentTimeMillis() + SlowStageBudgetMs
                repeat(2) {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0L) return@repeat
                    val completed = completion.poll(remaining, TimeUnit.MILLISECONDS) ?: return@repeat
                    val outcome = runCatching { completed.get() }.getOrNull()
                    if (outcome != null && outcome.resolution != null) return outcome
                }
                null
            } finally {
                pool.shutdownNow()
            }
        }

        if (preferCrossProvider) {
            // 下载链路：先跨平台（通常能拿完整音源），再第三方兜底。
            val first = crossProviderStep() ?: thirdPartyStep()
            if (first != null && first.resolution != null) return PlaybackFallbackOutcome(first.resolution, lastError)
            return PlaybackFallbackOutcome(null, lastError)
        }

        // 播放链路：快速段（含仅原平台的 LX）→ 慢速段（跨平台匹配 + LX 跨平台并行）。
        val fast = thirdPartyStep()
        if (fast != null && fast.resolution != null) return PlaybackFallbackOutcome(fast.resolution, lastError)
        val slow = slowStep()
        if (slow != null && slow.resolution != null) return PlaybackFallbackOutcome(slow.resolution, lastError)
        return PlaybackFallbackOutcome(null, lastError)
    }

    private companion object {
        const val SlowStageBudgetMs = 12_000L
    }
}
