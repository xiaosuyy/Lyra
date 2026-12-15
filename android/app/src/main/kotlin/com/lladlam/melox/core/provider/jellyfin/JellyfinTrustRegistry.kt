package com.lladlam.melox.core.provider.jellyfin

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Origin-bound (scheme + host + port) registry of user-trusted Jellyfin
 * servers, with expiry and logout unregistration.
 *
 * The TLS layer (core/network UserTrustedHosts) is origin-keyed
 * (scheme+host+port) with the same 24h expiry, checked at handshake with
 * the peer port where available (socket / hostname-verifier session;
 * SSLEngine has no port and falls back to an unexpired-origin-for-host
 * check). Registering here registers the exact origin there; logout
 * ([unregister], via JellyfinSessionStore.clear) and expiry revoke it
 * there too, so trust no longer outlives the session in-process.
 * Registration is refreshed on each trusted use, so the TTL is sliding
 * while the server is actually in use.
 */
object JellyfinTrustRegistry {
    private const val TTL_MS = 24L * 60L * 60L * 1_000L
    private val entries = HashMap<String, Long>()

    /** Canonical origin `scheme://host:port`, or null for a bad URL. */
    fun originOf(url: String): String? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        return "${parsed.scheme}://${parsed.host.lowercase()}:${parsed.port}"
    }

    fun register(serverUrl: String) {
        val origin = originOf(serverUrl) ?: return
        // Self-signed acceptance is meaningless for plaintext; never
        // register an http origin as "trusted".
        if (!origin.startsWith("https://")) return
        synchronized(entries) {
            entries[origin] = System.currentTimeMillis() + TTL_MS
        }
        origin.toHttpUrlOrNull()?.let { parsed ->
            com.lladlam.melox.core.network.UserTrustedHosts
                .registerOrigin(parsed.scheme, parsed.host, parsed.port)
        }
    }

    fun isTrusted(serverUrl: String): Boolean {
        val origin = originOf(serverUrl) ?: return false
        val now = System.currentTimeMillis()
        var expired = false
        val trusted = synchronized(entries) {
            val expiry = entries[origin] ?: return@synchronized false
            if (expiry <= now) {
                entries.remove(origin)
                expired = true
                false
            } else {
                true
            }
        }
        // Expiry revokes at the TLS layer too, not just here. (Its own
        // 24h TTL would lapse anyway; this makes it immediate.) Only on
        // the expiry transition: a never-registered origin must not
        // revoke a TLS registration owned by someone else.
        if (expired) unregisterFromTls(origin)
        return trusted
    }

    private fun unregisterFromTls(origin: String) {
        origin.toHttpUrlOrNull()?.let { parsed ->
            com.lladlam.melox.core.network.UserTrustedHosts
                .unregisterOrigin(parsed.scheme, parsed.host, parsed.port)
        }
    }

    /** Logout / account switch: drop the exact origin, TLS layer included. */
    fun unregister(serverUrl: String) {
        val origin = originOf(serverUrl) ?: return
        synchronized(entries) { entries.remove(origin) }
        unregisterFromTls(origin)
    }

    fun clear() {
        val origins = synchronized(entries) {
            entries.keys.toList().also { entries.clear() }
        }
        origins.forEach(::unregisterFromTls)
    }

    /** True when [url] is same-origin (scheme+host+port) as [serverUrl]. */
    fun isSameOrigin(serverUrl: String, url: String): Boolean {
        val server = originOf(serverUrl) ?: return false
        val target = originOf(url) ?: return false
        return server == target
    }
}
