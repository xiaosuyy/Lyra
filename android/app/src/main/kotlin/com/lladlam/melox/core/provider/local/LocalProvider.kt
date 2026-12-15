package com.lladlam.melox.core.provider.local

import android.content.Context
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicAlbumRef
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.PlaybackResolution
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import com.lladlam.melox.core.music.provider.MeloXUnifiedFavorites
import com.lladlam.melox.core.music.provider.MusicCapability
import com.lladlam.melox.core.music.provider.MusicProvider
import com.lladlam.melox.core.music.provider.LocalAggregationCapability
import com.lladlam.melox.core.music.provider.PlaybackCapability
import com.lladlam.melox.core.music.provider.SearchCapability
import com.lladlam.melox.core.music.provider.FavoriteCapability
import com.lladlam.melox.core.music.provider.PlaylistCapability
import com.lladlam.melox.core.music.provider.PlaylistWriteCapability
import com.lladlam.melox.core.music.provider.PlaylistSyncCapability
import com.lladlam.melox.core.music.provider.LyricsCapability
import com.lladlam.melox.core.lyrics.AmlldbLyricsClient
import com.lladlam.melox.core.lyrics.LyricsDocument
import com.lladlam.melox.core.music.model.MusicPlaylistDetail
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.TrackDedupe
import com.lladlam.melox.playback.MeloXRecentPlayStore
import java.util.UUID

class LocalProvider(context: Context) : MusicProvider, SearchCapability, PlaybackCapability,
    LocalAggregationCapability, FavoriteCapability, PlaylistCapability, PlaylistWriteCapability, PlaylistSyncCapability, LyricsCapability {
    private val repository = LocalMusicRepository(context)
    private val appContext = context.applicationContext
    private val isUnifiedFavorites: (MusicPlaylistSummary) -> Boolean = { playlist ->
        playlist.id.sourceId.builtIn == MusicSource.Local && playlist.id.value == MeloXUnifiedFavorites.PlaylistId
    }

    override val source: MusicSource = MusicSource.Local
    override val displayName: String = source.displayName
    override val capabilities: Set<MusicCapability> = setOf(
        MusicCapability.Search,
        MusicCapability.Playback,
        MusicCapability.Library,
        MusicCapability.Playlists,
        MusicCapability.PlaylistWrite,
        MusicCapability.Favorites,
        MusicCapability.Lyrics,
    )

    override suspend fun searchSongs(query: String, page: Int, pageSize: Int): MusicPage<MusicTrack> {
        val normalized = query.trim().lowercase()
        val all = dedupeRecords(repository.tracks().filter { record ->
            normalized.isBlank() || listOf(record.title, record.displayName, record.artist, record.album)
                .any { it.lowercase().contains(normalized) }
        })
        val safePage = page.coerceAtLeast(1)
        val safeSize = pageSize.coerceAtLeast(1)
        val from = ((safePage - 1) * safeSize).coerceAtMost(all.size)
        return MusicPage(
            items = all.drop(from).take(safeSize).map { it.toMusicTrack() },
            page = safePage,
            pageSize = safeSize,
            total = all.size.toLong(),
        )
    }

    override suspend fun aggregationTracks(page: Int, pageSize: Int): MusicPage<MusicTrack> =
        searchSongs("", page, pageSize)

    override suspend fun resolvePlayback(track: MusicTrack, quality: AudioQualityTier): PlaybackResolution {
        val metadata = track.providerMetadata as? ProviderTrackMetadata.Local
            ?: repository.track(track.id.value)?.let { ProviderTrackMetadata.Local(it.contentUri, it.fileKey) }
            ?: return PlaybackResolution.Unavailable("本地歌曲记录不存在")
        if (metadata.contentUri.isBlank()) return PlaybackResolution.Unavailable("本地歌曲 URI 为空")
        return PlaybackResolution.Playable(
            url = metadata.contentUri,
            requestedQuality = quality,
            actualQuality = quality,
        )
    }

    override suspend fun setFavorite(track: MusicTrack, favorite: Boolean) {
        repository.setFavorite(track.id.value, favorite)
    }

    override suspend fun lyrics(track: MusicTrack): LyricsDocument {
        val local = repository.track(track.id.value) ?: return LyricsDocument(emptyList())
        local.cachedLyrics?.let { return it }
        val id = local.recognizedNeteaseId
            ?: return LyricsDocument(emptyList())
        return AmlldbLyricsClient().lyrics(id).also { document ->
            if (document.lines.isNotEmpty()) repository.updateLyrics(track.id.value, document)
        }
    }

    override suspend fun writablePlaylists(page: Int, pageSize: Int): MusicPage<MusicPlaylistSummary> {
        val safePage = page.coerceAtLeast(1)
        val safeSize = pageSize.coerceAtLeast(1)
        val all = repository.playlists().map { playlist ->
            MusicPlaylistSummary(
                id = MusicResourceId(source, playlist.id),
                title = playlist.name,
                trackCount = playlist.trackKeys.size,
            )
        }
        val from = ((safePage - 1) * safeSize).coerceAtMost(all.size)
        return MusicPage(all.drop(from).take(safeSize), safePage, safeSize, all.size.toLong())
    }

    override suspend fun playlistDetail(
        playlist: MusicPlaylistSummary,
        page: Int,
        pageSize: Int,
    ): MusicPlaylistDetail {
        if (isUnifiedFavorites(playlist)) {
            val tracks = MeloXUnifiedFavorites.tracks(appContext)
            return MusicPlaylistDetail(
                playlist.copy(trackCount = tracks.size),
                tracks,
                tracks.size.toLong(),
            )
        }
        val local = repository.playlists().firstOrNull { it.id == playlist.id.value }
        val tracks = local?.let { resolvedPlaylistTracks(it) }.orEmpty()
        return MusicPlaylistDetail(playlist.copy(trackCount = tracks.size), tracks, tracks.size.toLong())
    }

    /** 自建歌单曲目：本地曲库记录优先，其次跨源快照，最后兜底恢复旧版遗留的在线歌曲 key。 */
    fun resolvedPlaylistTracks(playlist: LocalPlaylist): List<MusicTrack> {
        val localByKey = repository.tracks().associateBy { it.fileKey }
        var recovered: Map<String, MusicTrack>? = null
        fun recover(key: String): MusicTrack? {
            val parsed = parseLocalPlaylistTrackKey(key)
            val map = recovered ?: buildMap {
                MeloXRecentPlayStore.entries(appContext).forEach { entry ->
                    val track = entry.toMusicTrack() ?: return@forEach
                    // 全键优先；裸 value 只作旧数据兜底，先到先得不覆盖。
                    if (localPlaylistTrackKey(track.id) !in this) put(localPlaylistTrackKey(track.id), track)
                    if (track.id.value !in this) put(track.id.value, track)
                }
                MeloXUnifiedFavorites.tracks(appContext).forEach { track ->
                    if (localPlaylistTrackKey(track.id) !in this) put(localPlaylistTrackKey(track.id), track)
                    if (track.id.value !in this) put(track.id.value, track)
                }
            }.also { recovered = it }
            map[key]?.let { return it }
            if (parsed != null) {
                // 新键带 source：恢复不到就按该 source 建占位，不能错认成网易云。
                val numeric = parsed.value.toLongOrNull()?.takeIf { it > 0L }
                return MusicTrack(
                    id = parsed,
                    title = "未知歌曲",
                    artists = listOf(MusicArtistRef(name = "未知歌手")),
                    providerMetadata = if (parsed.sourceId.builtIn == MusicSource.Netease && numeric != null) {
                        ProviderTrackMetadata.Netease(numeric)
                    } else {
                        ProviderTrackMetadata.Empty
                    },
                )
            }
            return key.toLongOrNull()?.takeIf { it > 0L }?.let { id ->
                MusicTrack(
                    id = MusicResourceId(MusicSource.Netease, key),
                    title = "未知歌曲",
                    artists = listOf(MusicArtistRef(name = "未知歌手")),
                    providerMetadata = ProviderTrackMetadata.Netease(id),
                )
            }
        }
        return playlist.trackKeys.mapNotNull { key ->
            val parsed = parseLocalPlaylistTrackKey(key)
            // 本地文件：新键 local:fileKey 取 value 查曲库，旧裸键直接查。
            val localRecord = when {
                parsed == null -> localByKey[key]
                parsed.sourceId.builtIn == MusicSource.Local -> localByKey[parsed.value]
                else -> null
            }
            localRecord?.toMusicTrack()
                ?: playlist.trackSnapshots[key]
                ?: parsed?.let { playlist.trackSnapshots[it.value] }
                ?: recover(key)
        }
    }

    override suspend fun addTrackToPlaylist(track: MusicTrack, playlist: MusicPlaylistSummary) {
        if (isUnifiedFavorites(playlist)) {
            MeloXUnifiedFavorites.set(appContext, track, true)
            return
        }
        val current = repository.playlists().firstOrNull { it.id == playlist.id.value }
            ?: LocalPlaylist(playlist.id.value, playlist.title)
        val trackKey = localPlaylistTrackKey(track.id)
        repository.savePlaylist(
            current.copy(
                // 新键带 source；旧裸键若指向同一首歌，先移除避免一首歌两条。
                trackKeys = current.trackKeys.filterNot { localPlaylistKeyMatches(it, track.id) } + trackKey,
                // 记录重加时间：晚于删除墓碑的歌会复活（同步语义），并清掉本机墓碑。
                trackAddedAt = current.trackAddedAt.filterKeys { !localPlaylistKeyMatches(it, track.id) } +
                    (trackKey to System.currentTimeMillis()),
                trackSnapshots = current.trackSnapshots.filterKeys { !localPlaylistKeyMatches(it, track.id) } +
                    (trackKey to track),
            ),
        )
        repository.clearPlaylistSongTombstone(playlist.id.value, trackKey)
        repository.clearPlaylistSongTombstone(playlist.id.value, track.id.value)
    }

    override suspend fun createPlaylist(name: String): MusicPlaylistSummary {
        val playlist = LocalPlaylist(UUID.randomUUID().toString(), name.ifBlank { "本地歌单" })
        repository.savePlaylist(playlist)
        return MusicPlaylistSummary(MusicResourceId(source, playlist.id), playlist.name, trackCount = 0)
    }

    override val canDeletePlaylists = true

    override suspend fun deletePlaylist(playlist: MusicPlaylistSummary) {
        if (isUnifiedFavorites(playlist)) return
        repository.removePlaylist(playlist.id.value)
    }

    override suspend fun renamePlaylist(playlist: MusicPlaylistSummary, name: String) {
        if (isUnifiedFavorites(playlist)) return
        repository.playlists().firstOrNull { it.id == playlist.id.value }?.let {
            repository.savePlaylist(it.copy(name = name.ifBlank { it.name }))
        }
    }

    override suspend fun removeTrackFromPlaylist(track: MusicTrack, playlist: MusicPlaylistSummary) {
        if (isUnifiedFavorites(playlist)) {
            MeloXUnifiedFavorites.set(appContext, track, false)
            return
        }
        repository.playlists().firstOrNull { it.id == playlist.id.value }?.let {
            repository.savePlaylist(it.copy(
                // 只删这首歌（source+value 全等；旧裸键按 value 兼容），
                // 不再误删其他音源同 value 的歌。
                trackKeys = it.trackKeys.filterNot { key -> localPlaylistKeyMatches(key, track.id) },
                trackSnapshots = it.trackSnapshots.filterKeys { key -> !localPlaylistKeyMatches(key, track.id) },
                trackAddedAt = it.trackAddedAt.filterKeys { key -> !localPlaylistKeyMatches(key, track.id) },
            ))
            // 记歌单内删歌墓碑：同步后另一台设备不把这首歌加回来。
            // （reorderPlaylistTrack 同样走 filterNot 但立即重加同 key，不能记。）
            repository.recordPlaylistSongTombstone(it.id, localPlaylistTrackKey(track.id))
        }
    }

    override suspend fun reorderPlaylistTrack(playlist: MusicPlaylistSummary, track: MusicTrack, newIndex: Int) {
        if (isUnifiedFavorites(playlist)) {
            MeloXUnifiedFavorites.reorder(appContext, track, newIndex)
            return
        }
        repository.playlists().firstOrNull { it.id == playlist.id.value }?.let {
            val keys = it.trackKeys.filterNot { key -> localPlaylistKeyMatches(key, track.id) }.toMutableList()
            keys.add(newIndex.coerceIn(0, keys.size), localPlaylistTrackKey(track.id))
            repository.savePlaylist(it.copy(trackKeys = keys))
        }
    }

    /**
     * 本地歌曲去重：同一首歌（标题+歌手+时长桶）只保留一条。
     *
     * 优先保留音质更高的文件（无损格式 > 按 文件大小/时长 估算的码率），
     * 音质相同或都无法判断时保留 [LocalTrackRecord.lastModifiedMs] 更新的文件。
     * 典型场景：同一首歌既有 128k mp3 又有 flac，或同步/重复扫描产生了两条记录。
     */
    private fun dedupeRecords(records: List<LocalTrackRecord>): List<LocalTrackRecord> {
        if (records.size <= 1) return records
        val best = LinkedHashMap<String, LocalTrackRecord>()
        records.forEach { record ->
            val key = TrackDedupe.songKey(
                title = record.recognizedTitle ?: record.title.ifBlank { record.displayName },
                artistText = record.recognizedArtist ?: record.artist,
                durationMs = record.durationMs.takeIf { it > 0L },
            )
            val current = best[key]
            if (current == null) {
                best[key] = record
                return@forEach
            }
            val newScore = localQualityScore(record)
            val oldScore = localQualityScore(current)
            if (newScore > oldScore ||
                (newScore == oldScore && record.lastModifiedMs > current.lastModifiedMs)
            ) {
                best[key] = record
            }
        }
        return best.values.toList()
    }

    /** 无损格式直接给最高分；其余按 8*bytes/ms 估算码率（单位 kbps）。 */
    private fun localQualityScore(record: LocalTrackRecord): Long {
        val descriptor = (record.displayName + " " + record.mimeType.orEmpty()).lowercase()
        val lossless = listOf("flac", "alac", "wav", "aiff", "ape", "dsf", "dff", "wv")
        if (lossless.any { descriptor.contains(it) }) {
            return 100_000_000L + (record.sizeBytes / 1024L)
        }
        if (record.durationMs <= 0L || record.sizeBytes <= 0L) return -1L
        return (record.sizeBytes * 8L) / record.durationMs
    }

    private fun LocalTrackRecord.toMusicTrack(): MusicTrack = MusicTrack(
        id = MusicResourceId(MusicSource.Local, fileKey),
        title = recognizedTitle ?: title.ifBlank { displayName },
        artists = listOf(MusicArtistRef(name = recognizedArtist ?: artist.ifBlank { "未知歌手" })),
        album = (recognizedAlbum ?: album).takeIf(String::isNotBlank)?.let { MusicAlbumRef(name = it, artworkUrl = recognizedArtworkUrl ?: artworkUri) },
        artworkUrl = recognizedArtworkUrl ?: artworkUri,
        durationMs = durationMs.takeIf { it > 0L },
        availability = com.lladlam.melox.core.music.model.TrackAvailability.Playable,
        providerMetadata = ProviderTrackMetadata.Local(contentUri = contentUri, fileKey = fileKey),
    )
}
