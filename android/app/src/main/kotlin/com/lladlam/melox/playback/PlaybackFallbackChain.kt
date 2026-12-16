package com.lladlam.melox.playback

import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.PlaybackResolution
import com.lladlam.melox.core.audio.MeloXPlaybackUnavailableException
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLException

/**
 * Structured playback failure reason, preserved through the fallback chain
 * to the caller. Membership/region/copyright/login/mode-off/network/offline
 * must stay distinct: collapsing offline into "unavailable, skip" makes the
 * player burn through the whole queue while disconnected.
 */
enum class PlaybackFailureReason {
    Membership,
    Region,
    Copyright,
    LoginRequired,
    /** 「自动换源」mode is Off: no fallback stage may run. */
    ModeOff,
    /** Third-party consent not granted: third-party/LX stages may not run. */
    ConsentOff,
    /** MembershipOnly mode and this failure is not membership/copyright/region. */
    MembershipOnlyRestricted,
    Network,
    Offline,
    RateLimited,
    Timeout,
    Unavailable,
}

/**
 * Structured failure that should skip to the next track (membership /
 * region / copyright / unavailable / mode-off …), carrying its
 * [PlaybackFailureReason] to the UI instead of flattening into a generic
 * "no source". Extends [MeloXPlaybackUnavailableException] so the
 * engine's skip semantics are unchanged.
 */
class PlaybackSkipException(
    val reason: PlaybackFailureReason,
    message: String,
    cause: Throwable? = null,
) : MeloXPlaybackUnavailableException(message, cause)

/**
 * Structured failure that must NOT skip (login / offline / network /
 * rate-limit / timeout): skipping would burn the whole queue. Reason is
 * preserved for distinct UI copy.
 */
class PlaybackHoldException(
    val reason: PlaybackFailureReason,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/** Distinct user-facing copy per structured reason; never flattened. */
internal fun playbackFailureMessage(
    reason: PlaybackFailureReason,
    providerName: String,
): String = when (reason) {
    PlaybackFailureReason.Membership -> "$providerName 当前歌曲需要对应会员权益"
    PlaybackFailureReason.Region -> "$providerName 当前地区不可播放"
    PlaybackFailureReason.Copyright -> "$providerName 当前版权不可播放"
    PlaybackFailureReason.LoginRequired -> "$providerName 需要登录后播放"
    PlaybackFailureReason.ModeOff -> "自动换源已关闭，当前歌曲无可播放音源"
    PlaybackFailureReason.ConsentOff -> "第三方音源未授权，当前歌曲无可播放音源"
    PlaybackFailureReason.MembershipOnlyRestricted ->
        "自动换源仅限会员/版权/地区失败，当前歌曲无可播放音源"
    PlaybackFailureReason.Offline -> "网络已断开，暂时无法播放"
    PlaybackFailureReason.Network -> "网络错误，暂时无法播放"
    PlaybackFailureReason.RateLimited -> "请求过于频繁，请稍后重试"
    PlaybackFailureReason.Timeout -> "音源解析超时，请稍后重试"
    PlaybackFailureReason.Unavailable -> "$providerName 暂时没有可播放音源"
}

/** Build the right exception type (skip vs hold) for a structured reason. */
internal fun playbackFailureException(
    reason: PlaybackFailureReason,
    providerName: String,
    cause: Throwable? = null,
): IOException {
    val message = playbackFailureMessage(reason, providerName)
    return when (reason) {
        PlaybackFailureReason.LoginRequired,
        PlaybackFailureReason.Offline,
        PlaybackFailureReason.Network,
        PlaybackFailureReason.RateLimited,
        PlaybackFailureReason.Timeout,
        -> PlaybackHoldException(reason, message, cause)
        else -> PlaybackSkipException(reason, message, cause)
    }
}

/** Classify a transport/business exception without collapsing offline away. */
internal fun classifyPlaybackFailure(error: Throwable?): PlaybackFailureReason {
    var cursor: Throwable? = error
    var depth = 0
    while (cursor != null && depth++ < 8) {
        when (cursor) {
            is PlaybackSkipException -> return cursor.reason
            is PlaybackHoldException -> return cursor.reason
            is PlaybackStructuredException -> return cursor.reason
            is PlaybackRateLimitedException -> return PlaybackFailureReason.RateLimited
            is kotlinx.coroutines.TimeoutCancellationException ->
                return PlaybackFailureReason.Timeout
            is UnknownHostException,
            is ConnectException,
            is NoRouteToHostException,
            -> return PlaybackFailureReason.Offline
            is SocketTimeoutException -> return PlaybackFailureReason.Network
            is TimeoutException -> return PlaybackFailureReason.Timeout
            is SSLException -> return PlaybackFailureReason.Network
        }
        val message = cursor.message.orEmpty()
        if (message.contains("429") || message.contains("请求过于频繁") ||
            message.contains("rate limit", ignoreCase = true) ||
            message.contains("too many requests", ignoreCase = true)
        ) {
            return PlaybackFailureReason.RateLimited
        }
        cursor = cursor.cause
    }
    return if (error is IOException) {
        PlaybackFailureReason.Network
    } else {
        PlaybackFailureReason.Unavailable
    }
}

internal data class PlaybackFallbackResolution(
    val url: String,
    val requestHeaders: Map<String, String>,
    val expiresAtEpochMs: Long?,
    val cacheIdentity: String,
    val crossProvider: CrossProviderFallbackResult?,
    val thirdParty: ThirdPartyTrack?,
    /**
     * True when this is only a preview clip, returned because every full
     * source failed. UI/service must surface a 试听提示 and must not cache
     * or download it as the full track.
     */
    val isPreview: Boolean = false,
    /** Preview clip length when the source reported one; null = unknown. */
    val previewDurationMs: Long? = null,
    /**
     * Source-reported actual quality; null = unknown. Never echo the
     * requested tier here.
     */
    val actualQuality: AudioQualityTier? = null,
    /** False for unverified title/artist matches (e.g. CHKSZ cross-source). */
    val matchVerified: Boolean = true,
)

internal data class PlaybackFallbackOutcome(
    val resolution: PlaybackFallbackResolution?,
    /** 阶段里最后一个真实异常；用于把「网络错误」和「确实无音源」区分开。 */
    val error: Throwable? = null,
    /** Structured reason, preserved even when [error] is null. */
    val reason: PlaybackFailureReason? = null,
)

/** 慢速阶段的备用解析器（当前是“允许跨平台的 LX”）。 */
fun interface PlaybackSecondaryResolver {
    fun resolve(track: MusicTrack, quality: AudioQualityTier): ThirdPartyTrack?
}

/**
 * Deadline-aware secondary (LX cross-platform) resolver. The chain passes
 * the remaining whole-chain deadline so per-source LX attempts deduct
 * from the same budget instead of each getting a fresh timeout and
 * burning quota after the chain already gave up. Implementations must
 * stop starting new source attempts once [deadlineMs] passes.
 */
interface PlaybackDeadlineSecondaryResolver : PlaybackSecondaryResolver {
    fun resolve(
        track: MusicTrack,
        quality: AudioQualityTier,
        deadlineMs: Long,
    ): ThirdPartyTrack?

    override fun resolve(track: MusicTrack, quality: AudioQualityTier): ThirdPartyTrack? =
        resolve(track, quality, System.currentTimeMillis() + 15_000L)
}

/**
 * 解析兜底的两段式策略：
 *
 * **快速段**（≤5.5s）：Meting / CHKSZ / UNM / Resolver 插件 / LX（仅原平台）竞速，
 * 先出已验证完整链接者胜。试听片段与未验证匹配只暂存，不抢跑。
 *
 * **慢速段**（全链 deadline 内，仅在快速段无已验证完整结果时）：跨平台严格
 * 匹配 与 LX 跨平台查找**并行**跑，谁先出可播链接用谁。
 *
 * 门控（与设置承诺一致，任何阶段都不许绕过）：
 * - 「自动换源」Off：所有阶段都不运行，含 LX 跨平台；
 * - 第三方同意未授予：第三方竞速与 LX（原平台+跨平台）都不运行，
 *   跨平台官方匹配仍可运行；
 * - MembershipOnly：仅会员/版权/地区（含试听/降级）失败才运行任何阶段。
 *
 * 全链只有一个 deadline（默认 15s），快速段、探测、慢速段共享，
 * 不再串行叠加成 ~37s。
 */
internal class PlaybackFallbackChain(
    private val crossProvider: CrossProviderPlaybackFallbackResolver?,
    private val thirdParty: ThirdPartyPlaybackResolver?,
    private val secondary: PlaybackSecondaryResolver? = null,
    private val preferCrossProvider: Boolean = false,
    /**
     * Explicit gate for the secondary (LX cross-platform) stage. When null,
     * the gate is derived from the same switches as the fast segment:
     * fallback mode on (via cross-provider) AND third-party consent on
     * (via the third-party resolver) AND MembershipOnly satisfied.
     * Without proof of consent the secondary never runs.
     */
    private val secondaryEnabledProvider: (() -> Boolean)? = null,
    /** Explicit MembershipOnly gate; defaults to the third-party resolver's. */
    private val membershipOnlyProvider: (() -> Boolean)? = null,
    private val totalBudgetMs: Long = DefaultTotalBudgetMs,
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
        deadlineMs: Long = System.currentTimeMillis() + totalBudgetMs,
        manualPlay: Boolean = false,
    ): PlaybackFallbackOutcome {
        // Plugin transport and permissions never fall through into built-in/LX resolvers.
        val builtInSource = track.id.sourceId.builtIn
            ?: return PlaybackFallbackOutcome(null, reason = PlaybackFailureReason.Unavailable)

        val modeEnabled = crossProvider?.isEnabled()
            ?: (thirdParty?.isEnabled() ?: secondaryEnabledProvider?.invoke() ?: false)
        if (!modeEnabled) {
            return PlaybackFallbackOutcome(null, reason = PlaybackFailureReason.ModeOff)
        }
        val membershipOnly = membershipOnlyProvider?.invoke()
            ?: thirdParty?.membershipOnly()
            ?: false
        // Revert-to-working: MembershipOnly gated only the third-party
        // race in 1.0.3 (inside ThirdPartyPlaybackResolver); cross-provider
        // official matching and the LX secondary still rescued
        // unavailable/login/network failures. The chain-level gate added
        // in 1.2 blocked every stage for those failures.
        val consentEnabled = thirdParty?.isEnabled() ?: false
        val secondaryAllowed = secondary != null && (
            secondaryEnabledProvider?.invoke()
                ?: (modeEnabled && consentEnabled)
            )

        var lastError: Throwable? = null
        var lastReason: PlaybackFailureReason? = null
        var heldUnverified: PlaybackFallbackResolution? = null
        var heldPreview: PlaybackFallbackResolution? = null
        // Slow-segment branches run in parallel and share these holders.
        val stateLock = Any()

        fun noteFailure(error: Throwable?, reason: PlaybackFailureReason?) = synchronized(stateLock) {
            if (lastError == null) lastError = error
            // Keep the most specific reason: gate/rate-limit/offline reasons
            // must not be overwritten by a later generic Unavailable.
            val candidate = reason ?: error?.let(::classifyPlaybackFailure)
            if (candidate != null &&
                (lastReason == null ||
                    (lastReason == PlaybackFailureReason.Unavailable &&
                        candidate != PlaybackFailureReason.Unavailable))
            ) {
                lastReason = candidate
            }
        }

        fun thirdPartyResolution(resolved: ThirdPartyTrack, identityPrefix: String) =
            PlaybackFallbackResolution(
                url = resolved.url,
                requestHeaders = resolved.requestHeaders,
                expiresAtEpochMs = resolved.expiresAtEpochMs
                    ?: resolved.configuredResolverExpiry(),
                // Include a fingerprint of the resolved URL path: third-party
                // results carry no matched-track id, and a cache identity of
                // just prefix+label let one wrong match poison the byte cache
                // under the original track's key (wrong song replayed forever).
                cacheIdentity = "$identityPrefix:${resolved.sourceLabel}:" +
                    resolved.url.substringBefore('?').hashCode().toString(16),
                crossProvider = null,
                thirdParty = resolved,
                isPreview = resolved.isPreview,
                previewDurationMs = resolved.previewDurationMs,
                // Upstream already nulled self-reported tiers; what remains
                // is probe/bitrate-proven, so keep it — a proven higher tier
                // may replace a degraded native stream.
                actualQuality = resolved.actualQuality,
                matchVerified = resolved.matchVerified,
            )

        fun crossResolution(cross: CrossProviderFallbackResult) =
            PlaybackFallbackResolution(
                url = cross.url,
                requestHeaders = cross.requestHeaders,
                expiresAtEpochMs = cross.expiresAtEpochMs,
                cacheIdentity = "${cross.source.storageValue}:${cross.resourceId}",
                crossProvider = cross,
                thirdParty = null,
                isPreview = cross.isPreview,
                previewDurationMs = cross.previewDurationMs,
                // Reported actual only, honesty-checked (bitrate
                // contradiction + Jellyfin transcode source cap).
                actualQuality = PlaybackQualityHonesty.honestActualQuality(
                    cross.source,
                    cross.reportedActualQuality,
                    cross.bitrate,
                    cross.format,
                    cross.sourceBitrate,
                ),
                matchVerified = true,
            )

        fun hold(resolution: PlaybackFallbackResolution?) = synchronized(stateLock) {
            if (resolution == null) return@synchronized
            // Expiry field is advisory (1.0.3 played the URL): a misparsed
            // or clock-skewed expiry must not discard the only source.
            // A truly dead URL fails in the engine, which invalidates and
            // re-resolves.
            when {
                resolution.isPreview -> if (heldPreview == null) heldPreview = resolution
                !resolution.matchVerified ->
                    if (heldUnverified == null) heldUnverified = resolution
            }
        }

        fun thirdPartyStep(stepDeadlineMs: Long): PlaybackFallbackResolution? {
            val resolver = thirdParty ?: return null
            if (!consentEnabled) {
                noteFailure(null, PlaybackFailureReason.ConsentOff)
                return null
            }
            val third = runCatching {
                resolver.resolveOutcome(
                    track, quality, membershipFailure, stepDeadlineMs,
                    manualPlay = manualPlay,
                )
            }.onFailure { noteFailure(it, null) }.getOrNull() ?: return null
            noteFailure(third.error, third.reason)
            hold(third.unverifiedResult?.let { thirdPartyResolution(it, "third") })
            hold(third.previewResult?.let { thirdPartyResolution(it, "third") })
            return third.result?.let { thirdPartyResolution(it, "third") }
        }

        fun crossRequest() = CrossProviderFallbackRequest(
            songId = track.id.value.toLongOrNull() ?: 0L,
            title = track.title,
            artist = track.artistText,
            durationMs = track.durationMs,
            quality = quality,
            source = builtInSource,
            resourceId = track.id.value,
            // Only Spotify metadata carries ISRC today; see matching doc.
            isrc = (track.providerMetadata as? ProviderTrackMetadata.Spotify)?.isrc,
            manualPlay = manualPlay,
        )

        fun crossStep(stepDeadlineMs: Long): PlaybackFallbackResolution? {
            val resolver = crossProvider ?: return null
            val cross = runCatching {
                resolver.resolveOutcome(crossRequest(), stepDeadlineMs)
            }.onFailure { noteFailure(it, null) }.getOrNull() ?: return null
            noteFailure(cross.error, cross.reason)
            hold(cross.previewResult?.let(::crossResolution))
            return cross.result?.let(::crossResolution)
        }

        fun secondaryStep(stepDeadlineMs: Long): PlaybackFallbackResolution? {
            val extra = secondary ?: return null
            if (!secondaryAllowed) {
                noteFailure(
                    null,
                    if (!consentEnabled) {
                        PlaybackFailureReason.ConsentOff
                    } else {
                        PlaybackFailureReason.MembershipOnlyRestricted
                    },
                )
                return null
            }
            val resolved = resolveSecondaryDeduped(extra, track, quality, stepDeadlineMs)
                .onFailure { noteFailure(it, null) }
                .getOrNull() ?: return null
            // LX cross-platform URLs get the same probe as the fast race:
            // a dead/HTML URL must not win the slow segment.
            val probeRemaining = stepDeadlineMs - System.currentTimeMillis()
            // Deadline spent but a URL is in hand: 1.0.3 played it (no
            // secondary probe at all). Discarding it here turned a slow
            // LX success into silence.
            if (probeRemaining <= 0L) {
                val resolution = thirdPartyResolution(resolved, "secondary")
                if (resolution.isPreview || !resolution.matchVerified) {
                    hold(resolution)
                    return null
                }
                return resolution
            }
            // LX already probed this exact URL+headers; probing again
            // only burns the remaining chain deadline.
            if (!resolved.probed) run {
                val probe = PlaybackUrlProbe.probe(
                    resolved.url,
                    resolved.requestHeaders,
                    timeoutMs = minOf(probeRemaining, ProbeBudgetMs),
                )
                if (probe.verdict != PlaybackProbeVerdict.Playable) {
                    noteFailure(
                        null,
                        if (probe.verdict == PlaybackProbeVerdict.RateLimited) {
                            PlaybackFailureReason.RateLimited
                        } else {
                            PlaybackFailureReason.Unavailable
                        },
                    )
                    return null
                }
            }
            val resolution = thirdPartyResolution(resolved, "secondary")
            if (resolution.isPreview || !resolution.matchVerified) {
                hold(resolution)
                return null
            }
            return resolution
        }

        /** 慢速段：跨平台匹配 与 LX 跨平台查找并行，先成功者胜。 */
        fun slowStep(stepDeadlineMs: Long): PlaybackFallbackResolution? {
            val hasCross = crossProvider != null
            val hasSecondary = secondary != null && secondaryAllowed
            if (!hasCross && !hasSecondary) {
                if (secondary != null && !secondaryAllowed) {
                    // Record why LX cross-platform was gated off.
                    secondaryStep(stepDeadlineMs)
                }
                return null
            }
            if (!hasCross) return secondaryStep(stepDeadlineMs)
            if (!hasSecondary) {
                if (secondary != null) secondaryStep(stepDeadlineMs)
                return crossStep(stepDeadlineMs)
            }
            val pool = Executors.newFixedThreadPool(2) { runnable ->
                Thread(runnable, "melox-fallback-slow").apply { isDaemon = true }
            }
            val completion = ExecutorCompletionService<PlaybackFallbackResolution?>(pool)
            return try {
                completion.submit(Callable { crossStep(stepDeadlineMs) })
                completion.submit(Callable { secondaryStep(stepDeadlineMs) })
                repeat(2) {
                    val remaining = stepDeadlineMs - System.currentTimeMillis()
                    if (remaining <= 0L) return@repeat
                    val completed = completion.poll(remaining, TimeUnit.MILLISECONDS)
                        ?: return@repeat
                    val resolution = runCatching { completed.get() }.getOrNull()
                    if (resolution != null) return resolution
                }
                null
            } finally {
                // No interrupt: abandoning the LX branch must not close
                // its script session (see ThirdPartyPlaybackResolver);
                // both branches are bounded by stepDeadlineMs.
                pool.shutdown()
            }
        }

        fun finish(resolution: PlaybackFallbackResolution?): PlaybackFallbackOutcome {
            // Revert-to-working: 1.0.3 played the first playable result,
            // unverified included. Verified still wins first, then an
            // unverified full match (labelled via matchVerified=false and
            // cache-bypassing), then a flagged preview. Discarding
            // unverified outright made CHKSZ cross-source structurally
            // unable to rescue a track.
            val candidate = resolution ?: heldUnverified ?: heldPreview
            val winner = candidate
            return PlaybackFallbackOutcome(
                resolution = winner,
                error = lastError,
                reason = if (winner == null) {
                    lastReason ?: PlaybackFailureReason.Unavailable
                } else {
                    null
                },
            )
        }

        val startedAt = System.currentTimeMillis()
        if (preferCrossProvider) {
            // 下载链路：先跨平台（通常能拿完整音源），再第三方兜底。
            // Preview/unverified holds never satisfy a download: finish()
            // would return them, so only accept a verified full result here
            // and let the shop reject previews explicitly.
            val crossDeadline = minOf(deadlineMs, startedAt + CrossFirstBudgetMs)
            val first = crossStep(crossDeadline)
                ?: thirdPartyStep(deadlineMs)
                // LX cross-platform is part of the download chain too:
                // playback could rescue via LX on another platform while
                // the same track's download failed outright.
                ?: secondaryStep(deadlineMs)
            return finish(first)
        }

        // 播放链路：快速段（含仅原平台的 LX）→ 慢速段（跨平台匹配 + LX 跨平台并行），
        // 两段共享同一个全链 deadline。
        val fastDeadline = minOf(deadlineMs, startedAt + FastStageBudgetMs)
        val fast = thirdPartyStep(fastDeadline)
        if (fast != null) return finish(fast)
        if (System.currentTimeMillis() >= deadlineMs) {
            noteFailure(null, PlaybackFailureReason.Timeout)
            return finish(null)
        }
        val slow = slowStep(deadlineMs)
        return finish(slow)
    }

    /**
     * Native-first entry point: the official result is judged before any
     * fallback runs, so a preview or a degraded-to-Standard stream does not
     * silently count as success.
     *
     * - Playable at/above the requested tier (or unknown actual): returned as-is;
     * - Playable degraded below the requested tier (e.g. VIP track served as
     *   Standard while Lossless was requested): fallback runs for a better
     *   tier; the native stream is kept only if fallback finds nothing better;
     * - Preview: fallback runs first; the preview (flagged [PlaybackFallbackResolution.isPreview])
     *   is returned only when every full source fails;
     * - LoginRequired / network-class Unavailable: fallback runs in Smart
     *   mode; MembershipOnly keeps its promise and does not trigger;
     * - Subscription/Region/Copyright: fallback runs as a membership failure,
     *   with the structured reason preserved when fallback also fails.
     */
    fun resolveNativeOutcome(
        track: MusicTrack,
        quality: AudioQualityTier,
        native: PlaybackResolution,
        deadlineMs: Long = System.currentTimeMillis() + totalBudgetMs,
    ): PlaybackFallbackOutcome {
        fun nativeResolution(
            url: String,
            headers: Map<String, String>,
            expiresAtEpochMs: Long?,
            actualQuality: AudioQualityTier?,
            isPreview: Boolean,
            previewDurationMs: Long? = null,
        ) = PlaybackFallbackResolution(
            url = url,
            requestHeaders = headers,
            expiresAtEpochMs = expiresAtEpochMs,
            cacheIdentity = "native",
            crossProvider = null,
            thirdParty = null,
            isPreview = isPreview,
            previewDurationMs = previewDurationMs,
            actualQuality = actualQuality,
            matchVerified = true,
        )

        return when (native) {
            is PlaybackResolution.Playable -> {
                val actual = PlaybackQualityHonesty.honestActualQuality(
                    track.id.sourceId.builtIn,
                    native.actualQuality,
                    native.bitrate,
                    native.format,
                    track.bestBitrate,
                )
                // Known source caps (Kuwo Standard, Bili/Qishui/YTM/
                // Spotify High) are not degradation: no fallback round.
                val degraded = PlaybackQualityHonesty.isDegraded(
                    track.id.sourceId.builtIn, quality, actual,
                )
                val nativeResult = nativeResolution(
                    native.url,
                    native.requestHeaders,
                    native.expiresAtEpochMs,
                    actual,
                    isPreview = false,
                )
                if (!degraded) {
                    PlaybackFallbackOutcome(nativeResult)
                } else {
                    // Rights-limited degradation counts as a membership
                    // failure for the MembershipOnly gate.
                    val fallback = resolveOutcome(
                        track,
                        quality,
                        membershipFailure = true,
                        deadlineMs = deadlineMs,
                    )
                    val candidate = fallback.resolution
                    // Unknown-actual candidate never beats a known tier.
                    val candidateBetter = candidate != null && !candidate.isPreview &&
                        candidate.matchVerified && actual != null &&
                        PlaybackQualityHonesty.candidateBeatsKnown(
                            candidate.actualQuality, actual,
                        )
                    if (candidateBetter) {
                        fallback
                    } else {
                        PlaybackFallbackOutcome(
                            nativeResult,
                            error = fallback.error,
                            reason = fallback.reason,
                        )
                    }
                }
            }
            is PlaybackResolution.Preview -> {
                val fallback = resolveOutcome(
                    track,
                    quality,
                    membershipFailure = true,
                    deadlineMs = deadlineMs,
                )
                val candidate = fallback.resolution
                if (candidate != null && !candidate.isPreview) {
                    fallback
                } else {
                    PlaybackFallbackOutcome(
                        nativeResolution(
                            native.url,
                            emptyMap(),
                            null,
                            actualQuality = null,
                            isPreview = true,
                            previewDurationMs = native.durationMs,
                        ),
                        error = fallback.error,
                        reason = fallback.reason ?: PlaybackFailureReason.Membership,
                    )
                }
            }
            PlaybackResolution.LoginRequired -> {
                val fallback = resolveOutcome(
                    track,
                    quality,
                    membershipFailure = false,
                    deadlineMs = deadlineMs,
                )
                if (fallback.resolution != null && !fallback.resolution.isPreview) {
                    fallback
                } else {
                    PlaybackFallbackOutcome(
                        fallback.resolution,
                        error = fallback.error,
                        reason = fallback.reason?.takeIf {
                            it == PlaybackFailureReason.ModeOff ||
                                it == PlaybackFailureReason.MembershipOnlyRestricted
                        } ?: PlaybackFailureReason.LoginRequired,
                    )
                }
            }
            PlaybackResolution.SubscriptionRequired ->
                membershipFallback(track, quality, PlaybackFailureReason.Membership, deadlineMs)
            PlaybackResolution.RegionRestricted ->
                membershipFallback(track, quality, PlaybackFailureReason.Region, deadlineMs)
            PlaybackResolution.CopyrightRestricted ->
                membershipFallback(track, quality, PlaybackFailureReason.Copyright, deadlineMs)
            is PlaybackResolution.Unavailable -> {
                val fallback = resolveOutcome(
                    track,
                    quality,
                    membershipFailure = false,
                    deadlineMs = deadlineMs,
                )
                if (fallback.resolution != null) {
                    fallback
                } else {
                    PlaybackFallbackOutcome(
                        null,
                        error = fallback.error,
                        reason = fallback.reason ?: PlaybackFailureReason.Unavailable,
                    )
                }
            }
        }
    }

    /**
     * Native transport failure entry point: network/offline errors enter
     * fallback in Smart mode, and the offline/network reason is preserved
     * (never collapsed to Unavailable-skip) when fallback also fails.
     */
    fun resolveNativeErrorOutcome(
        track: MusicTrack,
        quality: AudioQualityTier,
        error: Throwable,
        deadlineMs: Long = System.currentTimeMillis() + totalBudgetMs,
    ): PlaybackFallbackOutcome {
        val nativeReason = classifyPlaybackFailure(error)
        if (nativeReason != PlaybackFailureReason.Network &&
            nativeReason != PlaybackFailureReason.Offline &&
            nativeReason != PlaybackFailureReason.RateLimited &&
            nativeReason != PlaybackFailureReason.Timeout
        ) {
            return PlaybackFallbackOutcome(null, error = error, reason = nativeReason)
        }
        val fallback = resolveOutcome(
            track,
            quality,
            membershipFailure = false,
            deadlineMs = deadlineMs,
        )
        return if (fallback.resolution != null && !fallback.resolution.isPreview) {
            fallback
        } else {
            PlaybackFallbackOutcome(
                fallback.resolution,
                error = fallback.error ?: error,
                reason = fallback.reason?.takeIf {
                    it == PlaybackFailureReason.ModeOff ||
                        it == PlaybackFailureReason.MembershipOnlyRestricted
                } ?: nativeReason,
            )
        }
    }

    private fun membershipFallback(
        track: MusicTrack,
        quality: AudioQualityTier,
        nativeReason: PlaybackFailureReason,
        deadlineMs: Long,
    ): PlaybackFallbackOutcome {
        val fallback = resolveOutcome(
            track,
            quality,
            membershipFailure = true,
            deadlineMs = deadlineMs,
        )
        return if (fallback.resolution != null) {
            fallback
        } else {
            PlaybackFallbackOutcome(
                null,
                error = fallback.error,
                reason = fallback.reason?.takeIf {
                    it == PlaybackFailureReason.ModeOff ||
                        it == PlaybackFailureReason.Offline ||
                        it == PlaybackFailureReason.RateLimited
                } ?: nativeReason,
            )
        }
    }

    /**
     * Secondary (LX cross-platform) dedupe at chain level: the service
     * constructs a fresh LX resolver per call, so its own in-flight map
     * cannot dedupe across calls. A waiter that hits the deadline returns
     * without removing or cancelling the leader.
     */
    private fun resolveSecondaryDeduped(
        extra: PlaybackSecondaryResolver,
        track: MusicTrack,
        quality: AudioQualityTier,
        deadlineMs: Long,
    ): Result<ThirdPartyTrack?> {
        val key = "${track.id.sourceId.value}:${track.id.value}:${quality.name}"
        val future = CompletableFuture<ThirdPartyTrack?>()
        val existing = secondaryInFlight.putIfAbsent(key, future)
        if (existing != null) {
            val waitMs = (deadlineMs - System.currentTimeMillis()).coerceAtLeast(0L)
            return runCatching {
                try {
                    existing.get(waitMs, TimeUnit.MILLISECONDS)
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw interrupted
                }
                // TimeoutException propagates; the leader entry stays.
            }
        }
        return try {
            val resolved = if (extra is PlaybackDeadlineSecondaryResolver) {
                extra.resolve(track, quality, deadlineMs)
            } else {
                extra.resolve(track, quality)
            }
            future.complete(resolved)
            Result.success(resolved)
        } catch (error: Throwable) {
            future.completeExceptionally(error)
            Result.failure(error)
        } finally {
            secondaryInFlight.remove(key, future)
        }
    }

    private companion object {
        // 1.0.3: fast 5.5s + slow 12s sequential budgets.
        const val DefaultTotalBudgetMs = 20_000L
        const val FastStageBudgetMs = 5_500L
        const val CrossFirstBudgetMs = 9_000L
        const val ProbeBudgetMs = 2_500L

        val secondaryInFlight = ConcurrentHashMap<String, CompletableFuture<ThirdPartyTrack?>>()
    }
}
