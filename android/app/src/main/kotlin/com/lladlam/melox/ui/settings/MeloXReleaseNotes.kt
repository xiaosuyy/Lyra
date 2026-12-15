package com.lladlam.melox.ui.settings

import java.util.Locale

/** Local, offline "what's new" notes for the installed build. */
internal data class MeloXReleaseNotes(
    val version: String,
    val entries: List<String>,
)

internal object MeloXReleaseNotesCatalog {
    fun current(version: String = com.lladlam.melox.BuildConfig.VERSION_NAME): MeloXReleaseNotes {
        val chinese = Locale.getDefault().language.lowercase(Locale.ROOT).startsWith("zh")
        val entries = if (chinese) chineseEntries else englishEntries
        return MeloXReleaseNotes(version, entries)
    }

    private val chineseEntries = listOf(
        "设置 → 关于 新增「导出日志」按钮：一键把当前进程日志、崩溃现场与设备信息保存到本地。",
        "导出内容新增主线程卡顿（疑似 ANR）线程堆栈。",
        "导出内容新增系统回填的进程退出原因：原生崩溃、ANR、被信号终止、内存不足被回收等。",
        "本版本为最后一次更新，如无重大 bug 将不再更新。",
    )

    private val englishEntries = listOf(
        "Settings → About now has an Export logs button that saves the current process log, crash reports and device info to a local file.",
        "Exported logs now include main-thread stall (suspected ANR) stack traces.",
        "Exported logs now include system-reported process exit reasons: native crash, ANR, killed by signal, low-memory reclaim and more.",
        "This is the final update; no further versions unless a major bug appears.",
    )
}
