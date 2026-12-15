package com.lladlam.melox.core.provider.local

import com.lladlam.melox.core.music.model.optJsonString
import com.lladlam.melox.core.music.model.MeloXTrackJson

import android.content.Context
import com.lladlam.melox.core.lyrics.LyricLine
import com.lladlam.melox.core.lyrics.LyricQuality
import com.lladlam.melox.core.lyrics.LyricSource
import com.lladlam.melox.core.lyrics.LyricSyllable
import com.lladlam.melox.core.lyrics.LyricTimingKind
import com.lladlam.melox.core.lyrics.LyricsDocument
import com.lladlam.melox.core.lyrics.LyricAccompaniment
import com.lladlam.melox.core.lyrics.LyricAgent
import com.lladlam.melox.core.lyrics.LyricAgentAlignment
import org.json.JSONArray
import org.json.JSONObject

/** Small process-safe JSON index until the app adopts a database dependency. */
class LocalMusicRepository(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        "melox_local_music",
        Context.MODE_PRIVATE,
    )

    companion object {
        /**
         * 进程级共享锁：仓库实例在十余处新建（UI remember、扫描器、下载导出…），
         * 实例锁挡不住跨实例的读整串→改→写整串互相覆盖。所有公开方法统一
         * 在这把锁下执行（synchronized 可重入，方法互调安全）。
         */
        private val SharedLock = Any()
    }

    fun tracks(): List<LocalTrackRecord> = synchronized(SharedLock) {
        readArray("tracks")
        .mapNotNull(::decodeTrack)
        .filterNot { it.contentUri.isBlank() }
    }
    /**
     * 全量写入曲库。[mergeWithExisting] 为 true（扫描/导入）时按 fileKey
     * 保留已有记录的富集字段（收藏、识别结果、缓存歌词、封面），扫描得到
     * 的裸记录不能把这些冲掉；为 false 时以传入值为准（收藏切换、删除等
     * 显式操作）。[knownKeysAtScanStart] 非空时，扫描期间新导入、不在
     * 扫描结果里的记录保留，不被整表替换删掉；扫描开始前已知且已消失的
     * 文件照常移除。
     */
    fun replaceTracks(
        value: List<LocalTrackRecord>,
        mergeWithExisting: Boolean = false,
        knownKeysAtScanStart: Set<String>? = null,
    ) {
        synchronized(SharedLock) {
            val existing = tracks()
            val oldByKey = existing.associateBy { it.fileKey }
            val incoming = value.distinctBy(LocalTrackRecord::fileKey).map { track ->
                val old = oldByKey[track.fileKey]
                if (!mergeWithExisting || old == null) {
                    track
                } else {
                    track.copy(
                        artworkUri = track.artworkUri?.takeIf(String::isNotBlank) ?: old.artworkUri,
                        isFavorite = old.isFavorite,
                        recognizedNeteaseId = track.recognizedNeteaseId ?: old.recognizedNeteaseId,
                        recognizedTitle = track.recognizedTitle ?: old.recognizedTitle,
                        recognizedArtist = track.recognizedArtist ?: old.recognizedArtist,
                        recognizedAlbum = track.recognizedAlbum ?: old.recognizedAlbum,
                        recognizedArtworkUrl = track.recognizedArtworkUrl ?: old.recognizedArtworkUrl,
                        cachedLyrics = track.cachedLyrics ?: old.cachedLyrics,
                    )
                }
            }
            val incomingKeys = incoming.mapTo(HashSet()) { it.fileKey }
            val importedDuringScan = if (knownKeysAtScanStart == null) {
                emptyList()
            } else {
                existing.filter { it.fileKey !in incomingKeys && it.fileKey !in knownKeysAtScanStart }
            }
            val array = JSONArray()
            (incoming + importedDuringScan).forEach { track -> array.put(encodeTrack(track)) }
            preferences.edit().putString("tracks", array.toString()).apply()
        }
    }

    fun track(fileKey: String): LocalTrackRecord? = synchronized(SharedLock) {
        tracks().firstOrNull { it.fileKey == fileKey }
    }

    /** 把选中的歌曲追加进本地曲库（不清空已有的），保留原有收藏状态。 */
    fun mergeTracks(value: List<LocalTrackRecord>) {
        synchronized(SharedLock) {
            replaceTracks(value + tracks(), mergeWithExisting = true)
        }
    }

    fun setFavorite(fileKey: String, favorite: Boolean) {
        synchronized(SharedLock) {
            replaceTracks(tracks().map { if (it.fileKey == fileKey) it.copy(isFavorite = favorite) else it })
        }
    }

    /** 从本地曲库移除，并清掉自建歌单里对它的引用；不删设备上的音频文件。 */
    fun removeTrack(fileKey: String) {
        synchronized(SharedLock) {
            replaceTracks(tracks().filterNot { it.fileKey == fileKey })
            val localId = com.lladlam.melox.core.music.model.MusicResourceId(
                com.lladlam.melox.core.music.model.MusicSource.Local,
                fileKey,
            )
            playlists()
                .filter { playlist -> playlist.trackKeys.any { localPlaylistKeyMatches(it, localId) } }
                .forEach {
                    savePlaylist(it.copy(
                        trackKeys = it.trackKeys.filterNot { key -> localPlaylistKeyMatches(key, localId) },
                        trackSnapshots = it.trackSnapshots.filterKeys { key -> !localPlaylistKeyMatches(key, localId) },
                        trackAddedAt = it.trackAddedAt.filterKeys { key -> !localPlaylistKeyMatches(key, localId) },
                    ))
                    recordPlaylistSongTombstone(it.id, localPlaylistTrackKey(localId))
                }
        }
    }

    // —— 歌单内歌曲删除墓碑（对齐 Lyra 的 playlistSongDeletions）：从歌单移除
    //    一首歌后在另一台设备上不应被远端快照复活。墓碑 key = "歌单id|歌曲key"。——

    /** 歌单内删歌的墓碑：仅供 WebDAV 合并与手动移除记录，重排/重加不清。 */
    fun recordPlaylistSongTombstone(playlistId: String, trackKey: String) {
        synchronized(SharedLock) {
            if (playlistId.isBlank() || trackKey.isBlank()) return
            val tombstones = playlistSongTombstones().toMutableMap()
            tombstones["${playlistId}|${trackKey}"] = System.currentTimeMillis()
            val trimmed = tombstones.entries
                .sortedByDescending { it.value }
                .take(2_000)
                .associate { it.toPair() }
            preferences.edit().putString("deleted_playlist_songs", JSONObject(trimmed).toString()).apply()
        }
    }

    fun playlistSongTombstones(): Map<String, Long> =
        synchronized(SharedLock) {
            return readTombstoneMap("deleted_playlist_songs")
        }

    /** 本机把歌重新加回歌单时清掉对应墓碑（重加晚于删除 → 歌应复活）。 */
    fun clearPlaylistSongTombstone(playlistId: String, trackKey: String) {
        synchronized(SharedLock) {
            val key = "${playlistId}|${trackKey}"
            val tombstones = playlistSongTombstones()
            if (key !in tombstones) return
            writePlaylistSongTombstones(tombstones - key)
        }
    }

    private fun writePlaylistSongTombstones(tombstones: Map<String, Long>) {
        preferences.edit().putString("deleted_playlist_songs", JSONObject(tombstones).toString()).apply()
    }

    fun restorePlaylistSongTombstones(incoming: Map<String, Long>) {
        synchronized(SharedLock) {
            if (incoming.isEmpty()) return
            val merged = playlistSongTombstones().toMutableMap()
            incoming.forEach { (key, at) -> merged[key] = maxOf(merged[key] ?: 0L, at) }
            val trimmed = merged.entries
                .sortedByDescending { it.value }
                .take(2_000)
                .associate { it.toPair() }
            preferences.edit().putString("deleted_playlist_songs", JSONObject(trimmed).toString()).apply()
        }
    }

    fun updateRecognition(fileKey: String, song: com.lladlam.melox.core.model.SearchSong): Boolean =
        synchronized(SharedLock) {
            val current = tracks().firstOrNull { it.fileKey == fileKey } ?: return false
            replaceTracks(tracks().map {
                if (it.fileKey != fileKey) it else it.copy(
                    recognizedNeteaseId = song.id,
                    recognizedTitle = song.name,
                    recognizedArtist = song.artists,
                    recognizedAlbum = song.album,
                    recognizedArtworkUrl = song.artworkUrl,
                )
            })
            return current.fileKey == fileKey
        }

    // 上游 0.6.1（0cc0d0f）：扫描器抽出内嵌封面后批量写回（配合 LocalMediaScanner 使用）。
    fun updateArtwork(artworkByKey: Map<String, String>) {
        synchronized(SharedLock) {
            if (artworkByKey.isEmpty()) return
            replaceTracks(tracks().map { track ->
                artworkByKey[track.fileKey]?.let { track.copy(artworkUri = it) } ?: track
            })
        }
    }

    fun updateLyrics(fileKey: String, lyrics: LyricsDocument): Boolean =
        synchronized(SharedLock) {
            if (tracks().none { it.fileKey == fileKey }) return false
            replaceTracks(tracks().map { if (it.fileKey == fileKey) it.copy(cachedLyrics = lyrics) else it })
            return true
        }

    fun playlists(): List<LocalPlaylist> = synchronized(SharedLock) {
        readArray("playlists").mapNotNull { value ->
        val item = value as? JSONObject ?: return@mapNotNull null
        val id = item.optJsonString("id") ?: return@mapNotNull null
        val keys = item.optJSONArray("trackKeys")?.let { array ->
            buildList { for (index in 0 until array.length()) add(array.optJsonString(index) ?: continue) }
        }.orEmpty()
        val addedAt = item.optJSONObject("trackAddedAt")?.let { obj ->
            buildMap { obj.keys().forEach { key -> put(key, obj.optLong(key)) } }
        }.orEmpty()
        val snapshots = item.optJSONObject("trackSnapshots")?.let { obj ->
            buildMap {
                obj.keys().forEach { key ->
                    val encoded = obj.optJSONObject(key) ?: return@forEach
                    val track = runCatching { MeloXTrackJson.decode(encoded) }.getOrNull()
                    if (track != null) put(key, track)
                }
            }
        }.orEmpty()
        LocalPlaylist(id, item.optJsonString("name").orEmpty().ifBlank { "本地歌单" }, keys, addedAt, snapshots)
        }
    }

    fun playlistTombstones(): Map<String, Long> =
        synchronized(SharedLock) {
            return readTombstoneMap("deleted_playlists")
        }

    fun restorePlaylistTombstones(incoming: Map<String, Long>) {
        synchronized(SharedLock) {
            if (incoming.isEmpty()) return
            val merged = playlistTombstones().toMutableMap()
            incoming.forEach { (id, at) -> merged[id] = maxOf(merged[id] ?: 0L, at) }
            writePlaylistTombstones(merged)
        }
    }

    private fun writePlaylistTombstones(tombstones: Map<String, Long>) {
        val value = JSONObject()
        tombstones.forEach { (id, at) -> value.put(id, at) }
        preferences.edit().putString("deleted_playlists", value.toString()).apply()
    }

    fun savePlaylist(playlist: LocalPlaylist) {
        synchronized(SharedLock) {
            val tombstones = playlistTombstones()
            if (playlist.id in tombstones) writePlaylistTombstones(tombstones - playlist.id)
            val updated = playlists().filterNot { it.id == playlist.id } + playlist
            val array = JSONArray()
            updated.forEach { value -> array.put(encodePlaylist(value)) }
            preferences.edit().putString("playlists", array.toString()).apply()
        }
    }

    private fun encodePlaylist(value: LocalPlaylist): JSONObject {
        val addedAt = JSONObject()
        value.trackAddedAt.forEach { (key, at) -> addedAt.put(key, at) }
        val snapshots = JSONObject()
        value.trackSnapshots.forEach { (key, track) ->
            snapshots.put(key, MeloXTrackJson.encode(track))
        }
        return JSONObject()
            .put("id", value.id)
            .put("name", value.name)
            .put("trackKeys", JSONArray(value.trackKeys))
            .put("trackAddedAt", addedAt)
            .put("trackSnapshots", snapshots)
    }

    /**
     * 删除自建歌单。[recordTombstone] 为 false 时只本地移除，供云同步应用远端
     * 墓碑使用（远端时间戳已经落过，不能在这里刷新）。
     */
    fun removePlaylist(id: String, recordTombstone: Boolean = true) {
        synchronized(SharedLock) {
            if (recordTombstone) {
                writePlaylistTombstones(playlistTombstones().toMutableMap().also { it[id] = System.currentTimeMillis() })
            }
            val array = JSONArray()
            playlists().filterNot { it.id == id }.forEach { value -> array.put(encodePlaylist(value)) }
            preferences.edit().putString("playlists", array.toString()).apply()
        }
    }

    fun scanRoots(): List<LocalScanRoot> = synchronized(SharedLock) {
        readArray("roots").mapNotNull { value ->
        val item = value as? JSONObject ?: return@mapNotNull null
        val uri = item.optJsonString("uri") ?: return@mapNotNull null
        LocalScanRoot(uri, item.optInt("flags", 0))
        }
    }

    fun addScanRoot(root: LocalScanRoot) {
        synchronized(SharedLock) {
            val roots = scanRoots().filterNot { it.uri == root.uri } + root
            val array = JSONArray()
            roots.forEach { array.put(JSONObject().put("uri", it.uri).put("flags", it.persistedFlags)) }
            preferences.edit().putString("roots", array.toString()).apply()
        }
    }

    fun removeScanRoot(uri: String) {
        synchronized(SharedLock) {
            val array = JSONArray()
            scanRoots().filterNot { it.uri == uri }.forEach {
                array.put(JSONObject().put("uri", it.uri).put("flags", it.persistedFlags))
            }
            preferences.edit().putString("roots", array.toString()).apply()
        }
    }

    private fun readArray(key: String): List<Any> {
        val raw = preferences.getString(key, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: run {
            // 解析失败不能当空库后被下一次保存永久覆盖：先把原始串备份到
            // 独立 key（保留第一份，不被后续损坏覆盖），再按空处理。
            backupCorruptValue(key, raw)
            return emptyList()
        }
        return buildList { for (index in 0 until array.length()) add(array.opt(index)) }
    }

    private fun backupCorruptValue(key: String, raw: String) {
        if (raw.isBlank()) return
        val backupKey = "$key.corrupt_backup"
        val existing = preferences.getString(backupKey, null)
        if (existing == null) {
            preferences.edit().putString(backupKey, raw).apply()
        }
    }

    private fun readTombstoneMap(key: String): Map<String, Long> {
        val raw = preferences.getString(key, null) ?: return emptyMap()
        val value = runCatching { JSONObject(raw) }.getOrNull() ?: run {
            backupCorruptValue(key, raw)
            return emptyMap()
        }
        return value.keys().asSequence().associateWith { value.optLong(it) }
    }

    private fun encodeTrack(track: LocalTrackRecord) = JSONObject()
        .put("fileKey", track.fileKey)
        .put("contentUri", track.contentUri)
        .put("displayName", track.displayName)
        .put("title", track.title)
        .put("artist", track.artist)
        .put("album", track.album)
        .put("durationMs", track.durationMs)
        .put("mimeType", track.mimeType)
        .put("sizeBytes", track.sizeBytes)
        .put("lastModifiedMs", track.lastModifiedMs)
        .put("sourceRootUri", track.sourceRootUri)
        .put("artworkUri", track.artworkUri)
        .put("isFavorite", track.isFavorite)
        .put("recognizedNeteaseId", track.recognizedNeteaseId)
        .put("recognizedTitle", track.recognizedTitle)
        .put("recognizedArtist", track.recognizedArtist)
        .put("recognizedAlbum", track.recognizedAlbum)
        .put("recognizedArtworkUrl", track.recognizedArtworkUrl)
        .put("cachedLyrics", track.cachedLyrics?.let(LocalLyricsCodec::encodeLyrics))

    private fun decodeTrack(value: Any): LocalTrackRecord? {
        val item = value as? JSONObject ?: return null
        val key = item.optJsonString("fileKey") ?: return null
        return LocalTrackRecord(
            fileKey = key,
            contentUri = item.optJsonString("contentUri").orEmpty(),
            displayName = item.optJsonString("displayName").orEmpty(),
            title = item.optJsonString("title").orEmpty(),
            artist = item.optJsonString("artist").orEmpty(),
            album = item.optJsonString("album").orEmpty(),
            durationMs = item.optLong("durationMs"),
            mimeType = item.optJsonString("mimeType"),
            sizeBytes = item.optLong("sizeBytes"),
            lastModifiedMs = item.optLong("lastModifiedMs"),
            sourceRootUri = item.optJsonString("sourceRootUri"),
            artworkUri = item.optJsonString("artworkUri"),
            isFavorite = item.optBoolean("isFavorite"),
            recognizedNeteaseId = item.optLong("recognizedNeteaseId").takeIf { it > 0L },
            recognizedTitle = item.optJsonString("recognizedTitle"),
            recognizedArtist = item.optJsonString("recognizedArtist"),
            recognizedAlbum = item.optJsonString("recognizedAlbum"),
            recognizedArtworkUrl = item.optJsonString("recognizedArtworkUrl"),
            cachedLyrics = item.optJSONObject("cachedLyrics")?.let(LocalLyricsCodec::decodeLyrics),
        )
    }

}

internal object LocalLyricsCodec {
    internal fun encodeLyrics(document: LyricsDocument) = JSONObject()
        .put("source", document.source.name)
        .put("quality", document.quality.name)
        .put("pseudoTimingAllowed", document.pseudoTimingAllowed)
        .put("isUnsynchronized", document.isUnsynchronized)
        .put("lines", JSONArray().apply { document.lines.forEach { line ->
            put(JSONObject()
                .put("timeMs", line.timeMs).put("durationMs", line.durationMs).put("text", line.text)
                .put("translation", line.translation).put("romanization", line.romanization)
                .put("adaptTranslation", line.adaptTranslation)
                .put("agent", line.agent?.let(::encodeAgent))
                .put("accompaniment", JSONArray().apply { line.accompaniment.forEach { backing ->
                    put(JSONObject().put("timeMs", backing.timeMs).put("durationMs", backing.durationMs)
                        .put("text", backing.text).put("translation", backing.translation)
                        .put("romanization", backing.romanization).put("agent", backing.agent?.let(::encodeAgent))
                        .put("timingKind", backing.timingKind.name)
                        .put("syllables", JSONArray().apply { backing.syllables.forEach { put(encodeSyllable(it)) } }))
                } })
                .put("timingKind", line.timingKind.name)
                .put("syllables", JSONArray().apply { line.syllables.forEach { put(encodeSyllable(it)) } })
                .put("romanizationSyllables", JSONArray().apply { line.romanizationSyllables.forEach { put(encodeSyllable(it)) } }))
        } })

    private fun encodeSyllable(value: LyricSyllable) = JSONObject()
        .put("text", value.text).put("startTimeMs", value.startTimeMs).put("endTimeMs", value.endTimeMs)

    internal fun decodeLyrics(value: JSONObject): LyricsDocument = LyricsDocument(
        lines = buildList {
            val lines = value.optJSONArray("lines") ?: return@buildList
            for (index in 0 until lines.length()) {
                val line = lines.optJSONObject(index) ?: continue
                add(LyricLine(
                    timeMs = line.optLong("timeMs"),
                    durationMs = line.optLong("durationMs").takeIf { !line.isNull("durationMs") },
                    text = line.optString("text"),
                    translation = line.optString("translation").takeIf(String::isNotBlank),
                    romanization = line.optString("romanization").takeIf(String::isNotBlank),
                    adaptTranslation = line.optBoolean("adaptTranslation", false),
                    agent = line.optJSONObject("agent")?.let(::decodeAgent),
                    accompaniment = buildList {
                        val backing = line.optJSONArray("accompaniment") ?: return@buildList
                        for (backingIndex in 0 until backing.length()) {
                            val item = backing.optJSONObject(backingIndex) ?: continue
                            add(LyricAccompaniment(
                                timeMs = item.optLong("timeMs"),
                                durationMs = item.optLong("durationMs").takeIf { !item.isNull("durationMs") },
                                text = item.optString("text"),
                                translation = item.optString("translation").takeIf(String::isNotBlank),
                                romanization = item.optString("romanization").takeIf(String::isNotBlank),
                                agent = item.optJSONObject("agent")?.let(::decodeAgent),
                                syllables = decodeSyllables(item.optJSONArray("syllables")),
                                timingKind = runCatching { LyricTimingKind.valueOf(item.optString("timingKind")) }
                                    .getOrDefault(LyricTimingKind.Precise),
                            ))
                        }
                    },
                    timingKind = runCatching { LyricTimingKind.valueOf(line.optString("timingKind")) }.getOrDefault(LyricTimingKind.Precise),
                    syllables = decodeSyllables(line.optJSONArray("syllables")),
                    romanizationSyllables = decodeSyllables(line.optJSONArray("romanizationSyllables")),
                ))
            }
        },
        source = runCatching { LyricSource.valueOf(value.optString("source")) }.getOrDefault(LyricSource.Local),
        quality = runCatching { LyricQuality.valueOf(value.optString("quality")) }.getOrDefault(LyricQuality.Fallback),
        pseudoTimingAllowed = value.optBoolean("pseudoTimingAllowed", true),
        isUnsynchronized = value.optBoolean("isUnsynchronized", false),
    )

    private fun decodeSyllables(array: JSONArray?): List<LyricSyllable> = buildList {
        if (array == null) return@buildList
        for (index in 0 until array.length()) {
            val value = array.optJSONObject(index) ?: continue
            add(LyricSyllable(value.optString("text"), value.optLong("startTimeMs"), value.optLong("endTimeMs")))
        }
    }

    private fun encodeAgent(agent: LyricAgent) = JSONObject()
        .put("id", agent.id).put("name", agent.name).put("alignment", agent.alignment.name)

    private fun decodeAgent(value: JSONObject) = LyricAgent(
        value.optString("id"), value.optString("name"),
        runCatching { LyricAgentAlignment.valueOf(value.optString("alignment")) }.getOrDefault(LyricAgentAlignment.Normal),
    )
}
