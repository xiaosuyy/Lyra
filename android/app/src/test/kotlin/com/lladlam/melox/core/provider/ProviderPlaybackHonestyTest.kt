package com.lladlam.melox.core.provider

import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.PlaybackResolution
import com.lladlam.melox.core.provider.bilibili.bilibiliApiFailure
import com.lladlam.melox.core.provider.bilibili.bilibiliAudioTier
import com.lladlam.melox.core.provider.bilibili.bilibiliHttpFailure
import com.lladlam.melox.core.provider.bilibili.bilibiliReplacementGone
import com.lladlam.melox.core.provider.jellyfin.jellyfinSourceQuality
import com.lladlam.melox.core.provider.jellyfin.stripCredentialParams
import com.lladlam.melox.core.provider.kuwo.kuwoLooksLikePreview
import com.lladlam.melox.core.provider.kuwo.kuwoPreviewDurationMs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderPlaybackHonestyTest {
    @Test fun kuwoPreviewHeuristics() {
        // 30s fragment of a 4-minute track is a preview.
        assertTrue(kuwoLooksLikePreview(30_000, 240_000))
        assertTrue(kuwoLooksLikePreview(60_000, 240_000))
        // Full-length and genuinely short tracks are not.
        assertFalse(kuwoLooksLikePreview(238_000, 240_000))
        assertFalse(kuwoLooksLikePreview(50_000, 55_000))
        assertFalse(kuwoLooksLikePreview(90_000, 100_000))
        // Unknown track duration: only very short served audio counts.
        assertTrue(kuwoLooksLikePreview(30_000, null))
        assertFalse(kuwoLooksLikePreview(180_000, null))
    }

    @Test fun kuwoPreviewResponseFields() {
        assertEquals(
            30_000L,
            kuwoPreviewDurationMs(JSONObject().put("preview", true), "https://x/y.mp3", 240_000),
        )
        assertEquals(
            30_000L,
            kuwoPreviewDurationMs(JSONObject(), "https://x/preview/y.mp3", 240_000),
        )
        assertNull(kuwoPreviewDurationMs(JSONObject(), "https://x/y.mp3", 240_000))
    }

    @Test fun bilibiliTierHonesty() {
        // 192k AAC is High, never Lossless.
        assertEquals(AudioQualityTier.High, bilibiliAudioTier(30280, 192_000, "audio/mp4"))
        assertEquals(AudioQualityTier.Standard, bilibiliAudioTier(30232, 132_000, "audio/mp4"))
        assertEquals(AudioQualityTier.Standard, bilibiliAudioTier(30216, 64_000, "audio/mp4"))
        assertEquals(AudioQualityTier.Lossless, bilibiliAudioTier(30251, 900_000, "audio/flac"))
        assertEquals(AudioQualityTier.HiResolution, bilibiliAudioTier(30251, 2_500_000, "audio/flac"))
        assertEquals(AudioQualityTier.Immersive, bilibiliAudioTier(30250, 384_000, "audio/mp4"))
    }

    @Test fun bilibiliFailureClassification() {
        assertEquals(
            PlaybackResolution.LoginRequired,
            bilibiliApiFailure(-101, "账号未登录", loggedIn = false),
        )
        // Risk control / deleted / forbidden are skip-able, not LoginRequired.
        val risk = bilibiliApiFailure(-352, "风控校验失败", loggedIn = true)
        assertTrue(risk is PlaybackResolution.Unavailable)
        assertTrue((risk as PlaybackResolution.Unavailable).reason!!.startsWith("BILIBILI_RISK_CONTROL"))
        val gone = bilibiliApiFailure(-404, "啥都木有", loggedIn = true)
        assertTrue(bilibiliReplacementGone(gone))
        assertEquals(
            PlaybackResolution.LoginRequired,
            bilibiliApiFailure(-403, "权限不足", loggedIn = false),
        )
        assertTrue(bilibiliApiFailure(-403, "权限不足", loggedIn = true) is PlaybackResolution.Unavailable)
        assertTrue(bilibiliHttpFailure("Bilibili HTTP 412", loggedIn = true) is PlaybackResolution.Unavailable)
        assertFalse(bilibiliReplacementGone(PlaybackResolution.LoginRequired))
    }

    @Test fun jellyfinQualityFromMediaSources() {
        assertEquals(AudioQualityTier.Lossless, jellyfinSourceQuality("flac", 900_000, 44_100, 16))
        assertEquals(AudioQualityTier.HiResolution, jellyfinSourceQuality("flac", 2_500_000, 96_000, 24))
        assertEquals(AudioQualityTier.Lossless, jellyfinSourceQuality("alac", 900_000, 44_100, 16))
        assertEquals(AudioQualityTier.High, jellyfinSourceQuality("mp3", 320_000, 44_100, null))
        assertEquals(AudioQualityTier.Standard, jellyfinSourceQuality("aac", 128_000, 44_100, null))
        assertNull(jellyfinSourceQuality(null, null, null, null))
    }

    @Test fun jellyfinCredentialParamsStripped() {
        assertEquals(
            "https://host/Items/1/Images/Primary",
            stripCredentialParams("https://host/Items/1/Images/Primary?api_key=secret"),
        )
        assertEquals(
            "https://host/Audio/1/stream?static=true",
            stripCredentialParams("https://host/Audio/1/stream?static=true&api_key=secret"),
        )
        assertEquals(
            "https://host/x?a=1#frag",
            stripCredentialParams("https://host/x?a=1&token=secret#frag"),
        )
    }
}
