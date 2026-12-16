package com.lladlam.melox.playback

import android.content.Context
import android.util.Log
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.provider.lxuser.LxHttpQuota
import com.lladlam.melox.core.provider.lxuser.LxMusicUrlResult
import com.lladlam.melox.core.provider.lxuser.LxUserRuntime
import com.lladlam.melox.core.provider.lxuser.LxUserScript
import com.lladlam.melox.core.provider.lxuser.LxUserSourceStore
import com.lladlam.melox.core.provider.lxuser.buildLxMusicInfo
import com.lladlam.melox.core.provider.lxuser.isNeteaseCdnUrl
import com.lladlam.melox.core.provider.lxuser.sanitizeLxPlaybackHeaders
import com.lladlam.melox.core.provider.lxuser.upgradeKnownCdnToHttps
import com.lladlam.melox.core.lyrics.LrcLyricsParser
import com.lladlam.melox.core.lyrics.LyricFileParser
import com.lladlam.melox.core.lyrics.LyricsDocument
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.provider.MeloXMusicProviders
import com.lladlam.melox.core.music.provider.SearchCapability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal data class LxUserPlaybackResult(
    val sourceId: String,
    val url: String,
    val requestHeaders: Map<String, String> = emptyMap(),
    /** Quality identifier negotiated with the script (`master`, `hires`, ...). */
    val sourceQuality: String? = null,
    /**
     * Tier the script explicitly proved in its result (declared
     * quality/format/bitrate). Null = unknown; the requested tier is never
     * echoed back as actual.
     */
    val actualQuality: AudioQualityTier? = null,
    /** True when this resolver already probed [url] with [requestHeaders]; the race layer need not probe again. */
    val probed: Boolean = false,
    /** Conservative expiry for the signed URL; re-resolve after this instead of replaying a dead link. */
    val expiresAtEpochMs: Long? = null,
)

/** Resolves a song through locally installed LX Music user API scripts. */
class LxUserPlaybackResolver(
    context: Context,
) {
    private val appContext = context.applicationContext
    // Shared: download-shop rebuilds must not reset dedupe.
    private val inFlight = sharedInFlight

    fun cacheIdentity(): String = LxUserSourceStore.list(appContext).joinToString("|") { it.id }

    internal fun resolveArtwork(track: MusicTrack): String? {
        if (!lxMetadataAllowed()) return null
        return resolveAction(track, "pic")?.let { value ->
            when (value) {
                is String -> value
                is Map<*, *> -> sequenceOf("url", "picUrl", "artworkUrl")
                    .mapNotNull { value[it]?.toString() }.firstOrNull { it.startsWith("http") }
                else -> null
            }
        }?.takeIf { artwork ->
            // Script-supplied artwork is fetched later by the image loader;
            // only public internet hosts are acceptable.
            val guard = com.lladlam.melox.core.network.SsrfGuard
            guard.isAllowedResolvingUrl(artwork, com.lladlam.melox.core.network.SsrfGuard.Policy.PublicOnly)
        }
    }

    private fun lxMetadataAllowed(): Boolean =
        // Current-version consent, not just the legacy boolean: an
        // old-version acceptance must not keep sending metadata to LX
        // scripts (artwork/lyrics included) after the terms changed.
        PlaybackFallbackModeStore.thirdPartyConsentCurrent(appContext) &&
            PlaybackFallbackModeStore.read(appContext) == PlaybackFallbackMode.Smart

    internal fun resolveLyrics(track: MusicTrack): LyricsDocument? {
        // LX scripts receive title/artist: same consent + mode gate as
        // playback fallback. MembershipOnly promises metadata only leaves
        // on a membership failure, which lyrics is not, so only Smart runs.
        if (!lxMetadataAllowed()) return null
        val value = resolveAction(track, "lyric") ?: return null
        val data = (value as? Map<*, *>) ?: return (value as? String)?.let(LyricFileParser::parse)
        val lyric = data["lyric"]?.toString().orEmpty().ifBlank { data["lrc"]?.toString().orEmpty() }
        if (lyric.isBlank()) return null
        val rich = LyricFileParser.parse(lyric)
        if (rich.lines.any { it.syllables.isNotEmpty() } ||
            com.lladlam.melox.core.lyrics.LyricifyLyricsParser.isLines(lyric)) return rich
        return LrcLyricsParser.parse(
            lrc = lyric,
            translation = data["tlyric"]?.toString().orEmpty().ifBlank { data["translation"]?.toString().orEmpty() },
            romanization = data["rlyric"]?.toString().orEmpty().ifBlank { data["romalrc"]?.toString().orEmpty() },
        )
    }

    private fun resolveAction(track: MusicTrack, action: String): Any? {
        val sourceCode = when (track.id.sourceId.builtIn) {
            MusicSource.QQMusic -> "tx"
            MusicSource.Kugou,
            MusicSource.KugouLite,
            -> "kg"
            MusicSource.Kuwo -> "kw"
            MusicSource.Netease -> "wy"
            else -> return null
        }
        val song = buildLxMusicInfo(track, sourceCode, AudioQualityTier.Standard.toLxQuality())
        for (record in LxUserSourceStore.list(appContext)) {
            val script = LxUserSourceStore.script(appContext, record.id) ?: continue
            val result = runCatching {
                val runtime = LxUserRuntime.session(record.id, script)
                if (!runtime.supportsAction(sourceCode, action)) return@runCatching null
                runtime.callAction(action, song + mapOf(
                        "source" to sourceCode,
                        "type" to "128k",
                        "musicInfo" to song,
                    ))
            }.onFailure { error ->
                Log.w(TAG, "LX $action failed script=${record.id} detail=${error.safeLogMessage()}")
            }.getOrNull()
            if (result != null) return result
        }
        return null
    }

    internal fun resolve(
        songId: Long,
        title: String,
        artist: String,
        durationMs: Long?,
        quality: AudioQualityTier,
    ): LxUserPlaybackResult? {
        return resolve(
            MusicTrack(
                id = com.lladlam.melox.core.music.model.MusicResourceId(MusicSource.Netease, songId.toString()),
                title = title,
                artists = listOf(com.lladlam.melox.core.music.model.MusicArtistRef(name = artist)),
                durationMs = durationMs,
            ),
            quality,
        )
    }

    internal fun resolve(track: MusicTrack, quality: AudioQualityTier): LxUserPlaybackResult? =
        resolve(track, quality, crossSources = true)

    /**
     * @param crossSources false = 快速阶段：只查歌曲原平台，避免 5 个平台串行搜索
     *   把竞速预算耗光；true = 慢速阶段：允许跨平台查找（QQ VIP 歌常常只有
     *   网易云/酷我的同曲能出链接）。
     */
    internal fun resolve(
        track: MusicTrack,
        quality: AudioQualityTier,
        crossSources: Boolean,
        deadlineMs: Long = Long.MAX_VALUE,
    ): LxUserPlaybackResult? {
        if (track.id.sourceId.builtIn == null) return null
        // Direct callers (prefetch/secondary) must not bypass consent/mode;
        // MembershipOnly itself is the caller's membershipFailure call.
        if (!PlaybackFallbackModeStore.thirdPartyConsentCurrent(appContext) ||
            PlaybackFallbackModeStore.read(appContext) == PlaybackFallbackMode.Off) {
            return null
        }
        val requestKey = "${track.id.source.storageValue}:${track.id.value}:${quality.name}:cross=$crossSources:${cacheIdentity()}"
        val pending = java.util.concurrent.CompletableFuture<LxUserPlaybackResult?>()
        val existing = inFlight.putIfAbsent(requestKey, pending)
        if (existing != null) {
            // Waiter bounded by the caller's deadline too; timing out
            // here never removes/cancels the leader's entry.
            val waitMs = minOf(45_000L, deadlineMs - System.currentTimeMillis())
                .coerceAtLeast(0L)
            return runCatching {
                existing.get(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            }.getOrNull()
        }
        return try {
            val resolved = resolveUncached(track, quality, crossSources, deadlineMs)
            pending.complete(resolved)
            resolved
        } catch (error: Throwable) {
            pending.completeExceptionally(error)
            throw error
        } finally {
            inFlight.remove(requestKey, pending)
        }
    }

    private fun resolveUncached(
        track: MusicTrack,
        quality: AudioQualityTier,
        crossSources: Boolean,
        deadlineMs: Long = Long.MAX_VALUE,
    ): LxUserPlaybackResult? {
        val title = track.title
        val artist = track.artistText
        if (title.isBlank() || track.artists.none { it.name.isNotBlank() }) return null
        // Origin may have no LX code (Bilibili/Qishui/Apple/Jellyfin/…):
        // the fast stage then has nothing to ask, but the cross-platform
        // stage can still strict-match the track on an LX platform.
        // Returning null here made LX structurally unavailable for every
        // non-wy/tx/kg/kw track, even in the slow segment.
        val origin = lxSourceCode(track.id.source)
        if (!crossSources && origin == null) return null
        val supported = supportedLxSourceCodes()
        if (supported.isEmpty()) return null
        // The track's own platform is always first; all remaining LX platforms
        // are attempted with a strict cross-source lookup so every call gets a
        // real platform ID instead of a NetEase numeric id reused as `songmid`.
        val orderedSources = lxOrderedSourceCodes(origin, crossSources)
            .filter { it in supported }
        Log.d(
            TAG,
            "LX resolve start provider=${track.id.source.storageValue} id=${track.id.value.take(8)} " +
                "quality=${quality.toLxQuality()} sources=${orderedSources.joinToString(",")} " +
                "title=${title.take(40)} artist=${artist.take(40)}",
        )
        // One HTTP quota per script for the whole resolve: crossing to the
        // next platform must not reset a script's budget.
        val quotas = ConcurrentHashMap<String, LxHttpQuota>()
        for (code in orderedSources) {
            // Deadline: stop starting new platform attempts once the
            // caller's whole-chain budget is spent.
            if (System.currentTimeMillis() >= deadlineMs) break
            val candidate = trackForLxSource(track, code, deadlineMs) ?: continue
            resolveSourceCandidates(
                candidate, quality, listOf(code), crossSources, quotas, deadlineMs,
            )?.let { return it }
        }
        Log.i(TAG, "LX unresolved source=${track.id.source.storageValue} scripts=${LxUserSourceStore.list(appContext).size}")
        return null
    }

    private fun lxSourceCode(source: MusicSource): String? = when (source) {
        MusicSource.Netease -> "wy"
        MusicSource.QQMusic -> "tx"
        MusicSource.Kugou,
        MusicSource.KugouLite,
        -> "kg"
        MusicSource.Kuwo -> "kw"
        else -> null
    }

    /**
     * Strict cross-source ID lookup. The returned track must carry the target
     * provider's own resource ID; we never pass a title match's numeric id from
     * another platform to an LX script.
     */
    private fun trackForLxSource(track: MusicTrack, code: String, deadlineMs: Long): MusicTrack? {
        if (code == lxSourceCode(track.id.source)) return track
        // MeloX has no Migu provider, so there is no trustworthy Migu id to look up.
        if (code == "mg") return null
        val providerSource = when (code) {
            "wy" -> MusicSource.Netease
            "tx" -> MusicSource.QQMusic
            "kg" -> if (track.id.source == MusicSource.KugouLite) MusicSource.KugouLite else MusicSource.Kugou
            "kw" -> MusicSource.Kuwo
            else -> return null
        }
        val matched = searchMatchedProviderTrack(providerSource, track, deadlineMs) ?: return null
        // Reject a provider result that somehow escaped its own catalog identity.
        if (matched.id.source != providerSource) {
            Log.w(TAG, "LX cross-source match rejected code=$code idSource=${matched.id.source.storageValue}")
            return null
        }
        Log.i(
            TAG,
            "LX cross-source match ${track.id.source.storageValue}:${track.id.value.take(8)} -> " +
                "$code:${matched.id.value.take(8)}",
        )
        return matched
    }

    private fun supportedLxSourceCodes(): Set<String> {
        val supported = linkedSetOf<String>()
        for (record in LxUserSourceStore.list(appContext)) {
            val script = LxUserSourceStore.script(appContext, record.id) ?: continue
            val runtime = runCatching { LxUserRuntime.session(record.id, script) }.getOrNull() ?: continue
            val scriptSources = LX_ALL_SOURCES.filter { code ->
                runtime.supportsSource(code) && runtime.supportsAction(code, "musicUrl")
            }
            Log.i(TAG, "LX script ${record.id} supports=${scriptSources.joinToString(",").ifEmpty { "none" }}")
            supported += scriptSources
        }
        return supported
    }

    private fun resolveSourceCandidates(
        track: MusicTrack,
        quality: AudioQualityTier,
        sourceCodes: List<String>,
        crossSources: Boolean,
        quotas: ConcurrentHashMap<String, LxHttpQuota>,
        deadlineMs: Long = Long.MAX_VALUE,
    ): LxUserPlaybackResult? {
        val records = LxUserSourceStore.list(appContext)
        if (records.isEmpty()) return null
        val lxQuality = quality.toLxQuality()
        // 每个脚本单独一个 runtime，彼此无共享状态：并行试，避免 5 个脚本串行
        // 被竞速的全局预算半路掐断（实测串行时第 2 个之后都会 InterruptedException）。
        val executor = java.util.concurrent.Executors.newFixedThreadPool(minOf(records.size, 5)) { runnable ->
            Thread(runnable, "melox-lx-race").apply { isDaemon = true }
        }
        val completion = java.util.concurrent.ExecutorCompletionService<LxUserPlaybackResult?>(executor)
        return try {
            records.forEach { record ->
                completion.submit(java.util.concurrent.Callable {
                    resolveWithScript(
                        record, track, sourceCodes, lxQuality,
                        quotas.getOrPut(record.id) { LxHttpQuota() }, deadlineMs)
                })
            }
            val budget = if (crossSources) ScriptRaceFullBudgetMs else ScriptRaceFastBudgetMs
            // Script race shares the caller's deadline, never extends it.
            val deadline = minOf(System.currentTimeMillis() + budget, deadlineMs)
            repeat(records.size) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0L) return@repeat
                val completed = completion.poll(remaining, java.util.concurrent.TimeUnit.MILLISECONDS)
                    ?: return@repeat
                val resolved = runCatching { completed.get() }.getOrNull()
                if (resolved != null) return resolved
            }
            null
        } finally {
            // No interrupt: an abandoned script thread interrupted inside
            // the runtime closes the whole LX session. Script attempts
            // stop at deadlineMs between candidates and the action itself
            // is timeout-bounded; late results are discarded.
            executor.shutdown()
        }
    }

    /** 单个脚本的完整尝试（含多平台查找、多档位与死链探测）。 */
    private fun resolveWithScript(
        record: com.lladlam.melox.core.provider.lxuser.LxUserSourceRecord,
        track: MusicTrack,
        sourceCodes: List<String>,
        lxQuality: String,
        quota: LxHttpQuota,
        deadlineMs: Long = Long.MAX_VALUE,
    ): LxUserPlaybackResult? {
        val script = LxUserSourceStore.script(appContext, record.id) ?: return null
        var phase = "load"
        return runCatching {
            val runtime = LxUserRuntime.session(record.id, script)
            phase = "request"
            val usableCodes = sourceCodes.filter { code ->
                val ok = runtime.supportsSource(code) && runtime.supportsAction(code, "musicUrl")
                if (!ok) Log.i(TAG, "LX skip script=${record.id} code=$code unsupported")
                ok
            }
            if (usableCodes.isEmpty()) return@runCatching null
            // quota: one HTTP budget per script for the whole resolve,
            // shared across quality tiers AND platforms.
            // Lazy candidate sequence: tiers are negotiated and executed one
            // at a time and iteration stops at the first playable URL. The
            // old eager flatMap/mapNotNull executed every quality tier
            // (up to 8 script calls) even when the first already succeeded.
            val candidates = usableCodes.asSequence()
                .flatMap { source ->
                    lxQualityFallbacks(lxQuality).asSequence()
                        .map { requestedQuality -> source to runtime.qualityFor(source, requestedQuality) }
                }
                .distinct()
            for ((source, sourceQuality) in candidates) {
                // Never ask a script for more than the user requested, even
                // if it only declares higher tiers.
                val requestedIndex =
                    com.lladlam.melox.core.provider.lxuser.LX_QUALITY_ORDER.indexOf(lxQuality)
                val candidateIndex =
                    com.lladlam.melox.core.provider.lxuser.LX_QUALITY_ORDER.indexOf(sourceQuality)
                if (requestedIndex >= 0 && candidateIndex > requestedIndex) continue
                // Race abandoned / deadline spent: stop starting new
                // script calls instead of burning quota after the chain
                // already gave up.
                if (Thread.currentThread().isInterrupted ||
                    System.currentTimeMillis() >= deadlineMs
                ) return@runCatching null
                Log.d(TAG, "LX candidate script=${record.id} source=$source requested=$lxQuality actual=$sourceQuality")
                val candidateSong = buildLxMusicInfo(track, source, sourceQuality)
                val attempt = runCatching {
                    runtime.callMusicUrl(
                        candidateSong + mapOf(
                            "source" to source,
                            "type" to sourceQuality,
                            "musicInfo" to candidateSong,
                        ),
                        quota,
                    )
                }.onFailure {
                    Log.w(TAG, "LX candidate failed script=${record.id} source=$source quality=$sourceQuality detail=${it.safeLogMessage()}")
                }
                // A timeout closes/quarantines the runtime; further tiers
                // would only fail against the dead lane. Abort this script.
                attempt.exceptionOrNull()?.let { error ->
                    if (error is java.util.concurrent.TimeoutException ||
                        error is InterruptedException
                    ) throw error
                }
                val value = attempt.getOrNull() ?: continue
                val resolved = lxPlaybackResult(
                    record.id, source, sourceQuality, value, track.durationMs, deadlineMs,
                ) ?: continue
                return@runCatching resolved
            }
            throw IOException("LX 音乐源没有返回可播放链接")
        }.onSuccess {
            Log.i(TAG, "LX resolved source=${track.id.source.storageValue} script=${record.id}")
        }.onFailure { error ->
            Log.w(
                TAG,
                "LX failed source=${track.id.source.storageValue} script=${record.id} phase=$phase " +
                    "error=${error.javaClass.simpleName} detail=${error.safeLogMessage()}",
            )
        }.getOrNull()
    }

    /**
     * Validates one script answer: KuGou/Bilibili URLs upgrade to HTTPS,
     * script headers are allowlisted (Referer/Cookie/User-Agent only), a
     * default NetEase Referer is added only for NetEase CDN hosts, and the
     * URL is probed with those exact headers so the race layer can trust
     * [LxUserPlaybackResult.probed] instead of probing a second time.
     */
    private fun lxPlaybackResult(
        scriptId: String,
        source: String,
        sourceQuality: String,
        value: LxMusicUrlResult,
        durationMs: Long?,
        deadlineMs: Long = Long.MAX_VALUE,
    ): LxUserPlaybackResult? {
        val url = upgradeKnownCdnToHttps(value.url.trim(), source)
        val guard = com.lladlam.melox.core.network.SsrfGuard
        if (!guard.isAllowedLiteralUrl(url, com.lladlam.melox.core.network.SsrfGuard.Policy.PublicOnly)) {
            Log.w(TAG, "LX script=$scriptId returned non-public url, trying next candidate")
            return null
        }
        var headers = sanitizeLxPlaybackHeaders(value.headers, url)
        if ("Referer" !in headers && isNeteaseCdnUrl(url)) {
            headers = headers + ("Referer" to "https://music.163.com/")
        }
        val probeRemainingMs = deadlineMs - System.currentTimeMillis()
        if (probeRemainingMs <= 0L) return null
        val probe = PlaybackUrlProbe.probe(
            url, headers, timeoutMs = minOf(probeRemainingMs, 4_000L),
        )
        if (probe.verdict != PlaybackProbeVerdict.Playable) {
            // 这个脚本给的链接打不开：继续试下一个候选，而不是把死链交给播放器。
            Log.w(TAG, "LX script=$scriptId returned unreachable url, trying next candidate")
            return null
        }
        return LxUserPlaybackResult(
            sourceId = scriptId,
            url = url,
            requestHeaders = headers,
            sourceQuality = sourceQuality,
            // Script self-report alone is not proof; measured probe bytes
            // or a declared bitrate are.
            actualQuality = probeProvenTier(probe.totalBytes, durationMs, url)
                ?: lxDeclaredQualityTier(value),
            probed = true,
            expiresAtEpochMs = System.currentTimeMillis() + LxUrlTtlMs,
        )
    }

    private fun searchMatchedProviderTrack(
        source: MusicSource,
        target: MusicTrack,
        deadlineMs: Long,
    ): MusicTrack? {
        val provider = runCatching { MeloXMusicProviders.create(appContext)[source] }.getOrNull() ?: return null
        val search = provider as? SearchCapability ?: return null
        val queries = listOf(
            "${target.title} ${target.artistText.substringBefore(" /")}".trim(),
            target.title.trim(),
        ).filter(String::isNotBlank).distinct()
        for (query in queries) {
            // Search shares the caller's chain deadline: two 8s searches
            // per platform used to run long after the chain gave up,
            // burning provider quota in the background.
            val remainingMs = deadlineMs - System.currentTimeMillis()
            if (remainingMs <= 0L) return null
            val results = runCatching {
                runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(minOf(8_000L, remainingMs)) {
                        search.searchSongs(query, page = 1, pageSize = 20).items
                    }
                }
            }.getOrNull().orEmpty()
            val match = results
                .filter { isSafeLxPlaybackMatch(target.title, target.artistText, target.durationMs, it) }
                .maxByOrNull { candidate ->
                    val distance = kotlin.math.abs(
                        (candidate.durationMs ?: 0L) - (target.durationMs ?: candidate.durationMs ?: 0L),
                    )
                    -distance
                }
            if (match != null) return match
        }
        return null
    }

    private companion object {
        const val ScriptRaceFastBudgetMs = 4_000L
        const val ScriptRaceFullBudgetMs = 12_000L

        /** Signed script URLs are short-lived; 30 minutes is the conservative ceiling. */
        const val LxUrlTtlMs = 30 * 60_000L

        const val TAG = "MeloXThirdParty"
        val sharedInFlight =
            ConcurrentHashMap<String, java.util.concurrent.CompletableFuture<LxUserPlaybackResult?>>()
        val LX_ALL_SOURCES = lxOrderedSourceCodes(origin = null, crossSources = true)
    }
}

/**
 * LX platform order for one resolve: origin first (fast stage is
 * origin-only), then every other platform for the cross stage. A track
 * whose origin has no LX code (Bilibili/Qishui/…) gets all platforms in
 * the cross stage and none in the fast stage.
 */
internal fun lxOrderedSourceCodes(origin: String?, crossSources: Boolean): List<String> =
    if (!crossSources) {
        listOfNotNull(origin)
    } else {
        buildList {
            origin?.let(::add)
            addAll(listOf("kw", "kg", "tx", "wy", "mg").filter { it != origin })
        }
    }

/** Every LX quality at or below [requested], highest first. */
internal fun lxQualityFallbacks(requested: String): List<String> {
    val index = com.lladlam.melox.core.provider.lxuser.LX_QUALITY_ORDER.indexOf(requested)
    if (index < 0) return listOf(requested)
    return com.lladlam.melox.core.provider.lxuser.LX_QUALITY_ORDER
        .subList(0, index + 1)
        .asReversed()
}

private fun normalizeLxText(value: String): String = value
    .lowercase(Locale.ROOT)
    .replace(Regex("[\\s\\p{Punct}·•，。！？、（）()\\[\\]【】]"), "")

internal enum class LxTitleVersion { Original, Live, Dj, Remix, Instrumental }

internal data class LxTitleIdentity(
    val baseTitle: String,
    val version: LxTitleVersion,
    val versionLabel: String,
)

internal fun lxTitleIdentity(title: String): LxTitleIdentity {
    val normalized = title.lowercase(Locale.ROOT)
    val version = when {
        Regex("(?:^|[^a-z])dj(?:[^a-z]|$)|电音|舞曲").containsMatchIn(normalized) -> LxTitleVersion.Dj
        Regex("remix|重混|混音版").containsMatchIn(normalized) -> LxTitleVersion.Remix
        Regex("live|现场|演唱会|音乐节").containsMatchIn(normalized) -> LxTitleVersion.Live
        Regex("instrumental|伴奏|纯音乐|off vocal|karaoke").containsMatchIn(normalized) -> LxTitleVersion.Instrumental
        else -> LxTitleVersion.Original
    }
    val versionPattern = Regex(
        "(?i)(?:[（(【\\[]?\\s*(?:dj(?:\\s+version)?|[^）)】\\]]*remix|live|现场版?|演唱会版?|音乐节版?|instrumental|伴奏版?|纯音乐|off\\s*vocal|karaoke)\\s*[）)】\\]]?)",
    )
    val base = normalizeLxText(title.replace(versionPattern, ""))
    val label = normalizeLxText(title).removePrefix(base)
    return LxTitleIdentity(base, version, label)
}

/**
 * 跨平台兜底匹配的时长容差。
 *
 * 原版允许 2s（不同平台母带长度略有差异），版本曲（live/remix/伴奏）收紧到 1s，
 * 否则同一首歌的不同版本会被当成同一首。
 */
private const val ORIGINAL_VERSION_TOLERANCE_MS = 2_000L
private const val VERSION_TOLERANCE_MS = 1_000L

/** Playback-safe cross-provider match: title/version/artist first, duration last. */
internal fun isSafeLxPlaybackMatch(
    targetTitle: String,
    targetArtist: String,
    targetDurationMs: Long?,
    candidate: MusicTrack,
): Boolean {
    val target = lxTitleIdentity(withoutLxFeaturedArtist(targetTitle, targetArtist))
    val other = lxTitleIdentity(withoutLxFeaturedArtist(candidate.title, candidate.artistText))
    if (target.baseTitle.isBlank() || target.baseTitle != other.baseTitle) return false
    if (target.version != other.version) return false
    if (target.version != LxTitleVersion.Original && target.versionLabel != other.versionLabel) return false
    // A candidate with no real artist or no duration cannot be verified as
    // the same recording; reject instead of guessing.
    if (candidate.artists.none { it.name.isNotBlank() }) return false
    val candidateDurationMs = candidate.durationMs
    if (candidateDurationMs == null || candidateDurationMs <= 0L) return false
    val targetArtistKey = normalizeLxText(targetArtist.substringBefore(" /"))
    val candidateArtistKey = normalizeLxText(candidate.artistText)
    if (targetArtistKey.isBlank() || candidateArtistKey.isBlank()) return false
    if (!candidateArtistKey.contains(targetArtistKey) &&
        !targetArtistKey.contains(candidateArtistKey)
    ) return false
    if (targetDurationMs != null && targetDurationMs > 0L) {
        val candidateDuration = candidateDurationMs
        val tolerance = if (target.version == LxTitleVersion.Original) {
            ORIGINAL_VERSION_TOLERANCE_MS
        } else {
            VERSION_TOLERANCE_MS
        }
        if (kotlin.math.abs(targetDurationMs - candidateDuration) > tolerance) return false
    }
    return true
}

private fun withoutLxFeaturedArtist(title: String, artist: String): String {
    val suffix = Regex("(?i)\\s+(?:feat\\.?|ft\\.?)\\s*(.+?)\\s*$").find(title) ?: return title
    val featured = normalizeLxText(suffix.groupValues[1])
    if (featured.isBlank() || !normalizeLxText(artist).contains(featured)) return title
    return title.substring(0, suffix.range.first).trim()
}


internal fun AudioQualityTier.toLxQuality(): String = when (this) {
    AudioQualityTier.Standard -> "128k"
    AudioQualityTier.High -> "320k"
    AudioQualityTier.Lossless -> "flac"
    AudioQualityTier.HiResolution -> "hires"
    // HighDefinitionSurround/ImmersiveSurround share this tier; ask for the
    // higher LX name so qualityFor can still fall back to `atmos` when needed.
    AudioQualityTier.Immersive -> "atmos_plus"
    AudioQualityTier.Master -> "master"
}

/**
 * Tier from what the script explicitly declared in its result — a quality
 * name, a lossless format, or a bitrate. Anything else stays unknown (null)
 * rather than echoing the requested tier.
 */
internal fun lxDeclaredQualityTier(result: LxMusicUrlResult): AudioQualityTier? {
    // Declared quality/format names are self-reported and prove nothing
    // alone; only a declared bitrate (format-capped) proves a tier.
    val bitrate = result.declaredBitrateBps ?: return null
    return PluginResolverSource.bitrateProvenTier(
        bitrate.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        result.declaredFormat,
    )
}

internal fun lxQualityTier(quality: String?): AudioQualityTier? = when (quality) {
    "128k" -> AudioQualityTier.Standard
    "320k" -> AudioQualityTier.High
    "flac" -> AudioQualityTier.Lossless
    "flac24bit", "hires" -> AudioQualityTier.HiResolution
    "atmos", "atmos_plus" -> AudioQualityTier.Immersive
    "master" -> AudioQualityTier.Master
    else -> null
}

private fun Throwable.safeLogMessage(): String = message.orEmpty()
    .replace(Regex("https?://\\S+"), "<url>")
    .replace(Regex("(?i)(apikey|api_key|token|key)=([^&\\s]+)"), "$1=<redacted>")
    .replace('\n', ' ')
    .take(240)
    .ifBlank { "none" }
