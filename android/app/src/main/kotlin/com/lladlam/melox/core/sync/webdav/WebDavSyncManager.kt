package com.lladlam.melox.core.sync.webdav

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

data class WebDavSyncResult(
    val addedFavorites: Int,
    val addedPlaylistTracks: Int = 0,
    val addedHistory: Int = 0,
    val addedArtists: Int = 0,
    val uploaded: Boolean,
    val initialUpload: Boolean,
    /** 手动「备份到云端」：以本机数据覆盖远端，消息口径不同。 */
    val backup: Boolean = false,
) {
    val message: String
        get() = when {
            backup -> buildString {
                append("WebDAV 备份成功")
                if (addedFavorites > 0) append("，${addedFavorites} 首收藏")
            }
            initialUpload -> "WebDAV 同步成功：初始备份已上传"
            addedFavorites == 0 && addedHistory == 0 && addedArtists == 0 && !uploaded ->
                "WebDAV 同步成功（无变化）"
            else -> buildString {
                append("WebDAV 同步成功")
                if (addedFavorites > 0) append("，新增 ${addedFavorites} 首收藏")
                if (addedHistory > 0) append("，新增 ${addedHistory} 条听歌历史")
                if (addedArtists > 0) append("，新增 ${addedArtists} 位艺人")
            }
        }
}

/**
 * Two-way sync against a single WebDAV snapshot whose format is **Lyra 官方
 * SyncData JSON**（字段名、歌曲身份、系统歌单 id 均与 Lyra 一致），同一账号
 * 下 MeloX 与 Lyra 可互相同步。
 *
 * The remote snapshot is merged into the device first, then the union is written
 * back, so neither side can silently drop the other device's data. Writes carry
 * the remote ETag / Last-Modified; a concurrent writer is retried once against
 * the freshly downloaded snapshot.
 */
class WebDavSyncManager private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val storage = WebDavStorage(appContext)
    private val mutex = Mutex()
    private val quickSyncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var quickSyncJob: Job? = null

    companion object {
        private const val TAG = "LyraWebDavSync"
        private const val AUTO_SYNC_INTERVAL_MS = 6 * 60 * 60 * 1000L
        /** 「喜欢/取消喜欢」这类本地变更后的上传去抖时间。 */
        private const val QUICK_SYNC_DEBOUNCE_MS = 15_000L
        private const val MAX_ATTEMPTS = 2

        @Volatile
        private var instance: WebDavSyncManager? = null

        fun get(context: Context): WebDavSyncManager = instance ?: synchronized(this) {
            instance ?: WebDavSyncManager(context).also { instance = it }
        }
    }

    fun storage(): WebDavStorage = storage

    suspend fun performSync(): Result<WebDavSyncResult> = withContext(Dispatchers.IO) {
        if (!mutex.tryLock()) {
            return@withContext Result.failure(
                WebDavSyncInProgressException("WebDAV 同步正在进行中，已跳过"),
            )
        }
        try {
            runCatching { syncLocked() }
        } finally {
            mutex.unlock()
        }
    }

    /** 手动备份：以本地数据覆盖远端快照。 */
    suspend fun backupNow(): Result<WebDavSyncResult> = withContext(Dispatchers.IO) {
        if (!mutex.tryLock()) {
            return@withContext Result.failure(
                WebDavSyncInProgressException("WebDAV 同步正在进行中，已跳过"),
            )
        }
        try {
            runCatching { uploadLocalSnapshot() }
        } finally {
            mutex.unlock()
        }
    }

    /** 手动恢复：拉取远端快照并合并进本地，不覆盖远端。 */
    suspend fun restoreNow(): Result<WebDavSyncResult> = withContext(Dispatchers.IO) {
        if (!mutex.tryLock()) {
            return@withContext Result.failure(
                WebDavSyncInProgressException("WebDAV 同步正在进行中，已跳过"),
            )
        }
        try {
            runCatching {
                val client = requireClient()
                val url = requireRemoteUrl()
                val webdavUsername = storage.getUsername()
                val remote = client.getFileContent(url).getOrThrow()
                val remoteSnapshot = WebDavSyncPayload.decode(remote.content)
                    ?: error("WebDAV 远端备份文件无效或已损坏")
                val local = WebDavSyncPayload.localSnapshot(
                    appContext,
                    webdavUsername,
                    storage.getDeviceId(),
                    storage.getDeviceName(),
                )
                val merge = WebDavSyncPayload.merge(local, remoteSnapshot)
                WebDavSyncPayload.applyLocal(appContext, merge.merged, webdavUsername)
                storage.saveLastRemoteFingerprint(remote.fingerprint)
                storage.saveLastSyncTime(System.currentTimeMillis())
                WebDavSyncResult(
                    addedFavorites = merge.addedFavorites,
                    addedHistory = merge.addedHistory,
                    addedArtists = merge.addedArtists,
                    uploaded = false,
                    initialUpload = false,
                )
            }
        } finally {
            mutex.unlock()
        }
    }

    /** 前台自动同步：已配置、开启自动同步且距上次同步超过阈值时才执行。 */
    suspend fun maybeAutoSync() {
        if (!storage.isConfigured() || !storage.isAutoSyncEnabled()) return
        if (System.currentTimeMillis() - storage.getLastSyncTime() < AUTO_SYNC_INTERVAL_MS) return
        performSync().exceptionOrNull()?.let {
            if (it !is WebDavSyncInProgressException) {
                Log.w(TAG, "WebDAV 后台同步失败: ${it.message}", it)
            }
        }
    }

    /**
     * 本地数据（收藏/关注/歌单）变更后的近实时同步：15 秒去抖，仅当 WebDAV
     * 已配置且开启自动同步时执行。
     *
     * 没有这一步时，播放页点「喜欢」只是写本地；云端要等前台 6 小时一次
     * 的 [maybeAutoSync] 或用户手动同步才会上传，用户会以为「没同步上去」。
     */
    fun scheduleQuickSync() {
        if (!storage.isConfigured() || !storage.isAutoSyncEnabled()) return
        synchronized(this) {
            quickSyncJob?.cancel()
            quickSyncJob = quickSyncScope.launch {
                delay(QUICK_SYNC_DEBOUNCE_MS)
                performSync()
                    .onSuccess { result ->
                        Log.i(
                            TAG,
                            "变更后同步完成 uploaded=${result.uploaded} " +
                                "addedFavorites=${result.addedFavorites}",
                        )
                    }
                    .exceptionOrNull()?.let { error ->
                        if (error !is WebDavSyncInProgressException) {
                            Log.w(TAG, "WebDAV 变更后同步失败: ${error.message}", error)
                        }
                    }
            }
        }
    }

    private fun syncLocked(): WebDavSyncResult {
        val client = requireClient()
        val url = requireRemoteUrl()
        val webdavUsername = storage.getUsername()
        val local = WebDavSyncPayload.localSnapshot(
            appContext,
            webdavUsername,
            storage.getDeviceId(),
            storage.getDeviceName(),
        )
        // 本地指纹：网络请求期间用户又操作了本地数据的话，合并结果不能直接
        // 盖回去（会吞掉用户的操作），本次放弃并提示重试（对齐 Lyra 的
        // "Skip applying merged sync data because local state changed"）。
        val localFingerprint = WebDavSyncPayload.localFingerprint(local)

        repeat(MAX_ATTEMPTS) { attempt ->
            val remoteResult = client.getFileContent(url)

            remoteResult.exceptionOrNull()?.let { error ->
                if (error is WebDavFileNotFoundException) {
                    val bytes = WebDavSyncPayload.encode(local)
                    val write = client.updateFileContent(url, bytes, createOnly = true)
                    val conflict = write.exceptionOrNull()
                    if (conflict is WebDavContentConflictException && attempt < MAX_ATTEMPTS - 1) {
                        return@repeat
                    }
                    if (conflict is WebDavContentConflictException && conflict.statusCode == 409) {
                        error("WebDAV 上传失败：初始路径不存在，请先在服务器上创建该目录")
                    }
                    val written = write.getOrThrow()
                    storage.saveLastRemoteFingerprint(written.fingerprint)
                    storage.saveLastSyncTime(System.currentTimeMillis())
                    return WebDavSyncResult(
                        addedFavorites = 0,
                        addedPlaylistTracks = 0,
                        uploaded = true,
                        initialUpload = true,
                    )
                }
                throw error
            }

            val remote = remoteResult.getOrThrow()
            // 三类远端内容全部支持：
            //  - Lyra SyncData JSON（非省流）-> 正常合并；
            //  - GZIP(ProtoBuf)（Lyra 省流模式）-> 解压后按 proto 模型解码合并；
            //  - MeloX 旧私有格式（顶层 "app":"lyra"）-> 按空远端处理，用本机
            //    数据覆盖（格式切换的一次性迁移）。
            val remoteSnapshot = WebDavSyncPayload.decode(remote.content)
            val merge = if (remoteSnapshot == null) {
                // 旧格式 / 未知内容：以本机为基准重建（等价首次上传）。
                WebDavSyncPayload.MergeResult(
                    merged = local,
                    addedFavorites = 0,
                    addedHistory = 0,
                    addedArtists = 0,
                )
            } else {
                // 注意参数顺序：merge(local, remote)。remote 权威的合并语义下
                // 传反会让本机透传状态压过远端（曾导致云端歌单歌曲被清空）。
                WebDavSyncPayload.merge(local, remoteSnapshot)
            }
            if (WebDavSyncPayload.localFingerprint(
                    WebDavSyncPayload.localSnapshot(
                        appContext,
                        webdavUsername,
                        storage.getDeviceId(),
                        storage.getDeviceName(),
                    )
                ) != localFingerprint
            ) {
                error("本地数据在同步期间发生了变化，请重试")
            }
            // 写路径与 Lyra 省流格式对齐（GZIP(ProtoBuf)）：无论 Lyra 那边
            // 开没开省流，都能读 MeloX 写的快照。
            val mergedBytes = WebDavLyraProto.encodeGzip(WebDavLyraProto.fromInternal(merge.merged))
            val changed = remoteSnapshot == null || !WebDavSyncPayload.sameRemoteContent(remoteSnapshot, merge.merged)
            if (changed) {
                // Proto 回写会剥掉未建模的 Lyra 字段（不可逆），覆盖前先把
                // 现有远端原样备份到同目录 .bak；备份失败就中止，绝不裸覆盖。
                backupRemoteBeforeOverwrite(client, url, remote.content)
            }
            WebDavSyncPayload.applyLocal(appContext, merge.merged, webdavUsername)

            var uploaded = false
            if (changed) {
                val write = client.updateFileContent(
                    remoteUrl = url,
                    content = mergedBytes,
                    expectedVersion = remote.version,
                    allowUnconditionalWrite = true,
                )
                val writeError = write.exceptionOrNull()
                if (writeError is WebDavContentConflictException && attempt < MAX_ATTEMPTS - 1) {
                    return@repeat
                }
                val result = write.getOrThrow()
                storage.saveLastRemoteFingerprint(result.fingerprint)
                uploaded = true
            } else {
                storage.saveLastRemoteFingerprint(remote.fingerprint)
            }
            storage.saveLastSyncTime(System.currentTimeMillis())
            return WebDavSyncResult(
                addedFavorites = merge.addedFavorites,
                addedPlaylistTracks = 0,
                addedHistory = merge.addedHistory,
                addedArtists = merge.addedArtists,
                uploaded = uploaded,
                initialUpload = false,
            )
        }
        error("WebDAV 同步失败：远端持续被其他设备修改，请稍后重试")
    }

    private fun uploadLocalSnapshot(): WebDavSyncResult {
        // 云歌单镜像损坏时本地快照缺云歌单，无条件覆盖会把远端清掉；
        // 先正常同步一次（从远端合并恢复镜像）再备份。
        if (WebDavCloudPlaylistsStore.isCorrupt(appContext)) {
            error("本地云歌单镜像已损坏，已中止备份覆盖远端；请先执行一次同步恢复")
        }
        val client = requireClient()
        val url = requireRemoteUrl()
        val local = WebDavSyncPayload.localSnapshot(
            appContext,
            storage.getUsername(),
            storage.getDeviceId(),
            storage.getDeviceName(),
        )
        // 手动备份是无条件覆盖：先把现有远端原样存到 .bak 再覆盖；
        // 远端不存在则无需备份，其他读取错误直接中止。
        val existing = client.getFileContent(url)
        existing.getOrNull()?.let { backupRemoteBeforeOverwrite(client, url, it.content) }
        existing.exceptionOrNull()?.let { error ->
            if (error !is WebDavFileNotFoundException) throw error
        }
        val bytes = WebDavLyraProto.encodeGzip(WebDavLyraProto.fromInternal(local))
        val write = client.updateFileContent(
            remoteUrl = url,
            content = bytes,
            expectedVersion = null,
            allowUnconditionalWrite = true,
        )
        val result = write.getOrThrow()
        storage.saveLastRemoteFingerprint(result.fingerprint)
        storage.saveLastSyncTime(System.currentTimeMillis())
        return WebDavSyncResult(
            addedFavorites = local.playlists
                .firstOrNull { it.id == WebDavLyraCodec.FAVORITES_PLAYLIST_ID }
                ?.songs.orEmpty().size,
            addedPlaylistTracks = 0,
            uploaded = true,
            initialUpload = false,
            backup = true,
        )
    }

    /**
     * 覆盖远端快照前，把现有内容原样上传到同目录的 `.bak` 文件
     * （覆盖上一份 .bak）。备份失败抛错，调用方必须中止覆盖——
     * Proto 回写剥离未建模字段是不可逆的，没有备份就等于毁数据。
     */
    private fun backupRemoteBeforeOverwrite(
        client: WebDavApiClient,
        remoteUrl: String,
        existingContent: ByteArray,
    ) {
        if (existingContent.isEmpty()) return
        val backupUrl = remoteUrl.substringBefore('?') + ".bak" +
            remoteUrl.substringAfter('?', missingDelimiterValue = "")
                .takeIf(String::isNotEmpty)?.let { "?$it" }.orEmpty()
        client.updateFileContent(
            remoteUrl = backupUrl,
            content = existingContent,
            mediaType = "application/octet-stream",
            allowUnconditionalWrite = true,
        ).getOrElse { error ->
            throw java.io.IOException(
                "覆盖远端前备份失败，已中止同步以免丢失远端数据：${error.message}",
                error,
            )
        }
    }

    private fun requireClient(): WebDavApiClient {
        if (!storage.isConfigured()) error("WebDAV 未配置")
        return WebDavApiClient(
            context = appContext,
            username = storage.getUsername().orEmpty(),
            password = storage.getPassword().orEmpty(),
            allowInsecureTls = storage.isAllowInsecureTls(),
        )
    }

    private fun requireRemoteUrl(): String =
        storage.getRemoteFileUrl() ?: error("WebDAV 未配置")
}