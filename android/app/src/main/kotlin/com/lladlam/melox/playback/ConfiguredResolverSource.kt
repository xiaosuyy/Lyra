package com.lladlam.melox.playback

import android.content.Context
import android.util.Log
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.provider.lxuser.ChkszApiClient
import com.lladlam.melox.core.provider.thirdparty.ResolverApiClient
import com.lladlam.melox.core.provider.thirdparty.ResolverKind
import com.lladlam.melox.core.provider.thirdparty.ResolverSettingsStore
import com.lladlam.melox.core.provider.thirdparty.resolverQualityFallbacks
import com.lladlam.melox.core.provider.thirdparty.ResolverUrlTtlMs

/** The only adapter between the new API clients and upstream's fallback stage. */
internal class ConfiguredResolverSource(context: Context, private val kind: ResolverKind) : ThirdPartySource {
    private val app = context.applicationContext
    // Shared process-wide: the download shop rebuilds this source per
    // download, and cooldown/dedupe/cache must not reset with it.
    private val client = sharedClient
    private val chksz = sharedChksz(app)

    override fun resolve(track: MusicTrack, quality: AudioQualityTier): ThirdPartyTrack? =
        resolve(track, quality, System.currentTimeMillis() + budgetMs)

    override fun resolve(
        track: MusicTrack,
        quality: AudioQualityTier,
        deadlineMs: Long,
    ): ThirdPartyTrack? = resolve(track, quality, deadlineMs, manualPlay = false)

    override fun resolve(
        track: MusicTrack,
        quality: AudioQualityTier,
        deadlineMs: Long,
        manualPlay: Boolean,
    ): ThirdPartyTrack? {
        val settings = ResolverSettingsStore.read(app, kind)
        for (candidate in resolverQualityFallbacks(quality)) {
            if (System.currentTimeMillis() >= deadlineMs) break
            // Manual play penetrates this identity's 429/transport
            // cooldown; prefetch respects it.
            val outcome = client.resolveOutcome(
                settings, track, candidate, deadlineMs,
                penetrateCooldown = manualPlay,
            )
            outcome.url?.let { url ->
                // A server-reported clip far shorter than the track is a
                // preview even without an explicit flag (Meting trial URLs).
                val shortClip = outcome.previewDurationMs?.let { clip ->
                    clip in 1..45_000L && (track.durationMs ?: 0L) >= 90_000L
                } == true
                return ThirdPartyTrack(
                    url = url,
                    sourceLabel = kind.label,
                    // Requested-from-source tier only; actual stays unknown
                    // (null) instead of echoing the request as "lossless".
                    sourceQuality = candidate.name,
                    actualQuality = null,
                    expiresAtEpochMs = System.currentTimeMillis() + ResolverUrlTtlMs,
                    isPreview = outcome.isPreview || shortClip,
                    previewDurationMs = outcome.previewDurationMs,
                    // UNM resolves by NetEase song id (/match?id=), the
                    // same id-based trust as Meting/CHKSZ direct resolves.
                    // Marking it unverified made a user-configured UNM
                    // source structurally unable to ever win (held
                    // unverified results are never played or downloaded).
                    matchVerified = true,
                )
            }
            // 1.0.3 tried every tier, then the CHKSZ cross-source call.
            // Hard exits on 429/401/403/transport/cooldown killed that
            // cross-source chance; break out of the tier loop instead and
            // let the cross-source stage below run.
            if (outcome.httpStatus == 429 || outcome.coolingDown ||
                outcome.httpStatus == 401 || outcome.httpStatus == 403 ||
                outcome.transportFailure || (outcome.httpStatus ?: 0) >= 500
            ) break
        }
        if (kind == ResolverKind.Chksz && track.id.source == MusicSource.Netease) {
            chksz.resolveCrossSource(
                track.title,
                track.artistText,
                quality,
                durationMs = track.durationMs,
                penetrateCooldown = manualPlay,
                deadlineMs = maxOf(deadlineMs, System.currentTimeMillis() + 3_000L),
            )?.let { resolved ->
                return ThirdPartyTrack(
                    url = resolved.url,
                    requestHeaders = resolved.requestHeaders,
                    sourceLabel = kind.label,
                    sourceQuality = resolved.quality.name,
                    // CHKSZ does not prove the delivered tier; stays null.
                    actualQuality = resolved.actualQuality,
                    expiresAtEpochMs = resolved.expiresAtEpochMs,
                    // Strict only when title/version/artist AND duration
                    // (±3s) verified; a low-confidence match must not抢跑
                    // ahead of the strict cross-provider stage, so the
                    // chain holds it back until that stage has run.
                    matchVerified = resolved.strictMatch,
                    probed = resolved.probed,
                )
            }
        }
        return null
    }

    override fun cacheIdentity(): String = ResolverSettingsStore.read(app, kind).cacheIdentity()

    // Meting 服务端常态 4~9 秒，预算给足；CHKSZ/UNM 直出 JSON，3 秒足够。
    override val budgetMs: Long get() = if (kind == ResolverKind.Meting) 5_000L else 3_000L
}

/** Bounded API URL-cache policy stays separate from LX quality metadata. */
internal fun ThirdPartyTrack.configuredResolverExpiry(nowMs: Long = System.currentTimeMillis()): Long? =
    if (ResolverKind.entries.any { it.label == sourceLabel }) nowMs + ResolverUrlTtlMs else null

/** Keep LX result mapping unchanged, including its reported quality fields. */
internal fun withInstalledLxGuard(source: ThirdPartySource): ThirdPartySource = object : ThirdPartySource {
    override fun resolve(track: MusicTrack, quality: AudioQualityTier): ThirdPartyTrack? =
        if (source.cacheIdentity() == "lx:") null else source.resolve(track, quality)

    override fun resolve(
        track: MusicTrack,
        quality: AudioQualityTier,
        deadlineMs: Long,
    ): ThirdPartyTrack? =
        if (source.cacheIdentity() == "lx:") null else source.resolve(track, quality, deadlineMs)

    override fun resolve(
        track: MusicTrack,
        quality: AudioQualityTier,
        deadlineMs: Long,
        manualPlay: Boolean,
    ): ThirdPartyTrack? =
        if (source.cacheIdentity() == "lx:") {
            null
        } else {
            source.resolve(track, quality, deadlineMs, manualPlay)
        }

    override fun cacheIdentity(): String = source.cacheIdentity()

    override val budgetMs: Long get() = source.budgetMs
}

private val sharedClient = ResolverApiClient(report = { Log.i("MeloXResolvers", it) })

@Volatile
private var sharedChkszInstance: ChkszApiClient? = null

private fun sharedChksz(app: Context): ChkszApiClient =
    sharedChkszInstance ?: synchronized(ConfiguredResolverSource::class.java) {
        sharedChkszInstance ?: ChkszApiClient(
            apiKeyProvider = { ResolverSettingsStore.read(app, ResolverKind.Chksz).credential },
            baseUrlProvider = { ResolverSettingsStore.read(app, ResolverKind.Chksz).endpoint },
        ).also { sharedChkszInstance = it }
    }
