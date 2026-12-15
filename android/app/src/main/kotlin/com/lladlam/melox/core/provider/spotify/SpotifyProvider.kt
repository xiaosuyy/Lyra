package com.lladlam.melox.core.provider.spotify

import android.content.Context
import com.lladlam.melox.core.lyrics.LrcLibLyricsClient
import com.lladlam.melox.core.lyrics.LyricsDocument
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicAccountSummary
import com.lladlam.melox.core.music.model.MusicAlbumDetail
import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistDetail
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicPlaylistDetail
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.PlaybackResolution
import com.lladlam.melox.core.music.provider.AlbumCapability
import com.lladlam.melox.core.music.provider.ArtistCapability
import com.lladlam.melox.core.music.provider.CatalogSearchCapability
import com.lladlam.melox.core.music.provider.DownloadCapability
import com.lladlam.melox.core.music.provider.FavoriteCapability
import com.lladlam.melox.core.music.provider.LibraryCollectionCapability
import com.lladlam.melox.core.music.provider.LyricsCapability
import com.lladlam.melox.core.music.provider.MusicCapability
import com.lladlam.melox.core.music.provider.MusicProvider
import com.lladlam.melox.core.music.provider.PlaybackCapability
import com.lladlam.melox.core.music.provider.PlaylistCapability
import com.lladlam.melox.core.music.provider.PlaylistSyncCapability
import com.lladlam.melox.core.music.provider.PlaylistWriteCapability
import com.lladlam.melox.core.music.provider.SearchCapability
import com.lladlam.melox.core.music.provider.UserLibraryCapability
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient

/**
 * Spotify provider. Metadata still comes from the official Web API; real
 * playback now goes through [SpotifyLibrespotPlayback] (librespot-java) over
 * Spotify's Access Point, because the Web API has no streaming endpoint.
 */
class SpotifyProvider(
    context: Context,
    clientId: String,
    httpClient: OkHttpClient,
    private val playbackProviders: () -> List<MusicProvider>,
) : MusicProvider, SearchCapability, CatalogSearchCapability, PlaybackCapability, DownloadCapability,
    FavoriteCapability, UserLibraryCapability, PlaylistCapability, PlaylistWriteCapability,
    AlbumCapability, ArtistCapability, LyricsCapability,
    LibraryCollectionCapability, PlaylistSyncCapability {
    private val appContext = context.applicationContext
    private val api = SpotifyApiClient(context, clientId, httpClient)
    // One process-wide librespot session/device, however many provider
    // registries get built around it.
    private val librespot = SpotifyLibrespotPlayback.shared(appContext, clientId)
    private val lyricsClient = LrcLibLyricsClient(httpClient)
    private val oauth = SpotifyOAuth(appContext, clientId, httpClient)

    override val source = MusicSource.Spotify
    override val displayName = source.displayName
    override val capabilities = setOf(
        MusicCapability.Search,
        MusicCapability.Playback,
        MusicCapability.Lyrics,
        MusicCapability.Library,
        MusicCapability.Playlists,
        MusicCapability.PlaylistWrite,
        MusicCapability.Albums,
        MusicCapability.Artists,
        MusicCapability.Favorites,
    )

    override suspend fun searchSongs(query: String, page: Int, pageSize: Int) = api.searchSongs(query, page, pageSize)
    override suspend fun searchPlaylists(query: String, page: Int, pageSize: Int) = api.searchPlaylists(query, page, pageSize)
    override suspend fun searchAlbums(query: String, page: Int, pageSize: Int) = api.searchAlbums(query, page, pageSize)
    override suspend fun searchArtists(query: String, page: Int, pageSize: Int) = api.searchArtists(query, page, pageSize)
    override suspend fun accountSummary(): MusicAccountSummary? = api.accountSummary()
    override suspend fun userPlaylists(page: Int, pageSize: Int) = api.userPlaylists(page, pageSize)
    override suspend fun writablePlaylists(page: Int, pageSize: Int) = api.writablePlaylists(page, pageSize)
    override suspend fun playlistDetail(playlist: MusicPlaylistSummary, page: Int, pageSize: Int): MusicPlaylistDetail =
        api.playlistDetail(playlist, page, pageSize)
    override suspend fun albumDetail(album: MusicAlbumSummary, page: Int, pageSize: Int): MusicAlbumDetail =
        api.albumDetail(album, page, pageSize)
    override suspend fun artistDetail(artist: MusicArtistSummary, page: Int, pageSize: Int): MusicArtistDetail =
        api.artistDetail(artist, page, pageSize)
    override suspend fun lyrics(track: MusicTrack): LyricsDocument {
        require(track.id.source == source)
        return lyricsClient.lyrics(
            title = track.title,
            artist = track.artists.firstOrNull()?.name.orEmpty(),
            durationMs = track.durationMs ?: 0L,
        )
    }

    override suspend fun setFavorite(track: MusicTrack, favorite: Boolean) = api.setFavorite(track, favorite)
    override suspend fun addTrackToPlaylist(track: MusicTrack, playlist: MusicPlaylistSummary) =
        api.addTrackToPlaylist(track, playlist)

    override suspend fun savedAlbums(page: Int, pageSize: Int) = api.savedAlbums(page, pageSize)
    override suspend fun followedArtists(page: Int, pageSize: Int) = api.followedArtists(page, pageSize)

    override suspend fun createPlaylist(name: String) = api.createPlaylist(name)

    override suspend fun renamePlaylist(playlist: MusicPlaylistSummary, name: String) {
        require(playlist.id.source == source)
        api.renamePlaylist(playlist, name)
    }

    override val canDeletePlaylists = true

    override suspend fun deletePlaylist(playlist: MusicPlaylistSummary) {
        require(playlist.id.source == source)
        api.deletePlaylist(playlist)
    }

    override suspend fun removeTrackFromPlaylist(track: MusicTrack, playlist: MusicPlaylistSummary) {
        require(track.id.source == source && playlist.id.source == source)
        api.removeTrackFromPlaylist(track, playlist)
    }

    override suspend fun reorderPlaylistTrack(playlist: MusicPlaylistSummary, track: MusicTrack, newIndex: Int) {
        require(playlist.id.source == source && track.id.source == source)
        api.reorderPlaylistTrack(playlist, track, newIndex)
    }

    /**
     * Close the live librespot session and drop the stored credentials of the
     * previous account. Called on logout / account change.
     */
    fun invalidatePlaybackSession() {
        librespot.invalidate()
    }

    /**
     * Real Spotify playback through librespot. Falls back to the existing
     * cross-source matching only when the Access Point is unavailable.
     */
    override suspend fun resolvePlayback(track: MusicTrack, quality: AudioQualityTier): PlaybackResolution =
        coroutineScope {
            if (track.id.sourceId.builtIn != MusicSource.Spotify) {
                return@coroutineScope PlaybackResolution.Unavailable("Spotify provider 只能解析 Spotify 曲目")
            }
            // Podcast episodes and local files ride along in playlists but can
            // never be streamed from Spotify's catalogue: skip them with a
            // classified reason instead of a generic failure (or a wrong-song
            // cross-source match for a local file).
            unplayableKind(track.id.value)?.let { reason ->
                return@coroutineScope PlaybackResolution.Unavailable(reason)
            }
            var spSession = SpotifySessionStore.read(appContext)
            if (!spSession.isLoggedIn) {
                return@coroutineScope PlaybackResolution.LoginRequired
            }
            // The playback path used to present an expired access token as-is;
            // refresh first when it is due (stored librespot credentials can
            // still save the attempt if the refresh itself fails).
            if (spSession.needsRefresh() && spSession.refreshToken.isNotBlank()) {
                try {
                    spSession = oauth.refresh(spSession)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Fall through with the old session; connect may still work
                    // from stored credentials, and the fallback remains.
                }
            }
            if (spSession.accountId.isBlank()) {
                // The decrypted cache is account-scoped, so playback needs a
                // confirmed account id even if the token alone would connect.
                try {
                    api.accountSummary()
                    spSession = SpotifySessionStore.read(appContext)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Classified below / cross-source fallback.
                }
            }
            var failure: Exception? = null
            if (spSession.accountId.isNotBlank()) {
                try {
                    librespot.connect(spSession.accessToken, spSession.accountId)
                    val resolved = librespot
                        .resolveToFile(track.id.value, quality, track.durationMs)
                        .getOrThrow()
                    val bitrateKbps = resolved.bitrateKbps
                    return@coroutineScope PlaybackResolution.Playable(
                        url = Uri.fromFile(resolved.file).toString(),
                        requestedQuality = quality,
                        // Honest tier from the file actually selected: Spotify
                        // tops out at 320 kbps lossy, never Lossless/Hi-Res.
                        actualQuality = when {
                            bitrateKbps == null -> null
                            bitrateKbps >= 256 -> AudioQualityTier.High
                            else -> AudioQualityTier.Standard
                        },
                        format = resolved.format,
                        bitrate = bitrateKbps?.times(1_000),
                        // Honor the cache file's own expiry (sidecar age),
                        // capped at 24h; a deleted/expired file must not be
                        // replayed from an outer resolver cache forever.
                        expiresAtEpochMs = minOf(
                            resolved.expiresAtEpochMs,
                            System.currentTimeMillis() + 24L * 60L * 60L * 1_000L),
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    failure = error
                }
            }
            // Permanent account/catalogue answers are reported as themselves
            // instead of being masked by a cross-source substitute; the
            // outer fallback chain may then apply its own gated stages.
            classifyPermanentFailure(failure)?.let { return@coroutineScope it }
            // Internal cross-source matching sends title/artist to other
            // providers: same consent + mode gate as every fallback stage.
            // MembershipOnly only allows it for membership-class failures
            // (handled above as structured answers), so it never runs here
            // for plain network/catalogue failures.
            val mode = com.lladlam.melox.playback.PlaybackFallbackModeStore.read(appContext)
            val consent = com.lladlam.melox.playback.PlaybackFallbackModeStore
                .thirdPartyConsentCurrent(appContext)
            if (!consent || mode != com.lladlam.melox.playback.PlaybackFallbackMode.Smart) {
                return@coroutineScope PlaybackResolution.Unavailable(
                    failure?.message?.take(200)
                        ?: "Spotify 播放失败，且自动换源未开启")
            }
            resolveFallback(track, quality)
        }

    /**
     * Export gate: decrypted Spotify audio is playback-only. The cache file
     * must never be handed to the download/export pipeline, so this returns a
     * classified refusal instead of a playable file URL.
     */
    override suspend fun resolveDownload(track: MusicTrack, quality: AudioQualityTier): PlaybackResolution {
        // Deliberately throws instead of returning a non-Playable
        // resolution: the download store treats any non-Playable result as
        // a cue to reuse LastPlayable / cross-source fallback and then
        // label that audio as this Spotify track. A classified refusal
        // must be terminal — no substitute audio under a Spotify identity.
        // capabilities deliberately omits MusicCapability.Download, and
        // the UI gates on that; this is the backstop for direct callers.
        throw IllegalStateException(
            "UNSUPPORTED_OPERATION: Spotify 曲目受授权限制，只能在应用内播放，不能下载或导出",
        )
    }

    /** Classified skip reason for playlist entries Spotify cannot stream. */
    private fun unplayableKind(trackId: String): String? = when {
        trackId.startsWith(EPISODE_ID_PREFIX) ->
            "Spotify 播客单集暂不支持播放，已跳过"
        trackId.startsWith(LOCAL_ID_PREFIX) ->
            "Spotify 本地文件不在云端曲库，无法播放，已跳过"
        else -> null
    }

    private fun classifyPermanentFailure(failure: Exception?): PlaybackResolution? {
        val message = failure?.message.orEmpty().lowercase()
        return when {
            "premium" in message -> PlaybackResolution.SubscriptionRequired
            "region" in message || "not available in" in message ->
                PlaybackResolution.RegionRestricted
            "copyright" in message -> PlaybackResolution.CopyrightRestricted
            else -> null
        }
    }

    private suspend fun resolveFallback(track: MusicTrack, quality: AudioQualityTier): PlaybackResolution {
        if (track.title.isBlank() || track.artists.isEmpty()) {
            return PlaybackResolution.Unavailable("Spotify fallback 缺少曲目标题或艺人信息")
        }
        val query = "${track.title} ${track.artists.first().name}"
        val providers = playbackProviders().filter {
            it.sourceId.builtIn != null && it.sourceId.builtIn != MusicSource.Spotify && it is SearchCapability && it is PlaybackCapability
        }
        val candidates = coroutineScope {
            providers.map { provider ->
                async {
                    val search = provider as? SearchCapability ?: return@async emptyList<MusicTrack>()
                    try {
                        search.searchSongs(query, 1, 10).items
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }
        }.awaitAll().flatten()
        val ranked = SpotifyTrackMatcher.rank(track, candidates)
        var heldPreview: PlaybackResolution.Preview? = null
        var structured: PlaybackResolution? = null
        for (match in ranked) {
            val provider = providers.firstOrNull { it.sourceId == match.candidate.id.sourceId }
            val playback = provider as? PlaybackCapability ?: continue
            val resolution = try {
                playback.resolvePlayback(match.candidate, quality)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            when (resolution) {
                is PlaybackResolution.Playable -> return resolution
                // Preview is a last resort, never a direct return while a
                // full source may still answer.
                is PlaybackResolution.Preview ->
                    if (heldPreview == null) heldPreview = resolution
                PlaybackResolution.SubscriptionRequired,
                PlaybackResolution.RegionRestricted,
                PlaybackResolution.CopyrightRestricted,
                PlaybackResolution.LoginRequired,
                -> if (structured == null) structured = resolution
                else -> Unit
            }
        }
        return heldPreview ?: structured
            ?: PlaybackResolution.Unavailable("未找到可可靠匹配的非 Spotify 音源")
    }

    companion object {
        /** Id prefixes minted by SpotifyJsonMapper for unstreamable entries. */
        const val EPISODE_ID_PREFIX = "episode:"
        const val LOCAL_ID_PREFIX = "local:"
    }
}
