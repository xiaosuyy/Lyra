package com.lladlam.melox.core.music.provider

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import androidx.core.content.edit
import com.lladlam.melox.core.music.model.optJsonString
import org.json.JSONArray
import org.json.JSONObject

/**
 * App-owned「关注艺人」列表。与 [MeloXUnifiedFavorites] 同一设计立场：不依赖
 * 任何音源账号，跨源添加，带完整展示元数据，供 WebDAV 同步与账号页展示。
 *
 * 现阶段没有按源拉取关注列表的入口，艺人来自账号页的手动添加与 WebDAV
 * 合并；后续接入 provider.followedArtists 时只需把结果交给 [mergeForSync]。
 */
object MeloXFollowedArtistsStore {
    private const val PreferencesName = "melox_followed_artists"
    private const val KeyEntries = "entries"
    private const val KeyTombstones = "deleted_keys"
    private const val MaxEntries = 500
    private const val MaxTombstones = 500

    private val revisionState = mutableIntStateOf(0)
    private val writeLock = Any()

    /** Observable for Compose screens that render the artist list. */
    val revision: Int get() = revisionState.intValue

    data class Entry(
        /** 来源标识："manual"（账号页手动添加）或音源 id（netease / qqmusic…）。 */
        val sourceValue: String,
        /** 平台艺人 id；手动添加时为空串。 */
        val resourceId: String,
        val name: String,
        val artworkUrl: String?,
        val addedAtMs: Long,
    ) {
        /** 身份 key：有平台 id 用 id，否则按名字归一化（跨设备手动添加也能合并）。 */
        val key: String
            get() = if (resourceId.isNotBlank()) {
                "$sourceValue:$resourceId"
            } else {
                "$sourceValue:${name.trim().lowercase()}"
            }
    }

    fun entries(context: Context): List<Entry> = synchronized(writeLock) { read(context) }

    /** 手动添加一位艺人（按名字）。已存在时返回 false；重加会清掉对应墓碑。 */
    fun add(context: Context, name: String): Boolean = synchronized(writeLock) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return@synchronized false
        val current = read(context)
        val key = Entry("manual", "", trimmed, null, 0L).key
        if (current.any { it.key == key }) return@synchronized false
        write(
            context,
            listOf(Entry("manual", "", trimmed, null, System.currentTimeMillis())) + current,
        )
        val tombstones = readTombstones(context).toMutableMap()
        if (tombstones.remove(key) != null) writeTombstones(context, tombstones)
        true
    }

    /** 取消关注：记删除墓碑，同步后另一台设备也会移除同一位艺人。 */
    fun remove(context: Context, key: String) = synchronized(writeLock) {
        val current = read(context)
        if (current.none { it.key == key }) return@synchronized
        write(context, current.filterNot { it.key == key })
        val tombstones = readTombstones(context).toMutableMap()
        tombstones[key] = System.currentTimeMillis()
        writeTombstones(
            context,
            tombstones.entries.sortedByDescending { it.value }.take(MaxTombstones).associate { it.toPair() },
        )
    }

    fun tombstones(context: Context): Map<String, Long> = readTombstones(context)

    fun restoreTombstones(context: Context, incoming: Map<String, Long>) {
        if (incoming.isEmpty()) return
        val merged = readTombstones(context).toMutableMap()
        incoming.forEach { (key, at) -> merged[key] = maxOf(merged[key] ?: 0L, at) }
        writeTombstones(
            context,
            merged.entries.sortedByDescending { it.value }.take(MaxTombstones).associate { it.toPair() },
        )
    }

    /**
     * WebDAV 恢复。`incoming` 是合并后的**全量**清单：远端艺人按身份并集并入本地
     * （墓碑覆盖的不加），本机多出来、且墓碑覆盖的艺人一并移除（另一台设备取消
     * 了关注）。返回新增数量。
     */
    fun mergeForSync(context: Context, incoming: List<Entry>): Int = synchronized(writeLock) {
        val tombstones = readTombstones(context)
        val current = read(context)
        val known = current.mapTo(HashSet()) { it.key }
        val additions = incoming
            .filter { it.key !in known && it.key !in tombstones }
            .distinctBy { it.key }
        val incomingKeys = incoming.mapTo(HashSet()) { it.key }
        val toRemove = current
            .filter { it.key !in incomingKeys && it.key in tombstones }
            .mapTo(HashSet()) { it.key }
        if (additions.isEmpty() && toRemove.isEmpty()) return@synchronized 0
        val updated = current.filterNot { it.key in toRemove } + additions
        // 远端顺序按其 addedAt 排进本地时间线头部无意义，统一 append 到末尾、
        // 由展示层按 addedAt 排序。
        write(context, updated)
        additions.size
    }

    private fun read(context: Context): List<Entry> {
        val raw = prefs(context).getString(KeyEntries, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val value = array.optJSONObject(index) ?: continue
                val name = value.optJsonString("name").orEmpty()
                if (name.isEmpty()) continue
                add(
                    Entry(
                        sourceValue = value.optJsonString("source") ?: "manual",
                        resourceId = value.optJsonString("id").orEmpty(),
                        name = name,
                        artworkUrl = value.optJsonString("artwork"),
                        addedAtMs = value.optLong("addedAt", 0L),
                    ),
                )
            }
        }.take(MaxEntries)
    }

    private fun write(context: Context, entries: List<Entry>) {
        val array = JSONArray()
        entries.take(MaxEntries).forEach { entry ->
            array.put(
                JSONObject()
                    .put("source", entry.sourceValue)
                    .put("id", entry.resourceId)
                    .put("name", entry.name)
                    .put("artwork", entry.artworkUrl.orEmpty())
                    .put("addedAt", entry.addedAtMs),
            )
        }
        prefs(context).edit { putString(KeyEntries, array.toString()) }
        revisionState.intValue++
    }

    private fun readTombstones(context: Context): Map<String, Long> {
        val raw = prefs(context).getString(KeyTombstones, null) ?: return emptyMap()
        val value = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        return buildMap { value.keys().forEach { key -> put(key, value.optLong(key)) } }
    }

    private fun writeTombstones(context: Context, tombstones: Map<String, Long>) {
        val value = JSONObject()
        tombstones.forEach { (key, at) -> value.put(key, at) }
        prefs(context).edit { putString(KeyTombstones, value.toString()) }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
}
