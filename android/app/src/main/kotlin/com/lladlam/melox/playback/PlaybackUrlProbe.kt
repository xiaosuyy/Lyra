package com.lladlam.melox.playback

import android.util.Log
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 「解析成功 ≠ 能播」的统一探测。
 *
 * 第三方（Meting / gdstudio、LX 脚本）经常返回过期或被 CDN 拒绝的地址；
 * 直接交给 Media3 只会得到 `Source error 404` 并弹「播放失败，请稍后重试」。
 * 这里用一次普通 GET（只读响应头就断开）判断是否真的可播：
 * - 2xx：可用；
 * - 416：服务器不支持 Range，但资源存在，仍视为可用；
 * - 403/404/5xx/超时：不可用，调用方应换下一个源。
 */
internal object PlaybackUrlProbe {
    private const val TAG = "MeloXUrlProbe"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .followRedirects(true)
            // Probed URLs come from third-party resolvers/scripts and must be
            // internet addresses. Guarded DNS re-checks every redirect hop at
            // connect time, so a public URL cannot bounce the probe into
            // loopback/LAN/link-local space.
            .dns(com.lladlam.melox.core.network.SsrfGuard.publicDns)
            .build()
    }

    fun isPlayable(url: String, headers: Map<String, String> = emptyMap()): Boolean = runCatching {
        val guard = com.lladlam.melox.core.network.SsrfGuard
        if (!guard.isAllowedLiteralUrl(url, com.lladlam.melox.core.network.SsrfGuard.Policy.PublicOnly)) return@runCatching false
        val safeHeaders = guard.stripSensitiveHeaders(url, headers)
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "MeloX-Android")
            .apply { safeHeaders.forEach { (name, value) -> header(name, value) } }
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            Log.d(TAG, "Probe ${response.request.url.host} -> ${response.code}")
            response.isSuccessful || response.code == 416
        }
    }.onFailure { error ->
        Log.w(TAG, "Probe failed: ${error.javaClass.simpleName}")
    }.getOrDefault(false)
}
