package com.lladlam.melox.ui.sharing

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.content.FileProvider
import com.lladlam.melox.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/** Writes the poster to cache, then hands a granted content URI to ACTION_SEND. */
internal object MusicShareExporter {
    private const val CacheDirName = "share_poster"
    private const val StaleAfterMs = 24L * 60 * 60 * 1000

    suspend fun share(context: Context, poster: Bitmap, data: MusicShareData) {
        val uri = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, CacheDirName).apply { mkdirs() }
            val cutoff = System.currentTimeMillis() - StaleAfterMs
            dir.listFiles()?.forEach { if (it.isFile && it.lastModified() < cutoff) it.delete() }
            val file = File(dir, "lyra-poster-${System.currentTimeMillis()}.png")
            FileOutputStream(file).use { stream ->
                check(poster.compress(Bitmap.CompressFormat.PNG, 100, stream)) { "海报图片编码失败" }
            }
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(
                Intent.EXTRA_TEXT,
                listOf(data.title, data.artist).filter(String::isNotBlank).joinToString(" - "),
            )
            clipData = ClipData.newUri(context.contentResolver, "lyra-poster", uri)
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
            Intent.createChooser(send, context.getString(R.string.player_share_song))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
