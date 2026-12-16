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

    /** External wholesale replacement (local backup import): refresh UI. */
    fun notifyExternalChange() { revisionState.intValue++ }

    fun entries(context: Context): List<Entry> = synchronized(writeLock) { read(context) }

    /** 手动添加一位艺人（按名字）。已存在时返回 false；重加会清掉对应墓碑。 */
    fun add(context: Context, name: String): Boolean = synchronized(writeLock) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return@synchronized false
        val current = read(context)
        val key = Entry("manual", "", trimmed, null, 0L).key
        // Same artist may already exist as a platform entry; adding a manual
        // duplicate makes unfollow delete one copy and the other resurrect.
        if (current.any { it.key == key || it.name.trim().lowercase() == trimmed.lowercase() }) {
            // Re-follow intent: clear tombstones AND refresh addedAtMs.
            // Clearing only locally is not enough — another device's older
            // tombstone (modifiedAt > our stale addedAt) would win the merge
            // and unfollow again. A fresh addedAt makes the follow win.
            val tombstones = readTombstones(context).toMutableMap()
            val cleared = tombstones.keys.removeAll {
                it == key || it.substringAfter(':', "").lowercase() == trimmed.lowercase()
            }
            if (cleared) writeTombstones(context, tombstones)
            val now = System.currentTimeMillis()
            write(
                context,
                current.map { entry ->
                    if (entry.key == key ||
                        entry.name.trim().lowercase() == trimmed.lowercase()
                    ) {
                        entry.copy(addedAtMs = maxOf(now, entry.addedAtMs))
                    } else {
                        entry
                    }
                },
            )
            scheduleSync(context)
            return@synchronized false
        }
        write(
            context,
            listOf(Entry("manual", "", trimmed, null, System.currentTimeMillis())) + current,
        )
        val tombstones = readTombstones(context).toMutableMap()
        if (tombstones.remove(key) != null) writeTombstones(context, tombstones)
        scheduleSync(context)
        true
    }

    /** 取消关注：记删除墓碑，同步后另一台设备也会移除同一位艺人。 */
    fun remove(context: Context, key: String) = synchronized(writeLock) {
        val current = read(context)
        val target = current.firstOrNull { it.key == key } ?: return@synchronized
        // Remove every identity variant of the same artist (manual + platform)
        // and tombstone each, otherwise the surviving copy resurrects on sync.
        val variants = current.filter {
            it.key == key || it.name.trim().lowercase() == target.name.trim().lowercase()
        }
        val variantKeys = variants.mapTo(HashSet()) { it.key }
        write(context, current.filterNot { it.key in variantKeys })
        val now = System.currentTimeMillis()
        val tombstones = readTombstones(context).toMutableMap()
        variantKeys.forEach { tombstones[it] = now }
        // Manual tombstone key is name-normalized exactly like Entry.key.
        tombstones["manual:${target.name.trim().lowercase()}"] = now
        writeTombstones(
            context,
            tombstones.entries.sortedByDescending { it.value }.take(MaxTombstones).associate { it.toPair() },
        )
        scheduleSync(context)
    }

    /** Account switch (replace/clear): drop entries + tombstones + corrupt backups. */
    fun clearForAccountChange(context: Context) = synchronized(writeLock) {
        prefs(context).edit {
            putString(KeyEntries, "[]")
            putString(KeyTombstones, "{}")
            remove("$KeyEntries.corrupt_backup")
            remove("$KeyTombstones.corrupt_backup")
        }
        revisionState.intValue++
    }

    /** True when a corrupt-backup payload is waiting (UI recovery entry). */
    fun hasCorruptBackup(context: Context): Boolean =
        !prefs(context).getString("$KeyEntries.corrupt_backup", null).isNullOrBlank() ||
            !prefs(context).getString("$KeyTombstones.corrupt_backup", null).isNullOrBlank()

    /**
     * Restore entries/tombstones from the corrupt backup when it is actually
     * parseable (e.g. backup taken for dropped entries, not broken JSON).
     * Returns true if anything was restored; an unparseable backup is kept
     * untouched for manual inspection instead of being silently dropped.
     */
    fun restoreFromCorruptBackup(context: Context): Boolean = synchronized(writeLock) {
        var restored = false
        prefs(context).getString("$KeyEntries.corrupt_backup", null)
            ?.takeIf(String::isNotBlank)
            ?.let { raw ->
                val parsed = runCatching { JSONArray(raw) }.getOrNull()
                if (parsed != null) {
                    prefs(context).edit {
                        putString(KeyEntries, raw)
                        remove("$KeyEntries.corrupt_backup")
                    }
                    restored = true
                }
            }
        prefs(context).getString("$KeyTombstones.corrupt_backup", null)
            ?.takeIf(String::isNotBlank)
            ?.let { raw ->
                val parsed = runCatching { JSONObject(raw) }.getOrNull()
                if (parsed != null) {
                    prefs(context).edit {
                        putString(KeyTombstones, raw)
                        remove("$KeyTombstones.corrupt_backup")
                    }
                    restored = true
                }
            }
        if (restored) revisionState.intValue++
        restored
    }

    private fun scheduleSync(context: Context) {
        runCatching {
            com.lladlam.melox.core.sync.webdav.WebDavSyncManager.get(context)
                .markLocalDataChanged()
        }
    }

    fun tombstones(context: Context): Map<String, Long> = readTombstones(context)

    fun restoreTombstones(context: Context, incoming: Map<String, Long>) {
        synchronized(writeLock) {
            if (incoming.isEmpty()) return@synchronized
            val current = read(context)
            val merged = readTombstones(context).toMutableMap()
            incoming.forEach { (key, at) ->
                // A follow newer than the tombstone (re-followed on another
                // device, or here) beats it: do not record the stale
                // tombstone, and drop any older local one for that artist.
                val refollowed = current.any { entry ->
                    entry.addedAtMs > at &&
                        (entry.key == key ||
                            "manual:${entry.name.trim().lowercase()}" == key)
                }
                if (refollowed) {
                    merged.remove(key)
                } else {
                    merged[key] = maxOf(merged[key] ?: 0L, at)
                }
            }
            writeTombstones(
                context,
                merged.entries.sortedByDescending { it.value }.take(MaxTombstones)
                    .associate { it.toPair() },
            )
        }
    }

    /**
     * WebDAV 恢复。`incoming` 是合并后的**全量**清单：远端艺人按身份并集并入本地
     * （墓碑覆盖的不加），本机多出来、且墓碑覆盖的艺人一并移除（另一台设备取消
     * 了关注）。返回新增数量。
     */
    fun mergeForSync(context: Context, incoming: List<Entry>): Int = synchronized(writeLock) {
        val tombstones = readTombstones(context).toMutableMap()
        val current = read(context)
        val known = current.mapTo(HashSet()) { it.key }
        val knownNames = current.mapTo(HashSet()) { it.name.trim().lowercase() }

        fun tombstoneAt(entry: Entry): Long? = listOfNotNull(
            tombstones[entry.key],
            tombstones["manual:${entry.name.trim().lowercase()}"],
        ).maxOrNull()

        // Re-follow convergence: an incoming follow newer than our tombstone
        // wins and deletes the stale tombstone (previously the tombstone
        // blocked it forever and the two devices never converged). A follow
        // older than / equal to the tombstone stays deleted.
        var tombstonesChanged = false
        incoming.forEach { entry ->
            val at = tombstoneAt(entry)
            if (at != null && entry.addedAtMs > at) {
                tombstones.remove(entry.key)
                tombstones.remove("manual:${entry.name.trim().lowercase()}")
                tombstonesChanged = true
            }
        }
        // Same for local entries re-followed here after the tombstone.
        current.forEach { entry ->
            val at = tombstoneAt(entry)
            if (at != null && entry.addedAtMs > at) {
                tombstones.remove(entry.key)
                tombstones.remove("manual:${entry.name.trim().lowercase()}")
                tombstonesChanged = true
            }
        }
        if (tombstonesChanged) writeTombstones(context, tombstones)

        val additions = incoming
            .filter { entry ->
                val at = tombstoneAt(entry)
                entry.key !in known && (at == null || entry.addedAtMs > at)
            }
            .filter { entry ->
                // A manual copy of an artist already followed via a platform
                // (or vice versa) is a duplicate, not a new follow.
                entry.name.trim().lowercase() !in knownNames ||
                    current.any { it.key == entry.key }
            }
            .sortedBy { if (it.sourceValue.equals("manual", ignoreCase = true)) 1 else 0 }
            .distinctBy { it.name.trim().lowercase() }
            .distinctBy { it.key }
        val incomingKeys = incoming.mapTo(HashSet()) { it.key }
        val toRemove = current
            .filter { entry ->
                if (entry.key in incomingKeys) return@filter false
                val at = tombstoneAt(entry) ?: return@filter false
                // Only a tombstone at/after the follow removes it; a newer
                // local re-follow survives an older remote unfollow.
                at >= entry.addedAtMs
            }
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
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: run {
            backupCorruptValue(context, KeyEntries, raw)
            return emptyList()
        }
        var dropped = 0
        val entries = buildList {
            for (index in 0 until array.length()) {
                val value = array.optJSONObject(index) ?: run { dropped++; continue }
                val name = value.optJsonString("name").orEmpty()
                if (name.isEmpty()) { dropped++; continue }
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
        }
        if (dropped > 0) backupCorruptValue(context, KeyEntries, raw)
        // Cap keeps the newest follows, never silently drops fresh additions
        // that were appended at the end by a sync merge.
        return entries.sortedByDescending { it.addedAtMs }.take(MaxEntries)
    }

    private fun backupCorruptValue(context: Context, key: String, raw: String) {
        if (raw.isBlank()) return
        // Keep the latest corrupt payload, but never overwrite a parseable
        // backup with an unparseable one (that destroys the only copy
        // restoreFromCorruptBackup could actually use).
        val existing = prefs(context).getString("$key.corrupt_backup", null)
        if (!existing.isNullOrBlank() && existing != raw) {
            val existingParses = runCatching { JSONArray(existing) }.isSuccess ||
                runCatching { JSONObject(existing) }.isSuccess
            val rawParses = runCatching { JSONArray(raw) }.isSuccess ||
                runCatching { JSONObject(raw) }.isSuccess
            if (existingParses && !rawParses) return
        }
        prefs(context).edit { putString("$key.corrupt_backup", raw) }
    }

    private fun write(context: Context, entries: List<Entry>) {
        val array = JSONArray()
        entries.distinctBy { it.key }
            .sortedByDescending { it.addedAtMs }
            .take(MaxEntries).forEach { entry ->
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
        val value = runCatching { JSONObject(raw) }.getOrNull() ?: run {
            backupCorruptValue(context, KeyTombstones, raw)
            return emptyMap()
        }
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
