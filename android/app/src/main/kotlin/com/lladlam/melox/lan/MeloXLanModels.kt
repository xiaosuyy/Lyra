package com.lladlam.melox.lan

import com.lladlam.melox.core.music.model.optJsonString

import android.content.Context
import android.os.Build
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.playback.PlaybackTrackIdentity
import java.security.SecureRandom
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal const val MELOX_LAN_MAGIC = "MELOX_LAN"
internal const val MELOX_LAN_VERSION = 1
internal const val MELOX_LAN_DISCOVERY_PORT = 47830
internal const val MELOX_LAN_DEFAULT_PORT = 47831
internal const val MELOX_LAN_MAX_MESSAGE_BYTES = 256 * 1024
internal const val MAX_LAN_CLIENTS = 8
internal const val MAX_PENDING_HANDSHAKES = 8
internal const val PIN_FAILURE_LIMIT = 5
internal const val PIN_LOCKOUT_MS = 5 * 60_000L
internal const val PIN_LOCKOUT_MAX_MS = 60 * 60_000L
internal const val MAX_LAN_QUEUE_TRACKS = 500
internal const val MELOX_LAN_BARRIER = "together_barrier_v2"

data class MeloXLanPlayback(
    val playing: Boolean = false,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val artworkUrl: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Int = 100,
    val trackId: String? = null,
    val source: String? = null,
    val index: Int = 0,
    val queueLength: Int = 0,
    val canNext: Boolean = false,
    val canPrevious: Boolean = false,
    val ready: Boolean = false,
    val ended: Boolean = false,
    val sampleTimeMs: Long = 0L,
    /** Media3 repeat mode: 0=off, 1=one, 2=all. Synced in Together. */
    val repeatMode: Int = 0,
    val shuffle: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("playing", playing)
        .put("title", title)
        .put("artist", artist)
        .put("album", album)
        .put("positionMs", positionMs)
        .put("durationMs", durationMs)
        .put("volume", volume)
        .put("index", index)
        .put("queueLength", queueLength)
        .put("canNext", canNext)
        .put("canPrevious", canPrevious)
        .put("ready", ready)
        .put("ended", ended)
        .put("serverTimeMs", sampleTimeMs)
        .put("repeatMode", repeatMode)
        .put("shuffle", shuffle)
        .apply {
            artworkUrl?.let { put("artworkUrl", it) }
            trackId?.let { put("trackId", it) }
            source?.let { put("source", it) }
        }

    companion object {
        fun fromJson(value: JSONObject?): MeloXLanPlayback {
            value ?: return MeloXLanPlayback()
            return MeloXLanPlayback(
                playing = value.optBoolean("playing"),
                title = value.optJsonString("title").orEmpty(),
                artist = value.optJsonString("artist").orEmpty(),
                album = value.optJsonString("album").orEmpty(),
                artworkUrl = value.optJsonString("artworkUrl"),
                positionMs = value.optLong("positionMs").coerceAtLeast(0L),
                durationMs = value.optLong("durationMs").coerceAtLeast(0L),
                volume = value.optInt("volume", 100).coerceIn(0, 100),
                trackId = value.optString("trackId").takeIf(String::isNotBlank),
                source = value.optString("source").takeIf(String::isNotBlank),
                index = value.optInt("index"),
                queueLength = value.optInt("queueLength"),
                canNext = value.optBoolean("canNext"),
                canPrevious = value.optBoolean("canPrevious"),
                ready = value.optBoolean("ready"),
                ended = value.optBoolean("ended"),
                sampleTimeMs = value.optLong("serverTimeMs"),
                repeatMode = value.optInt("repeatMode", 0).coerceIn(0, 2),
                shuffle = value.optBoolean("shuffle"),
            )
        }
    }
}

data class MeloXLanTrack(
    val source: String,
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val artworkUrl: String? = null,
    val durationMs: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("source", source)
        .put("id", id)
        .put("title", title)
        .put("artist", artist)
        .put("album", album)
        .put("durationMs", durationMs)
        .apply { artworkUrl?.let { put("artworkUrl", it) } }

    /** Legacy UI model; NetEase only in v1, providers keep their identity. */
    fun toSearchSong(): SearchSong? {
        if (source == "netease") {
            val numericId = id.toLongOrNull()?.takeIf { it > 0L } ?: return null
            return SearchSong(
                id = numericId,
                name = title.ifBlank { "未知歌曲" },
                artists = artist.ifBlank { "未知歌手" },
                album = album,
                artworkUrl = artworkUrl,
                durationMs = durationMs,
            )
        }
        return null
    }

    companion object {
        fun fromJson(value: JSONObject?): MeloXLanTrack? {
            value ?: return null
            val source = value.optJsonString("source") ?: return null
            val id = value.optJsonString("id") ?: return null
            return MeloXLanTrack(
                source = source,
                id = id,
                title = value.optString("title"),
                artist = value.optString("artist"),
                album = value.optString("album"),
                artworkUrl = value.optString("artworkUrl").takeIf(String::isNotBlank),
                durationMs = value.optLong("durationMs").coerceAtLeast(0L),
            )
        }

        fun fromJsonArray(value: JSONArray?): List<MeloXLanTrack> {
            value ?: return emptyList()
            return buildList {
                for (index in 0 until minOf(value.length(), MAX_LAN_QUEUE_TRACKS)) {
                    fromJson(value.optJSONObject(index))?.let(::add)
                }
            }
        }
    }
}

internal fun meloXLanTrackFromMediaItem(
    mediaId: String,
    title: String,
    artist: String,
    album: String,
    artworkUrl: String?,
    durationMs: Long,
): MeloXLanTrack? {
    val identity = PlaybackTrackIdentity.decode(mediaId) ?: return null
    return MeloXLanTrack(
        source = identity.sourceId.value,
        id = identity.value,
        title = title,
        artist = artist,
        album = album,
        artworkUrl = artworkUrl,
        durationMs = durationMs,
    )
}

data class MeloXLanCastFormat(
    val codec: String = "pcm_s16le",
    val sampleRate: Int = 48_000,
    val channels: Int = 2,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("codec", codec)
        .put("sampleRate", sampleRate)
        .put("channels", channels)

    companion object {
        fun fromJson(value: JSONObject?): MeloXLanCastFormat {
            value ?: return MeloXLanCastFormat()
            return MeloXLanCastFormat(
                codec = value.optString("codec", "pcm_s16le"),
                sampleRate = value.optInt("sampleRate", 48_000).coerceIn(8_000, 192_000),
                channels = value.optInt("channels", 2).coerceIn(1, 2),
            )
        }
    }
}

data class MeloXLanCastHandshake(
    val port: Int,
    val format: MeloXLanCastFormat,
    val token: String = "",
    /** Receiver writes 1-byte heartbeats on the PCM socket (death detection). */
    val heartbeat: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("castPort", port)
        .put("format", format.toJson())
        .put("castToken", token)
        .put("castHeartbeat", heartbeat)
}

/**
 * Temporary host-side audio proxy handed to a Together guest. The guest never
 * receives the host's account cookie; it only gets this opaque token.
 */
data class MeloXLanRelay(
    val baseUrl: String,
    val token: String,
    /** Relay URIs carry a bearer token: they must never be persisted. */
    val transient: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("baseUrl", baseUrl)
        .put("token", token)

    companion object {
        fun fromJson(value: JSONObject?): MeloXLanRelay? {
            value ?: return null
            val baseUrl = value.optString("baseUrl").takeIf(String::isNotBlank) ?: return null
            val token = value.optString("token").takeIf(String::isNotBlank) ?: return null
            return MeloXLanRelay(baseUrl, token)
        }
    }
}

/**
 * Returns a persistable form of [uri], or null when nothing safe can be
 * stored. `melox-lan://` relay URIs embed a bearer token, so they are
 * rewritten to the re-resolvable NetEase form for [mediaId] (or dropped).
 */
internal fun meloXPersistableUri(uri: String?, mediaId: String): String? {
    if (uri.isNullOrBlank()) return null
    if (uri.startsWith("melox-lan://", ignoreCase = true)) {
        val songId = mediaId.toLongOrNull()?.takeIf { it > 0L } ?: return null
        return "melox://song/$songId"
    }
    return uri
}

internal data class MeloXLanDevice(
    val deviceId: String,
    val name: String,
    val platform: String,
    val model: String = "",
    val appVersion: String = "",
    val address: String,
    val port: Int,
    val pinRequired: Boolean = true,
    val trusted: Boolean = false,
    val capabilities: Set<String> = emptySet(),
    val playback: MeloXLanPlayback = MeloXLanPlayback(),
    /** Stable identity, only learned after PIN auth; [deviceId] may be ephemeral pre-auth. */
    val stableDeviceId: String? = null,
) {
    /**
     * Pre-auth announce form. Deliberately leaks no model, app version or
     * stable device id: [deviceId] here is the rotating ephemeral id.
     */
    fun toJson(includeAddress: Boolean = true): JSONObject = JSONObject()
        .put("magic", MELOX_LAN_MAGIC)
        .put("v", MELOX_LAN_VERSION)
        .put("type", "announce")
        .put("deviceId", deviceId)
        .put("name", name)
        .put("platform", platform)
        .put("port", port)
        // Discovery is unauthenticated: never claim trust or leak playback
        // state here. Trust is only established by the PIN handshake.
        .put("pinRequired", true)
        .put("trusted", false)
        .put("capabilities", meloXJsonStringArray(capabilities.toList()))
        .apply { if (includeAddress) put("address", address) }
}

internal fun meloXJsonStringArray(values: Collection<String>): JSONArray {
    val array = JSONArray()
    values.forEach(array::put)
    return array
}

/**
 * Persisted discovery/trust state. Kept in a dedicated preferences file so
 * clearing app settings does not silently break existing trusted devices.
 */
internal class MeloXLanPreferences(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("melox_lan", Context.MODE_PRIVATE)

    val appVersion: String
        get() = runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName.orEmpty()
        }.getOrDefault("")

    val deviceId: String
        get() = prefs.getString("device_id", null)
            ?: UUID.randomUUID().toString().also { prefs.edit().putString("device_id", it).apply() }

    val deviceName: String
        get() = prefs.getString("device_name", null)
            ?: "${Build.MODEL} · MeloX".also { prefs.edit().putString("device_name", it).apply() }

    /**
     * Rotating id used in unauthenticated discovery. The stable [deviceId]
     * is only revealed inside an authenticated session, so passive LAN
     * listeners cannot fingerprint/track this device across networks.
     */
    val ephemeralDeviceId: String
        get() {
            val now = System.currentTimeMillis()
            val existing = prefs.getString("ephemeral_id", null)
            val expiresAt = prefs.getLong("ephemeral_expires_at", 0L)
            if (!existing.isNullOrBlank() && now < expiresAt) return existing
            val fresh = UUID.randomUUID().toString()
            prefs.edit()
                .putString("ephemeral_id", fresh)
                .putLong("ephemeral_expires_at", now + EPHEMERAL_ID_TTL_MS)
                .apply()
            return fresh
        }

    /** Discovery-visible name with the hardware model stripped out. */
    val discoveryName: String
        get() {
            val name = deviceName
            val model = Build.MODEL.orEmpty()
            val cleaned = if (model.isNotBlank() && name.contains(model)) {
                name.replace(model, "").trim(' ', '·', '-').ifBlank { "MeloX" }
            } else {
                name
            }
            return "$cleaned · ${ephemeralDeviceId.takeLast(4)}"
        }

    /** Sensitive inbound actions from untrusted peers need on-device confirmation. */
    var requireSensitiveConfirmation: Boolean
        get() = prefs.getBoolean("require_sensitive_confirmation", true)
        set(value) = prefs.edit().putBoolean("require_sensitive_confirmation", value).apply()

    /**
     * Legacy fallback: accept/send the raw PIN in the hello (old peers).
     * Off by default; enabling it re-exposes the PIN on the wire.
     */
    var allowLegacyPinAuth: Boolean
        get() = prefs.getBoolean("allow_legacy_pin_auth", false)
        set(value) = prefs.edit().putBoolean("allow_legacy_pin_auth", value).apply()

    val pinEpoch: Int
        get() = prefs.getInt("pin_epoch", 0)

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(value) = prefs.edit().putBoolean("enabled", value).apply()

    var port: Int
        get() = prefs.getInt("port", MELOX_LAN_DEFAULT_PORT).coerceIn(1024, 65535)
        set(value) = prefs.edit().putInt("port", value.coerceIn(1024, 65535)).apply()

    val pin: String
        get() = prefs.getString("pin", null)
            ?.takeIf { it.length == 6 && it.all(Char::isDigit) }
            ?: newPin().also { prefs.edit().putString("pin", it).apply() }

    /**
     * Rotates the PIN and bumps [pinEpoch]. With [revokeTrusted] the trusted
     * list is cleared too; the runtime additionally drops live sessions
     * (untrusted always, trusted only when [revokeTrusted]).
     */
    fun regeneratePin(revokeTrusted: Boolean = false): String {
        val fresh = newPin()
        val editor = prefs.edit()
            .putString("pin", fresh)
            .putInt("pin_epoch", pinEpoch + 1)
        if (revokeTrusted) editor.remove("trusted_devices")
        editor.apply()
        return fresh
    }

    private fun newPin(): String = "%06d".format(SecureRandom().nextInt(1_000_000))

    /**
     * A trusted entry only counts when it is secret-bound (see
     * [bindTrustedSecret]). Legacy entries that carry nothing but a
     * self-reported deviceId never grant the trusted tier: anyone on the
     * LAN could claim that id. They stay listed so the user can see and
     * re-confirm them, but [isTrusted] is false until re-trusted.
     */
    fun isTrusted(deviceId: String): Boolean =
        trustedEntry(deviceId)?.optString("secret").isNullOrBlank().not()

    fun trustedEntry(deviceId: String): JSONObject? =
        trustedDevices().firstOrNull { it.optString("deviceId") == deviceId }

    /** True for pre-secret trusted entries that need user re-confirmation. */
    fun isLegacyTrusted(deviceId: String): Boolean {
        val entry = trustedEntry(deviceId) ?: return false
        return entry.optString("secret").isBlank() && !entry.optBoolean("pendingTrust")
    }

    /** User tapped trust; the secret is issued on the peer's next identify. */
    fun isPendingTrust(deviceId: String): Boolean =
        trustedEntry(deviceId)?.optBoolean("pendingTrust") == true

    /**
     * Binds [secret] to the trusted entry for [deviceId] (issued by this
     * device at trust time, presented back as an HMAC proof by the peer).
     * The secret lives only in this private prefs file, like the PIN.
     */
    fun bindTrustedSecret(deviceId: String, name: String, platform: String, secret: String) {
        if (deviceId.isBlank() || secret.isBlank()) return
        val devices = trustedDevices().filterNot { it.optString("deviceId") == deviceId }.toMutableList()
        devices += JSONObject()
            .put("deviceId", deviceId)
            .put("name", name)
            .put("platform", platform)
            .put("secret", secret)
            .put("boundAt", System.currentTimeMillis())
        val array = JSONArray()
        devices.forEach(array::put)
        prefs.edit().putString("trusted_devices", array.toString()).apply()
    }

    // ---- Secrets other devices issued to us when they trusted us ----

    fun peerTrustSecret(serverDeviceId: String): String? {
        if (serverDeviceId.isBlank()) return null
        val raw = prefs.getString("peer_trust_secrets", null) ?: return null
        return runCatching { JSONObject(raw).optString(serverDeviceId) }
            .getOrNull()?.takeIf(String::isNotBlank)
    }

    fun storePeerTrustSecret(serverDeviceId: String, secret: String) {
        if (serverDeviceId.isBlank() || secret.isBlank()) return
        val map = runCatching {
            JSONObject(prefs.getString("peer_trust_secrets", null) ?: "{}")
        }.getOrDefault(JSONObject())
        map.put(serverDeviceId, secret)
        prefs.edit().putString("peer_trust_secrets", map.toString()).apply()
    }

    fun clearPeerTrustSecret(serverDeviceId: String) {
        val raw = prefs.getString("peer_trust_secrets", null) ?: return
        val map = runCatching { JSONObject(raw) }.getOrNull() ?: return
        map.remove(serverDeviceId)
        prefs.edit().putString("peer_trust_secrets", map.toString()).apply()
    }

    /** One-time legacy plaintext cache-key cleanup migration marker. */
    var legacyCacheKeysCleaned: Boolean
        get() = prefs.getBoolean("legacy_cache_keys_cleaned_v1", false)
        set(value) = prefs.edit().putBoolean("legacy_cache_keys_cleaned_v1", value).apply()

    fun trustedDevices(): List<JSONObject> {
        val raw = prefs.getString("trusted_devices", null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { array.optJSONObject(it) }
        }.getOrDefault(emptyList())
    }

    fun recentPeers(): List<JSONObject> {
        val raw = prefs.getString("recent_peers", null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { array.optJSONObject(it) }
        }.getOrDefault(emptyList())
    }

    fun rememberPeer(deviceId: String, name: String, platform: String, address: String) {
        if (deviceId.isBlank()) return
        val peers = recentPeers().filterNot { it.optString("deviceId") == deviceId }.toMutableList()
        peers += JSONObject()
            .put("deviceId", deviceId)
            .put("name", name)
            .put("platform", platform)
            .put("address", address)
            .put("lastSeen", System.currentTimeMillis())
        val array = JSONArray()
        peers.takeLast(10).forEach(array::put)
        prefs.edit().putString("recent_peers", array.toString()).apply()
    }

    fun addTrusted(deviceId: String, name: String, platform: String) {
        if (deviceId.isBlank()) return
        // Re-trusting an already secret-bound device keeps its binding;
        // anything else becomes pending until the peer next identifies
        // (after PIN proof), when the server issues its device secret.
        if (isTrusted(deviceId)) return
        val devices = trustedDevices().filterNot { it.optString("deviceId") == deviceId }.toMutableList()
        devices += JSONObject()
            .put("deviceId", deviceId)
            .put("name", name)
            .put("platform", platform)
            .put("pendingTrust", true)
        val array = JSONArray()
        devices.forEach(array::put)
        prefs.edit().putString("trusted_devices", array.toString()).apply()
    }

    fun clearTrusted() {
        prefs.edit().remove("trusted_devices").apply()
    }

    fun removeTrusted(deviceId: String) {
        val array = JSONArray()
        trustedDevices().filterNot { it.optString("deviceId") == deviceId }.forEach(array::put)
        prefs.edit().putString("trusted_devices", array.toString()).apply()
    }
}

private const val EPHEMERAL_ID_TTL_MS = 15 * 60_000L
