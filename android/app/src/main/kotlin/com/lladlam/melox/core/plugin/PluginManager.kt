package com.lladlam.melox.core.plugin

import com.lladlam.melox.core.music.model.SourceId
import com.lladlam.melox.core.music.provider.MusicProvider
import com.lladlam.melox.core.music.provider.MusicProviderRegistry
import java.io.Closeable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Lifecycle owner. All calls perform disk/runtime work and must run off the main thread. */
class PluginManager(
    private val store: PluginRepository,
    private val registry: MusicProviderRegistry,
    private val factory: ProviderFactory,
    private val readPersistentDiagnostics: (SourceId) -> List<String> = { emptyList() },
    private val erasePersistentDiagnostics: (SourceId) -> Unit = {},
) : Closeable {
    fun interface ProviderFactory {
        /** Must fully load/check the entry and declared capabilities before returning. */
        fun prepare(plugin: PluginArchiveReader.Package): LoadedProvider
    }

    data class LoadedProvider(val provider: MusicProvider, val resources: Closeable)
    enum class Status { Disabled, Enabled, Failed }
    data class State(
        val manifest: PluginManifest,
        val status: Status,
        val error: String? = null,
        val publisher: PluginPackageTrust.Publisher? = null,
        val archiveSha256: String = "",
        val integrityChecked: Boolean = false,
        /** Consecutive enable/restore failures; reset by a successful enable or explicit clearing. */
        val failureCount: Int = 0,
        /** True once the circuit breaker tripped: restore skips this plugin until the user acts. */
        val autoDisabled: Boolean = false,
    )

    private val lock = Any()
    private val loaded = mutableMapOf<SourceId, LoadedProvider>()
    private val state = MutableStateFlow<Map<SourceId, State>>(emptyMap())
    val plugins = state.asStateFlow()
    private val damaged = MutableStateFlow<List<PluginPackageStore.Installed>>(emptyList())
    val damagedPackages = damaged.asStateFlow()
    private val recoveryIssue = MutableStateFlow<String?>(null)
    val recoveryError = recoveryIssue.asStateFlow()
    // In-memory overlay of the persisted counters, so the breaker still works
    // within this process even if a counter write fails.
    private val failureCounts = mutableMapOf<SourceId, Int>()
    private val autoDisabledSources = mutableSetOf<SourceId>()
    // Set by resetEnabledState so a failed counter-file clear cannot resurrect
    // stale counts from disk later in this process.
    private var failureCountsCleared = false

    fun resetEnabledState() = synchronized(lock) {
        checkOpen()
        store.setEnabledSources(emptySet())
        runCatching { store.clearFailureCounts() }
        failureCounts.clear()
        failureCountsCleared = true
        autoDisabledSources.clear()
        loaded.forEach { (source, item) -> registry.unregisterDynamic(source); runCatching { item.resources.close() } }
        loaded.clear()
        recoveryIssue.value = null
        restore()
    }
    fun publisherFingerprint(source: SourceId): String? = synchronized(lock) { store.publisherFingerprint(source) }
    fun trustRecordCorrupt(source: SourceId): Boolean = synchronized(lock) {
        runCatching { store.trustRecordCorrupt(source) }.getOrDefault(false)
    }
    /** Deletes the local publisher trust (TOFU) record so a corrupt record can be re-established by re-importing. */
    fun resetPublisherTrust(source: SourceId): Boolean = synchronized(lock) {
        checkOpen()
        store.resetPublisherTrust(source)
    }
    /** Returns true when a quarantined copy actually existed and was removed. */
    fun dismissDamaged(storageKey: String): Boolean = synchronized(lock) {
        val removed = store.dismissDamaged(storageKey)
        damaged.value = damaged.value.filterNot { it.storageKey == storageKey }
        removed
    }
    /** Returns true when an unfinished-update recovery record actually existed and was removed. */
    fun dismissTransaction(storageKey: String): Boolean = synchronized(lock) {
        val removed = store.dismissTransaction(storageKey)
        damaged.value = damaged.value.filterNot { it.storageKey == storageKey }
        removed
    }
    /** Re-scans stored packages, retrying quarantine moves and transaction recovery. */
    fun refreshDamagedPackages(): List<PluginPackageStore.Installed> = synchronized(lock) {
        checkOpen()
        val found = store.installed().filter { it.manifest == null }
        damaged.value = found
        found
    }
    fun diagnostics(source: SourceId): List<String> = synchronized(lock) {
        val entry = state.value[source] ?: return@synchronized listOf("该插件未安装或已被卸载")
        buildList {
            add("插件：${entry.manifest.name}（${source.value}）")
            add("版本 ${entry.manifest.version} · 插件 API ${entry.manifest.apiVersion}")
            val statusLabel = when (entry.status) {
                Status.Enabled -> "已启用"
                Status.Disabled -> "已禁用"
                Status.Failed -> "启用失败（连续失败 ${entry.failureCount} 次）"
            }
            add("状态：$statusLabel")
            if (entry.autoDisabled) add("已因连续启用失败自动禁用，清除失败记录后可重新启用")
            entry.error?.let { add("最近错误：${PluginErrors.message(it)}") }
            runCatching { readPersistentDiagnostics(source) }.fold(
                onSuccess = { addAll(it) }, onFailure = { add("历史诊断记录无法读取，原文件已保留，可清除后重试") })
            val runtime = loaded[source]?.resources as? PluginRuntime
            runtime?.logs()?.takeLast(30)?.forEach {
                val level = when (it.level) {
                    "error" -> "错误"
                    "warn" -> "警告"
                    "info" -> "信息"
                    else -> "日志"
                }
                add("$level：${it.message}")
            }
            if (runtime == null) add("插件运行时当前未加载（未启用或启用失败）")
        }
    }
    fun clearDiagnostics(source: SourceId) = synchronized(lock) {
        checkOpen()
        erasePersistentDiagnostics(source)
        (loaded[source]?.resources as? PluginRuntime)?.clearLogs()
    }
    private var closed = false

    fun install(archive: ByteArray, approvedPublisherArchive: String? = null): PluginManifest = synchronized(lock) {
        checkOpen()
        val candidate = PluginArchiveReader.read(archive)
        if (store.read(candidate.manifest.sourceId) != null) throw PluginException("ALREADY_INSTALLED")
        val remembered = store.publisherFingerprint(candidate.manifest.sourceId)
        if (remembered != null &&
            remembered != (candidate.publisher?.fingerprint ?: PluginPackageTrust.UNSIGNED) &&
            approvedPublisherArchive != candidate.archiveSha256
        ) throw PluginException("PUBLISHER_CHANGE_APPROVAL_REQUIRED")
        store.setEnabledSources(store.enabledSources() - candidate.manifest.sourceId)
        val manifest = store.install(archive)
        resetFailureCount(manifest.sourceId)
        publish(State(manifest, Status.Disabled))
        manifest
    }

    fun restore(): List<PluginPackageStore.Installed> = synchronized(lock) {
        checkOpen()
        val installed = store.installed()
        damaged.value = installed.filter { it.manifest == null }
        val desired = try { store.enabledSources() } catch (error: Exception) {
            recoveryIssue.value = PluginErrors.describe(error)
            emptySet()
        }
        installed.forEach { item ->
            val manifest = item.manifest ?: return@forEach
            if (manifest.sourceId !in loaded) {
                val failures = failureCount(manifest.sourceId)
                when {
                    manifest.sourceId in desired && failures >= MAX_CONSECUTIVE_FAILURES -> {
                        // Circuit breaker: do not retry-restore a repeatedly failing
                        // plugin on every launch. It stays Failed/auto-disabled
                        // until the user clears the failure record or re-enables.
                        autoDisabledSources += manifest.sourceId
                        runCatching { store.setEnabledSources(store.enabledSources() - manifest.sourceId) }
                        publish(State(manifest, Status.Failed, "PLUGIN_AUTO_DISABLED"))
                    }
                    manifest.sourceId in desired -> {
                        publish(State(manifest, Status.Disabled))
                        try { enable(manifest.sourceId) }
                        catch (_: Exception) { /* enable() already published the Failed state */ }
                    }
                    failures >= MAX_CONSECUTIVE_FAILURES -> {
                        autoDisabledSources += manifest.sourceId
                        publish(State(manifest, Status.Failed, "PLUGIN_AUTO_DISABLED"))
                    }
                    failures > 0 -> publish(State(manifest, Status.Failed))
                    else -> publish(State(manifest, Status.Disabled))
                }
            }
        }
        installed
    }

    fun enable(source: SourceId) = synchronized(lock) {
        checkOpen()
        if (source in loaded) return@synchronized
        var manifest: PluginManifest? = state.value[source]?.manifest
        try {
            val plugin = store.read(source) ?: throw PluginException("NOT_INSTALLED")
            manifest = plugin.manifest
            val pinned = store.publisherFingerprint(source)
            if (pinned != null && pinned != (plugin.publisher?.fingerprint ?: PluginPackageTrust.UNSIGNED)) {
                throw PluginException("PUBLISHER_RECORD_MISMATCH")
            }
            val candidate = factory.prepare(plugin)
            try {
                if (candidate.provider.sourceId != source) throw PluginException("PROVIDER_IDENTITY_MISMATCH")
                registry.registerDynamic(candidate.provider, enabled = false)
                try {
                    store.setEnabledSources(store.enabledSources() + source)
                } catch (error: Throwable) {
                    registry.unregisterDynamic(source)
                    throw error
                }
                loaded[source] = candidate
                registry.setDynamicEnabled(source, true)
            } catch (error: Throwable) {
                runCatching { candidate.resources.close() }
                throw error
            }
            resetFailureCount(source)
            publish(State(plugin.manifest, Status.Enabled))
        } catch (error: Exception) {
            val failures = recordFailure(source)
            manifest?.let {
                publish(
                    State(
                        it, Status.Failed,
                        if (failures >= MAX_CONSECUTIVE_FAILURES) "PLUGIN_AUTO_DISABLED"
                        else PluginErrors.code(error),
                    ),
                )
            }
            throw error
        }
    }

    fun disable(source: SourceId) = synchronized(lock) {
        checkOpen()
        PluginOAuth.cancel(source)
        // A failed durable state write leaves the running provider unchanged.
        store.setEnabledSources(store.enabledSources() - source)
        registry.unregisterDynamic(source)
        loaded.remove(source)?.let { runCatching { it.resources.close() } }
        resetFailureCount(source)
        state.value[source]?.let { publish(it.copy(status = Status.Disabled, error = null)) }
    }

    /** Clears the consecutive-failure record (and auto-disable) without enabling the plugin. */
    fun clearFailure(source: SourceId) = synchronized(lock) {
        checkOpen()
        resetFailureCount(source)
        state.value[source]?.let {
            if (it.status == Status.Failed) publish(it.copy(status = Status.Disabled, error = null))
            else publish(it)
        }
    }

    fun update(source: SourceId, archive: ByteArray, approvedManifest: PluginManifest? = null, approvedPublisherArchive: String? = null): PluginManifest = synchronized(lock) {
        checkOpen()
        PluginOAuth.cancel(source)
        val previous = loaded[source]
        var candidate: LoadedProvider? = null
        try {
            val manifest = store.update(source, archive) { plugin ->
                val priorPackage = store.read(source) ?: throw PluginException("NOT_INSTALLED")
                PluginPackageTrust.requireUpdate(priorPackage, plugin, approvedPublisherArchive)
                val prior = priorPackage.manifest
                if (PluginPermissions.expands(prior, plugin.manifest) && approvedManifest != plugin.manifest) {
                    throw PluginException("PLUGIN_PERMISSION_APPROVAL_REQUIRED")
                }
                // Check even disabled upgrades so a broken entry does not replace the recoverable package.
                candidate = factory.prepare(plugin)
                if (candidate!!.provider.sourceId != source) throw PluginException("PROVIDER_IDENTITY_MISMATCH")
                val validation = com.lladlam.melox.core.music.provider.DynamicMusicProviders()
                validation.register(candidate!!.provider)
            }
            if (previous != null) {
                registry.replaceDynamic(candidate!!.provider)
                loaded[source] = candidate!!
                candidate = null
                runCatching { previous.resources.close() }
            }
            // A successfully validated new version starts with a clean failure record.
            resetFailureCount(source)
            publish(State(manifest, if (previous != null) Status.Enabled else Status.Disabled))
            manifest
        } finally {
            candidate?.let { runCatching { it.resources.close() } }
        }
    }

    fun uninstall(source: SourceId) = synchronized(lock) {
        disable(source)
        store.uninstall(source)
        state.value = state.value - source
        failureCounts.remove(source)
        autoDisabledSources.remove(source)
        // Persistent diagnostics belong to the removed identity; otherwise an
        // uninstalled plugin leaves a file no UI entry can reach.
        runCatching { erasePersistentDiagnostics(source) }
    }

    /** Revoke in-flight requests and playback generation after an account change. */
    fun accountChanged(source: SourceId) = synchronized(lock) {
        checkOpen()
        PluginOAuth.cancel(source)
        val old = loaded.remove(source) ?: return@synchronized
        registry.unregisterDynamic(source)
        runCatching { old.resources.close() }
        enable(source)
    }

    internal fun commitAccount(source: SourceId, expected: PluginManifest, action: () -> Unit) = synchronized(lock) {
        checkOpen()
        check(state.value[source]?.manifest == expected && source in loaded) { "plugin changed during login" }
        replaceAccountContext(source, action)
    }

    /** Withdraw and close the old context BEFORE changing credentials/selection. No request may
     * acquire the next account's credentials through a still-registered previous Provider.
     */
    internal fun changeAccount(source: SourceId, expected: PluginManifest, action: () -> Unit) = synchronized(lock) {
        checkOpen()
        check(state.value[source]?.manifest == expected) { "plugin changed during account operation" }
        PluginOAuth.cancel(source)
        replaceAccountContext(source, action)
    }

    private fun replaceAccountContext(source: SourceId, action: () -> Unit) {
        val previous = loaded.remove(source)
        if (previous != null) {
            registry.unregisterDynamic(source)
            runCatching { previous.resources.close() }
        }
        var primary: Throwable? = null
        try { action() }
        catch (failure: Throwable) { primary = failure; throw failure }
        finally {
            if (previous != null) {
                try { enable(source) }
                catch (failure: Throwable) { primary?.addSuppressed(failure) ?: throw failure }
            }
        }
    }

    /** Process shutdown frees runtime resources without altering the desired enabled state. */
    override fun close() = synchronized(lock) {
        if (closed) return@synchronized
        closed = true
        loaded.forEach { (source, item) ->
            registry.unregisterDynamic(source)
            runCatching { item.resources.close() }
        }
        loaded.clear()
        state.value = emptyMap()
    }

    private fun failureCount(source: SourceId): Int =
        failureCounts.getOrPut(source) {
            if (failureCountsCleared) 0
            else runCatching { store.failureCount(source) }.getOrDefault(0).coerceAtLeast(0)
        }

    /** Records one consecutive enable/restore failure; trips the breaker at the threshold. */
    private fun recordFailure(source: SourceId): Int {
        val failures = failureCount(source) + 1
        failureCounts[source] = failures
        runCatching { store.setFailureCount(source, failures) }
        if (failures >= MAX_CONSECUTIVE_FAILURES) {
            autoDisabledSources += source
            // Auto-disable durably so the next launch does not retry-restore it.
            runCatching { store.setEnabledSources(store.enabledSources() - source) }
        }
        return failures
    }

    private fun resetFailureCount(source: SourceId) {
        failureCounts[source] = 0
        autoDisabledSources.remove(source)
        runCatching { store.setFailureCount(source, 0) }
    }

    private fun publish(value: State) {
        val installed = runCatching { store.read(value.manifest.sourceId) }.getOrNull()
        val source = value.manifest.sourceId
        state.value = state.value + (source to value.copy(
            publisher = installed?.publisher,
            archiveSha256 = installed?.archiveSha256.orEmpty(),
            integrityChecked = installed?.integrityChecked == true,
            failureCount = failureCount(source),
            autoDisabled = value.autoDisabled || source in autoDisabledSources,
        ))
    }
    private fun checkOpen() { if (closed) throw PluginException("MANAGER_CLOSED") }

    companion object {
        /** Consecutive enable/restore failures after which a plugin is auto-disabled. */
        const val MAX_CONSECUTIVE_FAILURES = 3
    }
}
