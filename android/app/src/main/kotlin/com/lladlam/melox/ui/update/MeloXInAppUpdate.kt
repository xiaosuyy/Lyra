package com.lladlam.melox.ui.update

import com.lladlam.melox.ui.meloXUserMessage

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lladlam.melox.BuildConfig
import com.lladlam.melox.core.update.MeloXApkDelta
import com.lladlam.melox.core.update.MeloXRelease
import com.lladlam.melox.core.update.MeloXUpdateClient
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXToast
import kotlinx.coroutines.launch

/**
 * In-app update flow for the settings About page, so manual update uses the
 * same verified download + installer path as the startup dialog instead of
 * bouncing to the browser. Parent wiring: replace the settings "open
 * download page" action with `MeloXInAppUpdateSection(release)`.
 */
@Composable
fun MeloXInAppUpdateSection(release: MeloXRelease, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var downloading by remember(release.version) { mutableStateOf(false) }
    var progress by remember(release.version) { mutableStateOf<Float?>(null) }
    var status by remember(release.version) { mutableStateOf<String?>(null) }
    val client = remember { MeloXUpdateClient(context) }
    if (!client.isNewer(release.version, BuildConfig.VERSION_NAME)) return
    Column(modifier.fillMaxWidth()) {
        if (release.securityCritical) {
            Text(
                "此版本修复了严重安全问题，建议立即更新。",
                color = MaterialTheme.colorScheme.error,
                fontSize = 13.sp,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        MeloXGlassButton(
            onClick = {
                if (downloading) return@MeloXGlassButton
                if (release.apkUrl == null) {
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(release.pageUrl))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                    return@MeloXGlassButton
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    !context.packageManager.canRequestPackageInstalls()
                ) {
                    runCatching {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:${context.packageName}"),
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                    MeloXToast.show(context, "请允许安装未知来源应用后重试")
                    return@MeloXGlassButton
                }
                downloading = true
                progress = 0f
                status = null
                scope.launch {
                    val result = runCatching {
                        client.downloadApk(release) { fraction -> progress = fraction }
                    }
                    downloading = false
                    progress = null
                    val apk = result.getOrNull()
                    status = when {
                        apk != null && MeloXApkDelta.launchInstaller(context, apk) -> null
                        apk != null -> "无法拉起系统安装器"
                        else -> result.exceptionOrNull()?.meloXUserMessage("下载失败")
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = !downloading,
            style = MeloXGlassButtonStyle.BorderedProminent,
        ) {
            Text(
                if (downloading) {
                    "正在下载更新…" + (progress?.let { " ${(it * 100).toInt()}%" } ?: "")
                } else {
                    "下载并安装 ${release.version}"
                },
            )
        }
        if (downloading) {
            LinearProgressIndicator(
                progress = { progress ?: 0f },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }
        status?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}
