package com.lladlam.melox.lan

import android.util.Log
import com.lladlam.melox.core.network.readBoundedLine
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "MeloXLanClient"

internal enum class MeloXLanConnectResult { Connected, PinRequired, Failed }

/**
 * A single authenticated control connection. Requests can be sent in both
 * directions: the client normally sends control requests, while a Together
 * guest may receive them on the same socket and answer on its own player.
 */
internal class MeloXLanClient(
    val device: MeloXLanDevice,
    private val identity: MeloXLanPreferences,
    private val scope: CoroutineScope,
    private val onEvent: (JSONObject) -> Unit = {},
    private val onRequest: ((JSONObject) -> JSONObject?)? = null,
    private val onDisconnected: () -> Unit = {},
) {
    private var socket: Socket? = null
    private var reader: BufferedReader? = null
    private var writer: BufferedWriter? = null
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    @Volatile var isConnected: Boolean = false
        private set
    @Volatile var trusted: Boolean = false
        private set
    @Volatile var remoteDeviceId: String = ""
        private set
    /** Detail of the last failed handshake: "pin" / "locked" / null (network). */
    @Volatile var lastAuthFailureReason: String? = null
        private set
    @Volatile var lastPinAttemptsLeft: Int = -1
        private set
    @Volatile var lastLockRetryAfterMs: Long = 0L
        private set
    @Volatile var capabilities: Set<String> = device.capabilities
        private set
    /** True when the raw-PIN legacy fallback was used (opt-in only). */
    @Volatile var legacyAuthUsed: Boolean = false
        private set
    @Volatile var pinEpoch: Int = -1
        private set
    /** Last server-side error string (e.g. confirmation_denied, cast_busy). */
    @Volatile var lastError: String? = null
        private set
    /** Server holds a legacy (unbound) trust entry for us: re-confirm there. */
    @Volatile var trustNeedsReconfirm: Boolean = false
        private set
    @Volatile private var identifyNonce: String = ""
    // In-memory only, for Together reconnect; never persisted, cleared on
    // explicit close().
    @Volatile private var rememberedPin: String? = null

    suspend fun connect(pin: String? = null): MeloXLanConnectResult =
        connectInternal(pin, useRememberedPin = false)

    /** Reconnect with the in-memory PIN from the last successful connect. */
    suspend fun reconnect(): MeloXLanConnectResult =
        connectInternal(rememberedPin, useRememberedPin = true)

    val hasRememberedPin: Boolean get() = rememberedPin != null

    private suspend fun connectInternal(
        pin: String?,
        useRememberedPin: Boolean,
    ): MeloXLanConnectResult = withContext(Dispatchers.IO) {
        resetSocket(notify = false)
        val effectivePin = pin ?: if (useRememberedPin) rememberedPin else null
        val created = runCatching {
            Socket().apply {
                connect(InetSocketAddress(device.address, device.port), 3_000)
                soTimeout = 5_000
            }
        }.getOrElse {
            Log.w(TAG, "LAN connect failed", it)
            lastError = "connect_failed"
            return@withContext MeloXLanConnectResult.Failed
        }
        socket = created
        reader = BufferedReader(InputStreamReader(created.getInputStream(), Charsets.UTF_8))
        writer = BufferedWriter(OutputStreamWriter(created.getOutputStream(), Charsets.UTF_8))
        val result = sendHello(effectivePin)
        if (result != MeloXLanConnectResult.Connected) {
            resetSocket(notify = false)
            return@withContext result
        }
        if (!effectivePin.isNullOrBlank()) rememberedPin = effectivePin
        created.soTimeout = 0
        isConnected = true
        scope.launch(Dispatchers.IO) { readLoop() }
        // Reveal stable identity + trust proof only now that PIN auth
        // succeeded. Old servers answer unknown_action; that is fine,
        // the connection simply stays in the untrusted tier there.
        identify()
        MeloXLanConnectResult.Connected
    }

    private fun sendHello(pin: String?): MeloXLanConnectResult {
        legacyAuthUsed = false
        val clientNonce = MeloXLanAuth.newNonce()
        // Pre-auth hello carries only the rotating ephemeral id and the
        // model-stripped discovery name. The stable id / real name are
        // revealed in the post-auth identify step, so passive LAN
        // listeners cannot fingerprint this device from hellos.
        val hello = JSONObject()
            .put("type", "hello")
            .put("v", MELOX_LAN_VERSION)
            .put("deviceId", identity.ephemeralDeviceId)
            .put("deviceName", identity.discoveryName)
            .put("platform", "android")
            .put("authMethods", JSONArray(listOf(MeloXLanAuth.METHOD_HMAC)))
            .put("clientNonce", clientNonce)
        // NOTE: the PIN is never sent in the hello on the v2 path.
        if (!send(hello)) return MeloXLanConnectResult.Failed
        var response = readJson() ?: return MeloXLanConnectResult.Failed
        var triedProof = false
        var triedLegacy = false
        while (true) {
            lastAuthFailureReason = response.optString("reason").takeIf { it.isNotBlank() }
                ?: response.optString("legacyHint").takeIf { it.isNotBlank() }
                    ?.let { "legacy_required" }
            lastPinAttemptsLeft = response.optInt("attemptsLeft", -1)
            lastLockRetryAfterMs = response.optLong("retryAfterMs", 0L)
            when (response.optString("type")) {
                "auth_ok" -> {
                    trusted = response.optBoolean("trusted")
                    identifyNonce = response.optString("identifyNonce")
                    remoteDeviceId = response.optString("deviceId")
                    pinEpoch = response.optInt("pinEpoch", -1)
                    legacyAuthUsed = response.optString("authMethod") == MeloXLanAuth.METHOD_LEGACY_PIN
                    response.optJSONArray("capabilities")?.let { values ->
                        capabilities = (0 until values.length()).map { values.optString(it) }.toSet()
                    }
                    return MeloXLanConnectResult.Connected
                }
                "auth_challenge", "auth_required" -> {
                    val serverNonce = response.optString("serverNonce")
                    if (serverNonce.isBlank()) {
                        // Old server without challenge-response.
                        if (pin.isNullOrBlank()) return MeloXLanConnectResult.PinRequired
                        if (!identity.allowLegacyPinAuth) {
                            lastAuthFailureReason = "legacy_required"
                            lastError = "legacy_required"
                            return MeloXLanConnectResult.Failed
                        }
                        if (triedLegacy) return MeloXLanConnectResult.PinRequired
                        triedLegacy = true
                        // LEGACY FALLBACK (opt-in only, marked): raw PIN.
                        // One attempt only: a peer that keeps answering
                        // auth_required must not loop raw-PIN hellos.
                        Log.w(TAG, "LAN peer requires legacy raw-PIN auth; sending PIN (opt-in)")
                        val legacyHello = JSONObject(hello.toString()).put("pin", pin)
                        if (!send(legacyHello)) return MeloXLanConnectResult.Failed
                        response = readJson() ?: return MeloXLanConnectResult.Failed
                        if (response.optString("type") == "auth_ok" &&
                            response.optString("authMethod").isBlank()
                        ) {
                            response.put("authMethod", MeloXLanAuth.METHOD_LEGACY_PIN)
                        }
                        continue
                    }
                    if (pin.isNullOrBlank() || triedProof) {
                        return MeloXLanConnectResult.PinRequired
                    }
                    triedProof = true
                    val auth = JSONObject()
                        .put("type", "auth")
                        .put("deviceId", identity.ephemeralDeviceId)
                        .put("clientNonce", clientNonce)
                        .put(
                            "proof",
                            MeloXLanAuth.proof(pin, serverNonce, clientNonce, identity.ephemeralDeviceId),
                        )
                    if (!send(auth)) return MeloXLanConnectResult.Failed
                    response = readJson() ?: return MeloXLanConnectResult.Failed
                }
                else -> return MeloXLanConnectResult.Failed
            }
        }
    }

    private suspend fun identify() {
        if (identifyNonce.isBlank() && remoteDeviceId.isBlank()) return
        val secret = identity.peerTrustSecret(remoteDeviceId)
        val payload = JSONObject()
            .put("stableDeviceId", identity.deviceId)
            .put("deviceName", identity.deviceName)
            .put("platform", "android")
        if (!secret.isNullOrBlank() && identifyNonce.isNotBlank()) {
            payload.put(
                "trustProof",
                MeloXLanAuth.trustProof(
                    secret, identifyNonce, identity.deviceId, remoteDeviceId,
                ),
            )
        }
        val response = request("identify", payload, timeoutMs = 5_000L) ?: return
        if (!response.optBoolean("ok")) {
            // Old server without identify: not a user-facing failure.
            if (lastError?.startsWith("unknown_action") == true) lastError = null
            return
        }
        trusted = response.optBoolean("trusted")
        trustNeedsReconfirm = response.optBoolean("trustNeedsReconfirm")
        identifyNonce = response.optString("identifyNonce").ifBlank { identifyNonce }
        // Server issued our per-device trust secret (user trusted us
        // there): store it keyed by that server's stable id.
        val issued = response.optString("trustSecret")
        val serverId = response.optString("serverDeviceId").ifBlank { remoteDeviceId }
        if (issued.isNotBlank() && serverId.isNotBlank()) {
            identity.storePeerTrustSecret(serverId, issued)
        }
        if (trustNeedsReconfirm) lastError = "trust_needs_reconfirm"
    }

    /** Server pushed a trust secret for us (user trusted us there). */
    fun handleTrustIssued(event: JSONObject) {
        val secret = event.optString("trustSecret")
        val serverId = event.optString("serverDeviceId").ifBlank { remoteDeviceId }
        if (secret.isNotBlank() && serverId.isNotBlank()) {
            identity.storePeerTrustSecret(serverId, secret)
            trusted = true
            trustNeedsReconfirm = false
        }
    }

    /** Explicit close: also forgets the in-memory reconnect PIN. */
    fun close() {
        rememberedPin = null
        resetSocket(notify = true)
    }

    private fun resetSocket(notify: Boolean) {
        val wasConnected = isConnected
        isConnected = false
        pending.values.forEach { it.cancel() }
        pending.clear()
        runCatching { socket?.close() }
        socket = null
        reader = null
        writer = null
        if (notify && wasConnected) {
            Log.i(TAG, "LAN connection closed")
            onDisconnected()
        }
    }

    fun sendEvent(value: JSONObject): Boolean = send(value)

    fun sendResponse(id: String?, value: JSONObject): Boolean = send(
        value.put("type", "response").apply { id?.let { put("id", it) } },
    )

    suspend fun request(
        action: String,
        payload: JSONObject = JSONObject(),
        timeoutMs: Long = 5_000L,
    ): JSONObject? = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString()
        val request = JSONObject()
            .put("id", id)
            .put("type", "request")
            .put("action", action)
            .apply { payload.keys().forEach { key -> put(key, payload.opt(key)) } }
        val deferred = CompletableDeferred<JSONObject>()
        pending[id] = deferred
        if (!send(request)) {
            pending.remove(id)
            Log.w(TAG, "LAN request $action could not be sent")
            return@withContext null
        }
        try {
            withTimeout(timeoutMs) { deferred.await() }.also { response ->
                if (response.has("ok") && !response.optBoolean("ok")) {
                    lastError = response.optString("error").takeIf { it.isNotBlank() }
                    Log.w(TAG, "LAN request $action rejected: ${response.optString("error")}")
                } else if (response.optBoolean("ok")) {
                    lastError = null
                }
            }
        } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
            Log.w(TAG, "LAN request $action timed out")
            null
        } catch (error: CancellationException) {
            throw error
        } finally {
            pending.remove(id)
        }
    }

    suspend fun control(command: String, positionMs: Long? = null, volume: Int? = null): Boolean {
        val payload = JSONObject().put("command", command)
        positionMs?.let { payload.put("positionMs", it) }
        volume?.let { payload.put("volume", it) }
        return request("control", payload)?.optBoolean("ok") == true
    }

    suspend fun transfer(
        track: MeloXLanTrack,
        queue: List<MeloXLanTrack>,
        positionMs: Long,
    ): Boolean = request(
        "transfer",
        JSONObject()
            .put("track", track.toJson())
            .put("queue", JSONArray(queue.map { it.toJson() }))
            .put("positionMs", positionMs),
        // Confirm-gated on the receiver (30s prompt): wait past it so a
        // slow approval is not reported as failure while it executes.
        timeoutMs = CONFIRM_GATED_TIMEOUT_MS,
    )?.optBoolean("ok") == true

    suspend fun startCast(format: MeloXLanCastFormat = MeloXCastAudioTap.format): MeloXLanCastHandshake? {
        val response = request(
            "cast.start", JSONObject().put("format", format.toJson()),
            timeoutMs = CONFIRM_GATED_TIMEOUT_MS,
        ) ?: return null
        if (!response.optBoolean("ok")) return null
        val port = response.optInt("castPort", 0)
        if (port !in 1..65535) return null
        val negotiated = MeloXLanCastFormat.fromJson(response.optJSONObject("format"))
        if (negotiated != format || negotiated.codec != "pcm_s16le") {
            Log.w(TAG, "Cast format mismatch: requested=$format received=$negotiated")
            stopCast()
            return null
        }
        val token = response.optString("castToken").takeIf { it.length in 16..128 } ?: run {
            Log.w(TAG, "Cast receiver did not provide an authentication token")
            stopCast()
            return null
        }
        Log.i(TAG, "Cast receiver ready: $negotiated")
        return MeloXLanCastHandshake(
            port, negotiated, token,
            heartbeat = response.optBoolean("castHeartbeat"),
        )
    }

    suspend fun stopCast(): Boolean = request("cast.stop")?.optBoolean("ok") == true

    suspend fun startTogether(
        queue: List<MeloXLanTrack>,
        index: Int,
        positionMs: Long,
        playing: Boolean,
        relay: MeloXLanRelay? = null,
    ): JSONObject? = request(
        "together.start",
        JSONObject()
            .put("queue", JSONArray(queue.map { it.toJson() }))
            .put("index", index)
            .put("positionMs", positionMs)
            .put("playing", playing)
            .apply { relay?.let { put("relay", it.toJson()) } },
        timeoutMs = CONFIRM_GATED_TIMEOUT_MS,
    )

    suspend fun stopTogether(): Boolean = request("together.stop")?.optBoolean("ok") == true

    suspend fun ping(): Long? {
        val t0 = System.currentTimeMillis()
        val response = request("ping", JSONObject().put("t0", t0)) ?: return null
        val t1 = response.optLong("serverTimeMs", -1L)
        val t3 = System.currentTimeMillis()
        if (t1 <= 0L) return null
        // Approximate one-way half-RTT offset; the server timestamp is taken
        // at request handling time, so this is enough for sub-second sync.
        return t1 - (t0 + t3) / 2L
    }

    private fun readLoop() {
        try {
            while (isConnected) {
                val message = readJson() ?: break
                when (message.optString("type")) {
                    "response" -> {
                        val deferred = pending.remove(message.optString("id")) ?: continue
                        deferred.complete(message)
                    }
                    "event" -> onEvent(message)
                    "request" -> {
                        val response = onRequest?.invoke(message)
                        sendResponse(
                            message.optString("id"),
                            response ?: JSONObject().put("ok", false).put("error", "unsupported"),
                        )
                    }
                    "auth_failed" -> {
                        lastAuthFailureReason = message.optString("reason").takeIf { it.isNotBlank() }
                        resetSocket(notify = true)
                    }
                }
            }
        } catch (error: Exception) {
            if (isConnected) Log.w(TAG, "LAN client read loop ended", error)
        } finally {
            // Socket died: keep rememberedPin for Together reconnect.
            resetSocket(notify = true)
        }
    }

    private fun readJson(): JSONObject? {
        val line = runCatching { reader?.readBoundedLine(MELOX_LAN_MAX_MESSAGE_BYTES) }.getOrNull() ?: return null
        if (line.length > MELOX_LAN_MAX_MESSAGE_BYTES) return null
        return runCatching { JSONObject(line) }.getOrNull()
    }

    private fun send(value: JSONObject): Boolean = synchronized(this) {
        val out = writer ?: return false
        runCatching {
            out.write(value.toString())
            out.write("\n")
            out.flush()
            true
        }.onFailure { Log.w(TAG, "LAN socket write failed", it) }.getOrDefault(false)
    }
}

/** Sender wait for confirm-gated ops: must exceed the 30s prompt window. */
internal const val CONFIRM_GATED_TIMEOUT_MS = 40_000L
