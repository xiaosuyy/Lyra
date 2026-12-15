package com.lladlam.melox.playback

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.library.NeteaseLibraryClient
import com.lladlam.melox.core.network.MeloXListenTogetherCommandType
import com.lladlam.melox.core.network.MeloXListenTogetherRoom
import com.lladlam.melox.core.network.MeloXListenTogetherSnapshot
import com.lladlam.melox.core.network.NeteaseListenTogetherTransport
import com.lladlam.melox.core.network.NeteaseMusicOperationsClient
import com.lladlam.melox.core.network.NeteaseSearchClient
import com.lladlam.melox.core.network.TogetherClockEstimator
import com.lladlam.melox.core.network.estimateTogetherPositionMs
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Process-lifetime Listen Together coordinator.
 *
 * The coordinator owns a MediaController rather than borrowing a Compose screen's
 * player reference, so a Together room keeps syncing after the actions sheet or
 * Activity is dismissed while the MediaSessionService remains alive.
 */
object MeloXListenTogetherCoordinator {
    enum class Phase { Idle, Connected, Reconnecting }

    data class State(
        val phase: Phase = Phase.Idle,
        val room: MeloXListenTogetherRoom? = null,
        val consecutiveFailures: Int = 0,
        val lastError: String? = null,
        /** Keep the room online while local playback is decoupled from it. */
        val solo: Boolean = false,
    )

    @Volatile
    private var runtime: Runtime? = null

    fun ensureStarted(context: Context) {
        if (runtime != null) return
        synchronized(this) {
            if (runtime == null) runtime = Runtime(context.applicationContext)
        }
    }

    fun state(context: Context): StateFlow<State> { ensureStarted(context); return runtime!!.state }
    fun adoptRoom(context: Context, room: MeloXListenTogetherRoom) { ensureStarted(context); runtime!!.adoptRoom(room) }
    fun clearRoom(context: Context) { ensureStarted(context); runtime!!.clearRoom() }
    fun setSolo(context: Context, enabled: Boolean) { ensureStarted(context); runtime!!.setSolo(enabled) }

    private class Runtime(private val appContext: Context) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val mainHandler = Handler(Looper.getMainLooper())
        private val mainExecutor = Executor { command -> mainHandler.post(command) }
        private val cookieProvider = { NeteaseSessionStore.readCookie(appContext) }
        private val ops = NeteaseMusicOperationsClient(cookieProvider = cookieProvider)
        private val transport = NeteaseListenTogetherTransport(cookieProvider = cookieProvider)
        private val library = NeteaseLibraryClient(cookieProvider = cookieProvider)
        private val account = NeteaseSearchClient(cookieProvider = cookieProvider)
        private val commandSequence = AtomicInteger(1)
        private val commandMutex = Mutex()
        private val playlistMutex = Mutex()
        private val mutableState = MutableStateFlow(State())
        val state: StateFlow<State> = mutableState.asStateFlow()

        private var controller: MediaController? = null
        private var room: MeloXListenTogetherRoom? = null
        private var cachedUserId: Long? = null
        private var lastCookie: String? = null
        private var lastKnownSongId: Long? = null
        private var lastRemoteQueueSignature: String? = null
        private var lastRemoteCommandSignature: String? = null
        private var playlistVersion = 1
        private var suppressLocalUntilRealtime = 0L
        private var queueReportJob: Job? = null
        private var failures = 0
        private var heartbeatTick = 0
        private var statusTick = 0
        private var firstSyncForRoom = true
        private var controllerConnectionPending = false
        private var solo = false
        private var deferredSnapshot: MeloXListenTogetherSnapshot? = null
        private var forceResyncOnExit = false
        private var roomHeartbeatSongId: Long? = null
        private var roomHeartbeatIsPlaying = false
        private var roomHeartbeatProgressMs = 0L
        private val clockEstimator = TogetherClockEstimator()
        private var userShuffleBeforeRoom: Boolean? = null
        private var userRepeatBeforeRoom: Int? = null
        private var roomShuffle = false
        private var lastAppliedQueueSignature: String? = null
        private var lastReportedQueueSignature: String? = null
        private var lastReportedClientSeq = -1
        private var lastReportedTargetSongId: Long? = null
        // Echo suppression by origin: the exact state we applied from the
        // room (or reported to it) is consumed once when the player echoes
        // it back, instead of relying only on a fixed time window.
        private var expectedEchoSongId: Long? = null
        private var expectedEchoPlaying: Boolean? = null
        private var expectedEchoUntilRealtime = 0L
        private var lastDriftSeekAtRealtime = 0L

        private fun expectEcho(songId: Long?, playing: Boolean?) {
            expectedEchoSongId = songId
            expectedEchoPlaying = playing
            expectedEchoUntilRealtime = SystemClock.elapsedRealtime() + ECHO_EXPIRY_MS
        }

        private fun consumeExpectedEcho(songId: Long?, playing: Boolean?): Boolean {
            if (SystemClock.elapsedRealtime() > expectedEchoUntilRealtime) return false
            if (expectedEchoSongId == null && expectedEchoPlaying == null) return false
            if (expectedEchoSongId != null && songId != null && expectedEchoSongId != songId) return false
            if (expectedEchoPlaying != null && playing != null && expectedEchoPlaying != playing) return false
            expectedEchoSongId = null
            expectedEchoPlaying = null
            return true
        }

        private fun neteaseIdOf(item: MediaItem?): Long? =
            PlaybackTrackIdentity.neteaseNumericId(item)

        private val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (localEventsSuppressed()) return
                val active = controller ?: return
                // Media3 temporarily reports isPlaying=false while it is buffering
                // with playWhenReady=true. Treating that transition as PAUSE makes
                // every network stall pause the other listener as well.
                if (!isPlaying && active.playWhenReady && active.playbackState == Player.STATE_BUFFERING) return
                val songId = neteaseIdOf(active.currentMediaItem) ?: return
                if (consumeExpectedEcho(songId, isPlaying)) return
                reportCommand(
                    if (isPlaying) MeloXListenTogetherCommandType.Play else MeloXListenTogetherCommandType.Pause,
                    targetSongId = songId,
                    formerSongId = lastKnownSongId ?: songId,
                )
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val target = neteaseIdOf(mediaItem)
                val former = lastKnownSongId
                lastKnownSongId = target
                if (localEventsSuppressed() || target == null) return
                if (consumeExpectedEcho(target, null)) return
                reportCommand(MeloXListenTogetherCommandType.GoTo, target, former)
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (reason != Player.DISCONTINUITY_REASON_SEEK || localEventsSuppressed()) return
                val active = controller ?: return
                val target = neteaseIdOf(active.currentMediaItem) ?: return
                reportCommand(MeloXListenTogetherCommandType.Progress, target, lastKnownSongId ?: target)
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (localEventsSuppressed()) return
                // Origin/version echo check: a timeline that exactly
                // matches what we applied from / reported to the room is
                // not a new local edit.
                val active = controller ?: return
                val signature = mediaIds(active).joinToString(",")
                if (signature == lastAppliedQueueSignature ||
                    signature == lastReportedQueueSignature
                ) return
                scheduleQueueReport()
            }
        }

        init { scope.launch { monitorLoop() } }

        fun setSolo(enabled: Boolean) {
            if (solo == enabled) return
            solo = enabled
            if (enabled) {
                deferredSnapshot = null
            } else {
                // Apply the room's latest state on the next 1s poll without
                // sending anything back. The other listener is untouched.
                forceResyncOnExit = true
            }
            mutableState.value = mutableState.value.copy(solo = enabled)
        }

        fun adoptRoom(latest: MeloXListenTogetherRoom) {
            room = latest
            failures = 0
            firstSyncForRoom = true
            lastRemoteQueueSignature = null
            lastRemoteCommandSignature = null
            playlistVersion = 1
            heartbeatTick = HEARTBEAT_EVERY_TICKS
            statusTick = 0
            solo = false
            deferredSnapshot = null
            forceResyncOnExit = false
            roomHeartbeatSongId = null
            roomHeartbeatIsPlaying = false
            roomHeartbeatProgressMs = 0L
            // Preserve the user's own shuffle/repeat preference; the room
            // mode is applied to the player only and restored on exit.
            if (userShuffleBeforeRoom == null) {
                userShuffleBeforeRoom = MeloXPlaybackModePreferences.shuffle(appContext)
            }
            if (userRepeatBeforeRoom == null) {
                userRepeatBeforeRoom = controller?.repeatMode
            }
            clockEstimator.reset()
            lastAppliedQueueSignature = null
            lastReportedQueueSignature = null
            mutableState.value = State(Phase.Connected, latest)
            connectController()
        }
        fun clearRoom() = resetRoom()

        private fun connectController() {
            if (controller != null || controllerConnectionPending || room == null) return
            controllerConnectionPending = true
            val token = SessionToken(appContext, ComponentName(appContext, MeloXPlaybackService::class.java))
            val future = MediaController.Builder(appContext, token).buildAsync()
            future.addListener(
                {
                    runCatching { future.get() }
                        .onSuccess { connected ->
                            controllerConnectionPending = false
                            if (room == null) {
                                connected.release()
                                return@onSuccess
                            }
                            controller?.removeListener(listener)
                            controller = connected
                            connected.addListener(listener)
                            lastKnownSongId = neteaseIdOf(connected.currentMediaItem)
                        }
                        .onFailure { error ->
                            controllerConnectionPending = false
                            Log.w(TAG, "Together MediaController unavailable", error)
                        }
                },
                mainExecutor,
            )
        }

        private suspend fun monitorLoop() {
            while (scope.isActive) {
                val cookie = cookieProvider()
                if (cookie != lastCookie) {
                    // A MUSIC_U/account switch invalidates both the cached uid and
                    // the room identity. Re-discover the room under the new account.
                    lastCookie = cookie
                    cachedUserId = null
                    commandSequence.set(1)
                    resetRoom()
                }

                if (!NeteaseSessionStore.containsMusicU(cookie)) {
                    resetRoom()
                    delay(IDLE_POLL_MS)
                    continue
                }

                statusTick++
                if (room == null || statusTick >= STATUS_EVERY_TICKS) {
                    statusTick = 0
                    refreshRoomStatus()
                }

                if (room != null && controller == null && !controllerConnectionPending) connectController()
                val activeRoom = room
                if (activeRoom == null) {
                    // Do not hit room-status once per second when the user is not
                    // actually in a Together room.
                    delay(IDLE_POLL_MS)
                    continue
                }

                runCatching { transport.playback(activeRoom.id) }
                    .onSuccess { snapshot ->
                        failures = 0
                        mutableState.value = mutableState.value.copy(
                            phase = Phase.Connected,
                            room = activeRoom,
                            consecutiveFailures = failures,
                            lastError = null,
                        )
                        synchronizeRemote(activeRoom, snapshot)
                    }
                    .onFailure(::recordFailure)

                heartbeatTick++
                if (heartbeatTick >= HEARTBEAT_EVERY_TICKS) {
                    heartbeatTick = 0
                    sendHeartbeat(activeRoom)
                }
                // Back off while failing instead of hammering every second.
                delay(SYNC_INTERVAL_MS + (failures.coerceAtMost(5) * 500L))
            }
        }

        private suspend fun refreshRoomStatus() {
            runCatching { ops.listenTogetherRoomStatus() }
                .onSuccess { latest ->
                    if (latest == null) {
                        resetRoom()
                        return@onSuccess
                    }
                    val changedRoom = room?.id != latest.id
                    room = latest
                    if (changedRoom) {
                        firstSyncForRoom = true
                        lastRemoteQueueSignature = null
                        lastRemoteCommandSignature = null
                        playlistVersion = 1
                        heartbeatTick = HEARTBEAT_EVERY_TICKS
                    }
                    connectController()
                    // Keep the solo flag: this status refresh runs periodically
                    // and must not visually turn the Solo toggle back off.
                    mutableState.value = mutableState.value.copy(
                        phase = if (failures > 0) Phase.Reconnecting else Phase.Connected,
                        room = latest,
                        consecutiveFailures = failures,
                        lastError = if (failures > 0) mutableState.value.lastError else null,
                    )
                }
                .onFailure { if (room != null) recordFailure(it) }
        }

        private suspend fun synchronizeRemote(
            activeRoom: MeloXListenTogetherRoom,
            snapshot: MeloXListenTogetherSnapshot,
        ) {
            if (snapshot.serverTimeMs > 0L && snapshot.receivedAtMs > 0L) {
                clockEstimator.sample(
                    snapshot.serverTimeMs,
                    snapshot.receivedAtMs - snapshot.requestRttMs,
                    snapshot.receivedAtMs,
                )
            }
            rememberRoomHeartbeat(snapshot)
            if (solo) {
                deferredSnapshot = snapshot
                firstSyncForRoom = false
                return
            }
            if (forceResyncOnExit) {
                forceResyncOnExit = false
                deferredSnapshot = null
                firstSyncForRoom = false
                applyRemoteSnapshot(snapshot, force = true)
                lastRemoteQueueSignature = computeQueueSignature(snapshot)
                lastRemoteCommandSignature = computeCommandSignature(snapshot)
                return
            }
            val selfId = currentUserId()
            val isCreator = selfId != null && activeRoom.creatorId == selfId.toString()
            val active = controller ?: return

            if (firstSyncForRoom) {
                firstSyncForRoom = false
                if (isCreator && active.mediaItemCount > 0) {
                    reportQueueNow(activeRoom)
                } else {
                    applyRemoteSnapshot(snapshot, force = true)
                }
                return
            }

            val queueSignature = computeQueueSignature(snapshot)
            if (queueSignature != lastRemoteQueueSignature) {
                lastRemoteQueueSignature = queueSignature
                applyRemoteQueue(snapshot)
            }

            val commandSignature = computeCommandSignature(snapshot)
            // Origin/version self-detection: user id, or our own reported
            // client sequence + target when the server omits the user id.
            val commandFromSelf =
                (selfId != null && snapshot.commandUserId == selfId.toString()) ||
                    (snapshot.clientSequence > 0L &&
                        snapshot.clientSequence == lastReportedClientSeq.toLong() &&
                        snapshot.targetSongId != null &&
                        snapshot.targetSongId == lastReportedTargetSongId)
            if (!commandFromSelf && commandSignature != lastRemoteCommandSignature) {
                lastRemoteCommandSignature = commandSignature
                applyRemoteCommand(snapshot)
            } else if (!commandFromSelf) {
                correctDrift(snapshot)
            }
        }

        /**
         * Continuous drift correction against the clock-offset-aged room
         * position, with a settle guard so seeks do not fight buffering.
         */
        private fun correctDrift(snapshot: MeloXListenTogetherSnapshot) {
            val active = controller ?: return
            if (!snapshot.isPlaying || active.playbackState != Player.STATE_READY) return
            val targetId = snapshot.targetSongId ?: return
            if (neteaseIdOf(active.currentMediaItem) != targetId) return
            val estimated = estimateTogetherPositionMs(
                snapshot, System.currentTimeMillis(), clockEstimator.offsetMs,
            )
            val drift = kotlin.math.abs(active.currentPosition - estimated)
            val now = SystemClock.elapsedRealtime()
            if (drift >= DRIFT_CORRECTION_MS && now - lastDriftSeekAtRealtime >= DRIFT_SETTLE_MS) {
                lastDriftSeekAtRealtime = now
                suppressLocalEvents()
                expectEcho(targetId, snapshot.isPlaying)
                active.seekTo(estimated.coerceAtLeast(0L))
            }
        }

        private fun computeQueueSignature(snapshot: MeloXListenTogetherSnapshot): String = buildString {
            append(snapshot.playMode.orEmpty()).append('|')
            append(snapshot.displaySongIds.joinToString(",")).append('|')
            append(snapshot.randomSongIds.joinToString(","))
        }

        private fun computeCommandSignature(snapshot: MeloXListenTogetherSnapshot): String = listOf(
            snapshot.serverSequence,
            snapshot.clientSequence,
            snapshot.commandUserId.orEmpty(),
            snapshot.targetSongId ?: -1L,
            snapshot.progressMs,
            snapshot.isPlaying,
        ).joinToString(":")

        /** Keeps the room's own "now playing" for heartbeats while solo. */
        private fun rememberRoomHeartbeat(snapshot: MeloXListenTogetherSnapshot) {
            roomHeartbeatSongId = snapshot.targetSongId
                ?: snapshot.playbackSongIds.firstOrNull()
                ?: roomHeartbeatSongId
            roomHeartbeatIsPlaying = snapshot.isPlaying
            roomHeartbeatProgressMs = snapshot.progressMs
        }

        private suspend fun applyRemoteSnapshot(snapshot: MeloXListenTogetherSnapshot, force: Boolean) {
            applyRemoteQueue(snapshot)
            if (force || snapshot.commandUserId != currentUserId()?.toString()) applyRemoteCommand(snapshot)
        }

        /**
         * Merges the room queue into the local queue instead of whole-table
         * last-writer-wins replacement: duplicate occurrences are kept,
         * existing local items are reused, and non-NetEase local tracks are
         * preserved (appended after the room queue) rather than discarded.
         */
        private suspend fun applyRemoteQueue(snapshot: MeloXListenTogetherSnapshot) {
            val active = controller ?: return
            val remoteIds = snapshot.playbackSongIds
            if (remoteIds.isEmpty()) return
            applyRemoteMode(snapshot, active)

            val localItems = (0 until active.mediaItemCount).map { active.getMediaItemAt(it) }
            val nonNeteaseItems = localItems.filter { neteaseIdOf(it) == null }
            // Pool of reusable local NetEase items per id (occurrence-aware).
            val reusable = mutableMapOf<Long, ArrayDeque<MediaItem>>()
            localItems.forEach { item ->
                neteaseIdOf(item)?.let { id ->
                    reusable.getOrPut(id) { ArrayDeque() }.addLast(item)
                }
            }
            val missingIds = mutableListOf<Long>()
            val slots = arrayOfNulls<MediaItem>(remoteIds.size)
            remoteIds.forEachIndexed { index, id ->
                val pooled = reusable[id]?.removeFirstOrNull()
                if (pooled != null) slots[index] = pooled else missingIds += id
            }
            if (missingIds.isNotEmpty()) {
                val songs = withContext(Dispatchers.IO) {
                    library.songDetailsBlocking(missingIds.distinct())
                }
                val byId = songs.associateBy { it.id }
                remoteIds.forEachIndexed { index, id ->
                    if (slots[index] == null) {
                        byId[id]?.let { song ->
                            slots[index] = PlaybackCommands.mediaItemFor(
                                song = song,
                                queueOrigin = PlaybackCommands.QUEUE_ORIGIN_BASE,
                                originalIndex = index,
                            )
                        }
                    }
                }
            }
            val remoteItems = slots.filterNotNull()
            if (remoteItems.isEmpty()) return
            val merged = remoteItems + nonNeteaseItems

            val target = snapshot.targetSongId
                ?.takeIf { id -> remoteItems.any { neteaseIdOf(it) == id } }
                ?: neteaseIdOf(remoteItems.first())
            // Duplicate target: stay on the current occurrence when possible.
            val currentId = neteaseIdOf(active.currentMediaItem)
            val targetIndex = if (target != null && target == currentId &&
                active.currentMediaItemIndex in merged.indices &&
                neteaseIdOf(merged[active.currentMediaItemIndex]) == target
            ) {
                active.currentMediaItemIndex
            } else {
                merged.indexOfFirst { neteaseIdOf(it) == target }.coerceAtLeast(0)
            }
            val estimated = estimateTogetherPositionMs(
                snapshot, System.currentTimeMillis(), clockEstimator.offsetMs,
            ).coerceAtLeast(0L)

            lastAppliedQueueSignature = remoteIds.joinToString(",")
            val unchanged = merged.size == localItems.size &&
                merged.indices.all { merged[it] === localItems[it] }
            suppressLocalEvents()
            expectEcho(target, snapshot.isPlaying)
            active.shuffleModeEnabled = false
            if (unchanged) {
                if (targetIndex != active.currentMediaItemIndex) {
                    active.seekTo(targetIndex, estimated)
                } else if (kotlin.math.abs(active.currentPosition - estimated) >= DRIFT_CORRECTION_MS) {
                    active.seekTo(estimated)
                }
            } else {
                active.setMediaItems(merged, targetIndex, estimated)
                active.prepare()
            }
            if (snapshot.isPlaying) active.play() else active.pause()
            lastKnownSongId = target
        }

        private fun applyRemoteMode(snapshot: MeloXListenTogetherSnapshot, active: MediaController) {
            val mode = snapshot.playMode?.uppercase() ?: return
            val shuffle = mode.contains("RANDOM") || mode.contains("SHUFFLE")
            roomShuffle = shuffle
            // Capture the user's preference once; never overwrite it with
            // the room mode (restored in resetRoom).
            if (userShuffleBeforeRoom == null) {
                userShuffleBeforeRoom = MeloXPlaybackModePreferences.shuffle(appContext)
            }
            if (userRepeatBeforeRoom == null) userRepeatBeforeRoom = active.repeatMode
            // The Together randomList is already a concrete playback order, so
            // enabling Media3's own shuffle on top of it would randomize twice.
            active.shuffleModeEnabled = false
            active.repeatMode = when {
                mode.contains("ONE") || mode.contains("SINGLE") -> Player.REPEAT_MODE_ONE
                mode.contains("LOOP") || mode.contains("ALL") -> Player.REPEAT_MODE_ALL
                else -> Player.REPEAT_MODE_OFF
            }
        }

        private fun applyRemoteCommand(snapshot: MeloXListenTogetherSnapshot) {
            val active = controller ?: return
            val targetId = snapshot.targetSongId
            val estimated = estimateTogetherPositionMs(
                snapshot, System.currentTimeMillis(), clockEstimator.offsetMs,
            ).coerceAtLeast(0L)
            suppressLocalEvents()
            expectEcho(targetId, snapshot.isPlaying)
            if (targetId != null) {
                val currentId = neteaseIdOf(active.currentMediaItem)
                val targetIndex = if (targetId == currentId) {
                    active.currentMediaItemIndex
                } else {
                    (0 until active.mediaItemCount).firstOrNull {
                        neteaseIdOf(active.getMediaItemAt(it)) == targetId
                    }
                }
                if (targetIndex != null && targetIndex != active.currentMediaItemIndex) {
                    active.seekTo(targetIndex, estimated)
                    lastKnownSongId = targetId
                } else if (targetIndex != null) {
                    val drift = kotlin.math.abs(active.currentPosition - estimated)
                    if (drift >= DRIFT_CORRECTION_MS) {
                        lastDriftSeekAtRealtime = SystemClock.elapsedRealtime()
                        active.seekTo(estimated)
                    }
                }
            }
            if (snapshot.isPlaying) active.play() else active.pause()
        }

        private fun reportCommand(
            type: MeloXListenTogetherCommandType,
            targetSongId: Long,
            formerSongId: Long?,
        ) {
            if (solo) return
            val activeRoom = room ?: return
            val active = controller ?: return
            scope.launch {
                commandMutex.withLock {
                    val sequence = commandSequence.getAndIncrement()
                    lastReportedClientSeq = sequence
                    lastReportedTargetSongId = targetSongId
                    var lastFailure: Throwable? = null
                    // Retry transient failures with backoff; the same
                    // client sequence makes the retry idempotent-ish and
                    // lets echo detection recognise our own command.
                    for (attempt in 0 until REPORT_ATTEMPTS) {
                        if (attempt > 0) delay(REPORT_BACKOFF_MS * attempt)
                        val result = runCatching {
                            transport.reportCommand(
                                roomId = activeRoom.id,
                                commandType = type,
                                progressMs = active.currentPosition.coerceAtLeast(0L),
                                isPlaying = active.isPlaying,
                                formerSongId = formerSongId,
                                targetSongId = targetSongId,
                                clientSequence = sequence,
                            )
                        }
                        if (result.isSuccess) {
                            lastFailure = null
                            break
                        }
                        lastFailure = result.exceptionOrNull()
                    }
                    lastFailure?.let(::recordFailure)
                }
            }
        }

        private fun scheduleQueueReport() {
            if (solo || room == null) return
            queueReportJob?.cancel()
            queueReportJob = scope.launch {
                delay(QUEUE_DEBOUNCE_MS)
                room?.let { reportQueueNow(it) }
            }
        }

        private suspend fun reportQueueNow(activeRoom: MeloXListenTogetherRoom) {
            val active = controller ?: return
            val selfId = currentUserId() ?: return
            // Host/guest permission: only the room creator may replace the
            // shared queue. A guest's local queue edit is not pushed; the
            // next poll re-applies the room queue (merge keeps local
            // non-NetEase tracks).
            if (activeRoom.creatorId != selfId.toString()) {
                lastRemoteQueueSignature = null
                return
            }
            val actual = mediaIds(active)
            if (actual.isEmpty()) return
            val shuffle = roomShuffle ||
                (userShuffleBeforeRoom ?: MeloXPlaybackModePreferences.shuffle(appContext))
            val display = if (shuffle) displayOrderIds(active).ifEmpty { actual } else actual
            val random = if (shuffle) actual else display
            lastReportedQueueSignature = actual.joinToString(",")
            playlistMutex.withLock {
                var lastFailure: Throwable? = null
                for (attempt in 0 until REPORT_ATTEMPTS) {
                    if (attempt > 0) delay(REPORT_BACKOFF_MS * attempt)
                    val result = runCatching {
                        transport.reportPlaylist(
                            roomId = activeRoom.id,
                            userId = selfId,
                            version = playlistVersion++,
                            displaySongIds = display,
                            randomSongIds = random,
                        )
                    }
                    if (result.isSuccess) {
                        lastFailure = null
                        break
                    }
                    lastFailure = result.exceptionOrNull()
                }
                lastFailure?.let {
                    recordFailure(it)
                    // Reschedule so a failed queue report is not lost.
                    scheduleQueueReport()
                }
            }
        }

        private suspend fun sendHeartbeat(activeRoom: MeloXListenTogetherRoom) {
            val active = controller ?: return
            val localSongId = neteaseIdOf(active.currentMediaItem)
            // While solo, keep reporting the room's own state so the other
            // listener's view does not jump to this device's private track.
            val songId = (if (solo) roomHeartbeatSongId else localSongId) ?: return
            val isPlaying = if (solo) roomHeartbeatIsPlaying else active.isPlaying
            val progressMs = if (solo) roomHeartbeatProgressMs else active.currentPosition
            var lastFailure: Throwable? = null
            for (attempt in 0 until 2) {
                if (attempt > 0) delay(REPORT_BACKOFF_MS)
                val result = runCatching {
                    transport.heartbeat(
                        roomId = activeRoom.id,
                        songId = songId,
                        isPlaying = isPlaying,
                        progressMs = progressMs.coerceAtLeast(0L),
                    )
                }
                if (result.isSuccess) {
                    lastFailure = null
                    break
                }
                lastFailure = result.exceptionOrNull()
            }
            lastFailure?.let(::recordFailure)
        }

        private suspend fun currentUserId(): Long? {
            cachedUserId?.let { return it }
            val resolved = runCatching { account.accountProfile().userId }.getOrNull()
            if (resolved != null && resolved > 0L) cachedUserId = resolved
            return resolved
        }

        private fun mediaIds(player: Player): List<Long> = buildList {
            for (index in 0 until player.mediaItemCount) {
                // Source-aware: a QQ/other track with a numeric id is not
                // a NetEase song and is never reported as one.
                neteaseIdOf(player.getMediaItemAt(index))?.let(::add)
            }
        }

        private fun displayOrderIds(player: Player): List<Long> {
            data class Entry(val index: Int, val original: Int, val id: Long)
            val entries = buildList {
                for (index in 0 until player.mediaItemCount) {
                    val item = player.getMediaItemAt(index)
                    val id = neteaseIdOf(item) ?: continue
                    val original = item.mediaMetadata.extras?.getInt(
                        PlaybackCommands.QUEUE_ORIGINAL_INDEX_KEY,
                        PlaybackCommands.QUEUE_ORIGINAL_INDEX_UNSET,
                    ) ?: PlaybackCommands.QUEUE_ORIGINAL_INDEX_UNSET
                    add(Entry(index, original, id))
                }
            }
            val base = entries.filter { it.original >= 0 }.sortedBy { it.original }
            val manual = entries.filter { it.original < 0 }.sortedBy { it.index }
            return (base + manual).map { it.id }
        }

        private fun suppressLocalEvents() {
            suppressLocalUntilRealtime = SystemClock.elapsedRealtime() + REMOTE_SUPPRESSION_MS
        }

        private fun localEventsSuppressed(): Boolean =
            room == null || SystemClock.elapsedRealtime() < suppressLocalUntilRealtime

        private fun recordFailure(error: Throwable) {
            failures = (failures + 1).coerceAtMost(99)
            mutableState.value = mutableState.value.copy(
                phase = if (room == null) Phase.Idle else Phase.Reconnecting,
                room = room,
                consecutiveFailures = failures,
                lastError = error.message,
            )
            Log.w(TAG, "Together sync failure #$failures", error)
        }

        private fun resetRoom() {
            // Restore the user's shuffle/repeat preference captured on join.
            userShuffleBeforeRoom?.let { shuffle ->
                MeloXPlaybackModePreferences.setShuffle(appContext, shuffle)
            }
            userRepeatBeforeRoom?.let { repeat -> controller?.repeatMode = repeat }
            controller?.shuffleModeEnabled = false
            userShuffleBeforeRoom = null
            userRepeatBeforeRoom = null
            roomShuffle = false
            clockEstimator.reset()
            lastAppliedQueueSignature = null
            lastReportedQueueSignature = null
            expectedEchoSongId = null
            expectedEchoPlaying = null
            room = null
            failures = 0
            heartbeatTick = 0
            statusTick = 0
            firstSyncForRoom = true
            lastRemoteQueueSignature = null
            lastRemoteCommandSignature = null
            queueReportJob?.cancel()
            queueReportJob = null
            controller?.removeListener(listener)
            controller?.release()
            controller = null
            solo = false
            deferredSnapshot = null
            forceResyncOnExit = false
            roomHeartbeatSongId = null
            roomHeartbeatIsPlaying = false
            roomHeartbeatProgressMs = 0L
            mutableState.value = State()
        }
    }

    private const val TAG = "MeloXTogether"
    private const val SYNC_INTERVAL_MS = 1_000L
    private const val IDLE_POLL_MS = 60_000L
    private const val STATUS_EVERY_TICKS = 5
    private const val HEARTBEAT_EVERY_TICKS = 5
    private const val QUEUE_DEBOUNCE_MS = 350L
    private const val REMOTE_SUPPRESSION_MS = 900L
    private const val ECHO_EXPIRY_MS = 10_000L
    private const val DRIFT_CORRECTION_MS = 800L
    private const val DRIFT_SETTLE_MS = 3_000L
    private const val REPORT_ATTEMPTS = 3
    private const val REPORT_BACKOFF_MS = 500L
}
