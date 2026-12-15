package com.lladlam.melox.core.plugin

/**
 * Host-side plugin failure with a stable, host-controlled [code].
 *
 * The exception message is the code itself (never free-form detail), so it is
 * safe to persist in diagnostics and to map to human copy via [PluginErrors].
 * It extends [IllegalArgumentException] because host validation failures have
 * historically surfaced as that type to callers and tests.
 */
class PluginException(val code: String, cause: Throwable? = null) :
    IllegalArgumentException(code, cause)

/** Only host-controlled codes and text are suitable for persistent diagnostics and UI. */
object PluginErrors {
    private val messages = mapOf(
        "OK" to "调用完成",
        "CANCELLED" to "操作已取消",
        "UNSUPPORTED_OPERATION" to "插件未提供此能力",
        "INVALID_ARGUMENT" to "插件请求或返回数据不符合协议",
        "LOGIN_REQUIRED" to "请先选择或登录插件账号",
        "AUTH_EXPIRED" to "账号授权已失效，请重新授权",
        "AUTH_POLICY_CHANGED" to "插件的认证策略已变化，请重新授权账号",
        "ACCOUNT_CHANGED" to "账号状态已变化，请刷新后重试",
        "PERMISSION_DENIED" to "插件没有访问此资源的权限",
        "RATE_LIMITED" to "请求过于频繁，请稍后重试",
        "NETWORK_REQUEST_FAILED" to "网络请求失败，请检查网络后重试",
        "NOT_FOUND" to "资源不存在或已移除",
        "PLUGIN_ERROR" to "插件执行失败",
        "PLUGIN_EXECUTION_FAILED" to "插件执行中断或返回异常，请重试",
        "UNSUPPORTED_MEDIA_FORMAT" to "此插件音频格式暂不支持",
        "PUBLISHER_RECORD_MISMATCH" to "插件包与记录的发布者不一致，请重新导入可信包",
        "PUBLISHER_CHANGE_APPROVAL_REQUIRED" to "发布者已变化，请核对指纹并确认候选包",
        "PLUGIN_PERMISSION_APPROVAL_REQUIRED" to "新版插件请求更多权限，请核对后确认",
        "DOWNLOAD_INTERRUPTED" to "上次下载因应用重启中断，点击重试可继续任务",
        "DOWNLOAD_FAILED" to "下载失败，可重试或移除任务",
        "DOWNLOAD_STAGING_FULL" to "未完成下载的临时文件已达限额，请先完成或移除其他任务",
        "SOURCE_UNAVAILABLE" to "来源缺失或已禁用，恢复原来源后可重试",
        "DOWNLOAD_ACCOUNT_CHANGED" to "任务属于另一个插件账号，请切回原账号后重试",
        "PERSISTENCE_FAILED" to "无法保存任务或状态，请检查可用存储空间",
        // Package / install validation.
        "PACKAGE_SIZE_INVALID" to "插件包为空或超过 4 MiB 上限，请确认选对了文件",
        "PACKAGE_TOO_LARGE" to "插件包超过 4 MiB 上限，请确认选对了文件",
        "PACKAGE_INVALID" to "插件包格式不正确，无法读取，可能已损坏或不是插件包",
        "PACKAGE_EXPANDED_TOO_LARGE" to "插件包解压后体积过大，已拒绝",
        "PACKAGE_TOO_MANY_FILES" to "插件包内文件过多或有重名文件，已拒绝",
        "PACKAGE_PATH_INVALID" to "插件包内含有不安全的文件路径，已拒绝",
        "MISSING_MANIFEST" to "插件包缺少 manifest.json，不是完整的插件包",
        "MANIFEST_TOO_LARGE" to "插件清单（manifest.json）过大，已拒绝",
        "MANIFEST_INVALID" to "插件清单（manifest.json）内容不符合规范，请联系插件作者",
        "PLUGIN_ID_INVALID" to "插件 ID 不符合规范，无法安装",
        "PLUGIN_NAME_INVALID" to "插件名称不符合规范，无法安装",
        "PLUGIN_VERSION_INVALID" to "插件版本号不符合规范（需形如 1.2.3），无法安装",
        "PLUGIN_API_UNSUPPORTED" to "插件 API 版本不受当前应用支持，请更新应用或换用适配的插件版本",
        "PLUGIN_ENTRY_INVALID" to "插件入口脚本路径不符合规范，无法安装",
        "MISSING_ENTRY" to "插件包缺少入口脚本文件，不是完整的插件包",
        "ENTRY_TOO_LARGE" to "插件入口脚本过大，已拒绝",
        "ENTRY_EMPTY" to "插件入口脚本为空，无法安装",
        "CAPABILITY_UNSUPPORTED" to "插件声明了当前版本不支持的能力，无法安装",
        "CAPABILITY_INVALID" to "插件声明的能力列表不符合规范，无法安装",
        "NETWORK_DOMAIN_INVALID" to "插件声明的网络域名不符合规范，无法安装",
        "AUTH_CONFIG_INVALID" to "插件的账号认证配置不符合规范，无法安装",
        "INTEGRITY_MISSING" to "已签名的插件包缺少完整性校验文件，已拒绝安装",
        "INTEGRITY_INVALID" to "插件包的完整性校验文件格式不正确，已拒绝安装",
        "INTEGRITY_MISMATCH" to "包内文件与校验和不一致，包可能已被篡改或损坏，已拒绝安装",
        "SIGNATURE_INVALID" to "发布者签名验证失败，包可能已被篡改，已拒绝安装",
        "PUBLISHER_KEY_UNSUPPORTED" to "发布者公钥不受支持，已拒绝安装",
        "ALREADY_INSTALLED" to "该插件已安装；如需更新请导入更高版本，如需重装请先卸载",
        "NOT_INSTALLED" to "插件未安装或已被卸载",
        "VERSION_NOT_NEWER" to "候选版本不高于已安装版本，不支持降级或重复安装；如需回退，请先卸载再安装旧版包",
        "IDENTITY_CHANGED" to "更新包与已安装插件不是同一个插件（ID 不同），已拒绝",
        "IDENTITY_MISMATCH" to "已安装插件包与记录的身份不一致，可能已损坏，请卸载后重新安装",
        "STORED_PACKAGE_TOO_LARGE" to "已安装的插件包已损坏（体积异常），请卸载后重新安装",
        "TRUST_RECORD_CORRUPT" to "发布者信任记录已损坏，无法核对发布者；可在插件设置中重置信任记录后重新导入",
        "QUARANTINE_DELETE_FAILED" to "无法删除隔离副本，请稍后重试",
        "TRANSACTION_RECOVERY_FAILED" to "插件更新的恢复记录无法完成恢复；可重试恢复，或删除恢复记录后重新导入插件包",
        "PROVIDER_IDENTITY_MISMATCH" to "插件返回的身份与清单不一致，已拒绝启用",
        "PLUGIN_METHOD_MISSING" to "插件未实现清单声明的能力，无法启用",
        "PLUGIN_CHANGED" to "插件状态已变化，请重新打开后再试",
        "PLUGIN_AUTO_DISABLED" to "插件连续启用失败，已自动禁用；更新或修复插件后，清除失败记录即可重新启用",
        "ENABLED_STATE_CORRUPT" to "插件启用状态记录已损坏，无法读取；插件包和用户数据已保留，可重置为全部禁用后逐个重新启用",
        "MANAGER_CLOSED" to "插件服务已关闭，请重启应用后重试",
        "STORAGE_FAILED" to "无法写入本地存储，请检查可用存储空间后重试",
        "STORAGE_QUOTA" to "插件本地存储已达上限",
        "IO_FAILED" to "读写失败，请检查网络与可用存储空间后重试",
        "DATA_INVALID" to "数据格式不正确，无法解析",
        "SECURITY_FAILED" to "安全校验失败，原数据已保留",
        // Accounts.
        "ACCOUNT_TOKEN_INVALID" to "Token 格式不正确：不能包含空格或换行，长度不能超过 4096",
        "ACCOUNT_NAME_INVALID" to "账号名称不能为空，且不能超过 120 字",
        "ACCOUNT_QUOTA" to "每个插件最多保存 16 个账号，请先删除不用的账号",
        "ACCOUNT_KEY_UNAVAILABLE" to "账号凭据无法解密（密钥不可用），原数据已保留",
        "ACCOUNT_RECORD_INVALID" to "账号凭据记录已损坏或无法解密，原数据已保留",
        "OAUTH_DECLINED" to "你已取消或拒绝了浏览器授权",
        "OAUTH_EXPIRED" to "授权登录已超时，请重新发起登录",
        "OAUTH_FAILED" to "浏览器授权未完成，请重试",
    )

    /**
     * Exact host validation messages thrown by code that predates [PluginException]
     * (archive reader, manifest parser, account vault, OAuth, runtime) mapped to
     * the same dedicated codes, so real causes are not flattened to a generic
     * "不符合协议" / "网络失败".
     */
    private val legacyMessages = mapOf(
        "invalid plugin archive size" to "PACKAGE_SIZE_INVALID",
        "invalid archive path" to "PACKAGE_PATH_INVALID",
        "duplicate or excessive archive entries" to "PACKAGE_TOO_MANY_FILES",
        "expanded plugin archive too large" to "PACKAGE_EXPANDED_TOO_LARGE",
        "missing manifest" to "MISSING_MANIFEST",
        "manifest too large" to "MANIFEST_TOO_LARGE",
        "reserved plugin entry" to "PLUGIN_ENTRY_INVALID",
        "missing plugin entry" to "MISSING_ENTRY",
        "plugin entry too large" to "ENTRY_TOO_LARGE",
        "empty plugin entry" to "ENTRY_EMPTY",
        "invalid plugin id" to "PLUGIN_ID_INVALID",
        "invalid plugin name" to "PLUGIN_NAME_INVALID",
        "invalid plugin version" to "PLUGIN_VERSION_INVALID",
        "invalid semantic version" to "PLUGIN_VERSION_INVALID",
        "unsupported plugin API version" to "PLUGIN_API_UNSUPPORTED",
        "invalid plugin entry path" to "PLUGIN_ENTRY_INVALID",
        "too many capabilities" to "CAPABILITY_INVALID",
        "capability must be a string" to "CAPABILITY_INVALID",
        "duplicate capability" to "CAPABILITY_INVALID",
        "unsupported capability" to "CAPABILITY_UNSUPPORTED",
        "networkDomains must be an array" to "NETWORK_DOMAIN_INVALID",
        "too many network domains" to "NETWORK_DOMAIN_INVALID",
        "network domain must be a string" to "NETWORK_DOMAIN_INVALID",
        "invalid network domain" to "NETWORK_DOMAIN_INVALID",
        "duplicate network domain" to "NETWORK_DOMAIN_INVALID",
        "authentication capability is required" to "AUTH_CONFIG_INVALID",
        "authentication type must be a string" to "AUTH_CONFIG_INVALID",
        "credential header and prefix must be strings" to "AUTH_CONFIG_INVALID",
        "invalid credential header" to "AUTH_CONFIG_INVALID",
        "invalid credential prefix" to "AUTH_CONFIG_INVALID",
        "credential domain permission denied" to "AUTH_CONFIG_INVALID",
        "unsupported OAuth option" to "AUTH_CONFIG_INVALID",
        "invalid OAuth endpoint" to "AUTH_CONFIG_INVALID",
        "authentication configuration is required" to "AUTH_CONFIG_INVALID",
        "unsupported authentication mode" to "AUTH_CONFIG_INVALID",
        "plugin already installed" to "ALREADY_INSTALLED",
        "plugin is not installed" to "NOT_INSTALLED",
        "missing package" to "NOT_INSTALLED",
        "upgrade requires a newer version" to "VERSION_NOT_NEWER",
        "plugin identity cannot change during upgrade" to "IDENTITY_CHANGED",
        "stored plugin identity mismatch" to "IDENTITY_MISMATCH",
        "stored package too large" to "STORED_PACKAGE_TOO_LARGE",
        "signed package requires integrity" to "INTEGRITY_MISSING",
        "integrity file set mismatch" to "INTEGRITY_MISMATCH",
        "package digest mismatch" to "INTEGRITY_MISMATCH",
        "unsupported publisher key" to "PUBLISHER_KEY_UNSUPPORTED",
        "invalid publisher signature" to "SIGNATURE_INVALID",
        "provider identity mismatch" to "PROVIDER_IDENTITY_MISMATCH",
        "plugin changed during login" to "PLUGIN_CHANGED",
        "plugin changed during account operation" to "PLUGIN_CHANGED",
        "plugin changed during authorization" to "PLUGIN_CHANGED",
        "plugin manager is closed" to "MANAGER_CLOSED",
        "plugin runtime is closed" to "PLUGIN_CHANGED",
        "cannot create plugin package directory" to "STORAGE_FAILED",
        "cannot quarantine damaged package" to "STORAGE_FAILED",
        "cannot remove quarantined package" to "QUARANTINE_DELETE_FAILED",
        "package transaction cannot be recovered" to "TRANSACTION_RECOVERY_FAILED",
        "plugin state too large" to "STORAGE_FAILED",
        "invalid stored source" to "DATA_INVALID",
        "invalid stored plugin source" to "DATA_INVALID",
        "invalid plugin sources" to "DATA_INVALID",
        "not a plugin source" to "DATA_INVALID",
        "invalid API token" to "ACCOUNT_TOKEN_INVALID",
        "account quota exceeded" to "ACCOUNT_QUOTA",
        "account key unavailable" to "ACCOUNT_KEY_UNAVAILABLE",
        "invalid encrypted account record" to "ACCOUNT_RECORD_INVALID",
        "account identity mismatch" to "ACCOUNT_RECORD_INVALID",
        "account record too large" to "ACCOUNT_RECORD_INVALID",
        "credential record too large" to "ACCOUNT_RECORD_INVALID",
        "cannot remove plugin credentials" to "STORAGE_FAILED",
        "account changed" to "ACCOUNT_CHANGED",
        "account session changed" to "ACCOUNT_CHANGED",
        "plugin account changed" to "ACCOUNT_CHANGED",
        "credential source mismatch" to "AUTH_POLICY_CHANGED",
        "credential policy changed" to "AUTH_POLICY_CHANGED",
        "OAuth authorization declined" to "OAUTH_DECLINED",
        "OAuth login expired" to "OAUTH_EXPIRED",
        "OAuth token exchange failed" to "OAUTH_FAILED",
        "unknown OAuth state" to "OAUTH_FAILED",
        "OAuth login cancelled or replayed" to "CANCELLED",
        "OAuth login cancelled" to "CANCELLED",
        "plugin request quota exceeded" to "RATE_LIMITED",
        "plugin request cancelled" to "CANCELLED",
        "plugin session revoked" to "CANCELLED",
        "plugin media session revoked" to "CANCELLED",
        "storage quota exceeded" to "STORAGE_QUOTA",
        "cannot clear plugin storage" to "STORAGE_FAILED",
        "cannot create plugin storage" to "STORAGE_FAILED",
        "plugin JSON too large" to "DATA_INVALID",
        "plugin JSON nesting exceeded" to "DATA_INVALID",
        "unbalanced plugin JSON" to "DATA_INVALID",
        "incomplete plugin JSON" to "DATA_INVALID",
    )
    private val legacyPrefixes = listOf(
        "manifest field must be a string" to "MANIFEST_INVALID",
        "declared plugin method is missing" to "PLUGIN_METHOD_MISSING",
    )

    internal fun known(code: String) = code in messages
    fun message(code: String): String = messages[code] ?: messages.getValue("PLUGIN_EXECUTION_FAILED")

    fun code(failure: Throwable): String {
        var current: Throwable? = failure
        var depth = 0
        while (current != null && depth < 6) {
            if (current is PluginException && current.code in messages && current.code != "OK") {
                return current.code
            }
            val candidate = current.message
            if (candidate != null) {
                if (candidate in messages && candidate != "OK") return candidate
                legacyMessages[candidate]?.let { return it }
                legacyPrefixes.firstOrNull { candidate.startsWith(it.first) }?.let { return it.second }
            }
            current = current.cause?.takeIf { it !== current }
            depth++
        }
        return when (failure) {
            is java.util.concurrent.CancellationException, is InterruptedException -> "CANCELLED"
            is java.net.UnknownHostException, is java.net.ConnectException,
            is java.net.SocketTimeoutException, is java.net.ProtocolException,
            is javax.net.ssl.SSLException, is java.io.InterruptedIOException ->
                "NETWORK_REQUEST_FAILED"
            is java.util.zip.ZipException, is java.nio.charset.CharacterCodingException ->
                "PACKAGE_INVALID"
            is java.security.GeneralSecurityException -> "SECURITY_FAILED"
            is org.json.JSONException -> "DATA_INVALID"
            is java.io.FileNotFoundException -> "NOT_FOUND"
            is java.io.IOException -> "IO_FAILED"
            is IllegalArgumentException -> "INVALID_ARGUMENT"
            is SecurityException -> "PERMISSION_DENIED"
            else -> "PLUGIN_EXECUTION_FAILED"
        }
    }

    fun describe(failure: Throwable): String {
        // Host validation sites that already throw specific Chinese copy
        // (e.g. the importer's size limit) keep their exact wording instead
        // of being flattened to a generic message.
        val raw = failure.message
        if (failure !is PluginException &&
            (failure is IllegalArgumentException || failure is IllegalStateException) &&
            raw != null && raw.length <= 160 &&
            '\n' !in raw && raw.any { it.code in 0x4E00..0x9FFF }
        ) {
            return raw
        }
        return message(code(failure))
    }
}
