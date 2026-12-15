package com.lladlam.melox.core.network

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.Cache
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** One process-wide connection pool, dispatcher and bounded HTTP cache. */
object MeloXHttpClient {
    /**
     * Interceptors registered after clients are built (e.g. Jellyfin artwork
     * header auth). Consulted live per request, so already-captured client
     * instances (playback data source, Coil) see registrations made later.
     */
    private val dynamicInterceptors = CopyOnWriteArrayList<Interceptor>()

    fun registerInterceptor(interceptor: Interceptor) {
        if (dynamicInterceptors.none { it.javaClass == interceptor.javaClass }) {
            dynamicInterceptors += interceptor
        }
    }

    private fun dispatchDynamic(chain: Interceptor.Chain): Response {
        val interceptors = dynamicInterceptors.toList()
        fun proceed(index: Int, request: Request): Response =
            if (index >= interceptors.size) {
                chain.proceed(request)
            } else {
                interceptors[index].intercept(object : Interceptor.Chain by chain {
                    override fun request(): Request = request
                    override fun proceed(next: Request): Response = proceed(index + 1, next)
                })
            }
        return proceed(0, chain.request())
    }

    private val base = OkHttpClient.Builder()
        // Exact-host self-signed acceptance for user servers (Jellyfin);
        // inert until a host is registered at login. See UserServerTrust.
        .applyUserServerTrust()
        .addInterceptor { chain -> dispatchDynamic(chain) }
        .addInterceptor(RetryInterceptor())
        // 上游 0.6.1（0cc0d0f）：显式超时，避免某个请求把整条链路拖死。
        .callTimeout(20, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var client: OkHttpClient = base

    val shared: OkHttpClient
        get() = client

    /** For user-installed source scripts and media only; never shares account cookies. */
    val thirdPartyAndMedia: OkHttpClient by lazy {
        RestrictedHttpClient.create(
            OkHttpClient.Builder()
                // Same exact-host trust as login, so self-signed Jellyfin
                // streams actually play; other hosts verify normally.
                .applyUserServerTrust()
                .addInterceptor { chain -> dispatchDynamic(chain) }
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build(),
        )
    }

    /**
     * LX script HTTP only: same isolation as [thirdPartyAndMedia], plus a
     * public-address-only DNS guard so a script cannot reach loopback, the
     * LAN, or link-local metadata endpoints — including via redirects or a
     * hostname that resolves into a private range. Media playback must not
     * use this client; user-configured LAN servers are legitimate there.
     */
    val scriptHttp: OkHttpClient by lazy {
        RestrictedHttpClient.create(
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build(),
            publicOnly = true,
        )
    }

    /**
     * Media playback for untrusted resolver results only (third-party / LX /
     * plugin URLs, i.e. results flagged `requiresPublicOnlyClient`): same
     * isolation as [thirdPartyAndMedia] plus the public-address-only DNS
     * guard, so a resolver URL cannot 302/rebind into loopback, the LAN or
     * link-local metadata endpoints, and credential headers are stripped on
     * cross-origin redirects. Built-in provider CDNs and user-configured LAN
     * servers (Jellyfin) must NOT use this client.
     */
    val publicOnlyMedia: OkHttpClient by lazy {
        SsrfGuard.publicOnlyMediaClient()
    }

    fun initialize(context: Context) {
        if (client.cache != null) return
        synchronized(this) {
            if (client.cache != null) return
            val directory = File(context.applicationContext.cacheDir, "melox_http")
            client = base.newBuilder()
                .cache(Cache(directory, HTTP_CACHE_BYTES))
                .build()
        }
    }

    fun clearCache() {
        client.cache?.evictAll()
    }

    private const val HTTP_CACHE_BYTES = 64L * 1024L * 1024L
}
