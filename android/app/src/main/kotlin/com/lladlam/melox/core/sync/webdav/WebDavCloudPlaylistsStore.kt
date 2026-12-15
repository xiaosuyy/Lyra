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

    /** 全量替换（同步落地语义）。 */
    fun replaceForSync(context: Context, items: List<CloudPlaylist>) = synchronized(writeLock) {
        write(context, items)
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
            backupCorruptValue(context, raw)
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

    private fun backupCorruptValue(context: Context, raw: String) {
        if (raw.isBlank()) return
        val backupKey = "$KeyEntries.corrupt_backup"
        if (prefs(context).getString(backupKey, null) == null) {
            prefs(context).edit().putString(backupKey, raw).apply()
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
}
