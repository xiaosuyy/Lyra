package com.lladlam.melox.playback

import android.content.Context
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.PlaybackResolution
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import com.lladlam.melox.core.music.model.TrackAvailability
import com.lladlam.melox.core.music.provider.CatalogVerification
import com.lladlam.melox.core.music.provider.MusicProvider
import com.lladlam.melox.core.music.provider.MusicProviderRegistry
import com.lladlam.melox.core.music.provider.PlaybackCapability
import com.lladlam.melox.core.music.provider.SearchCapability
import com.lladlam.melox.core.music.provider.TrackAggregation
import com.lladlam.melox.core.provider.spotify.SpotifyTrackMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

object CrossProviderPlaybackPreferences {
    private const val PreferencesName = "melox_playback"
    private const val EnabledKey = "cross_provider_unavailable_fallback"

    fun enabled(context: Context): Boolean = context.applicationContext
        .getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
        .getBoolean(EnabledKey, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(EnabledKey, enabled)
            .apply()
    }
}

object CrossProviderPlaybackRuntime {
    private val sourceByNeteaseSong = ConcurrentHashMap<Long, MusicSource>()

    fun record(songId: Long, source: MusicSource) {
        sourceByNeteaseSong[songId] = source
    }

    fun sourceFor(songId: Long?): MusicSource? = songId?.let(sourceByNeteaseSong::get)

    fun clear(songId: Long? = null) {
        if (songId == null) sourceByNeteaseSong.clear() else sourceByNeteaseSong.remove(songId)
    }
}

/**
 * 跨平台兜底的顺序。
 *
 * B站 / YouTube Music 不依赖对方平台登录态（QQ、酷狗要 uin + musicKey），
 * 且覆盖大量上传音源，所以排在最前，保证「没登录任何国内平台」也有兜底；
 * Jellyfin 只有配置了自建服务器才会命中，放最后。
 */
private val FallbackOrder = listOf(
    "bilibili",
    "youtube_music",
    "netease",
    "qq_music",
    "kugou_lite",
    "qishui",
    "kuwo",
    "jellyfin",
)

/** 整条兜底链的总预算，超过就放弃并让播放器报错。 */
private const val FallbackTimeoutMs = 6_000L

internal data class CrossProviderFallbackRequest(
    val songId: Long,
    val title: String,
    val artist: String,
    val durationMs: Long?,
    val quality: AudioQualityTier,
    /** Source that just failed. It is skipped so we never retry the same provider. */
    val source: MusicSource = MusicSource.Netease,
    val resourceId: String = songId.toString(),
)

internal data class CrossProviderFallbackResult(
    val source: MusicSource,
    val resourceId: String,
    val url: String,
    val requestHeaders: Map<String, String>,
    val actualQuality: AudioQualityTier,
    val expiresAtEpochMs: Long?,
)

class CrossProviderPlaybackFallbackResolver(
    private val enabledProvider: () -> Boolean,
    private val registryProvider: () -> MusicProviderRegistry?,
    private val cacheIdentityProvider: () -> String = { "" },
    private val eventLogger: (String) -> Unit = {},
    /**
     * A single slow provider must not consume the whole fallback budget.
     * YouTube Music, for example, can take almost the complete 6 s budget to
     * fail; the next provider then resolves just as the outer timeout expires
     * and the successful URL is discarded.
     */
    private val perProviderTimeoutMs: Long = 2_000L,
) {
    fun cacheIdentity(): String = if (enabledProvider()) {
        "enabled:${FallbackOrder.joinToString(",")}:${FallbackTimeoutMs}:${cacheIdentityProvider()}"
    } else {
        "disabled"
    }

    internal fun resolve(request: CrossProviderFallbackRequest): CrossProviderFallbackResult? {
        if (!enabledProvider() || request.title.isBlank() || request.artist.isBlank()) {
            eventLogger("skipped song=${request.songId}: disabled or missing metadata")
            return null
        }
        val order = FallbackOrder.withIndex().associate { (index, source) -> source to index }
        val providers = registryProvider()?.providers.orEmpty()
            .filter(::isEligibleFallbackProvider)
            .filterNot { it.source == request.source }
            .sortedBy { order[it.source.storageValue] ?: Int.MAX_VALUE }
        if (providers.isEmpty()) {
            eventLogger("skipped song=${request.songId}: no eligible providers")
            return null
        }

        val artists = splitArtists(request.artist)
        val primaryArtist = artists.firstOrNull() ?: return null
        val sourceTrack = MusicTrack(
            id = MusicResourceId(request.source, request.resourceId),
            title = request.title,
            artists = artists.map { MusicArtistRef(name = it) },
            durationMs = request.durationMs?.takeIf { it > 0L },
            availability = TrackAvailability.Unavailable,
            providerMetadata = providerMetadata(request),
        )
        val query = "${request.title} $primaryArtist"

        return runBlocking(Dispatchers.IO) {
            val resolved = withTimeoutOrNull(FallbackTimeoutMs) {
                // Sequential by design: the configured order is the priority.
                // Searching every provider in parallel would let a lower-priority
                // source win on a tie and would waste mobile data.
                val providerTimeout = perProviderTimeoutMs.coerceAtLeast(1L)
                for (provider in providers) {
                    val search = provider as SearchCapability
                    val candidates = try {
                        withTimeoutOrNull(providerTimeout) {
                            search.searchSongs(query, page = 1, pageSize = 10).items
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        eventLogger(
                            "search ${provider.source.storageValue} failed: ${errorLabel(error)}",
                        )
                        continue
                    }
                    if (candidates == null) {
                        eventLogger(
                            "search ${provider.source.storageValue} timed out after ${providerTimeout}ms",
                        )
                        continue
                    }
                    eventLogger("search ${provider.source.storageValue}: ${candidates.size} candidates")
                    // 器乐/伴奏/翻唱/变速类投稿一律不参与跨源匹配：这些版本时长
                    // 往往和原曲一致，只靠标题/歌手/时长会被误判成原曲（用户反馈
                    // 「把伴奏当成歌曲」）。原曲标题本身带该词时不受影响。
                    val usableCandidates = candidates.filterNot {
                        hasUnexpectedArrangement(it.title, sourceTrack.title)
                    }
                    if (usableCandidates.size != candidates.size) {
                        eventLogger(
                            "filtered ${candidates.size - usableCandidates.size} arrangement candidates " +
                                "from ${provider.source.storageValue}",
                        )
                    }
                    val ranked: List<MusicTrack> = if (provider.source == MusicSource.Bilibili) {
                        // Bilibili titles are often uploader-formatted
                        // ("尽情享受吧！因为『今天不是明天』…"). Exact title
                        // matching rejects the official video, so use a
                        // contained-title plus uploader/duration gate.
                        rankBilibiliMatches(sourceTrack, usableCandidates)
                    } else {
                        SpotifyTrackMatcher.rank(sourceTrack, usableCandidates).let { matches ->
                            if (sourceTrack.durationMs != null) {
                                matches
                            } else {
                                // 没有时长时不能靠时长消歧，只接受歌手名单完全一致的结果。
                                matches.filter { artistSet(sourceTrack) == artistSet(it.candidate) }
                            }
                        }.map { it.candidate }
                    }
                    eventLogger("strict matches ${provider.source.storageValue} song=${request.songId}: ${ranked.size}")
                    if (ranked.isEmpty() && usableCandidates.isNotEmpty()) {
                        // 诊断：候选与源歌不匹配时打印前几个候选的关键字段，
                        // 对照 SpotifyTrackMatcher 规则（标题归一化/主歌手/时长±3s）定位差异。
                        eventLogger(
                            "strict miss ${provider.source.storageValue} source='${request.title}'/" +
                                "${request.artist}/${request.durationMs}ms candidates=" +
                                usableCandidates.take(5).joinToString { candidate ->
                                    "'" + candidate.title + "'/" +
                                        candidate.artists.joinToString("+") { it.name } +
                                        "/" + (candidate.durationMs ?: 0L) + "ms"
                                },
                        )
                    }
                    for (match in ranked) {
                        // 弱匹配（上传者≠歌手 / 时长差 >1.5s）先用上游目录核对一次真实
                        // 标题+时长，防止「标题像原曲、实际是伴奏/别的歌/剪辑」被当成原曲
                        // 播出去（也解释了「播放条信息和实际播放对不上」）。
                        // 强匹配直接放行；目录接口本身有磁盘缓存，重复校验 ≈ 0 网络。
                        val verifier = provider as? CatalogVerification
                        if (verifier != null && isWeakCatalogMatch(sourceTrack, match)) {
                            val verdict = runCatching {
                                verifier.verifyCatalogIdentity(
                                    match,
                                    request.title,
                                    request.artist,
                                    request.durationMs,
                                )
                            }.getOrNull()
                            eventLogger(
                                "catalog verify ${when (verdict) {
                                    true -> "passed"
                                    false -> "REJECTED"
                                    null -> "unavailable"
                                }} ${provider.source.storageValue} '${match.title.take(60)}'",
                            )
                            if (verdict == false) continue
                        }
                        val playback = provider as PlaybackCapability
                        val qualities = playbackQualityCandidates(request.quality)
                        var lastQuality: AudioQualityTier? = null
                        var lastResolution: PlaybackResolution? = null
                        val resolution = try {
                            // A provider may have no full URL at the requested
                            // lossless/master tier but still have a complete
                            // standard track. Try lower tiers before declaring
                            // the match unusable; previews are never accepted.
                            withTimeoutOrNull(providerTimeout * 2) {
                                for (candidateQuality in qualities) {
                                    lastQuality = candidateQuality
                                    val attempt = playback.resolvePlayback(match, candidateQuality)
                                    if (attempt is PlaybackResolution.Playable) {
                                        return@withTimeoutOrNull attempt
                                    }
                                    lastResolution = attempt
                                }
                                lastResolution
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Throwable) {
                            eventLogger(
                                "playback ${provider.source.storageValue} failed: ${errorLabel(error)}",
                            )
                            continue
                        }
                        if (resolution == null) {
                            eventLogger(
                                "playback ${provider.source.storageValue} timed out after ${providerTimeout * 2}ms",
                            )
                            continue
                        }
                        if (resolution is PlaybackResolution.Playable) {
                            eventLogger("resolved song=${request.songId} via ${provider.source.storageValue}")
                            return@withTimeoutOrNull CrossProviderFallbackResult(
                                source = provider.source,
                                resourceId = match.id.value,
                                url = resolution.url,
                                requestHeaders = resolution.requestHeaders,
                                actualQuality = resolution.actualQuality ?: resolution.requestedQuality,
                                expiresAtEpochMs = resolution.expiresAtEpochMs,
                            )
                        }
                        eventLogger(
                            "playback ${provider.source.storageValue} rejected: " +
                                resolution.javaClass.simpleName +
                                (lastQuality?.let { " at ${it.name}" } ?: ""),
                        )
                    }
                }
                null
            }
            if (resolved == null) eventLogger("unresolved or timed out song=${request.songId}")
            resolved
        }
    }

    private fun playbackQualityCandidates(requested: AudioQualityTier): List<AudioQualityTier> =
        when (requested) {
            AudioQualityTier.Standard -> listOf(AudioQualityTier.Standard)
            AudioQualityTier.High -> listOf(AudioQualityTier.High, AudioQualityTier.Standard)
            AudioQualityTier.Lossless -> listOf(
                AudioQualityTier.Lossless,
                AudioQualityTier.High,
                AudioQualityTier.Standard,
            )
            AudioQualityTier.HiResolution,
            AudioQualityTier.Immersive,
            AudioQualityTier.Master,
            -> listOf(requested, AudioQualityTier.High, AudioQualityTier.Standard)
        }.distinct()

    private fun errorLabel(error: Throwable): String {
        val detail = error.message
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.take(160)
            ?.takeIf(String::isNotBlank)
        return error.javaClass.simpleName + (detail?.let { ": $it" } ?: "")
    }

    private fun isEligibleFallbackProvider(provider: MusicProvider): Boolean =
        provider.sourceId.builtIn in EligibleSources && provider is SearchCapability && provider is PlaybackCapability

    private fun providerMetadata(request: CrossProviderFallbackRequest): ProviderTrackMetadata = when (request.source) {
        MusicSource.Netease -> ProviderTrackMetadata.Netease(request.songId)
        MusicSource.QQMusic -> ProviderTrackMetadata.QQMusic(request.resourceId)
        MusicSource.Kugou, MusicSource.KugouLite -> ProviderTrackMetadata.Kugou(request.resourceId)
        MusicSource.Kuwo -> ProviderTrackMetadata.Kuwo(request.songId)
        else -> ProviderTrackMetadata.Empty
    }

    private fun rankBilibiliMatches(
        source: MusicTrack,
        candidates: List<MusicTrack>,
    ): List<MusicTrack> {
        val titleKeys = bilibiliTitleKeys(source.title)
        if (titleKeys.isEmpty()) return emptyList()
        val sourceArtists = source.artists
            .map { TrackAggregation.normalizeArtist(it.name) }
            .filter(String::isNotBlank)
        return candidates.mapNotNull { candidate ->
            // 排除 B 站二创/变速/空灵/翻唱/DJ/伴奏/纯器乐等非原声版本
            // （若原曲标题本身带该词则放行）。
            if (hasUnexpectedArrangement(candidate.title, source.title)) return@mapNotNull null

            val candidateTitle = TrackAggregation.normalize(candidate.title)
            val titleMatches = titleKeys.any { key ->
                key.length >= 2 && candidateTitle.contains(key)
            }
            if (!titleMatches) return@mapNotNull null

            val candidateArtists = candidate.artists
                .map { TrackAggregation.normalizeArtist(it.name) }
                .filter(String::isNotBlank)
            val artistMatchesUploader = sourceArtists.any { sourceArtist ->
                candidateArtists.any { candidateArtist ->
                    candidateArtist == sourceArtist ||
                        candidateArtist.contains(sourceArtist) ||
                        sourceArtist.contains(candidateArtist)
                }
            }
            val artistMatchesTitle = sourceArtists.any { sourceArtist ->
                sourceArtist.length >= 2 && candidateTitle.contains(sourceArtist)
            }
            val durationDiff = if (source.durationMs != null && candidate.durationMs != null) {
                abs(source.durationMs - candidate.durationMs)
            } else {
                null
            }
            val durationMatches = durationDiff != null && durationDiff <= BilibiliDurationToleranceMs
            // 原曲提供时长时，必须同时满足时长误差约束，杜绝变速/剪辑版混入。
            val accepted = if (source.durationMs != null) {
                durationMatches && (artistMatchesUploader || artistMatchesTitle)
            } else {
                artistMatchesUploader
            }
            if (!accepted) return@mapNotNull null
            // 排序：上传者==歌手（最可信）> 标题里带歌手名 > 时长最接近原曲。
            // 之前时长权重只有 (5000-diff)/100，最多 50 分，经常被「标题带歌手名
            // 但其实是剪辑/片段」的投稿排在前面 —— 播到一半就断。现在时长差直接
            // 作为同档内的主排序键（越接近越靠前），优先挑整首歌的投稿。
            val score = (if (artistMatchesUploader) 1_000_000 else 0) +
                (if (artistMatchesTitle) 100_000 else 0) +
                (BilibiliDurationToleranceMs - (durationDiff ?: BilibiliDurationToleranceMs))
                    .coerceAtLeast(0L)
            candidate to score
        }.sortedByDescending { it.second }
            .map { it.first }
    }

    private fun bilibiliTitleKeys(value: String): Set<String> = buildList {
        add(value)
        for (delimiter in listOf('(', '（', '[', '【', '『')) {
            add(value.substringBefore(delimiter))
        }
    }.map(TrackAggregation::normalize)
        // 两字中文歌名（晴天/后来/遇见/演员…）很常见；旧门槛 >=3 会把它们直接
        // 从候选里剔除，导致「B 站明明有完整音频也判 0 匹配」。B 站分支还有
        // 歌手命中 + 时长 ±5s + 变体词（翻唱/伴奏/变速…）三重校验，2 个字安全。
        .filter { it.length >= 2 }
        .toSet()

    /**
     * 候选标题带「伴奏/器乐/翻唱/变速…」而原曲标题不带时，视为非原曲版本。
     *
     * 这类版本的时长常常与原曲一致（KTV 伴奏、钢琴版、消音版），只靠歌手与
     * 时长会被跨源匹配误判成原曲；用户反馈「把伴奏当成歌曲」即此原因。
     */
    private fun hasUnexpectedArrangement(candidateTitle: String, sourceTitle: String): Boolean {
        val candidate = candidateTitle.lowercase()
        val source = sourceTitle.lowercase()
        return BilibiliDerivativeTokens.any { token ->
            candidate.contains(token) && !source.contains(token)
        }
    }

    /**
     * 「强匹配」= 上传者/歌手名一致且时长差 ≤1.5s，可直接放行；其余都算弱匹配，
     * 需要先做一次上游目录核对（真实标题+时长）才允许播放。
     */
    private fun isWeakCatalogMatch(source: MusicTrack, candidate: MusicTrack): Boolean {
        val sourceArtists = source.artists
            .map { TrackAggregation.normalizeArtist(it.name) }
            .filter(String::isNotBlank)
        val candidateArtists = candidate.artists
            .map { TrackAggregation.normalizeArtist(it.name) }
            .filter(String::isNotBlank)
        val uploaderMatches = sourceArtists.any { sourceArtist ->
            candidateArtists.any { candidateArtist ->
                candidateArtist == sourceArtist ||
                    candidateArtist.contains(sourceArtist) ||
                    sourceArtist.contains(candidateArtist)
            }
        }
        val diff = if (source.durationMs != null && candidate.durationMs != null) {
            abs(source.durationMs - candidate.durationMs)
        } else {
            null
        }
        return !(uploaderMatches && diff != null && diff <= 1_500L)
    }

    private fun artistSet(track: MusicTrack): Set<String> = track.artists
        .map { TrackAggregation.normalizeArtist(it.name) }
        .filter(String::isNotBlank)
        .toSet()

    companion object {
        private const val BilibiliDurationToleranceMs = 5_000L

        private val BilibiliDerivativeTokens = listOf(
            "翻唱", "cover", "变速", "加速", "减速", "慢放", "快放",
            "0.75x", "0.8x", "0.85x", "0.9x", "1.1x", "1.2x", "1.25x", "1.5x",
            "speed up", "speedup", "sped up", "spedup", "nightcore", "slowed", "reverb",
            "空灵", "立体声", "环绕", "3d环绕", "8d",
            "伴奏", "消音", "纯音乐", "instrumental", "karaoke", "ktv",
            "dj", "remix", "串烧", "剪辑", "鬼畜", "ai翻唱", "ai版", "ai歌手",
            "live", "现场", "演唱会", "钢琴版", "吉他版", "唢呐", "二胡", "古筝", "八音盒",
            // 2026-11-29：兜底放宽两字歌名后，纯器乐/演奏/无 vocal 的投稿也会被当成
            // 原曲（用户反馈「把伴奏误当成歌曲」）。这里补齐常见的非人声/器乐标记；
            // 判据是「候选标题含该词且原曲标题不含」才排除，正常歌名里带这些词的
            // （比如歌名就叫《钢琴》）不会被误杀。
            "演奏", "器乐", "纯享", "无人声", "伴唱", "清唱", "哼唱",
            "钢琴", "吉他", "指弹", "钢琴曲", "吉他曲",
            "acapella", "acappella", "阿卡贝拉", "off vocal", "offvocal", "inst.",
            "女声版", "男声版", "童声版", "降调", "升调", "remix版", "混音版",
        )

        /**
         * Sources that can return a complete, directly playable audio URL.
         *
         * Public providers decide internally whether to use the signed-in session
         * or the anonymous endpoint; inclusion here never requires the user to be
         * logged in. Jellyfin is the exception: it only participates when the user
         * has configured their own server, and is ordered last.
         */
        val EligibleSources = setOf(
            MusicSource.Netease,
            MusicSource.QQMusic,
            MusicSource.KugouLite,
            MusicSource.Qishui,
            MusicSource.Kuwo,
            MusicSource.Bilibili,
            MusicSource.YouTubeMusic,
            MusicSource.Jellyfin,
        )

        internal fun splitArtists(value: String): List<String> = value
            .split(Regex("\\s*(?:/|、|，|,)\\s*"))
            .map(String::trim)
            .filter(String::isNotBlank)
    }
}
