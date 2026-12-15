package com.lladlam.melox.core.music.provider

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.library.NeteaseLibraryClient
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MeloXTrackJson
import com.lladlam.melox.core.music.model.MusicAlbumRef
import com.lladlam.melox.core.music.model.TrackDedupe
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import com.lladlam.melox.core.music.model.TrackAvailability
import com.lladlam.melox.core.music.model.rank
import com.lladlam.melox.core.network.NeteaseSearchClient
import com.lladlam.melox.core.provider.local.LocalMusicRepository
import com.lladlam.melox.core.sync.webdav.WebDavLyraCodec
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * App-owned "我喜欢" playlist. It is intentionally independent of every
 * provider account: an item can be added from any source and is persisted with
 * its full [MusicTrack] metadata so playback still works after a restart.
 */
object MeloXUnifiedFavorites {
    const val PlaylistId = "melox_unified_favorites"
    /** Stable negative id used by the legacy Library UI, which keys rows by Long. */
    const val LegacyPlaylistId: Long = -0x4D454C4F58L

    private const val PreferencesName = "melox_unified_favorites"
    private const val KeyEnabled = "enabled"
    private const val KeyInitialized = "initialized"
    private const val KeyTracks = "tracks"
    private const val KeyTracksCorruptBackup = "tracks_corrupt_backup"
    private const val KeyTombstones = "deleted_keys"
    private const val KeyLyraTombstones = "deleted_lyra_keys"
    private const val KeyAddedAt = "added_keys"
    private const val KeyLyraAddedAt = "added_lyra_keys"
    private const val DurationToleranceMs = 10_000L
    private const val PageSize = 100

    private val revisionState = mutableIntStateOf(0)
    private val writeLock = Any()
    private val snapshotCache = java.util.WeakHashMap<Context, FavoriteSnapshot>()

    private data class FavoriteSnapshot(
        val raw: String,
        val tracks: List<MusicTrack>,
        val index: FavoriteTrackIndex,
    )

    /** Observable for Compose screens that need to refresh their copy. */
    val revision: Int get() = revisionState.intValue

    data class Failure(val source: MusicSource, val message: String)
    data class Report(val total: Int, val failures: List<Failure>)

    /**
     * 统一收藏（本地「我喜欢」）是否启用。
     *
     * ⚠ 2026-11-29：老安装 / WebDAV 同步可能已经往 `tracks` 里写了收藏，却从来没有
     * 写过 `initialized` / `enabled` 标记。此前 `enabled=false` 会让播放详情的
     * 「喜欢」按钮对 QQ 等音源直接 `return`（只有网易云会走网络收藏），用户看到
     * 的就是「点了喜欢，音乐库 → 我喜欢里没有」。这里做一次惰性迁移：没有
     * initialized 标记时视为已初始化并默认启用；用户显式关过（有 KeyEnabled=false）
     * 则保持关闭，不打扰其选择。
     */
    fun enabled(context: Context): Boolean {
        val preferences = prefs(context)
        if (!preferences.getBoolean(KeyInitialized, false)) {
            preferences.edit()
                .putBoolean(KeyInitialized, true)
                .putBoolean(KeyEnabled, true)
                .apply()
        }
        return preferences.getBoolean(KeyEnabled, true)
    }

    fun initialized(context: Context): Boolean =
        prefs(context).getBoolean(KeyInitialized, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        if (enabled && !initialized(context)) return
        prefs(context).edit().putBoolean(KeyEnabled, enabled).apply()
        bumpRevision()
    }

    fun playlistSummary(context: Context): MusicPlaylistSummary? {
        if (!enabled(context)) return null
        val tracks = tracks(context)
        return MusicPlaylistSummary(
            id = MusicResourceId(MusicSource.Local, PlaylistId),
            title = "我喜欢",
            artworkUrl = tracks.firstNotNullOfOrNull { it.artworkUrl?.takeIf(String::isNotBlank) },
            creatorName = "Lyra",
            description = "Lyra本地收藏，不依赖任何音源账号",
            trackCount = tracks.size,
            isEditable = false,
        )
    }

    fun tracks(context: Context): List<MusicTrack> = readTracks(context)

    fun contains(context: Context, track: MusicTrack): Boolean =
        readSnapshot(context).index.contains(track)

    /** Toggles one logical song and returns its new favorite state. */
    fun toggle(context: Context, track: MusicTrack): Boolean = synchronized(writeLock) {
        val favorite = !contains(context, track)
        set(context, track, favorite)
        favorite
    }

    fun set(context: Context, track: MusicTrack, favorite: Boolean) = synchronized(writeLock) {
        val current = readTracks(context)
        val updated = if (favorite) {
            val index = current.indexOfFirst { sameSong(it, track) }
            if (index < 0) {
                current + track
            } else {
                current.toMutableList().also { list ->
                    // A later add from another source is an explicit choice:
                    // keep that source, but never downgrade an existing higher
                    // quality copy of the same logical song.
                    val keepExisting = track.id.sourceId != list[index].id.sourceId &&
                        qualityRank(track) < qualityRank(list[index])
                    // Keep the existing higher-quality source intact. Copying only
                    // display fields would pair a new title/art with stale quality.
                    if (!keepExisting) list[index] = track
                }
            }
        } else {
            current.filterNot { sameSong(it, track) }
        }
        if (!favorite) recordTombstone(context, track)
        else {
            clearTombstone(context, track)
            recordAdded(context, track)
        }
        writeTracks(context, updated, removed = current.map { it.id }.toSet() - updated.map { it.id }.toSet())
        // 本地收藏变更后安排一次近实时 WebDAV 同步（15s 去抖；未配置/未开自动同步时
        // 该调用直接返回）。否则点「喜欢」后云端要等最多 6 小时的前台自动同步。
        runCatching {
            com.lladlam.melox.core.sync.webdav.WebDavSyncManager.get(context).scheduleQuickSync()
        }
        Unit
    }

    fun remove(context: Context, track: MusicTrack) = set(context, track, false)

    /** WebDAV 恢复：把远端收藏一次性并入本地（按歌曲身份去重，单次落盘）。 */
    fun merge(context: Context, incoming: List<MusicTrack>) = synchronized(writeLock) {
        if (incoming.isEmpty()) return@synchronized
        val current = readTracks(context)
        val additions = incoming.filter { candidate -> current.none { sameSong(it, candidate) } }
        if (additions.isNotEmpty()) {
            writeTracks(context, current + additions)
            val added = readAddedAt(context).toMutableMap()
            val now = System.currentTimeMillis()
            additions.forEach { added[identityKeyOf(it)] = now }
            writeAddedAt(context, added)
        }
    }

    /** 每首歌最近一次被加入喜欢的时间（毫秒），用于和删除墓碑比较。 */
    fun addedAt(context: Context): Map<String, Long> = readAddedAt(context)

    /** 同步用的删除墓碑（内部身份 key → 删除时间毫秒）。 */
    fun tombstones(context: Context): Map<String, Long> = readTombstones(context)

    /**
     * Lyra 身份的删除墓碑（stableKey → deletedAt），写 WebDAV 快照的
     * playlistSongDeletions（歌单 id=-1001）用。与内部墓碑同刻：取消收藏时双写。
     */
    fun lyraTombstones(context: Context): Map<String, Long> {
        val raw = prefs(context).getString(KeyLyraTombstones, null) ?: return emptyMap()
        val value = runCatching { org.json.JSONObject(raw) }.getOrNull() ?: return emptyMap()
        return buildMap {
            value.keys().forEach { key -> put(key, value.optLong(key)) }
        }
    }

    fun restoreLyraTombstones(context: Context, incoming: Map<String, Long>) {
        if (incoming.isEmpty()) return
        val merged = lyraTombstones(context).toMutableMap()
        incoming.forEach { (key, at) -> merged[key] = maxOf(merged[key] ?: 0L, at) }
        writeLyraTombstones(context, merged)
    }

    private fun writeLyraTombstones(context: Context, tombstones: Map<String, Long>) {
        val value = org.json.JSONObject()
        tombstones.forEach { (key, at) -> value.put(key, at) }
        prefs(context).edit().putString(KeyLyraTombstones, value.toString()).apply()
    }

    fun restoreTombstones(context: Context, incoming: Map<String, Long>) {
        if (incoming.isEmpty()) return
        val merged = readTombstones(context).toMutableMap()
        incoming.forEach { (key, at) -> merged[key] = maxOf(merged[key] ?: 0L, at) }
        writeTombstones(context, merged)
    }

    /** 合并后的收藏直接落盘（含跨设备删除墓碑），并清掉对应墓碑。 */
    fun replaceForSync(
        context: Context,
        tracks: List<MusicTrack>,
        tombstonedKeys: Set<String>,
        addedAt: Map<String, Long> = emptyMap(),
    ) = synchronized(writeLock) {
            val current = readTracks(context)
            val retainedIds = tracks.map { it.id }.toSet()
            // 本地文件等不可同步的收藏不进 WebDAV 快照，同步落地时必须保留，
            // 否则收藏的本地歌同步一次被清一次。被墓碑明确删除的除外。
            val preserved = current.filter { track ->
                track.id !in retainedIds &&
                    identityKeyOf(track) !in tombstonedKeys &&
                    (track.id.sourceId.builtIn == MusicSource.Local ||
                        WebDavLyraCodec.stableKeyOf(track) == null)
            }
            val effectiveTracks = tracks + preserved
            // Tombstoned keys must also drop the stored record, otherwise
            // mergeFavoriteRecords would keep custom-provider copies alive.
            val removed = (current.map { it.id }.toSet() - effectiveTracks.map { it.id }.toSet()) +
                current.filter { identityKeyOf(it) in tombstonedKeys }.map { it.id }
            writeTracks(context, effectiveTracks, removed = removed)
            if (tombstonedKeys.isNotEmpty() || tracks.isNotEmpty()) {
                val tombstones = readTombstones(context).toMutableMap()
                tracks.forEach { tombstones.remove(identityKeyOf(it)) }
                tombstonedKeys.forEach { tombstones.putIfAbsent(it, System.currentTimeMillis()) }
                writeTombstones(context, tombstones)
            }
            val mergedAdded = readAddedAt(context).toMutableMap()
            addedAt.forEach { (key, at) -> mergedAdded[key] = maxOf(mergedAdded[key] ?: 0L, at) }
            val presentKeys = effectiveTracks.mapTo(HashSet()) { identityKeyOf(it) }
            mergedAdded.keys.retainAll { it in presentKeys }
            writeAddedAt(context, mergedAdded)
        }

    private fun identityKeyOf(track: MusicTrack): String = TrackAggregation.keyOf(track).toString()

    private fun recordTombstone(context: Context, track: MusicTrack) {
        val key = identityKeyOf(track)
        val tombstones = readTombstones(context).toMutableMap()
        tombstones[key] = System.currentTimeMillis()
        writeTombstones(context, tombstones)
        // Lyra 身份墓碑双写：取消收藏需要以 Lyra stableKey 的形式进快照
        // （歌单 -1001 的 playlistSongDeletions），否则另一台 Lyra 不会删。
        WebDavLyraCodec.stableKeyOf(track)?.let { lyraKey ->
            val lyra = lyraTombstones(context).toMutableMap()
            lyra[lyraKey] = System.currentTimeMillis()
            writeLyraTombstones(context, lyra)
        }
        val added = readAddedAt(context)
        if (key in added) writeAddedAt(context, added - key)
        val lyraAddedAt = readLyraAddedAt(context)
        val lyraKeyForAdded = WebDavLyraCodec.stableKeyOf(track)
        if (lyraKeyForAdded != null && lyraKeyForAdded in lyraAddedAt) {
            writeLyraAddedAt(context, lyraAddedAt - lyraKeyForAdded)
        }
    }

    private fun recordAdded(context: Context, track: MusicTrack) {
        val added = readAddedAt(context).toMutableMap()
        added[identityKeyOf(track)] = System.currentTimeMillis()
        writeAddedAt(context, added)
        val lyraKey = WebDavLyraCodec.stableKeyOf(track)
        if (lyraKey != null) {
            val lyraAdded = readLyraAddedAt(context).toMutableMap()
            lyraAdded[lyraKey] = System.currentTimeMillis()
            writeLyraAddedAt(context, lyraAdded)
            // 重加清掉 Lyra 墓碑（重加晚于删除则复活）。
            val lyra = lyraTombstones(context).toMutableMap()
            if (lyra.remove(lyraKey) != null) writeLyraTombstones(context, lyra)
        }
    }

    /** Lyra 身份的加入时间（stableKey → 毫秒），写快照时填 song.addedAt。 */
    fun lyraAddedAt(context: Context): Map<String, Long> = readLyraAddedAt(context)

    fun restoreLyraAddedAt(context: Context, incoming: Map<String, Long>) {
        if (incoming.isEmpty()) return
        val merged = readLyraAddedAt(context).toMutableMap()
        incoming.forEach { (key, at) -> merged[key] = maxOf(merged[key] ?: 0L, at) }
        writeLyraAddedAt(context, merged)
    }

    private fun readLyraAddedAt(context: Context): Map<String, Long> {
        val raw = prefs(context).getString(KeyLyraAddedAt, null) ?: return emptyMap()
        val value = runCatching { org.json.JSONObject(raw) }.getOrNull() ?: return emptyMap()
        return buildMap {
            value.keys().forEach { key -> put(key, value.optLong(key)) }
        }
    }

    private fun writeLyraAddedAt(context: Context, addedAt: Map<String, Long>) {
        val value = org.json.JSONObject()
        addedAt.forEach { (key, at) -> value.put(key, at) }
        prefs(context).edit().putString(KeyLyraAddedAt, value.toString()).apply()
    }

    /**
     * 展示用顺序：**新加入的收藏排在最前面**（按 addedAt 倒序）。
     *
     * `tracks` 本身保持加入顺序（WebDAV 合并/去重依赖这个顺序），展示层用本方法；
     * 没有时间戳的老数据（早期版本/纯远端合并）按原顺序排在后面。
     */
    fun tracksNewestFirst(context: Context): List<MusicTrack> {
        val tracks = readTracks(context)
        if (tracks.size <= 1) return tracks
        val added = readAddedAt(context).toMutableMap()
        runCatching {
            val raw = prefs(context).getString(KeyLyraAddedAt, null) ?: return@runCatching
            val value = org.json.JSONObject(raw)
            value.keys().forEach { key -> if (key !in added) added[key] = value.optLong(key) }
        }
        val sorted = tracks
            .mapIndexed { index, track -> Triple(track, added[identityKeyOf(track)] ?: 0L, index) }
            .sortedWith(compareByDescending<Triple<MusicTrack, Long, Int>> { it.second }.thenBy { it.third })
            .map { it.first }
        // 同一首歌可能来自不同音源/同步记录（title+artist 相同、id 不同）：
        // 只显示一条，优先音质更高的；同音质保留最近加入的那条。
        return TrackDedupe.dedupe(sorted) { track -> added[identityKeyOf(track)] ?: 0L }
    }

    private fun readAddedAt(context: Context): Map<String, Long> {
        val raw = prefs(context).getString(KeyAddedAt, null) ?: return emptyMap()
        val value = runCatching { org.json.JSONObject(raw) }.getOrNull() ?: return emptyMap()
        return buildMap {
            value.keys().forEach { key -> put(key, value.optLong(key)) }
        }
    }

    private fun writeAddedAt(context: Context, added: Map<String, Long>) {
        val value = org.json.JSONObject()
        added.forEach { (key, at) -> value.put(key, at) }
        prefs(context).edit().putString(KeyAddedAt, value.toString()).apply()
    }

    private fun clearTombstone(context: Context, track: MusicTrack) {
        val key = identityKeyOf(track)
        val tombstones = readTombstones(context)
        if (key !in tombstones) return
        writeTombstones(context, tombstones - key)
    }

    private fun readTombstones(context: Context): Map<String, Long> {
        val raw = prefs(context).getString(KeyTombstones, null) ?: return emptyMap()
        val value = runCatching { org.json.JSONObject(raw) }.getOrNull() ?: return emptyMap()
        return buildMap {
            value.keys().forEach { key -> put(key, value.optLong(key)) }
        }
    }

    private fun writeTombstones(context: Context, tombstones: Map<String, Long>) {
        val value = org.json.JSONObject()
        tombstones.forEach { (key, at) -> value.put(key, at) }
        prefs(context).edit().putString(KeyTombstones, value.toString()).apply()
    }

    fun reorder(context: Context, track: MusicTrack, newIndex: Int) = synchronized(writeLock) {
        val current = readTracks(context)
        val index = current.indexOfFirst { sameSong(it, track) }
        if (index < 0) return@synchronized
        val updated = current.toMutableList()
        val item = updated.removeAt(index)
        updated.add(newIndex.coerceIn(0, updated.size), item)
        writeTracks(context, updated)
    }

    /**
     * Creates the playlist and migrates favorites from [sources]. Failures are
     * reported per source; successfully loaded sources are still kept.
     */
    suspend fun initialize(context: Context, sources: Set<MusicSource>): Report {
        val report = withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val existing = readTracks(app)
            val migrated = mutableListOf<MusicTrack>()
            val failures = mutableListOf<Failure>()
            for (source in sources) {
                runCatching { loadFavorites(app, source) }
                    .onSuccess { migrated += it }
                    .onFailure { error ->
                        if (error is CancellationException) throw error
                        failures += Failure(source, error.message ?: "${source.displayName} 收藏读取失败")
                    }
            }
            val merged = TrackAggregation.aggregate(existing + migrated)
                .mapNotNull { it.recommendation?.track }
            writeTracks(app, merged, notify = false)
            val added = readAddedAt(app).toMutableMap()
            val now = System.currentTimeMillis()
            merged.forEach { added[identityKeyOf(it)] = maxOf(added[identityKeyOf(it)] ?: 0L, now) }
            writeAddedAt(app, added)
            prefs(app).edit()
                .putBoolean(KeyInitialized, true)
                .putBoolean(KeyEnabled, true)
                .apply()
            Report(merged.size, failures)
        }
        bumpRevision()
        return report
    }

    fun fromNetease(song: SearchSong): MusicTrack = MusicTrack(
        id = MusicResourceId(MusicSource.Netease, song.id.toString()),
        title = song.name,
        artists = song.artists.split(" / ")
            .map(String::trim)
            .filter(String::isNotBlank)
            .map { MusicArtistRef(name = it) }
            .ifEmpty { listOf(MusicArtistRef(name = "未知歌手")) },
        album = song.album.takeIf(String::isNotBlank)?.let {
            MusicAlbumRef(name = it, artworkUrl = song.artworkUrl)
        },
        artworkUrl = song.artworkUrl,
        durationMs = song.durationMs.takeIf { it > 0L },
        availability = TrackAvailability.Playable,
        providerMetadata = ProviderTrackMetadata.Netease(song.id),
        bestQuality = song.bestQuality,
        bestBitrate = song.bestBitrate,
    )

    private suspend fun loadFavorites(context: Context, source: MusicSource): List<MusicTrack> = when (source) {
        MusicSource.Netease -> loadNeteaseFavorites(context)
        MusicSource.Local -> LocalMusicRepository(context).tracks()
            .filter { it.isFavorite }
            .map(::fromLocal)
        else -> loadProviderFavorites(context, source)
    }

    private suspend fun loadNeteaseFavorites(context: Context): List<MusicTrack> {
        val cookie = NeteaseSessionStore.readCookie(context)
        if (!NeteaseSessionStore.containsMusicU(cookie)) error("请先登录网易云音乐")
        val client = NeteaseLibraryClient(cookieProvider = { cookie })
        val profile = NeteaseSearchClient(cookieProvider = { cookie }).accountProfile()
        val ids = client.likedSongIdsBlocking(profile.userId)
        return ids.chunked(100)
            .flatMap { chunk -> client.songDetailsBlocking(chunk) }
            .map(::fromNetease)
    }

    private suspend fun loadProviderFavorites(context: Context, source: MusicSource): List<MusicTrack> {
        val provider = MeloXMusicProviders.create(context)[source]
            ?: error("${source.displayName} 当前不可用")
        val library = provider as? UserLibraryCapability
            ?: error("${source.displayName} 当前不提供个人音乐库")
        val playlists = provider as? PlaylistCapability
            ?: error("${source.displayName} 当前不提供歌单读取")
        val all = loadAllMusicPages(key = { it.id }) { page ->
            library.userPlaylists(page = page, pageSize = PageSize)
        }
        val liked = all.firstOrNull { isLikedPlaylist(it.title) }
            ?: error("未找到「我喜欢」或「Liked songs」歌单")
        return playlists.loadAllPlaylistTracks(liked, pageSize = 200).tracks
    }

    private fun fromLocal(record: com.lladlam.melox.core.provider.local.LocalTrackRecord): MusicTrack =
        MusicTrack(
            id = MusicResourceId(MusicSource.Local, record.fileKey),
            title = record.recognizedTitle ?: record.title.ifBlank { record.displayName },
            artists = listOf(
                MusicArtistRef(
                    name = record.recognizedArtist ?: record.artist.ifBlank { "未知歌手" },
                ),
            ),
            album = (record.recognizedAlbum ?: record.album)
                .takeIf(String::isNotBlank)
                ?.let { MusicAlbumRef(name = it, artworkUrl = record.recognizedArtworkUrl ?: record.artworkUri) },
            artworkUrl = record.recognizedArtworkUrl ?: record.artworkUri,
            durationMs = record.durationMs.takeIf { it > 0L },
            availability = TrackAvailability.Playable,
            providerMetadata = ProviderTrackMetadata.Local(
                contentUri = record.contentUri,
                fileKey = record.fileKey,
            ),
        )

    private fun isLikedPlaylist(title: String): Boolean {
        val value = title.trim().lowercase()
        return value in setOf(
            "我喜欢",
            "我喜欢的音乐",
            "喜欢的音乐",
            "我的喜欢",
            "我的收藏",
            "liked songs",
            "liked",
            "favorites",
            "favourites",
            "my favorites",
            "favorite songs",
        ) || value.contains("liked songs") || value.contains("我喜欢的音乐")
    }

    private fun sameSong(left: MusicTrack, right: MusicTrack): Boolean {
        if (TrackAggregation.keyOf(left) != TrackAggregation.keyOf(right)) return false
        val leftDuration = left.durationMs?.takeIf { it > 0L }
        val rightDuration = right.durationMs?.takeIf { it > 0L }
        return leftDuration == null || rightDuration == null ||
            abs(leftDuration - rightDuration) <= DurationToleranceMs
    }

    private fun qualityRank(track: MusicTrack): Int =
        (track.bestQuality ?: AudioQualityTier.Standard).rank()

    private fun readTracks(context: Context): List<MusicTrack> = readSnapshot(context).tracks

    private fun readSnapshot(context: Context): FavoriteSnapshot = synchronized(writeLock) {
        val appContext = context.applicationContext
        val raw = prefs(appContext).getString(KeyTracks, null).orEmpty()
        snapshotCache[appContext]?.takeIf { it.raw == raw }?.let { return@synchronized it }
        val array = if (raw.isBlank()) JSONArray() else runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        val tracks = buildList {
            for (index in 0 until array.length()) {
                val value = array.optJSONObject(index) ?: continue
                MeloXTrackJson.decode(value)?.let(::add)
            }
        }
        FavoriteSnapshot(raw, tracks, FavoriteTrackIndex(tracks)).also { snapshotCache[appContext] = it }
    }

    private fun writeTracks(context: Context, tracks: List<MusicTrack>, notify: Boolean = true, removed: Set<MusicResourceId> = emptySet()) {
        synchronized(writeLock) {
            val raw = prefs(context).getString(KeyTracks, null).orEmpty()
            // A corrupt payload must never crash a favorite toggle, and must not be
            // silently destroyed either: keep a recoverable copy before starting over.
            val previous = if (raw.isBlank()) {
                JSONArray()
            } else {
                runCatching { JSONArray(raw) }.getOrElse {
                    prefs(context).edit().putString(KeyTracksCorruptBackup, raw).apply()
                    JSONArray()
                }
            }
            val array = mergeFavoriteRecords(previous, tracks, removed)
            prefs(context).edit().putString(KeyTracks, array.toString()).apply()
            snapshotCache.remove(context.applicationContext)
        }
        if (notify) bumpRevision()
    }

    private fun prefs(context: Context) = context.applicationContext
        .getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)

    private fun bumpRevision() {
        revisionState.intValue++
    }
}

/** Index only narrows candidates; duration matching retains the existing favorite semantics. */
internal class FavoriteTrackIndex(tracks: List<MusicTrack>) {
    private val byKey = tracks.groupBy(TrackAggregation::keyOf)

    fun contains(track: MusicTrack): Boolean {
        val duration = track.durationMs?.takeIf { it > 0L }
        return byKey[TrackAggregation.keyOf(track)].orEmpty().any { candidate ->
            val candidateDuration = candidate.durationMs?.takeIf { it > 0L }
            duration == null || candidateDuration == null || abs(duration - candidateDuration) <= 10_000L
        }
    }
}

/** Keep entries this version cannot decode when a known favorite is edited. */
internal fun mergeFavoriteRecords(previous: JSONArray, tracks: List<MusicTrack>, removed: Set<MusicResourceId> = emptySet()): JSONArray {
    val result = JSONArray()
    val oldRecords = (0 until previous.length()).mapNotNull { index ->
        previous.optJSONObject(index)?.let { record -> MeloXTrackJson.decode(record)?.let { it.id to record } }
    }.toMap()
    val retained = tracks.distinctBy { it.id }
    val retainedIds = retained.map { it.id }.toSet()
    retained.forEach { track ->
        val encoded = MeloXTrackJson.encode(track)
        oldRecords[track.id]?.let { old ->
            // Preserve opaque top-level extension data, but don't resurrect removed standard fields.
            val known = setOf("source", "id", "title", "artists", "album", "artwork", "durationMs", "availability", "bestQuality", "bestBitrate", "metadata")
            old.keys().forEach { key -> if (key !in known) encoded.put(key, old.get(key)) }
            val metadata = old.optJSONObject("metadata")
            if (track.providerMetadata == ProviderTrackMetadata.Empty && metadata?.optString("type") !in setOf(null, "empty")) {
                encoded.put("metadata", metadata)
            }
        }
        result.put(encoded)
    }
    for (index in 0 until previous.length()) {
        val entry = previous.opt(index)
        val decoded = (entry as? org.json.JSONObject)?.let(MeloXTrackJson::decode)
        if (decoded == null || decoded.id.sourceId.builtIn == null && decoded.id !in retainedIds && decoded.id !in removed) {
            result.put(entry)
        }
    }
    return result
}
