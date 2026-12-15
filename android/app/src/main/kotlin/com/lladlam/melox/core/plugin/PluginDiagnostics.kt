package com.lladlam.melox.core.plugin

import android.content.Context
import android.util.AtomicFile
import com.lladlam.melox.core.music.model.SourceId
import java.io.File
import java.io.FileNotFoundException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Bounded, per-source host events. No arguments, script text, log bodies, URLs or account data. */
internal class PluginDiagnostics(context: Context, source: SourceId) {
    init { require(source.builtIn == null) }
    private val root = File(context.applicationContext.noBackupFilesDir, "melox-plugin-diagnostics-v1")
    private val file = AtomicFile(File(root, PluginPackageTrust.sha256(source.value.toByteArray(Charsets.UTF_8)) + ".json"))
    private val methods = PluginCapability.entries.flatMap { it.methods }.toSet() + "__validate"

    fun record(method: String, code: String, elapsedMs: Long) = synchronized(lock) {
        require(PluginErrors.known(code))
        val old = read()
        val events = JSONArray()
        for (i in (old.length() - 99).coerceAtLeast(0) until old.length()) events.put(old.get(i))
        events.put(JSONObject().put("time", System.currentTimeMillis()).put("method", method.takeIf { it in methods } ?: "unknown")
            .put("code", code).put("elapsedMs", elapsedMs.coerceIn(0, 3_600_000)))
        check(root.isDirectory || root.mkdirs())
        val bytes = events.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES)
        val output = file.startWrite()
        try { output.write(bytes); file.finishWrite(output) }
        catch (error: Throwable) { file.failWrite(output); throw error }
    }

    fun lines(): List<String> = synchronized(lock) {
        val values = read()
        val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
        buildList {
            for (i in 0 until values.length()) {
                val value = values.getJSONObject(i)
                val method = value.getString("method").takeIf { it in methods } ?: "unknown"
                val code = value.getString("code").takeIf(PluginErrors::known) ?: "PLUGIN_EXECUTION_FAILED"
                val timestamp = value.getLong("time").coerceAtLeast(0)
                val elapsed = value.getLong("elapsedMs").coerceIn(0, 3_600_000)
                val elapsedText = if (elapsed < 1000) "耗时 $elapsed 毫秒"
                    else "耗时 ${"%.1f".format(Locale.CHINA, elapsed / 1000.0)} 秒"
                add("${timeFormat.format(Date(timestamp))} · ${methodLabel(method)} · ${PluginErrors.message(code)} · $elapsedText")
            }
        }
    }

    private fun methodLabel(method: String): String = when (method) {
        "__validate" -> "启用校验"
        "search" -> "搜索歌曲"
        "resolvePlayback" -> "播放地址解析"
        "lyrics" -> "歌词"
        "playlists" -> "歌单列表"
        "searchPlaylists" -> "搜索歌单"
        "playlistDetail" -> "歌单详情"
        "searchAlbums" -> "搜索专辑"
        "albumDetail" -> "专辑详情"
        "searchArtists" -> "搜索歌手"
        "artistDetail" -> "歌手详情"
        "rankings" -> "榜单列表"
        "rankingTracks" -> "榜单歌曲"
        "homeFeed" -> "推荐页"
        "accountSummary" -> "账号信息"
        "userPlaylists" -> "我的歌单"
        "savedAlbums" -> "收藏专辑"
        "followedArtists" -> "关注歌手"
        "isFavorite" -> "收藏状态"
        "setFavorite" -> "设置收藏"
        "authenticationStatus" -> "登录状态"
        "resolveDownload" -> "下载地址解析"
        "resolveFallback" -> "第三方回退解析"
        else -> "未知操作"
    }

    fun clear() = synchronized(lock) { file.delete() }

    private fun read(): JSONArray = try {
        file.openRead().use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val n = input.read(buffer); if (n < 0) break
                require(output.size() + n <= MAX_BYTES) { "diagnostic file too large" }
                output.write(buffer, 0, n)
            }
            val raw = output.toString("UTF-8")
            PluginJson.check(raw, MAX_BYTES)
            JSONArray(raw).also { require(it.length() <= 100) }
        }
    } catch (_: FileNotFoundException) { JSONArray() }

    private companion object {
        const val MAX_BYTES = 32 * 1024
        val lock = Any()
    }
}
