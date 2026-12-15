package com.lladlam.melox.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaMetadata
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Notification-sized artwork for the lyrics notification.
 *
 * The pipeline accepts either embedded [MediaMetadata.artworkData] or —
 * the common case, since queue items only carry an artwork URI — fetches
 * [MediaMetadata.artworkUri] itself. Fetches and decodes run on a
 * single background thread with hard bounds: at most [MAX_ARTWORK_BYTES]
 * downloaded, source dimensions capped, decode sampled down to
 * [MAX_DIMENSION_PX]. Only the current song's bitmap is retained;
 * stale decodes (song changed meanwhile) are dropped by generation.
 * Callbacks are delivered on the main thread.
 */
internal class LyricsNotificationArtwork {
    private val lock = Any()
    private var sourceKey: String? = null
    private var bitmap: Bitmap? = null
    private var generation = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "melox-notification-artwork").apply { isDaemon = true }
    }

    fun current(): Bitmap? = synchronized(lock) { bitmap }

    fun isCurrent(bytes: ByteArray): Boolean =
        synchronized(lock) { sourceKey == bytesKey(bytes) && bitmap != null }

    fun isCurrent(uri: Uri?): Boolean =
        uri != null && synchronized(lock) { sourceKey == uriKey(uri) && bitmap != null }

    /** Preferred entry point: embedded bytes if present, else the artwork URI. */
    fun enqueueArtwork(
        context: Context,
        metadata: MediaMetadata?,
        onDecoded: (Bitmap) -> Unit,
    ) {
        metadata ?: return
        val bytes = metadata.artworkData
        if (bytes != null && bytes.isNotEmpty()) {
            enqueue(bytes, onDecoded)
            return
        }
        metadata.artworkUri?.let { enqueueUri(context, it, onDecoded) }
    }

    /** Decode once per distinct byte array; oversized input is rejected. */
    fun enqueue(bytes: ByteArray, onDecoded: (Bitmap) -> Unit) {
        if (bytes.isEmpty() || bytes.size > MAX_ARTWORK_BYTES) return
        val key = bytesKey(bytes)
        val gen = synchronized(lock) {
            if (sourceKey == key) return
            sourceKey = key
            ++generation
        }
        executor.execute {
            val decoded = runCatching { decode(bytes) }.getOrNull()
            deliver(gen, decoded, onDecoded)
        }
    }

    /**
     * Fetches and decodes artwork from [uri] (http/https/content/file).
     * Bounded by [MAX_ARTWORK_BYTES] and short timeouts; failures leave
     * the previous bitmap cleared rather than showing a stale cover.
     */
    fun enqueueUri(context: Context, uri: Uri, onDecoded: (Bitmap) -> Unit) {
        val key = uriKey(uri)
        val gen = synchronized(lock) {
            if (sourceKey == key) return
            sourceKey = key
            bitmap = null
            ++generation
        }
        val appContext = context.applicationContext
        executor.execute {
            val decoded = runCatching {
                val bytes = fetchBounded(appContext, uri) ?: return@runCatching null
                decode(bytes)
            }.getOrNull()
            deliver(gen, decoded, onDecoded)
        }
    }

    private fun deliver(gen: Long, decoded: Bitmap?, onDecoded: (Bitmap) -> Unit) {
        synchronized(lock) {
            if (gen != generation) return
            if (decoded == null) {
                // Allow a later retry for the same source.
                sourceKey = null
                return
            }
            bitmap = decoded
        }
        val ready: Bitmap = decoded ?: return
        mainHandler.post {
            if (synchronized(lock) { gen == generation }) onDecoded(ready)
        }
    }

    private fun fetchBounded(context: Context, uri: Uri): ByteArray? =
        when (uri.scheme?.lowercase()) {
            "http", "https" -> fetchHttp(uri.toString())
            "content", "file", "android.resource" ->
                context.contentResolver.openInputStream(uri)?.use(::readBounded)
            else -> null
        }

    private fun fetchHttp(url: String): ByteArray? {
        var current = url
        repeat(MAX_REDIRECTS + 1) {
            val connection = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "MeloX")
            }
            try {
                when (connection.responseCode) {
                    in 200..299 -> return connection.inputStream.use(::readBounded)
                    in 300..399 -> {
                        val location = connection.getHeaderField("Location") ?: return null
                        current = URL(URL(current), location).toString()
                        if (!current.startsWith("http://", true) &&
                            !current.startsWith("https://", true)
                        ) return null
                    }
                    else -> return null
                }
            } finally {
                connection.disconnect()
            }
        }
        return null
    }

    private fun readBounded(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (out.size() + read > MAX_ARTWORK_BYTES) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        if (bounds.outWidth > MAX_SOURCE_DIMENSION_PX ||
            bounds.outHeight > MAX_SOURCE_DIMENSION_PX
        ) return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = notificationArtworkSampleSize(bounds.outWidth, bounds.outHeight)
        })
    }

    fun clear() {
        synchronized(lock) {
            generation += 1
            sourceKey = null
            bitmap = null
        }
    }

    /** Releases the decode thread; the instance must not be reused afterwards. */
    fun shutdown() {
        clear()
        executor.shutdownNow()
    }

    private fun bytesKey(bytes: ByteArray): String =
        "bytes:${bytes.size}:${bytes.contentHashCode()}"

    private fun uriKey(uri: Uri): String = "uri:$uri"

    companion object {
        const val MAX_ARTWORK_BYTES = 4 * 1024 * 1024
        const val MAX_DIMENSION_PX = 256
        const val MAX_SOURCE_DIMENSION_PX = 8192
        private const val MAX_REDIRECTS = 3
        private const val TIMEOUT_MS = 5_000
    }
}

/** Power-of-two sampling prevents full-resolution artwork being decoded for a small icon. */
internal fun notificationArtworkSampleSize(width: Int, height: Int): Int {
    var sample = 1
    while (width / sample > LyricsNotificationArtwork.MAX_DIMENSION_PX ||
        height / sample > LyricsNotificationArtwork.MAX_DIMENSION_PX
    ) {
        if (sample >= 1 shl 28) break
        sample *= 2
    }
    return sample
}
