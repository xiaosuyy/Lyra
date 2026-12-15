package com.lladlam.melox.core.cache

import java.security.MessageDigest

/**
 * Hashed playback cache keys.
 *
 * Cache identity must include account scope, actual source and actual
 * quality (see playback audit: keys without them leak VIP bytes across
 * logout and pin trial/low-quality bytes over better sources), but the raw
 * parts — cookie headers, resolver identities, signed URLs — must never be
 * stored as (or recoverable from) the key itself. The previous scheme
 * embedded 32-bit `hashCode()` hex of the cookie/identity, which is both
 * collision-prone (wrong-account/wrong-source byte reuse) and brute-forceable
 * for low-entropy inputs.
 *
 * Wiring (playback service / resolvers, owned by the parallel slice):
 * replace `"$songId:${quality.apiLevel}:${cookie.hashCode()}…"` style keys
 * and the service CacheKeyFactory's raw-URI fallback with
 * `MeloXCacheKeys.hashed("netease:v4", songId, quality, accountScope, sourceIdentity)`.
 * Bump the version prefix when adopting so stale entries are not reused.
 */
object MeloXCacheKeys {

    /**
     * `prefix:<sha256-hex>` over length-prefixed [parts] (null = empty), so
     * part boundaries cannot be spoofed by embedding separators.
     */
    fun hashed(prefix: String, vararg parts: String?): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (part in parts) {
            val bytes = part.orEmpty().toByteArray(Charsets.UTF_8)
            digest.update(bytes.size.toString().toByteArray(Charsets.UTF_8))
            digest.update(':'.code.toByte())
            digest.update(bytes)
            digest.update(0)
        }
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        return "$prefix:$hex"
    }
}
