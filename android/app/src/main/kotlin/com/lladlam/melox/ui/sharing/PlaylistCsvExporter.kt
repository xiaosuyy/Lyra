package com.lladlam.melox.ui.sharing

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.lladlam.melox.core.model.SearchSong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * TuneMyMusic-compatible playlist export.
 *
 * TuneMyMusic's "upload file" source accepts TXT/CSV/M3U/... and matches every
 * row by title, artist, album and ISRC. Its own CSV export uses the header
 * `Track name, Artist name, Album, Playlist name, Type, ISRC, <platform> - id`,
 * so we reuse those exact column names (the platform-specific extras are
 * optional) and keep the file UTF-8 without BOM so the web importer sees
 * Chinese titles verbatim.
 */
internal object PlaylistCsvExporter {
    private const val CacheDirName = "share_playlist"
    private const val StaleAfterMs = 24L * 60 * 60 * 1000
    private val IllegalFileChars = Regex("""[\\/:*?"<>|\p{Cntrl}]""")

    suspend fun share(context: Context, playlistName: String, tracks: List<SearchSong>) {
        check(tracks.isNotEmpty()) { "歌单没有可导出的歌曲" }
        val fileName = playlistName.trim().replace(IllegalFileChars, "").ifBlank { "playlist" } + ".csv"
        val uri = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, CacheDirName).apply { mkdirs() }
            val cutoff = System.currentTimeMillis() - StaleAfterMs
            dir.listFiles()?.forEach { if (it.isFile && it.lastModified() < cutoff) it.delete() }
            File(dir, fileName).writeText(buildCsv(playlistName, tracks), Charsets.UTF_8)
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(dir, fileName))
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            // "text/csv" resolves to almost no share targets on stock builds;
            // the payload is still the .csv stream, so advertise text/plain to
            // reach chat apps, mail and Bluetooth file transfer.
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, fileName)
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            putExtra(Intent.EXTRA_TEXT, playlistName)
            clipData = ClipData.newUri(context.contentResolver, "lyra-playlist", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.packageManager.queryIntentActivities(send, 0).forEach { target ->
            context.grantUriPermission(
                target.activityInfo.packageName,
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        context.startActivity(
            Intent.createChooser(send, "分享歌单")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private fun buildCsv(playlistName: String, tracks: List<SearchSong>): String = buildString {
        append("Track name,Artist name,Album,Playlist name\r\n")
        tracks.forEach { song ->
            append(csvField(song.name)).append(',')
            append(csvField(song.artists)).append(',')
            append(csvField(song.album)).append(',')
            append(csvField(playlistName)).append("\r\n")
        }
    }

    private fun csvField(value: String): String {
        val normalized = value.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ').trim()
        return "\"" + normalized.replace("\"", "\"\"") + "\""
    }
}
