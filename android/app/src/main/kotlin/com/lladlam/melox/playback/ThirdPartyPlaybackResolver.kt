package com.lladlam.melox.playback

import android.content.Context
import android.util.Log
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.provider.thirdparty.ResolverKind
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 单源默认预算（毫秒）：竞速时强制执行，超预算返回的结果直接丢弃。 */
private const val DefaultRacerBudgetMs = 3_000L

/** A racer/upstream asked us to back off; carries Retry-After when known. */
/** Structured business failure (login/membership/region/copyright) that must
 * not flatten into a generic "no source" null. */
internal class PlaybackStructuredException(
    val reason: PlaybackFailureReason,
    message: String = reason.name,
) : IOException(message)

internal class PlaybackRateLimitedException(
    val retryAfterMs: Long? = null,
    message: String = "rate limited",
) : IOException(message)

data class ThirdPartyTrack(
    val url: String,
    val requestHeaders: Map<String, String> = emptyMap(),
    val sourceLabel: String,
    /** Quality identifier requested from the third-party source. */
    val sourceQuality: String? = null,
    /** Best-effort actual tier; null when the source cannot report one. Never echo the request. */
    val actualQuality: AudioQualityTier? = null,
    /** Short-lived source URL; null uses the configured-resolver TTL. */
    val expiresAtEpochMs: Long? = null,
    /** True only for a known preview clip; held back until every full source fails. */
    val isPreview: Boolean = false,
    /**
     * False when the source matched by title/artist without strict
     * verification (e.g. CHKSZ cross-source). Such results must not抢跑
     * ahead of the strict cross-provider match; the chain holds them back.
     */
    val matchVerified: Boolean = true,
    /**
     * True when the source already probed [url] with [requestHeaders]
     * (LX does); the race then skips its own re-probe. Additive: sources
     * that do not probe leave this false and are probed as before.
     */
    val probed: Boolean = false,
    /** Preview clip length when the source reported one; null = unknown. */
    val previewDurationMs: Long? = null,
)

/** One configured API resolver or an imported LX script source. */
internal fun interface ThirdPartySource {
    fun resolve(track: MusicTrack, quality: AudioQualityTier): ThirdPartyTrack?

    /**
     * Deadline-aware resolve. Sources with a cancellable transport
     * (configured API, plugins) override this so abandoning the race
     * cancels the underlying call instead of only discarding the result.
     */
    fun resolve(track: MusicTrack, quality: AudioQualityTier, deadlineMs: Long): ThirdPartyTrack? =
        resolve(track, quality)

    /**
     * Manual-play-aware resolve: a user-initiated play penetrates
     * per-identity 429/transport cooldowns (prefetch does not), matching
     * the cross-provider and native-provider behaviour. Sources with
     * their own identity cooldown override this; the rest ignore it.
     */
    fun resolve(
        track: MusicTrack,
        quality: AudioQualityTier,
        deadlineMs: Long,
        manualPlay: Boolean,
    ): ThirdPartyTrack? = resolve(track, quality, deadlineMs)

    fun cacheIdentity(): String = ""

    /** 单源预算（毫秒）；竞速强制执行，超预算的结果丢弃。 */
    val budgetMs: Long get() = DefaultRacerBudgetMs
}

internal data class ThirdPartyOutcome(
    /** Verified full-audio winner, or null. */
    val result: ThirdPartyTrack?,
    /** 竞速过程中最后一个真实异常；用于区分「网络错误」和「确实无音源」。 */
    val error: Throwable?,
    /** Full-length but unverified-match result, held for the chain to rank. */
    val unverifiedResult: ThirdPartyTrack? = null,
    /** Known preview clip, only usable after every full source fails. */
    val previewResult: ThirdPartyTrack? = null,
    /** Structured reason when [result] is null (mode/consent/network/429/…). */
    val reason: PlaybackFailureReason? = null,
)

/**
 * 第三方解析竞速（播放链路快速段）。
 *
 * 所有已配置的源（Meting / CHKSZ / UNM / Resolver 插件 / LX 脚本）**同时发起**
 * （线程池 ≥ racer 数，LX 排最后也不会被饿死），第一个返回可用 HTTP(S) 地址、
 * 且通过探测的**已验证完整音源**获胜；试听片段与未验证匹配（CHKSZ 跨源）
 * 只暂存、不抢跑，由链在严格跨平台匹配也失败后才启用。
 *
 * 预算：单源 Meting 5s、其余 3s、LX 3.5s，强制执行；全局 5.5s 截止，
 * 且不超过调用方传入的全链 deadline。探测耗时计入全局预算。
 *
 * 429 只触发 per-source（identity 作用域）冷却，绝不全局封禁其它源；
 * 手动播放穿透冷却（预取不穿透）；传输失败连续两次触发 per-source
 * 短冷却；业务失败（无音源/会员等）不冷却、不重试风暴。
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
                // PluginResolverSource takes no consent parameter, so the
                // real metadata-consent state is enforced here at
                // construction: without third-party consent no resolver
                // plugin is ever listed, hence none receives track
                // metadata (see PluginResolverMetadataConsentNote). The
                // race's enabledProvider gate is the second lock.
                PluginResolverSource({
                    if (PlaybackFallbackModeStore.thirdPartyConsentCurrent(context)) {
                        pluginResolvers()
                    } else {
                        emptyList()
                    }
                }),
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

    /** Consent && fallback-mode gate, as wired by the service/shop. */
    fun isEnabled(): Boolean = enabledProvider()

    fun membershipOnly(): Boolean = membershipOnlyProvider()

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
        deadlineMs: Long = System.currentTimeMillis() + GlobalBudgetMs,
        manualPlay: Boolean = false,
    ): ThirdPartyOutcome {
        if (track.id.sourceId.builtIn == null) {
            return ThirdPartyOutcome(null, null, reason = PlaybackFailureReason.Unavailable)
        }
        if (!enabledProvider()) {
            // The chain distinguishes ModeOff from ConsentOff; here the
            // combined gate is all we know.
            return ThirdPartyOutcome(null, null, reason = PlaybackFailureReason.ConsentOff)
        }
        if (membershipOnlyProvider() && !membershipFailure) {
            return ThirdPartyOutcome(null, null, reason = PlaybackFailureReason.MembershipOnlyRestricted)
        }
        val now = System.currentTimeMillis()
        // No global 429 ban: cooldown is identity-scoped per source, so
        // one resolver's 429 never blocks the others. Manual play
        // penetrates even the per-source cooldown; prefetch respects it.
        val racers = if (manualPlay) {
            sources
        } else {
            sources.filterNot { isCoolingDown(it, now) }
        }
        if (racers.isEmpty()) {
            return ThirdPartyOutcome(
                null,
                null,
                reason = if (sources.isEmpty()) {
                    PlaybackFailureReason.Unavailable
                } else {
                    PlaybackFailureReason.RateLimited
                },
            )
        }

        val startedAt = System.currentTimeMillis()
        val raceDeadlineMs = minOf(deadlineMs, startedAt + GlobalBudgetMs)
        if (raceDeadlineMs <= startedAt) {
            return ThirdPartyOutcome(null, null, reason = PlaybackFailureReason.Timeout)
        }
        // Pool >= racers: a smaller pool starved the last racer (LX).
        val pool = Executors.newFixedThreadPool(racers.size) { runnable ->
            Thread(runnable, "melox-resolver-race").apply { isDaemon = true }
        }
        val completion = ExecutorCompletionService<RacerCompletion>(pool)
        return try {
            racers.forEach { source ->
                val racerDeadlineMs = minOf(raceDeadlineMs, startedAt + source.budgetMs.coerceAtLeast(1L))
                completion.submit(
                    Callable {
                        val result = try {
                            source.resolve(track, quality, racerDeadlineMs, manualPlay)
                        } catch (error: Throwable) {
                            return@Callable RacerCompletion(source, null, error, System.currentTimeMillis())
                        }
                        RacerCompletion(source, result, null, System.currentTimeMillis())
                    },
                )
            }
            var lastError: Throwable? = null
            var lastReason: PlaybackFailureReason? = null
            var heldUnverified: ThirdPartyTrack? = null
            var heldPreview: ThirdPartyTrack? = null
            var completedCount = 0

            // Verified full result wins; preview/unverified are only held.
            fun accept(
                probedResult: ThirdPartyTrack,
                source: ThirdPartySource,
            ): ThirdPartyOutcome? {
                transportStreak.remove(cooldownKey(source))
                return when {
                    probedResult.isPreview -> {
                        if (heldPreview == null) heldPreview = probedResult
                        null
                    }
                    !probedResult.matchVerified -> {
                        if (heldUnverified == null) heldUnverified = probedResult
                        null
                    }
                    else -> {
                        Log.i(
                            TAG,
                            "Resolved via ${probedResult.sourceLabel} source=${track.id.sourceId.value} " +
                                "requested=${quality.name} sourceQuality=${probedResult.sourceQuality ?: "unknown"} " +
                                "actual=${probedResult.actualQuality?.name ?: "unknown"} " +
                                "race=${System.currentTimeMillis() - startedAt}ms",
                        )
                        ThirdPartyOutcome(
                            probedResult, lastError, heldUnverified, heldPreview, lastReason,
                        )
                    }
                }
            }

            val pending = ArrayDeque<RacerCompletion>()
            while (completedCount < racers.size || pending.isNotEmpty()) {
                if (pending.isEmpty()) {
                    val remaining = raceDeadlineMs - System.currentTimeMillis()
                    if (remaining <= 0L) {
                        lastReason = lastReason ?: PlaybackFailureReason.Timeout
                        break
                    }
                    val completed = completion.poll(remaining, TimeUnit.MILLISECONDS) ?: run {
                        lastReason = lastReason ?: PlaybackFailureReason.Timeout
                        break
                    }
                    completedCount++
                    runCatching { completed.get() }
                        .onSuccess { pending.addLast(it) }
                        .onFailure { error ->
                            lastError = error
                            lastReason = classifyPlaybackFailure(error)
                        }
                    continue
                }
                // Drain every already-finished racer so their URLs are
                // probed in parallel with the head instead of serially:
                // one slow CDN probe must not eat the whole fast-stage
                // budget while other finished results wait unprobed.
                while (true) {
                    val done = completion.poll(0L, TimeUnit.MILLISECONDS) ?: break
                    completedCount++
                    runCatching { done.get() }
                        .onSuccess { pending.addLast(it) }
                        .onFailure { error ->
                            lastError = error
                            lastReason = classifyPlaybackFailure(error)
                        }
                }
                val batch = pending.toList()
                pending.clear()

                // Classify in arrival order; probe-needing results keep
                // their place so an earlier playable candidate still wins
                // over a later already-probed one.
                data class BatchItem(
                    val racer: RacerCompletion,
                    val result: ThirdPartyTrack,
                    val needsProbe: Boolean,
                )
                val items = mutableListOf<BatchItem>()
                for (racer in batch) {
                    val error = racer.error
                    if (error != null) {
                        lastError = error
                        lastReason = (error as? PlaybackStructuredException)?.reason
                            ?: classifyPlaybackFailure(error)
                        recordRacerFailure(racer.source, error)
                        continue
                    }
                    val rawResult = racer.result
                    if (rawResult == null) {
                        // Business "no source": resets transport streak, no cooldown.
                        transportStreak.remove(cooldownKey(racer.source))
                        continue
                    }
                    // budgetMs is enforced, not advisory: a result that lands
                    // after its own budget is discarded even inside the global one.
                    val budgetDeadlineMs = startedAt + racer.source.budgetMs.coerceAtLeast(1L)
                    if (racer.finishedAtMs > budgetDeadlineMs + BudgetGraceMs) {
                        Log.w(
                            TAG,
                            "Discarded over-budget ${rawResult.sourceLabel} " +
                                "(${racer.finishedAtMs - startedAt}ms > ${racer.source.budgetMs}ms)",
                        )
                        lastReason = lastReason ?: PlaybackFailureReason.Timeout
                        continue
                    }
                    if (!isPlayableUrl(rawResult.url)) continue
                    // Resolver-supplied Cookie/Authorization never travel over
                    // cleartext HTTP to the player either.
                    val strippedHeaders = com.lladlam.melox.core.network.SsrfGuard
                        .stripSensitiveHeaders(rawResult.url, rawResult.requestHeaders)
                    // A source that already probed this exact URL+headers
                    // (LX) is not probed a second time; if header stripping
                    // changed the request, the earlier probe no longer
                    // describes it and the race probes again.
                    val alreadyProbed = rawResult.probed &&
                        strippedHeaders == rawResult.requestHeaders
                    // Self-reported actualQuality is not proof (a resolver
                    // claiming Lossless for a 128k stream must not beat a
                    // known native tier). Only an already-probed result
                    // (LX/plugin, tier measured from bytes) keeps its tier;
                    // otherwise it is nulled here and the race probe may
                    // re-prove a tier from total bytes/duration.
                    val result = rawResult.copy(
                        requestHeaders = strippedHeaders,
                        actualQuality = if (alreadyProbed) rawResult.actualQuality else null,
                    )
                    items += BatchItem(
                        racer, result,
                        needsProbe = validatePlaybackUrl && !alreadyProbed,
                    )
                }
                if (items.isEmpty()) continue

                // 解析成功 ≠ 能播：第三方经常返回已过期 / 被 CDN 拒绝的地址，
                // 直接交给 Media3 只会得到「来源错误 404」+「播放失败，请稍后重试」。
                // 探测计入全局预算；HTML 错误页/过短响应不能赢竞速。
                // Parallel outcomes (not just a winner index) keep each
                // 429 attributed to its own source identity and keep the
                // probed byte count as tier proof.
                val probeItems = items.filter { it.needsProbe }
                val probeOutcomes: Map<BatchItem, PlaybackProbeOutcome> =
                    if (probeItems.isEmpty()) {
                        emptyMap()
                    } else {
                        val probeRemaining = raceDeadlineMs - System.currentTimeMillis()
                        if (probeRemaining <= 0L) {
                            lastReason = lastReason ?: PlaybackFailureReason.Timeout
                            break
                        }
                        val outcomes = PlaybackUrlProbe.probeParallelOutcomes(
                            probeItems.map { it.result.url to it.result.requestHeaders },
                            deadlineMs = System.currentTimeMillis() +
                                minOf(probeRemaining, ProbeBudgetMs),
                        )
                        probeItems.zip(outcomes).toMap()
                    }

                var winner: ThirdPartyOutcome? = null
                for (item in items) {
                    var probedResult = item.result
                    if (item.needsProbe) {
                        val probe = probeOutcomes[item]
                            ?: PlaybackProbeOutcome(PlaybackProbeVerdict.Rejected)
                        when (probe.verdict) {
                            PlaybackProbeVerdict.Playable -> {
                                // Measured bytes/duration prove a tier cap when
                                // the source only self-reported (or said nothing).
                                if (probedResult.actualQuality == null &&
                                    !probedResult.isPreview
                                ) {
                                    probedResult = probedResult.copy(
                                        actualQuality = probeProvenTier(
                                            probe.totalBytes, track.durationMs, probedResult.url))
                                }
                            }
                            PlaybackProbeVerdict.RateLimited -> {
                                Log.w(TAG, "Probe rate-limited ${item.result.sourceLabel}")
                                recordRateLimit(item.racer.source, probe.retryAfterMs)
                                lastReason = PlaybackFailureReason.RateLimited
                                continue
                            }
                            PlaybackProbeVerdict.Rejected -> {
                                Log.w(
                                    TAG,
                                    "Discarded unreachable ${item.result.sourceLabel} " +
                                        "host=${item.result.url.toHttpUrlOrNull()?.host} " +
                                        "status=${probe.httpStatus} type=${probe.contentType}",
                                )
                                continue
                            }
                        }
                    }
                    winner = accept(probedResult, item.racer.source)
                    if (winner != null) break
                }
                if (winner != null) return winner
            }
            Log.i(
                TAG,
                "No verified third-party racer succeeded in ${System.currentTimeMillis() - startedAt}ms " +
                    "(sources=${racers.size} unverified=${heldUnverified != null} preview=${heldPreview != null})",
            )
            ThirdPartyOutcome(
                result = null,
                error = lastError,
                unverifiedResult = heldUnverified,
                previewResult = heldPreview,
                reason = lastReason ?: PlaybackFailureReason.Unavailable,
            )
        } finally {
            // shutdown(), not shutdownNow(): interrupting an abandoned LX
            // racer closes its QuickJS session, so a faster winner used to
            // destroy the warm LX runtime on every song. Racers self-bound
            // by their deadline/budget; results landing after the race are
            // discarded by the completion loop never reading them.
            pool.shutdown()
        }
    }

    private data class RacerCompletion(
        val source: ThirdPartySource,
        val result: ThirdPartyTrack?,
        val error: Throwable?,
        val finishedAtMs: Long,
    )

    private fun cooldownKey(source: ThirdPartySource): String =
        source.cacheIdentity().ifBlank { "anon:${System.identityHashCode(source)}" }

    private fun isCoolingDown(source: ThirdPartySource, nowMs: Long): Boolean =
        nowMs < (sourceCooldownUntilMs[cooldownKey(source)] ?: 0L)

    private fun recordRacerFailure(source: ThirdPartySource, error: Throwable) {
        // Business answers (login/membership/region) never cool a source down.
        if (error is PlaybackStructuredException) {
            transportStreak.remove(cooldownKey(source))
            return
        }
        // Deadline cancellation is our own budget expiring (race deadline,
        // per-source budget, pool shutdown interrupting the racer), not a
        // transport failure: it must not count toward cooldown. Same rule
        // as the cross-provider/native cooldown recorders.
        if (error is InterruptedException ||
            error is kotlinx.coroutines.CancellationException ||
            classifyPlaybackFailure(error) == PlaybackFailureReason.Timeout
        ) {
            return
        }
        when (classifyPlaybackFailure(error)) {
            PlaybackFailureReason.RateLimited -> recordRateLimit(
                source,
                (error as? PlaybackRateLimitedException)?.retryAfterMs,
            )
            PlaybackFailureReason.Network,
            PlaybackFailureReason.Offline,
            -> {
                val key = cooldownKey(source)
                val streak = transportStreak.merge(key, 1, Int::plus) ?: 1
                if (streak >= TransportFailureCooldownThreshold) {
                    transportStreak.remove(key)
                    sourceCooldownUntilMs[key] = System.currentTimeMillis() + TransportCooldownMs
                    Log.w(TAG, "Cooling down $key after $streak transport failures")
                }
            }
            // Business failures never cool a source down.
            else -> transportStreak.remove(cooldownKey(source))
        }
    }

    private fun recordRateLimit(source: ThirdPartySource, retryAfterMs: Long?) {
        val backoffMs = (retryAfterMs ?: DefaultRateLimitBackoffMs)
            .coerceIn(MinRateLimitBackoffMs, MaxRateLimitBackoffMs)
        val until = System.currentTimeMillis() + backoffMs
        // Identity-scoped only: this source cools down, the other racers
        // keep racing the next track. There is deliberately no global
        // 429 ban (consistent with cross-provider/native cooldowns).
        sourceCooldownUntilMs[cooldownKey(source)] = until
        Log.w(TAG, "Rate-limit backoff ${backoffMs}ms for ${cooldownKey(source)}")
    }

    private fun isPlayableUrl(url: String): Boolean {
        // Third-party resolver results are internet CDN URLs. Literal
        // loopback/private/link-local hosts and localhost names are SSRF and
        // are rejected even when probing is disabled; hostname resolution is
        // re-checked by the probe's guarded DNS.
        val guard = com.lladlam.melox.core.network.SsrfGuard
        return guard.isAllowedLiteralUrl(url, com.lladlam.melox.core.network.SsrfGuard.Policy.PublicOnly)
    }

    private companion object {
        const val TAG = "MeloXThirdParty"

        /** 策略版本：语义变化（顺序/规则）时递增，让旧的解析缓存失效一次。 */
        const val PolicyVersion = 3

        const val GlobalBudgetMs = 5_500L
        const val ProbeBudgetMs = 2_500L
        const val BudgetGraceMs = 250L
        const val TransportFailureCooldownThreshold = 2
        const val TransportCooldownMs = 20_000L
        const val DefaultRateLimitBackoffMs = 30_000L
        const val MinRateLimitBackoffMs = 5_000L
        const val MaxRateLimitBackoffMs = 60_000L

        // Cooldowns are process-wide: the resolver is rebuilt for downloads
        // and prefetch, and a 429 must still back off across instances.
        val sourceCooldownUntilMs = ConcurrentHashMap<String, Long>()
        val transportStreak = ConcurrentHashMap<String, Int>()
    }
}

/** Tier cap proven by probed total bytes over the track duration. */
internal fun probeProvenTier(
    totalBytes: Long?,
    durationMs: Long?,
    url: String,
): AudioQualityTier? {
    val bytes = totalBytes?.takeIf { it > 0L } ?: return null
    val duration = durationMs?.takeIf { it > 0L } ?: return null
    val bitrateBps = bytes * 8_000L / duration
    if (bitrateBps <= 0L || bitrateBps > 20_000_000L) return null
    val format = url.substringBefore('?').substringAfterLast('.', "")
    return PluginResolverSource.bitrateProvenTier(
        bitrateBps.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), format)
}

private class LxThirdPartySource(
    private val resolver: LxUserPlaybackResolver,
) : ThirdPartySource {
    override fun resolve(track: MusicTrack, quality: AudioQualityTier): ThirdPartyTrack? =
        resolve(track, quality, System.currentTimeMillis() + budgetMs)

    override fun resolve(
        track: MusicTrack,
        quality: AudioQualityTier,
        deadlineMs: Long,
    ): ThirdPartyTrack? =
        resolver.resolve(track, quality, crossSources = false, deadlineMs = deadlineMs)?.let {
            ThirdPartyTrack(
                url = it.url,
                requestHeaders = it.requestHeaders,
                sourceLabel = "lx:${it.sourceId}",
                sourceQuality = it.sourceQuality,
                actualQuality = it.actualQuality,
                expiresAtEpochMs = it.expiresAtEpochMs,
                probed = it.probed,
            )
        }

    override fun cacheIdentity(): String = "lx:${resolver.cacheIdentity()}"

    override val budgetMs: Long get() = 3_500L
}
