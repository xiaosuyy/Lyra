package com.lladlam.melox.core.music.provider

import android.content.Context
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.provider.applemusic.AppleMusicApiClient
import com.lladlam.melox.core.provider.applemusic.AppleMusicSessionStore
import com.lladlam.melox.core.provider.kugou.KugouLiteProvider
import com.lladlam.melox.core.provider.kugou.KugouProvider
import com.lladlam.melox.core.provider.kugou.KugouSessionStore
import com.lladlam.melox.core.provider.kuwo.KuwoProvider
import com.lladlam.melox.core.provider.kuwo.KuwoSessionStore
import com.lladlam.melox.core.provider.netease.NeteaseProvider
import com.lladlam.melox.core.provider.qqmusic.QQMusicProvider
import com.lladlam.melox.core.provider.qqmusic.QQMusicSessionStore
import com.lladlam.melox.core.provider.bilibili.BilibiliProvider
import com.lladlam.melox.core.provider.bilibili.BilibiliSessionStore
import com.lladlam.melox.core.provider.bilibili.BilibiliPlaybackAssociationStore
import com.lladlam.melox.core.provider.bilibili.BilibiliApiCache
import com.lladlam.melox.core.provider.bilibili.BilibiliDirectedTrafficPolicy
import com.lladlam.melox.core.provider.spotify.SpotifyClientConfig
import com.lladlam.melox.core.provider.spotify.SpotifyProvider
import com.lladlam.melox.core.provider.youtubemusic.YouTubeMusicProvider
import com.lladlam.melox.core.provider.jellyfin.JellyfinProvider
import com.lladlam.melox.core.provider.jellyfin.JellyfinSessionStore
import com.lladlam.melox.core.provider.local.LocalProvider
import com.lladlam.melox.core.network.MeloXHttpClient
import okhttp3.OkHttpClient
import com.lladlam.melox.core.provider.qishui.QishuiProvider
import com.lladlam.melox.core.provider.qishui.QishuiSessionStore

/** Creates provider instances that all read their authentication state locally. */
object MeloXMusicProviders {
    private val dynamicProviders = DynamicMusicProviders()
    @Volatile
    private var sharedRegistry: MusicProviderRegistry? = null

    fun create(
        context: Context,
        httpClient: OkHttpClient = MeloXHttpClient.shared,
    ): MusicProviderRegistry {
        val appContext = context.applicationContext
        if (httpClient !== MeloXHttpClient.shared) return buildRegistry(appContext, httpClient)
        return sharedRegistry ?: synchronized(this) {
            sharedRegistry ?: buildRegistry(appContext, httpClient).also { sharedRegistry = it }
        }
    }

    /** Registry reserved for URL resolution and quality probing. */
    fun createPlayback(
        context: Context,
        httpClient: OkHttpClient = MeloXHttpClient.shared,
    ): MusicProviderRegistry {
        val appContext = context.applicationContext
        val nativeProviders = listOf<MusicProvider>(
                NeteaseProvider({ PlaybackAccountStore.neteaseCookie(appContext) }, httpClient),
                QQMusicProvider({ PlaybackAccountStore.qqSession(appContext) }, httpClient),
                KugouProvider({ PlaybackAccountStore.kugouSession(appContext) }, httpClient),
                liteProvider(appContext, httpClient, playbackSlot = true),
                QishuiProvider({ QishuiSessionStore.read(appContext) }, httpClient),
                KuwoProvider({ PlaybackAccountStore.kuwoSession(appContext) }, httpClient),
                AppleMusicApiClient({ AppleMusicSessionStore.read(appContext) }, httpClient),
                BilibiliProvider(
                    { BilibiliSessionStore.read(appContext) }, httpClient,
                    { bvid, cid -> BilibiliPlaybackAssociationStore.read(appContext, bvid, cid) },
                    BilibiliApiCache.shared(appContext),
                    { BilibiliSessionStore.revision(appContext) },
                    { BilibiliDirectedTrafficPolicy.isActive(appContext) },
                    { bvid, cid -> BilibiliPlaybackAssociationStore.remove(appContext, bvid, cid) },
                    // User revert = sticky opt-out; dead replacement = plain
                    // clear so a different replacement can still be matched.
                    associationOptOut = { bvid, cid ->
                        BilibiliPlaybackAssociationStore.optOut(appContext, bvid, cid)
                    },
                    associationClearer = { bvid, cid ->
                        BilibiliPlaybackAssociationStore.clearAssociation(appContext, bvid, cid)
                    },
                ),
                JellyfinProvider({ JellyfinSessionStore.read(appContext) }, httpClient, contextProvider = { appContext }),
                LocalProvider(appContext),
                YouTubeMusicProvider(appContext, httpClient),
        )
        return MusicProviderRegistry(
                nativeProviders + SpotifyProvider(
                appContext,
                SpotifyClientConfig.effective(appContext),
                httpClient,
                playbackProviders = { nativeProviders },
            ),
            dynamic = dynamicProviders,
            awaitDynamicReady = { com.lladlam.melox.core.plugin.MeloXPlugins.awaitRestored() },
        )
    }

    /**
     * [playbackSlot] true only for the playback registry: the provider
     * then reads the account-slot session ([PlaybackAccountStore
     * .kugouLiteSession], matching the slot-aware auth key) instead of
     * always reading the main lite account. The main registry
     * (library/downloads) keeps the main account, per the
     * playback-account copy. Entitlement/dfid persists write the main
     * store, so they are skipped while a usable slot session is in
     * effect — slot state must never contaminate the main account.
     */
    private fun liteProvider(
        context: Context,
        httpClient: OkHttpClient,
        playbackSlot: Boolean = false,
    ): KugouLiteProvider {
        fun slotInEffect(): Boolean = playbackSlot &&
            PlaybackAccountStore.hasUsablePlaybackSlot(
                context, com.lladlam.melox.core.music.model.MusicSource.KugouLite,
            )
        return KugouLiteProvider(
            sessionProvider = {
                if (playbackSlot) {
                    PlaybackAccountStore.kugouLiteSession(context)
                } else {
                    KugouSessionStore.readLite(context)
                }
            },
            httpClient = httpClient,
            persistAuth = { auth ->
                if (!slotInEffect()) {
                    KugouSessionStore.updateLiteEntitlements(context, auth = auth)
                }
            },
            persistDfid = { dfid ->
                if (!slotInEffect()) KugouSessionStore.updateLiteDfid(context, dfid)
            },
            onAuthExpired = {
                // Slot auth failure is handled by the resolver's
                // markPlaybackSlotAuthFailure + main-account retry;
                // clearing here would wipe the main login for a slot
                // failure. Only a main-account expiry clears main.
                if (!slotInEffect()) KugouSessionStore.clearLiteLogin(context)
            },
            persistVip = { vip ->
                if (!slotInEffect()) {
                    KugouSessionStore.updateLiteEntitlements(
                        context = context,
                        vipType = vip.vipType,
                        vipExpiresAtEpochSeconds = vip.expiresAtEpochSeconds,
                        superVip = vip.superVip,
                        vipActive = vip.isVip,
                        freeListenEligible = vip.freeListen,
                    )
                }
            },
        )
    }

    private fun buildRegistry(context: Context, httpClient: OkHttpClient): MusicProviderRegistry {
        val nativeProviders = listOf<MusicProvider>(
                NeteaseProvider(
                    cookieProvider = { NeteaseSessionStore.readCookie(context) },
                    httpClient = httpClient,
                ),
                QQMusicProvider(
                    sessionProvider = { QQMusicSessionStore.read(context) },
                    httpClient = httpClient,
                ),
                // Standard Kugou must exist in the main registry too, not
                // only the playback registry: legacy standard-Kugou tracks
                // (playlists/favorites/downloads) resolve lyrics and
                // downloads through here, and without it they failed with
                // SOURCE_UNAVAILABLE. Main-account session, per the
                // playback-account copy (downloads unaffected by it).
                KugouProvider(
                    sessionProvider = { KugouSessionStore.read(context) },
                    httpClient = httpClient,
                ),
                liteProvider(context, httpClient),
                QishuiProvider({ QishuiSessionStore.read(context) }, httpClient),
                KuwoProvider({ KuwoSessionStore.read(context) }, httpClient),
                AppleMusicApiClient(
                    sessionProvider = { AppleMusicSessionStore.read(context) },
                    httpClient = httpClient,
                ),
                BilibiliProvider(
                    sessionProvider = { BilibiliSessionStore.read(context) },
                    httpClient = httpClient,
                    associationProvider = { bvid, cid -> BilibiliPlaybackAssociationStore.read(context, bvid, cid) },
                    apiCache = BilibiliApiCache.shared(context),
                    sessionRevisionProvider = { BilibiliSessionStore.revision(context) },
                    directedTrafficProvider = { BilibiliDirectedTrafficPolicy.isActive(context) },
                    associationRemover = { bvid, cid -> BilibiliPlaybackAssociationStore.remove(context, bvid, cid) },
                    associationOptOut = { bvid, cid ->
                        BilibiliPlaybackAssociationStore.optOut(context, bvid, cid)
                    },
                    associationClearer = { bvid, cid ->
                        BilibiliPlaybackAssociationStore.clearAssociation(context, bvid, cid)
                    },
                ),
                JellyfinProvider({ JellyfinSessionStore.read(context) }, httpClient, contextProvider = { context }),
                LocalProvider(context),
                YouTubeMusicProvider(context, httpClient),
        )
        return MusicProviderRegistry(
            nativeProviders + SpotifyProvider(
                context,
                SpotifyClientConfig.effective(context),
                httpClient,
                playbackProviders = { nativeProviders },
            ),
            dynamic = dynamicProviders,
            awaitDynamicReady = { com.lladlam.melox.core.plugin.MeloXPlugins.awaitRestored() },
        )
    }
}
