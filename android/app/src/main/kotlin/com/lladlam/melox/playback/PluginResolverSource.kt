package com.lladlam.melox.playback

import android.util.Log
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.PlaybackResolution
import com.lladlam.melox.core.music.provider.MusicCapability
import com.lladlam.melox.core.plugin.PluginMusicProvider
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull as withTimeoutOrNullChannel
import kotlinx.coroutines.runBlocking

/**
 * Consent-copy hook: resolver plugins receive title/artists/album/duration/
 * source id, and every enabled resolver plugin is asked (in parallel) until
 * one returns a playable URL. Consent copy must cover this metadata scope.
 */
internal const val PluginResolverMetadataConsentNote: String =
    "Resolver 插件会收到当前歌曲的歌名、歌手、专辑、时长与来源标识；" +
        "所有已启用的 Resolver 插件会并行被询问，直到某个返回可播放地址。"

/**
 * Adapter for API-v1 plugins declaring the `resolver` capability. Never runs
 * for plugin-owned tracks. Opaque persistence extras are stripped first.
 * Plugins run in parallel inside one shared deadline, never serially 5 s
 * each; the single-busy worker's BUSY retry is bounded by that deadline via
 * coroutine cancellation. Previews are held by race/chain until every full
 * source fails, duration preserved.
 */
internal class PluginResolverSource(
    private val plugins: () -> List<PluginMusicProvider>,
    private val timeoutMs: Long = 5_000L,
) : ThirdPartySource {
    override fun resolve(track: MusicTrack, quality: AudioQualityTier): ThirdPartyTrack? =
        resolve(track, quality, System.currentTimeMillis() + timeoutMs)

    override fun resolve(
        track: MusicTrack,
        quality: AudioQualityTier,
        deadlineMs: Long,
    ): ThirdPartyTrack? {
        val pluginTrack = if (track.persistenceExtras == null) track
            else track.copy(persistenceExtras = null)
        val candidates = plugins()
            .filter { it.supports(MusicCapability.Resolver) }
            .sortedBy { it.sourceId.value }
        if (candidates.isEmpty()) return null
        val remainingMs = deadlineMs - System.currentTimeMillis()
        if (remainingMs <= 0L) return null

        // First playable wins; do not wait for slow plugins once one has
        // answered. Leaving the scope cancels the rest (incl. BUSY waits).
        val outcomes = mutableListOf<Pair<PluginMusicProvider, PlaybackResolution?>>()
        runCatching {
            runBlocking(Dispatchers.IO) {
                withTimeoutOrNullChannel(remainingMs + 250L) {
                coroutineScope {
                    val channel = Channel<Pair<PluginMusicProvider, PlaybackResolution?>>(
                        candidates.size)
                    val jobs = candidates.map { plugin ->
                        launch {
                            val resolution = runCatching {
                                plugin.resolveFallback(pluginTrack, quality)
                            }.onFailure { error ->
                                Log.w(TAG, "Resolver plugin ${plugin.sourceId.value} " +
                                    "failed: ${error.javaClass.simpleName}")
                            }.getOrNull()
                            channel.trySend(plugin to resolution)
                        }
                    }
                    val deadline = System.currentTimeMillis() + remainingMs
                    while (outcomes.size < candidates.size) {
                        val waitMs = deadline - System.currentTimeMillis()
                        if (waitMs <= 0L) break
                        val outcome = withTimeoutOrNullChannel(waitMs) { channel.receive() }
                            ?: break
                        outcomes += outcome
                        if (outcome.second is PlaybackResolution.Playable) break
                    }
                    // Cancel losers so the scope does not wait on them;
                    // BUSY waits are interruptible in the plugin runtime.
                    jobs.forEach { it.cancel() }
                }
                }
            }
        }

        var heldPreview: ThirdPartyTrack? = null
        var structuredFailure: PlaybackFailureReason? = null
        for ((plugin, resolution) in outcomes) {
            when (resolution) {
                is PlaybackResolution.Playable -> {
                    if (!resolution.url.startsWith("http://") &&
                        !resolution.url.startsWith("https://")) continue
                    val actual = bitrateProvenTier(resolution.bitrate, resolution.format)
                    Log.i(TAG, "Resolved song=${track.id.sourceId.value}:${track.id.value} " +
                        "via ${plugin.sourceId.value} requested=${quality.name} " +
                        "actual=${actual?.name ?: "unknown"}")
                    return ThirdPartyTrack(
                        url = resolution.url,
                        requestHeaders = sanitizePluginHeaders(
                            resolution.url, resolution.requestHeaders),
                        sourceLabel = "plugin:${plugin.sourceId.value.removePrefix("plugin:")}",
                        sourceQuality = quality.name,
                        // Self-reported actualQuality is not proof; only a
                        // reported bitrate (format-capped) proves a tier.
                        actualQuality = actual,
                        expiresAtEpochMs = minOf(
                            resolution.expiresAtEpochMs ?: Long.MAX_VALUE,
                            System.currentTimeMillis() + PLUGIN_URL_TTL_MS),
                    )
                }
                is PlaybackResolution.Preview -> {
                    // Preview type carries no headers/expires; preserve its
                    // duration and apply the same TTL cap as playable URLs.
                    if (heldPreview == null &&
                        (resolution.url.startsWith("http://") ||
                            resolution.url.startsWith("https://"))) {
                        heldPreview = ThirdPartyTrack(
                            url = resolution.url,
                            sourceLabel =
                                "plugin:${plugin.sourceId.value.removePrefix("plugin:")}",
                            sourceQuality = quality.name,
                            actualQuality = null,
                            expiresAtEpochMs =
                                System.currentTimeMillis() + PLUGIN_URL_TTL_MS,
                            isPreview = true,
                            previewDurationMs = resolution.durationMs,
                        )
                    }
                }
                PlaybackResolution.LoginRequired ->
                    structuredFailure = structuredFailure ?: PlaybackFailureReason.LoginRequired
                PlaybackResolution.SubscriptionRequired ->
                    structuredFailure = structuredFailure ?: PlaybackFailureReason.Membership
                PlaybackResolution.RegionRestricted ->
                    structuredFailure = structuredFailure ?: PlaybackFailureReason.Region
                PlaybackResolution.CopyrightRestricted ->
                    structuredFailure = structuredFailure ?: PlaybackFailureReason.Copyright
                else -> Unit
            }
        }
        if (heldPreview != null) return heldPreview
        structuredFailure?.let { throw PlaybackStructuredException(it) }
        return null
    }

    override val budgetMs: Long get() = timeoutMs

    override fun cacheIdentity(): String =
        plugins()
            .filter { it.supports(MusicCapability.Resolver) }
            .sortedBy { it.sourceId.value }
            .joinToString("|") { "${it.sourceId.value}@${it.manifest.version}" }
            .ifEmpty { "none" }

    internal companion object {
        const val TAG = "MeloXPluginResolver"

        /** Hard cap on caching/replaying a plugin media URL (10 min). */
        const val PLUGIN_URL_TTL_MS: Long = 10 * 60_000L

        // Final whitelist: these five standard headers, plus X-* headers
        // that are neither credential-shaped (see CredentialHeaderMarkers)
        // nor in ForbiddenHeaders. Authorization and credential X-*
        // (X-Api-Key, X-Auth-Token, X-*-Token, ...) never pass.
        private val AllowedHeaders = setOf(
            "referer", "cookie", "user-agent", "origin", "accept",
        )
        private val CredentialHeaderMarkers = listOf("token", "auth", "key", "secret")
        private val ForbiddenHeaders = setOf(
            "host", "connection", "content-length", "content-type",
            "transfer-encoding", "te", "trailer", "upgrade", "range",
            "proxy-authorization", "proxy-connection", "forwarded",
            "x-forwarded-for", "x-forwarded-host", "x-forwarded-proto",
            "x-real-ip", "x-host", "x-original-host",
        )
        private val HeaderName = Regex("[A-Za-z0-9-]{1,80}")

        /**
         * Whitelist for resolver/plugin/LX media headers reaching the player:
         * Referer/Cookie/User-Agent/Origin/Accept plus non-credential
         * `X-*` headers (minus spoofing/framing names). Authorization and
         * any `X-*` name containing token/auth/key/secret are dropped.
         * Values length/control-checked, duplicates collapse
         * case-insensitively, count capped. Cookie (the one credential
         * header allowed) is https-only here, and cross-host stripping on
         * redirects stays with SsrfGuard.stripCrossHostHeaders /
         * RestrictedHttpClient downstream.
         */
        fun sanitizePluginHeaders(
            url: String,
            headers: Map<String, String>,
        ): Map<String, String> {
            val https = url.startsWith("https://", ignoreCase = true)
            val sanitized = LinkedHashMap<String, String>()
            for ((rawName, rawValue) in headers) {
                if (sanitized.size >= 32) break
                val name = rawName.trim()
                if (!HeaderName.matches(name)) continue
                val lower = name.lowercase(Locale.ROOT)
                if (lower in ForbiddenHeaders) continue
                val customHeader = lower.startsWith("x-")
                if (lower !in AllowedHeaders && !customHeader) continue
                if (customHeader &&
                    CredentialHeaderMarkers.any { it in lower }) continue
                if (sanitized.keys.any { it.equals(name, ignoreCase = true) }) continue
                val value = rawValue.trim()
                if (value.isEmpty() || value.length > 4_096) continue
                if (value.any { it.code < 0x20 || it.code == 0x7f }) continue
                // Cookie is https-only; CrossHostSensitiveHeaders keeps
                // covering it (and any credential name that ever returns
                // to the whitelist) on cleartext URLs.
                if (!https && (lower == "cookie" ||
                        lower in com.lladlam.melox.core.network.SsrfGuard
                            .CrossHostSensitiveHeaders)) continue
                sanitized[name] = value
            }
            return sanitized
        }

        /**
         * Tier proven by reported/measured bitrate alone. Lossy caps at
         * High; above that only a lossless format proves Lossless (never
         * Hi-Res/Master from a self-report). A bitrate above the High
         * threshold with an unknown/lossy format still proves at least
         * High — returning unknown there discarded measured proof (LX
         * probe bytes over an extensionless CDN URL) and made a proven
         * stream unable to beat a degraded native tier.
         */
        fun bitrateProvenTier(bitrateBps: Int?, format: String?): AudioQualityTier? {
            val bitrate = bitrateBps?.takeIf { it > 0 } ?: return null
            return when {
                bitrate <= 160_000 -> AudioQualityTier.Standard
                bitrate <= 400_000 -> AudioQualityTier.High
                format?.trim()?.lowercase(Locale.ROOT)?.removePrefix(".") in
                    setOf("flac", "alac", "wav", "ape", "aiff") ->
                    AudioQualityTier.Lossless
                else -> AudioQualityTier.High
            }
        }
    }
}
