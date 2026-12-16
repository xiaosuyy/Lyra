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
     * Interceptors registered after clients are built (Jellyfin artwork
     * header auth). Consulted live per request on the shared/artwork
     * clients only, so already-captured instances (Coil) see registrations
     * made later. Deliberately NOT installed on [thirdPartyAndMedia]:
     * the media playback client is back to its exact 1.0.3 shape (the
     * last version where QQ + NetEase both played on device), and the
     * registered interceptor only ever acted on Jellyfin /Images/ URLs,
     * which are fetched through [artwork], never the media client.
     */
    private val dynamicInterceptors = CopyOnWriteArrayList<Interceptor>()

    fun registerInterceptor(interceptor: Interceptor) {
        if (dynamicInterceptors.none { it.javaClass == interceptor.javaClass }) {
            dynamicInterceptors += interceptor
        }
    }

    private fun dispatchDynamic(chain: Interceptor.Chain): Response {
        val interceptors = dynamicInterceptors.toList()
        // Explicit forwarding instead of `Chain by chain` delegation:
        // every online request passes through here, and the release
        // build is R8-minified while tests are not, so keep this path
        // free of generated delegation. The real chain is threaded
        // through so withXTimeout() adjustments apply to it instead of
        // returning a chain that bypasses the remaining interceptors.
        class DynamicChain(
            private val index: Int,
            private val request: Request,
            private val real: Interceptor.Chain,
        ) : Interceptor.Chain {
            override fun request(): Request = request
            override fun proceed(next: Request): Response =
                if (index >= interceptors.size) {
                    real.proceed(next)
                } else {
                    interceptors[index].intercept(DynamicChain(index + 1, next, real))
                }
            override fun connection() = real.connection()
            override fun call() = real.call()
            override fun connectTimeoutMillis(): Int = real.connectTimeoutMillis()
            override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain =
                DynamicChain(index, request, real.withConnectTimeout(timeout, unit))
            override fun readTimeoutMillis(): Int = real.readTimeoutMillis()
            override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain =
                DynamicChain(index, request, real.withReadTimeout(timeout, unit))
            override fun writeTimeoutMillis(): Int = real.writeTimeoutMillis()
            override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain =
                DynamicChain(index, request, real.withWriteTimeout(timeout, unit))
        }
        return DynamicChain(0, chain.request(), chain).proceed(chain.request())
    }

    private val base = OkHttpClient.Builder()
        // NOTE: a custom user-server TrustManager was installed here in
        // 1.2.0 and every online source stopped loading on device (local
        // files fine) while debug/unit tests passed. It was removed in
        // 1.2.1 and the class itself deleted in the revert-to-1.0.3
        // pass: platform TLS everywhere, exactly as 1.0.3, until a
        // trust manager is proven on a real device. Jellyfin
        // self-signed artwork/media may fail in the meantime; login
        // keeps its own scoped trust.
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

    @Volatile
    private var artworkClient: Pair<OkHttpClient, OkHttpClient>? = null

    /**
     * Artwork (Coil) client: same pool/cache/interceptors as [shared] —
     * Jellyfin header auth must apply to covers —
     * but WITHOUT the API client's 20s call timeout and retry-with-sleep
     * interceptor. A slow CDN cover previously burned the whole call
     * timeout, then RetryInterceptor replayed it up to 4 times with
     * backoff, so the detail-screen artwork could stay blank for over a
     * minute (and Coil's own request lifecycle cannot cancel the sleep).
     * Connect/read timeouts still bound a hung fetch.
     */
    val artwork: OkHttpClient
        get() {
            val current = client
            artworkClient?.takeIf { it.first === current }?.let { return it.second }
            val derived = current.newBuilder()
                .callTimeout(0, TimeUnit.MILLISECONDS)
                .apply { interceptors().removeAll { it is RetryInterceptor } }
                .build()
            artworkClient = current to derived
            return derived
        }

    /**
     * For user-installed source scripts and media only; never shares
     * account cookies. This is the playback stream client: keep it in
     * its exact 1.0.3 shape — platform TLS, no dynamic-interceptor
     * dispatch, no retry, connect 10s / read 15s, no call timeout.
     * Every 1.2.x addition to this client (custom TrustManager, then
     * dynamic dispatch) coincided with online playback breaking on
     * device while unit tests passed.
     */
    val thirdPartyAndMedia: OkHttpClient by lazy {
        RestrictedHttpClient.create(
            OkHttpClient.Builder()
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
