package com.lladlam.melox.ui

/**
 * User-facing error copy (design-drift audit 2026-12-15: raw `it.message`
 * reached dialogs/toasts verbatim — URLs, class names, SHA/manifest jargon).
 *
 * Rule: a short human message already written for users (CJK, no URLs, no
 * hex/class-name tokens) passes through; known failure classes map to one
 * plain sentence; everything else collapses to the caller's [fallback]
 * (which names the failed action, e.g. "歌单加载失败").
 */
fun Throwable.meloXUserMessage(fallback: String): String {
    val raw = message?.trim().orEmpty()
    val haystack = (raw + " " + javaClass.simpleName).lowercase()
    return when {
        raw.isEmpty() -> fallback
        "timeout" in haystack || "timed out" in haystack -> "网络超时，请稍后重试"
        "unable to resolve host" in haystack || "no address associated" in haystack ||
            "network is unreachable" in haystack || "failed to connect" in haystack ->
            "网络连接失败，请检查网络后重试"
        "ssl" in haystack || "certificate" in haystack -> "安全连接失败，请检查网络或服务器证书"
        Regex("""\b429\b""").containsMatchIn(haystack) -> "请求太频繁，请稍后再试"
        Regex("""\b(401|403)\b""").containsMatchIn(haystack) ||
            "unauthorized" in haystack || "forbidden" in haystack ->
            "登录已失效或无权访问，请重新登录"
        Regex("""\b404\b""").containsMatchIn(haystack) -> "内容不存在或已被删除"
        Regex("""\b5\d\d\b""").containsMatchIn(haystack) -> "服务器暂时不可用，请稍后重试"
        "json" in haystack || "parse" in haystack || "unexpected end" in haystack ->
            "数据格式异常，请稍后重试"
        raw.isUserReadable() -> raw
        else -> fallback
    }
}

private fun String.isUserReadable(): Boolean {
    if (length > 60) return false
    if (contains("://") || contains("SHA-") || contains(".bak") ||
        contains("manifest", ignoreCase = true) || contains("Endpoint")
    ) return false
    // Hex blobs / class-name-looking tokens are not user copy.
    if (Regex("""[0-9a-fA-F]{16,}""").containsMatchIn(this)) return false
    if (Regex("""\b\w+(\.\w+){2,}\b""").containsMatchIn(this)) return false
    // Keep messages already written for users (CJK present, no stack-ish text).
    return any { it in '一'..'鿿' }
}
