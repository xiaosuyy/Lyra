package com.lladlam.melox.playback

import android.content.Context
import com.lladlam.melox.core.music.provider.ThirdPartyMusicSourceConsentStore

/**
 * 「失败时自动换源」三档开关。
 *
 * - [Off]：只用官方解析，失败按原有语义处理；
 * - [MembershipOnly]：仅当官方明确返回会员/版权/地区限制时才兜底（保守）；
 * - [Smart]：官方失败（含无可播放音源）就用第三方竞速 + 跨平台匹配（默认）。
 *
 * 旧版本使用两个布尔（`cross_provider_unavailable_fallback` 与
 * `membership_fallback_only`），这里做一次性迁移，并持续回写旧键保证降级兼容。
 */
enum class PlaybackFallbackMode(val storageValue: String, val label: String) {
    Off("off", "关闭"),
    MembershipOnly("membership", "仅失败兜底"),
    Smart("smart", "智能"),
    ;

    companion object {
        fun fromStorage(value: String?): PlaybackFallbackMode =
            entries.firstOrNull { it.storageValue == value?.trim()?.lowercase() } ?: Smart
    }
}

object PlaybackFallbackModeStore {
    private const val PreferencesName = "melox_playback"
    private const val KeyMode = "fallback_mode"

    fun read(context: Context): PlaybackFallbackMode {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
        prefs.getString(KeyMode, null)?.let { return PlaybackFallbackMode.fromStorage(it) }
        // 迁移旧的两个布尔。
        val legacyCrossProvider = prefs.getBoolean("cross_provider_unavailable_fallback", false)
        val legacyMembershipOnly = ThirdPartyMusicSourceConsentStore.membershipFallbackOnly(app)
        val migrated = when {
            !legacyCrossProvider -> PlaybackFallbackMode.Off
            legacyMembershipOnly -> PlaybackFallbackMode.MembershipOnly
            else -> PlaybackFallbackMode.Smart
        }
        prefs.edit().putString(KeyMode, migrated.storageValue).apply()
        return migrated
    }

    fun write(context: Context, mode: PlaybackFallbackMode) {
        val app = context.applicationContext
        app.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE).edit()
            .putString(KeyMode, mode.storageValue)
            // 回写旧键：旧版本/旧代码仍能读到一致状态。
            .putBoolean("cross_provider_unavailable_fallback", mode != PlaybackFallbackMode.Off)
            .apply()
        ThirdPartyMusicSourceConsentStore.setMembershipFallbackOnly(
            app,
            mode == PlaybackFallbackMode.MembershipOnly,
        )
    }

    fun enabled(context: Context): Boolean = read(context) != PlaybackFallbackMode.Off

    fun membershipOnly(context: Context): Boolean = read(context) == PlaybackFallbackMode.MembershipOnly
}
