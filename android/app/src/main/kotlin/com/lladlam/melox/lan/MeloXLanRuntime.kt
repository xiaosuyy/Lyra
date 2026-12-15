@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.lladlam.melox.lan

import android.content.Context
import androidx.media3.common.util.UnstableApi
import android.util.Log
import java.util.concurrent.CopyOnWriteArraySet
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Process-wide LAN hub. The playback service attaches the host implementation
 * and owns the server; UI code only needs this object.
 */
internal object MeloXLanRuntime {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var host: MeloXLanHost? = null
    @Volatile private var prefs: MeloXLanPreferences? = null
    @Volatile private var server: MeloXLanServer? = null
    @Volatile private var castSender: MeloXLanCastSender? = null
    @Volatile private var castClient: MeloXLanClient? = null
    @Volatile private var hostTogetherClient: MeloXLanClient? = null
    @Volatile private var hostTogetherJob: kotlinx.coroutines.Job? = null
    @Volatile private var audioProxy: MeloXLanAudioProxy? = null
    @Volatile private var activeRelayToken: String? = null

    private val serverListeners = CopyOnWriteArraySet<(Boolean) -> Unit>()
    internal var guestTogether by mutableStateOf(false)
        private set

    /** A sensitive inbound action awaiting on-device confirmation. */
    internal data class PendingConfirmation(
        val request: MeloXLanSensitiveRequest,
        val decision: kotlinx.coroutines.CompletableDeferred<Boolean>,
    )

    /**
     * Raw pending confirmation, regardless of whether the dialog arbiter
     * currently lets it show. MeloXApp mirrors this into the arbiter.
     */
    internal var rawPendingConfirmation by mutableStateOf<PendingConfirmation?>(null)
        private set

    /**
     * Display gate driven by MeloXApp's dialog arbiter: false while a
     * higher-priority dialog (legal consent, forced update, account
     * change) is pending, or while the app UI is not composed. Defaults
     * closed so a request arriving before first composition (or before
     * legal consent) waits instead of showing ungated.
     */
    internal var confirmationGateOpen by mutableStateOf(false)

    /**
     * What the confirmation dialog (MeloXLanOutputPanel) reads: the pending
     * request only while the arbiter says LAN is topmost. While gated off
     * the request stays queued in [rawPendingConfirmation] and the server
     * pauses its confirmation deadline (see MeloXLanServer).
     */
    internal val pendingConfirmation: PendingConfirmation?
        get() = if (confirmationGateOpen) rawPendingConfirmation else null

    /** True while the confirmation deadline must not burn down. */
    internal val confirmationDeadlinePaused: Boolean
        get() = !confirmationGateOpen

    private val confirmationMutex = kotlinx.coroutines.sync.Mutex()

    /** Last cast failure, surfaced in the output panel instead of silence. */
    internal var castError by mutableStateOf<String?>(null)
        private set

    // Cast receiver liveness registry. The receiver reports here by
    // default (see MeloXLanCastReceiver), so death detection works even
    // though the playback host constructs it without a callback.
    @Volatile private var receiverActive = false
    @Volatile private var receiverError: String? = null
    @Volatile private var receiverGeneration = 0L

    internal fun onCastReceiverEvent(event: String) {
        when {
            event == "cast_receiver_connected" -> {
                receiverActive = true
                receiverError = null
            }
            event.startsWith("cast_receiver_error:") -> {
                receiverError = event.removePrefix("cast_receiver_error:")
                receiverActive = false
            }
            event == "cast_receiver_stopped" -> {
                receiverActive = false
            }
            // cast_bad_token: receiver still waiting for the real sender.
        }
    }

    /** Called by the server when a cast session starts/stops locally. */
    internal fun noteCastReceiverStarted() {
        receiverGeneration++
        receiverActive = true
        receiverError = null
    }

    internal fun noteCastReceiverStopped() {
        receiverActive = false
        receiverError = null
    }

    internal fun castReceiverActive(): Boolean = receiverActive
    internal fun castReceiverError(): String? = receiverError

    /**
     * Together position-pollution guard for the playback engine: while a
     * Together session (guest or host) is live, peer-driven position
     * must not be persisted into the local archive/history. The engine
     * checks this before writing resume position / play records.
     */
    internal val togetherPositionGuardActive: Boolean
        get() = guestTogether || MeloXLanTogetherCoordinator.active

    @Volatile private var lastPeerPositionAtMs = 0L

    internal fun notePeerPositionApplied() {
        lastPeerPositionAtMs = System.currentTimeMillis()
    }

    /** True shortly after a peer position was applied locally. */
    internal fun peerPositionRecentlyApplied(windowMs: Long = 5_000L): Boolean =
        System.currentTimeMillis() - lastPeerPositionAtMs in 0..windowMs

    internal suspend fun confirmSensitive(request: MeloXLanSensitiveRequest): Boolean {
        // Serialize prompts; the server applies its own 30s timeout.
        return confirmationMutex.withLock {
            val pending = PendingConfirmation(
                request,
                kotlinx.coroutines.CompletableDeferred(),
            )
            rawPendingConfirmation = pending
            try {
                pending.decision.await()
            } finally {
                if (rawPendingConfirmation === pending) rawPendingConfirmation = null
            }
        }
    }

    internal fun resolveConfirmation(approved: Boolean) {
        // Resolve the raw request even if the gate just closed (e.g. a
        // higher dialog appeared in the same frame as the tap).
        rawPendingConfirmation?.decision?.complete(approved)
    }

    fun attach(context: Context, host: MeloXLanHost) {
        if (this.host === host && prefs != null) return
        detach()
        val app = context.applicationContext
        val identity = MeloXLanPreferences(app)
        this.host = host
        prefs = identity
        cleanLegacyCacheKeysOnce(app, identity)
        if (!identity.enabled || !MeloXLanPermissions.has(app)) return
        startServer(host, identity)
    }

    private fun startServer(host: MeloXLanHost, identity: MeloXLanPreferences) {
        if (server != null) return
        val candidate = MeloXLanServer(
            host = host,
            identity = identity,
            scope = scope,
            onTogetherEvent = { event -> handleTogetherEvent(event) },
            onTogetherChanged = { guestTogether = it },
            confirmSensitive = { request -> confirmSensitive(request) },
        )
        if (candidate.start() < 0) {
            // Binding failed: never keep the dead server around, otherwise the
            // runtime would never retry even after the port conflict is gone.
            candidate.stop()
            return
        }
        server = candidate
    }

    fun ensureStarted(context: Context) {
        val h = host ?: return
        val identity = prefs ?: MeloXLanPreferences(context.applicationContext).also { prefs = it }
        if (!identity.enabled || !MeloXLanPermissions.has(context)) return
        startServer(h, identity)
    }

    /**
     * One-time migration: delete cache entries stored under legacy
     * plaintext keys (bare URI / v2 URL-encoded URI, which embedded
     * signed URLs and relay tokens). Current keys are v3 hashed.
     */
    @OptIn(UnstableApi::class)
    private fun cleanLegacyCacheKeysOnce(context: Context, identity: MeloXLanPreferences) {
        if (identity.legacyCacheKeysCleaned) return
        scope.launch {
            runCatching {
                val cache = com.lladlam.melox.playback.MeloXMediaCache.get(context)
                val legacy = cache.keys.filter { key ->
                    !key.startsWith("v3|") ||
                        key.contains("melox-lan", ignoreCase = true) ||
                        key.contains("token=", ignoreCase = true)
                }
                legacy.forEach(cache::removeResource)
                if (legacy.isNotEmpty()) {
                    Log.i("MeloXLanRuntime", "Removed ${legacy.size} legacy-keyed cache entries")
                }
                identity.legacyCacheKeysCleaned = true
            }.onFailure { Log.w("MeloXLanRuntime", "Legacy cache-key cleanup failed", it) }
        }
    }

    fun detach(host: MeloXLanHost? = null) {
        if (host != null && this.host !== host) return
        stopCastSender()
        stopHostTogether()
        audioProxy?.stop()
        audioProxy = null
        guestTogether = false
        server?.stop()
        server = null
        prefs = null
        this.host = null
    }

    fun isAvailable(): Boolean = prefs != null && host != null

    /** Actual server state (bound + listening), not just the enabled pref. */
    fun isServerRunning(): Boolean = server != null

    fun isEnabled(context: Context): Boolean =
        (prefs ?: MeloXLanPreferences(context.applicationContext)).enabled

    fun setEnabled(context: Context, enabled: Boolean) {
        val identity = prefs ?: MeloXLanPreferences(context.applicationContext).also { prefs = it }
        identity.enabled = enabled
        if (enabled) {
            host?.let { h ->
                if (MeloXLanPermissions.has(context)) startServer(h, identity)
            }
        } else {
            server?.stop()
            server = null
            stopCastSender()
            // Disabling LAN must also terminate the account-backed audio relay:
            // otherwise a guest keeps receiving host audio for hours.
            revokeActiveRelay()
            audioProxy?.stop()
            audioProxy = null
            hostTogetherJob?.cancel()
            hostTogetherJob = null
            hostTogetherClient?.close()
            hostTogetherClient = null
        }
    }

    fun deviceId(context: Context): String =
        (prefs ?: MeloXLanPreferences(context.applicationContext)).deviceId

    fun deviceName(context: Context): String =
        (prefs ?: MeloXLanPreferences(context.applicationContext)).deviceName

    fun port(context: Context): Int =
        server?.port() ?: (prefs ?: MeloXLanPreferences(context.applicationContext)).port

    fun setPort(context: Context, port: Int): Int {
        val identity = prefs ?: MeloXLanPreferences(context.applicationContext).also { prefs = it }
        val wasRunning = server != null
        if (wasRunning) {
            server?.stop()
            server = null
        }
        identity.port = port
        if (wasRunning) {
            host?.let { h -> if (MeloXLanPermissions.has(context)) startServer(h, identity) }
        }
        return this.port(context)
    }

    fun pin(context: Context): String =
        (prefs ?: MeloXLanPreferences(context.applicationContext)).pin

    /**
     * Rotates the PIN. Live sessions authenticated with the old PIN are
     * dropped; trusted sessions survive unless [revokeTrustedSessions].
     */
    fun regeneratePin(context: Context, revokeTrustedSessions: Boolean = false): String {
        val identity = prefs ?: MeloXLanPreferences(context.applicationContext).also { prefs = it }
        val pin = identity.regeneratePin(revokeTrusted = revokeTrustedSessions)
        // Relay tokens are bearer credentials minted under the old PIN
        // regime: always revoke them (guests renew over their control
        // connection). Live sessions authenticated with the old PIN are
        // dropped; secret-bound trusted sessions survive unless the user
        // also chose to revoke trust.
        audioProxy?.revokeAll()
        activeRelayToken = null
        MeloXLanTogetherCoordinator.onRelayTokensRevoked()
        server?.onPinRotated(revokeTrustedSessions)
        return pin
    }

    fun allowLegacyPinAuth(context: Context): Boolean =
        (prefs ?: MeloXLanPreferences(context.applicationContext)).allowLegacyPinAuth

    fun setAllowLegacyPinAuth(context: Context, allowed: Boolean) {
        (prefs ?: MeloXLanPreferences(context.applicationContext)).allowLegacyPinAuth = allowed
    }

    fun requireSensitiveConfirmation(context: Context): Boolean =
        (prefs ?: MeloXLanPreferences(context.applicationContext)).requireSensitiveConfirmation

    fun setRequireSensitiveConfirmation(context: Context, required: Boolean) {
        (prefs ?: MeloXLanPreferences(context.applicationContext))
            .requireSensitiveConfirmation = required
    }

    fun trustedDevices(context: Context): List<JSONObject> =
        (prefs ?: MeloXLanPreferences(context.applicationContext)).trustedDevices()

    fun recentPeers(context: Context): List<JSONObject> =
        (prefs ?: MeloXLanPreferences(context.applicationContext)).recentPeers()

    fun trustPeer(context: Context, deviceId: String, name: String, platform: String) {
        (prefs ?: MeloXLanPreferences(context.applicationContext))
            .addTrusted(deviceId, name, platform)
        // If the peer is connected now, issue its secret immediately;
        // otherwise it is issued on its next post-PIN identify.
        server?.issueTrustToConnected(deviceId)
    }

    fun removeTrusted(context: Context, deviceId: String) {
        (prefs ?: MeloXLanPreferences(context.applicationContext)).removeTrusted(deviceId)
        server?.downgradeTrust(deviceId)
    }

    suspend fun scan(context: Context, timeoutMs: Long = 1_500L): List<MeloXLanDevice> {
        val identity = prefs ?: MeloXLanPreferences(context.applicationContext).also { prefs = it }
        return MeloXLanDiscovery.scan(identity, timeoutMs)
    }

    fun newClient(
        context: Context,
        device: MeloXLanDevice,
        onEvent: (JSONObject) -> Unit = {},
        onRequest: ((JSONObject) -> JSONObject?)? = null,
        onDisconnected: () -> Unit = {},
    ): MeloXLanClient {
        val identity = prefs ?: MeloXLanPreferences(context.applicationContext).also { prefs = it }
        return MeloXLanClient(device, identity, scope, onEvent, onRequest, onDisconnected)
    }

    fun activeSessionClient(): MeloXLanClient? = hostTogetherClient ?: castClient

    fun isCasting(): Boolean = castSender != null

    fun currentCastFormat(): MeloXLanCastFormat = MeloXCastAudioTap.format

    fun queueSnapshot(): List<MeloXLanTrack> = host?.queueSnapshot().orEmpty()

    fun currentTrack(): MeloXLanTrack? = host?.currentTrack()

    fun snapshot(): MeloXLanPlayback? = host?.snapshot()

    fun hostControl(command: String, positionMs: Long? = null): Boolean =
        host?.control(command, positionMs, null) == true

    suspend fun startCastSender(
        context: Context,
        device: MeloXLanDevice,
        handshake: MeloXLanCastHandshake,
        client: MeloXLanClient?,
    ): Boolean = withContext(Dispatchers.IO) {
        stopCastSender(restoreLocalOutput = false)
        lateinit var sender: MeloXLanCastSender
        sender = MeloXLanCastSender(device, handshake, scope) { reason ->
            if (castSender !== sender) return@MeloXLanCastSender
            val connection = castClient
            castSender = null
            castClient = null
            if (connection != null) {
                if (reason == "format_changed") {
                    scope.launch { MeloXLanSession.resumeCastAfterFormatChange(context.applicationContext, connection) }
                } else {
                    if (reason != null) castError = reason
                    MeloXCastAudioTap.restoreLocalOutput()
                    MeloXLanSession.castStopped(connection)
                    scope.launch { runCatching { connection.stopCast() } }
                }
            }
            if (reason != null) Log.i("MeloXLanRuntime", "Cast stopped: $reason")
        }
        castSender = sender
        castClient = client
        if (!sender.start()) {
            castSender = null
            castClient = null
            if (castError == null) castError = "cast_connect_failed"
            MeloXCastAudioTap.restoreLocalOutput()
            return@withContext false
        }
        castError = null
        MeloXCastAudioTap.muteLocalOutput = true
        true
    }

    fun stopCastSender(notifyRemote: Boolean = true, restoreLocalOutput: Boolean = true) {
        if (restoreLocalOutput) MeloXCastAudioTap.restoreLocalOutput()
        val client = castClient
        castClient = null
        val sender = castSender
        castSender = null
        sender?.stop()
        if (notifyRemote && client != null) {
            scope.launch { runCatching { client.stopCast() } }
        }
    }

    fun beginHostTogether(
        client: MeloXLanClient,
        previewState: () -> JSONObject?,
    ) {
        hostTogetherJob?.cancel()
        hostTogetherClient?.takeUnless { it === client }?.let { old ->
            scope.launch { runCatching { old.stopTogether() } }
        }
        hostTogetherClient = client
        hostTogetherJob = scope.launch {
            while (true) {
                kotlinx.coroutines.delay(1_000L)
                val state = previewState() ?: continue
                val sent = client.sendEvent(
                    JSONObject()
                        .put("type", "event")
                        .put("event", "together.state")
                        .put("state", state),
                )
                if (!sent) {
                    revokeActiveRelay()
                    break
                }
            }
        }
    }

    fun stopHostTogether(notifyRemote: Boolean = true) {
        MeloXLanTogetherCoordinator.stop(notifyRemote)
        hostTogetherJob?.cancel()
        hostTogetherJob = null
        val client = hostTogetherClient
        hostTogetherClient = null
        if (notifyRemote && client != null) scope.launch { runCatching { client.stopTogether() } }
        revokeActiveRelay()
    }

    suspend fun issueRelay(
        context: Context,
        guestAddress: String,
        queue: List<MeloXLanTrack>,
    ): MeloXLanRelay? = withContext(Dispatchers.IO) {
        revokeActiveRelay()
        val proxy = audioProxy ?: MeloXLanAudioProxy(context.applicationContext, scope).also {
            audioProxy = it
        }
        val relay = proxy.issue(guestAddress, queue) ?: return@withContext null
        activeRelayToken = relay.token
        relay
    }

    internal fun playbackHost(): MeloXLanHost? = host
    internal fun onPlaybackUpdated() {
        com.lladlam.melox.dlna.DlnaSession.localTrackChanged(host?.snapshot()?.trackId)
        MeloXLanTogetherCoordinator.changed()
    }
    internal fun onTogetherTrackEnded() { MeloXLanTogetherCoordinator.ended() }
    internal fun onTogetherSeek() { MeloXLanTogetherCoordinator.seek() }
    internal fun onPeerEvent(client: MeloXLanClient, event: JSONObject) {
        MeloXLanTogetherCoordinator.event(client, event)
    }
    internal suspend fun startTogetherSession(context: Context, client: MeloXLanClient, provideAudio: Boolean): Boolean =
        MeloXLanTogetherCoordinator.join(context, client, provideAudio)
    internal suspend fun issuePeerRelay(context: Context, address: String, queue: List<MeloXLanTrack>): MeloXLanRelay? =
        withContext(Dispatchers.IO) {
            val proxy = synchronized(this@MeloXLanRuntime) {
                audioProxy ?: MeloXLanAudioProxy(context.applicationContext, scope).also { audioProxy = it }
            }
            proxy.issue(address, queue)
        }
    internal fun revokePeerRelay(relay: MeloXLanRelay) { audioProxy?.revoke(relay.token) }

    /** Guest side (loader thread): fresh relay token from the Together host. */
    internal fun requestRelayRenewal(): MeloXLanRelay? = server?.requestRelayRenewal()

    /**
     * Host side: a Together guest asked for a fresh relay token after
     * 410/429. Only established Together peers that were given audio
     * relay may renew; see coordinator for rate limiting.
     */
    internal fun renewRelayForPeer(client: MeloXLanClient): MeloXLanRelay? =
        MeloXLanTogetherCoordinator.renewRelay(client) { address, queue ->
            val proxy = audioProxy ?: return@renewRelay null
            proxy.issue(address, queue)
        }

    fun revokeActiveRelay() {
        audioProxy?.revoke(activeRelayToken)
        activeRelayToken = null
    }

    fun sendGuestTogetherControl(context: Context, command: String, positionMs: Long? = null): Boolean {
        if (command !in MELOX_LAN_GUEST_COMMANDS) return false
        return server?.sendTogetherControl(command, positionMs) == true
    }

    fun isHostingTogether(): Boolean = hostTogetherClient != null || MeloXLanTogetherCoordinator.active

    fun isGuestTogether(): Boolean = guestTogether

    fun stopGuestTogether() { server?.stopTogetherSession() }

    fun addServerListener(listener: (Boolean) -> Unit) {
        serverListeners += listener
    }

    fun removeServerListener(listener: (Boolean) -> Unit) {
        serverListeners -= listener
    }

    private fun handleTogetherEvent(event: JSONObject) {
        if (event.optString("event") != "together.state") return
        val state = event.optJSONObject("state") ?: return
        notePeerPositionApplied()
        host?.applyTogetherState(
            positionMs = state.optLong("positionMs", 0L),
            playing = state.optBoolean("playing"),
            index = state.optInt("index", -1),
        )
    }
}
