package com.lladlam.melox.core.sync.webdav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** 复现真机快照解码：make_lyra_gzip.py 生成的压力快照必须完整解出两张歌单。 */
class WebDavLyraProtoDecodeTest {
    @Test
    fun decodeSnapshotPlaylists() {
        // Local stress fixture from the author's machine; not committed.
        // Skip (do not fail) everywhere else so CI can run the unit tests.
        val fixture = java.io.File("D:/qoder/MUSIC/webdav_root/backup/Lyra-sync.json")
        assumeTrue("local proto fixture not present: ${fixture.path}", fixture.isFile)
        val bytes = fixture.readBytes()
        val data = WebDavLyraProto.decodeGzip(bytes)
        data.playlists.forEach { playlist ->
            println("playlist ${playlist.id} '${playlist.name}' songs=${playlist.songs.size}")
        }
        assertEquals(2, data.playlists.size)
        val internal = WebDavLyraProto.toInternalSyncData(data)
        internal.playlists.forEach { playlist ->
            println("internal playlist ${playlist.id} '${playlist.name}' songs=${playlist.songs.size}")
        }
        val favorites = internal.playlists.first { it.id == WebDavLyraCodec.FAVORITES_PLAYLIST_ID }
        assertEquals(4, favorites.songs.size)
        val cloud = internal.playlists.first { it.id == 123456789L }
        assertTrue("cloud playlist songs must not be empty", cloud.songs.isNotEmpty())
        // 渠道规范化：youtubeMusic -> youtube_music，身份 key 与 Lyra 对齐
        val youtubeSong = favorites.songs.first { it.json.optString("channelId") == "youtube_music" }
        assertTrue(youtubeSong.stableKey.endsWith("|youtube_music|"))
    }
}
