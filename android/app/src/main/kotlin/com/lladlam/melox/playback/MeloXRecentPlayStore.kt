package com.lladlam.melox.playback

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import androidx.media3.common.MediaItem
import com.lladlam.melox.core.music.model.MeloXTrackJson
import com.lladlam.melox.core.sync.webdav.WebDavLyraCodec
import com.lladlam.melox.core.music.model.MusicAlbumRef
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.TrackDedupe
import com.lladlam.melox.core.music.model.SourceId
import com.lladlam.melox.core.music.model.cleanTrackId
import com.lladlam.melox.core.music.model.optJsonString
import org.json.JSONArray
import org.json.JSONObject

/**
 * App-local play history.
 *
 * NetEase's own recent list only covers one account/channel and the weblog
 * reporter in [MeloXPlaybackHistoryReporter] is upload-only, so 最近播放 needs
 * its own store: every channel that reaches [MeloXPlaybackService] (NetEase,
 * local files, QQ/Kugou and other providers) is recorded here with enough
 * MediaItem metadata to rebuild a playable [MusicTrack].
 */
internal object MeloXRecentPlayStore {
    private const val PreferencesName = "melox_recent_plays"
    private const val KeyEntries = "entries"
    private const val KeyTombstones = "deleted_media_ids"
    private const val MaxEntries = 500

    private val revisionState = mutableIntStateOf(0)

    /** Observable for Compose screens that render the recent list. */
    val revision: Int get() = revisionState.intValue

    data class Entry(
        val mediaId: String,
        val sourceValue: String?,
        val resourceId: String?,
        val title: String,
        val artist: String,
        val album: String,
        val artworkUrl: String?,
        val durationMs: Long,
        val standardJson: String?,
        val playedAtMs: Long,
        /** 记录时的播放进度（毫秒），跨设备续播用；0 表示未知。 */
        val resumePositionMs: Long = 0L,
    ) {
        fun toMusicTrack(): MusicTrack? {
            standardJson?.let { raw ->
                runCatching { MeloXTrackJson.decode(JSONObject(raw)) }.getOrNull()?.let { return it }
            }
            val sourceId = sourceValue?.cleanTrackId()?.let(SourceId::parse) ?: return null
            val resource = resourceId?.cleanTrackId() ?: return null
            return MusicTrack(
                id = MusicResourceId(sourceId, resource),
                title = title.ifBlank { "未知歌曲" },
                artists = artistNames(artist),
                album = album.takeIf(String::isNotBlank)?.let { MusicAlbumRef(name = it) },
                artworkUrl = artworkUrl?.takeIf(String::isNotBlank),
                durationMs = durationMs.takeIf { it > 0L },
            )
        }

        private fun artistNames(text: String): List<MusicArtistRef> =
            text.split('/')
                .map { it.trim() }
                .filter(String::isNotEmpty)
                .map { MusicArtistRef(name = it) }
                .ifEmpty { listOf(MusicArtistRef(name = "未知歌手")) }
    }

    fun entries(context: Context): List<Entry> = read(context.applicationContext)

    /**
     * 展示用列表：同一首歌（标题+歌手+时长桶）只保留最近播放的一条。
     *
     * 跨设备同步回来时 mediaId 可能不同（老队列的数字 id 与带 melox: 前缀的 id），
     * 只按 mediaId 去重会显示两遍；这里按歌曲身份合并，保留 playedAtMs 更新的记录。
     */
    fun dedupedEntries(context: Context): List<Entry> {
        val entries = read(context.applicationContext)
        if (entries.size <= 1) return entries
        val best = LinkedHashMap<String, Entry>()
        entries.forEach { entry ->
            val key = TrackDedupe.songKey(
                entry.title,
                entry.artist,
                entry.durationMs.takeIf { it > 0L },
            )
            val current = best[key]
            if (current == null || entry.playedAtMs > current.playedAtMs) best[key] = entry
        }
        return best.values.sortedByDescending { it.playedAtMs }
    }

    /**
     * WebDAV 同步恢复。`incoming` 是合并后的**全量**清单：
     *  - 远端/合并结果按 mediaId 并入本地，同一首歌取 playedAt 较新的一条；
     *  - 墓碑（删除时间晚于播放）过滤掉——重播晚于删除则复活；
     *  - 本机多出来、且被墓碑覆盖的条目一并删除（另一台设备删了这条记录）。
     * 结果按时间降序截断到 [MaxEntries]，一次落盘。
     *
     * @return 新增（本地此前没有）的条数。
     */
    @Synchronized
    fun restore(context: Context, incoming: List<Entry>): Int {
        if (incoming.isEmpty()) return 0
        val app = context.applicationContext
        val tombstones = readTombstones(app)
        val current = read(app)
        val byId = current.associateBy { it.mediaId }.toMutableMap()
        var added = 0
        incoming.forEach { remote ->
            val lyraKey = lyraKeyOf(remote)
            val deletedAt = lyraKey?.let(tombstones::get)
            if (deletedAt != null && remote.playedAtMs <= deletedAt) return@forEach
            val existing = byId[remote.mediaId]
            if (existing == null || remote.playedAtMs > existing.playedAtMs) {
                byId[remote.mediaId] = remote
                if (existing == null) added++
            }
        }
        var removed = 0
        byId.values.toList().forEach { entry ->
            if (incoming.none { it.mediaId == entry.mediaId }) {
                val deletedAt = lyraKeyOf(entry)?.let(tombstones::get)
                if (deletedAt != null && entry.playedAtMs <= deletedAt) {
                    byId.remove(entry.mediaId)
                    removed++
                }
            }
        }
        if (added == 0 && removed == 0 && byId.size == current.size) return 0
        write(app, byId.values.sortedByDescending { it.playedAtMs }.take(MaxEntries))
        revisionState.intValue++
        return added
    }

    /**
     * Records one actually-audible start. Called from the notification
     * thread (`markSongActuallyPlayed`), so it only touches in-memory state
     * plus an async prefs write.
     */
    @Synchronized
    fun record(context: Context, item: MediaItem, resumePositionMs: Long = 0L) {
        val app = context.applicationContext
        val metadata = item.mediaMetadata
        val extras = metadata.extras
        // 网易云老队列（SearchSong 直连）不写 SourceExtra/ResourceIdExtra，
        // 但 mediaId 本身能被 PlaybackTrackIdentity 还原（纯数字即网易云）。
        val identity = PlaybackTrackIdentity.decode(item.mediaId)
        val entry = Entry(
            mediaId = item.mediaId,
            sourceValue = extras?.getString(PlaybackTrackIdentity.SourceExtra)?.cleanTrackId()
                ?: identity?.sourceId?.value,
            resourceId = extras?.getString(PlaybackTrackIdentity.ResourceIdExtra)?.cleanTrackId()
                ?: identity?.value,
            title = extras?.getString(PlaybackTrackIdentity.TitleExtra)
                ?.takeIf(String::isNotBlank)
                ?: metadata.title?.toString().orEmpty(),
            artist = extras?.getString(PlaybackTrackIdentity.ArtistExtra)
                ?.takeIf(String::isNotBlank)
                ?: metadata.artist?.toString().orEmpty(),
            album = extras?.getString(PlaybackTrackIdentity.AlbumExtra)
                ?.takeIf(String::isNotBlank)
                ?: metadata.albumTitle?.toString().orEmpty(),
            artworkUrl = extras?.getString(PlaybackTrackIdentity.ArtworkExtra)
                ?.takeIf(String::isNotBlank)
                ?: metadata.artworkUri?.toString(),
            durationMs = extras?.getLong(PlaybackTrackIdentity.DurationMsExtra, 0L) ?: 0L,
            standardJson = extras?.getString(PlaybackTrackIdentity.TrackJsonExtra)?.cleanTrackId(),
            playedAtMs = System.currentTimeMillis(),
            resumePositionMs = resumePositionMs.coerceAtLeast(0L),
        )
        if (entry.sourceValue == null && entry.resourceId == null && entry.standardJson == null) {
            // Nothing identifies a playable track; such an entry could never
            // be reopened from the recent list, so don't keep it.
            return
        }
        val updated = (listOf(entry) + read(app).filterNot { it.mediaId == item.mediaId })
            .take(MaxEntries)
        write(app, updated)
        revisionState.intValue++
    }

    /** 手动删除一条最近播放（记墓碑，同步后另一台设备也会删掉同一条）。 */
    @Synchronized
    fun remove(context: Context, entry: Entry) {
        val app = context.applicationContext
        val current = read(app)
        if (current.none { it.mediaId == entry.mediaId }) return
        write(app, current.filterNot { it.mediaId == entry.mediaId })
        val lyraKey = WebDavLyraCodec.entryLyraKey(entry) ?: return
        val tombstones = readTombstones(app).toMutableMap()
        tombstones[lyraKey] = System.currentTimeMillis()
        writeTombstones(app, tombstones)
        revisionState.intValue++
    }

    /** 删除墓碑：mediaId → 删除时间（毫秒）。 */
    fun tombstones(context: Context): Map<String, Long> = readTombstones(context.applicationContext)

    fun restoreTombstones(context: Context, incoming: Map<String, Long>) {
        if (incoming.isEmpty()) return
        val app = context.applicationContext
        val merged = readTombstones(app).toMutableMap()
        incoming.forEach { (id, at) -> merged[id] = maxOf(merged[id] ?: 0L, at) }
        writeTombstones(app, merged)
    }

    /**
     * 一条最近播放的 Lyra 身份 stableKey（id|channel|）。没有可信来源
     * 信息（本地文件等）的条目返回 null——这类条目不进 WebDAV 快照。
     */
    fun lyraKeyOf(entry: Entry): String? = WebDavLyraCodec.entryLyraKey(entry)

    private fun readTombstones(context: Context): Map<String, Long> {
        val raw = prefs(context).getString(KeyTombstones, null) ?: return emptyMap()
        val value = runCatching { JSONObject(raw) }.getOrNull() ?: run {
            backupCorruptValue(context, KeyTombstones, raw)
            return emptyMap()
        }
        return buildMap { value.keys().forEach { key -> put(key, value.optLong(key)) } }
    }

    private fun writeTombstones(context: Context, tombstones: Map<String, Long>) {
        val value = JSONObject()
        tombstones.forEach { (id, at) -> value.put(id, at) }
        prefs(context).edit().putString(KeyTombstones, value.toString()).apply()
    }

    private fun read(context: Context): List<Entry> {
        val raw = prefs(context).getString(KeyEntries, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: run {
            // 解析失败当空表后，下一次 record 只写 1 条、历史全清；
            // 先把原始串备份到独立 key（保留第一份）再按空处理。
            backupCorruptValue(context, KeyEntries, raw)
            return emptyList()
        }
        return buildList {
            for (index in 0 until array.length()) {
                val value = array.optJSONObject(index) ?: continue
                val mediaId = value.optJsonString("mediaId") ?: continue
                add(
                    Entry(
                        mediaId = mediaId,
                        sourceValue = value.optJsonString("source"),
                        resourceId = value.optJsonString("resourceId"),
                        title = value.optJsonString("title").orEmpty(),
                        artist = value.optJsonString("artist").orEmpty(),
                        album = value.optJsonString("album").orEmpty(),
                        artworkUrl = value.optJsonString("artwork"),
                        durationMs = value.optLong("durationMs", 0L),
                        standardJson = value.optJsonString("standard"),
                        playedAtMs = value.optLong("playedAt", 0L),
                        resumePositionMs = value.optLong("resumeAt", 0L),
                    ),
                )
            }
        }
    }

    private fun write(context: Context, entries: List<Entry>) {
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(
                JSONObject()
                    .put("mediaId", entry.mediaId)
                    .put("source", entry.sourceValue)
                    .put("resourceId", entry.resourceId)
                    .put("title", entry.title)
                    .put("artist", entry.artist)
                    .put("album", entry.album)
                    .put("artwork", entry.artworkUrl)
                    .put("durationMs", entry.durationMs)
                    .put("standard", entry.standardJson)
                    .put("playedAt", entry.playedAtMs)
                    .put("resumeAt", entry.resumePositionMs),
            )
        }
        prefs(context).edit().putString(KeyEntries, array.toString()).apply()
    }

    private fun backupCorruptValue(context: Context, key: String, raw: String) {
        if (raw.isBlank()) return
        val backupKey = "$key.corrupt_backup"
        if (prefs(context).getString(backupKey, null) == null) {
            prefs(context).edit().putString(backupKey, raw).apply()
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
}