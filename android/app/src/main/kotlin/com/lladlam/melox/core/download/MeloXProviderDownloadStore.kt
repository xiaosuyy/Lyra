package com.lladlam.melox.core.download

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicAlbumRef
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.optJsonString
import com.lladlam.melox.core.music.model.PlaybackResolution
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import com.lladlam.melox.core.music.provider.DownloadCapability
import com.lladlam.melox.core.music.provider.PlaybackCapability
import com.lladlam.melox.core.music.provider.MeloXMusicProviders
import com.lladlam.melox.ui.settings.MeloXSettingsPreferences
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

data class MeloXProviderDownloadedSong(
    val track: MusicTrack,
    val quality: AudioQualityTier,
    val fileName: String,
    val byteCount: Long,
    val format: String? = null,
    val bitrate: Int? = null,
    val downloadedAt: Long,
    val lyricsFileName: String? = null,
)

/** Persistent download store for provider-native IDs. Legacy NetEase downloads stay untouched. */
class MeloXProviderDownloadStore private constructor(context: Context) {
    private val app = context.applicationContext
    private val directory = File(app.filesDir, "melox_provider_downloads").apply { mkdirs() }
    private val indexFile = File(directory, "index.json")
    private val taskStore = ProviderDownloadTaskStore(directory)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val pluginDownloadSlots = kotlinx.coroutines.sync.Semaphore(2)
    private val recordsByKey = ConcurrentHashMap<String, MeloXProviderDownloadedSong>()
    private val indexLock = Any()
    private val removedIndexKeys = ConcurrentHashMap.newKeySet<String>()
    private val dismissedTaskRevisions = ConcurrentHashMap.newKeySet<String>()
    private val restoreReady = kotlinx.coroutines.CompletableDeferred<Unit>()

    val downloads = mutableStateListOf<MeloXProviderDownloadedSong>()
    val activeDownloads = mutableStateMapOf<String, Boolean>()
    /** 下载中实时进度 0..1；只在 activeDownloads[idKey]==true 时有意义。 */
    val downloadProgress = mutableStateMapOf<String, Float>()
    val downloadErrors = mutableStateMapOf<String, String>()
    data class Attempt(val track: MusicTrack, val quality: AudioQualityTier, val revision: String = java.util.UUID.randomUUID().toString(),
        val accountScope: String? = null)
    /** Durable retry descriptions; resolved download URLs and credentials are never saved here. */
    val attempts = mutableStateMapOf<String, Attempt>()
    var taskRecoveryError by androidx.compose.runtime.mutableStateOf<String?>(null)
        private set

    fun retry(id: MusicResourceId) { attempts[key(id)]?.let { start(it.track, it.quality, it.accountScope) } }
    fun cancel(id: MusicResourceId) { jobs[key(id)]?.cancel() }
    fun dismissError(id: MusicResourceId) {
        val idKey = key(id)
        if (jobs.containsKey(idKey)) return
        val attempt = attempts.remove(idKey)
        attempt?.let { dismissedTaskRevisions.add(it.revision) }
        downloadErrors.remove(idKey)
        if (attempt != null) {
            val cleanup = scope.launch(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
                try { taskStore.remove(id, attempt.revision); clearPartialFiles(idKey) }
                catch (_: Exception) { withContext(Dispatchers.Main.immediate) {
                    if (attempts[idKey] == null) attempts[idKey] = attempt
                    downloadErrors[idKey] = com.lladlam.melox.core.plugin.PluginErrors.message("PERSISTENCE_FAILED")
                } }
                finally { jobs.remove(idKey) }
            }
            jobs[idKey] = cleanup
            cleanup.start()
        }
    }

    init {
        scope.launch {
            val restored = withContext(Dispatchers.IO) { readIndex() }
            restored.forEach { record ->
                val idKey = key(record.track.id)
                if (idKey in removedIndexKeys) {
                    // Removed before restore finished: remove() could not
                    // delete files it did not know about yet.
                    withContext(Dispatchers.IO) {
                        File(directory, record.fileName).delete()
                        record.lyricsFileName?.let { File(directory, it).delete() }
                    }
                } else if (recordsByKey.putIfAbsent(idKey, record) == null) downloads += record
            }
            try {
                val savedTasks = withContext(Dispatchers.IO) { taskStore.load() }
                for (task in savedTasks) {
                    val idKey = key(task.track.id)
                    if (isDownloaded(task.track.id)) {
                        withContext(Dispatchers.IO) { taskStore.remove(task.track.id, task.revision) }
                    } else if (idKey !in attempts && idKey !in removedIndexKeys && task.revision !in dismissedTaskRevisions) {
                        attempts[idKey] = Attempt(task.track, task.quality, task.revision, task.accountScope)
                        downloadErrors[idKey] = com.lladlam.melox.core.plugin.PluginErrors.message(task.errorCode ?: "DOWNLOAD_INTERRUPTED")
                    }
                }
            } catch (_: Exception) {
                taskRecoveryError = "下载任务无法恢复，原任务文件已保留。请检查存储空间后重启应用。"
            }
            syncRestoredDownloadsToLibrary()
        }.invokeOnCompletion { restoreReady.complete(Unit) }
    }

    /**
     * 老版本下载的文件没有进过本地曲库，这里补做一次（只跑一次）。
     */
    private suspend fun syncRestoredDownloadsToLibrary() {
        val records = recordsByKey.values.toList()
        if (records.isEmpty()) return
        if (MeloXSettingsPreferences.boolean(app, "provider_downloads_library_synced_v1", false)) return
        // Only mark synced when every export landed (see legacy store).
        val allExported = withContext(Dispatchers.IO) {
            records.all { record ->
                val file = File(directory, record.fileName)
                !file.isFile || MeloXDownloadLibraryExport.export(
                    app,
                    file,
                    record.format,
                    MeloXDownloadLibraryExport.TrackMeta(
                        title = record.track.title,
                        artist = record.track.artistText,
                        album = record.track.album?.name.orEmpty(),
                        durationMs = record.track.durationMs,
                        artworkUrl = record.track.artworkUrl,
                    ),
                )
            }
        }
        if (allExported) {
            MeloXSettingsPreferences.setBoolean(app, "provider_downloads_library_synced_v1", true)
        }
    }

    fun isDownloaded(id: MusicResourceId): Boolean = recordsByKey[key(id)]?.let { record ->
        // Zero-length = truncated/interrupted file, not a completed
        // download; counting it blocks re-download and offline playback.
        val file = File(directory, record.fileName)
        file.isFile && file.length() > 0L
    } == true

    fun isDownloading(id: MusicResourceId): Boolean = activeDownloads[key(id)] == true
    fun errorFor(id: MusicResourceId): String? = downloadErrors[key(id)]

    fun recordFor(id: MusicResourceId): MeloXProviderDownloadedSong? = recordsByKey[key(id)]

    fun remove(id: MusicResourceId) {
        val idKey = key(id)
        removedIndexKeys.add(idKey)
        // Keep the slot until cancellation cleanup finishes: a retry must not race the old
        // download's temporary file or have its Job removed by the old coroutine's finally.
        jobs[idKey]?.cancel()
        if (!jobs.containsKey(idKey)) dismissError(id)
        if (!jobs.containsKey(idKey)) {
            val cleanup = scope.launch(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
                try { clearPartialFiles(idKey) }
                catch (_: Exception) { withContext(Dispatchers.Main.immediate) {
                    taskRecoveryError = "下载临时文件清理失败，请检查存储空间后重试。"
                } }
                finally { jobs.remove(idKey) }
            }
            jobs[idKey] = cleanup
            cleanup.start()
        }
        recordsByKey.remove(idKey)?.let { record ->
            File(directory, record.fileName).delete()
            record.lyricsFileName?.let { File(directory, it).delete() }
            downloads.removeAll { key(it.track.id) == idKey }
        }
        scope.launch(Dispatchers.IO) {
            try { restoreReady.await(); writeIndex() }
            catch (_: Exception) { withContext(Dispatchers.Main.immediate) {
                taskRecoveryError = "下载索引更新失败，删除状态尚未保存；请检查存储空间后重试。"
            } }
        }
    }

    /** Lyrics saved at download time (download_lyrics setting), for offline use. */
    fun localLyrics(id: MusicResourceId): com.lladlam.melox.core.lyrics.LyricsDocument? {
        val fileName = recordsByKey[key(id)]?.lyricsFileName ?: return null
        val file = File(directory, fileName)
        if (!file.isFile) return null
        return runCatching {
            DownloadLyricsCodec.decode(org.json.JSONObject(file.readText()))
        }.getOrNull()?.takeIf { it.lines.isNotEmpty() }
    }

    fun localPlaybackUri(id: MusicResourceId): Uri? = recordsByKey[key(id)]
        ?.let { File(directory, it.fileName) }
        ?.takeIf { it.isFile && it.length() > 0L }
        ?.let(Uri::fromFile)

    /**
     * Null quality = the user's persisted download quality (batch sheet
     * choice), capped to the mobile tier on metered networks (incl. hotspot
     * Wi-Fi) when the network-aware quality policy is on.
     */
    fun start(track: MusicTrack, quality: AudioQualityTier? = null) =
        start(track, quality ?: DownloadQualityPreferences.readEffective(app).toProviderTier(), null)

    private fun start(track: MusicTrack, quality: AudioQualityTier, expectedAccountScope: String?) {
        val idKey = key(track.id)
        if (isDownloaded(track.id) || jobs.containsKey(idKey)) return
        if (completedDownloadsBytes() >= MAX_COMPLETED_DOWNLOAD_BYTES) {
            downloadErrors[idKey] = "下载存储已满，请先删除部分下载"
            return
        }
        val attempt = Attempt(track, quality, accountScope = expectedAccountScope)
        attempts[idKey] = attempt
        activeDownloads[idKey] = true
        downloadProgress[idKey] = 0f
        downloadErrors.remove(idKey)
        val entered = java.util.concurrent.atomic.AtomicBoolean()
        val downloadJob = scope.launch(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
            entered.set(true)
            var acquired = false
            var saved = false
            var publishedRecord: MeloXProviderDownloadedSong? = null
            var indexCommitted = false
            var accountScope = expectedAccountScope
            try {
                restoreReady.await()
                if (isDownloaded(track.id)) {
                    withContext(Dispatchers.Main.immediate) { attempts.remove(idKey) }
                    return@launch
                }
                val currentAccountScope = downloadAccountScope(track.id)
                accountScope = expectedAccountScope ?: currentAccountScope
                taskStore.save(ProviderDownloadTaskStore.Task(track, quality, attempt.revision, accountScope = accountScope))
                saved = true
                withContext(Dispatchers.Main.immediate) { attempts[idKey] = attempt.copy(accountScope = accountScope) }
                check(expectedAccountScope == null || expectedAccountScope == currentAccountScope) { "DOWNLOAD_ACCOUNT_CHANGED" }
                val provider = MeloXMusicProviders.create(app)[track.id.sourceId] ?: error("SOURCE_UNAVAILABLE")
                if (track.id.sourceId.builtIn == null && !provider.supports(com.lladlam.melox.core.music.provider.MusicCapability.Download)) error("UNSUPPORTED_OPERATION")
                val downloader = provider as? DownloadCapability
                val playbackResolver = provider as? PlaybackCapability
                if (downloader == null && playbackResolver == null) error("UNSUPPORTED_OPERATION")
                if (provider is com.lladlam.melox.core.plugin.PluginMusicProvider) {
                    pluginDownloadSlots.acquire(); acquired = true
                }
                val (playable, destination) = resolveAndDownload(track, quality, provider, downloader, playbackResolver, accountScope)
                check(completedDownloadsBytes() + destination.length() <= MAX_COMPLETED_DOWNLOAD_BYTES) {
                    "下载存储已满，请先删除部分下载"
                }
                val fileName = destination.name
                val record = MeloXProviderDownloadedSong(
                    track = track,
                    quality = quality,
                    fileName = fileName,
                    byteCount = destination.length(),
                    format = playable.format,
                    bitrate = playable.bitrate,
                    downloadedAt = System.currentTimeMillis(),
                )
                val owner = kotlinx.coroutines.currentCoroutineContext()[Job]!!
                // Once publication begins, finish (or roll back) the durable index before
                // cancellation cleanup decides whether the promoted audio file is committed.
                withContext(kotlinx.coroutines.NonCancellable) {
                    withContext(Dispatchers.Main.immediate) {
                        owner.ensureActive()
                        publishedRecord = record
                        removedIndexKeys.remove(idKey)
                        recordsByKey[idKey] = record
                        downloads.removeAll { key(it.track.id) == idKey }
                        downloads += record
                    }
                    writeIndex()
                    indexCommitted = true
                }
                // 同步一份到系统音乐库（Music/Lyra）+ 本地曲库：下载好的歌会直接
                // 出现在「音乐库 → 歌曲」里。导出失败不影响下载本身。
                MeloXDownloadLibraryExport.export(
                    app,
                    destination,
                    playable.format,
                    MeloXDownloadLibraryExport.TrackMeta(
                        title = track.title,
                        artist = track.artistText,
                        album = track.album?.name.orEmpty(),
                        durationMs = track.durationMs,
                        artworkUrl = track.artworkUrl,
                    ),
                )
                // Save lyrics alongside the audio when the setting is on, same
                // as NetEase downloads; failure never fails the download.
                if (MeloXSettingsPreferences.boolean(app, "download_lyrics", true)) {
                    val lyricsFileName = runCatching {
                        val document = (provider as? com.lladlam.melox.core.music.provider.LyricsCapability)
                            ?.lyrics(track)
                        if (document == null || document.lines.isEmpty()) {
                            null
                        } else {
                            val name = "${digest(idKey)}.lyrics.json"
                            File(directory, name).writeText(
                                DownloadLyricsCodec.encode(document).toString(),
                            )
                            name
                        }
                    }.getOrNull()
                    if (lyricsFileName != null) {
                        withContext(Dispatchers.Main.immediate) {
                            recordsByKey[idKey]?.let { current ->
                                val updated = current.copy(lyricsFileName = lyricsFileName)
                                recordsByKey[idKey] = updated
                                val index = downloads.indexOfFirst { key(it.track.id) == idKey }
                                if (index >= 0) downloads[index] = updated
                            }
                        }
                        runCatching { writeIndex() }
                    }
                }
                val removed = runCatching { taskStore.remove(track.id, attempt.revision) }.isSuccess
                if (!removed) withContext(Dispatchers.Main.immediate) { taskRecoveryError = "下载已保存，但任务记录清理失败；下次启动会重新核对。" }
                withContext(Dispatchers.Main.immediate) { if (attempts[idKey]?.revision == attempt.revision) attempts.remove(idKey) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                withContext(kotlinx.coroutines.NonCancellable) {
                    clearPartialFiles(idKey)
                    if (!indexCommitted) withContext(Dispatchers.Main.immediate) {
                        publishedRecord?.let { record ->
                            if (recordsByKey.remove(idKey, record)) downloads.removeAll { key(it.track.id) == idKey }
                        }
                    }
                    if (!indexCommitted) clearUncommittedFiles(idKey)
                    val removed = runCatching { taskStore.remove(track.id, attempt.revision) }.isSuccess
                    withContext(Dispatchers.Main.immediate) {
                        if (removed) { attempts.remove(idKey); downloadErrors.remove(idKey) }
                        else downloadErrors[idKey] = com.lladlam.melox.core.plugin.PluginErrors.message("PERSISTENCE_FAILED")
                    }
                }
                throw cancelled
            }
            catch (failure: Exception) {
                if (!indexCommitted) withContext(Dispatchers.Main.immediate) {
                    publishedRecord?.let { record ->
                        if (recordsByKey.remove(idKey, record)) downloads.removeAll { key(it.track.id) == idKey }
                    }
                }
                if (!indexCommitted) clearUncommittedFiles(idKey)
                val code = if (saved) com.lladlam.melox.core.plugin.PluginErrors.code(failure) else "PERSISTENCE_FAILED"
                val persisted = runCatching { taskStore.save(ProviderDownloadTaskStore.Task(track, quality, attempt.revision, code, accountScope)) }.isSuccess
                withContext(Dispatchers.Main.immediate) {
                    downloadErrors[idKey] = com.lladlam.melox.core.plugin.PluginErrors.message(if (persisted) code else "PERSISTENCE_FAILED")
                }
            } finally {
                if (acquired) pluginDownloadSlots.release()
                if (idKey in removedIndexKeys) clearPartialFiles(idKey)
            }
        }
        jobs[idKey] = downloadJob
        downloadJob.invokeOnCompletion {
            // Completion handlers also run if cancellation wins before the lazy body starts.
            scope.launch(Dispatchers.Main.immediate) {
                if (!entered.get()) {
                    try {
                        restoreReady.await()
                        withContext(Dispatchers.IO) {
                            // The new revision may never have reached disk. The resource slot
                            // stays occupied during cleanup, so no later retry can be removed.
                            taskStore.load().filter { it.track.id == track.id }.forEach {
                                taskStore.remove(it.track.id, it.revision)
                            }
                            clearPartialFiles(idKey)
                        }
                        if (attempts[idKey]?.revision == attempt.revision) attempts.remove(idKey)
                    } catch (_: Exception) {
                        downloadErrors[idKey] = com.lladlam.melox.core.plugin.PluginErrors.message("PERSISTENCE_FAILED")
                    }
                }
                if (jobs.remove(idKey, downloadJob)) {
                    activeDownloads.remove(idKey)
                    downloadProgress.remove(idKey)
                }
            }
        }
        downloadJob.start()
    }

    private fun clearPartialFiles(idKey: String) {
        for (extension in AUDIO_EXTENSIONS) PluginDownloadTransfer.clear(File(directory, "${digest(idKey)}.$extension"))
    }

    private fun clearUncommittedFiles(idKey: String) {
        val committed = recordsByKey[idKey]?.fileName
        for (extension in AUDIO_EXTENSIONS) {
            val file = File(directory, "${digest(idKey)}.$extension")
            if (file.name != committed) file.delete()
            File(directory, "${digest(idKey)}.$extension.part").delete()
        }
    }

    private suspend fun resolveAndDownload(track: MusicTrack, quality: AudioQualityTier,
        provider: com.lladlam.melox.core.music.provider.MusicProvider,
        downloader: DownloadCapability?,
        playbackResolver: PlaybackCapability?,
        accountScope: String?): Pair<PlaybackResolution.Playable, File> {
        var retried = false
        while (true) {
            check(downloadAccountScope(track.id) == accountScope) { "DOWNLOAD_ACCOUNT_CHANGED" }
            // 原生下载接口优先；没有实现的音源（QQ / 酷狗 / 酷我 / 汽水 / B站 / Jellyfin）
            // 直接复用播放解析结果 —— 播的是什么音源，下下来的就是什么音源。
            val resolution = downloader?.resolveDownload(track, quality)
                ?: playbackResolver?.resolvePlayback(track, quality)
                ?: error("UNSUPPORTED_OPERATION")
            check(downloadAccountScope(track.id) == accountScope) { "DOWNLOAD_ACCOUNT_CHANGED" }
            // 原生下载接口/官方播放取链都拿不到时，再走与播放完全相同的兜底链
            // （跨源 B 站/酷我… + Meting/LX 脚本）：播放能出完整音频的歌，
            // 下载也应该能拿到同一份音源，而不是直接 DOWNLOAD_FAILED。
            // Spotify audio is playback-only: its export refusal must not
            // be bypassed by LastPlayable reuse or the cross-source shop
            // (which would tag another source's audio as a Spotify download).
            if (track.id.sourceId.builtIn == MusicSource.Spotify &&
                resolution !is PlaybackResolution.Playable) {
                error("SPOTIFY_DOWNLOAD_FORBIDDEN")
            }
            val playable = (resolution as? PlaybackResolution.Playable)?.let { native ->
                // Degraded native download (VIP track served Standard):
                // same better-tier fallback as playback, proven-better only.
                // Spotify stays playback-only and never enters the shop.
                if (track.id.sourceId.builtIn == MusicSource.Spotify) {
                    native
                } else {
                    com.lladlam.melox.playback.PlaybackFallbackShop
                        .resolveBetterThanDegraded(app, track, quality, native) ?: native
                }
            }
                // 播放时已经解析成功的那条地址（例如兜底到 B 站的完整音频）优先复用，
                // 避免下载时重新解析因为匿名态/风控/匹配失败而拿不到链接。
                ?: com.lladlam.melox.playback.LastPlayableSourceStore.find(
                    track.id,
                    requireFull = true,
                    requestedQuality = quality,
                    accountKey = track.id.sourceId.builtIn
                        ?.let { com.lladlam.melox.playback.ProviderPlaybackRuntime.authKey(it) }
                        ?.takeIf { it.isNotBlank() },
                )?.let { entry ->
                    PlaybackResolution.Playable(
                        url = entry.url,
                        requestHeaders = entry.headers,
                        requestedQuality = quality,
                        // Honest actual from the entry; unknown stays null.
                        actualQuality = entry.actualQuality,
                        expiresAtEpochMs = entry.expiresAtMs,
                    )
                }
                ?: com.lladlam.melox.playback.PlaybackFallbackShop.resolve(
                    app,
                    track,
                    quality,
                    membershipFailure = resolution is PlaybackResolution.SubscriptionRequired ||
                        resolution is PlaybackResolution.CopyrightRestricted ||
                        resolution is PlaybackResolution.RegionRestricted ||
                        resolution is PlaybackResolution.Preview,
                )
                ?: error(
                    if (resolution == PlaybackResolution.LoginRequired) "LOGIN_REQUIRED" else "DOWNLOAD_FAILED",
                )
            val destination = File(directory, "${digest(key(track.id))}.${extensionFor(playable.format)}")
            val job = kotlinx.coroutines.currentCoroutineContext()[Job]!!
            val idKey = key(track.id)
            try {
                kotlinx.coroutines.runInterruptible {
                    download(playable, destination, provider, quality, accountScope, { job.isActive }) { received, expected ->
                        val fraction = if (expected != null && expected > 0L) {
                            (received.toFloat() / expected.toFloat()).coerceIn(0f, 1f)
                        } else {
                            -1f
                        }
                        scope.launch(Dispatchers.Main.immediate) { downloadProgress[idKey] = fraction }
                    }
                }
                // 把封面 / 标题 / 歌手写进音频文件本身：文件管理器和系统媒体库
                // （以及 App 的「歌曲」页）才有封面，否则只有 app 内缓存图。
                // B 站歌词对齐换源后，实际音频来自替代投稿，标签必须跟着
                // 实际音源走，不能打原曲的标题/歌手/封面。
                val actualSource = (provider as? com.lladlam.melox.core.provider.bilibili.BilibiliProvider)
                    ?.let { runCatching { it.actualSourceMetadata(track) }.getOrNull() }
                val tagTitle = actualSource?.title ?: track.title
                val tagArtist = actualSource?.artist
                    ?: track.artists.joinToString(" / ") { it.name }
                val tagArtworkUrl = actualSource?.artworkUrl ?: track.artworkUrl
                // Embed text tags even when the cover fetch fails, and use
                // the actual (replacement) source's album, never blank it.
                val artwork = runCatching { DownloadArtworkLoader.load(tagArtworkUrl) }.getOrNull()
                DownloadArtworkTagger.embed(
                    file = destination,
                    title = tagTitle,
                    artist = tagArtist,
                    album = actualSource?.album ?: track.album?.name.orEmpty(),
                    artworkBytes = artwork?.first,
                    artworkMime = artwork?.second,
                )
                return playable to destination
            } catch (rejected: PluginDownloadTransfer.AccessRejected) {
                val plugin = provider as? com.lladlam.melox.core.plugin.PluginMusicProvider ?: throw rejected
                if (retried || plugin.manifest.authentication?.type != "oauth2Pkce" || playable.credentialReference != "active") throw rejected
                plugin.requestAuthorizationRefresh()
                retried = true
            }
        }
    }

    private fun downloadAccountScope(id: MusicResourceId): String? = if (id.sourceId.builtIn != null) null else {
        val selected = com.lladlam.melox.core.plugin.PluginAccountVault(app, id.sourceId).selected()
        digest(id.sourceId.value + "\n" + selected.orEmpty())
    }

    private fun download(resolution: PlaybackResolution.Playable, destination: File, provider: com.lladlam.melox.core.music.provider.MusicProvider, quality: AudioQualityTier, accountScope: String?, isActive: () -> Boolean, onProgress: (Long, Long?) -> Unit) {
        destination.parentFile?.mkdirs()
        val uri = Uri.parse(resolution.url)
        val plugin = provider as? com.lladlam.melox.core.plugin.PluginMusicProvider
        if (uri.scheme.equals("file", ignoreCase = true)) {
            // A resolved URL must never turn the downloader into an arbitrary
            // file copier (the copy is later exported to shared storage).
            // Only canonical paths inside app-private storage are accepted —
            // e.g. Spotify's librespot cache under filesDir. Plugins never
            // get file access; their media goes through the broker below.
            val source = File(requireNotNull(uri.path) { "下载地址无效" }).canonicalFile
            val privateRoots = listOf(app.filesDir, app.cacheDir).map { it.canonicalFile }
            require(plugin == null && privateRoots.any { root ->
                source.path == root.path || source.path.startsWith(root.path + File.separator)
            }) { "拒绝下载应用私有目录之外的本地文件" }
            val part = File(destination.path + ".part")
            source.inputStream().use { input ->
                part.outputStream().use { output -> input.copyTo(output) }
            }
            check(part.length() > 0L) { "下载得到空文件" }
            destination.delete()
            check(part.renameTo(destination)) { "PERSISTENCE_FAILED" }
            return
        }
        val safeHeaders = com.lladlam.melox.core.network.SsrfGuard
            .stripSensitiveHeaders(resolution.url, resolution.requestHeaders)
        val request = Request.Builder().url(resolution.url).apply {
            safeHeaders.forEach(::header)
        }.build()
        val broker = plugin?.mediaBroker(accountScope)
        try {
        broker?.authorizeMediaUrl(resolution.url)
        val registry = MeloXMusicProviders.create(app)
        val generation = registry.generation
        // Client choice follows the URL's origin, not only the track's
        // provider: a cross-provider Jellyfin fallback URL for e.g. a QQ
        // track is a LAN address and the public-only client would refuse
        // it, while playback (requiresPublicOnlyClient=false for cross
        // results) plays it fine. Untrusted third-party/LX/plugin literal
        // private URLs are already rejected upstream, so a private
        // literal / .local host here is a user-configured LAN server.
        val guard = com.lladlam.melox.core.network.SsrfGuard
        val host = uri.host.orEmpty()
        val lanUrl = guard.isLocalhostName(host) ||
            host.endsWith(".local", ignoreCase = true) ||
            guard.literalAddress(host)?.let {
                !guard.isAllowedAddress(it, com.lladlam.melox.core.network.SsrfGuard.Policy.PublicOnly)
            } == true
        val client = broker?.mediaClient(resolution.credentialReference == "active")
            ?: if (provider.sourceId.builtIn == MusicSource.Jellyfin || lanUrl) {
                DownloadHttpClient.lanClient
            } else {
                DownloadHttpClient.client
            }
        if (plugin != null) {
            PluginDownloadTransfer.run(client, request, destination,
                scope = { plugin.downloadResumeScope()?.let { digest(it + ":" + quality.name) } },
                active = { isActive() && registry.generation == generation && registry[provider.sourceId] === provider },
                discard = { !isActive() })
            return
        }
        // Write to .part first and only promote after verification, so an
        // HTML error page / empty body / truncated transfer never becomes a
        // "downloaded" song. Equivalent backup URLs (e.g. Bilibili backup
        // CDNs) fail over mid-download: an exception, a truncated EOF
        // (received < expected), an HTTP/error-page response, or a
        // Range-ignored 200 where a 206 resume was requested all move to
        // the next candidate, resuming from the bytes already in .part
        // via Range instead of restarting (or silently concatenating a
        // full body onto the partial). Only the last candidate may
        // restart from zero on a Range-ignored 200, using that body as a
        // fresh download rather than as a resume.
        val part = File(destination.path + ".part")
        part.delete()
        val candidates = (listOf(resolution.url) + resolution.backupUrls)
            .map(String::trim)
            .filter { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
            .distinct()
            .ifEmpty { listOf(resolution.url) }
        var expectedTotal: Long? = null
        var lastError: Throwable? = null
        for ((index, candidate) in candidates.withIndex()) {
            val isLastCandidate = index == candidates.lastIndex
            try {
                val resumeFrom = part.takeIf(File::isFile)?.length() ?: 0L
                // Credential headers are scoped to the primary host (and
                // never travel over cleartext); backups on another host
                // must not inherit them.
                val candidateHeaders = com.lladlam.melox.core.network.SsrfGuard
                    .stripSensitiveHeaders(
                        candidate,
                        com.lladlam.melox.core.network.SsrfGuard.stripCrossHostHeaders(
                            resolution.url, candidate, resolution.requestHeaders,
                        ),
                    )
                val candidateRequest = Request.Builder().url(candidate).apply {
                    candidateHeaders.forEach(::header)
                    if (resumeFrom > 0L) header("Range", "bytes=$resumeFrom-")
                }.build()
                client.newCall(candidateRequest).execute().use { response ->
                    val body = requireNotNull(response.body) { "下载响应为空" }
                    var append = false
                    var received = 0L
                    when {
                        resumeFrom > 0L && response.code == 200 -> {
                            // Range ignored: this body starts at byte 0, so
                            // appending it would corrupt the file and
                            // treating it as a resume would truncate it.
                            if (!isLastCandidate) {
                                throw java.io.IOException(
                                    "下载续传被忽略（HTTP 200 而非 206），切换备用地址",
                                )
                            }
                            // Last candidate: fall through as a fresh
                            // download from zero (append stays false).
                            expectedTotal = body.contentLength().takeIf { it > 0L }
                        }
                        resumeFrom > 0L -> {
                            check(response.code == 206) { "下载失败: HTTP ${response.code}" }
                            val range = requireNotNull(
                                Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+|\\*)")
                                    .matchEntire(response.header("Content-Range").orEmpty()),
                            ) { "下载续传范围不匹配，切换备用地址" }
                            check(range.groupValues[1].toLong() == resumeFrom) {
                                "下载续传范围不匹配，切换备用地址"
                            }
                            val total = range.groupValues[3].toLongOrNull()
                            if (total != null) {
                                check(expectedTotal == null || expectedTotal == total) {
                                    "下载续传总长度不一致，切换备用地址"
                                }
                                expectedTotal = total
                            } else if (expectedTotal == null) {
                                expectedTotal = body.contentLength().takeIf { it > 0L }
                                    ?.plus(resumeFrom)
                            }
                            append = true
                            received = resumeFrom
                        }
                        else -> {
                            check(response.isSuccessful) { "下载失败: HTTP ${response.code}" }
                            if (response.code == 206) {
                                val range = Regex("bytes ([0-9]+)-")
                                    .find(response.header("Content-Range").orEmpty())
                                check(range?.groupValues?.get(1)?.toLongOrNull() == 0L) {
                                    "下载范围不从 0 开始，切换备用地址"
                                }
                            }
                            expectedTotal = body.contentLength().takeIf { it > 0L }
                        }
                    }
                    val expected = expectedTotal
                    check(expected == null || expected <= MAX_SINGLE_DOWNLOAD_BYTES) { "下载文件超过大小限制" }
                    val contentType = body.contentType()?.toString()
                    body.byteStream().use { input -> java.io.FileOutputStream(part, append).use { output ->
                        val buffer = ByteArray(8192)
                        var lastEmit = received
                        var firstChunk = true
                        while (true) {
                            check(isActive() && !Thread.currentThread().isInterrupted) { "download cancelled" }
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (firstChunk) {
                                firstChunk = false
                                check(append || !isProbablyErrorPage(contentType, buffer.copyOf(count))) {
                                    "下载地址返回了错误页面，不是音频文件"
                                }
                            }
                            received += count
                            check(received <= MAX_SINGLE_DOWNLOAD_BYTES) { "下载文件超过大小限制" }
                            output.write(buffer, 0, count)
                            if (received - lastEmit >= 256L * 1024L) {
                                lastEmit = received
                                onProgress(received, expected)
                            }
                        }
                        if (received != lastEmit) onProgress(received, expected)
                    } }
                    check(received > 0L) { "下载得到空文件" }
                    // Truncated EOF is a failover trigger, not a success:
                    // .part keeps the received prefix for Range resume on
                    // the next candidate.
                    check(expected == null || received >= expected) {
                        "下载不完整：$received / $expected 字节"
                    }
                }
                destination.delete()
                check(part.renameTo(destination)) { "PERSISTENCE_FAILED" }
                return
            } catch (error: Throwable) {
                lastError = error
                val cancelled = !isActive() || Thread.currentThread().isInterrupted
                val oversized = error.message?.contains("超过大小限制") == true
                if (cancelled || oversized || isLastCandidate) {
                    part.delete()
                    throw error
                }
                // Keep .part only as a resumable prefix: a prefix at or
                // beyond the known total cannot be resumed (it failed
                // verification for another reason), so restart clean.
                val partial = part.takeIf(File::isFile)?.length() ?: 0L
                if (partial <= 0L || (expectedTotal != null && partial >= expectedTotal)) {
                    part.delete()
                    expectedTotal = null
                }
            }
        }
        part.delete()
        throw lastError ?: java.io.IOException("下载失败")
        } catch (error: Throwable) { if (plugin != null) destination.delete(); throw error }
        finally { broker?.close() }
    }

    private fun readIndex(): List<MeloXProviderDownloadedSong> = runCatching {
        val array = synchronized(indexLock) { readRawIndex() }
        buildList {
            for (index in 0 until array.length()) {
                try {
                val json = array.getJSONObject(index)
                val source = json.optJsonString("source")?.let(com.lladlam.melox.core.music.model.SourceId::parse) ?: continue
                val id = json.optJsonString("id") ?: continue
                val fileName = json.optJsonString("fileName") ?: continue
                if (!fileName.matches(INDEX_FILE_NAME_REGEX)) continue
                val track = json.optJSONObject("track")?.let { com.lladlam.melox.core.music.model.MeloXTrackJson.decode(it) } ?: MusicTrack(
                    id = MusicResourceId(source, id),
                    title = json.optJsonString("title") ?: "未知歌曲",
                    artists = json.optJsonString("artists").orEmpty().split(" / ").filter(String::isNotBlank)
                        .map { name -> MusicArtistRef(name = name) },
                    album = json.optJsonString("album")
                        ?.let { name -> MusicAlbumRef(name = name) },
                    artworkUrl = json.optJsonString("artworkUrl"),
                    durationMs = json.optLong("durationMs").takeIf { it > 0L },
                    providerMetadata = if (source.builtIn == MusicSource.Spotify) {
                        ProviderTrackMetadata.Spotify(id)
                    } else ProviderTrackMetadata.Empty,
                )
                if (track.id != MusicResourceId(source, id)) continue
                val file = File(directory, fileName)
                if (file.isFile && file.length() > 0L) add(
                    MeloXProviderDownloadedSong(
                        track = track,
                        quality = AudioQualityTier.entries.firstOrNull { it.name == json.optJsonString("quality") }
                            ?: AudioQualityTier.Standard,
                        fileName = fileName,
                        byteCount = file.length(),
                        format = json.optJsonString("format"),
                        bitrate = json.optInt("bitrate").takeIf { it > 0 },
                        downloadedAt = json.optLong("downloadedAt"),
                        // Plain in-directory name only: remove() deletes
                        // this file, a "../" value would escape the store.
                        lyricsFileName = json.optJsonString("lyricsFileName")
                            ?.takeIf { '/' !in it && '\\' !in it },
                    ),
                )
                } catch (_: Exception) { /* Preserve opaque row in readRawIndex; other records remain usable. */ }
            }
        }
    }.getOrDefault(emptyList())

    private fun writeIndex() = synchronized(indexLock) {
        val array = JSONArray()
        recordsByKey.values.forEach { record ->
            val track = record.track
            array.put(JSONObject().apply {
                put("source", track.id.sourceId.value)
                put("id", track.id.value)
                put("track", com.lladlam.melox.core.music.model.MeloXTrackJson.encode(track))
                put("title", track.title)
                put("artists", track.artistText)
                put("album", track.album?.name.orEmpty())
                put("artworkUrl", track.artworkUrl.orEmpty())
                put("durationMs", track.durationMs ?: 0L)
                put("quality", record.quality.name)
                put("fileName", record.fileName)
                put("byteCount", record.byteCount)
                put("format", record.format.orEmpty())
                put("bitrate", record.bitrate ?: 0)
                put("downloadedAt", record.downloadedAt)
                put("lyricsFileName", record.lyricsFileName.orEmpty())
            })
        }
        val merged = ProviderDownloadIndexCodec.merge(readRawIndex(), array, removedIndexKeys.toSet())
        val atomic = android.util.AtomicFile(indexFile)
        val output = atomic.startWrite()
        try { output.write(merged.toString().toByteArray(Charsets.UTF_8)); atomic.finishWrite(output) }
        catch (error: Throwable) { atomic.failWrite(output); throw error }
    }

    private fun readRawIndex(): JSONArray = try {
        android.util.AtomicFile(indexFile).openRead().use { input ->
            val bytes = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer); if (count < 0) break
                require(bytes.size() + count <= 16 * 1024 * 1024) { "download index too large" }
                bytes.write(buffer, 0, count)
            }
            JSONArray(bytes.toString("UTF-8"))
        }
    } catch (_: java.io.FileNotFoundException) { JSONArray() }

    private fun completedDownloadsBytes(): Long = recordsByKey.values.sumOf { record ->
        runCatching { File(directory, record.fileName).length() }.getOrDefault(0L).coerceAtLeast(0L)
    }

    private fun extensionFor(format: String?): String {
        // B站返回 `audio/mp4`、网易返回 `audio/mpeg` 这类带前缀的 mime；
        // 取最后一段再映射，避免下载缓存落成 `.audio` 占位，导致本地曲库识别失败。
        val normalized = format.orEmpty()
            .substringAfterLast('/')
            .substringAfterLast('.')
            .lowercase()
        return when (normalized) {
            "mp3", "mpeg", "mpeg3" -> "mp3"
            "m4a", "mp4", "aac", "x-m4a", "mp4a-latm" -> "m4a"
            // Opus (e.g. YouTube Music) keeps its own extension; only
            // Vorbis-in-Ogg is ".ogg".
            "opus" -> "opus"
            "ogg", "vorbis" -> "ogg"
            "flac", "x-flac" -> "flac"
            "wav", "x-wav", "wave" -> "wav"
            else -> "audio"
        }
    }

    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }

    private fun key(id: MusicResourceId): String = "${id.sourceId.value}:${id.value}"

    companion object {
        /** Host-level cap for completed downloads; plugins cannot raise it. */
        private const val MAX_COMPLETED_DOWNLOAD_BYTES = 8L * 1024L * 1024L * 1024L
        private const val MAX_SINGLE_DOWNLOAD_BYTES = 512L * 1024L * 1024L
        /** Every extension [extensionFor] can produce; index restore and
         *  cleanup must agree or lossless downloads vanish after restart. */
        private val AUDIO_EXTENSIONS = listOf("mp3", "m4a", "ogg", "opus", "flac", "wav", "audio")
        private val INDEX_FILE_NAME_REGEX =
            Regex("[a-f0-9]{64}\\.(mp3|m4a|ogg|opus|flac|wav|audio)")
        @Volatile private var instance: MeloXProviderDownloadStore? = null

        fun get(context: Context): MeloXProviderDownloadStore =
            instance ?: synchronized(this) {
                instance ?: MeloXProviderDownloadStore(context).also { instance = it }
            }
    }
}
