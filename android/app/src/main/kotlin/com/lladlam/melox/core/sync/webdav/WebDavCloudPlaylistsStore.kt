package com.lladlam.melox.core.sync.webdav

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import org.json.JSONArray
import org.json.JSONObject

/**
 * 云端歌单镜像：WebDAV 合并后的非系统歌单（Lyra 自建歌单，id > 0）落地的只读
 * 镜像，同步时原样透传回快照，避免回写把云端歌单清掉。
 *
 * 不用 [com.lladlam.melox.core.provider.local.LocalMusicRepository]：本地歌单的
 * trackKeys 只能引用本地文件的 fileKey，装不下云端在线歌；这里按 SyncSong JSON
 * 原样保存，展示时经 [WebDavLyraCodec.decodeSong] 重建可播放曲目。
 */
object WebDavCloudPlaylistsStore {
    private const val PreferencesName = "melox_cloud_playlists"
    private const val KeyEntries = "entries"
    private const val KeySongDeletions = "playlist_song_deletions"
    private const val KeyKnownRemoteIds = "known_remote_ids"
    private const val KeyKnownRemoteModifiedAts = "known_remote_modified_ats"
    private const val DeletedRetentionMs = 180L * 24 * 60 * 60 * 1000

    /** Lyra 系统歌单 id：本地文件歌单（镜像里透传但 UI 不展示）。 */
    const val LOCAL_FILES_PLAYLIST_ID = -1002L

    private val revisionState = mutableIntStateOf(0)

    /** Compose 侧观察：同步落地 / 编辑后自增，remember(revision) 即可刷新。 */
    val revision: Int get() = revisionState.intValue

    data class CloudPlaylist(
        val id: Long,
        val name: String,
        val songs: JSONArray,
        val createdAt: Long,
        val modifiedAt: Long,
        val isDeleted: Boolean,
        val songOrderVersion: Int,
    )

    /** 云端歌单总数（不含我喜欢 -1001 与 Lyra 本地文件歌单 -1002），墓碑除外。 */
    fun visibleCount(context: Context): Int = entries(context).count {
        it.id != WebDavLyraCodec.FAVORITES_PLAYLIST_ID &&
            it.id != LOCAL_FILES_PLAYLIST_ID &&
            !it.isDeleted
    }

    fun entries(context: Context): List<CloudPlaylist> = synchronized(writeLock) {
        read(context)
    }

    /** 全量替换（同步落地语义）。删除墓碑保留 180 天后清理。 */
    fun replaceForSync(context: Context, items: List<CloudPlaylist>) = synchronized(writeLock) {
        val cutoff = System.currentTimeMillis() - DeletedRetentionMs
        write(
            context,
            items.filterNot { it.isDeleted && it.modifiedAt in 1 until cutoff },
        )
    }

    /** Non-favorites playlist-song tombstones passed through untouched. */
    data class SongDeletion(
        val playlistId: Long,
        val songId: Long,
        val album: String,
        val deletedAt: Long,
        val deviceId: String,
        /** Logical-song key so unseen channel variants die too ("" if unknown). */
        val logicalKey: String = "",
    )

    fun songDeletions(context: Context): List<SongDeletion> = synchronized(writeLock) {
        val raw = prefs(context).getString(KeySongDeletions, null) ?: return@synchronized emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: run {
            backupCorruptValue(context, KeySongDeletions, raw)
            return@synchronized emptyList()
        }
        buildList {
            for (index in 0 until array.length()) {
                val value = array.optJSONObject(index) ?: continue
                add(
                    SongDeletion(
                        playlistId = value.optLong("playlistId"),
                        songId = value.optLong("songId"),
                        album = value.optString("album"),
                        deletedAt = value.optLong("deletedAt"),
                        deviceId = value.optString("deviceId"),
                        logicalKey = value.optString("logicalKey"),
                    ),
                )
            }
        }
    }

    fun replaceSongDeletions(context: Context, deletions: List<SongDeletion>) =
        synchronized(writeLock) {
            val cutoff = System.currentTimeMillis() - DeletedRetentionMs
            val array = JSONArray()
            deletions
                .filter { it.deletedAt >= cutoff }
                .sortedByDescending { it.deletedAt }
                .take(2_000)
                .forEach { deletion ->
                    array.put(
                        JSONObject()
                            .put("playlistId", deletion.playlistId)
                            .put("songId", deletion.songId)
                            .put("album", deletion.album)
                            .put("deletedAt", deletion.deletedAt)
                            .put("deviceId", deletion.deviceId)
                            .put("logicalKey", deletion.logicalKey),
                    )
                }
            prefs(context).edit().putString(KeySongDeletions, array.toString()).apply()
        }

    /**
     * Cloud playlist ids present in the last remote snapshot we merged.
     * An id that was remote-known and then vanishes from the remote was
     * hard-deleted there; without this record the local mirror would
     * resurrect it on every sync.
     */
    fun knownRemoteIds(context: Context): Set<Long> {
        val raw = prefs(context).getString(KeyKnownRemoteIds, null) ?: return emptySet()
        return raw.split(',').mapNotNull { it.trim().toLongOrNull() }.toSet()
    }

    fun saveKnownRemoteIds(context: Context, ids: Set<Long>) {
        prefs(context).edit().putString(KeyKnownRemoteIds, ids.joinToString(",")).apply()
    }

    /**
     * modifiedAt of each cloud playlist as last seen *on the remote*.
     * Hard-delete edit-wins compares the local mirror's modifiedAt against
     * this (edited since last remote sighting), not against the remote
     * snapshot's write time, which moves for unrelated reasons.
     */
    fun knownRemoteModifiedAts(context: Context): Map<Long, Long> {
        val raw = prefs(context).getString(KeyKnownRemoteModifiedAts, null)
            ?: return emptyMap()
        val value = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        return buildMap {
            value.keys().forEach { key ->
                key.toLongOrNull()?.let { id -> put(id, value.optLong(key)) }
            }
        }
    }

    fun saveKnownRemoteState(context: Context, modifiedAts: Map<Long, Long>) {
        val value = JSONObject()
        modifiedAts.forEach { (id, at) -> value.put(id.toString(), at) }
        prefs(context).edit()
            .putString(KeyKnownRemoteIds, modifiedAts.keys.joinToString(","))
            .putString(KeyKnownRemoteModifiedAts, value.toString())
            .apply()
    }

    // —— Local edits of the cloud mirror (UI wires entries; each edit bumps
    // modifiedAt so merge LWW carries it to Lyra/other devices). ——

    fun rename(context: Context, id: Long, name: String): Boolean = synchronized(writeLock) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return@synchronized false
        mutate(context, id) { it.copy(name = trimmed) }
    }

    /** Soft-delete: keep a tombstone so the deletion propagates. */
    fun delete(context: Context, id: Long): Boolean = synchronized(writeLock) {
        mutate(context, id) { it.copy(isDeleted = true, songs = JSONArray()) }
    }

    fun removeTrack(context: Context, id: Long, stableKey: String): Boolean =
        synchronized(writeLock) {
            var removed = false
            val ok = mutate(context, id) { playlist ->
                val kept = JSONArray()
                for (index in 0 until playlist.songs.length()) {
                    val song = playlist.songs.optJSONObject(index) ?: continue
                    val channel = WebDavLyraCodec.normalizeChannel(
                        song.optString("channelId").takeIf(String::isNotBlank),
                        song.optString("album").takeIf(String::isNotBlank),
                    ) ?: "netease"
                    val audio = song.optString("audioId").takeIf(String::isNotBlank)
                        ?: song.optLong("id").takeIf { it != 0L }?.toString()
                    val key = audio?.let { WebDavLyraCodec.stableKeyOf(channel, it) }
                    if (key == stableKey) {
                        removed = true
                        // Record a playlist-scoped tombstone for propagation.
                        val songId = WebDavLyraCodec.songIdOf(channel, audio)
                        val existing = songDeletions(context)
                        replaceSongDeletions(
                            context,
                            existing + SongDeletion(
                                playlistId = id,
                                songId = songId,
                                album = channel,
                                deletedAt = System.currentTimeMillis(),
                                deviceId = "",
                                logicalKey = WebDavSyncPayload.logicalKeyOfSongJson(song),
                            ),
                        )
                    } else {
                        kept.put(song)
                    }
                }
                playlist.copy(songs = kept)
            }
            ok && removed
        }

    private fun mutate(
        context: Context,
        id: Long,
        transform: (CloudPlaylist) -> CloudPlaylist,
    ): Boolean {
        val current = read(context)
        if (current.none { it.id == id && !it.isDeleted }) return false
        val now = System.currentTimeMillis()
        write(
            context,
            current.map { playlist ->
                if (playlist.id == id) {
                    transform(playlist).copy(modifiedAt = maxOf(now, playlist.modifiedAt + 1))
                } else {
                    playlist
                }
            },
        )
        runCatching { WebDavSyncManager.get(context).markLocalDataChanged() }
        return true
    }

    /** Account switch (replace/clear): drop mirror, passthrough, corrupt backups. */
    fun clearForAccountChange(context: Context) = synchronized(writeLock) {
        prefs(context).edit()
            .putString(KeyEntries, "[]")
            .putString(KeySongDeletions, "[]")
            .remove(KeyKnownRemoteIds)
            .remove(KeyKnownRemoteModifiedAts)
            .remove("$KeyEntries.corrupt_backup")
            .remove("$KeySongDeletions.corrupt_backup")
            .apply()
        revisionState.intValue++
    }

    /** True when a corrupt-backup payload is waiting (UI recovery entry). */
    fun hasCorruptBackup(context: Context): Boolean =
        !prefs(context).getString("$KeyEntries.corrupt_backup", null).isNullOrBlank() ||
            !prefs(context).getString("$KeySongDeletions.corrupt_backup", null).isNullOrBlank()

    /**
     * Restore mirror / song deletions from the corrupt backup when it is
     * actually parseable. Returns true if anything was restored; an
     * unparseable backup is kept untouched instead of silently dropped.
     */
    fun restoreFromCorruptBackup(context: Context): Boolean = synchronized(writeLock) {
        var restored = false
        for (key in listOf(KeyEntries, KeySongDeletions)) {
            val raw = prefs(context).getString("$key.corrupt_backup", null)
                ?.takeIf(String::isNotBlank) ?: continue
            if (runCatching { JSONArray(raw) }.isSuccess) {
                prefs(context).edit()
                    .putString(key, raw)
                    .remove("$key.corrupt_backup")
                    .apply()
                restored = true
            }
        }
        if (restored) revisionState.intValue++
        restored
    }

    private val writeLock = Any()

    /** 镜像原始数据存在但已损坏（解析失败）。手动备份覆盖远端前必须拦截。 */
    fun isCorrupt(context: Context): Boolean {
        val raw = prefs(context).getString(KeyEntries, null) ?: return false
        return raw.isNotBlank() && runCatching { JSONArray(raw) }.isFailure
    }

    private fun read(context: Context): List<CloudPlaylist> {
        val raw = prefs(context).getString(KeyEntries, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: run {
            // 损坏当空镜像后，手动备份会把远端云歌单清掉；先备份原始串。
            backupCorruptValue(context, KeyEntries, raw)
            return emptyList()
        }
        return buildList {
            for (index in 0 until array.length()) {
                val value = array.optJSONObject(index) ?: continue
                val id = value.optLong("id", 0L)
                if (id == 0L) continue
                add(
                    CloudPlaylist(
                        id = id,
                        name = value.optString("name"),
                        songs = value.optJSONArray("songs") ?: JSONArray(),
                        createdAt = value.optLong("createdAt", 0L),
                        modifiedAt = value.optLong("modifiedAt", 0L),
                        isDeleted = value.optBoolean("isDeleted", false),
                        songOrderVersion = value.optInt("songOrderVersion", 1),
                    ),
                )
            }
        }
    }

    private fun write(context: Context, items: List<CloudPlaylist>) {
        val array = JSONArray()
        items.forEach { item ->
            array.put(
                JSONObject()
                    .put("id", item.id)
                    .put("name", item.name)
                    .put("songs", item.songs)
                    .put("createdAt", item.createdAt)
                    .put("modifiedAt", item.modifiedAt)
                    .put("isDeleted", item.isDeleted)
                    .put("songOrderVersion", item.songOrderVersion),
            )
        }
        prefs(context).edit().putString(KeyEntries, array.toString()).apply()
        revisionState.intValue++
    }

    private fun backupCorruptValue(context: Context, key: String, raw: String) {
        if (raw.isBlank()) return
        // Keep the latest corrupt payload, but never overwrite a parseable
        // backup with an unparseable one (the only copy restore can use).
        val existing = prefs(context).getString("$key.corrupt_backup", null)
        if (!existing.isNullOrBlank() && existing != raw &&
            runCatching { JSONArray(existing) }.isSuccess &&
            runCatching { JSONArray(raw) }.isFailure
        ) {
            return
        }
        prefs(context).edit().putString("$key.corrupt_backup", raw).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
}
