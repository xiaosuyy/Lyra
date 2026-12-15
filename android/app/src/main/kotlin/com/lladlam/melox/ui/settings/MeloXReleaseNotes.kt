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
        "WebDAV 同步：非网易云歌曲删除后不再复活，远端损坏时中止同步不再覆盖，覆盖前自动备份，本地收藏不再被同步清除。",
        "本地歌单歌曲按音源区分，重扫保留识别结果与缓存歌词。",
        "安全：局域网默认关闭、PIN 升为 6 位，WebDAV 默认校验证书，登录态加密存储，脚本禁止访问内网。",
        "闪退：大封面采样解码，重复条目列表不再闪退，离线损坏曲目不再无限跳歌，冷启动不再自动出声。",
    )

    private val englishEntries = listOf(
        "WebDAV sync: deletions of non-NetEase tracks no longer resurrect, unrecognized remote data aborts sync instead of overwriting, remote snapshot is backed up before overwrite, local favorites survive sync.",
        "Local playlist tracks are keyed by source; rescans keep recognition results and cached lyrics.",
        "Security: LAN off by default with 6-digit PIN, WebDAV verifies certificates by default, sessions encrypted at rest, scripts blocked from private networks.",
        "Crashes: sampled artwork decoding, duplicate-item lists hardened, offline error-skip capped, no autoplay after cold start.",
    )
}
