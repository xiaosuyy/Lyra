package com.lladlam.melox.core.sync.webdav

import android.content.Context
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class WebDavAuthException(message: String) : IOException(message)

class WebDavFileNotFoundException(message: String) : IOException(message)

class WebDavSyncInProgressException(message: String) : IOException(message)

open class WebDavApiException(
    val statusCode: Int,
    message: String,
) : IOException(message)

class WebDavContentConflictException(
    statusCode: Int,
    message: String,
) : WebDavApiException(statusCode, message)

class WebDavMissingConcurrencyTokenException(message: String) : IOException(message)

/**
 * Minimal WebDAV client for the single Lyra sync snapshot file.
 *
 * Ported from Lyra's `data/sync/webdav/WebDavApiClient.kt`; keeps the
 * concurrency-token semantics (ETag / Last-Modified) so two devices never
 * silently overwrite each other.
 */
class WebDavApiClient(
    context: Context,
    username: String,
    password: String,
    /**
     * Explicit user opt-in for self-signed / private-CA servers. Default
     * false: normal platform certificate + hostname verification. Only the
     * WebDAV settings toggle may turn this on; never infer it from the URL.
     */
    private val allowInsecureTls: Boolean = false,
) {
    private val appContext = context.applicationContext
    private val client: OkHttpClient = createClient()

    // Basic 认证用 UTF-8 编码（RFC 7617 推荐）：现代 WebDAV 服务器（Alist /
    // 坚果云 / rclone）按 UTF-8 校验凭据，默认的 ISO-8859-1 会把含中文或
    // 特殊字符的密码编错，服务器侧就表现为"用户名或密码错误"。
    private val authorizationHeader = Credentials.basic(username, password, Charsets.UTF_8)

    companion object {
        const val DEFAULT_REMOTE_FILE_NAME = "Lyra-sync.json"

        fun calculateFingerprint(content: ByteArray): String =
            MessageDigest.getInstance("SHA-256")
                .digest(content)
                .joinToString("") { "%02x".format(it) }

        fun buildRemoteFileUrl(
            serverUrl: String,
            basePath: String,
            fileName: String = DEFAULT_REMOTE_FILE_NAME,
        ): String {
            val normalizedServerUrl = serverUrl.trim().trimEnd('/')
            val urlBuilder = normalizedServerUrl.toHttpUrl().newBuilder()
            basePath.trim().trim('/')
                .split('/')
                .filter(String::isNotBlank)
                .forEach(urlBuilder::addPathSegment)
            urlBuilder.addPathSegment(fileName)
            return urlBuilder.build().toString()
        }
    }

    data class ConcurrencyToken(
        val etag: String? = null,
        val lastModified: String? = null,
    ) {
        fun hasConditionToken(): Boolean = !etag.isNullOrBlank() || !lastModified.isNullOrBlank()
    }

    class RemoteFileSnapshot(
        val content: ByteArray,
        val fingerprint: String,
        val version: ConcurrencyToken,
    )

    data class WriteResult(
        val fingerprint: String,
        val version: ConcurrencyToken,
    )

    fun validateConnection(serverUrl: String, basePath: String): Result<Unit> = runCatching {
        val remoteUrl = buildRemoteFileUrl(serverUrl, basePath)
        val request = Request.Builder()
            .url(remoteUrl)
            .header("Authorization", authorizationHeader)
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            when {
                response.isSuccessful || response.code == 404 -> Unit
                response.code == 401 || response.code == 403 ->
                    throw WebDavAuthException("WebDAV 用户名或密码错误")
                else -> throw WebDavApiException(response.code, "WebDAV 连接失败：${response.code}")
            }
        }
    }

    fun getFileContent(remoteUrl: String): Result<RemoteFileSnapshot> = runCatching {
        val request = Request.Builder()
            .url(remoteUrl)
            .header("Authorization", authorizationHeader)
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            when {
                response.isSuccessful -> {
                    val bytes = response.body.bytes()
                    RemoteFileSnapshot(
                        content = bytes,
                        fingerprint = calculateFingerprint(bytes),
                        version = extractConcurrencyToken(response),
                    )
                }

                response.code == 401 || response.code == 403 ->
                    throw WebDavAuthException(authFailedMessage(response))

                response.code == 404 ->
                    throw WebDavFileNotFoundException("远端备份文件不存在")

                else -> throw WebDavApiException(response.code, "下载备份失败：${response.code}")
            }
        }
    }

    fun updateFileContent(
        remoteUrl: String,
        content: ByteArray,
        mediaType: String = "application/json",
        expectedVersion: ConcurrencyToken? = null,
        createOnly: Boolean = false,
        allowUnconditionalWrite: Boolean = false,
    ): Result<WriteResult> = runCatching {
        if (!createOnly && expectedVersion != null &&
            !expectedVersion.hasConditionToken() && !allowUnconditionalWrite
        ) {
            throw WebDavMissingConcurrencyTokenException("服务器未提供 ETag/Last-Modified，无法安全覆盖")
        }

        val builder = Request.Builder()
            .url(remoteUrl)
            .header("Authorization", authorizationHeader)

        if (createOnly) {
            builder.header("If-None-Match", "*")
        } else {
            expectedVersion?.etag?.let { builder.header("If-Match", it) }
            if (expectedVersion?.etag.isNullOrBlank()) {
                expectedVersion?.lastModified?.let { builder.header("If-Unmodified-Since", it) }
            }
        }

        val request = builder.put(content.toRequestBody(mediaType.toMediaType())).build()
        client.newCall(request).execute().use { response ->
            when {
                response.isSuccessful -> WriteResult(
                    fingerprint = calculateFingerprint(content),
                    version = extractConcurrencyToken(response),
                )

                response.code == 401 || response.code == 403 ->
                    throw WebDavAuthException(authFailedMessage(response))

                response.code == 409 || response.code == 412 || response.code == 423 ->
                    throw WebDavContentConflictException(response.code, "远端备份已被其他设备修改")

                else -> throw WebDavApiException(response.code, "上传备份失败：${response.code}")
            }
        }
    }

    /**
     * Default: platform certificate + hostname verification, so a MITM
     * cannot harvest the Basic credentials or tamper with the sync snapshot.
     * Trust-all is applied only when the user explicitly opted in for their
     * own self-signed NAS / private-CA server ([allowInsecureTls]); it is
     * scoped to this client instance and never inferred from the URL.
     */
    private fun createClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
        if (!allowInsecureTls) return builder.build()
        val trustManager = object : javax.net.ssl.X509TrustManager {
            override fun checkClientTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = arrayOf()
        }
        val socketFactory = javax.net.ssl.SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<javax.net.ssl.TrustManager>(trustManager), java.security.SecureRandom())
        }.socketFactory
        return builder
            .sslSocketFactory(socketFactory, trustManager)
            .hostnameVerifier { _, _ -> true }
            .build()
    }

    /** 401/403 时带上服务器要求的认证方式，方便区分凭据错误与服务器配置问题。 */
    private fun authFailedMessage(response: okhttp3.Response): String {
        val challenge = response.header("WWW-Authenticate")?.takeIf(String::isNotBlank)
        return buildString {
            append("WebDAV 用户名或密码错误")
            challenge?.let { append("（服务器要求：").append(it).append("）") }
        }
    }

    private fun extractConcurrencyToken(response: okhttp3.Response): ConcurrencyToken {
        val etag = response.header("ETag")
            ?.trim()
            ?.takeIf { it.isNotBlank() && !it.startsWith("W/") }
        val lastModified = response.header("Last-Modified")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        return ConcurrencyToken(etag = etag, lastModified = lastModified)
    }
}