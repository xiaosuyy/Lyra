package com.lladlam.melox.playback

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Fills the playback cache for caller-specified items and materializes the
 * same bytes for native analysis.
 *
 * Prefetch contract:
 *  - Only items the caller passes are fetched. This class never walks the
 *    queue itself; the service decides what the real next track is (shuffle,
 *    repeat, smart queue) and passes exactly that.
 *  - Every [CacheWriter] is held in a registry, so [cancel]/[cancelPrefetch]
 *    actually stop the blocking download instead of merely cancelling the
 *    coroutine that is stuck inside `CacheWriter.cache()`.
 *  - Per-item and per-batch byte caps bound hi-res prefetch; local/downloaded
 *    items and (unless opted in) metered networks are skipped.
 *  - Cache keys are computed exactly the way CacheDataSource computes them
 *    (explicit customCacheKey verbatim, otherwise [cacheKeyFactory]), so
 *    [remove] deletes the entry that was actually written, suffix included.
 *    The service must pass the same factory it installs on CacheDataSource.
 */
@OptIn(UnstableApi::class)
internal class MeloXMediaPrefetcher(
    private val analysisDirectory: File,
    /**
     * Playback routing factory (cache + preview/degraded bypass), not a
     * bare CacheDataSource: materialize() reads must not pin preview or
     * degraded bytes into the shared cache either.
     */
    private val dataSourceFactory: androidx.media3.datasource.DataSource.Factory,
    /**
     * CacheDataSource factory for [CacheWriter] (which requires the
     * concrete type, not the routing DataSource wrapper above).
     * Preview/degraded/downloaded items are already skipped before the
     * writer is created, so writing through the cache directly here
     * cannot pin bypass bytes.
     */
    private val cacheDataSourceFactory:
        androidx.media3.datasource.cache.CacheDataSource.Factory,
    private val cache: SimpleCache,
    /**
     * Mirrors the CacheDataSource cache-key factory. Default (bare URI) only
     * matches playback if the service also uses bare-URI keys; when the
     * service appends account/config identity, it MUST pass the same lambda
     * here or prefetched bytes land under a key playback never reads.
     */
    private val cacheKeyFactory: (DataSpec) -> String = { spec -> spec.key ?: spec.uri.toString() },
    /** True when the active network is metered. See MeloXMediaCache.isMetered. */
    private val isMetered: () -> Boolean = { false },
    /** User opt-in for metered prefetch. See MeloXMediaCache.allowMeteredPrefetch. */
    private val allowMeteredPrefetch: () -> Boolean = { false },
    /** True when the item is already downloaded locally (resolved-file check
     *  only the service/download stores can answer for placeholder URIs). */
    private val isDownloaded: (MediaItem) -> Boolean = { false },
    /**
     * AutoMix/smart-queue opt-in gate for analysis materialization. Default
     * true preserves legacy behaviour until the service wires
     * `MeloXAudioAnalysisPreferences.analysisOptedIn(context)`.
     */
    private val analysisOptedIn: () -> Boolean = { true },
    /**
     * True when resolving [MediaItem] yields only a preview clip or a
     * degraded tier. CacheWriter would otherwise pin those bytes under
     * the full-track key; such items are skipped, never cached.
     */
    private val previewOrDegradedProvider: (MediaItem) -> Boolean = { false },
) {
    enum class PrefetchResult {
        Cached,
        SkippedLocal,
        SkippedDownloaded,
        SkippedMetered,
        SkippedPreviewOrDegraded,
        SkippedByteCap,
        Cancelled,
        Failed,
    }

    /** Why bytes are being materialized; only [Analysis] is opt-in gated. */
    enum class MaterializePurpose {
        /** Background AutoMix/smart analysis: gated by [analysisOptedIn]. */
        Analysis,
        /** User explicitly asked (e.g. analyze-this-playlist): never gated. */
        ExplicitUserRequest,
        /** Another opted-in feature (e.g. AutoSync lyrics): gated by that
         *  feature's own switch, not by the AutoMix switch. */
        OtherFeature,
    }

    /** Why bytes are being cached; decides cancel + metered treatment. */
    enum class CachePurpose {
        /** Queue prefetch: cancelled by [cancelPrefetch], metered-gated. */
        Prefetch,
        /** Analysis fill: survives [cancelPrefetch], still metered-gated
         *  (local/downloaded bytes never reach the gate). */
        Analysis,
        /** Explicit user request: survives [cancelPrefetch], never
         *  metered-blocked. */
        ExplicitUserRequest,
    }

    class AnalysisNotOptedInException : MeloXAnalysisNotOptedInException()

    /** Background analysis would spend metered data; retry on unmetered. */
    class MeteredNetworkException : MeloXAnalysisNotOptedInException()

    class AnalysisTooLargeException(val maxBytes: Long) :
        IllegalStateException("Analysis source exceeds $maxBytes byte cap; not materializing")

    private data class ActiveWriter(val key: String, val prefetch: Boolean)

    private val activeWriters = ConcurrentHashMap<CacheWriter, ActiveWriter>()

    /** Bumped by cancel()/cancelPrefetch(); batches captured under an older
     *  generation stop instead of starting their next item. New calls capture
     *  the new generation and proceed normally. Kept separate so cancelling
     *  queue prefetch never aborts an analysis fill (and vice versa). */
    private val prefetchGeneration = AtomicLong(0L)
    private val allGeneration = AtomicLong(0L)

    private data class Generations(val prefetch: Long, val all: Long)

    private fun generations() = Generations(prefetchGeneration.get(), allGeneration.get())

    private fun isStale(captured: Generations, prefetch: Boolean): Boolean =
        allGeneration.get() != captured.all ||
            (prefetch && prefetchGeneration.get() != captured.prefetch)

    init {
        analysisDirectory.mkdirs()
    }

    /**
     * Caches up to [maxBytes] of [mediaItem] (blocking; call on IO).
     * [Long.MAX_VALUE] means uncapped and should be reserved for explicit
     * analysis fills, never for queue prefetch. IO failures still throw,
     * except a failure caused by [cancel], which reports [PrefetchResult.Cancelled].
     */
    fun cache(
        mediaItem: MediaItem,
        maxBytes: Long = DEFAULT_MAX_PREFETCH_BYTES,
        previewOrDegraded: Boolean = false,
        isPrefetch: Boolean = true,
        purpose: CachePurpose =
            if (isPrefetch) CachePurpose.Prefetch else CachePurpose.Analysis,
    ): PrefetchResult = cacheInternal(
        mediaItem = mediaItem,
        maxBytes = maxBytes,
        previewOrDegraded = previewOrDegraded,
        batchGeneration = generations(),
        prefetch = purpose == CachePurpose.Prefetch,
        purpose = purpose,
    ).first

    /**
     * Caches exactly [items] (the caller's real next tracks) in order,
     * stopping at [maxTotalBytes] across the batch and immediately when
     * [cancel]/[cancelPrefetch] is called from another thread. Per-item IO
     * failures are logged, reported as [PrefetchResult.Failed] and passed to
     * [onItemFailure]; they do not abort the rest of the batch.
     */
    fun cacheAll(
        items: List<MediaItem>,
        maxBytesPerItem: Long = DEFAULT_MAX_PREFETCH_BYTES,
        maxTotalBytes: Long = DEFAULT_MAX_PREFETCH_TOTAL_BYTES,
        onItemFailure: (MediaItem, Throwable) -> Unit = { item, error ->
            Log.d(TAG, "Playback cache skipped for ${item.mediaId}: ${error.message}")
        },
    ): List<PrefetchResult> {
        val batchGeneration = generations()
        var remaining = maxTotalBytes
        val results = ArrayList<PrefetchResult>(items.size)
        for (item in items) {
            if (isStale(batchGeneration, prefetch = true)) {
                results += PrefetchResult.Cancelled
                continue
            }
            if (remaining <= 0L) {
                results += PrefetchResult.SkippedByteCap
                continue
            }
            val cap = minOf(maxBytesPerItem, remaining)
            val (result, bytes) = runCatching {
                cacheInternal(
                    item, cap, previewOrDegraded = false, batchGeneration,
                    prefetch = true, purpose = CachePurpose.Prefetch,
                )
            }.getOrElse { error ->
                onItemFailure(item, error)
                PrefetchResult.Failed to 0L
            }
            remaining -= bytes.coerceAtLeast(0L)
            results += result
        }
        return results
    }

    /** Cancels every in-flight cache writer and stops running batches. */
    fun cancel() {
        allGeneration.incrementAndGet()
        prefetchGeneration.incrementAndGet()
        activeWriters.keys.forEach { writer -> runCatching { writer.cancel() } }
    }

    /** Cancels in-flight prefetch writers/batches; analysis fills continue. */
    fun cancelPrefetch() {
        prefetchGeneration.incrementAndGet()
        activeWriters.entries
            .filter { it.value.prefetch }
            .forEach { runCatching { it.key.cancel() } }
    }

    /** True while any cache writer is running. */
    val isCaching: Boolean get() = activeWriters.isNotEmpty()

    /**
     * Materializes the item's bytes to a private analysis file (a copy even
     * for local files: callers delete the returned file, and that must never
     * delete the user's download). Bounded by [maxBytes]; oversize sources
     * abort and clean up instead of filling the disk.
     */
    suspend fun materialize(
        mediaItem: MediaItem,
        maxBytes: Long = DEFAULT_MAX_ANALYSIS_BYTES,
        purpose: MaterializePurpose = MaterializePurpose.Analysis,
    ): File {
        require(maxBytes > 0L) { "maxBytes must be positive" }
        if (purpose == MaterializePurpose.Analysis && !analysisOptedIn()) {
            // Gate before any network/disk work: with AutoMix/smart off there
            // is no consumer for a full-track download.
            throw AnalysisNotOptedInException()
        }
        if (purpose != MaterializePurpose.ExplicitUserRequest &&
            !isLocalOrDownloaded(mediaItem) && isMetered() && !allowMeteredPrefetch()
        ) {
            // Same metered gate as prefetch (single helper wired by the
            // service): background analysis/AutoSync must not download a
            // whole (possibly hi-res) track over metered data. Local or
            // downloaded bytes cost nothing and still materialize.
            throw MeteredNetworkException()
        }
        analysisDirectory.mkdirs()
        cleanupStaleParts()
        val target = analysisFile(mediaItem)
        if (target.isFile && target.length() in 1..maxBytes) {
            target.setLastModified(System.currentTimeMillis())
            return target
        }
        if (target.isFile) target.delete() // empty or over-cap leftover
        val usable = analysisDirectory.usableSpace
        if (usable in 1 until MIN_FREE_BYTES) {
            throw IllegalStateException("Not enough free space for audio analysis ($usable bytes)")
        }
        // Unique staging file: playlist analysis and AutoMix may materialize the
        // same item concurrently; a shared ".part" lets them delete each other.
        val temporary = File.createTempFile("${target.name}.", ".part", target.parentFile)
        try {
            val source = dataSourceFactory.createDataSource()
            try {
                val declaredLength = source.open(dataSpec(mediaItem))
                if (declaredLength != C.LENGTH_UNSET.toLong() && declaredLength > maxBytes) {
                    throw AnalysisTooLargeException(maxBytes)
                }
                var written = 0L
                temporary.outputStream().buffered().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = source.read(buffer, 0, buffer.size)
                        if (read == C.RESULT_END_OF_INPUT) break
                        if (read > 0) {
                            written += read
                            if (written > maxBytes) throw AnalysisTooLargeException(maxBytes)
                            output.write(buffer, 0, read)
                        }
                    }
                }
            } finally {
                runCatching { source.close() }
            }
            check(temporary.length() > 0L) { "AutoMix: cached source is empty" }
            if (target.isFile && target.length() in 1..maxBytes) {
                // A concurrent materialize of the same item won the race.
                temporary.delete()
            } else if (!temporary.renameTo(target)) {
                target.delete()
                check(temporary.renameTo(target)) { "AutoMix: unable to publish cached analysis source" }
            }
        } catch (error: Throwable) {
            temporary.delete()
            throw error
        } finally {
            temporary.delete()
        }
        trimAnalysisFiles(keep = MAX_ANALYSIS_FILES, keepFile = target)
        return target
    }

    fun clearAnalysisFiles() {
        analysisDirectory.listFiles()?.forEach(File::delete)
    }

    /**
     * Removes the cached entry for [mediaItem] under the exact key playback
     * and prefetch write (customCacheKey verbatim, else [cacheKeyFactory]),
     * plus any legacy/suffixed variants for the same URI, so a stale suffix
     * can never strand the bytes this call meant to delete. In-flight writers
     * for those keys are cancelled first.
     */
    fun remove(mediaItem: MediaItem) {
        val uri = mediaItem.localConfiguration?.uri?.toString() ?: return
        val exactKey = runCatching { cacheKeyFor(mediaItem) }.getOrNull()
        val keys = (MeloXMediaCache.keysForUri(cache.keys, uri) + listOfNotNull(exactKey)).distinct()
        cancelWritersForKeys(keys.toSet())
        keys.forEach(cache::removeResource)
    }

    /** Removes one entry by full cache key, cancelling its writer first. */
    fun removeByKey(key: String) {
        if (key.isBlank()) return
        cancelWritersForKeys(setOf(key))
        cache.removeResource(key)
    }

    /** The exact cache key [cache]/playback use for [mediaItem]. */
    fun cacheKeyFor(mediaItem: MediaItem): String {
        val spec = dataSpec(mediaItem)
        return spec.key ?: runCatching { cacheKeyFactory(spec) }
            .getOrElse { spec.uri.toString() }
    }

    /** True for file/content/resource URIs and service-reported downloads. */
    fun isLocalOrDownloaded(mediaItem: MediaItem): Boolean =
        isLocalUri(mediaItem) || runCatching { isDownloaded(mediaItem) }.getOrDefault(false)

    private fun cacheInternal(
        mediaItem: MediaItem,
        maxBytes: Long,
        previewOrDegraded: Boolean,
        batchGeneration: Generations,
        prefetch: Boolean,
        purpose: CachePurpose = CachePurpose.Prefetch,
    ): Pair<PrefetchResult, Long> {
        require(maxBytes > 0L) { "maxBytes must be positive (Long.MAX_VALUE = uncapped)" }
        if (previewOrDegraded ||
            runCatching { previewOrDegradedProvider(mediaItem) }.getOrDefault(false)
        ) return PrefetchResult.SkippedPreviewOrDegraded to 0L
        if (isLocalUri(mediaItem)) return PrefetchResult.SkippedLocal to 0L
        if (runCatching { isDownloaded(mediaItem) }.getOrDefault(false)) {
            return PrefetchResult.SkippedDownloaded to 0L
        }
        // Metered gate: prefetch and background analysis fills are optional
        // work; an explicit user request is never blocked. Local/downloaded
        // items already returned above, so metered reuse of on-disk bytes
        // is never gated either.
        if (purpose != CachePurpose.ExplicitUserRequest &&
            isMetered() && !allowMeteredPrefetch()
        ) {
            return PrefetchResult.SkippedMetered to 0L
        }
        if (isStale(batchGeneration, prefetch)) return PrefetchResult.Cancelled to 0L

        val unkeyedSpec = dataSpec(mediaItem)
        val key = unkeyedSpec.key ?: runCatching { cacheKeyFactory(unkeyedSpec) }
            .getOrElse { unkeyedSpec.uri.toString() }
        // Pin the key on the spec itself: CacheWriter writes through
        // CacheDataSource, whose own key factory otherwise recomputes a
        // (possibly different, source-identity-less) key, so the bytes
        // landed under a key neither playback nor remove() ever used.
        val spec = unkeyedSpec.buildUpon().setKey(key).build()
        var bytesCached = 0L
        var capReached = false
        // Byte cap is enforced by cancelling from the progress listener, NOT
        // via DataSpec.length: a length-capped spec can make CacheDataSource
        // record the cap as the resource content length, truncating later
        // playback. Cancelling leaves correct metadata + resumable spans.
        val writerRef = java.util.concurrent.atomic.AtomicReference<CacheWriter?>()
        val writer = CacheWriter(
            cacheDataSourceFactory.createDataSource(),
            spec,
            null,
            CacheWriter.ProgressListener { _, cached, _ ->
                bytesCached = cached
                if (maxBytes != Long.MAX_VALUE && cached >= maxBytes) {
                    capReached = true
                    writerRef.get()?.cancel()
                }
            },
        )
        writerRef.set(writer)
        activeWriters[writer] = ActiveWriter(key, prefetch)
        try {
            // A cancel that landed between the generation check and registry
            // insertion must still stop this writer before it downloads.
            if (isStale(batchGeneration, prefetch)) {
                writer.cancel()
                return PrefetchResult.Cancelled to 0L
            }
            writer.cache()
        } catch (error: Throwable) {
            if (capReached && !isStale(batchGeneration, prefetch)) {
                return PrefetchResult.Cached to bytesCached
            }
            if (isStale(batchGeneration, prefetch)) {
                return PrefetchResult.Cancelled to bytesCached
            }
            throw error
        } finally {
            activeWriters.remove(writer)
        }
        return if (isStale(batchGeneration, prefetch)) {
            PrefetchResult.Cancelled to bytesCached
        } else {
            PrefetchResult.Cached to bytesCached
        }
    }

    private fun cancelWritersForKeys(keys: Set<String>) {
        if (keys.isEmpty()) return
        activeWriters.entries
            .filter { it.value.key in keys }
            .forEach { runCatching { it.key.cancel() } }
    }

    private fun isLocalUri(mediaItem: MediaItem): Boolean {
        val uri = mediaItem.localConfiguration?.uri ?: return false
        return when (uri.scheme?.lowercase()) {
            "file", "content", "android.resource", "rawresource" -> true
            null -> uri.path?.startsWith("/") == true
            else -> false
        }
    }

    private fun dataSpec(mediaItem: MediaItem): DataSpec {
        val configuration = requireNotNull(mediaItem.localConfiguration) {
            "AutoMix: media item has no local configuration"
        }
        return DataSpec.Builder()
            .setUri(configuration.uri)
            // Only an explicit customCacheKey is set: CacheDataSource uses a
            // spec key verbatim and bypasses its key factory, so inventing a
            // bare-URI key here (the old behaviour) wrote prefetched bytes
            // under a key playback's suffixed factory never reads.
            .setKey(configuration.customCacheKey)
            .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
            .build()
    }

    private fun analysisFile(mediaItem: MediaItem): File {
        val configuration = requireNotNull(mediaItem.localConfiguration)
        val identity = "${mediaItem.mediaId}|${configuration.uri}|${configuration.customCacheKey.orEmpty()}"
        return File(analysisDirectory, analysisFileName(identity))
    }

    private fun cleanupStaleParts(nowMs: Long = System.currentTimeMillis()) {
        analysisDirectory.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".part") && nowMs - it.lastModified() > STALE_PART_MS }
            ?.forEach(File::delete)
    }

    /**
     * Bounds the analysis directory by count and total bytes, oldest first.
     * [keepFile] (the file just produced) is never trimmed.
     */
    internal fun trimAnalysisFiles(
        keep: Int = MAX_ANALYSIS_FILES,
        maxTotalBytes: Long = MAX_ANALYSIS_TOTAL_BYTES,
        keepFile: File? = null,
    ) {
        val files = analysisDirectory.listFiles()
            ?.filter(File::isFile)
            ?.sortedByDescending(File::lastModified)
            ?: return
        var totalBytes = 0L
        files.forEachIndexed { index, file ->
            totalBytes += file.length()
            val overCount = index >= keep
            val overBytes = totalBytes > maxTotalBytes
            if ((overCount || overBytes) && file != keepFile) {
                totalBytes -= file.length()
                file.delete()
            }
        }
    }

    companion object {
        private const val TAG = "MeloXPlayback"

        /** Per-item prefetch cap: enough to start/seek, not a hi-res album. */
        const val DEFAULT_MAX_PREFETCH_BYTES = 24L * 1024L * 1024L
        /** Per-batch prefetch cap across the caller's next tracks. */
        const val DEFAULT_MAX_PREFETCH_TOTAL_BYTES = 48L * 1024L * 1024L
        /** Materialized analysis file cap (standard-quality full track). */
        const val DEFAULT_MAX_ANALYSIS_BYTES = 64L * 1024L * 1024L
        const val MAX_ANALYSIS_FILES = 6
        const val MAX_ANALYSIS_TOTAL_BYTES = 256L * 1024L * 1024L
        private const val MIN_FREE_BYTES = 16L * 1024L * 1024L
        private const val STALE_PART_MS = 30L * 60L * 1_000L

        /**
         * SHA-256 file name for a stable analysis identity. Replaces the old
         * 32-bit hashCode name, whose collisions silently fed one track's
         * bytes to another track's analysis.
         */
        internal fun analysisFileName(identity: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(identity.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) } + ".media"
    }
}
