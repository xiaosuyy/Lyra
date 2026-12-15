package com.lladlam.melox.core.provider.local

import com.lladlam.melox.core.music.model.AudioQualityTier

/**
 * Which local formats the player can actually decode. APE/WMA/DSF/DFF/
 * WavPack/AIFF have no extractor in the current Media3 setup: scanning them
 * into the library only produced "lossless" rows that fail on play and, via
 * dedupe, hid playable copies of the same song. They are excluded at scan
 * time and deprioritised/filtered for records already in the library.
 */
internal object LocalAudioFormats {
    val unsupportedExtensions = setOf("ape", "wma", "dsf", "dff", "wv", "aif", "aiff", "shn", "tta", "mka")
    val supportedExtensions = setOf(
        "mp3", "m4a", "m4b", "aac", "flac", "ogg", "oga", "opus", "wav", "amr", "3gp", "mp4",
    )
    private val unsupportedMimeHints = listOf(
        "ape", "x-ms-wma", "dsd", "dsf", "wavpack", "aiff", "x-aiff",
    )
    private val losslessCodecs = setOf("flac", "alac", "wav", "wave", "pcm")

    fun extensionOf(displayName: String): String =
        displayName.substringAfterLast('.', "").lowercase()

    fun isUnsupported(displayName: String, mimeType: String?): Boolean {
        if (extensionOf(displayName) in unsupportedExtensions) return true
        val mime = mimeType?.lowercase().orEmpty()
        return unsupportedMimeHints.any { it in mime }
    }

    fun isSupported(displayName: String, mimeType: String?): Boolean {
        if (isUnsupported(displayName, mimeType)) return false
        return extensionOf(displayName) in supportedExtensions ||
            mimeType?.startsWith("audio/") == true
    }

    fun codecOf(displayName: String, mimeType: String?): String? {
        val mime = mimeType?.lowercase().orEmpty()
        // ALAC in an .m4a container is ALAC, not AAC. The container
        // extension alone cannot tell them apart, so an .m4a with only a
        // generic container mime reports "m4a" (codec unknown) instead of
        // guessing AAC; MediaExtractor track mime (audio/alac) wins.
        if ("alac" in mime) return "alac"
        if ("mp4a" in mime || mime == "audio/aac" || mime == "audio/x-aac") return "aac"
        val ext = extensionOf(displayName)
        if (ext in supportedExtensions) return ext
        return mimeType?.substringAfter('/', "")?.substringBefore(';')?.trim()
            ?.takeIf(String::isNotBlank)
    }

    /**
     * Honest actual quality from file metadata: lossless codecs report
     * Lossless (HiResolution only with a >48 kHz sample rate to prove it),
     * lossy formats by bitrate, and unknown metadata reports null instead
     * of echoing whatever tier was requested.
     */
    fun actualQuality(
        codec: String?,
        bitrateBps: Int?,
        sampleRateHz: Int?,
    ): AudioQualityTier? {
        val normalized = codec?.lowercase()
        if (normalized in losslessCodecs) {
            return if ((sampleRateHz ?: 0) > 48_000) {
                AudioQualityTier.HiResolution
            } else {
                AudioQualityTier.Lossless
            }
        }
        val bitrate = bitrateBps?.takeIf { it > 0 } ?: return null
        return if (bitrate >= 256_000) AudioQualityTier.High else AudioQualityTier.Standard
    }

    /** Dedupe score: unsupported formats always lose to a playable copy. */
    fun dedupeScore(record: LocalTrackRecord): Long {
        if (isUnsupported(record.displayName, record.mimeType)) return Long.MIN_VALUE / 2
        val codec = record.codec ?: codecOf(record.displayName, record.mimeType)
        if (codec?.lowercase() in losslessCodecs) {
            return 100_000_000L + (record.sizeBytes / 1024L)
        }
        record.bitrateBps?.takeIf { it > 0 }?.let { return it.toLong() }
        if (record.durationMs <= 0L || record.sizeBytes <= 0L) return -1L
        // 8*bytes/ms == kbps; scale to bps to match the bitrate branch.
        return (record.sizeBytes * 8_000L) / record.durationMs
    }
}
