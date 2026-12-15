package com.lladlam.melox.playback

import android.content.Context
import com.lladlam.melox.core.lyrics.MeloXLyricScript
import com.lladlam.melox.core.lyrics.MeloXLyricScriptConverter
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
* 跨平台兜底的顺序：官方音源在前，用户上传平台（B站）在后。
*
* 官方源的同曲匹配有结构化歌手/时长/ISRC 可核对，音质与完整性也可靠；
* B站投稿是上传者自报标题，最容易混入翻唱/伴奏/剪辑，只作官方全败后的
* 兜底。Jellyfin 只有配置了自建服务器才会命中，放最后。
*/
private val FallbackOrder = listOf(
"netease",
"qq_music",
"kugou_lite",
"qishui",
"kuwo",
"youtube_music",
"bilibili",
"jellyfin",
)

/** 跨平台段自身上限；全链 deadline 更紧时以 deadline 为准。 */
private const val FallbackTimeoutMs = 9_000L

/** 每家最多搜 3 页：同曲常被翻唱/伴奏挤到第 2-3 页，只搜第 1 页假阴性多。 */
private const val MaxSearchPages = 3
private const val SearchPageSize = 10
private const val MaxProviderSliceMs = 3_000L
/** Reserved for each later provider so Bilibili/Jellyfin still get a turn. */
private const val TailProviderReserveMs = 900L

internal data class CrossProviderFallbackRequest(
val songId: Long,
val title: String,
val artist: String,
val durationMs: Long?,
val quality: AudioQualityTier,
/** Source that just failed. It is skipped so we never retry the same provider. */
val source: MusicSource = MusicSource.Netease,
val resourceId: String = songId.toString(),
/** ISRC of the source recording when known; used to confirm/reject matches. */
val isrc: String? = null,
/** User-initiated play penetrates provider cooldown; prefetch does not. */
val manualPlay: Boolean = false,
)

internal data class CrossProviderFallbackResult(
val source: MusicSource,
val resourceId: String,
val url: String,
val requestHeaders: Map<String, String>,
val expiresAtEpochMs: Long?,
/**
* Provider-reported actual quality; null = unknown. This is the ONLY
* actual-quality field: the legacy non-null backfill (attempted tier
* echoed as measured) is deleted, so 128k can never display as Lossless.
*/
val reportedActualQuality: AudioQualityTier? = null,
/** Delivered bitrate/format when the provider reported them (honesty check). */
val bitrate: Int? = null,
val format: String? = null,
/** Original media bitrate (Jellyfin transcode cap), when known. */
val sourceBitrate: Int? = null,
/** True only for a known preview clip held back as a last resort. */
val isPreview: Boolean = false,
/** Preview clip length when the provider reported one; null = unknown. */
val previewDurationMs: Long? = null,
)

internal data class CrossProviderFallbackOutcome(
/** Verified full-audio result, or null. */
val result: CrossProviderFallbackResult?,
/** Preview clip found along the way; only usable after all full sources fail. */
val previewResult: CrossProviderFallbackResult? = null,
/** Structured failure reason (membership/region/copyright/login/network/…). */
val reason: PlaybackFailureReason? = null,
val error: Throwable? = null,
)

class CrossProviderPlaybackFallbackResolver(
private val enabledProvider: () -> Boolean,
private val registryProvider: () -> MusicProviderRegistry?,
private val cacheIdentityProvider: () -> String = { ""},
private val eventLogger: (String) -> Unit = {},
/**
* A single slow provider must not consume the whole fallback budget.
* YouTube Music, for example, can take almost the complete budget to
* fail; the next provider then resolves just as the outer timeout expires
* and the successful URL is discarded.
*/
private val perProviderTimeoutMs: Long = 2_000L,
) {
/** Fallback-mode gate as wired by the service/shop (mode!= Off). */
fun isEnabled(): Boolean = enabledProvider()

fun cacheIdentity(): String = if (enabledProvider()) {
"enabled:${FallbackOrder.joinToString(",")}:${FallbackTimeoutMs}:${cacheIdentityProvider()}"
} else {
"disabled"
}

internal fun resolve(request: CrossProviderFallbackRequest): CrossProviderFallbackResult? =
resolveOutcome(request).result

internal fun resolveOutcome(
request: CrossProviderFallbackRequest,
deadlineMs: Long = System.currentTimeMillis() + FallbackTimeoutMs,
): CrossProviderFallbackOutcome {
if (!enabledProvider()) {
eventLogger("skipped song=${request.songId}: fallback mode off")
return CrossProviderFallbackOutcome(null, reason = PlaybackFailureReason.ModeOff)
}
if (request.title.isBlank() || request.artist.isBlank()) {
eventLogger("skipped song=${request.songId}: missing metadata")
return CrossProviderFallbackOutcome(null, reason = PlaybackFailureReason.Unavailable)
}
val order = FallbackOrder.withIndex().associate { (index, source) -> source to index}
val allProviders = registryProvider()?.providers.orEmpty()
.filter(::isEligibleFallbackProvider)
.filterNot { it.source == request.source}
.sortedBy { order[it.source.storageValue]?: Int.MAX_VALUE}
if (allProviders.isEmpty()) {
eventLogger("skipped song=${request.songId}: no eligible providers")
return CrossProviderFallbackOutcome(null, reason = PlaybackFailureReason.Unavailable)
}
val now = System.currentTimeMillis()
val providers = if (request.manualPlay) {
allProviders
} else {
allProviders.filterNot { isCoolingDown(it.source, now)}
}
if (providers.isEmpty()) {
eventLogger("skipped song=${request.songId}: all providers cooling down")
return CrossProviderFallbackOutcome(null, reason = PlaybackFailureReason.RateLimited)
}

val artists = splitArtists(request.artist)
val primaryArtist = artists.firstOrNull()
?: return CrossProviderFallbackOutcome(null, reason = PlaybackFailureReason.Unavailable)
val sourceTrack = MusicTrack(
id = MusicResourceId(request.source, request.resourceId),
title = request.title,
artists = artists.map { MusicArtistRef(name = it)},
durationMs = request.durationMs?.takeIf { it > 0L},
availability = TrackAvailability.Unavailable,
providerMetadata = providerMetadata(request),
)
val query = "${CrossProviderTrackMatching.titleCore(request.title).ifBlank { request.title}} $primaryArtist"
val effectiveDeadlineMs = minOf(deadlineMs, System.currentTimeMillis() + FallbackTimeoutMs)
val remainingMs = effectiveDeadlineMs - System.currentTimeMillis()
if (remainingMs <= 0L) {
return CrossProviderFallbackOutcome(null, reason = PlaybackFailureReason.Timeout)
}

return runBlocking(Dispatchers.IO) {
var heldPreview: CrossProviderFallbackResult? = null
var lastReason: PlaybackFailureReason? = null
var lastError: Throwable? = null
val resolved = withTimeoutOrNull(remainingMs) {
// Sequential by design: the configured order is the priority.
// Searching every provider in parallel would let a lower-priority
// source win on a tie and would waste mobile data.
val providerTimeout = perProviderTimeoutMs.coerceAtLeast(1L)
for ((providerIndex, provider) in providers.withIndex()) {
val providersLeft = providers.size - providerIndex
val sliceMs = providerSliceMs(effectiveDeadlineMs, providersLeft)
if (sliceMs <= 0L) {
lastReason = lastReason?: PlaybackFailureReason.Timeout
break
}
val providerDeadlineMs = System.currentTimeMillis() + sliceMs
val ranked = searchAndRank(
provider = provider,
query = query,
sourceTrack = sourceTrack,
request = request,
providerDeadlineMs = providerDeadlineMs,
perPageBudgetMs = providerTimeout,
onFailure = { error ->
lastError = error
lastReason = classifyPlaybackFailure(error)
recordProviderFailure(provider.source, error)
},
)?: continue
eventLogger(
"strict matches ${provider.source.storageValue} song=${request.songId}: ${ranked.size}",
)
for (match in ranked) {
// 弱匹配（上传者≠歌手 / 时长差 >1.5s）先用上游目录核对一次真实
// 标题+时长，防止「标题像原曲、实际是伴奏/别的歌/剪辑」被当成原曲
// 播出去（也解释了「播放条信息和实际播放对不上」）。
// 强匹配直接放行；目录接口本身有磁盘缓存，重复校验 ≈ 0 网络。
val verifier = provider as? CatalogVerification
if (verifier!= null && isWeakCatalogMatch(sourceTrack, match)) {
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
val playbackBudgetMs = providerDeadlineMs - System.currentTimeMillis()
if (playbackBudgetMs <= 0L) {
lastReason = lastReason?: PlaybackFailureReason.Timeout
break
}
val outcome = resolveMatchPlayback(
provider = provider,
match = match,
request = request,
budgetMs = playbackBudgetMs,
)
when (outcome) {
is MatchPlayback.Full -> {
eventLogger(
"resolved song=${request.songId} via ${provider.source.storageValue}",
)
return@withTimeoutOrNull outcome.result
}
is MatchPlayback.Preview -> {
if (heldPreview == null) heldPreview = outcome.result
lastReason = lastReason?: PlaybackFailureReason.Membership
}
is MatchPlayback.Failed -> {
outcome.reason?.let { lastReason = it}
outcome.error?.let {
lastError = it
recordProviderFailure(provider.source, it)
}
}
}
}
}
null
}
if (resolved == null) {
eventLogger("unresolved or timed out song=${request.songId} reason=$lastReason")
}
CrossProviderFallbackOutcome(
result = resolved,
previewResult = heldPreview,
reason = if (resolved == null) {
lastReason?: PlaybackFailureReason.Unavailable
} else {
null
},
error = lastError,
)
}
}

/**
* Per-provider slice of the remaining chain deadline: later providers
* keep a share instead of the first slow provider eating everything.
*/
private fun providerSliceMs(deadlineMs: Long, providersLeft: Int): Long {
val remaining = deadlineMs - System.currentTimeMillis()
if (remaining <= 0L) return 0L
if (providersLeft <= 1) return remaining
// Priority order, but every later provider keeps a usable reserve:
// the old half-the-remainder rule starved the tail (Bilibili/Jellyfin
// last in order got whatever was left, usually nothing).
val reservedForTail = TailProviderReserveMs * (providersLeft - 1)
val fairShare = remaining / providersLeft
return minOf(MaxProviderSliceMs, maxOf(fairShare, remaining - reservedForTail))
.coerceIn(1L, remaining)
}

/** Search up to [MaxSearchPages] pages, ranking after each page. */
private suspend fun searchAndRank(
provider: MusicProvider,
query: String,
sourceTrack: MusicTrack,
request: CrossProviderFallbackRequest,
providerDeadlineMs: Long,
perPageBudgetMs: Long,
onFailure: (Throwable) -> Unit,
): List<MusicTrack>? {
val search = provider as SearchCapability
// Budget is per page, not shared across pages: a slow page 1 used to
// leave page 2/3 with ~0ms, so same-track-on-page-3 was a false miss.
// The provider slice deadline still bounds the whole search.
val searchDeadlineMs = providerDeadlineMs
val accumulated = LinkedHashMap<String, MusicTrack>()
var ranked: List<MusicTrack> = emptyList()
for (page in 1..MaxSearchPages) {
val pageBudgetMs = minOf(
perPageBudgetMs.coerceAtLeast(1L),
searchDeadlineMs - System.currentTimeMillis(),
)
if (pageBudgetMs <= 0L) break
val pageResult = try {
withTimeoutOrNull(pageBudgetMs) {
search.searchSongs(query, page = page, pageSize = SearchPageSize)
}
} catch (error: CancellationException) {
throw error
} catch (error: Throwable) {
eventLogger("search ${provider.source.storageValue} failed: ${errorLabel(error)}")
onFailure(error)
return null
}
if (pageResult == null) {
eventLogger("search ${provider.source.storageValue} page timed out after ${pageBudgetMs}ms")
return ranked.takeIf { it.isNotEmpty()}
}
pageResult.items.forEach { accumulated[it.id.value] = it}
val candidates = accumulated.values.toList()
eventLogger(
"search ${provider.source.storageValue} page=$page: ${candidates.size} candidates",
)
ranked = rankCandidates(provider, sourceTrack, candidates, request)
if (ranked.isNotEmpty()) break
if (pageResult.items.size < SearchPageSize ||!pageResult.hasMore) break
}
if (ranked.isEmpty() && accumulated.isNotEmpty()) {
eventLogger(
"strict miss ${provider.source.storageValue} source='${request.title}'/" +
"${request.artist}/${request.durationMs}ms candidates=" +
accumulated.values.take(5).joinToString { candidate ->
"'" + candidate.title + "'/" +
candidate.artists.joinToString("+") { it.name} +
"/" + (candidate.durationMs?: 0L) + "ms"
},
)
}
return ranked
}

private fun rankCandidates(
provider: MusicProvider,
sourceTrack: MusicTrack,
candidates: List<MusicTrack>,
request: CrossProviderFallbackRequest,
): List<MusicTrack> {
// Empty-duration / empty-artist candidates cannot be verified as the
// same recording and are rejected outright (uploads included).
val verifiable = candidates.filter { candidate ->
(candidate.durationMs?: 0L) > 0L &&
candidate.artists.any { it.name.isNotBlank()}
}
// 器乐/伴奏/翻唱/变速类一律不参与跨源匹配：这些版本时长往往和原曲
// 一致，只靠标题/歌手/时长会被误判成原曲。原曲标题本身带该词时不受影响。
val usable = verifiable.filterNot {
CrossProviderTrackMatching.hasUnexpectedVersion(it.title, sourceTrack.title)
}
if (usable.size!= candidates.size) {
eventLogger(
"filtered ${candidates.size - usable.size} unverifiable/version candidates " +
"from ${provider.source.storageValue}",
)
}
return if (provider.source == MusicSource.Bilibili) {
rankBilibiliMatches(sourceTrack, usable)
} else {
CrossProviderTrackMatching.rank(sourceTrack, usable, request.isrc)
}
}

private sealed interface MatchPlayback {
data class Full(val result: CrossProviderFallbackResult): MatchPlayback
data class Preview(val result: CrossProviderFallbackResult): MatchPlayback
data class Failed(
val reason: PlaybackFailureReason?,
val error: Throwable? = null,
): MatchPlayback
}

private suspend fun resolveMatchPlayback(
provider: MusicProvider,
match: MusicTrack,
request: CrossProviderFallbackRequest,
budgetMs: Long,
): MatchPlayback {
val playback = provider as PlaybackCapability
val qualities = playbackQualityCandidates(request.quality)
var preview: CrossProviderFallbackResult? = null
var lastReason: PlaybackFailureReason? = null
val completed = try {
// A provider may have no full URL at the requested lossless/master
// tier but still have a complete standard track. Try lower tiers
// before declaring the match unusable. A preview is held back,
// never accepted ahead of a full source.
withTimeoutOrNull(budgetMs) {
for (candidateQuality in qualities) {
when (val attempt = playback.resolvePlayback(match, candidateQuality)) {
is PlaybackResolution.Playable -> {
val expiry = attempt.expiresAtEpochMs
if (expiry != null && expiry <= System.currentTimeMillis()) {
// Already-expired signed URL: discard, never revive it with a
// fresh TTL and hand the player a dead link.
lastReason = PlaybackFailureReason.Unavailable
continue
}
return@withTimeoutOrNull MatchPlayback.Full(
CrossProviderFallbackResult(
source = provider.source,
resourceId = match.id.value,
url = attempt.url,
requestHeaders = attempt.requestHeaders,
expiresAtEpochMs = attempt.expiresAtEpochMs,
reportedActualQuality = attempt.actualQuality,
bitrate = attempt.bitrate,
format = attempt.format,
sourceBitrate = match.bestBitrate,
),
)
}
is PlaybackResolution.Preview -> {
if (preview == null) {
preview = CrossProviderFallbackResult(
source = provider.source,
resourceId = match.id.value,
url = attempt.url,
requestHeaders = emptyMap(),
expiresAtEpochMs = null,
reportedActualQuality = null,
isPreview = true,
previewDurationMs = attempt.durationMs,
)
}
lastReason = PlaybackFailureReason.Membership
}
PlaybackResolution.SubscriptionRequired ->
lastReason = PlaybackFailureReason.Membership
PlaybackResolution.RegionRestricted ->
lastReason = PlaybackFailureReason.Region
PlaybackResolution.CopyrightRestricted ->
lastReason = PlaybackFailureReason.Copyright
PlaybackResolution.LoginRequired ->
lastReason = PlaybackFailureReason.LoginRequired
is PlaybackResolution.Unavailable ->
lastReason = PlaybackFailureReason.Unavailable
}
// Membership/region/copyright/login do not change with a
// lower quality tier; only Unavailable/Preview may.
if (lastReason == PlaybackFailureReason.Membership ||
lastReason == PlaybackFailureReason.Region ||
lastReason == PlaybackFailureReason.Copyright ||
lastReason == PlaybackFailureReason.LoginRequired
) {
break
}
}
preview?.let { MatchPlayback.Preview(it)}
?: MatchPlayback.Failed(lastReason)
}
} catch (error: CancellationException) {
throw error
} catch (error: Throwable) {
eventLogger("playback ${provider.source.storageValue} failed: ${errorLabel(error)}")
return MatchPlayback.Failed(classifyPlaybackFailure(error), error)
}
if (completed == null) {
eventLogger("playback ${provider.source.storageValue} timed out after ${budgetMs}ms")
return preview?.let { MatchPlayback.Preview(it)}
?: MatchPlayback.Failed(PlaybackFailureReason.Timeout)
}
if (completed is MatchPlayback.Failed) {
eventLogger(
"playback ${provider.source.storageValue} rejected: ${completed.reason}",
)
}
return completed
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
return error.javaClass.simpleName + (detail?.let { ": $it"}?: "")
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
.flatMap { CrossProviderTrackMatching.artistKeys(it.name)}
.filter(String::isNotBlank)
.toSet()
return candidates.mapNotNull { candidate ->
if (CrossProviderTrackMatching.hasUnexpectedVersion(candidate.title, source.title)) {
return@mapNotNull null
}
val candidateTitle = CrossProviderTrackMatching.normalize(candidate.title)
val titleMatches = titleKeys.any { key ->
key.length >= 2 && candidateTitle.contains(key)
}
if (!titleMatches) return@mapNotNull null

val candidateArtists = candidate.artists
.flatMap { CrossProviderTrackMatching.artistKeys(it.name)}
.filter(String::isNotBlank)
.toSet()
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
val durationDiff = if (source.durationMs!= null && candidate.durationMs!= null) {
abs(source.durationMs - candidate.durationMs)
} else {
null
}
val durationMatches = durationDiff!= null && durationDiff <= BilibiliDurationToleranceMs
// 上传者就是歌手本人（官方投稿）+ 标题含歌名时，MV 片头/片尾可让
// 时长差到 15s；旧的 90s+标题包含放行了剪辑/串烧/现场长版。其余
// 情况必须同时满足 5s 时长约束。无源时长时只认上传者命中。
val accepted = when {
artistMatchesUploader && durationDiff!= null &&
durationDiff <= BilibiliOfficialDurationToleranceMs -> true
source.durationMs!= null ->
durationMatches && (artistMatchesUploader || artistMatchesTitle)
else -> artistMatchesUploader
}
if (!accepted) return@mapNotNull null
val score = (if (artistMatchesUploader) 1_000_000L else 0L) +
(if (artistMatchesTitle) 100_000L else 0L) +
(BilibiliDurationToleranceMs - (durationDiff?: BilibiliDurationToleranceMs))
.coerceAtLeast(0L)
candidate to score
}.sortedByDescending { it.second}
.map { it.first}
}

private fun bilibiliTitleKeys(value: String): Set<String> = buildList {
add(value)
add(CrossProviderTrackMatching.titleCore(value))
for (delimiter in listOf('(', '（', '[', '【', '『')) {
add(value.substringBefore(delimiter))
}
}.map(CrossProviderTrackMatching::normalize)
// 两字中文歌名（晴天/后来/遇见/演员…）很常见；旧门槛 >=3 会把它们直接
// 从候选里剔除，导致「B 站明明有完整音频也判 0 匹配」。B 站分支还有
// 歌手命中 + 时长 + 版本词三重校验，2 个字安全。
.filter { it.length >= 2}
.toSet()

/**
* 「强匹配」= 上传者/歌手名一致且时长差 ≤1.5s，可直接放行；其余都算弱匹配，
* 需要先做一次上游目录核对（真实标题+时长）才允许播放。
*/
private fun isWeakCatalogMatch(source: MusicTrack, candidate: MusicTrack): Boolean {
val sourceArtists = source.artists
.flatMap { CrossProviderTrackMatching.artistKeys(it.name)}
.filter(String::isNotBlank)
.toSet()
val candidateArtists = candidate.artists
.flatMap { CrossProviderTrackMatching.artistKeys(it.name)}
.filter(String::isNotBlank)
.toSet()
val uploaderMatches = sourceArtists.any { sourceArtist ->
candidateArtists.any { candidateArtist ->
candidateArtist == sourceArtist ||
candidateArtist.contains(sourceArtist) ||
sourceArtist.contains(candidateArtist)
}
}
val diff = if (source.durationMs!= null && candidate.durationMs!= null) {
abs(source.durationMs - candidate.durationMs)
} else {
null
}
return!(uploaderMatches && diff!= null && diff <= 1_500L)
}

private fun isCoolingDown(source: MusicSource, nowMs: Long): Boolean =
nowMs < (providerCooldownUntilMs[source.storageValue]?: 0L)

private fun recordProviderFailure(source: MusicSource, error: Throwable) {
when (classifyPlaybackFailure(error)) {
PlaybackFailureReason.RateLimited -> {
val backoffMs = ((error as? PlaybackRateLimitedException)?.retryAfterMs
?: DefaultRateLimitBackoffMs)
.coerceIn(MinRateLimitBackoffMs, MaxRateLimitBackoffMs)
providerCooldownUntilMs[source.storageValue] =
System.currentTimeMillis() + backoffMs
eventLogger("cooldown ${source.storageValue} ${backoffMs}ms after 429")
}
PlaybackFailureReason.Network,
PlaybackFailureReason.Offline,
-> {
// Deadline cancellation (Timeout) is our own budget expiring, not a
// transport failure: it must not cool the provider down.
val key = source.storageValue
val streak = transportStreak.merge(key, 1, Int::plus)?: 1
if (streak >= TransportFailureCooldownThreshold) {
transportStreak.remove(key)
providerCooldownUntilMs[key] =
System.currentTimeMillis() + TransportCooldownMs
eventLogger("cooldown $key after $streak transport failures")
}
}
// Business failures (membership/region/copyright/login/no-source)
// never cool a provider down and are never retried in a storm.
else -> transportStreak.remove(source.storageValue)
}
}

companion object {
private const val BilibiliDurationToleranceMs = 5_000L
private const val BilibiliOfficialDurationToleranceMs = 15_000L
private const val TransportFailureCooldownThreshold = 2
private const val TransportCooldownMs = 20_000L
private const val DefaultRateLimitBackoffMs = 30_000L
private const val MinRateLimitBackoffMs = 5_000L
private const val MaxRateLimitBackoffMs = 60_000L

// Process-wide: 429/transport cooldowns must survive resolver rebuilds.
private val providerCooldownUntilMs = ConcurrentHashMap<String, Long>()
private val transportStreak = ConcurrentHashMap<String, Int>()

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

internal fun splitArtists(value: String): List<String> =
CrossProviderTrackMatching.splitArtists(value)
}
}

/**
* Strict same-recording matching for cross-provider fallback.
*
* Normalization folds traditional→simplified Chinese, strips feat./bracket
* suffixes from titles, and splits singer lists on 、/&/,/feat separators.
* Version words (live/remix/伴奏/翻唱/…) reject a candidate only on a
* boundary (Latin word boundary, CJK separator/suffix boundary), so
* "Alive"/"Oliver"/"钢琴少女" are not false-killed.
* ISRC: only Spotify metadata carries one today and Spotify is not an
* eligible cross-provider candidate, so ISRC confirmation is NOT a
* promised matching signal; the check below only fires if a future
* provider populates candidate ISRC. Title/artist/duration decide.
*/
internal object CrossProviderTrackMatching {
private const val DurationToleranceMs = 5_000L

// Proper bracketed-group stripping. The old pattern only matched the
// closing bracket, so "(Live)"/"(feat. X)" survived into the title core
// and same-track cross-source matching missed en masse.
private val bracketGroup = Regex(
"""\([^()]*\)|\[[^\[\]]*\]|（[^（）]*）|【[^【】]*】|『[^『』]*』|「[^「」]*」""",
)
private val featTail = Regex(
"""(?i)\s*(?:feat\.?|ft\.?|featuring)\s+.*$""",
)
private val dashSuffix = Regex("""\s+[-–—]\s+.*$""")
private val punctuation = Regex("""[\p{Punct}\s]+""")
private val artistSeparators = Regex(
"""(?i)\s*(?:/|、|，|,|&|＆|;|；|(?<![a-z])(?:feat\.?|ft\.?|featuring|with)(?![a-z]))\s*""",
)

fun splitArtists(value: String): List<String> = value
.split(artistSeparators)
.map(String::trim)
.filter(String::isNotBlank)

/** Title with feat./bracket/dash-version suffixes removed, before folding. */
fun titleCore(value: String): String {
var core = value.trim()
// Iterate for nested brackets: "Song ((Live))" needs two passes.
repeat(3) {
val stripped = core.replace(bracketGroup, " ")
if (stripped == core) return@repeat
core = stripped
}
core = core.replace(featTail, "")
// "Song - Remastered 2011" / "Song - Live": drop the dash suffix only
// when it carries a version/feat marker, keep real title dashes.
val dash = dashSuffix.find(core)
if (dash!= null) {
val suffix = dash.value.lowercase()
if (VersionTokens.any { token -> containsToken(suffix, token)} ||
suffix.contains("remaster") || suffix.contains("feat")
) {
core = core.substring(0, dash.range.first)
}
}
return core.replace(Regex("""\s+"""), " ").trim()
}

/** Fold traditional→simplified, lowercase, drop punctuation/space. */
fun normalize(value: String): String =
foldToSimplified(value).lowercase().replace(punctuation, "")

fun normalizeTitle(value: String): String = normalize(titleCore(value))

/** Normalized keys for every singer in one artist string. */
fun artistKeys(value: String): List<String> = splitArtists(value)
.map { normalize(it)}
.filter(String::isNotBlank)
.distinct()

fun artistSet(track: MusicTrack): Set<String> =
track.artists.flatMap { artistKeys(it.name)}.toSet()

/**
* Candidate title carries a version marker the source title does not.
* Latin tokens match on word boundaries only ("Alive" ≠ live).
*/
fun hasUnexpectedVersion(candidateTitle: String, sourceTitle: String): Boolean {
val candidate = foldToSimplified(candidateTitle).lowercase()
val source = foldToSimplified(sourceTitle).lowercase()
return VersionTokens.any { token ->
containsToken(candidate, token) &&!containsToken(source, token)
}
}

private fun containsToken(text: String, token: String): Boolean {
val foldedToken = foldToSimplified(token).lowercase()
return if (foldedToken.all { it in 'a'..'z' || it in '0'..'9' || it == ' ' || it == '.'}) {
// Word-boundary match for Latin tokens: neighbours must not be
// Latin letters/digits, so Alive/Oliver/Demoiselle survive.
val pattern = Regex(
"(?<![a-z0-9])" + Regex.escape(foldedToken.trim()) + "(?![a-z0-9])",
)
pattern.containsMatchIn(text)
 } else {
// CJK version words need a boundary too: substring matching killed
// legit titles ("钢琴少女" contains 钢琴, "现场直播间" contains 现场).
// A token counts when neighbours are start/end, whitespace,
// punctuation/brackets, or a version suffix （版/曲/带） follows.
var index = text.indexOf(foldedToken)
while (index >= 0) {
val before = text.getOrNull(index - 1)
val after = text.getOrNull(index + foldedToken.length)
val beforeOk = before == null || before.isWhitespace() ||
before in "([（【『「《-–—·|/、,，:：;；_"
val afterOk = after == null || after.isWhitespace() ||
after in ")]）】』」》-–—·|/、,，:：;；_版曲带"
// Suffix form ("歌名翻唱"/"歌名钢琴版") has no left boundary;
// a strong right boundary alone still counts.
val strongAfter = after == null || after in ")]）】』」》版曲带"
if (afterOk && (beforeOk || strongAfter)) return true
index = text.indexOf(foldedToken, index + 1)
}
false
}
}

fun rank(
source: MusicTrack,
candidates: List<MusicTrack>,
sourceIsrc: String?,
): List<MusicTrack> {
val sourceTitle = normalizeTitle(source.title)
if (sourceTitle.isBlank()) return emptyList()
val sourceArtists = artistSet(source)
if (sourceArtists.isEmpty()) return emptyList()
val sourcePrimary = source.artists.firstOrNull()
?.let { artistKeys(it.name).firstOrNull()}
val normalizedSourceIsrc = sourceIsrc?.trim()?.uppercase()?.takeIf(String::isNotBlank)
return candidates.mapNotNull { candidate ->
if ((candidate.durationMs?: 0L) <= 0L) return@mapNotNull null
val candidateArtists = artistSet(candidate)
if (candidateArtists.isEmpty()) return@mapNotNull null
val candidateIsrc = (candidate.providerMetadata as? ProviderTrackMetadata.Spotify)
?.isrc?.trim()?.uppercase()?.takeIf(String::isNotBlank)
val isrcMatch = normalizedSourceIsrc!= null && candidateIsrc!= null &&
normalizedSourceIsrc == candidateIsrc
if (normalizedSourceIsrc!= null && candidateIsrc!= null &&!isrcMatch) {
return@mapNotNull null
}
val titleMatch = normalizeTitle(candidate.title) == sourceTitle
if (!titleMatch &&!isrcMatch) return@mapNotNull null
val candidatePrimary = candidate.artists.firstOrNull()
?.let { artistKeys(it.name).firstOrNull()}
val primaryMatch = sourcePrimary!= null &&
(sourcePrimary == candidatePrimary || sourcePrimary in candidateArtists)
if (!primaryMatch &&!isrcMatch) return@mapNotNull null
if (sourceArtists.intersect(candidateArtists).isEmpty() &&!isrcMatch) {
return@mapNotNull null
}
val durationDiff = if (source.durationMs!= null && candidate.durationMs!= null) {
abs(source.durationMs - candidate.durationMs)
} else {
null
}
if (durationDiff!= null && durationDiff > DurationToleranceMs &&!isrcMatch) {
return@mapNotNull null
}
if (source.durationMs == null &&!isrcMatch) {
// 没有源时长时不能靠时长消歧，只接受歌手名单完全一致的结果。
if (sourceArtists!= candidateArtists) return@mapNotNull null
}
val availabilityScore = when (candidate.availability) {
TrackAvailability.Playable -> 30
TrackAvailability.Unknown -> 10
TrackAvailability.PreviewOnly -> 0
else -> return@mapNotNull null
}
val score = (if (isrcMatch) 1_000 else 0) +
(if (titleMatch) 100 else 0) +
(if (sourceArtists == candidateArtists) 30 else 20) +
(if (sourcePrimary!= null && sourcePrimary == candidatePrimary) 10 else 0) +
availabilityScore +
(durationDiff?.let { (30 - it / 100L).coerceAtLeast(0L).toInt()}?: 0)
candidate to score
}.sortedByDescending { it.second}
.map { it.first}
}

private fun foldToSimplified(value: String): String {
val converted = runCatching {
MeloXLyricScriptConverter.convertText(value, MeloXLyricScript.Simplified)
}.getOrDefault(value)
if (converted!= value) return converted
// API < 29 has no Transliterator; fold the common title characters.
if (value.none { it in TraditionalFold}) return value
return buildString(value.length) {
for (char in value) append(TraditionalFold[char]?: char)
}
}

private val VersionTokens = listOf(
// Latin (word-boundary matched)
"live", "remix", "cover", "acoustic", "demo", "instrumental", "karaoke",
"nightcore", "sped up", "speed up", "slowed", "reverb", "dj",
"unplugged", "acapella", "acappella", "off vocal", "offvocal",
"0.75x", "0.8x", "0.85x", "0.9x", "1.1x", "1.2x", "1.25x", "1.5x", "8d",
// CJK (substring matched; exempt when the source title carries it too)
"翻唱", "变速", "倍速", "加速", "减速", "慢放", "快放", "空灵", "立体声",
"环绕", "伴奏", "消音", "纯音乐", "现场", "演唱会", "钢琴版", "吉他版",
"唢呐", "二胡", "古筝", "八音盒", "演奏", "器乐", "纯享", "无人声",
"伴唱", "清唱", "哼唱", "钢琴", "吉他", "指弹", "钢琴曲", "吉他曲",
"阿卡贝拉", "女声版", "男声版", "童声版", "降调", "升调", "混音版",
"串烧", "剪辑", "鬼畜", "不插电", "木吉他版",
)

private val TraditionalFold: Map<Char, Char> = mapOf(
'愛' to '爱', '國' to '国', '夢' to '梦', '風' to '风', '雲' to '云',
'樂' to '乐', '聲' to '声', '聽' to '听', '說' to '说', '話' to '话',
'時' to '时', '間' to '间', '裡' to '里', '這' to '这', '麼' to '么',
'為' to '为', '與' to '与', '對' to '对', '來' to '来', '過' to '过',
'還' to '还', '個' to '个', '們' to '们', '點' to '点', '開' to '开',
'關' to '关', '門' to '门', '見' to '见', '長' to '长', '遠' to '远',
'邊' to '边', '裡' to '里', '後' to '后', '麼' to '么', '麼' to '么',
'歡' to '欢', '傷' to '伤', '淚' to '泪', '憶' to '忆', '戀' to '恋',
'紅' to '红', '藍' to '蓝', '綠' to '绿', '黃' to '黄', '銀' to '银',
'鐵' to '铁', '飛' to '飞', '鳥' to '鸟', '魚' to '鱼', '馬' to '马',
'龍' to '龙', '鳳' to '凤', '靈' to '灵', '靜' to '静', '動' to '动',
'輕' to '轻', '重' to '重', '歡' to '欢', '憂' to '忧', '愁' to '愁',
'獨' to '独', '單' to '单', '雙' to '双', '誰' to '谁', '讓' to '让',
'給' to '给', '從' to '从', '到' to '到', '現' to '现', '實' to '实',
'真' to '真', '假' to '假', '錯' to '错', '對' to '对', '難' to '难',
'簡' to '简', '單' to '单', '複' to '复', '雜' to '杂', '亂' to '乱',
'離' to '离', '別' to '别', '歸' to '归', '鄉' to '乡', '城' to '城',
'鎮' to '镇', '島' to '岛', '海' to '海', '灣' to '湾', '橋' to '桥',
'燈' to '灯', '燭' to '烛', '煙' to '烟', '霧' to '雾', '雪' to '雪',
'雨' to '雨', '陽' to '阳', '陰' to '阴', '晴' to '晴', '圓' to '圆',
'滿' to '满', '缺' to '缺', '遙' to '遥', '遙' to '遥', '跡' to '迹',
'蹤' to '踪', '影' to '影', '響' to '响', '應' to '应', '該' to '该',
'願' to '愿', '望' to '望', '盼' to '盼', '等' to '等', '待' to '待',
'尋' to '寻', '找' to '找', '遇' to '遇', '見' to '见', '錯' to '错',
'過' to '过', '忘' to '忘', '記' to '记', '懷' to '怀', '念' to '念',
'鄉' to '乡', '愁' to '愁', '緒' to '绪', '緣' to '缘', '份' to '份',
'結' to '结', '束' to '束', '終' to '终', '始' to '始', '續' to '续',
'斷' to '断', '連' to '连', '繫' to '系', '牽' to '牵', '掛' to '挂',
'擔' to '担', '憂' to '忧', '慮' to '虑', '煩' to '烦', '惱' to '恼',
'樂' to '乐', '歡' to '欢', '喜' to '喜', '悅' to '悦', '興' to '兴',
'奮' to '奋', '鬥' to '斗', '爭' to '争', '戰' to '战', '勝' to '胜',
'敗' to '败', '輸' to '输', '贏' to '赢', '強' to '强', '弱' to '弱',
'剛' to '刚', '柔' to '柔', '堅' to '坚', '強' to '强', '軟' to '软',
'溫' to '温', '暖' to '暖', '涼' to '凉', '冷' to '冷', '熱' to '热',
'燒' to '烧', '燙' to '烫', '冰' to '冰', '凍' to '冻', '結' to '结',
)
}
