package com.lladlam.melox.core.sync.webdav

import android.content.Context
import android.util.Log
import com.lladlam.melox.core.music.provider.MeloXUnifiedFavorites
import java.io.IOException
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
    /** Non-fatal warning the UI should surface (backup failed, no ETag, …). */
    val warning: String? = null,
) {
    val message: String
        get() = buildString {
            append(
                when {
                    backup -> "WebDAV 备份成功" +
                        if (addedFavorites > 0) "，${addedFavorites} 首收藏" else ""
                    initialUpload -> "WebDAV 同步成功：初始备份已上传"
                    addedFavorites == 0 && addedHistory == 0 && addedArtists == 0 && !uploaded ->
                        "WebDAV 同步成功（无变化）"
                    else -> buildString {
                        append("WebDAV 同步成功")
                        if (addedFavorites > 0) append("，新增 ${addedFavorites} 首收藏")
                        if (addedHistory > 0) append("，新增 ${addedHistory} 条听歌历史")
                        if (addedArtists > 0) append("，新增 ${addedArtists} 位艺人")
                    }
                },
            )
            warning?.let { append("（").append(it).append("）") }
        }
}

/** Sync is paused because the configured account differs from the account
 *  the local synced data belongs to. UI must offer merge/replace/clear. */
class WebDavAccountChangePendingException(message: String) : IOException(message)

enum class WebDavAccountChangeChoice {
    /** Keep local data and merge it into the new account. */
    MERGE,
    /** Discard local synced data, then pull the new account's remote. */
    REPLACE_WITH_REMOTE,
    /** Discard local synced data and overwrite the remote with the empty
     *  local state (start completely fresh on the new account). */
    START_FRESH,
}

/**
 * Two-way sync against a single WebDAV snapshot whose format is **Lyra 官方
 * SyncData JSON**（字段名、歌曲身份、系统歌单 id 均与 Lyra 一致），同一账号
 * 下 MeloX 与 Lyra 可互相同步。
 *
 * Safety properties:
 *  - account isolation: a different account never auto-merges the previous
 *    account's local data (see [WebDavStorage]);
 *  - upload-before-apply: local stores are only overwritten after the
 *    merged snapshot is safely on the server (or known unchanged);
 *  - conflict retry re-reads the local snapshot and recomputes its
 *    fingerprint, so a retry cannot fail on its own previous apply or roll
 *    back merged data with a stale snapshot;
 *  - atomic upload (temp file + MOVE) with .bak fallback; a failed .bak
 *    write warns instead of bricking sync forever;
 *  - empty/corrupt remote recovers from .bak when possible;
 *  - dirty flag: changes during sync or lock contention are retried.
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
        private const val QUICK_SYNC_DEBOUNCE_MS = 15_000L
        private const val MAX_ATTEMPTS = 3

        @Volatile
        private var instance: WebDavSyncManager? = null

        fun get(context: Context): WebDavSyncManager = instance ?: synchronized(this) {
            instance ?: WebDavSyncManager(context).also { instance = it }
        }
    }

    fun storage(): WebDavStorage = storage

    /** True when UI must ask merge/replace/clear before any sync. */
    fun isAccountChangePending(): Boolean = storage.isSyncPausedForAccountChange()

    /**
     * Pending-change kind for UI copy: first bind with existing local data
     * vs account switch. While pending, auto/quick/manual sync all refuse
     * to run, so "暂不同步" never auto-merges.
     */
    fun accountChangeState(): WebDavAccountChangeState = storage.accountChangeState()

    suspend fun performSync(): Result<WebDavSyncResult> = withContext(Dispatchers.IO) {
        if (!mutex.tryLock()) {
            // Never drop the request: mark dirty and retry shortly.
            storage.markSyncDirty()
            scheduleRetry()
            return@withContext Result.failure(
                WebDavSyncInProgressException("WebDAV 同步正在进行中，已排队重试"),
            )
        }
        try {
            performSyncLocked()
        } finally {
            mutex.unlock()
        }
    }

    /** Caller must hold [mutex]. */
    private fun performSyncLocked(allowPendingAccount: Boolean = false): Result<WebDavSyncResult> {
        val generation = storage.syncDirtyGeneration()
        val result = runCatching { syncLocked(allowPendingAccount) }
        if (result.isSuccess) {
            if (!storage.clearSyncDirtyIfUnchanged(generation)) {
                // Local data changed while syncing: sync again.
                scheduleQuickSync()
            }
            // Non-suspend + sync mutex held: schedule the mirror flush on
            // its own scope instead of calling the suspend flush here.
            runCatching { MeloXUnifiedFavorites.scheduleMirrorFlush(appContext) }
        }
        return result
    }

    /** 手动备份：以本地数据覆盖远端快照。 */
    suspend fun backupNow(): Result<WebDavSyncResult> = withContext(Dispatchers.IO) {
        if (!mutex.tryLock()) {
            storage.markSyncDirty()
            scheduleRetry()
            return@withContext Result.failure(
                WebDavSyncInProgressException("WebDAV 同步正在进行中，已排队重试"),
            )
        }
        try {
            backupLocked()
        } finally {
            mutex.unlock()
        }
    }

    /** Caller must hold [mutex]. */
    private fun backupLocked(allowPendingAccount: Boolean = false): Result<WebDavSyncResult> =
        runCatching { uploadLocalSnapshot(allowPendingAccount) }

    /** 手动恢复：拉取远端快照并合并进本地，不覆盖远端。 */
    suspend fun restoreNow(): Result<WebDavSyncResult> = withContext(Dispatchers.IO) {
        if (!mutex.tryLock()) {
            return@withContext Result.failure(
                WebDavSyncInProgressException("WebDAV 同步正在进行中，已跳过"),
            )
        }
        try {
            runCatching {
                requireAccountResolved()
                val client = requireClient()
                val url = requireRemoteUrl()
                val remote = fetchRemoteWithBackupRecovery(client, url)
                val local = localSnapshot()
                val merge = WebDavSyncPayload.merge(local, remote.snapshot)
                WebDavSyncPayload.applyLocal(
                    appContext, merge.merged, storage.getUsername(),
                    accountFingerprint = storage.currentAccountFingerprint(),
                    knownRemoteModifiedAts = merge.remoteCloudPlaylistModifiedAts,
                )
                storage.saveLastSyncTime(System.currentTimeMillis())
                remote.warning?.let { storage.saveLastSyncWarning(it) }
                WebDavSyncResult(
                    addedFavorites = merge.addedFavorites,
                    addedHistory = merge.addedHistory,
                    addedArtists = merge.addedArtists,
                    uploaded = false,
                    initialUpload = false,
                    warning = remote.warning,
                )
            }
        } finally {
            mutex.unlock()
        }
    }

    /**
     * Explicit recovery: merge the `.bak` snapshot into local data and (by
     * default) write the result back to the main remote file. This is the
     * escape hatch when the main file is corrupt and auto-recovery could
     * not be trusted.
     */
    suspend fun restoreFromBackup(uploadToRemote: Boolean = true): Result<WebDavSyncResult> =
        withContext(Dispatchers.IO) {
            if (!mutex.tryLock()) {
                return@withContext Result.failure(
                    WebDavSyncInProgressException("WebDAV 同步正在进行中，已跳过"),
                )
            }
            try {
                runCatching {
                    requireAccountResolved()
                    val client = requireClient()
                    val url = requireRemoteUrl()
                    val backup = client.getFileContent(backupUrl(url)).getOrElse {
                        throw IOException("远端备份文件（.bak）不存在或无法读取", it)
                    }
                    val backupSnapshot = WebDavSyncPayload.decode(backup.content)
                        ?: throw IOException("远端备份文件（.bak）内容无效")
                    val merge = WebDavSyncPayload.merge(localSnapshot(), backupSnapshot)
                    var uploaded = false
                    if (uploadToRemote) {
                        // Write back in the backup's format; never touch .bak
                        // itself, so the recovery source survives the restore.
                        val bytes = WebDavSyncPayload.encodeForRemote(
                            merge.merged,
                            remoteIsJson = !WebDavLyraCodec.looksLikeGzip(backup.content),
                        )
                        val existing = client.getFileContent(url).getOrNull()
                        client.updateFileContentAtomic(
                            remoteUrl = url,
                            content = bytes,
                            expectedVersion = existing?.version,
                            allowUnconditionalWrite = existing?.version?.hasConditionToken() != true,
                            tempNameHint = storage.getDeviceId(),
                        ).getOrThrow()
                        uploaded = true
                    }
                    WebDavSyncPayload.applyLocal(
                        appContext, merge.merged, storage.getUsername(),
                        accountFingerprint = storage.currentAccountFingerprint(),
                        knownRemoteModifiedAts = merge.remoteCloudPlaylistModifiedAts,
                    )
                    storage.saveLastSyncTime(System.currentTimeMillis())
                    WebDavSyncResult(
                        addedFavorites = merge.addedFavorites,
                        addedHistory = merge.addedHistory,
                        addedArtists = merge.addedArtists,
                        uploaded = uploaded,
                        initialUpload = false,
                        warning = "已从远端备份（.bak）恢复",
                    )
                }
            } finally {
                mutex.unlock()
            }
        }

    /**
     * Resolve a pending account change per the user's choice, then sync.
     * MERGE keeps local data; REPLACE_WITH_REMOTE discards local synced
     * data and pulls the new account; START_FRESH discards local data and
     * overwrites the new account's remote with the empty local state.
     */
    suspend fun resolveAccountChange(
        choice: WebDavAccountChangeChoice,
    ): Result<WebDavSyncResult> = withContext(Dispatchers.IO) {
        // Whole flow under the sync mutex (waiting for any in-flight sync):
        // clearing local data outside the lock let an in-flight old-account
        // sync apply/write back after the clear.
        mutex.lock()
        try {
            if (!storage.isSyncPausedForAccountChange()) {
                return@withContext performSyncLocked()
            }
            val pendingFingerprint = storage.pendingAccountFingerprint()
            val boundFingerprint = storage.boundAccountFingerprint()
            val username = storage.getUsername()
            when (choice) {
                WebDavAccountChangeChoice.MERGE -> {
                    // Local profile follows the data into the new account.
                    WebDavAccountProfileStore.migrateProfile(
                        appContext, boundFingerprint, pendingFingerprint,
                    )
                    val result = performSyncLocked(allowPendingAccount = true)
                    if (result.isSuccess) {
                        storage.acceptPendingAccount()
                        username?.let {
                            WebDavAccountProfileStore.rememberActiveUsername(appContext, it)
                        }
                    } else {
                        // Pending NOT consumed: dialog stays, sync stays
                        // paused, user can retry or pick another choice.
                        storage.restorePendingAccount(pendingFingerprint)
                    }
                    result
                }
                WebDavAccountChangeChoice.REPLACE_WITH_REMOTE,
                WebDavAccountChangeChoice.START_FRESH,
                -> {
                    // Snapshot for best-effort restore if the sync/backup
                    // fails, so a failed replace does not strand the user
                    // with cleared local data and a still-pending account.
                    val preClear = runCatching { localSnapshot() }.getOrNull()
                    WebDavSyncPayload.clearLocalSyncedData(appContext)
                    WebDavAccountProfileStore.clearForAccountChange(
                        appContext,
                        listOf(boundFingerprint, pendingFingerprint),
                        username,
                    )
                    val result = if (choice == WebDavAccountChangeChoice.REPLACE_WITH_REMOTE) {
                        performSyncLocked(allowPendingAccount = true)
                    } else {
                        backupLocked(allowPendingAccount = true)
                    }
                    if (result.isSuccess) {
                        storage.acceptPendingAccount()
                        username?.let {
                            WebDavAccountProfileStore.rememberActiveUsername(appContext, it)
                        }
                    } else {
                        storage.restorePendingAccount(pendingFingerprint)
                        if (preClear != null) {
                            runCatching {
                                WebDavSyncPayload.applyLocal(
                                    appContext, preClear, username,
                                    accountFingerprint = boundFingerprint,
                                    knownRemoteModifiedAts =
                                        preClear.knownRemoteCloudPlaylistModifiedAts,
                                )
                                if (preClear.profileUpdatedAt > 0L && username != null) {
                                    WebDavAccountProfileStore.applySyncedProfile(
                                        appContext, username,
                                        preClear.profileDisplayName,
                                        preClear.profileAvatarBase64,
                                        preClear.profileUpdatedAt,
                                        fingerprint = boundFingerprint,
                                    )
                                }
                            }.onFailure {
                                Log.w(TAG, "换号失败后恢复本地数据失败", it)
                            }
                        }
                    }
                    result
                }
            }
        } finally {
            mutex.unlock()
        }
    }

    /** 前台自动同步：已配置、开启自动同步且（有脏数据或距上次超过阈值）时执行。 */
    suspend fun maybeAutoSync() {
        if (!storage.isConfigured() || !storage.isAutoSyncEnabled()) return
        if (storage.isSyncPausedForAccountChange()) return
        val due = System.currentTimeMillis() - storage.getLastSyncTime() >= AUTO_SYNC_INTERVAL_MS
        if (!due && !storage.isSyncDirty()) return
        performSync().exceptionOrNull()?.let {
            if (it !is WebDavSyncInProgressException) {
                Log.w(TAG, "WebDAV 后台同步失败: ${it.message}", it)
            }
        }
    }

    /** Local synced data changed: mark dirty + debounced quick sync. */
    fun markLocalDataChanged() {
        storage.markSyncDirty()
        scheduleQuickSync()
    }

    /** Mark dirty without scheduling (high-frequency changes like plays). */
    fun markSyncDirtyOnly() {
        storage.markSyncDirty()
    }

    /**
     * 本地数据变更后的近实时同步：15 秒去抖，仅当 WebDAV 已配置且开启
     * 自动同步时执行。脏标记先落盘，进程被杀也不会丢这次变更。
     */
    fun scheduleQuickSync() {
        storage.markSyncDirty()
        if (!storage.isConfigured() || !storage.isAutoSyncEnabled()) return
        if (storage.isSyncPausedForAccountChange()) return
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

    private fun scheduleRetry() {
        quickSyncScope.launch {
            delay(2_000L)
            if (storage.isSyncDirty() && storage.isConfigured() &&
                !storage.isSyncPausedForAccountChange()
            ) {
                performSync()
            }
        }
    }

    private fun localSnapshot(): WebDavSyncPayload.LyraSyncData =
        WebDavSyncPayload.localSnapshot(
            appContext,
            storage.getUsername(),
            storage.getDeviceId(),
            storage.getDeviceName(),
            accountFingerprint = storage.currentAccountFingerprint(),
        )

    private fun requireAccountResolved(allowPendingAccount: Boolean = false) {
        storage.bindLegacyAccountIfNeeded()
        if (!allowPendingAccount && storage.isSyncPausedForAccountChange()) {
            throw WebDavAccountChangePendingException(
                "WebDAV 账号已变更，本地数据属于上一个账号；请选择合并、替换或清空后再同步",
            )
        }
    }

    private class RemoteFetch(
        val snapshot: WebDavSyncPayload.LyraSyncData,
        val version: WebDavApiClient.ConcurrencyToken?,
        val rawContent: ByteArray,
        val warning: String?,
        /** Legacy MeloX format: rebuild remote from local (one-time migration). */
        val legacyFormat: Boolean = false,
        /** Remote snapshot is JSON (vs GZIP proto): write back as JSON so
         *  raw unknown JSON segments survive the rewrite. */
        val remoteIsJson: Boolean = false,
    )

    /**
     * Fetch + decode the remote, recovering from `.bak` when the main file
     * is empty or corrupt. A 0-byte main file with no usable backup is
     * treated as an empty snapshot (upload local) instead of bricking sync;
     * a corrupt non-empty file with no usable backup aborts so we never
     * overwrite data we could not read.
     */
    private fun fetchRemoteWithBackupRecovery(
        client: WebDavApiClient,
        url: String,
    ): RemoteFetch {
        val remote = client.getFileContent(url).getOrThrow()
        if (remote.content.isNotEmpty()) {
            val decoded = runCatching { WebDavSyncPayload.decode(remote.content) }
            decoded.getOrNull()?.let { snapshot ->
                return RemoteFetch(
                    snapshot, remote.version, remote.content, warning = null,
                    remoteIsJson = !WebDavLyraCodec.looksLikeGzip(remote.content),
                )
            }
            if (decoded.isSuccess) {
                // Positively identified legacy MeloX format.
                return RemoteFetch(
                    snapshot = WebDavSyncPayload.emptySnapshot(
                        storage.getDeviceId(),
                        storage.getDeviceName(),
                    ),
                    version = remote.version,
                    rawContent = remote.content,
                    warning = null,
                    legacyFormat = true,
                    remoteIsJson = true,
                )
            }
            // Corrupt main file: try the backup before giving up.
            val backup = tryReadBackup(client, url)
            if (backup != null) {
                return RemoteFetch(
                    snapshot = backup,
                    version = remote.version,
                    rawContent = remote.content,
                    warning = "远端同步文件已损坏，已从备份（.bak）恢复",
                    // Write back in the backup's format so its raw segments survive.
                    remoteIsJson = backup.passthrough?.let {
                        it.topJson.isNotEmpty() || it.nestedJson.isNotEmpty()
                    } ?: !WebDavLyraCodec.looksLikeGzip(remote.content),
                )
            }
            throw decoded.exceptionOrNull()
                ?: IOException("远端备份内容无法识别，已中止同步以免覆盖远端")
        }
        // 0-byte main file (interrupted upload on some other client).
        val backup = tryReadBackup(client, url)
        return if (backup != null) {
            RemoteFetch(
                snapshot = backup,
                version = remote.version,
                rawContent = remote.content,
                warning = "远端同步文件为空，已从备份（.bak）恢复",
                remoteIsJson = true,
            )
        } else {
            RemoteFetch(
                snapshot = WebDavSyncPayload.emptySnapshot(
                    storage.getDeviceId(),
                    storage.getDeviceName(),
                ),
                version = remote.version,
                rawContent = remote.content,
                warning = "远端同步文件为空，已按空快照合并本机数据",
                remoteIsJson = true,
            )
        }
    }

    private fun tryReadBackup(
        client: WebDavApiClient,
        url: String,
    ): WebDavSyncPayload.LyraSyncData? {
        val backup = client.getFileContent(backupUrl(url)).getOrNull() ?: return null
        if (backup.content.isEmpty()) return null
        return runCatching { WebDavSyncPayload.decode(backup.content) }.getOrNull()
    }

    private fun backupUrl(remoteUrl: String): String =
        remoteUrl.substringBefore('?') + ".bak" +
            remoteUrl.substringAfter('?', missingDelimiterValue = "")
                .takeIf(String::isNotEmpty)?.let { "?$it" }.orEmpty()

    private fun syncLocked(allowPendingAccount: Boolean = false): WebDavSyncResult {
        requireAccountResolved(allowPendingAccount)
        val client = requireClient()
        val url = requireRemoteUrl()
        var lastWarning: String? = null

        repeat(MAX_ATTEMPTS) { attempt ->
            // Fresh local snapshot + fingerprint every attempt: a conflict
            // retry must not reuse a stale snapshot or compare against a
            // fingerprint its own previous apply already changed.
            val local = localSnapshot()
            val localFingerprint = WebDavSyncPayload.localFingerprint(local)

            val remoteResult = client.getFileContent(url)
            remoteResult.exceptionOrNull()?.let { error ->
                if (error is WebDavFileNotFoundException) {
                    val protoPassthrough = local.passthrough?.let {
                        it.topProto.isNotEmpty() || it.nestedProto.isNotEmpty()
                    } == true
                    val bytes = WebDavSyncPayload.encodeForRemote(
                        local,
                        remoteIsJson = !protoPassthrough,
                    )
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
                    storage.saveLastSyncWarning(null)
                    return WebDavSyncResult(
                        addedFavorites = 0,
                        uploaded = true,
                        initialUpload = true,
                    )
                }
                throw error
            }

            // Reuse the fetch above by decoding here (with .bak recovery).
            val remote = decodeFetched(client, url, remoteResult.getOrThrow())
            lastWarning = remote.warning
            val merge = if (remote.legacyFormat) {
                WebDavSyncPayload.MergeResult(
                    merged = local,
                    addedFavorites = 0,
                    addedHistory = 0,
                    addedArtists = 0,
                )
            } else {
                WebDavSyncPayload.merge(local, remote.snapshot)
            }

            if (WebDavSyncPayload.localFingerprint(localSnapshot()) != localFingerprint) {
                // User edited local data during the fetch: re-merge fresh
                // instead of failing or overwriting their edit.
                storage.markSyncDirty()
                if (attempt < MAX_ATTEMPTS - 1) return@repeat
                scheduleQuickSync()
                error("本地数据在同步期间发生了变化，已排队重新同步")
            }

            val changed = remote.legacyFormat ||
                remote.warning != null ||
                !WebDavSyncPayload.sameRemoteContent(remote.snapshot, merge.merged)
            var uploaded = false
            if (changed) {
                // .bak first, but a backup failure warns instead of bricking
                // sync forever (servers that reject .bak names exist).
                backupRemoteBeforeOverwrite(client, url, remote.rawContent)?.let { warning ->
                    lastWarning = listOfNotNull(lastWarning, warning).joinToString("；")
                }
                val mergedBytes = WebDavSyncPayload.encodeForRemote(
                    merge.merged,
                    remoteIsJson = remote.remoteIsJson,
                )
                val unconditional = remote.version?.hasConditionToken() != true
                if (unconditional) {
                    lastWarning = listOfNotNull(
                        lastWarning,
                        "服务器未提供 ETag，本次为无条件覆盖，并发修改可能被覆盖",
                    ).joinToString("；")
                }
                val write = client.updateFileContentAtomic(
                    remoteUrl = url,
                    content = mergedBytes,
                    expectedVersion = remote.version,
                    allowUnconditionalWrite = unconditional,
                    tempNameHint = storage.getDeviceId(),
                )
                val writeError = write.exceptionOrNull()
                if (writeError is WebDavContentConflictException && attempt < MAX_ATTEMPTS - 1) {
                    return@repeat
                }
                val result = write.getOrThrow()
                storage.saveLastRemoteFingerprint(result.fingerprint)
                uploaded = true
            }

            if (WebDavSyncPayload.localFingerprint(localSnapshot()) != localFingerprint) {
                storage.markSyncDirty()
                if (attempt < MAX_ATTEMPTS - 1) return@repeat
                scheduleQuickSync()
                error("本地数据在同步期间发生了变化，已排队重新同步")
            }

            // Apply only after the merged snapshot is safely uploaded (or
            // known identical to the remote).
            WebDavSyncPayload.applyLocal(
                appContext, merge.merged, storage.getUsername(),
                accountFingerprint = storage.currentAccountFingerprint(),
                knownRemoteModifiedAts = merge.remoteCloudPlaylistModifiedAts,
            )
            storage.saveLastSyncTime(System.currentTimeMillis())
            storage.saveLastSyncWarning(lastWarning)
            return WebDavSyncResult(
                addedFavorites = merge.addedFavorites,
                addedHistory = merge.addedHistory,
                addedArtists = merge.addedArtists,
                uploaded = uploaded,
                initialUpload = false,
                warning = lastWarning,
            )
        }
        error("WebDAV 同步失败：远端持续被其他设备修改，请稍后重试")
    }

    private fun decodeFetched(
        client: WebDavApiClient,
        url: String,
        remote: WebDavApiClient.RemoteFileSnapshot,
    ): RemoteFetch {
        if (remote.content.isNotEmpty()) {
            val decoded = runCatching { WebDavSyncPayload.decode(remote.content) }
            decoded.getOrNull()?.let {
                return RemoteFetch(
                    it, remote.version, remote.content, warning = null,
                    remoteIsJson = !WebDavLyraCodec.looksLikeGzip(remote.content),
                )
            }
            if (decoded.isSuccess) {
                return RemoteFetch(
                    snapshot = WebDavSyncPayload.emptySnapshot(
                        storage.getDeviceId(),
                        storage.getDeviceName(),
                    ),
                    version = remote.version,
                    rawContent = remote.content,
                    warning = null,
                    legacyFormat = true,
                    remoteIsJson = true,
                )
            }
            val backup = tryReadBackup(client, url)
            if (backup != null) {
                return RemoteFetch(
                    snapshot = backup,
                    version = remote.version,
                    rawContent = remote.content,
                    warning = "远端同步文件已损坏，已从备份（.bak）恢复",
                    // Write back in the backup's format so its raw segments survive.
                    remoteIsJson = backup.passthrough?.let {
                        it.topJson.isNotEmpty() || it.nestedJson.isNotEmpty()
                    } ?: !WebDavLyraCodec.looksLikeGzip(remote.content),
                )
            }
            throw decoded.exceptionOrNull()
                ?: IOException("远端备份内容无法识别，已中止同步以免覆盖远端")
        }
        val backup = tryReadBackup(client, url)
        return if (backup != null) {
            RemoteFetch(
                snapshot = backup,
                version = remote.version,
                rawContent = remote.content,
                warning = "远端同步文件为空，已从备份（.bak）恢复",
                remoteIsJson = true,
            )
        } else {
            RemoteFetch(
                snapshot = WebDavSyncPayload.emptySnapshot(
                    storage.getDeviceId(),
                    storage.getDeviceName(),
                ),
                version = remote.version,
                rawContent = remote.content,
                warning = "远端同步文件为空，已按空快照合并本机数据",
                remoteIsJson = true,
            )
        }
    }

    private fun uploadLocalSnapshot(allowPendingAccount: Boolean = false): WebDavSyncResult {
        requireAccountResolved(allowPendingAccount)
        // 云歌单镜像损坏时本地快照缺云歌单，无条件覆盖会把远端清掉；
        // 先正常同步一次（从远端合并恢复镜像）再备份。
        if (WebDavCloudPlaylistsStore.isCorrupt(appContext)) {
            error("本地云歌单镜像已损坏，已中止备份覆盖远端；请先执行一次同步恢复")
        }
        val client = requireClient()
        val url = requireRemoteUrl()
        var local = localSnapshot()
        var warning: String? = null
        val existing = client.getFileContent(url)
        var remoteIsJson = false
        existing.getOrNull()?.let { remote ->
            backupRemoteBeforeOverwrite(client, url, remote.content)?.let { w -> warning = w }
            remoteIsJson = !WebDavLyraCodec.looksLikeGzip(remote.content)
            // Backup overwrites the snapshot with local data, but Lyra-only
            // unknown segments from the current remote must survive it.
            // START_FRESH (allowPendingAccount) must not carry the old
            // account's segments into the fresh snapshot.
            if (!allowPendingAccount) {
                runCatching { WebDavSyncPayload.decode(remote.content) }.getOrNull()
                    ?.let { decoded ->
                        local = WebDavSyncPayload.carryRemotePassthrough(local, decoded)
                    }
            }
        }
        existing.exceptionOrNull()?.let { error ->
            if (error !is WebDavFileNotFoundException) throw error
        }
        val bytes = WebDavSyncPayload.encodeForRemote(local, remoteIsJson = remoteIsJson)
        val write = client.updateFileContentAtomic(
            remoteUrl = url,
            content = bytes,
            expectedVersion = existing.getOrNull()?.version,
            allowUnconditionalWrite = true,
            tempNameHint = storage.getDeviceId(),
        )
        val result = write.getOrThrow()
        storage.saveLastRemoteFingerprint(result.fingerprint)
        storage.saveLastSyncTime(System.currentTimeMillis())
        storage.saveLastSyncWarning(warning)
        // The uploaded snapshot is now the remote state: local cloud
        // playlists in it are remote-known from here on.
        WebDavCloudPlaylistsStore.saveKnownRemoteState(
            appContext,
            local.playlists
                .filter { it.id != WebDavLyraCodec.FAVORITES_PLAYLIST_ID }
                .associate { it.id to it.modifiedAt },
        )
        return WebDavSyncResult(
            addedFavorites = local.playlists
                .firstOrNull { it.id == WebDavLyraCodec.FAVORITES_PLAYLIST_ID }
                ?.songs.orEmpty().size,
            uploaded = true,
            initialUpload = false,
            backup = true,
            warning = warning,
        )
    }

    /**
     * Best-effort `.bak` of the current remote before overwriting. Returns a
     * warning string on failure instead of aborting: servers that reject
     * `.bak` (extension whitelist/quota/WAF) previously bricked every sync.
     */
    private fun backupRemoteBeforeOverwrite(
        client: WebDavApiClient,
        remoteUrl: String,
        existingContent: ByteArray,
    ): String? {
        if (existingContent.isEmpty()) return null
        // Never overwrite .bak with content we cannot decode: on the
        // restore-from-.bak path the main file is corrupt by definition,
        // and copying it over .bak would destroy the only good backup.
        // Legacy-format mains are skipped too (decode returns null).
        val decodable = runCatching { WebDavSyncPayload.decode(existingContent) }
            .getOrNull() != null
        if (!decodable) {
            return "远端主文件无法解析，已保留原备份（.bak）未覆盖"
        }
        val result = client.updateFileContent(
            remoteUrl = backupUrl(remoteUrl),
            content = existingContent,
            mediaType = "application/octet-stream",
            allowUnconditionalWrite = true,
        )
        return result.exceptionOrNull()?.let { error ->
            Log.w(TAG, "覆盖远端前备份失败，继续同步: ${error.message}", error)
            "远端备份（.bak）写入失败：${error.message}"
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
