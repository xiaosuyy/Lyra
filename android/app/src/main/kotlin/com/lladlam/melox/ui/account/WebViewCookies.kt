package com.lladlam.melox.ui.account

import android.webkit.CookieManager

/**
 * Clears WebView cookies for one site only, by expiring each cookie name on
 * both the host and parent-domain variants. Never use removeAllCookies():
 * CookieManager is shared app-wide, so that would sign the user out of every
 * other service's web session (Bilibili/QQ/YouTube/...).
 */
internal fun clearWebViewCookiesForSite(urls: List<String>, domains: List<String>) {
    val manager = CookieManager.getInstance()
    val names = linkedSetOf<String>()
    urls.forEach { url ->
        runCatching { manager.getCookie(url) }.getOrNull().orEmpty()
            .split(';')
            .forEach { part ->
                val name = part.substringBefore('=').trim()
                if (name.isNotEmpty()) names += name
            }
    }
    if (names.isEmpty()) return
    val anchor = urls.first()
    names.forEach { name ->
        domains.forEach { domain ->
            manager.setCookie(
                anchor,
                "$name=; Path=/; Domain=$domain; Max-Age=0; " +
                    "Expires=Thu, 01 Jan 1970 00:00:00 GMT",
            )
        }
    }
    manager.flush()
}

internal fun clearNeteaseWebCookies() = clearWebViewCookiesForSite(
    urls = listOf("https://music.163.com/", "https://interface.music.163.com/"),
    domains = listOf(".music.163.com", "music.163.com", ".163.com"),
)

internal fun clearBilibiliWebCookies() = clearWebViewCookiesForSite(
    urls = listOf(
        "https://www.bilibili.com/",
        "https://passport.bilibili.com/",
        "https://api.bilibili.com/",
        "https://bilibili.com/",
    ),
    domains = listOf(".bilibili.com", "bilibili.com"),
)

/** Records the signed-in NetEase main account for favorites-mirror safety. */
internal fun noteNeteaseMainLogin(context: android.content.Context, accountId: Long) {
    if (accountId > 0L) {
        com.lladlam.melox.core.music.provider.MeloXUnifiedFavorites
            .noteCurrentNeteaseAccount(context.applicationContext, accountId)
    }
}
