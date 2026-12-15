package com.lladlam.melox.lan

import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Owns rounds independently of the UI; a generation fences every asynchronous operation. */
internal object MeloXLanTogetherCoordinator {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private data class Peer(
        val client: MeloXLanClient, val provideAudio: Boolean,
        var offsetMs: Long = 0L, var state: MeloXLanPlayback = MeloXLanPlayback(),
        var ready: Boolean = false, var late: Boolean = false, var relay: MeloXLanRelay? = null,
        var calibratedAt: Long = 0L,
        var needsSeek: Boolean = false,
        var reconnectJob: Job? = null,
        var preloadKey: String = "",
        var preloadAck: Boolean = false,
        /** NetEase id set the current relay token covers; reuse key. */
        var relaySongKey: String = "",
        var lastRelayRenewAtMs: Long = 0L,
    )
    private val peers = linkedMapOf<String, Peer>()
    private var app: Context? = null
    private var sessionId = ""
    private var generation = 0L
    private var queueKey = ""
    private var round: Job? = null
    private var monitor: Job? = null
    private var ending: Job? = null
    private var preparing = false
    private var localPending = false
    private var roundPlayIntent = false
    private var explicitSeek = false
    private var completedGeneration = -1L
    val active: Boolean get() = peers.isNotEmpty()

    private fun peerKey(client: MeloXLanClient): String =
        client.remoteDeviceId.ifBlank { client.device.stableDeviceId ?: client.device.deviceId }

    private fun findPeer(client: MeloXLanClient): Peer? =
        peers.values.firstOrNull { it.client === client }

    fun contains(client: MeloXLanClient): Boolean = findPeer(client) != null

    private fun relaySongKey(queue: List<MeloXLanTrack>): String = queue
        .filter { it.source.equals("netease", ignoreCase = true) }
        .mapNotNull { it.id.toLongOrNull()?.takeIf { id -> id > 0L } }
        .toSortedSet().joinToString(",")

    /**
     * Reuses the peer's existing relay token when it already covers this
     * queue instead of minting (and accumulating) a new one every round /
     * preload. A fresh token is issued only when the covered song set
     * changes; the old one is revoked then.
     */
    private suspend fun relayFor(peer: Peer, queue: List<MeloXLanTrack>): MeloXLanRelay? {
        if (!peer.provideAudio) return null
        val key = relaySongKey(queue)
        peer.relay?.takeIf { peer.relaySongKey == key && key.isNotEmpty() }?.let { return it }
        peer.relay?.let { MeloXLanRuntime.revokePeerRelay(it) }
        peer.relay = MeloXLanRuntime.issuePeerRelay(
            checkNotNull(app), peer.client.device.address, queue,
        )
        peer.relaySongKey = if (peer.relay != null) key else ""
        return peer.relay
    }

    /** PIN rotated: every relay token was revoked; drop stale references. */
    fun onRelayTokensRevoked() {
        scope.launch {
            peers.values.forEach { peer ->
                peer.relay = null
                peer.relaySongKey = ""
                peer.preloadAck = false
                peer.preloadKey = ""
            }
        }
    }

    /**
     * Guest hit 410/429 on its relay window and asked for a fresh token.
     * Only established peers with audio relay may renew, at most once per
     * [RELAY_RENEW_MIN_INTERVAL_MS] so renewal cannot reset byte budgets
     * in a tight loop. Runs on the client's reader thread: [issue] must
     * be non-blocking.
     */
    fun renewRelay(
        client: MeloXLanClient,
        issue: (String, List<MeloXLanTrack>) -> MeloXLanRelay?,
    ): MeloXLanRelay? {
        val peer = findPeer(client) ?: return null
        if (!peer.provideAudio) return null
        val now = SystemClock.elapsedRealtime()
        if (now - peer.lastRelayRenewAtMs < RELAY_RENEW_MIN_INTERVAL_MS) return null
        val queue = MeloXLanRuntime.queueSnapshot()
        if (queue.isEmpty()) return null
        val fresh = issue(peer.client.device.address, queue) ?: return null
        peer.lastRelayRenewAtMs = now
        peer.relay?.let { MeloXLanRuntime.revokePeerRelay(it) }
        peer.relay = fresh
        peer.relaySongKey = relaySongKey(queue)
        return fresh
    }

    suspend fun join(context: Context, client: MeloXLanClient, provideAudio: Boolean): Boolean = withContext(Dispatchers.Main) {
        if (MeloXLanRuntime.queueSnapshot().isEmpty()) return@withContext false
        app = context.applicationContext
        val lateJoin = peers.isNotEmpty() && queueKey.isNotEmpty()
        if (peers.isEmpty()) sessionId = UUID.randomUUID().toString()
        val peer = Peer(client, provideAudio)
        peers[peerKey(client)] = peer
        if (monitor == null) monitor = scope.launch {
            while (isActive && peers.isNotEmpty()) {
                update()
                delay(200)
            }
        }
        if (lateJoin) {
            // Late peer catches up to the host position without forcing a
            // barrier round (and a gap) on everyone already playing.
            scope.launch { catchUp(peer) }
        } else {
            queueKey = ""
            update()
        }
        true
    }

    /** Together peer socket dropped: reconnect with backoff, then catch up. */
    fun peerDisconnected(client: MeloXLanClient) {
        scope.launch {
            val peer = findPeer(client) ?: return@launch
            peer.ready = false
            peer.reconnectJob?.cancel()
            peer.reconnectJob = scope.launch {
                var backoffMs = 1_000L
                repeat(6) {
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
                    if (findPeer(client) !== peer) return@launch
                    when (runCatching { client.reconnect() }.getOrNull()) {
                        MeloXLanConnectResult.Connected -> {
                            Log.i("MeloXTogether", "Peer reconnected; catching up")
                            catchUp(peer)
                            return@launch
                        }
                        MeloXLanConnectResult.PinRequired -> {
                            // PIN rotated/rejected: needs the user, stop retrying.
                            Log.w("MeloXTogether", "Peer reconnect needs PIN; giving up")
                            remove(client)
                            MeloXLanSession.onPeerGone(client)
                            return@launch
                        }
                        else -> Unit
                    }
                }
                Log.w("MeloXTogether", "Peer reconnect exhausted; removing")
                remove(client)
                MeloXLanSession.onPeerGone(client)
            }
        }
    }

    /** Prepares a late/reconnected peer at the host's current position. */
    private suspend fun catchUp(peer: Peer) {
        val host = MeloXLanRuntime.playbackHost() ?: return
        val queue = host.queueSnapshot()
        if (queue.isEmpty()) return
        val current = generation
        try {
            var bestRtt = Long.MAX_VALUE
            repeat(3) {
                val t0 = SystemClock.elapsedRealtime()
                val offset = peer.client.ping()
                val rtt = SystemClock.elapsedRealtime() - t0
                if (offset != null && rtt < bestRtt) { bestRtt = rtt; peer.offsetMs = offset }
            }
            peer.calibratedAt = SystemClock.elapsedRealtime()
            peer.relay = relayFor(peer, queue)
            if (peer.provideAudio && peer.relay == null) return
            // Sample host position as late as possible, then commit ahead
            // of it so the peer lands on the host position, not behind it.
            val state = host.snapshot()
            val barrier = MELOX_LAN_BARRIER in peer.client.capabilities
            val payload = JSONObject().put("sessionId", sessionId).put("generation", current)
                .put("queueRevision", queueKey).put("queue", JSONArray(queue.map { it.toJson() }))
                .put("index", state.index).put("positionMs", state.positionMs)
                .put("playing", state.playing)
                .put("repeatMode", state.repeatMode).put("shuffle", state.shuffle)
            peer.relay?.let { payload.put("relay", it.toJson()) }
            val response = peer.client.request(
                if (barrier) "together.prepare" else "together.start", payload, 45_000L,
            )
            if (findPeer(peer.client) !== peer) return
            peer.ready = response?.optBoolean("ok") == true
            if (peer.ready && barrier) {
                val now = System.currentTimeMillis()
                val elapsed = (now - state.sampleTimeMs).coerceIn(0L, 5_000L)
                val target = state.positionMs + if (state.playing) elapsed + 200L else 0L
                peer.late = false
                peer.needsSeek = true
                commit(peer, current, now + 200L, target, state.playing, state)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { Log.w("MeloXTogether", "Peer catch-up failed", error) }
    }


    fun changed() { if (active) scope.launch { update() } }
    fun seek() { explicitSeek = true }
    fun event(client: MeloXLanClient, event: JSONObject) {
        scope.launch {
            val peer = findPeer(client) ?: return@launch
            if (event.optString("event") == "together.stopped") {
                remove(client)
                return@launch
            }
            if (event.optString("event") == "state") peer.state = MeloXLanPlayback.fromJson(event.optJSONObject("state"))
            if (event.optString("event") == "together.status" &&
                event.optString("sessionId") == sessionId && event.optLong("generation") == generation) {
                peer.state = MeloXLanPlayback.fromJson(event.optJSONObject("state"))
            }
        }
    }

    fun remove(client: MeloXLanClient) { scope.launch {
        val peer = findPeer(client)
        if (peer != null) {
            peers.entries.removeAll { it.value === peer }
            peer.reconnectJob?.cancel()
            peer.relay?.let { MeloXLanRuntime.revokePeerRelay(it) }
        }
        if (peers.isEmpty()) stop()
    } }

    fun stop(notifyRemote: Boolean = true) {
        scope.launch {
            round?.cancel(); round = null
            ending?.cancel(); ending = null
            monitor?.cancel(); monitor = null
            val old = peers.values.toList()
            peers.clear(); preparing = false; queueKey = ""
            generation++
            MeloXLanRuntime.playbackHost()?.setTogetherBarrier(false)
            old.forEach { peer ->
                peer.reconnectJob?.cancel()
                peer.relay?.let { MeloXLanRuntime.revokePeerRelay(it) }
                if (notifyRemote) launch { runCatching { peer.client.stopTogether() } }
            }
        }
    }

    private fun update() {
        if (peers.isEmpty()) return
        val host = MeloXLanRuntime.playbackHost() ?: return
        val state = host.snapshot()
        val queue = host.queueSnapshot()
        if (queue.isEmpty()) return
        val key = queue.joinToString("|") { "${it.source}:${it.id}" } + "/${state.index}/${state.trackId}"
        if (key != queueKey) {
            queueKey = key
            round?.cancel(); ending?.cancel(); ending = null
            val current = ++generation
            preparing = true
            round = scope.launch { prepare(current, queue, state) }
            return
        }
        if (preparing || ending != null) return
        maybePreloadNext(key, queue, state)
        val seek = explicitSeek
        explicitSeek = false
        val sample = if (localPending) state.copy(playing = roundPlayIntent) else state
        peers.values.filter { it.ready && it.client.isConnected }.forEach { peer ->
            if (SystemClock.elapsedRealtime() - peer.calibratedAt >= 30_000L) {
                peer.calibratedAt = SystemClock.elapsedRealtime()
                scope.launch {
                    peer.client.ping()?.let { peer.offsetMs = it }
                }
            }
            val packet = JSONObject().put("type", "event").put("event", "together.state")
                .put("sessionId", sessionId).put("generation", generation)
                .put("state", sample.toJson()).put("index", sample.index)
                .put("positionMs", sample.positionMs).put("playing", sample.playing)
                .put("repeatMode", sample.repeatMode).put("shuffle", sample.shuffle)
                .put("serverTimeMs", state.sampleTimeMs).put("clockOffsetMs", -peer.offsetMs)
                .put("late", peer.late).put("seek", seek || peer.needsSeek)
            peer.needsSeek = false
            scope.launch(Dispatchers.IO) { peer.client.sendEvent(packet) }
        }
    }

    /**
     * Prepare-ahead: near track end, ask ready peers to preload the next
     * track (resolver/cache/relay) without interrupting playback, so the
     * round barrier at the transition is short instead of a full prepare.
     */
    private fun maybePreloadNext(key: String, queue: List<MeloXLanTrack>, state: MeloXLanPlayback) {
        if (!state.playing || state.durationMs <= 0L || !state.canNext) return
        val remainingMs = state.durationMs - state.positionMs
        if (remainingMs !in 1L..15_000L) return
        val nextIndex = state.index + 1
        if (nextIndex !in queue.indices) return
        val preloadKey = "$key/next/$nextIndex"
        peers.values.filter { it.ready && it.client.isConnected && it.preloadKey != preloadKey }
            .forEach { peer ->
                peer.preloadKey = preloadKey
                peer.preloadAck = false
                scope.launch {
                    try {
                        // Reuse the session relay token (it covers the
                        // whole queue): preload must not mint a second
                        // token that then accumulates alongside it.
                        val relay = relayFor(peer, queue)
                        val payload = JSONObject()
                            .put("queue", JSONArray(queue.map { it.toJson() }))
                            .put("index", nextIndex)
                        relay?.let { payload.put("relay", it.toJson()) }
                        val response = peer.client.request("together.preload", payload, 10_000L)
                        peer.preloadAck = response?.optBoolean("ok") == true
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) {
                        Log.w("MeloXTogether", "Peer preload failed", error)
                    }
                }
            }
    }

    private suspend fun prepare(current: Long, queue: List<MeloXLanTrack>, state: MeloXLanPlayback) = coroutineScope {
        val host = MeloXLanRuntime.playbackHost() ?: return@coroutineScope
        host.setTogetherBarrier(true)
        val startedAt = SystemClock.elapsedRealtime()
        var committed = false
        var commitStartAtMs = 0L
        // Peers that preloaded this track need a much shorter barrier.
        val allPreloaded = peers.values.isNotEmpty() && peers.values.all {
            it.preloadAck && it.preloadKey.endsWith("/next/${state.index}")
        }
        val barrierWaitMs = if (allPreloaded) 800L else 3_000L
        var localReady = false
        localPending = true
        roundPlayIntent = state.playing
        val startPosition = state.positionMs
        val local = launch {
            localReady = host.prepareTogetherRound(null, state.index, startPosition, null, false)
            if (localReady && committed && generation == current) {
                localPending = false
                host.commitTogetherRound(System.currentTimeMillis(), startPosition, state.playing)
            }
        }
        peers.values.toList().forEach { peer ->
            peer.ready = false; peer.late = false
            launch {
                try {
                    // Keep the lowest-RTT calibration; every round refreshes it.
                    var bestRtt = Long.MAX_VALUE
                    repeat(3) {
                        val t0 = SystemClock.elapsedRealtime()
                        val offset = peer.client.ping()
                        val rtt = SystemClock.elapsedRealtime() - t0
                        if (offset != null && rtt < bestRtt) { bestRtt = rtt; peer.offsetMs = offset }
                    }
                    peer.calibratedAt = SystemClock.elapsedRealtime()
                    peer.relay = relayFor(peer, queue)
                    if (peer.provideAudio && peer.relay == null) return@launch
                    val payload = JSONObject().put("sessionId", sessionId).put("generation", current)
                        .put("queueRevision", queueKey).put("queue", JSONArray(queue.map { it.toJson() }))
                        .put("index", state.index).put("positionMs", startPosition).put("playing", state.playing)
                        .put("repeatMode", state.repeatMode).put("shuffle", state.shuffle)
                    peer.relay?.let { payload.put("relay", it.toJson()) }
                    val barrier = MELOX_LAN_BARRIER in peer.client.capabilities
                    val response = peer.client.request(if (barrier) "together.prepare" else "together.start",
                        payload.apply { if (!barrier) put("playing", state.playing) }, 45_000L)
                    if (generation != current || findPeer(peer.client) !== peer) return@launch
                    peer.ready = response?.optBoolean("ok") == true && (!barrier ||
                        response.optString("sessionId") == sessionId && response.optLong("generation") == current)
                    if (!barrier) Log.i("MeloXTogether", "Legacy peer: no prepare barrier")
                    if (peer.ready && committed) {
                        // Late peer: commit at the host's *current*
                        // position so it catches up instead of trailing.
                        val now = System.currentTimeMillis()
                        val elapsed = (now - commitStartAtMs).coerceAtLeast(0L)
                        val target = startPosition + if (state.playing) elapsed + 100L else 0L
                        peer.late = false
                        peer.needsSeek = true
                        commit(peer, current, now + 100L, target, state.playing, state)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { Log.w("MeloXTogether", "Peer preparation failed", error) }
            }
        }
        while (generation == current && SystemClock.elapsedRealtime() - startedAt < barrierWaitMs &&
            (!localReady || peers.values.any { !it.ready && it.client.isConnected })) delay(10)
        if (generation != current) return@coroutineScope
        committed = true
        val startAt = System.currentTimeMillis() + 200L
        commitStartAtMs = startAt
        if (!localReady) peers.values.forEach { it.late = true }
        peers.values.filter { it.ready }.forEach {
            commit(it, current, startAt, startPosition, state.playing, state)
        }
        if (localReady) {
            localPending = false
            host.commitTogetherRound(startAt, startPosition, state.playing)
        }
        // Do not broadcast paused PREPARE snapshots before the scheduled start.
        delay(220)
        if (generation == current) preparing = false
        Log.i("MeloXTogether", "Round $current committed, ready=${peers.values.count { it.ready }}/${peers.size}, localReady=$localReady")
        local.join()
    }

    private fun commit(
        peer: Peer, current: Long, atMs: Long, positionMs: Long, playing: Boolean,
        state: MeloXLanPlayback = MeloXLanPlayback(),
    ) {
        if (MELOX_LAN_BARRIER !in peer.client.capabilities) return
        val packet = JSONObject().put("type", "event").put("event", "together.commit")
            .put("sessionId", sessionId).put("generation", current).put("startAtMs", atMs)
            .put("positionMs", positionMs).put("playing", playing).put("late", peer.late)
            .put("repeatMode", state.repeatMode).put("shuffle", state.shuffle)
            .put("clockOffsetMs", -peer.offsetMs)
        scope.launch(Dispatchers.IO) { peer.client.sendEvent(packet) }
    }

    fun ended() { scope.launch {
        if (!active || preparing || ending != null || completedGeneration == generation) return@launch
        val host = MeloXLanRuntime.playbackHost() ?: return@launch
        val current = generation
        ending = scope.launch(start = CoroutineStart.LAZY) {
            val state = host.snapshot()
            val positions = peers.values.filter { it.ready && it.client.isConnected }.map {
                togetherTargetPosition(it.state.positionMs, it.state.playing && it.state.ready, it.state.sampleTimeMs,
                    System.currentTimeMillis(), it.offsetMs)
            }
            if (togetherShouldWaitForEnd(state.positionMs, positions)) {
                val deadline = SystemClock.elapsedRealtime() + 5_000L
                while (SystemClock.elapsedRealtime() < deadline && peers.values.any {
                    it.ready && it.client.isConnected && !it.state.ended
                }) delay(20)
            }
            if (generation == current) {
                val snapshot = host.snapshot()
                when {
                    snapshot.repeatMode == 1 -> {
                        // Repeat-one: restart the same track as a fresh
                        // round instead of advancing or stalling at end.
                        completedGeneration = current
                        val queue = host.queueSnapshot()
                        if (queue.isNotEmpty()) {
                            host.control("seek", 0L, null)
                            val next = ++generation
                            preparing = true
                            round = scope.launch {
                                prepare(
                                    next, queue,
                                    snapshot.copy(positionMs = 0L, playing = true),
                                )
                            }
                        }
                    }
                    snapshot.canNext -> {
                        completedGeneration = current
                        host.control("together.next", null, null)
                    }
                    snapshot.repeatMode == 2 -> {
                        // Repeat-all at queue tail wraps to the first track.
                        completedGeneration = current
                        val queue = host.queueSnapshot()
                        if (queue.isNotEmpty()) {
                            val next = ++generation
                            preparing = true
                            round = scope.launch {
                                prepare(
                                    next, queue,
                                    snapshot.copy(index = 0, positionMs = 0L, playing = true),
                                )
                            }
                        }
                    }
                }
            }
            ending = null
        }
        ending?.start()
    } }
}

private const val RELAY_RENEW_MIN_INTERVAL_MS = 20_000L
