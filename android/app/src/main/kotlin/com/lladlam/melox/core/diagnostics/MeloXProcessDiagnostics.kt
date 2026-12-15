package com.lladlam.melox.core.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.annotation.RequiresApi
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 崩溃/闪退的补充诊断通道（与 [MeloXCrashRecorder] 配套）：
 *
 * 1. 主线程卡顿看门狗：Java 异常处理器接不住 ANR。这里用独立线程向主线程
 *    Looper 投递探针，超过 [MainThreadStallMs] 未被处理就把主线程（及其他线程）
 *    堆栈 + 设备信息落盘到 filesDir/anr/。只记录，不做任何降级。
 * 2. 系统进程退出回填（API 30+）：Java 层接不住的原生崩溃、ANR、被信号终止、
 *    低内存被杀等，进程已死无法自己落盘，下次启动时从
 *    [ActivityManager.getHistoricalProcessExitReasons] 取回原因和系统附加轨迹。
 */
object MeloXProcessDiagnostics {
    private const val AnrDirName = "anr"
    private const val ExitDirName = "exit"
    private const val AnrFilePrefix = "anr-"
    private const val ExitFilePrefix = "exit-"
    private const val MaxAnrReports = 5
    private const val MaxExitReports = 10
    private const val MainThreadStallMs = 5_000L
    private const val ProbeDelayMs = 500L
    private const val MinDumpIntervalMs = 10_000L
    private const val MaxTraceBytes = 256 * 1024
    private const val ExitPrefsName = "melox_process_exit"
    private const val ExitPrefsKeyLastTimestamp = "last_recorded_ts"

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        runCatching { startWatchdog(appContext) }
        runCatching {
            Thread({ if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) runCatching { recordHistoricalExits(appContext) } }, "lyra-exit-reasons")
                .apply { isDaemon = true }
                .start()
        }
    }

    fun readRecentAnrReports(context: Context, limit: Int = 3): String =
        readReports(anrDir(context), AnrFilePrefix, limit)

    fun anrReportCount(context: Context): Int = listReports(anrDir(context), AnrFilePrefix).size

    fun readRecentExitReports(context: Context, limit: Int = 5): String =
        readReports(exitDir(context), ExitFilePrefix, limit)

    fun exitReportCount(context: Context): Int = listReports(exitDir(context), ExitFilePrefix).size

    // ── 主线程卡顿看门狗 ─────────────────────────────────────────────────────

    private fun startWatchdog(context: Context) {
        if (Looper.getMainLooper() == null) return
        val handler = Handler(Looper.getMainLooper())
        Thread({
            var lastDumpAt = 0L
            while (true) {
                // 探针带延迟投递，保证主线程正常时约每秒只处理两条；同时探测窗口
                // 始终有一枚探针在途，不会出现「刚 ack 就卡住」而漏抓的空窗。
                val latch = CountDownLatch(1)
                handler.postDelayed({ latch.countDown() }, ProbeDelayMs)
                val startedAt = SystemClock.elapsedRealtime()
                val acked = latch.await(ProbeDelayMs + MainThreadStallMs, TimeUnit.MILLISECONDS)
                if (acked) continue
                // 退后台被系统冻结（cached app freezer）解冻后也会超时，不算 ANR。
                val visible = isProcessVisible()
                val stalledMs = (SystemClock.elapsedRealtime() - startedAt - ProbeDelayMs).coerceAtLeast(0L)
                android.util.Log.i("MeloXProcDiag", "watchdog timeout: stalledMs=$stalledMs visible=$visible")
                if (!visible) continue
                if (startedAt - lastDumpAt >= MinDumpIntervalMs) {
                    lastDumpAt = startedAt
                    runCatching { writeAnrReport(context, stalledMs) }
                        .onFailure { android.util.Log.w("MeloXProcDiag", "writeAnrReport failed", it) }
                }
                // 一次卡顿只记一份：等主线程恢复后再继续探测。
                val recovered = CountDownLatch(1)
                handler.post { recovered.countDown() }
                while (!recovered.await(MainThreadStallMs, TimeUnit.MILLISECONDS)) {
                    // 仍卡着，不重复写盘。
                }
            }
        }, "lyra-anr-watchdog")
            .apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 }
            .start()
    }

    private fun isProcessVisible(): Boolean = runCatching {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }.getOrDefault(false)

    private fun writeAnrReport(context: Context, stalledMs: Long) {
        val dir = anrDir(context)
        if (!dir.exists() && !dir.mkdirs()) return
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
        val text = buildString {
            appendLine("=== Lyra 主线程卡顿现场（疑似 ANR） ===")
            appendLine("时间：$stamp（${System.currentTimeMillis()}）")
            appendLine("主线程无响应已持续：≥ ${stalledMs.coerceAtLeast(MainThreadStallMs)} ms（阈值 ${MainThreadStallMs} ms）")
            appendLine("进程：${Process.myPid()}")
            appendLine("应用包名：${context.packageName}")
            appendLine("应用版本：${versionName(context)}")
            appendLine("构建类型：${if (com.lladlam.melox.BuildConfig.DEBUG) "Debug" else "Release"}")
            appendLine("卡顿时玻璃在渲染：${MeloXCrashRecorder.glassRenderingActive}")
            appendLine("Android：${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）")
            appendLine("设备：${Build.MANUFACTURER} ${Build.MODEL}（${Build.DEVICE}）")
            appendLine("ABI：${Build.SUPPORTED_ABIS.joinToString("、")}")
            appendLine()
            val main = Looper.getMainLooper()?.thread
            appendLine("=== 主线程堆栈（${main?.name ?: "main"}，${main?.state ?: "?"}） ===")
            main?.stackTrace?.forEach { appendLine("    at $it") }
            appendLine()
            appendLine("=== 全部线程堆栈 ===")
            val stacks = runCatching { Thread.getAllStackTraces() }.getOrNull().orEmpty()
            var frames = 0
            for ((thread, stack) in stacks) {
                if (thread === main) continue
                if (length > MaxTraceBytes) {
                    appendLine("…（其余线程省略）")
                    break
                }
                appendLine("--- ${thread.name}（${thread.state}，daemon=${thread.isDaemon}） ---")
                appendLine("    at ${stack.joinToString("\n    at ")}")
                frames++
                if (frames >= 80) {
                    appendLine("…（其余线程省略）")
                    break
                }
            }
        }
        runCatching { File(dir, "$AnrFilePrefix$stamp.txt").writeText(MeloXLogRedactor.redact(text)) }
        prune(dir, AnrFilePrefix, MaxAnrReports)
    }

    // ── 系统进程退出原因回填（API 30+） ──────────────────────────────────────

    @RequiresApi(Build.VERSION_CODES.R)
    private fun recordHistoricalExits(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        val exits = runCatching {
            activityManager.getHistoricalProcessExitReasons(context.packageName, 0, 24)
        }.getOrNull().orEmpty()
        if (exits.isEmpty()) return
        val prefs = context.getSharedPreferences(ExitPrefsName, Context.MODE_PRIVATE)
        val lastRecorded = prefs.getLong(ExitPrefsKeyLastTimestamp, 0L)
        var newest = lastRecorded
        val dir = exitDir(context)
        for (info in exits) {
            if (info.pid == Process.myPid()) continue
            if (info.reason !in InterestingExitReasons) continue
            if (info.timestamp <= lastRecorded) continue
            runCatching {
                if (!dir.exists() && !dir.mkdirs()) return
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(info.timestamp))
                val file = File(dir, "$ExitFilePrefix$stamp-${info.pid}.txt")
                file.writeText(MeloXLogRedactor.redact(renderExitReport(context, info)))
            }
            if (info.timestamp > newest) newest = info.timestamp
        }
        if (newest > lastRecorded) {
            prefs.edit().putLong(ExitPrefsKeyLastTimestamp, newest).apply()
            prune(dir, ExitFilePrefix, MaxExitReports)
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun renderExitReport(context: Context, info: ApplicationExitInfo): String = buildString {
        appendLine("=== Lyra 进程退出记录（系统回填） ===")
        appendLine("退出时间：${formatMillis(info.timestamp)}（${info.timestamp}）")
        appendLine("退出原因：${reasonLabel(info.reason)}（reason=${info.reason}）")
        appendLine("系统描述：${info.description.orEmpty().ifBlank { "（无）" }}")
        appendLine("进程：${info.processName}（pid=${info.pid}）")
        appendLine("重要性：${info.importance}   状态：${info.status}")
        val pss = runCatching { info.pss }.getOrNull()
        val rss = runCatching { info.rss }.getOrNull()
        if (pss != null || rss != null) {
            appendLine("内存：PSS=${pss ?: "?"} KB，RSS=${rss ?: "?"} KB")
        }
        appendLine("当前包名：${context.packageName}   当前版本：${versionName(context)}")
        appendLine("Android：${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）")
        appendLine("设备：${Build.MANUFACTURER} ${Build.MODEL}（${Build.DEVICE}）")
        val trace = readTrace(info)
        appendLine()
        if (trace.isBlank()) {
            appendLine("系统未提供附加轨迹（该退出原因或 ROM 无 trace）。")
        } else {
            appendLine("=== 系统附加轨迹 ===")
            append(trace)
            if (!trace.endsWith("\n")) appendLine()
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun readTrace(info: ApplicationExitInfo): String {
        val stream = runCatching { info.traceInputStream }.getOrNull() ?: return ""
        return runCatching {
            stream.use { input ->
                val buffer = ByteArray(MaxTraceBytes)
                var total = 0
                while (total < buffer.size) {
                    val read = input.read(buffer, total, buffer.size - total)
                    if (read <= 0) break
                    total += read
                }
                val text = String(buffer, 0, total, Charsets.UTF_8)
                if (total >= MaxTraceBytes) "$text\n…（轨迹过长，已截断）\n" else text
            }
        }.getOrDefault("")
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private val InterestingExitReasons: Set<Int> = setOf(
        ApplicationExitInfo.REASON_CRASH,
        ApplicationExitInfo.REASON_CRASH_NATIVE,
        ApplicationExitInfo.REASON_ANR,
        ApplicationExitInfo.REASON_SIGNALED,
        ApplicationExitInfo.REASON_LOW_MEMORY,
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
        ApplicationExitInfo.REASON_DEPENDENCY_DIED,
    )

    @RequiresApi(Build.VERSION_CODES.R)
    private fun reasonLabel(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "应用主动退出"
        ApplicationExitInfo.REASON_SIGNALED -> "被信号终止（闪退/被系统杀）"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "内存不足被系统回收"
        ApplicationExitInfo.REASON_CRASH -> "Java 未捕获异常崩溃"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "原生崩溃（native crash）"
        ApplicationExitInfo.REASON_ANR -> "应用无响应（ANR）"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "启动初始化失败"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "资源占用过高被系统终止"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "依赖进程死亡导致退出"
        else -> "其他退出（reason=$reason）"
    }

    private fun formatMillis(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(millis))

    // ── 文件存取 ────────────────────────────────────────────────────────────

    private fun anrDir(context: Context): File = File(context.filesDir, AnrDirName)

    private fun exitDir(context: Context): File = File(context.filesDir, ExitDirName)

    private fun listReports(dir: File, prefix: String): List<File> =
        runCatching {
            dir.listFiles { file -> file.isFile && file.name.startsWith(prefix) }?.sortedBy { it.name }
        }.getOrNull().orEmpty()

    private fun readReports(dir: File, prefix: String, limit: Int): String {
        val files = listReports(dir, prefix).takeLast(limit.coerceAtLeast(0))
        if (files.isEmpty()) return ""
        return files.joinToString(separator = "\n") { file ->
            runCatching { MeloXLogRedactor.redact(file.readText()) }.getOrElse { "（无法读取 ${file.name}）" }
        }
    }

    private fun prune(dir: File, prefix: String, max: Int) {
        val files = listReports(dir, prefix)
        if (files.size <= max) return
        runCatching { files.dropLast(max).forEach { it.delete() } }
    }

    private fun versionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
    }.getOrDefault("?")
}
