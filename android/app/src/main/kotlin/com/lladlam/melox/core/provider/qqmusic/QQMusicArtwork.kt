package com.lladlam.melox.core.provider.qqmusic

/**
 * QQ's photo CDN encodes the rendition size in the path
 * (`.../T002R300x300M000<mid>.jpg`). Search/playlist payloads hand back the
 * 300px rendition, which looks soft on the now-playing screen; the same
 * object exists at 800px, so rewrite known small renditions on QQ hosts.
 * Non-QQ URLs and unknown sizes are returned untouched.
 */
internal fun qqUpgradeArtworkUrl(value: String): String {
    if (!value.contains("qq.com", ignoreCase = true)) return value
    return value
        .replace("R90x90", "R800x800")
        .replace("R150x150", "R800x800")
        .replace("R300x300", "R800x800")
        .replace("R500x500", "R800x800")
}
