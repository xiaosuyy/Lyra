package com.lladlam.melox.playback

import android.content.Context
import androidx.media3.common.MediaItem
import org.json.JSONArray
import org.json.JSONObject

/**
 * Holds playlist candidates outside Media3 so the visible queue grows one
 * match at a time.
 *
 * Identity is per queue *entry* (entry-id extra, falling back to
 * mediaId + occurrence), not per mediaId: the same track twice in a
 * playlist is two candidates, and consuming/analysing one occurrence
 * never consumes the other. Legacy mediaId-based calls resolve to the
 * first matching occurrence.
 *
 * Analysis window: only a bounded window of upcoming candidates needs
 * BPM analysis at a time, but the window *rolls* — as candidates are
 * analysed, fail, or are consumed, later candidates enter the window
 * automatically. (Previously the first ~60 targets were fixed for the
 * whole generation and everything after them was never analysed.)
 *
 * Persistence: [saveState]/[restoreState] persist the candidate pool
 * (entry ids, consumed order, analyses, failures) so a cold start can
 * rebuild the pool against the restored queue; [restoreFromQueue] is
 * the bounded rebuild when no saved state exists. The pool is capped
 * at [MAX_CANDIDATES].
 */
object MeloXSmartQueueBuilder {
    data class AnalysisSummary(val bpm: Double, val confidence: Double)
    enum class MatchReason { CompatibleTempo, HighestConfidence }
    data class Match(
        val item: MediaItem,
        val analysis: AnalysisSummary,
        val tempoDistance: Double,
        val reason: MatchReason,
    )

    const val MAX_CANDIDATES = 2_000
    const val DEFAULT_ANALYSIS_WINDOW = 60
    /** Hard cap for endless/autoplay queue growth (see ModePreferences). */
    const val MAX_ENDLESS_QUEUE_ITEMS = MeloXPlaybackModePreferences.MAX_ENDLESS_QUEUE_ITEMS

    private const val PREFS = "melox_smart_queue"
    private const val KEY_STATE = "pool_state"
    private const val COMPATIBLE_TEMPO_DISTANCE_BPM = 8.0

    private val lock = Any()
    private var candidates = mutableListOf<MediaItem>()
    /** Entry keys aligned with [candidates]; stable as items are consumed. */
    private var candidateKeys = mutableListOf<String>()
    /** Entry keys in consumption order (selected item first). */
    private val consumedKeys = linkedSetOf<String>()
    private var lastConsumedItem: MediaItem? = null
    private val analyses = mutableMapOf<String, AnalysisSummary>()
    private val failedKeys = mutableSetOf<String>()
    /** Entry keys after the selected index: the ones that can still play. */
    private val futureKeys = mutableSetOf<String>()
    /** Explicitly seeded analysis targets (entry keys), e.g. the current track. */
    private val seededTargets = mutableSetOf<String>()
    /** Rolling window size; [Int.MAX_VALUE] = unlimited. */
    private var analysisWindow = DEFAULT_ANALYSIS_WINDOW
    private var generation = 0L

    /** Occurrence identity of a queue item. */
    fun keyOf(item: MediaItem): String =
        item.mediaMetadata.extras?.getString(PlaybackCommands.QUEUE_ENTRY_ID_KEY)
            ?.takeIf(String::isNotBlank)
            ?: "media:${item.mediaId}"

    private fun keysOf(items: List<MediaItem>): List<String> {
        val seen = mutableMapOf<String, Int>()
        return items.map { item ->
            val base = keyOf(item)
            val occurrence = seen.getOrDefault(base, 0)
            seen[base] = occurrence + 1
            if (occurrence == 0) base else "$base#$occurrence"
        }
    }

    fun begin(items: List<MediaItem>, selectedIndex: Int): MediaItem {
        val selected = items[selectedIndex.coerceIn(items.indices)]
        synchronized(lock) {
            generation += 1L
            val keys = keysOf(items)
            val selectedIdx = selectedIndex.coerceIn(items.indices)
            val kept = items.indices.filter { it != selectedIdx }.take(MAX_CANDIDATES)
            candidates = kept.map { items[it] }.toMutableList()
            candidateKeys = kept.map { keys[it] }.toMutableList()
            consumedKeys.clear()
            consumedKeys += keys[selectedIdx]
            lastConsumedItem = selected
            futureKeys.clear()
            keys.drop(selectedIdx + 1).forEach { futureKeys += it }
            analyses.clear()
            failedKeys.clear()
            seededTargets.clear()
            analysisWindow = DEFAULT_ANALYSIS_WINDOW
        }
        return selected
    }

    /**
     * Bounded rebuild after cold-start queue restore: everything up to
     * [currentIndex] counts as consumed, the rest is the candidate pool.
     * Existing analyses for surviving entries are kept.
     */
    fun restoreFromQueue(items: List<MediaItem>, currentIndex: Int) {
        if (items.isEmpty()) {
            reset()
            return
        }
        val current = currentIndex.coerceIn(items.indices)
        synchronized(lock) {
            generation += 1L
            val keys = keysOf(items)
            candidates = items.drop(current + 1).take(MAX_CANDIDATES).toMutableList()
            candidateKeys = keys.drop(current + 1).take(MAX_CANDIDATES).toMutableList()
            consumedKeys.clear()
            keys.take(current + 1).forEach { consumedKeys += it }
            lastConsumedItem = items[current]
            futureKeys.clear()
            keys.drop(current + 1).forEach { futureKeys += it }
            failedKeys.retainAll(keys.toSet())
            analyses.keys.retainAll(keys.toSet())
            seededTargets.clear()
        }
    }

    /** 最新入链的条目 id（消费顺序）。 */
    fun tailMediaId(): String? = synchronized(lock) { lastConsumedItem?.mediaId }

    fun tailEntryKey(): String? = synchronized(lock) { consumedKeys.lastOrNull() }

    fun snapshot(): CandidateSnapshot = synchronized(lock) {
        val remainingIndices = candidates.indices
            .filter { candidateKeys[it] !in consumedKeys }
        CandidateSnapshot(
            generation,
            remainingIndices.map { candidates[it] },
            remainingIndices.filter { candidateKeys[it] in futureKeys }
                .map { candidates[it] },
        )
    }

    private fun remainingLocked(): List<MediaItem> =
        candidates.filterIndexed { index, _ -> candidateKeys[index] !in consumedKeys }

    private fun occurrenceKeyLocked(item: MediaItem): String {
        val index = candidates.indexOfFirst { it === item }
        return if (index >= 0) candidateKeys[index] else keyOf(item)
    }

    /**
     * Seeds the analysis window. [mediaIds] are the initially targeted
     * tracks; their count becomes the rolling window size, so as they
     * are analysed/consumed, later candidates roll in instead of the
     * window being stuck on the first batch for the whole queue.
     * Pass an empty collection for "unlimited" (legacy behaviour).
     */
    fun setAnalysisTargets(expectedGeneration: Long, mediaIds: Collection<String>) =
        synchronized(lock) {
            if (generation != expectedGeneration) return@synchronized
            seededTargets.clear()
            mediaIds.forEach { mediaId ->
                // Candidate tracks seed by entry key; the current/source
                // track (not a candidate) seeds by media key.
                seededTargets += keyForMediaIdLocked(mediaId) ?: "media:$mediaId"
            }
            analysisWindow = if (mediaIds.isEmpty()) Int.MAX_VALUE
            else mediaIds.size.coerceAtLeast(1)
        }

    /** Explicit rolling-window size; negative = unlimited. */
    fun setAnalysisWindow(expectedGeneration: Long, windowSize: Int) = synchronized(lock) {
        if (generation == expectedGeneration) {
            analysisWindow = if (windowSize < 0) Int.MAX_VALUE else windowSize.coerceAtLeast(1)
        }
    }

    fun analysisWindowSize(): Int = synchronized(lock) { analysisWindow }

    /**
     * Entry keys currently inside the rolling analysis window: seeded
     * targets plus the earliest still-pending future candidates, up to
     * the window size. Recomputed on every call, which is what makes
     * the window roll as analysis/consumption progresses.
     */
    private fun windowKeysLocked(): Set<String> {
        if (analysisWindow == Int.MAX_VALUE) {
            return seededTargets + candidateKeys.toSet()
        }
        val pendingFuture = candidates.indices
            .filter { index ->
                val key = candidateKeys[index]
                key in futureKeys && key !in consumedKeys &&
                    key !in analyses && key !in failedKeys
            }
            .map { candidateKeys[it] }
        // Unresolved seeds (including the source track) occupy window
        // budget; each one that resolves lets one more candidate roll in.
        val unresolvedSeeds = seededTargets.count {
            it !in analyses && it !in failedKeys
        }
        val rollInBudget = (analysisWindow - unresolvedSeeds).coerceAtLeast(0)
        val rollIns = pendingFuture.filterNot { it in seededTargets }.take(rollInBudget)
        return seededTargets + rollIns
    }

    /** 该候选是否还需要「下载 + 算 BPM」：在滚动分析窗口内，且尚未成功、也没失败过。 */
    fun needsAnalysis(expectedGeneration: Long, mediaId: String): Boolean = synchronized(lock) {
        if (generation != expectedGeneration) return@synchronized false
        val key = keyForMediaIdLocked(mediaId) ?: "media:$mediaId"
        needsAnalysisLocked(key) || needsAnalysisLocked("media:$mediaId")
    }

    fun needsAnalysisForItem(expectedGeneration: Long, item: MediaItem): Boolean =
        synchronized(lock) {
            generation == expectedGeneration && needsAnalysisLocked(occurrenceKeyLocked(item))
        }

    private fun needsAnalysisLocked(key: String): Boolean =
        key in windowKeysLocked() && key !in analyses && key !in failedKeys &&
            // The selected/source track is "consumed" by definition but
            // still needs its BPM as the match source (media: seed).
            (key.startsWith("media:") || key !in consumedKeys)

    private fun keyForMediaIdLocked(mediaId: String): String? {
        val index = candidates.indices.firstOrNull { index ->
            candidates[index].mediaId == mediaId &&
                candidateKeys[index] !in consumedKeys
        } ?: candidates.indices.firstOrNull { candidates[it].mediaId == mediaId }
        return index?.let { candidateKeys[it] }
    }

    fun consume(expectedGeneration: Long, mediaId: String): MediaItem? = synchronized(lock) {
        if (generation != expectedGeneration) return@synchronized null
        val key = keyForMediaIdLocked(mediaId) ?: return@synchronized null
        consumeKeyLocked(key)
    }

    fun consumeEntry(expectedGeneration: Long, entryKey: String): MediaItem? =
        synchronized(lock) {
            if (generation != expectedGeneration) null else consumeKeyLocked(entryKey)
        }

    private fun consumeKeyLocked(key: String): MediaItem? {
        if (key in consumedKeys) return null
        val index = candidateKeys.indexOf(key)
        if (index < 0) return null
        consumedKeys += key
        candidateKeys.removeAt(index)
        return candidates.removeAt(index).also { lastConsumedItem = it }
    }

    /** Drops a candidate (queue delete). Returns true if it was in the pool. */
    fun removeCandidate(mediaId: String?, entryKey: String? = null): Boolean =
        synchronized(lock) {
            val key = entryKey ?: mediaId?.let { keyForMediaIdLocked(it) }
                ?: return@synchronized false
            val index = candidateKeys.indexOf(key)
            if (index < 0) return@synchronized false
            candidateKeys.removeAt(index)
            candidates.removeAt(index)
            futureKeys -= key
            seededTargets -= key
            true
        }

    fun recordAnalysis(expectedGeneration: Long, mediaId: String, analysis: MeloXAutoMixTrackAnalysis) =
        synchronized(lock) {
            if (generation != expectedGeneration) return@synchronized
            val summary = AnalysisSummary(analysis.bpm, analysis.confidence)
            keyForMediaIdLocked(mediaId)?.let { analyses[it] = summary }
            analyses["media:$mediaId"] = summary
        }

    fun recordAnalysisForItem(
        expectedGeneration: Long,
        item: MediaItem,
        analysis: MeloXAutoMixTrackAnalysis,
    ) = synchronized(lock) {
        if (generation == expectedGeneration) {
            analyses[occurrenceKeyLocked(item)] =
                AnalysisSummary(analysis.bpm, analysis.confidence)
        }
    }

    fun bestAnalyzedMatch(
        expectedGeneration: Long,
        sourceId: String,
    ): Match? = synchronized(lock) {
        if (generation != expectedGeneration) return@synchronized null
        val source = analyses["media:$sourceId"]
            ?: keyForMediaIdLocked(sourceId)?.let { analyses[it] }
            ?: lastConsumedItem?.takeIf { it.mediaId == sourceId }
                ?.let { analyses[keyOf(it)] }
        val sourceFailed = "media:$sourceId" in failedKeys ||
            keyForMediaIdLocked(sourceId)?.let { it in failedKeys } == true
        if (source == null && !sourceFailed) return@synchronized null
        val remainingIndices = candidates.indices.filter { index ->
            candidateKeys[index] !in consumedKeys && candidateKeys[index] !in failedKeys
        }
        val analyzed = remainingIndices.mapNotNull { index ->
            analyses[candidateKeys[index]]?.let { candidate ->
                Match(
                    item = candidates[index],
                    analysis = candidate,
                    tempoDistance = source?.let {
                        compatibleTempoDistance(it.bpm, candidate.bpm)
                    } ?: Double.POSITIVE_INFINITY,
                    reason = MatchReason.CompatibleTempo,
                )
            }
        }
        analyzed
            .asSequence()
            .filter { it.tempoDistance <= COMPATIBLE_TEMPO_DISTANCE_BPM }
            .minByOrNull { match ->
                match.tempoDistance + (1.0 - match.analysis.confidence) * 4.0
            }
            ?: run {
                // Highest-confidence fallback: once a full window has been
                // analysed with no compatible tempo, take the best of what
                // we have instead of waiting for the rolled-in candidates
                // (which may be far down the timeline) forever.
                val pendingInWindow = remainingIndices.count { index ->
                    candidateKeys[index] in windowKeysLocked() &&
                        candidateKeys[index] !in analyses
                }
                val windowExhausted = pendingInWindow == 0
                val fullWindowAnalyzed = analysisWindow != Int.MAX_VALUE &&
                    analyzed.size >= analysisWindow
                if (analyzed.isNotEmpty() && (windowExhausted || fullWindowAnalyzed)) {
                    analyzed.maxByOrNull { it.analysis.confidence }?.copy(
                        reason = MatchReason.HighestConfidence,
                    )
                } else null
            }
    }

    /** DJ tempo matching treats half-time and double-time estimates as equivalent. */
    internal fun compatibleTempoDistance(sourceBpm: Double, candidateBpm: Double): Double =
        listOf(candidateBpm * .5, candidateBpm, candidateBpm * 2.0)
            .minOf { adjusted -> kotlin.math.abs(sourceBpm - adjusted) }

    fun firstRemaining(expectedGeneration: Long): MediaItem? = synchronized(lock) {
        if (generation != expectedGeneration) return@synchronized null
        candidates.indices.firstOrNull { index ->
            candidateKeys[index] !in consumedKeys && candidateKeys[index] !in failedKeys
        }?.let { candidates[it] }
    }

    fun recordFailure(expectedGeneration: Long, mediaId: String) = synchronized(lock) {
        if (generation != expectedGeneration) return@synchronized
        keyForMediaIdLocked(mediaId)?.let { failedKeys += it }
        failedKeys += "media:$mediaId"
    }

    fun emergencyCandidate(expectedGeneration: Long): MediaItem? = synchronized(lock) {
        if (generation != expectedGeneration) return@synchronized null
        val remaining = candidates.indices.filter { index ->
            candidateKeys[index] !in consumedKeys && candidateKeys[index] !in failedKeys
        }
        remaining.filter { candidateKeys[it] in analyses }
            .maxByOrNull { analyses.getValue(candidateKeys[it]).confidence }
            ?.let { candidates[it] }
            ?: remaining.firstOrNull()?.let { candidates[it] }
    }

    fun remainingCount(): Int = synchronized(lock) { remainingLocked().size }

    /** Endless/autoplay additions allowed before trimming is required. */
    fun endlessAdditionAllowance(queueSize: Int, requested: Int): Int =
        MeloXPlaybackModePreferences.endlessAdditionAllowance(queueSize, requested)

    fun reset() = synchronized(lock) {
        generation += 1L
        candidates.clear()
        candidateKeys.clear()
        consumedKeys.clear()
        lastConsumedItem = null
        analyses.clear()
        failedKeys.clear()
        futureKeys.clear()
        seededTargets.clear()
        analysisWindow = DEFAULT_ANALYSIS_WINDOW
    }

    // ------------------------------------------------------------ persistence

    /**
     * Persists the pool state (not the items themselves — those live in
     * the queue archive). Bounded by [MAX_CANDIDATES].
     */
    fun saveState(context: Context) {
        val json = synchronized(lock) {
            JSONObject().apply {
                put("candidates", JSONArray(candidateKeys.take(MAX_CANDIDATES)))
                put("consumed", JSONArray(consumedKeys.toList()))
                put("future", JSONArray(futureKeys.toList()))
                put("failed", JSONArray(failedKeys.toList()))
                put("window", if (analysisWindow == Int.MAX_VALUE) -1 else analysisWindow)
                put("analyses", JSONObject().apply {
                    analyses.entries.take(MAX_CANDIDATES).forEach { (key, summary) ->
                        put(key, JSONArray().put(summary.bpm).put(summary.confidence))
                    }
                })
            }
        }
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_STATE, json.toString()).apply()
    }

    /**
     * Rebuilds the pool against [items] (the restored queue) from saved
     * state. Returns false when there is no usable state — the caller
     * should fall back to [restoreFromQueue].
     */
    fun restoreState(context: Context, items: List<MediaItem>, currentIndex: Int): Boolean {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_STATE, null) ?: return false
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        if (items.isEmpty()) return false
        val current = currentIndex.coerceIn(items.indices)
        synchronized(lock) {
            generation += 1L
            val keys = keysOf(items)
            val byKey = keys.zip(items).toMap()
            val savedCandidates = json.optJSONArray("candidates").toStringList()
            val matchedKeys = savedCandidates.filter { it in byKey }
                .take(MAX_CANDIDATES)
            candidates = matchedKeys.map { byKey.getValue(it) }.toMutableList()
            candidateKeys = matchedKeys.toMutableList()
            if (candidates.isEmpty()) {
                // Saved pool no longer matches this queue; bounded rebuild.
                candidates = items.drop(current + 1).take(MAX_CANDIDATES).toMutableList()
                candidateKeys = keys.drop(current + 1).take(MAX_CANDIDATES).toMutableList()
            }
            consumedKeys.clear()
            json.optJSONArray("consumed").toStringList()
                .filter { it in byKey }.forEach { consumedKeys += it }
            if (consumedKeys.isEmpty()) keys.take(current + 1).forEach { consumedKeys += it }
            lastConsumedItem = items[current]
            futureKeys.clear()
            json.optJSONArray("future").toStringList()
                .filter { it in byKey }.forEach { futureKeys += it }
            if (futureKeys.isEmpty()) keys.drop(current + 1).forEach { futureKeys += it }
            failedKeys.clear()
            json.optJSONArray("failed").toStringList().forEach { failedKeys += it }
            analyses.clear()
            json.optJSONObject("analyses")?.let { stored ->
                val names = stored.keys()
                while (names.hasNext()) {
                    val key = names.next()
                    val pair = stored.optJSONArray(key) ?: continue
                    if (pair.length() >= 2) {
                        analyses[key] = AnalysisSummary(pair.optDouble(0), pair.optDouble(1))
                    }
                }
            }
            seededTargets.clear()
            val window = json.optInt("window", DEFAULT_ANALYSIS_WINDOW)
            analysisWindow = if (window < 0) Int.MAX_VALUE else window.coerceAtLeast(1)
        }
        return true
    }

    fun clearSavedState(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_STATE).apply()
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { optString(it).takeIf(String::isNotBlank) }
    }
}

data class CandidateSnapshot(
    val generation: Long,
    /** 全部未消费的候选（含历史条目），保留旧语义。 */
    val items: List<MediaItem>,
    /** startIndex 之后、真正会轮到播放的候选——限额只作用于它。 */
    val futureItems: List<MediaItem>,
)
