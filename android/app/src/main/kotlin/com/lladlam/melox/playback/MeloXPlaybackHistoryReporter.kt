package com.lladlam.melox.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import androidx.media3.common.MediaItem
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.account.SecureSessionPreferences
import com.lladlam.melox.core.download.OfflinePlayback
import com.lladlam.melox.core.network.NeteaseAuthenticatedEapi
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * User switch for NetEase play reporting (weblog startplay/play).
 * Stored in the shared `melox_app_settings` preferences so a settings
 * toggle only has to write [KEY_ENABLED] (or call [setEnabled]).
 * Default on, matching previous behaviour; when off, nothing is queued
 * or sent and any pending queue is dropped on the next flush attempt.
 * Local play statistics are unaffected.
 */
object PlaybackReportingPreferences {
    const val KEY_ENABLED = "playback_reporting_enabled"
    private const val PREFERENCES_NAME = "melox_app_settings"

    fun isEnabled(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
    }
}

/** Pure reporting policy, kept Android-free for unit tests. */
internal object PlaybackReportPolicy {
    const val THRESHOLD_MS = 30_000L
    const val MAX_PENDING = 200
    const val MAX_ATTEMPTS = 8
    const val MAX_PENDING_AGE_MS = 7L * 24L * 60L * 60L * 1_000L

    /**
     * A play counts after ≥30s played or ≥50% of the track, whichever
     * comes first (so a 40s track counts at 20s, a 10min track at 30s).
     * Unknown duration falls back to the flat 30s.
     */
    fun thresholdMs(durationMs: Long?): Long =
        durationMs?.takeIf { it > 0L }?.let { minOf(THRESHOLD_MS, it / 2L) } ?: THRESHOLD_MS

    fun reachedThreshold(accumulatedMs: Long, durationMs: Long?): Boolean =
        accumulatedMs > 0L && accumulatedMs >= thresholdMs(durationMs)

    /** Reported seconds: accumulated played progress, capped at track length. */
    fun reportedSeconds(accumulatedMs: Long, durationMs: Long?): Int {
        val capped = durationMs?.takeIf { it > 0L }
            ?.let { accumulatedMs.coerceAtMost(it) } ?: accumulatedMs
        return (capped.coerceAtLeast(0L) / 1_000L).toInt()
    }

    /** 30s, 1m, 2m, … capped at 15m. [attempt] is the failure count so far. */
    fun backoffMs(attempt: Int): Long =
        (30_000L shl attempt.coerceIn(0, 5)).coerceAtMost(15L * 60L * 1_000L)
}

/**
 * Accumulates *played progress* from position samples instead of wall
 * clock: pause contributes nothing (samples only advance while playing),
 * speed is inherently accounted (position moves faster), seeks contribute
 * nothing (implausible deltas are dropped, not credited), and AutoMix
 * overlap simply feeds both decks' accumulators. A jump back to ~0 after
 * substantial progress is a replay/repeat loop, reported via [Event].
 */
internal class PlayProgressAccumulator {
    enum class Event { None, Replay }

    var accumulatedMs: Long = 0L
        private set
    var progressFed: Boolean = false
        private set
    private var lastPositionMs: Long? = null

    fun reset() {
        accumulatedMs = 0L
        progressFed = false
        lastPositionMs = null
    }

    fun onProgress(positionMs: Long, isPlaying: Boolean, speed: Float = 1f): Event {
        progressFed = true
        val last = lastPositionMs
        lastPositionMs = positionMs
        if (last == null || !isPlaying) return Event.None
        val delta = positionMs - last
        // Repeat-one / seek-to-start replay: position wrapped to the head
        // after we had genuinely played into the track.
        if (positionMs <= REPLAY_HEAD_MS && last > REPLAY_MIN_LAST_MS && delta < 0L) {
            return Event.Replay
        }
        // Credit only plausible forward motion between samples. Anything
        // larger is a seek (or a stale sample), not listening time.
        val maxPlausible = (MAX_SAMPLE_GAP_MS * speed.coerceIn(0.25f, 4f)).toLong() + 2_000L
        if (delta in 1..maxPlausible) accumulatedMs += delta
        return Event.None
    }

    private companion object {
        const val REPLAY_HEAD_MS = 2_000L
        const val REPLAY_MIN_LAST_MS = 10_000L
        const val MAX_SAMPLE_GAP_MS = 10_000L
    }
}

/**
 * NetEase play reporting (weblog `startplay` + `play`) with a real
 * session lifecycle:
 *
 * - Nothing is reported until the play reaches the threshold
 *   ([PlaybackReportPolicy]: ≥30s or ≥50%); skips before that report
 *   nothing. Feed [onProgress] for timely `startplay`; without progress
 *   samples the threshold is judged at [recordDuration] and both events
 *   are queued then, in order.
 * - `sourceId` (queue playlist), `wifi` (unmetered Wi-Fi) and `download`
 *   (actually downloaded/local playback) are captured for real at play
 *   start — no hardcoded fakes.
 * - The account cookie is captured at play start. Pending reports are
 *   persisted (encrypted prefs, capped, deduped) and retried with
 *   backoff on connectivity regain / next launch, always under the
 *   captured account, so switching accounts never cross-reports.
 * - Repeat-one loops and seek-to-start replays finalize the previous
 *   loop and open a new session ([onRepeat], or auto-detected in
 *   [onProgress]), so every loop is its own play.
 * - DLNA playback reports and counts through [recordDlnaStart] /
 *   [onDlnaProgress] / [recordDlnaEnd]; while a DLNA session is active
 *   for a song, local reporting for the same song is suppressed so a
 *   cast is never double-counted.
 * - [PlaybackReportingPreferences] disables reporting entirely.
 *
 * Local statistics: pass `onThresholdReached` to [recordStart] and do
 * the stats write there, so local counts obey the same threshold as
 * reporting. (DLNA sessions count stats internally, since the local
 * player never "actually plays" a cast track.)
 *
 * Recent-play is NOT threshold-gated: it is written at session start
 * (local and DLNA) and its resume position is kept current from
 * progress samples, so a 25s listen still appears in 最近播放 and
 * resume never lags the threshold behind the real position.
 */
internal class MeloXPlaybackHistoryReporter(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val flushMutex = Mutex()
    private val sessionsLock = Any()
    private val sessions = LinkedHashMap<String, Session>()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var retryJob: Job? = null

    private class Session(
        val mediaKey: String,
        val songId: Long?,
        var sourceId: Long,
        val cookie: String,
        val wifi: Boolean,
        val downloaded: Boolean,
        var durationMs: Long?,
        val startedAtMs: Long,
        val origin: Origin,
        val reportable: Boolean,
        var countLocalStat: Boolean,
        val statsChannel: String,
        val statsAudioId: String,
        val title: String,
        val artist: String,
        val album: String,
        val artworkUrl: String,
        var onThresholdReached: (() -> Unit)?,
    ) {
        val accumulator = PlayProgressAccumulator()
        var startReported = false
        var thresholdNotified = false
        var recentItem: MediaItem? = null
        var recentMediaId: String = mediaKey
        var recentSourceValue: String? = null
        var recentResourceId: String? = null
        var lastPositionMs: Long? = null
        var lastResumeWriteAtMs: Long = 0L
        /** Local+DLNA same song: only one side counts stats / reports. */
        var suppressThresholdCallback = false
        var reportSuppressed = false
    }

    private enum class Origin { Local, Dlna }

    init {
        // Retry anything persisted by a previous process (flush schedules
        // a timer when the head is still backing off), and again whenever
        // connectivity returns.
        flushPending()
        val manager = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (manager != null) {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = flushPending()
            }
            networkCallback = callback
            runCatching { manager.registerDefaultNetworkCallback(callback) }
                .onFailure { networkCallback = null }
        }
    }

    // -- session start ----------------------------------------------------

    /**
     * Begin a play session for a NetEase song. Does not report yet:
     * `startplay` is queued only once the threshold is reached.
     * [sourceId] is the queue's playlist id (0 = unknown/none).
     */
    fun recordStart(
        songId: Long,
        sourceId: Long = 0L,
        durationMs: Long? = null,
        downloaded: Boolean? = null,
        onThresholdReached: (() -> Unit)? = null,
        startPositionMs: Long? = null,
    ) {
        if (songId <= 0L) return
        begin(
            mediaKey = songId.toString(),
            songId = songId,
            sourceId = sourceId,
            durationMs = durationMs,
            downloaded = downloaded
                ?: OfflinePlayback.isDownloaded(app, neteaseId(songId)),
            origin = Origin.Local,
            countLocalStat = false,
            statsChannel = "netease",
            statsAudioId = songId.toString(),
            title = "", artist = "", album = "", artworkUrl = "",
            onThresholdReached = onThresholdReached,
            startPositionMs = startPositionMs,
        )
    }

    /**
     * Begin a session from the playing item: playlist source, duration
     * and download state are read from the item/queue extras. Non-NetEase
     * tracks still get a session so [onThresholdReached] can gate local
     * statistics; they simply never produce a weblog report.
     */
    fun recordStart(
        item: MediaItem,
        downloaded: Boolean? = null,
        onThresholdReached: (() -> Unit)? = null,
        startPositionMs: Long? = null,
    ) {
        val extras = item.mediaMetadata.extras
        val identity = PlaybackTrackIdentity.fromMediaItem(item)
        begin(
            mediaKey = item.mediaId,
            songId = PlaybackTrackIdentity.neteaseNumericId(item),
            sourceId = extras?.getLong(PlaybackCommands.PLAYLIST_ID_KEY, 0L)
                ?.takeIf { it > 0L } ?: 0L,
            durationMs = extras?.getLong(PlaybackTrackIdentity.DurationMsExtra, 0L)
                ?.takeIf { it > 0L },
            downloaded = downloaded ?: OfflinePlayback.isDownloaded(app, item),
            origin = Origin.Local,
            countLocalStat = false,
            statsChannel = identity?.sourceId?.value?.lowercase() ?: "local",
            statsAudioId = identity?.value?.takeIf(String::isNotBlank) ?: item.mediaId,
            title = extras?.getString(PlaybackTrackIdentity.TitleExtra)
                ?: item.mediaMetadata.title?.toString().orEmpty(),
            artist = extras?.getString(PlaybackTrackIdentity.ArtistExtra)
                ?: item.mediaMetadata.artist?.toString().orEmpty(),
            album = extras?.getString(PlaybackTrackIdentity.AlbumExtra)
                ?: item.mediaMetadata.albumTitle?.toString().orEmpty(),
            artworkUrl = extras?.getString(PlaybackTrackIdentity.ArtworkExtra)
                ?: item.mediaMetadata.artworkUri?.toString().orEmpty(),
            onThresholdReached = onThresholdReached,
            recentItem = item,
            recentMediaId = item.mediaId,
            recentSourceValue = identity?.sourceId?.value,
            recentResourceId = identity?.value,
            startPositionMs = startPositionMs,
        )
    }

    /**
     * DLNA cast started (renderer confirmed playing). Call from
     * DlnaSession when transport state first reports PLAYING for a track;
     * feed renderer position via [onDlnaProgress] and finish with
     * [recordDlnaEnd] on track change / disconnect / stop.
     */
    fun recordDlnaStart(
        mediaId: String,
        title: String = "",
        artist: String = "",
        album: String = "",
        artworkUrl: String = "",
        durationMs: Long? = null,
        sourceId: Long = 0L,
        startPositionMs: Long? = null,
    ) {
        // DlnaSession passes the LAN trackId form `source:value`
        // (e.g. `netease:123`), which PlaybackTrackIdentity.decode does
        // not recognise (it wants `melox:source:value` or a bare numeric
        // id); parse that form too or DLNA NetEase plays never report.
        val identity = PlaybackTrackIdentity.decode(mediaId)
            ?: mediaId.substringBefore(':', "").takeIf { it.isNotEmpty() }?.let { source ->
                com.lladlam.melox.core.music.model.MusicSource.entries
                    .firstOrNull { it.storageValue == source }
                    ?.let { builtIn ->
                        mediaId.substringAfter(':', "").takeIf { it.isNotBlank() }
                            ?.let { value ->
                                com.lladlam.melox.core.music.model.MusicResourceId(builtIn, value)
                            }
                    }
            }
        val songId = identity
            ?.takeIf { it.sourceId.builtIn == com.lladlam.melox.core.music.model.MusicSource.Netease }
            ?.value?.toLongOrNull()?.takeIf { it > 0L }
            ?: mediaId.toLongOrNull()?.takeIf { it > 0L }
        // Real sourceId: the cast usually starts from the local queue, whose
        // session already captured the playlist id. Inherit it instead of
        // reporting sourceId=0 for every DLNA play.
        val inheritedSourceId = sourceId.takeIf { it > 0L } ?: synchronized(sessionsLock) {
            sessions.values.firstOrNull {
                it.origin == Origin.Local && it.songId != null && it.songId == songId
            }?.sourceId
        } ?: 0L
        begin(
            mediaKey = dlnaKey(mediaId),
            songId = songId,
            sourceId = inheritedSourceId,
            durationMs = durationMs?.takeIf { it > 0L },
            downloaded = identity?.let { OfflinePlayback.isDownloaded(app, it) }
                ?: songId?.let { OfflinePlayback.isDownloaded(app, neteaseId(it)) }
                ?: false,
            origin = Origin.Dlna,
            // The local player is paused/silent while casting, so the
            // service's own stats write never fires for a cast: count here.
            countLocalStat = true,
            statsChannel = identity?.sourceId?.value?.lowercase()
                ?: if (songId != null) "netease" else "local",
            statsAudioId = identity?.value?.takeIf(String::isNotBlank) ?: mediaId,
            title = title, artist = artist, album = album, artworkUrl = artworkUrl,
            onThresholdReached = null,
            recentMediaId = identity?.let { PlaybackTrackIdentity.encode(it) } ?: mediaId,
            recentSourceValue = identity?.sourceId?.value
                ?: if (songId != null) "netease" else null,
            recentResourceId = identity?.value ?: songId?.toString(),
            startPositionMs = startPositionMs,
        )
    }

    private fun begin(
        mediaKey: String,
        songId: Long?,
        sourceId: Long,
        durationMs: Long?,
        downloaded: Boolean,
        origin: Origin,
        countLocalStat: Boolean,
        statsChannel: String,
        statsAudioId: String,
        title: String,
        artist: String,
        album: String,
        artworkUrl: String,
        onThresholdReached: (() -> Unit)?,
        recentItem: MediaItem? = null,
        recentMediaId: String = mediaKey,
        recentSourceValue: String? = null,
        recentResourceId: String? = null,
        startPositionMs: Long? = null,
    ) {
        val cookie = NeteaseSessionStore.readCookie(app)
        val session = Session(
            mediaKey = mediaKey,
            songId = songId,
            sourceId = sourceId,
            // Account captured NOW, at play start. Pending reports keep
            // this cookie (encrypted at rest) and are never re-attributed
            // to whatever account is signed in when they finally send.
            cookie = cookie,
            wifi = OfflinePlayback.isOnUnmeteredWifi(app),
            downloaded = downloaded,
            durationMs = durationMs,
            startedAtMs = System.currentTimeMillis(),
            origin = origin,
            reportable = songId != null && songId > 0L &&
                PlaybackReportingPreferences.isEnabled(app) &&
                NeteaseSessionStore.containsMusicU(cookie),
            countLocalStat = countLocalStat,
            statsChannel = statsChannel,
            statsAudioId = statsAudioId,
            title = title, artist = artist, album = album, artworkUrl = artworkUrl,
            onThresholdReached = onThresholdReached,
        )
        session.recentItem = recentItem
        session.recentMediaId = recentMediaId
        session.recentSourceValue = recentSourceValue
        session.recentResourceId = recentResourceId
        session.lastPositionMs = startPositionMs
        val previous = synchronized(sessionsLock) { sessions.put(mediaKey, session) }
        // A restart at the head after real progress is a replay, not a
        // duplicate start signal: it must count as its own play.
        val isReplayStart = startPositionMs != null && startPositionMs <= 2_000L &&
            previous != null &&
            (previous.accumulator.accumulatedMs > 10_000L ||
                (previous.lastPositionMs ?: 0L) > 10_000L)
        if (previous != null && previous.origin == origin && !previous.thresholdNotified &&
            !isReplayStart &&
            // Never merge across accounts: the merged session would keep
            // reporting under the previous account's captured cookie.
            accountFingerprint(previous.cookie) == accountFingerprint(cookie) &&
            session.startedAtMs - previous.startedAtMs < MERGE_WINDOW_MS
        ) {
            // Duplicate start signal for the same ongoing play (pause/resume
            // re-marking): keep accumulating in the original session instead
            // of resetting progress toward the threshold.
            if (sourceId > 0L) previous.sourceId = sourceId
            if (durationMs != null && durationMs > 0L) previous.durationMs = durationMs
            if (onThresholdReached != null) previous.onThresholdReached = onThresholdReached
            synchronized(sessionsLock) {
                if (sessions[mediaKey] === session) sessions[mediaKey] = previous
            }
            if (startPositionMs != null) updateResume(previous, startPositionMs, force = true)
            return
        }
        // Local + DLNA playing the same song is one audible play: whichever
        // side reaches the threshold first counts/reports; the other side
        // is suppressed so stats and weblog never double-count a cast.
        if (songId != null) {
            synchronized(sessionsLock) {
                val other = sessions.values.firstOrNull {
                    it !== session && it.songId == songId && it.origin != origin
                }
                if (other != null) {
                    if (other.thresholdNotified || other.startReported) {
                        session.suppressThresholdCallback = true
                        session.countLocalStat = false
                        session.reportSuppressed = true
                    } else if (origin == Origin.Dlna) {
                        other.suppressThresholdCallback = true
                        other.reportSuppressed = true
                    } else {
                        session.suppressThresholdCallback = true
                        session.reportSuppressed = true
                    }
                }
            }
        }
        // A fresh start after a counted play is a replay: finalize the
        // previous loop on its own merits.
        if (previous != null) finalize(previous, elapsedMs = null)
        // Local start learning the real playlist id also completes an
        // already-running DLNA session for the same song.
        if (origin == Origin.Local && sourceId > 0L && songId != null) {
            synchronized(sessionsLock) {
                sessions.values.firstOrNull {
                    it.origin == Origin.Dlna && it.songId == songId && it.sourceId == 0L
                }?.sourceId = sourceId
            }
        }
        writeRecentAtStart(session, startPositionMs ?: 0L)
    }

    /** Recent-play write at playback start; stats/reporting stay gated. */
    private fun writeRecentAtStart(session: Session, resumePositionMs: Long) {
        // Together guard: peer-driven queue/position must not land in the
        // local recent-play history or resume store (DLNA is mutually
        // exclusive with Together and keeps reporting).
        if (session.origin == Origin.Local &&
            com.lladlam.melox.lan.MeloXLanRuntime.togetherPositionGuardActive
        ) return
        runCatching {
            val item = session.recentItem
            if (item != null) {
                MeloXRecentPlayStore.record(app, item, resumePositionMs = resumePositionMs)
            } else if (session.title.isNotBlank()) {
                MeloXRecentPlayStore.recordEntry(
                    app,
                    mediaId = session.recentMediaId,
                    sourceValue = session.recentSourceValue,
                    resourceId = session.recentResourceId,
                    title = session.title,
                    artist = session.artist,
                    album = session.album,
                    artworkUrl = session.artworkUrl.takeIf(String::isNotBlank),
                    durationMs = session.durationMs ?: 0L,
                    resumePositionMs = resumePositionMs,
                    playedAtMs = session.startedAtMs,
                )
            }
            session.lastResumeWriteAtMs = System.currentTimeMillis()
        }.onFailure { Log.w(TAG, "Recent-play start write failed", it) }
    }

    private fun updateResume(session: Session, positionMs: Long, force: Boolean = false) {
        // Together guard: never persist a peer-driven position as the
        // local resume point (progress, threshold and finalize all funnel
        // through here). DLNA sessions are unaffected.
        if (session.origin == Origin.Local &&
            com.lladlam.melox.lan.MeloXLanRuntime.togetherPositionGuardActive
        ) return
        val now = System.currentTimeMillis()
        if (!force && now - session.lastResumeWriteAtMs < RESUME_WRITE_THROTTLE_MS) return
        session.lastResumeWriteAtMs = now
        runCatching {
            MeloXRecentPlayStore.updateResumePosition(app, session.recentMediaId, positionMs)
        }.onFailure { Log.w(TAG, "Resume position write failed", it) }
    }

    // -- progress / repeat --------------------------------------------------

    /**
     * Position sample for the active local session. Call ~1/s while
     * playing (and on pause/seek) from the service's progress loop;
     * [mediaKey] is the MediaItem mediaId (or numeric song id string).
     */
    fun onProgress(
        mediaKey: String,
        positionMs: Long,
        durationMs: Long? = null,
        isPlaying: Boolean,
        speed: Float = 1f,
    ) {
        val session = synchronized(sessionsLock) {
            sessions[mediaKey] ?: sessions.values.firstOrNull {
                it.origin == Origin.Local && it.songId?.toString() == mediaKey
            }
        } ?: return
        if (session.origin == Origin.Local && dlnaActiveFor(session.songId)) return
        feed(session, positionMs, durationMs, isPlaying, speed)
    }

    fun onDlnaProgress(mediaId: String, positionMs: Long, durationMs: Long? = null, isPlaying: Boolean) {
        val session = synchronized(sessionsLock) { sessions[dlnaKey(mediaId)] } ?: return
        feed(session, positionMs, durationMs, isPlaying, speed = 1f)
    }

    private fun feed(session: Session, positionMs: Long, durationMs: Long?, isPlaying: Boolean, speed: Float) {
        if (durationMs != null && durationMs > 0L) session.durationMs = durationMs
        val previousPosition = session.lastPositionMs
        session.lastPositionMs = positionMs
        // Repeat wrap whose head sample was missed (renderer polling /
        // 1s samples landing past the 2s head window): near the end, then
        // back near the start, is a new loop even if no sample saw ~0.
        val total = session.durationMs
        val wrappedReplay = isPlaying && total != null && total > 30_000L &&
            previousPosition != null &&
            previousPosition > total - 15_000L &&
            positionMs < 15_000L &&
            positionMs < previousPosition - 30_000L
        val event = if (wrappedReplay) {
            PlayProgressAccumulator.Event.Replay
        } else {
            session.accumulator.onProgress(positionMs, isPlaying, speed)
        }
        when (event) {
            PlayProgressAccumulator.Event.Replay -> {
                // Seek-to-start replay / repeat loop detected from samples:
                // close the old loop, open a fresh session for the new one.
                synchronized(sessionsLock) {
                    if (sessions[session.mediaKey] === session) sessions.remove(session.mediaKey)
                }
                finalize(session, elapsedMs = null)
                begin(
                    mediaKey = session.mediaKey,
                    songId = session.songId,
                    sourceId = session.sourceId,
                    durationMs = session.durationMs,
                    downloaded = session.downloaded,
                    origin = session.origin,
                    countLocalStat = session.countLocalStat,
                    statsChannel = session.statsChannel,
                    statsAudioId = session.statsAudioId,
                    title = session.title, artist = session.artist,
                    album = session.album, artworkUrl = session.artworkUrl,
                    onThresholdReached = session.onThresholdReached,
                    recentItem = session.recentItem,
                    recentMediaId = session.recentMediaId,
                    recentSourceValue = session.recentSourceValue,
                    recentResourceId = session.recentResourceId,
                    startPositionMs = positionMs,
                )
                synchronized(sessionsLock) { sessions[session.mediaKey] }
                    ?.accumulator?.onProgress(positionMs, isPlaying, speed)
            }
            PlayProgressAccumulator.Event.None -> {
                // Resume stays current (throttled; forced on pause) instead
                // of being written once at the threshold with the start pos.
                updateResume(session, positionMs, force = !isPlaying)
                maybeReachThreshold(session)
            }
        }
    }

    /**
     * Explicit repeat-one loop / replay signal (e.g. MEDIA_ITEM_TRANSITION
     * with REASON_REPEAT, or same-item restart): finalize the finished
     * loop and start counting a new play.
     */
    fun onRepeat(mediaKey: String) {
        val session = synchronized(sessionsLock) { sessions.remove(mediaKey) } ?: return
        finalize(session, elapsedMs = null)
        begin(
            mediaKey = session.mediaKey,
            songId = session.songId,
            sourceId = session.sourceId,
            durationMs = session.durationMs,
            downloaded = session.downloaded,
            origin = session.origin,
            countLocalStat = session.countLocalStat,
            statsChannel = session.statsChannel,
            statsAudioId = session.statsAudioId,
            title = session.title, artist = session.artist,
            album = session.album, artworkUrl = session.artworkUrl,
            onThresholdReached = session.onThresholdReached,
            recentItem = session.recentItem,
            recentMediaId = session.recentMediaId,
            recentSourceValue = session.recentSourceValue,
            recentResourceId = session.recentResourceId,
            startPositionMs = 0L,
        )
    }

    // -- session end --------------------------------------------------------

    /**
     * Play ended / skipped / service stopping. [elapsedMs] is the
     * caller's listened-time estimate, used only when no progress
     * samples were fed; with samples, accumulated played progress wins
     * (pause/seek/speed aware). Below threshold: nothing is reported.
     */
    fun recordDuration(
        songId: Long,
        sourceId: Long = 0L,
        elapsedMs: Long,
        durationMs: Long? = null,
    ) {
        if (songId <= 0L) return
        if (dlnaActiveFor(songId)) {
            // Cast owns this song's reporting; drop the silent local session
            // so it cannot finalize later as a second play.
            synchronized(sessionsLock) {
                sessions.values.removeAll { it.origin == Origin.Local && it.songId == songId }
            }
            return
        }
        // Session may be keyed by mediaId (recordStart(item)) rather than the
        // numeric id, so look up by song id, not only by key.
        val session = synchronized(sessionsLock) {
            val found = sessions.values.firstOrNull {
                it.origin == Origin.Local && it.songId == songId
            }
            if (found != null) sessions.remove(found.mediaKey)
            found
        }
        if (session != null) {
            if (sourceId > 0L) session.sourceId = sourceId
            if (durationMs != null && durationMs > 0L) session.durationMs = durationMs
            finalize(session, elapsedMs)
            return
        }
        // No session (reporter recreated mid-play, or start was missed):
        // judge the threshold from the caller's elapsed time and capture
        // account/wifi/download now — the best attribution still possible.
        begin(
            mediaKey = songId.toString(),
            songId = songId,
            sourceId = sourceId,
            durationMs = durationMs,
            downloaded = OfflinePlayback.isDownloaded(app, neteaseId(songId)),
            origin = Origin.Local,
            countLocalStat = false,
            statsChannel = "netease",
            statsAudioId = songId.toString(),
            title = "", artist = "", album = "", artworkUrl = "",
            onThresholdReached = null,
        )
        synchronized(sessionsLock) { sessions.remove(songId.toString()) }
            ?.let { finalize(it, elapsedMs) }
    }

    /** End a session by media key (non-NetEase / provider items). */
    fun recordEnd(mediaKey: String, elapsedMs: Long? = null, durationMs: Long? = null) {
        val session = synchronized(sessionsLock) { sessions.remove(mediaKey) } ?: return
        if (durationMs != null && durationMs > 0L) session.durationMs = durationMs
        finalize(session, elapsedMs)
    }

    /** Repeat-one loop on the renderer: finalize loop, count a new play. */
    fun onDlnaRepeat(mediaId: String) = onRepeat(dlnaKey(mediaId))

    fun recordDlnaEnd(mediaId: String, elapsedMs: Long? = null, durationMs: Long? = null) {
        val session = synchronized(sessionsLock) { sessions.remove(dlnaKey(mediaId)) } ?: return
        if (durationMs != null && durationMs > 0L) session.durationMs = durationMs
        finalize(session, elapsedMs)
    }

    private fun maybeReachThreshold(session: Session) {
        if (!PlaybackReportPolicy.reachedThreshold(
                session.accumulator.accumulatedMs, session.durationMs,
            )
        ) return
        notifyThreshold(session)
        if (session.reportable && !session.reportSuppressed && !session.startReported) {
            session.startReported = true
            enqueue(session, action = "startplay", fields = startFields(session))
        }
    }

    private fun notifyThreshold(session: Session) {
        if (session.thresholdNotified) return
        session.thresholdNotified = true
        if (session.countLocalStat) {
            runCatching {
                MeloXPlaybackStatsStore.record(
                    app,
                    MeloXPlaybackStatsStore.statsKeyOf(session.statsChannel, session.statsAudioId),
                    playedAt = session.startedAtMs,
                    name = session.title,
                    artist = session.artist,
                    album = session.album,
                    coverUrl = session.artworkUrl,
                    durationMs = session.durationMs ?: 0L,
                )
            }.onFailure { Log.w(TAG, "DLNA play stat failed", it) }
        }
        if (!session.suppressThresholdCallback) {
            runCatching { session.onThresholdReached?.invoke() }
                .onFailure { Log.w(TAG, "Threshold callback failed", it) }
        }
        session.lastPositionMs?.let { updateResume(session, it, force = true) }
    }

    private fun finalize(session: Session, elapsedMs: Long?) {
        // Final resume position lands even for a below-threshold listen:
        // recent-play was written at start and must point where it stopped.
        session.lastPositionMs?.let { updateResume(session, it, force = true) }
        val accumulated = if (session.accumulator.progressFed) {
            session.accumulator.accumulatedMs
        } else {
            elapsedMs?.coerceAtLeast(0L) ?: 0L
        }
        if (!PlaybackReportPolicy.reachedThreshold(accumulated, session.durationMs)) {
            // Skipped before the threshold: no startplay, no play, no stat.
            return
        }
        notifyThreshold(session)
        if (!session.reportable || session.reportSuppressed) return
        if (!session.startReported) {
            session.startReported = true
            enqueue(session, action = "startplay", fields = startFields(session))
        }
        val seconds = PlaybackReportPolicy.reportedSeconds(accumulated, session.durationMs)
        if (seconds <= 0) return
        enqueue(
            session,
            action = "play",
            fields = JSONObject()
                .put("download", if (session.downloaded) 1 else 0)
                .put("end", "playend")
                .put("id", session.songId.toString())
                .put("sourceId", session.sourceId.toString())
                .put("time", seconds.toString())
                .put("type", "song")
                .put("wifi", if (session.wifi) 1 else 0)
                .put("source", "list")
                .put("mainsite", "1")
                .put("mainsiteWeb", "1")
                .put("content", "id=${session.sourceId}"),
        )
    }

    private fun startFields(session: Session): JSONObject = JSONObject()
        .put("id", session.songId.toString())
        .put("type", "song")
        .put("mainsite", "1")
        .put("mainsiteWeb", "1")
        .put("content", "id=${session.sourceId}")

    private fun dlnaActiveFor(songId: Long?): Boolean {
        if (songId == null) return false
        return synchronized(sessionsLock) {
            sessions.values.any { it.origin == Origin.Dlna && it.songId == songId }
        }
    }

    private fun dlnaKey(mediaId: String): String = "dlna:$mediaId"

    private fun neteaseId(songId: Long) = com.lladlam.melox.core.music.model.MusicResourceId(
        com.lladlam.melox.core.music.model.MusicSource.Netease, songId.toString(),
    )

    // -- persisted pending queue ---------------------------------------------

    private data class PendingReport(
        val dedupeKey: String,
        val action: String,
        val fieldsJson: String,
        val cookie: String,
        val createdAtMs: Long,
        var attempts: Int,
        var nextAttemptAtMs: Long,
    )

    private fun enqueue(session: Session, action: String, fields: JSONObject) {
        val report = PendingReport(
            // One startplay + one play per session loop; replays get a new
            // startedAtMs and therefore a new key.
            dedupeKey = "${accountFingerprint(session.cookie)}|$action|" +
                "${session.songId}|${session.startedAtMs}",
            action = action,
            fieldsJson = fields.toString(),
            cookie = session.cookie,
            createdAtMs = System.currentTimeMillis(),
            attempts = 0,
            nextAttemptAtMs = 0L,
        )
        synchronized(queueLock) {
            val queue = readQueue(app)
            if (queue.none { it.dedupeKey == report.dedupeKey }) {
                queue += report
                // Cap: drop oldest first; recent plays matter most.
                while (queue.size > PlaybackReportPolicy.MAX_PENDING) queue.removeAt(0)
                writeQueue(app, queue)
            }
        }
        flushPending()
    }

    /** Attempt to send due pending reports now (also runs on init/connectivity). */
    fun flushPending() {
        scope.launch {
            flushMutex.withLock {
                if (!PlaybackReportingPreferences.isEnabled(app)) {
                    synchronized(queueLock) { writeQueue(app, mutableListOf()) }
                    return@withLock
                }
                // Signed out entirely: hold (do not send under a captured
                // cookie after an explicit logout). Entries expire by age.
                if (!NeteaseSessionStore.containsMusicU(NeteaseSessionStore.readCookie(app))) {
                    pruneExpired()
                    return@withLock
                }
                while (true) {
                    val now = System.currentTimeMillis()
                    // Strict FIFO: only the head may send. Picking the first
                    // *due* entry let a later `play` overtake a backing-off
                    // `startplay` (and reordered plays across accounts).
                    val next = synchronized(queueLock) {
                        val queue = readQueue(app)
                        queue.removeAll { now - it.createdAtMs > PlaybackReportPolicy.MAX_PENDING_AGE_MS }
                        writeQueue(app, queue)
                        queue.firstOrNull()
                    } ?: break
                    if (next.nextAttemptAtMs > now) {
                        scheduleRetry(next.nextAttemptAtMs - now)
                        break
                    }
                    val sent = runCatching {
                        val logs = JSONArray().put(
                            JSONObject().put("action", next.action)
                                .put("json", JSONObject(next.fieldsJson)),
                        )
                        // Captured-at-play-start cookie, never the current one.
                        NeteaseAuthenticatedEapi(cookieProvider = { next.cookie }).post(
                            "/api/feedback/weblog",
                            JSONObject().put("logs", logs.toString()),
                            domain = "https://clientlog.music.163.com",
                            cookieOs = "osx",
                        )
                    }.onFailure {
                        Log.w(TAG, "NetEase playback history upload failed; will retry", it)
                    }.isSuccess
                    synchronized(queueLock) {
                        val queue = readQueue(app)
                        val entry = queue.firstOrNull { it.dedupeKey == next.dedupeKey }
                        if (entry != null) {
                            if (sent) {
                                queue.remove(entry)
                            } else {
                                entry.attempts += 1
                                if (entry.attempts >= PlaybackReportPolicy.MAX_ATTEMPTS) {
                                    queue.remove(entry)
                                } else {
                                    entry.nextAttemptAtMs =
                                        now + PlaybackReportPolicy.backoffMs(entry.attempts)
                                }
                            }
                            writeQueue(app, queue)
                        }
                    }
                    // Stop the batch on failure: preserves startplay→play
                    // order and avoids hammering a down network/account.
                    // The retry is scheduled, not left to next launch /
                    // connectivity change.
                    if (!sent) {
                        val headNextAt = synchronized(queueLock) {
                            readQueue(app).firstOrNull()?.nextAttemptAtMs
                        }
                        if (headNextAt != null) {
                            scheduleRetry(
                                (headNextAt - System.currentTimeMillis()).coerceAtLeast(1_000L),
                            )
                        }
                        break
                    }
                }
            }
        }
    }

    /** One pending timer; a sooner retry replaces a later one. */
    private fun scheduleRetry(delayMs: Long) {
        if (delayMs <= 0L) {
            flushPending()
            return
        }
        synchronized(sessionsLock) {
            retryJob?.cancel()
            retryJob = scope.launch {
                delay(delayMs)
                flushPending()
            }
        }
    }

    private fun pruneExpired() {
        val now = System.currentTimeMillis()
        synchronized(queueLock) {
            val queue = readQueue(app)
            if (queue.removeAll { now - it.createdAtMs > PlaybackReportPolicy.MAX_PENDING_AGE_MS }) {
                writeQueue(app, queue)
            }
        }
    }

    fun close() {
        if (shared === this) {
            // Process-wide instance outlives any one service; just flush.
            flushPending()
            return
        }
        networkCallback?.let { callback ->
            runCatching {
                (app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
                    ?.unregisterNetworkCallback(callback)
            }
        }
        networkCallback = null
        flushPending()
        scope.launch { delay(1_500L); scope.cancel() }
    }

    companion object {
        private const val TAG = "MeloXHistory"
        private const val MERGE_WINDOW_MS = 15L * 60L * 1_000L
        private const val RESUME_WRITE_THROTTLE_MS = 5_000L
        private const val QUEUE_PREFS = "melox_playback_report_queue"
        private const val QUEUE_KEY = "pending_v1"

        // The persisted queue is shared by every reporter instance in the
        // process (service, DLNA hook, settings flush); guard it globally
        // and always re-read before writing so instances cannot clobber.
        private val queueLock = Any()

        @Volatile private var shared: MeloXPlaybackHistoryReporter? = null

        /**
         * Process-wide reporter for callers without their own instance
         * (DLNA session, settings). Prefer this in the playback service
         * too so local and DLNA sessions share suppression state.
         */
        fun get(context: Context): MeloXPlaybackHistoryReporter =
            shared ?: synchronized(this) {
                shared ?: MeloXPlaybackHistoryReporter(context).also { shared = it }
            }

        private fun queuePrefs(context: Context) =
            SecureSessionPreferences.openEncrypted(context.applicationContext, QUEUE_PREFS)

        private fun readQueue(context: Context): MutableList<PendingReport> {
            val raw = runCatching { queuePrefs(context).getString(QUEUE_KEY, null) }
                .getOrNull() ?: return mutableListOf()
            return runCatching {
                val array = JSONArray(raw)
                MutableList(array.length()) { index ->
                    val item = array.getJSONObject(index)
                    PendingReport(
                        dedupeKey = item.getString("k"),
                        action = item.getString("a"),
                        fieldsJson = item.getString("f"),
                        cookie = item.getString("c"),
                        createdAtMs = item.optLong("t"),
                        attempts = item.optInt("n"),
                        nextAttemptAtMs = item.optLong("next"),
                    )
                }
            }.getOrDefault(mutableListOf())
        }

        private fun writeQueue(context: Context, queue: List<PendingReport>) {
            val array = JSONArray()
            queue.forEach { report ->
                array.put(
                    JSONObject()
                        .put("k", report.dedupeKey)
                        .put("a", report.action)
                        .put("f", report.fieldsJson)
                        .put("c", report.cookie)
                        .put("t", report.createdAtMs)
                        .put("n", report.attempts)
                        .put("next", report.nextAttemptAtMs),
                )
            }
            runCatching {
                queuePrefs(context).edit().putString(QUEUE_KEY, array.toString()).apply()
            }.onFailure { Log.w(TAG, "Persisting pending play reports failed", it) }
        }

        private fun accountFingerprint(cookie: String): String {
            val musicU = NeteaseSessionStore.parseCookie(cookie)["MUSIC_U"].orEmpty()
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(musicU.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(16)
        }
    }
}
