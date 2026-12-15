package com.lladlam.melox.playback

import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicResourceId
import java.util.concurrent.ConcurrentHashMap

/**
 * 记录「播放时实际用的那条音频地址」，供下载复用。
 *
 * 背景：有些歌官方接口拿不到下载地址（会员/版权），播放是靠跨源兜底（例如 B 站）
 * 成功的；下载时再解析一遍可能因为匿名态、风控或匹配失败而拿不到同样的链接。
 * 播放既然已经解析成功，就把它记下来，下载优先复用，做到「播的什么源就下什么源」。
 *
 * 条目按 曲目 + 请求音质 + 账号 键控：换音质或换账号（登出 VIP / 登录后）
 * 不能复用旧条目，否则会出现「切了无损还下 128k」「登出后完整版还能下」。
 * 未传 quality/accountKey 的旧调用方落到 legacy 键，且只能被同样未带键
 * 的查找命中；带键查找必须完全一致，绝不跨音质/账号复用。
 *
 * [Entry.actualQuality] 只记来源真实报告的音质，未知保持 null，
 * 绝不用请求音质冒充。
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
        /** 记录时请求的音质档；旧调用方未传时为 null。 */
        val requestedQuality: AudioQualityTier? = null,
        /** 来源真实报告的实际音质；未知为 null，不回填请求档。 */
        val actualQuality: AudioQualityTier? = null,
        /** 记录时的账号标识（auth key）；匿名/旧调用方为 null。 */
        val accountKey: String? = null,
    )

    private const val MaxAgeMs = 15L * 60L * 1000L
    private const val MaxEntries = 128
    private val entries = ConcurrentHashMap<String, Entry>()

    private fun key(
        id: MusicResourceId,
        quality: AudioQualityTier?,
        accountKey: String?,
    ): String = id.sourceId.value + "|" + id.value +
        "|q=" + (quality?.name ?: "*") +
        "|a=" + (accountKey?.takeIf(String::isNotBlank) ?: "*")

    fun record(
        id: MusicResourceId,
        url: String,
        headers: Map<String, String>,
        expiresAtMs: Long?,
        isPreview: Boolean = false,
        requestedQuality: AudioQualityTier? = null,
        actualQuality: AudioQualityTier? = null,
        accountKey: String? = null,
    ) {
        if (url.isBlank()) return
        if (url.startsWith("content://", ignoreCase = true) || url.startsWith("file://", ignoreCase = true)) return
        prune()
        entries[key(id, requestedQuality, accountKey)] = Entry(
            url = url,
            headers = headers,
            expiresAtMs = expiresAtMs,
            recordedAtMs = System.currentTimeMillis(),
            isPreview = isPreview,
            requestedQuality = requestedQuality,
            actualQuality = actualQuality,
            accountKey = accountKey?.takeIf(String::isNotBlank),
        )
        prune()
    }

    /**
     * Hard cap + cleanup on every record: expired/aged entries go first,
     * then oldest-first until within [MaxEntries]. The old age-only sweep
     * let the map grow unbounded while entries were fresh.
     */
    private fun prune() {
        val now = System.currentTimeMillis()
        entries.entries.removeIf { (_, entry) ->
            now - entry.recordedAtMs > MaxAgeMs ||
                (entry.expiresAtMs != null && now >= entry.expiresAtMs)
        }
        while (entries.size > MaxEntries) {
            val oldest = entries.entries.minByOrNull { it.value.recordedAtMs } ?: break
            entries.remove(oldest.key, oldest.value)
        }
    }

    fun find(
        id: MusicResourceId,
        requireFull: Boolean = false,
        requestedQuality: AudioQualityTier? = null,
        accountKey: String? = null,
    ): Entry? {
        // Keyed lookup is exact only: a legacy unkeyed entry must not
        // satisfy a quality/account-scoped download find (that was the
        // "always miss or wrong tier/account" reuse bug). Callers must
        // pass the same quality + account key used at record time.
        val entryKey = key(id, requestedQuality, accountKey)
        val entry = entries[entryKey] ?: return null
        if (requireFull && entry.isPreview) return null
        val now = System.currentTimeMillis()
        if (now - entry.recordedAtMs > MaxAgeMs) {
            entries.remove(entryKey, entry)
            return null
        }
        val expiresAt = entry.expiresAtMs
        if (expiresAt != null && now >= expiresAt) {
            entries.remove(entryKey, entry)
            return null
        }
        return entry
    }

    fun clear(id: MusicResourceId) {
        val prefix = id.sourceId.value + "|" + id.value + "|"
        entries.keys.removeIf { it.startsWith(prefix) }
    }

    fun clearAll() = entries.clear()

    /** 账号切换/登出时清掉该账号的全部条目，防止权益泄漏到匿名态。 */
    fun clearAccount(accountKey: String?) {
        val target = accountKey?.takeIf(String::isNotBlank) ?: return
        entries.entries.removeIf { it.value.accountKey == target }
    }
}
