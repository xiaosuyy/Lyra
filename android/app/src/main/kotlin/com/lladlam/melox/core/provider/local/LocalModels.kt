package com.lladlam.melox.core.provider.local

import com.lladlam.melox.core.lyrics.LyricsDocument
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.SourceId

data class LocalTrackRecord(
    val fileKey: String,
    val contentUri: String,
    val displayName: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val mimeType: String?,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val sourceRootUri: String? = null,
    val artworkUri: String? = null,
    val isFavorite: Boolean = false,
    val recognizedNeteaseId: Long? = null,
    val recognizedTitle: String? = null,
    val recognizedArtist: String? = null,
    val recognizedAlbum: String? = null,
    val recognizedArtworkUrl: String? = null,
    val cachedLyrics: LyricsDocument? = null,
    /** File-metadata quality facts, when the scanner/probe could read them. */
    val bitrateBps: Int? = null,
    val sampleRateHz: Int? = null,
    val codec: String? = null,
    /** folder.jpg/cover.jpg next to the file (SAF scans); embedded art wins. */
    val folderArtworkUri: String? = null,
    /** CUE-sheet split window; null for ordinary whole-file tracks. */
    val cueStartMs: Long? = null,
    val cueEndMs: Long? = null,
)

data class LocalScanRoot(
    val uri: String,
    val persistedFlags: Int,
)

data class LocalPlaylist(
    val id: String,
    val name: String,
    val trackKeys: List<String> = emptyList(),
    /**
     * 每首歌加入歌单的时间（key → 加入毫秒）。WebDAV 同步用：重加（addedAt
     * 晚于删除墓碑）会让歌复活并裁掉墓碑，与 Lyra 的 playlistSongDeletions
     * 语义一致。旧数据 / 缺失的 key 视为 0（墓碑恒胜）。
     */
    val trackAddedAt: Map<String, Long> = emptyMap(),
    /** 跨源歌曲的完整快照（key → track），在线歌曲加入本地自建歌单后靠它落库与恢复。 */
    val trackSnapshots: Map<String, MusicTrack> = emptyMap(),
)

/**
 * 本地自建歌单的曲目键：新写入一律 "source:value"，避免不同音源
 * 同数字 id 撞键（只能进一首 / 删一首删全部 / 快照互相覆盖）。
 * 旧数据是裸 value（本地 fileKey 或在线 id），读取时按裸键兼容解析。
 */
internal fun localPlaylistTrackKey(id: MusicResourceId): String = "${id.sourceId.value}:${id.value}"

/**
 * 解析 "source:value" 键；裸键（旧数据）或无法确认 source 前缀时返回 null，
 * 调用方走旧的裸键解析路径。plugin source 本身含冒号（plugin:com.x），
 * 因此 plugin 前缀取到第二个冒号为止；value 部分可含任意冒号。
 */
internal fun parseLocalPlaylistTrackKey(key: String): MusicResourceId? {
    val separator = if (key.startsWith("plugin:")) {
        key.indexOf(':', startIndex = "plugin:".length)
    } else {
        key.indexOf(':')
    }
    if (separator <= 0 || separator == key.lastIndex) return null
    val sourceId = SourceId.parse(key.substring(0, separator)) ?: return null
    val value = key.substring(separator + 1)
    if (value.isBlank()) return null
    return MusicResourceId(sourceId, value)
}

/**
 * 键是否指向这首歌：新键按 source+value 全等。旧裸键只对本地文件兼容
 * （fileKey 本身唯一）；裸的在线 id 无法确认来源，绝不能按 value 匹配任意
 * 音源——QQ 的 123 会顶掉网易云的 123。裸在线键靠 trackSnapshots 里存的
 * 完整身份核对（见 LocalProvider）。
 */
internal fun localPlaylistKeyMatches(key: String, id: MusicResourceId): Boolean {
    val parsed = parseLocalPlaylistTrackKey(key)
    return if (parsed != null) {
        parsed == id
    } else {
        id.sourceId.builtIn == com.lladlam.melox.core.music.model.MusicSource.Local &&
            key == id.value
    }
}
