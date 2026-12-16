package com.lladlam.melox.playback

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * App-local per-song playback stats（单曲播放统计），语义对齐 Lyra 的
 * playbackStats + playbackStatBuckets：
 *  - 曲级：播放次数 + 最近播放时间（MeloX 不采集收听时长，无 totalListenMs）；
 *  - 日桶：按本地零点聚合的当日播放次数，供后续按日统计页使用；
 *  - clearedAt：清空统计的时间戳，早于它的记录在合并时被丢弃
 *    （"清空统计"跨设备生效的锚点）。
 *
 * 合并策略（[mergeForSync] / [mergeBucketsForSync]）：按身份 key 取各项最大值，
 * 而非相加——双端各自累计后取 max 保证幂等（A↔B 反复合并结果一致），代价是
 * 无法区分两台设备各自的贡献（Lyra 用 counter shard 做真累加，MeloX 没有那套
 * 分片基建，取 max 是不引入重复计数的最近似方案）。
 */
object MeloXPlaybackStatsStore {
    private const val PreferencesName = "melox_playback_stats"
    private const val KeyTracks = "tracks"
    private const val KeyBuckets = "buckets"
    private const val KeyClearedAt = "cleared_at"
    private const val MaxTrackStats = 2000
    private const val MaxBuckets = 8000

    private val revisionState = mutableIntStateOf(0)
    private val writeLock = Any()

    /** Observable for Compose screens that render the stats. */
    val revision: Int get() = revisionState.intValue

    data class TrackStat(
        /**
         * 播放身份 key = Lyra stableKey（"songId|channel|"，本地歌曲为
         * "local|resourceId"），与 WebDAV 快照的 SyncTrackStat.identityKey
         * 直接对应，本地歌曲不上云。
         */
        val identityKey: String,
        val playCount: Int,
        val lastPlayedAt: Long,
        /** 曲名（写快照填 SyncTrackStat.name），缺失为空。 */
        val name: String = "",
        val artist: String = "",
        val album: String = "",
        val coverUrl: String = "",
        val durationMs: Long = 0L,
    )

    data class DayBucket(
        /** 本地零点的毫秒时间戳。 */
        val dayStartAt: Long,
        val identityKey: String,
        val playCount: Int,
        val name: String = "",
        val artist: String = "",
        val album: String = "",
        val coverUrl: String = "",
        val durationMs: Long = 0L,
    )

    /** External wholesale replacement (local backup import): refresh UI. */
    fun notifyExternalChange() { revisionState.intValue++ }

    fun clearedAt(context: Context): Long =
        // Defensive: a wrong-typed value (old backup / repurposed key)
        // must not ClassCastException on every stats read.
        (prefs(context).all[KeyClearedAt] as? Number)?.toLong() ?: 0L

    fun trackStats(context: Context): List<TrackStat> = synchronized(writeLock) { readTracks(context) }

    fun dayBuckets(context: Context): List<DayBucket> = synchronized(writeLock) { readBuckets(context) }

    /** 一次真实出声播放记一次。identityKey 用 [statsKeyOf] 产出的 Lyra stableKey。 */
    fun record(
        context: Context,
        identityKey: String,
        playedAt: Long = System.currentTimeMillis(),
        name: String = "",
        artist: String = "",
        album: String = "",
        coverUrl: String = "",
        durationMs: Long = 0L,
    ) = synchronized(writeLock) {
        if (identityKey.isBlank()) return@synchronized
        val app = context.applicationContext
        val existingTracks = readTracks(app)
        val existing = existingTracks.firstOrNull { it.identityKey == identityKey }
        val tracks = existingTracks.filterNot { it.identityKey == identityKey }
        val updated = (listOf(
            TrackStat(
                identityKey,
                // Increment, never reset to 1: the old code deleted the row
                // and rewrote playCount=1 on every play.
                (existing?.playCount ?: 0) + 1,
                maxOf(playedAt, existing?.lastPlayedAt ?: 0L),
                name = name.ifBlank { existing?.name.orEmpty() },
                artist = artist.ifBlank { existing?.artist.orEmpty() },
                album = album.ifBlank { existing?.album.orEmpty() },
                coverUrl = coverUrl.ifBlank { existing?.coverUrl.orEmpty() },
                durationMs = durationMs.takeIf { it > 0L } ?: existing?.durationMs ?: 0L,
            ),
        ) + tracks)
        .sortedByDescending { it.lastPlayedAt }
        .take(MaxTrackStats)
        writeTracks(app, updated)

        val buckets = readBuckets(app).toMutableList()
        val dayStartAt = dayStartOf(playedAt)
        val index = buckets.indexOfFirst { it.dayStartAt == dayStartAt && it.identityKey == identityKey }
        if (index >= 0) {
            buckets[index] = buckets[index].copy(
                playCount = buckets[index].playCount + 1,
                name = buckets[index].name.ifBlank { name },
                artist = buckets[index].artist.ifBlank { artist },
                album = buckets[index].album.ifBlank { album },
                coverUrl = buckets[index].coverUrl.ifBlank { coverUrl },
                durationMs = buckets[index].durationMs.takeIf { it > 0L } ?: durationMs,
            )
        } else {
            buckets += DayBucket(
                dayStartAt, identityKey, 1,
                name = name, artist = artist, album = album,
                coverUrl = coverUrl, durationMs = durationMs,
            )
        }
        writeBuckets(app, buckets.sortedByDescending { it.dayStartAt }.take(MaxBuckets))
        revisionState.intValue++
        runCatching {
            com.lladlam.melox.core.sync.webdav.WebDavSyncManager.get(app).markSyncDirtyOnly()
        }
    }

    /** 本地歌曲用 "local|resourceId"（不上云），在线源用 Lyra stableKey。 */
    fun statsKeyOf(channel: String, audioId: String): String =
        if (channel == "local") {
            "local|$audioId"
        } else {
            com.lladlam.melox.core.sync.webdav.WebDavLyraCodec.stableKeyOf(
                com.lladlam.melox.core.sync.webdav.WebDavLyraCodec.lyraChannelOf(channel),
                audioId,
            )
        }

    /** 清空统计：本地归零并推进 clearedAt，早于该时间的远端记录在合并时被丢弃。 */
    fun clear(context: Context) = synchronized(writeLock) {
        val app = context.applicationContext
        prefs(app).edit {
            putString(KeyTracks, "[]")
            putString(KeyBuckets, "[]")
            putLong(KeyClearedAt, System.currentTimeMillis())
        }
        revisionState.intValue++
        runCatching {
            com.lladlam.melox.core.sync.webdav.WebDavSyncManager.get(app).markLocalDataChanged()
        }
    }

    /** Account switch (replace/clear): wipe stats and the clearedAt anchor. */
    fun clearForAccountChange(context: Context) = synchronized(writeLock) {
        val app = context.applicationContext
        prefs(app).edit {
            putString(KeyTracks, "[]")
            putString(KeyBuckets, "[]")
            putLong(KeyClearedAt, 0L)
        }
        revisionState.intValue++
    }

    /** 同步落地远端更晚的清空时间戳（早于它的统计在合并时被丢弃）。 */
    fun restoreClearedAt(context: Context, timestamp: Long) = synchronized(writeLock) {
        if (timestamp <= clearedAt(context)) return@synchronized
        val app = context.applicationContext
        // A newer clear from another device must actually clear local rows,
        // not just move the anchor while stale stats re-upload.
        val keptTracks = readTracks(app).filter { it.lastPlayedAt > timestamp }
        val keptBuckets = readBuckets(app).filter { it.dayStartAt + 86_400_000L > timestamp }
        prefs(app).edit { putLong(KeyClearedAt, timestamp) }
        writeTracks(app, keptTracks)
        writeBuckets(app, keptBuckets)
        revisionState.intValue++
    }

    /** WebDAV 恢复：曲级统计按身份 key 取各项最大值。返回有变化的条数。 */
    fun mergeForSync(context: Context, incoming: List<TrackStat>, playbackStatsClearedAt: Long): Int =
        synchronized(writeLock) {
            val app = context.applicationContext
            val clearedAt = maxOf(clearedAt(app), playbackStatsClearedAt)
            val current = readTracks(app)
                .filter { it.lastPlayedAt > clearedAt }
                .associateBy { it.identityKey }.toMutableMap()
            var changed = 0
            incoming.forEach { remote ->
                if (remote.lastPlayedAt <= clearedAt) return@forEach
                val existing = current[remote.identityKey]
                if (existing == null || remote.playCount > existing.playCount ||
                    remote.lastPlayedAt > existing.lastPlayedAt
                ) {
                    current[remote.identityKey] = TrackStat(
                        identityKey = remote.identityKey,
                        // Max, not sum: without per-device counter shards a sum
                        // double-counts on every re-merge. Record() increments
                        // correctly, so counts grow and converge to the busiest
                        // device instead of being stuck at 1.
                        playCount = maxOf(remote.playCount, existing?.playCount ?: 0),
                        lastPlayedAt = maxOf(remote.lastPlayedAt, existing?.lastPlayedAt ?: 0L),
                        name = remote.name.ifBlank { existing?.name.orEmpty() },
                        artist = remote.artist.ifBlank { existing?.artist.orEmpty() },
                        album = remote.album.ifBlank { existing?.album.orEmpty() },
                        coverUrl = remote.coverUrl.ifBlank { existing?.coverUrl.orEmpty() },
                        durationMs = remote.durationMs.takeIf { it > 0L } ?: existing?.durationMs ?: 0L,
                    )
                    changed++
                }
            }
            if (changed > 0 || current.size != readTracks(app).size) {
                writeTracks(app, current.values.sortedByDescending { it.lastPlayedAt }.take(MaxTrackStats))
                revisionState.intValue++
            }
            changed
        }

    fun mergeBucketsForSync(context: Context, incoming: List<DayBucket>, playbackStatsClearedAt: Long): Int =
        synchronized(writeLock) {
            val app = context.applicationContext
            val clearedAt = maxOf(clearedAt(app), playbackStatsClearedAt)
            val current = readBuckets(app)
                .filter { it.dayStartAt + 86_400_000L > clearedAt }
                .associateBy { it.dayStartAt to it.identityKey }.toMutableMap()
            var changed = 0
            incoming.forEach { bucket ->
                if (bucket.dayStartAt + 86_400_000L <= clearedAt) return@forEach
                val key = bucket.dayStartAt to bucket.identityKey
                val existing = current[key]
                if (existing == null || bucket.playCount > existing.playCount) {
                    current[key] = DayBucket(
                        dayStartAt = bucket.dayStartAt,
                        identityKey = bucket.identityKey,
                        playCount = maxOf(bucket.playCount, existing?.playCount ?: 0),
                        name = bucket.name.ifBlank { existing?.name.orEmpty() },
                        artist = bucket.artist.ifBlank { existing?.artist.orEmpty() },
                        album = bucket.album.ifBlank { existing?.album.orEmpty() },
                        coverUrl = bucket.coverUrl.ifBlank { existing?.coverUrl.orEmpty() },
                        durationMs = bucket.durationMs.takeIf { it > 0L } ?: existing?.durationMs ?: 0L,
                    )
                    changed++
                }
            }
            if (changed > 0 || current.size != readBuckets(app).size) {
                writeBuckets(app, current.values.sortedByDescending { it.dayStartAt }.take(MaxBuckets))
                revisionState.intValue++
            }
            changed
        }

    fun dayStartOf(timeMs: Long): Long {
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = timeMs
        calendar.set(Calendar.HOUR_OF_DAY, 0)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        return calendar.timeInMillis
    }

    private fun readTracks(context: Context): List<TrackStat> {
        val raw = prefs(context).getString(KeyTracks, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: run {
            backupCorruptValue(context, KeyTracks, raw)
            return emptyList()
        }
        return buildList {
            for (index in 0 until array.length()) {
                val value = array.optJSONObject(index) ?: continue
                val key = value.optString("key").takeIf(String::isNotBlank) ?: continue
                add(
                    TrackStat(
                        key,
                        value.optInt("playCount").coerceIn(0, 1_000_000),
                        value.optLong("lastPlayedAt"),
                        name = value.optString("name"),
                        artist = value.optString("artist"),
                        album = value.optString("album"),
                        coverUrl = value.optString("coverUrl"),
                        durationMs = value.optLong("durationMs", 0L),
                    ),
                )
            }
        }
    }

    private fun writeTracks(context: Context, stats: List<TrackStat>) {
        val array = JSONArray()
        stats.take(MaxTrackStats).forEach { stat ->
            array.put(
                JSONObject()
                    .put("key", stat.identityKey)
                    .put("playCount", stat.playCount)
                    .put("lastPlayedAt", stat.lastPlayedAt)
                    .put("name", stat.name)
                    .put("artist", stat.artist)
                    .put("album", stat.album)
                    .put("coverUrl", stat.coverUrl)
                    .put("durationMs", stat.durationMs),
            )
        }
        prefs(context).edit { putString(KeyTracks, array.toString()) }
    }

    private fun readBuckets(context: Context): List<DayBucket> {
        val raw = prefs(context).getString(KeyBuckets, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: run {
            backupCorruptValue(context, KeyBuckets, raw)
            return emptyList()
        }
        return buildList {
            for (index in 0 until array.length()) {
                val value = array.optJSONObject(index) ?: continue
                val key = value.optString("key").takeIf(String::isNotBlank) ?: continue
                add(
                    DayBucket(
                        value.optLong("dayStartAt"),
                        key,
                        value.optInt("playCount").coerceIn(0, 1_000_000),
                        name = value.optString("name"),
                        artist = value.optString("artist"),
                        album = value.optString("album"),
                        coverUrl = value.optString("coverUrl"),
                        durationMs = value.optLong("durationMs", 0L),
                    ),
                )
            }
        }
    }

    private fun writeBuckets(context: Context, buckets: List<DayBucket>) {
        val array = JSONArray()
        buckets.take(MaxBuckets).forEach { bucket ->
            array.put(
                JSONObject()
                    .put("dayStartAt", bucket.dayStartAt)
                    .put("key", bucket.identityKey)
                    .put("playCount", bucket.playCount)
                    .put("name", bucket.name)
                    .put("artist", bucket.artist)
                    .put("album", bucket.album)
                    .put("coverUrl", bucket.coverUrl)
                    .put("durationMs", bucket.durationMs),
            )
        }
        prefs(context).edit { putString(KeyBuckets, array.toString()) }
    }

    private fun backupCorruptValue(context: Context, key: String, raw: String) {
        if (raw.isBlank()) return
        prefs(context).edit { putString("$key.corrupt_backup", raw) }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
}
