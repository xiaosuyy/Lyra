package com.lladlam.melox.core.download

import android.util.Log
import com.lladlam.melox.core.network.readBoundedBytes
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 下载完成后把**封面与标题/歌手/专辑**写进音频文件本身。
 *
 * 之前下载只是把 HTTP 音频字节原样落盘：
 *  - 文件管理器 / 其他播放器看不到封面；
 *  - 系统媒体库（MediaStore）没有内嵌封面，App 自己的「歌曲」页也拿不到专辑图。
 *
 * 这里做最小可用的标签写入：
 *  - MP3：重建 ID3v2.3（TIT2/TPE1/TALB/APIC）；
 *  - 分片 MP4/M4A（B 站 DASH 音轨）：往 moov/udta/meta/ilst 里塞
 *    `©nam`/`©ART`/`©alb`（有封面时再加 `covr`），只调整 moov 内部
 *    盒子的长度字段，不碰 moof/mdat 的相对偏移。无封面时文本标签照样写。
 *
 * 全部失败都只记日志、不阻断下载（标签是增值项，不能把下载搞失败）。
 */
internal object DownloadArtworkTagger {
    private const val TAG = "MeloXDownloadTags"
    private const val MAX_ARTWORK_BYTES = 8 * 1024 * 1024
    private const val MAX_TAGGABLE_FILE_BYTES = 96L * 1024 * 1024

    private class Artwork(val bytes: ByteArray, val isPng: Boolean)

    fun embed(
        file: File,
        title: String,
        artist: String,
        album: String,
        artworkBytes: ByteArray?,
        artworkMime: String?,
    ) {
        if (file.length() <= 0L || file.length() > MAX_TAGGABLE_FILE_BYTES) return
        // Text tags embed even when the cover could not be fetched (or was
        // oversized): a missing cover must not blank title/artist/album.
        val artwork = artworkBytes
            ?.takeIf { it.isNotEmpty() && it.size <= MAX_ARTWORK_BYTES }
            ?.let { Artwork(it, artworkMime?.contains("png", true) == true) }
        if (artwork == null && title.isBlank() && artist.isBlank() && album.isBlank()) return
        runCatching {
            val bytes = file.readBytes()
            val tagged = when {
                isMp3(bytes) -> tagMp3(bytes, title, artist, album, artwork)
                isMp4(bytes) -> tagMp4(bytes, title, artist, album, artwork)
                else -> null
            } ?: return
            if (tagged.isEmpty()) return
            val temp = File(file.parentFile, file.name + ".tagged")
            temp.writeBytes(tagged)
            if (!temp.renameTo(file)) {
                temp.copyTo(file, overwrite = true)
                temp.delete()
            }
            Log.i(TAG, "embedded tags into ${file.name} (${tagged.size} bytes, artwork=${artwork != null})")
        }.onFailure { error ->
            Log.w(TAG, "embed tags failed for ${file.name}: ${error.javaClass.simpleName} ${error.message}")
        }
    }

    // ---------------------------------------------------------------- MP3/ID3

    private fun isMp3(bytes: ByteArray): Boolean {
        if (bytes.size >= 3 && bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte()) {
            return true
        }
        // 无 ID3 头的裸 MP3：找同步字 FF Ex
        if (bytes.size < 4) return false
        return (bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xE0) == 0xE0
    }

    private fun tagMp3(
        source: ByteArray,
        title: String,
        artist: String,
        album: String,
        artwork: Artwork?,
    ): ByteArray {
        val audioStart = id3Size(source)
        val frames = ArrayList<ByteArray>()
        if (title.isNotBlank()) frames += textFrame("TIT2", title)
        if (artist.isNotBlank()) frames += textFrame("TPE1", artist)
        if (album.isNotBlank()) frames += textFrame("TALB", album)
        if (artwork != null) frames += apicFrame(artwork)
        val body = ByteArrayOutputStreamCompat()
        frames.forEach(body::write)
        val payload = body.toByteArray()
        val header = ByteArray(10)
        header[0] = 'I'.code.toByte()
        header[1] = 'D'.code.toByte()
        header[2] = '3'.code.toByte()
        header[3] = 3 // v2.3
        header[4] = 0
        header[5] = 0
        writeSyncSafe(header, 6, payload.size)
        val out = ByteArray(header.size + payload.size + (source.size - audioStart))
        header.copyInto(out, 0)
        payload.copyInto(out, header.size)
        source.copyInto(out, header.size + payload.size, audioStart, source.size)
        return out
    }

    private fun id3Size(bytes: ByteArray): Int {
        if (bytes.size < 10) return 0
        if (!(bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte())) return 0
        val flags = bytes[5].toInt() and 0xFF
        val size = syncSafe(bytes, 6)
        val footer = if (flags and 0x10 != 0) 10 else 0
        return (10 + size + footer).coerceAtMost(bytes.size)
    }

    private fun textFrame(id: String, value: String): ByteArray {
        // v2.3 的 UTF-16（带 BOM）兼容性最好；Android 媒体库 / 常见播放器都认。
        val text = value.toByteArray(Charsets.UTF_16LE)
        val body = ByteArray(1 + 2 + text.size)
        body[0] = 1 // UTF-16 with BOM
        body[1] = 0xFF.toByte(); body[2] = 0xFE.toByte()
        text.copyInto(body, 1 + 2)
        return frame(id, body)
    }

    private fun apicFrame(artwork: Artwork): ByteArray {
        val mime = (if (artwork.isPng) "image/png" else "image/jpeg").toByteArray(Charsets.US_ASCII)
        val body = ByteArrayOutputStreamCompat()
        body.write(0) // ISO-8859-1 for mime/description
        body.write(mime)
        body.write(0)
        body.write(3) // front cover
        body.write(0) // empty description
        body.write(artwork.bytes)
        return frame("APIC", body.toByteArray())
    }

    private fun frame(id: String, body: ByteArray): ByteArray {
        val out = ByteArray(10 + body.size)
        id.toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        writeBigEndian(out, 4, body.size)
        // flags = 0
        body.copyInto(out, 10)
        return out
    }

    private fun writeSyncSafe(target: ByteArray, offset: Int, value: Int) {
        target[offset] = ((value shr 21) and 0x7F).toByte()
        target[offset + 1] = ((value shr 14) and 0x7F).toByte()
        target[offset + 2] = ((value shr 7) and 0x7F).toByte()
        target[offset + 3] = (value and 0x7F).toByte()
    }

    private fun syncSafe(bytes: ByteArray, offset: Int): Int {
        if (bytes.size < offset + 4) return 0
        return ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)
    }

    private fun writeBigEndian(target: ByteArray, offset: Int, value: Int) {
        target[offset] = ((value ushr 24) and 0xFF).toByte()
        target[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        target[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        target[offset + 3] = (value and 0xFF).toByte()
    }

    // ------------------------------------------------------------- MP4 / M4A

    private fun isMp4(bytes: ByteArray): Boolean =
        bytes.size >= 12 && bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()

    private fun tagMp4(
        source: ByteArray,
        title: String,
        artist: String,
        album: String,
        artwork: Artwork?,
    ): ByteArray? {
        val buffer = ByteBuffer.wrap(source).order(ByteOrder.BIG_ENDIAN)
        val moov = findBox(buffer, 0, source.size, "moov") ?: return null
        val udta = findBox(buffer, moov.dataStart, moov.end, "udta")
        val meta = udta?.let { findBox(buffer, it.dataStart, it.end, "meta", fullBox = true) }
        val ilst = meta?.let { findBox(buffer, it.dataStart, it.end, "ilst") }

        // ©nam/©ART/©alb text atoms plus covr when a cover is available;
        // without a cover the text atoms still embed.
        val covr = buildIlstItems(title, artist, album, artwork)
        if (covr.isEmpty()) return null
        val moovBytes = source.copyOfRange(moov.offset, moov.end)
        // 需要增大 size 字段的盒子（相对 moov 的偏移），0 = moov 自身。
        val grow = mutableListOf(0)
        val insertBytes: ByteArray
        val insertAt: Int
        when {
            ilst != null && meta != null && udta != null -> {
                grow += udta.offset - moov.offset
                grow += meta.offset - moov.offset
                grow += ilst.offset - moov.offset
                insertBytes = covr
                insertAt = ilst.end - moov.offset
            }
            meta != null && udta != null -> {
                // 有 meta 但没有 ilst：新建只含 covr 的 ilst，追加进 meta。
                grow += udta.offset - moov.offset
                grow += meta.offset - moov.offset
                insertBytes = box("ilst", covr)
                insertAt = meta.end - moov.offset
            }
            udta != null -> {
                // 有 udta 但没有 meta：补一个 meta(hdlr + ilst)。
                grow += udta.offset - moov.offset
                insertBytes = metaBox(hdlrBox(), box("ilst", covr))
                insertAt = udta.end - moov.offset
            }
            else -> {
                // 连 udta 都没有：把 udta/meta/ilst 整体追加到 moov 末尾。
                insertBytes = box("udta", metaBox(hdlrBox(), box("ilst", covr)))
                insertAt = moov.size
            }
        }
        val delta = insertBytes.size
        writeBigEndian(moovBytes, 0, moov.size + delta)
        grow.asSequence().filter { it != 0 }.forEach { rel ->
            writeBigEndian(moovBytes, rel, readBigEndian(moovBytes, rel) + delta)
        }
        val newMoov = ByteArray(moovBytes.size + delta)
        moovBytes.copyInto(newMoov, 0, 0, insertAt)
        insertBytes.copyInto(newMoov, insertAt)
        moovBytes.copyInto(newMoov, insertAt + delta, insertAt, moovBytes.size)

        val out = ByteArray(source.size + delta)
        source.copyInto(out, 0, 0, moov.offset)
        newMoov.copyInto(out, moov.offset)
        source.copyInto(out, moov.offset + newMoov.size, moov.end, source.size)
        return out
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArray(8 + payload.size)
        writeBigEndian(out, 0, out.size)
        type.toByteArray(Charsets.US_ASCII).copyInto(out, 4)
        payload.copyInto(out, 8)
        return out
    }

    private fun metaBox(hdlr: ByteArray, ilst: ByteArray): ByteArray {
        val payload = ByteArray(4 + hdlr.size + ilst.size) // 4 字节 version/flags
        hdlr.copyInto(payload, 4)
        ilst.copyInto(payload, 4 + hdlr.size)
        return box("meta", payload)
    }

    private fun hdlrBox(): ByteArray {
        val out = ByteArray(33)
        writeBigEndian(out, 0, 33)
        "hdlr".toByteArray(Charsets.US_ASCII).copyInto(out, 4)
        "mdir".toByteArray(Charsets.US_ASCII).copyInto(out, 16)
        return out
    }

    private fun readBigEndian(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun buildIlstItems(
        title: String,
        artist: String,
        album: String,
        artwork: Artwork?,
    ): ByteArray {
        val out = ByteArrayOutputStreamCompat()
        // iTunes atom names start with 0xA9 (©), not ASCII.
        if (title.isNotBlank()) out.write(textAtom(byteArrayOf(0xA9.toByte(), 'n'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte()), title))
        if (artist.isNotBlank()) out.write(textAtom(byteArrayOf(0xA9.toByte(), 'A'.code.toByte(), 'R'.code.toByte(), 'T'.code.toByte()), artist))
        if (album.isNotBlank()) out.write(textAtom(byteArrayOf(0xA9.toByte(), 'a'.code.toByte(), 'l'.code.toByte(), 'b'.code.toByte()), album))
        if (artwork != null) out.write(buildCovr(artwork))
        return out.toByteArray()
    }

    private fun textAtom(type: ByteArray, value: String): ByteArray {
        val text = value.toByteArray(Charsets.UTF_8)
        val data = ByteArray(16 + text.size)
        writeBigEndian(data, 0, data.size)
        "data".toByteArray(Charsets.US_ASCII).copyInto(data, 4)
        writeBigEndian(data, 8, 1) // type 1 = UTF-8; 12..15 locale = 0
        text.copyInto(data, 16)
        val atom = ByteArray(8 + data.size)
        writeBigEndian(atom, 0, atom.size)
        type.copyInto(atom, 4)
        data.copyInto(atom, 8)
        return atom
    }

    private fun buildCovr(artwork: Artwork): ByteArray {
        val dataPayload = artwork.bytes
        val dataSize = 8 + 8 + dataPayload.size
        val data = ByteArray(dataSize)
        writeBigEndian(data, 0, dataSize)
        data[4] = 'd'.code.toByte(); data[5] = 'a'.code.toByte(); data[6] = 't'.code.toByte(); data[7] = 'a'.code.toByte()
        writeBigEndian(data, 8, if (artwork.isPng) 0x0E else 0x0D)
        // 8..15: type + locale(0)
        dataPayload.copyInto(data, 16)
        val covr = ByteArray(8 + data.size)
        writeBigEndian(covr, 0, covr.size)
        covr[4] = 'c'.code.toByte(); covr[5] = 'o'.code.toByte(); covr[6] = 'v'.code.toByte(); covr[7] = 'r'.code.toByte()
        data.copyInto(covr, 8)
        return covr
    }

    private class Box(val offset: Int, val size: Int, val dataStart: Int, val end: Int)

    private fun findBox(buffer: ByteBuffer, start: Int, end: Int, type: String, fullBox: Boolean = false): Box? {
        var offset = start
        while (offset + 8 <= end) {
            val size = buffer.getInt(offset)
            if (size < 8) return null
            val nameBytes = ByteArray(4)
            // 绝对位置 get(int, byte[]) 是 Java 13+ 的 API，Android 上没有；
            // 这里用 position()+get(byte[]) 的旧写法兼容 API 24。
            buffer.position(offset + 4)
            buffer.get(nameBytes)
            val name = String(nameBytes, Charsets.US_ASCII)
            val boxEnd = offset + size
            if (boxEnd > end) return null
            if (name == type) {
                val dataStart = offset + 8 + if (fullBox) 4 else 0
                return Box(offset, size, dataStart, boxEnd)
            }
            offset = boxEnd
        }
        return null
    }

    /** 轻量可变字节流，避免为几 KB 的标签引入额外依赖。 */
    private class ByteArrayOutputStreamCompat {
        private var buffer = ByteArray(256)
        private var size = 0

        fun write(byte: Int) {
            ensure(1)
            buffer[size++] = byte.toByte()
        }

        fun write(bytes: ByteArray) {
            ensure(bytes.size)
            bytes.copyInto(buffer, size)
            size += bytes.size
        }

        fun toByteArray(): ByteArray = buffer.copyOf(size)

        private fun ensure(extra: Int) {
            if (size + extra <= buffer.size) return
            var next = buffer.size * 2
            while (next < size + extra) next *= 2
            buffer = buffer.copyOf(next)
        }
    }
}

/**
 * 拉取封面原图（下载完成后写入标签用）。QQ 音乐的图片需要 y.qq.com 的 Referer，
 * B 站图片需要 bilibili 的 Referer，这里按域名补上；失败返回 null，不影响下载。
 */
internal object DownloadArtworkLoader {
    private const val MAX_BYTES = 8 * 1024 * 1024

    fun load(url: String?): Pair<ByteArray, String?>? {
        if (url.isNullOrBlank()) return null
        val request = okhttp3.Request.Builder()
            .url(url)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36",
            )
            .header(
                "Referer",
                when {
                    url.contains("qq.com", ignoreCase = true) -> "https://y.qq.com/"
                    url.contains("hdslb.com", ignoreCase = true) -> "https://www.bilibili.com/"
                    else -> "https://music.163.com/"
                },
            )
            .build()
        return runCatching {
            com.lladlam.melox.core.network.MeloXHttpClient.shared.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body ?: return@use null
                if (body.contentLength() > MAX_BYTES) return@use null
                // Bounded read: a missing/lying Content-Length must not
                // allocate an unbounded cover body before the size check.
                val bytes = body.byteStream().use { it.readBoundedBytes(MAX_BYTES) }
                if (bytes.isEmpty()) null else bytes to response.header("Content-Type")
            }
        }.onFailure {
            Log.w("MeloXDownloadTags", "artwork fetch failed: ${it.javaClass.simpleName}")
        }.getOrNull()
    }
}
