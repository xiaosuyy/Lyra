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
            // Records scanned before unsupported formats were excluded at
            // scan time must not surface (or hide a playable copy via dedupe).
            !LocalAudioFormats.isUnsupported(record.displayName, record.mimeType) &&
                (normalized.isBlank() ||
                    listOf(record.title, record.displayName, record.artist, record.album)
                        .any { it.lowercase().contains(normalized) })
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

    /** Permission-loss recovery guidance for the UI, when the last scan failed. */
    fun scanGuidance(): LocalMusicRepository.ScanGuidance? = repository.scanGuidance()

    override suspend fun resolvePlayback(track: MusicTrack, quality: AudioQualityTier): PlaybackResolution {
        val record = repository.track(track.id.value)
        val metadata = track.providerMetadata as? ProviderTrackMetadata.Local
            ?: record?.let {
                ProviderTrackMetadata.Local(it.contentUri, it.fileKey, it.cueStartMs, it.cueEndMs)
            }
            ?: return PlaybackResolution.Unavailable("本地歌曲记录不存在")
        if (metadata.contentUri.isBlank()) return PlaybackResolution.Unavailable("本地歌曲 URI 为空")
        if (record != null &&
            LocalAudioFormats.isUnsupported(record.displayName, record.mimeType)
        ) {
            return PlaybackResolution.Unavailable(
                "本地格式 ${LocalAudioFormats.extensionOf(record.displayName).uppercase()} " +
                    "暂不支持解码（APE/WMA/DSF 等），请转换为 FLAC/MP3 后重新扫描",
            )
        }
        if (!canRead(metadata.contentUri)) {
            repository.recordScanFailure()
            return PlaybackResolution.Unavailable(
                LocalMusicRepository.DEFAULT_SCAN_GUIDANCE,
            )
        }
        // Actual quality from the file's own metadata, never the requested
        // tier echoed back. Probe on demand when the record lacks facts.
        val probed = if (record?.bitrateBps == null && record?.sampleRateHz == null ||
            record?.codec == null || record?.codec == "m4a" || record?.codec == "aac"
        ) {
            probeFileMetadata(metadata.contentUri)
        } else {
            null
        }
        // Extractor-probed codec wins over a stored container guess so
        // ALAC is labelled ALAC (lossless), not AAC.
        val codec = probed?.codec?.takeIf { it == "alac" }
            ?: record?.codec ?: probed?.codec
            ?: LocalAudioFormats.codecOf(record?.displayName.orEmpty(), record?.mimeType)
        val bitrate = record?.bitrateBps ?: probed?.bitrateBps
        val sampleRate = record?.sampleRateHz ?: probed?.sampleRateHz
        return PlaybackResolution.Playable(
            url = metadata.contentUri,
            requestedQuality = quality,
            actualQuality = LocalAudioFormats.actualQuality(codec, bitrate, sampleRate),
            bitrate = bitrate,
            format = codec,
            clipStartMs = metadata.cueStartMs ?: record?.cueStartMs,
            clipEndMs = metadata.cueEndMs ?: record?.cueEndMs,
        )
    }

    private fun canRead(contentUri: String): Boolean {
        val uri = runCatching { android.net.Uri.parse(contentUri) }.getOrNull() ?: return false
        if (uri.scheme == "file") {
            return uri.path?.let { java.io.File(it).canRead() } ?: false
        }
        return runCatching {
            appContext.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
        }.getOrDefault(false)
    }

    private data class ProbedMetadata(
        val bitrateBps: Int?,
        val sampleRateHz: Int?,
        val codec: String?,
    )

    private fun probeFileMetadata(contentUri: String): ProbedMetadata? {
        val uri = runCatching { android.net.Uri.parse(contentUri) }.getOrNull() ?: return null
        val retriever = android.media.MediaMetadataRetriever()
        return runCatching {
            retriever.setDataSource(appContext, uri)
            ProbedMetadata(
                bitrateBps = retriever
                    .extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_BITRATE)
                    ?.toIntOrNull()?.takeIf { it > 0 },
                sampleRateHz = retriever
                    .extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)
                    ?.toIntOrNull()?.takeIf { it > 0 },
                codec = LocalAudioFormats.codecOf(
                    "",
                    extractorAudioMime(uri)
                        ?: retriever.extractMetadata(
                            android.media.MediaMetadataRetriever.METADATA_KEY_MIMETYPE,
                        ),
                ),
            )
        }.getOrNull().also { runCatching { retriever.release() } }
    }

    private fun extractorAudioMime(uri: android.net.Uri): String? {
        val extractor = android.media.MediaExtractor()
        return runCatching {
            extractor.setDataSource(appContext, uri, null)
            (0 until extractor.trackCount).firstNotNullOfOrNull { index ->
                extractor.getTrackFormat(index)
                    .getString(android.media.MediaFormat.KEY_MIME)
                    ?.takeIf { it.startsWith("audio/") }
            }
        }.getOrNull().also { runCatching { extractor.release() } }
    }

    override suspend fun setFavorite(track: MusicTrack, favorite: Boolean) {
        repository.setFavorite(track.id.value, favorite)
    }

    override suspend fun lyrics(track: MusicTrack): LyricsDocument {
        val local = repository.track(track.id.value) ?: return LyricsDocument(emptyList())
        local.cachedLyrics?.takeIf { it.lines.isNotEmpty() }?.let { return it }
        // Embedded lyrics (ID3 USLT / Vorbis LYRICS) before any network
        // recognition: the file's own words win and work offline.
        val embedded = runCatching {
            val uri = android.net.Uri.parse(local.contentUri)
            appContext.contentResolver.openInputStream(uri)?.use {
                LocalEmbeddedLyrics.read(it)
            }
        }.getOrNull()
        if (embedded != null && embedded.lines.isNotEmpty()) {
            repository.updateLyrics(track.id.value, embedded)
            return embedded
        }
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
                trackCount = repository.resolvableTrackCount(playlist),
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
                ?: playlist.trackSnapshots[key]?.takeIf { snapshot ->
                    // Bare-key snapshots must prove their identity; a snapshot
                    // stored under a bare value belongs to exactly that track.
                    localPlaylistTrackKey(snapshot.id) == key || snapshot.id.value == key
                }
                ?: parsed?.let { playlist.trackSnapshots[it.value] }
                    ?.takeIf { it.id == parsed }
                ?: recover(key)
        }
    }

    override suspend fun addTrackToPlaylist(track: MusicTrack, playlist: MusicPlaylistSummary) {
        if (isUnifiedFavorites(playlist)) {
            MeloXUnifiedFavorites.setFavorite(appContext, track, true)
            return
        }
        // Fail cleanly instead of resurrecting a deleted/missing playlist as
        // a partial shell with only this track.
        if (!repository.addTrackToPlaylist(playlist.id.value, track)) {
            throw IllegalStateException("歌单不存在或已被删除")
        }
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
            MeloXUnifiedFavorites.setFavorite(appContext, track, false)
            return
        }
        repository.playlists().firstOrNull { it.id == playlist.id.value }?.let {
            // Bare legacy keys are matched through their snapshot identity,
            // never by raw value across sources.
            val bareKeys = it.trackSnapshots.filterValues { snap -> snap.id == track.id }.keys
            fun matches(key: String) = localPlaylistKeyMatches(key, track.id) || key in bareKeys
            repository.savePlaylist(it.copy(
                trackKeys = it.trackKeys.filterNot(::matches),
                trackSnapshots = it.trackSnapshots.filterKeys { key -> !matches(key) },
                trackAddedAt = it.trackAddedAt.filterKeys { key -> !matches(key) },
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
            val bareKeys = it.trackSnapshots.filterValues { snap -> snap.id == track.id }.keys
            fun matches(key: String) = localPlaylistKeyMatches(key, track.id) || key in bareKeys
            // Reordering a track that is not in the playlist is a no-op,
            // never an insertion of a ghost entry.
            if (it.trackKeys.none(::matches)) return@let
            val keys = it.trackKeys.filterNot(::matches).toMutableList()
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

    /** Playable lossless > bitrate; unsupported formats always lose. */
    private fun localQualityScore(record: LocalTrackRecord): Long =
        LocalAudioFormats.dedupeScore(record)

    private fun LocalTrackRecord.toMusicTrack(): MusicTrack = MusicTrack(
        id = MusicResourceId(MusicSource.Local, fileKey),
        title = recognizedTitle ?: title.ifBlank { displayName },
        artists = listOf(MusicArtistRef(name = recognizedArtist ?: artist.ifBlank { "未知歌手" })),
        album = (recognizedAlbum ?: album).takeIf(String::isNotBlank)?.let {
            MusicAlbumRef(name = it, artworkUrl = recognizedArtworkUrl ?: artworkUri ?: folderArtworkUri)
        },
        artworkUrl = recognizedArtworkUrl ?: artworkUri ?: folderArtworkUri,
        durationMs = durationMs.takeIf { it > 0L },
        availability = com.lladlam.melox.core.music.model.TrackAvailability.Playable,
        providerMetadata = ProviderTrackMetadata.Local(
            contentUri = contentUri,
            fileKey = fileKey,
            cueStartMs = cueStartMs,
            cueEndMs = cueEndMs,
        ),
        bestQuality = LocalAudioFormats.actualQuality(
            codec ?: LocalAudioFormats.codecOf(displayName, mimeType),
            bitrateBps,
            sampleRateHz,
        ),
        bestBitrate = bitrateBps,
    )
}
