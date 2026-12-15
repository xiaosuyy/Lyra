package com.lladlam.melox.core.sync.webdav

import android.annotation.SuppressLint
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

        /** True when credentials would travel as cleartext Basic auth. */
        fun isCleartextServer(serverUrl: String): Boolean =
            serverUrl.trim().startsWith("http://", ignoreCase = true)

        const val CleartextWarning: String =
            "该服务器使用 HTTP 明文连接，WebDAV 用户名和密码将以明文传输，" +
                "同一网络下可能被截获。建议改用 HTTPS 地址。"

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
                response.code == 404 -> Unit
                response.isSuccessful -> {
                    // Some servers answer an HTML login page with 200 for bad
                    // credentials; that is not a usable WebDAV endpoint.
                    val peek = response.peekBody(512).string().trimStart().lowercase()
                    if (peek.startsWith("<!doctype html") || peek.startsWith("<html")) {
                        throw WebDavAuthException("WebDAV 服务器返回了登录页，用户名或密码可能错误")
                    }
                }
                response.code == 401 ->
                    throw WebDavAuthException("WebDAV 用户名或密码错误")
                response.code == 403 ->
                    throw WebDavAuthException("WebDAV 服务器拒绝访问（403）：账号可能没有该目录的读写权限")
                else -> throw WebDavApiException(response.code, "WebDAV 连接失败：${response.code}")
            }
        }
        // Read access is not enough: sync must write. Probe with a tiny
        // temp file (PUT + DELETE) so a read-only account fails here with
        // a clear message instead of at first sync as a fake auth error.
        val probeUrl = buildRemoteFileUrl(serverUrl, basePath, ".lyra-write-probe")
        val putRequest = Request.Builder()
            .url(probeUrl)
            .header("Authorization", authorizationHeader)
            .put("lyra".toRequestBody("text/plain".toMediaType()))
            .build()
        client.newCall(putRequest).execute().use { response ->
            when {
                response.isSuccessful -> Unit
                response.code == 401 ->
                    throw WebDavAuthException("WebDAV 用户名或密码错误")
                response.code == 403 ->
                    throw WebDavAuthException(
                        "WebDAV 账号为只读：可以读取但没有写入权限（403），同步需要读写权限",
                    )
                else -> throw WebDavApiException(
                    response.code, "WebDAV 写入测试失败：${response.code}",
                )
            }
        }
        runCatching {
            val deleteRequest = Request.Builder()
                .url(probeUrl)
                .header("Authorization", authorizationHeader)
                .delete()
                .build()
            client.newCall(deleteRequest).execute().close()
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
     * MOVE [fromUrl] onto [toUrl]. The concurrency condition must bind to the
     * *destination*, never to the temp source: plain If-Match/If-Unmodified-Since
     * on a MOVE request apply to the Request-URI (the .tmp file), so strict
     * servers 412 every time and lax servers overwrite unconditionally.
     *
     *  - ETag known: RFC 4918 tagged-list `If: <destination> (["etag"])`.
     *  - Only Last-Modified known, or createOnly: HEAD-verify the destination
     *    first (createOnly also sends Overwrite: F, which 412s if it exists).
     *    A small race window remains on that path; the tagged-If path has none.
     */
    fun moveFile(
        fromUrl: String,
        toUrl: String,
        expectedVersion: ConcurrencyToken? = null,
        createOnly: Boolean = false,
    ): Result<Unit> = runCatching {
        val etag = expectedVersion?.etag?.takeIf(String::isNotBlank)
        if (!createOnly && etag == null) {
            // No ETag to bind in an If header: verify destination state by HEAD.
            val head = headFile(toUrl).getOrThrow()
            val expectedModified = expectedVersion?.lastModified?.takeIf(String::isNotBlank)
            if (expectedModified != null &&
                (!head.exists || head.version.lastModified != expectedModified)
            ) {
                throw WebDavContentConflictException(412, "远端备份已被其他设备修改")
            }
        }
        if (createOnly) {
            val head = headFile(toUrl).getOrThrow()
            if (head.exists) {
                throw WebDavContentConflictException(412, "远端备份已被其他设备修改")
            }
        }
        val builder = Request.Builder()
            .url(fromUrl)
            .header("Authorization", authorizationHeader)
            .header("Destination", toUrl)
            .header("Overwrite", if (createOnly) "F" else "T")
        if (!createOnly && etag != null) {
            // Tagged list: condition applies to the destination resource.
            // ETags are stored as returned (quoted); quote bare values.
            val tagged = if (etag.startsWith("\"")) etag else "\"$etag\""
            builder.header("If", "<$toUrl> ([$tagged])")
        }
        val request = builder.method("MOVE", null).build()
        client.newCall(request).execute().use { response ->
            when {
                response.isSuccessful -> Unit
                response.code == 409 || response.code == 412 || response.code == 423 ->
                    throw WebDavContentConflictException(response.code, "远端备份已被其他设备修改")
                response.code == 401 ->
                    throw WebDavAuthException(authFailedMessage(response))
                response.code == 403 ->
                    throw WebDavAuthException("WebDAV 服务器拒绝访问（403）：账号可能没有该目录的写权限")
                else -> throw WebDavApiException(response.code, "WebDAV MOVE 失败：${response.code}")
            }
        }
    }

    class HeadResult(val exists: Boolean, val version: ConcurrencyToken)

    /** HEAD [remoteUrl]: existence + concurrency token, no body download. */
    fun headFile(remoteUrl: String): Result<HeadResult> = runCatching {
        val request = Request.Builder()
            .url(remoteUrl)
            .header("Authorization", authorizationHeader)
            .head()
            .build()
        client.newCall(request).execute().use { response ->
            when {
                response.isSuccessful ->
                    HeadResult(exists = true, version = extractConcurrencyToken(response))
                response.code == 404 ->
                    HeadResult(exists = false, version = ConcurrencyToken())
                response.code == 401 || response.code == 403 ->
                    throw WebDavAuthException(authFailedMessage(response))
                else -> throw WebDavApiException(response.code, "WebDAV HEAD 失败：${response.code}")
            }
        }
    }

    fun deleteFile(remoteUrl: String): Result<Unit> = runCatching {
        val request = Request.Builder()
            .url(remoteUrl)
            .header("Authorization", authorizationHeader)
            .delete()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful && response.code != 404) {
                throw WebDavApiException(response.code, "WebDAV 删除失败：${response.code}")
            }
        }
    }

    /**
     * Upload via a temp file + MOVE so an interrupted upload never leaves a
     * truncated snapshot at the real path. Servers that reject MOVE or the
     * temp name fall back to a direct conditional PUT (the caller keeps a
     * .bak for that path). A conflict on MOVE is real and propagates.
     */
    fun updateFileContentAtomic(
        remoteUrl: String,
        content: ByteArray,
        mediaType: String = "application/json",
        expectedVersion: ConcurrencyToken? = null,
        createOnly: Boolean = false,
        allowUnconditionalWrite: Boolean = false,
        /** Device identity for the temp name; random suffix always added. */
        tempNameHint: String? = null,
    ): Result<WriteResult> {
        if (!createOnly && expectedVersion != null &&
            !expectedVersion.hasConditionToken() && !allowUnconditionalWrite
        ) {
            return Result.failure(
                WebDavMissingConcurrencyTokenException("服务器未提供 ETag/Last-Modified，无法安全覆盖"),
            )
        }
        // Unique temp per device+attempt: a fixed ".tmp" name lets two devices
        // overwrite each other's in-flight upload and MOVE the wrong bytes.
        val safeHint = tempNameHint.orEmpty()
            .filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            .take(36)
            .ifBlank { "device" }
        val suffix = ".tmp-$safeHint-${java.util.UUID.randomUUID()}"
        val tempUrl = remoteUrl.substringBefore('?') + suffix +
            remoteUrl.substringAfter('?', missingDelimiterValue = "")
                .takeIf(String::isNotEmpty)?.let { "?$it" }.orEmpty()
        val tempWrite = updateFileContent(
            remoteUrl = tempUrl,
            content = content,
            mediaType = mediaType,
            allowUnconditionalWrite = true,
        )
        if (tempWrite.isFailure) {
            // Temp name rejected (extension whitelist / quota / WAF): direct PUT.
            return updateFileContent(remoteUrl, content, mediaType, expectedVersion, createOnly, allowUnconditionalWrite)
        }
        val moved = moveFile(
            tempUrl,
            remoteUrl,
            expectedVersion = if (createOnly) null else expectedVersion,
            createOnly = createOnly,
        )
        return moved.fold(
            onSuccess = {
                Result.success(
                    WriteResult(
                        fingerprint = calculateFingerprint(content),
                        version = ConcurrencyToken(),
                    ),
                )
            },
            onFailure = { error ->
                deleteFile(tempUrl)
                when {
                    error is WebDavAuthException -> Result.failure(error)
                    error is WebDavContentConflictException -> {
                        // A 412 may be a real concurrent change, or a server
                        // that rejects/misparses the tagged If header. Verify
                        // the destination: unchanged -> fall back to a direct
                        // conditional PUT (If-Match correctly binds there);
                        // changed/appeared -> real conflict, propagate so the
                        // caller re-reads and re-merges.
                        val head = headFile(remoteUrl).getOrNull()
                        val unchanged = when {
                            head == null -> false
                            createOnly -> !head.exists
                            expectedVersion?.etag?.isNotBlank() == true ->
                                head.exists && head.version.etag == expectedVersion.etag
                            expectedVersion?.lastModified?.isNotBlank() == true ->
                                head.exists &&
                                    head.version.lastModified == expectedVersion.lastModified
                            else -> allowUnconditionalWrite
                        }
                        if (unchanged) {
                            updateFileContent(
                                remoteUrl, content, mediaType,
                                expectedVersion, createOnly, allowUnconditionalWrite,
                            )
                        } else {
                            Result.failure(error)
                        }
                    }
                    else -> {
                        // MOVE unsupported on this server: direct conditional PUT.
                        updateFileContent(remoteUrl, content, mediaType, expectedVersion, createOnly, allowUnconditionalWrite)
                    }
                }
            },
        )
    }

    /**
     * Default: platform certificate + hostname verification, so a MITM
     * cannot harvest the Basic credentials or tamper with the sync snapshot.
     * Trust-all is applied only when the user explicitly opted in for their
     * own self-signed NAS / private-CA server ([allowInsecureTls]); it is
     * scoped to this client instance and never inferred from the URL.
     */
    // Trust-all + allow-all hostname verifier exist ONLY behind the user's
    // explicit allowInsecureTls opt-in for their own self-signed server;
    // the default path above returns a fully verifying client.
    @SuppressLint("TrustAllX509TrustManager", "CustomX509TrustManager", "AllowAllHostnameVerifier")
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