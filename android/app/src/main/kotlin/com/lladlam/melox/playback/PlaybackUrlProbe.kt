package com.lladlam.melox.playback

import android.util.Log
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

internal enum class PlaybackProbeVerdict { Playable, Rejected, RateLimited }

internal data class PlaybackProbeOutcome(
    val verdict: PlaybackProbeVerdict,
    val httpStatus: Int? = null,
    val contentType: String? = null,
    val retryAfterMs: Long? = null,
    /** Total resource bytes when known (Content-Range total or length). */
    val totalBytes: Long? = null,
)

/**
 * 「解析成功 ≠ 能播」的统一探测。
 *
 * 第三方（Meting / gdstudio、LX 脚本）经常返回过期或被 CDN 拒绝的地址；
 * 直接交给 Media3 只会得到 `Source error 404` 并弹「播放失败，请稍后重试」。
 * 这里用一次普通 GET（只读响应头就断开）判断是否真的可播：
 * - 2xx 且 Content-Type / 长度像音频：可用；
 * - 416：服务器不支持 Range，但资源存在，仍视为可用；
 * - HTML/JSON 错误页、图片、过短的响应体：不可用（错误页不能赢竞速）；
 * - 429：单独标记，调用方做全局退避 + per-source 冷却；
 * - 403/404/5xx/超时：不可用，调用方应换下一个源。
 *
 * 探测耗时计入调用方的总 deadline：[probe] 的 timeoutMs 是硬上限，
 * 通过 OkHttp call timeout 真正取消底层请求，而不是只放弃等待。
 */
internal object PlaybackUrlProbe {
    private const val TAG = "MeloXUrlProbe"

    /** 小于这个长度的响应不可能是整首歌（连 30 秒试听都远大于此）。 */
    private const val MinPlausibleAudioBytes = 16L * 1024L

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
            // Credential headers are scoped to the host the resolver named:
            // strip them on cross-host / downgrade redirect hops (OkHttp
            // only does this for Authorization). Tag carries the origin.
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                val origin = request.tag(String::class.java)
                val builder = request.newBuilder()
                if (origin != null) {
                    val allowed = com.lladlam.melox.core.network.SsrfGuard
                        .stripCrossHostHeaders(
                            origin, request.url.toString(),
                            request.headers.names().associateWith { request.header(it).orEmpty() })
                    if (allowed.size != request.headers.size) {
                        request.headers.names().forEach { name ->
                            if (name !in allowed) builder.removeHeader(name)
                        }
                    }
                }
                chain.proceed(builder.build())
            }
            .build()
    }

    fun isPlayable(url: String, headers: Map<String, String> = emptyMap()): Boolean =
        probe(url, headers).verdict == PlaybackProbeVerdict.Playable

    fun probe(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Long = 4_000L,
    ): PlaybackProbeOutcome {
        if (timeoutMs <= 0L) return PlaybackProbeOutcome(PlaybackProbeVerdict.Rejected)
        return runCatching {
            val guard = com.lladlam.melox.core.network.SsrfGuard
            if (!guard.isAllowedLiteralUrl(url, com.lladlam.melox.core.network.SsrfGuard.Policy.PublicOnly)) {
                return@runCatching PlaybackProbeOutcome(PlaybackProbeVerdict.Rejected)
            }
            val safeHeaders = guard.stripSensitiveHeaders(url, headers)
                .filterKeys { !it.equals("Range", ignoreCase = true) }
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "MeloX-Android")
                .tag(String::class.java, url)
                .apply { safeHeaders.forEach { (name, value) -> header(name, value) } }
                // Bounded Range probe: never pull a whole song to check it.
                .header("Range", "bytes=0-1023")
                .get()
                .build()
            val call = client.newCall(request)
            // The probe counts against the caller's deadline; enforce it on
            // the socket, not just by abandoning the wait.
            call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
            call.execute().use { response ->
                val contentType = response.body.contentType()
                    ?.let { "${it.type}/${it.subtype}".lowercase() }
                Log.d(TAG, "Probe ${response.request.url.host} -> ${response.code} $contentType")
                val totalBytes = parseContentRangeTotal(response.header("Content-Range"))
                    ?: response.body.contentLength().takeIf {
                        it > 0L && response.code != 206
                    }
                when {
                    response.code == 429 -> PlaybackProbeOutcome(
                        verdict = PlaybackProbeVerdict.RateLimited,
                        httpStatus = response.code,
                        contentType = contentType,
                        retryAfterMs = parseRetryAfterMs(response.header("Retry-After")),
                    )
                    response.code == 416 -> PlaybackProbeOutcome(
                        PlaybackProbeVerdict.Playable, response.code, contentType,
                        totalBytes = parseContentRangeTotal(
                            response.header("Content-Range")),
                    )
                    !response.isSuccessful -> PlaybackProbeOutcome(
                        PlaybackProbeVerdict.Rejected, response.code, contentType,
                    )
                    !isPlausibleAudio(contentType, totalBytes ?: -1L) ->
                        PlaybackProbeOutcome(
                            PlaybackProbeVerdict.Rejected, response.code, contentType,
                            totalBytes = totalBytes,
                        )
                    else -> PlaybackProbeOutcome(
                        PlaybackProbeVerdict.Playable, response.code, contentType,
                        totalBytes = totalBytes,
                    )
                }
            }
        }.onFailure { error ->
            Log.w(TAG, "Probe failed: ${error.javaClass.simpleName}")
        }.getOrDefault(PlaybackProbeOutcome(PlaybackProbeVerdict.Rejected))
    }

    /**
     * HTML/JSON/XML 错误页和图片即使返回 200 也不是音频；长度已知且过短
     * 同样拒绝。无 Content-Type 的 CDN 仍放行（不少签名 CDN 不给类型），
     * 但长度校验照常生效。
     */
    internal fun isPlausibleAudio(contentType: String?, contentLength: Long): Boolean {
        if (contentLength in 1 until MinPlausibleAudioBytes) return false
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (mime.isEmpty()) return true
        return when {
            mime.startsWith("audio/") || mime.startsWith("video/") -> true
            mime in setOf(
                "application/octet-stream",
                "binary/octet-stream",
                "application/vnd.apple.mpegurl",
                "application/x-mpegurl",
                "application/mp4",
                "application/ogg",
            ) -> true
            // text/html、application/json、image/* 等一律不是可播音频。
            else -> false
        }
    }

    /**
     * Probe candidates in parallel inside one racer budget; returns the
     * earliest-listed playable index or -1. Serial probing let one slow
     * CDN eat the whole fast-stage budget. All probes share [deadlineMs]
     * via their OkHttp call timeout; stragglers are not waited on.
     */
    fun probeParallel(
        candidates: List<Pair<String, Map<String, String>>>,
        deadlineMs: Long,
    ): Int {
        if (candidates.isEmpty()) return -1
        val remaining = deadlineMs - System.currentTimeMillis()
        if (remaining <= 0L) return -1
        if (candidates.size == 1) {
            val (url, headers) = candidates.single()
            return if (probe(url, headers, remaining).verdict ==
                PlaybackProbeVerdict.Playable
            ) 0 else -1
        }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(
            minOf(candidates.size, 8),
        ) { runnable -> Thread(runnable, "melox-url-probe").apply { isDaemon = true } }
        return try {
            val completion =
                java.util.concurrent.ExecutorCompletionService<Pair<Int, PlaybackProbeOutcome>>(pool)
            candidates.forEachIndexed { index, (url, headers) ->
                completion.submit(java.util.concurrent.Callable {
                    index to probe(url, headers, remaining)
                })
            }
            var winner = -1
            repeat(candidates.size) {
                val waitMs = deadlineMs - System.currentTimeMillis()
                if (waitMs <= 0L) return@repeat
                val done = completion.poll(waitMs, TimeUnit.MILLISECONDS)
                    ?: return@repeat
                val (index, outcome) = runCatching { done.get() }.getOrNull()
                    ?: return@repeat
                if (outcome.verdict == PlaybackProbeVerdict.Playable &&
                    (winner < 0 || index < winner)
                ) {
                    winner = index
                    if (winner == 0) return winner
                }
            }
            winner
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * Parallel probe returning every candidate's outcome (same order),
     * for callers that must keep per-candidate verdicts: a 429 has to be
     * recorded against the exact source identity that produced it, and
     * probed total bytes are the tier proof — [probeParallel]'s bare
     * winner index would discard both. All probes share [deadlineMs]
     * via their OkHttp call timeout; a candidate that does not finish
     * inside it comes back Rejected, never waited on past the deadline.
     */
    fun probeParallelOutcomes(
        candidates: List<Pair<String, Map<String, String>>>,
        deadlineMs: Long,
    ): List<PlaybackProbeOutcome> {
        if (candidates.isEmpty()) return emptyList()
        val remaining = deadlineMs - System.currentTimeMillis()
        if (remaining <= 0L) {
            return candidates.map { PlaybackProbeOutcome(PlaybackProbeVerdict.Rejected) }
        }
        if (candidates.size == 1) {
            val (url, headers) = candidates.single()
            return listOf(probe(url, headers, remaining))
        }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(
            minOf(candidates.size, 8),
        ) { runnable -> Thread(runnable, "melox-url-probe").apply { isDaemon = true } }
        return try {
            val futures = candidates.map { (url, headers) ->
                pool.submit(java.util.concurrent.Callable {
                    probe(url, headers, remaining)
                })
            }
            futures.map { future ->
                val waitMs = deadlineMs - System.currentTimeMillis()
                if (future.isDone) {
                    runCatching { future.get() }
                        .getOrDefault(PlaybackProbeOutcome(PlaybackProbeVerdict.Rejected))
                } else if (waitMs <= 0L) {
                    PlaybackProbeOutcome(PlaybackProbeVerdict.Rejected)
                } else {
                    runCatching {
                        future.get(waitMs, TimeUnit.MILLISECONDS)
                    }.getOrDefault(PlaybackProbeOutcome(PlaybackProbeVerdict.Rejected))
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    /** Total from `Content-Range: bytes 0-1023/1234567` (or star-slash form). */
    internal fun parseContentRangeTotal(value: String?): Long? =
        value?.substringAfterLast('/')?.trim()?.toLongOrNull()?.takeIf { it > 0L }

    /** Retry-After 秒数形式；HTTP-date 形式不解析，返回 null 用默认退避。 */
    internal fun parseRetryAfterMs(value: String?): Long? =
        value?.trim()?.toLongOrNull()?.takeIf { it >= 0L }?.let { it * 1_000L }
}
