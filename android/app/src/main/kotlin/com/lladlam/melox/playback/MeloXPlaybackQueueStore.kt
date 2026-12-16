package com.lladlam.melox.playback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.lladlam.melox.core.music.model.optJsonString
import com.lladlam.melox.ui.settings.MeloXSettingsPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

internal data class MeloXPersistedQueue(
    val items: List<MediaItem>,
    val index: Int,
    val positionMs: Long,
    /** Heart-mode flag of the restored current item (false for old archives). */
    val heartMode: Boolean = false,
    /** Playlist id of the restored current item, when it came from a playlist. */
    val playlistId: Long? = null,
    /** Queue entry id of the restored current item (occurrence identity). */
    val currentEntryId: String? = null,
)

/** Local queue + mode captured before a together/LAN takeover replaces them. */
internal data class MeloXTogetherSnapshot(
    val queue: MeloXPersistedQueue?,
    val modes: MeloXPlaybackModeSnapshot,
)

/**
 * Persists the playback queue for cold-start restore.
 *
 * Identity: every item keeps its queue entry id (occurrence identity — the
 * same track may appear several times), heart-mode flag, playlist id and
 * the full provider extras bundle (string/long/int/boolean/float/double
 * values), so a restored queue behaves like the one that was saved.
 *
 * Title safety: system-lyrics mode replaces the current item's
 * title/artist/album with lyric lines and stashes the originals in extras
 * (`melox.system.original_*` / [PlaybackTrackIdentity.TitleExtra] etc.).
 * Those originals are what gets persisted — a lyric line is never stored
 * as a track title, and the system-lyrics marker extras are stripped on
 * restore.
 *
 * Writes: the item snapshot is captured on the caller's (player) thread,
 * JSON serialisation + the prefs write run on a background executor and
 * are debounce-coalesced, so per-track saves no longer serialise the
 * whole queue on the main thread. `flush = true` (teardown) writes
 * synchronously. Turning "save queue" off clears the archive: [save] and
 * [read] check the setting and wipe instead of writing/returning stale
 * data (call [onSaveQueueSettingChanged] from settings for an immediate
 * clear at toggle time).
 *
 * Together takeover: [saveTogetherSnapshot] before the peer queue is
 * installed, [readTogetherSnapshot] + [clearTogetherSnapshot] when it
 * ends. A queue containing `melox-lan://` relay items (peer token in the
 * URI) is never persisted over the local archive.
 */
internal object MeloXPlaybackQueueStore {
    private const val PREFS = "melox_playback_queue"
    private const val SAVE_QUEUE_SETTING = "playback_save_queue"
    private const val MAX_PERSISTED_ITEMS = 2_000
    private const val KEEP_HISTORY_ITEMS = 100
    private const val DEBOUNCE_MS = 300L

    // Extras written by the service's system-lyrics metadata swap. The
    // originals are folded back into title/artist/album on save and the
    // markers themselves are never persisted/restored.
    private const val SYSTEM_ORIGINAL_TITLE_KEY = "melox.system.original_title"
    private const val SYSTEM_ORIGINAL_ARTIST_KEY = "melox.system.original_artist"

    private class Slot(val prefix: String) {
        val queue get() = "${prefix}queue"
        val index get() = "${prefix}index"
        val position get() = "${prefix}position"
        val currentId get() = "${prefix}current_id"
        val currentEntryId get() = "${prefix}current_entry_id"
        val currentOccurrence get() = "${prefix}current_occurrence"
        val modes get() = "${prefix}modes"
        val allKeys get() = listOf(queue, index, position, currentId, currentEntryId, currentOccurrence, modes)
    }

    private val mainSlot = Slot("")
    private val togetherSlot = Slot("together_")

    private data class PendingWrite(
        val context: Context,
        val slot: Slot,
        val items: List<MediaItem>,
        val index: Int,
        val positionMs: Long,
        val modes: MeloXPlaybackModeSnapshot?,
        val generation: Long,
    )

    private val lock = Any()
    private var writeGeneration = 0L
    /** Generation of the newest savePosition call (position-writer guard). */
    private var latestPositionGeneration = 0L
    private val pendingWrites = mutableMapOf<String, PendingWrite>()
    private val clearedAtGeneration = mutableMapOf<String, Long>()
    private var scheduled: Future<*>? = null
    private val writer: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "melox-queue-store").apply { isDaemon = true }
        }

    // ------------------------------------------------------------------ save

    fun save(context: Context, player: androidx.media3.common.Player, flush: Boolean = false) {
        // 上游 0.6.2（8b8cf70）：冷启动 restore 流程跑完之前会观察到「空 player」，
        // 此时清库会把用户队列永久删掉 ⇒ 空队列直接返回，不再 remove。
        if (player.mediaItemCount == 0) return
        if (!saveQueueEnabled(context)) {
            clear(context)
            return
        }
        val items = List(player.mediaItemCount) { player.getMediaItemAt(it) }
        // Together/LAN relay items carry the peer token in their URI and
        // must neither land on disk nor clobber the local archive.
        if (items.any { it.localConfiguration?.uri?.scheme == "melox-lan" }) return
        val index = player.currentMediaItemIndex.coerceIn(0, items.lastIndex)
        enqueueWrite(
            context.applicationContext, mainSlot, items, index,
            player.currentPosition.coerceAtLeast(0L), modes = null, flush = flush,
        )
    }

    /**
     * Cheap partial write for the resume position, coalesced with any
     * pending full-queue write on the same background executor so the two
     * can never land out of order.
     */
    fun savePosition(
        context: Context,
        index: Int,
        positionMs: Long,
        entryId: String? = null,
        mediaId: String? = null,
        occurrence: Int = 0,
    ) {
        if (!saveQueueEnabled(context)) {
            clear(context)
            return
        }
        val appContext = context.applicationContext
        val generation = synchronized(lock) {
            val current = pendingWrites[mainSlot.prefix]
            if (current != null) {
                // Fold into the pending full write (newer position wins) and
                // bump its generation so an older in-flight write for the
                // same slot cannot land after it with a stale position.
                val bumped = ++writeGeneration
                pendingWrites[mainSlot.prefix] = current.copy(
                    index = index.coerceAtLeast(0),
                    positionMs = positionMs.coerceAtLeast(0L),
                    generation = bumped,
                )
                scheduleLocked()
                return
            }
            (++writeGeneration).also { latestPositionGeneration = it }
        }
        writer.execute {
            // Generation check: a newer position write, a newer full-queue
            // write (which carries its own captured position), or a clear()
            // superseded this one while it queued.
            val superseded = synchronized(lock) {
                generation < latestPositionGeneration ||
                    generation < (clearedAtGeneration[mainSlot.prefix] ?: 0L) ||
                    (pendingWrites[mainSlot.prefix]?.generation ?: 0L) > generation
            }
            if (superseded) return@execute
            // Anchors must move with index/position: readSlot prefers the
            // entry-id anchor over the numeric index, so writing only
            // index/position left a stale anchor that restored the
            // *previous* track at the new track's position whenever the
            // process died before the next full-queue write landed.
            appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putInt(mainSlot.index, index.coerceAtLeast(0))
                .putLong(mainSlot.position, positionMs.coerceAtLeast(0L))
                .putString(mainSlot.currentEntryId, entryId)
                .putString(mainSlot.currentId, mediaId)
                .putInt(mainSlot.currentOccurrence, occurrence.coerceAtLeast(0))
                .apply()
        }
    }

    private fun enqueueWrite(
        context: Context,
        slot: Slot,
        items: List<MediaItem>,
        index: Int,
        positionMs: Long,
        modes: MeloXPlaybackModeSnapshot?,
        flush: Boolean,
        immediateAsync: Boolean = false,
    ) {
        val write = synchronized(lock) {
            PendingWrite(context, slot, items, index, positionMs, modes, ++writeGeneration)
                .also { pendingWrites[slot.prefix] = it }
        }
        if (immediateAsync) {
            // Serialise + write on the store executor right away (no debounce,
            // no main-thread JSON): together snapshots must be durable before
            // a takeover without janking the takeover frame. Pending-aware
            // readers see the snapshot meanwhile.
            writer.execute {
                writeNow(write, commit = true)
                synchronized(lock) {
                    if (pendingWrites[write.slot.prefix] === write) {
                        pendingWrites.remove(write.slot.prefix)
                    }
                }
            }
        } else if (flush) {
            // Teardown: durability beats smoothness; drop the debounced
            // copy and write this snapshot synchronously.
            synchronized(lock) {
                if (pendingWrites[write.slot.prefix] === write) {
                    pendingWrites.remove(write.slot.prefix)
                }
                if (pendingWrites.isEmpty()) {
                    scheduled?.cancel(false)
                    scheduled = null
                }
            }
            writeNow(write, commit = true)
        } else {
            synchronized(lock) { scheduleLocked() }
        }
    }

    private fun scheduleLocked() {
        scheduled?.cancel(false)
        scheduled = writer.schedule({
            val writes = synchronized(lock) {
                scheduled = null
                pendingWrites.values.toList().also { pendingWrites.clear() }
            }
            writes.forEach { writeNow(it, commit = false) }
        }, DEBOUNCE_MS, TimeUnit.MILLISECONDS)
    }

    /** Blocks until any coalesced write has landed (bounded). */
    fun flushPending(timeoutMs: Long = 2_000L) {
        val writes = synchronized(lock) {
            scheduled?.cancel(false)
            scheduled = null
            pendingWrites.values.toList().also { pendingWrites.clear() }
        }
        if (writes.isEmpty()) return
        runCatching {
            writer.submit { writes.forEach { writeNow(it, commit = false) } }
                .get(timeoutMs, TimeUnit.MILLISECONDS)
        }
    }

    private fun writeNow(write: PendingWrite, commit: Boolean) {
        // A clear() or a newer snapshot for the same slot superseded this
        // write while it queued (generations are compared per slot via the
        // pending map: a still-pending newer write for this slot wins).
        if (synchronized(lock) {
                val newer = pendingWrites[write.slot.prefix]
                (newer != null && newer.generation > write.generation) ||
                    write.generation < (clearedAtGeneration[write.slot.prefix] ?: 0L)
            }
        ) return
        val (window, windowIndex) = windowed(write.items, write.index)
        val array = JSONArray()
        // One unserialisable item must not kill the whole archive write
        // (the exception died inside the executor Future nobody checks,
        // so the queue silently stopped persisting at all).
        window.forEach { item ->
            runCatching { itemToJson(item) }.getOrNull()?.let(array::put)
        }
        if (array.length() == 0) return
        val current = window[windowIndex]
        val editor = write.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(write.slot.queue, array.toString())
            .putInt(write.slot.index, windowIndex)
            .putLong(write.slot.position, write.positionMs)
            .putString(write.slot.currentId, current.mediaId)
            .putString(
                write.slot.currentEntryId,
                current.mediaMetadata.extras?.getString(PlaybackCommands.QUEUE_ENTRY_ID_KEY),
            )
            .putInt(
                write.slot.currentOccurrence,
                window.take(windowIndex).count { it.mediaId == current.mediaId },
            )
        write.modes?.let { editor.putString(write.slot.modes, modesToJson(it).toString()) }
        if (commit) editor.commit() else editor.apply()
    }

    /** Bounds endless-queue growth on disk, keeping history + future around current. */
    private fun windowed(items: List<MediaItem>, index: Int): Pair<List<MediaItem>, Int> {
        if (items.size <= MAX_PERSISTED_ITEMS) return items to index
        val start = (index - KEEP_HISTORY_ITEMS)
            .coerceIn(0, items.size - MAX_PERSISTED_ITEMS)
        return items.subList(start, start + MAX_PERSISTED_ITEMS) to (index - start)
    }

    private fun itemToJson(item: MediaItem): JSONObject {
        val metadata = item.mediaMetadata
        val extras = metadata.extras
        val systemLyricsActive = extras?.containsKey(SYSTEM_ORIGINAL_TITLE_KEY) == true
        // Original title/artist/album: provider extras first (always the
        // real values), then the system-lyrics stash, then metadata —
        // but never the lyric-swapped metadata values.
        val title = extras?.getString(PlaybackTrackIdentity.TitleExtra)?.takeIf(String::isNotBlank)
            ?: extras?.getString(SYSTEM_ORIGINAL_TITLE_KEY)?.takeIf(String::isNotBlank)
            ?: metadata.title?.toString().orEmpty().takeUnless { systemLyricsActive }.orEmpty()
        val artist = extras?.getString(PlaybackTrackIdentity.ArtistExtra)?.takeIf(String::isNotBlank)
            ?: extras?.getString(SYSTEM_ORIGINAL_ARTIST_KEY)?.takeIf(String::isNotBlank)
            ?: metadata.artist?.toString().orEmpty().takeUnless { systemLyricsActive }.orEmpty()
        val album = extras?.getString(PlaybackTrackIdentity.AlbumExtra)?.takeIf(String::isNotBlank)
            ?: metadata.albumTitle?.toString().orEmpty().takeUnless { systemLyricsActive }.orEmpty()
        val uri = item.localConfiguration?.uri
            ?.takeUnless { it.scheme == "melox-lan" }?.toString()
        return JSONObject().apply {
            put("id", item.mediaId)
            put("uri", uri)
            put("title", title)
            put("artist", artist)
            put("album", album)
            put("artwork", metadata.artworkUri?.toString()
                ?: extras?.getString(PlaybackTrackIdentity.ArtworkExtra)?.takeIf(String::isNotBlank))
            put("origin", extras?.getString(PlaybackCommands.QUEUE_ORIGIN_KEY))
            put("originalIndex", extras?.getInt(PlaybackCommands.QUEUE_ORIGINAL_INDEX_KEY, -1) ?: -1)
            put("entryId", extras?.getString(PlaybackCommands.QUEUE_ENTRY_ID_KEY))
            put("heartMode", extras?.getBoolean(PlaybackCommands.HEART_MODE_KEY, false) ?: false)
            put("playlistId", extras?.getLong(PlaybackCommands.PLAYLIST_ID_KEY, -1L) ?: -1L)
            put("durationMs", extras?.getLong(PlaybackTrackIdentity.DurationMsExtra, 0L) ?: 0L)
            put("standardTrack", extras?.getString(PlaybackTrackIdentity.TrackJsonExtra))
            put("source", extras?.getString(PlaybackTrackIdentity.SourceExtra))
            put("resourceId", extras?.getString(PlaybackTrackIdentity.ResourceIdExtra))
            put("extras", extrasToJson(extras))
        }
    }

    /** Generic typed copy of the extras bundle, minus system-lyrics markers. */
    private fun extrasToJson(extras: Bundle?): JSONObject {
        val json = JSONObject()
        extras ?: return json
        for (key in extras.keySet()) {
            if (key == SYSTEM_ORIGINAL_TITLE_KEY || key == SYSTEM_ORIGINAL_ARTIST_KEY) continue
            @Suppress("DEPRECATION")
            when (val value = extras.get(key)) {
                is String -> json.put(key, JSONObject().put("t", "s").put("v", value))
                is Long -> json.put(key, JSONObject().put("t", "l").put("v", value))
                is Int -> json.put(key, JSONObject().put("t", "i").put("v", value))
                is Boolean -> json.put(key, JSONObject().put("t", "b").put("v", value))
                // JSONObject.put throws on NaN/Infinity.
                is Float -> if (value.isFinite()) {
                    json.put(key, JSONObject().put("t", "f").put("v", value.toDouble()))
                }
                is Double -> if (value.isFinite()) {
                    json.put(key, JSONObject().put("t", "d").put("v", value))
                }
                // Byte arrays / parcelables (e.g. artwork data) are not persisted.
                else -> Unit
            }
        }
        return json
    }

    private fun modesToJson(modes: MeloXPlaybackModeSnapshot): JSONObject = JSONObject().apply {
        put("shuffle", modes.shuffle)
        put("autoplay", modes.autoplay)
        put("autoMix", modes.autoMix)
        put("heartMode", modes.heartMode)
        put("heartModeActive", modes.heartModeActive)
        put("smartQueue", modes.smartQueue)
        put("repeatMode", modes.repeatMode)
    }

    // ------------------------------------------------------------------ read

    fun read(context: Context): MeloXPersistedQueue? {
        if (!saveQueueEnabled(context)) {
            clear(context)
            return null
        }
        // Never block the caller (often main at cold start / resumption)
        // waiting for the writer: a pending snapshot is newer than disk.
        pendingQueue(mainSlot)?.let { return it }
        return readSlot(context.applicationContext, mainSlot)
    }

    /** In-memory view of a not-yet-written snapshot for [slot], if any. */
    private fun pendingQueue(slot: Slot): MeloXPersistedQueue? {
        val write = synchronized(lock) { pendingWrites[slot.prefix] } ?: return null
        if (write.items.isEmpty()) return null
        val index = write.index.coerceIn(write.items.indices)
        val extras = write.items[index].mediaMetadata.extras
        return MeloXPersistedQueue(
            items = write.items,
            index = index,
            positionMs = write.positionMs.coerceAtLeast(0L),
            heartMode = extras?.getBoolean(PlaybackCommands.HEART_MODE_KEY, false) ?: false,
            playlistId = extras?.getLong(PlaybackCommands.PLAYLIST_ID_KEY, -1L)
                ?.takeIf { it > 0L },
            currentEntryId = extras?.getString(PlaybackCommands.QUEUE_ENTRY_ID_KEY),
        )
    }

    private fun readSlot(context: Context, slot: Slot): MeloXPersistedQueue? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Type-safe: an archive written by an older build under a
        // different value type makes getString/getInt/getLong throw
        // ClassCastException, which must degrade to "no restore", never
        // a cold-start crash loop.
        val raw = runCatching { prefs.getString(slot.queue, null) }.getOrNull()
            ?: return null
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: run {
            quarantineCorruptArchive(prefs, slot, raw)
            return null
        }
        val seenEntryIds = mutableSetOf<String>()
        val items = buildList {
            for (index in 0 until array.length()) {
                val value = array.optJSONObject(index) ?: continue
                val id = value.optJsonString("id") ?: continue
                val extras = Bundle()
                // Generic extras first; explicit fields below win.
                value.optJSONObject("extras")?.let { stored ->
                    val keys = stored.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        if (key == SYSTEM_ORIGINAL_TITLE_KEY || key == SYSTEM_ORIGINAL_ARTIST_KEY) continue
                        val entry = stored.optJSONObject(key) ?: continue
                        when (entry.optString("t")) {
                            "s" -> entry.optString("v").let { extras.putString(key, it) }
                            "l" -> extras.putLong(key, entry.optLong("v"))
                            "i" -> extras.putInt(key, entry.optInt("v"))
                            "b" -> extras.putBoolean(key, entry.optBoolean("v"))
                            "f" -> extras.putFloat(key, entry.optDouble("v").toFloat())
                            "d" -> extras.putDouble(key, entry.optDouble("v"))
                        }
                    }
                }
                value.optJsonString("origin")?.let {
                    extras.putString(PlaybackCommands.QUEUE_ORIGIN_KEY, it)
                }
                extras.putInt(
                    PlaybackCommands.QUEUE_ORIGINAL_INDEX_KEY,
                    value.optInt("originalIndex", -1),
                )
                // Occurrence identity: keep the stored entry id; mint a
                // fresh one for old archives and for duplicated ids so
                // repeated tracks never collapse into one identity.
                val storedEntryId = value.optJsonString("entryId")
                val entryId = storedEntryId?.takeIf { seenEntryIds.add(it) }
                    ?: UUID.randomUUID().toString().also { seenEntryIds += it }
                extras.putString(PlaybackCommands.QUEUE_ENTRY_ID_KEY, entryId)
                extras.putBoolean(PlaybackCommands.HEART_MODE_KEY, value.optBoolean("heartMode", false))
                value.optLong("playlistId", -1L).takeIf { it > 0L }?.let {
                    extras.putLong(PlaybackCommands.PLAYLIST_ID_KEY, it)
                }
                extras.putLong(PlaybackTrackIdentity.DurationMsExtra, value.optLong("durationMs", 0L))
                value.optJsonString("standardTrack")?.let { extras.putString(PlaybackTrackIdentity.TrackJsonExtra, it) }
                value.optJsonString("source")?.let { extras.putString(PlaybackTrackIdentity.SourceExtra, it) }
                value.optJsonString("resourceId")?.let { extras.putString(PlaybackTrackIdentity.ResourceIdExtra, it) }
                // Keep the queue-sequence counter ahead of restored items
                // so newly inserted items sort after them.
                extras.getLong(PlaybackCommands.QUEUE_SEQUENCE_KEY, -1L)
                    .takeIf { it >= 0L }?.let(PlaybackCommands::observeQueueSequence)
                add(
                    MediaItem.Builder()
                        .setMediaId(id)
                        .apply { value.optJsonString("uri")?.let { setUri(Uri.parse(it)) } }
                        .apply {
                            // CUE window survives persistence via extras;
                            // rebuild the clipping configuration on restore.
                            val clipStartMs = extras
                                .getLong(PlaybackTrackIdentity.ClipStartMsExtra, -1L)
                                .takeIf { it >= 0L }
                            val clipEndMs = extras
                                .getLong(PlaybackTrackIdentity.ClipEndMsExtra, -1L)
                                .takeIf { it > (clipStartMs ?: 0L) }
                            if (clipStartMs != null || clipEndMs != null) {
                                setClippingConfiguration(
                                    MediaItem.ClippingConfiguration.Builder()
                                        .setStartPositionMs(clipStartMs ?: 0L)
                                        .setEndPositionMs(
                                            clipEndMs
                                                ?: androidx.media3.common.C.TIME_END_OF_SOURCE,
                                        )
                                        .build(),
                                )
                            }
                        }
                        .setMediaMetadata(
                            MediaMetadata.Builder()
                                .setTitle(value.optRawString("title"))
                                .setArtist(value.optRawString("artist"))
                                .setAlbumTitle(value.optRawString("album"))
                                .apply { value.optJsonString("artwork")?.let { setArtworkUri(Uri.parse(it)) } }
                                .setExtras(extras)
                                .build(),
                        )
                        .build(),
                )
            }
        }
        if (items.isEmpty()) {
            // Parsed but no usable item (e.g. an older schema whose id
            // field this build cannot read): quarantine instead of
            // silently re-parsing — and eventually overwriting — it on
            // every cold start.
            quarantineCorruptArchive(prefs, slot, raw)
            return null
        }
        return items.let {
            // Anchor the current index by entry id (exact occurrence),
            // then by mediaId + occurrence number, then the numeric index.
            val numericIndex = runCatching { prefs.getInt(slot.index, 0) }
                .getOrDefault(0).coerceIn(it.indices)
            val currentEntryId = runCatching { prefs.getString(slot.currentEntryId, null) }
                .getOrNull()
            val currentId = runCatching { prefs.getString(slot.currentId, null) }.getOrNull()
            val occurrence = runCatching { prefs.getInt(slot.currentOccurrence, 0) }
                .getOrDefault(0).coerceAtLeast(0)
            val index = currentEntryId
                ?.let { entryId ->
                    it.indexOfFirst { item ->
                        item.mediaMetadata.extras
                            ?.getString(PlaybackCommands.QUEUE_ENTRY_ID_KEY) == entryId
                    }.takeIf { idx -> idx >= 0 }
                }
                ?: currentId?.let { mediaId ->
                    it.indices.filter { idx -> it[idx].mediaId == mediaId }
                        .getOrNull(occurrence)
                        ?: it.indexOfFirst { item -> item.mediaId == mediaId }
                            .takeIf { idx -> idx >= 0 }
                }
                ?: numericIndex
            val currentExtras = it[index].mediaMetadata.extras
            MeloXPersistedQueue(
                items = it,
                index = index,
                positionMs = runCatching { prefs.getLong(slot.position, 0L) }
                    .getOrDefault(0L).coerceAtLeast(0L),
                heartMode = currentExtras?.getBoolean(PlaybackCommands.HEART_MODE_KEY, false) ?: false,
                playlistId = currentExtras?.getLong(PlaybackCommands.PLAYLIST_ID_KEY, -1L)
                    ?.takeIf { id -> id > 0L },
                currentEntryId = currentExtras?.getString(PlaybackCommands.QUEUE_ENTRY_ID_KEY),
            )
        }
    }

    /**
     * Preserves an unreadable archive under a backup key (once) and
     * clears the live slot, so an upgrade-path schema mismatch is
     * diagnosable instead of a silent wipe on the next save.
     */
    private fun quarantineCorruptArchive(
        prefs: android.content.SharedPreferences,
        slot: Slot,
        raw: String,
    ) {
        runCatching {
            val backupKey = "${slot.queue}_corrupt_backup"
            val editor = prefs.edit()
            if (!prefs.contains(backupKey)) editor.putString(backupKey, raw)
            slot.allKeys.forEach(editor::remove)
            editor.apply()
        }
    }

    /** Raw string without track-id cleaning (a song may literally be titled "null"). */
    private fun JSONObject.optRawString(name: String): String =
        if (!has(name) || isNull(name)) "" else optString(name)

    // ------------------------------------------------------------------ clear / edit archive

    fun saveQueueEnabled(context: Context): Boolean =
        MeloXSettingsPreferences.boolean(context, SAVE_QUEUE_SETTING, true)

    /** Settings hook: turning save-queue off wipes the archive immediately. */
    fun onSaveQueueSettingChanged(context: Context, enabled: Boolean) {
        if (!enabled) clear(context)
    }

    /** Clears the main archive (not the together snapshot). */
    fun clear(context: Context) {
        synchronized(lock) {
            pendingWrites.remove(mainSlot.prefix)
            if (pendingWrites.isEmpty()) {
                scheduled?.cancel(false)
                scheduled = null
            }
            clearedAtGeneration[mainSlot.prefix] = ++writeGeneration
        }
        val editor = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        mainSlot.allKeys.forEach(editor::remove)
        editor.apply()
    }

    /** Removes one occurrence from the archive by entry id. Returns true if removed. */
    fun removeArchivedEntry(context: Context, entryId: String): Boolean {
        val saved = read(context) ?: return false
        val index = saved.items.indexOfFirst {
            it.mediaMetadata.extras?.getString(PlaybackCommands.QUEUE_ENTRY_ID_KEY) == entryId
        }
        if (index < 0) return false
        val remaining = saved.items.filterIndexed { i, _ -> i != index }
        if (remaining.isEmpty()) {
            clear(context)
            return true
        }
        val newIndex = when {
            index < saved.index -> saved.index - 1
            index == saved.index -> saved.index.coerceAtMost(remaining.lastIndex)
            else -> saved.index
        }
        enqueueWrite(
            context.applicationContext, mainSlot, remaining, newIndex,
            if (index == saved.index) 0L else saved.positionMs,
            modes = null, flush = false,
        )
        return true
    }

    // ------------------------------------------------------------------ together snapshot

    /**
     * Captures the local queue + modes before a together takeover.
     * Synchronous (takeover is a user action; the snapshot must survive
     * process death during the session). A null/empty local queue still
     * records the modes.
     */
    fun saveTogetherSnapshot(context: Context, player: androidx.media3.common.Player?) {
        val appContext = context.applicationContext
        val modes = MeloXPlaybackModePreferences.captureSnapshot(appContext)
        val items = player
            ?.takeIf { it.mediaItemCount > 0 }
            ?.let { p -> List(p.mediaItemCount) { p.getMediaItemAt(it) } }
            ?.takeUnless { list -> list.any { it.localConfiguration?.uri?.scheme == "melox-lan" } }
        if (items.isNullOrEmpty() || player == null) {
            // Modes-only snapshot off the main thread; bump the slot
            // generation so an older pending queue write cannot resurrect
            // a queue that was not captured.
            val modesJson = modesToJson(modes).toString()
            synchronized(lock) {
                pendingWrites.remove(togetherSlot.prefix)
                clearedAtGeneration[togetherSlot.prefix] = ++writeGeneration
            }
            writer.execute {
                appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(togetherSlot.modes, modesJson)
                    .remove(togetherSlot.queue)
                    .commit()
            }
            return
        }
        val index = player.currentMediaItemIndex.coerceIn(0, items.lastIndex)
        enqueueWrite(
            appContext, togetherSlot, items, index,
            player.currentPosition.coerceAtLeast(0L), modes = modes, flush = false,
            immediateAsync = true,
        )
    }

    fun hasTogetherSnapshot(context: Context): Boolean =
        synchronized(lock) { pendingWrites[togetherSlot.prefix]?.modes != null } ||
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .contains(togetherSlot.modes)

    /** Reads (without clearing) the together snapshot; null if none was taken. */
    fun readTogetherSnapshot(context: Context): MeloXTogetherSnapshot? {
        // Pending-aware and non-blocking (see [read]).
        synchronized(lock) { pendingWrites[togetherSlot.prefix] }?.let { write ->
            write.modes?.let { modes ->
                return MeloXTogetherSnapshot(queue = pendingQueue(togetherSlot), modes = modes)
            }
        }
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val rawModes = runCatching { prefs.getString(togetherSlot.modes, null) }
            .getOrNull() ?: return null
        val json = runCatching { JSONObject(rawModes) }.getOrNull() ?: return null
        val modes = MeloXPlaybackModeSnapshot(
            shuffle = json.optBoolean("shuffle", false),
            autoplay = json.optBoolean("autoplay", false),
            autoMix = json.optBoolean("autoMix", false),
            heartMode = json.optBoolean("heartMode", false),
            heartModeActive = json.optBoolean("heartModeActive", false),
            smartQueue = json.optBoolean("smartQueue", false),
            // Validate: assigning an out-of-range repeat mode to
            // ExoPlayer throws, and this value comes from disk.
            repeatMode = json.optInt("repeatMode", androidx.media3.common.Player.REPEAT_MODE_OFF)
                .takeIf {
                    it == androidx.media3.common.Player.REPEAT_MODE_OFF ||
                        it == androidx.media3.common.Player.REPEAT_MODE_ONE ||
                        it == androidx.media3.common.Player.REPEAT_MODE_ALL
                } ?: androidx.media3.common.Player.REPEAT_MODE_OFF,
        )
        return MeloXTogetherSnapshot(
            queue = readSlot(context.applicationContext, togetherSlot),
            modes = modes,
        )
    }

    fun clearTogetherSnapshot(context: Context) {
        synchronized(lock) {
            pendingWrites.remove(togetherSlot.prefix)
            clearedAtGeneration[togetherSlot.prefix] = ++writeGeneration
            if (pendingWrites.isEmpty()) {
                scheduled?.cancel(false)
                scheduled = null
            }
        }
        val editor = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        togetherSlot.allKeys.forEach(editor::remove)
        editor.apply()
    }
}
