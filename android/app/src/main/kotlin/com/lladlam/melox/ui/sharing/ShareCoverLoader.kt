package com.lladlam.melox.ui.sharing

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.lladlam.melox.core.network.MeloXHttpClient
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Bounded cover fetch for share posters.
 *
 * Artwork URLs are provider/peer supplied, so the download is hard-capped
 * (declared length and streamed bytes) and the decode is sampled to the
 * poster size: a hostile or broken URL cannot OOM the share sheet with a
 * multi-hundred-MB image. Returns null on any failure; the poster then
 * renders without a cover.
 */
internal object ShareCoverLoader {
    private const val MAX_COVER_BYTES = 8L * 1024 * 1024
    private const val TARGET_SIZE = 1024

    suspend fun load(context: Context, source: String?): Bitmap? =
        withContext(Dispatchers.IO) {
            val value = source?.takeIf(String::isNotBlank) ?: return@withContext null
            runCatching { decode(context.applicationContext, value) }.getOrNull()
        }

    private fun decode(context: Context, source: String): Bitmap? {
        val uri = Uri.parse(source)
        val bytes = when (uri.scheme?.lowercase()) {
            "http", "https" -> download(source)
            ContentResolver.SCHEME_CONTENT,
            ContentResolver.SCHEME_FILE,
            ContentResolver.SCHEME_ANDROID_RESOURCE -> context.contentResolver
                .openInputStream(uri)?.use { readBounded(it) }
            null -> File(source).takeIf { it.isFile && it.length() in 1..MAX_COVER_BYTES }
                ?.inputStream()?.use { readBounded(it) }
            else -> null
        } ?: return null
        return decodeSampled(bytes)
    }

    private fun download(source: String): ByteArray? {
        val request = Request.Builder()
            .url(source)
            .header("User-Agent", "MeloX-Android/0.1")
            .build()
        return MeloXHttpClient.shared.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val declared = response.header("Content-Length")?.toLongOrNull()
            if (declared != null && declared > MAX_COVER_BYTES) return null
            readBounded(response.body.byteStream())
        }
    }

    /** Reads at most [MAX_COVER_BYTES]; null when the stream exceeds it. */
    private fun readBounded(input: InputStream): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > MAX_COVER_BYTES) return null
            output.write(buffer, 0, read)
        }
        return output.toByteArray().takeIf { it.isNotEmpty() }
    }

    /** Bounds-first sampled decode to ~[TARGET_SIZE] px on the long edge. */
    private fun decodeSampled(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= TARGET_SIZE) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }
}
