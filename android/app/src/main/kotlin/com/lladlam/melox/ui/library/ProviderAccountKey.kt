package com.lladlam.melox.ui.library

import android.content.Context
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.provider.ProviderAccountManager

/**
 * Unified retained-state account identity for every source.
 *
 * The identity comes from [ProviderAccountManager] (its per-source
 * `accountId`), never from the NetEase cookie alone: keying a Spotify/QQ/
 * Jellyfin page by the NetEase session meant switching that provider's
 * account left the previous account's retained library/search/discovery
 * state on screen and operable. NetEase additionally mixes in a cookie
 * fingerprint because its `accountId` is only known once the profile has
 * loaded, while the cookie changes the moment the account does.
 *
 * Callers must re-read this on ON_RESUME (a resume tick in the `remember`
 * keys): account switches happen in other activities, so a key read once
 * at first composition never notices them.
 */
internal fun providerAccountKey(context: Context, source: MusicSource): String {
    val state = runCatching { ProviderAccountManager(context).state(source) }.getOrNull()
    val neteaseFingerprint = if (source == MusicSource.Netease) {
        runCatching {
            NeteaseSessionStore.parseCookie(NeteaseSessionStore.readCookie(context))["MUSIC_U"]
                ?.hashCode()?.toString().orEmpty()
        }.getOrDefault("")
    } else {
        ""
    }
    return "${source.name}:${state?.loggedIn}:${state?.accountId.orEmpty()}:" +
        "${state?.unverified}:$neteaseFingerprint"
}
