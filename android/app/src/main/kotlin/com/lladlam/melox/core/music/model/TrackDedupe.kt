package com.lladlam.melox.core.music.model

/**
 * 跨页面共用的「同一首歌只显示一条」去重规则。
 *
 * 判定同一首歌：标题 + 歌手 + 时长桶（5 秒），避免同名不同版本被合并
 * （现场版/伴奏版通常时长差得更多）。
 *
 * 保留优先级：
 * 1. 音质更高（先看 [MusicTrack.bestQuality]，没有就比 [MusicTrack.bestBitrate]）；
 * 2. 音质相同、或双方都没有音质信息时，保留「更新」的那条（由调用方传入时间）。
 */
object TrackDedupe {
    private const val DurationBucketMs = 5_000L

    private fun normalize(value: String): String =
        value.lowercase().filter { it.isLetterOrDigit() }

    /** 稳定的去重 key；时长缺失时用 -1 桶（不与其他桶合并）。 */
    fun songKey(title: String, artistText: String, durationMs: Long?): String {
        val bucket = durationMs?.takeIf { it > 0L }?.div(DurationBucketMs) ?: -1L
        return normalize(title) + "|" + normalize(artistText) + "|" + bucket
    }

    fun songKey(track: MusicTrack): String =
        songKey(track.title, track.artistText, track.durationMs)

    /** 数值越大音质越高；完全未知时为 -1。 */
    fun qualityScore(track: MusicTrack): Long {
        val bitrate = track.bestBitrate?.toLong() ?: 0L
        val tier = track.bestQuality
            ?: return if (bitrate > 0L) bitrate else -1L
        return (tier.ordinal + 1) * 1_000_000L + bitrate
    }

    /**
     * 按 [songKey] 去重，保留音质更高的一条；音质相同（或都没有音质信息）时
     * 保留 [recency] 更大的一条。结果保持首次出现的顺序。
     */
    fun dedupe(
        tracks: List<MusicTrack>,
        recency: (MusicTrack) -> Long = { 0L },
    ): List<MusicTrack> {
        if (tracks.size <= 1) return tracks
        val best = LinkedHashMap<String, MusicTrack>()
        tracks.forEach { track ->
            val key = songKey(track)
            val current = best[key]
            if (current == null) {
                best[key] = track
                return@forEach
            }
            val newScore = qualityScore(track)
            val oldScore = qualityScore(current)
            if (newScore > oldScore || (newScore == oldScore && recency(track) > recency(current))) {
                best[key] = track
            }
        }
        return best.values.toList()
    }
}
