package com.lladlam.melox.core.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.provider.PlaybackAccountStore
import com.lladlam.melox.core.provider.local.LocalMusicRepository
import com.lladlam.melox.playback.MeloXMediaCache
import com.lladlam.melox.playback.PlaybackTrackIdentity
import java.io.File

/**
 * Single answer to "can this track play without the network, and are we
 * actually offline?" — shared by the playback service's offline skipping,
 * play reporting (the weblog `download`/`wifi` flags) and any UI badge.
 *
 * Before this existed the service only recognised NetEase downloads
 * (`MeloXDownloadStore.contains(numericId)`), so QQ/Kugou/plugin downloads
 * were skipped offline and a provider queue could not play at all, and
 * "offline" meant "no VALIDATED capability", which misjudges captive
 * portals and VPNs as offline.
 */
object OfflinePlayback {

    enum class NetworkState {
        /** A network with INTERNET + VALIDATED: ordinary online. */
        Online,

        /**
         * Connected with INTERNET but not VALIDATED (captive portal not yet
         * signed in, VPN tunnel, validation still pending / blocked).
         * Requests may still work, so this must NOT be treated as offline:
         * no offline skipping, no queue truncation. Callers that care about
         * cost should look at [isMetered] instead.
         */
        OnlineDegraded,

        /** No network offering INTERNET at all: genuinely offline. */
        Offline,
    }

    fun networkState(context: Context): NetworkState {
        val manager = connectivity(context) ?: return NetworkState.Online
        val active = manager.activeNetwork
        val activeCaps = active?.let(manager::getNetworkCapabilities)
        if (activeCaps != null && activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return if (activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                NetworkState.Online
            } else {
                NetworkState.OnlineDegraded
            }
        }
        // The default network may be a VPN without INTERNET of its own while
        // the underlying network has it (or vice versa); any INTERNET-capable
        // network means "try", not "offline".
        @Suppress("DEPRECATION")
        val anyInternet = runCatching {
            manager.allNetworks.any { network ->
                manager.getNetworkCapabilities(network)
                    ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            }
        }.getOrDefault(false)
        return if (anyInternet) NetworkState.OnlineDegraded else NetworkState.Offline
    }

    /** True only when genuinely offline; captive-portal/VPN degraded is online. */
    fun isOffline(context: Context): Boolean = networkState(context) == NetworkState.Offline

    fun isOnline(context: Context): Boolean = !isOffline(context)

    /**
     * Real `wifi` value for play reporting: on Wi-Fi *and* unmetered.
     * A metered Wi-Fi (phone hotspot, capped plan) reports 0, matching how
     * the official client distinguishes free Wi-Fi from metered traffic.
     */
    fun isOnUnmeteredWifi(context: Context): Boolean {
        val caps = activeCapabilities(context) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /**
     * Metered-aware cost check for prefetch/reporting decisions. Delegates
     * to the single canonical helper so every optional-work gate agrees.
     */
    fun isMetered(context: Context): Boolean =
        com.lladlam.melox.core.audio.MeloXNetworkQualityPolicy.isMetered(context)

    /**
     * Downloaded to local storage in any store:
     * NetEase store, provider store (QQ/Kugou/Kuwo/… and plugin sources,
     * whose downloads land in the provider store under their `plugin:…`
     * source id), or a local file. Cache completeness is separate:
     * see [isCacheComplete] / [isPlayableOffline].
     */
    fun isDownloaded(context: Context, id: MusicResourceId): Boolean {
        val app = context.applicationContext
        if (id.sourceId.builtIn == MusicSource.Local) {
            // A local record is not proof the file still exists (deleted /
            // SD card removed / permission revoked): verify before marking
            // playable offline.
            val record = runCatching { LocalMusicRepository(app).track(id.value) }
                .getOrNull() ?: return false
            return uriExists(app, Uri.parse(record.contentUri))
        }
        if (id.sourceId.builtIn == MusicSource.Netease) {
            id.value.toLongOrNull()?.takeIf { it > 0L }?.let { songId ->
                if (runCatching { MeloXDownloadStore.get(app).contains(songId) }.getOrDefault(false)) {
                    return true
                }
            }
        }
        return runCatching { MeloXProviderDownloadStore.get(app).isDownloaded(id) }
            .getOrDefault(false)
    }

    fun isDownloaded(context: Context, item: MediaItem): Boolean {
        val uri = item.localConfiguration?.uri
        val scheme = uri?.scheme?.lowercase()
        if (scheme == "file" || scheme == "content") {
            return uri != null && uriExists(context.applicationContext, uri)
        }
        val id = PlaybackTrackIdentity.fromMediaItem(item) ?: return false
        return isDownloaded(context, id)
    }

    /** File/content URI actually readable right now (non-empty for files). */
    fun uriExists(context: Context, uri: Uri): Boolean = runCatching {
        when (uri.scheme?.lowercase()) {
            "file" -> uri.path?.let { File(it).let { file -> file.isFile && file.length() > 0L } } == true
            "content" -> context.applicationContext.contentResolver
                .openFileDescriptor(uri, "r")?.use { it.statSize != 0L } == true
            else -> false
        }
    }.getOrDefault(false)

    /** Local file URI for a downloaded track in either store, if present. */
    fun localPlaybackUri(context: Context, id: MusicResourceId): Uri? {
        val app = context.applicationContext
        if (id.sourceId.builtIn == MusicSource.Local) {
            val record = runCatching { LocalMusicRepository(app).track(id.value) }
                .getOrNull() ?: return null
            val uri = Uri.parse(record.contentUri)
            return uri.takeIf { uriExists(app, it) }
        }
        if (id.sourceId.builtIn == MusicSource.Netease) {
            id.value.toLongOrNull()?.takeIf { it > 0L }?.let { songId ->
                runCatching { MeloXDownloadStore.get(app).localPlaybackUri(songId) }
                    .getOrNull()?.let { return it }
            }
        }
        return runCatching { MeloXProviderDownloadStore.get(app).localPlaybackUri(id) }.getOrNull()
    }

    /**
     * Optional exact-key provider registered by the playback service
     * (its CacheKeyFactory identity). When absent, [exactCacheKey]
     * mirrors that provider's identity from the current account.
     */
    @Volatile
    private var cacheKeyProvider: ((Context, String) -> String?)? = null

    fun registerCacheKeyProvider(provider: (Context, String) -> String?) {
        cacheKeyProvider = provider
    }

    /**
     * Account identity for cache keys, byte-for-byte the playback
     * service's `accountCacheFingerprint()`: stable account ids (never raw
     * cookie/token text, except NetEase's stable MUSIC_U value standing in
     * for its missing user id), hashed again by [MeloXMediaCache.buildKey].
     * The fallback recompute below only matches service-written entries if
     * this stays identical to the service's version — change both together.
     */
    private fun accountCacheFingerprint(app: Context): String {
        val store = PlaybackAccountStore
        fun cookieValue(cookie: String, name: String): String =
            cookie.split(';').firstNotNullOfOrNull { part ->
                val trimmed = part.trim()
                trimmed.takeIf { it.startsWith("$name=") }
                    ?.substringAfter('=')?.takeIf(String::isNotBlank)
            }.orEmpty()
        val parts = listOf(
            "netease:" + cookieValue(
                runCatching { store.neteaseCookie(app) }.getOrDefault(""), "MUSIC_U",
            ),
            "qq:" + runCatching { store.qqSession(app).uin }.getOrDefault(""),
            "kugou:" + runCatching { store.kugouSession(app).userId.toString() }.getOrDefault(""),
            "kugou_lite:" + runCatching { store.kugouLiteSession(app).userId.toString() }.getOrDefault(""),
            "kuwo:" + runCatching { store.kuwoSession(app).userId }.getOrDefault(""),
            "bilibili:" + runCatching {
                com.lladlam.melox.core.provider.bilibili.BilibiliSessionStore.read(app).userId
            }.getOrDefault(""),
            "spotify:" + runCatching {
                com.lladlam.melox.core.provider.spotify.SpotifySessionStore.read(app).accountId
            }.getOrDefault(""),
            "jellyfin:" + runCatching {
                com.lladlam.melox.core.provider.jellyfin.JellyfinSessionStore.read(app)
                    .let { "${it.serverUrl}:${it.userId}" }
            }.getOrDefault(""),
            "apple:" + runCatching {
                com.lladlam.melox.core.provider.applemusic.AppleMusicSessionStore.read(app)
                    .let { if (it.musicUserToken.isNotBlank()) it.storefront else "" }
            }.getOrDefault(""),
        )
        return parts.joinToString("|")
    }

    /**
     * The exact v3 cache key playback would use for [uri] under the
     * CURRENT account. Offline judgement must match this identity: a
     * complete entry under another account (or a legacy key) is not what
     * the CacheDataSource will look up, so counting it marked tracks
     * playable offline that then failed with no network.
     *
     * With the service-registered provider present this is its answer
     * verbatim. The fallback (service not yet created / already dead)
     * mirrors that provider exactly: a complete entry for [uri] under the
     * current account component — any actual-source variant, since routing
     * pins source identity into the key — else the service's canonical
     * recompute (`cacheKeyForUri`): account fingerprint above, quality
     * from the URI itself (not network-policy effective quality), no
     * resolver-config identity, source `auto`.
     */
    @OptIn(UnstableApi::class)
    fun exactCacheKey(context: Context, uri: String): String? {
        val app = context.applicationContext
        cacheKeyProvider?.let { provider ->
            runCatching { provider(app, uri) }.getOrNull()?.let { return it }
        }
        return runCatching {
            val parsed = runCatching { Uri.parse(uri) }.getOrNull()
            val quality = parsed?.getQueryParameter("quality")
                ?: parsed?.getQueryParameter("qualityTier")
                ?: "default"
            val canonical = MeloXMediaCache.buildKey(
                uri = uri,
                accountFingerprint = accountCacheFingerprint(app),
                quality = quality,
            ) ?: return@runCatching null
            val accountComponent = canonical
                .substringAfter("|a=", "").substringBefore("|", "")
            if (accountComponent.isBlank()) return@runCatching canonical
            val cache = MeloXMediaCache.get(app)
            val needle = "|a=$accountComponent|"
            MeloXMediaCache.keysForUri(cache.keys, uri)
                .filter { needle in it }
                .firstOrNull { key ->
                    val length = MeloXMediaCache.contentLength(cache, key)
                    length > 0L && cache.isCached(key, 0L, length)
                } ?: canonical
        }.getOrNull()
    }

    /**
     * True when the Media3 playback cache holds the *complete* resource
     * for this item under the exact current cache-key identity (see
     * [exactCacheKey]; an explicit customCacheKey is the actual key when
     * present). Legacy/other-variant entries do not count. A key only
     * counts when its known content length is fully covered by cached
     * spans — a partial (preview/prefetch-truncated) entry is not
     * offline-playable.
     */
    @OptIn(UnstableApi::class)
    fun isCacheComplete(context: Context, item: MediaItem): Boolean {
        val uri = item.localConfiguration?.uri ?: return false
        val scheme = uri.scheme?.lowercase()
        if (scheme == "file" || scheme == "content") {
            return uriExists(context.applicationContext, uri)
        }
        val key = item.localConfiguration?.customCacheKey
            ?: exactCacheKey(context, uri.toString())
            ?: return false
        return runCatching {
            val cache = MeloXMediaCache.get(context.applicationContext)
            val length = MeloXMediaCache.contentLength(cache, key)
            length > 0L && cache.isCached(key, 0L, length)
        }.getOrDefault(false)
    }

    /** Downloaded or fully cached: safe to play with no network. */
    fun isPlayableOffline(context: Context, item: MediaItem): Boolean =
        isDownloaded(context, item) || isCacheComplete(context, item)

    fun isPlayableOffline(context: Context, id: MusicResourceId): Boolean =
        isDownloaded(context, id)

    /**
     * Index of the next offline-playable item after [currentIndex]
     * (wrapping only when [repeatAll]), or null when none can play.
     * Pure queue walk; the service owns actually seeking.
     */
    fun nextPlayableOfflineIndex(
        context: Context,
        items: List<MediaItem>,
        currentIndex: Int,
        repeatAll: Boolean,
    ): Int? {
        if (currentIndex !in items.indices) return null
        val forward = (currentIndex + 1) until items.size
        val wrapped = if (repeatAll) 0 until currentIndex else IntRange.EMPTY
        return (forward.asSequence() + wrapped.asSequence())
            .firstOrNull { index -> isPlayableOffline(context, items[index]) }
    }

    private fun connectivity(context: Context): ConnectivityManager? =
        context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private fun activeCapabilities(context: Context): NetworkCapabilities? {
        val manager = connectivity(context) ?: return null
        val network = manager.activeNetwork ?: return null
        return manager.getNetworkCapabilities(network)
    }
}
