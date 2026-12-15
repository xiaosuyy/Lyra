package com.lladlam.melox.ui.account

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.provider.PlaybackAccountStore
import com.lladlam.melox.core.music.provider.ProviderAccountManager

/**
 * Logout completeness + session-expiry surface for account UI.
 *
 * The app has two account slots for NetEase/QQ/Kugou/Kuwo: the main account
 * and a separate playback account. Plain "退出登录" only cleared the main
 * slot, leaving the playback account silently signed in. UI should offer
 * both actions with [logoutCopy] explaining the difference, and call
 * [logoutAll] for 全部退出.
 *
 * Parent wiring notes:
 * - ProviderServicesScreen/SettingsScreen logout buttons: use
 *   [hasPlaybackAccount] to decide whether to show 全部退出, [logoutCopy]
 *   for the confirmation text, [logoutAll] for the all-action.
 * - Retained page state: key account-scoped retained content on
 *   [RetainedInvalidation.version] (it bumps on every logout/login mark),
 *   or observe it to drop caches.
 * - Auth failures anywhere: call [SessionExpiry.markExpired]; account UI
 *   shows [SessionExpiry.message] + re-login entry instead of a generic
 *   load failure. Login success paths call [SessionExpiry.clear].
 */
object MeloXAccountSessionActions {
    /** Copy explaining main vs playback account, for logout confirmation. */
    fun logoutCopy(context: Context, source: MusicSource): String {
        val base = "退出${source.displayName}主账号后，本机保存的登录状态会被清除；" +
            "统一收藏、本地歌单与最近播放等本地数据会保留。"
        return if (hasPlaybackAccount(context, source)) {
            base + "\n\n注意：你还登录了独立的播放账号，仅退出主账号时播放账号仍会继续用于播放。" +
                "如需全部退出，请选择「全部退出」。"
        } else {
            base
        }
    }

    const val KugouDeviceIdNote: String =
        "酷狗设备标识会保留（用于设备风控识别），退出登录不会清除它。"

    fun hasPlaybackAccount(context: Context, source: MusicSource): Boolean {
        if (!PlaybackAccountStore.isEnabled(context)) return false
        val app = context.applicationContext
        return when (source) {
            MusicSource.Netease ->
                NeteaseSessionStore.containsMusicU(NeteaseSessionStore.readPlaybackCookie(app))
            MusicSource.QQMusic ->
                com.lladlam.melox.core.provider.qqmusic.QQMusicSessionStore
                    .read(app, playback = true).isLoggedIn
            MusicSource.Kugou, MusicSource.KugouLite ->
                com.lladlam.melox.core.provider.kugou.KugouSessionStore
                    .read(app, playback = true).isLoggedIn
            MusicSource.Kuwo ->
                com.lladlam.melox.core.provider.kuwo.KuwoSessionStore
                    .read(app, playback = true).isLoggedIn
            else -> false
        }
    }

    /**
     * Main slot only; playback account (if any) keeps playing.
     * Pass the UI-held [neteaseSessionStore] for NetEase so its Compose
     * state clears too (a fresh store would only clear persisted state).
     */
    fun logoutMain(
        context: Context,
        source: MusicSource,
        neteaseSessionStore: NeteaseSessionStore? = null,
    ) {
        ProviderAccountManager(context, neteaseSessionStore).logout(source)
        SessionExpiry.clear(context, source)
        RetainedInvalidation.bump()
    }

    /** Main + playback slot for this source. See [logoutMain] re session. */
    fun logoutAll(
        context: Context,
        source: MusicSource,
        neteaseSessionStore: NeteaseSessionStore? = null,
    ) {
        val app = context.applicationContext
        ProviderAccountManager(context, neteaseSessionStore).logout(source)
        when (source) {
            MusicSource.Netease -> NeteaseSessionStore.clearPlayback(app)
            MusicSource.QQMusic ->
                com.lladlam.melox.core.provider.qqmusic.QQMusicSessionStore
                    .clear(app, clearWebCookies = false, playback = true)
            MusicSource.Kugou, MusicSource.KugouLite ->
                com.lladlam.melox.core.provider.kugou.KugouSessionStore
                    .clearLogin(app, playback = true)
            MusicSource.Kuwo ->
                com.lladlam.melox.core.provider.kuwo.KuwoSessionStore
                    .clear(app, playback = true)
            else -> Unit
        }
        SessionExpiry.clear(context, source)
        RetainedInvalidation.bump()
    }

    /** Playback slot only; main account stays signed in. */
    fun logoutPlaybackOnly(context: Context, source: MusicSource) {
        val app = context.applicationContext
        when (source) {
            MusicSource.Netease -> NeteaseSessionStore.clearPlayback(app)
            MusicSource.QQMusic ->
                com.lladlam.melox.core.provider.qqmusic.QQMusicSessionStore
                    .clear(app, clearWebCookies = false, playback = true)
            MusicSource.Kugou, MusicSource.KugouLite ->
                com.lladlam.melox.core.provider.kugou.KugouSessionStore
                    .clearLogin(app, playback = true)
            MusicSource.Kuwo ->
                com.lladlam.melox.core.provider.kuwo.KuwoSessionStore
                    .clear(app, playback = true)
            else -> Unit
        }
        RetainedInvalidation.bump()
    }

    /** Optional cleanup offered alongside logout. */
    fun clearSearchHistory(context: Context) {
        com.lladlam.melox.core.search.MeloXSearchHistoryStore.clear(context)
    }
}

/** Bump-on-account-change counter for retained/cache invalidation. */
object RetainedInvalidation {
    var version by mutableIntStateOf(0)
        private set

    fun bump() {
        version++
    }
}

/**
 * Persisted per-source "session expired" marks. A stored cookie/token being
 * non-blank does not mean the session is alive; when a profile/auth call
 * fails with an auth error, mark it here so UI can say 登录已过期 and offer
 * re-login instead of a generic load failure.
 */
object SessionExpiry {
    private const val PreferencesName = "melox_session_expiry"

    fun markExpired(context: Context, source: MusicSource) {
        prefs(context).edit()
            .putLong(source.storageValue, System.currentTimeMillis())
            .apply()
        RetainedInvalidation.bump()
    }

    fun isExpired(context: Context, source: MusicSource): Boolean =
        prefs(context).getLong(source.storageValue, 0L) > 0L

    fun clear(context: Context, source: MusicSource) {
        prefs(context).edit().remove(source.storageValue).apply()
    }

    fun message(source: MusicSource): String =
        "${source.displayName}登录已过期，请重新登录后继续使用在线功能。"

    /**
     * Heuristic for callers: does this failure look like an auth expiry
     * (HTTP 401/403 or provider auth codes) rather than a network error?
     */
    fun looksLikeAuthFailure(error: Throwable?): Boolean {
        val text = generateSequence(error) { it.cause }
            .mapNotNull { it.message }
            .joinToString(" ")
            .lowercase()
        return listOf(
            "401", "403", "unauthorized", "forbidden", "未登录", "登录已过期",
            "登录状态无效", "登录状态已失效",
            "登录失效", "请重新登录", "music_u", "session expired",
            "invalid_grant", "token expired", "access token expired",
            "refresh token", "sessdata", "-101", "账号未登录", "login required",
            "authkey", "music-user-token", "invalid token", "token无效", "令牌已过期",
        ).any { it in text }
    }

    private fun prefs(context: Context) = context.applicationContext
        .getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
}
