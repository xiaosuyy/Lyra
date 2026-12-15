package com.lladlam.melox.core.sync.webdav

import android.content.Context
import com.lladlam.melox.core.music.model.MeloXTrackJson
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.optJsonString
import com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore
import com.lladlam.melox.core.music.provider.MeloXUnifiedFavorites
import com.lladlam.melox.core.music.provider.TrackAggregation
import com.lladlam.melox.core.provider.local.LocalMusicRepository
import com.lladlam.melox.playback.MeloXPlaybackStatsStore
import com.lladlam.melox.playback.MeloXRecentPlayStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * 同步快照负载 —— **格式与 Lyra 官方 `SyncData` 完全对齐**（JSON 编码，字段名
 * = kotlinx.serialization 属性名，encodeDefaults=true / explicitNulls=false），
 * 同一个 WebDAV 账号下 MeloX 与 Lyra 可以互相同步。
 *
 * 互通范围（MeloX 有对应功能的全部段落）：
 *  - 我喜欢 = playlists 里 id=-1001 的系统歌单（Lyra SystemLocalPlaylists），
 *    歌单内删歌墓碑走 playlistSongDeletions（playlistId=-1001）；
 *  - 听歌历史 recentPlays（含续播位置）+ 删除墓碑 recentPlayDeletions；
 *  - 关注艺人 = favoritePlaylists 中 source=neteaseArtist/tencentArtist 的条目
 *    （isDeleted 即取消关注）；
 *  - 播放统计 playbackStats/playbackStatBuckets/playbackStatsClearedAt；
 *  - 账号资料 profileDisplayName/profileAvatarBase64/profileUpdatedAt。
 *
 * MeloX 的本地自建歌单**不上云**：Lyra 侧本地歌曲（LocalSongSupport.isLocalSong）
 * 本来就被过滤成空歌单，同步壳只会制造空歌单噪音。Lyra 的在线歌单收藏 /
 * B站跳过规则 / 使用统计等段 MeloX 没有对应功能，输出空列表、读取时忽略
 * （Lyra 的本地数据不会因此丢失：它在合并时以自己设备侧为准做并集）。
 *
 * 歌曲身份与 Lyra `SongIdentity` 一致（见 [WebDavLyraCodec]）；MeloX 播放所需
 * 的完整曲目通过 SyncSong.channelId/audioId 重建（本地歌曲除外）。
 */
internal object WebDavSyncPayload {
    private const val MaxRecentPlays = 500
    private const val MaxTombstones = 2_000

    // —— Lyra SyncData 轻量模型（只建 MeloX 用到的结构） ——

    internal data class LyraSong(val json: JSONObject) {
        val stableKey: String = run {
            // 渠道必须与 Lyra normalizedChannelId 一致（youtubeMusic -> youtube_music），
            // 否则身份 key 与官方快照对不上，合并会造出重复歌曲。
            val channel = WebDavLyraCodec.normalizeChannel(
                json.optJsonString("channelId"),
                json.optJsonString("album"),
            ) ?: "netease"
            val audio = json.optJsonString("audioId")
                ?: json.optLong("id").takeIf { it != 0L }?.toString()
                ?: "0"
            "${WebDavLyraCodec.songIdOf(channel, audio)}|$channel|"
        }
        val addedAt: Long get() = json.optLong("addedAt", 0L)
        fun toTrack(): MusicTrack? = WebDavLyraCodec.decodeSong(json)
    }

    internal data class LyraPlaylist(
        val id: Long,
        val name: String,
        val songs: List<LyraSong>,
        val createdAt: Long,
        val modifiedAt: Long,
        val isDeleted: Boolean,
        val songOrderVersion: Int = WebDavLyraCodec.DISPLAY_ORDER_SONG_ORDER_VERSION,
    )

    internal data class LyraFavoritePlaylist(
        val id: Long,
        val name: String,
        val source: String,
        val coverUrl: String?,
        val isDeleted: Boolean,
        val addedTime: Long,
        val modifiedAt: Long,
        val sortOrder: Long,
    )

    internal data class LyraRecentPlay(
        val song: LyraSong,
        val playedAt: Long,
        val deviceId: String,
        val resumePositionMs: Long,
    ) {
        val stableKey: String get() = song.stableKey
    }

    internal data class LyraTombstone(
        val songId: Long,
        val album: String,
        val deletedAt: Long,
        val deviceId: String,
    ) {
        val stableKey: String get() = "$songId|$album|"
    }

    internal data class LyraTrackStat(
        val identityKey: String,
        val name: String,
        val artist: String,
        val album: String,
        val playCount: Int,
        val lastPlayedAt: Long,
        val coverUrl: String?,
        val durationMs: Long,
    )

    internal data class LyraStatBucket(
        val dayStartAt: Long,
        val identityKey: String,
        val name: String,
        val artist: String,
        val album: String,
        val playCount: Int,
        val coverUrl: String?,
        val durationMs: Long,
    )

    internal data class LyraSyncData(
        val version: String = WebDavLyraCodec.SYNC_DATA_VERSION,
        val deviceId: String,
        val deviceName: String,
        val lastModified: Long,
        val playlists: List<LyraPlaylist>,
        val favoritePlaylists: List<LyraFavoritePlaylist>,
        val recentPlays: List<LyraRecentPlay>,
        val recentPlayDeletions: Map<String, LyraTombstone>,
        val playbackStats: List<LyraTrackStat>,
        val playbackStatsClearedAt: Long,
        val playbackStatBuckets: List<LyraStatBucket>,
        val playlistSongDeletions: Map<String, LyraTombstone>,
        val profileDisplayName: String,
        val profileAvatarBase64: String,
        val profileUpdatedAt: Long,
    )

    internal data class MergeResult(
        val merged: LyraSyncData,
        val addedFavorites: Int,
        val addedHistory: Int,
        val addedArtists: Int,
    )

    // —— 本地数据 -> LyraSyncData ——

    fun localSnapshot(
        context: Context,
        webdavUsername: String?,
        deviceId: String,
        deviceName: String,
    ): LyraSyncData {
        val profile = webdavUsername?.takeIf(String::isNotBlank)
            ?.let { username ->
                WebDavAccountProfileStore.profile(context, username)
                    .takeIf { it.updatedAt > 0L || it.displayName.isNotBlank() }
                    ?.let { value ->
                        Triple(
                            value.displayName,
                            WebDavAccountProfileStore.encodeAvatarBase64(context, username).orEmpty(),
                            value.updatedAt,
                        )
                    }
            }
        val favorites = MeloXUnifiedFavorites.tracks(context)
        val favoriteAddedAt = MeloXUnifiedFavorites.addedAt(context)
        val favoriteSongs = favorites.mapNotNull { track ->
            WebDavLyraCodec.identityOf(track) ?: return@mapNotNull null
            val addedAt = favoriteAddedAt[TrackAggregation.keyOf(track).toString()]
                ?: favoriteAddedAt[WebDavLyraCodec.stableKeyOf(track).orEmpty()]
                ?: 0L
            WebDavLyraCodec.encodeSong(track, addedAt).let(::LyraSong)
        }
        val favoritesModifiedAt = favoriteSongs.maxOfOrNull { it.addedAt } ?: 0L
        val favoritesPlaylist = LyraPlaylist(
            id = WebDavLyraCodec.FAVORITES_PLAYLIST_ID,
            name = WebDavLyraCodec.FAVORITES_PLAYLIST_NAME,
            songs = favoriteSongs,
            createdAt = WebDavLyraCodec.FAVORITES_PLAYLIST_ID,
            modifiedAt = favoritesModifiedAt,
            isDeleted = false,
        )

        val recentPlays = MeloXRecentPlayStore.entries(context).mapNotNull { entry ->
            WebDavLyraCodec.entryLyraKey(entry) ?: return@mapNotNull null
            val songJson = runCatching { JSONObject(entry.standardJson.orEmpty()) }.getOrNull()
            val song = if (songJson != null && songJson.optJsonString("name") != null) {
                LyraSong(songJson)
            } else {
                entry.toMusicTrack()?.let { LyraSong(WebDavLyraCodec.encodeSong(it, 0L)) } ?: return@mapNotNull null
            }
            LyraRecentPlay(song, entry.playedAtMs, deviceId, entry.resumePositionMs)
        }
        val recentPlayDeletions = MeloXRecentPlayStore.tombstones(context).mapNotNull { (key, at) ->
            parseTombstoneKey(key, at, deviceId)
        }.associateBy { it.stableKey }

        val favoriteLyraTombstones = MeloXUnifiedFavorites.lyraTombstones(context).mapNotNull { (key, at) ->
            parseTombstoneKey(key, at, deviceId)
        }.associateBy { it.stableKey }

        val artists = MeloXFollowedArtistsStore.entries(context).map { artist ->
            LyraFavoritePlaylist(
                // 平台艺人保留原始 id（与 Lyra 条目对齐，避免云端重复）；
                // 手动艺人用稳定 hash。source 与 applyLocal 落库的 sourceValue 对称。
                id = artist.resourceId.toLongOrNull()
                    ?: WebDavLyraCodec.stableHash("artist|${artist.sourceValue}|${artist.name}"),
                name = artist.name,
                source = artist.sourceValue,
                coverUrl = artist.artworkUrl?.takeIf(String::isNotBlank),
                isDeleted = false,
                addedTime = artist.addedAtMs,
                modifiedAt = artist.addedAtMs,
                sortOrder = artist.addedAtMs,
            )
        }
        val artistTombstones = MeloXFollowedArtistsStore.tombstones(context).map { (key, at) ->
            // MeloX 艺人墓碑 key 是 "source:idOrName"（Entry.key 语义），还原为
            // Lyra 的 artist 收藏条目（isDeleted=true）。平台艺人带数字 id 原样
            // 回传；手动艺人的 hash 与条目上传口径一致。
            val idOrName = key.substringAfter(':', missingDelimiterValue = "").takeIf(String::isNotBlank)
                ?: return@map null
            val source = key.substringBefore(':', missingDelimiterValue = "")
            LyraFavoritePlaylist(
                id = idOrName.toLongOrNull()
                    ?: WebDavLyraCodec.stableHash("artist|$source|$idOrName"),
                name = idOrName,
                source = source,
                coverUrl = null,
                isDeleted = true,
                addedTime = 0L,
                modifiedAt = at,
                sortOrder = 0L,
            )
        }.filterNotNull()

        val stats = MeloXPlaybackStatsStore.trackStats(context).filter { stat ->
            !stat.identityKey.startsWith("local|")
        }.map { stat ->
            LyraTrackStat(
                identityKey = stat.identityKey,
                name = stat.name,
                artist = stat.artist,
                album = stat.album,
                playCount = stat.playCount,
                lastPlayedAt = stat.lastPlayedAt,
                coverUrl = stat.coverUrl.takeIf(String::isNotBlank),
                durationMs = stat.durationMs,
            )
        }
        val buckets = MeloXPlaybackStatsStore.dayBuckets(context).filter { bucket ->
            !bucket.identityKey.startsWith("local|")
        }.map { bucket ->
            LyraStatBucket(
                dayStartAt = bucket.dayStartAt,
                identityKey = bucket.identityKey,
                name = bucket.name,
                artist = bucket.artist,
                album = bucket.album,
                playCount = bucket.playCount,
                coverUrl = bucket.coverUrl.takeIf(String::isNotBlank),
                durationMs = bucket.durationMs,
            )
        }

        // 上次同步落地的云端歌单原样透传：merge 的 local 侧没有它们的话，
        // 回写会把云端自建歌单清掉。
        val cloudPlaylists = WebDavCloudPlaylistsStore.entries(context).map { item ->
            LyraPlaylist(
                id = item.id,
                name = item.name,
                songs = item.songs.let { array ->
                    buildList {
                        for (index in 0 until array.length()) {
                            array.optJSONObject(index)?.let { add(LyraSong(it)) }
                        }
                    }
                },
                createdAt = item.createdAt,
                modifiedAt = item.modifiedAt,
                isDeleted = item.isDeleted,
                songOrderVersion = item.songOrderVersion,
            )
        }

        return LyraSyncData(
            deviceId = deviceId,
            deviceName = deviceName,
            lastModified = System.currentTimeMillis(),
            playlists = listOf(favoritesPlaylist) + cloudPlaylists,
            favoritePlaylists = artists + artistTombstones,
            recentPlays = recentPlays,
            recentPlayDeletions = recentPlayDeletions,
            playbackStats = stats,
            playbackStatsClearedAt = MeloXPlaybackStatsStore.clearedAt(context),
            playbackStatBuckets = buckets,
            playlistSongDeletions = favoriteLyraTombstones,
            profileDisplayName = profile?.first.orEmpty(),
            profileAvatarBase64 = profile?.second.orEmpty(),
            profileUpdatedAt = profile?.third ?: 0L,
        )
    }

    /** MeloX 旧墓碑 key（lyra stableKey）→ LyraTombstone；不认识的 key 忽略。 */
    private fun parseTombstoneKey(key: String, deletedAt: Long, deviceId: String): LyraTombstone? {
        val parts = key.split('|')
        if (parts.size < 2) return null
        val songId = parts[0].toLongOrNull() ?: return null
        // album 位是 Lyra identity 的渠道 hint（"netease"/"youtube_music"/…），
        // 与歌曲 stableKey 的 channel 位共用同一套规范化，否则墓碑匹配不上歌。
        val album = WebDavLyraCodec.normalizeChannel(parts[1]) ?: "netease"
        return LyraTombstone(songId, album, deletedAt, deviceId)
    }

    // —— JSON 编解码 ——

    fun encode(data: LyraSyncData): ByteArray {
        val root = JSONObject()
            .put("version", data.version)
            .put("deviceId", data.deviceId)
            .put("deviceName", data.deviceName)
            .put("lastModified", data.lastModified)
            .put(
                "playlists",
                JSONArray().apply {
                    data.playlists.forEach { playlist ->
                        put(
                            JSONObject()
                                .put("id", playlist.id)
                                .put("name", playlist.name)
                                .put("songs", JSONArray().apply { playlist.songs.forEach { put(it.json) } })
                                .put("createdAt", playlist.createdAt)
                                .put("modifiedAt", playlist.modifiedAt)
                                .put("isDeleted", playlist.isDeleted)
                                .put("songOrderVersion", playlist.songOrderVersion),
                        )
                    }
                },
            )
            .put(
                "favoritePlaylists",
                JSONArray().apply {
                    data.favoritePlaylists.forEach { item ->
                        put(
                            JSONObject()
                                .put("id", item.id)
                                .put("name", item.name)
                                .put("coverUrl", item.coverUrl ?: JSONObject.NULL)
                                .put("trackCount", 0)
                                .put("source", item.source)
                                .put("songs", JSONArray())
                                .put("addedTime", item.addedTime)
                                .put("modifiedAt", item.modifiedAt)
                                .put("isDeleted", item.isDeleted)
                                .put("sortOrder", item.sortOrder)
                                .put("browseId", JSONObject.NULL)
                                .put("playlistId", JSONObject.NULL)
                                .put("subtitle", JSONObject.NULL)
                                .put("albumCount", 0),
                        )
                    }
                },
            )
            .put(
                "recentPlays",
                JSONArray().apply {
                    data.recentPlays.forEach { play ->
                        put(
                            JSONObject()
                                .put("songId", WebDavLyraCodec.songIdOf(songChannel(play.song.json), songAudio(play.song.json)))
                                .put("song", play.song.json)
                                .put("playedAt", play.playedAt)
                                .put("deviceId", play.deviceId)
                                .put("resumePositionMs", play.resumePositionMs),
                        )
                    }
                },
            )
            .put("syncLog", JSONArray())
            .put("recentPlayDeletions", JSONArray().apply {
                data.recentPlayDeletions.values.forEach { tomb ->
                    put(
                        JSONObject()
                            .put("songId", tomb.songId)
                            .put("album", tomb.album)
                            .put("mediaUri", JSONObject.NULL)
                            .put("deletedAt", tomb.deletedAt)
                            .put("deviceId", tomb.deviceId),
                    )
                }
            })
            .put("playbackStats", JSONArray().apply {
                data.playbackStats.forEach { stat ->
                    put(
                        JSONObject()
                            .put("identityKey", stat.identityKey)
                            .put("name", stat.name)
                            .put("artist", stat.artist)
                            .put("album", stat.album)
                            .put("totalListenMs", 0)
                            .put("playCount", stat.playCount)
                            .put("lastPlayedAt", stat.lastPlayedAt)
                            .put("firstPlayedAt", 0)
                            .put("coverUrl", stat.coverUrl ?: JSONObject.NULL)
                            .put("durationMs", stat.durationMs)
                            .put("mediaUri", JSONObject.NULL)
                            .put("id", 0)
                            .put("albumId", 0)
                            .put("counterBaseListenMs", 0)
                            .put("counterBasePlayCount", 0)
                            .put("counterShards", JSONArray()),
                    )
                }
            })
            .put("playbackStatsClearedAt", data.playbackStatsClearedAt)
            .put("playbackStatBuckets", JSONArray().apply {
                data.playbackStatBuckets.forEach { bucket ->
                    put(
                        JSONObject()
                            .put("dayStartAt", bucket.dayStartAt)
                            .put("identityKey", bucket.identityKey)
                            .put("name", bucket.name)
                            .put("artist", bucket.artist)
                            .put("album", bucket.album)
                            .put("totalListenMs", 0)
                            .put("playCount", bucket.playCount)
                            .put("lastPlayedAt", 0)
                            .put("firstPlayedAt", 0)
                            .put("coverUrl", bucket.coverUrl ?: JSONObject.NULL)
                            .put("durationMs", bucket.durationMs)
                            .put("mediaUri", JSONObject.NULL)
                            .put("id", 0)
                            .put("albumId", 0)
                            .put("counterBaseListenMs", 0)
                            .put("counterBasePlayCount", 0)
                            .put("counterShards", JSONArray()),
                    )
                }
            })
            .put("playlistSongDeletions", JSONArray().apply {
                data.playlistSongDeletions.values.forEach { tomb ->
                    put(
                        JSONObject()
                            .put("playlistId", WebDavLyraCodec.FAVORITES_PLAYLIST_ID)
                            .put("songId", tomb.songId)
                            .put("album", tomb.album)
                            .put("mediaUri", JSONObject.NULL)
                            .put("deletedAt", tomb.deletedAt)
                            .put("deviceId", tomb.deviceId)
                            .put("removedMembershipTokens", JSONArray()),
                    )
                }
            })
            .put("playlistUsageStats", JSONArray())
            .put("localPlaylistPlaybackStats", JSONArray())
            .put("localPlaylistPlaybackBuckets", JSONArray())
            .put("biliVideoSkipRules", JSONArray())
            .put("profileDisplayName", data.profileDisplayName)
            .put("profileAvatarBase64", data.profileAvatarBase64)
            .put("profileUpdatedAt", data.profileUpdatedAt)
        return root.toString(2).toByteArray(Charsets.UTF_8)
    }

    private fun songChannel(songJson: JSONObject): String =
        WebDavLyraCodec.normalizeChannel(
            songJson.optJsonString("channelId"),
            songJson.optJsonString("album"),
        ) ?: "netease"

    private fun songAudio(songJson: JSONObject): String =
        songJson.optJsonString("audioId")
            ?: songJson.optLong("id").takeIf { it != 0L }?.toString()
            ?: "0"

    /**
     * 解析远端快照，三种在野格式都支持（与 Lyra `SyncDataSerializer` 的
     * read-both 口径一致）：
     *  - GZIP(ProtoBuf)（Lyra 省流模式写出的字节）→ 解压后按 proto 模型解码；
     *  - Lyra SyncData JSON（非省流模式 / 旧 WebDAV）；
     *  - MeloX 旧私有格式（顶层 "app":"lyra"）→ 返回 null，调用方按空远端
     *    处理，用本机数据覆盖（格式切换的一次性迁移）。
     *
     * 解析失败**必须抛异常**而不是返回 null：静默失败会让调用方把本机数据
     * 覆盖到远端还报"同步成功"，既骗了用户又毁了远端备份。
     */
    fun decode(content: ByteArray): LyraSyncData? {
        if (WebDavLyraCodec.looksLikeGzip(content)) {
            return runCatching {
                val proto = WebDavLyraProto.decodeGzip(content)
                android.util.Log.i(
                    "LyraSyncDebug",
                    "proto decoded: " + proto.playlists.joinToString { "${it.id}:${it.songs.size}首" },
                )
                val internal = WebDavLyraProto.toInternalSyncData(proto)
                android.util.Log.i(
                    "LyraSyncDebug",
                    "internal: " + internal.playlists.joinToString { "${it.id}:${it.songs.size}首" } +
                        " artists=" + internal.favoritePlaylists.size,
                )
                internal
            }.getOrElse { error ->
                // kotlinx 的 proto 异常 message 只有一行通用包装，定位字段级
                // 问题必须靠堆栈 + 原始字节前缀（对照 wire format 逐字段排查）。
                android.util.Log.e("LyraSyncDecode", "GZIP snapshot decode failed", error)
                val protoBytes = runCatching { WebDavLyraProto.gunzipForDiagnostics(content) }.getOrElse { ByteArray(0) }
                val hexPrefix = protoBytes.take(96).joinToString("") { "%02x".format(it) }
                throw IOException(
                    "Lyra 省流快照解析失败：${error.message ?: error.javaClass.simpleName}（proto 字节前缀 $hexPrefix）",
                    error,
                )
            }
        }
        if (!WebDavLyraCodec.looksLikeLyraJson(content)) {
            // 空文件 / HTML 登录页 / 任意非 JSON 内容：无法确认是旧格式，
            // 绝不能按空远端覆盖，必须中止同步让用户处理。
            throw IOException("远端备份内容无法识别（不是 Lyra 同步数据），已中止同步以免覆盖远端")
        }
        val root = runCatching { JSONObject(String(content, Charsets.UTF_8)) }.getOrNull()
            ?: throw IOException("远端备份不是有效的 JSON 文本")
        // 只有能正向确认的 MeloX 旧私有格式（顶层 "app":"lyra"）才走迁移；
        // 任意带 app 字段的未知 JSON 不算。
        if (root.optString("app").equals("lyra", ignoreCase = true)) return null
        if (!root.has("playlists")) {
            throw IOException("远端备份缺少 playlists 段，格式无法识别，已中止同步以免覆盖远端")
        }
        return runCatching { decodeLyra(root) }.getOrElse {
            throw IOException("Lyra JSON 解析失败：${it.message ?: it.javaClass.simpleName}")
        }
    }

    private fun decodeLyra(root: JSONObject): LyraSyncData {
        // 已知段落类型不符时中止同步：静默跳过会让该段远端独有数据
        // 在回写时被清掉，还报"同步成功"。
        fun requireArray(owner: JSONObject, name: String): JSONArray? {
            if (!owner.has(name) || owner.isNull(name)) return null
            return owner.optJSONArray(name)
                ?: throw IOException("远端备份的 $name 段格式不正确，已中止同步以免覆盖远端")
        }
        fun requireObject(array: JSONArray, index: Int, name: String): JSONObject =
            array.optJSONObject(index)
                ?: throw IOException("远端备份的 $name 段含有格式不正确的条目，已中止同步以免覆盖远端")
        val playlists = mutableListOf<LyraPlaylist>()
        requireArray(root, "playlists")?.let { array ->
            for (index in 0 until array.length()) {
                val value = requireObject(array, index, "playlists")
                val songs = mutableListOf<LyraSong>()
                requireArray(value, "songs")?.let { songArray ->
                    for (i in 0 until songArray.length()) {
                        songs += LyraSong(requireObject(songArray, i, "songs"))
                    }
                }
                playlists += LyraPlaylist(
                    id = value.optLong("id", 0L),
                    name = value.optJsonString("name").orEmpty(),
                    songs = songs,
                    createdAt = value.optLong("createdAt", 0L),
                    modifiedAt = value.optLong("modifiedAt", 0L),
                    isDeleted = value.optBoolean("isDeleted", false),
                    songOrderVersion = value.optInt("songOrderVersion", 0),
                )
            }
        }
        val favoritePlaylists = mutableListOf<LyraFavoritePlaylist>()
        requireArray(root, "favoritePlaylists")?.let { array ->
            for (index in 0 until array.length()) {
                val value = requireObject(array, index, "favoritePlaylists")
                favoritePlaylists += LyraFavoritePlaylist(
                    id = value.optLong("id", 0L),
                    name = value.optJsonString("name").orEmpty(),
                    source = value.optJsonString("source").orEmpty(),
                    coverUrl = value.optJsonString("coverUrl"),
                    isDeleted = value.optBoolean("isDeleted", false),
                    addedTime = value.optLong("addedTime", 0L),
                    modifiedAt = value.optLong("modifiedAt", 0L),
                    sortOrder = value.optLong("sortOrder", 0L),
                )
            }
        }
        val recentPlays = mutableListOf<LyraRecentPlay>()
        requireArray(root, "recentPlays")?.let { array ->
            for (index in 0 until array.length()) {
                val value = requireObject(array, index, "recentPlays")
                val song = value.optJSONObject("song")
                    ?: throw IOException("远端备份的 recentPlays 段含有缺少 song 的条目，已中止同步以免覆盖远端")
                recentPlays += LyraRecentPlay(
                    song = LyraSong(song),
                    playedAt = value.optLong("playedAt", 0L),
                    deviceId = value.optJsonString("deviceId").orEmpty(),
                    resumePositionMs = value.optLong("resumePositionMs", 0L),
                )
            }
        }
        fun decodeTombstones(name: String): Map<String, LyraTombstone> {
            val array = requireArray(root, name) ?: return emptyMap()
            val result = LinkedHashMap<String, LyraTombstone>()
            for (index in 0 until array.length()) {
                val value = requireObject(array, index, name)
                val songId = value.optLong("songId", 0L)
                // album 位 = Lyra identity 渠道 hint，与歌曲 stableKey 的 channel
                // 用同一套规范化（"youtubeMusic" -> "youtube_music" 等）。
                val album = WebDavLyraCodec.normalizeChannel(value.optJsonString("album")) ?: "netease"
                if (songId == 0L) continue
                val deletedAt = value.optLong("deletedAt", 0L)
                val deviceId = value.optJsonString("deviceId").orEmpty()
                // songId 已是身份哈希，key 直接用 "$songId|$album|"，
                // 与 LyraTombstone.stableKey 一致，不能二次哈希。
                result["$songId|$album|"] =
                    LyraTombstone(songId, album, deletedAt, deviceId)
            }
            return result
        }
        val playbackStats = mutableListOf<LyraTrackStat>()
        requireArray(root, "playbackStats")?.let { array ->
            for (index in 0 until array.length()) {
                val value = requireObject(array, index, "playbackStats")
                val key = value.optJsonString("identityKey") ?: continue
                playbackStats += LyraTrackStat(
                    identityKey = key,
                    name = value.optJsonString("name").orEmpty(),
                    artist = value.optJsonString("artist").orEmpty(),
                    album = value.optJsonString("album").orEmpty(),
                    playCount = value.optInt("playCount", 0),
                    lastPlayedAt = value.optLong("lastPlayedAt", 0L),
                    coverUrl = value.optJsonString("coverUrl"),
                    durationMs = value.optLong("durationMs", 0L),
                )
            }
        }
        val buckets = mutableListOf<LyraStatBucket>()
        requireArray(root, "playbackStatBuckets")?.let { array ->
            for (index in 0 until array.length()) {
                val value = requireObject(array, index, "playbackStatBuckets")
                val key = value.optJsonString("identityKey") ?: continue
                buckets += LyraStatBucket(
                    dayStartAt = value.optLong("dayStartAt", 0L),
                    identityKey = key,
                    name = value.optJsonString("name").orEmpty(),
                    artist = value.optJsonString("artist").orEmpty(),
                    album = value.optJsonString("album").orEmpty(),
                    playCount = value.optInt("playCount", 0),
                    coverUrl = value.optJsonString("coverUrl"),
                    durationMs = value.optLong("durationMs", 0L),
                )
            }
        }
        return LyraSyncData(
            version = root.optJsonString("version") ?: WebDavLyraCodec.SYNC_DATA_VERSION,
            deviceId = root.optJsonString("deviceId").orEmpty(),
            deviceName = root.optJsonString("deviceName").orEmpty(),
            lastModified = root.optLong("lastModified", 0L),
            playlists = playlists,
            favoritePlaylists = favoritePlaylists,
            recentPlays = recentPlays,
            recentPlayDeletions = decodeTombstones("recentPlayDeletions"),
            playbackStats = playbackStats,
            playbackStatsClearedAt = root.optLong("playbackStatsClearedAt", 0L),
            playbackStatBuckets = buckets,
            playlistSongDeletions = decodeTombstones("playlistSongDeletions"),
            profileDisplayName = root.optJsonString("profileDisplayName").orEmpty(),
            profileAvatarBase64 = root.optJsonString("profileAvatarBase64")
                ?.takeIf { it.length <= WebDavAccountProfileStore.MaxAvatarBase64Chars }
                .orEmpty(),
            profileUpdatedAt = root.optLong("profileUpdatedAt", 0L),
        )
    }


    /** favoritePlaylists 里的"艺人"条目：Lyra 各源 *Artist + MeloX 手动添加。 */
    private fun LyraFavoritePlaylist.isArtistEntry(): Boolean =
        source.endsWith("Artist", ignoreCase = true) || source.equals("manual", ignoreCase = true)

    // —— 合并（在 Lyra 结构上；语义对齐 Lyra 的 policy） ——

    fun merge(local: LyraSyncData, remote: LyraSyncData): MergeResult {
        val clearedAt = maxOf(local.playbackStatsClearedAt, remote.playbackStatsClearedAt)

        // —— 我喜欢（歌单 -1001）：songs 按 stableKey 并集、addedAt 取大；墓碑复活/prune ——
        val favTombstones = mergeTombstones(local.playlistSongDeletions, remote.playlistSongDeletions)
        val localFav = local.playlists.firstOrNull { it.id == WebDavLyraCodec.FAVORITES_PLAYLIST_ID }
        val remoteFav = remote.playlists.firstOrNull { it.id == WebDavLyraCodec.FAVORITES_PLAYLIST_ID }
        val mergedFavSongs = LinkedHashMap<String, LyraSong>()
        (localFav?.songs.orEmpty() + remoteFav?.songs.orEmpty()).forEach { song ->
            val existing = mergedFavSongs[song.stableKey]
            if (existing == null || song.addedAt > existing.addedAt) mergedFavSongs[song.stableKey] = song
        }
        favTombstones.entries.removeAll { (_, tomb) ->
            (mergedFavSongs[tomb.stableKey]?.addedAt ?: 0L) > tomb.deletedAt
        }
        val mergedFavList = mergedFavSongs.values
            .filter { song -> favTombstones[song.stableKey] == null }
            .sortedByDescending { it.addedAt }
        val presentFavKeys = mergedFavList.mapTo(HashSet()) { it.stableKey }
        favTombstones.keys.retainAll { it in favTombstones && it !in presentFavKeys }
        val favoritesModifiedAt = mergedFavList.maxOfOrNull { it.addedAt } ?: 0L
        val addedFavorites = mergedFavList.count { song ->
            localFav?.songs.orEmpty().none { it.stableKey == song.stableKey }
        }

        // —— 听歌历史：stableKey 并集取 playedAt 新者 + 墓碑复活/prune + 500 ——
        val historyTombstones = mergeTombstones(local.recentPlayDeletions, remote.recentPlayDeletions)
        val historyById = LinkedHashMap<String, LyraRecentPlay>()
        (local.recentPlays + remote.recentPlays).forEach { play ->
            val existing = historyById[play.stableKey]
            if (existing == null || play.playedAt > existing.playedAt) historyById[play.stableKey] = play
        }
        historyTombstones.entries.removeAll { (_, tomb) ->
            (historyById[tomb.stableKey]?.playedAt ?: 0L) > tomb.deletedAt
        }
        val mergedHistory = historyById.values
            .filter { play -> historyTombstones[play.stableKey] == null }
            .sortedByDescending { it.playedAt }
            .take(MaxRecentPlays)
        val presentHistoryKeys = mergedHistory.mapTo(HashSet()) { it.stableKey }
        historyTombstones.keys.retainAll { it !in presentHistoryKeys }
        val addedHistory = mergedHistory.count { play ->
            local.recentPlays.none { it.stableKey == play.stableKey }
        }

        // —— 关注艺人（favoritePlaylists）：id+source 并集，modifiedAt 新者胜 ——
        // 全量透传：*Artist 是艺人、"manual" 是本机手动添加的艺人、平台名（netease/
        // youtube_music/…）是 Lyra 收藏的在线歌单——后者也绝不能丢（回写清掉会毁
        // Lyra 端数据）。统计与落库只认艺人条目。
        val favoritePlaylists = LinkedHashMap<Pair<Long, String>, LyraFavoritePlaylist>()
        (local.favoritePlaylists + remote.favoritePlaylists).forEach { item ->
            val key = item.id to item.source
            val existing = favoritePlaylists[key]
            favoritePlaylists[key] = if (existing == null || item.modifiedAt >= existing.modifiedAt) item else existing
        }
        val mergedArtists = favoritePlaylists.values.filter { it.isArtistEntry() }
        val addedArtists = mergedArtists.count { item ->
            !item.isDeleted && local.favoritePlaylists.none {
                it.id == item.id && it.source == item.source && !it.isDeleted
            }
        }

        // —— 播放统计：clearedAt 取大，早于它的丢弃，按 identityKey 取各项最大 ——
        val statsByKey = LinkedHashMap<String, LyraTrackStat>()
        (local.playbackStats + remote.playbackStats).forEach { stat ->
            if (stat.lastPlayedAt <= clearedAt && stat.lastPlayedAt > 0L) return@forEach
            val existing = statsByKey[stat.identityKey]
            statsByKey[stat.identityKey] = if (existing == null) {
                stat
            } else {
                stat.copy(
                    playCount = maxOf(stat.playCount, existing.playCount),
                    lastPlayedAt = maxOf(stat.lastPlayedAt, existing.lastPlayedAt),
                    name = stat.name.ifBlank { existing.name },
                    artist = stat.artist.ifBlank { existing.artist },
                    album = stat.album.ifBlank { existing.album },
                    coverUrl = stat.coverUrl ?: existing.coverUrl,
                    durationMs = stat.durationMs.takeIf { it > 0L } ?: existing.durationMs,
                )
            }
        }
        val bucketsByKey = LinkedHashMap<Pair<Long, String>, LyraStatBucket>()
        (local.playbackStatBuckets + remote.playbackStatBuckets).forEach { bucket ->
            if (bucket.dayStartAt <= clearedAt && bucket.dayStartAt > 0L) return@forEach
            val key = bucket.dayStartAt to bucket.identityKey
            val existing = bucketsByKey[key]
            bucketsByKey[key] = if (existing == null) {
                bucket
            } else {
                bucket.copy(
                    playCount = maxOf(bucket.playCount, existing.playCount),
                    name = bucket.name.ifBlank { existing.name },
                    artist = bucket.artist.ifBlank { existing.artist },
                    album = bucket.album.ifBlank { existing.album },
                    coverUrl = bucket.coverUrl ?: existing.coverUrl,
                    durationMs = bucket.durationMs.takeIf { it > 0L } ?: existing.durationMs,
                )
            }
        }

        // —— 普通云端歌单（Lyra 自建歌单）：按 id 并集透传，remote 权威 ——
        // MeloX 不编辑这些歌单（只读镜像），remote 先放、平局不替换，避免本地
        // 透传的旧/损坏状态盖过远端（曾因 modifiedAt 平局时 local 胜把云端歌单
        // 的歌曲清空）。回写清掉会毁掉 Lyra 端的真实歌单。
        val cloudPlaylists = LinkedHashMap<Long, LyraPlaylist>()
        android.util.Log.i(
            "LyraSyncDebug",
            "merge input local playlists: " + local.playlists.joinToString { "${it.id}:${it.songs.size}首@${it.modifiedAt}" },
        )
        android.util.Log.i(
            "LyraSyncDebug",
            "merge input remote playlists: " + remote.playlists.joinToString { "${it.id}:${it.songs.size}首@${it.modifiedAt}" },
        )
        (remote.playlists + local.playlists).forEach { playlist ->
            if (playlist.id == WebDavLyraCodec.FAVORITES_PLAYLIST_ID) return@forEach
            val existing = cloudPlaylists[playlist.id]
            cloudPlaylists[playlist.id] =
                if (existing == null || playlist.modifiedAt > existing.modifiedAt) playlist else existing
        }
        android.util.Log.i(
            "LyraSyncDebug",
            "merged cloud playlists: " + cloudPlaylists.values.joinToString { "${it.id}:${it.songs.size}首@${it.modifiedAt}" },
        )

        // —— 资料与设备信息 ——
        val mergedProfileUpdatedAt = maxOf(local.profileUpdatedAt, remote.profileUpdatedAt)
        val mergedProfileName =
            if (remote.profileUpdatedAt > local.profileUpdatedAt) remote.profileDisplayName else local.profileDisplayName
        val mergedProfileAvatar =
            if (remote.profileUpdatedAt > local.profileUpdatedAt) remote.profileAvatarBase64 else local.profileAvatarBase64

        val merged = LyraSyncData(
            deviceId = local.deviceId,
            deviceName = local.deviceName,
            lastModified = System.currentTimeMillis(),
            playlists = listOf(
                LyraPlaylist(
                    id = WebDavLyraCodec.FAVORITES_PLAYLIST_ID,
                    name = WebDavLyraCodec.FAVORITES_PLAYLIST_NAME,
                    songs = mergedFavList,
                    createdAt = WebDavLyraCodec.FAVORITES_PLAYLIST_ID,
                    modifiedAt = favoritesModifiedAt,
                    isDeleted = false,
                ),
            ) + cloudPlaylists.values,
            favoritePlaylists = favoritePlaylists.values.toList(),
            recentPlays = mergedHistory,
            recentPlayDeletions = historyTombstones,
            playbackStats = statsByKey.values.toList(),
            playbackStatsClearedAt = clearedAt,
            playbackStatBuckets = bucketsByKey.values.toList(),
            playlistSongDeletions = favTombstones,
            profileDisplayName = mergedProfileName,
            profileAvatarBase64 = mergedProfileAvatar,
            profileUpdatedAt = mergedProfileUpdatedAt,
        )
        return MergeResult(
            merged = merged,
            addedFavorites = addedFavorites,
            addedHistory = addedHistory,
            addedArtists = addedArtists,
        )
    }

    private fun mergeTombstones(
        first: Map<String, LyraTombstone>,
        second: Map<String, LyraTombstone>,
    ): MutableMap<String, LyraTombstone> {
        val merged = LinkedHashMap<String, LyraTombstone>()
        (first.values + second.values).forEach { tomb ->
            val existing = merged[tomb.stableKey]
            merged[tomb.stableKey] = if (existing == null || tomb.deletedAt > existing.deletedAt) tomb else existing
        }
        return merged
    }

    // —— 合并结果落地 MeloX 本地 ——

    fun applyLocal(
        context: Context,
        merged: LyraSyncData,
        webdavUsername: String?,
    ) {
        // 我喜欢：歌单 -1001 的 songs -> 收藏曲库（addedAt / Lyra 墓碑同步还原）。
        val favSongs = merged.playlists
            .firstOrNull { it.id == WebDavLyraCodec.FAVORITES_PLAYLIST_ID }
            ?.songs.orEmpty()
        val tracks = favSongs.mapNotNull { it.toTrack() }
        val addedAt = LinkedHashMap<String, Long>()
        favSongs.forEach { song ->
            song.toTrack()?.let { track ->
                addedAt[TrackAggregation.keyOf(track).toString()] = song.addedAt
            }
        }
        MeloXUnifiedFavorites.restoreLyraAddedAt(context, addedAt)
        MeloXUnifiedFavorites.restoreLyraTombstones(
            context,
            merged.playlistSongDeletions.values.associate { it.stableKey to it.deletedAt },
        )
        MeloXUnifiedFavorites.replaceForSync(context, tracks, tombstonedKeys = emptySet(), addedAt = addedAt)

        // 听歌历史：全量清单语义（含删除墓碑还原）。
        val recentEntries = merged.recentPlays.mapNotNull { play ->
            val track = play.song.toTrack() ?: return@mapNotNull null
            val channel = songChannel(play.song.json)
            val audio = songAudio(play.song.json)
            val standard = track.let { MeloXTrackJson.encode(it) }
            MeloXRecentPlayStore.Entry(
                mediaId = audio,
                sourceValue = channel.takeIf(String::isNotBlank),
                resourceId = audio,
                title = track.title,
                artist = track.artists.joinToString("/") { it.name },
                album = track.album?.name.orEmpty(),
                artworkUrl = track.artworkUrl,
                durationMs = track.durationMs ?: 0L,
                standardJson = standard.toString(),
                playedAtMs = play.playedAt,
                resumePositionMs = play.resumePositionMs,
            )
        }
        if (recentEntries.isNotEmpty() || merged.recentPlayDeletions.isNotEmpty()) {
            MeloXRecentPlayStore.restoreTombstones(
                context,
                merged.recentPlayDeletions.values.associate { it.stableKey to it.deletedAt },
            )
            MeloXRecentPlayStore.restore(context, recentEntries)
        }

        // 关注艺人：*Artist / manual 条目 <-> 本地艺人存储。落库保留平台 id 与
        // 原始 source（与 localSnapshot 上传对称），否则同一艺人每次同步会生成
        // 不同 id 的重复条目。isDeleted=true 的条目是远端取消关注墓碑。
        if (merged.favoritePlaylists.isNotEmpty()) {
            val artistTombstones = merged.favoritePlaylists
                .filter { it.isDeleted && it.isArtistEntry() }
                .associate { item ->
                    if (item.source.endsWith("Artist", ignoreCase = true)) {
                        "${item.source}:${item.id}" to item.modifiedAt
                    } else {
                        "${item.source}:${item.name.trim().lowercase()}" to item.modifiedAt
                    }
                }
            if (artistTombstones.isNotEmpty()) {
                MeloXFollowedArtistsStore.restoreTombstones(context, artistTombstones)
            }
            // 旧版本曾把本机上传的 manual 条目（hash id）当云端新艺人写回存储，
            // 造成同一艺人两条并存；记墓碑让 mergeForSync 移除并随删除同步清云端。
            val echoTombstones = MeloXFollowedArtistsStore.entries(context)
                .filter { it.sourceValue.equals("manual", ignoreCase = true) && it.resourceId.isNotBlank() }
                .associate { it.key to System.currentTimeMillis() }
            if (echoTombstones.isNotEmpty()) {
                MeloXFollowedArtistsStore.restoreTombstones(context, echoTombstones)
            }
            // manual 条目是本机上传的回声或另一台 MeloX 的手动艺人：本机已有的
            // 跳过（防回声重复落库），没有的按 manual 语义收下。
            val storedAll = MeloXFollowedArtistsStore.entries(context)
            val storedManualKeys = storedAll
                .filter { it.sourceValue.equals("manual", ignoreCase = true) }
                .mapTo(HashSet()) { it.key }
            val synced = merged.favoritePlaylists
                .filter { !it.isDeleted && it.isArtistEntry() }
                .filter { item ->
                    !item.source.equals("manual", ignoreCase = true) ||
                        "manual:${item.name.trim().lowercase()}" !in storedManualKeys
                }
                .map { item ->
                    MeloXFollowedArtistsStore.Entry(
                        sourceValue = item.source,
                        resourceId = item.id.toString().takeUnless { item.source.equals("manual", ignoreCase = true) }.orEmpty(),
                        name = item.name,
                        artworkUrl = item.coverUrl,
                        addedAtMs = item.addedTime,
                    )
                }
            // 本机手动来源的存量艺人不在远端清单里，全量替换时必须带上；
            // 回声垃圾条目（manual + hash resourceId）已记墓碑，必须从清单剔除，
            // 否则 mergeForSync 会视其为合法存量而不移除。
            val stored = storedAll.filterNot { entry ->
                entry.sourceValue.endsWith("Artist", ignoreCase = true) ||
                    (
                        entry.sourceValue.equals("manual", ignoreCase = true) &&
                            entry.resourceId.isNotBlank()
                        )
            }
            val seen = HashSet<String>()
            val artistEntries = (stored + synced)
                .filter { entry -> seen.add(entry.key) }
            MeloXFollowedArtistsStore.mergeForSync(context, artistEntries)
        }

        // 云端歌单：非系统歌单落地镜像（本地歌单装不下在线歌），下次快照透传。
        // 注意 JSONArray 必须逐个 put(JSONObject)：传 List<String> 会把字符串化的
        // JSON 原样当元素塞入（双重编码），读回 optJSONObject 全部为 null。
        WebDavCloudPlaylistsStore.replaceForSync(
            context,
            merged.playlists.filter { it.id != WebDavLyraCodec.FAVORITES_PLAYLIST_ID }.map { playlist ->
                WebDavCloudPlaylistsStore.CloudPlaylist(
                    id = playlist.id,
                    name = playlist.name,
                    songs = JSONArray().apply { playlist.songs.forEach { put(it.json) } },
                    createdAt = playlist.createdAt,
                    modifiedAt = playlist.modifiedAt,
                    isDeleted = playlist.isDeleted,
                    songOrderVersion = playlist.songOrderVersion,
                )
            },
        )

        // 播放统计。
        if (merged.playbackStats.isNotEmpty() || merged.playbackStatBuckets.isNotEmpty()) {
            MeloXPlaybackStatsStore.mergeForSync(
                context,
                merged.playbackStats.map { stat ->
                    MeloXPlaybackStatsStore.TrackStat(
                        identityKey = stat.identityKey,
                        playCount = stat.playCount,
                        lastPlayedAt = stat.lastPlayedAt,
                        name = stat.name,
                        artist = stat.artist,
                        album = stat.album,
                        coverUrl = stat.coverUrl.orEmpty(),
                        durationMs = stat.durationMs,
                    )
                },
                merged.playbackStatsClearedAt,
            )
            MeloXPlaybackStatsStore.mergeBucketsForSync(
                context,
                merged.playbackStatBuckets.map { bucket ->
                    MeloXPlaybackStatsStore.DayBucket(
                        dayStartAt = bucket.dayStartAt,
                        identityKey = bucket.identityKey,
                        playCount = bucket.playCount,
                        name = bucket.name,
                        artist = bucket.artist,
                        album = bucket.album,
                        coverUrl = bucket.coverUrl.orEmpty(),
                        durationMs = bucket.durationMs,
                    )
                },
                merged.playbackStatsClearedAt,
            )
            MeloXPlaybackStatsStore.restoreClearedAt(context, merged.playbackStatsClearedAt)
        }

        // 账号资料。
        val username = webdavUsername?.takeIf(String::isNotBlank)
        if (username != null && merged.profileUpdatedAt > 0L) {
            WebDavAccountProfileStore.applySyncedProfile(
                context,
                username,
                merged.profileDisplayName,
                merged.profileAvatarBase64,
                merged.profileUpdatedAt,
            )
        }
    }

    /**
     * 同步期间本地是否被用户改过：对比轻量指纹。变了就不能把合并结果盖回本地
     * （会吞掉用户刚做的操作），本次放弃并提示重试。
     */
    fun localFingerprint(snapshot: LyraSyncData): Int {
        var hash = snapshot.playlists.sumOf { playlist ->
            playlist.songs.sumOf { it.stableKey.hashCode() } + playlist.name.hashCode()
        }
        hash = hash * 31 + snapshot.recentPlays.map { it.stableKey to it.playedAt }.hashCode()
        hash = hash * 31 + snapshot.favoritePlaylists.map { it.id to it.modifiedAt }.hashCode()
        hash = hash * 31 + snapshot.playbackStats.sumOf { it.identityKey.hashCode() * 31 + it.playCount }
        hash = hash * 31 + snapshot.profileUpdatedAt.hashCode()
        return hash
    }

    /** 远端内容与合并结果是否一致（不一致则回写远端）。 */
    fun sameRemoteContent(remote: LyraSyncData, merged: LyraSyncData): Boolean {
        val remoteFav = remote.playlists.firstOrNull { it.id == WebDavLyraCodec.FAVORITES_PLAYLIST_ID }
        val mergedFav = merged.playlists.firstOrNull { it.id == WebDavLyraCodec.FAVORITES_PLAYLIST_ID }
        if ((remoteFav?.songs.orEmpty()).size != (mergedFav?.songs.orEmpty()).size) return false
        val remoteFavKeys = (remoteFav?.songs.orEmpty()).mapTo(HashSet()) { it.stableKey }
        if (!(mergedFav?.songs.orEmpty()).all { it.stableKey in remoteFavKeys }) return false
        if (remote.playlistSongDeletions != merged.playlistSongDeletions) return false
        if (remote.recentPlays.size != merged.recentPlays.size) return false
        val remoteHistory = remote.recentPlays.associate { it.stableKey to it.playedAt }
        if (!merged.recentPlays.all { remoteHistory[it.stableKey] == it.playedAt }) return false
        if (remote.recentPlayDeletions != merged.recentPlayDeletions) return false
        val remoteArtists = remote.favoritePlaylists.associate { it.id to it.modifiedAt }
        if (remote.favoritePlaylists.size != merged.favoritePlaylists.size) return false
        if (!merged.favoritePlaylists.all { remoteArtists[it.id] == it.modifiedAt }) return false
        if (remote.playbackStatsClearedAt != merged.playbackStatsClearedAt) return false
        if (remote.playbackStats.size != merged.playbackStats.size) return false
        val remoteStats = remote.playbackStats.associate { it.identityKey to it.playCount }
        if (!merged.playbackStats.all { remoteStats[it.identityKey] == it.playCount }) return false
        if (remote.playbackStatBuckets.size != merged.playbackStatBuckets.size) return false
        val remoteBuckets = remote.playbackStatBuckets.associate { (it.dayStartAt to it.identityKey) to it.playCount }
        return merged.playbackStatBuckets.all { remoteBuckets[it.dayStartAt to it.identityKey] == it.playCount } &&
            remote.profileUpdatedAt == merged.profileUpdatedAt
    }
}
