package com.lladlam.melox.playback

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.lladlam.melox.ui.glass.MeloXToast

/**
 * 播放链路里唯一的用户可见反馈出口。
 *
 * 之前无音源 / 空列表这些分支只是 `return` 或者写一行 Log，界面上完全没反应，
 * 用户只能以为「点了没用」。这里统一收口成一句短提示。
 * 同一句话在 [THROTTLE_MS] 内不重复弹，避免自动切歌或连续点歌时刷屏。
 */
object MeloXPlaybackNotice {
    private const val TAG = "MeloXPlaybackNotice"
    private const val THROTTLE_MS = 3_000L

    const val EMPTY_QUEUE = "这个列表还没有歌曲"
    const val NO_SOURCE = "没有找到可播放的音源"
    const val OFFLINE_NO_DOWNLOADS = "离线状态下没有可播放的已下载歌曲"
    const val NETWORK_UNAVAILABLE = "网络不可用，暂时无法播放"
    const val NEED_MEMBERSHIP = "该歌曲需要会员或版权权限"
    const val LOGIN_EXPIRED = "登录状态已失效，请重新登录后再播放"
    const val PLAYBACK_FAILED = "播放失败，请稍后重试"
    const val REGION_RESTRICTED = "当前地区不可播放"
    const val COPYRIGHT_RESTRICTED = "当前版权不可播放"
    const val RATE_LIMITED = "请求过于频繁，请稍后重试"
    const val RESOLVE_TIMEOUT = "音源解析超时，请稍后重试"
    const val MODE_OFF = "自动换源已关闭，当前歌曲无可播放音源"
    const val CONSENT_OFF = "第三方音源未授权，当前歌曲无可播放音源"

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var lastMessage: String? = null

    @Volatile
    private var lastShownAtMs = 0L

    fun show(context: Context, message: String?) {
        val text = message?.takeIf { it.isNotBlank() } ?: return
        val now = SystemClock.elapsedRealtime()
        synchronized(this) {
            if (text == lastMessage && now - lastShownAtMs < THROTTLE_MS) return
            lastMessage = text
            lastShownAtMs = now
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            showNow(context, text)
        } else {
            mainHandler.post { showNow(context, text) }
        }
    }

    private fun showNow(context: Context, text: String) {
        runCatching { MeloXToast.show(context.applicationContext, text) }
            .onFailure { Log.w(TAG, "Unable to show playback notice", it) }
    }

    /**
     * 把播放器抛出的错误翻译成一句用户读得懂的话。
     * 音源解析失败（[com.lladlam.melox.core.audio.NeteasePlaybackUnavailableException]）
     * 在 ExoPlayer 里会被包成 [androidx.media3.common.PlaybackException]，
     * 原始中文文案留在 cause 链里，所以整条链都参与匹配。
     */
    /**
     * The specific provider reason buried in the cause chain (e.g. Qishui
     * spade-encrypted audio, region/copyright/membership), or null when the
     * chain only carries generic player text. Callers show this instead of
     * collapsing every failure to "暂无可播放音源".
     */
    fun specificReason(error: Throwable?): String? =
        messageChain(error).lineSequence()
            .map(String::trim)
            .firstOrNull { line ->
                line.length in 6..120 &&
                    !line.startsWith("Source error") &&
                    !line.contains("ExoPlayer") &&
                    listOf(
                        "汽水", "加密", "地区", "版权", "会员", "权限", "登录",
                        "试听", "本地", "格式", "暂不支持", "没有返回", "未返回",
                    ).any(line::contains)
            }

    fun describe(error: Throwable?, offline: Boolean): String {
        // Structured resolver reason wins: membership/region/copyright/
        // login/mode/consent/offline/rate/timeout stay distinct instead
        // of flattening into "没有可播放音源".
        structuredReason(error)?.let { reason ->
            return when (reason) {
                PlaybackFailureReason.Membership -> NEED_MEMBERSHIP
                PlaybackFailureReason.Region -> REGION_RESTRICTED
                PlaybackFailureReason.Copyright -> COPYRIGHT_RESTRICTED
                PlaybackFailureReason.LoginRequired -> LOGIN_EXPIRED
                PlaybackFailureReason.ModeOff -> MODE_OFF
                PlaybackFailureReason.ConsentOff -> CONSENT_OFF
                PlaybackFailureReason.MembershipOnlyRestricted -> MODE_OFF
                PlaybackFailureReason.Offline -> NETWORK_UNAVAILABLE
                PlaybackFailureReason.Network -> NETWORK_UNAVAILABLE
                PlaybackFailureReason.RateLimited -> RATE_LIMITED
                PlaybackFailureReason.Timeout -> RESOLVE_TIMEOUT
                PlaybackFailureReason.Unavailable -> NO_SOURCE
            }
        }
        val chain = messageChain(error)
        return when {
            // Specific provider reason (Qishui encrypted, etc.) beats generic.
            !offline && specificReason(error) != null -> specificReason(error)!!
            offline && chain.contains("下载") -> OFFLINE_NO_DOWNLOADS
            offline -> NETWORK_UNAVAILABLE
            chain.contains("音源") || chain.contains("没有可播放") || chain.contains("版权") -> NO_SOURCE
            chain.contains("会员") || chain.contains("付费") || chain.contains("VIP") ||
                chain.contains("权限") -> NEED_MEMBERSHIP
            chain.contains("登录") || chain.contains("cookie") -> LOGIN_EXPIRED
            else -> PLAYBACK_FAILED
        }
    }

    private fun structuredReason(error: Throwable?): PlaybackFailureReason? {
        var current = error
        var depth = 0
        while (current != null && depth++ < 8) {
            when (current) {
                is PlaybackSkipException -> return current.reason
                is PlaybackHoldException -> return current.reason
            }
            current = current.cause
        }
        return null
    }

    private fun messageChain(error: Throwable?): String = buildString {
        var current = error
        var depth = 0
        while (current != null && depth++ < 8) {
            current.message?.takeIf(String::isNotBlank)?.let { append(it).append('\n') }
            current = current.cause
        }
    }
}
