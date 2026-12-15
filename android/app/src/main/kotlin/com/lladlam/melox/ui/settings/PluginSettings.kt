package com.lladlam.melox.ui.settings

import androidx.lifecycle.compose.collectAsStateWithLifecycle

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.lladlam.melox.core.music.model.SourceId
import com.lladlam.melox.core.music.provider.MusicProviderSelectionStore
import com.lladlam.melox.core.plugin.MeloXPlugins
import com.lladlam.melox.core.plugin.PluginArchiveReader
import com.lladlam.melox.core.plugin.PluginCapability
import com.lladlam.melox.core.plugin.PluginErrors
import com.lladlam.melox.core.plugin.PluginException
import com.lladlam.melox.core.plugin.PluginManager
import com.lladlam.melox.core.plugin.PluginManifest
import com.lladlam.melox.core.plugin.PluginPermissions
import com.lladlam.melox.core.plugin.PluginVersion
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXDialogButtonTier
import com.lladlam.melox.ui.glass.MeloXGlassDialog
import com.lladlam.melox.ui.glass.MeloXGlassDialogScaffold
import com.lladlam.melox.ui.glass.MeloXInlineMessage
import com.lladlam.melox.ui.glass.MeloXInlineMessageText
import com.lladlam.melox.ui.glass.MeloXToast
import com.lladlam.melox.ui.glass.rememberLastNonNull
import com.lladlam.melox.ui.glass.MeloXGlassCheckboxRow
import com.lladlam.melox.ui.glass.MeloXGlassToggle
import com.lladlam.melox.ui.glass.MeloXIosGroupedList
import com.lladlam.melox.ui.glass.MeloXIosListRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings uses the same lifecycle owner and dynamic directory as search and playback. */
@Composable
internal fun PluginSettings() {
    val context = LocalContext.current
    val manager = remember(context) { MeloXPlugins.get(context) }
    val plugins by manager.plugins.collectAsStateWithLifecycle()
    val damaged by manager.damagedPackages.collectAsStateWithLifecycle()
    val recoveryError by manager.recoveryError.collectAsStateWithLifecycle()
    val selectionRevision by MusicProviderSelectionStore.changes.collectAsStateWithLifecycle()
    val selectedSource = remember(selectionRevision) { MusicProviderSelectionStore.selectedSourceId(context) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pendingArchive by remember { mutableStateOf<ByteArray?>(null) }
    var pendingManifest by remember { mutableStateOf<PluginManifest?>(null) }
    var pendingPackage by remember { mutableStateOf<PluginArchiveReader.Package?>(null) }
    var pendingPrevious by remember { mutableStateOf<PluginManager.State?>(null) }
    var pendingTrustCorrupt by remember { mutableStateOf(false) }
    var publisherChangeApproved by remember { mutableStateOf(false) }
    var unsignedAcknowledged by remember { mutableStateOf(false) }
    var rememberedPublisher by remember { mutableStateOf<String?>(null) }
    var cleanPrivateData by remember { mutableStateOf(false) }
    var pendingRemoval by remember { mutableStateOf<SourceId?>(null) }
    var pendingRemovalName by remember { mutableStateOf("") }
    var pendingDamagedRemoval by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var pendingEnableConfirm by remember { mutableStateOf<PluginManager.State?>(null) }
    var diagnostics by remember { mutableStateOf<List<String>?>(null) }
    var diagnosticSource by remember { mutableStateOf<SourceId?>(null) }
    var selectedPluginId by remember { mutableStateOf<SourceId?>(null) }

    fun toast(message: String) {
        // Single deduped channel; long messages auto-extend to LENGTH_LONG.
        MeloXToast.show(context, message)
    }

    /** If [source] is the main source, fall back to the built-in source; returns its name. */
    fun clearMainSourceIf(source: SourceId): String? {
        if (MusicProviderSelectionStore.selectedSourceId(context) != source) return null
        val fallback = MusicProviderSelectionStore.selectedSource(context)
        MusicProviderSelectionStore.setSelectedSource(context, fallback)
        return fallback.displayName
    }

    fun perform(
        successMessage: String? = null,
        failureHint: String? = null,
        onSuccess: () -> Unit = {},
        onFailure: () -> Unit = {},
        block: suspend () -> Unit,
    ) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
                onSuccess()
                successMessage?.let(::toast)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = PluginErrors.describe(failure) + (failureHint?.let { "。$it" } ?: "")
                onFailure()
            } finally {
                busy = false
            }
        }
    }

    fun clearPendingInstall() {
        pendingManifest = null
        pendingArchive = null
        pendingPackage = null
        pendingPrevious = null
        pendingTrustCorrupt = false
        publisherChangeApproved = false
        unsignedAcknowledged = false
        rememberedPublisher = null
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) perform {
            val archive = context.contentResolver.openInputStream(uri)?.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > 4 * 1024 * 1024) throw PluginException("PACKAGE_TOO_LARGE")
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            } ?: error("无法读取所选文件，请重新选择插件包")
            val parsed = PluginArchiveReader.read(archive)
            val trustCorrupt = manager.trustRecordCorrupt(parsed.manifest.sourceId)
            val remembered = if (trustCorrupt) null
                else manager.publisherFingerprint(parsed.manifest.sourceId)
            val previous = manager.plugins.value[parsed.manifest.sourceId]
            withContext(Dispatchers.Main.immediate) {
                pendingArchive = archive
                pendingManifest = parsed.manifest
                pendingPackage = parsed
                pendingPrevious = previous
                pendingTrustCorrupt = trustCorrupt
                publisherChangeApproved = false
                unsignedAcknowledged = false
                rememberedPublisher = remembered
            }
        }
    }

    val lastPendingManifest = rememberLastNonNull(pendingManifest)
    MeloXGlassDialog(
        visible = pendingManifest != null,
        onDismiss = { clearPendingInstall() },
        busy = busy,
    ) {
    lastPendingManifest?.let { manifest ->
        val previousState = pendingPrevious
        val previous = previousState?.manifest
        val previousPublisher = previousState?.let { it.publisher?.fingerprint ?: "unsigned" }
            ?: rememberedPublisher
        val newPublisher = pendingPackage?.publisher?.fingerprint ?: "unsigned"
        val unsigned = newPublisher == "unsigned"
        val changedPublisher = previousPublisher != null && previousPublisher != newPublisher
        val versionComparison = previous?.let {
            runCatching { PluginVersion.compare(manifest.version, it.version) }.getOrNull()
        }
        val versionBlocked = versionComparison != null && versionComparison <= 0
        val confirmEnabled = !busy && !versionBlocked && !pendingTrustCorrupt &&
            (!changedPublisher || publisherChangeApproved) &&
            (!unsigned || unsignedAcknowledged)
        MeloXGlassDialogScaffold(
            title = if (previous == null) "安装 ${manifest.name}" else "更新 ${manifest.name}",
            cancelText = "取消",
            onCancel = { clearPendingInstall() },
            confirmText = when {
                busy -> "处理中…"
                versionBlocked -> if (previous == null) "无法安装" else "无法更新"
                previous == null -> "确认安装"
                else -> "确认更新"
            },
            confirmEnabled = confirmEnabled,
            busy = busy,
            onConfirm = {
                        val archive = pendingArchive
                        if (archive != null) {
                            val approvedHash = if (changedPublisher && publisherChangeApproved) {
                                pendingPackage?.archiveSha256
                            } else null
                            val wasEnabled = previousState?.status == PluginManager.Status.Enabled
                            perform(
                                successMessage = if (previous == null) {
                                    "已安装「${manifest.name}」${manifest.version}，尚未启用"
                                } else {
                                    "已更新「${manifest.name}」到 ${manifest.version}" +
                                        (if (wasEnabled) "，保持启用" else "，保持未启用")
                                },
                                failureHint = if (previous == null) {
                                    "未完成安装，可修正后重试或取消"
                                } else {
                                    "原版本未被替换，仍可继续使用；如需回退到更旧版本，请先卸载再安装旧版包（请先确认手头有旧版包）"
                                },
                                onSuccess = { clearPendingInstall() },
                            ) {
                                if (previous == null) manager.install(archive, approvedHash)
                                else manager.update(manifest.sourceId, archive, approvedManifest = manifest,
                                    approvedPublisherArchive = approvedHash)
                            }
                        }
                    },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "${manifest.sourceId.value}\n${previous?.version?.let { "$it → " }.orEmpty()}${manifest.version}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "作者（自报，未验证）：${manifest.author ?: "未声明"}\n" +
                        "主页（自报，未验证）：${manifest.homepage ?: "未声明，本地导入"}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "包 SHA-256：${pendingPackage?.archiveSha256}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
                Text(
                    when {
                        !unsigned ->
                            "已验证发布者签名，公钥指纹：$newPublisher\n首次信任请通过独立渠道核对指纹；签名不代表插件安全。"
                        pendingPackage?.integrityChecked == true ->
                            "包内校验和一致（发布者未签名）：只能确认包内文件未被改动，无法验证发布者身份，仅从可信渠道安装。"
                        else ->
                            "无签名且无包内校验和：无法验证发布者身份，仅从可信渠道安装。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (unsigned) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurface,
                )
                if (versionBlocked && previous != null) {
                    Text(
                        if (versionComparison == 0) {
                            "已安装相同版本 ${previous.version}，无需重复安装；如需修复插件，请先卸载再重新安装。"
                        } else {
                            "不支持降级：已安装 ${previous.version}，候选版本 ${manifest.version} 更旧。" +
                                "如确需回退，请先卸载当前版本，再安装旧版包（旧版可能不兼容现有插件数据与账号）。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (manifest.capabilities.isEmpty()) {
                    Text(
                        "此插件未声明任何能力，安装后不会提供搜索、播放等功能，请确认选对了插件包。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (previous != null && previousState?.status != PluginManager.Status.Enabled) {
                    Text(
                        "更新时会先运行新版代码做校验，即使当前处于禁用或失败状态；" +
                            "校验通过后保持当前状态，不会立即启用。校验失败时原版本保持不变。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (previous != null) {
                    Text(
                        "更新失败时原版本保持不变，可继续使用。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (pendingTrustCorrupt) {
                    Text(
                        "该插件的发布者信任记录已损坏，无法核对发布者。重置后将按首次安装处理，" +
                            "请通过独立渠道核对发布者指纹后再确认。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    MeloXGlassButton(
                        onClick = {
                            perform(
                                successMessage = "发布者信任记录已重置，请核对指纹后确认",
                                onSuccess = {
                                    pendingTrustCorrupt = false
                                    rememberedPublisher = null
                                },
                            ) { manager.resetPublisherTrust(manifest.sourceId) }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        style = MeloXGlassButtonStyle.Destructive,
                    ) { Text("重置发布者信任记录") }
                }
                if (changedPublisher) {
                    Text(
                        "发布者密钥变化\n原：$previousPublisher\n新：$newPublisher",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    // One-time consent, not a persistent setting: checkbox.
                    MeloXGlassCheckboxRow(
                        text = "我已核对并授权发布者变化",
                        checked = publisherChangeApproved,
                        onCheckedChange = { publisherChangeApproved = it },
                        enabled = !busy,
                    )
                }
                if (unsigned) {
                    MeloXGlassCheckboxRow(
                        text = "我理解此插件未签名，发布者身份无法验证，仍要${if (previous == null) "安装" else "更新"}",
                        checked = unsignedAcknowledged,
                        onCheckedChange = { unsignedAcknowledged = it },
                        enabled = !busy,
                    )
                }
                if (previous != null && PluginPermissions.expands(previous, manifest)) {
                    Text(
                        "权限发生变化，请核对后确认。旧账号不会自动授权新凭据策略。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Text(
                        "原权限\n${PluginPermissions.describe(previous)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text("本次权限", style = MaterialTheme.typography.bodySmall)
                Text(PluginPermissions.describe(manifest), style = MaterialTheme.typography.bodySmall)
                error?.let { MeloXInlineMessageText(MeloXInlineMessage.error(it), fontSizeSp = 12) }
            }
        }
    }
    }

    val lastPendingRemoval = rememberLastNonNull(pendingRemoval)
    MeloXGlassDialog(visible = pendingRemoval != null, onDismiss = { pendingRemoval = null }, busy = busy) {
        lastPendingRemoval?.let { id ->
            MeloXGlassDialogScaffold(
                title = "卸载插件？",
                cancelText = "取消",
                onCancel = { pendingRemoval = null },
                confirmText = "卸载",
                confirmTier = MeloXDialogButtonTier.Destructive,
                busy = busy,
                onConfirm = {
                        val clean = cleanPrivateData
                        val name = pendingRemovalName
                        perform(
                            failureHint = "插件仍保留，可重试卸载",
                            onSuccess = {
                                pendingRemoval = null
                                val fallback = clearMainSourceIf(id)
                                toast(
                                    "已卸载「$name」" +
                                        (fallback?.let { "，主音乐源已切回内置来源「$it」" } ?: ""),
                                )
                            },
                        ) {
                            // Clear private data first: if it fails, the plugin remains
                            // installed and the user can retry from the same entry.
                            if (clean) {
                                val vault = com.lladlam.melox.core.plugin.PluginAccountVault(context, id)
                                val accounts = vault.accounts().map { it.id }
                                com.lladlam.melox.core.plugin.PluginStorage.clear(context, id, accounts)
                                vault.clear()
                            }
                            manager.uninstall(id)
                        }
                    },
            ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("$pendingRemovalName\n${id.value}", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "将停用并删除插件包。收藏、历史、下载与发布者信任记录保留；插件媒体和图片没有共享缓存。",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (selectedSource == id) {
                    Text(
                        "该插件是当前主音乐源，卸载后将切回内置来源。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    "可清除新版中该插件的全部普通存储，以及旧版当前可识别账号的存储。旧版已删除账号留下的无归属哈希文件无法可靠识别，会保留以免误删其他来源。",
                    style = MaterialTheme.typography.bodySmall,
                )
                MeloXGlassCheckboxRow(
                    text = "同时清除插件凭据与普通存储",
                    checked = cleanPrivateData,
                    onCheckedChange = { cleanPrivateData = it },
                    enabled = !busy,
                )
                error?.let { MeloXInlineMessageText(MeloXInlineMessage.error(it), fontSizeSp = 12) }
            }
            }
        }
    }

    val lastPendingDamagedRemoval = rememberLastNonNull(pendingDamagedRemoval)
    MeloXGlassDialog(visible = pendingDamagedRemoval != null, onDismiss = { pendingDamagedRemoval = null }, busy = busy) {
        lastPendingDamagedRemoval?.let { (storageKey, isTransaction) ->
            MeloXGlassDialogScaffold(
                title = if (isTransaction) "删除恢复记录？" else "删除隔离副本？",
                cancelText = "取消",
                onCancel = { pendingDamagedRemoval = null },
                confirmText = "确认删除",
                confirmTier = MeloXDialogButtonTier.Destructive,
                busy = busy,
                onConfirm = {
                        perform(
                            failureHint = "记录仍保留，可重试删除",
                            onSuccess = { pendingDamagedRemoval = null },
                        ) {
                            val removed = if (isTransaction) manager.dismissTransaction(storageKey)
                                else manager.dismissDamaged(storageKey)
                            withContext(Dispatchers.Main.immediate) {
                                toast(
                                    when {
                                        removed && isTransaction -> "恢复记录已删除"
                                        removed -> "隔离副本已删除"
                                        else -> "该记录已不存在，可能已被清理，列表已刷新"
                                    },
                                )
                            }
                        }
                    },
            ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (isTransaction) {
                        "删除后将不再尝试自动完成那次中断的更新。已安装的插件包不会被删除；" +
                            "若之后插件提示发布者不一致，请卸载后重新安装。"
                    } else {
                        "将删除被隔离的损坏插件包副本，不影响已安装的插件。" +
                            "如需恢复该插件，请重新导入完好的插件包。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                error?.let { MeloXInlineMessageText(MeloXInlineMessage.error(it), fontSizeSp = 12) }
            }
            }
        }
    }

    val lastPendingEnableConfirm = rememberLastNonNull(pendingEnableConfirm)
    MeloXGlassDialog(visible = pendingEnableConfirm != null, onDismiss = { pendingEnableConfirm = null }, busy = busy) {
        lastPendingEnableConfirm?.let { plugin ->
            MeloXGlassDialogScaffold(
                title = "启用未签名插件？",
                cancelText = "取消",
                onCancel = { pendingEnableConfirm = null },
                confirmText = "仍要启用",
                busy = busy,
                onConfirm = {
                        val target = plugin
                        pendingEnableConfirm = null
                        perform(
                            successMessage = "已启用「${target.manifest.name}」",
                            failureHint = "可先禁用该插件；若是更新后出现，可卸载后安装旧版包回退；" +
                                "连续失败 ${PluginManager.MAX_CONSECUTIVE_FAILURES} 次将自动禁用",
                            onFailure = {
                                clearMainSourceIf(target.manifest.sourceId)?.let {
                                    toast("该插件是当前主音乐源，已切回内置来源「$it」")
                                }
                            },
                        ) { manager.enable(target.manifest.sourceId) }
                    },
            ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "「${plugin.manifest.name}」${plugin.manifest.version} 未签名，发布者身份无法验证。" +
                        "启用后插件代码将运行，并可按其声明的权限访问网络。",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    PluginPermissions.describe(plugin.manifest),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            }
        }
    }

    val lastDiagnostics = rememberLastNonNull(diagnostics)
    MeloXGlassDialog(visible = diagnostics != null, onDismiss = { diagnostics = null }, maxHeightFraction = .85f) {
        lastDiagnostics?.let { lines ->
            MeloXGlassDialogScaffold(
                title = "插件诊断",
                cancelText = "关闭",
                onCancel = { diagnostics = null },
                confirmText = "清除记录",
                confirmTier = MeloXDialogButtonTier.Destructive,
                confirmEnabled = diagnosticSource != null,
                busy = busy,
                onConfirm = {
                        diagnosticSource?.let { source ->
                            perform {
                                manager.clearDiagnostics(source)
                                val refreshed = manager.diagnostics(source)
                                withContext(Dispatchers.Main.immediate) { diagnostics = refreshed }
                            }
                        }
                    },
            ) {
            SelectionContainer {
                Text(
                    lines.joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
            }
            }
        }
    }

    Column(Modifier.fillMaxWidth()) {
        MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
            MeloXIosListRow(
                title = "导入 / 更新插件包",
                detail = if (busy) "处理中…" else "选择文件",
                onClick = if (busy) null else ({ importer.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }),
                showTopSeparator = false,
            )
            if (plugins.isEmpty()) {
                MeloXIosListRow(
                    title = "还没有安装插件",
                    showTopSeparator = true,
                )
            } else {
                plugins.values.sortedBy { it.manifest.sourceId.value }.forEach { plugin ->
                    val statusBadge = when (plugin.status) {
                        PluginManager.Status.Enabled -> "已启用"
                        PluginManager.Status.Disabled -> "已禁用"
                        PluginManager.Status.Failed -> when {
                            plugin.autoDisabled -> "失败 · 已自动禁用"
                            plugin.failureCount > 0 -> "失败（连续 ${plugin.failureCount} 次）"
                            else -> "失败"
                        }
                    }
                    val signatureBadge = if (plugin.publisher != null) "已签名" else "未签名"
                    MeloXIosListRow(
                        title = plugin.manifest.name,
                        subtitle = "${plugin.manifest.version} · $statusBadge · $signatureBadge\n${plugin.manifest.sourceId.value}",
                        subtitleMaxLines = 3,
                        detail = if (selectedSource == plugin.manifest.sourceId) "主来源" else null,
                        onClick = { selectedPluginId = plugin.manifest.sourceId },
                        showTopSeparator = true,
                    )
                }
            }
        }
        if (busy) {
            LinearProgressIndicator(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
        error?.let {
            MeloXInlineMessageText(
                MeloXInlineMessage.error(it),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                fontSizeSp = 12,
            )
        }
        recoveryError?.let { message ->
            Spacer(Modifier.height(12.dp))
            MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
                MeloXIosListRow(
                    title = "启用状态恢复失败",
                    showTopSeparator = false,
                )
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(message, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                    MeloXGlassButton(
                        onClick = {
                            perform(successMessage = "启用状态已重置，插件均为禁用状态") {
                                manager.resetEnabledState()
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        style = MeloXGlassButtonStyle.Destructive,
                    ) { Text("重置启用状态（保留插件包和数据）") }
                }
            }
        }
        damaged.forEach { item ->
            val isTransaction = item.storageKey?.endsWith(".transaction") == true
            Spacer(Modifier.height(12.dp))
            MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
                MeloXIosListRow(
                    title = if (isTransaction) "插件更新恢复未完成" else "已隔离的损坏插件包",
                    showTopSeparator = false,
                )
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        if (isTransaction) {
                            "一次插件安装或更新在完成前被中断，恢复记录无法自动完成。" +
                                "插件包和数据未被删除。可先重试恢复；若仍失败，可删除恢复记录后重新导入插件包。"
                        } else {
                            "这个插件包已损坏或校验不通过，已被隔离、不会运行。" +
                                "删除隔离副本不影响已安装的插件；如需恢复该插件，请重新导入完好的插件包。" +
                                (item.error?.takeIf { it != "QUARANTINED" }
                                    ?.let { "\n原因：${PluginErrors.message(it)}" } ?: "")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MeloXGlassButton(
                            onClick = {
                                val key = item.storageKey
                                perform {
                                    val remaining = manager.refreshDamagedPackages()
                                    withContext(Dispatchers.Main.immediate) {
                                        if (key == null || remaining.none { it.storageKey == key }) {
                                            toast(if (isTransaction) "恢复已完成" else "重新检查完成，该记录已消失")
                                        } else {
                                            error = if (isTransaction) {
                                                "仍无法自动恢复，可删除恢复记录后重新导入插件包"
                                            } else {
                                                "该损坏包仍被隔离，可删除隔离副本或重新导入完好的插件包"
                                            }
                                        }
                                    }
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            style = MeloXGlassButtonStyle.Bordered,
                        ) { Text(if (isTransaction) "重试恢复" else "重新检查") }
                        MeloXGlassButton(
                            onClick = {
                                item.storageKey?.let { pendingDamagedRemoval = it to isTransaction }
                            },
                            enabled = !busy && item.storageKey != null,
                            modifier = Modifier.weight(1f),
                            style = MeloXGlassButtonStyle.Destructive,
                        ) { Text(if (isTransaction) "删除恢复记录" else "删除隔离副本") }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }

    val selectedPlugin = selectedPluginId?.let { plugins[it] }
    val lastSelectedPlugin = rememberLastNonNull(selectedPlugin)
    lastSelectedPlugin?.let { selectedPlugin ->
        PluginDetailDialog(
            plugin = selectedPlugin,
            visible = selectedPluginId != null,
            manager = manager,
            selectedSource = selectedSource,
            busy = busy,
            actionError = error,
            onDismiss = { selectedPluginId = null },
            onSetMainSource = {
                if (selectedSource == selectedPlugin.manifest.sourceId) {
                    toast("「${selectedPlugin.manifest.name}」已是当前主音乐源")
                } else {
                    MusicProviderSelectionStore.setSelectedSourceId(context, selectedPlugin.manifest.sourceId)
                    toast("已将「${selectedPlugin.manifest.name}」设为主音乐源")
                }
            },
            onToggleEnabled = {
                val target = selectedPlugin
                when {
                    target.status == PluginManager.Status.Enabled -> perform(
                        failureHint = "插件仍保持启用，可重试禁用",
                        onSuccess = {
                            val fallback = clearMainSourceIf(target.manifest.sourceId)
                            toast(
                                "已禁用「${target.manifest.name}」" +
                                    (fallback?.let { "，主音乐源已切回内置来源「$it」" } ?: ""),
                            )
                        },
                    ) { manager.disable(target.manifest.sourceId) }
                    target.publisher == null -> pendingEnableConfirm = target
                    else -> perform(
                        successMessage = "已启用「${target.manifest.name}」",
                        failureHint = "可先禁用该插件；若是更新后出现，可卸载后安装旧版包回退；" +
                            "连续失败 ${PluginManager.MAX_CONSECUTIVE_FAILURES} 次将自动禁用",
                        onFailure = {
                            clearMainSourceIf(target.manifest.sourceId)?.let {
                                toast("该插件是当前主音乐源，已切回内置来源「$it」")
                            }
                        },
                    ) { manager.enable(target.manifest.sourceId) }
                }
            },
            onDisable = {
                val target = selectedPlugin
                perform(
                    failureHint = "插件状态未改变，可重试禁用",
                    onSuccess = {
                        val fallback = clearMainSourceIf(target.manifest.sourceId)
                        toast(
                            "已禁用「${target.manifest.name}」" +
                                (fallback?.let { "，主音乐源已切回内置来源「$it」" } ?: ""),
                        )
                    },
                ) { manager.disable(target.manifest.sourceId) }
            },
            onClearFailure = {
                val target = selectedPlugin
                perform(successMessage = "失败记录已清除，可重新启用「${target.manifest.name}」") {
                    manager.clearFailure(target.manifest.sourceId)
                }
            },
            onResetTrust = { onDone ->
                val target = selectedPlugin
                perform(
                    successMessage = "发布者信任记录已重置；重新导入插件包可重新记录发布者",
                    onSuccess = onDone,
                ) { manager.resetPublisherTrust(target.manifest.sourceId) }
            },
            onDiagnostics = {
                perform {
                    val lines = manager.diagnostics(selectedPlugin.manifest.sourceId)
                    withContext(Dispatchers.Main.immediate) {
                        diagnosticSource = selectedPlugin.manifest.sourceId
                        diagnostics = lines
                    }
                }
            },
            onUninstall = {
                selectedPluginId = null
                cleanPrivateData = false
                pendingRemovalName = selectedPlugin.manifest.name
                pendingRemoval = selectedPlugin.manifest.sourceId
            },
        )
    }
}

@Composable
private fun PluginDetailDialog(
    plugin: PluginManager.State,
    visible: Boolean,
    manager: PluginManager,
    selectedSource: SourceId,
    busy: Boolean,
    actionError: String?,
    onDismiss: () -> Unit,
    onSetMainSource: () -> Unit,
    onToggleEnabled: () -> Unit,
    onDisable: () -> Unit,
    onClearFailure: () -> Unit,
    onResetTrust: (onDone: () -> Unit) -> Unit,
    onDiagnostics: () -> Unit,
    onUninstall: () -> Unit,
) {
    val context = LocalContext.current
    val manifest = plugin.manifest
    val statusText = when (plugin.status) {
        PluginManager.Status.Enabled -> "已启用"
        PluginManager.Status.Disabled -> "已禁用"
        PluginManager.Status.Failed -> when {
            plugin.autoDisabled -> "已自动禁用（连续失败 ${plugin.failureCount} 次）"
            plugin.failureCount > 0 -> "启用失败（连续 ${plugin.failureCount} 次）"
            else -> "启用失败"
        }
    }
    var aggregate by remember(manifest.sourceId) {
        mutableStateOf(manifest.sourceId in MusicProviderSelectionStore.unifiedSourceIds(context))
    }
    var trustCorrupt by remember(manifest.sourceId) { mutableStateOf(false) }
    LaunchedEffect(visible, manifest.sourceId) {
        if (visible) {
            aggregate = manifest.sourceId in MusicProviderSelectionStore.unifiedSourceIds(context)
            trustCorrupt = withContext(Dispatchers.IO) { manager.trustRecordCorrupt(manifest.sourceId) }
        }
    }
    MeloXGlassDialog(
        visible = visible,
        onDismiss = onDismiss,
        busy = busy,
    ) {
        MeloXGlassDialogScaffold(
            title = manifest.name,
            cancelText = "关闭",
            onCancel = onDismiss,
            busy = busy,
        ) {
        // 启用/禁用等操作失败的错误显示在详情内：页面层那份会被本弹窗
        // 盖住，等于无反馈。放在正文顶部，失败后第一眼可见、可重试。
        actionError?.let { failure ->
            Text(
                failure,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        Column {
            MeloXIosListRow(
                title = "状态",
                detail = statusText,
                showTopSeparator = false,
            )
            MeloXIosListRow(
                title = "版本",
                detail = manifest.version,
                showTopSeparator = true,
            )
            MeloXIosListRow(
                title = "用途",
                detail = if (manifest.isMusicSource) "音乐源" else "第三方回退",
                showTopSeparator = true,
            )
            val canSetMainSource = manifest.isMusicSource &&
                plugin.status == PluginManager.Status.Enabled
            MeloXIosListRow(
                title = "主音乐源",
                detail = when {
                    !manifest.isMusicSource -> "第三方回退，不能设为主来源"
                    selectedSource == manifest.sourceId -> "当前主来源"
                    plugin.status == PluginManager.Status.Disabled -> "已禁用，启用后可设为主来源"
                    plugin.status == PluginManager.Status.Failed -> "启用失败，修复并启用后可设为主来源"
                    else -> "设为主来源"
                },
                onClick = if (canSetMainSource && !busy) onSetMainSource else null,
                showTopSeparator = true,
            )
            if (PluginCapability.Search in manifest.capabilities) {
                // Whole row toggles; guard switch+row double-fire.
                var lastAggregateToggleAt by remember(manifest.sourceId) { mutableStateOf(0L) }
                fun applyAggregate(enabled: Boolean) {
                    val now = System.currentTimeMillis()
                    if (now - lastAggregateToggleAt < 400L) return
                    lastAggregateToggleAt = now
                    try {
                        MusicProviderSelectionStore.setUnifiedPluginEnabled(
                            context, manifest.sourceId, enabled,
                        )
                        aggregate = enabled
                    } catch (failure: IllegalArgumentException) {
                        MeloXToast.show(
                            context,
                            "跨来源搜索最多启用 32 个插件来源，请先关闭其他插件",
                        )
                    }
                }
                MeloXIosListRow(
                    title = "跨来源搜索",
                    subtitle = "在跨来源搜索中包含此插件",
                    trailing = {
                        MeloXGlassToggle(
                            checked = aggregate,
                            onCheckedChange = { applyAggregate(it) },
                            enabled = !busy,
                        )
                    },
                    onClick = if (busy) null else ({ applyAggregate(!aggregate) }),
                    showTopSeparator = true,
                )
            }
            plugin.error?.let { error ->
                MeloXIosListRow(
                    title = "运行状态",
                    detail = PluginErrors.message(error),
                    showTopSeparator = true,
                )
            }
            if (plugin.status == PluginManager.Status.Failed) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        if (plugin.autoDisabled) {
                            "该插件连续启用失败 ${plugin.failureCount} 次，已自动禁用，应用重启时不会再自动重试。" +
                                "更新或修复插件后，清除失败记录即可重新启用；" +
                                "如是更新后出现，也可卸载后安装旧版包回退。"
                        } else {
                            "该插件最近启用失败（连续 ${plugin.failureCount} 次）。" +
                                "可重试启用、清除失败记录后重新启用，或禁用该插件；" +
                                "如是更新后出现，可卸载后安装旧版包回退。" +
                                "连续失败 ${PluginManager.MAX_CONSECUTIVE_FAILURES} 次将自动禁用。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MeloXGlassButton(
                            onClick = onClearFailure,
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            style = MeloXGlassButtonStyle.Bordered,
                        ) { Text("清除失败记录") }
                        MeloXGlassButton(
                            onClick = onDisable,
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            style = MeloXGlassButtonStyle.Plain,
                        ) { Text("禁用插件") }
                    }
                }
            }
            if (trustCorrupt) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "发布者信任记录已损坏，无法核对发布者。重置后请重新导入插件包以重新记录发布者；" +
                            "直接启用将不再核对原发布者记录。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    MeloXGlassButton(
                        onClick = { onResetTrust { trustCorrupt = false } },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        style = MeloXGlassButtonStyle.Destructive,
                    ) { Text("重置发布者信任记录") }
                }
            }
            PluginDetailSection("插件 ID", manifest.sourceId.value)
            PluginDetailSection("作者（自报，未验证）", manifest.author ?: "未声明")
            PluginDetailSection("主页（自报，未验证）", manifest.homepage ?: "未声明，本地导入")
            PluginDetailSection(
                "发布者",
                if (plugin.publisher != null) "已签名" else "未签名（无法验证发布者身份）",
            )
            plugin.publisher?.let { publisher ->
                PluginDetailSection("发布者指纹", publisher.fingerprint)
            }
            PluginDetailSection(
                "包完整性",
                when {
                    plugin.integrityChecked && plugin.publisher != null ->
                        "包内校验和一致，发布者签名已验证"
                    plugin.integrityChecked -> "包内校验和一致（发布者未签名）"
                    else -> "无包内校验和（发布者未签名）"
                },
            )
            PluginDetailSection("SHA-256", plugin.archiveSha256, monospace = true)
            PluginDetailSection("权限", PluginPermissions.describe(manifest))
            Column(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MeloXGlassButton(
                        onClick = onDiagnostics,
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                        style = MeloXGlassButtonStyle.Plain,
                    ) { Text("诊断") }
                    MeloXGlassButton(
                        onClick = onToggleEnabled,
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                        style = MeloXGlassButtonStyle.Bordered,
                    ) { Text(if (plugin.status == PluginManager.Status.Enabled) "禁用" else "启用") }
                }
                MeloXGlassButton(
                    onClick = onUninstall,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    style = MeloXGlassButtonStyle.Destructive,
                ) { Text("卸载插件") }
            }
            PluginAccounts(manifest, manager)
        }
        }
    }
}

@Composable
private fun PluginDetailSection(
    title: String,
    value: String,
    monospace: Boolean = false,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground)
        Text(
            value,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            ),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
