package com.lladlam.melox.core.sync.webdav

import com.lladlam.melox.core.music.model.MeloXTrackJson
import com.lladlam.melox.core.music.model.MusicAlbumRef
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.TrackAvailability
import com.lladlam.melox.core.music.model.cleanTrackId
import com.lladlam.melox.core.music.model.optJsonString
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Lyra（官方）同步快照的编解码层。
 *
 * 快照本体是 Lyra `SyncData` 的 kotlinx.serialization JSON（字段名 = 属性名，
 * encodeDefaults=true / explicitNulls=false / ignoreUnknownKeys=true），文件名
 * `Lyra-sync.json`。MeloX 只实现 JSON 读写：远端是 GZIP(ProtoBuf)（Lyra 省流
 * 模式）时无法解析，报错提示到 Lyra 关闭省流。
 *
 * 歌曲身份与 Lyra `SongIdentity` 完全一致，否则同一首歌在两端对不上：
 *  - SongIdentity(id: Long, album: channel, mediaUri: null)；
 *  - stableKey = "id|album|mediaUri"；
 *  - netease: id = 平台数字 id；其它源: id = stableHash("$channel|$audio|")；
 *  - stableHash = SHA-256(UTF-8) 前 8 字节按大端拼 Long（0 -> 1），
 *    复刻 Lyra `stableYouTubeMusicId`。
 *
 * MeloX 数据 <-> Lyra 段的映射见 [WebDavSyncPayload] 的 localSnapshot / applyLocal。
 */
object WebDavLyraCodec {
    const val FAVORITES_PLAYLIST_ID = -1001L
    const val FAVORITES_PLAYLIST_NAME = "我喜欢的音乐"
    const val DISPLAY_ORDER_SONG_ORDER_VERSION = 1
    const val CURRENT_SYNC_METADATA_VERSION = 1
    const val SYNC_DATA_VERSION = "2.0"
    const val ARTIST_SOURCE_NETEASE = "neteaseArtist"
    const val ARTIST_SOURCE_TENCENT = "tencentArtist"
    const val CHANNEL_YOUTUBE_MUSIC = "youtube_music"
    const val CHANNEL_TENCENT = "tencent"
    const val MELOX_QQ_MUSIC = "qq_music"

    // —— 渠道规范化（与 Lyra SongIdentity.normalizedChannelId 一致） ——

    /**
     * 渠道别名归一 + fallback：Lyra 写的 channelId 有 "youtubeMusic" 这类驼峰值，
     * 不归一会让身份 key 与 Lyra 对不上，还会让 SourceId.parse 拒绝整首歌。
     * Lyra 语义：lowercase -> alias 归一（youtube/ytmusic/youtubemusic ->
     * youtube_music）-> channelId 缺失时从 album hint 推断（"Bilibili..."/
     * "Netease..."）。仍为空返回 null，由调用方决定默认值。
     */
    fun normalizeChannel(rawChannelId: String?, albumHint: String? = null): String? {
        val channel = rawChannelId?.trim()?.cleanTrackId()
            ?.lowercase(java.util.Locale.US)
            ?.let(::normalizeChannelAlias)
        if (channel != null) return channel
        val album = albumHint.orEmpty()
        return when {
            album.startsWith("Bilibili", ignoreCase = true) -> "bilibili"
            album.startsWith("Netease", ignoreCase = true) -> "netease"
            else -> null
        }
    }

    private fun normalizeChannelAlias(channel: String): String = when (channel) {
        "youtube", "ytmusic", "youtubemusic", "youtube_music" -> CHANNEL_YOUTUBE_MUSIC
        // Lyra 的 QQ 音乐渠道叫 tencent；MeloX 早前上传过快照的写的是 qq_music，
        // 两者必须归一到同一身份，否则同一首歌在两端/两版之间会对不上。
        "tencent", "qq", "qqmusic", "qq_music" -> CHANNEL_TENCENT
        else -> channel
    }

    /**
     * MeloX `SourceId.value` -> Lyra channelId（写快照用）。
     * QQ 音乐在 Lyra 里是 tencent，其他源两边同名。
     */
    fun lyraChannelOf(meloXSourceValue: String): String = when (meloXSourceValue.lowercase(java.util.Locale.US)) {
        "qq_music", "qqmusic", "qq", CHANNEL_TENCENT -> CHANNEL_TENCENT
        else -> meloXSourceValue.lowercase(java.util.Locale.US)
    }

    /** Lyra channelId -> MeloX `SourceId.value`（读快照建曲目用）。 */
    fun meloXSourceValueOf(channel: String): String = when (channel) {
        CHANNEL_TENCENT -> MELOX_QQ_MUSIC
        else -> channel
    }

    /** SourceId 兜底：把渠道里 SourceId 命名空间外的字符替换成 '_'，避免整首歌被丢。 */
    private fun parseChannelLenient(channel: String): com.lladlam.melox.core.music.model.SourceId? =
        com.lladlam.melox.core.music.model.SourceId.parse(channel)
            ?: channel.replace(Regex("[^a-z0-9_]"), "_").let { sanitized ->
                com.lladlam.melox.core.music.model.SourceId.parse(sanitized)
            }

    // —— 身份 ——

    /** 与 Lyra stableYouTubeMusicId 一致的字符串 -> Long 稳定哈希。 */
    fun stableHash(value: String): Long {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
        var result = 0L
        for (index in 0 until 8) {
            result = (result shl 8) or (digest[index].toLong() and 0xff)
        }
        return if (result == 0L) 1L else result
    }

    fun dataClassOf(track: MusicTrack): String = lyraChannelOf(track.id.sourceId.value)

    fun audioIdOf(track: MusicTrack): String = track.id.value

    /** 与 Lyra stableRemoteIdentityId 一致：netease 用数字 id，其它源用哈希。 */
    fun songIdOf(channel: String, audioId: String): Long =
        if (channel == "netease") {
            audioId.toLongOrNull() ?: stableHash("$channel|$audioId|")
        } else {
            stableHash("$channel|$audioId|")
        }

    /** 歌曲的 Lyra 身份 stableKey：id|album|mediaUri（远端源 mediaUri=null）。 */
    fun stableKeyOf(channel: String, audioId: String): String =
        "${songIdOf(channel, audioId)}|$channel|"

    /** MeloX track -> Lyra 身份；本地歌曲返回 null（Lyra 不同步本地文件）。 */
    fun identityOf(track: MusicTrack): Pair<Long, String>? {
        val channel = dataClassOf(track)
        if (channel == "local") return null
        val audio = audioIdOf(track).cleanTrackId()
            ?: return null
        return songIdOf(channel, audio) to channel
    }

    fun stableKeyOf(track: MusicTrack): String? {
        val (id, channel) = identityOf(track) ?: return null
        return "$id|$channel|"
    }

    /** 最近播放条目 -> Lyra stableKey；来源不明（本地文件等）返回 null。 */
    internal fun entryLyraKey(entry: com.lladlam.melox.playback.MeloXRecentPlayStore.Entry): String? {
        val channel = entry.sourceValue?.trim()?.cleanTrackId()
            ?.let(::lyraChannelOf)
            ?: return null
        if (channel == "local") return null
        val audio = entry.resourceId?.cleanTrackId()
            ?: entry.mediaId.trim().cleanTrackId()
            ?: return null
        return "${songIdOf(channel, audio)}|$channel|"
    }

    /** Lyra proto Song 字段 -> MeloX track；本地歌曲返回 null（Lyra 不同步本地文件）。 */
    fun protoSongToTrack(
        protoId: Long,
        name: String,
        artist: String,
        album: String,
        durationMs: Long,
        coverUrl: String?,
        channelId: String?,
        audioId: String?,
    ): MusicTrack? {
        val channel = normalizeChannel(channelId, album) ?: "netease"
        if (channel == "local") return null
        val audio = audioId?.trim()?.cleanTrackId()
            ?: protoId.takeIf { it != 0L }?.toString()
            ?: return null
        val sourceId = parseChannelLenient(meloXSourceValueOf(channel)) ?: return null
        return MusicTrack(
            id = MusicResourceId(sourceId, audio),
            title = name.ifBlank { "未知歌曲" },
            artists = artist.split('/')
                .filter(String::isNotEmpty)
                .map { MusicArtistRef(name = it) }
                .ifEmpty { listOf(MusicArtistRef(name = "未知歌手")) },
            album = album.takeIf(String::isNotBlank)?.let { MusicAlbumRef(name = it, artworkUrl = coverUrl?.let(MeloXTrackJson::sanitizeArtworkUrl)) },
            artworkUrl = coverUrl?.let(MeloXTrackJson::sanitizeArtworkUrl),
            durationMs = durationMs.takeIf { it > 0L },
            availability = TrackAvailability.Playable,
        )
    }

    // —— MusicTrack <-> LyraSong ——

    /** MeloX track -> SyncSong JSON。仅保留互通需要的字段，其余按 Lyra 默认值省略。 */
    fun encodeSong(track: MusicTrack, addedAt: Long): JSONObject {
        val channel = dataClassOf(track)
        val audio = audioIdOf(track)
        val songId = songIdOf(channel, audio)
        return JSONObject()
            .put("id", songId)
            .put("name", track.title)
            .put("artist", track.artists.joinToString("/") { it.name })
            .put("album", track.album?.name.orEmpty())
            .put("albumId", 0)
            .put("durationMs", track.durationMs ?: 0L)
            .put("coverUrl", track.artworkUrl?.takeIf { it.isNotBlank() && !it.startsWith("file:") && !it.startsWith("content:") }?.let(MeloXTrackJson::sanitizeArtworkUrl) ?: JSONObject.NULL)
            .put("mediaUri", JSONObject.NULL)
            .put("addedAt", addedAt)
            .put("userLyricOffsetMs", 0)
            .put("channelId", channel)
            .put("audioId", audio)
            .put("subAudioId", JSONObject.NULL)
            .put("playlistContextId", JSONObject.NULL)
            .put("syncMembershipTokens", JSONArray())
            .put("syncMetadataVersion", CURRENT_SYNC_METADATA_VERSION)
            // MeloX 播放通道：把完整 MusicTrack JSON 存进 matchedSongId（String），
            // 另一台 MeloX 读回时能原样重建可播放的曲目；Lyra 只把它当普通字符串
            // 使用，不参与它的语义。
            .put("matchedSongId", MeloXTrackJson.encode(track).toString())
    }

    /** SyncSong JSON -> MeloX track（优先用 matchedSongId 里的 MeloX 原始 JSON）。 */
    fun decodeSong(value: JSONObject): MusicTrack? {
        val rawMeloX = value.optJsonString("matchedSongId")
        if (rawMeloX != null) {
            runCatching { MeloXTrackJson.decode(JSONObject(rawMeloX)) }.getOrNull()?.let { decoded ->
                return repairLegacyChannel(decoded)
            }
        }
        val name = value.optJsonString("name").orEmpty()
        val artist = value.optJsonString("artist").orEmpty()
        val album = value.optJsonString("album").orEmpty()
        val channel = normalizeChannel(value.optJsonString("channelId"), album) ?: "netease"
        if (channel == "local") return null
        val audio = value.optJsonString("audioId")
            ?: value.optLong("id").takeIf { it != 0L }?.toString()
            ?: return null
        val cover = value.optJsonString("coverUrl")?.let(MeloXTrackJson::sanitizeArtworkUrl)
        val sourceId = parseChannelLenient(meloXSourceValueOf(channel)) ?: return null
        return MusicTrack(
            id = MusicResourceId(sourceId, audio),
            title = name.ifBlank { "未知歌曲" },
            artists = artist.split('/')
                .filter(String::isNotEmpty)
                .map { MusicArtistRef(name = it) }
                .ifEmpty { listOf(MusicArtistRef(name = "未知歌手")) },
            album = album.takeIf(String::isNotBlank)?.let { MusicAlbumRef(name = it, artworkUrl = cover) },
            artworkUrl = cover,
            durationMs = value.optLong("durationMs", 0L).takeIf { it > 0L },
            availability = TrackAvailability.Playable,
        )
    }

    fun songAddedAt(value: JSONObject): Long = value.optLong("addedAt", 0L)

    /**
     * 早前版本把 Lyra 渠道 "tencent" 直接当 SourceId 存进了曲库/快照，
     * 这种曲目 Resolver 找不到 provider，播放必然失败。读到旧数据时按
     * 渠道映射修回 MeloX 的内置音源（qq_music）。
     */
    private fun repairLegacyChannel(track: MusicTrack): MusicTrack {
        if (!track.id.sourceId.value.equals(CHANNEL_TENCENT, ignoreCase = true)) return track
        if (track.id.sourceId.builtIn != null) return track
        val fixed = parseChannelLenient(meloXSourceValueOf(CHANNEL_TENCENT)) ?: return track
        return track.copy(id = MusicResourceId(fixed, track.id.value))
    }

    // —— JSON 编解码 ——

    fun looksLikeGzip(content: ByteArray): Boolean =
        content.size >= 2 && content[0] == 0x1F.toByte() && content[1] == 0x8B.toByte()

    fun looksLikeLyraJson(content: ByteArray): Boolean {
        var start = 0
        if (content.size >= 3 && content[0] == 0xEF.toByte() && content[1] == 0xBB.toByte() && content[2] == 0xBF.toByte()) start = 3
        while (start < content.size) {
            val byte = content[start].toInt()
            if (byte == ' '.code || byte == '\n'.code || byte == '\r'.code || byte == '\t'.code) {
                start++
            } else {
                return byte == '{'.code
            }
        }
        return false
    }

    fun encodeTombstones(tombstones: Map<String, Long>): JSONArray {
        val array = JSONArray()
        tombstones.forEach { (key, at) -> array.put(JSONObject().put("key", key).put("deletedAt", at)) }
        return array
    }

    fun decodeTombstones(array: JSONArray?): Map<String, Long> {
        array ?: return emptyMap()
        val result = LinkedHashMap<String, Long>()
        for (index in 0 until array.length()) {
            val value = array.optJSONObject(index) ?: continue
            val key = value.optString("key").takeIf(String::isNotBlank) ?: continue
            val at = value.optLong("deletedAt", 0L)
            result[key] = maxOf(result[key] ?: 0L, at)
        }
        return result
    }
}
