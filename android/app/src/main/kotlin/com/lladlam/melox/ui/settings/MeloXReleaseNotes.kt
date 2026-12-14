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
        "本地歌单分享支持导出 CSV：包含歌单名、曲名、艺人与专辑。",
        "导出文件可被主流歌单迁移工具识别，重建同名歌单。",
        "在线歌单分享保持不变；空歌单会提示「歌单还没有歌曲」。",
        "本版本为最后一次更新，如无重大 bug 将不再更新。",
    )

    private val englishEntries = listOf(
        "Local playlists can now be shared as CSV with playlist name, track, artist and album.",
        "The exported file can be imported by mainstream playlist transfer tools to rebuild the same playlists.",
        "Online playlist sharing is unchanged, and empty playlists show a notice.",
        "This is the final update; no further versions unless a major bug appears.",
    )
}
