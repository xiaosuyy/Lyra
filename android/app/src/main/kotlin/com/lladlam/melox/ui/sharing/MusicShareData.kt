package com.lladlam.melox.ui.sharing

import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.playback.PlaybackTrackIdentity

/**
 * Provider-neutral payload for the poster. Legacy NetEase rows and provider
 * tracks both resolve through here, so the renderer never learns about sources.
 */
internal data class MusicShareData(
    val title: String,
    val artist: String,
    val artworkUrl: String?,
    val mediaId: String?,
    val album: String = "",
    val durationMs: Long = 0L,
)

internal object MusicShareManager {
    fun dataFor(song: SearchSong): MusicShareData {
        song.providerTrack?.let { return dataFor(it) }
        return MusicShareData(
            title = song.name,
            artist = song.artists,
            artworkUrl = song.artworkUrl,
            mediaId = PlaybackTrackIdentity.encode(
                MusicResourceId(MusicSource.Netease, song.id.toString()),
            ),
            album = song.album,
            durationMs = song.durationMs,
        )
    }

    fun dataFor(track: MusicTrack): MusicShareData = MusicShareData(
        title = track.title,
        artist = track.artists.joinToString(" / ") { it.name },
        artworkUrl = track.artworkUrl,
        mediaId = PlaybackTrackIdentity.encode(track.id),
        album = track.album?.name.orEmpty(),
        durationMs = track.durationMs ?: 0L,
    )
}
