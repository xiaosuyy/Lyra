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
        "修复打开部分歌单后自动播放第一首时卡住、无法播放的问题。",
        "修复本地自建歌单添加在线歌曲后详情空白的问题，并自动使用歌曲封面作为歌单封面。",
        "播放详情“更多”中所有音源均支持添加到歌单。",
        "本地歌单左滑支持“从此歌单中移除”，移除歌曲不再触发页面转场动画。",
    )

    private val englishEntries = listOf(
        "Fixed some playlists getting stuck when auto-playing the first track after opening.",
        "Fixed local playlists appearing blank after adding online tracks, and added automatic covers from song artwork.",
        "All sources now offer Add to playlist in the player More menu.",
        "Local playlists now support Remove from this playlist via swipe, without an unwanted page transition.",
    )
}
