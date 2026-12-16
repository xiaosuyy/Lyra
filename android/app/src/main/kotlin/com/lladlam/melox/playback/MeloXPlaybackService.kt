package com.lladlam.melox.playback

import android.app.PendingIntent
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.content.pm.ServiceInfo
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultLoadControl
import android.net.wifi.WifiManager
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import com.lladlam.melox.R
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import androidx.core.app.NotificationCompat
import com.lladlam.melox.MainActivity
import com.lladlam.melox.MeloXAppVisibility
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.lan.MeloXCastAudioProcessor
import com.lladlam.melox.lan.MeloXCastAudioTap
import com.lladlam.melox.lan.MeloXLanCastFormat
import com.lladlam.melox.lan.MeloXLanCastHandshake
import com.lladlam.melox.lan.MeloXLanCastReceiver
import com.lladlam.melox.lan.MeloXLanHost
import com.lladlam.melox.lan.MeloXLanPlayback
import com.lladlam.melox.lan.MeloXLanRelayDataSource
import com.lladlam.melox.lan.MeloXLanRuntime
import com.lladlam.melox.lan.MeloXLanTrack
import com.lladlam.melox.core.audio.MeloXPlaybackUnavailableException
import com.lladlam.melox.core.audio.MusicQualityPreferences
import com.lladlam.melox.core.audio.MusicQuality
import com.lladlam.melox.core.download.MeloXDownloadStore
import com.lladlam.melox.core.download.MeloXProviderDownloadStore
import com.lladlam.melox.core.download.OfflinePlayback
import com.lladlam.melox.ui.player.lyricAdvanceMsForMediaId
import com.lladlam.melox.core.library.NeteaseLibraryClient
import com.lladlam.melox.core.network.NeteaseMusicOperationsClient
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.network.MeloXNetworkAvailability
import com.lladlam.melox.core.network.NeteaseSearchClient
import com.lladlam.melox.ui.player.MeloXProviderLyricsLoader
import com.lladlam.melox.core.lyrics.LyricsDocument
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import com.lladlam.melox.core.music.model.TrackAvailability
import com.lladlam.melox.core.music.provider.FavoriteCapability
import com.lladlam.melox.core.music.provider.MeloXMusicProviders
import com.lladlam.melox.core.music.provider.MeloXUnifiedFavorites
import com.lladlam.melox.core.music.provider.PlaylistCapability
import com.lladlam.melox.core.music.provider.UserLibraryCapability
import com.lladlam.melox.platform.xiaomi.HyperOsFocusBridge
import com.lladlam.melox.platform.vivo.VivoAtomicIslandBridge
import com.lladlam.melox.ui.settings.MeloXSettingsPreferences
import com.lladlam.melox.ui.settings.MeloXSettingsRuntime
import com.lladlam.melox.ui.settings.MeloXSystemLyricTitleMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

@OptIn(UnstableApi::class)
class MeloXPlaybackService : MediaSessionService(), MeloXLanHost {
    private var player: ExoPlayer? = null
    private var incomingPlayer: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private lateinit var mediaSourceFactory: DefaultMediaSourceFactory
    private lateinit var mediaPrefetcher: MeloXMediaPrefetcher
    private lateinit var downloadStore: MeloXDownloadStore
    private lateinit var providerDownloadStore: MeloXProviderDownloadStore
    private lateinit var playbackResolver: NeteasePlaybackResolver
    private lateinit var autoMixAnalyzer: MeloXAutoMixAudioAnalyzer
    private lateinit var equalizerController: MeloXEqualizerController
    private lateinit var playbackHistoryReporter: MeloXPlaybackHistoryReporter
    private var historySongId: Long? = null
    /** Media id of the open reporter session (any source, not just NetEase). */
    private var historyMediaId: String? = null
    private var lastReporterProgressMs = 0L
    /**
     * 已经**真正出过声**并被记进历史/自动缓存计数的曲目。
     *
     * ⚠ 播放历史不能再在 `onMediaItemTransition` 里记（2026-09-28 修）：
     *   切到一首无音源的 VIP 歌时 transition 照样触发，于是「播过」被写进历史，
     *   而这首歌连一个字节的音频都没出来。改成进 `STATE_READY` 且真的在播时才落库。
     */
    private var startedMediaId: String? = null
    /** 连续跳过「无音源」曲目的次数，用来防止整队都无音源时无限打转。 */
    private var unavailableSkipStreak = 0
    /** 离线时连续因播放错误跳到下一首已下载曲目的次数，防损坏文件 error→skip 死循环。 */
    private var offlineErrorSkipStreak = 0
    /**
     * 冷启动恢复队列后、用户尚未主动播放前为 true：恢复过程中的错误跳歌只定位不
     * 起播，避免进程重启后无故出声。用户第一次主动 play 时清除。
     */
    private var suppressAutoplayAfterRestore = false
    private val listenedTimeTracker = MeloXListenedTimeTracker()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private var recommendationJob: Job? = null
    private var recommendationSeed: String? = null
    private var recommendationRetrySeed: String? = null
    private var recommendationRetryAfterRealtimeMs = 0L
    private var systemLyricsJob: Job? = null
    private var systemLyricsMediaId: String? = null
    private var systemLyricsDocument: LyricsDocument? = null
    private var systemLyricsOriginalMetadata: MediaMetadata? = null
    private var systemLyricsLastIndex = Int.MIN_VALUE
    private var systemLyricsLastDispatchRealtimeMs = 0L
    private var systemLyricsLastPlaying = false
    private val lyricsNotificationArtwork = LyricsNotificationArtwork()
    /** 防止高频切歌引发 ExoPlayer 状态混乱的防抖时间戳（单位：毫秒） */
    private var lastSkipRealtimeMs = 0L

    private var notificationLeftAction = MeloXNotificationAction.PlayMode
    private var notificationRightAction = MeloXNotificationAction.Favorite
    private var notificationButtons: List<CommandButton> = emptyList()

    @Volatile private var lanPlayback = MeloXLanPlayback()
    @Volatile private var lanQueue: List<MeloXLanTrack> = emptyList()
    private var lanBarrier = false
    private var lanPreparing = false
    private var lanCommit: Runnable? = null
    private var lanCastReceiver: MeloXLanCastReceiver? = null
    private var lanTogetherSharesDevice = false
    private var lanTogetherLastSeekAtMs = 0L
    @Volatile private var screenInteractive = true
    private var audioOffloadAllowed: Boolean? = null
    private var screenStateReceiverRegistered = false
    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenInteractive = false
                    superLyricPublisher?.pauseForScreenOff()
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    val wasOff = !screenInteractive
                    screenInteractive = true
                    if (wasOff) {
                        handler.removeCallbacks(modeMonitor)
                        handler.post(modeMonitor)
                        superLyricPublisher?.syncPlayback()
                    }
                }
            }
        }
    }
    private val lanStateRunnable = object : Runnable {
        override fun run() {
            val lanActive = MeloXLanRuntime.isCasting() ||
                MeloXLanRuntime.isHostingTogether() ||
                MeloXLanRuntime.isGuestTogether() ||
                com.lladlam.melox.dlna.DlnaSession.active
            if (lanActive || screenInteractive) {
                player?.let {
                    lanPlayback = buildLanPlayback(it)
                }
                if (lanActive) {
                    MeloXLanRuntime.onPlaybackUpdated()
                }
            }
            // Reporter progress ~1/s even with the screen off (this
            // runnable keeps ticking; modeMonitor does not), so the
            // threshold/stats fire during background playback too.
            player?.let { feedReporterProgress(it) }
            val nextDelayMs = when {
                lanActive -> 100L
                screenInteractive -> 500L
                else -> IDLE_MONITOR_INTERVAL_MS
            }
            handler.postDelayed(this, nextDelayMs)
        }
    }

    private var colorOsLyricsPublisher: ColorOsLyricsPublisher? = null
    private var superLyricPublisher: SuperLyricPublisher? = null
    private var systemLyricHasTranslation = false
    private var systemLyricsSessionGeneration = 0L
    private var updatingSystemLyricsMetadata = false
    private var mixAnalysisJob: Job? = null
    private var mixAnalysisSourceId: String? = null
    private var analyzedMixPlan: MeloXAutoMixPlan? = null
    private var preparedMixSourceId: String? = null
    private var preparedMixTargetId: String? = null
    private var autoMixRetrySourceId: String? = null
    private var autoMixRetryAfterRealtimeMs = 0L
    private var mixStartedAt = 0L
    private var mixDurationMs = 0L
    private var mixBaseVolume = 1f
    private var mixOutgoingStartPositionMs = 0L
    private var mixIncomingStartPositionMs = 0L
    private var mixLastProgress = 0.0
    private var mixSessionOnIncoming = false
    private var cancellingMix = false
    private val autoMixStateLock = Any()
    private var playlistAnalysisJob: Job? = null
    private var analysisForegroundStarted = false
    private var backgroundAnalysisJob: Job? = null
    private var backgroundAnalysisScheduledId: String? = null
    private var smartQueueJob: Job? = null
    private var prefetchJob: Job? = null
    private var notificationArtworkRevision = 0
    private val notificationArtworkRefresh = Runnable {
        if (notificationArtworkRevision <= 0) return@Runnable
        lyricsNotificationSource?.let { (line, next, metadata) ->
            postLyricsNotification(line, next, metadata)
        }
    }
    @Volatile private var lyricsNotificationSource: Triple<String, String, MediaMetadata>? = null
    private var smartQueueJobGeneration = 0L
    private var smartQueueSourceId: String? = null
    private var smartQueueGeneration = -1L
    private var mixSettings = MeloXAutoMixSettings()
    private var cachedAutoMixSettings = MeloXAutoMixSettings()
    private var cachedAutoMixSettingsAt = 0L
    private var mixPlan = MeloXAutoMixPlan(0L, 0L)
    private val mixEqualizerEnvelope = MeloXAutoMixEqualizerEnvelope()
    private var lastMaintenanceRealtimeMs = 0L
    private var lastQueuePositionPersistRealtimeMs = 0L
    private var appliedAudioFocusPolicy: Boolean? = null
    private val errorAttempts = mutableMapOf<String, Int>()
    private var bufferingSinceMs = 0L
    private var bufferingWatchdogItemId: String? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var lastSetOutgoingVolume = -1f
    private var lastSetIncomingVolume = -1f
    private var preparedIncomingSeekMs = -1L
    private var sleepEndTrackMediaId: String? = null
    /** Occurrence identity of the last transitioned-to item (sleep target). */
    private var lastKnownEntryId: String? = null
    private var lastKnownMediaId: String? = null
    /** Sleep deadline hit mid-crossfade: stop at handover, not mid-fade. */
    private var pendingSleepStopAfterHandover = false
    /** Guards crossfade-handover side effects to exactly once per mix. */
    private var lastHandoverSideEffectsKey: String? = null
    /** Buffering-watchdog re-prepares per occurrence (bounded). */
    private val watchdogAttempts = mutableMapOf<String, Int>()
    private var watchdogReadyEntryId: String? = null
    /** Prefetch deferred by the buffer-level gate, retried by the monitor. */
    private var pendingPrefetchEntryId: String? = null
    /** Last persisted queue structure; metadata-only edits skip persist. */
    private var lastPersistedQueueSignature: String? = null
    private var lastAccountFingerprint: String? = null
    private var localTakeoverSeenGeneration = 0L
    private var togetherActive = false
    private var savedPreTogetherQueue: Triple<List<MediaItem>, Int, Long>? = null
    private var savedPreTogetherRepeatMode = Player.REPEAT_MODE_OFF

    private val audioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    private val playerListener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            val active = player
            // 设置 → 播放：无音频源时是否自动跳到下一首（默认开）。
            val skipUnavailable = MeloXSettingsPreferences.boolean(this@MeloXPlaybackService, "playback_skip_unavailable", true)
            if (active != null && skipUnavailable && !MeloXNetworkAvailability.isOnline(this@MeloXPlaybackService)) {
                // 与在线无音源路径同一上限：连续跳满一圈还没播起来就停，
                // 否则损坏的已下载曲目会 error → skip → error 无限循环烧电。
                val downloadedInQueue = (0 until active.mediaItemCount).count { index ->
                    OfflinePlayback.isPlayableOffline(
                        this@MeloXPlaybackService, active.getMediaItemAt(index),
                    )
                }
                if (offlineErrorSkipStreak >= downloadedInQueue.coerceAtLeast(1)) {
                    Log.w(TAG, "Skipped $offlineErrorSkipStreak downloaded items in a row offline; stop to avoid a loop")
                    offlineErrorSkipStreak = 0
                    active.pause()
                    MeloXPlaybackNotice.show(
                        this@MeloXPlaybackService,
                        "离线可播放的已下载歌曲均播放失败，已停止",
                    )
                    return
                }
                if (skipToNextDownloaded(active)) {
                    offlineErrorSkipStreak++
                    Log.i(TAG, "Offline playback skipped unavailable item after player error")
                    return
                }
            }
            Log.e(TAG, "Playback failed: code=${error.errorCodeName}, message=${error.message}", error)
            if (active != null && handleClassifiedPlaybackError(active, error)) return
            // ── 无音源（VIP / 会员 / 版权 / 地区 / 拿不到链接）────────────────
            // ⚠ 旧行为：**在线时什么都不做**，播放器就此卡在 STATE_IDLE + 错误态。
            //   于是迷你栏滑过去后，`MeloXIOSMiniPlayer` 的 1.5s 兜底把内容弹回原来
            //   那首 ⇒ 用户看到「怎么滑，一段时间后都会变回原来的歌曲」；而
            //   `onMediaItemTransition` 早就把这首没出声的歌写进了历史/推荐记录。
            //   这类错误**重试没有意义**（再试一万次也没有链接），正确做法是向前跳过。
            if (active == null || !isUnavailableSourceError(error)) {
                // 非音源类失败（网络抖动 / 解析超时 / 解码失败）以前同样是静默的，
                // 用户点完歌看不到任何动静。这里给一句兜底提示。
                MeloXPlaybackNotice.show(
                    this@MeloXPlaybackService,
                    MeloXPlaybackNotice.describe(
                        error,
                        offline = !MeloXNetworkAvailability.isOnline(this@MeloXPlaybackService),
                    ),
                )
                return
            }
            val title = active.currentMediaItem?.mediaMetadata?.title?.toString().orEmpty()
            val skipped = skipUnavailable && skipForwardFromUnavailable(active)
            Log.i(TAG, "Unavailable source: ${error.message}, skipped=$skipped")
            // 跳不过去（单曲循环 / 整队都无音源）时也必须出声，否则又是零反馈。
            // Keep the specific provider reason (e.g. Qishui spade-encrypted
            // audio) instead of collapsing it to a generic no-source toast.
            val reason = MeloXPlaybackNotice.specificReason(error)
            val message = when {
                reason != null && title.isNotBlank() ->
                    "《$title》$reason" + if (skipped) "，已跳过" else ""
                reason != null -> reason + if (skipped) "，已跳过" else ""
                title.isBlank() -> if (skipped) "当前歌曲暂无可播放音源，已跳过" else "当前歌曲暂无可播放音源"
                skipped -> "《$title》暂无可播放音源，已跳过"
                else -> "《$title》暂无可播放音源"
            }
            MeloXPlaybackNotice.show(this@MeloXPlaybackService, message)
        }

        override fun onEvents(player: Player, events: Player.Events) {
            lanPlayback = buildLanPlayback(player)
            if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                lanQueue = readLanQueue(player)
            }
            MeloXLanRuntime.onPlaybackUpdated()
            if (events.containsAny(
                    Player.EVENT_MEDIA_METADATA_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                )
            ) {
                handler.post { refreshNotificationButtons() }
            }
            // Issue #130: 播放顺序变化时持久化到 SharedPreferences
            if (events.contains(Player.EVENT_REPEAT_MODE_CHANGED)) {
                MeloXPlaybackModePreferences.setRepeatMode(this@MeloXPlaybackService, player.repeatMode)
            }
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) {
                com.lladlam.melox.usb.MeloXUsbAudioSession.onSeek()
            }
            if (!lanPreparing && reason == Player.DISCONTINUITY_REASON_SEEK) MeloXLanRuntime.onTogetherSeek()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // This listener is also attached to AutoMix's standby deck; derive
            // the USB clock state from the deck that currently owns playback
            // so pausing the standby deck cannot freeze the DAC.
            com.lladlam.melox.usb.MeloXUsbAudioSession.onPlaybackChanged(player?.isPlaying == true)
            listenedTimeTracker.onPlayingChanged(SystemClock.elapsedRealtime(), isPlaying)
            // Anchor reporter progress at pause/resume so paused spans
            // are never credited as listening time.
            player?.let { feedReporterProgress(it, force = true) }
            // Mutual exclusion: Media3 audio starting stops any MusicKit
            // (Apple) playback so the two engines never sound together.
            if (player?.isPlaying == true) {
                runCatching {
                    com.lladlam.melox.core.provider.applemusic.AppleMusicSdkBridge.stopPlayback()
                }
            }
            Log.d(TAG, "isPlaying=$isPlaying, ongoing=${isPlaybackOngoing()}")
            // 与 STATE_READY 那条路径互补：无缝切歌（新歌已预加载、不经过 BUFFERING）
            // 时 `onPlaybackStateChanged` 可能根本不触发，这里兜住。
            if (isPlaying) {
                player?.let(::markSongActuallyPlayed)
            } else if (jellyfinReportItemId != null && player?.currentMediaItem != null &&
                PlaybackTrackIdentity.fromMediaItem(player?.currentMediaItem)
                    ?.let { it.sourceId.builtIn == MusicSource.Jellyfin && it.value == jellyfinReportItemId } == true
            ) {
                // Pause: tell Jellyfin the real position + paused state so
                // resume state does not drift with wall-clock estimates.
                player?.let { active ->
                    reportJellyfinPlayback(
                        active.currentMediaItem,
                        active.currentPosition,
                        JellyfinReportEvent.Progress,
                        paused = true,
                    )
                }
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
                // 用户主动播放后，恢复期的防自发起播解除，后续跳歌正常起播。
                suppressAutoplayAfterRestore = false
            }
            if (lanBarrier && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                player?.let { lanPlayback = buildLanPlayback(it) }
                MeloXLanRuntime.onTogetherTrackEnded()
            }
            if (!playWhenReady && !cancellingMix && hasPreparedMix()) {
                Log.i(TAG, "AutoMix cancelled because playback paused: reason=$reason")
                cancelPreparedMix()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val active = player ?: return
            if (playbackState == Player.STATE_READY && active.isPlaying) {
                markSongActuallyPlayed(active)
            }
            if (playbackState == Player.STATE_ENDED) {
                if (jellyfinReportItemId != null) {
                    reportJellyfinPlayback(
                        active.currentMediaItem,
                        active.duration.takeIf { it != C.TIME_UNSET && it > 0L }
                            ?: jellyfinReportPositionMs,
                        JellyfinReportEvent.Stopped,
                    )
                }
                if (lanBarrier) {
                    lanPlayback = buildLanPlayback(active)
                    MeloXLanRuntime.onTogetherTrackEnded()
                    return
                }
                historyMediaId?.let {
                    playbackHistoryReporter.recordEnd(
                        it,
                        elapsedMs = listenedTimeTracker.elapsedMs(
                            SystemClock.elapsedRealtime(),
                            active.duration.takeIf { value -> value != C.TIME_UNSET && value > 0L },
                        ),
                        durationMs = active.duration
                            .takeIf { value -> value != C.TIME_UNSET && value > 0L },
                    )
                }
                historySongId = null
                historyMediaId = null
                listenedTimeTracker.reset(SystemClock.elapsedRealtime(), false)
                if (!MeloXNetworkAvailability.isOnline(this@MeloXPlaybackService)) {
                    if (!skipToNextDownloaded(active)) active.pause()
                    return
                }
                ensureAutoplayRecommendations()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // Jellyfin: previous track stopped at its last known position
            // (repeat of the same item re-reports Started on actual play).
            val reportingJellyfinId = jellyfinReportItemId
            if (reportingJellyfinId != null &&
                PlaybackTrackIdentity.fromMediaItem(mediaItem)
                    ?.let { it.sourceId.builtIn == MusicSource.Jellyfin && it.value == reportingJellyfinId } != true
            ) {
                reportJellyfinPlayback(null, jellyfinReportPositionMs, JellyfinReportEvent.Stopped)
            }
            // Sleep end-of-track + reshuffle-on-wrap bookkeeping. The target
            // is unified by queue-entry occurrence id (UI arm and service
            // enforcement read the same identity); the outgoing occurrence
            // is the one tracked from the previous transition, never
            // "whatever is current now" (that made every track the target).
            run {
                val act = player
                val toEntryId = mediaItem?.let {
                    entryIdOf(it, act?.currentMediaItemIndex ?: -1)
                }
                // Mid-crossfade the outgoing deck reaching its boundary is
                // not a stop point: completeAutoMix applies the sleep stop
                // to the incoming deck at handover instead.
                if (mixStartedAt == 0L) {
                    val sleepAction = MeloXSleepTimer.onTrackTransition(
                        this@MeloXPlaybackService,
                        lastKnownEntryId, lastKnownMediaId,
                        toEntryId, mediaItem?.mediaId, reason,
                    )
                    if (sleepAction == MeloXSleepTimer.EndOfTrackAction.StopNow && act != null) {
                        MeloXSleepTimer.clear(this@MeloXPlaybackService)
                        sleepEndTrackMediaId = null
                        act.pause()
                        restoreSleepFadeVolume(act)
                    }
                }
                lastKnownEntryId = toEntryId
                lastKnownMediaId = mediaItem?.mediaId
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && act != null &&
                    act.repeatMode == Player.REPEAT_MODE_ALL &&
                    act.currentMediaItemIndex == 0 && act.mediaItemCount > 2 &&
                    MeloXPlaybackModePreferences.shuffle(this@MeloXPlaybackService)
                ) {
                    runCatching { PlaybackCommands.reshuffleOnWrap(this@MeloXPlaybackService, act) }
                }
            }
            recommendationSeed = null
            recommendationRetrySeed = null
            recommendationRetryAfterRealtimeMs = 0L
            autoMixRetrySourceId = null
            autoMixRetryAfterRealtimeMs = 0L
            val transitionedId = mediaItem?.mediaId?.toLongOrNull(); val previousHistoryId = historySongId
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT &&
                mediaItem?.mediaId != null && mediaItem.mediaId == historyMediaId
            ) {
                // Repeat-one loop: finalize the finished loop and count
                // the replay as a new play (stats callback re-arms).
                playbackHistoryReporter.onRepeat(mediaItem.mediaId)
                listenedTimeTracker.reset(SystemClock.elapsedRealtime(), player?.isPlaying == true)
            } else if (historyMediaId != null && historyMediaId != mediaItem?.mediaId) {
                // Any source: close the previous reporter session. Below
                // threshold it reports/counts nothing.
                playbackHistoryReporter.recordEnd(
                    historyMediaId!!,
                    elapsedMs = listenedTimeTracker.elapsedMs(SystemClock.elapsedRealtime()),
                )
            }
            if (transitionedId != previousHistoryId || historyMediaId != mediaItem?.mediaId) {
                historySongId = transitionedId
                historyMediaId = mediaItem?.mediaId
                listenedTimeTracker.reset(SystemClock.elapsedRealtime(), player?.isPlaying == true)
                // ⚠ 这里**不再** recordStart / recordPlayback（2026-09-28 修）：
                //   transition 只说明「切过去了」，不说明「出声了」。无音源的歌同样
                //   会走到这里，旧实现于是把它记进了历史与自动缓存计数。
                //   落库推迟到 `onPlaybackStateChanged(STATE_READY)` → `markSongActuallyPlayed`。
            }
            // Fill metadata durationMs once known so system UI shows total time while buffering.
            if (mediaItem != null && mediaItem.mediaMetadata.durationMs == null) {
                val known = mediaItem.mediaMetadata.extras
                    ?.getLong(PlaybackTrackIdentity.DurationMsExtra, 0L)?.takeIf { it > 0L }
                val act = player
                if (known != null && act != null && act.currentMediaItem?.mediaId == mediaItem.mediaId) {
                    runCatching {
                        act.replaceMediaItem(
                            act.currentMediaItemIndex,
                            mediaItem.buildUpon().setMediaMetadata(
                                mediaItem.mediaMetadata.buildUpon().setDurationMs(known).build(),
                            ).build(),
                        )
                    }
                }
            }
            MeloXAudioReactiveRuntime.select(mediaItem?.mediaId)
            mediaItem?.let(::scheduleBackgroundAnalysis)
            // Smart Queue starts with one visible item and appends exactly one
            // analyzed match at a time. It must also run for the initial item,
            // not only after a Media3 automatic transition.
            mediaItem?.let { scheduleSmartQueueNext(it.mediaId) }
            val active = player
            if (mediaItem?.mediaId != systemLyricsMediaId) {
                active?.let(::restoreSystemLyricsMetadata)
                resetSystemLyrics(mediaItem)
            }
            if (active != null) {
                applyLocalArtworkMetadata(active)
                prefetchFollowing(active)
                if (
                    MeloXPlaybackModePreferences.autoplay(this@MeloXPlaybackService) &&
                    active.currentMediaItemIndex >= active.mediaItemCount - 1 &&
                    MeloXNetworkAvailability.isOnline(this@MeloXPlaybackService)
                ) {
                    ensureAutoplayRecommendations()
                }
                if (!MeloXNetworkAvailability.isOnline(this@MeloXPlaybackService)) {
                    val current = active.currentMediaItem
                    if (current != null &&
                        !OfflinePlayback.isPlayableOffline(this@MeloXPlaybackService, current)
                    ) {
                        skipToNextDownloaded(active)
                    }
                }
            }
            // Favorite star follows the track: republish custom actions so
            // system panels do not keep showing the previous song's state.
            publishSystemFavoriteCustomActions()
            // An active crossfade owns the handoff. Do not destroy the incoming
            // deck if the outgoing deck reaches its boundary a few milliseconds
            // before the monitor promotes the already-playing incoming deck.
            if (mixStartedAt == 0L && hasPreparedMix()) cancelPreparedMix()
            // 单曲循环 + 手动块：「添加到下一首」必须压过重复，否则手动项
            // 永远排在当前曲后面等不到（观感 = 失效）。重复边界一到就跳到
            // 手动块首项；手动项播完后单曲循环照常作用于它。手动 next 的
            // 同口径处理在 onPlayerCommandRequest / seekToNextManual。
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                val act = player
                if (act != null && act.playWhenReady &&
                    act.repeatMode == Player.REPEAT_MODE_ONE &&
                    act.mediaItemCount > 1
                ) {
                    PlaybackCommands.prioritizeManualQueue(act)
                    val manualIndex = act.currentMediaItemIndex + 1
                    if (manualIndex < act.mediaItemCount &&
                        act.getMediaItemAt(manualIndex).mediaMetadata.extras
                            ?.getString(PlaybackCommands.QUEUE_ORIGIN_KEY) ==
                        PlaybackCommands.QUEUE_ORIGIN_MANUAL
                    ) {
                        act.seekToDefaultPosition(manualIndex)
                        if (act.playbackState == Player.STATE_IDLE) act.prepare()
                        if (act.playWhenReady) act.play()
                    }
                }
            }
            // 切歌 ⇒ 当前索引变了，立即持久化索引（断点续播依赖它）。
            requestQueuePersist(force = true)
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            equalizerController.attach(audioSessionId)
        }


        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                unavailableSkipStreak = 0
                offlineErrorSkipStreak = 0
                errorAttempts.clear()
            }
            // Lyrics metadata swaps are not queue changes: no persist, no
            // prepared-mix disturbance.
            if (updatingSystemLyricsMetadata) return
            if (preparedMixSourceId != null) {
                val active = player
                if (active != null) {
                    if (mixStartedAt > 0L) {
                        // Structural queue change mid-mix (setMediaItems is
                        // cancelled earlier via the transport policy; direct
                        // edits land here): the incoming deck no longer
                        // matches the timeline, so cancel the mix rather
                        // than promote a stale queue over the new one.
                        val incoming = incomingPlayer
                        if (incoming != null &&
                            queueSignature(active) != queueSignature(incoming)
                        ) {
                            cancelPreparedMix()
                            active.volume = mixBaseVolume
                            active.setPlaybackSpeed(1f)
                        }
                    } else {
                        // Prepared window (up to the 90 s preload lead):
                        // mirror queue edits into the standby deck so the
                        // handover lands on the edited queue; cancel only
                        // when the mix source/target themselves are gone.
                        mirrorQueueIntoPreparedDeck(active)
                    }
                }
            }
            // 队列结构变了（playQueue 全量入队 / moveMediaItem 重排 / 增删）→ 立即持久化，
            // 这样即使进程随后被系统杀掉，冷启动也能恢复整条队列而不是空的。
            requestQueuePersist(force = true)
        }
    }

    /** Standby/incoming deck errors must roll the mix back, never promote a dead deck. */
    private val incomingListener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "Incoming deck error: ${error.errorCodeName} ${error.message}")
            // A dead signed URL on the incoming deck must not be retried
            // verbatim on the next prepare of that track.
            if (httpStatusOf(error) in setOf(401, 403, 410)) {
                invalidateResolvedUrl(incomingPlayer?.currentMediaItem)
                invalidateCachedBytes(incomingPlayer?.currentMediaItem)
            }
            val active = player
            if (mixStartedAt > 0L && active != null && active.playerError == null) {
                // Roll back to the healthy outgoing deck at full volume.
                cancelPreparedMix()
                active.volume = mixBaseVolume
                active.setPlaybackSpeed(1f)
                if (!active.isPlaying && active.playbackState != Player.STATE_ENDED) active.play()
            } else if (mixStartedAt > 0L && active != null) {
                // Both decks dead: cancel the mix and re-prepare the
                // outgoing deck (invalidating its dead URL/cache first)
                // so playback recovers or skips via the normal error path
                // instead of sitting silent on two dead decks.
                val position = active.currentPosition.coerceAtLeast(0L)
                val wasPlaying = active.playWhenReady && !suppressAutoplayAfterRestore
                cancelPreparedMix()
                active.volume = mixBaseVolume
                active.setPlaybackSpeed(1f)
                invalidateResolvedUrl(active.currentMediaItem)
                invalidateCachedBytes(active.currentMediaItem)
                active.seekTo(active.currentMediaItemIndex, position)
                active.prepare()
                if (wasPlaying) active.play() else active.pause()
            } else if (mixStartedAt == 0L) {
                cancelPreparedMix()
            }
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private val sessionCallback = object : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val result = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            if (controller.packageName != packageName) {
                // External controllers get transport control only: no queue
                // mutation, no shuffle/repeat/speed (app owns play mode and
                // AutoMix owns rate during a fade), no seek-to-item (queue
                // structure is app-owned), no custom commands beyond
                // favorite for trusted system panels.
                val playerCommands = result.build().availablePlayerCommands.buildUpon()
                    .remove(Player.COMMAND_SET_MEDIA_ITEM)
                    .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                    .remove(Player.COMMAND_SET_SHUFFLE_MODE)
                    .remove(Player.COMMAND_SET_REPEAT_MODE)
                    .remove(Player.COMMAND_SET_SPEED_AND_PITCH)
                    .remove(Player.COMMAND_SEEK_TO_MEDIA_ITEM)
                    .build()
                result.setAvailablePlayerCommands(playerCommands)
                if (!controller.isTrusted) return result.build()
            }
            val commands = result.build().availableSessionCommands.buildUpon()
                .add(SessionCommand(ACTION_NOTIFICATION_LEFT, Bundle.EMPTY))
                .add(SessionCommand(ACTION_NOTIFICATION_RIGHT, Bundle.EMPTY))
                .add(SessionCommand(ACTION_CUSTOM_FAVORITE, Bundle.EMPTY))
                .add(SessionCommand(ACTION_CUSTOM_LIKE, Bundle.EMPTY))
                .add(SessionCommand(ACTION_CUSTOM_GPM_FAVORITE, Bundle.EMPTY))
                .add(SessionCommand(ACTION_CUSTOM_VIVO_FAVORITE, Bundle.EMPTY))
                .build()
            return result.setAvailableSessionCommands(commands).build()
        }

        override fun onPlaybackResumption(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            // Media resumption card / voice / headset after process death:
            // hand back the persisted queue instead of nothing.
            val active = session.player
            if (active.mediaItemCount > 0) {
                val items = (0 until active.mediaItemCount).map(active::getMediaItemAt)
                return Futures.immediateFuture(
                    MediaSession.MediaItemsWithStartPosition(
                        items,
                        active.currentMediaItemIndex.coerceAtLeast(0),
                        active.currentPosition.coerceAtLeast(0L),
                    ),
                )
            }
            if (!MeloXSettingsPreferences.boolean(
                    this@MeloXPlaybackService, "playback_save_queue", true,
                )
            ) {
                return Futures.immediateFailedFuture(
                    UnsupportedOperationException("No saved queue"),
                )
            }
            // Archive read/parse off the main thread; resumption is a
            // future precisely so this need not block the session callback.
            val future = com.google.common.util.concurrent.SettableFuture
                .create<MediaSession.MediaItemsWithStartPosition>()
            serviceScope.launch {
                val saved = withContext(Dispatchers.IO) {
                    runCatching {
                        MeloXPlaybackQueueStore.read(this@MeloXPlaybackService)
                    }.getOrNull()
                }
                if (saved != null && saved.items.isNotEmpty()) {
                    future.set(
                        MediaSession.MediaItemsWithStartPosition(
                            saved.items, saved.index, saved.positionMs,
                        ),
                    )
                } else {
                    future.setException(UnsupportedOperationException("No saved queue"))
                }
            }
            return future
        }

        override fun onPlayerCommandRequest(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            playerCommand: Int,
        ): Int {
            if (controller.packageName != packageName) {
                // Trust narrowing, enforced even if a controller ignores
                // the advertised command set.
                when (playerCommand) {
                    Player.COMMAND_SET_MEDIA_ITEM,
                    Player.COMMAND_CHANGE_MEDIA_ITEMS,
                    Player.COMMAND_SET_REPEAT_MODE,
                    Player.COMMAND_SET_SPEED_AND_PITCH,
                    Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                    -> return SessionResult.RESULT_ERROR_NOT_SUPPORTED
                }
                // Together barrier owns position; external seeks desync it.
                if (lanBarrier && playerCommand in setOf(
                        Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                        Player.COMMAND_SEEK_TO_NEXT,
                        Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                        Player.COMMAND_SEEK_TO_PREVIOUS,
                        Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                    )
                ) {
                    return SessionResult.RESULT_INFO_SKIPPED
                }
            }
            if (com.lladlam.melox.dlna.DlnaSession.active) {
                when (playerCommand) {
                    Player.COMMAND_PLAY_PAUSE -> com.lladlam.melox.dlna.DlnaSession.toggle()
                    Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> com.lladlam.melox.dlna.DlnaSession.next()
                    Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> com.lladlam.melox.dlna.DlnaSession.previous()
                    else -> return super.onPlayerCommandRequest(session, controller, playerCommand)
                }
                return SessionResult.RESULT_INFO_SKIPPED
            }
            if (playerCommand == Player.COMMAND_SET_SHUFFLE_MODE) {
                // Explicit timeline owns shuffle; Media3 shuffle would desync
                // displayed order from played order and cannot be undone in-app.
                session.player.shuffleModeEnabled = false
                return SessionResult.RESULT_INFO_SKIPPED
            }
            if (playerCommand == Player.COMMAND_PLAY_PAUSE) {
                val p = session.player
                if (!p.playWhenReady) suppressAutoplayAfterRestore = false
                if (!p.playWhenReady && p.currentMediaItem != null &&
                    (p.playerError != null || p.playbackState == Player.STATE_IDLE)
                ) {
                    // Toggle from error/idle must re-prepare, not bare play().
                    suppressAutoplayAfterRestore = false
                    p.prepare()
                    p.play()
                    return SessionResult.RESULT_INFO_SKIPPED
                }
            }
            if (playerCommand == Player.COMMAND_SEEK_TO_NEXT ||
                playerCommand == Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM
            ) {
                // 手动块先归位再切：智能队列/重排可能刚把手动项压到链后，
                // 维护 tick 的归位还没跑到时点下一首，播的就不是手动项。
                // UI next() 已同口径；通知/系统面板走这里补齐。
                if (mixStartedAt == 0L) {
                    player?.let { PlaybackCommands.prioritizeManualQueue(it) }
                }
                if (session.player.repeatMode == Player.REPEAT_MODE_ONE &&
                    session.player.mediaItemCount > 1
                ) {
                    // Manual next must move even in repeat-one. Cancel first:
                    // cancelling a prepared mix restores session.player to the
                    // outgoing deck, so capturing it beforehand seeked the
                    // already-cleared incoming deck and next did nothing.
                    cancelPreparedMix()
                    val p = session.player
                    val target = if (p.currentMediaItemIndex + 1 < p.mediaItemCount) {
                        p.currentMediaItemIndex + 1
                    } else 0
                    p.seekToDefaultPosition(target)
                    if (p.playbackState == Player.STATE_IDLE) p.prepare()
                    return SessionResult.RESULT_INFO_SKIPPED
                }
            }
            // The in-app previous button and the notification/MediaSession
            // previous button must obey the same "restart after 5 seconds"
            // preference. Media3's default uses a 3-second threshold, which is
            // why disabling the setting only worked inside the app.
            if (playerCommand == Player.COMMAND_SEEK_TO_PREVIOUS ||
                playerCommand == Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM) {
                cancelPreparedMix()
                val player = session.player
                val restartAfterFiveSeconds = MeloXSettingsRuntime.previousRestartsAfterFiveSeconds
                if (restartAfterFiveSeconds && player.currentPosition >= 5_000L) {
                    player.seekTo(0L)
                } else if (player.repeatMode == Player.REPEAT_MODE_ONE && player.mediaItemCount > 1) {
                    val target = if (player.currentMediaItemIndex > 0) {
                        player.currentMediaItemIndex - 1
                    } else player.mediaItemCount - 1
                    player.seekToDefaultPosition(target)
                    if (player.playbackState == Player.STATE_IDLE) player.prepare()
                } else if (player.hasPreviousMediaItem()) {
                    player.seekToPreviousMediaItem()
                } else {
                    player.seekTo(0L)
                }
                return SessionResult.RESULT_INFO_SKIPPED
            }
            return when (MeloXAutoMixTransportPolicy.action(
                command = playerCommand,
                hasPreparedMix = hasPreparedMix(),
                transitionStarted = mixStartedAt > 0L,
                playWhenReady = session.player.playWhenReady,
            )) {
                MeloXAutoMixTransportAction.Allow -> SessionResult.RESULT_SUCCESS
                MeloXAutoMixTransportAction.PauseAndCancel -> {
                    pauseAllAndCancelMix()
                    SessionResult.RESULT_INFO_SKIPPED
                }
                MeloXAutoMixTransportAction.CancelThenAllow -> {
                    cancelPreparedMix()
                    SessionResult.RESULT_SUCCESS
                }
                MeloXAutoMixTransportAction.ContinueOnIncoming -> if (promoteIncomingSessionDuringMix()) {
                    SessionResult.RESULT_INFO_SKIPPED
                } else {
                    cancelPreparedMix()
                    SessionResult.RESULT_SUCCESS
                }
            }
        }

        /**
         * Handles favorite custom commands coming from external controllers.
         * vivo 原子随身听 and other system music panels look for FAVORITE-family
         * actions to render a system-level favorite button on the walkman card.
         * We register several ids in parallel because there is no public vivo
         * spec; the well-known AOSP id plus the Google Play Music legacy id plus
         * a vivo-private fallback cover every documented consumer today.
         */
        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            command: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (command.customAction) {
                ACTION_NOTIFICATION_LEFT -> {
                    Log.i(TAG, "Notification left action from ${controller.packageName}")
                    return handleNotificationAction(notificationLeftAction)
                }
                ACTION_NOTIFICATION_RIGHT -> {
                    Log.i(TAG, "Notification right action from ${controller.packageName}")
                    return handleNotificationAction(notificationRightAction)
                }
                ACTION_CUSTOM_FAVORITE,
                ACTION_CUSTOM_LIKE,
                ACTION_CUSTOM_GPM_FAVORITE,
                ACTION_CUSTOM_VIVO_FAVORITE -> {
                    Log.i(TAG, "System FAVORITE custom command from ${controller.packageName}")
                    serviceScope.launch {
                        handleSystemFavoriteToggle(outcome = { Log.i(TAG, "FAVORITE outcome: $it") })
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }
            return super.onCustomCommand(session, controller, command, args)
        }
    }

    /** Queue-occurrence identity; falls back to the UI's `mediaId@index`. */
    private fun entryIdOf(item: MediaItem, index: Int): String =
        item.mediaMetadata.extras?.getString(PlaybackCommands.QUEUE_ENTRY_ID_KEY)
            ?: "${item.mediaId}@$index"

    private fun entryIdOfCurrent(active: Player): String? =
        active.currentMediaItem?.let { entryIdOf(it, active.currentMediaItemIndex) }

    /**
     * Structural queue signature (occurrence + media + URI per item).
     * Metadata-only replacements (lyrics line, favorite star, artwork,
     * duration fill) keep the same signature and must not trigger persist
     * or prepared-deck rebuilds.
     */
    private fun queueSignature(active: Player, includeIndex: Boolean = false): String =
        buildString {
            if (includeIndex) append(active.currentMediaItemIndex).append('#')
            for (index in 0 until active.mediaItemCount) {
                val item = active.getMediaItemAt(index)
                append(entryIdOf(item, index)).append('|')
                    .append(item.mediaId).append('|')
                    .append(item.localConfiguration?.uri?.toString().orEmpty())
                    .append(';')
            }
        }

    private val mirrorPreparedDeckRunnable = Runnable {
        val active = player ?: return@Runnable
        if (mixStartedAt == 0L && preparedMixSourceId != null) {
            mirrorQueueIntoPreparedDeckNow(active)
        }
    }

    /** Coalesced mirror: smart-queue moves mirror themselves synchronously. */
    private fun mirrorQueueIntoPreparedDeck(active: ExoPlayer) {
        handler.removeCallbacks(mirrorPreparedDeckRunnable)
        handler.postDelayed(mirrorPreparedDeckRunnable, 350L)
    }

    private fun mirrorQueueIntoPreparedDeckNow(active: ExoPlayer) {
        val incoming = incomingPlayer ?: return
        if (active.currentMediaItem?.mediaId != preparedMixSourceId) {
            cancelPreparedMix()
            return
        }
        if (queueSignature(active) == queueSignature(incoming)) return
        val nextIndex = when {
            active.currentMediaItemIndex + 1 < active.mediaItemCount ->
                active.currentMediaItemIndex + 1
            active.repeatMode == Player.REPEAT_MODE_ALL && active.mediaItemCount > 1 -> 0
            else -> {
                cancelPreparedMix()
                return
            }
        }
        val items = List(active.mediaItemCount) { active.getMediaItemAt(it) }
        // 目标换人（典型：预备窗口内「添加到下一首」把手动项顶到队首）时，
        // preparedIncomingSeekMs 与 analyzedMixPlan 都是**旧目标**的
        // 跳过前奏偏移/混音计划，套到新目标上会让手动项从半首开始播。
        // 目标没变（智能队列搬移/手动块归位）则保留已缓冲的 seek。
        val targetChanged = items[nextIndex].mediaId != preparedMixTargetId
        val seekMs = if (targetChanged) 0L else preparedIncomingSeekMs.coerceAtLeast(0L)
        runCatching {
            incoming.setMediaItems(items, nextIndex, seekMs)
            incoming.volume = 0f
            incoming.prepare()
            preparedMixTargetId = items[nextIndex].mediaId
            if (targetChanged) {
                preparedIncomingSeekMs = -1L
                analyzedMixPlan = null
                mixAnalysisJob?.cancel()
                mixAnalysisJob = null
                mixAnalysisSourceId = null
            }
            Log.i(TAG, "AutoMix prepared deck mirrored queue edit: target=$preparedMixTargetId")
        }.onFailure {
            Log.w(TAG, "AutoMix prepared-deck mirror failed; cancelling mix", it)
            cancelPreparedMix()
        }
    }

    private fun prefetchFollowing(active: ExoPlayer) {
        // Cold-start restore: no network work until the first user play.
        if (suppressAutoplayAfterRestore) return
        val current = active.currentMediaItemIndex
        if (current !in 0 until active.mediaItemCount) return
        // Only the real next track in the explicit timeline (shuffle is
        // already materialised as order). Prefetching current+3 whole tracks
        // burned metered data and resolver quota for songs never played.
        val nextIndex = when {
            current + 1 < active.mediaItemCount -> current + 1
            active.repeatMode == Player.REPEAT_MODE_ALL && active.mediaItemCount > 1 -> 0
            else -> return
        }
        val item = active.getMediaItemAt(nextIndex)
        // The prepared AutoMix deck is already buffering this exact track;
        // a parallel prefetch would download it twice.
        if (preparedMixTargetId != null && item.mediaId == preparedMixTargetId) {
            pendingPrefetchEntryId = null
            return
        }
        val scheme = item.localConfiguration?.uri?.scheme
        if (scheme in setOf("file", "content")) return
        if (OfflinePlayback.isDownloaded(this, item)) return
        if (com.lladlam.melox.core.audio.MeloXNetworkQualityPolicy
                .shouldSkipMeteredOptionalWork(this)
        ) return
        if (!MeloXSettingsPreferences.boolean(this, "playback_prefetch_next", true)) return
        // Buffer-level gate: do not compete with the playing track for
        // bandwidth until it has a healthy buffer ahead (or is nearly
        // done). The monitor retries the pending prefetch once gated open.
        val bufferedAheadMs = active.bufferedPosition - active.currentPosition
        val remainingMs = active.duration.takeIf { it != C.TIME_UNSET && it > 0L }
            ?.minus(active.currentPosition)
        val bufferHealthy = active.playbackState == Player.STATE_READY &&
            (bufferedAheadMs >= PREFETCH_MIN_BUFFERED_AHEAD_MS ||
                (remainingMs != null && remainingMs <= PREFETCH_MIN_BUFFERED_AHEAD_MS))
        if (!bufferHealthy) {
            pendingPrefetchEntryId = entryIdOf(item, nextIndex)
            return
        }
        pendingPrefetchEntryId = null
        prefetchJob?.cancel()
        if (::mediaPrefetcher.isInitialized) mediaPrefetcher.cancelPrefetch()
        prefetchJob = serviceScope.launch(Dispatchers.IO) {
            runCatching { mediaPrefetcher.cache(item) }
                .onSuccess { Log.i(TAG, "Playback cache ready: ${item.mediaId}") }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    Log.d(TAG, "Playback cache skipped for ${item.mediaId}: ${it.message}")
                }
        }
    }

    private val modeMonitor = object : Runnable {
        override fun run() {
            val active = player
            if (active != null) {
                applyAudioFocusPolicy(active)
                val uiTransitionActive = MeloXPlayerTransitionState.isActive
                runCatching {
                    // Local playQueue takeover ends together ownership.
                    val takeover = localTakeoverGeneration
                    if (takeover != localTakeoverSeenGeneration) {
                        localTakeoverSeenGeneration = takeover
                        if (togetherActive) {
                            togetherActive = false
                            savedPreTogetherQueue = null
                            setTogetherBarrier(false)
                            applyAudioFocusPolicy(active)
                        }
                    }
                    if (!suppressAutoplayAfterRestore) {
                        active.currentMediaItem?.let(::ensureBackgroundAnalysisScheduled)
                        active.currentMediaItem?.mediaId?.let(::scheduleSmartQueueNext)
                        maybePrepareAutoplay(active)
                        maybeRunAutoMix(active)
                        if (pendingPrefetchEntryId != null) prefetchFollowing(active)
                    }
                    // Sleep fade needs finer than the 1 s maintenance tick.
                    enforceSleepTimer(active)
                    syncAudioOffloadPolicy(active)
                    if (!uiTransitionActive && screenInteractive) {
                        maybeUpdateSystemLyrics(active)
                        updateAudioReactiveVisuals(active)
                    }
                    val now = SystemClock.elapsedRealtime()
                    // Keep the resume position fresh so a crash (where onDestroy
                    // never runs) still restores the right song and position.
                    if (now - lastQueuePositionPersistRealtimeMs >= QUEUE_POSITION_PERSIST_INTERVAL_MS) {
                        lastQueuePositionPersistRealtimeMs = now
                        persistQueuePositionIfEnabled(active)
                    }
                    // Buffering watchdog, per occurrence and bounded.
                    // Resolving (no duration/buffer yet, never READY for this
                    // occurrence) gets a long budget: re-preparing mid-resolve
                    // restarts the whole fallback chain and can loop forever
                    // on a slow-but-working resolution. A track that was
                    // READY and then stalls is genuinely stuck and gets a
                    // short budget. At most WATCHDOG_MAX_ATTEMPTS re-prepares
                    // per occurrence, then skip/pause instead of spinning.
                    val watchdogEntryId = entryIdOfCurrent(active)
                    if (active.playbackState == Player.STATE_READY) {
                        watchdogReadyEntryId = watchdogEntryId
                    }
                    if (active.playbackState == Player.STATE_BUFFERING &&
                        active.playWhenReady && watchdogEntryId != null
                    ) {
                        if (bufferingWatchdogItemId != watchdogEntryId) {
                            bufferingWatchdogItemId = watchdogEntryId
                            bufferingSinceMs = now
                        } else {
                            val resolving = watchdogReadyEntryId != watchdogEntryId &&
                                active.bufferedPosition <= active.currentPosition &&
                                (active.duration == C.TIME_UNSET || active.duration <= 0L)
                            val budgetMs = if (resolving) {
                                WATCHDOG_RESOLVING_BUDGET_MS
                            } else {
                                WATCHDOG_STUCK_BUDGET_MS
                            }
                            if (now - bufferingSinceMs > budgetMs) {
                                bufferingSinceMs = now
                                val attempts = watchdogAttempts[watchdogEntryId] ?: 0
                                if (attempts < WATCHDOG_MAX_ATTEMPTS) {
                                    watchdogAttempts[watchdogEntryId] = attempts + 1
                                    Log.w(
                                        TAG,
                                        "Buffering watchdog re-preparing $watchdogEntryId " +
                                            "(${attempts + 1}/$WATCHDOG_MAX_ATTEMPTS, resolving=$resolving)",
                                    )
                                    val pos = active.currentPosition.coerceAtLeast(0L)
                                    active.seekTo(active.currentMediaItemIndex, pos)
                                    active.prepare()
                                    active.play()
                                } else {
                                    Log.w(TAG, "Buffering watchdog giving up on $watchdogEntryId")
                                    watchdogAttempts.remove(watchdogEntryId)
                                    bufferingWatchdogItemId = null
                                    if (!skipForwardFromUnavailable(active)) {
                                        active.pause()
                                        MeloXPlaybackNotice.show(
                                            this@MeloXPlaybackService,
                                            "缓冲超时，播放已暂停",
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        bufferingWatchdogItemId = null
                    }
                    // Wi-Fi lock while streaming so screen-off sleep does not stall buffers.
                    runCatching {
                        // Hold the lock while BUFFERING too: releasing it
                        // during a screen-off rebuffer lets Wi-Fi sleep
                        // exactly when the buffer needs refilling. The
                        // prepared incoming deck counts as streaming.
                        val incomingBuffering = incomingPlayer?.let {
                            it.playbackState == Player.STATE_BUFFERING &&
                                it.currentMediaItem?.localConfiguration?.uri?.scheme in
                                setOf("melox", "http", "https", "melox-lan")
                        } == true
                        val streaming = incomingBuffering ||
                            ((active.isPlaying ||
                                (active.playbackState == Player.STATE_BUFFERING &&
                                    active.playWhenReady)) &&
                                active.currentMediaItem?.localConfiguration?.uri?.scheme in
                                setOf("melox", "http", "https", "melox-lan"))
                        if (streaming) {
                            val lock = wifiLock ?: (applicationContext.getSystemService(WifiManager::class.java)
                                ?.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "melox:playback")
                                ?.apply { setReferenceCounted(false) }
                                .also { wifiLock = it })
                            if (lock != null && !lock.isHeld) lock.acquire()
                        } else if (wifiLock?.isHeld == true) {
                            wifiLock?.release()
                        }
                    }
                    if (now - lastMaintenanceRealtimeMs >= PLAYBACK_MAINTENANCE_INTERVAL_MS) {
                        lastMaintenanceRealtimeMs = now
                        refreshNotificationButtons()
                        if (!uiTransitionActive && screenInteractive) {
                            applyLocalArtworkMetadata(active)
                        }
                        if (mixStartedAt == 0L) {
                            PlaybackCommands.prioritizeManualQueue(active)
                        }
                        equalizerController.applySettings()
                        // Live-apply the cache cap + account-change cache
                        // invalidation (logout/switch while service alive).
                        // Off the main thread: applyLimit scans every key
                        // and removeResource does file/DB IO per eviction.
                        serviceScope.launch(Dispatchers.IO) {
                            runCatching { MeloXMediaCache.applyLimit(this@MeloXPlaybackService) }
                            runCatching { checkAccountFingerprintChanged() }
                        }
                        // Jellyfin progress: real position, throttled to
                        // the server's expected ~30s cadence.
                        if (jellyfinReportItemId != null &&
                            PlaybackTrackIdentity.fromMediaItem(active.currentMediaItem)
                                ?.let { it.sourceId.builtIn == MusicSource.Jellyfin && it.value == jellyfinReportItemId } == true
                        ) {
                            jellyfinReportPositionMs = active.currentPosition.coerceAtLeast(0L)
                            if (active.isPlaying &&
                                now - jellyfinLastProgressReportMs >= 30_000L
                            ) {
                                jellyfinLastProgressReportMs = now
                                reportJellyfinPlayback(
                                    active.currentMediaItem,
                                    active.currentPosition,
                                    JellyfinReportEvent.Progress,
                                )
                            }
                        }
                    }
                }.onFailure { error ->
                    Log.e(TAG, "Playback monitor recovered from failure", error)
                    recoverAutoMixFailure()
                }
            }
            val nextTickMs = when {
                mixStartedAt > 0L -> ACTIVE_MONITOR_INTERVAL_MS
                // Smooth sleep fade even with the screen off.
                active != null && sleepFadeActive(active) -> ACTIVE_MONITOR_INTERVAL_MS
                !screenInteractive -> IDLE_MONITOR_INTERVAL_MS
                active?.isPlaying == true -> ACTIVE_MONITOR_INTERVAL_MS
                active?.currentMediaItem != null &&
                    (MeloXSettingsRuntime.systemLyricsEnabled ||
                        MeloXSettingsRuntime.lyricNotificationsEnabled) -> PAUSED_MONITOR_INTERVAL_MS
                else -> IDLE_MONITOR_INTERVAL_MS
            }
            handler.postDelayed(this, nextTickMs)
        }
    }

    private fun updateAudioReactiveVisuals(active: ExoPlayer) {
        val item = active.currentMediaItem ?: return
        // Visual motion follows the lightweight playback clock. Full-track
        // MediaCodec analysis is reserved for explicitly enabled AutoMix; doing
        // a second HTTP decode for decoration competes with ExoPlayer.
        MeloXAudioReactiveRuntime.publish(item.mediaId, active.currentPosition, active.isPlaying)
    }

    /** Volume captured when a sleep fade starts, restored afterwards. */
    private var sleepFadeBaseVolume: Float? = null

    private fun restoreSleepFadeVolume(active: ExoPlayer) {
        sleepFadeBaseVolume?.let { base ->
            if (mixStartedAt == 0L) active.volume = base
        }
        sleepFadeBaseVolume = null
    }

    private fun applySleepFade(active: ExoPlayer, remainingMs: Long, fadeMs: Long) {
        if (mixStartedAt != 0L) return // AutoMix envelope owns volume right now.
        val base = sleepFadeBaseVolume ?: active.volume.also { sleepFadeBaseVolume = it }
        val fraction = (remainingMs.toFloat() / fadeMs.toFloat()).coerceIn(0f, 1f)
        active.volume = base * fraction
    }

    /**
     * Keep timers alive across Activity recreation by owning them in playback.
     * Minutes mode is a wall-clock deadline (keeps counting while paused) with
     * a fade-out over the last seconds; end-of-track mode fades and pauses at
     * the current track's end. Stale timers from a dead process are cleared in
     * onCreate, so an expired deadline here means it expired while alive.
     */
    /** True while a sleep fade is in its window (monitor ticks at 100 ms). */
    private fun sleepFadeActive(active: ExoPlayer): Boolean {
        if (MeloXSleepTimer.isEndOfTrack(this)) {
            if (!MeloXSleepTimer.isTarget(
                    this, entryIdOfCurrent(active), active.currentMediaItem?.mediaId,
                )
            ) return false
            val duration = active.duration
            return duration > 0L &&
                duration - active.currentPosition <= MeloXSleepTimer.END_OF_TRACK_FADE_MS
        }
        val end = MeloXSleepTimer.endEpochMs(this)
        return end > 0L && end - System.currentTimeMillis() <= MeloXSleepTimer.FADE_MS
    }

    private fun enforceSleepTimer(active: ExoPlayer) {
        if (MeloXSleepTimer.isEndOfTrack(this)) {
            // Only the armed occurrence fades/stops. (Previously this
            // assigned sleepEndTrackMediaId = current every tick, making
            // whichever track was playing the target.)
            val isTarget = MeloXSleepTimer.isTarget(
                this, entryIdOfCurrent(active), active.currentMediaItem?.mediaId,
            )
            if (!isTarget) return
            sleepEndTrackMediaId = active.currentMediaItem?.mediaId
            val duration = active.duration
            if (duration > 0L && active.currentPosition > 0L) {
                val remaining = duration - active.currentPosition
                when {
                    remaining <= MeloXSleepTimer.STOP_THRESHOLD_MS -> {
                        if (mixStartedAt > 0L) {
                            // Do not kill the incoming deck mid-crossfade;
                            // completeAutoMix stops it at handover.
                            pendingSleepStopAfterHandover = true
                        } else {
                            MeloXSleepTimer.clear(this)
                            sleepEndTrackMediaId = null
                            active.pause()
                            restoreSleepFadeVolume(active)
                        }
                    }
                    remaining <= MeloXSleepTimer.END_OF_TRACK_FADE_MS && active.isPlaying ->
                        applySleepFade(active, remaining, MeloXSleepTimer.END_OF_TRACK_FADE_MS)
                }
            }
            return
        }
        val end = MeloXSleepTimer.endEpochMs(this)
        if (end <= 0L) {
            restoreSleepFadeVolume(active)
            return
        }
        val remaining = end - System.currentTimeMillis()
        when {
            remaining <= 0L -> {
                if (mixStartedAt > 0L) {
                    pendingSleepStopAfterHandover = true
                } else {
                    MeloXSleepTimer.clear(this)
                    if (active.isPlaying) active.pause()
                    restoreSleepFadeVolume(active)
                }
            }
            remaining <= MeloXSleepTimer.FADE_MS && active.isPlaying ->
                applySleepFade(active, remaining, MeloXSleepTimer.FADE_MS)
        }
    }

    /**
     * Keep the gain envelope independent from the slower queue/autoplay monitor.
     * Upstream MeloX advances its two-deck envelope every 20 ms; driving volume
     * from the 100 ms mode monitor made the crossfade audibly step between gains.
     */
    private val mixEnvelope = object : Runnable {
        override fun run() {
            val active = player
            val incoming = incomingPlayer
            if (mixStartedAt == 0L || active == null || incoming == null) return
            val updated = runCatching { updateAutoMixEnvelope(active, incoming) }
                .onFailure { error ->
                    Log.e(TAG, "AutoMix envelope failed; restoring normal playback", error)
                    recoverAutoMixFailure()
                }
                .isSuccess
            if (updated && mixStartedAt > 0L) {
                handler.postDelayed(this, AUTOMIX_ENVELOPE_INTERVAL_MS)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // A sleep deadline that passed while the process was dead must not
        // pause today's first playback; discard it silently.
        MeloXSleepTimer.clearStaleOnServiceStart(this)
        MeloXPlaybackModePreferences.initialize(this)
        // Media client as in 1.0.3, including the default NetEase
        // Referer some CDNs expect; per-source headers still override.
        val httpFactory = OkHttpDataSource.Factory(com.lladlam.melox.core.network.MeloXHttpClient.thirdPartyAndMedia)
            .setDefaultRequestProperties(
                mapOf(
                    "User-Agent" to "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36",
                    "Referer" to "https://music.163.com/",
                ),
            )
        // SSRF-safe client for untrusted resolver results
        // (requiresPublicOnlyClient: third-party / LX / plugin URLs).
        val publicOnlyHttpFactory = OkHttpDataSource.Factory(
            com.lladlam.melox.core.network.MeloXHttpClient.publicOnlyMedia,
        ).setDefaultRequestProperties(
            mapOf(
                "User-Agent" to "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36",
            ),
        )
        downloadStore = MeloXDownloadStore.get(this)
        providerDownloadStore = MeloXProviderDownloadStore.get(this)
        equalizerController = MeloXEqualizerController(this)
        // Process-wide singleton: DLNA session reports through the same
        // instance, so local/DLNA suppression state is shared.
        playbackHistoryReporter = MeloXPlaybackHistoryReporter.get(this)
        ProviderPlaybackRuntime.initialize(this)
        val crossProviderFallback = CrossProviderPlaybackFallbackResolver(
            enabledProvider = {
                PlaybackFallbackModeStore.enabled(this@MeloXPlaybackService)
            },
            registryProvider = ProviderPlaybackRuntime::registryOrNull,
            cacheIdentityProvider = {
                // Stable account ids only: hashing raw cookies/tokens made
                // every credential refresh orphan the whole cache.
                accountCacheFingerprint()
            },
            eventLogger = { message -> Log.i(TAG, "Cross-provider fallback: $message") },
        )
        val cookieProvider = { com.lladlam.melox.core.music.provider.PlaybackAccountStore.neteaseCookie(this@MeloXPlaybackService) }
        val thirdPartyResolver = ThirdPartyPlaybackResolver(
            context = this,
            enabledProvider = {
                // Consent as in 1.0.3; the agreement-version check
                // silently disabled third-party/LX fallback (QQ VIP
                // tracks then had no rescue while NetEase native played).
                com.lladlam.melox.core.music.provider.ThirdPartyMusicSourceConsentStore.enabled(this@MeloXPlaybackService) &&
                    PlaybackFallbackModeStore.enabled(this@MeloXPlaybackService)
            },
            membershipOnlyProvider = {
                PlaybackFallbackModeStore.membershipOnly(this@MeloXPlaybackService)
            },
            pluginResolvers = {
                ProviderPlaybackRuntime.registryOrNull()
                    ?.enabledDynamicProviders()
                    ?.filterIsInstance<com.lladlam.melox.core.plugin.PluginMusicProvider>()
                    ?.filter { it.supports(com.lladlam.melox.core.music.provider.MusicCapability.Resolver) }
                    .orEmpty()
            },
        )
        // Deadline-aware LX secondary: the chain's remaining whole-chain
        // deadline bounds per-source LX attempts instead of each platform
        // getting a fresh budget after the chain already gave up.
        val secondaryResolver = object : PlaybackDeadlineSecondaryResolver {
            override fun resolve(
                track: com.lladlam.melox.core.music.model.MusicTrack,
                quality: com.lladlam.melox.core.music.model.AudioQualityTier,
                deadlineMs: Long,
            ): ThirdPartyTrack? =
                LxUserPlaybackResolver(this@MeloXPlaybackService)
                    .resolve(track, quality, crossSources = true, deadlineMs = deadlineMs)
                    ?.let { resolved ->
                        ThirdPartyTrack(
                            url = resolved.url,
                            requestHeaders = resolved.requestHeaders,
                            sourceLabel = "lx:${resolved.sourceId}",
                            sourceQuality = resolved.sourceQuality,
                            actualQuality = resolved.actualQuality,
                            expiresAtEpochMs = resolved.expiresAtEpochMs,
                            probed = resolved.probed,
                        )
                    }
        }
        playbackResolver = NeteasePlaybackResolver(
            cookieProvider = cookieProvider,
            client = NeteaseSearchClient(cookieProvider = cookieProvider),
            localSourceProvider = downloadStore::localPlaybackUri,
            providerLocalSourceProvider = providerDownloadStore::localPlaybackUri,
            crossProviderFallback = crossProviderFallback,
            thirdPartyResolver = thirdPartyResolver,
            secondaryResolver = secondaryResolver,
            // Gate for converting a native terminal failure into a
            // fallback-eligible result: the fallback *mode*, not
            // third-party consent. Consent-off must only gate the
            // third-party/LX stages inside the chain; cross-provider
            // official matching still runs. Passing consent here made
            // every throwing provider (NetEase VIP etc.) skip the whole
            // chain when consent was off.
            fallbackEnabled = {
                PlaybackFallbackModeStore.enabled(this@MeloXPlaybackService)
            },
            // Playback-account slot failed auth: bypass it (session reads
            // now return the main account), tell the user, and let the
            // resolver retry this track once with the main account.
            onAuthFailure = { source ->
                val bypassed = com.lladlam.melox.core.music.provider.PlaybackAccountStore
                    .markPlaybackSlotAuthFailure(this@MeloXPlaybackService, source)
                if (bypassed) {
                    MeloXPlaybackNotice.show(
                        this@MeloXPlaybackService,
                        com.lladlam.melox.core.music.provider.PlaybackAccountStore
                            .notice(this@MeloXPlaybackService)?.message,
                    )
                }
                bypassed
            },
            // Main-account session expired: surface 登录已过期 in account UI
            // instead of a generic playback failure.
            onSessionExpired = { source ->
                com.lladlam.melox.ui.account.SessionExpiry
                    .markExpired(this@MeloXPlaybackService, source)
            },
            // Refresh an expiring Spotify token before resolve (the
            // provider also refreshes internally; this keeps the stored
            // session fresh even when librespot connects from credentials).
            spotifySessionRefresher = {
                val session = com.lladlam.melox.core.provider.spotify.SpotifySessionStore
                    .read(this@MeloXPlaybackService)
                if (session.needsRefresh() && session.refreshToken.isNotBlank()) {
                    com.lladlam.melox.core.provider.spotify.SpotifyOAuth(
                        this@MeloXPlaybackService,
                        com.lladlam.melox.core.provider.spotify.SpotifyClientConfig
                            .effective(this@MeloXPlaybackService),
                        com.lladlam.melox.core.network.MeloXHttpClient.shared,
                    ).refresh(session)
                }
            },
        )
        autoMixAnalyzer = MeloXAutoMixAudioAnalyzer(this)
        val defaultUpstream = DefaultDataSource.Factory(this, httpFactory)
        // ResolvedMediaDataSource consumes ResolvedPlaybackInfo:
        // requiresPublicOnlyClient -> SSRF-safe public-only client,
        // backupUrls -> mid-stream CDN failover. Plugin policy specs and
        // LAN/Jellyfin items keep the LAN-capable fallback untouched.
        val upstream = androidx.media3.datasource.DataSource.Factory {
            ResolvedMediaDataSource(
                fallback = androidx.media3.datasource.DataSource.Factory {
                    PluginMediaDataSource(defaultUpstream)
                },
                publicOnly = publicOnlyHttpFactory,
            )
        }
        val resolving = ResolvingDataSource.Factory(
            upstream,
            playbackResolver,
        )
        val lanAware = MeloXLanRelayDataSource.Factory(resolving)
        val cached = CacheDataSource.Factory()
            .setCache(MeloXMediaCache.get(this))
            .setUpstreamDataSourceFactory(lanAware)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .setCacheKeyFactory { dataSpec ->
                // Honor an explicit spec key (set by the routing layer from
                // the actual resolved source, or by a resolver that already
                // speaks the canonical v3 format): previously this factory
                // overrode every setKey, so source identity never reached
                // the cache and degraded bytes shared the full-track key.
                dataSpec.key?.takeIf { it.isNotBlank() }
                    ?: cacheKeyForUri(dataSpec.uri.toString())
            }
        val playbackCache = MeloXMediaCache.get(this)
        cached.setCache(playbackCache)
        // Cache routing: downloaded/local files and preview/degraded
        // resolutions bypass the byte cache (a downloaded lossless file
        // must win over streamed bytes; preview/degraded bytes must never
        // be pinned under, or Range-spliced into, the full-track entry).
        // Preview/degraded is only known after resolution, so melox://
        // specs are pre-resolved here (resolver LRU makes the second
        // resolve inside the chosen path cheap) unless a complete entry
        // already exists under the current account/quality/config key.
        // Offline, resolution is skipped so cache-complete tracks still
        // play with no network.
        val cacheRoutingFactory = androidx.media3.datasource.DataSource.Factory {
            val routing = PluginCacheRoutingDataSource(cached, resolving)
            object : androidx.media3.datasource.DataSource {
                private var delegate: androidx.media3.datasource.DataSource? = null
                private val listeners = mutableListOf<androidx.media3.datasource.TransferListener>()
                override fun addTransferListener(l: androidx.media3.datasource.TransferListener) {
                    listeners.add(l); delegate?.addTransferListener(l)
                }
                override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
                    val uri = dataSpec.uri
                    val songId = uri.lastPathSegment?.toLongOrNull()
                        ?: uri.getQueryParameter("songId")?.toLongOrNull()
                    val downloaded = (songId != null && downloadStore.localPlaybackUri(songId) != null) ||
                        uri.scheme in setOf("file", "content")
                    val previewQuery = uri.getQueryParameter("preview") == "true"
                    val dynamicPlugin = uri.scheme == "melox" && uri.host == "track" &&
                        uri.pathSegments.firstOrNull()
                            ?.let(com.lladlam.melox.core.music.model.SourceId::parse)
                            ?.builtIn == null
                    // Complete entry under the *current account* (any
                    // source variant). Other accounts' entries never count.
                    // Keep the actual key: it is the only key under which
                    // those bytes can be served (see pinning below).
                    val cacheCompleteKey = runCatching {
                        val accountNeedle = "|a=${accountKeyComponent()}|"
                        MeloXMediaCache.keysForUri(playbackCache.keys, uri.toString())
                            .filter { accountNeedle in it }
                            .firstOrNull { key ->
                                val length = MeloXMediaCache.contentLength(playbackCache, key)
                                length > 0L && playbackCache.isCached(key, 0L, length)
                            }
                    }.getOrNull()
                    // Online, always resolve (resolver LRU makes it cheap):
                    // skipping resolution on any complete variant pinned a
                    // degraded/cross-source entry forever, even after the
                    // native source came back. The complete entry is only
                    // a shortcut when resolution is impossible (offline)
                    // or fails.
                    val resolvedSpec = if (!downloaded && !previewQuery && !dynamicPlugin &&
                        uri.scheme == "melox" &&
                        MeloXNetworkAvailability.isOnline(this@MeloXPlaybackService)
                    ) {
                        runCatching { playbackResolver.resolveDataSpec(dataSpec) }.getOrNull()
                    } else {
                        null
                    }
                    val info = resolvedSpec?.customData as? ResolvedPlaybackInfo
                    val bypassCache = downloaded || previewQuery || dynamicPlugin ||
                        uri.scheme == "melox-lan" ||
                        info?.bypassCache == true ||
                        resolvedSpec?.uri?.scheme in setOf("file", "content")
                    // Relay bytes bypass the persistent cache entirely
                    // (bearer token in the URI, host-account audio), but
                    // must still go through the LAN relay data source,
                    // not the resolver.
                    val source = when {
                        uri.scheme == "melox-lan" -> lanAware.createDataSource()
                        bypassCache -> resolving.createDataSource()
                        else -> routing
                    }
                    delegate = source
                    listeners.forEach(source::addTransferListener)
                    if (bypassCache) {
                        // Open the pre-resolved spec directly: re-opening
                        // the melox:// spec resolved a second time, and
                        // preview/degraded results are not in the resolver
                        // LRU, so the whole fallback chain ran twice and
                        // could fail the second time.
                        return source.open(resolvedSpec ?: dataSpec)
                    }
                    // Pin the canonical key (account + URI quality + actual
                    // resolved source identity) on the spec so the
                    // CacheDataSource key factory honors it. A resolver key
                    // already in canonical v3 form wins; legacy resolver
                    // keys embed signed URLs / raw credentials and would
                    // orphan on every resolve, so they are superseded.
                    val sourceIdentity = info?.let {
                        "${it.sourceLabel}:${it.actualQuality?.name ?: "unknown"}" +
                            ":${if (it.matchVerified) "verified" else "unverified"}" +
                            (it.matchedIdentity?.let { id -> ":$id" } ?: "")
                    } ?: "${uri.scheme}://${uri.host.orEmpty()}"
                    // Unresolved (offline, or resolve failed): pin the
                    // complete entry's own key. Deriving a fresh key here
                    // (s=hash("melox://…")) missed the complete entry
                    // entirely, so offline playback of a fully cached
                    // track fell through to the network resolver and
                    // failed, and online it re-downloaded under yet
                    // another variant.
                    val key = resolvedSpec?.key?.takeIf { it.startsWith("v3|u=") }
                        ?: if (info == null && cacheCompleteKey != null) {
                            cacheCompleteKey
                        } else {
                            cacheKeyForUri(uri.toString(), sourceIdentity)
                        }
                    return source.open(dataSpec.buildUpon().setKey(key).build())
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    (delegate ?: error("data source not opened")).read(buffer, offset, length)
                override fun getUri(): android.net.Uri? = delegate?.uri
                override fun getResponseHeaders(): Map<String, List<String>> =
                    delegate?.responseHeaders.orEmpty()
                override fun close() { try { delegate?.close() } finally { delegate = null } }
            }
        }
        mediaPrefetcher = MeloXMediaPrefetcher(
            analysisDirectory = java.io.File(cacheDir, "automix_analysis"),
            dataSourceFactory = cacheRoutingFactory,
            cacheDataSourceFactory = cached,
            cache = playbackCache,
            cacheKeyFactory = { spec ->
                // Must derive the SAME key playback routing pins, source
                // identity included. The bare cacheKeyForUri(uri) form
                // (s=auto) wrote prefetched bytes under a key playback
                // never reads: every prefetch was orphaned and the track
                // re-downloaded on play. Resolution here hits the same
                // resolver LRU the preview/degraded gate just used.
                spec.key?.takeIf { it.isNotBlank() } ?: run {
                    val uri = spec.uri
                    val info = if (uri.scheme == "melox") {
                        runCatching { playbackResolver.resolveDataSpec(spec) }
                            .getOrNull()?.customData as? ResolvedPlaybackInfo
                    } else {
                        null
                    }
                    val sourceIdentity = info?.let {
                        "${it.sourceLabel}:${it.actualQuality?.name ?: "unknown"}" +
                            ":${if (it.matchVerified) "verified" else "unverified"}" +
                            (it.matchedIdentity?.let { id -> ":$id" } ?: "")
                    } ?: "${uri.scheme}://${uri.host.orEmpty()}"
                    cacheKeyForUri(uri.toString(), sourceIdentity)
                }
            },
            // Single metered helper for prefetch + analysis (auto-cache
            // consults the same policy in MeloXDownloadStore).
            isMetered = {
                com.lladlam.melox.core.audio.MeloXNetworkQualityPolicy.isMetered(this)
            },
            allowMeteredPrefetch = {
                com.lladlam.melox.core.audio.MeloXNetworkQualityPolicy
                    .allowMeteredOptionalWork(this)
            },
            isDownloaded = { item -> OfflinePlayback.isDownloaded(this, item) },
            analysisOptedIn = { MeloXAudioAnalysisPreferences.analysisOptedIn(this) },
            // Prefetch must never pin preview/degraded bytes under the
            // full-track cache key (CacheWriter writes whatever it reads).
            previewOrDegradedProvider = { item ->
                val uri = item.localConfiguration?.uri
                if (uri?.scheme == "melox-lan") {
                    // Relay bytes must never be pinned into the cache.
                    true
                } else if (uri == null || uri.scheme != "melox") {
                    false
                } else {
                    val spec = androidx.media3.datasource.DataSpec.Builder()
                        .setUri(uri)
                        .build()
                    val info = runCatching { playbackResolver.resolveDataSpec(spec) }
                        .getOrNull()?.customData as? ResolvedPlaybackInfo
                    info?.bypassCache == true
                }
            },
        )
        // AutoSync aligns lyrics against the same cached bytes the analysis
        // pipeline already materialises. The resolver stays lazy: it only runs
        // when the lyric loader actually decides to generate a timeline.
        com.lladlam.melox.core.autosync.AutoSyncPlaybackBridge.isCurrentTrack = { expected ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                val id = PlaybackTrackIdentity.fromMediaItem(player?.currentMediaItem)
                id != null && "${id.sourceId.value}:${id.value}" == expected
            }
        }
        com.lladlam.melox.core.autosync.AutoSyncPlaybackBridge.audioResolver = { expected ->
            // AutoSync runs on an IO coroutine, but ExoPlayer only allows
            // `currentMediaItem` on its application thread. Reading it off-thread
            // throws, and the throw was swallowed upstream — which looked exactly
            // like "AutoSync never ran". Hop to main for the read only; the
            // (potentially long) materialise stays on the caller's dispatcher.
            val item = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                player?.currentMediaItem
            }
            val id = PlaybackTrackIdentity.fromMediaItem(item)
            if (item == null || id == null || "${id.sourceId.value}:${id.value}" != expected) {
                null
            } else {
                // Never decode the user's playback stream: a hi-res item is tens
                // of MB and takes minutes to decode, while alignment only needs
                // 16 kHz mono. Downgrade to the standard analysis source exactly
                // like the auto-mix pipeline does before materialising anything.
                val analysisItem = item.copyWithStandardAnalysisUri()
                runCatching {
                    mediaPrefetcher.materialize(
                        analysisItem,
                        purpose = MeloXMediaPrefetcher.MaterializePurpose.OtherFeature,
                    )
                }.getOrNull()?.takeIf {
                    com.lladlam.melox.core.autosync.AutoSyncPlaybackBridge.isCurrentTrack?.invoke(expected) == true
                }
            }
        }
        // Offline judgement must find source-specific cache entries:
        // hand OfflinePlayback the actual complete key for a URI under
        // the current account instead of its recomputed legacy identity.
        OfflinePlayback.registerCacheKeyProvider { _, uri ->
            val needle = "|a=${accountKeyComponent()}|"
            MeloXMediaCache.keysForUri(playbackCache.keys, uri)
                .filter { needle in it }
                .firstOrNull { key ->
                    val length = MeloXMediaCache.contentLength(playbackCache, key)
                    length > 0L && playbackCache.isCached(key, 0L, length)
                } ?: cacheKeyForUri(uri)
        }
        mediaSourceFactory = DefaultMediaSourceFactory(this).setDataSourceFactory(cacheRoutingFactory)
        // Logout/account switch while the service was dead: drop the
        // previous account's cached bytes before anything can play them.
        runCatching { checkAccountFingerprintChanged() }

        val active = buildPlayer(managesAudioFocus = shouldManageAudioFocus())
            player = active
        val sessionActivityIntent = Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_NOW_PLAYING
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivity = PendingIntent.getActivity(
            this,
            1001,
            sessionActivityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        mediaSession = MediaSession.Builder(this, active)
            .setSessionActivity(sessionActivity)
            .setCallback(sessionCallback)
            .build()
        publishSystemFavoriteCustomActions()
        refreshNotificationButtons()
        mediaSession?.let { session ->
            runCatching { colorOsLyricsPublisher = ColorOsLyricsPublisher(this, session) }
                .onFailure { Log.w(TAG, "ColorOS lyrics publisher unavailable", it) }
        }
        runCatching { superLyricPublisher = SuperLyricPublisher(active, serviceScope) }
            .onFailure { Log.w(TAG, "SuperLyricApi publisher unavailable", it) }
        MeloXLanRuntime.attach(this, this)
        screenInteractive = getSystemService(PowerManager::class.java)?.isInteractive ?: true
        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenStateReceiver, screenFilter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(screenStateReceiver, screenFilter)
            }
            screenStateReceiverRegistered = true
        }.onFailure { Log.w(TAG, "Unable to register screen state receiver", it) }
        MeloXCastAudioTap.setStateChangeListener {
            handler.post {
                player?.let(::syncAudioOffloadPolicy)
            }
        }
        lanPlayback = buildLanPlayback(active)
        handler.post(lanStateRunnable)
        handler.post { restorePersistedQueue(active) }
        handler.postDelayed(queuePersistRunnable, QUEUE_PERSIST_INTERVAL_MS)
        createLyricsNotificationChannel()
        handler.post(modeMonitor)
        handler.postDelayed({
            player?.currentMediaItem?.let(::ensureBackgroundAnalysisScheduled)
        }, 1_000L)
    }

    /** True while the player is actually producing audio; used by PiP actions. */
    internal fun isPlaybackActive(): Boolean = player?.isPlaying == true

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // This service is exported for MediaSession binding, so any app can
        // also startService() it with our custom actions. A manifest
        // android:permission cannot gate only these actions (it would also
        // block system MediaSession controllers, which cannot hold a
        // signature permission), and onStartCommand has no caller identity
        // to check. The custom actions therefore require a per-process
        // random token that only in-app senders (PiP RemoteActions, the
        // playlist-analysis entry) can embed; foreign intents are ignored.
        // Media-button / MediaSession intents are untouched.
        if (intent?.action in InternalActions &&
            intent?.getStringExtra(EXTRA_INTERNAL_TOKEN) != internalActionToken
        ) {
            Log.w(TAG, "Ignoring unauthenticated internal action: ${intent?.action}")
            return super.onStartCommand(intent, flags, startId)
        }
        when (intent?.action) {
            ACTION_PREVIOUS -> player?.let { player ->
                // Issue #137: 防止高频切歌引发 ExoPlayer 状态混乱
                val nowRealtimeMs = android.os.SystemClock.elapsedRealtime()
                if (nowRealtimeMs - lastSkipRealtimeMs < 300L) return@let
                lastSkipRealtimeMs = nowRealtimeMs
                when {
                    player.repeatMode == Player.REPEAT_MODE_ONE && player.mediaItemCount > 1 ->
                        player.seekToDefaultPosition(
                            if (player.currentMediaItemIndex > 0) player.currentMediaItemIndex - 1
                            else player.mediaItemCount - 1,
                        )
                    player.hasPreviousMediaItem() -> player.seekToPreviousMediaItem()
                    else -> player.seekTo(0L)
                }
            }
            ACTION_NEXT -> player?.let { player ->
                // Issue #137: 防止高频切歌引发 ExoPlayer 状态混乱
                val nowRealtimeMs = android.os.SystemClock.elapsedRealtime()
                if (nowRealtimeMs - lastSkipRealtimeMs < 300L) return@let
                lastSkipRealtimeMs = nowRealtimeMs
                // 与 UI next() 同口径：手动块先归位，下一首才是手动项。
                if (mixStartedAt == 0L) PlaybackCommands.prioritizeManualQueue(player)
                if (player.repeatMode == Player.REPEAT_MODE_ONE && player.mediaItemCount > 1) {
                    player.seekToDefaultPosition(
                        if (player.currentMediaItemIndex + 1 < player.mediaItemCount) {
                            player.currentMediaItemIndex + 1
                        } else 0,
                    )
                } else {
                    player.seekToNextMediaItem()
                }
            }
            ACTION_TOGGLE_PLAYBACK -> player?.let { player ->
                if (player.isPlaying) {
                    player.pause()
                } else {
                    suppressAutoplayAfterRestore = false
                    if (player.playerError != null || player.playbackState == Player.STATE_IDLE) {
                        player.prepare()
                    }
                    player.play()
                }
            }
            ACTION_ANALYZE_PLAYLIST -> {
                val source = intent.getStringExtra(EXTRA_ANALYSIS_SOURCE)?.let(com.lladlam.melox.core.music.model.SourceId::parse)?.builtIn
                val playlistId = intent.getStringExtra(EXTRA_ANALYSIS_PLAYLIST_ID)
                if (source != null && !playlistId.isNullOrBlank()) startPlaylistAnalysis(source, playlistId)
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun startPlaylistAnalysis(source: MusicSource, playlistId: String) {
        if (playlistAnalysisJob?.isActive == true) {
            // A startForegroundService caller is owed startForeground even
            // when analysis is already running and playback has paused.
            if (!analysisForegroundStarted && player?.isPlaying != true) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        startForeground(
                            ANALYSIS_NOTIFICATION_ID,
                            buildPlaylistAnalysisNotification(),
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                        )
                    } else {
                        startForeground(ANALYSIS_NOTIFICATION_ID, buildPlaylistAnalysisNotification())
                    }
                    analysisForegroundStarted = true
                }.onFailure { Log.w(TAG, "Analysis FGS start failed", it) }
            }
            return
        }
        if (player?.isPlaying != true) {
            val notification = buildPlaylistAnalysisNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    ANALYSIS_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(ANALYSIS_NOTIFICATION_ID, notification)
            }
            analysisForegroundStarted = true
        }
        playlistAnalysisJob = serviceScope.launch(Dispatchers.IO) {
            runCatching {
                val items = if (source == MusicSource.Netease) {
                    val cookie = { NeteaseSessionStore.readCookie(this@MeloXPlaybackService) }
                    NeteaseLibraryClient(cookieProvider = cookie)
                        .playlistDetailBlocking(playlistId.toLong()).songs
                        .map { song -> PlaybackCommands.mediaItemFor(song, MusicQuality.Standard) }
                } else {
                    val provider = MeloXMusicProviders.create(this@MeloXPlaybackService).require(source)
                    val summary = MusicPlaylistSummary(MusicResourceId(source, playlistId), "")
                    val capability = provider as? PlaylistCapability
                        ?: error("${source.displayName} 当前没有歌单详情能力")
                    capability.playlistDetail(summary, page = 1, pageSize = 500).tracks.map { track ->
                        ProviderPlaybackCommands.mediaItemFor(
                            track = track,
                            neteaseQuality = MusicQuality.Standard,
                            qualityTier = AudioQualityTier.Standard,
                        )
                    }
                }
                val pendingItems = items.filterNot { item ->
                    autoMixAnalyzer.hasPersistentFullAnalysis(item.mediaId)
                }
                MeloXAudioAnalysisRuntime.start(items.size, items.size - pendingItems.size)
                postPlaylistAnalysisNotification()
                val permits = Semaphore(2)
                coroutineScope {
                    pendingItems.map { item ->
                        async(Dispatchers.IO) {
                            permits.withPermit {
                                val failed = runCatching {
                                    val standardItem = item.copyWithStandardAnalysisUri()
                                    // Explicit user request: never metered-blocked,
                                    // never killed by a prefetch cancel.
                                    mediaPrefetcher.cache(
                                        standardItem,
                                        purpose = MeloXMediaPrefetcher.CachePurpose.ExplicitUserRequest,
                                    )
                                    val file = mediaPrefetcher.materialize(standardItem, purpose = MeloXMediaPrefetcher.MaterializePurpose.ExplicitUserRequest)
                                    MeloXAudioAnalysisLoad.begin()
                                    try {
                                        val uri = android.net.Uri.fromFile(file)
                                        autoMixAnalyzer.analyze(item.mediaId, uri, 0L, Long.MAX_VALUE, explicitUserRequest = true)
                                    } finally {
                                        MeloXAudioAnalysisLoad.end()
                                        file.delete()
                                    }
                                }.onFailure { Log.w(TAG, "Playlist analysis failed", it) }.isFailure
                                MeloXAudioAnalysisRuntime.advance(failed)
                                val progress = MeloXAudioAnalysisRuntime.progress.value
                                Log.i(TAG, "Playlist analysis progress: ${progress.completed}/${items.size}")
                                postPlaylistAnalysisNotification()
                            }
                        }
                    }.awaitAll()
                }
            }.onFailure {
                Log.e(TAG, "Playlist audio analysis failed", it)
                postPlaylistAnalysisNotification(failed = true)
            }
            if (MeloXAudioAnalysisRuntime.progress.value.total > 0) {
                postPlaylistAnalysisNotification(completed = true)
            }
            withContext(Dispatchers.Main.immediate) {
            if (analysisForegroundStarted && player?.isPlaying != true) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(Service.STOP_FOREGROUND_DETACH)
                } else {
                    @Suppress("DEPRECATION")
                    stopForeground(false)
                }
                analysisForegroundStarted = false
            }
            playlistAnalysisJob = null
            }
        }
    }

    private fun postPlaylistAnalysisNotification(
        completed: Boolean = false,
        failed: Boolean = false,
    ) {
        getSystemService(NotificationManager::class.java).notify(
            ANALYSIS_NOTIFICATION_ID,
            buildPlaylistAnalysisNotification(completed, failed),
        )
    }

    private fun buildPlaylistAnalysisNotification(
        completed: Boolean = false,
        failed: Boolean = false,
    ): android.app.Notification {
        val progress = MeloXAudioAnalysisRuntime.progress.value
        val title = when {
            failed -> "歌曲分析失败"
            completed -> "歌曲分析完成"
            else -> "正在提前分析歌曲"
        }
        val detail = if (completed || failed) {
            "已完成 ${progress.completed}/${progress.total} 首${if (progress.failed > 0) "，失败 ${progress.failed} 首" else ""}"
        } else {
            "正在并列分析 2 首 · ${progress.completed}/${progress.total}"
        }
        val intent = PendingIntent.getActivity(
            this,
            ANALYSIS_NOTIFICATION_ID,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, ANALYSIS_NOTIFICATION_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_popup_sync)
                .setContentTitle(title)
                .setContentText(detail)
                .setContentIntent(intent)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setOngoing(!completed && !failed)
                .setAutoCancel(completed || failed)
                .setProgress(
                    progress.total.coerceAtLeast(1),
                    progress.completed.coerceIn(0, progress.total.coerceAtLeast(1)),
                    false,
                )
                .build()
    }

    private fun scheduleBackgroundAnalysis(item: MediaItem) {
        if (suppressAutoplayAfterRestore) return
        if (!MeloXAudioAnalysisPreferences.backgroundAnalysisAllowed(this)) return
        backgroundAnalysisScheduledId = item.mediaId
        Log.i(TAG, "Background audio analysis scheduled: ${item.mediaId}")
        backgroundAnalysisJob?.cancel()
        backgroundAnalysisJob = serviceScope.launch(Dispatchers.IO) {
            // Whole body wrapped: analysis must never take the service down.
            runCatching {
            delay(10_000L)
            val currentMediaId = withContext(Dispatchers.Main.immediate) {
                player?.currentMediaItem?.mediaId
            }
            if (currentMediaId != item.mediaId) return@launch
            if (autoMixAnalyzer.hasPersistentFullAnalysis(item.mediaId) ||
                autoMixAnalyzer.hasPersistentAnalysis(item.mediaId)
            ) {
                Log.i(TAG, "Background audio analysis cached: ${item.mediaId}")
                return@launch
            }
            val independent = MeloXAudioAnalysisPreferences.independentLineEnabled(this@MeloXPlaybackService)
            val analysisItem = if (independent) item.copyWithStandardAnalysisUri() else item
            runCatching {
                // Analysis fill, not prefetch: a transition's cancelPrefetch
                // must not kill it (metered gate still applies inside).
                mediaPrefetcher.cache(
                    analysisItem,
                    purpose = MeloXMediaPrefetcher.CachePurpose.Analysis,
                )
                val file = mediaPrefetcher.materialize(analysisItem)
                try {
                    val uri = android.net.Uri.fromFile(file)
                    autoMixAnalyzer.analyze(item.mediaId, uri, 0L, ANALYSIS_WINDOW_MS)
                    autoMixAnalyzer.analyze(item.mediaId, uri, -ANALYSIS_WINDOW_MS, ANALYSIS_WINDOW_MS)
                } finally {
                    file.delete()
                    if (independent) mediaPrefetcher.remove(analysisItem)
                }
            }.onSuccess { Log.i(TAG, "Background audio analysis ready: ${item.mediaId}") }
                .onFailure { Log.w(TAG, "Background audio analysis failed: ${item.mediaId}", it) }
            }.onFailure { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                Log.w(TAG, "Background audio analysis failed: ${item.mediaId}", error)
            }
        }
    }

    private fun scheduleSmartQueueNext(sourceId: String) {
        if (suppressAutoplayAfterRestore) return
        if (!MeloXPlaybackModePreferences.smartQueue(this)) return
        if (!MeloXPlaybackModePreferences.autoMix(this)) return
        val active = player ?: return
        // ExoPlayer may only be queried from its application thread. Capture
        // immutable MediaItem snapshots here on main before starting IO work.
        val currentItem = active.currentMediaItem ?: return
        if (currentItem.mediaId != sourceId) return
        val snapshot = MeloXSmartQueueBuilder.snapshot()
        if (snapshot.items.isEmpty()) return
        if (smartQueueGeneration != snapshot.generation) {
            smartQueueJob?.cancel()
            smartQueueGeneration = snapshot.generation
            // 分析范围（池）：只纳入「当前这首 + 后面最靠前的 N 首」，历史条目永远不会轮到
            // 播放、不纳入。真正的下载/分析按滚动窗口进行（见 ensureSmartQueueAnalysis）——
            // 不在开播时一次性全量拉取：换一个歌单就是几十次整曲请求，既慢又容易触发上游
            // 风控/限流。没分析的条目留在时间线里按原顺序播（bestAnalyzedMatch 只认 analyses）。
            val limit = currentAutoMixSettings().smartQueueAnalysisLimit
            val targets = if (limit < 0) snapshot.futureItems else snapshot.futureItems.take(limit)
            val analysisTargets = targets.mapTo(mutableSetOf()) { it.mediaId }
            analysisTargets += currentItem.mediaId
            MeloXSmartQueueBuilder.setAnalysisTargets(snapshot.generation, analysisTargets)
            Log.i(
                TAG,
                "Smart Queue analysis pool: ${analysisTargets.size} track(s) " +
                    "of ${snapshot.items.size} remaining candidates (limit=$limit)",
            )
        }
        ensureSmartQueueAnalysis(active, snapshot.generation, sourceId)
        smartQueueSourceId = sourceId
        commitSmartQueueChain(snapshot.generation, sourceId)
    }

    /**
     * 滚动预分析：保证播放位置往后 [SMART_QUEUE_ANALYSIS_WINDOW] 首以内、尚未分析过的候选
     * 得到分析，随播放推进逐首补齐。已分析过的曲目命中持久缓存、不会重复下载，因此
     * 换歌单/开播只花窗口内几次请求，而不是按「分析上限」一次性全量请求。
     */
    private fun ensureSmartQueueAnalysis(active: ExoPlayer, generation: Long, sourceId: String) {
        // A running job only blocks the same queue generation. After a
        // generation change the old job has just been cancelled; waiting for
        // its cancellation to settle here would leave the new queue without
        // analysis until the next track transition.
        if (smartQueueJob?.isActive == true && smartQueueJobGeneration == generation) return
        val current = active.currentMediaItemIndex
        if (current !in 0 until active.mediaItemCount) return
        val end = minOf(current + SMART_QUEUE_ANALYSIS_WINDOW, active.mediaItemCount - 1)
        val window = (current..end)
            .map(active::getMediaItemAt)
            .distinctBy(MediaItem::mediaId)
            .filter { MeloXSmartQueueBuilder.needsAnalysis(generation, it.mediaId) }
        if (window.isEmpty()) return
        smartQueueJobGeneration = generation
        smartQueueJob = serviceScope.launch(Dispatchers.IO) {
            val limiter = Semaphore(SMART_QUEUE_ANALYSIS_CONCURRENCY)
            coroutineScope {
                window.forEach { item ->
                    launch {
                        limiter.withPermit {
                            runCatching { analyzeSmartQueueItem(item) }
                                .onSuccess { analysis ->
                                    MeloXSmartQueueBuilder.recordAnalysis(generation, item.mediaId, analysis)
                                    Log.i(
                                        TAG,
                                        "Smart Queue analysis ready: ${item.mediaId}, " +
                                            "bpm=${"%.1f".format(analysis.bpm)}, " +
                                            "confidence=${"%.3f".format(analysis.confidence)}",
                                    )
                                    withContext(Dispatchers.Main.immediate) {
                                        commitSmartQueueChain(generation, sourceId)
                                    }
                                }
                                .onFailure {
                                    if (it is kotlinx.coroutines.CancellationException) throw it
                                    MeloXSmartQueueBuilder.recordFailure(generation, item.mediaId)
                                    Log.w(TAG, "Smart Queue analysis failed: ${item.mediaId}", it)
                                }
                        }
                    }
                }
            }
            withContext(Dispatchers.Main.immediate) {
                commitSmartQueueChain(generation, sourceId)
            }
        }
    }

    private fun commitSmartQueueChain(expectedGeneration: Long, initialSourceId: String) {
        val active = player ?: return
        if (!MeloXPlaybackModePreferences.smartQueue(this) || !MeloXPlaybackModePreferences.autoMix(this)) return
        if (MeloXSmartQueueBuilder.snapshot().generation != expectedGeneration) return
        if (active.mediaItemCount == 0 || mixStartedAt > 0L) return

        // 整首歌单**已经**在时间线里（playQueue 全量 setMediaItems），这里只做重排：
        // 每次都把匹配搬进「上一首之后」，而不是往末尾堆——堆末尾的话播放仍按原顺序
        // 走，智能队列等于没生效。不再 addMediaItem：那会把候选扣在池外，队列面板
        // （按 mediaItemCount 建）看着就是空的。
        // 断点续排：`tailMediaId()` 是消费顺序的最后一首，从它的当前位置继续延伸；
        // 若用户手动跳到链之后，就丢弃旧链尾，从当前播放项重新起链。
        //
        // ★ 手动块（「添加到下一首」）是硬边界：链匹配只能插到手动块**之后**。
        // 旧实现 insertAt = chainStart+1，chainStart 停在当前曲时整条已分析链
        // 会逐首插到手动项前面，把它顶到链尾——用户看到的就是「下一首失效」。
        // modeMonitor 每 100 ms 调一次本函数，而把手动块拉回队首的
        // prioritizeManualQueue 只在 1 s 维护 tick 跑，手动项大半时间被压在
        // 链后；AutoMix 预备 deck 镜像到的也可能是被压后的顺序。
        PlaybackCommands.prioritizeManualQueue(active)
        val current = active.currentMediaItemIndex.coerceIn(0, active.mediaItemCount - 1)
        var manualEnd = current
        while (manualEnd + 1 < active.mediaItemCount &&
            active.getMediaItemAt(manualEnd + 1).mediaMetadata.extras
                ?.getString(PlaybackCommands.QUEUE_ORIGIN_KEY) ==
            PlaybackCommands.QUEUE_ORIGIN_MANUAL
        ) {
            manualEnd += 1
        }
        // 链尾按 entry key 定位，不按 mediaId 首个出现：同一首歌在历史里
        // 出现过时 indexOfFirst 会指到历史位置，chainStart 退回当前曲，
        // 于是每 tick 都把链重新插到手动块前面（与上面的顶压叠加）。
        val tailKey = MeloXSmartQueueBuilder.tailEntryKey()
        val tailPosition = tailKey?.let { key ->
            (current until active.mediaItemCount).firstOrNull { index ->
                MeloXSmartQueueBuilder.keyOf(active.getMediaItemAt(index)) == key
            }
        } ?: current
        val chainStart = tailPosition.coerceAtLeast(current)
        var sourceId = active.getMediaItemAt(chainStart).mediaId
        var insertAt = maxOf(chainStart, manualEnd) + 1

        while (insertAt <= active.mediaItemCount - 1) {
            val match = MeloXSmartQueueBuilder.bestAnalyzedMatch(expectedGeneration, sourceId) ?: break
            val consumed = MeloXSmartQueueBuilder.consume(expectedGeneration, match.item.mediaId) ?: break
            // 消费项按 entry key 在 insertAt 之后定位：按 mediaId 全队首个
            // 出现会把历史/当前同名 occurrence 搬进未来（队列错乱、当前
            // 索引漂移），手动复制当前曲时必中。
            val consumedKey = MeloXSmartQueueBuilder.keyOf(consumed)
            val from = (insertAt until active.mediaItemCount).firstOrNull { index ->
                MeloXSmartQueueBuilder.keyOf(active.getMediaItemAt(index)) == consumedKey
            } ?: (insertAt until active.mediaItemCount).firstOrNull { index ->
                active.getMediaItemAt(index).mediaId == consumed.mediaId
            } ?: -1
            if (from < 0) break
            if (from != insertAt) active.moveMediaItem(from, insertAt)
            // 混音目标 deck 是 prepareIncoming 整份拷贝的，镜像同一次搬移，交接后顺序一致。
            val incoming = incomingPlayer
            if (preparedMixSourceId != null && incoming != null) {
                runCatching {
                    val at = (insertAt until incoming.mediaItemCount).firstOrNull { index ->
                        MeloXSmartQueueBuilder.keyOf(incoming.getMediaItemAt(index)) == consumedKey
                    } ?: (insertAt until incoming.mediaItemCount).firstOrNull { index ->
                        incoming.getMediaItemAt(index).mediaId == consumed.mediaId
                    } ?: -1
                    if (at >= 0 && insertAt <= incoming.mediaItemCount - 1 && at != insertAt) {
                        incoming.moveMediaItem(at, insertAt)
                    }
                }
            }
            Log.i(
                TAG,
                "Smart Queue reordered ${match.reason} match: ${consumed.mediaId}, " +
                    "source=$sourceId bpm=${"%.1f".format(match.analysis.bpm)}, " +
                    "tempoDistance=${"%.1f".format(match.tempoDistance)}, " +
                    "confidence=${"%.3f".format(match.analysis.confidence)}",
            )
            sourceId = consumed.mediaId
            insertAt++
        }
    }

    private suspend fun analyzeSmartQueueItem(item: MediaItem): MeloXAutoMixTrackAnalysis {
        val standardItem = item.copyWithStandardAnalysisUri()
        MeloXAudioAnalysisLoad.begin()
        return try {
            analyzeFullTrack(standardItem, standardItem.analysisSongId())
        } finally {
            MeloXAudioAnalysisLoad.end()
        }
    }

    /**
     * 整曲分析（0..MAX 窗口）：已持久化的结果直接复用——不下载、不解码；缺失时才按
     * 标准音质落盘分析一次。已分析过的曲目重复播放/换歌单不会再产生下载请求。
     */
    private suspend fun analyzeFullTrack(item: MediaItem, songId: Long): MeloXAutoMixTrackAnalysis {
        autoMixAnalyzer.persistentFullAnalysis(item.mediaId)?.let { return it }
        val file = mediaPrefetcher.materialize(item)
        return try {
            autoMixAnalyzer.analyze(
                identity = item.mediaId,
                uri = android.net.Uri.fromFile(file),
                windowStartMs = 0L,
                windowDurationMs = Long.MAX_VALUE,
            )
        } finally {
            file.delete()
        }
    }

    private fun ensureBackgroundAnalysisScheduled(item: MediaItem) {
        if (backgroundAnalysisScheduledId == item.mediaId) return
        scheduleBackgroundAnalysis(item)
    }

    private fun MediaItem.copyWithStandardAnalysisUri(): MediaItem {
        val uri = localConfiguration?.uri ?: return this
        val standard = uri.buildUpon().clearQuery().apply {
            uri.queryParameterNames.forEach { name ->
                if (name != "quality" && name != "qualityTier") {
                    uri.getQueryParameters(name).forEach { value -> appendQueryParameter(name, value) }
                }
            }
            appendQueryParameter("quality", "standard")
            appendQueryParameter("qualityTier", "Standard")
        }.build()
        return buildUpon().setUri(standard).build()
    }

    private fun MediaItem.analysisSongId(): Long = mediaId.toLongOrNull() ?: run {
        // 32-bit hashCode collisions cross-wire BPM/cut points between
        // sources; use the first 8 bytes of SHA-256 of the full mediaId.
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(mediaId.toByteArray())
        var value = 0L
        for (i in 0 until 8) value = (value shl 8) or (digest[i].toLong() and 0xff)
        value
    }

    private fun buildPlayer(
        managesAudioFocus: Boolean,
        observesSession: Boolean = managesAudioFocus,
    ): ExoPlayer {
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setAudioProcessors(arrayOf(MeloXCastAudioProcessor(tapAudio = observesSession)))
                // Media3's float sink bypasses the custom PCM processor chain.
                .setEnableFloatOutput(false)
                .setEnableAudioTrackPlaybackParams(false)
                .build()

            override fun buildAudioRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                audioSink: AudioSink,
                eventHandler: Handler,
                eventListener: AudioRendererEventListener,
                out: ArrayList<Renderer>,
            ) {
                super.buildAudioRenderers(
                    context,
                    // Force OFF: with the extension mode ON, DefaultRenderersFactory
                    // reflectively finds androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
                    // on the classpath (the Jellyfin artifact) and adds it too, which
                    // would decode every format twice. The renderer is added explicitly
                    // below instead.
                    DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF,
                    QtiFlacDecoderWorkaround.mediaCodecSelector,
                    enableDecoderFallback,
                    audioSink,
                    eventHandler,
                    eventListener,
                    out,
                )
                // Software fallback after the platform decoders: only takes formats
                // no MediaCodec decoder handles, e.g. FLAC once the broken QTI
                // decoder is hidden. Android 8.1 and older are the only affected
                // versions; avoid constructing (and loading the native library for)
                // this renderer on newer devices.
                // Software fallback on all versions (ALAC/APE/etc. where the
                // platform has no decoder); platform renderers stay first.
                runCatching { out.add(FfmpegAudioRenderer(eventHandler, eventListener, audioSink)) }
            }
        }
        renderersFactory.setEnableDecoderFallback(true)
        return ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(15_000, 60_000, 2_500, 5_000)
                    .setBackBuffer(30_000, true)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build(),
            )
            .build()
            .apply {
                setAudioAttributes(audioAttributes, managesAudioFocus)
                setHandleAudioBecomingNoisy(
                    MeloXSettingsPreferences.boolean(this@MeloXPlaybackService, "playback_pause_on_noisy", true),
                )
                // Issue #130: 恢复上次的播放顺序
                repeatMode = MeloXPlaybackModePreferences.repeatMode(this@MeloXPlaybackService)
                if (observesSession) {
                    addListener(playerListener)
                    addAudioOffloadListener(
                        object : ExoPlayer.AudioOffloadListener {
                            override fun onSleepingForOffloadChanged(isSleepingForOffload: Boolean) {
                                Log.i(TAG, "Audio offload sleeping=$isSleepingForOffload")
                            }
                        },
                    )
                    applyAudioOffloadPolicy(
                        target = this,
                        allowOffload = shouldAllowAudioOffload(),
                    )
                }
            }
    }

    /** 仅在未启用局域网投屏、未启用 USB 独占且未进行 AutoMix 淡入淡出时允许硬件音频直通。 */
    private fun shouldAllowAudioOffload(): Boolean =
        !MeloXCastAudioTap.needsPcmPipeline() && mixStartedAt == 0L

    private fun syncAudioOffloadPolicy(target: ExoPlayer) {
        val allow = shouldAllowAudioOffload()
        if (audioOffloadAllowed == allow) return
        applyAudioOffloadPolicy(target, allow)
    }

    private fun applyAudioOffloadPolicy(target: ExoPlayer, allowOffload: Boolean) {
        audioOffloadAllowed = allowOffload
        val offloadPrefs = TrackSelectionParameters.AudioOffloadPreferences.Builder()
            .setAudioOffloadMode(
                if (allowOffload) {
                    TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
                } else {
                    TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
                },
            )
            .setIsGaplessSupportRequired(false)
            .setIsSpeedChangeSupportRequired(false)
            .build()
        target.trackSelectionParameters = target.trackSelectionParameters
            .buildUpon()
            .setAudioOffloadPreferences(offloadPrefs)
            .build()
        Log.i(TAG, "Audio offload policy updated: enabled=$allowOffload")
    }

    private fun buildLanPlayback(active: Player): MeloXLanPlayback {
        val item = active.currentMediaItem
        val metadata = item?.mediaMetadata
        val identity = PlaybackTrackIdentity.fromMediaItem(item)
        return MeloXLanPlayback(
            playing = active.playWhenReady,
            title = metadata?.title?.toString().orEmpty(),
            artist = metadata?.artist?.toString().orEmpty(),
            album = metadata?.albumTitle?.toString().orEmpty(),
            artworkUrl = metadata?.artworkUri?.toString(),
            positionMs = active.currentPosition.coerceAtLeast(0L),
            durationMs = active.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L,
            volume = (active.volume * 100f).toInt().coerceIn(0, 100),
            trackId = identity?.let { "${it.sourceId.value}:${it.value}" },
            source = identity?.sourceId?.value,
            index = active.currentMediaItemIndex,
            queueLength = active.mediaItemCount,
            canNext = active.hasNextMediaItem(),
            canPrevious = active.hasPreviousMediaItem() || active.currentPosition > 0L,
            ready = active.playbackState == Player.STATE_READY,
            ended = active.playbackState == Player.STATE_ENDED ||
                (!active.playWhenReady && active.duration > 0L && active.currentPosition >= active.duration - 100L),
            sampleTimeMs = System.currentTimeMillis(),
            repeatMode = active.repeatMode,
            shuffle = MeloXPlaybackModePreferences.shuffle(this),
        )
    }

    override fun snapshot(): MeloXLanPlayback = lanPlayback

    override suspend fun dlnaSource(): com.lladlam.melox.dlna.DlnaMediaSource? {
        val captured = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            val active = player ?: return@withContext null
            val item = active.currentMediaItem ?: return@withContext null
            val uri = item.localConfiguration?.uri ?: return@withContext null
            Triple(item, uri, buildLanPlayback(active))
        } ?: return null
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val spec = playbackResolver.resolveDataSpec(androidx.media3.datasource.DataSpec.Builder()
                .setUri(captured.second).build())
            val state = captured.third
            val mime = captured.first.localConfiguration?.mimeType ?: when (spec.uri.lastPathSegment?.substringAfterLast('.')?.lowercase()) {
                "flac" -> "audio/flac"; "m4a", "aac" -> "audio/mp4"; "wav" -> "audio/wav"
                "ogg", "opus" -> "audio/ogg"; else -> "audio/mpeg"
            }
            com.lladlam.melox.dlna.DlnaMediaSource(spec.uri.toString(), spec.httpRequestHeaders, state.title,
                state.artist, state.album, state.artworkUrl, state.durationMs, state.positionMs,
                state.trackId ?: captured.first.mediaId, mime)
        }
    }

    override fun queueSnapshot(): List<MeloXLanTrack> = lanQueue

    private fun readLanQueue(active: Player): List<MeloXLanTrack> {
        return buildList {
            for (index in 0 until active.mediaItemCount) {
                val item = active.getMediaItemAt(index)
                val metadata = item.mediaMetadata
                val track = com.lladlam.melox.lan.meloXLanTrackFromMediaItem(
                    mediaId = item.mediaId,
                    title = metadata.title?.toString().orEmpty(),
                    artist = metadata.artist?.toString().orEmpty(),
                    album = metadata.albumTitle?.toString().orEmpty(),
                    artworkUrl = metadata.artworkUri?.toString(),
                    durationMs = metadata.extras?.getLong(
                        PlaybackTrackIdentity.DurationMsExtra,
                        0L,
                    ) ?: 0L,
                ) ?: continue
                add(track)
            }
        }
    }

    override fun currentTrack(): MeloXLanTrack? {
        // LAN transfer calls this from IO; ExoPlayer is confined to this service's
        // main looper, so read the immutable media snapshot there.
        val player = player ?: return null
        val snapshot = if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            runCatching { player.currentMediaItem to player.duration }.getOrNull()
        } else {
            val latch = java.util.concurrent.CountDownLatch(1)
            var value: Pair<androidx.media3.common.MediaItem?, Long>? = null
            handler.post {
                value = runCatching { player.currentMediaItem to player.duration }.getOrNull()
                latch.countDown()
            }
            if (!latch.await(2, java.util.concurrent.TimeUnit.SECONDS)) return null
            value
        } ?: return null
        val item = snapshot.first ?: return null
        val metadata = item.mediaMetadata
        return com.lladlam.melox.lan.meloXLanTrackFromMediaItem(
            mediaId = item.mediaId,
            title = metadata.title?.toString().orEmpty(),
            artist = metadata.artist?.toString().orEmpty(),
            album = metadata.albumTitle?.toString().orEmpty(),
            artworkUrl = metadata.artworkUri?.toString(),
            durationMs = snapshot.second.takeIf { it > 0L && it != C.TIME_UNSET }
                ?: metadata.extras?.getLong(PlaybackTrackIdentity.DurationMsExtra, 0L)
                ?: 0L,
        )
    }

    override fun control(command: String, positionMs: Long?, volume: Int?): Boolean {
        handler.post {
            val active = player ?: return@post
            when (command) {
                "play" -> if (!active.playWhenReady) {
                    suppressAutoplayAfterRestore = false
                    active.play()
                }
                "pause" -> active.pause()
                "toggle" -> if (active.isPlaying) active.pause() else {
                    suppressAutoplayAfterRestore = false
                    active.play()
                }
                "next" -> if (active.hasNextMediaItem()) active.seekToNextMediaItem()
                "dlna.previous" -> if (active.hasPreviousMediaItem()) active.seekToPreviousMediaItem()
                "together.next" -> if (active.hasNextMediaItem()) {
                    active.seekToNextMediaItem()
                    active.playWhenReady = true
                }
                "previous" -> {
                    if (active.currentPosition >= 5_000L) {
                        active.seekTo(0L)
                    } else if (active.hasPreviousMediaItem()) {
                        active.seekToPreviousMediaItem()
                    }
                }
                "seek" -> positionMs?.let { active.seekTo(it.coerceAtLeast(0L)) }
                "volume" -> volume?.let { active.volume = it.coerceIn(0, 100) / 100f }
            }
        }
        return true
    }

    override fun transfer(
        track: MeloXLanTrack,
        queue: List<MeloXLanTrack>,
        positionMs: Long,
    ): Boolean {
        if (track.source != "netease") return false
        val song = track.toSearchSong() ?: return false
        val songs = queue.mapNotNull { it.toSearchSong() }.ifEmpty { listOf(song) }
        val selected = songs.firstOrNull { it.id == song.id } ?: song
        val fullQueue = if (songs.any { it.id == selected.id }) songs else listOf(selected) + songs
        handler.post {
            PlaybackCommands.playQueue(
                context = this,
                songs = fullQueue,
                selectedSongId = selected.id,
                startPositionMs = positionMs.coerceAtLeast(0L),
            )
        }
        return true
    }

    override fun startCast(format: MeloXLanCastFormat): MeloXLanCastHandshake? {
        lanCastReceiver?.stop()
        lanCastReceiver = null
        val receiver = MeloXLanCastReceiver(serviceScope)
        val handshake = receiver.start(format) ?: return null
        lanCastReceiver = receiver
        handler.post { player?.pause() }
        return handshake
    }

    override fun stopCast() {
        lanCastReceiver?.stop()
        lanCastReceiver = null
    }

    override fun startTogether(
        queue: List<MeloXLanTrack>,
        index: Int,
        positionMs: Long,
        playing: Boolean,
        relay: com.lladlam.melox.lan.MeloXLanRelay?,
        sameDevice: Boolean,
    ): Boolean {
        if (relay != null) {
            // Relay baseUrl is peer-supplied: private LAN hosts are the whole
            // point, but loopback/link-local/metadata targets, embedded
            // userinfo and path/query smuggling are rejected. Hostnames are
            // re-checked after DNS resolution in MeloXLanRelayDataSource.
            val guard = com.lladlam.melox.core.network.SsrfGuard
            val relayUri = runCatching { java.net.URI(relay.baseUrl.trim()) }.getOrNull()
                ?: return false
            if (!guard.isAllowedLiteralUrl(relay.baseUrl, com.lladlam.melox.core.network.SsrfGuard.Policy.LanPeer) ||
                (relayUri.path ?: "") !in setOf("", "/") || relayUri.query != null ||
                relayUri.fragment != null
            ) return false
            val relayHost = relayUri.host ?: return false
            val base = (if (':' in relayHost) "[$relayHost]" else relayHost) +
                if (relayUri.port > 0) ":${relayUri.port}" else ""
            var relayable = 0
            val items = queue.map { track ->
                // Source-aware: only NetEase tracks with a numeric id get
                // a relay URI. Other tracks keep their queue slot (index
                // alignment with the host) as explicitly unavailable
                // instead of failing the whole session or, worse,
                // resolving a same-id NetEase song.
                val songId = track.takeIf {
                    it.source.equals("netease", ignoreCase = true)
                }?.id?.toLongOrNull()?.takeIf { it > 0L }
                if (songId != null) relayable++
                val uri = if (songId != null) {
                    "melox-lan://$base/audio?token=" +
                        java.net.URLEncoder.encode(relay.token, "UTF-8") +
                        "&songId=$songId"
                } else {
                    "melox-lan-unavailable://${track.source}/${track.id}"
                }
                MediaItem.Builder()
                    .setUri(uri)
                    .setMediaId(track.id)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(track.title.ifBlank { "未知歌曲" })
                            .setArtist(track.artist.ifBlank { "未知歌手" })
                            .setAlbumTitle(track.album)
                            .apply {
                                // Peer-supplied artwork gets the same literal
                                // policy; non-HTTP artwork (local content) is
                                // left as-is.
                                track.artworkUrl?.takeIf { artwork ->
                                    !(artwork.startsWith("http://", true) ||
                                        artwork.startsWith("https://", true)) ||
                                        guard.isAllowedLiteralUrl(artwork, com.lladlam.melox.core.network.SsrfGuard.Policy.LanPeer)
                                }?.let { setArtworkUri(android.net.Uri.parse(it)) }
                            }
                            .build(),
                    )
                    .build()
            }
            if (relayable == 0) return false
            if (items.isEmpty()) return false
            handler.post {
                val active = player ?: return@post
                // Together takeover replaces the timeline: cancel any
                // prepared/running mix first or its incoming deck would
                // be promoted over the together queue.
                cancelPreparedMix()
                savePreTogetherQueue(active)
                if (!togetherActive) runCatching { MeloXPlaybackQueueStore.saveTogetherSnapshot(this, active) }
                togetherActive = true
                lanTogetherSharesDevice = sameDevice
                applyAudioFocusPolicy(active)
                lanTogetherLastSeekAtMs = android.os.SystemClock.elapsedRealtime()
                active.setMediaItems(items, index.coerceIn(0, items.lastIndex), positionMs.coerceAtLeast(0L))
                active.prepare()
                if (playing) active.play() else active.pause()
            }
            return true
        }
        val songs = queue.mapNotNull { it.toSearchSong() }
        if (songs.isEmpty()) return false
        handler.post {
            val active = player ?: return@post
            cancelPreparedMix()
            savePreTogetherQueue(active)
            if (!togetherActive) runCatching { MeloXPlaybackQueueStore.saveTogetherSnapshot(this, active) }
            togetherActive = true
            lanTogetherSharesDevice = sameDevice
            applyAudioFocusPolicy(active)
            lanTogetherLastSeekAtMs = android.os.SystemClock.elapsedRealtime()
            active.setMediaItems(songs.map { PlaybackCommands.mediaItemFor(it) }, index.coerceIn(0, songs.lastIndex), positionMs.coerceAtLeast(0L))
            active.prepare()
            active.playWhenReady = playing
        }
        return true
    }

    override fun stopTogether() {
        handler.post {
            lanPreparing = false
            lanCommit?.let(handler::removeCallbacks)
            lanCommit = null
            setTogetherBarrier(false)
            player?.let { active ->
                cancelPreparedMix()
                active.pause()
                active.setPlaybackSpeed(1f)
                lanTogetherSharesDevice = false
                togetherActive = false
                applyAudioFocusPolicy(active)
                val snapshot = runCatching { MeloXPlaybackQueueStore.readTogetherSnapshot(this) }.getOrNull()
                if (snapshot?.queue != null && snapshot.queue.items.isNotEmpty()) {
                    savedPreTogetherQueue = null
                    MeloXPlaybackModePreferences.restoreSnapshot(this, snapshot.modes)
                    active.setMediaItems(
                        snapshot.queue.items,
                        snapshot.queue.index.coerceIn(0, snapshot.queue.items.lastIndex),
                        snapshot.queue.positionMs,
                    )
                    active.repeatMode = snapshot.modes.repeatMode
                    active.prepare()
                    active.pause()
                } else {
                    // Empty/missing queue snapshot: modes still restore in
                    // full (shuffle/autoplay/autoMix/smart/heart/repeat),
                    // not just the in-memory repeat mode.
                    restorePreTogetherQueue(active)
                    if (snapshot != null) {
                        MeloXPlaybackModePreferences.restoreSnapshot(this, snapshot.modes)
                        active.repeatMode = snapshot.modes.repeatMode
                    }
                }
                runCatching { MeloXPlaybackQueueStore.clearTogetherSnapshot(this) }
            }
        }
    }

    override fun applyTogetherState(positionMs: Long, playing: Boolean, index: Int) {
        correctTogether(positionMs, playing, index, late = false)
    }

    override fun applyTogetherMode(repeatMode: Int, shuffle: Boolean) {
        handler.post {
            if (!togetherActive) return@post
            val active = player ?: return@post
            // Guest follows the host's repeat mode. Shuffle is already
            // materialised in the host queue order the guest received, so
            // flipping the local shuffle preference would only reshuffle
            // on wrap and leak into post-together playback; it is
            // deliberately not applied (host order is authoritative).
            val mode = repeatMode.coerceIn(
                Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ALL,
            )
            if (active.repeatMode != mode) active.repeatMode = mode
        }
    }

    override fun correctTogether(positionMs: Long, playing: Boolean, index: Int, late: Boolean, forceSeek: Boolean) {
        handler.post {
            // Stale together corrections must never seek/pause local
            // playback after the session ended or a local queue took over.
            if (!togetherActive) return@post
            val active = player ?: return@post
            if (lanPreparing) return@post
            val target = positionMs.coerceAtLeast(0L)
            if (!forceSeek && lanBarrier && active.duration > 0L && active.currentPosition >= active.duration - 100L) return@post
            val now = android.os.SystemClock.elapsedRealtime()
            if (forceSeek && index in 0 until active.mediaItemCount) {
                active.seekTo(index, target)
                active.setPlaybackSpeed(1f)
                lanTogetherLastSeekAtMs = now
            } else if (!late && index in 0 until active.mediaItemCount && active.currentMediaItemIndex != index) {
                active.seekTo(index, target)
                lanTogetherLastSeekAtMs = now
            } else if (!late && com.lladlam.melox.lan.shouldCorrectTogetherPosition(
                    ready = active.playbackState == Player.STATE_READY,
                    localPositionMs = active.currentPosition,
                    hostPositionMs = target,
                    elapsedSinceSeekMs = now - lanTogetherLastSeekAtMs,
                )) {
                active.seekTo(target)
                active.setPlaybackSpeed(1f)
                lanTogetherLastSeekAtMs = now
            } else {
                active.setPlaybackSpeed(if (!late && playing && active.playbackState == Player.STATE_READY) {
                    com.lladlam.melox.lan.togetherPlaybackRate(target - active.currentPosition)
                } else 1f)
            }
            if (active.playWhenReady != playing) {
                active.playWhenReady = playing
            }
        }
    }

    override fun setTogetherBarrier(enabled: Boolean) {
        if (android.os.Looper.myLooper() != handler.looper) {
            handler.post { setTogetherBarrier(enabled) }
            return
        }
        lanBarrier = enabled
        player?.pauseAtEndOfMediaItems = enabled
        if (enabled) cancelPreparedMix()
        if (!enabled) {
            lanPreparing = false
            lanCommit?.let(handler::removeCallbacks)
            lanCommit = null
            player?.setPlaybackSpeed(1f)
        }
    }

    override suspend fun prepareTogetherRound(
        queue: List<MeloXLanTrack>?, index: Int, positionMs: Long,
        relay: com.lladlam.melox.lan.MeloXLanRelay?, sameDevice: Boolean,
    ): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
        val active = player ?: return@withContext false
        setTogetherBarrier(true)
        lanCommit?.let(handler::removeCallbacks)
        lanCommit = null
        lanPreparing = true
        active.pause()
        active.setPlaybackSpeed(1f)
        if (queue != null) {
            if (!startTogether(queue, index, positionMs, false, relay, sameDevice)) return@withContext false
            // startTogether posts its queue mutation; process it before checking READY.
            kotlinx.coroutines.delay(1)
        } else {
            if (active.playbackState == Player.STATE_ENDED || active.currentMediaItemIndex != index) {
                active.seekTo(index.coerceIn(0, (active.mediaItemCount - 1).coerceAtLeast(0)), positionMs)
            }
            active.prepare()
        }
        kotlinx.coroutines.withTimeoutOrNull(30_000L) {
            while (active.playbackState != Player.STATE_READY) {
                if (active.playerError != null) return@withTimeoutOrNull false
                kotlinx.coroutines.delay(10L)
            }
            true
        } ?: false
    }

    override fun commitTogetherRound(startAtLocalMs: Long, positionMs: Long, playing: Boolean) {
        handler.post {
            lanCommit?.let(handler::removeCallbacks)
            val task = Runnable {
                lanPreparing = false
                if (!togetherActive) {
                    lanCommit = null
                    return@Runnable
                }
                player?.let { active ->
                    if (kotlin.math.abs(active.currentPosition - positionMs) > 100L) active.seekTo(positionMs)
                    active.setPlaybackSpeed(1f)
                    active.playWhenReady = playing
                }
                lanCommit = null
            }
            lanCommit = task
            handler.postDelayed(task, (startAtLocalMs - System.currentTimeMillis()).coerceIn(0L, 5_000L))
        }
    }

    private fun shouldManageAudioFocus(): Boolean =
        !lanTogetherSharesDevice &&
            !MeloXSettingsPreferences.boolean(this, "playback_allow_other_apps", false)

    private fun applyAudioFocusPolicy(active: ExoPlayer) {
        val managesAudioFocus = shouldManageAudioFocus()
        // Becoming-noisy is decoupled from focus mixing: "allow other apps"
        // only promises not to grab focus; unplugging headphones must still
        // pause instead of blasting the speaker, unless explicitly opted out.
        val pauseOnNoisy = MeloXSettingsPreferences.boolean(this, "playback_pause_on_noisy", true)
        active.setHandleAudioBecomingNoisy(pauseOnNoisy)
        if (appliedAudioFocusPolicy == managesAudioFocus) return
        active.setAudioAttributes(audioAttributes, managesAudioFocus)
        appliedAudioFocusPolicy = managesAudioFocus
    }

    private fun maybePrepareAutoplay(active: ExoPlayer) {
        if (suppressAutoplayAfterRestore) return
        if (lanBarrier) return
        if (MeloXPlaybackModePreferences.smartQueue(this)) return
        if (!MeloXPlaybackModePreferences.autoplay(this)) return
        if (active.mediaItemCount <= 0 || active.currentMediaItemIndex < 0) return
        val atTail = active.currentMediaItemIndex >= active.mediaItemCount - 1
        if (!atTail) return
        val duration = active.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: return
        val remaining = duration - active.currentPosition
        val preloadMs = if (MeloXPlaybackModePreferences.autoMix(this)) {
            maxOf(AUTOPLAY_PRELOAD_MS, currentAutoMixSettings().preloadLeadMs)
        } else {
            AUTOPLAY_PRELOAD_MS
        }
        if (active.isPlaying && remaining <= preloadMs && MeloXNetworkAvailability.isOnline(this)) {
            ensureAutoplayRecommendations()
        }
    }

    private fun ensureAutoplayRecommendations() {
        if (suppressAutoplayAfterRestore) return
        // Endless must not fight repeat modes or grow the queue without bound.
        if (player?.repeatMode != Player.REPEAT_MODE_OFF) return
        if ((player?.mediaItemCount ?: 0) >= 500) return
        if (MeloXPlaybackModePreferences.smartQueue(this)) return
        if (!MeloXNetworkAvailability.isOnline(this)) return
        if (!MeloXPlaybackModePreferences.autoplay(this)) return
        val active = player ?: return
        val item = active.currentMediaItem ?: return
        val seed = item.mediaId
        resumeEndedAutoplayIfReady(active)
        if (recommendationJob?.isActive == true || recommendationSeed == seed) {
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (recommendationRetrySeed == seed && now < recommendationRetryAfterRealtimeMs) return
        if (recommendationRetrySeed == seed) {
            recommendationRetrySeed = null
            recommendationRetryAfterRealtimeMs = 0L
        }
        val metadata = item.mediaMetadata
        val seedSnapshot = AutoplaySeedSnapshot(
            queueIdentity = seed,
            neteaseId = PlaybackTrackIdentity.neteaseNumericId(item),
            title = metadata.extras?.getString(SYSTEM_ORIGINAL_TITLE_KEY)
                ?.takeIf(String::isNotBlank)
                ?: metadata.title?.toString().orEmpty(),
            artist = metadata.extras?.getString(SYSTEM_ORIGINAL_ARTIST_KEY)
                ?.takeIf(String::isNotBlank)
                ?: metadata.artist?.toString().orEmpty(),
            durationMs = metadata.extras?.getLong(PlaybackTrackIdentity.DurationMsExtra, 0L)
                ?.takeIf { it > 0L }
                ?: active.duration.takeIf { it != C.TIME_UNSET && it > 0L }
                ?: 0L,
        )
        recommendationSeed = seed
        recommendationJob = serviceScope.launch {
            val cookie = { NeteaseSessionStore.readCookie(this@MeloXPlaybackService) }
            val result = runCatching {
                val neteaseSeed = seedSnapshot.neteaseId ?: findNeteaseAutoplaySeed(seedSnapshot, cookie)
                    ?: error("未找到可用于无尽播放的网易云匹配歌曲")
                withContext(Dispatchers.IO) {
                    NeteaseLibraryClient(cookieProvider = cookie).similarSongsBlocking(neteaseSeed, 30)
                }
            }
            var recommendationsCommitted = false
            try {
                // Recheck at commit: repeat/smart/size may have changed
                // while recommendations were in flight.
                if (
                    player !== active ||
                    !MeloXPlaybackModePreferences.autoplay(this@MeloXPlaybackService) ||
                    MeloXPlaybackModePreferences.smartQueue(this@MeloXPlaybackService) ||
                    active.repeatMode != Player.REPEAT_MODE_OFF ||
                    active.mediaItemCount >= 500 ||
                    suppressAutoplayAfterRestore ||
                    active.currentMediaItem?.mediaId != seedSnapshot.queueIdentity
                ) return@launch
                val recommendations = result.getOrElse { error ->
                    Log.w(TAG, "Autoplay recommendations failed for ${seedSnapshot.queueIdentity}", error)
                    emptyList()
                }
                val existing = (0 until active.mediaItemCount).map { active.getMediaItemAt(it).mediaId }.toSet()
                val quality = com.lladlam.melox.core.audio.MeloXNetworkQualityPolicy.effectiveQuality(this@MeloXPlaybackService)
                PlaybackCommands.trimEndlessHistory(active)
                val additions = recommendations
                    .filterNot { it.id.toString() in existing }
                    .take(
                        MeloXPlaybackModePreferences.endlessAdditionAllowance(
                            active.mediaItemCount, 20,
                        ),
                    )
                additions.forEach { song ->
                    active.addMediaItem(
                        PlaybackCommands.mediaItemFor(song, quality, PlaybackCommands.QUEUE_ORIGIN_BASE),
                    )
                }
                if (additions.isNotEmpty()) {
                    recommendationsCommitted = true
                    recommendationRetrySeed = null
                    recommendationRetryAfterRealtimeMs = 0L
                    PlaybackCommands.prioritizeManualQueue(active)
                    resumeEndedAutoplayIfReady(active)
                } else {
                    recommendationSeed = null
                    recommendationRetrySeed = seedSnapshot.queueIdentity
                    recommendationRetryAfterRealtimeMs = SystemClock.elapsedRealtime() + AUTOPLAY_RETRY_MS
                    Log.w(TAG, "Autoplay returned no new tracks for ${seedSnapshot.queueIdentity}; retry scheduled")
                }
            } finally {
                if (!recommendationsCommitted && recommendationSeed == seedSnapshot.queueIdentity) {
                    recommendationSeed = null
                }
                recommendationJob = null
            }
        }
    }

    private suspend fun findNeteaseAutoplaySeed(
        snapshot: AutoplaySeedSnapshot,
        cookie: () -> String,
    ): Long? {
        if (snapshot.title.isBlank()) return null
        val client = NeteaseSearchClient(cookieProvider = cookie)
        val candidates = coroutineScope {
            listOf(snapshot.title, "${snapshot.title} ${snapshot.artist}".trim())
                .distinct()
                .map { query ->
                    async { runCatching { client.searchSongs(query, limit = 20) }.getOrDefault(emptyList()) }
                }
                .awaitAll()
                .flatten()
                .distinctBy(SearchSong::id)
        }
        return selectNeteaseAutoplaySeed(snapshot.title, snapshot.artist, snapshot.durationMs, candidates)
    }

    private fun resumeEndedAutoplayIfReady(active: ExoPlayer) {
        if (!shouldResumeEndedAutoplay(active.playbackState, active.hasNextMediaItem())) return
        active.seekToNextMediaItem()
        active.prepare()
        active.play()
    }

    private data class AutoplaySeedSnapshot(
        val queueIdentity: String,
        val neteaseId: Long?,
        val title: String,
        val artist: String,
        val durationMs: Long,
    )

    private fun maybeRunAutoMix(active: ExoPlayer) {
        if (suppressAutoplayAfterRestore) return
        if (lanBarrier) return
        val enabled = MeloXPlaybackModePreferences.autoMix(this)
        if (MeloXPlaybackModeRuntime.autoMixEnabled != enabled) {
            MeloXPlaybackModeRuntime.autoMixEnabled = enabled
        }
        if (!enabled) {
            cancelPreparedMix(releaseStandby = true)
            return
        }
        // The standby deck builds without the PCM tap, so an AutoMix crossfade
        // would silence the USB DAC and strand it after promotion.
        if (MeloXLanRuntime.isCasting()) {
            // Standby deck has no PCM tap; crossfade would silence the cast.
            if (hasPreparedMix()) cancelPreparedMix(releaseStandby = true)
            return
        }
        if (com.lladlam.melox.usb.MeloXUsbAudioSession.active) {
            if (hasPreparedMix()) {
                Log.i(TAG, "AutoMix cancelled: USB exclusive output is active")
                cancelPreparedMix(releaseStandby = true)
            }
            return
        }
        active.currentMediaItem?.let(::ensureBackgroundAnalysisScheduled)
        if (!active.isPlaying || active.repeatMode == Player.REPEAT_MODE_ONE) {
            Log.d(TAG, "AutoMix skipped: playing=${active.isPlaying}, repeat=${active.repeatMode}")
            return
        }
        if (!active.hasNextMediaItem() &&
            !(active.repeatMode == Player.REPEAT_MODE_ALL && active.mediaItemCount > 1)
        ) {
            Log.d(TAG, "AutoMix skipped: no next media item")
            if (!MeloXPlaybackModePreferences.smartQueue(this) &&
                MeloXPlaybackModePreferences.autoplay(this)
            ) maybePrepareAutoplay(active)
            return
        }
        val duration = active.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: run {
            Log.d(TAG, "AutoMix skipped: duration unset")
            return
        }
        val remaining = duration - active.currentPosition
        val sourceId = active.currentMediaItem?.mediaId ?: run {
            Log.d(TAG, "AutoMix skipped: no source id")
            return
        }
        if (autoMixRetrySourceId == sourceId && SystemClock.elapsedRealtime() < autoMixRetryAfterRealtimeMs) {
            Log.d(TAG, "AutoMix skipped: retry cooldown for $sourceId")
            return
        }
        if (autoMixRetrySourceId != null && autoMixRetrySourceId != sourceId) {
            autoMixRetrySourceId = null
            autoMixRetryAfterRealtimeMs = 0L
        }
        val settings = currentAutoMixSettings()
        Log.d(TAG, "AutoMix evaluate: source=$sourceId, remaining=$remaining, preload=${settings.preloadLeadMs}, prepared=$preparedMixSourceId")
        if (settings.mode == MeloXAutoMixMode.Smart &&
            mixAnalysisSourceId != sourceId &&
            mixAnalysisJob?.isActive != true
        ) {
            Log.i(TAG, "AutoMix starting analysis: source=$sourceId")
            startAutoMixAnalysis(active, sourceId, settings)
        }
        if (preparedMixSourceId == null && remaining <= settings.preloadLeadMs) {
            Log.i(TAG, "AutoMix preparing incoming: source=$sourceId, remaining=$remaining")
            PlaybackCommands.prioritizeManualQueue(active)
            prepareIncoming(active, sourceId)
        }
        val incoming = incomingPlayer ?: run {
            Log.d(TAG, "AutoMix skipped: incoming player not created")
            return
        }
        if (preparedMixSourceId != sourceId) {
            if (preparedMixSourceId == null) {
                // A standby deck can exist from a previous handoff while the
                // next preload has not started yet. Do not cancel and destroy
                // that deck on every monitor tick; wait for preloadLeadMs.
                return
            }
            Log.d(TAG, "AutoMix prepared source mismatch: prepared=$preparedMixSourceId, current=$sourceId")
            if (mixStartedAt > 0L) completeAutoMix(active, incoming) else cancelPreparedMix()
            return
        }
        // 队列编辑的镜像是 350 ms 合并延迟的（mirrorQueueIntoPreparedDeck）。
        // 若淡入在这 350 ms 内开始，镜像 runnable 因 mixStartedAt>0 被跳过，
        // 交接后 incoming deck 里没有刚插入的手动项、旧 deck 又被清空——
        // 「添加到下一首」在歌尾附近点必丢。淡入前发现签名不一致就同步
        // 镜像并等下一 tick（新目标重新缓冲；来不及就自然切到手动项）。
        if (mixStartedAt == 0L && queueSignature(active) != queueSignature(incoming)) {
            handler.removeCallbacks(mirrorPreparedDeckRunnable)
            mirrorQueueIntoPreparedDeckNow(active)
            return
        }
        val candidate = when (settings.mode) {
            MeloXAutoMixMode.Fixed -> MeloXAutoMixPlanner.plan(settings, remaining)
            MeloXAutoMixMode.Smart -> analyzedMixPlan ?: run {
                val fallback = MeloXAutoMixPlanner.plan(settings, remaining)
                // If the analysis job has already finished without a usable
                // plan, switch to fallback immediately instead of waiting until
                // the last second. Otherwise wait until the transition window.
                val analysisFinished = mixAnalysisJob?.isActive != true
                if (analysisFinished || remaining <= fallback.durationMs + ANALYSIS_FALLBACK_GUARD_MS) {
                    Log.i(TAG, "AutoMix using fallback: remaining=$remaining, fallback=${fallback.durationMs}, analysisFinished=$analysisFinished")
                    fallback
                } else {
                    Log.d(TAG, "AutoMix waiting for smart analysis: remaining=$remaining, fallback=${fallback.durationMs}")
                    return
                }
            }
        }
        if (!candidate.performsTransition) {
            Log.d(TAG, "AutoMix candidate performs no transition")
            return
        }
        val reachedTransitionPoint = if (candidate.usedSmartAnalysis) {
            active.currentPosition >= candidate.outgoingStartMs
        } else {
            remaining <= candidate.durationMs + candidate.outgoingEndOffsetMs
        }
        if (mixStartedAt == 0L) {
            if (incoming.playbackState != Player.STATE_READY) {
                Log.d(TAG, "AutoMix not starting: incoming not ready, state=${incoming.playbackState}")
            } else if (!reachedTransitionPoint) {
                Log.d(TAG, "AutoMix not starting: transition point not reached, remaining=$remaining, duration=${candidate.durationMs}, offset=${candidate.outgoingEndOffsetMs}")
            }
        }
        if (mixStartedAt == 0L && candidate.incomingStartMs > 0L &&
            preparedIncomingSeekMs != candidate.incomingStartMs &&
            incoming.playbackState == Player.STATE_READY
        ) {
            incoming.seekTo(candidate.incomingStartMs)
            preparedIncomingSeekMs = candidate.incomingStartMs
        }
        if (mixStartedAt == 0L && incoming.playbackState == Player.STATE_READY && reachedTransitionPoint) {
            // Do not start the second live decoder while either full-track
            // analyser still owns a MediaCodec instance. Cancellation is
            // cooperative; the next 100 ms monitor tick starts the mix after
            // the codec's finally block has released the native resource.
            val activeAnalysis = listOfNotNull(mixAnalysisJob)
                .filter(Job::isActive)
            if (activeAnalysis.isNotEmpty()) {
                activeAnalysis.forEach(Job::cancel)
                Log.d(TAG, "AutoMix cancelling active analysis before start")
                return
            }
            val incomingDuration = incoming.duration.takeIf { it != C.TIME_UNSET && it > 0L }
            val actualDuration = minOf(
                candidate.durationMs,
                remaining - candidate.outgoingEndOffsetMs,
                incomingDuration?.minus(candidate.incomingStartMs) ?: Long.MAX_VALUE,
            )
            if (actualDuration < MeloXAutoMixPlanner.MIN_DURATION_MS) {
                Log.d(TAG, "AutoMix actual duration too small: $actualDuration")
                return
            }
            Log.i(TAG, "AutoMix starting transition: source=$sourceId, duration=$actualDuration, incomingStart=${candidate.incomingStartMs}")
            runCatching {
                synchronized(autoMixStateLock) {
                    mixSettings = settings
                    mixPlan = candidate.copy(durationMs = actualDuration)
                    // If a sleep fade is mid-flight, active.volume is the
                    // faded value; basing the mix on it left the promoted
                    // deck stuck at fade volume after handover.
                    mixBaseVolume = (sleepFadeBaseVolume ?: active.volume)
                        .coerceIn(0f, 1f)
                    mixDurationMs = actualDuration
                    // Incoming was pre-seeked while preparing (see below);
                    // seeking here without waiting READY caused jumps.
                    if (candidate.incomingStartMs > 0L &&
                        preparedIncomingSeekMs != candidate.incomingStartMs &&
                        incoming.playbackState == Player.STATE_READY
                    ) {
                        incoming.seekTo(candidate.incomingStartMs)
                    }
                    active.setPlaybackSpeed(candidate.outgoingStartRate)
                    incoming.setPlaybackSpeed(candidate.incomingStartRate)
                    incoming.volume = 0f
                    incoming.play()
                    if (supportsStableDeckEqualizers()) {
                        mixEqualizerEnvelope.attach(active.audioSessionId, incoming.audioSessionId)
                    } else {
                        mixEqualizerEnvelope.release()
                    }
                    mixStartedAt = SystemClock.elapsedRealtime()
                    mixOutgoingStartPositionMs = active.currentPosition.coerceAtLeast(0L)
                    mixIncomingStartPositionMs = incoming.currentPosition.coerceAtLeast(0L)
                    mixLastProgress = 0.0
                    lastSetOutgoingVolume = -1f
                    lastSetIncomingVolume = -1f
                }
                MeloXAutoMixTransitionRuntime.begin(active.currentMediaItem, incoming.currentMediaItem)
                handler.removeCallbacks(mixEnvelope)
                handler.post(mixEnvelope)
            }.onFailure { error ->
                Log.e(TAG, "AutoMix start failed; continuing current song", error)
                recoverAutoMixFailure()
            }
        }
    }

    private fun currentAutoMixSettings(): MeloXAutoMixSettings {
        val now = SystemClock.elapsedRealtime()
        if (now - cachedAutoMixSettingsAt >= SETTINGS_SNAPSHOT_INTERVAL_MS) {
            cachedAutoMixSettings = MeloXAutoMixSettings.read(this)
            cachedAutoMixSettingsAt = now
        }
        return cachedAutoMixSettings
    }

    private fun supportsStableDeckEqualizers(): Boolean {
        return MeloXAutoMixEqualizerEnvelope.supportsDeckEqualizers(
            manufacturer = Build.MANUFACTURER,
            brand = Build.BRAND,
            userEqualizerEnabled = MeloXSettingsPreferences.boolean(this, "equalizer_enabled", false),
        )
    }

    private fun recoverAutoMixFailure() {
        autoMixRetrySourceId = player?.currentMediaItem?.mediaId
        autoMixRetryAfterRealtimeMs = SystemClock.elapsedRealtime() + AUTOMIX_FAILURE_COOLDOWN_MS
        runCatching { cancelPreparedMix(releaseStandby = true) }
            .onFailure { Log.e(TAG, "AutoMix cleanup also failed", it) }
    }

    private fun maybeUpdateSystemLyrics(active: ExoPlayer) {
        val currentItem = active.currentMediaItem ?: return
        val metadataEnabled = MeloXSettingsRuntime.systemLyricsEnabled
        val notificationEnabled = MeloXSettingsRuntime.lyricNotificationsEnabled
        val hyperIslandEnabled = MeloXSettingsPreferences.boolean(this, "hyperos_super_island_enabled", false)
        val effectiveNotification = notificationEnabled || hyperIslandEnabled
        val mediaId = currentItem.mediaId.takeIf(String::isNotBlank)
        if (shouldClearLegacySystemLyrics(currentItem.mediaId)) {
            restoreSystemLyricsMetadata(active)
            resetSystemLyrics(null)
            getSystemService(NotificationManager::class.java).cancel(LYRICS_NOTIFICATION_ID)
            return
        }
        mediaId ?: return
        if (!metadataEnabled && !effectiveNotification && !VivoAtomicIslandBridge.isSupported()) {
            restoreSystemLyricsMetadata(active)
            superLyricPublisher?.stop()
            colorOsLyricsPublisher?.setLyrics(null, null)
            (getSystemService(NotificationManager::class.java)).cancel(LYRICS_NOTIFICATION_ID)
            return
        }
        if (systemLyricsMediaId != mediaId) resetSystemLyrics(currentItem)
        if (systemLyricsDocument == null && systemLyricsJob?.isActive != true) loadSystemLyrics(mediaId, currentItem)
        val document = systemLyricsDocument ?: return
        // Global advance + per-song offset, same as in-app/Lyricon/
        // SuperLyric/ColorOS surfaces.
        val advance = lyricAdvanceMsForMediaId(
            this, mediaId, MeloXSettingsRuntime.lyricAdvanceMs,
        )
        val index = document.highlightedIndex(active.currentPosition + advance) ?: return
        val now = SystemClock.elapsedRealtime()
        val lineChanged = index != systemLyricsLastIndex
        val playbackChanged = active.isPlaying != systemLyricsLastPlaying
        val periodicRefresh = now - systemLyricsLastDispatchRealtimeMs >= 1_000L
        if (!lineChanged && !playbackChanged && !periodicRefresh) return
        systemLyricsLastIndex = index
        systemLyricsLastPlaying = active.isPlaying
        systemLyricsLastDispatchRealtimeMs = now
        systemLyricHasTranslation = document.lines.any { !it.translation.isNullOrBlank() }
        var line = document.lines.getOrNull(index)?.text?.trim().orEmpty()
        val nextLine = document.lines.getOrNull(index + 1)?.text?.trim().orEmpty()
        val original = systemLyricsOriginalMetadata ?: currentItem.mediaMetadata.also {
            systemLyricsOriginalMetadata = it
        }
        // External lyric consumers: ColorOS lockscreen lyrics (lyricInfo) and
        // SuperLyricApi publishers reuse the same timeline as the native UI.
        if (metadataEnabled) {
            runCatching {
                val payload = buildColorOsLyricPayload(
                    document = document,
                    songId = legacyNumericSystemId(mediaId),
                    songName = original.title?.toString().orEmpty(),
                    artistName = original.artist?.toString().orEmpty(),
                    albumName = original.albumTitle?.toString(),
                    packageName = packageName,
                    sessionGeneration = systemLyricsSessionGeneration,
                    mediaId = mediaId,
                )
                colorOsLyricsPublisher?.setLyrics(
                    mediaId = mediaId,
                    payload = payload,
                    hasTranslation = systemLyricHasTranslation,
                )
            }.onFailure { Log.w(TAG, "Unable to publish ColorOS lyrics", it) }
            runCatching {
                superLyricPublisher?.setSong(
                    document = document,
                    songId = mediaId,
                    songName = original.title?.toString(),
                    artistName = original.artist?.toString(),
                    albumName = original.albumTitle?.toString(),
                    translation = MeloXSettingsRuntime.showLyricTranslation,
                    roma = MeloXSettingsRuntime.showLyricRomanization,
                )
                superLyricPublisher?.syncPlayback()
            }.onFailure { Log.w(TAG, "Unable to publish SuperLyric lyrics", it) }
        }
        if (line.isBlank()) {
            line = renderNotificationTemplate(MeloXSettingsRuntime.lyricNotificationFallback, "", original)
                .ifBlank { original.title?.toString().orEmpty() }
        }
        if (line.isBlank()) return
        val titleMode = MeloXSettingsRuntime.systemLyricTitleMode
        val isOplus = Build.MANUFACTURER.let { manufacturer ->
            listOf("OPPO", "OnePlus", "realme", "OPlus").any { manufacturer.equals(it, ignoreCase = true) }
        }
        // On OPlus devices the ColorOS lyricInfo channel is authoritative;
        // replacing title/artist on top of it makes the lockscreen double-render.
        if (metadataEnabled && lineChanged && !isOplus) {
            val originalExtras = Bundle(original.extras ?: Bundle()).apply {
                putString(SYSTEM_ORIGINAL_TITLE_KEY, original.title?.toString().orEmpty())
                putString(SYSTEM_ORIGINAL_ARTIST_KEY, original.artist?.toString().orEmpty())
            }
            val titleMode = MeloXSettingsRuntime.systemLyricTitleMode
            val lyricMetadata = original.buildUpon().apply {
                if (titleMode == MeloXSystemLyricTitleMode.LyricFirst) {
                    setTitle(line)
                    setArtist(original.title)
                    setAlbumTitle(original.artist)
                } else {
                    setTitle(original.title)
                    setArtist(line)
                    setAlbumTitle(original.artist)
                }
                setExtras(originalExtras)
            }.build()
            val item = currentItem.buildUpon().setMediaMetadata(lyricMetadata).build()
            updatingSystemLyricsMetadata = true
            active.replaceMediaItem(active.currentMediaItemIndex, item)
            handler.post { updatingSystemLyricsMetadata = false }
        } else if (!metadataEnabled) {
            restoreSystemLyricsMetadata(active)
        }
        val notificationAllowedByScene =
            (!MeloXSettingsRuntime.lyricNotificationBackgroundOnly || !MeloXAppVisibility.isForeground) &&
                (!MeloXSettingsRuntime.lyricNotificationDismissWhenPaused || active.isPlaying)
        if (effectiveNotification && notificationAllowedByScene) postLyricsNotification(line, nextLine, original) else {
            getSystemService(NotificationManager::class.java).cancel(LYRICS_NOTIFICATION_ID)
        }
    }

    private fun loadSystemLyrics(mediaId: String, item: MediaItem) {
        systemLyricsJob?.cancel()
        systemLyricsMediaId = mediaId
        systemLyricsOriginalMetadata = item.mediaMetadata
        systemLyricsJob = serviceScope.launch {
            val metadata = item.mediaMetadata
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    MeloXProviderLyricsLoader.load(
                        context = this@MeloXPlaybackService,
                        mediaId = mediaId,
                        title = metadata.title?.toString().orEmpty(),
                        artist = metadata.artist?.toString().orEmpty(),
                        album = metadata.albumTitle?.toString().orEmpty(),
                        artworkUrl = metadata.artworkUri?.toString(),
                        durationMs = metadata.durationMs?.takeIf { it > 0L }
                            ?: player?.duration?.takeIf { it != C.TIME_UNSET && it > 0L }
                            ?: 0L,
                        // System/floating surfaces only need line text, so keep
                        // the fast document and skip background AutoSync jobs.
                        onUpgrade = null,
                    )
                }.getOrNull()
            }
            if (systemLyricsMediaId == mediaId) systemLyricsDocument = loaded
            systemLyricsJob = null
        }
    }

    /** ColorOS only needs a stable numeric identity; real NetEase IDs stay intact. */
    private fun legacyNumericSystemId(mediaId: String): Long =
        mediaId.toLongOrNull()?.takeIf { it > 0L }
            ?: (mediaId.hashCode().toLong() and 0xffffffffL)

    private fun resetSystemLyrics(item: MediaItem?) {
        lyricsNotificationArtwork.clear()
        VivoAtomicIslandBridge.clear(this)
        colorOsLyricsPublisher?.setLyrics(null, null)
        superLyricPublisher?.stop()
        systemLyricsSessionGeneration++
        systemLyricsJob?.cancel()
        systemLyricsJob = null
        systemLyricsMediaId = item?.mediaId
        systemLyricsDocument = null
        systemLyricsOriginalMetadata = item?.mediaMetadata
        systemLyricsLastIndex = Int.MIN_VALUE
        systemLyricsLastDispatchRealtimeMs = 0L
    }

    private fun restoreSystemLyricsMetadata(active: ExoPlayer) {
        val original = systemLyricsOriginalMetadata ?: return
        // The stashed original belongs to systemLyricsMediaId only. A
        // lyric-swapped item copied into the AutoMix deck can become
        // current later (repeat wrap / previous); restoring the previous
        // track's metadata onto it stamped the wrong title/artist for
        // the whole track.
        val ownerId = systemLyricsMediaId ?: return
        val currentIndex = active.currentMediaItemIndex
        val index = currentIndex.takeIf { candidate ->
            candidate in 0 until active.mediaItemCount &&
                active.getMediaItemAt(candidate).mediaId == ownerId &&
                active.getMediaItemAt(candidate).mediaMetadata.extras?.containsKey(SYSTEM_ORIGINAL_TITLE_KEY) == true
        } ?: ownerId.let { mediaId ->
            (0 until active.mediaItemCount).firstOrNull { candidate ->
                val item = active.getMediaItemAt(candidate)
                item.mediaId == mediaId &&
                    item.mediaMetadata.extras?.containsKey(SYSTEM_ORIGINAL_TITLE_KEY) == true
            }
        } ?: return
        val current = active.getMediaItemAt(index)
        updatingSystemLyricsMetadata = true
        active.replaceMediaItem(index, current.buildUpon().setMediaMetadata(original).build())
        handler.post { updatingSystemLyricsMetadata = false }
    }

    private fun createLyricsNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                LYRICS_NOTIFICATION_CHANNEL,
                "歌词",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "显示当前播放歌词"
                setSound(null, null)
                enableVibration(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                ANALYSIS_NOTIFICATION_CHANNEL,
                "歌曲分析",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "显示歌单歌曲的音频分析进度"
                setSound(null, null)
                enableVibration(false)
            },
        )
    }

    private fun postLyricsNotification(line: String, nextLine: String, metadata: MediaMetadata) {
        lyricsNotificationSource = Triple(line, nextLine, metadata)
        val intent = Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_NOW_PLAYING
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            1002,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val showNext = MeloXSettingsRuntime.lyricNotificationShowNextLine
        val title = renderNotificationTemplate(MeloXSettingsRuntime.lyricNotificationTitleTemplate, line, metadata)
            .ifBlank { line }
        val subtitle = renderNotificationTemplate(MeloXSettingsRuntime.lyricNotificationSubtitleTemplate, line, metadata)
        val detail = listOf(subtitle, nextLine.takeIf { showNext && it.isNotBlank() })
            .filterNotNull().filter(String::isNotBlank).joinToString("\n")
        val builder = NotificationCompat.Builder(this, LYRICS_NOTIFICATION_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setContentIntent(pendingIntent)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setOngoing(player?.isPlaying == true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
        if (MeloXSettingsRuntime.lyricNotificationShowArtwork) {
            lyricsNotificationArtwork.current()?.let(builder::setLargeIcon)
            lyricsNotificationArtwork.enqueueArtwork(this, metadata) {
                notificationArtworkRevision++
                handler.removeCallbacks(notificationArtworkRefresh)
                handler.postDelayed(notificationArtworkRefresh, 120L)
            }
        } else {
            lyricsNotificationArtwork.clear()
        }
        if (MeloXSettingsRuntime.lyricNotificationShowProgress) {
            val duration = player?.duration?.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
            if (duration > 0L) builder.setProgress(1_000, ((player?.currentPosition ?: 0L) * 1_000L / duration).toInt().coerceIn(0, 1_000), false)
        }
        val notification = builder.build()
        VivoAtomicIslandBridge.publish(
            context = this,
            line = line,
            songTitle = metadata.title?.toString().orEmpty(),
            artist = metadata.artist?.toString().orEmpty(),
            positionMs = player?.currentPosition ?: 0L,
            durationMs = player?.duration?.takeIf { it != C.TIME_UNSET } ?: 0L,
            isPlaying = player?.isPlaying == true,
            clickIntent = pendingIntent,
        )
        if (MeloXSettingsPreferences.boolean(this, "hyperos_super_island_enabled", false)) {
            runCatching {
                HyperOsFocusBridge.playbackPayload(
                    context = this,
                    lyric = line,
                    nextLyric = nextLine,
                    songTitle = metadata.title?.toString().orEmpty(),
                    artist = metadata.artist?.toString().orEmpty(),
                    positionMs = player?.currentPosition ?: 0L,
                    durationMs = player?.duration?.takeIf { it != C.TIME_UNSET } ?: 0L,
                    isPlaying = player?.isPlaying == true,
                )?.let { HyperOsFocusBridge.attachFocusParams(notification, it) }
            }.onFailure { Log.w(TAG, "Unable to publish optional Super Island lyrics", it) }
        }
        getSystemService(NotificationManager::class.java).notify(LYRICS_NOTIFICATION_ID, notification)
    }

    private fun renderNotificationTemplate(template: String, lyric: String, metadata: MediaMetadata): String =
        template
            .replace("{lyric}", lyric)
            .replace("{song}", metadata.title?.toString().orEmpty())
            .replace("{artist}", metadata.artist?.toString().orEmpty())
            .replace("{album}", metadata.albumTitle?.toString().orEmpty())
            .trim().trim('·').trim()

    private fun updateAutoMixEnvelope(active: ExoPlayer, incoming: ExoPlayer) {
        val duration = active.duration.takeIf { it != C.TIME_UNSET && it > 0L }
        val remaining = duration?.minus(active.currentPosition) ?: Long.MAX_VALUE
        val durationMs = mixDurationMs.coerceAtLeast(1L)
        // Drive the envelope from both decks' rendered media clocks, matching
        // upstream MeloX. This prevents the fade from running ahead while the
        // incoming decoder is technically READY but has not advanced audio yet.
        val outgoingProgress =
            (active.currentPosition - mixOutgoingStartPositionMs).coerceAtLeast(0L).toDouble() /
                durationMs.toDouble()
        val incomingProgress =
            (incoming.currentPosition - mixIncomingStartPositionMs).coerceAtLeast(0L).toDouble() /
                durationMs.toDouble()
        val progress = maxOf(
            mixLastProgress,
            minOf(outgoingProgress, incomingProgress),
        ).coerceIn(0.0, 1.0)
        mixLastProgress = progress
        MeloXAutoMixTransitionRuntime.update(
            value = progress,
            positionMs = incoming.currentPosition,
            durationMs = incoming.duration.takeUnless { it == C.TIME_UNSET || it < 0L } ?: 0L,
        )

        val gains = MeloXAutoMixEnvelope.gains(progress, mixSettings.fadeCurve)
        // Respect user volume changes during the fade: deviation from the
        // last envelope-set value re-bases the whole envelope.
        if (lastSetOutgoingVolume >= 0f && gains.outgoing > 0.05 &&
            kotlin.math.abs(active.volume - lastSetOutgoingVolume) > 0.02f
        ) {
            mixBaseVolume = (active.volume / gains.outgoing.toFloat()).coerceIn(0f, 1f)
        }
        active.volume = mixBaseVolume * gains.outgoing
        incoming.volume = mixBaseVolume * gains.incoming
        lastSetOutgoingVolume = active.volume
        lastSetIncomingVolume = incoming.volume
        active.setPlaybackSpeed(
            MeloXAutoMixEnvelope.rate(mixPlan.outgoingStartRate, mixPlan.outgoingEndRate, progress),
        )
        incoming.setPlaybackSpeed(
            MeloXAutoMixEnvelope.rate(mixPlan.incomingStartRate, mixPlan.incomingEndRate, progress),
        )
        mixEqualizerEnvelope.apply(progress)

        // Wall-clock deadline: progress is min(outgoing, incoming), so a
        // deck that stalls in BUFFERING without erroring froze the fade
        // forever — volumes stuck mid-envelope, the healthy deck playing
        // on at partial gain (and possibly ending unheard). Pause cancels
        // the mix, so elapsed time here is genuinely stalled time.
        val stalled = mixStartedAt > 0L &&
            SystemClock.elapsedRealtime() - mixStartedAt >
            durationMs * 2 + AUTOMIX_STALL_GRACE_MS
        if (progress >= 1.0 || stalled ||
            remaining <= mixPlan.outgoingEndOffsetMs + MeloXAutoMixPlanner.HANDOFF_GUARD_MS
        ) {
            if (stalled) {
                Log.w(TAG, "AutoMix stalled at progress=$progress; completing handover")
            }
            completeAutoMix(active, incoming)
        }
    }

    private fun prepareIncoming(active: ExoPlayer, sourceId: String) {
        if (suppressAutoplayAfterRestore) return
        // The standby deck buffers the next track itself; a parallel
        // prefetch of the same track only doubles the download.
        prefetchJob?.cancel()
        pendingPrefetchEntryId = null
        if (::mediaPrefetcher.isInitialized) mediaPrefetcher.cancelPrefetch()
        PlaybackCommands.prioritizeManualQueue(active)
        val nextIndex = when {
            active.currentMediaItemIndex + 1 < active.mediaItemCount -> active.currentMediaItemIndex + 1
            active.repeatMode == Player.REPEAT_MODE_ALL && active.mediaItemCount > 1 -> 0
            else -> {
                Log.d(TAG, "AutoMix prepareIncoming: nextIndex out of range")
                return
            }
        }
        if (!MeloXNetworkAvailability.isOnline(this) &&
            !OfflinePlayback.isPlayableOffline(this, active.getMediaItemAt(nextIndex))
        ) {
            Log.d(TAG, "AutoMix prepareIncoming: offline and next not downloaded")
            return
        }
        // Reuse the inactive deck just like upstream MeloX. Constructing and
        // releasing ExoPlayer at every handoff adds avoidable work at song edges.
        val incoming = incomingPlayer ?: buildPlayer(
            managesAudioFocus = false,
            observesSession = false,
        )
        incoming.removeListener(incomingListener)
        incoming.stop()
        incoming.clearMediaItems()
        incoming.setAudioAttributes(audioAttributes, false)
        incoming.setHandleAudioBecomingNoisy(false)
        incoming.repeatMode = active.repeatMode
        incoming.shuffleModeEnabled = false
        incoming.addListener(incomingListener)
        preparedIncomingSeekMs = -1L
        val items = List(active.mediaItemCount) { active.getMediaItemAt(it) }
        incoming.setMediaItems(items, nextIndex, 0L)
        incoming.volume = 0f
        incoming.prepare()
        incomingPlayer = incoming
        preparedMixSourceId = sourceId
        preparedMixTargetId = active.getMediaItemAt(nextIndex).mediaId
        mixStartedAt = 0L
        Log.i(TAG, "AutoMix prepareIncoming done: nextIndex=$nextIndex, nextId=${preparedMixTargetId}")
    }

    private fun startAutoMixAnalysis(
        active: ExoPlayer,
        sourceId: String,
        settings: MeloXAutoMixSettings,
    ) {
        val currentIndex = active.currentMediaItemIndex
        val nextIndex = when {
            currentIndex + 1 < active.mediaItemCount -> currentIndex + 1
            active.repeatMode == Player.REPEAT_MODE_ALL && active.mediaItemCount > 1 -> 0
            else -> return
        }
        if (currentIndex !in 0 until active.mediaItemCount) return
        val outgoingItem = active.getMediaItemAt(currentIndex)
        val incomingItem = active.getMediaItemAt(nextIndex)
        val outgoingAnalysisItem = outgoingItem.copyWithStandardAnalysisUri()
        val incomingAnalysisItem = incomingItem.copyWithStandardAnalysisUri()
        // Non-NetEase ids hash to a stable analysis id; requiring a numeric
        // mediaId silently disabled smart AutoMix for every other source.
        val outgoingId = outgoingItem.analysisSongId()
        val incomingId = incomingItem.analysisSongId()
        mixAnalysisSourceId = sourceId
        analyzedMixPlan = null
        mixAnalysisJob = serviceScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    withTimeout(20_000L) {
                        val (outgoing, incomingAnalysis) = coroutineScope {
                            val outgoingDeferred = async { analyzeFullTrack(outgoingAnalysisItem, outgoingId) }
                            val incomingDeferred = async { analyzeFullTrack(incomingAnalysisItem, incomingId) }
                            outgoingDeferred.await() to incomingDeferred.await()
                        }
                        val plan = MeloXAutoMixTransitionScorer.plan(settings, outgoing, incomingAnalysis)
                            ?: error(
                                "analysis rejected: outgoing=${"%.3f".format(outgoing.confidence)}/" +
                                    "${"%.1f".format(outgoing.bpm)} BPM, incoming=" +
                                    "${"%.3f".format(incomingAnalysis.confidence)}/" +
                                    "${"%.1f".format(incomingAnalysis.bpm)} BPM, " +
                                    "minimum=${"%.3f".format(settings.minimumConfidence)}",
                            )
                        Triple(plan, outgoing, incomingAnalysis)
                    }
            }
            }
            val analysisState = "prepared=$preparedMixSourceId, analysisSource=$mixAnalysisSourceId, current=$sourceId"
            result.onSuccess { (plan, outgoing, _) ->
                if (mixAnalysisSourceId == sourceId) {
                    MeloXAudioReactiveRuntime.attach(sourceId, outgoing)
                    analyzedMixPlan = plan
                    Log.i(
                        TAG,
                        "AutoMix analysis ready: source=$sourceId, start=${plan.outgoingStartMs}, " +
                            "incoming=${plan.incomingStartMs}, duration=${plan.durationMs}",
                    )
                } else {
                    Log.w(TAG, "AutoMix analysis result discarded: $analysisState")
                }
            }.onFailure { error ->
                if (mixAnalysisSourceId == sourceId) {
                    analyzedMixPlan = null
                    Log.w(TAG, "AutoMix smart analysis unavailable for $sourceId: ${error.message}")
                } else {
                    Log.w(TAG, "AutoMix analysis failure discarded: $analysisState, error=${error.message}")
                }
            }
            mixAnalysisJob = null
        }
    }

    /**
     * Incoming has already been playing for the entire overlap. Promotion must
     * therefore never seek it again: seeking at handoff creates the audible
     * forward/backward jump reported at the outgoing song's original endpoint.
     */
    private fun completeAutoMix(old: ExoPlayer, incoming: ExoPlayer) {
        if (incoming.playerError != null || incoming.playbackState == Player.STATE_IDLE ||
            incoming.playbackState == Player.STATE_ENDED
        ) {
            Log.w(TAG, "Refusing to promote unhealthy incoming deck; rolling back")
            val oldPosition = old.currentPosition.coerceAtLeast(0L)
            val oldWasPlaying = old.playWhenReady && !suppressAutoplayAfterRestore
            cancelPreparedMix()
            old.volume = mixBaseVolume
            old.setPlaybackSpeed(1f)
            when {
                old.playerError != null || old.playbackState == Player.STATE_IDLE -> {
                    // Outgoing is dead too: invalidate + re-prepare it.
                    invalidateResolvedUrl(old.currentMediaItem)
                    invalidateCachedBytes(old.currentMediaItem)
                    old.seekTo(old.currentMediaItemIndex, oldPosition)
                    old.prepare()
                    if (oldWasPlaying) old.play() else old.pause()
                }
                old.playbackState == Player.STATE_ENDED -> {
                    if (!skipForwardFromError(old)) old.pause()
                }
                !old.isPlaying -> old.play()
            }
            return
        }
        val outgoingItem = old.currentMediaItem
        val incomingItem = incoming.currentMediaItem
        val handoverKey = "$mixStartedAt:" +
            (incomingItem?.let { entryIdOf(it, incoming.currentMediaItemIndex) } ?: "?")
        handler.removeCallbacks(mixEnvelope)
        incoming.removeListener(incomingListener)
        incoming.repeatMode = old.repeatMode
        incoming.shuffleModeEnabled = false
        mixEqualizerEnvelope.release()
        old.volume = 0f
        incoming.volume = mixBaseVolume
        incoming.setPlaybackSpeed(1f)
        val managesAudioFocus = shouldManageAudioFocus()
        incoming.setAudioAttributes(audioAttributes, managesAudioFocus)
        incoming.setHandleAudioBecomingNoisy(
            MeloXSettingsPreferences.boolean(this, "playback_pause_on_noisy", true),
        )
        appliedAudioFocusPolicy = managesAudioFocus
        incoming.addListener(playerListener)
        val session = mediaSession ?: error("MediaSession unavailable during AutoMix handoff")
        if (session.player !== incoming) session.setPlayer(incoming)
        // Publish both deck references together. After this point cleanup must
        // not throw, otherwise recovery could mistake the promoted deck for the
        // standby player and stop the song that is already audible.
        synchronized(autoMixStateLock) {
            player = incoming
            incomingPlayer = old
            mixSessionOnIncoming = false
            autoMixRetrySourceId = null
            autoMixRetryAfterRealtimeMs = 0L
            preparedMixSourceId = null
            preparedMixTargetId = null
            mixAnalysisJob?.cancel()
            mixAnalysisJob = null
            mixAnalysisSourceId = null
            analyzedMixPlan = null
            mixStartedAt = 0L
            mixDurationMs = 0L
            mixOutgoingStartPositionMs = 0L
            mixIncomingStartPositionMs = 0L
            mixLastProgress = 0.0
        }
        audioOffloadAllowed = null
        syncAudioOffloadPolicy(incoming)
        // Handover sync: EQ + system-lyrics publisher must follow the deck.
        runCatching { equalizerController.attach(incoming.audioSessionId) }
        runCatching { superLyricPublisher?.setPlayer(incoming) }
        runCatching { superLyricPublisher?.syncPlayback() }
        // Sleep stop is handover-aware: the outgoing occurrence being the
        // armed target (by entry id), or a deadline that hit mid-fade,
        // stops the incoming deck now that the fade has completed —
        // never mid-crossfade.
        val outgoingEntryId = outgoingItem?.let {
            entryIdOf(it, old.currentMediaItemIndex)
        }
        if (pendingSleepStopAfterHandover ||
            MeloXSleepTimer.onAutoMixHandover(
                this, outgoingEntryId, outgoingItem?.mediaId,
            ) == MeloXSleepTimer.EndOfTrackAction.StopNow
        ) {
            pendingSleepStopAfterHandover = false
            MeloXSleepTimer.clear(this)
            sleepEndTrackMediaId = null
            incoming.pause()
            incoming.volume = mixBaseVolume
            sleepFadeBaseVolume = null
        }
        // Transition side effects exactly once per handover: the incoming
        // deck never fires onMediaItemTransition for the track it is
        // already playing, so without this AutoMix tracks missed history /
        // stats / recent, Jellyfin Started, preview notice and prefetch.
        if (lastHandoverSideEffectsKey != handoverKey) {
            lastHandoverSideEffectsKey = handoverKey
            runCatching { runHandoverSideEffects(outgoingItem, incoming) }
                .onFailure { Log.w(TAG, "Handover side effects failed", it) }
        }
        MeloXAutoMixTransitionRuntime.handoff()
        runCatching { old.removeListener(playerListener) }
        runCatching { old.pause() }
        runCatching { old.stop() }
        runCatching { old.clearMediaItems() }
        runCatching { old.setAudioAttributes(audioAttributes, false) }
        runCatching { old.setHandleAudioBecomingNoisy(false) }
        runCatching { old.setPlaybackSpeed(1f) }
        runCatching { old.volume = 0f }
        runCatching { applyLocalArtworkMetadata(incoming) }
    }

    /** The onMediaItemTransition work a crossfade handover must not skip. */
    private fun runHandoverSideEffects(outgoingItem: MediaItem?, incoming: ExoPlayer) {
        val item = incoming.currentMediaItem ?: return
        recommendationSeed = null
        recommendationRetrySeed = null
        recommendationRetryAfterRealtimeMs = 0L
        // Close the outgoing reporter session + Jellyfin Stopped.
        val reportingJellyfinId = jellyfinReportItemId
        if (reportingJellyfinId != null &&
            PlaybackTrackIdentity.fromMediaItem(item)
                ?.let { it.sourceId.builtIn == MusicSource.Jellyfin && it.value == reportingJellyfinId } != true
        ) {
            reportJellyfinPlayback(null, jellyfinReportPositionMs, JellyfinReportEvent.Stopped)
        }
        if (historyMediaId != null && historyMediaId != item.mediaId) {
            playbackHistoryReporter.recordEnd(
                historyMediaId!!,
                elapsedMs = listenedTimeTracker.elapsedMs(SystemClock.elapsedRealtime()),
            )
        }
        historySongId = item.mediaId.toLongOrNull()
        historyMediaId = item.mediaId
        listenedTimeTracker.reset(SystemClock.elapsedRealtime(), incoming.isPlaying)
        // Incoming already sounded during the fade; re-arm the started
        // guard so markSongActuallyPlayed runs for this occurrence even
        // when it repeats the outgoing mediaId.
        startedMediaId = null
        lastKnownEntryId = entryIdOf(item, incoming.currentMediaItemIndex)
        lastKnownMediaId = item.mediaId
        MeloXAudioReactiveRuntime.select(item.mediaId)
        if (item.mediaId != systemLyricsMediaId) {
            resetSystemLyrics(item)
        }
        publishSystemFavoriteCustomActions()
        applyLocalArtworkMetadata(incoming)
        // History/stats/recent (threshold-gated), Jellyfin Started and the
        // preview/degraded notice all hang off this call.
        if (incoming.isPlaying || incoming.playWhenReady) {
            markSongActuallyPlayed(incoming)
        }
        scheduleBackgroundAnalysis(item)
        scheduleSmartQueueNext(item.mediaId)
        prefetchFollowing(incoming)
        if (MeloXPlaybackModePreferences.autoplay(this) &&
            incoming.currentMediaItemIndex >= incoming.mediaItemCount - 1 &&
            MeloXNetworkAvailability.isOnline(this)
        ) {
            ensureAutoplayRecommendations()
        }
        lanPlayback = buildLanPlayback(incoming)
        lanQueue = readLanQueue(incoming)
        MeloXLanRuntime.onPlaybackUpdated()
        requestQueuePersist(force = true)
    }

    private fun applyLocalArtworkMetadata(active: ExoPlayer) {
        val index = active.currentMediaItemIndex
        if (index !in 0 until active.mediaItemCount) return
        val item = active.getMediaItemAt(index)
        val songId = item.mediaId.toLongOrNull() ?: return
        val localArtwork = downloadStore.localArtworkUri(songId) ?: return
        if (item.mediaMetadata.artworkUri == localArtwork) return
        val localItem = item.buildUpon()
            .setMediaMetadata(
                item.mediaMetadata.buildUpon()
                    .setArtworkUri(localArtwork)
                    .build(),
            )
            .build()
        active.replaceMediaItem(index, localItem)
    }

    private fun skipToNextDownloaded(active: ExoPlayer): Boolean =
        skipToNextMatching(active) { item ->
            // Any store / local file / fully cached, not NetEase only.
            OfflinePlayback.isPlayableOffline(this, item)
        }

    /**
     * 向前（列表循环时允许回卷到队首）跳到第一首满足 [accept] 的曲目并立刻起播。
     * ⚠ **只向前，绝不回退到上一首。**
     */
    private fun skipToNextMatching(active: ExoPlayer, accept: (MediaItem) -> Boolean): Boolean {
        val current = active.currentMediaItemIndex
        if (current !in 0 until active.mediaItemCount) return false
        val forward = ((current + 1) until active.mediaItemCount).toList()
        val wrapped = if (active.repeatMode == Player.REPEAT_MODE_ALL) {
            (0 until current).toList()
        } else {
            emptyList()
        }
        val target = (forward + wrapped).firstOrNull { index -> accept(active.getMediaItemAt(index)) }
            ?: return false
        cancelPreparedMix()
        active.seekToDefaultPosition(target)
        if (active.playbackState == Player.STATE_IDLE) active.prepare()
        if (suppressAutoplayAfterRestore) {
            // 冷启动恢复期只定位到可播曲目，不起播，等用户主动播放。
            active.pause()
        } else {
            active.play()
        }
        return true
    }

    /** 无音源专用：跳到**任意**下一首（单曲循环下不跳，否则会原地打转）。 */
    private fun skipForwardFromUnavailable(active: ExoPlayer): Boolean {
        // 单曲循环：Media3 眼里「下一首」就是自己 ⇒ 跳过去还是这首，只会无限打转。
        if (active.repeatMode == Player.REPEAT_MODE_ONE) return false
        // 整队都无音源 ⇒ 别再跳了，否则 error → skip → error 会一直转下去。
        // 连续跳过上限 = 队列长度（跳完一圈还没播起来，就说明确实一首都播不了）。
        if (unavailableSkipStreak >= active.mediaItemCount.coerceAtLeast(1)) {
            Log.w(TAG, "Skipped $unavailableSkipStreak unavailable items in a row; stop to avoid a loop")
            unavailableSkipStreak = 0
            active.pause()
            return false
        }
        unavailableSkipStreak++
        return skipToNextMatching(active) { true }
    }

    private fun httpStatusOf(error: PlaybackException): Int? {
        var cursor: Throwable? = error
        var depth = 0
        while (cursor != null && depth++ < 8) {
            if (cursor is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                return cursor.responseCode
            }
            cursor = cursor.cause
        }
        return null
    }

    private fun invalidateCachedBytes(item: MediaItem?) {
        val uri = item?.localConfiguration?.uri ?: return
        runCatching {
            // Every account/quality/config variant of this URI (v2 keys
            // and legacy), not just the current identity's key.
            MeloXMediaCache.invalidateForUri(this, uri.toString())
        }.onFailure { Log.w(TAG, "Cache invalidation failed", it) }
    }

    /**
     * Drop the resolver's cached signed URL for [item] so the re-prepare
     * re-resolves instead of retrying the dead CDN link (403/410).
     */
    private fun invalidateResolvedUrl(item: MediaItem?) {
        val uri = item?.localConfiguration?.uri ?: return
        if (::playbackResolver.isInitialized) {
            runCatching { playbackResolver.invalidate(uri.toString()) }
                .onFailure { Log.w(TAG, "Resolver invalidation failed", it) }
        }
    }

    /**
     * Canonical playback cache key. Quality comes from the URI itself
     * (the tier the item was queued at), never from the network-policy
     * effective quality: switching Wi-Fi/mobile presets used to change
     * every key and orphan the cache. [sourceIdentity] is the actual
     * resolved source (label + actual tier), so bytes from a degraded or
     * cross-source resolution never share the native full-track entry.
     * Resolver-config identity is deliberately absent: the actual source
     * already captures its effect, and config churn orphaned entries.
     */
    private fun cacheKeyForUri(uri: String, sourceIdentity: String? = null): String {
        val parsed = runCatching { android.net.Uri.parse(uri) }.getOrNull()
        val quality = parsed?.getQueryParameter("quality")
            ?: parsed?.getQueryParameter("qualityTier")
            ?: "default"
        return MeloXMediaCache.buildKey(
            uri = uri,
            accountFingerprint = accountCacheFingerprint(),
            quality = quality,
            sourceIdentity = sourceIdentity,
        ) ?: uri
    }

    /** The `a=` component of the current account's cache keys. */
    private fun accountKeyComponent(): String =
        cacheKeyForUri("melox://account-probe")
            .substringAfter("|a=", "").substringBefore("|", "")

    /**
     * Stable per-account identity for cache keys: account ids (uin /
     * userId / accountId / server+user), never raw cookie/token text.
     * Credential refresh therefore keeps the same keys; logout or an
     * account switch changes the fingerprint and [checkAccountFingerprintChanged]
     * invalidates the previous account's entries. NetEase exposes no user
     * id in its cookie, so the stable MUSIC_U value (not the rotating
     * __csrf etc.) stands in for it. The result is hashed again by
     * [MeloXMediaCache.buildKey] before entering any key.
     */
    private fun accountCacheFingerprint(): String {
        val store = com.lladlam.melox.core.music.provider.PlaybackAccountStore
        fun cookieValue(cookie: String, name: String): String =
            cookie.split(';').firstNotNullOfOrNull { part ->
                val trimmed = part.trim()
                trimmed.takeIf { it.startsWith("$name=") }
                    ?.substringAfter('=')?.takeIf(String::isNotBlank)
            }.orEmpty()
        val parts = listOf(
            "netease:" + cookieValue(
                runCatching { store.neteaseCookie(this) }.getOrDefault(""), "MUSIC_U",
            ),
            "qq:" + runCatching { store.qqSession(this).uin }.getOrDefault(""),
            "kugou:" + runCatching { store.kugouSession(this).userId.toString() }.getOrDefault(""),
            "kugou_lite:" + runCatching { store.kugouLiteSession(this).userId.toString() }.getOrDefault(""),
            "kuwo:" + runCatching { store.kuwoSession(this).userId }.getOrDefault(""),
            "bilibili:" + runCatching {
                com.lladlam.melox.core.provider.bilibili.BilibiliSessionStore.read(this).userId
            }.getOrDefault(""),
            "spotify:" + runCatching {
                com.lladlam.melox.core.provider.spotify.SpotifySessionStore.read(this).accountId
            }.getOrDefault(""),
            "jellyfin:" + runCatching {
                com.lladlam.melox.core.provider.jellyfin.JellyfinSessionStore.read(this)
                    .let { "${it.serverUrl}:${it.userId}" }
            }.getOrDefault(""),
            "apple:" + runCatching {
                com.lladlam.melox.core.provider.applemusic.AppleMusicSessionStore.read(this)
                    .let { if (it.musicUserToken.isNotBlank()) it.storefront else "" }
            }.getOrDefault(""),
        )
        return parts.joinToString("|")
    }

    /**
     * Logout / account-switch cache invalidation. Runs at service start
     * (against the persisted previous fingerprint, covering logout while
     * the service was dead) and on the maintenance tick (covering logout
     * while alive). Logout code elsewhere can also call
     * [invalidateCacheForAccount] directly with the pre-logout fingerprint.
     */
    private fun checkAccountFingerprintChanged() {
        // Only the hashed a= component is persisted/compared, never the
        // raw account identity (which contains credential-adjacent values).
        val current = accountKeyComponent()
        val prefs = getSharedPreferences(CACHE_ACCOUNT_PREFS, Context.MODE_PRIVATE)
        val previous = lastAccountFingerprint
            ?: prefs.getString(CACHE_ACCOUNT_FP_KEY, null)
        if (previous != null && previous != current) {
            val removed = runCatching {
                MeloXMediaCache.invalidateForAccountComponent(this, previous)
            }.getOrDefault(0)
            Log.i(TAG, "Account changed; invalidated $removed cached entries")
        }
        if (previous != current) {
            prefs.edit().putString(CACHE_ACCOUNT_FP_KEY, current).apply()
        }
        lastAccountFingerprint = current
    }

    /**
     * Error classification so a dead CDN URL / decode failure / network blip
     * is never a dead end: 401/403/410 drop cached bytes and re-resolve,
     * decode errors skip, IO errors back off and retry. Returns true when
     * handled; false falls through to the unavailable-source path.
     */
    /** Removes a corrupt/missing download so resolution falls back online. */
    private fun invalidateDownloaded(item: MediaItem): Boolean {
        var removed = false
        val songId = item.mediaId.toLongOrNull()
        if (songId != null && ::downloadStore.isInitialized &&
            runCatching { downloadStore.contains(songId) }.getOrDefault(false)
        ) {
            runCatching { downloadStore.remove(songId) }
            removed = true
        }
        val identity = PlaybackTrackIdentity.fromMediaItem(item)
        if (identity != null && ::providerDownloadStore.isInitialized &&
            runCatching { providerDownloadStore.isDownloaded(identity) }.getOrDefault(false)
        ) {
            runCatching { providerDownloadStore.remove(identity) }
            removed = true
        }
        return removed
    }

    private fun isDownloadedItem(item: MediaItem): Boolean =
        OfflinePlayback.isDownloaded(this, item) &&
            PlaybackTrackIdentity.fromMediaItem(item)?.sourceId?.builtIn != MusicSource.Local

    /**
     * Forward skip for hard errors. Unlike the unavailable-source skip,
     * repeat-one does not trap playback on a track that cannot decode /
     * whose link is dead: it moves to the next occurrence (wrapping).
     */
    private fun skipForwardFromError(active: ExoPlayer): Boolean {
        if (active.mediaItemCount <= 1) return false
        if (unavailableSkipStreak >= active.mediaItemCount.coerceAtLeast(1)) {
            unavailableSkipStreak = 0
            active.pause()
            return false
        }
        unavailableSkipStreak++
        if (active.repeatMode == Player.REPEAT_MODE_ONE) {
            cancelPreparedMix()
            val target = (active.currentMediaItemIndex + 1) % active.mediaItemCount
            active.seekToDefaultPosition(target)
            if (active.playbackState == Player.STATE_IDLE) active.prepare()
            if (suppressAutoplayAfterRestore) active.pause() else active.play()
            return true
        }
        return skipToNextMatching(active) { true }
    }

    private fun handleClassifiedPlaybackError(active: ExoPlayer, error: PlaybackException): Boolean {
        if (isUnavailableSourceError(error)) return false
        // Crossfade: outgoing deck died mid-fade -> finish on incoming if healthy.
        if (mixStartedAt > 0L && active === player) {
            val incoming = incomingPlayer
            if (incoming != null && incoming.playerError == null &&
                incoming.playbackState != Player.STATE_IDLE &&
                incoming.playbackState != Player.STATE_ENDED
            ) {
                Log.w(TAG, "Outgoing deck error during crossfade; completing on incoming")
                completeAutoMix(active, incoming)
                return true
            }
            // Both decks dead: cancel the mix and fall through so the
            // outgoing deck is invalidated + re-prepared / skipped below
            // instead of leaving two dead decks and silence.
            cancelPreparedMix()
            active.volume = mixBaseVolume
            active.setPlaybackSpeed(1f)
        }
        val item = active.currentMediaItem ?: return false
        val mediaId = item.mediaId
        val entryId = entryIdOf(item, active.currentMediaItemIndex)
        val attempts = errorAttempts[mediaId] ?: 0
        val status = httpStatusOf(error)
        val decodeError = error.errorCode in setOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        )
        val ioError = error.errorCode in setOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
            PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
        val position = active.currentPosition.coerceAtLeast(0L)
        val wasPlaying = active.playWhenReady && !suppressAutoplayAfterRestore
        fun reprepare(atPositionMs: Long = position) {
            active.seekTo(active.currentMediaItemIndex, atPositionMs)
            active.prepare()
            if (wasPlaying) active.play() else active.pause()
        }
        // Downloaded file missing/corrupt: drop the download and fall back
        // to online resolution once instead of dead-ending on local bytes.
        if ((decodeError || ioError) && isDownloadedItem(item) &&
            MeloXNetworkAvailability.isOnline(this) && attempts < 1
        ) {
            errorAttempts[mediaId] = attempts + 1
            invalidateDownloaded(item)
            invalidateCachedBytes(item)
            invalidateResolvedUrl(item)
            Log.w(TAG, "Downloaded copy of $mediaId unusable; falling back online")
            reprepare()
            return true
        }
        when {
            status != null && (status in setOf(401, 403, 404, 410, 416) || status >= 500) -> {
                // Dead/stale signed URL (404/410), range splice against a
                // changed resource (416), auth expiry (401/403) or server
                // failure (5xx): invalidate resolver + cache and re-resolve
                // once (twice for auth), then skip. Retrying the same URL
                // verbatim was the dead end.
                invalidateResolvedUrl(item)
                invalidateCachedBytes(item)
                val limit = if (status in setOf(401, 403, 410)) 2 else 1
                if (attempts < limit) {
                    errorAttempts[mediaId] = attempts + 1
                    Log.w(TAG, "HTTP $status for $mediaId; invalidated, re-resolving (${attempts + 1}/$limit)")
                    reprepare()
                } else {
                    errorAttempts.remove(mediaId)
                    MeloXPlaybackNotice.show(this, "《${item.mediaMetadata.title}》链接已失效，已跳过")
                    if (!skipForwardFromError(active)) active.pause()
                }
                return true
            }
            decodeError -> {
                invalidateCachedBytes(item)
                if (isDownloadedItem(item)) invalidateDownloaded(item)
                errorAttempts.remove(mediaId)
                MeloXPlaybackNotice.show(this, "《${item.mediaMetadata.title}》格式无法解码，已跳过")
                // Repeat-one must not loop a decode error forever.
                if (!skipForwardFromError(active)) active.pause()
                return true
            }
            ioError -> {
                if (!MeloXNetworkAvailability.isOnline(this)) return false
                if (attempts < 3) {
                    errorAttempts[mediaId] = attempts + 1
                    val delayMs = 1_000L shl attempts
                    Log.w(TAG, "IO error for $mediaId; retry ${attempts + 1}/3 in ${delayMs}ms")
                    handler.postDelayed({
                        // Validate before re-playing: same deck, same queue
                        // occurrence, user has not paused meanwhile. A seek
                        // meanwhile is honoured by re-preparing at the
                        // current position, not the error position.
                        if (player !== active) return@postDelayed
                        if (entryIdOfCurrent(active) != entryId) return@postDelayed
                        if (!active.playWhenReady || suppressAutoplayAfterRestore) {
                            return@postDelayed
                        }
                        reprepare(active.currentPosition.coerceAtLeast(0L))
                    }, delayMs)
                } else {
                    errorAttempts.remove(mediaId)
                    active.pause()
                    MeloXPlaybackNotice.show(this, "网络异常，播放已暂停，点播放可重试")
                }
                return true
            }
        }
        return false
    }

    private fun isUnavailableSourceError(error: PlaybackException): Boolean {
        var cursor: Throwable? = error
        var depth = 0
        while (cursor != null && depth++ < 8) {
            if (cursor is MeloXPlaybackUnavailableException) return true
            cursor = cursor.cause
        }
        return false
    }

    /**
     * Feed the reporter a position sample (~1/s from lanStateRunnable,
     * forced on start/pause). Without samples the threshold is only
     * judged at track end; with them startplay + stats fire on time.
     */
    private fun feedReporterProgress(active: Player, force: Boolean = false) {
        if (!::playbackHistoryReporter.isInitialized) return
        val item = active.currentMediaItem ?: return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastReporterProgressMs < 1_000L) return
        lastReporterProgressMs = now
        playbackHistoryReporter.onProgress(
            mediaKey = item.mediaId,
            positionMs = active.currentPosition.coerceAtLeast(0L),
            durationMs = active.duration.takeIf { it != C.TIME_UNSET && it > 0L },
            isPlaying = active.isPlaying,
            speed = active.playbackParameters.speed,
        )
    }

    /**
     * 这首歌**真的出声了** —— 「播过一首歌」的唯一合法落库点。
     *
     * 播放历史（网易云 weblog）与自动缓存计数都只在这里写，不再写在
     * `onMediaItemTransition`：无音源的歌照样会触发 transition，却永远不会出声。
     * [startedMediaId] 做去重，暂停/恢复、单曲循环重播都不会重复记。
     */
    private fun markSongActuallyPlayed(active: Player) {
        active.currentMediaItem?.mediaId?.let(errorAttempts::remove)
        unavailableSkipStreak = 0
        offlineErrorSkipStreak = 0
        val item = active.currentMediaItem ?: return
        if (item.mediaId == startedMediaId) return
        startedMediaId = item.mediaId
        historyMediaId = item.mediaId
        historySongId = item.mediaId.toLongOrNull()
        val resumePositionMs = active.currentPosition
        // Local stats / recent-play / auto-cache count only once the play
        // reaches the reporter's threshold (>=30s or >=50%): a 0.1s skip
        // must not pollute stats, history or recommendations. The
        // callback re-arms on repeat-one loops via reporter.onRepeat.
        playbackHistoryReporter.recordStart(
            item,
            // Actual position where this play really started (resume /
            // together seek), so recent/resume never rewind to 0.
            startPositionMs = resumePositionMs.coerceAtLeast(0L),
            onThresholdReached = {
            // 最近播放覆盖所有渠道；续播位置随记录一起写，同步后其它
            // 设备能接着本次进度播。
            // Together guard: peer-driven position/history must not land
            // in local recent-play while a Together session is live.
            if (!MeloXLanRuntime.togetherPositionGuardActive) {
                MeloXRecentPlayStore.record(this, item, resumePositionMs = resumePositionMs)
            }
            // 播放统计的身份键与 WebDAV 快照对齐（Lyra stableKey），
            // 元数据随记随存，SyncTrackStat.name/artist 等才不是空串。
            val statsIdentity = PlaybackTrackIdentity.decode(item.mediaId)
            val statsChannel = statsIdentity?.sourceId?.value?.lowercase()
            val statsAudio = statsIdentity?.value?.takeIf(String::isNotBlank) ?: item.mediaId
            val statsKey = MeloXPlaybackStatsStore.statsKeyOf(statsChannel ?: "local", statsAudio)
            val statsMetadata = item.mediaMetadata
            val statsExtras = statsMetadata.extras
            MeloXPlaybackStatsStore.record(
                this,
                statsKey,
                name = statsExtras?.getString(PlaybackTrackIdentity.TitleExtra)
                    ?.takeIf(String::isNotBlank)
                    ?: statsMetadata.title?.toString().orEmpty(),
                artist = statsExtras?.getString(PlaybackTrackIdentity.ArtistExtra)
                    ?.takeIf(String::isNotBlank)
                    ?: statsMetadata.artist?.toString().orEmpty(),
                album = statsExtras?.getString(PlaybackTrackIdentity.AlbumExtra)
                    ?.takeIf(String::isNotBlank)
                    ?: statsMetadata.albumTitle?.toString().orEmpty(),
                coverUrl = statsExtras?.getString(PlaybackTrackIdentity.ArtworkExtra)
                    ?.takeIf(String::isNotBlank)
                    ?: statsMetadata.artworkUri?.toString().orEmpty(),
                durationMs = statsExtras?.getLong(PlaybackTrackIdentity.DurationMsExtra, 0L) ?: 0L,
            )
            if (item.mediaId.toLongOrNull() != null) {
                downloadStore.recordPlayback(item)
            }
        })
        // Anchor the accumulator at the real start position.
        feedReporterProgress(active, force = true)
        surfaceResolutionNotice(item)
        reportJellyfinPlayback(item, active.currentPosition, JellyfinReportEvent.Started)
        Log.d(TAG, "Playback actually started for mediaId=${item.mediaId}")
    }

    /**
     * Preview / degraded / unverified-match resolutions are never silent:
     * when the track actually starts sounding, toast the resolver's label.
     * Unknown actual quality is surfaced via PlaybackResolutionNotice.state
     * (player UI badge shows 未知) rather than a toast on every such track.
     */
    private fun surfaceResolutionNotice(item: MediaItem) {
        val notice = PlaybackResolutionNotice.latest ?: return
        val identity = PlaybackTrackIdentity.fromMediaItem(item) ?: return
        if (notice.trackKey != "${identity.sourceId.value}:${identity.value}") return
        val message = notice.message ?: return
        val title = item.mediaMetadata.title?.toString().orEmpty()
        MeloXPlaybackNotice.show(
            this,
            if (title.isBlank()) message else "《$title》$message",
        )
    }

    private enum class JellyfinReportEvent { Started, Progress, Stopped }

    /** Item id + last known position of the Jellyfin track being reported. */
    private var jellyfinReportItemId: String? = null
    private var jellyfinReportPositionMs = 0L
    private var jellyfinLastProgressReportMs = 0L

    /**
     * Jellyfin playback reporting from real player callbacks (start on
     * actual sound, throttled progress, stop on transition/end), replacing
     * the provider's wall-clock estimate that also fired for prefetches.
     */
    private fun reportJellyfinPlayback(
        item: MediaItem?,
        positionMs: Long,
        event: JellyfinReportEvent,
        paused: Boolean = false,
    ) {
        val identity = item?.let(PlaybackTrackIdentity::fromMediaItem)
        val itemId = identity?.takeIf { it.sourceId.builtIn == MusicSource.Jellyfin }?.value
            ?: jellyfinReportItemId
            ?: return
        if (event == JellyfinReportEvent.Started) {
            jellyfinReportItemId = itemId
            jellyfinLastProgressReportMs = SystemClock.elapsedRealtime()
        }
        jellyfinReportPositionMs = positionMs.coerceAtLeast(0L)
        val provider = ProviderPlaybackRuntime.registryOrNull()
            ?.get(MusicSource.Jellyfin)
            as? com.lladlam.melox.core.provider.jellyfin.JellyfinProvider
            ?: return
        runCatching {
            provider.reportPlaybackEvent(
                itemId = itemId,
                positionMs = jellyfinReportPositionMs,
                event = when (event) {
                    JellyfinReportEvent.Started ->
                        com.lladlam.melox.core.provider.jellyfin.JellyfinProvider.ReportEvent.Started
                    JellyfinReportEvent.Progress ->
                        com.lladlam.melox.core.provider.jellyfin.JellyfinProvider.ReportEvent.Progress
                    JellyfinReportEvent.Stopped ->
                        com.lladlam.melox.core.provider.jellyfin.JellyfinProvider.ReportEvent.Stopped
                },
                paused = paused,
            )
        }.onFailure { Log.w(TAG, "Jellyfin playback report failed", it) }
        if (event == JellyfinReportEvent.Stopped) {
            jellyfinReportItemId = null
            jellyfinReportPositionMs = 0L
        }
    }

    private fun hasPreparedMix(): Boolean = preparedMixSourceId != null || mixStartedAt > 0L

    private fun pauseAllAndCancelMix() {
        val outgoing = player
        val incoming = incomingPlayer
        runCatching { outgoing?.pause() }
        runCatching { incoming?.pause() }
        cancelPreparedMix()
    }

    private fun promoteIncomingSessionDuringMix(): Boolean {
        if (mixStartedAt <= 0L) return false
        if (mixSessionOnIncoming) return true
        val incoming = incomingPlayer ?: return false
        if (incoming.currentMediaItem?.mediaId != preparedMixTargetId) return false
        val session = mediaSession ?: return false
        return runCatching {
            mixSessionOnIncoming = true
            session.setPlayer(incoming)
            Log.i(TAG, "AutoMix next: session promoted early to ${preparedMixTargetId}")
            true
        }.getOrElse { error ->
            mixSessionOnIncoming = false
            Log.e(TAG, "AutoMix next: unable to promote incoming session", error)
            false
        }
    }

    private fun cancelPreparedMix(releaseStandby: Boolean = false) {
        // Only when a mix actually exists (or a standby deck must be
        // released): unconditional calls used to cancel mix analysis and
        // churn the standby deck on every monitor tick / transport command.
        if (!hasPreparedMix() &&
            !(releaseStandby && (incomingPlayer != null || mixAnalysisJob?.isActive == true))
        ) {
            // Even with no mix to cancel, never leave the session (the
            // mini-player's source) parked on the standby deck.
            val active = player
            if (active != null && mediaSession?.player !== active &&
                mediaSession?.player === incomingPlayer
            ) {
                runCatching { mediaSession?.setPlayer(active) }
                mixSessionOnIncoming = false
                MeloXAutoMixTransitionRuntime.clear()
            }
            return
        }
        handler.removeCallbacks(mirrorPreparedDeckRunnable)
        synchronized(autoMixStateLock) {
            if (cancellingMix) return
            cancellingMix = true
        }
        try {
            handler.removeCallbacks(mixEnvelope)
            mixEqualizerEnvelope.release()
            mixAnalysisJob?.cancel()
            mixAnalysisJob = null
            mixAnalysisSourceId = null
            analyzedMixPlan = null
            val active = player
            val incoming = incomingPlayer
            // Display must follow the audible deck: restore the session
            // whenever it points at the standby deck, not only when the
            // early-promotion flag survived. A stale flag left the
            // mini-player showing the incoming song over outgoing audio.
            if (active != null && mediaSession?.player !== active &&
                (mixSessionOnIncoming || mediaSession?.player === incoming)
            ) {
                runCatching { mediaSession?.setPlayer(active) }
                    .onFailure { Log.e(TAG, "AutoMix cancellation could not restore outgoing session", it) }
            }
            MeloXAutoMixTransitionRuntime.clear()
            synchronized(autoMixStateLock) {
                mixSessionOnIncoming = false
                if (mixStartedAt > 0L && active != null) {
                    runCatching { active.volume = mixBaseVolume }
                    runCatching { active.setPlaybackSpeed(1f) }
                }
                incomingPlayer?.run {
                    runCatching { removeListener(playerListener) }
                    runCatching { removeListener(incomingListener) }
                    runCatching { pause() }
                    runCatching { stop() }
                    runCatching { clearMediaItems() }
                    runCatching { volume = 0f }
                    runCatching { setPlaybackSpeed(1f) }
                    if (releaseStandby) runCatching { release() }
                }
                if (releaseStandby) incomingPlayer = null
                preparedMixSourceId = null
                preparedMixTargetId = null
                mixStartedAt = 0L
                mixDurationMs = 0L
                mixOutgoingStartPositionMs = 0L
                mixIncomingStartPositionMs = 0L
                mixLastProgress = 0.0
                MeloXAutoMixTransitionRuntime.clear()
                mixSettings = MeloXAutoMixSettings()
                mixPlan = MeloXAutoMixPlan(0L, 0L)
            }
        } finally {
            synchronized(autoMixStateLock) {
                cancellingMix = false
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        val pkg = controllerInfo.packageName
        val uid = controllerInfo.uid
        // External media controllers that are safe to hand the session to:
        //  - Self package (in-app UI)
        //  - Google Car / Bluetooth (universal media consumers)
        //  - System UI (lockscreen card, notification, quick settings)
        //  - vivo 原子随身听 (OriginOS walkman card, wear, system music panel)
        //  - Any process in the system uid range [1000, 2000)
        // Everything else is denied to avoid accidental cross-app leakage.
        val isSystemMediaController = pkg == "com.android.systemui" ||
            pkg == "com.android.bluetooth" ||
            pkg == "com.google.android.projection.gearhead"
        // Exact package names only: prefix matching let any app that
        // registers e.g. com.vivo.music.evil claim full session control.
        // Genuine vivo system components also fall in the system uid range
        // below, so dropping the prefixes does not lock them out.
        val isVivoSystem = pkg == "com.vivo.music" ||
            pkg == "com.vivo.wearmanager" ||
            pkg == "com.iqoo.music"
        val allowed = pkg == packageName ||
            isSystemMediaController ||
            isVivoSystem ||
            uid in 1000 until 2000
        Log.d(TAG, "Controller connected: $pkg (uid=$uid, allowed=$allowed)")
        return mediaSession.takeIf { allowed }
    }

    override fun onDestroy() {
        MeloXCastAudioTap.setStateChangeListener(null)
        if (screenStateReceiverRegistered) {
            runCatching { unregisterReceiver(screenStateReceiver) }
            screenStateReceiverRegistered = false
        }
        com.lladlam.melox.usb.MeloXUsbAudioSession.release()
        // Remote sinks outlive a cancelled service scope; release them before
        // the local player disappears so their polling cannot target a dead session.
        runCatching { com.lladlam.melox.miplay.MiPlaySession.disconnect() }
        // Disconnect before cancelling serviceScope, otherwise the coroutine
        // is cancelled before it can tell the renderer to stop.
        runCatching {
            kotlinx.coroutines.runBlocking {
                kotlinx.coroutines.withTimeoutOrNull(1_500L) {
                    com.lladlam.melox.dlna.DlnaSession.disconnect(resumeLocal = false)
                }
            }
        }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wifiLock = null
        getSystemService(NotificationManager::class.java).cancel(ANALYSIS_NOTIFICATION_ID)
        MeloXLanRuntime.detach(this)
        handler.removeCallbacks(lanStateRunnable)
        lanCastReceiver?.stop()
        lanCastReceiver = null
        com.lladlam.melox.core.autosync.AutoSyncPlaybackBridge.audioResolver = null
        com.lladlam.melox.core.autosync.AutoSyncPlaybackBridge.isCurrentTrack = { false }
        persistQueueIfEnabled(immediate = true)
        historyMediaId?.let {
            playbackHistoryReporter.recordEnd(
                it, elapsedMs = listenedTimeTracker.elapsedMs(SystemClock.elapsedRealtime()),
            )
        }
        historySongId = null
        historyMediaId = null
        playbackHistoryReporter.close()
        handler.removeCallbacks(modeMonitor)
        handler.removeCallbacks(queuePersistRunnable)
        recommendationJob?.cancel()
        playlistAnalysisJob?.cancel()
        backgroundAnalysisJob?.cancel()
        smartQueueJob?.cancel()
        prefetchJob?.cancel()
        runCatching { mediaPrefetcher.cancel() }
        runCatching { MeloXAudioAnalysisRuntime.cancel() }
        systemLyricsJob?.cancel()
        VivoAtomicIslandBridge.clear(this)
        runCatching { lyricsNotificationArtwork.shutdown() }
        getSystemService(NotificationManager::class.java).cancel(LYRICS_NOTIFICATION_ID)
        serviceScope.cancel()
        cancelPreparedMix(releaseStandby = true)
        equalizerController.release()
        autoMixAnalyzer.clear()
        mediaPrefetcher.clearAnalysisFiles()
        MeloXAudioReactiveRuntime.clear()
        mediaSession?.release()
        mediaSession = null
        colorOsLyricsPublisher?.release()
        colorOsLyricsPublisher = null
        superLyricPublisher?.stop()
        superLyricPublisher = null
        player?.removeListener(playerListener)
        player?.release()
        player = null
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        persistQueueIfEnabled(immediate = true)
        super.onTaskRemoved(rootIntent)
    }

    private fun savePreTogetherQueue(active: ExoPlayer) {
        if (togetherActive || savedPreTogetherQueue != null) return
        if (active.mediaItemCount == 0) return
        savedPreTogetherQueue = Triple(
            (0 until active.mediaItemCount).map(active::getMediaItemAt),
            active.currentMediaItemIndex.coerceAtLeast(0),
            active.currentPosition.coerceAtLeast(0L),
        )
        savedPreTogetherRepeatMode = active.repeatMode
    }

    private fun restorePreTogetherQueue(active: ExoPlayer) {
        val saved = savedPreTogetherQueue ?: return
        savedPreTogetherQueue = null
        if (saved.first.isEmpty()) return
        active.setMediaItems(saved.first, saved.second.coerceIn(0, saved.first.lastIndex), saved.third)
        active.repeatMode = savedPreTogetherRepeatMode
        active.prepare()
        active.pause()
    }

    private fun persistQueueIfEnabled(immediate: Boolean = false) {
        // Never persist a together/relay queue: its URIs embed peer tokens.
        // The LAN guard also covers hosting Together, where the local
        // togetherActive flag (guest takeover) is not set.
        if (togetherActive || MeloXLanRuntime.togetherPositionGuardActive) return
        if (!MeloXSettingsPreferences.boolean(this, "playback_save_queue", true)) {
            // Turning save-queue off clears the archive instead of reviving
            // an ancient queue when re-enabled.
            runCatching { MeloXPlaybackQueueStore.clear(this) }
            return
        }
        // System-lyrics title must not be persisted as the track title.
        player?.let(::restoreSystemLyricsMetadata)
        player?.let { MeloXPlaybackQueueStore.save(this, it, flush = immediate) }
        runCatching { MeloXSmartQueueBuilder.saveState(this) }
    }

    /**
     * 可靠持久化队列：除 `onDestroy`/`onTaskRemoved` 外，在**时间线变化**
     * （`playQueue` 一次性 setMediaItems 后立刻触发）和**切歌**
     * （`onMediaItemTransition`）立即落盘，并辅以播放中的周期写（覆盖进度断点）。
     *
     * 旧实现只在 `onDestroy` 写：vivo 杀进程（OOM / 划后台 / 重启）不保证
     * `onDestroy` 跑 ⇒ `melox_playback_queue` 长期为空 ⇒ 冷启动 `restorePersistedQueue`
     * 读到 null，待播放列表为空（或只剩 UI 侧 `restoreLastPlaybackIfNeeded` 塞的 1 首）。
     *
     * `handler` 是主线程 Looper，写 prefs 走 `apply()`（非 flush）避免卡 UI；
     * `onDestroy`/`onTaskRemoved` 走 `immediate=true` 的 `commit()` 保证退出前落盘。
     */
    private var lastQueuePersistElapsedMs = 0L
    private val QUEUE_PERSIST_INTERVAL_MS = 10_000L
    private val queuePersistRunnable = object : Runnable {
        override fun run() {
            val active = player
            if (active != null && active.isPlaying && active.mediaItemCount > 0) {
                requestQueuePersist(force = false)
            }
            handler.postDelayed(this, QUEUE_PERSIST_INTERVAL_MS)
        }
    }

    private val queuePersistDebounce = Runnable { persistQueueIfEnabled(immediate = false) }
    private fun requestQueuePersist(force: Boolean) {
        if (togetherActive || MeloXLanRuntime.togetherPositionGuardActive ||
            updatingSystemLyricsMetadata
        ) return
        val active = player ?: return
        if (active.mediaItemCount == 0) return
        // Metadata-only edits (lyrics line, favorite, artwork, duration)
        // keep the structural signature: no persist churn.
        val signature = queueSignature(active, includeIndex = true)
        if (signature == lastPersistedQueueSignature) return
        val now = SystemClock.elapsedRealtime()
        // Throttle check before marking the signature persisted: marking
        // first meant a throttled change was recorded as saved and never
        // retried (the periodic runnable saw an unchanged signature).
        if (!force && now - lastQueuePersistElapsedMs < QUEUE_PERSIST_INTERVAL_MS) return
        lastPersistedQueueSignature = signature
        lastQueuePersistElapsedMs = now
        // Coalesce bursts (smart-queue moves, transitions) into one write.
        handler.removeCallbacks(queuePersistDebounce)
        handler.postDelayed(queuePersistDebounce, if (force) 300L else 0L)
    }

    private fun persistQueuePositionIfEnabled(active: ExoPlayer) {
        // Together position/index must never land in the local archive.
        if (togetherActive || MeloXLanRuntime.togetherPositionGuardActive) return
        if (!MeloXSettingsPreferences.boolean(this, "playback_save_queue", true)) return
        if (active.mediaItemCount == 0) return
        val index = active.currentMediaItemIndex.coerceAtLeast(0)
        val current = active.currentMediaItem
        MeloXPlaybackQueueStore.savePosition(
            this,
            index,
            active.currentPosition.coerceAtLeast(0L),
            entryId = current?.mediaMetadata?.extras
                ?.getString(PlaybackCommands.QUEUE_ENTRY_ID_KEY),
            mediaId = current?.mediaId,
            occurrence = if (current == null) {
                0
            } else {
                (0 until index).count { active.getMediaItemAt(it).mediaId == current.mediaId }
            },
        )
    }

    private fun restorePersistedQueue(active: ExoPlayer) {
        if (!MeloXSettingsPreferences.boolean(this, "playback_save_queue", true)) return
        if (active.mediaItemCount > 0) return
        // Suppress prefetch/analysis/smart/autoplay from the moment restore
        // starts until the first user play; the archive read + JSON parse
        // run off the main thread so cold start never blocks on it.
        suppressAutoplayAfterRestore = true
        serviceScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { MeloXPlaybackQueueStore.read(this@MeloXPlaybackService) }
                    .getOrNull()
            } ?: run {
                suppressAutoplayAfterRestore = false
                return@launch
            }
            if (player !== active || active.mediaItemCount > 0) {
                // User already started something else; restore stands down.
                suppressAutoplayAfterRestore = false
                return@launch
            }
            MeloXPlaybackModeRuntime.heartModeActive = saved.heartMode
            if (MeloXPlaybackModePreferences.smartQueue(this@MeloXPlaybackService) &&
                MeloXPlaybackModePreferences.autoMix(this@MeloXPlaybackService)
            ) {
                if (!MeloXSmartQueueBuilder.restoreState(
                        this@MeloXPlaybackService, saved.items, saved.index,
                    )
                ) {
                    MeloXSmartQueueBuilder.restoreFromQueue(saved.items, saved.index)
                }
            } else {
                MeloXSmartQueueBuilder.restoreFromQueue(saved.items, saved.index)
            }
            // A position saved at/past the track end (kill during the
            // final transition, stale duration) would restore straight
            // into STATE_ENDED; restart that track instead.
            val savedDurationMs = saved.items.getOrNull(saved.index)
                ?.mediaMetadata?.extras
                ?.getLong(PlaybackTrackIdentity.DurationMsExtra, 0L) ?: 0L
            val restorePositionMs = if (savedDurationMs > 0L &&
                saved.positionMs >= savedDurationMs
            ) {
                0L
            } else {
                saved.positionMs
            }
            active.setMediaItems(saved.items, saved.index, restorePositionMs)
            // No prepare: cold start must not hit the network or skip-toast
            // through an unplayable restored track before the user presses
            // play. Transition side effects stay suppressed via
            // suppressAutoplayAfterRestore until that first play.
            active.pause()
            Log.i(TAG, "Restored persisted playback queue: ${saved.items.size} items, index=${saved.index}")
        }
    }

    /**
     * Expose FAVORITE-family custom actions on the MediaSession so external
     * system controllers (vivo 原子随身听, Wear, lockscreen, Android Auto) can
     * discover a favorite action.
     *
     * We publish multiple ids in parallel because vivo's walkman spec is not
     * publicly documented; covering the AOSP convention, the legacy Google
     * Play Music convention, and a vivo-private fallback maximizes the odds
     * the panel recognizes the action on any given ROM revision.
     */
    private fun publishSystemFavoriteCustomActions() {
        runCatching {
            val session = mediaSession ?: return
            val favorite = player?.currentMediaItem?.mediaMetadata?.extras
                ?.getBoolean(PlaybackTrackIdentity.IsFavoriteExtra, false) == true
            val starIcon = if (favorite) {
                android.R.drawable.btn_star_big_on
            } else {
                android.R.drawable.btn_star_big_off
            }
            val buttons = listOf(
                CommandButton.Builder()
                    .setSessionCommand(SessionCommand(ACTION_CUSTOM_FAVORITE, Bundle()))
                    .setDisplayName("收藏")
                    .setIconResId(starIcon)
                    .build(),
                CommandButton.Builder()
                    .setSessionCommand(SessionCommand(ACTION_CUSTOM_GPM_FAVORITE, Bundle()))
                    .setDisplayName("收藏")
                    .setIconResId(starIcon)
                    .build(),
                // No shuffle button: explicit timeline owns shuffle order.
                CommandButton.Builder()
                    .setPlayerCommand(Player.COMMAND_SET_REPEAT_MODE)
                    .setDisplayName("循环模式")
                    .setIconResId(android.R.drawable.ic_menu_rotate)
                    .build(),
            )
            session.setCustomLayout(buttons)
            Log.i(TAG, "Published ${buttons.size} custom actions on MediaSession")
        }.onFailure { error ->
            Log.w(TAG, "Failed to publish system favorite custom actions", error)
        }
    }

    /**
     * Publishes the two user-selectable media buttons (left / right slot) on
     * the MediaSession. Settings → System lyrics lets the user pick between
     * play-mode cycling, favorite, floating lyrics, or no button.
     */
    private fun refreshNotificationButtons() {
        val session = mediaSession ?: return
        runCatching {
            notificationLeftAction = MeloXNotificationAction.fromPreference(
                MeloXSettingsPreferences.string(this, "notification_left_action", "").takeIf { it.isNotBlank() },
                MeloXNotificationAction.PlayMode,
            )
            notificationRightAction = MeloXNotificationAction.fromPreference(
                MeloXSettingsPreferences.string(this, "notification_right_action", "").takeIf { it.isNotBlank() },
                MeloXNotificationAction.Favorite,
            )
            val buttons = listOfNotNull(
                notificationButton(notificationLeftAction, left = true),
                notificationButton(notificationRightAction, left = false),
            )
            if (buttons != notificationButtons) {
                notificationButtons = buttons
                session.setMediaButtonPreferences(buttons)
                Log.i(TAG, "Updated notification buttons: left=$notificationLeftAction right=$notificationRightAction")
            }
        }.onFailure { error ->
            Log.w(TAG, "Failed to refresh notification buttons", error)
        }
    }

    private fun notificationButton(action: MeloXNotificationAction, left: Boolean): CommandButton? {
        val active = player ?: return null
        val (iconRes, labelRes) = when (action) {
            MeloXNotificationAction.None -> return null
            MeloXNotificationAction.PlayMode -> when {
                MeloXPlaybackModePreferences.shuffle(this) ->
                    R.drawable.ic_melox_notification_shuffle to R.string.notification_mode_shuffle
                active.repeatMode == Player.REPEAT_MODE_ONE ->
                    R.drawable.ic_melox_notification_repeat_one to R.string.notification_mode_repeat_one
                else ->
                    R.drawable.ic_melox_notification_repeat_all to R.string.notification_mode_repeat_all
            }
            MeloXNotificationAction.Favorite -> R.drawable.ic_melox_notification_favorite to R.string.notification_action_favorite
            MeloXNotificationAction.FloatingLyrics -> R.drawable.ic_melox_notification_floating_lyrics to R.string.notification_action_floating_lyrics
        }
        // ICON_UNDEFINED keeps controllers from substituting a predefined icon
        // for our custom glyph.
        return CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setCustomIconResId(iconRes)
            .setDisplayName(getString(labelRes))
            .setSessionCommand(
                SessionCommand(
                    if (left) ACTION_NOTIFICATION_LEFT else ACTION_NOTIFICATION_RIGHT,
                    Bundle.EMPTY,
                ),
            )
            .setSlots(
                if (left) CommandButton.SLOT_BACK_SECONDARY else CommandButton.SLOT_FORWARD_SECONDARY,
                CommandButton.SLOT_OVERFLOW,
            )
            .setEnabled(active.currentMediaItem != null)
            .build()
    }

    private fun handleNotificationAction(action: MeloXNotificationAction): ListenableFuture<SessionResult> = when (action) {
        MeloXNotificationAction.None -> Futures.immediateFuture(
            SessionResult(SessionError.ERROR_NOT_SUPPORTED),
        )
        MeloXNotificationAction.PlayMode -> {
            if (player?.currentMediaItem == null) {
                Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
            } else {
                switchPlayModeCycle()
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
        }
        MeloXNotificationAction.Favorite -> {
            serviceScope.launch {
                handleSystemFavoriteToggle(outcome = { Log.i(TAG, "Notification favorite: $it") })
            }
            Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
        MeloXNotificationAction.FloatingLyrics -> {
            val success = player?.currentMediaItem != null && requestFloatingLyricsPip()
            Futures.immediateFuture(
                SessionResult(
                    if (success) SessionResult.RESULT_SUCCESS else SessionError.ERROR_INVALID_STATE,
                ),
            )
        }
    }

    /** Cycles 列表循环 → 单曲循环 → 随机播放 and never leaves the three states. */
    private fun switchPlayModeCycle() {
        val active = player ?: return
        when {
            MeloXPlaybackModePreferences.shuffle(this) -> {
                PlaybackCommands.setExplicitShuffle(this, active, false)
                active.repeatMode = Player.REPEAT_MODE_ALL
            }
            active.repeatMode == Player.REPEAT_MODE_ONE -> {
                active.repeatMode = Player.REPEAT_MODE_ALL
                PlaybackCommands.setExplicitShuffle(this, active, true)
            }
            else -> {
                active.repeatMode = Player.REPEAT_MODE_ONE
            }
        }
        refreshNotificationButtons()
    }

    /** Filled in by the floating-lyrics PiP implementation; returns false while unavailable. */
    private fun requestFloatingLyricsPip(): Boolean {
        return com.lladlam.melox.ui.player.MeloXFloatingLyricsPip.request(this)
    }

    /**
     * Handle a favorite custom command dispatched by an external system
     * controller (vivo 原子随身听 etc.). Toggles the favorite state of the
     * currently playing track against the provider that actually owns it.
     *
     * This is intentionally narrow:
     *  - Only tracks that carry a resolvable [PlaybackTrackIdentity] (i.e.
     *    provider-backed MediaItems) participate.
     *  - Only providers that implement [FavoriteCapability] participate.
     *  - NetEase legacy tracks (mediaId = numeric id) are silently ignored;
     *    those tracks don't flow through the provider FavoriteCapability path.
     *  - On failure, the caller gets a SessionResult(RESULT_SUCCESS) anyway
     *    because external controllers generally can't display a rich error,
     *    and we want to avoid a confusing failure toast from system UI.
     */
    /**
     * Applies a favorite-state extra to the exact queue occurrence the
     * toggle started on. Async toggles must never replace whatever track
     * happens to be current when they finish with the stale item.
     */
    private fun applyFavoriteExtra(
        active: ExoPlayer,
        entryId: String,
        mediaId: String,
        favorite: Boolean,
    ): Boolean {
        if (player !== active) return false
        val currentIndex = active.currentMediaItemIndex
        val index = when {
            currentIndex in 0 until active.mediaItemCount &&
                entryIdOf(active.getMediaItemAt(currentIndex), currentIndex) == entryId ->
                currentIndex
            else -> (0 until active.mediaItemCount).firstOrNull { candidate ->
                entryIdOf(active.getMediaItemAt(candidate), candidate) == entryId
            } ?: return false
        }
        val current = active.getMediaItemAt(index)
        if (current.mediaId != mediaId) return false
        val extras = Bundle(current.mediaMetadata.extras).apply {
            putBoolean(PlaybackTrackIdentity.IsFavoriteExtra, favorite)
        }
        return runCatching {
            active.replaceMediaItem(
                index,
                current.buildUpon()
                    .setMediaMetadata(current.mediaMetadata.buildUpon().setExtras(extras).build())
                    .build(),
            )
            publishSystemFavoriteCustomActions()
            true
        }.getOrDefault(false)
    }

    private suspend fun handleSystemFavoriteToggle(outcome: (String) -> Unit = {}) {
        val active = player ?: return outcome("no player")
        val item = active.currentMediaItem ?: return outcome("no current item")
        val toggleEntryId = entryIdOf(item, active.currentMediaItemIndex)
        val toggleMediaId = item.mediaId
        if (MeloXUnifiedFavorites.enabled(this)) {
            val identity = PlaybackTrackIdentity.fromMediaItem(item)
                ?: item.mediaId.toLongOrNull()?.takeIf { it > 0L }
                    ?.let { MusicResourceId(MusicSource.Netease, it.toString()) }
                ?: return outcome("unresolvable identity")
            val track = buildMusicTrackFromMediaItem(item, identity)
            val targetFavorite = MeloXUnifiedFavorites.toggle(this, track)
            applyFavoriteExtra(active, toggleEntryId, toggleMediaId, targetFavorite)
            Log.i(TAG, "System favorite toggled in MeloX favorites -> $targetFavorite")
            outcome("favorited=$targetFavorite")
            return
        }
        val identity = PlaybackTrackIdentity.fromMediaItem(item)
        if (identity == null) {
            // NetEase legacy MediaItems use the numeric song id as mediaId and
            // have no provider identity. They are still the most common case,
            // so the system favorite button must not silently do nothing.
            val songId = item.mediaId.toLongOrNull()?.takeIf { it > 0L }
                ?: return outcome("unresolvable identity")
            val cookie = { NeteaseSessionStore.readCookie(this) }
            val targetFavorite = withContext(Dispatchers.IO) {
                val session = NeteaseSessionStore(this@MeloXPlaybackService)
                if (session.profile == null) session.refreshProfile()
                val userId = session.profile?.userId
                val currentlyFavorite = userId != null && runCatching {
                    NeteaseLibraryClient(cookieProvider = cookie)
                        .likedSongIdsBlocking(userId)
                        .contains(songId)
                }.getOrDefault(false)
                !currentlyFavorite
            }
            runCatching {
                withContext(Dispatchers.IO) {
                    NeteaseMusicOperationsClient(cookieProvider = cookie)
                        .setSongLiked(songId, targetFavorite)
                }
            }.onSuccess {
                applyFavoriteExtra(active, toggleEntryId, toggleMediaId, targetFavorite)
                Log.i(TAG, "System favorite toggled for NetEase song $songId -> $targetFavorite")
                outcome("favorited=$targetFavorite")
            }.onFailure { error ->
                Log.w(TAG, "System favorite toggle failed for NetEase song $songId", error)
                outcome("failed: ${error.message}")
            }
            return
        }
        val registry = ProviderPlaybackRuntime.registryOrNull() ?: return outcome("no provider registry")
        val provider = registry[identity.sourceId]
        if (identity.sourceId.builtIn == null && provider?.supports(com.lladlam.melox.core.music.provider.MusicCapability.Favorites) != true)
            return outcome("provider does not declare Favorites")
        val favoriteCapability = provider as? FavoriteCapability ?: return outcome("provider has no FavoriteCapability: ${identity.sourceId.displayName}")

        val currentExtras = item.mediaMetadata.extras
        val currentlyFavorite = currentExtras?.getBoolean(PlaybackTrackIdentity.IsFavoriteExtra, false) ?: false
        val actionTrack = buildMusicTrackFromMediaItem(item, identity)
        val targetFavorite = runCatching {
            if (favoriteCapability is com.lladlam.melox.core.music.provider.FavoriteStateCapability)
                !favoriteCapability.isFavorite(actionTrack) else !currentlyFavorite
        }.getOrElse { return outcome("favorite status query failed") }

        runCatching {
            favoriteCapability.setFavorite(actionTrack, targetFavorite)
        }.onSuccess {
            applyFavoriteExtra(active, toggleEntryId, toggleMediaId, targetFavorite)
            Log.i(TAG, "System favorite toggled for ${identity.sourceId.displayName}:${identity.value} -> $targetFavorite")
            outcome("favorited=${targetFavorite}")
        }.onFailure { error ->
            Log.w(TAG, "System favorite toggle failed for ${identity.sourceId.displayName}:${identity.value}", error)
            outcome("failed: ${error.message}")
        }
    }

    private fun buildMusicTrackFromMediaItem(item: MediaItem, identity: MusicResourceId): MusicTrack {
        PlaybackTrackIdentity.restoredTrack(item)?.takeIf { it.id == identity }?.let { return it }
        val extras = item.mediaMetadata.extras
        val title = extras?.getString(PlaybackTrackIdentity.TitleExtra)
            ?.takeIf { it.isNotBlank() }
            ?: item.mediaMetadata.title?.toString().orEmpty()
        val artist = extras?.getString(PlaybackTrackIdentity.ArtistExtra)
            ?.takeIf { it.isNotBlank() }
            ?: item.mediaMetadata.artist?.toString().orEmpty()
        val album = extras?.getString(PlaybackTrackIdentity.AlbumExtra)
            ?.takeIf { it.isNotBlank() }
        val artwork = extras?.getString(PlaybackTrackIdentity.ArtworkExtra)
            ?.takeIf { it.isNotBlank() }
        val durationMs = extras?.getLong(PlaybackTrackIdentity.DurationMsExtra, 0L)
            ?.takeIf { it > 0L }
        return MusicTrack(
            id = identity,
            title = title.ifBlank { "未知歌曲" },
            artists = listOf(MusicArtistRef(name = artist.ifBlank { "未知歌手" })),
            artworkUrl = artwork,
            durationMs = durationMs,
            availability = TrackAvailability.Playable,
            providerMetadata = when (identity.sourceId.builtIn) {
                MusicSource.Netease -> ProviderTrackMetadata.Netease(
                    numericId = identity.value.toLongOrNull() ?: 0L,
                )
                MusicSource.QQMusic -> ProviderTrackMetadata.QQMusic(songMid = identity.value)
                MusicSource.Kugou -> ProviderTrackMetadata.Kugou(hash = identity.value)
                MusicSource.Kuwo -> ProviderTrackMetadata.Kuwo(mid = identity.value.toLongOrNull() ?: 0L)
                MusicSource.AppleMusic -> ProviderTrackMetadata.AppleMusic(
                    catalogId = identity.value,
                    storefront = "us",
                )
                MusicSource.Bilibili -> com.lladlam.melox.core.provider.bilibili.BilibiliProvider
                    .parseIdentity(identity.value)
                    ?.let { (bvid, cid) -> ProviderTrackMetadata.Bilibili(bvid, cid) }
                    ?: ProviderTrackMetadata.Empty
                MusicSource.Spotify -> ProviderTrackMetadata.Spotify(trackId = identity.value)
                MusicSource.YouTubeMusic -> ProviderTrackMetadata.YouTube(videoId = identity.value)
                MusicSource.Local -> ProviderTrackMetadata.Local(
                    contentUri = item.localConfiguration?.uri?.getQueryParameter("localContentUri").orEmpty(),
                    fileKey = identity.value,
                )
                MusicSource.Jellyfin -> ProviderTrackMetadata.Empty
                MusicSource.Qishui -> ProviderTrackMetadata.Empty
                MusicSource.KugouLite -> ProviderTrackMetadata.Kugou(hash = identity.value)
                null -> ProviderTrackMetadata.Empty
            },
        )
    }

    companion object {
        const val ACTION_ANALYZE_PLAYLIST = "com.lladlam.melox.action.ANALYZE_PLAYLIST"
        const val ACTION_PREVIOUS = "com.lladlam.melox.action.PREVIOUS"
        const val ACTION_NEXT = "com.lladlam.melox.action.NEXT"
        const val ACTION_TOGGLE_PLAYBACK = "com.lladlam.melox.action.TOGGLE_PLAYBACK"
        const val EXTRA_ANALYSIS_SOURCE = "analysis_source"
        const val EXTRA_ANALYSIS_PLAYLIST_ID = "analysis_playlist_id"
        const val EXTRA_INTERNAL_TOKEN = "melox_internal_token"

        private val InternalActions = setOf(
            ACTION_ANALYZE_PLAYLIST, ACTION_PREVIOUS, ACTION_NEXT, ACTION_TOGGLE_PLAYBACK,
        )

        /**
         * Per-process capability for the custom startService actions above.
         * Generated in-process, never persisted or logged; in-app senders
         * attach it as [EXTRA_INTERNAL_TOKEN]. Other apps cannot read it
         * (PendingIntent extras are not exposed to them) or guess it.
         */
        internal val internalActionToken: String by lazy { java.util.UUID.randomUUID().toString() }

        /**
         * Bumped when a local playQueue takes over the timeline. The
         * service observes it to end together ownership; the together
         * snapshot is invalidated immediately here so a later stopTogether
         * cannot resurrect the pre-together queue over the local one.
         */
        @Volatile
        internal var localTakeoverGeneration: Long = 0L
            private set

        fun onLocalPlayQueue(context: Context) {
            runCatching { MeloXPlaybackQueueStore.clearTogetherSnapshot(context) }
            localTakeoverGeneration++
        }

        /**
         * Logout hook for account code: invalidate cached bytes stored
         * under [accountFingerprint] (the pre-logout value of the stable
         * account identity). The service also detects the change itself
         * at start/maintenance, so this is belt-and-braces for immediate
         * invalidation at logout time.
         */
        fun invalidateCacheForAccount(context: Context, accountFingerprint: String?): Int =
            runCatching {
                MeloXMediaCache.invalidateForAccount(context, accountFingerprint)
            }.getOrDefault(0)
        const val TAG = "MeloXPlayback"
        // Well-known custom action ids used by system music controllers.
        // android.media.action.FAVORITE is the AOSP convention; com.google
        // .android.music.FAVORITE is the legacy Google Play Music convention;
        // the vivo-private one is a defensive fallback because vivo's
        // 原子随身听 spec is not publicly documented.
        const val ACTION_CUSTOM_FAVORITE = "android.media.action.FAVORITE"
        const val ACTION_CUSTOM_LIKE = "android.media.action.LIKE"
        const val ACTION_NOTIFICATION_LEFT = "com.lladlam.melox.action.NOTIFICATION_LEFT"
        const val ACTION_NOTIFICATION_RIGHT = "com.lladlam.melox.action.NOTIFICATION_RIGHT"
        const val ACTION_CUSTOM_GPM_FAVORITE = "com.google.android.music.FAVORITE"
        const val ACTION_CUSTOM_VIVO_FAVORITE = "com.vivo.media.action.FAVORITE"
        const val AUTOPLAY_PRELOAD_MS = 60_000L
        const val AUTOPLAY_RETRY_MS = 15_000L
        const val PREFETCH_TRACK_COUNT = 3
        const val PLAYBACK_MAINTENANCE_INTERVAL_MS = 1_000L
        const val QUEUE_POSITION_PERSIST_INTERVAL_MS = 2_000L
        const val AUTOMIX_ENVELOPE_INTERVAL_MS = 20L
        const val AUTOMIX_STALL_GRACE_MS = 5_000L
        const val AUTOMIX_FAILURE_COOLDOWN_MS = 30_000L
        const val SMART_QUEUE_ANALYSIS_CONCURRENCY = 2

        /** 滚动预分析窗口：只保证播放位置往后这么多首以内的候选有分析结果。 */
        const val SMART_QUEUE_ANALYSIS_WINDOW = 6
        const val ANALYSIS_FALLBACK_GUARD_MS = 1_200L
        const val ANALYSIS_WINDOW_MS = 30_000L
        const val ACTIVE_MONITOR_INTERVAL_MS = 100L
        const val PAUSED_MONITOR_INTERVAL_MS = 500L
        const val IDLE_MONITOR_INTERVAL_MS = 2_000L
        const val SETTINGS_SNAPSHOT_INTERVAL_MS = 1_000L
        const val SLEEP_TIMER_END_KEY = "playback_sleep_timer_end_epoch_ms"
        const val SYSTEM_ORIGINAL_TITLE_KEY = "melox.system.original_title"
        const val SYSTEM_ORIGINAL_ARTIST_KEY = "melox.system.original_artist"
        const val LYRICS_NOTIFICATION_CHANNEL = "melox_lyrics"
        const val LYRICS_NOTIFICATION_ID = 1702
        const val ANALYSIS_NOTIFICATION_CHANNEL = "melox_analysis"
        const val ANALYSIS_NOTIFICATION_ID = 1004
        const val PREFETCH_MIN_BUFFERED_AHEAD_MS = 15_000L
        const val WATCHDOG_RESOLVING_BUDGET_MS = 45_000L
        const val WATCHDOG_STUCK_BUDGET_MS = 15_000L
        const val WATCHDOG_MAX_ATTEMPTS = 2
        const val CACHE_ACCOUNT_PREFS = "melox_cache_account"
        const val CACHE_ACCOUNT_FP_KEY = "account_fingerprint"
    }
}

internal fun shouldClearLegacySystemLyrics(mediaId: String?): Boolean =
    mediaId.isNullOrBlank() || PlaybackTrackIdentity.decode(mediaId) == null

internal fun shouldResumeEndedAutoplay(playbackState: Int, hasNextMediaItem: Boolean): Boolean =
    playbackState == Player.STATE_ENDED && hasNextMediaItem

internal fun selectNeteaseAutoplaySeed(
    title: String,
    artist: String,
    durationMs: Long,
    candidates: List<SearchSong>,
): Long? {
    val titleKey = normalizeAutoplayMetadata(title)
    val artistKeys = autoplayArtistKeys(artist)
    return candidates.asSequence()
        .filter { normalizeAutoplayMetadata(it.name) == titleKey }
        .filter { candidate ->
            val candidateArtists = autoplayArtistKeys(candidate.artists)
            artistKeys.isEmpty() || candidateArtists.any(artistKeys::contains)
        }
        .filter { candidate ->
            durationMs <= 0L || candidate.durationMs > 0L &&
                kotlin.math.abs(durationMs - candidate.durationMs) <= 3_000L
        }
        .maxByOrNull { candidate ->
            val candidateArtists = autoplayArtistKeys(candidate.artists)
            (if (candidateArtists == artistKeys) 100 else 50) -
                (if (durationMs > 0L) kotlin.math.abs(durationMs - candidate.durationMs) / 1_000L else 0L).toInt()
        }
        ?.id
}

private fun normalizeAutoplayMetadata(value: String): String = value.lowercase()
    .replace(Regex("[^\\p{L}\\p{N}]"), "")

private fun autoplayArtistKeys(value: String): Set<String> = value
    .split(Regex("\\s*(?:/|、|,|，|&|;|；)\\s*"))
    .map(::normalizeAutoplayMetadata)
    .filter(String::isNotBlank)
    .toSet()
