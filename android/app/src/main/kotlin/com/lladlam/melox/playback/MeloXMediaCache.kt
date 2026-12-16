package com.lladlam.melox.playback

import android.content.Context
import com.lladlam.melox.core.audio.MeloXNetworkQualityPolicy
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest

/** Process-wide bounded playback cache used by Media3 for replay and seeking. */
@OptIn(UnstableApi::class)
object MeloXMediaCache {
    @Volatile
    private var cache: SimpleCache? = null

    /**
     * Known content length for [key], or -1 when unknown. Media3's Cache
     * has no getContentLength(key); the length lives in the resource's
     * ContentMetadata (ContentMetadata.getContentLength).
     */
    fun contentLength(cache: Cache, key: String): Long =
        runCatching { ContentMetadata.getContentLength(cache.getContentMetadata(key)) }
            .getOrDefault(-1L)

    fun get(context: Context): SimpleCache = cache ?: synchronized(this) {
        cache ?: SimpleCache(
            File(context.applicationContext.cacheDir, "melox_media"),
            // The evictor is built at the hard maximum and the user's cap is
            // enforced by [applyLimit] trimming: LeastRecentlyUsedCacheEvictor
            // has no live max-bytes setter, so baking the user cap in here
            // meant changing it in settings did nothing until process death.
            LeastRecentlyUsedCacheEvictor(MAX_LIMIT_BYTES),
            StandaloneDatabaseProvider(context.applicationContext),
        ).also { cache = it }
    }

    /**
     * Live-applies the user's cache cap: evicts least-recently-touched
     * resources until the cache fits [limitBytes]. Safe to call on every
     * maintenance tick; a no-op while under the cap. Raising the cap also
     * takes effect immediately because the evictor ceiling is the hard max.
     * Returns bytes evicted.
     */
    @Volatile
    private var legacyPurged = false

    fun applyLimit(context: Context): Long {
        val active = cache ?: return 0L
        // One-time purge of pre-v3 keys (bare-URI / v2): they merged
        // accounts/qualities, are never served by the v3 routing, and
        // otherwise sit orphaned counting against the cap until LRU
        // pressure happens to reach them.
        if (!legacyPurged) {
            legacyPurged = true
            runCatching {
                active.keys.filter { !it.startsWith("$KEY_VERSION|u=") }
                    .forEach(active::removeResource)
            }
        }
        val limit = limitBytes(context)
        var space = runCatching { active.cacheSpace }.getOrDefault(0L)
        if (space <= limit) return 0L
        var evicted = 0L
        // Oldest touch first; spans of one resource share its recency.
        val byRecency = active.keys.map { key ->
            val spans = runCatching { active.getCachedSpans(key) }.getOrDefault(emptySet())
            Triple(
                key,
                spans.maxOfOrNull { it.lastTouchTimestamp } ?: 0L,
                spans.sumOf { it.length.coerceAtLeast(0L) },
            )
        }.sortedBy { it.second }
        for ((key, _, bytes) in byRecency) {
            if (space <= limit) break
            // Only count bytes actually freed: removeResource cannot
            // drop locked (in-use) spans, and assuming success made the
            // accounting believe the cap was met while disk stayed over.
            val freed = runCatching {
                active.removeResource(key)
                bytes - active.getCachedSpans(key)
                    .sumOf { it.length.coerceAtLeast(0L) }
            }.getOrDefault(0L).coerceAtLeast(0L)
            space -= freed
            evicted += freed
        }
        return evicted
    }

    fun clear(context: Context) {
        val active = get(context)
        active.keys.toList().forEach(active::removeResource)
    }

    // ---- Single-entry invalidation (corruption / stale-entitlement recovery)

    /**
     * Removes exactly one cached resource by its full cache key (as produced
     * by [buildKey] / the CacheDataSource key factory). Returns true if an
     * entry was present. Use on decode/IO corruption for one track instead of
     * wiping the whole cache; the next play re-resolves and re-caches.
     */
    fun invalidate(context: Context, key: String): Boolean {
        if (key.isBlank()) return false
        val active = get(context)
        val present = key in active.keys
        if (present) active.removeResource(key)
        return present
    }

    /**
     * Removes every entry for [uri] regardless of the account/quality/config
     * suffix it was stored under (legacy `uri|...` keys and [buildKey] `v2`
     * keys alike). This is the corruption-recovery entry point when the caller
     * knows the track URI but not which identity produced the bad bytes.
     * Returns how many entries were removed.
     */
    fun invalidateForUri(context: Context, uri: String): Int {
        if (uri.isBlank()) return 0
        val active = get(context)
        val doomed = keysForUri(active.keys, uri)
        doomed.forEach(active::removeResource)
        return doomed.size
    }

    /**
     * Removes every [buildKey] entry stored under [accountFingerprint]
     * (e.g. on logout, so a VIP/full-track entry cannot outlive the account
     * that was entitled to it). Returns how many entries were removed.
     * Legacy keys carry no account component and are not matched.
     */
    fun invalidateForAccount(context: Context, accountFingerprint: String?): Int {
        val component = accountComponent(accountFingerprint) ?: return 0
        return invalidateForAccountComponent(context, component)
    }

    /**
     * [invalidateForAccount] by the already-hashed `a=` key component, for
     * callers that persist only the component (never the raw identity).
     */
    fun invalidateForAccountComponent(context: Context, component: String?): Int {
        if (component.isNullOrBlank()) return 0
        val active = get(context)
        val needle = "|a=$component|"
        val doomed = active.keys.filter { needle in it }
        doomed.forEach(active::removeResource)
        return doomed.size
    }

    /** True if [key] currently has any cached spans. */
    fun contains(context: Context, key: String): Boolean =
        key.isNotBlank() && key in get(context).keys

    /** Cached bytes currently stored under [key] (0 if absent). */
    fun cachedBytes(context: Context, key: String): Long {
        if (key.isBlank()) return 0L
        return runCatching {
            get(context).getCachedSpans(key).sumOf { it.length.coerceAtLeast(0L) }
        }.getOrDefault(0L)
    }

    // ---- Cache-key construction

    /**
     * Inputs that decide whether two resolutions may share cached bytes.
     * The parent (service/resolver) supplies the identity values; this object
     * only formats/hashes them.
     *
     * @property uri stable track URI (placeholder URI, not a signed URL).
     * @property accountFingerprint stable per-account fingerprint (never a raw
     *   cookie/token; it is SHA-256 hashed again here before entering the key,
     *   so nothing credential-shaped lands in the cache DB or logs). Null/blank
     *   = anonymous.
     * @property quality requested/effective quality identity (e.g. tier name).
     * @property configIdentity resolver configuration identity (enabled
     *   sources, script/plugin identity, fallback switches...). Hashed like
     *   the account fingerprint because callers may embed auth-derived values.
     * @property sourceIdentity actual resolved source identity, when known.
     * @property previewOrDegraded true for preview clips / degraded fallback
     *   bytes that must never be served as the full track.
     */
    data class KeyInputs(
        val uri: String,
        val accountFingerprint: String? = null,
        val quality: String? = null,
        val configIdentity: String? = null,
        val sourceIdentity: String? = null,
        val previewOrDegraded: Boolean = false,
    )

    /**
     * Builds the versioned cache key for [inputs], or returns null when the
     * bytes must not enter the shared cache at all ([KeyInputs.previewOrDegraded]).
     * A null key means the caller must bypass CacheDataSource for this item
     * (route it to the upstream/resolving data source directly); it must NOT
     * fall back to a bare-URI key, which is exactly how preview bytes used to
     * poison the full-track entry.
     *
     * Switching the CacheDataSource key factory to this builder orphans
     * legacy keys (they age out via LRU / [clear]); that one-time re-download
     * is the price of separating accounts/qualities that legacy keys merged.
     */
    fun buildKey(inputs: KeyInputs): String? {
        if (inputs.previewOrDegraded) return null
        require(inputs.uri.isNotBlank()) { "cache key uri must not be blank" }
        return buildString {
            append(KEY_VERSION)
            // Hashed, never plaintext: placeholder URIs carry title/artist
            // query parameters and resolved URIs are signed URLs; neither
            // may be recoverable from the cache DB / logs via the key.
            append("|u=").append(sha256Hex(inputs.uri).take(HASH_COMPONENT_LENGTH))
            append("|a=").append(accountComponent(inputs.accountFingerprint) ?: ANONYMOUS)
            append("|q=").append(encode(inputs.quality?.takeIf { it.isNotBlank() } ?: "default"))
            append("|s=").append(
                inputs.sourceIdentity?.takeIf { it.isNotBlank() }
                    ?.let { sha256Hex(it).take(HASH_COMPONENT_LENGTH) } ?: "auto",
            )
            append("|c=").append(
                inputs.configIdentity?.takeIf { it.isNotBlank() }
                    ?.let { sha256Hex(it).take(HASH_COMPONENT_LENGTH) } ?: "none",
            )
            append("|") // trailing boundary so prefix scans stay component-exact
        }
    }

    /** Convenience overload of [buildKey] for call sites without [KeyInputs]. */
    fun buildKey(
        uri: String,
        accountFingerprint: String? = null,
        quality: String? = null,
        configIdentity: String? = null,
        sourceIdentity: String? = null,
        previewOrDegraded: Boolean = false,
    ): String? = buildKey(
        KeyInputs(uri, accountFingerprint, quality, configIdentity, sourceIdentity, previewOrDegraded),
    )

    /** True when bytes with this flag may enter the shared cache. */
    fun shouldCache(previewOrDegraded: Boolean): Boolean = !previewOrDegraded

    // ---- Metered-network helpers (prefetch gate wiring)

    /**
     * True when the active network is metered (cellular or a metered Wi-Fi).
     * Delegates to the single canonical helper,
     * [MeloXNetworkQualityPolicy.isMetered] (which also counts metered
     * Wi-Fi via NOT_METERED, unlike a bare isActiveNetworkMetered check).
     */
    fun isMetered(context: Context): Boolean =
        MeloXNetworkQualityPolicy.isMetered(context)

    /**
     * User opt-in for optional work on metered networks; see
     * [MeloXNetworkQualityPolicy.allowMeteredOptionalWork] (reads both
     * legacy keys). Default false.
     */
    fun allowMeteredPrefetch(context: Context): Boolean =
        MeloXNetworkQualityPolicy.allowMeteredOptionalWork(context)

    fun limitBytes(context: Context): Long {
        val stored = runCatching {
            context.applicationContext
                .getSharedPreferences(SETTINGS_PREFERENCES_NAME, Context.MODE_PRIVATE)
                .getLong("playback_cache_limit_bytes", DEFAULT_LIMIT_BYTES)
        }.getOrDefault(DEFAULT_LIMIT_BYTES)
        return stored.coerceIn(MIN_LIMIT_BYTES, MAX_LIMIT_BYTES)
    }

    /**
     * All keys (legacy `uri|...` and v2) belonging to [uri], component-exact
     * so `track/1` never matches `track/12`. Shared with the prefetcher so
     * its remove() deletes exactly what playback/prefetch wrote, suffix and
     * all, even if the key factory was never wired into it.
     */
    internal fun keysForUri(keys: Set<String>, uri: String): List<String> {
        if (uri.isBlank()) return emptyList()
        val hashedPrefix = "$KEY_VERSION|u=${sha256Hex(uri).take(HASH_COMPONENT_LENGTH)}|"
        // Legacy v2 keys embedded the URI plaintext; match them too so
        // invalidation/offline checks still find pre-hash entries.
        val legacyPrefix = "v2|u=${encode(uri)}|"
        return keys.filter { key ->
            key == uri || key.startsWith("$uri|") ||
                key.startsWith(hashedPrefix) || key.startsWith(legacyPrefix)
        }
    }

    private fun accountComponent(accountFingerprint: String?): String? =
        accountFingerprint?.takeIf { it.isNotBlank() }
            ?.let { sha256Hex(it).take(HASH_COMPONENT_LENGTH) }

    private fun encode(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name())

    internal fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private const val KEY_VERSION = "v3"
    private const val ANONYMOUS = "anon"
    private const val HASH_COMPONENT_LENGTH = 32
    private const val SETTINGS_PREFERENCES_NAME = "melox_app_settings"

    /** Settings key read by [allowMeteredPrefetch]. */
    const val PREFETCH_ALLOW_METERED_KEY = "prefetch_allow_metered"

    const val DEFAULT_LIMIT_BYTES = 2048L * 1024L * 1024L
    const val MIN_LIMIT_BYTES = 128L * 1024L * 1024L
    const val MAX_LIMIT_BYTES = 4L * 1024L * 1024L * 1024L
}
