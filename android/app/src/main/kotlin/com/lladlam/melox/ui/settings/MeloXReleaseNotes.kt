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
        "全新玻璃质感界面：按钮、菜单、下拉与底部面板统一材质和圆角，覆盖播放页、设置、消息与曲库等界面。",
        "歌曲分享改为海报：可勾选 0–4 行歌词，生成图片后系统分享。",
        "海报支持两种样式：样式1 为 4:5 主色渐变大封面海报（默认）；样式2 为 1:1 歌词卡片，选中歌词后可切换。",
        "列表支持左滑露出「更多」，菜单支持按住滑动选择。",
        "底部面板全宽贴底并支持下滑关闭，遮罩完整覆盖整屏。",
        "菜单文字统一左对齐，设置项下拉从选中值处展开。",
        "修复分享海报封面模糊问题，分享时改用高清封面。",
    )

    private val englishEntries = listOf(
        "New glass material across the app: buttons, menus, dropdowns and bottom panels now share one material and corner radius, covering the player, settings, messages and library.",
        "Song sharing is now a poster: pick 0–4 lyric lines and share the generated image through the system share sheet.",
        "Two poster styles: Style 1 is a 4:5 cover poster with a dominant-colour gradient (default); Style 2 is a 1:1 lyric card, available once lyrics are selected.",
        "Swipe a list row left to reveal More; menus also support press-and-slide selection.",
        "Bottom panels are full-width and edge-flush, support swipe-down dismissal, and their scrim covers the whole screen.",
        "Menu labels are left-aligned, and setting dropdowns expand from the selected value.",
        "Fixed blurry poster artwork by using a high-resolution cover when sharing.",
    )
}
