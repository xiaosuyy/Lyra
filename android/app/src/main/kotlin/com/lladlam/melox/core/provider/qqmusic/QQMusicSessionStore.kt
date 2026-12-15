package com.lladlam.melox.core.provider.qqmusic

import android.content.Context
import android.webkit.CookieManager
import com.lladlam.melox.core.account.SecureSessionPreferences

data class QQMusicSession(
    val cookie: String,
    val uin: String,
    val musicKey: String,
) {
    val isLoggedIn: Boolean
        get() = uin.isNotBlank() && musicKey.isNotBlank()
}

/** QQ Music login state, encrypted at rest; legacy plaintext prefs migrate on first open. */
object QQMusicSessionStore {
    private const val PreferencesName = "melox_qq_music_session"
    private const val PlaybackPreferencesName = "melox_qq_music_playback_session"
    private const val KeyCookie = "cookie"

    private val LoginCookieDomains = listOf(
        "https://y.qq.com/",
        "https://u.y.qq.com/",
        "https://c.y.qq.com/",
        "https://c6.y.qq.com/",
        "https://i.y.qq.com/",
        "https://login.y.qq.com/",
        "https://music.qq.com/",
        "https://qqmusic.qq.com/",
        "https://qq.com/",
        "https://graph.qq.com/",
        "https://ssl.ptlogin2.qq.com/",
        "https://ptlogin2.qq.com/",
        "https://ptlogin2.music.qq.com/",
        "https://ui.ptlogin2.qq.com/",
        "https://xui.ptlogin2.qq.com/",
    )

    private val KnownLoginCookieNames = setOf(
        "uin", "p_uin", "luin", "o_cookie", "qqmusic_uin", "wxuin", "login_type",
        "qm_keyst", "qqmusic_key", "skey", "p_skey", "pt4_token", "ptcz", "qrsig",
        "lskey", "music_key", "yqq_stat",
    )

    fun read(context: Context, playback: Boolean = false): QQMusicSession =
        parse(
            preferences(context, playback)
                .getString(KeyCookie, "")
                .orEmpty(),
        )

    fun write(context: Context, cookie: String, playback: Boolean = false): QQMusicSession {
        val session = parse(cookie)
        require(session.isLoggedIn) { "QQ音乐登录态不完整" }
        preferences(context, playback)
            .edit()
            .putString(KeyCookie, cookie.trim())
            .apply()
        return session
    }

    /**
     * Clears both MeloX's persisted QQ session and QQ Music WebView cookies.
     * Cookie removal is scoped by the names from the stored QQ cookie instead
     * of calling removeAllCookies(), so NetEase and other provider logins survive.
     */
    fun clear(context: Context, clearWebCookies: Boolean = true, playback: Boolean = false) {
        val session = read(context, playback)
        preferences(context, playback)
            .edit()
            .clear()
            .apply()
        if (clearWebCookies) clearProviderWebCookies(session.cookie)
    }

    /** Clears only QQ/QQ Music WebView cookies before opening a fresh login flow. */
    fun clearWebLoginCookies() {
        clearProviderWebCookies("")
    }

    private fun preferences(context: Context, playback: Boolean) =
        SecureSessionPreferences.open(context, if (playback) PlaybackPreferencesName else PreferencesName)

    fun parse(cookie: String): QQMusicSession {
        val values = cookieValues(cookie)
        val rawUin = values["qqmusic_uin"]
            .orEmpty()
            .ifBlank {
                if (values["login_type"] == "2") values["wxuin"].orEmpty()
                else values["uin"].orEmpty()
            }
            .ifBlank { values["wxuin"].orEmpty() }
        val uin = rawUin.filter(Char::isDigit)
        val musicKey = values["qm_keyst"]
            .orEmpty()
            .ifBlank { values["qqmusic_key"].orEmpty() }
        return QQMusicSession(
            cookie = cookie.trim(),
            uin = uin,
            musicKey = musicKey,
        )
    }

    internal fun cookieNames(cookie: String): Set<String> = cookieValues(cookie).keys

    private fun cookieValues(cookie: String): Map<String, String> = cookie
        .split(';')
        .map(String::trim)
        .mapNotNull { entry ->
            val separator = entry.indexOf('=')
            if (separator <= 0) null
            else entry.substring(0, separator).trim() to entry.substring(separator + 1).trim()
        }
        .filter { (key, _) -> key.isNotBlank() }
        .toMap()

    private fun clearProviderWebCookies(cookie: String) {
        val names = cookieNames(cookie) + KnownLoginCookieNames
        if (names.isEmpty()) return
        runCatching {
            val manager = CookieManager.getInstance()
            for (domain in LoginCookieDomains) {
                for (name in names) {
                    manager.setCookie(
                        domain,
                        "$name=; Max-Age=0; Path=/; SameSite=Lax",
                    )
                    // Some QQ cookies are scoped to the parent domain rather
                    // than the host returned by CookieManager.getCookie().
                    manager.setCookie(
                        domain,
                        "$name=; Max-Age=0; Path=/; Domain=.qq.com; SameSite=Lax",
                    )
                }
            }
            manager.flush()
        }
    }
}
