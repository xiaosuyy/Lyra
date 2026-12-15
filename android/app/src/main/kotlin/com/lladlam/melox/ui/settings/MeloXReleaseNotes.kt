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
        "修复歌单中同一首歌出现多次（如 WebDAV 同步歌单）时，打开歌单详情闪退的问题。",
        "搜索结果、专辑详情、批量下载与播放记录等列表同样修复，重复曲目可正常显示。",
    )

    private val englishEntries = listOf(
        "Fixed a crash when opening a playlist that contains the same track more than once (common in synced WebDAV playlists).",
        "Search results, album details, batch download and play history lists were hardened the same way, so duplicate tracks display normally.",
    )
}
