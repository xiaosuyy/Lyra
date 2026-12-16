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

    /** External wholesale replacement (local backup import): refresh UI. */
    fun notifyExternalChange() { revisionState.intValue++ }

    fun entries(context: Context): List<Entry> = read(context.applicationContext)

    /**
     * 展示用列表：同一首歌（标题+歌手+时长桶）只保留最近播放的一条。
     *
     * 跨设备同步回来时 mediaId 可能不同（老队列的数字 id 与带 melox: 前缀的 id），
     * 只按 mediaId 去重会显示两遍；这里按歌曲身份合并，保留 playedAtMs 更新的记录。
     */
    fun dedupedEntries(context: Context): List<Entry> {
        val tombstones = readTombstones(context.applicationContext)
        val entries = read(context.applicationContext).filter { entry ->
            val deletedAt = lyraKeyOf(entry)?.let(tombstones::get)
            deletedAt == null || entry.playedAtMs > deletedAt
        }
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
     * Display merge with a server-side recent list (e.g. NetEase recent):
     * local delete tombstones win, same logical song dedupes to the newest.
     * UI must use this instead of concatenating lists, otherwise a deleted
     * entry immediately reappears from the server copy.
     */
    fun mergedDisplayEntries(context: Context, serverEntries: List<Entry>): List<Entry> {
        val tombstones = readTombstones(context.applicationContext)
        val best = LinkedHashMap<String, Entry>()
        (read(context.applicationContext) + serverEntries).forEach { entry ->
            val deletedAt = lyraKeyOf(entry)?.let(tombstones::get)
            if (deletedAt != null && entry.playedAtMs <= deletedAt) return@forEach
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

    /** Account switch (replace/clear): drop entries + tombstones. */
    @Synchronized
    fun clearForAccountChange(context: Context) {
        val app = context.applicationContext
        prefs(app).edit().putString(KeyEntries, "[]").putString(KeyTombstones, "{}").apply()
        revisionState.intValue++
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
        val app = context.applicationContext
        val tombstones = readTombstones(app)
        val current = read(app)
        // Authoritative for syncable entries: the merged list is the union, so
        // a syncable local entry missing from it was deleted (tombstone) or
        // truncated past MaxEntries — keeping it creates zombie history that
        // re-uploads forever. Non-syncable entries (local files) are kept.
        // An empty merged list therefore clears syncable zombies too.
        val byId = current
            .filter { lyraKeyOf(it) == null }
            .associateBy { it.mediaId }
            .toMutableMap()
        var added = 0
        var changed = byId.size != current.size
        incoming.forEach { remote ->
            val lyraKey = lyraKeyOf(remote)
            val deletedAt = lyraKey?.let(tombstones::get)
            if (deletedAt != null && remote.playedAtMs <= deletedAt) return@forEach
            val existing = current.firstOrNull { it.mediaId == remote.mediaId }
                ?: byId[remote.mediaId]
            if (existing == null) added++
            // Always take the merged entry so playedAt/resume updates persist
            // even when the entry already existed locally.
            if (byId[remote.mediaId] != remote) changed = true
            byId[remote.mediaId] = remote
        }
        // Dedupe same logical song under different mediaIds, newest wins.
        val deduped = LinkedHashMap<String, Entry>()
        byId.values.forEach { entry ->
            val key = TrackDedupe.songKey(
                entry.title,
                entry.artist,
                entry.durationMs.takeIf { it > 0L },
            )
            val existing = deduped[key]
            if (existing == null || entry.playedAtMs > existing.playedAtMs) deduped[key] = entry
        }
        val result = deduped.values.sortedByDescending { it.playedAtMs }.take(MaxEntries)
        if (!changed && result == current) return 0
        write(app, result)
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
        val logicalKey = TrackDedupe.songKey(
            entry.title,
            entry.artist,
            entry.durationMs.takeIf { it > 0L },
        )
        val updated = (listOf(entry) + read(app).filterNot {
            it.mediaId == item.mediaId ||
                TrackDedupe.songKey(it.title, it.artist, it.durationMs.takeIf { d -> d > 0L }) == logicalKey
        }).take(MaxEntries)
        write(app, updated)
        revisionState.intValue++
        // History changed: mark dirty for the next sync without scheduling a
        // quick sync on every single play.
        runCatching {
            com.lladlam.melox.core.sync.webdav.WebDavSyncManager.get(app).markSyncDirtyOnly()
        }
    }

    /**
     * Records a play start without a MediaItem (DLNA cast, reporter-side
     * start write). Same dedupe/tombstone semantics as [record]: a fresh
     * play after a delete resurrects the entry via its newer playedAt.
     * An existing entry's standardJson is preserved when the new write
     * does not carry one, so plugin tracks stay reconstructable.
     */
    @Synchronized
    fun recordEntry(
        context: Context,
        mediaId: String,
        sourceValue: String?,
        resourceId: String?,
        title: String,
        artist: String,
        album: String,
        artworkUrl: String?,
        durationMs: Long,
        resumePositionMs: Long = 0L,
        playedAtMs: Long = System.currentTimeMillis(),
    ) {
        if (mediaId.isBlank() || title.isBlank()) return
        if (sourceValue == null && resourceId == null) return
        val app = context.applicationContext
        val current = read(app)
        val logicalKey = TrackDedupe.songKey(
            title, artist, durationMs.takeIf { it > 0L },
        )
        val existing = current.firstOrNull {
            it.mediaId == mediaId ||
                TrackDedupe.songKey(it.title, it.artist, it.durationMs.takeIf { d -> d > 0L }) == logicalKey
        }
        val entry = Entry(
            mediaId = mediaId,
            sourceValue = sourceValue ?: existing?.sourceValue,
            resourceId = resourceId ?: existing?.resourceId,
            title = title,
            artist = artist.ifBlank { existing?.artist.orEmpty() },
            album = album.ifBlank { existing?.album.orEmpty() },
            artworkUrl = artworkUrl?.takeIf(String::isNotBlank) ?: existing?.artworkUrl,
            durationMs = durationMs.takeIf { it > 0L } ?: existing?.durationMs ?: 0L,
            standardJson = existing?.standardJson,
            playedAtMs = playedAtMs,
            resumePositionMs = resumePositionMs.coerceAtLeast(0L),
        )
        val updated = (listOf(entry) + current.filterNot {
            it.mediaId == mediaId ||
                TrackDedupe.songKey(it.title, it.artist, it.durationMs.takeIf { d -> d > 0L }) == logicalKey
        }).take(MaxEntries)
        write(app, updated)
        revisionState.intValue++
        runCatching {
            com.lladlam.melox.core.sync.webdav.WebDavSyncManager.get(app).markSyncDirtyOnly()
        }
    }

    /**
     * Updates only the resume position (and playedAt, so sync merge keeps
     * the freshest progress) of an existing entry. Called on a throttle
     * from progress samples so resume never lags a whole threshold behind
     * the actual position. No revision bump: the list itself did not
     * change shape.
     */
    @Synchronized
    fun updateResumePosition(context: Context, mediaId: String, resumePositionMs: Long) {
        if (mediaId.isBlank() || resumePositionMs < 0L) return
        val app = context.applicationContext
        val current = read(app)
        val index = current.indexOfFirst { it.mediaId == mediaId }
        if (index < 0) return
        val existing = current[index]
        if (existing.resumePositionMs == resumePositionMs) return
        val updated = current.toMutableList()
        updated[index] = existing.copy(
            resumePositionMs = resumePositionMs,
            playedAtMs = maxOf(existing.playedAtMs, System.currentTimeMillis()),
        )
        write(app, updated)
        runCatching {
            com.lladlam.melox.core.sync.webdav.WebDavSyncManager.get(app).markSyncDirtyOnly()
        }
    }

    /** 手动删除一条最近播放（记墓碑，同步后另一台设备也会删掉同一条）。 */
    @Synchronized
    fun remove(context: Context, entry: Entry) {
        val app = context.applicationContext
        val current = read(app)
        val logicalKey = TrackDedupe.songKey(
            entry.title,
            entry.artist,
            entry.durationMs.takeIf { it > 0L },
        )
        val variants = current.filter {
            it.mediaId == entry.mediaId ||
                TrackDedupe.songKey(it.title, it.artist, it.durationMs.takeIf { d -> d > 0L }) == logicalKey
        }
        if (variants.isEmpty()) return
        val variantIds = variants.mapTo(HashSet()) { it.mediaId }
        write(app, current.filterNot { it.mediaId in variantIds })
        val now = System.currentTimeMillis()
        val records = readTombstoneRecords(app).toMutableMap()
        (variants + entry).forEach { variant ->
            lyraKeyOf(variant)?.let { key ->
                records[key] = TombstoneRecord(now, records[key]?.deviceId.orEmpty())
            }
        }
        if (records.isNotEmpty()) writeTombstoneRecords(app, records)
        revisionState.intValue++
        runCatching {
            com.lladlam.melox.core.sync.webdav.WebDavSyncManager.get(app).markLocalDataChanged()
        }
    }

    /** 删除墓碑：mediaId → 删除时间（毫秒）。 */
    fun tombstones(context: Context): Map<String, Long> = readTombstones(context.applicationContext)

    fun restoreTombstones(context: Context, incoming: Map<String, Long>) {
        restoreTombstoneRecords(
            context,
            incoming.mapValues { (_, at) -> TombstoneRecord(at, "") },
        )
    }

    data class TombstoneRecord(val deletedAt: Long, val deviceId: String)

    /** Tombstones with the deleting device preserved (sync convergence). */
    fun tombstoneRecords(context: Context): Map<String, TombstoneRecord> =
        readTombstoneRecords(context.applicationContext)

    fun restoreTombstoneRecords(context: Context, incoming: Map<String, TombstoneRecord>) {
        if (incoming.isEmpty()) return
        val app = context.applicationContext
        val merged = readTombstoneRecords(app).toMutableMap()
        incoming.forEach { (id, record) ->
            val existing = merged[id]
            merged[id] = when {
                existing == null -> record
                record.deletedAt > existing.deletedAt -> record
                record.deletedAt == existing.deletedAt && existing.deviceId.isBlank() -> record
                else -> existing
            }
        }
        writeTombstoneRecords(app, merged)
    }

    /**
     * 一条最近播放的 Lyra 身份 stableKey（id|channel|）。没有可信来源
     * 信息（本地文件等）的条目返回 null——这类条目不进 WebDAV 快照。
     */
    fun lyraKeyOf(entry: Entry): String? = WebDavLyraCodec.entryLyraKey(entry)

    private fun readTombstones(context: Context): Map<String, Long> =
        readTombstoneRecords(context).mapValues { it.value.deletedAt }

    private fun readTombstoneRecords(context: Context): Map<String, TombstoneRecord> {
        val raw = prefs(context).getString(KeyTombstones, null) ?: return emptyMap()
        val value = runCatching { JSONObject(raw) }.getOrNull() ?: run {
            backupCorruptValue(context, KeyTombstones, raw)
            return emptyMap()
        }
        return buildMap {
            value.keys().forEach { key ->
                val entry = value.optJSONObject(key)
                if (entry != null) {
                    put(key, TombstoneRecord(entry.optLong("deletedAt"), entry.optString("deviceId")))
                } else {
                    // Legacy format: bare deletedAt number.
                    put(key, TombstoneRecord(value.optLong(key), ""))
                }
            }
        }
    }

    private fun writeTombstoneRecords(context: Context, tombstones: Map<String, TombstoneRecord>) {
        val value = JSONObject()
        tombstones.forEach { (id, record) ->
            value.put(
                id,
                JSONObject()
                    .put("deletedAt", record.deletedAt)
                    .put("deviceId", record.deviceId),
            )
        }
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
        // Always keep the latest corrupt payload, not only the first.
        prefs(context).edit().putString("$key.corrupt_backup", raw).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
}