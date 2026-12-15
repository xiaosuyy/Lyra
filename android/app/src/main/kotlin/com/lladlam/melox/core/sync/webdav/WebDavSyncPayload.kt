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
        init {
            // Credential strip at the model boundary: cloud-playlist songs
            // pass through as raw JSON, so a legacy Jellyfin coverUrl with
            // api_key (and the nested matchedSongId artwork) must be
            // sanitized on both encode and decode, not only for tracks
            // this device encodes itself.
            json.optJsonString("coverUrl")?.let {
                json.put("coverUrl", MeloXTrackJson.sanitizeArtworkUrl(it))
            }
            json.optJsonString("matchedSongId")?.let { raw ->
                runCatching { JSONObject(raw) }.getOrNull()?.let { nested ->
                    nested.optJsonString("artwork")?.let {
                        nested.put("artwork", MeloXTrackJson.sanitizeArtworkUrl(it))
                    }
                    nested.optJSONObject("album")?.let { album ->
                        album.optJsonString("artworkUrl")?.let {
                            album.put("artworkUrl", MeloXTrackJson.sanitizeArtworkUrl(it))
                        }
                    }
                    json.put("matchedSongId", nested.toString())
                }
            }
        }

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
        /** Lyra favorite-playlist track count (was zeroed on rewrite). */
        val trackCount: Int = 0,
        /** Lyra favorite-playlist songs (were dropped on rewrite). */
        val songs: List<LyraSong> = emptyList(),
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
        /**
         * Owning playlist for playlistSongDeletions (-1001 = favorites).
         * 0 for recent-play deletions. Non-favorites tombstones must pass
         * through untouched: applying them to favorites (the old behavior,
         * which dropped playlistId) deletes liked songs when a Lyra user
         * removes a track from a custom playlist.
         */
        val playlistId: Long = WebDavLyraCodec.FAVORITES_PLAYLIST_ID,
        val mediaUri: String? = null,
        /**
         * Logical-song key of the deleted song ("" if unknown). Lets the
         * tombstone kill channel variants this device has never seen.
         */
        val logicalKey: String = "",
    ) {
        val stableKey: String get() = "$songId|$album|"
        /** Map key including playlist scope. */
        val mapKey: String get() = "$playlistId|$songId|$album|"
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
        val totalListenMs: Long = 0L,
        val firstPlayedAt: Long = 0L,
        val mediaUri: String? = null,
        val id: Long = 0L,
        val albumId: Long = 0L,
        val counterBaseListenMs: Long = 0L,
        val counterBasePlayCount: Long = 0L,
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
        val totalListenMs: Long = 0L,
        val lastPlayedAt: Long = 0L,
        val firstPlayedAt: Long = 0L,
        val mediaUri: String? = null,
        val id: Long = 0L,
        val albumId: Long = 0L,
        val counterBaseListenMs: Long = 0L,
        val counterBasePlayCount: Long = 0L,
    )

    /**
     * Raw unknown segments/fields from a Lyra snapshot, re-emitted verbatim
     * on rewrite so a MeloX sync never zeroes Lyra-only data (syncLog,
     * biliVideoSkipRules, playlistUsageStats, counterShards, song
     * matchedSongId/subAudioId/lyric fields, favoritePlaylist browse fields,
     * removedMembershipTokens, …). Proto records are whole wire-format
     * field records; JSON values are JSON text. Nested keys:
     * `song:<stableKey>`, `playlist:<id>`, `favpl:<id>|<source>`,
     * `stat:<identityKey>`, `bucket:<day>|<identityKey>`,
     * `tomb:<mapKey>`, `recent:<stableKey>|<playedAt>`.
     */
    internal class RawPassthrough(
        val topProto: List<ByteArray> = emptyList(),
        val topJson: Map<String, String> = emptyMap(),
        val nestedProto: Map<String, List<ByteArray>> = emptyMap(),
        val nestedJson: Map<String, Map<String, String>> = emptyMap(),
    ) {
        fun isEmpty(): Boolean =
            topProto.isEmpty() && topJson.isEmpty() &&
                nestedProto.isEmpty() && nestedJson.isEmpty()
    }

    /** Cross-channel deletion tombstone keyed by logical song. */
    internal data class LogicalTombstone(
        /** -1001 favorites, 0 recent plays, else cloud playlist id. */
        val playlistId: Long,
        val logicalKey: String,
        val deletedAt: Long,
        /** Stable key it was derived from, when known. */
        val stableKey: String = "",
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
        /** Internal only (never encoded): cloud ids seen in last remote. */
        val knownRemoteCloudPlaylistIds: Set<Long> = emptySet(),
        /** Internal only: remote modifiedAt per cloud id at last sighting. */
        val knownRemoteCloudPlaylistModifiedAts: Map<Long, Long> = emptyMap(),
        /** Unknown Lyra segments/fields to re-emit verbatim on rewrite. */
        val passthrough: RawPassthrough? = null,
        /** Cross-channel logical-song deletion tombstones. */
        val logicalTombstones: List<LogicalTombstone> = emptyList(),
    )

    internal data class MergeResult(
        val merged: LyraSyncData,
        val addedFavorites: Int,
        val addedHistory: Int,
        val addedArtists: Int,
        /** Cloud playlist ids actually present in the remote snapshot. */
        val remoteCloudPlaylistIds: Set<Long> = emptySet(),
        val remoteCloudPlaylistModifiedAts: Map<Long, Long> = emptyMap(),
    )

    // —— 本地数据 -> LyraSyncData ——

    fun localSnapshot(
        context: Context,
        webdavUsername: String?,
        deviceId: String,
        deviceName: String,
        accountFingerprint: String? = null,
    ): LyraSyncData {
        val profile = webdavUsername?.takeIf(String::isNotBlank)
            ?.let { username ->
                WebDavAccountProfileStore.profileForAccount(context, username, accountFingerprint)
                    .takeIf { it.updatedAt > 0L || it.displayName.isNotBlank() }
                    ?.let { value ->
                        Triple(
                            value.displayName,
                            WebDavAccountProfileStore.encodeAvatarBase64ForAccount(
                                context, username, accountFingerprint,
                            ).orEmpty(),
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
            // One logical song, one snapshot entry, even if favorited from
            // two channels; keep the most recently added variant.
            .groupBy { logicalSongKey(it) }
            .values
            .map { variants -> variants.maxByOrNull { it.addedAt }!! }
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
        val storedLogicalTombstones = loadLogicalTombstones(context)
        val logicalByStableKey = storedLogicalTombstones
            .filter { it.stableKey.isNotBlank() }
            .associate { "${it.playlistId}|${it.stableKey}" to it.logicalKey }
        val recentPlayDeletions = MeloXRecentPlayStore.tombstoneRecords(context)
            .mapNotNull { (key, record) ->
                parseTombstoneKey(
                    key,
                    record.deletedAt,
                    record.deviceId.ifBlank { deviceId },
                    playlistId = 0L,
                )?.copy(logicalKey = logicalByStableKey["0|$key"].orEmpty())
            }.associateBy { it.mapKey }

        val favoriteLyraTombstones = MeloXUnifiedFavorites.lyraTombstoneRecords(context)
            .mapNotNull { (key, record) ->
                parseTombstoneKey(
                    key,
                    record.first,
                    record.second.ifBlank { deviceId },
                    playlistId = WebDavLyraCodec.FAVORITES_PLAYLIST_ID,
                )
            }.map { tomb ->
                tomb.copy(
                    logicalKey = logicalByStableKey[
                        "${WebDavLyraCodec.FAVORITES_PLAYLIST_ID}|${tomb.stableKey}",
                    ].orEmpty(),
                )
            }.associateBy { it.mapKey } +
            // Non-favorites playlist-song tombstones pass through untouched.
            WebDavCloudPlaylistsStore.songDeletions(context).map { deletion ->
                LyraTombstone(
                    songId = deletion.songId,
                    album = WebDavLyraCodec.normalizeChannel(deletion.album) ?: "netease",
                    deletedAt = deletion.deletedAt,
                    deviceId = deletion.deviceId.ifBlank { deviceId },
                    playlistId = deletion.playlistId,
                    logicalKey = deletion.logicalKey,
                )
            }.associateBy { it.mapKey }

        val artists = MeloXFollowedArtistsStore.entries(context).map { artist ->
            LyraFavoritePlaylist(
                // 平台艺人保留原始 id（与 Lyra 条目对齐，避免云端重复）；
                // 手动艺人用稳定 hash。source 与 applyLocal 落库的 sourceValue 对称。
                id = artist.resourceId.toLongOrNull()
                    ?: WebDavLyraCodec.stableHash(
                        "artist|${artist.sourceValue}|${artist.name.trim().lowercase()}",
                    ),
                name = artist.name,
                source = artist.sourceValue,
                coverUrl = artist.artworkUrl?.takeIf(String::isNotBlank)?.let(com.lladlam.melox.core.music.model.MeloXTrackJson::sanitizeArtworkUrl),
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
                    ?: WebDavLyraCodec.stableHash(
                        "artist|$source|${idOrName.trim().lowercase()}",
                    ),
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
                coverUrl = stat.coverUrl.takeIf(String::isNotBlank)?.let(MeloXTrackJson::sanitizeArtworkUrl),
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
                coverUrl = bucket.coverUrl.takeIf(String::isNotBlank)?.let(MeloXTrackJson::sanitizeArtworkUrl),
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
            knownRemoteCloudPlaylistIds = WebDavCloudPlaylistsStore.knownRemoteIds(context),
            knownRemoteCloudPlaylistModifiedAts =
                WebDavCloudPlaylistsStore.knownRemoteModifiedAts(context),
            passthrough = loadPassthrough(context),
            logicalTombstones = storedLogicalTombstones,
        )
    }

    /**
     * True when local synced data exists (favorites/history/artists/stats/
     * cloud mirror/profile or their tombstones). Used to gate first bind.
     */
    fun hasLocalSyncedData(context: Context): Boolean = runCatching {
        MeloXUnifiedFavorites.tracks(context).isNotEmpty() ||
            MeloXUnifiedFavorites.lyraTombstoneRecords(context).isNotEmpty() ||
            MeloXRecentPlayStore.entries(context).isNotEmpty() ||
            MeloXRecentPlayStore.tombstoneRecords(context).isNotEmpty() ||
            MeloXFollowedArtistsStore.entries(context).isNotEmpty() ||
            MeloXFollowedArtistsStore.tombstones(context).isNotEmpty() ||
            MeloXPlaybackStatsStore.trackStats(context).isNotEmpty() ||
            MeloXPlaybackStatsStore.dayBuckets(context).isNotEmpty() ||
            WebDavCloudPlaylistsStore.entries(context).any { !it.isDeleted } ||
            WebDavAccountProfileStore.hasAnyProfile(context)
    }.getOrDefault(false)

    private val VersionMarkers = listOf(
        "live", "remix", "acoustic", "instrumental", "karaoke", "demo",
        "sped up", "slowed", "nightcore", "现场", "伴奏", "纯音乐",
    )
    private val PartMarker = Regex(
        """(?i)(?:part|pt\.?|vol\.?|第)\s*([0-9]+|[一二三四五六七八九十]+)\s*(?:部|篇|章)?""",
    )

    /**
     * Logical song identity across channels: title + artist + album +
     * version markers (live/remix/part N/…) + duration bucket. Album and
     * markers keep a live/remix/Part-2 recording from folding into (and
     * silently disappearing behind) the studio version. Unknown duration
     * never folds across channels: the channel-scoped stableKey is mixed
     * in, so only the exact same channel entry dedupes.
     */
    internal fun logicalSongKey(song: LyraSong): String =
        logicalKeyOfSongJson(song.json, song.stableKey)

    /** Logical key for a raw SyncSong JSON (delete-tombstone creation). */
    fun logicalKeyOfSongJson(json: JSONObject, stableKey: String? = null): String {
        val title = json.optJsonString("name").orEmpty().trim().lowercase()
        val artist = json.optJsonString("artist").orEmpty().trim().lowercase()
        val album = json.optJsonString("album").orEmpty().trim().lowercase()
        val haystack = "$title $album"
        val markers = buildList {
            VersionMarkers.forEach { marker ->
                if (haystack.contains(marker)) add(marker)
            }
            PartMarker.findAll(haystack).forEach { add("part:${it.groupValues[1]}") }
        }.sorted().joinToString(",")
        val duration = json.optLong("durationMs", 0L)
        val durationPart = if (duration > 0L) {
            ((duration + 5_000L) / 10_000L).toString()
        } else {
            // Unknown duration: no cross-channel fold.
            val channel = WebDavLyraCodec.normalizeChannel(
                json.optJsonString("channelId"),
                json.optJsonString("album"),
            ) ?: "netease"
            val audio = json.optJsonString("audioId")
                ?: json.optLong("id").takeIf { it != 0L }?.toString()
                ?: "0"
            "unknown:" + (stableKey ?: WebDavLyraCodec.stableKeyOf(channel, audio))
        }
        return listOf(title, artist, album, markers, durationPart).joinToString("|")
    }

    private const val FutureSkewAllowanceMs = 5 * 60_000L
    private const val TombstoneRetentionMs = 180L * 24 * 60 * 60 * 1000

    /** Clamp future timestamps so a fast clock cannot suppress everyone. */
    internal fun clampTimestamp(value: Long, now: Long = System.currentTimeMillis()): Long =
        if (value > now + FutureSkewAllowanceMs) now else value

    /** MeloX 旧墓碑 key（lyra stableKey）→ LyraTombstone；不认识的 key 忽略。 */
    private fun parseTombstoneKey(
        key: String,
        deletedAt: Long,
        deviceId: String,
        playlistId: Long = WebDavLyraCodec.FAVORITES_PLAYLIST_ID,
    ): LyraTombstone? {
        val parts = key.split('|')
        if (parts.size < 2) return null
        val songId = parts[0].toLongOrNull() ?: return null
        val album = WebDavLyraCodec.normalizeChannel(parts[1]) ?: "netease"
        return LyraTombstone(songId, album, deletedAt, deviceId, playlistId)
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
                            applyNestedJson(
                                JSONObject()
                                    .put("id", playlist.id)
                                    .put("name", playlist.name)
                                    .put("songs", JSONArray().apply { playlist.songs.forEach { put(it.json) } })
                                    .put("createdAt", playlist.createdAt)
                                    .put("modifiedAt", playlist.modifiedAt)
                                    .put("isDeleted", playlist.isDeleted)
                                    .put("songOrderVersion", playlist.songOrderVersion),
                                "playlist:${playlist.id}",
                                data.passthrough,
                            ),
                        )
                    }
                },
            )
            .put(
                "favoritePlaylists",
                JSONArray().apply {
                    data.favoritePlaylists.forEach { item ->
                        put(
                            applyNestedJson(
                                JSONObject()
                                    .put("id", item.id)
                                    .put("name", item.name)
                                    .put("coverUrl", item.coverUrl?.let(MeloXTrackJson::sanitizeArtworkUrl) ?: JSONObject.NULL)
                                    .put("trackCount", item.trackCount)
                                    .put("source", item.source)
                                    .put(
                                        "songs",
                                        JSONArray().apply { item.songs.forEach { put(it.json) } },
                                    )
                                    .put("addedTime", item.addedTime)
                                    .put("modifiedAt", item.modifiedAt)
                                    .put("isDeleted", item.isDeleted)
                                    .put("sortOrder", item.sortOrder),
                                "favpl:${item.id}|${item.source}",
                                data.passthrough,
                            ),
                        )
                    }
                },
            )
            .put(
                "recentPlays",
                JSONArray().apply {
                    data.recentPlays.forEach { play ->
                        put(
                            applyNestedJson(
                                JSONObject()
                                    .put("songId", WebDavLyraCodec.songIdOf(songChannel(play.song.json), songAudio(play.song.json)))
                                    .put("song", play.song.json)
                                    .put("playedAt", play.playedAt)
                                    .put("deviceId", play.deviceId)
                                    .put("resumePositionMs", play.resumePositionMs),
                                "recent:${play.stableKey}|${play.playedAt}",
                                data.passthrough,
                            ),
                        )
                    }
                },
            )
            .put("recentPlayDeletions", JSONArray().apply {
                data.recentPlayDeletions.values.forEach { tomb ->
                    put(
                        applyNestedJson(
                            JSONObject()
                                .put("songId", tomb.songId)
                                .put("album", tomb.album)
                                .put("mediaUri", tomb.mediaUri ?: JSONObject.NULL)
                                .put("deletedAt", tomb.deletedAt)
                                .put("deviceId", tomb.deviceId)
                                .apply {
                                    if (tomb.logicalKey.isNotBlank()) {
                                        put("logicalKey", tomb.logicalKey)
                                    }
                                },
                            "tomb:${tomb.mapKey}",
                            data.passthrough,
                        ),
                    )
                }
            })
            .put("playbackStats", JSONArray().apply {
                data.playbackStats.forEach { stat ->
                    put(
                        applyNestedJson(
                            JSONObject()
                                .put("identityKey", stat.identityKey)
                                .put("name", stat.name)
                                .put("artist", stat.artist)
                                .put("album", stat.album)
                                .put("totalListenMs", stat.totalListenMs)
                                .put("playCount", stat.playCount)
                                .put("lastPlayedAt", stat.lastPlayedAt)
                                .put("firstPlayedAt", stat.firstPlayedAt)
                                .put("coverUrl", stat.coverUrl?.let(MeloXTrackJson::sanitizeArtworkUrl) ?: JSONObject.NULL)
                                .put("durationMs", stat.durationMs)
                                .put("mediaUri", stat.mediaUri ?: JSONObject.NULL)
                                .put("id", stat.id)
                                .put("albumId", stat.albumId)
                                .put("counterBaseListenMs", stat.counterBaseListenMs)
                                .put("counterBasePlayCount", stat.counterBasePlayCount)
                                .put("counterShards", JSONArray()),
                            "stat:${stat.identityKey}",
                            data.passthrough,
                        ),
                    )
                }
            })
            .put("playbackStatsClearedAt", data.playbackStatsClearedAt)
            .put("playbackStatBuckets", JSONArray().apply {
                data.playbackStatBuckets.forEach { bucket ->
                    put(
                        applyNestedJson(
                            JSONObject()
                                .put("dayStartAt", bucket.dayStartAt)
                                .put("identityKey", bucket.identityKey)
                                .put("name", bucket.name)
                                .put("artist", bucket.artist)
                                .put("album", bucket.album)
                                .put("totalListenMs", bucket.totalListenMs)
                                .put("playCount", bucket.playCount)
                                .put("lastPlayedAt", bucket.lastPlayedAt)
                                .put("firstPlayedAt", bucket.firstPlayedAt)
                                .put("coverUrl", bucket.coverUrl?.let(MeloXTrackJson::sanitizeArtworkUrl) ?: JSONObject.NULL)
                                .put("durationMs", bucket.durationMs)
                                .put("mediaUri", bucket.mediaUri ?: JSONObject.NULL)
                                .put("id", bucket.id)
                                .put("albumId", bucket.albumId)
                                .put("counterBaseListenMs", bucket.counterBaseListenMs)
                                .put("counterBasePlayCount", bucket.counterBasePlayCount)
                                .put("counterShards", JSONArray()),
                            "bucket:${bucket.dayStartAt}|${bucket.identityKey}",
                            data.passthrough,
                        ),
                    )
                }
            })
            .put("playlistSongDeletions", JSONArray().apply {
                data.playlistSongDeletions.values.forEach { tomb ->
                    put(
                        applyNestedJson(
                            JSONObject()
                                .put("playlistId", tomb.playlistId)
                                .put("songId", tomb.songId)
                                .put("album", tomb.album)
                                .put("mediaUri", tomb.mediaUri ?: JSONObject.NULL)
                                .put("deletedAt", tomb.deletedAt)
                                .put("deviceId", tomb.deviceId)
                                .apply {
                                    if (tomb.logicalKey.isNotBlank()) {
                                        put("logicalKey", tomb.logicalKey)
                                    }
                                },
                            "tomb:${tomb.mapKey}",
                            data.passthrough,
                        ),
                    )
                }
            })
            .put("profileDisplayName", data.profileDisplayName)
            .put("profileAvatarBase64", data.profileAvatarBase64)
            .put("profileUpdatedAt", data.profileUpdatedAt)
        // Unknown Lyra segments verbatim (syncLog, biliVideoSkipRules,
        // playlistUsageStats, …); empty defaults only when never seen, so a
        // rewrite never zeroes a segment Lyra actually populated.
        val topJson = data.passthrough?.topJson.orEmpty()
        listOf(
            "syncLog", "playlistUsageStats", "localPlaylistPlaybackStats",
            "localPlaylistPlaybackBuckets", "biliVideoSkipRules",
        ).forEach { segment ->
            if (segment !in topJson) root.put(segment, JSONArray())
        }
        topJson.forEach { (name, text) ->
            root.put(name, parseJsonValue(text))
        }
        if (data.logicalTombstones.isNotEmpty()) {
            root.put(
                "meloxLogicalTombstones",
                JSONArray().apply {
                    data.logicalTombstones.forEach { tomb ->
                        put(
                            JSONObject()
                                .put("playlistId", tomb.playlistId)
                                .put("logicalKey", tomb.logicalKey)
                                .put("deletedAt", tomb.deletedAt)
                                .put("stableKey", tomb.stableKey),
                        )
                    }
                },
            )
        }
        return root.toString(2).toByteArray(Charsets.UTF_8)
    }

    /** Re-emit raw unknown JSON fields captured for one nested entity. */
    private fun applyNestedJson(
        target: JSONObject,
        key: String,
        passthrough: RawPassthrough?,
    ): JSONObject {
        passthrough?.nestedJson?.get(key)?.forEach { (name, text) ->
            target.put(name, parseJsonValue(text))
        }
        return target
    }

    private fun parseJsonValue(text: String): Any =
        runCatching { org.json.JSONTokener(text).nextValue() }.getOrNull() ?: JSONObject.NULL

    private fun jsonValueText(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject, is JSONArray -> value.toString()
        is String -> JSONObject.quote(value)
        else -> value.toString()
    }

    /** Unknown fields of [owner] (not in [known]) as JSON-text map, or null. */
    private fun unknownJsonFields(
        owner: JSONObject,
        known: Set<String>,
    ): Map<String, String>? {
        val result = LinkedHashMap<String, String>()
        owner.keys().forEach { name ->
            if (name !in known) result[name] = jsonValueText(owner.opt(name))
        }
        return result.takeIf { it.isNotEmpty() }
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
                val decodedProto = WebDavLyraProto.decodeGzipWithPassthrough(content)
                val proto = decodedProto.data
                android.util.Log.i(
                    "LyraSyncDebug",
                    "proto decoded: " + proto.playlists.joinToString { "${it.id}:${it.songs.size}首" },
                )
                val internal = WebDavLyraProto.toInternalSyncData(proto).copy(
                    passthrough = decodedProto.passthrough,
                    logicalTombstones = decodedProto.logicalTombstones,
                )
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
        val nestedJson = LinkedHashMap<String, Map<String, String>>()
        fun captureNested(owner: JSONObject, key: String, known: Set<String>) {
            unknownJsonFields(owner, known)?.let { nestedJson[key] = it }
        }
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
                val playlistId = value.optLong("id", 0L)
                captureNested(
                    value, "playlist:$playlistId",
                    setOf("id", "name", "songs", "createdAt", "modifiedAt", "isDeleted", "songOrderVersion"),
                )
                playlists += LyraPlaylist(
                    id = playlistId,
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
                val favId = value.optLong("id", 0L)
                val favSource = value.optJsonString("source").orEmpty()
                captureNested(
                    value, "favpl:$favId|$favSource",
                    setOf(
                        "id", "name", "coverUrl", "trackCount", "source", "songs",
                        "addedTime", "modifiedAt", "isDeleted", "sortOrder",
                    ),
                )
                val favSongs = mutableListOf<LyraSong>()
                requireArray(value, "songs")?.let { songArray ->
                    for (i in 0 until songArray.length()) {
                        favSongs += LyraSong(requireObject(songArray, i, "favoritePlaylists.songs"))
                    }
                }
                favoritePlaylists += LyraFavoritePlaylist(
                    id = favId,
                    name = value.optJsonString("name").orEmpty(),
                    source = favSource,
                    coverUrl = value.optJsonString("coverUrl")?.let(MeloXTrackJson::sanitizeArtworkUrl),
                    isDeleted = value.optBoolean("isDeleted", false),
                    addedTime = value.optLong("addedTime", 0L),
                    modifiedAt = value.optLong("modifiedAt", 0L),
                    sortOrder = value.optLong("sortOrder", 0L),
                    trackCount = value.optInt("trackCount", 0),
                    songs = favSongs,
                )
            }
        }
        val recentPlays = mutableListOf<LyraRecentPlay>()
        requireArray(root, "recentPlays")?.let { array ->
            for (index in 0 until array.length()) {
                val value = requireObject(array, index, "recentPlays")
                val song = value.optJSONObject("song")
                    ?: throw IOException("远端备份的 recentPlays 段含有缺少 song 的条目，已中止同步以免覆盖远端")
                val play = LyraRecentPlay(
                    song = LyraSong(song),
                    playedAt = value.optLong("playedAt", 0L),
                    deviceId = value.optJsonString("deviceId").orEmpty(),
                    resumePositionMs = value.optLong("resumePositionMs", 0L),
                )
                captureNested(
                    value, "recent:${play.stableKey}|${play.playedAt}",
                    setOf("songId", "song", "playedAt", "deviceId", "resumePositionMs"),
                )
                recentPlays += play
            }
        }
        fun decodeTombstones(
            name: String,
            defaultPlaylistId: Long,
        ): Map<String, LyraTombstone> {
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
                val playlistId = if (value.has("playlistId")) {
                    value.optLong("playlistId", defaultPlaylistId)
                } else {
                    defaultPlaylistId
                }
                val tombstone = LyraTombstone(
                    songId, album, deletedAt, deviceId, playlistId,
                    mediaUri = value.optJsonString("mediaUri"),
                    logicalKey = value.optJsonString("logicalKey").orEmpty(),
                )
                captureNested(
                    value, "tomb:${tombstone.mapKey}",
                    setOf(
                        "playlistId", "songId", "album", "mediaUri", "deletedAt",
                        "deviceId", "logicalKey",
                    ),
                )
                result[tombstone.mapKey] = tombstone
            }
            return result
        }
        val playbackStats = mutableListOf<LyraTrackStat>()
        requireArray(root, "playbackStats")?.let { array ->
            for (index in 0 until array.length()) {
                val value = requireObject(array, index, "playbackStats")
                val key = value.optJsonString("identityKey") ?: continue
                captureNested(
                    value, "stat:$key",
                    setOf(
                        "identityKey", "name", "artist", "album", "totalListenMs",
                        "playCount", "lastPlayedAt", "firstPlayedAt", "coverUrl",
                        "durationMs", "mediaUri", "id", "albumId",
                        "counterBaseListenMs", "counterBasePlayCount",
                    ),
                )
                playbackStats += LyraTrackStat(
                    identityKey = key,
                    name = value.optJsonString("name").orEmpty(),
                    artist = value.optJsonString("artist").orEmpty(),
                    album = value.optJsonString("album").orEmpty(),
                    playCount = value.optInt("playCount", 0),
                    lastPlayedAt = value.optLong("lastPlayedAt", 0L),
                    coverUrl = value.optJsonString("coverUrl")?.let(MeloXTrackJson::sanitizeArtworkUrl),
                    durationMs = value.optLong("durationMs", 0L),
                    totalListenMs = value.optLong("totalListenMs", 0L),
                    firstPlayedAt = value.optLong("firstPlayedAt", 0L),
                    mediaUri = value.optJsonString("mediaUri"),
                    id = value.optLong("id", 0L),
                    albumId = value.optLong("albumId", 0L),
                    counterBaseListenMs = value.optLong("counterBaseListenMs", 0L),
                    counterBasePlayCount = value.optLong("counterBasePlayCount", 0L),
                )
            }
        }
        val buckets = mutableListOf<LyraStatBucket>()
        requireArray(root, "playbackStatBuckets")?.let { array ->
            for (index in 0 until array.length()) {
                val value = requireObject(array, index, "playbackStatBuckets")
                val key = value.optJsonString("identityKey") ?: continue
                val dayStartAt = value.optLong("dayStartAt", 0L)
                captureNested(
                    value, "bucket:$dayStartAt|$key",
                    setOf(
                        "dayStartAt", "identityKey", "name", "artist", "album",
                        "totalListenMs", "playCount", "lastPlayedAt",
                        "firstPlayedAt", "coverUrl", "durationMs", "mediaUri",
                        "id", "albumId", "counterBaseListenMs", "counterBasePlayCount",
                    ),
                )
                buckets += LyraStatBucket(
                    dayStartAt = dayStartAt,
                    identityKey = key,
                    name = value.optJsonString("name").orEmpty(),
                    artist = value.optJsonString("artist").orEmpty(),
                    album = value.optJsonString("album").orEmpty(),
                    playCount = value.optInt("playCount", 0),
                    coverUrl = value.optJsonString("coverUrl")?.let(MeloXTrackJson::sanitizeArtworkUrl),
                    durationMs = value.optLong("durationMs", 0L),
                    totalListenMs = value.optLong("totalListenMs", 0L),
                    lastPlayedAt = value.optLong("lastPlayedAt", 0L),
                    firstPlayedAt = value.optLong("firstPlayedAt", 0L),
                    mediaUri = value.optJsonString("mediaUri"),
                    id = value.optLong("id", 0L),
                    albumId = value.optLong("albumId", 0L),
                    counterBaseListenMs = value.optLong("counterBaseListenMs", 0L),
                    counterBasePlayCount = value.optLong("counterBasePlayCount", 0L),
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
            recentPlayDeletions = decodeTombstones("recentPlayDeletions", 0L),
            playbackStats = playbackStats,
            playbackStatsClearedAt = root.optLong("playbackStatsClearedAt", 0L),
            playbackStatBuckets = buckets,
            playlistSongDeletions = decodeTombstones(
                "playlistSongDeletions",
                WebDavLyraCodec.FAVORITES_PLAYLIST_ID,
            ),
            profileDisplayName = root.optJsonString("profileDisplayName").orEmpty(),
            profileAvatarBase64 = root.optJsonString("profileAvatarBase64")
                ?.takeIf { it.length <= WebDavAccountProfileStore.MaxAvatarBase64Chars }
                .orEmpty(),
            profileUpdatedAt = root.optLong("profileUpdatedAt", 0L),
            passthrough = RawPassthrough(
                topJson = unknownJsonFields(
                    root,
                    setOf(
                        "version", "deviceId", "deviceName", "lastModified",
                        "playlists", "favoritePlaylists", "recentPlays",
                        "recentPlayDeletions", "playbackStats",
                        "playbackStatsClearedAt", "playbackStatBuckets",
                        "playlistSongDeletions", "profileDisplayName",
                        "profileAvatarBase64", "profileUpdatedAt",
                        "meloxLogicalTombstones",
                    ),
                ).orEmpty(),
                nestedJson = nestedJson,
            ).takeIf { !it.isEmpty() },
            logicalTombstones = buildList {
                requireArray(root, "meloxLogicalTombstones")?.let { array ->
                    for (index in 0 until array.length()) {
                        val value = array.optJSONObject(index) ?: continue
                        val logicalKey = value.optJsonString("logicalKey") ?: continue
                        add(
                            LogicalTombstone(
                                playlistId = value.optLong("playlistId", 0L),
                                logicalKey = logicalKey,
                                deletedAt = value.optLong("deletedAt", 0L),
                                stableKey = value.optJsonString("stableKey").orEmpty(),
                            ),
                        )
                    }
                }
            },
        )
    }


    /** favoritePlaylists 里的"艺人"条目：Lyra 各源 *Artist + MeloX 手动添加。 */
    private fun LyraFavoritePlaylist.isArtistEntry(): Boolean =
        source.endsWith("Artist", ignoreCase = true) || source.equals("manual", ignoreCase = true)

    // —— 合并（在 Lyra 结构上；语义对齐 Lyra 的 policy） ——

    /** Clamp every future timestamp in a snapshot to now (+5min skew). */
    private fun normalizeTimestamps(data: LyraSyncData, now: Long): LyraSyncData {
        fun clampSong(song: LyraSong): LyraSong {
            val addedAt = song.addedAt
            val clamped = clampTimestamp(addedAt, now)
            if (clamped == addedAt) return song
            return LyraSong(JSONObject(song.json.toString()).put("addedAt", clamped))
        }
        return data.copy(
            lastModified = clampTimestamp(data.lastModified, now),
            playlists = data.playlists.map { playlist ->
                playlist.copy(
                    songs = playlist.songs.map(::clampSong),
                    createdAt = if (playlist.createdAt > 0L) {
                        clampTimestamp(playlist.createdAt, now)
                    } else {
                        playlist.createdAt
                    },
                    modifiedAt = clampTimestamp(playlist.modifiedAt, now),
                )
            },
            favoritePlaylists = data.favoritePlaylists.map { item ->
                item.copy(
                    addedTime = clampTimestamp(item.addedTime, now),
                    modifiedAt = clampTimestamp(item.modifiedAt, now),
                )
            },
            recentPlays = data.recentPlays.map { play ->
                play.copy(song = clampSong(play.song), playedAt = clampTimestamp(play.playedAt, now))
            },
            recentPlayDeletions = data.recentPlayDeletions.mapValues { (_, tomb) ->
                tomb.copy(deletedAt = clampTimestamp(tomb.deletedAt, now))
            },
            playbackStats = data.playbackStats.map { stat ->
                stat.copy(lastPlayedAt = clampTimestamp(stat.lastPlayedAt, now))
            },
            playbackStatsClearedAt = clampTimestamp(data.playbackStatsClearedAt, now),
            playbackStatBuckets = data.playbackStatBuckets.map { bucket ->
                bucket.copy(dayStartAt = clampTimestamp(bucket.dayStartAt, now))
            },
            playlistSongDeletions = data.playlistSongDeletions.mapValues { (_, tomb) ->
                tomb.copy(deletedAt = clampTimestamp(tomb.deletedAt, now))
            },
            profileUpdatedAt = clampTimestamp(data.profileUpdatedAt, now),
            logicalTombstones = data.logicalTombstones.map { tomb ->
                tomb.copy(deletedAt = clampTimestamp(tomb.deletedAt, now))
            },
        )
    }

    /** Merge raw passthrough: remote wins per segment/key, local fills gaps. */
    private fun mergePassthrough(
        local: RawPassthrough?,
        remote: RawPassthrough?,
    ): RawPassthrough? {
        if (local == null) return remote
        if (remote == null) return local
        val nestedJson = LinkedHashMap<String, Map<String, String>>()
        (local.nestedJson.keys + remote.nestedJson.keys).forEach { key ->
            nestedJson[key] = local.nestedJson[key].orEmpty() + remote.nestedJson[key].orEmpty()
        }
        return RawPassthrough(
            topProto = remote.topProto.ifEmpty { local.topProto },
            topJson = local.topJson + remote.topJson,
            nestedProto = local.nestedProto + remote.nestedProto,
            nestedJson = nestedJson,
        ).takeIf { !it.isEmpty() }
    }

    fun merge(localInput: LyraSyncData, remoteInput: LyraSyncData): MergeResult {
        val now = System.currentTimeMillis()
        val local = normalizeTimestamps(localInput, now)
        val remote = normalizeTimestamps(remoteInput, now)
        val clearedAt = maxOf(local.playbackStatsClearedAt, remote.playbackStatsClearedAt)

        // —— 我喜欢（歌单 -1001）：logical-song union + scoped tombstones ——
        // Only -1001 tombstones apply to favorites; other playlists'
        // tombstones pass through untouched in the merged snapshot.
        val allPlaylistTombstones = mergeTombstones(
            local.playlistSongDeletions,
            remote.playlistSongDeletions,
        )
        val favTombstones = allPlaylistTombstones.values
            .filter { it.playlistId == WebDavLyraCodec.FAVORITES_PLAYLIST_ID }
            .associateBy { it.stableKey }
            .toMutableMap()
        val passthroughTombstones = allPlaylistTombstones.values
            .filter { it.playlistId != WebDavLyraCodec.FAVORITES_PLAYLIST_ID }
        val localFav = local.playlists.firstOrNull { it.id == WebDavLyraCodec.FAVORITES_PLAYLIST_ID }
        val remoteFav = remote.playlists.firstOrNull { it.id == WebDavLyraCodec.FAVORITES_PLAYLIST_ID }
        // Cross-channel logical tombstones (favorites + recent + cloud),
        // seeded from both snapshots and from stable tombstones that carry
        // a logical key; derived ones are added as variants are matched.
        val logicalTombstones = LinkedHashMap<Pair<Long, String>, LogicalTombstone>()
        fun recordLogicalTombstone(tomb: LogicalTombstone) {
            if (tomb.logicalKey.isBlank() || tomb.deletedAt <= 0L) return
            val key = tomb.playlistId to tomb.logicalKey
            val existing = logicalTombstones[key]
            if (existing == null || tomb.deletedAt > existing.deletedAt) {
                logicalTombstones[key] = tomb
            }
        }
        (local.logicalTombstones + remote.logicalTombstones).forEach(::recordLogicalTombstone)
        allPlaylistTombstones.values.forEach { tomb ->
            if (tomb.logicalKey.isNotBlank()) {
                recordLogicalTombstone(
                    LogicalTombstone(tomb.playlistId, tomb.logicalKey, tomb.deletedAt, tomb.stableKey),
                )
            }
        }
        // Group channel variants of one logical song; keep newest variant.
        // Remote first so addedAt ties keep the remote variant verbatim —
        // canonical compare then converges instead of re-uploading forever
        // over matchedSongId formatting differences.
        val favByLogical = LinkedHashMap<String, MutableList<LyraSong>>()
        (remoteFav?.songs.orEmpty() + localFav?.songs.orEmpty()).forEach { song ->
            favByLogical.getOrPut(logicalSongKey(song)) { mutableListOf() } += song
        }
        val mergedFavList = favByLogical.entries.mapNotNull { (logicalKey, variants) ->
            val newest = variants.maxByOrNull { it.addedAt }!!
            val variantKeys = variants.mapTo(HashSet()) { it.stableKey }
            val killingTombstone = favTombstones.values
                .filter { it.stableKey in variantKeys }
                .maxByOrNull { it.deletedAt }
            // Derive a logical tombstone from the matched stable tombstone
            // so unseen channel variants of this song die too, even if they
            // only appear in a later snapshot.
            if (killingTombstone != null) {
                recordLogicalTombstone(
                    LogicalTombstone(
                        WebDavLyraCodec.FAVORITES_PLAYLIST_ID,
                        logicalKey,
                        killingTombstone.deletedAt,
                        killingTombstone.stableKey,
                    ),
                )
            }
            val logicalKilling = logicalTombstones[
                WebDavLyraCodec.FAVORITES_PLAYLIST_ID to logicalKey
            ]
            val killingAt = maxOf(
                killingTombstone?.deletedAt ?: 0L,
                logicalKilling?.deletedAt ?: 0L,
            )
            // addedAt=0 is legacy/unknown: treated as epoch, so a tombstone
            // wins — but tombstones are pruned after 180 days, so an ancient
            // drifted tombstone cannot kill legacy songs forever.
            if (killingAt > 0L && killingAt >= newest.addedAt) {
                null
            } else {
                // Re-added after deletion: clear every variant tombstone.
                variantKeys.forEach { favTombstones.remove(it) }
                logicalTombstones.remove(
                    WebDavLyraCodec.FAVORITES_PLAYLIST_ID to logicalKey,
                )
                newest
            }
        }.sortedByDescending { it.addedAt }
        val favoritesModifiedAt = mergedFavList.maxOfOrNull { it.addedAt } ?: 0L
        val localFavLogical = localFav?.songs.orEmpty().mapTo(HashSet()) { logicalSongKey(it) }
        val addedFavorites = mergedFavList.count { logicalSongKey(it) !in localFavLogical }

        // —— 听歌历史：logical union, tombstones, 500 cap ——
        val historyTombstones = mergeTombstones(local.recentPlayDeletions, remote.recentPlayDeletions)
            .values.associateBy { it.stableKey }.toMutableMap()
        val historyByLogical = LinkedHashMap<String, MutableList<LyraRecentPlay>>()
        // Remote first so ties keep the remote entry (deviceId convergence).
        (remote.recentPlays + local.recentPlays).forEach { play ->
            historyByLogical.getOrPut(logicalSongKey(play.song)) { mutableListOf() } += play
        }
        (local.recentPlayDeletions.values + remote.recentPlayDeletions.values)
            .forEach { tomb ->
                if (tomb.logicalKey.isNotBlank()) {
                    recordLogicalTombstone(
                        LogicalTombstone(0L, tomb.logicalKey, tomb.deletedAt, tomb.stableKey),
                    )
                }
            }
        val mergedHistory = historyByLogical.entries.mapNotNull { (logicalKey, variants) ->
            val newest = variants.maxByOrNull { it.playedAt }!!
            val variantKeys = variants.mapTo(HashSet()) { it.stableKey }
            val killing = historyTombstones.values
                .filter { it.stableKey in variantKeys }
                .maxByOrNull { it.deletedAt }
            if (killing != null) {
                recordLogicalTombstone(
                    LogicalTombstone(0L, logicalKey, killing.deletedAt, killing.stableKey),
                )
            }
            val killingAt = maxOf(
                killing?.deletedAt ?: 0L,
                logicalTombstones[0L to logicalKey]?.deletedAt ?: 0L,
            )
            if (killingAt > 0L && killingAt >= newest.playedAt) {
                null
            } else {
                variantKeys.forEach { historyTombstones.remove(it) }
                logicalTombstones.remove(0L to logicalKey)
                newest
            }
        }.sortedByDescending { it.playedAt }.take(MaxRecentPlays)
        val localHistoryLogical = local.recentPlays.mapTo(HashSet()) { logicalSongKey(it.song) }
        val addedHistory = mergedHistory.count { logicalSongKey(it.song) !in localHistoryLogical }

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
        // Manual vs platform copies of the same artist collapse to one entry
        // (newest wins; platform wins ties for its richer identity).
        val artistWinners = favoritePlaylists.values
            .filter { it.isArtistEntry() }
            .groupBy { it.name.trim().lowercase() }
            .values
            .map { variants ->
                variants.maxWithOrNull(
                    compareBy<LyraFavoritePlaylist> { it.modifiedAt }
                        .thenBy { if (it.source.equals("manual", ignoreCase = true)) 0 else 1 },
                )!!
            }
        val artistWinnerKeys = artistWinners.mapTo(HashSet()) { it.id to it.source }
        // A newer entry with no songs/trackCount (e.g. local artist edit)
        // must not zero the other side's favorite-playlist songs.
        val favPlaylistByKey = favoritePlaylists.mapValues { (key, winner) ->
            if (winner.songs.isNotEmpty() && winner.trackCount > 0) {
                winner
            } else {
                val loser = (local.favoritePlaylists + remote.favoritePlaylists)
                    .filter { (it.id to it.source) == key && it !== winner }
                    .maxByOrNull { it.modifiedAt }
                if (loser == null) {
                    winner
                } else {
                    winner.copy(
                        songs = winner.songs.ifEmpty { loser.songs },
                        trackCount = winner.trackCount.takeIf { it > 0 } ?: loser.trackCount,
                    )
                }
            }
        }
        val dedupedFavoritePlaylists = favPlaylistByKey.values.filter { item ->
            !item.isArtistEntry() || (item.id to item.source) in artistWinnerKeys
        }
        val mergedArtists = artistWinners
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
                    totalListenMs = maxOf(stat.totalListenMs, existing.totalListenMs),
                    firstPlayedAt = listOf(stat.firstPlayedAt, existing.firstPlayedAt)
                        .filter { it > 0L }.minOrNull() ?: 0L,
                    mediaUri = stat.mediaUri ?: existing.mediaUri,
                    id = stat.id.takeIf { it != 0L } ?: existing.id,
                    albumId = stat.albumId.takeIf { it != 0L } ?: existing.albumId,
                    counterBaseListenMs = maxOf(
                        stat.counterBaseListenMs, existing.counterBaseListenMs,
                    ),
                    counterBasePlayCount = maxOf(
                        stat.counterBasePlayCount, existing.counterBasePlayCount,
                    ),
                )
            }
        }
        val bucketsByKey = LinkedHashMap<Pair<Long, String>, LyraStatBucket>()
        (local.playbackStatBuckets + remote.playbackStatBuckets).forEach { bucket ->
            if (bucket.dayStartAt > 0L && bucket.dayStartAt + 86_400_000L <= clearedAt) return@forEach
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
                    totalListenMs = maxOf(bucket.totalListenMs, existing.totalListenMs),
                    lastPlayedAt = maxOf(bucket.lastPlayedAt, existing.lastPlayedAt),
                    firstPlayedAt = listOf(bucket.firstPlayedAt, existing.firstPlayedAt)
                        .filter { it > 0L }.minOrNull() ?: 0L,
                    mediaUri = bucket.mediaUri ?: existing.mediaUri,
                    id = bucket.id.takeIf { it != 0L } ?: existing.id,
                    albumId = bucket.albumId.takeIf { it != 0L } ?: existing.albumId,
                    counterBaseListenMs = maxOf(
                        bucket.counterBaseListenMs, existing.counterBaseListenMs,
                    ),
                    counterBasePlayCount = maxOf(
                        bucket.counterBasePlayCount, existing.counterBasePlayCount,
                    ),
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

        // Hard-delete detection: a cloud playlist that was present in the
        // last remote snapshot, is now absent from the remote, and has not
        // been locally edited since that snapshot was deleted on the other
        // device. Convert the mirror to a tombstone instead of resurrecting
        // it. Locally-edited-after copies survive (edit wins over delete).
        val remoteCloudIds = remote.playlists
            .filter { it.id != WebDavLyraCodec.FAVORITES_PLAYLIST_ID }
            .mapTo(HashSet()) { it.id }
        val remoteCloudModifiedAts = remote.playlists
            .filter { it.id != WebDavLyraCodec.FAVORITES_PLAYLIST_ID }
            .associate { it.id to it.modifiedAt }
        // Playlist-song deletion tombstones apply to the merged body itself:
        // a remote rename winning LWW must not resurrect a song deleted
        // locally (or on another device). A song re-added after the deletion
        // (addedAt > deletedAt) survives and clears the logical tombstone.
        val cloudSongTombstones = passthroughTombstones.groupBy { it.playlistId }
        cloudPlaylists.keys.toList().forEach { playlistId ->
            val playlist = cloudPlaylists[playlistId] ?: return@forEach
            if (playlist.isDeleted) return@forEach
            val tombs = cloudSongTombstones[playlistId].orEmpty()
            val logicalTombs = logicalTombstones.values.filter { it.playlistId == playlistId }
            if (tombs.isEmpty() && logicalTombs.isEmpty()) return@forEach
            val kept = playlist.songs.filter { song ->
                val logicalKey = logicalSongKey(song)
                val killingAt = maxOf(
                    tombs.filter { it.stableKey == song.stableKey }
                        .maxOfOrNull { it.deletedAt } ?: 0L,
                    tombs.filter { it.logicalKey.isNotBlank() && it.logicalKey == logicalKey }
                        .maxOfOrNull { it.deletedAt } ?: 0L,
                    logicalTombs.filter { it.logicalKey == logicalKey }
                        .maxOfOrNull { it.deletedAt } ?: 0L,
                )
                if (killingAt > 0L && killingAt >= song.addedAt) {
                    // Record/refresh the logical tombstone for unseen variants.
                    recordLogicalTombstone(
                        LogicalTombstone(playlistId, logicalKey, killingAt, song.stableKey),
                    )
                    false
                } else {
                    if (killingAt > 0L) {
                        logicalTombstones.remove(playlistId to logicalKey)
                    }
                    true
                }
            }
            if (kept.size != playlist.songs.size) {
                cloudPlaylists[playlistId] = playlist.copy(songs = kept)
            }
        }
        local.knownRemoteCloudPlaylistIds.forEach { knownId ->
            if (knownId in remoteCloudIds) return@forEach
            val mirrored = cloudPlaylists[knownId] ?: return@forEach
            if (mirrored.isDeleted) return@forEach
            // Edit-wins by edit time vs delete time: the delete happened
            // after the playlist was last seen on the remote, so a local
            // mirror edited since that sighting (modifiedAt newer than the
            // last remote modifiedAt) survives. Comparing against the
            // remote snapshot's write time instead misjudged edits made
            // before an unrelated later snapshot write.
            val lastRemoteModifiedAt = local.knownRemoteCloudPlaylistModifiedAts[knownId]
            val locallyEditedSinceSeen = if (lastRemoteModifiedAt != null) {
                mirrored.modifiedAt > lastRemoteModifiedAt
            } else {
                mirrored.modifiedAt > remote.lastModified
            }
            if (!locallyEditedSinceSeen) {
                cloudPlaylists[knownId] = mirrored.copy(
                    songs = emptyList(),
                    isDeleted = true,
                    modifiedAt = maxOf(remote.lastModified, mirrored.modifiedAt),
                )
            }
        }

        // —— 资料与设备信息 ——
        val mergedProfileUpdatedAt = maxOf(local.profileUpdatedAt, remote.profileUpdatedAt)
        val remoteProfileWins = remote.profileUpdatedAt > local.profileUpdatedAt ||
            (remote.profileUpdatedAt == local.profileUpdatedAt &&
                local.profileDisplayName.isBlank() && local.profileAvatarBase64.isBlank() &&
                (remote.profileDisplayName.isNotBlank() || remote.profileAvatarBase64.isNotBlank()))
        val mergedProfileName =
            if (remoteProfileWins) remote.profileDisplayName else local.profileDisplayName
        val mergedProfileAvatar =
            if (remoteProfileWins) remote.profileAvatarBase64 else local.profileAvatarBase64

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
            favoritePlaylists = dedupedFavoritePlaylists,
            recentPlays = mergedHistory,
            recentPlayDeletions = historyTombstones.values.associateBy { it.mapKey },
            playbackStats = statsByKey.values.toList(),
            playbackStatsClearedAt = clearedAt,
            playbackStatBuckets = bucketsByKey.values.toList(),
            playlistSongDeletions = (favTombstones.values + passthroughTombstones)
                .associateBy { it.mapKey },
            profileDisplayName = mergedProfileName,
            profileAvatarBase64 = mergedProfileAvatar,
            profileUpdatedAt = mergedProfileUpdatedAt,
            knownRemoteCloudPlaylistIds = remoteCloudIds,
            knownRemoteCloudPlaylistModifiedAts = remoteCloudModifiedAts,
            passthrough = mergePassthrough(local.passthrough, remote.passthrough),
            logicalTombstones = logicalTombstones.values
                .filter { it.deletedAt >= now - TombstoneRetentionMs }
                .sortedByDescending { it.deletedAt }
                .take(MaxTombstones),
        )
        return MergeResult(
            merged = merged,
            addedFavorites = addedFavorites,
            addedHistory = addedHistory,
            addedArtists = addedArtists,
            remoteCloudPlaylistIds = remoteCloudIds,
            remoteCloudPlaylistModifiedAts = remoteCloudModifiedAts,
        )
    }

    private fun mergeTombstones(
        first: Map<String, LyraTombstone>,
        second: Map<String, LyraTombstone>,
    ): MutableMap<String, LyraTombstone> {
        val now = System.currentTimeMillis()
        val cutoff = now - TombstoneRetentionMs
        val merged = LinkedHashMap<String, LyraTombstone>()
        // Second (remote) wins ties so deviceId converges instead of
        // flip-flopping and forcing a full upload on every sync.
        (first.values + second.values).forEach { tomb ->
            if (tomb.deletedAt in 1 until cutoff) return@forEach
            val existing = merged[tomb.mapKey]
            merged[tomb.mapKey] = when {
                existing == null -> tomb
                tomb.deletedAt >= existing.deletedAt -> tomb.copy(
                    logicalKey = tomb.logicalKey.ifBlank { existing.logicalKey },
                    mediaUri = tomb.mediaUri ?: existing.mediaUri,
                )
                else -> existing.copy(
                    logicalKey = existing.logicalKey.ifBlank { tomb.logicalKey },
                    mediaUri = existing.mediaUri ?: tomb.mediaUri,
                )
            }
        }
        val capped = merged.values
            .sortedByDescending { it.deletedAt }
            .take(MaxTombstones)
            .associateBy { it.mapKey }
        return LinkedHashMap(capped)
    }

    // —— 合并结果落地 MeloX 本地 ——

    fun applyLocal(
        context: Context,
        merged: LyraSyncData,
        webdavUsername: String?,
        accountFingerprint: String? = null,
        /**
         * Cloud ids/modifiedAts actually seen on the remote. Only these may
         * become knownRemote: recording merged ids (which include
         * local-only playlists, e.g. after restoreNow) makes the next sync
         * judge local-only playlists hard-deleted. Null keeps existing state.
         */
        knownRemoteModifiedAts: Map<Long, Long>? = null,
    ) {
        savePassthrough(context, merged.passthrough)
        saveLogicalTombstones(context, merged.logicalTombstones)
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
        // Lyra addedAt map is keyed by stableKey, not the internal
        // TrackAggregation key — writing the internal key there made the
        // map never hit and grow without bound.
        MeloXUnifiedFavorites.restoreLyraAddedAt(
            context,
            favSongs.associate { it.stableKey to it.addedAt },
        )
        MeloXUnifiedFavorites.restoreLyraTombstoneRecords(
            context,
            merged.playlistSongDeletions.values
                .filter { it.playlistId == WebDavLyraCodec.FAVORITES_PLAYLIST_ID }
                .associate { it.stableKey to (it.deletedAt to it.deviceId) },
        )
        WebDavCloudPlaylistsStore.replaceSongDeletions(
            context,
            merged.playlistSongDeletions.values
                .filter { it.playlistId != WebDavLyraCodec.FAVORITES_PLAYLIST_ID }
                .map { tomb ->
                    WebDavCloudPlaylistsStore.SongDeletion(
                        playlistId = tomb.playlistId,
                        songId = tomb.songId,
                        album = tomb.album,
                        deletedAt = tomb.deletedAt,
                        deviceId = tomb.deviceId,
                        logicalKey = tomb.logicalKey,
                    )
                },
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
        // Always apply, even when merged history is empty: that is how a
        // cleared history propagates instead of leaving local zombies.
        MeloXRecentPlayStore.restoreTombstoneRecords(
            context,
            merged.recentPlayDeletions.values.associate {
                it.stableKey to MeloXRecentPlayStore.TombstoneRecord(it.deletedAt, it.deviceId)
            },
        )
        MeloXRecentPlayStore.restore(context, recentEntries)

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
                        // Re-follow may only advance modifiedAt; addedAtMs
                        // must reflect it or a stale tombstone blocks it.
                        addedAtMs = maxOf(item.addedTime, item.modifiedAt),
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

        if (knownRemoteModifiedAts != null) {
            WebDavCloudPlaylistsStore.saveKnownRemoteState(context, knownRemoteModifiedAts)
        }

        // 播放统计。Always merge so a remote clear (clearedAt) propagates
        // even when the merged stats lists are empty.
        run {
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
                fingerprint = accountFingerprint,
            )
        }
    }

    /**
     * Canonical content string covering every synced field (cloud playlists,
     * addedAt/order, resume positions, artist source/isDeleted, profile,
     * tombstones, stats metadata). Device ids and lastModified are excluded
     * so identical content from another device compares equal and sync
     * converges instead of re-uploading forever.
     */
    internal fun canonicalContent(data: LyraSyncData): String = buildString {
        // Full song JSON (sorted keys, recursive): covers matchedSongId,
        // subAudioId, userLyricOffsetMs, albumId, mediaUri, channel/audio
        // and every other field, not a hand-picked subset.
        fun canonicalJson(value: Any?): String = when (value) {
            null, JSONObject.NULL -> "null"
            is JSONObject -> value.keys().asSequence().sorted()
                .joinToString(",", "{", "}") { key ->
                    JSONObject.quote(key) + ":" + canonicalJson(value.opt(key))
                }
            is JSONArray -> (0 until value.length())
                .joinToString(",", "[", "]") { canonicalJson(value.opt(it)) }
            is String -> JSONObject.quote(value)
            else -> value.toString()
        }
        fun song(song: LyraSong) {
            append(song.stableKey).append('#')
                .append(canonicalJson(song.json)).append(';')
        }
        data.playlists.sortedBy { it.id }.forEach { playlist ->
            append("pl:").append(playlist.id).append('#').append(playlist.name).append('#')
                .append(playlist.createdAt).append('#').append(playlist.modifiedAt).append('#')
                .append(playlist.isDeleted).append('#').append(playlist.songOrderVersion).append('[')
            playlist.songs.forEach(::song)
            append("];")
        }
        data.favoritePlaylists
            .sortedWith(compareBy({ it.id }, { it.source }))
            .forEach { item ->
                append("fp:").append(item.id).append('#').append(item.source).append('#')
                    .append(item.name).append('#').append(item.coverUrl.orEmpty()).append('#')
                    .append(item.isDeleted).append('#').append(item.addedTime).append('#')
                    .append(item.modifiedAt).append('#').append(item.sortOrder).append('#')
                    .append(item.trackCount).append('[')
                item.songs.forEach(::song)
                append("];")
            }
        data.recentPlays.forEach { play ->
            append("rp:")
            song(play.song)
            append(play.playedAt).append('#').append(play.resumePositionMs).append(';')
        }
        fun tombstone(tag: String, tomb: LyraTombstone) {
            append(tag).append(tomb.mapKey).append('#').append(tomb.deletedAt).append('#')
                .append(tomb.mediaUri.orEmpty()).append('#')
                .append(tomb.logicalKey).append(';')
        }
        data.recentPlayDeletions.values.sortedBy { it.mapKey }
            .forEach { tombstone("rd:", it) }
        data.playlistSongDeletions.values.sortedBy { it.mapKey }
            .forEach { tombstone("pd:", it) }
        data.logicalTombstones
            .sortedWith(compareBy({ it.playlistId }, { it.logicalKey }))
            .forEach { tomb ->
                append("lt:").append(tomb.playlistId).append('#')
                    .append(tomb.logicalKey).append('#').append(tomb.deletedAt).append(';')
            }
        data.playbackStats.sortedBy { it.identityKey }.forEach { stat ->
            append("st:").append(stat.identityKey).append('#').append(stat.playCount).append('#')
                .append(stat.lastPlayedAt).append('#').append(stat.name).append('#')
                .append(stat.artist).append('#').append(stat.album).append('#')
                .append(stat.coverUrl.orEmpty()).append('#').append(stat.durationMs).append('#')
                .append(stat.totalListenMs).append('#').append(stat.firstPlayedAt).append('#')
                .append(stat.mediaUri.orEmpty()).append('#').append(stat.id).append('#')
                .append(stat.albumId).append('#').append(stat.counterBaseListenMs).append('#')
                .append(stat.counterBasePlayCount).append(';')
        }
        append("cleared:").append(data.playbackStatsClearedAt).append(';')
        data.playbackStatBuckets
            .sortedWith(compareBy({ it.dayStartAt }, { it.identityKey }))
            .forEach { bucket ->
                append("bk:").append(bucket.dayStartAt).append('#').append(bucket.identityKey)
                    .append('#').append(bucket.playCount).append('#').append(bucket.name)
                    .append('#').append(bucket.artist).append('#').append(bucket.album)
                    .append('#').append(bucket.coverUrl.orEmpty()).append('#')
                    .append(bucket.durationMs).append('#').append(bucket.totalListenMs)
                    .append('#').append(bucket.lastPlayedAt).append('#')
                    .append(bucket.firstPlayedAt).append('#')
                    .append(bucket.mediaUri.orEmpty()).append('#').append(bucket.id)
                    .append('#').append(bucket.albumId).append('#')
                    .append(bucket.counterBaseListenMs).append('#')
                    .append(bucket.counterBasePlayCount).append(';')
            }
        // Avatar by content hash, never Int hashCode (collisions hid changes).
        val avatarHash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(data.profileAvatarBase64.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        append("profile:").append(data.profileDisplayName).append('#')
            .append(avatarHash).append('#')
            .append(data.profileUpdatedAt).append(';')
        // Raw passthrough segments participate so dropping/altering an
        // unknown Lyra segment counts as a change.
        data.passthrough?.let { raw ->
            raw.topProto.forEach { record ->
                append("tp:").append(sha256Hex(record)).append(';')
            }
            raw.topJson.entries.sortedBy { it.key }.forEach { (name, text) ->
                append("tj:").append(name).append('=').append(text).append(';')
            }
            raw.nestedProto.entries.sortedBy { it.key }.forEach { (key, records) ->
                records.forEach { record ->
                    append("np:").append(key).append(':').append(sha256Hex(record)).append(';')
                }
            }
            raw.nestedJson.entries.sortedBy { it.key }.forEach { (key, fields) ->
                fields.entries.sortedBy { it.key }.forEach { (name, text) ->
                    append("nj:").append(key).append(':').append(name)
                        .append('=').append(text).append(';')
                }
            }
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    /**
     * Strong local fingerprint: SHA-256 over the full canonical content.
     * Used to detect local edits during a sync; the old Int sum collided and
     * missed tombstones/resume/order changes entirely.
     */
    fun localFingerprint(snapshot: LyraSyncData): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(canonicalContent(snapshot).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** 远端内容与合并结果是否一致（不一致则回写远端）。全字段比较。 */
    fun sameRemoteContent(remote: LyraSyncData, merged: LyraSyncData): Boolean =
        canonicalContent(remote) == canonicalContent(merged)

    /** Empty snapshot used when the remote file exists but is 0 bytes. */
    fun emptySnapshot(deviceId: String, deviceName: String): LyraSyncData = LyraSyncData(
        deviceId = deviceId,
        deviceName = deviceName,
        lastModified = 0L,
        playlists = listOf(
            LyraPlaylist(
                id = WebDavLyraCodec.FAVORITES_PLAYLIST_ID,
                name = WebDavLyraCodec.FAVORITES_PLAYLIST_NAME,
                songs = emptyList(),
                createdAt = WebDavLyraCodec.FAVORITES_PLAYLIST_ID,
                modifiedAt = 0L,
                isDeleted = false,
            ),
        ),
        favoritePlaylists = emptyList(),
        recentPlays = emptyList(),
        recentPlayDeletions = emptyMap(),
        playbackStats = emptyList(),
        playbackStatsClearedAt = 0L,
        playbackStatBuckets = emptyList(),
        playlistSongDeletions = emptyMap(),
        profileDisplayName = "",
        profileAvatarBase64 = "",
        profileUpdatedAt = 0L,
    )

    /**
     * Wipe every locally synced store. Used by the account-change
     * replace/start-fresh choices so the previous account's data cannot
     * leak into the new account.
     */
    fun clearLocalSyncedData(context: Context) {
        MeloXUnifiedFavorites.clearForAccountChange(context)
        MeloXRecentPlayStore.clearForAccountChange(context)
        MeloXFollowedArtistsStore.clearForAccountChange(context)
        MeloXPlaybackStatsStore.clearForAccountChange(context)
        WebDavCloudPlaylistsStore.clearForAccountChange(context)
        clearPassthrough(context)
    }

    // —— Raw passthrough + logical tombstone persistence ——
    // Persisted so backupNow / a later sync on this device re-emits Lyra-only
    // segments even without re-reading the remote first. Cleared on account
    // change so one account's segments never leak into another.

    private const val PassthroughPrefs = "melox_sync_passthrough"
    private const val PassthroughKey = "raw_passthrough"
    private const val LogicalTombstonesKey = "logical_tombstones"
    private const val MaxPassthroughChars = 4_000_000

    @Volatile
    private var passthroughCache: Pair<Int, RawPassthrough?>? = null

    private fun passthroughPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(PassthroughPrefs, Context.MODE_PRIVATE)

    fun loadPassthrough(context: Context): RawPassthrough? {
        val raw = passthroughPrefs(context).getString(PassthroughKey, null)
            ?.takeIf(String::isNotBlank) ?: return null
        val cacheKey = raw.length * 31 + raw.hashCode()
        passthroughCache?.let { (key, value) -> if (key == cacheKey) return value }
        val parsed = runCatching {
            val root = JSONObject(raw)
            fun protoRecords(array: JSONArray?): List<ByteArray> = buildList {
                if (array != null) {
                    for (index in 0 until array.length()) {
                        array.optString(index).takeIf(String::isNotBlank)?.let { text ->
                            add(android.util.Base64.decode(text, android.util.Base64.NO_WRAP))
                        }
                    }
                }
            }
            fun jsonMap(value: JSONObject?): Map<String, String> = buildMap {
                value?.keys()?.forEach { name -> put(name, value.optString(name)) }
            }
            RawPassthrough(
                topProto = protoRecords(root.optJSONArray("topProto")),
                topJson = jsonMap(root.optJSONObject("topJson")),
                nestedProto = buildMap {
                    root.optJSONObject("nestedProto")?.let { nested ->
                        nested.keys().forEach { key ->
                            put(key, protoRecords(nested.optJSONArray(key)))
                        }
                    }
                },
                nestedJson = buildMap {
                    root.optJSONObject("nestedJson")?.let { nested ->
                        nested.keys().forEach { key ->
                            put(key, jsonMap(nested.optJSONObject(key)))
                        }
                    }
                },
            ).takeIf { !it.isEmpty() }
        }.getOrNull()
        passthroughCache = cacheKey to parsed
        return parsed
    }

    fun savePassthrough(context: Context, passthrough: RawPassthrough?) {
        if (passthrough == null || passthrough.isEmpty()) return
        val encoded = runCatching {
            fun protoArray(records: List<ByteArray>) = JSONArray().apply {
                records.forEach {
                    put(android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP))
                }
            }
            fun jsonObject(map: Map<String, String>) = JSONObject().apply {
                map.forEach { (name, text) -> put(name, text) }
            }
            JSONObject()
                .put("topProto", protoArray(passthrough.topProto))
                .put("topJson", jsonObject(passthrough.topJson))
                .put(
                    "nestedProto",
                    JSONObject().apply {
                        passthrough.nestedProto.forEach { (key, records) ->
                            put(key, protoArray(records))
                        }
                    },
                )
                .put(
                    "nestedJson",
                    JSONObject().apply {
                        passthrough.nestedJson.forEach { (key, fields) ->
                            put(key, jsonObject(fields))
                        }
                    },
                )
                .toString()
        }.getOrNull() ?: return
        // Oversized segments (huge syncLog) stay in-memory for this sync's
        // rewrite; persisting them would bloat prefs and slow every read.
        if (encoded.length > MaxPassthroughChars) return
        passthroughPrefs(context).edit().putString(PassthroughKey, encoded).apply()
        passthroughCache = (encoded.length * 31 + encoded.hashCode()) to passthrough
    }

    fun loadLogicalTombstones(context: Context): List<LogicalTombstone> {
        val raw = passthroughPrefs(context).getString(LogicalTombstonesKey, null)
            ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val value = array.optJSONObject(index) ?: continue
                val logicalKey = value.optJsonString("logicalKey") ?: continue
                add(
                    LogicalTombstone(
                        playlistId = value.optLong("playlistId", 0L),
                        logicalKey = logicalKey,
                        deletedAt = value.optLong("deletedAt", 0L),
                        stableKey = value.optJsonString("stableKey").orEmpty(),
                    ),
                )
            }
        }
    }

    fun saveLogicalTombstones(context: Context, tombstones: List<LogicalTombstone>) {
        val array = JSONArray()
        tombstones.forEach { tomb ->
            array.put(
                JSONObject()
                    .put("playlistId", tomb.playlistId)
                    .put("logicalKey", tomb.logicalKey)
                    .put("deletedAt", tomb.deletedAt)
                    .put("stableKey", tomb.stableKey),
            )
        }
        passthroughPrefs(context).edit()
            .putString(LogicalTombstonesKey, array.toString()).apply()
    }

    fun clearPassthrough(context: Context) {
        passthroughPrefs(context).edit()
            .remove(PassthroughKey)
            .remove(LogicalTombstonesKey)
            .apply()
        passthroughCache = null
    }

    /**
     * Local snapshot carrying the remote's unknown segments + logical
     * tombstones (backupNow overwrite must not zero Lyra-only data).
     */
    fun carryRemotePassthrough(local: LyraSyncData, remote: LyraSyncData): LyraSyncData {
        val logical = LinkedHashMap<Pair<Long, String>, LogicalTombstone>()
        (local.logicalTombstones + remote.logicalTombstones).forEach { tomb ->
            val key = tomb.playlistId to tomb.logicalKey
            val existing = logical[key]
            if (existing == null || tomb.deletedAt > existing.deletedAt) {
                logical[key] = tomb
            }
        }
        return local.copy(
            passthrough = mergePassthrough(local.passthrough, remote.passthrough),
            logicalTombstones = logical.values.toList(),
        )
    }

    /** Encode in the remote's existing format so raw segments survive. */
    fun encodeForRemote(data: LyraSyncData, remoteIsJson: Boolean): ByteArray =
        if (remoteIsJson) {
            encode(data)
        } else {
            WebDavLyraProto.encodeGzip(
                WebDavLyraProto.fromInternal(data),
                data.passthrough,
                data.logicalTombstones,
            )
        }

}
