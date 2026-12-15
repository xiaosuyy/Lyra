package com.lladlam.melox.core.provider.local

import com.lladlam.melox.core.lyrics.LrcLyricsParser
import com.lladlam.melox.core.lyrics.LyricLine
import com.lladlam.melox.core.lyrics.LyricQuality
import com.lladlam.melox.core.lyrics.LyricSource
import com.lladlam.melox.core.lyrics.LyricsDocument
import java.io.InputStream
import java.nio.charset.Charset

/**
 * Embedded lyrics from the audio file itself: ID3v2 USLT (MP3) and Vorbis
 * comments `LYRICS`/`UNSYNCEDLYRICS` (FLAC, Ogg Vorbis/Opus). Only the head
 * of the file is read (tags live there); parsing is bounds-checked so a
 * malformed tag yields no lyrics instead of a crash or a huge allocation.
 */
internal object LocalEmbeddedLyrics {
    private const val MaxHeadBytes = 4 * 1024 * 1024
    private const val MaxLyricsChars = 200_000

    fun read(input: InputStream): LyricsDocument? {
        val head = readHead(input)
        if (head.isEmpty()) return null
        val text = parseId3(head) ?: parseFlac(head) ?: parseOggVorbisComment(head)
            ?: return null
        return document(text)
    }

    /** Parse from already-read head bytes (tests / scanner reuse). */
    fun parse(head: ByteArray): LyricsDocument? {
        val text = parseId3(head) ?: parseFlac(head) ?: parseOggVorbisComment(head)
            ?: return null
        return document(text)
    }

    private fun document(text: String): LyricsDocument? {
        val cleaned = text.trim().take(MaxLyricsChars)
        if (cleaned.isBlank()) return null
        val timed = LrcLyricsParser.parse(cleaned)
        if (timed.lines.isNotEmpty()) {
            return timed.copy(source = LyricSource.Local, quality = LyricQuality.LineSynchronized)
        }
        val lines = cleaned.lines().map(String::trim).filter(String::isNotBlank)
            .take(2_000)
            .map { LyricLine(timeMs = 0L, text = it) }
        if (lines.isEmpty()) return null
        return LyricsDocument(
            lines = lines,
            source = LyricSource.Local,
            quality = LyricQuality.Fallback,
            pseudoTimingAllowed = false,
            isUnsynchronized = true,
        )
    }

    private fun readHead(input: InputStream): ByteArray {
        val buffer = ByteArray(64 * 1024)
        val out = java.io.ByteArrayOutputStream()
        var limit = 1024 * 1024
        while (out.size() < limit) {
            val read = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (read <= 0) break
            out.write(buffer, 0, read)
            val bytes = out.toByteArray()
            // ID3 declares its tag size: read exactly that (capped), never
            // stream audio data looking for a tag that is not there.
            if (bytes.size >= 10 && bytes[0] == 'I'.code.toByte() &&
                bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte()
            ) {
                val tagSize = syncSafe(bytes, 6)
                limit = if (tagSize == null) {
                    bytes.size
                } else {
                    minOf(MaxHeadBytes, 10 + tagSize)
                }
                if (out.size() >= limit) break
            } else if (parse(bytes) != null) {
                break
            }
        }
        return out.toByteArray()
    }

    // --- ID3v2 -------------------------------------------------------------

    private fun parseId3(bytes: ByteArray): String? {
        if (bytes.size < 10 || bytes[0] != 'I'.code.toByte() ||
            bytes[1] != 'D'.code.toByte() || bytes[2] != '3'.code.toByte()
        ) return null
        val major = bytes[3].toInt() and 0xff
        if (major !in 2..4) return null
        val tagSize = syncSafe(bytes, 6) ?: return null
        val tagEnd = minOf(bytes.size, 10 + tagSize)
        var offset = 10
        // Extended header (v2.3/v2.4 flag 0x40) — skip it.
        if (bytes[5].toInt() and 0x40 != 0 && offset + 4 <= tagEnd) {
            val extSize = if (major == 4) syncSafe(bytes, offset) ?: 0
            else readInt32(bytes, offset)
            offset += if (major == 4) extSize else extSize + 4
        }
        while (offset + 10 <= tagEnd) {
            val frameId = String(bytes, offset, 4, Charsets.US_ASCII)
            if (frameId.any { it.code == 0 }) break
            val frameSize = when (major) {
                4 -> syncSafe(bytes, offset + 4) ?: break
                else -> readInt32(bytes, offset + 4)
            }
            if (frameSize <= 0 || offset + 10 + frameSize > tagEnd + 10) break
            val frameStart = offset + 10
            val frameEnd = minOf(tagEnd, frameStart + frameSize)
            if (frameId == "USLT" && frameEnd > frameStart + 4) {
                // encoding(1) + language(3) + descriptor(NUL-terminated) + text
                val encoding = bytes[frameStart].toInt() and 0xff
                val charset = id3Charset(encoding)
                val descriptorEnd = findTerminator(bytes, frameStart + 4, frameEnd, encoding)
                if (descriptorEnd != null && descriptorEnd < frameEnd) {
                    val text = String(bytes, descriptorEnd, frameEnd - descriptorEnd, charset)
                        .trim('\u0000', ' ', '\n', '\r', '\t')
                    if (text.isNotBlank()) return text
                }
            }
            offset = frameStart + frameSize
        }
        return null
    }

    private fun id3Charset(encoding: Int): Charset = when (encoding) {
        1 -> Charsets.UTF_16
        2 -> Charsets.UTF_16BE
        3 -> Charsets.UTF_8
        else -> Charsets.ISO_8859_1
    }

    private fun findTerminator(bytes: ByteArray, start: Int, end: Int, encoding: Int): Int? {
        if (encoding == 1 || encoding == 2) {
            var i = start
            while (i + 1 < end) {
                if (bytes[i] == 0.toByte() && bytes[i + 1] == 0.toByte()) return i + 2
                i += 2
            }
            return null
        }
        var i = start
        while (i < end) {
            if (bytes[i] == 0.toByte()) return i + 1
            i++
        }
        return null
    }

    private fun syncSafe(bytes: ByteArray, offset: Int): Int? {
        if (offset + 4 > bytes.size) return null
        var value = 0
        for (i in 0 until 4) {
            val byte = bytes[offset + i].toInt() and 0xff
            if (byte and 0x80 != 0) return null
            value = (value shl 7) or byte
        }
        return value
    }

    private fun readInt32(bytes: ByteArray, offset: Int): Int {
        if (offset + 4 > bytes.size) return -1
        return ((bytes[offset].toInt() and 0xff) shl 24) or
            ((bytes[offset + 1].toInt() and 0xff) shl 16) or
            ((bytes[offset + 2].toInt() and 0xff) shl 8) or
            (bytes[offset + 3].toInt() and 0xff)
    }

    // --- FLAC / Vorbis comment ----------------------------------------------

    private fun parseFlac(bytes: ByteArray): String? {
        if (bytes.size < 8 || String(bytes, 0, 4, Charsets.US_ASCII) != "fLaC") return null
        var offset = 4
        while (offset + 4 <= bytes.size) {
            val header = bytes[offset].toInt() and 0xff
            val last = header and 0x80 != 0
            val type = header and 0x7f
            val length = ((bytes[offset + 1].toInt() and 0xff) shl 16) or
                ((bytes[offset + 2].toInt() and 0xff) shl 8) or
                (bytes[offset + 3].toInt() and 0xff)
            val blockStart = offset + 4
            val blockEnd = minOf(bytes.size, blockStart + length)
            if (type == 4) { // VORBIS_COMMENT
                return parseVorbisComment(bytes, blockStart, blockEnd)
            }
            if (last || length < 0) break
            offset = blockStart + length
        }
        return null
    }

    private fun parseOggVorbisComment(bytes: ByteArray): String? {
        // Comment header packet: \x03vorbis (Vorbis) or OpusTags (Opus),
        // possibly after an ID3 tag or inside the first Ogg pages. Search a
        // bounded head region for either marker, then parse what follows.
        val markers = listOf(
            byteArrayOf(3) + "vorbis".toByteArray(Charsets.US_ASCII),
            "OpusTags".toByteArray(Charsets.US_ASCII),
        )
        for (marker in markers) {
            val index = indexOf(bytes, marker, minOf(bytes.size, 1024 * 1024))
            if (index >= 0) {
                parseVorbisComment(bytes, index + marker.size, bytes.size)?.let { return it }
            }
        }
        return null
    }

    private fun parseVorbisComment(bytes: ByteArray, start: Int, end: Int): String? {
        var offset = start
        fun readLeInt(): Int? {
            if (offset + 4 > end) return null
            val value = (bytes[offset].toInt() and 0xff) or
                ((bytes[offset + 1].toInt() and 0xff) shl 8) or
                ((bytes[offset + 2].toInt() and 0xff) shl 16) or
                ((bytes[offset + 3].toInt() and 0xff) shl 24)
            offset += 4
            return value
        }
        val vendorLength = readLeInt() ?: return null
        if (vendorLength < 0 || offset + vendorLength > end) return null
        offset += vendorLength
        val count = readLeInt() ?: return null
        if (count !in 0..10_000) return null
        repeat(count) {
            val length = readLeInt() ?: return null
            if (length < 0 || offset + length > end) return null
            val entry = String(bytes, offset, length, Charsets.UTF_8)
            offset += length
            val separator = entry.indexOf('=')
            if (separator > 0) {
                val key = entry.substring(0, separator).uppercase()
                if (key == "LYRICS" || key == "UNSYNCEDLYRICS" || key == "UNSYNCED LYRICS") {
                    val value = entry.substring(separator + 1).trim()
                    if (value.isNotBlank()) return value
                }
            }
        }
        return null
    }

    private fun indexOf(bytes: ByteArray, marker: ByteArray, limit: Int): Int {
        if (marker.isEmpty() || limit < marker.size) return -1
        outer@ for (i in 0..limit - marker.size) {
            for (j in marker.indices) {
                if (bytes[i + j] != marker[j]) continue@outer
            }
            return i
        }
        return -1
    }
}
