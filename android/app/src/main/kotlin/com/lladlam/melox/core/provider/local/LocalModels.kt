package com.lladlam.melox.core.provider.local

import com.lladlam.melox.core.lyrics.LyricsDocument
import com.lladlam.melox.core.music.model.MusicTrack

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
