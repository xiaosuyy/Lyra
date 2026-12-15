package com.lladlam.melox.playback

import android.content.Context
import android.util.Log
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.provider.thirdparty.ResolverKind
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 单源默认预算（毫秒）：竞速时仅作参考，真正截止由全局预算控制。 */
private const val DefaultRacerBudgetMs = 3_000L

data class ThirdPartyTrack(
    val url: String,
    val requestHeaders: Map<String, String> = emptyMap(),
    val sourceLabel: String,
    /** Quality identifier requested from the third-party source. */
    val sourceQuality: String? = null,
    /** Best-effort actual tier; null when the source cannot report one. */
    val actualQuality: AudioQualityTier? = null,
    /** Short-lived source URL; null uses the configured-resolver TTL. */
    val expiresAtEpochMs: Long? = null,
)

/** One configured API resolver or an imported LX script source. */
internal fun interface ThirdPartySource {
    fun resolve(track: MusicTrack, quality: AudioQualityTier): ThirdPartyTrack?

    fun cacheIdentity(): String = ""

    /** 单源预算（毫秒）；竞速时只作为参考，真正截止由全局预算控制。 */
    val budgetMs: Long get() = DefaultRacerBudgetMs
}

internal data class ThirdPartyOutcome(
    val result: ThirdPartyTrack?,
    /** 竞速过程中最后一个真实异常；用于区分「网络错误」和「确实无音源」。 */
    val error: Throwable?,
)

/**
 * 第三方解析竞速（播放链路第 2 阶段）。
 *
 * 所有已配置的源（Meting / CHKSZ / UNM / Resolver 插件 / LX 脚本）**同时发起**，
 * 第一个返回可用 HTTP(S) 地址、且通过一次分段探测的获胜并立即返回；其余结果丢弃。
 *
 * 预算：单源 Meting 5s、其余 3s、LX 3.5s；全局 5.5s 截止。
 *
 * 取消语义是「不再等待 + 丢弃结果」，并不保证能真正终止阻塞中的 JS/HTTP 调用。
 */
class ThirdPartyPlaybackResolver private constructor(
    private val enabledProvider: () -> Boolean,
    private val membershipOnlyProvider: () -> Boolean,
    sourceProvider: () -> List<ThirdPartySource>,
    private val validatePlaybackUrl: Boolean = true,
) {
    private val sources by lazy(sourceProvider)

    constructor(
        context: Context,
        enabledProvider: () -> Boolean,
        membershipOnlyProvider: () -> Boolean = { false },
        /**
         * Enabled resolver-capable plugins, evaluated for each fallback attempt
         * so installs/enables/disables and package updates are visible without
         * rebuilding the playback service.
         */
        pluginResolvers: () -> List<com.lladlam.melox.core.plugin.PluginMusicProvider> = { emptyList() },
    ) : this(
        enabledProvider = enabledProvider,
        membershipOnlyProvider = membershipOnlyProvider,
        sourceProvider = {
            listOf(
                ConfiguredResolverSource(context, ResolverKind.Meting),
                ConfiguredResolverSource(context, ResolverKind.Chksz),
                ConfiguredResolverSource(context, ResolverKind.Unm),
                PluginResolverSource(pluginResolvers),
                withInstalledLxGuard(LxThirdPartySource(LxUserPlaybackResolver(context))),
            )
        },
    )

    internal constructor(
        enabledProvider: () -> Boolean,
        membershipOnlyProvider: () -> Boolean,
        sources: List<ThirdPartySource>,
        validatePlaybackUrl: Boolean = true,
    ) : this(
        enabledProvider = enabledProvider,
        membershipOnlyProvider = membershipOnlyProvider,
        sourceProvider = { sources },
        validatePlaybackUrl = validatePlaybackUrl,
    )

    fun cacheIdentity(): String = if (!enabledProvider()) {
        "disabled"
    } else {
        // 只放语义配置（策略版本 + 开关 + 参与的源），不放超时数字：
        // 调超时不应该让全量音频缓存失效。
        "p$PolicyVersion:membershipOnly=${membershipOnlyProvider()}:" +
            sources.joinToString(",") { it.cacheIdentity() }
    }

    /**
     * @param membershipFailure whether the current source failed because of
     *   membership/rights. Used by the "only for membership tracks" option.
     */
    internal fun resolve(
        track: MusicTrack,
        quality: AudioQualityTier,
        membershipFailure: Boolean,
    ): ThirdPartyTrack? = resolveOutcome(track, quality, membershipFailure).result

    internal fun resolveOutcome(
        track: MusicTrack,
        quality: AudioQualityTier,
        membershipFailure: Boolean,
    ): ThirdPartyOutcome {
        if (!enabledProvider() || track.id.sourceId.builtIn == null) return ThirdPartyOutcome(null, null)
        if (membershipOnlyProvider() && !membershipFailure) return ThirdPartyOutcome(null, null)
        val racers = sources
        if (racers.isEmpty()) return ThirdPartyOutcome(null, null)

        val pool = Executors.newFixedThreadPool(minOf(racers.size, MaxConcurrentRacers)) { runnable ->
            Thread(runnable, "melox-resolver-race").apply { isDaemon = true }
        }
        val completion = ExecutorCompletionService<ThirdPartyOutcome>(pool)
        val startedAt = System.currentTimeMillis()
        return try {
            racers.forEach { source ->
                completion.submit(
                    Callable {
                        try {
                            ThirdPartyOutcome(source.resolve(track, quality), null)
                        } catch (error: Throwable) {
                            ThirdPartyOutcome(null, error)
                        }
                    },
                )
            }
            var lastError: Throwable? = null
            repeat(racers.size) { index ->
                val remaining = GlobalBudgetMs - (System.currentTimeMillis() - startedAt)
                if (remaining <= 0L) return@repeat
                val completed = completion.poll(remaining, TimeUnit.MILLISECONDS) ?: return@repeat
                val outcome = try {
                    completed.get()
                } catch (error: Throwable) {
                    ThirdPartyOutcome(null, error)
                }
                outcome.error?.let { lastError = it }
                val rawResult = outcome.result
                if (rawResult == null || !isPlayableUrl(rawResult.url)) return@repeat
                // Resolver-supplied Cookie/Authorization never travel over
                // cleartext HTTP to the player either.
                val result = rawResult.copy(
                    requestHeaders = com.lladlam.melox.core.network.SsrfGuard
                        .stripSensitiveHeaders(rawResult.url, rawResult.requestHeaders),
                )
                // 解析成功 ≠ 能播：第三方经常返回已过期 / 被 CDN 拒绝的地址，
                // 直接交给 Media3 只会得到「来源错误 404」+「播放失败，请稍后重试」。
                // 这里先做一次 512 字节分段探测，死链算本 racer 失败，继续等其它源。
                if (validatePlaybackUrl && !probe(result)) {
                    Log.w(TAG, "Discarded unreachable ${result.sourceLabel} host=${result.url.toHttpUrlOrNull()?.host}")
                    return@repeat
                }
                Log.i(
                    TAG,
                    "Resolved via ${result.sourceLabel} source=${track.id.sourceId.value} " +
                        "requested=${quality.name} sourceQuality=${result.sourceQuality ?: "unknown"} " +
                        "actual=${result.actualQuality?.name ?: "unknown"} " +
                        "race=${System.currentTimeMillis() - startedAt}ms",
                )
                val remainingRacers = racers.size - (index + 1)
                if (remainingRacers > 0) {
                    Log.d(TAG, "Race finished early; discarding $remainingRacers slower racer(s)")
                }
                return ThirdPartyOutcome(result, lastError)
            }
            Log.i(
                TAG,
                "No third-party racer succeeded in ${System.currentTimeMillis() - startedAt}ms " +
                    "(sources=${racers.size})",
            )
            ThirdPartyOutcome(null, lastError)
        } finally {
            pool.shutdownNow()
        }
    }

    private fun isPlayableUrl(url: String): Boolean {
        // Third-party resolver results are internet CDN URLs. Literal
        // loopback/private/link-local hosts and localhost names are SSRF and
        // are rejected even when probing is disabled; hostname resolution is
        // re-checked by the probe's guarded DNS.
        val guard = com.lladlam.melox.core.network.SsrfGuard
        return guard.isAllowedLiteralUrl(url, com.lladlam.melox.core.network.SsrfGuard.Policy.PublicOnly)
    }

    private fun probe(track: ThirdPartyTrack): Boolean =
        PlaybackUrlProbe.isPlayable(track.url, track.requestHeaders)

    private companion object {
        const val TAG = "MeloXThirdParty"

        /** 策略版本：语义变化（顺序/规则）时递增，让旧的解析缓存失效一次。 */
        const val PolicyVersion = 2

        const val GlobalBudgetMs = 5_500L
        const val MaxConcurrentRacers = 4
    }
}

private class LxThirdPartySource(
    private val resolver: LxUserPlaybackResolver,
) : ThirdPartySource {
    override fun resolve(track: MusicTrack, quality: AudioQualityTier): ThirdPartyTrack? =
        resolver.resolve(track, quality, crossSources = false)?.let {
            ThirdPartyTrack(
                url = it.url,
                requestHeaders = it.requestHeaders,
                sourceLabel = "lx:${it.sourceId}",
                sourceQuality = it.sourceQuality,
                actualQuality = it.actualQuality,
            )
        }

    override fun cacheIdentity(): String = "lx:${resolver.cacheIdentity()}"

    override val budgetMs: Long get() = 3_500L
}
