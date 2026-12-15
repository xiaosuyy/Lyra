package com.lladlam.melox.core.sync.webdav

import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.Serializable
import com.lladlam.melox.core.music.model.optJsonString
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream

/**
 * 官方 Lyra `SyncData` 的 ProtoBuf 解码模型（kotlinx-serialization-protobuf）。
 *
 * 字段编号与 Lyra `data/sync/model/SyncDataModels.kt` 的 @ProtoNumber 完全一致；
 * MeloX 用不到的段（syncLog、B站跳过规则、歌单使用统计、counter shards、歌词
 * 匹配字段等）**不声明**——kotlinx protobuf 解码时会跳过未知 tag，因此 Lyra
 * 写的任何快照都能解码。
 *
 * 用途：官方 Lyra 开启省流模式后，WebDAV 远端 `Lyra-sync.json` 的内容是
 * GZIP(ProtoBuf) 字节；MeloX 读取时解压后用本模型解码，转成内部
 * [WebDavSyncPayload.LyraSyncData] 走同一套合并逻辑。
 */
internal object WebDavLyraProto {

    @Serializable
    internal data class SyncData(
        @ProtoNumber(1) val version: String = "2.0",
        @ProtoNumber(2) val deviceId: String = "",
        @ProtoNumber(3) val deviceName: String = "",
        @ProtoNumber(4) val lastModified: Long = 0L,
        @ProtoNumber(5) val playlists: List<Playlist> = emptyList(),
        @ProtoNumber(6) val favoritePlaylists: List<FavoritePlaylist> = emptyList(),
        @ProtoNumber(7) val recentPlays: List<RecentPlay> = emptyList(),
        @ProtoNumber(9) val recentPlayDeletions: List<RecentPlayDeletion> = emptyList(),
        @ProtoNumber(10) val playbackStats: List<TrackStat> = emptyList(),
        @ProtoNumber(11) val playbackStatsClearedAt: Long = 0L,
        @ProtoNumber(12) val playbackStatBuckets: List<StatBucket> = emptyList(),
        @ProtoNumber(13) val playlistSongDeletions: List<PlaylistSongDeletion> = emptyList(),
        @ProtoNumber(18) val profileDisplayName: String = "",
        @ProtoNumber(19) val profileAvatarBase64: String = "",
        @ProtoNumber(20) val profileUpdatedAt: Long = 0L,
    )

    @Serializable
    internal data class Playlist(
        @ProtoNumber(1) val id: Long = 0L,
        @ProtoNumber(2) val name: String = "",
        @ProtoNumber(3) val songs: List<Song> = emptyList(),
        @ProtoNumber(4) val createdAt: Long = 0L,
        @ProtoNumber(5) val modifiedAt: Long = 0L,
        @ProtoNumber(6) val isDeleted: Boolean = false,
        @ProtoNumber(7) val songOrderVersion: Int = 0,
    )

    @Serializable
    internal data class Song(
        @ProtoNumber(1) val id: Long = 0L,
        @ProtoNumber(2) val name: String = "",
        @ProtoNumber(3) val artist: String = "",
        @ProtoNumber(4) val album: String = "",
        @ProtoNumber(6) val durationMs: Long = 0L,
        @ProtoNumber(7) val coverUrl: String? = null,
        @ProtoNumber(9) val addedAt: Long = 0L,
        @ProtoNumber(23) val channelId: String? = null,
        @ProtoNumber(24) val audioId: String? = null,
    )

    @Serializable
    internal data class RecentPlay(
        @ProtoNumber(1) val songId: Long = 0L,
        @ProtoNumber(2) val song: Song = Song(),
        @ProtoNumber(3) val playedAt: Long = 0L,
        @ProtoNumber(4) val deviceId: String = "",
        @ProtoNumber(5) val resumePositionMs: Long = 0L,
    )

    @Serializable
    internal data class RecentPlayDeletion(
        @ProtoNumber(1) val songId: Long = 0L,
        @ProtoNumber(2) val album: String = "",
        @ProtoNumber(4) val deletedAt: Long = 0L,
        @ProtoNumber(5) val deviceId: String = "",
    )

    @Serializable
    internal data class PlaylistSongDeletion(
        @ProtoNumber(1) val playlistId: Long = 0L,
        @ProtoNumber(2) val songId: Long = 0L,
        @ProtoNumber(3) val album: String = "",
        @ProtoNumber(5) val deletedAt: Long = 0L,
        @ProtoNumber(6) val deviceId: String = "",
    )

    @Serializable
    internal data class TrackStat(
        @ProtoNumber(1) val identityKey: String = "",
        @ProtoNumber(2) val name: String = "",
        @ProtoNumber(3) val artist: String = "",
        @ProtoNumber(4) val album: String = "",
        @ProtoNumber(6) val playCount: Int = 0,
        @ProtoNumber(7) val lastPlayedAt: Long = 0L,
        @ProtoNumber(9) val coverUrl: String? = null,
        @ProtoNumber(10) val durationMs: Long = 0L,
    )

    // 与 Lyra SyncPlaybackStatBucket 对齐：9=firstPlayedAt、10=coverUrl、11=durationMs
    // （此前 9/10 错位会与官方 varint/String wire type 冲突，导致真机快照解码失败）
    @Serializable
    internal data class StatBucket(
        @ProtoNumber(1) val dayStartAt: Long = 0L,
        @ProtoNumber(2) val identityKey: String = "",
        @ProtoNumber(3) val name: String = "",
        @ProtoNumber(4) val artist: String = "",
        @ProtoNumber(5) val album: String = "",
        @ProtoNumber(7) val playCount: Int = 0,
        @ProtoNumber(10) val coverUrl: String? = null,
        @ProtoNumber(11) val durationMs: Long = 0L,
    )

    @Serializable
    internal data class FavoritePlaylist(
        @ProtoNumber(1) val id: Long = 0L,
        @ProtoNumber(2) val name: String = "",
        @ProtoNumber(3) val coverUrl: String? = null,
        @ProtoNumber(4) val trackCount: Int = 0,
        @ProtoNumber(5) val source: String = "",
        @ProtoNumber(7) val addedTime: Long = 0L,
        @ProtoNumber(8) val modifiedAt: Long = 0L,
        @ProtoNumber(9) val isDeleted: Boolean = false,
        @ProtoNumber(10) val sortOrder: Long = 0L,
    )

    /** GZIP(ProtoBuf) 字节 -> [SyncData]。 */
    fun decodeGzip(content: ByteArray): SyncData {
        val protoBytes = gunzip(content)
        return ProtoBuf.decodeFromByteArray(SyncData.serializer(), protoBytes)
    }

    /** 诊断用：GZIP 解压（不解析 proto），失败时上层可见原因。 */
    internal fun gunzipForDiagnostics(content: ByteArray): ByteArray = gunzip(content)

    /** [SyncData] -> GZIP(ProtoBuf) 字节（模拟 Lyra 省流写入，用于自测与写路径）。 */
    fun encodeGzip(data: SyncData): ByteArray {
        val protoBytes = ProtoBuf.encodeToByteArray(SyncData.serializer(), data)
        val output = ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(output).use { gzip -> gzip.write(protoBytes) }
        return output.toByteArray()
    }

    /** 内部 LyraSyncData -> proto 模型（写 GZIP 路径用）。 */
    internal fun fromInternal(data: WebDavSyncPayload.LyraSyncData): SyncData = SyncData(
        version = data.version,
        deviceId = data.deviceId,
        deviceName = data.deviceName,
        lastModified = data.lastModified,
        playlists = data.playlists.map { playlist ->
            Playlist(
                id = playlist.id,
                name = playlist.name,
                songs = playlist.songs.mapNotNull { song -> protoSongFromJson(song.json) },
                createdAt = playlist.createdAt,
                modifiedAt = playlist.modifiedAt,
                isDeleted = playlist.isDeleted,
                songOrderVersion = playlist.songOrderVersion,
            )
        },
        favoritePlaylists = data.favoritePlaylists.map { item ->
            FavoritePlaylist(
                id = item.id,
                name = item.name,
                coverUrl = item.coverUrl,
                source = item.source,
                addedTime = item.addedTime,
                modifiedAt = item.modifiedAt,
                isDeleted = item.isDeleted,
                sortOrder = item.sortOrder,
            )
        },
        recentPlays = data.recentPlays.mapNotNull { play ->
            protoSongFromJson(play.song.json)?.let { song ->
                RecentPlay(
                    songId = song.id,
                    song = song,
                    playedAt = play.playedAt,
                    deviceId = play.deviceId,
                    resumePositionMs = play.resumePositionMs,
                )
            }
        },
        recentPlayDeletions = data.recentPlayDeletions.values.map { tomb ->
            RecentPlayDeletion(
                songId = tomb.songId,
                album = tomb.album,
                deletedAt = tomb.deletedAt,
                deviceId = tomb.deviceId,
            )
        },
        playbackStats = data.playbackStats.map { stat ->
            TrackStat(
                identityKey = stat.identityKey,
                name = stat.name,
                artist = stat.artist,
                album = stat.album,
                playCount = stat.playCount,
                lastPlayedAt = stat.lastPlayedAt,
                coverUrl = stat.coverUrl,
                durationMs = stat.durationMs,
            )
        },
        playbackStatsClearedAt = data.playbackStatsClearedAt,
        playbackStatBuckets = data.playbackStatBuckets.map { bucket ->
            StatBucket(
                dayStartAt = bucket.dayStartAt,
                identityKey = bucket.identityKey,
                name = bucket.name,
                artist = bucket.artist,
                album = bucket.album,
                playCount = bucket.playCount,
                coverUrl = bucket.coverUrl,
                durationMs = bucket.durationMs,
            )
        },
        playlistSongDeletions = data.playlistSongDeletions.values.map { tomb ->
            PlaylistSongDeletion(
                playlistId = WebDavLyraCodec.FAVORITES_PLAYLIST_ID,
                songId = tomb.songId,
                album = tomb.album,
                deletedAt = tomb.deletedAt,
                deviceId = tomb.deviceId,
            )
        },
        profileDisplayName = data.profileDisplayName,
        profileAvatarBase64 = data.profileAvatarBase64,
        profileUpdatedAt = data.profileUpdatedAt,
    )

    private fun protoSongFromJson(json: JSONObject): Song? {
        val channel = WebDavLyraCodec.normalizeChannel(
            json.optJsonString("channelId"),
            json.optJsonString("album"),
        ) ?: "netease"
        val audio = json.optJsonString("audioId")
            ?: json.optLong("id").takeIf { it != 0L }?.toString()
            ?: return null
        return Song(
            id = WebDavLyraCodec.songIdOf(channel, audio),
            name = json.optJsonString("name").orEmpty(),
            artist = json.optJsonString("artist").orEmpty(),
            album = json.optJsonString("album").orEmpty(),
            durationMs = json.optLong("durationMs", 0L),
            coverUrl = json.optJsonString("coverUrl"),
            addedAt = json.optLong("addedAt", 0L),
            channelId = channel,
            audioId = audio,
        )
    }

    private fun gunzip(data: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        GZIPInputStream(ByteArrayInputStream(data)).use { gzip ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0
            while (true) {
                val read = gzip.read(buffer)
                if (read == -1) break
                total += read
                require(total <= 16 * 1024 * 1024) { "Decompressed sync data is too large" }
                output.write(buffer, 0, read)
            }
        }
        return output.toByteArray()
    }

    // —— proto 模型 -> 内部 LyraSyncData ——

    internal fun toInternalSyncData(data: SyncData): WebDavSyncPayload.LyraSyncData = with(data) {
        WebDavSyncPayload.LyraSyncData(
            version = version,
            deviceId = deviceId,
            deviceName = deviceName,
            lastModified = lastModified,
            playlists = playlists.map { playlist ->
                WebDavSyncPayload.LyraPlaylist(
                    id = playlist.id,
                    name = playlist.name,
                    songs = playlist.songs.mapNotNull { song -> song.toInternalSong() },
                    createdAt = playlist.createdAt,
                    modifiedAt = playlist.modifiedAt,
                    isDeleted = playlist.isDeleted,
                    songOrderVersion = playlist.songOrderVersion,
                )
            },
            favoritePlaylists = favoritePlaylists.map { item ->
                WebDavSyncPayload.LyraFavoritePlaylist(
                    id = item.id,
                    name = item.name,
                    source = item.source,
                    coverUrl = item.coverUrl,
                    isDeleted = item.isDeleted,
                    addedTime = item.addedTime,
                    modifiedAt = item.modifiedAt,
                    sortOrder = item.sortOrder,
                )
            },
            recentPlays = recentPlays.mapNotNull { play ->
                play.song.toInternalSong()?.let { song ->
                    WebDavSyncPayload.LyraRecentPlay(
                        song = song,
                        playedAt = play.playedAt,
                        deviceId = play.deviceId,
                        resumePositionMs = play.resumePositionMs,
                    )
                }
            },
            recentPlayDeletions = recentPlayDeletions.mapNotNull { deletion ->
                deletion.toInternalTombstone()?.let { it.stableKey to it }
            }.toMap(),
            playbackStats = playbackStats.map { stat ->
                WebDavSyncPayload.LyraTrackStat(
                    identityKey = stat.identityKey,
                    name = stat.name,
                    artist = stat.artist,
                    album = stat.album,
                    playCount = stat.playCount,
                    lastPlayedAt = stat.lastPlayedAt,
                    coverUrl = stat.coverUrl,
                    durationMs = stat.durationMs,
                )
            },
            playbackStatsClearedAt = playbackStatsClearedAt,
            playbackStatBuckets = playbackStatBuckets.map { bucket ->
                WebDavSyncPayload.LyraStatBucket(
                    dayStartAt = bucket.dayStartAt,
                    identityKey = bucket.identityKey,
                    name = bucket.name,
                    artist = bucket.artist,
                    album = bucket.album,
                    playCount = bucket.playCount,
                    coverUrl = bucket.coverUrl,
                    durationMs = bucket.durationMs,
                )
            },
            playlistSongDeletions = playlistSongDeletions.mapNotNull { deletion ->
                deletion.toInternalTombstone()?.let { it.stableKey to it }
            }.toMap(),
            profileDisplayName = profileDisplayName,
            profileAvatarBase64 = profileAvatarBase64,
            profileUpdatedAt = profileUpdatedAt,
        )
    }

    private fun Song.toInternalSong(): WebDavSyncPayload.LyraSong? =
        WebDavLyraCodec.protoSongToTrack(id, name, artist, album, durationMs, coverUrl, channelId, audioId)
            ?.let { track -> WebDavSyncPayload.LyraSong(WebDavLyraCodec.encodeSong(track, addedAt)) }

    private fun RecentPlayDeletion.toInternalTombstone(): WebDavSyncPayload.LyraTombstone? {
        // album 位 = Lyra identity 渠道 hint，必须与歌曲 stableKey 的 channel
        // 规范化一致（"NETEASE"/"youtubeMusic" 等写法都归一），否则墓碑匹配不上歌。
        val channel = WebDavLyraCodec.normalizeChannel(album) ?: "netease"
        // songId 本身已是 Lyra 身份哈希（songIdOf(channel, audioId)），
        // 解码时不能再哈希一次，否则非网易云墓碑 key 永远匹配不上歌曲。
        return WebDavSyncPayload.LyraTombstone(
            songId = songId,
            album = channel,
            deletedAt = deletedAt,
            deviceId = deviceId,
        )
    }

    private fun PlaylistSongDeletion.toInternalTombstone(): WebDavSyncPayload.LyraTombstone? {
        val channel = WebDavLyraCodec.normalizeChannel(album) ?: "netease"
        // songId 本身已是 Lyra 身份哈希（songIdOf(channel, audioId)），
        // 解码时不能再哈希一次，否则非网易云墓碑 key 永远匹配不上歌曲。
        return WebDavSyncPayload.LyraTombstone(
            songId = songId,
            album = channel,
            deletedAt = deletedAt,
            deviceId = deviceId,
        )
    }
}
