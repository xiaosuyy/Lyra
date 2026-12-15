package com.lladlam.melox.playback

import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicSource
import java.util.Locale

/**
 * Single source of truth for "what tier did we actually get, and is that a
 * rights-limited degradation worth a fallback round?".
 *
 * Known source caps are NOT degradation: Kuwo anonymous tops out at
 * Standard, Bilibili/Qishui/YouTube Music/Spotify at High. Selecting
 * Lossless on those sources used to burn a full fallback round (up to the
 * whole chain deadline) on every track, then keep the native stream anyway.
 * A stream served *below* its source cap (e.g. Bilibili Standard, Spotify
 * Standard) is still degradation and still enters fallback.
 *
 * An unknown-actual candidate never beats a known tier: "unproven" is not
 * "better", and swapping a known High for an unlabelled stream can only
 * lower the delivered quality.
 */
internal object PlaybackQualityHonesty {

    /** Highest tier this source can deliver through the built-in route. */
    fun sourceCap(source: MusicSource?): AudioQualityTier? = when (source) {
        MusicSource.Kuwo -> AudioQualityTier.Standard
        MusicSource.Bilibili,
        MusicSource.Qishui,
        MusicSource.YouTubeMusic,
        MusicSource.Spotify,
        -> AudioQualityTier.High
        else -> null
    }

    /**
     * True only when [actual] is proven below [requested] AND below what
     * the source itself can deliver. Unknown actual is never degraded
     * (unproven, shown as 未知, not swapped out on a guess).
     */
    fun isDegraded(
        source: MusicSource?,
        requested: AudioQualityTier,
        actual: AudioQualityTier?,
    ): Boolean {
        actual ?: return false
        if (actual.ordinal >= requested.ordinal) return false
        val cap = sourceCap(source) ?: return true
        return actual.ordinal < cap.ordinal
    }

    /** Candidate may replace a known native tier only with a proven higher tier. */
    fun candidateBeatsKnown(
        candidateActual: AudioQualityTier?,
        knownActual: AudioQualityTier,
    ): Boolean = candidateActual != null && candidateActual.ordinal > knownActual.ordinal

    fun tierFromBitrate(bitrate: Int): AudioQualityTier = when {
        bitrate >= 700_000 -> AudioQualityTier.Lossless
        bitrate >= 256_000 -> AudioQualityTier.High
        else -> AudioQualityTier.Standard
    }

    /**
     * Actual quality, honestly: null (unknown) when unproven, never the
     * requested tier echoed back.
     *
     * - A reported tier contradicted by the bitrate is rejected down to
     *   what the bitrate proves (Lossless at 128k is Standard, whatever
     *   the payload claims). Lossless+ needs a lossless codec AND a
     *   lossless-class bitrate.
     * - Source caps apply on top (Kuwo Standard; Bilibili/Qishui/YTM High
     *   unless lossless codec+bitrate proves more for Bilibili).
     * - Jellyfin/Local/Spotify need codec+bitrate proof; a transcode
     *   bitrate alone proves at most the tier that bitrate supports, and
     *   [sourceBitrate] (the original media bitrate, when known) caps it
     *   further: transcoding a 128k source to 320k does not create High.
     */
    fun honestActualQuality(
        source: MusicSource?,
        reported: AudioQualityTier?,
        bitrate: Int?,
        format: String?,
        sourceBitrate: Int? = null,
    ): AudioQualityTier? {
        val tier = reported ?: return null
        fun cap(max: AudioQualityTier): AudioQualityTier =
            if (tier.ordinal <= max.ordinal) tier else max
        val losslessCodec = format?.lowercase(Locale.ROOT)
            ?.let {
                it.contains("flac") || it.contains("alac") ||
                    it.contains("wav") || it.contains("ape") || it.contains("dsd")
            } == true
        val losslessProof = losslessCodec && (bitrate ?: 0) >= 700_000
        // Bitrate contradiction: a tier the measured bitrate cannot hold
        // is downgraded to the tier the bitrate proves. Applies to every
        // source, not just the proof-gated ones.
        val bitrateCap = bitrate?.takeIf { it > 0 }?.let(::tierFromBitrate)
        fun withBitrateCap(value: AudioQualityTier): AudioQualityTier =
            // Lossless codec + lossless-class bitrate already proves the
            // tier (incl. HiResolution above the bitrate table's ceiling).
            if (!losslessProof && bitrateCap != null &&
                value.ordinal > bitrateCap.ordinal
            ) {
                bitrateCap
            } else {
                value
            }
        val capped = when (source) {
            MusicSource.Kuwo -> cap(AudioQualityTier.Standard)
            MusicSource.Bilibili ->
                if (losslessProof) tier else cap(AudioQualityTier.High)
            MusicSource.Qishui, MusicSource.YouTubeMusic -> cap(AudioQualityTier.High)
            MusicSource.Spotify -> cap(AudioQualityTier.High)
            MusicSource.Jellyfin, MusicSource.Local ->
                if (losslessProof) tier
                else bitrate?.takeIf { it > 0 }?.let(::tierFromBitrate) ?: return null
            else -> tier
        }
        var result = withBitrateCap(capped)
        // Transcode cannot exceed the source media: cap by source bitrate.
        val sourceCapTier = sourceBitrate?.takeIf { it > 0 }?.let(::tierFromBitrate)
        if (sourceCapTier != null && result.ordinal > sourceCapTier.ordinal) {
            result = sourceCapTier
        }
        return result
    }
}
