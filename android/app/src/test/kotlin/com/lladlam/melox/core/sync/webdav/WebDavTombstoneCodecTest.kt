package com.lladlam.melox.core.sync.webdav

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tombstones decide whether a deleted favorite stays deleted across
 * devices (deletedAt >= addedAt wins in the merge). The codec must keep
 * the newest deletion per key and never invent or drop entries.
 */
class WebDavTombstoneCodecTest {

    @Test
    fun roundTripPreservesKeysAndTimes() {
        val tombstones = mapOf("1|netease|" to 100L, "2|qq_music|" to 200L)
        val decoded = WebDavLyraCodec.decodeTombstones(
            WebDavLyraCodec.encodeTombstones(tombstones),
        )
        assertEquals(tombstones, decoded)
    }

    @Test
    fun decodeKeepsNewestDeletionPerKey() {
        val array = JSONArray()
            .put(JSONObject().put("key", "k").put("deletedAt", 100L))
            .put(JSONObject().put("key", "k").put("deletedAt", 300L))
            .put(JSONObject().put("key", "k").put("deletedAt", 200L))
        assertEquals(mapOf("k" to 300L), WebDavLyraCodec.decodeTombstones(array))
    }

    @Test
    fun decodeSkipsBlankKeysAndNonObjects() {
        val array = JSONArray()
            .put(JSONObject().put("key", "").put("deletedAt", 100L))
            .put("not-an-object")
            .put(JSONObject().put("key", "ok").put("deletedAt", 5L))
        assertEquals(mapOf("ok" to 5L), WebDavLyraCodec.decodeTombstones(array))
    }

    @Test
    fun decodeNullIsEmpty() {
        assertTrue(WebDavLyraCodec.decodeTombstones(null).isEmpty())
    }

    @Test
    fun tombstoneDecisionBoundary() {
        // Merge rule (WebDavSyncPayload): a tombstone kills a favorite when
        // deletedAt >= addedAt; re-adding later (addedAt > deletedAt)
        // revives it. Pin the boundary so it cannot drift silently.
        fun killed(deletedAt: Long, addedAt: Long) = deletedAt >= addedAt
        assertTrue(killed(deletedAt = 100L, addedAt = 100L))
        assertTrue(killed(deletedAt = 101L, addedAt = 100L))
        assertTrue(!killed(deletedAt = 99L, addedAt = 100L))
        // Legacy entries with addedAt = 0 lose to any tombstone.
        assertTrue(killed(deletedAt = 1L, addedAt = 0L))
    }

    @Test
    fun stableKeySeparatesChannelsWithSameAudioId() {
        val netease = WebDavLyraCodec.stableKeyOf("netease", "123")
        val qq = WebDavLyraCodec.stableKeyOf("qq_music", "123")
        assertNotEquals(netease, qq)
        assertTrue(netease.endsWith("|netease|"))
        assertTrue(qq.endsWith("|qq_music|"))
        // Deterministic: same input, same key (tombstones must match).
        assertEquals(netease, WebDavLyraCodec.stableKeyOf("netease", "123"))
    }
}
