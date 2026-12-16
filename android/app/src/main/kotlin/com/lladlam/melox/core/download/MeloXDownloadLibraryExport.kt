package com.lladlam.melox.core.download

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.lladlam.melox.core.provider.local.LocalMusicRepository
import com.lladlam.melox.core.provider.local.LocalTrackRecord
import java.io.File
import java.security.MessageDigest

/**
 * 下载完成后把音频同步进「系统音乐库 + 本地曲库」。
 *
 * 目标与 Lyra 一致：下好的歌不需要再做任何操作，就会出现在
 * 「音乐库 → 歌曲（本地）」里。
 *
 * - Android 10+：写进 MediaStore 的 `Music/Lyra`，由系统索引，本地扫描自然能看到。
 * - Android 9 及以下：写到应用外部目录 `Music/Lyra`（不需要存储权限），同时登记到
 *   本地曲库；并让 MediaScanner 尝试建立系统索引，成功时后续扫描也不会丢。
 * - 重复下载复用同名条目，fileKey 稳定，本地曲库不会出现重复记录。
 */
internal object MeloXDownloadLibraryExport {

    private const val PublicRelativeDirectory = "Music/Lyra"

    private val revisionState = androidx.compose.runtime.mutableIntStateOf(0)

    /** 本地曲库版本号：登记完成后 +1，音乐库据此自动刷新「歌曲」列表。 */
    val revision: Int get() = revisionState.intValue

    data class TrackMeta(
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long?,
        val artworkUrl: String? = null,
    )

    /**
     * @return true 表示已登记进本地曲库（Android 10+ 同时写入系统音乐库）。
     * 失败只影响这次同步，不影响已完成的下载。
     */
    fun export(context: Context, source: File, format: String?, meta: TrackMeta): Boolean {
        if (!source.isFile || source.length() <= 0L) return false
        val app = context.applicationContext
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                exportToMediaStore(app, source, format, meta)
            } else {
                exportToAppMusicDirectory(app, source, format, meta)
            }
        }.getOrDefault(false)
    }

    /** 本地曲库里由下载同步进来的记录是否仍然可用（扫描时用来保留它们）。 */
    fun keepsLocalRecord(context: Context, contentUri: String): Boolean {
        val uri = runCatching { Uri.parse(contentUri) }.getOrNull() ?: return false
        if (uri.authority?.endsWith(".fileprovider") != true) return false
        val file = managedFile(context.applicationContext, uri) ?: return false
        return file.isFile && file.length() > 0L
    }

    // ── Android 10+ ────────────────────────────────────────────────────────

    private fun exportToMediaStore(
        context: Context,
        source: File,
        format: String?,
        meta: TrackMeta,
    ): Boolean {
        val extension = resolverExtension(source, format)
        val mimeType = mimeTypeFor(extension)
        val title = meta.title.trim().ifBlank { source.nameWithoutExtension }
        val artist = meta.artist.trim().ifBlank { "未知歌手" }
        val displayName = buildDisplayName(artist, title, extension)

        val resolver = context.contentResolver
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.TITLE, title)
            put(MediaStore.Audio.Media.ARTIST, artist)
            put(MediaStore.Audio.Media.ALBUM, meta.album.trim())
            put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
            put(MediaStore.Audio.Media.IS_MUSIC, 1)
            meta.durationMs?.takeIf { it > 0L }?.let { put(MediaStore.Audio.Media.DURATION, it) }
            put(MediaStore.Audio.Media.RELATIVE_PATH, PublicRelativeDirectory)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }

        val existing = findExisting(context, displayName)
        val uri = if (existing != null) {
            resolver.update(existing, values, null, null)
            existing
        } else {
            resolver.insert(collection, values) ?: return false
        }

        try {
            val output = resolver.openOutputStream(uri, "wt")
            if (output == null) {
                // Do not leave a fresh IS_PENDING=1 row behind, and do not
                // delete a pre-existing good copy on a failed rewrite.
                if (existing == null) {
                    resolver.delete(uri, null, null)
                } else {
                    resolver.update(
                        uri,
                        ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) },
                        null, null,
                    )
                }
                return false
            }
            output.use { stream ->
                source.inputStream().buffered().use { input -> input.copyTo(stream) }
            }
        } catch (error: Throwable) {
            if (existing == null) {
                resolver.delete(uri, null, null)
            } else {
                // Rewrite failed midway: un-pend so the row is not stuck
                // invisible; the private download remains the good copy.
                runCatching {
                    resolver.update(
                        uri,
                        ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) },
                        null, null,
                    )
                }
            }
            throw error
        }

        resolver.update(
            uri,
            ContentValues().apply {
                put(MediaStore.Audio.Media.IS_PENDING, 0)
                put(MediaStore.Audio.Media.SIZE, source.length())
            },
            null,
            null,
        )
        registerLocalTrack(context, uri, displayName, title, artist, meta, mimeType, source.length())
        return true
    }

    /** 复用上一次导出的条目，避免「删掉再插」让本地曲库记录指向失效的 URI。 */
    private fun findExisting(context: Context, displayName: String): Uri? = runCatching {
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Audio.Media._ID),
            "${MediaStore.Audio.Media.DISPLAY_NAME} = ? AND ${MediaStore.Audio.Media.RELATIVE_PATH} = ?",
            arrayOf(displayName, "$PublicRelativeDirectory/"),
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0))
            } else {
                null
            }
        }
    }.getOrNull()

    // ── Android 9 及以下 ───────────────────────────────────────────────────

    private fun exportToAppMusicDirectory(
        context: Context,
        source: File,
        format: String?,
        meta: TrackMeta,
    ): Boolean {
        val extension = resolverExtension(source, format)
        val mimeType = mimeTypeFor(extension)
        val title = meta.title.trim().ifBlank { source.nameWithoutExtension }
        val artist = meta.artist.trim().ifBlank { "未知歌手" }
        val displayName = buildDisplayName(artist, title, extension)

        val base = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir
        val directory = File(base, "Lyra")
        if (!directory.isDirectory && !directory.mkdirs()) return false
        val target = File(directory, displayName)
        source.inputStream().buffered().use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }

        val fileUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            target,
        )
        registerLocalTrack(
            context = context,
            uri = fileUri,
            displayName = displayName,
            title = title,
            artist = artist,
            meta = meta,
            mimeType = mimeType,
            sizeBytes = target.length(),
        )
        // 让系统音乐库也收录一份；失败不影响本地曲库里的记录。
        runCatching {
            MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mimeType), null)
        }
        return true
    }

    // ── 共用 ──────────────────────────────────────────────────────────────

    private fun registerLocalTrack(
        context: Context,
        uri: Uri,
        displayName: String,
        title: String,
        artist: String,
        meta: TrackMeta,
        mimeType: String,
        sizeBytes: Long,
    ) {
        val repository = LocalMusicRepository(context)
        val key = stableKey(uri.toString())
        val existing = repository.tracks()
        val previous = existing.firstOrNull { it.fileKey == key }
        val record = LocalTrackRecord(
            fileKey = key,
            contentUri = uri.toString(),
            displayName = displayName,
            title = title,
            artist = artist,
            album = meta.album.trim(),
            durationMs = meta.durationMs?.takeIf { it > 0L } ?: 0L,
            mimeType = mimeType,
            sizeBytes = sizeBytes,
            lastModifiedMs = System.currentTimeMillis(),
            sourceRootUri = previous?.sourceRootUri,
            artworkUri = previous?.artworkUri ?: meta.artworkUrl?.takeIf(String::isNotBlank),
            isFavorite = previous?.isFavorite ?: false,
            recognizedNeteaseId = previous?.recognizedNeteaseId,
            recognizedTitle = previous?.recognizedTitle,
            recognizedArtist = previous?.recognizedArtist,
            recognizedAlbum = previous?.recognizedAlbum,
            recognizedArtworkUrl = previous?.recognizedArtworkUrl,
            cachedLyrics = previous?.cachedLyrics,
        )
        // mergeTracks re-reads under the repository lock; replaceTracks
        // with the stale `existing` snapshot above would drop tracks a
        // concurrent scan/import added between the two calls.
        repository.mergeTracks(listOf(record))
        revisionState.intValue++
    }

    /** FileProvider URI → 真实文件，只认识本对象写入的两个目录。 */
    private fun managedFile(context: Context, uri: Uri): File? {
        val segments = uri.pathSegments
        if (segments.size < 2) return null
        val directory = when (segments.first()) {
            "melox_downloads" -> File(context.filesDir, "melox_downloads")
            "melox_provider_downloads" -> File(context.filesDir, "melox_provider_downloads")
            "lyra_music" -> File(
                context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir,
                "Lyra",
            )
            else -> return null
        }
        return File(directory, segments.drop(1).joinToString("/"))
    }

    private fun resolverExtension(source: File, format: String?): String {
        val declared = source.extension.lowercase().ifBlank { format.orEmpty().lowercase() }
        if (declared.isNotBlank() && declared != "audio") return declared
        // 下载缓存用 `.audio` 占位（解析结果没给出格式），按文件头还原真实扩展名，
        // 否则系统音乐库和第三方播放器都认不出这个文件。
        return sniffExtension(source) ?: declared.ifBlank { "mp3" }
    }

    private fun sniffExtension(source: File): String? = runCatching {
        val header = ByteArray(12)
        val read = source.inputStream().use { it.read(header) }
        if (read < 8) return@runCatching null
        fun ascii(from: Int, to: Int) = String(header, from, to - from, Charsets.ISO_8859_1)
        when {
            ascii(0, 3) == "ID3" -> "mp3"
            header[0] == 0xFF.toByte() && (header[1].toInt() and 0xE0) == 0xE0 -> "mp3"
            ascii(4, 8) == "ftyp" -> "m4a"
            ascii(0, 4) == "fLaC" -> "flac"
            ascii(0, 4) == "OggS" -> "ogg"
            ascii(0, 4) == "RIFF" -> "wav"
            else -> null
        }
    }.getOrNull()

    private fun buildDisplayName(artist: String, title: String, extension: String): String {
        val base = "$artist - $title"
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(80)
            .ifBlank { title.take(60) }
        return "$base.$extension"
    }

    private fun mimeTypeFor(extension: String): String = when (extension) {
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        "m4a", "mp4", "aac" -> "audio/mp4"
        "ogg", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        else -> "audio/*"
    }

    private fun stableKey(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}