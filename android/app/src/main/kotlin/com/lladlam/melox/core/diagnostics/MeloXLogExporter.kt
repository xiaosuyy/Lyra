package com.lladlam.melox.core.diagnostics

import android.content.Context
import android.net.Uri
import android.os.Build
import com.lladlam.melox.core.music.provider.ProviderAccountManager
import java.io.IOException
import java.util.concurrent.TimeUnit

data class MeloXLogExportResult(
    val lineCount: Int,
)

data class MeloXLogDeviceInfo(
    val androidVersion: String,
    val phoneModel: String,
    val systemVersion: String,
    val loggedMusicSources: List<String>,
)

object MeloXLogExporter {
    private const val CommandTimeoutSeconds = 12L

    fun collectDeviceInfo(context: Context): MeloXLogDeviceInfo {
        val loggedSources = ProviderAccountManager(context).allStates()
            .filter { it.loggedIn }
            .map { it.source.displayName }
        return MeloXLogDeviceInfo(
            androidVersion = "${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）",
            phoneModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            systemVersion = detectSystemVersion(),
            loggedMusicSources = loggedSources,
        )
    }

    /**
     * In-app preview: recent crash reports plus the tail of this process's
     * logcat. The returned text is exactly what the export flow saves, fully
     * redacted via [MeloXLogRedactor]; the first lines state the total size
     * so a UI that only renders the head of the string (the settings dialog
     * historically showed the first 6,000 chars) is a clearly labelled
     * partial preview, never a blind confirm of an unseen remainder.
     * Callers should still render the whole text scrollably when possible.
     */
    fun previewRecentLogs(
        context: Context,
        maxLogLines: Int = 2_000,
        deviceInfo: MeloXLogDeviceInfo = collectDeviceInfo(context),
    ): String {
        val logcat = runCatching { readProcessLogs() }.getOrNull()
        val crashReports = runCatching {
            MeloXCrashRecorder.readRecentReports(context, limit = 3)
        }.getOrDefault("")
        val body = MeloXLogRedactor.redact(buildString {
            appendLine("Lyra Android 日志预览")
            appendLine("应用版本：${runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrDefault("未知")}")
            appendLine("Android 版本：${deviceInfo.androidVersion}")
            appendLine("手机型号：${deviceInfo.phoneModel}")
            appendLine("系统版本：${deviceInfo.systemVersion}")
            appendLine("已登录音乐源：${deviceInfo.loggedMusicSources.joinToString("、").ifBlank { "无" }}")
            appendLine()
            val usbDiagnostics = com.lladlam.melox.usb.UsbAudioDiagnostics.report
            if (usbDiagnostics.isNotBlank()) {
                appendLine("=== 最近一次 USB 音频尝试 ===")
                appendLine(usbDiagnostics)
                appendLine()
            }
            if (crashReports.isNotBlank()) {
                appendLine("=== 崩溃现场记录 ===")
                appendLine(crashReports)
                appendLine()
            }
            val anrReports = runCatching { MeloXProcessDiagnostics.readRecentAnrReports(context, limit = 1) }.getOrDefault("")
            if (anrReports.isNotBlank()) {
                appendLine("=== 主线程卡顿现场（疑似 ANR） ===")
                appendLine(anrReports)
                appendLine()
            }
            val exitReports = runCatching { MeloXProcessDiagnostics.readRecentExitReports(context, limit = 2) }.getOrDefault("")
            if (exitReports.isNotBlank()) {
                appendLine("=== 系统回填的进程退出记录 ===")
                appendLine(exitReports)
                appendLine()
            }
            appendLine("=== 当前 Lyra 进程日志 ===")
            val lines = logcat?.text.orEmpty().lineSequence().filter(String::isNotBlank).toList()
            if (lines.isEmpty()) {
                appendLine("（当前没有可读取的应用日志）")
            } else {
                appendLine(lines.takeLast(maxLogLines).joinToString(separator = "\n"))
                if (lines.size > maxLogLines) {
                    appendLine()
                    appendLine("（仅包含最近 $maxLogLines 行进程日志）")
                }
            }
        })
        val totalLines = body.count { it == '\n' } + 1
        return buildString {
            appendLine("【导出内容已脱敏：以下全文共 ${body.length} 字符 / $totalLines 行（不含本说明）。")
            appendLine("若预览界面只显示了开头部分，保存的仍是以下全文；请确认后再保存。】")
            append(body)
        }
    }

    fun exportRecentLogs(
        context: Context,
        uri: Uri,
        deviceInfo: MeloXLogDeviceInfo = collectDeviceInfo(context),
    ): MeloXLogExportResult {
        val logcat = readProcessLogs()
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        // Same redaction as the preview path; this entry point previously
        // wrote crash reports + logcat verbatim.
        val content = MeloXLogRedactor.redact(buildString {
            appendLine("Lyra Android 日志")
            appendLine("日志范围：当前 Lyra 进程可读取的全部日志")
            appendLine("导出时间：${System.currentTimeMillis()}")
            appendLine("进程：${android.os.Process.myPid()}")
            appendLine("应用包名：${context.packageName}")
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION") packageInfo.versionCode.toLong()
            }
            appendLine("应用版本：${packageInfo.versionName}（$versionCode）")
            appendLine("构建类型：${if (com.lladlam.melox.BuildConfig.DEBUG) "Debug" else "Release"}")
            appendLine("Android 版本：${deviceInfo.androidVersion}")
            appendLine("手机型号：${deviceInfo.phoneModel}")
            appendLine("系统版本：${deviceInfo.systemVersion}")
            appendLine("已登录音乐源：${deviceInfo.loggedMusicSources.takeIf { it.isNotEmpty() }?.joinToString("、") ?: "无"}")
            appendLine("应用日志条数：${logcat.lineCount}")
            val usbDiagnostics = com.lladlam.melox.usb.UsbAudioDiagnostics.report
            if (usbDiagnostics.isNotBlank()) {
                appendLine()
                appendLine("=== 最近一次 USB 音频尝试 ===")
                appendLine(usbDiagnostics)
            }
            // ── 崩溃现场 ──────────────────────────────────────────────────────────
            // logcat 通路在多数 ROM（含 vivo）上会被屏蔽，用户机崩溃时这里通常是空的。
            // `MeloXCrashRecorder` 直接落盘，因此是**唯一可靠**的崩溃来源，放在最前面。
            val crashReports = MeloXCrashRecorder.readRecentReports(context, limit = 3)
            appendLine("崩溃现场记录：${MeloXCrashRecorder.reportCount(context)} 份（此处最多附最近 3 份）")
            val anrReports = runCatching { MeloXProcessDiagnostics.readRecentAnrReports(context, limit = 3) }.getOrDefault("")
            val exitReports = runCatching { MeloXProcessDiagnostics.readRecentExitReports(context, limit = 5) }.getOrDefault("")
            appendLine("主线程卡顿记录（疑似 ANR）：${MeloXProcessDiagnostics.anrReportCount(context)} 份（此处最多附最近 3 份）")
            appendLine("系统进程退出记录（原生崩溃/ANR/内存不足等回填）：${MeloXProcessDiagnostics.exitReportCount(context)} 份（此处最多附最近 5 份）")
            appendLine()
            if (crashReports.isNotBlank()) {
                appendLine("以下为最近崩溃的完整堆栈（含崩溃时玻璃是否在渲染）：")
                appendLine()
                append(crashReports)
                appendLine()
                appendLine()
            }
            if (anrReports.isNotBlank()) {
                appendLine("以下为主线程卡顿（疑似 ANR）时抓取的主线程与全部线程堆栈：")
                appendLine()
                append(anrReports)
                appendLine()
                appendLine()
            }
            if (exitReports.isNotBlank()) {
                appendLine("以下为系统回填的进程退出记录（上一次进程为何退出，含原生崩溃/ANR/被信号终止/低内存回收）：")
                appendLine()
                append(exitReports)
                appendLine()
                appendLine()
            }
            appendLine("以下为当前 Lyra 进程日志，不包含其他应用进程日志：")
            appendLine()
            append(logcat.text.ifBlank { "（当前没有可读取的应用日志）\n" })
        })

        context.contentResolver.openOutputStream(uri)?.use { output ->
            output.write(content.toByteArray(Charsets.UTF_8))
        } ?: throw IOException("无法打开导出文件")

        return MeloXLogExportResult(logcat.lineCount)
    }

    private fun readProcessLogs(): ProcessLogResult {
        val process = runCatching {
            ProcessBuilder(
                "logcat",
                "-d",
                "-v",
                "epoch",
                "--pid=${android.os.Process.myPid()}",
            )
                .redirectErrorStream(true)
                .start()
        }.getOrElse { throw IOException("无法读取应用日志", it) }

        // Drain stdout concurrently: logcat can fill the pipe and deadlock if
        // waitFor() runs before the stream is consumed. The polling fallback also
        // keeps API 24–25 away from Java 8-only Process.waitFor(timeout).
        val output = java.util.concurrent.CompletableFuture.supplyAsync {
            process.inputStream.bufferedReader(Charsets.UTF_8).use { reader -> reader.readText() }
        }
        output.exceptionally { error -> throw IOException("无法读取应用日志输出", error) }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(CommandTimeoutSeconds)
        while (true) {
            val exited = runCatching { process.exitValue(); true }.getOrDefault(false)
            if (exited) break
            if (System.nanoTime() >= deadline) {
                process.destroy()
                throw IOException("读取应用日志超时")
            }
            Thread.sleep(50L)
        }
        val text = output.get(CommandTimeoutSeconds, TimeUnit.SECONDS)
        if (process.exitValue() != 0) {
            throw IOException("读取应用日志失败（退出码 ${process.exitValue()}）")
        }

        val lines = text.lineSequence().filter(String::isNotBlank).toList()
        return ProcessLogResult(
            text = lines.joinToString(separator = "\n", postfix = if (lines.isEmpty()) "" else "\n"),
            lineCount = lines.size,
        )
    }

    private fun detectSystemVersion(): String {
        val hyperOsName = systemProperty("ro.mi.os.version.name")
        val hyperOsIncremental = systemProperty("ro.odm.build.version.incremental")
            .ifBlank { systemProperty("ro.mi.os.version.incremental") }
            .ifBlank { systemProperty("ro.build.version.incremental") }
        if (hyperOsName.isNotBlank() || hyperOsIncremental.startsWith("OS")) {
            val version = Regex("OS(\\d+(?:\\.\\d+){1,2})")
                .find(hyperOsIncremental)
                ?.groupValues
                ?.getOrNull(1)
                ?.takeIf(String::isNotBlank)
                ?: hyperOsName
            return "HyperOS ${version.ifBlank { "未知" }}"
        }

        val miui = systemProperty("ro.miui.ui.version.name")
        if (miui.isNotBlank()) return "MIUI $miui"

        val colorOs = systemProperty("ro.build.version.oplusrom")
        if (colorOs.isNotBlank()) return "ColorOS $colorOs"

        val originOs = systemProperty("ro.vivo.os.version")
        if (originOs.isNotBlank()) return "OriginOS $originOs"

        val harmonyOs = systemProperty("hw_sc.build.platform.version")
        if (harmonyOs.isNotBlank()) return "HarmonyOS $harmonyOs"

        val magicOs = systemProperty("ro.build.version.magic")
        if (magicOs.isNotBlank()) return "MagicOS $magicOs"

        val oneUi = systemProperty("ro.build.version.oneui")
        if (oneUi.isNotBlank()) return "One UI $oneUi"

        return Build.DISPLAY.takeIf(String::isNotBlank) ?: "未知"
    }

    private fun systemProperty(name: String): String = runCatching {
        Class.forName("android.os.SystemProperties")
            .getMethod("get", String::class.java)
            .invoke(null, name) as? String
    }.getOrNull().orEmpty().trim()

    private data class ProcessLogResult(
        val text: String,
        val lineCount: Int,
    )
}
