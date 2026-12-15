package com.lladlam.melox.core.lyrics

import com.lladlam.melox.core.network.readBoundedBytes
import okhttp3.ResponseBody

/**
 * Hard cap for any single lyric HTTP response. Real lyric documents (TTML/QRC
 * hex/JSON wrappers) are tens of KB; 4 MiB is generous headroom while keeping
 * a hostile or broken endpoint from OOM-ing the process with an unbounded
 * `body.string()` / `body.bytes()`.
 */
internal const val MAX_LYRIC_RESPONSE_BYTES = 4 * 1024 * 1024

/** Reads the body as text, throwing once [maxBytes] is exceeded. */
internal fun ResponseBody.readLyricText(maxBytes: Int = MAX_LYRIC_RESPONSE_BYTES): String {
    val charset = contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
    return byteStream().use { it.readBoundedBytes(maxBytes).toString(charset) }
}

/** Reads the body as bytes, throwing once [maxBytes] is exceeded. */
internal fun ResponseBody.readLyricBytes(maxBytes: Int = MAX_LYRIC_RESPONSE_BYTES): ByteArray =
    byteStream().use { it.readBoundedBytes(maxBytes) }
