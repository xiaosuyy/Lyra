package com.lladlam.melox.playback

import com.lladlam.melox.core.music.model.MusicResourceId
import java.util.concurrent.ConcurrentHashMap

/**
 * 记录「播放时实际用的那条音频地址」，供下载复用。
 *
 * 背景：有些歌官方接口拿不到下载地址（会员/版权），播放是靠跨源兜底（例如 B 站）
 * 成功的；下载时再解析一遍可能因为匿名态、风控或匹配失败而拿不到同样的链接。
 * 播放既然已经解析成功，就把它记下来，下载优先复用，做到「播的什么源就下什么源」。
 *
 * 只在内存里保存，进程重启即失效；条目超过 15 分钟或已过期自动忽略。
 */
object LastPlayableSourceStore {
    data class Entry(
        val url: String,
        val headers: Map<String, String>,
        val expiresAtMs: Long?,
        val recordedAtMs: Long,
        /** 官方只给了试听片段时置 true：可以拿来先出声，但绝不能用于下载复用。 */
        val isPreview: Boolean = false,
    )

    private const val MaxAgeMs = 15L * 60L * 1000L
    private val entries = ConcurrentHashMap<String, Entry>()

    private fun key(id: MusicResourceId): String = id.sourceId.value + "|" + id.value

    fun record(
        id: MusicResourceId,
        url: String,
        headers: Map<String, String>,
        expiresAtMs: Long?,
        isPreview: Boolean = false,
    ) {
        if (url.isBlank()) return
        if (url.startsWith("content://", ignoreCase = true) || url.startsWith("file://", ignoreCase = true)) return
        entries[key(id)] = Entry(url, headers, expiresAtMs, System.currentTimeMillis(), isPreview)
        if (entries.size > 128) {
            val cutoff = System.currentTimeMillis() - MaxAgeMs
            entries.entries.removeIf { it.value.recordedAtMs < cutoff }
        }
    }

    fun find(id: MusicResourceId, requireFull: Boolean = false): Entry? {
        val entry = entries[key(id)] ?: return null
        if (requireFull && entry.isPreview) return null
        val now = System.currentTimeMillis()
        if (now - entry.recordedAtMs > MaxAgeMs) {
            entries.remove(key(id))
            return null
        }
        val expiresAt = entry.expiresAtMs
        if (expiresAt != null && now >= expiresAt) {
            entries.remove(key(id))
            return null
        }
        return entry
    }
}
