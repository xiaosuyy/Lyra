package com.lladlam.melox.lan

import com.lladlam.melox.core.music.model.optJsonString

import android.util.Log
import com.lladlam.melox.core.network.readBoundedLine
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "MeloXLanServer"
private const val MAX_LAN_ACTIONS_PER_SECOND = 30
/** PIN failure counts/escalation decay after this long without a failure. */
private const val PIN_FAILURE_DECAY_MS = 30 * 60_000L
/** Server-side confirmation window; senders wait >=35s for gated ops. */
private const val CONFIRM_TIMEOUT_MS = 30_000L
/**
 * Cap on how long the confirmation deadline may stay paused while the
 * prompt is queued behind a higher-priority dialog (legal consent, forced
 * update, account change) or the UI is not composed. Beyond this the
 * request expires as before, so a sender is never held indefinitely and a
 * stale prompt cannot surface minutes later. Senders that give up sooner
 * flip `closed`, which abandons the prompt immediately.
 */
private const val CONFIRM_MAX_PAUSE_MS = 120_000L

/**
 * The playback-related operations a LAN peer may invoke. Implemented by the
 * playback service so the network layer never touches ExoPlayer directly.
 */
internal interface MeloXLanHost {
    fun snapshot(): MeloXLanPlayback
    fun queueSnapshot(): List<MeloXLanTrack>
    fun currentTrack(): MeloXLanTrack?
    suspend fun dlnaSource(): com.lladlam.melox.dlna.DlnaMediaSource? = null
    fun control(command: String, positionMs: Long?, volume: Int?): Boolean
    fun transfer(track: MeloXLanTrack, queue: List<MeloXLanTrack>, positionMs: Long): Boolean
    fun startCast(format: MeloXLanCastFormat): MeloXLanCastHandshake?
    fun stopCast()
    fun startTogether(
        queue: List<MeloXLanTrack>,
        index: Int,
        positionMs: Long,
        playing: Boolean,
        relay: MeloXLanRelay?,
        sameDevice: Boolean = false,
    ): Boolean
    fun stopTogether()
    fun applyTogetherState(positionMs: Long, playing: Boolean, index: Int)
    suspend fun prepareTogetherRound(queue: List<MeloXLanTrack>?, index: Int, positionMs: Long, relay: MeloXLanRelay?, sameDevice: Boolean): Boolean
    fun commitTogetherRound(startAtLocalMs: Long, positionMs: Long, playing: Boolean)
    fun setTogetherBarrier(enabled: Boolean)
    fun correctTogether(positionMs: Long, playing: Boolean, index: Int, late: Boolean, forceSeek: Boolean = false) {
        applyTogetherState(positionMs, playing, index)
    }
    /** Repeat/shuffle state synced from the Together host. Default: ignore. */
    fun applyTogetherMode(repeatMode: Int, shuffle: Boolean) {}
    /**
     * Prepare-ahead for the next Together track without interrupting the
     * current one (e.g. resolver/cache prefetch). Default: unsupported.
     */
    suspend fun prepareTogetherPreload(
        queue: List<MeloXLanTrack>, index: Int, relay: MeloXLanRelay?, sameDevice: Boolean,
    ): Boolean = false
    /** Cast receiver liveness/error for surfacing failures to the sender. */
    fun castReceiverActive(): Boolean = true
    fun castReceiverError(): String? = null
}

internal class MeloXLanServer(
    private val host: MeloXLanHost,
    val identity: MeloXLanPreferences,
    private val scope: CoroutineScope,
    private val onTogetherEvent: ((JSONObject) -> Unit)? = null,
    private val onTogetherChanged: ((Boolean) -> Unit)? = null,
    /**
     * Local confirmation for sensitive actions from untrusted peers.
     * Null (no UI able to ask) fails closed for untrusted peers.
     */
    private val confirmSensitive: (suspend (MeloXLanSensitiveRequest) -> Boolean)? = null,
) {
    @Volatile private var controlPort: Int = identity.port
    @Volatile private var running = false
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var eventJob: Job? = null
    private var discovery: MeloXLanDiscoveryResponder? = null
    private val clients = CopyOnWriteArraySet<Client>()
    private val pendingHandshakes = java.util.concurrent.atomic.AtomicInteger(0)
    // PIN failures/lockouts are keyed by claimed device id + source IP, so
    // one device behind a shared NAT address cannot lock out another, and
    // reconnecting does not reset the budget. A much higher per-IP
    // aggregate cap stops claimed-id rotation from bypassing the lockout.
    private val pinFailures = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val pinLockedUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val pinLockoutLevel = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val ipPinFailures = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val ipPinLockedUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()
    // Last-failure timestamps drive lockout decay: stale failure counts and
    // escalation levels are forgotten instead of punishing a device forever
    // for old typos (see registerPinFailure).
    private val pinFailureAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val ipPinFailureAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** Serializes confirm-gated actions so two prompts never race execution. */
    private val sensitiveMutex = Mutex()
    @Volatile private var castOwner: Client? = null
    @Volatile private var castWasPlaying = false
    private var castMonitor: Job? = null
    @Volatile private var togetherClient: Client? = null
    @Volatile private var togetherQueue: List<MeloXLanTrack> = emptyList()
    @Volatile private var togetherIndex: Int = 0
    @Volatile private var togetherSession = ""
    @Volatile private var togetherGeneration = -1L
    @Volatile private var togetherLate = false
    @Volatile private var togetherCommitted = false
    private var preparation: Job? = null

    fun start(): Int {
        if (running) return controlPort
        running = true
        val socket = bindControlSocket()
        if (socket == null) {
            running = false
            Log.w(TAG, "Unable to bind a LAN control port")
            return -1
        }
        controlPort = socket.localPort
        identity.port = controlPort
        serverSocket = socket
        acceptJob = scope.launch(Dispatchers.IO) { acceptLoop(socket) }
        discovery = MeloXLanDiscoveryResponder(
            identity = identity,
            controlPort = { controlPort },
        ).also { it.start() }
        eventJob = scope.launch {
            while (isActive) {
                delay(200L)
                if (running && clients.isNotEmpty()) broadcastState()
            }
        }
        Log.i(TAG, "LAN server listening on $controlPort")
        return controlPort
    }

    fun stop() {
        running = false
        acceptJob?.cancel()
        acceptJob = null
        eventJob?.cancel()
        eventJob = null
        discovery?.stop()
        discovery = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        clients.toList().forEach { it.close() }
        clients.clear()
        castMonitor?.cancel()
        castMonitor = null
        if (castOwner != null) {
            castOwner = null
            // Receiver must not keep playing after the LAN server stops.
            runCatching { host.stopCast() }
        }
        castWasPlaying = false
        if (togetherClient != null) {
            togetherClient = null
            onTogetherChanged?.invoke(false)
        }
    }

    fun port(): Int = controlPort

    fun hasTogether(): Boolean = togetherClient != null

    fun stopTogetherSession() {
        val client = togetherClient ?: return
        togetherClient = null
        preparation?.cancel()
        togetherSession = ""
        host.stopTogether()
        onTogetherChanged?.invoke(false)
        scope.launch(Dispatchers.IO) {
            client.send(JSONObject().put("type", "event").put("event", "together.stopped"))
        }
    }

    /**
     * PIN was rotated: sessions authenticated with the old PIN are dropped.
     * Trusted sessions survive unless [revokeTrustedSessions] is set.
     */
    fun onPinRotated(revokeTrustedSessions: Boolean) {
        clients.toList()
            .filter { revokeTrustedSessions || !it.trusted }
            .forEach { it.close() }
    }

    /**
     * Guest side: ask the Together host for a fresh relay token/window
     * after the current one expired or exhausted its budget (410/429).
     * Blocks the calling (loader) thread up to [timeoutMs]; null when
     * there is no live Together host or it refuses.
     */
    fun requestRelayRenewal(timeoutMs: Long = 8_000L): MeloXLanRelay? {
        val client = togetherClient ?: return null
        val response = client.sendRequestAndWait(
            JSONObject().put("action", "together.relay.renew"),
            timeoutMs,
        ) ?: return null
        if (!response.optBoolean("ok")) return null
        return MeloXLanRelay.fromJson(response.optJSONObject("relay"))
    }

    /**
     * User just trusted [deviceId] in settings. If that peer is connected
     * right now, issue+bind its secret immediately and push it over the
     * authenticated connection; otherwise issuance happens on its next
     * identify (pendingTrust entry).
     */
    fun issueTrustToConnected(deviceId: String): Boolean {
        val client = clients.firstOrNull {
            it.authorized && it.stableDeviceId == deviceId
        } ?: return false
        val secret = MeloXLanAuth.newTrustSecret()
        identity.bindTrustedSecret(deviceId, client.deviceName, client.platform, secret)
        client.markTrusted()
        return client.send(
            JSONObject()
                .put("type", "event")
                .put("event", "trust.issued")
                .put("trustSecret", secret)
                .put("serverDeviceId", identity.deviceId),
        )
    }

    /** Trust removed in settings: live sessions lose the tier at once. */
    fun downgradeTrust(deviceId: String) {
        clients.filter { it.stableDeviceId == deviceId }.forEach { it.markUntrusted() }
    }

    fun sendTogetherControl(command: String, positionMs: Long?): Boolean {
        if (command !in MELOX_LAN_GUEST_COMMANDS) return false
        val client = togetherClient ?: return false
        scope.launch(Dispatchers.IO) { client.sendRequest(
            JSONObject()
                .put("type", "request")
                .put("action", "control")
                .put("command", command)
                .put("positionMs", positionMs ?: 0L),
        ) }
        return true
    }

    private fun bindControlSocket(): ServerSocket? {
        for (offset in 0..9) {
            val candidate = identity.port + offset
            if (candidate > 65535) break
            val socket = runCatching {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(candidate))
                }
            }.getOrNull()
            if (socket != null) return socket
        }
        return null
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running) {
            val clientSocket = runCatching { socket.accept() }.getOrNull() ?: break
            if (clients.size >= MAX_LAN_CLIENTS || pendingHandshakes.get() >= MAX_PENDING_HANDSHAKES) {
                runCatching { clientSocket.close() }
                continue
            }
            val client = Client(clientSocket)
            pendingHandshakes.incrementAndGet()
            // The handshake runs off the accept thread: a peer that connects and
            // stays silent must not block every other peer from connecting.
            scope.launch(Dispatchers.IO) {
                try {
                    if (!client.handshake()) {
                        client.close()
                        return@launch
                    }
                    if (!running || clients.size >= MAX_LAN_CLIENTS) {
                        client.close()
                        return@launch
                    }
                    clients += client
                    client.startReader()
                    client.send(
                        JSONObject()
                            .put("type", "event")
                            .put("event", "state")
                            .put("state", host.snapshot().toJson()),
                    )
                } finally {
                    pendingHandshakes.decrementAndGet()
                }
            }
        }
    }

    /** Stops the cast receiver and resumes local playback paused for it. */
    private fun stopCastAndResume() {
        castMonitor?.cancel()
        castMonitor = null
        castOwner = null
        host.stopCast()
        MeloXLanRuntime.noteCastReceiverStopped()
        if (running && castWasPlaying) host.control("play", null, null)
        castWasPlaying = false
    }

    /** Surfaces receiver failure/death to the cast owner instead of silence. */
    private fun startCastMonitor(owner: Client) {
        castMonitor?.cancel()
        castMonitor = scope.launch {
            while (running && castOwner === owner) {
                delay(1_000L)
                val error = runCatching { host.castReceiverError() }.getOrNull()
                    ?: MeloXLanRuntime.castReceiverError()
                val active = runCatching { host.castReceiverActive() }.getOrDefault(true) &&
                    MeloXLanRuntime.castReceiverActive()
                if (error != null || !active) {
                    if (castOwner === owner) {
                        owner.send(
                            JSONObject()
                                .put("type", "event")
                                .put("event", "cast.stopped")
                                .put("error", error ?: "cast_receiver_stopped"),
                        )
                        stopCastAndResume()
                    }
                    break
                }
            }
        }
    }

    private fun broadcastState() {
        val state = host.snapshot().toJson()
        // Only PIN-authenticated clients ever receive playback state.
        clients.filter { it.authorized }.forEach { client ->
            client.send(
                JSONObject()
                    .put("type", "event")
                    .put("event", "state")
                    .put("state", state),
            )
        }
        togetherClient?.takeIf { togetherSession.isNotEmpty() }?.let { client ->
            client.send(
                JSONObject()
                    .put("type", "event")
                    .put("event", "together.status")
                    .put("sessionId", togetherSession).put("generation", togetherGeneration)
                    .put("state", state),
            )
        }
    }

    private inner class Client(private val socket: Socket) {
        private val closed = AtomicBoolean(false)
        private val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
        private val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
        var deviceId: String = ""
            private set
        var deviceName: String = ""
            private set
        var platform: String = ""
            private set
        var trusted: Boolean = false
            private set
        /** Stable identity, only learned via post-auth identify. */
        @Volatile var stableDeviceId: String = ""
            private set
        private var identifyNonce: String = ""
        private val pendingResponses =
            java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<JSONObject>>()
        /** True only after the PIN challenge-response succeeded. */
        @Volatile var authorized: Boolean = false
            private set
        var authMethod: String = ""
            private set
        private var remoteAddress: String = ""
        private var serverNonce: String = ""
        // Guarded by synchronized(this): gated actions handle off-reader.
        private var actionWindowStartMs = 0L
        private var actionCount = 0

        fun handshake(): Boolean {
            socket.soTimeout = 10_000
            remoteAddress = runCatching { socket.inetAddress.hostAddress.orEmpty() }.getOrDefault("")
            if (isIpPinLocked(remoteAddress)) {
                sendLocked(pinLockRemainingMs("", remoteAddress))
                close()
                return false
            }
            return try {
                var message = readJson() ?: return false
                var authenticated = false
                var attempts = 0
                var hellos = 0
                var legacyPinWhileDisabled = false
                // Challenge-response: the PIN never crosses the wire. Each
                // attempt gets a fresh server nonce; wrong proofs are
                // counted per claimed-device+IP (see registerPinFailure).
                while (!authenticated && attempts < 10) {
                    when (message.optString("type")) {
                        "hello" -> {
                            if (++hellos > 3) return false
                            val claimedId = message.optString("deviceId")
                            if (claimedId.isBlank()) return false
                            deviceId = claimedId
                            deviceName = message.optString("deviceName").ifBlank { deviceName.ifBlank { "MeloX" } }
                            platform = message.optString("platform").ifBlank { platform }
                            if (isPinLocked(deviceId, remoteAddress)) {
                                sendLocked(pinLockRemainingMs(deviceId, remoteAddress))
                                close()
                                return false
                            }
                            val legacyPin = message.optString("pin")
                            if (legacyPin.isNotEmpty() && identity.allowLegacyPinAuth) {
                                // LEGACY FALLBACK (opt-in only): old peers
                                // send the raw PIN. Marked in auth_ok.
                                attempts++
                                if (MessageDigest.isEqual(
                                        legacyPin.toByteArray(Charsets.UTF_8),
                                        identity.pin.toByteArray(Charsets.UTF_8),
                                    )
                                ) {
                                    authenticated = true
                                    authMethod = MeloXLanAuth.METHOD_LEGACY_PIN
                                    Log.w(TAG, "LAN peer authenticated via legacy raw PIN")
                                } else {
                                    if (!registerPinFailure(deviceId, remoteAddress)) {
                                        sendLocked(pinLockRemainingMs(deviceId, remoteAddress))
                                        close()
                                        return false
                                    }
                                    sendAuthRequired()
                                    message = readJson() ?: return false
                                }
                            } else {
                                // A raw PIN supplied while legacy is disabled
                                // is not verified (no oracle); challenge instead.
                                // The hint lets the peer UI tell its user to
                                // enable the legacy-compat toggle.
                                if (legacyPin.isNotEmpty()) legacyPinWhileDisabled = true
                                sendAuthRequired(legacyHint = legacyPinWhileDisabled)
                                message = readJson() ?: return false
                            }
                        }
                        "auth" -> {
                            attempts++
                            val claimedId = message.optString("deviceId")
                            if (deviceId.isBlank() || (claimedId.isNotEmpty() && claimedId != deviceId)) {
                                return false
                            }
                            if (isPinLocked(deviceId, remoteAddress)) {
                                sendLocked(pinLockRemainingMs(deviceId, remoteAddress))
                                close()
                                return false
                            }
                            val proof = message.optString("proof")
                            val clientNonce = message.optString("clientNonce")
                            if (serverNonce.isNotBlank() && MeloXLanAuth.verify(
                                    pin = identity.pin,
                                    serverNonce = serverNonce,
                                    clientNonce = clientNonce,
                                    deviceId = deviceId,
                                    presentedProof = proof,
                                )
                            ) {
                                authenticated = true
                                authMethod = MeloXLanAuth.METHOD_HMAC
                            } else {
                                if (!registerPinFailure(deviceId, remoteAddress)) {
                                    sendLocked(pinLockRemainingMs(deviceId, remoteAddress))
                                    close()
                                    return false
                                }
                                sendAuthRequired()
                                message = readJson() ?: return false
                            }
                        }
                        else -> return false
                    }
                }
                if (!authenticated) {
                    send(JSONObject().put("type", "auth_failed").put("reason", "pin"))
                    close()
                    return false
                }
                pinFailures.remove(lockKey(deviceId, remoteAddress))
                pinLockoutLevel.remove(lockKey(deviceId, remoteAddress))
                pinFailureAt.remove(lockKey(deviceId, remoteAddress))
                // The hello id is ephemeral and self-reported: it grants
                // nothing. Trusted tier is decided by the post-auth
                // identify step, which must present an HMAC proof of the
                // per-device secret this device issued at trust time.
                trusted = false
                authorized = true
                identifyNonce = MeloXLanAuth.newNonce()
                send(
                    JSONObject()
                        .put("type", "auth_ok")
                        .put("trusted", trusted)
                        .put("authMethod", authMethod)
                        .put("pinEpoch", identity.pinEpoch)
                        .put("deviceId", identity.deviceId)
                        .put("deviceName", identity.deviceName)
                        .put("platform", "android")
                        .put("identifyNonce", identifyNonce)
                        .put("capabilities", JSONArray(listOf("control", "cast", "transfer", "together", MELOX_LAN_BARRIER, "together_preload_v1", "trust_secret_v1", "relay_renew_v1", "cast_heartbeat_v1")))
                        .put("port", controlPort),
                )
                socket.soTimeout = 0
                true
            } catch (error: Exception) {
                Log.w(TAG, "LAN handshake failed", error)
                close()
                false
            }
        }

        private fun sendAuthRequired(legacyHint: Boolean = false) {
            serverNonce = MeloXLanAuth.newNonce()
            send(
                JSONObject()
                    .put("type", "auth_challenge")
                    .put("pinRequired", true)
                    .put("authMethod", MeloXLanAuth.METHOD_HMAC)
                    .put("serverNonce", serverNonce)
                    .apply { if (legacyHint) put("legacyHint", "enable_legacy_compat") }
                    .put("pinEpoch", identity.pinEpoch)
                    .put(
                        "attemptsLeft",
                        (PIN_FAILURE_LIMIT - (pinFailures[lockKey(deviceId, remoteAddress)] ?: 0))
                            .coerceAtLeast(0),
                    ),
            )
        }

        private fun sendLocked(retryAfterMs: Long) {
            send(
                JSONObject().put("type", "auth_failed").put("reason", "locked")
                    .put("retryAfterMs", retryAfterMs),
            )
        }

        private fun lockKey(deviceId: String, remoteAddress: String): String =
            "$deviceId|$remoteAddress"

        private fun isIpPinLocked(remoteAddress: String): Boolean =
            (ipPinLockedUntil[remoteAddress] ?: 0L) > System.currentTimeMillis()

        private fun isPinLocked(deviceId: String, remoteAddress: String): Boolean =
            isIpPinLocked(remoteAddress) ||
                (pinLockedUntil[lockKey(deviceId, remoteAddress)] ?: 0L) > System.currentTimeMillis()

        private fun pinLockRemainingMs(deviceId: String, remoteAddress: String): Long {
            val until = maxOf(
                pinLockedUntil[lockKey(deviceId, remoteAddress)] ?: 0L,
                ipPinLockedUntil[remoteAddress] ?: 0L,
            )
            return (until - System.currentTimeMillis()).coerceAtLeast(0L)
        }

        /**
         * Counts one wrong PIN for claimed-device+IP; false once it locks.
         * A higher per-IP aggregate cap prevents claimed-id rotation from
         * resetting the budget entirely.
         */
        private fun registerPinFailure(deviceId: String, remoteAddress: String): Boolean {
            val key = lockKey(deviceId, remoteAddress)
            val nowMs = System.currentTimeMillis()
            // Decay: failures older than the window no longer count, and
            // the escalation level resets with them. Without this, four
            // typos months apart plus one today would lock the device.
            if (nowMs - (pinFailureAt[key] ?: 0L) > PIN_FAILURE_DECAY_MS) {
                pinFailures.remove(key)
                pinLockoutLevel.remove(key)
            }
            if (nowMs - (ipPinFailureAt[remoteAddress] ?: 0L) > PIN_FAILURE_DECAY_MS) {
                ipPinFailures.remove(remoteAddress)
            }
            pinFailureAt[key] = nowMs
            ipPinFailureAt[remoteAddress] = nowMs
            val failures = pinFailures.merge(key, 1, Int::plus) ?: 1
            val ipFailures = ipPinFailures.merge(remoteAddress, 1, Int::plus) ?: 1
            var locked = false
            if (failures >= PIN_FAILURE_LIMIT) {
                val level = (pinLockoutLevel.merge(key, 1, Int::plus) ?: 1).coerceAtMost(4)
                val lockoutMs = minOf(PIN_LOCKOUT_MS shl (level - 1), PIN_LOCKOUT_MAX_MS)
                pinLockedUntil[key] = System.currentTimeMillis() + lockoutMs
                pinFailures.remove(key)
                locked = true
            }
            if (ipFailures >= PIN_FAILURE_LIMIT * 5) {
                ipPinLockedUntil[remoteAddress] = System.currentTimeMillis() + PIN_LOCKOUT_MS
                ipPinFailures.remove(remoteAddress)
                locked = true
            }
            return !locked
        }

        private fun sameDevice(): Boolean =
            socket.inetAddress.isLoopbackAddress || socket.inetAddress == socket.localAddress

        /**
         * Trusted tier (or same-device, or user-disabled confirmation)
         * proceeds; untrusted peers need explicit on-device confirmation.
         * No confirmation UI available fails closed.
         */
        suspend fun confirmSensitiveAction(action: String, detail: String = ""): Boolean {
            if (closed.get()) return false
            if (trusted || sameDevice() || !identity.requireSensitiveConfirmation) return true
            val handler = confirmSensitive ?: return false
            // Sensitive handling runs off the reader coroutine (see
            // startReader), so a sender that disconnects while the prompt
            // is up flips [closed] and the action is abandoned instead of
            // executing as an orphan after the sender already gave up.
            val decision = kotlinx.coroutines.CompletableDeferred<Boolean>()
            val prompt = scope.launch {
                val approved = runCatching {
                    handler(
                        MeloXLanSensitiveRequest(
                            action = action,
                            deviceId = stableDeviceId.ifBlank { deviceId },
                            deviceName = deviceName,
                            trusted = trusted,
                            detail = detail,
                            identified = stableDeviceId.isNotBlank(),
                        ),
                    )
                }.getOrDefault(false)
                decision.complete(approved)
            }
            // Deadline accounting instead of a plain withTimeoutOrNull:
            // while the dialog arbiter queues this prompt behind a
            // higher-priority dialog (or the UI is not composed), the
            // 30s window pauses instead of silently expiring unseen
            // underneath. Paused time is capped (CONFIRM_MAX_PAUSE_MS).
            var approved = false
            var remainingMs = CONFIRM_TIMEOUT_MS
            var pausedMs = 0L
            var lastTickMs = System.currentTimeMillis()
            while (!decision.isCompleted) {
                if (closed.get()) break
                delay(200L)
                val nowMs = System.currentTimeMillis()
                val elapsedMs = (nowMs - lastTickMs).coerceAtLeast(0L)
                lastTickMs = nowMs
                if (MeloXLanRuntime.confirmationDeadlinePaused) {
                    pausedMs += elapsedMs
                    if (pausedMs >= CONFIRM_MAX_PAUSE_MS) break
                } else {
                    remainingMs -= elapsedMs
                    if (remainingMs <= 0L) break
                }
            }
            if (decision.isCompleted && !closed.get()) {
                approved = decision.await()
            }
            if (!approved) prompt.cancel()
            // Final gate: never execute for a sender that already left.
            return approved && !closed.get()
        }

        fun markTrusted() { trusted = true }
        fun markUntrusted() { trusted = false }

        fun startReader() {
            scope.launch(Dispatchers.IO) {
                try {
                    while (running && !closed.get()) {
                        val request = readJson() ?: break
                        when (request.optString("type")) {
                            "event" -> {
                                if (togetherClient === this@Client) handleTogetherEvent(request)
                            }
                            "response" -> {
                                pendingResponses.remove(request.optString("id"))
                                    ?.complete(request)
                            }
                            else -> {
                                // Confirm-gated actions run off the reader
                                // so disconnects are still observed while a
                                // prompt is pending; the mutex keeps gated
                                // execution serialized across clients.
                                if (request.optString("action") in CONFIRM_GATED_ACTIONS) {
                                    scope.launch(Dispatchers.IO) {
                                        sensitiveMutex.withLock { handle(request) }
                                    }
                                } else {
                                    handle(request)
                                }
                            }
                        }
                    }
                } catch (_: SocketTimeoutException) {
                    // Read timeout is only used during handshake.
                } catch (error: Exception) {
                    Log.w(TAG, "LAN client disconnected", error)
                } finally {
                    close()
                }
            }
        }

        private suspend fun handle(request: JSONObject) {
            val id = request.optString("id")
            val type = request.optString("type")
            if (type == "response") return
            if (type != "request") return
            fun respond(builder: JSONObject.() -> Unit) {
                val response = JSONObject().put("type", "response").put("id", id).apply(builder)
                send(response)
            }
            // Gated actions handle off-reader; keep the window counters atomic.
            val rateLimited = synchronized(this) {
                val nowMs = System.currentTimeMillis()
                if (nowMs - actionWindowStartMs >= 1_000L) {
                    actionWindowStartMs = nowMs
                    actionCount = 0
                }
                ++actionCount > MAX_LAN_ACTIONS_PER_SECOND
            }
            if (rateLimited) {
                respond { put("ok", false).put("error", "rate_limited") }
                return
            }
            when (val action = request.optString("action")) {
                "identify" -> {
                    // Post-auth identity + trusted-tier proof. The stable
                    // id and real device name are only revealed here, after
                    // the PIN proof, never in discovery/hello.
                    val claimedStableId = request.optString("stableDeviceId")
                    if (claimedStableId.isBlank()) {
                        respond { put("ok", false).put("error", "invalid_identity") }
                        return
                    }
                    stableDeviceId = claimedStableId
                    deviceName = request.optString("deviceName").ifBlank { deviceName }
                    platform = request.optString("platform").ifBlank { platform }
                    identity.rememberPeer(
                        deviceId = stableDeviceId,
                        name = deviceName,
                        platform = platform,
                        address = remoteAddress,
                    )
                    val entry = identity.trustedEntry(stableDeviceId)
                    val boundSecret = entry?.optString("secret").orEmpty()
                    var issuedSecret: String? = null
                    trusted = when {
                        boundSecret.isNotBlank() -> MeloXLanAuth.verifyTrustProof(
                            secret = boundSecret,
                            serverNonce = identifyNonce,
                            deviceId = stableDeviceId,
                            serverDeviceId = identity.deviceId,
                            presentedProof = request.optString("trustProof"),
                        )
                        entry?.optBoolean("pendingTrust") == true -> {
                            // User trusted this device in settings; issue
                            // its per-device secret now (PIN already proven
                            // on this connection) and bind it.
                            val secret = MeloXLanAuth.newTrustSecret()
                            issuedSecret = secret
                            identity.bindTrustedSecret(
                                stableDeviceId, deviceName, platform, secret,
                            )
                            true
                        }
                        else -> false
                    }
                    // One nonce, one identify: proofs cannot be replayed.
                    identifyNonce = MeloXLanAuth.newNonce()
                    val legacyTrusted = entry != null && boundSecret.isBlank() &&
                        entry.optBoolean("pendingTrust") != true
                    respond {
                        put("ok", true)
                        put("trusted", trusted)
                        put("identifyNonce", identifyNonce)
                        if (legacyTrusted) put("trustNeedsReconfirm", true)
                        issuedSecret?.let {
                            put("trustSecret", it)
                            put("serverDeviceId", identity.deviceId)
                        }
                    }
                }
                "state" -> respond {
                    put("ok", true)
                    put("state", host.snapshot().toJson())
                }
                "control" -> {
                    val command = request.optString("command")
                    if (command !in MELOX_LAN_CONTROL_COMMANDS) {
                        respond { put("ok", false).put("error", "command_not_allowed") }
                        return
                    }
                    val ok = host.control(
                        command = command,
                        positionMs = request.optLong("positionMs", -1L).takeIf { it >= 0L },
                        volume = request.optInt("volume", -1).takeIf { it in 0..100 },
                    )
                    respond { put("ok", ok) }
                    if (ok) broadcastState()
                }
                "transfer" -> {
                    // Force queue change: trusted tier or local confirmation.
                    if (!confirmSensitiveAction("transfer")) {
                        respond { put("ok", false).put("error", "confirmation_denied") }
                        return
                    }
                    val track = MeloXLanTrack.fromJson(request.optJSONObject("track"))
                    if ((request.optJSONArray("queue")?.length() ?: 0) > MAX_LAN_QUEUE_TRACKS) {
                        respond { put("ok", false).put("error", "queue_too_large") }
                    } else if (track == null) {
                        respond { put("ok", false).put("error", "invalid_track") }
                    } else {
                        val ok = host.transfer(
                            track = track,
                            queue = MeloXLanTrack.fromJsonArray(request.optJSONArray("queue")),
                            positionMs = request.optLong("positionMs", 0L).coerceAtLeast(0L),
                        )
                        respond { put("ok", ok).apply { if (!ok) put("error", "unsupported_track") } }
                        if (ok) broadcastState()
                    }
                }
                "cast.start" -> {
                    if (castOwner != null && castOwner !== this) {
                        respond { put("ok", false).put("error", "cast_busy") }
                        return
                    }
                    // Cast receive: trusted tier or local confirmation.
                    if (!confirmSensitiveAction("cast.start")) {
                        respond { put("ok", false).put("error", "confirmation_denied") }
                        return
                    }
                    castWasPlaying = host.snapshot().playing
                    val handshake = host.startCast(
                        MeloXLanCastFormat.fromJson(request.optJSONObject("format")),
                    )
                    if (handshake == null) {
                        respond { put("ok", false).put("error", "cast_unavailable") }
                    } else {
                        castOwner = this
                        MeloXLanRuntime.noteCastReceiverStarted()
                        respond {
                            put("ok", true)
                            put("castPort", handshake.port)
                            put("castToken", handshake.token)
                            put("castHeartbeat", true)
                            put("format", handshake.format.toJson())
                        }
                        host.control("pause", null, null)
                        // Cast port/token details go to the owner only.
                        send(
                            JSONObject()
                                .put("type", "event")
                                .put("event", "cast.started")
                                .put("port", handshake.port)
                                .put("format", handshake.format.toJson()),
                        )
                        startCastMonitor(this)
                    }
                }
                "cast.stop" -> {
                    // Strict owner check: no owner means nobody may stop it
                    // over LAN (a locally-started receiver is local-only).
                    if (castOwner !== this) {
                        respond { put("ok", false).put("error", "not_owner") }
                        return
                    }
                    stopCastAndResume()
                    respond { put("ok", true) }
                    send(JSONObject().put("type", "event").put("event", "cast.stopped"))
                }
                "together.start" -> {
                    if (togetherClient != null && togetherClient !== this) {
                        respond { put("ok", false).put("error", "together_busy") }
                        return
                    }
                    // Together join (incl. feeding a relay): trusted tier
                    // or local confirmation.
                    val relay = MeloXLanRelay.fromJson(request.optJSONObject("relay"))
                    if (!confirmSensitiveAction("together.start", if (relay != null) "relay" else "")) {
                        respond { put("ok", false).put("error", "confirmation_denied") }
                        return
                    }
                    preparation?.cancel()
                    togetherSession = ""
                    togetherGeneration = -1L
                    togetherCommitted = false
                    val queue = MeloXLanTrack.fromJsonArray(request.optJSONArray("queue"))
                    val index = request.optInt("index", 0)
                    val position = request.optLong("positionMs", 0L).coerceAtLeast(0L)
                    val ok = host.startTogether(
                        queue = queue,
                        index = index,
                        positionMs = position,
                        // Missing play state defaults to paused, never playing.
                        playing = request.optBoolean("playing", false),
                        relay = relay,
                        sameDevice = sameDevice(),
                    )
                    if (ok) {
                        togetherClient = this
                        togetherQueue = queue
                        togetherIndex = index
                        onTogetherChanged?.invoke(true)
                    }
                    respond {
                        put("ok", ok)
                        put("hostAddress", localIpv4Address().orEmpty())
                        put("hostPort", controlPort)
                        put("state", host.snapshot().toJson())
                    }
                    if (ok) broadcastState()
                }
                "together.prepare" -> {
                    val session = request.optString("sessionId")
                    val generation = request.optLong("generation", -1L)
                    val queue = MeloXLanTrack.fromJsonArray(request.optJSONArray("queue"))
                    if ((togetherClient != null && togetherClient !== this) ||
                        session.isBlank() || generation < 0L || queue.isEmpty() ||
                        (session == togetherSession && generation <= togetherGeneration)) {
                        respond { put("ok", false).put("error", "stale_or_invalid_round") }
                        return
                    }
                    // First prepare of a session is a Together join; later
                    // rounds from the established owner need no re-confirm.
                    if (togetherClient !== this) {
                        val relay = MeloXLanRelay.fromJson(request.optJSONObject("relay"))
                        if (!confirmSensitiveAction("together.start", if (relay != null) "relay" else "")) {
                            respond { put("ok", false).put("error", "confirmation_denied") }
                            return
                        }
                    }
                    preparation?.cancel()
                    togetherSession = session
                    togetherGeneration = generation
                    togetherCommitted = false
                    togetherLate = false
                    togetherClient = this
                    togetherQueue = queue
                    togetherIndex = request.optInt("index", 0)
                    onTogetherChanged?.invoke(true)
                    preparation = scope.launch {
                        val ok = host.prepareTogetherRound(queue, togetherIndex, request.optLong("positionMs", 0L),
                            MeloXLanRelay.fromJson(request.optJSONObject("relay")),
                            sameDevice())
                        if (togetherSession == session && togetherGeneration == generation && togetherClient === this@Client) {
                            respond { put("ok", ok).put("sessionId", session).put("generation", generation) }
                        }
                    }
                }
                "together.preload" -> {
                    // Prepare-ahead: only the established Together owner,
                    // never switches the guest's current track.
                    if (togetherClient !== this) {
                        respond { put("ok", false).put("error", "not_owner") }
                        return
                    }
                    val queue = MeloXLanTrack.fromJsonArray(request.optJSONArray("queue"))
                    val preloadIndex = request.optInt("index", 0)
                    val preloadRelay = MeloXLanRelay.fromJson(request.optJSONObject("relay"))
                    var ok = queue.isNotEmpty() && host.prepareTogetherPreload(
                        queue = queue,
                        index = preloadIndex,
                        relay = preloadRelay,
                        sameDevice = sameDevice(),
                    )
                    if (!ok && preloadRelay != null) {
                        // LAN-side prepare-ahead: fetch and hold the next
                        // track's relay prefix so the round barrier only
                        // waits for the tail, not a cold resolve+connect.
                        // Non-NetEase / non-numeric tracks are not
                        // relayable and honestly report not-prepared.
                        val next = queue.getOrNull(preloadIndex)
                        val songId = next?.takeIf {
                            it.source.equals("netease", ignoreCase = true)
                        }?.id?.toLongOrNull()?.takeIf { it > 0L }
                        ok = songId != null && MeloXLanRelayPrefixCache.preload(
                            preloadRelay, songId,
                        )
                    }
                    respond { put("ok", ok) }
                }
                "together.stop" -> {
                    // Strict owner check: no owner means a remote peer may
                    // not stop a locally hosted session.
                    if (togetherClient !== this) {
                        respond { put("ok", false).put("error", "not_owner") }
                        return
                    }
                    if (togetherClient === this) {
                        preparation?.cancel()
                        togetherSession = ""
                        host.stopTogether()
                        togetherClient = null
                        onTogetherChanged?.invoke(false)
                    }
                    respond { put("ok", true) }
                    broadcastState()
                }
                "ping" -> respond {
                    put("ok", true)
                    put("t0", request.optLong("t0", 0L))
                    put("serverTimeMs", System.currentTimeMillis())
                }
                else -> respond { put("ok", false).put("error", "unknown_action:$action") }
            }
        }

        private fun handleTogetherEvent(event: JSONObject) {
            if (togetherSession.isNotEmpty()) {
                if (event.optString("sessionId") != togetherSession || event.optLong("generation") != togetherGeneration) return
                when (event.optString("event")) {
                    "together.commit" -> {
                        togetherLate = event.optBoolean("late")
                        togetherCommitted = true
                        host.applyTogetherMode(
                            event.optInt("repeatMode", 0).coerceIn(0, 2),
                            event.optBoolean("shuffle"),
                        )
                        MeloXLanRuntime.notePeerPositionApplied()
                        host.commitTogetherRound(event.optLong("startAtMs") - event.optLong("clockOffsetMs"),
                            event.optLong("positionMs"), event.optBoolean("playing"))
                    }
                    "together.state" -> {
                        if (!togetherCommitted) return
                        val state = event.optJSONObject("state") ?: event
                        val playing = state.optBoolean("playing")
                        val target = togetherTargetPosition(state.optLong("positionMs"), playing && state.optBoolean("ready", true),
                            state.optLong("serverTimeMs", event.optLong("serverTimeMs")), System.currentTimeMillis(), event.optLong("clockOffsetMs"))
                        host.applyTogetherMode(
                            state.optInt("repeatMode", event.optInt("repeatMode", 0)).coerceIn(0, 2),
                            state.optBoolean("shuffle", event.optBoolean("shuffle")),
                        )
                        MeloXLanRuntime.notePeerPositionApplied()
                        host.correctTogether(target, playing, state.optInt("index"), togetherLate && !event.optBoolean("seek"), event.optBoolean("seek"))
                    }
                }
            } else {
                // v1 peers shipped both nested and flat state envelopes.
                val state = event.optJSONObject("state") ?: event
                onTogetherEvent?.invoke(JSONObject().put("event", event.optString("event")).put("state", state))
            }
        }

        fun sendRequest(value: JSONObject): String? {
            val id = value.optJsonString("id") ?: java.util.UUID.randomUUID().toString()
            value.put("id", id).put("type", "request")
            return if (send(value)) id else null
        }

        /** Blocking request/response for loader threads (relay renewal). */
        fun sendRequestAndWait(value: JSONObject, timeoutMs: Long): JSONObject? {
            if (closed.get()) return null
            val id = java.util.UUID.randomUUID().toString()
            val deferred = kotlinx.coroutines.CompletableDeferred<JSONObject>()
            pendingResponses[id] = deferred
            value.put("id", id).put("type", "request")
            if (!send(value)) {
                pendingResponses.remove(id)
                return null
            }
            return kotlinx.coroutines.runBlocking {
                withTimeoutOrNull(timeoutMs) { deferred.await() }
            }.also { pendingResponses.remove(id) }
        }

        fun send(value: JSONObject): Boolean = synchronized(writer) {
            if (closed.get()) return false
            runCatching {
                writer.write(value.toString())
                writer.write("\n")
                writer.flush()
                true
            }.getOrDefault(false)
        }

        private fun readJson(): JSONObject? {
            val line = runCatching { reader.readBoundedLine(MELOX_LAN_MAX_MESSAGE_BYTES) }.getOrNull() ?: return null
            if (line.length > MELOX_LAN_MAX_MESSAGE_BYTES) return null
            return runCatching { JSONObject(line) }.getOrNull()
        }

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            pendingResponses.values.forEach { it.cancel() }
            pendingResponses.clear()
            clients.remove(this)
            authorized = false
            if (castOwner === this) {
                // Owner vanished: receiver must not keep playing unattended.
                stopCastAndResume()
                clients.filter { it.authorized }.forEach {
                    it.send(JSONObject().put("type", "event").put("event", "cast.stopped"))
                }
            }
            if (togetherClient === this) {
                preparation?.cancel()
                togetherSession = ""
                togetherClient = null
                host.stopTogether()
                onTogetherChanged?.invoke(false)
            }
            runCatching { socket.close() }
        }
    }
}

/** Actions that may wait on local confirmation; handled off the reader. */
private val CONFIRM_GATED_ACTIONS = setOf(
    "transfer", "cast.start", "together.start", "together.prepare",
    // Preload may fetch a relay prefix (network IO): keep it off the
    // reader so state/commit events are not delayed behind it.
    "together.preload",
)
