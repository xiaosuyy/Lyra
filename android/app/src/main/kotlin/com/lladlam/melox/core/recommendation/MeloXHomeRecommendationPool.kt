package com.lladlam.melox.core.recommendation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack

/**
 * Process-scoped pool behind the Sonify-style "为你推荐" card.
 *
 * It starts with the active source's home/library tracks. Every queue that is
 * played through the app is appended as well, so a playlist or album started
 * with "play" / "shuffle" contributes all of its songs, not just the tapped
 * track.
 *
 * The pool is **scoped to one home service** ([ensureSource] key): switching
 * service clears the previous service's pool instead of letting its tracks
 * leak into the new service's card under a subtitle naming the new service.
 * Local-library tracks are the one deliberate exception — the home card mixes
 * them in for every service, and the subtitle names them. Played queues from
 * other services are likewise not appended while a different service owns
 * the pool.
 */
object MeloXHomeRecommendationPool {
    private const val RecommendationSize = 5
    private const val MaxPoolSize = 300

    private var sourceKey: String? = null
    private var pool: List<MusicTrack> = emptyList()

    var tracks by mutableStateOf<List<MusicTrack>>(emptyList())
        private set

    /**
     * Point the pool at [source] (a [MusicSource] enum name) with its current
     * home/library [seeds]. A different source replaces the pool wholesale —
     * including with an empty seed list, so a service with no home content
     * shows no card rather than the previous service's tracks. The same
     * source merges new seeds in and only refills the visible five when they
     * are empty, keeping the pager stable across recompositions/tab switches.
     */
    fun ensureSource(source: String, seeds: List<MusicTrack>) {
        val scopedSeeds = seeds.filter { it.belongsTo(source) }.distinctBy { it.id }
        if (sourceKey != source) {
            sourceKey = source
            pool = scopedSeeds.takeLast(MaxPoolSize)
            tracks = pool.shuffled().take(RecommendationSize)
            return
        }
        if (scopedSeeds.isEmpty()) return
        pool = (pool + scopedSeeds).distinctBy { it.id }.takeLast(MaxPoolSize)
        if (tracks.isEmpty()) tracks = pool.shuffled().take(RecommendationSize)
    }

    fun appendTracks(tracks: List<MusicTrack>) {
        if (tracks.isEmpty()) return
        val owner = sourceKey
        val additions = tracks
            .filter { owner == null || it.belongsTo(owner) }
            .distinctBy { it.id }
            .filter { candidate -> pool.none { it.id == candidate.id } }
        if (additions.isEmpty()) return
        pool = (pool + additions).distinctBy { it.id }.takeLast(MaxPoolSize)
        // Surface newly played material immediately, while keeping the five-card
        // pager stable when nothing new was played. Before any home service
        // has claimed the pool there is no card to update; ensureSource will
        // scope (and usually clear) these seeds when a service appears.
        if (owner != null) {
            val fresh = additions.shuffled().take(RecommendationSize)
            this.tracks = (fresh + this.tracks).distinctBy { it.id }.take(RecommendationSize)
        }
    }

    fun appendSongs(songs: List<SearchSong>) {
        appendTracks(songs.mapNotNull(SearchSong::toRecommendationTrack))
    }

    /** Tracks of the owning service, plus local-library tracks for any owner. */
    private fun MusicTrack.belongsTo(source: String): Boolean {
        val builtIn = id.sourceId.builtIn ?: return false
        return builtIn.name == source || builtIn == MusicSource.Local
    }
}

private fun SearchSong.toRecommendationTrack(): MusicTrack? {
    providerTrack?.let { return it }
    if (id <= 0L) return null
    return MusicTrack(
        id = MusicResourceId(MusicSource.Netease, id.toString()),
        title = name,
        artists = listOf(MusicArtistRef(name = artists)),
        album = null,
        artworkUrl = artworkUrl,
        durationMs = durationMs.takeIf { it > 0L },
    )
}
