package com.lladlam.melox.core.provider.local

import com.lladlam.melox.core.music.model.AudioQualityTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalFormatsLyricsCueTest {
    @Test
    fun unsupportedFormatsAreExcludedAndLoseDedupe() {
        assertTrue(LocalAudioFormats.isUnsupported("song.ape", "audio/x-ape"))
        assertTrue(LocalAudioFormats.isUnsupported("song.wma", null))
        assertTrue(LocalAudioFormats.isUnsupported("song.dsf", null))
        assertFalse(LocalAudioFormats.isSupported("song.ape", "audio/ape"))
        assertTrue(LocalAudioFormats.isSupported("song.flac", "audio/flac"))
        val ape = record("song.ape", sizeBytes = 50_000_000)
        val mp3 = record("song.mp3", sizeBytes = 5_000_000)
        assertTrue(LocalAudioFormats.dedupeScore(mp3) > LocalAudioFormats.dedupeScore(ape))
    }

    @Test
    fun actualQualityComesFromMetadataNotRequest() {
        assertEquals(
            AudioQualityTier.Lossless,
            LocalAudioFormats.actualQuality("flac", 900_000, 44_100),
        )
        assertEquals(
            AudioQualityTier.HiResolution,
            LocalAudioFormats.actualQuality("flac", 2_000_000, 96_000),
        )
        assertEquals(
            AudioQualityTier.Standard,
            LocalAudioFormats.actualQuality("mp3", 128_000, 44_100),
        )
        assertNull(LocalAudioFormats.actualQuality("mp3", null, null))
    }

    @Test
    fun parsesId3UsltLyrics() {
        val text = "[00:01.00]hello\n[00:02.00]world"
        val frameBody = byteArrayOf(3) + "eng".toByteArray() + byteArrayOf(0) +
            text.toByteArray(Charsets.UTF_8)
        val frame = "USLT".toByteArray() + int32(frameBody.size) + byteArrayOf(0, 0) + frameBody
        val tag = "ID3".toByteArray() + byteArrayOf(3, 0, 0) + syncSafe(frame.size) + frame
        val document = LocalEmbeddedLyrics.parse(tag)
        assertEquals(listOf("hello", "world"), document?.lines?.map { it.text })
    }

    @Test
    fun parsesFlacVorbisLyrics() {
        fun leInt(value: Int) = byteArrayOf(
            (value and 0xff).toByte(),
            ((value shr 8) and 0xff).toByte(),
            ((value shr 16) and 0xff).toByte(),
            ((value shr 24) and 0xff).toByte(),
        )
        val entry = "LYRICS=[00:01.00]flac line".toByteArray(Charsets.UTF_8)
        val comment = leInt(0) + leInt(1) + leInt(entry.size) + entry
        val block = byteArrayOf(0x84.toByte()) + byteArrayOf(
            ((comment.size shr 16) and 0xff).toByte(),
            ((comment.size shr 8) and 0xff).toByte(),
            (comment.size and 0xff).toByte(),
        ) + comment
        val document = LocalEmbeddedLyrics.parse("fLaC".toByteArray() + block)
        assertEquals("flac line", document?.lines?.single()?.text)
    }

    @Test
    fun parsesCueSheet() {
        val sheet = LocalCueSheet.parse(
            """
            PERFORMER "Album Artist"
            TITLE "Album"
            FILE "album.flac" WAVE
              TRACK 01 AUDIO
                TITLE "One"
                INDEX 01 00:00:00
              TRACK 02 AUDIO
                TITLE "Two"
                PERFORMER "Guest"
                INDEX 01 03:30:37
            """.trimIndent(),
        )
        assertEquals("album.flac", sheet?.fileName)
        assertEquals(2, sheet?.tracks?.size)
        assertEquals("Two", sheet?.tracks?.get(1)?.title)
        assertEquals(210_493L, sheet?.tracks?.get(1)?.startMs)
    }

    private fun record(name: String, sizeBytes: Long) = LocalTrackRecord(
        fileKey = name,
        contentUri = "content://$name",
        displayName = name,
        title = "song",
        artist = "artist",
        album = "album",
        durationMs = 200_000L,
        mimeType = null,
        sizeBytes = sizeBytes,
        lastModifiedMs = 0L,
    )

    private fun int32(value: Int) = byteArrayOf(
        ((value shr 24) and 0xff).toByte(),
        ((value shr 16) and 0xff).toByte(),
        ((value shr 8) and 0xff).toByte(),
        (value and 0xff).toByte(),
    )

    private fun syncSafe(value: Int) = byteArrayOf(
        ((value shr 21) and 0x7f).toByte(),
        ((value shr 14) and 0x7f).toByte(),
        ((value shr 7) and 0x7f).toByte(),
        (value and 0x7f).toByte(),
    )
}
