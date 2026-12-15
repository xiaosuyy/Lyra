package com.lladlam.melox.ui.provider

import androidx.lifecycle.compose.collectAsStateWithLifecycle

import com.lladlam.melox.ui.glass.MeloXToast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.lladlam.melox.core.plugin.*
import com.lladlam.melox.core.music.provider.MusicProviderSelectionStore
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXIosGroupedList
import com.lladlam.melox.ui.glass.MeloXIosListRow
import com.lladlam.melox.ui.settings.PluginAccounts
import com.lladlam.melox.ui.settings.MeloXSettingsDetailActivity
import com.lladlam.melox.ui.settings.SettingsRoute

/** Shared service/account center content; uses the app's existing grouped Liquid Glass rows. */
@Composable
internal fun PluginServiceSection() {
    val context = LocalContext.current
    val manager = remember(context) { MeloXPlugins.get(context) }
    val plugins by manager.plugins.collectAsStateWithLifecycle()
    val revision by MusicProviderSelectionStore.changes.collectAsStateWithLifecycle()
    val selected = remember(revision) { MusicProviderSelectionStore.selectedSourceId(context) }
    var expanded by remember { mutableStateOf<String?>(null) }

    fun toast(message: String) {
        MeloXToast.show(context, message)
    }
    fun fallBackToBuiltIn(reason: String) {
        val fallback = MusicProviderSelectionStore.selectedSource(context)
        MusicProviderSelectionStore.setSelectedSource(context, fallback)
        toast("$reason，已切回内置来源「${fallback.displayName}」")
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
            val selectedPlugin = plugins[selected]
            if (selected.builtIn == null &&
                (selectedPlugin == null || !selectedPlugin.manifest.isMusicSource ||
                    selectedPlugin.status != PluginManager.Status.Enabled)
            ) {
                // Not a dead row: it explains the problem and offers the recovery.
                MeloXIosListRow(
                    title = "所选来源不可用",
                    subtitle = when {
                        selectedPlugin == null -> "当前主来源插件已卸载或尚未恢复"
                        !selectedPlugin.manifest.isMusicSource -> "当前主来源不是音乐源插件"
                        selectedPlugin.status == PluginManager.Status.Failed ->
                            "当前主来源插件启用失败，可在插件设置中查看原因"
                        else -> "当前主来源插件已禁用"
                    },
                    detail = "切回内置来源",
                    onClick = { fallBackToBuiltIn("所选来源不可用") },
                )
            }
            val sourcePlugins = plugins.values.filter { it.manifest.isMusicSource }.sortedBy { it.manifest.name }
            sourcePlugins.forEachIndexed { index, state ->
                val manifest = state.manifest
                val isSelected = selected == manifest.sourceId
                val statusLabel = when (state.status) {
                    PluginManager.Status.Enabled -> "已启用"
                    PluginManager.Status.Disabled -> "已禁用"
                    PluginManager.Status.Failed ->
                        if (state.autoDisabled) "失败 · 已自动禁用" else "启用失败"
                }
                val signatureLabel = if (state.publisher != null) "已签名" else "未签名"
                // Tapping the row only expands/collapses the account area;
                // switching the main source is the explicit trailing button.
                MeloXIosListRow(
                    title = manifest.name, // selection shown by trailing 当前主来源 button, no "✓ " prefix
                    subtitle = "${manifest.version} · $statusLabel · $signatureLabel · ${manifest.sourceId.value}" +
                        (if (state.status != PluginManager.Status.Enabled) "\n启用后才能设为主来源" else ""),
                    subtitleMaxLines = 3,
                    detail = if (expanded == manifest.sourceId.value) "收起账号" else "账号",
                    onClick = {
                        expanded = if (expanded == manifest.sourceId.value) null else manifest.sourceId.value
                    },
                    trailing = {
                        MeloXGlassButton(
                            onClick = {
                                MusicProviderSelectionStore.setSelectedSourceId(context, manifest.sourceId)
                                toast("已将「${manifest.name}」设为主音乐源")
                            },
                            enabled = state.status == PluginManager.Status.Enabled && !isSelected,
                            style = MeloXGlassButtonStyle.Plain,
                        ) { Text(if (isSelected) "当前主来源" else "设为主来源") }
                    },
                    showTopSeparator = index > 0,
                )
            }
            val resolverPlugins = plugins.values.filter {
                !it.manifest.isMusicSource && PluginCapability.Resolver in it.manifest.capabilities
            }.sortedBy { it.manifest.name }
            if (resolverPlugins.isNotEmpty()) {
                MeloXIosListRow(
                    title = "解析器插件",
                    subtitle = resolverPlugins.joinToString { it.manifest.name } +
                        " · 启用后在第三方音源回退阶段使用",
                    onClick = {
                        MeloXSettingsDetailActivity.launch(
                            context, SettingsRoute.Plugins,
                            MusicProviderSelectionStore.selectedSource(context),
                        )
                    },
                    showTopSeparator = sourcePlugins.isNotEmpty(),
                )
            }
            MeloXIosListRow(title = "管理音乐源插件", subtitle = "安装、权限、更新、诊断与账号",
                onClick = { MeloXSettingsDetailActivity.launch(context, SettingsRoute.Plugins, MusicProviderSelectionStore.selectedSource(context)) },
                showTopSeparator = sourcePlugins.isNotEmpty() || resolverPlugins.isNotEmpty())
        }
        plugins.values.firstOrNull { it.manifest.sourceId.value == expanded }?.let { PluginAccounts(it.manifest, manager) }
    }
}
