package com.lladlam.melox.core.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class MeloXLogRedactorTest {

    @Test
    fun jsonCookieValueIsFullyRedacted() {
        val out = MeloXLogRedactor.redact(
            """{"Cookie": "MUSIC_U=abc123; __csrf=xyz", "User-Agent": "x"}""",
        )
        assertEquals("""{"Cookie": "<redacted>", "User-Agent": "x"}""", out)
    }

    @Test
    fun basicAndDigestAuthAreRedacted() {
        assertFalse(MeloXLogRedactor.redact("Authorization: Basic dXNlcjpwYXNz").contains("dXNlcjpwYXNz"))
        assertFalse(
            MeloXLogRedactor.redact("Digest username=\"u\", response=\"0123456789abcdef\"")
                .contains("0123456789abcdef"),
        )
    }

    @Test
    fun pathEmbeddedSignatureAndQueryAreRedacted() {
        val out = MeloXLogRedactor.redact(
            "GET https://cdn.example.com/a1b2c3d4e5f6a7b8c9d0e1f2/song.mp3?token=zzz 200",
        )
        assertEquals("GET https://cdn.example.com/<redacted>/song.mp3?<redacted> 200", out)
        assertFalse(
            MeloXLogRedactor.redact("https://cdn.example.com/sign/AbC123xYz9876543210/track.flac")
                .contains("AbC123xYz9876543210"),
        )
    }

    @Test
    fun meloxLinkWithTitleIsRedacted() {
        val out = MeloXLogRedactor.redact("melox://song/12345?quality=lossless&title=Night&artist=Someone")
        assertEquals("melox://<redacted>", out)
    }

    @Test
    fun bareQueryAuthParamsAreRedacted() {
        assertEquals(
            "token=<redacted>&sign=<redacted>&songId=42",
            MeloXLogRedactor.redact("token=abc123&sign=deadbeef&songId=42"),
        )
    }

    @Test
    fun lanPinAndBareKeyAreRedacted() {
        assertEquals("pin=<redacted> ok", MeloXLogRedactor.redact("pin=483920 ok"))
        assertEquals("PIN is <redacted>", MeloXLogRedactor.redact("PIN is 483920"))
        assertEquals("key=<redacted>&id=7", MeloXLogRedactor.redact("key=abc123&id=7"))
        assertEquals(
            "monkey=see keyboard=us",
            MeloXLogRedactor.redact("monkey=see keyboard=us"),
        )
    }

    @Test
    fun bareMcpTokenIsRedactedButProseSurvives() {
        assertFalse(MeloXLogRedactor.redact("MCP token a1b2c3d4e5f6").contains("a1b2c3d4e5f6"))
        assertEquals(
            "MCP token could not be persisted",
            MeloXLogRedactor.redact("MCP token could not be persisted"),
        )
    }

    @Test
    fun meloxLanAndContentUrisAreRedacted() {
        assertEquals(
            "melox-lan://<redacted>",
            MeloXLogRedactor.redact("melox-lan://peer/audio?token=zzz&songId=9"),
        )
        assertEquals(
            "content://media/<redacted>",
            MeloXLogRedactor.redact("content://media/external/audio/media/123?title=Night"),
        )
    }

    @Test
    fun nasHostAndReadablePathAreRedacted() {
        val out = MeloXLogRedactor.redact(
            "GET https://192.168.1.10:5006/music/JayChou/Nocturne.flac 200",
        )
        assertEquals("GET https://<redacted>/<redacted>.flac 200", out)
        assertFalse(
            MeloXLogRedactor.redact("https://nas.example.com/remote.php/dav/files/me/song.mp3")
                .contains("nas.example.com"),
        )
        assertEquals(
            "peer <redacted> down",
            MeloXLogRedactor.redact("peer 192.168.1.10:5005/music down"),
        )
    }

    @Test
    fun bareFilesystemPathsAreRedacted() {
        assertEquals(
            "open <redacted>.flac failed",
            MeloXLogRedactor.redact("open /storage/emulated/0/Music/Nocturne.flac failed"),
        )
        assertFalse(
            MeloXLogRedactor.redact("file:///data/user/0/app/files/Nocturne.flac")
                .contains("Nocturne"),
        )
    }

    @Test
    fun headerRedactionKeepsLogTail() {
        assertEquals(
            "Cookie: <redacted> status=200",
            MeloXLogRedactor.redact("Cookie: MUSIC_U=abc; __csrf=xyz status=200"),
        )
    }

    @Test
    fun ordinaryWordsContainingSensitiveSubstringsSurvive() {
        val line = "design=modern signal=strong assigned=true quality=lossless"
        assertEquals(line, MeloXLogRedactor.redact(line))
    }
}
