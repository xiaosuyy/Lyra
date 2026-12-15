package com.lladlam.melox.lan

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Challenge-response LAN authentication (protocol v2 handshake).
 *
 * The PIN itself never crosses the wire: the server issues a fresh random
 * nonce per attempt and the client answers with
 * HMAC-SHA256(PBKDF2(PIN), serverNonce || clientNonce || deviceId).
 * A sniffed proof cannot be replayed against a new nonce, and the PIN is
 * not exposed for reuse elsewhere. (A 6-digit PIN space is still small, so
 * this does not make offline brute force impossible; the server-side
 * per-device+IP lockout remains the online-guessing defence.)
 *
 * Legacy peers that send the PIN in the hello are only accepted when the
 * user explicitly enables [MeloXLanPreferences.allowLegacyPinAuth]; that
 * path is marked `legacy-pin` in auth_ok and logged.
 */
internal object MeloXLanAuth {
    const val METHOD_HMAC = "hmac-sha256-v2"
    const val METHOD_LEGACY_PIN = "legacy-pin"

    private const val PBKDF2_ITERATIONS = 60_000
    private const val KEY_BITS = 256
    private val SALT = "melox-lan-pin-v2".toByteArray(Charsets.UTF_8)

    fun newNonce(): String = ByteArray(32).also(SecureRandom()::nextBytes).toHex()

    fun proof(pin: String, serverNonce: String, clientNonce: String, deviceId: String): String {
        val key = pinKey(pin)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        val message = "melox-lan-auth-v2\n$serverNonce\n$clientNonce\n$deviceId"
        return mac.doFinal(message.toByteArray(Charsets.UTF_8)).toHex()
    }

    fun verify(
        pin: String,
        serverNonce: String,
        clientNonce: String,
        deviceId: String,
        presentedProof: String,
    ): Boolean {
        if (serverNonce.isBlank() || clientNonce.isBlank() || presentedProof.isBlank()) return false
        val expected = proof(pin, serverNonce, clientNonce, deviceId)
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            presentedProof.lowercase().toByteArray(Charsets.UTF_8),
        )
    }

    /** Fresh per-device trust secret, issued by the trusting device. */
    fun newTrustSecret(): String = ByteArray(32).also(SecureRandom()::nextBytes).toHex()

    /**
     * Proof that the presenter holds the trust [secret] issued for
     * [deviceId] by [serverDeviceId], bound to a fresh server nonce so a
     * sniffed proof cannot be replayed on the next connection. The secret
     * itself never crosses the wire after issuance.
     */
    fun trustProof(
        secret: String,
        serverNonce: String,
        deviceId: String,
        serverDeviceId: String,
    ): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val message = "melox-lan-trust-v1\n$serverNonce\n$deviceId\n$serverDeviceId"
        return mac.doFinal(message.toByteArray(Charsets.UTF_8)).toHex()
    }

    fun verifyTrustProof(
        secret: String,
        serverNonce: String,
        deviceId: String,
        serverDeviceId: String,
        presentedProof: String,
    ): Boolean {
        if (secret.isBlank() || serverNonce.isBlank() || presentedProof.isBlank()) return false
        val expected = trustProof(secret, serverNonce, deviceId, serverDeviceId)
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            presentedProof.lowercase().toByteArray(Charsets.UTF_8),
        )
    }

    private fun pinKey(pin: String): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), SALT, PBKDF2_ITERATIONS, KEY_BITS)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}

/** Commands a Together guest/host peer may invoke on this device. Anything else is rejected. */
internal val MELOX_LAN_GUEST_COMMANDS: Set<String> = setOf(
    "play", "pause", "toggle", "next", "previous", "seek",
)

/** Commands an authenticated LAN remote may invoke (adds volume to the guest set). */
internal val MELOX_LAN_CONTROL_COMMANDS: Set<String> = MELOX_LAN_GUEST_COMMANDS + "volume"

/** A sensitive inbound action that needs trusted tier or local confirmation. */
internal data class MeloXLanSensitiveRequest(
    val action: String,
    val deviceId: String,
    val deviceName: String,
    val trusted: Boolean,
    val detail: String = "",
    /** True when [deviceId] is the stable post-auth identity (trustable). */
    val identified: Boolean = false,
)
