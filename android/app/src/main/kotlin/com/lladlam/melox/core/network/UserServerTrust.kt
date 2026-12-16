package com.lladlam.melox.core.network

import android.annotation.SuppressLint
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import okhttp3.OkHttpClient

/**
 * Exact-origin self-signed acceptance for user-configured servers (Jellyfin).
 *
 * Login already had its own trust-all client scoped to the server host, but
 * the media/download/artwork clients used plain platform verification, so a
 * self-signed server could log in yet never play. This registry is consulted
 * live at handshake time, so clients captured earlier (the playback service
 * builds its data-source factory once) pick up origins registered later.
 *
 * Trust is granted only to the exact origin (scheme + host + port) the user
 * opted in for at login, and only for [TTL_MS] from the last registration:
 * trusting `https://nas:8096` must not silently trust every port on that
 * host for the process lifetime, and logout/expiry must actually revoke it
 * (see [unregisterOrigin]). Every other origin keeps full platform chain +
 * hostname verification.
 *
 * Handshake checks are as origin-exact as the available peer info allows:
 * the socket path compares host + peer port, the hostname verifier compares
 * host + session peer port, and the engine path (SSLEngine exposes no port)
 * falls back to "an unexpired origin for this host exists".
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

@SuppressLint("CustomX509TrustManager")
private class UserServerTrustManager(
    private val delegate: X509ExtendedTrustManager,
) : X509ExtendedTrustManager() {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        delegate.checkClientTrusted(chain, authType)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: java.net.Socket?) =
        delegate.checkClientTrusted(chain, authType, socket)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) =
        delegate.checkClientTrusted(chain, authType, engine)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        delegate.checkServerTrusted(chain, authType)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: java.net.Socket?) {
        val sslSocket = socket as? SSLSocket
        val peerHost = sslSocket?.session?.peerHost
        // Socket.getPort() is the peer (remote) port: origin-exact check.
        // No usable port -> host-level check against unexpired origins.
        val peerPort = sslSocket?.port ?: -1
        val trusted = if (peerPort in 1..65535) {
            UserTrustedHosts.isTrusted(peerHost, peerPort)
        } else {
            UserTrustedHosts.isTrusted(peerHost)
        }
        if (trusted) return
        delegate.checkServerTrusted(chain, authType, socket)
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {
        // SSLEngine has no peer port: host check, but only while an
        // unexpired origin for that host exists (logout/expiry revoke).
        if (UserTrustedHosts.isTrusted(engine?.peerHost)) return
        delegate.checkServerTrusted(chain, authType, engine)
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = delegate.acceptedIssuers

    /**
     * Hostname-aware overload Conscrypt looks for by reflection when a
     * network security config is present ("Domain specific configurations
     * require that hostname aware checkServerTrusted(X509Certificate[],
     * String, String) is used"). Without it, a custom trust manager can
     * fail every handshake on Android even though the socket/engine
     * overloads look correct. Must stay public with this exact signature;
     * R8 must not rename it (see proguard-rules.pro).
     */
    @Suppress("unused")
    fun checkServerTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
        hostname: String?,
    ): List<X509Certificate> {
        if (UserTrustedHosts.isTrusted(hostname)) {
            return chain?.toList().orEmpty()
        }
        // Delegate to the platform's hostname-aware method when present
        // (NetworkSecurityTrustManager / TrustManagerImpl); it returns
        // the trusted chain and applies pins + hostname checks.
        val method = runCatching {
            delegate.javaClass.getMethod(
                "checkServerTrusted",
                Array<X509Certificate>::class.java,
                String::class.java,
                String::class.java,
            )
        }.getOrNull()
        if (method != null) {
            try {
                @Suppress("UNCHECKED_CAST")
                return method.invoke(delegate, chain, authType, hostname)
                    as? List<X509Certificate> ?: chain?.toList().orEmpty()
            } catch (error: java.lang.reflect.InvocationTargetException) {
                throw error.targetException ?: error
            }
        }
        delegate.checkServerTrusted(chain, authType)
        return chain?.toList().orEmpty()
    }
}

/**
 * Installs [UserServerTrustManager] plus a hostname verifier that accepts
 * the exact registered origin (host + session peer port) and otherwise
 * defers to the platform verifier.
 */
fun OkHttpClient.Builder.applyUserServerTrust(): OkHttpClient.Builder {
    val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    factory.init(null as KeyStore?)
    val delegate = factory.trustManagers.filterIsInstance<X509ExtendedTrustManager>().firstOrNull()
        ?: return this
    val trustManager = UserServerTrustManager(delegate)
    val context = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf(trustManager), SecureRandom())
    }
    return sslSocketFactory(context.socketFactory, trustManager)
        .hostnameVerifier { hostname, session ->
            val peerPort = runCatching { session.peerPort }.getOrDefault(-1)
            val trusted = if (peerPort in 1..65535) {
                UserTrustedHosts.isTrusted(hostname, peerPort)
            } else {
                UserTrustedHosts.isTrusted(hostname)
            }
            trusted ||
                HttpsURLConnection.getDefaultHostnameVerifier().verify(hostname, session)
        }
}
