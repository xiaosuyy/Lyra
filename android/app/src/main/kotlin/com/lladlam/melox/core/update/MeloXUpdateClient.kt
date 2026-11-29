package com.lladlam.melox.core.update

import android.content.Context
import android.os.Build
import com.lladlam.melox.BuildConfig
import com.lladlam.melox.core.network.MeloXGitHubRouting
import com.lladlam.melox.core.network.MeloXHttpClient
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

data class MeloXRelease(
    val version: String,
    val name: String,
    val notes: String,
    val pageUrl: String,
    val apkUrl: String?,
    val apkName: String?,
    val publishedAt: String,
    /** Release tag explicitly marks a security fix (`*-security`). */
    val securityCritical: Boolean = false,
)

/** Latest commit on the default branch, for development-build update checks. */
data class MeloXDevCommit(
    val sha: String,
    val message: String,
    val author: String,
    val committedAt: String,
)

class MeloXUpdateClient(
    context: Context? = null,
    private val httpClient: OkHttpClient = MeloXHttpClient.shared,
    routing: MeloXGitHubRouting? = null,
) {
    private val routing = routing ?: context?.let { MeloXGitHubRouting(it, httpClient) }

    // 更新源仓库由构建参数决定：普通 MeloX 构建指向 MeloX 仓库；
    // Lyra 通道构建传 -PmeloxUpdateRepo=xiaosuyy/Lyra 指向 Lyra 仓库。
    private val repo = BuildConfig.UPDATE_REPO
    private val releasesUrl = "https://api.github.com/repos/$repo/releases?per_page=100"
    private val branchUrl = "https://api.github.com/repos/$repo/branches/main"
    private val releasePagePrefix = "https://github.com/$repo/releases/"
    private val releaseDownloadPrefix = "https://github.com/$repo/releases/download/"

    suspend fun latestStableRelease(forceSourceBenchmark: Boolean = false): MeloXRelease = withContext(Dispatchers.IO) {
        val router = requireNotNull(routing) { "Context is required for update requests" }
        var lastError: Throwable? = null
        val sources = router.candidates(forceSourceBenchmark)
        for (source in sources) {
            val request = Request.Builder()
                .url(router.routedUrl(source, releasesUrl))
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "MeloX-Android")
                .build()
            val result = runCatching {
                router.client(source).newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("${source.label} HTTP ${response.code}")
                    parseReleases(response.body.string())
                        ?: throw IOException("${source.label} 没有可用的 Android Release")
                }
            }
            result.getOrNull()?.let { return@withContext it }
            lastError = result.exceptionOrNull()
        }
        for (source in sources) {
            val request = Request.Builder()
                .url(router.routedUrl(source, MeloXGitHubRouting.UpdateManifestUrl))
                .header("Accept", "application/json")
                .header("User-Agent", "MeloX-Android")
                .build()
            val result = runCatching {
                router.client(source).newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("${source.label} HTTP ${response.code}")
                    parseManifest(response.body.string())
                }
            }
            result.getOrNull()?.let { return@withContext it }
            lastError = result.exceptionOrNull()
        }
        throw IOException("更新检查失败：${lastError?.message ?: "所有 GitHub 源均不可用"}")
    }

    suspend fun downloadUrl(release: MeloXRelease): String? = withContext(Dispatchers.IO) {
        val original = release.apkUrl ?: return@withContext null
        val router = requireNotNull(routing) { "Context is required for update requests" }
        val source = router.candidates().firstOrNull() ?: return@withContext original
        router.routedUrl(source, original)
    }

    /**
     * Rolling development-build APK, routed through the same mirror selection as
     * release downloads so the file can be fetched without reaching github.com
     * directly and without a GitHub login.
     */
    suspend fun devBuildUrl(): String = withContext(Dispatchers.IO) {
        val router = requireNotNull(routing) { "Context is required for update requests" }
        val source = router.candidates().firstOrNull() ?: return@withContext DevBuildPageUrl
        router.routedUrl(source, DevBuildPageUrl)
    }

    internal fun parseManifest(body: String): MeloXRelease {
        val value = JSONObject(body)
        val version = value.getString("version").trim()
        val pageUrl = value.getString("pageUrl").trim()
        require(version.isNotBlank() && pageUrl.startsWith(releasePagePrefix)) {
            "更新清单格式错误"
        }
        val apkUrl = value.optString("apkUrl").trim().takeIf(String::isNotBlank)
        require(apkUrl == null || apkUrl.startsWith(releaseDownloadPrefix)) {
            "更新下载地址不受信任"
        }
        return MeloXRelease(
            version = version,
            name = value.optString("name").ifBlank { version },
            notes = value.optString("notes"),
            pageUrl = pageUrl,
            apkUrl = apkUrl,
            apkName = value.optString("apkName").trim().takeIf(String::isNotBlank),
            publishedAt = value.optString("publishedAt"),
            securityCritical = value.optBoolean("securityCritical", false) || isSecurityTag(version),
        )
    }

    internal fun parseReleases(body: String): MeloXRelease? {
        val releases = JSONArray(body)
        return (0 until releases.length())
            .asSequence()
            .mapNotNull(releases::optJSONObject)
            .filterNot { it.optBoolean("draft", false) }
            .mapNotNull { value ->
                val tag = value.optString("tag_name").trim()
                val parts = versionParts(tag) ?: return@mapNotNull null
                val pageUrl = value.optString("html_url").trim()
                if (!pageUrl.startsWith(releasePagePrefix)) return@mapNotNull null
                val asset = value.optJSONArray("assets")?.let(::selectApkAsset)
                val apkUrl = asset?.optString("browser_download_url")?.trim()?.takeIf {
                    it.startsWith(releaseDownloadPrefix)
                }
                parts to MeloXRelease(
                    version = tag,
                    name = value.optString("name").ifBlank { tag },
                    notes = value.optString("body"),
                    pageUrl = pageUrl,
                    apkUrl = apkUrl,
                    apkName = asset?.optString("name")?.trim()?.takeIf(String::isNotBlank),
                    publishedAt = value.optString("published_at"),
                    securityCritical = isSecurityTag(tag),
                )
            }
            .maxWithOrNull(compareBy<Pair<List<Int>, MeloXRelease>>(
                { it.first[0] },
                { it.first[1] },
                { it.first[2] },
                { it.second.publishedAt },
            ))
            ?.second
    }

    fun isNewer(latest: String, current: String): Boolean {
        val left = versionParts(latest) ?: return false
        val right = versionParts(current) ?: return false
        for (index in left.indices) {
            val difference = left[index].compareTo(right[index])
            if (difference != 0) return difference > 0
        }
        return false
    }

    /**
     * Latest commit on the default branch, for development-build update checks.
     * The commit subject is the "what changed" note shown to the user; nothing is
     * downloaded or installed from here.
     */
    suspend fun latestDevCommit(): MeloXDevCommit = withContext(Dispatchers.IO) {
        val router = requireNotNull(routing) { "Context is required for update requests" }
        var lastError: Throwable? = null
        for (source in router.candidates()) {
            val request = Request.Builder()
                .url(router.routedUrl(source, branchUrl))
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "MeloX-Android")
                .build()
            val result = runCatching {
                router.client(source).newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("${source.label} HTTP ${response.code}")
                    val commit = JSONObject(response.body.string()).optJSONObject("commit")
                        ?: throw IOException("${source.label} 响应缺少 commit")
                    val sha = commit.optString("sha").takeIf(String::isNotBlank)
                        ?: throw IOException("${source.label} 响应缺少 commit sha")
                    val detail = commit.optJSONObject("commit")
                    MeloXDevCommit(
                        sha = sha,
                        message = detail?.optString("message").orEmpty().substringBefore('\n').trim(),
                        author = commit.optJSONObject("author")?.optString("login").orEmpty(),
                        committedAt = detail?.optJSONObject("author")?.optString("date").orEmpty(),
                    )
                }
            }
            result.getOrNull()?.let { return@withContext it }
            lastError = result.exceptionOrNull()
        }
        throw IOException("获取最新 commit 失败：${lastError?.message ?: "所有源均不可用"}")
    }

    private fun isSecurityTag(value: String): Boolean =
        value.trim().substringAfterLast('-', "").equals("security", ignoreCase = true)

    private fun versionParts(value: String): List<Int>? {
        val match = VERSION_PATTERN.matchEntire(value.trim()) ?: return null
        return match.groupValues.drop(1).map { it.toIntOrNull() ?: return null }
    }


    /**
     * 按本机 ABI 选 APK：文件名带 ABI 标记时只接受匹配本机的包，
     * 没有 ABI 标记的通用包作为兜底。Lyra 通道的 release 会同时上传
     * arm64-v8a / armeabi-v7a 两个包，不能简单取「第一个 .apk」。
     */
    private fun selectApkAsset(assets: JSONArray): JSONObject? {
        val candidates = (0 until assets.length())
            .asSequence()
            .mapNotNull(assets::optJSONObject)
            .filter { it.optString("name").endsWith(".apk", ignoreCase = true) }
            .toList()
        if (candidates.isEmpty()) return null
        for (abi in Build.SUPPORTED_ABIS) {
            val aliases = AbiAliases[abi] ?: listOf(abi)
            val matched = candidates.filter { asset ->
                val name = asset.optString("name")
                aliases.any { alias -> containsAbiToken(name, alias) }
            }
            if (matched.isNotEmpty()) return matched.first()
        }
        return candidates.firstOrNull { asset -> !hasKnownAbiTag(asset.optString("name")) }
            ?: candidates.first()
    }

    private fun hasKnownAbiTag(fileName: String): Boolean =
        AbiAliases.values.flatten().any { alias -> containsAbiToken(fileName, alias) }

    private fun containsAbiToken(fileName: String, token: String): Boolean = Regex(
        """(?<![A-Za-z0-9_])${Regex.escape(token)}(?![A-Za-z0-9_])""",
        RegexOption.IGNORE_CASE,
    ).containsMatchIn(fileName)

    private companion object {
        val AbiAliases = mapOf(
            "arm64-v8a" to listOf("arm64-v8a", "arm64"),
            "armeabi-v7a" to listOf("armeabi-v7a", "armv7", "v7a"),
            "armeabi" to listOf("armeabi"),
            "x86_64" to listOf("x86_64", "x64"),
            "x86" to listOf("x86"),
        )

        const val DevBuildPageUrl =
            "https://github.com/MeloX-Third/MeloX-Android/releases/download/dev-latest/MeloX-Android-debug.apk"
        val VERSION_PATTERN = Regex(
            pattern = "^(?:android-)?v?(\\d+)\\.(\\d+)\\.(\\d+)(?:-[A-Za-z0-9][A-Za-z0-9.-]*)?$",
            option = RegexOption.IGNORE_CASE,
        )
    }
}
