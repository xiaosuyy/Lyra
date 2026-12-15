package com.lladlam.melox.core.plugin

/** Comparisons use parsed permissions, never publisher descriptions. */
object PluginPermissions {
    fun expands(previous: PluginManifest, next: PluginManifest): Boolean =
        !previous.networkDomains.containsAll(next.networkDomains) ||
            !previous.capabilities.containsAll(next.capabilities) ||
            previous.authentication != next.authentication

    /** Human Chinese label for a capability; [PluginCapability.wireName] stays the protocol name. */
    fun capabilityLabel(capability: PluginCapability): String = when (capability) {
        PluginCapability.Search -> "搜索歌曲"
        PluginCapability.Playback -> "播放地址解析"
        PluginCapability.Lyrics -> "歌词"
        PluginCapability.Playlists -> "歌单"
        PluginCapability.Albums -> "专辑"
        PluginCapability.Artists -> "歌手"
        PluginCapability.Rankings -> "榜单"
        PluginCapability.HomeFeed -> "推荐页"
        PluginCapability.UserLibrary -> "我的音乐库"
        PluginCapability.Favorites -> "收藏"
        PluginCapability.Authentication -> "账号认证"
        PluginCapability.Download -> "下载"
        PluginCapability.Resolver -> "第三方回退解析"
    }

    fun authenticationLabel(type: String): String = when (type) {
        "apiToken" -> "API Token 凭据（手动导入）"
        "oauth2Pkce" -> "浏览器 OAuth 授权登录"
        "none" -> "无需登录"
        else -> "未知认证方式"
    }

    fun describe(manifest: PluginManifest): String = buildString {
        append("插件 API 版本：").append(manifest.apiVersion)
        append("\n能力：").append(
            manifest.capabilities.sortedBy { it.ordinal }
                .joinToString("、") { capabilityLabel(it) }
                .ifEmpty { "未声明任何能力，安装后不会提供搜索、播放等功能" },
        )
        append("\n可访问的网络域名：").append(
            manifest.networkDomains.sorted().joinToString("、").ifEmpty { "无网络权限" },
        )
        if (PluginCapability.Resolver in manifest.capabilities) {
            append("\n解析器：可返回任意 HTTP(S) 渐进式音频地址（不要求域名白名单）")
        }
        manifest.authentication?.let {
            append("\n账号认证：").append(authenticationLabel(it.type))
            append("\n凭据只会发往：").append(it.domains.sorted().joinToString("、").ifEmpty { "无" })
            if (it.domains.isNotEmpty()) append("\n凭据请求头：").append(it.header)
            it.oauth?.let { oauth ->
                append("\n授权页面：").append(oauth.authorizationEndpoint)
                append("\n令牌端点：").append(oauth.tokenEndpoint)
                append("\n授权范围：").append(oauth.scopes.joinToString("、").ifEmpty { "未声明" })
            }
        }
    }
}
