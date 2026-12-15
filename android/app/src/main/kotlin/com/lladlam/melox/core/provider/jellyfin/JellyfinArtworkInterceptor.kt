package com.lladlam.melox.core.provider.jellyfin

import android.content.Context
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Header auth for Jellyfin artwork.
 *
 * Cover URLs used to embed the session token as an `api_key` query
 * parameter, which then leaked into favorites storage and WebDAV sync
 * payloads. URLs are now generated credential-free; this interceptor adds
 * `X-Emby-Token` at fetch time for image requests to the exact configured
 * server host (and strips any legacy `api_key` still present in stored
 * URLs so the credential never travels in a URL again). It also registers
 * the exact host for self-signed acceptance when the user opted in, so
 * covers load from the same servers that can log in.
 */
class JellyfinArtworkInterceptor(context: Context) : Interceptor {
    private val appContext = context.applicationContext

    @Volatile
    private var cachedSession: JellyfinSession? = null

    @Volatile
    private var cachedAtMs: Long = 0L

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        // Legacy credential strip is unconditional: any stored URL still
        // carrying api_key/access_token/token loses it before it travels,
        // regardless of path, host, or login state.
        val hasLegacyCredential = url.queryParameterNames.any {
            it.lowercase() in setOf("api_key", "access_token", "token")
        }
        val cleanUrl = if (hasLegacyCredential) {
            url.newBuilder()
                .removeAllQueryParameters("api_key")
                .removeAllQueryParameters("access_token")
                .removeAllQueryParameters("token")
                .build()
        } else {
            url
        }
        val cleanRequest = if (cleanUrl != url) {
            request.newBuilder().url(cleanUrl).build()
        } else {
            request
        }
        if (!cleanUrl.encodedPath.contains("/Images/")) return chain.proceed(cleanRequest)
        val session = session()
        if (!session.isLoggedIn) return chain.proceed(cleanRequest)
        val server = session.baseUrl.toHttpUrlOrNull() ?: return chain.proceed(cleanRequest)
        // Token header only to the exact configured origin
        // (scheme + host + port), never merely the same hostname.
        if (cleanUrl.scheme != server.scheme ||
            !cleanUrl.host.equals(server.host, ignoreCase = true) ||
            cleanUrl.port != server.port
        ) {
            return chain.proceed(cleanRequest)
        }
        if (session.trustUserServer) JellyfinTrustRegistry.register(session.baseUrl)
        return chain.proceed(
            cleanRequest.newBuilder()
                .header("X-Emby-Token", session.accessToken)
                .build(),
        )
    }

    private fun session(): JellyfinSession {
        val now = System.currentTimeMillis()
        cachedSession?.takeIf { now - cachedAtMs < SESSION_CACHE_MS }?.let { return it }
        return JellyfinSessionStore.read(appContext).also {
            cachedSession = it
            cachedAtMs = now
        }
    }

    private companion object {
        const val SESSION_CACHE_MS = 30_000L
    }
}
