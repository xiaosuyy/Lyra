package com.lladlam.melox.core.provider.jellyfin

import android.annotation.SuppressLint
import com.lladlam.melox.core.network.RestrictedHttpClient
import java.io.IOException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** Small synchronous transport; provider methods call it from Dispatchers.IO. */
class JellyfinApiClient(
    httpClient: OkHttpClient,
    private val clientName: String = "Lyra",
    private val clientVersion: String = "0.5.1",
    private val trustUserServer: Boolean = false,
    /**
     * Unique per install (see JellyfinPreferences.deviceId). The default is
     * a fresh UUID per client instance — never a shared constant, which
     * made all installs collide as one server session.
     */
    private val deviceId: String = java.util.UUID.randomUUID().toString(),
) {
    private val normalClient = httpClient
    private val privateClient = RestrictedHttpClient.create(httpClient)
    private val trustedClients = java.util.concurrent.ConcurrentHashMap<String, OkHttpClient>()

    private fun client(serverUrl: String, trust: Boolean): OkHttpClient {
        val url = serverUrl.toHttpUrl()
        if (url.scheme == "http" && !trust) throw IOException("HTTP 连接需要启用允许明文连接")
        // Trust-all exists only for the exact server host the user opted in
        // for (login toggle / stored session flag); it is never inferred
        // from the URL scheme or from where the hostname resolves.
        return if (trust) {
            // Origin-bound (scheme+host+port) registration with expiry;
            // trusted clients are cached per origin, not per hostname.
            JellyfinTrustRegistry.register(serverUrl)
            val origin = JellyfinTrustRegistry.originOf(serverUrl) ?: url.host.lowercase()
            trustedClients.getOrPut(origin) { privateClient.trustingUserServer(url.host) }
        } else {
            normalClient
        }
    }
    fun publicServerInfo(serverUrl: String): JellyfinServerInfo {
        val json = request(serverUrl, "/System/Info/Public", null)
        return JellyfinServerInfo(
            id = json.optString("Id"),
            name = json.optString("ServerName").ifBlank { "Jellyfin" },
            version = json.optString("Version"),
        )
    }

    fun authenticate(serverUrl: String, username: String, password: String): JellyfinSession {
        val normalized = serverUrl.trimEnd('/')
        client(normalized, trustUserServer)
        val body = JSONObject().put("Username", username).put("Pw", password)
        val json = request(normalized, "/Users/AuthenticateByName", body)
        val user = json.optJSONObject("User") ?: throw IOException("Jellyfin 登录响应缺少用户信息")
        val token = json.optString("AccessToken").takeIf(String::isNotBlank)
            ?: throw IOException("Jellyfin 登录响应缺少 AccessToken")
        val server = publicServerInfo(normalized)
        return JellyfinSession(
            serverUrl = normalized,
            accessToken = token,
            userId = user.optString("Id"),
            serverId = server.id,
            userName = user.optString("Name").ifBlank { username },
            trustUserServer = trustUserServer,
        )
    }

    fun get(session: JellyfinSession, path: String, query: Map<String, String> = emptyMap()): JSONObject =
        request(session.baseUrl, path, null, session, query)

    fun post(session: JellyfinSession, path: String, body: JSONObject = JSONObject()): JSONObject =
        request(session.baseUrl, path, body, session)

    fun delete(session: JellyfinSession, path: String) {
        val request = Request.Builder()
            .url("${session.baseUrl}$path")
            .header("Accept", "application/json")
            .header("X-Emby-Authorization", authorizationHeader())
            .header("X-Emby-Token", session.accessToken)
            .delete()
            .build()
        client(session.baseUrl, session.trustUserServer).newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Jellyfin 请求失败：HTTP ${response.code}")
        }
    }

    private fun request(
        serverUrl: String,
        path: String,
        body: JSONObject?,
        session: JellyfinSession? = null,
        query: Map<String, String> = emptyMap(),
    ): JSONObject {
        val url = "${serverUrl.trimEnd('/')}$path".toHttpUrl().newBuilder().apply {
            query.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("X-Emby-Authorization", authorizationHeader())
        session?.let { builder.header("X-Emby-Token", it.accessToken) }
        body?.let { builder.post(it.toString().toRequestBody(JSON)) }
        client(serverUrl, session?.trustUserServer ?: trustUserServer).newCall(builder.build()).execute().use { response ->
            val text = response.body.string()
            if (!response.isSuccessful) throw IOException("Jellyfin 请求失败：HTTP ${response.code}")
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        }
    }

    /**
     * Self-signed acceptance scoped to [trustedHost] only. The hostname
     * verifier compares names, never DNS results: resolving the hostname
     * here (the old isPrivateHost check) let a public name that resolves
     * to a private address — DNS rebinding — pass with any certificate,
     * and let redirects carry the trust to unrelated hosts.
     */
    // Trust-all only for the exact host the user opted in for at login
    // (self-signed Jellyfin); hostname verifier still pins that host.
    @SuppressLint("TrustAllX509TrustManager", "CustomX509TrustManager")
    private fun OkHttpClient.trustingUserServer(trustedHost: String): OkHttpClient {
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val context = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), SecureRandom())
        }
        return newBuilder()
            .sslSocketFactory(context.socketFactory, trustManager)
            .hostnameVerifier { hostname, _ -> hostname.equals(trustedHost, ignoreCase = true) }
            .build()
    }

    private fun authorizationHeader(): String =
        "MediaBrowser Client=\"$clientName\", Device=\"Android\", DeviceId=\"$deviceId\", Version=\"$clientVersion\""

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
