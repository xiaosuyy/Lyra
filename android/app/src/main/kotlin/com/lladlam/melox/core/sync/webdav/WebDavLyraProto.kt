package com.lladlam.melox.core.sync.webdav

import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.Serializable
import com.lladlam.melox.core.music.model.MeloXTrackJson
import com.lladlam.melox.core.music.model.optJsonString
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream

/**
 * 官方 Lyra `SyncData` 的 ProtoBuf 解码模型（kotlinx-serialization-protobuf）。
 *
 * 字段编号与 Lyra `data/sync/model/SyncDataModels.kt` 的 @ProtoNumber 完全一致
 * （编号顺序与 JSON 字段顺序一致，已声明字段为锚点校验）。
 * MeloX 用不到的段（syncLog、B站跳过规则、歌单使用统计、counter shards、歌词
 * 匹配字段等）不声明为模型字段，而是按 wire format 原样捕获为
 * [WebDavSyncPayload.RawPassthrough] 并在回写时原样回注——重写快照绝不清零
 * Lyra 独有段。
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
        @ProtoNumber(5) val albumId: Long = 0L,
        @ProtoNumber(6) val durationMs: Long = 0L,
        @ProtoNumber(7) val coverUrl: String? = null,
        @ProtoNumber(8) val mediaUri: String? = null,
        @ProtoNumber(9) val addedAt: Long = 0L,
        @ProtoNumber(10) val userLyricOffsetMs: Long = 0L,
        // 11..22 (matchedSongId/subAudioId/lyric fields…) and 25+ are raw
        // passthrough, captured at wire level keyed by song stableKey.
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
        @ProtoNumber(3) val mediaUri: String? = null,
        @ProtoNumber(4) val deletedAt: Long = 0L,
        @ProtoNumber(5) val deviceId: String = "",
    )

    @Serializable
    internal data class PlaylistSongDeletion(
        @ProtoNumber(1) val playlistId: Long = 0L,
        @ProtoNumber(2) val songId: Long = 0L,
        @ProtoNumber(3) val album: String = "",
        @ProtoNumber(4) val mediaUri: String? = null,
        @ProtoNumber(5) val deletedAt: Long = 0L,
        @ProtoNumber(6) val deviceId: String = "",
        // 7 removedMembershipTokens: raw passthrough.
    )

    @Serializable
    internal data class TrackStat(
        @ProtoNumber(1) val identityKey: String = "",
        @ProtoNumber(2) val name: String = "",
        @ProtoNumber(3) val artist: String = "",
        @ProtoNumber(4) val album: String = "",
        @ProtoNumber(5) val totalListenMs: Long = 0L,
        @ProtoNumber(6) val playCount: Int = 0,
        @ProtoNumber(7) val lastPlayedAt: Long = 0L,
        @ProtoNumber(8) val firstPlayedAt: Long = 0L,
        @ProtoNumber(9) val coverUrl: String? = null,
        @ProtoNumber(10) val durationMs: Long = 0L,
        @ProtoNumber(11) val mediaUri: String? = null,
        @ProtoNumber(12) val id: Long = 0L,
        @ProtoNumber(13) val albumId: Long = 0L,
        @ProtoNumber(14) val counterBaseListenMs: Long = 0L,
        @ProtoNumber(15) val counterBasePlayCount: Long = 0L,
        // 16 counterShards: raw passthrough.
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
        @ProtoNumber(6) val totalListenMs: Long = 0L,
        @ProtoNumber(7) val playCount: Int = 0,
        @ProtoNumber(8) val lastPlayedAt: Long = 0L,
        @ProtoNumber(9) val firstPlayedAt: Long = 0L,
        @ProtoNumber(10) val coverUrl: String? = null,
        @ProtoNumber(11) val durationMs: Long = 0L,
        @ProtoNumber(12) val mediaUri: String? = null,
        @ProtoNumber(13) val id: Long = 0L,
        @ProtoNumber(14) val albumId: Long = 0L,
        @ProtoNumber(15) val counterBaseListenMs: Long = 0L,
        @ProtoNumber(16) val counterBasePlayCount: Long = 0L,
        // 17 counterShards: raw passthrough.
    )

    @Serializable
    internal data class FavoritePlaylist(
        @ProtoNumber(1) val id: Long = 0L,
        @ProtoNumber(2) val name: String = "",
        @ProtoNumber(3) val coverUrl: String? = null,
        @ProtoNumber(4) val trackCount: Int = 0,
        @ProtoNumber(5) val source: String = "",
        @ProtoNumber(6) val songs: List<Song> = emptyList(),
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

    internal class DecodedProto(
        val data: SyncData,
        val passthrough: WebDavSyncPayload.RawPassthrough?,
        val logicalTombstones: List<WebDavSyncPayload.LogicalTombstone>,
    )

    /** MeloX-only top-level field carrying logical tombstones (JSON text). */
    internal const val LogicalTombstonesField = 1001

    /** Decode plus raw unknown-field capture for verbatim re-emission. */
    fun decodeGzipWithPassthrough(content: ByteArray): DecodedProto {
        val protoBytes = gunzip(content)
        val data = ProtoBuf.decodeFromByteArray(SyncData.serializer(), protoBytes)
        val extracted = runCatching { extractPassthrough(protoBytes) }.getOrNull()
        return DecodedProto(
            data = data,
            passthrough = extracted?.first,
            logicalTombstones = extracted?.second.orEmpty(),
        )
    }

    /** 诊断用：GZIP 解压（不解析 proto），失败时上层可见原因。 */
    internal fun gunzipForDiagnostics(content: ByteArray): ByteArray = gunzip(content)

    /** [SyncData] -> GZIP(ProtoBuf) 字节（模拟 Lyra 省流写入，用于自测与写路径）。 */
    fun encodeGzip(data: SyncData): ByteArray = encodeGzip(data, null, emptyList())

    /**
     * Encode with raw passthrough re-injected at wire level (top-level
     * unknown segments + nested unknown fields) and MeloX logical
     * tombstones appended as field [LogicalTombstonesField].
     */
    fun encodeGzip(
        data: SyncData,
        passthrough: WebDavSyncPayload.RawPassthrough?,
        logicalTombstones: List<WebDavSyncPayload.LogicalTombstone>,
    ): ByteArray {
        var protoBytes = ProtoBuf.encodeToByteArray(SyncData.serializer(), data)
        if (passthrough != null || logicalTombstones.isNotEmpty()) {
            protoBytes = runCatching {
                injectPassthrough(protoBytes, passthrough, logicalTombstones)
            }.getOrDefault(protoBytes)
        }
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
                coverUrl = item.coverUrl?.let(MeloXTrackJson::sanitizeArtworkUrl),
                trackCount = item.trackCount,
                source = item.source,
                songs = item.songs.mapNotNull { song -> protoSongFromJson(song.json) },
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
                mediaUri = tomb.mediaUri,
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
                totalListenMs = stat.totalListenMs,
                playCount = stat.playCount,
                lastPlayedAt = stat.lastPlayedAt,
                firstPlayedAt = stat.firstPlayedAt,
                coverUrl = stat.coverUrl?.let(MeloXTrackJson::sanitizeArtworkUrl),
                durationMs = stat.durationMs,
                mediaUri = stat.mediaUri,
                id = stat.id,
                albumId = stat.albumId,
                counterBaseListenMs = stat.counterBaseListenMs,
                counterBasePlayCount = stat.counterBasePlayCount,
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
                totalListenMs = bucket.totalListenMs,
                playCount = bucket.playCount,
                lastPlayedAt = bucket.lastPlayedAt,
                firstPlayedAt = bucket.firstPlayedAt,
                coverUrl = bucket.coverUrl?.let(MeloXTrackJson::sanitizeArtworkUrl),
                durationMs = bucket.durationMs,
                mediaUri = bucket.mediaUri,
                id = bucket.id,
                albumId = bucket.albumId,
                counterBaseListenMs = bucket.counterBaseListenMs,
                counterBasePlayCount = bucket.counterBasePlayCount,
            )
        },
        playlistSongDeletions = data.playlistSongDeletions.values.map { tomb ->
            PlaylistSongDeletion(
                playlistId = tomb.playlistId,
                songId = tomb.songId,
                album = tomb.album,
                mediaUri = tomb.mediaUri,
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
            albumId = json.optLong("albumId", 0L),
            durationMs = json.optLong("durationMs", 0L),
            coverUrl = json.optJsonString("coverUrl")?.let(MeloXTrackJson::sanitizeArtworkUrl),
            mediaUri = json.optJsonString("mediaUri"),
            addedAt = json.optLong("addedAt", 0L),
            userLyricOffsetMs = json.optLong("userLyricOffsetMs", 0L),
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
                    coverUrl = item.coverUrl?.let(MeloXTrackJson::sanitizeArtworkUrl),
                    isDeleted = item.isDeleted,
                    addedTime = item.addedTime,
                    modifiedAt = item.modifiedAt,
                    sortOrder = item.sortOrder,
                    trackCount = item.trackCount,
                    songs = item.songs.mapNotNull { song -> song.toInternalSong() },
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
                deletion.toInternalTombstone()?.let { it.mapKey to it }
            }.toMap(),
            playbackStats = playbackStats.map { stat ->
                WebDavSyncPayload.LyraTrackStat(
                    identityKey = stat.identityKey,
                    name = stat.name,
                    artist = stat.artist,
                    album = stat.album,
                    playCount = stat.playCount,
                    lastPlayedAt = stat.lastPlayedAt,
                    coverUrl = stat.coverUrl?.let(MeloXTrackJson::sanitizeArtworkUrl),
                    durationMs = stat.durationMs,
                    totalListenMs = stat.totalListenMs,
                    firstPlayedAt = stat.firstPlayedAt,
                    mediaUri = stat.mediaUri,
                    id = stat.id,
                    albumId = stat.albumId,
                    counterBaseListenMs = stat.counterBaseListenMs,
                    counterBasePlayCount = stat.counterBasePlayCount,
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
                    coverUrl = bucket.coverUrl?.let(MeloXTrackJson::sanitizeArtworkUrl),
                    durationMs = bucket.durationMs,
                    totalListenMs = bucket.totalListenMs,
                    lastPlayedAt = bucket.lastPlayedAt,
                    firstPlayedAt = bucket.firstPlayedAt,
                    mediaUri = bucket.mediaUri,
                    id = bucket.id,
                    albumId = bucket.albumId,
                    counterBaseListenMs = bucket.counterBaseListenMs,
                    counterBasePlayCount = bucket.counterBasePlayCount,
                )
            },
            playlistSongDeletions = playlistSongDeletions.mapNotNull { deletion ->
                deletion.toInternalTombstone()?.let { it.mapKey to it }
            }.toMap(),
            profileDisplayName = profileDisplayName,
            profileAvatarBase64 = profileAvatarBase64,
            profileUpdatedAt = profileUpdatedAt,
        )
    }

    private fun Song.toInternalSong(): WebDavSyncPayload.LyraSong? =
        WebDavLyraCodec.protoSongToTrack(id, name, artist, album, durationMs, coverUrl, channelId, audioId)
            ?.let { track ->
                // Overlay proto-only fields encodeSong would zero.
                val json = WebDavLyraCodec.encodeSong(track, addedAt)
                    .put("albumId", albumId)
                    .put("userLyricOffsetMs", userLyricOffsetMs)
                if (mediaUri != null) json.put("mediaUri", mediaUri)
                WebDavSyncPayload.LyraSong(json)
            }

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
            playlistId = 0L,
            mediaUri = mediaUri,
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
            // Preserve scope: non-favorites tombstones pass through untouched
            // and are never applied to the favorites playlist.
            playlistId = playlistId,
            mediaUri = mediaUri,
        )
    }

    // —— Wire-level unknown-field passthrough ——
    // Known field numbers per message; everything else is captured as a
    // whole wire record and re-emitted verbatim on rewrite.

    private val KnownTopFields = setOf(1, 2, 3, 4, 5, 6, 7, 9, 10, 11, 12, 13, 18, 19, 20)
    private val KnownPlaylistFields = setOf(1, 2, 3, 4, 5, 6, 7)
    private val KnownSongFields = setOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 23, 24)
    private val KnownFavoritePlaylistFields = setOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
    private val KnownRecentPlayFields = setOf(1, 2, 3, 4, 5)
    private val KnownRecentDeletionFields = setOf(1, 2, 3, 4, 5)
    private val KnownPlaylistDeletionFields = setOf(1, 2, 3, 4, 5, 6)
    private val KnownTrackStatFields = (1..15).toSet()
    private val KnownStatBucketFields = (1..16).toSet()

    private class WireField(
        val number: Int,
        val wireType: Int,
        /** Whole record (tag + payload). */
        val record: ByteArray,
        /** Length-delimited payload, or null for other wire types. */
        val payload: ByteArray?,
        /** Varint value, or 0 for other wire types. */
        val varint: Long,
    )

    private fun parseWire(bytes: ByteArray): List<WireField> {
        val fields = mutableListOf<WireField>()
        var pos = 0
        fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                require(pos < bytes.size) { "truncated varint" }
                val byte = bytes[pos++].toInt() and 0xff
                result = result or ((byte and 0x7f).toLong() shl shift)
                if (byte and 0x80 == 0) return result
                shift += 7
                require(shift < 70) { "varint too long" }
            }
        }
        while (pos < bytes.size) {
            val start = pos
            val tag = readVarint()
            val number = (tag ushr 3).toInt()
            val wireType = (tag and 0x7).toInt()
            require(number > 0) { "invalid field number" }
            var payload: ByteArray? = null
            var varint = 0L
            when (wireType) {
                0 -> varint = readVarint()
                1 -> {
                    require(pos + 8 <= bytes.size) { "truncated 64-bit field" }
                    pos += 8
                }
                2 -> {
                    val length = readVarint()
                    require(length in 0..(bytes.size - pos).toLong()) { "truncated length-delimited field" }
                    payload = bytes.copyOfRange(pos, pos + length.toInt())
                    pos += length.toInt()
                }
                5 -> {
                    require(pos + 4 <= bytes.size) { "truncated 32-bit field" }
                    pos += 4
                }
                else -> throw IllegalArgumentException("unsupported wire type $wireType")
            }
            fields += WireField(number, wireType, bytes.copyOfRange(start, pos), payload, varint)
        }
        return fields
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Long) {
        var remaining = value
        while (true) {
            val byte = (remaining and 0x7f).toInt()
            remaining = remaining ushr 7
            if (remaining == 0L) {
                out.write(byte)
                return
            }
            out.write(byte or 0x80)
        }
    }

    private fun lengthDelimitedRecord(number: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        writeVarint(out, (number.toLong() shl 3) or 2L)
        writeVarint(out, payload.size.toLong())
        out.write(payload)
        return out.toByteArray()
    }

    private fun List<WireField>.varintField(number: Int): Long =
        firstOrNull { it.number == number && it.wireType == 0 }?.varint ?: 0L

    private fun List<WireField>.stringField(number: Int): String =
        firstOrNull { it.number == number && it.wireType == 2 }
            ?.payload?.toString(Charsets.UTF_8).orEmpty()

    /** Song stableKey from wire fields (id + normalized channel). */
    private fun songStableKey(fields: List<WireField>): String {
        val channel = WebDavLyraCodec.normalizeChannel(
            fields.stringField(23).takeIf(String::isNotBlank),
            fields.stringField(4).takeIf(String::isNotBlank),
        ) ?: "netease"
        return "${fields.varintField(1)}|$channel|"
    }

    private fun captureUnknown(
        fields: List<WireField>,
        known: Set<Int>,
        key: String,
        into: MutableMap<String, MutableList<ByteArray>>,
    ) {
        fields.filter { it.number !in known }.forEach { field ->
            into.getOrPut(key) { mutableListOf() } += field.record
        }
    }

    private fun captureSongUnknown(
        songPayload: ByteArray,
        into: MutableMap<String, MutableList<ByteArray>>,
    ) {
        val fields = parseWire(songPayload)
        captureUnknown(fields, KnownSongFields, "song:${songStableKey(fields)}", into)
    }

    private fun extractPassthrough(
        protoBytes: ByteArray,
    ): Pair<WebDavSyncPayload.RawPassthrough?, List<WebDavSyncPayload.LogicalTombstone>> {
        val topProto = mutableListOf<ByteArray>()
        val nested = LinkedHashMap<String, MutableList<ByteArray>>()
        var logicalTombstones = emptyList<WebDavSyncPayload.LogicalTombstone>()
        parseWire(protoBytes).forEach { field ->
            when {
                field.number == LogicalTombstonesField && field.wireType == 2 -> {
                    logicalTombstones = parseLogicalTombstones(
                        field.payload?.toString(Charsets.UTF_8).orEmpty(),
                    )
                }
                field.number !in KnownTopFields -> topProto += field.record
                field.wireType == 2 && field.payload != null -> {
                    val sub = parseWire(field.payload!!)
                    when (field.number) {
                        5 -> {
                            captureUnknown(
                                sub, KnownPlaylistFields,
                                "playlist:${sub.varintField(1)}", nested,
                            )
                            sub.filter { it.number == 3 && it.payload != null }
                                .forEach { captureSongUnknown(it.payload!!, nested) }
                        }
                        6 -> {
                            captureUnknown(
                                sub, KnownFavoritePlaylistFields,
                                "favpl:${sub.varintField(1)}|${sub.stringField(5)}", nested,
                            )
                            sub.filter { it.number == 6 && it.payload != null }
                                .forEach { captureSongUnknown(it.payload!!, nested) }
                        }
                        7 -> {
                            val songFields = sub.firstOrNull { it.number == 2 && it.payload != null }
                                ?.payload?.let(::parseWire)
                            val stableKey = songFields?.let(::songStableKey).orEmpty()
                            captureUnknown(
                                sub, KnownRecentPlayFields,
                                "recent:$stableKey|${sub.varintField(3)}", nested,
                            )
                            sub.firstOrNull { it.number == 2 && it.payload != null }
                                ?.payload?.let { captureSongUnknown(it, nested) }
                        }
                        9 -> {
                            val channel = WebDavLyraCodec.normalizeChannel(
                                sub.stringField(2).takeIf(String::isNotBlank),
                            ) ?: "netease"
                            captureUnknown(
                                sub, KnownRecentDeletionFields,
                                "tomb:0|${sub.varintField(1)}|$channel|", nested,
                            )
                        }
                        10 -> captureUnknown(
                            sub, KnownTrackStatFields,
                            "stat:${sub.stringField(1)}", nested,
                        )
                        12 -> captureUnknown(
                            sub, KnownStatBucketFields,
                            "bucket:${sub.varintField(1)}|${sub.stringField(2)}", nested,
                        )
                        13 -> {
                            val channel = WebDavLyraCodec.normalizeChannel(
                                sub.stringField(3).takeIf(String::isNotBlank),
                            ) ?: "netease"
                            captureUnknown(
                                sub, KnownPlaylistDeletionFields,
                                "tomb:${sub.varintField(1)}|${sub.varintField(2)}|$channel|",
                                nested,
                            )
                        }
                    }
                }
            }
        }
        val passthrough = WebDavSyncPayload.RawPassthrough(
            topProto = topProto,
            nestedProto = nested,
        ).takeIf { !it.isEmpty() }
        return passthrough to logicalTombstones
    }

    private fun parseLogicalTombstones(
        text: String,
    ): List<WebDavSyncPayload.LogicalTombstone> = runCatching {
        val array = org.json.JSONArray(text)
        buildList {
            for (index in 0 until array.length()) {
                val value = array.optJSONObject(index) ?: continue
                val logicalKey = value.optJsonString("logicalKey") ?: continue
                add(
                    WebDavSyncPayload.LogicalTombstone(
                        playlistId = value.optLong("playlistId", 0L),
                        logicalKey = logicalKey,
                        deletedAt = value.optLong("deletedAt", 0L),
                        stableKey = value.optJsonString("stableKey").orEmpty(),
                    ),
                )
            }
        }
    }.getOrDefault(emptyList())

    private fun injectPassthrough(
        protoBytes: ByteArray,
        passthrough: WebDavSyncPayload.RawPassthrough?,
        logicalTombstones: List<WebDavSyncPayload.LogicalTombstone>,
    ): ByteArray {
        val nested = passthrough?.nestedProto.orEmpty()
        fun injectIntoSong(songPayload: ByteArray): ByteArray {
            val fields = parseWire(songPayload)
            val records = nested["song:${songStableKey(fields)}"].orEmpty()
            if (records.isEmpty()) return songPayload
            val out = ByteArrayOutputStream()
            out.write(songPayload)
            records.forEach(out::write)
            return out.toByteArray()
        }
        fun rebuildSubMessage(
            payload: ByteArray,
            key: String,
            songFieldNumber: Int?,
        ): ByteArray {
            val out = ByteArrayOutputStream()
            parseWire(payload).forEach { field ->
                if (songFieldNumber != null && field.number == songFieldNumber &&
                    field.wireType == 2 && field.payload != null
                ) {
                    out.write(
                        lengthDelimitedRecord(field.number, injectIntoSong(field.payload!!)),
                    )
                } else {
                    out.write(field.record)
                }
            }
            nested[key].orEmpty().forEach(out::write)
            return out.toByteArray()
        }
        val out = ByteArrayOutputStream()
        parseWire(protoBytes).forEach { field ->
            if (field.wireType == 2 && field.payload != null) {
                val sub = parseWire(field.payload!!)
                val rebuilt = when (field.number) {
                    5 -> rebuildSubMessage(field.payload!!, "playlist:${sub.varintField(1)}", 3)
                    6 -> rebuildSubMessage(
                        field.payload,
                        "favpl:${sub.varintField(1)}|${sub.stringField(5)}",
                        6,
                    )
                    7 -> {
                        val songFields = sub.firstOrNull { it.number == 2 && it.payload != null }
                            ?.payload?.let(::parseWire)
                        val stableKey = songFields?.let(::songStableKey).orEmpty()
                        rebuildSubMessage(
                            field.payload,
                            "recent:$stableKey|${sub.varintField(3)}",
                            2,
                        )
                    }
                    9 -> {
                        val channel = WebDavLyraCodec.normalizeChannel(
                            sub.stringField(2).takeIf(String::isNotBlank),
                        ) ?: "netease"
                        rebuildSubMessage(
                            field.payload,
                            "tomb:0|${sub.varintField(1)}|$channel|",
                            null,
                        )
                    }
                    10 -> rebuildSubMessage(field.payload!!, "stat:${sub.stringField(1)}", null)
                    12 -> rebuildSubMessage(
                        field.payload,
                        "bucket:${sub.varintField(1)}|${sub.stringField(2)}",
                        null,
                    )
                    13 -> {
                        val channel = WebDavLyraCodec.normalizeChannel(
                            sub.stringField(3).takeIf(String::isNotBlank),
                        ) ?: "netease"
                        rebuildSubMessage(
                            field.payload,
                            "tomb:${sub.varintField(1)}|${sub.varintField(2)}|$channel|",
                            null,
                        )
                    }
                    else -> null
                }
                if (rebuilt != null) {
                    out.write(lengthDelimitedRecord(field.number, rebuilt))
                } else {
                    out.write(field.record)
                }
            } else {
                out.write(field.record)
            }
        }
        passthrough?.topProto.orEmpty().forEach(out::write)
        if (logicalTombstones.isNotEmpty()) {
            val array = org.json.JSONArray()
            logicalTombstones.forEach { tomb ->
                array.put(
                    JSONObject()
                        .put("playlistId", tomb.playlistId)
                        .put("logicalKey", tomb.logicalKey)
                        .put("deletedAt", tomb.deletedAt)
                        .put("stableKey", tomb.stableKey),
                )
            }
            out.write(
                lengthDelimitedRecord(
                    LogicalTombstonesField,
                    array.toString().toByteArray(Charsets.UTF_8),
                ),
            )
        }
        return out.toByteArray()
    }
}
