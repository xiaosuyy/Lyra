package com.lladlam.melox.core.network

/**
 * Registry of exact https origins (scheme + host + port) the user opted
 * to trust for a self-signed user-configured server (Jellyfin), with a
 * 24h TTL refreshed on use and immediate revocation on logout.
 *
 * REVERTED to 1.0.3 behavior: this registry currently has NO TLS
 * consumer. 1.2.0 installed a custom X509ExtendedTrustManager +
 * hostname verifier (applyUserServerTrust) on the shared and media
 * clients and every online source stopped loading on device while
 * debug/unit tests passed; 1.2.1 uninstalled it, and the revert pass
 * deleted the trust-manager class and installer outright so it cannot
 * be re-attached by accident. All clients use platform TLS exactly as
 * 1.0.3. Consequence, accepted until a trust manager is proven on a
 * real device: a self-signed Jellyfin server can still log in (login
 * keeps its own host-scoped trust) but its https media/artwork may
 * fail certificate verification.
 *
 * The registry itself is kept because JellyfinTrustRegistry writes to
 * it on register/logout/expiry; keeping the API avoids churn in the
 * Jellyfin slice and preserves the origin/TTL bookkeeping a future,
 * device-proven trust manager would consult. Nothing here affects
 * any request today.
 */
object UserTrustedHosts {
    private const val TTL_MS = 24L * 60L * 60L * 1_000L
    private const val DEFAULT_HTTPS_PORT = 443

    /** Origin key `https|host|port` (pipe-delimited so IPv6 hosts stay
     *  unambiguous) -> expiry epoch ms. Guarded by `this`. */
    private val origins = HashMap<String, Long>()

    private fun originKey(scheme: String?, host: String?, port: Int): String? {
        // Self-signed acceptance is meaningless for plaintext; an http
        // origin must never grant TLS trust (not even on the same port).
        if (!scheme.equals("https", ignoreCase = true)) return null
        val normalizedHost = host?.trim()?.lowercase()
            ?.takeIf { it.isNotBlank() && '|' !in it } ?: return null
        if (port !in 1..65535) return null
        return "https|$normalizedHost|$port"
    }

    private fun pruneExpiredLocked(now: Long) {
        origins.entries.removeAll { it.value <= now }
    }

    /** Registers (or refreshes) one exact https origin for [TTL_MS]. */
    fun registerOrigin(scheme: String?, host: String?, port: Int) {
        val key = originKey(scheme, host, port) ?: return
        synchronized(this) {
            val now = System.currentTimeMillis()
            pruneExpiredLocked(now)
            origins[key] = now + TTL_MS
        }
    }

    /** Revokes one exact origin immediately (logout / account switch). */
    fun unregisterOrigin(scheme: String?, host: String?, port: Int) {
        val key = originKey(scheme, host, port) ?: return
        synchronized(this) { origins.remove(key) }
    }

    /**
     * Legacy host-only registration, kept for existing callers: delegates
     * to the exact default https origin (`https://host:443`) with the same
     * expiry, rather than trusting every port on the host. Callers with a
     * non-default port must use [registerOrigin].
     */
    fun register(host: String?) = registerOrigin("https", host, DEFAULT_HTTPS_PORT)

    /** Legacy counterpart of [register]: revokes every origin for [host]. */
    fun unregister(host: String?) {
        val normalized = host?.trim()?.lowercase()?.takeIf(String::isNotBlank) ?: return
        synchronized(this) {
            origins.keys.removeAll { it.startsWith("https|$normalized|") }
        }
    }

    /** True when the exact https origin is registered and unexpired. */
    fun isTrustedOrigin(scheme: String?, host: String?, port: Int): Boolean {
        val key = originKey(scheme, host, port) ?: return false
        synchronized(this) {
            pruneExpiredLocked(System.currentTimeMillis())
            return key in origins
        }
    }

    /** True when [host]:[port] (https) is registered and unexpired. */
    fun isTrusted(host: String?, port: Int): Boolean =
        isTrustedOrigin("https", host, port)

    /**
     * Host-level check for paths with no peer port (SSLEngine): true only
     * while at least one unexpired origin for [host] exists, so logout /
     * expiry still revoke it. Prefer the port-exact overloads where the
     * port is available.
     */
    fun isTrusted(host: String?): Boolean {
        val normalized = host?.trim()?.lowercase()?.takeIf(String::isNotBlank) ?: return false
        synchronized(this) {
            pruneExpiredLocked(System.currentTimeMillis())
            return origins.keys.any { it.startsWith("https|$normalized|") }
        }
    }
}
