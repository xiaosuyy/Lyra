package com.lladlam.melox.core.network

import com.lladlam.melox.core.plugin.PluginHttpBroker
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import java.util.Locale
import okhttp3.Dns

/**
 * SSRF address policy for URLs that come from an untrusted peer or script.
 *
 * Two trust levels exist in the app and they must not be conflated:
 * - [Policy.PublicOnly] for internet resolver results (plugin/LX/Chksz media
 *   URLs, LX script HTTP): only globally routable addresses, reusing
 *   [PluginHttpBroker.isPublicAddress] so every channel agrees on "public".
 * - [Policy.LanPeer] for the Together relay, whose baseUrl is issued by a
 *   paired LAN host and legitimately points at a private address: private
 *   LAN stays allowed, but loopback, link-local (incl. the 169.254.169.254
 *   metadata address), multicast and the unspecified address are blocked so
 *   a peer cannot aim the guest at its own loopback services.
 *
 * The literal checks never touch DNS and are safe on any thread; they catch
 * IP literals in every form [InetAddress] accepts (dotted, short, decimal,
 * hex, octal, IPv4-mapped IPv6) plus localhost names. A *hostname* that
 * resolves into a blocked range is only caught by [isAllowedResolvingUrl]
 * or by a guarded [Dns] at connect time — callers that fetch the URL should
 * prefer the DNS guard, which also closes the check-then-connect
 * DNS-rebinding window for that fetch. A URL validated here and fetched
 * later through an unguarded client keeps a rebinding residual.
 */
internal object SsrfGuard {
    enum class Policy { PublicOnly, LanPeer }

    fun isAllowedAddress(address: InetAddress, policy: Policy): Boolean = when (policy) {
        Policy.PublicOnly -> PluginHttpBroker.isPublicAddress(address)
        Policy.LanPeer -> !isLoopbackOrLinkLocal(address)
    }

    private fun isLoopbackOrLinkLocal(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress ||
            address.isLinkLocalAddress || address.isMulticastAddress
        ) return true
        val bytes = address.address.map { it.toInt() and 255 }
        return when (bytes.size) {
            4 -> isBlockedIpv4(bytes)
            16 -> when {
                // IPv4-mapped / IPv4-compatible: judge the embedded IPv4.
                bytes.take(10).all { it == 0 } && bytes[10] == 0xff && bytes[11] == 0xff ->
                    isBlockedIpv4(bytes.drop(12))
                bytes.take(12).all { it == 0 } -> isBlockedIpv4(bytes.drop(12))
                // ::1 and fe80::/10 are covered above; keep explicit guards in
                // case a platform InetAddress classifies them differently.
                bytes.dropLast(1).all { it == 0 } && bytes.last() <= 1 -> true
                bytes[0] == 0xfe && bytes[1] in 0x80..0xbf -> true
                bytes[0] == 0xff -> true
                else -> false
            }
            else -> true
        }
    }

    private fun isBlockedIpv4(bytes: List<Int>): Boolean {
        val a = bytes[0]
        val b = bytes[1]
        return a == 0 || a == 127 || a >= 224 || (a == 169 && b == 254)
    }

    fun isLocalhostName(host: String): Boolean {
        val normalized = host.trim().trimEnd('.').lowercase(Locale.ROOT)
        return normalized == "localhost" || normalized.endsWith(".localhost")
    }

    /**
     * The [InetAddress] for an IP-literal host, or null for a DNS name.
     * Parsing is purely local: numeric forms are recognised syntactically
     * first so [InetAddress.getByName] never falls through to DNS here.
     */
    fun literalAddress(host: String): InetAddress? {
        val normalized = host.trim().removeSurrounding("[", "]").trimEnd('.')
        if (normalized.isEmpty()) return null
        if (':' in normalized) {
            // IPv6 literal; drop any zone id, the address itself decides.
            return runCatching { InetAddress.getByName(normalized.substringBefore('%')) }.getOrNull()
        }
        if (!isNumericHost(normalized)) return null
        return parseNumericIpv4(normalized)
    }

    /** True for inet_aton-style numeric hosts (dotted, short, decimal, hex, octal). */
    private fun isNumericHost(normalized: String): Boolean =
        normalized.split('.').all { part ->
            part.matches(Regex("0[xX][0-9a-fA-F]+")) || part.matches(Regex("[0-9]+"))
        }

    /**
     * Parse a numeric IPv4 host with inet_aton semantics ourselves.
     * [InetAddress.getByName] must not be trusted here: on the JVM it treats
     * `2130706433` / `0x7f000001` / `127.1` as DNS names (lookup fails, the
     * caller then waved the host through) and reads `0177.0.0.1` as decimal
     * 177.0.0.1, while Android's resolver interprets all of them as
     * 127.0.0.1. Returns null for out-of-range forms; callers must treat a
     * numeric host that does not parse as blocked, never as a DNS name.
     */
    private fun parseNumericIpv4(normalized: String): InetAddress? {
        val parts = normalized.split('.')
        if (parts.size !in 1..4) return null
        val values = parts.map { part ->
            val value = when {
                part.startsWith("0x") || part.startsWith("0X") ->
                    part.drop(2).toLongOrNull(16)
                part.length > 1 && part[0] == '0' -> part.toLongOrNull(8)
                else -> part.toLongOrNull(10)
            } ?: return null
            if (value !in 0..0xFFFF_FFFFL) return null
            value
        }
        // inet_aton: leading parts are single bytes, the last part fills
        // every remaining byte (127.1 == 127.0.0.1, 2130706433 == 127.0.0.1).
        if (values.dropLast(1).any { it > 255 }) return null
        val tailBytes = 4 - (values.size - 1)
        if (values.last() >= (1L shl (8 * tailBytes))) return null
        val bytes = ByteArray(4)
        values.dropLast(1).forEachIndexed { index, value -> bytes[index] = value.toByte() }
        var tail = values.last()
        for (index in 3 downTo values.size - 1) {
            bytes[index] = (tail and 0xFF).toByte()
            tail = tail shr 8
        }
        return runCatching { InetAddress.getByAddress(bytes) }.getOrNull()
    }

    /** Host-level literal/localhost check; DNS names pass and need a resolving check. */
    fun isAllowedLiteralHost(host: String?, policy: Policy): Boolean {
        if (host.isNullOrBlank() || isLocalhostName(host)) return false
        val normalized = host.trim().removeSurrounding("[", "]").trimEnd('.')
        val literal = literalAddress(host)
        if (literal == null) {
            // A numeric-looking host that failed to parse (overflow, bad
            // octal, too many parts) is blocked, not waved through as a
            // DNS name some resolver might still interpret as an address.
            return ':' !in normalized && !isNumericHost(normalized)
        }
        return isAllowedAddress(literal, policy)
    }

    /**
     * Syntax + literal check for an http(s) URL. Rejects embedded userinfo,
     * which has no legitimate use in a resolver/relay URL and only serves to
     * disguise the real host. Safe on any thread (no DNS).
     */
    fun isAllowedLiteralUrl(url: String, policy: Policy): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return false
        if (uri.userInfo != null) return false
        if (uri.port > 65535) return false
        return isAllowedLiteralHost(uri.host, policy)
    }

    /**
     * [isAllowedLiteralUrl] plus DNS: every resolved address must satisfy
     * [policy]. Blocking — call only off the main thread. DNS failure counts
     * as blocked; a URL whose host does not resolve cannot be fetched anyway.
     */
    fun isAllowedResolvingUrl(url: String, policy: Policy): Boolean {
        if (!isAllowedLiteralUrl(url, policy)) return false
        val host = runCatching { URI(url.trim()).host }.getOrNull() ?: return false
        if (literalAddress(host) != null) return true
        val addresses = runCatching { InetAddress.getAllByName(host).toList() }.getOrNull()
        // PublicOnly DNS answers use the same policy as the guarded DNS
        // clients (publicDns / RestrictedHttpClient), including the
        // fake-IP allowances: this pre-check rejecting what the fetch
        // client would accept discarded CHKSZ/LX-artwork URLs for
        // every fake-IP proxy user. Literal fake-IP hosts stay blocked
        // by isAllowedLiteralUrl above. The guarded clients filter the
        // answer set down to allowed addresses before connecting, so
        // one allowed answer is enough here; LanPeer callers connect
        // to the unfiltered list, so every answer must pass there.
        return !addresses.isNullOrEmpty() && if (policy == Policy.PublicOnly) {
            addresses.any { isAllowedDnsAnswer(it) }
        } else {
            addresses.all { isAllowedAddress(it, policy) }
        }
    }

    /**
     * OkHttp [Dns] that only ever hands out public addresses. Applied to a
     * client, it guards the initial host and every redirect hop at connect
     * time, so there is no rebinding gap for that client's fetches.
     */
    val publicDns: Dns = Dns { hostname ->
        if (isLocalhostName(hostname)) throw UnknownHostException("blocked host")
        val allowed = filterAllowedDnsAnswers(Dns.SYSTEM.lookup(hostname))
        if (allowed.isEmpty()) throw UnknownHostException("blocked host")
        allowed
    }

    /**
     * The subset of [addresses] a public-only client may connect to.
     * Filtering instead of rejecting the whole answer set is equally
     * SSRF-safe — blocked addresses are never handed to OkHttp, so no
     * connect can reach them — while reject-if-any killed every
     * third-party/LX/plugin stream whenever DNS returned a mixed set:
     * dual-stack fake-IP (198.18/15 A plus fc00::/18 AAAA), a public
     * AAAA next to a CGNAT/private A, or a PCDN node answering with
     * one private address among public ones. Built-in sources use
     * unguarded DNS and kept playing, which masked the failure as
     * "only NetEase works" whenever the fallback chain was the path
     * that had to carry a provider track.
     */
    fun filterAllowedDnsAnswers(addresses: List<InetAddress>): List<InetAddress> =
        addresses.filter { isAllowedDnsAnswer(it) }

    /**
     * DNS-answer policy for [publicDns]: public addresses, plus the
     * fake-IP ranges a local TUN proxy (Clash/Surge/sing-box-style)
     * answers with — 198.18.0.0/15 for IPv4 and fc00::/18 for IPv6
     * (the default fake-ip-range6; real LAN ULA addressing uses the
     * locally-assigned fd00::/8, which stays blocked). Neither range
     * is routable to a LAN/loopback service; the proxy maps the
     * answer back to the public hostname at connect time. Rejecting
     * them made every third-party/LX/plugin stream fail for fake-IP
     * users while built-in sources (unguarded DNS) worked. Literal
     * fake-IP URLs stay blocked by [isAllowedLiteralHost] — only
     * resolver answers for a hostname get this allowance.
     */
    fun isAllowedDnsAnswer(address: InetAddress): Boolean {
        if (PluginHttpBroker.isPublicAddress(address)) return true
        val bytes = address.address
        return when (bytes.size) {
            4 -> (bytes[0].toInt() and 255) == 198 &&
                (bytes[1].toInt() and 255) in 18..19
            // fc00::/18: byte0 == 0xfc, top two bits of byte1 clear.
            16 -> (bytes[0].toInt() and 255) == 0xfc &&
                (bytes[1].toInt() and 0xc0) == 0
            else -> false
        }
    }

    /**
     * Cookie/Authorization supplied by a resolver must not travel over
     * cleartext HTTP, where any on-path observer (or a downgrade redirect
     * target) can read them. Other headers (Referer, User-Agent, Range
     * tokens CDNs require) are left alone.
     *
     * The stripped set is the 1.0.3 set, deliberately: 1.2.x widened it
     * to [CrossHostSensitiveHeaders] (x-api-key / x-emby-token /
     * x-auth-token), which silently unauthenticated cleartext requests
     * that legitimately carry those headers — e.g. a user-configured
     * Jellyfin server on plain http://<LAN> whose stream/download
     * headers carry X-Emby-Token. Cross-host redirects still strip the
     * wider set via [stripCrossHostHeaders] / the RestrictedHttpClient
     * network layer; only same-host cleartext keeps 1.0.3 behavior.
     */
    fun stripSensitiveHeaders(url: String, headers: Map<String, String>): Map<String, String> {
        val scheme = runCatching { URI(url.trim()).scheme?.lowercase(Locale.ROOT) }.getOrNull()
        if (scheme == "https") return headers
        return headers.filterKeys { name ->
            name.lowercase(Locale.ROOT) !in setOf("cookie", "authorization")
        }
    }

    /** Headers that must never follow a redirect to a different host. */
    val CrossHostSensitiveHeaders: Set<String> = setOf(
        "cookie", "authorization", "x-api-key", "x-emby-token", "x-auth-token",
    )

    /**
     * Drop credential headers when [targetUrl] is not the same host as
     * [originalUrl] (or downgrades https -> http). Resolver-supplied headers
     * are scoped to the host the resolver named; a 302 to another host must
     * not inherit Cookie/Authorization/X-Api-Key. Same-host redirects keep
     * headers so signed CDNs that bounce within their own domain still work.
     */
    fun stripCrossHostHeaders(
        originalUrl: String,
        targetUrl: String,
        headers: Map<String, String>,
    ): Map<String, String> {
        val original = runCatching { URI(originalUrl.trim()) }.getOrNull() ?: return headers
        val target = runCatching { URI(targetUrl.trim()) }.getOrNull() ?: return headers
        val sameHost = original.host?.lowercase(Locale.ROOT) ==
            target.host?.lowercase(Locale.ROOT)
        val downgrade = original.scheme?.lowercase(Locale.ROOT) == "https" &&
            target.scheme?.lowercase(Locale.ROOT) != "https"
        if (sameHost && !downgrade) return headers
        return headers.filterKeys { name ->
            name.lowercase(Locale.ROOT) !in CrossHostSensitiveHeaders
        }
    }

    /**
     * Public-only media client factory for third-party / LX / plugin media
     * URLs: DNS answers are filtered to public (or fake-IP) addresses at
     * connect time (initial host and every redirect hop, closing the
     * rebinding gap; see [filterAllowedDnsAnswers]),
     * no cookie jar / authenticator / shared cache is attached, and
     * credential headers are stripped on cross-origin redirects by
     * [RestrictedHttpClient]. The playback engine should route results
     * flagged `requiresPublicOnlyClient` through a client built here (or
     * [MeloXHttpClient.publicOnlyMedia]) instead of the LAN-capable media
     * client, which must stay available for user-configured LAN servers
     * (Jellyfin).
     */
    fun publicOnlyMediaClient(
        base: okhttp3.OkHttpClient = okhttp3.OkHttpClient.Builder()
            .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .build(),
    ): okhttp3.OkHttpClient = RestrictedHttpClient.create(base, publicOnly = true)
}
