package com.lladlam.melox.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.lladlam.melox.core.audio.MusicQuality
import com.lladlam.melox.core.audio.MusicQualityPreferences
import com.lladlam.melox.core.audio.MusicQualityRuntime
import com.lladlam.melox.core.download.MeloXDownloadStore
import com.lladlam.melox.core.download.OfflinePlayback
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.network.MeloXNetworkAvailability
import com.lladlam.melox.core.recommendation.MeloXHomeRecommendationPool
import com.lladlam.melox.ui.settings.MeloXSettingsPreferences
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.Executor
import java.util.UUID
import com.lladlam.melox.core.audio.MeloXNetworkQualityPolicy

object PlaybackCommands {
    private const val TAG = "MeloXPlayback"
    const val QUEUE_ORIGIN_KEY = "melox.queue.origin"
    const val QUEUE_ORIGIN_BASE = "base"
    const val QUEUE_ORIGIN_MANUAL = "manual"
    const val QUEUE_ORIGINAL_INDEX_KEY = "melox.queue.original_index"
    const val QUEUE_ENTRY_ID_KEY = "melox.queue.entry_id"
    const val QUEUE_ORIGINAL_INDEX_UNSET = -1
    const val HEART_MODE_KEY = "melox.playback.heart_mode"
    const val PLAYLIST_ID_KEY = "melox.queue.playlist_id"
    /** Monotonic insertion sequence; restores original order for items
     *  without an original index (endless/manual additions). */
    const val QUEUE_SEQUENCE_KEY = "melox.queue.sequence"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { command -> mainHandler.post(command) }
    private val cloudShuffleScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
    )

    @Volatile
    private var cloudShuffleGeneration = 0L

    /**
     * Generation guard for queue replacement: every playQueue/playAll
     * (either command object) bumps it; async completions (cloud-shuffle
     * fetch, MediaController connect) from an older generation are
     * dropped, so rapid taps play the *last* tapped queue.
     */
    private val playQueueGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val queueSequence = java.util.concurrent.atomic.AtomicLong(0L)

    /** Generation whose queue actually reached the player. */
    @Volatile
    private var dispatchedPlayQueueGeneration = 0L

    internal fun nextPlayQueueGeneration(): Long = playQueueGeneration.incrementAndGet()

    internal fun isCurrentPlayQueueGeneration(generation: Long): Boolean =
        playQueueGeneration.get() == generation

    /** True while the newest playQueue has not dispatched its timeline yet. */
    internal fun isPlayQueuePending(): Boolean =
        playQueueGeneration.get() != dispatchedPlayQueueGeneration

    internal fun markPlayQueueDispatched(generation: Long) {
        if (generation >= dispatchedPlayQueueGeneration) {
            dispatchedPlayQueueGeneration = generation
        }
    }

    /** Invalidates any in-flight playQueue without starting a new one. */
    fun cancelPendingPlayQueue() {
        dispatchedPlayQueueGeneration = playQueueGeneration.incrementAndGet()
        cloudShuffleGeneration++
    }

    internal fun nextQueueSequence(): Long = queueSequence.incrementAndGet()

    /** Keeps new sequences ahead of restored ones. */
    internal fun observeQueueSequence(sequence: Long) {
        queueSequence.updateAndGet { current -> maxOf(current, sequence) }
    }

    @Volatile
    private var activeController: MediaController? = null

    fun currentSongId(): Long? = activeController?.currentMediaItem?.mediaId?.toLongOrNull()

    /** Pause Media3 (MusicKit/Apple queue taking over; mutual exclusion). */
    internal fun pauseActiveController() {
        runCatching { activeController?.pause() }
    }

    /**
     * Existing MeloX screens keep calling this legacy entry point. Provider-backed
     * bridge models are detected here and dispatched without teaching the UI
     * anything about QQ Music/Kugou. This is the compatibility seam that allows
     * future iOS UI migrations to reuse the same actions unchanged.
     */
    fun playQueue(
        context: Context,
        songs: List<SearchSong>,
        selectedSongId: Long,
        startPositionMs: Long = C.TIME_UNSET,
        heartMode: Boolean = false,
        onFailure: ((Throwable) -> Unit)? = null,
        playlistId: Long? = null,
    ) {
        // Every queue played from the app feeds the Sonify-style recommendation
        // pool. A playlist/album play or shuffle therefore contributes all of
        // its songs, not only the selected row.
        if (songs.isEmpty()) {
            // An empty queue must not kill a pending playQueue: no
            // generation bump, no timeline touch, just the notice.
            MeloXPlaybackNotice.show(context.applicationContext, MeloXPlaybackNotice.EMPTY_QUEUE)
            return
        }
        MeloXHomeRecommendationPool.appendSongs(songs)
        val generation = nextPlayQueueGeneration()
        val appContext = context.applicationContext
        val selectedProviderTrack = songs.firstOrNull { it.id == selectedSongId }?.providerTrack
        if (selectedProviderTrack != null) {
            val providerTracks = songs.mapNotNull(SearchSong::providerTrack)
            if (providerTracks.isEmpty()) {
                // Generation was already bumped above: mark it dispatched
                // or every later withController queue edit (play-next)
                // waits out the pending guard on a queue that never lands.
                markPlayQueueDispatched(generation)
                MeloXPlaybackNotice.show(appContext, MeloXPlaybackNotice.EMPTY_QUEUE)
                return
            }
            runCatching {
                ProviderPlaybackCommands.playQueue(
                    context = context,
                    tracks = providerTracks,
                    selectedTrackId = selectedProviderTrack.id,
                    startPositionMs = startPositionMs,
                    onFailure = onFailure,
                    generation = generation,
                )
            }.onFailure { error ->
                markPlayQueueDispatched(generation)
                Log.e(TAG, "Provider queue dispatch failed", error)
                onFailure?.invoke(error)
            }
            return
        }

        // Mutual exclusion: Media3 starting stops MusicKit (Apple).
        com.lladlam.melox.core.provider.applemusic.AppleMusicSdkBridge.stopPlayback()
        // 云端随机：播放网易云歌单且开关打开时，先请求服务端随机顺序，
        // 失败就回退本地随机（与 Mei 行为一致）。
        val cloudShuffleEligible = playlistId != null &&
            songs.size > 1 &&
            MeloXSettingsPreferences.boolean(appContext, "playback_cloud_shuffle", true) &&
            MeloXPlaybackModePreferences.shuffle(appContext)
        if (cloudShuffleEligible) {
            val seedSongId = selectedSongId.takeIf { it > 0L } ?: songs.first().id
            cloudShuffleScope.launch {
                val serverOrder = runCatching {
                    com.lladlam.melox.core.library.NeteaseLibraryClient(
                        cookieProvider = { com.lladlam.melox.core.account.NeteaseSessionStore.readCookie(appContext) },
                    ).randomPlaylistIds(playlistId, seedSongId)
                }.getOrNull()
                if (!isCurrentPlayQueueGeneration(generation)) return@launch
                // A synchronous throw here (token/controller build) must
                // not strand the generation as pending forever: later
                // play-next edits would wait out the guard, then land on
                // the old timeline and be overwritten by the next queue.
                runCatching {
                    dispatchNeteaseQueue(
                        context = context,
                        songs = songs,
                        selectedSongId = selectedSongId,
                        startPositionMs = startPositionMs,
                        heartMode = heartMode,
                        onFailure = onFailure,
                        playlistId = playlistId,
                        serverOrder = serverOrder,
                        generation = generation,
                    )
                }.onFailure { error ->
                    markPlayQueueDispatched(generation)
                    Log.e(TAG, "Cloud-shuffle queue dispatch failed", error)
                    onFailure?.invoke(error)
                }
            }
            return
        }
        dispatchNeteaseQueue(
            context = context,
            songs = songs,
            selectedSongId = selectedSongId,
            startPositionMs = startPositionMs,
            heartMode = heartMode,
            onFailure = onFailure,
            playlistId = playlistId,
            serverOrder = null,
            generation = generation,
        )
    }

    private fun dispatchNeteaseQueue(
        context: Context,
        songs: List<SearchSong>,
        selectedSongId: Long,
        startPositionMs: Long,
        heartMode: Boolean,
        onFailure: ((Throwable) -> Unit)?,
        playlistId: Long?,
        serverOrder: List<Long>?,
        generation: Long,
    ) {
        val appContext = context.applicationContext
        val quality = com.lladlam.melox.core.audio.MeloXNetworkQualityPolicy.effectiveQuality(appContext)
        MusicQualityRuntime.selected = quality
        MusicQualityRuntime.clear()
        CrossProviderPlaybackRuntime.clear()
        val token = SessionToken(
            appContext,
            ComponentName(appContext, MeloXPlaybackService::class.java),
        )
        val controllerFuture = MediaController.Builder(appContext, token).buildAsync()

        controllerFuture.addListener(
            {
                try {
                    val controller = controllerFuture.get()
                    if (!isCurrentPlayQueueGeneration(generation)) {
                        // A newer playQueue superseded this one while the
                        // controller was connecting; drop the stale queue.
                        releaseIfNotActive(controller)
                        return@addListener
                    }
                    val sourceSongs = songs.ifEmpty {
                        MeloXPlaybackNotice.show(appContext, MeloXPlaybackNotice.EMPTY_QUEUE)
                        controller.release()
                        return@addListener
                    }
                    val downloads = MeloXDownloadStore.get(appContext)
                    val offline = !MeloXNetworkAvailability.isOnline(appContext)
                    val sourceStartIndex = sourceSongs.indexOfFirst { it.id == selectedSongId }
                        .takeIf { it >= 0 } ?: 0
                    val playable = sourceSongs.mapIndexed { index, song -> index to song }
                        .let { indexed ->
                            // Any store counts offline (NetEase + provider/
                            // plugin downloads + local), not NetEase only:
                            // a provider-backed song in this queue must not
                            // be dropped while its download sits on disk.
                            if (offline) indexed.filter { (_, song) ->
                                OfflinePlayback.isDownloaded(
                                    appContext,
                                    song.providerTrack?.id
                                        ?: MusicResourceId(MusicSource.Netease, song.id.toString()),
                                )
                            } else indexed
                        }
                    if (playable.isEmpty()) {
                        markPlayQueueDispatched(generation)
                        controller.release()
                        MeloXPlaybackNotice.show(appContext, MeloXPlaybackNotice.OFFLINE_NO_DOWNLOADS)
                        onFailure?.invoke(IOException("离线状态下没有可播放的已下载歌曲"))
                        return@addListener
                    }
                    val selectedPair = playable.firstOrNull { it.first == sourceStartIndex }
                        ?: playable.firstOrNull { it.first > sourceStartIndex }
                        ?: playable.first()
                    val originalQueue = playable.map { (index, song) ->
                        song.toMediaItem(
                            quality = quality,
                            queueOrigin = QUEUE_ORIGIN_BASE,
                            originalIndex = index,
                            artworkOverride = downloads.localArtworkUri(song.id),
                            heartMode = heartMode,
                            playlistId = playlistId,
                        )
                    }
                    val selectedItemIndex = originalQueue.indexOfFirst {
                        it.mediaMetadata.extras?.getInt(QUEUE_ORIGINAL_INDEX_KEY) == selectedPair.first
                    }.coerceAtLeast(0)
                    val smartQueue = MeloXPlaybackModePreferences.autoMix(appContext) &&
                        MeloXPlaybackModePreferences.smartQueue(appContext) &&
                        originalQueue.size > 1
                    val useShuffle = MeloXPlaybackModePreferences.shuffle(appContext) && !smartQueue
                    val queue = if (useShuffle) {
                        val selected = originalQueue[selectedItemIndex]
                        val rest = originalQueue.filterIndexed { index, _ -> index != selectedItemIndex }
                        val orderedRest = serverOrder?.let { order ->
                            orderByServerIds(rest, order)
                        } ?: rest.shuffled()
                        listOf(selected) + orderedRest
                    } else {
                        originalQueue
                    }
                    val startIndex = if (useShuffle) 0 else selectedItemIndex
                    // 智能队列**仍然把整首歌单交给播放器**。候选池只决定"下一首是谁"，
                    // 靠 `moveMediaItem` 在时间线里重排（见 MeloXPlaybackService.commitSmartQueueChain），
                    // 不再把歌扣在池子里等分析完才逐首补。旧实现只 setMediaItems 1 首，
                    // 而队列面板完全按 mediaItemCount 建（MeloXPlayerUi.buildQueue），
                    // 结果"打开歌单/播放搜索完的歌曲"后列表从头到尾都是空的。
                    if (smartQueue) MeloXSmartQueueBuilder.begin(queue, startIndex)
                    else MeloXSmartQueueBuilder.reset()
                    val dispatchedQueue = queue
                    val dispatchedStartIndex = startIndex

                    adoptController(controller)
                    controller.shuffleModeEnabled = false
                    // A non-heart queue replaces the timeline: the heart
                    // tier must not stay lit over ordinary songs.
                    if (!heartMode) MeloXPlaybackModePreferences.exitHeartMode(appContext)
                    MeloXPlaybackModePreferences.clearShuffleWrapState()
                    // A local queue takeover ends any together session's
                    // claim on the timeline/snapshot.
                    MeloXPlaybackService.onLocalPlayQueue(appContext)
                    controller.setMediaItems(dispatchedQueue, dispatchedStartIndex, startPositionMs)
                    markPlayQueueDispatched(generation)
                    Log.d(
                        TAG,
                        "Cloud shuffle=${serverOrder != null}, playlist=$playlistId",
                    )
                    MeloXPlaybackModeRuntime.heartModeActive = heartMode
                    controller.prepare()
                    controller.play()

                    Log.d(
                        TAG,
                        "Playback queue dispatched: size=${dispatchedQueue.size}, smart=$smartQueue, start=$dispatchedStartIndex, offline=$offline, quality=${quality.apiLevel}",
                    )
                } catch (error: Throwable) {
                    markPlayQueueDispatched(generation)
                    Log.e(TAG, "Unable to connect MediaController", error)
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
            mainExecutor,
        )
    }

    /**
     * 「播放全部 / 随机播放」按钮的入口。以前 UI 侧写的是
     * `songs.firstOrNull()?.let { playQueue(...) }`，列表为空时整个点击被吞掉，
     * 用户看不到任何反馈。这里把空列表补成一句提示。
     */
    fun playAll(
        context: Context,
        songs: List<SearchSong>,
        shuffle: Boolean = false,
        heartMode: Boolean = false,
        onFailure: ((Throwable) -> Unit)? = null,
        playlistId: Long? = null,
    ) {
        val queue = if (shuffle) songs.shuffled() else songs
        val first = queue.firstOrNull()
        if (first == null) {
            MeloXPlaybackNotice.show(context.applicationContext, MeloXPlaybackNotice.EMPTY_QUEUE)
            return
        }
        playQueue(
            context = context,
            songs = queue,
            selectedSongId = first.id,
            heartMode = heartMode,
            onFailure = onFailure,
            playlistId = playlistId,
        )
    }

    /**
     * Runs [block] with a connected controller, connecting first if
     * needed. After a cold start the service may already hold a
     * restored queue while no controller has been adopted yet; queue
     * edits must connect and edit that queue instead of replacing it
     * with a single-song playQueue.
     */
    internal fun withController(context: Context, block: (MediaController) -> Unit) {
        withController(context, attempt = 0, block = block)
    }

    private fun withController(
        context: Context,
        attempt: Int,
        block: (MediaController) -> Unit,
    ) {
        // Generation guard: while a playQueue is still connecting/fetching,
        // a queue edit must not land on the old timeline and then be
        // overwritten (or, for insert-on-empty, replace the pending queue
        // with a single song). Wait for dispatch, then edit the new queue.
        // The cap must outlast the slowest dispatch: cloud shuffle does a
        // weapi POST plus an eapi fallback (20 s call timeout each), so
        // the old 30×100 ms cap gave up mid-fetch and the play-next edit
        // landed on the old timeline, then setMediaItems erased it —
        // 「添加到下一首失效」. 600×100 ms = 60 s; dispatch paths now
        // always mark their generation, so this is only a stuck-queue
        // safety net, not the normal path.
        if (isPlayQueuePending() && attempt < 600) {
            mainHandler.postDelayed({ withController(context, attempt + 1, block) }, 100L)
            return
        }
        val generationAtCall = playQueueGeneration.get()
        val existing = activeController
        if (existing != null && existing.isConnected) {
            block(existing)
            return
        }
        val appContext = context.applicationContext
        val token = SessionToken(
            appContext,
            ComponentName(appContext, MeloXPlaybackService::class.java),
        )
        val future = MediaController.Builder(appContext, token).buildAsync()
        future.addListener(
            {
                runCatching {
                    val controller = future.get()
                    adoptController(controller)
                    if (playQueueGeneration.get() != generationAtCall &&
                        isPlayQueuePending()
                    ) {
                        // A newer playQueue started while connecting; re-run
                        // the guard so the edit lands on its queue.
                        withController(context, attempt + 1, block)
                    } else {
                        block(controller)
                    }
                }.onFailure { error ->
                    Log.e(TAG, "Unable to connect MediaController for queue edit", error)
                }
            },
            mainExecutor,
        )
    }

    fun addToQueue(context: Context, song: SearchSong) =
        insertManual(context, song, notice = "已加入队列")

    /**
     * "Play next" appends to the manual next-block (FIFO): the first
     * song queued this way plays first, later ones follow in request
     * order, ahead of the base queue.
     */
    fun playNext(context: Context, song: SearchSong) =
        insertManual(context, song, notice = "已添加到下一首")

    private fun insertManual(context: Context, song: SearchSong, notice: String) {
        val appContext = context.applicationContext
        val quality = com.lladlam.melox.core.audio.MeloXNetworkQualityPolicy
            .effectiveQuality(appContext)
        val providerTrack = song.providerTrack
        if (!MeloXNetworkAvailability.isOnline(appContext) &&
            !OfflinePlayback.isDownloaded(
                appContext,
                providerTrack?.id
                    ?: MusicResourceId(MusicSource.Netease, song.id.toString()),
            )
        ) {
            MeloXPlaybackNotice.show(appContext, MeloXPlaybackNotice.OFFLINE_NO_DOWNLOADS)
            return
        }
        withController(appContext) { controller ->
            if (controller.mediaItemCount == 0) {
                // Nothing restored/playing: a single-song queue is right.
                playQueue(appContext, listOf(song), song.id)
                return@withController
            }
            prioritizeManualQueue(controller)
            val origins = List(controller.mediaItemCount) { index ->
                controller.getMediaItemAt(index).queueOrigin()
            }
            val insertion = MeloXPlaybackModePreferences.manualBlockInsertionIndex(
                queueOrigins = origins,
                currentIndex = controller.currentMediaItemIndex,
                manualOrigin = QUEUE_ORIGIN_MANUAL,
            )
            val item = if (providerTrack != null) {
                ProviderPlaybackCommands.mediaItemFor(
                    track = providerTrack,
                    neteaseQuality = quality,
                    queueOrigin = QUEUE_ORIGIN_MANUAL,
                )
            } else {
                song.toMediaItem(
                    quality,
                    QUEUE_ORIGIN_MANUAL,
                    QUEUE_ORIGINAL_INDEX_UNSET,
                    MeloXDownloadStore.get(appContext).localArtworkUri(song.id),
                )
            }
            controller.addMediaItem(insertion, item)
            // Zero feedback made a successful insert indistinguishable
            // from a dead click (the menu just closes); confirm it.
            // Notice is throttled, so rapid multi-adds don't spam.
            MeloXPlaybackNotice.show(appContext, notice)
        }
    }

    // ---------------------------------------------------------- queue editing

    /** Deletes one queue occurrence by entry id. Returns false if absent. */
    fun deleteQueueEntry(player: Player, entryId: String): Boolean {
        val index = (0 until player.mediaItemCount).firstOrNull { candidate ->
            player.getMediaItemAt(candidate).mediaMetadata.extras
                ?.getString(QUEUE_ENTRY_ID_KEY) == entryId
        } ?: return false
        return deleteQueueItem(player, index)
    }

    fun deleteQueueItem(player: Player, index: Int): Boolean {
        if (index !in 0 until player.mediaItemCount) return false
        val item = player.getMediaItemAt(index)
        MeloXSmartQueueBuilder.removeCandidate(
            mediaId = item.mediaId,
            entryKey = item.mediaMetadata.extras?.getString(QUEUE_ENTRY_ID_KEY),
        )
        player.removeMediaItem(index)
        return true
    }

    /**
     * Clears the queue. With [keepCurrent] the playing item stays (and
     * keeps playing); otherwise everything goes and playback stops.
     */
    fun clearQueue(player: Player, keepCurrent: Boolean = true) {
        val count = player.mediaItemCount
        if (count == 0) return
        MeloXSmartQueueBuilder.reset()
        if (!keepCurrent) {
            player.clearMediaItems()
            return
        }
        val current = player.currentMediaItemIndex
        if (current !in 0 until count) {
            player.clearMediaItems()
            return
        }
        if (current + 1 < count) player.removeMediaItems(current + 1, count)
        if (current > 0) player.removeMediaItems(0, current)
    }

    /** UI entry: delete one occurrence from the live (or restored) queue. */
    fun removeFromQueue(context: Context, entryId: String) {
        withController(context) { controller -> deleteQueueEntry(controller, entryId) }
    }

    /** UI entry: clear the live (or restored) queue and its archive. */
    fun clearQueue(context: Context, keepCurrent: Boolean = true) {
        withController(context) { controller ->
            // Empty live queue (restore not landed / dispatch pending):
            // clearing must not wipe the archive or kill the pending queue.
            if (controller.mediaItemCount == 0) return@withController
            clearQueue(controller, keepCurrent)
            if (!keepCurrent) MeloXPlaybackQueueStore.clear(context)
        }
    }

    /**
     * Trims endless/autoplay growth: drops history older than
     * [keepBehind] items before the current one. Returns items removed.
     * Call before appending recommendations (with
     * [MeloXPlaybackModePreferences.endlessAdditionAllowance]).
     */
    fun trimEndlessHistory(
        player: Player,
        keepBehind: Int = MeloXPlaybackModePreferences.ENDLESS_KEEP_BEHIND,
    ): Int {
        val current = player.currentMediaItemIndex
        if (current <= keepBehind) return 0
        val removeCount = current - keepBehind
        player.removeMediaItems(0, removeCount)
        return removeCount
    }

    // ---------------------------------------------------------- manual seek

    /**
     * Manual next that actually moves under repeat-one (Media3's
     * seekToNextMediaItem restarts the same track there). Wraps at the
     * end when the queue has more than one item; a single-item queue
     * restarts. Repeat mode itself is left untouched.
     */
    fun seekToNextManual(player: Player): Boolean {
        val count = player.mediaItemCount
        if (count == 0) return false
        ignoreExternalShuffle(player)
        if (player.repeatMode != Player.REPEAT_MODE_ONE) {
            if (player.hasNextMediaItem()) {
                player.seekToNextMediaItem()
                return true
            }
            return false
        }
        val current = player.currentMediaItemIndex.coerceIn(0, count - 1)
        val target = if (count == 1) current else (current + 1) % count
        seekManualTo(player, target)
        return true
    }

    /** Manual previous; mirror of [seekToNextManual] under repeat-one. */
    fun seekToPreviousManual(player: Player): Boolean {
        val count = player.mediaItemCount
        if (count == 0) return false
        ignoreExternalShuffle(player)
        if (player.repeatMode != Player.REPEAT_MODE_ONE) {
            if (player.hasPreviousMediaItem()) {
                player.seekToPreviousMediaItem()
                return true
            }
            player.seekTo(0L)
            return true
        }
        val current = player.currentMediaItemIndex.coerceIn(0, count - 1)
        val target = if (count == 1) current else (current - 1 + count) % count
        seekManualTo(player, target)
        return true
    }

    private fun seekManualTo(player: Player, target: Int) {
        val wasPlaying = player.playWhenReady
        player.seekToDefaultPosition(target)
        if (player.playbackState == Player.STATE_IDLE ||
            player.playbackState == Player.STATE_ENDED
        ) {
            player.prepare()
        }
        if (wasPlaying) player.play()
    }

    fun seekToNextManual(context: Context) {
        withController(context) { seekToNextManual(it) }
    }

    fun seekToPreviousManual(context: Context) {
        withController(context) { seekToPreviousManual(it) }
    }

    /**
     * Shuffle is an explicit timeline order in this app; Media3's own
     * shuffle flag (which external controllers can flip) must never
     * fight it. Returns true if external shuffle was found and cleared.
     */
    fun ignoreExternalShuffle(player: Player): Boolean {
        if (!player.shuffleModeEnabled) return false
        player.shuffleModeEnabled = false
        return true
    }

    /**
     * Reshuffles the future timeline after explicit-shuffle playback
     * wraps from the last item to the first, so each cycle is a fresh
     * order. Manual next-block items keep their FIFO positions; the
     * track that just finished the previous cycle is not placed first.
     * Returns true if a reshuffle was applied. Wire from the service's
     * media-item-transition handler on wrap (index last -> 0, AUTO).
     */
    fun reshuffleOnWrap(context: Context, player: Player): Boolean {
        val count = player.mediaItemCount
        if (count <= 2) return false
        val currentIndex = player.currentMediaItemIndex
        if (currentIndex !in 0 until count) return false
        val currentEntryId = player.currentMediaItem?.mediaMetadata?.extras
            ?.getString(QUEUE_ENTRY_ID_KEY)
        if (!MeloXPlaybackModePreferences.onShuffleWrap(context, currentEntryId)) {
            return false
        }
        ignoreExternalShuffle(player)
        val items = List(count) { player.getMediaItemAt(it) }
        val future = items.drop(currentIndex + 1)
        val manual = future.filter { it.queueOrigin() == QUEUE_ORIGIN_MANUAL }
        val base = future.filter { it.queueOrigin() != QUEUE_ORIGIN_MANUAL }
        if (base.size <= 1) return false
        var shuffled = base.shuffled()
        // Avoid the previous cycle's last track coming straight back:
        // it is the item right before the wrapped-to current item in
        // the old order when current is index 0.
        val previousLast = items.getOrNull(currentIndex - 1)
            ?: items.lastOrNull()?.takeIf { currentIndex == 0 }
        if (previousLast != null && shuffled.firstOrNull() === previousLast &&
            shuffled.size > 1
        ) {
            shuffled = shuffled.drop(1) + shuffled.first()
        }
        reorderFutureInPlace(player, manual + shuffled)
        return true
    }

    fun changeQuality(context: Context, quality: MusicQuality) {
        applyQuality(context, quality, persist = true)
    }

    /** Network policy changes the effective tier without overwriting the user's saved default. */
    internal fun applyNetworkQuality(context: Context, quality: MusicQuality) {
        applyQuality(context, quality, persist = false)
    }

    private fun applyQuality(context: Context, quality: MusicQuality, persist: Boolean) {
        val appContext = context.applicationContext
        if (persist) MusicQualityPreferences.write(appContext, quality)
        // The saved default and the network-aware preset stay separate: while
        // the policy is on, the effective tier comes from the Wi-Fi/mobile
        // preset, not from the default the user just changed.
        val effective = if (persist && MeloXNetworkQualityPolicy.isEnabled(appContext)) {
            MeloXNetworkQualityPolicy.effectiveQuality(appContext)
        } else {
            quality
        }
        MusicQualityRuntime.selected = effective
        MusicQualityRuntime.clear()
        CrossProviderPlaybackRuntime.clear()

        val controller = activeController ?: return
        val currentIndex = controller.currentMediaItemIndex.coerceAtLeast(0)
        val currentPosition = controller.currentPosition.coerceAtLeast(0L)
        val shouldResume = controller.playWhenReady
        val tier = effective.toCommonTier()
        val items = List(controller.mediaItemCount) { index ->
            val item = controller.getMediaItemAt(index)
            val uri = item.localConfiguration?.uri
            val songId = item.mediaId.toLongOrNull()
            when {
                // Provider items carry qualityTier in the URI; leaving them
                // untouched meant a quality switch silently kept the old
                // tier for every non-NetEase track in the queue.
                uri?.scheme == "melox" && uri.host == "track" -> {
                    val updated = uri.buildUpon().clearQuery().apply {
                        uri.queryParameterNames.forEach { name ->
                            if (name != "qualityTier" && name != "quality") {
                                uri.getQueryParameters(name).forEach { value ->
                                    appendQueryParameter(name, value)
                                }
                            }
                        }
                        appendQueryParameter("qualityTier", tier.name)
                    }.build()
                    item.buildUpon().setUri(updated).build()
                }
                songId != null && uri?.scheme == "melox" -> item.buildUpon()
                    .setUri(
                        NeteasePlaybackResolver.uriForSong(
                            songId = songId,
                            quality = effective,
                            // Extras carry the real title/artist; metadata
                            // title/artist may currently hold system-lyric
                            // lines, and rebuilding the URI from those made
                            // fallback search for the lyric text.
                            title = item.mediaMetadata.extras
                                ?.getString(PlaybackTrackIdentity.TitleExtra)
                                ?: item.mediaMetadata.title?.toString(),
                            artist = item.mediaMetadata.extras
                                ?.getString(PlaybackTrackIdentity.ArtistExtra)
                                ?: item.mediaMetadata.artist?.toString(),
                            durationMs = item.mediaMetadata.extras
                                ?.getLong(PlaybackTrackIdentity.DurationMsExtra, 0L),
                        ),
                    )
                    .build()
                // Local/downloaded/direct items keep their bytes.
                else -> item
            }
        }
        if (items.isEmpty()) return
        controller.setMediaItems(items, currentIndex.coerceIn(0, items.lastIndex), currentPosition)
        controller.prepare()
        if (shouldResume) controller.play()
    }

    /**
     * Shuffle is represented by the real future timeline. We move existing items
     * instead of rebuilding the player, so the currently playing decoder/position
     * stays untouched. Manual queue items always remain before base items.
     */
    fun setExplicitShuffle(context: Context, player: Player, enabled: Boolean) {
        val count = player.mediaItemCount
        if (count <= 0 || player.currentMediaItemIndex !in 0 until count) {
            MeloXPlaybackModePreferences.setShuffle(context, enabled)
            player.shuffleModeEnabled = false
            return
        }
        val currentIndex = player.currentMediaItemIndex
        val items = List(count) { player.getMediaItemAt(it) }
        val future = items.drop(currentIndex + 1)
        val manual = future.filter { it.queueOrigin() == QUEUE_ORIGIN_MANUAL }
        val base = future.filter { it.queueOrigin() != QUEUE_ORIGIN_MANUAL }
        val orderedBase = if (enabled) {
            base.shuffled()
        } else {
            // Restore the original playlist order. Items without an
            // original index (endless/manual additions) keep their
            // insertion sequence after the original items instead of
            // collapsing into mediaId order.
            base.sortedWith(
                compareBy<MediaItem> { item ->
                    item.mediaMetadata.extras
                        ?.getInt(QUEUE_ORIGINAL_INDEX_KEY, QUEUE_ORIGINAL_INDEX_UNSET)
                        ?.takeIf { it >= 0 } ?: Int.MAX_VALUE
                }.thenBy { item ->
                    item.mediaMetadata.extras?.getLong(QUEUE_SEQUENCE_KEY, Long.MAX_VALUE)
                        ?: Long.MAX_VALUE
                }.thenBy { it.mediaId },
            )
        }
        reorderFutureInPlace(player, manual + orderedBase)
        player.shuffleModeEnabled = false
        MeloXPlaybackModePreferences.clearShuffleWrapState()
        MeloXPlaybackModePreferences.setShuffle(context, enabled)
        // 云端随机：本地顺序先落地（即时反馈），服务端随机回来后再覆盖未来部分。
        if (enabled) requestCloudShuffle(context, player) else cloudShuffleGeneration++
    }

    /**
     * Applies NetEase server-side shuffle to the current playlist queue. Any
     * failure keeps the local shuffle that was just applied.
     */
    private fun requestCloudShuffle(appContext: Context, player: Player) {
        if (!MeloXSettingsPreferences.boolean(appContext, "playback_cloud_shuffle", true)) return
        val playlistId = player.currentMediaItem
            ?.mediaMetadata?.extras
            ?.getLong(PLAYLIST_ID_KEY, -1L)
            ?.takeIf { it > 0L } ?: return
        val seedSongId = player.currentMediaItem?.mediaId?.toLongOrNull()?.takeIf { it > 0L } ?: return
        val generation = ++cloudShuffleGeneration
        cloudShuffleScope.launch {
            val serverOrder = runCatching {
                com.lladlam.melox.core.library.NeteaseLibraryClient(
                    cookieProvider = { com.lladlam.melox.core.account.NeteaseSessionStore.readCookie(appContext) },
                ).randomPlaylistIds(playlistId, seedSongId)
            }.getOrNull()
            if (serverOrder == null || generation != cloudShuffleGeneration) return@launch
            mainHandler.post {
                if (generation != cloudShuffleGeneration ||
                    !MeloXSettingsPreferences.boolean(appContext, "playback_cloud_shuffle", true)
                ) return@post
                if (player.currentMediaItem?.mediaMetadata?.extras?.getLong(PLAYLIST_ID_KEY, -1L) != playlistId) return@post
                val currentIndex = player.currentMediaItemIndex
                val count = player.mediaItemCount
                if (currentIndex !in 0 until count) return@post
                val items = List(count) { player.getMediaItemAt(it) }
                val manual = items.drop(currentIndex + 1).filter {
                    it.mediaMetadata.extras?.getString(QUEUE_ORIGIN_KEY) == QUEUE_ORIGIN_MANUAL
                }
                val base = items.drop(currentIndex + 1).filter {
                    it.mediaMetadata.extras?.getString(QUEUE_ORIGIN_KEY) != QUEUE_ORIGIN_MANUAL
                }
                reorderFutureInPlace(player, manual + orderByServerIds(base, serverOrder))
                Log.d(TAG, "Applied cloud shuffle for playlist=$playlistId, order=${serverOrder.size}")
            }
        }
    }

    fun prioritizeManualQueue(player: Player) {
        ignoreExternalShuffle(player)
        val currentIndex = player.currentMediaItemIndex
        if (currentIndex !in 0 until player.mediaItemCount) return
        val items = List(player.mediaItemCount) { player.getMediaItemAt(it) }
        val future = items.drop(currentIndex + 1)
        val manual = future.filter { it.queueOrigin() == QUEUE_ORIGIN_MANUAL }
        val base = future.filter { it.queueOrigin() != QUEUE_ORIGIN_MANUAL }
        if (manual.isEmpty()) return
        reorderFutureInPlace(player, manual + base)
    }

    internal fun releaseIfNotActive(controller: MediaController) {
        if (controller !== activeController) controller.release()
    }

    internal fun adoptController(controller: MediaController) {
        activeController?.takeIf { it !== controller }?.release()
        activeController = controller
    }

    internal fun mediaItemFor(
        song: SearchSong,
        quality: MusicQuality = MusicQualityRuntime.selected,
        queueOrigin: String = QUEUE_ORIGIN_BASE,
        originalIndex: Int = QUEUE_ORIGINAL_INDEX_UNSET,
        artworkOverride: Uri? = null,
        heartMode: Boolean = MeloXPlaybackModeRuntime.heartModeActive,
        playlistId: Long? = null,
    ): MediaItem = song.providerTrack?.let { track ->
        ProviderPlaybackCommands.mediaItemFor(
            track = track,
            neteaseQuality = quality,
            queueOrigin = queueOrigin,
            originalIndex = originalIndex,
            heartMode = heartMode,
            playlistId = playlistId,
        )
    } ?: song.toMediaItem(
        quality, queueOrigin, originalIndex, artworkOverride, heartMode, playlistId,
    )

    /** Server-order ranking with a local-shuffle fallback for ids it did not return. */
    private fun orderByServerIds(items: List<MediaItem>, order: List<Long>): List<MediaItem> {
        val rank = order.withIndex().associate { (index, id) -> id to index }
        val matched = items.filter { (it.mediaId.toLongOrNull() ?: -1L) in rank }
            .sortedBy { rank[it.mediaId.toLongOrNull()] ?: Int.MAX_VALUE }
        val missing = items.filterNot { (it.mediaId.toLongOrNull() ?: -1L) in rank }.shuffled()
        return matched + missing
    }

    private fun reorderFutureInPlace(player: Player, desiredFuture: List<MediaItem>) {
        val start = player.currentMediaItemIndex + 1
        if (start < 0 || desiredFuture.isEmpty()) return
        val count = player.mediaItemCount
        val current = List(count) { player.getMediaItemAt(it) }
        // 快路径：目标顺序已与当前一致 -> 无操作，零扰动。
        if (desiredFuture.size == count - start &&
            (start until count).all { current[it] === desiredFuture[it - start] }
        ) {
            return
        }
        // 快路径：目标顺序覆盖整个未来区间 -> 一条批量 replaceMediaItems 命令
        //（单次时间线更新）替代至多 N 条 moveMediaItem——后者每条都是一次
        // O(N) 更新 + 事件派发，累计 O(N²) 命令风暴（随机/循环连点卡顿根因）。
        if (desiredFuture.size == count - start) {
            player.replaceMediaItems(start, count, desiredFuture)
            return
        }
        // 部分区间兜底：按模拟出的目标顺序逐条 move。
        val simulated = MutableList(count) { player.getMediaItemAt(it) }
        desiredFuture.forEachIndexed { offset, wanted ->
            val target = start + offset
            if (target !in simulated.indices) return@forEachIndexed
            val from = (target until simulated.size).firstOrNull { simulated[it] === wanted }
                ?: (target until simulated.size).firstOrNull { simulated[it] == wanted }
                ?: return@forEachIndexed
            if (from != target) {
                player.moveMediaItem(from, target)
                val moved = simulated.removeAt(from)
                simulated.add(target, moved)
            }
        }
    }

    private fun MediaItem.queueOrigin(): String =
        mediaMetadata.extras?.getString(QUEUE_ORIGIN_KEY) ?: QUEUE_ORIGIN_BASE

    private fun SearchSong.toMediaItem(
        quality: MusicQuality,
        queueOrigin: String,
        originalIndex: Int = QUEUE_ORIGINAL_INDEX_UNSET,
        artworkOverride: Uri? = null,
        heartMode: Boolean = MeloXPlaybackModeRuntime.heartModeActive,
        playlistId: Long? = null,
    ): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(name)
            .setArtist(artists)
            .setAlbumTitle(album)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setExtras(
                Bundle().apply {
                    putString(QUEUE_ORIGIN_KEY, queueOrigin)
                    putInt(QUEUE_ORIGINAL_INDEX_KEY, originalIndex)
                    putString(QUEUE_ENTRY_ID_KEY, UUID.randomUUID().toString())
                    putLong(QUEUE_SEQUENCE_KEY, nextQueueSequence())
                    putBoolean(HEART_MODE_KEY, heartMode)
                    // Originals survive the system-lyrics metadata swap
                    // and queue persistence (never persist a lyric line
                    // as the track title).
                    putString(PlaybackTrackIdentity.TitleExtra, name)
                    putString(PlaybackTrackIdentity.ArtistExtra, artists)
                    putString(PlaybackTrackIdentity.AlbumExtra, album)
                    artworkUrl?.takeIf(String::isNotBlank)?.let {
                        putString(PlaybackTrackIdentity.ArtworkExtra, it)
                    }
                    putLong(PlaybackTrackIdentity.DurationMsExtra, durationMs.coerceAtLeast(0L))
                    putBoolean(PlaybackTrackIdentity.IsFavoriteExtra, false)
                    playlistId?.let { putLong(PLAYLIST_ID_KEY, it) }
                },
            )
            .apply {
                artworkOverride?.let(::setArtworkUri) ?: artworkUrl
                    ?.takeIf(String::isNotBlank)
                    ?.let { setArtworkUri(Uri.parse(it)) }
            }
            .build()

        return MediaItem.Builder()
            .setMediaId(id.toString())
            .setUri(
                NeteasePlaybackResolver.uriForSong(
                    songId = id,
                    quality = quality,
                    title = name,
                    artist = artists,
                    durationMs = durationMs,
                ),
            )
            .setMediaMetadata(metadata)
            .build()
    }
}
