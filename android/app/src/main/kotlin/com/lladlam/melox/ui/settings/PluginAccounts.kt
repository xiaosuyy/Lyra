package com.lladlam.melox.ui.settings

import androidx.lifecycle.compose.collectAsStateWithLifecycle

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lladlam.melox.core.plugin.PluginAccountVault
import com.lladlam.melox.core.plugin.PluginErrors
import com.lladlam.melox.core.plugin.PluginHttpBroker
import com.lladlam.melox.core.plugin.PluginManifest
import com.lladlam.melox.core.plugin.PluginManager
import com.lladlam.melox.core.plugin.PluginOAuth
import com.lladlam.melox.core.plugin.PluginStorage
import com.lladlam.melox.core.plugin.PluginMusicProvider
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXDialogButtonTier
import com.lladlam.melox.ui.glass.MeloXGlassDialog
import com.lladlam.melox.ui.glass.MeloXGlassDialogScaffold
import com.lladlam.melox.ui.glass.MeloXInlineMessage
import com.lladlam.melox.ui.glass.MeloXInlineMessageText
import com.lladlam.melox.ui.glass.MeloXToast
import com.lladlam.melox.ui.glass.rememberLastNonNull
import com.lladlam.melox.ui.glass.MeloXGlassTextField
import com.lladlam.melox.ui.glass.MeloXGlassCheckboxRow
import com.lladlam.melox.ui.glass.MeloXIosGroupedList
import com.lladlam.melox.ui.glass.MeloXIosListRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PluginAccounts(manifest: PluginManifest, manager: PluginManager) {
    key(manifest.sourceId, manifest.authentication) { PluginAccountContent(manifest, manager) }
}

@Composable
private fun PluginAccountContent(manifest: PluginManifest, manager: PluginManager) {
    if (manifest.authentication?.type !in setOf("apiToken", "oauth2Pkce")) return
    val authentication = requireNotNull(manifest.authentication)
    val context = LocalContext.current
    val vault = remember(manifest.sourceId) { PluginAccountVault(context, manifest.sourceId) }
    val scope = rememberCoroutineScope()
    val registry = remember(context) { com.lladlam.melox.core.music.provider.MeloXMusicProviders.create(context) }
    val generation by registry.changes.collectAsStateWithLifecycle()
    val oauthStatus by PluginOAuth.status.collectAsStateWithLifecycle()
    val pluginStates by manager.plugins.collectAsStateWithLifecycle()
    val pluginStatus = pluginStates[manifest.sourceId]?.status
    var accounts by remember { mutableStateOf(emptyList<PluginAccountVault.Account>()) }
    var selected by remember { mutableStateOf<String?>(null) }
    var label by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf<MeloXInlineMessage?>(null) }
    var deleting by remember(manifest.sourceId) { mutableStateOf<PluginAccountVault.Account?>(null) }
    var clearStorage by remember(manifest.sourceId) { mutableStateOf(false) }
    // A terminal OAuth message from an earlier visit is stale: hide it until a
    // new attempt changes the status. An in-progress login stays visible.
    val waitingMessage = "等待浏览器授权，可在此取消"
    var dismissedOauthStatus by remember(manifest.sourceId) {
        mutableStateOf(oauthStatus[manifest.sourceId]?.takeIf { it != waitingMessage })
    }
    val currentOauthStatus = oauthStatus[manifest.sourceId]
    val loginInProgress = currentOauthStatus == waitingMessage
    val visibleOauthStatus = currentOauthStatus?.takeIf { it != dismissedOauthStatus }

    fun toast(message: String) {
        MeloXToast.show(context, message)
    }

    fun action(
        successMessage: String? = null,
        failureHint: String? = null,
        onSuccess: () -> Unit = {},
        block: () -> Unit,
    ) {
        if (busy) return
        busy = true
        error = null
        status = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    manager.changeAccount(manifest.sourceId, manifest, block)
                }
                revision++
                onSuccess()
                successMessage?.let(::toast)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Reload from the vault so the list always matches the real
                // selection after a partially failed switch/logout/delete.
                error = PluginErrors.describe(failure) + (failureHint?.let { "。$it" } ?: "")
                revision++
            } finally {
                busy = false
            }
        }
    }

    fun authorize(replace: Boolean) {
        if (busy) return
        busy = true
        error = null
        status = null
        dismissedOauthStatus = null
        scope.launch {
            try {
                if (replace) {
                    val previous = withContext(Dispatchers.IO) { vault.lease() ?: error("LOGIN_REQUIRED") }
                    PluginOAuth.beginReplacement(context, manifest, previous)
                } else {
                    PluginOAuth.begin(context, manifest, label.trim())
                }
                toast("已打开浏览器，请完成授权后返回")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = PluginErrors.describe(failure)
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(manifest.sourceId, revision, oauthStatus[manifest.sourceId], generation) {
        try {
            val (loadedAccounts, activeAccount) = withContext(Dispatchers.IO) {
                vault.accounts() to vault.selected()
            }
            accounts = loadedAccounts
            selected = activeAccount
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = "无法读取已保存账号，原数据已保留，请稍后重试"
        }
    }

    val lastDeleting = rememberLastNonNull(deleting)
    MeloXGlassDialog(
        visible = deleting != null,
        onDismiss = { deleting = null },
        busy = busy,
    ) {
        lastDeleting?.let { account ->
            MeloXGlassDialogScaffold(
                title = "删除插件账号",
                body = "删除 ${account.displayName} 的本地凭据。收藏、历史和下载保留。",
                cancelText = "取消",
                onCancel = { deleting = null },
                confirmText = "删除账号",
                confirmTier = MeloXDialogButtonTier.Destructive,
                busy = busy,
                onConfirm = {
                        val removeStorage = clearStorage
                        // Clear ordinary storage first: if that fails the
                        // credential is untouched and deletion can be retried
                        // from this same dialog; storage clearing is idempotent
                        // if credential removal is the step that fails.
                        action(
                            successMessage = "已删除账号「${account.displayName}」",
                            failureHint = "账号仍保留，可重试删除",
                            onSuccess = { deleting = null },
                        ) {
                            if (removeStorage) PluginStorage.clearAccount(context, manifest.sourceId, account.id)
                            vault.remove(account.id)
                        }
                },
            ) {
            MeloXGlassCheckboxRow(
                text = "同时清除此账号的插件普通存储",
                checked = clearStorage,
                onCheckedChange = { clearStorage = it },
                modifier = Modifier.padding(top = 6.dp),
                enabled = !busy,
            )
            }
        }
    }

    Text(
        "插件账号",
        Modifier.padding(start = 8.dp, top = 12.dp, bottom = 8.dp),
        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.48f),
        fontSize = 13.sp,
        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
    )
    val trimmedLabel = label.trim()
    val duplicateName = trimmedLabel.isNotEmpty() &&
        accounts.any { it.displayName.equals(trimmedLabel, ignoreCase = true) }
    val pluginEnabled = pluginStatus == PluginManager.Status.Enabled
    val pluginDisabledReason = when (pluginStatus) {
        PluginManager.Status.Enabled -> null
        PluginManager.Status.Failed -> "插件启用失败，先修复并启用插件后才能授权登录"
        else -> "插件未启用，先启用插件后才能授权登录"
    }
    MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
        MeloXIosListRow(
            title = "当前账号",
            subtitle = selected?.let { id ->
                accounts.firstOrNull { it.id == id }?.displayName ?: "所选账号已不存在，请重新选择"
            } ?: "未选择账号",
            detail = if (selected == null) "未选择" else "已选择",
            showTopSeparator = false,
        )
        MeloXIosListRow(
            title = "凭据范围",
            subtitle = authentication.domains.joinToString("、").ifEmpty { "未声明" },
            subtitleMaxLines = 4,
            showTopSeparator = true,
        )
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MeloXGlassTextField(
                label,
                { label = it },
                Modifier.fillMaxWidth(),
                placeholder = { Text("账号名称") },
                enabled = !busy,
            )
            if (duplicateName) {
                Text(
                    "已有同名账号「$trimmedLabel」，继续将出现两个同名账号，建议改名区分",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (authentication.type == "apiToken") {
                MeloXGlassTextField(
                    token,
                    { token = it },
                    Modifier.fillMaxWidth(),
                    placeholder = { Text("API Token") },
                    enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(),
                )
                MeloXGlassButton(
                    onClick = {
                        // Trim and validate before touching the input, so a
                        // failed import never destroys what the user pasted.
                        val name = label.trim()
                        val credential = token.trim()
                        val problem = when {
                            name.isEmpty() -> "请先填写账号名称"
                            name.length > 120 -> "账号名称不能超过 120 字"
                            credential.isEmpty() -> "请先粘贴 API Token"
                            credential.length > 4096 || credential.any { it.code !in 33..126 } ->
                                "Token 格式不正确：不能包含空格或换行，长度不能超过 4096"
                            else -> null
                        }
                        if (problem != null) {
                            error = problem
                        } else {
                            action(
                                successMessage = "已导入并切换到账号「$name」",
                                failureHint = "输入内容已保留，可修正后重试",
                                onSuccess = { token = ""; label = "" },
                            ) {
                                vault.importTokenAndActivate(name, credential, requireNotNull(manifest.authentication))
                            }
                        }
                    },
                    enabled = !busy && label.isNotBlank() && token.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                    // Primary-filled, not red-solid: BorderedProminent is
                    // still system-red in MeloXGlassButton.
                    style = MeloXGlassButtonStyle.Bordered,
                    tint = MaterialTheme.colorScheme.primary,
                    surfaceColor = MaterialTheme.colorScheme.primary,
                ) { Text(if (duplicateName) "仍要导入同名账号" else "导入并使用凭据", color = MaterialTheme.colorScheme.onPrimary) }
                if (label.isBlank() || token.isBlank()) {
                    Text(
                        "填写账号名称并粘贴 Token 后即可导入",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            } else {
                MeloXGlassButton(
                    onClick = { authorize(replace = false) },
                    enabled = !busy && trimmedLabel.isNotEmpty() && pluginEnabled &&
                        registry[manifest.sourceId] != null,
                    modifier = Modifier.fillMaxWidth(),
                    // Primary-filled, not red-solid: BorderedProminent is
                    // still system-red in MeloXGlassButton.
                    style = MeloXGlassButtonStyle.Bordered,
                    tint = MaterialTheme.colorScheme.primary,
                    surfaceColor = MaterialTheme.colorScheme.primary,
                ) { Text(if (duplicateName) "仍要新建同名账号并授权" else "浏览器授权登录（新账号）", color = MaterialTheme.colorScheme.onPrimary) }
                MeloXGlassButton(
                    onClick = { authorize(replace = true) },
                    enabled = !busy && selected != null && pluginEnabled &&
                        registry[manifest.sourceId] != null,
                    modifier = Modifier.fillMaxWidth(),
                    style = MeloXGlassButtonStyle.Plain,
                ) { Text("重新授权当前账号（保留账号数据）") }
                val oauthReason = pluginDisabledReason ?: when {
                    trimmedLabel.isEmpty() && selected == null ->
                        "填写账号名称后可新建账号授权；重新授权需先选择一个账号"
                    trimmedLabel.isEmpty() -> "填写账号名称后可新建账号授权"
                    selected == null -> "尚未选择账号，无法重新授权或刷新会话"
                    registry[manifest.sourceId] == null -> "音源尚未就绪，请稍后重试"
                    else -> null
                }
                oauthReason?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MeloXGlassButton(
                        onClick = {
                            action(
                                successMessage = "当前账号会话已刷新",
                                failureHint = "可重新授权当前账号",
                            ) {
                                val lease = vault.lease() ?: error("LOGIN_REQUIRED")
                                PluginHttpBroker(manifest, lease) { vault.sessionStamp() == lease.selectionStamp }.use { broker ->
                                    vault.replaceTokens(lease, PluginOAuth.refresh(manifest, lease, broker))
                                }
                            }
                        },
                        enabled = !busy && selected != null,
                        modifier = Modifier.weight(1f),
                        style = MeloXGlassButtonStyle.Plain,
                    ) { Text("刷新当前会话") }
                    if (loginInProgress) {
                        MeloXGlassButton(
                            onClick = { PluginOAuth.cancel(manifest.sourceId) },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            style = MeloXGlassButtonStyle.Plain,
                        ) { Text("取消登录") }
                    }
                }
                visibleOauthStatus?.let { oauthMessage ->
                    MeloXInlineMessageText(
                        when {
                            oauthMessage == "登录成功" -> MeloXInlineMessage.success(oauthMessage)
                            oauthMessage == waitingMessage || oauthMessage == "登录已取消" ->
                                MeloXInlineMessage.info(oauthMessage)
                            else -> MeloXInlineMessage.error(oauthMessage)
                        },
                        fontSizeSp = 12,
                    )
                }
            }
        }
        accounts.forEach { account ->
            MeloXIosListRow(
                title = account.displayName,
                subtitle = if (selected == account.id) "当前账号" else null,
                detail = if (selected == account.id) "已选择" else "切换",
                onClick = if (busy) null else ({
                    if (selected == account.id) {
                        toast("「${account.displayName}」已是当前账号")
                    } else {
                        action(
                            successMessage = "已切换到账号「${account.displayName}」",
                            failureHint = "当前账号以列表显示为准",
                        ) { vault.activate(account.id) }
                    }
                }),
                trailing = {
                    MeloXGlassButton(
                        onClick = { clearStorage = false; deleting = account },
                        enabled = !busy,
                        style = MeloXGlassButtonStyle.Destructive,
                    ) { Text("删除") }
                },
                showTopSeparator = true,
            )
        }
        if (accounts.isEmpty()) {
            MeloXIosListRow(
                title = "暂无已保存账号",
                subtitle = "导入凭据或完成浏览器授权后会显示在这里",
                showTopSeparator = true,
            )
        }
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MeloXGlassButton(
                onClick = {
                    PluginOAuth.cancel(manifest.sourceId)
                    action(
                        successMessage = "已注销当前账号（凭据已保留）",
                        failureHint = "当前账号以列表显示为准",
                    ) { vault.activate(null) }
                },
                enabled = !busy && selected != null,
                modifier = Modifier.fillMaxWidth(),
                style = MeloXGlassButtonStyle.Plain,
            ) { Text("注销当前账号（保留凭据）") }
            if (selected == null) {
                Text(
                    "当前未选择账号，无需注销",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            MeloXGlassButton(
                onClick = {
                    if (busy) return@MeloXGlassButton
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            val provider = com.lladlam.melox.core.music.provider.MeloXMusicProviders
                                .create(context)[manifest.sourceId] as? PluginMusicProvider
                            status = when (val state = provider?.authenticationStatus()) {
                                com.lladlam.melox.core.music.model.MusicAuthenticationState.NotRequired ->
                                    MeloXInlineMessage.info("此插件无需登录")
                                com.lladlam.melox.core.music.model.MusicAuthenticationState.SignedOut ->
                                    MeloXInlineMessage.info("尚未登录，请选择账号或授权登录")
                                is com.lladlam.melox.core.music.model.MusicAuthenticationState.SignedIn ->
                                    MeloXInlineMessage.success("已登录：${state.account.displayName}")
                                is com.lladlam.melox.core.music.model.MusicAuthenticationState.Expired ->
                                    MeloXInlineMessage.error("授权已过期，请重新授权当前账号")
                                null -> MeloXInlineMessage.error("音源不可用，请确认插件已启用")
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            error = PluginErrors.describe(failure)
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy && pluginEnabled,
                modifier = Modifier.fillMaxWidth(),
                style = MeloXGlassButtonStyle.Bordered,
            ) { Text("检查会话状态") }
            if (!pluginEnabled) {
                Text(
                    pluginDisabledReason?.replace("授权登录", "检查会话状态")
                        ?: "插件未启用，无法检查会话状态",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            status?.let { MeloXInlineMessageText(it, fontSizeSp = 12) }
            error?.let { MeloXInlineMessageText(MeloXInlineMessage.error(it), fontSizeSp = 12) }
        }
    }
}
