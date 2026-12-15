package com.lladlam.melox.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import java.util.UUID
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.lladlam.melox.core.audio.MusicQuality
import com.lladlam.melox.core.audio.MusicQualityPreferences
import com.lladlam.melox.core.audio.MusicQualityRuntime
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import com.lladlam.melox.core.download.OfflinePlayback
import com.lladlam.melox.core.network.MeloXNetworkAvailability
import com.lladlam.melox.core.provider.applemusic.AppleMusicSdkBridge
import com.lladlam.melox.core.recommendation.MeloXHomeRecommendationPool
import com.lladlam.melox.core.provider.applemusic.AppleMusicSessionStore
import java.util.concurrent.Executor

/** Queue entry point for QQ/Kugou and future mixed-provider results. */
object ProviderPlaybackCommands {
    fun playQueue(
        context: Context,
        tracks: List<MusicTrack>,
        selectedTrackId: MusicResourceId,
        startPositionMs: Long = C.TIME_UNSET,
        onFailure: ((Throwable) -> Unit)? = null,
        heartMode: Boolean = false,
        playlistId: Long? = null,
        generation: Long = -1L,
    ) {
        val appContext = context.applicationContext
        if (tracks.isEmpty()) {
            // Empty queue: notice only; never bump the generation and kill
            // a pending playQueue.
            MeloXPlaybackNotice.show(appContext, MeloXPlaybackNotice.EMPTY_QUEUE)
            return
        }
        val effectiveGeneration = if (generation >= 0L) generation
            else PlaybackCommands.nextPlayQueueGeneration()
        MeloXHomeRecommendationPool.appendTracks(tracks)
        if (tracks.all { it.id.sourceId.builtIn == MusicSource.AppleMusic }) {
            // MusicKit playback bypasses Media3, so Media3-backed lyrics remain
            // unavailable for this hidden source until the backend is unified.
            val session = AppleMusicSessionStore.read(appContext)
            val startIndex = tracks.indexOfFirst { it.id == selectedTrackId }.coerceAtLeast(0)
            if (AppleMusicSdkBridge.playCatalogQueue(
                    context = appContext,
                    session = session,
                    // Catalog ids, not library ids (i.…): library tracks
                    // carry the catalog id in their metadata.
                    catalogIds = tracks.map { track ->
                        (track.providerMetadata as? ProviderTrackMetadata.AppleMusic)
                            ?.catalogId?.takeIf(String::isNotBlank) ?: track.id.value
                    },
                    startIndex = startIndex,
                )
            ) {
                // Mutual exclusion: MusicKit starting pauses Media3.
                PlaybackCommands.pauseActiveController()
                if (!heartMode) MeloXPlaybackModePreferences.exitHeartMode(appContext)
                MeloXPlaybackModeRuntime.heartModeActive = heartMode
                MeloXSmartQueueBuilder.reset()
                PlaybackCommands.markPlayQueueDispatched(effectiveGeneration)
                return
            }
            // No MusicKit AAR / no authorization: fall through to the
            // Media3 queue below, where the resolver returns the labelled
            // 30s preview (flagged + toasted as 试听） or a cross-source
            // full match — never a silent dead end for an all-Apple queue.
        }
        ProviderPlaybackRuntime.initialize(appContext)
        val neteaseQuality = com.lladlam.melox.core.audio.MeloXNetworkQualityPolicy.effectiveQuality(appContext)
        MusicQualityRuntime.selected = neteaseQuality
        val qualityTier = neteaseQuality.toCommonTier()
        var startIndex = tracks.indexOfFirst { it.id == selectedTrackId }.coerceAtLeast(0)
        var items = tracks.mapIndexed { index, track ->
            track.toMediaItem(
                neteaseQuality = neteaseQuality,
                qualityTier = qualityTier,
                originalIndex = index,
                heartMode = heartMode,
                playlistId = playlistId,
            )
        }
        if (!MeloXNetworkAvailability.isOnline(appContext)) {
            // Offline: keep only tracks playable without the network
            // (downloaded in any store, local file, or fully cached) —
            // previously a provider queue queued everything and each
            // undownloaded track failed/skipped in turn.
            val playable = items.withIndex()
                .filter { (_, item) -> OfflinePlayback.isPlayableOffline(appContext, item) }
            if (playable.isEmpty()) {
                PlaybackCommands.markPlayQueueDispatched(effectiveGeneration)
                MeloXPlaybackNotice.show(appContext, MeloXPlaybackNotice.OFFLINE_NO_DOWNLOADS)
                onFailure?.invoke(java.io.IOException("离线状态下没有可播放的已下载歌曲"))
                return
            }
            val selected = playable.firstOrNull { it.index == startIndex }
                ?: playable.firstOrNull { it.index > startIndex }
                ?: playable.first()
            items = playable.map { it.value }
            startIndex = playable.indexOf(selected)
        }
        val token = SessionToken(
            appContext,
            ComponentName(appContext, MeloXPlaybackService::class.java),
        )
        val future = MediaController.Builder(appContext, token).buildAsync()
        val executor = Executor { command -> ContextCompat.getMainExecutor(appContext).execute(command) }
        future.addListener(
            {
                runCatching {
                    val controller = future.get()
                    if (!PlaybackCommands.isCurrentPlayQueueGeneration(effectiveGeneration)) {
                        // Superseded by a newer playQueue while connecting.
                        PlaybackCommands.releaseIfNotActive(controller)
                        return@runCatching
                    }
                    // One controller ownership path for both legacy MeloX UI actions
                    // and provider-backed queues. Existing UI can add/play-next
                    // without knowing which service owns the track.
                    PlaybackCommands.adoptController(controller)
                    controller.shuffleModeEnabled = false
                    val smartQueue = MeloXPlaybackModePreferences.autoMix(appContext) &&
                        MeloXPlaybackModePreferences.smartQueue(appContext) &&
                        items.size > 1
                    // The persisted shuffle mode is a cross-source playback mode:
                    // the legacy path honours it, the provider path used to
                    // ignore it and always queued the tracks in source order
                    // while the UI still showed "shuffle on".
                    val useShuffle = MeloXPlaybackModePreferences.shuffle(appContext) && !smartQueue
                    val orderedItems: List<androidx.media3.common.MediaItem>
                    val orderedStartIndex: Int
                    if (useShuffle && items.size > 1 && startIndex in items.indices) {
                        val selected = items[startIndex]
                        val rest = items.filterIndexed { index, _ -> index != startIndex }.shuffled()
                        orderedItems = listOf(selected) + rest
                        orderedStartIndex = 0
                    } else {
                        orderedItems = items
                        orderedStartIndex = startIndex
                    }
                    // 与 PlaybackCommands.playQueue 同款修法：智能队列也全量入队，
                    // 候选只用于重排，不再扣在池外。QQ/酷狗/B站/搜索结果同样踩过
                    // "播放完列表没歌"（provider 路径也 setMediaItems 了 1 首）。
                    if (smartQueue) MeloXSmartQueueBuilder.begin(items, startIndex)
                    else MeloXSmartQueueBuilder.reset()
                    if (!heartMode) MeloXPlaybackModePreferences.exitHeartMode(appContext)
                    MeloXPlaybackModePreferences.clearShuffleWrapState()
                    MeloXPlaybackModeRuntime.heartModeActive = heartMode
                    // Mutual exclusion: Media3 starting stops MusicKit.
                    AppleMusicSdkBridge.stopPlayback()
                    MeloXPlaybackService.onLocalPlayQueue(appContext)
                    controller.setMediaItems(orderedItems, orderedStartIndex, startPositionMs)
                    PlaybackCommands.markPlayQueueDispatched(effectiveGeneration)
                    controller.prepare()
                    controller.play()
                }.onFailure { error ->
                    PlaybackCommands.markPlayQueueDispatched(effectiveGeneration)
                    MeloXPlaybackNotice.show(
                        appContext,
                        MeloXPlaybackNotice.describe(
                            error,
                            offline = !MeloXNetworkAvailability.isOnline(appContext),
                        ),
                    )
                    onFailure?.invoke(error)
                }
            },
            executor,
        )
    }

    /** 同 [PlaybackCommands.playAll]，用于 QQ/酷狗/Bilibili 一类的结果列表。 */
    fun playAll(
        context: Context,
        tracks: List<MusicTrack>,
        shuffle: Boolean = false,
        startPositionMs: Long = C.TIME_UNSET,
        onFailure: ((Throwable) -> Unit)? = null,
        heartMode: Boolean = false,
        playlistId: Long? = null,
    ) {
        val queue = if (shuffle) tracks.shuffled() else tracks
        val first = queue.firstOrNull()
        if (first == null) {
            MeloXPlaybackNotice.show(context.applicationContext, MeloXPlaybackNotice.EMPTY_QUEUE)
            return
        }
        playQueue(
            context = context,
            tracks = queue,
            selectedTrackId = first.id,
            startPositionMs = startPositionMs,
            onFailure = onFailure,
            heartMode = heartMode,
            playlistId = playlistId,
        )
    }

    internal fun mediaItemFor(
        track: MusicTrack,
        neteaseQuality: MusicQuality = MusicQuality.Standard,
        qualityTier: AudioQualityTier = neteaseQuality.toCommonTier(),
        queueOrigin: String = PlaybackCommands.QUEUE_ORIGIN_BASE,
        originalIndex: Int = PlaybackCommands.QUEUE_ORIGINAL_INDEX_UNSET,
        heartMode: Boolean = false,
        playlistId: Long? = null,
    ): MediaItem = track.toMediaItem(
        neteaseQuality, qualityTier, queueOrigin, originalIndex, heartMode, playlistId,
    )

    private fun MusicTrack.toMediaItem(
        neteaseQuality: MusicQuality,
        qualityTier: AudioQualityTier,
        queueOrigin: String = PlaybackCommands.QUEUE_ORIGIN_BASE,
        originalIndex: Int,
        heartMode: Boolean = false,
        playlistId: Long? = null,
    ): MediaItem {
        val extras = Bundle().apply {
            putString(PlaybackCommands.QUEUE_ORIGIN_KEY, queueOrigin)
            putInt(PlaybackCommands.QUEUE_ORIGINAL_INDEX_KEY, originalIndex)
            putString(PlaybackCommands.QUEUE_ENTRY_ID_KEY, UUID.randomUUID().toString())
            putLong(PlaybackCommands.QUEUE_SEQUENCE_KEY, PlaybackCommands.nextQueueSequence())
            putBoolean(PlaybackCommands.HEART_MODE_KEY, heartMode)
            playlistId?.let { putLong(PlaybackCommands.PLAYLIST_ID_KEY, it) }
            putString(PlaybackTrackIdentity.SourceExtra, id.sourceId.value)
            putString(PlaybackTrackIdentity.ResourceIdExtra, id.value)
            putLong(PlaybackTrackIdentity.DurationMsExtra, normalizedQueueDurationMs(durationMs))
            putString(PlaybackTrackIdentity.TitleExtra, title)
            putString(PlaybackTrackIdentity.ArtistExtra, artistText)
            putString(PlaybackTrackIdentity.AlbumExtra, album?.name.orEmpty())
            putString(PlaybackTrackIdentity.ArtworkExtra, artworkUrl.orEmpty())
            // CUE window: extras survive queue persistence; the clipping
            // configuration below is rebuilt from them on restore.
            (providerMetadata as? ProviderTrackMetadata.Local)?.let { local ->
                local.cueStartMs?.let { putLong(PlaybackTrackIdentity.ClipStartMsExtra, it) }
                local.cueEndMs?.let { putLong(PlaybackTrackIdentity.ClipEndMsExtra, it) }
            }
            if (id.sourceId.builtIn == null) putString(PlaybackTrackIdentity.TrackJsonExtra,
                com.lladlam.melox.core.music.model.MeloXTrackJson.encode(this@toMediaItem).toString())
            // Seed value for MediaSession FAVORITE custom action toggle state.
            // Providers read the *current* favorite state via FavoriteCapability
            // on demand; the extras copy is what external controllers (vivo
            // 原子随身听, Wear, Android Auto) see until the app updates it.
            putBoolean(PlaybackTrackIdentity.IsFavoriteExtra, false)
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artistText)
            .setAlbumTitle(album?.name.orEmpty())
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setExtras(extras)
            .apply {
                artworkUrl?.takeIf(String::isNotBlank)?.let {
                    setArtworkUri(android.net.Uri.parse(it))
                }
            }
            .build()

        val neteaseId = id.value.toLongOrNull()
            ?.takeIf { id.sourceId.builtIn == MusicSource.Netease && it > 0L }
        val localMetadata = providerMetadata as? ProviderTrackMetadata.Local
        val localUri = localMetadata?.contentUri?.takeIf(String::isNotBlank)
        return MediaItem.Builder()
            .apply {
                // CUE split: clip the shared file to this track's window.
                val clipStartMs = localMetadata?.cueStartMs
                val clipEndMs = localMetadata?.cueEndMs
                if (clipStartMs != null || clipEndMs != null) {
                    setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs((clipStartMs ?: 0L).coerceAtLeast(0L))
                            .setEndPositionMs(
                                clipEndMs?.takeIf { it > (clipStartMs ?: 0L) }
                                    ?: C.TIME_END_OF_SOURCE,
                            )
                            .build(),
                    )
                }
            }
            .setMediaId(neteaseId?.toString() ?: PlaybackTrackIdentity.encode(id))
            .setUri(
                if (localUri != null) {
                    Uri.parse(localUri)
                } else if (neteaseId != null) {
                    NeteasePlaybackResolver.uriForSong(
                        songId = neteaseId,
                        quality = neteaseQuality,
                        title = title,
                        artist = artistText,
                        durationMs = durationMs,
                    )
                } else {
                    ProviderPlaybackResolver.uriForTrack(this, qualityTier)
                },
            )
            .setMediaMetadata(metadata)
            .build()
    }
}

internal fun MusicQuality.toCommonTier(): AudioQualityTier = when (this) {
    MusicQuality.Standard -> AudioQualityTier.Standard
    MusicQuality.High -> AudioQualityTier.High
    MusicQuality.Lossless -> AudioQualityTier.Lossless
    MusicQuality.HiResolution -> AudioQualityTier.HiResolution
    MusicQuality.HighDefinitionSurround,
    MusicQuality.ImmersiveSurround -> AudioQualityTier.Immersive
    MusicQuality.UltraClearMaster -> AudioQualityTier.Master
}

internal fun normalizedQueueDurationMs(durationMs: Long?): Long = durationMs?.coerceAtLeast(0L) ?: 0L
