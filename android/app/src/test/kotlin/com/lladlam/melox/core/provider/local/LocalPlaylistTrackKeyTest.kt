package com.lladlam.melox.core.provider.local

import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.SourceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Local playlist track keys are "source:value" so the same numeric id from
 * two services can never collide (the duplicate-key crash class of bug).
 * Plugin source ids themselves contain a colon and must round-trip.
 */
class LocalPlaylistTrackKeyTest {

    @Test
    fun builtInKeyRoundTrips() {
        val id = MusicResourceId(MusicSource.Netease, "12345")
        val key = localPlaylistTrackKey(id)
        assertEquals("netease:12345", key)
        assertEquals(id, parseLocalPlaylistTrackKey(key))
    }

    @Test
    fun sameNumericIdDifferentSourcesDoNotCollide() {
        val netease = MusicResourceId(MusicSource.Netease, "123")
        val qq = MusicResourceId(MusicSource.QQMusic, "123")
        assertFalse(localPlaylistTrackKey(netease) == localPlaylistTrackKey(qq))
        assertFalse(localPlaylistKeyMatches(localPlaylistTrackKey(qq), netease))
        assertTrue(localPlaylistKeyMatches(localPlaylistTrackKey(netease), netease))
    }

    @Test
    fun pluginSourceKeyRoundTrips() {
        val sourceId = SourceId.parse("plugin:com.example.source")!!
        val id = MusicResourceId(sourceId, "track:42")
        val key = localPlaylistTrackKey(id)
        assertEquals("plugin:com.example.source:track:42", key)
        assertEquals(id, parseLocalPlaylistTrackKey(key))
    }

    @Test
    fun valueMayContainColons() {
        val parsed = parseLocalPlaylistTrackKey("bilibili:BV1xx:page2")
        assertEquals("BV1xx:page2", parsed?.value)
        assertEquals("bilibili", parsed?.sourceId?.value)
    }

    @Test
    fun bareLegacyKeyDoesNotParse() {
        assertNull(parseLocalPlaylistTrackKey("12345"))
        assertNull(parseLocalPlaylistTrackKey(""))
        assertNull(parseLocalPlaylistTrackKey("netease:"))
        assertNull(parseLocalPlaylistTrackKey(":12345"))
    }

    @Test
    fun bareKeyOnlyMatchesLocalFiles() {
        val local = MusicResourceId(MusicSource.Local, "filekey-1")
        val netease = MusicResourceId(MusicSource.Netease, "123")
        assertTrue(localPlaylistKeyMatches("filekey-1", local))
        // A bare online id must never match by value alone: QQ's 123 would
        // otherwise shadow Netease's 123.
        assertFalse(localPlaylistKeyMatches("123", netease))
    }
}
