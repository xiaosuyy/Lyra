package com.lladlam.melox.ui.backup

import com.lladlam.melox.ui.meloXUserMessage

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXDialogButtonTier
import com.lladlam.melox.ui.glass.MeloXGlassDialog
import com.lladlam.melox.ui.glass.MeloXGlassDialogScaffold
import com.lladlam.melox.ui.glass.MeloXInlineMessage
import com.lladlam.melox.ui.glass.MeloXInlineMessageText
import com.lladlam.melox.ui.glass.rememberLastNonNull
import com.lladlam.melox.ui.glass.MeloXIosGroupedList
import androidx.compose.ui.text.font.FontWeight
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings entry for local backup/restore. Parent wiring: drop
 * `MeloXLocalBackupSection()` into the settings storage/about page; it is
 * self-contained (SAF pickers + overwrite confirmation).
 */
@Composable
fun MeloXLocalBackupSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<MeloXInlineMessage?>(null) }
    var busy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf<String?>(null) }
    var pendingImport by remember { mutableStateOf<Pair<Uri, MeloXLocalBackup.Summary>?>(null) }
    var preImportBackups by remember {
        mutableStateOf<List<MeloXLocalBackup.PreImportBackup>>(emptyList())
    }
    var pendingRestore by remember {
        mutableStateOf<MeloXLocalBackup.PreImportBackup?>(null)
    }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        preImportBackups = withContext(Dispatchers.IO) {
            MeloXLocalBackup.preImportBackups(context)
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        busyLabel = "正在导出备份…"
        status = null
        scope.launch {
            status = runCatching {
                withContext(Dispatchers.IO) { MeloXLocalBackup.exportTo(context, uri) }
            }.fold(
                onSuccess = {
                    MeloXInlineMessage.success(
                        "已导出备份（${it.stores} 个数据组、${it.entries} 项，不含登录凭证）",
                    )
                },
                onFailure = { MeloXInlineMessage.error("导出失败：${it.meloXUserMessage("未知错误")}") },
            )
            busy = false
            busyLabel = null
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        busyLabel = "正在读取备份文件…"
        status = null
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { MeloXLocalBackup.inspect(context, uri) }
            }.onSuccess { summary ->
                pendingImport = uri to summary
            }.onFailure {
                status = MeloXInlineMessage.error("备份文件无效：${it.meloXUserMessage("未知错误")}")
            }
            busy = false
            busyLabel = null
        }
    }

    // Same group card as every other settings group (was bare text on the
    // page background).
    MeloXIosGroupedList(modifier.fillMaxWidth(), surfaceColor = MaterialTheme.colorScheme.surface) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text("本地备份", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Text(
            "导出设置、本地歌单、收藏、历史、关注艺人、统计、播放模式、歌词绑定/偏移与云端歌单镜像为 JSON 文件" +
                "（不含下载的音频文件、各音源登录凭证、WebDAV 服务器配置、插件/LX 脚本、缓存与法律同意状态）。" +
                "未开启 WebDAV 时，这是换机/卸载前保留数据的唯一方式。导入只覆盖备份中包含的数据组；" +
                "备份缺少的数据组会保留本机现有数据，不会被清空。",
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .62f),
            fontSize = 13.sp,
            lineHeight = 19.sp,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        Row(Modifier.fillMaxWidth()) {
            MeloXGlassButton(
                onClick = {
                    val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                    exportLauncher.launch("lyra-backup-$stamp.json")
                },
                modifier = Modifier.weight(1f),
                enabled = !busy,
                style = MeloXGlassButtonStyle.Bordered,
            ) { Text("导出备份") }
            Spacer(Modifier.width(10.dp))
            MeloXGlassButton(
                onClick = { importLauncher.launch(arrayOf("application/json", "text/plain")) },
                modifier = Modifier.weight(1f),
                enabled = !busy,
                style = MeloXGlassButtonStyle.Bordered,
            ) { Text("导入备份") }
        }
        if (busy) {
            Row(
                Modifier.fillMaxWidth().padding(top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(
                    busyLabel ?: "处理中…",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = .62f),
                    modifier = Modifier.padding(start = 10.dp),
                )
            }
        }
        status?.let {
            MeloXInlineMessageText(it, modifier = Modifier.padding(top = 8.dp))
        }
        if (preImportBackups.isNotEmpty()) {
            Text(
                "导入前备份（最近 ${preImportBackups.size} 份，自动保留）",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 14.dp),
            )
            Text(
                "每次导入前都会自动保存一份当前数据；导入结果不对时可从这里恢复。" +
                    "恢复前同样会先保存一份当前数据，可来回撤销。",
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .62f),
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(vertical = 6.dp),
            )
            preImportBackups.forEach { backup ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Text(
                        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                            .format(Date(backup.modifiedAtMs)) +
                            " · ${backup.sizeBytes / 1024}KB",
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                    )
                    MeloXGlassButton(
                        onClick = { pendingRestore = backup },
                        enabled = !busy,
                        style = MeloXGlassButtonStyle.Bordered,
                    ) { Text("恢复") }
                }
            }
        }
    }
    }

    val lastPendingImport = rememberLastNonNull(pendingImport)
    MeloXGlassDialog(visible = pendingImport != null, onDismiss = { pendingImport = null }) {
        lastPendingImport?.let { (uri, summary) ->
            MeloXGlassDialogScaffold(
                title = "覆盖导入备份？",
                cancelText = "取消",
                onCancel = { pendingImport = null },
                confirmText = if (summary.accountFingerprintMismatch) "仍要导入并合并" else "覆盖导入",
                confirmTier = MeloXDialogButtonTier.Destructive,
                onConfirm = {
                        pendingImport = null
                        busy = true
                        busyLabel = "正在导入备份…"
                        status = null
                        scope.launch {
                            status = runCatching {
                                withContext(Dispatchers.IO) {
                                    MeloXLocalBackup.importFrom(
                                        context,
                                        uri,
                                        // The dialog above is the explicit
                                        // confirmation for a foreign-account
                                        // backup; without it import refuses.
                                        allowAccountMismatch =
                                            summary.accountFingerprintMismatch,
                                    )
                                }
                            }.fold(
                                onSuccess = {
                                    preImportBackups = withContext(Dispatchers.IO) {
                                        MeloXLocalBackup.preImportBackups(context)
                                    }
                                    MeloXInlineMessage.success(
                                        "导入完成（实际导入 ${it.entries} 项），" +
                                            "导入前数据已保存，可在下方恢复",
                                    )
                                },
                                onFailure = {
                                    MeloXInlineMessage.error("导入失败：${it.meloXUserMessage("未知错误")}")
                                },
                            )
                            busy = false
                            busyLabel = null
                        }
                },
            ) {
            Text(
                buildString {
                    append(
                        "将用备份中的 ${summary.stores} 个数据组（实际导入 ${summary.entries} 项）" +
                            "覆盖当前设置、本地歌单、收藏、历史与统计。",
                    )
                    if (summary.missingStores.isNotEmpty()) {
                        append(
                            "备份缺少 ${summary.missingStores.size} 个数据组，" +
                                "这些数据组将保留本机现有数据，不会被清空。",
                        )
                    }
                    if (summary.skippedSensitiveEntries > 0) {
                        append(
                            "备份中 ${summary.skippedSensitiveEntries} 项凭证/同意状态将被跳过，不会导入。",
                        )
                    }
                    append(
                        "导入前会自动保存一份当前数据的备份，可在下方「导入前备份」中恢复。" +
                            "导入后收藏与设置立即刷新，部分页面可能需要重启应用才完全生效。",
                    )
                    if (summary.accountFingerprintMismatch) {
                        append(
                            "\n\n⚠ 该备份属于另一个 WebDAV 账号。继续导入会把备份数据合并进" +
                                "当前登录的 WebDAV 账号并在下次同步时上传；如果这不是你想要的，" +
                                "请先退出当前 WebDAV 登录再导入。",
                        )
                    }
                },
                color = if (summary.accountFingerprintMismatch) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = .72f)
                },
                fontSize = 14.sp,
                lineHeight = 20.sp,
                modifier = Modifier,
            )
            }
        }
    }

    val lastPendingRestore = rememberLastNonNull(pendingRestore)
    MeloXGlassDialog(visible = pendingRestore != null, onDismiss = { pendingRestore = null }) {
        lastPendingRestore?.let { backup ->
            MeloXGlassDialogScaffold(
                title = "恢复导入前备份？",
                cancelText = "取消",
                onCancel = { pendingRestore = null },
                confirmText = "恢复",
                confirmTier = MeloXDialogButtonTier.Destructive,
                onConfirm = {
                        pendingRestore = null
                        busy = true
                        busyLabel = "正在恢复备份…"
                        status = null
                        scope.launch {
                            status = runCatching {
                                withContext(Dispatchers.IO) {
                                    MeloXLocalBackup.restorePreImportBackup(
                                        context,
                                        backup.name,
                                        // Restoring our own pre-import snapshot
                                        // is an explicit user choice in this
                                        // dialog, even if the account changed
                                        // since it was written.
                                        allowAccountMismatch = true,
                                    )
                                }
                            }.fold(
                                onSuccess = {
                                    preImportBackups = withContext(Dispatchers.IO) {
                                        MeloXLocalBackup.preImportBackups(context)
                                    }
                                    MeloXInlineMessage.success(
                                        "已恢复导入前备份（实际导入 ${it.entries} 项）",
                                    )
                                },
                                onFailure = {
                                    MeloXInlineMessage.error("恢复失败：${it.meloXUserMessage("未知错误")}")
                                },
                            )
                            busy = false
                            busyLabel = null
                        }
                },
            ) {
            Text(
                "将用 " +
                    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                        .format(Date(backup.modifiedAtMs)) +
                    " 保存的导入前数据覆盖当前设置、本地歌单、收藏、历史与统计。" +
                    "恢复前会再自动保存一份当前数据，恢复错了也能撤销。" +
                    "备份缺少的数据组保留本机现有数据，不会被清空。",
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .72f),
                fontSize = 14.sp,
                lineHeight = 20.sp,
                modifier = Modifier,
            )
            }
        }
    }
}
