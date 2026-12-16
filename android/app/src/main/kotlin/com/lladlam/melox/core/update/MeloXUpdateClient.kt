package com.lladlam.melox.core.update

import android.content.Context
import android.os.Build
import com.lladlam.melox.BuildConfig
import com.lladlam.melox.core.network.MeloXGitHubRouting
import com.lladlam.melox.core.network.MeloXHttpClient
import android.content.pm.PackageManager
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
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
    /** SHA-256 (hex) of the selected APK asset, from the GitHub release digest. */
    val apkSha256: String? = null,
    /** True when the release is marked prerelease / has a prerelease suffix. */
    val prerelease: Boolean = false,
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
    private val appContext = context?.applicationContext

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
                    val manifest = parseManifest(response.body.string())
                    // Stable channel: the manifest fallback must apply the
                    // same prerelease filter as the releases API, otherwise
                    // a beta manifest reaches every user when the API is
                    // rate-limited. (-security respins are stable.)
                    if (manifest.prerelease) {
                        throw IOException("${source.label} 更新清单为预发布版本，稳定通道跳过")
                    }
                    manifest
                }
            }
            result.getOrNull()?.let { return@withContext it }
            lastError = result.exceptionOrNull()
        }
        throw IOException("更新检查失败：${lastError?.message ?: "所有 GitHub 源均不可用"}")
    }

    suspend fun downloadUrl(release: MeloXRelease): String? = routedDownload(release)?.url

    private data class RoutedDownload(val url: String, val client: OkHttpClient)

    /**
     * Best mirror route for the APK itself. The client matters as much as
     * the URL: for the GitHub DoH source the URL stays github.com and only
     * the DoH-configured client can resolve it on poisoned-DNS networks,
     * so downloading through the plain shared client silently lost DoH.
     */
    private suspend fun routedDownload(release: MeloXRelease): RoutedDownload? =
        withContext(Dispatchers.IO) {
            val original = release.apkUrl ?: return@withContext null
            val router = routing ?: return@withContext RoutedDownload(original, httpClient)
            val source = router.candidates().firstOrNull()
                ?: return@withContext RoutedDownload(original, httpClient)
            RoutedDownload(router.routedUrl(source, original), router.client(source))
        }

    /**
     * 应用内下载更新包（与旧 Lyra 相同的体验：下载完成后直接拉起系统安装器）。
     * 复用与检查更新相同的镜像路由；先写 .part，成功后原子改名。
     */
    suspend fun downloadApk(
        release: MeloXRelease,
        onProgress: (Float) -> Unit = {},
    ): java.io.File = withContext(Dispatchers.IO) {
        val context = appContext ?: throw IOException("Context is required for update downloads")
        val routed = routedDownload(release) ?: throw IOException("没有可用的安装包地址")
        val url = routed.url
        val directory = java.io.File(context.filesDir, "melox_updates").apply { mkdirs() }
        val safeName = (release.apkName ?: "update.apk")
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "update.apk" }
        val target = java.io.File(directory, safeName)
        val part = java.io.File(directory, "$safeName.part")
        part.delete()
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/octet-stream")
            .header("User-Agent", "MeloX-Android")
            .build()
        // Dedicated download client: the shared client carries a 20 s
        // callTimeout for API calls, which a full APK on a slow network
        // can never meet (the integrity chain then never even runs).
        // No call timeout here; a generous read timeout still detects a
        // stalled mirror. Derived from the routed source client so the
        // DoH source keeps its DNS for the actual download.
        val downloadClient = routed.client.newBuilder()
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
        try {
            downloadClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("下载失败：HTTP ${response.code}")
                val body = requireNotNull(response.body) { "下载响应为空" }
                val total = body.contentLength()
                if (total > MAX_APK_BYTES) {
                    throw IOException("下载失败：安装包大小异常（$total 字节）")
                }
                part.outputStream().buffered(1 shl 16).use { output ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(1 shl 16)
                        var received = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            received += read
                            if (received > MAX_APK_BYTES) {
                                throw IOException("下载失败：安装包大小异常（超过上限）")
                            }
                            if (total > 0L) onProgress((received.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
            }
        } catch (failure: Throwable) {
            part.delete()
            throw failure
        }
        if (part.length() <= 0L) {
            part.delete()
            throw IOException("下载到的安装包为空")
        }
        val downloaded = if (part.renameTo(target)) target else {
            part.copyTo(target, overwrite = true)
            part.delete()
            target
        }
        // Mirror downloads are only acceptable with integrity verification:
        // hash (when the release publishes a digest) + package name +
        // signing certificate must all match the installed app, otherwise
        // the file is deleted and the installer is never reached.
        try {
            verifyDownloadedApk(context, release, downloaded)
        } catch (failure: IOException) {
            downloaded.delete()
            throw failure
        }
        downloaded
    }

    private fun verifyDownloadedApk(context: Context, release: MeloXRelease, apk: File) {
        release.apkSha256?.takeIf(String::isNotBlank)?.let { rawExpected ->
            // Tolerant of "sha256:"/"SHA-256="/"sha256=" prefixes and hex
            // case, but a digest we cannot parse fails closed instead of
            // being silently ignored.
            val expected = normalizeDigest(rawExpected)
                ?: throw IOException("安装包校验失败：发布信息中的 SHA-256 无法解析，已删除下载文件")
            if (sha256Hex(apk) != expected) {
                throw IOException("安装包校验失败：SHA-256 与发布信息不一致，已删除下载文件")
            }
        }
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val archive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNATURES)
        } ?: throw IOException("安装包校验失败：无法解析 APK，已删除下载文件")
        if (archive.packageName != context.packageName) {
            throw IOException("安装包校验失败：包名 ${archive.packageName} 与当前应用不一致，已删除下载文件")
        }
        // versionCode must not go backwards (the installer would refuse
        // with a cryptic downgrade error after the whole download), and a
        // split APK for another ABI must never reach the installer.
        val installedForCode = pm.getPackageInfo(context.packageName, 0)
        if (longVersionCode(archive) < longVersionCode(installedForCode)) {
            throw IOException("安装包校验失败：versionCode 低于当前版本，已删除下载文件")
        }
        val apkAbis = runCatching {
            ZipFile(apk).use { zip ->
                zip.entries().asSequence()
                    .map { it.name }
                    .filter { it.startsWith("lib/") && it.endsWith(".so") }
                    .mapNotNull { it.split('/').getOrNull(1) }
                    .toSet()
            }
        }.getOrDefault(emptySet())
        if (apkAbis.isNotEmpty() && apkAbis.none { it in Build.SUPPORTED_ABIS }) {
            throw IOException("安装包校验失败：安装包架构 ${apkAbis.joinToString()} 与本机不兼容，已删除下载文件")
        }
        val archiveCerts = signingCertDigests(archive)
        @Suppress("DEPRECATION")
        val installed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        }
        val installedCerts = signingCertDigests(installed)
        if (archiveCerts.isEmpty() || installedCerts.isEmpty() ||
            archiveCerts.intersect(installedCerts).isEmpty()
        ) {
            throw IOException("安装包校验失败：签名证书与当前应用不一致，已删除下载文件")
        }
    }

    private fun longVersionCode(info: android.content.pm.PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }

    private fun signingCertDigests(info: android.content.pm.PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // Full signing-certificate history, not just current signers:
            // after a legitimate key rotation the new APK's lineage still
            // contains the installed app's old certificate (and vice
            // versa), so intersection stays valid across rotation.
            info.signingInfo?.signingCertificateHistory?.toList()
                ?.takeIf { it.isNotEmpty() }
                ?: info.signingInfo?.apkContentsSigners?.toList().orEmpty()
        } else {
            @Suppress("DEPRECATION")
            info.signatures?.toList().orEmpty()
        }
        return signatures.map { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(1 shl 16).use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Rolling development-build APK, routed through the same mirror selection as
     * release downloads so the file can be fetched without reaching github.com
     * directly and without a GitHub login.
     */
    suspend fun devBuildUrl(): String = withContext(Dispatchers.IO) {
        val router = requireNotNull(routing) { "Context is required for update requests" }
        // Channel-scoped like every other update URL: a Lyra build must
        // never be handed the MeloX repo's debug APK (wrong package).
        val pageUrl = "https://github.com/$repo/releases/download/dev-latest/MeloX-Android-debug.apk"
        val source = router.candidates().firstOrNull() ?: return@withContext pageUrl
        router.routedUrl(source, pageUrl)
    }

    internal fun parseManifest(body: String): MeloXRelease {
        val value = JSONObject(body)
        val version = value.getString("version").trim()
        val pageUrl = value.getString("pageUrl").trim()
        require(
            version.isNotBlank() && versionParts(version) != null &&
                pageUrl.startsWith(releasePagePrefix),
        ) {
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
            apkSha256 = (value.optString("apkSha256").trim().takeIf(String::isNotBlank)
                ?: value.optString("sha256").trim().takeIf(String::isNotBlank))
                ?.let { normalizeDigest(it) ?: it },
            prerelease = value.optBoolean("prerelease", false) ||
                isPrereleaseVersion(version) ||
                value.optString("channel").trim().lowercase()
                    .let { it.isNotEmpty() && it !in StableChannels },
        )
    }

    internal fun parseReleases(body: String): MeloXRelease? {
        val releases = JSONArray(body)
        return (0 until releases.length())
            .asSequence()
            .mapNotNull(releases::optJSONObject)
            .filterNot { it.optBoolean("draft", false) }
            // Stable channel never offers prereleases, whether GitHub flags
            // them or the tag carries a -beta/-rc suffix (a *-security tag is
            // a stable security release, not a prerelease).
            .filterNot {
                it.optBoolean("prerelease", false) ||
                    isPrereleaseVersion(it.optString("tag_name").trim())
            }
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
                    apkSha256 = asset?.optString("digest")?.trim()
                        ?.takeIf(String::isNotBlank)
                        ?.let { normalizeDigest(it) ?: it },
                )
            }
            .maxWithOrNull(compareBy<Pair<List<Int>, MeloXRelease>>(
                { it.first[0] },
                { it.first[1] },
                { it.first[2] },
                // Same core: -security respin > plain > prerelease.
                { suffixRank(it.second.version) },
                { it.second.publishedAt },
            ))
            ?.second
    }

    fun isNewer(latest: String, current: String): Boolean =
        (compareVersions(latest, current) ?: return false) > 0

    /**
     * Semver precedence with the -security respin rule: same core version
     * ranks prerelease (0) < plain release (1) < -security respin (2), so
     * 1.0.4-security updates a plain 1.0.4 install but never loops on an
     * installed 1.0.4-security, and plain 1.0.4 never "updates" it back.
     * Prerelease identifiers compare per semver (numeric < alphanumeric).
     */
    internal fun compareVersions(left: String, right: String): Int? {
        val a = versionParts(left) ?: return null
        val b = versionParts(right) ?: return null
        for (index in a.indices) {
            val difference = a[index].compareTo(b[index])
            if (difference != 0) return difference
        }
        val rankDifference = suffixRank(left).compareTo(suffixRank(right))
        if (rankDifference != 0) return rankDifference
        if (suffixRank(left) != 0) return 0
        val leftIds = versionSuffix(left).split('.')
        val rightIds = versionSuffix(right).split('.')
        for (index in 0 until minOf(leftIds.size, rightIds.size)) {
            val x = leftIds[index]
            val y = rightIds[index]
            if (x == y) continue
            val xNum = x.toLongOrNull()
            val yNum = y.toLongOrNull()
            return when {
                xNum != null && yNum != null -> xNum.compareTo(yNum)
                xNum != null -> -1
                yNum != null -> 1
                else -> x.compareTo(y)
            }
        }
        return leftIds.size.compareTo(rightIds.size)
    }

    private fun versionSuffix(value: String): String {
        // Strip tag prefixes first: "android-0.5.0" has no suffix, while
        // "android-v0.4.2-Dev" has suffix "dev".
        var core = value.trim()
        if (core.startsWith("android-", ignoreCase = true)) core = core.substring(8)
        if (core.startsWith("v", ignoreCase = true)) core = core.substring(1)
        return core.substringAfter('-', "").lowercase()
    }

    private fun suffixRank(value: String): Int {
        val suffix = versionSuffix(value)
        return when {
            suffix.isBlank() -> 1
            suffix == "security" || suffix.startsWith("security.") -> 2
            else -> 0
        }
    }

    /** Any suffix other than -security is a prerelease (semver). */
    internal fun isPrereleaseVersion(value: String): Boolean = suffixRank(value) == 0

    internal fun normalizeDigest(raw: String): String? {
        var value = raw.trim().lowercase()
        for (prefix in listOf("sha256:", "sha-256:", "sha256=", "sha-256=", "sha_256:")) {
            if (value.startsWith(prefix)) {
                value = value.removePrefix(prefix).trim()
                break
            }
        }
        value = value.replace(" ", "").replace(":", "")
        return value.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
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

    private fun isSecurityTag(value: String): Boolean = suffixRank(value) == 2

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
        // orEmpty: SUPPORTED_ABIS is null in the mockable unit-test jar.
        for (abi in Build.SUPPORTED_ABIS.orEmpty()) {
            val aliases = AbiAliases[abi] ?: listOf(abi)
            val matched = candidates.filter { asset ->
                val name = asset.optString("name")
                aliases.any { alias -> containsAbiToken(name, alias) }
            }
            if (matched.isNotEmpty()) return matched.first()
        }
        // Untagged (universal) APK is the only safe fallback; if every
        // asset is ABI-tagged for another architecture, offer no APK at
        // all instead of downloading one the installer will reject.
        return candidates.firstOrNull { asset -> !hasKnownAbiTag(asset.optString("name")) }
    }

    private fun hasKnownAbiTag(fileName: String): Boolean =
        AbiAliases.values.flatten().any { alias -> containsAbiToken(fileName, alias) }

    private fun containsAbiToken(fileName: String, token: String): Boolean = Regex(
        """(?<![A-Za-z0-9_])${Regex.escape(token)}(?![A-Za-z0-9_])""",
        RegexOption.IGNORE_CASE,
    ).containsMatchIn(fileName)

    private companion object {
        const val MAX_APK_BYTES = 1_000_000_000L
        val StableChannels = setOf("stable", "release", "security")
        val AbiAliases = mapOf(
            "arm64-v8a" to listOf("arm64-v8a", "arm64"),
            "armeabi-v7a" to listOf("armeabi-v7a", "armv7", "v7a"),
            "armeabi" to listOf("armeabi"),
            "x86_64" to listOf("x86_64", "x64"),
            "x86" to listOf("x86"),
        )

        val VERSION_PATTERN = Regex(
            pattern = "^(?:android-)?v?(\\d+)\\.(\\d+)\\.(\\d+)(?:-[A-Za-z0-9][A-Za-z0-9.-]*)?$",
            option = RegexOption.IGNORE_CASE,
        )
    }
}
